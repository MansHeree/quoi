package quoi.module.impl.floor7.p3sim

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** The few things every part of the P3 sim leans on: the game, its log, guarded handlers and its own chat lines. */
object SimCore {
    val INSTANCE get() = this
    val mc: Minecraft get() = Minecraft.getInstance()
    val logger: Logger = LoggerFactory.getLogger("quoi-p3sim")

    /** Whether the menu shows what isn't finished yet (a full run, the GUI). */
    const val BETA = false

    /** What every line the sim says in chat starts with. */
    const val PREFIX = "§8[§bP3 Sim§8] "

    /** A handler that must not take the rest of the game down with it when it throws. */
    inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            logger.error("[p3sim] $what failed", t)
        }
    }

    fun chat(msg: String) = mc.schedule { mc.gui.hud.chat.addClientSystemMessage(Component.literal(msg)) }
    fun chat(msg: Component) = mc.schedule { mc.gui.hud.chat.addClientSystemMessage(msg) }

    /** A line from the sim, with its [PREFIX]. */
    fun msg(text: String) = chat(PREFIX + text)
    fun msg(text: Component) = chat(Component.literal(PREFIX).append(text))
}
