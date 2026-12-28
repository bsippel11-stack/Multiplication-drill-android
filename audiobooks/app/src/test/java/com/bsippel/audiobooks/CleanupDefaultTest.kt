package com.bsippel.audiobooks

import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Deleting books off the seedbox must be OFF unless the user turns it on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CleanupDefaultTest {
    @Test fun seedboxCleanupIsOffByDefault() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        assertFalse("the app must not delete seedbox files unless asked", Settings(app).cleanup)
    }
}
