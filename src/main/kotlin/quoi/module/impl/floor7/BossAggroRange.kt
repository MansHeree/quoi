package quoi.module.impl.floor7

import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.player.Player
import quoi.api.colour.Colour
import quoi.api.colour.withAlpha
import quoi.api.events.ChatEvent
import quoi.api.events.RenderEvent
import quoi.api.events.TickEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.enums.Phase
import quoi.api.skyblock.location.Island
import quoi.api.skyblock.location.invoke
import quoi.module.Module
import quoi.utils.render.drawFilledSphere

/**
 * F7 P1 and P2: Maxor and Storm go for whoever is closest, so a see-through sphere around the boss through the closest
 * player is where aggro changes hands: step inside it and it's yours. When you're the closest it goes through the next
 * closest instead, in its own colour: the margin you have before someone else takes it.
 *
 * The fight that's on comes from the boss's lines (the phase by height is only where you are), and the sphere shows only
 * while you're in that fight's arena: fall below Maxor's platform in P1, or Storm's in P2, and it's gone for the rest of
 * that phase. Before any boss line (joined mid-fight) it goes by height. Storm's shows from his lightning line on: before
 * it he flies his own route and hovers.
 */
object BossAggroRange : Module(
    "Boss Aggro Range",
    area = Island.Dungeon(7, inBoss = true),
    desc =
    "F7 P1 and P2: a see-through sphere around Maxor or Storm through the closest player, where aggro changes hands. " +
        "When you're the closest it shows your margin to the next closest, in its own colour."
) {
    private val othersColour by colourPicker("Someone else's aggro", Colour.RED.withAlpha(0.18f), allowAlpha = true)
    private val yoursColour by colourPicker("Your aggro", Colour.GREEN.withAlpha(0.18f), allowAlpha = true)
    private val throughWalls by switch(
        "Through walls",
        false,
        desc = "Draw the sphere over walls instead of behind them."
    )

    private var boss: WitherBoss? = null
    private var players: List<Player> = emptyList()

    /** The fight that's on, from the boss's lines; null before any or once Storm is done. */
    private var fight: Phase? = null
    private var heardBoss = false

    /** You fell out of the fight's arena: no sphere until the next phase. */
    private var leftArena = false
    private var stormCharged = false

    private val stormCharge =
        setOf("[BOSS] Storm: ENERGY HEED MY CALL!", "[BOSS] Storm: THUNDER LET ME BE YOUR CATALYST!")

    init {
        on<WorldEvent.Change> {
            fight = null
            heardBoss = false
            leftArena = false
            stormCharged = false
            boss = null
            players =
                emptyList()
        }

        on<ChatEvent.Packet> {
            when {
                unformatted == "[BOSS] Storm: Pathetic Maxor, just like expected." -> {
                    fight = Phase.P2
                    heardBoss =
                        true
                    leftArena = false
                    stormCharged = false
                }
                unformatted in stormCharge -> stormCharged = true
                unformatted == "[BOSS] Storm: I should have known that I stood no chance." ||
                    unformatted == "[BOSS] Goldor: Who dares trespass into my domain?" -> {
                    fight = null
                    heardBoss =
                        true
                }
                unformatted.startsWith("[BOSS] Maxor: ") && !heardBoss -> {
                    fight = Phase.P1
                    heardBoss = true
                    leftArena =
                        false
                }
            }
        }

        on<TickEvent.End> {
            val me = mc.player ?: return@on
            val here = Floor7.getPhaseAt(me)
            if (heardBoss && fight != null && here != fight) leftArena = true
            val phase = (if (leftArena) null else if (heardBoss) fight else here)?.takeUnless {
                it == Phase.P2 &&
                    heardBoss &&
                    !stormCharged
            }
            val name = when (phase) {
                Phase.P1 -> "Maxor"
                Phase.P2 -> "Storm"
                else -> null
            }
            if (name == null) {
                boss = null
                players = emptyList()
                return@on
            }
            // (the boss withers are full size; Witherborn's are smaller, and the other bosses wait in their own arenas below)
            val withers = level.entitiesForRendering().filterIsInstance<WitherBoss>().filter {
                it.isAlive &&
                    it.scale >= 0.9f
            }
            boss =
                withers.filter { it.name.string.contains(name, true) }.minByOrNull { it.distanceToSqr(me) }
                    ?: withers.minByOrNull { it.distanceToSqr(me) }
            if (boss == null) {
                players = emptyList()
                return@on
            }
            val alive = Dungeon.dungeonTeammates.filter { !it.isDead }.map { it.name }
            players =
                level.players().filter {
                    it.isAlive && !it.isSpectator &&
                        (alive.isEmpty() || it.gameProfile.name in alive)
                }
        }

        on<RenderEvent.World> {
            val boss = boss?.takeIf { it.isAlive } ?: return@on
            val me = mc.player ?: return@on
            val partial = mc.deltaTracker.getGameTimeDeltaPartialTick(false)
            // (from where each is this frame, so the sphere moves smoothly, not a step a tick)
            val centre = boss.getPosition(partial)
            val (radius, mine) = BossAggro.radius(
                players.filter { it.isAlive }.map {
                    (it === me) to
                        it.getPosition(partial).distanceTo(centre)
                }
            )
                ?: return@on
            ctx.drawFilledSphere(centre, radius, if (mine) yoursColour else othersColour, depth = !throughWalls)
        }
    }
}

internal object BossAggro {
    /**
     * The sphere from each live player's distance to the boss ((is it you, distance), any order): the closest's distance, or
     * the next closest's when you're the closest (true then). Null with no one to measure.
     */
    fun radius(members: List<Pair<Boolean, Double>>): Pair<Double, Boolean>? {
        val sorted = members.sortedBy { it.second }
        val closest = sorted.firstOrNull() ?: return null
        if (!closest.first) return closest.second to false
        val next = sorted.getOrNull(1) ?: return null
        return next.second to true
    }
}
