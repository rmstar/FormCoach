package com.example.formcoach.ui

import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.FaultMoments
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.RepEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One rep in which an issue happened, with the exact moment to pause on. */
data class VideoIssueRepMoment(
    val repIndex: Int,
    val momentMs: Long,
    val measuredValue: Double?,
    val thresholdUsed: Double?,
    val phases: PhaseTimestamps
)

/** One entry of the Video tab Issues row (all reps where that issue was found). */
data class VideoIssueTarget(
    val key: String,
    val faultId: String,
    val title: String,
    val severity: Int,
    val reps: List<VideoIssueRepMoment>,
    val fromAiReview: Boolean = false
) {
    fun chip(trimmedStartMs: Long = 0L): VideoIssueChip {
        val firstMoment = reps.firstOrNull()
        val guide = FaultDisplayNames.visualCoachingGuideFor(faultId, firstMoment?.measuredValue)
        val momentLabel = when {
            fromAiReview -> guide.phaseTitle
            firstMoment != null -> com.example.formcoach.ui.review.formatClipTimeWithTenth(
                (firstMoment.momentMs - trimmedStartMs.coerceAtLeast(0L)).coerceAtLeast(0L)
            )
            else -> guide.phaseTitle
        }
        return VideoIssueChip(
            key = key,
            title = title,
            repsLabel = RepAnnotationBuilder.repsLabel(reps.map { it.repIndex }),
            momentLabel = momentLabel,
            viewingPrompt = guide.redWhatHappened
        )
    }
    fun momentFor(repIndex: Int?): VideoIssueRepMoment? = reps.firstOrNull { it.repIndex == repIndex } ?: reps.firstOrNull()
}

private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

private fun parsePhases(rep: RepEntity): PhaseTimestamps? =
    runCatching { lenientJson.decodeFromString(PhaseTimestamps.serializer(), rep.phaseTimestampsJson) }.getOrNull()

/** Exact stored moment, or a phase-appropriate instant inside the fault's own window for faults saved before v5. */
fun faultMomentMs(fault: FaultEntity): Long? {
    fault.momentMs?.let { return it }
    val range = runCatching { lenientJson.parseToJsonElement(fault.frameRangeJson) as? JsonObject }.getOrNull() ?: return null
    val start = range["startMs"]?.jsonPrimitive?.longOrNull ?: return null
    val end = range["endMs"]?.jsonPrimitive?.longOrNull ?: start
    val phase = runCatching { RepPhase.valueOf(fault.phase) }.getOrDefault(RepPhase.CONCENTRIC)
    return FaultMoments.defaultMoment(phase, start, end)
}

/**
 * Measured faults (with exact moments) plus AI-review-only issues (visual checks, caption only), grouped per issue,
 * most severe first. Informational (severity 0) flags are left out.
 */
fun buildVideoIssueTargets(
    faults: List<FaultEntity>,
    reps: List<RepEntity>,
    aiIssues: List<CoachReportIssueDto>
): List<VideoIssueTarget> {
    val countedById = reps.filter { it.counted }.associateBy { it.id }
    val measured = faults
        .filter { it.severity >= 1 }
        .mapNotNull { f ->
            val rep = countedById[f.repId] ?: return@mapNotNull null
            val phases = parsePhases(rep) ?: return@mapNotNull null
            val moment = faultMomentMs(f) ?: return@mapNotNull null
            Triple(f, rep, VideoIssueRepMoment(rep.repIndex, moment, f.measuredValue, f.thresholdUsed, phases))
        }
        .groupBy { it.first.faultId.uppercase() }
        .map { (id, rows) ->
            val consensus = FaultDisplayNames.consensusMeasuredValueForFault(id, rows.map { it.first.measuredValue })
            VideoIssueTarget(
                key = id,
                faultId = id,
                title = FaultDisplayNames.directionalTitleFor(id, consensus),
                severity = rows.maxOf { it.first.severity },
                reps = rows.map { it.third }.distinctBy { it.repIndex }.sortedBy { it.repIndex }
            )
        }
    val measuredIds = measured.map { it.faultId }.toSet()
    val repsByIndex = reps.filter { it.counted }.associateBy { it.repIndex }
    val aiOnly = aiIssues
        .filter { it.source != IssueSource.MEASURED && it.reps.isNotEmpty() && it.id.uppercase() !in measuredIds }
        .mapNotNull { iss ->
            val moments = iss.reps.mapNotNull { r ->
                val phases = repsByIndex[r]?.let(::parsePhases) ?: return@mapNotNull null
                VideoIssueRepMoment(r, RepAnnotationBuilder.defaultMomentForIssue(iss.id, phases), null, null, phases)
            }
            if (moments.isEmpty()) {
                null
            } else {
                VideoIssueTarget(
                    key = "AI:" + iss.id.uppercase(),
                    faultId = iss.id.uppercase(),
                    title = FaultDisplayNames.titleFor(iss.id, iss.title),
                    severity = iss.severity,
                    reps = moments.distinctBy { it.repIndex }.sortedBy { it.repIndex },
                    fromAiReview = true
                )
            }
        }
    return (measured + aiOnly).sortedWith(
        compareByDescending<VideoIssueTarget> { it.severity }.thenBy { it.reps.firstOrNull()?.repIndex ?: Int.MAX_VALUE }
    )
}
