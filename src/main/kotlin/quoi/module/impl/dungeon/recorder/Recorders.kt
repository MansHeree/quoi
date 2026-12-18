package quoi.module.impl.dungeon.recorder

import quoi.module.impl.dungeon.BossRecorder
import quoi.module.impl.dungeon.RoomRecorder

/** Hooks other code (mixins, other modules) uses, for whichever movement recorder is running. */
object Recorders {
    private val all: List<MovementRecorder> get() = listOf(BossRecorder, RoomRecorder)

    val busy get() = all.any { it.routeBusy }

    fun pause() = all.forEach { it.routePause() }
    fun resume() = all.forEach { it.routeResume() }
    fun stop() = all.forEach { it.routeStop() }

    /** A click made by code (Legit Routes), not the use key: recordings still need it. */
    fun noteUse() = all.forEach { it.noteUse() }

    @JvmStatic
    fun cameraFrame(partialTick: Float, yaw: Float, pitch: Float): FloatArray? =
        all.firstNotNullOfOrNull { it.cameraFrame(partialTick, yaw, pitch) }

    @JvmStatic
    fun preventAlignmentSprint() = all.any { it.preventAlignmentSprint() }

    @JvmStatic
    fun replayMining() = all.any { it.replayMining() }
}
