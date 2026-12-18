package quoi.module.impl.floor7.autoleap

import com.google.gson.JsonObject

/**
 * Auto Leap's settings as quoi 1.2.0 saved them, in quoi-config.json and in its presets (auto_leap_presets.json), turned
 * into today's names. Back then each leap had one switch for left-clicking a Spirit Leap, an Auto switch under it and one
 * target for both; now Fast Leap and Auto Leap each have their own switch and target. The pads' auto leaps (on Storm's
 * crushes) became the crush leaps.
 */
internal object OldLeapSettings {
    private const val FAST = "Fast Leap"
    private const val AUTO = "Auto Leap"

    private class Leap(val now: String, val switch: String, val auto: String, val name: String, val clazz: String)

    private val leaps = listOf(
        Leap("Crystal leap", "Crystal leap", "Crystal leap auto", "Crystal leap name", "Crystal leap class"),
        Leap("P1 leap", "Pre P2 leap", "P1 leap auto", "P1 leap name", "P1 leap class"),
        Leap("Predev leap", "Predev leap", "Predev leap auto", "Predev leap name", "Predev leap class"),
        Leap("Storm death leap", "Storm death leap", "Storm death auto", "Storm death leap name", "Storm death class"),
        Leap("I4 leap", "Pre4 leap", "Pre4 leap auto", "Pre4 leap name", "Pre4 leap class"),
        Leap("Middle leap", "Middle leap", "Middle leap auto", "Middle leap name", "Middle leap class"),
        Leap("P4 leap", "P5 leap", "P5 leap auto", "P5 leap name", "P5 leap class"),
        Leap("Relic leap", "Relic leap", "Relic leap auto", "Relic leap name", "Relic leap class"),
    )
    private val yellow =
        Leap("Yellow pad leap", "Yellow pad leap", "Yellow pad leap auto", "Yellow leap name", "Yellow leap class")
    private val purple =
        Leap("Purple pad leap", "Purple pad leap", "Purple pad leap auto", "Purple leap name", "Purple leap class")
    private val between =
        Leap(
            "Between PY pad leap",
            "Between PY pad leap",
            "Between PY Pad leap auto",
            "Between PY Pad Name",
            "Between PY Pad class"
        )

    // (before quoi 1.2.0 the leap between the pads was the PY healer leap)
    private val pyHealer =
        Leap("Between PY pad leap", "PY healer leap", "PY healer auto", "PY healer leap name", "PY healer class")
    private val sections = (1..4).map { "S$it leap" }

    // (settings that went before 1.2.0 and that 1.2.0 already ignored: the green pad leap, and fast mode and block inputs,
    // which the leap menu settings replaced)
    private val gone =
        listOf(
            "Green pad leap",
            "Green pad leap auto",
            "Green leap name",
            "Green leap class",
            "Fast mode",
            "Block inputs"
        )

    private val oldKeys: Set<String> = buildSet {
        for (l in leaps + listOf(yellow, purple, between, pyHealer)) addAll(listOf(l.switch, l.auto, l.name, l.clazz))
        addAll(
            listOf(
                "Door opener leap",
                "Door opener auto",
                "Disable after Blood Open",
                "Leap Melody",
                "P3 leap",
                "P3 leap auto",
                "Only when gate blown"
            )
        )
        for (s in sections) addAll(listOf(s, "$s class"))
        addAll(gone)
    }

    /** Whether [settings] are under the old names, and none of today's. */
    fun isOld(settings: JsonObject): Boolean = settings.keySet().any { it in oldKeys } &&
        settings.keySet().none { it.startsWith("$FAST.") || it.startsWith("$AUTO.") }

    /** [settings] under today's names; anything that isn't under the old ones comes back as it was. */
    fun convert(settings: JsonObject): JsonObject {
        if (!isOld(settings)) return settings
        val new = JsonObject()
        // (leap mode, the menu settings, swap back and the key bind kept their names)
        for ((key, value) in settings.entrySet()) if (key !in oldKeys) new.add(key, value)

        fun on(key: String) = runCatching { settings.get(key)?.asBoolean }.getOrNull() == true
        fun copy(from: String, to: String) {
            settings.get(from)?.let { new.add(to, it) }
        }
        fun target(group: String, leap: String, from: Leap) {
            copy(from.name, "$group.$leap.Name")
            copy(from.clazz, "$group.$leap.Class")
        }

        for (l in leaps) {
            new.addProperty("$FAST.${l.now}", on(l.switch))
            new.addProperty("$AUTO.${l.now}", on(l.switch) && on(l.auto))
            target(FAST, l.now, l)
            target(AUTO, l.now, l)
        }
        val betweenPads = if (settings.has(between.switch) || !settings.has(pyHealer.switch)) between else pyHealer
        for (pad in listOf(yellow, purple, betweenPads)) {
            new.addProperty("$FAST.${pad.now}", on(pad.switch))
            target(FAST, pad.now, pad)
        }
        // (on the first crush the purple pad's leap went before the one between the pads; the second was the yellow pad's)
        val first = listOf(purple, betweenPads).firstOrNull { on(it.switch) && on(it.auto) }
        new.addProperty("$AUTO.First crush leap", first != null)
        target(AUTO, "First crush leap", first ?: purple)
        new.addProperty("$AUTO.Second crush leap", on(yellow.switch) && on(yellow.auto))
        target(AUTO, "Second crush leap", yellow)

        for (group in listOf(FAST, AUTO)) {
            copy("Disable after Blood Open", "$group.Disable after Blood Open")
            copy("Leap Melody", "$group.Leap Melody")
            for (s in sections) {
                copy(s, "$group.$s.Name")
                copy("$s class", "$group.$s.Class")
            }
        }
        new.addProperty("$FAST.Door opener leap", on("Door opener leap"))
        new.addProperty("$AUTO.Door opener leap", on("Door opener leap") && on("Door opener auto"))
        new.addProperty("$FAST.P3 leap", on("P3 leap"))
        new.addProperty("$AUTO.P3 leap", on("P3 leap") && on("P3 leap auto"))
        copy("Only when gate blown", "$AUTO.Only when gate blown")
        return new
    }
}
