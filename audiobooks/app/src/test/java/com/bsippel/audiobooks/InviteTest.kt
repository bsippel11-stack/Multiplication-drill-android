package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.LEGACY)
class InviteTest {

    @Test fun locksTheLoginButNotTheClaudeKey() {
        val app = RuntimeEnvironment.getApplication()
        val mine = Settings(app).apply {
            host = "box.example"; user = "brett"; password = "hunter2-secret"; apiKey = "sk-ant-api03-mine"
            rtSocket = "/home/brett/.config/rtorrent/rtorrent.sock"; rtWatch = "/home/brett/watch"; profile = "Brett"; includeMain = true
        }
        val pass = Invite.newPassphrase()
        assertTrue(pass.matches(Regex("[a-z2-9]{4}(-[a-z2-9]{4}){3}")))
        val file = Invite.lock(Invite.contents(mine), pass)
        assertFalse(file.contains("hunter2")); assertFalse(file.contains("sk-ant")); assertFalse(file.contains("box.example"))

        val o = Invite.unlock(file, pass)
        assertFalse(o.has("apiKey"))
        // The friend's phone: its own key (none) and its own profile.
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        val friend = Settings(app)
        Invite.apply(friend, o, "Mike")
        assertEquals("box.example", friend.host); assertEquals("hunter2-secret", friend.password)
        assertEquals("/home/brett/watch", friend.rtWatch)
        assertEquals("", friend.apiKey)
        assertEquals("downloads/rtorrent/Mike", friend.booksFolder)
        assertTrue("includeMain carries through the invite", friend.includeMain)

        try { Invite.unlock(file, "wrong-pass-1234"); fail() } catch (e: Invite.WrongPassphrase) {}
        try { Invite.unlock("just some text", pass); fail() } catch (e: Invite.NotAnInvite) {}
    }

    /** A phone set up from an invite never shows the login: Settings hides it and reports blank it out. */
    @Test fun anInvitedPhoneNeverShowsTheLogin() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        val s = Settings(app)
        Invite.apply(s, org.json.JSONObject().put("host", "lw903.usbx.me").put("user", "bsippel11").put("password", "hunter2-secret")
            .put("rtSocket", "https://bsippel11.lw903.usbx.me/RPC2"), "Mike")
        assertTrue(s.managed)
        val hidden = s.hide("connect bsippel11@lw903.usbx.me:22 via https://bsippel11.lw903.usbx.me/RPC2, /home/bsippel11/x, hunter2-secret")
        assertFalse(hidden.contains("bsippel11")); assertFalse(hidden.contains("usbx")); assertFalse(hidden.contains("hunter2"))

        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val a = org.robolectric.Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) +
            ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val shown = all(a.window.decorView).filterIsInstance<android.widget.TextView>().joinToString("\n") { "${it.text} ${it.hint ?: ""}" }
        assertFalse(shown.contains("lw903")); assertFalse(shown.contains("bsippel11")); assertFalse(shown.contains("hunter2"))
        assertTrue(shown.contains("Set up from an invite"))
        assertFalse(shown.contains("Make an invite"))

        // Reports blank it out too.
        Problems.install(a)
        assertFalse(Problems.report("test", java.net.UnknownHostException("lw903.usbx.me")).contains("lw903"))
        s.forgetServer()
        assertFalse(s.managed); assertEquals("", s.password)
    }
}
