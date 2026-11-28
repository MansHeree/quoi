package quoi.module.impl.floor7

// When a running Simon Says device has stopped. While it runs it's never idle: a lantern is lit while the pattern plays
// (the next one lights the tick the last goes dark), the buttons come up as the last one lights, and the next round's
// first lantern lights 7-8 server ticks after the round's last press, as the buttons go. So once a lantern has lit, it
// has stopped when:
//  - every button it has shown is pressed and no lantern comes for STUCK_TICKS server ticks: the buttons just stay up,
//  - or the wall stays dark with no buttons, 20 server ticks after the buttons went or 60 after a lantern.
// Never after the round of FINAL_ROUND presses: that's the device's last, on Hypixel and the practice server both.
internal object SimonSaysBreak {
    const val FINAL_ROUND = 4
    const val STUCK_TICKS = 20

    fun stopped(
        lit: Boolean,
        buttonsUp: Boolean,
        sequence: Int,
        progress: Int,
        darkTicks: Int?,
        darkAfterButtons: Boolean,
        ticksSincePress: Int?,
    ): Boolean = when {
        sequence >= FINAL_ROUND && progress >= sequence -> false
        lit -> false
        darkTicks != null -> darkTicks >= if (darkAfterButtons) 20 else 60
        buttonsUp && sequence > 0 && progress >= sequence && ticksSincePress != null -> ticksSincePress >= STUCK_TICKS
        else -> false
    }
}
