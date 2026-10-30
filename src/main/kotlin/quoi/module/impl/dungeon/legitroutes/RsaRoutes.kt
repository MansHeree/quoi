package quoi.module.impl.dungeon.legitroutes

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.config.ConfigSystem.gson
import quoi.config.configPath
import quoi.utils.WebUtils
import java.io.File
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * RSA auto-route files (e.g. SolanaN2/rsa-autoroutes clean.json): per room, rings that etherwarp, break blocks
 * (meant for breaker aura), superboom, use an item or kill a bat. Read here as a reference: drawn as a guide while
 * recording, and converted into legit Legit Routes rings that look at everything they click and mine within vanilla reach.
 *
 * RSA positions are relative to the room's corner; quoi's room coordinates are 15 blocks further in on x and z.
 */
object RsaRoutes {
    const val DEFAULT_URL = "https://raw.githubusercontent.com/SolanaN2/rsa-autoroutes/main/clean.json"
    val file = File(configPath, "rsa_routes.json")

    /** One RSA ring in quoi room coordinates. [target] is nudged just past the clicked surface, into the block. */
    data class Node(
        val index: Int, val type: String, val pos: Vec3, val radius: Double, val start: Boolean,
        val target: Vec3? = null, val dir: Vec3? = null, val item: String? = null, val sneak: Boolean = false,
        val blocks: List<BlockPos> = emptyList(), val awaitSecrets: Int = 0,
    )

    private var cache: Map<String, List<Node>>? = null

    fun loaded() = rooms().isNotEmpty()
    fun rooms(): Map<String, List<Node>> = cache ?: load().also { cache = it }
    fun forRoom(name: String?): List<Node> = name?.let { rooms()[it] }.orEmpty()

    fun reload() { cache = null }

    private fun load(): Map<String, List<Node>> {
        if (!file.isFile) return emptyMap()
        return runCatching { parse(file.readText()) }.onFailure { logger.error("[RsaRoutes] could not read ${file.name}", it) }.getOrDefault(emptyMap())
    }

    /** Downloads [url] into [file]; runs on its own thread and calls [done] with the room count or an error. */
    fun fetch(url: String = DEFAULT_URL, done: (Result<Int>) -> Unit) {
        Thread({
            val result = runCatching {
                val text = WebUtils.setupConnection(url, 10000, false).use { it.readBytes().decodeToString() }
                val rooms = parse(text)
                require(rooms.isNotEmpty()) { "no rooms in that file" }
                file.writeText(text)
                reload()
                rooms.size
            }
            done(result)
        }, "quoi-rsa-fetch").apply { isDaemon = true }.start()
    }

    private fun vec(e: JsonElement?): Vec3? = e?.asJsonObject?.let { Vec3(it["x"].asDouble + 15, it["y"].asDouble, it["z"].asDouble + 15) }
    private fun dirOf(e: JsonElement?): Vec3? = e?.asJsonObject?.let { Vec3(it["x"].asDouble, it["y"].asDouble, it["z"].asDouble).normalize() }

    fun parse(text: String): Map<String, List<Node>> {
        val type = object : TypeToken<Map<String, List<JsonObject>>>() {}.type
        val data: Map<String, List<JsonObject>> = gson.fromJson(text, type)
        return data.mapValues { (_, rings) ->
            rings.mapIndexedNotNull { i, r ->
                val pos = vec(r["localPos"]) ?: return@mapIndexedNotNull null
                val base = Node(i, r["type"]?.asString ?: return@mapIndexedNotNull null, pos, r["radius"]?.asDouble ?: 0.5,
                    r["start"]?.asBoolean == true, awaitSecrets = r.getAsJsonObject("awaits")?.get("awaitSecrets")?.asInt ?: 0)
                when (base.type) {
                    // RSA's own points, unchanged: warps and booms aim straight at them
                    "etherwarp" -> vec(r["localTarget"])?.let { base.copy(target = it) }
                    "boom" -> vec(r["target"])?.let { base.copy(target = it) }
                    "break" -> base.copy(blocks = r.getAsJsonArray("blocks")?.map { b ->
                        val o = b.asJsonObject
                        BlockPos(o["x"].asDouble.toInt() + 15, o["y"].asDouble.toInt(), o["z"].asDouble.toInt() + 15)
                    }.orEmpty())
                    "use" -> base.copy(dir = dirOf(r["rotationVec"]), item = r["itemID"]?.asString, sneak = r["sneak"]?.asBoolean == true)
                    "aotv" -> base.copy(dir = dirOf(r["rotationVec"]), item = "ASPECT_OF_THE_VOID")
                    "bat" -> base.copy(dir = look(r["yaw"]?.asFloat ?: 0f, r["pitch"]?.asFloat ?: 90f), item = "HYPERION")
                    else -> null
                }
            }
        }.filterValues { it.isNotEmpty() }
    }

    fun eye(pos: Vec3, sneak: Boolean) = Vec3(pos.x, pos.y + if (sneak) 1.27 else 1.62, pos.z)


    fun look(yaw: Float, pitch: Float): Vec3 {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return Vec3(-kotlin.math.sin(y) * kotlin.math.cos(p), -kotlin.math.sin(p), kotlin.math.cos(y) * kotlin.math.cos(p))
    }

    /** Yaw and pitch (room-relative, like the coordinates) looking along [dir]. */
    fun angles(dir: Vec3): Pair<Float, Float> {
        val yaw = Math.toDegrees(atan2(-dir.x, dir.z)).toFloat()
        val pitch = (-Math.toDegrees(atan2(dir.y, hypot(dir.x, dir.z)))).toFloat().coerceIn(-90f, 90f)
        return yaw to pitch
    }

    /** Distance from [eye] to the nearest point of [block]: vanilla can break it within 4.5. */
    fun reach(eye: Vec3, block: BlockPos): Double {
        val dx = max(max(block.x - eye.x, 0.0), eye.x - (block.x + 1))
        val dy = max(max(block.y - eye.y, 0.0), eye.y - (block.y + 1))
        val dz = max(max(block.z - eye.z, 0.0), eye.z - (block.z + 1))
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Whether [block] is in the column under someone standing at [pos]: they fall onto it as the ones above break. */
    fun below(pos: Vec3, block: BlockPos) = block.y < pos.y && block.x == kotlin.math.floor(pos.x).toInt() && block.z == kotlin.math.floor(pos.z).toInt()

    data class Conversion(val rings: List<RouteRing>, val dropped: Int, val skipped: Int)

    /**
     * Legit Routes rings for one room. Each break block becomes a chained mine ring aimed at the block; blocks out of
     * vanilla reach (and not under your feet, which you fall onto) are dropped. Item uses look along the recorded aim.
     */
    fun toRings(room: String, nodes: List<Node>, slot: Int, radius: Double = 0.5): Conversion {
        val context = "room:$room"
        val out = mutableListOf<RouteRing>()
        var dropped = 0
        var skipped = 0
        val r = radius.coerceIn(0.35, 10.0)
        fun name(i: Int, part: Int = 0) = "rsa_${i + 1}" + if (part > 0) "_$part" else ""
        for (n in nodes) {
            val p = n.pos
            when (n.type) {
                "etherwarp" -> {
                    val t = n.target ?: continue
                    val (yaw, pitch) = angles(t.subtract(eye(p, true)))
                    out += RouteRing(name(n.index), context, "etherwarp", p.x, p.y, p.z, yaw, pitch, r, t.x, t.y, t.z,
                        route = slot, awaitSecrets = n.awaitSecrets.takeIf { it > 0 }, aimAtTarget = true)
                }
                "boom" -> {
                    val t = n.target ?: continue
                    val (yaw, pitch) = angles(t.subtract(eye(p, false)))
                    out += RouteRing(name(n.index), context, "boom", p.x, p.y, p.z, yaw, pitch, r, t.x, t.y, t.z,
                        route = slot, awaitSecrets = n.awaitSecrets.takeIf { it > 0 }, aimAtTarget = true)
                }
                "use", "aotv", "bat" -> {
                    val d = n.dir ?: continue
                    val (yaw, pitch) = angles(d)
                    val action = when {
                        n.item == "ASPECT_OF_THE_VOID" && n.sneak -> "etherwarp"
                        n.item == "ASPECT_OF_THE_VOID" -> "aotv"
                        else -> "use"
                    }
                    if (action == "etherwarp") { skipped++; continue } // no target block to check against
                    // The look is kept as a point one block along RSA's direction: it turns with the room like
                    // every other point, so the in-game aim is RSA's direction rotated for this copy of the room.
                    val along = p.add(d)
                    out += RouteRing(name(n.index), context, action, p.x, p.y, p.z, yaw, pitch, r, along.x, along.y, along.z,
                        item = n.item.takeIf { action == "use" }, route = slot,
                        awaitSecrets = n.awaitSecrets.takeIf { it > 0 }, aimAtTarget = true)
                }
                "break" -> {
                    val eye = eye(p, false)
                    val reachable = n.blocks.filter { below(p, it) || reach(eye, it) <= 4.5 }
                    dropped += n.blocks.size - reachable.size
                    // Top-down, nearest first: what's in front breaks before what it hides.
                    val ordered = reachable.sortedWith(compareByDescending<BlockPos> { it.y }.thenBy { reach(eye, it) })
                    ordered.forEachIndexed { j, b ->
                        val c = Vec3.atCenterOf(b)
                        val (yaw, pitch) = if (below(p, b)) 0f to 90f else angles(c.subtract(eye))
                        // the block's corner, which turns with the room the way RSA turns blocks
                        out += RouteRing(name(n.index, j), context, "mine", p.x, p.y, p.z, yaw, pitch, r, b.x.toDouble(), b.y.toDouble(), b.z.toDouble(),
                            route = slot, crouch = false, aimAtTarget = !below(p, b),
                            awaitSecrets = n.awaitSecrets.takeIf { it > 0 && j == 0 },
                            next = if (j < ordered.lastIndex) name(n.index, j + 1) else null)
                    }
                }
            }
        }
        val priorities = nodes.associate { n -> name(n.index) to when (n.type) { "boom" -> 20; "break" -> 18; "bat" -> 16; "etherwarp" -> 5; else -> 8 } }
        val rsaStyle = out.map { r -> r.copy(sphere = true, priority = priorities[r.name.split("_").take(2).joinToString("_")]) }
        return Conversion(order(rsaStyle.filter { it.valid() }), dropped, skipped + out.count { !it.valid() })
    }

    /**
     * Ties the rings into routes. Actions on the same spot run one after another (a boom then the etherwarp out),
     * and only rings no etherwarp lands you in are starts: those are the ones you walk into.
     */
    private fun order(rings: List<RouteRing>): List<RouteRing> {
        fun spot(r: RouteRing) = Triple(Math.round(r.x * 10), Math.round(r.y * 10), Math.round(r.z * 10))
        // heads of each mining chain and single rings, in file order
        val chained = rings.mapNotNull { it.next }.toSet()
        val heads = rings.filter { it.name !in chained }
        val tails = heads.associate { h -> h.name to generateSequence(h) { cur -> rings.firstOrNull { it.name == cur.next } }.last() }
        val links = mutableMapOf<String, String>()
        heads.zipWithNext().forEach { (a, b) -> if (spot(a) == spot(b)) links[tails.getValue(a.name).name] = b.name }
        val linked = rings.map { r -> links[r.name]?.let { r.copy(next = it) } ?: r }
        val children = linked.mapNotNull { it.next }.toSet()
        // where each etherwarp puts you: on top of the block it targets
        val landings = linked.filter { it.action == "etherwarp" }.map { Vec3(kotlin.math.floor(it.tx) + 0.5, kotlin.math.floor(it.ty) + 1.0, kotlin.math.floor(it.tz) + 0.5) }
        return linked.map { r ->
            val reached = landings.any { kotlin.math.abs(it.y - r.y) <= 1.0 && hypot(it.x - r.x, it.z - r.z) <= 1.0 }
            r.copy(isStart = (r.name !in children && !reached).takeIf { it })
        }
    }
}
