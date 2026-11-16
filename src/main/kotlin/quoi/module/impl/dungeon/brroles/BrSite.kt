package quoi.module.impl.dungeon.brroles

import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.config.configPath
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.concurrent.thread

/**
 * The site's two documents (undonecoffee.com/brroles, where its owner edits them; the mod only reads them): the boxes and
 * the roles. Each is fetched in the background and handed over on the client thread, and kept in quoi's config folder
 * for when the site can't be reached.
 *
 * Ported from adm (github.com/undonecoffee/adm, waypoints/BoxSync.kt).
 */
internal object BrSite {
    enum class Doc(val url: String, val file: String) {
        Boxes("https://undonecoffee.com/adr/api/brboxes", "boxes.json"),
        Roles("https://undonecoffee.com/adr/api/brroles", "roles.json"),
    }

    private val dir get() = File(configPath, "brroles")
    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build() }

    /** Fetches [doc]; [done] gets its body on the client thread (and [failed], if given, gets why it couldn't). */
    fun fetch(doc: Doc, failed: (String) -> Unit = {}, done: (String) -> Unit) {
        thread(isDaemon = true, name = "quoi-brroles-${doc.name.lowercase()}") {
            val result = runCatching {
                val request = HttpRequest.newBuilder(URI.create(doc.url)).timeout(Duration.ofSeconds(20)).GET().build()
                val response = http.send(request, HttpResponse.BodyHandlers.ofString())
                if (response.statusCode() != 200) error("HTTP ${response.statusCode()}")
                response.body()
            }
            result.onSuccess { body ->
                logger.info("[BR Roles] fetched {}: {} chars", doc.name, body.length)
                mc.execute { done(body) }
            }.onFailure {
                logger.warn("[BR Roles] couldn't fetch {}: {}", doc.name, it.message)
                mc.execute { failed(it.message ?: it.javaClass.simpleName) }
            }
        }
    }

    /** The copy kept from the last fetch that worked, if any. */
    fun cached(doc: Doc): String? = runCatching { File(dir, doc.file).takeIf { it.isFile }?.readText() }.getOrNull()

    fun keep(doc: Doc, body: String) {
        runCatching {
            dir.mkdirs()
            File(dir, doc.file).writeText(body)
        }.onFailure { logger.warn("[BR Roles] couldn't save {}: {}", doc.name, it.message) }
    }
}
