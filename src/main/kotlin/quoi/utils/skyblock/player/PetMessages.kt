package quoi.utils.skyblock.player

internal object PetMessages {
    val autopet = Regex("^Autopet equipped your \\[Lvl (\\d+)] (.+?)! VIEW RULE$")

    /**
     * Whether a pet chat message is read. Autopet rules fire as you join a server (entering a dungeon), before the
     * SkyBlock scoreboard has arrived, so Autopet counts anywhere on Hypixel; the rest only once you're in SkyBlock.
     * Missing that join message left the pet from the last run tracked (Phoenix), and Auto Invincibility skipped its rod swap.
     */
    fun heard(message: String, inSkyblock: Boolean, onHypixel: Boolean): Boolean =
        inSkyblock || onHypixel && autopet.matches(message)
}
