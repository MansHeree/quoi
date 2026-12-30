package quoi.module.impl.dungeon

import quoi.api.abobaui.dsl.px
import quoi.api.abobaui.elements.impl.Text.Companion.shadow
import quoi.api.abobaui.elements.impl.Text.Companion.string
import quoi.api.colour.Colour
import quoi.api.colour.colour
import quoi.api.events.TickEvent
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Dungeon.inBoss
import quoi.api.skyblock.dungeon.Dungeon.inDungeons
import quoi.api.skyblock.dungeon.PuzzleRooms
import quoi.api.skyblock.dungeon.enums.Puzzle
import quoi.api.skyblock.dungeon.enums.PuzzleStatus
import quoi.api.skyblock.location.Island
import quoi.module.Module
import quoi.utils.ui.data.TextAlignment

object PuzzleHud : Module(
    "Puzzle HUD",
    desc = "Lists the run's puzzles and who finished them. Reads the tab list, the scanned rooms, the game's chat " +
        "lines and your teammates' completion messages.",
    area = Island.Dungeon
) {
    private val showNames by switch(
        "Show names",
        true,
        desc = "Shows who solved or failed a puzzle, when a message or the tab list said so."
    )
    private val showUnopened by switch(
        "Show unopened",
        true,
        desc = "Names puzzles as soon as their room is scanned. The star is grey until someone opens the room."
    )
    private val hideInBoss by switch("Hide in boss", true, desc = "Hides the list in the boss room.")

    private const val DONE = "§a✔"
    private const val FAILED = "§c✖"
    private const val OPENED = "§6✦"
    private const val UNOPENED = "§7✦"

    private var found = emptyList<Puzzle>()
    private var lines = emptyList<String>()

    @Suppress("unused")
    private val hud by textHud("Puzzles", toggleable = false, alignment = TextAlignment.Left) {
        visibleIf { inDungeons && lines.isNotEmpty() && !(hideInBoss && inBoss) }

        val hudShadow = shadow
        val nameColour = colour { if (colour.rgb == Colour.WHITE.rgb) Colour.MINECRAFT_YELLOW.rgb else colour.rgb }

        column(gap = 4.px) {
            repeat(Puzzle.entries.size + 1) { index ->
                text("", font, nameColour, size = 18.px) {
                    shadow = hudShadow
                    operation {
                        val line = (if (preview) example() else lines).getOrNull(index)
                        enabled = line != null
                        if (line != null) string = if (font.name == "Minecraft") line else line.plainSymbols()
                        false
                    }
                }
            }
        }
    }.setting()

    init {
        on<TickEvent.End> {
            val scanned = if (showUnopened) PuzzleRooms.scanned() else emptySet()
            val known = Puzzle.entries.filter { it in Dungeon.puzzles || it in scanned }
            // a puzzle keeps its place in the list
            found = found.filter { it in known } + known.filter { it !in found }

            val unknown = (Dungeon.puzzleCount - found.size).coerceAtLeast(0)
            lines = withTitle(found.map { line(it, symbol(it), it.player) } + List(unknown) { line(Puzzle.UNKNOWN) })
        }
    }

    private fun symbol(puzzle: Puzzle) = when {
        puzzle.status == PuzzleStatus.Completed -> DONE
        puzzle.status == PuzzleStatus.Failed -> FAILED
        puzzle in Dungeon.puzzles -> OPENED
        else -> UNOPENED
    }

    private fun line(puzzle: Puzzle, symbol: String = UNOPENED, player: String? = null): String {
        val name = if (puzzle == Puzzle.BLAZE) "Blaze" else puzzle.displayName
        return "$name§8: [$symbol§8]" + if (showNames && player != null) " §7(§6$player§7)" else ""
    }

    private fun withTitle(puzzles: List<String>) =
        if (puzzles.isEmpty()) puzzles else listOf("§5Puzzles §8(§3${puzzles.size}§8)") + puzzles

    private fun example() = withTitle(
        listOf(
            line(Puzzle.BLAZE, DONE, "Player1"),
            line(Puzzle.QUIZ, FAILED, "Player2"),
            line(Puzzle.WATER_BOARD, OPENED),
            line(Puzzle.ICE_FILL),
            line(Puzzle.UNKNOWN)
        )
    )

    // the custom font doesn't have the tab list's symbols
    private fun String.plainSymbols() = replace('✔', '√').replace('✖', '×').replace('✦', '•')
}
