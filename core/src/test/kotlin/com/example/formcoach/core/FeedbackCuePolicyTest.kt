package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueArbiter
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.cues.FeedbackCuePolicy
import com.example.formcoach.core.cues.IssueFeedbackRecord
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.state.RepPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackCuePolicyTest {
    private val th = ThresholdConfig.DEFAULTS
    private val dayMs = 86_400_000L
    private val now = 1_800_000_000_000L

    @Test fun `CUE-12 policy counts recent thumbs-down per lift, resets on thumbs-up or unmute, and expires`() {
        val records = listOf(
            // 2 recent downs on DL-7 (deadlift) -> muted & deprioritized
            IssueFeedbackRecord("DEADLIFT", "DL-7", true, now - 5 * dayMs),
            IssueFeedbackRecord("DEADLIFT", "DL-7", true, now - 1 * dayMs),
            // 1 recent down on DL-8 -> deprioritized only (not muted)
            IssueFeedbackRecord("DEADLIFT", "DL-8", true, now - 2 * dayMs),
            // 2 downs followed by a newer thumbs-up on DL-4 -> cleared
            IssueFeedbackRecord("DEADLIFT", "DL-4", true, now - 10 * dayMs),
            IssueFeedbackRecord("DEADLIFT", "DL-4", true, now - 8 * dayMs),
            IssueFeedbackRecord("DEADLIFT", "DL-4", false, now - 3 * dayMs),
            // 2 downs older than 30 days on DL-9 -> expired
            IssueFeedbackRecord("DEADLIFT", "DL-9", true, now - 40 * dayMs),
            IssueFeedbackRecord("DEADLIFT", "DL-9", true, now - 35 * dayMs),
            // OVERALL_REPORT and blank ignored
            IssueFeedbackRecord("DEADLIFT", "OVERALL_REPORT", true, now - 1 * dayMs),
            IssueFeedbackRecord("DEADLIFT", "OVERALL_REPORT", true, now - 1 * dayMs),
            IssueFeedbackRecord("DEADLIFT", "  ", true, now - 1 * dayMs),
            // Other lift (BACK_SQUAT) does not leak into DEADLIFT
            IssueFeedbackRecord("BACK_SQUAT", "SQ-2", true, now - 1 * dayMs),
            IssueFeedbackRecord("BACK_SQUAT", "SQ-2", true, now - 2 * dayMs)
        )
        val dl = FeedbackCuePolicy.evaluateForLift("DEADLIFT", records, now, emptyMap(), th)
        assertEquals(setOf("DL-7"), dl.mutedFaultIds)
        assertEquals(mapOf("DL-7" to 2, "DL-8" to 1), dl.recentDownCounts)

        // Zero minThumbsDown disables muting while preserving recentDownCounts
        val muteOff = FeedbackCuePolicy.evaluateForLift(
            "DEADLIFT", records, now, emptyMap(), th.withOverride("cueMuteMinThumbsDown", 0.0)
        )
        assertTrue(muteOff.mutedFaultIds.isEmpty())
        assertEquals(2, muteOff.recentDownCounts["DL-7"])

        // Zero lookback disables both
        val lookbackOff = FeedbackCuePolicy.evaluateForLift(
            "DEADLIFT", records, now, emptyMap(), th.withOverride("cueMuteLookbackDays", 0.0)
        )
        assertTrue(lookbackOff.mutedFaultIds.isEmpty())
        assertTrue(lookbackOff.recentDownCounts.isEmpty())

        // Unmute timestamp clears older downs on DL-7 without touching SQ-2
        val unmuted = mapOf(FeedbackCuePolicy.unmuteKey("DEADLIFT", "DL-7") to now)
        assertTrue(FeedbackCuePolicy.evaluateForLift("DEADLIFT", records, now, unmuted, th).mutedFaultIds.isEmpty())
        val allMuted = FeedbackCuePolicy.allMutedEntries(records, now, unmuted, th)
        assertEquals(1, allMuted.size)
        assertEquals("BACK_SQUAT", allMuted.single().lift)
        assertEquals("SQ-2", allMuted.single().faultId)
        assertEquals(2, allMuted.single().recentDownCount)

        // Settings descriptors under Cue Engine and round-trip
        for (k in listOf("cueMuteMinThumbsDown", "cueMuteLookbackDays")) {
            val d = ThresholdConfig.DESCRIPTORS.first { it.key == k }
            assertEquals("Cue Engine", d.section)
            assertEquals(7.0, th.withOverride(k, 7.0).toMap().getValue(k), 0.0)
        }
    }

    @Test fun `CUE-12 CueArbiter mutes setup, eccentric, and between-rep cues while keeping rep cards and other faults`() {
        val arbiter = CueArbiter(
            cueTimingMode = CueTimingMode.MODE_B,
            positiveReinforcementEnabled = true,
            thresholds = th,
            mutedFaultIds = setOf("DL-4", "SQ-5", "OP-1")
        )
        fun fault(id: String, severity: Int = 2, phase: RepPhase = RepPhase.CONCENTRIC) = DetectedFault(
            faultId = id, severity = severity, confidence = 0.95, phase = phase,
            startFrameIndex = 0, endFrameIndex = 10, startTimestampMs = 0L, endTimestampMs = 300L,
            measuredValue = 20.0, thresholdUsed = 15.0
        )
        // Setup muted -> silent, logged as muted_by_user_feedback, card text preserved
        val setupRes = arbiter.onSetupEvaluated(1000L, listOf(fault("DL-4", phase = RepPhase.NONE)), framingGreen = true, poseFps = 30.0, landmarksValid = true)
        assertFalse(setupRes.shouldSpeak)
        assertNull(setupRes.textToSpeak)
        assertNotNull(setupRes.repCardCueText)
        assertEquals(FeedbackCuePolicy.SUPPRESSED_REASON, setupRes.logEntry?.suppressedReason)

        // Eccentric muted -> silent, logged as muted_by_user_feedback
        val eccRes = arbiter.onEccentricFaultDetected(2000L, listOf(fault("SQ-5", phase = RepPhase.ECCENTRIC)), framingGreen = true, poseFps = 30.0, landmarksValid = true)
        assertFalse(eccRes.shouldSpeak)
        assertEquals(FeedbackCuePolicy.SUPPRESSED_REASON, eccRes.logEntry?.suppressedReason)

        // Between-rep muted -> silent, NO "Good." praise, repCardCueText preserved
        val op1 = fault("OP-1")
        val repEval = RepRuleEvaluation(repNumber = 1, counted = true, isFailedRep = false, faults = listOf(op1), notEvaluated = emptyList())
        val repRes = arbiter.onRepCompleted(3000L, repEval, inDetectedPause = true, framingGreen = true, poseFps = 30.0, landmarksValid = true)
        assertFalse(repRes.shouldSpeak)
        assertNull(repRes.textToSpeak)
        assertNotNull(repRes.repCardCueText)
        assertEquals(FeedbackCuePolicy.SUPPRESSED_REASON, repRes.logEntry?.suppressedReason)

        // Unmuted fault alongside muted fault still speaks
        val op2 = fault("OP-2", severity = 1)
        val mixedEval = RepRuleEvaluation(repNumber = 2, counted = true, isFailedRep = false, faults = listOf(op1, op2), notEvaluated = emptyList())
        val mixedRes = arbiter.onRepCompleted(6000L, mixedEval, inDetectedPause = true, framingGreen = true, poseFps = 30.0, landmarksValid = true)
        assertTrue(mixedRes.shouldSpeak)
        assertEquals("OP-2", mixedRes.logEntry?.faultIdOrEvent)
    }

    @Test fun `CUE-12 LiveCoachingSession suppresses muted OP-1 cue and counts reps and prompt line omitted when empty`() {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 2,
                setupHoldSec = 1.0,
                interRepPauseSec = 1.2,
                injectedFaults = listOf(FaultInjection("OP-1", 19.5, setOf(1)))
            )
        )
        val op1Cue = CueLibrary.entryFor("OP-1")!!.betweenRepCue!!
        fun runSpoken(muted: Set<String>): Pair<Int, List<String>> {
            val live = LiveCoachingSession(
                liftType = LiftType.OVERHEAD_PRESS,
                initialScalePxPerCm = 3.5,
                requireGreenFramingForAutoArm = false,
                mutedFaultIds = muted
            )
            val spoken = mutableListOf<String>()
            var reps = 0
            for (f in frames) {
                val out = live.processFrame(f)
                spoken += out.utterancesToSpeak.map { it.text }
                reps = out.stateSnapshot.repCount
            }
            return reps to spoken
        }
        val (r0, s0) = runSpoken(emptySet())
        val (r1, s1) = runSpoken(setOf("OP-1"))
        assertEquals(2, r0)
        assertEquals(2, r1)
        assertTrue("Expected unmuted OP-1 cue in $s0", op1Cue in s0)
        assertFalse("Expected muted OP-1 cue suppressed in $s1", op1Cue in s1)

        val baseParams = GeminiDynamicPromptParams(
            liftDisplayName = "Overhead Press",
            variantDisplayName = "Strict Press",
            loadValue = 95.0,
            loadUnitsSymbol = "lb",
            targetReps = 5,
            lifterHeightCm = 175.0,
            experienceLevel = "INTERMEDIATE",
            coachNotes = "",
            sentClipDurationSec = 12.0,
            wasClipCappedTo90Sec = false,
            sampledFps = 8,
            kinematicJson = "{}"
        )
        val emptyPrompt = GeminiDynamicPromptBuilder.buildUserContextText(baseParams)
        assertFalse(emptyPrompt.contains("Lifter feedback:"))
        val withPrompt = GeminiDynamicPromptBuilder.buildUserContextText(
            baseParams.copy(deprioritizedFaultIds = mapOf("OP-1" to 2, "OP-3" to 1))
        )
        assertTrue(withPrompt.contains("OP-1 (2x), OP-3 (1x)"))
        assertTrue(withPrompt.length > emptyPrompt.length)
    }
}
