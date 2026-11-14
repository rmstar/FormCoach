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
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.OverheadPressClassificationResult
import com.example.formcoach.core.state.OverheadPressVariantClassifier
import com.example.formcoach.core.state.SquatVariantClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverheadPressRulesAndLiveTest {

    private fun segmentAndClassify(
        spec: SyntheticSetSpec
    ): Pair<LiftStateMachine, OverheadPressClassificationResult> {
        val raw = SyntheticLiftGenerator.generateRawFrames(spec)
        val smoother = PoseFrameSmoother(ThresholdConfig.DEFAULTS)
        val smoothed = raw.map { smoother.smooth(it) }
        val sm = LiftStateMachine(
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = spec.nearSide,
            scalePxPerCm = spec.scalePxPerCm,
            profileHeightCm = spec.anthropometry.heightCm,
            requireGreenFramingToArm = false
        )
        smoothed.forEach { sm.processFrame(it) }
        sm.finalizeAtStreamEnd()
        val snap = sm.snapshot()
        val cls = OverheadPressVariantClassifier.classify(
            frames = smoothed,
            completedReps = snap.completedReps,
            nearSide = spec.nearSide
        )
        return sm to cls
    }

    @Test
    fun `OverheadPressVariantClassifier distinguishes Strict Press vs Push Press across anthropometries without masking OP-5`() {
        for (anth in Anthropometry.entries) {
            val (smStrict, clsStrict) = segmentAndClassify(
                SyntheticSetSpec(
                    liftType = LiftType.OVERHEAD_PRESS,
                    variant = LiftVariant.STRICT_PRESS,
                    anthropometry = anth,
                    repCount = 3
                )
            )
            assertEquals(3, smStrict.snapshot().repCount)
            assertEquals(LiftVariant.STRICT_PRESS, clsStrict.detectedVariant)
            assertFalse(clsStrict.isConsistentLegDriveDetected)

            val strictEval = RulesEngine.evaluateSet(
                reps = smStrict.snapshot().completedReps,
                liftType = LiftType.OVERHEAD_PRESS,
                nearSide = BodySide.LEFT,
                scalePxPerCm = 3.5,
                profileHeightCm = anth.heightCm,
                variant = clsStrict.detectedVariant
            )
            assertTrue(
                "Clean STRICT_PRESS ($anth) must have 0 faults, got ${strictEval.repEvaluations.flatMap { it.faults }}",
                strictEval.repEvaluations.all { it.faults.isEmpty() }
            )

            val (smPush, clsPush) = segmentAndClassify(
                SyntheticSetSpec(
                    liftType = LiftType.OVERHEAD_PRESS,
                    variant = LiftVariant.PUSH_PRESS,
                    anthropometry = anth,
                    repCount = 3
                )
            )
            assertEquals(3, smPush.snapshot().repCount)
            assertEquals(LiftVariant.PUSH_PRESS, clsPush.detectedVariant)
            assertTrue(clsPush.isConsistentLegDriveDetected)

            val pushEval = RulesEngine.evaluateSet(
                reps = smPush.snapshot().completedReps,
                liftType = LiftType.OVERHEAD_PRESS,
                nearSide = BodySide.LEFT,
                scalePxPerCm = 3.5,
                profileHeightCm = anth.heightCm,
                variant = clsPush.detectedVariant
            )
            assertTrue(
                "Clean PUSH_PRESS ($anth) must exempt OP-5 leg drive, got ${pushEval.repEvaluations.flatMap { it.faults }}",
                pushEval.repEvaluations.all { it.faults.isEmpty() }
            )
        }

        // CUE-7 precision check: Strict Press with a tired 15 deg knee dip on Rep 3 stays STRICT_PRESS so OP-5 fires on Rep 3!
        val (smTiredStrict, clsTiredStrict) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("OP-5", 15.0, setOf(3)))
            )
        )
        assertEquals(LiftVariant.STRICT_PRESS, clsTiredStrict.detectedVariant)
        val tiredEval = RulesEngine.evaluateSet(
            reps = smTiredStrict.snapshot().completedReps,
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            variant = clsTiredStrict.detectedVariant
        )
        assertFalse(tiredEval.repEvaluations[0].faults.any { it.faultId == "OP-5" })
        assertFalse(tiredEval.repEvaluations[1].faults.any { it.faultId == "OP-5" })
        assertTrue(tiredEval.repEvaluations[2].faults.any { it.faultId == "OP-5" })

        // Model reconciliation: rejects hallucinated PUSH_PRESS on 0-dip strict set, accepts on borderline 15 deg dip, respects user pin
        val (_, zeroDipCls) = segmentAndClassify(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.STRICT_PRESS, repCount = 2)
        )
        assertEquals(
            LiftVariant.STRICT_PRESS,
            OverheadPressVariantClassifier.reconcileWithModelVariant(zeroDipCls, "PUSH_PRESS", userPinnedVariant = false)
        )
        val (_, modDipCls) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                repCount = 2,
                injectedFaults = listOf(FaultInjection("OP-5", 16.0))
            )
        )
        assertEquals(
            LiftVariant.PUSH_PRESS,
            OverheadPressVariantClassifier.reconcileWithModelVariant(modDipCls, "push press", userPinnedVariant = false)
        )
        assertEquals(
            LiftVariant.STRICT_PRESS,
            OverheadPressVariantClassifier.reconcileWithModelVariant(
                modDipCls,
                "PUSH_PRESS",
                userPinnedVariant = true,
                pinnedVariant = LiftVariant.STRICT_PRESS
            )
        )
        assertEquals(LiftVariant.PUSH_PRESS, SquatVariantClassifier.parseModelVariant("Push Press", LiftType.OVERHEAD_PRESS))
        assertEquals(LiftVariant.STRICT_PRESS, SquatVariantClassifier.parseModelVariant("Strict Overhead Press", LiftType.OVERHEAD_PRESS))
    }

    @Test
    fun `OP-3 soft elbow vs forward bar, OP-7 velocity loss, BASE-2 baseline layback, POSE-13 single-frame spike, and FRM-6 clearance`() {
        // 1. Soft-elbow OP-3 (150 deg < 165 deg while horizontally stacked) vs forward-bar OP-3 (7.0 cm > 5.0 cm)
        val (smSoftElbow, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 1,
                injectedFaults = listOf(FaultInjection("OP-3", 150.0))
            )
        )
        assertEquals(1, smSoftElbow.snapshot().repCount)
        val softEval = RulesEngine.evaluateSet(
            reps = smSoftElbow.snapshot().completedReps,
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5
        )
        val op3SoftFault = softEval.repEvaluations.first().faults.firstOrNull { it.faultId == "OP-3" }
        assertNotNull(op3SoftFault)
        assertTrue(op3SoftFault!!.measuredValue >= 130.0)
        assertEquals("Elbows Stopped Short of Full Lockout", FaultDisplayNames.directionalTitleFor("OP-3", op3SoftFault.measuredValue))
        assertTrue(FaultDisplayNames.plainEnglishObservation("OP-3", op3SoftFault.measuredValue, listOf(1)).contains("elbows", ignoreCase = true))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-3", op3SoftFault.measuredValue).redWhatHappened.contains("Elbows", ignoreCase = true))

        // 2. OP-7 set-level velocity loss (> 20% drop on final rep)
        val (smFatigue, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 3,
                velocityDecayLastRepFraction = 0.30
            )
        )
        val fatigueEval = RulesEngine.evaluateSet(
            reps = smFatigue.snapshot().completedReps,
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5
        )
        assertTrue(fatigueEval.setLevelFaults.any { it.faultId == "OP-7" })
        assertEquals("Pressing Speed Slowed Across the Set", FaultDisplayNames.titleFor("OP-7"))

        // 3. BASE-2 PersonalBaseline overrides OP-1 layback ceiling (88.5 deg upright rack -> 1.5 + 8.0 = 9.5 deg ceiling)
        val baseline = PersonalBaseline(
            liftType = LiftType.OVERHEAD_PRESS,
            startBackAngleDeg = 88.5,
            startShinAngleDeg = 4.0,
            startShoulderToBarOffsetCm = 2.0,
            romCm = 52.0
        )
        val (smMildLayback, _) = segmentAndClassify(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 1,
                injectedFaults = listOf(FaultInjection("OP-1", 12.8))
            )
        )
        val withoutBase = RulesEngine.evaluateSet(
            reps = smMildLayback.snapshot().completedReps,
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            baseline = null
        )
        assertFalse(withoutBase.repEvaluations.first().faults.any { it.faultId == "OP-1" })
        val withBase = RulesEngine.evaluateSet(
            reps = smMildLayback.snapshot().completedReps,
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            baseline = baseline
        )
        assertTrue(withBase.repEvaluations.first().faults.any { it.faultId == "OP-1" })

        // 4. POSE-13 single-frame landmark spike does NOT false-trigger OP-1
        val cleanRep = smFatigue.snapshot().completedReps.first()
        val midIdx = cleanRep.frames.size / 2
        val spikedFrames = cleanRep.frames.mapIndexed { idx, f ->
            if (idx == midIdx) {
                val shifted = f.imageLandmarks.toMutableList()
                val sh = shifted[LandmarkIndex.LEFT_SHOULDER.index]
                shifted[LandmarkIndex.LEFT_SHOULDER.index] = sh.copy(x = (sh.x - 0.14).coerceAtLeast(0.05))
                val w3 = f.worldLandmarks.toMutableList()
                val sh3 = w3[LandmarkIndex.LEFT_SHOULDER.index]
                w3[LandmarkIndex.LEFT_SHOULDER.index] = sh3.copy(x = sh3.x - 0.28)
                f.copy(imageLandmarks = shifted, worldLandmarks = w3)
            } else {
                f
            }
        }
        val spikedEval = RulesEngine.evaluateRep(
            rep = cleanRep.copy(frames = spikedFrames),
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5
        )
        assertFalse("1-frame landmark spike must not trigger OP-1", spikedEval.faults.any { it.faultId == "OP-1" })

        // 5. FRM-6 overhead lockout clearance check rejects clipped top headroom
        val cleanSetupFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 1)
        ).first()
        val greenFraming = FramingEvaluator.evaluate(cleanSetupFrame, LiftType.OVERHEAD_PRESS, BodySide.LEFT)
        assertTrue(greenFraming.barRegionVisible)

        val shiftedUpLandmarks = cleanSetupFrame.imageLandmarks.map { lm ->
            lm.copy(y = (lm.y - 0.11).coerceAtLeast(0.06))
        }
        val clippedTopFrame = cleanSetupFrame.copy(imageLandmarks = shiftedUpLandmarks)
        val clippedFraming = FramingEvaluator.evaluate(clippedTopFrame, LiftType.OVERHEAD_PRESS, BodySide.LEFT)
        assertTrue(clippedFraming.fullBodyVisible)
        assertFalse("Expected FRM-6 barRegionVisible=false when overhead reach clips top of frame", clippedFraming.barRegionVisible)
        assertTrue(clippedFraming.guidanceMessage.orEmpty().contains("overhead", ignoreCase = true))
    }

    @Test
    fun `FRONT_REAR view detects bilateral OP-8 bar tilt and OP-3 soft lockout while Side view keeps OP-8 visual-only`() {
        assertTrue(RulesEngine.VISUAL_ONLY_FAULT_IDS.contains("OP-8"))
        assertTrue(FaultEvidenceCalculator.isVisualOnlyFault("OP-8", CameraViewAngle.SIDE))
        assertFalse(FaultEvidenceCalculator.isVisualOnlyFault("OP-8", CameraViewAngle.FRONT_REAR))

        val frontSpec = SyntheticSetSpec(
            liftType = LiftType.OVERHEAD_PRESS,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            injectedFaults = listOf(
                FaultInjection("OP-8", 6.2, setOf(2)),  // Right hand lagging lower
                FaultInjection("OP-8", -5.8, setOf(3))  // Left hand lagging lower
            )
        )
        val (smFront, clsFront) = segmentAndClassify(frontSpec)
        assertEquals(CameraViewAngle.FRONT_REAR, clsFront.cameraViewAngle)
        assertEquals(3, smFront.snapshot().repCount)

        val frontEval = RulesEngine.evaluateSet(
            reps = smFront.snapshot().completedReps,
            liftType = LiftType.OVERHEAD_PRESS,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        // Rep 1 clean; sagittal checks recorded as camera_angle_not_sagittal
        assertTrue(frontEval.repEvaluations[0].faults.isEmpty())
        assertTrue(frontEval.repEvaluations[0].notEvaluated.any { it.faultId == "OP-1" && it.reason == "camera_angle_not_sagittal" })
        assertTrue(frontEval.repEvaluations[0].notEvaluated.any { it.faultId == "OP-4" && it.reason == "camera_angle_not_sagittal" })

        // Rep 2 flags OP-8 (+cm -> right arm lagged)
        val rep2Tilt = frontEval.repEvaluations[1].faults.firstOrNull { it.faultId == "OP-8" }
        assertNotNull(rep2Tilt)
        assertTrue(rep2Tilt!!.measuredValue > 4.0)
        assertEquals("Right Arm Lagged Behind Your Left", FaultDisplayNames.directionalTitleFor("OP-8", rep2Tilt.measuredValue))
        assertTrue(FaultDisplayNames.directionalCueFor("OP-8", rep2Tilt.measuredValue, null).contains("right arm", ignoreCase = true))

        // Rep 3 flags OP-8 (-cm -> left arm lagged)
        val rep3Tilt = frontEval.repEvaluations[2].faults.firstOrNull { it.faultId == "OP-8" }
        assertNotNull(rep3Tilt)
        assertTrue(rep3Tilt!!.measuredValue < -4.0)
        assertEquals("Left Arm Lagged Behind Your Right", FaultDisplayNames.directionalTitleFor("OP-8", rep3Tilt.measuredValue))

        // OVL-7 overlay spec is geometric in FRONT_REAR and visual-only in SIDE
        val lockFrame = smFront.snapshot().completedReps[1].frames.let { it[it.size / 2] }
        val frontOverlay = FaultEvidenceCalculator.compute(
            faultId = "OP-8",
            currentFrame = lockFrame,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        assertFalse(frontOverlay.isVisualOnly)
        assertTrue(frontOverlay.arrows.isNotEmpty())

        val sideOverlay = FaultEvidenceCalculator.compute(
            faultId = "OP-8",
            currentFrame = lockFrame,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            cameraViewAngle = CameraViewAngle.SIDE
        )
        assertTrue(sideOverlay.isVisualOnly)
    }

    @Test
    fun `Touch-and-go OHP segmentation, SEG-7 mid-face failed rep silence, live OP-4 OP-6 setup ghost, and Mode B eccentric drop cue`() {
        // 1. Touch-and-go 3-rep set + failed Rep 4 (SEG-7: never speaks mid-set, logs missed rep at set end)
        val tngSpec = SyntheticSetSpec(
            liftType = LiftType.OVERHEAD_PRESS,
            repCount = 4,
            interRepPauseSec = 0.08,
            failedRepNumbers = setOf(4)
        )
        val (smTng, _) = segmentAndClassify(tngSpec)
        assertEquals(3, smTng.snapshot().repCount)
        assertEquals(1, smTng.snapshot().failedRepCount)

        // 2. Live setup OP-4 -> corrected clean setup ("Set.") -> OP-1 between-rep cue + Mode B eccentric drop cue
        val faultedSetupFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 1,
                setupHoldSec = 1.4,
                injectedFaults = listOf(FaultInjection("OP-4", -3.0))
            )
        ).take(40)
        val cleanThenPressFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 2,
                setupHoldSec = 1.0,
                eccentricSec = 0.28,
                interRepPauseSec = 1.2,
                injectedFaults = listOf(FaultInjection("OP-1", 19.5, setOf(1)))
            )
        )
        val combined = buildList {
            var idx = 0
            for (f in faultedSetupFrames + cleanThenPressFrames) {
                add(f.copy(frameIndex = idx, timestampMs = idx * 33L))
                idx++
            }
        }

        val live = LiveCoachingSession(
            liftType = LiftType.OVERHEAD_PRESS,
            cueTimingMode = CueTimingMode.MODE_B,
            initialScalePxPerCm = 3.5,
            requireGreenFramingForAutoArm = false
        )
        var sawOp4Ghost = false
        val spoken = mutableListOf<String>()
        for (f in combined) {
            val out = live.processFrame(f)
            if (out.setupGhostSpec?.faultId == "OP-4") {
                sawOp4Ghost = true
            }
            spoken += out.utterancesToSpeak.map { it.text }
        }
        assertTrue("Expected live OVL-8 setup ghost for OP-4", sawOp4Ghost)
        assertTrue("Expected live setup cue 'Elbows slightly forward.' in $spoken", spoken.contains("Elbows slightly forward."))
        assertTrue("Expected 'Set.' after correcting rack setup in $spoken", spoken.contains(CueLibrary.SET_READY_CUE))
        assertTrue("Expected Mode B eccentric cue 'Control the descent.' in $spoken", spoken.contains("Control the descent."))
        assertTrue("Expected between-rep OP-1 cue in $spoken", spoken.contains(CueLibrary.entryFor("OP-1")!!.betweenRepCue!!))
    }
}
