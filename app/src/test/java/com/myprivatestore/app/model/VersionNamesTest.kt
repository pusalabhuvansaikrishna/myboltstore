package com.myprivatestore.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionNamesTest {

    @Test
    fun `version names are extracted from tags`() {
        assertEquals("1.2.0", VersionNames.fromTag("v1.2.0"))
        assertEquals("1.2.0", VersionNames.fromTag("1.2.0"))
        assertEquals("1.2.0", VersionNames.fromTag("geox-v1.2.0"))
        assertEquals("2.0.0-beta.1", VersionNames.fromTag("v2.0.0-beta.1"))
        assertEquals("7", VersionNames.fromTag("release-7"))
        assertEquals("latest", VersionNames.fromTag("latest"))
    }

    @Test
    fun `numeric comparison`() {
        assertTrue(VersionNames.compare("1.10", "1.9")!! > 0)
        assertEquals(0, VersionNames.compare("1.2", "1.2.0"))
        assertEquals(0, VersionNames.compare("v1.2.0", "1.2.0"))
        assertTrue(VersionNames.compare("1.2.0-beta", "1.2.0")!! < 0)
        assertEquals(0, VersionNames.compare("1.2.0+build5", "1.2.0"))
        assertNull(VersionNames.compare("latest", "1.0"))
        assertNull(VersionNames.compare(null, "1.0"))
    }
}
