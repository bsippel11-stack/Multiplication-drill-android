package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TorrentsTest {

    /** What rTorrent sends back for d.multicall2, headers and all. */
    private val listAnswer = ("Status: 200 OK\r\nContent-Type: text/xml\r\nContent-Length: 999\r\n\r\n" +
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<methodResponse>\n<params>\n<param><value><array><data>\n" +
        "<value><array><data>\n<value><string>AAAA1111</string></value>\n<value><string>The War Game 5</string></value>\n" +
        "<value><string>/home/brett/downloads/rtorrent/The War Game 5</string></value>\n<value><i8>1</i8></value>\n" +
        "<value><i8>0</i8></value>\n<value><i8>1000</i8></value>\n<value><i8>450</i8></value>\n</data></array></value>\n" +
        "<value><array><data>\n<value><string>BBBB2222</string></value>\n<value><string>Homecoming &amp; More.m4b</string></value>\n" +
        "<value><string>/home/brett/downloads/rtorrent</string></value>\n<value><i8>0</i8></value>\n" +
        "<value><i8>1</i8></value>\n<value><i8>2000</i8></value>\n<value><i8>2000</i8></value>\n</data></array></value>\n" +
        "</data></array></value></param>\n</params>\n</methodResponse>\n").toByteArray()

    @Test fun readsTheTorrentList() {
        @Suppress("UNCHECKED_CAST")
        val rows = XmlRpc.parse(XmlRpc.body(listAnswer)) as List<List<Any?>>
        assertEquals(2, rows.size)
        assertEquals("Homecoming & More.m4b", rows[1][1])
        assertEquals(450L, rows[0][6])
    }

    @Test fun faultsBecomeErrors() {
        val xml = "<?xml version=\"1.0\"?><methodResponse><fault><value><struct>" +
            "<member><name>faultCode</name><value><i4>-506</i4></value></member>" +
            "<member><name>faultString</name><value><string>Method 'x' not defined</string></value></member>" +
            "</struct></value></fault></methodResponse>"
        try { XmlRpc.parse(xml); fail() } catch (e: XmlRpc.Fault) { assertTrue(e.message!!.contains("not defined")) }
    }

    @Test fun requestsAreScgiFramed() {
        val body = XmlRpc.request("load.start", "", "magnet:?xt=urn:btih:abc&dn=A<B", RTorrent.setDir("/home/b/dl/Brett"))
        assertTrue(body.contains("<string>magnet:?xt=urn:btih:abc&amp;dn=A&lt;B</string>"))
        assertTrue(body.contains("d.directory.set=&quot;") || body.contains("d.directory.set=\"/home/b/dl/Brett\""))
        val framed = XmlRpc.scgi(body).toString(Charsets.UTF_8)
        val len = framed.substringBefore(':').toInt()
        val headers = framed.substring(framed.indexOf(':') + 1, framed.indexOf(':') + 1 + len)
        assertTrue(headers.startsWith("CONTENT_LENGTH\u0000${body.toByteArray().size}\u0000SCGI\u00001\u0000"))
        assertTrue(framed.endsWith(",$body"))
        assertTrue(XmlRpc.request("load.raw_start", "", XmlRpc.Raw(byteArrayOf(1, 2, 3))).contains("<base64>AQID</base64>"))
    }

    @Test fun findsTheSocketAndWatchFolderInTheConfig() {
        val out = """
            HOME=/home/brett
            FILE=/home/brett/.config/rtorrent/rtorrent.rc
            directory.default.set = ~/downloads/rtorrent
            session.path.set = ~/.config/rtorrent/session
            # network.scgi.open_port = 127.0.0.1:5000
            network.scgi.open_local = ~/.config/rtorrent/rtorrent.sock
            schedule2 = watch_directory,5,5,load.start=~/watch/rtorrent/*.torrent
            SOCKET=/home/brett/.config/rtorrent/rtorrent.sock
        """.trimIndent()
        assertEquals("/home/brett/.config/rtorrent/rtorrent.sock" to "/home/brett/watch/rtorrent", RTorrent.discover(out))
        // A port instead of a socket; the newer watch syntax.
        assertEquals("127.0.0.1:5000" to "/home/brett/watch",
            RTorrent.discover("HOME=/home/brett\nnetwork.scgi.open_port = 127.0.0.1:5000\ndirectory.watch.added = \"~/watch/\", load.start\n"))
        // Nothing in the config, but a socket lying around.
        assertEquals("/home/brett/.local/rtorrent/rpc.socket" to "",
            RTorrent.discover("HOME=/home/brett\nSOCKET=/home/brett/.local/share/other.sock\nSOCKET=/home/brett/.local/rtorrent/rpc.socket\n"))
        assertEquals("127.0.0.1" to 5000, RTorrent.tcp("127.0.0.1:5000"))
        assertEquals(null, RTorrent.tcp("/home/b/x.sock"))
    }

    @Test fun rtorrentDecidesWhatsFinished() {
        fun f(path: String) = Found(Scan.id(path), path, true, listOf(RemoteFile("$path/a.mp3", 10, 0)), null, Names.guess(Scan.name(path), null))
        val a = f("downloads/rtorrent/The War Game 5")     // torrent still running, though quiet for a while
        val b = f("downloads/rtorrent/Pack/Book One")      // inside a finished pack torrent, changed a minute ago
        val c = f("downloads/rtorrent/Copied by hand")     // no torrent: keeps the scan's call
        val ts = listOf(
            Torrent("A", "The War Game 5", "/home/brett/downloads/rtorrent/The War Game 5", false, 1000, 450),
            Torrent("P", "Pack", "/home/brett/downloads/rtorrent/Pack", true, 10, 10))
        val abs = { p: String -> "/home/brett/$p" }
        val (ready, wait) = Sync.split(listOf(a, c), listOf(b), ts, abs)
        assertEquals(listOf(c, b), ready)
        assertEquals(listOf(a), wait)
        assertEquals(listOf(a, c) to listOf(b), Sync.split(listOf(a, c), listOf(b), null, abs))
        assertTrue(Sync.matches("/home/brett/downloads/rtorrent/Pack/Book One", ts[1]))
        assertFalse(Sync.matches("/home/brett/downloads/rtorrent/Pack 2", ts[1]))
        assertEquals(45, ts[0].percent)
    }

    @Test fun magnetLinksAndTorrentFiles() {
        val m = "magnet:?xt=urn:btih:0123456789abcdef&dn=The+War+Game+6%3A+Home&tr=udp%3A%2F%2Ft"
        assertEquals(m, Magnet.find("Look at this: $m thanks"))
        assertEquals("The War Game 6: Home", Magnet.name(m))
        assertEquals("d10:magnet-uri${m.length}:${m}e", String(Magnet.asTorrentFile(m)))
        val t = "d8:announce3:abc4:infod6:lengthi5e4:name10:Book 1.m4b12:piece lengthi1eee".toByteArray()
        assertTrue(Magnet.looksLikeTorrent(t))
        assertEquals("Book 1.m4b", Magnet.torrentName(t))
        assertFalse(Magnet.looksLikeTorrent("hello".toByteArray()))
        assertEquals("A_B (1)", Magnet.safeFile("A/B (1)"))
    }

    @Test fun profilesGetTheirOwnFolder() {
        assertEquals("Brett_S", Settings.cleanProfile(" Brett S. "))
        assertEquals("", Settings.cleanProfile("../"))
    }

    /** Ultra.cc: rTorrent's control at https://user.server.usbx.me/RPC2, behind the ruTorrent login. */
    @Test fun talksToTheRpcWebAddress() {
        assertEquals("https://bsippel11.lw903.usbx.me/RPC2", RTorrent.ultraRpc("lw903.usbx.me", "bsippel11"))
        assertEquals(null, RTorrent.ultraRpc("example.com", "x"))
        val srv = java.net.ServerSocket(0)
        val auths = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        kotlin.concurrent.thread(isDaemon = true) {
            repeat(2) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: return@thread
                sock.use { s ->
                    val ins = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(ins.read().toChar())
                    val len = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                    bodies += String(ByteArray(len).also { b -> var r = 0; while (r < len) r += ins.read(b, r, len - r) })
                    val auth = Regex("(?i)authorization: Basic (\\S+)").find(head)?.groupValues?.get(1).orEmpty()
                    auths += String(java.util.Base64.getDecoder().decode(auth))
                    val ok = auths.last() == "bsippel11:rt-pass"
                    val xml = String(listAnswer).substringAfter("\r\n\r\n").toByteArray()
                    s.getOutputStream().write((if (ok) "HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nContent-Length: ${xml.size}\r\n\r\n"
                        else "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n").toByteArray() + if (ok) xml else ByteArray(0))
                }
            }
        }
        val url = "http://127.0.0.1:${srv.localPort}/RPC2"
        val list = RTorrent(null, url, {}, "bsippel11", "rt-pass").list()
        assertEquals(2, list.size)
        assertEquals("/home/brett/downloads/rtorrent/The War Game 5", list[0].path)
        assertEquals("/home/brett/downloads/rtorrent/Homecoming & More.m4b", list[1].path)
        assertTrue(bodies[0].contains("<methodName>d.multicall2</methodName>"))
        try { RTorrent(null, url, {}, "bsippel11", "wrong").list(); fail() } catch (e: RTorrent.WebLoginRefused) {
            assertTrue(e.message!!.contains("ruTorrent username and password"))
        }
        srv.close()
    }

    /** Brett sees his folder and the old books in the main folder, never Mike's folder. */
    @Test fun otherProfilesFoldersStayHidden() {
        val all = listOf(
            RemoteFile("downloads/rtorrent/Old Book/a.mp3", 1, 0),
            RemoteFile("downloads/rtorrent/Brett/.audiobooks-profile", 1, 0),
            RemoteFile("downloads/rtorrent/Brett/New Book.m4b", 1, 0),
            RemoteFile("downloads/rtorrent/Mike/.audiobooks-profile", 1, 0),
            RemoteFile("downloads/rtorrent/Mike/His Book.m4b", 1, 0),
            RemoteFile("downloads/rtorrent/Mikey Book/b.mp3", 1, 0))
        val (files, others) = Sync.visible(all, true, "downloads/rtorrent/Brett")
        assertEquals(listOf("downloads/rtorrent/Old Book/a.mp3", "downloads/rtorrent/Brett/New Book.m4b", "downloads/rtorrent/Mikey Book/b.mp3"), files.map { it.path })
        assertEquals(listOf("downloads/rtorrent/Mike"), others)
        // No profile (the whole folder, as before): everything but the marker files.
        assertEquals(4, Sync.visible(all, false, "downloads/rtorrent").first.size)
    }
}
