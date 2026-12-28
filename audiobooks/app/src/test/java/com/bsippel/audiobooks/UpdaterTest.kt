package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The updater reads the version number out of a release's APK asset name. */
class UpdaterTest {
    @Test fun readsVersionCodeFromAssetName() {
        assertEquals(32, Updater.codeOf("Audiobooks-32.apk"))
        assertEquals(7, Updater.codeOf("Audiobooks-7.apk"))
        assertNull(Updater.codeOf("Audiobooks.apk"))
        assertNull(Updater.codeOf("notes.txt"))
        assertNull(Updater.codeOf("audiobooks-32.apk"))  // case matters, avoids false matches
    }
}
