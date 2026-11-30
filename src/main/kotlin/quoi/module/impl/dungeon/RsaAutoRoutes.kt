package quoi.module.impl.dungeon

import net.minecraft.client.KeyMapping
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.Pose
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.api.colour.Colour
import quoi.api.commands.internal.BaseCommand
import quoi.api.events.*
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.Keybinds
import quoi.api.skyblock.dungeon.Dungeon
import quoi.config.configPath
import quoi.module.Module
import quoi.module.impl.dungeon.legitroutes.RsaEther
import quoi.module.impl.dungeon.legitroutes.RsaRoutes
import quoi.module.impl.dungeon.recorder.Recorders
import quoi.module.impl.dungeon.rsaroutes.RsaAwaits
import quoi.module.impl.dungeon.rsaroutes.RsaCrypts
import quoi.module.impl.dungeon.rsaroutes.RsaFrame
import quoi.module.impl.dungeon.rsaroutes.RsaNode
import quoi.module.impl.dungeon.rsaroutes.RsaSecrets
import quoi.module.impl.dungeon.rsaroutes.RsaType
import quoi.module.impl.floor7.SimonSaysTurnLimiter
import quoi.utils.ChatUtils.modMessage
import quoi.utils.WorldUtils.etherwarpable
import quoi.utils.render.drawCylinder
import quoi.utils.render.drawFilledBox
import quoi.utils.render.drawLine
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.RotationAnimation
import quoi.utils.skyblock.player.RotationUtils.rotate
import quoi.utils.skyblock.player.SwapManager
import java.io.File
import kotlin.math.abs

/**
 * RSA's auto routes (ricedotwho/rsa AutoRoutes + nodes), ported whole: the same route file, rings, node types,
 * priorities and awaits, and RSA's room maths. What RSA does with packets is done for real here: every click
 * turns your camera onto RSA's exact angle and uses the item once the server has that rotation, and break rings
 * mine their blocks one by one within reach instead of breaker aura.
 */
object RsaAutoRoutes : Module("RSA Routes", desc = "RSA's auto routes, done legit: real camera turns and real mining. /rsa help") {
    private val rotationTime by slider("Rotation time", 120, 40, 400, 10, unit = "ms")
    private val turnSpeed by slider("Max turn speed", 360, 90, 1800, 10, unit = "deg/s")
    private val editMode by switch("Edit mode", false, "Show rings without running them.")
    private val resyncItem by switch("Resync held item", false, "When a route starts, swap to another slot and back first (practice servers).")
    private val zeroPing by switch("Zero ping warps", true,
        "Like Noamm's zero ping etherwarp: once a warp is sent, the route carries on from where it will land (the next warp can go " +
        "before the server has answered), and the server's teleport is taken without it turning your camera back (no rotate).")
    private val startEsp by switch("Start rings through walls", true, "Draw the route's green start rings through walls, so you can find them from anywhere.")
    private val backups by switch("Backups", false,
        "Extra steps for when RSA's route misses a secret (they cost time): going back for a bat, or after it; a detour to a " +
        "ring nearer a hidden secret; warping to secrets left at the end. " +
        "Off, the route runs as RSA made it.")
    private val crouchEye by selector("Crouch eye", "Animated", listOf("Instant", "Animated"),
        desc = "The eye an etherwarp goes from as you crouch. Instant: 1.27 from the tick you crouch (Clear's practice server, Odin's " +
            "etherwarp box). Animated: it slides down from 1.62 like the camera, half the way each tick (Hypixel, by players' reports): " +
            "a warp from a fresh crouch waits till the eye is down (3 ticks more), and a warp no look lands from (not from up a " +
            "jump nor from elsewhere in its ring) whose own look the server turns down too goes again a tick or few into a fresh crouch.")
    private val animatedCrouch get() = crouchEye.selected == "Animated"
    private val holdKey by keybind("Hold to start", Keybinds.KEY_LEFT_ALT,
        "A route only starts while you hold this down, standing in one of its green start rings. Once going it runs on by itself.")
    private val alignStart by switch("Align on start rings", true,
        "Before a route begins, step exactly onto the middle of its green start ring (the room recorder's start aligner).")
    private val startKey: quoi.module.settings.impl.KeybindComponent = register(keybind("Go to route start",
        desc = "Etherwarp to the nearest green start ring of the room you're in (the interactive map's pathfinder finds the way)."))
        .onPress { if (enabled && mc.gui.screen() == null && !editMode) goToStart() }
    private val addBlockKey by keybind("Add/remove break block", Keybinds.KEY_SEMICOLON, "Look at a block while in a break ring to add or remove it.")
        .onPress { if (mc.gui.screen() == null) addOrRemoveBlock() }

    private val source by selector("Routes", "RSA", listOf("RSA", "Ashfall"),
        desc = "Ashfall: config/quoi!/ashfall_routes.json (Ashfall's Main.json, run in its order with its recorded angles). RSA: config/quoi!/rsa_routes.json (editable with /rsa add).")
        .onValueChanged { _, _ -> reload() }
    val file = File(configPath, "rsa_routes.json")
    val ashfallFile = File(configPath, "ashfall_routes.json")
    private val ashfall get() = source.selected == "Ashfall"
    private var data: MutableMap<String, MutableList<RsaNode>> = load()
    private val redo = mutableMapOf<String, MutableList<RsaNode>>()

    private var frameRoom: String? = null
    private var frame: RsaFrame? = null
    private var nodes: List<RsaNode> = emptyList()
    private var tick = 0

    // the ring being done, and how far along
    private var current: RsaNode? = null
    private var realNode: RsaNode? = null
    private var inNode: RsaNode? = null
    private var aim: Pair<Float, Float>? = null
    private var motion: RotationAnimation? = null
    /** The look [motion] was begun for. */
    private var motionTarget: Pair<Float, Float>? = null
    private var limiter: SimonSaysTurnLimiter? = null
    private var turned = false
    private var crouched = 0
    private var mineQueue: MutableList<BlockPos> = mutableListOf()
    private var mineBlock: BlockPos? = null
    private var mineTicks = 0
    private var attackHeld = false
    private var teleportFrom: Vec3? = null
    private var teleportWait = 0
    private var teleported = false
    private var landedTick = -100
    /** When the last landing was, in real time (a lagging client runs several ticks at once; the server's reveal comes in real time). */
    private var landedMs = 0L
    private var actionTicks = 0
    private var lastActionTick = -1000
    private var resyncStep = 0
    /** The look you had when you got to a break ring; the camera goes back to it once the blocks are mined. */
    private var arrivalLook: Pair<Float, Float>? = null
    private var restoreLook: Pair<Float, Float>? = null
    // RSA leaves secrets to its secret aura; here a ring waiting for secrets opens them by hand
    private var secretTarget: BlockPos? = null
    private var secretTicks = 0
    private var barBlock: BlockPos? = null
    private val clickedSecrets = mutableSetOf<BlockPos>()
    /** Secrets given up on from this ring (out of view, won't open); another ring tries them again. */
    private val skippedHere = mutableSetOf<BlockPos>()
    private val minedBars = mutableSetOf<BlockPos>()
    /** Blocks mined out of the way and when; one that comes back is a crypt wall that needs a superboom first. */
    private val clearedAt = mutableMapOf<BlockPos, Int>()
    private var boomBlock: BlockPos? = null
    private var boomAt = -100
    /** The block the route's last boom ring blew: a warp right after waits until it's gone on your side too. */
    private var boomedBlock: BlockPos? = null
    private var barSince = 0
    /** The last block the attack key went down on, and when: a block hit and still standing is a crypt wall. */
    private var lastHitBlock: BlockPos? = null
    private var lastHitTick = -100
    private var mineNoHit = 0
    private var clickedAt = -100
    private var lastBatTick = -1000
    private var awaitSince = 0
    /** Ashfall warp: the look actually used for this ring (the recorded one, or the smallest nudge of it that lands). */
    private var ewFix: Triple<RsaNode, Vec3, Pair<Float, Float>>? = null
    /**
     * A warp the crouched eye can't make from the ground (the 1.27 eye of modern servers is lower than the 1.54 RSA's
     * routes were made with): the look that lands it from near the top of a jump.
     */
    private class JumpWarp(val n: RsaNode, val look: Pair<Float, Float>)
    private var jumpWarp: JumpWarp? = null
    /** A warp no look lands from where the route is yet (a warp still in the air, or not down on the ring): decided once you are. */
    private var ewWait: RsaNode? = null
    /** Going to a start ring: the blocks still to land on (the pathfinder's way there) with each hop's look, and the ring. */
    private var navHops: ArrayDeque<Pair<BlockPos, Pair<Float, Float>>>? = null
    private var navRing: RsaNode? = null
    /** The block a way to a secret the route left ends on (instead of a ring), and the secrets gone to like that. */
    private var navSpot: BlockPos? = null
    /** When a lever was last pulled: a locked chest it opens is gone back to before any more of the route runs. */
    private var leverAt = -1
    /**
     * Levers gone for this run: one the route couldn't pull from where it waits (RSA's aura reaches through walls) is gone
     * to by the cleanup like a secret, as it may open the way to the room's last one (Purple Flags' gate).
     */
    private val leversSeen = mutableSetOf<BlockPos>()
    /** What the cleanup's way is for: gone for first once there. */
    private var navSecret: BlockPos? = null
    /** A lever the cleanup went to: once pulled, the rings the route gave up on get another go (it may have opened their way). */
    private var cleanupLever: BlockPos? = null
    /**
     * The redstone key picked up (its skull clicked): it goes onto a redstone block with a right-click, like RSA's aura does
     * it, so until then those count as secrets (Redstone Key's door to its last chest).
     */
    private var hasRedstoneKey = false
    /** When a ring last used a wither blade (its teleport in place is told apart from a warp's landing). */
    private var bladeAt = -100
    /** When that blade's teleport in place came in. */
    private var bladeLanded = -100
    /** A bat ring of the route no bat came near while one flew about further off: gone back to at the route's end. */
    private var batMissed: RsaNode? = null
    private val batReturns = HashMap<RsaNode, Int>()
    /** Where the key went (on top of the redstone block clicked): its skull there isn't picked up again. */
    private var keyPlacedAt: BlockPos? = null
    /** A room that said no digging ("a mystical force prevents you digging in this room"): nothing is mined or boomed there. */
    private var noDigRoom: String? = null
    /** Boom rings of the route already done from elsewhere ([missedBoomFor]). */
    private val boomsMade = mutableSetOf<RsaNode>()
    private val boomsChecked = mutableSetOf<Pair<RsaNode, RsaNode>>()
    private val cleanupTried = mutableSetOf<BlockPos>()
    private val cleanupSpotsUsed = HashMap<BlockPos, MutableSet<BlockPos>>()
    /** Where the items picked up this run lay (their markers may stay a moment). */
    private val pickedItems = mutableListOf<Vec3>()
    private var navSearching = false
    /** Lining up exactly on a start ring before its route begins (the room recorder's start aligner). */
    private var aligner: quoi.module.impl.dungeon.recorder.TwoAngleAligner? = null
    private var alignRing: RsaNode? = null
    private var alignedRing: RsaNode? = null
    private var alignTicks = 0
    /** A small crouched step (the same aligner): to a spot a secret is in reach from, or within a ring to line its warp up. */
    private var stepTarget: Vec3? = null
    private var stepAligner: quoi.module.impl.dungeon.recorder.TwoAngleAligner? = null
    private var stepTicks = 0
    private var stepReplans = 0
    /** The ring a step toward a secret left (it hadn't run yet): stepped back onto once the secret's done. */
    private var steppedOff: RsaNode? = null
    /** The secret a step is for: the step ends as soon as it's in reach. */
    private var stepSecret: BlockPos? = null
    /** The secret the last step was for: gone for first once you're there (not a nearer one that's no easier from there). */
    private var stepGoal: BlockPos? = null
    /** A step that's a drop through a hole a break opened: the height it began at (it's over once you land in a ring below). */
    private var stepDropFrom: Double? = null
    /** How near the step's end a stop counts as there. */
    private var stepSlack = 0.03
    /** The bat ring a chase after its bat is for (chaseBat): the swing where the way ends, and that ring again if it misses. */
    private var batChaseFor: RsaNode? = null
    /** The eye height as the camera has it, sliding between standing and crouched (Crouch eye: Animated). */
    private var animEye = RsaEther.STAND_EYE_HEIGHT
    /**
     * A warp made [k] ticks into a fresh crouch with [look] (Crouch eye: Animated, the eye then 1.27 + 0.35 x 0.5^k): stand up
     * till the eye is back up, crouch, and it goes on that tick. In place of a jump warp.
     */
    private class CrouchWarp(val n: RsaNode, val look: Pair<Float, Float>, val k: Int) { var standing = true }
    private var crouchWarp: CrouchWarp? = null
    /** Rings whose crouch warp went: if they run again, it's the jump (the eye wasn't what it was taken for). */
    private val crouchTried = HashSet<RsaNode>()
    /**
     * Rings whose own look, landing nowhere by our model, the server wouldn't warp either: a crouch warp is tried then, and
     * only then (where no look lands by our model the route's own often still does: Quad Lava's #4 on Clear).
     */
    private val ownFailed = HashSet<RsaNode>()
    /** Dropped items a step was already made for (entity ids). */
    private val itemsStepped = HashSet<Int>()
    /** The warp ring on the spot of the break ring running (its blocks are mined until that warp fits), and what of the break the rest of the route needs. */
    private var breakWarp: RsaNode? = null
    private var breakKeep: Set<BlockPos> = emptySet()
    /** This room's known crypt blocks (RsaCrypts): boomed straight away when in the way, never mined first. */
    private var crypts: Set<BlockPos> = emptySet()
    /** Dev: the start key counts as held (the test clients can't hold a key). */
    @JvmStatic var debugStartHeld = false

    /** A block the breaker couldn't take (it came back, or won't break): a crypt block, remembered for this room. */
    private fun cryptFound(b: BlockPos) {
        val room = Dungeon.currentRoom ?: return
        RsaCrypts.record(room, b)
        crypts = RsaCrypts.of(room)
    }
    private val stepped = mutableSetOf<BlockPos>()
    /**
     * A secret in view but out of your reach from the ground, in it from partway up a jump: the secret, the look that
     * clicks it from up there (turned to before the jump, held through it), and the tick you jumped (-1 before).
     */
    private class JumpClick(val secret: BlockPos, val look: Pair<Float, Float>, var at: Int = -1)
    private var jumpClick: JumpClick? = null
    private val jumpClicked = mutableSetOf<BlockPos>()
    private val jumpNoted = mutableSetOf<BlockPos>()
    /** A warp that lines up only from another spot inside its ring: the spot, and whether the step there has been made. */
    private var ringStep: Triple<RsaNode, Vec3, Boolean>? = null
    private val ringStepped = mutableSetOf<RsaNode>()
    /** What the last search for a spot inside a ring found (for the trace). */
    private var ringSearch = ""
    /** The break ring done last: a floor block it opened beside you can be the route's way down. */
    private var lastBreak: RsaNode? = null
    /** The rings of this room run since the run began: a part of the route not run yet starts at a start ring not in here. */
    private val ranThisRun = mutableSetOf<RsaNode>()
    /** Start rings of other parts already gone for in this run (once each, even if the way there wasn't found). */
    private val partsTried = mutableSetOf<RsaNode>()
    /** The room's secret counter as the action bar shows it ("x/y Secrets"), and the room it was for (a done room stops showing it). */
    private var barFound = 0
    private var barTotal = 0
    private var barRoom: Any? = null
    /** The camera while an align step turns you for its one tick of movement; put back at the end of the tick. */
    private var alignCamera: FloatArray? = null
    private var jumpAt = -100
    private val jumpFailed = mutableSetOf<RsaNode>()
    /** The block the last warp was meant to land on, and the ring that sent it. */
    private var warpGoal: Pair<RsaNode, BlockPos>? = null
    /** Where the last warp's look was predicted to land (null when it wasn't a valid landing). */
    private var warpPredicted: BlockPos? = null
    /** Turning for the ring below while you drop onto it. */
    private var fallAiming = false
    private var lastGrabDig = false
    /** Hidden secrets already gone to another ring for: once per dungeon, so a route that comes back doesn't loop. */
    private val detoured = mutableSetOf<BlockPos>()
    /** Gone to a ring nearer a hidden secret: the waiting ring whose own warp carries on from there once it's taken. */
    private var detourReturn: RsaNode? = null
    /** The detour's spot can't do the waiting ring's warp: warp back onto that ring instead, and it goes from there. */
    private var detourBack = false
    /** Blocks mined toward the secret being gone for (a cheap dig stops after two). */
    private var dugForTarget = 0
    private var lastGrabCheap = false
    /** Zero ping: a warp sent and not answered by the server yet, with where it lands. */
    private class InFlight(val feet: Vec3, val ring: RsaNode, val sent: Int)
    private val inFlight = ArrayDeque<InFlight>()
    /** Packets sent in the last 2 s (when, which kind), for the trace if the server says they come too fast. */
    private val sentLog = ArrayDeque<Pair<Long, String>>()
    /** Ashfall: the file order of the last ring done in this room (a route that comes back to a spot goes on from there). */
    private var ashfallLast = -1
    /** Where the look-back after mining applies: the break ring's spot. */
    private var restoreAt: Vec3? = null
    /** A chest was clicked: the next chest screen that opens (within 3 s) gets closed. */
    private var closeArmed = -1000
    /** Blocks a break ring couldn't mine (didn't break, or the crosshair wouldn't land): not tried again in that ring. */
    private val failedMines = mutableSetOf<BlockPos>()
    private val warpRetries = mutableMapOf<RsaNode, Int>()
    /** A landing that might be off the route: judged once you've settled, so a ring you drop onto still counts. */
    private var pendingOffRoute: Pair<RsaNode, BlockPos>? = null
    private var pendingOffRouteAt = 0

    // ---- timing: why each tick didn't act, counted per action and per run (trace lines; the dev harness reads them)
    private var why = "idle"
    private var lastWhy = ""
    private var whySince = 0
    private val actionWhy = linkedMapOf<String, Int>()
    private val runWhy = linkedMapOf<String, Int>()
    private var runStart = -1
    private var runLastAction = -1
    private var runActions = 0
    private var runWarps = 0
    private var runSecrets = 0
    private var runRoom: String? = null

    private fun trace(msg: String) { logger.info("[RsaRoutes] t=$tick $msg"); debugSink?.invoke("route: $msg") }

    /** Dev builds: also gets every trace line (the dev harness writes them to its trace file). */
    var debugSink: ((String) -> Unit)? = null

    // ---------------- data

    private fun load(): MutableMap<String, MutableList<RsaNode>> {
        val f = if (ashfall) ashfallFile else file
        if (!f.isFile) return linkedMapOf()
        return runCatching { if (ashfall) RsaNode.readAshfall(f.readText()) else RsaNode.readAll(f.readText()) }
            .onFailure { logger.error("[RsaRoutes] could not read ${f.name}", it) }.getOrDefault(linkedMapOf())
    }

    private fun save() {
        if (ashfall) return modMessage("Editing writes RSA's format: switch Routes to RSA first.")
        runCatching {
            if (file.exists()) file.copyTo(File(File(configPath, "rsa_routes_backups").apply { mkdirs() }, "${System.currentTimeMillis()}.json"))
            file.writeText(RsaNode.writeAll(data))
        }.onFailure { modMessage("Could not save RSA routes: ${it.message}") }
    }

    private fun reload() { data = load(); frameRoom = null; stopAction("reloaded") }

    /**
     * The rings to run in [room]: the file's (each worked out for this copy of the room, the editor needs them all), with
     * RsaFixes' changes for rooms where RSA's route misses a secret.
     */
    private fun withFixes(name: String, list: List<RsaNode>, f: RsaFrame, room: quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom): List<RsaNode> {
        list.forEach { it.calculate(f, room) }
        if (ashfall) return list
        return quoi.module.impl.dungeon.rsaroutes.RsaFixes.apply(name, list).onEach { if (it !in list) it.calculate(f, room) }
    }

    /** This room's rings, worked out for this copy of the room (cached until you change rooms). */
    private fun roomNodes(): List<RsaNode> {
        val room = Dungeon.currentRoom ?: return emptyList()
        if (Dungeon.inBoss || !Dungeon.inDungeons) return emptyList()
        // (puzzle and fairy rooms are left alone: nothing of the route runs there, nothing is grabbed)
        if (room.data.type == quoi.api.skyblock.dungeon.odonscanning.tiles.RoomType.PUZZLE ||
            room.data.type == quoi.api.skyblock.dungeon.odonscanning.tiles.RoomType.FAIRY) return emptyList()
        val f = RsaFrame.of(room) ?: return emptyList()
        if (frameRoom != room.name || frame?.cx != f.cx || frame?.cz != f.cz || frame?.turn != f.turn) {
            frameRoom = room.name; frame = f
            crypts = RsaCrypts.of(room)
            nodes = withFixes(room.name, data[room.name].orEmpty(), f, room)
            skippedHere.clear(); secretTarget = null; barBlock = null; boomBlock = null; jumpClick = null
            warpGoal = null; warpRetries.clear(); pendingOffRoute = null; ashfallLast = -1; restoreLook = null; inFlight.clear(); detourReturn = null; detourBack = false
            endRun("room changed")
            stopAction("room changed")
        }
        return nodes
    }

    init {
        val cmd = BaseCommand("rsa")
        cmd.sub("help") { modMessage("/rsa add <ew|aotv|use|bat|boom|break> [secrets] [click] [start] [raytrace] [sneak], /rsa remove, /rsa undo, /rsa redo, /rsa clear, /rsa load, /rsa fetch, /rsa check, /rsa info. Rings run on their own once RSA Routes is on; ${Keybinds.KEY_SEMICOLON.let { "the add-block key" }} adds blocks to the break ring you're in.") }
        cmd.sub("add") { type: String -> addNode(type, 0, false, false, false, false) }
        cmd.sub("add") { type: String, secrets: Int -> addNode(type, secrets, false, false, false, false) }
        cmd.sub("add") { type: String, secrets: Int, click: Boolean -> addNode(type, secrets, click, false, false, false) }
        cmd.sub("add") { type: String, secrets: Int, click: Boolean, start: Boolean -> addNode(type, secrets, click, start, false, false) }
        cmd.sub("add") { type: String, secrets: Int, click: Boolean, start: Boolean, raytrace: Boolean -> addNode(type, secrets, click, start, raytrace, false) }
        cmd.sub("add") { type: String, secrets: Int, click: Boolean, start: Boolean, raytrace: Boolean, sneak: Boolean -> addNode(type, secrets, click, start, raytrace, sneak) }
        cmd.sub("remove") { removeNearest() }
        cmd.sub("undo") { undo() }
        cmd.sub("redo") { redoNode() }
        cmd.sub("clear") { clearRoom() }
        cmd.sub("load") { reload(); modMessage("Loaded RSA routes: ${data.size} rooms.") }
        cmd.sub("fetch") {
            modMessage("Downloading RSA routes...")
            RsaRoutes.fetch { r -> mc.execute { modMessage(r.fold({ reload(); "RSA routes saved: $it rooms." }, { "Download failed: ${it.message}" })) } }
        }
        cmd.sub("check") { check() }
        cmd.sub("info") {
            val room = Dungeon.currentRoom
            val list = roomNodes()
            modMessage("${room?.name ?: "No room"}: ${list.size} rings (" + list.groupingBy { it.type.id }.eachCount().entries.joinToString { "${it.value} ${it.key}" } +
                "), frame centre ${frame?.cx}, ${frame?.cz} turn ${frame?.turn}")
        }
        cmd.register()

        on<WorldEvent.Change> {
            frameRoom = null; clickedSecrets.clear(); minedBars.clear(); clearedAt.clear(); detoured.clear(); detourReturn = null; detourBack = false; jumpFailed.clear(); crouchTried.clear(); ownFailed.clear(); itemsStepped.clear(); secretSentAt.clear(); digLine = null; stopAction("world changed")
            teleportFrom = null; warpGoal = null; pendingOffRoute = null; fallAiming = false; ashfallLast = -1; inFlight.clear()
            navHops = null; navRing = null; navSpot = null; navSecret = null; cleanupLever = null; leversSeen.clear(); hasRedstoneKey = false; keyPlacedAt = null; noDigRoom = null; batMissed = null; batReturns.clear(); cleanupTried.clear(); cleanupSpotsUsed.clear(); boomsMade.clear(); boomsChecked.clear(); pickedItems.clear(); alignRing = null; alignedRing = null; aligner = null
            stepTarget = null; stepAligner = null; stepDropFrom = null; batChaseFor = null; stepSecret = null; stepGoal = null; steppedOff = null; stepped.clear(); jumpClick = null; jumpClicked.clear(); jumpNoted.clear(); ringStep = null; ringStepped.clear(); lastBreak = null; ranThisRun.clear(); partsTried.clear()
        }
        on<DungeonEvent.Secret.Interact> {
            val r = creditRing(); r?.awaits?.let { it.collected++ }
            // (the redstone key's skull: picked up with this click)
            if (blockState.block == net.minecraft.world.level.block.Blocks.PLAYER_HEAD || blockState.block == net.minecraft.world.level.block.Blocks.PLAYER_WALL_HEAD) {
                val id = (mc.level?.getBlockEntity(blockPos) as? net.minecraft.world.level.block.entity.SkullBlockEntity)?.ownerProfile?.partialProfile()?.id
                if (id?.toString() == REDSTONE_KEY_ID || Dungeon.isRedstoneKey(id)) { hasRedstoneKey = true; trace("secret: picked up the redstone key") }
            }
            // (a lever opens the room's locked chest: one clicked or given up on while it was locked gets another go)
            if (blockState.block == net.minecraft.world.level.block.Blocks.LEVER) {
                leverAt = tick
                mc.player?.let { p -> secretSpots(p.position(), 64.0).filter { it.second.contains("locked", true) }.forEach { (b, _) -> clickedSecrets -= b; skippedHere -= b; cleanupTried -= b } }
                // (pulled by the cleanup, after the route was done: the rings it gave up on may work now, a gate it opened, say)
                if (blockPos == cleanupLever) {
                    cleanupLever = null
                    val retry = ranThisRun.filter { (warpRetries[it] ?: 0) >= 3 }.toSet()
                    trace("lever pulled by the cleanup: ${if (retry.isEmpty()) "no ring given up on" else retry.joinToString { name(it) } + " get another go"}")
                    ranThisRun -= retry; partsTried -= retry; retry.forEach { warpRetries.remove(it) }
                    // (and the secrets the cleanup couldn't get to: the way may be open now; a spot used stays used)
                    cleanupTried.clear()
                }
            }
            counted(r, "clicked ${blockState.block.name.string} at ${blockPos.toShortString()}")
        }
        on<DungeonEvent.Secret.Item> { val r = creditRing(); r?.awaits?.let { it.collected++ }; pickedItems += entity.position(); counted(r, "picked up ${entity.item.hoverName.string}") }
        on<DungeonEvent.Secret.Bat> { val r = creditRing(); r?.awaits?.let { it.collected++ }; lastBatTick = tick; counted(r, "bat killed") }
        // the server's teleport for one of our warps: taken without letting it turn the camera (Noamm's no rotate)
        on<PacketEvent.Received, ClientboundPlayerPositionPacket> {
            if (!enabled || !zeroPing) return@on
            val p = mc.player ?: return@on
            val to = net.minecraft.world.entity.PositionMoveRotation.calculateAbsolute(net.minecraft.world.entity.PositionMoveRotation.of(p), packet.change(), packet.relatives()).position()
            // (a wither blade used straight down, a bat ring's, teleports you where you are: its answer can come in before
            // the landing of the warp sent right after it, and isn't that landing)
            if (tick - bladeAt in 0..10) {
                if (to.distanceTo(p.position()) < 0.3) {
                    bladeLanded = tick
                    if (inFlight.isNotEmpty()) { bladeAt = -100; trace("zero ping: the blade's teleport in place, not a warp's landing"); takeQuietly(packet); cancel(); return@on }
                }
            }
            // (the server putting you where you already stand while a warp is in the air, as Hypixel did a few ticks after a
            // landing, isn't that warp's landing either: taken as one, the route went on from the wrong spot and warped again)
            inFlight.firstOrNull()?.let { next ->
                if (to.distanceTo(p.position()) < 0.3 && next.feet.distanceTo(p.position()) > 0.6) {
                    trace("zero ping: the server put you where you stand, not where ${name(next.ring)} lands; still waiting for that")
                    takeQuietly(packet); cancel(); return@on
                }
            }
            val f = inFlight.removeFirstOrNull()
            if (f == null && teleportFrom == null) return@on
            takeQuietly(packet)
            cancel()
            if (teleportFrom != null) { teleportWait = 0; teleported = true }
            if (f != null) {
                landedTick = tick; landedMs = System.currentTimeMillis()
                val off = p.position().distanceTo(f.feet)
                if (off > 0.6) {
                    // it didn't land where it was meant to: anything carried on from there is off; go on from where you are
                    trace("zero ping: ${name(f.ring)} landed at ${fmt(p.position())}, not ${fmt(f.feet)}; going on from here")
                    // (that warp, and the ones sent after it, didn't do theirs: they run again when you're in them)
                    ranThisRun -= f.ring; inFlight.forEach { ranThisRun -= it.ring }
                    inFlight.clear()
                    if (current != null) stopAction("the warp before it landed elsewhere")
                    pendingOffRoute = f.ring to BlockPos.containing(f.feet.x, f.feet.y - 1.0, f.feet.z); pendingOffRouteAt = tick + 2
                } else trace("zero ping: ${name(f.ring)} landed where it was meant to${if (inFlight.isEmpty()) "" else " (${inFlight.size} more on the way)"}")
            }
        }
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> { if (teleportFrom != null) { teleportWait = 0; teleported = true } }
        // (what went out in the last 2 s, by kind: traced if the server says packets come too fast)
        on<PacketEvent.Sent> {
            val now = System.nanoTime()
            sentLog.addLast(now to packet.javaClass.name.substringAfterLast('.'))
            while (now - sentLog.first().first > 2_000_000_000L) sentLog.removeFirst()
        }
        // a block changed near you (a boom's blast reaching your client, a block mined): the warp look worked out before it
        // is worked out again
        on<PacketEvent.ReceivedPost, ClientboundBlockUpdatePacket> { blockChanged(packet.pos); keyShown(packet.pos); secretSent(packet.pos.immutable()) }
        on<PacketEvent.ReceivedPost, ClientboundSectionBlocksUpdatePacket> { packet.runUpdates { pos, _ -> blockChanged(pos); keyShown(pos.immutable()); secretSent(pos.immutable()) } }
        // the server's own count of the room's secrets (its total can differ from quoi's room data)
        on<ChatEvent.ActionBar> {
            Regex("""(\d+)/(\d+) Secrets""").find(message.replace(Regex("§."), ""))?.let { m ->
                barFound = m.groupValues[1].toInt(); barTotal = m.groupValues[2].toInt(); barRoom = Dungeon.currentRoom
            }
        }
        on<ChatEvent.Packet> {
            if (unformatted.contains("Sending packets too fast")) {
                trace("server: sending packets too fast; sent in the last 2 s: ${sentLog.groupingBy { it.second }.eachCount().entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" }}")
            }
            if (teleportFrom != null && unformatted.contains("There are blocks in the way")) { trace("server: there are blocks in the way"); teleportWait = 0 }
            if (inFlight.isNotEmpty() && unformatted.contains("There are blocks in the way")) zeroPingFailed("the server says there are blocks in the way")
            // (puzzle rooms: what's mined comes straight back, booms too)
            // ("A mystical force prevents you digging in this room!" here; worded a little differently elsewhere, maybe)
            if (unformatted.contains("mystical force", true) && unformatted.contains("dig", true)) Dungeon.currentRoom?.name?.let { if (noDigRoom != it) trace("no digging in $it"); noDigRoom = it }
        }
        // RSA's trigger: a click restarts the rings you're in and skips their waits
        on<MouseEvent.Click> {
            if (button != 0 || !state || !enabled || mc.gui.screen() != null || realNode == null) return@on
            onTrigger()
        }

        on<TickEvent.Start>(Priority.LOW) {
            if (enabled && tick - closeArmed in 0..60 && mc.gui.screen() is net.minecraft.client.gui.screens.inventory.ContainerScreen) { mc.player?.closeContainer(); closeArmed = -1000 }
            onTick()
        }
        on<TickEvent.End> { restoreAlignCamera(); if (enabled) actIfSent() }
        on<KeyEvent.Input>(Priority.LOWEST) {
            if (!enabled || editMode || mc.gui.screen() != null) return@on
            val stepTo = stepTarget
            val sa = stepAligner
            if (stepTo != null && sa != null) {
                val p = mc.player ?: return@on
                if (p.isInLava || p.isInWater) {
                    // (in lava or water a press moves you a fraction of what it does on the ground and the drag stops you
                    // almost at once: the aligner's two presses fell far short (Quad Lava's #4 stepped 0.01 of 0.15), so walk
                    // at it, and let go once what you're still carried (all of the speed in lava, four times it in water) gets
                    // you there)
                    val dx = stepTo.x - p.x; val dz = stepTo.z - p.z
                    val dist = kotlin.math.hypot(dx, dz)
                    val toward = if (dist < 1e-6) 0.0 else (p.deltaMovement.x * dx + p.deltaMovement.z * dz) / dist
                    val go = dist - maxOf(toward, 0.0) * (if (p.isInLava) 1.0 else 4.0) > stepSlack * 0.5
                    input.forward = go; input.backward = false; input.left = false; input.right = false
                    input.jump = false; input.shift = false; input.sprint = false
                    if (go) { alignCamera = floatArrayOf(p.yRot, p.xRot, p.yRotO, p.xRotO); p.yRot = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat() }
                    return@on
                }
                val step = sa.next(p, Vec3(stepTo.x, p.y, stepTo.z))
                input.forward = step.input.forward; input.backward = step.input.backward; input.left = step.input.left; input.right = step.input.right
                input.jump = false; input.shift = step.input.shift; input.sprint = false
                step.yaw?.let { yaw -> alignCamera = floatArrayOf(p.yRot, p.xRot, p.yRotO, p.xRotO); p.yRot = yaw }
                return@on
            }
            val ring = alignRing
            val a = aligner
            if (ring != null && a != null) {
                val p = mc.player ?: return@on
                val step = a.next(p, Vec3(ring.realPos.x, p.y, ring.realPos.z))
                input.forward = step.input.forward; input.backward = step.input.backward; input.left = step.input.left; input.right = step.input.right
                input.jump = false; input.shift = step.input.shift; input.sprint = step.input.sprint
                step.yaw?.let { yaw -> alignCamera = floatArrayOf(p.yRot, p.xRot, p.yRotO, p.xRotO); p.yRot = yaw }
                return@on
            }
            if (secretTarget != null) {
                input.shift = false; input.sprint = false
                // (a jump click's jump)
                jumpClick?.let { jc -> if (jc.secret == secretTarget && jc.at >= 0 && tick - jc.at in 0..1 && mc.player?.onGround() == true) input.jump = true }
                return@on
            }
            val node = current ?: inNode ?: run {
                // (a warp in the air: the crouch stays as it is till you land, so a warp from where it lands goes without
                // standing up and crouching again in between, and from an eye that has settled)
                if (teleportFrom != null || inFlight.isNotEmpty()) mc.player?.lastSentInput?.shift?.let { input.shift = it }
                return@on
            }
            input.shift = wantsSneak(node) ?: (mc.player?.lastSentInput?.shift ?: input.shift)
            if (mc.player?.let { jumpUncrouched(it, node) } == true) input.shift = false
            input.sprint = false
            // (pressed at the end of a tick, the jump goes with the next one)
            if (jumpWarp?.n === node && jumpAt >= 0 && tick - jumpAt in 0..1 && mc.player?.onGround() == true) input.jump = true
        }
        on<RenderEvent.World> {
            if (!enabled) return@on
            render(ctx)
            turnCamera()
        }
    }

    // ---------------- running

    private fun wantsSneak(n: RsaNode): Boolean? = when (n.type) {
        RsaType.AOTV -> false; RsaType.USE -> n.sneak
        // (a crouch warp stands up first, then crouches)
        RsaType.ETHERWARP -> crouchWarp?.takeIf { it.n === n }?.let { !it.standing } ?: true
        RsaType.LOOK, RsaType.WAIT, RsaType.WAIT_BAT -> null // leaves the crouch as it is for what comes next
        else -> true
    }

    private fun onTick() {
        tick++
        why = "idle"
        if (tick % 10 == 0) recordMarkers()
        tickRoute()
        account()
        if (runStart >= 0 || current != null || navHops != null || navSearching || inFlight.isNotEmpty() || teleportFrom != null)
            routingUntil = System.currentTimeMillis() + 500
    }

    /** Until when a route counts as under way (half a second past its last step, for a warp's teleport still to come). */
    private var routingUntil = 0L
    /**
     * A route is under way: its rings running, going to a start ring, or a warp's teleport to come. Zero ping cameras sit
     * it out meanwhile, as the route takes its warps' teleports itself and they'd never hear they landed.
     */
    val routing get() = enabled && System.currentTimeMillis() < routingUntil

    private fun tickRoute() {
        val player = mc.player ?: return
        if (!enabled || editMode || mc.gui.screen() != null || Recorders.busy) {
            why = if (mc.gui.screen() != null) "screen open" else if (Recorders.busy) "recorder busy" else "off"
            if (mc.gui.screen() == null) dropSecret()
            releaseAttack(); return
        }
        val list = roomNodes()
        if (list.isEmpty()) { why = "no route here"; inNode = null; realNode = null; dropSecret(); return }
        crouched = if (player.pose == Pose.CROUCHING && player.lastSentInput.shift) crouched + 1 else 0
        // (the eye as the camera has it: half the way to the crouched or standing height each tick)
        animEye += ((if (player.lastSentInput.shift) RsaEther.SNEAK_EYE_HEIGHT else RsaEther.STAND_EYE_HEIGHT) - animEye) * 0.5
        inFlight.firstOrNull()?.let { if (tick - it.sent > 20) zeroPingFailed("no answer from the server") }
        // zero ping: while warps are in the air the route is where they land
        val pos = here()
        val chaining = inFlight.isNotEmpty()

        // after a warp, wait for it to land before looking at rings again (the camera already turns for the next ring)
        teleportFrom?.let { from ->
            val dist = pos.distanceTo(from)
            val arrived = teleported || dist > 1.5
            if (arrived || --teleportWait < 0) {
                // the server can answer a warp it won't do by putting you back where you were: that's a warp that went nowhere
                val moved = dist > 0.5
                teleportFrom = null; landedTick = tick; landedMs = System.currentTimeMillis()
                trace(if (moved) "landed at ${fmt(pos)}" else if (arrived) "warp put you back where you were" else "warp didn't move you")
                // a warp of a way to a ring or a secret that didn't go: the rest of that way starts from where it would have
                // landed, so it's dropped (the next try plans one from where you really are)
                if (!moved && (navHops != null)) {
                    trace("${if (navSpot != null) "go to secret" else "go to start"}: a warp of the way didn't go; dropping the way")
                    navHops = null; navRing = null; navSpot = null
                }
                warpGoal?.let { (ring, goal) ->
                    warpGoal = null
                    // a warp that went nowhere runs again now; a short one is judged once you've settled onto something
                    if (!moved) offRoute(ring, goal, false, list, pos) else { pendingOffRoute = ring to goal; pendingOffRouteAt = tick + 2 }
                }
            }
            else { why = "warp in flight"; return }
        }
        pendingOffRoute?.let { (ring, goal) ->
            if (current != null || list.any { it.inNode(pos) && !it.triggered }) pendingOffRoute = null
            else if (tick >= pendingOffRouteAt) { pendingOffRoute = null; offRoute(ring, goal, true, list, pos) }
        }

        list.forEach { it.update(pos, tick) }
        // (a ring that already ran this run doesn't run again: once round the room, never a second lap; a warp that
        // didn't go, a lever's or a bat's return take theirs out of ranThisRun to have it run again)
        realNode = pick(list.filter { it.inNode(pos) && !it.triggered && it !in ranThisRun })

        // a step: toward a secret, back onto the ring after it, or within a ring to line its warp up
        stepTarget?.let { q -> if (tickStep(player, q)) return }
        // up a jump to click a secret: nothing else until it's clicked or you're back down (you may be over no ring)
        jumpClick?.let { jc -> if (jc.at >= 0 && current == null) { if (secretTarget == jc.secret) { grabSecret(lastGrabDig, lastGrabCheap); return } else jumpClick = null } }
        current?.let { node ->
            // left the ring (and not mining down through it): the action no longer applies
            if (!node.inNode(pos) && node.type != RsaType.BREAK && !fallingThrough(node, pos) && !drifted(node, pos, player) && !jumpingIn(node, pos)) { stopAction("left ${name(node)}"); return }
            runNode(node)
            return
        }
        // going to a start ring: nothing else runs on the way (another ring would start the route part-way)
        if (navHops != null || navSearching) { tickNav(player, pos); return }

        val next = pick(list.filter { it.inNode(pos) && !it.triggered && it !in ranThisRun })
        // a route starts only in one of its green start rings (its first ring if it has none), and only while the start
        // key is held; once going it runs on by itself. (Another ring on the same spot may go first: Locked Away's start is
        // a use ring under a boom ring)
        if (next != null && runStart < 0) {
            val starts = list.filter { it.start }.ifEmpty { list.take(1) }
            if (starts.none { it.inNode(pos) }) { why = "not a start ring"; return }
            if (!holdKey.isDown() && !debugStartHeld) { why = "hold the start key"; return }
        }
        if (next == null) {
            // what was left at the ring you came from gets another look from where you are now
            if (inNode != null) skippedHere.clear()
            inNode = null
            alignedRing = null; alignRing = null; aligner = null
            // the route's last warp often lands where no ring is: RSA's aura still takes a secret there, so while a run is on,
            // whatever is already in reach (no digging) gets clicked; walk away and it lets go
            if (runStart >= 0 && !ashfall && !chaining && player.onGround()) {
                // (a practice server shows a hidden secret a tick after a landing: on Hypixel there are none, this never waits)
                if (revealPending(player)) { why = "secret: may show (just landed)"; return }
                lastGrabDig = false; lastGrabCheap = (secretsLeft() ?: 0) > 0
                grabSecret(dig = false, cheap = lastGrabCheap)
                if (secretTarget != null) return
                if (continueDetour(pos)) return
            }
            // a step toward a secret took you off the ring that was waiting on it: back onto that ring, so the route goes on
            steppedOff?.let { r ->
                // (once you're down: Spikes' step up a slab had you in the air for a tick, and the way back was dropped)
                if (!player.onGround()) { why = "landing"; return }
                steppedOff = null
                val back = Vec3(r.realPos.x, pos.y, r.realPos.z)
                if (!r.inNode(pos) && player.onGround() && abs(pos.y - r.realPos.y) < 0.6 && kotlin.math.hypot(pos.x - r.realPos.x, pos.z - r.realPos.z) < 2.6)
                    stepSide(pos, back)?.let { side -> trace("stepping back onto ${name(r)}"); beginStep(back, side, RING_STEP_SLACK); return }
            }
            dropSecret()
            if (dropThroughHole(player, pos)) return
            // the end of one part of the route with secrets still to get: on to the start ring of a part not run yet
            // (the counter lags a click by a few ticks: none for a moment before deciding there's still something to get)
            if (runStart >= 0 && !chaining && player.onGround() && stepTarget == null && tick - runLastAction > 8 && tick - clickedAt > 12 && (secretsLeft() ?: 0) > 0) {
                // a lever pulled: a locked chest it opened is gone back to first, before any more of the route
                if (backups && leverAt >= 0 && goToSecret(pos) { it.contains("locked", true) }) return
                nextPart(pos)?.let { s ->
                    partsTried += s
                    trace("this part is done; on to ${name(s)}, the start of a part not run yet")
                    goToStart(s)
                    return
                }
                // a bat ring no bat came near, with one still flying about there: back to it (it wanders back), twice at most
                if (backups) batMissed?.let { r ->
                    batMissed = null
                    val bats = mc.level!!.getEntitiesOfClass(Bat::class.java, AABB(r.realPos, r.realPos).inflate(24.0)).filter { it.isAlive }
                    if (batReturns.merge(r, 1, Int::plus)!! <= 2 && bats.isNotEmpty()) {
                        // (first to where it is now: a spot it's within a swing of)
                        if (batReturns[r] == 1 && chaseBat(r, bats.minBy { it.distanceToSqr(player) })) return
                        // (one at the bottom of a hole a break ring above it opened is gone back to by that ring: nothing
                        // warps you into a shaft, you drop in again)
                        val via = nodes.firstOrNull { it.type == RsaType.BREAK && it.realPos.y - r.realPos.y > 1.5 &&
                            kotlin.math.hypot(it.realPos.x - r.realPos.x, it.realPos.z - r.realPos.z) < 1.6 }
                        ranThisRun -= r; partsTried -= r
                        via?.let { ranThisRun -= it; partsTried -= it }
                        trace("a bat is still about: back to ${name(r)} for it${via?.let { " (by ${name(it)}, the hole above it)" } ?: ""}")
                        goToStart(via ?: r)
                        return
                    }
                }
                // no part of the route left: to each secret it left, by the pathfinder
                if (backups && goToSecret(pos)) return
            }
            if (player.onGround()) fallAiming = false
            val falling = !player.onGround() && fallAim(list, pos)
            why = if (pendingOffRoute != null) "landing" else if (falling) "falling" else "not in a ring"
            return
        }
        // zero ping goes on only with a plain warp; anything that needs the crosshair where you really are waits for the landing
        if (chaining && !chainable(next, pos)) { why = "warp in flight"; preAimNext(next, pos); return }
        // a green start ring, before its route begins: step exactly onto its middle first (the room recorder's start aligner)
        if (alignStart && next.start && runStart < 0 && !chaining && alignedRing !== next && aligning(player, next)) return
        if (inNode !== next) { inNode = next; next.awaits?.onEnter(); awaitSince = tick; skippedHere.clear() }
        // a ring that waits for secrets digs through to them; on RSA routes every other ring still clicks whatever is
        // already in reach on the way (RSA's secret aura), on Ashfall routes only their waitsecret rings grab
        val waits = next.awaits?.let { it.secrets > it.collected } == true
        // (while a warp is still in the air you aren't here yet: nothing to grab, and zero ping only goes on when
        // there's nothing in reach of the landing anyway)
        // (a bat ring goes first, before anything else here: bats fly off while you're busy, secrets don't; Water's was 9
        // away on landing and 12 once a step for a lever was done, and it can spawn the very tick you land, after this)
        val batFirst = next.type == RsaType.BAT && !waits && secretTarget == null && stepTarget == null
        if (!chaining && (waits || !ashfall) && !batFirst) {
            if (revealPending(player)) { why = "secret: may show (just landed)"; return }
            lastGrabDig = waits; lastGrabCheap = !waits && !ashfall && (secretsLeft() ?: 0) > 0
            grabSecret(dig = waits, cheap = lastGrabCheap)
            if (current != null) return // a detour to a ring nearer a hidden secret has started
            if (secretTarget != null || stepTarget != null) { awaitSince = tick; return }
        } else dropSecret()
        if (continueDetour(pos)) return
        if (next.shouldAwait()) {
            val a = next.awaits
            // nothing that could still count here (no secret in reach, no item to pick up, no bat about): RSA's aura
            // reaches further than you can, so don't stand here waiting for it. Something pending gets a second.
            val pending = secretMightCount()
            // (an item the ring waits on, lying a step or two off and out of pickup range: walked onto, it's picked up.
            // Overgrown Chains' shows up a diagonal block from where you drop into its hole)
            if (a != null && a.secrets > a.collected && stepTarget == null && player.onGround() && stepToItem(player)) { why = "secret: step"; return }
            if (a != null && a.secrets > a.collected && secretsLeft() == 0) { trace("await secrets skipped at ${name(next)}: the room has given all its secrets"); a.collected = a.secrets }
            // (an item you land on is picked up a tick or two after the landing: give that a moment)
            if (a != null && a.secrets > a.collected && (tick - awaitSince > 20 || (tick - landedTick >= 2 && System.currentTimeMillis() - landedMs >= 250 && tick - clickedAt > 4 && !pending))) {
                trace("await secrets skipped at ${name(next)} (${a.collected}/${a.secrets}) after ${tick - awaitSince} ticks: ${if (pending) "nothing counted" else "nothing in reach"}")
                a.collected = a.secrets
            }
            // the wall in the way should be gone within a second or two of the boom
            if (a != null && a.ewRaytrace && !a.raytraceGaveUp && (a.secrets <= a.collected) && tick - awaitSince > 40) {
                trace("line still blocked at ${name(next)}; warping anyway")
                a.raytraceGaveUp = true
            }
            if (next.shouldAwait()) {
                why = when { a == null -> "await"; a.secrets > a.collected -> "await secrets"; a.click && !a.clicked -> "await click"; else -> "await line clear" }
                // keep turning for what this ring does once the wait is over
                if (secretTarget == null && next.type != RsaType.BREAK && next.type != RsaType.WAIT && next.type != RsaType.WAIT_BAT) angles(next)?.let { aim = it }
                return
            }
        }
        barBlock = null
        // a boom of the route that never ran where this ring's warp goes (one on a slab an AOTV lands you past, say, so you came
        // another way): done from here first, on the face it was meant for, if that's in your reach
        if (next.type == RsaType.ETHERWARP && missedBoomFor(next, player)) return
        startNode(next)
        runNode(next)
    }

    /**
     * The rings a run from [start] goes through, a spot at a time: the rings where it starts, then each warp followed (from
     * the eye the route was made with) to the rings where it lands, until one doesn't land in a ring.
     */
    private fun partFrom(start: RsaNode): List<List<RsaNode>> {
        val seen = HashSet<RsaNode>()
        val spots = ArrayList<List<RsaNode>>()
        var at = start.realPos
        repeat(80) {
            val here = nodes.filter { it.inNode(at) && it !in seen }
            if (here.isEmpty()) return spots
            seen += here; spots += here
            val warp = here.firstOrNull { it.type == RsaType.ETHERWARP && it.realTarget != null } ?: return spots
            val b = routeBlock(warp, warp.realPos.add(0.0, 1.54, 0.0)) ?: return spots
            at = Vec3(b.x + 0.5, b.y + 1.0, b.z + 0.5)
        }
        return spots
    }

    /**
     * The start ring of a part of the route not run yet that has the most still to do (rings that wait for secrets first);
     * when no start ring leads anywhere new, the first ring (in the route's own order) not run yet that leads on (RSA
     * leaves getting there to you).
     */
    private fun nextPart(pos: Vec3): RsaNode? {
        // (what's left of a part: its rings not run yet, up to the first spot where all of them already ran, as the route
        // now stops there; Spikes' #12 leads straight into #2-#9 done before, so it has nothing but itself left)
        fun rest(st: RsaNode) = partFrom(st).takeWhile { spot -> spot.any { it !in ranThisRun } }.flatten().filter { it !in ranThisRun }
        // (one right beside you counts too, it's stepped onto: Pirate's #17, a block off, waited until the cleanup had
        // taken you elsewhere)
        val open = roomNodes().filter { it !in ranThisRun && it !in partsTried && !it.inNode(pos) }
        // (the secrets still to get, marked or in the saved list: a part that goes by more of them first; Cathedral from
        // #14 went round #18's part, by none of them, before #20's, by all five)
        val left = secretSpots(pos, 64.0).filter { (b, label) -> b !in clickedSecrets && !label.contains("Bat", true) &&
            pickedItems.none { it.distanceTo(Vec3.atCenterOf(b)) < 3.0 } }.map { Vec3.atCenterOf(it.first) }
        fun goesBy(r: List<RsaNode>) = left.count { s -> r.any { it.realPos.distanceTo(s) < 7.0 } }
        val start = open.filter { it.start }.map { it to rest(it) }.filter { (_, r) -> r.isNotEmpty() }
            .maxWithOrNull(compareBy<Pair<RsaNode, List<RsaNode>>>({ (_, r) -> goesBy(r) }, { (_, r) -> r.count { it.awaits?.let { a -> a.secrets > 0 } == true } }, { (_, r) -> r.size }))
        // (a ring that isn't a start ring but leads on: the first in the route's own order, or one that goes by more of
        // what's left than any start ring does)
        val leads = open.filter { !it.start && it.type == RsaType.ETHERWARP }.map { it to rest(it) }.filter { (_, r) -> r.size > 1 }
        val lead = leads.maxByOrNull { (_, r) -> goesBy(r) }?.takeIf { (_, r) -> start == null || goesBy(r) > goesBy(start.second) }
        return lead?.first ?: start?.first ?: leads.firstOrNull()?.first
    }

    /**
     * Etherwarps to the nearest green start ring of the room you're in: the interactive map's pathfinder finds the way,
     * and each warp of it goes like any ring's (natural turn, the look on the server before the use).
     */
    fun goToStart(to: RsaNode? = null) {
        val p = mc.player ?: return
        if (navSearching) return
        // (a route without start rings begins at its first ring)
        val ring = to ?: roomNodes().filter { it.start }.ifEmpty { roomNodes().take(1) }.minByOrNull { it.realPos.distanceToSqr(p.position()) }
            ?: return modMessage("RSA Routes: no route in this room.")
        if (ring.inNode(p.position())) return
        // (right beside you on the same floor: a step onto it, no warps)
        val pos = p.position()
        val onto = Vec3(ring.realPos.x, pos.y, ring.realPos.z)
        if (p.onGround() && abs(pos.y - ring.realPos.y) < 0.6 && kotlin.math.hypot(pos.x - ring.realPos.x, pos.z - ring.realPos.z) < 1.8)
            stepSide(pos, onto)?.let { side -> trace("go to start: stepping onto ${name(ring)}"); beginStep(onto, side, RING_STEP_SLACK); return }
        val goal = BlockPos.containing(ring.realPos.x, ring.realPos.y - 0.2, ring.realPos.z)
        // (a ring standing on something you can't etherwarp onto is reached by a block beside it that you can)
        val goals = if (goal.etherwarpable) listOf(goal) else net.minecraft.core.Direction.Plane.HORIZONTAL.map { goal.relative(it) }.filter { it.etherwarpable }
        val from = p.position()
        navSearching = true
        trace("go to start: looking for a way to ${name(ring)} at ${fmt(ring.realPos)}")
        Thread({
            val config = quoi.api.pathfinding.PathConfig(feedback = false)
            val found = goals.asSequence()
                .mapNotNull { g -> runCatching { quoi.api.pathfinding.impl.EtherwarpPathfinder.findPath(from, g, config) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { g to it } }
                .firstOrNull()
            mc.execute {
                navSearching = false
                val (end, path) = found ?: run { trace("go to start: no way to ${name(ring)} found"); modMessage("RSA Routes: couldn't find a way to the start ring."); return@execute }
                if (end != goal) trace("go to start: ${name(ring)} by the block beside it")
                // each node is where you stand and the look that warps you on from there; the last one lands on the ring
                navHops = ArrayDeque(path.indices.map { k -> (if (k + 1 < path.size) path[k + 1].pos else end) to (path[k].yaw to path[k].pitch) })
                navRing = ring
                trace("go to start: ${path.size} warp(s) to ${name(ring)}")
            }
        }, "rsa-route-start").apply { isDaemon = true }.start()
    }

    /**
     * After the route's last part, with the room still counting secrets: the nearest marked one left (not clicked, not a
     * bat) is gone to the way a start ring is, by the pathfinder's etherwarps, to a spot that has it in reach and in view
     * (for an item, the floor it lies on), and the grab off the rings takes it there. Once per secret; false if there's
     * none to go to.
     */
    private fun goToSecret(pos: Vec3, only: (String) -> Boolean = { true }): Boolean {
        if (navSearching) return true
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        // (a lever the route couldn't pull goes first: it may open the way to the others; one already pulled, by someone
        // else say, is left as it is)
        val levers = leversSeen.filter { b -> level.getBlockState(b).let { it.block == net.minecraft.world.level.block.Blocks.LEVER &&
            !it.getValue(net.minecraft.world.level.block.LeverBlock.POWERED) } && Vec3.atCenterOf(b).distanceTo(pos) <= 48.0 }
            .map { it to "Lever" }
        val left = (secretSpots(pos, 48.0) + levers)
            .filter { (b, label) -> b !in clickedSecrets && b !in cleanupTried && !label.contains("Bat", true) && only(label) &&
                // (an item is picked up from a little off where it's marked: Pirate's 2.9 away)
                pickedItems.none { it.distanceTo(Vec3.atCenterOf(b)) < 3.0 } }
            .sortedWith(compareBy({ (_, label) -> label != "Lever" }, { (b, _) -> Vec3.atCenterOf(b).distanceTo(pos) }))
        for ((secret, label) in left) {
            // (three spots at most for one secret: a hidden one may show from the next spot when it didn't from this one)
            val usedSpots = cleanupSpotsUsed.getOrPut(secret) { mutableSetOf() }
            if (usedSpots.size >= 2) cleanupTried += secret
            val item = label.contains("Item", true)
            val spots = cleanupSpots(secret, item, pos).filter { it !in usedSpots }
            if (item || spots.isEmpty()) cleanupTried += secret
            if (spots.isEmpty()) {
                val stands = BlockPos.betweenClosed(secret.offset(-4, -6, -4), secret.offset(4, 2, 4)).count { it.etherwarpable }
                trace("go to secret: nowhere to take ${secret.toShortString()} from (${level.getBlockState(secret).block.name.string} there; $stands blocks to land on near it, none with it in reach and view)")
                continue
            }
            navSearching = true
            trace("go to secret: the route is done with secrets left; looking for a way to ${if (item) "the item at" else "a spot by"} ${secret.toShortString()} (${spots.size} spots)")
            val from = p.position()
            Thread({
                val config = quoi.api.pathfinding.PathConfig(feedback = false)
                // (the nearest spots first, two and a half seconds of looking at most)
                val until = System.currentTimeMillis() + 2500
                val found = spots.take(10).asSequence().takeWhile { System.currentTimeMillis() < until }
                    .mapNotNull { g -> runCatching { quoi.api.pathfinding.impl.EtherwarpPathfinder.findPath(from, g, config) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { g to it } }
                    .firstOrNull()
                mc.execute {
                    navSearching = false
                    val (end, path) = found ?: run { cleanupTried += secret; trace("go to secret: no way to ${secret.toShortString()} found"); return@execute }
                    usedSpots += end
                    navHops = ArrayDeque(path.indices.map { k -> (if (k + 1 < path.size) path[k + 1].pos else end) to (path[k].yaw to path[k].pitch) })
                    navRing = null; navSpot = end; navSecret = secret
                    if (label == "Lever") cleanupLever = secret
                    trace("go to secret: ${path.size} warp(s) to ${end.toShortString()} for ${secret.toShortString()}")
                }
            }, "rsa-route-secret").apply { isDaemon = true }.start()
            return true
        }
        return false
    }

    /**
     * A bat [ring]'s wait never got near (Quartz Knight's flies about a cave 13-17 blocks from the hole): the pathfinder's
     * way to a block to stand on within 7 of where it is now, and a swing there like a bat ring's (the practice server's
     * Hyperion gets one 10 away). False if there's nowhere near it to stand; a way not found puts [ring] back to be
     * gone back to instead.
     */
    private fun chaseBat(ring: RsaNode, bat: Bat): Boolean {
        if (navSearching) return true
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        fun open(b: BlockPos) = level.getBlockState(b).getCollisionShape(level, b).isEmpty
        fun feet(b: BlockPos) = Vec3(b.x + 0.5, b.y + 1.0, b.z + 0.5)
        val spots = BlockPos.betweenClosed(bat.blockPosition().offset(-6, -8, -6), bat.blockPosition().offset(6, 3, 6)).map { it.immutable() }
            .filter { it.etherwarpable && open(it.above()) && open(it.above(2)) && feet(it).add(0.0, 1.0, 0.0).distanceTo(bat.position()) < 7.0 &&
                nodes.none { n -> n.inNode(feet(it)) } }
            .sortedBy { feet(it).distanceTo(bat.position()) }
        if (spots.isEmpty()) { trace("bat: nowhere to stand near it at ${fmt(bat.position())}"); return false }
        navSearching = true
        trace("bat: going after it at ${fmt(bat.position())} (${spots.size} spots within 7 of it)")
        val from = p.position()
        Thread({
            val config = quoi.api.pathfinding.PathConfig(feedback = false)
            val until = System.currentTimeMillis() + 2500
            val found = spots.take(10).asSequence().takeWhile { System.currentTimeMillis() < until }
                .mapNotNull { g -> runCatching { quoi.api.pathfinding.impl.EtherwarpPathfinder.findPath(from, g, config) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { g to it } }
                .firstOrNull()
            mc.execute {
                navSearching = false
                val (end, path) = found ?: run { trace("bat: no way to it found"); batMissed = ring; return@execute }
                navHops = ArrayDeque(path.indices.map { k -> (if (k + 1 < path.size) path[k + 1].pos else end) to (path[k].yaw to path[k].pitch) })
                navRing = null; navSpot = end; navSecret = null; batChaseFor = ring
                trace("bat: ${path.size} warp(s) to ${end.toShortString()}")
            }
        }, "rsa-route-bat").apply { isDaemon = true }.start()
        return true
    }

    /**
     * Blocks to land on, nearest [pos] first, standing on which [secret] is in reach (4.2, a little inside yours) and in view,
     * off the route's rings (one would start up again); for an item, the floor under it.
     */
    private fun cleanupSpots(secret: BlockPos, item: Boolean, pos: Vec3): List<BlockPos> {
        val level = mc.level ?: return emptyList()
        val p = mc.player ?: return emptyList()
        if (item) return listOf(secret.below(), secret.below(2)).filter { it.etherwarpable }.take(1)
        val goal = shapeCentre(secret)
        fun sees(e: Vec3) = level.clip(net.minecraft.world.level.ClipContext(e, goal, net.minecraft.world.level.ClipContext.Block.OUTLINE,
            net.minecraft.world.level.ClipContext.Fluid.NONE, p)).let { it.type != HitResult.Type.BLOCK || it.blockPos == secret }
        // (one not shown yet shows once you land where it's seen from, and you land crouched: seen from that eye too)
        val hidden = hiddenSecret(secret)
        // (truly open over it: a carpet or a slab counts as room for an etherwarp, but you land on top of it)
        fun open(b: BlockPos) = level.getBlockState(b).getCollisionShape(level, b).isEmpty
        // (or in reach and view from up a jump there, with room over your head: the jump click takes it then; one already
        // showing only, a hidden one shows from where you land)
        val dims = p.getDimensions(net.minecraft.world.entity.Pose.STANDING)
        fun fromJump(feet: Vec3) = !hidden && JUMP_RISES.take(5).any { rise ->
            val je = feet.add(0.0, RsaEther.STAND_EYE_HEIGHT + rise, 0.0)
            faceDistance(secret, je) <= 4.2 && level.noCollision(p, dims.makeBoundingBox(feet).move(0.0, rise, 0.0)) && sees(je)
        }
        val (ground, jump) = BlockPos.betweenClosed(secret.offset(-4, -6, -4), secret.offset(4, 2, 4)).map { it.immutable() }
            .filter { it.etherwarpable && open(it.above()) && open(it.above(2)) }
            .map { it to Vec3(it.x + 0.5, it.y + 1.0, it.z + 0.5) }
            .filter { (_, feet) -> nodes.none { n -> n.inNode(feet) } }
            .partition { (_, feet) ->
                val se = feet.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)
                faceDistance(secret, se) <= 4.2 && sees(se) && (!hidden || sees(feet.add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)))
            }
        // (from the ground first)
        return ground.sortedBy { (_, feet) -> feet.distanceTo(pos) }.map { it.first } +
            jump.filter { (_, feet) -> fromJump(feet) }.sortedBy { (_, feet) -> feet.distanceTo(pos) }.map { it.first }
    }

    /** The next warp of the way to a start ring, once you've landed from the last one. */
    private fun tickNav(player: net.minecraft.client.player.LocalPlayer, pos: Vec3) {
        if (navSearching) { why = "go to start: finding a way"; return }
        val hops = navHops ?: return
        val ring = navRing
        val spot = navSpot
        val over = ring == null && spot == null || ring?.inNode(pos) == true || hops.isEmpty()
        // (done once you're down: the step onto a ring you landed beside needs the ground under you, and the landing
        // tick has you 0.05 up; Cathedral's #56 was left a block off for good)
        if (over && !player.onGround() && !player.onClimbable()) { why = "go to start: landing"; return }
        if (over) {
            trace(when {
                spot != null -> "go to secret: ended on ${BlockPos.containing(pos.x, pos.y - 0.2, pos.z).toShortString()} (meant for ${spot.toShortString()})"
                ring != null && ring.inNode(pos) -> "go to start: on ${name(ring)}"
                else -> "go to start: ended ${ring?.let { "%.1f".format(pos.distanceTo(it.realPos)) }} from ${ring?.let(::name)}"
            })
            navHops = null; navRing = null; navSpot = null
            // (a secret given up on where it was out of reach gets its look again from here; the one the way was for first)
            if (spot != null) { skippedHere.clear(); stepGoal = navSecret }
            navSecret = null
            // (gone after a bat: the swing, as a bat ring's)
            if (batChaseFor != null && spot != null) {
                val swing = RsaNode(RsaType.BAT, pos, radius = 1.5f, yaw = 0f, pitch = 90f).also { it.realPos = pos }
                startNode(swing); runNode(swing)
                return
            }
            // landed beside it (its own block couldn't be warped onto): a step onto it
            val onto = ring?.let { Vec3(it.realPos.x, pos.y, it.realPos.z) }
            val side = if (ring != null && onto != null && !ring.inNode(pos) && player.onGround() && abs(pos.y - ring.realPos.y) < 0.6 && kotlin.math.hypot(pos.x - ring.realPos.x, pos.z - ring.realPos.z) < 1.8) stepSide(pos, onto) else null
            if (side != null) {
                trace("go to start: stepping onto ${ring?.let(::name)}")
                beginStep(onto!!, side, RING_STEP_SLACK)
            }
            return
        }
        if (!player.onGround()) { why = "go to start: landing"; return }
        val (block, look) = hops.removeFirst()
        val eye = pos.add(0.0, RsaEther.warpEye, 0.0)
        // a point of the block our own warp model lands on; else the pathfinder's look, for that block (the warp's own
        // search nudges it, or jumps, or steps within, till it lands there)
        val point = aimOnto(block, eye)
        val hop = if (point != null) RsaNode(RsaType.ETHERWARP, pos, radius = 1.5f, localTarget = point).also { it.realPos = pos; it.realTarget = point }
            else Vec3.atCenterOf(block).let { c -> RsaNode(RsaType.ETHERWARP, pos, radius = 1.5f, localTarget = c, fixedPitch = look.second).also { it.realPos = pos; it.realTarget = c; it.realYaw = look.first } }
        startNode(hop); runNode(hop)
    }

    /** Lines you up on [ring]'s middle with the room recorder's start aligner; true while still doing it. */
    private fun aligning(p: net.minecraft.client.player.LocalPlayer, ring: RsaNode): Boolean {
        val off = kotlin.math.hypot(p.x - ring.realPos.x, p.z - ring.realPos.z)
        if (alignRing !== ring) {
            alignRing = ring; aligner = quoi.module.impl.dungeon.recorder.TwoAngleAligner(); alignTicks = 0
            trace("align: onto ${name(ring)} (${"%.3f".format(off)} off)")
        }
        val still = p.onGround() && p.deltaMovement.horizontalDistanceSqr() < 1e-6
        // (its last key press done, on the middle already and the rest of the slide ends there too: the route begins now)
        val v = p.deltaMovement
        val slide = quoi.module.impl.dungeon.autop3.MovementPredictor.getDisplacementVector(net.minecraft.world.phys.Vec2(v.x.toFloat(), v.z.toFloat()))
        val restOff = kotlin.math.hypot(p.x + slide.x - ring.realPos.x, p.z + slide.y - ring.realPos.z)
        if (p.onGround() && aligner!!.sliding && restOff < 0.02 && off < 0.02 && !still) {
            trace("align: on ${name(ring)} (${"%.3f".format(restOff)} off where it stops, after $alignTicks ticks)")
            alignedRing = ring; alignRing = null; aligner = null
            return false
        }
        if (still && (off < 0.02 || aligner!!.finished) || ++alignTicks > 40) {
            trace("align: ${if (off < 0.02) "on" else "stopped"} ${name(ring)} (${"%.3f".format(off)} off after $alignTicks ticks)")
            alignedRing = ring; alignRing = null; aligner = null
            return false
        }
        why = "align on start"
        return true
    }

    /**
     * A spot within a step of where you stand from which [secret] is in reach (in view, or behind blocks the breaker takes;
     * RSA's aura takes it from a little further than you can): crouch-step there with the room recorder's aligner and take
     * it like any other. The ring's warp is aimed from wherever you then stand. Once per secret. False if there's no such spot.
     */
    /** Room for you at [q] (your width at feet and head height) with a floor under you. */
    private fun standable(q: Vec3): Boolean {
        val level = mc.level ?: return false
        fun open(x: Double, y: Double, z: Double) = BlockPos.containing(x, y, z).let { level.getBlockState(it).getCollisionShape(level, it).isEmpty }
        return listOf(-0.25, 0.25).all { dx -> listOf(-0.25, 0.25).all { dz -> open(q.x + dx, q.y + 0.1, q.z + dz) && open(q.x + dx, q.y + 1.5, q.z + dz) } } &&
            !open(q.x, q.y - 0.1, q.z)
    }

    /** A straight crouched step from [from] to [q] goes through open space on the same floor. */
    private fun walkable(from: Vec3, q: Vec3) = (1..10).all { standable(from.lerp(q, it / 10.0)) }

    /**
     * The aligner steps from [from] to [q] in two legs, and at dungeon speed each is a real walk well off the straight line:
     * which order of them has both clear (false: as planned, true: the other way round), or null if neither does.
     */
    private fun stepSide(from: Vec3, q: Vec3): Boolean? {
        val p = mc.player ?: return null
        val dx = q.x - from.x; val dz = q.z - from.z
        val dist = kotlin.math.hypot(dx, dz)
        val walk = quoi.module.impl.dungeon.autop3.MovementPredictor.getDisplacementFromInput(p.speed * 10.0, false)
        val sneak = quoi.module.impl.dungeon.autop3.MovementPredictor.getDisplacementFromInput(p.speed * 10.0, true)
        val leg = if (dist <= 2 * sneak) sneak else walk
        val yaws = quoi.module.impl.dungeon.recorder.TwoAnglePlan.angles(dx, dz, leg)
        // (too far for one pair: the aligner walks straight at it first)
        if (yaws.size < 2) return if (walkable(from, q)) false else null
        fun clear(first: Float): Boolean {
            val y = Math.toRadians(first.toDouble())
            val corner = from.add(-kotlin.math.sin(y) * leg, 0.0, kotlin.math.cos(y) * leg)
            return walkable(from, corner) && walkable(corner, q)
        }
        // (a short step that bows into a wall only slides along it: straight is enough there)
        return when { clear(yaws[0]) -> false; clear(yaws[1]) -> true; dist < 0.6 && walkable(from, q) -> false; else -> null }
    }

    /** A step to [q] with the aligner, its legs in the order that's clear. */
    /** A step to [q]: over once you'll stop within [slack] of it (a ring's middle needn't be hit exactly: you're in it). */
    private fun beginStep(q: Vec3, flip: Boolean, slack: Double = 0.03) {
        stepTarget = q; stepAligner = quoi.module.impl.dungeon.recorder.TwoAngleAligner(flip); stepTicks = 0; stepDropFrom = null; stepSlack = slack
    }

    /**
     * A spot inside [n]'s ring (its own spot is no good: from there no look lands on [target], not even from a jump) from
     * which a steady look does land: the spot, and that look. The nearest first.
     */
    private fun spotInRing(n: RsaNode, target: BlockPos, base: Pair<Float, Float>): Pair<Vec3, Pair<Float, Float>>? {
        val p = mc.player ?: return null
        val here = p.position()
        val r = minOf(n.radius.toDouble(), 0.5) - 0.05
        fun lands(e: Vec3, yaw: Float, pitch: Float) = pitch in -90f..90f &&
            RsaEther.traverse(e, e.add(lookDir(yaw, pitch).scale(61.0))).let { (b, fits) -> b == target && fits }
        val m = 0.05f
        fun steady(e: Vec3, y: Float, pi: Float) = lands(e, y, pi) && lands(e, y + m, pi) && lands(e, y - m, pi) && lands(e, y, pi + m) && lands(e, y, pi - m)
        val f = listOf(0.15, 0.3, 0.5, 0.7, 0.85)
        val points = f.flatMap { x -> (f + 0.99).flatMap { y -> f.map { z -> Vec3(target.x + x, target.y + y, target.z + z) } } }
        val inside = (-3..3).flatMap { i -> (-3..3).map { j -> Vec3(n.realPos.x + i * 0.15, here.y, n.realPos.z + j * 0.15) } }
            .filter { kotlin.math.hypot(it.x - n.realPos.x, it.z - n.realPos.z) <= r && it.distanceTo(here) > 0.05 }
            .sortedBy { it.distanceTo(here) }
        val reachable = inside.filter { standable(it) && stepSide(here, it) != null }
        ringSearch = "${inside.size} spots in the ring, ${reachable.size} to step to"
        return reachable
            .firstNotNullOfOrNull { q ->
                val e = q.add(0.0, RsaEther.warpEye, 0.0)
                val own = n.realTarget?.let { listOf(RsaEther.angles(it.x - e.x, it.y - e.y, it.z - e.z)) }.orEmpty()
                // (the route's own line, from the spot, as it is when it lands at all: from where you stand it's taken
                // like that too; anything else needs room either side)
                own.firstOrNull { (y, pi) -> lands(e, y, pi) }?.let { q to it }
                    ?: (own + listOf(base) + points.map { RsaEther.angles(it.x - e.x, it.y - e.y, it.z - e.z) })
                        .firstOrNull { (y, pi) -> steady(e, y, pi) }?.let { q to it }
            }
    }

    private fun stepFor(secret: BlockPos): Boolean {
        val p = mc.player ?: return false
        if (secret in stepped) return false
        // (right after a landing you're still 0.05 above the floor: measured from the floor)
        val here = p.position().let { if (!p.onGround() && it.y - Math.floor(it.y) < 0.06) Vec3(it.x, Math.floor(it.y), it.z) else it }
        val level = mc.level ?: return false
        // from there it's in reach: in view already, or behind blocks the breaker takes (they get mined from there)
        fun clickable(e: Vec3) = reachablePoint(secret, e) != null
        fun minable(e: Vec3): Boolean {
            if (faceDistance(secret, e) > 4.3) return false
            val hit = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(secret), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            val b = hit.blockPos
            return hit.type == HitResult.Type.BLOCK && b != secret && b !in minedBars && faceDistance(b, e) <= 4.5 && canInstantMine(level.getBlockState(b))
        }
        val spots = (-10..10).flatMap { i -> (-10..10).map { j -> here.add(i * 0.2, 0.0, j * 0.2) } }
            .filter { it.distanceTo(here) in 0.1..2.01 }
            .sortedBy { it.distanceTo(here) }
            .filter { walkable(here, it) }
        // (one it's still in view from a little either way of: a step stops a hundredth or two off, and from the edge of
        // view that's behind a stair already, Withermancer's chest past #19)
        fun steady(q: Vec3) = listOf(Vec3.ZERO, Vec3(0.04, 0.0, 0.0), Vec3(-0.04, 0.0, 0.0), Vec3(0.0, 0.0, 0.04), Vec3(0.0, 0.0, -0.04))
            .all { d -> clickable(q.add(d).add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)) }
        // (behind blocks: only where the dig from there will find a line through them, the way it's dug once you're there;
        // a stair in front of Withermancer's chest past #19 had none, from the spot a step the other way it's one block)
        fun feetAt(q: Vec3) = listOf(-0.3, 0.3).flatMap { dx -> listOf(-0.3, 0.3).map { dz -> BlockPos.containing(q.x + dx, q.y - 0.5, q.z + dz) } }.toSet()
        val (spot, flip) = (spots.asSequence().filter { steady(it) } + spots.asSequence().filter { clickable(it.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)) } +
            spots.asSequence().filter { q -> q.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0).let { e -> minable(e) && digLineTo(e, secret, feetAt(q), targetReach = GO_NEARER_RANGE) != null } })
            .firstNotNullOfOrNull { q -> stepSide(here, q)?.let { q to it } }
            ?: return false
        stepped += secret
        trace("secret: ${secret.toShortString()} is just out of reach; stepping ${"%.2f".format(spot.distanceTo(here))} toward it")
        beginStep(spot, flip); stepSecret = secret; stepGoal = secret; steppedOff = inNode
        return true
    }

    /**
     * The block (the breaker takes it, in reach) shutting the way to a spot within a step that [secret] would be in reach
     * from: mined, the step can be made. Null if there's no such spot or nothing the breaker could open.
     */
    private fun stepBlocker(secret: BlockPos, e: Vec3): BlockPos? {
        val p = mc.player ?: return null
        val level = mc.level ?: return null
        if (secret in stepped) return null
        val here = p.position().let { if (!p.onGround() && it.y - Math.floor(it.y) < 0.06) Vec3(it.x, Math.floor(it.y), it.z) else it }
        fun solid(b: BlockPos) = !level.getBlockState(b).getCollisionShape(level, b).isEmpty
        // the first solid block (feet or head height, your width) on the straight way from here to [q]
        fun firstInWay(q: Vec3): BlockPos? = (1..12).asSequence().map { here.lerp(q, it / 12.0) }.flatMap { m ->
            listOf(-0.25, 0.25).asSequence().flatMap { dx -> listOf(-0.25, 0.25).asSequence().flatMap { dz -> listOf(0.1, 1.5).asSequence().map { dy -> BlockPos.containing(m.x + dx, m.y + dy, m.z + dz) } } }
        }.firstOrNull(::solid)
        return (-10..10).flatMap { i -> (-10..10).map { j -> here.add(i * 0.2, 0.0, j * 0.2) } }
            .filter { it.distanceTo(here) in 0.3..2.01 && !level.getBlockState(BlockPos.containing(it.x, it.y - 0.1, it.z)).getCollisionShape(level, BlockPos.containing(it.x, it.y - 0.1, it.z)).isEmpty }
            .sortedBy { it.distanceTo(here) }
            .filter { q -> faceDistance(secret, q.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)) <= 4.3 }
            .firstNotNullOfOrNull { q -> firstInWay(q)?.takeIf { b -> b.y >= Math.floor(here.y).toInt() && b !in minedBars && faceDistance(b, e) <= 4.5 && canInstantMine(level.getBlockState(b)) } }
    }

    /**
     * Off the rings right after a break ring: a floor block it opened beside you, with the route going on below it, is the
     * way down (RSA's route has you drop through it). Step onto it with the aligner and fall. True while starting that.
     */
    private fun dropThroughHole(p: net.minecraft.client.player.LocalPlayer, pos: Vec3): Boolean {
        val br = lastBreak ?: return false
        if (!p.onGround() || stepTarget != null || current != null) return false
        val level = mc.level ?: return false
        if (br.realPos.distanceTo(pos) > 1.5) { lastBreak = null; return false }
        val floor = Math.floor(pos.y).toInt() - 1
        val hole = br.realBlocks.filter { b -> b.y == floor && level.getBlockState(b).getCollisionShape(level, b).isEmpty &&
            level.getBlockState(b.below()).getCollisionShape(level, b.below()).isEmpty &&
            kotlin.math.hypot(b.x + 0.5 - pos.x, b.z + 0.5 - pos.z) < 1.6 &&
            nodes.any { it.realPos.y < b.y - 1 && kotlin.math.hypot(it.realPos.x - (b.x + 0.5), it.realPos.z - (b.z + 0.5)) < 4 } }
            .minByOrNull { kotlin.math.hypot(it.x + 0.5 - pos.x, it.z + 0.5 - pos.z) } ?: return false
        lastBreak = null
        trace("dropping through the hole ${name(br)} opened at ${hole.toShortString()}")
        stepTarget = Vec3(hole.x + 0.5, pos.y, hole.z + 0.5); stepAligner = quoi.module.impl.dungeon.recorder.TwoAngleAligner(); stepTicks = 0
        stepDropFrom = pos.y
        return true
    }

    /** A step under way: true until you're there (or it's stopped trying). */
    private fun tickStep(p: net.minecraft.client.player.LocalPlayer, q: Vec3): Boolean {
        val off = kotlin.math.hypot(p.x - q.x, p.z - q.z)
        // (a drop is over once you're down in a ring: no centring under the hole first)
        if (stepDropFrom?.let { from -> p.onGround() && p.y < from - 0.9 } == true && nodes.any { it.inNode(p.position()) }) {
            trace("step: dropped into ${name(nodes.first { it.inNode(p.position()) })} after $stepTicks ticks")
            stepTarget = null; stepAligner = null; stepDropFrom = null; stepSecret = null; stepReplans = 0
            // (a landing like a warp's: an item picked up on the way down counts a moment later; Overgrown Chains' did
            // after its ring's wait had already given up on it)
            landedTick = tick; landedMs = System.currentTimeMillis()
            return false
        }
        val still = p.onGround() && p.deltaMovement.horizontalDistanceSqr() < 1e-6
        // a step for a secret is over once it's in reach (no need to stand still for the click)
        val reached = stepSecret?.let { s -> p.onGround() && reachablePoint(s, p.position().add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)) != null } == true
        // the aligner's last key press done, you're there already and you'll slide to a stop there too: over now, the rest
        // of the slide isn't waited out. (Not before you're there: what comes next is judged from where you stand, and a
        // step for a secret that ended a tick in had Locked Away's chest out of reach and Buttons' lever out of view)
        val v = p.deltaMovement
        val slide = quoi.module.impl.dungeon.autop3.MovementPredictor.getDisplacementVector(net.minecraft.world.phys.Vec2(v.x.toFloat(), v.z.toFloat()))
        val restOff = kotlin.math.hypot(p.x + slide.x - q.x, p.z + slide.y - q.z)
        // (a step for a secret ends once it's in reach, or you've stopped: there a hair short isn't the same, Lava Ravine's
        // chest was out of view from it and left)
        if (stepSecret == null && p.onGround() && stepAligner?.sliding == true && restOff < stepSlack && off < stepSlack) {
            trace("step: there (${"%.3f".format(restOff)} off where it stops, after $stepTicks ticks)")
            stepTarget = null; stepAligner = null; stepDropFrom = null; stepSecret = null; stepReplans = 0
            return false
        }
        // short of it (pushed, or the aligner's one plan fell short): planned again from where you are, twice at most
        val again = if (!reached && still && off >= maxOf(0.1, stepSlack) && stepAligner?.finished == true && stepReplans < 2 && stepTicks < 40) stepSide(p.position(), Vec3(q.x, p.y, q.z)) else null
        if (again != null) {
            stepReplans++; stepAligner = quoi.module.impl.dungeon.recorder.TwoAngleAligner(again)
            trace("step: ${"%.2f".format(off)} short of it; again from here")
            why = "secret: step"
            return true
        }
        if (reached || still && (off < stepSlack || stepAligner?.finished == true) || ++stepTicks > 40) {
            stepSecret = null; stepReplans = 0
            trace("step: ${if (off < stepSlack) "there" else "stopped"} (${"%.3f".format(off)} off after $stepTicks ticks)")
            stepTarget = null; stepAligner = null; stepDropFrom = null
            return false
        }
        why = "secret: step"
        return true
    }

    private fun restoreAlignCamera() {
        val r = alignCamera ?: return
        alignCamera = null
        mc.player?.let { it.rotate(r[0], r[1]); it.yRotO = r[2]; it.xRotO = r[3] }
    }

    private fun name(n: RsaNode) = nodes.indexOf(n).let { if (it < 0) "recovery ${n.type.id}" else "${n.type.id}#${it + 1}" }

    /**
     * A warp that didn't get you onto the route: if it didn't go off, its ring runs again; if it landed short (a fence
     * or slab edge clipped the line) and there's no ring where you are, warp on to the block it was meant for.
     * Twice at most per ring, so a warp that can't work never loops.
     */
    private fun offRoute(ring: RsaNode, goal: BlockPos, moved: Boolean, list: List<RsaNode>, pos: Vec3) {
        // on the block it was meant for (RSA's landing block can be the one beside where you stand), or on a ring
        // a ring where you are means you're on the route; landing a block off with no ring there gets a hop onto the goal
        val onGoal = abs(pos.x - (goal.x + 0.5)) <= 0.5 && abs(pos.z - (goal.z + 0.5)) <= 0.5 && abs(pos.y - (goal.y + 1)) <= 0.6
        if (moved && (onGoal || list.any { it.inNode(pos) })) return
        val tries = warpRetries.merge(ring, 1, Int::plus)!!
        if (tries > 2) { trace("giving up on ${name(ring)} after $tries tries"); return }
        // (Crouch eye Animated: one more go, a tick or few into a fresh crouch, if a look lands from such an eye)
        if (!moved && warpPredicted == null && animatedCrouch && ring !in ownFailed && ring !in crouchTried && ring.type == RsaType.ETHERWARP) {
            ownFailed += ring; ewFix = null
            trace("retrying ${name(ring)} from a fresh crouch's eye, if a look lands from one")
            ring.triggered = false; ranThisRun -= ring; return
        }
        if (!moved && (warpPredicted == null || warpPredicted == BlockPos.containing(pos.x, pos.y - 0.2, pos.z))) {
            trace("${name(ring)} can't work from here: its look ${if (warpPredicted == null) "doesn't end on a block you fit on" else "lands on the block you stand on"} (warp eye ${RsaEther.warpEye})")
            warpRetries[ring] = 3; return
        }
        if (!moved) { trace("retrying ${name(ring)}"); ring.triggered = false; ranThisRun -= ring; return }
        val eye = pos.add(0.0, RsaEther.warpEye, 0.0)
        val steps = listOf(0.5, 0.3, 0.7, 0.15, 0.85)
        // aim into the block itself (for a fence top, the fence below the spot you'd stand on)
        val into = if (RsaEther.isTall(goal.below())) goal.below() else goal
        val point = steps.flatMap { y -> steps.flatMap { x -> steps.map { z -> Vec3(into.x + x, into.y + y, into.z + z) } } }
            .firstOrNull { RsaEther.traverse(eye, eye.add(it.subtract(eye).normalize().scale(61.0))).let { (b, fits) -> b == goal && fits } }
        if (point == null) { modMessage("RSA Routes: ${name(ring)} landed off the route and ${goal.toShortString()} can't be warped to from here."); trace("off route, no way to ${goal.toShortString()}"); return }
        trace("landed off route after ${name(ring)}; warping on to ${goal.toShortString()}")
        val fix = RsaNode(RsaType.ETHERWARP, pos, radius = 1.5f, localTarget = point).also { it.realPos = pos; it.realTarget = point }
        warpGoal = null
        startNode(fix)
        warpGoal = ring to goal
    }

    private fun startNode(n: RsaNode) {
        if (resyncItem && tick - lastActionTick > 100) resyncStep = 1
        if (runStart < 0 && navHops == null) { ranThisRun.clear(); partsTried.clear(); cleanupTried.clear(); cleanupSpotsUsed.clear(); boomsMade.clear(); boomsChecked.clear(); pickedItems.clear(); leverAt = -1; leversSeen.clear(); cleanupLever = null; batMissed = null; batReturns.clear() }
        if (nodes.indexOf(n) >= 0) { ranThisRun += n; steppedOff = null }
        if (runStart < 0 && navHops == null) {
            runStart = tick; runLastAction = tick; runRoom = roomName(); runActions = 0; runWarps = 0; runSecrets = 0; runWhy.clear()
            trace("RUN START ${runRoom}")
        }
        actionWhy.clear()
        current = n
        n.triggered = true
        n.lastTick = tick
        aim = null; motion = null; limiter = null; turned = false; ewFix = null; fallAiming = false; jumpWarp = null; crouchWarp = null
        if (n.order >= 0) ashfallLast = maxOf(ashfallLast, n.order)
        if (n.type == RsaType.WAIT || n.type == RsaType.WAIT_BAT) aim = nextAimAt(mc.player!!.position(), n)
        actionTicks = 0
        mineQueue = mutableListOf(); mineBlock = null; mineTicks = 0; failedMines.clear()
        if (n.type == RsaType.BREAK) {
            // (only what a warp, AOTV or landing of the route needs gone: the rest stays)
            val needed = neededBreaks(n)
            if (needed.size < n.realBlocks.size) trace("${name(n)}: ${n.realBlocks.size - needed.size} of its ${n.realBlocks.size} blocks are on no warp line or landing; left standing (${n.realBlocks.filter { it !in needed }.joinToString { it.toShortString() }})")
            mineQueue = needed.toMutableList()
            // (the warp ring on the same spot: what the break mostly opens. Its blocks are mined only until it lands and
            // fits; what the rest of the route needs is mined whatever)
            breakWarp = nodes.firstOrNull { it.type == RsaType.ETHERWARP && it.realTarget != null && it.inNode(n.realPos) }
            breakKeep = breakWarp?.let { w -> neededBreaks(n, except = w).toSet() } ?: needed.toSet()
            arrivalLook = mc.player!!.yRot to mc.player!!.xRot
        }
        trace("start ${name(n)} at ${fmt(mc.player!!.position())}")
    }

    // ---------------- secrets (RSA's secret aura, done by hand)

    // RSA SecretAura: what it clicks
    private const val WITHER_ESSENCE_ID = "e0f3e929-869e-3dca-9504-54c666ee6f23"
    private const val REDSTONE_KEY_ID = "fed95410-aba1-39df-9b95-1d4f361eb66e"
    /** Swords with Wither Impact: used, they teleport you (in place, aimed straight down) and the server says so. */
    private val WITHER_BLADES = setOf("HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE")
    /** Ticks a practice server gets after a landing to show the secrets you can see from there. */
    private const val REVEAL_GRACE = 3
    /**
     * How far out a secret the ring you're in waits for is noticed, to go nearer to it (RSA's aura clicks chests from 5.745
     * away; its routes count on that). Never a reach: every click and every block mined is the vanilla crosshair pick
     * within your own reach (4.5), from wherever you stand.
     */
    private const val GO_NEARER_RANGE = 5.745
    /** How near a ring's middle a step onto it has to stop: well inside its 0.5 (where in it you stand, its warp works out). */
    private const val RING_STEP_SLACK = 0.25
    /** How high a jump has the eye, tick by tick: on the way up, then on the way back down (the last, 0.12, is near RSA's 1.54 eye). */
    private val JUMP_RISES = listOf(0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522, 1.1767, 1.0244, 0.7967, 0.4952, 0.1213)

    private fun isSecret(pos: BlockPos): Boolean {
        val level = mc.level ?: return false
        return when (level.getBlockState(pos).block) {
            net.minecraft.world.level.block.Blocks.LEVER, net.minecraft.world.level.block.Blocks.CHEST,
            net.minecraft.world.level.block.Blocks.TRAPPED_CHEST -> true
            // (where the redstone key goes, once you have it)
            net.minecraft.world.level.block.Blocks.REDSTONE_BLOCK -> hasRedstoneKey
            // wither essence and the redstone key, by the skull's owner: RSA's ids and the ones quoi counts secrets by
            net.minecraft.world.level.block.Blocks.PLAYER_HEAD, net.minecraft.world.level.block.Blocks.PLAYER_WALL_HEAD ->
                (level.getBlockEntity(pos) as? net.minecraft.world.level.block.entity.SkullBlockEntity)?.ownerProfile?.partialProfile()?.id.let { id ->
                    val key = id?.toString() == REDSTONE_KEY_ID || Dungeon.isRedstoneKey(id)
                    // (the key placed on the redstone block shows there: taking it back could shut the door again)
                    if (key) pos != keyPlacedAt
                    else id?.toString() == WITHER_ESSENCE_ID || Dungeon.isWitherEssence(id)
                }
            else -> false
        }
    }

    /** RSA DungeonBreaker.canInstantMine: what the Dungeonbreaker breaks in one hit. */
    private fun canInstantMine(state: net.minecraft.world.level.block.state.BlockState): Boolean {
        // (the room said no digging: nothing to mine or boom out of the way here)
        if (noDigRoom != null && noDigRoom == Dungeon.currentRoom?.name) return false
        val b = state.block
        val blacklist = setOf(net.minecraft.world.level.block.Blocks.BARRIER, net.minecraft.world.level.block.Blocks.COMMAND_BLOCK,
            net.minecraft.world.level.block.Blocks.IRON_BLOCK, net.minecraft.world.level.block.Blocks.BEDROCK, net.minecraft.world.level.block.Blocks.PISTON,
            net.minecraft.world.level.block.Blocks.PISTON_HEAD, net.minecraft.world.level.block.Blocks.MOVING_PISTON, net.minecraft.world.level.block.Blocks.STICKY_PISTON,
            net.minecraft.world.level.block.Blocks.TNT, net.minecraft.world.level.block.Blocks.END_PORTAL, net.minecraft.world.level.block.Blocks.END_PORTAL_FRAME,
            net.minecraft.world.level.block.Blocks.END_GATEWAY, net.minecraft.world.level.block.Blocks.NETHER_PORTAL, net.minecraft.world.level.block.Blocks.CHEST,
            net.minecraft.world.level.block.Blocks.ENDER_CHEST, net.minecraft.world.level.block.Blocks.TRAPPED_CHEST)
        if (b in blacklist || state.`is`(net.minecraft.tags.BlockTags.BUTTONS) || state.`is`(net.minecraft.tags.BlockTags.COPPER_CHESTS)) return false
        return b !is net.minecraft.world.level.block.LeverBlock && b !is net.minecraft.world.level.block.RedstoneTorchBlock &&
            b !is net.minecraft.world.level.block.BushBlock && b !is net.minecraft.world.level.block.CauldronBlock &&
            b !is net.minecraft.world.level.block.SkullBlock && b !is net.minecraft.world.level.block.ChestBlock &&
            b !is net.minecraft.world.level.block.HopperBlock && b !is net.minecraft.world.level.block.BaseEntityBlock
    }

    /**
     * A crypt wall: superboom it (aim at it, right-click with the TNT) and wait for it to go. Returns true while busy.
     */
    private fun boomFirst(e: Vec3): Boolean {
        val block = boomBlock ?: return false
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        if (level.getBlockState(block).isAir) { trace("secret: boomed ${block.toShortString()}"); boomBlock = null; clearedAt.remove(block); turned = false; motion = null; limiter = null; return false }
        if (tick - boomAt in 0..8) return true // the explosion takes a moment
        if (tick - boomAt in 9..60) { trace("secret: ${block.toShortString()} still there after the boom"); boomBlock = null; minedBars += block; return false }
        val tnt = (0..8).firstOrNull { p.inventory.getItem(it).skyblockId.let { id -> id == "INFINITE_SUPERBOOM_TNT" || id == "SUPERBOOM_TNT" } }
            ?: run { trace("secret: no superboom for the crypt at ${block.toShortString()}"); boomBlock = null; minedBars += block; return false }
        if (p.inventory.selectedSlot != tnt) { SwapManager.ensureSelectedSlot(tnt); return true }
        val pt = reachablePoint(block, e) ?: shapeCentre(block)
        aim = RsaEther.angles(pt.x - e.x, pt.y - e.y, pt.z - e.z)
        if (p.lastSentInput.shift) return true
        holdAim(p)
        // the server already has a look on it, and so does the crosshair
        if (!sentRayHits(p, block)) return true
        val hit = p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult ?: return true
        if (hit.type != HitResult.Type.BLOCK || hit.blockPos != block) return true
        Recorders.noteUse()
        mc.gameMode?.useItemOn(p, InteractionHand.MAIN_HAND, hit)
        boomAt = tick
        trace("secret: superboomed crypt at ${block.toShortString()}")
        return true
    }

    /**
     * Opens the nearest unopened chest, lever or secret skull in reach: look at it and right-click, un-crouched.
     * Iron bars (or anything else breakable) between you and it are mined with the Dungeonbreaker first.
     */
    private fun grabSecret(dig: Boolean, cheap: Boolean = false) {
        val p = mc.player ?: return
        val level = mc.level ?: return
        // you stand up to open secrets, so reach and view are judged from the standing eye while you're getting up (and the
        // tick after letting go of the crouch, the pose a tick behind: Withermancer's chest past #19 was "behind a stair"
        // from the crouched eye then); under a low ceiling you stay crouched, and then it's your real eye
        val canStand = level.noCollision(p, p.getDimensions(Pose.STANDING).makeBoundingBox(p.position()).deflate(1.0E-7))
        val e = if ((p.lastSentInput.shift || p.pose == Pose.CROUCHING) && canStand) p.position().add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0) else p.eyePosition
        // never the floor you stand on
        val underFeet = listOf(-0.3, 0.3).flatMap { dx -> listOf(-0.3, 0.3).map { dz -> BlockPos.containing(p.x + dx, p.y - 0.5, p.z + dz) } }.toSet()
        // RSA skips these rooms
        if (Dungeon.currentRoom?.name in setOf("Water Board", "Three Weirdos")) return
        val digs = dig || cheap
        if (secretTarget?.let { isSecret(it) && it !in clickedSecrets } != true) {
            val here = BlockPos.containing(e)
            // RSA's pick: nearest by (eye - half a block) to the block corner; clicks stay within vanilla reach
            val floored = e.subtract(0.5, 0.0, 0.5)
            // RSA's aura clicks through walls, you don't: one you'd dig to from here while this ring's own warp lands
            // you in easy reach of it (less in the way) is taken from there instead
            val landing by lazy { ownLanding() }
            fun later(b: BlockPos): Boolean {
                if (reachablePoint(b, e) != null || !betterFromLanding(b, e, landing)) return false
                skippedHere += b
                trace("secret: ${b.toShortString()} is easier from where ${inNode?.let(::name)} lands; taking it there")
                return true
            }
            // (the one a step just brought you to first: that's what it was for)
            val goal = stepGoal?.takeIf { stepTarget == null }?.also { stepGoal = null }
                ?.takeIf { it !in clickedSecrets && it !in skippedHere && isSecret(it) && digs }
            secretTarget = goal ?: BlockPos.betweenClosed(here.offset(-5, -5, -5), here.offset(5, 5, 5))
                .map { it.immutable() }
                // (a redstone block for the key only when it's in reach and view as it is: most are just part of the room,
                // nothing to dig toward)
                .filter { it !in clickedSecrets && it !in skippedHere && isSecret(it) && faceDistance(it, e) <= 4.5 && (digs && !keySocket(it) || reachablePoint(it, e) != null) }
                .filterNot { digs && later(it) }
                .minByOrNull { floored.distanceToSqr(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
            // RSA's aura clicks chests from up to 5.7 away, you only from your own reach: for one just out of it you go
            // nearer (an etherwarp to a spot that has it in reach), then click it like any other
            if (secretTarget == null && digs && (secretsLeft() ?: 1) > 0) {
                BlockPos.betweenClosed(here.offset(-6, -6, -6), here.offset(6, 6, 6)).map { it.immutable() }
                    .filter { it !in clickedSecrets && it !in skippedHere && it !in detoured && isSecret(it) && !keySocket(it) && faceDistance(it, e) <= GO_NEARER_RANGE && reachablePoint(it, e) == null }
                    .minByOrNull { faceDistance(it, e) }
                    ?.let { far ->
                        if (stepFor(far)) { secretTarget = null; return }
                        // or from partway up a jump, here or a step away
                        if (jumpClickFor(far)) { secretTarget = far; return@let }
                        if (jumpStepFor(far)) { secretTarget = null; return }
                        stepBlocker(far, e)?.let { b ->
                            trace("secret: mining ${level.getBlockState(b).block.name.string} at ${b.toShortString()} to step toward ${far.toShortString()}")
                            secretTarget = far; secretTicks = 0; boomBlock = null; dugForTarget = 1; turned = false; motion = null; limiter = null
                            barBlock = b; barSince = tick
                            return
                        }
                        // something the breaker takes in the way of it: gone for like any other secret (what's in the
                        // way gets mined), and the step comes once the line to it is clear
                        val hit = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(far), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                            net.minecraft.world.level.ClipContext.Fluid.NONE, p))
                        val b = hit.blockPos.immutable()
                        if (hit.type == HitResult.Type.BLOCK && b != far && b !in underFeet && b !in minedBars && faceDistance(b, e) <= 4.5 && canInstantMine(level.getBlockState(b))) {
                            secretTarget = far
                        } else {
                            skippedHere += far
                            if (backups && dig && detourFor(far)) { secretTarget = null; return }
                        }
                    }
            }
            // practice servers show a secret only once you land somewhere it's shown from (digging to it never has): one
            // still hidden after the landing here is gone to from a ring nearer it, or left
            // (one just out of reach as well: from a spot nearer it, it's in reach once it shows)
            if (secretTarget == null && dig && backups) {
                hiddenSecrets(e, range = GO_NEARER_RANGE).filter { it !in skippedHere && !later(it) }.minByOrNull { faceDistance(it, e) }?.let { hidden ->
                    skippedHere += hidden
                    if (detourFor(hidden)) { secretTarget = null; return }
                    trace("secret: ${hidden.toShortString()} didn't show on landing here; leaving it")
                }
            }
            secretTicks = 0; barBlock = null; boomBlock = null; dugForTarget = 0; turned = false; motion = null; limiter = null
            secretTarget?.let { if (level.getBlockState(it).block == net.minecraft.world.level.block.Blocks.LEVER) leversSeen += it }
            secretTarget?.let { trace("secret: going for ${level.getBlockState(it).block.name.string} at ${it.toShortString()}") } ?: return
        }
        val target = secretTarget!!
        if (++secretTicks > 60) {
            trace("secret: gave up on ${target.toShortString()}")
            boomBlock?.let { minedBars += it }
            skippedHere += target; secretTarget = null; barBlock = null; boomBlock = null; return
        }
        if (boomFirst(e)) { why = "secret: superboom"; return }
        // the Dungeonbreaker in hand for secrets, so a click never fires another item's ability; it swaps while the camera turns
        val breaker = (0..8).firstOrNull { p.inventory.getItem(it).skyblockId == "DUNGEONBREAKER" }
        fun breakerReady(): Boolean {
            if (breaker == null || p.inventory.selectedSlot == breaker) return true
            SwapManager.ensureSelectedSlot(breaker); return false
        }

        // something in the way? mine it (bars in front of a chest)
        barBlock?.let { bar ->
            if (level.getBlockState(bar).isAir) { barBlock = null; clearedAt[bar] = tick; turned = false; motion = null; limiter = null; trace("secret: cleared ${bar.toShortString()}") }
            // (a crypt block: a real server never lets the breaker take it, so it's superboomed straight away, not mined first)
            else if (bar in crypts) {
                trace("secret: ${level.getBlockState(bar).block.name.string} at ${bar.toShortString()} is a crypt block; superbooming it")
                boomBlock = bar; boomAt = -100; barBlock = null; turned = false; motion = null; limiter = null
                why = "secret: superboom"
                return
            }
            else {
                // (along the line being dug when it's on it: the next one is then already under the crosshair; a block the
                // line only grazes is mined at its point nearest the line, not wherever the camera happens to be)
                val pt = digLine?.takeIf { bar in it.blocks }?.let { dl -> alongLine(bar, e, dl.dir) ?: minePointKept(bar, e, dl.dir) } ?: minePointKept(bar, e)
                if (pt == null) {
                    // hidden from here as well: mine what's in front of it if the breaker can, otherwise this secret can't be had
                    val front = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(bar), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, p)).takeIf { it.type == HitResult.Type.BLOCK }?.blockPos?.immutable()
                    // (one already cleared that came back is a crypt block: superboomed, not mined again and again; Mossy's
                    // slabs over the lever went round six times)
                    if (front != null && front in clearedAt) {
                        trace("secret: ${level.getBlockState(front).block.name.string} at ${front.toShortString()} came back; superbooming it")
                        cryptFound(front)
                        boomBlock = front; boomAt = -100; barBlock = null; turned = false; motion = null; limiter = null
                        why = "secret: find a way"
                        return
                    }
                    if (front != null && front != bar && front !in underFeet && front !in minedBars && faceDistance(front, e) <= 4.5 && canInstantMine(level.getBlockState(front))) {
                        trace("secret: mining ${level.getBlockState(front).block.name.string} at ${front.toShortString()} first (in front of ${bar.toShortString()})")
                        barBlock = front; barSince = tick; turned = false; motion = null; limiter = null
                    } else {
                        trace("secret: can't get at ${bar.toShortString()} in front of ${target.toShortString()}; skipping it")
                        skippedHere += target; secretTarget = null; barBlock = null
                    }
                    why = "secret: find a way"
                    return
                }
                aim = RsaEther.angles(pt.x - e.x, pt.y - e.y, pt.z - e.z)
                val hitIt = lastHitBlock == bar && lastHitTick >= barSince
                if (hitIt && tick - lastHitTick > 6) {
                    // hit with the breaker and still standing: a crypt wall (or something it can't take); superboom it
                    trace("secret: ${bar.toShortString()} won't break; superbooming it")
                    cryptFound(bar)
                    boomBlock = bar; boomAt = -100; barBlock = null; turned = false; motion = null; limiter = null
                    return
                }
                // (a busy client turns slower: a second and a bit before giving up on getting the crosshair there)
                if (!hitIt && tick - barSince > 25) {
                    trace("secret: couldn't get the crosshair on ${bar.toShortString()}; skipping ${target.toShortString()}")
                    skippedHere += target; secretTarget = null; barBlock = null
                    return
                }
                why = if (!breakerReady()) "secret: swap breaker" else if (!turned) "secret: turn to blocker" else "secret: mine blocker"
                return
            }
        }
        // one to click from partway up a jump
        jumpClick?.let { jc -> if (jc.secret == target) { jumpClicking(p, jc, breakerReady()); return } else jumpClick = null }
        // (kept while it stays in view, and nearest the crosshair: no hopping about, the shortest turn)
        val point = clickPoint(target, e)
        if (point == null) {
            // the first block between your eye and the secret (its own model's middle: a lever is nowhere near its block's)
            val hit = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(target), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            val blocker = hit.blockPos.immutable()
            // the superboom's TNT shows up as a block for a few ticks after the explosion: wait for it to clear
            if (hit.type == HitResult.Type.BLOCK && level.getBlockState(blocker).block == net.minecraft.world.level.block.Blocks.TNT && tick - boomAt < 15) {
                why = "secret: boom settling"; return
            }
            // anything the Dungeonbreaker breaks gets mined out of the way; if it comes back it's a crypt: boom first
            if (!digs) { secretTarget = null; return } // out of view now; a ring that waits for it will dig
            // (a line to dig is picked once you're down: picked mid-fall, its points are off once you land and get picked
            // again from there, the camera hopping between them)
            if (!p.onGround() && !p.onClimbable() && !p.isInWater && digLine == null) { why = "secret: landing"; return }
            // a cheap dig stops after two blocks, unless the route never gets any nearer to it (then five)
            if (!dig && dugForTarget >= (if (nearestRingTo(target)) 5 else 2)) { trace("secret: more than $dugForTarget blocks to ${target.toShortString()}; leaving it"); skippedHere += target; secretTarget = null; return }
            // (only along a line that can be cleared all the way, the secret in reach once it is, and the one with the fewest
            // blocks: never a block mined for nothing, like the stone before Quartz Knight's bedrock)
            // (the line already being dug for it is kept to while what's left of it can still be cleared: one line, front
            // to back, not a new one after every block, which had the camera hopping and more blocks mined)
            val kept = digLine?.takeIf { it.target == target }?.let { dl ->
                val left = dl.blocks.filter { b -> !level.getBlockState(b).getShape(level, b).isEmpty }
                DigLine(dl.target, dl.dir, left).takeIf { left.isNotEmpty() && left.all { b -> b !in minedBars && faceDistance(b, e) <= 4.5 && canInstantMine(level.getBlockState(b)) } }
            }
            digLine = if (hit.type == HitResult.Type.BLOCK && blocker != target) kept ?: digLineTo(e, target, underFeet, targetReach = GO_NEARER_RANGE) else null
            val toMine = digLine?.blocks?.first()
            if (toMine != null) {
                if (toMine in clearedAt) { cryptFound(toMine); boomBlock = toMine; boomAt = -100; turned = false; motion = null; limiter = null; trace("secret: ${level.getBlockState(toMine).block.name.string} at ${toMine.toShortString()} came back; superbooming it"); return }
                barBlock = toMine; barSince = tick; dugForTarget++; turned = false; motion = null; limiter = null
                trace("secret: mining ${level.getBlockState(toMine).block.name.string} at ${toMine.toShortString()} in the way")
            }
            // just out of reach, or behind something that isn't mined (the block under you, say): a step to where it's in
            // reach and in view
            else if (barBlock == null && hit.type == HitResult.Type.BLOCK && stepFor(target)) { secretTarget = null }
            // or clicks it from partway up a jump
            else if (barBlock == null && hit.type == HitResult.Type.BLOCK && jumpClickFor(target)) { turned = false; motion = null; limiter = null }
            else if (barBlock == null && hit.type == HitResult.Type.BLOCK && jumpStepFor(target)) { secretTarget = null }
            else if (barBlock == null && hit.type == HitResult.Type.BLOCK && jumpBlocker(target, e, underFeet) != null) {
                val b = jumpBlocker(target, e, underFeet)!!
                trace("secret: mining ${level.getBlockState(b).block.name.string} at ${b.toShortString()} to click ${target.toShortString()} from up a jump")
                barBlock = b; barSince = tick; dugForTarget++; turned = false; motion = null; limiter = null
            }
            else if (barBlock == null && hit.type == HitResult.Type.BLOCK && stepBlocker(target, e) != null) {
                val b = stepBlocker(target, e)!!
                trace("secret: mining ${level.getBlockState(b).block.name.string} at ${b.toShortString()} to step toward ${target.toShortString()}")
                barBlock = b; barSince = tick; dugForTarget++; turned = false; motion = null; limiter = null
            }
            else if (barBlock == null && dig && backups && hit.type == HitResult.Type.BLOCK && detourFor(target)) { skippedHere += target; secretTarget = null }
            else if (barBlock == null) { trace("secret: can't see ${target.toShortString()} (the line ends at ${if (hit.type == HitResult.Type.BLOCK) "${level.getBlockState(blocker).block.name.string} at ${blocker.toShortString()}" else "nothing"}); skipping it"); skippedHere += target; secretTarget = null }
            why = "secret: find a way"
            return
        }
        aim = RsaEther.angles(point.x - e.x, point.y - e.y, point.z - e.z)
        if (!breakerReady()) { why = "secret: swap breaker"; return }
        if (secretTicks % 20 == 19) trace("secret: waiting on ${target.toShortString()} turned=$turned shift=${p.lastSentInput.shift} pose=${p.pose} eye=${fmt(e)} aim=$aim sent=${p.yRotLast}/${p.xRotLast} hit=${(p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult)?.blockPos}")
        if (p.lastSentInput.shift) { why = if (turned) "secret: uncrouch" else "secret: turn"; return }
        holdAim(p)
        // click once the rotation the server already has lands on the secret, and the crosshair does too (a push from a
        // mob, or the last bit of a turn, doesn't hold it up then)
        if (!sentRayHits(p, target)) { why = if (turned) "secret: send rotation" else "secret: turn"; return }
        val hit = p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult ?: run { why = "secret: crosshair off"; return }
        if (hit.type != HitResult.Type.BLOCK || hit.blockPos != target) { why = "secret: crosshair off"; return }
        if (bladeSettling(target)) { why = "secret: blade settling"; return }
        clickSecret(p, target, hit)
    }

    /**
     * A secret right after a wither blade's teleport in place: a practice server hides its hidden secrets and sends them
     * again a moment after any teleport (1 to 9 ticks), and a click in between doesn't count (Pirate's chest by bat#18,
     * Market's wither essence). Waited out until the teleport is in and the secret has been sent again, ten ticks at most.
     */
    private fun bladeSettling(target: BlockPos): Boolean {
        if (tick - bladeAt in 0..10 && bladeLanded < bladeAt) return true
        if (tick - bladeLanded !in 0..10) return false
        return (secretSentAt[target] ?: -100) < bladeLanded
    }

    /** When the server last sent each secret block (a chest, skull or lever), to tell a hidden one shown again. */
    private val secretSentAt = HashMap<BlockPos, Int>()
    private fun secretSent(pos: BlockPos) {
        val b = mc.level?.getBlockState(pos)?.block ?: return
        if (b == net.minecraft.world.level.block.Blocks.CHEST || b == net.minecraft.world.level.block.Blocks.TRAPPED_CHEST || b == net.minecraft.world.level.block.Blocks.LEVER ||
            b == net.minecraft.world.level.block.Blocks.PLAYER_HEAD || b == net.minecraft.world.level.block.Blocks.PLAYER_WALL_HEAD) secretSentAt[pos] = tick
    }

    /** The click on [target], with the crosshair ([hit], the vanilla pick within your reach) on it. */
    private fun clickSecret(p: net.minecraft.client.player.LocalPlayer, target: BlockPos, hit: BlockHitResult) {
        if (mc.level!!.getBlockState(target).block.let { it == net.minecraft.world.level.block.Blocks.CHEST || it == net.minecraft.world.level.block.Blocks.TRAPPED_CHEST }) closeArmed = tick
        // (the key goes onto it if it's the socket: placed once its skull shows on top, see keyShown; any other redstone
        // block in reach gets its click too, like RSA's aura does it)
        if (mc.level!!.getBlockState(target).block == net.minecraft.world.level.block.Blocks.REDSTONE_BLOCK) trace("secret: the redstone key onto ${target.toShortString()}")
        Recorders.noteUse()
        mc.gameMode?.useItemOn(p, InteractionHand.MAIN_HAND, hit)
        player.swing(InteractionHand.MAIN_HAND)
        clickedSecrets += target; clickedAt = tick; runSecrets++; runLastAction = tick
        trace("secret: clicked ${target.toShortString()}")
        secretTarget = null; jumpClick = null; turned = false; motion = null; limiter = null
    }

    /**
     * [secret], in view but out of your reach from the ground, in reach from partway up a jump (with room over your head
     * for it): a jump click is set up, its look the one that clicks it from the lowest height of the jump that has it in
     * reach. Once per secret; false if no height does.
     */
    private fun jumpClickFor(secret: BlockPos): Boolean {
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        if (!p.onGround() || secret in jumpClicked) return false
        val box = p.getDimensions(net.minecraft.world.entity.Pose.STANDING).makeBoundingBox(p.position())
        val (rise, look) = JUMP_RISES.take(5).firstNotNullOfOrNull { rise ->
            if (!level.noCollision(p, box.move(0.0, rise, 0.0))) return@firstNotNullOfOrNull null
            val je = p.position().add(0.0, RsaEther.STAND_EYE_HEIGHT + rise, 0.0)
            reachablePoint(secret, je)?.let { pt -> rise to RsaEther.angles(pt.x - je.x, pt.y - je.y, pt.z - je.z) }
        } ?: run {
            // (why not, once: no room to jump, too far even from the top, or something in the way)
            if (jumpNoted.add(secret)) trace("secret: ${secret.toShortString()} not in reach from up a jump either: " + JUMP_RISES.take(5).joinToString(", ") { r ->
                val je = p.position().add(0.0, RsaEther.STAND_EYE_HEIGHT + r, 0.0)
                "%.2f %s".format(r, if (!level.noCollision(p, box.move(0.0, r, 0.0))) "no room" else "%.2f away".format(faceDistance(secret, je)))
            })
            return false
        }
        jumpClicked += secret
        jumpClick = JumpClick(secret, look)
        trace("secret: ${secret.toShortString()} is out of reach from the ground; clicking it from ${"%.2f".format(rise)} up a jump")
        return true
    }

    /**
     * [secret] out of reach from here, even up a jump: a spot within a step from which a jump does have it in reach and in
     * view. The step is made (the jump click follows from there, like from anywhere). Once per secret; false if none.
     */
    private fun jumpStepFor(secret: BlockPos): Boolean {
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        if (!p.onGround() || secret in stepped || secret in jumpClicked) return false
        val here = p.position()
        val dims = p.getDimensions(net.minecraft.world.entity.Pose.STANDING)
        fun jumpsTo(q: Vec3) = JUMP_RISES.take(5).any { rise ->
            val je = q.add(0.0, RsaEther.STAND_EYE_HEIGHT + rise, 0.0)
            faceDistance(secret, je) <= 4.4 && level.noCollision(p, dims.makeBoundingBox(q).move(0.0, rise, 0.0)) && reachablePoint(secret, je) != null
        }
        // (the nearest few that a jump would bring near enough: each is a few hundred rays; then a few further off with the
        // line from near the top of a jump open, one ray each: next to you it's often shut the same way it is from here,
        // a lever up a hole in the ceiling, say)
        val centre = shapeCentre(secret)
        fun open(q: Vec3) = level.clip(net.minecraft.world.level.ClipContext(q.add(0.0, RsaEther.STAND_EYE_HEIGHT + 1.0, 0.0), centre,
            net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, p)).let { it.type != HitResult.Type.BLOCK || it.blockPos == secret }
        val near = (-10..10).flatMap { i -> (-10..10).map { j -> here.add(i * 0.2, 0.0, j * 0.2) } }
            .filter { it.distanceTo(here) in 0.1..2.01 && faceDistance(secret, it.add(0.0, RsaEther.STAND_EYE_HEIGHT + 1.25, 0.0)) <= 4.4 }
            .sortedBy { it.distanceTo(here) }
            .filter { walkable(here, it) }
        val (spot, flip) = (near.take(24) + near.drop(24).filter(::open).take(24))
            .firstNotNullOfOrNull { q -> if (jumpsTo(q)) stepSide(here, q)?.let { q to it } else null }
            ?: return false
        stepped += secret
        trace("secret: ${secret.toShortString()} is out of reach even up a jump from here; stepping ${"%.2f".format(spot.distanceTo(here))} to where a jump has it")
        beginStep(spot, flip); stepGoal = secret; steppedOff = inNode
        return true
    }

    /**
     * What shuts the line to [secret] from the heights of a jump that have it in reach (with room over your head): the
     * first block on that line, if the breaker takes it and it's in your reach ([e]) from the ground. Null if nothing.
     */
    private fun jumpBlocker(secret: BlockPos, e: Vec3, underFeet: Set<BlockPos>): BlockPos? {
        val p = mc.player ?: return null
        val level = mc.level ?: return null
        if (!p.onGround() || secret in jumpClicked) return null
        val box = p.getDimensions(net.minecraft.world.entity.Pose.STANDING).makeBoundingBox(p.position())
        return JUMP_RISES.take(5).asSequence()
            .filter { rise -> level.noCollision(p, box.move(0.0, rise, 0.0)) }
            .map { rise -> p.position().add(0.0, RsaEther.STAND_EYE_HEIGHT + rise, 0.0) }
            .filter { je -> faceDistance(secret, je) <= 4.3 }
            // (a line from up there that can be cleared all the way, mined from the ground: Purple Flags' bars were mined
            // with stairs still in the way behind them)
            .firstNotNullOfOrNull { je -> lineToMine(je, secret, underFeet, e) }
    }

    /**
     * A jump click: turned to its look and that look on the server first, then the jump, then the click on the first
     * tick the crosshair (the vanilla pick within your reach, from where you are in the air) is on the secret. Back
     * down without that, it's left.
     */
    private fun jumpClicking(p: net.minecraft.client.player.LocalPlayer, jc: JumpClick, ready: Boolean) {
        val target = jc.secret
        aim = jc.look
        if (jc.at < 0) {
            if (!ready) { why = "secret: swap breaker"; return }
            if (p.lastSentInput.shift) { why = "secret: jump click: uncrouch"; return }
            if (!holdAim(p, jc.look)) { why = "secret: jump click: turn"; return }
            if (yawDiff(p.yRotLast, jc.look.first) > 0.001f || abs(p.xRotLast - jc.look.second) > 0.001f) { why = "secret: jump click: send rotation"; return }
            if (!p.onGround()) { why = "secret: jump click: settle"; return }
            jc.at = tick
            trace("secret: jumping to click ${target.toShortString()}")
            why = "secret: jump click: jump"
            return
        }
        val hit = p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult
        if (hit != null && hit.type == HitResult.Type.BLOCK && hit.blockPos == target && sentRayHits(p, target)) { clickSecret(p, target, hit); return }
        if (tick - jc.at > 2 && p.onGround() || tick - jc.at > 14) {
            trace("secret: the jump didn't bring ${target.toShortString()} into reach; leaving it")
            skippedHere += target; secretTarget = null; jumpClick = null; turned = false; motion = null; limiter = null
            return
        }
        why = "secret: jump click: rising"
    }

    /**
     * The look went out with this tick's movement packet: act now, at the end of the same tick (the server gets the
     * rotation first, then the click), instead of noticing only at the start of the next one.
     */
    private fun actIfSent() {
        val p = mc.player ?: return
        if (mc.gui.screen() != null || editMode || Recorders.busy) return
        val a = aim ?: return
        when (why) {
            "send rotation" -> if (yawDiff(p.yRotLast, a.first) <= 0.001f && abs(p.xRotLast - a.second) <= 0.001f) current?.let { runNode(it) }
                else current?.takeIf { it.type == RsaType.ETHERWARP && sentWarpLands(p, it) }?.let { runNode(it) }
            "turn", "jump warp: jump", "jump warp: rising" -> current?.takeIf { it.type == RsaType.ETHERWARP && sentWarpLands(p, it) }?.let { runNode(it) }
            "secret: send rotation", "secret: turn" -> secretTarget?.let { if (current == null && sentRayHits(p, it)) grabSecret(lastGrabDig, lastGrabCheap) }
            // (up a jump: the click goes from where this tick's movement put you, which the server now has)
            "secret: jump click: rising" -> secretTarget?.let { if (current == null && sentRayHits(p, it)) grabSecret(lastGrabDig, lastGrabCheap) }
        }
    }

    /**
     * Practice servers mark every secret with a glowing block display and only make it a real block (or spawn it) once you
     * can see it: those markers still hidden, within reach of [e].
     */
    private fun hiddenSecrets(e: Vec3, all: Boolean = false, range: Double = 4.5): List<BlockPos> =
        secretSpots(e, 8.0)
            .filter { (_, kind) -> !kind.contains("Item", true) && !kind.contains("Bat", true) }
            .map { it.first }
            .filter { it !in clickedSecrets && (all || it !in detoured) && hiddenSecret(it) && faceDistance(it, e) <= range }

    /**
     * The secrets known within [range] of [pos] in the room you're in, and what they are: the practice server's markers
     * where it shows them, and the saved list of every room's secrets ([RsaSecrets]) where it doesn't (Hypixel has none).
     */
    private fun secretSpots(pos: Vec3, range: Double): List<Pair<BlockPos, String>> {
        val level = mc.level ?: return emptyList()
        val shown = level.entitiesForRendering().filterIsInstance<net.minecraft.world.entity.Display.BlockDisplay>()
            .filter { it.isCurrentlyGlowing && it.position().distanceTo(pos) < range }
            .map { BlockPos.containing(it.x + 0.01, it.y + 0.01, it.z + 0.01) to markerLabel(it) }
        val saved = Dungeon.currentRoom?.takeIf { !Dungeon.inBoss }?.let { RsaSecrets.of(it) }.orEmpty()
            .filter { (b, _) -> Vec3.atCenterOf(b).distanceTo(pos) < range && shown.none { it.first == b } }
        return shown + saved
    }

    /** Every marker the practice server shows in the room you're in goes into the saved list of where secrets are. */
    private fun recordMarkers() {
        val room = Dungeon.currentRoom ?: return
        val level = mc.level ?: return
        if (Dungeon.inBoss || !Dungeon.inDungeons) return
        level.entitiesForRendering().filterIsInstance<net.minecraft.world.entity.Display.BlockDisplay>()
            .filter { it.isCurrentlyGlowing }
            .forEach { m ->
                val b = BlockPos.containing(m.x + 0.01, m.y + 0.01, m.z + 0.01)
                // (only the room's own: a marker of the room you've just left can still be about)
                if (room.tiles.any { abs(b.x - it.x) <= 16 && abs(b.z - it.z) <= 16 }) RsaSecrets.record(room, b, markerLabel(m))
            }
        RsaSecrets.saveIfChanged()
    }

    /**
     * A practice server shows a secret a tick or so after you land where it can be seen: right after a landing with a
     * marked secret in reach, nothing is decided (dug for, skipped or warped past) until it has had that moment, in ticks
     * and in real time both.
     */
    private fun revealPending(p: net.minecraft.client.player.LocalPlayer) =
        // (one just out of reach counts too: a step or a jump may bring it into reach once it shows)
        (tick - landedTick < REVEAL_GRACE || System.currentTimeMillis() - landedMs < 250) && hiddenSecrets(p.position().add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0), all = true, range = GO_NEARER_RANGE).isNotEmpty()

    /** Where the etherwarp of the ring you're in lands you (feet), or null if it isn't one that lands. */
    private fun ownLanding(): Vec3? {
        val r0 = inNode?.takeIf { it.type == RsaType.ETHERWARP && it.realTarget != null } ?: return null
        val eye = here().add(0.0, RsaEther.warpEye, 0.0)
        val (b, fits) = RsaEther.traverse(eye, eye.add(r0.realTarget!!.subtract(eye).normalize().scale(61.0)))
        return if (b != null && fits) Vec3(b.x + 0.5, b.y + 1.05, b.z + 0.5) else null
    }

    /** No other ring of the route stands nearer [secret] than the one you're in, or where you stand off the rings (from the standing eye). */
    private fun nearestRingTo(secret: BlockPos): Boolean {
        val at = inNode?.realPos ?: mc.player?.position() ?: return false
        fun d(feet: Vec3) = faceDistance(secret, feet.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0))
        val mine = d(at)
        return nodes.none { it !== inNode && d(it.realPos) + 0.5 < mine }
    }

    /** [secret] is in easy reach from [landing] with fewer blocks in the way than from [e] (two at most). */
    private fun betterFromLanding(secret: BlockPos, e: Vec3, landing: Vec3?): Boolean {
        val le = landing?.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0) ?: return false
        if (faceDistance(secret, le) > 4.2) return false
        val there = blocksInWay(le, secret)
        return there <= 2 && there < blocksInWay(e, secret)
    }

    /** Solid blocks on the straight line from [from] to the middle of [target], not counting it. */
    private fun blocksInWay(from: Vec3, target: BlockPos): Int {
        val level = mc.level ?: return 0
        val to = Vec3.atCenterOf(target)
        val steps = (from.distanceTo(to) / 0.1).toInt().coerceAtLeast(1)
        return (0..steps).map { BlockPos.containing(from.lerp(to, it.toDouble() / steps)) }.toSet()
            .count { it != target && !level.getBlockState(it).getCollisionShape(level, it).isEmpty }
    }

    /**
     * A secret the ring you're in waits for that you can't get from here (a practice server won't show it, or it's beyond
     * your reach where RSA's aura reaches further): etherwarp to a ring of the route nearer it, or else to a spot close
     * by that has it in reach and in view, take it there, and carry on with this ring's own warp from there (checked to
     * land on the same block). False if there's no such place.
     */
    private fun detourFor(secret: BlockPos): Boolean {
        val p = mc.player ?: return false
        if (!detoured.add(secret)) return false
        // the ring waiting here must be able to do its own warp from the detour spot too, or you'd be stuck over there
        val r0 = inNode?.takeIf { it.type == RsaType.ETHERWARP && it.realYaw == null && it.realTarget != null } ?: return false
        val here = p.position()
        val goal = Vec3.atCenterOf(secret)
        val eye = here.add(0.0, RsaEther.warpEye, 0.0)
        val t0 = r0.realTarget!!
        fun lands(from: Vec3): BlockPos? {
            val e0 = from.add(0.0, RsaEther.warpEye, 0.0)
            return RsaEther.traverse(e0, e0.add(t0.subtract(e0).normalize().scale(61.0))).let { (b, fits) -> b.takeIf { fits } }
        }
        val onward = lands(r0.realPos) ?: return false
        fun aimInto(block: BlockPos) = aimOnto(block, eye)
        val ring = nodes.filter { it.realPos.distanceTo(here) in 0.75..3.5 && !it.inNode(here) }
            .filter { it.realPos.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0).distanceTo(goal) + 0.75 < here.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0).distanceTo(goal) }
            .filter { lands(it.realPos.add(0.0, 0.05, 0.0)) == onward }
            .minByOrNull { it.realPos.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0).distanceTo(goal) }
        val level = mc.level!!
        // in reach and in view from a spot (nothing between that eye and it but the secret itself), or from up a jump there
        // (a lever in a hole in the ceiling: the jump click takes it once you stand under it)
        val dims = p.getDimensions(net.minecraft.world.entity.Pose.STANDING)
        fun inView(feet: Vec3): Boolean {
            val se = feet.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)
            if (faceDistance(secret, se) <= 4.2) {
                val hit = level.clip(net.minecraft.world.level.ClipContext(se, goal, net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, p))
                if (hit.type != HitResult.Type.BLOCK || hit.blockPos == secret) return true
            }
            return JUMP_RISES.take(5).any { rise ->
                val je = se.add(0.0, rise, 0.0)
                faceDistance(secret, je) <= 4.2 && level.noCollision(p, dims.makeBoundingBox(feet).move(0.0, rise, 0.0)) && reachablePoint(secret, je) != null
            }
        }
        val c = BlockPos.containing(here)
        val spots = BlockPos.betweenClosed(c.offset(-4, -4, -4), c.offset(4, 3, 4)).map { it.immutable() }
            .map { it to Vec3(it.x + 0.5, it.y + 1.0, it.z + 0.5) }
            .filter { (_, feet) -> feet.distanceTo(here) in 0.75..5.0 && inView(feet) }
            .sortedBy { (_, feet) -> feet.distanceTo(here) }
        val ringBlock = BlockPos.containing(r0.realPos.x, r0.realPos.y - 0.2, r0.realPos.z)
        var back = false
        val (to, point) = ring?.let { r -> aimInto(BlockPos.containing(r.realPos.x, r.realPos.y - 0.2, r.realPos.z))?.let { name(r) to it } }
            ?: spots.filter { (_, feet) -> lands(feet.add(0.0, 0.05, 0.0)) == onward }
                .firstNotNullOfOrNull { (b, _) -> aimInto(b)?.let { "the spot on ${b.toShortString()}" to it } }
            // none the ring's warp works from: one you can warp back onto the ring from (two more warps, but the secret)
            ?: spots.filter { (_, feet) -> aimOnto(ringBlock, feet.add(0.0, 0.05 + RsaEther.warpEye, 0.0)) != null }
                .firstNotNullOfOrNull { (b, _) -> aimInto(b)?.let { "the spot on ${b.toShortString()} (and back)" to it } }?.also { back = true }
            ?: run {
                trace("secret: nowhere near ${secret.toShortString()} to take it from (${spots.size} spots have it in reach and view" +
                    (if (spots.isEmpty()) "" else ": ${spots.take(4).joinToString { (b, feet) -> "${b.toShortString()} warp ${if (lands(feet.add(0.0, 0.05, 0.0)) == onward) "goes on" else "doesn't"}, onto it ${if (aimInto(b) != null) "yes" else "no"}" }}") + ")")
                return false
            }
        trace("secret: can't get ${secret.toShortString()} from here; warping to $to next to it")
        val hop = RsaNode(RsaType.ETHERWARP, here, radius = 1.5f, localTarget = point).also { it.realPos = here; it.realTarget = point }
        startNode(hop)
        detourReturn = r0; detourBack = back
        return true
    }

    /** A point of [block] an etherwarp from [eye] lands on it by (you then stand on top of it), or null. */
    private fun aimOnto(block: BlockPos, eye: Vec3): Vec3? {
        val steps = listOf(0.5, 0.3, 0.7, 0.15, 0.85)
        val into = if (RsaEther.isTall(block.below()) && mc.level!!.getBlockState(block).isAir) block.below() else block
        return steps.flatMap { y -> steps.flatMap { x -> steps.map { z -> Vec3(into.x + x, into.y + y, into.z + z) } } }
            .firstOrNull { RsaEther.traverse(eye, eye.add(it.subtract(eye).normalize().scale(61.0))).let { (b, fits) -> b == RsaEther.standBlock(into) && fits } }
    }

    /**
     * Back from a detour: carry on with the waiting ring's own warp from here (it was checked to land the same), or warp
     * back onto that ring when its warp doesn't work from here (it then goes from the ring).
     */
    private fun continueDetour(pos: Vec3): Boolean {
        val r0 = detourReturn ?: return false
        detourReturn = null
        if (detourBack) {
            detourBack = false
            val ringBlock = BlockPos.containing(r0.realPos.x, r0.realPos.y - 0.2, r0.realPos.z)
            val point = aimOnto(ringBlock, pos.add(0.0, RsaEther.warpEye, 0.0)) ?: return false
            trace("secret: done here; warping back onto ${name(r0)}")
            val hop = RsaNode(RsaType.ETHERWARP, pos, radius = 1.5f, localTarget = point).also { it.realPos = pos; it.realTarget = point }
            startNode(hop); runNode(hop)
            return true
        }
        val t = r0.realTarget ?: return false
        trace("secret: done here; going on with ${name(r0)}'s warp from here")
        r0.triggered = true
        val hop = RsaNode(RsaType.ETHERWARP, pos, radius = 1.5f, localTarget = t).also { it.realPos = pos; it.realTarget = t }
        startNode(hop); runNode(hop)
        return true
    }

    /** The label the practice server floats over a secret's marker ("Chest", "Item", "Bat", ...). */
    private fun markerLabel(marker: net.minecraft.world.entity.Entity): String =
        mc.level?.getEntitiesOfClass(net.minecraft.world.entity.Display.TextDisplay::class.java, marker.boundingBox.inflate(1.0, 2.0, 1.0))
            ?.firstOrNull()?.text?.string ?: ""

    /** A marked secret that isn't its secret block yet (the server hasn't shown it). */
    private fun hiddenSecret(pos: BlockPos): Boolean {
        // (what stands in for it until it shows isn't always air: Overgrown Chains' is an oak slab)
        return !isSecret(pos)
    }

    /** The room's own secret count (the action bar): secrets it still has to give, or null if it isn't known. */
    private fun secretsLeft(): Int? {
        // the action bar's count for this room (it's the server's own), else quoi's room data
        val room = Dungeon.currentRoom ?: return null
        if (barRoom === room && barTotal > 0) return barTotal - barFound
        if (room.data.secrets <= 0) return null
        return room.data.secrets - (room.secretsFound ?: 0)
    }

    /** Where the route is: where the last warp still in the air lands (zero ping), else where you stand. */
    private fun here(): Vec3 = inFlight.lastOrNull()?.feet ?: mc.player!!.position()

    /**
     * Zero ping can carry on with [n] before the server has answered: a plain etherwarp, nothing to wait for, and no secret
     * in reach of where you'll stand (those need the crosshair from where you really are).
     */
    private fun chainable(n: RsaNode, at: Vec3): Boolean {
        if (n.type != RsaType.ETHERWARP || n.shouldAwait() || (warpRetries[n] ?: 0) > 0 || tick - boomAt <= 10) return false
        val level = mc.level ?: return false
        val e = at.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)
        // (one the practice server may show at the real landing: waited for there, as it's shown a tick after the landing,
        // and a warp sent on before then went past Supertall's three chests over #39; on Hypixel there are no hidden ones)
        if (hiddenSecrets(e, all = true).isNotEmpty()) return false
        val here = BlockPos.containing(e)
        return BlockPos.betweenClosed(here.offset(-5, -5, -5), here.offset(5, 5, 5)).none {
            it !in clickedSecrets && isSecret(it) && faceDistance(it, e) <= 4.5
        }
    }

    /** Waiting for the real landing: turn for the ring there meanwhile. */
    private fun preAimNext(next: RsaNode, at: Vec3) {
        if (current != null || secretTarget != null) return
        if (next.type != RsaType.BREAK && next.type != RsaType.WAIT && next.type != RsaType.WAIT_BAT) angles(next, at)?.let { aim = it }
    }

    /** A warp carried on from didn't go: forget what was carried on from it and run that ring again the normal way. */
    private fun zeroPingFailed(why: String) {
        val f = inFlight.firstOrNull() ?: return
        trace("zero ping: ${name(f.ring)} didn't go ($why); going on from where you are")
        // (it didn't do its thing, nor the ones sent after it: they run again when you're in them)
        inFlight.forEach { ranThisRun -= it.ring }
        inFlight.clear()
        warpRetries.merge(f.ring, 1, Int::plus)
        if (current != null) stopAction("the warp before it didn't go")
    }

    /**
     * No rotate: take the server's teleport without letting it turn your camera, answered just as the game answers
     * it on this version: from 26.3 one accept that carries the spot and look, before that the accept and then a move. The
     * server is told the look it sent; your real look goes out with the next movement packet. Anything more is a packet the
     * game never sends, once a warp: on 26.3 the old extra move had Hypixel teleport you again a few ticks after landings,
     * and a run with it ended in "Sending packets too fast!".
     */
    private fun takeQuietly(packet: ClientboundPlayerPositionPacket) {
        val p = mc.player ?: return
        val conn = mc.connection ?: return
        val now = net.minecraft.world.entity.PositionMoveRotation.of(p)
        val moved = net.minecraft.world.entity.PositionMoveRotation.calculateAbsolute(now, packet.change(), packet.relatives())
        p.setPos(moved.position())
        p.deltaMovement = moved.deltaMovement()
        val before = net.minecraft.world.entity.PositionMoveRotation(Vec3(p.xo, p.yo, p.zo), Vec3.ZERO, p.yRotO, p.xRotO)
        val old = net.minecraft.world.entity.PositionMoveRotation.calculateAbsolute(before, packet.change(), packet.relatives()).position()
        p.xo = old.x; p.yo = old.y; p.zo = old.z
        p.xOld = old.x; p.yOld = old.y; p.zOld = old.z
        //? if >=26.3 {
        /*conn.send(net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket(packet.id(), moved.position().x, moved.position().y, moved.position().z, moved.yRot(), moved.xRot()))
        *///?} else {
        conn.send(net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket(packet.id()))
        conn.send(net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.PosRot(p.x, p.y, p.z, moved.yRot(), moved.xRot(), false, false))
        //?}
        // (and what the game does after answering: block guesses from before the teleport are done with; from 26.3 mining too)
        mc.level?.blockStatePredictionHandler?.onTeleport()
        //? if >=26.3 {
        /*mc.gameMode?.stopDestroyBlock()
        *///?}
        p.yRotLast = moved.yRot(); p.xRotLast = moved.xRot()
    }

    /** Something here could still count as a secret: an item to pick up close by, or a bat about. */
    private fun secretMightCount(): Boolean {
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity::class.java, p.boundingBox.inflate(3.0)).isNotEmpty() ||
            level.getEntitiesOfClass(Bat::class.java, p.boundingBox.inflate(8.0)).any { it.isAlive }
    }

    /**
     * While a warp is in the air, start turning for the ring you'll land in (its look from the landing spot), so the
     * turn is done by the time you land. The look is worked out again once you're there.
     */
    private fun preAim(landing: BlockPos, from: RsaNode) {
        if (mc.level == null) return
        // the server puts you 1.05 above the block you warp onto (a slab too: you then drop onto it); the ring is
        // where you end up standing
        val stand = standingOn(landing)
        val at = Vec3(landing.x + 0.5, landing.y + 1.05, landing.z + 0.5)
        val next = pick(nodes.filter { it !== from && (it.inNode(stand) || it.inNode(at)) && it.type != RsaType.WAIT && it.type != RsaType.WAIT_BAT }) ?: return
        // its item in hand while the warp is in the air (the warp's own use went out already): no tick of its own for the
        // swap once you land. The breaker for a break ring, TNT for a boom, the Hyperion for a bat; a warp keeps the AOTV
        itemFor(next)?.takeIf { !holding(it) }?.let { item ->
            (0..8).firstOrNull { isItem(item, mc.player!!.inventory.getItem(it)) }?.let { slot ->
                SwapManager.ensureSelectedSlot(slot); trace("swapping ahead for ${name(next)}")
            }
        }
        // (a break with an AOTV or item use after it on the same spot: that one's look, so the camera is there before the
        // mining moves it and goes back to it after, for the AOTV: Cathedral's #54/#55, Overgrown Chains' #9/#10)
        val look = if (next.type == RsaType.BREAK) useAfterBreak(next, at) ?: return else next
        aim = angles(look, at) ?: return
        trace("turning ahead for ${name(look)}")
    }

    /** A step onto the nearest dropped item a couple of blocks off, if the way to it is clear; once for each item. */
    private fun stepToItem(p: net.minecraft.client.player.LocalPlayer): Boolean {
        val level = mc.level ?: return false
        val item = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity::class.java, p.boundingBox.inflate(3.0, 1.5, 3.0))
            .filter { it.isAlive && it.id !in itemsStepped }.minByOrNull { it.distanceToSqr(p) } ?: return false
        itemsStepped += item.id
        val q = Vec3(item.x, p.y, item.z)
        val flip = stepSide(p.position(), q) ?: return false
        trace("secret: ${item.item.hoverName.string} lying ${"%.2f".format(q.distanceTo(p.position()))} away; stepping onto it")
        beginStep(q, flip); steppedOff = inNode
        return true
    }

    /** The AOTV or item use ring on [br]'s spot that runs after it, if any. */
    private fun useAfterBreak(br: RsaNode, at: Vec3): RsaNode? =
        nodes.firstOrNull { it !== br && (it.type == RsaType.AOTV || it.type == RsaType.USE) && !it.triggered && it !in ranThisRun && it.inNode(at) && it.realDir != null }

    /**
     * Dropping (a boom under your feet, an AOTV into a hole) with a ring in the column below: turn for its look on the
     * way down, so it can go as soon as you're in it. True if there is such a ring.
     */
    private fun fallAim(list: List<RsaNode>, pos: Vec3): Boolean {
        val below = list.filter { n ->
            val dx = n.realPos.x - pos.x; val dz = n.realPos.z - pos.z
            !n.triggered && n !in ranThisRun && dx * dx + dz * dz <= n.radius * n.radius && n.realPos.y < pos.y && pos.y - n.realPos.y < 8
        }
        val top = below.maxOfOrNull { it.realPos.y } ?: run { fallAiming = false; return false }
        val next = below.filter { it.realPos.y >= top - 0.01 }.sortedByDescending { it.runPriority }
            .firstOrNull { it.type != RsaType.WAIT && it.type != RsaType.WAIT_BAT } ?: return true
        if (next.type == RsaType.BREAK) return true
        val look = angles(next, next.realPos.add(0.0, 0.05, 0.0)) ?: return true
        if (!fallAiming) trace("falling onto ${name(next)}; turning for it")
        aim = look; fallAiming = true
        return true
    }

    private fun counted(r: RsaNode?, what: String) {
        trace("secret counted: $what (${r?.let(::name)} ${r?.awaits?.let { "${it.collected}/${it.secrets}" } ?: "no await"})")
    }

    /** The ring a secret counts for: the one here still waiting for secrets (a higher ring at the same spot may be running). */
    private fun creditRing(): RsaNode? {
        val pos = mc.player?.position() ?: return realNode
        return nodes.filter { it.inNode(pos) && !it.triggered && it.awaits?.let { a -> a.secrets > a.collected } == true }
            .maxByOrNull { it.runPriority } ?: realNode
    }

    /** Which of the rings you're in runs: RSA's priority; on Ashfall routes the next in file order after the last one done. */
    private fun pick(cands: List<RsaNode>): RsaNode? {
        if (cands.isEmpty()) return null
        if (!ashfall) return cands.maxByOrNull { it.runPriority }
        return cands.filter { it.order > ashfallLast }.ifEmpty { cands }.maxByOrNull { it.runPriority }
    }

    /** The next aimed ring at [at] (not [except], not a wait or a dig), its look from there: turn for it ahead of time. */
    private fun nextAimAt(at: Vec3, except: RsaNode?): Pair<Float, Float>? {
        val next = pick(nodes.filter { it !== except && !it.triggered && it.inNode(at) && it.type != RsaType.WAIT && it.type != RsaType.WAIT_BAT }) ?: return null
        if (next.type == RsaType.BREAK) return useAfterBreak(next, at)?.let { angles(it, at) }
        return angles(next, at)
    }

    private fun breakdown(m: Map<String, Int>) = if (m.isEmpty()) "" else ": " + m.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" }

    /** Counts this tick against why it didn't act; notes anything stuck; ends a run after 3 s with nothing to do. */
    private fun account() {
        if (why != lastWhy) {
            lastWhy = why; whySince = tick
        } else if (runStart >= 0 && why == "not in a ring" && tick - whySince == 10) mc.player?.let { p ->
            // half a second with no ring under you (not a drop onto the next one): off the route
            val near = nodes.minByOrNull { it.realPos.distanceToSqr(p.position()) }
            trace("off the route: no ring here; nearest ${near?.let(::name)} ${near?.realPos?.distanceTo(p.position())?.let { "%.1f".format(it) }} away")
        } else if (tick - whySince == 40 && why != "not in a ring" && why != "idle" && why != "no route here" && why != "off" && runStart >= 0)
            trace("stuck: $why for 2 s (${current?.let(::name) ?: inNode?.let(::name)})")
        if (runStart < 0) return
        runWhy.merge(why, 1, Int::plus)
        if (current != null) actionWhy.merge(why, 1, Int::plus)
        // (looking for the way to the next part of the route, or on it, is still the run)
        // (nor while you're still falling: a drop through cobwebs takes seconds, and the route goes on where you land)
        val falling = mc.player?.let { !it.onGround() && it.deltaMovement.y < -0.005 } == true
        val busy = current != null || teleportFrom != null || secretTarget != null || navSearching || navHops != null || stepTarget != null ||
            falling || why != "not in a ring" && why != "idle" && why != "no route here"
        if (!busy && tick - runLastAction > 60) endRun("nothing to do for 3 s")
    }

    private fun endRun(reason: String) {
        if (runStart < 0) return
        val total = runLastAction - runStart
        trace("RUN ${runRoom}: ${total} ticks (${"%.1f".format(total / 20.0)} s) to the last action, $runActions actions, $runWarps warps, " +
            "$runSecrets secrets clicked; ended: $reason; ticks by reason${breakdown(runWhy)}")
        runStart = -1; runWhy.clear()
    }

    /** Forget the secret being gone for: you left its ring, or the route stopped. */
    private fun dropSecret() {
        if (secretTarget == null && barBlock == null && boomBlock == null) return
        secretTarget = null; barBlock = null; boomBlock = null; jumpClick = null
        if (current == null) { aim = null; turned = false; motion = null; limiter = null }
        releaseAttack()
    }

    private fun stopAction(reason: String) {
        dropSecret()
        current?.let { trace("stop ${name(it)}: $reason (${actionTicks} ticks${breakdown(actionWhy)})") }
        // (stopped before it did its thing: it may run again when you're back in it)
        current?.let { ranThisRun -= it }
        if (current != null && nodes.indexOf(current!!) < 0) warpGoal = null // an abandoned recovery warp
        current = null; aim = null; motion = null; limiter = null; turned = false; restoreLook = null; jumpWarp = null; crouchWarp = null
        releaseAttack(); mineBlock = null
    }

    /** Finished this ring; the next one is picked up on the next tick (or after the warp lands). */
    private fun done(reason: String) {
        why = "act"
        val n = current
        trace("done ${n?.let(::name)}: $reason (${actionTicks} ticks${breakdown(actionWhy)})")
        jumpWarp = null; crouchWarp = null
        if (n?.type == RsaType.BREAK) { restoreLook = arrivalLook; restoreAt = mc.player?.position(); arrivalLook = null; lastBreak = n }
        runActions++; runLastAction = tick
        if (n?.type == RsaType.ETHERWARP || n?.type == RsaType.AOTV) runWarps++
        lastActionTick = tick
        current = null; aim = null; motion = null; limiter = null; turned = false
        releaseAttack(); mineBlock = null
        // not a teleport: the next ring here starts turning now rather than next tick
        if (n != null && n.type != RsaType.ETHERWARP && n.type != RsaType.AOTV) mc.player?.let { p -> aim = nextAimAt(p.position(), n) }
    }

    private fun runNode(n: RsaNode) {
        val player = mc.player ?: return
        if (++actionTicks > 100) { modMessage("RSA Routes: ${name(n)} took too long; skipped."); done("timeout"); return }
        // after mining, back to the look you arrived with, before an AOTV or an item use (their look is what counts);
        // every other ring aims at its own target, so it turns straight there
        if (restoreLook != null) {
            // only right where you mined; a wait or a look in between keeps it for the AOTV/use after
            val here = restoreAt?.let { player.position().distanceTo(it) <= 1.0 } == true
            if (!here || n.type !in setOf(RsaType.AOTV, RsaType.USE, RsaType.WAIT, RsaType.WAIT_BAT, RsaType.LOOK, RsaType.BREAK)) restoreLook = null
        }
        // (one with its own look turns straight to it from where the mining left the camera: Cathedral's camera went back
        // up to the look it arrived with, then down again to aotv#55's, through the hole it had just mined)
        val restoring = restoreLook != null && (n.type == RsaType.AOTV || n.type == RsaType.USE) && n.realDir == null
        // aim first: the camera turns while the item swaps and the crouch settles
        if (restoring) aim = restoreLook
        else if (n.type != RsaType.BREAK && n.type != RsaType.WAIT && n.type != RsaType.WAIT_BAT) angles(n)?.let { aim = it }
        if (resyncStep == 1) {
            why = "resync"
            val away = if (player.inventory.selectedSlot == 8) 7 else 8
            if (SwapManager.ensureSelectedSlot(away).success) resyncStep = 2
            return
        }
        if (resyncStep == 2) resyncStep = 0

        when (n.type) {
            // Ashfall: wait N ticks (a "waitsecret" is a wait whose secrets are counted as awaits before it starts)
            RsaType.WAIT -> { why = "route wait"; if (actionTicks >= n.ticks) done("waited"); return }
            // Ashfall: wait until the bat dies (the Hyperion before it should get it), at most 3 s
            RsaType.WAIT_BAT -> {
                why = "bat wait"
                val batNear = mc.level!!.getEntitiesOfClass(Bat::class.java, player.boundingBox.inflate(12.0)).any { it.isAlive }
                when {
                    lastBatTick >= n.lastTick -> done("bat dead")
                    !batNear -> done("no bat near")
                    actionTicks > 60 -> done("no bat death")
                }
                return
            }
            else -> {}
        }

        // item first, like RSA's reserveSwap
        val item = itemFor(n)
        if (item != null && !holding(item)) {
            val slot = (0..8).firstOrNull { isItem(item, player.inventory.getItem(it)) }
                ?: run { modMessage("RSA Routes: no ${item.joinToString("/")} in your hotbar for ${name(n)}."); done("missing item"); return }
            why = "swap item"
            SwapManager.ensureSelectedSlot(slot)
            return
        }
        if (!SwapManager.ensureSelectedSlot(player.inventory.selectedSlot).success) { why = "swap settling"; return }

        when (n.type) {
            RsaType.BREAK -> { runBreak(n); return }
            RsaType.BOOM -> {
                val block = boomTargetBlock(n)
                if (mc.level!!.getBlockState(block).isAir) { trace("${name(n)}: ${block.toShortString()} is air (aim point ${fmt(n.realTarget!!)}, eye ${fmt(player.eyePosition)})"); done("already blown"); return }
            }
            RsaType.BAT -> {
                val bats = mc.level!!.getEntitiesOfClass(Bat::class.java, AABB(player.position(), player.position()).inflate(24.0)).filter { it.isAlive }
                val near = bats.any { it.distanceToSqr(player.position()) < 100 }
                // RSA waits in the ring for a bat to come close; three seconds at most here, nearly five while one flies
                // about further off (they wander back: Water's went from 9 to 15 away and back to 7 within four seconds;
                // under the ring's 100-tick limit)
                if (!near) {
                    why = "bat: none near"
                    if (actionTicks > (if (bats.isEmpty()) 60 else 95)) {
                        // (a chase's swing it flew off from: once more, back by the ring)
                        if (bats.isNotEmpty()) batMissed = if (nodes.indexOf(n) >= 0) n else batChaseFor
                        batChaseFor = null
                        done("no bat came near")
                    }
                    return
                }
            }
            else -> {}
        }

        // after mining, back to the look you arrived with first
        if (restoring) restoreLook?.let { back ->
            aim = back
            if (!holdAim(player, back)) { why = "look back: turn"; return }
            if (yawDiff(player.yRotLast, back.first) > 0.001f || abs(player.xRotLast - back.second) > 0.001f) { why = "look back: send"; return }
            trace("look restored to $back")
            restoreLook = null; turned = false; motion = null; limiter = null
            angles(n)?.let { aim = it }
            return
        }

        // a crouch warp (Crouch eye Animated): its own moves (stand, turn, crouch, and it goes k ticks into the crouch)
        crouchWarp?.takeIf { it.n === n }?.let { cw -> crouchWarpStep(player, n, cw); return }
        // sneak state the server knows about (RSA: lastSentInput; for warps the crouch must have settled)
        val uncrouched = jumpUncrouched(player, n)
        val sneak = if (uncrouched) false else wantsSneak(n)
        if (sneak != null && player.lastSentInput.shift != sneak) { why = if (sneak) "crouch input" else "uncrouch input"; return }
        // (Crouch eye Animated: till the eye is within 0.011 of 1.27, so the warp goes where it would from a crouch of any length)
        if (n.type == RsaType.ETHERWARP && crouched < (if (animatedCrouch) 5 else 2) && !uncrouched) {
            // (no crouching where you are, inside a chest a warp put you in, say: this warp can't go)
            if (actionTicks > 20) {
                trace("${name(n)} can't work from here: you can't crouch here")
                warpRetries[n] = 3; done("can't crouch"); navHops = null; navRing = null; navSpot = null
                // (out of what you're stuck in, onto the nearest spot you fit)
                val at = player.position()
                (-6..6).flatMap { i -> (-6..6).map { j -> at.add(i * 0.2, 0.0, j * 0.2) } }.filter { it.distanceTo(at) in 0.3..1.3 && standable(it) }
                    .minByOrNull { it.distanceTo(at) }?.let { q -> trace("stepping out to ${fmt(q)}"); beginStep(q, false) }
                return
            }
            why = "crouch settle"; return
        }
        // right after a boom the blast hasn't reached your client: where the warp lands can't be checked until it has
        if (n.type == RsaType.ETHERWARP && tick - boomAt <= 10 && boomedBlock?.let { b -> !mc.level!!.getBlockState(b).isAir && warpPassesNear(n, b) } == true) { why = "boom settling"; return }

        val want = angles(n) ?: run { done("no aim"); return }
        aim = want
        // already looking there (turned ahead while the warp flew): no need to wait for a frame
        if (!turned && yawDiff(player.yRot, want.first) < 0.05f && abs(player.xRot - want.second) < 0.05f) turned = true
        // an etherwarp goes as soon as the look the server already has (and the camera) lands it on its block, like
        // clicking the moment the crosshair is on it; anything else waits for its exact look to be sent
        val onIt = n.type == RsaType.ETHERWARP && sentWarpLands(player, n)
        if (!onIt) {
            if (!holdAim(player, want)) { why = "turn"; return }
            if (yawDiff(player.yRotLast, want.first) > 0.001f || abs(player.xRotLast - want.second) > 0.001f) { why = "send rotation"; return }
        }

        when (n.type) {
            RsaType.ETHERWARP -> {
                // (never uncrouched: that would be a plain teleport)
                if ((!onIt || uncrouched) && jumpWarp?.n === n) { jumpStep(player, n); return }
                if (!onIt && ewWait === n) { why = "warp: wait to land"; return }
                ringStep?.takeIf { it.first === n }?.let { (_, q, started) ->
                    if (!started) { ringStep = Triple(n, q, true); beginStep(q, stepSide(player.position(), q) ?: false); why = "warp: step to line it up"; return }
                    if (stepTarget != null) { why = "warp: step to line it up"; return }
                    // there: the look is worked out again from this spot (it lands from here now)
                    ringStep = null; ewFix = null
                    why = "warp: lined up"; return
                }
                val eye = here().add(0.0, RsaEther.warpEye, 0.0)
                val (landed, fits) = RsaEther.traverse(eye, eye.add(player.getViewVector(1f).scale(61.0)))
                trace("etherwarp ${name(n)} aim=$want lands=$landed fits=$fits target=${routeBlock(n, eye)}")
                // a recovery warp keeps the goal (and the ring it counts against) it was started with
                if (nodes.indexOf(n) >= 0) warpGoal = n to (routeBlock(n, eye) ?: RsaEther.standBlock(RsaEther.landingBlock(eye, n.realTarget!!)))
                warpPredicted = landed.takeIf { fits }
                val standing = BlockPos.containing(here().x, here().y - 0.2, here().z)
                if (landed != null && (landed == standing || landed == standing.below())) {
                    trace("${name(n)} can't work from here: it would land on the block you stand on (warp eye ${RsaEther.warpEye})")
                    warpRetries[n] = 3
                    done("can't work from here")
                    return
                }
                use()
                // (right after a boom the blast hasn't reached your client yet, so where it lands can't be told: wait for it)
                if (zeroPing && landed != null && fits && (warpRetries[n] ?: 0) == 0 && nodes.indexOf(n) >= 0 && tick - boomAt > 10) {
                    // zero ping: on from where it lands right away; the server's answer is taken when it comes
                    inFlight.addLast(InFlight(Vec3(landed.x + 0.5, landed.y + 1.05, landed.z + 0.5), n, tick))
                    warpGoal = null
                    done("etherwarp used (zero ping)")
                    preAim(landed, n)
                } else {
                    teleportFrom = player.position(); teleportWait = 15; teleported = false
                    done("etherwarp used")
                    preAim(warpPredicted ?: routeBlock(n, eye) ?: RsaEther.landingBlock(eye, n.realTarget!!), n)
                }
            }
            RsaType.AOTV -> {
                trace("aotv ${name(n)} aim=$want")
                warpGoal = null
                use()
                teleportFrom = player.position(); teleportWait = 15; teleported = false
                done("aotv used")
            }
            RsaType.USE, RsaType.BAT -> {
                trace("${n.type.id} ${name(n)} aim=$want item=${player.mainHandItem.skyblockId}")
                if (n.type == RsaType.BAT) mc.level!!.getEntitiesOfClass(Bat::class.java, player.boundingBox.inflate(24.0)).filter { it.isAlive }
                    .takeIf { it.isNotEmpty() }?.let { bs -> trace("bats ${bs.joinToString { "%.1f".format(it.distanceTo(player)) }} away as it swings") }
                if (player.mainHandItem.skyblockId in WITHER_BLADES) bladeAt = tick
                if (n.type == RsaType.BAT) batChaseFor = null
                use(); done("used")
            }
            RsaType.BOOM -> {
                val hit = player.pick(player.blockInteractionRange(), 1f, false) as? BlockHitResult
                val target = boomTargetBlock(n)
                if (hit != null && hit.type == HitResult.Type.BLOCK) {
                    Recorders.noteUse()
                    mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                } else use()
                boomAt = tick; boomedBlock = target
                trace("boom ${name(n)} target=$target crosshair=${hit?.blockPos}")
                done("boomed")
            }
            RsaType.LOOK -> done("looked")
            else -> {}
        }
    }

    private fun use() {
        Recorders.noteUse()
        mc.gameMode?.useItem(mc.player!!, InteractionHand.MAIN_HAND)
    }

    // ---------------- break: RSA's blocks, mined for real

    private fun eye() = mc.player!!.let { it.position().add(0.0, it.eyeHeight.toDouble(), 0.0) }

    /** RSA InteractUtils.faceDistance: from the eye to the nearest point of the block. */
    private fun faceDistance(b: BlockPos, eye: Vec3): Double {
        val dx = maxOf(b.x - eye.x, 0.0, eye.x - (b.x + 1)); val dy = maxOf(b.y - eye.y, 0.0, eye.y - (b.y + 1)); val dz = maxOf(b.z - eye.z, 0.0, eye.z - (b.z + 1))
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    /**
     * [w]'s warp from where you stand (the crouched eye at its target, the look its warp starts from) lands on the block it's
     * meant to and you fit there, by Noamm's etherwarp check (quoi's Etherwarp Overlay: what a warp goes through, where it
     * lands, whether you fit) and RSA's (what the warp search here goes by) both. Never when the warp is aimed into a block
     * break ring [br] takes away: it's meant to go on through that hole (Grass Ruin).
     */
    private fun warpFitsNow(w: RsaNode, br: RsaNode): Boolean {
        val p = mc.player ?: return false
        val t = w.realTarget ?: return false
        val eye = p.position().add(0.0, RsaEther.warpEye, 0.0)
        val target = routeBlock(w, eye) ?: return false
        val list = br.realBlocks.toSet()
        if (BlockPos.containing(t) in list || target in list || RsaEther.landingBlock(eye, t) in list) return false
        val end = eye.add(t.subtract(eye).normalize().scale(61.0))
        val noamm = quoi.utils.skyblock.item.TeleportUtils.traverseVoxels(eye, end, true)
        val (b, fits) = RsaEther.traverse(eye, end)
        return noamm.succeeded && noamm.pos?.let { RsaEther.standBlock(it) } == target && b == target && fits
    }

    /**
     * The block of break ring [br] that [w]'s warp from where you stand runs into first (Noamm's etherwarp check), or the
     * one over where it lands that leaves you no room: the next to mine, so the warp is cleared before anything else.
     */
    private fun warpBlocker(w: RsaNode, br: RsaNode): BlockPos? {
        val p = mc.player ?: return null
        val level = mc.level ?: return null
        val t = w.realTarget ?: return null
        val eye = p.position().add(0.0, RsaEther.warpEye, 0.0)
        val list = br.realBlocks.toSet()
        val hit = quoi.utils.skyblock.item.TeleportUtils.traverseVoxels(eye, eye.add(t.subtract(eye).normalize().scale(61.0)), true).pos ?: return null
        if (hit in list) return hit
        val target = routeBlock(w, eye) ?: return null
        // (a break ring with nothing on it, on the spot of a warp ring: RSA breaks nothing there, so what that warp runs into
        // before where it's meant to land is what the ring was put there for. Rails' #44: a terracotta and a stair just
        // beside #45, whose warp runs into them from every eye height)
        if (list.isEmpty() && hit != target && RsaEther.standBlock(hit) != target && hit !in crypts) return hit
        if (RsaEther.standBlock(hit) != target) return null
        return listOf(target.above(), target.above(2)).firstOrNull { it in list && !level.getBlockState(it).getCollisionShape(level, it).isEmpty }
    }

    private fun runBreak(n: RsaNode) {
        val level = mc.level ?: return
        val e = eye()
        val target = mineBlock?.takeIf { !level.getBlockState(it).isAir }
        if (target == null) {
            releaseAttack()
            // RSA: solid blocks within reach; done once there are none left
            mineQueue.removeAll { level.getBlockState(it).getShape(level, it).isEmpty || !canInstantMine(level.getBlockState(it)) || it in failedMines }
            // the ring's own warp already goes through and you fit where it lands: the rest of its blocks stay
            breakWarp?.takeIf { mineQueue.any { b -> b !in breakKeep } && warpFitsNow(it, n) }?.let { w ->
                val left = mineQueue.filter { it !in breakKeep }
                mineQueue.removeAll(left)
                trace("${name(n)}: ${name(w)}'s warp already lands and fits; ${left.size} left standing (${left.joinToString { it.toShortString() }})")
            }
            // the shortest turn first among blocks in view, each by its point nearest the crosshair (a row of them goes in
            // one sweep, the crosshair just stepping over the edge into the next); a hidden one gets what's in front of it
            // mined
            val p0 = mc.player!!
            val inReach = mineQueue.filter { faceDistance(it, e) <= 4.5 }
            // (the block the ring's own warp runs into first, if it's in view: mined before the rest)
            val blocker = breakWarp?.let { warpBlocker(it, n) }?.takeIf { it in inReach }?.let { b -> minePoint(b, e)?.let { pt -> b to pt } }
            // (better still: the look that lines up the most of them one behind another, so there's no turn between them)
            val lined = if (blocker != null) null else alignedLine(inReach, e)
            val best = blocker ?: lined?.let { (b, pt) -> b to pt } ?: inReach.mapNotNull { b -> minePoint(b, e)?.let { pt -> Triple(b, pt, RsaEther.angles(pt.x - e.x, pt.y - e.y, pt.z - e.z)) } }
                .minByOrNull { (_, _, a) -> yawDiff(p0.yRot, a.first) + abs(p0.xRot - a.second) }?.let { (b, pt, _) -> b to pt }
            val next = best?.first ?: inReach.firstOrNull()
            if (next == null) {
                // (all mined, and the ring's own warp from where you really stand still runs into one of its blocks: that
                // one too, rather than a warp into it)
                val extra = breakWarp?.let { warpBlocker(it, n) }?.takeIf { it !in failedMines && faceDistance(it, e) <= 4.5 && canInstantMine(level.getBlockState(it)) }
                if (extra != null && extra !in mineQueue) { mineQueue += extra; trace("${name(n)}: ${breakWarp?.let(::name)}'s warp from here still runs into ${extra.toShortString()}; mining it too"); return }
                done("blocks broken"); return
            }
            mineQueue.remove(next)
            mineBlock = next; minePt = best?.second; minePtFor = next.takeIf { best != null }
            mineTicks = 0; mineNoHit = 0; lastHitBlock = null; turned = false; motion = null; limiter = null
            trace("mine $next")
        }
        val block = mineBlock!!
        val point = minePointKept(block, e)
        if (point == null) {
            // hidden: mine what's in the way first (grass on top, a block in front), if the breaker can
            val p = mc.player!!
            val hit = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(block), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            val blocker = hit.blockPos.immutable()
            // (a block that isn't on the ring's list never gets mined out from under you)
            val underFoot = blocker.y < p.y && blocker !in n.realBlocks && kotlin.math.abs(blocker.x + 0.5 - p.x) < 0.8 && kotlin.math.abs(blocker.z + 0.5 - p.z) < 0.8
            if (hit.type == HitResult.Type.BLOCK && blocker != block && !underFoot && blocker !in failedMines && faceDistance(blocker, e) <= 4.5 && canInstantMine(level.getBlockState(blocker))) {
                trace("mine ${level.getBlockState(blocker).block.name.string} at ${blocker.toShortString()} first (in front of $block)")
                mineQueue.add(0, block)
                mineBlock = blocker; mineTicks = 0; turned = false; motion = null; limiter = null
                return
            }
            trace("mine skip $block (can't be reached from here)")
            mineBlock = null
            return
        }
        aim = RsaEther.angles(point.x - e.x, point.y - e.y, point.z - e.z)
        why = if (turned) "mine: break" else "mine: turn"
        if (turned && lastHitBlock != block && ++mineNoHit > 6) { trace("mine skip $block (the crosshair won't land on it)"); failedMines += block; mineBlock = null; return }
        if (++mineTicks > 40) { trace("mine skip $block (didn't break)"); failedMines += block; mineBlock = null; return }
    }

    /** Called before Minecraft handles the attack key: hold it while the crosshair is on the block being mined. */
    @JvmStatic
    fun updateMiningInput() {
        val block = if (current?.type == RsaType.BREAK) mineBlock else barBlock
        if (!enabled || block == null || mc.gui.screen() != null) { releaseAttack(); return }
        val p = mc.player ?: return
        val breakerIn = (0..8).firstOrNull { p.inventory.getItem(it).skyblockId == "DUNGEONBREAKER" }
        if (breakerIn != null && p.inventory.selectedSlot != breakerIn) { releaseAttack(); return }
        // mid-turn is fine once the rotation the server already has is on the block too (it sees you looking at it)
        if (!turned) {
            val eye = p.eyePosition
            val sent = mc.level!!.clip(net.minecraft.world.level.ClipContext(eye, eye.add(lookDir(p.yRotLast, p.xRotLast).scale(p.blockInteractionRange())),
                net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            if (sent.type != HitResult.Type.BLOCK || sent.blockPos != block) { releaseAttack(); return }
        }
        holdAim(p)
        mc.hitResult = p.pick(p.blockInteractionRange(), 1f, false)
        val hit = mc.hitResult as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK || hit.blockPos != block) { releaseAttack(); return }
        // a fresh click for every block, like clicking each one yourself (a held key only keeps mining while the game
        // has the mouse, and the next block in the way would never get hit)
        if (attackHeld && lastHitBlock != block) releaseAttack()
        if (!attackHeld) { KeyMapping.click(mc.options.keyAttack.key); attackHeld = true; lastHitBlock = block; lastHitTick = tick }
        mc.options.keyAttack.isDown = true
    }

    private fun releaseAttack() {
        if (attackHeld) mc.options.keyAttack.isDown = false
        attackHeld = false
    }

    /**
     * A point of [block] the crosshair reaches from [eye] within reach: its middle if that's in view, otherwise the
     * nearest visible point (the block you stand on often hides the middle of the one being mined under it).
     */
    /**
     * The crosshair from [eye] toward [pt] lands on [block] within your reach, with a margin: looks a little up, down, left
     * and right of it land on it too, so a line that just grazes a corner (exact diagonals) doesn't count.
     */
    private fun inViewAt(block: BlockPos, eye: Vec3, pt: Vec3): Boolean {
        val level = mc.level ?: return false
        val p = mc.player ?: return false
        val reach = p.blockInteractionRange()
        if (eye.distanceTo(pt) > reach) return false
        fun ray(dir: Vec3): Boolean {
            val hit = level.clip(net.minecraft.world.level.ClipContext(eye, eye.add(dir.scale(reach)), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            return hit.type == HitResult.Type.BLOCK && hit.blockPos == block
        }
        val dir = pt.subtract(eye).normalize()
        val side = dir.cross(Vec3(0.0, 1.0, 0.0)).let { if (it.lengthSqr() < 1e-6) Vec3(1.0, 0.0, 0.0) else it.normalize() }
        val up = side.cross(dir).normalize()
        val m = 0.004
        return ray(dir) && listOf(up, up.scale(-1.0), side, side.scale(-1.0)).all { ray(dir.add(it.scale(m)).normalize()) }
    }

    /**
     * Where on [block] to mine it: where the crosshair already is if that's on it (no turn at all), otherwise the point of
     * it in view nearest the crosshair (or nearest [toward], the line being dug, so the camera heads along it and the
     * blocks behind are a small turn on), a little in from its edges, so going from block to block is the smallest turn.
     * Its reachable point if no face point is in view; null if none of it is.
     */
    private fun minePoint(block: BlockPos, eye: Vec3, toward: Vec3? = null): Vec3? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        val reach = p.blockInteractionRange()
        val now = level.clip(net.minecraft.world.level.ClipContext(eye, eye.add(lookDir(p.yRot, p.xRot).scale(reach)), net.minecraft.world.level.ClipContext.Block.OUTLINE,
            net.minecraft.world.level.ClipContext.Fluid.NONE, p))
        if (now.type == HitResult.Type.BLOCK && now.blockPos == block && inViewAt(block, eye, now.location)) return now.location
        val look = toward ?: lookDir(p.yRot, p.xRot)
        val shape = level.getBlockState(block).getShape(level, block)
        val box = if (shape.isEmpty) AABB(block) else shape.bounds().move(block)
        fun along(lo: Double, hi: Double): List<Double> { val m = minOf(0.12, (hi - lo) / 4); return (0..4).map { lo + m + (hi - lo - 2 * m) * it / 4.0 } }
        // (the faces turned toward you)
        val pts = ArrayList<Vec3>()
        for (x in listOfNotNull(box.minX.takeIf { eye.x < it }, box.maxX.takeIf { eye.x > it })) along(box.minY, box.maxY).forEach { y -> along(box.minZ, box.maxZ).forEach { z -> pts += Vec3(x, y, z) } }
        for (y in listOfNotNull(box.minY.takeIf { eye.y < it }, box.maxY.takeIf { eye.y > it })) along(box.minX, box.maxX).forEach { x -> along(box.minZ, box.maxZ).forEach { z -> pts += Vec3(x, y, z) } }
        for (z in listOfNotNull(box.minZ.takeIf { eye.z < it }, box.maxZ.takeIf { eye.z > it })) along(box.minX, box.maxX).forEach { x -> along(box.minY, box.maxY).forEach { y -> pts += Vec3(x, y, z) } }
        return pts.filter { eye.distanceTo(it) <= reach }.sortedByDescending { it.subtract(eye).normalize().dot(look) }
            .firstOrNull { inViewAt(block, eye, it) } ?: reachablePoint(block, eye)
    }

    /**
     * The look that runs through the most of [blocks] one behind another (nothing else in front of them, nothing it would
     * mine that isn't one of them), ties to the smallest turn: the first block on it and the point to aim at. Mined front
     * to back, each next one is already under the crosshair when the one in front of it goes (no turn between them).
     * Null if none of them is in view.
     */
    private fun alignedLine(blocks: List<BlockPos>, eye: Vec3): Pair<BlockPos, Vec3>? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        val reach = p.blockInteractionRange()
        val look = lookDir(p.yRot, p.xRot)
        val set = blocks.toSet()
        // the blocks a look meets in a row, all of them on the list, up to your reach
        fun run(dir: Vec3): List<BlockPos> = blocksOnLine(eye, eye.add(dir.scale(reach)), BlockPos(0, -999, 0))?.takeWhile { it in set }.orEmpty()
        // (where you look now first: free if it's on one already)
        val dirs = listOf(look) + blocks.flatMap { b ->
            val shape = level.getBlockState(b).getShape(level, b)
            val box = if (shape.isEmpty) AABB(b) else shape.bounds().move(b)
            fun along(lo: Double, hi: Double): List<Double> { val m = minOf(0.15, (hi - lo) / 4); return (0..3).map { lo + m + (hi - lo - 2 * m) * it / 3.0 } }
            val pts = ArrayList<Vec3>()
            for (x in listOfNotNull(box.minX.takeIf { eye.x < it }, box.maxX.takeIf { eye.x > it })) along(box.minY, box.maxY).forEach { y -> along(box.minZ, box.maxZ).forEach { z -> pts += Vec3(x, y, z) } }
            for (y in listOfNotNull(box.minY.takeIf { eye.y < it }, box.maxY.takeIf { eye.y > it })) along(box.minX, box.maxX).forEach { x -> along(box.minZ, box.maxZ).forEach { z -> pts += Vec3(x, y, z) } }
            for (z in listOfNotNull(box.minZ.takeIf { eye.z < it }, box.maxZ.takeIf { eye.z > it })) along(box.minX, box.maxX).forEach { x -> along(box.minY, box.maxY).forEach { y -> pts += Vec3(x, y, z) } }
            pts.filter { eye.distanceTo(it) <= reach }.map { it.subtract(eye).normalize() }
        }
        val best = dirs.map { it to run(it) }.filter { (_, r) -> r.isNotEmpty() }
            .maxWithOrNull(compareBy<Pair<Vec3, List<BlockPos>>>({ (_, r) -> r.size }, { (d, _) -> d.dot(look) })) ?: return null
        val first = best.second.first()
        // (the point where that look meets the first block, in view with room either side)
        val hit = level.clip(net.minecraft.world.level.ClipContext(eye, eye.add(best.first.scale(reach)), net.minecraft.world.level.ClipContext.Block.OUTLINE,
            net.minecraft.world.level.ClipContext.Fluid.NONE, p))
        val pt = hit.location.takeIf { hit.type == HitResult.Type.BLOCK && hit.blockPos == first && inViewAt(first, eye, it) } ?: return null
        return first to pt
    }

    /** The point the block being mined is mined by, kept while it stays in view (not chased about as the camera turns). */
    private var minePt: Vec3? = null
    private var minePtFor: BlockPos? = null
    private fun minePointKept(block: BlockPos, eye: Vec3, toward: Vec3? = null): Vec3? {
        minePt?.takeIf { minePtFor == block && inViewAt(block, eye, it) }?.let { return it }
        return minePoint(block, eye, toward).also { minePt = it; minePtFor = block }
    }

    /** The blocks between [from] and [to] that the line runs into, in order, up to [target]; null if it can't be told. */
    private fun blocksOnLine(from: Vec3, to: Vec3, target: BlockPos): List<BlockPos>? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        val dir = to.subtract(from).normalize()
        val out = ArrayList<BlockPos>()
        var start = from
        repeat(8) {
            val hit = level.clip(net.minecraft.world.level.ClipContext(start, to, net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            if (hit.type != HitResult.Type.BLOCK) return out
            val b = hit.blockPos.immutable()
            if (b == target) return out
            out += b
            // (on from where the line leaves that block)
            val box = AABB(b)
            fun exit(o: Double, d: Double, lo: Double, hi: Double) = if (d > 1e-9) (hi - o) / d else if (d < -1e-9) (lo - o) / d else Double.MAX_VALUE
            val t = minOf(exit(start.x, dir.x, box.minX, box.maxX), exit(start.y, dir.y, box.minY, box.maxY), exit(start.z, dir.z, box.minZ, box.maxZ))
            if (t <= 0 || t == Double.MAX_VALUE) return null
            start = start.add(dir.scale(t + 0.001))
        }
        return null
    }

    /** The block cubes a line from [from] along [dir] (normalized) runs through, in order, out to [dist]. */
    private fun cubesOnRay(from: Vec3, dir: Vec3, dist: Double): List<BlockPos> {
        val out = ArrayList<BlockPos>()
        var x = Math.floor(from.x).toInt(); var y = Math.floor(from.y).toInt(); var z = Math.floor(from.z).toInt()
        val sx = if (dir.x > 0) 1 else -1; val sy = if (dir.y > 0) 1 else -1; val sz = if (dir.z > 0) 1 else -1
        fun first(o: Double, d: Double, i: Int) = if (abs(d) < 1e-12) Double.MAX_VALUE else ((if (d > 0) i + 1 else i) - o) / d
        fun step(d: Double) = if (abs(d) < 1e-12) Double.MAX_VALUE else abs(1 / d)
        var tx = first(from.x, dir.x, x); var ty = first(from.y, dir.y, y); var tz = first(from.z, dir.z, z)
        val dx = step(dir.x); val dy = step(dir.y); val dz = step(dir.z)
        out += BlockPos(x, y, z)
        while (out.size < 200) {
            val t = minOf(tx, ty, tz)
            if (t > dist) break
            when (t) { tx -> { x += sx; tx += dx }; ty -> { y += sy; ty += dy }; else -> { z += sz; tz += dz } }
            out += BlockPos(x, y, z)
        }
        return out
    }

    /**
     * Which of break ring [n]'s blocks the route needs gone (RSA's lists break more than that): the ones a warp, AOTV or
     * item teleport line of any ring of the room runs through, as the server sees blocks for those (a slab or a stair a
     * whole block, a fence, wall or gate in the cube above it too), from anywhere a body fits in the ring at the server's
     * crouched eye, RSA's 1.54 or up a jump, aimed at the target or along the route's own look; the room a landing needs;
     * the way to a ring a step away; and a hole under the ring with a ring further down (a drop). A warp's look goes on
     * past its target through blocks the list takes away (aimed into a hole the break makes, it lands further on). All of
     * them when none of that matches, or an ender pearl ring is near (its arc isn't worked out).
     */
    /**
     * A warp's look from [eye] at [t], with the blocks of [gone] taken away, lands where it's meant and you fit there: on
     * the block its target point is in (with room over it), or, aimed into one of [gone] (a hole the break makes), on
     * whatever it reaches through it.
     */
    private fun centreLineLands(eye: Vec3, t: Vec3, gone: Set<BlockPos>): Boolean {
        val level = mc.level ?: return false
        fun open(b: BlockPos) = b in gone || RsaEther.passesThrough(b)
        val meant = RsaEther.standBlock(RsaEther.landingBlock(eye, t))
        val through = RsaEther.landingBlock(eye, t) in gone
        for (c in cubesOnRay(eye, t.subtract(eye).normalize(), 61.0)) {
            if (!level.hasChunk(c.x shr 4, c.z shr 4)) return false
            if (open(c)) continue
            val land = RsaEther.standBlock(c)
            return (through || land == meant) && open(land.above()) && open(land.above(2))
        }
        return false
    }

    private fun neededBreaks(n: RsaNode, except: RsaNode? = null): List<BlockPos> {
        val list = n.realBlocks
        if (list.size <= 1) return list
        val level = mc.level ?: return list
        val set = list.toSet()
        val need = LinkedHashSet<BlockPos>()
        fun mark(c: BlockPos) {
            if (c in set) need += c
            c.below().let { b -> if (b in set && RsaEther.isTall(b)) need += b }
        }
        fun warpLine(e: Vec3, d: Vec3) {
            for (c in cubesOnRay(e, d, 61.0)) {
                if (!level.hasChunk(c.x shr 4, c.z shr 4)) return
                mark(c)
                if (c in set || RsaEther.passesThrough(c)) continue
                val land = RsaEther.standBlock(c)
                listOf(land.above(), land.above(2)).filter { it in set }.forEach { need += it }
                return
            }
        }
        val spots = listOf(Vec3.ZERO, Vec3(0.3, 0.0, 0.3), Vec3(-0.3, 0.0, 0.3), Vec3(0.3, 0.0, -0.3), Vec3(-0.3, 0.0, -0.3))
        for (r in nodes) {
            if (r.type == RsaType.USE && r.itemID.equals("ENDER_PEARL", true) && r.realPos.distanceTo(n.realPos) < 16) return list
            if (r === except) continue
            val t = r.realTarget
            if (r.type == RsaType.ETHERWARP && t != null) {
                // the look its warp goes by: from the crouched eye at its ring's middle, at its target. When that lands it
                // where it's meant with the list's blocks gone (what a warp goes through and fits as Noamm's etherwarp
                // overlay shows it), only that line's blocks; every look it might take (other spots in the ring, up a jump,
                // the route's own) only when it needs one of those
                val e0 = r.realPos.add(0.0, RsaEther.warpEye, 0.0)
                if (centreLineLands(e0, t, set)) warpLine(e0, t.subtract(e0).normalize())
                else {
                    val own = t.subtract(r.realPos.add(0.0, 1.54, 0.0)).normalize()
                    for (s in spots) for (h in listOf(RsaEther.warpEye, 1.54) + JUMP_RISES.take(5).map { RsaEther.warpEye + it }) {
                        val e = r.realPos.add(s).add(0.0, h, 0.0)
                        warpLine(e, t.subtract(e).normalize())
                        warpLine(e, own)
                    }
                    val land = routeBlock(r, r.realPos.add(0.0, 1.54, 0.0)) ?: BlockPos.containing(t)
                    listOf(land.above(), land.above(2)).filter { it in set }.forEach { need += it }
                }
            } else if ((r.type == RsaType.AOTV || r.type == RsaType.USE) && r.realDir != null) {
                val d = r.realDir!!.normalize()
                for (s in spots) for (h in listOf(0.1, 1.0, RsaEther.warpEye, RsaEther.STAND_EYE_HEIGHT))
                    cubesOnRay(r.realPos.add(s).add(0.0, h, 0.0), d, 12.5).forEach(::mark)
            }
        }
        // (the way to a ring a step or two away on about the same floor: a body walking the line between them)
        for (r in nodes) {
            if (r === n || abs(r.realPos.y - n.realPos.y) > 1.5 || kotlin.math.hypot(r.realPos.x - n.realPos.x, r.realPos.z - n.realPos.z) > 3.5) continue
            val way = r.realPos.subtract(n.realPos)
            for (i in 0..20) for (s in spots) for (h in listOf(0.1, 1.0, 1.7)) mark(BlockPos.containing(n.realPos.add(way.scale(i / 20.0)).add(s).add(0.0, h, 0.0)))
        }
        // (a hole to drop through: under the ring's floor, with a ring further down, down to the block that ring stands in)
        list.filter { b -> b.y < Math.floor(n.realPos.y).toInt() && kotlin.math.hypot(b.x + 0.5 - n.realPos.x, b.z + 0.5 - n.realPos.z) < 1.6 &&
            nodes.any { it.realPos.y < b.y + 1 && kotlin.math.hypot(it.realPos.x - (b.x + 0.5), it.realPos.z - (b.z + 0.5)) < 4 } }.forEach { need += it }
        // (none matched: all of them; but with [except] left out, only what the rest of the route needs)
        return if (need.isEmpty() && except == null) list else list.filter { it in need }
    }

    /** A line dug toward [target]: the look along it from where you dig, and the blocks on it, front to back. */
    private class DigLine(val target: BlockPos, val dir: Vec3, val blocks: List<BlockPos>)
    /** The line being dug toward the secret going for: kept to, so the camera doesn't hop from line to line. */
    private var digLine: DigLine? = null

    /**
     * The line to dig toward [target] from [eye]: whichever line to it (its middle, the middles of its faces toward you) has
     * the fewest blocks in the way, all of them ones the breaker takes in your reach (from [mineFrom], where you mine them:
     * the ground, for a click from up a jump), with [target] within [targetReach] once they're gone (a little past your
     * reach is a short step nearer after: Buttons' lever, 4.53 off). Null when no line can be cleared like that: then
     * mining would be for nothing.
     */
    private fun digLineTo(eye: Vec3, target: BlockPos, underFeet: Set<BlockPos>, mineFrom: Vec3 = eye, targetReach: Double = 4.5): DigLine? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        if (faceDistance(target, eye) > targetReach) return null
        val shape = level.getBlockState(target).getShape(level, target)
        val box = if (shape.isEmpty) AABB(target) else shape.bounds().move(target)
        val c = shapeCentre(target)
        val pts = listOf(c) + listOfNotNull(
            Vec3(box.minX + 0.01, c.y, c.z).takeIf { eye.x < box.minX }, Vec3(box.maxX - 0.01, c.y, c.z).takeIf { eye.x > box.maxX },
            Vec3(c.x, box.minY + 0.01, c.z).takeIf { eye.y < box.minY }, Vec3(c.x, box.maxY - 0.01, c.z).takeIf { eye.y > box.maxY },
            Vec3(c.x, c.y, box.minZ + 0.01).takeIf { eye.z < box.minZ }, Vec3(c.x, c.y, box.maxZ - 0.01).takeIf { eye.z > box.maxZ })
        return pts.filter { eye.distanceTo(it) <= p.blockInteractionRange() + (targetReach - 4.5) }
            .mapNotNull { pt -> blocksOnLine(eye, pt, target)?.let { pt to it } }
            .filter { (_, bs) -> bs.isNotEmpty() && bs.all { b -> b !in underFeet && b !in minedBars && faceDistance(b, mineFrom) <= 4.5 && canInstantMine(level.getBlockState(b)) } }
            // (a crypt block on the way takes a superboom: a line without one first when it's no more than a few blocks longer)
            .minByOrNull { (_, bs) -> bs.size + 3 * bs.count { it in crypts } }?.let { (pt, bs) -> DigLine(target, pt.subtract(eye).normalize(), bs) }
    }

    private fun lineToMine(eye: Vec3, target: BlockPos, underFeet: Set<BlockPos>, mineFrom: Vec3 = eye, targetReach: Double = 4.5): BlockPos? =
        digLineTo(eye, target, underFeet, mineFrom, targetReach)?.blocks?.first()

    /** Where the look along [dir] from [eye] meets [block], in view with room either side; null if it doesn't. */
    private fun alongLine(block: BlockPos, eye: Vec3, dir: Vec3): Vec3? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        val hit = level.clip(net.minecraft.world.level.ClipContext(eye, eye.add(dir.scale(p.blockInteractionRange())), net.minecraft.world.level.ClipContext.Block.OUTLINE,
            net.minecraft.world.level.ClipContext.Fluid.NONE, p))
        return hit.location.takeIf { hit.type == HitResult.Type.BLOCK && hit.blockPos == block && inViewAt(block, eye, it) }
    }

    /** The point to click [target] by: kept while it stays in view, otherwise the one nearest the crosshair (or under it). */
    private var clickPt: Vec3? = null
    private var clickPtFor: BlockPos? = null
    private fun clickPoint(target: BlockPos, eye: Vec3): Vec3? {
        clickPt?.takeIf { clickPtFor == target && inViewAt(target, eye, it) }?.let { return it }
        return minePoint(target, eye).also { clickPt = it; clickPtFor = target }
    }

    private fun reachablePoint(block: BlockPos, eye: Vec3): Vec3? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        val reach = p.blockInteractionRange()
        fun hits(pt: Vec3) = inViewAt(block, eye, pt)
        val centre = shapeCentre(block)
        if (hits(centre)) return centre
        // points of the block's own model (a chest is smaller than its block), as far in as reach allows: at the
        // edge of reach only its nearest corner is close enough, the way you'd click it yourself
        val shape = level.getBlockState(block).getShape(level, block)
        val box = if (shape.isEmpty) AABB(block) else shape.bounds().move(block)
        val inset = 0.03
        fun along(lo: Double, hi: Double) = listOf(0.0, 0.25, 0.5, 0.75, 1.0).map { lo + inset + (hi - lo - 2 * inset) * it }
        val nearest = Vec3(eye.x.coerceIn(box.minX + inset, box.maxX - inset), eye.y.coerceIn(box.minY + inset, box.maxY - inset), eye.z.coerceIn(box.minZ + inset, box.maxZ - inset))
        return (along(box.minX, box.maxX).flatMap { x -> along(box.minY, box.maxY).flatMap { y -> along(box.minZ, box.maxZ).map { z -> Vec3(x, y, z) } } } + nearest)
            .filter { eye.distanceTo(it) <= reach }
            .sortedBy { it.distanceToSqr(centre) }.firstOrNull(::hits)
    }

    private fun shapeCentre(pos: BlockPos): Vec3 {
        val level = mc.level!!
        val shape = level.getBlockState(pos).getShape(level, pos)
        if (shape.isEmpty) return Vec3.atCenterOf(pos)
        val b = shape.bounds()
        return Vec3(pos.x + (b.minX + b.maxX) / 2, pos.y + (b.minY + b.maxY) / 2, pos.z + (b.minZ + b.maxZ) / 2)
    }

    // ---------------- aim, exactly RSA's

    /** The look for [n], from where you stand or from [at] (feet) when turning ahead for the ring you're about to land in. */
    private fun angles(n: RsaNode, at: Vec3? = null): Pair<Float, Float>? {
        val p = at ?: (if (mc.player == null) return null else here())
        if (n.type == RsaType.ETHERWARP && at == null) {
            val base = n.realYaw?.let { it to n.fixedPitch!! }
                ?: n.realTarget?.let { t -> RsaEther.angles(t.x - p.x, t.y - (p.y + RsaEther.warpEye), t.z - p.z) } ?: return null
            return warpAim(n, base)
        }
        n.realYaw?.let { yaw -> return yaw to n.fixedPitch!! }
        return when (n.type) {
            // EtherwarpNode: from your feet + the crouched eye straight at the target point
            RsaType.ETHERWARP -> n.realTarget?.let { t -> RsaEther.angles(t.x - p.x, t.y - (p.y + RsaEther.warpEye), t.z - p.z) }
            // AotvNode/UseNode: the stored look turned with the room
            RsaType.AOTV, RsaType.USE -> n.realDir?.let { RsaEther.angles(it.x, it.y, it.z) }
            // BatNode: the stored yaw/pitch as they are
            RsaType.BAT -> n.yaw to n.pitch
            // BoomNode: the middle of the target block's shape, from the crouched eye
            RsaType.BOOM -> n.realTarget?.let { t ->
                val c = shapeCentre(BlockPos.containing(t)); RsaEther.angles(c.x - p.x, c.y - (p.y + (if (at == null) mc.player!!.eyeHeight.toDouble() else RsaEther.SNEAK_EYE_HEIGHT)), c.z - p.z)
            }
            RsaType.BREAK -> aim
            else -> null
        }
    }

    /** Nothing solid under the ring: the route does this while falling (an AOTV into a hole, then straight on). */
    private fun midAir(n: RsaNode): Boolean {
        val level = mc.level ?: return false
        val below = BlockPos.containing(n.realPos.x, n.realPos.y - 0.5, n.realPos.z)
        return level.getBlockState(below).getCollisionShape(level, below).isEmpty
    }

    /**
     * Slid a little past the ring (walked in and the momentum carried you on) without holding a movement key: still its
     * action; the look is worked out from where you are. Walking away on purpose stops it.
     */
    private fun drifted(n: RsaNode, pos: Vec3, p: net.minecraft.client.player.LocalPlayer): Boolean {
        val i = p.lastSentInput
        if (i.forward || i.backward || i.left || i.right || i.jump) return false
        val dx = pos.x - n.realPos.x; val dz = pos.z - n.realPos.z
        return dx * dx + dz * dz <= (n.radius + 0.75) * (n.radius + 0.75) && abs(pos.y - n.realPos.y) < 0.6
    }

    /** Dropping straight down through a mid-air ring: still its spot, the look is the same. */
    private fun fallingThrough(n: RsaNode, pos: Vec3): Boolean {
        val dx = pos.x - n.realPos.x; val dz = pos.z - n.realPos.z
        return midAir(n) && dx * dx + dz * dz <= n.radius * n.radius && pos.y <= n.realPos.y + 0.5 && pos.y >= n.realPos.y - 4
    }


    /** Where you stand on top of [b] (its collision top; a slab is half a block). */
    private fun standingOn(b: BlockPos): Vec3 {
        val level = mc.level!!
        // traverse names the block above a fence, wall or gate: you stand on the fence top, half a block into it
        if (level.getBlockState(b).getCollisionShape(level, b).isEmpty && RsaEther.isTall(b.below())) {
            val below = b.below()
            val top = level.getBlockState(below).getCollisionShape(level, below).let { if (it.isEmpty) 1.0 else it.max(net.minecraft.core.Direction.Axis.Y) }
            return Vec3(b.x + 0.5, below.y + top, b.z + 0.5)
        }
        val top = level.getBlockState(b).getCollisionShape(level, b).let { if (it.isEmpty) 1.0 else it.max(net.minecraft.core.Direction.Axis.Y) }
        return Vec3(b.x + 0.5, b.y + top, b.z + 0.5)
    }

    /**
     * An etherwarp along the look the server already has, and along the camera's (what the use packet carries), from where
     * the route is, lands on the block [n] means to, with a little room either side.
     */
    private fun sentWarpLands(p: net.minecraft.client.player.LocalPlayer, n: RsaNode): Boolean {
        val eye = here().add(0.0, RsaEther.warpEye, 0.0)
        val goal = warpTarget(n, eye) ?: return false
        fun lands(yaw: Float, pitch: Float) = pitch in -90f..90f &&
            RsaEther.traverse(eye, eye.add(lookDir(yaw, pitch).scale(61.0))).let { (b, fits) -> b == goal && fits }
        val m = 0.05f
        fun steady(yaw: Float, pitch: Float) = lands(yaw, pitch) && lands(yaw + m, pitch) && lands(yaw - m, pitch) && lands(yaw, pitch + m) && lands(yaw, pitch - m)
        return steady(p.yRotLast, p.xRotLast) && (yawDiff(p.yRot, p.yRotLast) < 0.001f && abs(p.xRot - p.xRotLast) < 0.001f || steady(p.yRot, p.xRot))
    }

    /**
     * The block [n]'s warp is meant to land on (as traverse reports it): the one its target point is in, or, when that one
     * is open (a break ring before it mined it out, and the warp went on through the gap), the one its line lands on from
     * the eye the route was made with (Hypixel's 1.54).
     */
    private fun routeBlock(n: RsaNode, eye: Vec3): BlockPos? {
        val t = n.realTarget ?: return null
        if (n.realYaw != null) return RsaEther.standBlock(BlockPos.containing(t))
        val raw = RsaEther.landingBlock(eye, t)
        val level = mc.level ?: return RsaEther.standBlock(raw)
        if (!level.getBlockState(raw).getCollisionShape(level, raw).isEmpty) return RsaEther.standBlock(raw)
        val e0 = n.realPos.add(0.0, 1.54, 0.0)
        val (b, fits) = RsaEther.traverse(e0, e0.add(t.subtract(e0).normalize().scale(61.0)))
        return if (b != null && fits) b else RsaEther.standBlock(raw)
    }

    /** The block [n]'s warp should land on (as traverse reports it): where its own look lands from here if a ring is there, else its target. */
    private fun warpTarget(n: RsaNode, eye: Vec3): BlockPos? {
        val target = routeBlock(n, eye) ?: return null
        if (jumpWarp?.n === n) return target
        // the look warpAim settled on lands where the route means to go (its target, or a block it has a ring on)
        val look = ewFix?.takeIf { it.first === n }?.third ?: return target
        val (b, fits) = RsaEther.traverse(eye, eye.add(lookDir(look.first, look.second).scale(61.0)))
        return if (b != null && fits) b else target
    }

    /** The look the server already has (the last one sent), from where you are now, lands on [block]. */
    private fun sentRayHits(p: net.minecraft.client.player.LocalPlayer, block: BlockPos): Boolean {
        val eye = p.eyePosition
        val hit = mc.level!!.clip(net.minecraft.world.level.ClipContext(eye, eye.add(lookDir(p.yRotLast, p.xRotLast).scale(p.blockInteractionRange())),
            net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, p))
        return hit.type == HitResult.Type.BLOCK && hit.blockPos == block
    }

    private fun lookDir(yaw: Float, pitch: Float): Vec3 {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return Vec3(-kotlin.math.sin(y) * kotlin.math.cos(p), -kotlin.math.sin(p), kotlin.math.cos(y) * kotlin.math.cos(p))
    }

    /**
     * The route's own warp look ([base]: Ashfall's recorded one, or RSA's line to its target point), exactly, whenever it
     * lands on the route's block from here. When it wouldn't (it clips a fence, slab or floor edge from where you
     * stand), the smallest nudge of it that does, with a little room either side; failing that, the nearest look at
     * another point of the same block that lands. Worked out once per spot.
     */
    private fun warpAim(n: RsaNode, base: Pair<Float, Float>): Pair<Float, Float> {
        if (mc.player == null) return base
        jumpWarp?.takeIf { it.n === n }?.let { return it.look }
        val p = here()
        ewFix?.takeIf { it.first === n && it.second.distanceToSqr(p) < 1e-6 }?.let { return it.third }
        val eye = p.add(0.0, RsaEther.warpEye, 0.0)
        val earlier = ewFix?.takeIf { it.first === n && it.third != base }?.third
        val target = routeBlock(n, eye) ?: return base
        fun lands(yaw: Float, pitch: Float) = pitch in -90f..90f &&
            RsaEther.traverse(eye, eye.add(lookDir(yaw, pitch).scale(61.0))).let { (b, fits) -> b == target && fits }
        val m = 0.05f
        fun steady(y: Float, pi: Float) = lands(y, pi) && lands(y + m, pi) && lands(y - m, pi) && lands(y, pi + m) && lands(y, pi - m)
        var use = base
        val (pb, pfits) = RsaEther.traverse(eye, eye.add(lookDir(base.first, base.second).scale(61.0)))
        // as it is if it lands on the route's block, or a block beside it that the route has a ring on (where it was made, it
        // landed there); a ring further off is another part of the route, and landing there would skip what's in between
        val standing = BlockPos.containing(p.x, p.y - 0.2, p.z)
        val beside = pb != null && maxOf(abs(pb.x - target.x), abs(pb.y - target.y), abs(pb.z - target.z)) <= 1
        val expected = pb != null && pfits && pb != standing && (pb == target || beside && nodes.any { it !== n && !it.inNode(p) && it.inNode(standingOn(pb)) })
        if (!expected && earlier != null && steady(earlier.first, earlier.second)) {
            // the nudge found a moment ago still lands from here (you settled onto the block, or got pushed a little)
            use = earlier
        } else if (!expected) {
            // coarse first (half a degree), then the smallest nudge near the coarse one: a few hundred rays, not thousands
            fun around(cy: Float, cp: Float, step: Float, n: Int) = (-n..n).flatMap { i -> (-n..n).map { j -> cy + i * step to cp + j * step } }
            val coarse = around(base.first, base.second, 0.5f, 6).sortedBy { (y, pi) -> yawDiff(y, base.first) + abs(pi - base.second) }
                .firstOrNull { (y, pi) -> steady(y, pi) }
            val nudged = coarse?.let { (cy, cp) ->
                around(cy, cp, 0.1f, 4).sortedBy { (y, pi) -> yawDiff(y, base.first) + abs(pi - base.second) }.firstOrNull { (y, pi) -> steady(y, pi) } ?: coarse
            }
            val other = nudged ?: listOf(0.15, 0.3, 0.5, 0.7, 0.85).let { f -> f.flatMap { x -> (f + 0.99).flatMap { y -> f.map { z -> Vec3(target.x + x, target.y + y, target.z + z) } } } }
                .map { RsaEther.angles(it.x - eye.x, it.y - eye.y, it.z - eye.z) }
                .sortedBy { yawDiff(it.first, base.first) + abs(it.second - base.second) }.firstOrNull { (y, pi) -> steady(y, pi) }
            use = other ?: base
            // nothing from here: decided once you've really landed and stand on the ring (a jump may do it from there)
            val grounded = mc.player!!.let { it.onGround() || hanging(it) }
            // (the server puts you 0.05 up: a tick or two after the landing, however long the ring waited on the warp)
            if (other == null && (inFlight.isNotEmpty() || !grounded && (actionTicks < 6 || tick - landedTick < 4))) {
                if (ewWait !== n) trace("${name(n)}: no look lands on ${target.toShortString()} from ${if (inFlight.isNotEmpty()) "where the warp before lands" else "the air"}; waiting to land")
                ewWait = n
                return base
            }
            if (ewWait === n) ewWait = null
            // nothing from the ground: from partway up a jump, if a look lands from there (from a crouch that has settled, so
            // the same on a server with either crouch eye)
            val jump = if (other == null && n !in jumpFailed && grounded) jumpLook(eye, target, base, n.realTarget) else null
            if (jump != null) { use = jump; jumpWarp = JumpWarp(n, jump); jumpAt = -100 }
            // nor from a jump: another spot inside the ring a look lands from (a crouched step there first)
            // (once per ring: a step that didn't line it up isn't tried again)
            val inRing = if (other == null && jump == null && mc.player!!.onGround() && n !in ringStepped) spotInRing(n, target, base) else null
            if (inRing != null) { use = inRing.second; ringStep = Triple(n, inRing.first, false); ringStepped += n }
            // nor from another spot: Crouch eye Animated, from a fresh crouch's eye a tick or few in (Hypixel's, by players'
            // reports; Clear's goes from 1.27 at once, where this ends in "blocks in the way": Knight's #7)
            val crouchTimed = if (other == null && jump == null && inRing == null && animatedCrouch && n in ownFailed && n !in crouchTried && grounded && mc.player!!.onGround()) crouchLook(p, target, base, n.realTarget) else null
            if (crouchTimed != null) { use = crouchTimed.first; crouchWarp = CrouchWarp(n, crouchTimed.first, crouchTimed.second) }
            trace(when {
                nudged != null -> "${name(n)}: the route's look misses ${target.toShortString()} from here; nudged by ${"%.2f".format(use.first - base.first)}/${"%.2f".format(use.second - base.second)}"
                other != null -> "${name(n)}: the route's look misses ${target.toShortString()} from here; aiming at another point of it (${"%.2f".format(use.first - base.first)}/${"%.2f".format(use.second - base.second)} off)"
                crouchTimed != null -> "${name(n)}: no look from here lands on ${target.toShortString()} (eye ${RsaEther.warpEye}); warping ${crouchTimed.second} tick(s) into a fresh crouch (${"%.2f".format(use.first)}/${"%.2f".format(use.second)})"
                jump != null -> "${name(n)}: no look from here lands on ${target.toShortString()} (eye ${RsaEther.warpEye}); jumping to warp from higher up (${"%.2f".format(use.first)}/${"%.2f".format(use.second)})"
                inRing != null -> "${name(n)}: no look from here lands on ${target.toShortString()} (eye ${RsaEther.warpEye}); stepping ${"%.2f".format(inRing.first.distanceTo(p))} within the ring to line it up"
                else -> "${name(n)}: no look from here lands on ${target.toShortString()} (eye ${RsaEther.warpEye}; ${if (n in ringStepped) "stepped in the ring already" else if (hanging(mc.player!!)) "crouched on a climbable" else if (!mc.player!!.onGround()) "in the air" else "$ringSearch, none lands"}); warping with the route's own"
            })
        }
        ewFix = Triple(n, p, use)
        return use
    }

    /** A redstone block, which is a "secret" only while you have the key to put on one. */
    private fun keySocket(b: BlockPos) = mc.level?.getBlockState(b)?.block == net.minecraft.world.level.block.Blocks.REDSTONE_BLOCK

    /** A skull showing on top of a redstone block you clicked with the key: that was its socket, the key is in. */
    private fun keyShown(pos: BlockPos) {
        if (!hasRedstoneKey || pos.below() !in clickedSecrets) return
        val block = mc.level?.getBlockState(pos)?.block ?: return
        if (block != net.minecraft.world.level.block.Blocks.PLAYER_HEAD && block != net.minecraft.world.level.block.Blocks.PLAYER_WALL_HEAD) return
        hasRedstoneKey = false; keyPlacedAt = pos
        trace("secret: redstone key placed on ${pos.below().toShortString()}")
    }

    /**
     * [b] changed near you: a warp look worked out before it (with the blast of a boom still on its way, say) may be wrong
     * now, so it's worked out again, and a jump or step it called for that hasn't begun is dropped with it.
     */
    private fun blockChanged(b: BlockPos) {
        val fix = ewFix ?: return
        val p = mc.player ?: return
        if (!enabled || b.distToCenterSqr(p.position()) > 144.0) return
        val n = fix.first
        ewFix = null
        if (jumpWarp?.n === n && jumpAt < 0) jumpWarp = null
        ringStep?.takeIf { it.first === n && !it.third }?.let { ringStep = null; ringStepped -= n }
        // (turned again toward the new look, never snapped onto it)
        if (current === n) { turned = false; motion = null; limiter = null }
    }

    private fun yawDiff(a: Float, b: Float) = abs(((a - b + 180f) % 360f + 360f) % 360f - 180f)

    /**
     * A look that lands on [target] from one of the heights a jump puts the eye at (the ticks on the way up), with a
     * little room either side: the earliest that works (the route's own line first, then the nearest to it), so the
     * warp goes as soon as it can. The first tick's 0.42 is close to the 1.54 eye the route was made with.
     */
    /**
     * Crouch eye Animated: a look from a fresh crouch's eye [k] ticks in (1.445, 1.358 or 1.314 over [feet]) that lands
     * steadily on [target], for a little either way of that eye too: the route's own aim point from there first, then its
     * look, then other points of the block. With the tick it goes on.
     */
    private fun crouchLook(feet: Vec3, target: BlockPos, base: Pair<Float, Float>, aimAt: Vec3?): Pair<Pair<Float, Float>, Int>? {
        fun lands(e: Vec3, yaw: Float, pitch: Float) = pitch in -90f..90f &&
            RsaEther.traverse(e, e.add(lookDir(yaw, pitch).scale(61.0))).let { (b, fits) -> b == target && fits }
        val m = 0.05f
        fun steady(e: Vec3, y: Float, pi: Float) = listOf(-0.02, 0.0, 0.02).all { dh -> e.add(0.0, dh, 0.0).let { h ->
            lands(h, y, pi) && lands(h, y + m, pi) && lands(h, y - m, pi) && lands(h, y, pi + m) && lands(h, y, pi - m) } }
        val f = listOf(0.15, 0.3, 0.5, 0.7, 0.85)
        val points = f.flatMap { x -> (f + 0.99).flatMap { y -> f.map { z -> Vec3(target.x + x, target.y + y, target.z + z) } } }
        for (k in 1..3) {
            val e = feet.add(0.0, RsaEther.SNEAK_EYE_HEIGHT + (RsaEther.STAND_EYE_HEIGHT - RsaEther.SNEAK_EYE_HEIGHT) * Math.pow(0.5, k.toDouble()), 0.0)
            val own = aimAt?.let { listOf(RsaEther.angles(it.x - e.x, it.y - e.y, it.z - e.z)) }.orEmpty()
            (own + listOf(base) + points.map { RsaEther.angles(it.x - e.x, it.y - e.y, it.z - e.z) }.sortedBy { yawDiff(it.first, base.first) + abs(it.second - base.second) })
                .firstOrNull { (y, pi) -> steady(e, y, pi) }?.let { return it to k }
        }
        return null
    }

    /** A crouch warp's moves: up till the eye is back up, the look on the server, then crouch, and it goes [CrouchWarp.k] ticks in. */
    private fun crouchWarpStep(p: net.minecraft.client.player.LocalPlayer, n: RsaNode, cw: CrouchWarp) {
        aim = cw.look
        if (cw.standing) {
            if (!p.lastSentInput.shift && animEye >= 1.6) cw.standing = false
            why = "crouch warp: stand up"; return
        }
        if (!holdAim(p, cw.look)) { why = "crouch warp: turn"; return }
        if (yawDiff(p.yRotLast, cw.look.first) > 0.001f || abs(p.xRotLast - cw.look.second) > 0.001f) { why = "crouch warp: send rotation"; return }
        if (!p.lastSentInput.shift || crouched < cw.k) { why = "crouch warp: crouch"; return }
        // (k ticks in it goes, or never: a tick late the eye is lower than the look was taken for)
        crouchTried += n; crouchWarp = null
        val eye = here().add(0.0, animEye, 0.0)
        val (landed, fits) = RsaEther.traverse(eye, eye.add(p.getViewVector(1f).scale(61.0)))
        trace("crouch warp ${name(n)} ${cw.k} tick(s) into the crouch (eye ${"%.3f".format(animEye)}) aim=${cw.look} lands=$landed fits=$fits")
        if (nodes.indexOf(n) >= 0) warpGoal = n to (routeBlock(n, eye) ?: RsaEther.standBlock(RsaEther.landingBlock(eye, n.realTarget!!)))
        use()
        teleportFrom = p.position(); teleportWait = 15; teleported = false
        done("crouch warp used")
    }

    private fun jumpLook(eye: Vec3, target: BlockPos, base: Pair<Float, Float>, aimAt: Vec3? = null): Pair<Float, Float>? {
        fun lands(e: Vec3, yaw: Float, pitch: Float) = pitch in -90f..90f &&
            RsaEther.traverse(e, e.add(lookDir(yaw, pitch).scale(61.0))).let { (b, fits) -> b == target && fits }
        val m = 0.05f
        fun steady(e: Vec3, y: Float, pi: Float) = lands(e, y, pi) && lands(e, y + m, pi) && lands(e, y - m, pi) && lands(e, y, pi + m) && lands(e, y, pi - m)
        val f = listOf(0.15, 0.3, 0.5, 0.7, 0.85)
        val points = f.flatMap { x -> (f + 0.99).flatMap { y -> f.map { z -> Vec3(target.x + x, target.y + y, target.z + z) } } }
        // only the heights a jump really gets to here (a low ceiling cuts it short; on the way down, the top must be clear too)
        val p = mc.player ?: return null
        val level = mc.level ?: return null
        // (in lava or water a jump only drifts you up)
        if (p.isInLava || p.isInWater) return null
        // (crouched, as you are for an etherwarp)
        val box = p.getDimensions(net.minecraft.world.entity.Pose.CROUCHING).makeBoundingBox(eye.subtract(0.0, RsaEther.warpEye, 0.0))
        fun clear(rise: Double) = level.noCollision(p, box.move(0.0, rise, 0.0))
        val top = JUMP_RISES.max()
        return JUMP_RISES.withIndex().firstNotNullOfOrNull { (i, rise) ->
            if (!clear(rise) || i >= JUMP_RISES.indexOf(top) && !clear(top)) return@firstNotNullOfOrNull null
            val e = eye.add(0.0, rise, 0.0)
            // the route's own aim point from up there first (its line, just from higher), then the route's look, then the rest
            val own = aimAt?.let { listOf(RsaEther.angles(it.x - e.x, it.y - e.y, it.z - e.z)) }.orEmpty()
            (own + listOf(base) + points.map { RsaEther.angles(it.x - e.x, it.y - e.y, it.z - e.z) }.sortedBy { yawDiff(it.first, base.first) + abs(it.second - base.second) })
                .firstOrNull { (y, pi) -> steady(e, y, pi) }
        }
    }

    /** The jump of a jump warp: off the ground once its look is on the server; back down without it having gone, it can't work. */
    private fun jumpStep(p: net.minecraft.client.player.LocalPlayer, n: RsaNode) {
        if (jumpAt < 0) {
            if (!p.onGround()) { why = "jump warp: settle"; return }
            jumpAt = tick
            trace("${name(n)}: jump")
            why = "jump warp: jump"
            return
        }
        // (crouched on a climbable you stop where you are, short of the heights it was worked out for: from there instead)
        if (tick - jumpAt > 2 && p.onGround() || tick - jumpAt > 14 || tick - jumpAt > 4 && p.onClimbable() && p.isShiftKeyDown) {
            // (worked out again without a jump: a spot inside the ring may still line it up)
            trace("${name(n)}: the jump didn't line it up")
            jumpFailed += n; jumpWarp = null; ewFix = null; turned = false; motion = null; limiter = null
            why = "jump warp: missed"
            return
        }
        why = "jump warp: rising"
    }

    /**
     * Crouched in vines (any climbable) with the floor right under you: vanilla doesn't let you slide down one while you
     * crouch, so you hang there, never on the ground (Spider lands you 0.05 up like that), but as still as if you stood.
     */
    private fun hanging(p: net.minecraft.client.player.LocalPlayer) =
        !p.onGround() && p.onClimbable() && p.isShiftKeyDown && !mc.level!!.noCollision(p, p.boundingBox.move(0.0, -0.06, 0.0))

    /** A jump warp's take-off on a climbable: crouched there you can't jump, so you stand for it and crouch on the way up. */
    private fun jumpUncrouched(p: net.minecraft.client.player.LocalPlayer, n: RsaNode) =
        jumpWarp?.n === n && (jumpAt < 0 || tick - jumpAt <= 1) && p.onClimbable()

    /**
     * The block [n]'s boom goes on, the way the crosshair takes it: the first block along its look within your reach (RSA's
     * point sits right on a face; the block there can be gone while the wall behind it still stands). Air if there's none.
     */
    private fun boomTargetBlock(n: RsaNode): BlockPos {
        val t = n.realTarget!!
        val p = mc.player ?: return BlockPos.containing(t)
        val e = p.eyePosition
        val hit = mc.level!!.clip(net.minecraft.world.level.ClipContext(e, e.add(t.subtract(e).normalize().scale(p.blockInteractionRange())),
            net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, p))
        return if (hit.type == HitResult.Type.BLOCK) hit.blockPos.immutable() else BlockPos.containing(t)
    }

    /**
     * A boom ring of the route that hasn't run whose block is by [n]'s warp line (Cathedral's boom#57 stands on a slab the AOTV
     * before it lands on, and the practice server's AOTV goes further): its TNT goes on the face of the block it was meant for
     * (where its look meets it from its own ring, RSA's eye), from where you stand, when that face is in your reach and view and
     * the TNT wouldn't be where you are. Once per boom ring; true when it has started.
     */
    private fun missedBoomFor(n: RsaNode, p: net.minecraft.client.player.LocalPlayer): Boolean {
        val level = mc.level ?: return false
        val e = p.eyePosition
        for (b in roomNodes()) {
            if (b.type != RsaType.BOOM || b in ranThisRun || b in boomsMade || b.triggered) continue
            val t = b.realTarget ?: continue
            val from = b.realPos.add(0.0, 1.54, 0.0)
            val dir = t.subtract(from).let { if (it.lengthSqr() < 1e-9) Vec3(0.0, -1.0, 0.0) else it.normalize() }
            val hit = level.clip(net.minecraft.world.level.ClipContext(from, from.add(dir.scale(6.0)), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            val block = hit.blockPos.immutable()
            val face = hit.direction
            // (where its look meets the block, a hair inside: a slab's top is half a block down from a full block's)
            val point = hit.location.subtract(face.stepX * 0.01, face.stepY * 0.01, face.stepZ * 0.01)
            val seen by lazy {
                level.clip(net.minecraft.world.level.ClipContext(e, point.add(point.subtract(e).normalize().scale(0.05)), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                    net.minecraft.world.level.ClipContext.Fluid.NONE, p)).let { it.type == HitResult.Type.BLOCK && it.blockPos == block && it.direction == face }
            }
            val no = when {
                hit.type != HitResult.Type.BLOCK -> "its look hits nothing"
                // (its blast opens what's around it: a warp line passing within its reach counts)
                !warpPassesNear(n, block, 4.0) -> null.also { continue }
                e.distanceTo(point) > 4.4 -> "the face it meant (${block.toShortString()} ${face.serializedName}) is ${"%.1f".format(e.distanceTo(point))} away"
                !seen -> "the face it meant (${block.toShortString()} ${face.serializedName}) isn't in view"
                // (the TNT goes in the block beside that face: never where you stand)
                AABB(block.relative(face)).intersects(p.boundingBox) -> "its TNT would be where you stand"
                else -> null
            }
            if (no != null) { if (boomsChecked.add(b to n)) trace("${name(b)} never ran; not booming it from here before ${name(n)}: $no"); continue }
            boomsMade += b
            trace("${name(b)} never ran (you came another way); booming the block it meant, ${block.toShortString()}, from here before ${name(n)}")
            val node = RsaNode(RsaType.BOOM, p.position(), radius = 1.5f, localTarget = point).also { it.realPos = p.position(); it.realTarget = point }
            startNode(node)
            return true
        }
        return false
    }

    /** [n]'s warp line (from your warp eye to its target) passes within [within] blocks (a block and a half) of the middle of [b]. */
    private fun warpPassesNear(n: RsaNode, b: BlockPos, within: Double = 1.5): Boolean {
        val t = n.realTarget ?: return true
        val from = here().add(0.0, RsaEther.warpEye, 0.0)
        val c = Vec3.atCenterOf(b)
        val d = t.subtract(from)
        val k = (c.subtract(from).dot(d) / d.lengthSqr().coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        return from.add(d.scale(k)).distanceTo(c) <= within
    }

    /** Up in the air over [n]'s ring for its jump warp: still in it. */
    private fun jumpingIn(n: RsaNode, pos: Vec3): Boolean {
        if (jumpWarp?.n !== n) return false
        val dx = pos.x - n.realPos.x; val dz = pos.z - n.realPos.z
        return dx * dx + dz * dz <= (n.radius + 0.5) * (n.radius + 0.5) && pos.y - n.realPos.y in -0.2..1.5
    }

    /**
     * Holds the camera exactly on [a] (the aim) once a turn has got it there; true if it's held. [turned] only says the
     * camera got to the aim it had when a frame last turned it: an aim picked since (a dig's next block, a fallback's new
     * look, a click point picked again, the eye rising as you uncrouch) that's more than a hair off is turned to over the
     * next frames, never jumped to (a dig toward a secret jumped the camera up to 179 degrees in one tick).
     */
    private fun holdAim(p: net.minecraft.client.player.LocalPlayer, a: Pair<Float, Float>? = aim): Boolean {
        if (!turned || a == null) return false
        if (yawDiff(p.yRot, a.first) > 0.5f || abs(p.xRot - a.second) > 0.5f) {
            val off = maxOf(yawDiff(p.yRot, a.first), abs(p.xRot - a.second))
            if (off > 5f) trace("camera: the aim moved ${"%.1f".format(off)} degrees; turning to it, not jumping")
            turned = false
            return false
        }
        p.rotate(a.first, a.second)
        return true
    }

    /** Natural turn toward the current aim, every frame; [turned] once it's there. */
    private fun turnCamera() {
        val p = mc.player ?: return
        val target = aim ?: return
        if ((current == null && secretTarget == null && teleportFrom == null && !fallAiming && inNode == null) || mc.gui.screen() != null) return
        if (yawDiff(p.yRot, target.first) < 0.05f && abs(p.xRot - target.second) < 0.05f) { p.rotate(target.first, target.second); turned = true; return }
        turned = false
        // (the look to go to moved: a new turn from where the camera is now. The natural turn's speed scales with how far
        // its target was from where it began, so one begun right where the new target is barely moves at all: Mossy's
        // camera stuck at -141 with the blocker at -90, the turn having begun at -90 for the next warp's -158)
        if (motion != null && motionTarget?.let { yawDiff(it.first, target.first) > 1f || abs(it.second - target.second) > 1f } != false) { motion = null; limiter = null }
        val anim = motion ?: RotationAnimation(p.yRot.toDouble(), p.xRot.toDouble(), rotationTime).also { motion = it; motionTarget = target }
        val lim = limiter ?: SimonSaysTurnLimiter(turnSpeed.toDouble()).also { limiter = it }
        val now = System.nanoTime() / 1_000_000
        val step = anim.sample(target.first.toDouble(), target.second.toDouble(), mc.options.sensitivity().get(), now)
        val ty = if (step.finished) target.first.toDouble() else step.yaw
        val tp = if (step.finished) target.second.toDouble() else step.pitch
        val capped = lim.sample(p.yRot.toDouble(), p.xRot.toDouble(), ty, tp, now)
        p.rotate(capped.yaw, capped.pitch)
        if (step.finished && capped.caughtUp) { p.rotate(target.first, target.second); turned = true }
    }

    // ---------------- items (RSA's reserveSwap)

    private fun itemFor(n: RsaNode): List<String>? = when (n.type) {
        RsaType.ETHERWARP, RsaType.AOTV -> listOf("ASPECT_OF_THE_VOID", "ASPECT_OF_THE_END")
        RsaType.BOOM -> listOf("INFINITE_SUPERBOOM_TNT", "SUPERBOOM_TNT")
        RsaType.BREAK -> listOf("DUNGEONBREAKER")
        RsaType.BAT -> listOf("HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE", "NECRON_BLADE", "minecraft:allium")
        RsaType.USE -> n.itemID?.let { if (it == "ENDER_PEARL") listOf(it, "minecraft:ender_pearl") else listOf(it) }
        else -> null
    }

    private fun matches(item: List<String>, id: String?) = id != null && item.any { it.equals(id, true) }
    /** By its SkyBlock id or the game's own (a plain ender pearl has only that). */
    private fun isItem(item: List<String>, stack: net.minecraft.world.item.ItemStack) =
        matches(item, stack.skyblockId) || matches(item, net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.item).toString())

    private fun holding(item: List<String>): Boolean {
        val stack = mc.player!!.mainHandItem
        return matches(item, stack.skyblockId) || matches(item, net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.item).toString())
    }

    // ---------------- RSA trigger and editing

    private fun onTrigger() {
        nodes.forEach { if (it !== current) it.triggered = false }
        realNode?.awaits?.let { it.clicked = true; it.collected = 100 }
        if (realNode?.type == RsaType.BAT) realNode?.triggered = true
        trace("trigger")
    }

    private fun roomName() = Dungeon.currentRoom?.name

    private fun addNode(typeName: String, secrets: Int, click: Boolean, start: Boolean, raytrace: Boolean, sneak: Boolean) {
        if (ashfall) return modMessage("Editing writes RSA's format: switch Routes to RSA first.")
        val type = RsaType.of(typeName) ?: return modMessage("Node types: ew, aotv, use, bat, boom, break")
        roomNodes()
        val f = frame ?: return modMessage("Enter a scanned dungeon room first.")
        val room = roomName() ?: return
        val p = mc.player ?: return
        val awaits = RsaAwaits(secrets, click, raytrace).takeIf { it.any }
        val local = f.relative(p.position())
        val node = when (type) {
            RsaType.ETHERWARP -> {
                // EtherwarpNode.supply: where the look from the crouched eye hits
                val eye = p.position().add(0.0, RsaEther.warpEye, 0.0)
                val hit = RsaEther.rayTraceBlock(61, p.yRot, p.xRot, eye) ?: return modMessage("Not looking at a block to warp to.")
                RsaNode(type, local, start = start, awaits = awaits, localTarget = f.relative(hit))
            }
            RsaType.BOOM -> {
                val hit = mc.hitResult as? BlockHitResult ?: return modMessage("Look at the block to boom.")
                if (hit.type == HitResult.Type.MISS) return modMessage("Look at the block to boom.")
                val eye = p.position().add(0.0, RsaEther.warpEye, 0.0)
                val point = hit.location.add(hit.location.subtract(eye).normalize().scale(RsaEther.EPSILON))
                RsaNode(type, local, start = start, awaits = awaits, localTarget = f.relative(point))
            }
            RsaType.AOTV -> RsaNode(type, local, start = start, awaits = awaits, rotationVec = f.rotateRelativeFixed(p.getViewVector(1f)))
            RsaType.USE -> {
                val id = p.mainHandItem.skyblockId ?: return modMessage("Hold the Skyblock item to use.")
                RsaNode(type, local, start = start, awaits = awaits, rotationVec = f.rotateRelativeFixed(p.getViewVector(1f)), itemID = id, sneak = sneak)
            }
            RsaType.BAT -> RsaNode(type, local, start = start, awaits = awaits, yaw = 0f, pitch = 90f)
            RsaType.BREAK -> RsaNode(type, local, start = start, awaits = awaits)
            else -> return modMessage("Node types: ew, aotv, use, bat, boom, break")
        }
        data.getOrPut(room) { mutableListOf() }.add(node)
        nodes = withFixes(room, data[room]!!, f, Dungeon.currentRoom!!)
        save()
        modMessage("Added ${type.id} ring.")
    }

    private fun addOrRemoveBlock() {
        val f = frame ?: return
        val p = mc.player ?: return
        val node = nodes.firstOrNull { it.type == RsaType.BREAK && it.inNode(p.position()) } ?: return modMessage("Not in a break ring.")
        val hit = mc.hitResult as? BlockHitResult ?: return modMessage("Not looking at a block.")
        if (hit.type == HitResult.Type.MISS) return modMessage("Not looking at a block.")
        val rel = f.relativeFixed(Vec3(hit.blockPos.x.toDouble(), hit.blockPos.y.toDouble(), hit.blockPos.z.toDouble()))
        val existing = node.blocks.firstOrNull { it.distanceToSqr(rel) < 1e-6 }
        if (existing != null) { node.blocks.remove(existing); modMessage("Removed ${hit.blockPos.toShortString()} from the break ring.") }
        else { node.blocks.add(rel); modMessage("Added ${hit.blockPos.toShortString()} to the break ring.") }
        node.calculate(f, Dungeon.currentRoom!!)
        save()
    }

    private fun removeNearest() {
        val p = mc.player ?: return
        val room = roomName() ?: return
        val list = data[room] ?: return modMessage("No rings in this room.")
        roomNodes()
        val nearest = list.minByOrNull { it.realPos.distanceToSqr(p.position()) } ?: return modMessage("No rings in this room.")
        list.remove(nearest); save(); modMessage("Removed ${nearest.type.id} ring.")
    }

    private fun undo() {
        val room = roomName() ?: return
        val list = data[room]?.takeIf { it.isNotEmpty() } ?: return modMessage("No rings in this room.")
        val node = list.removeAt(list.lastIndex)
        redo.getOrPut(room) { mutableListOf() }.add(node)
        save(); modMessage("Undid ${node.type.id} ring.")
    }

    private fun redoNode() {
        val room = roomName() ?: return
        val node = redo[room]?.removeLastOrNull() ?: return modMessage("Nothing to redo.")
        frame?.let { node.calculate(it, Dungeon.currentRoom!!) }
        data.getOrPut(room) { mutableListOf() }.add(node)
        save(); modMessage("Redid ${node.type.id} ring.")
    }

    private fun clearRoom() {
        val room = roomName() ?: return
        if (data.remove(room) == null) return modMessage("No rings in this room.")
        nodes = emptyList(); save(); modMessage("Cleared this room's rings (backup kept in rsa_routes_backups).")
    }

    /** Do the warps line up with this room? Each etherwarp's target, from its ring, should land on its block. */
    private fun check() {
        val list = roomNodes()
        val warps = list.filter { it.type == RsaType.ETHERWARP }
        if (warps.isEmpty()) return modMessage("No etherwarp rings here.")
        val bad = warps.filterNot { it.ewLinesUp() }
        modMessage("${warps.size - bad.size}/${warps.size} etherwarps line up in ${roomName()}" +
            if (bad.isEmpty()) "." else " (not: " + bad.joinToString { name(it) } + ")")
    }

    // ---------------- drawing (RSA's rings)

    private fun colour(n: RsaNode) = if (n.start) Colour.GREEN else when (n.type) {
        RsaType.ETHERWARP -> Colour.CYAN; RsaType.BREAK -> Colour.YELLOW; RsaType.BOOM -> Colour.RED
        RsaType.BAT -> Colour.BLUE; RsaType.AOTV -> Colour.MAGENTA; RsaType.USE -> Colour.WHITE; else -> Colour.ORANGE
    }

    private fun render(ctx: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext) {
        val list = roomNodes()
        val level = mc.level ?: return
        for (n in list) {
            val c = colour(n)
            val lift = when (n.type) { RsaType.BAT -> 0.3; RsaType.BOOM -> 0.2; RsaType.USE -> 0.1; else -> 0.0 }
            ctx.drawCylinder(n.realPos.add(0.0, lift, 0.0), n.radius, 0f, c, thickness = if (n === current) 4f else 2f, depth = !(n.start && startEsp))
            if (n.type == RsaType.ETHERWARP) n.realTarget?.let { ctx.drawLine(listOf(n.realPos, it), c, true, 1.5f) }
            if (n.type == RsaType.BOOM) n.realTarget?.let { t -> ctx.drawFilledBox(AABB(t.x - 0.1, t.y - 0.1, t.z - 0.1, t.x + 0.1, t.y + 0.1, t.z + 0.1), c, false) }
            if (n.type == RsaType.BREAK) n.realBlocks.forEach { b ->
                val shape = level.getBlockState(b).getShape(level, b)
                if (!shape.isEmpty) ctx.drawFilledBox(shape.bounds().move(b), Colour.RGB(255, 255, 0, 0.35f), true)
            }
        }
    }

    /** For the dev harness: ring centres and warp targets in this room. */
    fun debugIdle() = current == null && teleportFrom == null && inFlight.isEmpty() && runStart < 0
    /** One line of what the route is doing right now, for the dev harness; null when it isn't doing anything. */
    /** Dev: the rings you stand in, and what keeps each from running. */
    fun debugHere(): String {
        val p = mc.player ?: return "no player"
        val pos = here()
        return "here ${fmt(pos)} runStart=$runStart nav=${navHops != null || navSearching} current=${current?.let(::name)} tick=$tick: " + roomNodes().filter { it.inNode(pos) || it.realPos.distanceTo(pos) < 1.5 }
            .joinToString { "${name(it)} in=${it.inNode(pos)} start=${it.start} triggered=${it.triggered} ran=${it in ranThisRun} lastTick=${it.lastTick} at ${fmt(it.realPos)}" }
    }

    fun debugState(): String? {
        if (!enabled || (current == null && inNode == null && secretTarget == null && teleportFrom == null && runStart < 0)) return null
        val p = mc.player ?: return null
        return "tick=$tick why=$why screen=${mc.gui.screen()?.javaClass?.simpleName} busy=${Recorders.busy} edit=$editMode node=${current?.let(::name)} in=${inNode?.let(::name)} aim=${aim?.let { "%.2f/%.2f".format(it.first, it.second) }} turned=$turned " +
            "crouched=$crouched act=$actionTicks tp=${teleportFrom != null} secret=${secretTarget?.toShortString()} bar=${barBlock?.toShortString()} " +
            "mine=${mineBlock?.toShortString()} boom=${boomBlock?.toShortString()} restore=${restoreLook != null} awaits=${inNode?.awaits?.let { "${it.collected}/${it.secrets}" }}"
    }
    fun debugWhy() = "$why ${tick - whySince}"

    /** What's around you right now, as text: for the dev harness at anything that looks wrong. */
    fun debugWorld(): String {
        val p = mc.player ?: return "no player"
        val level = mc.level ?: return "no level"
        val e = p.position().add(0.0, p.eyeHeight.toDouble(), 0.0)
        val sb = StringBuilder()
        sb.append("at ${fmt(p.position())} rot=${"%.2f/%.2f".format(p.yRot, p.xRot)} sent=${"%.2f/%.2f".format(p.yRotLast, p.xRotLast)} pose=${p.pose} ground=${p.onGround()} " +
            "held=${p.mainHandItem.hoverName.string} slot=${p.inventory.selectedSlot} room=${Dungeon.currentRoom?.name} rel=${Dungeon.currentRoom?.getRelativeCoords(p.position())}\n")
        val hit = mc.hitResult
        sb.append(if (hit is BlockHitResult && hit.type == HitResult.Type.BLOCK) "crosshair: ${level.getBlockState(hit.blockPos).block.name.string} at ${hit.blockPos.toShortString()} ${hit.direction}\n" else "crosshair: ${hit?.type}\n")
        sb.append("why=$why for ${tick - whySince} ticks; current=${current?.let(::name)} in=${inNode?.let(::name)} secret=${secretTarget?.toShortString()} bar=${barBlock?.toShortString()} mine=${mineBlock?.toShortString()} aim=${aim}\n")
        roomNodes().sortedBy { it.realPos.distanceToSqr(p.position()) }.take(6).forEach { n ->
            sb.append("ring ${name(n)} ${"%.2f".format(n.realPos.distanceTo(p.position()))} away at ${fmt(n.realPos)} r=${n.radius} triggered=${n.triggered} in=${n.inNode(p.position())} " +
                "awaits=${n.awaits?.let { "${it.collected}/${it.secrets}${if (it.ewRaytrace) " line" else ""}${if (it.click) " click" else ""}" }} target=${n.realTarget?.let(::fmt)}\n")
        }
        val here = BlockPos.containing(e)
        BlockPos.betweenClosed(here.offset(-7, -7, -7), here.offset(7, 7, 7)).map { it.immutable() }.filter { isSecret(it) }.sortedBy { faceDistance(it, e) }.take(8).forEach { s ->
            sb.append("secret ${level.getBlockState(s).block.name.string} at ${s.toShortString()} reach=${"%.2f".format(faceDistance(s, e))} clickable=${reachablePoint(s, e) != null} clicked=${s in clickedSecrets} skipped=${s in skippedHere}\n")
        }
        level.getEntitiesOfClass(Bat::class.java, p.boundingBox.inflate(16.0)).forEach { sb.append("bat ${"%.1f".format(it.distanceTo(p))} away alive=${it.isAlive}\n") }
        level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity::class.java, p.boundingBox.inflate(8.0)).forEach { sb.append("item ${it.item.hoverName.string} ${"%.1f".format(it.distanceTo(p))} away\n") }
        for (dy in -1..1) {
            sb.append("blocks y${if (dy >= 0) "+" else ""}$dy:")
            for (dz in -1..1) { sb.append(" "); for (dx in -1..1) sb.append(level.getBlockState(p.blockPosition().offset(dx, dy, dz)).block.name.string.take(10).padEnd(10)).append('|') }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun debugFirst(index: Int = -1): Vec3? = roomNodes().let { l -> if (index >= 0) l.getOrNull(index)?.realPos else l.minByOrNull { if (it.order >= 0) it.order else if (it.start) 0 else 1 }?.realPos }
    fun debugStarts(): List<Vec3> = roomNodes().filter { it.start }.ifEmpty { roomNodes().take(1) }.map { it.realPos }
    /** Dev: where ring #[index]'s warp line goes from its ring at each eye height (the ground, Hypixel's, a jump's). */
    fun debugWarp(index: Int): String {
        val n = nodes.getOrNull(index - 1)?.takeIf { it.type == RsaType.ETHERWARP } ?: return "no etherwarp #$index here"
        val t = n.realTarget ?: return "${name(n)} has no target"
        return "${name(n)} at ${fmt(n.realPos)} target ${fmt(t)}" + (listOf(RsaEther.SNEAK_EYE_HEIGHT, 1.31375, 1.3575, 1.445, 1.54) + JUMP_RISES.map { RsaEther.SNEAK_EYE_HEIGHT + it }).joinToString("") { h ->
            val eye = n.realPos.add(0.0, h, 0.0)
            val (b, fits) = RsaEther.traverse(eye, eye.add(t.subtract(eye).normalize().scale(61.0)))
            val block = b?.let { mc.level?.getBlockState(it)?.block?.name?.string }
            System.lineSeparator() + "  eye ${"%.2f".format(h)}: meant for ${routeBlock(n, eye)?.toShortString()}, its line lands on ${b?.toShortString()} ($block) fits=$fits"
        }
    }
    fun debugSpots(): Pair<List<Vec3>, List<Vec3>> = roomNodes().let { l -> l.map { it.realPos } to l.mapNotNull { n -> n.realTarget.takeIf { n.type == RsaType.ETHERWARP } } }

    /**
     * Dev: the secrets of this room that no ring of its route has in reach and view, and for each the ways to take it on
     * the way for one more warp: a warp ring whose crouched look can land on a block the secret is in reach (4.2) and view
     * from, and from which a look lands back where that ring's own warp lands. In RSA's room coordinates, for RsaFixes.
     */
    fun debugFixScan(): String {
        val level = mc.level ?: return "no level"
        val room = Dungeon.currentRoom ?: return "no room"
        val list = roomNodes()
        val f = frame ?: return "no frame"
        fun loc(v: Vec3) = f.relative(v).let { String.format(java.util.Locale.ROOT, "%.3f, %.3f, %.3f", it.x, it.y, it.z) }
        fun sees(e: Vec3, b: BlockPos) = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(b), net.minecraft.world.level.ClipContext.Block.OUTLINE,
            net.minecraft.world.level.ClipContext.Fluid.NONE, mc.player!!)).let { it.type != HitResult.Type.BLOCK || it.blockPos == b }
        fun open(b: BlockPos) = level.getBlockState(b).getCollisionShape(level, b).isEmpty
        fun feet(b: BlockPos) = Vec3(b.x + 0.5, b.y + 1.0, b.z + 0.5)
        fun takes(at: Vec3, secret: BlockPos, item: Boolean, reach: Double) =
            if (item) at.distanceTo(Vec3.atBottomCenterOf(secret)) < 1.2
            else listOf(RsaEther.STAND_EYE_HEIGHT, RsaEther.SNEAK_EYE_HEIGHT).any { h -> at.add(0.0, h, 0.0).let { e -> faceDistance(secret, e) <= reach && sees(e, secret) } }
        // (the block a crouched look from [from] at [pt] lands on, if it fits you)
        fun lands(from: Vec3, pt: Vec3): BlockPos? {
            val e = from.add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
            val (b, fits) = RsaEther.traverse(e, e.add(pt.subtract(e).normalize().scale(61.0)))
            return b?.takeIf { fits }
        }
        val sb = StringBuilder("fixscan ${room.name} (rotation ${room.rotation}, frame ${f.cx} ${f.cz} ${f.turn})").append(System.lineSeparator())
        for ((secret, kind) in RsaSecrets.of(room)) {
            if (kind.contains("Bat", true)) continue
            val item = kind.contains("Item", true)
            val head = "$kind at ${loc(Vec3.atCenterOf(secret))} (real ${secret.toShortString()})"
            list.firstOrNull { takes(it.realPos, secret, item, 4.5) }?.let { sb.append("$head: from ${name(it)}").append(System.lineSeparator()); continue }
            val spots = (if (item) listOf(secret.below(), secret.below(2)) else BlockPos.betweenClosed(secret.offset(-4, -6, -4), secret.offset(4, 2, 4)).map { it.immutable() })
                .filter { it.etherwarpable && open(it.above()) && open(it.above(2)) && takes(feet(it), secret, item, 4.2) && list.none { n -> n.inNode(feet(it)) } }
            val ways = ArrayList<String>()
            for (r in list) {
                if (r.type != RsaType.ETHERWARP) continue
                val t = r.realTarget ?: continue
                val own = lands(r.realPos, t) ?: continue
                for (s in spots) {
                    // (the middle of its top first, then in from its corners)
                    val aim = listOf(Vec3(0.5, 1.0, 0.5), Vec3(0.25, 1.0, 0.25), Vec3(0.75, 1.0, 0.25), Vec3(0.25, 1.0, 0.75), Vec3(0.75, 1.0, 0.75))
                        .map { Vec3(s.x + it.x, s.y + it.y, s.z + it.z) }.firstOrNull { lands(r.realPos, it) == s } ?: continue
                    val back = listOf(t, Vec3(own.x + 0.5, own.y + 1.0, own.z + 0.5)).firstOrNull { lands(feet(s), it) == own } ?: continue
                    ways += "  ${name(r)} ring ${loc(r.realPos)} target ${loc(t)}: warp to ${loc(aim)}, stand ${loc(feet(s))}, back to ${loc(back)} " +
                        "(${"%.1f".format(feet(s).distanceTo(r.realPos))} out, secret ${"%.1f".format(faceDistance(secret, feet(s).add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)))} off)"
                }
            }
            sb.append("$head: no ring has it; ${spots.size} spots, ${ways.size} one-warp ways").append(System.lineSeparator())
            ways.sortedBy { it.substringAfter("(").substringBefore(" out").toDoubleOrNull() ?: 99.0 }.take(6).forEach { sb.append(it).append(System.lineSeparator()) }
        }
        return sb.toString()
    }

    /**
     * Dev: the fewest warps to take the secret at [local] (RSA room coordinates of its block's middle) on the way, by the
     * pathfinder: from a warp ring of the route out to a block it's in reach and view from (an item: the floor under it)
     * and back to where that ring's own warp lands. Each stop is where you stand and the point to warp at to get there,
     * in RSA's room coordinates, for an RsaFixes detour. [done] gets the text (on the client thread). With [fromLocal], from
     * there instead of the rings, and back to where you stand at [toLocal] (else [fromLocal]).
     */
    /**
     * Dev: AOTV looks from where you stand whose landing (by the predictor, [dist] blocks) has the secret at [local] (RSA room
     * coordinates) in reach and view, one per landing block, the ones landing on something first: for an RsaFixes look
     * in place of one that leaves you falling.
     */
    fun debugAotvScan(local: Vec3, dist: Double, done: (String) -> Unit) {
        val level = mc.level ?: return done("no level")
        val p = mc.player ?: return done("no player")
        val f = frame ?: return done("no frame")
        val secret = BlockPos.containing(f.real(local))
        val from = p.position()
        val seen = HashSet<BlockPos>()
        class Hit(val at: Vec3, val yaw: Float, val pitch: Float, val ground: Boolean)
        val hits = ArrayList<Hit>()
        var yaw = -180f
        while (yaw < 180f) {
            var pitch = -90f
            while (pitch <= 45f) {
                val r = quoi.utils.skyblock.item.TeleportUtils.predictTransmission(from, yaw, pitch, dist)
                if (r.succeeded && seen.add(BlockPos.containing(r.vec)) && reachablePoint(secret, r.vec.add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)) != null) {
                    val under = BlockPos.containing(r.vec.x, r.vec.y - 0.5, r.vec.z)
                    hits += Hit(r.vec, yaw, pitch, !level.getBlockState(under).getCollisionShape(level, under).isEmpty)
                }
                pitch += 1.5f
            }
            yaw += 1.5f
        }
        val text = StringBuilder("aotvscan ${secret.toShortString()} from ${fmt(from)}: ${seen.size} landing blocks, ${hits.size} with it in reach and view").append(System.lineSeparator())
        hits.sortedByDescending { it.ground }.take(12).forEach { h ->
            val v = f.rotateRelativeFixed(lookDir(h.yaw, h.pitch))
            text.append("  ${if (h.ground) "ground" else "air"} ${fmt(f.relative(h.at))} look ${h.yaw}/${h.pitch} vec ${"%.4f, %.4f, %.4f".format(v.x, v.y, v.z)}").append(System.lineSeparator())
        }
        done(text.toString())
    }

    /** Dev: as [debugFixPaths]' toLocal, a way out only (the room is done once the secret is: nothing to get back to). */
    val NO_WAY_BACK = Vec3(0.0, -1000.0, 0.0)

    fun debugFixPaths(local: Vec3, item: Boolean, fromLocal: Vec3? = null, toLocal: Vec3? = null, done: (String) -> Unit) {
        val level = mc.level ?: return done("no level")
        val p = mc.player ?: return done("no player")
        val f = frame ?: return done("no frame")
        // (RSA's own route, without RsaFixes' changes: a detour is found for the route as RSA made it)
        val room = Dungeon.currentRoom ?: return done("no room")
        roomNodes()
        val list = data[room.name].orEmpty().onEach { it.calculate(f, room) }
        val secret = BlockPos.containing(f.real(local))
        fun loc(v: Vec3) = f.relative(v).let { String.format(java.util.Locale.ROOT, "Vec3(%.3f, %.3f, %.3f)", it.x, it.y, it.z) }
        fun sees(e: Vec3) = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(secret), net.minecraft.world.level.ClipContext.Block.OUTLINE,
            net.minecraft.world.level.ClipContext.Fluid.NONE, p)).let { it.type != HitResult.Type.BLOCK || it.blockPos == secret }
        fun open(b: BlockPos) = level.getBlockState(b).getCollisionShape(level, b).isEmpty
        fun feet(b: BlockPos) = Vec3(b.x + 0.5, b.y + 1.0, b.z + 0.5)
        // (the room's secrets: a hidden one is air until it shows, then a chest where you stand or in a warp's way; Skull's
        // detour stood you where its chest then showed, Waterfall's landed you on top of one)
        val secretBlocks = RsaSecrets.of(room).map { it.first }
        fun nearSecret(b: BlockPos) = secretBlocks.any { s -> s == b || s == b.above() || s == b.above(2) }
        fun lands(from: Vec3, pt: Vec3): BlockPos? {
            val e = from.add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
            val (b, fits) = RsaEther.traverse(e, e.add(pt.subtract(e).normalize().scale(61.0)))
            if (b == null || !fits) return null
            if (cubesOnRay(e, pt.subtract(e).normalize(), e.distanceTo(pt) + 0.5).any { it in secretBlocks }) return null
            return b
        }
        // (a point on [b] a crouched look from [from] lands it on: the middle of its top, in from its corners, else the
        // pathfinder's own look where it meets the block)
        fun aimAt(from: Vec3, b: BlockPos, look: Pair<Float, Float>?): Vec3? =
            listOf(Vec3(0.5, 1.0, 0.5), Vec3(0.25, 1.0, 0.25), Vec3(0.75, 1.0, 0.25), Vec3(0.25, 1.0, 0.75), Vec3(0.75, 1.0, 0.75))
                .map { Vec3(b.x + it.x, b.y + it.y, b.z + it.z) }.firstOrNull { lands(from, it) == b }
                ?: look?.let { (yaw, pitch) -> RsaEther.rayTraceBlock(61, yaw, pitch, from.add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)) }?.takeIf { lands(from, it) == b }
        val spots = (if (item) listOf(secret.below(), secret.below(2)) else BlockPos.betweenClosed(secret.offset(-4, -6, -4), secret.offset(4, 2, 4)).map { it.immutable() })
            .filter { it.etherwarpable && open(it.above()) && open(it.above(2)) && (fromLocal != null || list.none { n -> n.inNode(feet(it)) }) && (item || !nearSecret(it)) &&
                (if (item) true else listOf(RsaEther.STAND_EYE_HEIGHT, RsaEther.SNEAK_EYE_HEIGHT).any { h -> feet(it).add(0.0, h, 0.0).let { e -> faceDistance(secret, e) <= 4.2 && sees(e) } }) }
            .sortedBy { faceDistance(secret, feet(it).add(0.0, RsaEther.STAND_EYE_HEIGHT, 0.0)) }.take(if (fromLocal != null) 16 else 6)
        // (where a way starts, the block the way back ends on, and what to call it)
        class Start(val pos: Vec3, val own: BlockPos, val label: String)
        val rings = if (fromLocal != null) listOf(Start(f.real(fromLocal), BlockPos.containing(f.real(toLocal ?: fromLocal)).below(),
            "${loc(f.real(fromLocal))} back to ${loc(f.real(toLocal ?: fromLocal))}"))
        else list.filter { it.type == RsaType.ETHERWARP && it.realTarget != null }
            .mapNotNull { r -> lands(r.realPos, r.realTarget!!)?.let { Start(r.realPos, it, "${name(r)}: Detour(${loc(r.realPos)}, ${loc(r.realTarget!!)}, ...)") } }
            .sortedBy { it.pos.distanceTo(Vec3.atCenterOf(secret)) }.take(10)
        if (spots.isEmpty() || rings.isEmpty()) return done("fixpaths ${loc(Vec3.atCenterOf(secret))}: ${spots.size} spots, ${rings.size} rings")
        Thread({
            val config = quoi.api.pathfinding.PathConfig(feedback = false)
            fun path(from: Vec3, to: BlockPos) = runCatching { quoi.api.pathfinding.impl.EtherwarpPathfinder.findPath(from, to, config) }.getOrNull()?.takeIf { it.isNotEmpty() }
            var best: Triple<Start, List<Pair<Vec3, Vec3>>, Int>? = null
            var noOut = 0; var noBack = 0
            for (r in rings) for (s in spots) {
                val own = r.own
                val out = path(r.pos, s) ?: run { noOut++; null } ?: continue
                if (best != null && out.size + 1 >= best.second.size + 1) continue
                val back = (if (feet(s) == feet(own) || toLocal == NO_WAY_BACK) emptyList() else path(feet(s), own)) ?: run { noBack++; null } ?: continue
                // (each stop: where you stand after it, and the point warped at to get there from the stop before)
                val stops = ArrayList<Pair<Vec3, Vec3>>()
                var at = r.pos
                var ok = true
                for ((k, node) in out.withIndex()) {
                    val land = if (k + 1 < out.size) out[k + 1].pos else s
                    if (land != s && nearSecret(land)) { ok = false; break }
                    val aim = aimAt(at, land, node.yaw to node.pitch) ?: run { ok = false; null } ?: break
                    stops += feet(land) to aim; at = feet(land)
                }
                val secretAt = stops.size - 1
                for ((k, node) in back.withIndex()) {
                    if (!ok) break
                    val land = if (k + 1 < back.size) back[k + 1].pos else own
                    if (land != own && nearSecret(land)) { ok = false; break }
                    val aim = aimAt(at, land, node.yaw to node.pitch) ?: run { ok = false; null } ?: break
                    stops += feet(land) to aim; at = feet(land)
                }
                if (!ok) continue
                if (best == null || stops.size < best.second.size) best = Triple(r, stops, secretAt)
            }
            mc.execute {
                val b = best ?: return@execute done("fixpaths ${loc(Vec3.atCenterOf(secret))}: no way found (${spots.size} spots, ${rings.size} rings; $noOut with no way there, $noBack with none back)")
                val (r, stops, at) = b
                val text = StringBuilder("fixpaths ${loc(Vec3.atCenterOf(secret))}: from ${r.label}, ${stops.size - 1} more warp(s)").append(System.lineSeparator())
                text.append("  listOf(").append(System.lineSeparator())
                stops.forEach { (stand, aim) -> text.append("    ${loc(stand)} to ${loc(aim)},").append(System.lineSeparator()) }
                text.append("  ), $at)").append(System.lineSeparator())
                done(text.toString())
            }
        }, "rsa-fixpaths").apply { isDaemon = true }.start()
    }

    private fun fmt(v: Vec3) = String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", v.x, v.y, v.z)

    override fun onDisable() { stopAction("disabled"); teleportFrom = null; warpGoal = null; pendingOffRoute = null; fallAiming = false; inFlight.clear() }
}
