package quoi.utils.skyblock.player

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.ServerInfo
import quoi.api.events.ChatEvent
import quoi.api.events.PacketEvent
import quoi.api.events.SkyblockPlayerEvent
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
import quoi.utils.DualTime
import quoi.utils.Shortcuts
import quoi.utils.StringUtils.noControlCodes
import quoi.utils.StringUtils.toFixed
import quoi.utils.skyblock.item.ItemUtils.cleanName
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.container.CONTAINER_MENU
import quoi.utils.skyblock.player.container.ContainerUtils
import quoi.utils.skyblock.player.container.IContainerSettings
import quoi.utils.skyblock.player.container.task.*
import java.util.concurrent.ConcurrentHashMap

// TODO: redo?
@Init
object LeapManager : EventListener {
    private const val MENU_TIMEOUT_TICKS = 20
    private const val LEAP_MENU_TITLE = "Spirit Leap"

    // (one more go if the menu never came: the use can get lost right after another menu closed)
    private const val MENU_TRIES = 2
    private const val MENU_TIMEOUT_MESSAGE = "Spirit Leap menu did not open in time. Try again."

    // (Hypixel gets to a use at its next tick: one on top so the next use never lands just before the cooldown is up)
    private const val COOLDOWN_MARGIN_MS = 50L

    // a leap asked for this close to the end of the cooldown waits for it instead of failing
    private const val COOLDOWN_QUEUE_MS = 1000L

    // (a head you clicked in a leap menu quoi didn't open: a teleport within this long after is that leap)
    private const val OWN_LEAP_WINDOW_MS = 2000L

    // Auto Leap holds off this long after a leap you made yourself (from its latest step: your click, its head, its
    // teleport), so a trigger that comes in just after you leapt ahead of it doesn't leap you again
    private const val OWN_LEAP_HOLD_MS = 2500L

    // (a leap queued this long is logged once with what it's waiting on)
    private const val STUCK_REPORT_MS = 2000L

    private data class LeapRequest(
        // (a leap of yours that takes over Auto Leap's running one changes its target, and makes it yours)
        @Volatile var target: DungeonPlayer,
        val settings: IContainerSettings,
        val swapBack: Boolean,
        val menuRetries: Int = 0,
        val timing: LeapTiming = LeapTiming(),
        // (the leap whose menu just didn't come: the other one goes first if it's ready)
        val avoid: LeapItem? = null,
        /** Auto Leap's, not one you made yourself: it gives way to yours. */
        @Volatile var auto: Boolean = false,
    ) {
        /** The leap item this one was made with. */
        @Volatile var item: LeapItem? = null

        /** Its head has been clicked: it's happening. */
        @Volatile var headSent = false

        /** When it was queued (System.currentTimeMillis), and whether its long wait was logged. */
        var queuedAt = System.currentTimeMillis()
        var reportedStuck = false
    }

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

    private data class MenuUse(val itemId: String, val expiresAt: Int)
    private data class LeapClick(val target: String, val itemId: String?, val baseTicks: Long, val expiresAtMs: Long,)

    private var activeLeap: LeapRequest? = null

    // (a leap whose target was clicked, until its teleport comes in)
    @Volatile private var teleportWatch: LeapRequest? = null
    private var pendingLeap: LeapRequest? = null

    // (the slot the running leap swaps back to; one that takes over from another, or a retry, swaps back to its slot)
    private var activeBackTo: Int? = null
    private var carriedSlot: Int? = null
    private var task: ContainerTask? = null
    private var useInputSuppressed = false
    private var menuUse: MenuUse? = null
    private var menuItemId: String? = null
    private var lastLeapClick: LeapClick? = null

    var lastLeap = 0L
        private set

    // When each leap can be used again (System.currentTimeMillis); Spirit Leap and Infinileap cool down separately.
    // Hypixel starts the cooldown when your click on a head gets to it and teleports you then, which reaches you half a
    // ping later, and your next use takes half a ping to get there: so from the teleport, the cooldown less your ping (and
    // a tick on top).
    private val readyAt = ConcurrentHashMap<LeapItem, Long>()

    // (the leap menu open now and the leap in your hand that opened it; a head clicked in it by you, until its teleport)
    @Volatile private var menuContainerId = -1

    @Volatile private var menuLeap: LeapItem? = null

    @Volatile private var ownLeap: Pair<LeapItem, Long>? = null

    /** When you last leapt yourself (asked for it, clicked its head, or it teleported you); 0 for not in this world. */
    @Volatile var lastOwnLeap = 0L
        private set

    /** Why an Auto Leap leap wouldn't go right now (a leap you made yourself is on its way or just landed), or null. */
    fun autoLeapHold(): String? = (currentPlan(auto = true) as? LeapPlan.Skip)?.why

    private fun currentPlan(auto: Boolean, ownTriggerAt: Long = 0L): LeapPlan {
        val now = System.currentTimeMillis()
        return planLeap(
            auto,
            activeLeap?.inFlight(),
            pendingLeap?.inFlight(),
            teleportWatch?.inFlight(),
            lastOwnLeap.takeIf { it > 0L }?.let { now - it },
            OWN_LEAP_HOLD_MS,
            ownTriggerAt.takeIf { it > 0L }?.let { now - it },
        )
    }

    private fun LeapRequest.inFlight() = LeapInFlight(target.name, auto, headSent, menuOverdue())

    /** Ticks until a leap in your hotbar can be used again (the sooner of the two). */
    val leapCD: Double
        get() {
            val have = leapsInHotbar().ifEmpty { LeapItem.entries.toSet() }
            return have.minOf { readyIn(it) }.coerceAtLeast(0L) / 50.0
        }

    private fun readyIn(item: LeapItem) = (readyAt[item] ?: 0L) - System.currentTimeMillis()

    private fun cooldownMs(item: LeapItem) = (item.cooldownMs * getMageCooldownMultiplier()).toLong()

    private fun startCooldown(item: LeapItem, fromTeleport: Boolean) {
        val ping = if (fromTeleport) ServerInfo.medianPing.toLong() else 0L
        readyAt[item] = System.currentTimeMillis() + cooldownMs(item) - ping + COOLDOWN_MARGIN_MS
    }

    private fun leapsInHotbar(): Set<LeapItem> {
        val inventory = mc.player?.inventory ?: return emptySet()
        return (0..8).mapNotNullTo(mutableSetOf()) { LeapItem.of(inventory.getItem(it).skyblockId) }
    }

    /** The leap to use now: a ready one (Infinileap first), else the one ready soonest; null with none in the hotbar. */
    fun bestLeap(): LeapItem? = when (val pick = pickLeap(leapsInHotbar(), ::readyIn)) {
        is LeapPick.Use -> pick.item
        is LeapPick.Wait -> pick.item
        LeapPick.NoneInHotbar -> null
    }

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
            readyAt.clear()
            menuContainerId = -1
            menuLeap = null
            ownLeap = null
            lastOwnLeap = 0L
            task?.cancel()
            resetActiveLeap()
        }

        on<PacketEvent.Received, ClientboundOpenScreenPacket> {
            if (!packet.title.string.contains("Spirit Leap")) {
                menuContainerId = -1
                menuLeap = null
                return@on
            }
            activeLeap?.timing?.let { if (it.menu < 0) it.menu = it.now() }
            // (the leap in your hand opened it)
            menuContainerId = packet.containerId
            menuLeap = LeapItem.of(mc.player?.mainHandItem?.skyblockId)
        }

        // A head clicked in a leap menu. During one of quoi's leaps it's that leap's, which is happening now. Otherwise
        // you clicked it yourself (in a menu quoi didn't open, an Auto P3 leap ring's say): that leap's cooldown starts
        // with the teleport that follows, like quoi's own.
        on<PacketEvent.Sent, ServerboundContainerClickPacket> {
            if (packet.containerId() != menuContainerId) return@on
            activeLeap?.let {
                it.headSent = true
                if (!it.auto) lastOwnLeap = System.currentTimeMillis()
                return@on
            }
            val item = menuLeap ?: return@on
            ownLeap = item to System.currentTimeMillis()
            lastOwnLeap = System.currentTimeMillis()
        }

        on<PacketEvent.Received, ClientboundPlayerPositionPacket> {
            val leap = teleportWatch
            if (leap != null) {
                teleportWatch = null
                ownLeap = null
                val item = leap.item
                if (item != null) startCooldown(item, fromTeleport = true)
                if (!leap.auto) lastOwnLeap = System.currentTimeMillis()
                logTiming(
                    leap,
                    "teleported +${leap.timing.now()}ms" +
                        (item?.let { ", next ${it.label} in ${readyIn(it)}ms" } ?: "")
                )
                return@on
            }
            val (item, clickedAt) = ownLeap ?: return@on
            ownLeap = null
            if (System.currentTimeMillis() - clickedAt > OWN_LEAP_WINDOW_MS) return@on
            startCooldown(item, fromTeleport = true)
            lastOwnLeap = System.currentTimeMillis()
            logger.info("[LeapManager] you leapt with {} yourself, next one in {}ms", item.label, readyIn(item))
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
            if (menuInTheWay()) {
                if (!pending.reportedStuck && System.currentTimeMillis() - pending.queuedAt > STUCK_REPORT_MS) {
                    pending.reportedStuck = true
                    logger.info(
                        "[LeapManager] leap to {} still queued after {}ms: {}",
                        pending.target.name,
                        STUCK_REPORT_MS,
                        menuState()
                    )
                }
                return@on
            }

            when (doLeap(pending)) {
                LeapStartResult.Started,
                LeapStartResult.Rejected -> if (pendingLeap === pending) pendingLeap = null

                LeapStartResult.Retry -> Unit
            }
        }
    }

    /**
     * [auto]: Auto Leap's, which stands down for a leap you make yourself (see [planLeap]). [ownTriggerAt]: when you set
     * Auto Leap's leap off yourself (your relic came into your hotbar), so a leap of yours from before then doesn't hold it.
     */
    fun leap(
        name: String,
        settings: IContainerSettings = CONTAINER_MENU,
        swapBack: Boolean = false,
        auto: Boolean = false,
        ownTriggerAt: Long = 0L,
    ) {
        check(mc.isSameThread) { "Leap requests must be submitted on the client thread" }
        if (name == "") return

        val teammate = dungeonTeammatesNoSelf.firstOrNull { !it.isDead && it.name.equals(name, true) }
        startLeap(teammate, formatName(name), settings, swapBack, auto, ownTriggerAt)
    }

    /**
     * [auto]: Auto Leap's, which stands down for a leap you make yourself (see [planLeap]). [ownTriggerAt]: when you set
     * Auto Leap's leap off yourself (your relic came into your hotbar), so a leap of yours from before then doesn't hold it.
     */
    fun leap(
        clazz: DungeonClass,
        settings: IContainerSettings = CONTAINER_MENU,
        swapBack: Boolean = false,
        auto: Boolean = false,
        ownTriggerAt: Long = 0L,
    ) {
        check(mc.isSameThread) { "Leap requests must be submitted on the client thread" }
        if (clazz == DungeonClass.Unknown) return

        val teammate = dungeonTeammatesNoSelf.firstOrNull { !it.isDead && it.clazz == clazz }
        startLeap(teammate, "&${clazz.colourCode}${clazz.name}", settings, swapBack, auto, ownTriggerAt)
    }

    private fun startLeap(
        teammate: DungeonPlayer?,
        formattedTarget: String,
        settings: IContainerSettings,
        swapBack: Boolean,
        auto: Boolean,
        ownTriggerAt: Long,
    ) {
        if (!inDungeons) return modMessage("&cFailed to leap! You're not in a dungeon!")
        teammate ?: return modMessage("&cFailed to leap! $formattedTarget &cnot found")
        if (activeLeap?.target?.name == teammate.name || pendingLeap?.target?.name == teammate.name) return

        // Auto Leap doesn't leap while one you made yourself is on its way or just landed; yours goes ahead of its
        val plan = when (val p = currentPlan(auto, ownTriggerAt)) {
            is LeapPlan.Skip -> return logger.info("[LeapManager] auto leap to {} skipped: {}", teammate.name, p.why)
            is LeapPlan.Go -> p
        }
        if (!auto) lastOwnLeap = System.currentTimeMillis()

        // A leap whose menu isn't coming (Hypixel ignored the use, still on cooldown there say) gives way to this one;
        // otherwise every click would just queue behind it until it timed out. The other leap goes first if it's ready.
        var avoid: LeapItem? = null
        activeLeap?.takeIf { it.menuOverdue() }?.let { stuck ->
            logTiming(stuck, "no menu ${stuck.timing.now() - stuck.timing.used}ms after the use, a new leap takes over")
            carriedSlot = activeBackTo
            avoid = stuck.item
            task?.cancel()
            resetActiveLeap()
        }

        // Auto Leap's queued leap makes way for yours, and its running one goes to your target if no head was clicked
        // yet: the menu it's opening (or has open) is yours now, so it's one leap
        if (plan.dropQueued) pendingLeap?.takeIf { it.auto }?.let {
            logger.info(
                "[LeapManager] auto leap to {} dropped: you're leaping to {} yourself",
                it.target.name,
                teammate.name
            )
            pendingLeap = null
        }
        if (plan.takeOver) activeLeap?.takeIf { it.auto && !it.headSent }?.let { running ->
            logger.info(
                "[LeapManager] your leap to {} takes over the auto leap to {}",
                teammate.name,
                running.target.name
            )
            running.target = teammate
            running.auto = false
            return
        }

        val request = LeapRequest(teammate, settings, swapBack, avoid = avoid, auto = auto)
        val openLeapMenu = (mc.gui.screen() as? AbstractContainerScreen<*>)?.takeIf { it.title.string == "Spirit Leap" }
        // A leap menu of quoi's left for the server to close (its head clicked): a leap asked for before it closes goes
        // in it, as a second click on a head would (one the server already took lands nowhere, wasting no leap)
        val leftOpen =
            mc.gui.screen() == null && menuContainerId != -1 && mc.player?.containerMenu?.containerId == menuContainerId

        if (!inProgress && pendingLeap == null && (openLeapMenu != null || leftOpen) &&
            ContainerManager.activeTask == null
        ) {
            doLeap(request, preOpened = true)
        } else if (menuInTheWay()) {
            queueLeap(request)
        } else if (doLeap(request) == LeapStartResult.Retry) {
            queueLeap(request)
        }
    }

    /**
     * Whether a leap now would land in a menu: a screen or menu is open, a menu task is running, or the server may yet
     * reopen a menu that was clicked in and closed (a loadout swap's reopen comes a round trip after the click).
     */
    private fun menuInTheWay(): Boolean {
        ContainerUtils.syncWithClient()
        return mc.gui.screen() != null || ContainerUtils.containerId != 0 || ContainerManager.activeTask != null ||
            ContainerUtils.reopenPossible
    }

    private fun menuState(): String {
        val reopen = ContainerUtils.reopenPossibleUntil - System.currentTimeMillis()
        return "screen=${mc.gui.screen()?.javaClass?.simpleName}, container=${ContainerUtils.containerId}, " +
            "client menu=${mc.player?.containerMenu?.containerId}, task=${ContainerManager.activeTask?.name}, " +
            "reopen=${if (reopen > 0) "${reopen}ms" else "-"}"
    }

    private fun queueLeap(request: LeapRequest) {
        val alreadyQueued = pendingLeap?.target?.name == request.target.name
        request.queuedAt = System.currentTimeMillis()
        pendingLeap = request
        logger.info("[LeapManager] leap to {} queued ({})", request.target.name, menuState())
        if (alreadyQueued) return
        modMessage("&eQueued leap to ${formatName(request.target)}")
    }

    private fun doLeap(leap: LeapRequest, preOpened: Boolean = false): LeapStartResult {
        if (inProgress) return LeapStartResult.Retry

        val item: LeapItem?
        val previousSlot = if (!preOpened) {
            // a leap that's ready; with both cooling down, wait for the sooner one if it's close
            item = when (val pick = pickLeap(leapsInHotbar(), ::readyIn, leap.avoid)) {
                is LeapPick.Use -> pick.item
                is LeapPick.Wait -> {
                    if (pick.ms <= COOLDOWN_QUEUE_MS) return LeapStartResult.Retry
                    modMessage("&cFailed to leap! On cooldown: ${(pick.ms / 1000.0).toFixed(1)}s")
                    return LeapStartResult.Rejected
                }
                LeapPick.NoneInHotbar -> {
                    modMessage("&cFailed to leap! No Spirit Leap or Infinileap in your hotbar")
                    return LeapStartResult.Rejected
                }
            }
            val selectedSlot = mc.player?.inventory?.selectedSlot ?: run {
                modMessage("&cFailed to leap: player unavailable")
                return LeapStartResult.Rejected
            }
            val swap = SwapManager.swapById(item.id)
            if (swap == SwapResult.TOO_FAST) return LeapStartResult.Retry
            if (!swap.success) {
                if (swap != SwapResult.NOT_FOUND) modMessage("&cFailed swapping to leap: ${swap.name}")
                return LeapStartResult.Rejected
            }
            suppressUseInput()
            selectedSlot.takeIf { leap.swapBack && !swap.already }
        } else {
            // (the menu's already open, so the server took the use: the leap in your hand opened it)
            item = LeapItem.of(mc.player?.mainHandItem?.skyblockId) ?: menuLeap
            null
        }
        leap.item = item
        val leapId = item?.id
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
                    leapId != null && SwapManager.swapById(leapId).success
                }
                action {
                    PlayerUtils.interact()
                    leap.timing.used = leap.timing.now()
                }
                // another menu opening first (a loadout swap's reopen, say) isn't the leap menu, which may still come after
                // it: that's waited for (and the leap tried again if it doesn't come)
                awaitContainer(
                    LEAP_MENU_TITLE,
                    waitForItems = true,
                    timeout = MENU_TIMEOUT_TICKS,
                    failureMessage = MENU_TIMEOUT_MESSAGE,
                    ignoreOthers = true,
                )
                action { leap.timing.loaded = leap.timing.now() }
            }
            pickup(
                item { it.cleanName.substringAfterLast(' ') == leap.target.name }.menu,
                failureMessage = "target not found in leap menu",
            )

            onFinished { result -> finishLeap(leap, result, backTo) }
            // the head's clicked: the server closes the menu as you leap, so it's left to that
            leaveOpenForServer()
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
                leap.item?.let { startCooldown(it, fromTeleport = false) }
                SkyblockPlayerEvent.Leap(leap.target).post()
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
                logger.info(
                    "[LeapManager] leap to {} failed: {} (retries={})",
                    leap.target.name,
                    result.message,
                    leap.menuRetries
                )
                // the leap menu sometimes doesn't open when the click lands right after another menu closed; try once more,
                // with the other leap if it's ready (the server may still have this one cooling down)
                if (result.message == MENU_TIMEOUT_MESSAGE && leap.menuRetries < MENU_TRIES - 1 &&
                    pendingLeap == null
                ) {
                    pendingLeap = leap.copy(menuRetries = leap.menuRetries + 1, avoid = leap.item)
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
            leap.target.name,
            at(t.started),
            at(t.used),
            at(t.menu),
            at(t.loaded),
            at(t.clicked),
            end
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
        Started,
        Retry,
        Rejected
    }
}
