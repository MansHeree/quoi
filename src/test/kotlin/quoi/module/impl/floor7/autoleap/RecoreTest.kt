package quoi.module.impl.floor7.autoleap

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecoreTest {
    private val inCore = setOf("Tank", "Mage")
    private val atDoor = setOf("Archer", "Healer")
    private fun choose(vararg team: String) = Recore.choose(team.toList(), { it in inCore }, { it in atDoor })

    @Test fun `someone in the core beats someone at the door`() = assertEquals("Mage" to true, choose("Archer", "Mage"))

    @Test fun `someone at the door when nobody is in the core`() =
        assertEquals("Archer" to false, choose("Berserk", "Archer", "Healer"))

    @Test fun `team order breaks ties`() = assertEquals("Tank" to true, choose("Tank", "Mage"))

    @Test fun `nobody there means no recore`() = assertNull(choose("Berserk"))
}
