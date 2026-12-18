package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.time.RecordingClockAligner
import com.example.formcoach.core.time.RecordingStartClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_START1 (CAM-5, REC-4, SEG-1, TRK-6, Section 0 #3): Start-clock barrier, single origin reset, and alignment
 * of saved landmark and cue timestamps to frame 0 of the recorded video.
 */
class RecordingClockAlignerTest {

    private fun msToNs(ms: Long) = ms * 1_000_000L

    @Test
    fun `CAM-5 SEG-1 armForRecordingStart sets barrier, drops in-flight pre-Start frames, and ensureArmed does not double-reset`() {
        val clock = RecordingStartClock()
        // Framing preview runs for 35 seconds before the lifter taps Start.
        val (f0, t0) = clock.nextFrameTimestamp(msToNs(100_000), msToNs(100_020), fallbackClockMs = 0L)
        val (f1, t1) = clock.nextFrameTimestamp(msToNs(135_000), msToNs(135_020), fallbackClockMs = 35_000L)
        assertEquals(0, f0)
        assertEquals(0L, t0)
        assertEquals(1, f1)
        assertEquals(35_000L, t1)
        assertTrue("preview frames pass before Start", clock.shouldEmitLiveResult(f1, isVideoRecording = false))

        // Lifter taps Start: armForRecordingStart() sets barrier = 2 and resets origin.
        val barrier = clock.armForRecordingStart()
        assertEquals(2, barrier)
        assertEquals(2, clock.currentBarrierFrameIndex())
        // Even before VideoCapture reports isVideoRecording = true, in-flight frame f1 (35 000 ms) is dropped!
        assertFalse("in-flight pre-Start frame dropped immediately after arm", clock.shouldEmitLiveResult(f1, isVideoRecording = false))
        assertFalse("earlier pre-Start frame dropped too", clock.shouldEmitLiveResult(f0, isVideoRecording = false))

        // First post-Start pose frame arrives at 135 050 ms -> stamped t = 0 ms with index = 2.
        val (f2, t2) = clock.nextFrameTimestamp(msToNs(135_050), msToNs(135_075), fallbackClockMs = 35_050L)
        assertEquals(2, f2)
        assertEquals(0L, t2)
        assertTrue("first post-Start frame passes barrier", clock.shouldEmitLiveResult(f2, isVideoRecording = false))

        // Second post-Start frame at +66 ms arrives before startRecording() coroutine runs.
        val (f3, t3) = clock.nextFrameTimestamp(msToNs(135_116), msToNs(135_140), fallbackClockMs = 35_116L)
        assertEquals(3, f3)
        assertEquals(66L, t3)

        // Async startRecording() calls ensureArmedForRecordingStart(): must NOT reset origin or advance barrier!
        assertEquals(2, clock.ensureArmedForRecordingStart())
        val (f4, t4) = clock.nextFrameTimestamp(msToNs(135_183), msToNs(135_205), fallbackClockMs = 35_183L)
        assertEquals(4, f4)
        assertEquals("origin was not double-reset", 133L, t4)
        assertTrue("f2 still passes barrier", clock.shouldEmitLiveResult(f2, isVideoRecording = true))

        // Video encoder starts 240 ms after first post-Start pose frame (Pixel 9 REALTIME clock domain).
        clock.onVideoEncoderStart(msToNs(135_310))
        assertEquals(260L, clock.measuredVideoStartOffsetMs())
        // First Status with recordedDurationNanos = 33 ms at wall 135 323 ms -> refined videoOrigin = 135 290 ms -> offset = 240 ms.
        clock.onVideoEncoderStatus(wallNowNs = msToNs(135_323), recordedDurationNanos = msToNs(33))
        assertEquals(240L, clock.measuredVideoStartOffsetMs())
        // Later Status events do not jitter the refined origin.
        clock.onVideoEncoderStatus(wallNowNs = msToNs(136_500), recordedDurationNanos = msToNs(1_100))
        assertEquals(240L, clock.measuredVideoStartOffsetMs())

        // Stopping recording disarms barrier for preview while keeping the measured offset readable for handoff.
        clock.onRecordingStopped()
        assertEquals(240L, clock.measuredVideoStartOffsetMs())
        assertTrue("preview resumes after stop", clock.shouldEmitLiveResult(f1, isVideoRecording = false))

        // Next Start resets cleanly with a new barrier and zero offset until measured again.
        assertEquals(5, clock.armForRecordingStart())
        assertEquals(0L, clock.measuredVideoStartOffsetMs())
    }

    @Test
    fun `CAM-5 ensureArmedForRecordingStart arms directly when caller skips armForRecordingStart`() {
        val clock = RecordingStartClock()
        clock.nextFrameTimestamp(msToNs(10_000), msToNs(10_010), 0L)
        val barrier = clock.ensureArmedForRecordingStart()
        assertEquals(1, barrier)
        assertFalse(clock.shouldEmitLiveResult(0, isVideoRecording = false))
        val (idx, ts) = clock.nextFrameTimestamp(msToNs(25_000), msToNs(25_010), 15_000L)
        assertEquals(1, idx)
        assertEquals(0L, ts)
    }

    @Test
    fun `CAM-5 REC-4 resolveVideoStartOffsetMs handles REALTIME, UNKNOWN-domain fallback, bounds, and Settings cap`() {
        // 1. REALTIME domain: pose pts and wall clock are within 25 ms -> sensor pts is used (excludes delivery lag).
        assertEquals(
            240L,
            RecordingClockAligner.resolveVideoStartOffsetMs(
                firstPosePtsNs = msToNs(500_000),
                firstPoseWallNs = msToNs(500_025),
                videoOriginWallNs = msToNs(500_240)
            )
        )
        // 2. UNKNOWN domain (e.g. uptime vs elapsedRealtime separated by 60 s): falls back to wall-vs-wall delta.
        assertEquals(
            215L,
            RecordingClockAligner.resolveVideoStartOffsetMs(
                firstPosePtsNs = msToNs(440_000),
                firstPoseWallNs = msToNs(500_025),
                videoOriginWallNs = msToNs(500_240)
            )
        )
        // 3. Zero / negative / missing / over-cap offsets return 0 ms.
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(null, msToNs(500_000), msToNs(500_200))
            .let { if (it == 200L) 0L else -1L }) // null pts falls back to wall-vs-wall -> 200 ms!
        assertEquals(
            200L,
            RecordingClockAligner.resolveVideoStartOffsetMs(null, msToNs(500_000), msToNs(500_200))
        )
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), null, msToNs(500_200)))
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), msToNs(500_000), null))
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_300), msToNs(500_300), msToNs(500_200)))
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), msToNs(500_000), msToNs(501_501)))
        assertEquals(1500L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), msToNs(500_000), msToNs(501_500)))

        // 4. Named Settings threshold camMaxVideoStartOffsetMs governs the cap (0 disables alignment).
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(1500.0, defaults.camMaxVideoStartOffsetMs, 1e-9)
        val desc = ThresholdConfig.DESCRIPTORS.single { it.key == "camMaxVideoStartOffsetMs" }
        assertEquals("Recording", desc.section)
        assertEquals("ms", desc.unit)
        val disabled = defaults.withOverride("camMaxVideoStartOffsetMs", 0.0)
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), msToNs(500_010), msToNs(500_240), disabled))
        val tight = defaults.withOverride("camMaxVideoStartOffsetMs", 200.0)
        assertEquals(0L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), msToNs(500_010), msToNs(500_240), tight))
        assertEquals(180L, RecordingClockAligner.resolveVideoStartOffsetMs(msToNs(500_000), msToNs(500_010), msToNs(500_180), tight))
        assertEquals(200.0, ThresholdConfig.fromMap(tight.toMap()).camMaxVideoStartOffsetMs, 1e-9)
    }

    @Test
    fun `REC-4 alignFrames, alignRecordedFrames, alignCueLogs and alignLiveSummary shift in lockstep and drop pre-video frames`() {
        val frames = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(LiftType.BACK_SQUAT, repCount = 2))
        val firstMs = frames.first().timestampMs
        val shifted = RecordingClockAligner.alignFrames(frames, 240L)
        assertTrue("pre-video frames before 240 ms dropped", shifted.size < frames.size)
        assertTrue("every kept frame is >= 0 ms", shifted.all { it.timestampMs >= 0L })
        assertEquals(frames.last().timestampMs - 240L, shifted.last().timestampMs)
        assertEquals(frames, RecordingClockAligner.alignFrames(frames, 0L))

        // Defensive edge case: offset larger than the entire short list keeps frames clamped to 0 instead of empty.
        val tiny = frames.take(3)
        val clamped = RecordingClockAligner.alignFrames(tiny, 5_000L)
        assertEquals(3, clamped.size)
        assertTrue(clamped.all { it.timestampMs == 0L })

        // Cue logs shift in lockstep and clamp at 0.
        val cues = listOf(
            CueLogEntry(100L, "TRK-6", "Counting only.", "", delivered = true, spoken = true),
            CueLogEntry(3_240L, "SQ-8", "Push knees out", "", delivered = true, spoken = true)
        )
        val shiftedCues = RecordingClockAligner.alignCueLogs(cues, 240L)
        assertEquals(listOf(0L, 3_000L), shiftedCues.map { it.timestampMs })

        // Full LiveCompletedSetSummary shifts recordedFrames (raw + smoothed) and cueLogs together.
        val session = LiveCoachingSession(liftType = LiftType.BACK_SQUAT, requireGreenFramingForAutoArm = false)
        frames.forEach { session.processFrame(it) }
        val summary = session.triggerManualEndSet(frames.last().timestampMs).copy(cueLogs = cues)
        val aligned = RecordingClockAligner.alignLiveSummary(summary, 240L)
        assertTrue(aligned.recordedFrames.size < summary.recordedFrames.size)
        assertTrue(aligned.recordedFrames.all { it.rawFrame.timestampMs >= 0L && it.smoothedFrame.timestampMs >= 0L })
        assertEquals(summary.recordedFrames.last().rawFrame.timestampMs - 240L, aligned.recordedFrames.last().rawFrame.timestampMs)
        assertEquals(summary.recordedFrames.last().smoothedFrame.timestampMs - 240L, aligned.recordedFrames.last().smoothedFrame.timestampMs)
        assertTrue(aligned.recordedFrames.all { it.rawFrame.timestampMs == it.smoothedFrame.timestampMs })
        assertEquals(listOf(0L, 3_000L), aligned.cueLogs.map { it.timestampMs })
        // Defensive edge case on RecordedLandmarkFrame too: never empties a tiny stream.
        val tinyRec = listOf(summary.recordedFrames.first())
        val clampedRec = RecordingClockAligner.alignRecordedFrames(tinyRec, firstMs + 5_000L)
        assertEquals(1, clampedRec.size)
        assertEquals(0L, clampedRec.single().rawFrame.timestampMs)
        assertEquals(0L, clampedRec.single().smoothedFrame.timestampMs)
        assertEquals(summary, RecordingClockAligner.alignLiveSummary(summary, 0L))
        assertEquals(cues, RecordingClockAligner.alignCueLogs(cues, 0L))
    }

    @Test
    fun `CAM-5 fallback clock path when presentationNs is unavailable still measures wall offset`() {
        val clock = RecordingStartClock()
        clock.armForRecordingStart()
        val (f0, ts0) = clock.nextFrameTimestamp(
            presentationNs = 0L,
            wallNowNs = msToNs(50_000),
            fallbackClockMs = 1_234L
        )
        assertEquals(0, f0)
        assertEquals(1_234L, ts0)
        clock.onVideoEncoderStart(msToNs(50_190))
        assertEquals(190L, clock.measuredVideoStartOffsetMs())
        // Ignored invalid status (zero duration / wall <= duration) leaves Start origin intact.
        clock.onVideoEncoderStatus(wallNowNs = msToNs(50_200), recordedDurationNanos = 0L)
        clock.onVideoEncoderStatus(wallNowNs = msToNs(10), recordedDurationNanos = msToNs(20))
        assertEquals(190L, clock.measuredVideoStartOffsetMs())
    }

    @Test
    fun `SEG-1 TRK-6 Dec 17 9 38 PM squat and 9 27 PM RDL stale pre-Start frame reproducer`() {
        // 1. Squat with a leaked pre-Start frame at 35 000 ms poisons start-posture hold & rep counting unless dropped.
        val squatFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, setupHoldSec = 1.4, interRepPauseSec = 0.8)
        )
        val staleSquatPreStart = squatFrames.first().copy(frameIndex = 0, timestampMs = 35_000L)
        val clock = RecordingStartClock()
        clock.nextFrameTimestamp(msToNs(100_000), msToNs(100_010), 0L) // pre-Start frameIndex 0
        val barrier = clock.armForRecordingStart()
        assertEquals(1, barrier)

        val unguardedSquatSession = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            requireGreenFramingForAutoArm = false
        )
        val guardedSquatSession = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            requireGreenFramingForAutoArm = false
        )
        val rawStream = listOf(staleSquatPreStart) + squatFrames.mapIndexed { i, f -> f.copy(frameIndex = barrier + i) }
        var countedUnguarded = 0
        var countedWithBarrier = 0
        for (pf in rawStream) {
            countedUnguarded = unguardedSquatSession.processFrame(pf).stateSnapshot.repCount
            if (!clock.shouldEmitLiveResult(pf.frameIndex, isVideoRecording = false)) continue
            countedWithBarrier = guardedSquatSession.processFrame(pf).stateSnapshot.repCount
        }
        assertTrue("without barrier, stale 35s frame breaks live squat counting", countedUnguarded < 3)
        assertEquals("barrier drops 35s stale pre-Start frame so all 3 squat reps count live", 3, countedWithBarrier)

        // 2. Half-out-of-frame RDL (Dec 17 9:27 PM): stale pre-Start frame at 42 000 ms pins firstFrameMs = 42 000 ms,
        // silencing the TRK-7 start-not-found notice for the entire set; the barrier drops it so TRK-7 fires on time.
        val rdlSample = SyntheticLiftGenerator.generateRdlFromTop(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, variant = LiftVariant.STRAIGHT_LEG, repCount = 1)
        ).first()
        val staleRdl = rdlSample.copy(frameIndex = 0, timestampMs = 42_000L)
        val outOfFrameStream = (0 until 360).map { i ->
            rdlSample.copy(
                frameIndex = 1 + i,
                timestampMs = i * 33L,
                numPosesDetected = 0
            )
        }
        val rdlClock = RecordingStartClock()
        rdlClock.nextFrameTimestamp(msToNs(200_000), msToNs(200_010), 0L)
        val rdlBarrier = rdlClock.armForRecordingStart()
        val unguardedRdl = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.STRAIGHT_LEG,
            requireGreenFramingForAutoArm = false
        )
        val guardedRdl = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.STRAIGHT_LEG,
            requireGreenFramingForAutoArm = false
        )
        var unguardedNotice: String? = null
        var guardedNotice: String? = null
        for (pf in listOf(staleRdl) + outOfFrameStream.mapIndexed { i, f -> f.copy(frameIndex = rdlBarrier + i) }) {
            unguardedRdl.processFrame(pf).notice?.let { if (it.eventId == LiveNotices.START_NOT_FOUND_EVENT) unguardedNotice = it.text }
            if (!rdlClock.shouldEmitLiveResult(pf.frameIndex, isVideoRecording = false)) continue
            guardedRdl.processFrame(pf).notice?.let { if (it.eventId == LiveNotices.START_NOT_FOUND_EVENT) guardedNotice = it.text }
        }
        val guardedSummary = guardedRdl.triggerManualEndSet(outOfFrameStream.last().timestampMs)
        assertEquals(
            "guarded RDL starts at t = 0 ms with no 42 s stale frame",
            0L,
            guardedSummary.recordedFrames.first().rawFrame.timestampMs
        )
        assertEquals(
            "unguarded RDL had firstFrameMs poisoned at 42 s so TRK-7 never fired",
            null,
            unguardedNotice
        )
        assertTrue(
            "guarded RDL delivers the TRK-7 start-not-found notice",
            guardedNotice != null
        )
    }
}
