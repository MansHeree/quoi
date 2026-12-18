package quoi.module.impl.dungeon.brroles

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import net.minecraft.world.phys.AABB

/** A box in the world: its corners in blocks (min inclusive, max exclusive), its room, and its number in the room (1...). */
class BrBox(
    val minX: Int,
    val minY: Int,
    val minZ: Int,
    val maxX: Int,
    val maxY: Int,
    val maxZ: Int,
    val room: String,
    val number: Int
) {
    val aabb =
        AABB(minX.toDouble(), minY.toDouble(), minZ.toDouble(), maxX.toDouble(), maxY.toDouble(), maxZ.toDouble())
}

/**
 * The site's boxes (undonecoffee.com/brroles, its brboxes document, { rooms, lastId, updatedAt }): per room, each box as
 * its lowest and highest block in the room's own coordinates (relative to the room's clay block and turned to north, as
 * Odin's and quoi's room coordinates are) and its number: x1 y1 z1 x2 y2 z2 n.
 *
 * Ported from adm (github.com/undonecoffee/adm, waypoints/BrWaypoints2.kt).
 */
object BrBoxes {
    /** A box further across than this, in blocks, is left out: a bad copy can't put huge boxes in the world. */
    const val MAX_SIZE = 64

    /** At most this many boxes are taken in all. */
    const val MAX_BOXES = 5000

    /** A starred mob in no box goes to the nearest box in its room within this many blocks. */
    const val CLAIM_REACH = 5.0

    /** The site's boxes by room, each as x1 y1 z1 x2 y2 z2 n, the ones that make sense; and its updatedAt. Null if unreadable. */
    fun parse(body: String): Pair<Map<String, List<IntArray>>, Long>? = runCatching {
        val doc = JsonParser.parseString(body).asJsonObject
        val rooms = doc["rooms"]?.takeIf { it.isJsonObject } ?: return null
        val updatedAt = runCatching { doc["updatedAt"]?.asLong }.getOrNull() ?: 0L
        sensible(rooms) to updatedAt
    }.getOrNull()

    private fun sensible(rooms: JsonElement): Map<String, List<IntArray>> {
        val out = LinkedHashMap<String, List<IntArray>>()
        var total = 0
        for ((name, list) in rooms.asJsonObject.entrySet()) {
            if (total >= MAX_BOXES) break
            if (name.isEmpty() || name.length > 64 || !list.isJsonArray) continue
            val ok = list.asJsonArray.mapNotNull { box ->
                if (!box.isJsonArray) return@mapNotNull null
                val a = box.asJsonArray
                runCatching { IntArray(a.size()) { a[it].asInt } }.getOrNull()
            }.filter { b -> b.size == 7 && (0..2).all { Math.abs(b[it + 3].toLong() - b[it]) <= MAX_SIZE } }
                .take(MAX_BOXES - total)
            total += ok.size
            if (ok.isNotEmpty()) out[name] = ok.sortedBy { it[6] }
        }
        return out
    }

    /**
     * The box a starred mob belongs to: the one its body ([spawn], where it was first seen) overlaps most; if it overlaps
     * none, the nearest box in its [room] within [CLAIM_REACH] blocks. Otherwise none.
     */
    fun claim(spawn: AABB, room: String?, boxes: List<BrBox>): BrBox? {
        var best: BrBox? = null
        var most = 0.0
        for (box in boxes) {
            val o = overlap(spawn, box.aabb)
            if (o > most) {
                most = o
                best = box
            }
        }
        if (best != null || room == null) return best
        return boxes.filter {
            it.room == room && gap(spawn, it.aabb) <= CLAIM_REACH * CLAIM_REACH
        }.minByOrNull { gap(spawn, it.aabb) }
    }

    /** How far apart two boxes are at their closest, squared; 0 if they touch. */
    fun gap(a: AABB, b: AABB): Double {
        val x = maxOf(0.0, maxOf(a.minX, b.minX) - minOf(a.maxX, b.maxX))
        val y = maxOf(0.0, maxOf(a.minY, b.minY) - minOf(a.maxY, b.maxY))
        val z = maxOf(0.0, maxOf(a.minZ, b.minZ) - minOf(a.maxZ, b.maxZ))
        return x * x + y * y + z * z
    }

    /** How much two boxes overlap (its volume); 0 if they don't. */
    fun overlap(a: AABB, b: AABB): Double {
        val x = minOf(a.maxX, b.maxX) - maxOf(a.minX, b.minX)
        val y = minOf(a.maxY, b.maxY) - maxOf(a.minY, b.minY)
        val z = minOf(a.maxZ, b.maxZ) - maxOf(a.minZ, b.minZ)
        return if (x > 0 && y > 0 && z > 0) x * y * z else 0.0
    }
}
