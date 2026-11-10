package com.example.formcoach.core.eval

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.KinematicSetPayload
import com.example.formcoach.core.rules.RulesEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * PRD Section 15.1 (DEV-7, DEV-8) & Section 19 (M1 Evaluation Protocol):
 * Pure-Kotlin ground-truth labeling models, JSONL corpus manifest definitions,
 * and Section 19 (a)-(h) scoring and variant decision logic.
 */
@Serializable
enum class IssueJudgeVerdict {
    RIGHT,
    PARTIALLY_RIGHT,
    WRONG
}

@Serializable
data class GroundTruthRepLabel(
    val repNumber: Int,
    val faultIds: List<String>,
    val maxSeverity: Int,
    val primaryFaultClipSec: Double? = null,
    val isDeliberateExaggeratedFault: Boolean = false,
    val freeTextNote: String = ""
)

@Serializable
data class IssueEvaluationRating(
    val issueIndex: Int,
    val reportedFaultId: String,
    val verdict: IssueJudgeVerdict,
    val notes: String = ""
)

@Serializable
data class Section19SetScore(
    val setId: Long,
    val variantTag: String,
    // (a) Top-issue agreement: model #1 matches owner's #1 (or both clean)
    val topIssueAgreement: Boolean,
    // (b) Timestamp accuracy: returned range contains labeled instant + offset in sec
    val timestampContainsLabeledInstant: Boolean?,
    val meanTimestampOffsetSec: Double?,
    // (c) Fabrication count: issues judged WRONG or reported on clean set
    val fabricationCount: Int,
    // (d) Deliberate-fault recall: exaggerated faults caught (null if none in set)
    val deliberateFaultRecall: Double?,
    // (e) Visual-only precision & recall against owner's visual labels
    val visualOnlyPrecision: Double?,
    val visualOnlyRecall: Double?,
    // (f) Measured-vs-model disagreement count against kinematic JSON
    val measuredVsModelDisagreementCount: Int,
    // (g) Actionability (1-5)
    val actionabilityScore: Int,
    // (h) Cost and latency metrics
    val costUsd: Double,
    val timeToSummaryMs: Long,
    val timeToCompleteMs: Long,
    val promptTokenCount: Int = 0,
    val cachedTokenCount: Int = 0
)

@Serializable
data class CorpusVariantSummary(
    val variantTag: String,
    val setCount: Int,
    val topIssueAgreementRate: Double,
    val timestampContainmentRate: Double,
    val meanTimestampOffsetSec: Double,
    val fabricationsPerTenSets: Double,
    val deliberateFaultRecall: Double,
    val visualOnlyF1: Double,
    val meanDisagreementCount: Double,
    val meanActionability: Double,
    val meanCostUsd: Double,
    val meanTimeToSummaryMs: Long,
    val meanTimeToCompleteMs: Long,
    val cacheHitRate: Double,
    val meetsFabricationConstraint: Boolean,
    val compositeQualityScore: Double
)

@Serializable
data class CorpusBundleManifestEntry(
    val bundleVersion: Int = CURRENT_BUNDLE_VERSION,
    val bundleId: String,
    val createdAtEpochMs: Long,
    val setId: Long,
    val lift: String,
    val variant: String,
    val variantTag: String,
    val gcsTargetBucketUri: String,
    val trimmedClipRelativePath: String,
    val keyframeRelativePaths: List<String>,
    val landmarksRelativePath: String,
    val kinematicJsonRelativePath: String,
    val geminiRequestRelativePath: String,
    val geminiRawResponseRelativePath: String,
    val parsedReportRelativePath: String,
    val repLabelsRelativePath: String,
    val groundTruthLabels: List<GroundTruthRepLabel>,
    val issueRatings: List<IssueEvaluationRating>,
    val section19Score: Section19SetScore
) {
    companion object {
        const val CURRENT_BUNDLE_VERSION = 1
    }
}

object EvaluationScorer {

    private val jsonLineSerializer = Json {
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = false
    }

    fun scoreSet(
        setId: Long,
        variantTag: String,
        groundTruth: List<GroundTruthRepLabel>,
        report: CoachReportDto?,
        kinematics: KinematicSetPayload,
        issueRatings: List<IssueEvaluationRating>,
        actionabilityScore: Int,
        costUsd: Double,
        timeToSummaryMs: Long,
        timeToCompleteMs: Long,
        promptTokenCount: Int = 0,
        cachedTokenCount: Int = 0,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Section19SetScore {
        val allOwnerFaultsOrdered = groundTruth
            .sortedByDescending { it.maxSeverity }
            .flatMap { it.faultIds }
            .distinct()
        val ownerTopFault = allOwnerFaultsOrdered.firstOrNull()
        val modelIssues = report?.issues.orEmpty()
        val modelTopFault = modelIssues.firstOrNull()?.id

        // (a) Top-issue agreement
        val topAgreement = if (ownerTopFault == null && modelTopFault == null) {
            true
        } else {
            ownerTopFault != null && ownerTopFault == modelTopFault
        }

        // (b) Timestamp accuracy
        val labeledWithTimestamps = groundTruth.filter { it.primaryFaultClipSec != null && it.faultIds.isNotEmpty() }
        val tsChecks = labeledWithTimestamps.mapNotNull { gt ->
            val targetSec = gt.primaryFaultClipSec ?: return@mapNotNull null
            val matchingIssue = modelIssues.firstOrNull { issue ->
                issue.id in gt.faultIds || gt.repNumber in issue.reps
            } ?: return@mapNotNull null
            val ranges = matchingIssue.timestamps
            if (ranges.isEmpty()) return@mapNotNull null
            val contains = ranges.any { targetSec >= it.startSec && targetSec <= it.endSec }
            val minOffset = ranges.minOf { r ->
                when {
                    targetSec < r.startSec -> r.startSec - targetSec
                    targetSec > r.endSec -> targetSec - r.endSec
                    else -> 0.0
                }
            }
            contains to minOffset
        }
        val tsContains = if (tsChecks.isNotEmpty()) tsChecks.all { it.first } else null
        val meanTsOffset = if (tsChecks.isNotEmpty()) round3(tsChecks.map { it.second }.average()) else null

        // (c) Fabrication count
        val ownerFaultSet = allOwnerFaultsOrdered.toSet()
        val ratedWrong = issueRatings.count { it.verdict == IssueJudgeVerdict.WRONG }
        val unratedFabrications = if (issueRatings.isEmpty()) {
            modelIssues.count { it.id !in ownerFaultSet }
        } else {
            0
        }
        val fabrications = ratedWrong + unratedFabrications

        // (d) Deliberate-fault recall
        val deliberateFaultIds = groundTruth
            .filter { it.isDeliberateExaggeratedFault }
            .flatMap { it.faultIds }
            .distinct()
        val modelFaultSet = modelIssues.map { it.id }.toSet()
        val deliberateRecall = if (deliberateFaultIds.isNotEmpty()) {
            round3(deliberateFaultIds.count { it in modelFaultSet }.toDouble() / deliberateFaultIds.size)
        } else null

        // (e) Visual-only precision & recall
        val visualOwnerFaults = ownerFaultSet.intersect(RulesEngine.VISUAL_ONLY_FAULT_IDS)
        val visualModelFaults = modelFaultSet.intersect(RulesEngine.VISUAL_ONLY_FAULT_IDS)
        val truePosVisual = visualOwnerFaults.intersect(visualModelFaults).size
        val visualPrecision = if (visualModelFaults.isNotEmpty()) {
            round3(truePosVisual.toDouble() / visualModelFaults.size)
        } else null
        val visualRecall = if (visualOwnerFaults.isNotEmpty()) {
            round3(truePosVisual.toDouble() / visualOwnerFaults.size)
        } else null

        // (f) Measured-vs-model disagreement against kinematic JSON
        val measuredFlagsInSet = kinematics.reps.flatMap { rep -> rep.faultFlags.map { it.faultId } }.toSet()
        val hasExplicitDisagreementNote = !report?.disagreementWithMeasurements.isNullOrBlank()
        var disagreements = 0
        for (issue in modelIssues) {
            val isMeasuredCatalogFault = issue.id !in RulesEngine.VISUAL_ONLY_FAULT_IDS && issue.id != "other"
            if (isMeasuredCatalogFault && issue.id !in measuredFlagsInSet && !hasExplicitDisagreementNote) {
                disagreements += 1
            }
            if ((issue.id == "DL-7" || issue.id == "SQ-2") && !hasExplicitDisagreementNote) {
                val maxRatio = kinematics.reps.mapNotNull { it.hipVsShoulderRiseRatio }.maxOrNull()
                val limit = if (issue.id == "SQ-2") thresholds.sq2MaxHipShoulderRiseRatio else thresholds.dl7MaxHipShoulderRiseRatio
                if (maxRatio != null && maxRatio <= limit && issue.id in measuredFlagsInSet) {
                    disagreements += 1
                }
            }
        }

        return Section19SetScore(
            setId = setId,
            variantTag = variantTag,
            topIssueAgreement = topAgreement,
            timestampContainsLabeledInstant = tsContains,
            meanTimestampOffsetSec = meanTsOffset,
            fabricationCount = fabrications,
            deliberateFaultRecall = deliberateRecall,
            visualOnlyPrecision = visualPrecision,
            visualOnlyRecall = visualRecall,
            measuredVsModelDisagreementCount = disagreements,
            actionabilityScore = actionabilityScore.coerceIn(1, 5),
            costUsd = round4(costUsd),
            timeToSummaryMs = timeToSummaryMs,
            timeToCompleteMs = timeToCompleteMs,
            promptTokenCount = promptTokenCount,
            cachedTokenCount = cachedTokenCount
        )
    }

    /**
     * Aggregates per-set scores for a variant and evaluates the Section 19 decision rule:
     * maximize (a) + (d) + (e) subject to (c) <= 1.0 fabrication per 10 sets.
     */
    fun summarizeVariant(variantTag: String, scores: List<Section19SetScore>): CorpusVariantSummary {
        if (scores.isEmpty()) {
            return CorpusVariantSummary(
                variantTag = variantTag,
                setCount = 0,
                topIssueAgreementRate = 0.0,
                timestampContainmentRate = 0.0,
                meanTimestampOffsetSec = 0.0,
                fabricationsPerTenSets = 0.0,
                deliberateFaultRecall = 0.0,
                visualOnlyF1 = 0.0,
                meanDisagreementCount = 0.0,
                meanActionability = 0.0,
                meanCostUsd = 0.0,
                meanTimeToSummaryMs = 0L,
                meanTimeToCompleteMs = 0L,
                cacheHitRate = 0.0,
                meetsFabricationConstraint = true,
                compositeQualityScore = 0.0
            )
        }
        val n = scores.size.toDouble()
        val topRate = round3(scores.count { it.topIssueAgreement } / n)
        val tsNonNull = scores.mapNotNull { it.timestampContainsLabeledInstant }
        val tsRate = if (tsNonNull.isNotEmpty()) round3(tsNonNull.count { it } / tsNonNull.size.toDouble()) else 1.0
        val tsOffsets = scores.mapNotNull { it.meanTimestampOffsetSec }
        val meanTsOff = if (tsOffsets.isNotEmpty()) round3(tsOffsets.average()) else 0.0
        val fabPer10 = round3((scores.sumOf { it.fabricationCount } / n) * 10.0)
        val delibList = scores.mapNotNull { it.deliberateFaultRecall }
        val delibRecall = if (delibList.isNotEmpty()) round3(delibList.average()) else 1.0

        val visPrecList = scores.mapNotNull { it.visualOnlyPrecision }
        val visRecList = scores.mapNotNull { it.visualOnlyRecall }
        val p = if (visPrecList.isNotEmpty()) visPrecList.average() else 1.0
        val r = if (visRecList.isNotEmpty()) visRecList.average() else 1.0
        val visF1 = if (p + r > 0.0) round3(2.0 * p * r / (p + r)) else 0.0

        val totalPrompt = scores.sumOf { it.promptTokenCount }
        val totalCached = scores.sumOf { it.cachedTokenCount }
        val cacheRate = if (totalPrompt > 0) round3(totalCached.toDouble() / totalPrompt.toDouble()) else 0.0

        val meetsConstraint = fabPer10 <= 1.0
        val composite = round3(topRate + delibRecall + visF1)

        return CorpusVariantSummary(
            variantTag = variantTag,
            setCount = scores.size,
            topIssueAgreementRate = topRate,
            timestampContainmentRate = tsRate,
            meanTimestampOffsetSec = meanTsOff,
            fabricationsPerTenSets = fabPer10,
            deliberateFaultRecall = delibRecall,
            visualOnlyF1 = visF1,
            meanDisagreementCount = round3(scores.map { it.measuredVsModelDisagreementCount }.average()),
            meanActionability = round3(scores.map { it.actionabilityScore }.average()),
            meanCostUsd = round4(scores.map { it.costUsd }.average()),
            meanTimeToSummaryMs = scores.map { it.timeToSummaryMs }.average().toLong(),
            meanTimeToCompleteMs = scores.map { it.timeToCompleteMs }.average().toLong(),
            cacheHitRate = cacheRate,
            meetsFabricationConstraint = meetsConstraint,
            compositeQualityScore = composite
        )
    }

    fun selectBestVariant(summaries: List<CorpusVariantSummary>): CorpusVariantSummary? {
        val eligible = summaries.filter { it.meetsFabricationConstraint && it.setCount > 0 }
        return (eligible.ifEmpty { summaries.filter { it.setCount > 0 } })
            .maxByOrNull { it.compositeQualityScore }
    }

    fun toJsonLine(entry: CorpusBundleManifestEntry): String =
        jsonLineSerializer.encodeToString(CorpusBundleManifestEntry.serializer(), entry)

    fun fromJsonLine(line: String): CorpusBundleManifestEntry =
        jsonLineSerializer.decodeFromString(CorpusBundleManifestEntry.serializer(), line.trim())

    private fun round3(v: Double): Double = (v * 1000.0).roundToInt() / 1000.0
    private fun round4(v: Double): Double = (v * 10000.0).roundToInt() / 10000.0
}
