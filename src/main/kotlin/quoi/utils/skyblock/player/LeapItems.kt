package quoi.utils.skyblock.player

/**
 * The two leap items. Hypixel keeps a separate cooldown for each (Spirit Leap 5 s, Infinileap 2 s), so while one is
 * cooling down the other still opens the menu.
 */
enum class LeapItem(val id: String, val label: String, val cooldownMs: Long) {
    INFINILEAP("INFINITE_SPIRIT_LEAP", "Infinileap", 2000L),
    SPIRIT_LEAP("SPIRIT_LEAP", "Spirit Leap", 5000L);

    companion object {
        fun of(skyblockId: String?): LeapItem? = entries.firstOrNull { it.id.equals(skyblockId, ignoreCase = true) }
    }
}

/** How long after a leap's click another leap to the same player only repeats it: you're there, or about to be. */
const val REPEAT_LEAP_MS = 2000L

/**
 * A leap to [target] within [REPEAT_LEAP_MS] of the click of one to the same player ([lastTarget], clicked at
 * [lastClickAt]): a double click, or Auto and Fast Leap at once. Going again would only put the other leap on cooldown.
 */
fun isRepeatLeap(target: String, lastTarget: String?, lastClickAt: Long, now: Long): Boolean =
    lastTarget != null && target == lastTarget && now - lastClickAt in 0 until REPEAT_LEAP_MS

sealed interface LeapPick {
    data class Use(val item: LeapItem) : LeapPick
    /** Every leap you have is cooling down; [item] is ready soonest, in [ms]. */
    data class Wait(val item: LeapItem, val ms: Long) : LeapPick
    data object NoneInHotbar : LeapPick
}

/**
 * Which leap to use now: one that's ready, Infinileap before Spirit Leap (it's back sooner and isn't used up), and
 * [avoid] (the one whose menu just didn't come) only when nothing else is ready. [readyIn] is the ms until each is ready
 * (0 or less: ready).
 */
fun pickLeap(inHotbar: Set<LeapItem>, readyIn: (LeapItem) -> Long, avoid: LeapItem? = null): LeapPick {
    val order = LeapItem.entries.filter { it in inHotbar }.sortedBy { it == avoid }
    if (order.isEmpty()) return LeapPick.NoneInHotbar
    order.firstOrNull { readyIn(it) <= 0 }?.let { return LeapPick.Use(it) }
    val soonest = order.minBy { readyIn(it) }
    return LeapPick.Wait(soonest, readyIn(soonest))
}
