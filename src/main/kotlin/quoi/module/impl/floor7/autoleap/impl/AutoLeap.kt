package quoi.module.impl.floor7.autoleap.impl

import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.world.phys.AABB
import quoi.QuoiMod.logger
import quoi.api.events.BossBarEvent
import quoi.api.events.ChatEvent
import quoi.api.events.DungeonEvent
import quoi.api.events.PacketEvent
import quoi.api.events.TickEvent
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.enums.DungeonClass
import quoi.api.skyblock.dungeon.enums.Phase
import quoi.api.skyblock.dungeon.enums.Stage
import quoi.module.Module
import quoi.module.impl.floor7.autoleap.LeapSettings
import quoi.module.impl.floor7.autoleap.LeapTarget
import quoi.module.impl.floor7.autoleap.Leaps
import quoi.module.settings.UIComponent.Companion.childOf
import quoi.utils.skyblock.item.ItemUtils.skyblockId

class AutoLeap(parent: Module) : LeapSettings(parent, "Auto Leap", automatic = true) {
    private val firstCrush = LeapTarget(
        this, "First crush leap", "Leap after Storm's first crush, from any position."
    ) { Floor7.inPhase(Phase.P2) }
    private val secondCrush = LeapTarget(
        this, "Second crush leap", "Leap after Storm's second crush, from any position."
    ) { Floor7.inPhase(Phase.P2) }
    private val stormDeath = LeapTarget(
        this, "Storm death leap", "Leap on Storm's death message, from any position."
    ) { Floor7.inPhase(Phase.P2) }
    private val stormEnrage = LeapTarget(
        this, "Storm enrage leap", "Leap when Storm becomes enraged while P2 is active."
    ) { Floor7.inPhase(Phase.P2) }
    private val whenBlown by switch("Only when gate blown", desc = "Also waits for the gate, or the Core entrance in section 4.").childOf(p3)
    private val recore by switch(
        "Recore",
        desc = "Once section 4 is done, leap to whichever teammate is in the core or waiting at its door, as soon as one is. " +
            "Doesn't leap if you're there already. Takes over from the S4 leap."
    )
    private var recoreArmed = false
    private var recoreWaiting = false
    // (in front of the core's door on section 4's side, where people wait for it to open (54.5, 115, 50.5), and its entrance)
    private val coreDoor = AABB(50.0, 110.0, 48.0, 59.0, 121.0, 59.0)
    private val s2Stack = LeapTarget(
        this, "S2 stack leap",
        "In section 2, after your first terminal, leap to the target to stack their terminal. Doesn't leap if you had " +
            "Melody or that terminal finished the section. The section leaps carry on as normal after it.",
        defaultClass = DungeonClass.Berserk
    ) { Floor7.inPhase(Phase.P3) }
    private var s2StackDone = false
    private var hadMelody = false
    private var crystalCount = 0
    private var crushCount = 0
    private var p4Leaped = false
    private var pickedUpRelic = false
    private val relicIds = setOf("GREEN_KING_RELIC", "PURPLE_KING_RELIC", "BLUE_KING_RELIC", "ORANGE_KING_RELIC", "RED_KING_RELIC")

    init {
        on<DungeonEvent.StageComplete> {
            logSection("objectives done", stage)
            if (stage == Stage.S4) armRecore()
            if (!whenBlown) completeSection(stage)
        }
        on<DungeonEvent.StageComplete.Full> {
            logSection("objectives done + gate blown", stage)
            if (stage == Stage.S4) armRecore()
            if (whenBlown) completeSection(stage)
        }

        on<ChatEvent.Packet> {
            if (!Floor7.inF7Boss) return@on
            when (unformatted) {
                "[BOSS] Storm: Oof", "[BOSS] Storm: Ouch, that hurt!" -> when (++crushCount) {
                    1 -> firstCrush.leap()
                    2 -> secondCrush.leap()
                }
                "The Energy Laser is charging up!" -> if (p1.enabled && ++crystalCount == 2) p1.leap()
                "⚠ Storm is enraged! ⚠" -> stormEnrage.leap()
                "[BOSS] Storm: I'd be happy to show you what that's like!" -> predev.leap()
                "[BOSS] Necron: Goodbye." -> middle.leap()
                "[BOSS] Storm: I should have known that I stood no chance." -> stormDeath.leap()
                "${player.name.string} picked up an Energy Crystal!" -> crystal.leap()
                else -> if (Floor7.inStage(Stage.S1, Stage.S2) && Regex("^${Regex.escape(player.name.string)} completed (?:a )?device!").containsMatchIn(unformatted)) {
                    i4.leap()
                }
            }
        }

        // S2 stack leap: only your first terminal in section 2 counts, whatever it was and however long it took
        on<ChatEvent.Packet> {
            if (!s2Stack.enabled || s2StackDone || !s2Stack.matches()) return@on
            val (done, total) = Regex("^${Regex.escape(player.name.string)} (?:activated|completed) (?:a )?terminal! \\((\\d)/(\\d)\\)")
                .find(unformatted)?.destructured ?: return@on
            // (section 2 is the only one with 8 objectives; the stage itself can still read section 1 until its gate goes)
            if (Floor7.getStageAt() != Stage.S2 && total != "8") return@on
            s2StackDone = true
            if (hadMelody) {
                logger.info("[AutoLeap] S2 stack skipped: you had Melody in section 2")
                return@on
            }
            stackTerminal(done.toInt(), total.toInt())
        }

        // (Melody opening for you in section 2 means you stay: the completion message doesn't say which terminal it was)
        on<PacketEvent.Received, ClientboundOpenScreenPacket> {
            if (packet.title.string.contains("Click the button on time!") && Floor7.getStageAt() == Stage.S2) hadMelody = true
        }

        on<BossBarEvent.Update> {
            if (!p4.enabled || p4Leaped || !p4.matches()) return@on
            if (progress !in 0.001f..0.051f || !unformatted.contains("necron", ignoreCase = true)) return@on
            p4Leaped = true
            p4.leap()
        }

        on<TickEvent.End> {
            if (pickedUpRelic || !relic.enabled || !relic.matches()) return@on
            if (player.inventory.getItem(8).skyblockId !in relicIds) return@on
            pickedUpRelic = relic.leap()
        }

        // Recore: from the end of section 4 until a teammate is in the core, or at its door waiting for it to open
        on<TickEvent.End> {
            if (!recoreWaiting) return@on
            if (!recore || !Floor7.inPhase(Phase.P3)) {
                recoreWaiting = false
                return@on
            }
            if (Floor7.getStageAt() == Stage.S5 || coreDoor.contains(player.position())) {
                recoreWaiting = false
                logger.info("[AutoLeap] recore skipped: you are at the core already")
                return@on
            }
            if (Dungeon.isDead) return@on
            val alive = Dungeon.dungeonTeammatesNoSelf.filter { !it.isDead }
            val inCore = alive.firstOrNull { (it.entity as? AbstractClientPlayer)?.let { e -> Floor7.getStageAt(e) } == Stage.S5 }
            val target = inCore ?: alive.firstOrNull { it.entity?.let { e -> coreDoor.contains(e.position()) } == true } ?: return@on
            recoreWaiting = false
            logger.info("[AutoLeap] recore: leaping to {} {} from {}", target.name, if (inCore != null) "in the core" else "at the core door", player.blockPosition())
            Leaps.leap(target.name)
        }

        on<DungeonEvent.DoorOpen> {
            if (!Dungeon.inBoss) leapToDoorOpener(opener)
        }
    }

    private fun completeSection(stage: Stage) {
        if (stage == Stage.S4 && recore) return // Recore leaps into the core instead
        if (p3.value && Floor7.inPhaseAt(Phase.P3) && !i4Handles()) leapToSection(stage)
    }

    private fun stackTerminal(done: Int, total: Int) {
        if (done >= total) return logger.info("[AutoLeap] S2 stack skipped: section 2 is done ({}/{})", done, total)
        val mate = s2Stack.teammate()
            ?: return logger.info("[AutoLeap] S2 stack skipped: no living teammate matches its target")
        if (mate.entity?.let { player.distanceTo(it) < 5f } == true) {
            return logger.info("[AutoLeap] S2 stack skipped: you are next to {} already", mate.name)
        }
        logger.info("[AutoLeap] S2 stack: leaping to {} after your first section 2 terminal ({}/{})", mate.name, done, total)
        Leaps.leap(mate.name)
    }

    private fun armRecore() {
        if (!recore || recoreArmed) return
        recoreArmed = true
        recoreWaiting = true
        logger.info("[AutoLeap] recore: waiting for a teammate at the core")
    }

    private fun logSection(what: String, stage: Stage) = logger.info(
        "[AutoLeap] $stage $what: p3Leap=${p3.value} onlyWhenGateBlown=$whenBlown phaseAt=${Floor7.getPhaseAt()} " +
            "stageAt=${Floor7.getStageAt()} atI4=${i4.matches()} pos=${player.blockPosition()}"
    )

    // at I4 the i4 leap takes over from section leaps, but only if it's actually turned on
    private fun i4Handles() = (i4.enabled && i4.matches()).also {
        if (it) logger.info("[AutoLeap] section leap skipped: at I4, i4 leap handles it")
    }

    fun reset() {
        crystalCount = 0
        crushCount = 0
        p4Leaped = false
        pickedUpRelic = false
        recoreArmed = false
        recoreWaiting = false
        s2StackDone = false
        hadMelody = false
    }
}
