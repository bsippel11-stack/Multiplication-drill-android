package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The updater reads the current version out of the release manifest. */
class UpdaterTest {
    @Test fun parsesManifest() {
        val r = Updater.parse("""{"versionCode":34,"versionName":"3.8","apk":"audiobooks/releases/Audiobooks.apk","notes":"hi"}""")!!
        assertEquals(34, r.code)
        assertEquals("3.8", r.name)
        assertEquals("hi", r.notes)
        assertTrue("builds a full raw URL from a repo-relative apk path", r.url.startsWith("https://raw.githubusercontent.com/") && r.url.endsWith("audiobooks/releases/Audiobooks.apk"))
    }
    @Test fun absoluteApkUrlKept() {
        assertEquals("https://x/y.apk", Updater.parse("""{"versionCode":1,"apk":"https://x/y.apk"}""")!!.url)
    }
    @Test fun rejectsIncomplete() {
        assertNull(Updater.parse("""{"versionName":"3.8"}"""))
        assertNull(Updater.parse("""{"versionCode":0,"apk":"a.apk"}"""))
    }
}
