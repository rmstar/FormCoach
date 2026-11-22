package com.example.formcoach.core

import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GEM-4 (owner-approved 2026-11-21): a complete AI review is not thrown away because a text field ran a little
 * long. Eight real reviews (sets 20, 24, 34, 40, 41 twice, 42) were rejected for exactly that; the lengths used
 * here are the ones those reviews had. Structure, ranges and the safety rule stay strict.
 */
class GeminiReportLengthTest {

    private val json = Json { encodeDefaults = true }
    private val mapping = RecordingTimeMapping(actualSyncTrimStartMs = 0L, storedClipDurationMs = 60_000L)

    private fun prose(length: Int): String {
        val text = "Hips and chest rose together and the bar stayed close on every rep. ".repeat(40).take(length)
        return if (text.endsWith(" ")) text.dropLast(1) + "." else text
    }

    private fun issue(
        title: String = "Shoulders ahead of the bar",
        severity: Int = 2,
        confidence: Double = 0.85,
        reps: List<Int> = listOf(1, 2),
        timestamps: List<IssueTimestampRangeDto> = listOf(IssueTimestampRangeDto(15.5, 17.5)),
        cue: String = "Drop your hips slightly so shoulders sit over the bar."
    ) = CoachReportIssueDto(
        id = "DL-2",
        title = title,
        severity = severity,
        source = IssueSource.BOTH,
        confidence = confidence,
        reps = reps,
        timestamps = timestamps,
        whatISee = "Your shoulders sat a bit too far in front of the bar at setup.",
        whyItMatters = "Starting pitched forward pulls the weight toward your toes.",
        correctionCue = cue,
        drill = "Paused setup checks before lifting the plates"
    )

    private fun report(
        summary: String = "Seven solid conventional deadlifts with a flat back.",
        issues: List<CoachReportIssueDto> = listOf(issue()),
        positives: List<String> = listOf("Straight arms off the floor.", "Tight bar path."),
        nextSetFocus: String = "Drop your hips a touch in setup.",
        progressVsPrevious: String? = null,
        disagreement: String? = null,
        cameraFeedback: String? = null,
        safetyFlag: Boolean = false,
        safetyReason: String? = null,
        repCountNote: String? = null
    ) = CoachReportDto(
        summary = summary,
        overallQuality = OverallQuality.MINOR_ISSUES,
        issues = issues,
        positives = positives,
        nextSetFocus = nextSetFocus,
        progressVsPrevious = progressVsPrevious,
        disagreementWithMeasurements = disagreement,
        cameraFeedback = cameraFeedback,
        safetyFlag = safetyFlag,
        safetyReason = safetyReason,
        observedRepCount = 7,
        repCountNote = repCountNote
    )

    private fun validate(dto: CoachReportDto) =
        GeminiContract.validateAndParseReport(json.encodeToString(CoachReportDto.serializer(), dto), mapping)

    @Test
    fun `text that ran a little long is accepted unchanged`() {
        // Field lengths of the real rejected reviews: progress 242 (set 41), positive 102 (set 24),
        // camera 252 (set 20), disagreement 259 (set 34); rep-count note 250 for the same rule.
        val dto = report(
            progressVsPrevious = prose(242),
            positives = listOf(prose(102), "Tight bar path."),
            cameraFeedback = prose(252),
            disagreement = prose(259),
            repCountNote = prose(250)
        )
        val result = validate(dto)
        assertTrue("errors: ${result.errors}", result.isValid)
        val parsed = result.report!!
        assertEquals(dto.progressVsPrevious, parsed.progressVsPrevious)
        assertEquals(dto.positives, parsed.positives)
        assertEquals(dto.cameraFeedback, parsed.cameraFeedback)
        assertEquals(dto.disagreementWithMeasurements, parsed.disagreementWithMeasurements)
        assertEquals(dto.repCountNote, parsed.repCountNote)
        assertEquals(1, result.validatedIssues.size)
        // Each overrun is noted for the developer view; none is an error.
        assertEquals(5, result.lengthNotes.size)
        assertTrue(result.lengthNotes.any { it.startsWith("progress_vs_previous is 242 characters") })
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun `runaway text is cut at a word boundary instead of rejecting the review`() {
        val result = validate(report(progressVsPrevious = prose(900), summary = prose(700)))
        assertTrue("errors: ${result.errors}", result.isValid)
        val progress = result.report!!.progressVsPrevious!!
        assertTrue("progress length ${progress.length}", progress.length <= 400)
        assertTrue(progress.endsWith("…"))
        // Cut between words: what precedes the ellipsis is a whole word of the original text.
        assertTrue(prose(900).startsWith(progress.dropLast(1)))
        assertTrue(prose(900)[progress.length - 1] == ' ' || prose(900)[progress.length - 1] == '.')
        assertTrue(result.report!!.summary.length <= 480)
    }

    @Test
    fun `a cue over twelve words is kept and more than three issues or positives keep the first three`() {
        val longCue = "Drop your hips slightly so that both of your shoulder blades sit over the bar."
        val result = validate(
            report(
                issues = listOf(issue(cue = longCue), issue(title = "Second"), issue(title = "Third"), issue(title = "Fourth")),
                positives = listOf("One.", "Two.", "Three.", "Four.")
            )
        )
        assertTrue("errors: ${result.errors}", result.isValid)
        assertEquals(listOf("Shoulders ahead of the bar", "Second", "Third"), result.report!!.issues.map { it.title })
        assertEquals(longCue, result.report!!.issues.first().correctionCue)
        assertEquals(3, result.validatedIssues.size)
        assertEquals(listOf("One.", "Two.", "Three."), result.report!!.positives)
    }

    @Test
    fun `structure ranges and the safety rule are still rejected`() {
        assertFalse(validate(report(issues = listOf(issue(severity = 4)))).isValid)
        assertFalse(validate(report(issues = listOf(issue(confidence = 1.5)))).isValid)
        assertFalse(validate(report(issues = listOf(issue(reps = emptyList())))).isValid)
        assertFalse(validate(report(issues = listOf(issue(reps = listOf(0))))).isValid)
        assertFalse(validate(report(issues = listOf(issue(timestamps = emptyList())))).isValid)
        assertFalse(validate(report(issues = listOf(issue(title = " ")))).isValid)
        assertFalse(validate(report(issues = listOf(issue(cue = "")))).isValid)
        assertFalse(validate(report(summary = "  ")).isValid)
        assertFalse(validate(report(nextSetFocus = "")).isValid)
        assertFalse(validate(report(safetyFlag = true, safetyReason = null)).isValid)
        assertFalse(GeminiContract.validateAndParseReport("""{"summary":"Only a summary"}""", mapping).isValid)
        assertFalse(GeminiContract.validateAndParseReport("{not json", mapping).isValid)
    }

    @Test
    fun `the instructions sent to the model state the length of every text field`() {
        val prefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(prefix.contains("LENGTH RULE"))
        for (field in listOf(
            "`progress_vs_previous` <= 200",
            "`camera_feedback` <= 160",
            "`disagreement_with_measurements` <= 240",
            "`positives` item <= 100",
            "`next_set_focus` <= 200",
            "`rep_count_note` <= 200",
            "`title` <= 60",
            "`what_i_see` <= 240",
            "`why_it_matters` <= 240"
        )) {
            assertTrue("missing: $field", prefix.contains(field))
        }
    }
}
