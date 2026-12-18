package quoi.utils

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.time.OffsetDateTime
import java.util.HexFormat
import java.util.Properties
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteIfExists
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.writeBytes

/** What this jar was built from. */
object BuildInfo {
    private val info = Properties().also { info ->
        BuildInfo::class.java.getResourceAsStream("/META-INF/quoi/build-info.properties")?.use(info::load)
    }

    /** Like 1.6.0+26.3: the mod's version and the Minecraft version it's for. */
    val version: String = info.getProperty("version", "unknown")
    val minecraft get() = version.substringAfter('+')

    /** When the commit this jar was built from was made (ms); 0 if the build couldn't tell. */
    val commitTime: Long = info.getProperty("commit_time")?.toLongOrNull() ?: 0L

    /** This jar, or null when the game runs from loose classes (development). */
    val jar: Path?
        get() = FabricLoader.getInstance().getModContainer("quoi").orElse(null)
            ?.origin?.paths?.singleOrNull()?.takeIf { it.isRegularFile() && it.extension == "jar" }

    /** Whether [build] is of a newer commit than this jar. Never when this jar doesn't know its own. */
    fun isOlderThan(build: Updates.Build) = isOlder(commitTime, build.made)

    internal fun isOlder(commitTime: Long, other: Long) = commitTime > 0L && other > commitTime
}

/** Finds this build's newest release or Action build on GitHub, and can put a release's jar in this one's place. */
object Updates {
    private const val REPO = "MansHeree/quoi"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"
    const val ACTIONS_PAGE = "https://github.com/$REPO/actions/workflows/custom-build.yml?query=branch%3Acustom"

    /** A release or Action build. [made] is when its commit was made (ms): GitHub dates a release by its commit too. */
    data class Build(val name: String, val page: String, val made: Long, val jar: Jar? = null)
    data class Jar(val name: String, val url: String, val sha256: String?)

    private val http by lazy {
        HttpClient.newBuilder().connectTimeout(
            Duration.ofSeconds(15)
        ).followRedirects(HttpClient.Redirect.NORMAL).build()
    }

    /** The latest published release, with its jar for this Minecraft version. */
    fun latestRelease() = release(json("https://api.github.com/repos/$REPO/releases/latest"), BuildInfo.minecraft)

    /** The latest successful build of the custom branch, if there is one. (GitHub needs a login to download those.) */
    fun latestAction() = action(
        json(
            "https://api.github.com/repos/$REPO/actions/workflows/custom-build.yml/runs?branch=custom&status=success&per_page=1"
        )
    )

    internal fun release(json: JsonObject, minecraft: String): Build {
        // like quoi-1.6.0+26.3-custom.3.jar
        val fits = Regex(".*\\+${Regex.escape(minecraft)}(-custom(\\.\\d+)?)?\\.jar")
        val jar = json["assets"].asJsonArray.map { it.asJsonObject }.firstOrNull { it["name"].asString.matches(fits) }
        return Build(
            json["tag_name"].asString,
            json["html_url"].asString,
            time(json["created_at"].asString),
            jar?.let {
                Jar(
                    it["name"].asString,
                    it["browser_download_url"].asString,
                    it.text("digest")?.removePrefix("sha256:")
                )
            }
        )
    }

    internal fun action(json: JsonObject): Build? = json["workflow_runs"].asJsonArray.firstOrNull()?.asJsonObject?.let {
        Build(
            it["head_sha"].asString.take(7),
            it["html_url"].asString,
            time(it["head_commit"].asJsonObject["timestamp"].asString)
        )
    }

    /** Downloads [jar] to a temporary file and checks it against GitHub's checksum. */
    fun download(jar: Jar): Path {
        val bytes = get(jar.url, Duration.ofMinutes(5), HttpResponse.BodyHandlers.ofByteArray())
        checkSum(jar, bytes)
        return Files.createTempFile("quoi-update-", ".jar").apply { writeBytes(bytes) }
    }

    internal fun checkSum(jar: Jar, bytes: ByteArray) {
        val expected = jar.sha256 ?: return
        val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        check(actual.equals(expected, true)) { "Checksum mismatch for ${jar.name}: expected $expected, got $actual" }
    }

    /**
     * Puts [download] next to [current] as [target] and removes [current]. Windows keeps the jars of a running game locked, so
     * there a hidden script does it once the game has closed. If the old jar can't be removed, it stays and nothing changes.
     */
    fun install(download: Path, current: Path, target: Path) {
        if (System.getProperty("os.name").startsWith("Windows")) {
            val script = swapScript(ProcessHandle.current().pid(), download, current, target)
            ProcessBuilder(
                "powershell",
                "-NoProfile",
                "-NonInteractive",
                "-WindowStyle",
                "Hidden",
                "-Command",
                script
            ).start()
            return
        }
        val new = target.resolveSibling("${target.name}.new")
        Files.move(download, new, StandardCopyOption.REPLACE_EXISTING)
        current.deleteIfExists()
        Files.move(new, target, StandardCopyOption.REPLACE_EXISTING)
    }

    /** (No double quotes in here: they don't survive the way to PowerShell.) */
    internal fun swapScript(game: Long, download: Path, current: Path, target: Path): String {
        fun quote(path: Path) = "'${path.absolutePathString().replace("'", "''")}'"
        val old = quote(current)
        val new = quote(target.resolveSibling("${target.name}.new"))
        return listOf(
            "\$ErrorActionPreference = 'Stop'",
            "Wait-Process -Id $game -ErrorAction SilentlyContinue",
            "Move-Item -LiteralPath ${quote(download)} -Destination $new -Force",
            "for (\$i = 0; \$i -lt 40 -and (Test-Path -LiteralPath $old); \$i++) " +
                "{ Remove-Item -LiteralPath $old -Force -ErrorAction SilentlyContinue; Start-Sleep -Milliseconds 250 }",
            "if (Test-Path -LiteralPath $old) { Remove-Item -LiteralPath $new -Force } " +
                "else { Move-Item -LiteralPath $new -Destination ${quote(target)} -Force }",
        ).joinToString("; ")
    }

    private fun time(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private fun JsonObject.text(key: String) = get(key)?.takeUnless { it.isJsonNull }?.asString

    private fun json(url: String) =
        JsonParser.parseString(get(url, Duration.ofSeconds(30), HttpResponse.BodyHandlers.ofString())).asJsonObject

    private fun <T> get(url: String, timeout: Duration, body: HttpResponse.BodyHandler<T>): T {
        val response = http.send(HttpRequest.newBuilder(URI(url)).timeout(timeout).build(), body)
        check(response.statusCode() == 200) { "HTTP ${response.statusCode()} from $url" }
        return response.body()
    }
}
