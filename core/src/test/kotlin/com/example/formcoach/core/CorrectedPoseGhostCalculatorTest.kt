package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.CorrectedPoseGhostCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.PersonalBaseline
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD Section 10 (OVL-8):
 * Verifies that CorrectedPoseGhostCalculator produces a dashed skeleton derived from the lifter's
 * own landmarks (preserving measured pixel segment lengths) for every static setup fault
 * (`DL-1..5`, `OP-4`, `OP-6`, `BP-2`, `BP-6`) and returns null for dynamic faults.
 */
class CorrectedPoseGhostCalculatorTest {

    @Test
    fun `OVL-8 computes segment-length-preserving setup ghosts for DL-1 through DL-5 OP-4 OP-6 BP-2 and BP-6`() {
        val dlSetupFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                repCount = 1,
                setupHoldSec = 1.0,
                injectedFaults = listOf(FaultInjection("DL-1", 9.0), FaultInjection("DL-2", 14.0))
            )
        )[10]

        val nearSide = BodySide.LEFT
        val farSide = nearSide.opposite()
        val origShoulder = Geometry.effectiveJoint2D(dlSetupFrame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide))!!.pointPx
        val origHip = Geometry.effectiveJoint2D(dlSetupFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide))!!.pointPx
        val origElbow = Geometry.effectiveJoint2D(dlSetupFrame, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide))!!.pointPx
        val origWrist = Geometry.effectiveJoint2D(dlSetupFrame, SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(farSide))!!.pointPx
        val origTorsoPx = hypot(origShoulder.x - origHip.x, origShoulder.y - origHip.y)
        val origUpperArmPx = hypot(origElbow.x - origShoulder.x, origElbow.y - origShoulder.y)
        val origForearmPx = hypot(origWrist.x - origElbow.x, origWrist.y - origElbow.y)

        // DL-1: Bar moved over midfoot, arm lengths preserved
        val dl1Ghost = CorrectedPoseGhostCalculator.compute("DL-1", dlSetupFrame, nearSide, 3.5)
        assertNotNull(dl1Ghost)
        assertTrue(dl1Ghost!!.segments.any { it.isAdjustedSegment })
        val mfNormX = Geometry.midfoot(dlSetupFrame, nearSide, 3.5)!!.normalizedPoint.x
        assertEquals(mfNormX, dl1Ghost.targetBarPoint!!.x, 0.08)

        for (dlFault in listOf("DL-2", "DL-3", "DL-4", "DL-5")) {
            val baseline = if (dlFault == "DL-4") PersonalBaseline(LiftType.DEADLIFT, 30.0, 12.0, 4.0, 52.0) else null
            val spec = CorrectedPoseGhostCalculator.compute(
                faultId = dlFault,
                frame = dlSetupFrame,
                nearSide = nearSide,
                scalePxPerCm = 3.5,
                baseline = baseline
            )
            assertNotNull("Expected OVL-8 ghost for $dlFault", spec)
            val torsoSeg = spec!!.segments.first { it.name == "torso" }
            val ghostTorsoPx = hypot(
                (torsoSeg.end.x - torsoSeg.start.x) * dlSetupFrame.frameWidthPx,
                (torsoSeg.end.y - torsoSeg.start.y) * dlSetupFrame.frameHeightPx
            )
            // Lifter's own torso length must be preserved within 1.5 px (allowing [0,1] clamping tolerance)
            assertEquals("Torso length must be preserved for $dlFault", origTorsoPx, ghostTorsoPx, 1.5)

            val upperArmSeg = spec.segments.first { it.name == "upper_arm" }
            val forearmSeg = spec.segments.first { it.name == "forearm" }
            val gUpperPx = hypot(
                (upperArmSeg.end.x - upperArmSeg.start.x) * dlSetupFrame.frameWidthPx,
                (upperArmSeg.end.y - upperArmSeg.start.y) * dlSetupFrame.frameHeightPx
            )
            val gForePx = hypot(
                (forearmSeg.end.x - forearmSeg.start.x) * dlSetupFrame.frameWidthPx,
                (forearmSeg.end.y - forearmSeg.start.y) * dlSetupFrame.frameHeightPx
            )
            assertEquals(origUpperArmPx, gUpperPx, 1.5)
            assertEquals(origForearmPx, gForePx, 1.5)
        }

        // OP-4 & OP-6
        val opSetupFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 1, setupHoldSec = 1.0)
        )[8]
        for (opFault in listOf("OP-4", "OP-6")) {
            val opSpec = CorrectedPoseGhostCalculator.compute(opFault, opSetupFrame, nearSide, 3.5)
            assertNotNull("Expected OVL-8 ghost for $opFault", opSpec)
            assertTrue(opSpec!!.segments.any { it.isAdjustedSegment })
        }

        // BP-2 & BP-6
        val bpSetupFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, repCount = 1, setupHoldSec = 1.0)
        )[8]
        val bp2Spec = CorrectedPoseGhostCalculator.compute("BP-2", bpSetupFrame, nearSide, 3.5)
        assertNotNull(bp2Spec)
        val bp2Forearm = bp2Spec!!.segments.first { it.name == "forearm" }
        assertEquals("BP-2 forearm must be vertical", bp2Forearm.start.x, bp2Forearm.end.x, 1e-4)

        val bp6Spec = CorrectedPoseGhostCalculator.compute("BP-6", bpSetupFrame, nearSide, 3.5)
        assertNotNull(bp6Spec)
        assertTrue(bp6Spec!!.segments.any { it.name == "hand" && it.isAdjustedSegment })

        // Dynamic faults must NEVER produce an OVL-8 setup ghost
        for (dynamicFault in listOf("DL-6", "DL-7", "DL-8", "DL-9", "DL-10", "DL-11", "DL-12", "SQ-1", "SQ-2", "OP-1")) {
            assertNull(
                "Dynamic fault $dynamicFault must not produce OVL-8 setup ghost",
                CorrectedPoseGhostCalculator.compute(dynamicFault, dlSetupFrame, nearSide, 3.5)
            )
        }

        // Low-visibility landmarks return null safely instead of inventing avatar coordinates
        val occluded = dlSetupFrame.copy(
            imageLandmarks = dlSetupFrame.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.LEFT_SHOULDER.index || idx == LandmarkIndex.RIGHT_SHOULDER.index) {
                    lm.copy(visibility = 0.1)
                } else lm
            }
        )
        assertNull(CorrectedPoseGhostCalculator.compute("DL-2", occluded, nearSide, 3.5, thresholds = ThresholdConfig.DEFAULTS))
        assertFalse(CorrectedPoseGhostCalculator.SUPPORTED_STATIC_SETUP_FAULT_IDS.contains("DL-7"))
    }
}
