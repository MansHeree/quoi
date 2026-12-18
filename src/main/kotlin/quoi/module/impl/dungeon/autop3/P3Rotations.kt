package quoi.module.impl.dungeon.autop3

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import quoi.QuoiMod.mc
import quoi.module.impl.floor7.SimonSaysTurnLimiter
import quoi.utils.skyblock.player.RotationAnimation
import quoi.utils.skyblock.player.RotationUtils.rotate

internal object P3Rotations {
    private class Turn(val yaw: Float, val pitch: Float) {
        val player = mc.player!!
        val animation = RotationAnimation(player.yRot.toDouble(), player.xRot.toDouble(), AutoP3.rotationTime)
        val limiter = SimonSaysTurnLimiter(AutoP3.maxTurnSpeed.toDouble())
        val done = CompletableDeferred<Unit>()
    }

    private var turn: Turn? = null
    private val itemTurns = Mutex()
    val itemBusy get() = itemTurns.isLocked
    private var itemAiming = false
    private var pendingAim: Pair<Float, Float>? = null

    suspend fun withItemAim(yaw: Float, pitch: Float, action: suspend () -> Unit) {
        AutoP3.trace("item-aim-queued yaw=$yaw pitch=$pitch")
        itemTurns.withLock {
            itemAiming = true
            var completed = false
            try {
                startAim(yaw, pitch).await()
                action()
                completed = true
            } finally {
                if (!completed) cancel()
                itemAiming = false
                val pending = pendingAim
                pendingAim = null
                if (completed && pending != null && AutoP3.enabled &&
                    !AutoP3.editMode
                ) startAim(pending.first, pending.second)
            }
        }
    }

    fun aim(yaw: Float, pitch: Float): CompletableDeferred<Unit> {
        if (itemAiming) {
            pendingAim = yaw to pitch
            return turn!!.done
        }
        return startAim(yaw, pitch)
    }

    private fun startAim(yaw: Float, pitch: Float): CompletableDeferred<Unit> {
        val previous = turn
        if (previous != null && previous.yaw == yaw && previous.pitch == pitch && previous.player === mc.player &&
            !previous.done.isCompleted
        ) return previous.done
        cancel()
        AutoP3.trace("rotation-start yaw=$yaw pitch=$pitch")
        return Turn(yaw, pitch.coerceIn(-90f, 90f)).also { turn = it }.done
    }

    suspend fun turnTo(yaw: Float, pitch: Float) {
        aim(yaw, pitch).await()
    }

    fun update() {
        val current = turn ?: return
        if (mc.player !== current.player || !AutoP3.enabled || AutoP3.editMode) {
            cancel()
            return
        }
        if (current.done.isCompleted) return
        val now = System.nanoTime() / 1_000_000
        val step = current.animation.sample(
            current.yaw.toDouble(),
            current.pitch.toDouble(),
            mc.options.sensitivity().get(),
            now
        )
        val limited = current.limiter.sample(
            current.player.yRot.toDouble(),
            current.player.xRot.toDouble(),
            step.yaw,
            step.pitch,
            now
        )
        current.player.rotate(limited.yaw, limited.pitch)
        if (step.finished && limited.caughtUp) {
            AutoP3.trace("rotation-finished yaw=${current.player.yRot} pitch=${current.player.xRot}")
            current.done.complete(Unit)
        }
    }

    fun cancel() {
        pendingAim = null
        turn?.done?.cancel()
        turn = null
    }
}
