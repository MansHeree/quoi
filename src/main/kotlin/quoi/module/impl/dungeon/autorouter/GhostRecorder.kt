package quoi.module.impl.dungeon.autorouter

import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.events.ChatEvent
import quoi.api.events.TickEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.odonscanning.tiles.Rotations
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.utils.ChatUtils.modMessage
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/** One recorded clear of a room: the ghost's feet position every tick, in room coordinates. */
data class GhostRun(
    val holder: String = "",
    val seconds: Double = 0.0,
    val samples: List<List<Double>> = emptyList(),
) {
    fun at(i: Int) = samples[i].let { Vec3(it[0], it[1], it[2]) }
    /** Room-relative yaw and pitch the ghost was looking at on tick [i], when recorded. */
    fun look(i: Int): Pair<Float, Float>? = samples[i].takeIf { it.size >= 5 }?.let { it[3].toFloat() to it[4].toFloat() }
}

/**
 * Records the clear sim's room-record ghost (`/ds ghost record`): an invisible armor stand that replays the
 * record holder's clear from your door once your timer starts. Its raw server position is sampled every tick.
 */
@Init
object GhostRecorder : EventListener {
    private val file = File(configPath, "auto_router_ghosts.json")
    val runs: MutableMap<String, MutableList<GhostRun>> = ConfigSystem.load(file) { mutableMapOf<String, MutableList<GhostRun>>() }

    private val raceRegex = Regex("""Racing the (.+?) record from the .+? door: (.+?)(?:'s)?, ([\d.]+)s""")

    private var race: Triple<String, String, Double>? = null
    val armed get() = race != null
    private var ghost: ArmorStand? = null
    private val samples = mutableListOf<Vec3>()
    private val looks = mutableListOf<Pair<Float, Float>>()
    private var still = 0
    private var offset = Vec3.ZERO
    var recording = false
        private set

    init {
        on<ChatEvent.Receive> {
            val match = raceRegex.find(message.replace(Regex("§."), "")) ?: return@on
            race = Triple(match.groupValues[1], match.groupValues[2], match.groupValues[3].toDouble())
            ghost = null; samples.clear(); still = 0; recording = false
        }
        on<WorldEvent.Change> { ghost = null; samples.clear(); looks.clear(); recording = false }
        on<TickEvent.End> { tick() }
    }

    private fun tick() {
        val (roomName, holder, seconds) = race ?: return
        val player = mc.player ?: return
        val room = Dungeon.currentRoom?.takeIf { it.rotation != Rotations.NONE && it.name == roomName } ?: return
        // The ghost replays in its own copy of the room: an invisible armor stand carrying a name text display.
        val stand = ghost ?: run {
            val displays = mc.level?.entitiesForRendering()?.filterIsInstance<net.minecraft.world.entity.Display.TextDisplay>().orEmpty()
            mc.level?.entitiesForRendering()
                ?.filterIsInstance<ArmorStand>()
                ?.filter { stand -> stand.isInvisible && displays.any { it.position().distanceTo(stand.position()) < 0.6 } }
                ?.minByOrNull { it.distanceTo(player) }
                ?.also {
                    ghost = it
                    // Before anyone moves, the ghost and the player both stand at the same door.
                    val d = player.position().subtract(it.positionCodec.base)
                    offset = Vec3(Math.round(d.x).toDouble(), Math.round(d.y).toDouble(), Math.round(d.z).toDouble())
                    modMessage("&7Ghost found; recording ${holder}'s ${seconds}s $roomName clear when it starts.")
                }
        } ?: return
        if (stand.isRemoved) {
            // A restart spawns a fresh ghost; only a ghost that already ran ends the recording.
            if (recording) return finish(roomName, holder, seconds)
            ghost = null; samples.clear(); looks.clear(); return
        }
        val pos = stand.positionCodec.base.add(offset)
        val look = stand.yRot to stand.headPose.x()
        val last = samples.lastOrNull()
        if (last == null) { samples.add(pos); looks.add(look); return }
        val moved = pos.distanceTo(last) > 0.01
        if (!recording) {
            if (!moved) { samples[0] = pos; looks[0] = look; return }
            recording = true
        }
        samples.add(pos)
        looks.add(look)
        still = if (moved) 0 else still + 1
        if (still > 60 || samples.size > 2400) finish(roomName, holder, seconds)
    }

    private fun finish(roomName: String, holder: String, seconds: Double) {
        val room = Dungeon.currentRoom
        race = null; ghost = null; recording = false
        val keep = samples.indexOfLast { it.distanceTo(samples.last()) >= 0.01 } + 2
        val trimmed = samples.take(keep.coerceIn(1, samples.size))
        val trimmedLooks = looks.take(trimmed.size)
        samples.clear(); looks.clear()
        if (room == null || room.name != roomName || trimmed.size < 20) return
        val rel = trimmed.mapIndexed { i, p ->
            val v = room.getRelativeCoords(p)
            val (yaw, pitch) = trimmedLooks.getOrElse(i) { 0f to 0f }
            listOf(round(v.x), round(v.y), round(v.z), round(room.getRelativeYaw(yaw).toDouble()), round(pitch.toDouble()))
        }
        val list = runs.getOrPut(roomName) { mutableListOf() }
        // One run per start spot (door): keep the faster.
        list.removeAll { other -> other.at(0).distanceTo(Vec3(rel[0][0], rel[0][1], rel[0][2])) < 4.0 }
        list.add(GhostRun(holder, seconds, rel))
        ConfigSystem.save(file, runs).onFailure { logger.error("[AutoRouter] could not save ghosts", it) }
        modMessage("Recorded $holder's ${seconds}s $roomName clear (${rel.size} ticks). /ar ghost play to use it.")
    }

    private fun round(v: Double) = Math.round(v * 1000.0) / 1000.0

    fun clear(roomName: String?) {
        if (roomName == null) runs.clear() else runs.remove(roomName)
        ConfigSystem.save(file, runs)
    }

    /** The recording of [roomName] that starts where the player stands (same door), if any. */
    fun runFor(roomName: String, startRel: Vec3): GhostRun? =
        runs[roomName]?.filter { it.samples.isNotEmpty() }?.minByOrNull { it.at(0).distanceTo(startRel) }
            ?.takeIf { it.at(0).distanceTo(startRel) < 5.0 }

    /** A teleport in a run: it stood at sample [takeoff] looking along that sample's look, and landed at [land]. */
    data class Hop(val takeoff: Int, val land: Int, val etherwarp: Boolean)

    /** Stretch of a run to replay: walk from [from] to [to] (sample indices), then do [hop] if there is one. */
    data class Segment(val from: Int, val to: Int, val hop: Hop?)

    /**
     * Splits a run at its teleports. Fast ticks are grouped (one teleport can arrive over two ticks, and
     * delayed position updates make walking jump a few blocks after a stall); a group is an etherwarp when
     * it lands block-centred at +0.05, an AOTV when it covers more than walking bursts do, else walking.
     */
    fun segments(run: GhostRun): List<Segment> {
        val p = run.samples.indices.map { run.at(it) }
        val d = DoubleArray(p.size) { if (it == 0) 0.0 else p[it].distanceTo(p[it - 1]) }
        val hops = mutableListOf<Hop>()
        var i = 1
        while (i < p.size) {
            if (d[i] <= 2.0) { i++; continue }
            var b = i
            while (b + 1 < p.size && d[b + 1] > 2.0) b++
            // A split teleport whose short second half lands it on the block centre.
            if (b + 1 < p.size && !etherwarpLanding(p[b]) && etherwarpLanding(p[b + 1]) && d[b + 1] > 0.3) b++
            val takeoff = i - 1
            val from = p[takeoff]; val to = p[b]
            val flat = hypot(to.x - from.x, to.z - from.z)
            val falling = to.y < from.y && flat < 0.6 && (i..b).all { p[it - 1].y - p[it].y < 4.0 }
            when {
                falling -> {}
                etherwarpLanding(to) && from.distanceTo(to) > 2.5 -> hops.add(Hop(takeoff, b, true))
                from.distanceTo(to) > 6.5 -> hops.add(Hop(takeoff, b, false))
            }
            i = b + 1
        }
        val segments = mutableListOf<Segment>()
        var start = 0
        for (hop in hops) {
            segments.add(Segment(start, hop.takeoff, hop))
            start = hop.land
        }
        if (start < p.lastIndex) segments.add(Segment(start, p.lastIndex, null))
        return segments
    }

    /** Etherwarps put you on a block centre, standing on its top (+0.05). */
    private fun etherwarpLanding(p: Vec3): Boolean {
        val fy = p.y - floor(p.y)
        return abs(p.x - floor(p.x) - 0.5) < 0.06 && abs(p.z - floor(p.z) - 0.5) < 0.06 && (fy < 0.01 || abs(fy - 0.05) < 0.01)
    }
}
