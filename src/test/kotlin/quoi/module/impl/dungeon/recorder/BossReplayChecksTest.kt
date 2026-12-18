package quoi.module.impl.dungeon.recorder

import com.google.gson.Gson
import kotlin.test.*

class BossReplayChecksTest {
    private fun frame() =
        BossFrame(1.0, 2.0, 3.0, 179f, 10f, true, false, false, true, true, false, true, 2, "BONZO_STAFF", false, true)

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
        assertFalse(BossReplayChecks.validate(BossRecording(floor = "M7", phase = "P3", frames = emptyList())))
        assertFalse(
            BossReplayChecks.validate(
                BossRecording(floor = "M7", phase = "P3", frames = listOf(frame().copy(x = Double.NaN)))
            )
        )
        assertFalse(
            BossReplayChecks.validate(
                BossRecording(floor = "M7", phase = "P3", frames = listOf(frame().copy(slot = 9)))
            )
        )
    }

    @Test fun cameraInterpolationUsesSubTickSamplesAndShortestYaw() {
        val track =
            listOf(
                BossCameraSample(0.0, 179f, 0f),
                BossCameraSample(0.5, -179f, 20f),
                BossCameraSample(1.0, -170f, 30f)
            )
        val halfway = BossCameraTrack.sample(track, 0.25)!!
        assertEquals(180f, halfway.yaw)
        assertEquals(10f, halfway.pitch)
        assertEquals(track.first(), BossCameraTrack.sample(track, -1.0))
        assertEquals(track.last(), BossCameraTrack.sample(track, 2.0))
    }

    @Test fun cameraTrackValidationRejectsDuplicateTimesAndSupportsV1() {
        val old = BossRecording(floor = "M7", phase = "P3", frames = listOf(frame()))
        assertTrue(BossReplayChecks.validate(old))
        val sample = BossCameraSample(0.0, 20f, 10f)
        assertTrue(BossReplayChecks.validate(old.copy(version = 2, camera = listOf(sample))))
        assertFalse(BossReplayChecks.validate(old.copy(version = 2, camera = listOf(sample, sample))))
    }

    @Test fun teleportsAreTicksThatJumpMoreThanThreeBlocks() {
        val path = listOf(0.0, 0.3, 0.6, 12.6, 12.9, 13.1, 20.0).map { frame().copy(x = it) }
        assertEquals(listOf(3, 6), BossReplayChecks.teleportTicks(path))
    }

    @Test fun roomRecordingsAreValidOnlyWithARoomName() {
        assertTrue(
            BossReplayChecks.validate(
                BossRecording(floor = RoomFrames.ROOM, phase = "Cathedral", frames = listOf(frame()))
            )
        )
        assertFalse(
            BossReplayChecks.validate(BossRecording(floor = RoomFrames.ROOM, phase = "", frames = listOf(frame())))
        )
        assertFalse(
            BossReplayChecks.validate(BossRecording(floor = "F7", phase = "Cathedral", frames = listOf(frame())))
        )
    }

    @Test fun ringTriggersOnlyOnReentry() {
        val ring = BossRingEntry()
        assertFalse(ring.update(true))
        assertFalse(ring.update(false))
        assertTrue(ring.update(true))
        assertFalse(ring.update(true))
        assertFalse(ring.update(false))
        assertTrue(ring.update(true))
    }

    @Test fun entryKeysAreIgnoredOnlyUntilReleased() {
        val input = BossRingInputs()
        input.arm(1)
        assertFalse(input.isManual(1))
        assertTrue(input.isManual(1 or 16))
        assertFalse(input.isManual(0))
        assertTrue(input.isManual(1))
    }

    @Test fun smoothCameraPreservesSamplesAndDoesNotOvershoot() {
        val track =
            listOf(
                BossCameraSample(0.0, 170f, 0f),
                BossCameraSample(0.2, 179f, 10f),
                BossCameraSample(0.8, -178f, 15f),
                BossCameraSample(1.0, -175f, 20f)
            )
        for (i in 0..100) {
            val t = i / 100.0
            val sample = BossCameraTrack.sample(track, t, true)!!
            assertTrue(sample.pitch in 0f..20f)
        }
        assertEquals(10f, BossCameraTrack.sample(track, 0.2, true)!!.pitch)
        assertEquals(15f, BossCameraTrack.sample(track, 0.8, true)!!.pitch)
        val left = BossCameraTrack.sample(track, 0.8 - 0.00001, true)!!
        val right = BossCameraTrack.sample(track, 0.8 + 0.00001, true)!!
        assertTrue(BossReplayChecks.yawError(left.yaw, right.yaw) < 0.01f)
    }

    @Test fun terminalMarkersPersistAndMustReferToValidTicks() {
        val route =
            BossRecording(version = 3, floor = "M7", phase = "P3", frames = listOf(frame()), terminalWaits = listOf(1))
        assertTrue(BossReplayChecks.validate(route))
        assertEquals(route, Gson().fromJson(Gson().toJson(route), BossRecording::class.java))
        assertFalse(BossReplayChecks.validate(route.copy(terminalWaits = listOf(2))))
    }

    @Test fun largeTriggerDoesNotRelaxAlignmentRequirements() {
        val f = frame()
        assertTrue(BossReplayChecks.alignedStart(f, 1.01, 2.0, 3.0, 179f, 10f, 0.0))
        assertFalse(BossReplayChecks.alignedStart(f, 1.5, 2.0, 3.0, 179f, 10f, 0.0))
        assertFalse(BossReplayChecks.alignedStart(f, 1.0, 2.0, 3.0, 170f, 10f, 0.0))
        assertFalse(BossReplayChecks.alignedStart(f, 1.0, 2.0, 3.0, 179f, 10f, 0.1))
        assertFalse(BossReplayChecks.alignedStart(f, 1.04, 2.0, 3.0, 179f, 10f, 0.0))
        assertFalse(BossReplayChecks.alignedStart(f, 1.0, 2.0, 3.0, 179f, 10f, 0.0001))
    }

    @Test fun roleLeapMarkersRoundTripAndSupportEndOfRecording() {
        val route =
            BossRecording(
                version = 4,
                floor = "M7",
                phase = "P3",
                frames = listOf(frame()),
                leaps = listOf(BossLeap(1, "Healer"))
            )
        assertTrue(BossReplayChecks.validate(route))
        assertEquals(route, Gson().fromJson(Gson().toJson(route), BossRecording::class.java))
        assertTrue(BossReplayChecks.validate(route.copy(version = 3, leaps = null)))
    }

    @Test fun exactMiningTargetPersistsWithoutChangingOlderFrames() {
        val target = BossMineTarget(108, 119, 93)
        val route =
            BossRecording(
                version = 5,
                floor = "F7",
                phase = "P3",
                frames = listOf(frame().copy(attack = true, mineTarget = target))
            )
        assertTrue(BossReplayChecks.validate(route))
        assertEquals(route, Gson().fromJson(Gson().toJson(route), BossRecording::class.java))
        assertTrue(target.matches(net.minecraft.core.BlockPos(108, 119, 93)))
        assertFalse(target.matches(net.minecraft.core.BlockPos(108, 119, 94)))
        assertNull(Gson().fromJson(Gson().toJson(frame()), BossFrame::class.java).mineTarget)
    }

    @Test fun invalidOrAmbiguousLeapMarkersAreRejected() {
        val route = BossRecording(version = 4, floor = "F7", phase = "P3", frames = listOf(frame()))
        assertFalse(BossReplayChecks.validate(route.copy(leaps = listOf(BossLeap(2, "Healer")))))
        assertFalse(BossReplayChecks.validate(route.copy(leaps = listOf(BossLeap(0, "Unknown")))))
        assertFalse(BossReplayChecks.validate(route.copy(leaps = listOf(BossLeap(0, "Healer"), BossLeap(0, "Tank")))))
    }

    @Test fun resyncFindsTheRecordedTickALatePlayerIsAt() {
        val path = (0..20).map { frame().copy(x = it * 1.5) }
        assertEquals(8, BossReplayChecks.resync(path, 10, 12.0, 2.0, 3.0, 1.0))
        assertNull(BossReplayChecks.resync(path, 10, 15.0, 2.0, 3.0, 1.0))
        assertNull(BossReplayChecks.resync(path, 10, 12.0, 9.0, 3.0, 1.0))
        assertNull(BossReplayChecks.resync(path, 20, 0.0, 2.0, 3.0, 1.0))
    }

    @Test fun superboomAndInfiniboomCountAsTheSameItem() {
        assertTrue(BossReplayChecks.sameItem("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT"))
        assertTrue(BossReplayChecks.sameItem("INFINITE_SUPERBOOM_TNT", "SUPERBOOM_TNT"))
        assertFalse(BossReplayChecks.sameItem("BONZO_STAFF", "SUPERBOOM_TNT"))
    }

    @Test fun leverPhaseFollowsBossHeights() {
        assertEquals(1, BossReplayChecks.phaseAtY(220))
        assertEquals(3, BossReplayChecks.phaseAtY(120))
        assertEquals(5, BossReplayChecks.phaseAtY(10))
    }

    @Test fun findSlotLooksUpItemsByIdAnywhereInTheHotbar() {
        val hotbar =
            listOf(null, "FISHING_ROD", "DUNGEONBREAKER", null, null, null, "SUPERBOOM_TNT", "BONZO_STAFF", null)
        assertEquals(2, BossReplayChecks.findSlot(hotbar, 2, "DUNGEONBREAKER"))
        assertEquals(2, BossReplayChecks.findSlot(hotbar, 4, "DUNGEONBREAKER"))
        assertEquals(6, BossReplayChecks.findSlot(hotbar, 6, "INFINITE_SUPERBOOM_TNT"))
        assertNull(BossReplayChecks.findSlot(hotbar, 3, "SPIRIT_SCEPTRE"))
    }

    @Test fun loadoutSwapMarksRoundTripAndMustFallInsideTheRoute() {
        val route =
            BossRecording(
                version = 6,
                floor = "F7",
                phase = "P3",
                frames = listOf(frame(), frame()),
                loadoutSwaps = listOf(1)
            )
        val restored = Gson().fromJson(Gson().toJson(route), BossRecording::class.java)
        assertEquals(listOf(1), restored.loadoutSwaps)
        assertTrue(BossReplayChecks.validate(restored))
        assertFalse(BossReplayChecks.validate(route.copy(loadoutSwaps = listOf(5))))
        assertTrue(hasRecordedChanges(route, route.frames, emptyList(), emptyList(), listOf(0)))
    }

    @Test fun knockbackMarksMustFallInsideTheRoute() {
        val route =
            BossRecording(
                version = 6,
                floor = "F7",
                phase = "P3",
                frames = listOf(frame(), frame()),
                knockbacks = listOf(1)
            )
        assertTrue(BossReplayChecks.validate(Gson().fromJson(Gson().toJson(route), BossRecording::class.java)))
        assertFalse(BossReplayChecks.validate(route.copy(knockbacks = listOf(3))))
    }

    @Test fun ringResetLetsATeleportOntoTheRingCountAsEntering() {
        val entry = BossRingEntry()
        assertFalse(entry.update(true))
        entry.reset()
        assertTrue(entry.update(true))
    }

    @Test fun leverStopIsPlannedSoTheSlideEndsAtTheRecordedRestSpot() {
        // walking +x at 0.3/tick, clicking at tick 6, sliding to rest at x=2.25 from tick 8 on
        val xs = listOf(0.0, 0.3, 0.6, 0.9, 1.2, 1.5, 1.8, 2.1, 2.25, 2.25, 2.25)
        val path = xs.map { frame().copy(x = it) }
        assertEquals(8, BossReplayChecks.restIndex(path, 6))
        val stop = assertNotNull(BossReplayChecks.plannedStopTick(path, 2, 6, path[8]))
        assertTrue(stop in 2..6)
        // letting go there leaves you closer to the rest spot than freezing at the click
        val k = 0.546 / (1 - 0.546)
        fun slideEnd(j: Int) = xs[j] + (xs[j] - xs[j - 1]) * k
        assertTrue(kotlin.math.abs(slideEnd(stop) - 2.25) <= kotlin.math.abs(slideEnd(6) - 2.25))
    }

    @Test fun leverHitLandingFromAJumpHoldsOnTheClickTickNotMidJump() {
        // EE2's first lever as recorded: into the wall, a jump up to the lever's ledge, the hit on landing (tick 28 there,
        // 12 here), running on. Letting go 6 ticks early, mid-jump, never got onto the ledge.
        val xyz = listOf(
            Triple(
                107.4493,
                122.2492,
                109.4494
            ),
            Triple(107.4240, 122.2522, 110.2557), Triple(107.4008, 122.1768, 111.0150),
            Triple(
                107.3793,
                122.0244,
                111.7000
            ),
            Triple(107.3533, 122.0000, 111.7000), Triple(107.0707, 122.4200, 111.7000),
            Triple(
                106.9095,
                122.7532,
                111.7000
            ),
            Triple(106.7573, 123.0013, 111.7000), Triple(106.6145, 123.1661, 111.7191),
            Triple(
                106.4801,
                123.2492,
                111.7616
            ),
            Triple(106.3575, 123.2522, 111.8257), Triple(106.2461, 123.1768, 111.8841),
            Triple(
                106.1446,
                123.0625,
                111.9372
            ),
            Triple(106.0523, 123.0625, 111.9855), Triple(105.6722, 123.0625, 112.7000),
        )
        val path = xyz.map { (x, y, z) -> frame().copy(x = x, y = y, z = z) }
        val lever = 12
        assertEquals(lever, BossReplayChecks.restIndex(path, lever))
        // no early let-go anywhere on the way up: the hold is on the click tick itself
        for (from in 0..lever) assertNull(BossReplayChecks.plannedStopTick(path, from, lever, path[lever]))
    }

    @Test fun aStopAfterAJumpIsNotASlideToSkip() {
        // a click on flat ground, then a jump onto a block and a stop there: the jump has to be played after the wait
        val xs = listOf(0.0, 0.3, 0.6, 0.9, 1.1, 1.3, 1.4, 1.45, 1.45, 1.45)
        val ys = listOf(0.0, 0.0, 0.0, 0.0, 0.42, 0.75, 1.0, 1.0, 1.0, 1.0)
        val path = xs.indices.map { frame().copy(x = xs[it], y = ys[it]) }
        assertEquals(3, BossReplayChecks.restIndex(path, 3))
        // and a stop spot on another height is never slid to
        assertNull(BossReplayChecks.plannedStopTick(path, 0, 3, path[7]))
    }

    @Test fun earlyLavaBounceGoesStraightToTheRecordedBounce() {
        // EE2 on the real server: the bounce recorded at tick 90 landed while playback was still on tick 89
        assertEquals(90, BossReplayChecks.earlyBounceTick(listOf(90), 89, ticksSinceBounce = 1))
        assertEquals(90, BossReplayChecks.earlyBounceTick(listOf(90), 87, ticksSinceBounce = 1))
        assertEquals(90, BossReplayChecks.earlyBounceTick(listOf(90), 88, ticksSinceBounce = 0))
        // more than 3 ticks early is not that bounce; an older push or none doesn't move playback
        assertNull(BossReplayChecks.earlyBounceTick(listOf(90), 86, ticksSinceBounce = 1))
        assertNull(BossReplayChecks.earlyBounceTick(listOf(90), 89, ticksSinceBounce = 2))
        // on the bounce tick itself the normal sync handles it
        assertNull(BossReplayChecks.earlyBounceTick(listOf(90), 90, ticksSinceBounce = 1))
        assertNull(BossReplayChecks.earlyBounceTick(emptyList(), 89, ticksSinceBounce = 1))
        assertEquals(40, BossReplayChecks.earlyBounceTick(listOf(10, 40, 42), 38, ticksSinceBounce = 1))
    }

    @Test fun recordedClickUsesTheRecordingsPoseNotTheAlignersSneak() {
        val stand = frame().copy(sneak = false, use = false)
        val crouch = stand.copy(sneak = true)
        // EE2 starts by its lever: the aligner sneaks you in, but the recording stood for the click on tick 1.
        assertFalse(BossReplayChecks.crouchedAt(listOf(stand, stand.copy(use = true)), 1))
        // the pose follows the sneak key a tick late
        assertTrue(BossReplayChecks.crouchedAt(listOf(crouch, stand.copy(use = true)), 1))
        assertFalse(BossReplayChecks.crouchedAt(listOf(stand, crouch.copy(use = true)), 1))
        // a click on the first tick has no tick before it: its own key
        assertTrue(BossReplayChecks.crouchedAt(listOf(crouch), 0))
        assertFalse(BossReplayChecks.crouchedAt(listOf(stand), 0))
    }
}
