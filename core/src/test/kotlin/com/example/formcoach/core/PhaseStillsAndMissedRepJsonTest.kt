package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PhaseStillSelector
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.NotEvaluatedReason
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.state.RepKeyframe
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_DEPTH3 (GEM-3, Section 9.4, Section 0 #3):
 * Verifies Files API keyframe preservation with bottom-still priority, inline payload size guard,
 * gemMaxPhaseStills named Settings threshold, and missed-attempt non-overwrite in KinematicJsonBuilder.
 */
class PhaseStillsAndMissedRepJsonTest {

    private data class FakeStill(val rep: Int, val label: String)

    private fun makeStills(repCount: Int): List<FakeStill> = buildList {
        val labels = listOf(
            RepKeyframe.SETUP_START,
            RepKeyframe.MID_POINT_OR_BOTTOM,
            RepKeyframe.EARLY_CONCENTRIC,
            RepKeyframe.LOCKOUT
        )
        for (rep in 1..repCount) {
            for (label in labels) add(FakeStill(rep, label))
        }
    }

    @Test
    fun `Section 0 #3 gemMaxPhaseStills defaults to 24, round-trips, and appears under Gemini & Storage`() {
        assertEquals(24.0, ThresholdConfig.DEFAULTS.gemMaxPhaseStills, 1e-9)
        assertEquals(24, ThresholdConfig.DEFAULTS.maxPhaseStills)
        val custom = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("gemMaxPhaseStills" to 16.0))
        assertEquals(16, custom.maxPhaseStills)
        val desc = ThresholdConfig.DESCRIPTORS.first { it.key == "gemMaxPhaseStills" }
        assertEquals("Gemini & Storage", desc.section)
        assertEquals(24.0, desc.defaultValue, 1e-9)
    }

    @Test
    fun `GEM-3 PhaseStillSelector keeps all bottom stills on Files API clips over 12 MB and preserves inline caps`() {
        val sixReps = makeStills(6) // 24 stills
        val fifteenMb = 15L * 1024L * 1024L
        val eightMb = 8L * 1024L * 1024L
        val threeMb = 3L * 1024L * 1024L

        // Files API upload > 12 MB: keeps all 24 stills (previously dropped to 0!)
        val files6 = PhaseStillSelector.selectIndices(sixReps, { it.label }, fifteenMb, usesFilesApi = true, maxPhaseStills = 24)
        assertEquals(24, files6.size)
        assertEquals((0 until 24).toList(), files6)

        // Files API upload on 10-rep set (40 stills > cap 24): guarantees ALL 10 bottom stills in chronological order
        val tenReps = makeStills(10)
        val files10 = PhaseStillSelector.selectIndices(tenReps, { it.label }, fifteenMb, usesFilesApi = true, maxPhaseStills = 24)
        assertEquals(24, files10.size)
        assertEquals("indices remain chronologically sorted", files10.sorted(), files10)
        val keptBottomReps = files10.map { tenReps[it] }.filter { it.label == RepKeyframe.MID_POINT_OR_BOTTOM }.map { it.rep }
        assertEquals("every rep's bottom still is preserved", (1..10).toList(), keptBottomReps)

        // Inline upload > 12 MB: drops stills to protect inline request payload budget
        val inline15 = PhaseStillSelector.selectIndices(sixReps, { it.label }, fifteenMb, usesFilesApi = false, maxPhaseStills = 24)
        assertTrue(inline15.isEmpty())

        // Inline upload 6..12 MB: caps at 12 stills while still prioritizing all 6 bottom stills first
        val inline8 = PhaseStillSelector.selectIndices(sixReps, { it.label }, eightMb, usesFilesApi = false, maxPhaseStills = 24)
        assertEquals(12, inline8.size)
        val inline8BottomReps = inline8.map { sixReps[it] }.filter { it.label == RepKeyframe.MID_POINT_OR_BOTTOM }.map { it.rep }
        assertEquals((1..6).toList(), inline8BottomReps)

        // Small inline upload <= 6 MB: keeps all stills up to cap
        val inline3 = PhaseStillSelector.selectIndices(sixReps, { it.label }, threeMb, usesFilesApi = false, maxPhaseStills = 24)
        assertEquals(24, inline3.size)

        // Zero cap or empty list returns empty
        assertTrue(PhaseStillSelector.selectIndices(sixReps, { it.label }, threeMb, usesFilesApi = true, maxPhaseStills = 0).isEmpty())
        assertTrue(PhaseStillSelector.selectIndices(emptyList<FakeStill>(), { it.label }, threeMb, usesFilesApi = true, maxPhaseStills = 24).isEmpty())
    }

    @Test
    fun `Section 9_4 KinematicJsonBuilder does not let a failed attempt overwrite a counted rep sharing the same repNumber`() {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, variant = LiftVariant.CONVENTIONAL, repCount = 2)
        )
        val loc = SetLocalizer.localizeAndSegment(frames, LiftType.DEADLIFT)
        val countedReps = loc.stateMachineSnapshot.completedReps.filter { it.counted && !it.isFailedRep }
        assertEquals(2, countedReps.size)

        val rep1 = countedReps[0]
        val rep2 = countedReps[1]
        val failedAttemptSameNumber = rep2.copy(counted = false, isFailedRep = true)
        val realFault = DetectedFault(
            faultId = "DL-7",
            severity = 2,
            confidence = 0.9,
            phase = RepPhase.CONCENTRIC,
            startFrameIndex = 0,
            endFrameIndex = 10,
            startTimestampMs = rep2.phaseTimestamps.concentricStartMs,
            endTimestampMs = rep2.phaseTimestamps.midPointMs,
            measuredValue = 2.1,
            thresholdUsed = 1.5
        )
        val realNotEval = NotEvaluatedReason("DL-1", "occlusion")
        val ruleEval = SetRuleEvaluation(
            repEvaluations = listOf(
                RepRuleEvaluation(repNumber = rep1.repNumber, counted = true, isFailedRep = false, faults = emptyList(), notEvaluated = emptyList()),
                RepRuleEvaluation(repNumber = rep2.repNumber, counted = true, isFailedRep = false, faults = listOf(realFault), notEvaluated = listOf(realNotEval)),
                // Failed attempt with the SAME repNumber placed AFTER rep 2 — used to overwrite rep 2 in associateBy!
                RepRuleEvaluation(repNumber = rep2.repNumber, counted = false, isFailedRep = true, faults = emptyList(), notEvaluated = emptyList())
            ),
            setLevelFaults = emptyList(),
            bestRepNumber = rep1.repNumber
        )

        val mapping = RecordingTimeMapping(0L, 12_000L, RestCompressionTable.identity(12_000L))
        val payload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = loc.nearSide,
            scalePxPerCm = loc.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = listOf(rep1, rep2, failedAttemptSameNumber),
            ruleEvaluation = ruleEval,
            timeMapping = mapping
        )

        assertEquals(2, payload.repCount)
        assertEquals(1, payload.failedReps)
        val payloadRep2 = payload.reps.first { it.repIndex == rep2.repNumber }
        assertEquals("counted rep 2 fault must not be wiped out by failed attempt", listOf("DL-7"), payloadRep2.faultFlags.map { it.faultId })
        assertEquals(listOf("DL-1" to "occlusion"), payloadRep2.notEvaluated.map { it.faultId to it.reason })
    }
}
