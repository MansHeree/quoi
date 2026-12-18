package quoi.module.impl.dungeon.rsaroutes

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import quoi.module.impl.dungeon.legitroutes.RsaEther

/** RSA's node types, with their priorities: of overlapping rings the highest runs first. */
enum class RsaType(val id: String, val priority: Int) {
    ETHERWARP("etherwarp", 5),
    AOTV("aotv", 8),
    USE("use", 8),
    BAT("bat", 16),
    BREAK("break", 18),
    BOOM("boom", 20),

    // Ashfall's extra steps: wait some ticks (or for secrets, through awaits), wait for the bat to die, turn to look
    WAIT("wait", 0),
    WAIT_BAT("waitbat", 0),
    LOOK("look", 0);

    companion object {
        fun of(id: String) = entries.firstOrNull {
            it.id.equals(id, true) ||
                (id.equals("ew", true) && it == ETHERWARP)
        }
    }
}

/** RSA's awaits: secrets to collect, a click, or the etherwarp lining up. Counters reset as you enter the ring. */
class RsaAwaits(val secrets: Int = 0, val click: Boolean = false, val ewRaytrace: Boolean = false) {
    @Transient var collected = 0

    @Transient var clicked = false

    /** Waited long enough for the line to clear; warp anyway. */
    @Transient var raytraceGaveUp = false
    val any get() = secrets > 0 || click || ewRaytrace
    fun onEnter() {
        clicked = false
        raytraceGaveUp = false
    }
    fun reset() {
        collected = 0
    }
    fun write(json: JsonObject) {
        if (secrets > 0) json.addProperty("awaitSecrets", secrets)
        if (click) json.addProperty("awaitClick", true)
        if (ewRaytrace) json.addProperty("awaitEWRaytrace", true)
    }
}

/**
 * One RSA ring, in RSA's own route file format. Positions are RSA's (main tile centre, unturned); [calculate] works out
 * where they are in this copy of the room. A ring is entered within [radius] of its point in 3D.
 */
class RsaNode(
    val type: RsaType,
    val localPos: Vec3,
    val radius: Float = 0.5f,
    val start: Boolean = false,
    val awaits: RsaAwaits? = null,
    val localTarget: Vec3? = null, // etherwarp: point on the block to warp to; boom: point on the block to boom
    val rotationVec: Vec3? = null, // aotv/use: look direction
    val yaw: Float = 0f,
    val pitch: Float = 90f, // bat
    val itemID: String? = null,
    var sneak: Boolean = false, // use
    val blocks: MutableList<Vec3> = mutableListOf(), // break
    /** Ashfall routes: positions are quoi's own room-relative blocks, angles quoi's room-relative yaw, run in file order. */
    val ashfall: Boolean = false,
    val order: Int = -1,
    val fixedYaw: Float? = null,
    val fixedPitch: Float? = null, // ashfall warp/use/look: the exact recorded look
    val ticks: Int = 0, // ashfall wait
) {
    var realYaw: Float? = null

    /** Which of the rings you're in runs first: Ashfall's file order, else RSA's type priority. */
    val runPriority get() = if (order >= 0) 100_000 - order else type.priority
    var triggered = false
    var lastTick = -1
    lateinit var realPos: Vec3
    var realTarget: Vec3? = null
    var realDir: Vec3? = null
    var realBlocks: List<BlockPos> = emptyList()

    fun calculate(frame: RsaFrame, room: quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom) {
        if (ashfall) {
            realPos = room.getRealCoords(localPos)
            realTarget = localTarget?.let { Vec3.atCenterOf(room.getRealCoords(BlockPos.containing(it))) }
            realBlocks = blocks.map { room.getRealCoords(BlockPos.containing(it)) }
            realYaw = fixedYaw?.let { room.getRealYaw(it) }
            awaits?.reset()
            return
        }
        realPos = frame.real(localPos)
        realTarget = localTarget?.let { frame.real(it) }
        realDir = rotationVec?.let { frame.rotateRealFixed(it) }
        realBlocks = blocks.map { BlockPos.containing(frame.realFixed(it)) }
        awaits?.reset()
    }

    fun inNode(p: Vec3) = p.distanceToSqr(realPos) <= radius * radius

    /** RSA Node.updateNodeState: leaving a ring un-triggers it, so it runs again next time. */
    fun update(p: Vec3, tick: Int) {
        if (tick <= lastTick) return
        if (!inNode(p) && triggered) triggered = false
    }

    /** AwaitEWRaytrace: from the ring's centre, the warp at the target really lands on the target block. */
    fun ewLinesUp(): Boolean {
        val t = realTarget ?: return true
        val eye = realPos.add(0.0, RsaEther.warpEye, 0.0)
        realYaw?.let { yaw ->
            // Ashfall: the recorded look lands on the target block, or at least its middle is in clear view
            val y = Math.toRadians(yaw.toDouble())
            val p = Math.toRadians(fixedPitch!!.toDouble())
            val dir = Vec3(
                -kotlin.math.sin(y) * kotlin.math.cos(p),
                -kotlin.math.sin(p),
                kotlin.math.cos(y) * kotlin.math.cos(p)
            )
            val block = RsaEther.standBlock(BlockPos.containing(t))
            return RsaEther.traverse(eye, eye.add(dir.scale(61.0))).first == block ||
                RsaEther.traverse(eye, eye.add(t.subtract(eye).normalize().scale(61.0))).first == block
        }
        val look = t.subtract(eye).normalize()
        val (landed, _) = RsaEther.traverse(eye, eye.add(look.scale(61.0)))
        return landed == RsaEther.standBlock(RsaEther.landingBlock(eye, t))
    }

    fun shouldAwait(): Boolean {
        val a = awaits ?: return false
        if (a.secrets > 0 && a.collected < a.secrets) return true
        if (a.click && !a.clicked) return true
        if (a.ewRaytrace && !a.raytraceGaveUp && type == RsaType.ETHERWARP && !ewLinesUp()) return true
        return false
    }

    fun write(): JsonObject = JsonObject().apply {
        addProperty("type", type.id)
        add("localPos", vec(localPos))
        addProperty("radius", radius)
        addProperty("start", start)
        awaits?.takeIf { it.any }?.let { a -> add("awaits", JsonObject().also { a.write(it) }) }
        when (type) {
            RsaType.ETHERWARP -> add("localTarget", vec(localTarget!!))
            RsaType.BOOM -> add("target", vec(localTarget!!))
            RsaType.AOTV -> add("rotationVec", vec(rotationVec!!))
            RsaType.USE -> {
                add("rotationVec", vec(rotationVec!!))
                addProperty("itemID", itemID)
                addProperty("sneak", sneak)
            }
            RsaType.BAT -> {
                addProperty("yaw", yaw)
                addProperty("pitch", pitch)
            }
            RsaType.BREAK -> add("blocks", JsonArray().also { arr -> blocks.forEach { arr.add(vec(it)) } })
            else -> {}
        }
    }

    companion object {
        private fun vec(v: Vec3) = JsonObject().apply {
            addProperty("x", v.x)
            addProperty("y", v.y)
            addProperty("z", v.z)
        }
        private fun vec(e: JsonElement?): Vec3? =
            e?.asJsonObject?.let { Vec3(it["x"].asDouble, it["y"].asDouble, it["z"].asDouble) }

        /** RSA NodeAdapter.deserialize. */
        fun read(o: JsonObject): RsaNode? {
            val type = RsaType.of(o["type"]?.asString ?: return null) ?: return null
            val pos = vec(o["localPos"]) ?: return null
            val awaits = o.getAsJsonObject("awaits")?.let {
                RsaAwaits(
                    it["awaitSecrets"]?.asInt ?: 0,
                    it["awaitClick"]?.asBoolean == true,
                    it["awaitEWRaytrace"]?.asBoolean == true
                )
            }
            val radius = o["radius"]?.asFloat ?: 0.5f
            val start = o["start"]?.asBoolean == true
            return when (type) {
                RsaType.ETHERWARP -> RsaNode(
                    type,
                    pos,
                    radius,
                    start,
                    awaits,
                    localTarget =
                    vec(o["localTarget"]) ?: return null
                )
                RsaType.BOOM -> RsaNode(type, pos, radius, start, awaits, localTarget = vec(o["target"]) ?: return null)
                RsaType.AOTV -> RsaNode(
                    type,
                    pos,
                    radius,
                    start,
                    awaits,
                    rotationVec =
                    vec(o["rotationVec"]) ?: return null
                )
                RsaType.USE -> RsaNode(
                    type,
                    pos,
                    radius,
                    start,
                    awaits,
                    rotationVec =
                    vec(o["rotationVec"]) ?: return null,
                    itemID = o["itemID"]?.asString,
                    sneak = o["sneak"]?.asBoolean == true
                )
                RsaType.BAT -> RsaNode(
                    type,
                    pos,
                    radius,
                    start,
                    awaits,
                    yaw = o["yaw"]?.asFloat ?: 0f,
                    pitch =
                    o["pitch"]?.asFloat ?: 90f
                )
                RsaType.BREAK -> RsaNode(
                    type,
                    pos,
                    radius,
                    start,
                    awaits,
                    blocks = o.getAsJsonArray("blocks")?.mapNotNull { vec(it) }?.toMutableList() ?: mutableListOf()
                )
                else -> null
            }
        }

        fun readAll(text: String): MutableMap<String, MutableList<RsaNode>> {
            val root = JsonParser.parseString(text).asJsonObject
            return root.entrySet().associateTo(linkedMapOf()) { (room, arr) ->
                room to arr.asJsonArray.mapNotNull { runCatching { read(it.asJsonObject) }.getOrNull() }.toMutableList()
            }
        }

        private fun block(e: JsonElement) = e.asJsonObject.let {
            Vec3(it["x"].asDouble, it["y"].asDouble, it["z"].asDouble)
        }

        /**
         * Ashfall's route config (Main.json: {"rooms": [{"room", "rings": [{x, y, z, action, start}]}]}). Ring blocks are
         * quoi room-relative; you stand in the middle of the block. Every list keeps its order.
         */
        fun readAshfall(text: String): MutableMap<String, MutableList<RsaNode>> {
            val out = linkedMapOf<String, MutableList<RsaNode>>()
            val rooms = JsonParser.parseString(text).asJsonObject.getAsJsonArray("rooms") ?: return out
            var order = 0
            for (r in rooms) {
                val room = r.asJsonObject
                val name = room["room"]?.asString ?: continue
                val list = out.getOrPut(name) { mutableListOf() }
                for (g in room.getAsJsonArray("rings") ?: continue) {
                    val ring = g.asJsonObject
                    val pos = Vec3(ring["x"].asDouble + 0.5, ring["y"].asDouble, ring["z"].asDouble + 0.5)
                    val start = ring["start"]?.asBoolean == true
                    val a = ring.getAsJsonObject("action") ?: continue
                    val o = order++
                    val node = when (a["type"]?.asString) {
                        // los: the line goes through something a boom or dig just before opens; wait for it to clear
                        "warp" -> RsaNode(
                            RsaType.ETHERWARP, pos, start = start, ashfall = true, order = o,
                            awaits = if (a["los"]?.asBoolean == true) RsaAwaits(ewRaytrace = true) else null,
                            localTarget = a.getAsJsonArray("target")?.firstOrNull()?.let(::block),
                            fixedYaw = a["yaw"].asFloat, fixedPitch = a["pitch"].asFloat
                        )
                        "use" -> {
                            val aim = a.getAsJsonArray("aims")?.firstOrNull()?.asJsonObject ?: continue
                            val item = when (a["item"]?.asString?.lowercase()) {
                                "hyperion" -> "HYPERION"
                                "aspect of the void" -> "ASPECT_OF_THE_VOID"
                                "pearl" -> "ENDER_PEARL"
                                "dungeonbreaker" -> "DUNGEONBREAKER"
                                else -> a["item"]?.asString?.uppercase()?.replace(' ', '_')
                            }
                            RsaNode(
                                if (item ==
                                    "ASPECT_OF_THE_VOID"
                                ) RsaType.AOTV else RsaType.USE,
                                pos,
                                start = start,
                                ashfall = true,
                                order = o,
                                itemID = item,
                                fixedYaw = aim["yaw"].asFloat,
                                fixedPitch = aim["pitch"].asFloat
                            )
                        }
                        "destroy" -> RsaNode(
                            RsaType.BREAK,
                            pos,
                            start = start,
                            ashfall = true,
                            order = o,
                            blocks = a.getAsJsonArray("blocks")?.map(::block)?.toMutableList() ?: mutableListOf()
                        )
                        "boom" -> RsaNode(
                            RsaType.BOOM,
                            pos,
                            start = start,
                            ashfall = true,
                            order = o,
                            localTarget = a.getAsJsonArray("blocks")?.firstOrNull()?.let(::block)
                        )
                        "waitsecret" -> RsaNode(
                            RsaType.WAIT,
                            pos,
                            start = start,
                            ashfall = true,
                            order = o,
                            awaits = RsaAwaits(secrets = a["count"]?.asInt ?: 1)
                        )
                        "wait" -> RsaNode(
                            RsaType.WAIT,
                            pos,
                            start = start,
                            ashfall = true,
                            order = o,
                            ticks =
                            a["ticks"]?.asInt ?: 1
                        )
                        "waitbat" -> RsaNode(RsaType.WAIT_BAT, pos, start = start, ashfall = true, order = o)
                        "look" -> RsaNode(
                            RsaType.LOOK,
                            pos,
                            start = start,
                            ashfall = true,
                            order = o,
                            fixedYaw = a["yaw"].asFloat,
                            fixedPitch = a["pitch"].asFloat
                        )
                        else -> null
                    }
                    if (node != null) list += node
                }
            }
            return out
        }

        fun writeAll(data: Map<String, List<RsaNode>>): String {
            val root = JsonObject()
            data.forEach { (room, nodes) ->
                root.add(room, JsonArray().also { arr -> nodes.forEach { arr.add(it.write()) } })
            }
            return GsonBuilder().setPrettyPrinting().create().toJson(root)
        }
    }
}
