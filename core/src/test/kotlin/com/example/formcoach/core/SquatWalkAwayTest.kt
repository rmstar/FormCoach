package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Test

class SquatWalkAwayTest {
    private val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2,
        interRepPauseSec = 6.5, eccentricSec = 1.5, concentricSec = 1.5)
    private val clean = SyntheticLiftGenerator.generateRawFrames(spec)
    private val defaults = ThresholdConfig.DEFAULTS
    private fun localize(frames: List<PoseFrame>, th: ThresholdConfig) = SetLocalizer.localizeAndSegment(
        frames, spec.liftType, overrideScalePxPerCm = spec.scalePxPerCm, thresholds = th
    ).stateMachineSnapshot
    private val last = localize(clean, defaults).completedReps.last().phaseTimestamps

    // Keep the synthetic rise and flexion intact: without walk-off evidence this is a counted squat.
    private fun move(distanceCm: Double, planted: Boolean = false, hide: Boolean = false,
                     stillHips: Boolean = false, opposing: Boolean = false, brief: Boolean = false) = clean.map { f ->
        val elapsed = f.timestampMs - (if (brief) last.lockoutMs - 80L else last.concentricStartMs)
        val shift = distanceCm * spec.scalePxPerCm / f.frameWidthPx *
            (elapsed / (if (brief) 30.0 else 650.0)).coerceIn(0.0, 1.0)
        f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, point ->
            when {
                i == LandmarkIndex.RIGHT_ANKLE.index && planted -> point
                i == LandmarkIndex.LEFT_ANKLE.index && hide && elapsed > 0 ->
                    point.copy(x = point.x + shift, visibility = 0.0) // The missing joint may still have plausible coordinates.
                i == LandmarkIndex.LEFT_HIP.index || i == LandmarkIndex.RIGHT_HIP.index ->
                    point.copy(x = point.x + when { stillHips -> 0.0; opposing -> -shift; else -> shift })
                else -> point.copy(x = point.x + shift)
            }
        })
    }

    private fun verify(expected: Int, frames: List<PoseFrame>, th: ThresholdConfig = defaults) {
        val offline = localize(frames, th)
        assertEquals("offline", expected, offline.repCount)
        assertEquals(0, offline.failedRepCount)
        val session = LiveCoachingSession(liftType = spec.liftType, countRepsAloud = true,
            initialScalePxPerCm = spec.scalePxPerCm, requireGreenFramingForAutoArm = false, thresholds = th)
        val speech = frames.flatMap { session.processFrame(it).utterancesToSpeak }
            .filter { it.eventOrFaultId == "REP_COUNT" }.map { it.text }
        val live = session.triggerManualEndSet(frames.last().timestampMs).stateSnapshot
        assertEquals("live", expected, live.repCount)
        assertEquals(0, live.failedRepCount)
        assertEquals((1..expected).map { it.toString() }, speech)
    }

    @Test fun `SEG-4 walking away is not a second rep or a failed attempt in either direction`() {
        verify(1, move(55.0))
        verify(1, move(-55.0))
        verify(2, move(55.0), defaults.withOverride("segSquatWalkAwayCm", 0.0))
        verify(2, move(55.0), defaults.withOverride("segSquatWalkAwayHoldSec", 3.0))
        verify(2, move(55.0), defaults.withOverride("autoEndIdleSec", 20.0))
    }

    @Test fun `SEG-2 keep slow squats after resting and require both feet and hips to move together`() {
        verify(2, clean)
        verify(2, move(12.0))
        verify(2, move(55.0, planted = true))
        verify(2, move(55.0, stillHips = true))
        verify(2, move(55.0, hide = true))
        verify(2, move(55.0, opposing = true))
        verify(2, move(55.0, brief = true))
    }
}
