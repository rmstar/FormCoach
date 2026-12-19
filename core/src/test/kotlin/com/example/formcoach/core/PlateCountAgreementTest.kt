package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateCountAgreement
import com.example.formcoach.core.gemini.PlateCountVerdict
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.gemini.SetTrustCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PLT-21 (M_CNT1): the plate's rep count needs a second counter.
 */
class PlateCountAgreementTest {

    @Test
    fun `PLT-16 pre-review tracking defaults on and round trips through the plate settings`() {
        val key = "pltTrackBeforeDebrief"
        val defaults = ThresholdConfig.DEFAULTS
        assertTrue(defaults.trackPlateBeforeDebrief)
        assertEquals(1.0, defaults.toMap().getValue(key), 0.0)
        assertEquals("Plate Tracking", ThresholdConfig.DESCRIPTORS.single { it.key == key }.section)
        assertTrue(defaults.withOverride(key, 0.5).trackPlateBeforeDebrief)
        assertFalse(defaults.withOverride(key, 0.49).trackPlateBeforeDebrief)
        val saved = defaults.withOverride(key, 0.0).toMap()
        assertFalse(ThresholdConfig.fromMap(saved).trackPlateBeforeDebrief)
        assertTrue(ThresholdConfig.fromMap(saved - key).trackPlateBeforeDebrief)
    }

    private fun decide(plate: Int, body: Int, ai: Int?, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS) =
        PlateCountAgreement.decide(plateRepCount = plate, bodyRepCount = body, aiObservedRepCount = ai, thresholds = thresholds)

    @Test
    fun `PLT-21 the plate's reps are taken when body tracking or the AI review counted the same`() {
        // all three agree
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 6, body = 6, ai = 6))
        // the body agrees, the AI does not
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 4, ai = 3))
        // the AI agrees, the body does not (Nov 30 9:18 PM squat: body tracking 3, plate and AI 4, 4 done)
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 3, ai = 4))
        // the body agrees and there is no review
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 5, body = 5, ai = null))
        // the AI agrees and body tracking measured nothing (the side-view squats of Dec 17)
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 6, body = 0, ai = 6))
    }

    @Test
    fun `PLT-21 a plate count that stands alone is not taken when body tracking and the AI review agree`() {
        // Dec 17 9:32 PM deadlift: the tracker lost a black plate and counted 4; 6 were done
        assertEquals(PlateCountVerdict.KEEP_BODY_REPS, decide(plate = 4, body = 6, ai = 6))
        // Dec 17 9:42 PM squat from behind: the tracker followed an edge-on sliver and counted 5; 6 were done
        assertEquals(PlateCountVerdict.KEEP_BODY_REPS, decide(plate = 5, body = 6, ai = 6))
        // Dec 13 10:45 PM press: the far plate was boxed and 2 were counted; 3 were done
        assertEquals(PlateCountVerdict.KEEP_BODY_REPS, decide(plate = 2, body = 3, ai = 3))
        // the plate counting more than the other two is no different
        assertEquals(PlateCountVerdict.KEEP_BODY_REPS, decide(plate = 7, body = 6, ai = 6))
        assertEquals(PlateCountVerdict.KEEP_BODY_REPS, decide(plate = 2, body = 1, ai = 1))
    }

    @Test
    fun `PLT-21 without two agreeing counters against it the plate's reps are taken as before`() {
        // no AI review: nothing to hold the body's count against
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 6, ai = null))
        // body tracking measured no reps (nothing found, or a count only): there are no body reps to keep
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 0, ai = 6))
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 0, ai = 0))
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 0, ai = null))
        // all three differ: nobody has a second counter (Dec 12 8:59 PM squat as first measured: body 2, AI 3,
        // plate 4, and the plate was right)
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 2, ai = 3))
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 5, body = 6, ai = 7))
    }

    @Test
    fun `PLT-21 the rule is a named switch, on by default, listed with the plate settings`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(1.0, defaults.pltCountNeedsSecondCounter, 1e-9)
        assertTrue(defaults.plateCountNeedsSecondCounter)
        assertEquals(1.0, defaults.toMap().getValue("pltCountNeedsSecondCounter"), 1e-9)
        val descriptor = ThresholdConfig.DESCRIPTORS.single { it.key == "pltCountNeedsSecondCounter" }
        assertEquals("Plate Tracking", descriptor.section)
        assertEquals(0.0, descriptor.minValue, 1e-9)

        // on from 0.5; one step of 0.5 down leaves it on, two switch it off
        assertTrue(defaults.withOverride("pltCountNeedsSecondCounter", 0.5).plateCountNeedsSecondCounter)
        val off = defaults.withOverride("pltCountNeedsSecondCounter", 0.0)
        assertFalse(off.plateCountNeedsSecondCounter)
        assertFalse(defaults.withOverride("pltCountNeedsSecondCounter", 0.49).plateCountNeedsSecondCounter)
        // kept through a save and a load
        assertFalse(ThresholdConfig.fromMap(off.toMap()).plateCountNeedsSecondCounter)
        assertTrue(ThresholdConfig.fromMap(defaults.toMap()).plateCountNeedsSecondCounter)

        // switched off, the plate's count wins whenever the plate was followed, as before M_CNT1
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 4, body = 6, ai = 6, thresholds = off))
        assertEquals(PlateCountVerdict.USE_PLATE, decide(plate = 5, body = 6, ai = 6, thresholds = off))
        // and the switch changes nothing else
        assertEquals(defaults.toMap() - "pltCountNeedsSecondCounter", off.toMap() - "pltCountNeedsSecondCounter")
    }

    @Test
    fun `PLT-21 the lifter is told in plain words`() {
        assertEquals(
            "Plate tracking counted a different number of reps than body tracking and the AI review, which agree. " +
                "The reps and speeds shown are from body tracking.",
            PlateCountAgreement.SET_NOTE
        )
        assertEquals(
            "The plate was followed, but it counted 5 reps. Body tracking and the AI review both counted 6, " +
                "so the set keeps its 6 reps. If the wrong plate was picked, tap Pick Plate Manually.",
            PlateCountAgreement.remeasureMessage(plateRepCount = 5, agreedRepCount = 6, setNowShowsBodyReps = false)
        )
        assertEquals(
            "The plate was followed, but it counted 4 reps. Body tracking and the AI review both counted 6, " +
                "so the set now shows 6 reps from body tracking. If the wrong plate was picked, tap Pick Plate Manually.",
            PlateCountAgreement.remeasureMessage(plateRepCount = 4, agreedRepCount = 6, setNowShowsBodyReps = true)
        )
        assertEquals(
            "The plate was followed, but it counted 2 reps. Body tracking and the AI review both counted 1, " +
                "so the set keeps its 1 rep. If the wrong plate was picked, tap Pick Plate Manually.",
            PlateCountAgreement.remeasureMessage(plateRepCount = 2, agreedRepCount = 1, setNowShowsBodyReps = false)
        )
        assertTrue(PlateCountAgreement.remeasureMessage(1, 3, true).startsWith("The plate was followed, but it counted 1 rep. "))
    }

    private fun verdict(
        kept: Int,
        plateTracked: Boolean = false,
        stoodAlone: Boolean = false,
        aiLift: LiftType? = LiftType.BACK_SQUAT,
        measured: Int = kept,
        aiCount: Int? = kept
    ) = SetTrustCheck.evaluate(
        selectedLift = LiftType.BACK_SQUAT,
        measuredRepCount = measured,
        keptMeasuredRepCount = kept,
        lifterLost = false,
        lifterSeen = true,
        aiReviewed = true,
        aiObservedRepCount = aiCount,
        aiDetectedLift = aiLift,
        plateTracked = plateTracked,
        plateCountStoodAlone = stoodAlone
    )

    @Test
    fun `PLT-21 a set that kept the body's reps is measured, and says why the plate was left aside`() {
        val kept = verdict(kept = 6, stoodAlone = true)
        assertEquals(SetAnalysisSource.MEASURED, kept.source)
        assertEquals(SetAnalysisReason.PLATE_COUNT_DIFFERS, kept.reason)
        assertTrue(kept.measuredOnDevice)

        // without it the set is measured as before
        val plain = verdict(kept = 6)
        assertEquals(SetAnalysisSource.MEASURED, plain.source)
        assertEquals(SetAnalysisReason.NONE, plain.reason)

        // a plate measurement that was taken is a plate-measured set, whatever an earlier attempt said
        val plate = verdict(kept = 6, plateTracked = true, stoodAlone = true)
        assertEquals(SetAnalysisSource.PLATE_TRACKED, plate.source)
        assertEquals(SetAnalysisReason.NONE, plate.reason)

        // with no measured reps left there is nothing the plate could have been left aside for
        val nothingKept = verdict(kept = 0, stoodAlone = true, measured = 0, aiCount = 6)
        assertEquals(SetAnalysisReason.NO_REPS_FOUND, nothingKept.reason)
        assertEquals(SetAnalysisSource.AI_ESTIMATE, nothingKept.source)

        // a different lift seen by the AI review comes first, as before
        val otherLift = verdict(kept = 6, stoodAlone = true, aiLift = LiftType.DEADLIFT)
        assertEquals(SetAnalysisReason.DIFFERENT_LIFT, otherLift.reason)
        assertEquals(SetAnalysisSource.NOT_ANALYZED, otherLift.source)
    }
}
