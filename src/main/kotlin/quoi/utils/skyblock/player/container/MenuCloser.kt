package quoi.utils.skyblock.player.container

import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.world.inventory.AbstractContainerMenu
import quoi.annotations.Init
import quoi.api.events.TickEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.on
import quoi.utils.Shortcuts

/**
 * quoi's automatic closes go out a tick late: never in the tick a menu opened or was clicked in, as no hand closes one
 * that fast. Each close is dropped if by then that menu isn't the open one any more (the server closed it, or another
 * one opened).
 */
@Init
object MenuCloser : EventListener, Shortcuts {
    private class Pending(val menu: AbstractContainerMenu?, val containerId: Int, var ticks: Int, val world: Any?)

    private val pending = mutableListOf<Pending>()

    init {
        on<TickEvent.Start> {
            if (pending.isEmpty()) return@on
            val due = pending.filter { --it.ticks <= 0 }
            pending.removeAll(due)
            for (p in due) close(p)
        }
        on<WorldEvent.Change> { pending.clear() }
    }

    /** Closes [menu] [ticks] ticks from now (1: the next tick), if it's still the open one. */
    fun closeLater(menu: AbstractContainerMenu, ticks: Int = 1) {
        if (pending.any { it.menu === menu }) return
        pending += Pending(menu, menu.containerId, ticks.coerceAtLeast(1), mc.level)
    }

    /**
     * Closes the container [containerId] the server opened and the client never showed (its open was cancelled) [ticks]
     * ticks from now, if no other container has opened since and the server hasn't closed it.
     */
    fun closeIdLater(containerId: Int, ticks: Int = 1) {
        if (pending.any { it.menu == null && it.containerId == containerId }) return
        pending += Pending(null, containerId, ticks.coerceAtLeast(1), mc.level)
    }

    private fun close(p: Pending) {
        val player = mc.player ?: return
        if (mc.level !== p.world) return
        if (p.menu != null) {
            if (player.containerMenu === p.menu) player.closeContainer()
            return
        }
        if (ContainerUtils.containerId != p.containerId || player.containerMenu.containerId == p.containerId) return
        mc.connection?.send(ServerboundContainerClosePacket(p.containerId))
    }
}
