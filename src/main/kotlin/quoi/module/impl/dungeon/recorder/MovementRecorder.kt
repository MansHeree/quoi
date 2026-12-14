package quoi.module.impl.dungeon.recorder

import net.minecraft.client.KeyMapping
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.ItemStack
import quoi.QuoiMod.logger
import quoi.annotations.AlwaysActive
import quoi.api.commands.internal.BaseCommand
import quoi.api.events.*
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.MutableInput
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom
import quoi.api.skyblock.dungeon.odonscanning.tiles.Rotations
import quoi.api.skyblock.dungeon.odonscanning.tiles.RoomState
import quoi.module.settings.Setting.Companion.json
import quoi.module.settings.UIComponent.Companion.visibleIf
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.module.Module
import quoi.module.impl.dungeon.LegitRoutes
import quoi.utils.ChatUtils.modMessage
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.RotationUtils.rotate
import quoi.utils.skyblock.player.SwapManager
import quoi.utils.skyblock.player.LeapManager
import quoi.api.skyblock.dungeon.enums.DungeonClass
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import java.io.File
import quoi.module.impl.general.AutoHotbar
import quoi.utils.skyblock.player.container.task.ContainerManager
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.BlockHitResult
import quoi.api.colour.Colour
import quoi.api.colour.withAlpha
import quoi.module.settings.UIComponent.Companion.childOf
import quoi.utils.render.drawStyledBox
import quoi.utils.render.drawLine
import quoi.utils.render.drawText
import quoi.utils.render.drawWireFrameBox
import kotlin.math.cos
import kotlin.math.sin
import quoi.utils.skyblock.player.RotationAnimation
import quoi.utils.skyblock.player.container.CONTAINER_MENU
import quoi.utils.skyblock.player.container.IContainerSettings
import quoi.utils.skyblock.player.container.task.ContainerTaskResult
import quoi.utils.skyblock.player.container.task.containerTask
import quoi.utils.skyblock.player.container.task.presets.equipLoadout
import net.minecraft.world.InteractionHand
import quoi.utils.skyblock.player.PlayerUtils.swingHand


private val NO_OFFSET = floatArrayOf(0f, 0f)

/** Another take of a recording: `<name>-take<N>`, recorded by recording `<name>` again. */
internal val TAKE_NAME = Regex("(.+)-take(\\d+)")

/**
 * Records your own movement tick by tick (inputs, camera, position, hotbar, clicks) and replays it.
 * [rooms] picks the context: the F7/M7 boss, or dungeon rooms, whose recordings are saved relative to the room
 * so they play in every copy of it.
 */
abstract class MovementRecorder(
    name: String,
    desc: String,
    private val rooms: Boolean,
    private val commandName: String,
    private val alias: String,
    folderName: String,
    ringsName: String,
) : Module(name, area = null, desc = desc) {
    private val mineTargets by switch("Mine selected blocks", true, "Mine listed blocks under your crosshair while recording or replaying, using your held tool.")
    // (saved under its old name, so a key bound to it before stays bound)
    private val copyBlockKey by keybind("Toggle mining block", desc = "Marks the looked-at block as one of this boss phase's mining targets (copying its coordinates), or unmarks it if it's marked already.")
        .json("Copy + add mining block").onPress {
            if (mc.gui.screen() == null) RecorderMineTargets.toggleLookedAt()
        }
    private val highlightMineTargets by switch("Highlight mining blocks", true, "Outline the blocks marked to mine in the F7/M7 boss.").visibleIf { !rooms }
    private val mineHighlightColour by colourPicker("Mining block colour", Colour.ORANGE.withAlpha(200), allowAlpha = true, desc = "Outline colour of marked mining blocks (the fill is a faint shade of it).")
        .childOf(::highlightMineTargets).visibleIf { !rooms }
    private val mineHighlightDepth by switch("Mining block depth check", false, "Hide the highlight behind other blocks.")
        .childOf(::highlightMineTargets).visibleIf { !rooms }
    private var recordedMineTarget: BossMineTarget? = null
    private val startRings by switch("Start rings", true, "Walk into enabled recording rings to replay them.")
    private val smoothCamera by switch("Smooth camera", true, "Smooth recorded camera velocity between samples without changing movement timing.")
    private val lockInput by switch("Lock input", true, "While a route plays, block mouse and keys instead of stopping it. Chat, command, inventory and Esc still pause; Stop route or /$alias stop stops it.")
    private val stopRouteKey by keybind("Stop route", desc = "Stops the current recording or playback, even with Lock input on.").onPress { if (busy) finish("stopped") }
    private val leverLoadout by slider("Lever loadout", 0, 0, 12, 1, "Loadout slot to equip automatically while a route waits at a lever for its phase. 0 = off.")
    private val leverHotbar by textInput("Lever hotbar", "", 32, "Auto Hotbar preset to equip right after the loadout swap (lever or loadout mark). Empty = off.", "preset name")
    private val debugLoadoutCommand by switch("Debug: run marked command", false, "At a loadout mark, send the command typed there while recording (e.g. /dsc speed 600) instead of equipping the loadout. For practice servers.")
    private val driftLimit by slider("Drift limit", 1.0, 0.25, 3.0, 0.25, "Stop playback when this far from the recorded position.", unit = "blocks")
    private val varyAim by switch("Vary aim", false, "While a route plays, look a little off the recorded aim and back, smoothly and differently every play. " +
        "It's the recorded aim again at every click, use, mining block, leap and terminal, and the yaw stays exact while you walk (it steers you), " +
        "so the route still goes where it was recorded.")
    private val aimVariation by slider("Aim variation", 1.0, 0.25, 3.0, 0.25, "How far the aim may go off the recording.", unit = "°").visibleIf { varyAim }
    private val resyncItem by switch("Resync held item", false, "Before recording or playing, swap to hotbar slot 9 and back so the server knows what you hold. Only needed on practice servers that lose track of it.").visibleIf { rooms }
    private val skipCleared by selector("Skip finished rooms", "All secrets found", listOf("All secrets found", "Checked off on map", "Off"),
        desc = "Don't play a room's route once its secrets are all found (the action bar count, or a green check), or once it's checked off at all.").visibleIf { rooms }
    private val timeline by switch("Timeline", true, "Show a timeline of the route (etherwarps, superbooms, secrets) while it records or plays. /$alias edit <name> opens it as an editor.")
    private val timelineY by slider("Timeline height", 18, 0, 100, 1, "Where the timeline sits, from the top of the screen.", unit = "%").visibleIf { timeline }
    private val timelineWidth by slider("Timeline width", 320, 160, 640, 10, "Timeline width in GUI pixels.").visibleIf { timeline }
    private val rsaGuide by selector("RSA guide", "While recording or editing", listOf("While recording or editing", "Always", "Off"),
        desc = "Draw the room's RSA route (/lr rsa fetch) as numbered waypoints: etherwarp targets, blocks to mine, booms, item uses.").visibleIf { rooms }
    private val folder = File(configPath, folderName).apply { mkdirs() }
    private val ringsFile = File(configPath, ringsName)
    private val rings = ConfigSystem.load(ringsFile) { mutableListOf<BossStartRing>() }
    private val entries = mutableMapOf<String, BossRingEntry>()
    private var lastRingPosition: Vec3? = null
    private val enteringInputs = BossRingInputs()
    private var entryCamera: Pair<Float, Float>? = null
    private var recording: MutableList<BossFrame>? = null
    private var playback: BossRecording? = null
    /** This play's look off the recorded aim (Vary aim), or null. */
    private var aimVary: BossAimVariation? = null
    private var extendAfterPlayback = false
    /** For re-recording from a tick: the route up to there, which the new recording continues. */
    private var continuationBase: BossRecording? = null
    private var routeLabel = ""
    private var floor = ""
    private var phase = ""
    /** For room recordings: the room whose position and rotation the session's coordinates are relative to. */
    private var roomRef: OdonRoom? = null
    private var armed = false
    private var armedWaitTicks = 0
    private var quickMode = false
    private var quickChatPause = false
    private var frameUsed = false
    private var aligning = false
    private var alignment: RotationAnimation? = null
    private var alignTicks = 0
    private var alignmentSettled = 0
    private var startController = TwoAngleAligner()
    // (a leap's teleport into a start ring is often followed by another position from the server a few ticks later)
    private val serverMoves = ServerMoveGuard()
    private var movementCamera: FloatArray? = null
    private var alignmentStepPosition: Vec3? = null
    private var bestAlignDistance = Double.MAX_VALUE
    private var lastAlignProgress = 0
    private val leapMarkers = mutableListOf<BossLeap>()
    private val consumedLeaps = mutableSetOf<Int>()
    private var pendingLeap: BossLeap? = null
    private var leapTarget: String? = null
    private var leapSent = false
    private var leapConfirmed = false
    private var leapPositionReceived = false
    private var leapBaseline = 0L
    private val leapWaiting get() = pendingLeap != null
    private var terminalWaiting = false
    private var terminalSeen = false
    @Volatile private var serverTick = 0
    private var terminalStartTick = 0
    private var terminalStartNanos = 0L
    private val terminalMarkers = mutableListOf<Int>()
    private val consumedTerminals = mutableSetOf<Int>()
    private var index = 0
    private var lastServerTeleport = -100
    private var resyncBudget = 0
    private var phaseWaiting = false
    // lever wait: hold on the click tick (on flat ground from the tick that slides you to rest where the recording
    // stood), then go on from the click
    private var leverHold: Int? = null
    private var leverHoldNeeded = 0
    private val plannedLevers = mutableSetOf<Int>()
    private var leverRest = 0
    // the tick whose left click lands on a lever: the mining hit aims at that lever too
    private var leverAimTick = -1
    // after a lever hold you're already at rest: ignore movement keys until the recording's rest tick (no forward push)
    private var noMoveUntil = -1
    // ...and no drift check until then either (the recording is still sliding there), nor on the click tick itself
    private var leverSettleUntil = -1
    // where the recorded lever click hit the lever: held there you look at it from where you stand (you slide a little
    // after letting go), the click goes with that look (leverFix on leverFixTick), and the camera eases back after it
    private var leverPoint: Vec3? = null
    private var leverHoldNanos = 0L
    private var leverFix = NO_OFFSET
    private var leverFixTick = -1
    private var cameraFloor = -1.0
    private var leverLoadoutDone = false
    private val loadoutMarkers = mutableListOf<Int>()
    private val loadoutCommands = mutableListOf<String?>()
    private val consumedLoadouts = mutableSetOf<Int>()
    private var loadoutWaiting = false
    private var resumeAfterMarker = false
    private var resumeOnInput = false
    private var hotbarPending = false
    // Manual input stops playback, except while held at a lever waiting for its phase (menus and loadout swaps are fine then).
    private val watchingInput get() = playback != null && !armed && !sessionPaused && !leapWaiting && !phaseWaiting && !loadoutWaiting
    private var cameraLag = 0.0
    private var cameraLagNanos = 0L
    private var lastServerKnockback = -100
    /** [playTicks] of the last strong upward push (a lava bounce, what recordings mark), for catching early ones. */
    private var lastServerBounce = -100
    // ticks since playback started; server pushes are timed against this, since resyncs move index around
    private var playTicks = 0
    private val knockbackMarks = mutableListOf<Int>()
    private val secretMarks = mutableListOf<BossSecret>()
    private val consumedKnockbacks = mutableSetOf<Int>()
    private var knockbackWaiting = false
    private var knockbackWaitTicks = 0
    // Teleports (etherwarp, AOTV) land when the server answers, which shifts with ping: playback lines up with the landing.
    private var teleportTicks: List<Int> = emptyList()
    private var teleportWaiting = false
    private var itemResync = 0
    private var resyncBack = 0
    private var teleportWaitTicks = 0
    private var miningTarget: net.minecraft.core.BlockPos? = null
    private var attackHeld = false
    // Clicks pressed and released between two ticks never show as held; remember them for the next frame.
    private var attackClicked = false
    private var useClicked = false
    private var useHeld = false
    private var sessionPaused = false
    private var resumeArmed = false
    private var pausePosition: net.minecraft.world.phys.Vec3? = null
    private var pauseYaw = 0f
    private var pausePitch = 0f
    private val cameraSamples = mutableListOf<BossCameraSample>()
    private val busy get() = recording != null || playback != null
    private var extensionOriginal: BossRecording? = null
    val routeBusy get() = busy
    val routePlaying get() = playback != null
    fun routePause() { if (busy) pauseSession("route paused") }
    fun routeResume() { if (busy) resumeSession() }
    fun routeStop() { if (busy) finish("route stopped") }
    fun noteUse() { if (recording != null && !sessionPaused) useClicked = true }

    init {
        val cmd = BaseCommand(commandName, alias)
        cmd.sub("copyblock") { RecorderMineTargets.copyAndAdd() }.description("Copy and add the block under your crosshair; use the keybind with chat closed.")
        cmd.sub("mineadd") { x: Int, y: Int, z: Int -> RecorderMineTargets.add(x,y,z) }
        cmd.sub("mineremove") { x: Int, y: Int, z: Int -> RecorderMineTargets.remove(x,y,z) }
        cmd.sub("mineclear") { RecorderMineTargets.clear() }
        cmd.sub("minelist") { RecorderMineTargets.list() }
        cmd.sub("leap") { role: String -> recordLeap(role) }.description("Record a leap to healer, mage, berserk, archer, or tank, then continue.")
        cmd.sub("record") { routeName: String -> beginRecord(routeName) }.description("Record a new boss or room route (in a dungeon room it plays in every copy of that room). A name recorded already gets another take; rings and play pick one at random.")
        cmd.sub("play") { routeName: String -> beginPlay(pickTake(routeName)) }.description("Replay a saved boss route from its starting point (one of its takes at random; <name>-take<N> plays that one).")
        cmd.sub("extend") { routeName: String -> beginPlay(routeName, extend = true) }.description("Replay a saved route, pause at its end, then /$alias resume to record a new ending.")
        cmd.sub("stop") { finish("stopped") }.description("Stop playback or save the current recording.")
        cmd.sub("quick") { routeName: String -> quickToggle(routeName) }.description("Start a quick recording; run again to stop and discard it. Closing chat or /$alias save keeps it.")
        cmd.sub("loadoutmark") { markLoadout() }.description("While recording: mark a loadout swap here; playback equips the Lever loadout slot at this point.")
        cmd.sub("save") { if (recording != null) finish("saved") else modMessage("Not recording.") }.description("Save and stop the current recording.")
        cmd.sub("pause") { pauseSession("paused") }.description("Pause recording or playback.")
        cmd.sub("resume") { resumeSession() }.description("Resume the paused recording or playback.")
        cmd.sub("delete") { routeName: String -> deleteRecording(routeName) }.description("Move a saved recording to the deleted backup folder.")
        cmd.sub("ring") { routeName: String -> placeRing(routeName, player.x, player.y, player.z) }.description("Place a playback trigger at your exact feet position, without snapping.")
        cmd.sub("ringsize") { routeName: String, radius: Double -> resizeRing(routeName, radius) }.description("Set trigger radius in blocks (0.35 to 10).")
        cmd.sub("ringhere") { routeName: String -> placeRing(routeName, player.x, player.y, player.z) }.description("Place the trigger at your exact feet position.")
        cmd.sub("ringpos") { routeName: String, x: Double, y: Double, z: Double -> placeRing(routeName,x,y,z) }.description("Place the trigger at exact coordinates near its recorded start.")
        cmd.sub("unring") { routeName: String ->
            rings.removeAll { it.name == routeName }
            entries.remove(routeName)
            ConfigSystem.save(ringsFile, rings)
            modMessage("Removed start ring for $routeName; recording kept.")
        }.description("Remove a playback ring without deleting the recording.")
        cmd.sub("edit") { routeName: String -> openEditor(routeName) }
        if (rooms) cmd.sub("seed") { routeName: String -> beginSeed(routeName) }.description("Record yourself while Legit Routes plays this room's route (e.g. imported RSA rings); walk between the rings, /$alias stop saves.").description("Open a saved recording in the timeline editor: scrub, trim, cut and remove standing-still time.")
        cmd.sub("list") {
            val names = folder.listFiles().orEmpty().filter { it.extension == "json" }.map { it.nameWithoutExtension }
            // (a recording's takes as one: name (3 takes))
            val grouped = names.groupBy { n -> TAKE_NAME.matchEntire(n)?.groupValues?.get(1)?.takeIf { it in names } ?: n }
            modMessage("$name recordings: " + grouped.entries.sortedBy { it.key }.joinToString { (base, takes) -> if (takes.size > 1) "$base (${takes.size} takes)" else base })
        }
        cmd.register()

        on<TickEvent.Server> { serverTick = ticks }

        on<TickEvent.Start>(Priority.LOWEST) {
            if (playback != null) playTicks++
            recordedMineTarget = null
            frameUsed = false
            if (!busy) tickRings()
            if (!busy) return@on
            if (mc.player == null || Dungeon.isDead || !sameContext()) return@on finish("boss floor/phase changed or player unavailable")
            if (leapWaiting) { tickLeap(); return@on }
            if (terminalWaiting) {
                if (isTerminalScreen()) terminalSeen = true
                val skipped = playback != null && TerminalWaitTimeout.shouldSkip(terminalSeen, mc.gui.screen() != null,
                    serverTick - terminalStartTick, System.nanoTime() - terminalStartNanos)
                if ((!terminalSeen && !skipped) || mc.gui.screen() != null) return@on
                terminalWaiting = false
                sessionPaused = false
                modMessage(if (skipped) "Terminal did not open; skipping recorded wait." else "Terminal closed; continuing route.")
                if (skipped) logger.info("[$name] terminal-wait-skipped name=$routeLabel tick=$index serverTicks=${serverTick-terminalStartTick}")
            }
            if (isTerminalScreen()) {
                if (recording != null && terminalMarkers.lastOrNull() != recording!!.size) terminalMarkers.add(recording!!.size)
                if (playback != null) consumedTerminals.add(index)
                waitForTerminal(true)
                return@on
            }
            // A loadout mark typed in chat doesn't save the recording; it stays paused after chat closes
            // and resumes on the first mouse or key input, so standing still isn't recorded.
            if (resumeAfterMarker && mc.gui.screen() == null) {
                resumeAfterMarker = false
                quickChatPause = false
                sessionPaused = true
                resumeOnInput = true
                modMessage("Recording paused after the loadout mark; it resumes when you move the mouse or press a key.")
            }
            if (sessionPaused) return@on
            // Quick mode: chat (or any other screen) closing without /$alias quick saves the recording.
            if (quickChatPause && mc.gui.screen() == null && recording != null) return@on finish("saved")
            if (armed) {
                if (mc.gui.screen() == null && playback != null && movementKeysHeld()) {
                    if (++armedWaitTicks == 40) modMessage("Playback waiting: a movement key (WASD, jump or sneak) is still held.")
                    return@on
                }
                if (mc.gui.screen() != null) return@on
                // Never start moving while a mask equip (or any other menu task) has the inventory open.
                if (playback != null && quoi.utils.skyblock.player.container.task.ContainerManager.active) {
                    if (++armedWaitTicks == 1) modMessage("Playback waiting for the equipment swap to finish.")
                    return@on
                }
                // Slot 9 then back, a tick apart, before anything moves: the server then agrees on the held item.
                if (rooms && resyncItem && !resumeArmed && itemResync < 2) {
                    // the slot to come back to is fixed before the first swap moves us off it
                    if (itemResync == 0) resyncBack = playback?.frames?.first()?.slot ?: player.inventory.selectedSlot
                    if (SwapManager.swapToSlot(if (itemResync == 0) (if (resyncBack == 8) 7 else 8) else resyncBack).success) itemResync++
                    return@on
                }
                enteringInputs.arm(0)
                if (aligning) alignment = RotationAnimation(player.yRot.toDouble(),player.xRot.toDouble(),180)
                armed = false
                if (resumeArmed && !atPausePosition()) {
                    sessionPaused = true
                    return@on modMessage("Return to the pause position and direction before resuming.")
                }
                if (!resumeArmed && !aligning && playback != null && !atStart(playback!!.frames.first())) return@on finish("stand at the recorded start and face its direction")
                val resumed = resumeArmed
                resumeArmed = false
                if (recording != null && !resumed && recording!!.isEmpty()) {
                    // don't record the standing still before your first input; playback would replay it as dead time
                    sessionPaused = true
                    resumeOnInput = true
                    return@on modMessage("Recording $routeLabel starts on your first mouse movement or key. /$alias stop saves it.")
                }
                modMessage(if (recording != null) "Recording $routeLabel. /$alias stop saves it." else "Playing $routeLabel. Move the mouse or press a key to stop.")
            } else if (mc.gui.screen() != null) {
                if (phaseWaiting) return@on // free to use menus (e.g. /loadouts) while held at a lever
                if (quickMode && recording != null) { quickChatPause = true; frameUsed = false; return@on }
                return@on pauseSession("screen opened; /$alias resume to continue")
            }
            frameUsed = false
            val route = playback ?: return@on
            if (aligning && !tickAlignment(route.frames.first())) return@on
            val leap = route.leaps.orEmpty().firstOrNull { it.tick == index && index !in consumedLeaps }
            if (leap != null) {
                consumedLeaps.add(index)
                startLeap(leap)
                return@on
            }
            if (index in route.terminalWaits.orEmpty() && consumedTerminals.add(index)) {
                waitForTerminal(false)
                return@on
            }
            if (index in route.loadoutSwaps.orEmpty() && consumedLoadouts.add(index) && runLoadoutMark(route, index)) loadoutWaiting = true
            if (loadoutWaiting) {
                if (swapBusy()) {
                    frameUsed = false
                    setActions(false, false)
                    mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false, false, false, false, false, false, false)
                    return@on
                }
                loadoutWaiting = false
            }
            leverHold?.let { lever -> if (holdForLever(route, lever)) return@on }
            if (leverHold == null && planLeverStop(route)) return@on
            // A bounce that lands before the recorded one (you got to the lava sooner): go to the recorded bounce now,
            // like an early teleport, instead of playing the frames before it while you're already flying up.
            BossReplayChecks.earlyBounceTick(route.knockbacks.orEmpty(), index, playTicks - lastServerBounce)
                ?.takeIf { it !in consumedKnockbacks }?.let { bounce ->
                    logger.info("[$name] bounce landed early: tick $index -> $bounce")
                    cameraLag = cameraOffset() + (index - bounce)
                    cameraLagNanos = System.nanoTime()
                    index = bounce
                }
            if (index in route.knockbacks.orEmpty() && index !in consumedKnockbacks) {
                // Hold here until the recorded server push (lava bounce) actually arrives; give up after 10 ticks.
                if (playTicks - lastServerKnockback <= 3 || knockbackWaitTicks >= 10) {
                    consumedKnockbacks.add(index)
                    logger.info("[$name] knockback-sync tick=$index waited=$knockbackWaitTicks arrived=${playTicks - lastServerKnockback <= 3}")
                    knockbackWaiting = false
                    knockbackWaitTicks = 0
                } else {
                    knockbackWaiting = true
                    knockbackWaitTicks++
                    frameUsed = false
                    return@on
                }
            }
            if (syncTeleport(route)) return@on
            if (index >= route.frames.size) {
                if (extendAfterPlayback) beginContinuation(continuationBase ?: route) else finish("playback complete")
                return@on
            }
            var frame = route.frames[index]
            var distance = BossReplayChecks.distance(frame, player.x, player.y, player.z)
            // (just after a lever wait you stand where the recording comes to rest: its slide there isn't drift, and the click goes)
            val settling = index <= leverSettleUntil
            // (once past, a resync back over the lever later doesn't hold still or skip the check again)
            if (!settling) leverSettleUntil = -1
            if (index >= noMoveUntil) noMoveUntil = -1
            if (leverFixTick >= 0 && index > leverFixTick + 5) leverFixTick = -1
            if (!settling && distance > driftLimit && resyncBudget > 0) {
                // On a laggy server the same path can arrive a few ticks late (or early): continue from the recorded tick we are actually at.
                BossReplayChecks.resync(route.frames, index, player.x, player.y, player.z, driftLimit)?.let { synced ->
                    logger.info("[$name] resync tick=$index -> $synced off=${"%.2f".format(distance)}")
                    resyncBudget--
                    // Let the camera ease back instead of snapping to the earlier tick.
                    cameraLag = cameraOffset() + (index - synced)
                    cameraLagNanos = System.nanoTime()
                    index = synced
                    frame = route.frames[index]
                    distance = BossReplayChecks.distance(frame, player.x, player.y, player.z)
                }
            }
            if (!settling && distance > driftLimit) {
                val cause = when {
                    playTicks - lastServerTeleport <= 3 -> " (server teleported you back ${playTicks - lastServerTeleport} ticks ago - lagback)"
                    playTicks - lastServerKnockback <= 10 -> " (server knockback ${playTicks - lastServerKnockback} ticks ago - late Bonzo/explosion push from ping)"
                    else -> ""
                }
                logger.info("[$name] drift tick=$index expected=(${frame.x}, ${frame.y}, ${frame.z}) actual=${player.position()} teleportTick=$lastServerTeleport knockbackTick=$lastServerKnockback")
                return@on finish("position drift ${"%.2f".format(distance)} blocks at tick $index$cause")
            }
            // Items are found by ID anywhere in the hotbar; if one is briefly missing, keep going with what is held.
            // While Auto Invincibility rod-swaps to Phoenix, leave the hotbar to it.
            if (!quoi.module.impl.floor7.AutoInvincibility.swappingForRoute) {
                BossReplayChecks.findSlot((0..8).map { itemId(player.inventory.getItem(it)) }, frame.slot, frame.item)
                    ?.let { SwapManager.swapToSlot(it) }
            }
            tickAim(index).let { (dy, dp) -> player.rotate(frame.yaw + dy, (frame.pitch + dp).coerceIn(-90f, 90f)) }
            mc.hitResult = player.pick(player.blockInteractionRange(), 1f, false)
            // a lever flips on either click: a left click that lands on one waits for its phase as a right click does
            val useClick = frame.use && !useHeld
            val recordedLever = if (useClick || frame.attack) leverClickAt(route.frames, index) else null
            val leverHit = frame.attack && recordedLever != null
            leverAimTick = if (leverHit) index else -1
            if ((useClick || leverHit) && waitForLeverPhase(route, recordedLever)) return@on
            if (useClick || leverHit) aimAtRecordedLever(route.frames, index)
            if (needsTntClick(route, index) && mc.hitResult?.type == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                KeyMapping.click(mc.options.keyAttack.key)
                logger.info("[$name] tnt-click tick=$index target=${(mc.hitResult as? net.minecraft.world.phys.BlockHitResult)?.blockPos}")
            }
            mc.crosshairPickEntity = null
            setActions(frame.attack, frame.use)
        }

        on<KeyEvent.Input>(Priority.LOWEST) {
            if (!busy) return@on
            if (mc.gui.screen() != null || leapWaiting || phaseWaiting || loadoutWaiting) {
                input = MutableInput()
                return@on
            }
            if (armed || sessionPaused) return@on
            val route = playback
            if (route != null) {
                val physicalInputs = inputMask(clientInput)
                if (!lockInput && enteringInputs.isManual(physicalInputs)) {
                    finish("manual movement input")
                    return@on
                }
                if (aligning) {
                    val first = route.frames.first()
                    input = MutableInput()
                    input.shift = true
                    if (serverMoves.settling) return@on
                    if (BossReplayChecks.yawError(player.yRot,first.yaw) < 1f && kotlin.math.abs(player.xRot-first.pitch) < 1f) {
                        val step = startController.next(player, Vec3(first.x,first.y,first.z))
                        input = step.input
                        step.yaw?.let { yaw ->
                            alignmentStepPosition = player.position()
                            movementCamera = floatArrayOf(player.yRot, player.xRot, player.yRotO, player.xRotO)
                            player.yRot = yaw
                        }
                    }
                    return@on
                }
                if (teleportWaiting) {
                    // standing still (sneak kept) while the teleport is on its way
                    input = MutableInput(false, false, false, false, false, route.frames.getOrNull(index - 1)?.sneak ?: false, false)
                    return@on
                }
                if (knockbackWaiting) {
                    // keep the previous tick's inputs while the push is on its way
                    route.frames.getOrNull(index - 1)?.let { input = MutableInput(it.forward, it.backward, it.left, it.right, it.jump, it.sneak, it.sprint) }
                    return@on
                }
                val f = route.frames.getOrNull(index) ?: return@on
                input = if (index < noMoveUntil) MutableInput(false, false, false, false, false, f.sneak, f.sprint)
                    else MutableInput(f.forward, f.backward, f.left, f.right, f.jump, f.sneak, f.sprint)
                frameUsed = true
            } else {
                val frames = recording ?: return@on
                if (frames.size >= 12000) return@on finish("10-minute recording limit")
                frames.add(BossFrame(player.x, player.y, player.z, player.yRot, player.xRot,
                    input.forward, input.backward, input.left, input.right,
                    input.jump, input.shift, input.sprint, player.inventory.selectedSlot,
                    itemId(player.mainHandItem), mc.options.keyAttack.isDown || attackClicked || recordedMineTarget != null,
                    mc.options.keyUse.isDown || useClicked, recordedMineTarget))
                attackClicked = false
                useClicked = false
            }
        }
        on<TickEvent.End> {
            serverMoves.tick()
            alignmentStepPosition?.let { start ->
                mc.player?.let { logger.info("[$name] align-step displacement=${it.position().subtract(start)} sprint=${it.isSprinting} speed=${it.speed}") }
                alignmentStepPosition = null
            }
            restoreMovementCamera()
            if (playback != null && frameUsed && !sessionPaused && !armed && !aligning && !leapWaiting) index++
        }
        on<KeyEvent.Press>(Priority.HIGHEST) {
            if (resumeOnInput && key != mc.options.keyChat.key.value && key != mc.options.keyCommand.key.value) resumeFromMark()
            if (watchingInput) {
                if (key == mc.options.keySprint.key.value) return@on // route controls sprint itself
                if (key == mc.options.keyChat.key.value || key == mc.options.keyCommand.key.value || key == mc.options.keyInventory.key.value) pauseSession("screen opened")
                // Locked: swallow the key (keybinds included) so a stray press can't throw the route off; Esc still opens the menu and pauses.
                else if (lockInput) { if (quoi.api.input.Keyboard.key(key) == stopRouteKey.key) finish("stopped") else if (key != quoi.api.input.Keybinds.KEY_ESCAPE) cancel() }
                else finish("manual keyboard input: ${com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM.getOrCreate(key).displayName.string} (key $key)")
            }
        }
        on<MouseEvent.Move>(Priority.HIGHEST) {
            if (resumeOnInput && (mx != 0.0 || my != 0.0)) resumeFromMark()
            if (watchingInput && (mx != 0.0 || my != 0.0)) { if (lockInput) cancel() else finish("manual mouse movement") }
        }
        on<MouseEvent.Click>(Priority.HIGHEST) {
            if (recording != null && state && mc.gui.screen() == null) {
                val pressed = com.mojang.blaze3d.platform.InputConstants.Type.MOUSE.getOrCreate(button)
                if (pressed == mc.options.keyAttack.key) attackClicked = true
                if (pressed == mc.options.keyUse.key) useClicked = true
            }
            if (resumeOnInput && state) resumeFromMark()
            if (watchingInput) {
                if (!lockInput) { if (state) finish("manual mouse click") }
                else if (state && quoi.api.input.Mouse.key(button) == stopRouteKey.key) finish("stopped")
                else cancel()
            }
        }
        on<MouseEvent.Scroll>(Priority.HIGHEST) { if (watchingInput) { if (lockInput) cancel() else finish("manual scroll") } }
        on<ChatEvent.Packet> {
            if (leapWaiting && leapSent && unformatted == "You have teleported to $leapTarget!") leapConfirmed = true
        }
        // On a practice server (p3sim) "/dsc speed ..." stands in for the real loadout swap: mark it in the recording.
        on<PacketEvent.Sent> {
            if (recording == null) return@on
            val command = when (val p = packet) {
                is net.minecraft.network.protocol.game.ServerboundChatCommandPacket -> p.command()
                is net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket -> p.command()
                else -> return@on
            }
            if (command.trim().startsWith("dsc speed", ignoreCase = true)) markLoadout(command.trim())
        }
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> {
            if (leapWaiting && leapSent) leapPositionReceived = true
            if (playback != null) lastServerTeleport = playTicks
            serverMoves.moved(aligning)
        }
        on<PacketEvent.ReceivedPost, net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket> {
            if (packet.id != mc.player?.id) return@on
            if (playback != null) lastServerKnockback = playTicks
            if (playback != null && packet.movement.y >= 1.5) lastServerBounce = playTicks
            // Strong upward pushes (lava bounces) are server-timed: mark them so playback can wait for them on laggier servers.
            val frames = recording
            if (frames != null && !sessionPaused && packet.movement.y >= 1.5 && knockbackMarks.lastOrNull() != frames.size) knockbackMarks.add(frames.size)
        }
        on<DungeonEvent.Secret.Interact> { markSecret("chest") }
        on<DungeonEvent.Secret.Item> { markSecret("item") }
        on<DungeonEvent.Secret.Bat> { markSecret("bat") }
        on<WorldEvent.Change> { if (busy) finish("world changed"); entries.clear(); lastRingPosition = null }
        on<RenderEvent.Overlay> {
            if (!timeline || mc.gui.screen() is RecordingEditorScreen || mc.gui.hud.isHidden()) return@on
            val route = playback
            val frames = recording
            val (total, tick, events) = when {
                route != null -> Triple(route.frames.size, index, playbackEvents)
                frames != null -> Triple(frames.size, frames.size, recordingEvents(frames))
                else -> return@on
            }
            val width = timelineWidth.coerceAtMost(ctx.guiWidth() - 8)
            val y = ((ctx.guiHeight() - RouteTimeline.HEIGHT) * timelineY / 100)
            RouteTimeline.draw(ctx, (ctx.guiWidth() - width) / 2, y, width, total, events, tick)
        }
        on<RenderEvent.World> {
            editor?.let { e -> if (mc.gui.screen() === e) e.renderWorld(ctx) }
            // the blocks marked to mine (Toggle mining block), on this boss
            if (!rooms && enabled && highlightMineTargets && Dungeon.inBoss) for (t in RecorderMineTargets.markedOnThisBoss()) {
                val box = net.minecraft.world.phys.AABB(t.x.toDouble(), t.y.toDouble(), t.z.toDouble(), t.x + 1.0, t.y + 1.0, t.z + 1.0)
                ctx.drawStyledBox("Filled box", box, mineHighlightColour, mineHighlightColour.withAlpha(40), 2f, mineHighlightDepth)
            }
            if (rooms && enabled) when (rsaGuide.selected) {
                "Always" -> drawRsaGuide(ctx)
                "While recording or editing" -> if (recording != null || mc.gui.screen() is RecordingEditorScreen) drawRsaGuide(ctx)
            }
            if (!enabled || !startRings || !Dungeon.inDungeons) return@on
            rings.mapNotNull { worldRing(it) }.forEach { ring ->
                val center = Vec3(ring.x, ring.y + 0.03, ring.z)
                if (player.position().distanceToSqr(center) > 4096) return@forEach
                val points = (0..48).map { i ->
                    val angle = i * Math.PI * 2 / 48
                    center.add((ring.radius ?: 1.0)*cos(angle), 0.0, (ring.radius ?: 1.0)*sin(angle))
                }
                ctx.drawLine(points, Colour.CYAN, false, 3f)
                ctx.drawText(net.minecraft.network.chat.Component.literal(ring.name), center.add(0.0,0.5,0.0), Colour.CYAN, depth = false)
                val yaw = Math.toRadians(ring.yaw.toDouble())
                ctx.drawLine(listOf(center, center.add(-sin(yaw)*0.7, 0.0, cos(yaw)*0.7)), Colour.YELLOW, false, 3f)
            }
        }
    }

    private var playbackEvents: List<RouteAction> = emptyList()
    private var recordedEvents: Pair<Int, List<RouteAction>> = -1 to emptyList()

    private fun recordingEvents(frames: List<BossFrame>): List<RouteAction> {
        // Recomputed once per recorded tick, not per rendered frame.
        if (recordedEvents.first != frames.size) recordedEvents = frames.size to RecordingEdits.actions(
            BossRecording(floor = floor, phase = phase, frames = frames.toList(), terminalWaits = terminalMarkers.toList(), leaps = leapMarkers.toList(),
                loadoutSwaps = loadoutMarkers.toList(), secrets = secretMarks.toList()))
        return recordedEvents.second
    }

    fun cameraFrame(partialTick: Float, yaw: Float, pitch: Float): FloatArray? {
        if (!busy || armed || sessionPaused || leapWaiting || mc.gui.screen() != null) return null
        if (aligning) {
            val f = playback?.frames?.firstOrNull() ?: return null
            val step = alignment?.sample(f.yaw.toDouble(),f.pitch.toDouble(),mc.options.sensitivity().get()) ?: return null
            player.rotate(step.yaw,step.pitch)
            return floatArrayOf(step.yaw.toFloat(),step.pitch.toFloat())
        }
        recording?.let { frames ->
            if (frames.isNotEmpty() && cameraSamples.size < 1000000) {
                val tick = (frames.size - 1 + partialTick.toDouble()).coerceAtLeast(0.0)
                if (cameraSamples.lastOrNull()?.tick?.let { tick > it } != false) cameraSamples.add(BossCameraSample(tick, yaw, pitch))
            }
            return null
        }
        val route = playback ?: return null
        // (held at a lever: the click's look, on the lever)
        val base = leverHold ?: index
        var tick = (base - 1 + (if (phaseWaiting || loadoutWaiting || knockbackWaiting) 1.0 else partialTick.toDouble()) + cameraOffset()).coerceAtLeast(0.0)
        // (the click right after a lever wait keeps the wait's look instead of stepping back a tick)
        if (cameraFloor >= 0) { if (tick < cameraFloor) tick = cameraFloor else cameraFloor = -1.0 }
        val sample = BossCameraTrack.sample(route.camera.orEmpty(), tick, smoothCamera)
            ?: route.frames.getOrNull((base-1).coerceAtLeast(0))?.let { BossCameraSample(tick,it.yaw,it.pitch) } ?: return null
        val entry = entryCamera
        val (vy, vp) = aimOffset(tick)
        val (ly, lp) = leverCameraTurn(route, tick, partialTick)
        val dy = vy + ly
        val dp = vp + lp
        if (entry != null && tick < 3.0) {
            val u = (tick/3.0).toFloat().coerceIn(0f,1f)
            val blend = u*u*(3-2*u)
            val delta = ((sample.yaw+dy-entry.first+180f)%360f+360f)%360f-180f
            return followCamera(entry.first+delta*blend, entry.second+((sample.pitch+dp).coerceIn(-90f, 90f)-entry.second)*blend)
        }
        return followCamera(sample.yaw + dy, (sample.pitch + dp).coerceIn(-90f, 90f))
    }

    /** This play's look off the recorded aim at [tick] (yaw, pitch): none without Vary aim. */
    private fun aimOffset(tick: Double): FloatArray = aimVary?.takeIf { playback != null }?.at(tick) ?: NO_OFFSET

    /** The look to add on tick [i]: Vary aim's, and on a lever clicked after a wait the turn onto that lever. */
    private fun tickAim(i: Int): FloatArray {
        val vary = aimOffset(i.toDouble())
        return if (i != leverFixTick) vary else floatArrayOf(vary[0] + leverFix[0], vary[1] + leverFix[1])
    }

    /**
     * The turn from the lever click's recorded look onto the lever as seen from [eye]: nothing where the recording stood,
     * a little once you've slid on after letting go (the recorded look can then miss the lever).
     */
    private fun leverTurn(frames: List<BossFrame>, lever: Int, eye: Vec3): FloatArray {
        val point = leverPoint ?: return NO_OFFSET
        val look = lookAt(eye, point)
        val f = frames[lever]
        return floatArrayOf(net.minecraft.util.Mth.wrapDegrees(look[0] - f.yaw), look[1] - f.pitch)
    }

    /** The camera's turn onto the lever: eased in while held there, kept for the click, eased out over 4 ticks after it. */
    private fun leverCameraTurn(route: BossRecording, tick: Double, partialTick: Float): FloatArray {
        val lever = leverHold
        val turn: FloatArray
        val weight: Float
        if (lever != null) {
            turn = leverTurn(route.frames, lever, player.getEyePosition(partialTick))
            weight = smoothStep((System.nanoTime() - leverHoldNanos) / 250_000_000.0)
        } else {
            if (leverFixTick < 0) return NO_OFFSET
            turn = leverFix
            weight = 1f - smoothStep((tick - leverFixTick) / 4.0)
        }
        return floatArrayOf(turn[0] * weight, turn[1] * weight)
    }

    private fun smoothStep(x: Double): Float = x.coerceIn(0.0, 1.0).let { (it * it * (3 - 2 * it)).toFloat() }

    /** The (yaw, pitch) looking from [eye] at [point]. */
    private fun lookAt(eye: Vec3, point: Vec3): FloatArray {
        val d = point.subtract(eye)
        return floatArrayOf(Math.toDegrees(kotlin.math.atan2(-d.x, d.z)).toFloat(),
            Math.toDegrees(-kotlin.math.atan2(d.y, kotlin.math.sqrt(d.x * d.x + d.z * d.z))).toFloat())
    }

    /** Ticks whose recorded look is on a listed mining block: mined through the crosshair, so the aim stays exact there. */
    private fun mineLookTicks(route: BossRecording): Set<Int> {
        if (!mineTargets) return emptySet()
        val level = mc.level ?: return emptySet()
        val p = mc.player ?: return emptySet()
        val reach = p.blockInteractionRange()
        return route.frames.indices.filterTo(HashSet()) { i ->
            val f = route.frames[i]
            val eye = Vec3(f.x, f.y + if (f.sneak) 1.27 else 1.62, f.z)
            val hit = level.clip(net.minecraft.world.level.ClipContext(eye, eye.add(Vec3.directionFromRotation(f.pitch, f.yaw).scale(reach)),
                net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            hit.type == net.minecraft.world.phys.HitResult.Type.BLOCK && RecorderMineTargets.find(hit.blockPos) != null
        }
    }

    // Keep the player's own rotation on the per-frame camera so the hand and crosshair don't step at 20 Hz.
    private fun followCamera(yaw: Float, pitch: Float): FloatArray {
        mc.player?.let {
            it.yRot = yaw; it.xRot = pitch
            it.yRotO = yaw; it.xRotO = pitch
        }
        return floatArrayOf(yaw, pitch)
    }

    private fun cameraOffset(): Double {
        if (cameraLag == 0.0) return 0.0
        val offset = cameraLag * kotlin.math.exp(-(System.nanoTime() - cameraLagNanos) / 150_000_000.0)
        if (kotlin.math.abs(offset) < 0.01) cameraLag = 0.0
        return offset
    }

    private fun inputMask(input: net.minecraft.world.entity.player.Input): Int =
        (if (input.forward()) 1 else 0) or (if (input.backward()) 2 else 0) or
        (if (input.left()) 4 else 0) or (if (input.right()) 8 else 0) or
        (if (input.jump()) 16 else 0) or (if (input.shift()) 32 else 0)

    private fun readRoute(name: String): BossRecording? {
        if (!BossReplayChecks.validName(name)) return null
        return runCatching { File(folder, "$name.json").reader().use { ConfigSystem.gson.fromJson(it, BossRecording::class.java) } }
            .getOrNull()?.takeIf { runCatching { BossReplayChecks.validate(it) }.getOrDefault(false) }
    }

    private fun addRing(name: String) {
        val route = readRoute(name) ?: return modMessage("Recording missing or invalid: $name")
        // Room rings stay in room coordinates, like the recording's frames.
        val f = route.frames.first()
        rings.removeAll { it.name == name }
        rings.add(BossStartRing(name,route.floor,route.phase,f.x,f.y,f.z,f.yaw))
        entries[name] = BossRingEntry()
        ConfigSystem.save(ringsFile,rings)
        modMessage("Start ring enabled for $name at ${f.x}, ${f.y}, ${f.z}. Leave and walk into it to play.")
    }

    internal var editor: RecordingEditorScreen? = null

    private fun openEditor(routeName: String) {
        if (busy) return modMessage("Stop the current recording/playback first.")
        val route = readRoute(routeName) ?: return modMessage("Recording missing or invalid: $routeName")
        // Opened from chat: switch screens once chat has closed.
        val screen = RecordingEditorScreen(this, routeName, route)
        editor = screen
        mc.execute { mc.gui.setScreen(screen) }
    }

    /** The recording in world coordinates, for drawing it: room routes only while you're in a copy of that room. */
    /** From the editor: play [route] from [tick], or keep it up to [tick] and record a new ending from there. */
    internal fun editorPlay(name: String, route: BossRecording, tick: Int, rerecord: Boolean) =
        beginPlay(name, source = route, startAt = tick, rerecord = rerecord)

    internal fun editorWorld(route: BossRecording): BossRecording? =
        if (route.floor == RoomFrames.ROOM) currentRoom()?.takeIf { it.name == route.phase }?.let { RoomFrames.toWorld(route, it) } else route

    internal fun editorSave(name: String, original: BossRecording, route: BossRecording): Boolean {
        if (busy && routeLabel == name) { modMessage("Stop the current recording/playback first."); return false }
        if (!runCatching { BossReplayChecks.validate(route) }.getOrDefault(false)) { modMessage("Edited recording is invalid; not saved."); return false }
        val destination = File(folder, "$name.json")
        val result = runCatching {
            if (destination.exists()) destination.copyTo(File(File(folder, "backups").apply { mkdirs() }, "$name-before-edit-${System.nanoTime()}.json"))
            ConfigSystem.save(destination, route).getOrThrow()
        }
        if (result.isFailure) {
            logger.error("[$name] Edit save failed", result.exceptionOrNull())
            modMessage("Save failed: ${result.exceptionOrNull()?.message}")
            return false
        }
        // A trimmed start moves where playback begins, so the ring follows it (keeping its size).
        val ring = rings.firstOrNull { it.name == name }
        if (ring != null && original.frames.first() != route.frames.first()) {
            val f = route.frames.first()
            rings[rings.indexOf(ring)] = ring.copy(x = f.x, y = f.y, z = f.z, yaw = f.yaw)
            ConfigSystem.save(ringsFile, rings)
            modMessage("Moved the start ring for $name to the new start.")
        }
        modMessage("Saved $name: ${route.frames.size} ticks (${RouteTimeline.seconds(route.frames.size)} s). Backup kept in ${folder.name}/backups.")
        return true
    }

    private fun resizeRing(name: String, radius: Double) {
        if (!radius.isFinite() || radius !in 0.35..10.0) return modMessage("Radius must be 0.35 to 10 blocks.")
        val i = rings.indexOfFirst { it.name == name }
        if (i < 0) return modMessage("Add the ring first: /$alias ring $name")
        rings[i] = rings[i].copy(radius=radius)
        entries[name] = BossRingEntry()
        ConfigSystem.save(ringsFile,rings)
        modMessage("$name ring radius: $radius blocks.")
    }

    private fun placeRing(name: String, x: Double, y: Double, z: Double) {
        val stored = readRoute(name) ?: return modMessage("Recording missing or invalid.")
        val room = if (stored.floor == RoomFrames.ROOM) currentRoom()?.takeIf { it.name == stored.phase } ?: return modMessage("Stand in ${stored.phase} to place its trigger.") else null
        val route = room?.let { RoomFrames.toWorld(stored, it) } ?: stored
        val f = route.frames.first()
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || BossReplayChecks.distance(f,x,y,z)>4.0 || kotlin.math.abs(y-f.y)>0.5)
            return modMessage("Place the trigger within 4 blocks of the recorded start, on the same level.")
        val old = rings.firstOrNull { it.name == name }
        rings.removeAll { it.name == name }
        val ring = BossStartRing(name,route.floor,route.phase,x,y,z,f.yaw,old?.radius)
        rings.add(room?.let { RoomFrames.toRoom(ring, it) } ?: ring)
        entries[name] = BossRingEntry()
        ConfigSystem.save(ringsFile,rings)
        modMessage("$name trigger placed at $x, $y, $z. Playback still aligns to the recorded start.")
    }

    private fun tickAlignment(f: BossFrame): Boolean {
        alignTicks++
        val distance = BossReplayChecks.distance(f,player.x,player.y,player.z)
        when (serverMoves.check()) {
            ServerMoveGuard.Verdict.GIVE_UP -> {
                finish("the server kept moving you while lining up at the start")
                return false
            }
            ServerMoveGuard.Verdict.RESTART -> {
                // (the server put you back, undoing the steps: line up again from here once it's settled)
                logger.info("[$name] align-restart the server moved you: restart=${serverMoves.restarts} error=$distance pos=${player.position()}")
                startController = TwoAngleAligner()
                alignmentSettled = 0
                bestAlignDistance = Double.MAX_VALUE
                lastAlignProgress = alignTicks
            }
            ServerMoveGuard.Verdict.CARRY_ON -> Unit
        }
        if (distance < bestAlignDistance-0.001) { bestAlignDistance=distance; lastAlignProgress=alignTicks }
        val ready = !serverMoves.settling && !startController.hasPendingSteps && player.onGround() && BossReplayChecks.alignedStart(f,player.x,player.y,player.z,player.yRot,player.xRot,player.deltaMovement.horizontalDistanceSqr())
        alignmentSettled = if (ready) alignmentSettled + 1 else 0
        if (alignTicks % 10 == 0) logger.info("[$name] align tick=$alignTicks error=$distance velocity=${player.deltaMovement} grounded=${player.onGround()} settled=$alignmentSettled")
        if (alignmentSettled >= 2) {
            aligning=false
            entryCamera=null
            modMessage("Aligned; starting $routeLabel.")
            return true
        }
        if (startController.finished && !ready) {
            finish("alignment missed by ${"%.4f".format(distance)} blocks; stopped without a second correction")
            return false
        }
        if (distance>16 || kotlin.math.abs(player.y-f.y)>0.75 || alignTicks-lastAlignProgress>60) finish("cannot align to start; path obstructed or wrong height")
        return false
    }

    // Levers can't be flipped before their phase starts, so hold at the lever until it does.
    /**
     * Starts a lever hold if a lever click needing a wait is coming and this is the tick to stop; true if holding. The
     * recording plays right up to the click and holds there, where it clicked; only on flat ground is movement let go a
     * little earlier, so the slide ends where the recording stood.
     */
    private fun planLeverStop(route: BossRecording): Boolean {
        val frames = route.frames
        val current = Floor7.getPhase().ordinal
        // (with the phase unknown there's nothing to wait for)
        if (current == 0) return false
        var lever = -1
        var needed = 0
        var target: BlockHitResult? = null
        for (i in maxOf(index, 1)..minOf(index + 12, frames.size - 1)) {
            if (i in plannedLevers) continue
            val hit = leverClickAt(frames, i) ?: continue
            needed = BossReplayChecks.phaseAtY(hit.blockPos.y)
            if (current >= needed) {
                plannedLevers.add(i)
                continue
            }
            lever = i
            target = hit
            break
        }
        if (lever < 0 || target == null) return false
        val rest = BossReplayChecks.restIndex(frames, lever)
        val stopAt = BossReplayChecks.plannedStopTick(frames, index, lever, frames[rest]) ?: lever
        if (stopAt > index) return false
        startLeverHold(route, lever, rest, needed, target)
        return holdForLever(route, lever)
    }

    private fun startLeverHold(route: BossRecording, lever: Int, rest: Int, needed: Int, hit: BlockHitResult) {
        plannedLevers.add(lever)
        leverHold = lever
        leverRest = rest
        leverHoldNeeded = needed
        leverPoint = hit.location
        leverHoldNanos = System.nanoTime()
        phaseWaiting = true
        // the camera eases onto the click's look (on the lever) for the wait
        cameraLag = cameraOffset() + (index - lever)
        cameraLagNanos = System.nanoTime()
        val spot = route.frames[rest]
        logger.info("[$name] lever-hold tick=$index lever=$lever rest=$rest needed=P$needed " +
            "off=${"%.2f".format(BossReplayChecks.distance(route.frames[index], player.x, player.y, player.z))} " +
            "spot=(${"%.2f".format(spot.x)}, ${"%.2f".format(spot.y)}, ${"%.2f".format(spot.z)})")
        modMessage("Waiting at the lever for P$needed to start. You can open menus or swap loadouts now; movement stays blocked.")
    }

    /**
     * The block the recording was looking at on tick [i]: same map, recorded position and aim, from the recording's own
     * eye height. Yours can differ: the start aligner holds sneak, so a route starting by a lever cast from crouching
     * height, missed the lever and never planned its wait.
     */
    private fun recordedHit(frames: List<BossFrame>, i: Int): BlockHitResult {
        val f = frames[i]
        val eye = Vec3(f.x, f.y + quoi.utils.skyblock.player.PlayerUtils.getEyeHeight(BossReplayChecks.crouchedAt(frames, i)), f.z)
        val end = eye.add(Vec3.directionFromRotation(f.pitch, f.yaw).scale(player.blockInteractionRange()))
        return level.clip(net.minecraft.world.level.ClipContext(eye, end, net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player))
    }

    /**
     * The recorded lever click starting on tick [i], if there is one: a right click starting there, or a left click landing
     * on a lever there (a lever flips on either; a held left click counts where it first lands on that lever).
     */
    private fun leverClickAt(frames: List<BossFrame>, i: Int): BlockHitResult? {
        if (i <= 0 || i >= frames.size) return null
        val f = frames[i]
        val prev = frames[i - 1]
        val useStart = f.use && !prev.use
        if (!useStart && !f.attack) return null
        val hit = recordedHit(frames, i)
        if (hit.type != net.minecraft.world.phys.HitResult.Type.BLOCK ||
            level.getBlockState(hit.blockPos).block !is net.minecraft.world.level.block.LeverBlock) return null
        if (!useStart && prev.attack && recordedHit(frames, i - 1).blockPos == hit.blockPos) return null
        return hit
    }

    /** Small position differences can make the recorded aim miss a lever: aim at the recorded lever for the click. */
    private fun aimAtRecordedLever(frames: List<BossFrame>, i: Int, log: Boolean = true) {
        val intended = recordedHit(frames, i)
        val isLever = intended.type == net.minecraft.world.phys.HitResult.Type.BLOCK && level.getBlockState(intended.blockPos).block is net.minecraft.world.level.block.LeverBlock
        val actual = mc.hitResult as? BlockHitResult
        if (isLever && actual?.blockPos != intended.blockPos) {
            val (yaw, pitch) = lookAt(player.eyePosition, intended.location)
            player.rotate(yaw, pitch)
            mc.hitResult = player.pick(player.blockInteractionRange(), 1f, false)
        }
        if (!log) return
        logger.info("[$name] ${if (frames[i].use) "use" else "hit"}-click tick=$index recorded=${intended.blockPos}${if (isLever) " (lever)" else ""} " +
            "hit=${(mc.hitResult as? BlockHitResult)?.takeIf { it.type == net.minecraft.world.phys.HitResult.Type.BLOCK }?.blockPos} aimed=${isLever && actual?.blockPos != intended.blockPos}")
    }

    /** Keeps the lever hold going (and runs the loadout/hotbar swap); once the phase starts, goes on from the lever click. */
    private fun holdForLever(route: BossRecording, lever: Int): Boolean {
        val current = Floor7.getPhase().ordinal
        val phasePending = current != 0 && current < leverHoldNeeded
        if (phasePending) swapAtLever(route, lever)
        // (never move off while the loadout or hotbar swap is still running, even if the phase already started)
        if (phasePending || swapBusy()) {
            frameUsed = false
            setActions(false, false)
            mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false, false, false, false, false, false, false)
            return true
        }
        // the click goes with the look the camera has: onto the lever from where you stand (and eases back after it)
        leverFix = leverTurn(route.frames, lever, player.eyePosition)
        leverFixTick = lever
        cameraFloor = lever.toDouble()
        logger.info("[$name] lever-release tick=$index lever=$lever " +
            "off=${"%.2f".format(BossReplayChecks.distance(route.frames[leverRest], player.x, player.y, player.z))} " +
            "turn=(${"%.1f".format(leverFix[0])}, ${"%.1f".format(leverFix[1])})")
        index = lever
        noMoveUntil = leverRest
        leverSettleUntil = maxOf(lever, leverRest - 1)
        leverHold = null
        phaseWaiting = false
        modMessage("P$leverHoldNeeded started; continuing $routeLabel.")
        return false
    }

    /**
     * While held at a lever for its phase (levers can't be hit before it, loadouts can be swapped): a loadout mark recorded
     * up to 2 s after the lever (fine on a practice server, with no wait) is pulled forward into the wait, and a route
     * without marks equips the Lever loadout.
     */
    private fun swapAtLever(route: BossRecording, lever: Int) {
        if (ContainerManager.active || AutoHotbar.busy) return
        val mark = route.loadoutSwaps.orEmpty().firstOrNull { it >= index && it - lever <= 40 && it !in consumedLoadouts }
        if (mark != null) {
            consumedLoadouts.add(mark)
            runLoadoutMark(route, mark)
        } else if (!leverLoadoutDone && leverLoadout > 0) {
            leverLoadoutDone = true
            if (equipLeverLoadout(leverLoadout)) hotbarPending = leverHotbar.isNotBlank()
        }
    }

    /**
     * A lever click the plan didn't see coming (the recorded lever if [recordedLever], else the one you're aiming at): held
     * on this tick like a planned one until the lever's phase starts. True if holding.
     */
    private fun waitForLeverPhase(route: BossRecording, recordedLever: BlockHitResult?): Boolean {
        val hit = recordedLever ?: mc.hitResult as? net.minecraft.world.phys.BlockHitResult
        val lever = recordedLever != null || hit?.takeIf { it.type == net.minecraft.world.phys.HitResult.Type.BLOCK }
            ?.let { level.getBlockState(it.blockPos).block is net.minecraft.world.level.block.LeverBlock } == true
        val current = Floor7.getPhase().ordinal
        val needed = hit?.let { BossReplayChecks.phaseAtY(it.blockPos.y) } ?: 0
        if (!lever || hit == null || current == 0 || current >= needed) return false
        startLeverHold(route, index, BossReplayChecks.restIndex(route.frames, index), needed, hit)
        return holdForLever(route, index)
    }

    private fun isTerminalScreen() = mc.gui.screen()?.title?.string?.let { title -> Dungeon.terminalTitles.any { title.contains(it) } } == true

    private fun waitForTerminal(seen: Boolean) {
        if (miningTarget != null) mc.gameMode?.stopDestroyBlock()
        miningTarget = null
        terminalWaiting=true
        terminalSeen=seen
        terminalStartTick=serverTick
        terminalStartNanos=System.nanoTime()
        sessionPaused=true
        frameUsed=false
        if (playback != null) {
            setActions(false,false)
            mc.gameMode?.stopDestroyBlock()
            mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false,false,false,false,false,false,false)
        }
        modMessage(if (seen) "Waiting for terminal to close." else "Waiting for recorded terminal to open and close.")
    }

    // F7 and M7 share the same boss map, so routes recorded on either floor play on both.
    private fun sameBossFloor(name: String) = Dungeon.isFloor(7) && name in listOf("F7", "M7")

    // Rings show and trigger for the whole boss; the recorded phase is only a label.
    private fun ringContext(ring: BossStartRing) = sameBossFloor(ring.floor)

    /**
     * A recorded teleport lands on its own ping: if ours lands early, skip ahead to the landing; if the recording
     * gets there first, hold (sneak kept, no movement) until the server teleports us. True while holding.
     */
    private fun syncTeleport(route: BossRecording): Boolean {
        val frames = route.frames
        val next = teleportTicks.firstOrNull { it >= index && it - index <= 20 }
        if (next == null) { teleportWaiting = false; teleportWaitTicks = 0; return false }
        val landing = frames[next]
        val landed = BossReplayChecks.distance(landing, player.x, player.y, player.z) <= maxOf(driftLimit, 1.0)
        if (index < next && landed) {
            logger.info("[$name] teleport landed early: tick $index -> $next")
            cameraLag = cameraOffset() + (index - next)
            cameraLagNanos = System.nanoTime()
            index = next
        }
        if (index == next && !landed) {
            if (++teleportWaitTicks > 20) { finish("teleport at tick $index never arrived"); return true }
            if (!teleportWaiting) logger.info("[$name] waiting for teleport at tick $index")
            teleportWaiting = true
            frameUsed = false
            setActions(false, false)
            return true
        }
        if (teleportWaiting) logger.info("[$name] teleport arrived after $teleportWaitTicks ticks")
        teleportWaiting = false
        teleportWaitTicks = 0
        return false
    }

    /** Checked off on the map, by the Skip cleared rooms setting. */
    // Secrets found come from the "x/y Secrets" action bar while you're in the room; a green check means the same.
    private fun secretsDone(room: OdonRoom) = room.data.state == RoomState.GREEN ||
        (room.data.secrets > 0 && (room.secretsFound ?: 0) >= room.data.secrets)

    private fun alreadyCleared(room: OdonRoom) = when (skipCleared.selected) {
        "All secrets found" -> secretsDone(room)
        "Checked off on map" -> secretsDone(room) || room.data.state == RoomState.CLEARED
        else -> false
    }

    /** A scanned dungeon room (not the boss), the context room recordings use. */
    private fun currentRoom(): OdonRoom? =
        Dungeon.currentRoom?.takeIf { Dungeon.inDungeons && !Dungeon.inBoss && it.rotation != Rotations.NONE }

    /** The ring in world coordinates if it belongs where we are: the boss, or the room a room recording was made in. */
    private fun worldRing(ring: BossStartRing): BossStartRing? = when (ring.floor) {
        RoomFrames.ROOM -> currentRoom()?.takeIf { it.name == ring.phase }?.let { RoomFrames.toWorld(ring, it) }
        else -> ring.takeIf { Dungeon.inBoss && ringContext(it) }
    }

    private fun tickRings() {
        // @AlwaysActive only keeps the /$alias commands available; rings and routes need the module turned on
        if (!enabled) return
        if (!LegitRoutes.allowRecorderRings) return
        if (!startRings || mc.player == null || !Dungeon.inDungeons || Dungeon.isDead || mc.gui.screen() != null) return
        // A leap or other teleport skips the walk in, and rings aren't checked while menus (like the leap menu) are open,
        // so a big jump in position resets every ring: landing on one by leap counts as entering it.
        val position = player.position()
        if ((lastRingPosition?.distanceTo(position) ?: 0.0) > 3.0) entries.values.forEach { it.reset() }
        lastRingPosition = position
        var entered: BossStartRing? = null
        rings.forEach { stored ->
            val ring = worldRing(stored)
            val inside = ring != null && kotlin.math.abs(player.y-ring.y) <= 0.75 &&
                kotlin.math.hypot(player.x-ring.x,player.z-ring.z) <= (ring.radius ?: 1.0)
            if (entries.getOrPut(stored.name) { BossRingEntry() }.update(inside) && entered == null) entered = stored
        }
        entered?.let { beginPlay(pickTake(it.name), true) }
    }

    private fun atPausePosition() = pausePosition?.let { mc.player?.position()?.distanceTo(it)?.let { d -> d <= 0.35 } } == true &&
        mc.player?.let { BossReplayChecks.yawError(it.yRot, pauseYaw) <= 5f && kotlin.math.abs(it.xRot-pausePitch) <= 5f } == true

    private fun pauseSession(reason: String) {
        if (!busy || sessionPaused) return
        if (miningTarget != null) mc.gameMode?.stopDestroyBlock()
        miningTarget = null
        sessionPaused = true
        frameUsed = false
        pausePosition = mc.player?.position()
        pauseYaw = mc.player?.yRot ?: 0f
        pausePitch = mc.player?.xRot ?: 0f
        if (playback != null) {
            setActions(false, false)
            mc.gameMode?.stopDestroyBlock()
            mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false, false, false, false, false, false, false)
        }
        modMessage("$name paused: $reason. Resume at $pausePosition, yaw $pauseYaw, pitch $pausePitch.")
    }

    private fun resumeSession() {
        if (!busy || !sessionPaused) return modMessage("No paused recording/playback.")
        if (leapWaiting) return modMessage("Waiting for leap confirmation; /$alias stop cancels.")
        if (terminalWaiting) return modMessage("Waiting for the terminal to open and close; /$alias stop cancels.")
        if (!sameContext() || !atPausePosition()) return modMessage("Return to the pause position and direction in the same boss phase before resuming.")
        sessionPaused = false
        quickChatPause = false
        resumeArmed = true
        armed = true
        modMessage("Resume armed; close chat.")
    }

    private fun deleteRecording(routeName: String) {
        if (!BossReplayChecks.validName(routeName)) return modMessage("Invalid recording name.")
        if (busy && routeName == routeLabel) return modMessage("Stop this recording/playback before deleting it.")
        val source = File(folder, "$routeName.json")
        if (!source.isFile) return modMessage("Recording not found.")
        val deleted = File(folder, "deleted").apply { mkdirs() }
        val result = runCatching { java.nio.file.Files.move(source.toPath(), File(deleted, "$routeName-${System.currentTimeMillis()}.json").toPath()) }
        if (result.isSuccess) {
            rings.removeAll { it.name == routeName }
            entries.remove(routeName)
            ConfigSystem.save(ringsFile, rings)
        }
        modMessage(if (result.isSuccess) "Deleted $routeName (backup kept in ${folder.name}/deleted)." else "Could not delete $routeName: ${result.exceptionOrNull()?.message}")
    }

    private fun itemId(stack: ItemStack) = stack.skyblockId ?: BuiltInRegistries.ITEM.getKey(stack.item).toString()

    // A room route keeps going if it crosses into the next room: its coordinates stay anchored to where it started.
    private fun sameContext() = if (floor == RoomFrames.ROOM) Dungeon.inDungeons && !Dungeon.inBoss && roomRef != null else Dungeon.inBoss && sameBossFloor(floor)
    private fun atStart(f: BossFrame) = BossReplayChecks.distance(f, player.x, player.y, player.z) <= 0.35 &&
        BossReplayChecks.yawError(player.yRot, f.yaw) <= 5f && kotlin.math.abs(player.xRot-f.pitch) <= 5f

    private fun prepare(routeName: String): Boolean {
        if (!enabled) { modMessage("Turn on the $name module first."); return false }
        if (busy) { modMessage("Stop the current recording/playback first."); return false }
        LegitRoutes.releaseForRecorder()
        extensionOriginal = null
        extendAfterPlayback = false
        if (!BossReplayChecks.validName(routeName)) { modMessage("Use letters, numbers, underscores or hyphens for the name."); return false }
        val room = currentRoom()
        if (mc.player == null) return false
        if (!rooms && !(Dungeon.inBoss && Dungeon.floor?.floorNumber == 7)) { modMessage("Start inside the F7/M7 boss room."); return false }
        if (rooms && room == null) { modMessage("Start inside a scanned dungeon room (not the boss)."); return false }
        routeLabel = routeName
        if (!rooms) {
            floor = Dungeon.floor!!.name
            phase = Floor7.getPhase().takeIf { it.name != "Unknown" }?.name ?: Floor7.getPhaseAt().name
            roomRef = null
        } else {
            floor = RoomFrames.ROOM
            phase = room!!.name
            roomRef = room
        }
        index = 0
        itemResync = 0
        lastServerTeleport = -100
        cameraLag = 0.0
        resyncBudget = 200
        leverLoadoutDone = false
        leverHold = null
        plannedLevers.clear()
        leverAimTick = -1
        noMoveUntil = -1
        leverSettleUntil = -1
        leverPoint = null
        leverFix = NO_OFFSET
        leverFixTick = -1
        cameraFloor = -1.0
        loadoutMarkers.clear()
        loadoutCommands.clear()
        consumedLoadouts.clear()
        loadoutWaiting = false
        resumeAfterMarker = false
        resumeOnInput = false
        hotbarPending = false
        attackClicked = false
        useClicked = false
        lastServerKnockback = -100
        lastServerBounce = -100
        playTicks = 0
        knockbackMarks.clear()
        secretMarks.clear()
        consumedKnockbacks.clear()
        knockbackWaiting = false
        knockbackWaitTicks = 0
        enteringInputs.arm(0)
        entryCamera = null
        sessionPaused = false
        terminalWaiting = false
        phaseWaiting = false
        terminalSeen = false
        leapMarkers.clear()
        consumedLeaps.clear()
        pendingLeap = null
        terminalMarkers.clear()
        consumedTerminals.clear()
        aligning = false
        alignment = null
        alignTicks = 0
        alignmentSettled = 0
        startController = TwoAngleAligner()
        serverMoves.startAligning()
        bestAlignDistance = Double.MAX_VALUE
        lastAlignProgress = 0
        resumeArmed = false
        cameraSamples.clear()
        armed = true
        armedWaitTicks = 0
        quickMode = false
        quickChatPause = false
        return true
    }

    private fun beginSeed(routeName: String) {
        if (!enabled) return modMessage("Turn on the $name module first.")
        if (busy) return modMessage("Stop the current recording/playback first.")
        if (File(folder, "$routeName.json").exists()) return modMessage("That recording already exists. Choose a new name.")
        LegitRoutes.beginSeed()?.let { return modMessage(it) }
        beginRecord(routeName)
        if (recording == null) { LegitRoutes.endSeed(); return }
        modMessage("Seeding $routeName: walk into the start ring and between rings; Legit Routes does the actions and you're recorded. /$alias stop saves, then /$alias edit $routeName to clean it up.")
    }

    private fun drawRsaGuide(ctx: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext) {
        val room = currentRoom() ?: return
        val nodes = quoi.module.impl.dungeon.legitroutes.RsaRoutes.forRoom(room.name)
        if (nodes.isEmpty()) return
        nodes.forEach { n ->
            val p = room.getRealCoords(n.pos)
            val colour = when (n.type) {
                "etherwarp" -> Colour.RGB(180, 108, 245); "break" -> Colour.ORANGE; "boom" -> Colour.RED
                "bat" -> Colour.GREEN; "aotv" -> Colour.MAGENTA; else -> Colour.WHITE
            }
            val r = n.radius
            ctx.drawWireFrameBox(net.minecraft.world.phys.AABB(p.x - r, p.y, p.z - r, p.x + r, p.y + 0.1, p.z + r), colour, if (n.start) 4f else 2f, false)
            val label = when (n.type) { "etherwarp" -> "E"; "break" -> "Mine ${n.blocks.size}"; "boom" -> "Boom"; "bat" -> "Bat"; "aotv" -> "AOTV"
                else -> n.item?.let { quoi.module.impl.dungeon.recorder.RecordingEdits.itemName(it) } ?: "Use" }
            ctx.drawText(net.minecraft.network.chat.Component.literal("${n.index + 1} $label" + if (n.start) " (start)" else ""), p.add(0.0, 0.6, 0.0), colour, depth = false)
            val eye = quoi.module.impl.dungeon.legitroutes.RsaRoutes.eye(p, n.type == "etherwarp")
            n.target?.let { t ->
                val wt = room.getRealCoords(t)
                ctx.drawLine(listOf(eye, wt), colour, false, 2f)
                ctx.drawWireFrameBox(net.minecraft.world.phys.AABB(net.minecraft.core.BlockPos.containing(wt)), colour, 2f, false)
            }
            n.dir?.let { d ->
                // a direction turns with the room: convert a point 2 blocks along it, relative to the ring
                val end = room.getRealCoords(n.pos.add(d.scale(2.0)))
                ctx.drawLine(listOf(eye, eye.add(end.subtract(p))), colour, false, 2f)
            }
            n.blocks.forEach { b ->
                val wb = room.getRealCoords(b)
                if (mc.level?.getBlockState(wb)?.isAir == false) ctx.drawWireFrameBox(net.minecraft.world.phys.AABB(wb), Colour.ORANGE, 2f, false)
            }
        }
    }

    private fun beginRecord(routeName: String) {
        // (a name that's recorded already gets another take, nothing overwritten: its ring and /$alias play pick one of them)
        val takeName = if (!TAKE_NAME.matches(routeName) && File(folder, "$routeName.json").exists()) nextTake(routeName) else routeName
        if (!prepare(takeName)) return
        if (File(folder, "$takeName.json").exists()) { modMessage("That recording already exists. Choose a new name."); return }
        recording = mutableListOf()
        if (takeName != routeName) modMessage("$routeName is recorded already: this is another take of it, saved as $takeName. " +
            "Its ring and /$alias play $routeName pick one of its ${takesOf(routeName).size + 1} takes at random; /$alias delete $takeName removes this one.")
        modMessage("Recording armed; close chat to begin.")
    }

    private fun nextTake(name: String): String =
        generateSequence(2) { it + 1 }.map { "$name-take$it" }.first { !File(folder, "$it.json").exists() }

    /** [name]'s takes on disk: the recording itself and its `-take<N>` ones. */
    private fun takesOf(name: String): List<String> {
        val own = Regex(Regex.escape(name) + "-take\\d+")
        return folder.listFiles().orEmpty().filter { it.extension == "json" }.map { it.nameWithoutExtension }
            .filter { it == name || own.matches(it) }
    }

    /** One of [name]'s takes at random; a take named outright (`<name>-take<N>`) plays as it is. */
    private fun pickTake(name: String): String {
        if (TAKE_NAME.matches(name)) return name
        val takes = takesOf(name)
        return when {
            takes.size > 1 -> takes.random().also { logger.info("[${this.name}] take $it of ${takes.size} for $name") }
            else -> takes.firstOrNull() ?: name
        }
    }

    private fun quickToggle(routeName: String) {
        if (quickMode && recording != null) {
            recording = mutableListOf()
            return finish("quick recording discarded, nothing saved")
        }
        beginRecord(routeName)
        if (recording != null) {
            quickMode = true
            modMessage("Quick recording: closing chat or /$alias save keeps it; /$alias quick again discards it.")
        }
    }

    /**
     * @param source an edited recording to play instead of the saved file
     * @param startAt play from this tick: you walk to where you were then
     * @param rerecord with [startAt]: keep the route up to there, then record a new ending from that spot
     */
    private fun beginPlay(routeName: String, fromRing: Boolean = false, extend: Boolean = false,
                          source: BossRecording? = null, startAt: Int = 0, rerecord: Boolean = false) {
        if (!prepare(routeName)) return
        val file = File(folder, "$routeName.json")
        val route = source ?: runCatching { file.reader().use { ConfigSystem.gson.fromJson(it, BossRecording::class.java) } }.getOrNull()
        if (route == null || !runCatching { BossReplayChecks.validate(route) }.getOrDefault(false)) { modMessage("Recording is missing or invalid."); return }
        if (route.floor == RoomFrames.ROOM) {
            if (floor != RoomFrames.ROOM || route.phase != phase) { modMessage("This route is for the room ${route.phase}."); return }
            if (roomRef?.let { alreadyCleared(it) } == true) { modMessage("${route.phase} ${if (roomRef?.let { secretsDone(it) } == true) "has all its secrets" else "is already cleared"}; not playing $routeName."); return }
        } else if (!sameBossFloor(route.floor)) { modMessage("This route requires the F7/M7 boss."); return }
        val fullRoute = roomRef?.takeIf { route.floor == RoomFrames.ROOM }?.let { RoomFrames.toWorld(route, it) } ?: route
        val from = startAt.coerceIn(0, fullRoute.frames.lastIndex)
        // Re-recording plays just the tick you start from (walking you there), then records on from it.
        val playRoute = when {
            rerecord -> RecordingEdits.trim(fullRoute, from, from)
            from > 0 -> RecordingEdits.cut(fullRoute, 0, from)
            else -> fullRoute
        }
        continuationBase = if (rerecord) RecordingEdits.trim(fullRoute, 0, from) else null
        val f = playRoute.frames.first()
        val alignToStart = fromRing || !atStart(f)
        if (alignToStart && !fromRing && (BossReplayChecks.distance(f, player.x, player.y, player.z) > 4.0 || kotlin.math.abs(player.y-f.y) > 0.5)) {
            modMessage("Stand within 4 blocks of the start on the same level: ${f.x}, ${f.y}, ${f.z}.")
            return
        }
        if (alignToStart) {
            aligning = true
            alignment = RotationAnimation(player.yRot.toDouble(),player.xRot.toDouble(),180)
            enteringInputs.arm(inputMask(player.input.keyPresses))
            entryCamera = player.yRot to player.xRot
        }
        if ((extend || rerecord) && file.exists()) {
            val backups = File(folder, "backups").apply { mkdirs() }
            val backup = runCatching { file.copyTo(File(backups, "$routeName-before-extend-${System.nanoTime()}.json")) }
            if (backup.isFailure) return modMessage("Could not back up the recording; extension cancelled.")
        }
        extendAfterPlayback = extend || rerecord
        playback = playRoute
        aimVary = if (varyAim) BossAimVariation(playRoute, aimVariation.toFloat(), mineLookTicks(playRoute)) else null
        playbackEvents = RecordingEdits.actions(playRoute)
        teleportTicks = BossReplayChecks.teleportTicks(playRoute.frames)
        teleportWaiting = false
        teleportWaitTicks = 0
        // Routes with their own loadout marks don't also swap at the lever.
        leverLoadoutDone = !route.loadoutSwaps.isNullOrEmpty()
        modMessage(when {
            fromRing -> "Start ring: $routeName. Release movement keys to begin."
            alignToStart -> "Playback armed; close chat and release movement keys to rotate and walk to the start."
            else -> "Playback armed; close chat and release movement keys to begin."
        })
    }

    private fun beginContinuation(route: BossRecording) {
        extensionOriginal = route
        setActions(false, false)
        mc.gameMode?.stopDestroyBlock()
        miningTarget = null
        recordedMineTarget = null
        playback = null
        extendAfterPlayback = false
        recording = route.frames.toMutableList()
        cameraSamples.clear()
        cameraSamples.addAll(route.camera.orEmpty())
        terminalMarkers.clear()
        terminalMarkers.addAll(route.terminalWaits.orEmpty())
        loadoutMarkers.clear()
        loadoutMarkers.addAll(route.loadoutSwaps.orEmpty())
        loadoutCommands.clear()
        loadoutCommands.addAll(route.loadoutSwaps.orEmpty().indices.map { route.loadoutCommands?.getOrNull(it) })
        knockbackMarks.clear()
        knockbackMarks.addAll(route.knockbacks.orEmpty())
        secretMarks.clear()
        secretMarks.addAll(route.secrets.orEmpty())
        leapMarkers.clear()
        leapMarkers.addAll(route.leaps.orEmpty())
        if (continuationBase != null) {
            // Re-record from the editor: you're standing where the kept part ends; recording starts when you move.
            continuationBase = null
            sessionPaused = true
            resumeOnInput = true
            modMessage("At the re-record point. Recording the new ending starts when you move the mouse or press a key; /$alias stop saves.")
        } else pauseSession("saved part finished; /$alias resume records the new ending, /$alias stop saves")
    }

    private fun markSecret(type: String) {
        val frames = recording ?: return
        if (!sessionPaused && !armed) secretMarks.add(BossSecret(frames.size, type))
    }

    private fun markLoadout(command: String? = null) {
        val frames = recording ?: return modMessage("Start a recording first, then mark the loadout swap at the right spot.")
        if (loadoutMarkers.lastOrNull() != frames.size) {
            loadoutMarkers.add(frames.size)
            loadoutCommands.add(command)
        }
        resumeAfterMarker = true
        modMessage("Loadout swap marked at tick ${frames.size}; close chat, then move or press a key to keep recording.")
    }

    private fun isTnt(item: String?) = BossReplayChecks.sameItem(item, "SUPERBOOM_TNT")

    /** Last tick of a stretch holding Superboom with no recorded left-click: click once there (old recordings missed quick clicks). */
    private fun needsTntClick(route: BossRecording, tick: Int): Boolean {
        val frames = route.frames
        if (!isTnt(frames.getOrNull(tick)?.item) || isTnt(frames.getOrNull(tick + 1)?.item)) return false
        var i = tick
        while (i >= 0 && isTnt(frames[i].item)) { if (frames[i].attack) return false; i-- }
        return true
    }

    /** Runs the loadout swap (or, in debug, the recorded command) for the mark at [tick]; true if a swap started. */
    private fun runLoadoutMark(route: BossRecording, tick: Int): Boolean {
        val command = route.loadoutCommands?.getOrNull(route.loadoutSwaps.orEmpty().indexOf(tick))
        if (debugLoadoutCommand) {
            if (command != null) {
                mc.connection?.sendCommand(command)
                modMessage("Debug: sent /$command instead of the loadout swap.")
            } else modMessage("Debug: no command recorded at this loadout mark.")
            return false
        }
        if (leverLoadout <= 0 || !equipLeverLoadout(leverLoadout)) return false
        hotbarPending = leverHotbar.isNotBlank()
        modMessage("Swapping to loadout $leverLoadout; route holds until it's done.")
        return true
    }

    /** True while the loadout swap, or the hotbar preset that follows it, is still running. */
    private fun swapBusy(): Boolean {
        if (ContainerManager.active || AutoHotbar.busy) return true
        if (!hotbarPending) return false
        hotbarPending = false
        return AutoHotbar.loadForRoute(leverHotbar.trim())
    }

    private fun resumeFromMark() {
        if (recording == null || mc.gui.screen() != null) return
        resumeOnInput = false
        sessionPaused = false
        modMessage("Recording resumed.")
    }

    private fun recordLeap(role: String) {
        val frames = recording ?: return modMessage("Start a recording first, then use /$alias leap <role> at the leap point.")
        val clazz = DungeonClass.entries.firstOrNull { it != DungeonClass.Unknown && it.name.equals(role, true) }
            ?: return modMessage("Role: healer, mage, berserk, archer, or tank.")
        quickChatPause = false
        if (leapWaiting || terminalWaiting || leapMarkers.any { it.tick == frames.size }) return modMessage("Finish the current action and record another tick first.")
        startLeap(BossLeap(frames.size, clazz.name))
    }

    private fun startLeap(marker: BossLeap) {
        pendingLeap = marker
        leapSent = false
        leapConfirmed = false
        leapPositionReceived = false
        leapTarget = null
        frameUsed = false
        if (playback != null) setActions(false, false)
        mc.gameMode?.stopDestroyBlock()
        modMessage("Leap to ${marker.role} armed. Close chat; recording waits for the teleport.")
    }

    private fun tickLeap() {
        val marker = pendingLeap ?: return
        if (!leapSent) {
            if (mc.gui.screen() != null || movementKeysHeld() || LeapManager.isBusy || LeapManager.leapCD > 0) return
            val candidates = Dungeon.dungeonTeammatesNoSelf.filter { !it.isDead && it.clazz.name == marker.role }
            if (candidates.size != 1) return finish("leap requires exactly one living ${marker.role}; found ${candidates.size}")
            leapTarget = candidates.single().name
            leapBaseline = LeapManager.lastLeap
            leapSent = true
            LeapManager.leap(leapTarget!!, ROUTE_LEAP_MENU, swapBack = true)
            logger.info("[$name] leap-request tick=${marker.tick} role=${marker.role} target=$leapTarget")
            return
        }
        if (leapConfirmed && leapPositionReceived && mc.gui.screen() == null && !LeapManager.isBusy && !movementKeysHeld()) {
            if (recording != null) leapMarkers.add(marker)
            pendingLeap = null
            sessionPaused = false
            armed = false
            resumeArmed = false
            logger.info("[$name] leap-confirmed tick=${marker.tick} target=$leapTarget position=${player.position()}")
            modMessage("Leap confirmed; continuing $routeLabel.")
        } else if (!LeapManager.isBusy && LeapManager.lastLeap == leapBaseline) {
            finish("leap failed; route stopped")
        }
    }

    // Sprint is left out: auto-sprint mods (e.g. NoammAddons) hold it down permanently, and it does not move you on its own.
    private fun movementKeysHeld() = with(mc.options) {
        keyUp.isDown || keyDown.isDown || keyLeft.isDown || keyRight.isDown ||
            keyJump.isDown || keyShift.isDown
    }

    fun preventAlignmentSprint() = playback != null && aligning && !startController.allowSprint && !armed && !sessionPaused && mc.gui.screen() == null

    private fun restoreMovementCamera() {
        val rotation = movementCamera ?: return
        movementCamera = null
        mc.player?.let {
            it.rotate(rotation[0], rotation[1])
            it.yRotO = rotation[2]
            it.xRotO = rotation[3]
        }
    }

    fun replayMining(): Boolean {
        val route = playback
        if (route == null && recording == null) return false
        // (nothing is hit while held for a lever's phase: a lever hit before it does nothing)
        if (armed || sessionPaused || aligning || leapWaiting || phaseWaiting || mc.gui.screen() != null || mc.player == null) {
            if (miningTarget != null) mc.gameMode?.stopDestroyBlock()
            miningTarget = null
            return route != null
        }
        val frame = route?.frames?.getOrNull(index)
        if (frame != null) tickAim(index).let { (dy, dp) -> player.rotate(frame.yaw + dy, (frame.pitch + dp).coerceIn(-90f, 90f)) }
        var hit = player.pick(player.blockInteractionRange(), 1f, false) as? net.minecraft.world.phys.BlockHitResult
        // a left click recorded on a lever aims at that lever, as a right click on one does
        if (route != null && leverAimTick == index) {
            mc.hitResult = hit
            aimAtRecordedLever(route.frames, index, log = false)
            hit = mc.hitResult as? net.minecraft.world.phys.BlockHitResult
        }
        val selected = hit?.takeIf { it.type == net.minecraft.world.phys.HitResult.Type.BLOCK }?.let { if (mineTargets) RecorderMineTargets.find(it.blockPos) else null }
        val exact = frame?.mineTarget
        val requested = if (exact != null) mineTargets && hit != null && exact.matches(hit.blockPos)
            else (route != null && attackHeld) || selected != null
        if (!requested || hit == null || hit.type != net.minecraft.world.phys.HitResult.Type.BLOCK || level.getBlockState(hit.blockPos).isAir || player.isUsingItem) {
            if (miningTarget != null) logger.info("[$name] mine-stop tick=$index target=$miningTarget crosshair=${hit?.type}")
            if (miningTarget != null || route != null) mc.gameMode?.stopDestroyBlock()
            miningTarget = null
            return route != null
        }
        if (recording != null) recordedMineTarget = selected
        val mode = mc.gameMode ?: return true
        mc.hitResult = hit
        if (miningTarget != hit.blockPos) {
            mode.stopDestroyBlock()
            mode.startDestroyBlock(hit.blockPos, hit.direction)
            miningTarget = hit.blockPos.immutable()
            logger.info("[$name] mine-start tick=$index target=$miningTarget slot=${player.inventory.selectedSlot}")
        } else mode.continueDestroyBlock(hit.blockPos, hit.direction)
        player.swingHand(attack = true)
        return true
    }

    private fun setActions(attack: Boolean, use: Boolean) {
        if (use && !useHeld) KeyMapping.click(mc.options.keyUse.key)
        mc.options.keyAttack.isDown = false
        mc.options.keyUse.isDown = use
        if (!attack && !mineTargets && miningTarget != null) {
            mc.gameMode?.stopDestroyBlock()
            miningTarget = null
        }
        attackHeld = attack
        useHeld = use
    }

    private fun finish(reason: String) {
        restoreMovementCamera()
        aimVary = null
        if (!busy) return
        val captured = recording
        if (!captured.isNullOrEmpty()) {
            val recorded = BossRecording(version = 6, floor = floor, phase = phase, frames = captured.toList(), camera = cameraSamples.toList(), terminalWaits = terminalMarkers.toList(), leaps = leapMarkers.toList(), loadoutSwaps = loadoutMarkers.toList(), loadoutCommands = loadoutCommands.toList(), knockbacks = knockbackMarks.toList(), secrets = secretMarks.toList())
            val route = roomRef?.takeIf { floor == RoomFrames.ROOM }?.let { RoomFrames.toRoom(recorded, it) } ?: recorded
            val original = extensionOriginal
            // Extensions hold the played (world) frames, so compare in the same coordinates.
            val changed = hasRecordedChanges(original, captured, terminalMarkers, leapMarkers, loadoutMarkers)
            if (changed) {
                val destination = File(folder, "$routeLabel.json")
                val result = runCatching {
                    if (destination.exists()) destination.copyTo(File(File(folder, "backups").apply { mkdirs() }, "$routeLabel-before-save-${System.nanoTime()}.json"))
                    ConfigSystem.save(destination, route).getOrThrow()
                }
                if (result.isFailure) {
                    pauseSession("save failed; recording retained in memory")
                    logger.error("[$name] Save failed for $routeLabel", result.exceptionOrNull())
                    modMessage("Save failed; recording retained. Retry /$alias stop. Check latest.log.")
                    return
                }
                // (a take plays from its recording's ring, which picks among the takes: no ring of its own)
                val ringOf = TAKE_NAME.matchEntire(routeLabel)?.groupValues?.get(1)?.takeIf { base -> rings.any { it.name == base } }
                if (ringOf == null && rings.none { it.name == routeLabel }) addRing(routeLabel)
                modMessage("Saved $routeLabel: ${captured.size} ticks (${if (floor == RoomFrames.ROOM) "room $phase" else "$floor $phase"}). $reason")
            } else modMessage("No new ending recorded; saved route unchanged.")
        }
        if (leapSent && leapWaiting) LeapManager.cancelPendingLeap()
        pendingLeap = null
        val frames = recording
        val wasPlaying = playback != null
        if (miningTarget != null) mc.gameMode?.stopDestroyBlock()
        miningTarget = null
        recordedMineTarget = null
        recording = null
        playback = null
        armed = false
        sessionPaused = false
        terminalWaiting = false
        phaseWaiting = false
        aligning = false
        if (wasPlaying) {
            setActions(false, false)
            mc.gameMode?.stopDestroyBlock()
            mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false, false, false, false, false, false, false)
        }
        if (frames.isNullOrEmpty()) modMessage("$name: $reason")
        extensionOriginal = null
        continuationBase = null
        if (rooms) LegitRoutes.endSeed()
        quickMode = false
        quickChatPause = false
        resumeAfterMarker = false
        resumeOnInput = false
        hotbarPending = false
        knockbackWaiting = false
        teleportWaiting = false
        leverHold = null
        logger.info("[$name] name=$routeLabel tick=$index reason=$reason recorded=${frames?.size ?: 0}")
    }

    override fun onDisable() { finish("module disabled") }
}

/** Lever loadout swaps mid-route: no click delay, movement held, input left alone. */
private val LEVER_LOADOUT_MENU = object : IContainerSettings {
    override val invWalk = false
    override val blockInput = false
}

// (upstream's loadout preset in a task of its own, as the old LoadoutSwapper did: false when another container task runs)
private fun equipLeverLoadout(slot: Int): Boolean {
    if (slot !in 1..12 || ContainerManager.active) return false
    val task = containerTask(name = "Loadout $slot", settings = LEVER_LOADOUT_MENU) {
        equipLoadout(slot)
        onFinished { result ->
            when (result) {
                ContainerTaskResult.Success -> modMessage("&aEquipped loadout &f$slot")
                is ContainerTaskResult.Failure -> modMessage("&c${result.message}.")
                else -> Unit
            }
        }
    }
    return task.run().result == null
}

/** Route leaps: normal menu click delay with keyboard and mouse blocked so the route isn't disturbed. */
private val ROUTE_LEAP_MENU = object : IContainerSettings by CONTAINER_MENU {
    override val blockInput = true
}
