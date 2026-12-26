package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatVariantClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SquatVariantAndRulesTest {

    private fun segmentAndClassify(
        spec: SyntheticSetSpec,
        fallback: LiftVariant = LiftVariant.HIGH_BAR
    ): Pair<LiftStateMachine, com.example.formcoach.core.state.SquatClassificationResult> {
        val raw = SyntheticLiftGenerator.generateRawFrames(spec)
        val smoother = PoseFrameSmoother(ThresholdConfig.DEFAULTS)
        val smoothed = raw.map { smoother.smooth(it) }
        val sm = LiftStateMachine(
            liftType = LiftType.BACK_SQUAT,
            nearSide = spec.nearSide,
            scalePxPerCm = spec.scalePxPerCm,
            profileHeightCm = spec.anthropometry.heightCm,
            requireGreenFramingToArm = false
        )
        smoothed.forEach { sm.processFrame(it) }
        sm.finalizeAtStreamEnd()
        val snap = sm.snapshot()
        val cls = SquatVariantClassifier.classify(
            frames = smoothed,
            completedReps = snap.completedReps,
            nearSide = spec.nearSide,
            scalePxPerCm = spec.scalePxPerCm,
            fallbackVariant = fallback,
            thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
        )
        return sm to cls
    }

    @Test
    fun `SquatVariantClassifier distinguishes Barbell High Bar, Low Bar, SSB, Box Barbell, and Box SSB across anthropometries`() {
        for (anth in Anthropometry.entries) {
            val (smHigh, clsHigh) = segmentAndClassify(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, anthropometry = anth, repCount = 3)
            )
            assertEquals(3, smHigh.snapshot().repCount)
            assertEquals(LiftVariant.HIGH_BAR, clsHigh.detectedVariant)
            assertFalse(clsHigh.isSsbDetected)
            assertFalse(clsHigh.isBoxSquatDetected)

            val (smLow, clsLow) = segmentAndClassify(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.LOW_BAR, anthropometry = anth, repCount = 3)
            )
            assertEquals(3, smLow.snapshot().repCount)
            // Bar position can't be read from a side view (forward-leaning High Bar looks like Low Bar):
            // unpicked low-bar kinematics stay High Bar; Low Bar only when the lifter picks it.
            assertEquals(LiftVariant.HIGH_BAR, clsLow.detectedVariant)
            val (_, clsLowPicked) = segmentAndClassify(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.LOW_BAR, anthropometry = anth, repCount = 3),
                fallback = LiftVariant.LOW_BAR
            )
            assertEquals(LiftVariant.LOW_BAR, clsLowPicked.detectedVariant)

            val (smSsb, clsSsb) = segmentAndClassify(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, anthropometry = anth, repCount = 3)
            )
            assertEquals(3, smSsb.snapshot().repCount)
            assertEquals(LiftVariant.SSB, clsSsb.detectedVariant)
            assertTrue(clsSsb.isSsbDetected)
            assertFalse(clsSsb.isBoxSquatDetected)

            val (smBoxBar, clsBoxBar) = segmentAndClassify(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.BOX_BARBELL, anthropometry = anth, repCount = 3)
            )
            assertEquals(3, smBoxBar.snapshot().repCount)
            assertEquals(LiftVariant.BOX_BARBELL, clsBoxBar.detectedVariant)
            assertFalse(clsBoxBar.isSsbDetected)
            assertTrue(clsBoxBar.isBoxSquatDetected)
            assertNotNull(clsBoxBar.estimatedBoxDepthBelowKneeCm)

            val (smBoxSsb, clsBoxSsb) = segmentAndClassify(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.BOX_SSB, anthropometry = anth, repCount = 3)
            )
            assertEquals(3, smBoxSsb.snapshot().repCount)
            assertEquals(LiftVariant.BOX_SSB, clsBoxSsb.detectedVariant)
            assertTrue(clsBoxSsb.isSsbDetected)
            assertTrue(clsBoxSsb.isBoxSquatDetected)
        }

        // Model visual reconciliation: touch-and-go box spotted by Gemini + SSB detected kinematically -> BOX_SSB
        val (_, ssbCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, repCount = 2)
        )
        assertEquals(
            LiftVariant.BOX_SSB,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "box squat", userPinnedVariant = false)
        )
        // A user pin sets the bar type; a box the AI visually sees is added on top (pinned Low Bar + box -> Box Squat)
        assertEquals(
            LiftVariant.BOX_BARBELL,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "BOX_SSB", userPinnedVariant = true, pinnedVariant = LiftVariant.LOW_BAR)
        )
        assertEquals(
            LiftVariant.BOX_SSB,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "box squat", userPinnedVariant = true, pinnedVariant = LiftVariant.SSB)
        )
        // A pin is never overridden by a non-box model guess
        assertEquals(
            LiftVariant.LOW_BAR,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "SSB", userPinnedVariant = true, pinnedVariant = LiftVariant.LOW_BAR)
        )
        // Unpinned HIGH_BAR must never be overwritten to LOW_BAR by a forward-lean model guess
        val (_, highCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
        )
        assertEquals(
            LiftVariant.HIGH_BAR,
            SquatVariantClassifier.reconcileWithModelVariant(highCls, "LOW_BAR", userPinnedVariant = false)
        )
        // Even a kinematic Low Bar (from a stale fallback) is never kept unless the lifter picked it
        val (_, staleLowCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2),
            fallback = LiftVariant.LOW_BAR
        )
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.reconcileWithModelVariant(staleLowCls, "LOW_BAR", userPinnedVariant = false))
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.reconcileWithModelVariant(staleLowCls, null, userPinnedVariant = false))
        assertEquals(
            LiftVariant.LOW_BAR,
            SquatVariantClassifier.reconcileWithModelVariant(staleLowCls, "HIGH_BAR", userPinnedVariant = true, pinnedVariant = LiftVariant.LOW_BAR)
        )
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.lowBarOnlyWhenPicked(LiftVariant.LOW_BAR, userSelected = false))
        assertEquals(LiftVariant.LOW_BAR, SquatVariantClassifier.lowBarOnlyWhenPicked(LiftVariant.LOW_BAR, userSelected = true))
        assertEquals(LiftVariant.SSB, SquatVariantClassifier.lowBarOnlyWhenPicked(LiftVariant.SSB, userSelected = false))
    }

    @Test
    fun `SSB squat yoke proxy prevents false SQ-3 on forward handles while Box Squat flags SQ-1 only when stopping above box`() {
        // 1. Clean SSB squat (wrists 15 cm forward on handles, shoulder yoke over midfoot) -> 0 faults!
        val (smCleanSsb, clsCleanSsb) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, repCount = 3)
        )
        val cleanSsbEval = RulesEngine.evaluateSet(
            reps = smCleanSsb.snapshot().completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            variant = clsCleanSsb.detectedVariant
        )
        assertTrue(
            "Clean SSB set must produce zero faults, got ${cleanSsbEval.repEvaluations.flatMap { it.faults }}",
            cleanSsbEval.repEvaluations.all { it.faults.isEmpty() }
        )

        // Genuine forward yoke drift (+8 cm) on SSB still triggers SQ-3!
        val (smDriftSsb, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.SSB,
                repCount = 2,
                injectedFaults = listOf(FaultInjection("SQ-3", 8.5, setOf(2)))
            )
        )
        val driftSsbEval = RulesEngine.evaluateSet(
            reps = smDriftSsb.snapshot().completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            variant = LiftVariant.SSB
        )
        assertFalse(driftSsbEval.repEvaluations[0].faults.any { it.faultId == "SQ-3" })
        assertTrue(driftSsbEval.repEvaluations[1].faults.any { it.faultId == "SQ-3" })

        // 2. Box Squat onto a parallel box (0.5 cm below knee < 2.0 cm competition depth) with Rep 3 cut 6 cm high (-5.5 cm)
        val (smBox, clsBox) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.BOX_SSB,
                repCount = 4,
                injectedFaults = listOf(FaultInjection("SQ-1", -5.5, setOf(3)))
            )
        )
        assertEquals(LiftVariant.BOX_SSB, clsBox.detectedVariant)
        val boxEval = RulesEngine.evaluateSet(
            reps = smBox.snapshot().completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            squatDepthMode = SquatDepthMode.COMPETITION,
            variant = clsBox.detectedVariant,
            estimatedBoxDepthBelowKneeCm = clsBox.estimatedBoxDepthBelowKneeCm,
            thresholds = PHONE_DEPTH_ON // DPT-1: the box's missed touch is the phone's depth reading
        )
        // Reps 1, 2, 4 touched the parallel box -> ZERO SQ-1 false positives! Rep 3 stopped above the box -> SQ-1 flagged!
        assertFalse(boxEval.repEvaluations[0].faults.any { it.faultId == "SQ-1" })
        assertFalse(boxEval.repEvaluations[1].faults.any { it.faultId == "SQ-1" })
        assertTrue(boxEval.repEvaluations[2].faults.any { it.faultId == "SQ-1" })
        assertFalse(boxEval.repEvaluations[3].faults.any { it.faultId == "SQ-1" })
    }

    @Test
    fun `Front-Rear view detects 2D Knee Valgus (SQ-8) and Left vs Right Hip Shift (SQ-11) while Side view keeps them visual-only`() {
        // 1. Side view NEVER flags SQ-8 or SQ-11 from landmarks (PRD Section 0 #4)
        val (smSide, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                cameraViewAngle = CameraViewAngle.SIDE,
                repCount = 2
            )
        )
        val sideEval = RulesEngine.evaluateSet(
            reps = smSide.snapshot().completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.SIDE
        )
        assertTrue(sideEval.repEvaluations.none { r -> r.faults.any { it.faultId == "SQ-8" || it.faultId == "SQ-11" } })

        // 2. Front/Rear view with SQ-8 on Rep 2 and Left Hip Shift (+6 cm) on Rep 3
        val frontSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            injectedFaults = listOf(
                FaultInjection("SQ-8", 0.28, setOf(2)),
                FaultInjection("SQ-11", 6.0, setOf(3))
            )
        )
        val rawFront = SyntheticLiftGenerator.generateRawFrames(frontSpec)
        assertEquals(CameraViewAngle.FRONT_REAR, FramingEvaluator.classifyViewAngle(rawFront.first()))

        val (smFront, clsFront) = segmentAndClassify(frontSpec)
        assertEquals(CameraViewAngle.FRONT_REAR, clsFront.cameraViewAngle)
        assertEquals(3, smFront.snapshot().repCount)

        // Default (ADR 19 / M_CUE3): on-device SQ-11 is off by default and records SQ-11:hip_shift_not_measured
        val defaultFrontEval = RulesEngine.evaluateSet(
            reps = smFront.snapshot().completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        assertTrue(defaultFrontEval.repEvaluations.none { r -> r.faults.any { it.faultId == "SQ-11" } })
        assertTrue(
            defaultFrontEval.repEvaluations.all { r ->
                r.notEvaluated.any { it.faultId == "SQ-11" && it.reason == "hip_shift_not_measured" }
            }
        )

        // Opt-in (sq11PhoneHipShiftEnabled = 1.0): evaluates SQ-11 and preserves +cm = LEFT sign convention
        val hipShiftOn = ThresholdConfig.DEFAULTS.withOverride("sq11PhoneHipShiftEnabled", 1.0)
        val frontEval = RulesEngine.evaluateSet(
            reps = smFront.snapshot().completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            thresholds = hipShiftOn,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        // Rep 1 clean; sagittal checks recorded in notEvaluated with reason "front_rear_view"
        assertTrue(frontEval.repEvaluations[0].faults.isEmpty())
        assertTrue(frontEval.repEvaluations[0].notEvaluated.any { it.faultId == "SQ-3" && it.reason == "front_rear_view" })

        // Rep 2 flags SQ-8 (knee valgus)
        assertTrue(frontEval.repEvaluations[1].faults.any { it.faultId == "SQ-8" })

        // Rep 3 flags SQ-11 (+cm = anatomical LEFT shift)
        val rep3Shift = frontEval.repEvaluations[2].faults.firstOrNull { it.faultId == "SQ-11" }
        assertNotNull(rep3Shift)
        assertTrue(rep3Shift!!.measuredValue > 3.5)
        assertEquals(
            "Hips shifted toward your left side",
            FaultDisplayNames.directionalTitleFor("SQ-11", rep3Shift.measuredValue)
        )
        assertEquals(
            "Hips shifted toward your right side",
            FaultDisplayNames.directionalTitleFor("SQ-11", -5.2)
        )
        assertEquals("Hips rose faster than your chest", FaultDisplayNames.titleFor("SQ-2"))

        // Front-view FaultEvidenceCalculator generates measured geometric overlays for SQ-8 and SQ-11
        val bFrame = smFront.snapshot().completedReps[1].frames.let { it[it.size / 2] }
        val sq8Spec = FaultEvidenceCalculator.compute(
            faultId = "SQ-8",
            currentFrame = bFrame,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        assertFalse(sq8Spec.isVisualOnly)
        assertTrue(sq8Spec.arrows.isNotEmpty())

        val sq11Spec = FaultEvidenceCalculator.compute(
            faultId = "SQ-11",
            currentFrame = smFront.snapshot().completedReps[2].frames.let { it[it.size / 2] },
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        assertFalse(sq11Spec.isVisualOnly)
        assertTrue(sq11Spec.lines.isNotEmpty())
    }

    @Test
    fun `LiveCoachingSession Scenario S2 top-pause timing and Mode B live SQ-4 and SQ-5 eccentric cues`() {
        // 1. Mode B fast dive-bomb descent (0.35 s < 0.60 s) -> speaks "Control the descent." during eccentric
        val fastDescentFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                repCount = 2,
                interRepPauseSec = 1.2,
                injectedFaults = listOf(FaultInjection("SQ-5", 0.32, setOf(1)))
            )
        )
        val liveModeB = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            cueTimingMode = CueTimingMode.MODE_B,
            initialScalePxPerCm = 3.5,
            requireGreenFramingForAutoArm = false
        )
        val modeBUtterances = fastDescentFrames.flatMap { liveModeB.processFrame(it).utterancesToSpeak }
        assertTrue(
            "Expected Mode B live eccentric 'Control the descent.', got $modeBUtterances",
            modeBUtterances.any { it.text == "Control the descent." }
        )

        // 2. Scenario S2: Immediate touch-and-go descent (< 0.6 s top pause) suppresses between-rep speech onto rep card
        val touchAndGoHighFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                repCount = 2,
                lockoutHoldSec = 0.20,
                interRepPauseSec = 0.15,
                injectedFaults = listOf(FaultInjection("SQ-1", -3.0, setOf(1)))
            )
        )
        val liveNoPause = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            cueTimingMode = CueTimingMode.MODE_A,
            initialScalePxPerCm = 3.5,
            thresholds = PHONE_DEPTH_ON, // DPT-1: the rep card's depth cue needs the phone's reading
            requireGreenFramingForAutoArm = false
        )
        touchAndGoHighFrames.forEach { liveNoPause.processFrame(it) }
        val summary = liveNoPause.buildCompletedSetSummary()
        assertTrue("Rep 1 card must surface SQ-1 cue", summary.repCards.first().faultIds.contains("SQ-1"))
    }

    @Test
    fun `plate-occluded wrists and 45-degree rear-oblique squat count all reps without velocity spikes`() {
        // 1. 5-rep side-view squat with 45 lb bumper plate occluding wrists + single-frame shoulder jump
        val fiveRepSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 5,
            setupHoldSec = 0.35,
            interRepPauseSec = 0.35
        )
        val plateOccludedFrames = SyntheticLiftGenerator.generateRawFrames(fiveRepSpec).mapIndexed { i, f ->
            val lms = f.imageLandmarks.mapIndexed { lmIdx, lm ->
                when (lmIdx) {
                    LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index ->
                        lm.copy(visibility = 0.05) // Wrists blocked behind 45 lb plate
                    LandmarkIndex.LEFT_SHOULDER.index ->
                        if (i in listOf(42, 43)) lm.copy(y = 0.58) else lm // Plate edge snap
                    else -> lm
                }
            }
            f.copy(imageLandmarks = lms)
        }
        val locPlate = SetLocalizer.localizeAndSegment(
            rawFrames = plateOccludedFrames,
            liftType = LiftType.BACK_SQUAT,
            overrideScalePxPerCm = fiveRepSpec.scalePxPerCm
        )
        assertEquals(5, locPlate.stateMachineSnapshot.repCount)
        assertTrue(
            "All counted reps must have physically plausible concentric velocity (< 2.0 m/s)",
            locPlate.stateMachineSnapshot.completedReps.all { it.meanConcentricVelocityMpS in 0.15..1.90 && it.peakConcentricVelocityMpS <= 2.50 }
        )

        // 2. 3-rep 45-degree rear-oblique squat (wide-grip wrists flickering in & out + staggered ankle Y)
        val rearObliqueSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3
        )
        val rearObliqueFrames = SyntheticLiftGenerator.generateRawFrames(rearObliqueSpec).mapIndexed { idx, f ->
            val lms = f.imageLandmarks.mapIndexed { lmIdx, lm ->
                when (lmIdx) {
                    LandmarkIndex.LEFT_WRIST.index ->
                        lm.copy(x = 0.34, visibility = if (idx % 17 in 5..8) 0.85 else 0.10)
                    LandmarkIndex.RIGHT_WRIST.index ->
                        lm.copy(x = 0.66, visibility = if (idx % 19 in 10..14) 0.88 else 0.10)
                    LandmarkIndex.RIGHT_ANKLE.index ->
                        lm.copy(y = (lm.y + 0.06).coerceAtMost(0.95)) // 45-deg perspective foot stagger
                    else -> lm
                }
            }
            f.copy(imageLandmarks = lms)
        }
        assertEquals(CameraViewAngle.OBLIQUE, FramingEvaluator.classifyViewAngle(rearObliqueFrames.first()))
        val locOblique = SetLocalizer.localizeAndSegment(
            rawFrames = rearObliqueFrames,
            liftType = LiftType.BACK_SQUAT,
            overrideScalePxPerCm = rearObliqueSpec.scalePxPerCm
        )
        assertEquals(3, locOblique.stateMachineSnapshot.repCount)
        val roms = locOblique.stateMachineSnapshot.completedReps.map { it.romCm }
        assertTrue(
            "Oblique squat ROM must remain consistent across reps without wrist-anchor jumps: $roms",
            (roms.maxOrNull()!! - roms.minOrNull()!!) <= 5.0
        )
        val obliqueEval = RulesEngine.evaluateSet(
            reps = locOblique.stateMachineSnapshot.completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = locOblique.nearSide,
            scalePxPerCm = locOblique.scalePxPerCm,
            cameraViewAngle = CameraViewAngle.OBLIQUE,
            thresholds = PHONE_DEPTH_ON // DPT-1: with the reading on, an angled view is the reason depth is not checked
        )
        assertTrue(obliqueEval.repEvaluations.all { r -> r.notEvaluated.any { it.faultId == "SQ-1" && it.reason == "oblique_view" } })
        val kinPayload = com.example.formcoach.core.gemini.KinematicJsonBuilder.buildPayload(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            load = null,
            units = com.example.formcoach.core.config.LoadUnits.KG,
            nearSide = locOblique.nearSide,
            scalePxPerCm = locOblique.scalePxPerCm,
            poseFpsStats = com.example.formcoach.core.gemini.PoseFpsStats(30.0, 27.0),
            segmentedReps = locOblique.stateMachineSnapshot.completedReps,
            ruleEvaluation = obliqueEval,
            timeMapping = com.example.formcoach.core.time.RecordingTimeMapping(
                actualSyncTrimStartMs = 0L,
                storedClipDurationMs = 20_000L,
                restCompressionTable = com.example.formcoach.core.time.RestCompressionTable.identity(20_000L)
            )
        )
        assertTrue(
            "Flickering wide-grip wrists must never create horizontal bar-path loops or inflated drift",
            kinPayload.reps.all { it.maxHorizontalBarDeviationCm <= 6.0 }
        )

        // 3. Side-view 45 lb bumper-plate rim shoulder split + mirror pelvis-to-knee forward jump
        val sideMirrorSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 2
        )
        val sideMirrorFrames = SyntheticLiftGenerator.generateRawFrames(sideMirrorSpec).mapIndexed { idx, f ->
            // Inject front-rim L_SH jump (+32 cm toward toes) at Rep 1 bottom (62..69) and mirror hip-to-knee jump on Rep 2 bottom (175..181)
            val lms = f.imageLandmarks.mapIndexed { lmIdx, lm ->
                when {
                    idx in 62..69 && lmIdx == LandmarkIndex.LEFT_SHOULDER.index ->
                        lm.copy(x = (lm.x + 0.16).coerceIn(0.05, 0.95))
                    idx in 175..181 && (lmIdx == LandmarkIndex.LEFT_HIP.index || lmIdx == LandmarkIndex.RIGHT_HIP.index) ->
                        lm.copy(x = (lm.x + 0.18).coerceIn(0.05, 0.95))
                    idx in 175..181 && (lmIdx == LandmarkIndex.LEFT_SHOULDER.index || lmIdx == LandmarkIndex.RIGHT_SHOULDER.index) ->
                        lm.copy(x = (lm.x + 0.22).coerceIn(0.05, 0.95))
                    else -> lm
                }
            }
            f.copy(imageLandmarks = lms)
        }
        val locMirror = SetLocalizer.localizeAndSegment(
            rawFrames = sideMirrorFrames,
            liftType = LiftType.BACK_SQUAT,
            overrideScalePxPerCm = sideMirrorSpec.scalePxPerCm
        )
        val mirrorEval = RulesEngine.evaluateSet(
            reps = locMirror.stateMachineSnapshot.completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = locMirror.nearSide,
            scalePxPerCm = locMirror.scalePxPerCm
        )
        val mirrorPayload = com.example.formcoach.core.gemini.KinematicJsonBuilder.buildPayload(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            load = null,
            units = com.example.formcoach.core.config.LoadUnits.KG,
            nearSide = locMirror.nearSide,
            scalePxPerCm = locMirror.scalePxPerCm,
            poseFpsStats = com.example.formcoach.core.gemini.PoseFpsStats(30.0, 27.0),
            segmentedReps = locMirror.stateMachineSnapshot.completedReps,
            ruleEvaluation = mirrorEval,
            timeMapping = com.example.formcoach.core.time.RecordingTimeMapping(
                actualSyncTrimStartMs = 0L,
                storedClipDurationMs = 16_000L,
                restCompressionTable = com.example.formcoach.core.time.RestCompressionTable.identity(16_000L)
            )
        )
        assertTrue(
            "45 lb plate rim & mirror jumps must be rejected from horizontal bar drift: ${mirrorPayload.reps.map { it.maxHorizontalBarDeviationCm }}",
            mirrorPayload.reps.all { it.maxHorizontalBarDeviationCm <= 6.0 }
        )
    }

    @Test
    fun `occluded side-view wrists and behind-torso elbows do not trigger false SSB while real side-view SSB and user picks stay intact`() {
        val baseSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, repCount = 2)
        val rawSsbFrames = SyntheticLiftGenerator.generateRawFrames(baseSpec)
        val smoother = PoseFrameSmoother(ThresholdConfig.DEFAULTS)
        val cleanSsbFrames = rawSsbFrames.map { smoother.smooth(it) }

        // 1. Low pose coverage (25% < sqSsbMinPoseCoverage 0.50, like rack-occluded straight-bar set 114 at 23%)
        val occludedCoverageFrames = cleanSsbFrames.mapIndexed { idx, f ->
            if (idx % 4 == 0) f else f.copy(numPosesDetected = 0)
        }
        val lowCovRes = SquatVariantClassifier.classify(
            frames = occludedCoverageFrames,
            completedReps = emptyList(),
            nearSide = baseSpec.nearSide,
            scalePxPerCm = baseSpec.scalePxPerCm
        )
        assertEquals(CameraViewAngle.SIDE, lowCovRes.cameraViewAngle)
        assertFalse("Low pose coverage must not infer SSB", lowCovRes.isSsbDetected)
        assertEquals(LiftVariant.HIGH_BAR, lowCovRes.detectedVariant)
        assertEquals(null, lowCovRes.medianForwardHandOffsetCm)

        // User-picked SSB is preserved even when pose coverage is low
        val lowCovUserSsb = SquatVariantClassifier.classify(
            frames = occludedCoverageFrames,
            completedReps = emptyList(),
            nearSide = baseSpec.nearSide,
            scalePxPerCm = baseSpec.scalePxPerCm,
            fallbackVariant = LiftVariant.SSB
        )
        assertTrue(lowCovUserSsb.isSsbDetected)
        assertEquals(LiftVariant.SSB, lowCovUserSsb.detectedVariant)

        // Lowering the named sqSsbMinPoseCoverage threshold enables detection on the same clip (with opt-in phone auto-detect on)
        val relaxedCov = ThresholdConfig.fromMap(
            PHONE_SQUAT_VARIANT_AUTO_ON.toMap() + ("sqSsbMinPoseCoverage" to 0.20)
        )
        val relaxedCovRes = SquatVariantClassifier.classify(
            frames = occludedCoverageFrames,
            completedReps = emptyList(),
            nearSide = baseSpec.nearSide,
            scalePxPerCm = baseSpec.scalePxPerCm,
            thresholds = relaxedCov
        )
        assertTrue(relaxedCovRes.isSsbDetected)
        assertEquals(LiftVariant.SSB, relaxedCovRes.detectedVariant)

        // 2. Full pose coverage, but near-side wrist hidden on 55% of frames (45% < sqSsbMinNearWristVisibleFraction 0.60)
        // while far-side wrist remains visible (so barProxy would still emit points).
        val nearWristIdx = LandmarkIndex.LEFT_WRIST.index
        val farWristIdx = LandmarkIndex.RIGHT_WRIST.index
        val hiddenNearWristFrames = cleanSsbFrames.mapIndexed { idx, f ->
            val nearVis = if (idx % 20 < 9) 0.95 else 0.15 // 45% visible
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                when (i) {
                    nearWristIdx -> lm.copy(visibility = nearVis)
                    farWristIdx -> lm.copy(visibility = 0.95)
                    else -> lm
                }
            })
        }
        val hiddenNearRes = SquatVariantClassifier.classify(
            frames = hiddenNearWristFrames,
            completedReps = emptyList(),
            nearSide = baseSpec.nearSide,
            scalePxPerCm = baseSpec.scalePxPerCm,
            thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
        )
        assertFalse("Occluded near-side wrist must not infer SSB", hiddenNearRes.isSsbDetected)
        assertEquals(LiftVariant.HIGH_BAR, hiddenNearRes.detectedVariant)
        assertEquals(null, hiddenNearRes.medianForwardHandOffsetCm)

        val relaxedWristVis = ThresholdConfig.fromMap(
            PHONE_SQUAT_VARIANT_AUTO_ON.toMap() + ("sqSsbMinNearWristVisibleFraction" to 0.40)
        )
        assertTrue(
            SquatVariantClassifier.classify(
                frames = hiddenNearWristFrames,
                completedReps = emptyList(),
                nearSide = baseSpec.nearSide,
                scalePxPerCm = baseSpec.scalePxPerCm,
                thresholds = relaxedWristVis
            ).isSsbDetected
        )

        // Real SSB with 75% near-side wrist visibility (>= 0.60, matching real side-view SSB) still detects SSB
        val partialRealSsbFrames = cleanSsbFrames.mapIndexed { idx, f ->
            val nearVis = if (idx % 4 != 0) 0.95 else 0.15 // 75% visible
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                if (i == nearWristIdx) lm.copy(visibility = nearVis) else lm
            })
        }
        assertTrue(
            SquatVariantClassifier.classify(
                frames = partialRealSsbFrames,
                completedReps = emptyList(),
                nearSide = baseSpec.nearSide,
                scalePxPerCm = baseSpec.scalePxPerCm,
                thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
            ).isSsbDetected
        )

        // 3. Straight-bar elbow posture (elbows 22 cm behind shoulder < sqSsbMinElbowForwardOffsetCm -15 cm)
        // rejects SSB even when wrist landmarks read forward of shoulders.
        val shiftBehindNorm = (22.0 * baseSpec.scalePxPerCm) / baseSpec.frameWidthPx
        val behindElbowFrames = cleanSsbFrames.map { f ->
            val shX = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER).x
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                if (i == LandmarkIndex.LEFT_ELBOW.index || i == LandmarkIndex.RIGHT_ELBOW.index) {
                    lm.copy(x = (shX - shiftBehindNorm).coerceIn(0.02, 0.98))
                } else {
                    lm
                }
            })
        }
        val behindElbowRes = SquatVariantClassifier.classify(
            frames = behindElbowFrames,
            completedReps = emptyList(),
            nearSide = baseSpec.nearSide,
            scalePxPerCm = baseSpec.scalePxPerCm,
            thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
        )
        assertNotNull(behindElbowRes.medianForwardHandOffsetCm)
        assertTrue(behindElbowRes.medianForwardHandOffsetCm!! >= ThresholdConfig.DEFAULTS.sqSsbMinForwardHandOffsetCm)
        assertFalse("Elbows far behind torso must reject SSB", behindElbowRes.isSsbDetected)
        assertEquals(LiftVariant.HIGH_BAR, behindElbowRes.detectedVariant)

        val relaxedElbow = ThresholdConfig.fromMap(
            PHONE_SQUAT_VARIANT_AUTO_ON.toMap() + ("sqSsbMinElbowForwardOffsetCm" to -30.0)
        )
        assertTrue(
            SquatVariantClassifier.classify(
                frames = behindElbowFrames,
                completedReps = emptyList(),
                nearSide = baseSpec.nearSide,
                scalePxPerCm = baseSpec.scalePxPerCm,
                thresholds = relaxedElbow
            ).isSsbDetected
        )

        // Real SSB with elbows slightly behind shoulders (-5 cm >= -15 cm) still detects SSB
        val slightBackNorm = (5.0 * baseSpec.scalePxPerCm) / baseSpec.frameWidthPx
        val slightBackElbowFrames = cleanSsbFrames.map { f ->
            val shX = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER).x
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                if (i == LandmarkIndex.LEFT_ELBOW.index || i == LandmarkIndex.RIGHT_ELBOW.index) {
                    lm.copy(x = (shX - slightBackNorm).coerceIn(0.02, 0.98))
                } else {
                    lm
                }
            })
        }
        assertTrue(
            SquatVariantClassifier.classify(
                frames = slightBackElbowFrames,
                completedReps = emptyList(),
                nearSide = baseSpec.nearSide,
                scalePxPerCm = baseSpec.scalePxPerCm,
                thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
            ).isSsbDetected
        )

        // 4. Named thresholds round-trip and appear in Settings descriptors under Back Squat (Section 0 #3)
        val roundTripped = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + mapOf(
                "sqSsbMinPoseCoverage" to 0.55,
                "sqSsbMinNearWristVisibleFraction" to 0.65,
                "sqSsbMinElbowForwardOffsetCm" to -12.0
            )
        )
        assertEquals(0.55, roundTripped.sqSsbMinPoseCoverage, 1e-6)
        assertEquals(0.65, roundTripped.sqSsbMinNearWristVisibleFraction, 1e-6)
        assertEquals(-12.0, roundTripped.sqSsbMinElbowForwardOffsetCm, 1e-6)
        val byKey = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        assertEquals("Back Squat", byKey["sqSsbMinPoseCoverage"]?.section)
        assertEquals("Back Squat", byKey["sqSsbMinNearWristVisibleFraction"]?.section)
        assertEquals("Back Squat", byKey["sqSsbMinElbowForwardOffsetCm"]?.section)
    }

    @Test
    fun `reconcileWithModelVariant lets explicit AI straight-bar verdict clear false kinematic SSB while keeping generic box and user pins`() {
        val (_, ssbCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, repCount = 2)
        )
        assertTrue(ssbCls.isSsbDetected)
        val (_, boxSsbCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.BOX_SSB, repCount = 3)
        )
        assertTrue(boxSsbCls.isSsbDetected && boxSsbCls.isBoxSquatDetected)
        val (_, highCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
        )
        assertFalse(highCls.isSsbDetected)

        // Explicit straight-bar AI verdicts clear a false kinematic SSB guess (still honoring Low Bar = user-pick only)
        assertEquals(
            LiftVariant.HIGH_BAR,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "LOW_BAR", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.HIGH_BAR,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "HIGH_BAR", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.BOX_BARBELL,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "BOX_BARBELL", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.BOX_BARBELL,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "straight box squat", userPinnedVariant = false)
        )
        // Kinematic box + false kinematic SSB cleared by AI straight-bar verdict -> BOX_BARBELL
        assertEquals(
            LiftVariant.BOX_BARBELL,
            SquatVariantClassifier.reconcileWithModelVariant(boxSsbCls, "HIGH_BAR", userPinnedVariant = false)
        )
        // End-to-end via VariantReconciler (the entry point used by OfflinePosePass)
        assertEquals(
            LiftVariant.HIGH_BAR,
            com.example.formcoach.core.state.VariantReconciler.reconcile(
                liftType = LiftType.BACK_SQUAT,
                currentVariant = LiftVariant.SSB,
                modelDetectedVariantRaw = "LOW_BAR",
                userPinnedVariant = false,
                squatClassification = ssbCls
            )
        )

        // Explicit AI SSB verdicts turn straight-bar kinematic guess into SSB / BOX_SSB
        assertEquals(
            LiftVariant.SSB,
            SquatVariantClassifier.reconcileWithModelVariant(highCls, "SSB", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.SSB,
            SquatVariantClassifier.reconcileWithModelVariant(highCls, "Safety Squat Bar", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.BOX_SSB,
            SquatVariantClassifier.reconcileWithModelVariant(highCls, "BOX_SSB", userPinnedVariant = false)
        )

        // Generic "box squat" without bar type preserves kinematic SSB; offline (null) preserves kinematic SSB
        assertEquals(
            LiftVariant.BOX_SSB,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "box squat", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.SSB,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, null, userPinnedVariant = false)
        )

        // User-pinned SSB is never cleared by AI straight-bar verdict
        assertEquals(
            LiftVariant.SSB,
            SquatVariantClassifier.reconcileWithModelVariant(ssbCls, "HIGH_BAR", userPinnedVariant = true, pinnedVariant = LiftVariant.SSB)
        )
    }
}
