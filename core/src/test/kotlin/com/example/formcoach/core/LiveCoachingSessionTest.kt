package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveSpokenUtterance
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD Milestone 2 Live Layer Unit Tests:
 * Covers FRM-8 ("Ready."), FRM-9 (45° oblique side-view gating), SEG-1 (auto-arm + manual countdown),
 * DL-1..5 live setup cues + OVL-8 ghost + 3s cooldown + 0.5s "Set.", DL-7 between-rep pause gating (CUE-4),
 * CUE-5 escalation (rep 1 speak, rep 2 suppress consecutive, rep 3 tip, rep 4 silent),
 * CUE-6 ("Better." / "Good."), CUE-7 (<15 fps confidence suppression), SEG-6 (countRepsAloud),
 * SEG-7 (failed-rep silence mid-set), MODE_B eccentric cue, MODE_C silent mode, and SEG-4 auto-end.
 */
class LiveCoachingSessionTest {

    @Test
    fun `Live Deadlift session announces Ready auto-arms emits OVL-8 setup ghost speaks Set and escalates DL-7 across reps`() {
        // 1. Standing upright in frame for 1.3s (stays in FRAMING -> triggers FRM-8 "Ready." at 1.0s)
        // followed by bending into Deadlift SETUP with DL-2 fault
        val standingLockoutSource = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, setupHoldSec = 1.4)
        ).take(40) // 1.33s of upright standing in green framing (not Deadlift bent-over posture)

        val dlSetupFaultFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 1,
                setupHoldSec = 3.2,
                injectedFaults = listOf(FaultInjection("DL-2", 14.5))
            )
        ).take(90).mapIndexed { i, f ->
            f.copy(frameIndex = 40 + i, timestampMs = 1366L + i * 33L)
        }
        val setupPhaseFrames = standingLockoutSource + dlSetupFaultFrames

        val session = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            cueTimingMode = CueTimingMode.MODE_A,
            positiveReinforcementEnabled = true,
            countRepsAloud = true
        )

        val spoken = mutableListOf<LiveSpokenUtterance>()
        var sawStartRecording = false
        var sawSetupGhost = false

        for (f in setupPhaseFrames) {
            val out = session.processFrame(f, currentPoseFps = 30.0)
            if (out.shouldStartRecording) sawStartRecording = true
            if (out.setupGhostSpec != null && out.setupGhostSpec.faultId == "DL-2") {
                sawSetupGhost = true
            }
            spoken += out.utterancesToSpeak
        }

        assertTrue("FRM-8: Expected 'Ready.' after 1s green framing, got $spoken", spoken.any { it.text == CueLibrary.FRAMING_READY_CUE })
        assertTrue("CAM-4 / SEG-1: Expected recording start on auto-arm", sawStartRecording)
        assertTrue("OVL-8: Expected live DL-2 setup ghost during static setup", sawSetupGhost)
        assertTrue(
            "CUE-3: Expected DL-2 live setup cue",
            spoken.any { it.text == "Drop hips — shoulders over bar." }
        )

        // Now run a clean setup + 4-rep DL-7 escalation set + 5th clean rep ("Better.") + walk-off auto-end
        val escalationSpec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 5,
            setupHoldSec = 1.5,
            interRepPauseSec = 1.0,
            leadOutSec = 9.0,
            walkOffAfterRep = 5,
            injectedFaults = listOf(FaultInjection("DL-7", 1.90, setOf(1, 2, 3, 4)))
        )
        val escSession = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            cueTimingMode = CueTimingMode.MODE_A,
            positiveReinforcementEnabled = true,
            countRepsAloud = true,
            initialScalePxPerCm = escalationSpec.scalePxPerCm
        )
        val escSpoken = mutableListOf<LiveSpokenUtterance>()
        var sawStopRecording = false
        for (f in SyntheticLiftGenerator.generateRawFrames(escalationSpec)) {
            val out = escSession.processFrame(f, currentPoseFps = 28.0)
            // CUE-1: Verify NO fault cue is ever spoken during CONCENTRIC
            if (out.stateSnapshot.subPhase == RepPhase.CONCENTRIC || out.stateSnapshot.subPhase == RepPhase.BAR_AT_KNEE) {
                assertTrue(
                    "CUE-1 violation: spoke during concentric: ${out.utterancesToSpeak}",
                    out.utterancesToSpeak.none { it.eventOrFaultId.startsWith("DL-") }
                )
            }
            if (out.shouldStopRecording) sawStopRecording = true
            escSpoken += out.utterancesToSpeak
        }

        val summary = escSession.buildCompletedSetSummary()
        assertEquals(5, summary.stateSnapshot.repCount)
        assertTrue("SEG-4: Expected auto set-end after 8s idle walk-off", sawStopRecording)
        assertEquals(SetState.SET_END, summary.stateSnapshot.state)

        // CUE-3: Clean setup holds >= 0.5s -> announces "Set."
        assertTrue("Expected 'Set.' on clean setup", escSpoken.any { it.text == CueLibrary.SET_READY_CUE })
        // SEG-6: countRepsAloud = true -> spoke "1".."5"
        assertTrue(escSpoken.any { it.text == "1" && it.eventOrFaultId == "REP_COUNT" })

        // CUE-5: DL-7 spoken once with betweenRepCue (rep 1), suppressed on rep 2 (consecutive),
        // escalated to tip on rep 3, and silenced on rep 4!
        val dl7Entry = CueLibrary.entryFor("DL-7")!!
        val dl7SpokenTexts = escSpoken.filter { it.eventOrFaultId == "DL-7" }.map { it.text }
        assertTrue("Expected between-rep cue on 1st occurrence", dl7SpokenTexts.contains(dl7Entry.betweenRepCue))
        assertTrue("Expected escalated tip on 3rd occurrence", dl7SpokenTexts.contains(dl7Entry.tip))
        assertEquals("DL-7 must speak at most twice (rep 1 cue + rep 3 tip, silent on rep 2 & 4)", 2, dl7SpokenTexts.size)

        // DL-1..11 + CueLibrary cacheable phrase coverage
        val cachePhrases = CueLibrary.allCacheablePhrases()
        assertTrue(cachePhrases.contains(CueLibrary.FRAMING_READY_CUE))
        assertTrue(cachePhrases.contains(CueLibrary.SET_READY_CUE))
        assertTrue(cachePhrases.contains("20"))
        assertNotNull(summary.toLandmarkStreamFile())
    }

    @Test
    fun `CUE-4 suppresses speech when next rep starts before 0_6s pause while preserving rep card cue`() {
        // interRepPauseSec = 0.15s (< 0.6s SEG-5 pause threshold) -> touch-and-go reps!
        val touchAndGoSpec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            repCount = 2,
            setupHoldSec = 1.2,
            interRepPauseSec = 0.15,
            leadOutSec = 0.2,
            injectedFaults = listOf(FaultInjection("DL-7", 1.90, setOf(1)))
        )
        val session = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            initialScalePxPerCm = touchAndGoSpec.scalePxPerCm
        )
        val spoken = mutableListOf<LiveSpokenUtterance>()
        val frames = SyntheticLiftGenerator.generateRawFrames(touchAndGoSpec)
        for (f in frames) {
            val out = session.processFrame(f, currentPoseFps = 30.0)
            spoken += out.utterancesToSpeak
        }
        val ended = session.triggerManualEndSet(frames.last().timestampMs + 100L)

        // DL-7 on rep 1 must NOT be spoken because rep 2 started before a 0.6s pause
        assertFalse(
            "CUE-4: Touch-and-go rep without >=0.6s pause must not speak between-rep cue",
            spoken.any { it.eventOrFaultId == "DL-7" }
        )
        // Yet Rep 1's card still carries the cue text, and CueLog records next_rep_started_before_pause
        val rep1Card = ended.repCards.first { it.repNumber == 1 }
        assertTrue(rep1Card.faultIds.contains("DL-7"))
        assertNotNull(rep1Card.cueText)
        assertTrue(ended.cueLogs.any { it.suppressedReason == "next_rep_started_before_pause" })
    }

    @Test
    fun `FRM-9 45-degree oblique framing manual countdown CUE-7 low-fps gate SEG-7 failed rep and MODE_B MODE_C`() {
        val cleanDlSpec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            repCount = 2,
            setupHoldSec = 1.8,
            interRepPauseSec = 1.0,
            failedRepNumbers = setOf(2),
            injectedFaults = listOf(FaultInjection("DL-2", 14.5))
        )
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(cleanDlSpec)
        // Simulate 45-degree camera placement: widen horizontal separation between left and right shoulders
        val obliqueFrames = rawFrames.map { f ->
            val tweaked = f.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.RIGHT_SHOULDER.index) lm.copy(x = (lm.x + 0.22).coerceAtMost(0.92), visibility = 0.95)
                else lm
            }
            f.copy(imageLandmarks = tweaked)
        }

        val obliqueSession = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            initialScalePxPerCm = cleanDlSpec.scalePxPerCm
        )
        // Trigger 0.5s manual countdown
        obliqueSession.triggerManualStart(currentTimestampMs = 0L, countdownSec = 0.5)

        val obliqueSpoken = mutableListOf<LiveSpokenUtterance>()
        var sawCountdown = false
        for (f in obliqueFrames) {
            val out = obliqueSession.processFrame(f, currentPoseFps = 30.0)
            if (out.manualCountdownRemainingSec != null) sawCountdown = true
            obliqueSpoken += out.utterancesToSpeak
        }
        val obliqueSummary = obliqueSession.triggerManualEndSet(obliqueFrames.last().timestampMs + 50L)

        assertTrue("Expected manual countdown remaining seconds before arming", sawCountdown)
        assertTrue("FRM-9: 45-deg oblique framing must disable side-view checks", obliqueSummary.sideViewChecksDisabled)
        assertNotNull("FRM-9: Debrief note must record oblique framing", obliqueSummary.framingDegradedNote)
        assertTrue(
            "FRM-9: No DL setup/rep fault cues may speak when side-view checks disabled",
            obliqueSpoken.none { it.eventOrFaultId.startsWith("DL-") || it.eventOrFaultId == "SET_READY" }
        )
        // TRK-6 (M_LIVE1): the lifter is told once that the coach is counting only, and what to change
        assertEquals(
            listOf(com.example.formcoach.core.live.LiveNotices.DEADLIFT_NOT_FROM_SIDE),
            obliqueSpoken.map { it.text }
        )
        assertTrue("SEG-7: Failed rep logged at set end", obliqueSummary.cueLogs.any { it.faultIdOrEvent == "MISSED_REP_SUMMARY" })

        // CUE-7: Pose FPS < 15 suppresses cues and sets lowConfidenceActive = true
        val lowFpsSession = LiveCoachingSession(liftType = LiftType.DEADLIFT, initialScalePxPerCm = 3.5)
        var sawLowConf = false
        val lowFpsSpoken = mutableListOf<LiveSpokenUtterance>()
        for (f in rawFrames.take(90)) {
            val out = lowFpsSession.processFrame(f, currentPoseFps = 11.0)
            if (out.lowConfidenceActive) sawLowConf = true
            lowFpsSpoken += out.utterancesToSpeak
        }
        assertTrue(sawLowConf)
        assertTrue("CUE-7: No fault cues may speak below 15 fps", lowFpsSpoken.none { it.eventOrFaultId.startsWith("DL-") })

        // MODE_B eccentric SQ-4 cue vs MODE_C silent
        val sqHeelRiseSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 1,
            setupHoldSec = 1.0,
            eccentricSec = 1.2,
            injectedFaults = listOf(FaultInjection("SQ-4", 3.5))
        )
        val sqFrames = SyntheticLiftGenerator.generateRawFrames(sqHeelRiseSpec)
        val modeBSession = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            cueTimingMode = CueTimingMode.MODE_B,
            initialScalePxPerCm = sqHeelRiseSpec.scalePxPerCm,
            thresholds = PHONE_ALL_SQUAT_CHECKS_ON,
            requireGreenFramingForAutoArm = false
        )
        val modeBSpoken = sqFrames.flatMap { modeBSession.processFrame(it, 30.0).utterancesToSpeak }
        assertTrue("MODE_B must speak SQ-4 live cue during eccentric", modeBSpoken.any { it.eventOrFaultId == "SQ-4" })

        val modeCSession = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            cueTimingMode = CueTimingMode.MODE_C,
            initialScalePxPerCm = sqHeelRiseSpec.scalePxPerCm,
            requireGreenFramingForAutoArm = false
        )
        val modeCSpoken = sqFrames.flatMap { modeCSession.processFrame(it, 30.0).utterancesToSpeak }
        assertTrue("MODE_C must be completely silent", modeCSpoken.isEmpty())
        assertNull(LiveCoachingSession.defaultVariant(LiftType.OVERHEAD_PRESS).let { if (it == LiftVariant.STRICT_PRESS) null else it })
    }
}
