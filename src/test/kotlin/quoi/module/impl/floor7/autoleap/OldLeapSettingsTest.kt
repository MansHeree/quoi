package quoi.module.impl.floor7.autoleap

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OldLeapSettingsTest {
    // every Auto Leap setting name a quoi 1.4.0 client saves (from a test client's quoi-config.json), and the ones added since
    private val todaysNames = setOf(
        "Leap mode", "Settings.Start delay", "Settings.Click delay", "Settings.End delay", "Settings.Inventory walk",
        "Settings.Silent GUI", "Settings.Block input", "Settings.Show progress", "Swap back", "Preset name",
        "Fast Leap.Door opener leap", "Fast Leap.Disable after Blood Open", "Fast Leap.Crystal leap",
        "Fast Leap.Crystal leap.Name", "Fast Leap.Crystal leap.Class", "Fast Leap.P1 leap", "Fast Leap.P1 leap.Name",
        "Fast Leap.P1 leap.Class", "Fast Leap.Predev leap", "Fast Leap.Predev leap.Name", "Fast Leap.Predev leap.Class",
        "Fast Leap.I4 leap", "Fast Leap.I4 leap.Name", "Fast Leap.I4 leap.Class", "Fast Leap.Leap Melody",
        "Fast Leap.P3 leap", "Fast Leap.S1 leap.Name", "Fast Leap.S1 leap.Class", "Fast Leap.S2 leap.Name",
        "Fast Leap.S2 leap.Class", "Fast Leap.S3 leap.Name", "Fast Leap.S3 leap.Class", "Fast Leap.S4 leap.Name",
        "Fast Leap.S4 leap.Class", "Fast Leap.Middle leap", "Fast Leap.Middle leap.Name", "Fast Leap.Middle leap.Class",
        "Fast Leap.P4 leap", "Fast Leap.P4 leap.Name", "Fast Leap.P4 leap.Class", "Fast Leap.Relic leap",
        "Fast Leap.Relic leap.Name", "Fast Leap.Relic leap.Class", "Fast Leap.Yellow pad leap",
        "Fast Leap.Yellow pad leap.Name", "Fast Leap.Yellow pad leap.Class", "Fast Leap.Purple pad leap",
        "Fast Leap.Purple pad leap.Name", "Fast Leap.Purple pad leap.Class", "Fast Leap.Between PY pad leap",
        "Fast Leap.Between PY pad leap.Name", "Fast Leap.Between PY pad leap.Class", "Fast Leap.Storm death leap",
        "Fast Leap.Storm death leap.Name", "Fast Leap.Storm death leap.Class", "Auto Leap.Door opener leap",
        "Auto Leap.Disable after Blood Open", "Auto Leap.Crystal leap", "Auto Leap.Crystal leap.Name",
        "Auto Leap.Crystal leap.Class", "Auto Leap.P1 leap", "Auto Leap.P1 leap.Name", "Auto Leap.P1 leap.Class",
        "Auto Leap.Predev leap", "Auto Leap.Predev leap.Name", "Auto Leap.Predev leap.Class", "Auto Leap.I4 leap",
        "Auto Leap.I4 leap.Name", "Auto Leap.I4 leap.Class", "Auto Leap.Leap Melody", "Auto Leap.P3 leap",
        "Auto Leap.S1 leap.Name", "Auto Leap.S1 leap.Class", "Auto Leap.S2 leap.Name", "Auto Leap.S2 leap.Class",
        "Auto Leap.S3 leap.Name", "Auto Leap.S3 leap.Class", "Auto Leap.S4 leap.Name", "Auto Leap.S4 leap.Class",
        "Auto Leap.Middle leap", "Auto Leap.Middle leap.Name", "Auto Leap.Middle leap.Class", "Auto Leap.P4 leap",
        "Auto Leap.P4 leap.Name", "Auto Leap.P4 leap.Class", "Auto Leap.Relic leap", "Auto Leap.Relic leap.Name",
        "Auto Leap.Relic leap.Class", "Auto Leap.First crush leap", "Auto Leap.First crush leap.Name",
        "Auto Leap.First crush leap.Class", "Auto Leap.Second crush leap", "Auto Leap.Second crush leap.Name",
        "Auto Leap.Second crush leap.Class", "Auto Leap.Storm death leap", "Auto Leap.Storm death leap.Name",
        "Auto Leap.Storm death leap.Class", "Auto Leap.Storm enrage leap", "Auto Leap.Storm enrage leap.Name",
        "Auto Leap.Storm enrage leap.Class", "Auto Leap.Only when gate blown", "Key bind", "Auto Leap.Recore",
        "Auto Leap.S2 stack leap", "Auto Leap.S2 stack leap.Name", "Auto Leap.S2 stack leap.Class"
    )

    // a quoi 1.2.0 preset, as auto_leap_presets.json holds them
    private val old = JsonParser.parseString(
        """
        {
          "Leap mode": "Class", "Settings.Start delay": [0, 0], "Swap back": true, "Key bind": {"keyName": -1},
          "Door opener leap": true, "Door opener auto": true, "Disable after Blood Open": true,
          "Crystal leap": true, "Crystal leap auto": false, "Crystal leap name": "", "Crystal leap class": "Mage",
          "Pre P2 leap": true, "P1 leap auto": true, "P1 leap name": "P1", "P1 leap class": "Archer",
          "Predev leap": false, "Predev leap auto": true, "Predev leap name": "", "Predev leap class": "Tank",
          "Yellow pad leap": true, "Yellow pad leap auto": false, "Yellow leap name": "", "Yellow leap class": "Berserk",
          "Purple pad leap": true, "Purple pad leap auto": true, "Purple leap name": "", "Purple leap class": "Tank",
          "Between PY pad leap": true, "Between PY Pad leap auto": true, "Between PY Pad Name": "", "Between PY Pad class": "Mage",
          "Storm death leap": true, "Storm death auto": true, "Storm death leap name": "", "Storm death class": "Healer",
          "Pre4 leap": true, "Pre4 leap auto": true, "Pre4 leap name": "", "Pre4 leap class": "Archer", "Leap Melody": true,
          "P3 leap": true, "P3 leap auto": true, "Only when gate blown": true,
          "S1 leap": "", "S2 leap": "", "S3 leap": "", "S4 leap": "Someone",
          "S1 leap class": "Healer", "S2 leap class": "Archer", "S3 leap class": "Mage", "S4 leap class": "Mage",
          "Middle leap": false, "Middle leap auto": false, "Middle leap name": "", "Middle leap class": "Unknown",
          "P5 leap": true, "P5 leap auto": false, "P5 leap name": "", "P5 leap class": "Healer",
          "Relic leap": true, "Relic leap auto": true, "Relic leap name": "", "Relic leap class": "Archer"
        }
        """
    ).asJsonObject

    private val new = OldLeapSettings.convert(old)

    private fun bool(key: String) = new.get(key)?.asBoolean
    private fun string(key: String) = new.get(key)?.asString

    @Test
    fun `every converted setting is one quoi has today`() {
        assertTrue(OldLeapSettings.isOld(old))
        assertEquals(emptySet(), new.keySet() - todaysNames)
    }

    @Test
    fun `each old leap becomes a fast leap, and an auto leap only if its auto switch was on too`() {
        assertEquals(true, bool("Fast Leap.Crystal leap"))
        assertEquals(false, bool("Auto Leap.Crystal leap"))
        assertEquals("Mage", string("Fast Leap.Crystal leap.Class"))
        assertEquals("Mage", string("Auto Leap.Crystal leap.Class"))
        assertEquals(true, bool("Auto Leap.P1 leap"))
        assertEquals("P1", string("Auto Leap.P1 leap.Name"))
        // (auto was on but the leap itself off: it never ran)
        assertEquals(false, bool("Auto Leap.Predev leap"))
        assertEquals(true, bool("Auto Leap.I4 leap"))
        assertEquals(true, bool("Auto Leap.Leap Melody"))
        assertEquals(true, bool("Fast Leap.P4 leap"))
        assertEquals(false, bool("Auto Leap.P4 leap"))
        assertEquals("Healer", string("Auto Leap.P4 leap.Class"))
        assertEquals(true, bool("Auto Leap.Door opener leap"))
        assertEquals(true, bool("Auto Leap.Disable after Blood Open"))
    }

    @Test
    fun `section targets and the gate setting carry over to both`() {
        assertEquals(true, bool("Fast Leap.P3 leap"))
        assertEquals(true, bool("Auto Leap.P3 leap"))
        assertEquals(true, bool("Auto Leap.Only when gate blown"))
        assertEquals("Healer", string("Auto Leap.S1 leap.Class"))
        assertEquals("Archer", string("Fast Leap.S2 leap.Class"))
        assertEquals("Someone", string("Auto Leap.S4 leap.Name"))
    }

    @Test
    fun `pad auto leaps become the crush leaps, the purple pad first`() {
        assertEquals(true, bool("Fast Leap.Yellow pad leap"))
        assertEquals("Berserk", string("Fast Leap.Yellow pad leap.Class"))
        assertEquals(true, bool("Auto Leap.First crush leap"))
        assertEquals("Tank", string("Auto Leap.First crush leap.Class"))
        assertEquals(false, bool("Auto Leap.Second crush leap"))
    }

    @Test
    fun `settings that kept their names stay as they were`() {
        assertEquals("Class", string("Leap mode"))
        assertEquals(true, bool("Swap back"))
        assertEquals(old.get("Settings.Start delay"), new.get("Settings.Start delay"))
        assertEquals(old.get("Key bind"), new.get("Key bind"))
    }

    @Test
    fun `presets from before 1_2_0 bring their PY healer leap over and drop what 1_2_0 already ignored`() {
        val older = JsonParser.parseString(
            """
            {
              "Leap mode": "Class", "Fast mode": true, "Block inputs": true, "Swap back": true,
              "Green pad leap": true, "Green pad leap auto": true, "Green leap name": "Green", "Green leap class": "Mage",
              "PY healer leap": true, "PY healer auto": true, "PY healer leap name": "PY healer", "PY healer class": "Berserk",
              "Purple pad leap": false, "Purple pad leap auto": true, "Purple leap name": "Purple", "Purple leap class": "Healer",
              "P3 leap": true, "P3 leap auto": true, "S1 leap": "S1", "S1 leap class": "Mage"
            }
            """
        ).asJsonObject
        val converted = OldLeapSettings.convert(older)
        assertEquals(emptySet(), converted.keySet() - todaysNames)
        assertEquals(true, converted.get("Fast Leap.Between PY pad leap").asBoolean)
        assertEquals("Berserk", converted.get("Fast Leap.Between PY pad leap.Class").asString)
        // (the purple pad's auto never ran with its leap off, so the first crush goes to the PY healer target)
        assertEquals(true, converted.get("Auto Leap.First crush leap").asBoolean)
        assertEquals("Berserk", converted.get("Auto Leap.First crush leap.Class").asString)
        assertEquals("Mage", converted.get("Auto Leap.S1 leap.Class").asString)
        for (key in listOf(
            "Fast mode",
            "Block inputs",
            "Green pad leap",
            "PY healer leap"
        )) {
            assertFalse(converted.has(key))
        }
    }

    @Test
    fun `settings already under today's names are left alone`() {
        val today = JsonObject().apply {
            addProperty("Leap mode", "Name")
            addProperty("Auto Leap.Crystal leap", true)
        }
        assertFalse(OldLeapSettings.isOld(today))
        assertSame(today, OldLeapSettings.convert(today))
        assertFalse(OldLeapSettings.isOld(new))
    }
}
