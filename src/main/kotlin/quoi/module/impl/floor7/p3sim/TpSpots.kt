package quoi.module.impl.floor7.p3sim

import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * `/tpto <spot>` in the sim: its teleports by the names P3 is played with (ss, ee2, ee3, core, i4...), each facing the way
 * you'd stand there. The early-enter spots follow your plan's, and every job's stand is there too (s1t2, s4t4, s1east,
 * s2lights...). `/tpto` alone lists them.
 */
object TpSpots {
    private fun spot(name: String, x: Double, y: Double, z: Double, yaw: Float, pitch: Float) =
        Spots.Spot(name, x, y, z, yaw, pitch)

    /** Every name and where it goes, worked out when asked (your plan can move the early-enter spots). */
    fun all(): LinkedHashMap<String, Spots.Spot> {
        val m = LinkedHashMap<String, Spots.Spot>()
        fun put(spot: Spots.Spot?, vararg names: String) {
            if (spot != null) names.forEach { m.putIfAbsent(it, spot) }
        }
        fun ee(key: String) = P3Plan.earlyEnters.firstOrNull { it.key == key }?.let { P3Plan.eeSpot(it) }

        put(Spots.P1, "p1", "maxor")
        put(spot("Agro spot", 69.53, 225.0, 65.12, -0.25f, 6.57f), "agro")
        put(spot("LC pad", 95.61, 224.0, 40.38, 45.78f, 13.31f), "lc")
        put(spot("RC pad", 51.64, 224.0, 40.61, -45.13f, 18.90f), "rc")
        put(spot("P2 start", 77.5, 165.0, 40.5, -84.99f, 2.72f), "p2", "storm")
        put(spot("Yellow pad", 27.75, 170.0, 94.55, -119.09f, 9.95f), "yellow", "yp")
        put(spot("Purple pad", 119.95, 170.0, 95.10, 137.35f, 11.10f), "purple", "pp")
        put(Spots.GREEN_PAD, "green", "gp")
        put(Spots.RED_PAD, "red", "rp")
        put(spot("YP DPS", 57.5, 169.0, 65.5, -89.74f, -14.13f), "ypdps")

        put(Spots.LOBBY, "p3", "drop")
        put(Spots.S1, "s1")
        put(Spots.S2, "s2")
        put(Spots.S3, "s3")
        put(Spots.S4, "s4")
        put(spot("Simon Says", 108.30, 120.0, 94.0, -89.16f, 1.72f), "ss")
        put(ee("ee2") ?: spot("EE2", 60.5, 132.0, 139.0, 90.47f, 1.64f), "ee2")
        put(spot("i2", 36.03, 131.0, 139.01, 92.64f, 3.45f), "i2")
        put(Spots.LIGHTS, "lights")
        put(ee("ee3"), "ee3")
        put(spot("CEE3", 18.5, 121.5, 91.5, 0.02f, -8.14f), "cee3")
        put(spot("S3 device", 2.54, 120.0, 77.48, 89.63f, 8.13f), "i3", "dev3", "arrows")
        put(ee("ee4"), "ee4")
        put(stand("S4 Target"), "i4", "target")
        put(ee("core") ?: Spots.CORE, "core")
        put(ee("recore"), "recore")
        put(Spots.P4, "p4", "necron")

        // every job's stand: s1t1 to s4t4, the levers (s1east, s2low...), s2lights, s3arrows, s4target
        Party.STANDS.keys.forEach { id -> put(stand(id), id.lowercase().replace(" lever", "").replace(" ", "")) }
        return m
    }

    /** A job's stand, facing it (as recorded at P3's start where that was measured, else toward its station). */
    fun stand(id: String): Spots.Spot? = Party.STANDS[id]?.let { p ->
        val look =
            Spots.startLook(id).takeIf { it != 180f to 0f } ?: Station.all().firstOrNull { it.id == id }?.let { st ->
                val aim = st.lever?.let { Vec3(it.x + 0.5, it.y + 0.5, it.z + 0.5) } ?: st.at.add(0.0, 1.0, 0.0)
                val d = aim.subtract(p.add(0.0, 1.62, 0.0))
                Math.toDegrees(atan2(-d.x, d.z)).toFloat() to (-Math.toDegrees(atan2(d.y, hypot(d.x, d.z)))).toFloat()
            } ?: (180f to 0f)
        Spots.Spot(id, p.x, p.y, p.z, look.first, look.second)
    }

    fun go(name: String) {
        if (!P3Sim.inSim) return SimCore.msg("§7/tpto works in the P3 sim; /p3sim opens it.")
        val s = all()[name.lowercase()] ?: return SimCore.msg("§7No spot called §f$name§7. /tpto lists them.")
        SimActions.send("tp", "x" to s.x, "y" to s.y, "z" to s.z, "yaw" to s.yaw, "pitch" to s.pitch)
    }

    fun list() = SimCore.msg("§7/tpto spots: §f" + all().keys.joinToString(" "))
}
