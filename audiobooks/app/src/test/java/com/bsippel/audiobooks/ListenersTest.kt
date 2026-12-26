package com.bsippel.audiobooks

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** Listeners and their places, kept in step through a seedbox (a real SFTP server in the test). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListenersTest {
    private lateinit var sshd: SshServer
    private lateinit var root: File
    private val app get() = RuntimeEnvironment.getApplication()
    private val dir get() = File(root, "downloads/rtorrent/Brett/.audiobooks-listeners")

    @Before fun start() {
        System.setProperty("org.apache.sshd.androidMode", "false")
        System.setProperty("org.apache.sshd.dalvikMachine", "false")
        root = Files.createTempDirectory("seedbox").toFile()
        File(root, "downloads/rtorrent").mkdirs()
        sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"; port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(File.createTempFile("hostkey", ".ser").apply { delete() }.toPath())
            setPasswordAuthenticator { u, p, _ -> u == "brett" && p == "secret" }
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(root.toPath())
            start()
        }
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        app.getSharedPreferences("family", 0).edit().clear().commit()
        File(app.filesDir, "listeners").deleteRecursively()
        File(app.filesDir, "library.json").delete(); Store.reset()
        Settings(app).apply { host = "127.0.0.1"; port = sshd.port; user = "brett"; password = "secret"; profile = "Brett"; deviceName = "Phone" }
        listOf("hero", "war").forEach { Store.put(app, Book(it, "x/$it", false, listOf(BookFile("x/$it.m4b", 1, "a.m4b", 3_600_000)), it, status = Status.READY)) }
    }

    @After fun stop() { sshd.stop(true); root.deleteRecursively() }

    private fun sync() {
        Server.open("127.0.0.1", sshd.port, "brett", "secret", "", {}).use { ProgressSync.run(app, it) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test fun eachListenerHasTheirOwnPlace() {
        val s = Settings(app)
        assertEquals("Brett", s.listener)
        s.current = "war"; s.speed = 1.5f
        Store.update(app, "war") { it!!.copy(positionMs = 600_000, lastPlayed = 1000) }
        Listeners.switchTo(app, "Emma")
        assertEquals("Emma", s.listener)
        assertEquals(0L, Store.get(app, "war")!!.positionMs)        // Emma hasn't started it
        assertEquals("", s.current); assertEquals(1f, s.speed)
        Store.update(app, "hero") { it!!.copy(positionMs = 60_000, lastPlayed = 2000) }; s.current = "hero"
        Listeners.switchTo(app, "Brett")
        assertEquals(600_000L, Store.get(app, "war")!!.positionMs)  // Brett's place is back
        assertEquals(0L, Store.get(app, "hero")!!.positionMs)
        assertEquals("war", s.current); assertEquals(1.5f, s.speed)
        Listeners.switchTo(app, "Emma")
        assertEquals(60_000L, Store.get(app, "hero")!!.positionMs)
    }

    @Test fun placesComeFromOtherDevicesAndTheLoadedBookAsksFirst() {
        val s = Settings(app)
        s.current = "war"
        Store.update(app, "war") { it!!.copy(positionMs = 100_000, lastPlayed = 1000) }
        // The tablet listened later: further into "war" (the book loaded here) and into "hero".
        dir.mkdirs()
        File(dir, "Brett.json").writeText(Listeners.toJson(mapOf(
            "war" to Place(900_000, false, 5000, "Tablet", "war"), "hero" to Place(300_000, false, 4000, "Tablet", "hero"))))
        sync()
        assertEquals(300_000L, Store.get(app, "hero")!!.positionMs)   // applied quietly
        assertEquals(100_000L, Store.get(app, "war")!!.positionMs)    // not yet: asked first
        val j = ProgressSync.jump
        assertNotNull(j); assertEquals(900_000L, j!!.place.pos); assertEquals("Tablet", j.place.dev)
        ProgressSync.jump = null
        // The seedbox now has the newest of each, and the family.
        val up = Listeners.fromJson(File(dir, "Brett.json").readText())
        assertEquals(900_000L, up["war"]!!.pos); assertEquals(300_000L, up["hero"]!!.pos)
        assertEquals(listOf("Brett"), Family.from(JSONObject(File(dir, "family.json").readText())).listeners)

        // Listening here later wins on the seedbox.
        Store.update(app, "war") { it!!.copy(positionMs = 1_200_000, lastPlayed = 9000) }
        sync()
        assertEquals(1_200_000L, Listeners.fromJson(File(dir, "Brett.json").readText())["war"]!!.pos)
        assertEquals("Phone", Listeners.fromJson(File(dir, "Brett.json").readText())["war"]!!.dev)
        assertNull(ProgressSync.jump)
    }

    @Test fun aNewTabletJoinsAsTheFamilysFirstListener() {
        dir.mkdirs()
        File(dir, "family.json").writeText(Family(listOf("Dad", "Emma"), kids = setOf("Emma"), updated = 10).json().toString())
        assertFalse(Settings(app).listenerChosen)                     // fresh tablet: would be "Brett", never picked
        sync()
        assertEquals("Dad", Settings(app).listener)
        assertTrue(Settings(app).listenerChosen)
        assertEquals(listOf("Dad", "Emma"), Family.get(app).listeners)
        assertTrue(Family.get(app).isKid("Emma"))
    }

    @Test fun kidsSeeOnlyTheKidsShelfAndThePinGuards() {
        Store.update(app, "war") { it!!.copy(series = "The War Game") }
        Family.put(app, Family(listOf("Brett", "Emma"), kids = setOf("Emma"), pinHash = Family.hash("1234"), kidSeries = setOf("the war game")))
        Listeners.switchTo(app, "Emma")
        assertTrue(Family.kidNow(app))
        assertEquals(listOf("war"), Family.visible(app, Store.all(app)).map { it.id })
        assertTrue(Family.get(app).pinOk("1234")); assertFalse(Family.get(app).pinOk("0000"))
        Listeners.switchTo(app, "Brett")
        assertEquals(2, Family.visible(app, Store.all(app)).size)
    }
}
