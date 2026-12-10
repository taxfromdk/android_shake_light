package io.github.taxfromdk.shakelight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {

    @Test
    fun newerVersionsAreRecognised() {
        assertTrue(Updater.isNewer("1.8", "1.7"))
        assertTrue(Updater.isNewer("1.10", "1.9"))
        assertTrue(Updater.isNewer("2.0", "1.99"))
        assertTrue(Updater.isNewer("1.7.1", "1.7"))
    }

    @Test
    fun sameOrOlderVersionsAreNot() {
        assertFalse(Updater.isNewer("1.7", "1.7"))
        assertFalse(Updater.isNewer("1.7.0", "1.7"))
        assertFalse(Updater.isNewer("1.6", "1.7"))
        assertFalse(Updater.isNewer("1.9", "1.10"))
    }

    @Test
    fun versionIsReadFromTheReleaseUrl() {
        val base = "https://github.com/taxfromdk/android_shake_light/releases"
        assertEquals("1.8", Updater.versionFromReleaseUrl("$base/tag/v1.8"))
        assertEquals("2.0.1", Updater.versionFromReleaseUrl("$base/tag/2.0.1"))
        assertNull(Updater.versionFromReleaseUrl(base))
        assertNull(Updater.versionFromReleaseUrl("$base/tag/nightly"))
    }
}
