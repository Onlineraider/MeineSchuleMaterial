package app.meineschule.expressive

import app.meineschule.expressive.update.Updater
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class UpdaterTest {
    @Test fun parse() { assertEquals(listOf(1, 2, 3), Updater.parse("v1.2.3")); assertEquals(listOf(0, 1, 1), Updater.parse("0.1.1-debug")); assertEquals(listOf(2, 0, 0), Updater.parse("2")) }
    @Test fun newer() { assertTrue(Updater.isNewer("v0.2.0", "0.1.9")); assertTrue(Updater.isNewer("1.0.0", "0.99.99")); assertFalse(Updater.isNewer("0.1.1", "0.1.1-debug")); assertFalse(Updater.isNewer("0.1.0", "0.1.1")) }
    @Test fun notes() { assertEquals("", Updater.cleanNotes("Version 0.0.7 (versionCode 7).\n\nSignatur: V2\nInstallation: x\n\n**Full Changelog**: u")); assertEquals("Neu: Updater", Updater.cleanNotes("Neu: Updater\n\nSignatur: V2")) }
}
