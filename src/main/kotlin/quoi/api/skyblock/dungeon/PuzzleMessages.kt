package quoi.api.skyblock.dungeon

import quoi.api.skyblock.dungeon.enums.Puzzle
import quoi.api.skyblock.dungeon.enums.PuzzleStatus

// an emblem can stand after the name or before the rank (ironman: "[MVP+] Name ♲: ...")
internal val partyMessageRegex =
    Regex("^Party > (?:[^\\w\\s\\[]+ )?(?:\\[[^]]+] )*(?<sender>\\w+)(?: [^\\w\\s:]+)?: (?<message>.+)$")

/**
 * What a chat line says about a puzzle. An [official] line comes from the game, which sends it to the whole team; the
 * others are what a teammate's mod sent to party chat.
 */
internal data class PuzzleNews(
    val puzzle: Puzzle,
    val status: PuzzleStatus,
    val official: Boolean,
    val failedBy: String? = null
)

/** Reads puzzle news out of chat. The game only announces some puzzles; the tab list has the rest. */
internal object PuzzleMessages {
    private val gameRegex = Regex("^PUZZLE (SOLVED|FAIL)! (\\w+) (.+)$")
    private val gameDeeds = mapOf(
        "fooled by" to Puzzle.WEIRDOS,
        "Tic Tac Toe" to Puzzle.TTT,
        "a Blaze" to Puzzle.BLAZE,
        "silverfish" to Puzzle.ICE_PATH
    )
    private val quizRegex =
        Regex(
            "^\\[STATUE] Oruo the Omniscient: (\\w+) (answered the final question correctly|chose the wrong answer)!.*$"
        )
    private val ownDraftRegex = Regex("^You used the Architect's First Draft to reset (.+)!$")

    // "Blaze done!", "Blaze puzzle solved!", "SomeMod » Ice Fill solved in 12.34s! (New PB)"
    private val doneRegex =
        Regex("^(?:\\w+ » )?(.+?)(?: puzzle)? (?:done|finished|solved|completed?)(?: in [\\d.:ms ]+)?(?:\\s*[!.(].*)?$")
    private val draftRegex = Regex("^used draft to reset (.+?)(?:\\s*[!.(].*)?$")

    private val names = Puzzle.entries.associateBy { it.displayName.lowercase() } + mapOf(
        "blaze" to Puzzle.BLAZE,
        "higher blaze" to Puzzle.BLAZE,
        "lower blaze" to Puzzle.BLAZE,
        "beams" to Puzzle.BEAMS,
        "creeper" to Puzzle.BEAMS,
        "weirdos" to Puzzle.WEIRDOS,
        "3 weirdos" to Puzzle.WEIRDOS,
        "ttt" to Puzzle.TTT,
        "water" to Puzzle.WATER_BOARD,
        "waterboard" to Puzzle.WATER_BOARD,
        "maze" to Puzzle.TP_MAZE,
        "tp maze" to Puzzle.TP_MAZE,
        "icefill" to Puzzle.ICE_FILL,
        "icepath" to Puzzle.ICE_PATH,
        "trivia" to Puzzle.QUIZ
    )

    fun read(message: String): PuzzleNews? = readGame(message) ?: readParty(message)

    private fun readGame(message: String): PuzzleNews? {
        gameRegex.matchEntire(message)?.destructured?.let { (result, player, deed) ->
            val puzzle = gameDeeds.entries.find { it.key in deed }?.value ?: return null
            return if (result == "SOLVED") PuzzleNews(puzzle, PuzzleStatus.Completed, true)
            else PuzzleNews(puzzle, PuzzleStatus.Failed, true, player)
        }
        quizRegex.matchEntire(message)?.destructured?.let { (player, deed) ->
            return if (deed.startsWith("answered")) PuzzleNews(Puzzle.QUIZ, PuzzleStatus.Completed, true)
            else PuzzleNews(Puzzle.QUIZ, PuzzleStatus.Failed, true, player)
        }
        val reset = ownDraftRegex.matchEntire(message)?.groupValues?.get(1)?.lowercase() ?: return null
        return names[reset]?.let { PuzzleNews(it, PuzzleStatus.Incomplete, true) }
    }

    private fun readParty(message: String): PuzzleNews? {
        val party = partyMessageRegex.matchEntire(message) ?: return null
        val text = party.groups["message"]!!.value.lowercase().trim()
        draftRegex.matchEntire(text)?.let { reset ->
            return names[reset.groupValues[1]]?.let { PuzzleNews(it, PuzzleStatus.Incomplete, false) }
        }
        val puzzle = names[doneRegex.matchEntire(text)?.groupValues?.get(1)] ?: return null
        return PuzzleNews(puzzle, PuzzleStatus.Completed, false)
    }
}
