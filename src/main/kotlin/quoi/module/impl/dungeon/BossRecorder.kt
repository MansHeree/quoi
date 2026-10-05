package quoi.module.impl.dungeon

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
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.module.Module
import quoi.module.ModuleManager
import quoi.module.impl.dungeon.recorder.*
import quoi.utils.ChatUtils.modMessage
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.RotationUtils
import quoi.utils.skyblock.player.RotationUtils.rotate
import quoi.utils.skyblock.player.SwapManager
import java.io.File
import net.minecraft.world.phys.Vec3
import quoi.api.colour.Colour
import quoi.utils.render.drawLine
import quoi.utils.render.drawText
import kotlin.math.cos
import kotlin.math.sin

@AlwaysActive
object BossRecorder : Module("Boss Recorder", desc = "Record and replay your own F7/M7 boss movement with /bossroute.") {
    private val startRings by switch("Start rings", true, "Walk into enabled recording rings to replay them.")
    private val smoothCamera by switch("Smooth camera", true, "Smooth recorded camera velocity between samples without changing movement timing.")
    private val driftLimit by slider("Drift limit", 1.0, 0.25, 3.0, 0.25, "Stop playback when this far from the recorded position.", unit = "blocks")
    private val folder = File(configPath, "boss_recordings").apply { mkdirs() }
    private val ringsFile = File(configPath, "boss_recording_rings.json")
    private val rings = ConfigSystem.load(ringsFile) { mutableListOf<BossStartRing>() }
    private val entries = mutableMapOf<String, BossRingEntry>()
    private val enteringInputs = BossRingInputs()
    private var ringStart = false
    private var entryCamera: Pair<Float, Float>? = null
    private val paused = mutableListOf<Module>()
    private var recording: MutableList<BossFrame>? = null
    private var playback: BossRecording? = null
    private var routeLabel = ""
    private var floor = ""
    private var phase = ""
    private var armed = false
    private var frameUsed = false
    private var index = 0
    private var attackHeld = false
    private var useHeld = false
    private var sessionPaused = false
    private var resumeArmed = false
    private var pausePosition: net.minecraft.world.phys.Vec3? = null
    private var pauseYaw = 0f
    private var pausePitch = 0f
    private val cameraSamples = mutableListOf<BossCameraSample>()
    private val busy get() = recording != null || playback != null

    init {
        val cmd = BaseCommand("bossroute", "br")
        cmd.sub("record") { routeName: String -> beginRecord(routeName) }.description("Record a new boss route; existing names are protected.")
        cmd.sub("play") { routeName: String -> beginPlay(routeName) }.description("Replay a saved boss route from its starting point.")
        cmd.sub("stop") { finish("stopped") }.description("Stop playback or save the current recording.")
        cmd.sub("pause") { pauseSession("paused") }.description("Pause recording or playback.")
        cmd.sub("resume") { resumeSession() }.description("Resume the paused recording or playback.")
        cmd.sub("delete") { routeName: String -> deleteRecording(routeName) }.description("Move a saved recording to the deleted backup folder.")
        cmd.sub("ring") { routeName: String -> addRing(routeName) }.description("Enable a playback ring at a recording's start.")
        cmd.sub("unring") { routeName: String ->
            rings.removeAll { it.name == routeName }
            entries.remove(routeName)
            ConfigSystem.save(ringsFile, rings)
            modMessage("Removed start ring for $routeName; recording kept.")
        }.description("Remove a playback ring without deleting the recording.")
        cmd.sub("list") { modMessage("Boss recordings: " + folder.listFiles().orEmpty().filter { it.extension == "json" }.joinToString { it.nameWithoutExtension }) }
        cmd.register()

        on<TickEvent.Start>(Priority.LOWEST) {
            if (!busy) tickRings()
            if (!busy) return@on
            if (mc.player == null || Dungeon.isDead || !sameContext()) return@on finish("boss floor/phase changed or player unavailable")
            if (sessionPaused) return@on
            if (armed) {
                if (mc.screen != null) return@on
                armed = false
                if (resumeArmed && !atPausePosition()) {
                    sessionPaused = true
                    return@on modMessage("Return to the pause position and direction before resuming.")
                }
                if (!resumeArmed && !ringStart && playback != null && !atStart(playback!!.frames.first())) return@on finish("stand at the recorded start and face its direction")
                resumeArmed = false
                modMessage(if (recording != null) "Recording $routeLabel. /bossroute stop saves it." else "Playing $routeLabel. Move the mouse or press a key to stop.")
            } else if (mc.screen != null) return@on pauseSession("screen opened; /bossroute resume to continue")
            frameUsed = false
            val route = playback ?: return@on
            if (index >= route.frames.size) return@on finish("playback complete")
            val frame = route.frames[index]
            val distance = BossReplayChecks.distance(frame, player.x, player.y, player.z)
            if (distance > driftLimit) return@on finish("position drift ${"%.2f".format(distance)} blocks at tick $index")
            if (itemId(player.inventory.getItem(frame.slot)) != frame.item) return@on finish("hotbar item mismatch in slot ${frame.slot + 1}")
            if (!SwapManager.swapToSlot(frame.slot).success) return@on finish("hotbar slot could not be selected")
            player.rotate(frame.yaw, frame.pitch)
            mc.hitResult = player.pick(player.blockInteractionRange(), 1f, false)
            mc.crosshairPickEntity = null
            setActions(frame.attack, frame.use)
        }

        on<KeyEvent.Input>(Priority.LOWEST) {
            if (!busy || armed || sessionPaused || mc.screen != null) return@on
            val route = playback
            if (route != null) {
                val physicalInputs = inputMask(clientInput)
                if (enteringInputs.isManual(physicalInputs)) {
                    finish("manual movement input")
                    return@on
                }
                val f = route.frames.getOrNull(index) ?: return@on
                input = MutableInput(f.forward, f.backward, f.left, f.right, f.jump, f.sneak, f.sprint)
                frameUsed = true
            } else {
                val frames = recording ?: return@on
                if (frames.size >= 12000) return@on finish("10-minute recording limit")
                frames.add(BossFrame(player.x, player.y, player.z, player.yRot, player.xRot,
                    input.forward, input.backward, input.left, input.right,
                    input.jump, input.shift, input.sprint, player.inventory.selectedSlot,
                    itemId(player.mainHandItem), mc.options.keyAttack.isDown, mc.options.keyUse.isDown))
            }
        }
        on<TickEvent.End> { if (playback != null && frameUsed && !sessionPaused && !armed) index++ }
        on<KeyEvent.Press>(Priority.HIGHEST) {
            if (playback != null && !armed && !sessionPaused) {
                if (key == mc.options.keyChat.key.value || key == mc.options.keyCommand.key.value) pauseSession("chat opened")
                else finish("manual keyboard input")
            }
        }
        on<MouseEvent.Move>(Priority.HIGHEST) { if (playback != null && !armed && !sessionPaused && (mx != 0.0 || my != 0.0)) finish("manual mouse movement") }
        on<MouseEvent.Click>(Priority.HIGHEST) { if (playback != null && !armed && !sessionPaused && state) finish("manual mouse click") }
        on<MouseEvent.Scroll>(Priority.HIGHEST) { if (playback != null && !armed && !sessionPaused) finish("manual scroll") }
        on<WorldEvent.Change> { if (busy) finish("world changed"); entries.clear() }
        on<RenderEvent.World> {
            if (!startRings || !Dungeon.inBoss) return@on
            rings.filter { ringContext(it) }.forEach { ring ->
                val center = Vec3(ring.x, ring.y + 0.03, ring.z)
                if (player.position().distanceToSqr(center) > 4096) return@forEach
                val points = (0..48).map { i ->
                    val angle = i * Math.PI * 2 / 48
                    center.add(0.35*cos(angle), 0.0, 0.35*sin(angle))
                }
                ctx.drawLine(points, Colour.CYAN, false, 3f)
                ctx.drawText(net.minecraft.network.chat.Component.literal(ring.name), center.add(0.0,0.5,0.0), Colour.CYAN, depth = false)
                val yaw = Math.toRadians(ring.yaw.toDouble())
                ctx.drawLine(listOf(center, center.add(-sin(yaw)*0.7, 0.0, cos(yaw)*0.7)), Colour.YELLOW, false, 3f)
            }
        }
    }

    @JvmStatic
    fun cameraFrame(partialTick: Float, yaw: Float, pitch: Float): FloatArray? {
        if (!busy || armed || sessionPaused || mc.screen != null) return null
        recording?.let { frames ->
            if (frames.isNotEmpty() && cameraSamples.size < 1000000) {
                val tick = (frames.size - 1 + partialTick.toDouble()).coerceAtLeast(0.0)
                if (cameraSamples.lastOrNull()?.tick?.let { tick > it } != false) cameraSamples.add(BossCameraSample(tick, yaw, pitch))
            }
            return null
        }
        val route = playback ?: return null
        val tick = (index - 1 + partialTick.toDouble()).coerceAtLeast(0.0)
        val sample = BossCameraTrack.sample(route.camera.orEmpty(), tick, smoothCamera)
            ?: route.frames.getOrNull((index-1).coerceAtLeast(0))?.let { BossCameraSample(tick,it.yaw,it.pitch) } ?: return null
        val entry = entryCamera
        if (entry != null && tick < 3.0) {
            val u = (tick/3.0).toFloat().coerceIn(0f,1f)
            val blend = u*u*(3-2*u)
            val delta = ((sample.yaw-entry.first+180f)%360f+360f)%360f-180f
            return floatArrayOf(entry.first+delta*blend, entry.second+(sample.pitch-entry.second)*blend)
        }
        return floatArrayOf(sample.yaw, sample.pitch)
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
        val f = route.frames.first()
        rings.removeAll { it.name == name }
        rings.add(BossStartRing(name,route.floor,route.phase,f.x,f.y,f.z,f.yaw))
        entries[name] = BossRingEntry()
        ConfigSystem.save(ringsFile,rings)
        modMessage("Start ring enabled for $name at ${f.x}, ${f.y}, ${f.z}. Leave and walk into it to play.")
    }

    private fun ringContext(ring: BossStartRing) = Dungeon.floor?.name == ring.floor &&
        (Floor7.getPhase().name == "Unknown" || Floor7.getPhase().name == ring.phase)

    private fun tickRings() {
        if (!startRings || mc.player == null || !Dungeon.inBoss || Dungeon.isDead || mc.screen != null) return
        var entered: BossStartRing? = null
        rings.forEach { ring ->
            val inside = ringContext(ring) && player.position().distanceToSqr(Vec3(ring.x,ring.y,ring.z)) <= 0.35*0.35
            if (entries.getOrPut(ring.name) { BossRingEntry() }.update(inside) && entered == null) entered = ring
        }
        entered?.let { beginPlay(it.name, true) }
    }

    private fun atPausePosition() = pausePosition?.let { mc.player?.position()?.distanceTo(it)?.let { d -> d <= 0.35 } } == true &&
        mc.player?.let { BossReplayChecks.yawError(it.yRot, pauseYaw) <= 5f && kotlin.math.abs(it.xRot-pausePitch) <= 5f } == true

    private fun pauseSession(reason: String) {
        if (!busy || sessionPaused) return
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
        modMessage("Boss recorder paused: $reason. Resume at $pausePosition, yaw $pauseYaw, pitch $pausePitch.")
    }

    private fun resumeSession() {
        if (!busy || !sessionPaused) return modMessage("No paused recording/playback.")
        if (!sameContext() || !atPausePosition()) return modMessage("Return to the pause position and direction in the same boss phase before resuming.")
        sessionPaused = false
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
        modMessage(if (result.isSuccess) "Deleted $routeName (backup kept in boss_recordings/deleted)." else "Could not delete $routeName: ${result.exceptionOrNull()?.message}")
    }

    private fun itemId(stack: ItemStack) = stack.skyblockId ?: BuiltInRegistries.ITEM.getKey(stack.item).toString()

    private fun sameContext() = Dungeon.inBoss && Dungeon.floor?.name == floor && (Floor7.getPhase().name == "Unknown" || Floor7.getPhase().name == phase)
    private fun atStart(f: BossFrame) = BossReplayChecks.distance(f, player.x, player.y, player.z) <= 0.35 &&
        BossReplayChecks.yawError(player.yRot, f.yaw) <= 5f && kotlin.math.abs(player.xRot-f.pitch) <= 5f

    private fun prepare(routeName: String): Boolean {
        if (busy) { modMessage("Stop the current recording/playback first."); return false }
        if (!BossReplayChecks.validName(routeName)) { modMessage("Use letters, numbers, underscores or hyphens for the name."); return false }
        if (!Dungeon.inBoss || Dungeon.floor?.floorNumber != 7 || mc.player == null) { modMessage("Start inside the F7/M7 boss room."); return false }
        routeLabel = routeName
        floor = Dungeon.floor!!.name
        phase = Floor7.getPhase().takeIf { it.name != "Unknown" }?.name ?: Floor7.getPhaseAt().name
        index = 0
        enteringInputs.arm(0)
        ringStart = false
        entryCamera = null
        sessionPaused = false
        resumeArmed = false
        cameraSamples.clear()
        armed = true
        return true
    }

    private fun pauseAutomation() {
        val conflicts = setOf("Auto P3", "Auto P5", "Simon Says", "Dungeon Breaker", "Auto Routes", "Auto Clicker")
        ModuleManager.modules.filter { it.enabled && it.name in conflicts }.forEach { paused.add(it); it.toggle() }
        RotationUtils.cancelRotationTask()
    }

    private fun beginRecord(routeName: String) {
        if (!prepare(routeName)) return
        if (File(folder, "$routeName.json").exists()) { modMessage("That recording already exists. Choose a new name."); return }
        recording = mutableListOf()
        pauseAutomation()
        modMessage("Recording armed; close chat to begin.")
    }

    private fun beginPlay(routeName: String, fromRing: Boolean = false) {
        if (!prepare(routeName)) return
        val file = File(folder, "$routeName.json")
        val route = runCatching { file.reader().use { ConfigSystem.gson.fromJson(it, BossRecording::class.java) } }.getOrNull()
        if (route == null || !runCatching { BossReplayChecks.validate(route) }.getOrDefault(false)) { modMessage("Recording is missing or invalid."); return }
        if (route.floor != floor || route.phase != phase) { modMessage("This route requires ${route.floor} ${route.phase}."); return }
        if (!fromRing && !atStart(route.frames.first())) {
            val f = route.frames.first()
            modMessage("Start at ${f.x}, ${f.y}, ${f.z}; yaw ${f.yaw}, pitch ${f.pitch} (within 0.35 blocks / 5 degrees).")
            return
        }
        ringStart = fromRing
        if (fromRing) {
            enteringInputs.arm(inputMask(player.input.keyPresses))
            entryCamera = player.yRot to player.xRot
        }
        playback = route
        pauseAutomation()
        modMessage(if (fromRing) "Start ring: $routeName" else "Playback armed; close chat to begin.")
    }

    private fun setActions(attack: Boolean, use: Boolean) {
        if (attack && !attackHeld) KeyMapping.click(mc.options.keyAttack.key)
        if (use && !useHeld) KeyMapping.click(mc.options.keyUse.key)
        mc.options.keyAttack.isDown = attack
        mc.options.keyUse.isDown = use
        attackHeld = attack
        useHeld = use
    }

    private fun finish(reason: String) {
        if (!busy) return
        val frames = recording
        val wasPlaying = playback != null
        recording = null
        playback = null
        armed = false
        sessionPaused = false
        if (wasPlaying) {
            setActions(false, false)
            mc.gameMode?.stopDestroyBlock()
            mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false, false, false, false, false, false, false)
        }
        if (!frames.isNullOrEmpty()) {
            val route = BossRecording(version = 2, floor = floor, phase = phase, frames = frames, camera = cameraSamples.toList())
            val result = ConfigSystem.save(File(folder, "$routeLabel.json"), route)
            if (result.isSuccess) addRing(routeLabel)
            modMessage(if (result.isSuccess) "Saved $routeLabel: ${frames.size} ticks ($floor $phase). $reason" else "Could not save $routeLabel; check latest.log.")
        } else modMessage("Boss recorder: $reason")
        logger.info("[BossRecorder] name=$routeLabel tick=$index reason=$reason recorded=${frames?.size ?: 0}")
        if (paused.isNotEmpty()) modMessage("Conflicting automation stays off: ${paused.joinToString { it.name }}. Re-enable it when needed.")
        paused.clear()
    }

    override fun onDisable() { finish("module disabled") }
}
