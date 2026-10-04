package quoi.module.impl.dungeon.autop3

import kotlinx.coroutines.CompletableDeferred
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

    fun aim(yaw: Float, pitch: Float): CompletableDeferred<Unit> {
        val previous = turn
        if (previous != null && previous.yaw == yaw && previous.pitch == pitch && previous.player === mc.player && !previous.done.isCompleted) return previous.done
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
        val step = current.animation.sample(current.yaw.toDouble(), current.pitch.toDouble(), mc.options.sensitivity().get(), now)
        val limited = current.limiter.sample(current.player.yRot.toDouble(), current.player.xRot.toDouble(), step.yaw, step.pitch, now)
        current.player.rotate(limited.yaw, limited.pitch)
        if (step.finished && limited.caughtUp) {
            AutoP3.trace("rotation-finished yaw=${current.player.yRot} pitch=${current.player.xRot}")
            current.done.complete(Unit)
        }
    }

    fun cancel() {
        turn?.done?.cancel()
        turn = null
    }
}
