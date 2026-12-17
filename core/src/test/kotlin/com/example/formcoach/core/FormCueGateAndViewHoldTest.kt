package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueArbiter
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.cues.LiveCueViewHolds
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.FormCueGate
import com.example.formcoach.core.live.FormCueGateResult
import com.example.formcoach.core.live.FormCuesOffCause
import com.example.formcoach.core.live.LiveCheckNotes
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackedPart
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckResult
import com.example.formcoach.core.pose.TrackingCheckVerdict
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.state.RepPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_LIVE1: the form-cue gate (FRM-9), the reasons it gives (TRK-6), the notice sentences (TRK-6, TRK-7) and the
 * cue held from a camera view (CUE-7), each on its own.
 */
class FormCueGateAndViewHoldTest {

    private val side = BodySide.LEFT

    private fun standing(liftType: LiftType, view: CameraViewAngle = CameraViewAngle.SIDE): PoseFrame =
        SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = liftType, repCount = 1, cameraViewAngle = view)).first()

    private fun gate(frame: PoseFrame, liftType: LiftType): FormCueGateResult =
        FormCueGate.evaluate(frame, FramingEvaluator.evaluate(frame, liftType, side), liftType, side)

    private fun PoseFrame.with(vararg changes: Pair<LandmarkIndex, (com.example.formcoach.core.pose.Landmark2D) -> com.example.formcoach.core.pose.Landmark2D>): PoseFrame {
        val byIndex = changes.associate { it.first.index to it.second }
        return copy(imageLandmarks = imageLandmarks.mapIndexed { i, lm -> byIndex[i]?.invoke(lm) ?: lm })
    }

    // ---- FormCueGate.evaluate ----

    @Test
    fun `FRM-9 the gate is open from the views a lift's checks can use and says which checks are skipped`() {
        val sideSquat = gate(standing(LiftType.BACK_SQUAT), LiftType.BACK_SQUAT)
        assertTrue(sideSquat.cuesOn)
        assertNull(sideSquat.debriefNote)
        assertNull(sideSquat.offCause)
        assertEquals(CameraViewAngle.SIDE, sideSquat.viewAngle)

        val frontSquat = gate(standing(LiftType.BACK_SQUAT, CameraViewAngle.FRONT_REAR), LiftType.BACK_SQUAT)
        assertTrue(frontSquat.cuesOn)
        // DPT-4: by default the phone does not measure squat depth, and the note does not name it
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR_DEPTH_NOT_MEASURED, frontSquat.debriefNote)
        assertEquals(CameraViewAngle.FRONT_REAR, frontSquat.viewAngle)

        val frontPress = gate(standing(LiftType.OVERHEAD_PRESS, CameraViewAngle.FRONT_REAR), LiftType.OVERHEAD_PRESS)
        assertTrue(frontPress.cuesOn)
        assertEquals(LiveCheckNotes.PRESS_FRONT_REAR, frontPress.debriefNote)

        val endOnBench = gate(standing(LiftType.BENCH_PRESS, CameraViewAngle.FRONT_REAR), LiftType.BENCH_PRESS)
        assertTrue(endOnBench.cuesOn)
        assertEquals(LiveCheckNotes.BENCH_HEAD_FOOT, endOnBench.debriefNote)

        for (view in listOf(CameraViewAngle.SIDE, CameraViewAngle.OBLIQUE)) {
            val bench = gate(standing(LiftType.BENCH_PRESS, view), LiftType.BENCH_PRESS)
            assertTrue("bench from $view", bench.cuesOn)
            assertNull(bench.debriefNote)
        }
    }

    @Test
    fun `FRM-9 TRK-6 a closed gate says why - the edge, a hidden part, or the view`() {
        val squat = standing(LiftType.BACK_SQUAT)

        // The same lifter seen from the front: a deadlift's checks cannot use that view, a squat's can
        val frontOn = standing(LiftType.BACK_SQUAT, CameraViewAngle.FRONT_REAR)
        val deadliftFromFront = gate(frontOn, LiftType.DEADLIFT)
        assertFalse(deadliftFromFront.cuesOn)
        assertEquals(FormCuesOffCause.VIEW, deadliftFromFront.offCause)
        assertEquals(LiveCheckNotes.SIDE_VIEW_CUES_OFF, deadliftFromFront.debriefNote)
        assertEquals(LiveNotices.DEADLIFT_NOT_FROM_SIDE, LiveNotices.countingOnly(LiftType.DEADLIFT, deadliftFromFront))

        // The near ankle inside the margin at the bottom edge
        val atEdge = gate(squat.with(LandmarkIndex.LEFT_ANKLE to { it.copy(y = 0.97) }), LiftType.BACK_SQUAT)
        assertFalse(atEdge.cuesOn)
        assertEquals(FormCuesOffCause.AT_EDGE, atEdge.offCause)
        assertEquals(LiveCheckNotes.NOT_IN_PICTURE, atEdge.debriefNote)
        assertTrue(atEdge.hiddenParts.isEmpty())
        assertEquals(LiveNotices.AT_EDGE, LiveNotices.countingOnly(LiftType.BACK_SQUAT, atEdge))

        // Outside the picture, and reported as hard to see as well: still the edge
        val outside = gate(squat.with(LandmarkIndex.LEFT_ANKLE to { it.copy(y = 1.04, visibility = 0.1) }), LiftType.BACK_SQUAT)
        assertEquals(FormCuesOffCause.AT_EDGE, outside.offCause)
        // Every side of the picture has the margin
        for (moved in listOf<(com.example.formcoach.core.pose.Landmark2D) -> com.example.formcoach.core.pose.Landmark2D>(
            { it.copy(y = 0.03) }, { it.copy(x = 0.03) }, { it.copy(x = 0.97) }
        )) {
            assertEquals(FormCuesOffCause.AT_EDGE, gate(squat.with(LandmarkIndex.NOSE to moved), LiftType.BACK_SQUAT).offCause)
        }

        // Inside the picture but hidden: the parts are named, in the order the form checks list them
        val hidden = gate(
            squat.with(LandmarkIndex.LEFT_KNEE to { it.copy(visibility = 0.2) }, LandmarkIndex.NOSE to { it.copy(visibility = 0.2) }),
            LiftType.BACK_SQUAT
        )
        assertFalse(hidden.cuesOn)
        assertEquals(FormCuesOffCause.PARTS_HIDDEN, hidden.offCause)
        assertEquals(listOf(TrackedPart.HEAD, TrackedPart.KNEES), hidden.hiddenParts)
        assertEquals(
            "Counting only. I can't see your head and knees. Something may be in the way.",
            LiveNotices.countingOnly(LiftType.BACK_SQUAT, hidden)
        )
        // The far side does not count: the form checks follow the near side
        assertTrue(gate(squat.with(LandmarkIndex.RIGHT_KNEE to { it.copy(visibility = 0.0) }), LiftType.BACK_SQUAT).cuesOn)

        // Nobody tracked: closed, and marked as saying nothing about the picture
        val nobody = gate(squat.copy(numPosesDetected = 0), LiftType.BACK_SQUAT)
        assertFalse(nobody.cuesOn)
        assertTrue(nobody.noLifter)

        // The body-visibility report the gate reads
        val problems = FramingEvaluator.bodyVisibilityProblems(
            squat.with(LandmarkIndex.LEFT_ANKLE to { it.copy(y = 0.97) }, LandmarkIndex.LEFT_HIP to { it.copy(visibility = 0.1) }),
            LiftType.BACK_SQUAT,
            side
        )
        assertEquals(listOf(LandmarkIndex.LEFT_ANKLE), problems.atEdge)
        assertEquals(listOf(LandmarkIndex.LEFT_HIP), problems.hidden)
        assertEquals(
            listOf(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.LEFT_ELBOW, LandmarkIndex.LEFT_WRIST, LandmarkIndex.LEFT_HIP, LandmarkIndex.LEFT_KNEE),
            FramingEvaluator.requiredBodyLandmarks(LiftType.BENCH_PRESS, side)
        )
        assertEquals(
            listOf(LandmarkIndex.NOSE, LandmarkIndex.RIGHT_SHOULDER, LandmarkIndex.RIGHT_HIP, LandmarkIndex.RIGHT_KNEE, LandmarkIndex.RIGHT_ANKLE),
            FramingEvaluator.requiredBodyLandmarks(LiftType.DEADLIFT, BodySide.RIGHT)
        )
    }

    // ---- FormCueGate.combine ----

    private val open = FormCueGateResult(true, CameraViewAngle.SIDE, null)
    private val openFromFront = FormCueGateResult(true, CameraViewAngle.FRONT_REAR, LiveCheckNotes.SQUAT_FRONT_REAR)
    private val edge = FormCueGateResult(false, CameraViewAngle.SIDE, LiveCheckNotes.NOT_IN_PICTURE, FormCuesOffCause.AT_EDGE)
    private val view = FormCueGateResult(false, CameraViewAngle.OBLIQUE, LiveCheckNotes.SIDE_VIEW_CUES_OFF, FormCuesOffCause.VIEW)
    private fun hidden(vararg parts: TrackedPart) =
        FormCueGateResult(false, CameraViewAngle.SIDE, LiveCheckNotes.NOT_IN_PICTURE, FormCuesOffCause.PARTS_HIDDEN, parts.toList())
    private val nobody = hidden(TrackedPart.HEAD).copy(noLifter = true)

    @Test
    fun `FRM-9 over several frames the gate is closed only when most of them close it`() {
        assertEquals(edge, FormCueGate.combine(listOf(edge)))
        assertEquals(open, FormCueGate.combine(listOf(open)))
        assertTrue("half and half stays open", FormCueGate.combine(listOf(edge, open)).cuesOn)
        assertTrue(FormCueGate.combine(listOf(edge, open, open, view)).cuesOn)
        assertFalse(FormCueGate.combine(listOf(edge, edge, open)).cuesOn)
        assertFalse(FormCueGate.combine(listOf(open, view, edge, view, open)).cuesOn)

        // Frames with nobody tracked say nothing about the picture
        assertTrue(FormCueGate.combine(listOf(nobody, nobody, nobody, open)).cuesOn)
        assertFalse(FormCueGate.combine(listOf(nobody, open, edge, edge)).cuesOn)
        assertEquals("all of them: the last one stands", nobody, FormCueGate.combine(listOf(nobody, nobody)))

        // An open gate takes the view and note most frames agree on
        assertEquals(openFromFront, FormCueGate.combine(listOf(open, openFromFront, openFromFront)))
        assertEquals(open, FormCueGate.combine(listOf(openFromFront, open, open, edge)))

        assertThrows(IllegalArgumentException::class.java) { FormCueGate.combine(emptyList()) }
    }

    @Test
    fun `TRK-6 over several frames the reason is the one most frames give`() {
        assertEquals(FormCuesOffCause.VIEW, FormCueGate.combine(listOf(view, view, edge)).offCause)
        assertEquals(CameraViewAngle.OBLIQUE, FormCueGate.combine(listOf(view, view, edge)).viewAngle)
        assertEquals(FormCuesOffCause.AT_EDGE, FormCueGate.combine(listOf(edge, view, edge)).offCause)
        // A tie goes to what the lifter can fix most simply: the edge, then a hidden part, then the view
        assertEquals(FormCuesOffCause.AT_EDGE, FormCueGate.combine(listOf(view, edge)).offCause)
        assertEquals(FormCuesOffCause.AT_EDGE, FormCueGate.combine(listOf(hidden(TrackedPart.KNEES), edge)).offCause)
        assertEquals(FormCuesOffCause.PARTS_HIDDEN, FormCueGate.combine(listOf(view, hidden(TrackedPart.KNEES))).offCause)
        assertTrue(FormCueGate.combine(listOf(edge, hidden(TrackedPart.KNEES), edge)).hiddenParts.isEmpty())

        // The parts named are those hidden in at least half of the frames, most often hidden first
        val parts = FormCueGate.combine(
            listOf(
                hidden(TrackedPart.KNEES, TrackedPart.FEET),
                hidden(TrackedPart.FEET),
                hidden(TrackedPart.FEET, TrackedPart.HEAD),
                hidden(TrackedPart.KNEES, TrackedPart.FEET)
            )
        )
        assertEquals(FormCuesOffCause.PARTS_HIDDEN, parts.offCause)
        assertEquals(listOf(TrackedPart.FEET, TrackedPart.KNEES), parts.hiddenParts)
        // No part hidden that often: the latest frame's parts
        assertEquals(
            listOf(TrackedPart.HEAD),
            FormCueGate.combine(listOf(hidden(TrackedPart.KNEES), hidden(TrackedPart.FEET), hidden(TrackedPart.HEAD))).hiddenParts
        )
    }

    // ---- The sentences ----

    @Test
    fun `TRK-6 TRK-7 the sentences are the ones the owner approved`() {
        assertEquals("Counting only.", LiveNotices.COUNTING_ONLY_SHORT)
        assertEquals("Counting only. You're at the edge of the picture. Move the phone back.", LiveNotices.AT_EDGE)
        assertEquals("Counting only. For form cues, film deadlifts from the side.", LiveNotices.DEADLIFT_NOT_FROM_SIDE)
        assertEquals("Counting only. For form cues, film the press from the side.", LiveNotices.PRESS_AT_AN_ANGLE)
        assertEquals("Counting only. For knee and hip cues, film from straight in front or behind.", LiveNotices.SQUAT_AT_AN_ANGLE)
        assertEquals("I can't find your start position. Check the lift selected.", LiveNotices.START_NOT_FOUND)
        assertEquals(
            "Counting only. I can't see your knees. Something may be in the way.",
            LiveNotices.partsHidden(listOf(TrackedPart.KNEES))
        )
        assertEquals("I can't see your knees and feet. Something may be in the way.", TrackingCheck.partsHiddenMessage(listOf(TrackedPart.KNEES, TrackedPart.FEET)))

        assertEquals(LiveNotices.PRESS_AT_AN_ANGLE, LiveNotices.countingOnly(LiftType.OVERHEAD_PRESS, view))
        assertEquals(LiveNotices.SQUAT_AT_AN_ANGLE, LiveNotices.countingOnly(LiftType.BACK_SQUAT, view))
        assertEquals(LiveNotices.DEADLIFT_NOT_FROM_SIDE, LiveNotices.countingOnly(LiftType.DEADLIFT, view))
        // Nothing approved to say: an open gate, a bench view (the gate never closes for one), no part to name
        assertNull(LiveNotices.countingOnly(LiftType.BACK_SQUAT, open))
        assertNull(LiveNotices.countingOnly(LiftType.BENCH_PRESS, view))
        assertNull(LiveNotices.countingOnly(LiftType.BACK_SQUAT, hidden()))
        assertNull(LiveNotices.countingOnly(LiftType.BACK_SQUAT, FormCueGateResult(false, CameraViewAngle.SIDE, null)))

        fun check(verdict: TrackingCheckVerdict, message: String = "the check's own words") =
            TrackingCheckResult(verdict, emptyList(), emptyMap(), message)
        assertNull("too few frames: nothing yet", LiveNotices.startNotFound(check(TrackingCheckVerdict.NOT_ENOUGH_FRAMES)))
        assertEquals("I can't see you. Step into the picture.", LiveNotices.startNotFound(check(TrackingCheckVerdict.NO_LIFTER)))
        assertEquals("the check's own words", LiveNotices.startNotFound(check(TrackingCheckVerdict.PARTS_HIDDEN)))
        // Seen whole: the advice is to check the lift, whatever the check says about the angle or the size
        for (verdict in listOf(TrackingCheckVerdict.GOOD, TrackingCheckVerdict.BAD_ANGLE, TrackingCheckVerdict.TOO_SMALL)) {
            assertEquals(LiveNotices.START_NOT_FOUND, LiveNotices.startNotFound(check(verdict, TrackingCheck.BENCH_STRAIGHT_ON_MESSAGE)))
        }

        assertEquals(TrackedPart.HEAD, TrackedPart.forLandmark(LandmarkIndex.NOSE))
        assertEquals(TrackedPart.KNEES, TrackedPart.forLandmark(LandmarkIndex.RIGHT_KNEE))
        assertEquals(TrackedPart.FEET, TrackedPart.forLandmark(LandmarkIndex.LEFT_ANKLE))
        assertEquals(TrackedPart.HANDS, TrackedPart.forLandmark(LandmarkIndex.LEFT_WRIST))
        assertNull(TrackedPart.forLandmark(LandmarkIndex.LEFT_EYE))
        assertEquals("head", TrackedPart.HEAD.spokenName)
        // No lift is counted from the head, so the camera check never asks for it
        for (lift in LiftType.entries) assertFalse(TrackedPart.HEAD in TrackingCheck.requiredParts(lift))
    }

    // ---- CUE-7: a cue held from a camera view ----

    private fun fault(id: String, severity: Int = 2) = DetectedFault(id, severity, 0.9, RepPhase.CONCENTRIC, 10, 30, 5000L, 5800L, 3.0, 0.0)

    private fun rep(n: Int, vararg faults: DetectedFault) = RepRuleEvaluation(n, true, false, faults.toList(), emptyList())

    private fun CueArbiter.afterRep(n: Int, vararg faults: DetectedFault, held: Set<String> = setOf("SQ-1")) = onRepCompleted(
        timestampMs = 1000L * n,
        repEval = rep(n, *faults),
        inDetectedPause = true,
        framingGreen = true,
        poseFps = 30.0,
        landmarksValid = true,
        heldFaultIds = held
    )

    @Test
    fun `CUE-7 squat depth is held from every view, and nothing else is held`() {
        // Owner decision 2026-12-16: the depth cue is not spoken from the side either, until the reading is fixed
        for (angle in CameraViewAngle.entries) {
            assertEquals("squat depth from $angle", setOf("SQ-1"), LiveCueViewHolds.heldFaultIds(LiftType.BACK_SQUAT, angle))
        }
        assertEquals(CameraViewAngle.entries.toSet(), LiveCueViewHolds.SQUAT_DEPTH_CUE_HELD_FROM)
        for (lift in LiftType.entries.filter { it != LiftType.BACK_SQUAT }) {
            for (angle in CameraViewAngle.entries) assertTrue(LiveCueViewHolds.heldFaultIds(lift, angle).isEmpty())
        }
    }

    @Test
    fun `CUE-7 a held fault is never spoken, counted or praised, and the next fault in line is spoken instead`() {
        val arbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A, positiveReinforcementEnabled = true)

        // Only the held fault: nothing is said, not even "Good."; the rep card keeps the cue
        val onlyHeld = arbiter.afterRep(1, fault("SQ-1"))
        assertFalse(onlyHeld.shouldSpeak)
        assertNull(onlyHeld.textToSpeak)
        assertEquals(CueLibrary.entryFor("SQ-1")!!.betweenRepCue, onlyHeld.repCardCueText)
        assertEquals("SQ-1", onlyHeld.logEntry!!.faultIdOrEvent)
        assertFalse(onlyHeld.logEntry!!.delivered)
        assertEquals(LiveCueViewHolds.SUPPRESSED_REASON, onlyHeld.logEntry!!.suppressedReason)

        // With another fault: that one is spoken, although the held one is more severe
        val withKnees = arbiter.afterRep(2, fault("SQ-1", severity = 3), fault("SQ-8", severity = 1))
        assertTrue(withKnees.shouldSpeak)
        assertEquals("SQ-8", withKnees.logEntry!!.faultIdOrEvent)
        assertEquals(CueLibrary.entryFor("SQ-8")!!.betweenRepCue, withKnees.textToSpeak)

        // Held on every rep: it never reaches the third-time tip, and is never "silenced after the tip"
        val log = (3..6).map { arbiter.afterRep(it, fault("SQ-1")) }
        assertTrue(log.all { !it.shouldSpeak && it.logEntry!!.suppressedReason == LiveCueViewHolds.SUPPRESSED_REASON })

        // A clean rep after held-only reps is "Good.", not "Better.": nothing spoken was put right
        val clean = arbiter.afterRep(7)
        assertEquals(CueLibrary.CLEAN_REP_CUE, clean.textToSpeak)

        // Without the hold the same fault is spoken (what the side view did until 2026-12-16)
        val fromSide = CueArbiter(cueTimingMode = CueTimingMode.MODE_A).afterRep(1, fault("SQ-1"), held = emptySet())
        assertTrue(fromSide.shouldSpeak)
        assertEquals(CueLibrary.entryFor("SQ-1")!!.betweenRepCue, fromSide.textToSpeak)
        assertEquals(0.5, ThresholdConfig.DEFAULTS.frmFormCueGateSettleSec, 1e-9)
    }

    // ---- DPT-5: a squat rep whose depth was not measured is not called good ----

    /** A squat rep as the rules hand it over while the phone does not measure depth (DPT-1). */
    private fun CueArbiter.afterUncheckedRep(n: Int, vararg faults: DetectedFault) = onRepCompleted(
        timestampMs = 1000L * n,
        repEval = RepRuleEvaluation(n, true, false, faults.toList(), listOf(SquatDepthNotMeasured.ENTRY)),
        inDetectedPause = true,
        framingGreen = true,
        poseFps = 30.0,
        landmarksValid = true,
        heldFaultIds = setOf("SQ-1")
    )

    @Test
    fun `DPT-5 a squat rep with no flag is not called good while depth is not measured, and Better is still said`() {
        val arbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A, positiveReinforcementEnabled = true)
        // No flag, depth not measured: nothing is said, nothing goes on the rep card, and the log says why
        val unchecked = arbiter.afterUncheckedRep(1)
        assertFalse(unchecked.shouldSpeak)
        assertNull(unchecked.textToSpeak)
        assertNull(unchecked.repCardCueText)
        assertFalse(unchecked.lowConfidenceFlag)
        assertEquals("CLEAN_REP", unchecked.logEntry!!.faultIdOrEvent)
        assertFalse(unchecked.logEntry!!.delivered)
        assertEquals(SquatDepthNotMeasured.REASON, unchecked.logEntry!!.suppressedReason)

        // A flagged rep is cued as always
        val hipsFirst = arbiter.afterUncheckedRep(2, fault("SQ-2", severity = 3))
        assertTrue(hipsFirst.shouldSpeak)
        assertEquals(CueLibrary.entryFor("SQ-2")!!.betweenRepCue, hipsFirst.textToSpeak)

        // The next rep put it right: "Better." is about that fault, and is still said
        val better = arbiter.afterUncheckedRep(3)
        assertTrue(better.shouldSpeak)
        assertEquals(CueLibrary.IMPROVED_REP_CUE, better.textToSpeak)
        assertEquals("IMPROVED:SQ-2", better.logEntry!!.faultIdOrEvent)

        // And the rep after that is, again, not called good
        val again = arbiter.afterUncheckedRep(4)
        assertFalse(again.shouldSpeak)
        assertEquals(SquatDepthNotMeasured.REASON, again.logEntry!!.suppressedReason)

        // A rep that was checked in full (another lift, or the depth reading switched on) is called good as before
        val checked = CueArbiter(cueTimingMode = CueTimingMode.MODE_A, positiveReinforcementEnabled = true).afterRep(1, held = emptySet())
        assertTrue(checked.shouldSpeak)
        assertEquals(CueLibrary.CLEAN_REP_CUE, checked.textToSpeak)

        // With "Good." switched off in Settings there is nothing to withhold, and nothing is logged
        val quiet = CueArbiter(cueTimingMode = CueTimingMode.MODE_A, positiveReinforcementEnabled = false).afterUncheckedRep(1)
        assertFalse(quiet.shouldSpeak)
        assertNull(quiet.logEntry)
    }
}
