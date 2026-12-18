package quoi.module.impl.dungeon.recorder

import kotlin.test.*

class RecordingEditsTest {
    private fun at(
        x: Double,
        forward: Boolean = true,
        item: String? = "ASPECT_OF_THE_VOID",
        sneak: Boolean = false,
        use: Boolean = false
    ) = BossFrame(x, 70.0, 0.0, 0f, 0f, forward, false, false, false, false, sneak, false, 0, item, false, use)

    private fun route(frames: List<BossFrame>) = BossRecording(
        floor = RoomFrames.ROOM,
        phase = "Cathedral",
        frames = frames,
        camera = frames.indices.map { BossCameraSample(it.toDouble(), 0f, 0f) },
        secrets = listOf(BossSecret(2, "chest"), BossSecret(8, "bat")),
        loadoutSwaps = listOf(3, 7),
        loadoutCommands = listOf("a", "b"),
    )

    @Test fun cutShiftsEveryTickListAndDropsWhatWasInside() {
        val r = route((0 until 10).map { at(it.toDouble()) })
        val cut = RecordingEdits.cut(r, 3, 6)
        assertEquals(listOf(0.0, 1.0, 2.0, 6.0, 7.0, 8.0, 9.0), cut.frames.map { it.x })
        assertEquals(listOf(BossSecret(2, "chest"), BossSecret(5, "bat")), cut.secrets)
        assertEquals(listOf(4), cut.loadoutSwaps)
        assertEquals(listOf("b"), cut.loadoutCommands)
        assertEquals(listOf(0.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0), cut.camera!!.map { it.tick })
        assertTrue(BossReplayChecks.validate(cut))
    }

    @Test fun trimKeepsOnlyTheRange() {
        val r = route((0 until 10).map { at(it.toDouble()) })
        val t = RecordingEdits.trim(r, 2, 8)
        assertEquals((2..8).map { it.toDouble() }, t.frames.map { it.x })
        assertEquals(listOf(BossSecret(0, "chest"), BossSecret(6, "bat")), t.secrets)
    }

    @Test fun removeIdleShortensStandingStillButKeepsMarkedTicks() {
        val frames =
            (0 until 3).map { at(it.toDouble()) } + List(20) { at(3.0, forward = false) } +
                (4 until 7).map { at(it.toDouble()) }
        val r = BossRecording(floor = RoomFrames.ROOM, phase = "x", frames = frames)
        val (idle, removed) = RecordingEdits.removeIdle(r)
        assertEquals(17, removed)
        assertEquals(frames.size - 17, idle.frames.size)
        val marked = r.copy(secrets = listOf(BossSecret(12, "item")))
        // the secret splits the run into 8 ticks (left alone) and 10 ticks (shortened to 2)
        assertEquals(8, RecordingEdits.removeIdle(marked).second)
    }

    @Test fun actionsNameEveryInput() {
        val frames =
            listOf(
                at(0.0),
                at(0.5, sneak = true, use = true),
                at(10.0),
                at(10.5, item = "SUPERBOOM_TNT", use = true),
                at(10.5),
                at(10.5, item = "SPIRIT_SCEPTRE", use = true),
                at(10.5),
                at(10.5, item = null, use = true)
            )
        val r =
            BossRecording(
                floor = RoomFrames.ROOM,
                phase = "x",
                frames = frames,
                secrets = listOf(BossSecret(8, "chest"))
            )
        assertEquals(
            listOf("E" to 1, "Superboom" to 3, "Spirit" to 5, "Secret" to 7),
            RecordingEdits.actions(r).map {
                it.name to
                    it.tick
            }
        )
    }

    @Test fun deleteAndMoveClicksButNotTeleports() {
        val frames =
            listOf(
                at(0.0),
                at(0.5, sneak = true, use = true),
                at(10.0),
                at(10.5, item = null),
                at(10.5, item = null, use = true),
                at(10.5, item = null)
            )
        val r = BossRecording(floor = RoomFrames.ROOM, phase = "x", frames = frames)
        val acts = RecordingEdits.actions(r)
        assertTrue(RecordingEdits.delete(r, acts.first { it.kind == ActionKind.ETHERWARP }).isFailure)
        val click = acts.first { it.kind == ActionKind.INTERACT }
        assertFalse(RecordingEdits.delete(r, click).getOrThrow().frames[4].use)
        val moved = RecordingEdits.move(r, click, -1).getOrThrow()
        assertEquals(listOf(false, true, false), moved.frames.subList(2, 5).map { it.use })
        val added = RecordingEdits.add(r, 2, AddKind.CLICK).getOrThrow()
        assertTrue(added.frames[2].attack)
        val swapped = RecordingEdits.add(r, 3, AddKind.SLOT3).getOrThrow()
        assertEquals(listOf(0, 2, 2, 2), swapped.frames.drop(2).map { it.slot })
    }

    @Test fun deleteRangeTrimsEndsButRefusesJumps() {
        val r = route((0 until 10).map { at(it.toDouble()) })
        assertEquals(7, RecordingEdits.deleteRange(r, 7, 9).getOrThrow().frames.size)
        assertEquals(7, RecordingEdits.deleteRange(r, 0, 2).getOrThrow().frames.size)
        assertTrue(RecordingEdits.deleteRange(r, 3, 5).isFailure)
    }
}
