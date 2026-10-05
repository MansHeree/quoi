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

@AlwaysActive
object BossRecorder : Module("Boss Recorder", desc = "Record and replay your own F7/M7 boss movement with /bossroute.") {
    private val driftLimit by slider("Drift limit", 1.0, 0.25, 3.0, 0.25, "Stop playback when this far from the recorded position.", unit = "blocks")
    private val folder = File(configPath, "boss_recordings").apply { mkdirs() }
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
    private val busy get() = recording != null || playback != null

    init {
        val cmd = BaseCommand("bossroute", "br")
        cmd.sub("record") { routeName: String -> beginRecord(routeName) }.description("Record a new boss route; existing names are protected.")
        cmd.sub("play") { routeName: String -> beginPlay(routeName) }.description("Replay a saved boss route from its starting point.")
        cmd.sub("stop") { finish("stopped") }.description("Stop playback or save the current recording.")
        cmd.sub("list") { modMessage("Boss recordings: " + folder.listFiles().orEmpty().filter { it.extension == "json" }.joinToString { it.nameWithoutExtension }) }
        cmd.register()

        on<TickEvent.Start>(Priority.LOWEST) {
            if (!busy) return@on
            if (mc.player == null || Dungeon.isDead || !sameContext()) return@on finish("boss floor/phase changed or player unavailable")
            if (armed) {
                if (mc.screen != null) return@on
                armed = false
                if (playback != null && !atStart(playback!!.frames.first())) return@on finish("stand at the recorded start and face its direction")
                modMessage(if (recording != null) "Recording $routeLabel. /bossroute stop saves it." else "Playing $routeLabel. Move the mouse or press a key to stop.")
            } else if (mc.screen != null) return@on finish("screen opened")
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
            if (!busy || armed || mc.screen != null) return@on
            val route = playback
            if (route != null) {
                if (clientInput.forward() || clientInput.backward() || clientInput.left() || clientInput.right() || clientInput.jump() || clientInput.shift()) {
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
        on<TickEvent.End> { if (playback != null && frameUsed) index++ }
        on<KeyEvent.Press>(Priority.HIGHEST) { if (playback != null && !armed) finish("manual keyboard input") }
        on<MouseEvent.Move>(Priority.HIGHEST) { if (playback != null && !armed && (mx != 0.0 || my != 0.0)) finish("manual mouse movement") }
        on<MouseEvent.Click>(Priority.HIGHEST) { if (playback != null && !armed && state) finish("manual mouse click") }
        on<MouseEvent.Scroll>(Priority.HIGHEST) { if (playback != null && !armed) finish("manual scroll") }
        on<WorldEvent.Change> { if (busy) finish("world changed") }
    }

    private fun itemId(stack: ItemStack) = stack.skyblockId ?: BuiltInRegistries.ITEM.getKey(stack.item).toString()

    private fun sameContext() = Dungeon.inBoss && Dungeon.floor?.name == floor && Floor7.getPhaseAt().name == phase
    private fun atStart(f: BossFrame) = BossReplayChecks.distance(f, player.x, player.y, player.z) <= 0.35 &&
        BossReplayChecks.yawError(player.yRot, f.yaw) <= 5f && kotlin.math.abs(player.xRot-f.pitch) <= 5f

    private fun prepare(routeName: String): Boolean {
        if (busy) { modMessage("Stop the current recording/playback first."); return false }
        if (!BossReplayChecks.validName(routeName)) { modMessage("Use letters, numbers, underscores or hyphens for the name."); return false }
        if (!Dungeon.inBoss || Dungeon.floor?.floorNumber != 7 || mc.player == null) { modMessage("Start inside the F7/M7 boss room."); return false }
        routeLabel = routeName
        floor = Dungeon.floor!!.name
        phase = Floor7.getPhaseAt().name
        index = 0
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

    private fun beginPlay(routeName: String) {
        if (!prepare(routeName)) return
        val file = File(folder, "$routeName.json")
        val route = runCatching { file.reader().use { ConfigSystem.gson.fromJson(it, BossRecording::class.java) } }.getOrNull()
        if (route == null || !runCatching { BossReplayChecks.validate(route) }.getOrDefault(false)) { modMessage("Recording is missing or invalid."); return }
        if (route.floor != floor || route.phase != phase) { modMessage("This route requires ${route.floor} ${route.phase}."); return }
        if (!atStart(route.frames.first())) {
            val f = route.frames.first()
            modMessage("Start at ${f.x}, ${f.y}, ${f.z}; yaw ${f.yaw}, pitch ${f.pitch} (within 0.35 blocks / 5 degrees).")
            return
        }
        playback = route
        pauseAutomation()
        modMessage("Playback armed; close chat to begin.")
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
        if (wasPlaying) {
            setActions(false, false)
            mc.gameMode?.stopDestroyBlock()
            mc.player?.input?.keyPresses = net.minecraft.world.entity.player.Input(false, false, false, false, false, false, false)
        }
        if (!frames.isNullOrEmpty()) {
            val route = BossRecording(floor = floor, phase = phase, frames = frames)
            val result = ConfigSystem.save(File(folder, "$routeLabel.json"), route)
            modMessage(if (result.isSuccess) "Saved $routeLabel: ${frames.size} ticks ($floor $phase). $reason" else "Could not save $routeLabel; check latest.log.")
        } else modMessage("Boss recorder: $reason")
        logger.info("[BossRecorder] name=$routeLabel tick=$index reason=$reason recorded=${frames?.size ?: 0}")
        if (paused.isNotEmpty()) modMessage("Conflicting automation stays off: ${paused.joinToString { it.name }}. Re-enable it when needed.")
        paused.clear()
    }

    override fun onDisable() { finish("module disabled") }
}
