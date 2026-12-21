package com.sippel.invoice

import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SheetScriptTest {
    private val c get() = RuntimeEnvironment.getApplication()

    @Test fun bundledScriptIsUpdatable() {
        val code = SheetScript.bundled(c)
        assertTrue(SheetScript.versionOf(code) >= 2)
        assertTrue("function update_(" in code && "function loadUpdate_(" in code && "function appPost(" in code)
    }

    @Test fun readsTheScriptsAnswer() {
        val old = SheetScript.parseStatus("""{"ok":true,"sheet":"Sippel"}""")!!
        assertFalse(old.updatable); assertEquals(1, old.version)
        val now = SheetScript.parseStatus("""{"ok":true,"sheet":"Sippel","version":3,"updatable":true,"codeError":""}""")!!
        assertTrue(now.updatable); assertEquals(3, now.version)
        assertTrue(now.text(3).startsWith("✓"))
        assertTrue("version 4" in now.text(4))
        assertNull(SheetScript.parseStatus("<html>Sign in</html>"))
    }

    @Test fun updateCarriesKeyVersionAndCode() {
        val b = SheetScript.body("abcdef0123456789abcd", "var SCRIPT_VERSION = 5;\nfunction x(){}")
        assertEquals("update", b.getString("action"))
        assertEquals(5, b.getInt("version"))
        assertEquals("abcdef0123456789abcd", b.getString("key"))
    }
}
