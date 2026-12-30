package quoi.module.impl.floor7

import com.google.gson.JsonObject
import quoi.QuoiMod.logger
import kotlin.random.Random
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import quoi.api.colour.Colour
import quoi.api.colour.withAlpha
import quoi.api.events.*
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.enums.Stage
import quoi.api.skyblock.location.Island
import quoi.api.skyblock.location.invoke
import quoi.module.Module
import quoi.module.settings.Setting.Companion.json
import quoi.module.settings.UIComponent.Companion.childOf
import quoi.utils.ChatUtils
import quoi.utils.ChatUtils.modMessage
import quoi.utils.EntityUtils
import quoi.utils.StringUtils
import quoi.utils.WorldUtils.state
import quoi.utils.center
import quoi.utils.getDirection
import quoi.utils.render.drawFilledBox
import quoi.utils.skyblock.player.PlayerUtils.rightClick
import quoi.utils.skyblock.player.PlayerUtils.swingHand
import quoi.utils.skyblock.player.RotationAnimation
import quoi.utils.skyblock.player.RotationUtils.rotate
import quoi.utils.skyblock.player.RotationUtils.rotationTask
import quoi.utils.skyblock.player.interact.AuraManager

@Suppress("UNNECESSARY_SAFE_CALL")
object SimonSays : Module(
    "Simon Says",
    desc = "Automatically completes Simon says device.",
    area = Island.Dungeon(7, stage = Stage.S1)
) {
    private val diagnosticLogging by switch("Diagnostic logging", true, desc = "Write detailed Simon Says events to logs/latest.log. Tick and rotation snapshots are throttled.")
    private val solver by switch("Solver")
    private val firstCol by colourPicker(
        "First colour",
        Colour.GREEN.withAlpha(0.5f),
        allowAlpha = true
    ).childOf(::solver)
    private val secondCol by colourPicker(
        "Second colour",
        Colour.YELLOW.withAlpha(0.5f),
        allowAlpha = true
    ).childOf(::solver)
    private val thirdCol by colourPicker(
        "Third colour",
        Colour.RED.withAlpha(0.5f),
        allowAlpha = true
    ).childOf(::solver)

    private val auto by switch("Auto")
    private val startClicks by slider("Start Clicks", 3, 1, 10, 1, "Number of clicks sent to start the device.").childOf(::auto)
    private val startDelay by slider("Start delay", 3, 1, 25, 1, "Minimum game ticks between start clicks.", unit = "ticks").json("Start delay ticks").childOf(::auto)
    private val rotationMode by selector("Rotation mode", RotationAnimation.Mode.None, desc = "None clicks without turning. Natural varies movement; Curve follows a smooth timed turn.").childOf(::auto)
    private val rotationTime by slider("Rotation time", 180, 50, 500, 10, "Base turn duration. Larger turns take longer; natural movement varies.", unit = "ms").childOf(::rotationMode) { it.selected != RotationAnimation.Mode.None }
    private val maxTurnSpeed by slider("Max turn speed", 180, 60, 540, 10, "Caps camera speed during Simon Says. Lower values make turns slower; clicking still happens as soon as the button is under the crosshair.", unit = "deg/s").childOf(::rotationMode) { it.selected != RotationAnimation.Mode.None }
    private val clickDelay by slider("Click delay", 0, 0, 10, 1, "Minimum server ticks between device clicks, counted from the last click, so it stretches when the server lags. The turn to the next button runs during it, so it only makes you wait if you reach the button early. 0 = click the moment you're aimed.", unit = "ticks").json("Click delay ticks").childOf(::auto)
    private val aimMode by selector(
        "Aim mode", "Pre-aim", listOf("Pre-aim", "Path"),
        desc = "Pre-aim: hold the aim on the button to press next. Path: follow the lanterns as the pattern plays, then " +
            "press; the aim moves on to the first button as the stage's new lantern lights."
    ).childOf(::rotationMode) { it.selected != RotationAnimation.Mode.None }
    private val restartOnBreak by switch(
        "Restart on break", true,
        desc = "Presses start again when the device stops: no new lantern 20 server ticks after a round's last press " +
            "(the buttons just stay up), or the wall dark with no buttons 20 server ticks after the buttons go (60 after " +
            "a lantern). Once per round, never after the last one."
    ).childOf(::auto)
    private val announceTime by switch("Announce time", desc = "Announces device completion time in party chat")

    // (the two delays were milliseconds before they were server ticks: saved ones come over at 50 ms to a tick)
    override fun upgradeSettings(settings: JsonObject): JsonObject {
        for ((old, new) in listOf("Start delay" to "Start delay ticks", "Click delay" to "Click delay ticks")) {
            val ms = settings.get(old)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble ?: continue
            if (!settings.has(new)) settings.addProperty(new, Math.round(ms / 50.0).toInt())
            settings.remove(old)
        }
        return settings
    }

    private var lastClickTime = 0L
    // (the server tick of the last click: the click delay counts server ticks, so it stretches when the server lags)
    private var lastClickTick = Int.MIN_VALUE / 2
    // (your own game ticks: the start delay counts these)
    private var clientTick = 0
    @Volatile private var serverTick = 0
    private var lastSolutionClickTick: Int? = null
    private var lastWaitReason: String? = null
    private var progress = 0
    private var doneFirst = false

    // (Path mode: the button of the lantern lit last, and whether that lantern was new, which makes it the stage's last)
    private var lastLit: BlockPos? = null
    private var lastLitNew = false

    // (break watch: whether a lantern has lit this round, whether buttons were what went dark last, and since when)
    private var seenLantern = false
    private var lastSawButtons = false
    private var darkSince: Int? = null
    // (whether buttons have come up since the last reset, so ones left on the wall from before a restart don't count; and
    // the last press on the device's buttons: which one, the server tick it went out, and the server tick the server let
    // go of it, which the break watch counts from)
    private var buttonsShown = false
    private var lastPressPos: BlockPos? = null
    private var lastPressTick: Int? = null
    private var releaseTick: Int? = null
    private val lanternPositions = (120..123).flatMap { y -> (92..95).map { z -> BlockPos(111, y, z) } }
    private var doingSS = false
    private val clicks = ArrayList<BlockPos>()
    private val startButton = BlockPos(110, 121, 91)
    private val standBox = AABB(108.0, 120.0, 90.0, 115.0, 125.0, 95.0)
    private val deviceCenter = Vec3(110.5, 121.5, 93.5)
    private val deviceDone = Regex("^(.{1,16}) completed (?:a )?device! \\(\\d+/\\d+\\)(?: .*)?$")

    private var startActive = false
    private var startStep = 0
    private var nextStartClickTick = 0
    private var lastStartWait: String? = null
    // (whether the start's one look at the start button has passed, after which the presses just go out on schedule; and
    // whether this tick's use-key press was a start press, so its packet isn't taken for a start of your own)
    private var startArmed = false
    private var ownStartPress = false
    private var lastManualReset = 0L
    private var startTime = 0L
    private var pendingClick: PendingClick? = null
    private var aim: Aim? = null

    private var lastTickLog = 0L
    private var lastRotationLog = 0L

    private inline fun trace(event: String, details: () -> String = { "" }) {
        if (diagnosticLogging) logger.info("[SimonSaysDiag] t=${System.currentTimeMillis()} {} | {} | start={}/{} doing={} progress={}/{} first={} pending={} aim={} ready={}",
            event, details(), startActive, startStep, doingSS, progress, clicks.size, doneFirst,
            pendingClick?.pos, aim?.pos, aim?.ready)
    }

    init {
        on<TickEvent.Server> { serverTick = ticks }
        on<WorldEvent.Change> { fullReset("world-change") }

        on<DungeonEvent.PhaseComplete> { trace("phase-complete"); start(usingCrosshair = true) }

        on<PacketEvent.Sent, ServerboundUseItemOnPacket> {
            val target = pendingClick?.pos
            if (doingSS || startActive || packet.hitResult.blockPos == startButton) trace("outgoing-use-item") { "pos=${packet.hitResult.blockPos} expected=$target" }
            if (target != null && packet.hitResult.blockPos == target) {
                trace("pending-packet-observed") { "pos=$target waitMs=${System.currentTimeMillis() - (pendingClick?.sentAt ?: 0)}; outgoing packet, not server confirmation" }
                lastClickTime = System.currentTimeMillis()
                pendingClick = null
                lastClickTick = serverTick
                if (clicks.getOrNull(progress) == target) progress++
                lastSolutionClickTick = serverTick
                notePress(target)
                // (the use key's click goes out after the turn to the next button began: keep that one)
                if (aim?.pos == target) aim = null
            }
            // (a start press of ours going out, not a start of your own to take over)
            if (ownStartPress && packet.hitResult.blockPos == startButton) {
                ownStartPress = false
                trace("start-click-sent")
                return@on
            }
            if (startActive || packet.hitResult.blockPos != startButton) return@on

            if (deviceActiveLabel()) { trace("manual-start-ignored") { "device already active" }; return@on }

            if (System.currentTimeMillis() - lastManualReset > 500) {
                if (auto) {
                    cancel()
                    trace("manual-start-intercepted")
                    fullReset("manual-auto-start")
                    start()
                } else {
                    fullReset("manual-start")
                    doingSS = true
                    startTime = System.currentTimeMillis()
                }
                lastManualReset = System.currentTimeMillis()
            }
        }

        on<BlockEvent.Update> {
            if (pos.y !in 120..123 || pos.z !in 92..95) return@on

            if (pos.x == 110 || pos.x == 111) trace("block-update") { "pos=$pos state=$updated" }
            if (pos.x == 111 && updated.block == Blocks.SEA_LANTERN) {
                val buttonPos = BlockPos(110, pos.y, pos.z)
                lastLit = buttonPos
                lastLitNew = !clicks.contains(buttonPos)
                if (clicks.getOrNull(0) == buttonPos) {
                    progress = 0
                }

                if (clicks.size == 2 && clicks[0] == buttonPos && !doneFirst) {
                    doneFirst = true
                    clicks.removeFirst()
                }

                if (!clicks.contains(buttonPos)) {
                    progress = 0
                    clicks.add(buttonPos)
                    trace("sequence-added") { "button=$buttonPos sequence=$clicks" }
                }
                return@on
            }

            if (pos.x == 110) {
                if (updated.block == Blocks.STONE_BUTTON && old.block != Blocks.STONE_BUTTON) buttonsShown = true
                // (the server letting go of the last pressed button: it has taken that press)
                if (pos == lastPressPos && old.block == Blocks.STONE_BUTTON && updated.block == Blocks.STONE_BUTTON &&
                    old.getValue(BlockStateProperties.POWERED) && !updated.getValue(BlockStateProperties.POWERED)
                ) releaseTick = serverTick
                if (updated.block == Blocks.STONE_BUTTON && updated.hasProperty(BlockStateProperties.POWERED) && updated.getValue(
                        BlockStateProperties.POWERED
                    )
                ) {
                    val i = clicks.indexOf(pos)
                    if (i >= progress) {
                        progress = i + 1
                        notePress(pos)
                        trace("button-powered-observed") { "pos=$pos index=$i; may be local prediction, not server confirmation" }
                    } else if (pos == lastPressPos) {
                        // (the server's word that it took the last press: on high ping the button had come back up on the
                        // wall before it, and that isn't the release a break is counted from)
                        notePress(pos)
                    }
                }
            }
        }

        // Hypixel's word that the device is done (the practice server shows "Device Active" instead): whoever finished it
        // was standing at it, and the Simon Says device is the only one within 6 blocks.
        on<ChatEvent.Packet> {
            if (!doingSS) return@on
            val name = deviceDone.find(unformatted)?.groupValues?.get(1) ?: return@on
            val by = level.players().firstOrNull { it.gameProfile.name == name } ?: return@on
            if (by.distanceToSqr(deviceCenter) > 36) return@on
            complete("completed-device-message by $name")
        }

        on<TickEvent.Start> {
            clientTick++
            if (diagnosticLogging && (startActive || doingSS) && System.currentTimeMillis() - lastTickLog >= 500) {
                lastTickLog = System.currentTimeMillis()
                trace("tick") { "dead=${Dungeon.isDead} distanceSq=${player.distanceToSqr(startButton.center)} auto=$auto mode=${rotationMode.selected} serverTick=$serverTick lastSolutionTick=$lastSolutionClickTick startDelay=$startDelay rotationTime=$rotationTime next=${clicks.getOrNull(progress)} hit=${mc.hitResult} sinceClickMs=${lastTickLog - lastClickTime} sequence=$clicks" }
            }
            // (last tick's start press has gone out by now)
            ownStartPress = false
            if (startActive) {
                if (Dungeon.isDead || player.distanceToSqr(startButton.center) > 25) {
                    fullReset("start-interrupted: dead/distance")
                    return@on
                }
                if (!auto) {
                    doingSS = true
                    startTime = System.currentTimeMillis()
                    startActive = false
                } else {
                    // One look at start, as you'd look at it before pressing: at Goldor's line the crosshair is already on it,
                    // after a break quoi turns to it first. After that the presses go out on their schedule, Start delay
                    // apart, wherever you look. Never an aura click.
                    if (!startArmed) {
                        if (rotationMode.selected != RotationAnimation.Mode.None) aimAtButton(startButton)
                        val hit = useKeyTarget()
                        if (hit !is BlockHitResult || hit.type != HitResult.Type.BLOCK || hit.blockPos != startButton) {
                            // (said once each time what's under the crosshair changes, not every tick)
                            val why = describe(hit)
                            if (why != lastStartWait) trace("start-wait") { "target=$why" }
                            lastStartWait = why
                            return@on
                        }
                        lastStartWait = null
                        startArmed = true
                        nextStartClickTick = clientTick
                    }
                    if (clientTick >= nextStartClickTick) pressStart()
                }
                return@on
            }

            if (!doingSS) return@on
            if (Dungeon.isDead || player.distanceToSqr(startButton.center) > 25) {
                aim = null
                pendingClick = null
                return@on
            }

            if (!auto) {
                aim = null
                pendingClick = null
            }

            if (auto && restartOnBreak && watchForBreak()) return@on

            val now = System.currentTimeMillis()
            pendingClick?.let {
                if (!it.expired(now)) return@on
                trace("pending-timeout") { "pos=${it.pos} ageMs=${now - it.sentAt}" }
                pendingClick = null
            }

            // (the round's buttons are up: ones left from before a restart don't count, or the skip's extra first lantern
            // would stay in the sequence and the first press would be wrong)
            val canClick = buttonsShown || doneFirst
            if (canClick) {
                if (!doneFirst && clicks.size == 3) clicks.removeFirst()
                doneFirst = true
            }

            if (!auto) return@on

            val next = clicks.getOrNull(progress)
            if (rotationMode.selected != RotationAnimation.Mode.None) {
                // While a click is still in flight for the current button, lead the aim by one so the camera
                // moves on to the next button instead of finishing its turn onto the one we already clicked.
                val lead = if (pendingClick != null) 1 else 0
                // Path mode follows the lanterns while the pattern plays, up to the stage's new one: then on to the first press.
                val following = lastLit.takeIf { aimMode.selected == "Path" && !lastLitNew && !buttonsUp() }
                val target = when {
                    clicks.size >= 5 && progress + lead >= clicks.size -> null
                    !doneFirst && startClicks > 1 -> clicks.getOrNull(1)
                    following != null -> following
                    else -> clicks.getOrNull(progress + lead) ?: clicks.firstOrNull()
                }
                if (target != null) aimAtButton(target) else aim = null
            } else aim = null

            val waitReason = clickBlocked(next, canClick, now)
            if (waitReason != null) {
                logWait(waitReason)
                return@on
            }
            if (next == null) return@on
            if (rotationMode.selected != RotationAnimation.Mode.None) {
                // Click with the use key if the crosshair is on it.
                clickIfAimed(next, now)
            } else {
                logWait(null)
                pendingClick = PendingClick(next, now)
                clickButton(next)
            }
        }

        on<RenderEvent.World> {
            if (player.distanceToSqr(startButton.center) > 1600) return@on

            if (doingSS) {
                var finished = false
                var active = false
                EntityUtils.getEntities<ArmorStand>(standBox) { it.distanceTo(player) < 6 }.forEach {
                    val name = it.displayName?.string ?: return@forEach
                    if ("Device Active" in name) finished = true
                    if ("Device" in name) active = true
                }

                val boardCleared = clicks.size == 5 && clicks.all { it.state.isAir }
                val clearedFinalRound = SimonSaysCompletion.clearedFinalRound(progress, clicks.size, boardCleared)
                if (finished || clearedFinalRound) complete(if (finished) "device-active-label" else "final-board-cleared")
                else if (!active) fullReset("device-label-missing")
            }

            if (!solver || !doingSS) return@on

            for (i in progress until clicks.size) {
                val pos = clicks[i]
                val col = when (i - progress) {
                    0 -> firstCol
                    1 -> secondCol
                    else -> thirdCol
                }

                val box = AABB(
                    pos.x + 0.875,
                    pos.y + 0.375,
                    pos.z + 0.3125,
                    pos.x + 1.0,
                    pos.y + 0.625,
                    pos.z + 0.6875
                )
                ctx.drawFilledBox(box, col)
            }
        }
    }

    private fun logWait(reason: String?) {
        if (reason == lastWaitReason) return
        lastWaitReason = reason
        trace("click-gate") { "reason=${reason ?: "ready"} serverTick=$serverTick lastClickTick=$lastSolutionClickTick next=${clicks.getOrNull(progress)} aimReady=${aim?.ready}" }
    }

    private fun fullReset(reason: String = "unspecified") {
        trace("full-reset") { reason }
        lastSolutionClickTick = null
        lastWaitReason = null
        startActive = false
        startStep = 0
        nextStartClickTick = 0
        lastClickTick = Int.MIN_VALUE / 2
        startArmed = false
        ownStartPress = false
        reset()
    }

    override fun onEnable() = fullReset("module-enabled")
    override fun onDisable() = fullReset("module-disabled")

    private fun reset() {
        trace("sequence-reset") { "previous=$clicks" }
        clicks.clear()
        progress = 0
        doneFirst = false
        lastLit = null
        lastLitNew = false
        seenLantern = false
        lastSawButtons = false
        darkSince = null
        buttonsShown = false
        lastPressPos = null
        lastPressTick = null
        releaseTick = null
        doingSS = false
        startTime = 0L
        pendingClick = null
        aim = null
    }

    private fun start(usingCrosshair: Boolean = false) {
        trace("start-request") { "crosshair=$usingCrosshair dead=${Dungeon.isDead} distanceSq=${player.distanceToSqr(startButton.center)} auto=$auto mode=${rotationMode.selected} hit=${mc.hitResult}" }
        if (Dungeon.isDead || player.distanceToSqr(startButton.center) > 25 || startActive || doingSS) return
        if (auto && rotationMode.selected != RotationAnimation.Mode.None && usingCrosshair &&
            (mc.hitResult as? BlockHitResult)?.blockPos != startButton
        ) return

        reset()
        startActive = true
        startStep = 0
        startArmed = false
        nextStartClickTick = clientTick
        trace("start-accepted") { "count=$startClicks startDelay=$startDelay" }
    }

    // One start press with your use key, on the schedule. The sequence is cleared before each, the last one too: a press
    // that lands after the pattern began starts it over, so a lantern lit before it isn't part of the new pattern.
    private fun pressStart() {
        startStep++
        trace("start-use-key") { "step=$startStep count=$startClicks target=${describe(useKeyTarget())}" }
        reset()
        ownStartPress = true
        player.rightClick()
        nextStartClickTick = clientTick + startDelay
        if (startStep >= startClicks) {
            doingSS = true
            startTime = System.currentTimeMillis()
            startActive = false
            startArmed = false
        }
    }

    // What the use key will click this tick: the game works out its crosshair target with this same call later in the
    // tick, just before it handles your keys, from the same camera, rotation and reach (an entity in the way included).
    // Asked here at the tick's start, it's what that press will land on.
    private fun useKeyTarget(): HitResult? = player.raycastHitResult(1.0f, mc.cameraEntity ?: player)

    private fun describe(hit: HitResult?) = when (hit) {
        is EntityHitResult -> "entity ${hit.entity.name.string}"
        is BlockHitResult -> if (hit.type == HitResult.Type.MISS) "nothing in reach" else "block ${hit.blockPos.toShortString()}"
        else -> "nothing"
    }

    private fun clickButton(pos: BlockPos) {
        if (Dungeon.isDead || player.distanceToSqr(pos.center) > 25) return
        lastClickTime = System.currentTimeMillis()
        lastClickTick = serverTick
        trace("aura-click-request") { "pos=$pos distanceSq=${player.distanceToSqr(pos.center)}" }
        AuraManager.interactBlock(pos)
        player.swingHand()
    }

    // Why the click on the next button has to wait, or null if it may go (the crosshair is checked after this).
    private fun clickBlocked(next: BlockPos?, canClick: Boolean, now: Long): String? = when {
        !canClick -> "sequence-not-ready"
        next == null -> "sequence-exhausted"
        next.state.block != Blocks.STONE_BUTTON -> "button-not-present"
        // Concurrent click delay: the turn already started on the last click; only wait if we got here early.
        serverTick - lastClickTick < clickDelay -> "click-delay"
        else -> null
    }

    // Clicks `next` the way you would, from the tick: when the game's own crosshair target is that button it presses your
    // use key, and the game's right-click handler clicks it later this same tick, with this tick's rotation, swing and
    // all. Then it turns straight on to the button after. Returns whether it pressed.
    private fun clickIfAimed(next: BlockPos, now: Long): Boolean {
        val hit = useKeyTarget()
        if (hit !is BlockHitResult || hit.type != HitResult.Type.BLOCK || hit.blockPos != next) {
            // (an entity in the way is the game's target too: a real click would land on it, so it waits)
            logWait(if (hit is EntityHitResult) "entity-under-crosshair" else "crosshair-not-on-next-button")
            return false
        }
        logWait(null)
        // The button to turn to next, captured before the click (progress advances when the packet is sent).
        val following = clicks.getOrNull(progress + 1)
        pendingClick = PendingClick(next, now, byKey = true)
        trace("use-key-click") { "pos=$next hit=${hit.location}" }
        player.rightClick()
        // Start turning to the next button immediately instead of finishing the turn onto the one just clicked. After a
        // stage's last button that's the first one, which the next stage starts with (unless this was the last stage):
        // left to the next tick, the camera stopped on the last button for up to a tick before the pre-aim began.
        val after = following ?: clicks.firstOrNull()?.takeIf { clicks.size < 5 }
        if (after != null) aimAtButton(after) else aim = null
        return true
    }

    private fun buttonsUp() = lanternPositions.any { BlockPos(110, it.y, it.z).state.block == Blocks.STONE_BUTTON }

    // (a press on one of the device's buttons, ours or seen on the wall; the server hasn't let go of it yet)
    private fun notePress(pos: BlockPos) {
        lastPressPos = pos.immutable()
        lastPressTick = serverTick
        releaseTick = null
    }

    private fun deviceActiveLabel() = EntityUtils.getEntities<ArmorStand>(standBox) {
        it.distanceTo(player) < 6 && it.displayName?.string?.contains("Device Active") == true
    }.isNotEmpty()

    private fun complete(source: String) {
        val time = StringUtils.formatTime(System.currentTimeMillis() - startTime)
        modMessage("Simon Says took $time")
        if (announceTime) ChatUtils.command("pc Simon Says took $time")
        trace("completed") { "elapsed=$time source=$source announce=$announceTime" }
        fullReset("completed")
    }

    // A break, as SimonSaysBreak has it: on Hypixel the device can stop with its buttons still up, all pressed and no new
    // lantern. Start is pressed again, once: the next break can only come after a lantern lights in the new round.
    private fun watchForBreak(): Boolean {
        val lit = lanternPositions.any { it.state.block == Blocks.SEA_LANTERN }
        val up = buttonsUp()
        when {
            lit -> { seenLantern = true; lastSawButtons = false; darkSince = null }
            up -> { lastSawButtons = true; darkSince = null }
            seenLantern && darkSince == null -> darkSince = serverTick
        }
        val dark = darkSince?.let { serverTick - it }
        val sinceRelease = releaseTick?.let { serverTick - it }
        val sincePress = lastPressTick?.let { serverTick - it }
        if (!SimonSaysBreak.stopped(lit, up, clicks.size, progress, dark, lastSawButtons, sinceRelease, sincePress)) return false
        // (the device says it's done: finished, not broken)
        if (deviceActiveLabel()) return false
        trace("break-detected") {
            val how = when {
                dark != null -> "dark for $dark server ticks after ${if (lastSawButtons) "the buttons" else "a lantern"}"
                sinceRelease != null -> "no lantern $sinceRelease server ticks after the server let go of the round's last press, buttons still up"
                else -> "no lantern and no release $sincePress server ticks after the round's last press, buttons still up"
            }
            "$how; sequence=$clicks progress=$progress"
        }
        fullReset("break")
        // (start is only ever pressed through the crosshair: with no turning, that's up to you)
        if (rotationMode.selected == RotationAnimation.Mode.None) {
            modMessage("&cSimon Says broke. &fPress start to go again.")
            return true
        }
        modMessage("&cSimon Says broke, &fturning to start to press it again.")
        start()
        return true
    }

    private fun aimAtButton(pos: BlockPos) {
        aim?.let {
            if (it.pos == pos && it.mode == rotationMode.selected &&
                System.currentTimeMillis() - it.startedAt < 2000
            ) return
        }
        val target = Aim(
            pos,
            Vec3(
                pos.x + 0.9375,
                pos.y + 0.5 + Random.nextDouble(-0.045, 0.045),
                pos.z + 0.5 + Random.nextDouble(-0.075, 0.075),
            ),
            rotationMode.selected
        )
        aim = target
        trace("aim-created") { "pos=$pos point=${target.point} mode=${target.mode} yaw=${player.yRot} pitch=${player.xRot}" }
        val currentHit = player.pick(5.0, 1.0f, false) as? BlockHitResult
        if (currentHit?.type == HitResult.Type.BLOCK && currentHit.blockPos == pos) {
            target.ready = true
            trace("aim-already-aligned") { "pos=$pos" }
            return
        }

        val rotatingPlayer = player
        val motion = RotationAnimation(player.yRot.toDouble(), player.xRot.toDouble(), rotationTime, target.mode)
        val limiter = SimonSaysTurnLimiter(maxTurnSpeed.toDouble())
        var wasReady = false

        rotationTask {
            if (aim !== target || mc.player !== rotatingPlayer || !active || !auto ||
                rotationMode.selected == RotationAnimation.Mode.None ||
                rotationMode.selected != target.mode || !(doingSS || startActive) || Dungeon.isDead || distanceToSqr(pos.center) > 25) {
                trace("rotation-cancelled") { "pos=$pos targetChanged=${aim !== target} playerChanged=${mc.player !== rotatingPlayer} active=$active auto=$auto mode=${rotationMode.selected} doing=$doingSS dead=${Dungeon.isDead} distanceSq=${distanceToSqr(pos.center)}" }
                return@rotationTask true
            }
            val direction = getDirection(target.point)
            val step = motion.sample(direction.yaw.toDouble(), direction.pitch.toDouble(), mc.options.sensitivity().get())
            val limited = limiter.sample(yRot.toDouble(), xRot.toDouble(), step.yaw, step.pitch, System.nanoTime() / 1_000_000)
            rotate(limited.yaw, limited.pitch)
            target.ready = step.finished && limited.caughtUp
            if (diagnosticLogging && ((target.ready && !wasReady) || System.currentTimeMillis() - lastRotationLog >= 250)) {
                lastRotationLog = System.currentTimeMillis()
                trace("rotation-sample") { "pos=$pos wantedYaw=${direction.yaw} wantedPitch=${direction.pitch} yaw=${limited.yaw} pitch=${limited.pitch} finished=${target.ready} animationFinished=${step.finished} maxTurnSpeed=$maxTurnSpeed ageMs=${lastRotationLog - target.startedAt}" }
            }
            wasReady = target.ready
            // (clicks are the tick's: the turn just goes on to its aim point)
            target.ready
        }
    }

    // (a use-key click goes out within the tick, so one not seen by the next tick never went; an aura click can queue)
    private class PendingClick(val pos: BlockPos, val sentAt: Long, val byKey: Boolean = false) {
        fun expired(now: Long) = now - sentAt >= if (byKey) 100 else 2000
    }

    private class Aim(val pos: BlockPos, val point: Vec3, val mode: RotationAnimation.Mode) {
        val startedAt = System.currentTimeMillis()
        var ready = false
    }
}
