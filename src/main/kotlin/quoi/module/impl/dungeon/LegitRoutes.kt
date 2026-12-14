package quoi.module.impl.dungeon

import quoi.module.impl.dungeon.legitroutes.BoomTermProgress
import quoi.module.impl.dungeon.recorder.Recorders
import quoi.utils.skyblock.player.SwapManager
import quoi.module.impl.dungeon.legitroutes.RouteMineWalk
import quoi.module.impl.dungeon.legitroutes.RouteWalkGeometry
import quoi.module.impl.dungeon.legitroutes.RouteSequence
import quoi.module.impl.dungeon.legitroutes.RouteEditing
import quoi.module.impl.dungeon.legitroutes.RouteEditHistory
import quoi.module.impl.dungeon.legitroutes.RouteEditorScreen
import quoi.api.input.Keybinds
import quoi.utils.Scheduler.scheduleTask
import quoi.api.world.Direction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.item.ItemStack
import quoi.module.impl.dungeon.legitroutes.RouteActionItems
import net.minecraft.client.KeyMapping
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.api.colour.Colour
import quoi.api.commands.internal.BaseCommand
import quoi.api.events.*
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.MutableInput
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.odonscanning.tiles.Rotations
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.module.Module
import quoi.module.impl.dungeon.legitroutes.RouteRing
import quoi.module.impl.dungeon.legitroutes.RsaRoutes
import quoi.module.impl.dungeon.legitroutes.RsaEther
import quoi.module.impl.dungeon.legitroutes.RouteRingGate
import quoi.module.impl.floor7.SimonSaysTurnLimiter
import quoi.utils.ChatUtils.modMessage
import quoi.utils.render.drawLine
import quoi.utils.render.drawText
import quoi.utils.render.drawWireFrameBox
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.RotationAnimation
import quoi.utils.skyblock.player.RotationUtils.rotate
import java.io.File
import kotlin.math.*

object LegitRoutes : Module("Legit Routes", area = null, desc = "Action rings or your movement recordings. /lr help") {
    val editorActions = listOf("mine","etherwarp","etherwarp-down","aotv","use","boom","boom-term","kill","look","walk","walk-edge","jump","terminal","stop")
    private val editorChoice by selector("Editor action", "mine", editorActions)
    var editorAction: String
        get() = editorChoice.selected
        set(value) { if (value in editorActions) editorChoice.selected=value }
    var editorAppend by switch("Append editor hotkey", false, "The Add action key appends to the selected sequence instead of placing a new ring.")
    var editorCrouched by switch("New mines crouched", true)
    private val routeMode by selector("Route mode", Mode.ActionRings)
    private val natural by switch("Natural rotations", true, "Use the Simon Says natural camera turns for action rings. Recordings retain their recorded camera and movement timing.")
    private val rotationTime by slider("Rotation time", 150, 50, 500, 10, unit = "ms")
    private val turnSpeed by slider("Max turn speed", 230, 60, 540, 10, unit = "deg/s")
    private val ringRadius by slider("New ring radius", 1.0, 0.35, 10.0, 0.05)
    private val resyncItem by switch("Resync held item", false,
        "When a route starts, swap to another hotbar slot and back so the server knows what you hold. Only for practice servers that lose track of it.")
    private var resyncStep = 0
    private val sneakEye get() = RsaEther.SNEAK_EYE_HEIGHT
    private val diagnostics by switch("Diagnostic logging", true)
    private val targetHighlights by switch("Highlight mining targets", true)
    private val editorKey by keybind("Open route editor").onPress { if (mc.gui.screen() == null) openEditor() }
    private val addActionKey by keybind("Add selected editor action", desc="Adds the editor's chosen action at your feet, or appends it when Append mode is on.").onPress { if (mc.gui.screen() == null) editorAdd(editorAction,editorAppend) }
    private val blockKey by keybind("Toggle mining target", Keybinds.KEY_SEMICOLON, "Look at a block to add/remove it from the selected mining group.").onPress { if (mc.gui.screen() == null) editorBlock("look") }
    private val selectKey by keybind("Select nearest route node").onPress { if (mc.gui.screen() == null) selectNode("nearest") }
    private val continueKey by keybind("Continue waiting route action").onPress { if (mc.gui.screen() == null) triggerAction() }
    private val stopKey by keybind("Pause route").onPress { paused = true; releaseMining(); releaseUse(); Recorders.pause() }
    private val resumeKey by keybind("Resume route").onPress { resume() }
    private val file = File(configPath, "legit_routes.json")
    private val rings = ConfigSystem.load(file) { mutableListOf<RouteRing>() }
        .filter { runCatching { it.valid() }.getOrDefault(false) }.toMutableList()
    private val editHistory = RouteEditHistory()
    private var pendingTest: String? = null
    private var pendingTestContext: String? = null
    private var pendingTestRoute = 1
    private val routeSelectionsFile = File(configPath, "legit_route_slots.json")
    private val routeSelections = ConfigSystem.load(routeSelectionsFile) { mutableMapOf<String, Int>() }
    private fun selectedRoute() = routeSelections[context()].takeIf { it in 1..2 } ?: 1
    // rings imported from RSA earlier stand aside while the RSA Routes module runs RSA's routes itself
    private fun roomRings() = rings.filter { it.context == context() && it.routeSlot == selectedRoute() && (it.sphere != true || !RsaAutoRoutes.enabled) }
    private val gates = mutableMapOf<String, RouteRingGate>()
    private var activeRing: RouteRing? = null
    private var activeContext: String? = null
    private var paused = false
    private var resumeArmed = false
    private var gateContext: String? = null
    private var motion: RotationAnimation? = null
    private var limiter: SimonSaysTurnLimiter? = null
    private var ready = false
    private var slotReady = false
    private var editing = false
    private var useOwned = false
    private var killTarget: Bat? = null
    private var boomTerm = BoomTermProgress()
    private var boomMob: LivingEntity? = null
    private var preBoomMobs = emptySet<Int>()
    private var clicked = false
    private var secrets = 0
    private val secretBlocks = mutableSetOf<BlockPos>()
    private var attackOwned = false
    private var mining: BlockPos? = null
    private var walking = false
    private var walkStart: Vec3? = null
    private var jumping = false
    private var ticks = 0
    private var progressAt = 0
    private var bestDistance = Double.POSITIVE_INFINITY
    private var terminalSeen = false
    private var selectedNode: String? = null
    private var selectedNodeContext: String? = null
    private var selectedNodeRoute = 1
    private var packetUseDirection: Direction? = null
    private var aotvRequested = false
    private var aotvConfirmed = false
    private var aotvUseSent = false
    private var aotvPreparedNode: String? = null
    private var handoffsThisTick = 0
    @JvmStatic fun getPacketUseDirection(): Direction? = packetUseDirection
    private var lastMode = Mode.ActionRings
    val recorderMode get() = routeMode.selected == Mode.MovementRecorder
    /** Room Recorder is recording you while these rings play (/rr seed): they run instead of standing aside. */
    var seeding = false
    private val recorderBlocks get() = Recorders.busy && !seeding
    private var mineBlocked = 0
    private var holdSneakUntil = 0
    // This run of the route: rings already done, and when/how the last action ended (for catching up after a short landing).
    private val doneRings = mutableSetOf<String>()
    private var lastFinishTick = -1000
    private var lastFinishMoved = false
    /** Ticks you've been fully crouched (pose and sent input): the eye has settled at sneak height. */
    private var crouchedTicks = 0
    // Boss Recorder rings work alongside Action Rings, just not while one of these rings is running. Pausing Action Rings
    // (e.g. by moving the mouse during clear) doesn't block them; in Movement Recorder mode pause still applies.
    val allowRecorderRings get() = !enabled || (if (recorderMode) !paused else activeRing == null)
    fun releaseForRecorder() { stop("recorder started") }
    private enum class Mode { ActionRings, MovementRecorder }

    init {
        val cmd = BaseCommand("legitroute", "lr")
        cmd.sub("editor") { openEditor() }
        cmd.sub("gui") { openEditor() }
        cmd.sub("append") { action: String -> editorAdd(action,true) }
        cmd.sub("undo") { editorHistory(false) }
        cmd.sub("redo") { editorHistory(true) }
        cmd.sub("test") { editorTest() }
        cmd.sub("trigger") { triggerAction() }
        cmd.sub("chain") { id: String -> editorLink(id) }
        cmd.sub("move") { direction: String -> if (direction in setOf("up","down")) editorMove(if (direction=="up") -1 else 1) else modMessage("/lr move up or down") }
        cmd.sub("start") { state: String -> if (state in setOf("on","off")) editNode { it.copy(isStart=state=="on") } else modMessage("/lr start on or off") }
        val blockCmd = cmd.sub("block") { editorBlock("look") }
        blockCmd.sub("look") { editorBlock("look") }
        blockCmd.sub("below") { editorBlock("below") }
        blockCmd.sub("coords") { x: Int, y: Int, z: Int -> editorBlock("coords",BlockPos(x,y,z)) }
        val mineWalk = cmd.sub("minewalk") { modMessage("Select a mining node, then /lr minewalk here, /lr minewalk <x> <y> <z>, or /lr minewalk off.") }
        mineWalk.sub("here") { editorSetMineWalk(player.position()) }
        mineWalk.sub("off") { editorSetMineWalk(null) }
        cmd.sub("minewalk") { x: Double, y: Double, z: Double -> editorSetMineWalk(Vec3(x,y,z)) }
        cmd.sub("down") { editNode { if (it.action=="etherwarp") it.copy(pitch=90f,etherwarpDown=true) else it } }
        cmd.sub("help") { modMessage("Open /lr editor for the in-game editor. /lr minewalk here|off or /lr minewalk <x> <y> <z> sets walking for the selected mining group. /lr append <action>, /lr block look|below|coords <x> <y> <z>, /lr undo|redo, /lr chain <number|off>, /lr move up|down, /lr test, /lr down. Current room is automatic. /lr edit to place, /lr play to run. /lr await <click|none>, /lr secrets <count>. /lr add <look|use|etherwarp|aotv|mine|boom|boom-term|kill|jump|stop|terminal>, /lr walk <x> <y> <z>, /lr walk crouched <x> <y> <z>, /lr walk crouched-toend, /lr select <number>, /lr pos <x> <y> <z>, /lr target <x> <y> <z>, /lr rotation <yaw> <pitch>, /lr lookhere, /lr action <type>, /lr info, /lr route <1|2>, /lr size <radius>, /lr remove, /lr delete [1|2], /lr clearroom, /lr list, /lr pause|resume|stop. /lr addat <action> <x> <y> <z> places a node at coordinates. Edits/size/remove use the selected node, otherwise the nearest; /lr select nearest changes selection.") }
        cmd.sub("add") { action: String -> if (action.lowercase() in setOf("etherwarp-down","walk-edge")) editorAdd(action.lowercase(),false) else add(nextName(), RouteActionItems.normalize(action)) }
            .suggests("etherwarp", "teleport", "aotv", "mine", "use", "boom", "boom-term", "kill", "look", "jump", "stop", "terminal")
        cmd.sub("add") { name: String, action: String -> add(name, RouteActionItems.normalize(action)) }
        cmd.sub("addat") { action: String, x: Double, y: Double, z: Double -> add(nextName(),RouteActionItems.normalize(action),position=Vec3(x,y,z)) }
        cmd.sub("digdown") { x: Double, y: Double, z: Double -> addDigDown(Vec3(x,y,z)) }
            .description("Create two chained crouched mines, then etherwarp straight down. Uses world coordinates.")
        val walk = cmd.sub("walk") { x: Double, y: Double, z: Double -> add(nextName(), "walk", Vec3(x,y,z)) }
        walk.sub("crouched") { x: Double, y: Double, z: Double -> add(nextName(),"walk",Vec3(x,y,z),true) }
        walk.sub("crouched-toend") { addEdgeWalk() }
        walk.sub("croched-toend") { addEdgeWalk() }
        cmd.sub("walk-crouched") { x: Double, y: Double, z: Double -> add(nextName(),"walk",Vec3(x,y,z),true) }
        cmd.sub("walk-crouched-toend") { addEdgeWalk() }
        cmd.sub("select") { id: String -> selectNode(id) }
        cmd.sub("pos") { x: Double, y: Double, z: Double -> editNode { val pos = local(Vec3(x,y,z)); it.copy(x=pos.x,y=pos.y,z=pos.z) } }
        cmd.sub("here") { editNode { val pos = local(player.position()); it.copy(x=pos.x,y=pos.y,z=pos.z) } }
        cmd.sub("rotation") { yaw: Float, pitch: Float -> editNode { it.copy(yaw=relativeYaw(yaw),pitch=pitch) } }
        cmd.sub("lookhere") { editNode { it.copy(yaw=relativeYaw(player.yRot),pitch=player.xRot) } }
        cmd.sub("target") { x: Double, y: Double, z: Double -> editNode { val pos = local(Vec3(x,y,z)); it.copy(tx=pos.x,ty=pos.y,tz=pos.z,etherwarpDown=false) } }
        cmd.sub("action") { action: String -> editNode { it.copy(action=RouteActionItems.normalize(action)) } }
        cmd.sub("info") { nearest()?.let { describeNode(it) } }
        cmd.sub("crouch") { state: String ->
            if (state !in setOf("on","off")) modMessage("/lr crouch on or /lr crouch off")
            else editorSetCrouch(state=="on")
        }.description("Set crouching on this mining group or walking node.")
        cmd.sub("edit") { stop("editing"); editing = true; modMessage("Editing: route playback disabled. /lr play when ready.") }
        cmd.sub("edit") { id: String -> selectNode(id) }
        cmd.sub("play") { editorPlay() }
        cmd.sub("await") { condition: String ->
            if (condition !in setOf("click","none")) modMessage("/lr await click or /lr await none")
            else nearest()?.let { ring -> persist(rings.map { if (it == ring) it.copy(awaitClick=condition=="click",awaitSecrets=if (condition=="none") 0 else it.awaitSecrets) else it }) }
        }
        cmd.sub("secrets") { count: Int ->
            if (count !in 0..100) modMessage("Secret count must be 0-100.")
            else nearest()?.let { ring -> persist(rings.map { if (it == ring) it.copy(awaitSecrets=count) else it }) }
        }
        cmd.sub("route") { slot: Int ->
            val scope = context()
            if (scope == null || slot !in 1..2) modMessage("Enter a known room, then /lr route 1 or /lr route 2.")
            else {
                val next = routeSelections.toMutableMap().apply { put(scope,slot) }
                if (ConfigSystem.save(routeSelectionsFile,next).isSuccess) {
                    stop("room route changed"); gates.clear()
                    routeSelections.clear(); routeSelections.putAll(next)
                    modMessage("${scope.removePrefix("room:")}: route $slot selected for editing and playback.")
                }
            }
        }
        cmd.sub("size") { radius: Double -> nearest()?.let { resize(it.name,radius) } }
        cmd.sub("size") { name: String, radius: Double -> resize(name,radius) }
        cmd.sub("remove") { nearest()?.let { target -> stop("deleting node"); persist(RouteSequence.remove(rings,target)) } }
        cmd.sub("remove") { id: String ->
            if (id=="nearest") selectNode("nearest")
            (if (id=="nearest") editorSelected() else findNode(id))?.let { target -> stop("deleting node"); persist(RouteSequence.remove(rings,target)) } ?: modMessage("Unknown node. /lr list")
        }
        cmd.sub("delete") { deleteRoomRoute(selectedRoute()) }.description("Delete this room's selected route; no room name needed. Backup kept.")
        cmd.sub("delete") { slot: Int -> deleteRoomRoute(slot) }.description("Delete route 1 or 2 in this room. Backup kept.")
        cmd.sub("clearroom") { deleteRoomRoute(null) }.description("Delete both routes in this room. Backup kept.")
        cmd.sub("list") { modMessage("${context()?.removePrefix("room:") ?: "No room"} / route ${selectedRoute()}: " + editorNodes().mapIndexed { i, it -> "${i+1}) ${it.name}:${it.action}" }.joinToString().ifEmpty { "No rings here." }) }
        cmd.sub("pause") { paused = true; releaseMining(); releaseUse(); Recorders.pause(); modMessage("Routes paused. /lr resume") }
        cmd.sub("resume") { resume() }
        cmd.sub("stop") { stop("command"); paused = true; Recorders.stop() }
        val rsa = cmd.sub("rsa") { modMessage("/lr rsa fetch downloads the RSA routes (SolanaN2/rsa-autoroutes clean.json), /lr rsa import <1|2> turns every room's route into legit rings in that route slot, /lr rsa info shows this room's.") }
        rsa.sub("fetch") {
            modMessage("Downloading RSA routes...")
            RsaRoutes.fetch { result -> mc.execute { modMessage(result.fold({ "RSA routes saved: $it rooms. /lr rsa import 2 makes them playable (route 2, so your own route 1 stays)." }, { "Download failed: ${it.message}" })) } }
        }
        rsa.sub("import") { slot: Int -> importRsa(slot) }.description("Replace route 1 or 2 in every RSA room with legit rings from the RSA routes. Backup kept.")
        rsa.sub("info") {
            val room = context()?.removePrefix("room:")
            val nodes = RsaRoutes.forRoom(room)
            modMessage(if (!RsaRoutes.loaded()) "No RSA routes yet: /lr rsa fetch" else if (nodes.isEmpty()) "No RSA route for ${room ?: "this room"}."
                else "$room: ${nodes.size} RSA rings (" + nodes.groupingBy { it.type }.eachCount().entries.joinToString { "${it.value} ${it.key}" } + "). " + rsaCheck(nodes))
        }
        cmd.register()
        on<MouseEvent.Click> {
            if (state && button == 1 && mc.gui.screen() == null && activeRing?.awaitClick == true && !paused) { clicked = true; cancel() }
        }
        on<DungeonEvent.Secret.Interact> { if (activeRing != null && secretBlocks.add(blockPos)) secrets++ }
        on<DungeonEvent.Secret.Item> { if (activeRing != null) secrets++ }
        on<DungeonEvent.Secret.Bat> { if (activeRing != null) secrets++ }
        on<EntityEvent.Spawn> {
            val ring = activeRing
            if (ring?.action == "boom-term" && boomTerm.attempted) acquireBoomMob(ring,entity)
        }
        on<EntityEvent.Remove>(Priority.HIGHEST) {
            val ring = activeRing
            if (ring?.action == "boom-term" && boomTerm.attempted &&
                (reason == Entity.RemovalReason.KILLED || (entity as? LivingEntity)?.isDeadOrDying == true)) {
                // A fast kill can happen before the next spawn poll acquires the mob.
                acquireBoomMob(ring,entity)
                boomTerm.death(entity.id)
                trace("boom-term death removal entity=${entity.id} reason=$reason tracked=${boomTerm.targetId} complete=${boomTerm.complete}")
            }
        }
        on<ChatEvent.Receive>(Priority.HIGHEST, acceptCancelled = true) {
            if (activeRing?.action == "boom-term" && boomTerm.attempted && message.replace(Regex("§."), "").trim().equals("A Prince falls. +1 Bonus Score",ignoreCase = true)) {
                boomTerm.princeDeath(); trace("boom-term prince death chat message=$message")
            }
        }
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> {
            if (activeRing?.action == "aotv" && aotvRequested) { aotvConfirmed = true; trace("aotv server position confirmation") }
        }
        on<PacketEvent.Sent, ServerboundUseItemPacket>(Priority.LOWEST) {
            if (packetUseDirection != null && activeRing?.action == "aotv" && aotvRequested) aotvUseSent = true
            if (packetUseDirection != null) trace("route-use-packet action=${activeRing?.action} seq=${packet.sequence} item=${heldItem()} direction=$packetUseDirection")
        }
        on<WorldEvent.Change> { stop("world changed"); gates.clear(); paused = false }
        on<TickEvent.Start>(Priority.LOWEST) {
            ticks++; handoffsThisTick = 0
            if (lastMode != routeMode.selected) {
                stop("mode changed"); Recorders.stop(); gates.clear(); lastMode = routeMode.selected
            }
            if (recorderMode || editing) return@on
            if (gateContext != context()) { gates.clear(); gateContext = context() }
            if (mc.player == null || Dungeon.isDead || context() == null) { stop("context unavailable"); return@on }
            if (activeRing != null && context() != activeContext) { stop("room or boss phase changed"); return@on }
            if (resumeArmed) {
                if (mc.gui.screen() != null || !mc.isWindowActive || !controlsReleased()) return@on
                resumeArmed = false; paused = false
            }
            pendingTest?.let { name ->
                if (mc.gui.screen() != null || !mc.isWindowActive || !controlsReleased()) return@on
                pendingTest = null
                val node = roomRings().firstOrNull { context() == pendingTestContext && selectedRoute() == pendingTestRoute && it.name == name }
                if (node == null) { stop("test node no longer in this room route"); return@on }
                start(node)
            }
            if (!mc.isWindowActive || (mc.gui.screen() != null && activeRing?.action != "terminal")) {
                if (activeRing != null) paused = true
                releaseMining(); releaseUse(); return@on
            }
            if (paused) { releaseMining(); releaseUse(); return@on }
            val current = activeRing
            if (current?.action == "terminal") { tickAction(current); return@on }
            if (mc.gui.screen() != null || recorderBlocks) return@on
            val p = local(player.position())
            val pr = rsaLocal(player.position())
            val children = roomRings().mapNotNull { it.next }.toSet()
            var entered: RouteRing? = null
            for (ring in roomRings().sortedByDescending { it.priority ?: 0 }) {
                val q = if (ring.sphere == true) pr else p
                if (gates.getOrPut(ring.name) { RouteRingGate() }.update(ring.contains(q.x,q.y,q.z), ring.name !in children && current == null && entered == null && controlsReleased())) entered = ring
            }
            if (current != null) tickAction(current) else entered?.let { start(it) }
        }
        on<RenderEvent.World> {
            if (mc.player == null || recorderMode) return@on
            val visible = editorNodes()
            val selection = editorSelected()
            for (ring in visible) {
                val center = editorPosition(ring).add(0.0,0.03,0.0)
                val selected = selection?.name == ring.name
                val color = if (activeRing == ring || selected) Colour.YELLOW else if (ring.isStart == true) Colour.GREEN else when (ring.action) {
                    "mine" -> Colour.ORANGE; "boom","boom-term" -> Colour.RED; "kill" -> Colour.BLUE
                    "aotv" -> Colour.MAGENTA; "use" -> Colour.WHITE; "walk" -> Colour.PURPLE; else -> Colour.CYAN
                }
                ctx.drawLine((0..48).map { val a = it*Math.PI*2/48; center.add(cos(a)*ring.radius,0.0,sin(a)*ring.radius) },color,false,if (selected) 3f else 2f)
                ring.next?.let { name -> visible.firstOrNull { it.name == name } }?.let { next ->
                    ctx.drawLine(listOf(center,editorPosition(next).add(0.0,0.03,0.0)),color,false,1f)
                }
                val label = (if (ring.walksWhileMining) "walk + " else "") + when (ring.action) { "mine" -> if (ring.miningCrouched) "mine (crouched)" else "mine"; "aotv" -> "AOTV (no sneak)"; "etherwarp" -> "Etherwarp (sneak)"; "walk" -> if (ring.wantsSneak) "walk (crouched${if (ring.edgeWalk == true) ", to edge" else ""})" else "walk"; else -> ring.action }
                val stacked = visible.takeWhile { it.name != ring.name }.count { abs(it.x-ring.x)<0.01 && abs(it.y-ring.y)<0.01 && abs(it.z-ring.z)<0.01 }
                ctx.drawText(Component.literal("${ring.name}: $label"),center.add(0.0,0.5+stacked*0.22,0.0),color,depth=false)
                if (targetHighlights && ring.action == "mine") {
                    val block = BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))
                    if (!level.getBlockState(block).isAir) ctx.drawWireFrameBox(AABB(block),color,2f,false)
                }
                if (selected && ring.walksWhileMining) {
                    val end = editorMineWalkTarget(ring)!!
                    ctx.drawLine(listOf(center,end),Colour.PURPLE,false,2f)
                    ctx.drawWireFrameBox(AABB(end.x-0.15,end.y,end.z-0.15,end.x+0.15,end.y+0.15,end.z+0.15),Colour.PURPLE,2f,false)
                }
                if (selected && ring.action in setOf("mine","etherwarp","walk") && ring.etherwarpDown != true)
                    ctx.drawLine(listOf(center,editorTarget(ring)),color,false,2f)
            }
            val ring = activeRing ?: return@on
            if (ring.action == "kill" && killTarget == null) return@on
            if (ring.action in setOf("terminal", "stop")) return@on
            if (paused || resumeArmed || mc.gui.screen() != null || !mc.isWindowActive || context() != activeContext) return@on
            if (ring.action != "walk" && ready && atSavedAim(ring)) return@on
            val (yaw,pitch) = aim(ring)
            if (!natural) { player.rotate(yaw,pitch); ready = true; return@on }
            val animation = motion ?: RotationAnimation(player.yRot.toDouble(),player.xRot.toDouble(),rotationTime).also { motion = it }
            val speed = limiter ?: SimonSaysTurnLimiter(turnSpeed.toDouble()).also { limiter = it }
            val now = System.nanoTime()/1_000_000
            val step = animation.sample(yaw.toDouble(),pitch.toDouble(),mc.options.sensitivity().get(),now)
            // Stationary actions finish at their recorded angles, without sensitivity rounding.
            val exactEnd = ring.action != "walk" && step.finished
            val capped = speed.sample(player.yRot.toDouble(),player.xRot.toDouble(),if (exactEnd) yaw.toDouble() else step.yaw,if (exactEnd) pitch.toDouble() else step.pitch,now)
            player.rotate(capped.yaw,capped.pitch)
            ready = step.finished && capped.caughtUp
        }
        on<KeyEvent.Input>(Priority.LOWEST) {
            // Between an etherwarp and the next ring, stay crouched: letting go and crouching again (double crouch)
            // makes the camera bob and the next aim check run mid-crouch.
            if (activeRing == null && ticks < holdSneakUntil && !paused && mc.gui.screen() == null && !recorderMode && !recorderBlocks) { input.shift = true; return@on }
            if (activeRing == null || recorderMode || recorderBlocks) return@on
            if (mc.gui.screen() != null || !mc.isWindowActive) { input = MutableInput(); return@on }
            if (paused || resumeArmed) return@on
            val ring = activeRing
            val nearTarget = ring?.action == "walk" && world(Vec3(ring.tx,ring.ty,ring.tz)).distanceTo(player.position()) < 1.5
            player.isSprinting = false
            input = MutableInput(forward = if (ring?.action == "mine") mineForward(ring) else walking, jump = jumping, shift = nearTarget || ring?.wantsSneak == true)
            if (jumping) { jumping = false; finishAction("jump sent") }
        }
        on<KeyEvent.Press>(Priority.HIGHEST) {
            if (activeRing != null) { paused = true; walking = false; releaseMining(); releaseUse() }
        }
        on<MouseEvent.Move>(Priority.HIGHEST) {
            if (activeRing != null && !paused && (mx != 0.0 || my != 0.0)) { paused = true; walking = false; releaseMining(); releaseUse(); modMessage("Route paused by mouse input. /lr resume") }
        }
    }

    private fun context(): String? {
        if (mc.player == null || !Dungeon.inDungeons) return null
        if (Dungeon.inBoss) {
            val phase = Floor7.getPhase().takeIf { it.name != "Unknown" } ?: Floor7.getPhaseAt()
            return "boss:${Dungeon.floor?.name}:${phase.name}"
        }
        val room = Dungeon.currentRoom ?: return null
        if (room.rotation == Rotations.NONE) return null
        return "room:${room.name}"
    }
    /**
     * RSA turns room positions about the block centre (it subtracts half a block before rotating and adds it back);
     * quoi's transform doesn't. In a turned room that's this much apart, and imported rings use RSA's way.
     */
    private fun rsaShift(): Vec3 {
        val room = Dungeon.currentRoom ?: return Vec3.ZERO
        val half = Vec3(0.5, 0.0, 0.5)
        return half.subtract(room.getRealCoords(half).subtract(room.getRealCoords(Vec3.ZERO)))
    }
    private fun rsaWorld(pos: Vec3) = if (Dungeon.inBoss) pos else world(pos).add(rsaShift())
    /** Where you are in an imported ring's coordinates. */
    private fun rsaLocal(pos: Vec3) = if (Dungeon.inBoss) pos else local(pos.subtract(rsaShift()))
    private fun ringLocal(ring: RouteRing?) = if (ring?.sphere == true) rsaLocal(player.position()) else local(player.position())
    private fun local(pos: Vec3) = if (Dungeon.inBoss) pos else Dungeon.currentRoom?.getRelativeCoords(pos) ?: pos
    private fun world(pos: Vec3) = if (Dungeon.inBoss) pos else Dungeon.currentRoom?.getRealCoords(pos) ?: pos
    private fun controlsReleased() = listOf(mc.options.keyUp,mc.options.keyDown,mc.options.keyLeft,mc.options.keyRight,mc.options.keyJump,mc.options.keyShift).none { it.isDown }
    private fun heldItem() = player.mainHandItem.skyblockId ?: BuiltInRegistries.ITEM.getKey(player.mainHandItem.item).toString()
    private fun add(name: String, action: String, destination: Vec3? = null, crouch: Boolean? = null, edge: Boolean = false, position: Vec3? = null, appendTo: RouteRing? = null, down: Boolean = false) {
        val scope = context() ?: return modMessage("Wait for the dungeon room to be identified, or enter the boss room.")
        if (activeRing != null || Recorders.busy) return modMessage("Stop the active route first.")
        if (action == "walk" && destination == null) return modMessage("Use /lr walk <x> <y> <z> or /lr walk crouched-toend.")
        val p = local(position ?: player.position())
        val hit = player.pick(if (action == "etherwarp") 61.0 else player.blockInteractionRange(),1f,false) as? BlockHitResult
        if (!down && action in setOf("mine","etherwarp","boom","boom-term") && hit?.type != HitResult.Type.BLOCK) return modMessage("Look at the target block within this action's reach.")
        val target = local(destination ?: if (!down && action in setOf("mine","etherwarp","boom","boom-term")) Vec3.atCenterOf(hit!!.blockPos) else player.position())
        if (action == "walk" && !RouteWalkGeometry.canPlace(destination!!.x-player.x,destination.y-player.y,destination.z-player.z,appendTo != null)) return modMessage("Standalone walks must be within 32 blocks and on the same level. Append a walk after mining down with /lr append walk.")
        val yaw = if (down && appendTo != null) appendTo.yaw else relativeYaw(player.yRot)
        val ring = RouteRing(name,scope,action,p.x,p.y,p.z,yaw,if (down) 90f else player.xRot,ringRadius,target.x,target.y,target.z,route=selectedRoute(),crouch=crouch ?: (action=="mine" && player.isShiftKeyDown),edgeWalk=edge,etherwarpDown=down)
        if (!ring.valid()) return modMessage("Invalid name/action. /lr help")
        if (rings.any { it.name == name && it.context == scope && it.routeSlot == selectedRoute() }) return modMessage("Name already exists here; remove it first.")
        val existing = roomRings().firstOrNull { it.samePlacement(ring) && it.etherwarpDown == ring.etherwarpDown }
        if (existing != null) {
            editing = true
            trace("duplicate-add ignored action=$action room=$scope existing=${existing.name}")
            return modMessage("That action already exists here (${existing.name}); no extra ring added. /lr play to run.")
        }
        trace("command-add action=$action room=$scope route=${selectedRoute()} position=$p target=$target")
        persist(if (appendTo == null) rings + ring else RouteEditing.insertAfter(rings,appendTo,ring),selectAfter=ring)
    }
    private fun nextName(): String {
        val used = roomRings().map { it.name }.toSet()
        return generateSequence(1) { it + 1 }.map { "ring_$it" }.first { it !in used }
    }
    private fun nearest(): RouteRing? {
        roomRings().firstOrNull { selectedNodeContext == context() && selectedNodeRoute == selectedRoute() && it.name == selectedNode }?.let { return it }
        if (mc.player == null) return null
        val p = local(player.position())
        val ring = roomRings().minByOrNull { Vec3(it.x,it.y,it.z).distanceToSqr(p) }
            ?.takeIf { Vec3(it.x,it.y,it.z).distanceTo(p) <= maxOf(it.radius,3.0) }
        if (ring == null) modMessage("Stand within 3 blocks of a ring, or inside its radius.")
        return ring
    }
    private fun resize(name: String, radius: Double) {
        val i = rings.indexOfFirst { it.name == name && it.context == context() && it.routeSlot == selectedRoute() }
        if (i < 0 || !radius.isFinite() || radius !in 0.35..10.0) modMessage("Unknown ring or invalid radius (0.35-10).")
        else persist(rings.toMutableList().also { it[i] = it[i].copy(radius = radius) })
    }
    /** How many etherwarp targets land on a solid block here: a quick check that the routes line up with this room. */
    private fun rsaCheck(nodes: List<RsaRoutes.Node>): String {
        val room = Dungeon.currentRoom ?: return ""
        val targets = nodes.mapNotNull { n -> n.target.takeIf { n.type == "etherwarp" } }
        val solid = targets.count { !level.getBlockState(BlockPos.containing(room.getRealCoords(it))).isAir }
        // Can a modern (1.27) sneaking eye at the ring's centre see any part of the target block?
        val warps = nodes.filter { it.type == "etherwarp" && it.target != null }
        val blocked = warps.filter { n ->
            val eye = room.getRealCoords(n.pos).add(0.0, 1.27, 0.0)
            val block = BlockPos.containing(room.getRealCoords(n.target!!))
            val steps = listOf(0.1, 0.3, 0.5, 0.7, 0.9)
            steps.none { x -> steps.any { y -> steps.any { z ->
                val p = Vec3(block.x+x, block.y+y, block.z+z)
                val hit = level.clip(net.minecraft.world.level.ClipContext(eye, p.add(p.subtract(eye).normalize().scale(0.05)),
                    net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player))
                hit.type == HitResult.Type.BLOCK && hit.blockPos == block } } }
        }
        trace("rsa-check ${room.name} blocked=${blocked.map { it.index + 1 }}")
        return "$solid/${targets.size} etherwarp targets are solid blocks here; ${blocked.size} can't be seen from the ring with a modern sneaking eye${if (blocked.isEmpty()) "" else " (rings " + blocked.joinToString { "${it.index + 1}" } + ")"}."
    }
    private fun importRsa(slot: Int) {
        if (slot !in 1..2) return modMessage("/lr rsa import 1 or /lr rsa import 2")
        if (activeRing != null || recorderBlocks) return modMessage("Stop the active route first.")
        val rooms = RsaRoutes.rooms()
        if (rooms.isEmpty()) return modMessage("No RSA routes yet: /lr rsa fetch")
        var dropped = 0; var skipped = 0
        val converted = rooms.flatMap { (room, nodes) ->
            RsaRoutes.toRings(room, nodes, slot).also { dropped += it.dropped; skipped += it.skipped }.rings
        }
        val replaced = rooms.keys.map { "room:$it" }.toSet()
        val next = rings.filterNot { it.context in replaced && it.routeSlot == slot } + converted
        val result = runCatching {
            if (file.exists()) file.copyTo(File(File(configPath,"legit_routes_backups").apply { mkdirs() },"rings-before-rsa-${System.nanoTime()}.json"))
            ConfigSystem.save(file,next).getOrThrow()
        }
        if (result.isFailure) return modMessage("Could not save rings: ${result.exceptionOrNull()?.message}")
        stop("rsa import"); rings.clear(); rings.addAll(next); gates.clear()
        modMessage("Imported ${converted.size} rings into route $slot of ${rooms.size} rooms. " +
            (if (dropped > 0) "$dropped break blocks were out of vanilla reach and left out. " else "") +
            (if (skipped > 0) "$skipped rings couldn't be converted. " else "") +
            "In a room: /lr route $slot, then walk into the green start ring. Backup kept in legit_routes_backups.")
        trace("rsa-import slot=$slot rooms=${rooms.size} rings=${converted.size} dropped=$dropped skipped=$skipped")
    }
    private fun deleteRoomRoute(slot: Int?) {
        val scope = context() ?: return modMessage("Enter the room you want to delete routes from first.")
        if (slot != null && slot !in 1..2) return modMessage("Use /lr delete 1 or /lr delete 2.")
        val next = rings.filterNot { it.context == scope && (slot == null || it.routeSlot == slot) }
        val count = rings.size - next.size
        if (count == 0) return modMessage("No matching route in ${scope.removePrefix("room:")}.")
        stop("deleting room route")
        persist(next) {
            modMessage("Deleted $count rings from ${scope.removePrefix("room:")} (${slot?.let { "route $it" } ?: "both routes"}). Backup kept in legit_routes_backups.")
            trace("delete room=$scope slot=${slot ?: "all"} rings=$count")
        }
    }
    private fun persist(next: List<RouteRing>, recordHistory: Boolean = true, selectAfter: RouteRing? = editorSelected(), onSaved: () -> Unit = {}) {
        if (activeRing != null) return modMessage("Stop the route before editing.")
        val scope = context()
        val numbered = scope?.let { RouteEditing.renumber(next,it,selectedRoute()) }
        val saved = numbered?.nodes ?: next
        val result = runCatching {
            if (file.exists()) file.copyTo(File(File(configPath,"legit_routes_backups").apply { mkdirs() },"rings-${System.nanoTime()}.json"))
            ConfigSystem.save(file,saved).getOrThrow()
        }
        if (result.isFailure) return modMessage("Could not save rings: ${result.exceptionOrNull()?.message}")
        if (recordHistory && scope != null) editHistory.record(scope,rings.filter { it.context == scope },saved.filter { it.context == scope })
        rings.clear(); rings.addAll(saved); gates.clear(); editing = true
        val selectedName = selectAfter?.takeIf { it.context == scope && it.routeSlot == selectedRoute() }?.name?.let { numbered?.names?.get(it) }
        selectedNode = null
        roomRings().firstOrNull { it.name == selectedName }?.let { rememberNode(it) }
        trace("editor-save room=$scope route=${selectedRoute()} count=${roomRings().size} recordHistory=$recordHistory")
        modMessage("${context()?.removePrefix("room:")} / route ${selectedRoute()}: saved ${roomRings().size} rings. Editing. /lr play to run.")
        onSaved()
    }
    private fun start(ring: RouteRing) {
        // a new run when nothing ran for 5 s
        if (activeRing == null && ticks - lastFinishTick > 100) doneRings.clear()
        doneRings += ring.name
        trace("t=$ticks start ${ring.name}")
        // once per run of the route, not before every ring
        if (activeRing == null && resyncItem && ticks - lastFinishTick > 100) resyncStep = 1
        val miningStart = local(player.position())
        if (!RouteMineWalk.canStart(ring,miningStart.x,miningStart.y,miningStart.z)) {
            stop("mining stop point is more than 32 blocks from where mining starts; edit it again")
            return
        }
        activeRing = ring; activeContext = context()
        walkStart = null
        ready = ring.action != "walk" && atSavedAim(ring)
        slotReady = RouteActionItems.required(ring.action) != null && matchesRing(ring,player.mainHandItem)
        mineBlocked = 0
        terminalSeen = false
        motion = null; limiter = null; walking = false; clicked = false; secrets = 0; secretBlocks.clear(); killTarget = null; progressAt = ticks; bestDistance = Double.POSITIVE_INFINITY
        boomTerm = BoomTermProgress(); boomMob = null; preBoomMobs = emptySet()
        aotvRequested = false; aotvConfirmed = false; aotvUseSent = false; aotvPreparedNode = null
        trace("start ${ring.name} action=${ring.action} context=$activeContext")
        if (ring.walksWhileMining) trace("mine-walk start ${ring.name} actual=$miningStart endpoint=${editorMineWalkTarget(ring)} yaw=${ring.yaw} pitch=${ring.pitch}")
    }
    private fun aim(ring: RouteRing): Pair<Float,Float> {
        if (ring.action == "walk") {
            val target = world(Vec3(ring.tx,ring.ty,ring.tz))
            val dx = target.x-player.x; val dz = target.z-player.z
            return (Math.toDegrees(atan2(dz,dx))-90).toFloat() to
                if (ring.action == "walk") ring.pitch else (-Math.toDegrees(atan2(target.y-player.eyeY,hypot(dx,dz)))).toFloat()
        }
        if (ring.aimAtTarget == true && ring.action in setOf("use","aotv")) {
            // RSA's stored look direction, turned with the room (the target is a point one block along it).
            val d = world(Vec3(ring.tx,ring.ty,ring.tz)).subtract(world(Vec3(ring.x,ring.y,ring.z)))
            return (Math.toDegrees(atan2(-d.x,d.z))).toFloat() to (-Math.toDegrees(atan2(d.y,hypot(d.x,d.z)))).toFloat().coerceIn(-90f,90f)
        }
        if (ring.aimAtTarget == true && ring.action in setOf("etherwarp","boom","mine")) {
            // From your eye at the route's point, as RSA does: etherwarps at its exact point from the crouched eye;
            // booms and mining at the middle of the target block's shape from the eye you have.
            val eyeY = player.y + if (ring.action == "etherwarp") sneakEye else player.eyeHeight.toDouble()
            val target = when (ring.action) {
                "etherwarp" -> if (ring.sphere == true) rsaWorld(Vec3(ring.tx,ring.ty,ring.tz)) else world(Vec3(ring.tx,ring.ty,ring.tz))
                else -> shapeCentre(targetBlock(ring))
            }
            return RsaEther.angles(target.x-player.x, target.y-eyeY, target.z-player.z).let { (y, p) -> y to p.coerceIn(-90f,90f) }
        }
        return (if (Dungeon.inBoss) ring.yaw else Dungeon.currentRoom!!.getRealYaw(ring.yaw)) to ring.pitch
    }
    /** The block a boom or mine ring works on: for imported rings, RSA's block (corner turned with the room). */
    private fun targetBlock(ring: RouteRing): BlockPos =
        if (ring.sphere == true && ring.action == "boom") BlockPos.containing(rsaWorld(Vec3(ring.tx,ring.ty,ring.tz)))
        else BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))
    /** Middle of a block's outline (RSA aims booms here), or of the block if it has none. */
    private fun shapeCentre(pos: BlockPos): Vec3 {
        val shape = level.getBlockState(pos).getShape(level, pos)
        if (shape.isEmpty) return Vec3.atCenterOf(pos)
        val b = shape.bounds()
        return Vec3(pos.x + (b.minX + b.maxX) / 2, pos.y + (b.minY + b.maxY) / 2, pos.z + (b.minZ + b.maxZ) / 2)
    }
    /** Finish the turn exactly on the aim point (it's already within half a degree). */
    private fun snapAim(ring: RouteRing) { val (yaw,pitch) = aim(ring); player.rotate(yaw,pitch) }
    private fun mineForward(ring: RouteRing): Boolean {
        // Forward belongs to the mining group, not the current block's solid/air state.
        // Vanilla may clear a block before handleKeybinds advances to the next target.
        if (context() != activeContext || !ring.walksWhileMining || !ready || !slotReady || !atSavedAim(ring) ||
            !matchesItem("mine",player.mainHandItem) || (ring.awaitClick == true && !clicked) || secrets < (ring.awaitSecrets ?: 0) ||
            player.isShiftKeyDown != ring.miningCrouched || player.lastSentInput.shift != ring.miningCrouched) return false
        return mineWalkRemaining(ring) > RouteMineWalk.STOP_TOLERANCE
    }
    private fun mineWalkRemaining(ring: RouteRing): Double {
        // Odon's room-coordinate transform has a different base orientation than its yaw
        // transform. Convert both the endpoint and saved aim to world space before projecting.
        val target = world(Vec3(ring.mineWalkX!!,ring.mineWalkY!!,ring.mineWalkZ!!))
        return RouteMineWalk.remaining(aim(ring).first,target.x,target.z,player.x,player.z)
    }
    private fun tickAction(ring: RouteRing) {
        crouchedTicks = if (player.pose == net.minecraft.world.entity.Pose.CROUCHING && player.lastSentInput.shift) crouchedTicks + 1 else 0
        if ((ring.awaitClick == true && !clicked) || secrets < (ring.awaitSecrets ?: 0)) { progressAt = ticks; return }
        if (ring.action == "aotv" && aotvRequested) {
            prepareAfterAotv(ring)
            if (aotvConfirmed) finishAction("AOTV teleport confirmed")
            return
        }
        if (ring.action == "boom-term" && boomTerm.attempted) { tickBoomTerm(ring); return }
        if (ring.action in setOf("boom","boom-term")) {
            val target = if (ring.aimAtTarget == true) targetBlock(ring) else BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))
            if (level.getBlockState(target).isAir) {
                trace("${ring.action} skipped: crypt block already absent at $target")
                finishAction("crypt block already absent; skipping")
                return
            }
        }
        if (ring.action == "kill") {
            val next = level.getEntitiesOfClass(Bat::class.java,player.boundingBox.inflate(10.0))
                .filter { it.isAlive && it.distanceToSqr(player) <= 100.0 }
                .minByOrNull { it.distanceToSqr(player) }
            if (next == null) { finishAction("no living bats within 10 blocks"); return }
            killTarget = next
            if (!ready) releaseUse()
        }
        if (ring.action == "terminal") {
            val terminal = mc.gui.screen()?.title?.string?.let { title -> Dungeon.terminalTitles.any { title.contains(it) } } == true
            if (terminal) terminalSeen = true
            else if (terminalSeen && mc.gui.screen() == null) finishAction("terminal closed")
            return
        }
        if (ring.action == "stop") { stop("stop ring"); return }
        if (ring.action == "walk") {
            val target = world(Vec3(ring.tx,ring.ty,ring.tz))
            val distance = hypot(target.x-player.x,target.z-player.z)
            if (walkStart == null) {
                if (!RouteWalkGeometry.landed(player.y,target.y,player.onGround())) {
                    walking = false
                    if (ticks-progressAt > 80) stop("walk waiting for landing at destination level; check target Y")
                    return
                }
                if (distance > 32.0) { stop("walk target more than 32 blocks from actual walk start"); return }
                walkStart = player.position()
                progressAt = ticks
                trace("walk start ${ring.name} actual=$walkStart target=$target")
            }
            val start = walkStart!!
            val finishMiningWalk = ring.mineWalkX != null
            val tolerance = if (finishMiningWalk) RouteMineWalk.ARRIVAL_TOLERANCE else if (ring.edgeWalk == true) 0.025 else 0.15
            val reached = if (finishMiningWalk) distance <= tolerance
                else RouteWalkGeometry.reached(start.x,start.z,target.x,target.z,player.x,player.z,tolerance)
            if (reached) {
                trace("walk arrived ${ring.name} actual=${player.position()} target=$target error=$distance")
                finishAction("walk target reached"); return
            }
            if (distance < bestDistance-0.03) { bestDistance = distance; progressAt = ticks }
            if (ticks-progressAt > 80) { stop("walk blocked; no progress"); return }
            walking = ready
            return
        }
        if (ticks-progressAt > 200) { stop("action stalled"); return }
        if ((ticks-progressAt) % 20 == 19) {
            val hit = player.pick(61.0,1f,false) as? BlockHitResult
            trace("waiting ${ring.name} ready=$ready aim=${aim(ring)} at=${player.yRot}/${player.xRot} sneak=${player.isShiftKeyDown}/${player.lastSentInput.shift} slot=$slotReady hit=${hit?.blockPos} target=${BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))} motion=${motion != null}")
        }
        if (!ready) return
        if (!atSavedAim(ring)) {
            ready = false; motion = null; limiter = null; releaseMining(); releaseUse()
            return
        }
        if (resyncStep == 1) {
            val away = if (player.inventory.selectedSlot == 8) 7 else 8
            if (SwapManager.ensureSelectedSlot(away).success) { resyncStep = 2; trace("resync: swapped away to slot ${away + 1}") }
            return
        }
        if (resyncStep == 2) { resyncStep = 0; slotReady = false } // the item check below swaps back to the action's item
        val required = ring.item?.takeIf { ring.action == "use" } ?: RouteActionItems.required(ring.action)
        if (required != null && (!slotReady || !matchesRing(ring,player.mainHandItem))) {
            releaseUse()
            val slot = (0..8).firstOrNull { matchesRing(ring,player.inventory.getItem(it)) }
                ?: run { stop("missing hotbar item: $required"); return }
            if (!SwapManager.ensureSelectedSlot(slot).success) return
            slotReady = true
            trace("swap action=${ring.action} slot=${slot+1} item=${heldItem()}")
            return
        }
        if (required != null && !SwapManager.ensureSelectedSlot(player.inventory.selectedSlot).success) return
        if (ring.action in setOf("use","aotv","kill","boom","boom-term") && player.lastSentInput.shift) return
        // The server takes your look from your last movement packet. Straight after mining that's still the mining
        // aim, so land exactly on this action's aim and wait until that rotation has actually been sent.
        if (ring.aimAtTarget == true && ring.action in setOf("etherwarp","aotv","use","boom","boom-term")) {
            snapAim(ring)
            val (yaw,pitch) = aim(ring)
            val sentYaw = abs(((player.yRotLast-yaw+180f)%360f+360f)%360f-180f)
            if (sentYaw > 0.001f || abs(player.xRotLast-pitch) > 0.001f) return
        }
        when (ring.action) {
            "look" -> finishAction("rotation complete")
            "etherwarp" -> {
                // lastSentInput confirms vanilla already transmitted sneak before use.
                if (!RouteActionItems.sneakReady(ring.action,player.isShiftKeyDown,player.lastSentInput.shift)) return
                // Crouch takes a tick or two to reach the server and settle the eye height; checking before that
                // aims from the standing eye.
                if (crouchedTicks < 2) return
                val eye = Vec3(player.x, player.y + sneakEye, player.z)
                val point = if (ring.sphere == true) rsaWorld(Vec3(ring.tx,ring.ty,ring.tz)) else world(Vec3(ring.tx,ring.ty,ring.tz))
                val (landed, fits) = if (ring.sphere == true) RsaEther.traverse(eye, eye.add(player.getViewVector(1f).scale(61.0)))
                    else (player.pick(61.0,1f,false) as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }?.blockPos to true
                val target = if (ring.aimAtTarget == true) RsaEther.landingBlock(eye, point) else BlockPos.containing(point)
                if (landed == null || !fits || (ring.etherwarpDown != true && landed != target)) {
                    if ((ticks - progressAt) % 10 == 0) trace("etherwarp miss ${ring.name} eye=$eye aim=${aim(ring)} rot=${player.yRot}/${player.xRot} sent=${player.yRotLast}/${player.xRotLast} lands=$landed fits=$fits target=$target")
                    if (ring.aimAtTarget == true && ticks - progressAt > 80) {
                        stop("${ring.name}: the warp would land on $landed, not $target (a wall in the way, or the route was made with something else here)")
                    }
                    return
                }
                trace("etherwarp target=$landed downward=${ring.etherwarpDown == true}")
                routeUseItem()
                holdSneakUntil = ticks + 20
                finishAction("etherwarp used")
            }
            "boom", "boom-term" -> {
                if (ring.action == "boom-term") {
                    if ((0..8).none { matchesItem("term",player.inventory.getItem(it)) }) { stop("missing hotbar item: Terminator"); return }
                    preBoomMobs = nearbyBoomMobs(ring,includeDead = true).map { it.id }.toSet()
                    boomTerm.attempt()
                }
                val hit = player.pick(player.blockInteractionRange(),1f,false) as? BlockHitResult
                val target = if (ring.aimAtTarget == true) targetBlock(ring) else BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))
                val targetUnderCrosshair = hit?.type == HitResult.Type.BLOCK && hit.blockPos == target
                // One attempt only, including air use if the wall is already gone.
                val result = if (targetUnderCrosshair) Recorders.noteUse().let { mc.gameMode?.useItemOn(player,InteractionHand.MAIN_HAND,hit) }
                    else routeUseItem()
                trace("boom-attempt target=$target targetUnderCrosshair=$targetUnderCrosshair result=$result; continuing without placement confirmation")
                if (ring.action == "boom-term") {
                    trace("boom-term waiting for mob; swapping to Terminator")
                    tickBoomTerm(ring)
                } else finishAction("superboom attempted; continuing")
            }
            "kill" -> { useOwned = true; mc.options.keyUse.isDown = true }
            "aotv" -> {
                // Do not use while either the local or last transmitted sneak state is still held.
                if (!RouteActionItems.sneakReady(ring.action,player.isShiftKeyDown,player.lastSentInput.shift)) return
                aotvRequested = true
                trace("aotv request pos=${player.position()} localSneak=${player.isShiftKeyDown} sentSneak=${player.lastSentInput.shift} aim=${aim(ring)}")
                val result = routeUseItem()
                trace("aotv use result=$result sent=$aotvUseSent; waiting for server teleport")
                // useItem has returned: the AOTV use packet is queued before this slot packet.
                prepareAfterAotv(ring)
            }
            "use" -> {
                val hit = player.pick(player.blockInteractionRange(),1f,false) as? BlockHitResult
                val result = if (hit?.type == HitResult.Type.BLOCK) Recorders.noteUse().let { mc.gameMode?.useItemOn(player,InteractionHand.MAIN_HAND,hit) } else null
                if (result?.consumesAction() != true) routeUseItem()
                finishAction("pickaxe used")
            }
            "jump" -> jumping = true
            "mine" -> {
                val target = BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))
                // Aimed, but something else is under the crosshair (out of reach, or a block in the way): skip it.
                val onTarget = (mc.hitResult as? BlockHitResult)?.let { it.type == HitResult.Type.BLOCK && it.blockPos == target } == true
                if (!onTarget && ring.aimAtTarget == true) { snapAim(ring); mc.hitResult = player.pick(player.blockInteractionRange(),1f,false) }
                if (!level.getBlockState(target).isAir && !onTarget && slotReady && ++mineBlocked > 20) {
                    trace("mine skipped ${ring.name}: $target not under the crosshair")
                    modMessage("Can't hit the block at ${target.x}, ${target.y}, ${target.z} from here; skipping it.")
                    mineBlocked = 0
                    advanceMining(ring)
                }
                else if (level.getBlockState(target).isAir) advanceMining(ring)
                else if (ring.walksWhileMining) {
                    val remaining = mineWalkRemaining(ring)
                    if (remaining < bestDistance-0.03) { bestDistance=remaining; progressAt=ticks }
                    val forward = mineForward(ring)
                    if (walking != forward) trace("mine-walk ${ring.name} forward=$forward remaining=$remaining")
                    walking=forward
                }
            }
        }
    }
    /** Prepare a normal mouse-down before Minecraft consumes the attack key. Vanilla owns mining. */
    @JvmStatic
    fun updateMiningInput() {
        var ring = activeRing
        if (!enabled || recorderMode || editing || ring?.action != "mine" || paused || resumeArmed ||
            recorderBlocks || mc.player == null || mc.gui.screen() != null || !mc.isWindowActive || context() != activeContext) {
            releaseMining()
            return
        }
        var advanced = 0
        while (level.getBlockState(BlockPos.containing(world(Vec3(ring!!.tx,ring.ty,ring.tz)))).isAir) {
            if (++advanced > 128 || (ring.awaitClick == true && !clicked) || secrets < (ring.awaitSecrets ?: 0)) {
                releaseMining(); return
            }
            if (!advanceMining(ring)) { releaseMining(); return }
            ring = activeRing
            if (ring?.action != "mine") { releaseMining(); return }
        }
        if (!ready || !slotReady || !atSavedAim(ring) || !matchesItem("mine",player.mainHandItem) ||
            (ring.awaitClick == true && !clicked) || secrets < (ring.awaitSecrets ?: 0) ||
            player.isShiftKeyDown != ring.miningCrouched || player.lastSentInput.shift != ring.miningCrouched) {
            releaseMining(); return
        }
        val target = BlockPos.containing(world(Vec3(ring.tx,ring.ty,ring.tz)))
        // Use the same hit result Minecraft will consume, so a held attack only touches saved blocks.
        val hit = mc.hitResult as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK || hit.blockPos != target) { releaseMining(); return }
        if (!attackOwned) {
            KeyMapping.click(mc.options.keyAttack.key)
            attackOwned = true
            trace("mine left-click down target=$target item=${heldItem()}")
        }
        mc.options.keyAttack.isDown = true
        mining = target
    }
    private fun advanceMining(previous: RouteRing): Boolean {
        val next = nextAction(previous)
        if (previous.walksWhileMining && !RouteMineWalk.continues(previous,next)) {
            releaseMining()
            trace("mine-walk finish ${previous.name} actual=${player.position()} endpoint=${editorMineWalkTarget(previous)} next=${next?.name}")
            start(RouteMineWalk.finishWalk(previous))
            tickAction(activeRing!!)
            return false
        }
        if (next == null || next.action != "mine" || !controlsReleased()) {
            finishAction("block broken")
            return false
        }
        gates.getOrPut(next.name) { RouteRingGate() }.consume()
        val keepMining = ready && atSavedAim(next) && previous.miningCrouched == next.miningCrouched &&
            next.awaitClick != true && (next.awaitSecrets ?: 0) == 0
        if (!keepMining) releaseMining()
        start(next)
        trace("mine-handoff ${previous.name}->${next.name} continuous=$keepMining crouched=${next.miningCrouched}")
        return true
    }
    private fun nearbyBoomMobs(ring: RouteRing, includeDead: Boolean = false): List<LivingEntity> {
        val target = world(Vec3(ring.tx,ring.ty,ring.tz))
        return level.getEntitiesOfClass(LivingEntity::class.java,AABB(target,target).inflate(6.0))
            .filter { it !is ArmorStand && it !is Player && (includeDead || it.isAlive) && !it.isRemoved && it.distanceToSqr(target) <= 36.0 }
            .sortedBy { it.distanceToSqr(target) }
    }
    private fun acquireBoomMob(ring: RouteRing, entity: Entity) {
        if (boomMob != null || entity !is LivingEntity || entity is ArmorStand || entity is Player) return
        val target = world(Vec3(ring.tx,ring.ty,ring.tz))
        if (entity.distanceToSqr(target) > 36.0 || entity.id in preBoomMobs) return
        boomMob = entity; boomTerm.observe(entity.id,entity.isDeadOrDying || entity.removalReason == Entity.RemovalReason.KILLED)
        trace("boom-term spawn acquired entity=${entity.id} type=${entity.type} uuid=${entity.uuid} dead=${entity.isDeadOrDying}")
    }
    private fun tickBoomTerm(ring: RouteRing) {
        if (boomTerm.complete) { finishAction("boom-term mob died; continuing"); return }
        val targetPosition = world(Vec3(ring.tx,ring.ty,ring.tz))
        if (boomMob == null) {
            val candidates = nearbyBoomMobs(ring,includeDead = true)
            // Prefer a new spawn; an already-present mob must be beside the saved crypt.
            boomMob = candidates.firstOrNull { it.id !in preBoomMobs }
                ?: candidates.firstOrNull { it.isAlive && it.distanceToSqr(targetPosition) <= 4.0 }
            boomMob?.let {
                boomTerm.observe(it.id,it.isDeadOrDying || it.removalReason == Entity.RemovalReason.KILLED)
                trace("boom-term acquired entity=${it.id} uuid=${it.uuid} dead=${it.isDeadOrDying}")
            }
        }
        val mob = boomMob
        if (mob != null) {
            if (mob.isDeadOrDying || mob.removalReason == Entity.RemovalReason.KILLED) boomTerm.death(mob.id)
            if (boomTerm.complete) { finishAction("boom-term mob died; continuing"); return }
            if (mob.isRemoved) {
                releaseUse(); paused = true
                modMessage("Boom-term target disappeared without a death confirmation. Route paused; /lr stop to cancel.")
                return
            }
        }
        val slot = (0..8).firstOrNull { matchesItem("term",player.inventory.getItem(it)) }
            ?: run { stop("missing hotbar item: Terminator"); return }
        if (!SwapManager.ensureSelectedSlot(slot).success) { releaseUse(); return }
        if (!ready || !atSavedAim(ring) || player.lastSentInput.shift || player.isShiftKeyDown) {
            releaseUse()
            if (!atSavedAim(ring)) { ready = false; motion = null; limiter = null }
            return
        }
        // Hold ordinary use at the saved aim, already shooting when the mob appears.
        useOwned = true; mc.options.keyUse.isDown = true
    }
    private fun finishAction(reason: String) {
        val previous = activeRing ?: return
        lastFinishTick = ticks
        lastFinishMoved = previous.action in setOf("etherwarp","aotv")
        val next = nextAction(previous)
        if (next == null || !controlsReleased() || ++handoffsThisTick > 128) { stop(reason); return }
        gates.getOrPut(next.name) { RouteRingGate() }.consume()
        val keepMining = previous.action == "mine" && next.action == "mine" &&
            previous.wantsSneak == next.wantsSneak && atSavedAim(next) && next.awaitClick != true && (next.awaitSecrets ?: 0) == 0
        if (!keepMining) releaseMining()
        releaseUse()
        trace("handoff ${previous.name}->${next.name} reason=$reason sneak=${previous.wantsSneak}->${next.wantsSneak}")
        start(next)
        tickAction(next)
    }
    private fun nextAction(previous: RouteRing): RouteRing? {
        val p = ringLocal(previous)
        return RouteSequence.next(previous,roomRings(),gates.filterValues { it.awaitingEntry }.keys,p.x,p.y,p.z)
    }
    private fun addDigDown(position: Vec3) {
        val scope = context() ?: return modMessage("Enter the dungeon room first.")
        if (activeRing != null || Recorders.busy) return modMessage("Stop the active route first.")
        if (listOf(position.x,position.y,position.z).any { !it.isFinite() }) return modMessage("Invalid coordinates.")
        val block = BlockPos.containing(position)
        // Accept either the solid starting block or standing coordinates immediately above it.
        val first = if (level.getBlockState(block).isAir) block.below() else block
        if (level.getBlockState(first).isAir) return modMessage("No starting block here. Supply the coordinates of the first block or your standing position above it.")
        val feet = local(Vec3(position.x,first.y+1.0,position.z))
        val firstTarget = local(Vec3(position.x,first.y+0.5,position.z))
        val used = roomRings().map { it.name }.toSet()
        val names = generateSequence(1) { it+1 }.map { "ring_$it" }.filter { it !in used }.take(3).toList()
        val nodes = RouteSequence.digDown(names,scope,selectedRoute(),feet.x,floor(firstTarget.y).toInt(),feet.z,relativeYaw(player.yRot),ringRadius)
        if (roomRings().any { it.samePlacement(nodes.first()) }) return modMessage("A mine node already exists here. Remove/edit it before adding this chain.")
        persist(rings + nodes,selectAfter=nodes.first()) {
            modMessage("Added mine $first, mine ${first.below()}, then etherwarp straight down. /lr play")
            trace("digdown added at=$position first=$first nodes=$names")
        }
    }
    private fun prepareAfterAotv(previous: RouteRing) {
        if (!aotvUseSent || paused || resumeArmed || mc.gui.screen() != null || !mc.isWindowActive || context() != activeContext) return
        // Only pre-equip an explicit successor; an unrelated entered ring is not committed yet.
        val next = roomRings().firstOrNull { it.name == previous.next } ?: return
        if (RouteActionItems.required(next.action) == null) return
        val slot = (0..8).firstOrNull { matchesItem(next.action,player.inventory.getItem(it)) } ?: return
        // Keep the normal swap guard. If another module used this tick's swap, retry next tick.
        if (!SwapManager.ensureSelectedSlot(slot).success) return
        if (aotvPreparedNode != next.name) {
            aotvPreparedNode = next.name
            trace("aotv pre-equip ${previous.name}->${next.name} action=${next.action} slot=${slot+1} item=${heldItem()} confirmed=$aotvConfirmed")
        }
    }
    private fun routeUseItem(): net.minecraft.world.InteractionResult? {
        packetUseDirection = Direction(player.yRot,player.xRot)
        Recorders.noteUse()
        return try { mc.gameMode?.useItem(player,InteractionHand.MAIN_HAND) }
        finally { packetUseDirection = null }
    }
    private fun relativeYaw(yaw: Float) = if (Dungeon.inBoss) yaw else Dungeon.currentRoom?.getRelativeYaw(yaw) ?: yaw
    fun editorNodes(): List<RouteRing> = RouteEditing.ordered(roomRings())
    fun editorSelected(): RouteRing? = roomRings().firstOrNull { it.name == selectedNode && selectedNodeContext == context() && selectedNodeRoute == selectedRoute() }
    fun editorTitle() = "${context()?.removePrefix("room:") ?: "Unknown room"} / route ${selectedRoute()}"
    fun editorPosition(node: RouteRing) = world(Vec3(node.x,node.y,node.z))
    fun editorTarget(node: RouteRing) = world(Vec3(node.tx,node.ty,node.tz))
    fun editorAim(node: RouteRing): Pair<Float,Float> = (if (Dungeon.inBoss) node.yaw else Dungeon.currentRoom?.getRealYaw(node.yaw) ?: node.yaw) to node.pitch
    fun editorSelect(id: String) { selectNode(id) }
    fun openEditor() {
        if (mc.player == null || context() == null) return modMessage("Enter a known dungeon room first.")
        if (Recorders.busy) return modMessage("Stop the movement recorder first.")
        stop("editing"); editing = true; paused = false
        routeMode.selected = Mode.ActionRings; lastMode = Mode.ActionRings; if (!enabled) toggle()
        if (editorSelected() == null) {
            val p = local(player.position())
            roomRings().minByOrNull { Vec3(it.x,it.y,it.z).distanceToSqr(p) }?.let { rememberNode(it) }
        }
        scheduleTask { mc.gui.setScreen(RouteEditorScreen()) }
    }
    fun editorAdd(kind: String, append: Boolean) {
        if (mc.player == null) return
        val normalized = RouteActionItems.normalize(kind)
        val down = normalized == "etherwarp-down"
        val edge = normalized == "walk-edge"
        val action = if (down) "etherwarp" else if (edge) "walk" else normalized
        val selected = if (append) editorSelected() ?: nearest() ?: return else null
        val tail = selected
        var destination: Vec3? = null
        if (action == "walk") {
            if (edge) {
                val (x,z) = RouteWalkGeometry.edge(player.x,player.z,player.yRot)
                destination = Vec3(x,player.y,z)
            } else {
                val hit = player.pick(32.0,1f,false) as? BlockHitResult
                if (hit?.type != HitResult.Type.BLOCK) return modMessage("Look at the floor where the walk should end.")
                destination = Vec3(hit.blockPos.x+0.5,hit.blockPos.y+1.0,hit.blockPos.z+0.5)
            }
        }
        stop("adding action")
        add(nextName(),action,destination=destination,appendTo=tail,down=down,edge=edge,
            crouch=if (edge) true else if (action == "mine") tail?.takeIf { it.action=="mine" }?.miningCrouched ?: editorCrouched else null)
    }
    fun editorBlock(mode: String, coordinates: BlockPos? = null) {
        if (mc.player == null || context() == null) return
        val selected = editorSelected() ?: nearest() ?: return
        if (selected.action != "mine") return modMessage("Select a mining node first. /lr select nearest or /lr editor")
        val group = RouteEditing.miningGroup(roomRings(),selected)
        val block = when (mode) {
            "below" -> BlockPos.containing(editorTarget(selected)).below()
            "coords" -> coordinates ?: return
            else -> {
                val hit = player.pick(player.blockInteractionRange(),1f,false) as? BlockHitResult
                if (hit?.type != HitResult.Type.BLOCK) return modMessage("Look at a block to toggle its mining target.")
                hit.blockPos
            }
        }
        val existing = group.firstOrNull { BlockPos.containing(editorTarget(it)) == block }
        if (existing != null && mode != "look") { selectNode(existing.name); return modMessage("That mining target already exists; selected it.") }
        stop("editing mining targets")
        if (existing != null) {
            persist(RouteSequence.remove(rings,existing),selectAfter=group.firstOrNull { it != existing }) {
                modMessage("Removed mining target $block.")
            }
            return
        }
        val target = local(Vec3.atCenterOf(block))
        val node = selected.copy(name=nextName(),tx=target.x,ty=target.y,tz=target.z,next=null,awaitClick=false,awaitSecrets=0,
            yaw=if (mode=="below") selected.yaw else relativeYaw(player.yRot),
            pitch=if (mode=="below") selected.pitch else player.xRot,isStart=false)
        persist(RouteEditing.insertAfter(rings,selected,node),selectAfter=node) {
            modMessage("Added mining target $block after selected action. Saved your exact aim; /lr play to test.")
        }
    }
    fun editorChange(change: (RouteRing) -> RouteRing) { editNode(change) }
    fun editorSetCrouch(state: Boolean) {
        val node = editorSelected() ?: nearest() ?: return
        if (node.action !in setOf("mine","walk")) return modMessage("Select a mining or walking node first.")
        val group = if (node.action=="mine") RouteEditing.miningGroup(roomRings(),node).toSet() else setOf(node)
        stop("editing crouch stance")
        persist(rings.map { if (it in group) it.copy(crouch=state) else it })
    }
    fun editorMineWalkTarget(node: RouteRing): Vec3? = if (node.walksWhileMining) world(Vec3(node.mineWalkX!!,node.mineWalkY!!,node.mineWalkZ!!)) else null
    fun editorMineWalkHere() { if (mc.player != null) editorSetMineWalk(player.position()) }
    fun editorSetMineWalk(destination: Vec3?) {
        val node = editorSelected() ?: nearest() ?: return
        if (node.action != "mine") return modMessage("Select a mining node first.")
        val group = RouteEditing.miningGroup(roomRings(),node).toSet()
        val end = destination?.let { local(it) }
        if (end != null && listOf(end.x,end.y,end.z).any { !it.isFinite() })
            return modMessage("Enter a valid stopping position: X Y Z.")
        stop("editing walk while mining")
        persist(rings.map { if (it in group) it.copy(mineWalkX=end?.x,mineWalkY=end?.y,mineWalkZ=end?.z) else it }) {
            modMessage(if (destination == null) "Walk while mining disabled for this group." else "Walk while mining: stop point saved at $destination. Starts from your position after preceding actions, keeping each mine's saved aim and crouch.")
            trace("mine-walk edit nodes=${group.map { it.name }} destination=$destination")
        }
    }
    fun editorSetPosition(pos: Vec3) { editNode { val p = local(pos); it.copy(x=p.x,y=p.y,z=p.z) } }
    fun editorSetTarget(pos: Vec3) { editNode { val p = local(pos); it.copy(tx=p.x,ty=p.y,tz=p.z,etherwarpDown=false) } }
    fun editorTargetFeet() { if (mc.player != null) editorSetTarget(player.position()) }
    fun editorCaptureTarget() {
        val node = editorSelected() ?: return
        val hit = player.pick(if (node.action == "etherwarp") 61.0 else player.blockInteractionRange(),1f,false) as? BlockHitResult
        if (hit?.type != HitResult.Type.BLOCK) return modMessage("Look at the block to target first.")
        val target = local(Vec3.atCenterOf(hit.blockPos))
        editNode { it.copy(tx=target.x,ty=target.y,tz=target.z,yaw=relativeYaw(player.yRot),pitch=player.xRot,etherwarpDown=false) }
    }
    fun editorSetAim(yaw: Float, pitch: Float) { editNode { it.copy(yaw=relativeYaw(yaw),pitch=pitch) } }
    fun editorCaptureAim() { if (mc.player != null) editorSetAim(player.yRot,player.xRot) }
    fun editorHere() { if (mc.player != null) editorSetPosition(player.position()) }
    fun editorApplyKind(kind: String) {
        if (kind == "walk-edge") {
            editNode { node ->
                val pos = editorPosition(node)
                val (x,z) = RouteWalkGeometry.edge(pos.x,pos.z,editorAim(node).first)
                val target = local(Vec3(x,pos.y,z))
                node.copy(action="walk",tx=target.x,ty=target.y,tz=target.z,crouch=true,edgeWalk=true,etherwarpDown=false)
            }
        } else editNode { it.copy(action=if (kind=="etherwarp-down") "etherwarp" else RouteActionItems.normalize(kind),
            etherwarpDown=kind=="etherwarp-down",edgeWalk=false,pitch=if (kind=="etherwarp-down") 90f else it.pitch) }
    }
    private val editorBindNames = listOf("Open route editor","Add selected editor action","Toggle mining target","Select nearest route node","Continue waiting route action","Pause route","Resume route")
    fun editorBindLabel(index: Int): String = (getSettingByName(editorBindNames[index]) as? quoi.module.settings.impl.KeybindComponent)?.getKeyName() ?: "None"
    fun editorSetBind(index: Int, key: Int) {
        val setting = getSettingByName(editorBindNames[index]) as? quoi.module.settings.impl.KeybindComponent ?: return
        setting.value.modifiers.clear(); setting.value.key = quoi.api.input.Keyboard.key(key)
        quoi.config.Config.save()
    }
    fun editorDelete() {
        val node = editorSelected() ?: nearest() ?: return
        val next = RouteEditing.sequence(roomRings(),node).firstOrNull { it != node }
        stop("deleting node")
        persist(RouteSequence.remove(rings,node),selectAfter=next)
    }
    fun editorSelectStart() {
        if (mc.player == null) return
        val node = roomRings().filter { it.isStart==true }.minByOrNull { editorPosition(it).distanceToSqr(player.position()) }
            ?: return modMessage("Mark a node as Start in the Actions tab first.")
        selectNode(node.name)
    }
    fun editorLink(id: String) {
        val node = editorSelected() ?: nearest() ?: return
        val destination = if (id == "off") null else findNode(id) ?: return modMessage("Unknown next node; /lr list")
        val next = runCatching { RouteEditing.link(rings,node,destination) }.getOrElse { return modMessage(it.message ?: "Invalid sequence link.") }
        stop("editing sequence link"); persist(next)
    }
    fun editorMove(delta: Int) {
        val node = editorSelected() ?: nearest() ?: return
        val next = RouteEditing.move(rings,node,delta)
        if (next == rings) return modMessage("Already at that end of the sequence.")
        stop("reordering sequence"); persist(next)
    }
    fun editorHistory(redo: Boolean) {
        val scope = context() ?: return modMessage("Enter the room to undo/redo its edits.")
        val snapshot = (if (redo) editHistory.peekRedo(scope) else editHistory.peekUndo(scope))
            ?: return modMessage("Nothing to ${if (redo) "redo" else "undo"} in this room this session.")
        val current = rings.filter { it.context == scope }
        stop("${if (redo) "redo" else "undo"} editing")
        persist(rings.filterNot { it.context == scope }+snapshot,recordHistory=false) {
            if (redo) editHistory.commitRedo(scope,current) else editHistory.commitUndo(scope,current)
            if (editorSelected() == null) roomRings().firstOrNull()?.let { rememberNode(it) }
        }
    }
    fun editorRoute(slot: Int) {
        val scope = context() ?: return
        if (slot !in 1..2) return
        val next = routeSelections.toMutableMap().apply { put(scope,slot) }
        if (ConfigSystem.save(routeSelectionsFile,next).isSuccess) {
            stop("room route changed"); editing = true; gates.clear()
            routeSelections.clear(); routeSelections.putAll(next)
            roomRings().firstOrNull()?.let { rememberNode(it) }
        }
    }
    fun editorPlay() {
        if (context() == null) return modMessage("Enter a known dungeon room first.")
        if (Recorders.busy) return modMessage("Stop the movement recorder first.")
        stop("playback armed"); editing = false; paused = false; gates.clear(); gateContext = context()
        routeMode.selected = Mode.ActionRings; lastMode = Mode.ActionRings; if (!enabled) toggle()
        roomRings().forEach { gates[it.name] = RouteRingGate(false) }
        modMessage("Close the editor/chat and release movement keys. Playing this room's route ${selectedRoute()}.")
    }
    /** For /rr seed: play this room's selected route while Room Recorder records. Returns why it can't, or null. */
    fun beginSeed(): String? {
        if (context() == null) return "Enter a known dungeon room first."
        if (roomRings().isEmpty()) return "No Legit Routes rings in this room's route ${selectedRoute()}. /lr rsa import 2, then /lr route 2."
        stop("seeding"); editing = false; paused = false; gates.clear(); gateContext = context()
        routeMode.selected = Mode.ActionRings; lastMode = Mode.ActionRings; if (!enabled) toggle()
        roomRings().forEach { gates[it.name] = RouteRingGate(false) }
        seeding = true
        return null
    }
    fun endSeed() { if (seeding) { seeding = false; stop("recording finished") } }
    fun editorTest() {
        val node = editorSelected() ?: nearest() ?: return
        if (Recorders.busy) return modMessage("Stop the movement recorder first.")
        stop("selected sequence test"); editing = false; paused = false
        routeMode.selected = Mode.ActionRings; lastMode = Mode.ActionRings; if (!enabled) toggle()
        gates.clear(); roomRings().forEach { gates[it.name] = RouteRingGate() }
        pendingTest = RouteEditing.sequence(roomRings(),node).first().name
        pendingTestContext = context(); pendingTestRoute = selectedRoute()
        modMessage("Close the editor/chat and release movement keys. Testing this sequence from your current position.")
    }
    private fun triggerAction() {
        val ring = activeRing ?: return modMessage("No active route action.")
        clicked = true; secrets = maxOf(secrets,ring.awaitSecrets ?: 0)
        trace("manual trigger action=${ring.name}")
    }
    private fun findNode(id: String): RouteRing? = roomRings().firstOrNull { it.name == id }
        ?: id.toIntOrNull()?.let { editorNodes().getOrNull(it-1) }
    private fun rememberNode(ring: RouteRing) {
        selectedNode = ring.name; selectedNodeContext = ring.context; selectedNodeRoute = ring.routeSlot
    }
    private fun selectNode(id: String) {
        if (id == "nearest") { selectedNode = null; selectedNodeContext = null }
        val ring = if (id == "nearest") nearest() else findNode(id)
        if (ring == null) { if (id != "nearest") modMessage("Unknown node. /lr list shows numbers and IDs."); return }
        stop("editing node"); editing = true; rememberNode(ring); describeNode(ring)
    }
    private fun editNode(change: (RouteRing) -> RouteRing) {
        val old = nearest() ?: return
        val next = change(old)
        if (!next.valid()) return modMessage("Invalid node settings; nothing saved.")
        stop("editing node")
        persist(rings.map { if (it == old) next else it },selectAfter=next) { editorSelected()?.let { describeNode(it) } }
    }
    private fun describeNode(ring: RouteRing) {
        modMessage("Selected ${ring.name}: ${ring.action}; pos=${world(Vec3(ring.x,ring.y,ring.z))}; target=${if (ring.etherwarpDown == true) "straight down (automatic)" else world(Vec3(ring.tx,ring.ty,ring.tz))}; yaw/pitch=${aim(ring)}; crouch=${ring.crouch == true}; radius=${ring.radius}; mineWalk=${editorMineWalkTarget(ring) ?: "off"}; next=${ring.next ?: "ring entry"}")
    }
    private fun addEdgeWalk() {
        if (mc.player == null) return
        val (x,z) = RouteWalkGeometry.edge(player.x,player.z,player.yRot)
        add(nextName(),"walk",Vec3(x,player.y,z),true,true)
    }
    private fun atSavedAim(ring: RouteRing): Boolean {
        val (yaw,pitch) = aim(ring)
        val yawError = abs(((player.yRot-yaw+180f)%360f+360f)%360f-180f)
        // Aims worked out from where you stand shift a little as you settle; the crosshair check before clicking is what counts.
        val tolerance = if (ring.aimAtTarget == true) 0.5f else 0.001f
        return yawError <= tolerance && abs(player.xRot-pitch) <= tolerance
    }
    /** A use ring with its own item (Hyperion, pearl... from an RSA import) needs that item; others the action's usual one. */
    private fun matchesRing(ring: RouteRing, stack: ItemStack) =
        if (ring.action == "use" && ring.item != null) !stack.isEmpty && stack.skyblockId == ring.item else matchesItem(ring.action,stack)
    private fun matchesItem(action: String, stack: ItemStack) = !stack.isEmpty && RouteActionItems.matches(action,stack.skyblockId,stack.`is`(ItemTags.PICKAXES))
    private fun releaseUse() { if (useOwned) mc.options.keyUse.isDown = false; useOwned = false }
    private fun releaseMining() {
        if (attackOwned) {
            mc.options.keyAttack.isDown = false
            trace("mine left-click up target=$mining")
        }
        attackOwned = false; mining = null
    }
    private fun resume() {
        if (activeRing != null && (mc.player == null || context() != activeContext)) return modMessage("Return to the same room/phase first.")
        releaseUse(); resumeArmed = true; motion = null; limiter = null; ready = false; progressAt = ticks
        if (recorderMode) { paused = false; resumeArmed = false }
        if (recorderMode) Recorders.resume()
        modMessage("Close chat and release movement keys to resume.")
    }
    private fun stop(reason: String) {
        if (activeRing != null) { trace("stop ${activeRing?.name}: $reason"); modMessage("Route: $reason") }
        activeRing = null; pendingTest = null; walking = false; jumping = false; ready = false; resumeArmed = false; motion = null; limiter = null; releaseMining(); releaseUse(); killTarget = null; boomMob = null; boomTerm = BoomTermProgress(); preBoomMobs = emptySet()
    }
    private fun trace(message: String) { if (diagnostics) logger.info("[LegitRoutes] $message") }
    override fun onDisable() { stop("module disabled"); gates.clear(); paused = false }
}
