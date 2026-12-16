package quoi.utils

import com.google.gson.JsonParser
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    @TempDir lateinit var dir: File

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    private fun asset(name: String, digest: String) = """{"name": "$name", "browser_download_url": "https://example.com/$name", "digest": $digest}"""

    private val release = json(
        """{"tag_name": "v1.6.0-custom.3", "html_url": "https://example.com/release", "created_at": "2026-12-16T01:49:11Z", "assets": [
            ${asset("quoi-1.6.0+26.4-rc-1-custom.3.jar", "null")}, ${asset("quoi-1.6.0+26.2-custom.3.jar", "null")},
            ${asset("quoi-1.6.0+26.3-custom.3.jar", "\"sha256:abc\"")}, ${asset("quoi-1.6.0+26.4.jar", "null")}]}"""
    )

    @Test fun findsTheReleaseJarForThisMinecraftVersion() {
        val found = Updates.release(release, "26.3")
        assertEquals("v1.6.0-custom.3", found.name)
        assertEquals("https://example.com/release", found.page)
        assertEquals(1_797_385_751_000L, found.made)
        assertEquals(Updates.Jar("quoi-1.6.0+26.3-custom.3.jar", "https://example.com/quoi-1.6.0+26.3-custom.3.jar", "abc"), found.jar)
        assertEquals(Updates.Jar("quoi-1.6.0+26.4.jar", "https://example.com/quoi-1.6.0+26.4.jar", null), Updates.release(release, "26.4").jar)
        assertNull(Updates.release(release, "26.5").jar)
    }

    @Test fun readsTheLatestActionBuild() {
        val run = """{"head_sha": "f647a8f36abc", "html_url": "https://example.com/run", "head_commit": {"timestamp": "2026-12-16T02:49:11+01:00"}}"""
        assertEquals(Updates.Build("f647a8f", "https://example.com/run", 1_797_385_751_000L), Updates.action(json("""{"workflow_runs": [$run]}""")))
        assertNull(Updates.action(json("""{"workflow_runs": []}""")))
    }

    @Test fun onlyOffersNewerCommits() {
        assertTrue(BuildInfo.isOlder(1_000L, 2_000L))
        assertFalse(BuildInfo.isOlder(2_000L, 2_000L), "its own release")
        assertFalse(BuildInfo.isOlder(3_000L, 2_000L), "a build newer than the release")
        assertFalse(BuildInfo.isOlder(0L, 2_000L), "a jar that doesn't know its commit")
    }

    @Test fun knowsWhatItWasBuiltFrom() {
        assertTrue(BuildInfo.version.matches(Regex("\\d+(\\.\\d+)+\\+.+")), BuildInfo.version)
        assertEquals(BuildInfo.version, BuildInfo.version.substringBefore('+') + "+" + BuildInfo.minecraft)
    }

    @Test fun refusesADamagedDownload() {
        val sha = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824" // of "hello"
        Updates.checkSum(Updates.Jar("a.jar", "", sha.uppercase()), "hello".toByteArray())
        Updates.checkSum(Updates.Jar("a.jar", "", null), "anything".toByteArray())
        assertThrows<IllegalStateException> { Updates.checkSum(Updates.Jar("a.jar", "", sha), "hellO".toByteArray()) }
    }

    @Test @EnabledOnOs(OS.WINDOWS) fun swapsTheJarsOnceTheGameHasClosed() {
        val mods = dir.resolve("it's [26.3](1) mods").apply { mkdirs() }
        val old = mods.resolve("quoi-1.6.0+26.3-custom.3.jar").apply { writeText("old") }
        val other = mods.resolve("other.jar").apply { writeText("other") }
        val new = mods.resolve("quoi-1.6.0+26.3-custom.4.jar")
        val download = dir.resolve("quoi-update.jar").apply { writeText("new") }
        val game = ProcessBuilder("ping", "-n", "4", "127.0.0.1").redirectOutput(ProcessBuilder.Redirect.DISCARD).start() // open for 3 s

        val script = Updates.swapScript(game.pid(), download.toPath(), old.toPath(), new.toPath())
        val swap = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", script).redirectErrorStream(true).start()
        Thread.sleep(1_500)
        assertTrue(game.isAlive && old.isFile && !new.exists(), "nothing changes while the game is open")
        assertTrue(swap.waitFor(30, TimeUnit.SECONDS), "the swap is done soon after")

        assertEquals("", swap.inputReader().readText())
        assertEquals(setOf(new.name, other.name), mods.list()!!.toSet())
        assertEquals("new", new.readText())
        assertFalse(download.exists())
    }
}
