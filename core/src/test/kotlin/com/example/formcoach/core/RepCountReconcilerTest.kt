package com.example.formcoach.core

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.AiRepCountFeedback
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.RepCountReconciler
import com.example.formcoach.core.gemini.RepCountReconciliationOutcome
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REP-AI-1..3, GEM-4, GEM-9: Unit tests for AI rep-count contract fields, schema validation,
 * configurable plausibility cap, and RepCountReconciler policy decisions.
 */
class RepCountReconcilerTest {

    private val json = Json { encodeDefaults = true }
    private val mapping = RecordingTimeMapping(
        actualSyncTrimStartMs = 0L,
        storedClipDurationMs = 30_000L,
        restCompressionTable = RestCompressionTable.identity(30_000L)
    )

    private fun fakeRep(num: Int, meanVel: Double = 0.55): SegmentedRep {
        val base = (num - 1) * 3000L + 500L
        return SegmentedRep(
            repNumber = num,
            phaseTimestamps = PhaseTimestamps(
                repStartMs = base,
                concentricStartMs = base + 200L,
                midPointMs = base + 900L,
                lockoutMs = base + 1500L,
                eccentricStartMs = base + 1700L,
                repEndMs = base + 2500L
            ),
            frames = emptyList(),
            setupFrames = emptyList(),
            romCm = 48.0,
            peakConcentricVelocityMpS = meanVel + 0.18,
            meanConcentricVelocityMpS = meanVel,
            eccentricDurationSec = 1.0,
            concentricDurationSec = 0.9,
            bottomDwellSec = 0.1,
            counted = true,
            isFailedRep = false
        )
    }

    private fun sampleReport(
        observedRepCount: Int? = null,
        falseRepIndices: List<Int> = emptyList(),
        repCountNote: String? = null,
        issues: List<CoachReportIssueDto> = emptyList()
    ): CoachReportDto = CoachReportDto(
        summary = "Solid set with consistent hip hinge and lockout.",
        overallQuality = if (issues.isEmpty()) OverallQuality.CLEAN else OverallQuality.MINOR_ISSUES,
        issues = issues,
        positives = listOf("Consistent bar path", "Controlled lowering"),
        nextSetFocus = "Keep lats tight off the floor on your next set.",
        safetyFlag = false,
        observedRepCount = observedRepCount,
        falseRepIndices = falseRepIndices,
        repCountNote = repCountNote
    )

    @Test
    fun `threshold config exposes gemAiRepCountMaxPlausibleReps in map and descriptors`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(50.0, defaults.gemAiRepCountMaxPlausibleReps, 1e-6)
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "gemAiRepCountMaxPlausibleReps" })
        val modified = ThresholdConfig.fromMap(defaults.toMap() + ("gemAiRepCountMaxPlausibleReps" to 30.0))
        assertEquals(30.0, modified.gemAiRepCountMaxPlausibleReps, 1e-6)
    }

    @Test
    fun `gemini contract schema and prompt include rep count verification fields and rules`() {
        val schema = GeminiContract.buildResponseSchemaJsonObject()
        val ordering = schema["propertyOrdering"]!!.jsonArray.map { it.jsonPrimitive.content }
        val props = schema["properties"]!!.jsonObject
        assertTrue("observed_rep_count" in ordering)
        assertTrue("false_rep_indices" in ordering)
        assertTrue("rep_count_note" in ordering)
        assertTrue(props.containsKey("observed_rep_count"))
        assertTrue(props.containsKey("false_rep_indices"))
        assertTrue(props.containsKey("rep_count_note"))

        val prefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(prefix.contains("REP COUNT VERIFICATION RULE"))
        assertTrue(prefix.contains("observed_rep_count"))
        assertTrue(prefix.contains("false_rep_indices"))
    }

    @Test
    fun `gemini contract validates rep count fields and stays backward compatible when omitted`() {
        val validJson = json.encodeToString(
            CoachReportDto.serializer(),
            sampleReport(
                observedRepCount = 8,
                falseRepIndices = listOf(9),
                repCountNote = "Rep 9 was standing up without the bar."
            )
        )
        val valid = GeminiContract.validateAndParseReport(validJson, mapping)
        assertTrue(valid.errors.joinToString(), valid.isValid)
        assertEquals(8, valid.report?.observedRepCount)
        assertEquals(listOf(9), valid.report?.falseRepIndices)

        val legacyJson = """
            {
              "summary": "Clean set.",
              "overall_quality": "clean",
              "issues": [],
              "positives": ["Good bracing"],
              "next_set_focus": "Keep chest tall.",
              "safety_flag": false
            }
        """.trimIndent()
        val legacy = GeminiContract.validateAndParseReport(legacyJson, mapping)
        assertTrue(legacy.errors.joinToString(), legacy.isValid)
        assertNull(legacy.report?.observedRepCount)
        assertTrue(legacy.report?.falseRepIndices.orEmpty().isEmpty())

        val badNegative = json.encodeToString(CoachReportDto.serializer(), sampleReport(observedRepCount = -1))
        assertFalse(GeminiContract.validateAndParseReport(badNegative, mapping).isValid)

        val badZeroIndex = json.encodeToString(CoachReportDto.serializer(), sampleReport(falseRepIndices = listOf(0)))
        assertFalse(GeminiContract.validateAndParseReport(badZeroIndex, mapping).isValid)

        // GEM-4 (2026-11-21): a note that runs long is kept, and cut only when far past its length.
        val longNote = json.encodeToString(
            CoachReportDto.serializer(),
            sampleReport(repCountNote = "x".repeat(201))
        )
        val longNoteResult = GeminiContract.validateAndParseReport(longNote, mapping)
        assertTrue(longNoteResult.isValid)
        assertEquals(201, longNoteResult.report?.repCountNote?.length)
        val runawayNote = json.encodeToString(
            CoachReportDto.serializer(),
            sampleReport(repCountNote = "x".repeat(900))
        )
        assertEquals(400, GeminiContract.validateAndParseReport(runawayNote, mapping).report?.repCountNote?.length)
    }

    @Test
    fun `reconciler drops flagged trailing phantom rep and keeps remaining measured reps`() {
        val reps = (1..9).map { fakeRep(it, meanVel = if (it == 9) 0.15 else 0.55) }
        val result = RepCountReconciler.reconcile(
            segmentedReps = reps,
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(
                observedRepCount = 8,
                falseRepIndices = listOf(9),
                repCountNote = "Rep 9 was standing up empty-handed after setting the bar down."
            )
        )
        assertEquals(RepCountReconciliationOutcome.DROPPED_FALSE_REPS, result.outcome)
        assertTrue(result.wasAdjusted)
        assertEquals(8, result.finalRepCount)
        assertEquals(0, result.countOnlyReps)
        assertEquals((1..8).toList(), result.keptMeasuredReps.map { it.repNumber })
        assertEquals(listOf(9), result.droppedOriginalIndices)
        assertTrue(result.keptMeasuredReps.all { it.meanConcentricVelocityMpS > 0.50 })
        assertEquals("Rep 9 was standing up empty-handed after setting the bar down.", result.note)
    }

    @Test
    fun `reconciler drops leading false rep, renumbers remaining reps, and remaps issue rep indices`() {
        val reps = (1..4).map { fakeRep(it) }
        val result = RepCountReconciler.reconcile(
            segmentedReps = reps,
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(
                observedRepCount = 3,
                falseRepIndices = listOf(1),
                repCountNote = null
            )
        )
        assertEquals(RepCountReconciliationOutcome.DROPPED_FALSE_REPS, result.outcome)
        assertEquals(3, result.finalRepCount)
        assertEquals(listOf(1, 2, 3), result.keptMeasuredReps.map { it.repNumber })
        assertEquals(mapOf(2 to 1, 3 to 2, 4 to 3), result.repIndexRemap)
        assertNotNull(result.note)
        assertTrue(result.note!!.contains("Rep 1"))

        val issue = CoachReportIssueDto(
            id = "DL-8",
            title = "Bar drifted forward",
            severity = 2,
            source = IssueSource.MEASURED,
            confidence = 0.85,
            reps = listOf(2, 4),
            timestamps = listOf(IssueTimestampRangeDto(3.0, 4.5)),
            whatISee = "Bar moved forward off the shins.",
            whyItMatters = "Increases lower back lever arm.",
            correctionCue = "Sweep the bar against your shins.",
            drill = "Paused deadlifts off floor."
        )
        val remapped = RepCountReconciler.remapIssueReps(listOf(issue), result)
        assertEquals(listOf(1, 3), remapped.single().reps)
    }

    // fakeRep(n) covers recording time (n - 1) * 3000 + 500 .. + 2500 ms.
    private fun aiMore(phoneReps: Int, aiCount: Int, aiTimes: List<Pair<Long, Long>>, note: String? = null) =
        RepCountReconciler.reconcile(
            segmentedReps = (1..phoneReps).map { fakeRep(it) },
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = aiCount, falseRepIndices = emptyList(), repCountNote = note),
            aiRepTimesRawMs = aiTimes
        )

    @Test
    fun `REP-AI-2 the AI's higher count replaces the phone's reps only when it places reps outside the stretch they cover`() {
        // The phone saw 2 reps (0.5-6.0 s); the AI saw 8 and puts six of them after that stretch: the phone
        // missed part of the set, so the set becomes the AI's count.
        val missedPart = aiMore(
            phoneReps = 2,
            aiCount = 8,
            aiTimes = (0 until 8).map { 500L + it * 3000L to 3000L + it * 3000L },
            note = "Camera missed 6 reps behind the plates."
        )
        assertEquals(RepCountReconciliationOutcome.CONVERTED_TO_COUNT_ONLY, missedPart.outcome)
        assertTrue(missedPart.wasAdjusted)
        assertTrue(missedPart.keptMeasuredReps.isEmpty())
        assertEquals(8, missedPart.countOnlyReps)
        assertEquals(8, missedPart.finalRepCount)
        assertEquals("Camera missed 6 reps behind the plates.", missedPart.note)

        // 2026-11-22 1:18 PM bench: the phone found 3 reps late in the set, the AI 7 with four before them.
        val lateReps = RepCountReconciler.reconcile(
            segmentedReps = (5..7).map { fakeRep(it) }, // 12.5-21.0 s
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 7, falseRepIndices = emptyList(), repCountNote = null),
            aiRepTimesRawMs = (0 until 7).map { 500L + it * 3000L to 3000L + it * 3000L }
        )
        assertEquals(RepCountReconciliationOutcome.CONVERTED_TO_COUNT_ONLY, lateReps.outcome)
        assertEquals(7, lateReps.countOnlyReps)
    }

    @Test
    fun `REP-AI-2 an AI count of zero removes measured reps only when it names them as false`() {
        // 2026-11-20 6:41 PM close-grip bench: eight measured reps, the AI said 0 and named none.
        val keptEight = RepCountReconciler.reconcile(
            segmentedReps = (1..8).map { fakeRep(it) },
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 0, falseRepIndices = emptyList(), repCountNote = "No reps visible.")
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, keptEight.outcome)
        assertEquals(8, keptEight.keptMeasuredReps.count { it.counted })
        assertEquals(8, keptEight.finalRepCount)
        assertEquals(0, keptEight.countOnlyReps)

        // Naming only some of them does not make the count zero either: nothing is removed.
        val namedOne = RepCountReconciler.reconcile(
            segmentedReps = (1..3).map { fakeRep(it) },
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 0, falseRepIndices = listOf(2), repCountNote = null)
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, namedOne.outcome)
        assertEquals(3, namedOne.finalRepCount)

        // Naming every measured rep as false clears the set.
        val namedAll = RepCountReconciler.reconcile(
            segmentedReps = (1..2).map { fakeRep(it) },
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 0, falseRepIndices = listOf(1, 2), repCountNote = "Walking around, no lift.")
        )
        assertEquals(RepCountReconciliationOutcome.CLEARED_TO_ZERO, namedAll.outcome)
        assertTrue(namedAll.keptMeasuredReps.none { it.counted })
        assertEquals(0, namedAll.finalRepCount)

        // The phone only had a count (it lost the lifter): the AI's zero stands.
        val countOnly = RepCountReconciler.reconcile(
            segmentedReps = emptyList(),
            existingCountOnlyReps = 5,
            feedback = AiRepCountFeedback(observedRepCount = 0, falseRepIndices = emptyList(), repCountNote = null)
        )
        assertEquals(RepCountReconciliationOutcome.CLEARED_TO_ZERO, countOnly.outcome)
        assertEquals(0, countOnly.countOnlyReps)
        // The phone found nothing and the AI saw nothing: nothing changes.
        val nothing = RepCountReconciler.reconcile(
            segmentedReps = emptyList(),
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 0, falseRepIndices = emptyList(), repCountNote = null)
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, nothing.outcome)
        assertEquals(0, nothing.finalRepCount)
    }

    @Test
    fun `REP-AI-2 the phone's measured reps are kept when the AI just counts one more`() {
        // 2026-11-22 1:07 PM bench: six measured reps (0.5-18.0 s); the AI counted seven, its seventh being
        // the re-rack right at the end. One rep outside the stretch is not enough to discard six measured reps.
        val reRackCounted = aiMore(
            phoneReps = 6,
            aiCount = 7,
            aiTimes = (0 until 6).map { 500L + it * 3000L to 3000L + it * 3000L } + (18_200L to 20_500L)
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, reRackCounted.outcome)
        assertFalse(reRackCounted.wasAdjusted)
        assertEquals(6, reRackCounted.keptMeasuredReps.count { it.counted })
        assertEquals(0, reRackCounted.countOnlyReps)
        assertEquals(6, reRackCounted.finalRepCount)

        // The extra rep overlapping the phone's last rep is not outside at all.
        assertEquals(
            RepCountReconciliationOutcome.UNCHANGED,
            aiMore(6, 7, (0 until 6).map { 500L + it * 3000L to 3000L + it * 3000L } + (17_500L to 20_500L)).outcome
        )
        // With no rep times from the AI nothing shows that the phone missed part of the set.
        val noTimes = aiMore(phoneReps = 2, aiCount = 8, aiTimes = emptyList())
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, noTimes.outcome)
        assertEquals(2, noTimes.finalRepCount)
        // The number of reps outside that it takes is a named setting.
        assertEquals(2.0, ThresholdConfig.DEFAULTS.gemAiMinRepsOutsidePhoneSpan, 1e-9)
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "gemAiMinRepsOutsidePhoneSpan" })
    }

    @Test
    fun `reconciler preserves measured reps speeds and bar path when AI under-counts without false indices`() {
        val reps = (1..10).map { fakeRep(it) }
        val result = RepCountReconciler.reconcile(
            segmentedReps = reps,
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(
                observedRepCount = 8,
                falseRepIndices = emptyList(),
                repCountNote = null
            )
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, result.outcome)
        assertEquals(10, result.keptMeasuredReps.size)
        assertEquals(0, result.countOnlyReps)
        assertEquals(10, result.finalRepCount)
    }

    @Test
    fun `reconciler updates existing count-only sets and clears zero-rep sets`() {
        val updated = RepCountReconciler.reconcile(
            segmentedReps = emptyList(),
            existingCountOnlyReps = 3,
            feedback = AiRepCountFeedback(observedRepCount = 8, falseRepIndices = emptyList(), repCountNote = null)
        )
        assertEquals(RepCountReconciliationOutcome.UPDATED_COUNT_ONLY, updated.outcome)
        assertEquals(8, updated.countOnlyReps)
        assertNotNull(updated.note)

        val unchangedCountOnly = RepCountReconciler.reconcile(
            segmentedReps = emptyList(),
            existingCountOnlyReps = 8,
            feedback = AiRepCountFeedback(observedRepCount = 8, falseRepIndices = emptyList(), repCountNote = null)
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, unchangedCountOnly.outcome)

        val cleared = RepCountReconciler.reconcile(
            segmentedReps = listOf(fakeRep(1)),
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 0, falseRepIndices = listOf(1), repCountNote = null)
        )
        assertEquals(RepCountReconciliationOutcome.CLEARED_TO_ZERO, cleared.outcome)
        assertEquals(0, cleared.finalRepCount)
        assertTrue(cleared.keptMeasuredReps.isEmpty())
        assertEquals(0, cleared.countOnlyReps)
    }

    @Test
    fun `reconciler ignores implausible counts and stays idempotent after segmentation improves`() {
        val reps = (1..8).map { fakeRep(it) }
        val implausible = RepCountReconciler.reconcile(
            segmentedReps = reps,
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 999, falseRepIndices = emptyList(), repCountNote = null),
            thresholds = ThresholdConfig.DEFAULTS
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, implausible.outcome)
        assertEquals(8, implausible.keptMeasuredReps.size)

        // Future segmentation already removed the leading false rep (now 8 measured reps == observed 8):
        // reconciler must NOT drop rep 1 a second time!
        val alreadyFixed = RepCountReconciler.reconcile(
            segmentedReps = reps,
            existingCountOnlyReps = 0,
            feedback = AiRepCountFeedback(observedRepCount = 8, falseRepIndices = listOf(1), repCountNote = "Walk-out")
        )
        assertEquals(RepCountReconciliationOutcome.UNCHANGED, alreadyFixed.outcome)
        assertEquals(8, alreadyFixed.keptMeasuredReps.size)
    }

    @Test
    fun `extractFeedbackFromRawJson parses valid reports and ignores legacy or malformed json`() {
        val raw = json.encodeToString(
            CoachReportDto.serializer(),
            sampleReport(observedRepCount = 7, falseRepIndices = listOf(8), repCountNote = "  Stand-up removed  ")
        )
        val extracted = RepCountReconciler.extractFeedbackFromRawJson(raw)
        assertNotNull(extracted)
        assertEquals(7, extracted!!.observedRepCount)
        assertEquals(listOf(8), extracted.falseRepIndices)
        assertEquals("Stand-up removed", extracted.repCountNote)

        val noRepFields = json.encodeToString(CoachReportDto.serializer(), sampleReport())
        assertNull(RepCountReconciler.extractFeedbackFromRawJson(noRepFields))
        assertNull(RepCountReconciler.extractFeedbackFromRawJson("not json"))
        assertNull(RepCountReconciler.extractFeedbackFromRawJson(null))
    }

    @Test
    fun `SEG-2 a video re-scan is adopted only when an independent rep count confirms it`() {
        // Real case: the re-scan measured 10 "reps" on a 7-rep set whose count-only estimate was 7.
        assertFalse(RepCountReconciler.isRecoveredRepCountCorroborated(10, aiObservedRepCount = null, countOnlyRepCount = 7))
        // Real case: the re-scan measured 10 and the AI video review also saw 10.
        assertTrue(RepCountReconciler.isRecoveredRepCountCorroborated(10, aiObservedRepCount = 10, countOnlyRepCount = null))
        // Either independent count is enough.
        assertTrue(RepCountReconciler.isRecoveredRepCountCorroborated(7, aiObservedRepCount = 8, countOnlyRepCount = 7))
        // Nothing to check against, or nothing measured: never adopted.
        assertFalse(RepCountReconciler.isRecoveredRepCountCorroborated(8, aiObservedRepCount = null, countOnlyRepCount = null))
        assertFalse(RepCountReconciler.isRecoveredRepCountCorroborated(0, aiObservedRepCount = 0, countOnlyRepCount = 0))
        assertFalse(RepCountReconciler.isRecoveredRepCountCorroborated(8, aiObservedRepCount = 0, countOnlyRepCount = 3))
    }
}
