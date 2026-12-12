package com.artur282.fin.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tag comparison that decides whether GitHub offers a newer Android build. */
class SemverTest {

    @Test
    fun parsesTagsWithAndWithoutTheVPrefix() {
        assertEquals(Semver(1, 2, 3), parseSemver("v1.2.3"))
        assertEquals(Semver(1, 2, 3), parseSemver("1.2.3"))
        assertEquals(Semver(1, 2, 3), parseSemver("  V1.2.3  "))
        assertEquals(Semver(0, 0, 1), parseSemver("0.0.1"))
    }

    @Test
    fun rejectsTagsThatAreNotAStrictTriple() {
        assertNull(parseSemver(""))
        assertNull(parseSemver("latest"))
        assertNull(parseSemver("v1.2"))
        assertNull(parseSemver("v1.2.3.4"))
        assertNull(parseSemver("v1.2.3-beta"))
        assertNull(parseSemver("v1.2.3+build"))
        assertNull(parseSemver("v-1.2.3"))
        assertNull(parseSemver("vv1.2.3"))
    }

    @Test
    fun comparesEachNumericComponent() {
        assertTrue(Semver(0, 9, 9) < Semver(0, 10, 0))
        assertTrue(Semver(1, 0, 0) < Semver(1, 0, 1))
        assertTrue(Semver(1, 9, 0) < Semver(1, 10, 0))
        assertTrue(Semver(1, 10, 0) < Semver(2, 0, 0))
        assertEquals(0, Semver(1, 2, 3).compareTo(Semver(1, 2, 3)))
        assertEquals("1.2.3", Semver(1, 2, 3).toString())
    }

    @Test
    fun anUpdateIsOnlyOfferedForAStrictlyNewerTag() {
        assertTrue(isNewerVersion("0.1.0", "v0.2.0"))
        assertTrue(isNewerVersion("0.1.0", "v0.1.1"))
        assertTrue(isNewerVersion("1.9.9", "v1.10.0"))
        assertTrue(isNewerVersion("0.1.0", "0.2.0"))
        assertFalse(isNewerVersion("0.2.0", "v0.2.0"))
        assertFalse(isNewerVersion("0.2.0", "v0.1.9"))
        assertFalse(isNewerVersion("0.2.0", "not-a-version"))
        assertFalse(isNewerVersion("not-a-version", "v9.9.9"))
    }
}