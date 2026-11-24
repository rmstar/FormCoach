package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OPS-1 (owner report 2026-11-22: two overhead press sets of 8 with the legs dropping in and out of tracking
 * were logged with no reps): the press starts from an upright torso with the bar at the shoulders; the legs
 * are not needed.
 */
class OverheadPressStartTest {

    private val legs = setOf(
        LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE,
        LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX
    ).map { it.index }.toSet()

    private fun pressSet(reps: Int): List<PoseFrame> =
        SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = reps))

    private fun PoseFrame.withLegs(change: (Int, com.example.formcoach.core.pose.Landmark2D) -> com.example.formcoach.core.pose.Landmark2D): PoseFrame =
        copy(
            imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i in legs) change(i, lm) else lm },
            worldLandmarks = worldLandmarks.mapIndexed { i, lm -> if (i in legs) lm.copy(visibility = 0.0) else lm }
        )

    /** Reps the set shows: measured ones, or the count alone when the lifter's size could not be judged (OPS-5). */
    private fun countedReps(frames: List<PoseFrame>): Int {
        val loc = SetLocalizer.localizeAndSegment(frames, LiftType.OVERHEAD_PRESS)
        return loc.countOnlyReps?.repCount
            ?: loc.stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep }
    }

    @Test
    fun `OPS-1 a press set is counted with the legs fully visible`() {
        assertEquals(8, countedReps(pressSet(8)))
    }

    @Test
    fun `OPS-1 a press set is counted when the legs are hidden for the whole set`() {
        val hidden = pressSet(8).map { f -> f.withLegs { _, lm -> lm.copy(visibility = 0.0) } }
        assertEquals(8, countedReps(hidden))
        // OPS-5: never seen head to foot, the lifter's size cannot be judged, so the eight reps are a count only.
        val loc = SetLocalizer.localizeAndSegment(hidden, LiftType.OVERHEAD_PRESS)
        assertEquals(true, loc.countOnlyReps?.sizeNotJudged)
    }

    @Test
    fun `OPS-1 a press set is counted when the legs drop in and out and are misplaced when seen`() {
        // As on the owner's sets: the legs are tracked in some frames, lost in others, and where tracked the
        // knees are put somewhere that makes the leg look sharply bent.
        val flicker = pressSet(8).mapIndexed { n, f ->
            when (n % 3) {
                0 -> f.withLegs { _, lm -> lm.copy(visibility = 0.0) }
                1 -> f.withLegs { i, lm ->
                    if (i == LandmarkIndex.LEFT_KNEE.index || i == LandmarkIndex.RIGHT_KNEE.index) lm.copy(x = (lm.x + 0.12).coerceAtMost(0.98)) else lm
                }
                else -> f
            }
        }
        assertEquals(8, countedReps(flicker))
    }

    @Test
    fun `OPS-1 standing with the bar at the shoulders and never pressing counts no rep`() {
        val start = pressSet(1).first { it.numPosesDetected >= 1 }
        val standing = List(150) { i -> start.copy(frameIndex = i, timestampMs = i * 33L) }
            .map { f -> f.withLegs { _, lm -> lm.copy(visibility = 0.0) } }
        val snap = SetLocalizer.localizeAndSegment(standing, LiftType.OVERHEAD_PRESS).stateMachineSnapshot
        assertEquals(0, snap.repCount)
        assertEquals(0, snap.failedRepCount)
    }

    @Test
    fun `OPS-1 the start position needs an upright torso and the bar at the shoulders`() {
        val start = pressSet(1).first { it.numPosesDetected >= 1 }
        val sm = LiftStateMachine(LiftType.OVERHEAD_PRESS)
        assertTrue(sm.isLiftStartPosture(start))
        assertTrue("legs hidden", sm.isLiftStartPosture(start.withLegs { _, lm -> lm.copy(visibility = 0.0) }))

        // Hips far to the side of the shoulders (bent over or lying): not a press start position.
        val shifted = start.copy(
            imageLandmarks = start.imageLandmarks.mapIndexed { i, lm ->
                if (i == LandmarkIndex.LEFT_HIP.index || i == LandmarkIndex.RIGHT_HIP.index) lm.copy(x = (lm.x + 0.30).coerceAtMost(0.98)) else lm
            }
        )
        assertFalse(sm.isLiftStartPosture(shifted))

        // Hands hanging at the hips: the bar is not at the shoulders.
        val hipY = start.imageLandmark(LandmarkIndex.LEFT_HIP).y
        val handsDown = start.copy(
            imageLandmarks = start.imageLandmarks.mapIndexed { i, lm ->
                if (i in setOf(LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index, LandmarkIndex.LEFT_INDEX.index, LandmarkIndex.RIGHT_INDEX.index)) lm.copy(y = hipY) else lm
            }
        )
        assertFalse(sm.isLiftStartPosture(handsDown))

        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(0.6, map["opStartMaxTorsoLeanRatio"]!!, 1e-9)
        assertEquals(0.3, ThresholdConfig.fromMap(map + ("opStartMaxTorsoLeanRatio" to 0.3)).opStartMaxTorsoLeanRatio, 1e-9)
    }
}
