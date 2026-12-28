package com.bsippel.audiobooks

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The seedbox password must show as dots unless "Show password" is on (it was leaking as plain text). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PasswordMaskTest {
    @Test fun passwordIsMaskedByDefault() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        Settings(app).apply { host = "h"; user = "u"; password = "SuperSecret123" }   // non-managed: the login fields show
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val fields = ArrayList<EditText>()
        fun walk(v: View) { if (v is EditText) fields.add(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(a.window.decorView)
        val pw = fields.firstOrNull { it.text.toString() == "SuperSecret123" }
        assertNotNull("the password field is on screen", pw)
        assertTrue("password is masked by default", pw!!.transformationMethod is android.text.method.PasswordTransformationMethod)
    }
}
