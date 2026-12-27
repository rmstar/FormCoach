package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.cues.LiveCueViewHolds
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCheckNotes
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.live.LiveFrameOutcome
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.state.SetState
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_LIVE1 (SEG-1, SEG-5, SEG-6, FRM-9, TRK-6, TRK-7, CUE-4, CUE-7, CUE-10): Start starts the live coach, and the
 * coach says so when it cannot coach.
 *
 * Owner report 2026-12-13/14: no counts and no cues on most sets, and no word about why. The coach only started
 * once the whole camera checklist passed; started, it almost never saw the lifter pause between reps; and when
 * form cues were off it said nothing.
 *
 * The sessions here are built the way the app builds them: [app] passes requireGreenFramingForAutoArm = false.
 */
class LiveStartAndNoticesTest {

    private class Run(val outcomes: List<LiveFrameOutcome>, val summary: LiveCompletedSetSummary) {
        /** What the app says: once recording has begun it drops the "Ready." of the camera checklist (FRM-8). */
        val spoken get() = outcomes.flatMap { it.utterancesToSpeak }.filter { it.eventOrFaultId != LiveCoachingSession.FRAMING_READY_EVENT }
        val notices get() = outcomes.mapNotNull { it.notice }
        val counts get() = spoken.filter { it.eventOrFaultId == "REP_COUNT" }.map { it.text }
        val formCuesSpoken get() = spoken.filter { it.eventOrFaultId != "REP_COUNT" && !it.eventOrFaultId.startsWith("TRK-") }
        fun stateWhenSpoken(eventId: String): SetState =
            outcomes.first { o -> o.utterancesToSpeak.any { it.eventOrFaultId == eventId } }.stateSnapshot.state
        fun timeWhenSpoken(eventId: String): Long =
            outcomes.first { o -> o.utterancesToSpeak.any { it.eventOrFaultId == eventId } }.smoothedFrame.timestampMs
    }

    private fun app(
        liftType: LiftType,
        scalePxPerCm: Double = 3.5,
        mode: CueTimingMode = CueTimingMode.MODE_A,
        countAloud: Boolean = true,
        previousNotice: String? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        requireGreenChecklist: Boolean = false
    ) = LiveCoachingSession(
        liftType = liftType,
        cueTimingMode = mode,
        countRepsAloud = countAloud,
        initialScalePxPerCm = scalePxPerCm,
        thresholds = thresholds,
        requireGreenFramingForAutoArm = requireGreenChecklist,
        previousCountingOnlyNotice = previousNotice
    )

    private fun run(session: LiveCoachingSession, frames: List<PoseFrame>): Run {
        val outcomes = frames.map { session.processFrame(it, currentPoseFps = 30.0) }
        return Run(outcomes, session.triggerManualEndSet(frames.last().timestampMs + 33L))
    }

    private fun frames(spec: SyntheticSetSpec) = SyntheticLiftGenerator.generateRawFrames(spec)

    private fun PoseFrame.mapLandmarks(transform: (Int, com.example.formcoach.core.pose.Landmark2D) -> com.example.formcoach.core.pose.Landmark2D) =
        copy(imageLandmarks = imageLandmarks.mapIndexed(transform))

    /**
     * The camera at about 45 degrees: the far shoulder appears well to the side of the near one, half hidden
     * behind the body (so the rep counting, which follows the near side, is not disturbed).
     */
    private fun PoseFrame.filmedAtAnAngle(): PoseFrame = mapLandmarks { i, lm ->
        if (i == LandmarkIndex.RIGHT_SHOULDER.index) lm.copy(x = (lm.x + 0.22).coerceAtMost(0.92), visibility = 0.3) else lm
    }

    /** The whole lifter lower in the picture, so that the feet are inside the margin at its bottom edge. */
    private fun List<PoseFrame>.withFeetAtTheBottomEdge(ankleY: Double = 0.97): List<PoseFrame> {
        val lowestAnkle = first().let { maxOf(it.imageLandmark(LandmarkIndex.LEFT_ANKLE).y, it.imageLandmark(LandmarkIndex.RIGHT_ANKLE).y) }
        val dy = ankleY - lowestAnkle
        return map { f -> f.mapLandmarks { _, lm -> lm.copy(y = lm.y + dy) } }
    }

    private fun PoseFrame.withVisibility(visibility: Double, vararg parts: LandmarkIndex): PoseFrame {
        val hidden = parts.map { it.index }.toSet()
        return mapLandmarks { i, lm -> if (i in hidden) lm.copy(visibility = visibility) else lm }
    }

    private val squat = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, setupHoldSec = 2.5, interRepPauseSec = 1.2)
    private val deadlift = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, setupHoldSec = 2.5, interRepPauseSec = 1.2)
    private val press = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 2, setupHoldSec = 2.5, interRepPauseSec = 1.2)

    // ---- SEG-1 / SEG-6: Start starts the coach ----

    @Test
    fun `SEG-1 after Start the coach starts and counts aloud with the camera checklist failing`() {
        // The lifter fills a third of the picture's height: the checklist's distance item (FRM-3, 45 to 85%) fails
        val far = squat.copy(scalePxPerCm = 1.4)
        val farFrames = frames(far)

        val withApp = run(app(LiftType.BACK_SQUAT, scalePxPerCm = far.scalePxPerCm), farFrames)
        assertTrue(
            "fixture: the distance item fails and the checklist is not green",
            withApp.outcomes.take(30).all { !it.framingStatus.distanceOk && it.framingStatus.overallState != FramingOverallState.GREEN }
        )
        assertEquals(3, withApp.summary.stateSnapshot.repCount)
        assertEquals("SEG-6: every rep is counted aloud", listOf("1", "2", "3"), withApp.counts)
        assertFalse("FRM-9: distance does not turn form cues off", withApp.summary.sideViewChecksDisabled)
        assertTrue("no notice: nothing is wrong that the lifter needs to change", withApp.notices.isEmpty())
        assertNull(withApp.summary.countingOnlyNotice)

        // What the app did before: the coach waited for the whole checklist and never started
        val waitingForChecklist = run(
            app(LiftType.BACK_SQUAT, scalePxPerCm = far.scalePxPerCm, requireGreenChecklist = true),
            farFrames
        )
        assertEquals(0, waitingForChecklist.summary.stateSnapshot.repCount)
        assertTrue(waitingForChecklist.counts.isEmpty())
    }

    // ---- TRK-6: counting only ----

    private fun assertCountingOnly(run: Run, sentence: String, reps: Int) {
        assertEquals("the coach still counts", reps, run.summary.stateSnapshot.repCount)
        assertEquals((1..reps).map { it.toString() }, run.counts)
        assertTrue("FRM-9: form cues are off for the set", run.summary.sideViewChecksDisabled)
        assertEquals("no form cue is spoken", emptyList<String>(), run.formCuesSpoken.map { it.text })
        assertEquals("said once, in full", listOf(sentence), run.spoken.filter { it.eventOrFaultId == "TRK-6" }.map { it.text })
        assertEquals("shown once", listOf(sentence), run.notices.map { it.text })
        assertEquals(sentence, run.notices.single().spokenText)
        assertEquals(LiveNotices.COUNTING_ONLY_EVENT, run.notices.single().eventId)
        val logged = run.summary.cueLogs.filter { it.faultIdOrEvent == "TRK-6" }
        assertEquals("CUE-10: kept with the set's voice cues", listOf(sentence), logged.map { it.text })
        assertTrue(logged.single().delivered)
        assertEquals(sentence, run.summary.countingOnlyNotice)
        assertEquals("spoken in the start position, before the first rep", SetState.SETUP, run.stateWhenSpoken("TRK-6"))
        assertTrue(
            "after \"Recording.\" has been said",
            run.timeWhenSpoken("TRK-6") >= (ThresholdConfig.DEFAULTS.frmNoticeGapAfterSpeechSec * 1000).toLong()
        )
        assertTrue("TRK-7 is for a start position that is not found", run.spoken.none { it.eventOrFaultId == "TRK-7" })
    }

    @Test
    fun `TRK-6 the lifter at the edge of the picture is told to move the phone back`() {
        val run = run(app(LiftType.BACK_SQUAT), frames(squat).withFeetAtTheBottomEdge())
        assertCountingOnly(run, "Counting only. You're at the edge of the picture. Move the phone back.", reps = 3)
        assertEquals(LiveCheckNotes.NOT_IN_PICTURE, run.summary.framingDegradedNote)
    }

    @Test
    fun `TRK-6 a hidden part is named`() {
        // The press is counted from shoulders, hips and hands; the form checks also need the legs
        val kneesHidden = frames(press).map { it.withVisibility(0.1, LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE) }
        assertCountingOnly(
            run(app(LiftType.OVERHEAD_PRESS), kneesHidden),
            "Counting only. I can't see your knees. Something may be in the way.",
            reps = 2
        )
        // A plate in front of the head: a squat is counted without it, the form checks need it (FRM-1)
        val headHidden = frames(squat).map { it.withVisibility(0.1, LandmarkIndex.NOSE) }
        assertCountingOnly(
            run(app(LiftType.BACK_SQUAT), headHidden),
            "Counting only. I can't see your head. Something may be in the way.",
            reps = 3
        )
        // The plates in front of the feet: a deadlift is counted without them
        val feetHidden = frames(deadlift).map { it.withVisibility(0.2, LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE) }
        assertCountingOnly(
            run(app(LiftType.DEADLIFT), feetHidden),
            "Counting only. I can't see your feet. Something may be in the way.",
            reps = 2
        )
    }

    @Test
    fun `TRK-6 a camera view the form checks cannot use gets the advice for that lift`() {
        assertCountingOnly(
            run(app(LiftType.DEADLIFT), frames(deadlift).map { it.filmedAtAnAngle() }),
            "Counting only. For form cues, film deadlifts from the side.",
            reps = 2
        )
        assertCountingOnly(
            run(app(LiftType.OVERHEAD_PRESS), frames(press).map { it.filmedAtAnAngle() }),
            "Counting only. For form cues, film the press from the side.",
            reps = 2
        )
        val squatAtAnAngle = run(app(LiftType.BACK_SQUAT), frames(squat).map { it.filmedAtAnAngle() })
        assertCountingOnly(squatAtAnAngle, "Counting only. For knee and hip cues, film from straight in front or behind.", reps = 3)
        assertEquals(LiveCheckNotes.SIDE_VIEW_CUES_OFF, squatAtAnAngle.summary.framingDegradedNote)
    }

    @Test
    fun `TRK-6 the next set with the same problem gets the short form, a different problem the whole sentence`() {
        val angled = frames(deadlift).map { it.filmedAtAnAngle() }
        val first = run(app(LiftType.DEADLIFT), angled)
        assertEquals(LiveNotices.DEADLIFT_NOT_FROM_SIDE, first.summary.countingOnlyNotice)

        val second = run(app(LiftType.DEADLIFT, previousNotice = first.summary.countingOnlyNotice), angled)
        assertEquals("said short", listOf("Counting only."), second.spoken.filter { it.eventOrFaultId == "TRK-6" }.map { it.text })
        assertEquals("the screen still shows the whole sentence", LiveNotices.DEADLIFT_NOT_FROM_SIDE, second.notices.single().text)
        assertEquals("Counting only.", second.notices.single().spokenText)
        assertEquals("Counting only.", second.summary.cueLogs.single { it.faultIdOrEvent == "TRK-6" }.text)
        assertEquals("the set after it is short again", LiveNotices.DEADLIFT_NOT_FROM_SIDE, second.summary.countingOnlyNotice)

        val otherProblem = run(app(LiftType.DEADLIFT, previousNotice = LiveNotices.AT_EDGE), angled)
        assertEquals(
            listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE),
            otherProblem.spoken.filter { it.eventOrFaultId == "TRK-6" }.map { it.text }
        )
    }

    @Test
    fun `TRK-6 silent mode shows the notice and does not speak it`() {
        val run = run(app(LiftType.DEADLIFT, mode = CueTimingMode.MODE_C), frames(deadlift).map { it.filmedAtAnAngle() })
        assertTrue("nothing is spoken in silent mode", run.spoken.isEmpty())
        assertEquals(listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE), run.notices.map { it.text })
        assertNull(run.notices.single().spokenText)
        val logged = run.summary.cueLogs.single { it.faultIdOrEvent == "TRK-6" }
        assertFalse(logged.delivered)
        assertEquals("mode_c_silent", logged.suppressedReason)
        assertEquals(LiveNotices.DEADLIFT_NOT_FROM_SIDE, logged.text)
    }

    @Test
    fun `TRK-6 never starts during a rep, it waits for the rest after one`() {
        // The first rep begins half a second after Start, before "Recording." is over
        val quickStart = squat.copy(setupHoldSec = 0.5, interRepPauseSec = 2.6)
        val rested = run(app(LiftType.BACK_SQUAT), frames(quickStart).map { it.filmedAtAnAngle() })
        assertEquals(listOf(LiveNotices.SQUAT_AT_AN_ANGLE), rested.spoken.filter { it.eventOrFaultId == "TRK-6" }.map { it.text })
        assertEquals("between reps", SetState.PAUSE, rested.stateWhenSpoken("TRK-6"))
        val firstCountAt = rested.outcomes.first { o -> o.utterancesToSpeak.any { it.eventOrFaultId == "REP_COUNT" } }.smoothedFrame.timestampMs
        assertTrue(
            "after the count has been said",
            rested.timeWhenSpoken("TRK-6") - firstCountAt >= (ThresholdConfig.DEFAULTS.frmNoticeGapAfterSpeechSec * 1000).toLong()
        )
        assertEquals(3, rested.summary.stateSnapshot.repCount)

        // TRK-4: from the moment the first rep is done the app knows a notice is on its way, before it is said,
        // so that the first-rep check does not speak as well
        val session = app(LiftType.BACK_SQUAT)
        var noticeSeen = false
        var dueBeforeSaid = false
        for (f in frames(quickStart).map { it.filmedAtAnAngle() }) {
            val out = session.processFrame(f, currentPoseFps = 30.0)
            if (out.notice != null) noticeSeen = true
            if (!noticeSeen && out.stateSnapshot.completedReps.size == 1) {
                assertTrue("a notice is due at ${f.timestampMs} ms", session.countingOnlyNoticeGivenOrDue)
                dueBeforeSaid = true
            }
        }
        assertTrue("fixture: the first rep was done before the notice was said", dueBeforeSaid)
        assertTrue(session.countingOnlyNoticeGivenOrDue)
        val sideOn = app(LiftType.BACK_SQUAT)
        frames(quickStart).forEach { sideOn.processFrame(it, currentPoseFps = 30.0) }
        assertFalse("nothing is due on a set whose form cues are on", sideOn.countingOnlyNoticeGivenOrDue)

        // Touch and go: no rest long enough until the set is done. It is said after the last rep.
        val touchAndGo = squat.copy(setupHoldSec = 0.5, interRepPauseSec = 0.2, leadOutSec = 3.0)
        val noRest = run(app(LiftType.BACK_SQUAT), frames(touchAndGo).map { it.filmedAtAnAngle() })
        assertEquals(listOf("1", "2", "3"), noRest.counts)
        val lastCountAt = noRest.outcomes.last { o -> o.utterancesToSpeak.any { it.eventOrFaultId == "REP_COUNT" } }.smoothedFrame.timestampMs
        assertEquals(1, noRest.spoken.count { it.eventOrFaultId == "TRK-6" })
        assertTrue("after the last count", noRest.timeWhenSpoken("TRK-6") > lastCountAt)
        assertTrue(
            "no notice starts while a rep is under way",
            (rested.outcomes + noRest.outcomes).none { it.notice != null && it.stateSnapshot.state == SetState.REP }
        )
    }

    // ---- FRM-9: the gate is judged over the setup ----

    private val deadliftWithSetupFault = deadlift.copy(setupHoldSec = 6.0, injectedFaults = listOf(FaultInjection("DL-2", 14.5)))

    @Test
    fun `FRM-9 one bad stretch as the start position is found does not turn the form cues off`() {
        // A tenth of a second of bad frames around the moment the coach finds the start position
        val frames = frames(deadliftWithSetupFault).map { f -> if (f.timestampMs in 200L..350L) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), frames)
        assertFalse("form cues are on for the set", run.summary.sideViewChecksDisabled)
        assertNull(run.summary.framingDegradedNote)
        assertTrue("no notice", run.notices.isEmpty())
        assertTrue("the setup cue is spoken: ${run.spoken.map { it.eventOrFaultId }}", run.spoken.any { it.eventOrFaultId == "DL-2" })
    }

    @Test
    fun `FRM-9 form cues come back when the picture is fixed before the first rep`() {
        // At an angle for the first 2.5 s of the setup, then from the side; the first rep begins at 6 s
        val frames = frames(deadliftWithSetupFault).map { f -> if (f.timestampMs < 2500L) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), frames)
        assertEquals(
            "told once while the picture was wrong",
            listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE),
            run.spoken.filter { it.eventOrFaultId == "TRK-6" }.map { it.text }
        )
        assertTrue(run.timeWhenSpoken("TRK-6") < 2500L)
        assertFalse("form cues are back on for the set", run.summary.sideViewChecksDisabled)
        assertNull(run.summary.framingDegradedNote)
        val setupCueAt = run.outcomes.first { o -> o.utterancesToSpeak.any { it.eventOrFaultId == "DL-2" } }.smoothedFrame.timestampMs
        assertTrue("the setup cue is spoken once the picture is right ($setupCueAt ms)", setupCueAt >= 2500L)

        // Not fixed: the cues stay off and the setup cue is never spoken
        val notFixed = run(app(LiftType.DEADLIFT), frames(deadliftWithSetupFault).map { it.filmedAtAnAngle() })
        assertTrue(notFixed.summary.sideViewChecksDisabled)
        assertTrue(notFixed.spoken.none { it.eventOrFaultId == "DL-2" })
    }

    @Test
    fun `FRM-9 a start that looked wrong for a moment is not told it is counting only`() {
        // The owner's 2026-11-28 9:32 PM box squat: the picture read as filmed at an angle for the first half second
        // of the setup and from the side after it. The notice was due at 1.5 s, a moment before the cues came on.
        val frames = frames(deadliftWithSetupFault).map { f -> if (f.timestampMs < 900L) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), frames)
        assertTrue("no notice: ${run.notices.map { it.text }}", run.notices.isEmpty())
        assertNull(run.summary.countingOnlyNotice)
        assertFalse("form cues are on for the set", run.summary.sideViewChecksDisabled)
        assertTrue("the setup cue is spoken", run.spoken.any { it.eventOrFaultId == "DL-2" })
    }

    @Test
    fun `FRM-9 once told, a moment of looking right before the first rep does not bring the form cues back`() {
        // At an angle, but for the last 1.2 s before the first rep (6 s): the lifter did not move the phone
        val frames = frames(deadliftWithSetupFault).map { f -> if (f.timestampMs !in 4800L until 6000L) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), frames)
        assertEquals(listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE), run.notices.map { it.text })
        assertTrue(run.timeWhenSpoken("TRK-6") < 2000L)
        assertTrue("the coach does not go back on what it said", run.summary.sideViewChecksDisabled)
        assertEquals("no form cue is spoken", emptyList<String>(), run.formCuesSpoken.map { it.eventOrFaultId })
        assertEquals(2, run.summary.stateSnapshot.repCount)

        // How long the picture must stay right is a named setting: at half a second the cues come back
        val quick = ThresholdConfig.DEFAULTS.withOverride("frmFormCueGateReopenSec", 0.5)
        val reopened = run(app(LiftType.DEADLIFT, thresholds = quick), frames)
        assertEquals(listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE), reopened.notices.map { it.text })
        assertFalse(reopened.summary.sideViewChecksDisabled)
        assertEquals(2.0, ThresholdConfig.DEFAULTS.frmFormCueGateReopenSec, 1e-9)
    }

    @Test
    fun `FRM-9 a set that goes into its first rep before the gate is decided is judged on most of its setup frames`() {
        // The first rep begins less than half a second after the coach finds the start position: Start is pressed
        // when the lifter is already at the bar (the first 0.4 s of the generated setup are left out)
        val whole = frames(deadlift.copy(interRepPauseSec = 2.6, setupHoldSec = 0.8))
        val quickFrames = whole.drop(12).map { it.copy(frameIndex = it.frameIndex - 12, timestampMs = it.timestampMs - whole[12].timestampMs) }
        val clean = run(app(LiftType.DEADLIFT), quickFrames)
        val setupAt = clean.outcomes.first { it.stateSnapshot.state == SetState.SETUP }.smoothedFrame.timestampMs
        val repAt = clean.outcomes.first { it.stateSnapshot.state == SetState.REP }.smoothedFrame.timestampMs
        assertTrue(
            "fixture: the first rep begins before the gate is decided (setup $setupAt ms, rep $repAt ms)",
            repAt - setupAt in 200L until (ThresholdConfig.DEFAULTS.frmFormCueGateSettleSec * 1000).toLong()
        )
        assertFalse(clean.summary.sideViewChecksDisabled)

        // The last three frames of the setup, and the first rep, read as filmed at an angle
        val badAtTheEnd = quickFrames.map { f -> if (f.timestampMs in (repAt - 100L)..(repAt + 400L)) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), badAtTheEnd)
        assertFalse("most of the setup was from the side: form cues are on", run.summary.sideViewChecksDisabled)
        assertTrue("no notice: ${run.notices.map { it.text }}", run.notices.isEmpty())
        assertEquals(2, run.summary.stateSnapshot.repCount)

        // Most of the setup at an angle: the cues are off, and the lifter is told in the first rest
        val mostlyBad = quickFrames.map { f -> if (f.timestampMs <= repAt + 400L && f.timestampMs !in (repAt - 100L)..repAt) f.filmedAtAnAngle() else f }
        val closed = run(app(LiftType.DEADLIFT), mostlyBad)
        assertTrue(closed.summary.sideViewChecksDisabled)
        assertEquals(listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE), closed.notices.map { it.text })
        assertEquals(SetState.PAUSE, closed.stateWhenSpoken("TRK-6"))
    }

    @Test
    fun `FRM-9 the gate stays as it was once the first rep has begun`() {
        // From the side through the setup; at an angle from the first rep on (the phone was knocked)
        val firstRepAt = (deadlift.setupHoldSec * 1000).toLong()
        val frames = frames(deadlift).map { f -> if (f.timestampMs >= firstRepAt) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), frames)
        assertFalse(run.summary.sideViewChecksDisabled)
        assertTrue("no notice once the set is under way", run.notices.isEmpty())
    }

    @Test
    fun `FRM-9 decided open, the gate stays open when the lifter looks different later in the setup`() {
        // From the side for the first second and a half of the setup. Then the lifter bends to the bar and the
        // far shoulder swings into view: the picture reads as filmed at an angle until the set is over. The camera
        // has not moved, so the form cues stay on and nothing is said (measured in the replay of the owner's sets:
        // a gate that followed the picture through the setup gave a notice on 21 of 53 sets, 8 of them wrongly).
        val frames = frames(deadliftWithSetupFault).map { f -> if (f.timestampMs >= 1500L) f.filmedAtAnAngle() else f }
        val run = run(app(LiftType.DEADLIFT), frames)
        assertTrue(
            "fixture: read frame by frame, the picture is wrong from 1.5 s on",
            run.outcomes.filter { it.smoothedFrame.timestampMs in 2500L..5500L }.all { it.framingStatus.viewAngle == CameraViewAngle.OBLIQUE }
        )
        assertFalse("form cues stay on for the set", run.summary.sideViewChecksDisabled)
        assertNull(run.summary.framingDegradedNote)
        assertTrue("no notice: ${run.notices.map { it.text }}", run.notices.isEmpty())
        assertNull(run.summary.countingOnlyNotice)
        assertEquals(2, run.summary.stateSnapshot.repCount)

        // The same picture from the first frame of the setup is a camera at an angle, and is told so
        val fromTheStart = run(app(LiftType.DEADLIFT), frames(deadliftWithSetupFault).map { it.filmedAtAnAngle() })
        assertTrue(fromTheStart.summary.sideViewChecksDisabled)
        assertEquals(listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE), fromTheStart.notices.map { it.text })
    }

    // ---- TRK-7: the start position is not found ----

    private fun held(frame: PoseFrame, seconds: Double): List<PoseFrame> =
        List((seconds * 30).toInt()) { i -> frame.copy(frameIndex = i, timestampMs = i * 33L) }

    @Test
    fun `TRK-7 six seconds after Start with nobody in the picture the coach says so, once`() {
        val nobody = frames(squat).first().copy(numPosesDetected = 0)
        val run = run(app(LiftType.BACK_SQUAT), held(nobody, seconds = 13.0))
        assertEquals(listOf("I can't see you. Step into the picture."), run.spoken.map { it.text })
        assertEquals(listOf(LiveNotices.START_NOT_FOUND_EVENT), run.notices.map { it.eventId })
        val saidAt = run.timeWhenSpoken("TRK-7")
        assertTrue("not before six seconds ($saidAt ms)", saidAt >= 6000L)
        assertTrue("and not long after", saidAt < 6200L)
        val logged = run.summary.cueLogs.single { it.faultIdOrEvent == "TRK-7" }
        assertTrue(logged.delivered)
        assertEquals(0, run.summary.stateSnapshot.repCount)
        assertNull("it is not a counting-only notice", run.summary.countingOnlyNotice)
    }

    @Test
    fun `TRK-7 a lifter the coach sees but cannot place is told what it cannot see, or to check the lift`() {
        val standing = frames(squat).first()

        // The knees are hidden: a squat cannot be started or counted
        val kneesHidden = standing.withVisibility(0.1, LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE)
        val hidden = run(app(LiftType.BACK_SQUAT), held(kneesHidden, seconds = 8.0))
        val expectedKneesMsg = TrackingCheck.beforeSetPartsHiddenMessage(
            listOf(com.example.formcoach.core.pose.TrackedPart.KNEES),
            LiftType.BACK_SQUAT,
            com.example.formcoach.core.pose.FramingEvaluator.classifyViewAngle(kneesHidden)
        )
        assertEquals(listOf(expectedKneesMsg), hidden.spoken.map { it.text })

        // Everything is in view, but a lifter standing upright is not at the start of a deadlift
        val wrongLift = run(app(LiftType.DEADLIFT), held(standing, seconds = 8.0))
        assertEquals(listOf("I can't find your start position. Check the lift selected."), wrongLift.spoken.map { it.text })
        assertEquals(listOf(LiveNotices.START_NOT_FOUND), wrongLift.notices.map { it.text })

        // Bench selected for a squat (the owner's 2026-11-30 9:18 PM set): whatever the bench camera check would say
        // about the angle, the advice is to check the lift
        val benchSelected = run(app(LiftType.BENCH_PRESS), held(standing, seconds = 8.0))
        assertEquals(listOf(LiveNotices.START_NOT_FOUND), benchSelected.spoken.map { it.text })
    }

    @Test
    fun `TRK-7 is not said when the coach has found the start position, and the delay is a named setting`() {
        // The lifter stands in the start position for nine seconds before the first rep
        val longSetup = run(app(LiftType.BACK_SQUAT), frames(squat.copy(setupHoldSec = 9.0)))
        assertTrue(longSetup.spoken.none { it.eventOrFaultId == "TRK-7" })
        assertEquals(3, longSetup.summary.stateSnapshot.repCount)

        val sooner = ThresholdConfig.DEFAULTS.withOverride("frmStartNotFoundNoticeSec", 3.0)
        val nobody = frames(squat).first().copy(numPosesDetected = 0)
        val run = run(app(LiftType.BACK_SQUAT, thresholds = sooner), held(nobody, seconds = 8.0))
        assertTrue(run.timeWhenSpoken("TRK-7") in 3000L..3200L)
    }

    // ---- CUE-7: the depth cue is held from every view ----

    private fun shallowSquat(view: CameraViewAngle, hipBelowKneeCm: Double = -5.5, also: List<FaultInjection> = emptyList()) = SyntheticSetSpec(
        liftType = LiftType.BACK_SQUAT,
        repCount = 3,
        setupHoldSec = 1.5,
        interRepPauseSec = 1.5,
        cameraViewAngle = view,
        injectedFaults = listOf(FaultInjection("SQ-1", hipBelowKneeCm)) + also
    )

    @Test
    fun `CUE-7 the depth cue is held from the side and from the front or back, and stays on the rep card`() {
        // Owner decision 2026-12-16: "Sit deeper" is not spoken from the side either, until the depth reading is fixed.
        // Since M_DEPTH2 the phone does not measure depth at all by default (DPT-1); this hold is the second lock,
        // in force when the reading is switched back on.
        for (view in listOf(CameraViewAngle.SIDE, CameraViewAngle.FRONT_REAR)) {
            val run = run(app(LiftType.BACK_SQUAT, countAloud = false, thresholds = PHONE_DEPTH_ON), frames(shallowSquat(view)))
            assertTrue("$view fixture: the phone flags depth on every rep", run.summary.repCards.all { "SQ-1" in it.faultIds })
            assertFalse("$view: form cues are on", run.summary.sideViewChecksDisabled)
            assertTrue("$view: the depth cue is not spoken: ${run.spoken.map { it.text }}", run.spoken.none { it.eventOrFaultId == "SQ-1" })
            assertTrue(
                "$view: and the rep is not called good either: ${run.spoken.map { it.text }}",
                run.spoken.none { it.eventOrFaultId == "CLEAN_REP" || it.eventOrFaultId.startsWith("IMPROVED") }
            )
            val held = run.summary.cueLogs.filter { it.suppressedReason == LiveCueViewHolds.SUPPRESSED_REASON }
            assertTrue("$view: logged as held, not spoken", held.isNotEmpty() && held.all { it.faultIdOrEvent == "SQ-1" && !it.delivered })
            assertTrue("$view: no SQ-1 entry is marked as given", run.summary.cueLogs.none { it.faultIdOrEvent == "SQ-1" && it.delivered })
            assertTrue("$view: it stays on the rep card", run.summary.repCards.all { !it.cueText.isNullOrBlank() })
            assertTrue("$view: no notice: the other form cues are on", run.notices.isEmpty())
            // With depth on and hip shift off (ADR 19 default), the note names depth and knee cave (not hip shift)
            assertEquals(
                "$view",
                if (view == CameraViewAngle.FRONT_REAR) LiveCheckNotes.SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED else null,
                run.summary.framingDegradedNote
            )
        }
    }

    @Test
    fun `CUE-7 with the depth cue held, the squat's other cues are still spoken from the side`() {
        // Every rep is a little high and comes up hips first: the hips-first cue is spoken, the depth cue is not
        val run = run(
            app(LiftType.BACK_SQUAT, countAloud = false, thresholds = PHONE_DEPTH_ON),
            frames(shallowSquat(CameraViewAngle.SIDE, hipBelowKneeCm = 0.5, also = listOf(FaultInjection("SQ-2", 1.75))))
        )
        assertTrue("fixture: depth and hips-first are both flagged: ${run.summary.repCards.map { it.faultIds }}",
            run.summary.repCards.all { "SQ-1" in it.faultIds && "SQ-2" in it.faultIds })
        assertTrue("the hips-first cue is spoken: ${run.spoken.map { it.text }}", run.spoken.any { it.eventOrFaultId == "SQ-2" })
        assertTrue("the depth cue is not", run.spoken.none { it.eventOrFaultId == "SQ-1" })
        assertTrue(run.summary.cueLogs.none { it.faultIdOrEvent == "SQ-1" && it.delivered })
    }

    // ---- DPT-1 / DPT-5: by default the phone does not measure squat depth ----

    @Test
    fun `DPT-1 DPT-5 by default a high squat is not flagged for depth, nothing is said about it, and no rep is called good`() {
        for (view in listOf(CameraViewAngle.SIDE, CameraViewAngle.FRONT_REAR)) {
            val run = run(app(LiftType.BACK_SQUAT), frames(shallowSquat(view)))
            assertEquals("$view: the reps are counted aloud", 3, run.counts.size)
            assertTrue("$view: no rep card carries a depth flag: ${run.summary.repCards.map { it.faultIds }}", run.summary.repCards.none { "SQ-1" in it.faultIds })
            assertTrue(
                "$view: nothing is spoken but \"Set.\" and the counts: ${run.formCuesSpoken.map { it.text }}",
                run.formCuesSpoken.all { it.eventOrFaultId == "SET_READY" }
            )
            val withheld = run.summary.cueLogs.filter { it.faultIdOrEvent == "CLEAN_REP" }
            assertTrue("$view: \"Good.\" was due and was withheld", withheld.isNotEmpty())
            assertTrue("$view: and the stored cues say why", withheld.all { !it.delivered && it.suppressedReason == SquatDepthNotMeasured.REASON })
            assertTrue("$view: nothing is held for the camera view: there is no depth flag to hold", run.summary.cueLogs.none { it.suppressedReason == LiveCueViewHolds.SUPPRESSED_REASON })
            assertFalse("$view: form cues are on", run.summary.sideViewChecksDisabled)
            assertTrue("$view: no notice", run.notices.isEmpty())
            // DPT-4 / ADR 19: by default neither depth nor hip shift was measured
            assertEquals(
                "$view",
                if (view == CameraViewAngle.FRONT_REAR) LiveCheckNotes.SQUAT_FRONT_REAR_KNEE_CAVE_ONLY else null,
                run.summary.framingDegradedNote
            )
        }
    }

    @Test
    fun `DPT-5 Better is still said on a squat, and a clean rep of another lift is still called good`() {
        // Rep 1 comes up hips first, reps 2 and 3 do not
        val hipsFirstOnce = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 3,
            setupHoldSec = 1.5,
            interRepPauseSec = 1.5,
            injectedFaults = listOf(FaultInjection("SQ-2", 1.75, setOf(1)))
        )
        val squatRun = run(app(LiftType.BACK_SQUAT, countAloud = false), frames(hipsFirstOnce))
        assertEquals(
            "\"Set.\", the cue, then \"Better.\", then nothing",
            listOf("SET_READY", "SQ-2", "IMPROVED:SQ-2"),
            squatRun.spoken.map { it.eventOrFaultId }
        )
        assertEquals(CueLibrary.IMPROVED_REP_CUE, squatRun.spoken.last().text)

        val deadliftRun = run(app(LiftType.DEADLIFT, countAloud = false), frames(deadlift))
        assertTrue(
            "a clean deadlift rep is still called good: ${deadliftRun.spoken.map { it.text }}",
            deadliftRun.spoken.any { it.eventOrFaultId == "CLEAN_REP" && it.text == CueLibrary.CLEAN_REP_CUE }
        )
        // With all three held squat readings switched on, a clean squat is called good as before
        val deepSquat = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, setupHoldSec = 1.5, interRepPauseSec = 1.5)
        val withReading = run(app(LiftType.BACK_SQUAT, countAloud = false, thresholds = PHONE_ALL_SQUAT_CHECKS_ON), frames(deepSquat))
        assertTrue(
            "reading on, deep squat: ${withReading.summary.repCards.map { it.faultIds }} ${withReading.spoken.map { it.text }}",
            withReading.spoken.any { it.eventOrFaultId == "CLEAN_REP" }
        )
        val byDefault = run(app(LiftType.BACK_SQUAT, countAloud = false), frames(deepSquat))
        assertEquals("by default the same squat is not: ${byDefault.spoken.map { it.text }}", listOf("SET_READY"), byDefault.spoken.map { it.eventOrFaultId })
    }

    // ---- SEG-5 / CUE-4: the pause between reps ----

    /** The whole lifter bobbing up and down between reps: a sine of [peakSpeedCmPerS] at half a hertz. */
    private fun List<PoseFrame>.wobblingBetweenReps(peakSpeedCmPerS: Double, spec: SyntheticSetSpec): List<PoseFrame> {
        val clean = LiveCoachingSession(liftType = spec.liftType, initialScalePxPerCm = spec.scalePxPerCm, requireGreenFramingForAutoArm = false)
        forEach { clean.processFrame(it) }
        val reps = clean.triggerManualEndSet(last().timestampMs).stateSnapshot.completedReps
        val rests = reps.zipWithNext { a, b -> (a.phaseTimestamps.repEndMs + 60L)..(b.phaseTimestamps.repStartMs - 60L) }
        val amplitudeCm = peakSpeedCmPerS / (2 * PI * 0.5)
        return map { f ->
            val rest = rests.firstOrNull { f.timestampMs in it } ?: return@map f
            val dyCm = amplitudeCm * sin(2 * PI * 0.5 * (f.timestampMs - rest.first) / 1000.0)
            val dy = dyCm * spec.scalePxPerCm / f.frameHeightPx
            f.mapLandmarks { _, lm -> lm.copy(y = lm.y + dy) }
        }
    }

    @Test
    fun `SEG-5 a rest with 5 cm per second of wobble is a pause and one with 16 is not`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 2,
            setupHoldSec = 1.5,
            interRepPauseSec = 2.4,
            // The first rep comes up hips first (the depth cue would not do here: it is held, CUE-7)
            injectedFaults = listOf(FaultInjection("SQ-2", 1.75, setOf(1)))
        )
        val clean = frames(spec)

        val gentle = run(app(LiftType.BACK_SQUAT, countAloud = false), clean.wobblingBetweenReps(5.0, spec))
        assertEquals(2, gentle.summary.stateSnapshot.repCount)
        assertTrue("the cue is spoken in the rest: ${gentle.summary.cueLogs.map { it.faultIdOrEvent to it.suppressedReason }}",
            gentle.spoken.any { it.eventOrFaultId == "SQ-2" })
        assertEquals("spoken while the lifter rests", SetState.PAUSE, gentle.stateWhenSpoken("SQ-2"))

        // The rule the app had until 2026-12-15 (2 cm/s): the same rest was not a pause, and the cue was not spoken
        val oldRule = ThresholdConfig.DEFAULTS.withOverride("pauseMaxVelocityCmPerS", 2.0)
        val before = run(app(LiftType.BACK_SQUAT, countAloud = false, thresholds = oldRule), clean.wobblingBetweenReps(5.0, spec))
        assertTrue(before.spoken.none { it.eventOrFaultId == "SQ-2" })
        assertTrue(before.summary.cueLogs.any { it.suppressedReason == "next_rep_started_before_pause" })

        val moving = run(app(LiftType.BACK_SQUAT, countAloud = false), clean.wobblingBetweenReps(16.0, spec))
        assertEquals(2, moving.summary.stateSnapshot.repCount)
        assertTrue("a lifter still moving is not paused", moving.spoken.none { it.eventOrFaultId == "SQ-2" })
        assertTrue(moving.summary.cueLogs.any { it.suppressedReason == "next_rep_started_before_pause" })
        assertEquals(8.0, ThresholdConfig.DEFAULTS.pauseMaxVelocityCmPerS, 1e-9)
        assertEquals(0.6, ThresholdConfig.DEFAULTS.pauseMinDurationSec, 1e-9)
    }

    // ---- Section 0 #3: named settings ----

    @Test
    fun `the new limits are named settings`() {
        val byKey = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        val expected = mapOf(
            "frmStartNotFoundNoticeSec" to Triple(6.0, "Framing", "s"),
            "frmNoticeGapAfterSpeechSec" to Triple(1.5, "Framing", "s"),
            "frmFormCueGateSettleSec" to Triple(0.5, "Framing", "s"),
            "frmFormCueGateReopenSec" to Triple(2.0, "Framing", "s"),
            "frmShortNoticeWindowMin" to Triple(30.0, "Framing", "min"),
            "segDeadStopMaxVelocityCmPerS" to Triple(2.0, "Segmentation", "cm/s"),
            "pauseMaxVelocityCmPerS" to Triple(8.0, "Segmentation", "cm/s")
        )
        for ((key, want) in expected) {
            val d = assertNotNull(key, byKey[key]).let { byKey.getValue(key) }
            assertEquals(key, want.first, d.defaultValue, 1e-9)
            assertEquals(key, want.second, d.section)
            assertEquals(key, want.third, d.unit)
            val changed = ThresholdConfig.DEFAULTS.withOverride(key, want.first + 1.0)
            assertEquals(key, want.first + 1.0, changed.toMap().getValue(key), 1e-9)
        }
        assertEquals(TrackingCheck.NO_LIFTER_MESSAGE, "I can't see you. Step into the picture.")
    }
}
