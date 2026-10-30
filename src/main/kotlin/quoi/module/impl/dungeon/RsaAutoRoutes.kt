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

    private val source by selector("Routes", "Ashfall", listOf("Ashfall", "RSA"),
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
    private val minedBars = mutableSetOf<BlockPos>()
    /** Blocks mined out of the way and when; one that comes back is a crypt wall that needs a superboom first. */
    private val clearedAt = mutableMapOf<BlockPos, Int>()
    private var boomBlock: BlockPos? = null
    private var boomAt = -100
    private var barSince = 0
    private var clickedAt = -100
    private var lastBatTick = -1000
    private var awaitSince = 0

    private fun trace(msg: String) = logger.info("[RsaRoutes] t=$tick $msg")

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
            clickedSecrets.clear(); minedBars.clear(); clearedAt.clear(); secretTarget = null; barBlock = null; boomBlock = null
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
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> { if (teleportFrom != null) teleportWait = 0 }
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
            if (pos.distanceTo(from) > 1.5 || --teleportWait < 0) { teleportFrom = null; trace("landed at ${fmt(pos)}") }
            else return
        }

        list.forEach { it.update(pos, tick) }
        realNode = list.filter { it.inNode(pos) && !it.triggered }.maxByOrNull { it.runPriority }

        current?.let { node ->
            // left the ring (and not mining down through it): the action no longer applies
            if (!node.inNode(pos) && node.type != RsaType.BREAK) { stopAction("left ${name(node)}"); return }
            runNode(node)
            return
        }

        val next = list.filter { it.inNode(pos) && !it.triggered }.maxByOrNull { it.runPriority }
        if (next == null) { inNode = null; return }
        if (inNode !== next) { inNode = next; next.awaits?.onEnter(); awaitSince = tick }
        // RSA's secret aura works the whole route: open any secret in reach before moving on
        grabSecret()
        if (secretTarget != null) { awaitSince = tick; return }
        if (next.shouldAwait()) {
            // nothing left to grab here for a second (taken already, or out of reach): don't stand here
            val a = next.awaits
            if (a != null && a.secrets > a.collected && tick - awaitSince > 20) {
                modMessage("RSA Routes: no secret in reach for ${name(next)}; carrying on.")
                trace("await secrets skipped at ${name(next)} (${a.collected}/${a.secrets})")
                a.collected = a.secrets
            }
            return
        }
        barBlock = null
        startNode(next)
        runNode(next)
    }

    private fun name(n: RsaNode) = "${n.type.id}#${nodes.indexOf(n) + 1}"

    private fun startNode(n: RsaNode) {
        if (resyncItem && tick - lastActionTick > 100) resyncStep = 1
        current = n
        n.triggered = true
        n.lastTick = tick
        aim = null; motion = null; limiter = null; turned = false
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
    private fun grabSecret() {
        val p = mc.player ?: return
        val level = mc.level ?: return
        val e = eye()
        // RSA skips these rooms
        if (Dungeon.currentRoom?.name in setOf("Water Board", "Three Weirdos")) return
        if (secretTarget?.let { isSecret(it) && it !in clickedSecrets } != true) {
            val here = BlockPos.containing(e)
            // RSA's pick: nearest by (eye - half a block) to the block corner; clicks stay within vanilla reach
            val floored = e.subtract(0.5, 0.0, 0.5)
            secretTarget = BlockPos.betweenClosed(here.offset(-5, -5, -5), here.offset(5, 5, 5))
                .map { it.immutable() }
                .filter { it !in clickedSecrets && isSecret(it) && faceDistance(it, e) <= 4.5 }
                .minByOrNull { floored.distanceToSqr(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
            secretTicks = 0; barBlock = null; turned = false; motion = null; limiter = null
            secretTarget?.let { trace("secret: going for ${level.getBlockState(it).block.name.string} at ${it.toShortString()}") } ?: return
        }
        val target = secretTarget!!
        if (boomFirst()) return
        // the Dungeonbreaker in hand for secrets, so a click never fires another item's ability
        val breaker = (0..8).firstOrNull { p.inventory.getItem(it).skyblockId == "DUNGEONBREAKER" }
        if (breaker != null && p.inventory.selectedSlot != breaker) { SwapManager.ensureSelectedSlot(breaker); return }
        if (++secretTicks > 120) { trace("secret: gave up on ${target.toShortString()}"); clickedSecrets += target; secretTarget = null; return }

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
            if (hit.type == HitResult.Type.BLOCK && blocker != target && blocker !in minedBars && faceDistance(blocker, e) <= 4.5 &&
                canInstantMine(level.getBlockState(blocker))) {
                if (blocker in clearedAt) { boomBlock = blocker; boomAt = -100; turned = false; motion = null; limiter = null; trace("secret: ${level.getBlockState(blocker).block.name.string} at ${blocker.toShortString()} came back; superbooming it"); return }
                barBlock = blocker; barSince = tick; turned = false; motion = null; limiter = null
                trace("secret: mining ${level.getBlockState(barBlock!!).block.name.string} at ${barBlock!!.toShortString()} in the way")
            }
            else if (barBlock == null) { trace("secret: can't see ${target.toShortString()}; skipping it"); clickedSecrets += target; secretTarget = null }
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
            RsaType.WAIT_BAT -> { if (lastBatTick >= n.lastTick || actionTicks > 60) done(if (actionTicks > 60) "no bat death" else "bat dead"); return }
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

        when (n.type) {
            RsaType.ETHERWARP -> {
                val eye = player.position().add(0.0, RsaEther.SNEAK_EYE_HEIGHT, 0.0)
                val (landed, fits) = RsaEther.traverse(eye, eye.add(player.getViewVector(1f).scale(61.0)))
                trace("etherwarp ${name(n)} aim=$want lands=$landed fits=$fits target=${RsaEther.landingBlock(eye, n.realTarget!!)}")
                use()
                teleportFrom = player.position(); teleportWait = 15
                done("etherwarp used")
            }
            RsaType.AOTV -> {
                trace("aotv ${name(n)} aim=$want")
                use()
                teleportFrom = player.position(); teleportWait = 15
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
            if (hit.type == HitResult.Type.BLOCK && blocker != block && faceDistance(blocker, e) <= 4.5 && canInstantMine(level.getBlockState(blocker))) {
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
        val steps = listOf(0.05, 0.25, 0.5, 0.75, 0.95)
        return steps.flatMap { x -> steps.flatMap { y -> steps.map { z -> Vec3(block.x + x, block.y + y, block.z + z) } } }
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
    fun debugSpots(): Pair<List<Vec3>, List<Vec3>> = roomNodes().let { l -> l.map { it.realPos } to l.mapNotNull { n -> n.realTarget.takeIf { n.type == RsaType.ETHERWARP } } }

    private fun fmt(v: Vec3) = String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", v.x, v.y, v.z)

    override fun onDisable() { stopAction("disabled") }
}
