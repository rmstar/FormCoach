package com.example.formcoach.core.trends

import com.example.formcoach.core.rules.FaultDisplayNames

/**
 * M_UX2 (ADR 22, CUE-7, TRENDS-SUMMARY):
 * Deterministic cue-first selector with zero user-facing layout toggle. Shows one prominent,
 * supported coaching cue with its honest checked-set denominator and exact target rep when strong
 * evidence exists; otherwise yields to the chart (`CHART_LEAD`).
 */
enum class TrendsLeadKind { STRONG_CUE, CHART_LEAD }

data class TrendsLeadCue(
    val faultId: String,
    val title: String,
    val cue: String,
    val observation: String,
    val affectedSetCount: Int,
    val checkedSetCount: Int,
    val targetSetId: Long,
    val targetRepIndex: Int,
    val affectedSetIds: List<Long>
)

data class TrendsLeadResult(
    val kind: TrendsLeadKind,
    val cue: TrendsLeadCue? = null
)

object TrendsLeadSelector {
    private val FATIGUE_ONLY_IDS: Set<String> = setOf("DL-13", "SQ-10", "BP-10", "OP-7")

    fun select(
        sets: List<SetVbtAndTechniqueSummary>,
        reportsBySetId: Map<Long, SetCoachingReportInput> = emptyMap()
    ): TrendsLeadResult {
        val eligible = sets
            .filter { !it.isPendingVariationConfirmation && it.hasEvaluatedChecks && it.countedRepCount > 0 }
            .sortedWith(compareBy<SetVbtAndTechniqueSummary> { it.createdAtMs }.thenBy { it.setId })
        if (eligible.isEmpty()) return TrendsLeadResult(TrendsLeadKind.CHART_LEAD)

        val candidateFaultIds = linkedSetOf<String>()
        for (s in eligible) {
            for ((fid, count) in s.faultCountsById) {
                val norm = fid.trim().uppercase()
                if (count > 0 && norm.isNotEmpty() && norm !in FATIGUE_ONLY_IDS) {
                    candidateFaultIds += norm
                }
            }
            reportsBySetId[s.setId]?.issues.orEmpty().forEach { issue ->
                val norm = issue.id.trim().uppercase()
                if (issue.severity >= 1 && norm.isNotEmpty() && norm != "OTHER" && norm !in FATIGUE_ONLY_IDS) {
                    candidateFaultIds += norm
                }
            }
        }
        if (candidateFaultIds.isEmpty()) return TrendsLeadResult(TrendsLeadKind.CHART_LEAD)

        data class Ranked(val lead: TrendsLeadCue, val score: Double, val latestMs: Long, val maxSev: Int)

        val ranked = mutableListOf<Ranked>()
        for (fid in candidateFaultIds) {
            val affectedSets = mutableListOf<SetVbtAndTechniqueSummary>()
            var checkedCount = 0
            var maxSev = 0
            var targetSet: SetVbtAndTechniqueSummary? = null
            var targetRep = 1
            var latestAiCue: String? = null
            var latestTitle: String? = null

            for (s in eligible) {
                val measuredHit = (s.faultCountsById[fid] ?: 0) > 0
                val aiIssue = reportsBySetId[s.setId]?.issues
                    ?.firstOrNull { it.id.trim().equals(fid, ignoreCase = true) && it.severity >= 1 }
                val hit = measuredHit || aiIssue != null
                val wasChecked = hit || fid !in s.uncheckedFaultIds
                if (wasChecked) checkedCount += 1
                if (hit) {
                    affectedSets += s
                    val repSev = s.repBreakdown
                        .filter { r -> r.faultIds.any { it.equals(fid, ignoreCase = true) } }
                        .maxOfOrNull { it.maxSeverity } ?: 0
                    val sev = maxOf(repSev, aiIssue?.severity ?: 1)
                    if (sev > maxSev) maxSev = sev
                    targetSet = s
                    val hitRep = s.repBreakdown
                        .lastOrNull { r -> r.faultIds.any { it.equals(fid, ignoreCase = true) } }
                        ?.repIndex
                        ?: aiIssue?.reps?.lastOrNull()
                        ?: 1
                    targetRep = hitRep.coerceAtLeast(1)
                    aiIssue?.correctionCue?.let(FaultDisplayNames::sanitizeUserText)
                        ?.takeIf { it.isNotBlank() && !FaultDisplayNames.isSymptomOnlyCue(it, fid) }
                        ?.let { latestAiCue = it }
                    aiIssue?.title?.takeIf { it.isNotBlank() }?.let { latestTitle = it }
                }
            }

            val affectedCount = affectedSets.size
            val hasStrongEvidence = affectedCount >= 2 || (checkedCount == 1 && affectedCount == 1 && maxSev >= 2)
            if (!hasStrongEvidence || targetSet == null || checkedCount <= 0) continue

            val title = FaultDisplayNames.titleFor(fid, latestTitle)
            val cueText = FaultDisplayNames.directionalCueFor(fid, measuredValue = null, fallbackCue = latestAiCue)
            val observation = if (checkedCount == 1) {
                "$title noted on rep $targetRep."
            } else {
                "$title noted in $affectedCount of $checkedCount checked sets."
            }
            val latestBonus = if (targetSet.setId == eligible.last().setId) 20.0 else 0.0
            val score = affectedCount * 100.0 + maxSev * 35.0 + latestBonus
            ranked += Ranked(
                lead = TrendsLeadCue(
                    faultId = fid,
                    title = title,
                    cue = cueText,
                    observation = observation,
                    affectedSetCount = affectedCount,
                    checkedSetCount = checkedCount,
                    targetSetId = targetSet.setId,
                    targetRepIndex = targetRep,
                    affectedSetIds = affectedSets.map { it.setId }
                ),
                score = score,
                latestMs = targetSet.createdAtMs,
                maxSev = maxSev
            )
        }

        val best = ranked.maxWithOrNull(
            compareBy<Ranked> { it.score }
                .thenBy { it.latestMs }
                .thenBy { it.maxSev }
                .thenByDescending { it.lead.faultId }
        ) ?: return TrendsLeadResult(TrendsLeadKind.CHART_LEAD)

        return TrendsLeadResult(TrendsLeadKind.STRONG_CUE, best.lead)
    }
}
