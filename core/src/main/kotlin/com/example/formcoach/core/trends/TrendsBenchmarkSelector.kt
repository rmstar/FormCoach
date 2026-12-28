package com.example.formcoach.core.trends

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import java.time.Instant
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.round

/**
 * M_UX2 (ADR 22, TRENDS-SUMMARY):
 * Separates "what I did today" (the latest set) from "how I'm changing over time" (a stable,
 * comparable historical benchmark). Groups eligible sets by comparison signature BEFORE reducing
 * to the earliest eligible set per local training day (never `sessionId`, since each set gets its
 * own `SessionEntity`). Breaks ties by recency, never by largest gain. All copy is strictly neutral.
 */
enum class BenchmarkKind(val priority: Int) {
    WEIGHT_FOR_REPS(0),
    REPS_AT_LOAD(1),
    EFFORT_AT_LOAD_AND_REPS(2),
    ESTIMATED_1RM_REPS_RPE(3),
    ESTIMATED_1RM_LV(4)
}

data class BenchmarkPoint(
    val setId: Long,
    val dayStartMs: Long,
    val createdAtMs: Long,
    val value: Double,
    val lowValue: Double? = null,
    val highValue: Double? = null,
    val loadDisplay: String,
    val reps: Int,
    val rpe: Double?,
    val bucketSetIds: List<Long> = listOf(setId)
)

data class BenchmarkCandidate(
    val key: String,
    val kind: BenchmarkKind,
    val title: String,
    val subtitle: String,
    val headline: String,
    val unitLabel: String,
    val matchedRpe: Double?,
    val matchedRir: Double?,
    val points: List<BenchmarkPoint>,
    val latestDayMs: Long,
    val isPinned: Boolean
)

data class LatestSetStatus(
    val set: SetVbtAndTechniqueSummary,
    val matchesActiveBenchmark: Boolean,
    val isFirstRecorded: Boolean,
    val summaryLine: String,
    val detailLine: String?
)

data class TrendsBenchmarkSelection(
    val active: BenchmarkCandidate?,
    val allCandidates: List<BenchmarkCandidate>,
    val latestSet: LatestSetStatus?,
    val singleDaySummary: String?
)

data class PerformedVariantSummary(
    val liftType: LiftType,
    val variant: LiftVariant,
    val setCount: Int,
    val lastPerformedMs: Long
)

object TrendsBenchmarkSelector {

    /**
     * Lists only variations that have at least one confirmed (non-disputed, valid) set across all dates,
     * sorted by most recently performed first. Full 14-variant catalog stays in recording/correction flows.
     */
    fun performedVariants(allSets: List<TrendSetInput>): List<PerformedVariantSummary> =
        allSets.filter { !it.isPendingVariationConfirmation }
            .groupBy { it.variant }
            .map { (variant, group) ->
                PerformedVariantSummary(
                    liftType = variant.liftType,
                    variant = variant,
                    setCount = group.size,
                    lastPerformedMs = group.maxOf { it.createdAtMs }
                )
            }
            .sortedWith(compareByDescending<PerformedVariantSummary> { it.lastPerformedMs }.thenBy { it.variant.fullName })

    /**
     * Default entry resolution: explicit variation (e.g. from a set) → last deliberately viewed
     * variation (if still performed) → most recently performed confirmed variation → null (empty state).
     */
    fun defaultVariant(
        explicitVariant: LiftVariant?,
        lastViewedVariantName: String?,
        performed: List<PerformedVariantSummary>
    ): LiftVariant? {
        if (explicitVariant != null) return explicitVariant
        val available = performed.map { it.variant }.toSet()
        val lastViewed = lastViewedVariantName?.let { runCatching { LiftVariant.valueOf(it) }.getOrNull() }
        if (lastViewed != null && lastViewed in available) return lastViewed
        return performed.firstOrNull()?.variant
    }

    /**
     * Checks whether `(variant, canonicalLoad, countedRepCount)` has no earlier matching set in
     * [allVariantSets], strictly independent of RPE/RIR and scoped to saved history.
     */
    fun isFirstRecordedAtLoadAndReps(
        target: SetVbtAndTechniqueSummary,
        allVariantSets: List<SetVbtAndTechniqueSummary>,
        stepKg: Double = LoadBucket.DEFAULT_STEP_KG
    ): Boolean {
        val load = target.load?.takeIf { it > 0.0 } ?: return false
        val targetReps = target.effectiveRepCount()
        if (targetReps <= 0) return false
        val targetKey = LoadBucket.key(load, target.units, stepKg)
        return allVariantSets.none { other ->
            other.setId != target.setId &&
                other.createdAtMs <= target.createdAtMs &&
                !other.isPendingVariationConfirmation &&
                other.variant == target.variant &&
                other.effectiveRepCount() == targetReps &&
                (other.load ?: 0.0) > 0.0 &&
                LoadBucket.key(other.load!!, other.units, stepKg) == targetKey
        }
    }

    fun select(
        windowSets: List<SetVbtAndTechniqueSummary>,
        allVariantSets: List<SetVbtAndTechniqueSummary>,
        displayUnits: LoadUnits,
        pinnedKey: String? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        timeZone: TimeZone = TimeZone.getDefault()
    ): TrendsBenchmarkSelection {
        val stepKg = thresholds.vbtLoadBucketStepKg
        val maxPts = thresholds.vbtMaxUnbucketedChartPoints.toInt().coerceAtLeast(4)
        val validWindow = windowSets
            .filter { !it.isPendingVariationConfirmation }
            .sortedWith(compareBy<SetVbtAndTechniqueSummary> { it.createdAtMs }.thenBy { it.setId })
        val eligibleWork = validWindow.filter { s ->
            s.isMeasuredSpeed &&
                s.countedRepCount > 0 &&
                (s.load ?: 0.0) > 0.0 &&
                (s.userRpe == null || s.userRpe > RpeScale.WARM_UP_RPE)
        }
        val latestAny = validWindow.lastOrNull()
        val latestWork = eligibleWork.lastOrNull() ?: latestAny

        val candidates = mutableListOf<BenchmarkCandidate>()

        fun earliestPerDay(group: List<SetVbtAndTechniqueSummary>): List<SetVbtAndTechniqueSummary> =
            group.groupBy { StrengthEstimator.dayStartMs(it.createdAtMs, timeZone) }
                .toSortedMap()
                .values
                .map { dayGroup -> dayGroup.minWith(compareBy<SetVbtAndTechniqueSummary> { it.createdAtMs }.thenBy { it.setId }) }

        // 1. Weight for N reps (matched reps + matched RIR/RPE >= 6)
        eligibleWork.filter { it.userRpe != null && it.userRpe >= 6.0 }
            .groupBy { it.countedRepCount to RpeScale.roundToHalf(it.userRpe!!) }
            .forEach { (keyPair, group) ->
                val (reps, rpe) = keyPair
                val perDay = earliestPerDay(group)
                if (perDay.size >= 2) {
                    val key = "wfr:r$reps:rpe$rpe"
                    val rir = RpeScale.repsInReserve(rpe)
                    val pts = perDay.map { s ->
                        val disp = LoadBucket.displayLoad(listOf(s.load!! to s.units), displayUnits, LoadBucket.key(s.load, s.units, stepKg), stepKg)
                        BenchmarkPoint(
                            setId = s.setId,
                            dayStartMs = StrengthEstimator.dayStartMs(s.createdAtMs, timeZone),
                            createdAtMs = s.createdAtMs,
                            value = disp,
                            loadDisplay = LoadBucket.formatLoad(disp, displayUnits),
                            reps = reps,
                            rpe = rpe
                        )
                    }
                    val aggregated = aggregateForChart(pts, maxPts, timeZone)
                    val delta = pts.last().value - pts.first().value
                    val headline = when {
                        abs(delta) < 0.05 -> "Same weight for $reps ${repWord(reps)}"
                        delta > 0.0 -> "${LoadBucket.formatLoad(delta, displayUnits)} more for $reps ${repWord(reps)}"
                        else -> "${LoadBucket.formatLoad(abs(delta), displayUnits)} less for $reps ${repWord(reps)}"
                    }
                    candidates += BenchmarkCandidate(
                        key = key,
                        kind = BenchmarkKind.WEIGHT_FOR_REPS,
                        title = "Weight for $reps ${repWord(reps)}",
                        subtitle = "${formatEffortMatch(rpe, rir)} on each plotted set",
                        headline = headline,
                        unitLabel = displayUnits.symbol,
                        matchedRpe = rpe,
                        matchedRir = rir,
                        points = aggregated,
                        latestDayMs = pts.last().dayStartMs,
                        isPinned = key == pinnedKey
                    )
                }
            }

        // 2. Reps at Y load (matched canonical load + matched RIR/RPE >= 6)
        eligibleWork.filter { it.userRpe != null && it.userRpe >= 6.0 }
            .groupBy { LoadBucket.key(it.load!!, it.units, stepKg) to RpeScale.roundToHalf(it.userRpe!!) }
            .forEach { (keyPair, group) ->
                val (bucketKey, rpe) = keyPair
                val perDay = earliestPerDay(group)
                if (perDay.size >= 2) {
                    val key = "ral:k$bucketKey:rpe$rpe"
                    val rir = RpeScale.repsInReserve(rpe)
                    val bucketLoad = LoadBucket.displayLoad(perDay.map { it.load!! to it.units }, displayUnits, bucketKey, stepKg)
                    val loadText = LoadBucket.formatLoad(bucketLoad, displayUnits)
                    val pts = perDay.map { s ->
                        BenchmarkPoint(
                            setId = s.setId,
                            dayStartMs = StrengthEstimator.dayStartMs(s.createdAtMs, timeZone),
                            createdAtMs = s.createdAtMs,
                            value = s.countedRepCount.toDouble(),
                            loadDisplay = loadText,
                            reps = s.countedRepCount,
                            rpe = rpe
                        )
                    }
                    val delta = pts.last().reps - pts.first().reps
                    val headline = when {
                        delta == 0 -> "Same reps at $loadText"
                        delta > 0 -> "$delta more ${repWord(delta)} at $loadText"
                        else -> "${abs(delta)} fewer ${repWord(abs(delta))} at $loadText"
                    }
                    candidates += BenchmarkCandidate(
                        key = key,
                        kind = BenchmarkKind.REPS_AT_LOAD,
                        title = "Reps at $loadText",
                        subtitle = "${formatEffortMatch(rpe, rir)} on each plotted set",
                        headline = headline,
                        unitLabel = "reps",
                        matchedRpe = rpe,
                        matchedRir = rir,
                        points = aggregateForChart(pts, maxPts, timeZone),
                        latestDayMs = pts.last().dayStartMs,
                        isPinned = key == pinnedKey
                    )
                }
            }

        // 3. Effort at Y load × N reps (matched canonical load + matched reps, rated RPE >= 6)
        eligibleWork.filter { it.userRpe != null && it.userRpe >= 6.0 }
            .groupBy { LoadBucket.key(it.load!!, it.units, stepKg) to it.countedRepCount }
            .forEach { (keyPair, group) ->
                val (bucketKey, reps) = keyPair
                val perDay = earliestPerDay(group)
                if (perDay.size >= 2) {
                    val key = "ear:k$bucketKey:r$reps"
                    val bucketLoad = LoadBucket.displayLoad(perDay.map { it.load!! to it.units }, displayUnits, bucketKey, stepKg)
                    val loadText = LoadBucket.formatLoad(bucketLoad, displayUnits)
                    val pts = perDay.map { s ->
                        val rpe = RpeScale.roundToHalf(s.userRpe!!)
                        BenchmarkPoint(
                            setId = s.setId,
                            dayStartMs = StrengthEstimator.dayStartMs(s.createdAtMs, timeZone),
                            createdAtMs = s.createdAtMs,
                            value = RpeScale.repsInReserve(rpe),
                            loadDisplay = loadText,
                            reps = reps,
                            rpe = rpe
                        )
                    }
                    val firstRir = pts.first().value
                    val lastRir = pts.last().value
                    val headline = when {
                        abs(lastRir - firstRir) < 0.05 -> "$loadText × $reps rated the same effort"
                        lastRir > firstRir -> "$loadText × $reps rated easier"
                        else -> "$loadText × $reps rated harder"
                    }
                    candidates += BenchmarkCandidate(
                        key = key,
                        kind = BenchmarkKind.EFFORT_AT_LOAD_AND_REPS,
                        title = "Effort at $loadText × $reps",
                        subtitle = "Reported reps left (RIR) on matching sets",
                        headline = headline,
                        unitLabel = "RIR",
                        matchedRpe = null,
                        matchedRir = null,
                        points = aggregateForChart(pts, maxPts, timeZone),
                        latestDayMs = pts.last().dayStartMs,
                        isPinned = key == pinnedKey
                    )
                }
            }

        // 4. Separate Estimated 1RM candidates per method (never mixed)
        val byMethod = StrengthEstimator.dailyTrendByMethod(eligibleWork, displayUnits, thresholds, timeZone)
        for ((method, dayPts) in byMethod) {
            if (dayPts.size < 2) continue
            val isLv = method == E1rmMethod.LOAD_VELOCITY_PROFILE
            val kind = if (isLv) BenchmarkKind.ESTIMATED_1RM_LV else BenchmarkKind.ESTIMATED_1RM_REPS_RPE
            val key = if (isLv) "e1rm:lv" else "e1rm:reps_rpe"
            val title = if (isLv) "Estimated 1RM (bar speed)" else "Estimated 1RM (reps & effort)"
            val subtitle = if (isLv) {
                "Rough ranges from same-day bar speed across weights — not a tested max"
            } else {
                "Rough ranges from weight, reps and reported effort — not a tested max"
            }
            val pts = dayPts.map { dp ->
                val daySet = eligibleWork.firstOrNull { StrengthEstimator.dayStartMs(it.createdAtMs, timeZone) == dp.dayStartMs }
                BenchmarkPoint(
                    setId = daySet?.setId ?: dp.dayStartMs,
                    dayStartMs = dp.dayStartMs,
                    createdAtMs = daySet?.createdAtMs ?: dp.dayStartMs,
                    value = StrengthEstimator.roundLoad(dp.estimate.pointLoad, displayUnits),
                    lowValue = StrengthEstimator.roundLoad(dp.estimate.lowLoad, displayUnits),
                    highValue = StrengthEstimator.roundLoad(dp.estimate.highLoad, displayUnits),
                    loadDisplay = StrengthEstimator.formatRange(dp.estimate),
                    reps = daySet?.countedRepCount ?: 0,
                    rpe = daySet?.userRpe
                )
            }
            val latestRange = StrengthEstimator.formatRange(dayPts.last().estimate)
            candidates += BenchmarkCandidate(
                key = key,
                kind = kind,
                title = title,
                subtitle = subtitle,
                headline = "Latest range: $latestRange",
                unitLabel = displayUnits.symbol,
                matchedRpe = null,
                matchedRir = null,
                points = aggregateForChart(pts, maxPts, timeZone),
                latestDayMs = dayPts.last().dayStartMs,
                isPinned = key == pinnedKey
            )
        }

        // Order: pinned first, then most distinct days, then most recent, then kind priority (NEVER biggest gain).
        val ordered = candidates.sortedWith(
            compareByDescending<BenchmarkCandidate> { it.isPinned }
                .thenByDescending { it.points.size }
                .thenByDescending { it.latestDayMs }
                .thenBy { it.kind.priority }
        )
        val active = ordered.firstOrNull()

        val latestStatus = latestWork?.let { s ->
            val firstRecorded = isFirstRecordedAtLoadAndReps(s, allVariantSets, stepKg)
            val matches = active != null && active.points.any { s.setId in it.bucketSetIds }
            val loadStr = s.load?.takeIf { it > 0.0 }?.let {
                LoadBucket.formatLoad(LoadBucket.displayLoad(listOf(it to s.units), displayUnits, LoadBucket.key(it, s.units, stepKg), stepKg), displayUnits)
            } ?: "Weight not logged"
            val repCount = s.effectiveRepCount()
            val effortStr = s.userRpe?.let { " · ${formatShortReserve(it)}" }.orEmpty()
            val summary = if (s.load != null && s.load > 0.0 && repCount > 0) {
                "Latest set · $loadStr × $repCount$effortStr"
            } else if (repCount > 0) {
                "Latest set · $repCount ${repWord(repCount)} · $loadStr$effortStr"
            } else {
                "Latest set · $loadStr"
            }
            val detail = when {
                matches && active.kind == BenchmarkKind.WEIGHT_FOR_REPS && active.points.size >= 2 -> {
                    val prev = active.points[active.points.lastIndex - 1]
                    val cur = active.points.last()
                    val diff = cur.value - prev.value
                    when {
                        abs(diff) < 0.05 -> "Same weight as the previous matching day."
                        diff > 0.0 -> "${LoadBucket.formatLoad(diff, displayUnits)} above the previous matching day."
                        else -> "${LoadBucket.formatLoad(abs(diff), displayUnits)} below the previous matching day."
                    }
                }
                !matches && active != null && firstRecorded ->
                    "First recorded set at $loadStr × $repCount in saved history. Shown separately from ${active.title.lowercase(Locale.US)}."
                !matches && active != null && !s.isMeasuredSpeed ->
                    "Rep count only (speed unavailable). Shown separately from ${active.title.lowercase(Locale.US)}."
                !matches && active != null && s.userRpe == null ->
                    "Effort not rated. Shown separately from ${active.title.lowercase(Locale.US)}."
                !matches && active != null ->
                    "Shown separately from ${active.title.lowercase(Locale.US)}."
                else -> null
            }
            LatestSetStatus(s, matches, firstRecorded, summary, detail)
        }

        val singleDaySummary = if (active == null) {
            val distinctDays = eligibleWork.map { StrengthEstimator.dayStartMs(it.createdAtMs, timeZone) }.distinct().size
            when {
                validWindow.isEmpty() -> null
                eligibleWork.isEmpty() -> "No comparable weighted sets in this date range."
                distinctDays == 1 -> "One training day in this date range. Add another matching day to chart changes over time."
                else -> "Weight, reps or reported effort differed across days. Repeat a matching set when it fits your plan."
            }
        } else {
            null
        }

        return TrendsBenchmarkSelection(
            active = active,
            allCandidates = ordered,
            latestSet = latestStatus,
            singleDaySummary = singleDaySummary
        )
    }

    /**
     * Compresses long series deterministically (ISO week, then calendar month) without dropping any
     * underlying set IDs, avoiding artificial `takeLast(8)` truncation on multi-year history.
     */
    fun aggregateForChart(
        points: List<BenchmarkPoint>,
        maxPoints: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<BenchmarkPoint> {
        if (points.size <= maxPoints) return points
        val zone = timeZone.toZoneId()
        val weekFields = WeekFields.ISO
        fun reduce(grouped: Map<Long, List<BenchmarkPoint>>): List<BenchmarkPoint> =
            grouped.toSortedMap().values.map { bucket ->
                val last = bucket.last()
                val avgVal = bucket.map { it.value }.average()
                val lows = bucket.mapNotNull { it.lowValue }
                val highs = bucket.mapNotNull { it.highValue }
                last.copy(
                    value = round(avgVal * 100.0) / 100.0,
                    lowValue = if (lows.isNotEmpty()) round(lows.average() * 100.0) / 100.0 else null,
                    highValue = if (highs.isNotEmpty()) round(highs.average() * 100.0) / 100.0 else null,
                    bucketSetIds = bucket.flatMap { it.bucketSetIds }.distinct()
                )
            }

        val weekly = reduce(
            points.groupBy { pt ->
                val d = Instant.ofEpochMilli(pt.dayStartMs).atZone(zone).toLocalDate()
                d.get(weekFields.weekBasedYear()) * 100L + d.get(weekFields.weekOfWeekBasedYear())
            }
        )
        if (weekly.size <= maxPoints) return weekly

        return reduce(
            points.groupBy { pt ->
                val d = Instant.ofEpochMilli(pt.dayStartMs).atZone(zone).toLocalDate()
                d.year * 100L + d.monthValue
            }
        )
    }

    private fun SetVbtAndTechniqueSummary.effectiveRepCount(): Int =
        if (countedRepCount > 0) countedRepCount else countOnlyReps

    private fun repWord(n: Int): String = if (n == 1) "rep" else "reps"

    private fun formatCompact(v: Double): String =
        if (abs(v - round(v)) < 1e-6) round(v).toLong().toString() else String.format(Locale.US, "%.1f", v)

    internal fun formatEffortMatch(rpe: Double, rir: Double): String =
        if (rpe >= 10.0) "0 RIR (RPE 10)"
        else "${formatCompact(rir)} RIR (RPE ${RpeScale.chipLabel(rpe)})"

    private fun formatShortReserve(rpe: Double): String = when {
        rpe <= RpeScale.WARM_UP_RPE -> "Easy"
        rpe >= 10.0 -> "0 reps left"
        rpe >= 9.5 -> "0–1 rep left"
        else -> {
            val rir = RpeScale.repsInReserve(rpe)
            val word = if (abs(rir - 1.0) < 1e-6) "rep" else "reps"
            "${formatCompact(rir)} $word left"
        }
    }
}
