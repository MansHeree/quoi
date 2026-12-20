package quoi.module.impl.floor7.autoleap.impl

import com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT
import net.minecraft.world.phys.AABB
import quoi.QuoiMod.logger
import quoi.api.events.MouseEvent
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.enums.Phase
import quoi.module.Module
import quoi.module.impl.floor7.autoleap.LeapSettings
import quoi.module.impl.floor7.autoleap.LeapTarget
import quoi.module.impl.floor7.autoleap.Leaps
import quoi.module.impl.floor7.autoleap.Recore
import quoi.utils.skyblock.item.ItemUtils.skyblockId

class FastLeap(parent: Module) : LeapSettings(parent, "Fast Leap", automatic = false) {
    private val yellow = LeapTarget(
        this,
        "Yellow pad leap",
        "Leap from the yellow pad."
    ) { Floor7.inPhase(Phase.P2) && at(AABB(24.0, 170.0, 86.0, 41.0, 172.0, 103.0)) }
    private val purple = LeapTarget(
        this,
        "Purple pad leap",
        "Leap from the purple pad."
    ) { Floor7.inPhase(Phase.P2) && at(AABB(106.0, 170.0, 86.0, 125.0, 172.0, 103.0)) }
    private val betweenPads = LeapTarget(
        this,
        "Between PY pad leap",
        "Leap from between the purple and yellow pads."
    ) { Floor7.inPhase(Phase.P2) && at(AABB(41.0, 163.0, 86.0, 106.0, 172.0, 103.0)) }
    private val stormDeath = LeapTarget(
        this,
        "Storm death leap",
        "Leap from P2, outside the pads and the area between them."
    ) {
        Floor7.inPhase(Phase.P2) && Floor7.inPhaseAt(Phase.P2) && !purple.matches() && !yellow.matches() &&
            !betweenPads.matches()
    }

    private val recore by switch(
        "Recore",
        desc = "In P3, a left click leaps to whichever teammate is in the core, or else waiting at its door, even before section 4 " +
            "is done (an early enter). If nobody is there, or you are, you get your usual leap."
    )

    private val spiritLeapIds = setOf("INFINITE_SPIRIT_LEAP", "SPIRIT_LEAP")
    private val targets = listOf(crystal, predev, relic, p1, p4, yellow, purple, betweenPads, stormDeath, middle, i4)

    init {
        on<MouseEvent.Click> {
            if (button != MOUSE_BUTTON_LEFT || !state || player.mainHandItem.skyblockId !in spiritLeapIds) return@on
            if (!doorOpenerLeap && !p3.value && !recore && targets.none { it.enabled }) return@on
            cancel()
            if (attemptLeap() || recoreLeap()) return@on
            if (!p3.value || !Floor7.inF7Boss) return@on
            leapToSection(Floor7.getStageAt())
        }
    }

    private fun recoreLeap(): Boolean {
        if (!recore || !Floor7.inPhase(Phase.P3) || Recore.youAreThere()) return false
        val (target, inCore) = Recore.target() ?: return false
        logger.info("[FastLeap] recore: leaping to {} {}", target.name, if (inCore) "in the core" else "at the core door")
        Leaps.leap(target.name)
        return true
    }

    private fun attemptLeap(): Boolean {
        if (!Dungeon.inBoss) {
            val opener = Dungeon.doorOpener
            return opener != "Unknown" && leapToDoorOpener(opener)
        }
        if (!Floor7.inF7Boss) return false
        val target = targets.firstOrNull { it.enabled && it.matches() } ?: return false
        return target.leap()
    }
}
