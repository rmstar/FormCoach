package com.example.formcoach.core.trends

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/**
 * RIR-based RPE scale used by the one-tap "How hard was that set?" picker
 * (Zourdos et al. 2016, JSCR 30(1); Helms et al. 2016, Strength Cond J 38(4)).
 * RPE 10 = no reps left; each point below 10 is one more rep in reserve.
 */
object RpeScale {
    /** 5.0 is stored for "Easy / warm-up" (excluded from calibration and estimated max). */
    const val WARM_UP_RPE: Double = 5.0
    const val MAX_RPE: Double = 10.0

    val PICKER_VALUES: List<Double> = listOf(WARM_UP_RPE, 6.0, 7.0, 7.5, 8.0, 8.5, 9.0, 9.5, MAX_RPE)

    fun chipLabel(rpe: Double): String = when {
        rpe <= WARM_UP_RPE -> "Easy"
        abs(rpe - round(rpe)) < 1e-6 -> "${round(rpe).toInt()}"
        else -> String.format(Locale.US, "%.1f", rpe)
    }

    fun displayLabel(rpe: Double): String =
        if (rpe <= WARM_UP_RPE) "Easy / warm-up" else "RPE ${chipLabel(rpe)}"

    fun repsLeftDescription(rpe: Double): String = when {
        rpe >= 10.0 -> "Max effort — couldn't do another rep"
        rpe >= 9.5 -> "No more reps, but could have added a little weight"
        rpe >= 9.0 -> "Could have done 1 more rep"
        rpe >= 8.5 -> "Could have done 1–2 more reps"
        rpe >= 8.0 -> "Could have done 2 more reps"
        rpe >= 7.5 -> "Could have done 2–3 more reps"
        rpe >= 7.0 -> "Could have done 3 more reps"
        rpe >= 6.0 -> "Could have done 4 or more reps"
        else -> "Easy / warm-up set"
    }

    fun repsInReserve(rpe: Double): Double = (MAX_RPE - rpe).coerceAtLeast(0.0)

    fun roundToHalf(x: Double): Double = round(x * 2.0) / 2.0
}

enum class E1rmMethod { REPS_AND_RPE, LOAD_VELOCITY_PROFILE }

@Serializable
data class E1rmEstimate(
    val lowLoad: Double,
    val pointLoad: Double,
    val highLoad: Double,
    val units: LoadUnits,
    val method: E1rmMethod,
    val basis: String
) {
    val halfWidthPct: Double
        get() = if (pointLoad > 0.0) (highLoad - lowLoad) / 2.0 / pointLoad * 100.0 else Double.MAX_VALUE
}

@Serializable
data class E1rmDayPoint(
    val dayStartMs: Long,
    val estimate: E1rmEstimate
)

@Serializable
data class SameLoadSpeedPoint(
    val createdAtMs: Long,
    val bestRepVelocityMpS: Double,
    val setId: Long = 0L,
    val meanSetVelocityMpS: Double = bestRepVelocityMpS,
    val repCount: Int = 0
)

@Serializable
data class SameLoadSpeedSeries(
    val load: Double,
    val units: LoadUnits,
    val points: List<SameLoadSpeedPoint>,
    /** M_UX2 (ADR 22): canonical kg bucket key (independent of display unit). */
    val canonicalBucketKey: Long = 0L,
    /** Internal compatibility key — never expose as a user-facing sensor label or toggle. */
    val analysisSource: SetAnalysisSource = SetAnalysisSource.MEASURED
) {
    val firstVelocityMpS: Double get() = points.firstOrNull()?.bestRepVelocityMpS ?: 0.0
    val latestVelocityMpS: Double get() = points.lastOrNull()?.bestRepVelocityMpS ?: 0.0
    val changePct: Double
        get() = if (firstVelocityMpS > 0.01) (latestVelocityMpS - firstVelocityMpS) / firstVelocityMpS * 100.0 else 0.0
}

/** M_UX2: contextual, neutral explanation when an estimated 1RM range cannot be shown yet. */
data class E1rmUnlockGuidance(
    val title: String,
    val detail: String,
    val actionLabel: String? = null
)

@Serializable
data class RpeSpeedRow(
    val rpe: Double,
    val setCount: Int,
    val meanLastRepVelocityMpS: Double,
    val meanSetVelocityMpS: Double,
    val minLastRepVelocityMpS: Double,
    val maxLastRepVelocityMpS: Double
)

@Serializable
data class PersonalRpeModel(
    val usableSetCount: Int,
    val requiredSetCount: Int,
    val rpeSpan: Double,
    val isReady: Boolean,
    val notReadyReason: String? = null,
    val intercept: Double = 0.0,
    val slopeRpePerMpS: Double = 0.0,
    val residualStdErrRpe: Double = 0.0,
    val rSquared: Double = 0.0,
    val minVelocityMpS: Double = 0.0,
    val maxVelocityMpS: Double = 0.0
)

/** Least-squares line y = intercept + slope * x. */
internal data class LinearFit(val intercept: Double, val slope: Double, val rSquared: Double, val residualStdErr: Double)

internal fun linearFit(points: List<Pair<Double, Double>>): LinearFit? {
    if (points.size < 2) return null
    val n = points.size.toDouble()
    val mx = points.sumOf { it.first } / n
    val my = points.sumOf { it.second } / n
    val sxx = points.sumOf { (it.first - mx) * (it.first - mx) }
    if (sxx < 1e-12) return null
    val sxy = points.sumOf { (it.first - mx) * (it.second - my) }
    val slope = sxy / sxx
    val intercept = my - slope * mx
    val ssTot = points.sumOf { (it.second - my) * (it.second - my) }
    val ssRes = points.sumOf { val e = it.second - (intercept + slope * it.first); e * e }
    val r2 = if (ssTot < 1e-12) 1.0 else (1.0 - ssRes / ssTot)
    val dof = (points.size - 2).coerceAtLeast(1)
    return LinearFit(intercept, slope, r2, sqrt(ssRes / dof))
}

/**
 * Estimated max (e1RM) — shown only when it can be estimated reliably (CUE-7: no number beats a wrong number).
 *
 * - Reps + logged RPE: RTS / Tuchscherer RPE chart (% of 1RM by reps-to-failure = reps + reps-in-reserve).
 * - Bar-speed load-velocity profile: same variation, same day, 2+ sets at clearly different weights, extrapolated to
 *   the lift's MVT from Settings (Jidovtseff 2011; Banyard 2017; García-Ramos 2018).
 * Deadlifts are omitted entirely (product decision: estimation is not reliable for this lift).
 */
object StrengthEstimator {

    val E1RM_SUPPORTED_LIFTS: Set<LiftType> = setOf(LiftType.BACK_SQUAT, LiftType.BENCH_PRESS, LiftType.OVERHEAD_PRESS)
    val LOAD_VELOCITY_SUPPORTED_LIFTS: Set<LiftType> = setOf(LiftType.BACK_SQUAT, LiftType.BENCH_PRESS)

    /** RTS RPE chart: % of 1RM for reps-to-failure 1.0, 1.5, 2.0 … 13.5. */
    private val RTS_PCT_BY_HALF_STEP = doubleArrayOf(
        100.0, 97.8, 95.5, 93.9, 92.2, 90.7, 89.2, 87.8, 86.3, 85.0, 83.7, 82.4, 81.1,
        79.9, 78.6, 77.4, 76.2, 75.1, 73.9, 72.3, 70.7, 69.4, 68.0, 66.7, 65.3, 64.0
    )

    private const val LB_ROUNDING = 5.0
    private const val KG_ROUNDING = 2.5

    fun percentOf1rm(repsToFailure: Double): Double? {
        if (repsToFailure < 1.0) return null
        val idx = (repsToFailure - 1.0) * 2.0
        if (idx > RTS_PCT_BY_HALF_STEP.lastIndex + 1e-9) return null
        val lo = floor(idx).toInt()
        val hi = ceil(idx).toInt().coerceAtMost(RTS_PCT_BY_HALF_STEP.lastIndex)
        val frac = idx - lo
        return RTS_PCT_BY_HALF_STEP[lo] + (RTS_PCT_BY_HALF_STEP[hi] - RTS_PCT_BY_HALF_STEP[lo]) * frac
    }

    fun roundLoad(load: Double, units: LoadUnits): Double {
        val step = if (units == LoadUnits.LB) LB_ROUNDING else KG_ROUNDING
        return round(load / step) * step
    }

    fun formatRange(estimate: E1rmEstimate): String {
        val lo = roundLoad(estimate.lowLoad, estimate.units)
        val hi = roundLoad(estimate.highLoad, estimate.units)
        return if (abs(hi - lo) < 1e-6) {
            String.format(Locale.US, "~%s %s", fmtLoad(lo), estimate.units.symbol)
        } else {
            String.format(Locale.US, "%s–%s %s", fmtLoad(lo), fmtLoad(hi), estimate.units.symbol)
        }
    }

    private fun fmtLoad(v: Double): String =
        if (abs(v - round(v)) < 0.05) "${round(v).toInt()}" else String.format(Locale.US, "%.1f", v)

    fun fromRepsAndRpe(
        liftType: LiftType,
        load: Double?,
        units: LoadUnits,
        reps: Int,
        rpe: Double?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): E1rmEstimate? {
        if (liftType !in E1RM_SUPPORTED_LIFTS) return null
        if (load == null || load <= 0.0 || rpe == null || reps < 1) return null
        if (rpe < thresholds.vbtE1rmMinLoggedRpe) return null
        val repsToFailure = reps + RpeScale.repsInReserve(rpe)
        if (repsToFailure > thresholds.vbtE1rmMaxRepsToFailure) return null
        val pct = percentOf1rm(repsToFailure) ?: return null
        val u = thresholds.vbtE1rmRpeUncertaintyRpe
        val pctIfCloserToFailure = percentOf1rm(max(1.0, repsToFailure - u)) ?: pct
        val pctIfFurtherFromFailure = percentOf1rm(repsToFailure + u) ?: return null
        val modelErr = thresholds.vbtE1rmModelErrorPct / 100.0
        val estimate = E1rmEstimate(
            lowLoad = load / (pctIfCloserToFailure / 100.0) * (1.0 - modelErr),
            pointLoad = load / (pct / 100.0),
            highLoad = load / (pctIfFurtherFromFailure / 100.0) * (1.0 + modelErr),
            units = units,
            method = E1rmMethod.REPS_AND_RPE,
            basis = String.format(
                Locale.US,
                "%d %s @ %s with %s %s",
                reps,
                if (reps == 1) "rep" else "reps",
                RpeScale.displayLabel(rpe),
                fmtLoad(load),
                units.symbol
            )
        )
        return estimate.takeIf { it.halfWidthPct <= thresholds.vbtE1rmMaxRangeHalfWidthPct }
    }

    /**
     * Load-velocity profile e1RM from sets of ONE variation on ONE day, using each set's fastest rep.
     * The range combines (in quadrature) the individual-MVT uncertainty and the camera bar-speed error.
     */
    fun fromLoadVelocityProfile(
        sets: List<SetVbtAndTechniqueSummary>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): E1rmEstimate? {
        val lift = sets.firstOrNull()?.liftType ?: return null
        if (lift !in LOAD_VELOCITY_SUPPORTED_LIFTS) return null
        if (sets.map { it.variant }.distinct().size != 1) return null
        val minSets = thresholds.vbtE1rmLvMinSets.toInt().coerceAtLeast(2)
        val measured = sets.filter {
            it.isMeasuredSpeed && !it.isTempo && (it.load ?: 0.0) > 0.0 && it.countedRepCount > 0 && it.bestRepVelocityMpS > 0.0
        }
        // Keep measurement sources separate so two different physical rulers never fit one slope.
        val usable = listOf(SetAnalysisSource.PLATE_TRACKED, SetAnalysisSource.MEASURED)
            .map { src -> measured.filter { it.analysisSource == src } }
            .firstOrNull { it.size >= minSets }
            ?: return null
        val heaviest = usable.maxBy { LongitudinalTrendsCalculator.normalizeLoadToUnit(it.load ?: 0.0, it.units, LoadUnits.KG) }
        val units = heaviest.units
        val pts = usable.map { s ->
            LongitudinalTrendsCalculator.normalizeLoadToUnit(s.load ?: 0.0, s.units, units) to s.bestRepVelocityMpS
        }
        val maxLoad = pts.maxOf { it.first }
        val minLoad = pts.minOf { it.first }
        if ((maxLoad - minLoad) / maxLoad * 100.0 < thresholds.vbtE1rmLvMinLoadSpreadPct) return null
        val fit = linearFit(pts) ?: return null
        if (fit.slope >= 0.0) return null
        if (pts.size >= 3 && fit.rSquared < thresholds.vbtE1rmLvMinRSquared) return null
        val mvt = thresholds.mvtForLift(lift)
        val point = (mvt - fit.intercept) / fit.slope
        if (point <= maxLoad) return null
        if (maxLoad / point * 100.0 < thresholds.vbtE1rmLvMinTopSetPct) return null

        val du = thresholds.vbtE1rmLvMvtUncertaintyMpS
        val mvtHalf = abs(((mvt + du) - fit.intercept) / fit.slope - ((mvt - du) - fit.intercept) / fit.slope) / 2.0
        val meanLoad = pts.map { it.first }.average()
        val err = thresholds.vbtE1rmLvVelocityErrorMpS
        val perturbed = listOf(1.0, -1.0).map { sign ->
            val p = pts.map { (l, v) -> l to v + if (l < meanLoad) sign * err else -sign * err }
            val f = linearFit(p) ?: return null
            if (f.slope >= 0.0) return null
            (mvt - f.intercept) / f.slope
        }
        val slopeHalf = abs(perturbed[0] - perturbed[1]) / 2.0
        val half = sqrt(mvtHalf * mvtHalf + slopeHalf * slopeHalf)
        val loadsText = pts.map { it.first }.distinct().sorted().joinToString(", ") { fmtLoad(roundLoad(it, units)) }
        val estimate = E1rmEstimate(
            lowLoad = point - half,
            pointLoad = point,
            highLoad = point + half,
            units = units,
            method = E1rmMethod.LOAD_VELOCITY_PROFILE,
            basis = "Bar speed at $loadsText ${units.symbol}"
        )
        return estimate.takeIf { it.halfWidthPct <= thresholds.vbtE1rmMaxRangeHalfWidthPct }
    }

    fun dayStartMs(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val offset = timeZone.getOffset(epochMs).toLong()
        val local = epochMs + offset
        return local - Math.floorMod(local, 86_400_000L) - offset
    }

    /**
     * M_UX2 (ADR 22): One estimate per training day, kept strictly separate by estimation method
     * (`REPS_AND_RPE` vs. `LOAD_VELOCITY_PROFILE`). Never switches methods mid-line.
     */
    fun dailyTrendByMethod(
        sets: List<SetVbtAndTechniqueSummary>,
        displayUnits: LoadUnits,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Map<E1rmMethod, List<E1rmDayPoint>> {
        if (sets.isEmpty() || sets.map { it.variant }.distinct().size != 1) return emptyMap()
        if (sets.first().liftType !in E1RM_SUPPORTED_LIFTS) return emptyMap()
        val eligible = sets.filter { !it.isPendingVariationConfirmation && it.isMeasuredSpeed && it.countedRepCount > 0 }
        if (eligible.isEmpty()) return emptyMap()
        val byDay = eligible.groupBy { dayStartMs(it.createdAtMs, timeZone) }.toSortedMap()

        val repsRpe = byDay.mapNotNull { (day, daySets) ->
            daySets.mapNotNull { s ->
                fromRepsAndRpe(s.liftType, s.load, s.units, s.countedRepCount, s.userRpe, thresholds)
            }.minByOrNull { it.halfWidthPct }?.let { best -> E1rmDayPoint(day, convert(best, displayUnits)) }
        }
        val lv = byDay.mapNotNull { (day, daySets) ->
            fromLoadVelocityProfile(daySets, thresholds)?.let { est -> E1rmDayPoint(day, convert(est, displayUnits)) }
        }
        return linkedMapOf<E1rmMethod, List<E1rmDayPoint>>().apply {
            if (repsRpe.isNotEmpty()) put(E1rmMethod.REPS_AND_RPE, repsRpe)
            if (lv.isNotEmpty()) put(E1rmMethod.LOAD_VELOCITY_PROFILE, lv)
        }
    }

    /** Single-method daily trend (prefers `REPS_AND_RPE` when [method] is null; never mixes methods across days). */
    fun dailyTrend(
        sets: List<SetVbtAndTechniqueSummary>,
        displayUnits: LoadUnits,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        timeZone: TimeZone = TimeZone.getDefault(),
        method: E1rmMethod? = null
    ): List<E1rmDayPoint> {
        val grouped = dailyTrendByMethod(sets, displayUnits, thresholds, timeZone)
        if (method != null) return grouped[method].orEmpty()
        return grouped[E1rmMethod.REPS_AND_RPE]
            ?: grouped[E1rmMethod.LOAD_VELOCITY_PROFILE]
            ?: emptyList()
    }

    /** Contextual, neutral guidance explaining what is needed to show an estimated 1RM range. */
    fun unlockGuidance(
        liftType: LiftType,
        latestSet: SetVbtAndTechniqueSummary?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): E1rmUnlockGuidance? {
        if (liftType !in E1RM_SUPPORTED_LIFTS) {
            return E1rmUnlockGuidance(
                title = "Not estimated for deadlifts",
                detail = "Estimated 1RM ranges are less reliable for deadlifts, so FormCoach omits them."
            )
        }
        if (latestSet == null) {
            return E1rmUnlockGuidance(
                title = "No estimate yet",
                detail = "Record a set with weight logged and reps left rated (when it fits your plan) to see a rough range."
            )
        }
        if (!latestSet.isMeasuredSpeed || latestSet.countedRepCount <= 0) {
            return E1rmUnlockGuidance(
                title = "Unavailable for count-only sets",
                detail = "Estimated 1RM is shown only when reps are measured with weight and effort recorded."
            )
        }
        if (latestSet.load == null || latestSet.load <= 0.0) {
            return E1rmUnlockGuidance(
                title = "Add weight to check",
                detail = "Log the weight used on this set (and reps left) to see whether a rough 1RM range can be shown.",
                actionLabel = "Add weight"
            )
        }
        val rpe = latestSet.userRpe
        if (rpe == null) {
            return E1rmUnlockGuidance(
                title = "Add reps left to check",
                detail = "Rate how many good reps you had left (0–3) to unlock a rough estimated 1RM range.",
                actionLabel = "Add reps left"
            )
        }
        if (fromRepsAndRpe(liftType, latestSet.load, latestSet.units, latestSet.countedRepCount, rpe, thresholds) != null) {
            return null
        }
        val minRpe = thresholds.vbtE1rmMinLoggedRpe
        val maxRtf = thresholds.vbtE1rmMaxRepsToFailure.toInt()
        return if (rpe < minRpe || latestSet.countedRepCount + RpeScale.repsInReserve(rpe) > maxRtf) {
            E1rmUnlockGuidance(
                title = "Not shown for this set",
                detail = "Ranges are shown only for sets rated around 0–3 reps left (RPE ${RpeScale.chipLabel(minRpe)}+) with $maxRtf or fewer total reps to failure."
            )
        } else {
            E1rmUnlockGuidance(
                title = "Range too wide to show",
                detail = "The uncertainty range for this set exceeds ±${thresholds.vbtE1rmMaxRangeHalfWidthPct.toInt()}%, so no estimate is displayed."
            )
        }
    }

    fun convert(estimate: E1rmEstimate, target: LoadUnits): E1rmEstimate {
        if (estimate.units == target) return estimate
        fun c(v: Double) = LongitudinalTrendsCalculator.normalizeLoadToUnit(v, estimate.units, target)
        return estimate.copy(
            lowLoad = c(estimate.lowLoad),
            pointLoad = c(estimate.pointLoad),
            highLoad = c(estimate.highLoad),
            units = target
        )
    }

    /**
     * M_UX2 (ADR 22, refines PLT-4):
     * Same-load speed trend using unit-independent canonical kg buckets (`vbtLoadBucketStepKg`),
     * keeping `PLATE_TRACKED` and `MEASURED` separate internally (never mixing two rulers on one line),
     * and removing the artificial `maxSeries = 3` cap. Switching `lb ↔ kg` changes labels only.
     */
    fun sameLoadSpeedTrend(
        sets: List<SetVbtAndTechniqueSummary>,
        displayUnits: LoadUnits,
        maxSeries: Int = Int.MAX_VALUE,
        timeZone: TimeZone = TimeZone.getDefault(),
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        minDays: Int = 2
    ): List<SameLoadSpeedSeries> {
        if (sets.map { it.variant }.distinct().size > 1) return emptyList()
        val stepKg = thresholds.vbtLoadBucketStepKg
        return sets.filter {
            !it.isPendingVariationConfirmation &&
                it.isMeasuredSpeed &&
                !it.isTempo &&
                (it.load ?: 0.0) > 0.0 &&
                it.countedRepCount > 0 &&
                it.bestRepVelocityMpS > 0.0
        }
            .groupBy { LoadBucket.key(it.load!!, it.units, stepKg) }
            .mapNotNull { (bucketKey, bucketGroup) ->
                // Separate internally by analysisSource; pick the compatible group with most days (tie-break: recency).
                val bestSourceGroup = bucketGroup
                    .groupBy { it.analysisSource }
                    .values
                    .mapNotNull { srcGroup ->
                        val perDay = srcGroup.groupBy { dayStartMs(it.createdAtMs, timeZone) }
                            .toSortedMap()
                            .map { (_, daySets) ->
                                val best = daySets.maxBy { it.bestRepVelocityMpS }
                                SameLoadSpeedPoint(
                                    createdAtMs = best.createdAtMs,
                                    bestRepVelocityMpS = best.bestRepVelocityMpS,
                                    setId = best.setId,
                                    meanSetVelocityMpS = best.meanSetVelocityMpS,
                                    repCount = best.countedRepCount
                                )
                            }
                        if (perDay.size >= minDays) {
                            val chronoMembers = srcGroup.sortedBy { it.createdAtMs }.map { it.load!! to it.units }
                            val dispLoad = LoadBucket.displayLoad(chronoMembers, displayUnits, bucketKey, stepKg)
                            SameLoadSpeedSeries(
                                load = dispLoad,
                                units = displayUnits,
                                points = perDay,
                                canonicalBucketKey = bucketKey,
                                analysisSource = srcGroup.first().analysisSource
                            )
                        } else {
                            null
                        }
                    }
                    .maxWithOrNull(
                        compareBy<SameLoadSpeedSeries> { it.points.size }
                            .thenBy { it.points.last().createdAtMs }
                    )
                bestSourceGroup
            }
            .sortedWith(
                compareByDescending<SameLoadSpeedSeries> { it.points.size }
                    .thenByDescending { it.points.last().createdAtMs }
                    .thenByDescending { it.canonicalBucketKey }
            )
            .take(maxSeries)
    }

    fun shortDate(epochMs: Long): String =
        runCatching { SimpleDateFormat("MMM d", Locale.US).format(Date(epochMs)) }.getOrDefault("")
}

/**
 * Personal bar-speed → RPE calibration, per variation, from the lifter's own one-tap RPE ratings.
 * RPE describes how close the LAST rep was to failure, so the model uses last-rep speed
 * (velocity at a given RIR is largely load-independent: Morán-Navarro et al. 2019).
 */
object PersonalRpeCalibrator {

    fun usableSets(sets: List<SetVbtAndTechniqueSummary>, thresholds: ThresholdConfig): List<SetVbtAndTechniqueSummary> =
        sets.filter { s ->
            val rpe = s.userRpe
            !s.isPendingVariationConfirmation && s.isMeasuredSpeed && !s.isTempo &&
                rpe != null && rpe >= thresholds.vbtRpeModelMinLoggedRpe && s.countedRepCount > 0 && s.lastRepVelocityMpS > 0.0
        }

    /**
     * ADR 22 / PLT-4: Pick the single measured [SetAnalysisSource] (`PLATE_TRACKED` vs. `MEASURED`) with the
     * most eligible non-warm-up rated sets (tie-break: most recent set, then `PLATE_TRACKED`), falling back to
     * any rated measured set when only warm-ups exist. Never chains two physical rulers into one fit or table.
     */
    fun selectCompatibleSource(
        sets: List<SetVbtAndTechniqueSummary>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SetAnalysisSource? {
        val candidates = usableSets(sets, thresholds)
            .takeIf { it.isNotEmpty() }
            ?: sets.filter {
                !it.isPendingVariationConfirmation && it.isMeasuredSpeed &&
                    it.userRpe != null && it.countedRepCount > 0 && it.lastRepVelocityMpS > 0.0
            }
        return candidates
            .groupBy { it.analysisSource }
            .maxWithOrNull(
                compareBy<Map.Entry<SetAnalysisSource, List<SetVbtAndTechniqueSummary>>> { it.value.size }
                    .thenBy { it.value.maxOf { s -> s.createdAtMs } }
                    .thenBy { it.key == SetAnalysisSource.PLATE_TRACKED }
            )
            ?.key
    }

    fun build(sets: List<SetVbtAndTechniqueSummary>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): PersonalRpeModel {
        val required = thresholds.vbtRpeModelMinSets.toInt().coerceAtLeast(3)
        if (sets.map { it.variant }.distinct().size > 1) {
            return PersonalRpeModel(0, required, 0.0, false, "Pick one variation — each needs its own ratings.")
        }
        val chosenSource = selectCompatibleSource(sets, thresholds)
        val usable = if (chosenSource == null) {
            emptyList()
        } else {
            usableSets(sets, thresholds).filter { it.analysisSource == chosenSource }
        }
        val rpes = usable.mapNotNull { it.userRpe }
        val span = if (rpes.isEmpty()) 0.0 else rpes.max() - rpes.min()
        if (usable.size < required) {
            val more = required - usable.size
            return PersonalRpeModel(
                usableSetCount = usable.size,
                requiredSetCount = required,
                rpeSpan = span,
                isReady = false,
                notReadyReason = "Rate $more more ${if (more == 1) "set" else "sets"} to unlock bar-speed RPE estimates."
            )
        }
        if (span < thresholds.vbtRpeModelMinSpanRpe) {
            return PersonalRpeModel(
                usable.size, required, span, false,
                "Rate a wider range of efforts (e.g. some sets around RPE 7 and some around RPE 9)."
            )
        }
        val fit = linearFit(usable.map { it.lastRepVelocityMpS to (it.userRpe ?: 0.0) })
        val minV = usable.minOf { it.lastRepVelocityMpS }
        val maxV = usable.maxOf { it.lastRepVelocityMpS }
        if (fit == null || fit.slope >= 0.0 || fit.rSquared < thresholds.vbtRpeModelMinRSquared ||
            fit.residualStdErr > thresholds.vbtRpeModelMaxResidualRpe
        ) {
            return PersonalRpeModel(
                usable.size, required, span, false,
                "Your ratings and bar speeds don't line up closely enough yet — keep rating sets.",
                intercept = fit?.intercept ?: 0.0,
                slopeRpePerMpS = fit?.slope ?: 0.0,
                residualStdErrRpe = fit?.residualStdErr ?: 0.0,
                rSquared = fit?.rSquared ?: 0.0,
                minVelocityMpS = minV,
                maxVelocityMpS = maxV
            )
        }
        return PersonalRpeModel(
            usableSetCount = usable.size,
            requiredSetCount = required,
            rpeSpan = span,
            isReady = true,
            intercept = fit.intercept,
            slopeRpePerMpS = fit.slope,
            residualStdErrRpe = fit.residualStdErr,
            rSquared = fit.rSquared,
            minVelocityMpS = minV,
            maxVelocityMpS = maxV
        )
    }

    /** RPE range (half-point steps) predicted from the last rep's speed, or null when not ready / extrapolating. */
    fun predictRange(
        model: PersonalRpeModel,
        lastRepVelocityMpS: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): ClosedFloatingPointRange<Double>? {
        if (!model.isReady || lastRepVelocityMpS <= 0.0) return null
        val margin = thresholds.vbtRpeModelExtrapolationMarginMpS
        if (lastRepVelocityMpS < model.minVelocityMpS - margin || lastRepVelocityMpS > model.maxVelocityMpS + margin) return null
        val pred = model.intercept + model.slopeRpePerMpS * lastRepVelocityMpS
        val half = max(0.5, model.residualStdErrRpe)
        val lo = RpeScale.roundToHalf((pred - half).coerceIn(RpeScale.WARM_UP_RPE, RpeScale.MAX_RPE))
        val hi = RpeScale.roundToHalf((pred + half).coerceIn(RpeScale.WARM_UP_RPE, RpeScale.MAX_RPE))
        return lo..hi
    }

    fun formatRange(range: ClosedFloatingPointRange<Double>): String =
        if (abs(range.endInclusive - range.start) < 1e-6) {
            "RPE ${RpeScale.chipLabel(range.start)}"
        } else {
            "RPE ${RpeScale.chipLabel(range.start)}–${RpeScale.chipLabel(range.endInclusive)}"
        }

    /** "Your speed at each RPE": one row per logged RPE value (highest effort first), using one tracking ruler. */
    fun speedTable(
        sets: List<SetVbtAndTechniqueSummary>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<RpeSpeedRow> {
        val chosenSource = selectCompatibleSource(sets, thresholds) ?: return emptyList()
        return sets.filter {
            !it.isPendingVariationConfirmation && it.isMeasuredSpeed &&
                it.analysisSource == chosenSource && it.userRpe != null && it.countedRepCount > 0 && it.lastRepVelocityMpS > 0.0
        }
            .groupBy { RpeScale.roundToHalf(it.userRpe ?: 0.0) }
            .map { (rpe, group) ->
                RpeSpeedRow(
                    rpe = rpe,
                    setCount = group.size,
                    meanLastRepVelocityMpS = group.map { it.lastRepVelocityMpS }.average(),
                    meanSetVelocityMpS = group.map { it.meanSetVelocityMpS }.average(),
                    minLastRepVelocityMpS = group.minOf { it.lastRepVelocityMpS },
                    maxLastRepVelocityMpS = group.maxOf { it.lastRepVelocityMpS }
                )
            }
            .sortedByDescending { it.rpe }
    }
}
