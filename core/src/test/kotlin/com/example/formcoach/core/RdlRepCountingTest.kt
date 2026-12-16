package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LocalizedSetResult
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SEG-2 / SEG-4 (owner report 2026-11-16: three sets of 8 RDLs each counted as 1 rep).
 *
 * In an RDL the plates sit at thigh height at the top and hide the knee on every rep, so the hip and knee
 * angles the lockout test needs cannot be measured; and a set taken from a rack ends standing, with the bar
 * walked back to the rack instead of lowered. Both must still be counted, without counting the lifter
 * standing up empty-handed after a set from the floor.
 */
class RdlRepCountingTest {

    private val side = BodySide.LEFT
    private val legJoints = setOf(
        LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE,
        LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX
    ).map { it.index }.toSet()

    /** Touch-and-go pulls: no rest at the bottom between reps. */
    private val touchAndGo = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 5, interRepPauseSec = 0.0, leadOutSec = 0.0)

    /** Dead-stop pulls: the bar rests on the floor between reps. */
    private val deadStop = touchAndGo.copy(interRepPauseSec = 1.0)

    private fun framesOf(spec: SyntheticSetSpec) = SyntheticLiftGenerator.generateRawFrames(spec)

    private fun segment(frames: List<PoseFrame>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): LocalizedSetResult =
        SetLocalizer.localizeAndSegment(
            rawFrames = frames.mapIndexed { i, f -> f.copy(frameIndex = i, timestampMs = i * 33L) },
            liftType = LiftType.DEADLIFT,
            profileHeightCm = touchAndGo.anthropometry.heightCm,
            thresholds = thresholds
        )

    private fun PoseFrame.wristY() = imageLandmark(SideLandmarkIndices.wrist(side)).y
    private fun PoseFrame.kneeY() = imageLandmark(SideLandmarkIndices.knee(side)).y

    private fun PoseFrame.withLegsHidden(): PoseFrame = copy(
        imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i in legJoints) lm.copy(visibility = 0.0) else lm },
        worldLandmarks = worldLandmarks.mapIndexed { i, lm -> if (i in legJoints) lm.copy(visibility = 0.0) else lm }
    )

    /**
     * Plates at thigh height: from just below knee height upward the bar's plates cover the legs, so the knee is
     * hidden before the lifter is anywhere near upright (as in the owner's RDL sets).
     */
    private fun List<PoseFrame>.withPlatesHidingLegsNearTheTop(belowKnee: Double = 0.05): List<PoseFrame> =
        map { f -> if (f.wristY() < f.kneeY() + belowKnee) f.withLegsHidden() else f }

    private fun PoseFrame.shiftedBy(dx: Double): PoseFrame =
        copy(imageLandmarks = imageLandmarks.map { it.copy(x = it.x + dx) })

    /** Walking off with whatever posture [from] has: the whole body moves sideways by a quarter of the frame. */
    private fun walkOff(from: PoseFrame, frames: Int = 60): List<PoseFrame> =
        List(frames) { k -> from.shiftedBy(0.25 * (k + 1) / frames) }

    /** The stream cut while the lifter stands with the bar after the last pull, followed by walking it away. */
    private fun endingStanding(spec: SyntheticSetSpec): List<PoseFrame> {
        val frames = framesOf(spec)
        val lastRep = segment(frames).stateMachineSnapshot.completedReps.last { it.counted }
        val lastStandingIndex = frames.indices.last { it * 33L <= lastRep.phaseTimestamps.lockoutMs + 200L }
        return frames.take(lastStandingIndex + 1) + walkOff(frames[lastStandingIndex])
    }

    // ---- Knee hidden by the plates at the top ----

    @Test
    fun `reps whose knees are hidden by the plates at the top still lock out and are counted`() {
        val clean = segment(framesOf(touchAndGo)).stateMachineSnapshot
        assertEquals("fixture: five clean reps", 5, clean.repCount)

        val hidden = framesOf(touchAndGo).withPlatesHidingLegsNearTheTop()
        val counted = segment(hidden).stateMachineSnapshot
        assertEquals(5, counted.repCount)
        assertEquals(0, counted.failedRepCount)
        assertTrue(counted.completedReps.all { it.counted && !it.isFailedRep })
        // Same reps as with the legs in view: lockouts within a few frames of each other
        counted.completedReps.zip(clean.completedReps).forEach { (a, b) ->
            assertTrue(kotlin.math.abs(a.phaseTimestamps.lockoutMs - b.phaseTimestamps.lockoutMs) <= 200L)
        }

        // The trunk test is what makes the difference: demand an impossible trunk angle and the lockouts are missed
        // again (this is what the owner's RDL sets showed before the fix: reps found, none counted).
        val withoutFallback = segment(hidden, ThresholdConfig.DEFAULTS.withOverride("segLockoutUprightBackAngleDeg", 200.0))
            .stateMachineSnapshot
        assertTrue("without the trunk test: ${withoutFallback.repCount} counted", withoutFallback.repCount < 5)
    }

    @Test
    fun `lifter who is bent over with hidden knees is not at lockout`() {
        // Legs hidden through the whole rep (camera too low, bench in the way): the trunk test alone must not
        // call a bent-over position a lockout, so a rep is only finished once the lifter is upright.
        val alwaysHidden = framesOf(touchAndGo).map { it.withLegsHidden() }
        val snap = segment(alwaysHidden).stateMachineSnapshot
        snap.completedReps.filter { it.counted }.forEach { rep ->
            val atLockout = rep.frames.minByOrNull { kotlin.math.abs(it.timestampMs - rep.phaseTimestamps.lockoutMs) }!!
            val backDeg = com.example.formcoach.core.pose.Geometry.backAngle(atLockout, side)!!.degrees
            assertTrue("upright at lockout ($backDeg)", backDeg >= ThresholdConfig.DEFAULTS.segLockoutUprightBackAngleDeg)
        }
    }

    // ---- A set that ends standing ----

    @Test
    fun `touch-and-go set that ends standing counts its last pull and stops at the top`() {
        val result = segment(endingStanding(touchAndGo))
        val snap = result.stateMachineSnapshot
        assertEquals(5, snap.repCount)
        val last = snap.completedReps.last()
        assertTrue(last.counted && !last.isFailedRep)
        // It ends with a short hold at the top: no lowering, and none of the walk
        assertEquals(0.0, last.eccentricDurationSec, 1e-9)
        val holdMs = (ThresholdConfig.DEFAULTS.segTrailingPullHoldSec * 1000.0).toLong()
        assertTrue(last.phaseTimestamps.repEndMs in last.phaseTimestamps.lockoutMs..(last.phaseTimestamps.lockoutMs + holdMs))
        assertEquals(last.phaseTimestamps.repEndMs, snap.lastRepEndTimestampMs)
        assertEquals(last.phaseTimestamps.repEndMs, result.setEndRawMs)
        // Measured like the other reps: same bar travel and a speed in the same family
        val others = snap.completedReps.dropLast(1)
        val typicalRom = others.map { it.romCm }.sorted()[others.size / 2]
        assertEquals(typicalRom, last.romCm, 0.15 * typicalRom)
        assertTrue(last.meanConcentricVelocityMpS > 0.0)
    }

    @Test
    fun `the same works when the plates hide the knees at the top (RDLs from a rack)`() {
        val snap = segment(endingStanding(touchAndGo).withPlatesHidingLegsNearTheTop()).stateMachineSnapshot
        assertEquals(5, snap.repCount)
        assertEquals(0, snap.failedRepCount)
    }

    @Test
    fun `bar that rested on the floor and was then picked up and carried away is not a rep`() {
        // Dead-stop set: the pull before the walk began after a pause on the floor, so it is not the next rep of
        // a touch-and-go rhythm. Four reps were completed (lowered); the fifth pull is the carry-away.
        val snap = segment(endingStanding(deadStop)).stateMachineSnapshot
        assertEquals(4, snap.repCount)
        assertTrue(snap.completedReps.all { it.eccentricDurationSec > 0.0 })
    }

    /**
     * The bar never quite still on the floor between pulls: for 0.8 s after each rep the whole lifter sinks and
     * rises again by 2 cm, at 5 cm/s. Slow enough to be a pause for the cues (SEG-5, below 8 cm/s), too lively to
     * be a dead stop (below 2 cm/s).
     */
    private fun List<PoseFrame>.withBarNeverStillBetweenPulls(spec: SyntheticSetSpec): List<PoseFrame> {
        val indexed = mapIndexed { i, f -> f.copy(frameIndex = i, timestampMs = i * 33L) }
        val restStarts = segment(this).stateMachineSnapshot.completedReps.dropLast(1).map { it.phaseTimestamps.repEndMs }
        return indexed.map { f ->
            val sinceRest = restStarts.map { f.timestampMs - it }.firstOrNull { it in 0L..800L } ?: return@map f
            val sunkCm = 5.0 * (if (sinceRest <= 400L) sinceRest else 800L - sinceRest) / 1000.0
            val dy = sunkCm * spec.scalePxPerCm / f.frameHeightPx
            f.copy(imageLandmarks = f.imageLandmarks.map { it.copy(y = it.y + dy) })
        }
    }

    @Test
    fun `M_LIVE1 a bar that is slow but not still between pulls is a pause for the cues and not a dead stop`() {
        // Owner decision 2026-12-15: the SEG-5 pause speed went from 2 to 8 cm/s so that between-rep cues are heard.
        // Which pull counts at the end of a set must not move with it: that is judged by the dead stop, at the
        // speed the pause had before (segDeadStopMaxVelocityCmPerS).
        val spec = touchAndGo.copy(interRepPauseSec = 0.9)
        val moving = framesOf(spec).withBarNeverStillBetweenPulls(spec)
        val lastRep = segment(moving).stateMachineSnapshot.completedReps.last { it.counted }
        val lastStandingIndex = moving.indices.last { it * 33L <= lastRep.phaseTimestamps.lockoutMs + 200L }
        val endsStanding = moving.take(lastStandingIndex + 1) + walkOff(moving[lastStandingIndex])

        // Fixture: the live coach sees a SEG-5 pause between the pulls
        val live = com.example.formcoach.core.live.LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            initialScalePxPerCm = spec.scalePxPerCm,
            requireGreenFramingForAutoArm = false
        )
        val pausesSeen = endsStanding
            .mapIndexed { i, f -> live.processFrame(f.copy(frameIndex = i, timestampMs = i * 33L)).stateSnapshot }
            .zipWithNext()
            .count { (a, b) -> !a.isPausedBetweenReps && b.isPausedBetweenReps }
        assertTrue("fixture: the rests between pulls are pauses for the cues ($pausesSeen seen)", pausesSeen >= 3)

        // The last pull, walked away standing, is still the next rep of a touch-and-go rhythm
        assertEquals(5, segment(endsStanding).stateMachineSnapshot.repCount)
        // The count is what it was under the pause rule of before 2026-12-15
        val before = ThresholdConfig.DEFAULTS.withOverride("pauseMaxVelocityCmPerS", 2.0)
        assertEquals(5, segment(endsStanding, before).stateMachineSnapshot.repCount)
        // Were the dead stop judged at the new pause speed, the last pull would be dropped
        val judgedAtPauseSpeed = ThresholdConfig.DEFAULTS.withOverride("segDeadStopMaxVelocityCmPerS", 8.0)
        assertEquals(4, segment(endsStanding, judgedAtPauseSpeed).stateMachineSnapshot.repCount)
        assertEquals(2.0, ThresholdConfig.DEFAULTS.segDeadStopMaxVelocityCmPerS, 1e-9)
    }

    @Test
    fun `standing up empty-handed after the last rep is not a rep`() {
        // Five touch-and-go reps, all lowered. Then the hands rise twice as fast as any rep (the lifter let go and
        // stood up) and the lifter walks off.
        val frames = framesOf(touchAndGo)
        val reps = segment(frames).stateMachineSnapshot.completedReps
        val first = reps.first()
        val ascent = frames.filterIndexed { i, _ -> i * 33L in first.phaseTimestamps.concentricStartMs..(first.phaseTimestamps.lockoutMs + 200L) }
        val quickStandUp = ascent.filterIndexed { i, _ -> i % 2 == 0 }
        val stream = frames + quickStandUp + walkOff(quickStandUp.last())

        val snap = segment(stream).stateMachineSnapshot
        assertEquals(5, snap.repCount)

        // The speed limit is what rejects it, and it is a setting
        val anySpeed = ThresholdConfig.DEFAULTS.withOverride("segTrailingPullMaxSpeedFraction", 50.0)
        assertEquals(6, segment(stream, anySpeed).stateMachineSnapshot.repCount)
    }

    // ---- DL-9 when the lockout cannot be seen ----

    @Test
    fun `soft-lockout check is not evaluated when the knees are hidden through most of the lockout`() {
        val clean = framesOf(touchAndGo).mapIndexed { i, f -> f.copy(frameIndex = i, timestampMs = i * 33L) }
        val result = segment(clean.withPlatesHidingLegsNearTheTop())
        // In each rep the knee shows for a moment on the way up, just inside the window the lockout is judged in;
        // for the rest of that window the plates hide it.
        val reps = result.stateMachineSnapshot.completedReps.map { rep ->
            val ts = rep.phaseTimestamps
            val settledTopMs = if (ts.eccentricStartMs > ts.lockoutMs + 450L) ts.eccentricStartMs - 250L else ts.lockoutMs
            // What the camera saw of the legs part-way up (still well short of upright)
            val partWayUp = clean.first { it.timestampMs >= (ts.concentricStartMs + ts.lockoutMs) / 2L }
            rep.copy(
                frames = rep.frames.map { f ->
                    if (f.timestampMs in (settledTopMs - 250L)..(settledTopMs - 170L)) {
                        partWayUp.copy(frameIndex = f.frameIndex, timestampMs = f.timestampMs)
                    } else {
                        f
                    }
                }
            )
        }
        fun evaluate(thresholds: ThresholdConfig) = RulesEngine.evaluateSet(
            reps, LiftType.DEADLIFT, result.nearSide, result.scalePxPerCm,
            touchAndGo.anthropometry.heightCm, null, SquatDepthMode.COMPETITION, thresholds, LiftVariant.CONVENTIONAL
        )
        val evaluation = evaluate(ThresholdConfig.DEFAULTS)
        assertEquals(5, evaluation.repEvaluations.size)
        evaluation.repEvaluations.forEach { rep ->
            assertFalse("rep ${rep.repNumber}: no soft-lockout flag from frames on the way up", rep.faults.any { it.faultId == "DL-9" })
            assertTrue("rep ${rep.repNumber}: reported as not evaluated", rep.notEvaluated.any { it.faultId == "DL-9" && it.reason == "occlusion" })
        }
        // Owner decision 2026-11-16: with the legs (and so the hip) behind the plates, "leaning back at the top" is
        // not judged either.
        evaluation.repEvaluations.forEach { rep ->
            assertFalse(rep.faults.any { it.faultId == "DL-10" })
            assertTrue(rep.notEvaluated.any { it.faultId == "DL-10" && it.reason == "occlusion" })
        }
        // With the lockout in view the same lifter's lean-back is still judged (here: a clean lockout, no flag, and
        // not reported as hidden).
        val visible = segment(clean)
        val visibleEval = RulesEngine.evaluateSet(
            visible.stateMachineSnapshot.completedReps, LiftType.DEADLIFT, visible.nearSide, visible.scalePxPerCm,
            touchAndGo.anthropometry.heightCm, null, SquatDepthMode.COMPETITION, ThresholdConfig.DEFAULTS, LiftVariant.CONVENTIONAL
        )
        assertTrue(visibleEval.repEvaluations.all { rep -> rep.notEvaluated.none { it.faultId == "DL-10" || it.faultId == "DL-9" } })
        // With the share-of-frames requirement removed, the frames caught on the way up are judged as if they were
        // the lockout and the false flag comes back.
        val ungated = evaluate(ThresholdConfig.DEFAULTS.withOverride("dl9MinMeasuredLockoutFraction", 0.0))
        val falseFlags = ungated.repEvaluations.count { rep -> rep.faults.any { it.faultId == "DL-9" } }
        assertTrue("ungated false flags: $falseFlags", falseFlags > 0)
    }

    @Test
    fun `new limits are named settings`() {
        val descriptors = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        assertEquals("Segmentation", descriptors["segLockoutUprightBackAngleDeg"]?.section)
        assertEquals(72.0, descriptors["segLockoutUprightBackAngleDeg"]!!.defaultValue, 1e-9)
        assertEquals("Segmentation", descriptors["segTrailingPullMaxSpeedFraction"]?.section)
        assertEquals(1.3, descriptors["segTrailingPullMaxSpeedFraction"]!!.defaultValue, 1e-9)
        assertEquals("Segmentation", descriptors["segTrailingPullHoldSec"]?.section)
        assertEquals("Deadlift", descriptors["dl9MinMeasuredLockoutFraction"]?.section)
        assertEquals(0.5, descriptors["dl9MinMeasuredLockoutFraction"]!!.defaultValue, 1e-9)
    }
}
