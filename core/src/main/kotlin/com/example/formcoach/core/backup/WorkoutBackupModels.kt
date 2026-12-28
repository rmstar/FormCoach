package com.example.formcoach.core.backup

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * PRD Section 12 (`DATA-1`–`DATA-3`, ADR 20):
 * Pure-Kotlin, portable workout backup models covering all 13 Room v13 entities with zero device-specific
 * file paths, credentials, API keys, settings, or diagnostics (`SEC-1`, `PRIV-1`, `TEST-4`).
 */
object WorkoutBackupFormat {
    const val FORMAT_ID: String = "formcoach_workout_backup"
    const val VERSION: Int = 1
    const val MAX_SUPPORTED_SCHEMA_VERSION: Int = 13

    const val MANIFEST_ENTRY: String = "manifest.json"
    const val DATA_ENTRY: String = "data.json"
    const val MEDIA_PREFIX: String = "media/"

    const val MEDIA_KIND_VIDEO: String = "video"
    const val MEDIA_KIND_SNIPPET: String = "snippet"
    const val MEDIA_KIND_LANDMARK: String = "landmark"
    val ALLOWED_MEDIA_KINDS: Set<String> = setOf(MEDIA_KIND_VIDEO, MEDIA_KIND_SNIPPET, MEDIA_KIND_LANDMARK)

    /** Hard decompression caps to guard against malformed or adversarial archives. */
    const val MAX_MANIFEST_BYTES: Long = 2L * 1024L * 1024L
    const val MAX_DATA_JSON_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_MEDIA_ENTRIES: Int = 10_000

    /** Minimum free-space headroom required while staging or committing restored media (16 MiB). */
    const val MIN_FREE_SPACE_HEADROOM_BYTES: Long = 16L * 1024L * 1024L

    @OptIn(ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = false
    }
}

@Serializable
data class BackupRecordCounts(
    val lifterProfiles: Int = 0,
    val baselines: Int = 0,
    val sessions: Int = 0,
    val sets: Int = 0,
    val reps: Int = 0,
    val faults: Int = 0,
    val cueLogs: Int = 0,
    val coachReports: Int = 0,
    val snippets: Int = 0,
    val feedback: Int = 0,
    val groundTruthRepLabels: Int = 0,
    val setEvalRatings: Int = 0,
    val issueQuestions: Int = 0
)

@Serializable
data class BackupMediaEntry(
    val entryPath: String,
    val kind: String,
    val sha256: String,
    val sizeBytes: Long
)

@Serializable
data class WorkoutBackupManifest(
    val format: String = WorkoutBackupFormat.FORMAT_ID,
    val version: Int = WorkoutBackupFormat.VERSION,
    val schemaVersion: Int = WorkoutBackupFormat.MAX_SUPPORTED_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val timeZoneId: String,
    val appVersionName: String,
    val includesMedia: Boolean,
    val dataSha256: String,
    val dataBytes: Long,
    val counts: BackupRecordCounts,
    val media: List<BackupMediaEntry> = emptyList()
)

@Serializable
data class BackupLifterProfile(
    val id: Long,
    val heightCm: Double,
    val units: String,
    val experienceLevel: String,
    val coachNotes: String = "",
    val createdAt: Long
)

@Serializable
data class BackupBaseline(
    val id: Long,
    val lifterId: Long,
    val lift: String,
    val variant: String,
    val startAnglesJson: String,
    val romCm: Double,
    val referenceRepId: Long? = null,
    val normalizedLandmarkSequenceJson: String,
    val createdAt: Long
)

@Serializable
data class BackupSession(
    val id: Long,
    val lifterId: Long,
    val startedAt: Long,
    val endedAt: Long? = null,
    val notes: String = ""
)

@Serializable
data class BackupSet(
    val id: Long,
    val sessionId: Long,
    val lift: String,
    val variant: String,
    val load: Double? = null,
    val units: String,
    val targetReps: Int? = null,
    val cueMode: String,
    val cameraFacing: String,
    val nearSide: String,
    val framingStatus: String,
    val scalePxPerCm: Double,
    /** Archive-relative entry path (e.g. `media/m_0001_video.mp4`), never a device filesystem path. */
    val videoMediaPath: String? = null,
    /** Archive-relative entry path for stored pose landmarks, never a device filesystem path. */
    val landmarkMediaPath: String? = null,
    val videoDurationMs: Long,
    val trimmedStartMs: Long,
    val trimmedEndMs: Long,
    val recordingFps: Int,
    val poseFpsStatsJson: String,
    val status: String,
    val notes: String = "",
    val createdAt: Long,
    val userRpe: Double? = null,
    val variantUserSelected: Boolean = false,
    val countOnlyReps: Int = 0,
    val analysisSource: String = "MEASURED",
    val analysisReason: String = "NONE",
    val filmedAsLift: String? = null,
    val liftRelabelUndone: Boolean = false,
    val aiDetectedLift: String? = null,
    val aiRepTimesJson: String? = null,
    val aiLifterBoxJson: String? = null,
    val followScoreJson: String? = null,
    val aiPlateBoxJson: String? = null,
    val aiSuggestedVariant: String? = null
)

@Serializable
data class BackupRep(
    val id: Long,
    val setId: Long,
    val repIndex: Int,
    val counted: Boolean,
    val phaseTimestampsJson: String,
    val durationsJson: String,
    val romCm: Double,
    val barPathJson: String,
    val maxBarDeviationCm: Double,
    val peakVelocityMpS: Double,
    val meanVelocityMpS: Double,
    val anglesAtKeyInstantsJson: String,
    val hipShoulderRiseRatio: Double? = null,
    val faultsSummaryJson: String,
    val notEvaluatedJson: String,
    val isReference: Boolean = false
)

@Serializable
data class BackupFault(
    val id: Long,
    val repId: Long,
    val faultId: String,
    val severity: Int,
    val confidence: Double,
    val phase: String,
    val frameRangeJson: String,
    val measuredValue: Double,
    val thresholdUsed: Double,
    val cueSpoken: Boolean,
    val cueText: String? = null,
    val momentMs: Long? = null,
    val metricUnit: String? = null
)

@Serializable
data class BackupCueLog(
    val id: Long,
    val setId: Long,
    val timestampMs: Long,
    val faultIdOrEvent: String,
    val text: String,
    val triggerValues: String,
    val delivered: Boolean,
    val suppressedReason: String? = null,
    val spoken: Boolean = false
)

@Serializable
data class BackupCoachReport(
    val id: Long,
    val setId: Long,
    val model: String,
    val mode: String,
    val requestTokenEstimate: Int,
    val promptTokenCount: Int = 0,
    val candidatesTokenCount: Int = 0,
    val thoughtsTokenCount: Int = 0,
    val cachedTokenCount: Int = 0,
    val actualCostUsd: Double = 0.0,
    val latencyMs: Long,
    val timeToSummaryMs: Long = 0L,
    val rawJson: String,
    val schemaFailedRawOutput: String? = null,
    val summary: String,
    val issuesJson: String,
    val positivesJson: String,
    val nextSetFocus: String,
    val safetyFlag: Boolean,
    val disagreementNotes: String? = null,
    val cameraFeedback: String? = null,
    val createdAt: Long,
    val comparedWithSetId: Long? = null
)

@Serializable
data class BackupSnippet(
    val id: Long,
    val reportId: Long,
    val issueFaultId: String,
    val repIndicesJson: String,
    val startTsRawMs: Long,
    val endTsRawMs: Long,
    /** Archive-relative entry path (e.g. `media/m_0002_snippet.mp4`), never a device filesystem path. */
    val mediaPath: String? = null,
    val overlayConfigJson: String
)

@Serializable
data class BackupFeedback(
    val id: Long,
    val reportIssueId: Long,
    val reportId: Long,
    val issueIndex: Int,
    val issueFaultId: String,
    val thumbs: String,
    val note: String? = null
)

@Serializable
data class BackupGroundTruthRepLabel(
    val id: Long,
    val setId: Long,
    val repNumber: Int,
    val faultIdsJson: String,
    val maxSeverity: Int,
    val primaryFaultClipSec: Double? = null,
    val isDeliberateExaggeratedFault: Boolean = false,
    val freeTextNote: String = "",
    val labeledBeforeReportViewed: Boolean = true,
    val updatedAt: Long
)

@Serializable
data class BackupSetEvalRating(
    val id: Long,
    val setId: Long,
    val reportId: Long,
    val variantTag: String,
    val issueRatingsJson: String,
    val actionabilityScore: Int,
    val createdAt: Long
)

@Serializable
data class BackupIssueQuestion(
    val id: Long,
    val setId: Long,
    val issueKey: String,
    val question: String,
    val answer: String,
    val askedByVoice: Boolean,
    val usedVideo: Boolean,
    val model: String,
    val promptTokenCount: Int,
    val candidatesTokenCount: Int,
    val thoughtsTokenCount: Int,
    val cachedTokenCount: Int,
    val costUsd: Double,
    val latencyMs: Long,
    val createdAt: Long
)

@Serializable
data class WorkoutBackupPayload(
    val lifterProfiles: List<BackupLifterProfile> = emptyList(),
    val baselines: List<BackupBaseline> = emptyList(),
    val sessions: List<BackupSession> = emptyList(),
    val sets: List<BackupSet> = emptyList(),
    val reps: List<BackupRep> = emptyList(),
    val faults: List<BackupFault> = emptyList(),
    val cueLogs: List<BackupCueLog> = emptyList(),
    val coachReports: List<BackupCoachReport> = emptyList(),
    val snippets: List<BackupSnippet> = emptyList(),
    val feedback: List<BackupFeedback> = emptyList(),
    val groundTruthRepLabels: List<BackupGroundTruthRepLabel> = emptyList(),
    val setEvalRatings: List<BackupSetEvalRating> = emptyList(),
    val issueQuestions: List<BackupIssueQuestion> = emptyList()
) {
    fun counts(): BackupRecordCounts = BackupRecordCounts(
        lifterProfiles = lifterProfiles.size,
        baselines = baselines.size,
        sessions = sessions.size,
        sets = sets.size,
        reps = reps.size,
        faults = faults.size,
        cueLogs = cueLogs.size,
        coachReports = coachReports.size,
        snippets = snippets.size,
        feedback = feedback.size,
        groundTruthRepLabels = groundTruthRepLabels.size,
        setEvalRatings = setEvalRatings.size,
        issueQuestions = issueQuestions.size
    )
}

/** Pre-save summary displayed in Settings before creating a FormCoach backup (`DATA-2`). */
data class BackupExportEstimate(
    val counts: BackupRecordCounts,
    val videoCount: Int,
    val snippetCount: Int,
    val landmarkCount: Int,
    val mediaBytes: Long,
    val estimatedJsonBytes: Long,
    val missingMediaCount: Int
) {
    val totalMediaFiles: Int get() = videoCount + snippetCount + landmarkCount
    fun totalEstimatedBytes(includeMedia: Boolean): Long =
        estimatedJsonBytes + if (includeMedia) mediaBytes else 0L
}
