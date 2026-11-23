package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CameraFollowPayload
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.KinematicSetPayload
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FollowBand
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FRG-1..9: the follow score of a set (how much of it the camera saw the parts the lift is counted from), what
 * the lifter is told about it (a fact; a fix only when the score is poor), and what the AI review is told.
 */
class FollowScoreTest {

    /** Frames of a synthetic set in which the lifter is tracked throughout. */
    private fun setFrames(lift: LiftType, reps: Int = 3): List<PoseFrame> = SyntheticLiftGenerator.generateRawFrames(
        SyntheticSetSpec(
            liftType = lift,
            cameraViewAngle = if (lift == LiftType.BENCH_PRESS) CameraViewAngle.OBLIQUE else CameraViewAngle.SIDE,
            repCount = reps
        )
    ).filter { it.numPosesDetected >= 1 } // the generator adds an empty lead-in; these tests place their own gaps

    private fun PoseFrame.hiding(vararg joints: LandmarkIndex): PoseFrame {
        val hidden = joints.map { it.index }.toSet()
        return copy(imageLandmarks = imageLandmarks.mapIndexed { i, lm -> if (i in hidden) lm.copy(visibility = 0.0) else lm })
    }

    private fun PoseFrame.noPose(): PoseFrame =
        copy(imageLandmarks = imageLandmarks.map { it.copy(visibility = 0.0) }, numPosesDetected = 0)

    /** Shrinks (or grows) the lifter in the picture around the picture centre. */
    private fun PoseFrame.scaled(factor: Double): PoseFrame = copy(
        imageLandmarks = imageLandmarks.map { it.copy(x = 0.5 + (it.x - 0.5) * factor, y = 0.5 + (it.y - 0.5) * factor) }
    )

    /** Applies [change] to the first [share] of the frames. */
    private fun List<PoseFrame>.onFirstShare(share: Double, change: (PoseFrame) -> PoseFrame): List<PoseFrame> {
        val n = (size * share).toInt()
        return mapIndexed { i, f -> if (i < n) change(f) else f }
    }

    private fun List<PoseFrame>.span(): Pair<Long, Long> = first().timestampMs to last().timestampMs

    private val knees = arrayOf(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE)
    private val elbows = arrayOf(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW)

    // ---- FRG-1/2: the score and its bands ----

    @Test
    fun everythingSeen_scoreIsFull_goodBand_factOnly() {
        for (lift in LiftType.values()) {
            val frames = setFrames(lift)
            val (start, end) = frames.span()
            val score = FollowScoreCalculator.compute(frames, lift, start, end)!!
            assertEquals("$lift", 1.0, score.score, 1e-9)
            assertEquals("$lift", FollowBand.GOOD, FollowScoreCalculator.band(score))
            assertNull("$lift: a good score comes with no advice (FRG-3)", FollowScoreCalculator.fixSentence(score))
            assertTrue(FollowScoreCalculator.factSentence(score).contains("for 100% of this set"))
            assertEquals(FollowScoreCalculator.followedParts(lift).map { it.name }.toSet(), score.seenByPart.keys)
        }
    }

    @Test
    fun partHiddenForThirtyPercent_poorBand_fixNamesThatPart() {
        val frames = setFrames(LiftType.BACK_SQUAT).onFirstShare(0.30) { it.hiding(*knees) }
        val (start, end) = frames.span()
        val score = FollowScoreCalculator.compute(frames, LiftType.BACK_SQUAT, start, end)!!
        assertEquals(0.70, score.score, 0.02)
        assertEquals("KNEES", score.leastSeenPart)
        assertEquals(FollowBand.POOR, FollowScoreCalculator.band(score))
        assertEquals(
            "Move the camera so nothing is between it and your knees.",
            FollowScoreCalculator.fixSentence(score)
        )
        assertTrue(FollowScoreCalculator.factSentence(score).startsWith("The camera saw your knees for 7"))
    }

    @Test
    fun partHiddenForFifteenPercent_fairBand_noAdvice() {
        val frames = setFrames(LiftType.BACK_SQUAT).onFirstShare(0.15) { it.hiding(*knees) }
        val (start, end) = frames.span()
        val score = FollowScoreCalculator.compute(frames, LiftType.BACK_SQUAT, start, end)!!
        assertEquals(FollowBand.FAIR, FollowScoreCalculator.band(score))
        assertNull("no advice unless the score is poor (FRG-3)", FollowScoreCalculator.fixSentence(score))
    }

    @Test
    fun deadliftKneesHiddenAllSet_doNotLowerTheScore() {
        val frames = setFrames(LiftType.DEADLIFT).map { it.hiding(*knees) }
        val (start, end) = frames.span()
        val score = FollowScoreCalculator.compute(frames, LiftType.DEADLIFT, start, end)!!
        assertEquals("plates hide the knees in a deadlift without affecting the count", 1.0, score.score, 1e-9)
        assertFalse(score.seenByPart.containsKey("KNEES"))
    }

    @Test
    fun onlyFramesBetweenFirstAndLastRepCount_wholeClipWhenNoRepFound() {
        val frames = setFrames(LiftType.BACK_SQUAT)
        val lost = frames.onFirstShare(0.40) { it.noPose() }
        val repStart = lost[(lost.size * 0.40).toInt()].timestampMs
        val repEnd = lost.last().timestampMs
        val overReps = FollowScoreCalculator.compute(lost, LiftType.BACK_SQUAT, repStart, repEnd)!!
        assertEquals("walking in before the first rep is not part of the set", 1.0, overReps.score, 1e-9)
        assertTrue(overReps.overReps)

        val wholeClip = FollowScoreCalculator.compute(lost, LiftType.BACK_SQUAT, null, null)!!
        assertEquals(0.60, wholeClip.score, 0.02)
        assertFalse(wholeClip.overReps)
        assertTrue(FollowScoreCalculator.factSentence(wholeClip).endsWith("of this recording."))
    }

    @Test
    fun wholeLifterLost_fixSpeaksOfTheLifterNotOnePart() {
        val frames = setFrames(LiftType.BACK_SQUAT).onFirstShare(0.40) { it.noPose() }
        val (start, end) = frames.span()
        val score = FollowScoreCalculator.compute(frames, LiftType.BACK_SQUAT, start, end)!!
        assertEquals(FollowBand.POOR, FollowScoreCalculator.band(score))
        assertEquals(FollowScoreCalculator.WHOLE_LIFTER_FIX, FollowScoreCalculator.fixSentence(score))
    }

    @Test
    fun tooFewFrames_noScore() {
        val frames = setFrames(LiftType.BACK_SQUAT).take(5)
        assertNull(FollowScoreCalculator.compute(frames, LiftType.BACK_SQUAT, null, null))
        assertNull(FollowScoreCalculator.compute(emptyList(), LiftType.BACK_SQUAT, null, null))
    }

    @Test
    fun storedFormRoundTrips_andBadTextIsIgnored() {
        val frames = setFrames(LiftType.BENCH_PRESS).onFirstShare(0.30) { it.hiding(*elbows) }
        val score = FollowScoreCalculator.compute(frames, LiftType.BENCH_PRESS, null, null)!!
        assertEquals(score, FollowScoreCalculator.decode(FollowScoreCalculator.encode(score)))
        assertNull(FollowScoreCalculator.decode(null))
        assertNull(FollowScoreCalculator.decode("not json"))
    }

    // ---- FRG-6(a): bench, too small in the picture ----

    @Test
    fun benchPoorAndSmallInPicture_fixIsMoveCloser_largeLifterGetsThePartNamed() {
        val base = setFrames(LiftType.BENCH_PRESS)
        val baseHeight = FollowScoreCalculator.medianLifterHeightFraction(base)!!
        val minHeight = ThresholdConfig.DEFAULTS.frgBenchMinLifterHeightFraction

        val small = base.map { it.scaled(0.30 / baseHeight) }.onFirstShare(0.40) { it.hiding(*elbows) }
        val smallScore = FollowScoreCalculator.compute(small, LiftType.BENCH_PRESS, null, null)!!
        assertTrue(smallScore.lifterHeightFraction!! < minHeight)
        assertEquals(FollowScoreCalculator.MOVE_CLOSER_FIX, FollowScoreCalculator.fixSentence(smallScore))

        val large = base.map { it.scaled(0.45 / baseHeight) }.onFirstShare(0.40) { it.hiding(*elbows) }
        val largeScore = FollowScoreCalculator.compute(large, LiftType.BENCH_PRESS, null, null)!!
        assertTrue(largeScore.lifterHeightFraction!! >= minHeight)
        assertEquals(
            "Move the camera so nothing is between it and your elbows.",
            FollowScoreCalculator.fixSentence(largeScore)
        )
    }

    @Test
    fun benchSmallButFollowedWell_noAdvice() {
        val base = setFrames(LiftType.BENCH_PRESS)
        val baseHeight = FollowScoreCalculator.medianLifterHeightFraction(base)!!
        val small = base.map { it.scaled(0.30 / baseHeight) }
        val score = FollowScoreCalculator.compute(small, LiftType.BENCH_PRESS, null, null)!!
        assertEquals(FollowBand.GOOD, FollowScoreCalculator.band(score))
        assertNull("size alone is not a reason to speak (FRG-3)", FollowScoreCalculator.fixSentence(score))
    }

    @Test
    fun smallLifterOnOtherLifts_isNotAReasonForMoveCloser() {
        val base = setFrames(LiftType.DEADLIFT)
        val baseHeight = FollowScoreCalculator.medianLifterHeightFraction(base)!!
        val small = base.map { it.scaled(0.20 / baseHeight) }
            .onFirstShare(0.40) { it.hiding(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST) }
        val score = FollowScoreCalculator.compute(small, LiftType.DEADLIFT, null, null)!!
        assertEquals(
            "Move the camera so nothing is between it and your hands.",
            FollowScoreCalculator.fixSentence(score)
        )
    }

    // ---- FRG-5: "Coach, check camera" from the lifting position ----

    @Test
    fun checkCamera_benchLyingAndSmall_saysMoveCloser_uprightLifterIsNotJudgedOnSize() {
        val lying = setFrames(LiftType.BENCH_PRESS, reps = 1).first()
        assertEquals("the bench start position is lying down", true, FollowScoreCalculator.isLying(lying))
        val lyingHeight = FollowScoreCalculator.lifterHeightFraction(lying)!!
        val smallLying = List(90) { i -> lying.scaled(0.30 / lyingHeight).copy(frameIndex = i, timestampMs = i * 33L) }
        val result = TrackingCheck.evaluateBeforeSet(smallLying, LiftType.BENCH_PRESS)
        assertEquals(TrackingCheckVerdict.TOO_SMALL, result.verdict)
        assertEquals(TrackingCheck.BENCH_TOO_SMALL_MESSAGE, result.message)

        val largeLying = List(90) { i -> lying.scaled(0.45 / lyingHeight).copy(frameIndex = i, timestampMs = i * 33L) }
        assertEquals(TrackingCheckVerdict.GOOD, TrackingCheck.evaluateBeforeSet(largeLying, LiftType.BENCH_PRESS).verdict)

        // Standing in front of the bench says nothing about the size under the bar: no size verdict.
        val standing = setFrames(LiftType.BACK_SQUAT, reps = 1).first()
        assertEquals(false, FollowScoreCalculator.isLying(standing))
        val standingHeight = FollowScoreCalculator.lifterHeightFraction(standing)!!
        val smallStanding = List(90) { i -> standing.scaled(0.30 / standingHeight).copy(frameIndex = i, timestampMs = i * 33L) }
        val standingResult = TrackingCheck.evaluateBeforeSet(smallStanding, LiftType.BENCH_PRESS)
        assertFalse(standingResult.verdict == TrackingCheckVerdict.TOO_SMALL)
    }

    // ---- FRG-4/FRG-8: what the AI review is told ----

    private fun promptWith(follow: CameraFollowPayload?): String = GeminiDynamicPromptBuilder.buildUserContextText(
        GeminiDynamicPromptParams(
            liftDisplayName = "Bench Press",
            variantDisplayName = "Flat",
            loadValue = 100.0,
            loadUnitsSymbol = "kg",
            targetReps = 6,
            lifterHeightCm = 180.0,
            experienceLevel = "Intermediate",
            coachNotes = "",
            cameraFollow = follow,
            sentClipDurationSec = 30.0,
            wasClipCappedTo90Sec = false,
            sampledFps = 8,
            kinematicJson = "{}"
        )
    )

    @Test
    fun aiRequest_carriesMeasuredShares_andAsksForCameraFeedbackOnlyWhenPoor() {
        val frames = setFrames(LiftType.BENCH_PRESS)
        val good = KinematicJsonBuilder.cameraFollowPayload(FollowScoreCalculator.compute(frames, LiftType.BENCH_PRESS, null, null)!!)
        assertEquals("GOOD", good.band)
        val goodPrompt = promptWith(good)
        assertTrue(goodPrompt, goodPrompt.contains("shoulders 100%, elbows 100%, hands 100%; lowest 100% (good)"))
        assertTrue(goodPrompt.contains("Set `camera_feedback` to null"))
        assertFalse(goodPrompt.contains("followed this set poorly"))

        val poorFrames = frames.onFirstShare(0.40) { it.hiding(*elbows) }
        val poor = KinematicJsonBuilder.cameraFollowPayload(FollowScoreCalculator.compute(poorFrames, LiftType.BENCH_PRESS, null, null)!!)
        assertEquals("POOR", poor.band)
        val poorPrompt = promptWith(poor)
        assertTrue(poorPrompt.contains("The camera followed this set poorly."))
        assertTrue(poorPrompt.contains("Do not recommend a camera angle or height."))
        assertFalse(poorPrompt.contains("Set `camera_feedback` to null"))

        val unknownPrompt = promptWith(null)
        assertTrue("without a measurement the AI is not asked about the camera", unknownPrompt.contains("Set `camera_feedback` to null"))

        for (prompt in listOf(goodPrompt, poorPrompt, unknownPrompt)) {
            assertFalse("FRG-8: the framing colour is no longer sent", prompt.contains("framing status", ignoreCase = true))
        }
    }

    @Test
    fun kinematicJson_carriesCameraFollow_notTheFramingColour() {
        val follow = KinematicJsonBuilder.cameraFollowPayload(
            FollowScoreCalculator.compute(setFrames(LiftType.BENCH_PRESS), LiftType.BENCH_PRESS, null, null)!!
        )
        val payload = KinematicSetPayload(
            lift = "BENCH_PRESS", variant = "FLAT_BENCH", load = 100.0, units = "kg", cameraSide = "L",
            cameraFollow = follow, scalePxPerCm = 3.0, poseFpsStats = PoseFpsStats(30.0, 27.0),
            repCount = 0, failedReps = 0, setDurationSec = 10.0, reps = emptyList()
        )
        val jsonText = KinematicJsonBuilder.buildJsonString(payload)
        assertTrue(jsonText.contains("\"camera_follow\""))
        assertTrue(jsonText.contains("\"seen_share\""))
        assertFalse(jsonText.contains("framing_status"))
    }

    @Test
    fun coachingReference_noLongerTellsTheAiToReportFramingColourOrCameraAngles() {
        val reference = GeminiContract.buildStaticCoachingPrefix()
        assertFalse(reference.contains("framing was amber"))
        assertFalse(reference.contains("front-oblique or front view helps"))
        assertTrue(reference.contains("Write `camera_feedback` only when the set context asks for it."))
    }

    // ---- FRG-2: named thresholds ----

    @Test
    fun bandsAndSizeLine_areNamedThresholds() {
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(0.90, map["frgGoodMinSeenFraction"]!!, 1e-9)
        assertEquals(0.80, map["frgPoorBelowSeenFraction"]!!, 1e-9)
        assertEquals(0.38, map["frgBenchMinLifterHeightFraction"]!!, 1e-9)
        assertNotNull(map["frgLyingMaxTorsoRiseFraction"])
        assertNotNull(map["frgLastSetMaxAgeMin"])
        val stricter = ThresholdConfig.fromMap(map + ("frgGoodMinSeenFraction" to 0.99) + ("frgPoorBelowSeenFraction" to 0.95))
        val frames = setFrames(LiftType.BACK_SQUAT).onFirstShare(0.08) { it.hiding(*knees) }
        val score = FollowScoreCalculator.compute(frames, LiftType.BACK_SQUAT, null, null)!!
        assertEquals(FollowBand.GOOD, FollowScoreCalculator.band(score))
        assertEquals(FollowBand.POOR, FollowScoreCalculator.band(score, stricter))
    }
}
