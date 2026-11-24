package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.OverheadPressSpeed
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OPS-3 (owner report 2026-11-23: a press set showed bar speeds of 0.96, 1.22 and 0.00 m/s where the video
 * shows 0.55, 0.39 and 0.34): the speed of a press is distance over time across the way up, from frames in
 * which a hand was really seen.
 */
class OverheadPressSpeedTest {

    private val scale = 3.0
    private val base: PoseFrame = SyntheticLiftGenerator
        .generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 1))
        .first { it.numPosesDetected >= 1 }

    private fun frameAt(index: Int, wristY: Double): PoseFrame = base.copy(
        frameIndex = index,
        timestampMs = index * 33L,
        imageLandmarks = base.imageLandmarks.mapIndexed { i, lm ->
            if (i == LandmarkIndex.LEFT_WRIST.index || i == LandmarkIndex.RIGHT_WRIST.index) lm.copy(y = wristY, visibility = 0.99) else lm
        }
    )

    /** Half a second at the shoulders, [ascentFrames] frames straight up, a short hold, then back down. */
    private fun pressRep(ascentFrames: Int = 30, bottomY: Double = 0.60, topY: Double = 0.30): List<PoseFrame> {
        val ys = List(15) { bottomY } +
            List(ascentFrames + 1) { k -> bottomY + (topY - bottomY) * k / ascentFrames } +
            List(9) { topY } +
            List(31) { k -> topY + (bottomY - topY) * k / 30 }
        return ys.mapIndexed { i, y -> frameAt(i, y) }
    }

    private fun expectedSpeedMpS(ascentFrames: Int = 30, bottomY: Double = 0.60, topY: Double = 0.30): Double =
        ((bottomY - topY) * base.frameHeightPx / scale / 100.0) / (ascentFrames * 0.033)

    private fun PoseFrame.lost(): PoseFrame =
        copy(imageLandmarks = imageLandmarks.map { it.copy(visibility = 0.0) }, numPosesDetected = 0)

    private fun PoseFrame.handsHeldAt(y: Double): PoseFrame = copy(
        imageLandmarks = imageLandmarks.mapIndexed { i, lm ->
            if (i == LandmarkIndex.LEFT_WRIST.index || i == LandmarkIndex.RIGHT_WRIST.index) lm.copy(y = y, visibility = 0.1) else lm
        }
    )

    @Test
    fun steadyPress_speedIsDistanceOverTime() {
        val speed = OverheadPressSpeed.measure(pressRep(), scale)!!
        assertEquals(expectedSpeedMpS(), speed.meanMpS, expectedSpeedMpS() * 0.03)
        assertEquals("a steady press has no faster stretch", expectedSpeedMpS(), speed.peakMpS, expectedSpeedMpS() * 0.10)
        assertTrue(speed.ascentCoverage > 0.95)

        val slow = OverheadPressSpeed.measure(pressRep(ascentFrames = 60), scale)!!
        assertEquals(expectedSpeedMpS(ascentFrames = 60), slow.meanMpS, expectedSpeedMpS(ascentFrames = 60) * 0.03)
    }

    @Test
    fun handsLostForMostOfTheWayUp_speedStaysCloseToTheTruth() {
        // As on the owner's set: the tracker has the hands at the start of the press and near the top, and
        // loses the lifter in between.
        val rep = pressRep().mapIndexed { i, f -> if (i in 20..38) f.lost() else f }
        val speed = OverheadPressSpeed.measure(rep, scale)!!
        assertEquals(expectedSpeedMpS(), speed.meanMpS, expectedSpeedMpS() * 0.10)
        assertTrue("coverage says how little of the way up was seen", speed.ascentCoverage < 0.5)
    }

    @Test
    fun handPositionsTheTrackerOnlyGuessed_areNotUsed() {
        // Low-visibility hands stuck at an old position (what smoothing holds) must not look like a stall.
        val rep = pressRep().mapIndexed { i, f -> if (i in 22..36) f.handsHeldAt(0.58) else f }
        val speed = OverheadPressSpeed.measure(rep, scale)!!
        assertEquals(expectedSpeedMpS(), speed.meanMpS, expectedSpeedMpS() * 0.10)
    }

    @Test
    fun aFasterStretchShowsAsPeakSpeed() {
        // First half of the way up at half speed, second half at double speed.
        val ys = List(15) { 0.60 } + List(21) { k -> 0.60 - 0.10 * k / 20 } + List(10) { k -> 0.50 - 0.20 * (k + 1) / 10 } + List(9) { 0.30 }
        val rep = ys.mapIndexed { i, y -> frameAt(i, y) }
        val speed = OverheadPressSpeed.measure(rep, scale)!!
        assertTrue("peak ${speed.peakMpS} should be well above mean ${speed.meanMpS}", speed.peakMpS > speed.meanMpS * 1.4)
    }

    @Test
    fun tooLittleToMeasure_noNumber() {
        assertNull(OverheadPressSpeed.measure(emptyList(), scale))
        assertNull("hands never seen", OverheadPressSpeed.measure(pressRep().map { it.lost() }, scale))
        assertNull("hands barely moved", OverheadPressSpeed.measure(pressRep(topY = 0.59), scale))
        assertNull("no scale", OverheadPressSpeed.measure(pressRep(), 0.0))
        assertNull("only a few frames with a hand", OverheadPressSpeed.measure(pressRep().take(4), scale))
    }

    @Test
    fun savedSetAnalysis_usesThisSpeedForEveryCountedPressRep() {
        val frames = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 5))
        val loc = SetLocalizer.localizeAndSegment(frames, LiftType.OVERHEAD_PRESS)
        val reps = loc.stateMachineSnapshot.completedReps.filter { it.counted && !it.isFailedRep }
        assertEquals(5, reps.size)
        for (rep in reps) {
            val window = frames.filter { it.timestampMs in rep.phaseTimestamps.repStartMs..rep.phaseTimestamps.repEndMs }
            val direct = OverheadPressSpeed.measure(window, loc.scalePxPerCm)
            assertNotNull(direct)
            assertEquals(direct!!.meanMpS, rep.meanConcentricVelocityMpS, 1e-9)
            assertEquals(direct.peakMpS, rep.peakConcentricVelocityMpS, 1e-9)
            assertTrue(rep.meanConcentricVelocityMpS in 0.1..1.5)
        }
        // The identical reps of a synthetic set come out with (nearly) identical speeds.
        val speeds = reps.map { it.meanConcentricVelocityMpS }
        assertTrue("speeds $speeds", speeds.max() - speeds.min() <= 0.05)
    }

    @Test
    fun theLinesOfTheMeasurement_areNamedThresholds() {
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(0.10, map["opSpeedLowTravelFraction"]!!, 1e-9)
        assertEquals(0.90, map["opSpeedHighTravelFraction"]!!, 1e-9)
        for (name in listOf("opSpeedPeakWindowSec", "opSpeedMinSamples", "opSpeedMinTravelCm", "opSpeedMinAscentSec")) {
            assertNotNull(name, map[name])
        }
        val strict = ThresholdConfig.fromMap(map + ("opSpeedMinTravelCm" to 500.0))
        assertNull(OverheadPressSpeed.measure(pressRep(), scale, strict))
    }
}
