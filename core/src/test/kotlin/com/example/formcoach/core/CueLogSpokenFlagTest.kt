package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveSpokenUtterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CUE-10: a cue log is marked `spoken` only after the app confirms that audio playback of the matching
 * utterance started. The arbiter's `delivered` decision alone never makes a cue "spoken".
 */
class CueLogSpokenFlagTest {

    private val spec = SyntheticSetSpec(
        liftType = LiftType.DEADLIFT,
        variant = LiftVariant.CONVENTIONAL,
        repCount = 3,
        setupHoldSec = 1.5,
        interRepPauseSec = 1.0,
        leadOutSec = 1.0,
        injectedFaults = listOf(FaultInjection("DL-7", 1.90, setOf(1, 2, 3)))
    )

    private fun runSet(
        confirmPlayback: (LiveSpokenUtterance) -> Boolean
    ): Pair<LiveCompletedSetSummary, List<LiveSpokenUtterance>> {
        val session = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            cueTimingMode = CueTimingMode.MODE_A,
            initialScalePxPerCm = spec.scalePxPerCm
        )
        val emitted = mutableListOf<LiveSpokenUtterance>()
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        for (f in frames) {
            val out = session.processFrame(f, currentPoseFps = 28.0)
            for (utt in out.utterancesToSpeak) {
                emitted += utt
                if (confirmPlayback(utt)) session.markUtteranceSpoken(utt)
            }
        }
        return session.triggerManualEndSet(frames.last().timestampMs + 100L) to emitted
    }

    @Test
    fun `a new cue log entry is not spoken by default`() {
        assertFalse(CueLogEntry(1000L, "DL-7", "Push the floor away.", "rep=1", delivered = true).spoken)
    }

    @Test
    fun `no confirmed playback means no cue is spoken even though the arbiter delivered cues`() {
        val (summary, emitted) = runSet { false }
        assertTrue("the set must emit utterances for this test to mean anything", emitted.isNotEmpty())
        assertTrue(summary.cueLogs.any { it.delivered })
        assertTrue(summary.cueLogs.none { it.spoken })
    }

    @Test
    fun `only the cues whose playback was confirmed are spoken`() {
        val (summary, emitted) = runSet { it.eventOrFaultId == "DL-7" }
        val emittedDl7 = emitted.count { it.eventOrFaultId == "DL-7" }
        assertTrue("expected at least one DL-7 utterance, got $emitted", emittedDl7 >= 1)

        val spoken = summary.cueLogs.filter { it.spoken }
        assertEquals(emittedDl7, spoken.size)
        assertTrue(spoken.all { it.faultIdOrEvent == "DL-7" && it.delivered })

        // Cues the arbiter delivered but whose playback was not confirmed stay unspoken
        val deliveredOther = summary.cueLogs.filter { it.delivered && it.faultIdOrEvent != "DL-7" }
        assertTrue("expected a delivered non-DL-7 cue (for example 'Set.'), got ${summary.cueLogs}", deliveredOther.isNotEmpty())
        assertTrue(deliveredOther.none { it.spoken })
    }

    @Test
    fun `confirming every utterance marks exactly one log per utterance and never a suppressed one`() {
        val (summary, emitted) = runSet { true }
        assertEquals(emitted.size, summary.cueLogs.count { it.spoken })
        assertTrue(summary.cueLogs.filter { !it.delivered }.none { it.spoken })
    }

    @Test
    fun `confirming an utterance that has no cue log changes nothing`() {
        val session = LiveCoachingSession(liftType = LiftType.DEADLIFT, initialScalePxPerCm = spec.scalePxPerCm)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        for (f in frames) session.processFrame(f, currentPoseFps = 28.0)
        session.markUtteranceSpoken(LiveSpokenUtterance("3", "REP_COUNT", frames.last().timestampMs))
        session.markUtteranceSpoken(LiveSpokenUtterance("Push the floor away.", "DL-7", -1L))
        val summary = session.triggerManualEndSet(frames.last().timestampMs + 100L)
        assertTrue(summary.cueLogs.none { it.spoken })
    }
}
