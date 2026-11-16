package quoi.module.impl.floor7.autoleap

import kotlin.test.*

class NecronDeathWatchTest {
    private fun armed() = NecronDeathWatch().apply { chat(NecronDeathWatch.ARGH) }

    @Test fun nothingBeforeHisArgh() {
        val watch = NecronDeathWatch()
        watch.chat("[BOSS] Necron: Goodbye.")
        assertFalse(watch.bossBar("Necron", 0f))
        assertFalse(watch.sound(witherHurt = true, volume = 15f, pitch = 1f))
    }

    @Test fun hisBossBarEmptying() {
        val watch = armed()
        assertFalse(watch.bossBar("Necron", 0.04f))
        assertFalse(watch.bossBar("Goldor", 0f))
        assertTrue(watch.bossBar("﴾ Necron ﴿", 0f))
        // (once a run: the sound after it doesn't leap again)
        assertFalse(watch.bossBar("Necron", 0f))
        assertFalse(watch.sound(witherHurt = true, volume = 15f, pitch = 1f))
    }

    @Test fun hisDeathSound() {
        val watch = armed()
        assertFalse(watch.sound(witherHurt = true, volume = 1f, pitch = 1f))
        assertFalse(watch.sound(witherHurt = false, volume = 15f, pitch = 1f))
        assertFalse(watch.sound(witherHurt = true, volume = 15f, pitch = 0.5f))
        assertTrue(watch.sound(witherHurt = true, volume = 15f, pitch = 1f))
        assertFalse(watch.bossBar("Necron", 0f))
    }

    @Test fun aNewRunStartsOver() {
        val watch = armed()
        assertTrue(watch.bossBar("Necron", 0f))
        watch.reset()
        assertFalse(watch.bossBar("Necron", 0f))
        watch.chat(NecronDeathWatch.ARGH)
        assertTrue(watch.sound(witherHurt = true, volume = 15f, pitch = 1f))
    }
}
