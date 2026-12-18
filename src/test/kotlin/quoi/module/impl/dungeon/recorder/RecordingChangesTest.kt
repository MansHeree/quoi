package quoi.module.impl.dungeon.recorder

import kotlin.test.*

class RecordingChangesTest {
    private val frame =
        BossFrame(1.0, 119.0, 90.0, 0f, 0f, false, false, false, false, false, false, false, 0, "TOOL", false, false)
    private val route = BossRecording(floor = "M7", phase = "P3", frames = listOf(frame))

    @Test fun stoppingWithoutResumingDoesNotOverwriteSavedRoute() {
        assertFalse(hasRecordedChanges(route, route.frames.toMutableList(), emptyList(), emptyList()))
    }

    @Test fun newFramesAndActionsAreSaved() {
        assertTrue(hasRecordedChanges(route, listOf(frame, frame), emptyList(), emptyList()))
        assertTrue(hasRecordedChanges(route, route.frames, listOf(1), emptyList()))
        assertTrue(hasRecordedChanges(route, route.frames, emptyList(), listOf(BossLeap(1, "Berserk"))))
        assertTrue(hasRecordedChanges(null, route.frames, emptyList(), emptyList()))
    }
}
