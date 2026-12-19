package com.bsippel.yamaha.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsingTest {

    @Test
    fun levelPathsComeFromDescXmlDefines() {
        val desc = """
            <Cmd_List>
              <Define ID="P1">Main_Zone,Volume,Lvl</Define>
              <Define ID="P2">System,Speaker_Preout,Pattern_1,Lvl,Front_L</Define>
              <Define ID="P3">System,Speaker_Preout,Pattern_1,Lvl,Center</Define>
              <Define ID="P4">System,Speaker,Level</Define>
            </Cmd_List>
        """
        assertEquals(
            listOf(listOf("System", "Speaker_Preout", "Pattern_1", "Lvl"), listOf("System", "Speaker", "Level")),
            Ync.levelPathsIn(desc),
        )
    }

    @Test
    fun levelValuesUseValAndExp() {
        val el = Ync.parse("<Center><Val>-15</Val><Exp>1</Exp><Unit>dB</Unit></Center>")
        assertEquals(-1.5, Ync.levelOf(el)!!, 0.0)
        assertEquals("<Val>25</Val><Exp>1</Exp><Unit>dB</Unit>", Ync.levelXml(2.5))
    }

    @Test
    fun channelNamesInAnySpelling() {
        assertEquals("Front Left", Channels.label("Front_L"))
        assertEquals("Surround Right", Channels.label("Sur_R"))
        assertEquals("Subwoofer", Channels.label("Subwoofer_1"))
        assertEquals("Surround Back Left", Channels.label("Sur_Back_L"))
        assertEquals("Mystery Thing", Channels.label("Mystery_Thing"))
        assertEquals(listOf("Sur_Back_L", "Sur_Back_R", "Front_Presence_L", "Front_Presence_R"),
            listOf("Front_L", "Center", "Sur_L", "Sur_Back_L", "Sur_Back_R", "Front_Presence_L", "Front_Presence_R", "Subwoofer_1")
                .filter { Channels.isExtra(it) })
        val sorted = listOf("Subwoofer_1", "Sur_L", "Center", "Front_R", "Front_L").sortedBy { Channels.order(it) }
        assertEquals(listOf("Front_L", "Front_R", "Center", "Sur_L", "Subwoofer_1"), sorted)
    }

    @Test
    fun rangesSnapToSteps() {
        val r = Range(-10.0, 10.0, 0.5)
        assertEquals(1.5, r.clamp(1.4), 0.0)
        assertEquals(10.0, r.clamp(12.0), 0.0)
        assertEquals(-10.0, r.clamp(-10.2), 0.0)
    }

    @Test
    fun programMenuShowsOneAllSpeakerStereo() {
        val menu = Programs.forMenu(listOf("2ch_stereo", "7ch_stereo", "all_ch_stereo", "straight"))
        assertEquals(listOf("2ch_stereo", "all_ch_stereo", "straight"), menu)
        assertEquals("2ch Stereo", Programs.xmlName("2ch_stereo"))
        assertEquals("surr_decoder", Programs.idForXml("Surround Decoder"))
        assertTrue(Programs.label("7ch_stereo").contains("all speakers"))
    }

    @Test
    fun eachButtonOffersOnlyItsOwnSoundModes() {
        // The RX-V681's list, from its scan.
        val rxv681 = listOf("munich", "vienna", "chamber", "cellar_club", "roxy_theatre", "bottom_line", "sports",
            "action_game", "roleplaying_game", "music_video", "standard", "spectacle", "sci-fi", "adventure", "drama",
            "mono_movie", "2ch_stereo", "7ch_stereo", "surr_decoder", "straight")
        assertEquals(listOf("2ch_stereo", "7ch_stereo", "straight", "munich", "vienna", "chamber", "cellar_club",
            "roxy_theatre", "bottom_line", "music_video"), Programs.forMode(Mode.MUSIC, rxv681))
        assertEquals(listOf("surr_decoder", "straight", "standard", "spectacle", "sci-fi", "adventure", "drama",
            "mono_movie", "sports"), Programs.forMode(Mode.MOVIE, rxv681))
    }

    @Test
    fun dbFormatting() {
        assertEquals("+1.5 dB", formatDb(1.5))
        assertEquals("0 dB", formatDb(0.0))
        assertEquals("-3 dB", formatDb(-3.0))
    }
}
