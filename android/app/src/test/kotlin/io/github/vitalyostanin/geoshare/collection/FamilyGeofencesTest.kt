package io.github.vitalyostanin.geoshare.collection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyGeofencesTest {
    private val homeCenter = GeoPoint(37.7749, -122.4194)
    private val home =
        NamedGeofence(
            id = "zone_1",
            name = "Home",
            latitude = homeCenter.latitude,
            longitude = homeCenter.longitude,
            radiusMetres = 150.0,
            enabled = true,
        )

    @Test
    fun `clampRadius and exit radius apply bounds, defaults, and hysteresis`() {
        assertEquals(100.0, clampRadius(10.0), 1e-9)
        assertEquals(2_000.0, clampRadius(9_999.0), 1e-9)
        assertEquals(150.0, clampRadius(Double.NaN), 1e-9)
        assertEquals(150.0, clampRadius(Double.POSITIVE_INFINITY), 1e-9)
        assertEquals(400.0, clampRadius(400.0), 1e-9)

        // Small radius uses 30 m floor; large radius uses 15% fraction.
        assertEquals(180.0, geofenceExitRadiusMeters(150.0), 1e-9)
        assertEquals(1_150.0, geofenceExitRadiusMeters(1_000.0), 1e-9)
    }

    @Test
    fun `slots, name sanitization, and point validation respect rules limits`() {
        assertEquals("zone_1", nextAvailableZoneSlot(emptyList()))
        assertEquals("zone_3", nextAvailableZoneSlot(listOf("zone_1", "zone_2", "zone_4")))
        assertNull(nextAvailableZoneSlot(GEOFENCE_SLOT_IDS))

        assertTrue(isValidZoneSlotId("zone_1"))
        assertTrue(isValidZoneSlotId("zone_5"))
        assertFalse(isValidZoneSlotId("zone_6"))
        assertFalse(isValidZoneSlotId("home"))

        assertNull(sanitizeZoneName("   "))
        assertEquals("Home", sanitizeZoneName("  Home  "))
        assertEquals(60, sanitizeZoneName("x".repeat(80))?.length)

        assertTrue(isValidGeoPoint(homeCenter))
        assertFalse(isValidGeoPoint(GeoPoint(91.0, 0.0)))
        assertFalse(isValidGeoPoint(GeoPoint(0.0, Double.NaN)))
        assertEquals(0.0, haversineDistanceMeters(homeCenter, homeCenter), 1e-9)
    }

    @Test
    fun `hysteresis prevents GPS boundary flapping between radius and exit threshold`() {
        val at100m = pointNorthOf(homeCenter, 100.0)
        val at165m = pointNorthOf(homeCenter, 165.0)
        val at190m = pointNorthOf(homeCenter, 190.0)

        val (enterEvents, insideState) =
            evaluateGeofenceTransitions(
                location = at100m,
                zones = listOf(home),
                state = GeofenceDetectorState(),
                nowMs = 1_000L,
                ghostMode = GhostMode.EXACT,
            )
        assertEquals(listOf(GeofenceEventType.ENTER), enterEvents.map { it.eventType })
        assertTrue("zone_1" in insideState.insideZoneIds)

        // 165 m lies inside the 150..180 m hysteresis deadband: must NOT exit.
        val (flapEvents, stillInside) =
            evaluateGeofenceTransitions(
                location = at165m,
                zones = listOf(home),
                state = insideState,
                nowMs = 60_000L,
                ghostMode = GhostMode.EXACT,
            )
        assertTrue(flapEvents.isEmpty())
        assertTrue("zone_1" in stillInside.insideZoneIds)

        // 190 m exceeds 180 m exit threshold: emits EXIT.
        val (exitEvents, outsideState) =
            evaluateGeofenceTransitions(
                location = at190m,
                zones = listOf(home),
                state = stillInside,
                nowMs = 120_000L,
                ghostMode = GhostMode.EXACT,
            )
        assertEquals(listOf(GeofenceEventType.EXIT), exitEvents.map { it.eventType })
        assertFalse("zone_1" in outsideState.insideZoneIds)
    }

    @Test
    fun `per-zone per-event cooldown blocks repeated alerts within 180s`() {
        val outside = pointNorthOf(homeCenter, 220.0)
        val (firstEnter, s1) =
            evaluateGeofenceTransitions(
                homeCenter,
                listOf(home),
                GeofenceDetectorState(),
                0L,
                GhostMode.EXACT,
            )
        assertEquals(1, firstEnter.size)

        val (firstExit, s2) =
            evaluateGeofenceTransitions(outside, listOf(home), s1, 10_000L, GhostMode.EXACT)
        assertEquals(1, firstExit.size)

        // Re-enter at 179s (< 180s cooldown): state becomes inside, alert suppressed.
        val (suppressedEnter, s3) =
            evaluateGeofenceTransitions(homeCenter, listOf(home), s2, 179_000L, GhostMode.EXACT)
        assertTrue(suppressedEnter.isEmpty())
        assertTrue("zone_1" in s3.insideZoneIds)

        // Leave again and re-enter at 180s (>= cooldown): alert fires again.
        val (_, s4) =
            evaluateGeofenceTransitions(outside, listOf(home), s3, 179_500L, GhostMode.EXACT)
        val (secondEnter, _) =
            evaluateGeofenceTransitions(homeCenter, listOf(home), s4, 180_000L, GhostMode.EXACT)
        assertEquals(listOf(GeofenceEventType.ENTER), secondEnter.map { it.eventType })
    }

    @Test
    fun `paused ghost mode suppresses transitions and leaves state frozen`() {
        val initial = GeofenceDetectorState(insideZoneIds = setOf("zone_1"))
        val farAway = pointNorthOf(homeCenter, 500.0)

        val (events, next) =
            evaluateGeofenceTransitions(farAway, listOf(home), initial, 500_000L, GhostMode.PAUSED)
        assertTrue(events.isEmpty())
        assertEquals(initial, next)

        val (osEvent, osNext) =
            evaluateOsGeofenceCrossing(
                home,
                GeofenceEventType.EXIT,
                initial,
                500_000L,
                GhostMode.PAUSED,
            )
        assertNull(osEvent)
        assertEquals(initial, osNext)
    }

    @Test
    fun `invalid locations, disabled zones, and invalid zone ids are ignored safely`() {
        val disabled = home.copy(id = "zone_2", enabled = false)
        val invalidSlot = home.copy(id = "zone_6")
        val badCoords = home.copy(id = "zone_3", latitude = 99.0)
        val prev = GeofenceDetectorState(insideZoneIds = setOf("zone_2"))

        val (badLocEvents, badLocState) =
            evaluateGeofenceTransitions(
                GeoPoint(95.0, 0.0),
                listOf(home),
                prev,
                0L,
                GhostMode.EXACT,
            )
        assertTrue(badLocEvents.isEmpty())
        assertEquals(prev, badLocState)

        val (events, next) =
            evaluateGeofenceTransitions(
                homeCenter,
                listOf(disabled, invalidSlot, badCoords),
                prev,
                1_000L,
                GhostMode.EXACT,
            )
        assertTrue(events.isEmpty())
        assertTrue(next.insideZoneIds.isEmpty())
    }

    @Test
    fun `evaluateOsGeofenceCrossing handles duplicates, cooldowns, and state transitions`() {
        val (enter, s1) =
            evaluateOsGeofenceCrossing(
                home,
                GeofenceEventType.ENTER,
                GeofenceDetectorState(),
                1_000L,
                GhostMode.EXACT,
            )
        assertNotNull(enter)
        assertTrue("zone_1" in s1.insideZoneIds)

        val (dupEnter, s2) =
            evaluateOsGeofenceCrossing(home, GeofenceEventType.ENTER, s1, 5_000L, GhostMode.EXACT)
        assertNull(dupEnter)
        assertEquals(s1, s2)

        val (exit, s3) =
            evaluateOsGeofenceCrossing(home, GeofenceEventType.EXIT, s2, 10_000L, GhostMode.EXACT)
        assertNotNull(exit)
        assertFalse("zone_1" in s3.insideZoneIds)

        val (dupExit, _) =
            evaluateOsGeofenceCrossing(home, GeofenceEventType.EXIT, s3, 15_000L, GhostMode.EXACT)
        assertNull(dupExit)

        val (cooledEnter, _) =
            evaluateOsGeofenceCrossing(home, GeofenceEventType.ENTER, s3, 50_000L, GhostMode.EXACT)
        assertNull(cooledEnter)
    }

    @Test
    fun `seedInsideZones marks zones containing current point without emitting alerts`() {
        val far = home.copy(id = "zone_2", latitude = 37.80)
        val seeded = seedInsideZones(homeCenter, listOf(home, far), GeofenceDetectorState())
        assertEquals(setOf("zone_1"), seeded.insideZoneIds)

        val unchanged = seedInsideZones(GeoPoint(95.0, 0.0), listOf(home), seeded)
        assertEquals(seeded, unchanged)
    }

    private fun pointNorthOf(origin: GeoPoint, meters: Double): GeoPoint =
        GeoPoint(origin.latitude + meters / 111_320.0, origin.longitude)
}
