package quoi.module.impl.dungeon.rsaroutes

import net.minecraft.world.phys.Vec3
import kotlin.test.*

class RsaPortTest {
    @Test fun frameMatchesRsaRoomUtils() {
        // top-right (90°): RSA rotates (x-0.5, z-0.5) to (-z, x) and adds 0.5 back, then the tile centre
        val f = RsaFrame(100, -200, 1)
        assertEquals(Vec3(100 - 3.0 + 1.0, 70.0, -200 + 2.0), f.real(Vec3(2.0, 70.0, 3.0)))
        // blocks and directions turn without the half-block pivot
        assertEquals(Vec3(100 - 3.0, 70.0, -200 + 2.0), f.realFixed(Vec3(2.0, 70.0, 3.0)))
        for (turn in 0..3) {
            val g = RsaFrame(-185, -185, turn)
            val p = Vec3(4.25, 69.0, -7.5)
            assertTrue(g.relative(g.real(p)).distanceTo(p) < 1e-9, "turn $turn")
            assertTrue(g.relativeFixed(g.realFixed(p)).distanceTo(p) < 1e-9, "fixed turn $turn")
        }
    }

    @Test fun routeFileRoundTrips() {
        val json = """{"Room": [
            {"type": "etherwarp", "localPos": {"x": 0.5, "y": 69.0, "z": -8.5}, "radius": 0.5, "start": true, "localTarget": {"x": 0.7, "y": 59.0, "z": 2.1}},
            {"type": "break", "localPos": {"x": 1.5, "y": 70.0, "z": 1.5}, "radius": 0.5, "start": false, "awaits": {"awaitSecrets": 1}, "blocks": [{"x": 1.0, "y": 69.0, "z": 1.0}]},
            {"type": "use", "localPos": {"x": 0.5, "y": 70.0, "z": 0.5}, "radius": 0.5, "start": false, "rotationVec": {"x": 0.0, "y": -1.0, "z": 0.0}, "itemID": "HYPERION", "sneak": false},
            {"type": "bat", "localPos": {"x": 0.5, "y": 70.0, "z": 0.5}, "radius": 0.5, "start": false, "yaw": 0.0, "pitch": 90.0}
        ]}"""
        val data = RsaNode.readAll(json)
        val nodes = data.getValue("Room")
        assertEquals(listOf(RsaType.ETHERWARP, RsaType.BREAK, RsaType.USE, RsaType.BAT), nodes.map { it.type })
        assertEquals(1, nodes[1].awaits!!.secrets)
        val again = RsaNode.readAll(RsaNode.writeAll(data)).getValue("Room")
        assertEquals(nodes.map { it.write() }, again.map { it.write() })
    }
}
