package quoi.module.impl.dungeon

/**
 * When the Dungeon Breaker triggerbot holds left click: on a target looked at for its delay, and on until you look off
 * preset blocks. With no delay the hold carries straight on from block to block (one press, as when you hold it
 * yourself); with one, each new block waits that long. No cooldown between blocks, and none after a failed one.
 */
internal class BreakerTriggerHold {
    /** [hold]: left click is held now. [press]: the hold begins this tick (a normal mouse-down goes with it). */
    data class Decision(val hold: Boolean, val press: Boolean)

    private var target: Long? = null
    private var aimedTicks = 0
    private var held = false

    /** [target]: the looked-at preset block (its packed position), or null for none. [delay]: ticks before holding. */
    fun update(target: Long?, delay: Int): Decision {
        if (target == null) {
            this.target = null
            aimedTicks = 0
            held = false
            return Decision(hold = false, press = false)
        }
        if (this.target != target) {
            this.target = target
            aimedTicks = 0
        }
        if (aimedTicks < delay) {
            aimedTicks++
            held = false
            return Decision(hold = false, press = false)
        }
        val press = !held
        held = true
        return Decision(hold = true, press = press)
    }
}
