package com.bsippel.yamahascan

import com.bsippel.yamaha.core.FakeReceiver
import com.bsippel.yamaha.core.UrlHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerTest {

    @Test
    fun reportAnswersTheKeyQuestions() = FakeReceiver().use { r ->
        val report = Scanner(UrlHttp(2000), r.host, ynca = false).run()
        println(report.substringBefore("\n===="))
        val summary = report.substringBefore("\n====")
        assertTrue(summary, summary.contains("MusicCast API: yes (RX-V681"))
        assertTrue(summary, summary.contains("MusicCast can change (main zone): power, volume, mute, sound_program"))
        assertTrue(summary, summary.contains("XML API commands: yes"))
        assertTrue(summary, summary.contains("PER-SPEAKER LEVELS: YES, changeable at System,Speaker_Preout,Pattern_1,Lvl"))
        assertTrue(summary, summary.contains("speakers / levels"))
        assertTrue(report, report.contains("desc.xml as the receiver sent it"))
        assertTrue(report, report.startsWith("Yamaha Scan report") && report.contains("Finished after"))
        assertTrue(report, report.contains("System,Speaker_Preout,Pattern_1,Lvl = Front_L/Val=0"))
        // Read-only: nothing changed except levels written back as they were.
        assertEquals(0.5, r.levels.getValue("Front_R"), 0.0)
        assertTrue(r.requests.none { it.contains("setPower") || it.contains("setSoundProgram") })
    }

    @Test
    fun progressGoesUpToOneHundred() = FakeReceiver().use { r ->
        val seen = mutableListOf<Int>()
        Scanner(UrlHttp(2000), r.host, ynca = false) { _, p -> seen += p }.run()
        assertEquals(100, seen.last())
        assertEquals(seen.sorted(), seen)
    }

    @Test
    fun slowValueReadingStopsAtItsTimeLimit() = FakeReceiver().use { r ->
        val report = Scanner(UrlHttp(2000), r.host, ynca = false, xmlValuesBudgetMs = 0).run()
        assertTrue(report, report.contains("paths not read"))
    }

    @Test
    fun receiverWithNothing_saysSo() = FakeReceiver(yxc = false, xml = false).use { r ->
        val summary = Scanner(UrlHttp(2000), r.host, ynca = false).run().substringBefore("\n====")
        assertTrue(summary, summary.contains("MusicCast API: not available"))
        assertTrue(summary, summary.contains("XML API commands: no"))
        assertTrue(summary, summary.contains("PER-SPEAKER LEVELS: not reachable"))
    }

    @Test
    fun descXmlMarksReadableAndChangeableCommands() {
        val desc = """
            <Unit_Description Unit_Name="RX-V681">
              <Menu Func="Subunit" YNC_Tag="Main_Zone">
                <Cmd_List>
                  <Define ID="P1">Main_Zone,Power_Control,Power</Define>
                  <Define ID="P2">Main_Zone,Volume,Lvl</Define>
                </Cmd_List>
                <Put_1 Func="Event_On"><Cmd ID="P1" Type="Fix">On</Cmd></Put_1>
                <Put_2 Func="Volume"><Cmd ID="P2" Type="Number"/><Param_1><Range>-805,165,5</Range></Param_1></Put_2>
                <Get Func="Basic"><Cmd ID="G1" Type="Get">Main_Zone,Basic_Status</Cmd></Get>
              </Menu>
              <Menu Func="Unit" YNC_Tag="System">
                <Cmd_List><Define ID="P1">System,Speaker_Preout,Pattern_1,Lvl,Center</Define></Cmd_List>
                <Menu Title_1="Speaker"><Put_1 Func="Level"><Cmd ID="P1" Type="Number"/><Param_1><Range>-100,100,5</Range></Param_1></Put_1></Menu>
              </Menu>
            </Unit_Description>
        """
        val cmds = DescXml.parse(desc).associateBy { it.path.joinToString(",") }
        assertTrue(cmds.getValue("Main_Zone,Power_Control,Power").put)
        assertEquals(listOf("On"), cmds.getValue("Main_Zone,Power_Control,Power").params)
        assertTrue(cmds.getValue("Main_Zone,Volume,Lvl").params.single().contains("-805,165,5"))
        assertTrue(cmds.getValue("Main_Zone,Basic_Status").get)
        // P1 means something else in the System menu.
        assertTrue(cmds.getValue("System,Speaker_Preout,Pattern_1,Lvl,Center").put)
    }
}
