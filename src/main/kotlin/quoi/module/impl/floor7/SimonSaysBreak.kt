package quoi.module.impl.floor7

// When a running Simon Says device has stopped, from the wall alone, never a chat message (break alerts in chat fire on
// lag and on finishing). While it runs it's never idle: a lantern is lit while the pattern plays (the next one lights the
// tick the last goes dark), the buttons come up as the last one lights, and the server lets go of a pressed button a few
// ticks after taking the press. The next round's first lantern lights 3-4 server ticks after the round's last button is
// let go, as the buttons go. So once a lantern has lit, it has stopped when:
//  - every button it has shown is pressed and no lantern comes STUCK_TICKS server ticks after the server let go of the
//    last one: the buttons just stay up. That's counted from the server's release, not from our press, so a press held
//    up on its way to the server (lag) can't look like a stop; if no release comes at all, NO_RELEASE_TICKS after the
//    press instead.
//  - or the wall stays dark with no buttons, 20 server ticks after the buttons went or 60 after a lantern.
// Server ticks come from the server, so they slow with it when it lags. Never after the round of FINAL_ROUND presses:
// that's the device's last, on Hypixel and the practice server both.
internal object SimonSaysBreak {
    const val FINAL_ROUND = 4
    const val STUCK_TICKS = 20
    const val NO_RELEASE_TICKS = 60

    fun stopped(
        lit: Boolean,
        buttonsUp: Boolean,
        sequence: Int,
        progress: Int,
        darkTicks: Int?,
        darkAfterButtons: Boolean,
        ticksSinceRelease: Int?,
        ticksSincePress: Int?,
    ): Boolean = when {
        sequence >= FINAL_ROUND && progress >= sequence -> false
        lit -> false
        darkTicks != null -> darkTicks >= if (darkAfterButtons) 20 else 60
        !buttonsUp || sequence == 0 || progress < sequence -> false
        ticksSinceRelease != null -> ticksSinceRelease >= STUCK_TICKS
        ticksSincePress != null -> ticksSincePress >= NO_RELEASE_TICKS
        else -> false
    }
}
