package quoi.module.impl.dungeon

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.tags.BlockTags
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.AbstractSkullBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.QuoiMod.scope
import quoi.api.colour.Colour
import quoi.api.commands.internal.BaseCommand
import quoi.api.events.*
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.MutableInput
import quoi.api.pathfinding.PathConfig
import quoi.api.pathfinding.impl.EtherwarpPathfinder
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom
import quoi.api.skyblock.dungeon.odonscanning.tiles.Rotations
import quoi.api.skyblock.location.Island
import quoi.api.skyblock.location.invoke
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.module.Module
import quoi.module.impl.dungeon.autorouter.RouterRoute
import quoi.module.impl.dungeon.autorouter.RouterStep
import quoi.module.impl.dungeon.autorouter.WaypointConverter
import quoi.module.impl.dungeon.autorouter.GhostRecorder
import quoi.module.impl.dungeon.autorouter.GhostRun
import quoi.utils.ChatUtils
import quoi.module.impl.floor7.SimonSaysTurnLimiter
import quoi.module.impl.misc.TabOut
import quoi.utils.ChatUtils.modMessage
import quoi.utils.getDirection
import quoi.utils.getVisiblePoint
import quoi.utils.render.drawLine
import quoi.utils.render.drawText
import quoi.utils.render.drawWireFrameBox
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.item.TeleportUtils.getEtherPos
import quoi.utils.skyblock.item.TeleportUtils.getEtherwarpLandingY
import quoi.utils.skyblock.item.TeleportUtils.isValidEtherwarpBlock
import quoi.utils.skyblock.item.TeleportUtils.predictTransmission
import quoi.utils.skyblock.player.PlayerUtils.getEyeHeight
import quoi.utils.skyblock.player.RotationAnimation
import quoi.utils.skyblock.player.RotationUtils.rotate
import quoi.utils.skyblock.player.SwapManager
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Runs waypoint routes (ordered etherwarp spots and secrets) on its own: every teleport is pathfound at run time,
 * every turn uses the client's natural rotations, and every click is a normal use from the real camera.
 */
object AutoRouter : Module(
    "Auto Router",
    desc = "Plays imported waypoint routes, pathfinding its own etherwarps. /ar help",
    area = Island.Dungeon(inClear = true),
    tag = Tag.BETA
) {
    private val startMode by selector("Start", "Near start", listOf("Near start", "Room enter", "Manual"), desc = "Near start: when you stand at the route's start. Room enter: as soon as the room is identified.")
    private val rotationTime by slider("Rotation time", 60, 40, 500, 10, unit = "ms")
    private val turnSpeed by slider("Max turn speed", 900, 90, 1080, 10, unit = "deg/s")
    private val reach by slider("Secret reach", 4.3, 3.0, 4.5, 0.1)
    private val transmissionRange by slider("AOTV range", 12, 8, 12, 1, desc = "Instant Transmission distance, for markers only reachable with a plain AOTV teleport.")
    private val walkRange by slider("Walk range", 3.5, 0.0, 6.0, 0.5, desc = "Walk to goals this close on the same level instead of etherwarping.")
    private val maxTunnel by slider("Max tunnel blocks", 8, 0, 20, 1, desc = "Break up to this many blocks to etherwarp straight to a goal instead of going around.")
    private val clickDelay by slider("Settle ticks", 0, 0, 6, 1, desc = "Ticks to wait after a turn before clicking.")
    private val resyncSlot by switch("Resync held item on start", true, "Selects hotbar slot 9 and then the AOTV when a route starts, for servers that lose track of the held item.")
    private val useGhosts by switch("Use ghost routes", false, "When a recorded room-record ghost starts at your door, follow its route instead of the waypoint order.")
    private val skipOptional by switch("Skip optional steps", false)
    private val pauseOnInput by switch("Pause on input", true, "Moving the mouse or pressing a key pauses the route.")
    private val render by switch("Render route", true)
    private val diagnostics by switch("Diagnostic logging", false)
    private val startKey by keybind("Start route").onPress { if (mc.screen == null) startRoute(true) }
    private val resumeKey by keybind("Resume route").onPress { if (mc.screen == null) resume() }
    private val skipKey by keybind("Skip step").onPress { if (mc.screen == null) skipStep() }

    private val file = File(configPath, "auto_router_routes.json")
    private var routes: Map<String, RouterRoute> = loadRoutes()

    private val abilityItems = setOf(
        "ASPECT_OF_THE_VOID", "ASPECT_OF_THE_END", "HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE", "BAT_WAND",
        "SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT", "ENDER_PEARL", "SPIRIT_LEAP", "INFINITE_SPIRIT_LEAP", "BONZO_STAFF", "JERRY_STAFF"
    )
    private val batItems = listOf("BAT_WAND", "HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE")

    /** A single thing the router is doing right now; steps are planned into a queue of these. */
    private sealed class Action {
        var ticks = 0
        class Warp(val target: BlockPos, val yaw: Float? = null, val pitch: Float? = null) : Action() { var used = false; var landed = false; var from: Vec3? = null; var settled = 0; var refused = false }
        class Click(val block: BlockPos) : Action() { var clicked = false; var events = 0 }
        class Mine(val block: BlockPos, val goal: BlockPos? = null) : Action() { var started: BlockPos? = null }
        class Tunnel(val goal: BlockPos) : Action() { var started: BlockPos? = null; var broken = 0; var idle = 0 }
        class Boom(val block: BlockPos) : Action() { var used = false }
        class Collect(val spot: BlockPos) : Action()
        class KillBat : Action() { var used = false }
        class Transmit(val yaw: Float, val pitch: Float, val landing: Vec3) : Action() { var used = false; var from: Vec3? = null; var backOut = false; var through = false; var landedAt: Vec3? = null }
        /** Copies one ghost segment: walks its path with WASD while the camera follows the ghost's look, then its teleport. */
        class Replay(val run: GhostRun, val seg: GhostRecorder.Segment, val room: OdonRoom) : Action() {
            var idx = seg.from
            var progressAt = 0
            var hopping = false
            var used = false
            var usedFrom: Vec3? = null
            var breaking: BlockPos? = null
            var breakAt = 0
            var broken = 0
            fun pos(i: Int): Vec3 = room.getRealCoords(run.at(i))
            fun look(i: Int): Pair<Float, Float>? = run.look(i)?.let { (yaw, pitch) -> room.getRealYaw(yaw) to pitch }
        }
        class WalkPath(val points: ArrayDeque<Vec3>) : Action() { var progressAt = 0 }
        class Drop(val goal: BlockPos, val reachFor: BlockPos? = null) : Action() { var started: BlockPos? = null; var startedAt = 0; var broken = 0 }
        class Walk(val target: Vec3, val reachFor: BlockPos? = null) : Action() { var breaking: BlockPos? = null; var breakAt = 0; var broken = 0; var startY = 0.0; var best = Double.MAX_VALUE; var stall = 0 }
    }

    private var room: OdonRoom? = null
    private var route: RouterRoute? = null
    private var stepIndex = -1
    private var stepFailures = 0
    /** True while travelling to the route's start before step 1, since rooms can be entered from any door. */
    private var toStart = false
    private var obstructions = 0
    private val queue = ArrayDeque<Action>()
    private var planning: Job? = null
    private var paused = false
    private val finishedRooms = mutableSetOf<String>()
    private val clickedSecrets = mutableSetOf<BlockPos>()
    /** Etherwarp targets the server refused ("There are blocks in the way!"); never aimed at again this run. */
    private val refusedWarps = mutableSetOf<BlockPos>()
    private var secretEvents = 0
    private var itemEvents = 0
    private var batEvents = 0

    private var aimYaw: Float? = null
    private var aimPitch = 0f
    private var aimDone = false
    private var settle = 0
    private var animation: RotationAnimation? = null
    private var limiter: SimonSaysTurnLimiter? = null
    private var wantSneak = false
    private var walkForward = false
    /** WASD while replaying, so moving never waits on the camera. */
    private var moveBack = false
    private var moveLeft = false
    private var moveRight = false
    /** Jump this tick (one-shot): to reach a little higher when digging upward. */
    private var jumpNow = false
    private var walked = false
    /** A dig or boom already failed on this step: prefer the pathfinder's way from now on. */
    private var digFailed = false
    private var resync = 0
    private var pauseAtStep = -1
    /** The last plain AOTV into a tight spot, so we can AOTV straight back out of it. */
    private var aotvIn: Action.Transmit? = null

    val routing get() = stepIndex >= 0 && route != null

    init {
        val cmd = BaseCommand("autorouter", "ar")
        cmd.sub("start") { startRoute(true) }.description("Start this room's route from the first step.")
        cmd.sub("start") { step: Int -> startRoute(true, step - 1) }.description("Start this room's route from a step number.")
        cmd.sub("stop") { stop("stopped", markDone = false) }
        cmd.sub("pause") { if (routing) { paused = true; release(); modMessage("Auto Router paused. /ar resume") } }
        cmd.sub("resume") { resume() }
        cmd.sub("skip") { skipStep() }
        cmd.sub("pauseat") { step: Int -> pauseAtStep = step; modMessage("Will pause before step $step.") }
        cmd.sub("reset") { finishedRooms.clear(); modMessage("Cleared finished rooms for this run.") }
        cmd.sub("reload") { routes = loadRoutes(); refreshRoom(); modMessage("Loaded ${routes.size} routes.") }
        cmd.sub("import") { name: String -> importFile(File(configPath, name)) }
            .description("Convert an Odin waypoint export placed in config/quoi!/ and replace the routes.")
        cmd.sub("default") { importDefault(); refreshRoom() }.description("Restore the bundled routes.")
        cmd.sub("info") { info() }
        val ghostCmd = cmd.sub("ghost") { modMessage("/ar ghost record, play, list, clear [room]. Records the room-record ghost (/ds ghost record) and replays its route.") }
        ghostCmd.sub("record") {
            if (!GhostRecorder.armed) {
                ChatUtils.command("ds ghost record")
                return@sub modMessage("Ghosts turned on. Enter the room with /ds pick or /ds practice, then /ar ghost record.")
            }
            nudge = 3
            modMessage("Started the timer; recording the ghost.")
        }
        ghostCmd.sub("play") { startRoute(true, ghost = true) }
        ghostCmd.sub("list") { modMessage(GhostRecorder.runs.entries.joinToString { (room, list) -> "$room: " + list.joinToString { "${it.holder} ${it.seconds}s" } }.ifEmpty { "No ghosts recorded." }) }
        ghostCmd.sub("clear") { GhostRecorder.clear(null); modMessage("Cleared all ghost routes.") }
        ghostCmd.sub("clear") { name: String -> GhostRecorder.clear(name); modMessage("Cleared ghost routes for $name.") }
        cmd.sub("help") { modMessage("/ar start [step], stop, pause, resume, skip, reset, reload, info, default, import <file in config/quoi!>. Start mode and speeds are in the Auto Router settings.") }
        cmd.register()

        on<DungeonEvent.Room.Enter> { refreshRoom() }
        on<WorldEvent.Change> {
            stop("world changed", markDone = false, quiet = true)
            room = null; route = null; finishedRooms.clear(); clickedSecrets.clear(); refusedWarps.clear()
        }

        on<DungeonEvent.Secret.Interact> { clickedSecrets.add(blockPos); secretEvents++ }
        on<ChatEvent.Receive> {
            if (!routing || !message.contains("There are blocks in the way")) return@on
            (queue.firstOrNull() as? Action.Warp)?.takeIf { it.used }?.let { refusedWarps.add(it.target); it.refused = true }
        }
        on<DungeonEvent.Secret.Item> { itemEvents++ }
        on<DungeonEvent.Secret.Bat> { batEvents++ }
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> {
            (queue.firstOrNull() as? Action.Warp)?.takeIf { it.used }?.landed = true
        }

        on<TickEvent.Start>(Priority.LOWEST) { tick() }

        on<RenderEvent.World> {
            if (render) drawRoute(ctx)
            rotateFrame()
        }

        on<KeyEvent.Input>(Priority.LOWEST) {
            if (nudge > 0) { nudge--; input = MutableInput(forward = true); return@on }
            if (!routing || paused || mc.screen != null) return@on
            if (!walkForward) player.isSprinting = false
            input = MutableInput(forward = walkForward, backward = moveBack, left = moveLeft, right = moveRight, jump = jumpNow, shift = wantSneak, sprint = walkForward && !moveBack && !wantSneak)
            jumpNow = false
        }

        on<KeyEvent.Press>(Priority.HIGHEST) {
            if (routing && !paused && pauseOnInput && mc.screen == null) pause("key input")
        }
        on<MouseEvent.Move>(Priority.LOWEST, acceptCancelled = true) {
            // mx/my are absolute cursor positions; only a real change is input.
            val last = lastMouse
            lastMouse = mx to my
            if (last == null || TabOut.mouseLocked || cancelled) return@on
            val moved = abs(mx - last.first) + abs(my - last.second) > 2.0
            if (routing && !paused && pauseOnInput && mc.screen == null && moved) pause("mouse input")
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private fun refreshRoom() {
        val current = Dungeon.currentRoom?.takeIf { it.rotation != Rotations.NONE }
        if (current !== room && routing) stop("left room", markDone = false)
        room = current
        route = current?.let { routes[it.name] }
        if (route != null && startMode.selected == "Room enter") startRoute(false)
    }

    private var nudge = 0
    /** Replaying a recorded ghost: grab any route secret that comes into reach on the way. */
    private var ghostGuided = false
    private var ghostRun: GhostRun? = null
    private var ghostSegments: List<GhostRecorder.Segment> = emptyList()

    /** Ghost segments in order, then any route secret the replay did not pass close enough to click. */
    private fun ghostRoute(run: GhostRun, waypoints: RouterRoute?): RouterRoute {
        ghostSegments = GhostRecorder.segments(run)
        val steps = ghostSegments.indices.map { RouterStep(RouterStep.Kind.GHOST, order = it, note = "ghost segment") } +
            waypoints?.steps.orEmpty().filter { it.kind == RouterStep.Kind.SECRET }
        val start = run.at(0)
        return RouterRoute(listOf(kotlin.math.floor(start.x).toInt(), kotlin.math.floor(start.y - 0.2).toInt(), kotlin.math.floor(start.z).toInt()), steps)
    }

    private fun startRoute(manual: Boolean, from: Int = 0, ghost: Boolean = false) {
        val current = Dungeon.currentRoom?.takeIf { it.rotation != Rotations.NONE }
            ?: return if (manual) modMessage("Wait until the room is identified.") else Unit
        if (!enabled) return if (manual) modMessage("Enable Auto Router first.") else Unit
        val waypoints = routes[current.name]
        val ghostRun = if (ghost || useGhosts) GhostRecorder.runFor(current.name, current.getRelativeCoords(player.position())) else null
        if (ghost && ghostRun == null) return modMessage("No ghost recorded for &e${current.name}&r from this door. /ar ghost record")
        this.ghostRun = ghostRun
        val r = ghostRun?.let { ghostRoute(it, waypoints) } ?: waypoints
            ?: return if (manual) modMessage("No route for &e${current.name}&r.") else Unit
        if (ghostRun != null) modMessage("Following ${ghostRun.holder}'s ${ghostRun.seconds}s route.")
        ghostGuided = ghostRun != null
        if (!manual && current.name in finishedRooms) return
        room = current; route = r
        stepIndex = from.coerceIn(0, r.steps.lastIndex)
        paused = false
        resync = if (resyncSlot) 2 else 0
        toStart = stepIndex == 0 && r.startPos?.let { Vec3.atCenterOf(current.getRealCoords(it)).distanceTo(player.position()) > 4.0 } == true
        beginStep()
        modMessage("Routing &e${current.name}&r (${r.steps.size} steps).")
    }

    private fun resume() {
        if (!routing) return modMessage("No route is routing.")
        if (!paused) return
        paused = false
        queue.clear()
        planning?.cancel()
        beginStep()
        modMessage("Auto Router resumed.")
    }

    private fun pause(reason: String) {
        paused = true
        release()
        modMessage("Auto Router paused by $reason. /ar resume")
    }

    private fun skipStep() {
        if (!routing) return
        trace("skip step ${stepIndex + 1}")
        nextStep()
    }

    private fun stop(reason: String, markDone: Boolean, quiet: Boolean = false) {
        if (routing && !quiet) modMessage("Auto Router: $reason.")
        if (markDone) room?.name?.let { finishedRooms.add(it) }
        stepIndex = -1
        aotvIn = null
        ghostGuided = false
        ghostRun = null
        queue.clear()
        planning?.cancel(); planning = null
        paused = false
        release()
    }

    private fun release() {
        aimYaw = null; animation = null; limiter = null; aimDone = false
        wantSneak = false
        walkForward = false
        moveBack = false; moveLeft = false; moveRight = false
    }

    override fun onDisable() {
        stop("module disabled", markDone = false)
    }

    // ---------------------------------------------------------------- steps

    private val step get() = route?.steps?.getOrNull(stepIndex)

    private fun real(pos: BlockPos) = room!!.getRealCoords(pos)

    private fun beginStep() {
        queue.clear()
        planning?.cancel(); planning = null
        val sneak = wantSneak
        release()
        wantSneak = sneak
        stepFailures = 0; obstructions = 0; walked = false; digFailed = false
        val s = step ?: return stop("route complete", markDone = true)
        if (s.optional && skipOptional) return nextStep()
        if (stepIndex + 1 == pauseAtStep && !toStart) { pauseAtStep = -1; paused = true; modMessage("Paused before step ${stepIndex + 1}. /ar resume"); return }
        trace("begin step ${stepIndex + 1}: ${s.kind} ${s.note.orEmpty()} at ${real(s.relative)}")
        plan()
    }

    private fun nextStep() {
        if (toStart) { toStart = false; return beginStep() }
        stepIndex++
        if (step == null) stop("route complete", markDone = true) else beginStep()
    }

    private fun failStep(reason: String) {
        val s = step ?: return
        stepFailures++
        if (queue.any { it is Action.Tunnel || it is Action.Boom || it is Action.Mine }) digFailed = true
        trace("step ${stepIndex + 1} failed ($stepFailures): $reason")
        queue.clear(); release()
        if (stepFailures >= 4) {
            modMessage("&cStep ${s.order.takeIf { it > 0 } ?: stepIndex + 1} skipped: $reason")
            nextStep()
        } else plan()
    }

    /** Works out the actions that complete the current step from where the player is now. */
    private fun plan(quick: Boolean = false) {
        val s = step ?: return
        // In a one-high gap after an AOTV in: AOTV back out the way we came before anything else.
        val inTight = aotvIn
        if (inTight != null && inTight.landedAt?.let { player.position().distanceTo(it) < 1.5 } == true && queue.isEmpty()) {
            aotvIn = null
            trace("aotv back out")
            val out = Action.Transmit(inTight.yaw + 180f, -inTight.pitch, player.position())
            out.backOut = true
            return enqueue(listOf(out))
        }
        if (toStart) {
            val start = real(route!!.startPos!!)
            val goal = warpBlock(start) ?: return run { toStart = false; plan() }
            if (standingOn(goal)) return run { toStart = false; plan() }
            return travel(goal, s.copy(boom = false, mine = false), emptyList())
        }
        if (s.kind == RouterStep.Kind.GHOST) return planGhost(s)
        val target = real(s.relative)
        when (s.kind) {
            RouterStep.Kind.GHOST -> {}
            RouterStep.Kind.WARP -> {
                val goal = warpBlock(target) ?: return failStep("no etherwarp block at $target")
                val after = buildList {
                    if (s.item) add(Action.Collect(goal.above()))
                    if (s.bat) add(Action.KillBat())
                }
                if (standingOn(goal)) return enqueue(after)
                travel(goal, s, after)
            }
            RouterStep.Kind.SECRET -> {
                val after = buildList {
                    if (s.bat) add(Action.KillBat())
                }
                val type = s.secret ?: if (clickable(target)) "chest" else "item"
                if (type != "item") {
                    if (target in clickedSecrets) return enqueue(after)
                    val click = listOf(Action.Click(target)) + after
                    if (canReach(eye(false), target)) return enqueue(click)
                    aotvThrough(target)?.let { return enqueue(it + click) }
                    transmitToward(target)?.let { return enqueue(listOf(it) + click) }
                    walkToward(target)?.let { return enqueue(listOf(Action.Walk(it, target)) + click) }
                    val stands = standSpots(target)
                    if (stands.isEmpty()) return failStep("nowhere to stand within reach of $target")
                    travelAny(stands, s, click, target, quick)
                } else {
                    // Item or bat spot: stand on (or right next to) it.
                    val spot = collectSpot(target) ?: return failStep("nowhere to stand at $target")
                    val collect = listOf(Action.Collect(target)) + after
                    if (standingOn(spot) || player.position().distanceTo(Vec3.atBottomCenterOf(target)) < 1.2) return enqueue(collect)
                    travel(spot, s, collect)
                }
            }
        }
    }

    private fun planGhost(s: RouterStep) {
        val run = ghostRun ?: return nextStep()
        val seg = ghostSegments.getOrNull(s.order) ?: return nextStep()
        val current = room ?: return nextStep()
        if (stepFailures == 0) return enqueue(listOf(Action.Replay(run, seg, current)))
        // Copying the ghost stalled here: get to where this stretch ends with the planner, then carry on.
        val end = current.getRealCoords(run.at(seg.hop?.land ?: seg.to))
        val goal = warpBlock(BlockPos.containing(end.x, end.y - 0.2, end.z)) ?: return nextStep()
        if (standingOn(goal)) return nextStep()
        trace("ghost segment ${s.order} by planner to $goal")
        travel(goal, s.copy(kind = RouterStep.Kind.WARP), emptyList())
    }

    private fun enqueue(actions: List<Action>) {
        queue.clear()
        queue.addAll(actions)
        if (queue.isEmpty()) nextStep()
    }

    private fun travel(goal: BlockPos, s: RouterStep, after: List<Action>) = travelAny(listOf(goal), s, after)

    /** Etherwarps to the first reachable goal: directly when visible, otherwise through a pathfound chain. */
    private fun travelAny(goals: List<BlockPos>, s: RouterStep, after: List<Action>, reachFor: BlockPos? = null, quick: Boolean = false) {
        val from = eye(true)
        // A couple of blocks away on the same level: just walk.
        goals.firstOrNull { canWalk(it) }?.let {
            return enqueue(listOf(Action.Walk(Vec3(it.x + 0.5, getEtherwarpLandingY(it), it.z + 0.5), reachFor)) + after)
        }
        goals.firstOrNull { visibleWarp(from, it) != null }?.let { return enqueue(listOf(Action.Warp(it)) + after) }
        // Goal under us: break the floor and drop, walking the last bit, instead of etherwarping.
        goals.take(10).firstOrNull { canDrop(it) }?.let {
            trace("drop to $it")
            return enqueue(listOf(Action.Drop(it, reachFor)) + after)
        }
        // Straight through: break the few blocks on the line (walls, the floor when going down), then warp.
        goals.take(40).firstOrNull { tunnelBlocks(from, it) != null }?.let {
            trace("tunnel to $it through ${tunnelBlocks(from, it)}")
            return enqueue(listOf(Action.Tunnel(it), Action.Warp(it)) + after)
        }
        // A plain AOTV through a gap: onto the goal, or to somewhere it can be etherwarped to.
        goals.take(4).firstNotNullOfOrNull { transmitTo(it) }?.let { return enqueue(it + after) }
        // A wall on the line: walk up to it and superboom (cracked) or dig it, then go through.
        val breakThrough = goals.take(4).firstNotNullOfOrNull { boomPlan(it) }
        // Mid-dig: keep breaking along the line rather than starting a slow pathfinder search.
        if (quick) return breakThrough?.let { enqueue(it + after) } ?: clearObstruction(goals.first(), s)

        // Teleports can leave our feet a hair inside the floor; search from on top of it.
        val start = player.position().let { if (it.y - kotlin.math.floor(it.y) > 0.9) Vec3(it.x, kotlin.math.ceil(it.y), it.z) else it }
        // A walk along the floor, as an alternative to long warp detours (checked here, on the game thread).
        val longWalk = goals.take(2).firstOrNull { floorWalkable(it) }
        val index = stepIndex
        planning?.cancel()
        planning = scope.launch {
            var found: List<Action.Warp>? = null
            // A walking route too: at high SkyBlock speed, walking a short way beats a chain of warps.
            val walkRoute = runCatching { quoi.api.pathfinding.impl.WalkPathfinder.findPath(start, goals.first(), timeout = 300L) }.getOrNull()
                ?.takeIf { it.size >= 2 }
            for (goal in goals.take(2)) {
                val path = EtherwarpPathfinder.findPath(start, goal, PathConfig(feedback = false), withLast = true)
                // Each node holds the angle that reaches the next one; keep it for hops only visible at that angle.
                if (path != null && path.size >= 2) { found = (1 until path.size).map { Action.Warp(path[it].pos, path[it - 1].yaw, path[it - 1].pitch) }; break }
            }
            mc.submit {
                if (stepIndex != index || !routing) return@submit
                planning = null
                val hops = found
                // Walking along the floor beats a detour of three or more warps.
                val walkLength = walkRoute?.zipWithNext()?.sumOf { (p, q) -> p.distanceTo(q) } ?: Double.MAX_VALUE
                val sprintPerTick = player.speed * 2.8
                if (longWalk != null && (hops == null || hops.size >= 3)) {
                    trace("walking instead of ${hops?.size ?: "no"} warps")
                    enqueue(listOf(Action.Walk(Vec3(longWalk.x + 0.5, getEtherwarpLandingY(longWalk), longWalk.z + 0.5), reachFor)) + after)
                } else if (walkRoute != null && hops != null && hops.size >= 3 && walkLength <= 20.0 &&
                    walkLength <= 1.6 * walkRoute.first().distanceTo(walkRoute.last()) && walkLength / sprintPerTick < hops.size * 8) {
                    trace("walking ${"%.0f".format(walkLength)} blocks instead of ${hops.size} warps")
                    enqueue(listOf(Action.WalkPath(ArrayDeque(walkRoute.drop(1)))) + after)
                } else
                // Breaking through beats a detour of three or more warps (unless digging already failed here).
                if (breakThrough != null && (hops == null || (hops.size >= 3 && !digFailed))) {
                    trace("breaking through instead of ${hops?.size ?: "no"} warps")
                    enqueue(breakThrough + after)
                } else if (hops != null) {
                    trace("path to step ${stepIndex + 1}: ${hops.size} warps ${hops.map { it.target }}")
                    enqueue(hops + after)
                } else if (!otherMove(goals.first(), s)) {
                    // Nothing else gets there: get beside the line, mine it and warp through.
                    goals.take(2).firstNotNullOfOrNull { stagedTunnel(it) }?.let { enqueue(it + after) } ?: clearObstruction(goals.first(), s)
                }
            }
        }
    }

    /** No etherwarp path: a plain AOTV teleport onto the marker, or walking (and dropping) to it. */
    private fun otherMove(goal: BlockPos, s: RouterStep): Boolean {
        val feet = player.position()
        val goalFeet = Vec3(goal.x + 0.5, getEtherwarpLandingY(goal), goal.z + 0.5)
        val marker = Vec3.atCenterOf(real(s.relative))
        if (findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } != null) {
            for (point in listOf(marker, goalFeet.add(0.0, 0.6, 0.0))) {
                val dir = getDirection(feet.add(0.0, getEyeHeight(false).toDouble(), 0.0), point)
                val landing = predictTransmission(feet, dir.yaw, dir.pitch, transmissionRange.toDouble()).vec ?: continue
                if (landing.distanceTo(goalFeet) < 1.5 || landing.distanceTo(marker) < 1.2) {
                    trace("aotv to $landing for $goal")
                    enqueue(listOf(Action.Transmit(dir.yaw, dir.pitch, landing)))
                    return true
                }
            }
        }
        val flat = Vec3(goalFeet.x - feet.x, 0.0, goalFeet.z - feet.z).length()
        if (!walked && flat in 0.3..16.0 && goalFeet.y <= feet.y + 0.6 && player.onGround()) {
            walked = true
            trace("walk toward $goal")
            enqueue(listOf(Action.Walk(goalFeet)))
            return true
        }
        return false
    }

    /** No etherwarp path: break or boom the block between us and the goal (stonk down, breakwarp, boom walls). */
    private fun clearObstruction(goal: BlockPos, s: RouterStep) {
        if (++obstructions > 12) return failStep("no path to $goal")
        val from = eye(true)
        val hit = level.clip(ClipContext(from, Vec3.atCenterOf(goal), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
        val block = hit.blockPos.takeIf { hit.type == HitResult.Type.BLOCK && it != goal }
        if (block == null) {
            // Line is open (often a wall we just dug) but not an etherwarp line: walk it.
            val goalFeet = Vec3(goal.x + 0.5, getEtherwarpLandingY(goal), goal.z + 0.5)
            val flat = Vec3(goalFeet.x - player.x, 0.0, goalFeet.z - player.z).length()
            if (flat <= 8.0 && abs(goalFeet.y - player.y) <= 1.2 && player.onGround()) {
                val secret = real(s.relative).takeIf { s.kind == RouterStep.Kind.SECRET && (s.secret ?: "item") != "item" }
                trace("walk dug line to $goal")
                return enqueue(listOf(Action.Walk(goalFeet, secret)))
            }
            return failStep("no path to $goal")
        }
        if (from.distanceTo(Vec3.atCenterOf(block)) > 4.5) return failStep("no path to $goal")
        val state = level.getBlockState(block)
        if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return failStep("bedrock between us and $goal")
        val boomSlot = findSlot { it.skyblockId in setOf("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT") }
        val mineSlot = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) }
        trace("obstruction $block (${state.block}) before $goal")
        // Only break what the route asks for: breakwarp/mine steps, boom steps, or digging straight down.
        // Going down: dig the column under our feet only, never sideways into walls.
        val goingDown = goal.y < player.y - 1 && abs(goal.x + 0.5 - player.x) < 4 && abs(goal.z + 0.5 - player.z) < 4
        val below = BlockPos.containing(player.x, player.y - 0.5, player.z).takeIf { goingDown && !level.getBlockState(it).isAir }
        when {
            s.boom && boomSlot != null -> enqueue(listOf(Action.Boom(block)))
            below != null && mineSlot != null -> enqueue(listOf(Action.Mine(below, goal)))
            mineSlot != null -> enqueue(listOf(Action.Mine(block, goal)))
            else -> failStep("no path to $goal")
        }
    }

    // ---------------------------------------------------------------- tick

    private fun tick() {
        if (!routing) return
        if (mc.player == null || Dungeon.isDead) return stop("player unavailable", markDone = false)
        val current = Dungeon.currentRoom
        if (current !== room && queue.none { it is Action.Warp }) {
            // A path may cross another room briefly; only abandon when idle outside the room.
            if (planning == null && queue.isEmpty()) return stop("left the room", markDone = false)
        }
        if (paused) return

        val screen = mc.screen
        if (screen is ContainerScreen) {
            // Secret chest opened: close it and carry on.
            player.closeContainer()
            return
        }
        if (screen != null) { release(); return }

        if (resync > 0) {
            val slot = if (resync == 2) 8 else findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } ?: 8
            if (SwapManager.swapToSlot(slot).let { it.success || it == quoi.utils.skyblock.player.SwapResult.FAILED }) resync--
            return
        }

        if (ghostGuided) grabNearbySecret()

        val action = queue.firstOrNull()
        if (action == null) {
            if (planning == null) nextStep()
            return
        }
        action.ticks++
        when (action) {
            is Action.Warp -> tickWarp(action)
            is Action.Click -> tickClick(action)
            is Action.Mine -> tickMine(action)
            is Action.Tunnel -> tickTunnel(action)
            is Action.Transmit -> tickTransmit(action)
            is Action.Walk -> tickWalk(action)
            is Action.Drop -> tickDrop(action)
            is Action.WalkPath -> tickWalkPath(action)
            is Action.Replay -> tickReplay(action)
            is Action.Boom -> tickBoom(action)
            is Action.Collect -> tickCollect(action)
            is Action.KillBat -> tickBat(action)
        }
    }

    private fun finish(action: Action) {
        if (queue.firstOrNull() === action) queue.removeFirst()
        // Keep the turn going: the next action usually aims where we were already pre-aiming.
        settle = 0
        if (queue.isEmpty() && planning == null) nextStep()
    }

    private fun tickWarp(a: Action.Warp) {
        if (!a.used && standingOn(a.target)) return finish(a)
        if (a.used) {
            val pos = player.position()
            val landedNear = abs(pos.x - (a.target.x + 0.5)) < 0.8 && abs(pos.z - (a.target.z + 0.5)) < 0.8 &&
                abs(pos.y - getEtherwarpLandingY(a.target)) < 1.6
            val moved = a.from?.let { pos.distanceTo(it) > 1.5 } == true
            if (moved) a.settled++ else a.settled = 0
            // A late position packet from the previous warp can arrive first, so judge by where we are.
            when {
                a.refused -> { if (toStart) toStart = false; failStep("server refused etherwarp to ${a.target}") }
                landedNear -> finish(a)
                moved && a.settled > 3 -> failStep("etherwarp landed off target at ${player.blockPosition()}")
                a.ticks > 25 -> failStep("no etherwarp teleport")
                else -> preAim(a)
            }
            return
        }
        if (a.ticks > 200) return failStep("etherwarp aim timed out")
        wantSneak = true
        val from = eye(true)
        val point = visibleWarp(from, a.target)
        when {
            point != null -> aimAt(from, point)
            a.yaw != null && from.getEtherPos(a.yaw, a.pitch!!, 61.0).pos == a.target -> aimDirection(a.yaw, a.pitch)
            else -> return failStep("lost sight of ${a.target}")
        }
        if (!ready()) return
        val slot = findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } ?: return stop("no Aspect of the Void in hotbar", markDone = false)
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        if (!player.isShiftKeyDown || !player.lastSentInput.shift) return
        // Only use when the real camera ray lands on the planned block.
        val hit = from.getEtherPos(player.yRot, player.xRot, 61.0)
        if (!hit.succeeded || hit.pos != a.target) {
            if (a.ticks % 10 == 0) trace("etherwarp ray ${hit.pos} != ${a.target}; re-aiming")
            aimDone = false
            return
        }
        trace("etherwarp -> ${a.target}")
        a.from = player.position(); a.used = true; a.ticks = 0
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
    }

    /** While an etherwarp is in flight, start turning toward the next target as seen from where we will land. */
    private fun preAim(a: Action.Warp) {
        val next = queue.getOrNull(1) ?: return
        val land = Vec3(a.target.x + 0.5, getEtherwarpLandingY(a.target), a.target.z + 0.5)
        when (next) {
            is Action.Warp -> {
                val from = land.add(0.0, getEyeHeight(true).toDouble(), 0.0)
                visibleWarp(from, next.target)?.let { aimAt(from, it) } ?: next.yaw?.let { aimDirection(it, next.pitch!!) }
            }
            is Action.Click -> {
                val from = land.add(0.0, getEyeHeight(false).toDouble(), 0.0)
                aimAt(from, clickPoint(from, next.block) ?: Vec3.atCenterOf(next.block))
            }
            is Action.KillBat -> aimDirection(player.yRot, 90f)
            else -> {}
        }
    }

    private fun tickClick(a: Action.Click) {
        if (a.block in clickedSecrets) return finish(a)
        if (level.getBlockState(a.block).isAir) {
            // Secrets only spawn once you are close; face it while it appears.
            if (a.clicked) return finish(a)
            if (a.ticks > 40) { modMessage("&eSecret at ${a.block} never appeared; skipping."); return finish(a) }
            wantSneak = false
            aimAt(eye(false), Vec3.atCenterOf(a.block))
            return
        }
        if (a.clicked) {
            if (secretEvents > a.events || a.ticks > 4) { clickedSecrets.add(a.block); finish(a) }
            return
        }
        if (a.ticks > 160) return failStep("could not click ${a.block}")
        wantSneak = false
        val from = eye(false)
        val point = clickPoint(from, a.block) ?: run {
            // Bars or a block between us and the secret: break it first.
            val hit = level.clip(ClipContext(from, Vec3.atCenterOf(a.block), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            val blocker = hit.blockPos.takeIf { hit.type == HitResult.Type.BLOCK && it != a.block && from.distanceTo(Vec3.atCenterOf(it)) <= 4.5 && canBreak() }
                ?: return failStep("${a.block} out of reach")
            if (level.getBlockState(blocker).`is`(Blocks.BEDROCK)) return failStep("${a.block} out of reach")
            queue.addFirst(Action.Mine(blocker))
            return
        }
        aimAt(from, point)
        if (!ready()) return
        if (player.isShiftKeyDown || player.lastSentInput.shift) return
        safeSlot()?.let { if (!SwapManager.ensureSelectedSlot(it).success) return }
        val hit = mc.hitResult as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK || hit.blockPos != a.block) { animation = null; limiter = null; aimDone = false; return }
        trace("click ${a.block} ${level.getBlockState(a.block).block}")
        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        player.swing(InteractionHand.MAIN_HAND)
        a.clicked = true; a.ticks = 0; a.events = secretEvents
    }

    private fun tickMine(a: Action.Mine) {
        if (level.getBlockState(a.block).isAir) {
            trace("mined ${a.block}")
            queue.removeFirst()
            release()
            if (queue.isNotEmpty()) return
            // Keep digging along the same line without another (slow) pathfinder search.
            // After every block: maybe an AOTV, a walk or a warp already gets us there.
            plan(quick = a.goal != null)
            return
        }
        if (a.ticks > 40) return failStep("could not break ${a.block}")
        wantSneak = true
        val from = eye(true)
        val point = clickPoint(from, a.block) ?: Vec3.atCenterOf(a.block)
        aimAt(from, point)
        if (!ready()) return
        val slot = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } ?: return failStep("no breaker")
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        // Break the target, or whatever sits in front of it under the crosshair.
        val hit = mc.hitResult as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK) return
        val state = level.getBlockState(hit.blockPos)
        if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return failStep("bedrock in the way of ${a.block}")
        val gameMode = mc.gameMode ?: return
        if (a.started != hit.blockPos) { gameMode.startDestroyBlock(hit.blockPos, hit.direction); a.started = hit.blockPos }
        else gameMode.continueDestroyBlock(hit.blockPos, hit.direction)
        player.swing(InteractionHand.MAIN_HAND)
    }

    /** Ghost replay: click any route secret that comes into reach on the way, without stopping the route. */
    private fun grabNearbySecret() {
        val current = queue.firstOrNull()
        if (current is Action.Click || current is Action.Mine || (current is Action.Warp && current.used) || (current is Action.Transmit && current.used)) return
        val r = route ?: return
        val from = eye(false)
        val secret = r.steps.asSequence()
            .filter { it.kind == RouterStep.Kind.SECRET && (it.secret ?: "item") != "item" }
            .map { real(it.relative) }
            .firstOrNull { it !in clickedSecrets && !level.getBlockState(it).isAir && clickable(it) && canReach(from, it) } ?: return
        trace("grab $secret on the way")
        walkForward = false
        queue.addFirst(Action.Click(secret))
    }

    /** Walks a pathfound route: WASD toward the next corner while the camera turns, hopping steps. */
    private fun tickWalkPath(a: Action.WalkPath) {
        val feet = player.position()
        fun flat(p: Vec3) = Vec3(p.x - feet.x, 0.0, p.z - feet.z).length()
        val before = a.points.size
        while (a.points.size > 1 && (flat(a.points.first()) < 0.6 || flat(a.points[1]) < flat(a.points.first()) - 0.3)) a.points.removeFirst()
        if (a.points.size != before) a.progressAt = a.ticks
        val last = a.points.last()
        if (a.points.size == 1 && flat(last) < 0.4 && abs(last.y - feet.y) < 1.2) { steer(null); return finish(a) }
        if (a.ticks - a.progressAt > 30) { steer(null); return failStep("walk route blocked") }
        wantSneak = false
        val target = a.points.getOrNull(1)?.takeIf { flat(a.points.first()) < 1.2 } ?: a.points.first()
        val dir = getDirection(eye(false), Vec3(target.x, player.eyeY, target.z))
        aimDirection(dir.yaw, 15f)
        steer(target)
        if (player.onGround() && (player.horizontalCollision || target.y - feet.y > 0.55)) jumpNow = true
    }

    /** Presses the movement keys that head toward [target] from where the camera faces. */
    private fun steer(target: Vec3?) {
        walkForward = false; moveBack = false; moveLeft = false; moveRight = false
        target ?: return
        val dx = target.x - player.x
        val dz = target.z - player.z
        if (hypot(dx, dz) < 0.08) return
        val rel = wrap(Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat() - player.yRot)
        walkForward = abs(rel) < 67.5f
        moveBack = abs(rel) > 112.5f
        moveRight = rel in 22.5f..157.5f
        moveLeft = rel in -157.5f..-22.5f
    }

    private fun replayBreak(a: Action.Replay, aimAtBlock: BlockPos?): Boolean {
        val hit = mc.hitResult as? BlockHitResult ?: return false
        if (hit.type != HitResult.Type.BLOCK || (aimAtBlock != null && hit.blockPos != aimAtBlock)) return false
        if (clickable(hit.blockPos)) return false
        val state = level.getBlockState(hit.blockPos)
        if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return false
        val slot = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } ?: return false
        if (!SwapManager.ensureSelectedSlot(slot).success) return true
        val gameMode = mc.gameMode ?: return false
        if (a.breaking != hit.blockPos || a.ticks - a.breakAt > 5) {
            if (++a.broken > 8) { failStep("too much in the ghost's way"); return true }
            trace("replay: break ${hit.blockPos} ${state.block}")
            gameMode.startDestroyBlock(hit.blockPos, hit.direction); a.breaking = hit.blockPos; a.breakAt = a.ticks
        } else gameMode.continueDestroyBlock(hit.blockPos, hit.direction)
        player.swing(InteractionHand.MAIN_HAND)
        return true
    }

    /**
     * Where the ghost's path runs through solid blocks, the ghost broke a head-high hole and AOTVed through.
     * Finds where its path comes out (within AOTV range), the blocks on our eye line to there, and returns
     * [break those, AOTV there] plus the sample to carry on from.
     */
    private fun pushThrough(a: Action.Replay): Pair<List<Action>, Int>? {
        if (findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } == null || !canBreak()) return null
        val from = eye(false)
        for (j in (a.idx + 1)..minOf(a.seg.to, a.idx + 30)) {
            val out = a.pos(j)
            val outEye = out.add(0.0, getEyeHeight(false).toDouble(), 0.0)
            val dist = from.distanceTo(outEye)
            if (dist < 2.5) continue
            if (dist > transmissionRange) break
            val dir = outEye.subtract(from).normalize()
            val breaks = linkedSetOf<BlockPos>()
            var t = 0.3
            var ok = true
            while (t < dist && ok) {
                val at = from.add(dir.scale(t))
                // The body goes through too: head and feet height.
                for (drop in listOf(0.0, 1.2)) {
                    val cell = BlockPos.containing(at.x, at.y - drop, at.z)
                    val state = level.getBlockState(cell)
                    if (state.getCollisionShape(level, cell).isEmpty || cell in breaks) continue
                    if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER) || clickable(cell) || from.distanceTo(Vec3.atCenterOf(cell)) > 4.5 || breaks.size >= 6) { ok = false; break }
                    breaks.add(cell)
                }
                t += 0.1
            }
            if (!ok || breaks.isEmpty()) continue
            val look = getDirection(from, outEye)
            return (breaks.map { Action.Mine(it) } + Action.Transmit(look.yaw, look.pitch, out).also { it.through = true }) to j
        }
        return null
    }

    private fun tickReplay(a: Action.Replay) {
        val feet = player.position()
        fun flat(p: Vec3) = Vec3(p.x - feet.x, 0.0, p.z - feet.z).length()
        if (!a.hopping) {
            // Follow the ghost's samples: drop the ones we reached or passed.
            val before = a.idx
            while (a.idx < a.seg.to && (flat(a.pos(a.idx)) < 0.8 || flat(a.pos(a.idx + 1)) < flat(a.pos(a.idx)))) a.idx++
            if (a.idx != before) a.progressAt = a.ticks
            val end = a.pos(a.seg.to)
            // Teleports chain mid-air like the ghost's (AOTV then etherwarp): close enough is enough, the ray check decides.
            val noWalk = a.seg.to - a.seg.from <= 1
            val there = a.idx >= a.seg.to && flat(end) < (if (a.seg.hop != null) 1.5 else 0.6) && abs(end.y - feet.y) < 2.0
            if (noWalk || (there && (a.seg.hop != null || player.onGround()))) {
                steer(null)
                if (a.seg.hop == null) return finish(a)
                a.hopping = true; a.progressAt = a.ticks
            } else {
                if (a.ticks - a.progressAt > 20) { steer(null); return failStep("stuck copying the ghost") }
                val next = a.pos(minOf(a.idx + 1, a.seg.to))
                // The ghost dug down here: look down and break the floor.
                val under = BlockPos.containing(feet.x, feet.y - 0.5, feet.z)
                if (flat(next) < 0.6 && next.y < feet.y - 0.8 && player.onGround() && !level.getBlockState(under).getCollisionShape(level, under).isEmpty) {
                    steer(null)
                    aimDirection(player.yRot, 90f)
                    if (player.xRot > 80f && replayBreak(a, null)) a.progressAt = a.ticks
                    return
                }
                val target = a.pos(minOf(a.idx + 2, a.seg.to))
                // Something solid where the ghost walked: it broke it, so do we.
                blockAhead(target)?.let { block ->
                    steer(null)
                    // The ghost slipped through here: open its eye line and AOTV through, like it did.
                    pushThrough(a)?.let { (actions, resume) ->
                        trace("replay: push through to sample $resume")
                        a.idx = resume; a.progressAt = a.ticks
                        actions.reversed().forEach { queue.addFirst(it) }
                        return
                    }
                    if (a.broken >= 4) return failStep("ghost path blocked")
                    val from = eye(false)
                    aimAt(from, clickPoint(from, block) ?: Vec3.atCenterOf(block))
                    if (ready() && replayBreak(a, block)) a.progressAt = a.ticks
                    return
                }
                wantSneak = false
                // The camera does what the ghost's did; that also pre-aims every teleport like the ghost.
                val look = a.look(minOf(a.idx + 2, a.seg.to))
                if (look != null) aimDirection(look.first, look.second)
                steer(target)
                jumpNow = player.onGround() && (player.horizontalCollision || (next.y - feet.y > 0.55 && flat(next) < 1.6))
                return
            }
        }

        val hop = a.seg.hop ?: return finish(a)
        val land = a.pos(hop.land)
        if (a.used) {
            val moved = a.usedFrom?.let { feet.distanceTo(it) > 1.5 } == true
            if (moved && feet.distanceTo(land) < 2.5) return finish(a)
            if (moved && a.ticks - a.progressAt > 8) return finish(a)
            if (a.ticks - a.progressAt > 25) return failStep("ghost teleport did not take us there")
            return
        }
        if (a.ticks - a.progressAt > 40) {
            val takeoff = a.pos(hop.takeoff)
            val look = a.look(hop.takeoff)
            return failStep("could not line up the ghost's teleport: at ${"%.2f %.2f %.2f".format(feet.x, feet.y, feet.z)} takeoff ${"%.2f %.2f %.2f".format(takeoff.x, takeoff.y, takeoff.z)} look $look ray ${look?.let { eye(true).getEtherPos(it.first, it.second, 61.0).pos }} land ${BlockPos.containing(land.x, land.y - 0.2, land.z)}")
        }
        steer(null)
        wantSneak = hop.etherwarp
        val look = a.look(hop.takeoff) ?: getDirection(eye(hop.etherwarp), land).let { it.yaw to it.pitch }
        val landBlock = BlockPos.containing(land.x, land.y - 0.2, land.z)
        val from = eye(hop.etherwarp)
        // The ghost's exact aim, unless from where we stand our own line to the block is the one that works.
        val ghostRay = from.getEtherPos(look.first, look.second, 61.0)
        val ownPoint = if (hop.etherwarp && ghostRay.pos != landBlock) visibleWarp(from, landBlock) else null
        if (ownPoint != null) aimAt(from, ownPoint) else aimDirection(look.first, look.second)
        if (!ready()) return
        val slot = findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } ?: return failStep("no Aspect of the Void")
        // The ghost warped mid-jump: jump too, and warp when we are at its height.
        val takeoffY = a.pos(hop.takeoff).y
        if (takeoffY - feet.y > 0.25 && player.onGround() && takeoffY - feet.y < 1.3) {
            if (SwapManager.ensureSelectedSlot(slot).success) jumpNow = true
            return
        }
        if (!player.onGround() && abs(feet.y - takeoffY) > 0.2 && takeoffY - feet.y < 1.3) return
        if (hop.etherwarp) {
            val ray = from.getEtherPos(player.yRot, player.xRot, 61.0)
            if (ray.pos != landBlock) {
                // Not lined up: stand exactly where the ghost took off before blaming the blocks.
                val takeoff = a.pos(hop.takeoff)
                if (ownPoint == null && flat(takeoff) > 0.3 && player.onGround()) { wantSneak = false; steer(takeoff); return }
                // On the spot and still blocked: the ghost had broken what sits between us and the landing.
                val hit = mc.hitResult as? BlockHitResult
                if (ownPoint == null && hit != null && hit.type == HitResult.Type.BLOCK &&
                    Vec3.atCenterOf(hit.blockPos).distanceTo(from) < land.distanceTo(from) - 1.0 && replayBreak(a, null)) a.progressAt = a.ticks
                return
            }
            if (!SwapManager.ensureSelectedSlot(slot).success) return
            if (!player.isShiftKeyDown || !player.lastSentInput.shift) return
        } else {
            if (player.isShiftKeyDown || player.lastSentInput.shift) return
            if (!SwapManager.ensureSelectedSlot(slot).success) return
        }
        trace("replay ${if (hop.etherwarp) "etherwarp" else "aotv"} -> $landBlock")
        a.used = true; a.usedFrom = feet; a.progressAt = a.ticks
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
    }

    /** Below us, within a couple of blocks sideways, with only breakable blocks in the column under our feet. */
    private fun canDrop(goal: BlockPos): Boolean {
        if (findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } == null || !player.onGround()) return false
        val feet = player.blockPosition()
        if (goal.y >= feet.y - 2) return false
        if (abs(goal.x + 0.5 - player.x) > 2.5 || abs(goal.z + 0.5 - player.z) > 2.5) return false
        var solid = 0
        for (y in goal.y + 1 until feet.y) {
            val pos = BlockPos(feet.x, y, feet.z)
            val state = level.getBlockState(pos)
            if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return false
            if (!state.getCollisionShape(level, pos).isEmpty) solid++
        }
        return solid in 1..maxTunnel
    }

    /** Looks down and breaks the column under our feet, keeping on while we fall, then walks onto the goal. */
    private fun tickDrop(a: Action.Drop) {
        val landY = getEtherwarpLandingY(a.goal)
        if (player.onGround() && player.y <= landY + 0.6) {
            queue.removeFirst()
            // Landed within reach of the secret: click from here (the shaft also leads straight back up).
            val inReach = a.reachFor != null && canReach(eye(false), a.reachFor)
            if (!standingOn(a.goal) && !inReach) queue.addFirst(Action.Walk(Vec3(a.goal.x + 0.5, landY, a.goal.z + 0.5)))
            return
        }
        if (a.ticks > 80) return failStep("could not drop to ${a.goal}")
        wantSneak = false
        // Stand in the middle of the block first, so one broken column is enough to fall through.
        if (player.onGround() && a.broken == 0) {
            val centre = Vec3(kotlin.math.floor(player.x) + 0.5, player.y, kotlin.math.floor(player.z) + 0.5)
            if (Vec3(centre.x - player.x, 0.0, centre.z - player.z).length() > 0.2) { steer(centre); return }
            steer(null)
        }
        aimDirection(player.yRot, 90f)
        if (player.xRot < 80f) return
        val slot = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } ?: return failStep("no breaker")
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        val hit = mc.hitResult as? BlockHitResult
        if (hit == null || hit.type != HitResult.Type.BLOCK || hit.blockPos.y <= a.goal.y) {
            // The column is open but we're still held up by the edge of the next block: step into the hole.
            if (player.onGround()) {
                val hole = Vec3(kotlin.math.floor(player.x) + 0.5, player.y, kotlin.math.floor(player.z) + 0.5)
                queue.addFirst(Action.Walk(Vec3(hole.x + (hole.x - player.x) * 0.2, hole.y, hole.z + (hole.z - player.z) * 0.2)))
            }
            return
        }
        val state = level.getBlockState(hit.blockPos)
        if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return failStep("bedrock under us")
        val gameMode = mc.gameMode ?: return
        // A new block, or the server put the last one back: hit it again.
        if (a.started != hit.blockPos || a.ticks - a.startedAt > 5) {
            if (++a.broken > maxTunnel + 6) return failStep("too much under us")
            trace("drop: break ${hit.blockPos} ${state.block}")
            gameMode.startDestroyBlock(hit.blockPos, hit.direction)
            a.started = hit.blockPos; a.startedAt = a.ticks
        } else gameMode.continueDestroyBlock(hit.blockPos, hit.direction)
        player.swing(InteractionHand.MAIN_HAND)
    }

    /** Superboom the cracked wall blocking the line to [goal], walking up to it first when it is out of reach. */
    private fun boomPlan(goal: BlockPos): List<Action>? {
        val hasBoom = findSlot { it.skyblockId in setOf("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT") } != null
        val from = eye(true)
        val to = tunnelPoint(goal)
        val length = from.distanceTo(to)
        if (length > 58.0) return null
        val dir = to.subtract(from).normalize()
        val solid = linkedSetOf<BlockPos>()
        var t = 0.0
        while (t < length) {
            val pos = BlockPos.containing(from.add(dir.scale(t)))
            t += 0.05
            if (pos == goal) break
            if (pos !in solid && !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) solid.add(pos)
        }
        val first = solid.firstOrNull() ?: return null
        if (solid.any { level.getBlockState(it).let { st -> st.`is`(Blocks.BEDROCK) || st.`is`(Blocks.BARRIER) } }) return null
        val cracked = hasBoom && level.getBlockState(first).`is`(Blocks.CRACKED_STONE_BRICKS) && solid.all { it.distSqr(first) <= 3.5 * 3.5 }
        val digSlot = canBreak() && solid.size <= maxTunnel
        if (!cracked && !digSlot) return null
        val act: List<Action> = if (cracked) listOf(Action.Boom(first)) else listOf(Action.Tunnel(goal), Action.Warp(goal))
        val farthest = solid.maxOf { from.distanceTo(Vec3.atCenterOf(it)) }
        if ((cracked && from.distanceTo(Vec3.atCenterOf(first)) <= 4.3) || (!cracked && farthest <= 4.3)) return act
        // Walk straight toward the wall until it is in reach.
        val feet = player.position()
        val flatDir = Vec3(first.x + 0.5 - feet.x, 0.0, first.z + 0.5 - feet.z)
        val walk = if (cracked) flatDir.length() - 3.0 else farthest - 3.8
        if (walk <= 0.0 || walk > 8.0 || !player.onGround()) return null
        val stepDir = flatDir.normalize()
        if (!walkLine(feet, feet.add(stepDir.scale(walk)))) return null
        trace("${if (cracked) "boom" else "dig"} $first toward $goal after walking ${"%.1f".format(walk)}")
        return listOf(Action.Walk(feet.add(stepDir.scale(walk)))) + act
    }

    /** A straight walk on our level: needs floor all the way; up to [maxTunnel] breakable blocks in the way get dug. */
    private fun walkLine(from: Vec3, to: Vec3): Boolean {
        val flat = Vec3(to.x - from.x, 0.0, to.z - from.z)
        val length = flat.length()
        if (length > 10.0) return false
        val dir = if (length < 1e-3) Vec3.ZERO else flat.normalize()
        val breaks = mutableSetOf<BlockPos>()
        var w = 0.25
        while (w <= length) {
            val at = from.add(dir.scale(w))
            for (h in listOf(0.7, 1.5)) {
                val pos = BlockPos.containing(at.x, at.y + h, at.z)
                val state = level.getBlockState(pos)
                if (state.getCollisionShape(level, pos).isEmpty || pos in breaks) continue
                if (!canBreak() || state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return false
                breaks.add(pos)
                if (breaks.size > maxTunnel) return false
            }
            val floor = BlockPos.containing(at.x, at.y - 0.5, at.z)
            if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty) return false
            w += 0.25
        }
        return true
    }

    private fun transmission(point: Vec3): Pair<Action.Transmit, Vec3>? {
        if (findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } == null) return null
        val feet = player.position()
        val dir = getDirection(feet.add(0.0, getEyeHeight(false).toDouble(), 0.0), point)
        val landing = predictTransmission(feet, dir.yaw, dir.pitch, transmissionRange.toDouble()).vec ?: return null
        if (landing.distanceTo(feet) < 2.0) return null
        return Action.Transmit(dir.yaw, dir.pitch, landing) to landing
    }

    private fun transmitTo(goal: BlockPos): List<Action>? {
        val goalFeet = Vec3(goal.x + 0.5, getEtherwarpLandingY(goal), goal.z + 0.5)
        val (tp, landing) = transmission(goalFeet.add(0.0, 0.6, 0.0)) ?: return null
        if (landing.distanceTo(goalFeet) < 1.5) return listOf(tp)
        if (visibleWarp(landing.add(0.0, getEyeHeight(true).toDouble(), 0.0), goal) != null) return listOf(tp, Action.Warp(goal))
        return null
    }

    /**
     * Break the few blocks on our eye line to [secret] and AOTV (no sneak) through the hole: the server
     * only needs the eye line clear, so a one-high gap is enough. Bars left in front get broken by the click.
     */
    private fun aotvThrough(secret: BlockPos): List<Action>? {
        if (findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } == null || !canBreak()) return null
        val from = eye(false)
        val target = Vec3.atCenterOf(secret)
        val dist = from.distanceTo(target)
        if (dist <= reach) return null
        // A sideways trick (through a wall); secrets above or below are dropped to or dug toward instead.
        if (abs(getDirection(from, target).pitch) > 35f) return null
        val dir = target.subtract(from).normalize()
        val breaks = linkedSetOf<BlockPos>()
        var clearTo = 0.0
        var t = 0.3
        while (t < minOf(transmissionRange.toDouble(), dist - 0.4)) {
            val cell = BlockPos.containing(from.add(dir.scale(t)))
            val state = level.getBlockState(cell)
            if (!state.getCollisionShape(level, cell).isEmpty && cell !in breaks) {
                if (cell == secret || state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) break
                if (from.distanceTo(Vec3.atCenterOf(cell)) > 4.5 || breaks.size >= 3) break
                breaks.add(cell)
            }
            clearTo = t
            t += 0.1
        }
        if (breaks.isEmpty()) return null
        val landEye = from.add(dir.scale((clearTo - 0.4).coerceAtLeast(0.0)))
        if (landEye.distanceTo(target) > 3.4) return null
        val look = getDirection(from, target)
        trace("aotv through ${breaks.size} blocks toward $secret")
        val tp = Action.Transmit(look.yaw, look.pitch, landEye.subtract(0.0, getEyeHeight(false).toDouble(), 0.0)).also { it.through = true }
        return breaks.map { Action.Mine(it) } + tp
    }

    /** A plain AOTV toward [secret] that leaves it (nearly) in reach; anything left in between gets broken by the click. */
    private fun transmitToward(secret: BlockPos): Action.Transmit? {
        val (tp, landing) = transmission(Vec3.atCenterOf(secret)) ?: return null
        val eyeAt = landing.add(0.0, getEyeHeight(false).toDouble(), 0.0)
        return tp.takeIf { eyeAt.distanceTo(Vec3.atCenterOf(secret)) <= 3.4 && eyeAt.distanceTo(Vec3.atCenterOf(secret)) < eye(false).distanceTo(Vec3.atCenterOf(secret)) - 1.5 }
    }

    /** The first solid block at feet or head height on the way to [target], within breaking reach. */
    private fun blockAhead(target: Vec3): BlockPos? {
        val feet = player.position()
        val flatDir = Vec3(target.x - feet.x, 0.0, target.z - feet.z)
        val flat = flatDir.length()
        if (flat < 0.3) return null
        val dir = flatDir.normalize()
        var t = 0.3
        while (t <= minOf(flat, 2.5)) {
            val at = feet.add(dir.scale(t))
            for (h in listOf(0.7, 1.5)) {
                val pos = BlockPos.containing(at.x, at.y + h, at.z)
                val state = level.getBlockState(pos)
                if (state.getCollisionShape(level, pos).isEmpty) continue
                if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER) || clickable(pos)) return null
                return pos.takeIf { canBreak() }
            }
            t += 0.2
        }
        return null
    }

    /** Something solid right above our feet: a crawl gap we got into with an AOTV. */
    private fun cramped(): Boolean {
        val head = BlockPos.containing(player.x, player.y + 1.2, player.z)
        return !level.getBlockState(head).getCollisionShape(level, head).isEmpty || player.pose != net.minecraft.world.entity.Pose.STANDING
    }

    private fun canBreak() = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } != null

    /** Where to walk so [secret] comes into reach, when that is a short clear walk on our level. */
    private fun walkToward(secret: BlockPos): Vec3? {
        if (!player.onGround()) return null
        val feet = player.position()
        val centre = Vec3.atCenterOf(secret)
        val flatDir = Vec3(centre.x - feet.x, 0.0, centre.z - feet.z)
        val flat = flatDir.length()
        if (flat > walkRange + reach || abs(centre.y - feet.y) > 3.0) return null
        val dir = flatDir.normalize()
        val breaks = mutableSetOf<BlockPos>()
        var t = 0.0
        while (t <= flat) {
            val at = feet.add(dir.scale(t))
            if (canReach(at.add(0.0, getEyeHeight(false).toDouble(), 0.0), secret)) return at
            for (h in listOf(0.7, 1.5)) {
                val pos = BlockPos.containing(at.x, at.y + h, at.z)
                val state = level.getBlockState(pos)
                if (state.getCollisionShape(level, pos).isEmpty || pos in breaks) continue
                if (!canBreak() || state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return null
                breaks.add(pos)
                if (breaks.size > maxTunnel) return null
            }
            val floor = BlockPos.containing(at.x, at.y - 0.5, at.z)
            if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty) return null
            t += 0.25
        }
        return null
    }

    /** Short, flat and unobstructed: walking there is quicker than an etherwarp. */
    private fun canWalk(goal: BlockPos): Boolean {
        val feet = player.position()
        val to = Vec3(goal.x + 0.5, getEtherwarpLandingY(goal), goal.z + 0.5)
        val flat = Vec3(to.x - feet.x, 0.0, to.z - feet.z).length()
        if (flat < 0.3 || flat > walkRange || to.y - feet.y > 0.6 || feet.y - to.y > 1.2 || !player.onGround()) return false
        val steps = (flat / 0.25).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            val t = i.toDouble() / steps
            val x = feet.x + (to.x - feet.x) * t
            val z = feet.z + (to.z - feet.z) * t
            val y = maxOf(feet.y, to.y)
            for (h in listOf(0.7, 1.5)) {
                val pos = BlockPos.containing(x, y + h, z)
                if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) return false
            }
        }
        return true
    }

    /** A straight walk along the floor to [goal]: one-block steps up (we hop them), drops of up to three, no walls or gaps. */
    private fun floorWalkable(goal: BlockPos): Boolean {
        if (!player.onGround()) return false
        val feet = player.position()
        val to = Vec3(goal.x + 0.5, getEtherwarpLandingY(goal), goal.z + 0.5)
        val flat = Vec3(to.x - feet.x, 0.0, to.z - feet.z).length()
        if (flat < 0.3 || flat > 16.0 || abs(to.y - feet.y) > 6.0) return false
        var y = feet.y
        val steps = (flat / 0.25).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            val t = i.toDouble() / steps
            val x = feet.x + (to.x - feet.x) * t
            val z = feet.z + (to.z - feet.z) * t
            var next: Double? = null
            for (dy in listOf(1.0, 0.5, 0.0, -0.5, -1.0, -1.5, -2.0, -2.5, -3.0)) {
                val pos = BlockPos.containing(x, y + dy - 0.01, z)
                val shape = level.getBlockState(pos).getCollisionShape(level, pos)
                if (shape.isEmpty) continue
                val top = pos.y + shape.max(net.minecraft.core.Direction.Axis.Y)
                if (top <= y + 1.05 && top >= y - 3.05) { next = top; break }
            }
            y = next ?: return false
            for (h in listOf(0.2, 1.0, 1.7)) {
                val pos = BlockPos.containing(x, y + h, z)
                if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) return false
            }
        }
        return abs(y - to.y) < 0.6
    }

    private fun tickTransmit(a: Action.Transmit) {
        if (a.used) {
            val moved = a.from?.let { player.position().distanceTo(it) > 2.0 } == true
            // Landing spots are only approximate; once we have moved, carry on from wherever we are.
            if (moved) {
                a.landedAt = player.position()
                aotvIn = a.takeIf { it.through || cramped() }
                queue.removeFirst(); release(); if (queue.isEmpty()) plan()
            }
            else if (a.ticks > 25) failStep("aotv did not land near ${a.landing}")
            return
        }
        if (a.ticks > 160) return failStep("aotv aim timed out")
        wantSneak = false
        aimDirection(a.yaw, a.pitch)
        if (!ready() || player.isShiftKeyDown || player.lastSentInput.shift) return
        val slot = findSlot { it.skyblockId == "ASPECT_OF_THE_VOID" } ?: return failStep("no Aspect of the Void")
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        trace("aotv toward ${a.landing}")
        a.from = player.position(); a.used = true; a.ticks = 0
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
    }

    /** Walks straight at a nearby spot, dropping off ledges on the way; replans once it lands or arrives. */
    private fun tickWalk(a: Action.Walk) {
        if (a.ticks == 1) a.startY = player.y
        val flat = Vec3(a.target.x - player.x, 0.0, a.target.z - player.z).length()
        val dropped = a.startY - player.y > 1.5 && player.onGround()
        val inReach = a.reachFor != null && canReach(eye(false), a.reachFor)
        if (flat < 0.35 || dropped || inReach) {
            steer(null)
            queue.removeFirst(); release()
            if (queue.isEmpty()) plan()
            return
        }
        wantSneak = false
        // Something breakable in the way at feet or head height: stop, break it, carry on.
        blockAhead(a.target)?.let { block ->
            steer(null)
            a.stall = 0
            val from = eye(false)
            aimAt(from, clickPoint(from, block) ?: Vec3.atCenterOf(block))
            if (!ready()) return
            val slot = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } ?: return failStep("$block in the way")
            if (!SwapManager.ensureSelectedSlot(slot).success) return
            val hit = mc.hitResult as? BlockHitResult ?: return
            if (hit.type != HitResult.Type.BLOCK) return
            val gameMode = mc.gameMode ?: return
            if (a.breaking != hit.blockPos || a.ticks - a.breakAt > 5) {
                if (++a.broken > 5) return failStep("too much in the way")
                trace("walk: break ${hit.blockPos} ${level.getBlockState(hit.blockPos).block}")
                gameMode.startDestroyBlock(hit.blockPos, hit.direction); a.breaking = hit.blockPos; a.breakAt = a.ticks
            } else gameMode.continueDestroyBlock(hit.blockPos, hit.direction)
            player.swing(InteractionHand.MAIN_HAND)
            return
        }
        if (flat < a.best - 0.05) { a.best = flat; a.stall = 0 } else if (++a.stall > 30) { steer(null); return failStep("walk blocked") }
        val dir = getDirection(eye(false), Vec3(a.target.x, player.eyeY, a.target.z))
        // Move straight away with WASD while the camera comes round, instead of turning first.
        aimDirection(dir.yaw, 15f)
        steer(a.target)
        // A one-block step in the way: hop it.
        if (player.horizontalCollision && player.onGround()) jumpNow = true
    }

    /** Faces the goal like an etherwarp and breaks whatever the crosshair meets on the way, one block per tick. */
    private fun tickTunnel(a: Action.Tunnel) {
        val from = eye(true)
        // Done once the goal is in sight and we have stopped falling down the shaft.
        if (standingOn(a.goal) || (visibleWarp(from, a.goal) != null && player.onGround())) return finish(a)
        if (a.ticks > 140) return failStep("could not dig to ${a.goal}")
        wantSneak = true
        aimAt(from, tunnelPoint(a.goal))
        if (!ready()) return
        val slot = findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } ?: return failStep("no breaker")
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        val hit = mc.hitResult as? BlockHitResult
        if (hit == null || hit.type != HitResult.Type.BLOCK || hit.blockPos == a.goal) {
            // Out of reach above us: a jump lifts the crosshair about a block and a quarter.
            if (player.xRot < -30f && player.onGround()) jumpNow = true
            if (++a.idle > 20) failStep("nothing to dig toward ${a.goal}")
            return
        }
        a.idle = 0
        val state = level.getBlockState(hit.blockPos)
        if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return failStep("bedrock between us and ${a.goal}")
        val gameMode = mc.gameMode ?: return
        if (a.started != hit.blockPos) {
            if (++a.broken > maxTunnel + 6) return failStep("too much in the way of ${a.goal}")
            gameMode.startDestroyBlock(hit.blockPos, hit.direction)
            a.started = hit.blockPos
        } else gameMode.continueDestroyBlock(hit.blockPos, hit.direction)
        player.swing(InteractionHand.MAIN_HAND)
    }

    /** Breakable from [eye]: vanilla reach, measured from the top of a jump for blocks above us. */
    private fun inReach(eye: Vec3, pos: BlockPos): Boolean {
        val centre = Vec3.atCenterOf(pos)
        if (eye.distanceTo(centre) <= 4.5) return true
        return centre.y > eye.y + 0.5 && eye.add(0.0, 1.25, 0.0).distanceTo(centre) <= 4.4
    }

    /**
     * Mine-then-etherwarp in two moves: a spot we can warp or walk to now, from which every block on the line
     * to [goal] is in reach (jumping for the high ones). Returns [get there, dig the line, warp through].
     */
    private fun stagedTunnel(goal: BlockPos): List<Action>? {
        if (!canBreak()) return null
        val here = eye(true)
        val low = minOf(player.blockPosition().y, goal.y) - 2
        val high = maxOf(player.blockPosition().y, goal.y)
        var best: Pair<Double, List<Action>>? = null
        for (x in -3..3) for (z in -3..3) for (y in low..high) {
            val spot = BlockPos(goal.x + x, y, goal.z + z)
            if (spot == goal || !spot.warpable) continue
            val spotEye = Vec3(spot.x + 0.5, getEtherwarpLandingY(spot) + getEyeHeight(true), spot.z + 0.5)
            val blocks = tunnelBlocksFrom(spotEye, goal) ?: continue
            val reach: Action = when {
                canWalk(spot) -> Action.Walk(Vec3(spot.x + 0.5, getEtherwarpLandingY(spot), spot.z + 0.5))
                visibleWarp(here, spot) != null -> Action.Warp(spot)
                else -> continue
            }
            val cost = blocks.size + spotEye.distanceTo(here) * 0.05
            if (best == null || cost < best.first) best = cost to listOf(reach, Action.Tunnel(goal), Action.Warp(goal))
        }
        best?.let { trace("staged tunnel to $goal via ${(it.second.first() as? Action.Warp)?.target ?: "walking"}") }
        return best?.second
    }

    private fun tunnelPoint(goal: BlockPos) = Vec3(goal.x + 0.5, getEtherwarpLandingY(goal) - 0.05, goal.z + 0.5)

    /** Solid blocks on the straight line to the top of [goal], or null when there are too many or some are out of reach. */
    private fun tunnelBlocks(from: Vec3, goal: BlockPos): Set<BlockPos>? = tunnelBlocksFrom(from, goal)

    private fun tunnelBlocksFrom(from: Vec3, goal: BlockPos): Set<BlockPos>? {
        if (maxTunnel == 0 || findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) } == null) return null
        val to = tunnelPoint(goal)
        val length = from.distanceTo(to)
        if (length > 58.0) return null
        val dir = to.subtract(from).normalize()
        val down = goal.y + 1 <= from.y - getEyeHeight(true) - 2
        val blocks = linkedSetOf<BlockPos>()
        var t = 0.0
        while (t < length) {
            val pos = BlockPos.containing(from.add(dir.scale(t)))
            t += 0.05
            if (pos == goal) break
            if (pos in blocks) continue
            val state = level.getBlockState(pos)
            if (state.getCollisionShape(level, pos).isEmpty) continue
            if (state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.BARRIER)) return null
            // Falling while digging down brings the rest into reach; sideways it all has to be reachable from here.
            val inShaft = down && abs(pos.x + 0.5 - from.x) < 1.0 && abs(pos.z + 0.5 - from.z) < 1.0
            if (!inShaft && !inReach(from, pos)) return null
            blocks.add(pos)
            if (blocks.size > maxTunnel) return null
        }
        return blocks.takeIf { it.isNotEmpty() }
    }

    private fun tickBoom(a: Action.Boom) {
        if (a.used) {
            if (level.getBlockState(a.block).isAir || a.ticks > 25) {
                queue.removeFirst(); release()
                if (queue.isEmpty()) plan(quick = true)
            }
            return
        }
        if (level.getBlockState(a.block).isAir) { queue.removeFirst(); release(); if (queue.isEmpty()) plan(); return }
        if (a.ticks > 120) return failStep("could not superboom ${a.block}")
        wantSneak = false
        val from = eye(false)
        val point = clickPoint(from, a.block) ?: Vec3.atCenterOf(a.block)
        aimAt(from, point)
        if (!ready()) return
        if (player.lastSentInput.shift) return
        val slot = findSlot { it.skyblockId in setOf("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT") } ?: return failStep("no superboom")
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        val hit = mc.hitResult as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK || hit.blockPos != a.block) { animation = null; limiter = null; aimDone = false; return }
        trace("superboom ${a.block}")
        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        a.used = true; a.ticks = 0
    }

    private var itemsAtStart = 0
    private fun tickCollect(a: Action.Collect) {
        wantSneak = false
        if (a.ticks == 1) itemsAtStart = itemEvents
        val nearby = level.getEntitiesOfClass(ItemEntity::class.java, AABB(a.spot).inflate(2.5)).isNotEmpty()
        val bats = level.getEntitiesOfClass(Bat::class.java, player.boundingBox.inflate(12.0)).isNotEmpty()
        when {
            itemEvents > itemsAtStart -> finish(a)
            a.ticks > 2 && !nearby && !bats -> finish(a)
            a.ticks > 12 -> finish(a)
        }
    }

    private var lastMouse: Pair<Double, Double>? = null
    private var batsAtStart = 0
    /** Spirit Sceptre straight at the floor: the bats burst on the blocks at once and the blast takes the secret bat. */
    private fun tickBat(a: Action.KillBat) {
        if (a.ticks == 1) batsAtStart = batEvents
        if (batEvents > batsAtStart) return finish(a)
        if (a.used) { if (a.ticks > 8) finish(a); return }
        if (a.ticks > 60) return finish(a)
        wantSneak = false
        aimDirection(player.yRot, 90f)
        if (!ready() || player.lastSentInput.shift) return
        val slot = batItems.firstNotNullOfOrNull { id -> findSlot { it.skyblockId == id } } ?: return finish(a)
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        trace("sceptre at floor for bat")
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
        a.used = true; a.ticks = 0
    }

    // ---------------------------------------------------------------- aiming

    private fun aimAt(from: Vec3, point: Vec3) {
        val dir = getDirection(from, point)
        val yaw = dir.yaw
        val pitch = dir.pitch
        val previous = aimYaw
        if (previous == null || angle(previous, yaw) > 15f || abs(aimPitch - pitch) > 15f) {
            animation = null; limiter = null; aimDone = false; settle = 0
        } else if (angle(previous, yaw) > 0.01f || abs(aimPitch - pitch) > 0.01f) aimDone = false
        aimYaw = yaw; aimPitch = pitch
    }

    private fun aimDirection(yaw: Float, pitch: Float) {
        val previous = aimYaw
        if (previous == null || angle(previous, yaw) > 15f || abs(aimPitch - pitch) > 15f) {
            animation = null; limiter = null; aimDone = false; settle = 0
        } else if (angle(previous, yaw) > 0.01f || abs(aimPitch - pitch) > 0.01f) aimDone = false
        aimYaw = yaw; aimPitch = pitch
    }

    private fun ready(): Boolean {
        val yaw = aimYaw ?: return false
        if (!(aimDone || (angle(player.yRot, yaw) < 0.01f && abs(player.xRot - aimPitch) < 0.01f))) { settle = 0; return false }
        return ++settle > clickDelay
    }

    /** Per frame: turns the real camera with the client's natural rotation animation, then a capped exact finish. */
    private fun rotateFrame() {
        if (!routing || paused || mc.screen != null) return
        val yaw = aimYaw ?: return
        val pitch = aimPitch
        if (aimDone && angle(player.yRot, yaw) < 0.01f && abs(player.xRot - pitch) < 0.01f) return
        val anim = animation ?: RotationAnimation(player.yRot.toDouble(), player.xRot.toDouble(), rotationTime).also { animation = it }
        val cap = limiter ?: SimonSaysTurnLimiter(turnSpeed.toDouble()).also { limiter = it }
        val now = System.nanoTime() / 1_000_000
        val step = anim.sample(yaw.toDouble(), pitch.toDouble(), mc.options.sensitivity().get(), now)
        val desiredYaw = if (step.finished) player.yRot + wrap(yaw - player.yRot).toDouble() else step.yaw
        val desiredPitch = if (step.finished) pitch.toDouble() else step.pitch
        val capped = cap.sample(player.yRot.toDouble(), player.xRot.toDouble(), desiredYaw, desiredPitch, now)
        player.rotate(capped.yaw, capped.pitch)
        aimDone = step.finished && capped.caughtUp
    }

    // ---------------------------------------------------------------- geometry

    private fun eye(sneak: Boolean) = Vec3(player.x, player.y + getEyeHeight(sneak), player.z)

    private fun standingOn(block: BlockPos): Boolean {
        val feet = player.position()
        return abs(feet.x - (block.x + 0.5)) < 0.7 && abs(feet.z - (block.z + 0.5)) < 0.7 && abs(feet.y - getEtherwarpLandingY(block)) < 0.6
    }

    /** The block to etherwarp onto for a marked spot; markers are sometimes on the air above the floor. */
    private fun warpBlock(target: BlockPos): BlockPos? {
        if (target.warpable) return target
        // Mid-air markers ("normal tp here"): land on the floor under them, or the closest block next to them.
        for (d in 1..4) {
            val below = target.below(d)
            if (below.warpable) return below
            if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty) break
        }
        return BlockPos.betweenClosed(target.offset(-2, -3, -2), target.offset(2, 1, 2))
            .map { it.immutable() }
            .filter { it.warpable }
            .minByOrNull { it.distSqr(target) }
    }

    /**
     * A block the server will let us etherwarp onto: fences, walls and gates count as full blocks there,
     * so landing on (or right under) one is refused.
     */
    private val BlockPos.warpable: Boolean
        get() {
            if (this in refusedWarps || !isValidEtherwarpBlock(level, this) || fenceLike(this)) return false
            return !fenceLike(above()) && !fenceLike(above(2))
        }

    private fun fenceLike(pos: BlockPos): Boolean {
        val state = level.getBlockState(pos)
        return state.`is`(BlockTags.FENCES) || state.`is`(BlockTags.WALLS) || state.`is`(BlockTags.FENCE_GATES)
    }

    private fun visibleWarp(from: Vec3, target: BlockPos): Vec3? {
        if (target in refusedWarps) return null
        if (from.distanceToSqr(Vec3.atCenterOf(target)) > 60.0 * 60.0) return null
        return getVisiblePoint(from, target)
    }

    private fun clickable(pos: BlockPos): Boolean {
        val block = level.getBlockState(pos).block
        return block is ChestBlock || block is LeverBlock || block is ButtonBlock || block is AbstractSkullBlock
    }

    private val faceOffsets = listOf(
        Vec3(0.5, 0.5, 0.5), Vec3(0.5, 0.9, 0.5), Vec3(0.5, 0.1, 0.5),
        Vec3(0.1, 0.5, 0.5), Vec3(0.9, 0.5, 0.5), Vec3(0.5, 0.5, 0.1), Vec3(0.5, 0.5, 0.9),
    )

    /** A point on [block] the player can look at and click from [from], or null when it is not reachable. */
    private fun clickPoint(from: Vec3, block: BlockPos): Vec3? {
        val shape = level.getBlockState(block).getShape(level, block)
        val unspawned = shape.isEmpty
        // Not spawned yet: it has to be close enough to appear, and the ray may pass the empty block.
        if (unspawned && from.distanceTo(Vec3.atCenterOf(block)) > 3.6) return null
        val box = if (unspawned) AABB(block).deflate(0.1) else shape.bounds().move(block)
        val points = listOf(box.center) + faceOffsets.map {
            Vec3(box.minX + (box.maxX - box.minX) * it.x, box.minY + (box.maxY - box.minY) * it.y, box.minZ + (box.maxZ - box.minZ) * it.z)
        }
        return points.firstOrNull { p ->
            from.distanceTo(p) <= reach &&
                level.clip(ClipContext(from, p, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).let {
                    (it.type == HitResult.Type.BLOCK && it.blockPos == block) || (unspawned && it.type == HitResult.Type.MISS)
                }
        }
    }

    private fun canReach(from: Vec3, block: BlockPos) = clickPoint(from, block) != null

    /** Etherwarp blocks from which [secret] can be clicked, nearest to the player first. */
    private fun standSpots(secret: BlockPos): List<BlockPos> {
        val spots = mutableListOf<BlockPos>()
        for (x in -4..4) for (z in -4..4) for (y in -5..2) {
            val pos = secret.offset(x, y, z)
            if (pos == secret || pos in refusedWarps || !pos.warpable || pos.above() == secret || pos.above(2) == secret) continue
            val standEye = Vec3(pos.x + 0.5, getEtherwarpLandingY(pos) + getEyeHeight(false), pos.z + 0.5)
            if (canReach(standEye, secret)) spots.add(pos)
        }
        val feet = player.position()
        // Prefer spots that already see the next etherwarp, so the route carries on with one hop.
        val next = route?.steps?.getOrNull(stepIndex + 1)?.takeIf { it.kind == RouterStep.Kind.WARP }?.let { warpBlock(real(it.relative)) }
        fun seesNext(pos: BlockPos) = next != null &&
            visibleWarp(Vec3(pos.x + 0.5, getEtherwarpLandingY(pos) + getEyeHeight(true), pos.z + 0.5), next) != null
        return spots.map { it to seesNext(it) }.sortedBy { (pos, sees) ->
            Vec3.atCenterOf(pos).distanceToSqr(feet) + Vec3.atCenterOf(pos).distanceToSqr(Vec3.atCenterOf(secret)) * 0.5 - (if (sees) 10_000.0 else 0.0)
        }.map { it.first }
    }

    private fun collectSpot(target: BlockPos): BlockPos? {
        warpBlock(target)?.let { return it }
        for (d in 2..4) if (target.below(d).warpable && (1 until d).all { level.getBlockState(target.below(it)).isAir }) return target.below(d)
        return listOf(target.north(), target.south(), target.east(), target.west())
            .flatMap { listOf(it, it.below()) }
            .firstOrNull { it.warpable }
    }

    private fun findSlot(predicate: (ItemStack) -> Boolean): Int? {
        if (predicate(player.mainHandItem) && !player.mainHandItem.isEmpty) return player.inventory.selectedSlot
        return (0..8).firstOrNull { val stack = player.inventory.getItem(it); !stack.isEmpty && predicate(stack) }
    }

    /** A hotbar slot whose right click does nothing but open/flip the secret (no teleports or abilities). */
    private fun safeSlot(): Int? {
        val held = player.mainHandItem
        if (held.isEmpty || held.skyblockId !in abilityItems) return null
        return (0..8).firstOrNull { player.inventory.getItem(it).isEmpty }
            ?: findSlot { it.skyblockId == "DUNGEONBREAKER" || it.`is`(ItemTags.PICKAXES) }
            ?: (0..8).firstOrNull { player.inventory.getItem(it).skyblockId !in abilityItems }
    }

    private fun angle(a: Float, b: Float) = abs(wrap(a - b))
    private fun wrap(v: Float): Float { var r = v % 360f; if (r >= 180f) r -= 360f; if (r < -180f) r += 360f; return r }

    // ---------------------------------------------------------------- start trigger, render

    private fun checkAutoStart() {
        if (routing || startMode.selected != "Near start") return
        val r = route ?: return
        val current = room ?: return
        if (current.name in finishedRooms) return
        val start = r.startPos?.let { current.getRealCoords(it) } ?: return
        val feet = player.position()
        if (abs(feet.x - (start.x + 0.5)) < 1.5 && abs(feet.z - (start.z + 0.5)) < 1.5 && abs(feet.y - (start.y + 1)) < 2.5 && player.onGround()) startRoute(false)
    }

    init {
        on<TickEvent.End> {
            if (mc.player == null || !enabled) return@on
            if (!routing && Dungeon.currentRoom?.takeIf { it.rotation != Rotations.NONE } !== room) refreshRoom()
            if (mc.screen == null) checkAutoStart()
        }
    }

    private fun drawRoute(ctx: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext) {
        val r = route ?: return
        val current = room ?: return
        if (Dungeon.currentRoom !== current) return
        r.startPos?.let { ctx.drawWireFrameBox(AABB(current.getRealCoords(it)), Colour.RED, 2f, false) }
        var last: Vec3? = r.startPos?.let { Vec3.atCenterOf(current.getRealCoords(it)).add(0.0, 0.6, 0.0) }
        r.steps.forEachIndexed { i, s ->
            val pos = current.getRealCoords(s.relative)
            val active = i == stepIndex
            val done = routing && i < stepIndex
            val colour = when {
                active -> Colour.YELLOW
                done -> Colour.GREY
                s.kind == RouterStep.Kind.SECRET -> Colour.GREEN
                else -> Colour.MAGENTA
            }
            ctx.drawWireFrameBox(AABB(pos), colour, if (active) 3f else 1.5f, false)
            val centre = Vec3.atCenterOf(pos).add(0.0, 0.6, 0.0)
            last?.let { ctx.drawLine(listOf(it, centre), colour, false, 1f) }
            last = centre
            ctx.drawText(Component.literal("${i + 1}" + (s.note?.let { " §7$it" } ?: "")), centre.add(0.0, 0.4, 0.0), colour, depth = false)
        }
        queue.filterIsInstance<Action.Warp>().forEach { ctx.drawWireFrameBox(AABB(it.target), Colour.CYAN, 2f, false) }
    }

    // ---------------------------------------------------------------- storage

    private fun loadRoutes(): Map<String, RouterRoute> {
        if (!file.exists()) return importDefault(quiet = true)
        val loaded = runCatching { ConfigSystem.load(file) { mapOf<String, RouterRoute>() } }.getOrElse {
            logger.error("[AutoRouter] could not load routes", it); return emptyMap()
        }
        // Routes converted before secret types existed: convert the bundled routes again.
        val secrets = loaded.values.flatMap { it.steps }.filter { it.kind == RouterStep.Kind.SECRET }
        return if (secrets.isNotEmpty() && secrets.all { it.secret == null }) importDefault(quiet = true) else loaded
    }

    private fun importDefault(quiet: Boolean = false): Map<String, RouterRoute> {
        val json = AutoRouter::class.java.getResourceAsStream("/assets/quoi/autorouter/waypoints.json")?.bufferedReader()?.use { it.readText() }
            ?: return emptyMap<String, RouterRoute>().also { if (!quiet) modMessage("&cBundled routes are missing.") }
        return save(WaypointConverter.convert(json), quiet)
    }

    private fun importFile(source: File) {
        if (!source.isFile) return modMessage("&cNo file at ${source.path}")
        runCatching { save(WaypointConverter.convert(source.readText()), false); refreshRoom() }
            .onFailure { modMessage("&cCould not convert ${source.name}: ${it.message}") }
    }

    private fun save(converted: Map<String, RouterRoute>, quiet: Boolean): Map<String, RouterRoute> {
        ConfigSystem.save(file, converted).onFailure { logger.error("[AutoRouter] could not save routes", it) }
        routes = converted
        if (!quiet) modMessage("Converted ${converted.size} rooms, ${converted.values.sumOf { it.steps.size }} steps.")
        return converted
    }

    fun debugState() = "enabled=$enabled routing=$routing paused=$paused step=${stepIndex + 1}/${route?.steps?.size} " +
        "planning=${planning != null} queue=${queue.map { it::class.simpleName }} aim=$aimYaw/$aimPitch done=$aimDone"

    private fun info() {
        val current = Dungeon.currentRoom ?: return modMessage("Not in a room.")
        val r = routes[current.name] ?: return modMessage("${current.name}: no route.")
        modMessage("${current.name}: ${r.steps.size} steps, start=${r.startPos?.let { current.getRealCoords(it) }}, " +
            (if (routing) "step ${stepIndex + 1}${if (paused) " (paused)" else ""}, queue=${queue.map { it::class.simpleName }}" else "idle"))
    }

    private fun trace(message: String) { if (diagnostics) logger.info("[AutoRouter] $message"); if (diagnostics) modMessage("&7$message") }
}
