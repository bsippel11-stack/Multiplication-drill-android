package com.bsippel.audiobooks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The "Use Google Books only" test switch turns Claude off even with a key saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleOnlyTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun clean() { app.getSharedPreferences("settings", 0).edit().clear().commit() }

    @Test fun switchChoosesGoogleBooks() {
        val s = Settings(app)
        assertFalse("no key, no Claude", Sync.usesClaude(s))
        s.apiKey = "sk-ant-test"
        assertTrue("key set, Claude on", Sync.usesClaude(s))
        s.googleOnly = true
        assertFalse("switch on, Claude off even with a key", Sync.usesClaude(s))
        assertEquals("sk-ant-test", s.apiKey)   // key is kept, just skipped
        s.googleOnly = false
        assertTrue(Sync.usesClaude(s))
    }
    private fun assertEquals(a: String, b: String) = org.junit.Assert.assertEquals(a, b)
}
