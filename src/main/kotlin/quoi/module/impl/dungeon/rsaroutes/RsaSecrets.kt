package quoi.module.impl.dungeon.rsaroutes

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom
import quoi.config.configPath
import java.io.File

/**
 * Where every room's secrets are, in RSA's room coordinates (the same in any copy of the room, turned any way, like the
 * rings): the list that ships with the mod, plus what this client has seen of the practice server's secret markers
 * ([record]), which it keeps adding to and saves. Hypixel shows no markers: this is what says where a secret is that isn't
 * shown yet, or was left behind.
 */
object RsaSecrets {
    /** A secret: its block's middle in room coordinates, and what the marker called it ("Chest", "Item", "Bat"...). */
    data class Secret(val local: Vec3, val kind: String)

    private val file = File(configPath, "rsa_secrets.json")
    private val rooms = HashMap<String, MutableList<Secret>>()
    private var loaded = false
    private var dirty = false
    private var savedAt = 0L

    private fun load() {
        if (loaded) return
        loaded = true
        fun read(text: String) = runCatching {
            JsonParser.parseString(text).asJsonObject.entrySet().forEach { (room, secrets) ->
                val list = rooms.getOrPut(room) { mutableListOf() }
                secrets.asJsonArray.forEach { e ->
                    val o = e.asJsonObject
                    val s = Secret(Vec3(o["x"].asDouble, o["y"].asDouble, o["z"].asDouble), o["kind"]?.asString ?: "")
                    if (list.none { it.local.distanceToSqr(s.local) < 0.01 }) list += s
                }
            }
        }.onFailure { logger.error("[RsaRoutes] could not read a secrets list", it) }
        RsaSecrets::class.java.getResourceAsStream("/assets/quoi/rsa_secrets.json")?.use {
            read(it.readBytes().decodeToString())
        }
        if (file.isFile) read(file.readText())
    }

    /** The known secrets of [room], where they are in this copy of it. Empty until the room's turn is known. */
    fun of(room: OdonRoom): List<Pair<BlockPos, String>> {
        load()
        val frame = RsaFrame.of(room) ?: return emptyList()
        return rooms[room.name].orEmpty().map { BlockPos.containing(frame.real(it.local)) to it.kind }
    }

    /** A marker the practice server shows at [pos] in [room], called [kind]: kept if it's new (saved by [saveIfChanged]). */
    fun record(room: OdonRoom, pos: BlockPos, kind: String) {
        load()
        val frame = RsaFrame.of(room) ?: return
        val local = frame.relative(Vec3.atCenterOf(pos)).let {
            Vec3(
                Math.round(it.x * 2) / 2.0,
                Math.round(it.y * 2) / 2.0,
                Math.round(it.z * 2) / 2.0
            )
        }
        val list = rooms.getOrPut(room.name) { mutableListOf() }
        val i = list.indexOfFirst { it.local.distanceToSqr(local) < 0.01 }
        if (i >= 0) {
            if (list[i].kind.isEmpty() && kind.isNotEmpty()) {
                list[i] = Secret(local, kind)
                dirty = true
            }
            return
        }
        list += Secret(local, kind)
        dirty = true
    }

    /** Writes the list if anything was added, at most every few seconds. */
    fun saveIfChanged() {
        if (!dirty || System.currentTimeMillis() - savedAt < 5000) return
        dirty = false
        savedAt = System.currentTimeMillis()
        runCatching {
            val root = JsonObject()
            rooms.toSortedMap().forEach { (room, list) ->
                root.add(
                    room,
                    JsonArray().apply {
                        list.sortedWith(compareBy({ it.local.y }, { it.local.x }, { it.local.z })).forEach { s ->
                            add(
                                JsonObject().apply {
                                    addProperty("x", s.local.x)
                                    addProperty("y", s.local.y)
                                    addProperty("z", s.local.z)
                                    addProperty("kind", s.kind)
                                }
                            )
                        }
                    }
                )
            }
            file.parentFile?.mkdirs()
            file.writeText(GsonBuilder().setPrettyPrinting().create().toJson(root))
        }.onFailure { logger.error("[RsaRoutes] could not save the secrets list", it) }
    }
}
