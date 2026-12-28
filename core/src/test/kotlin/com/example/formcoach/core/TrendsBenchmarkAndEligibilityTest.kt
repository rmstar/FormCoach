package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.trends.BenchmarkKind
import com.example.formcoach.core.trends.BenchmarkPoint
import com.example.formcoach.core.trends.E1rmMethod
import com.example.formcoach.core.trends.LoadBucket
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.SetCoachingReportInput
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.TrendsBenchmarkSelector
import com.example.formcoach.core.trends.TrendsLeadKind
import com.example.formcoach.core.trends.TrendsLeadSelector
import com.example.formcoach.core.trends.VbtPlainLanguage
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_UX2 (`TRENDS-SUMMARY`, `PLT-4`, `FB-7`, `VAR-3`, ADR 22):
 * Verifies variant-isolated Trends eligibility, unit-independent canonical load bucketing,
 * internal measurement-source separation, unchecked-fault denominators, single-rep null loss,
 * separate e1RM method series, contextual unlock guidance, stable benchmark selection (with
 * group-before-day reduction, tie-break by recency, pin override, effort-independent isFirst,
 * and neutral copy), date ranges, chart aggregation, and cue-first lead selection.
 */
class TrendsBenchmarkAndEligibilityTest {

    private val t = ThresholdConfig.DEFAULTS
    private val utc = TimeZone.getTimeZone("UTC")
    private val dayMs = 86_400_000L
    private val day0 = 1_795_000_000_000L

    private fun makeSet(
        id: Long,
        dayOffset: Int,
        hourOffset: Int = 10,
        sessionId: Long = id, // simulates OfflinePosePass inserting one SessionEntity per set
        variant: LiftVariant = LiftVariant.CONVENTIONAL,
        speeds: List<Double> = listOf(0.58, 0.56, 0.54, 0.52, 0.50),
        load: Double? = 315.0,
        units: LoadUnits = LoadUnits.LB,
        rpe: Double? = 8.0,
        source: SetAnalysisSource = SetAnalysisSource.PLATE_TRACKED,
        aiSuggestedVariant: String? = null,
        variantValid: Boolean = true,
        countOnlyReps: Int = 0,
        isTempo: Boolean = false,
        faultsOnLastRep: List<Pair<String, Int>> = emptyList(),
        notEvaluated: Set<String> = emptySet()
    ) = TrendSetInput(
        setId = id,
        sessionId = sessionId,
        createdAtMs = day0 + dayOffset * dayMs + hourOffset * 3_600_000L,
        liftType = variant.liftType,
        variant = variant,
        load = load,
        units = units,
        reps = speeds.mapIndexed { idx, v ->
            TrendRepInput(
                repIndex = idx + 1,
                counted = true,
                meanVelocityMpS = v,
                peakVelocityMpS = v + 0.15,
                romCm = 52.0,
                maxBarDeviationCm = 2.5,
                faultIdsWithSeverities = if (idx == speeds.lastIndex) faultsOnLastRep else emptyList(),
                notEvaluatedFaultIds = notEvaluated
            )
        },
        userRpe = rpe,
        analysisSource = source,
        countOnlyReps = countOnlyReps,
        aiSuggestedVariant = aiSuggestedVariant,
        variantValid = variantValid,
        isTempo = isTempo
    )

    @Test
    fun excludesDisputedUnparseableAndCountOnlySetsAndAvoidsPhantomSingleRepLoss() {
        val valid = makeSet(1, 0, speeds = listOf(0.60, 0.55, 0.51))
        val single = makeSet(2, 3, speeds = listOf(0.45))
        val disputed = makeSet(3, 4, variant = LiftVariant.HIGH_BAR, aiSuggestedVariant = "BOX_BARBELL")
        val invalid = makeSet(4, 5, variantValid = false)
        val aiEst = makeSet(5, 6, speeds = emptyList(), source = SetAnalysisSource.AI_ESTIMATE, countOnlyReps = 5)
        val notAnalyzed = makeSet(6, 7, speeds = listOf(0.90, 0.80), source = SetAnalysisSource.NOT_ANALYZED, countOnlyReps = 4)
        val allSkipped = makeSet(7, 8, speeds = listOf(0.55, 0.50), notEvaluated = setOf("ALL"))

        val singleSummary = LongitudinalTrendsCalculator.summarizeSet(single, t)
        assertNull(singleSummary.velocityLossPctOrNull)
        assertNull(VbtPlainLanguage.effortAdvice(singleSummary, LoadUnits.LB, t))

        val aiSummary = LongitudinalTrendsCalculator.summarizeSet(aiEst, t)
        assertFalse(aiSummary.isMeasuredSpeed)
        assertEquals(0, aiSummary.countedRepCount)
        assertEquals(5, aiSummary.countOnlyReps)
        assertNull(aiSummary.velocityLossPctOrNull)
        assertTrue(VbtPlainLanguage.slowdownVsFastestSentence(aiSummary).contains("not measured"))

        val naSummary = LongitudinalTrendsCalculator.summarizeSet(notAnalyzed, t)
        assertFalse(naSummary.isMeasuredSpeed)
        assertEquals(0, naSummary.countedRepCount)

        val skippedSummary = LongitudinalTrendsCalculator.summarizeSet(allSkipped, t)
        assertEquals(0, skippedSummary.cleanRepCount)
        assertFalse(skippedSummary.hasEvaluatedChecks)

        val report = LongitudinalTrendsCalculator.buildReport(
            sets = listOf(valid, single, disputed, invalid, aiEst, notAnalyzed),
            nowMs = day0 + 10 * dayMs,
            liftFilter = LiftType.DEADLIFT,
            variantFilter = LiftVariant.CONVENTIONAL,
            dateRange = TrendDateRange.DAYS_30,
            timeZone = utc
        )
        assertEquals(listOf(1L, 2L), report.chronologicalSets.map { it.setId })
        assertEquals(1, report.pendingConfirmationSetCount) // invalid deadlift counted; disputed squat is different lift

        val parsed = LongitudinalTrendsCalculator.parseNotEvaluatedFaultIds("""["SQ-1:depth_not_measured",{"faultId":"dl-7"},{"id":"OP-1"}]""")
        assertEquals(setOf("SQ-1", "DL-7", "OP-1"), parsed)
        assertEquals(emptySet<String>(), LongitudinalTrendsCalculator.parseNotEvaluatedFaultIds(""))

        // Tempo set suppresses rest advice
        val tempoSummary = LongitudinalTrendsCalculator.summarizeSet(makeSet(8, 9, speeds = listOf(0.60, 0.30), isTempo = true), t)
        assertNull(VbtPlainLanguage.effortAdvice(tempoSummary, LoadUnits.LB, t))
    }

    @Test
    fun canonicalLoadBucketingIsInvariantAcrossUnitSwitchesAndSeparatesMeasurementSources() {
        // 315 lb vs 317 lb stay grouped identically (distinct here under 0.5 kg step) in BOTH lb and kg.
        val k315 = LoadBucket.key(315.0, LoadUnits.LB, 0.5)
        val k317 = LoadBucket.key(317.0, LoadUnits.LB, 0.5)
        assertNotEquals(k315, k317)
        assertEquals(LoadBucket.key(225.0, LoadUnits.LB, 0.5), LoadBucket.key(102.1, LoadUnits.KG, 0.5))
        assertEquals("315 lb", LoadBucket.formatLoad(315.0, LoadUnits.LB))
        assertEquals("142.5 kg", LoadBucket.formatLoad(142.5, LoadUnits.KG))

        val summaries = listOf(
            // 4 different loads (> old maxSeries=3 cap!)
            makeSet(1, 0, load = 225.0), makeSet(2, 7, load = 225.0),
            makeSet(3, 0, load = 275.0), makeSet(4, 7, load = 275.0),
            makeSet(5, 0, load = 315.0), makeSet(6, 7, load = 315.0),
            makeSet(7, 0, load = 317.0), makeSet(8, 7, load = 317.0),
            // Different measurement source at 315 lb -> must NOT mix into PLATE_TRACKED series
            makeSet(9, 14, load = 315.0, source = SetAnalysisSource.MEASURED)
        ).map { LongitudinalTrendsCalculator.summarizeSet(it, t) }

        val lbSeries = StrengthEstimator.sameLoadSpeedTrend(summaries, LoadUnits.LB, timeZone = utc, thresholds = t)
        val kgSeries = StrengthEstimator.sameLoadSpeedTrend(summaries, LoadUnits.KG, timeZone = utc, thresholds = t)
        assertEquals(4, lbSeries.size)
        assertEquals(lbSeries.map { it.canonicalBucketKey }, kgSeries.map { it.canonicalBucketKey })
        assertEquals(lbSeries.map { it.points.map { p -> p.setId } }, kgSeries.map { it.points.map { p -> p.setId } })

        val s315 = lbSeries.single { it.canonicalBucketKey == k315 }
        assertEquals(SetAnalysisSource.PLATE_TRACKED, s315.analysisSource)
        assertEquals(listOf(5L, 6L), s315.points.map { it.setId }) // MEASURED set 9 excluded from plate series
    }

    @Test
    fun e1rmKeepsMethodsSeparateAndProvidesContextualUnlockGuidance() {
        // Day 0: only REPS_AND_RPE. Day 3: L-V profile (2 loads, no RPE). Must stay two separate series!
        val sets = listOf(
            makeSet(1, 0, variant = LiftVariant.HIGH_BAR, speeds = listOf(0.50, 0.45, 0.40, 0.36, 0.33), load = 250.0, rpe = 8.0),
            makeSet(2, 3, hourOffset = 10, variant = LiftVariant.HIGH_BAR, speeds = listOf(0.80, 0.78), load = 180.0, rpe = null),
            makeSet(3, 3, hourOffset = 11, variant = LiftVariant.HIGH_BAR, speeds = listOf(0.45, 0.43), load = 270.0, rpe = null)
        ).map { LongitudinalTrendsCalculator.summarizeSet(it, t) }

        val byMethod = StrengthEstimator.dailyTrendByMethod(sets, LoadUnits.LB, t, utc)
        assertEquals(1, byMethod[E1rmMethod.REPS_AND_RPE]?.size)
        assertEquals(1, byMethod[E1rmMethod.LOAD_VELOCITY_PROFILE]?.size)
        assertTrue(StrengthEstimator.dailyTrend(sets, LoadUnits.LB, t, utc).all { it.estimate.method == E1rmMethod.REPS_AND_RPE })
        assertTrue(StrengthEstimator.dailyTrend(sets, LoadUnits.LB, t, utc, E1rmMethod.LOAD_VELOCITY_PROFILE).all { it.estimate.method == E1rmMethod.LOAD_VELOCITY_PROFILE })

        assertNotNull(StrengthEstimator.unlockGuidance(LiftType.DEADLIFT, null, t))
        assertNotNull(StrengthEstimator.unlockGuidance(LiftType.BACK_SQUAT, null, t))
        assertEquals("Add weight", StrengthEstimator.unlockGuidance(LiftType.BACK_SQUAT, sets[0].copy(load = null), t)?.actionLabel)
        assertEquals("Add reps left", StrengthEstimator.unlockGuidance(LiftType.BACK_SQUAT, sets[0].copy(userRpe = null), t)?.actionLabel)
        assertNotNull(StrengthEstimator.unlockGuidance(LiftType.BACK_SQUAT, sets[0].copy(userRpe = 5.0), t))
        assertNotNull(StrengthEstimator.unlockGuidance(LiftType.BACK_SQUAT, sets[0].copy(isMeasuredSpeed = false), t))
        assertNull(StrengthEstimator.unlockGuidance(LiftType.BACK_SQUAT, sets[0], t))
    }

    @Test
    fun benchmarkSelectorGroupsBeforeDayReductionBreaksTiesByRecencyHonorsPinAndKeepsNeutralCopy() {
        // 4 days of 5-rep @ RPE 8 (with earlier warm-up & earlier 3-rep @ 275 on same day in different sessionId!),
        // then Day 28 triple @ 335 lb (RPE 9) -> must NOT wipe out the 5-rep benchmark!
        val raw = listOf(
            makeSet(10, 0, hourOffset = 9, sessionId = 100, speeds = listOf(0.80, 0.78, 0.76), load = 225.0, rpe = 5.0), // warm-up excluded
            makeSet(11, 0, hourOffset = 10, sessionId = 101, speeds = listOf(0.70, 0.68, 0.66), load = 275.0, rpe = 6.0), // earlier triple
            makeSet(12, 0, hourOffset = 11, sessionId = 102, load = 295.0, rpe = 8.0), // 5-rep work set
            makeSet(13, 0, hourOffset = 12, sessionId = 103, load = 295.0, rpe = 8.0), // second same-day 5-rep (earliest=12 kept)
            makeSet(14, 7, hourOffset = 10, sessionId = 104, load = 305.0, rpe = 8.0),
            makeSet(15, 14, hourOffset = 10, sessionId = 105, load = 315.0, rpe = 8.0),
            makeSet(16, 21, hourOffset = 10, sessionId = 106, load = 305.0, rpe = 8.0),
            // Earlier triple at 335 lb @ RPE 7 on day 14 so day 28 is NOT "first recorded" (effort-independent!)
            makeSet(17, 14, hourOffset = 11, sessionId = 107, speeds = listOf(0.50, 0.48, 0.46), load = 335.0, rpe = 7.0),
            makeSet(18, 28, hourOffset = 10, sessionId = 108, speeds = listOf(0.42, 0.40, 0.38), load = 335.0, rpe = 9.0)
        )
        val summaries = raw.map { LongitudinalTrendsCalculator.summarizeSet(it, t) }

        val sel = TrendsBenchmarkSelector.select(summaries, summaries, LoadUnits.LB, pinnedKey = null, thresholds = t, timeZone = utc)
        assertNotNull(sel.active)
        assertEquals(BenchmarkKind.WEIGHT_FOR_REPS, sel.active!!.kind)
        assertEquals(listOf(12L, 14L, 15L, 16L), sel.active!!.points.map { it.setId })
        assertTrue(sel.active!!.subtitle.contains("2 RIR (RPE 8)"))
        assertFalse(sel.latestSet!!.matchesActiveBenchmark)
        assertEquals(18L, sel.latestSet!!.set.setId)
        assertFalse(sel.latestSet!!.isFirstRecorded) // day 14 already had 335 lb × 3 at RPE 7!

        // Without set 17, set 18 IS first recorded at 335 lb × 3
        val without17 = summaries.filterNot { it.setId == 17L }
        val selFirst = TrendsBenchmarkSelector.select(without17, without17, LoadUnits.LB, thresholds = t, timeZone = utc)
        assertTrue(selFirst.latestSet!!.isFirstRecorded)
        assertFalse(selFirst.latestSet!!.detailLine!!.contains("at this effort", ignoreCase = true))

        // Neutral wording on lighter matching day (set 16 = 305 vs set 15 = 315)
        val upTo16 = summaries.filter { it.setId <= 16L }
        val sel16 = TrendsBenchmarkSelector.select(upTo16, upTo16, LoadUnits.LB, thresholds = t, timeZone = utc)
        assertTrue(sel16.latestSet!!.matchesActiveBenchmark)
        assertTrue(sel16.latestSet!!.detailLine!!.contains("10 lb below"))
        assertFalse(sel16.latestSet!!.detailLine!!.contains("diagnosis", ignoreCase = true))
        assertFalse(sel16.latestSet!!.detailLine!!.contains("deload", ignoreCase = true))

        // Pinning a different benchmark overrides default selection
        val alt = sel.allCandidates.first { it.key != sel.active!!.key }
        val pinnedSel = TrendsBenchmarkSelector.select(summaries, summaries, LoadUnits.LB, pinnedKey = alt.key, thresholds = t, timeZone = utc)
        assertEquals(alt.key, pinnedSel.active!!.key)
        assertTrue(pinnedSel.active!!.isPinned)

        // Tie-break by recency, NOT biggest gain: 2 days of triples (+40 lb older) vs 2 days of fives (+5 lb newer)
        val tieRaw = listOf(
            makeSet(1, 0, speeds = listOf(0.5, 0.5, 0.5), load = 200.0, rpe = 8.0),
            makeSet(2, 7, speeds = listOf(0.5, 0.5, 0.5), load = 240.0, rpe = 8.0),
            makeSet(3, 14, load = 200.0, rpe = 8.0),
            makeSet(4, 21, load = 205.0, rpe = 8.0)
        ).map { LongitudinalTrendsCalculator.summarizeSet(it, t) }
        val tieSel = TrendsBenchmarkSelector.select(tieRaw, tieRaw, LoadUnits.LB, thresholds = t, timeZone = utc)
        assertEquals("wfr:r5:rpe8.0", tieSel.active!!.key)

        // Performed-only variants & default entry priority
        val performed = TrendsBenchmarkSelector.performedVariants(
            listOf(
                makeSet(1, 0, variant = LiftVariant.CONVENTIONAL),
                makeSet(2, 5, variant = LiftVariant.HIGH_BAR, aiSuggestedVariant = "SSB"), // disputed -> excluded
                makeSet(3, 10, variant = LiftVariant.SUMO)
            )
        )
        assertEquals(listOf(LiftVariant.SUMO, LiftVariant.CONVENTIONAL), performed.map { it.variant })
        assertEquals(LiftVariant.HIGH_BAR, TrendsBenchmarkSelector.defaultVariant(LiftVariant.HIGH_BAR, "SUMO", performed))
        assertEquals(LiftVariant.CONVENTIONAL, TrendsBenchmarkSelector.defaultVariant(null, "CONVENTIONAL", performed))
        assertEquals(LiftVariant.SUMO, TrendsBenchmarkSelector.defaultVariant(null, "PUSH_PRESS", performed))
        assertNull(TrendsBenchmarkSelector.defaultVariant(null, null, emptyList()))

        // Weekly/monthly aggregation preserves every underlying setId
        val manyPts = (0 until 60).map { d ->
            BenchmarkPoint(d.toLong() + 1, day0 + d * 7 * dayMs, day0 + d * 7 * dayMs, 300.0 + d, loadDisplay = "300 lb", reps = 5, rpe = 8.0)
        }
        val agg = TrendsBenchmarkSelector.aggregateForChart(manyPts, maxPoints = 18, timeZone = utc)
        assertTrue(agg.size <= 18)
        assertEquals((1L..60L).toSet(), agg.flatMap { it.bucketSetIds }.toSet())
    }

    @Test
    fun leadSelectorUsesCheckedSetDenominatorAndYieldsToChartWithoutStrongEvidence() {
        val s1 = LongitudinalTrendsCalculator.summarizeSet(makeSet(1, 0, faultsOnLastRep = listOf("DL-7" to 2)), t)
        val s2 = LongitudinalTrendsCalculator.summarizeSet(makeSet(2, 3, notEvaluated = setOf("DL-7")), t) // unchecked!
        val s3 = LongitudinalTrendsCalculator.summarizeSet(makeSet(3, 6, faultsOnLastRep = listOf("DL-7" to 2)), t)
        val s4 = LongitudinalTrendsCalculator.summarizeSet(makeSet(4, 9), t) // checked & clean
        val s5 = LongitudinalTrendsCalculator.summarizeSet(makeSet(5, 12, faultsOnLastRep = listOf("DL-13" to 2)), t) // fatigue-only ignored

        val lead = TrendsLeadSelector.select(listOf(s1, s2, s3, s4, s5))
        assertEquals(TrendsLeadKind.STRONG_CUE, lead.kind)
        assertEquals("DL-7", lead.cue!!.faultId)
        assertEquals(2, lead.cue!!.affectedSetCount)
        assertEquals(4, lead.cue!!.checkedSetCount) // s2 excluded because DL-7 was not evaluated
        assertEquals(3L, lead.cue!!.targetSetId)
        assertEquals(5, lead.cue!!.targetRepIndex)

        // Single mild hit across 3 checked sets -> CHART_LEAD
        val mild = LongitudinalTrendsCalculator.summarizeSet(makeSet(6, 0, faultsOnLastRep = listOf("DL-8" to 1)), t)
        val cleanA = LongitudinalTrendsCalculator.summarizeSet(makeSet(7, 3), t)
        val cleanB = LongitudinalTrendsCalculator.summarizeSet(makeSet(8, 6), t)
        assertEquals(TrendsLeadKind.CHART_LEAD, TrendsLeadSelector.select(listOf(mild, cleanA, cleanB)).kind)

        // Single set with AI issue severity >= 2 -> STRONG_CUE
        val aiReport = mapOf(
            7L to SetCoachingReportInput(
                setId = 7L, createdAtMs = day0, mode = "deep",
                issues = listOf(
                    CoachReportIssueDto(
                        id = "DL-8",
                        title = "Bar drift",
                        severity = 2,
                        source = com.example.formcoach.core.gemini.IssueSource.VISUAL,
                        confidence = 0.85,
                        reps = listOf(4),
                        timestamps = emptyList(),
                        whatISee = "Drifted forward",
                        whyItMatters = "Moves weight off mid-foot.",
                        correctionCue = "Keep the bar close to your legs.",
                        drill = "Paused pulls"
                    )
                )
            )
        )
        val singleLead = TrendsLeadSelector.select(listOf(cleanA), aiReport)
        assertEquals(TrendsLeadKind.STRONG_CUE, singleLead.kind)
        assertEquals(4, singleLead.cue!!.targetRepIndex)

        // Date range & new thresholds round-trip
        assertEquals(listOf("30D", "90D", "6M", "1Y", "All"), TrendDateRange.entries.map { it.label })
        assertEquals(TrendDateRange.DAYS_90, TrendDateRange.parseOrDefault("DAYS_7"))
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtLoadBucketStepKg" && it.unit == "kg" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtMaxUnbucketedChartPoints" && it.unit == "pts" })
        assertEquals(1.0, t.withOverride("vbtLoadBucketStepKg", 1.0).vbtLoadBucketStepKg, 1e-9)
    }
}
