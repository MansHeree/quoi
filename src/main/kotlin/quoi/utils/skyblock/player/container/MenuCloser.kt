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
 * quoi's automatic closes go out a tick late: at the first client tick at least a whole tick after the click or open
 * (the next tick alone can start a moment after a click, landing in the same server tick), as no hand closes a menu
 * that fast. Each close is dropped if by then that menu isn't the open one any more (the server closed it, or another
 * one opened).
 */
@Init
object MenuCloser : EventListener, Shortcuts {
    private class Pending(val menu: AbstractContainerMenu?, val containerId: Int, val dueAt: Long, val world: Any?)

    /** A tick of real time (a little under 50 ms, as client ticks drift): how long after a click or open a close waits. */
    const val TICK_NANOS = 45_000_000L

    private val pending = mutableListOf<Pending>()

    init {
        on<TickEvent.Start> {
            if (pending.isEmpty()) return@on
            val now = System.nanoTime()
            val due = pending.filter { now - it.dueAt >= 0 }
            pending.removeAll(due)
            for (p in due) close(p)
        }
        on<WorldEvent.Change> { pending.clear() }
    }

    /** Closes [menu] at least [ticks] ticks of real time from now, if it's still the open one. */
    fun closeLater(menu: AbstractContainerMenu, ticks: Int = 1) {
        if (pending.any { it.menu === menu }) return
        pending += Pending(menu, menu.containerId, System.nanoTime() + ticks.coerceAtLeast(1) * TICK_NANOS, mc.level)
    }

    /**
     * Closes the container [containerId] the server opened and the client never showed (its open was cancelled) at
     * least [ticks] ticks of real time from now, if no other container has opened since and the server hasn't closed it.
     */
    fun closeIdLater(containerId: Int, ticks: Int = 1) {
        if (pending.any { it.menu == null && it.containerId == containerId }) return
        pending += Pending(null, containerId, System.nanoTime() + ticks.coerceAtLeast(1) * TICK_NANOS, mc.level)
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
