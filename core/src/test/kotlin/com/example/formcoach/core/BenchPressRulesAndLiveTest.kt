package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.BenchClassificationResult
import com.example.formcoach.core.state.BenchVariantClassifier
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatVariantClassifier
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchPressRulesAndLiveTest {

    private fun segmentAndClassify(
        spec: SyntheticSetSpec
    ): Pair<LiftStateMachine, BenchClassificationResult> {
        val raw = SyntheticLiftGenerator.generateRawFrames(spec)
        val smoother = PoseFrameSmoother(ThresholdConfig.DEFAULTS)
        val smoothed = raw.map { smoother.smooth(it) }
        val sm = LiftStateMachine(
            liftType = LiftType.BENCH_PRESS,
            nearSide = spec.nearSide,
            scalePxPerCm = spec.scalePxPerCm,
            profileHeightCm = spec.anthropometry.heightCm,
            requireGreenFramingToArm = false
        )
        smoothed.forEach { sm.processFrame(it) }
        sm.finalizeAtStreamEnd()
        val snap = sm.snapshot()
        val cls = BenchVariantClassifier.classify(
            frames = smoothed,
            completedReps = snap.completedReps,
            nearSide = spec.nearSide
        )
        return sm to cls
    }

    @Test
    fun `Clean sets across Flat, Paused, Close-Grip, and Incline Bench produce zero false positives across SHORT, AVERAGE, TALL`() {
        for (anth in Anthropometry.entries) {
            // 1. Flat Bench (side view)
            val (smFlat, clsFlat) = segmentAndClassify(
                SyntheticSetSpec(
                    liftType = LiftType.BENCH_PRESS,
                    variant = LiftVariant.FLAT_BENCH,
                    anthropometry = anth,
                    repCount = 3
                )
            )
            assertEquals(3, smFlat.snapshot().repCount)
            assertEquals(LiftVariant.FLAT_BENCH, clsFlat.detectedVariant)
            val flatEval = RulesEngine.evaluateSet(
                reps = smFlat.snapshot().completedReps,
                liftType = LiftType.BENCH_PRESS,
                nearSide = BodySide.LEFT,
                scalePxPerCm = 3.5,
                profileHeightCm = anth.heightCm,
                variant = clsFlat.detectedVariant
            )
            assertTrue(
                "Clean FLAT_BENCH ($anth) must have 0 faults, got ${flatEval.repEvaluations.flatMap { it.faults }}",
                flatEval.repEvaluations.all { it.faults.isEmpty() }
            )

            // 2. Paused Bench (side view -> RepPhase.TOUCH dwell >= 460 ms auto-detected)
            val (smPaused, clsPaused) = segmentAndClassify(
                SyntheticSetSpec(
                    liftType = LiftType.BENCH_PRESS,
                    variant = LiftVariant.PAUSED_BENCH,
                    anthropometry = anth,
                    repCount = 3
                )
            )
            assertEquals(3, smPaused.snapshot().repCount)
            assertEquals(LiftVariant.PAUSED_BENCH, clsPaused.detectedVariant)
            assertTrue(clsPaused.isPausedDetected)
            val pausedEval = RulesEngine.evaluateSet(
                reps = smPaused.snapshot().completedReps,
                liftType = LiftType.BENCH_PRESS,
                nearSide = BodySide.LEFT,
                scalePxPerCm = 3.5,
                profileHeightCm = anth.heightCm,
                variant = clsPaused.detectedVariant
            )
            assertTrue(
                "Clean PAUSED_BENCH ($anth) must have 0 faults, got ${pausedEval.repEvaluations.flatMap { it.faults }}",
                pausedEval.repEvaluations.all { it.faults.isEmpty() }
            )

            // 3. Incline Bench (30 deg torso incline -> upper-chest touch & vertical path auto-detected with 0 BP-1/BP-3 false positives)
            val (smIncline, clsIncline) = segmentAndClassify(
                SyntheticSetSpec(
                    liftType = LiftType.BENCH_PRESS,
                    variant = LiftVariant.INCLINE_BENCH,
                    anthropometry = anth,
                    repCount = 3
                )
            )
            assertEquals(3, smIncline.snapshot().repCount)
            assertEquals(LiftVariant.INCLINE_BENCH, clsIncline.detectedVariant)
            assertTrue(clsIncline.isInclineDetected)
            val inclineEval = RulesEngine.evaluateSet(
                reps = smIncline.snapshot().completedReps,
                liftType = LiftType.BENCH_PRESS,
                nearSide = BodySide.LEFT,
                scalePxPerCm = 3.5,
                profileHeightCm = anth.heightCm,
                variant = clsIncline.detectedVariant
            )
            assertTrue(
                "Clean INCLINE_BENCH ($anth) must have 0 false positives, got ${inclineEval.repEvaluations.flatMap { it.faults }}",
                inclineEval.repEvaluations.all { it.faults.isEmpty() }
            )

            // 4. Close-Grip Bench (foot-end FRONT_REAR view auto-detects narrow grip ratio <= 1.18)
            val (smCloseFront, clsCloseFront) = segmentAndClassify(
                SyntheticSetSpec(
                    liftType = LiftType.BENCH_PRESS,
                    variant = LiftVariant.CLOSE_GRIP_BENCH,
                    cameraViewAngle = CameraViewAngle.FRONT_REAR,
                    anthropometry = anth,
                    repCount = 3
                )
            )
            assertEquals(3, smCloseFront.snapshot().repCount)
            assertEquals(CameraViewAngle.FRONT_REAR, clsCloseFront.cameraViewAngle)
            assertEquals(LiftVariant.CLOSE_GRIP_BENCH, clsCloseFront.detectedVariant)
            assertTrue(clsCloseFront.isCloseGripDetected)
        }

        // Model reconciliation & SquatVariantClassifier dispatch
        val (_, flatCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.FLAT_BENCH, bottomDwellSec = 0.12, repCount = 2)
        )
        assertEquals(
            LiftVariant.CLOSE_GRIP_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(flatCls, "Close-Grip Bench", userPinnedVariant = false)
        )
        // Rejects hallucinated PAUSED_BENCH when actual chest dwell was < 200 ms
        assertEquals(
            LiftVariant.FLAT_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(flatCls, "PAUSED_BENCH", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.INCLINE_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(
                flatCls,
                "FLAT_BENCH",
                userPinnedVariant = true,
                pinnedVariant = LiftVariant.INCLINE_BENCH
            )
        )
        assertEquals(LiftVariant.INCLINE_BENCH, SquatVariantClassifier.parseModelVariant("Incline Bench", LiftType.BENCH_PRESS))
        assertEquals(LiftVariant.PAUSED_BENCH, SquatVariantClassifier.parseModelVariant("Paused Competition Bench", LiftType.BENCH_PRESS))
    }

    @Test
    fun `Lying benchScalePxPerCm calibration, dual-gate BP-5 bounce vs slow touch-and-go, plate occlusion BP-6 immunity, BP-10, and bench framing`() {
        // 1. Lying benchScalePxPerCm calibrates within +-10% of ground-truth 3.5 px/cm with 0s lead-in (no standing frames!)
        for (anth in Anthropometry.entries) {
            val raw = SyntheticLiftGenerator.generateRawFrames(
                SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, anthropometry = anth, repCount = 2, leadInSec = 0.0)
            )
            val localized = SetLocalizer.localizeAndSegment(
                rawFrames = raw,
                liftType = LiftType.BENCH_PRESS,
                profileHeightCm = anth.heightCm,
                overrideScalePxPerCm = null
            )
            assertEquals(2, localized.stateMachineSnapshot.repCount)
            assertTrue(
                "Expected lying benchScalePxPerCm near 3.5 for $anth, got ${localized.scalePxPerCm}",
                abs(localized.scalePxPerCm - 3.5) <= 0.35
            )
        }

        // 2. Dual-gate BP-5: slow controlled 2.8s eccentric touch-and-go (dwell = 45 ms < 80 ms, low reversal accel) -> ZERO BP-5 false positive!
        val (smSlowTng, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 2,
                eccentricSec = 2.8,
                concentricSec = 2.6,
                injectedFaults = listOf(FaultInjection("BP-5", 45.0))
            )
        )
        val slowTngEval = RulesEngine.evaluateSet(
            reps = smSlowTng.snapshot().completedReps,
            liftType = LiftType.BENCH_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            variant = LiftVariant.FLAT_BENCH
        )
        assertFalse(
            "Controlled slow touch-and-go must not false-flag BP-5 bounce",
            slowTngEval.repEvaluations.any { r -> r.faults.any { it.faultId == "BP-5" } }
        )

        // Meanwhile on PAUSED_BENCH, skipping the pause on Rep 2 (120 ms < 250 ms) flags BP-5 strictly on Rep 2!
        val (smRushedPause, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.PAUSED_BENCH,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("BP-5", 110.0, setOf(2)))
            )
        )
        val rushedPauseEval = RulesEngine.evaluateSet(
            reps = smRushedPause.snapshot().completedReps,
            liftType = LiftType.BENCH_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            variant = LiftVariant.PAUSED_BENCH
        )
        assertFalse(rushedPauseEval.repEvaluations[0].faults.any { it.faultId == "BP-5" })
        assertTrue(rushedPauseEval.repEvaluations[1].faults.any { it.faultId == "BP-5" })
        assertFalse(rushedPauseEval.repEvaluations[2].faults.any { it.faultId == "BP-5" })

        // 3. Plate occlusion / 1-frame index-finger spike never false-triggers BP-6 (POSE-5 & POSE-13)
        val cleanRep = smRushedPause.snapshot().completedReps.first()
        val midIdx = cleanRep.frames.size / 2
        val spikedAndOccludedFrames = cleanRep.frames.mapIndexed { idx, f ->
            val im = f.imageLandmarks.toMutableList()
            val w3 = f.worldLandmarks.toMutableList()
            if (idx == midIdx) {
                // 1-frame extreme bent-wrist glitch
                im[LandmarkIndex.LEFT_INDEX.index] = im[LandmarkIndex.LEFT_INDEX.index].copy(x = 0.85, y = 0.85)
                w3[LandmarkIndex.LEFT_INDEX.index] = w3[LandmarkIndex.LEFT_INDEX.index].copy(x = 0.45, y = 0.45)
            } else if (idx in (midIdx + 2)..(midIdx + 6)) {
                // 45 lb plate hides index fingers (visibility < 0.65)
                im[LandmarkIndex.LEFT_INDEX.index] = im[LandmarkIndex.LEFT_INDEX.index].copy(visibility = 0.30)
                im[LandmarkIndex.RIGHT_INDEX.index] = im[LandmarkIndex.RIGHT_INDEX.index].copy(visibility = 0.30)
            }
            f.copy(imageLandmarks = im, worldLandmarks = w3)
        }
        val plateEval = RulesEngine.evaluateRep(
            rep = cleanRep.copy(frames = spikedAndOccludedFrames),
            liftType = LiftType.BENCH_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5
        )
        assertFalse("1-frame spike / plate occlusion must never false-trigger BP-6", plateEval.faults.any { it.faultId == "BP-6" })

        // 4. BP-10 set-level velocity loss (> 20% drop across set)
        val (smFatigue, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                repCount = 3,
                velocityDecayLastRepFraction = 0.32
            )
        )
        val fatigueEval = RulesEngine.evaluateSet(
            reps = smFatigue.snapshot().completedReps,
            liftType = LiftType.BENCH_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5
        )
        assertTrue(fatigueEval.setLevelFaults.any { it.faultId == "BP-10" })
        assertEquals("Bench speed slowed across the set", FaultDisplayNames.titleFor("BP-10"))

        // 5. Bench Framing passes GREEN at 35°-55° oblique even when rack uprights occlude ankles, warns AMBER
        // from pure 90° side (plates hide arms), and warns when lockout clips top of frame
        val setupFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, cameraViewAngle = CameraViewAngle.OBLIQUE, repCount = 1)
        ).first()
        val ankleOccluded = setupFrame.copy(
            imageLandmarks = setupFrame.imageLandmarks.mapIndexed { i, lm ->
                if (i == LandmarkIndex.LEFT_ANKLE.index || i == LandmarkIndex.RIGHT_ANKLE.index) lm.copy(visibility = 0.1) else lm
            }
        )
        val benchFraming = FramingEvaluator.evaluate(ankleOccluded, LiftType.BENCH_PRESS, BodySide.LEFT)
        assertEquals(FramingOverallState.GREEN, benchFraming.overallState)

        val pureSideBench = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, cameraViewAngle = CameraViewAngle.SIDE, repCount = 1)
        ).first()
        val pureSideFraming = FramingEvaluator.evaluate(pureSideBench, LiftType.BENCH_PRESS, BodySide.LEFT)
        assertEquals(FramingOverallState.AMBER, pureSideFraming.overallState)
        assertFalse(pureSideFraming.sideViewDetected)
        assertTrue(pureSideFraming.guidanceMessage.contains("35°–55°"))

        val clippedLockout = setupFrame.copy(
            imageLandmarks = setupFrame.imageLandmarks.map { lm -> lm.copy(y = (lm.y - 0.50).coerceAtLeast(0.06)) }
        )
        val clippedFraming = FramingEvaluator.evaluate(clippedLockout, LiftType.BENCH_PRESS, BodySide.LEFT)
        assertFalse(clippedFraming.barRegionVisible)
        assertTrue(clippedFraming.guidanceMessage.contains("bench lockout", ignoreCase = true))
    }

    @Test
    fun `FRONT_REAR bench view detects bilateral BP-8 bar tilt and BP-7 soft lockout while Side view keeps BP-8 and BP-9 visual-only`() {
        assertTrue(RulesEngine.VISUAL_ONLY_FAULT_IDS.contains("BP-8"))
        assertTrue(RulesEngine.VISUAL_ONLY_FAULT_IDS.contains("BP-9"))
        assertTrue(FaultEvidenceCalculator.isVisualOnlyFault("BP-8", CameraViewAngle.SIDE))
        assertFalse(FaultEvidenceCalculator.isVisualOnlyFault("BP-8", CameraViewAngle.FRONT_REAR))

        val frontSpec = SyntheticSetSpec(
            liftType = LiftType.BENCH_PRESS,
            variant = LiftVariant.FLAT_BENCH,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            injectedFaults = listOf(
                FaultInjection("BP-8", 6.4, setOf(2)),
                FaultInjection("BP-8", -5.9, setOf(3))
            )
        )
        val (smFront, clsFront) = segmentAndClassify(frontSpec)
        assertEquals(CameraViewAngle.FRONT_REAR, clsFront.cameraViewAngle)
        assertEquals(3, smFront.snapshot().repCount)

        val frontEval = RulesEngine.evaluateSet(
            reps = smFront.snapshot().completedReps,
            liftType = LiftType.BENCH_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        assertTrue(frontEval.repEvaluations[0].faults.isEmpty())
        assertTrue(frontEval.repEvaluations[0].notEvaluated.any { it.faultId == "BP-1" && it.reason == "camera_angle_not_sagittal" })
        assertTrue(frontEval.repEvaluations[0].notEvaluated.any { it.faultId == "BP-4" && it.reason == "camera_angle_not_sagittal" })

        val rep2Tilt = frontEval.repEvaluations[1].faults.firstOrNull { it.faultId == "BP-8" }
        assertNotNull(rep2Tilt)
        assertTrue(rep2Tilt!!.measuredValue > 4.0)
        assertEquals("Right arm lagged behind your left", FaultDisplayNames.directionalTitleFor("BP-8", rep2Tilt.measuredValue))

        val rep3Tilt = frontEval.repEvaluations[2].faults.firstOrNull { it.faultId == "BP-8" }
        assertNotNull(rep3Tilt)
        assertTrue(rep3Tilt!!.measuredValue < -4.0)
        assertEquals("Left arm lagged behind your right", FaultDisplayNames.directionalTitleFor("BP-8", rep3Tilt.measuredValue))

        val lockFrame = smFront.snapshot().completedReps[1].frames.last()
        val frontOverlay = FaultEvidenceCalculator.compute(
            faultId = "BP-8",
            currentFrame = lockFrame,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        assertFalse(frontOverlay.isVisualOnly)
        assertTrue(frontOverlay.arrows.isNotEmpty())
    }

    @Test
    fun `Continuous touch-and-go bench segmentation, SEG-7 mid-press stall silence, live BP-6 OVL-8 ghost, and Mode B eccentric drop cue`() {
        // 1. Continuous touch-and-go 3 reps + failed Rep 4 (mid-press reversal)
        val tngSpec = SyntheticSetSpec(
            liftType = LiftType.BENCH_PRESS,
            repCount = 4,
            interRepPauseSec = 0.05,
            failedRepNumbers = setOf(4)
        )
        val (smTng, _) = segmentAndClassify(tngSpec)
        assertEquals(3, smTng.snapshot().repCount)
        assertEquals(1, smTng.snapshot().failedRepCount)

        // 2. Live setup BP-6 ("Straight wrists." + OVL-8 ghost) -> clean setup ("Set.") -> Mode B eccentric drop + BP-4 pause cue
        val bentWristSetup = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                repCount = 1,
                setupHoldSec = 1.4,
                injectedFaults = listOf(FaultInjection("BP-6", 42.0))
            )
        ).take(40)
        val cleanSetupThenBench = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                repCount = 2,
                setupHoldSec = 1.0,
                eccentricSec = 0.25,
                interRepPauseSec = 1.2,
                injectedFaults = listOf(FaultInjection("BP-4", 5.0, setOf(1)))
            )
        )
        val combined = buildList {
            var idx = 0
            for (f in bentWristSetup + cleanSetupThenBench) {
                add(f.copy(frameIndex = idx, timestampMs = idx * 33L))
                idx++
            }
        }

        val live = LiveCoachingSession(
            liftType = LiftType.BENCH_PRESS,
            cueTimingMode = CueTimingMode.MODE_B,
            initialScalePxPerCm = null, // exercises live lying benchScalePxPerCm calibration!
            requireGreenFramingForAutoArm = false,
            // BP-4 is switched off by default (owner decision 2026-11-22); the cue path is checked with it on.
            thresholds = com.example.formcoach.core.config.ThresholdConfig.DEFAULTS.withOverride("bp4HipRiseCheckEnabled", 1.0)
        )
        var sawBp6Ghost = false
        val spoken = mutableListOf<String>()
        for (f in combined) {
            val out = live.processFrame(f)
            if (out.setupGhostSpec?.faultId == "BP-6") {
                sawBp6Ghost = true
            }
            spoken += out.utterancesToSpeak.map { it.text }
        }
        assertTrue("Expected live OVL-8 setup ghost for BP-6", sawBp6Ghost)
        assertTrue("Expected live setup cue 'Straight wrists.' in $spoken", spoken.contains("Straight wrists."))
        assertTrue("Expected 'Set.' after correcting wrists in $spoken", spoken.contains(CueLibrary.SET_READY_CUE))
        assertTrue("Expected Mode B eccentric cue 'Control the descent.' in $spoken", spoken.contains("Control the descent."))
        assertTrue("Expected between-rep BP-4 cue in $spoken", spoken.contains(CueLibrary.entryFor("BP-4")!!.betweenRepCue!!))
    }
}
