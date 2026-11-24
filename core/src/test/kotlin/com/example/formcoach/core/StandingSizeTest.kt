package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.gemini.SetTrustCheck
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.StandingSize
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OPS-5 (owner decision 2026-11-23, option A): when the lifter's size in the picture cannot be judged on an
 * overhead press set, the reps are shown as counted and nothing is measured, rather than showing speeds and
 * distances that are off by an unknown factor.
 */
class StandingSizeTest {

    private val arms = setOf(
        LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER, LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW,
        LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST, LandmarkIndex.LEFT_INDEX, LandmarkIndex.RIGHT_INDEX,
        LandmarkIndex.LEFT_PINKY, LandmarkIndex.RIGHT_PINKY, LandmarkIndex.LEFT_THUMB, LandmarkIndex.RIGHT_THUMB
    ).map { it.index }.toSet()

    private fun pressSet(reps: Int = 5): List<PoseFrame> =
        SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = reps))

    /** The tracker drawing the body too small: everything but the arms pulled toward the shoulders. */
    private fun PoseFrame.withBodyDrawnSmaller(factor: Double = 0.7): PoseFrame {
        val ls = imageLandmark(LandmarkIndex.LEFT_SHOULDER)
        val rs = imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
        val cx = (ls.x + rs.x) / 2.0
        val cy = (ls.y + rs.y) / 2.0
        return copy(
            imageLandmarks = imageLandmarks.mapIndexed { i, lm ->
                if (i in arms) lm else lm.copy(x = cx + (lm.x - cx) * factor, y = cy + (lm.y - cy) * factor)
            }
        )
    }

    /** As on the owner's set: the body is drawn too small in about half of the recording, in stretches. */
    private fun List<PoseFrame>.withUnsteadySize(): List<PoseFrame> =
        mapIndexed { i, f -> if ((i / 30) % 2 == 0) f.withBodyDrawnSmaller() else f }

    private fun PoseFrame.withoutLegs(): PoseFrame = copy(
        imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i >= LandmarkIndex.LEFT_KNEE.index) lm.copy(visibility = 0.0) else lm }
    )

    @Test
    fun steadyStandingHeight_sizeCanBeJudged() {
        val frames = pressSet()
        val s = StandingSize.steadiness(frames)
        assertTrue("standing frames ${s.standingFrames}", s.standingFrames >= 30)
        assertTrue("steady share ${s.fractionNearMedian}", s.fractionNearMedian > 0.9)
        assertTrue(StandingSize.canBeJudged(frames))
    }

    @Test
    fun bodyDrawnTooSmallInHalfTheRecording_sizeCannotBeJudged() {
        val frames = pressSet().withUnsteadySize()
        val s = StandingSize.steadiness(frames)
        assertTrue("steady share ${s.fractionNearMedian}", s.fractionNearMedian < ThresholdConfig.DEFAULTS.opSizeSteadyMinFraction)
        assertFalse(StandingSize.canBeJudged(frames))
    }

    @Test
    fun lifterNeverSeenHeadToFoot_sizeCannotBeJudged() {
        val frames = pressSet().map { it.withoutLegs() }
        assertEquals(0, StandingSize.steadiness(frames).standingFrames)
        assertFalse(StandingSize.canBeJudged(frames))
        assertFalse(StandingSize.canBeJudged(emptyList()))
    }

    @Test
    fun pressSetWithSteadySize_isMeasured() {
        val loc = SetLocalizer.localizeAndSegment(pressSet(), LiftType.OVERHEAD_PRESS)
        assertNull(loc.countOnlyReps)
        assertEquals(5, loc.stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep })
    }

    @Test
    fun pressSetWhoseSizeCannotBeJudged_keepsTheCountAndMeasuresNothing() {
        val loc = SetLocalizer.localizeAndSegment(pressSet().withUnsteadySize(), LiftType.OVERHEAD_PRESS)
        val estimate = loc.countOnlyReps
        assertNotNull("the set is a count only", estimate)
        assertTrue(estimate!!.sizeNotJudged)
        assertEquals(5, estimate.repCount)
        assertEquals(5, estimate.reps.size)
        assertNull("the lifter was not lost; the reason is the size", estimate.lostTrackingFraction)
        assertTrue("no measured rep goes downstream", loc.stateMachineSnapshot.completedReps.isEmpty())
        assertEquals(0, loc.stateMachineSnapshot.repCount)
    }

    @Test
    fun otherLifts_areNotTurnedIntoCountOnlyByThisRule() {
        val squat = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3))
        val loc = SetLocalizer.localizeAndSegment(squat, LiftType.BACK_SQUAT)
        assertFalse(loc.countOnlyReps?.sizeNotJudged == true)
        assertEquals(3, loc.stateMachineSnapshot.repCount)
    }

    @Test
    fun trustCheck_namesTheSizeAsTheReason() {
        fun verdict(aiReviewed: Boolean, aiCount: Int?) = SetTrustCheck.evaluate(
            selectedLift = LiftType.OVERHEAD_PRESS,
            measuredRepCount = 0,
            keptMeasuredRepCount = 0,
            lifterLost = true,
            lifterSeen = true,
            aiReviewed = aiReviewed,
            aiObservedRepCount = aiCount,
            aiDetectedLift = null,
            sizeUnknown = true
        )
        assertEquals(SetAnalysisReason.SIZE_UNKNOWN, verdict(aiReviewed = false, aiCount = null).reason)
        assertEquals(SetAnalysisSource.NOT_ANALYZED, verdict(aiReviewed = false, aiCount = null).source)
        assertEquals(SetAnalysisReason.SIZE_UNKNOWN, verdict(aiReviewed = true, aiCount = 8).reason)
        assertEquals(SetAnalysisSource.AI_ESTIMATE, verdict(aiReviewed = true, aiCount = 8).source)
    }

    @Test
    fun theLinesOfTheCheck_areNamedThresholds() {
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(0.10, map["opSizeSteadyTolerance"]!!, 1e-9)
        assertEquals(0.6, map["opSizeSteadyMinFraction"]!!, 1e-9)
        assertEquals(30.0, map["opSizeMinStandingFrames"]!!, 1e-9)
        val lenient = ThresholdConfig.fromMap(map + ("opSizeSteadyMinFraction" to 0.2))
        assertTrue(StandingSize.canBeJudged(pressSet().withUnsteadySize(), lenient))
    }
}
