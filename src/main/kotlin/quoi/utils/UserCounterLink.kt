package quoi.utils

import com.google.gson.JsonParser
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Lets this build's user counter (https://github.com/MansHeree/mod-users) know a game is open: a websocket that stays
 * open while the game and [wanted] are. It sends [mod], the [player]'s username and a random ID, made up once and kept in
 * [idFile], and nothing else.
 */
class UserCounterLink(
    private val mod: String,
    private val idFile: File,
    private val player: () -> String?,
    private val address: () -> String? = ::addressOnGitHub,
    private val startDelay: Long = 15_000L,
    private val wanted: () -> Boolean,
) {
    /** Who's connected right now, and everyone who ever was. */
    data class Counts(val online: Int, val total: Int)

    @Volatile private var running = false

    /** Connects (while [wanted]) on a thread of its own, and again whenever the connection drops. */
    fun start() {
        if (running) return
        running = true
        Thread(::run, "$mod user counter").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
    }

    /** The counter's numbers for [mod], or null while it has no address yet. Throws if it can't be reached. */
    fun counts(): Counts? {
        val base = address() ?: return null
        val mine = JsonParser.parseString(get("$base/stats")).asJsonObject.getAsJsonObject(mod)
        return Counts(mine["online"].asInt, mine["total"].asInt)
    }

    private fun run() {
        pause(startDelay) { true }
        var retry = RETRY
        while (running) {
            if (!wanted()) {
                Thread.sleep(1_000L)
                continue
            }
            // (no address, no network or a server that's down are all the same here: try again later)
            @Suppress("TooGenericExceptionCaught", "SwallowedException")
            val wasConnected = try {
                address()?.let(::hold) ?: false
            } catch (e: Exception) {
                false
            }
            retry = if (wasConnected) RETRY else minOf(retry * 2, RETRY_MAX)
            pause(retry) { wanted() }
        }
    }

    /** Waits [ms], but not past [stop] or [goOn] turning false. */
    private fun pause(ms: Long, goOn: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms)
        while (running && goOn() && System.nanoTime() < until) Thread.sleep(minOf(500L, ms))
    }

    /** Connects and stays connected until the connection drops or it's no longer [wanted]. */
    private fun hold(base: String): Boolean {
        val closed = CountDownLatch(1)
        val heard = AtomicLong(System.nanoTime())
        val listener = object : WebSocket.Listener {
            override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                heard.set(System.nanoTime())
                ws.request(1)
                return null
            }

            override fun onClose(ws: WebSocket, code: Int, reason: String): CompletionStage<*>? {
                closed.countDown()
                return null
            }

            override fun onError(ws: WebSocket, error: Throwable) = closed.countDown()
        }
        val uri = URI("${base.replaceFirst("http", "ws")}/ws?mod=$mod&id=${id()}")
        val builder = http.newWebSocketBuilder().connectTimeout(TIMEOUT)
        player()?.takeIf { it.matches(NAME) }?.let { builder.header("X-Player-Name", it) }
        val ws = builder.buildAsync(uri, listener).get(20, TimeUnit.SECONDS)
        try {
            var pinged = System.nanoTime()
            while (running && wanted()) {
                if (closed.await(1, TimeUnit.SECONDS)) return true
                val now = System.nanoTime()
                if (now - pinged > PING) {
                    ws.sendText("ping", true).get(10, TimeUnit.SECONDS)
                    pinged = now
                }
                if (now - heard.get() > PING * 2 + PING / 2) return true // no answers any more: connect again
            }
            runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "").get(5, TimeUnit.SECONDS) }
            return true
        } finally {
            ws.abort()
        }
    }

    internal fun id(): String {
        idFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.matches(ID) }?.let { return it }
        return UUID.randomUUID().toString().also {
            idFile.parentFile?.mkdirs()
            idFile.writeText(it)
        }
    }

    companion object {
        private const val ADDRESS = "https://raw.githubusercontent.com/MansHeree/mod-users/main/address.txt"
        private const val RETRY = 30_000L
        private const val RETRY_MAX = 15 * 60_000L
        private val PING = TimeUnit.SECONDS.toNanos(60)
        private val TIMEOUT = Duration.ofSeconds(15)
        private val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        private val NAME = Regex("\\w{1,16}")
        private val http by lazy { HttpClient.newBuilder().connectTimeout(TIMEOUT).build() }

        /** Where the counter is. Kept on GitHub, so it can move (or be switched off) without a new build. */
        fun addressOnGitHub() = addressIn(get(ADDRESS))

        internal fun addressIn(text: String) =
            text.lines().map { it.trim() }.firstOrNull { it.startsWith("https://") || it.startsWith("http://") }?.removeSuffix("/")

        private fun get(url: String): String {
            val response = http.send(HttpRequest.newBuilder(URI(url)).timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString())
            check(response.statusCode() == 200) { "HTTP ${response.statusCode()} from $url" }
            return response.body()
        }
    }
}
