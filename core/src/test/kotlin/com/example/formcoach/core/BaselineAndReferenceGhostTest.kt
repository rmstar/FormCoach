package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.ReferenceRepGhostCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LiftStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineAndReferenceGhostTest {

    @Test
    fun `BASE-1 to BASE-3 calibration selects cleanest fastest rep, honors user pin, and round-trips JSON`() {
        // Rep 1: high squat (SQ-1, sev 2); Rep 2: clean; Rep 3: clean but slower concentric
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.SSB,
            repCount = 3,
            velocityDecayLastRepFraction = 0.25,
            injectedFaults = listOf(FaultInjection("SQ-1", -2.5, setOf(1)))
        )
        val smoother = PoseFrameSmoother()
        val smoothed = SyntheticLiftGenerator.generateRawFrames(spec).map { smoother.smooth(it) }
        val sm = LiftStateMachine(
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm,
            requireGreenFramingToArm = false
        )
        smoothed.forEach { sm.processFrame(it) }
        sm.finalizeAtStreamEnd()
        val reps = sm.snapshot().completedReps
        val setEval = RulesEngine.evaluateSet(
            reps = reps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm,
            variant = LiftVariant.SSB
        )

        // BASE-3: Rep 2 has 0 faults and higher velocity than Rep 3 -> auto-selected as best rep!
        assertEquals(2, setEval.bestRepNumber)

        val calibrated = BaselineCalculator.buildFromSet(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.SSB,
            reps = reps,
            repEvaluations = setEval.repEvaluations,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm
        )
        assertNotNull(calibrated)
        assertEquals(2, calibrated!!.referenceRepNumber)
        assertEquals(LiftVariant.SSB, calibrated.variant)
        assertTrue(calibrated.romCm > 25.0)

        // User pins Rep 3 explicitly -> overrides auto-selection
        val pinnedCal = BaselineCalculator.buildFromSet(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.SSB,
            reps = reps,
            repEvaluations = setEval.repEvaluations,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm,
            pinnedRepNumber = 3
        )
        assertEquals(3, pinnedCal!!.referenceRepNumber)

        // JSON serialization round-trip for Room BaselineEntity
        val anglesJson = BaselineCalculator.encodeStartAnglesJson(calibrated.startAngles)
        val seqJson = BaselineCalculator.encodeSequenceJson(calibrated.normalizedSequence)
        val restoredBaseline = BaselineCalculator.toPersonalBaselineFromStored(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.SSB,
            startAnglesJson = anglesJson,
            romCm = calibrated.romCm,
            referenceRepId = 42L
        )
        assertNotNull(restoredBaseline)
        assertEquals(LiftVariant.SSB, restoredBaseline!!.variant)
        assertEquals(calibrated.romCm, restoredBaseline.romCm, 1e-4)

        val restoredSeq = BaselineCalculator.decodeSequenceJson(seqJson)
        assertNotNull(restoredSeq)
        assertEquals(16, restoredSeq!!.eccentricSamples.size)
        assertEquals(16, restoredSeq.concentricSamples.size)
    }

    @Test
    fun `OVL-4 ReferenceRepGhostCalculator aligns phase-normalized slow vs fast reps anchored at the ankle and flags greater than 10 deg deviations`() {
        // Reference rep: clean 1.0s eccentric / 1.0s concentric AVERAGE lifter
        val refSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            anthropometry = Anthropometry.AVERAGE,
            eccentricSec = 1.0,
            concentricSec = 1.0,
            repCount = 1
        )
        val refFrames = SyntheticLiftGenerator.generateRawFrames(refSpec)
        val refSm = LiftStateMachine(LiftType.BACK_SQUAT, BodySide.LEFT, refSpec.scalePxPerCm, requireGreenFramingToArm = false)
        refFrames.forEach { refSm.processFrame(it) }
        refSm.finalizeAtStreamEnd()
        val refRep = refSm.snapshot().completedReps.first()
        val refSeq = ReferenceRepGhostCalculator.encodeReferenceSequence(
            rep = refRep,
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            nearSide = BodySide.LEFT
        )!!

        // Playing rep 1: clean slow tempo (2.4s eccentric, TALL lifter) -> phase-normalized ghost must still match (< 10 deg diff)!
        val slowTallSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            anthropometry = Anthropometry.TALL,
            eccentricSec = 2.4,
            concentricSec = 1.8,
            repCount = 1
        )
        val slowFrames = SyntheticLiftGenerator.generateRawFrames(slowTallSpec)
        val slowSm = LiftStateMachine(
            LiftType.BACK_SQUAT,
            BodySide.LEFT,
            slowTallSpec.scalePxPerCm,
            profileHeightCm = Anthropometry.TALL.heightCm,
            requireGreenFramingToArm = false
        )
        slowFrames.forEach { slowSm.processFrame(it) }
        slowSm.finalizeAtStreamEnd()
        val slowRep = slowSm.snapshot().completedReps.first()

        val midEccTs = (slowRep.phaseTimestamps.eccentricStartMs + (slowRep.phaseTimestamps.bottomMs ?: slowRep.phaseTimestamps.midPointMs)) / 2L
        val midEccFrame = slowRep.frames.minBy { kotlin.math.abs(it.timestampMs - midEccTs) }

        val cleanGhost = ReferenceRepGhostCalculator.computeGhost(
            currentFrame = midEccFrame,
            currentRep = slowRep,
            referenceSequence = refSeq,
            nearSide = BodySide.LEFT
        )
        assertNotNull(cleanGhost)
        assertEquals(0.5, cleanGhost!!.phaseFraction, 0.08)
        // Squat / deadlift ghosts are anchored at the ankle (feet don't move) so hip-height differences show
        val curAnkle = Geometry.effectiveJoint2D(
            midEccFrame,
            SideLandmarkIndices.ankle(BodySide.LEFT),
            SideLandmarkIndices.ankle(BodySide.RIGHT)
        )!!.normalizedPoint
        val ghostAnkle = cleanGhost.joints.first { it.jointName == "ankle" }.position
        assertEquals(curAnkle.x, ghostAnkle.x, 0.005)
        assertEquals(curAnkle.y, ghostAnkle.y, 0.005)
        // ...and for a clean rep at the same phase the ghost hip lands close to the lifter's hip
        val curHip = Geometry.effectiveJoint2D(
            midEccFrame,
            SideLandmarkIndices.hip(BodySide.LEFT),
            SideLandmarkIndices.hip(BodySide.RIGHT)
        )!!.normalizedPoint
        val ghostHip = cleanGhost.joints.first { it.jointName == "hip" }.position
        assertEquals(curHip.x, ghostHip.x, 0.03)
        assertEquals(curHip.y, ghostHip.y, 0.03)
        assertTrue("Clean slow rep should align closely with reference ghost, maxDiff=${cleanGhost.maxAngleDiffDeg}", cleanGhost.maxAngleDiffDeg <= 10.0)
        assertFalse(cleanGhost.joints.any { it.exceedsMargin })

        // Playing rep 2: severe good-morning hip shoot (SQ-2 = 2.4) -> torso/hip angle deviates > 10 deg -> highlighted!
        val faultySpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            repCount = 1,
            injectedFaults = listOf(FaultInjection("SQ-2", 2.4, setOf(1)))
        )
        val faultyFrames = SyntheticLiftGenerator.generateRawFrames(faultySpec)
        val faultySm = LiftStateMachine(LiftType.BACK_SQUAT, BodySide.LEFT, faultySpec.scalePxPerCm, requireGreenFramingToArm = false)
        faultyFrames.forEach { faultySm.processFrame(it) }
        faultySm.finalizeAtStreamEnd()
        val faultyRep = faultySm.snapshot().completedReps.first()
        val midConcTs = faultyRep.phaseTimestamps.concentricStartMs +
            ((faultyRep.phaseTimestamps.lockoutMs - faultyRep.phaseTimestamps.concentricStartMs) * 40L) / 100L
        val midConcFrame = faultyRep.frames.minBy { kotlin.math.abs(it.timestampMs - midConcTs) }

        val faultyGhost = ReferenceRepGhostCalculator.computeGhost(
            currentFrame = midConcFrame,
            currentRep = faultyRep,
            referenceSequence = refSeq,
            nearSide = BodySide.LEFT,
            thresholds = ThresholdConfig.DEFAULTS
        )
        assertNotNull(faultyGhost)
        assertTrue("Good-morning squat must exceed 10 deg ghost margin, got ${faultyGhost!!.maxAngleDiffDeg}", faultyGhost.maxAngleDiffDeg > 10.0)
        assertTrue(faultyGhost.joints.any { it.exceedsMargin })
        assertTrue(faultyGhost.bones.any { it.exceedsMargin })
    }
}
