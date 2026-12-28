package io.github.vitalyostanin.geoshare.collection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityLogModelTest {
    @Test
    fun `ActivityEventType parses known wire names and rejects unknown values`() {
        assertEquals(ActivityEventType.SIREN_CALLED, ActivityEventType.fromWireName("siren_called"))
        assertEquals(
            ActivityEventType.GEOFENCE_ENTER,
            ActivityEventType.fromWireName("geofence_enter"),
        )
        assertNull(ActivityEventType.fromWireName("chat_message"))
        assertNull(ActivityEventType.fromWireName(null))
    }

    @Test
    fun `filterActivityEntries narrows by category and preserves order`() {
        val privacy = entry("1", ActivityEventType.PRIVACY_CHANGED)
        val zone = entry("2", ActivityEventType.GEOFENCE_ENTER)
        val sos = entry("3", ActivityEventType.SOS_TRIGGERED)
        val battery = entry("4", ActivityEventType.LOW_BATTERY)
        val all = listOf(privacy, zone, sos, battery)

        assertEquals(all, filterActivityEntries(all, ActivityCategory.ALL))
        assertEquals(listOf(privacy), filterActivityEntries(all, ActivityCategory.PRIVACY))
        assertEquals(listOf(zone), filterActivityEntries(all, ActivityCategory.ZONES))
        assertEquals(listOf(sos), filterActivityEntries(all, ActivityCategory.SAFETY))
        assertEquals(listOf(battery), filterActivityEntries(all, ActivityCategory.BATTERY))
    }

    @Test
    fun `describeActivityEntry formats every event type into readable copy`() {
        assertEquals(
            "Mom switched to Neighborhood (~1 km)",
            describeActivityEntry(
                entry("1", ActivityEventType.PRIVACY_CHANGED, toMode = "neighborhood"),
                "Mom",
            ),
        )
        assertEquals(
            "Mom switched to Paused",
            describeActivityEntry(
                entry("2", ActivityEventType.PRIVACY_CHANGED, toMode = "paused"),
                "Mom",
            ),
        )
        assertEquals(
            "Mom switched to Exact location",
            describeActivityEntry(
                entry("3", ActivityEventType.PRIVACY_CHANGED, toMode = "exact"),
                "Mom",
            ),
        )
        assertEquals(
            "Alex triggered SOS",
            describeActivityEntry(entry("4", ActivityEventType.SOS_TRIGGERED), "Alex"),
        )
        assertEquals(
            "Alex marked SOS safe",
            describeActivityEntry(entry("5", ActivityEventType.SOS_RESOLVED), "Alex"),
        )
        assertEquals(
            "Sam's battery dropped to 11% (unplugged)",
            describeActivityEntry(
                entry("6", ActivityEventType.LOW_BATTERY, batteryPercent = 11),
                "Sam",
            ),
        )
        assertEquals(
            "Sam's battery dropped below 12% (unplugged)",
            describeActivityEntry(entry("7", ActivityEventType.LOW_BATTERY), "Sam"),
        )
        assertEquals(
            "Alex entered School",
            describeActivityEntry(
                entry("8", ActivityEventType.GEOFENCE_ENTER, zoneName = "School"),
                "Alex",
            ),
        )
        assertEquals(
            "Alex left zone_2",
            describeActivityEntry(
                entry("9", ActivityEventType.GEOFENCE_EXIT, zoneId = "zone_2"),
                "Alex",
            ),
        )
        assertEquals(
            "Dad rang Alex",
            describeActivityEntry(
                entry("10", ActivityEventType.SIREN_CALLED),
                "Dad",
                targetName = "Alex",
            ),
        )
        assertEquals(
            "Dad rang a family phone",
            describeActivityEntry(entry("11", ActivityEventType.SIREN_CALLED), "Dad"),
        )
        assertEquals(
            "Mom added Home",
            describeActivityEntry(
                entry("12", ActivityEventType.GEOFENCE_UPDATED, summary = "Mom added Home"),
                "Mom",
            ),
        )
        assertEquals(
            "Mom updated zone Home",
            describeActivityEntry(
                entry("13", ActivityEventType.GEOFENCE_UPDATED, zoneName = "Home"),
                "Mom",
            ),
        )
        assertEquals(
            "Sam joined the group",
            describeActivityEntry(entry("14", ActivityEventType.MEMBER_JOINED), "Sam"),
        )
        assertEquals(
            "Mom removed Alex",
            describeActivityEntry(
                entry("15", ActivityEventType.MEMBER_REMOVED),
                "Mom",
                targetName = "Alex",
            ),
        )
        assertEquals(
            "Mom removed a member",
            describeActivityEntry(entry("16", ActivityEventType.MEMBER_REMOVED), "Mom"),
        )
    }

    @Test
    fun `clipActivitySummary enforces firestore rule cap`() {
        val clipped = clipActivitySummary("  " + "a".repeat(200))
        assertEquals(ACTIVITY_SUMMARY_MAX_LENGTH, clipped.length)
        assertTrue(clipped.all { it == 'a' })
    }

    private fun entry(
        id: String,
        type: ActivityEventType,
        toMode: String? = null,
        batteryPercent: Int? = null,
        zoneId: String? = null,
        zoneName: String? = null,
        summary: String? = null,
    ): ActivityLogEntry = ActivityLogEntry(
        id = id,
        eventType = type,
        actorUid = "u1",
        createdAtMs = 1_000L,
        toMode = toMode,
        batteryPercent = batteryPercent,
        zoneId = zoneId,
        zoneName = zoneName,
        summary = summary,
    )
}
