package com.karaoke.tv.domain

import com.karaoke.tv.data.local.Converters
import com.karaoke.tv.domain.model.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceIsolationTest {

    @Test
    fun sourceTypeContainsOnlyGoogleDriveAndLocalServer() {
        val names = SourceType.entries.map { it.name }.toSet()
        assertEquals(setOf("GOOGLE_DRIVE", "LOCAL_SERVER"), names)
        assertFalse(names.contains("RUTUBE"))
        assertFalse(names.contains("YOUTUBE"))
        assertFalse(names.contains("VK"))
    }

    @Test
    fun convertersSafelyIsolateAndMapLegacyValues() {
        val converters = Converters()
        assertEquals(SourceType.GOOGLE_DRIVE, converters.toSourceType("GOOGLE_DRIVE"))
        assertEquals(SourceType.LOCAL_SERVER, converters.toSourceType("LOCAL_SERVER"))
        assertEquals(SourceType.LOCAL_SERVER, converters.toSourceType("LOCAL"))
        // Obsolete sources safely fallback to GOOGLE_DRIVE without crash
        assertEquals(SourceType.GOOGLE_DRIVE, converters.toSourceType("RUTUBE"))
        assertEquals(SourceType.GOOGLE_DRIVE, converters.toSourceType("YOUTUBE"))
        assertTrue(converters.fromSourceType(SourceType.LOCAL_SERVER) == "LOCAL_SERVER")
    }
}
