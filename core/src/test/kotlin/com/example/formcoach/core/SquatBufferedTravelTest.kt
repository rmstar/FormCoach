package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.bufferedSquatTopCm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SEG-2, SEG-6, SEG-7: count the start of a descent, not a tracking jump or a failed ascent. */
class SquatBufferedTravelTest {
    private val defaults = ThresholdConfig.DEFAULTS
    private val off = defaults.withOverride("segSquatRomLookbackMs", 0.0)
    private val lift = LiftType.BACK_SQUAT
    private val spec = SyntheticSetSpec(liftType = lift, repCount = 1, setupHoldSec = 2.0)

    @Test
    fun `limits round trip and the lookback can be switched off`() {
        val limits = mapOf("segSquatRomLookbackMs" to 250.0, "segSquatRomMaxGapMs" to 120.0,
            "segSquatRomMaxSpeedCmPerS" to 120.0, "segSquatRomMinLeadFrames" to 3.0)
        for ((key, value) in limits) {
            assertEquals(value, defaults.toMap().getValue(key), 0.0)
            assertEquals("Segmentation", ThresholdConfig.DESCRIPTORS.single { it.key == key }.section)
            val saved = defaults.withOverride(key, value / 2).toMap()
            assertEquals(value / 2, ThresholdConfig.fromMap(saved).toMap().getValue(key), 0.0)
            assertEquals(value, ThresholdConfig.fromMap(saved - key).toMap().getValue(key), 0.0)
        }
    }

    @Test
    fun `Dec 18 shape requires continuous evidence and ignores an isolated high sample`() {
        // Rounded shoulder heights relative to the bottom. The descent detector fired at t=200 ms.
        val lead = listOf(0L to 47.67, 33L to 46.96, 66L to 46.09, 100L to 44.96)
        fun top(samples: List<Pair<Long, Double>>, config: ThresholdConfig = defaults) =
            bufferedSquatTopCm(samples, 200L to 39.77, config)
        assertEquals(46.96, top(lead)!!, 0.001)
        assertNull(top(lead, off))
        assertEquals(46.09, top(lead.takeLast(3))!!, 0.001)
        assertNull(top(lead.takeLast(3), defaults.withOverride("segSquatRomMinLeadFrames", 4.0)))
        assertNull(top(lead.takeLast(2), defaults.withOverride("segSquatRomMinLeadFrames", 1.0)))
        assertEquals(46.96, top(lead, defaults.withOverride("segSquatRomLookbackMs", 200.0))!!, 0.001)
        assertEquals(46.96, top(lead, defaults.withOverride("segSquatRomMaxGapMs", 100.0))!!, 0.001)
        assertNull(top(lead, defaults.withOverride("segSquatRomLookbackMs", 120.0)))
        assertNull(top(lead, defaults.withOverride("segSquatRomMaxGapMs", 99.0)))
        assertNull(top(lead, defaults.withOverride("segSquatRomMaxSpeedCmPerS", 50.0)))
        assertNull(top(emptyList()))
        assertNull(top(lead.takeLast(2)))
        assertNull(top(lead.takeLast(2) + lead.last()))
        assertNull(top(lead.dropLast(1) + (100L to 49.0)))
        assertNull(top(lead.dropLast(1) + (100L to 38.0)))
        assertNull(top(lead.dropLast(1) + (100L to 81.0)))
        assertNull(top(lead.dropLast(1) + (100L to Double.NaN)))
        assertNull(top(lead.dropLast(1) + (100L to 46.09)))
    }

    private fun offline(frames: List<PoseFrame>, calibration: Double?, limits: ThresholdConfig) =
        SetLocalizer.localizeAndSegment(frames, lift, calibratedRomCm = calibration,
            overrideScalePxPerCm = spec.scalePxPerCm, thresholds = limits).stateMachineSnapshot

    private fun live(frames: List<PoseFrame>, calibration: Double, limits: ThresholdConfig): Pair<Int, Int> {
        val coach = LiveCoachingSession(liftType = lift, thresholds = limits, countRepsAloud = true,
            initialScalePxPerCm = spec.scalePxPerCm, requireGreenFramingForAutoArm = false,
            baseline = PersonalBaseline(lift, 0.0, 0.0, 0.0, calibration))
        var spoken = 0
        for (frame in frames) {
            spoken += coach.processFrame(frame, spec.fps.toDouble()).utterancesToSpeak.count { it.eventOrFaultId == "REP_COUNT" }
        }
        return coach.triggerManualEndSet(frames.last().timestampMs).stateSnapshot.repCount to spoken
    }

    @Test
    fun `delayed descent with lower finishing shoulders counts once live and offline at the unchanged cutoff`() {
        // A lower top on the return means the earlier descent is the only evidence of full travel.
        val clean = SyntheticLiftGenerator.generateRawFrames(spec)
        val times = offline(clean, null, off).completedReps.single().phaseTimestamps
        val frames = clean.map { frame ->
            val progress = ((frame.timestampMs - times.concentricStartMs) / 900.0).coerceIn(0.0, 1.0)
            frame.copy(imageLandmarks = frame.imageLandmarks.mapIndexed { index, lm ->
                if (index == LandmarkIndex.LEFT_SHOULDER.index || index == LandmarkIndex.RIGHT_SHOULDER.index) {
                    lm.copy(y = lm.y + progress * 9.0 * spec.scalePxPerCm / frame.frameHeightPx)
                } else lm
            })
        }
        val raw = offline(frames, null, off).completedReps.single()
        val required = raw.romCm + 1.0
        val calibration = required / defaults.minRomFraction
        val missed = offline(frames, calibration, off)
        assertEquals(0, missed.repCount)
        assertEquals(1, missed.failedRepCount)
        val result = offline(frames, calibration, defaults)
        assertEquals(1, result.repCount)
        assertEquals(0, result.failedRepCount)
        val recovered = result.completedReps.single()
        assertTrue(recovered.romCm >= required)
        assertEquals(raw.phaseTimestamps, recovered.phaseTimestamps)
        assertEquals(raw.meanConcentricVelocityMpS, recovered.meanConcentricVelocityMpS, 0.0)
        assertEquals(0 to 0, live(frames, calibration, off))
        assertEquals(1 to 1, live(frames, calibration, defaults))
        // A genuinely shorter movement cannot use a couple of setup pictures to skip the ROM gate.
        val tooShort = (recovered.romCm + 1.0) / defaults.minRomFraction
        assertEquals(0, offline(frames, tooShort, defaults).repCount)
        assertEquals(0 to 0, live(frames, tooShort, defaults))
    }

    @Test
    fun `ordinary reps failed ascents and incomplete descents do not change`() {
        val full = SyntheticLiftGenerator.generateRawFrames(spec.copy(repCount = 3))
        val failure = SyntheticLiftGenerator.generateRawFrames(spec.copy(repCount = 3, failedRepNumbers = setOf(2)))
        val bottom = offline(full, null, off).completedReps.last().phaseTimestamps.bottomMs!!
        val interrupted = full.takeWhile { it.timestampMs <= bottom }
        for (frames in listOf(full, failure, interrupted)) {
            assertEquals(offline(frames, null, off), offline(frames, null, defaults))
        }
        assertEquals(3, offline(full, null, defaults).repCount)
        assertEquals(1, offline(failure, null, defaults).failedRepCount)
        assertEquals(2, offline(interrupted, null, defaults).repCount)
    }
}
