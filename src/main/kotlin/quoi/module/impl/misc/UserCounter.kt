package quoi.module.impl.misc

import net.fabricmc.loader.api.FabricLoader
import quoi.QuoiMod.logger
import quoi.api.events.WorldEvent
import quoi.api.events.core.on
import quoi.config.configPath
import quoi.module.Module
import quoi.utils.ChatUtils.modMessage
import quoi.utils.Scheduler.scheduleTask
import quoi.utils.UserCounterLink
import kotlin.concurrent.thread

object UserCounter : Module(
    "User Counter",
    area = null,
    desc = "Counts you among this build's online and total users (/quoi users). While you play, your username and a " +
        "random ID are sent to the build's owner, who alone can see names. Off, nothing is sent and you aren't counted.",
    toggled = true
) {
    /** There once the notice below has been shown: nothing is sent before that. */
    private val told = configPath.resolve("user_counter_told.txt")

    private val link = UserCounterLink(
        "quoi", configPath.resolve("user_counter_id.txt"), player = { mc.user.name }
    ) { enabled && told.isFile }

    init {
        // (the link waits a little for the game to start, and looks at the switch itself)
        if (!FabricLoader.getInstance().isDevelopmentEnvironment) link.start()
        on<WorldEvent.Change> { if (!told.isFile) scheduleTask(TELL_AFTER) { tell() } }
    }

    private fun tell() {
        if (!enabled || told.isFile || mc.player == null) return
        modMessage(
            "&eThis build counts its users. While you play, your username is sent to its owner, who alone can see it. " +
                "To turn that off: &f/quoi&e, then Misc, then User Counter."
        )
        runCatching { told.writeText("The User Counter notice has been shown.\n") }
            .onFailure { logger.warn("Couldn't save that the User Counter notice was shown.", it) }
    }

    /** Says in chat who's online and how many have ever used this build. */
    fun show() = thread(isDaemon = true, name = "quoi users") {
        @Suppress("TooGenericExceptionCaught")
        val message = try {
            link.counts()?.let { "&a${it.online}&7 online now, &b${it.total}&7 users in total." } ?: "&eThe user counter isn't set up yet."
        } catch (e: Exception) {
            logger.warn("Couldn't reach the user counter.", e)
            "&cCouldn't reach the user counter."
        }
        mc.execute { modMessage(message) }
    }

    /** Ticks after joining a world: past the server's own join messages. */
    private const val TELL_AFTER = 100
}
