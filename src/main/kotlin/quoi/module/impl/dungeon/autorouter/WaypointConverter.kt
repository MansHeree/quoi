package quoi.module.impl.dungeon.autorouter

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos

/**
 * Converts Odin-style dungeon waypoint exports (room name -> list of coloured boxes) into router routes.
 *
 * Conventions of the source routes:
 * - red box without a number: where the route starts
 * - purple / yellow box: a block to etherwarp onto
 * - green box: a secret (chest, lever, skull, button, or the spot an item/bat is)
 * - the leading number of a title is the order shared by all colours; words after it are hints
 *   (`item`, `bat`, `boom`, `breakwarp`/`mine`, `optional`)
 * - unnumbered boxes in a numbered room are alternatives/notes and are skipped, as are `n/m` sub-routes
 */
object WaypointConverter {
    private val orderRegex = Regex("""^\s*(\d+)(?!\s*/\s*\d)""")

    private data class Box(val pos: BlockPos, val rgb: String, val alpha: Int, val title: String, val order: Int?, val box: DoubleArray)

    fun convert(json: String): Map<String, RouterRoute> {
        val root = JsonParser.parseString(json).asJsonObject
        return root.entrySet().mapNotNull { (room, value) ->
            val boxes = value.asJsonArray.mapNotNull { parse(it) }
            convertRoom(boxes)?.let { room to it }
        }.toMap()
    }

    private fun parse(element: JsonElement): Box? {
        val obj = element as? JsonObject ?: return null
        val pos = obj.getAsJsonObject("blockPos") ?: return null
        val colour = obj.get("color")?.asString?.removePrefix("#")?.uppercase() ?: return null
        if (colour.length < 6) return null
        val title = obj.get("title")?.takeUnless { it.isJsonNull }?.asString?.trim().orEmpty()
        return Box(
            BlockPos(pos.get("x").asInt, pos.get("y").asInt, pos.get("z").asInt),
            colour.substring(0, 6),
            colour.substring(6).toIntOrNull(16) ?: 255,
            title,
            orderRegex.find(title)?.groupValues?.get(1)?.toIntOrNull(),
            obj.getAsJsonObject("aabb")?.let { a -> listOf("minX", "minY", "minZ", "maxX", "maxY", "maxZ").map { a.get(it)?.asDouble ?: 0.0 }.toDoubleArray() }
                ?: doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
        )
    }

    private fun convertRoom(boxes: List<Box>): RouterRoute? {
        val start = boxes.firstOrNull { it.rgb == "FF5555" && it.order == null && it.alpha > 0 }?.pos
        val numbered = boxes.filter { it.order != null }

        val ordered = if (numbered.isNotEmpty()) {
            numbered.groupBy { it.order!! }.toSortedMap().values.flatMap { same ->
                // "16 down" + "16 just tp": the yellow box is the plain-teleport alternative of the same step.
                val preferred = same.filter { it.rgb != "FFF255" }.ifEmpty { same }
                preferred.sortedBy { if (isSecret(it)) 1 else 0 }
            }
        } else {
            nearestNeighbour(boxes.filter { it.alpha > 0 && it.rgb != "FF5555" && it.rgb != "55A7CE" && (isSecret(it) || isWarp(it)) }, start)
        }

        val steps = ordered.mapNotNull { box ->
            val kind = when {
                isSecret(box) -> RouterStep.Kind.SECRET
                isWarp(box) || box.rgb == "FF5555" -> RouterStep.Kind.WARP
                else -> return@mapNotNull null
            }
            val words = box.title.lowercase()
            RouterStep(
                kind = kind,
                x = box.pos.x, y = box.pos.y, z = box.pos.z,
                order = box.order ?: 0,
                item = "item" in words,
                bat = "bat" in words,
                boom = "boom" in words,
                mine = "breakwarp" in words || "mine" in words || "stonk" in words,
                optional = "optional" in words || "optinal" in words,
                secret = if (kind == RouterStep.Kind.SECRET) secretType(box.box) else null,
                note = box.title.ifEmpty { null },
            )
        }
        if (steps.isEmpty()) return null
        return RouterRoute(start?.let { listOf(it.x, it.y, it.z) }, steps)
    }

    /** Odin draws the block's own outline, so its size tells chests, skulls and levers apart. */
    private fun secretType(b: DoubleArray): String {
        val width = minOf(b[3] - b[0], b[5] - b[2])
        val height = b[4] - b[1]
        return when {
            width > 0.95 && height > 0.95 -> "item"
            width > 0.8 && height in 0.8..0.95 -> "chest"
            width in 0.45..0.55 && height in 0.45..0.65 && b[1] < 0.05 -> "skull"
            else -> "lever"
        }
    }

    private fun isSecret(box: Box) = box.rgb == "55FF55" || box.rgb == "00FF00" || box.rgb == "00F7FF"
    private fun isWarp(box: Box) = box.rgb == "AA00AA" || box.rgb == "FFF255"

    private fun nearestNeighbour(boxes: List<Box>, start: BlockPos?): List<Box> {
        val left = boxes.toMutableList()
        val result = mutableListOf<Box>()
        var at = start ?: left.firstOrNull()?.pos ?: return emptyList()
        while (left.isNotEmpty()) {
            val next = left.minBy { it.pos.distSqr(at) }
            left.remove(next)
            result.add(next)
            at = next.pos
        }
        return result
    }
}
