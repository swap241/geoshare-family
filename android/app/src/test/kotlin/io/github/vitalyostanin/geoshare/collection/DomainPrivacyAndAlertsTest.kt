package io.github.vitalyostanin.geoshare.collection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.round

class DomainPrivacyAndAlertsTest {
    @Test
    fun `quantizeToNeighborhoodGrid is deterministic across equator, high latitude, negative`() {
        val equator = quantizeToNeighborhoodGrid(0.0021, -0.0032)
        assertEquals(0.0, equator.latitude, 1e-12)
        assertEquals(0.0, equator.longitude, 1e-12)

        val oslo = quantizeToNeighborhoodGrid(59.9139, 10.7522)
        val osloRepeat = quantizeToNeighborhoodGrid(59.9139, 10.7522)
        assertEquals(oslo, osloRepeat)
        assertTrue(abs(oslo.latitude - 59.9139) < 0.005)
        assertTrue(abs(oslo.longitude - 10.7522) < 0.01)

        val sydney = quantizeToNeighborhoodGrid(-33.8688, -151.2093)
        assertTrue(sydney.latitude < 0.0)
        assertTrue(sydney.longitude < 0.0)

        // Matches Firestore Rules latOnNeighborhoodGrid check: multiples of 1000 / 111320.
        val latStep = NEIGHBORHOOD_CELL_METERS / 111_320.0
        listOf(equator.latitude, oslo.latitude, sydney.latitude).forEach { lat ->
            val scaled = lat / latStep
            assertTrue("lat $lat not on grid", abs(scaled - round(scaled)) < 0.001)
        }
    }

    @Test
    fun `quantizeToNeighborhoodGrid stays on the globe near poles and antimeridian`() {
        val northPole = quantizeToNeighborhoodGrid(89.9999, 179.9999)
        val southPole = quantizeToNeighborhoodGrid(-89.9999, -179.9999)

        assertTrue(northPole.latitude in -90.0..90.0)
        assertTrue(northPole.longitude in -180.0..180.0)
        assertTrue(southPole.latitude in -90.0..90.0)
        assertTrue(southPole.longitude in -180.0..180.0)
    }

    @Test
    fun `applyGhostMode drops coords while paused and auto-resumes when expired`() {
        val point = GeoPoint(37.7749, -122.4194)

        val paused =
            applyGhostMode(
                location = point,
                mode = GhostMode.PAUSED,
                pausedUntilMs = 2_000L,
                nowMs = 1_500L,
                accuracyMetres = 8.0,
            )
        assertEquals(GhostMode.PAUSED, paused.effectiveMode)
        assertNull(paused.coordinates)
        assertNull(paused.accuracyMetres)
        assertEquals(2_000L, paused.effectivePausedUntilMs)
        assertFalse(paused.autoResumed)

        val resumed =
            applyGhostMode(
                location = point,
                mode = GhostMode.PAUSED,
                pausedUntilMs = 2_000L,
                nowMs = 2_000L,
                accuracyMetres = 8.0,
            )
        assertEquals(GhostMode.EXACT, resumed.effectiveMode)
        assertEquals(point, resumed.coordinates)
        assertEquals(8.0, resumed.accuracyMetres)
        assertNull(resumed.effectivePausedUntilMs)
        assertTrue(resumed.autoResumed)
    }

    @Test
    fun `applyGhostMode snaps neighborhood coords and sanitizes NaN accuracy`() {
        val point = GeoPoint(37.7749, -122.4194)
        val blurred =
            applyGhostMode(
                location = point,
                mode = GhostMode.NEIGHBORHOOD,
                pausedUntilMs = null,
                nowMs = 1_000L,
                accuracyMetres = Double.NaN,
            )

        assertEquals(GhostMode.NEIGHBORHOOD, blurred.effectiveMode)
        assertEquals(
            quantizeToNeighborhoodGrid(point.latitude, point.longitude),
            blurred.coordinates,
        )
        assertEquals(NEIGHBORHOOD_CELL_METERS, blurred.accuracyMetres)
        assertFalse(blurred.autoResumed)
    }

    @Test
    fun `evaluateLowBatteryTransition fires once below 12 percent and resets with hysteresis`() {
        assertEquals(
            LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = false),
            evaluateLowBatteryTransition(batteryPct = 12, isCharging = false, false),
        )
        assertEquals(
            LowBatteryEvaluation(shouldAlert = true, nextAlreadyAlerted = true),
            evaluateLowBatteryTransition(batteryPct = 11, isCharging = false, false),
        )
        assertEquals(
            LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = true),
            evaluateLowBatteryTransition(batteryPct = 15, isCharging = false, true),
        )
        assertEquals(
            LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = true),
            evaluateLowBatteryTransition(batteryPct = 20, isCharging = false, true),
        )
        assertEquals(
            LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = false),
            evaluateLowBatteryTransition(batteryPct = 21, isCharging = false, true),
        )
        assertEquals(
            LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = false),
            evaluateLowBatteryTransition(batteryPct = 5, isCharging = true, true),
        )
        assertEquals(
            LowBatteryEvaluation(shouldAlert = false, nextAlreadyAlerted = false),
            evaluateLowBatteryTransition(batteryPct = -1, isCharging = false, false),
        )
    }

    @Test
    fun `shouldNotifyAlert skips self-authored alerts except sirens targeting this device`() {
        val ownSos = alert("a1", AlertType.SOS_TRIGGERED, actorUid = "me", createdAtMs = 100L)
        val otherSos = alert("a2", AlertType.SOS_TRIGGERED, actorUid = "mom", createdAtMs = 100L)
        val selfSiren = alert("a3", AlertType.SIREN, "me", 100L, "me", targetDeviceId = "phone")
        val otherDeviceSiren = alert("a4", AlertType.SIREN, "me", 100L, "me", "tablet")
        val otherSiren = alert("a5", AlertType.SIREN, "dad", 100L, "mom", "phone")

        assertFalse(shouldNotifyAlert(ownSos, "me", "phone"))
        assertTrue(shouldNotifyAlert(otherSos, "me", "phone"))
        assertTrue(shouldNotifyAlert(selfSiren, "me", "phone"))
        assertFalse(shouldNotifyAlert(otherDeviceSiren, "me", "phone"))
        assertFalse(shouldNotifyAlert(otherSiren, "me", "phone"))
    }

    @Test
    fun `AlertDedupTracker seeds without replay, handles same-timestamp, and bounds seen IDs`() {
        val initial =
            listOf(
                alert("old-2", AlertType.LOW_BATTERY, "dad", 200L),
                alert("old-1", AlertType.LOW_BATTERY, "mom", 100L),
            )
        val seeded = AlertDedupTracker(maxSeenIds = 3).seedFromInitialSnapshot(initial)
        assertTrue(seeded.initialized)
        assertEquals(200L, seeded.watermarkMs)

        val (afterReconnect, unchanged) = seeded.filterAndRecordNew(initial)
        assertTrue(afterReconnect.isEmpty())
        assertEquals(seeded, unchanged)

        val incoming =
            listOf(
                alert("new-b", AlertType.SOS_TRIGGERED, "mom", 300L),
                alert("new-a", AlertType.LOW_BATTERY, "dad", 300L),
                alert("old-2", AlertType.LOW_BATTERY, "dad", 200L),
                alert("stale", AlertType.GEOFENCE_ENTER, "kid", 150L),
            )
        val (fresh, updated) = seeded.filterAndRecordNew(incoming)
        assertEquals(listOf("new-a", "new-b"), fresh.map { it.id })
        assertEquals(300L, updated.watermarkMs)
        assertEquals(listOf("old-2", "new-a", "new-b"), updated.seenIds)

        val (replayed, _) = updated.filterAndRecordNew(incoming)
        assertTrue(replayed.isEmpty())
    }

    private fun alert(
        id: String,
        type: AlertType,
        actorUid: String,
        createdAtMs: Long,
        targetUid: String? = null,
        targetDeviceId: String? = null,
    ): IncomingAlert = IncomingAlert(
        id = id,
        type = type,
        actorUid = actorUid,
        createdAtMs = createdAtMs,
        targetUid = targetUid,
        targetDeviceId = targetDeviceId,
    )
}
