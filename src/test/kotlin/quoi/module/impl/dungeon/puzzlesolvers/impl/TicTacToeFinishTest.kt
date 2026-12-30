package quoi.module.impl.dungeon.puzzlesolvers.impl

import kotlin.test.*

/** X is the game, which moves first; O is the player. */
class TicTacToeFinishTest {
    private val finish = TicTacToeFinish()

    private fun board(vararg rows: String) =
        rows.joinToString("").map { if (it == '_') '\u0000' else it }.toCharArray().also { assertEquals(9, it.size) }

    private val sevenMarks = board("XOX", "XO_", "OX_")
    private val tie = board("XOX", "XOO", "OX_")
    private val fullTie = board("XOX", "XOO", "OXX")

    @Test
    fun `your last move finishes a board that can't be lost any more`() {
        assertFalse(finish.isSolved(sevenMarks, 10_000))
        finish.onOwnMove(10_500)
        assertFalse(finish.isSolved(sevenMarks, 10_550))
        assertTrue(finish.isSolved(tie, 10_700))
    }

    @Test
    fun `says so once`() {
        finish.onOwnMove(10_500)
        assertTrue(finish.isSolved(tie, 10_700))
        assertFalse(finish.isSolved(tie, 10_750))
        finish.onOwnMove(11_000)
        assertFalse(finish.isSolved(tie, 11_050))
        assertFalse(finish.isSolved(fullTie, 11_500))
    }

    @Test
    fun `not while the game's last move wins`() {
        val lost = board("XOX", "OXO", "OX_")
        finish.onOwnMove(10_500)
        assertFalse(finish.isSolved(lost, 10_700))
        assertFalse(finish.isSolved(board("XOX", "OXO", "OXX"), 13_000))
    }

    @Test
    fun `not when somebody else made the last move`() {
        finish.onOwnMove(10_500)
        assertFalse(finish.isSolved(board("X_X", "XO_", "O__"), 10_700))
        assertFalse(finish.isSolved(tie, 14_000))
        finish.onOwnMove(14_100)
        assertFalse(finish.isSolved(tie, 14_150))
    }

    @Test
    fun `not when you walk into a finished board`() {
        assertFalse(finish.isSolved(board("XO_", "___", "___"), 10_000)) // the maps load one by one
        assertFalse(finish.isSolved(fullTie, 10_100))
    }

    @Test
    fun `counts again after a reset`() {
        finish.onOwnMove(10_500)
        assertTrue(finish.isSolved(tie, 10_700))
        assertFalse(finish.isSolved(board("___", "___", "___"), 20_000))
        finish.onOwnMove(40_000)
        assertTrue(finish.isSolved(tie, 40_200))
    }
}
