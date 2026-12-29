package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.trends.E1rmMethod
import com.example.formcoach.core.trends.EffortAdviceKind
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.PersonalRpeCalibrator
import com.example.formcoach.core.trends.RpeScale
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.VbtPlainLanguage
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Effort & strength analytics: RPE scale, estimated max (reps+RPE chart and bar-speed load-velocity profile)
 * with reliability gates, personal bar-speed->RPE calibration, same-weight speed trend, and effort advice.
 */
class EffortAndStrengthEstimatorTest {

    private val t = ThresholdConfig.DEFAULTS
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val day0 = 1_800_000_000_000L - Math.floorMod(1_800_000_000_000L, 86_400_000L) + 10 * 3_600_000L
    private val dayMs = 86_400_000L

    private fun input(
        id: Long,
        at: Long,
        variant: LiftVariant,
        speeds: List<Double>,
        load: Double? = null,
        units: LoadUnits = LoadUnits.LB,
        rpe: Double? = null,
        analysisSource: SetAnalysisSource = SetAnalysisSource.MEASURED
    ) = TrendSetInput(
        setId = id,
        sessionId = 1L,
        createdAtMs = at,
        liftType = variant.liftType,
        variant = variant,
        load = load,
        units = units,
        reps = speeds.mapIndexed { i, v -> TrendRepInput(i + 1, true, i == 0, v, v * 1.4, 50.0, 2.0) },
        userRpe = rpe,
        analysisSource = analysisSource
    )

    private fun summary(
        id: Long,
        at: Long,
        variant: LiftVariant,
        speeds: List<Double>,
        load: Double? = null,
        units: LoadUnits = LoadUnits.LB,
        rpe: Double? = null,
        analysisSource: SetAnalysisSource = SetAnalysisSource.MEASURED
    ): SetVbtAndTechniqueSummary = LongitudinalTrendsCalculator.summarizeSet(
        input(id, at, variant, speeds, load, units, rpe, analysisSource),
        t
    )

    @Test
    fun `RPE scale labels and reps-left descriptions follow the RIR-based scale`() {
        assertEquals(listOf(5.0, 6.0, 7.0, 7.5, 8.0, 8.5, 9.0, 9.5, 10.0), RpeScale.PICKER_VALUES)
        assertEquals("Easy", RpeScale.chipLabel(5.0))
        assertEquals("8", RpeScale.chipLabel(8.0))
        assertEquals("8.5", RpeScale.chipLabel(8.5))
        assertEquals("Easy / warm-up", RpeScale.displayLabel(5.0))
        assertEquals("RPE 9.5", RpeScale.displayLabel(9.5))
        assertEquals("Max effort — couldn't do another rep", RpeScale.repsLeftDescription(10.0))
        assertEquals("No more reps, but could have added a little weight", RpeScale.repsLeftDescription(9.5))
        assertEquals("Could have done 1 more rep", RpeScale.repsLeftDescription(9.0))
        assertEquals("Could have done 1–2 more reps", RpeScale.repsLeftDescription(8.5))
        assertEquals("Could have done 2 more reps", RpeScale.repsLeftDescription(8.0))
        assertEquals("Could have done 2–3 more reps", RpeScale.repsLeftDescription(7.5))
        assertEquals("Could have done 3 more reps", RpeScale.repsLeftDescription(7.0))
        assertEquals("Could have done 4 or more reps", RpeScale.repsLeftDescription(6.0))
        assertEquals("Easy / warm-up set", RpeScale.repsLeftDescription(5.0))
        assertEquals(2.0, RpeScale.repsInReserve(8.0), 1e-9)
        assertEquals(0.0, RpeScale.repsInReserve(10.5), 1e-9)
        assertEquals(7.5, RpeScale.roundToHalf(7.62), 1e-9)
        // Default weight units are pounds until the lifter explicitly picks kg
        assertEquals(LoadUnits.LB, ModelAndAppSettings().defaultUnits)
        assertFalse(ModelAndAppSettings().defaultUnitsUserSelected)
    }

    @Test
    fun `reps plus RPE chart estimated max shows a range only for reliable inputs and never for deadlifts`() {
        assertEquals(100.0, StrengthEstimator.percentOf1rm(1.0)!!, 1e-9)
        assertEquals(81.1, StrengthEstimator.percentOf1rm(7.0)!!, 1e-9) // 5 reps @ RPE 8 (= 7 reps to failure)
        assertEquals(73.9, StrengthEstimator.percentOf1rm(10.0)!!, 1e-9) // 10 reps @ RPE 10
        assertEquals(64.0, StrengthEstimator.percentOf1rm(13.5)!!, 1e-9)
        assertEquals(82.4, StrengthEstimator.percentOf1rm(6.5)!!, 1e-9)
        assertEquals(81.75, StrengthEstimator.percentOf1rm(6.75)!!, 0.01) // interpolated
        assertNull(StrengthEstimator.percentOf1rm(0.5))
        assertNull(StrengthEstimator.percentOf1rm(14.0))

        val est = StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, 245.0, LoadUnits.LB, 5, 8.0, t)!!
        assertEquals(E1rmMethod.REPS_AND_RPE, est.method)
        assertEquals(245.0 / 0.811, est.pointLoad, 0.01)
        assertEquals(245.0 / 0.824 * 0.97, est.lowLoad, 0.01)
        assertEquals(245.0 / 0.799 * 1.03, est.highLoad, 0.01)
        assertTrue(est.halfWidthPct < t.vbtE1rmMaxRangeHalfWidthPct)
        assertEquals("5 reps @ RPE 8 with 245 lb", est.basis)
        assertEquals("290–315 lb", StrengthEstimator.formatRange(est))
        assertEquals("~300 lb", StrengthEstimator.formatRange(est.copy(lowLoad = 299.0, highLoad = 301.0)))
        assertEquals("102.5–110 kg", StrengthEstimator.formatRange(est.copy(lowLoad = 102.4, highLoad = 109.9, units = LoadUnits.KG)))

        // Single @ RPE 10 can't be closer to failure than failure
        val single = StrengthEstimator.fromRepsAndRpe(LiftType.BENCH_PRESS, 100.0, LoadUnits.KG, 1, 10.0, t)!!
        assertEquals(100.0, single.pointLoad, 1e-9)
        assertEquals("1 rep @ RPE 10 with 100 kg", single.basis)

        // Gates: deadlift omitted, no weight, no RPE, too easy, too many reps-to-failure, zero reps
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.DEADLIFT, 315.0, LoadUnits.LB, 3, 9.0, t))
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, null, LoadUnits.LB, 5, 8.0, t))
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, 225.0, LoadUnits.LB, 5, null, t))
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, 225.0, LoadUnits.LB, 5, 6.5, t))
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, 225.0, LoadUnits.LB, 9, 8.0, t))
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, 225.0, LoadUnits.LB, 0, 8.0, t))
        // A tighter max-width setting hides the same estimate entirely
        assertNull(StrengthEstimator.fromRepsAndRpe(LiftType.BACK_SQUAT, 245.0, LoadUnits.LB, 5, 8.0, t.withOverride("vbtE1rmMaxRangeHalfWidthPct", 2.0)))

        assertEquals(225.0, StrengthEstimator.roundLoad(223.4, LoadUnits.LB), 1e-9)
        assertEquals(102.5, StrengthEstimator.roundLoad(101.6, LoadUnits.KG), 1e-9)
        val kg = StrengthEstimator.convert(est, LoadUnits.KG)
        assertEquals(LoadUnits.KG, kg.units)
        assertEquals(est.pointLoad * 0.45359237, kg.pointLoad, 1e-6)
        assertEquals(est, StrengthEstimator.convert(est, LoadUnits.LB))
    }

    @Test
    fun `load-velocity profile estimated max needs one variation, spread loads, heavy top set and a tight range`() {
        val bench = listOf(
            summary(1, day0, LiftVariant.FLAT_BENCH, listOf(0.80, 0.78), 135.0),
            summary(2, day0 + 600_000, LiftVariant.FLAT_BENCH, listOf(0.55, 0.52), 185.0),
            summary(3, day0 + 1_200_000, LiftVariant.FLAT_BENCH, listOf(0.36, 0.33), 225.0)
        )
        val lv = StrengthEstimator.fromLoadVelocityProfile(bench, t)
        assertNotNull(lv)
        assertEquals(E1rmMethod.LOAD_VELOCITY_PROFILE, lv!!.method)
        assertTrue(lv.pointLoad in 250.0..280.0)
        assertTrue(lv.halfWidthPct <= t.vbtE1rmMaxRangeHalfWidthPct)
        assertEquals("Bar speed at 135, 185, 225 lb", lv.basis)

        // Deadlift / OHP never use load-velocity profiles; mixed variations rejected
        assertNull(StrengthEstimator.fromLoadVelocityProfile(bench.map { it.copy(liftType = LiftType.DEADLIFT) }, t))
        assertNull(StrengthEstimator.fromLoadVelocityProfile(bench.map { it.copy(liftType = LiftType.OVERHEAD_PRESS) }, t))
        assertNull(StrengthEstimator.fromLoadVelocityProfile(listOf(bench[0], bench[2].copy(variant = LiftVariant.CLOSE_GRIP_BENCH)), t))
        assertNull(StrengthEstimator.fromLoadVelocityProfile(emptyList(), t))
        // Only one set / too little load spread / non-decreasing speed / poor fit / too much extrapolation
        assertNull(StrengthEstimator.fromLoadVelocityProfile(listOf(bench[2]), t))
        assertNull(StrengthEstimator.fromLoadVelocityProfile(listOf(bench[2], bench[2].copy(setId = 9, load = 215.0, bestRepVelocityMpS = 0.40)), t))
        assertNull(StrengthEstimator.fromLoadVelocityProfile(listOf(bench[0], bench[2].copy(bestRepVelocityMpS = 0.85)), t))
        assertNull(
            StrengthEstimator.fromLoadVelocityProfile(
                listOf(bench[0], bench[1].copy(bestRepVelocityMpS = 0.30), bench[2].copy(bestRepVelocityMpS = 0.60)), t
            )
        )
        val lightOnly = listOf(
            summary(4, day0, LiftVariant.FLAT_BENCH, listOf(1.10), 95.0),
            summary(5, day0, LiftVariant.FLAT_BENCH, listOf(1.00), 125.0)
        )
        assertNull(StrengthEstimator.fromLoadVelocityProfile(lightOnly, t))
        // Estimate below the heaviest weight lifted is nonsense -> hidden
        val nonsense = listOf(
            summary(6, day0, LiftVariant.FLAT_BENCH, listOf(0.30), 135.0),
            summary(7, day0, LiftVariant.FLAT_BENCH, listOf(0.10), 225.0)
        )
        assertNull(StrengthEstimator.fromLoadVelocityProfile(nonsense, t))
        // Two-set profile whose honest range is too wide stays hidden
        assertNull(StrengthEstimator.fromLoadVelocityProfile(listOf(bench[0], bench[1]), t))
    }

    @Test
    fun `daily estimated max trend picks the tightest estimate per day and is empty for deadlifts or mixed variations`() {
        val squats = listOf(
            summary(1, day0, LiftVariant.HIGH_BAR, listOf(0.60, 0.55, 0.50, 0.45, 0.42), 245.0, rpe = 8.0),
            summary(2, day0 + 3 * dayMs, LiftVariant.HIGH_BAR, listOf(0.58, 0.52, 0.48), 285.0, rpe = 9.0),
            summary(3, day0 + 5 * dayMs, LiftVariant.HIGH_BAR, listOf(0.60, 0.55), 225.0) // no RPE -> no estimate
        )
        val trend = StrengthEstimator.dailyTrend(squats, LoadUnits.LB, t, utc)
        assertEquals(2, trend.size)
        assertEquals(StrengthEstimator.dayStartMs(day0, utc), trend[0].dayStartMs)
        assertTrue(trend[1].estimate.pointLoad > trend[0].estimate.pointLoad)
        val kgTrend = StrengthEstimator.dailyTrend(squats, LoadUnits.KG, t, utc)
        assertEquals(LoadUnits.KG, kgTrend.first().estimate.units)
        assertTrue(StrengthEstimator.dailyTrend(squats.map { it.copy(liftType = LiftType.DEADLIFT) }, LoadUnits.LB, t, utc).isEmpty())
        assertTrue(StrengthEstimator.dailyTrend(listOf(squats[0], squats[1].copy(variant = LiftVariant.SSB)), LoadUnits.LB, t, utc).isEmpty())
        assertTrue(StrengthEstimator.dailyTrend(emptyList(), LoadUnits.LB, t, utc).isEmpty())
        assertTrue(StrengthEstimator.shortDate(day0).isNotBlank())
    }

    @Test
    fun `same-weight speed trend compares the fastest rep at the same weight across days with kg-lb grouping`() {
        val sets = listOf(
            summary(1, day0, LiftVariant.HIGH_BAR, listOf(0.50, 0.52, 0.47), 225.0),
            summary(2, day0 + 600_000, LiftVariant.HIGH_BAR, listOf(0.49, 0.45), 225.0), // same day, slower -> day best = 0.52
            summary(3, day0 + 7 * dayMs, LiftVariant.HIGH_BAR, listOf(0.58, 0.55), 102.1, LoadUnits.KG), // ~225 lb
            summary(4, day0 + 7 * dayMs, LiftVariant.HIGH_BAR, listOf(0.40), 275.0), // single day -> excluded
            summary(5, day0 + 8 * dayMs, LiftVariant.HIGH_BAR, listOf(0.70), null) // no weight -> excluded
        )
        val series = StrengthEstimator.sameLoadSpeedTrend(sets, LoadUnits.LB, timeZone = utc)
        assertEquals(1, series.size)
        val s = series.first()
        assertEquals(225.0, s.load, 1e-9)
        assertEquals(2, s.points.size)
        assertEquals(0.52, s.firstVelocityMpS, 1e-9)
        assertEquals(0.58, s.latestVelocityMpS, 1e-9)
        assertEquals((0.58 - 0.52) / 0.52 * 100.0, s.changePct, 1e-6)
        assertTrue(StrengthEstimator.sameLoadSpeedTrend(listOf(sets[0], sets[2].copy(variant = LiftVariant.SSB)), LoadUnits.LB).isEmpty())
    }

    @Test
    fun `personal RPE model unlocks only with enough varied ratings and predicts a half-point RPE range from last-rep speed`() {
        val pairs = listOf(10.0 to 0.25, 9.5 to 0.29, 9.0 to 0.33, 8.5 to 0.37, 8.0 to 0.41, 7.0 to 0.49, 6.0 to 0.57)
        val rated = pairs.mapIndexed { i, (rpe, v) ->
            summary(i + 1L, day0 + i * dayMs, LiftVariant.HIGH_BAR, listOf(v + 0.1, v), 225.0, rpe = rpe)
        }
        val warmUp = summary(50, day0, LiftVariant.HIGH_BAR, listOf(0.9, 0.9), 135.0, rpe = 5.0)
        val model = PersonalRpeCalibrator.build(rated + warmUp, t)
        assertTrue(model.isReady)
        assertEquals(7, model.usableSetCount) // warm-up excluded
        assertTrue(model.slopeRpePerMpS < 0.0)
        val range = PersonalRpeCalibrator.predictRange(model, 0.41, t)!!
        assertTrue(8.0 in range)
        assertEquals("RPE ${RpeScale.chipLabel(range.start)}–${RpeScale.chipLabel(range.endInclusive)}", PersonalRpeCalibrator.formatRange(range))
        assertEquals("RPE 8", PersonalRpeCalibrator.formatRange(8.0..8.0))
        assertNull(PersonalRpeCalibrator.predictRange(model, 0.95, t)) // beyond logged speeds
        assertNull(PersonalRpeCalibrator.predictRange(model, 0.0, t))

        val notEnough = PersonalRpeCalibrator.build(rated.take(4), t)
        assertFalse(notEnough.isReady)
        assertEquals("Rate 2 more sets to unlock bar-speed RPE estimates.", notEnough.notReadyReason)
        assertEquals("Rate 1 more set to unlock bar-speed RPE estimates.", PersonalRpeCalibrator.build(rated.take(5), t).notReadyReason)
        assertNull(PersonalRpeCalibrator.predictRange(notEnough, 0.41, t))

        val sameRpe = rated.map { it.copy(userRpe = 8.0) }
        assertTrue(PersonalRpeCalibrator.build(sameRpe, t).notReadyReason!!.startsWith("Rate a wider range"))

        val backwards = rated.mapIndexed { i, s -> s.copy(userRpe = pairs[pairs.size - 1 - i].first) }
        val bad = PersonalRpeCalibrator.build(backwards, t)
        assertFalse(bad.isReady)
        assertTrue(bad.notReadyReason!!.startsWith("Your ratings and bar speeds"))

        val mixed = PersonalRpeCalibrator.build(listOf(rated[0], rated[1].copy(variant = LiftVariant.SSB)), t)
        assertFalse(mixed.isReady)

        val table = PersonalRpeCalibrator.speedTable(rated + warmUp + rated[4].copy(setId = 99, lastRepVelocityMpS = 0.43))
        assertEquals(10.0, table.first().rpe, 1e-9)
        val rpe8 = table.first { it.rpe == 8.0 }
        assertEquals(2, rpe8.setCount)
        assertEquals(0.42, rpe8.meanLastRepVelocityMpS, 1e-9)
        assertEquals(0.41, rpe8.minLastRepVelocityMpS, 1e-9)
        assertEquals(0.43, rpe8.maxLastRepVelocityMpS, 1e-9)
        assertEquals(5.0, table.last().rpe, 1e-9) // warm-ups still listed
    }

    @Test
    fun `personal RPE model and speed table keep plate-tracked and pose-tracked sets separate`() {
        val pairs = listOf(10.0 to 0.25, 9.5 to 0.29, 9.0 to 0.33, 8.5 to 0.37, 8.0 to 0.41, 7.0 to 0.49, 6.0 to 0.57)
        val poseSets = pairs.mapIndexed { i, (rpe, v) ->
            summary(i + 1L, day0 + i * dayMs, LiftVariant.HIGH_BAR, listOf(v + 0.1, v), 225.0, rpe = rpe, analysisSource = SetAnalysisSource.MEASURED)
        }
        val plateSets = pairs.mapIndexed { i, (rpe, v) ->
            summary(100L + i, day0 + (20 + i) * dayMs, LiftVariant.HIGH_BAR, listOf(v + 0.25, v + 0.15), 225.0, rpe = rpe, analysisSource = SetAnalysisSource.PLATE_TRACKED)
        }

        // 4 pose + 4 newer plate does not combine into 8 to unlock the 6-set model; picks newer plate group.
        val split = poseSets.take(4) + plateSets.take(4)
        assertEquals(SetAnalysisSource.PLATE_TRACKED, PersonalRpeCalibrator.selectCompatibleSource(split, t))
        val splitModel = PersonalRpeCalibrator.build(split, t)
        assertFalse(splitModel.isReady)
        assertEquals(4, splitModel.usableSetCount)

        // 6 plate + 3 older pose unlocks on the 6 plate sets alone and excludes pose rows from the speed table.
        val plateWarmUp = summary(200L, day0 + 30 * dayMs, LiftVariant.HIGH_BAR, listOf(0.95, 0.90), 135.0, rpe = 5.0, analysisSource = SetAnalysisSource.PLATE_TRACKED)
        val poseWarmUp = summary(201L, day0 + 5 * dayMs, LiftVariant.HIGH_BAR, listOf(0.70, 0.65), 135.0, rpe = 5.0, analysisSource = SetAnalysisSource.MEASURED)
        val plateDominant = poseSets.take(3) + plateSets.take(6) + plateWarmUp + poseWarmUp
        val plateModel = PersonalRpeCalibrator.build(plateDominant, t)
        assertTrue(plateModel.isReady)
        assertEquals(6, plateModel.usableSetCount)
        assertTrue(8.0 in PersonalRpeCalibrator.predictRange(plateModel, 0.56, t)!!)
        val plateTable = PersonalRpeCalibrator.speedTable(plateDominant, t)
        assertEquals(7, plateTable.sumOf { it.setCount })
        assertEquals(0.40, plateTable.first { it.rpe == 10.0 }.meanLastRepVelocityMpS, 1e-9)

        // 7 older pose + 2 newer plate picks the larger compatible group (ADR 22).
        assertEquals(SetAnalysisSource.MEASURED, PersonalRpeCalibrator.selectCompatibleSource(poseSets + plateSets.take(2), t))

        // Warm-up-only fallback still picks a single source and excludes the other; empty/unrated returns empty.
        val warmOnlyTable = PersonalRpeCalibrator.speedTable(listOf(poseWarmUp, plateWarmUp), t)
        assertEquals(1, warmOnlyTable.single().setCount)
        assertEquals(0.90, warmOnlyTable.single().meanLastRepVelocityMpS, 1e-9)
        assertTrue(PersonalRpeCalibrator.speedTable(emptyList(), t).isEmpty())
        assertNull(PersonalRpeCalibrator.selectCompatibleSource(emptyList(), t))

        // LongitudinalTrendsCalculator keeps report.rpeSpeedTable and report.personalRpeModel on the same single source.
        val trendInputs = pairs.take(6).mapIndexed { i, (rpe, v) ->
            input(100L + i, day0 + (20 + i) * dayMs, LiftVariant.HIGH_BAR, listOf(v + 0.25, v + 0.15), 225.0, rpe = rpe, analysisSource = SetAnalysisSource.PLATE_TRACKED)
        } + pairs.take(3).mapIndexed { i, (rpe, v) ->
            input(i + 1L, day0 + i * dayMs, LiftVariant.HIGH_BAR, listOf(v + 0.1, v), 225.0, rpe = rpe, analysisSource = SetAnalysisSource.MEASURED)
        }
        val report = LongitudinalTrendsCalculator.buildReport(
            sets = trendInputs,
            nowMs = day0 + 40 * dayMs,
            liftFilter = LiftType.BACK_SQUAT,
            variantFilter = LiftVariant.HIGH_BAR,
            dateRange = TrendDateRange.DAYS_30,
            minLoadFilter = null,
            maxLoadFilter = null,
            thresholds = t,
            timeZone = utc
        )
        assertEquals(6, report.personalRpeModel?.usableSetCount)
        assertEquals(6, report.rpeSpeedTable.sumOf { it.setCount })
        assertEquals(0.40, report.rpeSpeedTable.first { it.rpe == 10.0 }.meanLastRepVelocityMpS, 1e-9)
    }

    @Test
    fun `effort advice warns on big slowdowns, says more in the tank only when speed stayed fast, and uses lifter units`() {
        val highBar = { speeds: List<Double>, rpe: Double? -> summary(1, day0, LiftVariant.HIGH_BAR, speeds, rpe = rpe) }
        // 25% slowdown on squat (>= SQ-10 20%) -> high fatigue
        val high = VbtPlainLanguage.effortAdvice(highBar(listOf(0.60, 0.55, 0.45), null), LoadUnits.LB, t)!!
        assertEquals(EffortAdviceKind.HIGH_FATIGUE, high.kind)
        assertEquals("Noticeable slowdown (25%)", high.headline)
        // 40% -> very high
        assertEquals(
            EffortAdviceKind.VERY_HIGH_FATIGUE,
            VbtPlainLanguage.effortAdvice(highBar(listOf(0.60, 0.50, 0.36), null), LoadUnits.LB, t)!!.kind
        )
        // Fast throughout (5% slowdown, last rep 0.57 >> MVT 0.30 + 0.18) -> more in the tank, in lb by default
        val more = VbtPlainLanguage.effortAdvice(highBar(listOf(0.60, 0.58, 0.57), null), LoadUnits.LB, t)!!
        assertEquals(EffortAdviceKind.MORE_IN_THE_TANK, more.kind)
        assertEquals("If you want, add 5–10 lb next set.", more.detail)
        assertEquals("If you want, add 2.5–5 kg next set.", VbtPlainLanguage.effortAdvice(highBar(listOf(0.60, 0.58, 0.57), null), LoadUnits.KG, t)!!.detail)
        // Lifter said it was RPE 9+ -> never claim more in the tank
        assertNull(VbtPlainLanguage.effortAdvice(highBar(listOf(0.60, 0.58, 0.57), 9.0), LoadUnits.LB, t))
        // Normal working-set slowdown and single reps -> no message
        assertNull(VbtPlainLanguage.effortAdvice(highBar(listOf(0.50, 0.47, 0.44), null), LoadUnits.LB, t))
        assertNull(VbtPlainLanguage.effortAdvice(highBar(listOf(0.50), null), LoadUnits.LB, t))

        assertEquals("Low fatigue", VbtPlainLanguage.fatigueLabel(5.0, LiftType.BACK_SQUAT, t))
        assertEquals("Moderate fatigue", VbtPlainLanguage.fatigueLabel(15.0, LiftType.BACK_SQUAT, t))
        assertEquals("High fatigue", VbtPlainLanguage.fatigueLabel(25.0, LiftType.DEADLIFT, t))
        assertEquals("Very high fatigue", VbtPlainLanguage.fatigueLabel(40.0, LiftType.BENCH_PRESS, t))
        assertEquals("High fatigue", VbtPlainLanguage.fatigueLabel(21.0, LiftType.OVERHEAD_PRESS, t))
        assertEquals(0.20, t.velocityLossWarnFractionFor(LiftType.BENCH_PRESS), 1e-9)
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtE1rmMaxRangeHalfWidthPct" && it.unit == "%" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtRpeModelMinSets" && it.unit == "sets" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtAddWeightMinKg" && it.unit == "kg" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtRpeModelMaxResidualRpe" && it.unit == "RPE" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtE1rmMaxRepsToFailure" && it.unit == "reps" })
        assertEquals(9.0, t.withOverride("vbtRpeModelMinSets", 9.0).vbtRpeModelMinSets, 1e-9)
    }

    @Test
    fun `buildReport adds estimated max, same-weight speed and personal RPE analytics only for a single variation`() {
        val sets = listOf(
            input(1, day0, LiftVariant.HIGH_BAR, listOf(0.60, 0.55, 0.50, 0.45, 0.42), 245.0, rpe = 8.0),
            input(2, day0 + 7 * dayMs, LiftVariant.HIGH_BAR, listOf(0.62, 0.57, 0.52), 245.0, rpe = 7.5),
            input(3, day0 + 8 * dayMs, LiftVariant.SSB, listOf(0.45, 0.42), 225.0, rpe = 8.0)
        )
        val nowMs = day0 + 9 * dayMs
        val highBar = LongitudinalTrendsCalculator.buildReport(
            sets = sets, nowMs = nowMs, liftFilter = LiftType.BACK_SQUAT, dateRange = TrendDateRange.ALL_TIME,
            filterUnits = LoadUnits.LB, variantFilter = LiftVariant.HIGH_BAR
        )
        assertEquals(2, highBar.e1rmTrend.size)
        assertEquals(1, highBar.sameLoadSpeedTrend.size)
        assertEquals(2, highBar.rpeSpeedTable.size)
        assertNotNull(highBar.personalRpeModel)
        assertFalse(highBar.personalRpeModel!!.isReady)
        assertEquals(2, highBar.personalRpeModel!!.usableSetCount)

        // Mixed variations (no variation picked) -> no strength/effort analytics at all
        val mixed = LongitudinalTrendsCalculator.buildReport(sets = sets, nowMs = nowMs, liftFilter = LiftType.BACK_SQUAT)
        assertTrue(mixed.e1rmTrend.isEmpty())
        assertTrue(mixed.sameLoadSpeedTrend.isEmpty())
        assertTrue(mixed.rpeSpeedTable.isEmpty())
        assertNull(mixed.personalRpeModel)

        // Summaries carry the lifter's rating
        assertEquals(8.0, LongitudinalTrendsCalculator.summarizeSet(sets[0], t).userRpe!!, 1e-9)
        assertEquals(8.0, LongitudinalTrendsCalculator.summarizeSet(sets[0].copy(reps = emptyList()), t).userRpe!!, 1e-9)
    }
}
