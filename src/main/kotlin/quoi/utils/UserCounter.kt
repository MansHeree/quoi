package quoi.utils

import net.fabricmc.loader.api.FabricLoader
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.config.configPath
import quoi.utils.ChatUtils.modMessage
import kotlin.concurrent.thread

/** Counts everyone who plays with this build, online and in total (/quoi users). It's always on; the README says what it sends. */
@Init
object UserCounter {
    private val link = UserCounterLink("quoi", configPath.resolve("user_counter_id.txt"), player = { mc.user.name })

    init {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment) link.start()
    }

    /** Says in chat who's online and how many have ever used this build. */
    fun show() = thread(isDaemon = true, name = "quoi users") {
        @Suppress("TooGenericExceptionCaught")
        val message = try {
            link.counts()?.let { "&a${it.online}&7 online now, &b${it.total}&7 users in total." }
                ?: "&eThe user counter isn't set up yet."
        } catch (e: Exception) {
            logger.warn("Couldn't reach the user counter.", e)
            "&cCouldn't reach the user counter."
        }
        mc.execute { modMessage(message) }
    }
}
