// Named family geofences (`zone_1`..`zone_5`) parsed from Firestore documents.

const ZONE_SLOT_PATTERN = /^zone_[1-5]$/;
const MIN_RADIUS_METRES = 100;
const MAX_RADIUS_METRES = 2_000;
const MAX_NAME_LENGTH = 60;

/** Parses valid enabled/disabled geofence docs and drops malformed entries. */
export function geofencesOf(docs) {
    const valid = [];

    for (const entry of docs) {
        if (!ZONE_SLOT_PATTERN.test(entry?.id ?? '')) {
            continue;
        }

        const data = entry?.data ?? {};
        const rawName = typeof data.name === 'string' ? data.name.trim() : '';
        const name = rawName.slice(0, MAX_NAME_LENGTH);
        const { latitude, longitude, radiusMetres, enabled } = data;

        if (
            name === ''
            || typeof latitude !== 'number'
            || !Number.isFinite(latitude)
            || latitude < -90
            || latitude > 90
            || typeof longitude !== 'number'
            || !Number.isFinite(longitude)
            || longitude < -180
            || longitude > 180
            || typeof radiusMetres !== 'number'
            || !Number.isFinite(radiusMetres)
        ) {
            continue;
        }

        valid.push({
            id: entry.id,
            name,
            latitude,
            longitude,
            radiusMetres: Math.min(Math.max(radiusMetres, MIN_RADIUS_METRES), MAX_RADIUS_METRES),
            enabled: enabled !== false,
        });
    }

    return valid.sort((a, b) => a.id.localeCompare(b.id));
}
