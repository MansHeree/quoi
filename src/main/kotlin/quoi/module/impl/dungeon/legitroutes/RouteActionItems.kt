package quoi.module.impl.dungeon.legitroutes

internal object RouteActionItems {
    fun sneakReady(action: String, localSneak: Boolean, sentSneak: Boolean) = when (action) {
        "aotv" -> !localSneak && !sentSneak
        "etherwarp" -> localSneak && sentSneak
        else -> true
    }
    fun required(action: String) = when (action) {
        "mine", "use" -> "pickaxe"
        "etherwarp", "aotv" -> "Aspect of the Void"
        "kill" -> "Spirit Sceptre"
        "boom", "boom-term" -> "Superboom TNT"
        "term" -> "Terminator"
        else -> null
    }
    fun matches(action: String, id: String?, pickaxe: Boolean) = when (action) {
        "mine", "use" -> pickaxe || id == "DUNGEONBREAKER"
        "etherwarp", "aotv" -> id == "ASPECT_OF_THE_VOID"
        "kill" -> id == "BAT_WAND"
        "boom", "boom-term" -> id == "INFINITE_SUPERBOOM_TNT" || id == "SUPERBOOM_TNT"
        "term" -> id == "TERMINATOR"
        else -> true
    }
    fun normalize(action: String) = when (val name = action.lowercase()) {
        "ew" -> "etherwarp"
        "atov", "teleport", "aotv_nosneak" -> "aotv"
        "aotv_sneak" -> "etherwarp"
        "break" -> "mine"
        "bat" -> "kill"
        else -> name
    }
}
