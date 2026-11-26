package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.LifterBoxDto
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.gemini.SetTrustCheck
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FB-1, FB-3 (owner-approved 2026-11-22): the AI review also says which lift was performed, when each rep
 * happened and where the lifter is; and one rule decides, for every lift, whether the on-device analysis stands.
 */
class GeminiFallbackContractTest {

    private val json = Json { encodeDefaults = true }
    // The stored clip starts 2 s into the recording.
    private val mapping = RecordingTimeMapping(actualSyncTrimStartMs = 2_000L, storedClipDurationMs = 60_000L)

    private fun report(
        observed: Int? = 3,
        detectedLift: String? = "DEADLIFT",
        repTimes: List<IssueTimestampRangeDto> = listOf(
            IssueTimestampRangeDto(5.0, 8.5), IssueTimestampRangeDto(11.0, 14.5), IssueTimestampRangeDto(17.0, 20.5)
        ),
        box: LifterBoxDto? = LifterBoxDto(0.30, 0.10, 0.70, 0.95)
    ) = CoachReportDto(
        summary = "Three clean deadlifts.",
        overallQuality = OverallQuality.CLEAN,
        issues = emptyList(),
        positives = listOf("Flat back."),
        nextSetFocus = "Same again.",
        safetyFlag = false,
        observedRepCount = observed,
        detectedLift = detectedLift,
        repTimes = repTimes,
        lifterBox = box
    )

    private fun validate(dto: CoachReportDto) =
        GeminiContract.validateAndParseReport(json.encodeToString(CoachReportDto.serializer(), dto), mapping)

    @Test
    fun `lift rep times and lifter box are read and rep times are in raw recording time`() {
        val result = validate(report())
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(LiftType.DEADLIFT, result.detectedLift)
        assertEquals(listOf(7_000L to 10_500L, 13_000L to 16_500L, 19_000L to 22_500L), result.repTimes.map { it.rawStartMs to it.rawEndMs })
        assertEquals(LifterBoxDto(0.30, 0.10, 0.70, 0.95), result.lifterBox)
    }

    @Test
    fun `a review without the new answers is still valid`() {
        val legacy = """{"summary":"Clean set.","overall_quality":"clean","issues":[],"positives":["Good bracing"],"next_set_focus":"Keep chest tall.","safety_flag":false}"""
        val result = GeminiContract.validateAndParseReport(legacy, mapping)
        assertTrue(result.isValid)
        assertNull(result.detectedLift)
        assertTrue(result.repTimes.isEmpty())
        assertNull(result.lifterBox)
    }

    @Test
    fun `unusable extra answers are dropped without rejecting the review`() {
        // "other", or a lift the app does not know, is no lift.
        assertNull(validate(report(detectedLift = "OTHER")).detectedLift)
        assertNull(validate(report(detectedLift = "kettlebell swing")).detectedLift)
        assertEquals(LiftType.BACK_SQUAT, validate(report(detectedLift = "back squat")).detectedLift)

        // Rep times that do not add up to the count are not shown at all (FB-3), while usableRepTimes
        // retains valid non-backwards ranges as optional plate-tracker anchor hints (PLT-10).
        val twoTimesForThreeReps = validate(report(repTimes = listOf(IssueTimestampRangeDto(5.0, 8.5), IssueTimestampRangeDto(11.0, 14.5))))
        assertTrue(twoTimesForThreeReps.isValid)
        assertTrue(twoTimesForThreeReps.repTimes.isEmpty())
        assertEquals(2, twoTimesForThreeReps.usableRepTimes.size)
        assertEquals(listOf(7_000L to 10_500L, 13_000L to 16_500L), twoTimesForThreeReps.usableRepTimes.map { it.rawStartMs to it.rawEndMs })
        // A backwards entry is dropped, which leaves too few.
        val backwards = validate(report(repTimes = listOf(IssueTimestampRangeDto(5.0, 8.5), IssueTimestampRangeDto(14.5, 11.0), IssueTimestampRangeDto(17.0, 20.5))))
        assertTrue(backwards.isValid)
        assertTrue(backwards.repTimes.isEmpty())
        // No count, no list.
        assertTrue(validate(report(observed = null)).repTimes.isEmpty())
        // Out of order entries are sorted.
        val unordered = validate(report(repTimes = listOf(IssueTimestampRangeDto(17.0, 20.5), IssueTimestampRangeDto(5.0, 8.5), IssueTimestampRangeDto(11.0, 14.5))))
        assertEquals(listOf(7_000L, 13_000L, 19_000L), unordered.repTimes.map { it.rawStartMs })

        // A box outside the picture, or with no area, is no box.
        val badBox = validate(report(box = LifterBoxDto(0.7, 0.1, 0.3, 0.9)))
        assertTrue(badBox.isValid)
        assertNull(badBox.lifterBox)
        assertNull(validate(report(box = LifterBoxDto(-0.1, 0.1, 0.5, 1.2))).lifterBox)
    }

    @Test
    fun `the request asks for the new answers`() {
        val schema = GeminiContract.buildResponseSchemaJsonObject()
        val ordering = schema["propertyOrdering"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals("summary", ordering.first())
        assertTrue(ordering.containsAll(listOf("detected_lift", "rep_times", "lifter_box")))
        val props = schema["properties"]!!.jsonObject
        val lifts = props["detected_lift"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(LiftType.entries.map { it.name } + "OTHER", lifts)
        assertTrue(props.containsKey("rep_times") && props.containsKey("lifter_box"))
        val prefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(prefix.contains("LIFT, REP TIMES AND LIFTER RULE"))
        assertTrue(prefix.contains("even when the set context names a different lift"))
    }

    private fun trust(
        selected: LiftType = LiftType.BACK_SQUAT,
        measured: Int = 8,
        kept: Int = measured,
        lost: Boolean = false,
        seen: Boolean = true,
        reviewed: Boolean = true,
        aiCount: Int? = 8,
        aiLift: LiftType? = LiftType.BACK_SQUAT
    ) = SetTrustCheck.evaluate(selected, measured, kept, lost, seen, reviewed, aiCount, aiLift)

    @Test
    fun `one rule for every lift decides whether the on-device analysis stands`() {
        for (lift in LiftType.entries) {
            val ok = trust(selected = lift, aiLift = lift)
            assertEquals(SetAnalysisSource.MEASURED, ok.source)
            assertEquals(SetAnalysisReason.NONE, ok.reason)
            // No AI review at all: a set that was measured stands.
            assertTrue(trust(selected = lift, reviewed = false, aiCount = null, aiLift = null).measuredOnDevice)
            // The AI counted 7 but the phone's 6 measured reps were kept (today's 1:07 PM bench): measured.
            assertTrue(trust(selected = lift, measured = 6, kept = 6, aiCount = 7, aiLift = lift).measuredOnDevice)
            // The AI named a false rep and it was dropped: still measured.
            assertTrue(trust(selected = lift, measured = 2, kept = 1, aiCount = 1, aiLift = lift).measuredOnDevice)

            // Another person in the picture: nothing found on the phone, the AI saw 8 (7:46 PM box squat).
            val wrongPerson = trust(selected = lift, measured = 0, aiCount = 8, aiLift = lift)
            assertEquals(SetAnalysisSource.AI_ESTIMATE, wrongPerson.source)
            assertEquals(SetAnalysisReason.NO_REPS_FOUND, wrongPerson.reason)
            // The same set before its AI review has run.
            val pending = trust(selected = lift, measured = 0, reviewed = false, aiCount = null, aiLift = null)
            assertEquals(SetAnalysisSource.NOT_ANALYZED, pending.source)
            assertEquals(SetAnalysisReason.NO_REPS_FOUND, pending.reason)

            // Lifter lost behind the plates (6:31 PM close-grip bench: 3 counted, 8 done).
            val lostSet = trust(selected = lift, measured = 0, lost = true, aiCount = 8, aiLift = lift)
            assertEquals(SetAnalysisSource.AI_ESTIMATE, lostSet.source)
            assertEquals(SetAnalysisReason.LIFTER_LOST, lostSet.reason)

            // The phone missed part of the set, so the AI's count replaced its 3 reps (today's 1:18 PM bench).
            val replaced = trust(selected = lift, measured = 3, kept = 0, aiCount = 7, aiLift = lift)
            assertEquals(SetAnalysisSource.AI_ESTIMATE, replaced.source)
            assertEquals(SetAnalysisReason.AI_COUNT_DIFFERS, replaced.reason)
        }
        // Filmed as a squat, the AI saw a deadlift (6:41 PM): not settled here, the set is re-run as a deadlift.
        val wrongLift = trust(selected = LiftType.BACK_SQUAT, measured = 6, aiCount = 7, aiLift = LiftType.DEADLIFT)
        assertEquals(SetAnalysisReason.DIFFERENT_LIFT, wrongLift.reason)
        assertEquals(SetAnalysisSource.NOT_ANALYZED, wrongLift.source)
        // An empty recording with nobody in it is not a failed analysis.
        assertTrue(trust(measured = 0, seen = false, reviewed = false, aiCount = null, aiLift = null).measuredOnDevice)
        // The AI saying "other" (null here) never overrides the lift.
        assertTrue(trust(aiLift = null).measuredOnDevice)
    }
}
