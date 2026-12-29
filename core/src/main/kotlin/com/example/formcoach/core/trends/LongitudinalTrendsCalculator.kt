package com.example.formcoach.core.trends

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.rules.FaultDisplayNames
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * PRD Section 11 (History & Trends) & Appendix D (VBT):
 * Pure-Kotlin VBT & longitudinal technique trend engine with zero Android dependencies (TEST-4).
 */
@Serializable
enum class TrendDateRange(val label: String, val maxAgeDays: Long?) {
    DAYS_30("30D", 30L),
    DAYS_90("90D", 90L),
    DAYS_180("6M", 180L),
    DAYS_365("1Y", 365L),
    ALL_TIME("All", null);

    companion object {
        val DEFAULT_TRENDS: TrendDateRange = DAYS_90
        fun parseOrDefault(raw: String?, fallback: TrendDateRange = DEFAULT_TRENDS): TrendDateRange =
            raw?.let { runCatching { valueOf(it) }.getOrNull() } ?: fallback
    }
}

@Serializable
enum class VbtIntensityZone(val label: String) {
    SPEED("Speed (>0.75 m/s)"),
    STRENGTH_SPEED("Strength-Speed (0.50–0.75)"),
    HEAVY_STRENGTH("Heavy Strength (0.30–0.50)"),
    MAXIMAL_GRIND("Maximal (<0.30 m/s)")
}

@Serializable
enum class VbtFatigueZone(val label: String) {
    POWER_LOW_FATIGUE("Power (<10% loss)"),
    STRENGTH_SWEET_SPOT("Strength (10–20% loss)"),
    HYPERTROPHY_VOLUME("Hypertrophy (20–35% loss)"),
    HIGH_FATIGUE_GRIND("High Fatigue (>35% loss)")
}

@Serializable
data class TrendRepInput(
    val repIndex: Int,
    val counted: Boolean,
    val isReference: Boolean = false,
    val meanVelocityMpS: Double,
    val peakVelocityMpS: Double,
    val romCm: Double,
    val maxBarDeviationCm: Double,
    val eccentricSec: Double = 0.0,
    val bottomDwellSec: Double = 0.0,
    val concentricSec: Double = 0.0,
    val squatDepthRelativeToKneeCm: Double? = null,
    val faultIdsWithSeverities: List<Pair<String, Int>> = emptyList(),
    /** M_UX2: fault IDs recorded as not evaluated on this rep (uppercase, e.g. `SQ-1`, `DL-7`). */
    val notEvaluatedFaultIds: Set<String> = emptySet()
)

@Serializable
data class TrendSetInput(
    val setId: Long,
    val sessionId: Long,
    val createdAtMs: Long,
    val liftType: LiftType,
    val variant: LiftVariant,
    val load: Double? = null,
    val units: LoadUnits = LoadUnits.KG,
    val reps: List<TrendRepInput>,
    /** Lifter's one-tap "How hard was that set?" rating (RIR-based RPE), if logged. */
    val userRpe: Double? = null,
    /** M_UX2: provenance used internally for speed-series compatibility (never exposed as UI toggle). */
    val analysisSource: SetAnalysisSource = SetAnalysisSource.MEASURED,
    val countOnlyReps: Int = 0,
    /** M_UX2 / ADR 22: non-null when a single differing AI variation awaits Keep/Switch confirmation. */
    val aiSuggestedVariant: String? = null,
    val variantUserSelected: Boolean = false,
    /** M_UX2 / ADR 22: false when stored `variant` did not parse to a known `LiftVariant`. */
    val variantValid: Boolean = true,
    val rawVariantLabel: String? = null,
    val isTempo: Boolean = false
) {
    val isPendingVariationConfirmation: Boolean
        get() = !aiSuggestedVariant.isNullOrBlank() || !variantValid

    val isMeasuredSpeedSource: Boolean
        get() = analysisSource == SetAnalysisSource.MEASURED || analysisSource == SetAnalysisSource.PLATE_TRACKED
}

@Serializable
data class RepVbtSummary(
    val repIndex: Int,
    val isBestRep: Boolean,
    val isReferenceRep: Boolean,
    val meanVelocityMpS: Double,
    val peakVelocityMpS: Double,
    val velocityDropFromBestPct: Double,
    val velocityDropFromFirstPct: Double = 0.0,
    val grindRatioPeakToMean: Double,
    val eccentricSec: Double,
    val bottomDwellSec: Double,
    val concentricSec: Double,
    val romCm: Double,
    val romDeltaFromFirstCm: Double = 0.0,
    val maxBarDeviationCm: Double,
    val squatDepthRelativeToKneeCm: Double?,
    val faultIds: List<String>,
    val maxSeverity: Int
)

@Serializable
data class SetVbtAndTechniqueSummary(
    val setId: Long,
    val sessionId: Long,
    val createdAtMs: Long,
    val liftType: LiftType,
    val variant: LiftVariant,
    val load: Double?,
    val units: LoadUnits,
    val countedRepCount: Int,
    val cleanRepCount: Int,
    val minorFaultRepCount: Int,
    val severeFaultRepCount: Int,
    val firstRepVelocityMpS: Double,
    val bestRepVelocityMpS: Double,
    val bestRepIndex: Int,
    val meanSetVelocityMpS: Double,
    val lastRepVelocityMpS: Double,
    val peakSetVelocityMpS: Double,
    val meanPeakVelocityMpS: Double = 0.0,
    val secondRepGroovedFaster: Boolean,
    val velocityLossPct: Double,
    val firstToLastDropPct: Double = 0.0,
    val meanConcentricSec: Double = 0.0,
    val lastRepConcentricSec: Double = 0.0,
    val meanRomCm: Double = 0.0,
    val romRangeSpreadCm: Double = 0.0,
    val mvtThresholdMpS: Double,
    val mvtReserveMpS: Double,
    val estimatedRirLabel: String,
    val maxGrindRatio: Double,
    val intensityZone: VbtIntensityZone,
    val fatigueZone: VbtFatigueZone,
    val meanBarDeviationCm: Double,
    val maxBarDeviationCm: Double,
    val squatMeanDepthCm: Double?,
    val squatMinDepthCm: Double?,
    val squatMaxDepthCm: Double?,
    val squatDepthStdDevCm: Double?,
    val faultCountsById: Map<String, Int>,
    val repBreakdown: List<RepVbtSummary>,
    val userRpe: Double? = null,
    /** M_UX2: null on single-rep or unmeasured sets (never phantom `0%`). */
    val velocityLossPctOrNull: Double? = null,
    val analysisSource: SetAnalysisSource = SetAnalysisSource.MEASURED,
    val isMeasuredSpeed: Boolean = true,
    val hasEvaluatedChecks: Boolean = true,
    /** Fault IDs absent from evaluation on EVERY counted rep of this set. */
    val uncheckedFaultIds: Set<String> = emptySet(),
    val countOnlyReps: Int = 0,
    val isPendingVariationConfirmation: Boolean = false,
    val isTempo: Boolean = false
)

@Serializable
data class RecurringFaultFrequency(
    val faultId: String,
    val displayTitle: String,
    val affectedRepCount: Int,
    val affectedSetCount: Int,
    val checkedSetCount: Int = affectedSetCount
)

@Serializable
data class LongitudinalTrendReport(
    val liftFilter: LiftType?,
    val variantFilter: LiftVariant? = null,
    val dateRange: TrendDateRange,
    val minLoadFilter: Double?,
    val maxLoadFilter: Double?,
    val chronologicalSets: List<SetVbtAndTechniqueSummary>,
    val reverseChronologicalSets: List<SetVbtAndTechniqueSummary>,
    val overallCleanRepRatePct: Double,
    val cleanRepRateDeltaPct: Double?,
    val meanSetAvgVelocityMpS: Double = 0.0,
    val meanBestVelocityMpS: Double,
    val meanPeakVelocityMpS: Double = 0.0,
    val bestVelocityDeltaMpS: Double?,
    val meanVelocityLossPct: Double,
    val meanConcentricSec: Double = 0.0,
    val meanRomCm: Double = 0.0,
    val meanRomSpreadCm: Double = 0.0,
    val meanBarDriftCm: Double,
    val barDriftDeltaCm: Double?,
    val squatOverallMeanDepthCm: Double?,
    val squatOverallDepthStdDevCm: Double?,
    val topRecurringFaults: List<RecurringFaultFrequency>,
    /** Single-variation scope only (never mixes e.g. SSB with straight-bar squats). */
    val e1rmTrend: List<E1rmDayPoint> = emptyList(),
    val sameLoadSpeedTrend: List<SameLoadSpeedSeries> = emptyList(),
    val rpeSpeedTable: List<RpeSpeedRow> = emptyList(),
    val personalRpeModel: PersonalRpeModel? = null,
    /** M_UX2 (ADR 22): e1RM trend split strictly by estimation method (never mixed on one line). */
    val e1rmTrendByMethod: Map<E1rmMethod, List<E1rmDayPoint>> = emptyMap(),
    /** M_UX2 (ADR 22): number of sets excluded from Trends awaiting variation confirmation. */
    val pendingConfirmationSetCount: Int = 0,
    val rpeCalibrationScopeLabel: String = "All-time ratings for this variation (independent of date range)"
)

object LongitudinalTrendsCalculator {

    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val MILLIS_PER_DAY = 86_400_000L
    private const val LB_TO_KG = 0.45359237

    fun parseDurationsJson(durationsJson: String): Triple<Double, Double, Double> {
        val obj = runCatching { lenientJson.parseToJsonElement(durationsJson) as? JsonObject }.getOrNull()
            ?: return Triple(0.0, 0.0, 0.0)
        val ecc = obj["eccentricSec"]?.jsonPrimitive?.doubleOrNull
            ?: obj["eccentric_s"]?.jsonPrimitive?.doubleOrNull
            ?: 0.0
        val dwell = obj["bottomDwellSec"]?.jsonPrimitive?.doubleOrNull
            ?: obj["bottom_dwell_s"]?.jsonPrimitive?.doubleOrNull
            ?: 0.0
        val conc = obj["concentricSec"]?.jsonPrimitive?.doubleOrNull
            ?: obj["concentric_s"]?.jsonPrimitive?.doubleOrNull
            ?: 0.0
        return Triple(ecc, dwell, conc)
    }

    fun parseSquatDepthFromAnglesJson(anglesJson: String): Double? {
        val obj = runCatching { lenientJson.parseToJsonElement(anglesJson) as? JsonObject }.getOrNull()
            ?: return null
        return obj["squatDepthRelativeToKneeCm"]?.jsonPrimitive?.doubleOrNull
            ?: obj["squat_depth_relative_to_knee_cm"]?.jsonPrimitive?.doubleOrNull
    }

    /** M_UX2: parses `RepEntity.notEvaluatedJson` (`["SQ-1:depth_not_measured", ...]` or object array). */
    fun parseNotEvaluatedFaultIds(notEvaluatedJson: String): Set<String> {
        if (notEvaluatedJson.isBlank()) return emptySet()
        val arr = runCatching { lenientJson.parseToJsonElement(notEvaluatedJson) as? JsonArray }.getOrNull()
            ?: return emptySet()
        val out = linkedSetOf<String>()
        for (el in arr) {
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.substringBefore(':')?.trim()?.uppercase()
                    ?.takeIf { it.isNotEmpty() }?.let { out += it }
                is JsonObject -> (el["faultId"] ?: el["id"])?.jsonPrimitive?.contentOrNull
                    ?.substringBefore(':')?.trim()?.uppercase()
                    ?.takeIf { it.isNotEmpty() }?.let { out += it }
                else -> Unit
            }
        }
        return out
    }

    fun classifyIntensityZone(bestVelocityMpS: Double): VbtIntensityZone = when {
        bestVelocityMpS >= 0.75 -> VbtIntensityZone.SPEED
        bestVelocityMpS >= 0.50 -> VbtIntensityZone.STRENGTH_SPEED
        bestVelocityMpS >= 0.30 -> VbtIntensityZone.HEAVY_STRENGTH
        else -> VbtIntensityZone.MAXIMAL_GRIND
    }

    fun classifyFatigueZone(velocityLossPct: Double): VbtFatigueZone = when {
        velocityLossPct < 10.0 -> VbtFatigueZone.POWER_LOW_FATIGUE
        velocityLossPct <= 20.0 -> VbtFatigueZone.STRENGTH_SWEET_SPOT
        velocityLossPct <= 35.0 -> VbtFatigueZone.HYPERTROPHY_VOLUME
        else -> VbtFatigueZone.HIGH_FATIGUE_GRIND
    }

    fun estimateRirFromMvtReserve(mvtReserveMpS: Double): String = when {
        mvtReserveMpS <= 0.05 -> "0–1 RIR (Maximal)"
        mvtReserveMpS <= 0.12 -> "1–2 RIR (Hard)"
        mvtReserveMpS <= 0.22 -> "2–3 RIR (Solid)"
        else -> "3+ RIR (Submaximal)"
    }

    fun summarizeSet(
        input: TrendSetInput,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SetVbtAndTechniqueSummary {
        val counted = if (input.isMeasuredSpeedSource) {
            input.reps.filter { it.counted }.sortedBy { it.repIndex }
        } else {
            emptyList()
        }
        val mvt = thresholds.mvtForLift(input.liftType)
        if (counted.isEmpty()) {
            return SetVbtAndTechniqueSummary(
                setId = input.setId,
                sessionId = input.sessionId,
                createdAtMs = input.createdAtMs,
                liftType = input.liftType,
                variant = input.variant,
                load = input.load,
                units = input.units,
                countedRepCount = 0,
                cleanRepCount = 0,
                minorFaultRepCount = 0,
                severeFaultRepCount = 0,
                firstRepVelocityMpS = 0.0,
                bestRepVelocityMpS = 0.0,
                bestRepIndex = 0,
                meanSetVelocityMpS = 0.0,
                lastRepVelocityMpS = 0.0,
                peakSetVelocityMpS = 0.0,
                secondRepGroovedFaster = false,
                velocityLossPct = 0.0,
                mvtThresholdMpS = mvt,
                mvtReserveMpS = 0.0,
                estimatedRirLabel = "No counted reps",
                maxGrindRatio = 1.0,
                intensityZone = VbtIntensityZone.MAXIMAL_GRIND,
                fatigueZone = VbtFatigueZone.POWER_LOW_FATIGUE,
                meanBarDeviationCm = 0.0,
                maxBarDeviationCm = 0.0,
                squatMeanDepthCm = null,
                squatMinDepthCm = null,
                squatMaxDepthCm = null,
                squatDepthStdDevCm = null,
                faultCountsById = emptyMap(),
                repBreakdown = emptyList(),
                userRpe = input.userRpe,
                velocityLossPctOrNull = null,
                analysisSource = input.analysisSource,
                isMeasuredSpeed = false,
                hasEvaluatedChecks = false,
                uncheckedFaultIds = setOf("ALL"),
                countOnlyReps = input.countOnlyReps,
                isPendingVariationConfirmation = input.isPendingVariationConfirmation,
                isTempo = input.isTempo
            )
        }

        val bestRep = counted.maxBy { it.meanVelocityMpS }
        val bestVel = bestRep.meanVelocityMpS
        val firstVel = counted.first().meanVelocityMpS
        val firstRom = counted.first().romCm
        val lastVel = counted.last().meanVelocityMpS
        val meanVel = counted.sumOf { it.meanVelocityMpS } / counted.size
        val peakVel = counted.maxOf { it.peakVelocityMpS }
        val meanPeakVel = counted.sumOf { it.peakVelocityMpS } / counted.size
        val meanConcSec = counted.sumOf { it.concentricSec } / counted.size
        val lastConcSec = counted.last().concentricSec
        val meanRom = counted.sumOf { it.romCm } / counted.size
        val romSpread = if (counted.size >= 2) {
            (counted.maxOf { it.romCm } - counted.minOf { it.romCm }).coerceAtLeast(0.0)
        } else {
            0.0
        }
        val secondGrooved = counted.size >= 2 && counted[1].meanVelocityMpS > firstVel + 0.02

        val velLossPctOrNull: Double? = if (bestVel > 0.01 && counted.size >= 2) {
            (((bestVel - lastVel).coerceAtLeast(0.0)) / bestVel) * 100.0
        } else {
            null
        }
        val velLossPct = velLossPctOrNull ?: 0.0
        val firstToLastDrop = if (firstVel > 0.01 && counted.size >= 2) {
            ((firstVel - lastVel) / firstVel) * 100.0
        } else {
            0.0
        }
        val mvtReserve = lastVel - mvt

        var cleanCount = 0
        var minorCount = 0
        var severeCount = 0
        val faultCounts = linkedMapOf<String, Int>()

        val repSummaries = counted.map { r ->
            // Exclude set-level informational velocity-loss advisories (severity 0) from per-rep fault counts
            val realFaults = r.faultIdsWithSeverities.filter { it.second >= 1 }
            val maxSev = realFaults.maxOfOrNull { it.second } ?: 0
            val allSkippedOnRep = "ALL" in r.notEvaluatedFaultIds
            when {
                maxSev == 0 && !allSkippedOnRep -> cleanCount += 1
                maxSev >= 3 -> severeCount += 1
                maxSev >= 1 -> minorCount += 1
            }
            for ((fid, _) in realFaults.distinctBy { it.first }) {
                faultCounts[fid] = (faultCounts[fid] ?: 0) + 1
            }

            val dropPct = if (bestVel > 0.01) {
                (((bestVel - r.meanVelocityMpS).coerceAtLeast(0.0)) / bestVel) * 100.0
            } else {
                0.0
            }
            val dropFromFirstPct = if (firstVel > 0.01) {
                ((firstVel - r.meanVelocityMpS) / firstVel) * 100.0
            } else {
                0.0
            }
            val grindRatio = if (r.meanVelocityMpS > 0.02) {
                r.peakVelocityMpS / r.meanVelocityMpS
            } else {
                1.0
            }

            RepVbtSummary(
                repIndex = r.repIndex,
                isBestRep = r.repIndex == bestRep.repIndex,
                isReferenceRep = r.isReference,
                meanVelocityMpS = r.meanVelocityMpS,
                peakVelocityMpS = r.peakVelocityMpS,
                velocityDropFromBestPct = dropPct,
                velocityDropFromFirstPct = dropFromFirstPct,
                grindRatioPeakToMean = grindRatio,
                eccentricSec = r.eccentricSec,
                bottomDwellSec = r.bottomDwellSec,
                concentricSec = r.concentricSec,
                romCm = r.romCm,
                romDeltaFromFirstCm = r.romCm - firstRom,
                maxBarDeviationCm = r.maxBarDeviationCm,
                squatDepthRelativeToKneeCm = r.squatDepthRelativeToKneeCm,
                faultIds = realFaults.map { it.first }.distinct(),
                maxSeverity = maxSev
            )
        }

        val depths = if (input.liftType == LiftType.BACK_SQUAT) {
            counted.mapNotNull { it.squatDepthRelativeToKneeCm }
        } else {
            emptyList()
        }
        val squatMean = depths.takeIf { it.isNotEmpty() }?.average()
        val squatMin = depths.minOrNull()
        val squatMax = depths.maxOrNull()
        val squatStdDev = if (depths.size >= 2 && squatMean != null) {
            sqrt(depths.sumOf { d -> (d - squatMean) * (d - squatMean) } / depths.size)
        } else if (depths.size == 1) {
            0.0
        } else {
            null
        }
        val uncheckedFaults: Set<String> = counted
            .map { it.notEvaluatedFaultIds }
            .reduce { acc, set -> acc intersect set }
        val hasEvaluated = "ALL" !in uncheckedFaults

        return SetVbtAndTechniqueSummary(
            setId = input.setId,
            sessionId = input.sessionId,
            createdAtMs = input.createdAtMs,
            liftType = input.liftType,
            variant = input.variant,
            load = input.load,
            units = input.units,
            countedRepCount = counted.size,
            cleanRepCount = cleanCount,
            minorFaultRepCount = minorCount,
            severeFaultRepCount = severeCount,
            firstRepVelocityMpS = firstVel,
            bestRepVelocityMpS = bestVel,
            bestRepIndex = bestRep.repIndex,
            meanSetVelocityMpS = meanVel,
            lastRepVelocityMpS = lastVel,
            peakSetVelocityMpS = peakVel,
            meanPeakVelocityMpS = meanPeakVel,
            secondRepGroovedFaster = secondGrooved,
            velocityLossPct = velLossPct,
            firstToLastDropPct = firstToLastDrop,
            meanConcentricSec = meanConcSec,
            lastRepConcentricSec = lastConcSec,
            meanRomCm = meanRom,
            romRangeSpreadCm = romSpread,
            mvtThresholdMpS = mvt,
            mvtReserveMpS = mvtReserve,
            estimatedRirLabel = estimateRirFromMvtReserve(mvtReserve),
            maxGrindRatio = repSummaries.maxOf { it.grindRatioPeakToMean },
            intensityZone = classifyIntensityZone(bestVel),
            fatigueZone = classifyFatigueZone(velLossPct),
            meanBarDeviationCm = counted.sumOf { abs(it.maxBarDeviationCm) } / counted.size,
            maxBarDeviationCm = counted.maxOf { abs(it.maxBarDeviationCm) },
            squatMeanDepthCm = squatMean,
            squatMinDepthCm = squatMin,
            squatMaxDepthCm = squatMax,
            squatDepthStdDevCm = squatStdDev,
            faultCountsById = faultCounts,
            repBreakdown = repSummaries,
            userRpe = input.userRpe,
            velocityLossPctOrNull = velLossPctOrNull,
            analysisSource = input.analysisSource,
            isMeasuredSpeed = bestVel > 0.0,
            hasEvaluatedChecks = hasEvaluated,
            uncheckedFaultIds = uncheckedFaults,
            countOnlyReps = input.countOnlyReps,
            isPendingVariationConfirmation = input.isPendingVariationConfirmation,
            isTempo = input.isTempo
        )
    }

    fun normalizeLoadToUnit(load: Double, sourceUnits: LoadUnits, targetUnits: LoadUnits): Double {
        if (sourceUnits == targetUnits) return load
        return if (sourceUnits == LoadUnits.LB && targetUnits == LoadUnits.KG) {
            load * LB_TO_KG
        } else {
            load / LB_TO_KG
        }
    }

    fun buildReport(
        sets: List<TrendSetInput>,
        nowMs: Long,
        liftFilter: LiftType? = null,
        dateRange: TrendDateRange = TrendDateRange.DEFAULT_TRENDS,
        minLoadFilter: Double? = null,
        maxLoadFilter: Double? = null,
        filterUnits: LoadUnits = LoadUnits.KG,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        variantFilter: LiftVariant? = null,
        timeZone: TimeZone = TimeZone.getDefault()
    ): LongitudinalTrendReport {
        val cutoffMs = dateRange.maxAgeDays?.let { nowMs - it * MILLIS_PER_DAY }
        val pendingCount = sets.count { s ->
            s.isPendingVariationConfirmation &&
                (liftFilter == null || s.liftType == liftFilter) &&
                (variantFilter == null || !s.variantValid || s.variant == variantFilter) &&
                (cutoffMs == null || s.createdAtMs >= cutoffMs)
        }
        val matchingInputs = sets.filter { s ->
            if (s.isPendingVariationConfirmation || !s.isMeasuredSpeedSource) return@filter false
            val liftOk = (liftFilter == null || s.liftType == liftFilter) &&
                (variantFilter == null || s.variant == variantFilter)
            val dateOk = cutoffMs == null || s.createdAtMs >= cutoffMs
            val loadOk = if (minLoadFilter == null && maxLoadFilter == null) {
                true
            } else {
                val rawLoad = s.load
                if (rawLoad == null || rawLoad <= 0.0) {
                    false
                } else {
                    val norm = normalizeLoadToUnit(rawLoad, s.units, filterUnits)
                    val minOk = minLoadFilter == null || norm >= minLoadFilter - 0.25
                    val maxOk = maxLoadFilter == null || norm <= maxLoadFilter + 0.25
                    minOk && maxOk
                }
            }
            liftOk && dateOk && loadOk
        }

        val summariesChrono = matchingInputs
            .map { summarizeSet(it, thresholds) }
            .filter { it.countedRepCount > 0 }
            .sortedBy { it.createdAtMs }

        val totalReps = summariesChrono.sumOf { it.countedRepCount }
        val totalClean = summariesChrono.sumOf { it.cleanRepCount }
        val cleanRatePct = if (totalReps > 0) (totalClean * 100.0) / totalReps else 0.0

        val meanSetAvgVel = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.meanSetVelocityMpS } / summariesChrono.size
        } else 0.0

        val meanBestVel = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.bestRepVelocityMpS } / summariesChrono.size
        } else 0.0

        val meanPeakVel = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.peakSetVelocityMpS } / summariesChrono.size
        } else 0.0

        val meanVelLoss = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.velocityLossPct } / summariesChrono.size
        } else 0.0

        val meanConcSec = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.meanConcentricSec } / summariesChrono.size
        } else 0.0

        val meanRomCm = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.meanRomCm } / summariesChrono.size
        } else 0.0

        val meanRomSpread = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.romRangeSpreadCm } / summariesChrono.size
        } else 0.0

        val meanDrift = if (summariesChrono.isNotEmpty()) {
            summariesChrono.sumOf { it.meanBarDeviationCm } / summariesChrono.size
        } else 0.0

        // Period-over-period delta (second half vs. first half when >= 2 sets exist)
        var cleanDelta: Double? = null
        var bestVelDelta: Double? = null
        var driftDelta: Double? = null
        if (summariesChrono.size >= 2) {
            val splitIdx = summariesChrono.size / 2
            val earlier = summariesChrono.subList(0, splitIdx)
            val recent = summariesChrono.subList(splitIdx, summariesChrono.size)
            val earlyReps = max(1, earlier.sumOf { it.countedRepCount })
            val recentReps = max(1, recent.sumOf { it.countedRepCount })
            val earlyCleanPct = (earlier.sumOf { it.cleanRepCount } * 100.0) / earlyReps
            val recentCleanPct = (recent.sumOf { it.cleanRepCount } * 100.0) / recentReps
            cleanDelta = recentCleanPct - earlyCleanPct
            bestVelDelta = (recent.sumOf { it.bestRepVelocityMpS } / recent.size) -
                (earlier.sumOf { it.bestRepVelocityMpS } / earlier.size)
            driftDelta = (recent.sumOf { it.meanBarDeviationCm } / recent.size) -
                (earlier.sumOf { it.meanBarDeviationCm } / earlier.size)
        }

        val squatDepthMeans = summariesChrono.mapNotNull { it.squatMeanDepthCm }
        val squatOverallMean = squatDepthMeans.takeIf { it.isNotEmpty() }?.average()
        val squatOverallStdDev = if (squatDepthMeans.size >= 2 && squatOverallMean != null) {
            sqrt(squatDepthMeans.sumOf { d -> (d - squatOverallMean) * (d - squatOverallMean) } / squatDepthMeans.size)
        } else {
            summariesChrono.firstOrNull()?.squatDepthStdDevCm
        }

        val faultRepTotals = linkedMapOf<String, Int>()
        val faultSetTotals = linkedMapOf<String, Int>()
        for (s in summariesChrono) {
            for ((fid, cnt) in s.faultCountsById) {
                faultRepTotals[fid] = (faultRepTotals[fid] ?: 0) + cnt
                faultSetTotals[fid] = (faultSetTotals[fid] ?: 0) + 1
            }
        }
        val recurring = faultRepTotals.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { (fid, repCnt) ->
                val norm = fid.trim().uppercase()
                val affected = faultSetTotals[fid] ?: 1
                val checked = summariesChrono.count { s ->
                    (s.faultCountsById[fid] ?: 0) > 0 || (s.hasEvaluatedChecks && norm !in s.uncheckedFaultIds)
                }.coerceAtLeast(affected)
                RecurringFaultFrequency(
                    faultId = fid,
                    displayTitle = FaultDisplayNames.directionalTitleFor(fid),
                    affectedRepCount = repCnt,
                    affectedSetCount = affected,
                    checkedSetCount = checked
                )
            }

        // Variation-scoped strength & effort analytics (estimated max, same-weight speed, personal RPE model).
        val scopeVariant: LiftVariant? = variantFilter ?: summariesChrono.map { it.variant }.distinct().singleOrNull()
        val allTimeVariantSummaries = if (scopeVariant != null) {
            sets.filter { !it.isPendingVariationConfirmation && it.isMeasuredSpeedSource && it.variant == scopeVariant }
                .map { summarizeSet(it, thresholds) }
                .filter { it.countedRepCount > 0 && it.isMeasuredSpeed }
                .sortedBy { it.createdAtMs }
        } else {
            emptyList()
        }
        val rpeSource = if (scopeVariant != null) {
            PersonalRpeCalibrator.selectCompatibleSource(allTimeVariantSummaries, thresholds)
        } else {
            null
        }
        val compatibleRpeSummaries = if (rpeSource != null) {
            allTimeVariantSummaries.filter { it.analysisSource == rpeSource }
        } else {
            emptyList()
        }
        val scopedChrono = if (scopeVariant != null) summariesChrono.filter { it.variant == scopeVariant } else emptyList()
        val e1rmByMethod = StrengthEstimator.dailyTrendByMethod(scopedChrono, filterUnits, thresholds, timeZone)
        val primaryE1rm = e1rmByMethod[E1rmMethod.REPS_AND_RPE]
            ?: e1rmByMethod[E1rmMethod.LOAD_VELOCITY_PROFILE]
            ?: emptyList()

        return LongitudinalTrendReport(
            liftFilter = liftFilter,
            variantFilter = variantFilter,
            dateRange = dateRange,
            minLoadFilter = minLoadFilter,
            maxLoadFilter = maxLoadFilter,
            chronologicalSets = summariesChrono,
            reverseChronologicalSets = summariesChrono.asReversed(),
            overallCleanRepRatePct = cleanRatePct,
            cleanRepRateDeltaPct = cleanDelta,
            meanSetAvgVelocityMpS = meanSetAvgVel,
            meanBestVelocityMpS = meanBestVel,
            meanPeakVelocityMpS = meanPeakVel,
            bestVelocityDeltaMpS = bestVelDelta,
            meanVelocityLossPct = meanVelLoss,
            meanConcentricSec = meanConcSec,
            meanRomCm = meanRomCm,
            meanRomSpreadCm = meanRomSpread,
            meanBarDriftCm = meanDrift,
            barDriftDeltaCm = driftDelta,
            squatOverallMeanDepthCm = squatOverallMean,
            squatOverallDepthStdDevCm = squatOverallStdDev,
            topRecurringFaults = recurring,
            e1rmTrend = primaryE1rm,
            sameLoadSpeedTrend = StrengthEstimator.sameLoadSpeedTrend(
                sets = scopedChrono,
                displayUnits = filterUnits,
                thresholds = thresholds,
                timeZone = timeZone
            ),
            rpeSpeedTable = PersonalRpeCalibrator.speedTable(compatibleRpeSummaries, thresholds),
            personalRpeModel = if (scopeVariant != null) PersonalRpeCalibrator.build(compatibleRpeSummaries, thresholds) else null,
            e1rmTrendByMethod = e1rmByMethod,
            pendingConfirmationSetCount = pendingCount
        )
    }
}
