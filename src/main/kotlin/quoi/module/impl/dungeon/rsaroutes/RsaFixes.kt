package quoi.module.impl.dungeon.rsaroutes

import net.minecraft.world.phys.Vec3

/**
 * Changes to RSA's routes where its route misses a secret, made as a room's rings are worked out (the route file is
 * left as it is). Each only applies while the route still has the rings it replaces.
 */
object RsaFixes {
    fun apply(room: String, nodes: List<RsaNode>): List<RsaNode> = when (room) {
        "Quartz Knight" -> quartzKnight(nodes)
        else -> nodes
    }

    private fun at(n: RsaNode, type: RsaType, x: Double, y: Double, z: Double) = n.type == type && n.localPos.distanceTo(Vec3(x, y, z)) < 0.01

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
        val out = nodes.firstOrNull { at(it, RsaType.ETHERWARP, 17.5, 67.0, 2.5) && it.localTarget != null } ?: return nodes
        val bottom = Vec3(16.5, 66.0, 2.5)
        return nodes.flatMap { n ->
            when (n) {
                dig -> listOf(RsaNode(RsaType.BREAK, n.localPos, n.radius, n.start, n.awaits,
                    blocks = mutableListOf(Vec3(16.0, 68.0, 2.0), Vec3(16.0, 67.0, 2.0), Vec3(16.0, 66.0, 2.0))))
                into -> emptyList()
                bat -> listOf(RsaNode(RsaType.BAT, bottom, n.radius, n.start, n.awaits, yaw = n.yaw, pitch = n.pitch))
                out -> listOf(
                    RsaNode(RsaType.ETHERWARP, bottom, n.radius, n.start, n.awaits, localTarget = Vec3(17.25, 89.0, 2.5)),
                    RsaNode(RsaType.ETHERWARP, Vec3(17.5, 90.0, 2.5), n.radius, false, null, localTarget = n.localTarget))
                else -> listOf(n)
            }
        }
    }
}
