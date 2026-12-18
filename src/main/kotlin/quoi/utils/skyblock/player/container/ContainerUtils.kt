package quoi.utils.skyblock.player.container

import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import quoi.QuoiMod.logger
import quoi.annotations.Init
import quoi.annotations.Internal
import quoi.api.ServerInfo
import quoi.api.events.ContainerEvent
import quoi.api.events.PacketEvent
import quoi.api.events.TickEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.mixins.accessors.AbstractContainerScreenAccessor
import quoi.utils.Shortcuts
import quoi.utils.skyblock.player.container.task.ContainerAction
import quoi.utils.skyblock.player.container.task.ContainerManager
import quoi.utils.skyblock.player.container.task.ContainerTask

@Init
@OptIn(Internal::class)
object ContainerUtils : EventListener, Shortcuts {
    private data class ContainerCatch(val owner: ContainerTask, val name: Regex, var ticksRemaining: Int)

    private val catches = mutableListOf<ContainerCatch>()

    var containerId = 0
        private set

    var lastStateId = 0
        private set

    var containerServerSide = false
        private set

    /** Whether [containerId]'s menu opened on the client (shown, or a silent one of quoi's), not just on the server. */
    private var openOnClient = false

    private var lastClickContainer = -1
    private var lastClickAt = 0L

    /**
     * Until when (System.currentTimeMillis) the server may still reopen a container that was clicked in and then closed
     * before the server answered the click (a loadout or wardrobe click reopens its menu a round trip later): 0 for
     * none. The next open ends it.
     */
    var reopenPossibleUntil = 0L
        private set

    val reopenPossible: Boolean get() = System.currentTimeMillis() < reopenPossibleUntil

    class OpenContainer(val title: String, val menu: AbstractContainerMenu, val revision: Long) {
        var itemsLoaded = false
            internal set
    }

    var current: OpenContainer? = null
        private set
    var revision = 0L
        private set

    init {
        on<PacketEvent.Received>(Priority.HIGHEST + 1) {
            when (packet) {
                is ClientboundOpenScreenPacket -> {
                    containerId = packet.containerId
                    lastStateId = 0
                    containerServerSide = false
                    openOnClient = false
                    reopenPossibleUntil = 0L
                }
                is ClientboundContainerClosePacket -> {
                    if (packet.containerId != containerId) {
                        // the game still closes the open menu, whichever container a close names (syncWithClient follows it)
                        if (containerId !=
                            0
                        ) logger.info(
                            "[Containers] the server closed {} while {} is open",
                            packet.containerId,
                            containerId
                        )
                        return@on
                    }
                    forget()
                }
                is ClientboundContainerSetSlotPacket -> {
                    if (packet.containerId == containerId) lastStateId = packet.stateId
                }

                is ClientboundContainerSetContentPacket -> {
                    if (packet.containerId == containerId) lastStateId = packet.stateId
                }
            }
        }
        on<PacketEvent.Received, ClientboundOpenScreenPacket>(Priority.LOWEST - 1, acceptCancelled = true) {
            // close caught reopens before creating a silent menu
            if (takeCatch(packet.title.string)) {
                cancel()
                MenuCloser.closeIdLater(packet.containerId)
                return@on
            }
            val owner = ContainerManager.activeTask?.takeIf { task ->
                task.settings.silent && task.actions.any {
                    it is ContainerAction.AwaitContainer && it.containerName.containsMatchIn(packet.title.string)
                }
            }
            if (owner != null) cancel()
            if (cancelled) {
                val connection = mc.connection ?: return@on
                val level = mc.level
                val openMenu = openMenu@{
                    val player = mc.player ?: return@openMenu
                    if (mc.connection !== connection || mc.level !== level) return@openMenu
                    // a catch may have been registered while this open was queued
                    if (owner != null && takeCatch(packet.title.string, owner)) {
                        MenuCloser.closeIdLater(packet.containerId)
                        return@openMenu
                    }
                    // task was cancelled while the open packet was queued
                    if (owner != null &&
                        (owner.cancellationRequested || owner.completed || ContainerManager.activeTask !== owner)
                    ) {
                        MenuCloser.closeIdLater(packet.containerId)
                        return@openMenu
                    }
                    containerServerSide = true
                    player.containerMenu = packet.type.create(packet.containerId, player.inventory)
                    if (packet.containerId == containerId) openOnClient = true
                    if (owner != null) owner.ownedMenu = player.containerMenu
                    opened(packet, player.containerMenu)
                }
                // Packet events now run while the client thread drains the packet queue, and the container's
                // contents are usually already queued behind this packet. Re-queueing the open would let the
                // contents arrive before the menu exists (they get dropped), so open it right away.
                if (mc.isSameThread) openMenu()
                // 26.1 handles queued packets before mc.execute tasks, so the menu must use the packet queue too
                else mc.packetProcessor().scheduleIfPossible(
                    connection,
                    object : Packet<ClientGamePacketListener> {
                        override fun type() = packet.type()
                        override fun handle(listener: ClientGamePacketListener) = openMenu()
                    }
                )
            }
        }
        on<PacketEvent.ReceivedPost>(Priority.LOWEST) {
            when (val p = packet) {
                is ClientboundOpenScreenPacket -> mc.player?.containerMenu?.let { menu ->
                    if (menu.containerId != p.containerId) return@let
                    if (p.containerId == containerId) openOnClient = true
                    opened(p, menu)
                }

                is ClientboundContainerSetContentPacket -> loaded(p.containerId)
                is ClientboundContainerSetSlotPacket -> {
                    val container = current ?: return@on
                    // servers that send slots individually finish with the last container slot
                    val lastMenuSlot = container.menu.slots.indexOfLast { it.container !== mc.player?.inventory }
                    if (p.slot == lastMenuSlot) loaded(p.containerId)
                }

                is ClientboundContainerClosePacket -> {
                    if (current?.menu?.containerId == p.containerId) current = null
                    syncWithClient()
                }
            }
        }
        on<PacketEvent.Sent, ServerboundContainerClickPacket>(Priority.HIGHEST + 1) {
            lastClickContainer = packet.containerId()
            lastClickAt = System.currentTimeMillis()
        }
        on<PacketEvent.Sent, ServerboundContainerClosePacket>(Priority.HIGHEST + 1) {
            if (current?.menu?.containerId == packet.containerId) current = null
            // closed before the server answered a click in it: its reopen may still be on the way (your own inventory's
            // never reopens)
            if (packet.containerId != 0 && packet.containerId == lastClickContainer) {
                val until = lastClickAt + reopenWaitMs()
                if (until > System.currentTimeMillis()) reopenPossibleUntil = until
            }
            if (packet.containerId != containerId) return@on
            forget()
        }
        on<TickEvent.Start>(Priority.HIGHEST) { syncWithClient() }
        on<TickEvent.Server> { catches.removeAll { --it.ticksRemaining <= 0 } }
        on<WorldEvent.Change> {
            catches.clear()
            forget()
            current = null
            lastClickContainer = -1
            reopenPossibleUntil = 0L
        }
    }

    /**
     * Lets go of the tracked container once its menu is gone from the client without a close quoi could match. The game
     * closes whatever menu is open on any close from the server, whichever container the close names, so a close naming
     * an older container closes a newer one too (after loadout swaps the tracked menu was left counted as open, holding
     * up every leap until the next menu came and went).
     */
    fun syncWithClient() {
        if (containerId == 0 || !openOnClient) return
        val player = mc.player ?: return
        if (player.containerMenu !== player.inventoryMenu) return
        logger.info(
            "[Containers] {} closed on the client without a close for it; no longer counted as open",
            containerId
        )
        if (current?.menu !== player.containerMenu) current = null
        forget()
    }

    private fun forget() {
        containerId = 0
        lastStateId = 0
        containerServerSide = false
        openOnClient = false
    }

    /** How long after a click the reopen it brings can still come: a round trip and a server tick, with room to spare. */
    private fun reopenWaitMs() = (ServerInfo.medianPing * 2 + 100).toLong().coerceIn(250L, 800L)

    /**
     * Registers a catch for [task], or closes a matching container that has already reopened
     */
    @Internal
    internal fun catchContainer(task: ContainerTask, name: Regex, timeout: Int) {
        if (timeout == 0) return
        val open = current
        if (open != null && open.revision > task.containerRevision && name.containsMatchIn(open.title) &&
            mc.player?.containerMenu === open.menu
        ) {
            MenuCloser.closeLater(open.menu)
            return
        }
        if (timeout > 0) catches.add(ContainerCatch(task, name, timeout))
    }

    /**
     * Removes catches for [task], or all catches if [task] is null
     */
    @Internal
    internal fun clearCatches(task: ContainerTask? = null) {
        if (task == null) catches.clear()
        else catches.removeAll { it.owner === task }
    }

    private fun takeCatch(title: String, owner: ContainerTask? = null): Boolean {
        val index = catches.indexOfFirst { (owner == null || it.owner === owner) && it.name.containsMatchIn(title) }
        if (index == -1) return false
        catches.removeAt(index)
        return true
    }

    private fun opened(packet: ClientboundOpenScreenPacket, menu: AbstractContainerMenu) {
        val container = OpenContainer(packet.title.string, menu, ++revision)
        current = container
        ContainerEvent.Open(container).post()
    }

    private fun loaded(id: Int) {
        val container = current ?: return
        if (container.menu.containerId != id || mc.player?.containerMenu !== container.menu) return
        container.itemsLoaded = true
        ContainerEvent.Items(container).post()
    }

    inline val MenuType<*>.containerSize: Int
        get() = when (this) {
            MenuType.GENERIC_9x1 -> 9
            MenuType.GENERIC_9x2 -> 18
            MenuType.GENERIC_9x3 -> 27
            MenuType.GENERIC_9x4 -> 36
            MenuType.GENERIC_9x5 -> 45
            MenuType.GENERIC_9x6 -> 54
            MenuType.GENERIC_3x3 -> 9
            MenuType.CRAFTER_3x3 -> 9
            MenuType.ANVIL -> 3
            MenuType.BEACON -> 1
            MenuType.FURNACE, MenuType.SMOKER, MenuType.BLAST_FURNACE -> 3
            MenuType.SHULKER_BOX -> 27
            else -> 54
        }

    val Screen.hoveredSlot: Slot?
        get() {
            if (this !is AbstractContainerScreen<*>) return null
            //? if >=26.4 {
            /*return (this as AbstractContainerScreenAccessor).`quoi$getSlotAtPos`()?.slot()
            *///?} else {
            val window = mc.window
            return (this as AbstractContainerScreenAccessor).`quoi$getSlotAtPos`(
                mc.mouseHandler.getScaledXPos(window),
                mc.mouseHandler.getScaledYPos(window)
            )
            //?}
        }

    fun LocalPlayer.clickSlot(
        slot: Int,
        containerId: Int = ContainerUtils.containerId,
        button: Int = 0,
        shift: Boolean = false
    ) {
        if (containerId == 0 || containerMenu.containerId != containerId || slot !in containerMenu.slots.indices) return

        val clickType = when {
            button == 2 -> ContainerInput.CLONE
            shift -> ContainerInput.QUICK_MOVE
            else -> ContainerInput.PICKUP
        }

        gameMode.handleContainerInput(containerId, slot, button, clickType, this)
    }
}
