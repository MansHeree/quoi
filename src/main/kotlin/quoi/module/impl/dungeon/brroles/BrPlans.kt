package quoi.module.impl.dungeon.brroles

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.abs

/** One plan: each role's boxes (by box number) in kill order, and each role's stack (boxes it helps with once its own are dead). */
class BrPlan(val roles: List<List<Int>>, val stacks: List<List<Int>>) {
    /** What box [number] is to someone playing [role] (null: no role); null if the plan leaves it out. */
    fun look(number: Int, role: Int?): BrLook? {
        if (role != null) {
            roles.getOrNull(role - 1)?.indexOf(number)?.takeIf { it >= 0 }?.let { return BrLook.Mine(it + 1) }
            if (stacks.getOrNull(role - 1)?.contains(number) == true) return BrLook.Stack
        }
        roles.indexOfFirst { number in it }.takeIf { it >= 0 }?.let { return BrLook.Theirs(it + 1) }
        if (stacks.any { number in it }) return BrLook.Theirs(0)
        return null
    }
}

/** What a box is to you, in the plan for its room. */
sealed interface BrLook {
    /** Yours: the [order]th you kill. */
    data class Mine(val order: Int) : BrLook

    /** In your stack: help with it once yours are dead. */
    data object Stack : BrLook

    /** Someone else's: role [role] (1...), or only in other roles' stacks (0). */
    data class Theirs(val role: Int) : BrLook
}

private typealias Door = Pair<Int, Int>

/**
 * The site's roles (undonecoffee.com/brroles, its brroles document): for each room, each door the rush can come in by (in
 * the room's own coordinates) and each number on the plan (2-4), who kills which boxes. M7 has its own set, which falls
 * back on the other floors' for a room it has none for. With Door Kills, the door runner's plans go by the room's wither
 * door too (one more role, the door runner's the last). In a miniboss room everyone kills its one box, from any door.
 *
 * Ported from adm (github.com/undonecoffee/adm, waypoints/BrRoles.kt).
 */
class BrPlanBook(
    private val rooms: Map<String, Map<Door, Map<Int, BrPlan>>>,
    private val m7: Map<String, Map<Door, Map<Int, BrPlan>>>,
    private val doorer: Map<String, Map<Pair<Door, Door>, Map<Int, BrPlan>>>,
    private val doorerM7: Map<String, Map<Pair<Door, Door>, Map<Int, BrPlan>>>,
    private val mini: Set<String>,
) {
    val roomCount get() = rooms.size

    fun isMini(room: String) = room in mini

    /**
     * The plan for [room] entered by [door] with [n] on the plan: the site's door nearest [door], if within [NEAR] blocks.
     * [doorerKills]: the door runner's plan for that door and the room's [wither] door (none without it). [master]: M7's.
     */
    fun plan(room: String, door: Door, wither: Door?, n: Int, master: Boolean, doorerKills: Boolean): BrPlan? {
        if (doorerKills) {
            if (wither == null) return null
            if (master) doorerIn(doorerM7, room, door, wither, n)?.let { return it }
            return doorerIn(doorer, room, door, wither, n)
        }
        if (master) planIn(m7, room, door, n)?.let { return it }
        return planIn(rooms, room, door, n)
    }

    private fun planIn(table: Map<String, Map<Door, Map<Int, BrPlan>>>, room: String, door: Door, n: Int): BrPlan? {
        val doors = table[room] ?: return null
        val near = doors.keys.minByOrNull { dist(it, door) } ?: return null
        if (dist(near, door) > NEAR) return null
        return doors[near]?.get(n)
    }

    private fun doorerIn(
        table: Map<String, Map<Pair<Door, Door>, Map<Int, BrPlan>>>,
        room: String,
        door: Door,
        wither: Door,
        n: Int
    ): BrPlan? {
        val doors = table[room] ?: return null
        val near = doors.keys.minByOrNull { dist(it.first, door) + dist(it.second, wither) } ?: return null
        if (dist(near.first, door) > NEAR || dist(near.second, wither) > NEAR) return null
        return doors[near]?.get(n)
    }

    companion object {
        /** How far a door can be from the site's and still be that door (the site's are at a door's middle block). */
        const val NEAR = 3

        val EMPTY = BrPlanBook(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet())

        private fun dist(a: Door, b: Door) = abs(a.first - b.first) + abs(a.second - b.second)

        /** The document read whole, or null if it isn't one: a bad copy from the site changes nothing. */
        fun parse(body: String): BrPlanBook? = runCatching {
            val doc = JsonParser.parseString(body).asJsonObject
            val rooms = doc.obj("rooms")?.let { read(it, ::xz) } ?: return null
            BrPlanBook(
                rooms = rooms,
                m7 = doc.obj("m7")?.let { read(it, ::xz) } ?: emptyMap(),
                doorer = doc.obj("doorer")?.let { read(it, ::doorPair) } ?: emptyMap(),
                doorerM7 = doc.obj("doorerM7")?.let { read(it, ::doorPair) } ?: emptyMap(),
                mini = doc.obj("mini")?.entrySet()
                    ?.filter { (_, v) -> v.isJsonPrimitive && runCatching { v.asBoolean }.getOrDefault(false) }
                    ?.mapTo(HashSet()) { it.key } ?: emptySet(),
            )
        }.getOrNull()

        private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

        /** "x,z": a door in the room's own coordinates. */
        internal fun xz(s: String): Door? =
            s.split(',').mapNotNull { it.trim().toIntOrNull() }.takeIf { it.size == 2 }?.let {
                it[0] to
                    it[1]
            }

        /** "entry x,z>wither x,z": the door runner's plans. */
        private fun doorPair(s: String): Pair<Door, Door>? =
            s.split('>').takeIf { it.size == 2 }?.let { (entry, wither) ->
                xz(entry)?.let { a ->
                    xz(wither)?.let { b ->
                        a to
                            b
                    }
                }
            }

        private fun <K> read(rooms: JsonObject, key: (String) -> K?): Map<String, Map<K, Map<Int, BrPlan>>> {
            val out = HashMap<String, Map<K, Map<Int, BrPlan>>>()
            for ((room, doors) in rooms.entrySet()) {
                if (!doors.isJsonObject) continue
                val byDoor = HashMap<K, Map<Int, BrPlan>>()
                for ((door, counts) in doors.asJsonObject.entrySet()) {
                    val k = key(door) ?: continue
                    if (!counts.isJsonObject) continue
                    val byCount = HashMap<Int, BrPlan>()
                    for ((n, p) in counts.asJsonObject.entrySet()) {
                        runCatching {
                            val o = p.asJsonObject
                            val roles = o["roles"].asJsonArray.map { r -> r.asJsonArray.map { it.asInt } }
                            val stacks =
                                o["stacks"]?.takeIf {
                                    it.isJsonArray
                                }?.asJsonArray?.map { r -> r.asJsonArray.map { it.asInt } }
                                    ?: roles.map { emptyList() }
                            byCount[n.toInt()] = BrPlan(roles, stacks)
                        }
                    }
                    byDoor[k] = byCount
                }
                out[room] = byDoor
            }
            return out
        }
    }
}
