package quoi.module.impl.floor7

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.EntityType
import net.minecraft.util.Mth.wrapDegrees
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.Vec3
import quoi.api.events.*
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.CatKeyboard
import quoi.api.input.CatMouse
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.enums.DungeonClass
import quoi.api.skyblock.dungeon.enums.Blessing
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.enums.Floor
import quoi.api.skyblock.dungeon.enums.Phase
import quoi.module.Module
import quoi.module.settings.Setting.Companion.json
import quoi.module.settings.UIComponent.Companion.childOf
import quoi.utils.ChatUtils.modMessage
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.HotbarSwapperUtils
import quoi.utils.skyblock.player.PlayerUtils.leftClick
import quoi.utils.skyblock.player.RotationUtils.rotate
import quoi.utils.skyblock.player.container.task.ContainerManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import java.util.Random

object AutoP5 : Module("Auto P5", desc = "Moves to dragon debuff positions and uses Last Breath, Ice Spray and Soul Whip or Terminator in M7.") {
    private val dragonPriority by switch("Dragon Priority")
    private val normalPower by slider("Normal Power", 0.0, 0.0, 32.0, 0.5, "Power required to use Noamm's optimized dragon order.").childOf(::dragonPriority)
    private val easyPower by slider("Easy Power", 0.0, 0.0, 32.0, 0.5, "Power required when Purple is one of the two dragons.").childOf(::dragonPriority)
    private val soloDebuff by selector("Purple Solo Debuff", SoloDebuff.Tank, desc = "Class that solo debuffs Purple when the power threshold is met.").childOf(::dragonPriority)
    private val soloDebuffOnAll by switch("Solo Debuff on All Splits", false, "Applies the solo-debuff class rule to every split.").childOf(::dragonPriority)
    private val paulBuff by switch("Paul Buff", false, "Applies Noamm's 1.25x power multiplier.").childOf(::dragonPriority)
    private val rotationSpeed by slider("Rotation speed", 40, 20, 60, 1)
    private val movementVariation by slider("Movement variation", 10, 5, 15, 1)
    private val tremorFrequency by slider("Tremor frequency", 40, 0, 80, 1)
    private val autoJump by switch("Auto jump", true)
    private val routeTimeout by slider("Route timeout", 15, 5, 30, 1, unit = "s")
    private val autoLastBreath by switch("Last Breath", true)
    private val redDelay by slider("Red charge", 7, 0, 60, 1, "Server ticks after draw acknowledgement. 0 disables Last Breath for this dragon.", unit = "t").json("Red server charge").childOf(::autoLastBreath)
    private val orangeDelay by slider("Orange charge", 7, 0, 60, 1, "Server ticks after draw acknowledgement. 0 disables Last Breath for this dragon.", unit = "t").json("Orange server charge").childOf(::autoLastBreath)
    private val blueDelay by slider("Blue charge", 7, 0, 60, 1, "Server ticks after draw acknowledgement. 0 disables Last Breath for this dragon.", unit = "t").json("Blue server charge").childOf(::autoLastBreath)
    private val purpleDelay by slider("Purple charge", 4, 0, 60, 1, "Server ticks after draw acknowledgement. 0 disables Last Breath for this dragon.", unit = "t").json("Purple server charge").childOf(::autoLastBreath)
    private val greenDelay by slider("Green charge", 7, 0, 60, 1, "Server ticks after draw acknowledgement. 0 disables Last Breath for this dragon.", unit = "t").json("Green server charge").childOf(::autoLastBreath)
    private val autoIceSpray by switch("Ice Spray", true)
    private val sprayTiming by selector("Spray timing", SprayTiming.Countdown, desc = "Countdown predicts the spawn. ConfirmedSpawn waits until the selected dragon appears, avoiding an early spray during server delays.").childOf(::autoIceSpray)
    private val iceSprayTick by slider("Spray before spawn", 10, 0, 99, 1, "Ticks remaining in the estimated 100-tick spawn countdown when the spray sequence begins.", unit = "t").childOf(::sprayTiming) { it.selected == SprayTiming.Countdown }
    private val autoFollowUp by switch("Use after spray", true).json("Soul Whip").childOf(::autoIceSpray)
    private val followUpWeapon by selector("Weapon", FollowUpWeapon.SoulWhip, desc = "Weapon to right-click after Ice Spray.").childOf(::autoFollowUp)
    private val termCps by slider("Term clicks per second", 5.0, 5.0, 10.0, 1.0, "Noamm-style left-click rate while Terminator is aimed at the dragon.").childOf(::followUpWeapon) { it.selected == FollowUpWeapon.Terminator }
    private val debug by switch("Debug messages")
    @Suppress("unused")
    private val stop by button("Stop current route") { cancelRoute() }

    private var tick = 0
    private var serverTick = 0
    private var lastServerTickAt = 0
    private val bowCharge = AutoP5BowCharge()
    private var actionServerTick = 0
    private var trackedDragonId: Int? = null
    private var trackedAimPoint: Vec3? = null
    private var followingBody = false
    private var nextTermClick = 0L
    private var lastTermDrift = 0L
    private var termBaseCps = 5.0
    private val termRandom = Random()
    private val seen = mutableMapOf<Dragon, Int>()
    private val seenAt = mutableMapOf<Dragon, Long>()
    private val firstPair = mutableListOf<Dragon>()
    private var target: Dragon? = null
    private var destination: Vec3? = null
    private var arrived = false
    private var routeStarted = 0
    private var spawnTick = 0
    private var spawnStartedAt = 0L
    private var sprayDone = false
    private var dragonDead = true
    private var action = Action.IDLE
    private var actionTick = 0
    private var useOwned = false
    private var restoreUseOnStop = false
    private var expectedItem: String? = null
    private var motion: SimonSaysNaturalRotation? = null
    private var bestDistance = Double.MAX_VALUE
    private var progressTick = 0
    private var lastDebugTrace = 0L

    private val inP5: Boolean
        get() = mc.player != null && mc.level != null && Dungeon.floor == Floor.M7 &&
            Dungeon.inBoss && (Floor7.inPhase(Phase.P5) || Floor7.inPhaseAt(Phase.P5)) && !Dungeon.isDead
    private val interrupted: Boolean
        get() = mc.screen != null || !mc.isWindowActive || ContainerManager.active || HotbarSwapperUtils.isSwapping
    private val controlling: Boolean
        get() = enabled && destination != null && inP5 && !interrupted

    init {
        on<WorldEvent.Change> { reset() }
        on<ChatEvent.Packet>(Priority.LOWEST, acceptCancelled = true) {
            val text = unformatted
            val level = mc.level
            mc.execute { if (enabled && mc.level === level) handleChat(text) }
        }
        on<ChatEvent.Receive>(Priority.LOWEST, acceptCancelled = true) { handleChat(text.string) }
        on<PacketEvent.Received, ClientboundLevelParticlesPacket>(acceptCancelled = true) {
            if (packet.particle.type != ParticleTypes.FLAME || !packet.isOverrideLimiter || packet.count != 20 || packet.y != 19.0 ||
                packet.xDist != 2f || packet.yDist != 3f || packet.zDist != 2f || packet.maxSpeed != 0f ||
                packet.x % 1.0 != 0.0 || packet.z % 1.0 != 0.0) return@on
            val dragon = Dragon.fromParticle(packet.x, packet.z) ?: return@on
            val level = mc.level
            mc.execute { if (enabled && mc.level === level && inP5) spawned(dragon) }
        }
        on<PacketEvent.Sent, ServerboundUseItemPacket> {
            if (useOwned && expectedItem == "LAST_BREATH" && packet.hand == InteractionHand.MAIN_HAND) bowCharge.sent(packet.sequence)
        }
        on<PacketEvent.Received, ClientboundBlockChangedAckPacket> {
            val sequence = packet.sequence
            val level = mc.level
            mc.execute {
                if (enabled && mc.level === level && controlling && useOwned && expectedItem == "LAST_BREATH")
                    bowCharge.acknowledge(sequence, serverTick)
            }
        }
        on<TickEvent.Server> {
            val level = mc.level
            mc.execute {
                if (!enabled || mc.level !== level) return@execute
                serverTick++
                lastServerTickAt = tick
            }
        }
        on<PacketEvent.ReceivedPost, ClientboundPlayerPositionPacket> {
            if (destination != null) fail("Server repositioned the player; stopped the route.")
        }
        on<PacketEvent.Received, ClientboundSetEntityDataPacket> {
            val targetDragon = target ?: return@on
            if (packet.id != trackedDragonId) return@on
            if (mc.level?.getEntity(packet.id) !is EnderDragon) return@on
            val health = packet.packedItems.firstOrNull { it.id == 9 }?.value as? Float ?: return@on
            if (health > 0f) return@on
            val level = mc.level
            mc.execute {
                if (enabled && mc.level === level && target == targetDragon && trackedDragonId == packet.id && !dragonDead) {
                    trace("Selected dragon died entity=${packet.id}", true)
                    dragonDead = true
                    startRoute(null)
                }
            }
        }
        on<PacketEvent.Received, ClientboundAddEntityPacket>(acceptCancelled = true) {
            if (packet.type != EntityType.ENDER_DRAGON) return@on
            val level = mc.level
            mc.execute {
                val dragon = target ?: return@execute
                trace("Dragon spawn packet id=${packet.id} pos=${packet.x}/${packet.y}/${packet.z}", true)
                if (enabled && mc.level === level && !dragonDead && trackedDragonId == null &&
                    dragon.containsEntityPosition(packet.x, packet.z)) {
                    trackedDragonId = packet.id
                    trace("Tracking ${dragon.name} entity=${packet.id}", true)
                }
            }
        }
        on<TickEvent.Start> {
            tick++
            if (!inP5) {
                reset()
                return@on
            }
            if (interrupted) {
                cancelRoute()
                return@on
            }
            if (destination != null && tick - lastServerTickAt > 120) {
                fail("No server ticks received for six seconds.")
                return@on
            }
            updateDragonTracking()
            update()
        }
        on<KeyEvent.Input>(Priority.LOW) {
            if (!controlling) return@on
            input.stop()
            input.jump = false
            input.sprint = false
            input.shift = false
            if (!arrived) AutoP5Movement.steer(player, mc.level!!, destination!!, autoJump, input)
            else if (action == Action.SPRAY && tick - actionTick < 2 && player.onGround()) input.jump = true
            else if (action == Action.WHIP) {
                trackedAimPoint?.let { point ->
                    val distance = hypot(point.x - player.x, point.z - player.z)
                    if (distance > 1.6) followingBody = true
                    else if (distance < 0.8) followingBody = false
                    if (followingBody) {
                        AutoP5Movement.steer(player, mc.level!!, point, autoJump, input, following = true)
                    }
                } ?: run { followingBody = false }
            }
        }
        on<RenderEvent.World> {
            if (!controlling) return@on
            val (yaw, pitch) = aim()
            val rotation = motion ?: newMotion().also { motion = it }
            val step = rotation.sample(yaw, pitch, mc.options.sensitivity().get(), System.nanoTime(), mc.fps)
            player.rotate(step.yaw, step.pitch)
            if (step.finished) motion = null
        }
        on<MouseEvent.Move> { if (controlling) cancel() }
    }

    override fun onDisable() = reset()

    private fun updateDragonTracking() {
        val selected = target ?: return
        val level = mc.level ?: return
        if (trackedDragonId == null) {
            val dragons = level.entitiesForRendering().filterIsInstance<EnderDragon>()
            val candidates = dragons.filter {
                it.isAlive && selected.containsEntityPosition(it.x, it.z)
            }
            val candidate = candidates.singleOrNull()
            if (candidate != null) {
                trackedDragonId = candidate.id
                trace("Recovered loaded dragon entity=${candidate.id}", true)
            } else if (serverTick - spawnTick >= 100) {
                trace("Waiting for dragon candidates=${dragons.map { "${it.id}@${it.position()} alive=${it.isAlive}" }}")
            }
        }
        val dragon = trackedDragonId?.let { level.getEntity(it) as? EnderDragon }
        if (dragon != null && !dragon.isAlive) {
            trace("Tracked dragon is dead entity=${dragon.id}", true)
            dragonDead = true
            startRoute(null)
            return
        }
        trackedAimPoint = dragon?.let { entity ->
            entity.subEntities.firstOrNull { it.name == "body" }?.boundingBox?.center?.let { body ->
                val towardHead = entity.head.boundingBox.center.subtract(body)
                val distance = hypot(towardHead.x, towardHead.z)
                if (distance > 0.001) {
                    val offset = minOf(1.0, distance)
                    body.add(towardHead.x / distance * offset, 0.0, towardHead.z / distance * offset)
                } else body
            }
        }
    }

    private fun handleChat(message: String) {
        if (!inP5) return
        val plain = message.replace(Regex("§."), "").trim()
        if (plain in deathMessages) {
            trace("Unattributed death chat ignored: $plain", true)
            return
        }
        val name = Regex("^(Red|Orange|Blue|Purple|Green) is spawning.*", RegexOption.IGNORE_CASE)
            .matchEntire(plain)?.groupValues?.get(1) ?: return
        spawned(Dragon.entries.first { it.name.equals(name, true) })
    }

    private fun spawned(dragon: Dragon) {
        val now = System.nanoTime()
        if (interrupted || serverTick - (seen[dragon] ?: -1000) < 160 ||
            seenAt[dragon]?.let { now - it < 8_000_000_000L } == true) return
        seen[dragon] = serverTick
        seenAt[dragon] = now
        if (firstPair.size < 2) {
            if (dragon !in firstPair) firstPair += dragon
            if (firstPair.size < 2) return
            val chosen = choosePriority(firstPair)
            startRoute(chosen)
        } else startRoute(dragon)
    }

    private fun choosePriority(spawning: List<Dragon>): Dragon {
        if (!dragonPriority) return spawning.minBy { defaultOrder.indexOf(it) }
        val power = Blessing.POWER.current.toDouble() * (if (paulBuff) 1.25 else 1.0) + if (Blessing.TIME.current > 0) 2.5 else 0.0
        val classType = Dungeon.currentDungeonPlayer.clazz
        val optimized = power >= normalPower || (spawning.any { it == Dragon.Purple } && power >= easyPower)
        val base = if (optimized && classType in setOf(DungeonClass.Berserk, DungeonClass.Mage)) optimizedOrder else if (optimized) optimizedOrder.asReversed() else defaultOrder
        val soloRule = power >= easyPower && (spawning.any { it == Dragon.Purple } || soloDebuffOnAll)
        val reverseForSolo = soloRule && ((soloDebuff.selected == SoloDebuff.Tank && classType == DungeonClass.Tank) || classType == DungeonClass.Healer)
        return if (reverseForSolo) spawning.maxBy { base.indexOf(it) } else spawning.minBy { base.indexOf(it) }
    }

    private fun startRoute(dragon: Dragon?) {
        cancelRoute()
        if (!inP5 || interrupted) return
        target = dragon
        destination = dragon?.position ?: Vec3(54.5, 5.0, 76.5)
        routeStarted = tick
        progressTick = tick
        spawnTick = dragon?.let { seen[it] } ?: serverTick
        spawnStartedAt = dragon?.let { seenAt[it] } ?: System.nanoTime()
        dragonDead = dragon == null
        trace("Route started", true)
        if (debug) modMessage("Auto P5: ${dragon?.name ?: "Middle"} route.")
    }

    private fun update() {
        val dest = destination ?: return
        val distance = hypot(dest.x - player.x, dest.z - player.z)
        if (!arrived) {
            if (distance < bestDistance - 0.15) {
                bestDistance = distance
                progressTick = tick
            }
            if (tick - routeStarted > routeTimeout * 20 || tick - progressTick > 80) {
                fail("Couldn't reach the debuff position.")
                return
            }
            if (distance <= 0.8 && abs(player.y - dest.y) < 2 && player.onGround()) {
                arrived = true
                motion = null
            }
            return
        }
        if (distance > 1.5 && action != Action.WHIP && action != Action.WHIP_WAIT) {
            releaseUse()
            action = Action.IDLE
            arrived = false
            bestDistance = Double.MAX_VALUE
            progressTick = tick
            routeStarted = tick
            return
        }
        if (target == null) {
            if (aimReady()) cancelRoute()
            return
        }
        if (useOwned && player.mainHandItem.skyblockId != expectedItem) {
            fail("Held item changed during an action.")
            return
        }
        if (action == Action.BOW && tick - actionTick > 200) {
            fail("Last Breath draw did not complete within ten seconds.")
            return
        }
        if (!autoIceSpray && action in setOf(Action.SPRAY, Action.WHIP_WAIT, Action.WHIP)) {
            releaseUse()
            action = Action.IDLE
            actionTick = tick
        }
        if (action == Action.WHIP_WAIT) {
            if (autoFollowUp) {
                val itemId = followUpWeapon.selected.itemId
                if (!select(itemId) || !hold(itemId)) return
                action = Action.WHIP
                actionTick = tick
                actionServerTick = serverTick
                trace("Follow-up equipped", true)
            } else {
                action = Action.IDLE
            }
            return
        }
        if (action == Action.WHIP) {
            mc.options.keyUse.isDown = true
            if (followUpWeapon.selected == FollowUpWeapon.Terminator) termClick()
            trace("Follow-up active")
            return
        }
        val countdownAge = minOf(serverTick - spawnTick, ((System.nanoTime() - spawnStartedAt) / 50_000_000L).toInt())
        val sprayWindowOpen = autoIceSpray && !sprayDone && (trackedDragonId != null ||
            (sprayTiming.selected == SprayTiming.Countdown && countdownAge >= 100 - iceSprayTick))
        if (sprayWindowOpen && action != Action.SPRAY) {
            releaseUse()
            if (!select("ICE_SPRAY_WAND")) return
            action = Action.SPRAY
            actionTick = tick
            motion = null
            trace("Spray sequence started", true)
        }
        if (!aimReady()) {
            if (useOwned && action != Action.WHIP) {
                releaseUse()
                action = Action.IDLE
                actionTick = tick
            }
            return
        }
        if (action == Action.IDLE && target != null && !dragonDead && !sprayWindowOpen && autoLastBreath && chargeDelay() > 0) {
            if (!select("LAST_BREATH") || !hold("LAST_BREATH")) return
            action = Action.BOW
            actionTick = tick
            actionServerTick = serverTick
            return
        }
        when (action) {
            Action.SPRAY -> {
                val age = tick - actionTick
                val fraction = player.y - floor(player.y)
                if (age >= 1 && (fraction in 0.08..0.42 || age >= 6)) {
                    if (!tap("ICE_SPRAY_WAND")) return
                    sprayDone = true
                    if (autoFollowUp && !select(followUpWeapon.selected.itemId)) return
                    action = Action.WHIP_WAIT
                    actionTick = tick
                    actionServerTick = serverTick
                    motion = null
                    trace("Ice Spray used; follow-up pending", true)
                }
            }
            Action.WHIP_WAIT -> Unit
            Action.WHIP -> Unit
            Action.BOW -> if (!autoLastBreath || chargeDelay() == 0 || bowCharge.ready(serverTick, chargeDelay()) || bowCharge.fallbackReady(serverTick, actionServerTick, chargeDelay())) {
                releaseUse()
                action = Action.IDLE
                actionTick = tick
            }
            Action.IDLE -> Unit
        }

    }

    private fun aim(): Pair<Double, Double> {
        if (arrived) {
            if (target == null) return 0.0 to 0.0
            return player.yRot.toDouble() to -90.0
        }
        val dest = destination ?: return player.yRot.toDouble() to player.xRot.toDouble()
        return Math.toDegrees(-atan2(dest.x - player.x, dest.z - player.z)) to 18.0
    }

    private fun aimReady(): Boolean {
        val (yaw, pitch) = aim()
        return abs(wrapDegrees(yaw - player.yRot)) <= 1.5 && abs(pitch - player.xRot) <= 1.5
    }

    private fun newMotion() = SimonSaysNaturalRotation(
        player.yRot.toDouble(), player.xRot.toDouble(), rotationSpeed.toDouble(), movementVariation.toDouble(), tremorFrequency.toDouble()
    )

    private fun chargeDelay() = when (target) {
        Dragon.Red -> redDelay
        Dragon.Orange -> orangeDelay
        Dragon.Blue -> blueDelay
        Dragon.Purple -> purpleDelay
        Dragon.Green -> greenDelay
        null -> 20
    }

    private fun select(id: String): Boolean {
        val slot = (0..8).firstOrNull { player.inventory.getItem(it).skyblockId == id }
        if (slot == null) {
            fail("Missing $id in the hotbar.")
            return false
        }
        player.inventory.setSelectedSlot(slot)
        return true
    }

    private fun tap(id: String): Boolean {
        if (!controlling || player.mainHandItem.skyblockId != id) {
            fail("Expected $id before using an item.")
            return false
        }
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
        return true
    }

    private fun hold(id: String): Boolean {
        expectedItem = id
        useOwned = true
        restoreUseOnStop = true
        bowCharge.reset()
        if (id != "TERMINATOR" && !tap(id)) return false
        if (id == "TERMINATOR" && (!controlling || player.mainHandItem.skyblockId != id)) return false
        mc.options.keyUse.isDown = true
        return true
    }

    private fun termClick() {
        val now = System.currentTimeMillis()
        if (now < nextTermClick) return
        if (now - lastTermDrift > 1000L) {
            termBaseCps = (termCps + termRandom.nextGaussian()).coerceIn(5.0, 10.0)
            lastTermDrift = now
        }
        player.leftClick()
        val baseDelay = (1000.0 / termBaseCps).toLong()
        val gaussian = termRandom.nextGaussian()
        var delay = baseDelay + if (gaussian < 0) (gaussian * 10).toLong() else (gaussian * 25).toLong()
        val roll = termRandom.nextDouble()
        if (roll < 0.01) delay += termRandom.nextInt(100, 250)
        else if (roll < 0.03) delay = termRandom.nextInt(5, 15).toLong()
        nextTermClick = now + delay.coerceAtLeast(5)
    }

    private fun trace(label: String, force: Boolean = false) {
        if (force) {
            val elapsedMs = (System.nanoTime() - spawnStartedAt) / 1_000_000L
            quoi.QuoiMod.logger.info("Auto P5: $label state=$action dragon=$target entity=$trackedDragonId elapsedMs=$elapsedMs serverAge=${serverTick - spawnTick} sprayBefore=$iceSprayTick timing=${sprayTiming.selected}")
        }
        if (!debug) return
        val now = System.currentTimeMillis()
        if (!force && now - lastDebugTrace < 500L) return
        lastDebugTrace = now
        val targetRotation = aim()
        modMessage("Auto P5: $label state=$action dragon=$target entity=$trackedDragonId point=${trackedAimPoint ?: target?.stackPoint} item=${player.mainHandItem.skyblockId} use=${mc.options.keyUse.isDown} current=${player.yRot.toInt()}/${player.xRot.toInt()} target=${targetRotation.first.toInt()}/${targetRotation.second.toInt()}")
    }

    private fun releaseUse() {
        bowCharge.reset()
        if (!useOwned) return
        useOwned = false
        expectedItem = null
        mc.options.keyUse.isDown = false
        if (mc.player?.isUsingItem == true) mc.gameMode?.releaseUsingItem(player)
    }

    private fun cancelRoute() {
        val restoreUse = restoreUseOnStop
        releaseUse()
        restoreUseOnStop = false
        destination = null
        target = null
        trackedDragonId = null
        trackedAimPoint = null
        followingBody = false
        nextTermClick = 0L
        arrived = false
        motion = null
        bestDistance = Double.MAX_VALUE
        sprayDone = false
        action = Action.IDLE
        if (restoreUse && mc.isWindowActive && mc.player != null && !ContainerManager.active && !HotbarSwapperUtils.isSwapping) {
            val key = mc.options.keyUse.key
            mc.options.keyUse.isDown = when (key.type) {
                InputConstants.Type.MOUSE -> CatMouse.isButtonDown(key.value)
                InputConstants.Type.KEYSYM -> key.value >= 0 && CatKeyboard.isKeyDown(key.value)
                else -> false
            }
        }
    }

    private fun reset() {
        cancelRoute()
        firstPair.clear()
        seen.clear()
        seenAt.clear()
        lastDebugTrace = 0L
    }

    private fun fail(reason: String) {
        cancelRoute()
        modMessage("Auto P5: $reason")
    }

    private enum class Action { IDLE, BOW, SPRAY, WHIP_WAIT, WHIP }

    private enum class SprayTiming { Countdown, ConfirmedSpawn }

    private enum class FollowUpWeapon(val itemId: String) {
        SoulWhip("SOUL_WHIP"), Terminator("TERMINATOR")
    }

    private enum class SoloDebuff { Tank, Healer }

    internal enum class Dragon(val position: Vec3, val priority: Int, val healerPriority: Int, val stackPoint: Vec3, val spawnX: IntRange, val spawnZ: IntRange) {
        Red(Vec3(28.0, 6.0, 58.0), 2, 1, Vec3(28.5, 17.5, 58.5), 24..30, 56..62),
        Orange(Vec3(85.0, 6.0, 56.0), 4, 3, Vec3(85.5, 17.5, 56.5), 82..88, 53..59),
        Blue(Vec3(84.0, 6.0, 97.0), 1, 0, Vec3(84.5, 17.5, 97.5), 82..88, 91..97),
        Purple(Vec3(56.0, 8.0, 125.0), 0, 4, Vec3(56.5, 17.5, 125.5), 53..59, 122..128),
        Green(Vec3(27.0, 6.0, 90.0), 3, 2, Vec3(27.5, 17.5, 90.5), 23..29, 91..97);

        fun containsEntityPosition(x: Double, z: Double): Boolean = when (this) {
            Red -> x in 14.5..39.5 && z in 45.5..70.5
            Orange -> x in 72.0..102.0 && z in 47.0..77.0
            Green -> x in 7.0..37.0 && z in 80.0..110.0
            Blue -> x in 71.5..96.5 && z in 82.5..107.5
            Purple -> x in 45.5..68.5 && z in 113.5..136.5
        }

        companion object {
            fun fromParticle(x: Double, z: Double): Dragon? = entries.firstOrNull { x >= it.spawnX.first && x <= it.spawnX.last && z >= it.spawnZ.first && z <= it.spawnZ.last }
        }
    }

    private val defaultOrder = listOf(Dragon.Red, Dragon.Orange, Dragon.Blue, Dragon.Purple, Dragon.Green)
    private val optimizedOrder = listOf(Dragon.Orange, Dragon.Green, Dragon.Red, Dragon.Blue, Dragon.Purple)

    private val deathMessages = setOf(
        "[BOSS] Wither King: Oh, this one hurts!",
        "[BOSS] Wither King: My soul is disposable.",
        "[BOSS] Wither King: I have more of those.",
        "[BOSS] Wither King: Futile.",
        "[BOSS] Wither King: You just made a terrible mistake!",
        "[BOSS] Wither King: I am not impressed.",
        "[BOSS] Wither King: Your skills have faded humans."
    )
}
