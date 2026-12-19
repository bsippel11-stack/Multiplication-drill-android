package com.bsippel.yamaha.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverTest {

    private val http = UrlHttp(2000)

    private fun setup(r: FakeReceiver): Capabilities {
        val (caps, checks) = Prober(http, r.host).run()
        checks.forEach { println((if (it.ok) "OK  " else "--  ") + it.text) }
        assertNotNull("setup failed", caps)
        return caps!!
    }

    private fun controller(caps: Capabilities) = Controller(http, caps) {}

    @Test
    fun bothApis_choosesMusicCastForControl_andXmlForSpeakerLevels() = FakeReceiver().use { r ->
        val caps = setup(r)
        assertEquals("RX-V681", caps.name)
        assertEquals(Method.YXC, caps.control)
        assertEquals(listOf("System", "Speaker_Preout", "Pattern_1", "Lvl"), caps.levelPath)
        assertTrue(caps.perSpeaker)
        assertEquals(listOf("Front_L", "Front_R", "Center", "Sur_L", "Sur_R", "Subwoofer_1"), caps.channels)
        assertEquals(-1.5, caps.calibrated.getValue("Center"), 0.0)
        assertNotNull(caps.dialogue)
        assertNotNull(caps.tone)
        assertTrue(caps.pureDirect)

        val profiles = Prober.defaultProfiles(caps)
        assertEquals("2ch_stereo", profiles.getValue(Mode.MUSIC).program)
        assertEquals("surr_decoder", profiles.getValue(Mode.MOVIE).program)
        assertEquals(caps.calibrated, profiles.getValue(Mode.MUSIC).levels)
        assertNull("subwoofer is a speaker channel here", profiles.getValue(Mode.MUSIC).subwoofer)
    }

    @Test
    fun switchingModes_appliesEverySetting_andOnlyWritesChangedLevels() = FakeReceiver().use { r ->
        val caps = setup(r)
        val c = controller(caps)
        val music = Prober.defaultProfiles(caps).getValue(Mode.MUSIC)
            .let { it.copy(input = "bluetooth", levels = it.levels + ("Subwoofer_1" to 2.5), bass = 3.0) }
        val movie = Prober.defaultProfiles(caps).getValue(Mode.MOVIE)
            .let { it.copy(levels = it.levels + ("Center" to 4.0) + ("Sur_L" to -2.0), dialogue = 2.0, bass = 0.0) }

        r.requests.clear()
        assertEquals(emptyList<String>(), c.apply(music))
        assertTrue(r.power)
        assertFalse("Pure Direct would bypass the sound mode", r.pureDirect)
        assertEquals("bluetooth", r.input)
        assertEquals("2ch_stereo", r.program)
        assertEquals(2.5, r.levels.getValue("Subwoofer_1"), 0.0)
        assertEquals(3, r.bass)
        val levelWrites = r.requests.filter { it.contains("<Val>") && it.contains("Speaker_Preout") }
        assertEquals("only the subwoofer changed", 1, levelWrites.size)

        assertEquals(emptyList<String>(), c.apply(movie))
        assertEquals("surr_decoder", r.program)
        assertEquals(4.0, r.levels.getValue("Center"), 0.0)
        assertEquals(-2.0, r.levels.getValue("Sur_L"), 0.0)
        assertEquals("movie levels came back", -3.0, r.levels.getValue("Subwoofer_1"), 0.0)
        assertEquals(2, r.dialogue)
        assertEquals(0, r.bass)

        c.apply(music)
        assertEquals("2ch_stereo", r.program)
        assertEquals(-1.5, r.levels.getValue("Center"), 0.0)
        assertEquals(2.5, r.levels.getValue("Subwoofer_1"), 0.0)
    }

    @Test
    fun musicCastOnly_fallsBackToTheAdjustmentsItHas() = FakeReceiver(xml = false).use { r ->
        val caps = setup(r)
        assertEquals(Method.YXC, caps.control)
        assertFalse(caps.perSpeaker)
        assertNull(caps.levelPath)
        assertNotNull(caps.dialogue)
        assertTrue(caps.checks.any { !it.ok && it.text.contains("desc.xml") })

        val c = controller(caps)
        val movie = Prober.defaultProfiles(caps).getValue(Mode.MOVIE).copy(dialogue = 3.0)
        assertEquals(emptyList<String>(), c.apply(movie))
        assertEquals("surr_decoder", r.program)
        assertEquals(3, r.dialogue)
    }

    @Test
    fun xmlOnly_controlsEverythingThroughXml() = FakeReceiver(yxc = false).use { r ->
        val caps = setup(r)
        assertEquals(Method.YNC, caps.control)
        assertTrue(caps.perSpeaker)
        assertEquals(listOf("HDMI1", "TUNER"), caps.inputs)
        assertTrue("2ch_stereo" in caps.programs)
        assertTrue("straight" in caps.programs)

        val c = controller(caps)
        val music = Prober.defaultProfiles(caps).getValue(Mode.MUSIC)
            .let { it.copy(input = "TUNER", levels = it.levels + ("Front_L" to -1.0)) }
        assertEquals(emptyList<String>(), c.apply(music))
        assertTrue(r.power)
        assertEquals("tuner", r.input)
        assertEquals("2ch_stereo", r.program)
        assertEquals(-1.0, r.levels.getValue("Front_L"), 0.0)

        c.setProgram("straight")
        assertEquals("straight", c.status().program)

        val before = c.status().volumeDb!!
        c.stepVolume(true)
        assertEquals(before + 1.0, c.status().volumeDb!!, 0.0)
    }

    @Test
    fun levelsNotInDescXml_areFoundAtKnownPaths_skippingReadOnlyOnes() = FakeReceiver(
        levelPath = listOf("System", "Speaker_Preout", "Lvl"),
        descListsLevels = false,
        readOnlyLevelPaths = listOf(listOf("System", "Speaker_Preout", "Pattern_1", "Lvl")),
    ).use { r ->
        val caps = setup(r)
        assertEquals(listOf("System", "Speaker_Preout", "Lvl"), caps.levelPath)
        assertTrue(caps.checks.any { !it.ok && it.text.startsWith("Changing all speakers in one request at System,Speaker_Preout,Pattern_1,Lvl:") })
        controller(caps).setLevel("Center", 1.0)
        assertEquals(1.0, r.levels.getValue("Center"), 0.0)
    }

    @Test
    fun receiverThatOnlyTakesAllLevelsAtOnce_stillGetsPerSpeakerControl() = FakeReceiver(levelsAllAtOnceOnly = true).use { r ->
        val caps = setup(r)
        assertTrue(caps.perSpeaker)
        assertTrue(caps.levelWriteAll)
        assertTrue(caps.checks.any { it.ok && it.text.contains("all speakers in one request") })
        val c = controller(caps)
        c.setLevel("Center", 3.0)
        assertEquals(3.0, r.levels.getValue("Center"), 0.0)
        assertEquals("others untouched", 0.5, r.levels.getValue("Front_R"), 0.0)

        val surround = Prober.defaultProfiles(caps).getValue(Mode.MOVIE).let { it.copy(levels = it.levels + ("Sur_L" to -4.0)) }
        assertEquals(emptyList<String>(), c.apply(surround))
        assertEquals(-4.0, r.levels.getValue("Sur_L"), 0.0)
        assertEquals("back to the profile's center", -1.5, r.levels.getValue("Center"), 0.0)
    }

    @Test
    fun buttonsLeaveToneAlone() = FakeReceiver().use { r ->
        val caps = setup(r)
        val p = Prober.defaultProfiles(caps).getValue(Mode.MUSIC)
        assertNull(p.bass); assertNull(p.treble)
        assertNull("dialogue is only a fallback for missing speaker levels", p.dialogue)
    }

    @Test
    fun noLevelsAnywhere_isReportedNotFatal() = FakeReceiver(levelPath = null).use { r ->
        val caps = setup(r)
        assertFalse(caps.perSpeaker)
        assertTrue(caps.checks.last().text.startsWith("Per-speaker levels aren't reachable"))
    }

    @Test
    fun nothingAnswering_failsSetup() = FakeReceiver(yxc = false, xml = false).use { r ->
        val (caps, checks) = Prober(http, r.host).run()
        assertNull(caps)
        assertFalse(checks.last().ok)
    }

    @Test
    fun volumeStepsAboutOneDecibel_andMuteWorks() = FakeReceiver().use { r ->
        val c = controller(setup(r))
        c.status()
        c.stepVolume(true)
        assertEquals(82, r.volume)
        c.stepVolume(false); c.stepVolume(false)
        assertEquals(78, r.volume)
        c.setMute(true)
        assertTrue(r.mute)
    }

    @Test
    fun savedSetupSurvivesJson() = FakeReceiver().use { r ->
        val caps = setup(r)
        assertEquals(caps, Capabilities.fromJson(JSONObject(caps.toJson().toString())))
        val p = Prober.defaultProfiles(caps).getValue(Mode.MOVIE).copy(input = "hdmi2", bass = -2.0)
        assertEquals(p, Profile.fromJson(JSONObject(p.toJson().toString())))
    }
}
