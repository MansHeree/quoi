package quoi.module.impl.dungeon.recorder

internal object TerminalWaitTimeout {
    fun shouldSkip(seen: Boolean, screenOpen: Boolean, serverTicks: Int, elapsedNanos: Long) =
        !seen && !screenOpen && serverTicks >= 10 && elapsedNanos >= 500_000_000L
}
