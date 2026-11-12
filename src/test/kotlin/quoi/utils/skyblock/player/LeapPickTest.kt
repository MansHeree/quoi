package quoi.utils.skyblock.player

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LeapPickTest {
    private val both = setOf(LeapItem.INFINILEAP, LeapItem.SPIRIT_LEAP)

    /** ms until Infinileap and Spirit Leap are ready. */
    private fun readyIn(infinileap: Long, spiritLeap: Long): (LeapItem) -> Long =
        { if (it == LeapItem.INFINILEAP) infinileap else spiritLeap }

    @Test
    fun `Infinileap goes first when both are ready`() =
        assertEquals(LeapPick.Use(LeapItem.INFINILEAP), pickLeap(both, readyIn(0, 0)))

    @Test
    fun `Spirit Leap while Infinileap cools down`() =
        assertEquals(LeapPick.Use(LeapItem.SPIRIT_LEAP), pickLeap(both, readyIn(1500, -20)))

    @Test
    fun `back to Infinileap once it's ready again, though Spirit Leap is still cooling down`() =
        assertEquals(LeapPick.Use(LeapItem.INFINILEAP), pickLeap(both, readyIn(0, 3000)))

    @Test
    fun `both cooling down waits for the one ready soonest`() {
        assertEquals(LeapPick.Wait(LeapItem.INFINILEAP, 300), pickLeap(both, readyIn(300, 4000)))
        assertEquals(LeapPick.Wait(LeapItem.SPIRIT_LEAP, 200), pickLeap(both, readyIn(1800, 200)))
    }

    @Test
    fun `only leaps in the hotbar count`() {
        assertEquals(LeapPick.Wait(LeapItem.INFINILEAP, 1500), pickLeap(setOf(LeapItem.INFINILEAP), readyIn(1500, 0)))
        assertEquals(LeapPick.Use(LeapItem.SPIRIT_LEAP), pickLeap(setOf(LeapItem.SPIRIT_LEAP), readyIn(0, 0)))
        assertEquals(LeapPick.NoneInHotbar, pickLeap(emptySet(), readyIn(0, 0)))
    }

    @Test
    fun `the leap whose menu didn't come goes last`() {
        assertEquals(LeapPick.Use(LeapItem.SPIRIT_LEAP), pickLeap(both, readyIn(0, 0), avoid = LeapItem.INFINILEAP))
        assertEquals(LeapPick.Use(LeapItem.INFINILEAP), pickLeap(both, readyIn(0, 0), avoid = LeapItem.SPIRIT_LEAP))
    }

    @Test
    fun `the avoided leap is still used when it's the only one ready`() =
        assertEquals(LeapPick.Use(LeapItem.INFINILEAP), pickLeap(both, readyIn(0, 3000), avoid = LeapItem.INFINILEAP))

    @Test
    fun `items by Skyblock id`() {
        assertEquals(LeapItem.INFINILEAP, LeapItem.of("INFINITE_SPIRIT_LEAP"))
        assertEquals(LeapItem.SPIRIT_LEAP, LeapItem.of("spirit_leap"))
        assertNull(LeapItem.of("HYPERION"))
        assertNull(LeapItem.of(null))
    }

    @Test
    fun `a second leap to the same player right after is a repeat`() {
        assertEquals(true, isRepeatLeap("theft4", "theft4", lastClickAt = 10_000, now = 10_300))
        assertEquals(true, isRepeatLeap("theft4", "theft4", lastClickAt = 10_000, now = 11_999))
    }

    @Test
    fun `not a repeat once the window is over, for someone else, or with no leap yet`() {
        assertEquals(false, isRepeatLeap("theft4", "theft4", lastClickAt = 10_000, now = 12_000))
        assertEquals(false, isRepeatLeap("PoopSniffa22", "theft4", lastClickAt = 10_000, now = 10_300))
        assertEquals(false, isRepeatLeap("theft4", null, lastClickAt = 0, now = 10_300))
    }

    @Test
    fun `cooldowns`() {
        assertEquals(2000L, LeapItem.INFINILEAP.cooldownMs)
        assertEquals(5000L, LeapItem.SPIRIT_LEAP.cooldownMs)
    }
}
