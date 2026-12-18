package com.example.formcoach.core.trends

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import java.util.Locale
import kotlin.math.max
import kotlinx.serialization.Serializable

/**
 * Per-set stored coaching debrief input (AI or rules-only) fed into [TrendsCoachingSummaryCalculator].
 * Keeps `core` free of Room/Android dependencies (TEST-4).
 */
@Serializable
data class SetCoachingReportInput(
    val setId: Long,
    val createdAtMs: Long,
    val mode: String,
    val positives: List<String> = emptyList(),
    val issues: List<CoachReportIssueDto> = emptyList()
)

@Serializable
data class TrendsFocusItem(
    val faultId: String,
    val title: String,
    val correctionCue: String,
    val context: String,
    val affectedSetCount: Int,
    val affectedRepCount: Int,
    val maxSeverity: Int
)

@Serializable
data class TrendsCoachingSummary(
    val setCount: Int,
    val totalRepCount: Int,
    val aiReviewedSetCount: Int,
    val whatYouDidWell: List<String>,
    val focusForNextSet: List<TrendsFocusItem>,
    val cleanSetFallbackCue: String? = null
)

/**
 * TRENDS-SUMMARY & CUE-8:
 * Aggregates high-level coaching feedback ("What You Did Well" and "Focus For Next Set")
 * across all sets of the active Trends scope (typically one exercise variation) using stored
 * AI reviews and on-device pose measurements — zero extra AI calls, zero invented claims (CUE-7).
 */
object TrendsCoachingSummaryCalculator {

    private val FATIGUE_ONLY_IDS: Set<String> = setOf("DL-13", "SQ-10", "BP-10", "OP-7")
    private val STOP_WORDS: Set<String> = setOf(
        "a", "an", "and", "at", "across", "all", "for", "from", "in", "into", "of",
        "on", "or", "rep", "reps", "set", "sets", "the", "throughout", "to", "with", "you", "your"
    )

    private data class MutableIssueAggregate(
        val groupKey: String,
        val faultId: String,
        var latestTitle: String,
        var latestAiCue: String?,
        var latestTimestampMs: Long,
        var maxSeverity: Int,
        val repsBySetId: MutableMap<Long, Int> = linkedMapOf()
    )

    private data class PositiveCluster(
        val tokens: Set<String>,
        var representativeText: String,
        var latestTimestampMs: Long,
        val setIds: MutableSet<Long> = linkedSetOf()
    )

    /**
     * DPT-4: [phoneMeasuresSquatDepth] is the depth switch ([ThresholdConfig.phoneMeasuresSquatDepth]). While it is
     * off the phone's "consistent squat depth" strength is not written: the sets were not checked for depth, or
     * were checked with the reading that is no longer trusted.
     */
    fun buildSummary(
        report: LongitudinalTrendReport,
        reportsBySetId: Map<Long, SetCoachingReportInput> = emptyMap(),
        phoneMeasuresSquatDepth: Boolean = ThresholdConfig.DEFAULTS.phoneMeasuresSquatDepth,
        phoneMeasuresSquatHeels: Boolean = ThresholdConfig.DEFAULTS.phoneMeasuresSquatHeels
    ): TrendsCoachingSummary {
        val sets = report.chronologicalSets
        if (sets.isEmpty()) {
            return TrendsCoachingSummary(
                setCount = 0,
                totalRepCount = 0,
                aiReviewedSetCount = 0,
                whatYouDidWell = emptyList(),
                focusForNextSet = emptyList(),
                cleanSetFallbackCue = null
            )
        }

        val setCount = sets.size
        val totalRepCount = sets.sumOf { it.countedRepCount }
        val latestSetId = sets.last().setId
        val singleLift = report.liftFilter ?: sets.map { it.liftType }.distinct().singleOrNull()
        val aiReports = sets.mapNotNull { s ->
            reportsBySetId[s.setId]?.takeIf { !it.mode.equals("rules_only", ignoreCase = true) }
        }
        val aiReviewedSetCount = aiReports.size

        // 1. Aggregate recurring issues across both measured pose faults and stored AI report issues
        val aggregates = linkedMapOf<String, MutableIssueAggregate>()
        val detectedFaultIdsAcrossSets = mutableSetOf<String>()
        val setsWithFaultById = mutableMapOf<String, MutableSet<Long>>()

        for (set in sets) {
            // Track measured severities per faultId within this set
            val maxSevByFaultInSet = mutableMapOf<String, Int>()
            for (rep in set.repBreakdown) {
                for (fid in rep.faultIds) {
                    val norm = fid.trim().uppercase()
                    if (norm.isNotEmpty()) {
                        maxSevByFaultInSet[norm] = max(maxSevByFaultInSet[norm] ?: 0, rep.maxSeverity.coerceAtLeast(1))
                    }
                }
            }

            for ((rawFid, repCount) in set.faultCountsById) {
                if (repCount <= 0) continue
                val normId = rawFid.trim().uppercase()
                if (normId.isEmpty()) continue
                val sev = maxSevByFaultInSet[normId] ?: 2
                if (sev <= 0) continue
                detectedFaultIdsAcrossSets += normId
                setsWithFaultById.getOrPut(normId) { linkedSetOf() }.add(set.setId)
                val agg = aggregates.getOrPut(normId) {
                    MutableIssueAggregate(
                        groupKey = normId,
                        faultId = normId,
                        latestTitle = FaultDisplayNames.titleFor(normId),
                        latestAiCue = null,
                        latestTimestampMs = set.createdAtMs,
                        maxSeverity = sev
                    )
                }
                agg.maxSeverity = max(agg.maxSeverity, sev)
                agg.latestTimestampMs = max(agg.latestTimestampMs, set.createdAtMs)
                agg.repsBySetId[set.setId] = max(agg.repsBySetId[set.setId] ?: 0, repCount)
            }

            val setReport = reportsBySetId[set.setId]
            if (setReport != null) {
                for (issue in setReport.issues) {
                    if (issue.severity <= 0) continue
                    val normId = issue.id.trim().uppercase().ifEmpty { "OTHER" }
                    val cleanTitle = FaultDisplayNames.titleFor(normId, issue.title)
                    val groupKey = if (normId == "OTHER") {
                        "OTHER:" + normalizeForKey(cleanTitle)
                    } else {
                        normId
                    }
                    if (normId != "OTHER") {
                        detectedFaultIdsAcrossSets += normId
                        setsWithFaultById.getOrPut(normId) { linkedSetOf() }.add(set.setId)
                    }
                    val issueRepCount = issue.reps.distinct().size.coerceAtLeast(1).coerceAtMost(set.countedRepCount.coerceAtLeast(1))
                    val candidateCue = issue.correctionCue
                        .let(FaultDisplayNames::sanitizeUserText)
                        .takeIf { it.isNotBlank() && !FaultDisplayNames.isSymptomOnlyCue(it, normId.takeUnless { id -> id == "OTHER" }) }

                    val agg = aggregates.getOrPut(groupKey) {
                        MutableIssueAggregate(
                            groupKey = groupKey,
                            faultId = normId,
                            latestTitle = cleanTitle,
                            latestAiCue = candidateCue,
                            latestTimestampMs = set.createdAtMs,
                            maxSeverity = issue.severity
                        )
                    }
                    agg.maxSeverity = max(agg.maxSeverity, issue.severity)
                    if (set.createdAtMs >= agg.latestTimestampMs) {
                        agg.latestTimestampMs = set.createdAtMs
                        agg.latestTitle = cleanTitle
                        if (candidateCue != null) {
                            agg.latestAiCue = candidateCue
                        }
                    } else if (agg.latestAiCue == null && candidateCue != null) {
                        agg.latestAiCue = candidateCue
                    }
                    agg.repsBySetId[set.setId] = max(agg.repsBySetId[set.setId] ?: 0, issueRepCount)
                }
            }
        }

        val focusItems = aggregates.values
            .sortedWith(
                compareBy<MutableIssueAggregate> { it.faultId in FATIGUE_ONLY_IDS }
                    .thenByDescending { agg ->
                        val affectedSets = agg.repsBySetId.size
                        val affectedReps = agg.repsBySetId.values.sum()
                        val recencyBonus = if (latestSetId in agg.repsBySetId) 15.0 else 0.0
                        affectedSets * 100.0 + agg.maxSeverity * 35.0 + affectedReps * 4.0 + recencyBonus
                    }
                    .thenBy { it.faultId }
            )
            .take(3)
            .map { agg ->
                val affectedSets = agg.repsBySetId.size
                val affectedReps = agg.repsBySetId.values.sum().coerceAtMost(totalRepCount.coerceAtLeast(1))
                val cue = if (agg.faultId == "OTHER") {
                    agg.latestAiCue ?: FaultDisplayNames.directionalCueFor("OTHER", null, null)
                } else {
                    // For catalog faults, prefer our guaranteed imperative cue unless the AI provided a
                    // non-symptom custom cue (directionalCueFor already filters out titles & symptom strings).
                    FaultDisplayNames.directionalCueFor(
                        faultId = agg.faultId,
                        measuredValue = null,
                        fallbackCue = agg.latestAiCue
                    )
                }
                val context = when {
                    setCount == 1 -> "On $affectedReps of $totalRepCount ${if (totalRepCount == 1) "rep" else "reps"}"
                    else -> "In $affectedSets of $setCount sets ($affectedReps of $totalRepCount reps)"
                }
                TrendsFocusItem(
                    faultId = agg.faultId,
                    title = agg.latestTitle,
                    correctionCue = cue,
                    context = context,
                    affectedSetCount = affectedSets,
                    affectedRepCount = affectedReps,
                    maxSeverity = agg.maxSeverity
                )
            }

        // 2. Aggregate "What You Did Well" (recurring AI positives + verified clean mechanics across sets)
        val whatYouDidWell = buildAggregatedPositives(
            report = report,
            singleLift = singleLift,
            setCount = setCount,
            totalRepCount = totalRepCount,
            aiReports = aiReports,
            detectedFaultIds = detectedFaultIdsAcrossSets,
            setsWithFaultById = setsWithFaultById,
            phoneMeasuresSquatDepth = phoneMeasuresSquatDepth,
            phoneMeasuresSquatHeels = phoneMeasuresSquatHeels
        )

        val fallbackCue = if (focusItems.isEmpty()) {
            "Keep the same controlled setup, steady brace, and tall lockout."
        } else {
            null
        }

        return TrendsCoachingSummary(
            setCount = setCount,
            totalRepCount = totalRepCount,
            aiReviewedSetCount = aiReviewedSetCount,
            whatYouDidWell = whatYouDidWell,
            focusForNextSet = focusItems,
            cleanSetFallbackCue = fallbackCue
        )
    }

    private fun buildAggregatedPositives(
        report: LongitudinalTrendReport,
        singleLift: LiftType?,
        setCount: Int,
        totalRepCount: Int,
        aiReports: List<SetCoachingReportInput>,
        detectedFaultIds: Set<String>,
        setsWithFaultById: Map<String, Set<Long>>,
        phoneMeasuresSquatDepth: Boolean,
        phoneMeasuresSquatHeels: Boolean
    ): List<String> {
        val result = mutableListOf<String>()

        // Source A: Cluster recurring AI review positives across AI-reviewed sets
        val clusters = mutableListOf<PositiveCluster>()
        for (aiRep in aiReports.sortedBy { it.createdAtMs }) {
            for (rawPos in aiRep.positives) {
                val cleaned = FaultDisplayNames.sanitizeUserText(rawPos).trim()
                if (cleaned.length < 8) continue
                val tokens = meaningfulTokens(cleaned)
                if (tokens.isEmpty()) continue
                val existing = clusters.firstOrNull { cluster ->
                    tokenJaccard(cluster.tokens, tokens) >= 0.50
                }
                if (existing != null) {
                    existing.setIds += aiRep.setId
                    if (aiRep.createdAtMs >= existing.latestTimestampMs) {
                        existing.latestTimestampMs = aiRep.createdAtMs
                        existing.representativeText = cleaned
                    }
                } else {
                    clusters += PositiveCluster(
                        tokens = tokens,
                        representativeText = cleaned,
                        latestTimestampMs = aiRep.createdAtMs,
                        setIds = linkedSetOf(aiRep.setId)
                    )
                }
            }
        }

        val rankedAiClusters = clusters.sortedWith(
            compareByDescending<PositiveCluster> { it.setIds.size }
                .thenByDescending { it.latestTimestampMs }
        )

        if (setCount == 1 && rankedAiClusters.isNotEmpty()) {
            // Single set with AI review: surface its top positives directly
            for (c in rankedAiClusters.take(3)) {
                result += ensureEndsWithPeriod(c.representativeText)
            }
        } else {
            // Multi-set: prioritize AI strengths repeated across >= 2 AI reviews
            for (c in rankedAiClusters.filter { it.setIds.size >= 2 }.take(2)) {
                val base = c.representativeText.trimEnd('.')
                result += "$base (noted in ${c.setIds.size} of ${aiReports.size} AI reviews)."
            }
        }

        // Source B: Verified fault-free mechanics across all sets in scope
        if (result.size < 3 && singleLift != null) {
            val mechanicalPositives = buildMultiSetMechanicalPositives(
                liftType = singleLift,
                report = report,
                setCount = setCount,
                totalRepCount = totalRepCount,
                detectedFaultIds = detectedFaultIds,
                setsWithFaultById = setsWithFaultById,
                phoneMeasuresSquatDepth = phoneMeasuresSquatDepth,
                phoneMeasuresSquatHeels = phoneMeasuresSquatHeels
            )
            for (item in mechanicalPositives) {
                if (result.size >= 3) break
                val itemTokens = meaningfulTokens(item)
                val overlapsExisting = result.any { existing ->
                    tokenJaccard(meaningfulTokens(existing), itemTokens) >= 0.45
                }
                if (!overlapsExisting) {
                    result += item
                }
            }
        }

        // If still under 2 bullets and we have a single AI-reviewed set among multiple sets, include its top AI positive
        if (result.size < 2 && setCount > 1 && rankedAiClusters.isNotEmpty()) {
            for (c in rankedAiClusters) {
                if (result.size >= 3) break
                val text = ensureEndsWithPeriod(c.representativeText)
                val tokens = meaningfulTokens(text)
                if (result.none { tokenJaccard(meaningfulTokens(it), tokens) >= 0.45 }) {
                    result += text
                }
            }
        }

        // Honest high-level fallback if nothing specific qualified
        if (result.isEmpty() && totalRepCount > 0) {
            val cleanReps = report.chronologicalSets.sumOf { it.cleanRepCount }
            val setWord = if (setCount == 1) "set" else "sets"
            result += if (cleanReps > 0) {
                "Logged $cleanReps cue-free reps out of $totalRepCount across $setCount $setWord."
            } else {
                "Completed $totalRepCount reps across $setCount $setWord with consistent effort."
            }
        }

        return result.take(3)
    }

    private fun buildMultiSetMechanicalPositives(
        liftType: LiftType,
        report: LongitudinalTrendReport,
        setCount: Int,
        totalRepCount: Int,
        detectedFaultIds: Set<String>,
        setsWithFaultById: Map<String, Set<Long>>,
        phoneMeasuresSquatDepth: Boolean,
        phoneMeasuresSquatHeels: Boolean
    ): List<String> {
        // DPT-4 / M_CUE2: squat depth and heels are not praised while the phone does not measure them
        val notMeasuredFaultIds = buildSet {
            if (!phoneMeasuresSquatDepth) add(SquatDepthNotMeasured.FAULT_ID)
            if (!phoneMeasuresSquatHeels) add(SquatHeelsNotMeasured.FAULT_ID)
        }
        if (setCount == 1) {
            return FaultDisplayNames.positiveHighlightsForSet(liftType, totalRepCount, detectedFaultIds, notMeasuredFaultIds)
        }
        val scopePhrase = "across all $setCount sets"
        fun cleanPhraseFor(vararg faultIds: String): String? {
            val badSets = faultIds.flatMap { setsWithFaultById[it].orEmpty() }.toSet().size
            val cleanSets = setCount - badSets
            return when {
                badSets == 0 -> scopePhrase
                setCount >= 3 && cleanSets >= setCount - 1 -> "in $cleanSets of $setCount sets"
                else -> null
            }
        }

        return buildList {
            when (liftType) {
                LiftType.DEADLIFT -> {
                    cleanPhraseFor("DL-7")?.let {
                        add("Chest and hips rose together off the floor $it.")
                    }
                    cleanPhraseFor("DL-9", "DL-10")?.let {
                        add("Finished tall and balanced at lockout $it without leaning back.")
                    }
                    cleanPhraseFor("DL-6")?.let {
                        add("Kept straight arms and clean tension off the floor $it.")
                    }
                    if ("DL-8" !in detectedFaultIds && report.meanBarDriftCm in 0.1..5.0) {
                        add(
                            String.format(
                                Locale.US,
                                "Kept a tight vertical bar path (avg %.1f cm sway $scopePhrase).",
                                report.meanBarDriftCm
                            )
                        )
                    }
                }
                LiftType.BACK_SQUAT -> {
                    if (SquatDepthNotMeasured.FAULT_ID !in notMeasuredFaultIds) {
                        cleanPhraseFor("SQ-1")?.let {
                            add("Hit solid, consistent squat depth $it.")
                        }
                    }
                    if (SquatHeelsNotMeasured.FAULT_ID !in notMeasuredFaultIds) {
                        cleanPhraseFor("SQ-4")?.let {
                            add("Kept heels planted with balanced foot pressure $it.")
                        }
                    }
                    cleanPhraseFor("SQ-2")?.let {
                        add("Kept your chest tall driving up out of the bottom $it.")
                    }
                    if ("SQ-3" !in detectedFaultIds && "SQ-7" !in detectedFaultIds && report.meanBarDriftCm in 0.1..5.0) {
                        add(
                            String.format(
                                Locale.US,
                                "Kept the bar centered over mid-foot (avg %.1f cm sway $scopePhrase).",
                                report.meanBarDriftCm
                            )
                        )
                    }
                }
                LiftType.BENCH_PRESS -> {
                    cleanPhraseFor("BP-4")?.let {
                        add("Kept hips planted firmly on the bench $it.")
                    }
                    cleanPhraseFor("BP-5")?.let {
                        add("Controlled the bar cleanly onto your chest without bouncing $it.")
                    }
                    cleanPhraseFor("BP-7")?.let {
                        add("Finished with strong, full elbow lockouts $it.")
                    }
                }
                LiftType.OVERHEAD_PRESS -> {
                    cleanPhraseFor("OP-5")?.let {
                        add("Kept your legs braced for a clean strict press $it.")
                    }
                    cleanPhraseFor("OP-1")?.let {
                        add("Stayed tall through your core without excessive layback $it.")
                    }
                    cleanPhraseFor("OP-3")?.let {
                        add("Stacked the bar cleanly overhead at lockout $it.")
                    }
                }
            }
            if (report.overallCleanRepRatePct >= 80.0 && totalRepCount >= 3) {
                add(
                    String.format(
                        Locale.US,
                        "%.0f%% of your %d reps $scopePhrase were completely cue-free.",
                        report.overallCleanRepRatePct,
                        totalRepCount
                    )
                )
            }
        }
    }

    private fun normalizeForKey(text: String): String =
        text.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun meaningfulTokens(text: String): Set<String> =
        normalizeForKey(text)
            .split(' ')
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .toSet()

    private fun tokenJaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return if (union == 0) 0.0 else inter.toDouble() / union.toDouble()
    }

    private fun ensureEndsWithPeriod(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?")) trimmed else "$trimmed."
    }
}
