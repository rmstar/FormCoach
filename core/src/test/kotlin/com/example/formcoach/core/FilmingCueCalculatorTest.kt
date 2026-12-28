package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.FilmingCueCalculator
import com.example.formcoach.core.overlay.FilmingCueKind
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.CountOnlyRepCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SEG-2 filming cue ("what the camera saw"): on a count-only set the review shows the video still from the
 * moment the camera lost the lifter, with the place they were last seen marked.
 */
class FilmingCueCalculatorTest {

    private val side = BodySide.LEFT
    private val squatSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3)
    private val squat: List<PoseFrame> = SyntheticLiftGenerator.generateRawFrames(squatSpec)

    private fun PoseFrame.lost(): PoseFrame = copy(
        imageLandmarks = imageLandmarks.map { it.copy(visibility = 0.0) },
        worldLandmarks = worldLandmarks.map { it.copy(visibility = 0.0) },
        numPosesDetected = 0
    )

    private fun PoseFrame.movedBy(dx: Double, dy: Double = 0.0): PoseFrame =
        copy(imageLandmarks = imageLandmarks.map { it.copy(x = it.x + dx, y = it.y + dy) })

    private fun List<PoseFrame>.lostBetween(from: Int, until: Int): List<PoseFrame> =
        mapIndexed { i, f -> if (i in from until until) f.lost() else f }

    private fun squatCue(frames: List<PoseFrame>, startMs: Long? = null, endMs: Long? = null) =
        FilmingCueCalculator.compute(frames, LiftType.BACK_SQUAT, side, startMs, endMs)

    // ---- Squat: the whole lifter is lost ----

    @Test
    fun squat_longestLostStretch_isShownWithWhereTheLifterWasLastSeen() {
        // Lost for 2 s mid-set and for 0.7 s later: the longer one is the cue.
        val frames = squat.lostBetween(100, 160).lostBetween(220, 241)
        val cue = squatCue(frames)
        assertNotNull(cue)
        cue!!
        assertEquals(FilmingCueKind.LIFTER_LOST, cue.kind)
        assertEquals("starts at the last frame the lifter was seen", squat[99].timestampMs, cue.hiddenFromMs)
        assertEquals("ends at the first frame the lifter was seen again", squat[160].timestampMs, cue.hiddenToMs)
        assertEquals((squat[99].timestampMs + squat[160].timestampMs) / 2L, cue.momentMs)
        assertTrue("the still is inside the hidden stretch", cue.momentMs in (cue.hiddenFromMs + 1) until cue.hiddenToMs)
        assertEquals(cue.hiddenToMs - cue.hiddenFromMs, cue.hiddenDurationMs)
        assertNull(cue.repNumber)

        // The box is where the lifter was in the last frame before the stretch, inside the picture.
        val before = squat[99]
        val box = cue.lastSeenBox
        for (joint in listOf(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.LEFT_HIP, LandmarkIndex.LEFT_KNEE, LandmarkIndex.LEFT_ANKLE)) {
            val lm = before.imageLandmark(joint)
            assertTrue("$joint is inside the box", lm.x in box.left..box.right && lm.y in box.top..box.bottom)
        }
        assertTrue(box.left >= 0.0 && box.top >= 0.0 && box.right <= 1.0 && box.bottom <= 1.0)
        assertTrue(box.width > 0.0 && box.height > 0.0)
        assertEquals((box.left + box.right) / 2.0, box.centerX, 1e-9)
        assertEquals((box.top + box.bottom) / 2.0, box.centerY, 1e-9)
    }

    @Test
    fun squat_wellTrackedOrBrieflyLost_hasNoCue() {
        assertNull("nothing was lost", squatCue(squat))
        // 0.3 s is below ovlFilmingCueMinHiddenSec (0.5 s)
        assertNull("a blink is not worth a picture", squatCue(squat.lostBetween(100, 109)))
        // The same blink counts once the limit is lowered (the limit is a setting, not a constant in the code).
        val lenient = ThresholdConfig.DEFAULTS.withOverride("ovlFilmingCueMinHiddenSec", 0.2)
        assertNotNull(FilmingCueCalculator.compute(squat.lostBetween(100, 109), LiftType.BACK_SQUAT, side, thresholds = lenient))
        assertNull("too few frames to say anything", squatCue(squat.take(2)))
    }

    @Test
    fun squat_lostAtTheStartOrEnd_isNotClaimedAsHidden() {
        // Nobody was seen before the stretch, or nobody came back after it: no "you were here" claim.
        assertNull(squatCue(squat.lostBetween(0, 60)))
        assertNull(squatCue(squat.lostBetween(squat.size - 60, squat.size)))
    }

    @Test
    fun squat_lifterWhoWalkedAway_isNotShownAsHidden() {
        // Lost for 2 s and seen again half a frame-width away: they moved, they were not hidden where they stood.
        val walkedAway = squat.mapIndexed { i, f ->
            when {
                i in 100 until 160 -> f.lost()
                i >= 160 -> f.movedBy(dx = 0.5)
                else -> f
            }
        }
        assertNull(squatCue(walkedAway))
        // With the "same place" limit opened right up, the same stretch is reported.
        val anywhere = ThresholdConfig.DEFAULTS.withOverride("ovlFilmingCueMaxDriftToBoxSize", 10.0)
        assertNotNull(FilmingCueCalculator.compute(walkedAway, LiftType.BACK_SQUAT, side, thresholds = anywhere))
    }

    @Test
    fun squat_onlyTheSavedClipIsSearched() {
        val frames = squat.lostBetween(100, 160)
        val lostFromMs = squat[99].timestampMs
        val lostToMs = squat[160].timestampMs
        assertNull("stretch is after the clip", squatCue(frames, startMs = 0L, endMs = lostFromMs - 500L))
        assertNull("stretch is before the clip", squatCue(frames, startMs = lostToMs + 500L, endMs = null))
        assertNotNull(squatCue(frames, startMs = lostFromMs - 500L, endMs = lostToMs + 500L))
    }

    @Test
    fun squat_misplacedSkeletonInsideTheStretch_isNotASighting() {
        // In the middle of a 2 s loss the tracker draws the skeleton far away for one frame.
        val frames = squat.mapIndexed { i, f ->
            when {
                i == 130 -> f.movedBy(dx = 0.0, dy = -0.35)
                i in 100 until 160 -> f.lost()
                else -> f
            }
        }
        val cue = squatCue(frames)
        assertNotNull(cue)
        // A lone frame has no neighbours to compare with, so it may or may not be dropped; either way the cue
        // starts where the lifter was really last seen.
        assertEquals(squat[99].timestampMs, cue!!.hiddenFromMs)
    }

    @Test
    fun squat_bodyTooPoorlySeenToPlaceTheBox_hasNoCue() {
        // Before and after the stretch only the near hip is seen: there is no body outline to draw.
        val onlyHip = squat.mapIndexed { i, f ->
            if (i in 100 until 160) {
                f.lost()
            } else {
                f.copy(
                    imageLandmarks = f.imageLandmarks.mapIndexed { idx, lm ->
                        if (idx == LandmarkIndex.LEFT_HIP.index) lm else lm.copy(visibility = 0.0)
                    }
                )
            }
        }
        assertNull(squatCue(onlyHip))
    }

    // ---- Bench: the arm is lost during the reps ----

    private val benchSpec = SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, repCount = 5, leadOutSec = 0.5)
    private val bench: List<PoseFrame> = SyntheticLiftGenerator.generateRawFrames(benchSpec)
    private val armLandmarks = (LandmarkIndex.LEFT_ELBOW.index..LandmarkIndex.RIGHT_THUMB.index).toSet()
    private val elbowLandmarks = setOf(LandmarkIndex.LEFT_ELBOW.index, LandmarkIndex.RIGHT_ELBOW.index)
    private val reach = bench.first().handHeightAboveShoulder()

    private fun PoseFrame.handHeightAboveShoulder(): Double =
        imageLandmark(SideLandmarkIndices.shoulder(side)).y - imageLandmark(SideLandmarkIndices.wrist(side)).y

    private fun PoseFrame.hiding(indices: Set<Int>): PoseFrame = copy(
        imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i in indices) lm.copy(visibility = 0.1) else lm },
        worldLandmarks = worldLandmarks.mapIndexed { i, lm -> if (i in indices) lm.copy(visibility = 0.1) else lm }
    )

    /** A plate in front of the lifter: the arm is seen at the top and at the very bottom, and lost in between. */
    private val benchBehindPlate: List<PoseFrame> = bench.map { f ->
        val height = f.handHeightAboveShoulder()
        if (height < 0.9 * reach && height > 0.10) f.hiding(armLandmarks) else f.hiding(elbowLandmarks)
    }

    @Test
    fun bench_armLostDuringTheReps_showsARepWithTheArmAtTheTop() {
        val counted = CountOnlyRepCounter.estimate(benchBehindPlate, LiftType.BENCH_PRESS, side)
        assertEquals("the fixture is a count-only bench set", 5, counted?.repCount)

        val cue = FilmingCueCalculator.compute(benchBehindPlate, LiftType.BENCH_PRESS, side, countedReps = 5)
        assertNotNull(cue)
        cue!!
        assertEquals(FilmingCueKind.ARM_HIDDEN, cue.kind)
        val repNumber = cue.repNumber
        assertNotNull(repNumber)
        val rep = counted!!.reps[repNumber!! - 1]
        assertEquals(rep.startMs, cue.hiddenFromMs)
        assertEquals(rep.endMs, cue.hiddenToMs)
        assertTrue("the still is inside the rep", cue.momentMs in (rep.startMs + 1) until rep.endMs)
        val shown = benchBehindPlate.minByOrNull { kotlin.math.abs(it.timestampMs - cue.momentMs) }!!
        assertTrue(
            "the arm is not seen in the still",
            shown.imageLandmark(SideLandmarkIndices.wrist(side)).visibility < ThresholdConfig.DEFAULTS.minLandmarkVisibility
        )

        // The box is the arm at the top of that rep: it holds the shoulder and the hand of that frame.
        val top = benchBehindPlate.last { it.timestampMs <= rep.startMs }
        val box = cue.lastSeenBox
        for (joint in listOf(SideLandmarkIndices.shoulder(side), SideLandmarkIndices.wrist(side))) {
            val lm = top.imageLandmark(joint)
            assertTrue("$joint is inside the box", lm.x in box.left..box.right && lm.y in box.top..box.bottom)
        }
        assertTrue("a straight arm still gets a box with some width", box.width > 0.0)
    }

    @Test
    fun bench_repNumberIsOnlyNamedWhenItMatchesTheCountShown() {
        val named = FilmingCueCalculator.compute(benchBehindPlate, LiftType.BENCH_PRESS, side, countedReps = 5)
        val unnamed = FilmingCueCalculator.compute(benchBehindPlate, LiftType.BENCH_PRESS, side, countedReps = 7)
        assertNotNull(named?.repNumber)
        assertNotNull(unnamed)
        assertNull("the review shows 7 reps but 5 were found here: do not name a rep", unnamed!!.repNumber)
        assertEquals(named!!.momentMs, unnamed.momentMs)
    }

    @Test
    fun bench_armSeenThroughTheReps_hasNoCue() {
        assertNull(FilmingCueCalculator.compute(bench, LiftType.BENCH_PRESS, side))
        // Arm lost in under half of each rep's frames once the share allowed is tightened to nothing
        val strict = ThresholdConfig.DEFAULTS
            .withOverride("ovlFilmingCueBenchMaxSeenFraction", 0.0)
            .withOverride("ovlFilmingCueMinHiddenSec", 5.0)
        assertNull(FilmingCueCalculator.compute(benchBehindPlate, LiftType.BENCH_PRESS, side, thresholds = strict))
    }

    @Test
    fun bench_noRepsFound_fallsBackToTheLongestStretchWithoutTheArm() {
        // Lying with the arms up, the arm vanishes for 1.5 s and comes back: no rep, but a clear loss of the arm.
        val lyingArmsUp = bench.first()
        val frames = List(120) { i ->
            val f = lyingArmsUp.copy(frameIndex = i, timestampMs = i * 33L)
            if (i in 40 until 85) f.hiding(armLandmarks) else f
        }
        assertNull(CountOnlyRepCounter.estimate(frames, LiftType.BENCH_PRESS, side))
        val cue = FilmingCueCalculator.compute(frames, LiftType.BENCH_PRESS, side)
        assertNotNull(cue)
        cue!!
        assertEquals(FilmingCueKind.ARM_HIDDEN, cue.kind)
        assertNull(cue.repNumber)
        assertEquals(39 * 33L, cue.hiddenFromMs)
        assertEquals(85 * 33L, cue.hiddenToMs)
    }

    // ---- Settings ----

    @Test
    fun filmingCueLimits_areNamedSettings() {
        val keys = listOf(
            "ovlFilmingCueMinHiddenSec",
            "ovlFilmingCueBoxPaddingFraction",
            "ovlFilmingCueMaxDriftToBoxSize",
            "ovlFilmingCueBenchMaxSeenFraction"
        )
        val descriptors = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        for (key in keys) {
            assertEquals("$key is listed under Overlays in Settings", "Overlays", descriptors[key]?.section)
            val changed = ThresholdConfig.DEFAULTS.withOverride(key, 0.123)
            assertEquals(0.123, changed.toMap()[key]!!, 1e-9)
        }
        // A bigger padding makes a bigger box.
        val frames = squat.lostBetween(100, 160)
        val tight = FilmingCueCalculator.compute(
            frames, LiftType.BACK_SQUAT, side,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("ovlFilmingCueBoxPaddingFraction", 0.0)
        )!!.lastSeenBox
        val padded = squatCue(frames)!!.lastSeenBox
        assertTrue(padded.height > tight.height)
    }

    @Test
    fun `M_TRK2 rejects brief far-away upright bursts and boxes disjoint from lifterBox`() {
        // 1. Set-167 pattern: real lifter at start, then blackout with isolated 1-frame and 3-frame bursts at dx = -0.48
        val bursts = squat.take(180).mapIndexed { i, f ->
            when {
                i < 50 -> f
                i in listOf(68, 110, 115, 134, 135, 136, 139, 140) -> f.movedBy(dx = -0.48)
                else -> f.lost()
            }
        }
        assertNull("Isolated fake-upright bursts must never produce a filming cue", squatCue(bursts))

        // 2. Sustained fake-upright bursts (>= 6 frames) are still rejected when lifterBox points at the real lifter
        val sustainedFake = squat.take(220).mapIndexed { i, f ->
            when {
                i < 50 -> f
                i in 70..89 -> f.movedBy(dx = -0.48)
                i in 130..159 -> f.movedBy(dx = -0.48)
                else -> f.lost()
            }
        }
        val realBox = com.example.formcoach.core.overlay.NormalizedBox(left = 0.35, top = 0.15, right = 0.70, bottom = 0.90)
        assertNull(
            "Fake upright disjoint from lifterBox must be rejected",
            FilmingCueCalculator.compute(sustainedFake, LiftType.OVERHEAD_PRESS, side, lifterBox = realBox)
        )

        // 3. A genuine hidden stretch on the real lifter overlapping lifterBox is still reported
        val genuine = squat.lostBetween(100, 160)
        assertNotNull(
            FilmingCueCalculator.compute(genuine, LiftType.BACK_SQUAT, side, lifterBox = realBox)
        )
    }
}
