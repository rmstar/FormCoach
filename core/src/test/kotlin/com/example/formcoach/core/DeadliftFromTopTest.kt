package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.DeadliftMove
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.live.LiveFrameOutcome
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SetState
import com.example.formcoach.core.state.VariantReconciler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_RDL1 (SEG-8, SEG-1, SEG-2, SEG-6, TRK-4, TRK-6, TRK-7, CUE-7, DEV-9): under Deadlift, standing with the bar is a
 * start position too, and a set done from there (an RDL) is counted when the lifter is back at the top.
 *
 * Owner, 2026-12-14: "RDLs typically start at the top and end at the bottom (opposite of regular deadlifts)".
 * Owner, 2026-12-15: the bar is in the hands at the start or taken from the J-cups of the rack; "on RDL the lifter
 * doesn't drop the weight on the floor at the end of the rep"; on an RDL set the coach says nothing but the count.
 *
 * The coach is built the way the app builds it. The sets come from the generator's deadlift moves (DEV-9): depth
 * 0.0 is standing with the bar, 0.6 puts the hands at the knees, 1.0 is the start position of a pull from the floor.
 */
class DeadliftFromTopTest {

    private val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT)

    private class Run(
        val outcomes: List<LiveFrameOutcome>,
        val atTop: List<Boolean>,
        val summary: LiveCompletedSetSummary,
        /** Per picture: the set is being counted from the top (a descent from the top under way, or reps counted there). */
        val fromTop: List<Boolean> = emptyList()
    ) {
        /** What the app says: once recording has begun it drops the "Ready." of the camera checklist (FRM-8). */
        val spoken get() = outcomes.flatMap { it.utterancesToSpeak }.filter { it.eventOrFaultId != LiveCoachingSession.FRAMING_READY_EVENT }
        val counts get() = spoken.filter { it.eventOrFaultId == "REP_COUNT" }.map { it.text }
        val notCounts get() = spoken.filter { it.eventOrFaultId != "REP_COUNT" }.map { it.eventOrFaultId + ": " + it.text }
        val notices get() = outcomes.mapNotNull { it.notice }
        val reps get() = summary.stateSnapshot.completedReps
        val repCount get() = summary.stateSnapshot.repCount
        fun indexWhereCounted(n: Int): Int = outcomes.indexOfFirst { o -> o.utterancesToSpeak.any { it.eventOrFaultId == "REP_COUNT" && it.text == "$n" } }
    }

    private fun coach(
        fromTop: Boolean = true,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        mode: CueTimingMode = CueTimingMode.MODE_A
    ) = LiveCoachingSession(
        liftType = LiftType.DEADLIFT,
        cueTimingMode = mode,
        countRepsAloud = true,
        initialScalePxPerCm = spec.scalePxPerCm,
        thresholds = thresholds,
        requireGreenFramingForAutoArm = false,
        countDeadliftFromTop = fromTop
    )

    private fun run(frames: List<PoseFrame>, session: LiveCoachingSession = coach()): Run {
        val atTop = ArrayList<Boolean>()
        val fromTop = ArrayList<Boolean>()
        val outcomes = frames.map { f ->
            session.processFrame(f, currentPoseFps = 30.0).also {
                atTop += session.atDeadliftTop
                fromTop += session.countingFromTop
            }
        }
        return Run(outcomes, atTop, session.triggerManualEndSet(frames.last().timestampMs + 33L), fromTop)
    }

    private fun moves(vararg m: DeadliftMove): List<PoseFrame> = SyntheticLiftGenerator.generateDeadliftMoves(spec, m.toList())

    private fun stand(seconds: Double) = DeadliftMove(0.0, seconds)

    /** One rep from the top: down to [depth], an optional hold there, back up, and a rest at the top. */
    private fun rep(depth: Double = 0.6, downSec: Double = 1.2, holdSec: Double = 0.0, upSec: Double = 1.0, topSec: Double = 0.8) =
        listOfNotNull(DeadliftMove(depth, downSec), if (holdSec > 0.0) DeadliftMove(depth, holdSec) else null, DeadliftMove(0.0, upSec), stand(topSec))

    private fun rdl(reps: Int, depth: Double = 0.6, holdSec: Double = 0.0, topSec: Double = 0.8): List<PoseFrame> =
        moves(stand(1.5), *List(reps) { rep(depth = depth, holdSec = holdSec, topSec = topSec) }.flatten().toTypedArray(), stand(1.0))

    /** How far under their height in the first picture (standing) the hands are in picture [i], in cm. */
    private fun handsBelowStartCm(frames: List<PoseFrame>, i: Int): Double {
        fun y(f: PoseFrame) = (f.imageLandmark(LandmarkIndex.LEFT_WRIST).y + f.imageLandmark(LandmarkIndex.RIGHT_WRIST).y) / 2.0
        return (y(frames[i]) - y(frames.first())) * frames[i].frameHeightPx / spec.scalePxPerCm
    }

    private val handLandmarks = (LandmarkIndex.LEFT_WRIST.index..LandmarkIndex.RIGHT_THUMB.index).toSet()
    private val armLandmarks = (LandmarkIndex.LEFT_ELBOW.index..LandmarkIndex.RIGHT_THUMB.index).toSet()

    /** The same pictures with [parts] drawn [cm] lower (higher when negative) in [count] pictures from [from] on. */
    private fun List<PoseFrame>.movedDown(cm: Double, from: Int = 0, count: Int = size, parts: Set<Int> = handLandmarks): List<PoseFrame> =
        mapIndexed { i, f ->
            if (i < from || i >= from + count) {
                f
            } else {
                val dy = cm * spec.scalePxPerCm / f.frameHeightPx
                f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { k, lm -> if (k in parts) lm.copy(y = lm.y + dy) else lm })
            }
        }

    private fun List<PoseFrame>.retimed(): List<PoseFrame> = mapIndexed { i, f -> f.copy(frameIndex = i, timestampMs = (i * 1000.0 / spec.fps).toLong()) }

    private fun conventional(reps: Int = 3, setupSec: Double = 2.5, pauseSec: Double = 2.5, faults: List<FaultInjection> = emptyList(), leadOutSec: Double = 1.0) =
        SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = reps, setupHoldSec = setupSec, interRepPauseSec = pauseSec, injectedFaults = faults, leadOutSec = leadOutSec)
        )

    /** The camera at about 45 degrees (as in LiveStartAndNoticesTest): for a deadlift from the floor, form cues are off. */
    private fun PoseFrame.filmedAtAnAngle(): PoseFrame = copy(
        imageLandmarks = imageLandmarks.mapIndexed { i, lm ->
            if (i == LandmarkIndex.RIGHT_SHOULDER.index) lm.copy(x = (lm.x + 0.22).coerceAtMost(0.92), visibility = 0.3) else lm
        }
    )

    // ---- SEG-8: found at the top, counted at the top ----

    @Test
    fun `SEG-8 label requires consistent completed top starts and never overwrites a choice`() {
        val top = run(rdl(2)).reps
        val floor = run(conventional()).reps.first()
        val default = LiftVariant.CONVENTIONAL
        fun label(reps: List<com.example.formcoach.core.state.SegmentedRep>, pinned: Boolean = false,
                  variant: LiftVariant = default, th: ThresholdConfig = ThresholdConfig.DEFAULTS) =
            VariantReconciler.fromTopStarts(LiftType.DEADLIFT, variant, pinned, reps, th)
        assertEquals(LiftVariant.STRAIGHT_LEG, label(top))
        assertEquals(default, label(emptyList()))
        assertEquals(default, label(top.take(1)))
        assertEquals(default, label(top + floor))
        assertEquals(default, label(top.take(1) + top.last().copy(isFailedRep = true)))
        assertEquals(default, label(top.take(1) + top.last().copy(counted = false)))
        assertEquals(default, label(top, pinned = true))
        assertEquals(LiftVariant.SUMO, label(top, variant = LiftVariant.SUMO))
        assertEquals(default, label(top, th = ThresholdConfig.DEFAULTS.withOverride("segRdlLabelMinReps", 0.0)))
        assertEquals(default, label(top, th = ThresholdConfig.DEFAULTS.withOverride("segRdlLabelMinReps", 3.0)))
        assertEquals(LiftVariant.SUMO, VariantReconciler.reconcile(LiftType.DEADLIFT, label(top), "SUMO", false))
    }

    @Test
    fun `SEG-8 an RDL is found at the top and every rep is counted when the lifter stands again`() {
        val frames = rdl(reps = 3)
        val run = run(frames)

        assertEquals(3, run.repCount)
        assertEquals("SEG-6: every rep is counted aloud", listOf("1", "2", "3"), run.counts)
        assertTrue("every rep is a rep from the top", run.reps.all { it.counted && it.startedFromTop })
        for (n in 1..3) {
            val i = run.indexWhereCounted(n)
            assertEquals("count $n is said with the lifter resting at the top", SetState.PAUSE, run.outcomes[i].stateSnapshot.state)
            assertTrue("count $n is said at the top", run.atTop[i])
            // In these pictures the trunk is upright again with the hands 16 cm under the top, of 44 cm
            val under = handsBelowStartCm(frames, i)
            assertTrue("count $n is said with the hands back up ($under cm under the top)", under <= 20.0)
        }
        // A rep from the top: lowering first, the bottom in the middle, started and ended standing
        for (r in run.reps) {
            val ts = r.phaseTimestamps
            assertEquals(ts.repStartMs, ts.eccentricStartMs)
            assertEquals(ts.lockoutMs, ts.repEndMs)
            val bottom = assertNotNull(ts.bottomMs).let { ts.bottomMs!! }
            assertTrue("start ${ts.repStartMs} < bottom $bottom < end ${ts.repEndMs}", ts.repStartMs < bottom && bottom < ts.repEndMs)
            assertEquals("how far the hands went down, about 40 cm with the hands to the knees", 40.0, r.romCm, 5.0)
            // The rep is taken to end when the lifter stands upright again, a little before the hands stop rising
            assertTrue("lowering ${r.eccentricDurationSec} s", r.eccentricDurationSec in 0.8..1.6)
            assertTrue("way up ${r.concentricDurationSec} s", r.concentricDurationSec in 0.3..1.2)
            assertTrue(r.meanConcentricVelocityMpS in 0.2..0.8)
        }
        assertTrue("TRK-7: a lifter found at the top is not told the coach cannot find the start", run.notices.isEmpty())

        // The coach of M_LIVE1 waited for a pull from the floor: no rep, and "can't find" after six seconds
        val before = run(frames, coach(fromTop = false))
        assertEquals(0, before.repCount)
        assertEquals(listOf("TRK-7"), before.notices.map { it.eventId })

        // The coach as the app builds it, with no switch given, counts from the top
        val asTheAppBuildsIt = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            cueTimingMode = CueTimingMode.MODE_A,
            countRepsAloud = true,
            initialScalePxPerCm = spec.scalePxPerCm,
            requireGreenFramingForAutoArm = false
        )
        assertEquals(listOf("1", "2", "3"), run(frames, asTheAppBuildsIt).counts)
    }

    @Test
    fun `SEG-8 reps with no rest at the top, and deep reps that turn in the floor start position, are counted at the top`() {
        val touchAndGo = run(rdl(reps = 4, topSec = 0.1))
        assertEquals(listOf("1", "2", "3", "4"), touchAndGo.counts)
        assertTrue(touchAndGo.reps.all { it.startedFromTop })

        // Hands to mid-shin: the bottom is the position a pull from the floor starts from, but the bar turns at once
        val deepFrames = rdl(reps = 3, depth = 0.9)
        val bottomIsFloorPosture = LiftStateMachine(LiftType.DEADLIFT, scalePxPerCm = spec.scalePxPerCm)
            .isLiftStartPosture(moves(DeadliftMove(0.9, 1.0)).last())
        assertTrue("fixture: the bottom of a deep rep is the floor start position", bottomIsFloorPosture)
        val deep = run(deepFrames)
        assertEquals(listOf("1", "2", "3"), deep.counts)
        assertTrue(deep.reps.all { it.startedFromTop })
        assertEquals(61.0, deep.reps.first().romCm, 6.0)
        for (n in 1..3) assertTrue("count $n at the top", deep.atTop[deep.indexWhereCounted(n)])
    }

    // ---- Counting only, and nothing said (owner's choice C) ----

    @Test
    fun `SEG-8 on a set counted from the top the coach says the count and nothing else`() {
        // Filmed at an angle: on a deadlift from the floor the coach would say "Counting only. For form cues, film
        // deadlifts from the side." On an RDL there are no form cues to lose, and nothing is said.
        val frames = rdl(reps = 3).map { it.filmedAtAnAngle() }
        val session = coach()
        var silentWhenFirstRepDone: Boolean? = null
        val atTop = ArrayList<Boolean>()
        val outcomes = frames.map { f ->
            session.processFrame(f, currentPoseFps = 30.0).also { o ->
                atTop += session.atDeadliftTop
                if (silentWhenFirstRepDone == null && o.stateSnapshot.completedReps.size == 1) silentWhenFirstRepDone = session.firstRepCheckSilent
            }
        }
        val run = Run(outcomes, atTop, session.triggerManualEndSet(frames.last().timestampMs + 33L))

        assertEquals(listOf("1", "2", "3"), run.counts)
        assertEquals("nothing is said but the count", emptyList<String>(), run.notCounts)
        assertTrue("no notice on screen", run.notices.isEmpty())
        assertNull("no counting-only notice to shorten on the next set", run.summary.countingOnlyNotice)
        assertNull("no line for the review", run.summary.framingDegradedNote)
        assertTrue("the form checks are off", run.summary.sideViewChecksDisabled)
        assertEquals("TRK-4: the first-rep check stays silent too", true, silentWhenFirstRepDone)

        // The set's cue record says, once and silently, that it was counted from the top
        val record = run.summary.cueLogs.filter { it.faultIdOrEvent == LiveCoachingSession.COUNTED_FROM_TOP_EVENT }
        assertEquals(1, record.size)
        assertFalse(record.single().delivered)
        assertEquals(LiveCoachingSession.COUNTED_FROM_TOP_REASON, record.single().suppressedReason)
        assertTrue("no rep is praised or corrected", run.summary.cueLogs.none { it.delivered })
        assertEquals(
            "no cue was so much as considered: the record holds that one entry",
            listOf(LiveCoachingSession.COUNTED_FROM_TOP_EVENT),
            run.summary.cueLogs.map { it.faultIdOrEvent }.filter { it != LiveCoachingSession.FRAMING_READY_EVENT }
        )

        // The same picture on a deadlift from the floor: the notice, as before
        val floor = run(conventional().map { it.filmedAtAnAngle() })
        assertEquals(listOf("TRK-6"), floor.notices.map { it.eventId })
    }

    @Test
    fun `SEG-8 the deadlift's form checks are not run on a rep from the top`() {
        // The third rep comes up at half the speed of the first: on a deadlift from the floor that is a slowdown note
        val frames = moves(
            stand(1.5),
            *rep(upSec = 0.7).toTypedArray(), *rep(upSec = 0.7).toTypedArray(), *rep(upSec = 1.8).toTypedArray(),
            stand(1.0)
        )
        val run = run(frames)
        assertEquals(3, run.repCount)
        val speeds = run.reps.map { it.meanConcentricVelocityMpS }
        assertTrue("fixture: the last rep is much slower ($speeds)", speeds.last() < 0.7 * speeds.first())
        val evaluation = run.summary.ruleEvaluation
        assertTrue(evaluation.repEvaluations.all { it.faults.isEmpty() })
        assertTrue(
            evaluation.repEvaluations.all { e -> e.notEvaluated.single().reason == RulesEngine.COUNTED_FROM_TOP_REASON }
        )
        assertTrue("no slowdown note either", evaluation.setLevelFaults.isEmpty())
        assertTrue(run.summary.repCards.all { it.faultIds.isEmpty() && it.cueText.isNullOrBlank() })
    }

    // ---- What is not a rep ----

    @Test
    fun `SEG-8 a dip is not a rep, and the set goes on from the top`() {
        val dipOnly = run(moves(stand(1.5), DeadliftMove(0.2, 0.6), DeadliftMove(0.0, 0.6), stand(1.5)))
        assertEquals(0, dipOnly.repCount)
        assertTrue(dipOnly.counts.isEmpty())
        assertEquals("not logged as a missed rep", 0, dipOnly.summary.stateSnapshot.failedRepCount)
        assertEquals(SetState.FRAMING, dipOnly.outcomes.last().stateSnapshot.state)

        val dipThenReps = run(moves(stand(1.5), DeadliftMove(0.2, 0.6), DeadliftMove(0.0, 0.6), stand(1.0), *rep().toTypedArray(), *rep().toTypedArray(), stand(1.0)))
        assertEquals(listOf("1", "2"), dipThenReps.counts)

        // How deep a rep must go is a named setting: with 45 cm asked for, the 40 cm reps are dips
        val strict = ThresholdConfig.DEFAULTS.withOverride("segTopMinDescentCm", 45.0)
        assertEquals(0, run(rdl(reps = 3), coach(thresholds = strict)).repCount)
    }

    @Test
    fun `SEG-8 the bar put down at the end of the set is not a rep`() {
        // Three reps, then the bar is lowered to the floor, left there for three seconds, and the lifter stands up
        val restedOnTheFloor = run(
            moves(stand(1.5), *List(3) { rep() }.flatten().toTypedArray(), DeadliftMove(1.0, 1.5), DeadliftMove(1.0, 3.0), DeadliftMove(0.0, 0.8), stand(2.0))
        )
        assertEquals(listOf("1", "2", "3"), restedOnTheFloor.counts)
        assertEquals("standing up from the bar is not a pull", 3, restedOnTheFloor.repCount)
        assertEquals(0, restedOnTheFloor.summary.stateSnapshot.failedRepCount)

        // Left there for two seconds: the lifter stands up a moment after the coach has taken the bar to be resting
        val restedBriefly = run(
            moves(stand(1.5), *List(3) { rep() }.flatten().toTypedArray(), DeadliftMove(1.0, 1.5), DeadliftMove(1.0, 2.0), DeadliftMove(0.0, 0.8), stand(2.0))
        )
        assertEquals(listOf("1", "2", "3"), restedBriefly.counts)
        assertEquals(3, restedBriefly.repCount)
        assertFalse("fixture: the bar was taken to be resting on the floor", restedBriefly.fromTop.last())

        // The bar dropped to the floor and the lifter up again at once: much deeper than the set's reps
        val droppedAndUp = run(
            moves(stand(1.5), *List(3) { rep() }.flatten().toTypedArray(), DeadliftMove(1.0, 1.0), DeadliftMove(0.0, 0.8), stand(2.0))
        )
        assertEquals(listOf("1", "2", "3"), droppedAndUp.counts)
        assertEquals(3, droppedAndUp.repCount)

        // The rule compares with the set's reps, and needs two of them: a second rep much deeper than the first counts
        val shallowThenDeep = run(moves(stand(1.5), *rep(depth = 0.45).toTypedArray(), *rep(depth = 0.9).toTypedArray(), stand(1.0)))
        assertEquals(listOf("1", "2"), shallowThenDeep.counts)
        assertTrue(
            "fixture: the second rep is more than 12 cm deeper (${shallowThenDeep.reps.map { it.romCm }})",
            shallowThenDeep.reps[1].romCm > shallowThenDeep.reps[0].romCm + 12.0
        )

        // The margin is a named setting: with 60 cm asked for, the same movement is a (deep) rep
        val lenient = ThresholdConfig.DEFAULTS.withOverride("segTopPutDownDeeperCm", 60.0)
        val counted = run(
            moves(stand(1.5), *List(3) { rep() }.flatten().toTypedArray(), DeadliftMove(1.0, 1.0), DeadliftMove(0.0, 0.8), stand(2.0)),
            coach(thresholds = lenient)
        )
        assertEquals(4, counted.repCount)
    }

    @Test
    fun `SEG-8 the bar taken from a low rack before the first rep is not a rep`() {
        // Seen standing, then down to a bar at knee height, three seconds to grip it, up with it, and two reps
        val frames = moves(
            stand(1.0), DeadliftMove(0.6, 1.0), DeadliftMove(0.6, 3.0), DeadliftMove(0.0, 1.0), stand(1.0),
            *rep().toTypedArray(), *rep().toTypedArray(), stand(1.0)
        )
        val run = run(frames)
        assertEquals(listOf("1", "2"), run.counts)
        assertTrue(run.reps.all { it.startedFromTop })
        assertTrue("nothing is said about it", run.notices.isEmpty() && run.notCounts.isEmpty())

        // A dip on the way to the rack (the lifter settles before taking the bar) does not use up "the first descent"
        val dipThenRack = run(
            moves(
                stand(1.0), DeadliftMove(0.2, 0.6), DeadliftMove(0.0, 0.6), stand(1.0),
                DeadliftMove(0.6, 1.0), DeadliftMove(0.6, 3.0), DeadliftMove(0.0, 1.0), stand(1.0),
                *rep().toTypedArray(), *rep().toTypedArray(), stand(1.0)
            )
        )
        assertEquals(listOf("1", "2"), dipThenRack.counts)

        // Only the first descent of a set can be the bar being taken from a rack: a later rep with a pause in it counts
        val pausedLater = run(moves(stand(1.5), *rep().toTypedArray(), *rep(holdSec = 2.5).toTypedArray(), *rep(holdSec = 2.5).toTypedArray(), stand(1.0)))
        assertEquals(listOf("1", "2", "3"), pausedLater.counts)
        assertTrue("held above the floor, the bar was not put down: still counted from the top", pausedLater.reps.all { it.startedFromTop })
        for (n in 1..3) assertTrue("count $n at the top", pausedLater.atTop[pausedLater.indexWhereCounted(n)])

        // Known limit, as built: a first rep that stays down as long is taken for the pick-up
        val pausedFirst = run(moves(stand(1.5), *rep(holdSec = 2.5).toTypedArray(), *rep(holdSec = 2.5).toTypedArray(), stand(1.0)))
        assertEquals(listOf("1"), pausedFirst.counts)

        // How long "stays down" is: a named setting
        val patient = ThresholdConfig.DEFAULTS.withOverride("segTopFloorRestSec", 4.5)
        assertEquals(listOf("1", "2"), run(moves(stand(1.5), *rep(holdSec = 2.5).toTypedArray(), *rep(holdSec = 2.5).toTypedArray(), stand(1.0)), coach(thresholds = patient)).counts)
    }

    @Test
    fun `SEG-8 a descent still under way when the set ends is not a rep`() {
        // Two reps, then the set is ended with the lifter at the bottom of a third descent
        val frames = moves(stand(1.5), *rep().toTypedArray(), *rep().toTypedArray(), DeadliftMove(0.6, 1.2))
        val run = run(frames)
        assertEquals(SetState.REP, run.outcomes.last().stateSnapshot.state)
        assertEquals(listOf("1", "2"), run.counts)
        assertEquals(2, run.repCount)
        assertEquals(0, run.summary.stateSnapshot.failedRepCount)
    }

    @Test
    fun `SEG-8 the top is found with the knees hidden by the plates, and one stray picture does not move the bottom`() {
        // At the top of an RDL the plates sit in front of the knees: the legs are hidden whenever the hands are above them
        val legs = listOf(
            LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE,
            LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX
        ).map { it.index }.toSet()
        val kneesHidden = rdl(reps = 3).map { f ->
            val handsAboveKnees = f.imageLandmark(LandmarkIndex.LEFT_WRIST).y < f.imageLandmark(LandmarkIndex.LEFT_KNEE).y - 0.03
            if (!handsAboveKnees) f else f.copy(
                imageLandmarks = f.imageLandmarks.mapIndexed { i, lm -> if (i in legs) lm.copy(visibility = 0.1) else lm },
                worldLandmarks = f.worldLandmarks.mapIndexed { i, lm -> if (i in legs) lm.copy(visibility = 0.1) else lm }
            )
        }
        assertTrue("fixture: the legs are hidden at the top", kneesHidden.first().imageLandmark(LandmarkIndex.LEFT_KNEE).visibility < 0.2)
        val hidden = run(kneesHidden)
        assertEquals(listOf("1", "2", "3"), hidden.counts)
        assertTrue(hidden.reps.all { it.startedFromTop })
        assertTrue("found at the top within half a second", hidden.atTop.take(15).any { it })

        // One picture in which the tracker puts the hands 60 cm too low, half-way down the second rep
        val clean = run(rdl(reps = 3))
        val second = clean.reps[1].phaseTimestamps
        val strayAt = (second.repStartMs + second.bottomMs!!) / 2
        val frames = rdl(reps = 3)
        val stray = run(frames.movedDown(60.0, from = frames.indexOfFirst { it.timestampMs >= strayAt }, count = 1))
        assertEquals(listOf("1", "2", "3"), stray.counts)
        assertEquals("the depth of the second rep is not the stray picture's", clean.reps[1].romCm, stray.reps[1].romCm, 4.0)
    }

    @Test
    fun `SEG-8 one or two pictures with the hands far too low are not a rep`() {
        // While the lifter stands, the body tracking puts the hands 80 cm too low for one picture, or 60 cm for two
        for ((cm, pictures) in listOf(80.0 to 1, 60.0 to 2, 80.0 to 3)) {
            val jump = moves(stand(4.0)).movedDown(cm, from = 45, count = pictures)
            val standing = run(jump)
            assertEquals("$cm cm in $pictures pictures", 0, standing.repCount)
            assertTrue(standing.counts.isEmpty())
            assertEquals("not logged as a missed rep", 0, standing.summary.stateSnapshot.failedRepCount)
            // The set goes on
            assertEquals(listOf("1", "2", "3"), run((jump + rdl(reps = 3)).retimed()).counts)
        }
        // The same during the rest after the first rep
        val resting = rdl(reps = 3, topSec = 2.5)
        val firstCountAt = run(resting).indexWhereCounted(1)
        assertEquals(listOf("1", "2", "3"), run(resting.movedDown(80.0, from = firstCountAt + 30, count = 1)).counts)

        // How long a rep must take is a named setting. With no minimum the jump is counted: what the rule is for
        val noMinimum = ThresholdConfig.DEFAULTS.withOverride("segTopMinRepSec", 0.0)
        assertEquals(1, run(moves(stand(4.0)).movedDown(80.0, from = 45, count = 1), coach(thresholds = noMinimum)).repCount)
        // With three seconds asked for, the made-up set's reps of about two seconds are over too soon
        val slowOnly = ThresholdConfig.DEFAULTS.withOverride("segTopMinRepSec", 3.0)
        assertEquals(0, run(rdl(reps = 3), coach(thresholds = slowOnly)).repCount)
    }

    @Test
    fun `SEG-8 walking back from the rack with the bar is not a descent`() {
        // Standing with the bar; then the lifter steps back towards the camera and, over a second, sits 20 cm lower
        // in the picture, hands, hips and all; half a second standing there; then three reps (as on the first rep
        // of Nov 23 9:21 PM)
        val all = LandmarkIndex.entries.map { it.index }.toSet()
        val standing = moves(stand(1.5))
        val walking = moves(stand(1.0)).let { w -> w.mapIndexed { i, f -> listOf(f).movedDown(20.0 * (i + 1) / w.size, parts = all).single() } }
        val after = moves(stand(0.5), *List(3) { rep() }.flatten().toTypedArray(), stand(1.0)).movedDown(20.0, parts = all)
        val frames = (standing + walking + after).retimed()
        val run = run(frames)

        assertEquals(listOf("1", "2", "3"), run.counts)
        val firstDescent = run.fromTop.indexOfFirst { it }
        assertTrue(
            "no descent is followed while the lifter walks or stands (first at picture $firstDescent)",
            firstDescent > standing.size + walking.size + 15
        )
        assertEquals("the first rep is measured from where the lifter stood, not from before the walk", run.reps[1].romCm, run.reps[0].romCm, 4.0)
        assertEquals(40.0, run.reps[0].romCm, 6.0)
    }

    @Test
    fun `SEG-8 letting the arms hang and standing a moment before the first rep is not staying down`() {
        // The bar is carried out with the hands 12 cm higher; then the arms hang, the lifter stands a moment, and
        // goes into the first rep: the body bends first, the hands follow. The hands have then been "near their
        // lowest point" for longer than a bar rests on a rack, 12 cm under where they were: not as far down as a rep
        // goes. On the first rep of Nov 23 9:21 PM the trunk had leaned to 45 degrees before the hands moved; the
        // made-up pictures bend at the hips and knees instead (the generator has no hinge with a level back).
        val carried = moves(stand(1.5)).movedDown(-12.0, parts = armLandmarks)
        val standingPicture = moves(stand(0.04)).first()
        val down = moves(DeadliftMove(1.0, 1.2))
        val bodyFirst = down.mapIndexed { k, f ->
            val done = (k + 1).toDouble() / down.size
            val handsDown = handsBelowStartCm(listOf(standingPicture, f), 1)
            // The hands stay where they hang for the first 85% of the way, then catch up
            val heldUp = if (done <= 0.85) handsDown else handsDown * (1.0 - done) / 0.15
            listOf(f).movedDown(-heldUp, parts = armLandmarks).single()
        }
        val upAndTwoMore = SyntheticLiftGenerator.generateDeadliftMoves(
            spec,
            listOf(DeadliftMove(0.0, 1.0), stand(0.8)) + rep() + rep() + stand(1.0),
            startDepth = 1.0
        )
        val frames = (carried + moves(stand(0.75)) + bodyFirst + upAndTwoMore).retimed()
        val run = run(frames)
        assertTrue("fixture: a descent is followed from when the arms hang", run.fromTop[carried.size + 15])
        assertTrue(
            "fixture: the hands stay near where they hang for longer than segTopFloorRestSec",
            (0.75 + 0.85 * 1.2) > ThresholdConfig.DEFAULTS.segTopFloorRestSec
        )
        assertEquals("the first rep is not lost", listOf("1", "2", "3"), run.counts)
        assertTrue(run.reps.all { it.startedFromTop })
        assertTrue(run.notices.isEmpty() && run.notCounts.isEmpty())
    }

    @Test
    fun `SEG-8 the top is held for a moment when the lifter stops looking like standing, then looked for again`() {
        // Two seconds at the top; three seconds with the hands at the chest; then the hands hang again, and two reps
        val frames = (moves(stand(2.0)) + moves(stand(3.0)).movedDown(-40.0, parts = armLandmarks) + rdl(reps = 2)).retimed()
        val run = run(frames)
        val handsGoUp = frames.indexOfFirst { it.timestampMs >= 2000L }
        assertTrue("at the top before", run.atTop[handsGoUp - 1])
        assertTrue("half a second later the top is still held (segTopDepartWindowSec)", run.atTop[handsGoUp + 15])
        assertFalse("two seconds later it has been given up", run.atTop[handsGoUp + 60])
        assertEquals("found again when the hands hang again", listOf("1", "2"), run.counts)
        assertTrue(run.reps.all { it.startedFromTop })
        assertEquals("raising the hands is not a descent", 2, run.summary.stateSnapshot.completedReps.size)
    }

    @Test
    fun `SEG-8 the state machine on its own - one stray picture does not set the bottom, and an open descent is closed`() {
        fun machine() = LiftStateMachine(LiftType.DEADLIFT, scalePxPerCm = spec.scalePxPerCm, deadliftFromTopEnabled = true)
        val frames = rdl(reps = 3)
        val clean = machine().also { m -> frames.forEach { m.processFrame(it) } }.snapshot()
        assertEquals(3, clean.repCount)
        assertTrue(clean.completedReps.all { it.startedFromTop })

        // The hands 40 cm too low in the one picture at the bottom of the second rep. The coach's smoothing would
        // spread such a jump over several pictures; fed to the machine as it is, it is one picture among five.
        val bottomOfSecond = frames.indexOfFirst { it.timestampMs >= clean.completedReps[1].phaseTimestamps.bottomMs!! }
        val stray = machine().also { m -> frames.movedDown(40.0, from = bottomOfSecond, count = 1).forEach { m.processFrame(it) } }.snapshot()
        assertEquals(3, stray.repCount)
        assertEquals("the depth of the second rep is not the stray picture's", clean.completedReps[1].romCm, stray.completedReps[1].romCm, 3.0)

        // The pictures end with the lifter at the bottom of a third descent: not a rep, and the machine is back in
        // the rest between reps, not left in a rep
        val open = machine()
        moves(stand(1.5), *rep().toTypedArray(), *rep().toTypedArray(), DeadliftMove(0.6, 1.2)).forEach { open.processFrame(it) }
        assertEquals(SetState.REP, open.currentState)
        open.finalizeAtStreamEnd()
        assertEquals(SetState.PAUSE, open.currentState)
        assertEquals(2, open.snapshot().repCount)
        assertEquals(0, open.snapshot().failedRepCount)
        assertEquals("the descent leaves no record of a movement, counted or not", 2, open.snapshot().completedReps.size)
    }

    // ---- A deadlift from the floor ----

    private val floorFaults = listOf(FaultInjection("DL-2", 14.5), FaultInjection("DL-7", 1.85, setOf(2)))

    @Test
    fun `SEG-8 seen standing first, a lifter who then sets up at the bar gets the deadlift from the floor as before`() {
        val standingFirst = (moves(stand(1.5), DeadliftMove(1.0, 1.2)) + conventional(faults = floorFaults)).retimed()
        val run = run(standingFirst)
        val before = run(standingFirst, coach(fromTop = false))

        assertEquals(3, run.repCount)
        assertTrue("every rep is a pull from the floor", run.reps.none { it.startedFromTop })
        assertEquals("the same counts and form cues as the coach without the top start", before.spoken.map { it.text }, run.spoken.map { it.text })
        assertTrue("fixture: setup and between-rep cues are spoken", run.notCounts.any { it.startsWith("DL-2") } && run.notCounts.any { it.startsWith("DL-7") })
        assertTrue(run.notices.isEmpty())
        assertFalse(run.summary.sideViewChecksDisabled)
        assertTrue(run.summary.cueLogs.none { it.faultIdOrEvent == LiveCoachingSession.COUNTED_FROM_TOP_EVENT })
        // The coach waits for the bar to rest on the floor before it takes the lifter to be setting up
        val setupIndex = run.outcomes.indexOfFirst { it.stateSnapshot.state == SetState.SETUP }
        val setupAt = run.outcomes[setupIndex].smoothedFrame.timestampMs
        val setupBefore = before.outcomes.first { it.stateSnapshot.state == SetState.SETUP }.smoothedFrame.timestampMs
        assertTrue("setup found ${setupAt - setupBefore} ms later", setupAt - setupBefore in 1000L..2500L)
        // ... and is then in the deadlift's setup on that very picture, with no search for the start position in
        // between: a pull that begins at once is not missed
        assertEquals(SetState.REP, run.outcomes[setupIndex - 1].stateSnapshot.state)
        assertTrue("the descent was being followed from the top", run.fromTop[setupIndex - 1])
        assertFalse(run.fromTop[setupIndex])
        assertEquals(
            "the set's start is where the lifter came to rest at the bar, as before",
            before.summary.stateSnapshot.firstStaticSetupTimestampMs!!.toDouble(),
            run.summary.stateSnapshot.firstStaticSetupTimestampMs!!.toDouble(),
            200.0
        )
    }

    @Test
    fun `FRM-9 seen standing first, the picture is judged as it was when the lifter reached the bar`() {
        // The picture is right while the lifter walks to the bar and for the first moments there; by the time the
        // coach knows the bar is resting on the floor, it is not (here: the view turns to an angle; at the gym: the
        // lifter has bent over the bar and the plates are in front of the feet). A lifter found at the bar is judged
        // on those first moments (FRM-9), and decided open the form cues stay on. So is one seen standing first.
        // A setup of four seconds, and a coach that takes three to know the bar is resting: the pictures of the
        // first moments at the bar are then few among those up to that point.
        val slowToKnow = ThresholdConfig.DEFAULTS.withOverride("segTopFloorRestSec", 3.0)
        val good = (moves(stand(1.5), DeadliftMove(1.0, 1.2)) + conventional(setupSec = 4.0, faults = floorFaults)).retimed()
        // The picture in which the deadlift's own start rule finds the lifter at the bar (SEG-1)
        val atTheBar = run(good, coach(fromTop = false)).outcomes.indexOfFirst { it.stateSnapshot.state == SetState.SETUP }
        val firstMoments = (ThresholdConfig.DEFAULTS.frmFormCueGateSettleSec * spec.fps).toInt()
        // At an angle: the pictures up to that one and the next, and every picture after the first moments at the
        // bar. Most of the first moments are right, which is what decides (FRM-9): not the one picture in which the
        // lifter is found, and not the pictures that follow.
        val frames = good.mapIndexed { i, f ->
            if (i in atTheBar - 8..atTheBar + 1 || i > atTheBar + firstMoments + 2) f.filmedAtAnAngle() else f
        }
        val run = run(frames, coach(thresholds = slowToKnow))
        val before = run(frames, coach(fromTop = false))

        assertEquals("fixture: found at the bar on the same picture", atTheBar, before.outcomes.indexOfFirst { it.stateSnapshot.state == SetState.SETUP })
        assertTrue(
            "fixture: the coach knows the bar is resting long after the pictures have turned",
            run.outcomes.indexOfFirst { it.stateSnapshot.state == SetState.SETUP } > atTheBar + 4 * firstMoments
        )
        assertTrue("fixture: found at the bar, the lifter is judged on the first moments there", before.notices.isEmpty())
        assertFalse(before.summary.sideViewChecksDisabled)
        assertEquals(
            "fixture: the same pictures at an angle from the first moment at the bar do turn the form cues off",
            listOf("TRK-6"),
            run(good.map { it.filmedAtAnAngle() }, coach(fromTop = false)).notices.map { it.eventId }
        )
        assertEquals(3, run.repCount)
        assertEquals("no counting-only notice", emptyList<String>(), run.notices.map { it.eventId })
        assertFalse(run.summary.sideViewChecksDisabled)
        assertEquals(before.counts, run.counts)
        // The setup checks begin when the bar is known to rest, on pictures that are by then at an angle: the setup
        // cue the lifter found at the bar heard is not spoken. Nothing is said that he did not hear.
        assertTrue("${run.notCounts} within ${before.notCounts}", before.notCounts.containsAll(run.notCounts))

        // The same when reps had been counted at the top before the bar came to rest
        val goodAfterReps = (
            moves(stand(1.5), DeadliftMove(1.0, 1.0)) +
                conventional(reps = 2, setupSec = 0.9, pauseSec = 0.5, leadOutSec = 0.0) +
                conventional(reps = 3, setupSec = 2.5, pauseSec = 2.5)
            ).retimed()
        val cleanRun = run(goodAfterReps)
        val rested = cleanRun.fromTop.indexOfLast { it } + 1
        assertEquals("fixture: two reps were counted at the top", 2, cleanRun.outcomes[rested].stateSnapshot.repCount)
        val afterReps = run(goodAfterReps.mapIndexed { i, f -> if (i >= rested - 15) f.filmedAtAnAngle() else f })
        assertEquals(listOf("1", "2", "3", "4", "5"), afterReps.counts)
        assertEquals("no counting-only notice", emptyList<String>(), afterReps.notices.map { it.eventId })
        assertFalse("the form checks are on (each is held while it cannot see what it needs, CUE-7)", afterReps.summary.sideViewChecksDisabled)
    }

    @Test
    fun `SEG-8 found at the bar first, a deadlift from the floor is untouched by the top start`() {
        val frames = conventional(faults = floorFaults)
        val on = run(frames)
        val off = run(frames, coach(fromTop = false))
        assertEquals(off.outcomes.map { it.stateSnapshot.state to it.stateSnapshot.repCount }, on.outcomes.map { it.stateSnapshot.state to it.stateSnapshot.repCount })
        assertEquals(off.outcomes.map { o -> o.utterancesToSpeak.map { it.eventOrFaultId to it.text } }, on.outcomes.map { o -> o.utterancesToSpeak.map { it.eventOrFaultId to it.text } })
        assertEquals(off.summary.cueLogs, on.summary.cueLogs)
        assertTrue(on.atTop.none { it })
        assertEquals(3, on.repCount)
    }

    @Test
    fun `SEG-8 when the bar comes to rest on the floor the set is a deadlift from the floor from there on`() {
        // Seen standing; two quick pulls with under a second at the bar; then three with the bar reset for 2.5 s
        val frames = (
            moves(stand(1.5), DeadliftMove(1.0, 1.0)) +
                conventional(reps = 2, setupSec = 0.9, pauseSec = 0.5, leadOutSec = 0.0) +
                conventional(reps = 3, setupSec = 2.5, pauseSec = 2.5)
            ).retimed()
        val run = run(frames)
        assertEquals("no rep is lost or counted twice", listOf("1", "2", "3", "4", "5"), run.counts)
        assertEquals(listOf(true, true, false, false, false), run.reps.map { it.startedFromTop })
        val handedOver = run.indexWhereCounted(2) + 1
        assertTrue("no form cue while counting from the top", run.outcomes.take(handedOver).flatMap { it.utterancesToSpeak }.all { it.eventOrFaultId == "REP_COUNT" || it.eventOrFaultId == LiveCoachingSession.FRAMING_READY_EVENT })
        assertTrue("form cues from the floor on: ${run.notCounts}", run.notCounts.any { it.startsWith("CLEAN_REP") })
        assertFalse(run.summary.sideViewChecksDisabled)
    }

    @Test
    fun `SEG-8 once the bar rests on the floor, a deadlift filmed at an angle is told it is counting only`() {
        val frames = (
            moves(stand(1.5), DeadliftMove(1.0, 1.0)) +
                conventional(reps = 2, setupSec = 0.9, pauseSec = 0.5, leadOutSec = 0.0) +
                conventional(reps = 3, setupSec = 2.5, pauseSec = 2.5)
            ).retimed().map { it.filmedAtAnAngle() }
        val run = run(frames)
        assertEquals(listOf("1", "2", "3", "4", "5"), run.counts)
        assertEquals("said once, after the set has become a deadlift from the floor", listOf("TRK-6"), run.notices.map { it.eventId })
        val saidAt = run.outcomes.indexOfFirst { it.notice != null }
        assertTrue("not while the set was counted from the top", saidAt > run.indexWhereCounted(2))
        assertTrue(run.summary.sideViewChecksDisabled)
    }

    @Test
    fun `FRM-9 the pictures the form checks are judged on are those of the descent that ended on the floor`() {
        // Two deep reps with a short hold in the floor start position, the picture right; then the bar is lowered
        // to the floor and left there, filmed at an angle from when it is lowered. The holds of the reps are not
        // what the picture is judged on.
        // After each rep the lifter rests at the top for 2.5 s: long enough for a notice to be due, and none is
        val reps = moves(
            stand(1.5),
            *rep(depth = 0.95, holdSec = 0.6, topSec = 2.5).toTypedArray(),
            *rep(depth = 0.95, holdSec = 0.6, topSec = 2.5).toTypedArray()
        )
        val lowered = SyntheticLiftGenerator.generateDeadliftMoves(spec, listOf(DeadliftMove(1.0, 1.2), DeadliftMove(1.0, 3.0)))
        val frames = (reps + lowered.map { it.filmedAtAnAngle() } + conventional(reps = 2, setupSec = 0.5).map { it.filmedAtAnAngle() }).retimed()
        val run = run(frames)
        assertEquals(listOf("1", "2", "3", "4"), run.counts)
        assertEquals(listOf(true, true, false, false), run.reps.map { it.startedFromTop })
        assertEquals(
            "told once it is counting only, after the bar came to rest",
            listOf("Counting only. For form cues, film deadlifts from the side."),
            run.notices.map { it.text }
        )
        assertTrue(run.summary.sideViewChecksDisabled)
    }

    // ---- TRK-7 ----

    @Test
    fun `TRK-7 a lifter standing at the top is not told the coach cannot find the start position`() {
        val standing = moves(stand(9.0))
        assertTrue(run(standing).notices.isEmpty())
        assertEquals(
            listOf("I can't find your start position. Check the lift selected."),
            run(standing, coach(fromTop = false)).notices.map { it.text }
        )
        // Nobody in the picture is still told so
        val nobody = standing.map { it.copy(numPosesDetected = 0) }
        assertEquals(listOf("I can't see you. Step into the picture."), run(nobody).notices.map { it.text })

        // Standing with the hands at the chest (a bar on the back, another lift) is not the top of a deadlift
        val handsUp = standing.movedDown(-40.0, parts = armLandmarks)
        val other = run(handsUp)
        assertTrue(other.atTop.none { it })
        assertEquals(listOf("I can't find your start position. Check the lift selected."), other.notices.map { it.text })

        // How far above the hip the hands may be is a named setting: with 60 cm allowed, the same pictures are the top
        val allowed = run(handsUp, coach(thresholds = ThresholdConfig.DEFAULTS.withOverride("segTopHandAboveHipMaxCm", 60.0)))
        assertTrue("segTopHandAboveHipMaxCm = 60: the top is found", allowed.atTop.any { it })
        assertTrue(allowed.notices.isEmpty())
    }

    // ---- After-set RDL from the top (M_RDL2) ----

    @Test
    fun `SEG-8 REC-2 REC-3 the pass after the set counts RDLs from the top by default, keeps rep 1 in trim, and respects the switch`() {
        // 5 s standing before rep 1 so we verify trim starts ~2 s before rep 1 instead of chopping rep 1 off.
        val frames = moves(stand(5.0), *List(3) { rep(depth = 0.65) }.flatten().toTypedArray(), stand(4.0))
        assertFalse("LiftStateMachine defaults off unless asked for", LiftStateMachine(LiftType.DEADLIFT).deadliftFromTopEnabled)

        val afterSetOn = SetLocalizer.localizeAndSegment(
            rawFrames = frames,
            liftType = LiftType.DEADLIFT,
            profileHeightCm = 175.0,
            thresholds = ThresholdConfig.DEFAULTS,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val countedOn = afterSetOn.stateMachineSnapshot.completedReps.filter { it.counted && !it.isFailedRep }
        assertEquals("all 3 RDL reps counted after the set", 3, countedOn.size)
        assertTrue("all counted from the top", countedOn.all { it.startedFromTop })
        val rep1Start = countedOn.first().phaseTimestamps.repStartMs
        val rep3End = countedOn.last().phaseTimestamps.repEndMs
        assertTrue(
            "trim keeps full lead-in before rep 1: trimStart=${afterSetOn.requestedTrimStartRawMs}, rep1Start=$rep1Start",
            afterSetOn.requestedTrimStartRawMs <= rep1Start - 1_500L
        )
        assertTrue(
            "trim keeps full lead-out after last rep: trimEnd=${afterSetOn.requestedTrimEndRawMs}, rep3End=$rep3End",
            afterSetOn.requestedTrimEndRawMs >= rep3End + 1_500L
        )

        // Floor deadlift stays floor-only (0 reps startedFromTop, identical to switch off).
        val floorFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadInSec = 4.0, leadOutSec = 4.0)
        )
        val floorOn = SetLocalizer.localizeAndSegment(floorFrames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = spec.scalePxPerCm)
        val floorOff = SetLocalizer.localizeAndSegment(
            floorFrames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = spec.scalePxPerCm,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("segOfflineDeadliftFromTopEnabled", 0.0)
        )
        assertEquals(3, floorOn.stateMachineSnapshot.repCount)
        assertTrue("floor deadlift stays floor-counted", floorOn.stateMachineSnapshot.completedReps.none { it.startedFromTop })
        assertEquals(floorOff.stateMachineSnapshot.repCount, floorOn.stateMachineSnapshot.repCount)
        assertEquals(floorOff.requestedTrimStartRawMs, floorOn.requestedTrimStartRawMs)
        assertEquals(floorOff.requestedTrimEndRawMs, floorOn.requestedTrimEndRawMs)

        // With the Settings switch off, SetLocalizer behaves as floor-only (pre-M_RDL2).
        val afterSetOff = SetLocalizer.localizeAndSegment(
            rawFrames = rdl(reps = 3, depth = 0.9),
            liftType = LiftType.DEADLIFT,
            profileHeightCm = 175.0,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("segOfflineDeadliftFromTopEnabled", 0.0),
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        assertTrue(afterSetOff.stateMachineSnapshot.completedReps.none { it.startedFromTop })
        assertEquals(
            "matches live coach without top start when switch off",
            run(rdl(reps = 3, depth = 0.9), coach(fromTop = false)).reps.map { it.counted to it.startedFromTop },
            afterSetOff.stateMachineSnapshot.completedReps.map { it.counted to it.startedFromTop }
        )
    }

    @Test
    fun `POSE-13 SEG-8 upside-down torso glitch frames at RDL bottom are dropped live and offline without dropping the rep`() {
        // Reproduces Dec 17 9:29 PM RDL (set 136 rep 6): MediaPipe flips shoulders 30+ cm below hips and wrists
        // 40 cm lower for 4 frames around the bottom turn, which previously spiked depthCm past barWasPutDown.
        val clean = moves(stand(1.5), *List(6) { rep(depth = 0.65) }.flatten().toTypedArray(), stand(2.0))
        val baselineLoc = SetLocalizer.localizeAndSegment(clean, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = spec.scalePxPerCm)
        val rep6Bottom = baselineLoc.stateMachineSnapshot.completedReps[5].phaseTimestamps.bottomMs!!

        // Flip shoulders below hips and drop wrists 45 cm on 4 frames bracketing rep 6's bottom (alternating + consecutive,
        // matching the exact pattern in set 136 that bypassed PoseGlitchFilter's neighbor median).
        val glitchTs = clean.filter { it.timestampMs in (rep6Bottom - 140L)..(rep6Bottom + 140L) }
            .filterIndexed { idx, _ -> idx in setOf(0, 2, 4, 5) }
            .map { it.timestampMs }
            .toSet()
        assertTrue("injected 4 glitch frames", glitchTs.size >= 4)

        val glitched = clean.map { f ->
            if (f.timestampMs !in glitchTs) f else {
                val dyNorm = (45.0 * spec.scalePxPerCm) / f.frameHeightPx
                val updated = f.imageLandmarks.mapIndexed { i, lm ->
                    when (i) {
                        LandmarkIndex.LEFT_SHOULDER.index, LandmarkIndex.RIGHT_SHOULDER.index ->
                            lm.copy(y = (f.imageLandmark(LandmarkIndex.LEFT_HIP).y + 0.14).coerceAtMost(0.98))
                        LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index ->
                            lm.copy(y = (lm.y + dyNorm).coerceAtMost(0.98))
                        else -> lm
                    }
                }
                f.copy(imageLandmarks = updated)
            }
        }

        // Verify isInvertedStandingTorso fires on the glitched frame for DEADLIFT, never for BENCH_PRESS, and never
        // when disabled (segGlitchMaxTorsoInvertSin = 0.0).
        val sampleGlitch = glitched.first { it.timestampMs in glitchTs }
        assertTrue(PoseGlitchFilter.isInvertedStandingTorso(sampleGlitch, LiftType.DEADLIFT))
        assertFalse(PoseGlitchFilter.isInvertedStandingTorso(sampleGlitch, LiftType.BENCH_PRESS))
        assertFalse(
            PoseGlitchFilter.isInvertedStandingTorso(
                sampleGlitch, LiftType.DEADLIFT, ThresholdConfig.DEFAULTS.withOverride("segGlitchMaxTorsoInvertSin", 0.0)
            )
        )
        // Normal deep RDL bottom (clean) is never marked inverted.
        val sampleCleanBottom = clean.first { it.timestampMs == rep6Bottom }
        assertFalse(PoseGlitchFilter.isInvertedStandingTorso(sampleCleanBottom, LiftType.DEADLIFT))

        // With glitch filter disabled: reproduces the exact set 136 failure (rep 6 dropped as barWasPutDown -> 5 reps).
        val filterOff = ThresholdConfig.DEFAULTS.withOverride("segGlitchMaxTorsoInvertSin", 0.0)
        val liveNoFilter = run(glitched, coach(thresholds = filterOff))
        assertEquals("reproducer: without inverted-torso drop, live drops rep 6", 5, liveNoFilter.repCount)
        val offNoFilter = SetLocalizer.localizeAndSegment(glitched, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = spec.scalePxPerCm, thresholds = filterOff)
        assertEquals("reproducer: without inverted-torso drop, offline drops rep 6", 5, offNoFilter.stateMachineSnapshot.repCount)

        // With M_RDL2 default filter: BOTH live and offline keep all 6 reps cleanly!
        val liveFixed = run(glitched)
        assertEquals("live keeps all 6 reps", listOf("1", "2", "3", "4", "5", "6"), liveFixed.counts)
        val offFixed = SetLocalizer.localizeAndSegment(glitched, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = spec.scalePxPerCm)
        assertEquals("offline keeps all 6 reps", 6, offFixed.stateMachineSnapshot.repCount)
        assertTrue("rep 6 ROM stays normal (<50 cm)", offFixed.stateMachineSnapshot.completedReps.last().romCm < 50.0)
    }

    @Test
    fun `SEG-8 CUE-7 top-start RDL positives never praise off-the-floor mechanics`() {
        val rdlPos = FaultDisplayNames.positiveHighlightsForSet(
            liftType = LiftType.DEADLIFT,
            repCount = 6,
            detectedFaultIds = emptySet(),
            notMeasuredFaultIds = setOf(RulesEngine.COUNTED_FROM_TOP_NOT_EVALUATED_ID)
        )
        assertTrue("still produces a neutral highlight", rdlPos.isNotEmpty())
        assertTrue("never mentions pulling off the floor: $rdlPos", rdlPos.none { it.contains("floor", ignoreCase = true) })

        val floorPos = FaultDisplayNames.positiveHighlightsForSet(
            liftType = LiftType.DEADLIFT,
            repCount = 6,
            detectedFaultIds = emptySet(),
            notMeasuredFaultIds = emptySet()
        )
        assertTrue("floor deadlift keeps floor positives: $floorPos", floorPos.any { it.contains("floor", ignoreCase = true) })
    }

    // ---- DEV-9 ----

    @Test
    fun `DEV-9 the generator's RDL from the top is the set these tests use, at any number of reps`() {
        val made = SyntheticLiftGenerator.generateRdlFromTop(spec.copy(repCount = 3))
        assertEquals("the set the camera screen plays for a Straight-Leg / RDL with no live camera", rdl(reps = 3), made)
        val run = run(made)
        assertEquals(listOf("1", "2", "3"), run.counts)
        assertTrue(run.reps.all { it.startedFromTop })
        assertTrue(run.notCounts.isEmpty() && run.notices.isEmpty())
        assertEquals(5, run(SyntheticLiftGenerator.generateRdlFromTop(spec.copy(repCount = 5))).repCount)
    }

    // ---- Section 0 #3 ----

    @Test
    fun `every number of the rule is read from the settings`() {
        fun counts(key: String, value: Double, frames: List<PoseFrame> = rdl(reps = 3)) =
            run(frames, coach(thresholds = ThresholdConfig.DEFAULTS.withOverride(key, value)))
        assertEquals(listOf("1", "2", "3"), run(rdl(reps = 3)).counts)

        // The top: never found when the limit cannot be met
        for ((key, value) in listOf(
            "segTopStartMinBackAngleDeg" to 95.0,
            "segTopStartMinJointAngleDeg" to 181.0,
            "segTopHandBelowHipMaxCm" to 1.0,
            "segTopStartFrames" to 5000.0
        )) {
            val r = counts(key, value)
            assertTrue("$key = $value: the top is not found", r.atTop.none { it })
            assertEquals(key, 0, r.repCount)
        }
        // (segTopHandAboveHipMaxCm: see the TRK-7 test, where hands at the chest become the top when it is raised)
        // The descent: never begins
        assertEquals(0, counts("segTopDepartDropCm", 200.0).repCount)
        assertEquals(0, counts("segTopDepartWindowSec", 0.01).repCount)
        // Back at the top: never, or later
        assertEquals(0, counts("segTopLockoutMinJointAngleDeg", 181.0).repCount)
        val normal = run(rdl(reps = 3))
        val upright = counts("segLockoutUprightBackAngleDeg", 88.0)
        assertEquals(listOf("1", "2", "3"), upright.counts)
        val later = upright.outcomes[upright.indexWhereCounted(1)].smoothedFrame.timestampMs - normal.outcomes[normal.indexWhereCounted(1)].smoothedFrame.timestampMs
        assertTrue("with a stricter lockout the count comes later ($later ms)", later >= 100L)
        // Near the bottom: with a band taller than the rep, the hands never rise out of it, and no rep is counted
        assertEquals(emptyList<String>(), counts("segTopNearBottomBandCm", 60.0).counts)
    }

    @Test
    fun `the rule's numbers are named settings`() {
        val byKey = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        val expected = mapOf(
            "segTopStartMinBackAngleDeg" to (55.0 to "deg"),
            "segTopStartMinJointAngleDeg" to (120.0 to "deg"),
            "segTopLockoutMinJointAngleDeg" to (136.0 to "deg"),
            "segTopHandBelowHipMaxCm" to (25.0 to "cm"),
            "segTopHandAboveHipMaxCm" to (14.0 to "cm"),
            "segTopStartFrames" to (3.0 to "ratio"),
            "segTopDepartDropCm" to (9.0 to "cm"),
            "segTopDepartWindowSec" to (1.5 to "s"),
            "segTopMinDescentCm" to (25.0 to "cm"),
            "segTopMinRepSec" to (0.6 to "s"),
            "segTopNearBottomBandCm" to (8.0 to "cm"),
            "segTopFloorRestSec" to (1.7 to "s"),
            "segTopPutDownDeeperCm" to (12.0 to "cm"),
            "segOfflineDeadliftFromTopEnabled" to (1.0 to "ratio"),
            "segRdlLabelMinReps" to (2.0 to "reps"),
            "segGlitchMaxTorsoInvertSin" to (0.55 to "ratio")
        )
        for ((key, want) in expected) {
            val d = byKey.getValue(key)
            assertEquals(key, want.first, d.defaultValue, 1e-9)
            assertEquals(key, "Segmentation", d.section)
            assertEquals(key, want.second, d.unit)
            assertEquals(key, want.first + 1.0, ThresholdConfig.DEFAULTS.withOverride(key, want.first + 1.0).toMap().getValue(key), 1e-9)
        }
    }
}
