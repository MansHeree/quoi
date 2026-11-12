package quoi.utils.skyblock.player

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.ServerInfo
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
    private const val MENU_TIMEOUT_TICKS = 20
    // (one more go if the menu never came: the use can get lost right after another menu closed)
    private const val MENU_TRIES = 2
    private const val MENU_TIMEOUT_MESSAGE = "Spirit Leap menu did not open in time. Try again."
    private const val LEAP_COOLDOWN_MS = 2400.0
    // (Hypixel gets to a use at its next tick: one on top so the next use never lands just before the cooldown is up)
    private const val COOLDOWN_MARGIN_MS = 50L
    // a leap asked for this close to the end of the cooldown waits for it instead of failing
    private const val COOLDOWN_QUEUE_MS = 1000L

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
    // (the slot the running leap swaps back to; one that takes over from another, or a retry, swaps back to its slot)
    private var activeBackTo: Int? = null
    private var carriedSlot: Int? = null
    private var task: ContainerTask? = null
    private var useInputSuppressed = false

    var lastLeap = 0L
        private set

    // When a leap can be used again (System.currentTimeMillis). Hypixel starts the cooldown when your click on a head gets
    // to it and teleports you then, which reaches you half a ping later, and your next use takes half a ping to get there:
    // so from the teleport, the cooldown less your ping (and a tick on top).
    @Volatile private var readyAt = 0L

    /** Ticks until a leap can be used again. */
    val leapCD: Double
        get() = (readyAt - System.currentTimeMillis()).coerceAtLeast(0L) / 50.0

    private fun cooldownMs() = (LEAP_COOLDOWN_MS * getMageCooldownMultiplier()).toLong()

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
            carriedSlot = null
            readyAt = 0L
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
            readyAt = System.currentTimeMillis() + cooldownMs() - ServerInfo.medianPing.toLong() + COOLDOWN_MARGIN_MS
            logTiming(leap, "teleported +${leap.timing.now()}ms, next leap in ${readyAt - System.currentTimeMillis()}ms")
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
            if (mc.gui.screen() != null || ContainerUtils.containerId != 0 || ContainerManager.activeTask != null) return@on

            when (doLeap(pending)) {
                LeapStartResult.Started,
                LeapStartResult.Rejected -> if (pendingLeap === pending) {
                    pendingLeap = null
                }
                LeapStartResult.Retry -> Unit
            }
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

        // A leap whose menu isn't coming (Hypixel ignored the use, still on cooldown there say) gives way to this one;
        // otherwise every click would just queue behind it until it timed out.
        activeLeap?.takeIf { it.menuOverdue() }?.let { stuck ->
            logTiming(stuck, "no menu ${stuck.timing.now() - stuck.timing.used}ms after the use, a new leap takes over")
            carriedSlot = activeBackTo
            task?.cancel()
            resetActiveLeap()
        }

        val request = LeapRequest(teammate, settings, swapBack)
        val openLeapMenu = (mc.gui.screen() as? AbstractContainerScreen<*>)?.takeIf { it.title.string == "Spirit Leap" }

        if (!inProgress && pendingLeap == null && openLeapMenu != null && ContainerManager.activeTask == null) {
            doLeap(request, preOpened = true)
        } else if (mc.gui.screen() != null || ContainerUtils.containerId != 0 || ContainerManager.activeTask != null) {
            queueLeap(request)
        } else if (doLeap(request) == LeapStartResult.Retry) {
            queueLeap(request)
        }
    }

    private fun queueLeap(request: LeapRequest) {
        val alreadyQueued = pendingLeap?.target?.name == request.target.name
        pendingLeap = request
        logger.info("[LeapManager] leap to {} queued (screen={}, container={}, task={})",
            request.target.name, mc.gui.screen()?.javaClass?.simpleName, ContainerUtils.containerId, ContainerManager.activeTask?.name)
        if (alreadyQueued) return
        modMessage("&eQueued leap to ${formatName(request.target)}")
    }

    private fun doLeap(leap: LeapRequest, preOpened: Boolean = false): LeapStartResult {
        if (inProgress) return LeapStartResult.Retry
        val cooldownLeft = readyAt - System.currentTimeMillis()
        if (cooldownLeft > 0) {
            if (cooldownLeft <= COOLDOWN_QUEUE_MS) return LeapStartResult.Retry
            modMessage("&cFailed to leap! On cooldown: ${(cooldownLeft / 1000.0).toFixed(1)}s")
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
        val backTo = previousSlot ?: carriedSlot
        carriedSlot = null

        activeLeap = leap
        activeBackTo = backTo
        leap.timing.started = leap.timing.now()
        val newTask = containerTask(
            name = "Leap to ${leap.target.name}",
            settings = leap.settings,
            reportErrors = false,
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

            onFinished { result -> finishLeap(leap, result, backTo) }
        }

        task = newTask
        newTask.run()
        return LeapStartResult.Started
    }

    private fun finishLeap(leap: LeapRequest, result: ContainerTaskResult, previousSlot: Int?) {
        if (activeLeap !== leap) return

        var retrying = false
        when (result) {
            ContainerTaskResult.Success -> {
                lastLeap = System.currentTimeMillis()
                // (until the teleport says when Hypixel started it)
                readyAt = System.currentTimeMillis() + cooldownMs() + COOLDOWN_MARGIN_MS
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
                // the leap menu sometimes doesn't open when the click lands right after another menu closed; try once more
                if (result.message == MENU_TIMEOUT_MESSAGE && leap.menuRetries < MENU_TRIES - 1 && pendingLeap == null) {
                    pendingLeap = leap.copy(menuRetries = leap.menuRetries + 1)
                    retrying = true
                    modMessage("&eLeap menu didn't open, retrying leap to ${formatName(leap.target)}")
                } else {
                    modMessage("&cFailed to leap to ${formatName(leap.target)}&c: ${result.message}")
                }
            }
        }

        if (retrying) carriedSlot = previousSlot
        else previousSlot?.let(SwapManager::swapToSlot)

        resetActiveLeap()
    }

    // (a menu comes back within a round trip and a server tick; well past that, it isn't coming)
    private fun LeapRequest.menuOverdue(): Boolean {
        val t = timing
        return t.used >= 0 && t.menu < 0 && t.now() - t.used > (ServerInfo.medianPing * 2).toLong().coerceAtLeast(300L)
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
        activeBackTo = null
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
