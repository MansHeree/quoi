package quoi.module.impl.dungeon.recorder

import com.google.gson.Gson
import kotlin.test.*

class BossReplayChecksTest {
    private fun frame() = BossFrame(1.0, 2.0, 3.0, 179f, 10f, true, false, false, true, true, false, true, 2, "BONZO_STAFF", false, true)
    @Test fun roundTripPreservesMovementCameraAndActions() {
        val route = BossRecording(floor = "M7", phase = "P3", frames = listOf(frame()))
        val restored = Gson().fromJson(Gson().toJson(route), BossRecording::class.java)
        assertEquals(route, restored)
        assertTrue(BossReplayChecks.validate(restored))
    }
    @Test fun yawWrapAndDriftUseShortestRotationAndThreeDimensions() {
        assertEquals(2f, BossReplayChecks.yawError(-179f, 179f))
        assertEquals(5.0, BossReplayChecks.distance(frame(), 1.0, 5.0, 7.0))
    }
    @Test fun rejectsInvalidFrameAndUnsafeFileNames() {
        assertFalse(BossReplayChecks.validName("../other"))
        assertFalse(BossReplayChecks.validName("route.json"))
        assertTrue(BossReplayChecks.validName("healer_p3-1"))
        assertFalse(BossReplayChecks.validate(BossRecording(floor="M7", phase="P3", frames=emptyList())))
        assertFalse(BossReplayChecks.validate(BossRecording(floor="M7", phase="P3", frames=listOf(frame().copy(x=Double.NaN)))))
        assertFalse(BossReplayChecks.validate(BossRecording(floor="M7", phase="P3", frames=listOf(frame().copy(slot=9)))))
    }

    @Test fun cameraInterpolationUsesSubTickSamplesAndShortestYaw() {
        val track = listOf(BossCameraSample(0.0, 179f, 0f), BossCameraSample(0.5, -179f, 20f), BossCameraSample(1.0, -170f, 30f))
        val halfway = BossCameraTrack.sample(track, 0.25)!!
        assertEquals(180f, halfway.yaw)
        assertEquals(10f, halfway.pitch)
        assertEquals(track.first(), BossCameraTrack.sample(track, -1.0))
        assertEquals(track.last(), BossCameraTrack.sample(track, 2.0))
    }
    @Test fun cameraTrackValidationRejectsDuplicateTimesAndSupportsV1() {
        val old = BossRecording(floor="M7", phase="P3", frames=listOf(frame()))
        assertTrue(BossReplayChecks.validate(old))
        val sample = BossCameraSample(0.0, 20f, 10f)
        assertTrue(BossReplayChecks.validate(old.copy(version=2, camera=listOf(sample))))
        assertFalse(BossReplayChecks.validate(old.copy(version=2, camera=listOf(sample, sample))))
    }
}
