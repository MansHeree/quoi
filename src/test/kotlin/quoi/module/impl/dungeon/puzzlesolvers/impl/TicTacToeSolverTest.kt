package quoi.module.impl.dungeon.puzzlesolvers.impl

import kotlin.test.*

/** X is the game, which moves first and last; O is the player. */
class TicTacToeSolverTest {
    private fun solved(vararg rows: String): Boolean {
        val board = rows.joinToString("").map { if (it == '_') '\u0000' else it }.toCharArray()
        assertEquals(9, board.size)
        return isSolved(board)
    }

    @Test
    fun `solved once the game's last move can't win`() {
        assertTrue(solved("XOX", "XOO", "OX_"))
        assertTrue(solved("XOX", "_XO", "OXO"))
    }

    @Test
    fun `not while the game can still win or has won`() {
        assertFalse(solved("XOX", "OXO", "OX_"))
        assertFalse(solved("XO_", "OXX", "OOX"))
        assertFalse(solved("XXX", "OOX", "OO_"))
    }

    @Test
    fun `only with 8 marks`() {
        assertFalse(solved("___", "___", "___"))
        assertFalse(solved("XOX", "XO_", "OX_"))
        assertFalse(solved("XOX", "XOO", "OXX"))
    }
}
