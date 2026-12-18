package quoi.module.impl.dungeon.rsaroutes

import net.minecraft.world.phys.Vec3

/**
 * Changes to RSA's routes where its route misses a secret, made as a room's rings are worked out (the route file is
 * left as it is). Each only applies while the route still has the rings it replaces.
 */
object RsaFixes {
    fun apply(room: String, nodes: List<RsaNode>): List<RsaNode> = when (room) {
        "Quartz Knight" -> quartzKnight(nodes)
        "End" -> end(nodes)
        else -> detours[room]?.fold(nodes) { acc, d -> detour(acc, d) } ?: nodes
    }

    /**
     * A detour for a secret RSA's route leaves out of reach (its aura takes it from 5.745 or through a wall): the warp
     * ring at [from], whose warp was aimed at [target], warps on through each of [stops] instead (where you stand after
     * a warp, and the point warped at to get there), the stop at [secretAt] waiting for the secret (-1: a way round, no
     * secret), the last one where [from]'s own warp would have landed you. Found with the harness' fixpaths (the
     * pathfinder, from the ring nearest it).
     */
    private class Detour(val from: Vec3, val target: Vec3, val stops: List<Pair<Vec3, Vec3>>, val secretAt: Int)

    private val detours = mapOf(
        // (the redstone key on the ledge by the stairs: 2 more warps)
        "Redstone Crypt" to listOf(
            Detour(
                Vec3(4.5, 69.0, -3.5),
                Vec3(9.0, 73.325, -7.531),
                listOf(
                    Vec3(9.5, 73.0, -9.5) to Vec3(9.25, 73.0, -9.75),
                    Vec3(10.5, 73.0, -10.5) to Vec3(10.5, 73.0, -10.5),
                    Vec3(9.5, 74.0, -7.5) to Vec3(9.5, 74.0, -7.5)
                ),
                1
            )
        ),
        // (the chest at 39.5, 52.5, 36.5: 3 more warps)
        "Dino Site" to listOf(
            Detour(
                Vec3(37.5, 50.0, 31.5),
                Vec3(31.323, 50.0, 27.358),
                listOf(
                    Vec3(39.5, 52.0, 35.5) to Vec3(39.687, 51.471, 35.0),
                    Vec3(36.5, 52.0, 36.5) to Vec3(36.5, 52.0, 36.5),
                    Vec3(29.5, 52.0, 30.5) to Vec3(29.5, 52.0, 30.5),
                    Vec3(31.5, 50.0, 27.5) to Vec3(31.5, 50.0, 27.5)
                ),
                0
            )
        ),
        // (Skull's chest up at -12.5, 88.5, 0.5 has none: its only spots stand you in or on where it shows)
        // (the wither essence at -13.5, 53.5, -6.5: 4 more warps)
        "Spikes" to listOf(
            Detour(
                Vec3(-10.5, 52.0, -4.5),
                Vec3(-6.0, 56.513, -3.409),
                listOf(
                    Vec3(-9.5, 52.0, -7.5) to Vec3(-9.5, 52.0, -7.5),
                    Vec3(-12.5, 53.0, -8.5) to Vec3(-12.0, 52.328, -8.571),
                    Vec3(-12.5, 53.0, -11.5) to Vec3(-12.5, 53.0, -11.5),
                    Vec3(-11.5, 51.0, -8.5) to Vec3(-11.5, 51.0, -8.5),
                    Vec3(-5.5, 57.0, -3.5) to Vec3(-5.5, 57.0, -3.5)
                ),
                1
            )
        ),
        // (the chest at 27.5, 82.5, 6.5: 5 more warps, none of them through where it shows)
        "Waterfall" to listOf(
            Detour(
                Vec3(56.5, 60.0, -7.5),
                Vec3(61.674, 47.0, -1.024),
                listOf(
                    Vec3(55.5, 62.0, -7.5) to Vec3(55.5, 62.0, -7.5),
                    Vec3(30.5, 82.0, 7.5) to Vec3(30.631, 81.0, 7.129),
                    Vec3(27.5, 82.0, 5.5) to Vec3(27.5, 82.0, 5.5),
                    Vec3(31.5, 83.0, 11.5) to Vec3(31.5, 83.0, 11.5),
                    Vec3(60.5, 64.0, -10.5) to Vec3(60.75, 64.0, -10.25),
                    Vec3(56.5, 60.0, -6.5) to Vec3(56.75, 60.0, -6.25)
                ),
                2
            )
        ),
        // (#30's warp runs into a wall from every eye height: one more warp, onto the floor two short of #31)
        "Rails" to listOf(
            Detour(
                Vec3(1.5, 51.0, 41.5),
                Vec3(11.771, 49.0, 37.050),
                listOf(
                    Vec3(9.5, 49.0, 39.5) to Vec3(9.5, 49.0, 39.5),
                    Vec3(11.5, 49.0, 37.5) to Vec3(11.5, 49.0, 37.5)
                ),
                -1
            )
        ),
        // (the chest at 26.5, 52.5, 6.5, in an alcove off the corridor #8 is in, that no ring of the route comes within 11
        // of: along the corridor to in front of it, back to #8's spot, and #8's own warp from there; 2 more warps)
        "Bridges" to listOf(
            Detour(
                Vec3(36.5, 52.0, 0.5),
                Vec3(37.759, 57.0, 3.684),
                listOf(
                    Vec3(26.5, 52.0, 3.5) to Vec3(26.5, 52.0, 3.5),
                    Vec3(36.5, 52.0, 0.5) to Vec3(36.5, 52.0, 0.5),
                    Vec3(38.5, 58.0, 4.5) to Vec3(37.759, 57.0, 3.684)
                ),
                0
            )
        ),
    )

    /**
     * End's chest is locked until the lever in the room over the shaft is pulled; RSA's aura pulls it through that room's
     * floor from where its AOTV up leaves you. Instead of the AOTV: warp up through the floor into that room, pull the
     * lever, and come back round by the hall to where etherwarp#7 lands, by the chest (6 more warps).
     */
    private fun end(nodes: List<RsaNode>): List<RsaNode> {
        val up = nodes.firstOrNull { at(it, RsaType.USE, -9.5, 69.0, -9.5) } ?: return nodes
        val last =
            nodes.firstOrNull { at(it, RsaType.ETHERWARP, -8.5, 69.0, -9.5) && it.localTarget != null } ?: return nodes
        val from =
            RsaNode(RsaType.ETHERWARP, up.localPos, last.radius, up.start, up.awaits, localTarget = last.localTarget)
        return detour(
            nodes.mapNotNull { n ->
                if (n ===
                    up
                ) from else n.takeIf { it !== last }
            },
            Detour(
                up.localPos,
                last.localTarget!!,
                listOf(
                    Vec3(-7.5, 81.0, -9.5) to Vec3(-7.5, 81.0, -9.5),
                    Vec3(-7.5, 81.0, -4.5) to Vec3(-7.5, 81.0, -4.5),
                    Vec3(7.5, 82.0, 12.5) to Vec3(7.75, 82.0, 12.25),
                    Vec3(-3.5, 62.0, 2.5) to Vec3(-3.75, 62.0, 2.75),
                    Vec3(0.5, 61.0, -5.5) to Vec3(0.75, 61.0, -5.75),
                    Vec3(0.5, 69.0, -5.5) to Vec3(0.5, 69.0, -5.5),
                    Vec3(0.5, 69.0, -7.5) to Vec3(0.5, 69.0, -7.5)
                ),
                0
            )
        )
    }

    private fun detour(nodes: List<RsaNode>, d: Detour): List<RsaNode> {
        val r =
            nodes.firstOrNull {
                it.type == RsaType.ETHERWARP && it.localPos.distanceTo(d.from) < 0.01 &&
                    it.localTarget?.let { t -> t.distanceTo(d.target) < 0.01 } == true
            }
                ?: return nodes
        val added = d.stops.dropLast(1).mapIndexed { i, (stand, _) ->
            RsaNode(
                RsaType.ETHERWARP,
                stand,
                r.radius,
                false,
                if (i ==
                    d.secretAt
                ) RsaAwaits(secrets = 1) else null,
                localTarget = d.stops[i + 1].second
            )
        }
        return nodes.flatMap { n ->
            if (n ===
                r
            ) listOf(
                RsaNode(RsaType.ETHERWARP, n.localPos, n.radius, n.start, n.awaits, localTarget = d.stops[0].second)
            ) +
                added
            else listOf(n)
        }
    }

    private fun at(n: RsaNode, type: RsaType, x: Double, y: Double, z: Double) =
        n.type == type && n.localPos.distanceTo(Vec3(x, y, z)) < 0.01

    /**
     * Quartz Knight's bat is in a cave under the floor (RSA has it at 12.5, 60.5, 1.5). RSA digs a 2x2 hole two deep and
     * swings the Hyperion from its far column, 8.3 from the bat. Instead: dig the near column (the right one, looking down
     * from where RSA swings) three deep, drop in and swing it at the bottom, 6.9 from the bat; then warp up out of the
     * shaft onto the log above the hole, and from there to where RSA's route warps next.
     */
    private fun quartzKnight(nodes: List<RsaNode>): List<RsaNode> {
        val dig = nodes.firstOrNull { at(it, RsaType.BREAK, 15.5, 69.0, 2.5) && it.blocks.size == 4 } ?: return nodes
        val into = nodes.firstOrNull { at(it, RsaType.ETHERWARP, 15.5, 69.0, 2.5) } ?: return nodes
        val bat = nodes.firstOrNull { at(it, RsaType.BAT, 17.5, 67.0, 2.5) } ?: return nodes
        val out =
            nodes.firstOrNull { at(it, RsaType.ETHERWARP, 17.5, 67.0, 2.5) && it.localTarget != null } ?: return nodes
        val bottom = Vec3(16.5, 66.0, 2.5)
        return nodes.flatMap { n ->
            when (n) {
                dig -> listOf(
                    RsaNode(
                        RsaType.BREAK,
                        n.localPos,
                        n.radius,
                        n.start,
                        n.awaits,
                        blocks = mutableListOf(Vec3(16.0, 68.0, 2.0), Vec3(16.0, 67.0, 2.0), Vec3(16.0, 66.0, 2.0))
                    )
                )
                into -> emptyList()
                bat -> listOf(RsaNode(RsaType.BAT, bottom, n.radius, n.start, n.awaits, yaw = n.yaw, pitch = n.pitch))
                out -> listOf(
                    RsaNode(
                        RsaType.ETHERWARP,
                        bottom,
                        n.radius,
                        n.start,
                        n.awaits,
                        localTarget = Vec3(17.25, 89.0, 2.5)
                    ),
                    RsaNode(
                        RsaType.ETHERWARP,
                        Vec3(17.5, 90.0, 2.5),
                        n.radius,
                        false,
                        null,
                        localTarget = n.localTarget
                    )
                )
                else -> listOf(n)
            }
        }
    }
}
