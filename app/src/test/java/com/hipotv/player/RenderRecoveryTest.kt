package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which problem the picture has, and the bounded steps that answer it. Logic only: real decoders need a device. */
class VideoPipelineClassifyTest {
    private fun input(
        active: Boolean = true, tracksKnown: Boolean = true, fileHasPicture: Boolean = true,
        hasVideoTrack: Boolean = true, supported: Boolean = true, selected: Boolean = true,
        surface: Boolean = true, frame: Boolean = false, timedOut: Boolean = false,
        codecBefore: Boolean = false, codecAfter: Boolean = false,
    ) = VideoPipelineInput(active, tracksKnown, fileHasPicture, hasVideoTrack, supported, selected, surface, frame, timedOut, codecBefore, codecAfter)

    private fun c(i: VideoPipelineInput) = VideoPipeline.classify(i)

    // Test K: legitimate audio is never a video failure.
    @Test fun audioFileWithoutPictureIsIntended() {
        assertEquals(VideoPipelineState.AUDIO_ONLY_INTENDED, c(input(fileHasPicture = false, hasVideoTrack = false, selected = false)))
    }

    @Test fun videoFileWithNoVideoTrackIsASourceProblem() {
        assertEquals(VideoPipelineState.NO_VIDEO_TRACK, c(input(hasVideoTrack = false, selected = false)))
    }

    @Test fun supportedTrackThatIsNotSelectedIsATrackSelectionProblem() {
        assertEquals(VideoPipelineState.TRACK_NOT_SELECTED, c(input(selected = false, supported = true)))
    }

    @Test fun unsupportedTrackIsADeviceLimit() {
        assertEquals(VideoPipelineState.TRACK_UNSUPPORTED, c(input(selected = false, supported = false)))
    }

    @Test fun decoderFailureBeforeAndAfterTheFirstFrameAreDifferent() {
        assertEquals(VideoPipelineState.DECODER_INIT_FAILED, c(input(codecBefore = true)))
        assertEquals(VideoPipelineState.DECODER_FAILED_AFTER_START, c(input(codecAfter = true, frame = true)))
    }

    @Test fun validPlaybackWithoutASurfaceIsNotAFault() {
        assertEquals(VideoPipelineState.SURFACE_ABSENT, c(input(surface = false, timedOut = true)))
    }

    @Test fun surfaceAttachedButNoFrameAfterTheLimitIsReported() {
        assertEquals(VideoPipelineState.NO_FRAME_WITH_SURFACE, c(input(timedOut = true)))
        assertEquals(VideoPipelineState.HEALTHY, c(input(timedOut = false)))
        assertEquals(VideoPipelineState.HEALTHY, c(input(frame = true, timedOut = true)))
    }

    @Test fun nothingIsJudgedBeforeTheTracksAreKnown() {
        assertEquals(VideoPipelineState.UNKNOWN, c(input(tracksKnown = false, hasVideoTrack = false, selected = false)))
        assertEquals(VideoPipelineState.UNKNOWN, c(input(active = false)))
    }
}

class RenderRecoveryPolicyTest {
    private val settle = 4_000L
    private val stuck = VideoPipelineState.NO_FRAME_WITH_SURFACE

    private fun runAll(p: RenderRecoveryPolicy, id: String = "v", state: VideoPipelineState = stuck): List<RenderStep> {
        val steps = mutableListOf<RenderStep>()
        var t = 0L
        repeat(20) {
            p.next(id, state, t)?.let { steps += it }
            t += settle
        }
        return steps
    }

    @Test fun missingPictureTriesGentleStepsFirstThenGivesUpOnce() {
        val steps = runAll(RenderRecoveryPolicy(settle))
        assertEquals(
            listOf(
                RenderStep.REATTACH_SURFACE, RenderStep.RESYNC_DECODER, RenderStep.RESET_VIDEO_RENDERER,
                RenderStep.REOPEN_SOURCE, RenderStep.GIVE_UP,
            ),
            steps,
        )
    }

    @Test fun eachStepGetsTimeForAFrameBeforeTheNext() {
        val p = RenderRecoveryPolicy(settle)
        assertEquals(RenderStep.REATTACH_SURFACE, p.next("v", stuck, 0))
        assertNull(p.next("v", stuck, 1_000))
        assertNull(p.next("v", stuck, settle - 1))
        assertEquals(RenderStep.RESYNC_DECODER, p.next("v", stuck, settle))
    }

    @Test fun aFrameEndsTheLadderAndCreditsTheStep() {
        val p = RenderRecoveryPolicy(settle)
        p.next("v", stuck, 0)
        p.next("v", stuck, settle)
        assertEquals(RenderStep.RESYNC_DECODER, p.onHealthy())
        assertNull(p.onHealthy())
        // A later, separate failure starts again from the gentlest step.
        assertEquals(RenderStep.REATTACH_SURFACE, p.next("v", stuck, 10 * settle))
    }

    @Test fun neverLoopsEvenIfTheProblemKeepsComingBack() {
        val p = RenderRecoveryPolicy(settle)
        var steps = 0
        var t = 0L
        repeat(100) {
            val s = p.next("v", stuck, t)
            if (s != null && s != RenderStep.GIVE_UP) steps++
            if (s == RenderStep.GIVE_UP) p.onSurfaceChanged() // a new surface may retry, but the cap holds
            t += settle
        }
        assertTrue("steps=$steps", steps <= RenderRecoveryPolicy.LIFETIME_CAP)
    }

    @Test fun afterGivingUpItStaysQuiet() {
        val p = RenderRecoveryPolicy(settle)
        runAll(p)
        assertTrue(p.exhausted)
        assertNull(p.next("v", stuck, 1_000_000))
    }

    @Test fun anotherVideoStartsFresh() {
        val p = RenderRecoveryPolicy(settle)
        runAll(p, "a")
        assertEquals(RenderStep.REATTACH_SURFACE, p.next("b", stuck, 2_000_000))
        assertFalse(p.exhausted)
    }

    @Test fun unsupportedOrMissingTracksAreNotRetried() {
        val p = RenderRecoveryPolicy(settle)
        assertEquals(RenderStep.GIVE_UP, p.next("v", VideoPipelineState.TRACK_UNSUPPORTED, 0))
        assertNull(p.next("v", VideoPipelineState.TRACK_UNSUPPORTED, 10_000))
        assertEquals(RenderStep.GIVE_UP, RenderRecoveryPolicy(settle).next("v", VideoPipelineState.NO_VIDEO_TRACK, 0))
    }

    @Test fun intendedAudioAndBackgroundPlaybackNeverRunAStep() {
        val p = RenderRecoveryPolicy(settle)
        listOf(VideoPipelineState.AUDIO_ONLY_INTENDED, VideoPipelineState.SURFACE_ABSENT, VideoPipelineState.HEALTHY, VideoPipelineState.UNKNOWN)
            .forEach { assertNull(it.name, p.next("v", it, 0)) }
    }

    @Test fun aDeviceDecoderStartFailureResetsTheRendererOnceThenReopens() {
        val steps = runAll(RenderRecoveryPolicy(settle), state = VideoPipelineState.DECODER_INIT_FAILED)
        assertEquals(listOf(RenderStep.RESET_VIDEO_RENDERER, RenderStep.REOPEN_SOURCE, RenderStep.GIVE_UP), steps)
    }

    @Test fun aNewSurfaceRestartsTheLadderButNotTheLifetimeCap() {
        val p = RenderRecoveryPolicy(settle)
        p.next("v", stuck, 0)
        p.onSurfaceChanged()
        assertEquals(RenderStep.REATTACH_SURFACE, p.next("v", stuck, 1))
    }
}

/** Rapid selection: the newest request is the only one allowed to change the session. */
class LoadGateTest {
    @Test fun onlyTheLatestRequestIsCurrent() {
        val g = LoadGate()
        val a = g.begin()
        assertTrue(g.isCurrent(a))
        val b = g.begin()
        assertFalse(g.isCurrent(a))
        assertTrue(g.isCurrent(b))
    }

    @Test fun tenRapidRequestsLeaveOnlyTheLastAuthoritativeEvenWhenTheyFinishOutOfOrder() {
        val g = LoadGate()
        val tickets = (1..10).map { g.begin() }
        val applied = mutableListOf<Int>()
        // The slowest early requests finish last: the order of completion is reversed.
        tickets.withIndex().reversed().forEach { (i, t) -> if (g.isCurrent(t)) applied += i + 1 }
        assertEquals(listOf(10), applied)
    }

    @Test fun invalidateStopsEverythingInFlight() {
        val g = LoadGate()
        val t = g.begin()
        g.invalidate()
        assertFalse(g.isCurrent(t))
    }
}

class QueueAssemblyTest {
    private val ids = listOf("a", "b", "c")

    @Test fun agreeingPartsAreKept() {
        assertEquals(SavedQueue(ids, 1, 500), QueueAssembly.assemble(ids, "b", 1, 500))
    }

    @Test fun aQueueWrittenAfterThePositionIsRealignedByMediaId() {
        assertEquals(SavedQueue(ids, 2, 500), QueueAssembly.assemble(ids, "c", 0, 500))
    }

    @Test fun aVideoThatIsNoLongerInTheQueueDropsTheSavedQueue() {
        assertNull(QueueAssembly.assemble(ids, "z", 1, 500))
    }

    @Test fun damagedPartsAreRefused() {
        assertNull(QueueAssembly.assemble(emptyList(), "a", 0, 0))
        assertNull(QueueAssembly.assemble(listOf("a", ""), "a", 0, 0))
        assertNull(QueueAssembly.assemble(ids, "a", 0, -1))
        assertNull(QueueAssembly.assemble(ids, "", 0, 0))
    }
}
