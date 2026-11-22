package com.example.formcoach.core

import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.LocalizedSetResult
import com.example.formcoach.core.state.SetLocalizer
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SEG-7 (owner report 2026-11-21: six saved sets showed a "failed rep" although no rep was failed in any of
 * them). A movement that was not counted is a missed rep only when it was an attempt at a rep. The movements
 * here have the shapes of the real ones: a shallow dip while re-racking a squat, a short rise of the bar on a
 * press, and hands rising on bent arms during a deadlift grip adjustment.
 */
class MissedRepAttemptTest {

    /** Thresholds with the three attempt checks switched off: every uncounted movement is logged, as before. */
    private val checksOff = ThresholdConfig.DEFAULTS
        .withOverride("segMissedRepMinTravelFraction", 0.0)
        .withOverride("segMissedRepMinRiseFraction", 0.0)
        .withOverride("segMissedPullMinElbowDeg", 0.0)

    private fun segment(frames: List<PoseFrame>, spec: SyntheticSetSpec, thresholds: ThresholdConfig): LocalizedSetResult =
        SetLocalizer.localizeAndSegment(
            rawFrames = frames,
            liftType = spec.liftType,
            overrideScalePxPerCm = spec.scalePxPerCm,
            thresholds = thresholds
        )

    /** Shrinks the movement inside [fromMs, toMs] to [fraction] of its size, measured from the frame before it. */
    private fun shrinkMovement(frames: List<PoseFrame>, fromMs: Long, toMs: Long, fraction: Double): List<PoseFrame> {
        val rest = frames.last { it.timestampMs < fromMs }
        return frames.map { f ->
            if (f.timestampMs !in fromMs..toMs) return@map f
            f.copy(
                imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                    val r = rest.imageLandmarks[i]
                    Landmark2D(r.x + fraction * (lm.x - r.x), r.y + fraction * (lm.y - r.y), lm.visibility)
                },
                worldLandmarks = f.worldLandmarks.mapIndexed { i, lm ->
                    val r = rest.worldLandmarks[i]
                    Landmark3D(
                        r.x + fraction * (lm.x - r.x), r.y + fraction * (lm.y - r.y), r.z + fraction * (lm.z - r.z),
                        lm.visibility
                    )
                }
            )
        }
    }

    /** Bends both arms to a right angle inside [fromMs, toMs] while the hands stay where they are. */
    private fun bendArms(frames: List<PoseFrame>, fromMs: Long, toMs: Long): List<PoseFrame> = frames.map { f ->
        if (f.timestampMs !in fromMs..toMs) return@map f
        val image = f.imageLandmarks.toMutableList()
        val world = f.worldLandmarks.toMutableList()
        for (side in listOf(BodySide.LEFT, BodySide.RIGHT)) {
            val s = SideLandmarkIndices.shoulder(side).index
            val e = SideLandmarkIndices.elbow(side).index
            val w = SideLandmarkIndices.wrist(side).index
            // Elbow at the midpoint of shoulder and wrist, pushed out sideways by half their distance: 90 degrees.
            val sx = image[s].x * f.frameWidthPx
            val sy = image[s].y * f.frameHeightPx
            val wx = image[w].x * f.frameWidthPx
            val wy = image[w].y * f.frameHeightPx
            val d = hypot(wx - sx, wy - sy).coerceAtLeast(1e-6)
            val ex = (sx + wx) / 2 - (wy - sy) / d * d / 2
            val ey = (sy + wy) / 2 + (wx - sx) / d * d / 2
            image[e] = Landmark2D(ex / f.frameWidthPx, ey / f.frameHeightPx, image[e].visibility)
            val dw = hypot(world[w].x - world[s].x, world[w].y - world[s].y).coerceAtLeast(1e-9)
            world[e] = Landmark3D(
                (world[s].x + world[w].x) / 2 - (world[w].y - world[s].y) / dw * dw / 2,
                (world[s].y + world[w].y) / 2 + (world[w].x - world[s].x) / dw * dw / 2,
                (world[s].z + world[w].z) / 2,
                world[e].visibility
            )
        }
        f.copy(imageLandmarks = image, worldLandmarks = world)
    }

    @Test
    fun `a shallow dip after the last squat is not a missed rep`() {
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 4, leadOutSec = 2.0)
        val clean = SyntheticLiftGenerator.generateRawFrames(spec)
        val last = segment(clean, spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot.completedReps.last()
        // The fourth squat becomes a dip of a quarter of the depth (real sets: 22-30 % while re-racking).
        val frames = shrinkMovement(clean, last.phaseTimestamps.repStartMs, last.phaseTimestamps.repEndMs, 0.25)

        val before = segment(frames, spec, checksOff).stateMachineSnapshot
        assertEquals(3, before.repCount)
        assertEquals("Without the check the dip is logged as a failed rep", 1, before.failedRepCount)

        val after = segment(frames, spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot
        assertEquals(3, after.repCount)
        assertEquals(0, after.failedRepCount)
    }

    @Test
    fun `a squat that goes down and does not come up is still a missed rep`() {
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, failedRepNumbers = setOf(2))
        val snap = segment(SyntheticLiftGenerator.generateRawFrames(spec), spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot
        assertEquals(2, snap.repCount)
        assertEquals(1, snap.failedRepCount)
    }

    @Test
    fun `a short rise of the bar on a press is not a missed rep but a press that stalls halfway is`() {
        val spec = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 4, failedRepNumbers = setOf(4), leadOutSec = 2.0)
        val stalled = SyntheticLiftGenerator.generateRawFrames(spec)
        val stalledSnap = segment(stalled, spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot
        assertEquals(3, stalledSnap.repCount)
        assertEquals("A press that reaches halfway and comes back is a missed rep", 1, stalledSnap.failedRepCount)

        val failed = stalledSnap.completedReps.single { it.isFailedRep }
        // The same movement at 45 % of its size: the bar rises a little over a fifth of a rep.
        val frames = shrinkMovement(stalled, failed.phaseTimestamps.repStartMs, failed.phaseTimestamps.repEndMs, 0.45)
        assertEquals(1, segment(frames, spec, checksOff).stateMachineSnapshot.failedRepCount)
        val after = segment(frames, spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot
        assertEquals(3, after.repCount)
        assertEquals(0, after.failedRepCount)
    }

    @Test
    fun `hands rising on bent arms during a deadlift set are a grip adjustment not a missed pull`() {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, failedRepNumbers = setOf(2))
        val stalled = SyntheticLiftGenerator.generateRawFrames(spec)
        val stalledSnap = segment(stalled, spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot
        assertEquals(2, stalledSnap.repCount)
        assertEquals("A pull on straight arms that stalls and returns is a missed rep", 1, stalledSnap.failedRepCount)

        val failed = stalledSnap.completedReps.single { it.isFailedRep }
        val frames = bendArms(stalled, failed.phaseTimestamps.repStartMs, failed.phaseTimestamps.repEndMs)
        assertEquals(1, segment(frames, spec, checksOff).stateMachineSnapshot.failedRepCount)
        val after = segment(frames, spec, ThresholdConfig.DEFAULTS).stateMachineSnapshot
        assertEquals(2, after.repCount)
        assertEquals(0, after.failedRepCount)
    }
}
