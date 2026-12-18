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
 * Crypt blocks: the Dungeonbreaker can't take them (a real server never breaks them; a practice server puts them back),
 * only a superboom opens them. Where they are in each room, in RSA's room coordinates (block middles): the list that
 * ships with the mod (every block the practice server put back in the test runs), plus any this client meets that won't
 * stay mined ([record]), saved. A crypt block in the way is boomed straight away, never mined first.
 */
object RsaCrypts {
    private val file = File(configPath, "rsa_crypts.json")
    private val rooms = HashMap<String, MutableList<Vec3>>()
    private var loaded = false
    private var dirty = false
    private var savedAt = 0L

    private fun load() {
        if (loaded) return
        loaded = true
        fun read(text: String) = runCatching {
            JsonParser.parseString(text).asJsonObject.entrySet().forEach { (room, blocks) ->
                val list = rooms.getOrPut(room) { mutableListOf() }
                blocks.asJsonArray.forEach { e ->
                    val o = e.asJsonObject
                    val v = Vec3(o["x"].asDouble, o["y"].asDouble, o["z"].asDouble)
                    if (list.none { it.distanceToSqr(v) < 0.01 }) list += v
                }
            }
        }.onFailure { logger.error("[RsaRoutes] could not read a crypt list", it) }
        RsaCrypts::class.java.getResourceAsStream("/assets/quoi/rsa_crypts.json")?.use {
            read(it.readBytes().decodeToString())
        }
        if (file.isFile) read(file.readText())
    }

    /** The known crypt blocks of [room], where they are in this copy of it. Empty until the room's turn is known. */
    fun of(room: OdonRoom): Set<BlockPos> {
        load()
        val frame = RsaFrame.of(room) ?: return emptySet()
        return rooms[room.name].orEmpty().map { BlockPos.containing(frame.real(it)) }.toSet()
    }

    /** A block at [pos] in [room] that the breaker couldn't take: kept if it's new (saved by [saveIfChanged]). */
    fun record(room: OdonRoom, pos: BlockPos) {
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
        if (list.any { it.distanceToSqr(local) < 0.01 }) return
        list += local
        dirty = true
        saveIfChanged()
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
                        list.sortedWith(compareBy({ it.y }, { it.x }, { it.z })).forEach { v ->
                            add(
                                JsonObject().apply {
                                    addProperty("x", v.x)
                                    addProperty("y", v.y)
                                    addProperty("z", v.z)
                                }
                            )
                        }
                    }
                )
            }
            file.parentFile?.mkdirs()
            file.writeText(GsonBuilder().setPrettyPrinting().create().toJson(root))
        }.onFailure { logger.error("[RsaRoutes] could not save the crypt list", it) }
    }
}
