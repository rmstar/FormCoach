package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.SetCoachingReportInput
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.TrendsCoachingSummaryCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TRENDS-SUMMARY & CUE-8: Verifies per-exercise aggregated "What You Did Well" and "Focus For Next Set"
 * across multiple sets combining AI reviews and on-device pose checks.
 */
class TrendsCoachingSummaryCalculatorTest {

    private fun makeRep(
        idx: Int,
        vel: Double = 0.52,
        driftCm: Double = 2.8,
        faults: List<Pair<String, Int>> = emptyList()
    ) = TrendRepInput(
        repIndex = idx,
        counted = true,
        meanVelocityMpS = vel,
        peakVelocityMpS = vel + 0.14,
        romCm = 52.0,
        maxBarDeviationCm = driftCm,
        eccentricSec = 1.6,
        concentricSec = 0.9,
        faultIdsWithSeverities = faults
    )

    private fun makeAiIssue(
        id: String,
        title: String,
        severity: Int,
        reps: List<Int>,
        cue: String,
        source: IssueSource = IssueSource.BOTH
    ) = CoachReportIssueDto(
        id = id,
        title = title,
        severity = severity,
        source = source,
        confidence = 0.9,
        reps = reps,
        timestamps = listOf(IssueTimestampRangeDto(1.0, 2.0)),
        whatISee = "Observed $title",
        whyItMatters = "Efficiency",
        correctionCue = cue,
        drill = "Tempo drill"
    )

    @Test
    fun `empty report returns empty coaching summary`() {
        val emptyReport = LongitudinalTrendsCalculator.buildReport(
            sets = emptyList(),
            nowMs = 1_000_000L,
            liftFilter = LiftType.DEADLIFT,
            dateRange = TrendDateRange.ALL_TIME
        )
        val summary = TrendsCoachingSummaryCalculator.buildSummary(emptyReport, emptyMap())
        assertEquals(0, summary.setCount)
        assertTrue(summary.whatYouDidWell.isEmpty())
        assertTrue(summary.focusForNextSet.isEmpty())
        assertNull(summary.cleanSetFallbackCue)
    }

    @Test
    fun `multi-set variant aggregates recurring AI positives, clean mechanics, and deduped imperative focus cues`() {
        val baseTs = 1_720_000_000_000L
        val setInputs = listOf(
            TrendSetInput(
                setId = 1L, sessionId = 1L, createdAtMs = baseTs,
                liftType = LiftType.DEADLIFT, variant = LiftVariant.STRAIGHT_LEG, load = 185.0, units = LoadUnits.LB,
                reps = listOf(
                    makeRep(1, driftCm = 6.2, faults = listOf("DL-8" to 2)),
                    makeRep(2, driftCm = 6.5, faults = listOf("DL-8" to 2)),
                    makeRep(3, driftCm = 3.1)
                )
            ),
            TrendSetInput(
                setId = 2L, sessionId = 2L, createdAtMs = baseTs + 86_400_000L,
                liftType = LiftType.DEADLIFT, variant = LiftVariant.STRAIGHT_LEG, load = 185.0, units = LoadUnits.LB,
                reps = listOf(
                    makeRep(1, driftCm = 6.1, faults = listOf("DL-8" to 2)),
                    makeRep(2, driftCm = 3.0),
                    makeRep(3, driftCm = 3.2)
                )
            ),
            TrendSetInput(
                setId = 3L, sessionId = 3L, createdAtMs = baseTs + 172_800_000L,
                liftType = LiftType.DEADLIFT, variant = LiftVariant.STRAIGHT_LEG, load = 195.0, units = LoadUnits.LB,
                reps = listOf(
                    makeRep(1, driftCm = 5.8, faults = listOf("DL-8" to 2)),
                    makeRep(2, driftCm = 2.9),
                    makeRep(3, driftCm = 2.8)
                )
            )
        )
        val report = LongitudinalTrendsCalculator.buildReport(
            sets = setInputs,
            nowMs = baseTs + 200_000_000L,
            liftFilter = LiftType.DEADLIFT,
            variantFilter = LiftVariant.STRAIGHT_LEG,
            dateRange = TrendDateRange.ALL_TIME
        )
        val storedReports = mapOf(
            1L to SetCoachingReportInput(
                setId = 1L, createdAtMs = baseTs, mode = "default",
                positives = listOf(
                    "Maintained a flat, neutral lower back on every rep.",
                    "Controlled hinge tempo on the lowering phase."
                ),
                // Deliberately pass symptom-only cue to verify calculator fixes it to imperative action
                issues = listOf(
                    makeAiIssue("DL-8", "Bar drifted away from your legs", 2, listOf(1, 2), "Bar drifted away from legs"),
                    makeAiIssue("other", "Head craned up looking at the mirror", 1, listOf(2), "Keep your neck neutral and gaze ahead on the floor.", IssueSource.VISUAL)
                )
            ),
            2L to SetCoachingReportInput(
                setId = 2L, createdAtMs = baseTs + 86_400_000L, mode = "default",
                positives = listOf(
                    "Kept a flat neutral lower back throughout the set.",
                    "Solid top lockout without leaning back."
                ),
                issues = listOf(
                    makeAiIssue("DL-8", "Bar drifted away from your legs", 2, listOf(1), "Keep the bar close to your legs.")
                )
            ),
            3L to SetCoachingReportInput(
                setId = 3L, createdAtMs = baseTs + 172_800_000L, mode = "rules_only",
                positives = listOf("Finished tall at lockout."),
                issues = emptyList()
            )
        )

        val summary = TrendsCoachingSummaryCalculator.buildSummary(report, storedReports)
        assertEquals(3, summary.setCount)
        assertEquals(9, summary.totalRepCount)
        assertEquals(2, summary.aiReviewedSetCount)
        assertNull(summary.cleanSetFallbackCue)

        // Recurring AI positive clustered across both AI reviews
        assertTrue("Expected 2-3 positive highlights, got ${summary.whatYouDidWell}", summary.whatYouDidWell.size in 2..3)
        assertTrue(
            "Expected recurring neutral-back AI positive, got ${summary.whatYouDidWell}",
            summary.whatYouDidWell.first().contains("2 of 2 AI reviews")
        )

        // Focus items: DL-8 appears across all 3 sets (4 reps, NOT double-counted as 7!) and ranks #1
        assertTrue(summary.focusForNextSet.size >= 2)
        val topFocus = summary.focusForNextSet.first()
        assertEquals("DL-8", topFocus.faultId)
        assertEquals(3, topFocus.affectedSetCount)
        assertEquals(4, topFocus.affectedRepCount)
        assertEquals("In 3 of 3 sets (4 of 9 reps)", topFocus.context)
        assertFalse(FaultDisplayNames.isSymptomOnlyCue(topFocus.correctionCue, "DL-8"))
        assertTrue(topFocus.correctionCue.contains("Keep the bar close", ignoreCase = true))

        // Visual-only "other" issue preserved with its custom imperative cue
        val visualItem = summary.focusForNextSet.firstOrNull { it.faultId == "OTHER" }
        assertNotNull(visualItem)
        assertEquals("Keep your neck neutral and gaze ahead on the floor.", visualItem!!.correctionCue)
    }

    @Test
    fun `all-clean sets produce positive mechanical summary and fallback correction cue across every lift`() {
        val baseTs = 1_720_000_000_000L
        for (lift in LiftType.entries) {
            val variant = LiftVariant.entries.first { it.liftType == lift }
            val inputs = listOf(
                TrendSetInput(
                    setId = 10L, sessionId = 1L, createdAtMs = baseTs,
                    liftType = lift, variant = variant,
                    reps = listOf(makeRep(1), makeRep(2), makeRep(3))
                ),
                TrendSetInput(
                    setId = 11L, sessionId = 2L, createdAtMs = baseTs + 3_600_000L,
                    liftType = lift, variant = variant,
                    reps = listOf(makeRep(1), makeRep(2), makeRep(3))
                )
            )
            val report = LongitudinalTrendsCalculator.buildReport(
                sets = inputs, nowMs = baseTs + 7_200_000L, liftFilter = lift, variantFilter = variant
            )
            val summary = TrendsCoachingSummaryCalculator.buildSummary(report, emptyMap())
            assertTrue("Expected positives for clean $lift", summary.whatYouDidWell.isNotEmpty())
            assertTrue("Expected empty focus list for clean $lift", summary.focusForNextSet.isEmpty())
            assertNotNull("Expected fallback cue for clean $lift", summary.cleanSetFallbackCue)
        }
    }

    @Test
    fun `single-set AI review surfaces its positives and singular rep context`() {
        val baseTs = 1_720_000_000_000L
        val setInput = TrendSetInput(
            setId = 50L, sessionId = 1L, createdAtMs = baseTs,
            liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR,
            reps = listOf(
                makeRep(1, faults = listOf("SQ-1" to 2)),
                makeRep(2),
                makeRep(3)
            )
        )
        val report = LongitudinalTrendsCalculator.buildReport(
            sets = listOf(setInput), nowMs = baseTs + 10_000L,
            liftFilter = LiftType.BACK_SQUAT, variantFilter = LiftVariant.HIGH_BAR
        )
        val stored = mapOf(
            50L to SetCoachingReportInput(
                setId = 50L, createdAtMs = baseTs, mode = "default",
                positives = listOf("Kept your heels flat through every rep"),
                issues = listOf(
                    makeAiIssue("SQ-1", "Squat stopped above target depth", 2, listOf(1), "Squat stopped above target depth")
                )
            )
        )
        val summary = TrendsCoachingSummaryCalculator.buildSummary(report, stored)
        assertEquals(1, summary.setCount)
        assertTrue(summary.whatYouDidWell.any { it.contains("heels flat", ignoreCase = true) })
        assertEquals(1, summary.focusForNextSet.size)
        assertEquals("On 1 of 3 reps", summary.focusForNextSet.first().context)
        assertTrue(summary.focusForNextSet.first().correctionCue.contains("Sit deeper", ignoreCase = true))
    }

    @Test
    fun `DPT-4 squat depth is not written as a strength while the phone does not measure it`() {
        val baseTs = 1_720_000_000_000L
        fun squatSet(id: Long, hoursLater: Long) = TrendSetInput(
            setId = id, sessionId = id, createdAtMs = baseTs + hoursLater * 3_600_000L,
            liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR,
            reps = listOf(makeRep(1), makeRep(2), makeRep(3))
        )
        for (sets in listOf(listOf(squatSet(10L, 0)), listOf(squatSet(10L, 0), squatSet(11L, 1), squatSet(12L, 2)))) {
            val report = LongitudinalTrendsCalculator.buildReport(
                sets = sets, nowMs = baseTs + 7_200_000L * 2, liftFilter = LiftType.BACK_SQUAT, variantFilter = LiftVariant.HIGH_BAR
            )
            val n = sets.size
            // With the reading on the line is written, as before
            val measured = TrendsCoachingSummaryCalculator.buildSummary(report, emptyMap(), phoneMeasuresSquatDepth = true)
            assertTrue("$n set(s), reading on: ${measured.whatYouDidWell}", measured.whatYouDidWell.any { it.contains("consistent squat depth") })
            // Off: no depth line (nor heels when heels off), and the squat's other strengths (chest tall) are still there
            val notMeasured = TrendsCoachingSummaryCalculator.buildSummary(report, emptyMap(), phoneMeasuresSquatDepth = false)
            assertTrue("$n set(s), not measured: ${notMeasured.whatYouDidWell}", notMeasured.whatYouDidWell.none { it.contains("depth", ignoreCase = true) })
            assertTrue(notMeasured.whatYouDidWell.any { it.contains("chest tall", ignoreCase = true) })
            // The app's default is "not measured"
            assertEquals(notMeasured.whatYouDidWell, TrendsCoachingSummaryCalculator.buildSummary(report, emptyMap()).whatYouDidWell)
            assertEquals(measured.focusForNextSet, notMeasured.focusForNextSet)
        }
        // Another lift's strengths do not depend on the squat's switch
        val deadlifts = listOf(
            TrendSetInput(
                setId = 20L, sessionId = 20L, createdAtMs = baseTs, liftType = LiftType.DEADLIFT, variant = LiftVariant.CONVENTIONAL,
                reps = listOf(makeRep(1), makeRep(2))
            )
        )
        val deadliftReport = LongitudinalTrendsCalculator.buildReport(
            sets = deadlifts, nowMs = baseTs + 10_000L, liftFilter = LiftType.DEADLIFT, variantFilter = LiftVariant.CONVENTIONAL
        )
        assertEquals(
            TrendsCoachingSummaryCalculator.buildSummary(deadliftReport, emptyMap(), phoneMeasuresSquatDepth = true).whatYouDidWell,
            TrendsCoachingSummaryCalculator.buildSummary(deadliftReport, emptyMap(), phoneMeasuresSquatDepth = false).whatYouDidWell
        )
    }

    @Test
    fun `M_CUE4 Trends preserves directional AI DL-1 cue and uses neutral wording when unreviewed`() {
        val baseTs = 1_720_000_000_000L
        val setInput = TrendSetInput(
            setId = 60L, sessionId = 1L, createdAtMs = baseTs,
            liftType = LiftType.DEADLIFT, variant = LiftVariant.CONVENTIONAL,
            reps = listOf(makeRep(1), makeRep(2), makeRep(3, faults = listOf("DL-1" to 2)))
        )
        val report = LongitudinalTrendsCalculator.buildReport(
            sets = listOf(setInput), nowMs = baseTs + 10_000L, liftFilter = LiftType.DEADLIFT
        )
        val unreviewed = TrendsCoachingSummaryCalculator.buildSummary(report, emptyMap())
        assertEquals("Bar wasn't centered over your mid-foot", unreviewed.focusForNextSet.single().title)
        assertEquals("Center the bar over the middle of your foot.", unreviewed.focusForNextSet.single().correctionCue)

        val stored = mapOf(
            60L to SetCoachingReportInput(
                setId = 60L, createdAtMs = baseTs, mode = "default",
                positives = emptyList(),
                issues = listOf(
                    makeAiIssue(
                        "DL-1",
                        "Bar started too far back",
                        2,
                        listOf(3),
                        "Roll the bar slightly forward over your shoelaces.",
                        IssueSource.VISUAL
                    )
                )
            )
        )
        val reviewed = TrendsCoachingSummaryCalculator.buildSummary(report, stored)
        assertEquals("Bar started too far back", reviewed.focusForNextSet.single().title)
        assertEquals("Roll the bar slightly forward over your shoelaces.", reviewed.focusForNextSet.single().correctionCue)
    }
}
