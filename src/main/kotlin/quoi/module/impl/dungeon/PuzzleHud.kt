package quoi.module.impl.dungeon

import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Dungeon.inBoss
import quoi.api.skyblock.dungeon.Dungeon.inDungeons
import quoi.api.skyblock.dungeon.enums.Puzzle
import quoi.api.skyblock.dungeon.enums.PuzzleStatus
import quoi.api.skyblock.location.Island
import quoi.module.Module
import quoi.utils.ui.data.TextAlignment
import quoi.utils.ui.textPair

object PuzzleHud : Module(
    "Puzzle HUD",
    desc = "Lists the run's puzzles and who finished them. Reads the tab list, the game's chat lines and " +
        "your teammates' completion messages.",
    area = Island.Dungeon
) {
    private val showNames by switch(
        "Show names",
        true,
        desc = "Shows who solved or failed a puzzle, when a message or the tab list said so."
    )
    private val hideInBoss by switch("Hide in boss", true, desc = "Hides the list in the boss room.")

    private val total get() = maxOf(Dungeon.puzzleCount, Dungeon.puzzles.size)

    @Suppress("unused")
    private val hud by textHud("Puzzles", toggleable = false, alignment = TextAlignment.Left) {
        visibleIf { inDungeons && total > 0 && !(hideInBoss && inBoss) }

        column {
            fun line(label: String, shown: () -> Boolean, value: () -> String) = textPair(
                string = "$label:",
                supplier = value,
                labelColour = colour,
                shadow = shadow,
                font = font
            ).apply {
                operation {
                    element.enabled = shown()
                    false
                }
            }

            line("Puzzles", { true }) {
                if (preview) "1/4" else "${Dungeon.puzzles.count { it.status == PuzzleStatus.Completed }}/$total"
            }
            Puzzle.entries.filter { it != Puzzle.UNKNOWN }.forEach { puzzle ->
                val label = if (puzzle == Puzzle.BLAZE) "Blaze" else puzzle.displayName
                line(label, { if (preview) puzzle in example else puzzle in Dungeon.puzzles }) {
                    if (preview) example[puzzle].orEmpty() else describe(puzzle.status, puzzle.player)
                }
            }
            line("Not found yet", { preview || total > Dungeon.puzzles.size }) {
                if (preview) "1" else "${total - Dungeon.puzzles.size}"
            }
        }
    }.setting()

    private val example
        get() = mapOf(
            Puzzle.BLAZE to describe(PuzzleStatus.Completed, "Player1"),
            Puzzle.WATER_BOARD to describe(PuzzleStatus.Incomplete, null),
            Puzzle.QUIZ to describe(PuzzleStatus.Failed, "Player2")
        )

    private fun describe(status: PuzzleStatus?, player: String?): String {
        val name = if (showNames && player != null) " §7($player)" else ""
        return when (status) {
            PuzzleStatus.Completed -> "§aDone$name"
            PuzzleStatus.Failed -> "§cFailed$name"
            else -> "§eNot done"
        }
    }
}
