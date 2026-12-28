package com.bsippel.audiobooks

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** "Delete everywhere" writes a shared tombstone; other devices then remove their copy, unless the book came back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryTest {
    private lateinit var sshd: SshServer
    private lateinit var root: File
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun start() {
        System.setProperty("org.apache.sshd.androidMode", "false")
        System.setProperty("org.apache.sshd.dalvikMachine", "false")
        root = Files.createTempDirectory("seedbox").toFile()
        File(root, "downloads/rtorrent/Brett").mkdirs()
        sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"; port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(File.createTempFile("hostkey", ".ser").apply { delete() }.toPath())
            setPasswordAuthenticator { u, p, _ -> u == "brett" && p == "secret" }
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(root.toPath())
            start()
        }
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        Store.reset()
        Settings(app).apply { host = "127.0.0.1"; port = sshd.port; user = "brett"; password = "secret"; profile = "Brett" }
        Store.put(app, Book("hero", "x/hero", false, listOf(BookFile("x/hero.m4b", 1, "a.m4b", 3_600_000)), "hero", status = Status.READY))
    }

    @After fun stop() { sshd.stop(true); root.deleteRecursively() }
    private fun open() = Server.open("127.0.0.1", sshd.port, "brett", "secret", "", {})

    @Test fun deleteEverywhereRemovesTheBookOnAnotherDevice() {
        // Device A deletes "hero" everywhere.
        open().use { Library.tombstone(app, it, "hero") }
        assertNotNull("still here before the other device syncs", Store.get(app, "hero"))
        // Device B syncs; "hero" is no longer on the seedbox, so it's removed locally.
        val removed = open().use { Library.reconcile(app, it, presentIds = emptySet()) }
        assertEquals(1, removed)
        assertNull("removed on the other device too", Store.get(app, "hero"))
    }

    @Test fun aBookBackOnTheSeedboxIsKeptAndItsTombstoneCleared() {
        open().use { Library.tombstone(app, it, "hero") }
        // The book is present again (re-added): reconcile must NOT delete it, and must clear the tombstone.
        val removed = open().use { Library.reconcile(app, it, presentIds = setOf("hero")) }
        assertEquals(0, removed)
        assertNotNull("a re-added book survives", Store.get(app, "hero"))
        // Tombstone is gone, so a later sync won't delete it even once it's local-only again.
        val again = open().use { Library.reconcile(app, it, presentIds = emptySet()) }
        assertEquals(0, again)
        assertNotNull(Store.get(app, "hero"))
    }
}
