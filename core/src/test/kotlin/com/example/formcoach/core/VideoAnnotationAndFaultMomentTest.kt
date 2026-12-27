package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.AnnotationRole
import com.example.formcoach.core.overlay.EvidenceVisibility
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.FaultMoments
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LocalizedSetResult
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Video tab annotations: stored fault moments, DL-7 first-30%-of-bar-travel window, frame-synced annotation geometry
 * for tier-1 faults, the visibility gate (no guessed points), and title/cue-only fallbacks.
 */
class VideoAnnotationAndFaultMomentTest {

    private val t = ThresholdConfig.DEFAULTS

    private data class Run(val localized: LocalizedSetResult, val rep: SegmentedRep, val fault: DetectedFault?)

    private fun run(lift: LiftType, faultId: String, magnitude: Double, thresholds: ThresholdConfig = t): Run {
        val spec = SyntheticSetSpec(liftType = lift, repCount = 1, injectedFaults = listOf(FaultInjection(faultId, magnitude)))
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = SyntheticLiftGenerator.generateRawFrames(spec),
            liftType = lift,
            profileHeightCm = spec.anthropometry.heightCm,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val reps = localized.stateMachineSnapshot.completedReps
        val eval = RulesEngine.evaluateSet(reps, lift, localized.nearSide, localized.scalePxPerCm, spec.anthropometry.heightCm, thresholds = thresholds)
        val fault = eval.repEvaluations.flatMap { it.faults }.firstOrNull { it.faultId == faultId }
        return Run(localized, reps.first { it.counted }, fault)
    }

    private fun frameAt(rep: SegmentedRep, ms: Long): PoseFrame = rep.frames.minBy { abs(it.timestampMs - ms) }

    private fun withHidden(frame: PoseFrame, idx: LandmarkIndex): PoseFrame =
        frame.copy(imageLandmarks = frame.imageLandmarks.mapIndexed { i, lm -> if (i == idx.index) lm.copy(visibility = 0.1) else lm })

    @Test
    fun `DL-7 stores the exact fault moment and the annotation shows hips rising more than shoulders`() {
        val r = run(LiftType.DEADLIFT, "DL-7", 1.9)
        val fault = r.fault
        assertNotNull(fault)
        val moment = fault!!.momentTimestampMs!!
        assertTrue(moment in fault.startTimestampMs..fault.endTimestampMs)
        assertTrue(fault.metricUnit == "ratio" || fault.metricUnit == "deg")
        assertEquals(moment, FaultMoments.momentFor(fault))

        val side = r.localized.nearSide
        val momentFrame = frameAt(r.rep, moment)
        val ann = RepAnnotationBuilder.build(
            "DL-7", r.rep.frames, r.rep.phaseTimestamps, momentFrame, moment, side, r.localized.scalePxPerCm, t,
            fault.measuredValue, fault.thresholdUsed
        )
        assertTrue(ann.hasDrawing)
        assertTrue(ann.atFaultMoment)
        assertNull(ann.hiddenReason)
        assertEquals("Push the floor away — chest and hips together.", ann.cue)
        val metrics = ann.metricsText!!
        val hipCm = Regex("Hips ([+-]\\d+) cm").find(metrics)!!.groupValues[1].toInt()
        val shCm = Regex("Shoulders ([+-]\\d+) cm").find(metrics)!!.groupValues[1].toInt()
        assertTrue("hips should outpace shoulders: $metrics", hipCm > shCm)
        assertTrue(metrics.contains("Back "))
        // At the moment: current torso (solid red) + starting angle moved to the hip (green dashed) + rise arrows
        assertTrue(ann.segments.any { it.role == AnnotationRole.CURRENT && !it.dashed && !it.arrowHead })
        assertTrue(ann.segments.count { it.role == AnnotationRole.START && it.dashed } >= 2)
        assertTrue(ann.segments.any { it.arrowHead })
        assertTrue(ann.texts.any { it.text.startsWith("Hips ") })

        // Before the pull starts: only the starting reference is drawn (no live arrows, not the fault moment)
        val setupFrame = r.localized.smoothedFrames.last { it.timestampMs < r.rep.phaseTimestamps.concentricStartMs - 200L }
        val early = RepAnnotationBuilder.build("DL-7", r.rep.frames, r.rep.phaseTimestamps, setupFrame, moment, side, r.localized.scalePxPerCm, t)
        assertFalse(early.atFaultMoment)
        assertTrue(early.segments.none { it.arrowHead })
        assertTrue(early.segments.any { it.role == AnnotationRole.START && it.dashed })
    }

    @Test
    fun `visibility gate draws nothing when the needed joints were not clearly visible`() {
        val r = run(LiftType.DEADLIFT, "DL-7", 1.9)
        val fault = r.fault!!
        val side = r.localized.nearSide
        val moment = fault.momentTimestampMs!!
        val hipIdx = SideLandmarkIndices.hip(side)
        val farHipIdx = SideLandmarkIndices.hip(side.opposite())
        val blurredFrames = r.rep.frames.map { withHidden(withHidden(it, hipIdx), farHipIdx) }
        val ann = RepAnnotationBuilder.build(
            "DL-7", blurredFrames, r.rep.phaseTimestamps, frameAt(r.rep, moment), moment, side, r.localized.scalePxPerCm, t
        )
        assertNotNull(ann.hiddenReason)
        assertFalse(ann.hasDrawing)
        assertTrue(ann.segments.isEmpty())

        // The older evidence overlay obeys the same gate (no hard-coded fallback points)
        val blurred = withHidden(frameAt(r.rep, moment), hipIdx)
        assertFalse(EvidenceVisibility.isClearlyVisible(blurred, "DL-7", side, t))
        val spec = FaultEvidenceCalculator.compute("DL-7", blurred, side, r.localized.scalePxPerCm, rep = r.rep)
        assertTrue(spec.lines.isEmpty() && spec.arrows.isEmpty() && spec.labels.isEmpty() && spec.wedges.isEmpty())
        // DL-7 without the rep's frames: nothing honest to measure
        val noRep = FaultEvidenceCalculator.compute("DL-7", frameAt(r.rep, moment), side, r.localized.scalePxPerCm)
        assertTrue(noRep.lines.isEmpty() && noRep.arrows.isEmpty() && noRep.labels.isEmpty())

        assertEquals(3, EvidenceVisibility.requiredLandmarks("DL-6", BodySide.LEFT).size)
        assertTrue(LandmarkIndex.LEFT_KNEE in EvidenceVisibility.requiredLandmarks("SQ-1", BodySide.LEFT))
        assertTrue(LandmarkIndex.LEFT_ANKLE in EvidenceVisibility.requiredLandmarks("DL-8", BodySide.LEFT))
        assertEquals(2, EvidenceVisibility.requiredLandmarks("SQ-2", BodySide.LEFT).size)
        assertFalse(EvidenceVisibility.isClearlyVisible(frameAt(r.rep, moment).copy(numPosesDetected = 0), "DL-7", side, t))
    }

    @Test
    fun `setup back angle, lean back, and squat depth annotations use the rule's own numbers`() {
        // DL-4 hips too high at the start
        val dl4 = run(LiftType.DEADLIFT, "DL-4", 13.8)
        val f4 = dl4.fault!!
        assertEquals(f4.endTimestampMs, f4.momentTimestampMs)
        val setupFrame = frameAt(dl4.rep, f4.momentTimestampMs!!)
        val a4 = RepAnnotationBuilder.build(
            "DL-4", dl4.rep.frames, dl4.rep.phaseTimestamps, setupFrame, f4.momentTimestampMs!!, dl4.localized.nearSide,
            dl4.localized.scalePxPerCm, t, f4.measuredValue, f4.thresholdUsed
        )
        assertTrue(a4.hasDrawing)
        assertTrue(a4.metricsText!!.startsWith("Back angle "))
        assertTrue(a4.metricsText!!.contains("aim for at least 15°"))
        val refSeg = a4.segments.single { it.role == AnnotationRole.REFERENCE && it.dashed }
        assertEquals("DL-4 reference line must be horizontal to match Geometry.backAngle", refSeg.from.y, refSeg.to.y, 1e-6)
        assertTrue("DL-4 reference line must have non-zero horizontal span", abs(refSeg.to.x - refSeg.from.x) > 0.01)
        assertEquals(RepAnnotationBuilder.LEGEND_HORIZONTAL, a4.legend)
        assertTrue(a4.texts.any { it.text.startsWith("Back ") })
        // Mid-pull, the setup drawing is gone (it's only meaningful at the start)
        val lock = frameAt(dl4.rep, dl4.rep.phaseTimestamps.lockoutMs)
        assertTrue(
            RepAnnotationBuilder.build("DL-4", dl4.rep.frames, dl4.rep.phaseTimestamps, lock, f4.momentTimestampMs!!, dl4.localized.nearSide, dl4.localized.scalePxPerCm, t)
                .segments.isEmpty()
        )
        // DL-5 wording
        val a5 = RepAnnotationBuilder.build(
            "DL-5", dl4.rep.frames, dl4.rep.phaseTimestamps, setupFrame, f4.momentTimestampMs!!, dl4.localized.nearSide,
            dl4.localized.scalePxPerCm, t, 52.0, 50.0
        )
        assertTrue(a5.metricsText!!.contains("aim for at most 50°"))

        // DL-10 leaning back at lockout
        val dl10 = run(LiftType.DEADLIFT, "DL-10", 12.0)
        val f10 = dl10.fault!!
        val m10 = f10.momentTimestampMs!!
        val a10 = RepAnnotationBuilder.build(
            "DL-10", dl10.rep.frames, dl10.rep.phaseTimestamps, frameAt(dl10.rep, m10), m10, dl10.localized.nearSide,
            dl10.localized.scalePxPerCm, t, f10.measuredValue, f10.thresholdUsed
        )
        assertTrue(a10.metricsText!!.startsWith("Leaned back "))
        assertTrue(a10.metricsText!!.contains("(limit 10°)"))
        assertTrue(a10.segments.any { it.role == AnnotationRole.CURRENT })

        // OP-1 layback during the press
        val op1 = run(LiftType.OVERHEAD_PRESS, "OP-1", 16.5)
        val fo = op1.fault!!
        val mo = fo.momentTimestampMs!!
        val ao = RepAnnotationBuilder.build(
            "OP-1", op1.rep.frames, op1.rep.phaseTimestamps, frameAt(op1.rep, mo), mo, op1.localized.nearSide,
            op1.localized.scalePxPerCm, t, fo.measuredValue, fo.thresholdUsed
        )
        assertTrue(ao.hasDrawing)

        // SQ-1 depth short at the bottom, with the phone's depth reading switched on (DPT-1)
        val sq1 = run(LiftType.BACK_SQUAT, "SQ-1", 0.8, thresholds = PHONE_DEPTH_ON)
        val fs = sq1.fault!!
        assertEquals("cm", fs.metricUnit)
        val ms = fs.momentTimestampMs!!
        val asq = RepAnnotationBuilder.build(
            "SQ-1", sq1.rep.frames, sq1.rep.phaseTimestamps, frameAt(sq1.rep, ms), ms, sq1.localized.nearSide,
            sq1.localized.scalePxPerCm, PHONE_DEPTH_ON, fs.measuredValue, fs.thresholdUsed
        )
        assertTrue(asq.metricsText!!.endsWith("— estimate"))
        assertTrue(asq.texts.any { it.text == "Knee level" })
        val above = RepAnnotationBuilder.build(
            "SQ-1", sq1.rep.frames, sq1.rep.phaseTimestamps, frameAt(sq1.rep, ms), ms, sq1.localized.nearSide,
            sq1.localized.scalePxPerCm, PHONE_DEPTH_ON, -3.0, 0.0
        )
        assertTrue(above.metricsText!!.contains("about 3 cm above") && above.metricsText!!.contains("needs knee level"))

        // SQ-2 squat good-morning uses the same hip-vs-shoulder drawing
        val sq2 = run(LiftType.BACK_SQUAT, "SQ-2", 1.75)
        val f2 = sq2.fault!!
        val m2 = f2.momentTimestampMs!!
        val a2 = RepAnnotationBuilder.build(
            "SQ-2", sq2.rep.frames, sq2.rep.phaseTimestamps, frameAt(sq2.rep, m2), m2, sq2.localized.nearSide, sq2.localized.scalePxPerCm, t
        )
        assertTrue(a2.metricsText!!.startsWith("Hips "))
    }

    @Test
    fun `faults without geometry get title and cue only, and fault moments fall back by phase`() {
        val r = run(LiftType.DEADLIFT, "DL-8", 6.2)
        val anyFrame = r.rep.frames.first()
        val a8 = RepAnnotationBuilder.build("dl-8", r.rep.frames, r.rep.phaseTimestamps, anyFrame, anyFrame.timestampMs, r.localized.nearSide, r.localized.scalePxPerCm, t)
        assertEquals("DL-8", a8.faultId)
        assertTrue(a8.segments.isEmpty())
        assertFalse(a8.hasDrawing)
        assertNull(a8.hiddenReason)
        assertTrue(a8.title.isNotBlank())
        val a12 = RepAnnotationBuilder.build("DL-12", r.rep.frames, r.rep.phaseTimestamps, anyFrame, anyFrame.timestampMs, r.localized.nearSide, r.localized.scalePxPerCm, t)
        assertTrue(a12.isVisualOnly)
        val dl1Back = RepAnnotationBuilder.build("DL-1", r.rep.frames, r.rep.phaseTimestamps, anyFrame, anyFrame.timestampMs, r.localized.nearSide, r.localized.scalePxPerCm, t, measuredValue = -5.03)
        assertTrue(dl1Back.title.contains("behind mid-foot"))
        assertTrue(dl1Back.cue!!.contains("forward"))
        assertFalse(dl1Back.cue!!.contains("back", ignoreCase = true))
        val op3Bent = RepAnnotationBuilder.build("OP-3", r.rep.frames, r.rep.phaseTimestamps, anyFrame, anyFrame.timestampMs, r.localized.nearSide, r.localized.scalePxPerCm, t, measuredValue = 150.0)
        assertTrue(op3Bent.title.contains("Elbows"))
        assertTrue(op3Bent.cue!!.contains("elbows", ignoreCase = true))
        val empty = RepAnnotationBuilder.build("DL-7", emptyList(), r.rep.phaseTimestamps, null, 0L, r.localized.nearSide, 4.0, t)
        assertFalse(empty.hasDrawing)
        assertEquals("Rep 3", RepAnnotationBuilder.repsLabel(listOf(3)))
        assertEquals("Reps 2, 5", RepAnnotationBuilder.repsLabel(listOf(5, 2)))
        assertEquals("", RepAnnotationBuilder.repsLabel(emptyList()))

        fun fault(phase: RepPhase, moment: Long? = null) = DetectedFault("DL-8", 2, 0.9, phase, 0, 10, 100L, 900L, 6.0, 5.0, moment)
        assertEquals(900L, FaultMoments.momentFor(fault(RepPhase.SETUP)))
        assertEquals(500L, FaultMoments.momentFor(fault(RepPhase.CONCENTRIC)))
        assertEquals(321L, FaultMoments.momentFor(fault(RepPhase.CONCENTRIC, 321L)))
        assertEquals(500L, FaultMoments.defaultMoment(RepPhase.LOCKOUT, 900L, 100L))
        assertEquals("cm", FaultMoments.metricUnitFor("dl-8", null))
        assertEquals("ratio", FaultMoments.metricUnitFor("DL-7", "ratio"))
        assertNull(FaultMoments.metricUnitFor("XX-1", null))

        // Named settings for the Issues row and the DL-7 window
        assertEquals(0.30, t.dl7EarlyBarTravelFraction, 1e-9)
        assertEquals(1.5, t.ovlIssuePauseSec, 1e-9)
        assertEquals(0.5, t.ovlIssueSlowMoSpeed, 1e-9)
        assertEquals(0.25, t.ovlAnnotationMomentWindowSec, 1e-9)
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "ovlIssuePauseSec" && it.section == "Overlays" && it.unit == "s" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "dl7EarlyBarTravelFraction" && it.section == "Deadlift" })
        assertEquals(0.4, t.withOverride("dl7EarlyBarTravelFraction", 0.4).dl7EarlyBarTravelFraction, 1e-9)
        assertEquals(2.0, t.withOverride("ovlIssuePauseSec", 2.0).ovlIssuePauseSec, 1e-9)
    }

    @Test
    fun `lockout issues draw hip and knee angles with the joint that did not straighten in red, and every drawing has a legend`() {
        val sq6 = run(LiftType.BACK_SQUAT, "SQ-6", 152.0, thresholds = PHONE_ALL_SQUAT_CHECKS_ON)
        val f = sq6.fault!!
        assertEquals("deg", FaultMoments.metricUnitFor(f.faultId, f.metricUnit))
        val moment = FaultMoments.momentFor(f)
        val ann = RepAnnotationBuilder.build(
            "SQ-6", sq6.rep.frames, sq6.rep.phaseTimestamps, frameAt(sq6.rep, moment), moment, sq6.localized.nearSide,
            sq6.localized.scalePxPerCm, PHONE_ALL_SQUAT_CHECKS_ON, f.measuredValue, f.thresholdUsed
        )
        assertTrue(ann.hasDrawing)
        assertEquals(RepAnnotationBuilder.LEGEND_LOCKOUT, ann.legend)
        assertTrue(ann.metricsText!!.startsWith("Straightest at the top: "))
        assertTrue(ann.metricsText!!.contains("standing tall = 165°+"))
        assertTrue("the short joint must be red", ann.segments.any { it.role == AnnotationRole.CURRENT })
        assertTrue(ann.texts.any { it.text.startsWith("Hip ") } && ann.texts.any { it.text.startsWith("Knee ") })
        // Away from the top: nothing drawn, but the numbers and legend stay
        val bottom = frameAt(sq6.rep, sq6.rep.phaseTimestamps.bottomMs ?: sq6.rep.phaseTimestamps.midPointMs)
        val away = RepAnnotationBuilder.build("SQ-6", sq6.rep.frames, sq6.rep.phaseTimestamps, bottom, moment, sq6.localized.nearSide, sq6.localized.scalePxPerCm, PHONE_ALL_SQUAT_CHECKS_ON)
        assertTrue(away.segments.isEmpty())
        assertTrue(away.metricsText == null) // no measured value passed
        // Hidden joints -> nothing drawn, with a reason
        val side = sq6.localized.nearSide
        val hidden = sq6.rep.frames.map { withHidden(withHidden(it, SideLandmarkIndices.ankle(side)), SideLandmarkIndices.ankle(side.opposite())) }
        val hiddenAnn = RepAnnotationBuilder.build("DL-9", hidden, sq6.rep.phaseTimestamps, frameAt(sq6.rep, moment), moment, side, sq6.localized.scalePxPerCm, t)
        assertNotNull(hiddenAnn.hiddenReason)
        assertFalse(hiddenAnn.hasDrawing)

        // Legends exist for each drawing family
        val dl7 = run(LiftType.DEADLIFT, "DL-7", 1.9)
        val m7 = dl7.fault!!.momentTimestampMs!!
        assertEquals(
            RepAnnotationBuilder.LEGEND_HIPS_RISE,
            RepAnnotationBuilder.build("DL-7", dl7.rep.frames, dl7.rep.phaseTimestamps, frameAt(dl7.rep, m7), m7, dl7.localized.nearSide, dl7.localized.scalePxPerCm, t).legend
        )
        assertTrue(RepAnnotationBuilder.LEGEND_HIPS_RISE.contains("green dashed = where you started"))
        assertTrue(RepAnnotationBuilder.LEGEND_DEPTH.contains("knee level"))
        assertTrue(RepAnnotationBuilder.LEGEND_VERTICAL.contains("vertical"))
    }

    @Test
    fun `AI-only issues are shown at the point in the rep where the matching rule would measure`() {
        val ph = com.example.formcoach.core.state.PhaseTimestamps(
            repStartMs = 1_000, concentricStartMs = 2_000, midPointMs = 2_400, lockoutMs = 3_000,
            eccentricStartMs = 3_200, bottomMs = 1_800, repEndMs = 3_600
        )
        assertEquals(2_500L, RepAnnotationBuilder.defaultMomentForIssue("SQ-2", ph))
        assertEquals(2_120L, RepAnnotationBuilder.defaultMomentForIssue("dl-7", ph))
        assertEquals(3_000L, RepAnnotationBuilder.defaultMomentForIssue("SQ-6", ph))
        assertEquals(3_000L, RepAnnotationBuilder.defaultMomentForIssue("OP-1", ph))
        assertEquals(2_000L, RepAnnotationBuilder.defaultMomentForIssue("DL-4", ph))
        assertEquals(1_800L, RepAnnotationBuilder.defaultMomentForIssue("SQ-9", ph))
        assertEquals(2_400L, RepAnnotationBuilder.defaultMomentForIssue("SQ-9", ph.copy(bottomMs = null)))
    }

    @Test
    fun `side-on drawings follow the rules' camera-angle routing and are never drawn from angled or front views`() {
        val r = run(LiftType.DEADLIFT, "DL-7", 1.9)
        val m = r.fault!!.momentTimestampMs!!
        fun build(id: String, view: com.example.formcoach.core.pose.CameraViewAngle) = RepAnnotationBuilder.build(
            id, r.rep.frames, r.rep.phaseTimestamps, frameAt(r.rep, m), m, r.localized.nearSide, r.localized.scalePxPerCm, PHONE_ALL_SQUAT_CHECKS_ON,
            cameraViewAngle = view
        )
        val angled = build("DL-7", com.example.formcoach.core.pose.CameraViewAngle.OBLIQUE)
        assertEquals(RepAnnotationBuilder.ANGLED_VIEW_REASON, angled.hiddenReason)
        assertFalse(angled.hasDrawing)
        assertNull(angled.metricsText)
        assertEquals("Push the floor away — chest and hips together.", angled.cue) // the cue is still shown
        assertEquals(RepAnnotationBuilder.FRONT_VIEW_REASON, build("SQ-6", com.example.formcoach.core.pose.CameraViewAngle.FRONT_REAR).hiddenReason)
        // Lockout joint angles (3D-first) are not side-only, so an angled view still draws them
        assertNull(build("SQ-6", com.example.formcoach.core.pose.CameraViewAngle.OBLIQUE).hiddenReason?.takeIf { it == RepAnnotationBuilder.ANGLED_VIEW_REASON })
        assertTrue(build("DL-7", com.example.formcoach.core.pose.CameraViewAngle.SIDE).hasDrawing)
        assertTrue("SQ-2" in RepAnnotationBuilder.SIDE_VIEW_ONLY_FAULT_IDS && "SQ-6" !in RepAnnotationBuilder.SIDE_VIEW_ONLY_FAULT_IDS)
    }
}
