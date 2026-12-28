package com.example.formcoach.core.backup

import com.example.formcoach.core.config.LiftVariant
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * PRD Section 12 (`DATA-3`, ADR 20):
 * Pure-Kotlin non-destructive merge planner. Never overwrites existing records and never assumes incoming
 * integer IDs are free on the target installation.
 */
enum class RestoreSkipKind { DUPLICATE, CONFLICT }

data class RestoreSkippedItem(
    val kind: RestoreSkipKind,
    val label: String,
    val reason: String
)

enum class SetMergeAction { INSERT, SKIP_DUPLICATE, SKIP_CONFLICT }

data class SetMergeDecision(
    val backupSet: BackupSet,
    val action: SetMergeAction,
    /** Matched existing set ID when [action] is not [SetMergeAction.INSERT], for remapping soft links. */
    val matchedExistingSetId: Long? = null,
    val reason: String? = null
)

data class WorkoutRestorePreview(
    val exportedAtEpochMs: Long,
    val timeZoneId: String,
    val oldestSetEpochMs: Long?,
    val newestSetEpochMs: Long?,
    val totalBackupSets: Int,
    val newSetCount: Int,
    val duplicateSetCount: Int,
    val conflictSetCount: Int,
    val newBaselineCount: Int,
    val duplicateBaselineCount: Int,
    val conflictBaselineCount: Int,
    val willImportProfile: Boolean,
    val profileConflict: Boolean,
    val includesMedia: Boolean,
    val mediaFilesToRestore: Int,
    val mediaBytesToRestore: Long,
    val skippedItems: List<RestoreSkippedItem>,
    val warnings: List<String>
) {
    val hasChangesToApply: Boolean
        get() = newSetCount > 0 || newBaselineCount > 0 || willImportProfile
}

data class WorkoutRestorePlan(
    val preview: WorkoutRestorePreview,
    val profileToInsert: BackupLifterProfile?,
    val existingPrimaryProfileId: Long?,
    val setDecisions: List<SetMergeDecision>,
    val sessionsToInsert: List<BackupSession>,
    /** Backup session ID -> existing session ID when a matching workout session already exists. */
    val matchedSessionIds: Map<Long, Long>,
    val baselinesToInsert: List<BackupBaseline>,
    /** Unique archive media paths referenced by sets/snippets that will actually be inserted. */
    val mediaPathsToRestore: Set<String>
)

data class WorkoutRestoreResult(
    val profileImported: Boolean,
    val setsAdded: Int,
    val repsAdded: Int,
    val reportsAdded: Int,
    val baselinesAdded: Int,
    val mediaFilesRestored: Int,
    val duplicatesSkipped: Int,
    val conflictsSkipped: Int,
    val skippedItems: List<RestoreSkippedItem>
)

object WorkoutRestorePlanner {
    private val DATE_LABEL_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    /** Natural identity of a recorded set across edits to mutable fields (load, RPE, notes, variant, status). */
    private data class SetIdentityKey(
        val createdAt: Long,
        val lift: String,
        val videoDurationMs: Long,
        val trimmedStartMs: Long,
        val trimmedEndMs: Long,
        val recordingFps: Int
    )

    private data class SessionIdentityKey(
        val startedAt: Long,
        val endedAt: Long?,
        val notes: String
    )

    private data class BaselineKey(val lift: String, val variant: String)

    private class IndexedPayload(val payload: WorkoutBackupPayload) {
        val repsBySet: Map<Long, List<BackupRep>> = payload.reps.groupBy { it.setId }
        val faultsByRep: Map<Long, List<BackupFault>> = payload.faults.groupBy { it.repId }
        val cueLogsBySet: Map<Long, List<BackupCueLog>> = payload.cueLogs.groupBy { it.setId }
        val reportsBySet: Map<Long, List<BackupCoachReport>> = payload.coachReports.groupBy { it.setId }
        val snippetsByReport: Map<Long, List<BackupSnippet>> = payload.snippets.groupBy { it.reportId }
        val feedbackByReport: Map<Long, List<BackupFeedback>> = buildMap<Long, MutableList<BackupFeedback>> {
            for (fb in payload.feedback) {
                val targetReportId = when {
                    fb.reportId > 0L -> fb.reportId
                    else -> fb.reportIssueId
                }
                getOrPut(targetReportId) { mutableListOf() }.add(fb)
            }
        }
        val gtBySet: Map<Long, List<BackupGroundTruthRepLabel>> = payload.groundTruthRepLabels.groupBy { it.setId }
        val ratingsBySet: Map<Long, List<BackupSetEvalRating>> = payload.setEvalRatings.groupBy { it.setId }
        val questionsBySet: Map<Long, List<BackupIssueQuestion>> = payload.issueQuestions.groupBy { it.setId }
        val setsById: Map<Long, BackupSet> = payload.sets.associateBy { it.id }

        fun fingerprintForSet(set: BackupSet, normalizeQueuedStatus: Boolean): String {
            val effectiveStatus = if (normalizeQueuedStatus && set.status == "queued") "rules_only" else set.status
            val sb = StringBuilder()
            sb.append(
                listOf(
                    set.createdAt, set.lift, set.variant, set.load?.toBits(), set.units, set.targetReps,
                    set.cueMode, set.cameraFacing, set.nearSide, set.framingStatus, set.scalePxPerCm.toBits(),
                    set.videoDurationMs, set.trimmedStartMs, set.trimmedEndMs, set.recordingFps,
                    set.poseFpsStatsJson, effectiveStatus, set.notes, set.userRpe?.toBits(),
                    set.variantUserSelected, set.countOnlyReps, set.analysisSource, set.analysisReason,
                    set.filmedAsLift, set.liftRelabelUndone, set.aiDetectedLift, set.aiRepTimesJson,
                    set.aiLifterBoxJson, set.followScoreJson, set.aiPlateBoxJson, set.aiSuggestedVariant
                ).joinToString("|")
            )
            val reps = repsBySet[set.id].orEmpty().sortedWith(compareBy<BackupRep> { it.repIndex }.thenBy { it.counted })
            for (r in reps) {
                sb.append("\nR:").append(
                    listOf(
                        r.repIndex, r.counted, r.phaseTimestampsJson, r.durationsJson, r.romCm.toBits(),
                        r.barPathJson, r.maxBarDeviationCm.toBits(), r.peakVelocityMpS.toBits(),
                        r.meanVelocityMpS.toBits(), r.anglesAtKeyInstantsJson, r.hipShoulderRiseRatio?.toBits(),
                        r.faultsSummaryJson, r.notEvaluatedJson, r.isReference
                    ).joinToString("|")
                )
                val faults = faultsByRep[r.id].orEmpty().sortedWith(
                    compareBy<BackupFault> { it.faultId }.thenBy { it.phase }.thenBy { it.momentMs ?: -1L }.thenBy { it.frameRangeJson }
                )
                for (f in faults) {
                    sb.append("\nF:").append(
                        listOf(
                            f.faultId, f.severity, f.confidence.toBits(), f.phase, f.frameRangeJson,
                            f.measuredValue.toBits(), f.thresholdUsed.toBits(), f.cueSpoken, f.cueText,
                            f.momentMs, f.metricUnit
                        ).joinToString("|")
                    )
                }
            }
            val cues = cueLogsBySet[set.id].orEmpty().sortedWith(compareBy<BackupCueLog> { it.timestampMs }.thenBy { it.faultIdOrEvent }.thenBy { it.text })
            for (c in cues) {
                sb.append("\nC:").append(
                    listOf(c.timestampMs, c.faultIdOrEvent, c.text, c.triggerValues, c.delivered, c.suppressedReason, c.spoken).joinToString("|")
                )
            }
            val reports = reportsBySet[set.id].orEmpty().sortedWith(compareBy<BackupCoachReport> { it.createdAt }.thenBy { it.mode }.thenBy { it.model })
            for (cr in reports) {
                val comparedSet = cr.comparedWithSetId?.let { setsById[it] }
                sb.append("\nCR:").append(
                    listOf(
                        cr.model, cr.mode, cr.requestTokenEstimate, cr.promptTokenCount, cr.candidatesTokenCount,
                        cr.thoughtsTokenCount, cr.cachedTokenCount, cr.actualCostUsd.toBits(), cr.latencyMs,
                        cr.timeToSummaryMs, cr.rawJson, cr.schemaFailedRawOutput, cr.summary, cr.issuesJson,
                        cr.positivesJson, cr.nextSetFocus, cr.safetyFlag, cr.disagreementNotes,
                        cr.cameraFeedback, cr.createdAt, comparedSet?.createdAt, comparedSet?.lift
                    ).joinToString("|")
                )
                val snippets = snippetsByReport[cr.id].orEmpty().sortedWith(compareBy<BackupSnippet> { it.startTsRawMs }.thenBy { it.issueFaultId })
                for (sn in snippets) {
                    sb.append("\nSN:").append(listOf(sn.issueFaultId, sn.repIndicesJson, sn.startTsRawMs, sn.endTsRawMs, sn.overlayConfigJson).joinToString("|"))
                }
                val fbs = feedbackByReport[cr.id].orEmpty().sortedWith(compareBy<BackupFeedback> { it.issueIndex }.thenBy { it.issueFaultId })
                for (fb in fbs) {
                    sb.append("\nFB:").append(listOf(fb.issueIndex, fb.issueFaultId, fb.thumbs, fb.note).joinToString("|"))
                }
            }
            val gts = gtBySet[set.id].orEmpty().sortedBy { it.repNumber }
            for (gt in gts) {
                sb.append("\nGT:").append(
                    listOf(gt.repNumber, gt.faultIdsJson, gt.maxSeverity, gt.primaryFaultClipSec?.toBits(), gt.isDeliberateExaggeratedFault, gt.freeTextNote, gt.labeledBeforeReportViewed, gt.updatedAt).joinToString("|")
                )
            }
            val ratings = ratingsBySet[set.id].orEmpty().sortedWith(compareBy<BackupSetEvalRating> { it.createdAt }.thenBy { it.variantTag })
            for (er in ratings) {
                sb.append("\nER:").append(listOf(er.variantTag, er.issueRatingsJson, er.actionabilityScore, er.createdAt).joinToString("|"))
            }
            val qs = questionsBySet[set.id].orEmpty().sortedWith(compareBy<BackupIssueQuestion> { it.createdAt }.thenBy { it.issueKey }.thenBy { it.question })
            for (iq in qs) {
                sb.append("\nIQ:").append(
                    listOf(iq.issueKey, iq.question, iq.answer, iq.askedByVoice, iq.usedVideo, iq.model, iq.promptTokenCount, iq.candidatesTokenCount, iq.thoughtsTokenCount, iq.cachedTokenCount, iq.costUsd.toBits(), iq.latencyMs, iq.createdAt).joinToString("|")
                )
            }
            return WorkoutBackupValidator.sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
        }
    }

    private fun baselineFingerprint(b: BackupBaseline): String = WorkoutBackupValidator.sha256Hex(
        listOf(b.lift, b.variant, b.startAnglesJson, b.romCm.toBits(), b.normalizedLandmarkSequenceJson, b.createdAt)
            .joinToString("|")
            .toByteArray(Charsets.UTF_8)
    )

    private fun profileEquals(a: BackupLifterProfile, b: BackupLifterProfile): Boolean =
        a.heightCm.toBits() == b.heightCm.toBits() &&
            a.units == b.units &&
            a.experienceLevel == b.experienceLevel &&
            a.coachNotes == b.coachNotes

    private fun setIdentity(s: BackupSet): SetIdentityKey = SetIdentityKey(
        createdAt = s.createdAt,
        lift = s.lift,
        videoDurationMs = s.videoDurationMs,
        trimmedStartMs = s.trimmedStartMs,
        trimmedEndMs = s.trimmedEndMs,
        recordingFps = s.recordingFps
    )

    private fun formatSetLabel(s: BackupSet, zoneId: ZoneId): String {
        val date = Instant.ofEpochMilli(s.createdAt).atZone(zoneId).format(DATE_LABEL_FMT)
        val name = runCatching { LiftVariant.valueOf(s.variant).fullName }.getOrDefault(s.variant)
        return "$date · $name"
    }

    private fun describeSetDifference(existing: BackupSet, incoming: BackupSet): String {
        val diffs = mutableListOf<String>()
        if (existing.variant != incoming.variant || existing.variantUserSelected != incoming.variantUserSelected) diffs += "variation"
        if (existing.load != incoming.load || existing.units != incoming.units) diffs += "weight"
        if (existing.userRpe != incoming.userRpe) diffs += "effort"
        if (existing.notes != incoming.notes) diffs += "notes"
        if (existing.status != incoming.status && !(incoming.status == "queued" && existing.status == "rules_only")) diffs += "status"
        if (existing.analysisSource != incoming.analysisSource || existing.countOnlyReps != incoming.countOnlyReps) diffs += "measurement"
        return if (diffs.isEmpty()) {
            "Kept existing set (reps, reports, or details differ)."
        } else {
            "Kept existing set (${diffs.joinToString(", ")} differ)."
        }
    }

    fun plan(
        existing: WorkoutBackupPayload,
        incoming: WorkoutBackupPayload,
        manifest: WorkoutBackupManifest,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): WorkoutRestorePlan {
        val existingIdx = IndexedPayload(existing)
        val incomingIdx = IndexedPayload(incoming)
        val skipped = mutableListOf<RestoreSkippedItem>()
        val warnings = mutableListOf<String>()

        // 1. Lifter profile: import only when empty; never overwrite an existing profile.
        val existingPrimary = existing.lifterProfiles.minByOrNull { it.id }
        val incomingPrimary = incoming.lifterProfiles.minByOrNull { it.id }
        val profileToInsert: BackupLifterProfile?
        var profileConflict = false
        if (existingPrimary == null && incomingPrimary != null) {
            profileToInsert = incomingPrimary
        } else {
            profileToInsert = null
            if (existingPrimary != null && incomingPrimary != null && !profileEquals(existingPrimary, incomingPrimary)) {
                profileConflict = true
                skipped += RestoreSkippedItem(
                    kind = RestoreSkipKind.CONFLICT,
                    label = "Lifter profile",
                    reason = "Kept your existing lifter profile."
                )
            }
        }

        // 2. Match sets by natural recording identity (never by integer primary key).
        val existingByKey = existing.sets.groupBy(::setIdentity)
        val existingFpById = existing.sets.associate { it.id to existingIdx.fingerprintForSet(it, normalizeQueuedStatus = false) }
        val claimedExistingSetIds = mutableSetOf<Long>()
        val setDecisions = mutableListOf<SetMergeDecision>()
        var newSetCount = 0
        var dupSetCount = 0
        var conflictSetCount = 0
        var queuedNormalizedCount = 0

        for (incSet in incoming.sets.sortedWith(compareBy<BackupSet> { it.createdAt }.thenBy { it.id })) {
            val candidates = existingByKey[setIdentity(incSet)].orEmpty()
            val incFpRaw = incomingIdx.fingerprintForSet(incSet, normalizeQueuedStatus = false)
            val incFpNorm = incomingIdx.fingerprintForSet(incSet, normalizeQueuedStatus = true)

            val exactMatch = candidates.firstOrNull { cand ->
                cand.id !in claimedExistingSetIds &&
                    (existingFpById[cand.id] == incFpRaw || existingFpById[cand.id] == incFpNorm)
            }
            if (exactMatch != null) {
                claimedExistingSetIds += exactMatch.id
                dupSetCount += 1
                setDecisions += SetMergeDecision(incSet, SetMergeAction.SKIP_DUPLICATE, exactMatch.id, "Already on this device.")
                skipped += RestoreSkippedItem(RestoreSkipKind.DUPLICATE, formatSetLabel(incSet, zoneId), "Already on this device.")
                continue
            }

            val conflictMatch = candidates.firstOrNull { it.id !in claimedExistingSetIds }
            if (conflictMatch != null) {
                claimedExistingSetIds += conflictMatch.id
                conflictSetCount += 1
                val reason = describeSetDifference(conflictMatch, incSet)
                setDecisions += SetMergeDecision(incSet, SetMergeAction.SKIP_CONFLICT, conflictMatch.id, reason)
                skipped += RestoreSkippedItem(RestoreSkipKind.CONFLICT, formatSetLabel(incSet, zoneId), reason)
                continue
            }

            newSetCount += 1
            if (incSet.status == "queued") queuedNormalizedCount += 1
            setDecisions += SetMergeDecision(incSet, SetMergeAction.INSERT)
        }

        // 3. Sessions: reuse matching existing sessions; insert only sessions referenced by a newly inserted set.
        val existingSessionsByKey = existing.sessions.associateBy { SessionIdentityKey(it.startedAt, it.endedAt, it.notes) }
        val neededSessionIds = setDecisions.filter { it.action == SetMergeAction.INSERT }.map { it.backupSet.sessionId }.toSet()
        val matchedSessionIds = mutableMapOf<Long, Long>()
        val sessionsToInsert = mutableListOf<BackupSession>()
        for (incSession in incoming.sessions.sortedBy { it.startedAt }) {
            if (incSession.id !in neededSessionIds) continue
            val match = existingSessionsByKey[SessionIdentityKey(incSession.startedAt, incSession.endedAt, incSession.notes)]
            if (match != null) {
                matchedSessionIds[incSession.id] = match.id
            } else {
                sessionsToInsert += incSession
            }
        }

        // 4. Baselines: match by (lift, variant); keep existing on conflict, add missing.
        val existingBaselinesByKey = existing.baselines.groupBy { BaselineKey(it.lift, it.variant) }
        val baselinesToInsert = mutableListOf<BackupBaseline>()
        val plannedBaselineKeys = mutableSetOf<BaselineKey>()
        var dupBaselineCount = 0
        var conflictBaselineCount = 0
        for (incBase in incoming.baselines.sortedByDescending { it.createdAt }) {
            val key = BaselineKey(incBase.lift, incBase.variant)
            val incFp = baselineFingerprint(incBase)
            val existingList = existingBaselinesByKey[key].orEmpty()
            val label = "Baseline · ${runCatching { LiftVariant.valueOf(incBase.variant).fullName }.getOrDefault(incBase.variant)}"
            if (existingList.any { baselineFingerprint(it) == incFp }) {
                dupBaselineCount += 1
                skipped += RestoreSkippedItem(RestoreSkipKind.DUPLICATE, label, "Already on this device.")
            } else if (existingList.isNotEmpty() || !plannedBaselineKeys.add(key)) {
                conflictBaselineCount += 1
                skipped += RestoreSkippedItem(RestoreSkipKind.CONFLICT, label, "Kept existing personal baseline.")
            } else {
                baselinesToInsert += incBase
            }
        }

        // 5. Media paths needed only by newly inserted sets & snippets.
        val newSetIds = setDecisions.filter { it.action == SetMergeAction.INSERT }.map { it.backupSet.id }.toSet()
        val mediaPathsToRestore = linkedSetOf<String>()
        for (s in incoming.sets) {
            if (s.id !in newSetIds) continue
            s.videoMediaPath?.let { mediaPathsToRestore += it }
            s.landmarkMediaPath?.let { mediaPathsToRestore += it }
        }
        val newReportIds = incoming.coachReports.filter { it.setId in newSetIds }.map { it.id }.toSet()
        for (sn in incoming.snippets) {
            if (sn.reportId in newReportIds) {
                sn.mediaPath?.let { mediaPathsToRestore += it }
            }
        }
        val mediaByPath = manifest.media.associateBy { it.entryPath }
        val mediaBytesToRestore = mediaPathsToRestore.sumOf { mediaByPath[it]?.sizeBytes ?: 0L }

        if (!manifest.includesMedia && newSetCount > 0) {
            warnings += "This backup does not include videos or snippets. Restored sets keep all metrics and notes and will show video as unavailable."
        }
        if (queuedNormalizedCount > 0) {
            warnings += "$queuedNormalizedCount queued ${if (queuedNormalizedCount == 1) "set" else "sets"} will be restored without automatic AI upload."
        }

        val oldestSet = incoming.sets.minOfOrNull { it.createdAt }
        val newestSet = incoming.sets.maxOfOrNull { it.createdAt }

        val preview = WorkoutRestorePreview(
            exportedAtEpochMs = manifest.exportedAtEpochMs,
            timeZoneId = manifest.timeZoneId,
            oldestSetEpochMs = oldestSet,
            newestSetEpochMs = newestSet,
            totalBackupSets = incoming.sets.size,
            newSetCount = newSetCount,
            duplicateSetCount = dupSetCount,
            conflictSetCount = conflictSetCount,
            newBaselineCount = baselinesToInsert.size,
            duplicateBaselineCount = dupBaselineCount,
            conflictBaselineCount = conflictBaselineCount,
            willImportProfile = profileToInsert != null,
            profileConflict = profileConflict,
            includesMedia = manifest.includesMedia,
            mediaFilesToRestore = mediaPathsToRestore.size,
            mediaBytesToRestore = mediaBytesToRestore,
            skippedItems = skipped,
            warnings = warnings
        )

        return WorkoutRestorePlan(
            preview = preview,
            profileToInsert = profileToInsert,
            existingPrimaryProfileId = existingPrimary?.id,
            setDecisions = setDecisions,
            sessionsToInsert = sessionsToInsert,
            matchedSessionIds = matchedSessionIds,
            baselinesToInsert = baselinesToInsert,
            mediaPathsToRestore = mediaPathsToRestore
        )
    }
}
