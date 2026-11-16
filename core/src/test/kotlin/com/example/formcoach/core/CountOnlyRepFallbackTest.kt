package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.CountOnlyRepCounter
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SEG-2 count-only fallback (bench press): when the plates hide the arm so normal rep detection
 * counts nothing, the reps are still counted from the hand's up -> down -> up pattern, and nothing
 * is measured from them.
 */
class CountOnlyRepFallbackTest {

    private val side = BodySide.LEFT
    private val benchSpec = SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, repCount = 5, leadOutSec = 0.5)
    private val armLandmarks = (LandmarkIndex.LEFT_ELBOW.index..LandmarkIndex.RIGHT_THUMB.index).toSet()
    private val elbowLandmarks = setOf(LandmarkIndex.LEFT_ELBOW.index, LandmarkIndex.RIGHT_ELBOW.index)

    private fun PoseFrame.handHeightAboveShoulder(): Double =
        imageLandmark(SideLandmarkIndices.shoulder(side)).y - imageLandmark(SideLandmarkIndices.wrist(side)).y

    private fun PoseFrame.hiding(indices: Set<Int>): PoseFrame = copy(
        imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i in indices) lm.copy(visibility = 0.1) else lm },
        worldLandmarks = worldLandmarks.mapIndexed { i, lm -> if (i in indices) lm.copy(visibility = 0.1) else lm }
    )

    /** A plate between the camera and the lifter: the elbow is never seen and the arm vanishes where [armHidden] says. */
    private fun benchSetBehindPlate(armHidden: (handHeight: Double) -> Boolean): List<PoseFrame> =
        SyntheticLiftGenerator.generateRawFrames(benchSpec).map { f ->
            if (armHidden(f.handHeightAboveShoulder())) f.hiding(armLandmarks) else f.hiding(elbowLandmarks)
        }

    // ---- Hand-built streams for the counter itself ----

    private val lyingArmsUp: PoseFrame = SyntheticLiftGenerator.generateRawFrames(benchSpec).first()
    private val reach = lyingArmsUp.handHeightAboveShoulder()
    private val wristIndex = SideLandmarkIndices.wrist(side).index

    private sealed interface Hand {
        data object Up : Hand
        data object Down : Hand
        data object Lost : Hand
    }

    private class Stream(val frames: MutableList<Hand> = mutableListOf()) {
        fun hold(sec: Double) = apply { repeat(framesFor(sec)) { frames += Hand.Up } }
        fun lost(sec: Double) = apply { repeat(framesFor(sec)) { frames += Hand.Lost } }
        /** One rep: the arm vanishes on the way down, is seen [downFrames] times at the bottom, and reappears at the top. */
        fun rep(sec: Double = 1.4, downFrames: Int = 4) = apply {
            val hidden = framesFor(sec) - 1
            val firstDown = (hidden - downFrames) / 2
            repeat(hidden) { i -> frames += if (i in firstDown until firstDown + downFrames) Hand.Down else Hand.Lost }
            frames += Hand.Up
        }
        private fun framesFor(sec: Double) = (sec * 30.0).toInt().coerceAtLeast(1)
    }

    private fun Stream.toPoseFrames(): List<PoseFrame> = frames.mapIndexed { i, hand ->
        val shoulderY = lyingArmsUp.imageLandmark(SideLandmarkIndices.shoulder(side)).y
        val base = lyingArmsUp.copy(frameIndex = i, timestampMs = i * 33L)
        base.copy(
            imageLandmarks = base.imageLandmarks.mapIndexed { idx, lm ->
                if (idx != wristIndex) lm else when (hand) {
                    Hand.Up -> lm
                    Hand.Down -> lm.copy(y = shoulderY - 0.2 * reach)
                    Hand.Lost -> lm.copy(visibility = 0.0)
                }
            }
        )
    }

    private fun count(stream: Stream, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Int? =
        CountOnlyRepCounter.estimate(stream.toPoseFrames(), LiftType.BENCH_PRESS, side, thresholds)?.repCount

    private fun fiveReps() = Stream().hold(2.0).rep().hold(0.3).rep().hold(0.3).rep().hold(0.3).rep().hold(0.3).rep()

    @Test
    fun `bench set whose arm is hidden through each rep is counted without any measured reps`() {
        val frames = benchSetBehindPlate { h -> h > 0.10 && h < 0.20 }
        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.BENCH_PRESS, benchSpec.anthropometry.heightCm)

        assertEquals("normal detection finds nothing", 0, localized.stateMachineSnapshot.repCount)
        assertTrue(localized.stateMachineSnapshot.completedReps.isEmpty())
        val countOnly = assertNotNullAnd(localized.countOnlyReps)
        assertEquals(5, countOnly.repCount)
        assertEquals(5, countOnly.reps.size)
        // Each rep window is in raw recording time, in order, and brackets one trip to the chest.
        countOnly.reps.zipWithNext().forEach { (a, b) -> assertTrue(a.endMs <= b.startMs) }
        countOnly.reps.forEach { rep ->
            assertTrue(rep.startMs >= frames.first().timestampMs && rep.endMs <= frames.last().timestampMs)
            val lowest = frames.filter { it.timestampMs in rep.startMs..rep.endMs }.minOf { it.handHeightAboveShoulder() }
            assertTrue("hand reached the chest inside the window", lowest < 0.10)
        }
    }

    @Test
    fun `fallback is not used when normal detection counts the reps or for other lifts`() {
        val tracked = SetLocalizer.localizeAndSegment(
            SyntheticLiftGenerator.generateRawFrames(benchSpec), LiftType.BENCH_PRESS, benchSpec.anthropometry.heightCm
        )
        assertEquals(5, tracked.stateMachineSnapshot.repCount)
        assertNull(tracked.countOnlyReps)

        assertNull(CountOnlyRepCounter.estimate(fiveReps().toPoseFrames(), LiftType.OVERHEAD_PRESS, side))
        assertNull(CountOnlyRepCounter.estimate(emptyList(), LiftType.BENCH_PRESS, side))
    }

    @Test
    fun `losing sight of the arm with nothing seen at the bottom is never a rep`() {
        // Arm never seen below the top half of any rep: there is no evidence of a rep at all.
        val neverSeenLow = benchSetBehindPlate { h -> h < 0.20 }
        val localized = SetLocalizer.localizeAndSegment(neverSeenLow, LiftType.BENCH_PRESS, benchSpec.anthropometry.heightCm)
        assertEquals(0, localized.stateMachineSnapshot.repCount)
        assertNull(localized.countOnlyReps)

        // Re-racking: after the last rep the arm disappears for a moment and comes back up. Still five reps.
        assertEquals(5, count(fiveReps().hold(1.5).lost(0.8).hold(1.0)))
        // The same loss of tracking with one stray low frame is too quick to be a rep of this set.
        assertEquals(5, count(fiveReps().hold(1.5).rep(sec = 0.8, downFrames = 1).hold(1.0)))
    }

    @Test
    fun `rep seen at the bottom in a single frame counts only when it keeps the rhythm of the set`() {
        val withBarelySeenRep = Stream().hold(2.0).rep().hold(0.3).rep(downFrames = 1).hold(0.3).rep().hold(0.3).rep()
        assertEquals(4, count(withBarelySeenRep))

        // Barely seen and far slower than the other reps: not counted.
        val outOfRhythm = Stream().hold(2.0).rep().hold(0.3).rep().hold(0.3).rep().hold(0.3).rep(sec = 3.0, downFrames = 1)
        assertEquals(3, count(outOfRhythm))
        // Clearly seen and slower (a grind) is still a rep.
        val grind = Stream().hold(2.0).rep().hold(0.3).rep().hold(0.3).rep().hold(0.3).rep(sec = 3.0, downFrames = 6)
        assertEquals(4, count(grind))
    }

    @Test
    fun `movement while settling under the bar is left out of the count`() {
        // Long before the set (rest longer than segCountOnlyMaxRestSec).
        assertEquals(5, count(Stream().hold(1.0).rep().hold(6.0).also { it.frames += fiveReps().frames.drop(60) }))
        // Just before the set but much quicker than the reps that follow.
        assertEquals(5, count(Stream().hold(1.0).rep(sec = 0.7, downFrames = 5).hold(2.0).also { it.frames += fiveReps().frames.drop(60) }))
        // Too quick to be a bench rep at all.
        assertNull(count(Stream().hold(1.0).rep(sec = 0.4).hold(0.2).rep(sec = 0.4).hold(0.2).rep(sec = 0.4)))
    }

    @Test
    fun `no count is reported without a clear repeated pattern, and the limits are tunable in Settings`() {
        assertNull("two reps are not a pattern", count(Stream().hold(2.0).rep().hold(0.3).rep()))
        assertNull("standing lifter", CountOnlyRepCounter.estimate(
            SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 5)),
            LiftType.BENCH_PRESS,
            side
        ))

        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(5, count(fiveReps()))
        assertNull(count(fiveReps(), defaults.withOverride("segCountOnlyMinReps", 6.0)))
        assertNull(count(fiveReps(), defaults.withOverride("segCountOnlyMinRepSec", 2.0)))
        assertNull(count(fiveReps(), defaults.withOverride("segCountOnlyMinArmsDownFrames", 5.0)))
        // With almost no rest allowed, every rep is its own "set", so there is no repeated pattern.
        assertNull(count(fiveReps(), defaults.withOverride("segCountOnlyMaxRestSec", 0.1)))

        val keys = listOf(
            "segCountOnlyMinReps", "segCountOnlyReachPercentile", "segCountOnlyArmsUpFraction",
            "segCountOnlyArmsDownFraction", "segCountOnlyMinArmsDownFrames", "segCountOnlyRhythmToleranceFraction",
            "segCountOnlyMinRepSec", "segCountOnlyMaxRepSec", "segCountOnlyMaxRestSec", "segCountOnlyMaxLyingBackAngleDeg"
        )
        keys.forEach { key ->
            val descriptor = ThresholdConfig.DESCRIPTORS.firstOrNull { it.key == key }
            assertNotNull("$key is surfaced in Settings", descriptor)
            assertEquals("Segmentation", descriptor!!.section)
        }
        assertEquals("s", ThresholdConfig.DESCRIPTORS.first { it.key == "segCountOnlyMaxRestSec" }.unit)
        assertEquals("deg", ThresholdConfig.DESCRIPTORS.first { it.key == "segCountOnlyMaxLyingBackAngleDeg" }.unit)
    }

    private fun <T : Any> assertNotNullAnd(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
