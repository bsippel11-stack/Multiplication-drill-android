package com.bsippel.audiobooks

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Against a real SFTP server running in the test, laid out like the seedbox. */
class ServerTest {
    private lateinit var sshd: SshServer
    private lateinit var root: File
    private lateinit var keyFile: File

    @Before fun start() {
        // The test runs next to Android's library stubs; tell the SSH server it's on a normal computer.
        System.setProperty("org.apache.sshd.androidMode", "false")
        System.setProperty("org.apache.sshd.dalvikMachine", "false")
        root = Files.createTempDirectory("seedbox").toFile()
        keyFile = File.createTempFile("hostkey", ".ser").apply { delete() }
        val dl = File(root, "downloads/rtorrent").apply { mkdirs() }
        File(dl, "Kade Harmon - Runesmith's Awakening.m4b").writeBytes(ByteArray(300_000) { (it % 251).toByte() })
        File(dl, "Kade Harmon - Runesmith's Awakening.m4b.meta").writeText("meta")
        File(dl, "August Aird - The War Game, Book 5").mkdirs()
        File(dl, "August Aird - The War Game, Book 5/part 1.mp3").writeBytes(ByteArray(5000))
        File(dl, "August Aird - The War Game, Book 5/cover.jpg").writeBytes(ByteArray(2000))
        sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"; port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(keyFile.toPath())
            setPasswordAuthenticator { u, p, _ -> u == "brett" && p == "secret" }
            subsystemFactories = listOf(SftpSubsystemFactory())
            // Like the seedbox: it hangs up after a few wrong tries ("Too many authentication failures").
            org.apache.sshd.core.CoreModuleProperties.MAX_AUTH_REQUESTS.set(this, 3)
            fileSystemFactory = VirtualFileSystemFactory(root.toPath())
            start()
        }
    }

    @After fun stop() { sshd.stop(true); root.deleteRecursively(); keyFile.delete() }

    private var saved = ""
    private fun open(password: String = "secret", key: String = saved) =
        Server.open("127.0.0.1", sshd.port, "brett", password, key, { saved = it })

    @Test fun listsDownloadsAndResumes() {
        open().use { s ->
            val all = s.listAll("downloads/rtorrent")
            assertEquals(4, all.size)
            val (books, _) = Scan.books("downloads/rtorrent", all, System.currentTimeMillis() / 1000 + 3600)
            assertEquals(2, books.size)
            val m4b = all.first { it.path.endsWith(".m4b") }
            val local = File.createTempFile("book", ".m4b")
            // An earlier download that stopped partway: it carries on from there.
            local.writeBytes(File(root, m4b.path).readBytes().copyOf(100_000))
            var seen = 0L
            s.download(m4b.path, m4b.size, local) { seen = it; true }
            assertEquals(300_000, local.length())
            assertEquals(300_000, seen)
            assertTrue(File(root, m4b.path).readBytes().contentEquals(local.readBytes()))
            local.delete()
        }
        assertTrue("the server's key was remembered", saved.isNotEmpty())
    }

    @Test fun deletesFilesAndFolders() {
        open().use { s ->
            s.delete("downloads/rtorrent/August Aird - The War Game, Book 5")
            s.delete("downloads/rtorrent/Kade Harmon - Runesmith's Awakening.m4b")
            assertTrue(s.exists("downloads/rtorrent/Kade Harmon - Runesmith's Awakening.m4b.meta"))
            s.delete("downloads/rtorrent/not there") // already gone is fine
        }
        assertFalse(File(root, "downloads/rtorrent/August Aird - The War Game, Book 5").exists())
        assertFalse(File(root, "downloads/rtorrent/Kade Harmon - Runesmith's Awakening.m4b").exists())
    }

    @Test fun wrongPasswordIsRefused() {
        try { open(password = "nope").close(); fail() } catch (e: com.jcraft.jsch.JSchException) {
            // One try, then a plain answer (not "Too many authentication failures" from retrying).
            assertTrue(e.message, e.message.orEmpty().startsWith("Auth ") && "Too many" !in e.message.orEmpty())
            assertTrue(Sync.why(e).startsWith("The server refused the username or password"))
        }
    }

    @Test fun aDifferentServerKeyIsRefused() {
        try { open(key = "AAAAdifferentkey").close(); fail() } catch (e: Server.KeyChanged) {}
    }

    /** Big files come down in pieces over several logins at once, and an interrupted one carries on. */
    @Test fun downloadsInPiecesAndResumes() {
        val data = ByteArray(3_000_000).also { java.util.Random(7).nextBytes(it) }
        File(root, "downloads/rtorrent/big.m4b").apply { parentFile!!.mkdirs(); writeBytes(data) }
        val before = Server.PARALLEL_FROM
        Server.PARALLEL_FROM = 1_000_000
        try {
            val local = File.createTempFile("big", ".m4b").apply { delete() }
            var logins = 0
            open().use { first ->
                var last = 0L
                Server.downloadParallel(first, { logins++; open() }, "downloads/rtorrent/big.m4b", data.size.toLong(), local, 4) { last = it }
                assertEquals(data.size.toLong(), last)
            }
            assertEquals(3, logins)
            assertTrue(local.readBytes().contentEquals(data))
            assertFalse(File(local.path + ".parts").exists())

            // Interrupted: piece 3 got only halfway, the rest of it is still empty on the phone.
            val q = data.size / 4L
            val half = 2 * q + q / 2
            java.io.RandomAccessFile(local, "rw").use { it.seek(half); it.write(ByteArray((3 * q - half).toInt())) }
            File(local.path + ".parts").writeText("0 $q $q\n$q ${2 * q} ${2 * q}\n${2 * q} $half ${3 * q}\n${3 * q} ${data.size} ${data.size}")
            open().use { first -> Server.downloadParallel(first, { open() }, "downloads/rtorrent/big.m4b", data.size.toLong(), local, 4) {} }
            assertTrue(local.readBytes().contentEquals(data))
            local.delete()
        } finally { Server.PARALLEL_FROM = before }
    }

    @Test fun uploadsIntoNewFolders() {
        open().use { s ->
            s.mkdirs("watch/rtorrent")
            s.upload("d4:infod4:name1:xee".toByteArray(), "watch/rtorrent/a.torrent")
        }
        assertEquals("d4:infod4:name1:xee", File(root, "watch/rtorrent/a.torrent").readText())
        assertFalse(File(root, "watch/rtorrent/a.torrent.part").exists())
    }
}
