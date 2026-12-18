package quoi.module.impl.floor7.autoleap

/**
 * Necron's death in the Floor 7 boss, told the way NoammAddons tells it: once Necron has said "ARGH!", his boss bar
 * emptying (its "Necron Dead!!" title) or his death sound (wither hurt at volume 15, pitch 1; its Necron death event, which
 * its relic timers start from). Whichever comes first counts, once a run.
 */
internal class NecronDeathWatch {
    private var armed = false
    private var fired = false

    fun chat(line: String) {
        if (line == ARGH) armed = true
    }

    /** True the once Necron's boss bar empties after his ARGH. */
    fun bossBar(name: String, progress: Float): Boolean =
        fire(progress <= 0f && name.contains("necron", ignoreCase = true))

    /** True the once Necron's death sound plays after his ARGH. */
    fun sound(witherHurt: Boolean, volume: Float, pitch: Float): Boolean =
        fire(witherHurt && volume == 15f && pitch == 1f)

    private fun fire(death: Boolean): Boolean {
        if (!armed || fired || !death) return false
        fired = true
        return true
    }

    fun reset() {
        armed = false
        fired = false
    }

    companion object {
        const val ARGH = "[BOSS] Necron: ARGH!"
    }
}
