package com.bsippel.audiobooks

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The download speed test: picking the best count, and measuring against a real SFTP server. */
class SpeedTestTest {
    // --- bestCount: pure logic, no network ---
    @Test fun picksFewestConnectionsThatHitTopSpeed() {
        // 8 is only ~3% faster than 4 -> prefer 4 (steadier, fewer logins).
        assertEquals(4, Server.bestCount(mapOf(1 to 1.0, 2 to 1.6, 4 to 2.0, 8 to 2.05, 12 to 1.4)))
        // 8 is clearly fastest.
        assertEquals(8, Server.bestCount(mapOf(1 to 1.0, 4 to 2.0, 8 to 3.2, 12 to 3.1)))
        // More connections keep helping up to 12.
        assertEquals(12, Server.bestCount(mapOf(4 to 2.0, 8 to 3.0, 12 to 4.0)))
        // Nothing measured -> keep the default.
        assertEquals(6, Server.bestCount(emptyMap(), default = 6))
        assertEquals(4, Server.bestCount(mapOf(4 to 0.0, 8 to 0.0)))
    }

    // --- benchmark: runs against a real SFTP server ---
    private lateinit var sshd: SshServer
    private lateinit var root: File
    @Before fun start() {
        System.setProperty("org.apache.sshd.androidMode", "false")
        System.setProperty("org.apache.sshd.dalvikMachine", "false")
        root = Files.createTempDirectory("seedbox").toFile()
        File(root, "downloads/rtorrent/Brett").mkdirs()
        // A 6 MB "book" to sample.
        File(root, "downloads/rtorrent/Brett/big.m4b").writeBytes(ByteArray(6 * 1024 * 1024) { (it % 251).toByte() })
        sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"; port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(File.createTempFile("hostkey", ".ser").apply { delete() }.toPath())
            setPasswordAuthenticator { u, p, _ -> u == "brett" && p == "secret" }
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(root.toPath())
            start()
        }
    }
    @After fun stop() { sshd.stop(true); root.deleteRecursively() }
    private fun open() = Server.open("127.0.0.1", sshd.port, "brett", "secret", "", {})

    @Test fun measuresEachCountAndChoosesAValidOne() {
        open().use { first ->
            val remote = "downloads/rtorrent/Brett/big.m4b"
            val size = first.listAll("downloads/rtorrent/Brett").first { it.path.endsWith(".m4b") }.size
            assertEquals(6L * 1024 * 1024, size)
            val speeds = Server.benchmark(first, ::open, remote, size, counts = listOf(1, 2, 4))
            assertEquals(setOf(1, 2, 4), speeds.keys)
            assertTrue("every trial moved real bytes", speeds.values.all { it > 0.0 })
            val best = Server.bestCount(speeds)
            assertTrue(best in listOf(1, 2, 4))
        }
    }
}
