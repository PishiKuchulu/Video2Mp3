package com.v2m.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionNumbersTest {

    @Test
    fun parsesStrictVersionsWithOptionalVPrefix() {
        assertEquals(listOf(1, 0, 0), VersionNumbers.parse("v1.0.0"))
        assertEquals(listOf(2, 10, 3), VersionNumbers.parse("2.10.3"))
        assertEquals(listOf(1, 0, 0), VersionNumbers.parse("  v1.0.0  "))
    }

    @Test
    fun rejectsNonVersions() {
        assertNull(VersionNumbers.parse("latest"))
        assertNull(VersionNumbers.parse("v1.0"))
        assertNull(VersionNumbers.parse("v1.0.0.1"))
        assertNull(VersionNumbers.parse(""))
        assertNull(VersionNumbers.parse("release-1.0.0"))
    }

    @Test
    fun comparesNumericallyNotLexically() {
        assertTrue(VersionNumbers.isNewer("1.10.0", "1.9.9"))
        assertTrue(VersionNumbers.isNewer("v2.0.0", "1.99.99"))
        assertFalse(VersionNumbers.isNewer("1.0.0", "1.0.0"))
        assertFalse(VersionNumbers.isNewer("0.9.9", "1.0.0"))
        // Debug builds carry a suffix; the base version still compares.
        assertTrue(VersionNumbers.isNewer("1.0.1", "1.0.0-debug"))
    }

    @Test
    fun unparsableSortsBelowAnyVersion() {
        assertTrue(VersionNumbers.compare("1.0.0", "latest") > 0)
        assertTrue(VersionNumbers.compare("latest", "1.0.0") < 0)
        assertEquals(0, VersionNumbers.compare("latest", "nightly"))
    }
}
