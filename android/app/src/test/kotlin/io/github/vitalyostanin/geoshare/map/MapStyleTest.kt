package io.github.vitalyostanin.geoshare.map

import io.github.vitalyostanin.geoshare.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleTest {
    @Test
    fun `selects the light style for light mode and the dark style for dark mode`() {
        assertEquals(BuildConfig.MAP_STYLE_LIGHT_URL, mapStyleUrl(dark = false))
        assertEquals(BuildConfig.MAP_STYLE_DARK_URL, mapStyleUrl(dark = true))
        assertNotEquals(mapStyleUrl(dark = false), mapStyleUrl(dark = true))
        assertTrue(mapStyleUrl(dark = false).startsWith("https://"))
        assertTrue(mapStyleUrl(dark = true).startsWith("https://"))
    }
}
