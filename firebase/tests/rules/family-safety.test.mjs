// What the security rules let each side do: family cap, ghost mode, alerts,
// siren cooldowns, immutable activity log, and fixed-slot geofences.

import { describe, it, beforeEach } from 'node:test';

import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import {
    arrayUnion,
    collection,
    deleteDoc,
    doc,
    getDoc,
    getDocs,
    serverTimestamp,
    setDoc,
    updateDoc,
    writeBatch,
} from 'firebase/firestore';

import {
    setUpRules,
    GROUP,
    ALICE,
    BOB,
    STRANGER,
    testEnv,
    groupDoc,
    positionOf,
    positionFrom,
    claimOf,
    invitationOf,
    inTenMinutes,
    CODE,
} from './helpers.mjs';

setUpRules();

const CAROL = 'carol-uid';
const LAT_STEP = 1000.0 / 111_320.0;
const ON_GRID_LAT = Math.round(60.93 / LAT_STEP) * LAT_STEP;

const secondsAgo = (seconds) => new Date(Date.now() - seconds * 1000);
const minutesFromNow = (minutes) => new Date(Date.now() + minutes * 60 * 1000);

describe('max-6 family member cap', () => {
    it('allows adding the 6th member via admin update and rejects a 7th', async () => {
        const six = [ALICE, BOB, 'm3', 'm4', 'm5', 'm6'];

        await testEnv.withSecurityRulesDisabled(async (context) => {
            await setDoc(groupDoc(context.firestore()), {
                members: six.slice(0, 5),
                admins: [ALICE],
            });
        });

        const alice = testEnv.authenticatedContext(ALICE).firestore();

        await assertSucceeds(updateDoc(groupDoc(alice), { members: six }));
        await assertFails(updateDoc(groupDoc(alice), { members: [...six, 'm7'] }));
    });

    it('rejects joining on a valid invitation when the group already has 6 members', async () => {
        const six = [ALICE, BOB, 'm3', 'm4', 'm5', 'm6'];

        await testEnv.withSecurityRulesDisabled(async (context) => {
            const db = context.firestore();

            await setDoc(groupDoc(db), { members: six, admins: [ALICE] });
            await setDoc(invitationOf(db, CODE), { createdBy: ALICE, expiresAt: inTenMinutes() });
        });

        const stranger = testEnv.authenticatedContext(STRANGER).firestore();

        await assertSucceeds(setDoc(claimOf(stranger, STRANGER), { code: CODE }));
        await assertFails(
            writeBatch(stranger)
                .update(groupDoc(stranger), { members: arrayUnion(STRANGER) })
                .delete(invitationOf(stranger, CODE))
                .commit(),
        );
    });
});

describe('ghost mode privacy enforcement', () => {
    const pausedBase = (pausedUntil) => ({
        memberId: ALICE,
        takenAt: new Date(),
        writtenAt: serverTimestamp(),
        mode: 'Standby',
        batteryPercent: 80,
        charging: false,
        ghostMode: 'paused',
        pausedUntil,
    });

    it('accepts paused mode with omitted or null coordinates up to 130m ahead', async () => {
        const db = testEnv.authenticatedContext(ALICE).firestore();

        await assertSucceeds(setDoc(positionOf(db, ALICE), pausedBase(minutesFromNow(120))));
        await assertSucceeds(
            setDoc(positionOf(db, ALICE), {
                ...pausedBase(minutesFromNow(129)),
                latitude: null,
                longitude: null,
                accuracyMetres: null,
            }),
        );
    });

    it('rejects paused mode with non-null coords or accuracy', async () => {
        const db = testEnv.authenticatedContext(ALICE).firestore();

        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...pausedBase(minutesFromNow(60)),
                latitude: 60.93,
                longitude: 4.34,
            }),
        );
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...pausedBase(minutesFromNow(60)),
                latitude: null,
                longitude: null,
                accuracyMetres: 15,
            }),
        );
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...pausedBase(secondsAgo(10)),
                latitude: 60.93,
                longitude: 4.34,
            }),
        );
    });

    it('rejects paused mode beyond 130m, missing pausedUntil, or unknown ghostMode', async () => {
        const db = testEnv.authenticatedContext(ALICE).firestore();

        await assertFails(setDoc(positionOf(db, ALICE), pausedBase(minutesFromNow(131))));
        await assertFails(setDoc(positionOf(db, ALICE), pausedBase(null)));
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...positionFrom(ALICE),
                ghostMode: 'invisible',
            }),
        );
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...positionFrom(ALICE),
                ghostMode: 'exact',
                pausedUntil: minutesFromNow(30),
            }),
        );
    });

    it('validates neighborhood latitude rounding and >=500m accuracy in rules', async () => {
        const db = testEnv.authenticatedContext(ALICE).firestore();

        // Longitude cos(quantizedLat) quantization is enforced client-side because
        // Firestore Rules math has math.round/math.abs but no math.cos.
        await assertSucceeds(
            setDoc(positionOf(db, ALICE), {
                ...positionFrom(ALICE),
                ghostMode: 'neighborhood',
                latitude: ON_GRID_LAT,
                longitude: 4.34,
                accuracyMetres: 1000,
            }),
        );
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...positionFrom(ALICE),
                ghostMode: 'neighborhood',
                latitude: ON_GRID_LAT + 0.002,
                longitude: 4.34,
                accuracyMetres: 1000,
            }),
        );
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...positionFrom(ALICE),
                ghostMode: 'neighborhood',
                latitude: ON_GRID_LAT,
                longitude: 4.34,
                accuracyMetres: 20,
            }),
        );
        await assertFails(
            setDoc(positionOf(db, ALICE), {
                ...positionFrom(ALICE),
                ghostMode: 'neighborhood',
                latitude: ON_GRID_LAT,
                longitude: 4.34,
            }),
        );
    });

    it('rejects transitioning an exact position to paused without clearing coords', async () => {
        const db = testEnv.authenticatedContext(ALICE).firestore();

        await assertSucceeds(setDoc(positionOf(db, ALICE), positionFrom(ALICE)));
        await assertFails(
            updateDoc(positionOf(db, ALICE), {
                ghostMode: 'paused',
                pausedUntil: minutesFromNow(60),
            }),
        );
    });
});

describe('siren cooldowns and existing sirens', () => {
    const sirenOf = (db, id) => doc(db, `groups/${GROUP}/sirens/${id}`);
    const cooldownOf = (db, uid) => doc(db, `groups/${GROUP}/sirenCooldowns/${uid}`);

    beforeEach(async () => {
        await testEnv.withSecurityRulesDisabled(async (context) => {
            await setDoc(groupDoc(context.firestore()), {
                members: [ALICE, BOB],
                admins: [ALICE],
            });
        });
    });

    it('rejects re-calling a siren within 30s and allows after 30s', async () => {
        await testEnv.withSecurityRulesDisabled(async (context) => {
            await setDoc(sirenOf(context.firestore(), `${BOB}.phone`), {
                calledBy: ALICE,
                calledAt: secondsAgo(10),
            });
        });

        const alice = testEnv.authenticatedContext(ALICE).firestore();

        await assertFails(
            setDoc(sirenOf(alice, `${BOB}.phone`), {
                calledBy: ALICE,
                calledAt: serverTimestamp(),
            }),
        );

        await testEnv.withSecurityRulesDisabled(async (context) => {
            await setDoc(sirenOf(context.firestore(), `${BOB}.phone`), {
                calledBy: ALICE,
                calledAt: secondsAgo(35),
            });
        });

        await assertSucceeds(
            setDoc(sirenOf(alice, `${BOB}.phone`), {
                calledBy: ALICE,
                calledAt: serverTimestamp(),
            }),
        );
    });

    it('enforces cooldown doc writes, post-30s update, and blocks delete or list', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();
        const bob = testEnv.authenticatedContext(BOB).firestore();
        const mark = (id) => ({ lastSirenAt: serverTimestamp(), lastAlertId: id });

        await assertSucceeds(setDoc(cooldownOf(alice, ALICE), mark('a1')));
        await assertFails(setDoc(cooldownOf(alice, ALICE), mark('a2')));
        await assertFails(setDoc(cooldownOf(bob, ALICE), mark('a3')));
        await assertFails(deleteDoc(cooldownOf(alice, ALICE)));
        await assertFails(getDocs(collection(alice, `groups/${GROUP}/sirenCooldowns`)));

        await testEnv.withSecurityRulesDisabled(async (context) => {
            await setDoc(cooldownOf(context.firestore(), ALICE), {
                lastSirenAt: secondsAgo(35),
                lastAlertId: 'a1',
            });
        });

        await assertSucceeds(setDoc(cooldownOf(alice, ALICE), mark('a4')));
    });
});

describe('alerts', () => {
    const alertOf = (db, id) => doc(db, `groups/${GROUP}/alerts/${id}`);
    const cooldownOf = (db, uid) => doc(db, `groups/${GROUP}/sirenCooldowns/${uid}`);

    const sosAlert = (actorUid, extra = {}) => ({
        type: 'sos_triggered',
        actorUid,
        createdAt: serverTimestamp(),
        status: 'active',
        message: 'Check on me',
        ...extra,
    });

    beforeEach(async () => {
        await testEnv.withSecurityRulesDisabled(async (context) => {
            await setDoc(groupDoc(context.firestore()), {
                members: [ALICE, BOB, CAROL],
                admins: [ALICE],
            });
        });
    });

    it('allows group members to read and create valid alerts, denying strangers', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();
        const bob = testEnv.authenticatedContext(BOB).firestore();
        const stranger = testEnv.authenticatedContext(STRANGER).firestore();

        await assertSucceeds(setDoc(alertOf(alice, 'sos-1'), sosAlert(ALICE)));
        await assertSucceeds(getDoc(alertOf(bob, 'sos-1')));
        await assertFails(getDoc(alertOf(stranger, 'sos-1')));
        await assertFails(setDoc(alertOf(stranger, 'sos-2'), sosAlert(STRANGER)));
    });

    it('rejects spoofed actorUid, client clock, bad type, and oversized message', async () => {
        const bob = testEnv.authenticatedContext(BOB).firestore();

        await assertFails(setDoc(alertOf(bob, 'a1'), sosAlert(ALICE)));
        await assertFails(setDoc(alertOf(bob, 'a2'), sosAlert(BOB, { createdAt: new Date() })));
        await assertFails(setDoc(alertOf(bob, 'a3'), sosAlert(BOB, { type: 'chat' })));
        await assertFails(
            setDoc(alertOf(bob, 'a4'), sosAlert(BOB, { message: 'x'.repeat(241) })),
        );
        await assertFails(
            setDoc(alertOf(bob, 'a5'), {
                type: 'low_battery',
                actorUid: BOB,
                createdAt: serverTimestamp(),
            }),
        );
    });

    it('enforces server-side 30s cooldown, single alert per batch, and target auth', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();
        const carol = testEnv.authenticatedContext(CAROL).firestore();
        const sirenAlert = (actorUid, targetUid, deviceId) => ({
            type: 'siren',
            actorUid,
            createdAt: serverTimestamp(),
            targetUid,
            targetDeviceId: deviceId,
        });
        const mark = (id) => ({ lastSirenAt: serverTimestamp(), lastAlertId: id });

        await assertFails(setDoc(alertOf(alice, 's0'), sirenAlert(ALICE, BOB, 'phone')));
        await assertFails(
            writeBatch(carol)
                .set(cooldownOf(carol, CAROL), mark('s1'))
                .set(alertOf(carol, 's1'), sirenAlert(CAROL, BOB, 'phone'))
                .commit(),
        );
        // Batch amplification bypass: two siren alerts sharing one cooldown doc must fail.
        await assertFails(
            writeBatch(alice)
                .set(cooldownOf(alice, ALICE), mark('s-batch-1'))
                .set(alertOf(alice, 's-batch-1'), sirenAlert(ALICE, BOB, 'phone'))
                .set(alertOf(alice, 's-batch-2'), sirenAlert(ALICE, CAROL, 'phone'))
                .commit(),
        );
        await assertSucceeds(
            writeBatch(carol)
                .set(cooldownOf(carol, CAROL), mark('s-self'))
                .set(alertOf(carol, 's-self'), sirenAlert(CAROL, CAROL, 'phone'))
                .commit(),
        );
        await assertSucceeds(
            writeBatch(alice)
                .set(cooldownOf(alice, ALICE), mark('s2'))
                .set(alertOf(alice, 's2'), sirenAlert(ALICE, BOB, 'phone'))
                .commit(),
        );
        await assertFails(
            writeBatch(alice)
                .set(cooldownOf(alice, ALICE), mark('s3'))
                .set(alertOf(alice, 's3'), sirenAlert(ALICE, CAROL, 'fake-device'))
                .commit(),
        );
    });

    it('accepts valid sos_resolved and geofence alerts and enforces required fields', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();

        await assertSucceeds(
            setDoc(alertOf(alice, 'res-1'), {
                type: 'sos_resolved',
                actorUid: ALICE,
                createdAt: serverTimestamp(),
                relatedAlertId: 'sos-1',
            }),
        );
        await assertSucceeds(
            setDoc(alertOf(alice, 'geo-1'), {
                type: 'geofence_enter',
                actorUid: ALICE,
                createdAt: serverTimestamp(),
                zoneId: 'zone_1',
                zoneName: 'Home',
            }),
        );
        await assertFails(
            setDoc(alertOf(alice, 'geo-bad'), {
                type: 'geofence_exit',
                actorUid: ALICE,
                createdAt: serverTimestamp(),
            }),
        );
        await assertFails(
            setDoc(alertOf(alice, 'sos-no-status'), {
                type: 'sos_triggered',
                actorUid: ALICE,
                createdAt: serverTimestamp(),
            }),
        );
    });

    it('allows update only to resolve active sos_triggered and forbids delete', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();
        const bob = testEnv.authenticatedContext(BOB).firestore();

        await assertSucceeds(setDoc(alertOf(alice, 'sos-1'), sosAlert(ALICE)));
        await assertSucceeds(
            setDoc(alertOf(alice, 'bat-1'), {
                type: 'low_battery',
                actorUid: ALICE,
                createdAt: serverTimestamp(),
                batteryPercent: 11,
            }),
        );

        await assertFails(
            updateDoc(alertOf(bob, 'bat-1'), {
                status: 'resolved',
                resolvedBy: BOB,
                resolvedAt: serverTimestamp(),
            }),
        );
        await assertFails(
            updateDoc(alertOf(bob, 'sos-1'), {
                status: 'resolved',
                resolvedBy: ALICE,
                resolvedAt: serverTimestamp(),
            }),
        );
        await assertFails(
            updateDoc(alertOf(bob, 'sos-1'), {
                status: 'resolved',
                resolvedBy: BOB,
                resolvedAt: serverTimestamp(),
                message: 'changed',
            }),
        );
        await assertSucceeds(
            updateDoc(alertOf(bob, 'sos-1'), {
                status: 'resolved',
                resolvedBy: BOB,
                resolvedAt: serverTimestamp(),
            }),
        );
        await assertFails(
            updateDoc(alertOf(alice, 'sos-1'), {
                status: 'resolved',
                resolvedBy: ALICE,
                resolvedAt: serverTimestamp(),
            }),
        );
        await assertFails(deleteDoc(alertOf(alice, 'sos-1')));
    });
});

describe('activityLog', () => {
    const entryOf = (db, id) => doc(db, `groups/${GROUP}/activityLog/${id}`);
    const validEntry = (actorUid, extra = {}) => ({
        eventType: 'privacy_changed',
        actorUid,
        createdAt: serverTimestamp(),
        summary: 'Switched to Neighborhood (~1 km)',
        metadata: { fromMode: 'exact', toMode: 'neighborhood', reason: 'user' },
        ...extra,
    });

    it('is append-only and strictly immutable for members, closed to strangers', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();
        const bob = testEnv.authenticatedContext(BOB).firestore();
        const stranger = testEnv.authenticatedContext(STRANGER).firestore();

        await assertSucceeds(setDoc(entryOf(alice, 'e1'), validEntry(ALICE)));
        await assertSucceeds(getDoc(entryOf(bob, 'e1')));
        await assertFails(getDoc(entryOf(stranger, 'e1')));
        await assertFails(setDoc(entryOf(stranger, 'e2'), validEntry(STRANGER)));
        await assertFails(setDoc(entryOf(bob, 'e3'), validEntry(ALICE)));
        await assertFails(
            setDoc(entryOf(alice, 'e4'), validEntry(ALICE, { eventType: 'unknown' })),
        );
        await assertFails(
            setDoc(
                entryOf(alice, 'e5'),
                validEntry(ALICE, { metadata: { note: 'x'.repeat(121) } }),
            ),
        );
        await assertFails(updateDoc(entryOf(alice, 'e1'), { summary: 'tampered' }));
        await assertFails(deleteDoc(entryOf(alice, 'e1')));
    });
});

describe('geofences', () => {
    const zoneOf = (db, id) => doc(db, `groups/${GROUP}/geofences/${id}`);
    const validZone = (updatedBy, extra = {}) => ({
        name: 'Home',
        latitude: 60.93,
        longitude: 4.34,
        radiusMetres: 150,
        enabled: true,
        updatedBy,
        updatedAt: serverTimestamp(),
        ...extra,
    });

    it('allows zone_1..zone_5 (radius 100..2000) and rejects zone_6 or bad radius', async () => {
        const alice = testEnv.authenticatedContext(ALICE).firestore();
        const stranger = testEnv.authenticatedContext(STRANGER).firestore();

        await assertSucceeds(
            setDoc(zoneOf(alice, 'zone_1'), validZone(ALICE, { radiusMetres: 100 })),
        );
        await assertSucceeds(
            setDoc(zoneOf(alice, 'zone_5'), validZone(ALICE, { radiusMetres: 2000 })),
        );
        await assertFails(setDoc(zoneOf(alice, 'zone_6'), validZone(ALICE)));
        await assertFails(setDoc(zoneOf(alice, 'home'), validZone(ALICE)));
        await assertFails(
            setDoc(zoneOf(alice, 'zone_2'), validZone(ALICE, { radiusMetres: 99 })),
        );
        await assertFails(
            setDoc(zoneOf(alice, 'zone_2'), validZone(ALICE, { radiusMetres: 2001 })),
        );
        await assertFails(setDoc(zoneOf(alice, 'zone_2'), validZone(BOB)));
        await assertFails(setDoc(zoneOf(alice, 'zone_2'), validZone(ALICE, { name: '   ' })));
        await assertFails(getDoc(zoneOf(stranger, 'zone_1')));
        await assertSucceeds(deleteDoc(zoneOf(alice, 'zone_1')));
    });
});
