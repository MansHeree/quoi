package quoi.module.impl.floor7

internal class AutoP5BowCharge {
    private var sequence: Int? = null
    private var acknowledgedAt: Int? = null

    fun sent(sequence: Int) {
        this.sequence = sequence
        acknowledgedAt = null
    }

    fun acknowledge(sequence: Int, serverTick: Int) {
        if (this.sequence == sequence && acknowledgedAt == null) acknowledgedAt = serverTick
    }

    fun ready(serverTick: Int, duration: Int): Boolean =
        duration > 0 && acknowledgedAt?.let { serverTick - it >= duration } == true

    fun fallbackReady(serverTick: Int, startedAt: Int, duration: Int): Boolean =
        duration > 0 && serverTick - startedAt >= duration + 3

    fun reset() {
        sequence = null
        acknowledgedAt = null
    }
}
