package com.example.formcoach.core

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.PreviousSetComparison
import com.example.formcoach.core.gemini.PreviousSetContext
import com.example.formcoach.core.gemini.PreviousSetIssue
import com.example.formcoach.core.gemini.PreviousSetRule
import com.example.formcoach.core.gemini.RecordedSetRef
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2S-1 / S2S-2: which earlier set a set is compared with (the owner's rule of 2026-12-11), what the AI review is
 * told about it, and when its comparison sentence is kept.
 */
class PreviousSetRuleTest {

    private val zone: ZoneId = ZoneId.of("America/Los_Angeles")

    /** Epoch ms of a local time on Nov 28, 2026 in [zone]. */
    private fun at(hour: Int, minute: Int, day: Int = 28, second: Int = 0): Long =
        ZonedDateTime.of(2026, 11, day, hour, minute, second, 0, zone).toInstant().toEpochMilli()

    private fun set(
        id: Long,
        recordedAtMs: Long,
        lift: String = "DEADLIFT",
        variant: String = "CONVENTIONAL",
        load: Double? = 260.0,
        units: String = "lb",
        key: String? = "set_$id.mp4"
    ) = RecordedSetRef(id, lift, variant, load, units, recordedAtMs, key)

    private fun pick(current: RecordedSetRef, others: List<RecordedSetRef>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS) =
        PreviousSetRule.pick(current, others, thresholds, zone)

    @Test
    fun `S2S-1 the set right before it with the same lift, variation, day and load is the previous set`() {
        val first = set(80, at(20, 6))
        val second = set(81, at(20, 18))
        assertEquals(first, pick(second, listOf(first, second)))
        assertEquals(12.0, PreviousSetRule.gapMinutes(first, second), 1e-9)
        // The set itself in the list changes nothing, and the first set of the workout has none.
        assertNull(pick(first, listOf(first, second)))
        assertNull(pick(first, emptyList()))
        // Of several earlier sets the nearest one is taken.
        val earliest = set(79, at(19, 56))
        assertEquals(first, pick(second, listOf(earliest, first)))
        // The default limit is 30 minutes.
        assertEquals(30.0, ThresholdConfig.DEFAULTS.gemPreviousSetMaxGapMin, 1e-9)
    }

    @Test
    fun `S2S-1 called without them the rule uses the default limit and the device's own time zone`() {
        val local = ZoneId.systemDefault()
        fun atLocal(hour: Int, minute: Int) = ZonedDateTime.of(2026, 11, 28, hour, minute, 0, 0, local).toInstant().toEpochMilli()
        val first = set(80, atLocal(12, 0))
        assertEquals(first, PreviousSetRule.pick(set(81, atLocal(12, 12)), listOf(first)))
        // 31 minutes later: over the default limit.
        assertNull(PreviousSetRule.pick(set(81, atLocal(12, 31)), listOf(first)))
        // Ten minutes apart on either side of the local midnight: two different days there.
        val lateEvening = set(80, atLocal(23, 55))
        assertNull(PreviousSetRule.pick(set(81, atLocal(23, 55) + 10 * 60_000L), listOf(lateEvening)))
    }

    @Test
    fun `S2S-1 another lift, another variation, another day, a longer gap or a different load gives no previous set`() {
        val current = set(81, at(20, 18))
        assertNull("another lift", pick(current, listOf(set(80, at(20, 6), lift = "BACK_SQUAT", variant = "HIGH_BAR"))))
        assertNull("another variation is a different lift", pick(current, listOf(set(80, at(20, 6), variant = "SUMO"))))
        assertNull("the day before, same time of day", pick(current, listOf(set(80, at(20, 6, day = 27)))))
        assertNull("31 minutes earlier", pick(current, listOf(set(80, at(19, 47)))))
        assertNull("a different load", pick(current, listOf(set(80, at(20, 6), load = 250.0))))
        assertNull("the same number in another unit is a different load", pick(current, listOf(set(80, at(20, 6), units = "kg"))))
        // Twenty minutes apart but across midnight: not the same calendar day.
        val afterMidnight = set(82, at(0, 10, day = 29))
        assertNull(pick(afterMidnight, listOf(set(81, at(23, 50)))))
        assertFalse(PreviousSetRule.isSameDay(at(23, 50), at(0, 10, day = 29), zone))
        // The same two instants are one calendar day further west: the zone decides.
        assertTrue(PreviousSetRule.isSameDay(at(23, 50), at(0, 10, day = 29), ZoneId.of("Pacific/Honolulu")))
    }

    @Test
    fun `S2S-1 a load that was not entered is taken to be the same`() {
        val current = set(81, at(20, 18))
        assertEquals(80L, pick(current, listOf(set(80, at(20, 6), load = null)))!!.setId)
        assertEquals(80L, pick(current.copy(load = null), listOf(set(80, at(20, 6))))!!.setId)
        assertEquals(80L, pick(current.copy(load = null), listOf(set(80, at(20, 6), load = null)))!!.setId)
        // With no load entered the unit says nothing either.
        assertEquals(80L, pick(current.copy(load = null, units = "kg"), listOf(set(80, at(20, 6))))!!.setId)
        assertTrue(PreviousSetRule.isSameLoad(set(1, 0L, load = 260.0, units = "LB"), set(2, 1L, load = 260.0, units = "lb")))
    }

    @Test
    fun `S2S-1 when the set right before it fails a condition an older one is not looked for`() {
        // 260 lb, then 270 lb, then 260 lb again: the set right before the third is the 270 lb one.
        val a = set(79, at(20, 0))
        val b = set(80, at(20, 8), load = 270.0)
        val c = set(81, at(20, 16))
        assertNull(pick(c, listOf(a, b)))
        assertEquals(a, pick(c, listOf(a)))
        // The set right before it is too long ago; the one before that is not looked at either.
        val late = set(82, at(20, 50))
        assertNull(pick(late, listOf(a, set(80, at(20, 8)))))
        // A set of another variation in between is not "the set right before it": it is a different lift.
        val sumo = set(83, at(20, 10), variant = "SUMO")
        assertEquals(a, pick(c, listOf(a, sumo)))
    }

    @Test
    fun `S2S-1 a set recorded later is never the previous set`() {
        val first = set(80, at(20, 6))
        val second = set(81, at(20, 18))
        // Re-reviewing the first set after the second exists: nothing to compare with.
        assertNull(pick(first, listOf(second)))
        // With an even earlier set, that one is taken and the later one ignored.
        val earlier = set(79, at(19, 56))
        assertEquals(earlier, pick(first, listOf(second, earlier)))
    }

    @Test
    fun `S2S-1 a second copy of the same recording is never the previous set`() {
        // The Nov 29 3:06 PM close-grip bench is stored twice: same start time, same video file.
        val original = set(89, at(15, 6, day = 29), lift = "BENCH_PRESS", variant = "CLOSE_GRIP_BENCH", load = 155.0, key = "live_set_x.mp4")
        val copy = original.copy(setId = 90, load = null)
        assertNull(pick(copy, listOf(original)))
        assertNull(pick(original, listOf(copy)))
        assertTrue(PreviousSetRule.isSameRecording(original, copy))
        // A copy whose stored time differs is still the same recording when it has the same video file.
        val shiftedCopy = copy.copy(recordedAtMs = original.recordedAtMs + 1_000L)
        assertNull(pick(shiftedCopy, listOf(original)))
        // Two different recordings never share a start time by accident of missing file names.
        assertFalse(PreviousSetRule.isSameRecording(set(1, 10L, key = null), set(2, 20L, key = null)))
        assertFalse(PreviousSetRule.isSameRecording(set(1, 10L, key = ""), set(2, 20L, key = "")))
        // The set after the pair is compared with it (either row; the later id wins the tie).
        val next = set(88, at(15, 11, day = 29), lift = "BENCH_PRESS", variant = "CLOSE_GRIP_BENCH", load = null, key = "live_set_y.mp4")
        assertEquals(90L, pick(next, listOf(original, copy))!!.setId)
    }

    @Test
    fun `S2S-1 the gap limit is inclusive and comes from the threshold`() {
        val current = set(81, at(20, 30))
        assertEquals(80L, pick(current, listOf(set(80, at(20, 0))))!!.setId)
        assertNull(pick(current, listOf(set(80, at(19, 59, second = 59)))))
        val fortyFive = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("gemPreviousSetMaxGapMin" to 45.0))
        assertEquals(80L, pick(current, listOf(set(80, at(19, 50))), fortyFive)!!.setId)
        assertNull(pick(current, listOf(set(80, at(19, 50)))))
        // Listed in Settings -> Advanced -> Thresholds, in minutes.
        val descriptor = ThresholdConfig.DESCRIPTORS.single { it.key == "gemPreviousSetMaxGapMin" }
        assertEquals("Gemini & Storage", descriptor.section)
        assertEquals("min", descriptor.unit)
        assertEquals(30.0, descriptor.defaultValue, 1e-9)
    }

    private val previous = PreviousSetContext(
        setId = 80L,
        minutesBefore = 12.4,
        load = 260.0,
        loadUnitsSymbol = "lb",
        repCount = 6,
        summary = "Six solid conventional deadlifts with straight arms and a flat lower back.",
        issues = listOf(
            PreviousSetIssue("DL-7", "Hips rising before the chest", listOf(2, 3, 4)),
            PreviousSetIssue("DL-10", "Leaning back at the top", listOf(5))
        ),
        nextSetFocus = "Push the floor away so your chest and hips rise together."
    )

    private fun params(previousSet: PreviousSetContext?) = GeminiDynamicPromptParams(
        liftDisplayName = "Deadlift",
        variantDisplayName = "Conventional",
        loadValue = 260.0,
        loadUnitsSymbol = "lb",
        targetReps = 6,
        lifterHeightCm = 175.0,
        experienceLevel = "Intermediate",
        coachNotes = "",
        sentClipDurationSec = 54.5,
        wasClipCappedTo90Sec = false,
        sampledFps = 8,
        kinematicJson = """{"lift":"deadlift","rep_count":6}""",
        previousSet = previousSet
    )

    @Test
    fun `S2S-2 the request describes the previous set once, with its time, load, reps and issues by rep`() {
        val text = GeminiDynamicPromptBuilder.buildUserContextText(params(previous))
        assertEquals(1, Regex(Regex.escape(GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER)).findAll(text).count())
        assertTrue(text, text.contains("Recorded 12 min before this set | Load: 260.0 lb | Reps: 6"))
        assertTrue(
            text,
            text.contains("Issues its review reported: DL-7 \"Hips rising before the chest\" on reps 2, 3, 4; DL-10 \"Leaning back at the top\" on rep 5")
        )
        assertTrue(text.contains("Its summary: \"Six solid conventional deadlifts with straight arms and a flat lower back.\""))
        assertTrue(text.contains("Focus it gave for the next set: \"Push the floor away so your chest and hips rise together.\""))
        assertFalse(text.contains(GeminiDynamicPromptBuilder.NO_PREVIOUS_SET_LINE))
        // The section sits between the clip line and the measurements.
        assertTrue(text.indexOf("Uploaded video clip duration") < text.indexOf(GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER))
        assertTrue(text.indexOf(GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER) < text.indexOf(GeminiDynamicPromptBuilder.CALIBRATED_KINEMATICS_HEADER))

        // No load entered, no reps shown, no issues, no focus: each is said plainly.
        val sparse = GeminiDynamicPromptBuilder.previousSetSection(
            previous.copy(minutesBefore = 0.2, load = null, repCount = null, issues = emptyList(), nextSetFocus = " ")
        )
        assertTrue(sparse, sparse.contains("Recorded 1 min before this set | Load: not entered (taken to be the same as this set) | Reps: not counted"))
        assertTrue(sparse.contains("Issues its review reported: none"))
        assertFalse(sparse.contains("Focus it gave"))
        // An issue without rep numbers is listed without them.
        val noReps = GeminiDynamicPromptBuilder.previousSetSection(previous.copy(issues = listOf(PreviousSetIssue("other", "Grip slipping", emptyList()))))
        assertTrue(noReps.contains("Issues its review reported: other \"Grip slipping\"\n"))
    }

    @Test
    fun `S2S-2 without a previous set the request says so and asks for an empty comparison`() {
        val text = GeminiDynamicPromptBuilder.buildUserContextText(params(null))
        assertEquals(1, Regex(Regex.escape(GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER)).findAll(text).count())
        assertTrue(text.contains(GeminiDynamicPromptBuilder.NO_PREVIOUS_SET_LINE))
        assertTrue(GeminiDynamicPromptBuilder.NO_PREVIOUS_SET_LINE.contains("set `progress_vs_previous` to null"))
        assertFalse(text.contains("Recorded "))
        assertFalse(text.contains("Its summary"))

        // The fixed instructions (GEM-19: the same text on every request) cover both cases and no longer speak
        // of "prior debriefs".
        val fixed = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(fixed.contains("When the set context has a PREVIOUS SET section describing an earlier set"))
        assertTrue(fixed.contains("Compare with that one set only"))
        assertTrue(fixed.contains("When the PREVIOUS SET section says there is none, set `progress_vs_previous` to null"))
        assertFalse(fixed.contains("When prior debriefs are provided"))
        assertSame(fixed, GeminiContract.buildStaticCoachingPrefix())
    }

    private fun report(progress: String?) = CoachReportDto(
        summary = "Six solid deadlifts.",
        overallQuality = OverallQuality.MINOR_ISSUES,
        issues = emptyList(),
        positives = listOf("Straight arms"),
        nextSetFocus = "Stand tall at the top.",
        progressVsPrevious = progress,
        safetyFlag = false
    )

    @Test
    fun `S2S-2 a comparison is kept only when the request described a previous set`() {
        val withSentence = report("Hips rose with the chest this time.")
        assertSame(withSentence, PreviousSetComparison.keepOnlyWhenGrounded(withSentence, previous))
        // Nothing was described, so there was nothing to compare with: the sentence is dropped.
        assertNull(PreviousSetComparison.keepOnlyWhenGrounded(withSentence, null).progressVsPrevious)
        assertEquals(withSentence.copy(progressVsPrevious = null), PreviousSetComparison.keepOnlyWhenGrounded(withSentence, null))
        // Nothing to drop: the report is returned as it is.
        val without = report(null)
        assertSame(without, PreviousSetComparison.keepOnlyWhenGrounded(without, null))
        val blank = report("  ")
        assertSame(blank, PreviousSetComparison.keepOnlyWhenGrounded(blank, null))
    }

    @Test
    fun `S2S-3 the comparison sentence is read from a stored review`() {
        assertEquals(
            "Clear improvement: early hip rise dropped to a minor blip on rep 2.",
            PreviousSetComparison.sentenceOf("""{"summary":"s","progress_vs_previous":"  Clear improvement: early hip rise dropped to a minor blip on rep 2. "}""")
        )
        assertNull(PreviousSetComparison.sentenceOf("""{"summary":"s","progress_vs_previous":null}"""))
        assertNull(PreviousSetComparison.sentenceOf("""{"summary":"s","progress_vs_previous":"   "}"""))
        assertNull(PreviousSetComparison.sentenceOf("""{"summary":"s"}"""))
        assertNull(PreviousSetComparison.sentenceOf("""{"summary":"s","progress_vs_previous":7}"""))
        assertNull(PreviousSetComparison.sentenceOf("not json"))
        assertNull(PreviousSetComparison.sentenceOf("""["a list"]"""))
        assertNull(PreviousSetComparison.sentenceOf(""))
        assertNull(PreviousSetComparison.sentenceOf(null))
    }
}
