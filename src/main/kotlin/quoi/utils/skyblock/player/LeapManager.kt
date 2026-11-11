package quoi.utils.skyblock.player

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.events.ChatEvent
import quoi.api.events.PacketEvent
import quoi.api.events.TickEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.Keyboard
import quoi.api.skyblock.dungeon.Dungeon.dungeonTeammatesNoSelf
import quoi.api.skyblock.dungeon.Dungeon.getMageCooldownMultiplier
import quoi.api.skyblock.dungeon.Dungeon.inDungeons
import quoi.api.skyblock.dungeon.enums.DungeonClass
import quoi.api.skyblock.dungeon.enums.DungeonPlayer
import quoi.utils.ChatUtils.modMessage
import quoi.utils.StringUtils.toFixed
import quoi.utils.skyblock.player.container.CONTAINER_MENU
import quoi.utils.skyblock.player.container.ContainerUtils
import quoi.utils.skyblock.player.container.IContainerSettings
import quoi.utils.skyblock.player.container.task.*

// TODO: redo?
@Init
object LeapManager : EventListener {
    // A use Hypixel refuses (the leap still on cooldown there) opens no menu at all, so rather than one long wait the
    // leap is used again when a menu hasn't come back within a round trip or so, up to 60 ticks in all.
    private const val MENU_TIMEOUT_TICKS = 12
    private const val MENU_TRIES = 5
    private const val MENU_TIMEOUT_MESSAGE = "Spirit Leap menu did not open in time. Try again."
    // (quoi counts the cooldown from the click, Hypixel from when the click reaches it: a little on top keeps them apart)
    private const val COOLDOWN_MARGIN_TICKS = 2
    // a leap asked for this close to the end of the cooldown waits for it instead of failing
    private const val COOLDOWN_QUEUE_TICKS = 20

    private data class LeapRequest(
        val target: DungeonPlayer,
        val settings: IContainerSettings,
        val swapBack: Boolean,
        val menuRetries: Int = 0,
        val timing: LeapTiming = LeapTiming(),
    )

    /** When each step of a leap happened, in ms after it was asked for (a retry keeps the first ask's). */
    private class LeapTiming {
        private val askedAt = System.nanoTime()
        var started = -1L
        var used = -1L
        var menu = -1L
        var loaded = -1L
        var clicked = -1L
        fun now() = (System.nanoTime() - askedAt) / 1_000_000
    }

    private var activeLeap: LeapRequest? = null
    // (a leap whose target was clicked, until its teleport comes in)
    @Volatile private var teleportWatch: LeapRequest? = null
    private var pendingLeap: LeapRequest? = null
    private var task: ContainerTask? = null
    private var useInputSuppressed = false

    var lastLeap = 0L
        private set

    var leapCD = 0.0
        private set

    private val inProgress: Boolean
        get() = activeLeap != null

    val isBusy: Boolean
        get() = activeLeap != null || pendingLeap != null

    fun cancelPendingLeap() {
        pendingLeap = null
        task?.cancel()
        resetActiveLeap()
    }

    init {
        on<ChatEvent.Packet> {
            // only these two messages mean the leap failed; any other chat during a leap must not cancel it
            if (unformatted != "You cannot use this in a solo dungeon!" &&
                unformatted != "There are no other players to teleport to!"
            ) return@on

            if (!inProgress) return@on
            modMessage("&cFailed to leap! You're in a solo dungeon!")
            task?.cancel() ?: resetActiveLeap()
        }

        on<WorldEvent.Change> {
            pendingLeap = null
            teleportWatch = null
            task?.cancel()
            resetActiveLeap()
        }

        on<PacketEvent.Received, ClientboundOpenScreenPacket> {
            val timing = activeLeap?.timing ?: return@on
            if (timing.menu < 0 && packet.title.string.contains("Spirit Leap")) timing.menu = timing.now()
        }

        on<PacketEvent.Received, ClientboundPlayerPositionPacket> {
            val leap = teleportWatch ?: return@on
            teleportWatch = null
            logTiming(leap, "teleported +${leap.timing.now()}ms")
        }

        on<TickEvent.End> {
            val leap = teleportWatch ?: return@on
            if (leap.timing.now() - leap.timing.clicked < 3000) return@on
            teleportWatch = null
            logTiming(leap, "no teleport within 3 s of the click")
        }

        on<TickEvent.Start>(Priority.HIGHEST) {
            if (useInputSuppressed) suppressUseInput()
        }

        on<TickEvent.Start>(Priority.LOWEST) {
            val pending = pendingLeap ?: return@on
            if (mc.screen != null || ContainerUtils.containerId != 0 || ContainerManager.activeTask != null) return@on

            when (doLeap(pending)) {
                LeapStartResult.Started,
                LeapStartResult.Rejected -> if (pendingLeap === pending) {
                    pendingLeap = null
                }
                LeapStartResult.Retry -> Unit
            }
        }

        on<TickEvent.Server> {
            if (leapCD > 0) leapCD -= 1
        }
    }

    fun leap(
        name: String,
        settings: IContainerSettings = CONTAINER_MENU,
        swapBack: Boolean = false,
    ) {
        check(mc.isSameThread) { "Leap requests must be submitted on the client thread" }
        if (name == "" || !inDungeons) return

        val teammate = dungeonTeammatesNoSelf.firstOrNull { !it.isDead && it.name == name }
        startLeap(teammate, formatName(name), settings, swapBack)
    }

    fun leap(
        clazz: DungeonClass,
        settings: IContainerSettings = CONTAINER_MENU,
        swapBack: Boolean = false,
    ) {
        check(mc.isSameThread) { "Leap requests must be submitted on the client thread" }
        if (clazz == DungeonClass.Unknown || !inDungeons) return

        val teammate = dungeonTeammatesNoSelf.firstOrNull { !it.isDead && it.clazz == clazz }
        startLeap(teammate, "&${clazz.colourCode}${clazz.name}", settings, swapBack)
    }

    private fun startLeap(
        teammate: DungeonPlayer?,
        formattedTarget: String,
        settings: IContainerSettings,
        swapBack: Boolean,
    ) {
        teammate ?: return modMessage("&cFailed to leap! $formattedTarget &cnot found")

        val request = LeapRequest(teammate, settings, swapBack)
        val openLeapMenu = (mc.screen as? AbstractContainerScreen<*>)?.takeIf { it.title.string == "Spirit Leap" }

        if (!inProgress && pendingLeap == null && openLeapMenu != null && ContainerManager.activeTask == null) {
            doLeap(request, preOpened = true)
        } else if (mc.screen != null || ContainerUtils.containerId != 0 || ContainerManager.activeTask != null) {
            queueLeap(request)
        } else if (doLeap(request) == LeapStartResult.Retry) {
            queueLeap(request)
        }
    }

    private fun queueLeap(request: LeapRequest) {
        val alreadyQueued = pendingLeap?.target?.name == request.target.name
        pendingLeap = request
        logger.info("[LeapManager] leap to {} queued (screen={}, container={}, task={})",
            request.target.name, mc.screen?.javaClass?.simpleName, ContainerUtils.containerId, ContainerManager.activeTask?.name)
        if (alreadyQueued) return
        modMessage("&eQueued leap to ${formatName(request.target)}")
    }

    private fun doLeap(leap: LeapRequest, preOpened: Boolean = false): LeapStartResult {
        if (inProgress) return LeapStartResult.Retry
        if (leapCD > 0) {
            if (leapCD <= COOLDOWN_QUEUE_TICKS) return LeapStartResult.Retry
            modMessage("&cFailed to leap! On cooldown: ${(leapCD / 20.0).toFixed(1)}s")
            return LeapStartResult.Rejected
        }

        val previousSlot = if (!preOpened) {
            val selectedSlot = mc.player?.inventory?.selectedSlot ?: run {
                modMessage("&cFailed to leap: player unavailable")
                return LeapStartResult.Rejected
            }
            val swap = SwapManager.swapById("INFINITE_SPIRIT_LEAP", "SPIRIT_LEAP")
            if (swap == SwapResult.TOO_FAST) return LeapStartResult.Retry
            if (!swap.success) {
                if (swap != SwapResult.NOT_FOUND) modMessage("&cFailed swapping to leap: ${swap.name}")
                return LeapStartResult.Rejected
            }
            suppressUseInput()
            selectedSlot.takeIf { leap.swapBack && !swap.already }
        } else null

        activeLeap = leap
        leap.timing.started = leap.timing.now()
        val newTask = containerTask(
            name = "Leap to ${leap.target.name}",
            settings = leap.settings,
        ) {
            if (!preOpened) {
                check("could not select a Spirit Leap before use. Try again.") {
                    SwapManager.swapById("INFINITE_SPIRIT_LEAP", "SPIRIT_LEAP").success
                }
                action {
                    PlayerUtils.interact()
                    leap.timing.used = leap.timing.now()
                }
                awaitContainer(
                    "Spirit Leap",
                    waitForItems = true,
                    timeout = MENU_TIMEOUT_TICKS,
                    failureMessage = MENU_TIMEOUT_MESSAGE,
                )
                action { leap.timing.loaded = leap.timing.now() }
            }
            pickup(
                item { it.displayName.string.contains(leap.target.name) }.menu,
                failureMessage = "target not found in leap menu",
            )

            onFinished { result -> finishLeap(leap, result, previousSlot) }
        }

        task = newTask
        newTask.run()
        return LeapStartResult.Started
    }

    private fun finishLeap(leap: LeapRequest, result: ContainerTaskResult, previousSlot: Int?) {
        if (activeLeap !== leap) return

        when (result) {
            ContainerTaskResult.Success -> {
                lastLeap = System.currentTimeMillis()
                leapCD = 48 * getMageCooldownMultiplier() + COOLDOWN_MARGIN_TICKS
                modMessage("&aLeaping to ${formatName(leap.target)}")
                leap.timing.clicked = leap.timing.now()
                teleportWatch = leap
            }
            ContainerTaskResult.Busy -> {
                modMessage("&cFailed to leap: another container action is active")
                logTiming(leap, "busy")
            }
            ContainerTaskResult.Cancelled -> logTiming(leap, "cancelled")
            is ContainerTaskResult.Failure -> {
                logTiming(leap, "failed")
                logger.info("[LeapManager] leap to {} failed: {} (retries={})", leap.target.name, result.message, leap.menuRetries)
                // no menu: Hypixel refused the use (still on cooldown there) or it got lost, so use it again (a newer leap
                // asked for meanwhile goes instead)
                if (result.message == MENU_TIMEOUT_MESSAGE && leap.menuRetries < MENU_TRIES - 1 && pendingLeap == null) {
                    pendingLeap = leap.copy(menuRetries = leap.menuRetries + 1)
                } else {
                    modMessage("&cFailed to leap to ${formatName(leap.target)}&c: ${result.message}")
                }
            }
        }

        previousSlot?.let(SwapManager::swapToSlot)

        resetActiveLeap()
    }

    private fun logTiming(leap: LeapRequest, end: String) {
        val t = leap.timing
        fun at(ms: Long) = if (ms < 0) "-" else "+${ms}ms"
        logger.info(
            "[LeapManager] leap to {} timing: started {}, used {}, menu {}, heads loaded {}, clicked {}, {}",
            leap.target.name, at(t.started), at(t.used), at(t.menu), at(t.loaded), at(t.clicked), end
        )
    }

    private fun formatName(name: String): String {
        val teammate = dungeonTeammatesNoSelf.firstOrNull { it.name.equals(name, true) }
        return if (teammate != null) formatName(teammate) else "&f$name"
    }

    private fun formatName(player: DungeonPlayer): String = "&${player.clazz.colourCode}${player.name}"

    private fun resetActiveLeap() {
        activeLeap = null
        task = null
        restoreUseInput()
    }

    private fun suppressUseInput() {
        useInputSuppressed = true
        mc.options.keyUse.apply {
            isDown = false
            while (consumeClick()) {
                // Drain queued use clicks before opening the leap menu.
            }
        }
    }

    private fun restoreUseInput() {
        if (!useInputSuppressed) return
        useInputSuppressed = false

        val useKey = mc.options.keyUse.key
        mc.options.keyUse.isDown = Keyboard.isKeyDown(useKey)
    }

    private enum class LeapStartResult {
        Started, Retry, Rejected
    }
}
