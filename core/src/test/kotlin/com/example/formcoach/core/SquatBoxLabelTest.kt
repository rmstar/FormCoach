package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.SavedSetEval
import com.example.formcoach.core.eval.SavedSetGroundTruth
import com.example.formcoach.core.live.LiveCheckNotes
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatClassificationResult
import com.example.formcoach.core.state.SquatVariantClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SQV-1..3 (owner report: two heavy single squats labelled box squats) and FRG-10 (the live-check note is a fact
 * shown on its own line).
 */
class SquatBoxLabelTest {

    /** A squat set with a pause at the bottom on every rep, as the generator makes box squats. */
    private fun pausedSquat(reps: Int): Pair<Int, SquatClassificationResult> {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.BOX_BARBELL, repCount = reps)
        )
        val loc = SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT)
        val completed = loc.stateMachineSnapshot.completedReps
        val result = SquatVariantClassifier.classify(
            loc.smoothedFrames,
            completed,
            loc.nearSide,
            loc.scalePxPerCm,
            thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
        )
        return completed.count { it.counted && !it.isFailedRep } to result
    }

    @Test
    fun `SQV-1 one paused rep is not labelled a box squat`() {
        val (reps, result) = pausedSquat(reps = 1)
        assertEquals(1, reps)
        assertTrue("the rep did pause at the bottom", (result.medianBottomDwellSec ?: 0.0) >= ThresholdConfig.DEFAULTS.sqBoxMinBottomDwellSec)
        assertFalse("a single paused rep is not evidence of a box", result.isBoxSquatDetected)
        assertEquals(LiftVariant.HIGH_BAR, result.detectedVariant)
        assertNull(result.estimatedBoxDepthBelowKneeCm)
    }

    @Test
    fun `SQV-1 several reps pausing at the same depth are still a box squat`() {
        for (count in listOf(2, 3, 5)) {
            val (reps, result) = pausedSquat(reps = count)
            assertEquals(count, reps)
            assertTrue("$count reps", result.isBoxSquatDetected)
            assertEquals(LiftVariant.BOX_BARBELL, result.detectedVariant)
        }
    }

    @Test
    fun `SQV-1 the minimum number of reps is a named threshold`() {
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(2.0, map["sqBoxMinRepsForKinematicBox"]!!, 1e-9)
        assertEquals(3.0, ThresholdConfig.fromMap(map + ("sqBoxMinRepsForKinematicBox" to 3.0)).sqBoxMinRepsForKinematicBox, 1e-9)
    }

    @Test
    fun `SQV-2 a stored box label survives a re-check only when the lifter picked it or the AI review saw a box`() {
        fun recheck(v: LiftVariant, picked: Boolean, aiBox: Boolean) =
            SquatVariantClassifier.fallbackForRecheck(v, userSelected = picked, aiSawBox = aiBox)
        // The phone's own guess, not seen by the AI: dropped.
        assertEquals(LiftVariant.HIGH_BAR, recheck(LiftVariant.BOX_BARBELL, picked = false, aiBox = false))
        assertEquals(LiftVariant.HIGH_BAR, recheck(LiftVariant.BOX_SSB, picked = false, aiBox = false))
        // Seen by the AI: the box stays (the safety bar is re-confirmed separately, as before).
        assertEquals(LiftVariant.BOX_BARBELL, recheck(LiftVariant.BOX_BARBELL, picked = false, aiBox = true))
        assertEquals(LiftVariant.BOX_BARBELL, recheck(LiftVariant.BOX_SSB, picked = false, aiBox = true))
        // The lifter's pick is never touched.
        assertEquals(LiftVariant.BOX_SSB, recheck(LiftVariant.BOX_SSB, picked = true, aiBox = false))
        assertEquals(LiftVariant.BOX_BARBELL, recheck(LiftVariant.BOX_BARBELL, picked = true, aiBox = false))
        // An AI-seen box does not turn a free squat into a box squat here; that is the reconciler's job.
        assertEquals(LiftVariant.HIGH_BAR, recheck(LiftVariant.HIGH_BAR, picked = false, aiBox = true))
        assertEquals(LiftVariant.HIGH_BAR, recheck(LiftVariant.SSB, picked = false, aiBox = true))
    }

    @Test
    fun `SQV-3 the eval flags a non-box squat the phone labels a box and gates on it`() {
        val single = SyntheticLiftGenerator.generateStreamFile(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.BOX_BARBELL, repCount = 1)
        )
        val row = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(37L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, performedReps = 1, confirmedByLifter = true),
            single
        )
        assertEquals("a paused single squat is not labelled a box squat", false, row.falseBoxLabel)

        val threeOnBox = SyntheticLiftGenerator.generateStreamFile(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.BOX_BARBELL, repCount = 3)
        )
        // The same landmarks, with the lifter saying it was not a box squat: when the opt-in phone box
        // detector is enabled, the eval calls it a false box label (default off produces zero false boxes).
        val wrong = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(39L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, performedReps = 3, confirmedByLifter = true),
            threeOnBox,
            thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
        )
        assertEquals(true, wrong.falseBoxLabel)
        val defaultSafe = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(39L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, performedReps = 3, confirmedByLifter = true),
            threeOnBox
        )
        assertEquals(false, defaultSafe.falseBoxLabel)
        val realBox = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(44L, LiftType.BACK_SQUAT, LiftVariant.BOX_BARBELL, performedReps = 3, confirmedByLifter = true),
            threeOnBox
        )
        assertEquals(false, realBox.falseBoxLabel)
        val unknown = SavedSetEval.evaluateSet(SavedSetGroundTruth(40L, LiftType.BACK_SQUAT, performedReps = 3), threeOnBox)
        assertNull(unknown.falseBoxLabel)
        val deadlift = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(41L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, performedReps = 3),
            SyntheticLiftGenerator.generateStreamFile(SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3))
        )
        assertNull(deadlift.falseBoxLabel)

        val baseline = SavedSetEval.baselineOf("v3", listOf(row, realBox))
        assertEquals(mapOf("37" to true, "44" to true), baseline.noFalseBoxLabel)
        assertTrue(SavedSetEval.regressions(baseline, listOf(row, realBox)).isEmpty())
        val regressed = SavedSetEval.regressions(baseline, listOf(row.copy(falseBoxLabel = true), realBox))
        assertEquals(1, regressed.size)
        assertTrue(regressed.single(), regressed.single().contains("set 37: now labelled a box squat"))
        assertTrue(SavedSetEval.formatTable(listOf(wrong, realBox)).contains("1 of 2 sets wrongly labelled a box squat [set 39]"))
        // Older baselines without the field still load.
        assertTrue(SavedSetEval.parseBaseline("""{"datasetVersion":"v3","verdicts":{}}""").noFalseBoxLabel.isEmpty())
    }

    @Test
    fun `FRG-10 live-check notes are facts, fit the stored length and are recognised in stored camera feedback`() {
        for (note in LiveCheckNotes.ALL) {
            assertTrue(note, note.length <= LiveCheckNotes.STORED_MAX_CHARS)
            assertEquals(note, LiveCheckNotes.matching(note))
            assertEquals(note, LiveCheckNotes.matching("  $note "))
            assertFalse("no camera-angle advice: $note", Regex("""\d+\s*°|degree|move the camera""", RegexOption.IGNORE_CASE).containsMatchIn(note))
        }
        assertNull(LiveCheckNotes.matching(null))
        assertNull(LiveCheckNotes.matching(""))
        assertNull(LiveCheckNotes.matching("The plates hide your elbows for most of the set."))
    }
}
