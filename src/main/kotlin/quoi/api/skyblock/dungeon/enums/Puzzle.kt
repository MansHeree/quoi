package quoi.api.skyblock.dungeon.enums

/*
 * from Odin (BSD-3-Clause)
 * copyright (c) 2025, odtheking
 * original: https://github.com/odtheking/Odin/blob/main/src/main/kotlin/com/odtheking/odin/utils/skyblock/dungeon/DungeonEnums.kt
 */

/**
 * Enumeration representing puzzles in a dungeon.
 *
 * @property displayName The display name of the puzzle.
 * @property status The current status of the puzzle. Defaults to `null`.
 * @property player Who solved or failed it, if chat or the tab list said so.
 */
enum class Puzzle(val displayName: String, var status: PuzzleStatus? = null) {
    UNKNOWN("???"),
    BLAZE("Higher Or Lower"),
    BEAMS("Creeper Beams"),
    WEIRDOS("Three Weirdos"),
    TTT("Tic Tac Toe"),
    WATER_BOARD("Water Board"),
    TP_MAZE("Teleport Maze"),
    BOULDER("Boulder"),
    ICE_FILL("Ice Fill"),
    ICE_PATH("Ice Path"),
    QUIZ("Quiz"),
    BOMB_DEFUSE("Bomb Defuse");

    /** The names of its rooms; Blaze has two. */
    val rooms: List<String>
        get() = if (this == BLAZE) listOf("Higher Blaze", "Lower Blaze") else listOf(displayName)

    var player: String? = null
        private set

    // chat said it's done; the tab list can go on showing it as open (Blaze, until its chest is opened)
    private var announced = false

    /** What the tab list shows; it names the [player] of a failed puzzle. */
    fun onTab(status: PuzzleStatus, player: String? = null) {
        if (status == PuzzleStatus.Incomplete && announced) return
        if (status != this.status) this.player = null
        if (player != null) this.player = player
        if (status == PuzzleStatus.Failed) announced = false
        this.status = status
    }

    /**
     * What a chat line said. A mod can announce a failed puzzle as done all the same, so only an [official] line, the
     * game's own, turns a failed one into a finished one. It's also right about the name.
     */
    fun announce(status: PuzzleStatus, player: String?, official: Boolean) {
        val done = status == PuzzleStatus.Completed
        if (done && this.status == PuzzleStatus.Failed && !official) return
        if (!done || official || this.status != status || this.player == null) this.player = player
        announced = done
        this.status = status
    }

    fun reset() {
        status = null
        player = null
        announced = false
    }
}

sealed class PuzzleStatus {
    data object Completed : PuzzleStatus()
    data object Failed : PuzzleStatus()
    data object Incomplete : PuzzleStatus()
}
