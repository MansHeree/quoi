package quoi.utils.skyblock.player

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LeapPlanTest {
    private fun auto(target: String, headSent: Boolean = false, overdue: Boolean = false) =
        LeapInFlight(target, auto = true, headSent = headSent, menuOverdue = overdue)

    private fun own(target: String, headSent: Boolean = false, overdue: Boolean = false) =
        LeapInFlight(target, auto = false, headSent = headSent, menuOverdue = overdue)

    private fun plan(
        auto: Boolean,
        running: LeapInFlight? = null,
        queued: LeapInFlight? = null,
        landing: LeapInFlight? = null,
        ownLeapAgoMs: Long? = null,
    ) = planLeap(auto, running, queued, landing, ownLeapAgoMs, holdMs = 2500)

    @Test
    fun `an auto leap goes when nothing of yours is going`() {
        assertEquals(LeapPlan.Go(), plan(auto = true))
        assertEquals(LeapPlan.Go(), plan(auto = true, running = auto("A"), queued = auto("B"), landing = auto("C")))
    }

    // (the S3 double leap: Fast Leap on 6/7, then 7/7's section leap before its teleport came)
    @Test
    fun `an auto leap is skipped while your leap waits for its teleport`() {
        val skip = assertIs<LeapPlan.Skip>(plan(auto = true, landing = own("ToiletGoblin6767", headSent = true)))
        assertTrue("ToiletGoblin6767" in skip.why)
    }

    @Test
    fun `an auto leap is skipped while your leap is running or queued, stuck menu or not`() {
        assertIs<LeapPlan.Skip>(plan(auto = true, running = own("A")))
        assertIs<LeapPlan.Skip>(plan(auto = true, running = own("A", overdue = true)))
        assertIs<LeapPlan.Skip>(plan(auto = true, running = auto("B"), queued = own("A")))
    }

    @Test
    fun `an auto leap is skipped for a while after yours, then goes`() {
        assertIs<LeapPlan.Skip>(plan(auto = true, ownLeapAgoMs = 0))
        assertIs<LeapPlan.Skip>(plan(auto = true, ownLeapAgoMs = 2499))
        assertEquals(LeapPlan.Go(), plan(auto = true, ownLeapAgoMs = 2500))
        assertEquals(LeapPlan.Go(), plan(auto = true, ownLeapAgoMs = 60_000))
    }

    // (the S4 double leap: Recore's leap was opening its menu when you left-clicked Fast Leap)
    @Test
    fun `your leap takes over Auto Leap's running one before its head is clicked`() =
        assertEquals(LeapPlan.Go(takeOver = true), plan(auto = false, running = auto("JustZonax")))

    @Test
    fun `your leap goes after Auto Leap's once its head is clicked`() =
        assertEquals(LeapPlan.Go(), plan(auto = false, running = auto("JustZonax", headSent = true)))

    @Test
    fun `a stuck auto leap is replaced as before, not taken over`() =
        assertEquals(LeapPlan.Go(), plan(auto = false, running = auto("A", overdue = true)))

    @Test
    fun `your leap drops Auto Leap's queued one`() {
        assertEquals(LeapPlan.Go(dropQueued = true), plan(auto = false, queued = auto("A")))
        assertEquals(LeapPlan.Go(takeOver = true, dropQueued = true), plan(auto = false, running = auto("A"), queued = auto("B")))
    }

    @Test
    fun `your leap never takes over or drops a leap of yours`() =
        assertEquals(LeapPlan.Go(), plan(auto = false, running = own("A"), queued = own("B"), landing = own("C")))

    @Test
    fun `a leap of yours always goes`() {
        val states = listOf(null, own("A"), auto("A"), own("A", headSent = true), auto("A", headSent = true), auto("A", overdue = true))
        for (running in states) for (queued in states) for (landing in states) for (ago in listOf(null, 0L, 100L, 5000L)) {
            assertIs<LeapPlan.Go>(plan(auto = false, running, queued, landing, ago))
        }
    }
}
