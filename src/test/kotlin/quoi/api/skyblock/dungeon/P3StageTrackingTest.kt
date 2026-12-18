package quoi.api.skyblock.dungeon

import quoi.api.skyblock.dungeon.enums.Stage
import kotlin.test.*

/**
 * Replays real P3 chat through Stage the way Floor7 drives it, so section changes (and the auto leaps that hang off
 * them) can be checked without a game. The resource is the unformatted chat of a real run on 2026-10-25 17:51, where
 * every section after S1 used to go unnoticed.
 */
class P3StageTrackingTest {
    companion object {
        init {
            // Dungeon (used by Stage for player stats) touches block registries, so Minecraft must be bootstrapped
            net.minecraft.SharedConstants.tryDetectVersion()
            net.minecraft.server.Bootstrap.bootStrap()
        }
    }

    private val realRun = javaClass.getResource("/p3/run-2026-10-25-1751.txt")!!.readText().lines().filter {
        it.isNotBlank()
    }

    /** Same order as Floor7's chat handler: core opening first, then section progress while in S1-S4. */
    private fun replay(messages: List<String>): List<Pair<Stage, Stage>> {
        Stage.resetAll()
        Stage.S1.start()
        var stage = Stage.S1
        val changes = mutableListOf<Pair<Stage, Stage>>()
        for (message in messages) {
            if (message.startsWith("The Core entrance is opening!")) {
                changes += stage to Stage.S5
                stage = Stage.S5
                continue
            }
            if (stage.number in 1..4) {
                val next = stage.process(message)
                if (next != stage) {
                    changes += stage to next
                    stage = next
                }
            }
        }
        return changes
    }

    private val everySection = listOf(
        Stage.S1 to Stage.S2,
        Stage.S2 to Stage.S3,
        Stage.S3 to Stage.S4,
        Stage.S4 to Stage.S5
    )

    @Test fun rewrittenMessagesFromARealRunAdvanceEverySection() {
        assertEquals(33, realRun.size)
        assertEquals(everySection, replay(realRun))
    }

    @Test fun hypixelsOriginalWordingAdvancesEverySection() {
        val original = realRun.map {
            it.replace(Regex(" (activated|completed) (terminal|lever|device)!"), " $1 a $2!")
                .replace(Regex(" \\([\\d.]+s \\| [\\d.]+s\\)$"), "")
        }
        assertTrue(original.first().endsWith("activated a terminal! (1/7)"))
        assertEquals(everySection, replay(original))
    }

    @Test fun aGateMessageArrivingAfterTheNextSectionStartedStillEndsTheSection() {
        // order seen on 2026-10-25 17:30: S1 finishes, S2 starts counting, then S1's gate message arrives
        val changes = replay(
            listOf(
                "A activated a terminal! (1/4)",
                "A activated a terminal! (2/4)",
                "A activated a terminal! (3/4)",
                "Player1 completed a device! (4/4)",
                "B activated a lever! (1/8)",
                "B completed a device! (3/8)",
                "The gate has been destroyed!",
            )
        )
        assertEquals(listOf(Stage.S1 to Stage.S2), changes)
    }

    @Test fun progressWithoutTheGateDoesNotEndTheSection() {
        assertEquals(emptyList(), replay(listOf("A activated a terminal! (1/2)", "A activated a terminal! (2/2)")))
    }
}
