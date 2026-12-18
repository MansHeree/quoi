package quoi.module.impl.dungeon.autop3

import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import net.minecraft.core.BlockPos
import quoi.config.BlockPosAdapter
import quoi.config.typeAdapter
import quoi.config.typedEntries
import quoi.module.impl.dungeon.autop3.rings.*
import kotlin.test.*

class P3ConfigTest {
    private val gson = GsonBuilder().registerTypeHierarchyAdapter(
        BlockPos::class.java,
        BlockPosAdapter()
    ).registerTypeAdapterFactory(typeAdapter<P3Action>()).create()
    private val listType = object : TypeToken<List<P3Ring>>() {}.type

    @Test
    fun everyActionSurvivesSaveAndReload() {
        val originals = typedEntries<P3Action>().map { (_, create) -> P3Ring(1.0, 2.0, 3.0, create()) }
        assertEquals(13, originals.size)
        val restored: List<P3Ring> = gson.fromJson(gson.toJson(originals, listType), listType)
        assertEquals(originals.map { it.action::class }, restored.map { it.action::class })
    }

    @Test
    fun anglesItemsAndTriggerOptionsSurviveReload() {
        val ring = P3Ring(
            12.0, 34.0, 56.0, UseAction(125f, -32f, "ASPECT_OF_THE_VOID"),
            listOf(RotateAction(-90f, 20f)), radius = 1.25, delay = 150, trigger = true, termclose = true
        )
        ring.setActive()
        ring.setTriggered()
        val restored: List<P3Ring> = gson.fromJson(gson.toJson(listOf(ring), listType), listType)
        val copy = restored.single()
        val action = assertIs<UseAction>(copy.action)
        assertEquals(125f, action.yaw)
        assertEquals(-32f, action.pitch)
        assertEquals("ASPECT_OF_THE_VOID", action.item)
        assertEquals(-90f, assertIs<RotateAction>(copy.subActions.single()).yaw)
        assertEquals(1.25, copy.radius)
        assertEquals(150, copy.delay)
        assertTrue(copy.trigger && copy.termclose)
        assertFalse(copy.active || copy.triggered)
    }

    @Test
    fun rectangularTriggerAndTargetedBoomSurviveReload() {
        val ring = P3Ring(
            4.0,
            5.0,
            6.0,
            BoomAction(target = BlockPos(9, 123, 50)),
            radiusX = 0.5,
            radiusZ = 3.0,
            height = 1.0,
            termclose = true
        )
        val restored: List<P3Ring> = gson.fromJson(gson.toJson(listOf(ring), listType), listType)
        val copy = restored.single()
        assertEquals(BlockPos(9, 123, 50), assertIs<BoomAction>(copy.action).target)
        assertEquals(3.5, copy.boundingBox().minX)
        assertEquals(4.5, copy.boundingBox().maxX)
        assertEquals(3.0, copy.boundingBox().minZ)
        assertEquals(9.0, copy.boundingBox().maxZ)
        assertTrue(copy.termclose)
    }

    @Test
    fun walkWithoutPitchDoesNotRequestALevelCamera() {
        val walk = gson.fromJson("{\"type\":\"walk\",\"yaw\":90}", P3Action::class.java)
        assertNull(assertIs<WalkAction>(walk).pitch)
    }
}
