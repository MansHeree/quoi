package quoi.module.impl.general

import com.mojang.blaze3d.platform.InputConstants
import quoi.QuoiMod.mc
import quoi.api.events.ChatEvent
import quoi.api.events.KeyEvent
import quoi.api.events.MouseEvent
import quoi.api.events.core.on
import quoi.module.Module
import quoi.utils.ChatUtils

/**
 * Command shortcuts you choose: typing one runs its command instead (/dn runs /warp dungeon_hub), keeping anything typed
 * after it; and keys that run a command when they're pressed with no menu open.
 */
object CommandShortcuts : Module(
    "Command Shortcuts",
    area = null,
    desc = "Your own command shortcuts (/dn runs /warp dungeon_hub) and keys that run a command."
) {
    private val shortcuts by stringList(
        "Shortcuts",
        mutableListOf<String>(),
        desc = "A shortcut, '=', and the command it runs, like \"/dn = /warp dungeon_hub\". Anything typed after the " +
            "shortcut is kept, so \"/m = /msg\" turns /m Player hi into /msg Player hi.",
        placeholder = "/dn = /warp dungeon_hub"
    )
    private val commandKeys by stringList(
        "Command keys",
        mutableListOf<String>(),
        desc = "A key, '=', and the command it runs, like \"H = /stats\". Keys are named like H, F6, CAPS LOCK, " +
            "LEFT CONTROL, GRAVE ACCENT or MOUSE 4. They work with no menu open, and the key still does its usual job.",
        placeholder = "H = /stats"
    )

    // (set while a shortcut's command is being sent, so it isn't looked up again)
    private var sending = false

    init {
        on<ChatEvent.Sent> {
            if (!isCommand || sending) return@on
            val typed = message.removePrefix("/")
            val name = typed.substringBefore(' ')
            val command =
                entries(shortcuts).firstOrNull { it.first.equals(name, ignoreCase = true) }?.second ?: return@on
            cancel()
            run(command + typed.substring(name.length))
        }
        // (key presses only come through here with no menu open)
        on<KeyEvent.Press> { pressed(InputConstants.Type.KEYSYM, key) }
        on<MouseEvent.Click> { if (state && mc.gui.screen() == null) pressed(InputConstants.Type.MOUSE, button) }
    }

    private fun pressed(type: InputConstants.Type, code: Int) {
        for ((name, command) in entries(commandKeys)) {
            val key = keyNamed(name) ?: continue
            if (key.type == type && key.value == code) run(command)
        }
    }

    private fun run(command: String) {
        sending = true
        try {
            ChatUtils.commandAny(command)
        } finally {
            sending = false
        }
    }

    /** The "name = command" lines, both sides trimmed and without a leading slash. */
    private fun entries(lines: Collection<String>): List<Pair<String, String>> = lines.mapNotNull { line ->
        val at = line.indexOf('=')
        if (at <= 0) return@mapNotNull null
        val name = line.substring(0, at).trim().removePrefix("/").trim()
        val command = line.substring(at + 1).trim().removePrefix("/").trim()
        if (name.isEmpty() || command.isEmpty()) null else name to command
    }

    // (H, F6, CAPS LOCK, LEFT CONTROL, MOUSE 4, or a full name like key.keyboard.h)
    private fun keyNamed(name: String): InputConstants.Key? {
        val lower = name.trim().lowercase()
        val dotted = lower.replace(Regex("[\\s_]+"), ".")
        return listOf(lower, "key.keyboard.$dotted", "key.$dotted").firstNotNullOfOrNull {
            runCatching { InputConstants.getKey(it) }.getOrNull()?.takeIf { key -> key != InputConstants.UNKNOWN }
        }
    }
}
