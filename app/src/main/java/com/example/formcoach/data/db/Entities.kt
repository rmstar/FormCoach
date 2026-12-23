package com.example.formcoach.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * PRD Section 12: Room data model (all persisted timestamps are in raw recording time t_rec per REC-4).
 */
@Entity(tableName = "lifter_profiles")
data class LifterProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "height_cm") val heightCm: Double = 175.0,
    @ColumnInfo(name = "units") val units: String = "lb",
    @ColumnInfo(name = "experience_level") val experienceLevel: String = "INTERMEDIATE",
    @ColumnInfo(name = "coach_notes") val coachNotes: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(
    tableName = "baselines",
    indices = [Index("lifter_id"), Index("lift", "variant")]
)
data class BaselineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "lifter_id") val lifterId: Long,
    @ColumnInfo(name = "lift") val lift: String,
    @ColumnInfo(name = "variant") val variant: String,
    @ColumnInfo(name = "start_angles") val startAnglesJson: String,
    @ColumnInfo(name = "rom_cm") val romCm: Double,
    @ColumnInfo(name = "reference_rep_id") val referenceRepId: Long?,
    @ColumnInfo(name = "normalized_landmark_sequence") val normalizedLandmarkSequenceJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(
    tableName = "sessions",
    indices = [Index("lifter_id")]
)
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "lifter_id") val lifterId: Long,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long?,
    @ColumnInfo(name = "notes") val notes: String = ""
)

@Entity(
    tableName = "sets",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("session_id"), Index("lift"), Index("created_at"), Index("status")]
)
data class SetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "session_id") val sessionId: Long,
    @ColumnInfo(name = "lift") val lift: String,
    @ColumnInfo(name = "variant") val variant: String,
    @ColumnInfo(name = "load") val load: Double?,
    @ColumnInfo(name = "units") val units: String,
    @ColumnInfo(name = "target_reps") val targetReps: Int?,
    @ColumnInfo(name = "cue_mode") val cueMode: String,
    @ColumnInfo(name = "camera_facing") val cameraFacing: String,
    @ColumnInfo(name = "near_side") val nearSide: String,
    @ColumnInfo(name = "framing_status") val framingStatus: String,
    @ColumnInfo(name = "scale_px_per_cm") val scalePxPerCm: Double,
    @ColumnInfo(name = "video_uri") val videoUri: String?,
    @ColumnInfo(name = "proxy_video_uri") val proxyVideoUri: String? = null,
    @ColumnInfo(name = "landmark_file_uri") val landmarkFileUri: String? = null,
    @ColumnInfo(name = "video_duration") val videoDurationMs: Long,
    @ColumnInfo(name = "trimmed_start") val trimmedStartMs: Long,
    @ColumnInfo(name = "trimmed_end") val trimmedEndMs: Long,
    @ColumnInfo(name = "recording_fps") val recordingFps: Int,
    @ColumnInfo(name = "pose_fps_stats") val poseFpsStatsJson: String,
    @ColumnInfo(name = "status") val status: String, // recorded / rules_only / queued / analyzed / failed
    @ColumnInfo(name = "notes") val notes: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** Lifter's one-tap "How hard was that set?" rating (RIR-based RPE 5–10), null when not rated. */
    @ColumnInfo(name = "user_rpe") val userRpe: Double? = null,
    /** True when the lifter picked the variation (setup pin or "Change variation"); repairs/AI never relabel it. */
    @ColumnInfo(name = "variant_user_selected", defaultValue = "0") val variantUserSelected: Boolean = false,
    /**
     * SEG-2 count-only fallback: reps counted when the camera could not follow the arms through each rep
     * (0 = not used). These reps have no rows in `reps`, so they never reach bar speed, effort or trends.
     */
    @ColumnInfo(name = "count_only_reps", defaultValue = "0") val countOnlyReps: Int = 0,
    /** FB-7: how the set's reps were arrived at (a SetAnalysisSource name). */
    @ColumnInfo(name = "analysis_source", defaultValue = "MEASURED") val analysisSource: String = "MEASURED",
    /** FB-1: why the set was not measured on the phone (a SetAnalysisReason name). */
    @ColumnInfo(name = "analysis_reason", defaultValue = "NONE") val analysisReason: String = "NONE",
    /** FB-4: the lift the set was filmed as, when the app relabelled it after the AI review saw another lift. */
    @ColumnInfo(name = "filmed_as_lift") val filmedAsLift: String? = null,
    /** FB-4: the lifter undid a relabel; the lift is never changed again. */
    @ColumnInfo(name = "lift_relabel_undone", defaultValue = "0") val liftRelabelUndone: Boolean = false,
    /** FB-8: the lift the latest AI review saw (a LiftType name), kept as a label. */
    @ColumnInfo(name = "ai_detected_lift") val aiDetectedLift: String? = null,
    /** FB-5/FB-8: the reps the latest AI review counted, as a JSON list of AiRepTime in raw recording time. */
    @ColumnInfo(name = "ai_rep_times_json") val aiRepTimesJson: String? = null,
    /** FB-8: where the latest AI review saw the lifter (LifterBoxDto JSON). */
    @ColumnInfo(name = "ai_lifter_box_json") val aiLifterBoxJson: String? = null,
    /** FRG-1: how much of the set the camera followed (FollowScore JSON); null until the set is analyzed or re-checked. */
    @ColumnInfo(name = "follow_score_json") val followScoreJson: String? = null,
    /** PLT-1: single-frame Gemini barbell plate anchor box (PlateAnchorBox JSON) cached per set. */
    @ColumnInfo(name = "ai_plate_box_json") val aiPlateBoxJson: String? = null,
    /** VAR-3 (M_VAR1): one-tap squat variation suggested by a single AI review before 2-set confirmation. */
    @ColumnInfo(name = "ai_suggested_variant") val aiSuggestedVariant: String? = null
)

@Entity(
    tableName = "reps",
    foreignKeys = [
        ForeignKey(
            entity = SetEntity::class,
            parentColumns = ["id"],
            childColumns = ["set_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("set_id")]
)
data class RepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "index") val repIndex: Int,
    @ColumnInfo(name = "counted") val counted: Boolean,
    @ColumnInfo(name = "phase_timestamps") val phaseTimestampsJson: String, // in t_rec (REC-4)
    @ColumnInfo(name = "durations") val durationsJson: String,
    @ColumnInfo(name = "rom_cm") val romCm: Double,
    @ColumnInfo(name = "bar_path") val barPathJson: String,
    @ColumnInfo(name = "max_bar_deviation_cm") val maxBarDeviationCm: Double,
    @ColumnInfo(name = "peak_velocity") val peakVelocityMpS: Double,
    @ColumnInfo(name = "mean_velocity") val meanVelocityMpS: Double,
    @ColumnInfo(name = "angles_at_key_instants") val anglesAtKeyInstantsJson: String,
    @ColumnInfo(name = "hip_shoulder_rise_ratio") val hipShoulderRiseRatio: Double?,
    @ColumnInfo(name = "faults") val faultsSummaryJson: String,
    @ColumnInfo(name = "not_evaluated") val notEvaluatedJson: String,
    @ColumnInfo(name = "is_reference") val isReference: Boolean = false
)

@Entity(
    tableName = "faults",
    foreignKeys = [
        ForeignKey(
            entity = RepEntity::class,
            parentColumns = ["id"],
            childColumns = ["rep_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("rep_id"), Index("fault_id")]
)
data class FaultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "rep_id") val repId: Long,
    @ColumnInfo(name = "fault_id") val faultId: String,
    @ColumnInfo(name = "severity") val severity: Int,
    @ColumnInfo(name = "confidence") val confidence: Double,
    @ColumnInfo(name = "phase") val phase: String,
    @ColumnInfo(name = "frame_range") val frameRangeJson: String,
    @ColumnInfo(name = "measured_value") val measuredValue: Double,
    @ColumnInfo(name = "threshold_used") val thresholdUsed: Double,
    @ColumnInfo(name = "cue_spoken") val cueSpoken: Boolean,
    @ColumnInfo(name = "cue_text") val cueText: String?,
    /** Exact moment (raw recording ms) the rule measured the fault; drives Video-tab jump/auto-pause and markers. */
    @ColumnInfo(name = "moment_ms") val momentMs: Long? = null,
    /** What measured_value means ("ratio", "deg", "cm", "s"). */
    @ColumnInfo(name = "metric_unit") val metricUnit: String? = null
)

@Entity(
    tableName = "cue_logs",
    foreignKeys = [
        ForeignKey(
            entity = SetEntity::class,
            parentColumns = ["id"],
            childColumns = ["set_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("set_id")]
)
data class CueLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "timestamp") val timestampMs: Long, // in t_rec (REC-4)
    @ColumnInfo(name = "fault_id") val faultIdOrEvent: String,
    @ColumnInfo(name = "text") val text: String,
    @ColumnInfo(name = "trigger_values") val triggerValues: String,
    /** The cue arbiter decided to speak this cue. Not proof that audio was played. */
    @ColumnInfo(name = "delivered") val delivered: Boolean,
    @ColumnInfo(name = "suppressed_reason") val suppressedReason: String?,
    /** CUE-10: the audio engine reported that playback of this cue started. Rows from before v11 are false. */
    @ColumnInfo(name = "spoken") val spoken: Boolean = false
)

@Entity(
    tableName = "coach_reports",
    foreignKeys = [
        ForeignKey(
            entity = SetEntity::class,
            parentColumns = ["id"],
            childColumns = ["set_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("set_id")]
)
data class CoachReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "model") val model: String,
    @ColumnInfo(name = "mode") val mode: String, // flash / deep / default / rules_only
    @ColumnInfo(name = "request_token_estimate") val requestTokenEstimate: Int,
    @ColumnInfo(name = "prompt_tokens") val promptTokenCount: Int = 0,
    @ColumnInfo(name = "candidates_tokens") val candidatesTokenCount: Int = 0,
    @ColumnInfo(name = "thoughts_tokens") val thoughtsTokenCount: Int = 0,
    @ColumnInfo(name = "cached_tokens") val cachedTokenCount: Int = 0,
    @ColumnInfo(name = "actual_cost_usd") val actualCostUsd: Double = 0.0,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long,
    @ColumnInfo(name = "time_to_summary_ms") val timeToSummaryMs: Long = 0L,
    @ColumnInfo(name = "raw_json") val rawJson: String,
    @ColumnInfo(name = "schema_failed_raw_output") val schemaFailedRawOutput: String? = null,
    @ColumnInfo(name = "summary") val summary: String,
    @ColumnInfo(name = "issues") val issuesJson: String,
    @ColumnInfo(name = "positives") val positivesJson: String,
    @ColumnInfo(name = "next_set_focus") val nextSetFocus: String,
    @ColumnInfo(name = "safety_flag") val safetyFlag: Boolean,
    @ColumnInfo(name = "disagreement_notes") val disagreementNotes: String?,
    @ColumnInfo(name = "camera_feedback") val cameraFeedback: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /**
     * S2S-4: the set this review was compared with (the previous set that was described in its request); null
     * when it was compared with none, and for every review made before 2026-12-11. Not a foreign key: deleting
     * that set must not delete this review.
     */
    @ColumnInfo(name = "compared_with_set_id") val comparedWithSetId: Long? = null
)

@Entity(
    tableName = "snippets",
    foreignKeys = [
        ForeignKey(
            entity = CoachReportEntity::class,
            parentColumns = ["id"],
            childColumns = ["report_issue_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("report_issue_id")]
)
data class SnippetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "report_issue_id") val reportId: Long,
    @ColumnInfo(name = "issue_fault_id") val issueFaultId: String,
    @ColumnInfo(name = "rep_indices") val repIndicesJson: String,
    @ColumnInfo(name = "start_ts") val startTsRawMs: Long, // in t_rec (REC-4)
    @ColumnInfo(name = "end_ts") val endTsRawMs: Long,     // in t_rec (REC-4)
    @ColumnInfo(name = "file_uri") val fileUri: String?,
    @ColumnInfo(name = "overlay_config") val overlayConfigJson: String
)

@Entity(
    tableName = "feedback",
    indices = [Index("report_issue_id"), Index("report_id", "issue_index")]
)
data class FeedbackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "report_issue_id") val reportIssueId: Long,
    @ColumnInfo(name = "report_id") val reportId: Long = reportIssueId,
    @ColumnInfo(name = "issue_index") val issueIndex: Int = 0,
    @ColumnInfo(name = "issue_fault_id") val issueFaultId: String = "",
    @ColumnInfo(name = "thumbs") val thumbs: String, // up / down
    @ColumnInfo(name = "note") val note: String?
)

/** CUE-12 (M_FB1): Projection joining feedback with its set lift and report timestamp (no schema migration). */
data class FeedbackWithLiftRow(
    @ColumnInfo(name = "lift") val lift: String,
    @ColumnInfo(name = "issue_fault_id") val issueFaultId: String,
    @ColumnInfo(name = "thumbs") val thumbs: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

/**
 * DEV-8: Per-rep ground-truth label recorded BEFORE viewing the Gemini debrief to avoid anchoring.
 */
@Entity(
    tableName = "ground_truth_rep_labels",
    foreignKeys = [
        ForeignKey(
            entity = SetEntity::class,
            parentColumns = ["id"],
            childColumns = ["set_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["set_id", "rep_number"], unique = true)]
)
data class GroundTruthRepLabelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "rep_number") val repNumber: Int,
    @ColumnInfo(name = "fault_ids_json") val faultIdsJson: String,
    @ColumnInfo(name = "max_severity") val maxSeverity: Int,
    @ColumnInfo(name = "primary_fault_clip_sec") val primaryFaultClipSec: Double?,
    @ColumnInfo(name = "is_deliberate_fault") val isDeliberateExaggeratedFault: Boolean = false,
    @ColumnInfo(name = "free_text_note") val freeTextNote: String = "",
    @ColumnInfo(name = "labeled_blind") val labeledBeforeReportViewed: Boolean = true,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/**
 * DEV-8 & Section 19: Post-reveal owner rating of a Gemini debrief variant on a set.
 */
@Entity(
    tableName = "set_eval_ratings",
    foreignKeys = [
        ForeignKey(
            entity = SetEntity::class,
            parentColumns = ["id"],
            childColumns = ["set_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("set_id"), Index("report_id")]
)
data class SetEvalRatingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "report_id") val reportId: Long,
    @ColumnInfo(name = "variant_tag") val variantTag: String,
    @ColumnInfo(name = "issue_ratings_json") val issueRatingsJson: String,
    @ColumnInfo(name = "actionability_score") val actionabilityScore: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

/**
 * ASK-6 / ASK-8: one follow-up question on a feedback card and the AI's answer. Threads are keyed by set and
 * card ([issueKey] is the card's fault id), so they survive a re-run of the AI review, and are deleted with the set.
 */
@Entity(
    tableName = "issue_questions",
    foreignKeys = [
        ForeignKey(
            entity = SetEntity::class,
            parentColumns = ["id"],
            childColumns = ["set_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["set_id", "issue_key"])]
)
data class IssueQuestionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "issue_key") val issueKey: String,
    @ColumnInfo(name = "question") val question: String,
    @ColumnInfo(name = "answer") val answer: String,
    @ColumnInfo(name = "asked_by_voice") val askedByVoice: Boolean,
    /** True when the set's video was sent again for this answer ("Look at the video again"). */
    @ColumnInfo(name = "used_video") val usedVideo: Boolean,
    @ColumnInfo(name = "model") val model: String,
    @ColumnInfo(name = "prompt_tokens") val promptTokenCount: Int,
    @ColumnInfo(name = "candidates_tokens") val candidatesTokenCount: Int,
    @ColumnInfo(name = "thoughts_tokens") val thoughtsTokenCount: Int,
    @ColumnInfo(name = "cached_tokens") val cachedTokenCount: Int,
    @ColumnInfo(name = "cost_usd") val costUsd: Double,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

/** PLT-19: the bar travel of one counted rep of a plate-measured set. A query result, not a table. */
data class PlateSetRepTravel(
    @ColumnInfo(name = "set_id") val setId: Long,
    @ColumnInfo(name = "rom_cm") val romCm: Double
)
