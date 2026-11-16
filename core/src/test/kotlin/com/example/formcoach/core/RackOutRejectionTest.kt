package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.StateMachineSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SEG-2 / SEG-4: after the last strict press the lifter walks the bar back to the rack. That short,
 * quick up-and-down must not be counted as one more rep, while a genuine last rep (full travel or a
 * controlled lowering) must always be kept.
 */
class RackOutRejectionTest {

    private val armIndices = (13..22).toList() // elbows, wrists, pinky, index, thumb

    private val mainSpec = SyntheticSetSpec(
        liftType = LiftType.OVERHEAD_PRESS,
        repCount = 5,
        eccentricSec = 0.8,
        interRepPauseSec = 0.6,
        leadOutSec = 0.0
    )

    /** One trailing press whose arm travel is [travelFraction] of a normal rep and whose lowering takes [eccentricSec]. */
    private fun trailingMovement(travelFraction: Double, eccentricSec: Double): List<PoseFrame> {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            mainSpec.copy(repCount = 1, setupHoldSec = 0.8, eccentricSec = eccentricSec, leadOutSec = 0.6)
        )
        val start = frames.first()
        return frames.map { f ->
            f.copy(
                imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                    if (i !in armIndices) lm else {
                        val s = start.imageLandmarks[i]
                        lm.copy(x = s.x + travelFraction * (lm.x - s.x), y = s.y + travelFraction * (lm.y - s.y))
                    }
                },
                worldLandmarks = f.worldLandmarks.mapIndexed { i, lm ->
                    if (i !in armIndices) lm else {
                        val s = start.worldLandmarks[i]
                        lm.copy(
                            x = s.x + travelFraction * (lm.x - s.x),
                            y = s.y + travelFraction * (lm.y - s.y),
                            z = s.z + travelFraction * (lm.z - s.z)
                        )
                    }
                }
            )
        }
    }

    private fun segment(trailing: List<PoseFrame>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): StateMachineSnapshot {
        val combined = (SyntheticLiftGenerator.generateRawFrames(mainSpec) + trailing)
            .mapIndexed { idx, f -> f.copy(frameIndex = idx, timestampMs = idx * 33L) }
        return SetLocalizer.localizeAndSegment(
            rawFrames = combined,
            liftType = LiftType.OVERHEAD_PRESS,
            profileHeightCm = mainSpec.anthropometry.heightCm,
            thresholds = thresholds
        ).stateMachineSnapshot
    }

    @Test
    fun `short quick trailing movement after the last press is the rack-out and is not counted`() {
        val snap = segment(trailingMovement(travelFraction = 0.70, eccentricSec = 0.15))
        assertEquals(5, snap.repCount)
        assertEquals(5, snap.completedReps.size)
        assertTrue(snap.completedReps.all { it.counted && !it.isFailedRep })
        assertEquals(snap.completedReps.last().phaseTimestamps.repEndMs, snap.lastRepEndTimestampMs)
    }

    @Test
    fun `genuine last reps are kept - full travel with fast lowering, or short travel with controlled lowering`() {
        // Full travel, dropped quickly: a real rep (the lowering speed alone never removes a rep).
        assertEquals(6, segment(trailingMovement(travelFraction = 1.0, eccentricSec = 0.15)).repCount)
        // Shorter (but still above SEG-2's minimum) press lowered under control: a real rep.
        assertEquals(6, segment(trailingMovement(travelFraction = 0.70, eccentricSec = 0.8)).repCount)
    }

    @Test
    fun `rack-out rejection is tunable from Settings`() {
        val disabled = ThresholdConfig.DEFAULTS.withOverride("segRackOutMaxEccentricFraction", 0.0)
        assertEquals(6, segment(trailingMovement(travelFraction = 0.70, eccentricSec = 0.15), disabled).repCount)
        val descriptor = ThresholdConfig.DESCRIPTORS.first { it.key == "segRackOutMaxRomFraction" }
        assertEquals("Segmentation", descriptor.section)
        assertEquals(0.80, descriptor.defaultValue, 1e-9)
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "segRackOutMinPriorReps" })
    }
}
