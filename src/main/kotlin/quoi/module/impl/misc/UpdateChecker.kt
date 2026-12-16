//~ desktop_platform
package quoi.module.impl.misc

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.util.Util
import quoi.QuoiMod.logger
import quoi.api.events.GameEvent
import quoi.api.events.core.on
import quoi.module.Module
import quoi.utils.BuildInfo
import quoi.utils.Updates
import quoi.utils.ui.notifications.Notifications
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.io.path.deleteIfExists

object UpdateChecker : Module(
    "Update Checker",
    area = null,
    desc = "Tells you when this build's GitHub has a newer release or Action build. Checks when the game starts and every hour.",
    toggled = true
) {
    private const val RELEASES = "Releases"
    private const val ACTIONS = "Action Builds"

    private val source by selector(
        "Update source", RELEASES, listOf(RELEASES, ACTIONS),
        "Releases is the latest published release. Action Builds is the latest successful build of the custom branch."
    )
    private val autoUpdate by switch(
        "Auto update",
        desc = "Downloads new releases in the background and installs them when you close the game. " +
            "Action builds are only announced: GitHub needs a login to download them."
    )
    private val checkNow by button("Check for updates", "Checks the source selected above right away.") {
        thread(isDaemon = true, name = "quoi update check") { check(manual = true) }
    }
    private val openPage by button("Open latest build/release", "Opens the latest release or Action build in your browser.") {
        val fallback = if (source.selected == RELEASES) Updates.RELEASES_PAGE else Updates.ACTIONS_PAGE
        Util.getPlatform().openUri(URI(pages[source.selected] ?: fallback))
    }

    /** A downloaded release, to put in this jar's place when the game closes. */
    private class Ready(val version: String, val download: Path, val current: Path, val target: Path)

    @Volatile
    private var ready: Ready? = null

    /** The page of the newest one found, for each source. */
    private val pages = ConcurrentHashMap<String, String>()

    init {
        on<GameEvent.Load> {
            thread(isDaemon = true, name = "quoi update checker") {
                Thread.sleep(FIRST_CHECK)
                while (true) {
                    if (enabled) check()
                    Thread.sleep(CHECK_EVERY)
                }
            }
        }
        on<GameEvent.Unload> {
            val update = ready?.takeIf { autoUpdate && source.selected == RELEASES } ?: return@on
            logger.info("Installing quoi ${update.version} as ${update.target}")
            runCatching { Updates.install(update.download, update.current, update.target) }
                .onFailure { logger.error("Couldn't install quoi ${update.version}", it) }
        }
    }

    private fun check(manual: Boolean = false) {
        @Suppress("TooGenericExceptionCaught")
        try {
            if (source.selected == RELEASES) checkReleases(manual) else checkActions(manual)
        } catch (e: Exception) {
            logger.warn("Couldn't check for updates", e)
            if (manual) Notifications.error(name, "Couldn't check for updates. The log says why.")
        }
    }

    private fun checkReleases(manual: Boolean) {
        val release = Updates.latestRelease()
        pages[RELEASES] = release.page
        if (!BuildInfo.isOlderThan(release)) {
            if (manual) Notifications.success(name, "You're up to date (${BuildInfo.version}).")
            return
        }
        if (autoUpdate && download(release)) {
            Notifications.success(name, "Downloaded quoi ${release.name}. It's installed when you close the game.", SHOWN_FOR)
        } else {
            Notifications.info(name, "quoi ${release.name} is out. You're on an older build (${BuildInfo.version}).", SHOWN_FOR)
        }
    }

    private fun checkActions(manual: Boolean) {
        val build = Updates.latestAction()
        build?.let { pages[ACTIONS] = it.page }
        if (build == null || !BuildInfo.isOlderThan(build)) {
            if (manual) Notifications.success(name, if (build == null) "There are no Action builds yet." else "You're on the latest Action build.")
            return
        }
        Notifications.info(name, "There's a newer Action build (${build.name}). \"Open latest build/release\" takes you to it.", SHOWN_FOR)
    }

    /** Gets [release]'s jar ready to install. False if that isn't possible. */
    private fun download(release: Updates.Build): Boolean {
        if (FabricLoader.getInstance().isDevelopmentEnvironment) return false
        if (ready?.version == release.name) return true
        @Suppress("TooGenericExceptionCaught")
        return try {
            val current = checkNotNull(BuildInfo.jar) { "quoi isn't running from a jar" }
            val jar = checkNotNull(release.jar) { "${release.name} has no jar for Minecraft ${BuildInfo.minecraft}" }
            val download = Updates.download(jar)
            ready?.download?.deleteIfExists()
            ready = Ready(release.name, download, current, current.resolveSibling(jar.name))
            true
        } catch (e: Exception) {
            logger.error("Couldn't download quoi ${release.name}", e)
            false
        }
    }

    private const val FIRST_CHECK = 5_000L
    private const val CHECK_EVERY = 60 * 60_000L
    private const val SHOWN_FOR = 6_000L
}
