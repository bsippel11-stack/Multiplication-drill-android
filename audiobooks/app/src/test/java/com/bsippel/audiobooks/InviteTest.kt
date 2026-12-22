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
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InviteTest {

    @Test fun locksTheLoginButNotTheClaudeKey() {
        val app = RuntimeEnvironment.getApplication()
        val mine = Settings(app).apply {
            host = "box.example"; user = "brett"; password = "hunter2-secret"; apiKey = "sk-ant-api03-mine"
            rtSocket = "/home/brett/.config/rtorrent/rtorrent.sock"; rtWatch = "/home/brett/watch"; profile = "Brett"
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

        try { Invite.unlock(file, "wrong-pass-1234"); fail() } catch (e: Invite.WrongPassphrase) {}
        try { Invite.unlock("<html><body>Synology</body></html>", pass); fail() } catch (e: Invite.NotAnInvite) {
            assertTrue(e.message!!.contains("web page"))
        }
    }

    /** A Synology share link opens a page; the app then tries the share's direct download. */
    @Test fun followsASynologyShareToTheFile() {
        val invite = Invite.lock(org.json.JSONObject().put("host", "h").put("user", "u").put("password", "p"), "abcd-efgh-jkmn")
        val srv = ServerSocket(0)
        val seen = mutableListOf<String>()
        thread(isDaemon = true) {
            repeat(3) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: return@thread
                sock.use { s ->
                    val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val path = req.split(' ').getOrElse(1) { "/" }
                    synchronized(seen) { seen += path }
                    val (code, body) = when {
                        path.startsWith("/s/") -> "302 Found\r\nLocation: /sharing/AbC123" to ""
                        path.startsWith("/sharing/") -> "200 OK" to "<html><body>Shared file: invite</body></html>"
                        path.startsWith("/fsdownload/AbC123/") -> "200 OK" to invite
                        else -> "404 Not Found" to ""
                    }
                    val b = body.toByteArray()
                    s.getOutputStream().write(("HTTP/1.1 $code\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray() + b)
                }
            }
        }
        val got = Invite.fetch("http://127.0.0.1:${srv.localPort}/s/AbC123") {}
        srv.close()
        assertEquals("h", Invite.unlock(got, "abcd-efgh-jkmn").getString("host"))
        assertEquals(listOf("/s/AbC123", "/sharing/AbC123", "/fsdownload/AbC123/invite"), seen)
    }
}
