package quoi.module.impl.dungeon

import net.minecraft.client.KeyMapping
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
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
import quoi.module.impl.dungeon.rsaroutes.RsaFrame
import quoi.module.impl.dungeon.rsaroutes.RsaNode
import quoi.module.impl.dungeon.rsaroutes.RsaType
import quoi.module.impl.floor7.SimonSaysTurnLimiter
import quoi.utils.ChatUtils.modMessage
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
    private val turnSpeed by slider("Max turn speed", 360, 90, 900, 10, unit = "deg/s")
    private val editMode by switch("Edit mode", false, "Show rings without running them.")
    private val resyncItem by switch("Resync held item", false, "When a route starts, swap to another slot and back first (practice servers).")
    private val addBlockKey by keybind("Add/remove break block", Keybinds.KEY_SEMICOLON, "Look at a block while in a break ring to add or remove it.")
        .onPress { if (mc.screen == null) addOrRemoveBlock() }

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
    private var barSince = 0
    private var clickedAt = -100
    private var lastBatTick = -1000
    private var awaitSince = 0
    /** Ashfall warp: the look actually used for this ring (the recorded one, or the smallest nudge of it that lands). */
    private var ewFix: Triple<RsaNode, Vec3, Pair<Float, Float>>? = null
    /** The block the last warp was meant to land on, and the ring that sent it. */
    private var warpGoal: Pair<RsaNode, BlockPos>? = null
    private val warpRetries = mutableMapOf<RsaNode, Int>()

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

    /** This room's rings, worked out for this copy of the room (cached until you change rooms). */
    private fun roomNodes(): List<RsaNode> {
        val room = Dungeon.currentRoom ?: return emptyList()
        if (Dungeon.inBoss || !Dungeon.inDungeons) return emptyList()
        val f = RsaFrame.of(room) ?: return emptyList()
        if (frameRoom != room.name || frame?.cx != f.cx || frame?.cz != f.cz || frame?.turn != f.turn) {
            frameRoom = room.name; frame = f
            nodes = data[room.name].orEmpty()
            nodes.forEach { it.calculate(f, room) }
            clickedSecrets.clear(); skippedHere.clear(); minedBars.clear(); clearedAt.clear(); secretTarget = null; barBlock = null; boomBlock = null
            warpGoal = null; warpRetries.clear()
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

        on<WorldEvent.Change> { frameRoom = null; stopAction("world changed") }
        on<DungeonEvent.Secret.Interact> { realNode?.awaits?.let { it.collected++ } }
        on<DungeonEvent.Secret.Item> { realNode?.awaits?.let { it.collected++ } }
        on<DungeonEvent.Secret.Bat> { realNode?.awaits?.let { it.collected++ }; lastBatTick = tick }
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> { if (teleportFrom != null) { teleportWait = 0; teleported = true } }
        // RSA's trigger: a click restarts the rings you're in and skips their waits
        on<MouseEvent.Click> {
            if (button != 0 || !state || !enabled || mc.screen != null || realNode == null) return@on
            onTrigger()
        }

        on<TickEvent.Start>(Priority.LOW) {
            if (enabled && tick - clickedAt in 0..10 && mc.screen is net.minecraft.client.gui.screens.inventory.ContainerScreen) mc.player?.closeContainer()
            onTick()
        }
        on<KeyEvent.Input>(Priority.LOWEST) {
            if (!enabled || editMode || mc.screen != null) return@on
            if (secretTarget != null && barBlock == null) { input.shift = false; input.sprint = false; return@on }
            val node = current ?: inNode ?: return@on
            input.shift = wantsSneak(node)
            input.sprint = false
        }
        on<RenderEvent.World> {
            if (!enabled) return@on
            render(ctx)
            turnCamera()
        }
    }

    // ---------------- running

    private fun wantsSneak(n: RsaNode) = when (n.type) { RsaType.AOTV -> false; RsaType.USE -> n.sneak; RsaType.LOOK -> false; else -> true }

    private fun onTick() {
        tick++
        val player = mc.player ?: return
        if (!enabled || editMode || mc.screen != null || Recorders.busy) { releaseAttack(); return }
        val list = roomNodes()
        if (list.isEmpty()) { inNode = null; realNode = null; return }
        crouched = if (player.pose == Pose.CROUCHING && player.lastSentInput.shift) crouched + 1 else 0
        val pos = player.position()

        // after a warp, wait for it to land before looking at rings again
        teleportFrom?.let { from ->
            val moved = teleported || pos.distanceTo(from) > 1.5
            if (moved || --teleportWait < 0) {
                teleportFrom = null; landedTick = tick; trace(if (moved) "landed at ${fmt(pos)}" else "warp didn't move you")
                warpGoal?.let { (ring, goal) -> warpGoal = null; offRoute(ring, goal, moved, list, pos) }
            }
            else return
        }

        list.forEach { it.update(pos, tick) }
        realNode = list.filter { it.inNode(pos) && !it.triggered }.maxByOrNull { it.runPriority }

        current?.let { node ->
            // left the ring (and not mining down through it): the action no longer applies
            if (!node.inNode(pos) && node.type != RsaType.BREAK && !fallingThrough(node, pos)) { stopAction("left ${name(node)}"); return }
            runNode(node)
            return
        }

        val next = list.filter { it.inNode(pos) && !it.triggered }.maxByOrNull { it.runPriority }
        if (next == null) { inNode = null; return }
        if (inNode !== next) { inNode = next; next.awaits?.onEnter(); awaitSince = tick; skippedHere.clear() }
        // a ring that waits for secrets digs through to them; on RSA routes every other ring still clicks whatever is
        // already in reach on the way (RSA's secret aura), on Ashfall routes only their waitsecret rings grab
        val waits = next.awaits?.let { it.secrets > it.collected } == true
        if (waits || !ashfall) {
            grabSecret(dig = waits)
            if (secretTarget != null) { awaitSince = tick; return }
        } else secretTarget = null
        if (next.shouldAwait()) {
            // nothing left to grab here for a second (taken already, or out of reach): don't stand here
            val a = next.awaits
            if (a != null && a.secrets > a.collected && tick - awaitSince > 20) {
                modMessage("RSA Routes: no secret in reach for ${name(next)}; carrying on.")
                trace("await secrets skipped at ${name(next)} (${a.collected}/${a.secrets})")
                a.collected = a.secrets
            }
            // the wall in the way should be gone within a second or two of the boom
            if (a != null && a.ewRaytrace && !a.raytraceGaveUp && (a.secrets <= a.collected) && tick - awaitSince > 40) {
                trace("line still blocked at ${name(next)}; warping anyway")
                a.raytraceGaveUp = true
            }
            return
        }
        barBlock = null
        startNode(next)
        runNode(next)
    }

    private fun name(n: RsaNode) = nodes.indexOf(n).let { if (it < 0) "recovery ${n.type.id}" else "${n.type.id}#${it + 1}" }

    /**
     * A warp that didn't get you onto the route: if it didn't go off, its ring runs again; if it landed short (a fence
     * or slab edge clipped the line) and there's no ring where you are, warp on to the block it was meant for.
     * Twice at most per ring, so a warp that can't work never loops.
     */
    private fun offRoute(ring: RsaNode, goal: BlockPos, moved: Boolean, list: List<RsaNode>, pos: Vec3) {
        // on the block it was meant for (RSA's landing block can be the one beside where you stand), or on a ring
        val onGoal = abs(pos.x - (goal.x + 0.5)) <= 1.0 && abs(pos.z - (goal.z + 0.5)) <= 1.0 && abs(pos.y - (goal.y + 1)) <= 0.6
        if (moved && (onGoal || list.any { it.inNode(pos) })) return
        val tries = warpRetries.merge(ring, 1, Int::plus)!!
        if (tries > 2) { trace("giving up on ${name(ring)} after $tries tries"); return }
        if (!moved) { trace("retrying ${name(ring)}"); ring.triggered = false; return }
        val eye = pos.add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
        val steps = listOf(0.5, 0.3, 0.7, 0.15, 0.85)
        val point = steps.flatMap { y -> steps.flatMap { x -> steps.map { z -> Vec3(goal.x + x, goal.y + y, goal.z + z) } } }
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
        current = n
        n.triggered = true
        n.lastTick = tick
        aim = null; motion = null; limiter = null; turned = false; ewFix = null
        actionTicks = 0
        mineQueue = mutableListOf(); mineBlock = null; mineTicks = 0
        if (n.type == RsaType.BREAK) {
            mineQueue = n.realBlocks.toMutableList()
            arrivalLook = mc.player!!.yRot to mc.player!!.xRot
        }
        trace("start ${name(n)} at ${fmt(mc.player!!.position())}")
    }

    // ---------------- secrets (RSA's secret aura, done by hand)

    // RSA SecretAura: what it clicks
    private const val WITHER_ESSENCE_ID = "e0f3e929-869e-3dca-9504-54c666ee6f23"
    private const val REDSTONE_KEY_ID = "fed95410-aba1-39df-9b95-1d4f361eb66e"

    private fun isSecret(pos: BlockPos): Boolean {
        val level = mc.level ?: return false
        return when (level.getBlockState(pos).block) {
            net.minecraft.world.level.block.Blocks.LEVER, net.minecraft.world.level.block.Blocks.CHEST,
            net.minecraft.world.level.block.Blocks.TRAPPED_CHEST -> true
            // only wither essence and the redstone key, by the skull's owner
            net.minecraft.world.level.block.Blocks.PLAYER_HEAD -> (level.getBlockEntity(pos) as? net.minecraft.world.level.block.entity.SkullBlockEntity)
                ?.ownerProfile?.partialProfile()?.id?.toString().let { it == WITHER_ESSENCE_ID || it == REDSTONE_KEY_ID }
            else -> false
        }
    }

    /** RSA DungeonBreaker.canInstantMine: what the Dungeonbreaker breaks in one hit. */
    private fun canInstantMine(state: net.minecraft.world.level.block.state.BlockState): Boolean {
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
    private fun boomFirst(): Boolean {
        val block = boomBlock ?: return false
        val p = mc.player ?: return false
        val level = mc.level ?: return false
        if (level.getBlockState(block).isAir) { trace("secret: boomed ${block.toShortString()}"); boomBlock = null; clearedAt.remove(block); turned = false; motion = null; limiter = null; return false }
        if (tick - boomAt in 0..20) return true // the explosion takes a moment
        if (tick - boomAt in 21..60) { trace("secret: ${block.toShortString()} still there after the boom"); boomBlock = null; minedBars += block; return false }
        val tnt = (0..8).firstOrNull { p.inventory.getItem(it).skyblockId.let { id -> id == "INFINITE_SUPERBOOM_TNT" || id == "SUPERBOOM_TNT" } }
            ?: run { trace("secret: no superboom for the crypt at ${block.toShortString()}"); boomBlock = null; minedBars += block; return false }
        if (p.inventory.selectedSlot != tnt) { SwapManager.ensureSelectedSlot(tnt); return true }
        val e = eye()
        val pt = reachablePoint(block, e) ?: shapeCentre(block)
        aim = RsaEther.angles(pt.x - e.x, pt.y - e.y, pt.z - e.z)
        if (!turned || p.lastSentInput.shift) return true
        val (yaw, pitch) = aim!!
        p.rotate(yaw, pitch)
        if (yawDiff(p.yRotLast, yaw) > 0.001f || abs(p.xRotLast - pitch) > 0.001f) return true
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
    private fun grabSecret(dig: Boolean) {
        val p = mc.player ?: return
        val level = mc.level ?: return
        val e = eye()
        // never the floor you stand on
        val underFeet = listOf(-0.3, 0.3).flatMap { dx -> listOf(-0.3, 0.3).map { dz -> BlockPos.containing(p.x + dx, p.y - 0.5, p.z + dz) } }.toSet()
        // RSA skips these rooms
        if (Dungeon.currentRoom?.name in setOf("Water Board", "Three Weirdos")) return
        if (secretTarget?.let { isSecret(it) && it !in clickedSecrets } != true) {
            val here = BlockPos.containing(e)
            // RSA's pick: nearest by (eye - half a block) to the block corner; clicks stay within vanilla reach
            val floored = e.subtract(0.5, 0.0, 0.5)
            secretTarget = BlockPos.betweenClosed(here.offset(-5, -5, -5), here.offset(5, 5, 5))
                .map { it.immutable() }
                .filter { it !in clickedSecrets && it !in skippedHere && isSecret(it) && faceDistance(it, e) <= 4.5 && (dig || reachablePoint(it, e) != null) }
                .minByOrNull { floored.distanceToSqr(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
            secretTicks = 0; barBlock = null; turned = false; motion = null; limiter = null
            secretTarget?.let { trace("secret: going for ${level.getBlockState(it).block.name.string} at ${it.toShortString()}") } ?: return
        }
        val target = secretTarget!!
        if (boomFirst()) return
        // the Dungeonbreaker in hand for secrets, so a click never fires another item's ability
        val breaker = (0..8).firstOrNull { p.inventory.getItem(it).skyblockId == "DUNGEONBREAKER" }
        if (breaker != null && p.inventory.selectedSlot != breaker) { SwapManager.ensureSelectedSlot(breaker); return }
        if (++secretTicks > 120) { trace("secret: gave up on ${target.toShortString()}"); skippedHere += target; secretTarget = null; return }

        // something in the way? mine it (bars in front of a chest)
        barBlock?.let { bar ->
            if (level.getBlockState(bar).isAir) { barBlock = null; clearedAt[bar] = tick; turned = false; motion = null; limiter = null; trace("secret: cleared ${bar.toShortString()}") }
            else if (tick - barSince > 20) {
                // still standing after a second of mining: a crypt wall, boom it first
                trace("secret: ${bar.toShortString()} won't break; superbooming it")
                boomBlock = bar; boomAt = -100; barBlock = null; turned = false; motion = null; limiter = null
                return
            } else {
                val pt = reachablePoint(bar, e) ?: shapeCentre(bar)
                aim = RsaEther.angles(pt.x - e.x, pt.y - e.y, pt.z - e.z)
                return
            }
        }
        val point = reachablePoint(target, e)
        if (point == null) {
            // the first block between your eye and the secret
            val hit = level.clip(net.minecraft.world.level.ClipContext(e, Vec3.atCenterOf(target), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            val blocker = hit.blockPos.immutable()
            // anything the Dungeonbreaker breaks gets mined out of the way; if it comes back it's a crypt: boom first
            if (!dig) { secretTarget = null; return } // out of view now; a ring that waits for it will dig
            if (hit.type == HitResult.Type.BLOCK && blocker != target && blocker !in minedBars && blocker !in underFeet && faceDistance(blocker, e) <= 4.5 &&
                canInstantMine(level.getBlockState(blocker))) {
                if (blocker in clearedAt) { boomBlock = blocker; boomAt = -100; turned = false; motion = null; limiter = null; trace("secret: ${level.getBlockState(blocker).block.name.string} at ${blocker.toShortString()} came back; superbooming it"); return }
                barBlock = blocker; barSince = tick; turned = false; motion = null; limiter = null
                trace("secret: mining ${level.getBlockState(barBlock!!).block.name.string} at ${barBlock!!.toShortString()} in the way")
            }
            else if (barBlock == null) { trace("secret: can't see ${target.toShortString()}; skipping it"); skippedHere += target; secretTarget = null }
            return
        }
        aim = RsaEther.angles(point.x - e.x, point.y - e.y, point.z - e.z)
        if (secretTicks % 20 == 19) trace("secret: waiting on ${target.toShortString()} turned=$turned shift=${p.lastSentInput.shift} pose=${p.pose} eye=${fmt(e)} aim=$aim sent=${p.yRotLast}/${p.xRotLast} hit=${(p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult)?.blockPos}")
        if (!turned || p.lastSentInput.shift) return
        val (yaw, pitch) = aim!!
        p.rotate(yaw, pitch)
        if (yawDiff(p.yRotLast, yaw) > 0.001f || abs(p.xRotLast - pitch) > 0.001f) return
        val hit = p.pick(p.blockInteractionRange(), 1f, false) as? BlockHitResult ?: return
        if (hit.type != HitResult.Type.BLOCK || hit.blockPos != target) return
        Recorders.noteUse()
        mc.gameMode?.useItemOn(p, InteractionHand.MAIN_HAND, hit)
        p.swing(InteractionHand.MAIN_HAND)
        clickedSecrets += target; clickedAt = tick
        trace("secret: clicked ${target.toShortString()}")
        secretTarget = null; turned = false; motion = null; limiter = null
    }

    private fun stopAction(why: String) {
        current?.let { trace("stop ${name(it)}: $why") }
        current = null; aim = null; motion = null; limiter = null; turned = false
        releaseAttack(); mineBlock = null
    }

    /** Finished this ring; the next one is picked up on the next tick (or after the warp lands). */
    private fun done(why: String) {
        trace("done ${current?.let(::name)}: $why")
        if (current?.type == RsaType.BREAK) { restoreLook = arrivalLook; arrivalLook = null }
        lastActionTick = tick
        current = null; aim = null; motion = null; limiter = null; turned = false
        releaseAttack(); mineBlock = null
    }

    private fun runNode(n: RsaNode) {
        val player = mc.player ?: return
        if (++actionTicks > 200) { modMessage("RSA Routes: ${name(n)} took too long; skipped."); done("timeout"); return }
        if (resyncStep == 1) {
            val away = if (player.inventory.selectedSlot == 8) 7 else 8
            if (SwapManager.ensureSelectedSlot(away).success) resyncStep = 2
            return
        }
        if (resyncStep == 2) resyncStep = 0

        when (n.type) {
            // Ashfall: wait N ticks (a "waitsecret" is a wait whose secrets are counted as awaits before it starts)
            RsaType.WAIT -> { if (actionTicks >= n.ticks) done("waited"); return }
            // Ashfall: wait until the bat dies (the Hyperion before it should get it), at most 3 s
            RsaType.WAIT_BAT -> {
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
            val slot = (0..8).firstOrNull { matches(item, player.inventory.getItem(it).skyblockId) }
                ?: run { modMessage("RSA Routes: no ${item.joinToString("/")} in your hotbar for ${name(n)}."); done("missing item"); return }
            SwapManager.ensureSelectedSlot(slot)
            return
        }
        if (!SwapManager.ensureSelectedSlot(player.inventory.selectedSlot).success) return

        when (n.type) {
            RsaType.BREAK -> { runBreak(n); return }
            RsaType.BOOM -> {
                val block = BlockPos.containing(n.realTarget!!)
                if (mc.level!!.getBlockState(block).isAir) { done("already blown"); return }
            }
            RsaType.BAT -> {
                val near = mc.level!!.getEntitiesOfClass(Bat::class.java, AABB(player.position(), player.position()).inflate(10.0))
                    .any { it.distanceToSqr(player.position()) < 100 }
                if (!near) return // RSA waits in the ring for a bat to come close
            }
            else -> {}
        }

        // after mining, back to the look you arrived with first
        restoreLook?.let { back ->
            aim = back
            if (!turned) return
            player.rotate(back.first, back.second)
            if (yawDiff(player.yRotLast, back.first) > 0.001f || abs(player.xRotLast - back.second) > 0.001f) return
            trace("look restored to $back")
            restoreLook = null; turned = false; motion = null; limiter = null
            return
        }

        // sneak state the server knows about (RSA: lastSentInput; for warps the crouch must have settled)
        val sneak = wantsSneak(n)
        if (n.type != RsaType.LOOK && player.lastSentInput.shift != sneak) return
        if (n.type == RsaType.ETHERWARP && crouched < 2) return

        val want = angles(n) ?: run { done("no aim"); return }
        aim = want
        if (!turned) return
        // exactly on it, and that rotation already sent to the server
        player.rotate(want.first, want.second)
        if (yawDiff(player.yRotLast, want.first) > 0.001f || abs(player.xRotLast - want.second) > 0.001f) return

        // just landed, you sit a hair above the block for a tick: that eye height would send the warp elsewhere
        if (n.type == RsaType.ETHERWARP && !settled(player, n)) return

        when (n.type) {
            RsaType.ETHERWARP -> {
                val eye = player.position().add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
                val (landed, fits) = RsaEther.traverse(eye, eye.add(player.getViewVector(1f).scale(61.0)))
                trace("etherwarp ${name(n)} aim=$want lands=$landed fits=$fits target=${RsaEther.landingBlock(eye, n.realTarget!!)}")
                // a recovery warp keeps the goal (and the ring it counts against) it was started with
                if (nodes.indexOf(n) >= 0) warpGoal = n to RsaEther.landingBlock(eye, n.realTarget!!)
                use()
                teleportFrom = player.position(); teleportWait = 15; teleported = false
                done("etherwarp used")
            }
            RsaType.AOTV -> {
                trace("aotv ${name(n)} aim=$want")
                use()
                teleportFrom = player.position(); teleportWait = 15; teleported = false
                done("aotv used")
            }
            RsaType.USE, RsaType.BAT -> { trace("${n.type.id} ${name(n)} aim=$want item=${player.mainHandItem.skyblockId}"); use(); done("used") }
            RsaType.BOOM -> {
                val hit = player.pick(player.blockInteractionRange(), 1f, false) as? BlockHitResult
                val target = BlockPos.containing(n.realTarget!!)
                if (hit != null && hit.type == HitResult.Type.BLOCK) {
                    Recorders.noteUse()
                    mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                } else use()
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

    private fun runBreak(n: RsaNode) {
        val level = mc.level ?: return
        val e = eye()
        val target = mineBlock?.takeIf { !level.getBlockState(it).isAir }
        if (target == null) {
            releaseAttack()
            // RSA: solid blocks within reach; done once there are none left
            mineQueue.removeAll { level.getBlockState(it).getShape(level, it).isEmpty }
            val next = mineQueue.firstOrNull { faceDistance(it, e) <= 4.5 }
            if (next == null) { done("blocks broken"); return }
            mineQueue.remove(next)
            mineBlock = next; mineTicks = 0; turned = false; motion = null; limiter = null
            trace("mine $next")
        }
        val block = mineBlock!!
        val point = reachablePoint(block, e)
        if (point == null) {
            // hidden: mine what's in the way first (grass on top, a block in front), if the breaker can
            val p = mc.player!!
            val hit = level.clip(net.minecraft.world.level.ClipContext(e, shapeCentre(block), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            val blocker = hit.blockPos.immutable()
            // (a block that isn't on the ring's list never gets mined out from under you)
            val underFoot = blocker.y < p.y && blocker !in n.realBlocks && kotlin.math.abs(blocker.x + 0.5 - p.x) < 0.8 && kotlin.math.abs(blocker.z + 0.5 - p.z) < 0.8
            if (hit.type == HitResult.Type.BLOCK && blocker != block && !underFoot && faceDistance(blocker, e) <= 4.5 && canInstantMine(level.getBlockState(blocker))) {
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
        if (++mineTicks > 40) { trace("mine skip $block (didn't break)"); mineBlock = null; return }
    }

    /** Called before Minecraft handles the attack key: hold it while the crosshair is on the block being mined. */
    @JvmStatic
    fun updateMiningInput() {
        val block = if (current?.type == RsaType.BREAK) mineBlock else barBlock
        if (!enabled || block == null || !turned || mc.screen != null) { releaseAttack(); return }
        val p = mc.player ?: return
        aim?.let { p.rotate(it.first, it.second) }
        mc.hitResult = p.pick(p.blockInteractionRange(), 1f, false)
        val hit = mc.hitResult as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK || hit.blockPos != block) { releaseAttack(); return }
        if (!attackHeld) { KeyMapping.click(mc.options.keyAttack.key); attackHeld = true }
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
    private fun reachablePoint(block: BlockPos, eye: Vec3): Vec3? {
        val level = mc.level ?: return null
        val p = mc.player ?: return null
        val reach = p.blockInteractionRange()
        fun ray(dir: Vec3): Boolean {
            val hit = level.clip(net.minecraft.world.level.ClipContext(eye, eye.add(dir.scale(reach)), net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p))
            return hit.type == HitResult.Type.BLOCK && hit.blockPos == block
        }
        // in view with a margin: looks a little up, down, left and right of it land on the block too, so a line
        // that just grazes a corner (exact diagonals) doesn't count
        fun hits(pt: Vec3): Boolean {
            if (eye.distanceTo(pt) > reach) return false
            val dir = pt.subtract(eye).normalize()
            val side = dir.cross(Vec3(0.0, 1.0, 0.0)).let { if (it.lengthSqr() < 1e-6) Vec3(1.0, 0.0, 0.0) else it.normalize() }
            val up = side.cross(dir).normalize()
            val m = 0.004
            return ray(dir) && listOf(up, up.scale(-1.0), side, side.scale(-1.0)).all { ray(dir.add(it.scale(m)).normalize()) }
        }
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

    private fun angles(n: RsaNode): Pair<Float, Float>? {
        val p = mc.player ?: return null
        if (n.type == RsaType.ETHERWARP && n.realYaw != null) return ashfallWarpAim(n)
        n.realYaw?.let { yaw -> return yaw to n.fixedPitch!! }
        return when (n.type) {
            // EtherwarpNode: from your feet + the crouched eye straight at the target point
            RsaType.ETHERWARP -> n.realTarget?.let { t -> RsaEther.angles(t.x - p.x, t.y - (p.y + RsaEther.SNEAK_EYE_HEIGHT), t.z - p.z) }
            // AotvNode/UseNode: the stored look turned with the room
            RsaType.AOTV, RsaType.USE -> n.realDir?.let { RsaEther.angles(it.x, it.y, it.z) }
            // BatNode: the stored yaw/pitch as they are
            RsaType.BAT -> n.yaw to n.pitch
            // BoomNode: the middle of the target block's shape, from the crouched eye
            RsaType.BOOM -> n.realTarget?.let { t ->
                val c = shapeCentre(BlockPos.containing(t)); RsaEther.angles(c.x - p.x, c.y - (p.y + RsaEther.SNEAK_EYE_HEIGHT), c.z - p.z)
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

    /** Dropping straight down through a mid-air ring: still its spot, the look is the same. */
    private fun fallingThrough(n: RsaNode, pos: Vec3): Boolean {
        val dx = pos.x - n.realPos.x; val dz = pos.z - n.realPos.z
        return midAir(n) && dx * dx + dz * dz <= n.radius * n.radius && pos.y <= n.realPos.y + 0.5 && pos.y >= n.realPos.y - 4
    }

    /**
     * Ready to warp from here: on the ground and still (not dropping the last bit onto the block you just warped to,
     * which takes a tick or two), or straight away for a ring the route does in mid-air.
     */
    private fun settled(p: net.minecraft.world.entity.player.Player, n: RsaNode) =
        midAir(n) || (p.onGround() && p.y == p.yo && tick - landedTick >= 2)

    private fun lookDir(yaw: Float, pitch: Float): Vec3 {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return Vec3(-kotlin.math.sin(y) * kotlin.math.cos(p), -kotlin.math.sin(p), kotlin.math.cos(y) * kotlin.math.cos(p))
    }

    /**
     * Ashfall's recorded warp look, exactly, whenever it lands on the route's block from here. When it wouldn't (it
     * clips a fence or slab edge by a hair from the middle of the block), the smallest nudge of it that does land there,
     * with a little room either side. Worked out once per ring.
     */
    private fun ashfallWarpAim(n: RsaNode): Pair<Float, Float> {
        val rec = n.realYaw!! to n.fixedPitch!!
        val p = mc.player ?: return rec
        ewFix?.takeIf { it.first === n && it.second.distanceToSqr(p.position()) < 1e-6 }?.let { return it.third }
        val target = n.realTarget?.let(BlockPos::containing) ?: return rec
        val eye = p.position().add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
        fun lands(yaw: Float, pitch: Float) = pitch in -90f..90f &&
            RsaEther.traverse(eye, eye.add(lookDir(yaw, pitch).scale(61.0))).let { (b, fits) -> b == target && fits }
        var use = rec
        if (!lands(rec.first, rec.second) && settled(p, n)) {
            val m = 0.05f
            val steps = (-20..20).map { it * 0.1f }
            use = steps.flatMap { dy -> steps.map { dp -> dy to dp } }.sortedBy { (dy, dp) -> dy * dy + dp * dp }
                .map { (dy, dp) -> rec.first + dy to rec.second + dp }
                .firstOrNull { (y, pi) -> lands(y, pi) && lands(y + m, pi) && lands(y - m, pi) && lands(y, pi + m) && lands(y, pi - m) }
                ?: rec
            trace(if (use == rec) "${name(n)}: recorded look misses ${target.toShortString()} and no small nudge lands there"
                else "${name(n)}: recorded look misses ${target.toShortString()}; nudged by ${"%.2f".format(use.first - rec.first)}/${"%.2f".format(use.second - rec.second)}")
        }
        if (settled(p, n)) ewFix = Triple(n, p.position(), use)
        return use
    }

    private fun yawDiff(a: Float, b: Float) = abs(((a - b + 180f) % 360f + 360f) % 360f - 180f)

    /** Natural turn toward the current aim, every frame; [turned] once it's there. */
    private fun turnCamera() {
        val p = mc.player ?: return
        val target = aim ?: return
        if ((current == null && secretTarget == null) || mc.screen != null) return
        if (yawDiff(p.yRot, target.first) < 0.05f && abs(p.xRot - target.second) < 0.05f) { p.rotate(target.first, target.second); turned = true; return }
        turned = false
        val anim = motion ?: RotationAnimation(p.yRot.toDouble(), p.xRot.toDouble(), rotationTime).also { motion = it }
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
    private fun holding(item: List<String>): Boolean {
        val stack = mc.player!!.mainHandItem
        return matches(item, stack.skyblockId) || matches(item, net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.item).toString())
    }

    // ---------------- RSA trigger and editing

    private fun onTrigger() {
        nodes.forEach { it.triggered = false }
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
                val eye = p.position().add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
                val hit = RsaEther.rayTraceBlock(61, p.yRot, p.xRot, eye) ?: return modMessage("Not looking at a block to warp to.")
                RsaNode(type, local, start = start, awaits = awaits, localTarget = f.relative(hit))
            }
            RsaType.BOOM -> {
                val hit = mc.hitResult as? BlockHitResult ?: return modMessage("Look at the block to boom.")
                if (hit.type == HitResult.Type.MISS) return modMessage("Look at the block to boom.")
                val eye = p.position().add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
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
        node.calculate(f, Dungeon.currentRoom!!)
        data.getOrPut(room) { mutableListOf() }.add(node)
        nodes = data[room]!!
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
            ctx.drawCylinder(n.realPos.add(0.0, lift, 0.0), n.radius, 0f, c, thickness = if (n === current) 4f else 2f, depth = true)
            if (n.type == RsaType.ETHERWARP) n.realTarget?.let { ctx.drawLine(listOf(n.realPos, it), c, true, 1.5f) }
            if (n.type == RsaType.BOOM) n.realTarget?.let { t -> ctx.drawFilledBox(AABB(t.x - 0.1, t.y - 0.1, t.z - 0.1, t.x + 0.1, t.y + 0.1, t.z + 0.1), c, false) }
            if (n.type == RsaType.BREAK) n.realBlocks.forEach { b ->
                val shape = level.getBlockState(b).getShape(level, b)
                if (!shape.isEmpty) ctx.drawFilledBox(shape.bounds().move(b), Colour.RGB(255, 255, 0, 0.35f), true)
            }
        }
    }

    /** For the dev harness: ring centres and warp targets in this room. */
    fun debugIdle() = current == null && teleportFrom == null
    /** One line of what the route is doing right now, for the dev harness; null when it isn't doing anything. */
    fun debugState(): String? {
        if (!enabled || (current == null && inNode == null && secretTarget == null && teleportFrom == null)) return null
        val p = mc.player ?: return null
        return "tick=$tick screen=${mc.screen?.javaClass?.simpleName} busy=${Recorders.busy} edit=$editMode node=${current?.let(::name)} in=${inNode?.let(::name)} aim=${aim?.let { "%.2f/%.2f".format(it.first, it.second) }} turned=$turned " +
            "crouched=$crouched act=$actionTicks tp=${teleportFrom != null} secret=${secretTarget?.toShortString()} bar=${barBlock?.toShortString()} " +
            "mine=${mineBlock?.toShortString()} boom=${boomBlock?.toShortString()} restore=${restoreLook != null} awaits=${inNode?.awaits?.let { "${it.collected}/${it.secrets}" }}"
    }
    fun debugFirst(index: Int = -1): Vec3? = roomNodes().let { l -> if (index >= 0) l.getOrNull(index)?.realPos else l.minByOrNull { if (it.order >= 0) it.order else if (it.start) 0 else 1 }?.realPos }
    fun debugStarts(): List<Vec3> = roomNodes().filter { it.start }.map { it.realPos }
    fun debugSpots(): Pair<List<Vec3>, List<Vec3>> = roomNodes().let { l -> l.map { it.realPos } to l.mapNotNull { n -> n.realTarget.takeIf { n.type == RsaType.ETHERWARP } } }

    private fun fmt(v: Vec3) = String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", v.x, v.y, v.z)

    override fun onDisable() { stopAction("disabled") }
}
