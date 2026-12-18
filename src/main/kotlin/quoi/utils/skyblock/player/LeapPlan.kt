package quoi.utils.skyblock.player

/** A leap quoi has going (running, queued, or clicked and waiting for its teleport), as [planLeap] sees it. */
data class LeapInFlight(
    val target: String,
    /** Auto Leap's, not one you made yourself. */
    val auto: Boolean,
    /** Its head has been clicked: it's happening, whatever comes after it. */
    val headSent: Boolean = false,
    /** Its menu isn't coming: any new leap replaces it. */
    val menuOverdue: Boolean = false,
)

sealed interface LeapPlan {
    /** Auto Leap's leap doesn't happen: one you made yourself is on its way or just landed. */
    data class Skip(val why: String) : LeapPlan

    /**
     * The leap goes. [takeOver]: Auto Leap's running leap hasn't clicked a head yet, so it goes to your target instead of
     * you starting another one. [dropQueued]: Auto Leap's queued leap makes way for yours.
     */
    data class Go(val takeOver: Boolean = false, val dropQueued: Boolean = false) : LeapPlan
}

/**
 * How a new leap fits in with the ones going: [running], [queued], and [landing] (clicked, waiting for its teleport).
 *
 * Auto Leap ([auto]) stands down for a leap you made yourself (Fast Leap's left click, /leap, a head you clicked): it
 * doesn't leap while yours is on its way, or within [holdMs] after it ([ownLeapAgoMs], from its latest step). Yours never
 * waits on Auto Leap: its queued leap is dropped, and its running one goes to your target if no head was clicked yet.
 * A leap of yours always goes.
 *
 * An auto leap that you set off yourself ([ownTriggerAgoMs] ago: your relic came into your hotbar) can't have been made
 * by a leap of yours from before that, so only one since then holds it back, however long ago that was. (The hold is for
 * triggers you can leap ahead of. You leap down to your relic a couple of seconds before it spawns, and that isn't the
 * relic leap.)
 */
fun planLeap(
    auto: Boolean,
    running: LeapInFlight?,
    queued: LeapInFlight?,
    landing: LeapInFlight?,
    ownLeapAgoMs: Long?,
    holdMs: Long,
    ownTriggerAgoMs: Long? = null,
): LeapPlan {
    if (!auto) return LeapPlan.Go(
        takeOver = running != null && running.auto && !running.headSent && !running.menuOverdue,
        dropQueued = queued?.auto == true,
    )
    listOfNotNull(running, queued, landing).firstOrNull { !it.auto }?.let {
        return LeapPlan.Skip("your leap to ${it.target} is on its way")
    }
    if (ownTriggerAgoMs != null) {
        if (ownLeapAgoMs != null && ownLeapAgoMs <= ownTriggerAgoMs) {
            return LeapPlan.Skip(
                "you leapt yourself ${ownLeapAgoMs}ms ago, after setting it off ${ownTriggerAgoMs}ms ago"
            )
        }
        return LeapPlan.Go()
    }
    if (ownLeapAgoMs != null && ownLeapAgoMs < holdMs) return LeapPlan.Skip("you leapt yourself ${ownLeapAgoMs}ms ago")
    return LeapPlan.Go()
}
