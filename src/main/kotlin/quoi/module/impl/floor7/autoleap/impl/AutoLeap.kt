package quoi.module.impl.floor7.autoleap.impl

import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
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
import quoi.api.skyblock.dungeon.enums.Floor
import quoi.api.skyblock.dungeon.enums.Phase
import quoi.api.skyblock.dungeon.enums.Stage
import quoi.module.Module
import quoi.module.impl.floor7.autoleap.LeapSettings
import quoi.module.impl.floor7.autoleap.LeapTarget
import quoi.module.impl.floor7.autoleap.Leaps
import quoi.module.impl.floor7.autoleap.NecronDeathWatch
import quoi.module.impl.floor7.autoleap.Recore
import quoi.module.settings.UIComponent.Companion.childOf
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.LeapManager

// (the S2 stack leap's target, Bers, does two terminals in section 2)
private const val STACK_TARGET_TERMINALS = 2

class AutoLeap(parent: Module) : LeapSettings(parent, "Auto Leap", automatic = true) {
    private val maxorDeath = LeapTarget(
        this,
        "Maxor death leap",
        "Leap when Maxor dies while you are still in P1."
    ) { Floor7.inPhase(Phase.P1) && Floor7.inPhaseAt(Phase.P1) }
    private val firstCrush = LeapTarget(
        this,
        "First crush leap",
        "Leap after Storm's first crush, from any position."
    ) { Floor7.inPhase(Phase.P2) }
    private val secondCrush = LeapTarget(
        this,
        "Second crush leap",
        "Leap after Storm's second crush, from any position."
    ) { Floor7.inPhase(Phase.P2) }
    private val stormDeath = LeapTarget(
        this,
        "Storm death leap",
        "Leap on Storm's death message, from any position."
    ) { Floor7.inPhase(Phase.P2) }
    private val stormEnrage = LeapTarget(
        this,
        "Storm enrage leap",
        "Leap when Storm becomes enraged while P2 is active."
    ) { Floor7.inPhase(Phase.P2) }
    // (Middle leap goes on Necron's "Goodbye.", mid-fight, and P4 leap at about 5% of his health; this one waits for the kill)
    private val necronDeath = LeapTarget(
        this, "Necron death leap",
        "Leap the moment Necron dies in M7, from any position, ahead of the relics: when NoammAddons' Necron Dead title " +
            "shows (his boss bar empties) or its relic timer starts (his death sound), whichever comes first.",
        defaultClass = DungeonClass.Healer,
    ) { Dungeon.floor == Floor.M7 && Floor7.inPhase(Phase.P4, Phase.P5) }
    private val necronWatch = NecronDeathWatch()
    private val firstDragonDeathLeap = LeapTarget(
        this,
        "First dragon death leap",
        "Leap when first dragon dies."
    ) { Floor7.inPhase(Phase.P5) }
    private val whenBlown by switch("Only when gate blown", desc = "Also waits for the gate, or the Core entrance in section 4.").childOf(p3)
    private val recore by switch(
        "Recore",
        desc = "Once section 4 is done, leap to whichever teammate is in the core or waiting at its door, as soon as one is. " +
            "Doesn't leap if you're there already, or once you've leapt yourself. Takes over from the S4 leap."
    )
    private var recoreArmed = false
    private var recoreWaiting = false
    private var recoreArmedAt = 0L
    private val s2Stack = LeapTarget(
        this, "S2 stack leap",
        "In section 2, after your first terminal, leap to the target to stack their terminals while they still have one " +
            "or two of their two left (Bers does two there). Doesn't leap if that terminal finished the section. The " +
            "section leaps carry on as normal after it.",
        defaultClass = DungeonClass.Berserk
    ) { Floor7.inPhase(Phase.P3) }
    private var s2StackDone = false
    // (section 2 terminals each player has done so far, by lowercase name)
    private val s2Terminals = HashMap<String, Int>()
    private val terminalMessage = Regex("^(.{1,16}) (?:activated|completed) (?:a )?terminal! \\((\\d)/(\\d)\\)")
    private var crystalCount = 0
    private var crushCount = 0
    private var maxorDead = false
    private var p4Leaped = false
    private var pickedUpRelic = false
    // (when your relic came into your hotbar: you set the relic leap off, so your leap down to the relic before it doesn't
    // hold it back; that's often under Auto Leap's 2.5 s hold, as you get there just before the relics spawn)
    private var relicAt = 0L
    private var firstDragonDied = false
    private val relicIds =
        setOf("GREEN_KING_RELIC", "PURPLE_KING_RELIC", "BLUE_KING_RELIC", "ORANGE_KING_RELIC", "RED_KING_RELIC")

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
            necronWatch.chat(unformatted)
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

        /*
         * based on NoammAddons (CC0-1.0)
         * author: Noamm9
         * original: https://github.com/Noamm9/NoammAddons/blob/9d7af24cbbebf7a9f25d48221672e2b3899b91c8/src/main/kotlin/com/github/noamm9/features/impl/floor7/F7Titles.kt
         *           https://github.com/Noamm9/NoammAddons/blob/9d7af24cbbebf7a9f25d48221672e2b3899b91c8/src/main/kotlin/com/github/noamm9/utils/dungeons/F7Listener.kt
         */
        on<BossBarEvent.Update> {
            if (maxorDead || !Floor7.inPhase(Phase.P1) || !unformatted.contains("maxor", ignoreCase = true)) return@on
            if (progress >= 0.01f) return@on
            maxorDead = true
            maxorDeath.leap()
        }

        // S2 stack leap: only your first terminal in section 2 counts, whatever it was (Melody too) and however long it took
        on<ChatEvent.Packet> {
            val (name, done, total) = terminalMessage.find(unformatted)?.destructured ?: return@on
            // (section 2 is the only one with 8 objectives; the stage itself can still read section 1 until its gate goes)
            if (total == "8") name.lowercase().let { s2Terminals[it] = (s2Terminals[it] ?: 0) + 1 }
            if (name != player.name.string || !s2Stack.enabled || s2StackDone || !s2Stack.matches()) return@on
            if (Floor7.getStageAt() != Stage.S2 && total != "8") return@on
            s2StackDone = true
            stackTerminal(done.toInt(), total.toInt())
        }

        on<BossBarEvent.Update> {
            if (!p4.enabled || p4Leaped || !p4.matches()) return@on
            if (progress !in 0.001f..0.051f || !unformatted.contains("necron", ignoreCase = true)) return@on
            p4Leaped = true
            p4.leap()
        }

        // Necron death leap: whichever of his two death signs comes first
        on<BossBarEvent.Update> {
            if (Floor7.inF7Boss && necronWatch.bossBar(unformatted, progress)) necronDied("his boss bar emptied")
        }
        on<PacketEvent.Received, ClientboundSoundPacket> {
            if (Floor7.inF7Boss && necronWatch.sound(packet.sound.value() == SoundEvents.WITHER_HURT, packet.volume, packet.pitch)) {
                necronDied("his death sound")
            }
        }

        on<TickEvent.End> {
            if (pickedUpRelic || !relic.enabled || !Floor7.inF7Boss) return@on
            if (player.inventory.getItem(8).skyblockId !in relicIds) {
                relicAt = 0L
                return@on
            }
            if (relicAt == 0L) relicAt = System.currentTimeMillis()
            if (!relic.matches()) return@on
            pickedUpRelic = relic.leap(ownTriggerAt = relicAt)
        }

        // Recore: from the end of section 4 until a teammate is in the core, or at its door waiting for it to open
        on<TickEvent.End> {
            if (!recoreWaiting) return@on
            if (!recore || !Floor7.inPhase(Phase.P3)) {
                recoreWaiting = false
                return@on
            }
            if (LeapManager.lastOwnLeap > recoreArmedAt) {
                recoreWaiting = false
                logger.info("[AutoLeap] recore dropped: you leapt yourself")
                return@on
            }
            if (Recore.youAreThere()) {
                recoreWaiting = false
                logger.info("[AutoLeap] recore skipped: you are at the core already")
                return@on
            }
            if (Dungeon.isDead) return@on
            val (target, inCore) = Recore.target() ?: return@on
            recoreWaiting = false
            logger.info("[AutoLeap] recore: leaping to {} {} from {}", target.name, if (inCore) "in the core" else "at the core door", player.blockPosition())
            Leaps.leap(target.name, auto = true)
        }

        on<DungeonEvent.DoorOpen> {
            if (!Dungeon.inBoss) leapToDoorOpener(opener)
        }

        on<DungeonEvent.Dragon.Death> {
            if (firstDragonDied || reason == DungeonEvent.Dragon.Death.Reason.SpawnTimeout) return@on
            firstDragonDied = true
            firstDragonDeathLeap.leap()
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
        val theirs = s2Terminals[mate.name.lowercase()] ?: 0
        if (theirs >= STACK_TARGET_TERMINALS) {
            return logger.info("[AutoLeap] S2 stack skipped: {} has done {} section 2 terminals already", mate.name, theirs)
        }
        if (mate.entity?.let { player.distanceTo(it) < 5f } == true) {
            return logger.info("[AutoLeap] S2 stack skipped: you are next to {} already", mate.name)
        }
        logger.info(
            "[AutoLeap] S2 stack: leaping to {} after your first section 2 terminal ({}/{}), {} of their {} left",
            mate.name, done, total, STACK_TARGET_TERMINALS - theirs, STACK_TARGET_TERMINALS
        )
        Leaps.leap(mate.name, auto = true)
    }

    private fun necronDied(how: String) {
        logger.info("[AutoLeap] Necron died ({}): death leap {} at {}", how, if (necronDeath.enabled) "on" else "off", player.blockPosition())
        necronDeath.leap()
    }

    private fun armRecore() {
        if (!recore || recoreArmed) return
        recoreArmed = true
        // (you leapt yourself just before section 4 finished: that was your leap)
        LeapManager.autoLeapHold()?.let { return logger.info("[AutoLeap] recore skipped: {}", it) }
        recoreWaiting = true
        recoreArmedAt = System.currentTimeMillis()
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
        maxorDead = false
        p4Leaped = false
        pickedUpRelic = false
        relicAt = 0L
        necronWatch.reset()
        recoreArmed = false
        recoreWaiting = false
        recoreArmedAt = 0L
        s2StackDone = false
        s2Terminals.clear()
        firstDragonDied = false
    }
}
