package quoi.module.impl.dungeon.autop3

import net.minecraft.world.phys.Vec3
import quoi.module.impl.dungeon.autop3.rings.WalkAction
import kotlin.test.*

class P3RingTest {
    @Test
    fun walkingPersistsAfterLeavingItsTriggerRing() {
        val ring = P3Ring(0.0, 0.0, 0.0, WalkAction())
        ring.setActive()
        ring.setTriggered()
        ring.actionReady = true
        assertFalse(ring.updateState(Vec3(5.0, 0.0, 5.0), Vec3(4.0, 0.0, 4.0)))
        assertTrue(ring.active)
        assertTrue(ring.actionReady)
        assertFalse(ring.triggered)
    }

    @Test
    fun crossingRingBetweenTicksTriggersIt() {
        val ring = P3Ring(0.0, 0.0, 0.0, WalkAction())
        assertTrue(ring.updateState(Vec3(2.0, 0.5, 0.0), Vec3(-2.0, 0.5, 0.0)))
        ring.setActive()
        assertFalse(ring.actionReady)
    }
}
