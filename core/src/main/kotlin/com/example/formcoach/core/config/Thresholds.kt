package com.example.formcoach.core.config

import kotlinx.serialization.Serializable

/**
 * PRD Section 0 (#3, #6), Sections 5–9, DEV-4:
 * All numeric thresholds, model IDs, fps, media resolution, and thinking level are named
 * constants surfaced in Settings with a reset-to-defaults action. Never inline them.
 */
@Serializable
enum class LiftType(val displayName: String) {
    DEADLIFT("Deadlift"),
    BACK_SQUAT("Back Squat"),
    BENCH_PRESS("Bench Press"),
    OVERHEAD_PRESS("Overhead Press")
}

@Serializable
enum class LiftVariant(val displayName: String, val liftType: LiftType) {
    CONVENTIONAL("Conventional", LiftType.DEADLIFT),
    SUMO("Sumo", LiftType.DEADLIFT),
    STRAIGHT_LEG("Straight-Leg / RDL", LiftType.DEADLIFT),
    HIGH_BAR("Barbell (High Bar)", LiftType.BACK_SQUAT),
    LOW_BAR("Barbell (Low Bar)", LiftType.BACK_SQUAT),
    SSB("SSB Squat", LiftType.BACK_SQUAT),
    BOX_BARBELL("Box Squat (Barbell)", LiftType.BACK_SQUAT),
    BOX_SSB("Box Squat (SSB)", LiftType.BACK_SQUAT),
    FLAT_BENCH("Flat Bench", LiftType.BENCH_PRESS),
    PAUSED_BENCH("Paused Bench", LiftType.BENCH_PRESS),
    CLOSE_GRIP_BENCH("Close-Grip Bench", LiftType.BENCH_PRESS),
    INCLINE_BENCH("Incline Bench", LiftType.BENCH_PRESS),
    STRICT_PRESS("Strict Press", LiftType.OVERHEAD_PRESS),
    PUSH_PRESS("Push Press", LiftType.OVERHEAD_PRESS);

    /**
     * Lifter-facing exercise name used for set titles, Trends & VBT variation tabs, and tables
     * (e.g. "SSB Box Squat", "Sumo Deadlift", "Close-Grip Bench Press").
     */
    val fullName: String
        get() = when (this) {
            CONVENTIONAL -> "Conventional Deadlift"
            SUMO -> "Sumo Deadlift"
            STRAIGHT_LEG -> "Straight-Leg Deadlift / RDL"
            HIGH_BAR -> "High Bar Squat"
            LOW_BAR -> "Low Bar Squat"
            SSB -> "SSB Squat"
            BOX_BARBELL -> "Box Squat"
            BOX_SSB -> "SSB Box Squat"
            FLAT_BENCH -> "Bench Press"
            PAUSED_BENCH -> "Paused Bench Press"
            CLOSE_GRIP_BENCH -> "Close-Grip Bench Press"
            INCLINE_BENCH -> "Incline Bench Press"
            STRICT_PRESS -> "Strict Press"
            PUSH_PRESS -> "Push Press"
        }

    val isSsb: Boolean
        get() = this == SSB || this == BOX_SSB

    val isBoxSquat: Boolean
        get() = this == BOX_BARBELL || this == BOX_SSB

    val isPushPress: Boolean
        get() = this == PUSH_PRESS

    val isPausedBench: Boolean
        get() = this == PAUSED_BENCH

    val isInclineBench: Boolean
        get() = this == INCLINE_BENCH
}

@Serializable
enum class SquatDepthMode {
    COMPETITION,
    PARALLEL
}

@Serializable
enum class CueTimingMode(val label: String) {
    MODE_A("Between reps (Recommended)"),
    MODE_B("During descent + between reps"),
    MODE_C("Silent (post-set review only)")
}

@Serializable
enum class MediaResolution(val apiValue: String, val videoTokensPerFrame: Int, val imageTokens: Int) {
    LOW("MEDIA_RESOLUTION_LOW", 70, 280),
    MEDIUM("MEDIA_RESOLUTION_MEDIUM", 70, 560),
    HIGH("MEDIA_RESOLUTION_HIGH", 280, 1120)
}

@Serializable
enum class ThinkingLevel(val apiValue: String, val estimatedThinkingTokens: Int) {
    LOW("LOW", 3_000),
    MEDIUM("MEDIUM", 8_000)
}

@Serializable
enum class UploadPolicy(val label: String) {
    WIFI_ONLY("On Wi-Fi only"),
    ANY_NETWORK("Wi-Fi or mobile data"),
    ASK_EVERY_TIME("Ask me each time"),
    NEVER("Never upload (stay offline)")
}

/** PLT-16: Controls whether barbell plate localization runs on-device first, via cloud AI first, or strictly offline. */
@Serializable
enum class PlateDetectionMode(val label: String) {
    OFFLINE_FIRST("On-device first (Recommended)"),
    GEMINI_FIRST("Cloud AI first"),
    OFFLINE_ONLY("On-device only (offline)")
}

@Serializable
enum class RecordingPreset(
    val label: String,
    val widthPx: Int,
    val heightPx: Int,
    val fps: Int,
    val targetBitrateBps: Int,
    val transcodeProxyForUpload: Boolean
) {
    UPLOAD_720P_30_2_5MBPS("Default (720p30 @ 2.5 Mbps)", 1280, 720, 30, 2_500_000, false),
    HIGH_QUALITY_1080P_30("High quality (1080p30 + proxy)", 1920, 1080, 30, 16_000_000, true),
    HIGH_FPS_720P_60_4MBPS("720p60 @ 4 Mbps", 1280, 720, 60, 4_000_000, false)
}

@Serializable
enum class LoadUnits(val symbol: String) {
    KG("kg"),
    LB("lb")
}

@Serializable
enum class CameraFacing {
    REAR,
    FRONT
}

@Serializable
data class ModelAndAppSettings(
    val debriefModelId: String = DEFAULT_DEBRIEF_MODEL_ID,
    /** True once the lifter explicitly edits debriefModelId in Settings; allows safe default upgrades on older installs. */
    val debriefModelUserSelected: Boolean = false,
    val flashModelId: String = DEFAULT_FLASH_MODEL_ID,
    val samplingFpsShortClip: Int = DEFAULT_SAMPLING_FPS_SHORT,
    val samplingFpsLongClip: Int = DEFAULT_SAMPLING_FPS_LONG,
    val videoMediaResolution: MediaResolution = MediaResolution.LOW,
    val keyframeMediaResolution: MediaResolution = MediaResolution.MEDIUM,
    val thinkingLevel: ThinkingLevel = ThinkingLevel.LOW,
    val agenticVideoMode: Boolean = false,
    val uploadPolicy: UploadPolicy = UploadPolicy.WIFI_ONLY,
    val recordingPreset: RecordingPreset = RecordingPreset.UPLOAD_720P_30_2_5MBPS,
    val recordAudio: Boolean = false,
    val cueTimingMode: CueTimingMode = CueTimingMode.MODE_A,
    val cueVolume: Float = 1.0f,
    val positiveReinforcementEnabled: Boolean = true,
    val countRepsAloud: Boolean = false,
    val dimPreviewDuringSet: Boolean = false,
    val defaultUnits: LoadUnits = LoadUnits.LB,
    /** True once the lifter explicitly picks kg/lb; until then the app default (lb) applies. */
    val defaultUnitsUserSelected: Boolean = false,
    val rawVideoRetentionDays: Int = 14,
    /**
     * REC-6: hours the untrimmed recording is kept beside the stored clip, so a clip that was cut wrongly can
     * still be recovered. 0 deletes it as soon as the clip exists.
     */
    val retainUntrimmedRecordingHours: Int = DEFAULT_RETAIN_UNTRIMMED_RECORDING_HOURS,
    /** True once the lifter explicitly picks a retention time; until then the app default applies. */
    val retainUntrimmedRecordingHoursUserSelected: Boolean = false,
    val developerModeEnabled: Boolean = false,
    val developerModeUserSelected: Boolean = false,
    val debugOverlayEnabled: Boolean = false,
    val squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
    val postRepEnrichmentEnabled: Boolean = false,
    val voiceCommandsEnabled: Boolean = false,
    /** SEG-4 (M_TRK2): independent toggle to auto-stop recording after a completed rep + walk-off. */
    val autoEndSetEnabled: Boolean = true,
    val disclaimerAcknowledged: Boolean = false,
    val tokenCalibrationMultiplier: Double = 1.0,
    val evaluationGcsBucketUri: String = DEFAULT_EVAL_GCS_BUCKET_URI,
    /** ASK-7: model that answers follow-up questions on feedback cards. */
    val askAiModelId: String = DEFAULT_ASK_AI_MODEL_ID,
    /** ASK-4/ASK-7: the longest answer the lifter is shown, in sentences. */
    val askAiMaxSentences: Int = DEFAULT_ASK_AI_MAX_SENTENCES,
    /** ASK-5/ASK-7: read the answer aloud when the question was asked by voice (typed questions stay silent). */
    val askAiSpeakVoiceAnswers: Boolean = true,
    /** ASK-3/ASK-7: how many earlier questions and answers on the same card are sent along with a new question. */
    val askAiMaxPriorTurns: Int = DEFAULT_ASK_AI_MAX_PRIOR_TURNS,
    /** TRK-4: after the first rep of a set, say so when the camera lost the lifter during it. */
    val firstRepTrackingCheckEnabled: Boolean = true,
    /** PLT-1/PLT-8: model used for the single-frame barbell plate bounding-box lookup. */
    val plateLocatorModelId: String = DEFAULT_PLATE_LOCATOR_MODEL_ID,
    /** TRK-2/TRK-3 (M_TRK3, ADR 24): model used for the pre-set single-frame camera check fallback. */
    val cameraCheckModelId: String = DEFAULT_CAMERA_CHECK_MODEL_ID,
    /** PLT-16: offline-first (default), cloud-first, or offline-only barbell plate localization. */
    val plateDetectionMode: PlateDetectionMode = PlateDetectionMode.OFFLINE_FIRST
) {
    fun effectiveSamplingFps(clipDurationSec: Double): Int {
        return if (clipDurationSec <= ThresholdConfig.DEFAULT_SHORT_CLIP_MAX_SEC) {
            samplingFpsShortClip
        } else {
            samplingFpsLongClip
        }
    }

    companion object {
        const val DEFAULT_DEBRIEF_MODEL_ID = "gemini-helium"
        const val LEGACY_CARBON_MODEL_ID = "gemini-4-carbon"
        const val LEGACY_ARGON_MODEL_ID = "gemini-4-argon"
        const val DEFAULT_FLASH_MODEL_ID = "gemini-3.8-flash"
        /** ASK-7. Listed by the API for this project's key on 2026-11-16 (generateContent supported). */
        const val DEFAULT_ASK_AI_MODEL_ID = "gemini-4-hydrogen"
        /** PLT-1/PLT-8: fast model for single-frame plate grounding (~4 s, ~1,500 tokens). */
        const val DEFAULT_PLATE_LOCATOR_MODEL_ID = "gemini-4-hydrogen"
        /** TRK-2/TRK-3 (M_TRK3, ADR 24): default model for pre-set single-frame camera check fallback. */
        const val DEFAULT_CAMERA_CHECK_MODEL_ID = "gemini-helium"
        const val DEFAULT_ASK_AI_MAX_SENTENCES = 4
        const val DEFAULT_ASK_AI_MAX_PRIOR_TURNS = 6
        /** REC-6 (owner decision 2026-11-21): keep the untrimmed recording for a day by default. */
        const val DEFAULT_RETAIN_UNTRIMMED_RECORDING_HOURS = 24
        const val DEFAULT_SAMPLING_FPS_SHORT = 8
        const val DEFAULT_SAMPLING_FPS_LONG = 5
        const val DEFAULT_EVAL_GCS_BUCKET_URI = "gs://cdf-project-261000-formcoach-eval"
    }
}

@Serializable
data class ThresholdDescriptor(
    val key: String,
    val displayName: String,
    val section: String,
    val unit: String,
    val defaultValue: Double,
    val minValue: Double,
    val maxValue: Double
)

@Serializable
data class ReviewOverlayThresholds(
    /** DL-7 (a): hip vs shoulder rise is compared over this fraction of the bar's travel to the knee (PRD). */
    val dl7EarlyBarTravelFraction: Double = 0.30,
    /**
     * DL-7 / CUE-7 (M_DL7): max median pull-phase horizontal shoulder spread (`|x_L - x_R| / torsoLen`) allowed
     * before suppressing `DL-7` as `oblique_camera_view` (and omitting `hip_vs_shoulder_rise_ratio` from the
     * calibrated hybrid debrief payload). Separates true side-view deadlifts (`<= 0.155`) from oblique pulls
     * (`>= 0.213`) that `FramingEvaluator.classifyViewAngle` still labels `SIDE` due to its `0.30` floor.
     * `0.0` disables the oblique gate.
     */
    val dl7MaxShoulderXDiffRatio: Double = 0.18,
    /**
     * DL-9 / DL-10 (CUE-7): lockout checks are only made when the hip and knee angles can be measured in at least
     * this share of the frames around the top. When the plates hide the legs at the top (every rep of an RDL), a
     * lone frame caught on the way up or down is not the lockout, and the hip the trunk angle is measured from is
     * behind the plate too, so both checks are reported as not evaluated.
     */
    val dl9MinMeasuredLockoutFraction: Double = 0.5,
    /** Video tab Issues: how long playback pauses at the exact fault moment. */
    val ovlIssuePauseSec: Double = 1.5,
    /** Video tab Issues: playback speed when jumping to an issue. */
    val ovlIssueSlowMoSpeed: Double = 0.5,
    /** Video tab: the fault-moment drawing (current vs start torso) shows within this many seconds of the moment. */
    val ovlAnnotationMomentWindowSec: Double = 0.25,
    /** Filming cue: the camera must have lost the lifter (or the arm) for at least this long to show the still. */
    val ovlFilmingCueMinHiddenSec: Double = 0.5,
    /** Filming cue: the "last seen here" box is the visible joints' bounding box grown by this fraction of its size. */
    val ovlFilmingCueBoxPaddingFraction: Double = 0.15,
    /**
     * Filming cue: the lifter counts as "still there, but hidden" only when the body's centre before and after the
     * hidden stretch is within this fraction of the last-seen box's larger side (otherwise they walked away).
     */
    val ovlFilmingCueMaxDriftToBoxSize: Double = 0.6,
    /** Filming cue, bench: a rep is shown only when the arm was seen in at most this share of the rep's frames. */
    val ovlFilmingCueBenchMaxSeenFraction: Double = 0.5,
    /** TRK-2: "Coach, check camera" looks at the camera frames of the last this-many seconds. */
    val frmTrackingCheckWindowSec: Double = 2.0,
    /** TRK-2: a body part the lift needs must be seen in at least this share of those frames. */
    val frmTrackingCheckMinSeenFraction: Double = 0.8,
    /** TRK-2/TRK-4 (M_TRK1): minimum landmark visibility (0..1) for a joint to count as seen in the tracking check. */
    val frmTrackingCheckMinVisibility: Double = 0.5,
    /** TRK-2/TRK-4: with fewer camera frames than this the check does not give a verdict. */
    val frmTrackingCheckMinFrames: Double = 10.0,
    /** TRK-2/TRK-3 (M_TRK3, ADR 24): enable single-frame Gemini fallback when "Coach, check camera" returns NO_LIFTER (`>= 0.5` on). */
    val frmCloudCameraCheckEnabled: Double = 1.0,
    /** TRK-2/TRK-3 (M_TRK3, ADR 24): HTTP read timeout (seconds) for the pre-set Gemini camera check call. */
    val frmCameraCheckTimeoutSec: Double = 10.0,
    /** TRK-2/TRK-3 (M_TRK3, ADR 24): max long-edge pixels when encoding the single-frame camera check JPEG. */
    val frmCameraCheckMaxEdgePx: Double = 768.0,
    /** TRK-4: after the first rep, a warning is spoken when a needed part was lost in at least this share of the rep. */
    val frmFirstRepMaxLostFraction: Double = 0.25,
    /** TRK-7: this long after Start with no start position found, the coach says so. */
    val frmStartNotFoundNoticeSec: Double = 6.0,
    /** TRK-6/TRK-7: a notice waits this long after the last thing the coach said ("Recording." included). */
    val frmNoticeGapAfterSpeechSec: Double = 1.5,
    /** FRM-9/TRK-6: the form-cue gate is judged over this much of the setup before the first rep. */
    val frmFormCueGateSettleSec: Double = 0.5,
    /**
     * FRM-9/TRK-6: once the coach has said it is counting only, form cues come back for the set when the picture
     * has been right for this long without a break before the first rep (the lifter moved the phone, not a
     * moment in which the lifter happened to look right).
     */
    val frmFormCueGateReopenSec: Double = 2.0,
    /** TRK-6: the notice is said in its short form when the previous set got the same one within this many minutes. */
    val frmShortNoticeWindowMin: Double = 30.0,
    /**
     * CUE-7 / FRM-9 (M_CUE2): minimum share of raw camera frames in a rep (or eccentric window) with a detected pose
     * required to speak a live form cue for that rep (0.0 disables the per-rep gate). Matches FRG-2's poor line (0.80):
     * on Dec 17 occluded side squats were 27%–67% pose coverage while clean sets were 99.7%–100%.
     */
    val liveCueMinRepPoseSeenFraction: Double = 0.80,
    /**
     * FRM-2 / TRK-2: shoulder-to-shoulder horizontal spread divided by torso length above which a camera angle
     * is clearly straight-on (front/rear or head/foot end of a bench), even when feet/ankles are staggered.
     */
    val frmBenchStraightOnMinShoulderTorsoRatio: Double = 0.85,
    /**
     * FRM-2 / TRK-2: maximum horizontal shoulder-mid-to-hip-mid offset divided by torso length for a bench
     * camera angle to count as straight-on (head/foot end). At a 35°–55° oblique angle the lying torso runs
     * diagonally across the frame (> 0.60), whereas straight-on aligns shoulders vertically above hips (< 0.20).
     */
    val frmBenchStraightOnMaxTorsoXRatio: Double = 0.35,
    /** REP-AI-1: ignore AI-reported rep counts above this plausible single-set cap so a bad number never corrupts a set. */
    val gemAiRepCountMaxPlausibleReps: Double = 50.0,
    /**
     * REP-AI-2 (owner decision 2026-11-22): when the AI review counts more reps than the phone measured, the
     * phone's reps are kept unless the AI places at least this many reps outside the stretch of the recording
     * that the phone's reps cover (the phone then missed part of the set).
     */
    val gemAiMinRepsOutsidePhoneSpan: Double = 2.0,
    /**
     * REP-AI-4 (M_CNT1): a switch, on at 0.5 or more. While on, the AI review cannot remove a phone rep as "not a
     * rep" when one of the review's own rep times lies on that rep. On the Dec 17 9:38 PM squat the review named
     * rep 4 as false although it had timed a rep there, and a real rep was deleted.
     */
    val gemAiKeepRepsItTimed: Double = 1.0,
    /** FRG-2: a set whose least-seen needed part was seen in at least this share of it was followed well. */
    val frgGoodMinSeenFraction: Double = 0.90,
    /** FRG-2: below this share the set was followed poorly; only then is camera advice given (FRG-3). */
    val frgPoorBelowSeenFraction: Double = 0.80,
    /**
     * FRG-6(a): bench press. A lifter lower than this share of the picture height is too small to follow
     * (saved sets: fully measured from about 0.42 up, mixed at 0.31-0.34).
     */
    val frgBenchMinLifterHeightFraction: Double = 0.38,
    /** FRG-5: the lifter counts as lying down when the shoulder-to-hip line rises by at most this share of its length. */
    val frgLyingMaxTorsoRiseFraction: Double = 0.5,
    /** FRG-7: the last set of the same lift is carried to the camera screen only when it is at most this old (minutes). */
    val frgLastSetMaxAgeMin: Double = 180.0,
    /**
     * DPT-1: whether the phone measures squat depth (SQ-1) from its own body tracking. 0 (the default) = it does
     * not: every squat rep records depth as not evaluated ([SquatDepthNotMeasured.REASON]) and no depth flag,
     * number, line or praise comes from the phone. 1 = the phone's reading is used, as it was until 2026-12-17.
     * Off since M_DEPTH2 (owner decision, 2026-12-16): the body tracking's hip point sits on the waistband, and
     * on the owner's twelve judged squat sets the phone flagged 37 of the 41 reps he found deep enough.
     */
    val sq1PhoneDepthEnabled: Double = 0.0,
    /**
     * SQ-4 / CUE-7 (M_CUE2, owner decision 2026-12-18): whether the phone measures squat heel lift (SQ-4) from its own
     * body tracking. 0 (default) = not measured on the phone (records `SQ-4:heels_not_measured`, never spoken or drawn);
     * 1 = phone reading active. Off because tracked foot points drift by several cm under rack occlusion even while
     * flat shoes stay planted (17 of 162 standing checks crossed 2 cm on saved side-view sets).
     */
    val sq4PhoneHeelsEnabled: Double = 0.0,
    /**
     * SQ-6 / CUE-7 (M_CUE2, owner decision 2026-12-18): whether the phone measures squat top lockout (SQ-6) from its
     * fixed 165° threshold. 0 (default) = not measured on the phone (records `SQ-6:lockout_not_measured`, never spoken
     * or drawn); 1 = phone reading active. Off because normal standing starts fell under 165° on 41% of saved squat reps.
     */
    val sq6PhoneLockoutEnabled: Double = 0.0,
    /**
     * SQ-11 / CUE-7 (M_CUE3, ADR 19): whether the phone measures squat lateral hip shift (SQ-11) from its own
     * body tracking in FRONT_REAR view. 0 (default) = not measured on the phone (records `SQ-11:hip_shift_not_measured`,
     * never spoken or drawn; Gemini checks visually post-set); 1 = phone reading active. Off because BlazePose
     * ankle-collapse spikes and rear-view bottom hip-dot drift flagged 75/104 (72%) counted rear-view squat reps.
     */
    val sq11PhoneHipShiftEnabled: Double = 0.0,
    /**
     * SQ-3 / POSE-6 (M_SQ2): max horizontal disagreement (cm) between near and far midfoot before `Geometry.midfoot`
     * ignores the far-foot blend. Prevents a hallucinated high-visibility far-foot teleport from dragging the midfoot
     * anchor backward (0.0 disables).
     */
    val sq3MaxFarFootDisagreementCm: Double = 12.0,
    /**
     * SQ-3 / SQ-7 / FRM-9 (M_SQ2): max median horizontal heel separation (cm) when both heels are visible (>= 5 frames)
     * before sagittal squat bar-path checks mark `oblique_view` (0.0 disables).
     */
    val sqSagittalMaxHeelXDiffCm: Double = 8.5,
    /**
     * SQ-3 / POSE-6 (M_SQ2): max trimmed (p05–p95) horizontal drift (cm) of the planted near midfoot within a rep
     * before `SQ-3` marks `foot_tracking_unstable` (0.0 disables).
     */
    val sq3MaxNearFootDriftCm: Double = 18.0,
    /** PLT-4/PLT-8: 1.0 enables Gemini + barbell plate tracking as the primary post-set measurement. */
    val pltEnabled: Double = 1.0,
    /** PLT-3/PLT-8: IWF-standard bumper / 45 lb plate diameter in cm used for direct barbell scale. */
    val pltStandardPlateDiameterCm: Double = 45.0,
    /** PLT-2/PLT-8: minimum combined Lab-ellipse + NCC score for a video frame to count as locked on the plate. */
    val pltMinTrackConfidence: Double = 0.45,
    /** PLT-4/PLT-5/PLT-8: minimum share of rep frames locked on the plate to accept plate-tracked measurements. */
    val pltMinLockedRepFraction: Double = 0.70,
    /** PLT-2/PLT-8: downscaled frame width (px) used for on-device plate tracking. */
    val pltTrackTargetWidthPx: Double = 270.0,
    /** PLT-13: higher downscaled short-edge (px) used automatically when the boxed plate is small (<8% of frame height). */
    val pltSmallPlateTargetWidthPx: Double = 360.0,
    /** PLT-9: minimum vertical reversal (cm) to register a peak/valley in pure plate-wave rep segmentation. */
    val pltWaveHysteresisCm: Double = 12.0,
    /** PLT-9: minimum vertical travel (cm) for a plate-wave cycle to count as a rep (rejects unracks & re-racks). */
    val pltWaveMinRepRomCm: Double = 20.0,
    /** PLT-9: minimum fraction of the set's 75th-percentile ROM for a plate-wave cycle to count as a rep. */
    val pltWaveMinRomFractionOfP75: Double = 0.55,
    /** PLT-9: a plate-wave cycle shorter than this (ms, turning point to turning point) is jitter, not a rep. */
    val pltWaveMinRepDurationMs: Double = 650.0,
    /** PLT-9: a plate-wave rep whose movement lasts longer than this (ms) is rejected; standing time around it does not count. */
    val pltWaveMaxRepDurationMs: Double = 16000.0,
    /** PLT-3/PLT-9: minimum fraction of the arm's excursion from the turning point before searching for a resting plateau (`0.0` disables). */
    val pltWavePlateauMinRomFraction: Double = 0.88,
    /** PLT-3/PLT-9: maximum vertical progress speed (cm/s) toward the extremum to treat as a resting plateau (`0.0` disables). */
    val pltWavePlateauMaxVelCmPerS: Double = 6.0,
    /** PLT-3/PLT-9: hold window (s) over which vertical progress stays at or below [pltWavePlateauMaxVelCmPerS] (`0.0` disables). */
    val pltWavePlateauHoldSec: Double = 0.20,
    /** PLT-14: minimum D-FINE sigmoid confidence score to consider an offline plate detection. */
    val pltOfflineMinScore: Double = 0.25,
    /** PLT-14: minimum local frame-diff motion energy (0..255) required to reject stationary rack plates. */
    val pltOfflineMinMotionEnergy: Double = 8.0,
    /** PLT-14: confidence threshold for early-exiting after frame 1 when a crisp moving plate is found. */
    val pltOfflineEarlyExitScore: Double = 0.35,
    /** PLT-14: motion energy threshold for early-exiting after frame 1 when a crisp moving plate is found. */
    val pltOfflineEarlyExitMotion: Double = 20.0,
    /** PLT-15: default plate diameter (cm) used offline when standing height is occluded (0.0 = strict CUE-7 rejection). */
    val pltOfflineDefaultPlateDiameterCm: Double = 45.0,
    /**
     * PLT-15: with the lifter's standing size known, a plate found on the phone is a standard plate unless it works
     * out smaller than this (cm). One that works out bigger than a standard plate is nearer the camera than the
     * lifter, not bigger. On 56 of the owner's sets, real 45 cm plates worked out at 34 to 84 cm.
     */
    val pltOfflineSmallPlateBelowCm: Double = 30.0,
    /** PLT-15: calibration for a verified Kensui 5 lb face. Set zero to disable. */
    val pltFaceDiameterCm: Double = 20.5,
    /** PLT-14 / PLT-23: maximum offline D-FINE box width as a fraction of frame width (0.0 falls back to legacy 0.34). */
    val pltOfflineMaxBoxWidthFrac: Double = 0.38,
    /** PLT-23: lower D-FINE score floor used only for visual-face-confirmed small-plate rescue when no primary box hits (0.0 disables). */
    val pltOfflineFaceRescueMinScore: Double = 0.18,
    /** PLT-23: minimum motion energy for visual-face-confirmed small-plate rescue (0.0 uses pltOfflineMinMotionEnergy). */
    val pltOfflineFaceRescueMinMotion: Double = 6.0,
    /** PLT-23: enable oblique paint-blob ellipse matching when the circular face check misses (>= 0.5 on). */
    val pltOfflineFaceEllipseEnabled: Double = 1.0,
    /** PLT-23: calibration for a verified green Kensui 2.5 lb face (cm). Set zero to disable. */
    val pltOfflineKensui25DiameterCm: Double = 17.0,
    /** PLT-15: minimum resolved face height at detector resolution. */
    val pltFaceMinPixels: Double = 40.0,
    /** PLT-15: minimum blue minus red in the calibrated paint and lettering contrast above the blue background. */
    val pltFaceMinChroma: Double = 50.0,
    /** PLT-15: minimum green minus red relative to blue minus red. */
    val pltFaceMinGreenRatio: Double = 0.18,
    /** PLT-15: minimum blue face fraction and clear fraction at the hub and outside the rim. */
    val pltFaceMinCoverage: Double = 0.72,
    /** PLT-15: minimum share of rays seeing bright markings in the printed band. */
    val pltFaceMinPrintFraction: Double = 0.42,
    /** PLT-15: minimum print density above adjacent rings. */
    val pltFaceMinPrintContrast: Double = 0.06,
    /** PLT-15: minimum displacement in plate diameters to a matching face in another picture. */
    val pltFaceMinMotionRatio: Double = 0.12,
    /** PLT-15: with the lifter's standing size known, a box that works out smaller than this (cm) is no plate of any size. */
    val pltOfflineMinPlateCm: Double = 12.0,
    /** PLT-14: with the lifter's standing size known, a detected box that works out taller than this (cm) is not a plate. */
    val pltOfflineMaxPlateHeightCm: Double = 95.0,
    /** PLT-14: a lifter joint counts as seen for the "this box is the lifter" check at or above this visibility. */
    val pltOfflineLifterJointMinVisibility: Double = 0.5,
    /** PLT-14: the lifter's joints are taken from the pose frame nearest a candidate frame, at most this far away (ms). */
    val pltOfflineLifterPoseMaxGapMs: Double = 400.0,
    /** PLT-14: when the lifter/size checks leave a candidate frame without a plate, frames this much later (ms) and twice this much later are tried. */
    val pltOfflineRetryStepMs: Double = 500.0,
    /** PLT-14: most extra frames one plate search may look at because of those retries. */
    val pltOfflineMaxExtraFrames: Double = 4.0,
    /**
     * PLT-19: the bar-travel check compares a plate-measured set with the lifter's other plate-measured sets of the
     * same lift and variation, and says nothing until there are at least this many of them.
     */
    val pltTravelCheckMinOtherSets: Double = 3.0,
    /**
     * PLT-19: a plate-measured set is flagged when its bar travel is further than this (%) from the lifter's usual
     * travel for the lift and variation. On the owner's sets, right measurements stayed within 15% and the wrong
     * ones were 20 to 61% off, so no limit separates them fully; 25% flags none of the right ones.
     */
    val pltTravelCheckMaxDeviationPct: Double = 25.0,
    /**
     * PLT-21 (M_CNT1): a switch, on at 0.5 or more. While on, a plate track's rep count that neither body tracking
     * nor the AI review shares is not taken when those two agree with each other; the body's reps stay.
     */
    val pltCountNeedsSecondCounter: Double = 1.0,
    /** PLT-16: try the phone's plate tracker before preparing the initial review's keyframes. */
    val pltTrackBeforeDebrief: Double = 1.0,
    /**
     * PLT-20 (M_CNT1): a switch, on at 0.5 or more. While on (default), the plate tracker reads a video's frames by
     * the colour range and matrix the video declares. While off it reads every video as it did before M_CNT1
     * (video-range BT.601), which crushes the dark tones of the Pixel 9's full-range recordings.
     *
     * Replayed across the 70 plate-measured sets with a video on the Mac (Dec 18), reading declared colours put the
     * Dec 17 9:32 PM deadlift right (4 reps -> 6, lock 0.88 -> 1.00, median conf 0.51 -> 0.70) and improved tracker
     * confidence on every dark-plate deadlift. Only one set lost reps: Dec 12 8:59 PM squat (4 -> 2), where the
     * near plate was cropped off-frame and the stored pick sat on the far plate behind the lifter's back.
     */
    val pltReadDeclaredVideoColours: Double = 1.0,
    /** PLT-22 (M_PLT9): distance (tracking-frame px) from any frame edge within which a locked plate box counts as clipped during a rep. 0 disables. */
    val pltEdgeClipMarginPx: Double = 1.5,
    /** PLT-22 (M_PLT9): minimum edge-clipped locked frames inside counted rep windows before dropping speed/travel and keeping rep count only. 0 disables. */
    val pltEdgeClipMinFrames: Double = 3.0,
    /**
     * PLT-13 / PLT-15 / PLT-16 / PLT-23 (M_PSZ3, ADR 18): when enabled (>= 0.5, default 1.0) and online
     * (`plateDetectionMode != OFFLINE_ONLY`), sends one cyan-box-highlighted JPEG of an unverified on-device
     * plate detection to Gemini (`plateLocatorModelId` -> `debriefModelId`, skipping Flash) to calibrate its
     * physical outer diameter instead of assuming 45 cm. Skips manual picks, already cloud-sized picks, and
     * plates already matched offline by [com.example.formcoach.core.pose.PlateFaceMatcher]. 0.0 disables.
     */
    val pltCloudVisualSizingEnabled: Double = 1.0,
    /** GEM-18: trimmed videos at or above this size (MB) use Gemini Files API resumable upload before falling back to inline. */
    val gemFilesApiMinFileMb: Double = 4.0,
    /**
     * GEM-3 (M_DEPTH3): maximum number of extracted phase-still keyframes attached to a Gemini review request
     * (`0` disables stills). On Files API uploads the inline 12 MB video cap does not apply; when a set has more
     * stills than this cap, every rep's bottom/mid-point still is prioritized first.
     */
    val gemMaxPhaseStills: Double = 24.0,
    /**
     * GEM-2 / GEM-19 / CUE-7 (M_HYBRID1, ADR 17): when enabled (>= 0.5, default 1.0), debrief requests omit
     * verbose `bar_path_cm` and raw `key_angles`, filter phone flags to high-precision `candidate_flags`
     * (`BP-6`, `SQ-3`, `DL-7`), soften `GROUND TRUTH RULE` to visual verification (allowing `issues: []` on
     * clean sets), and guard SSB box squats against false `SQ-12` calls. Verified on 22 human-labelled sets
     * (`gemini-helium LOW`: FP 28 -> 2, precision 24.3% -> 71.4%, clean sets 1/11 -> 11/12, latency -29%).
     * Set to 0.0 in Settings to restore the legacy full-JSON prompt for A/B debugging.
     */
    val gemCalibratedHybridPromptEnabled: Double = 1.0,
    /**
     * S2S-1: a set is compared with the set before it (same lift, variation and load, same day) only when that set
     * was recorded at most this many minutes earlier.
     */
    val gemPreviousSetMaxGapMin: Double = 30.0,
    /**
     * CAM-5 / REC-4 (M_START1): maximum positive lag (ms) between the first pose frame after Start and the
     * recorded video's frame 0 that [com.example.formcoach.core.time.RecordingClockAligner] subtracts from saved
     * landmark and cue timestamps so tracking time zero matches the MP4 (typically 180 to 340 ms on Pixel 9).
     * Larger values are treated as a clock-domain mismatch and ignored (0 ms); 0 disables the shift.
     */
    val camMaxVideoStartOffsetMs: Double = 1500.0
)

@Serializable
data class SegmentationRefinementThresholds(
    /**
     * SEG-2/SEG-4 rack-out: a trailing press whose bar travel is below this fraction of the median of the
     * set's earlier counted reps (and whose lowering is also too fast, below) is the bar going back to the
     * rack, not a rep.
     */
    val segRackOutMaxRomFraction: Double = 0.80,
    /** SEG-4 rack-out: the trailing movement's lowering lasted less than this fraction of the earlier reps' median. */
    val segRackOutMaxEccentricFraction: Double = 0.40,
    /** SEG-4 rack-out: only judged once at least this many counted reps precede the trailing movement. */
    val segRackOutMinPriorReps: Double = 3.0,
    /**
     * SEG-2 count-only fallback (bench press): when normal rep detection finds nothing because the arms
     * could not be followed through the whole rep, reps are counted from the hand's repeated
     * top -> bottom -> top pattern. No bar speed or form check is derived from these reps.
     * A count is only reported when at least this many reps are found.
     */
    val segCountOnlyMinReps: Double = 3.0,
    /** Count-only: the lifter's full reach is this percentile of the hand's height above the shoulder while lying. */
    val segCountOnlyReachPercentile: Double = 0.90,
    /** Count-only: the hand is "up" when its height above the shoulder is at least this fraction of the full reach. */
    val segCountOnlyArmsUpFraction: Double = 0.60,
    /** Count-only: the hand is "down" when its height above the shoulder is at most this fraction of the full reach. */
    val segCountOnlyArmsDownFraction: Double = 0.35,
    /** Count-only: a rep is clearly seen when the hand is "down" in at least this many frames (losing sight of the arm is not a rep). */
    val segCountOnlyMinArmsDownFrames: Double = 2.0,
    /**
     * Count-only: a rep seen "down" in fewer frames counts only when its duration is within this fraction
     * of the clearly seen reps' typical duration; any movement quicker than that is not a rep.
     */
    val segCountOnlyRhythmToleranceFraction: Double = 0.30,
    /** Count-only: shortest believable up -> down -> up time for one rep. */
    val segCountOnlyMinRepSec: Double = 0.6,
    /** Count-only: longest up -> down -> up time for one rep. */
    val segCountOnlyMaxRepSec: Double = 6.0,
    /** Count-only: reps separated by a longer rest than this are not part of the same set. */
    val segCountOnlyMaxRestSec: Double = 5.0,
    /** Count-only: the torso must be within this angle of horizontal for the lifter to count as lying on the bench. */
    val segCountOnlyMaxLyingBackAngleDeg: Double = 52.0,
    /**
     * Glitch frames (POSE-13): a recorded frame is dropped when the middle of the shoulders or hips sits further
     * than this many torso lengths from the median of the frames around it (the tracker briefly lost the lifter).
     */
    val segGlitchMaxDeviationToTorso: Double = 0.20,
    /** Glitch frames: how many tracked frames on each side are compared. */
    val segGlitchNeighborFrames: Double = 3.0,
    /** Glitch frames: neighbours further away in time than this are not compared. */
    val segGlitchWindowSec: Double = 0.25,
    /**
     * POSE-13 / SEG-8 (M_RDL2): dimensionless downward torso-inversion limit `(shoulderY - hipY) / torsoLenPx` for
     * standing lifts (`liftType != BENCH_PRESS`; `0.0` disables). Frames where the shoulders drop below the hips by
     * more than this sine (> ~33° below horizontal at 0.55) are upside-down pose-tracker glitches (e.g. RDL bottom
     * skeleton flips at 0.73–0.98 vs <= 0.37 on real deep RDLs) and are dropped before smoothing both live and offline.
     */
    val segGlitchMaxTorsoInvertSin: Double = 0.55,
    /**
     * POSE-13 (M_TRK2): maximum normalized 2D jump (0..1 frame coordinates) of the torso center from an
     * established lifter anchor before the pose is treated as a possible background-object teleport and must
     * hold for [segPoseReacquireHoldFrames] consecutive frames (`0.0` disables).
     */
    val segMaxPoseJumpToFrameWidth: Double = 0.25,
    /**
     * POSE-13 (M_TRK2): consecutive tracked frames near one spot required to lock the initial lifter anchor or
     * re-acquire it after a jump larger than [segMaxPoseJumpToFrameWidth] (`0.0` disables).
     */
    val segPoseReacquireHoldFrames: Double = 6.0,
    /**
     * SEG-4 (M_TRK2): minimum idle/dropout duration (seconds) after a completed rep before walk-away or
     * walk-off ends the set (uniform across all lifts).
     */
    val segWalkOffIdleSec: Double = 4.5,
    /**
     * SEG-4 (M_TRK2): consecutive walk-away or dropout frames after a completed rep before walk-off ends the
     * set (uniform across all lifts).
     */
    val segWalkOffDropoutFrames: Double = 120.0,
    /**
     * SEG-7 failed squat rep: the hips must drop back by at least this fraction of the height they had risen
     * out of the bottom. A small dip at the sticking point (or tracking jitter) is not a failed rep.
     */
    val segFailedRepMinDropFraction: Double = 0.50,
    /**
     * SEG-7 missed rep, squat and bench: a movement that was not counted is logged as a missed rep only when the
     * bar came down at least this fraction of the set's typical rep. A shallower dip (re-racking, a tracking
     * blip at the top) is not an attempt at a rep.
     */
    val segMissedRepMinTravelFraction: Double = 0.50,
    /**
     * SEG-7 missed rep, deadlift and press: the bar must have risen at least this fraction of the set's typical
     * rep above where the movement started. Lowering the bar to the rack is not an attempt at a rep.
     */
    val segMissedRepMinRiseFraction: Double = 0.25,
    /**
     * SEG-7 missed rep, deadlift: elbow angle at the top of the movement below which the hands rose because the
     * arms bent (a grip adjustment), not because the bar was pulled. The bar hangs from straight arms in a pull.
     */
    val segMissedPullMinElbowDeg: Double = 140.0,
    /**
     * Squat touch-and-go: before a new descent may end the rep, the lifter must have been seen standing at the top
     * for at least this long. One or two stray frames that look like the top are not a lockout.
     */
    val segTopReversalMinTopSec: Double = 0.15,
    /** Squat touch-and-go: and in at least this many frames in a row. */
    val segTopReversalMinTopFrames: Double = 3.0,
    /** SEG-2: Max time before squat descent detection to check for missed travel (0 disables). */
    val segSquatRomLookbackMs: Double = 250.0,
    /** SEG-2: consecutive earlier observations; the three-point median requires at least three. */
    val segSquatRomMinLeadFrames: Double = 3.0,
    /** SEG-2: Maximum interval between consecutive samples of the buffered descent. */
    val segSquatRomMaxGapMs: Double = 120.0,
    /** SEG-2: Maximum shoulder speed in the buffered descent; reject tracking jumps. */
    val segSquatRomMaxSpeedCmPerS: Double = 120.0,
    /**
     * Squat lockout: after the lifter was lost and found again, a "standing still" reading is only trusted once
     * they have been tracked for this long (the first speeds after a gap read too low).
     */
    val segSpeedSettleAfterLossSec: Double = 0.20,
    /**
     * Poorly tracked squat set (owner decision 2026-11-16): when the lifter was not tracked for at least this
     * fraction of the frames between the first and last rep, the set is reported as count-only (no speeds, no
     * form flags) because nothing measured from it can be trusted.
     */
    val segPoorTrackingLostFraction: Double = 0.25,
    /** Poorly tracked squat set: or when the lifter was lost for at least this long in one stretch inside a rep. */
    val segPoorTrackingMaxGapSec: Double = 1.0,
    /**
     * SEG-2 deadlift lockout when the plates hide the knee at the top (every rep of an RDL): the hip and knee
     * angles cannot be measured without the knee, so standing tall is judged from the trunk instead. The trunk
     * must be at least this upright (degrees from horizontal).
     */
    val segLockoutUprightBackAngleDeg: Double = 72.0,
    /**
     * SEG-2/SEG-4: a last pull that ends standing and is followed by walking off (RDLs back to the rack) is a rep
     * only when its average and fastest speed are at most this many times the set's typical (median) rep. Hands
     * rising without the bar, as the lifter stands up after setting it down, move far faster than that.
     */
    val segTrailingPullMaxSpeedFraction: Double = 1.3,
    /** SEG-2/SEG-4: how much of the hold at the top is kept as part of such a last pull (the walk-off is not). */
    val segTrailingPullHoldSec: Double = 0.5,
    /**
     * SEG-2/SEG-4: a pull began from a dead stop when the bar was below this speed for pauseMinDurationSec before
     * it. Kept at the speed the SEG-5 pause had until 2026-12-15, so that raising the pause speed for cue timing
     * did not change which trailing pull is counted.
     */
    val segDeadStopMaxVelocityCmPerS: Double = 2.0,
    /** SEG-8: the start at the top of a deadlift (an RDL): the trunk is at least this upright (degrees from horizontal).
     * Lower than the lockout's limit, so that a lifter leaning over a bar in the rack is found too. */
    val segTopStartMinBackAngleDeg: Double = 55.0,
    /** SEG-8: at the top start the hips and knees are at least this open, where they can be measured. */
    val segTopStartMinJointAngleDeg: Double = 120.0,
    /** SEG-8: back at the top, where a rep from the top is counted, the hips and knees are at least this open, where
     * they can be measured (the trunk must be as upright as segLockoutUprightBackAngleDeg). */
    val segTopLockoutMinJointAngleDeg: Double = 136.0,
    /** SEG-8: at the top the hands hang at hip height: at most this far below the hip joint. */
    val segTopHandBelowHipMaxCm: Double = 25.0,
    /** SEG-8: at the top the hands hang at hip height: at most this far above the hip joint. */
    val segTopHandAboveHipMaxCm: Double = 14.0,
    /** SEG-8: the lifter is at the top after this many pictures in a row in the top posture. */
    val segTopStartFrames: Double = 3.0,
    /** SEG-8: a descent from the top has begun when the hands are this much further under the hip joint than they hung
     * at the top. Against the hip, so that a lifter who walks back from the rack with the bar has not begun one. */
    val segTopDepartDropCm: Double = 9.0,
    /** SEG-8: how the hands hung at the top is taken from the last this-many seconds there. */
    val segTopDepartWindowSec: Double = 1.5,
    /** SEG-8: a descent from the top smaller than this is a dip, not a rep. */
    val segTopMinDescentCm: Double = 25.0,
    /** SEG-8: down from the top and back in less than this is a jump of the body tracking, not a rep. The quickest of
     * the owner's 66 saved reps from the top took 1.4 s. */
    val segTopMinRepSec: Double = 0.6,
    /** SEG-8: the hands are near the bottom of a descent while within this of its lowest point. Of 4, 6, 8 and 10 cm,
     * 8 cm leaves the widest gap between the owner's RDL turns and his rests on the floor (segTopFloorRestSec). */
    val segTopNearBottomBandCm: Double = 8.0,
    /** SEG-8: this long near the bottom is the bar resting: in the floor start position, a deadlift from the floor; above
     * the floor on the first descent of a set, the bar being taken from a rack. Not a turn at the bottom of a rep. On the
     * owner's saved sets the longest turn of an RDL took 1.3 s (66 reps, the first rep of a set the longest) and the
     * shortest rest on the floor before a pull 1.87 s (93 rests). */
    val segTopFloorRestSec: Double = 1.7,
    /** SEG-8: a descent this much deeper than the set's reps from the top is the bar being put down, not a rep. */
    val segTopPutDownDeeperCm: Double = 12.0,
    /**
     * SEG-8 / REC-2 / REC-3 (M_RDL2): 1.0 (default) enables top-start RDL segmentation in [SetLocalizer] after the set
     * so rep 1 is counted and kept inside the trimmed video; 0.0 restores floor-only post-set segmentation.
     */
    val segOfflineDeadliftFromTopEnabled: Double = 1.0,
    /** SEG-4: minimum continuous walk-off evidence ending at the candidate squat lockout. */
    val segSquatWalkAwayHoldSec: Double = 0.2,
    /** SEG-4: minimum apparent horizontal travel of both feet and both hips to reject a walk-off. Zero disables. */
    val segSquatWalkAwayCm: Double = 35.0,
    /** POSE-13: minimum elbow height split / picture height for opposing press arms. Zero disables. */
    val segPressElbowSplitRatio: Double = 0.10,
    /** POSE-13: minimum shoulder height split / picture height for opposing press arms. Zero disables. */
    val segPressShoulderSplitRatio: Double = 0.05,
    /** SEG-8: require repeated top starts before replacing an unpinned conventional default. Zero disables. */
    val segRdlLabelMinReps: Double = 2.0,
    /**
     * POSE-13 / SEG-2 (CUE-7): maximum plausible vertical bench-press bar travel (cm). Higher median rep ROM
     * indicates straight-on/foreshortened knee-flip wrist corruption and converts the set to count-only.
     */
    val segBenchMaxPlausibleRomCm: Double = 95.0,
    /**
     * POSE-13: floor on the reference body scale (fraction of frame height) used by PoseGlitchFilter so a
     * foreshortened lying torso on 45° oblique bench press does not shrink the glitch threshold into normal jitter.
     */
    val segGlitchMinReferenceHeightRatio: Double = 0.20,
    /**
     * POSE-6: maximum vertical separation (fraction of frame height) between left and right wrists before
     * barProxy rejects the occluded outlier wrist instead of averaging a rigid horizontal barbell with it.
     */
    val segBarProxyMaxWristYDiffRatio: Double = 0.04,
    /**
     * SEG-2: minimum downward bar travel (cm) from bench lockout required before a bench eccentric can
     * transition into chest touch or concentric press, filtering unrack/setup jitter and micro-dips.
     */
    val segBenchMinDescentCm: Double = 12.0,
    /**
     * SEG-2 / POSE-13: continuous NO_POSE blackout duration (seconds) during an active bench press rep
     * beyond which the interrupted attempt is aborted rather than spliced onto post-blackout movement.
     */
    val segBenchMaxRepDropoutSec: Double = 0.75,
    /**
     * Bench variation classifier: maximum upper-press/lockout 2D wrist-span to shoulder-span ratio in
     * non-side views classified as CLOSE_GRIP_BENCH.
     */
    val bpCloseGripMaxWristToShoulderRatio: Double = 1.75,
    /**
     * Bench variation classifier (CUE-7): minimum 3D world vertical elevation of shoulders above hips (cm)
     * required to classify a bench set as INCLINE_BENCH, preventing an arched flat bench from 45° oblique
     * from false-triggering incline.
     */
    val bpInclineMinShoulderElevationCm: Double = 18.5,
    /**
     * POSE-1 / POSE-12: MediaPipe PoseLandmarker person-detection confidence gate (kept at 0.50 default to
     * prevent background gym racks/plate trees from registering phantom poses; configurable in Settings).
     */
    val poseMinDetectionConfidence: Double = 0.50,
    /** POSE-1 / POSE-12: MediaPipe PoseLandmarker pose-presence confidence gate. */
    val poseMinPresenceConfidence: Double = 0.50,
    /** POSE-1 / POSE-12: MediaPipe PoseLandmarker ROI tracking confidence gate. */
    val poseMinTrackingConfidence: Double = 0.50,
    /**
     * REC-2 / REC-3 / SEG-4 (M_TRIM1): if the lifter is still seen in lift start posture more than this many
     * seconds past the last body-tracked rep end, body tracking stopped counting early and the clip keeps
     * [segMissedRepTailSec] past that trailing setup so the missed rep (e.g. a paused deadlift) is not cut off.
     */
    val segTrailingSetupGapSec: Double = 2.0,
    /** REC-2 / REC-3 / SEG-4 (M_TRIM1): tail duration (s) kept past a trailing start posture after missed reps. */
    val segMissedRepTailSec: Double = 10.0,
    /**
     * REC-2 / REC-3 (M_TRIM2): minimum non-start-posture gap (s) separating distinct start-posture islands for
     * trim anchoring (`0.0` disables island filtering and uses the legacy greedy first-to-last start-posture span).
     * Prevents an unbroken pre-rep setup hold (e.g. strapping into a deadlift) or post-rerack standing stretch
     * from dragging the stored clip past the 60 s 8-fps boundary while still keeping separate missed-rep islands.
     */
    val segTrimIslandGapSec: Double = 0.8,
    /**
     * REC-2 / REC-3 (M_TRIM2): minimum continuous duration (s) of a separate pre-rep or post-rep start-posture
     * island required to pull the trim window outward past the measured rep span. Filters out brief walk-in or
     * walk-to-camera posture blips while preserving sustained missed-rep setups.
     */
    val segTrimMinIslandSec: Double = 0.8,
    /**
     * VAR-1 / CUE-7 (M_SQV2): minimum fraction of frames with a detected person required before inferring
     * Safety Squat Bar (SSB) from side-view wrist offset on-device.
     */
    val sqSsbMinPoseCoverage: Double = 0.50,
    /**
     * VAR-1 / CUE-7 (M_SQV2): minimum fraction of pose frames where the near-side wrist itself meets
     * [ThresholdConfig.minLandmarkVisibility] before inferring SSB on-device (blocks plate-occluded straight bars).
     */
    val sqSsbMinNearWristVisibleFraction: Double = 0.60,
    /**
     * VAR-1 / CUE-7 (M_SQV2): minimum median elbow forward offset relative to the shoulder (cm) for on-device
     * SSB detection, rejecting straight-bar squats whose elbows sit far behind the torso.
     */
    val sqSsbMinElbowForwardOffsetCm: Double = -15.0,
    /**
     * VAR-1 / VAR-3 / CUE-7 (M_VAR1): switch (`>= 0.5` = on, default `0.0` = off). While off, the phone does not
     * auto-guess Squat bar type (`SSB`) or box (`BOX_BARBELL`/`BOX_SSB`) from landmarks alone.
     */
    val sqPhoneVariantAutoDetectEnabled: Double = 0.0,
    /**
     * VAR-3 (M_VAR1): number of consecutive squat sets in the same workout whose AI review reports the same
     * non-Low-Bar variation before the app switches the tag automatically (default `2.0`). A single odd answer
     * shows a one-tap suggestion instead. Setting `1.0` switches on the first review.
     */
    val sqAiVariantConfirmSets: Double = 2.0,
    /**
     * VAR-3 (M_VAR1): maximum time gap in minutes between two consecutive squat sets for them to count as the
     * same workout when confirming an AI variation change (default `60.0` min).
     */
    val sqAiVariantSameWorkoutMaxGapMin: Double = 60.0
)

@Serializable
data class VbtEffortThresholds(
    /** Effort advice: below this slowdown (and with fast last rep) the set had more in the tank. */
    val vbtLowFatigueSlowdownPct: Double = 10.0,
    /** Effort advice: at/above this slowdown the lifter was close to their limit. */
    val vbtVeryHighFatigueSlowdownPct: Double = 35.0,
    /** Effort advice: last rep must be at least this much faster than the lift's MVT to suggest adding weight. */
    val vbtMoreInTankMinReserveMpS: Double = 0.18,
    /** Effort advice: suggested load increase (low end, kg; lb rounds to nearest 5). */
    val vbtAddWeightMinKg: Double = 2.5,
    /** Effort advice: suggested load increase (high end, kg; lb rounds to nearest 5). */
    val vbtAddWeightMaxKg: Double = 5.0,
    /** Personal RPE model: logged sets (per variation) needed before bar speed predicts RPE. */
    val vbtRpeModelMinSets: Double = 6.0,
    /** Personal RPE model: logged RPEs must span at least this range. */
    val vbtRpeModelMinSpanRpe: Double = 1.5,
    /** Personal RPE model: minimum fit quality. */
    val vbtRpeModelMinRSquared: Double = 0.5,
    /** Personal RPE model: maximum typical prediction error (RPE points). */
    val vbtRpeModelMaxResidualRpe: Double = 1.0,
    /** Personal RPE model: logged RPEs below this (warm-ups) are excluded. */
    val vbtRpeModelMinLoggedRpe: Double = 6.0,
    /** Personal RPE model: no prediction beyond logged speeds +/- this margin. */
    val vbtRpeModelExtrapolationMarginMpS: Double = 0.05,
    /** Estimated max (reps + RPE): minimum logged RPE. */
    val vbtE1rmMinLoggedRpe: Double = 7.0,
    /** Estimated max (reps + RPE): maximum reps + reps-in-reserve. */
    val vbtE1rmMaxRepsToFailure: Double = 10.0,
    /** Estimated max (reps + RPE): assumed rating error used for the range. */
    val vbtE1rmRpeUncertaintyRpe: Double = 0.5,
    /** Estimated max (reps + RPE): chart model error added to the range. */
    val vbtE1rmModelErrorPct: Double = 3.0,
    /** Estimated max: hide unless the range is within +/- this percent. */
    val vbtE1rmMaxRangeHalfWidthPct: Double = 7.5,
    /** Estimated max (bar speed): sets at different weights needed (same variation, same day). */
    val vbtE1rmLvMinSets: Double = 2.0,
    /** Estimated max (bar speed): lightest set must be at least this % lighter than the heaviest. */
    val vbtE1rmLvMinLoadSpreadPct: Double = 20.0,
    /** Estimated max (bar speed): minimum fit quality with 3+ sets. */
    val vbtE1rmLvMinRSquared: Double = 0.90,
    /** Estimated max (bar speed): heaviest set must be at least this % of the estimate. */
    val vbtE1rmLvMinTopSetPct: Double = 70.0,
    /** Estimated max (bar speed): individual MVT uncertainty used for the range. */
    val vbtE1rmLvMvtUncertaintyMpS: Double = 0.05,
    /** Estimated max (bar speed): camera bar-speed error used for the range. */
    val vbtE1rmLvVelocityErrorMpS: Double = 0.03,
    /** Review: auto-open the RPE picker for sets recorded within this window. */
    val vbtRpePromptFreshWindowSec: Double = 1800.0,
    /** M_UX2 (ADR 22): canonical kg rounding step for unit-independent load grouping (lb↔kg changes labels only). */
    val vbtLoadBucketStepKg: Double = 0.5,
    /** M_UX2 (ADR 22): maximum points plotted before deterministic weekly/monthly aggregation (keeps all set IDs). */
    val vbtMaxUnbucketedChartPoints: Double = 24.0
)

@Serializable
data class ThresholdConfig(
    // Section 5.2 Framing Assistant (FRM-1..6)
    val frmMinVisibility: Double = 0.5,
    val frmFrameMarginRatio: Double = 0.05,
    val frmSideViewMaxShoulderTorsoRatio: Double = 0.35,
    val frmSideViewMaxShoulderXDiffRatio: Double = 0.10,
    val frmMinStandingHeightRatio: Double = 0.45,
    val frmMaxStandingHeightRatio: Double = 0.85,
    val frmPerspectiveRatioTolerance: Double = 0.15,
    val frmMinLuminance: Double = 40.0,
    val frmMaxLuminance: Double = 230.0,
    val frmBacklightMinSubjectToBgRatio: Double = 0.55,
    val frmBottomMarginRatio: Double = 0.10,
    val frmOhpClearanceArmLengths: Double = 1.2,
    /** FRM-6 (M_FRM2): minimum standing headroom above nose divided by torso length for overhead press (0.0 uses legacy arm-length check only). */
    val frmOhpMinHeadroomTorsoRatio: Double = 2.0,
    val frmFrontViewMinShoulderTorsoRatio: Double = 0.55,

    // Section 5.3 Pose pipeline (POSE-3..7)
    val oneEuroMinCutoff: Double = 1.0,
    val oneEuroBeta: Double = 0.007,
    val angleSmoothingAlpha: Double = 0.4,
    val maxHoldLowVisFrames: Double = 5.0,
    val nearSideWindowSec: Double = 1.0,
    val farSideBlendVisibility: Double = 0.7,
    val minLandmarkVisibility: Double = 0.6,
    val midfootFallbackFootLengthRatio: Double = 0.40,

    // Section 5.4 Recording & trimming (REC-3)
    val leadInSquatBenchSec: Double = 3.0,
    val leadInDeadliftPressSec: Double = 2.0,
    val leadOutSec: Double = 2.0,
    val snippetPaddingSec: Double = 0.5,

    // Section 6 Lift state machine & segmentation (SEG-1..5)
    val autoArmStaticVelocityCmPerS: Double = 2.0,
    val autoArmHoldSec: Double = 0.75,
    val manualStartCountdownSec: Double = 10.0,
    val minPhaseDurationMs: Double = 150.0,
    val minRomFraction: Double = 0.60,
    val autoEndIdleSec: Double = 8.0,
    val hardCapSetDurationSec: Double = 600.0,
    /**
     * SEG-5: the bar counts as paused between reps below this speed. Owner decision 2026-12-15: 8 cm/s (was 2).
     * The tracking's own wobble on a lifter standing still is above 2 cm/s: replayed on the owner's 53 live sets
     * since 2026-11-28, of 173 rests of 0.6 s or more between reps the rule saw 32 at 2 cm/s and 128 at 8 cm/s.
     */
    val pauseMaxVelocityCmPerS: Double = 8.0,
    val pauseMinDurationSec: Double = 0.6,

    // Section 7.1 Deadlift (DL-1..13)
    val dl1BarMidfootMaxOffsetCm: Double = 5.0,
    val dl2ShoulderAheadMaxCm: Double = 10.0,
    val dl3ShoulderBehindMinCm: Double = -2.0,
    val dl4BackAngleMinDeg: Double = 15.0,
    val dl4BaselineDeltaDeg: Double = 8.0,
    val dl5BackAngleMaxDeg: Double = 50.0,
    val dl5BaselineDeltaDeg: Double = 8.0,
    val dl6MinElbowAngleDeg: Double = 165.0,
    val dl7MaxHipShoulderRiseRatio: Double = 1.5,
    val dl7MaxBackAngleDropDeg: Double = 10.0,
    val dl8MaxBarForwardDriftCm: Double = 5.0,
    val dl9MinLockoutAngleDeg: Double = 165.0,
    val dl9MinLockoutHoldMs: Double = 200.0,
    val dl10MaxHyperextensionDeg: Double = 10.0,
    val dl11MaxEarlyKneeBendDeg: Double = 15.0,
    val dl13VelocityLossWarnFraction: Double = 0.20,

    // Section 7.2 Back Squat (SQ-1..12, SSB, Box Squat & Frontal-Plane View)
    val sq1DepthBelowKneeCm: Double = 2.0,
    val sq2MaxHipShoulderRiseRatio: Double = 1.4,
    val sq2MaxTrunkInclinationIncreaseDeg: Double = 15.0,
    val sq3MaxBarForwardDriftCm: Double = 5.0,
    val sq4MaxHeelRiseCm: Double = 2.0,
    val sq5MinEccentricDurationSec: Double = 0.6,
    val sq6MinLockoutAngleDeg: Double = 165.0,
    val sq7BarPathDeviationFlagCm: Double = 6.0,
    val sq8FrontKneeValgusDropRatio: Double = 0.12,
    val sq10VelocityLossWarnFraction: Double = 0.20,
    val sq11MaxLateralHipShiftCm: Double = 3.5,
    val sqBaselineBackAngleDeltaDeg: Double = 8.0,
    val sqSsbMinForwardHandOffsetCm: Double = 8.0,
    val sqSsbYokeForwardOffsetCm: Double = 2.5,
    val sqBoxMinBottomDwellSec: Double = 0.35,
    val sqBoxMaxDepthStdDevCm: Double = 2.5,
    val sqBoxMissedTouchMarginCm: Double = 3.0,
    /**
     * SQV-1: the phone infers a box from the pause at the bottom only with at least this many reps stopping at
     * the same depth; one paused rep (a heavy single) says nothing about a box.
     */
    val sqBoxMinRepsForKinematicBox: Double = 2.0,

    // Section 7.3 Bench Press (BP-1..10, Paused/Close-Grip/Incline & Frontal Bar Tilt)
    val bp1MinCaudalTouchCm: Double = 3.0,
    val bp2MaxForearmAngleFromVerticalDeg: Double = 15.0,
    val bp3MinCranialTravelCm: Double = 3.0,
    val bp4MaxHipRiseCm: Double = 3.0,
    /**
     * BP-4 switch (owner decision 2026-11-22): 0 = the hips-off-the-bench check is off, 1 = on. Off by default:
     * it fired on 7 of 8 measured bench sets although the glutes stayed on the pad; the hip point is hidden by
     * the bench and plates, and an arch moves it. To be revisited with camera framing guidance.
     */
    val bp4HipRiseCheckEnabled: Double = 0.0,
    val bp5MinTouchDwellMs: Double = 80.0,
    val bp5MaxReversalAccelCmPerS2: Double = 260.0,
    val bp6MaxWristExtensionDeg: Double = 30.0,
    val bp7MinLockoutElbowAngleDeg: Double = 165.0,
    val bpPausedBenchMinDwellMs: Double = 250.0,
    val bpInclineMinTorsoAngleDeg: Double = 18.0,
    val bp8FrontBarTiltMaxCm: Double = 4.0,
    val bp10VelocityLossWarnFraction: Double = 0.20,
    val bpMinEccentricDurationSec: Double = 0.55,

    // Section 7.4 Overhead Press (OP-1..8, Strict vs Push Press & Baselines)
    val op1MaxLaybackDeg: Double = 15.0,
    val op2MaxBarForwardMidRangeCm: Double = 8.0,
    val op3MaxLockoutOffsetCm: Double = 5.0,
    val op3MinLockoutElbowAngleDeg: Double = 165.0,
    val op4MinElbowAheadOfWristCm: Double = 0.0,
    val op5MaxKneeDipDeg: Double = 10.0,
    val op5MinPushPressDipDeg: Double = 22.0,
    val op6MaxRackForwardCm: Double = 8.0,
    val op7VelocityLossWarnFraction: Double = 0.20,
    val op8FrontBarTiltMaxCm: Double = 4.0,
    val opBaselineLaybackDeltaDeg: Double = 8.0,
    val opMinEccentricDurationSec: Double = 0.55,
    /**
     * OPS-1: overhead press start position. The torso counts as upright when the hips sit at most this share of
     * the shoulder-to-hip height to the side of the shoulders (0.6 is about 31 degrees from vertical).
     */
    val opStartMaxTorsoLeanRatio: Double = 0.6,
    /** OPS-5: a standing height counts as steady when it is within this share of the recording's median. */
    val opSizeSteadyTolerance: Double = 0.10,
    /** OPS-5: the lifter's size can be judged when at least this share of standing frames is steady (saved press sets: 0.75-0.94 when measured right, 0.44 on the set that was not). */
    val opSizeSteadyMinFraction: Double = 0.6,
    /** OPS-5: with fewer frames showing the lifter standing head to foot than this, the size cannot be judged. */
    val opSizeMinStandingFrames: Double = 30.0,
    /** OPS-3: the press speed is timed from where the hands leave this share of the rep's travel... */
    val opSpeedLowTravelFraction: Double = 0.10,
    /** OPS-3: ...to where they reach this share of it. */
    val opSpeedHighTravelFraction: Double = 0.90,
    /** OPS-3: peak speed is the fastest stretch of at least this many seconds on the way up. */
    val opSpeedPeakWindowSec: Double = 0.2,
    /** OPS-3: with fewer frames showing a hand than this, the rep's speed is not re-measured. */
    val opSpeedMinSamples: Double = 6.0,
    /** OPS-3: with less hand travel than this (cm), the rep's speed is not re-measured. */
    val opSpeedMinTravelCm: Double = 10.0,
    /** OPS-3: a way up shorter than this (s) is not a usable measurement. */
    val opSpeedMinAscentSec: Double = 0.1,

    // Section 8 Cue Engine (CUE-1..8), Overlays (OVL-4), VBT (Appendix D), GEM-12..14 & Storage (NFR-5)
    val setupCueRepeatCooldownSec: Double = 3.0,
    /** CUE-12 (M_FB1): consecutive recent thumbs-down ratings needed to mute a spoken cue for a lift (0 disables). */
    val cueMuteMinThumbsDown: Double = 2.0,
    /** CUE-12 (M_FB1): lookback window in days for thumbs-down adaptive cue muting and AI deprioritization (0 disables). */
    val cueMuteLookbackDays: Double = 30.0,
    val setupPassHoldSec: Double = 0.5,
    val minPoseFpsForCue: Double = 15.0,
    val ghostAngleDiffMarginDeg: Double = 10.0,
    val frmReadyGreenHoldSec: Double = 1.0,
    val vbtMvtSquatMpS: Double = 0.30,
    val vbtMvtDeadliftMpS: Double = 0.18,
    val vbtMvtBenchMpS: Double = 0.17,
    val vbtMvtOhpMpS: Double = 0.20,
    /** Effort, RPE & estimated-max thresholds (nested to stay under the JVM 255-slot constructor limit). */
    val vbtEffort: VbtEffortThresholds = VbtEffortThresholds(),
    /** Rule-window and review-overlay settings (nested to stay under the JVM 255-slot constructor limit). */
    val reviewOverlay: ReviewOverlayThresholds = ReviewOverlayThresholds(),
    /** Post-segmentation refinements such as rack-out rejection (nested to stay under the JVM 255-slot constructor limit). */
    val segRefinement: SegmentationRefinementThresholds = SegmentationRefinementThresholds(),
    val gem13MaxDeliveryLatencySec: Double = 4.0,
    val gem14MinPauseDurationSec: Double = 3.0,
    val nfr5MinFreeStorageGb: Double = 2.0
) {
    fun toMap(): Map<String, Double> = linkedMapOf(
        "frmMinVisibility" to frmMinVisibility,
        "frmFrameMarginRatio" to frmFrameMarginRatio,
        "frmSideViewMaxShoulderTorsoRatio" to frmSideViewMaxShoulderTorsoRatio,
        "frmSideViewMaxShoulderXDiffRatio" to frmSideViewMaxShoulderXDiffRatio,
        "frmMinStandingHeightRatio" to frmMinStandingHeightRatio,
        "frmMaxStandingHeightRatio" to frmMaxStandingHeightRatio,
        "frmPerspectiveRatioTolerance" to frmPerspectiveRatioTolerance,
        "frmMinLuminance" to frmMinLuminance,
        "frmMaxLuminance" to frmMaxLuminance,
        "frmBacklightMinSubjectToBgRatio" to frmBacklightMinSubjectToBgRatio,
        "frmBottomMarginRatio" to frmBottomMarginRatio,
        "frmOhpClearanceArmLengths" to frmOhpClearanceArmLengths,
        "frmOhpMinHeadroomTorsoRatio" to frmOhpMinHeadroomTorsoRatio,
        "frmFrontViewMinShoulderTorsoRatio" to frmFrontViewMinShoulderTorsoRatio,
        "oneEuroMinCutoff" to oneEuroMinCutoff,
        "oneEuroBeta" to oneEuroBeta,
        "angleSmoothingAlpha" to angleSmoothingAlpha,
        "maxHoldLowVisFrames" to maxHoldLowVisFrames,
        "nearSideWindowSec" to nearSideWindowSec,
        "farSideBlendVisibility" to farSideBlendVisibility,
        "minLandmarkVisibility" to minLandmarkVisibility,
        "midfootFallbackFootLengthRatio" to midfootFallbackFootLengthRatio,
        "leadInSquatBenchSec" to leadInSquatBenchSec,
        "leadInDeadliftPressSec" to leadInDeadliftPressSec,
        "leadOutSec" to leadOutSec,
        "snippetPaddingSec" to snippetPaddingSec,
        "autoArmStaticVelocityCmPerS" to autoArmStaticVelocityCmPerS,
        "autoArmHoldSec" to autoArmHoldSec,
        "manualStartCountdownSec" to manualStartCountdownSec,
        "minPhaseDurationMs" to minPhaseDurationMs,
        "minRomFraction" to minRomFraction,
        "autoEndIdleSec" to autoEndIdleSec,
        "hardCapSetDurationSec" to hardCapSetDurationSec,
        "pauseMaxVelocityCmPerS" to pauseMaxVelocityCmPerS,
        "pauseMinDurationSec" to pauseMinDurationSec,
        "dl1BarMidfootMaxOffsetCm" to dl1BarMidfootMaxOffsetCm,
        "dl2ShoulderAheadMaxCm" to dl2ShoulderAheadMaxCm,
        "dl3ShoulderBehindMinCm" to dl3ShoulderBehindMinCm,
        "dl4BackAngleMinDeg" to dl4BackAngleMinDeg,
        "dl4BaselineDeltaDeg" to dl4BaselineDeltaDeg,
        "dl5BackAngleMaxDeg" to dl5BackAngleMaxDeg,
        "dl5BaselineDeltaDeg" to dl5BaselineDeltaDeg,
        "dl6MinElbowAngleDeg" to dl6MinElbowAngleDeg,
        "dl7MaxHipShoulderRiseRatio" to dl7MaxHipShoulderRiseRatio,
        "dl7MaxBackAngleDropDeg" to dl7MaxBackAngleDropDeg,
        "dl8MaxBarForwardDriftCm" to dl8MaxBarForwardDriftCm,
        "dl9MinLockoutAngleDeg" to dl9MinLockoutAngleDeg,
        "dl9MinLockoutHoldMs" to dl9MinLockoutHoldMs,
        "dl10MaxHyperextensionDeg" to dl10MaxHyperextensionDeg,
        "dl11MaxEarlyKneeBendDeg" to dl11MaxEarlyKneeBendDeg,
        "dl13VelocityLossWarnFraction" to dl13VelocityLossWarnFraction,
        "sq1DepthBelowKneeCm" to sq1DepthBelowKneeCm,
        "sq2MaxHipShoulderRiseRatio" to sq2MaxHipShoulderRiseRatio,
        "sq2MaxTrunkInclinationIncreaseDeg" to sq2MaxTrunkInclinationIncreaseDeg,
        "sq3MaxBarForwardDriftCm" to sq3MaxBarForwardDriftCm,
        "sq4MaxHeelRiseCm" to sq4MaxHeelRiseCm,
        "sq5MinEccentricDurationSec" to sq5MinEccentricDurationSec,
        "sq6MinLockoutAngleDeg" to sq6MinLockoutAngleDeg,
        "sq7BarPathDeviationFlagCm" to sq7BarPathDeviationFlagCm,
        "sq8FrontKneeValgusDropRatio" to sq8FrontKneeValgusDropRatio,
        "sq10VelocityLossWarnFraction" to sq10VelocityLossWarnFraction,
        "sq11MaxLateralHipShiftCm" to sq11MaxLateralHipShiftCm,
        "sqBaselineBackAngleDeltaDeg" to sqBaselineBackAngleDeltaDeg,
        "sqSsbMinForwardHandOffsetCm" to sqSsbMinForwardHandOffsetCm,
        "sqSsbYokeForwardOffsetCm" to sqSsbYokeForwardOffsetCm,
        "sqBoxMinBottomDwellSec" to sqBoxMinBottomDwellSec,
        "sqBoxMaxDepthStdDevCm" to sqBoxMaxDepthStdDevCm,
        "sqBoxMissedTouchMarginCm" to sqBoxMissedTouchMarginCm,
        "sqBoxMinRepsForKinematicBox" to sqBoxMinRepsForKinematicBox,
        "bp1MinCaudalTouchCm" to bp1MinCaudalTouchCm,
        "bp2MaxForearmAngleFromVerticalDeg" to bp2MaxForearmAngleFromVerticalDeg,
        "bp3MinCranialTravelCm" to bp3MinCranialTravelCm,
        "bp4MaxHipRiseCm" to bp4MaxHipRiseCm,
        "bp4HipRiseCheckEnabled" to bp4HipRiseCheckEnabled,
        "bp5MinTouchDwellMs" to bp5MinTouchDwellMs,
        "bp5MaxReversalAccelCmPerS2" to bp5MaxReversalAccelCmPerS2,
        "bp6MaxWristExtensionDeg" to bp6MaxWristExtensionDeg,
        "bp7MinLockoutElbowAngleDeg" to bp7MinLockoutElbowAngleDeg,
        "bpPausedBenchMinDwellMs" to bpPausedBenchMinDwellMs,
        "bpInclineMinTorsoAngleDeg" to bpInclineMinTorsoAngleDeg,
        "bp8FrontBarTiltMaxCm" to bp8FrontBarTiltMaxCm,
        "bp10VelocityLossWarnFraction" to bp10VelocityLossWarnFraction,
        "bpMinEccentricDurationSec" to bpMinEccentricDurationSec,
        "op1MaxLaybackDeg" to op1MaxLaybackDeg,
        "op2MaxBarForwardMidRangeCm" to op2MaxBarForwardMidRangeCm,
        "op3MaxLockoutOffsetCm" to op3MaxLockoutOffsetCm,
        "op3MinLockoutElbowAngleDeg" to op3MinLockoutElbowAngleDeg,
        "op4MinElbowAheadOfWristCm" to op4MinElbowAheadOfWristCm,
        "op5MaxKneeDipDeg" to op5MaxKneeDipDeg,
        "op5MinPushPressDipDeg" to op5MinPushPressDipDeg,
        "op6MaxRackForwardCm" to op6MaxRackForwardCm,
        "op7VelocityLossWarnFraction" to op7VelocityLossWarnFraction,
        "op8FrontBarTiltMaxCm" to op8FrontBarTiltMaxCm,
        "opBaselineLaybackDeltaDeg" to opBaselineLaybackDeltaDeg,
        "opMinEccentricDurationSec" to opMinEccentricDurationSec,
        "opStartMaxTorsoLeanRatio" to opStartMaxTorsoLeanRatio,
        "opSizeSteadyTolerance" to opSizeSteadyTolerance,
        "opSizeSteadyMinFraction" to opSizeSteadyMinFraction,
        "opSizeMinStandingFrames" to opSizeMinStandingFrames,
        "opSpeedLowTravelFraction" to opSpeedLowTravelFraction,
        "opSpeedHighTravelFraction" to opSpeedHighTravelFraction,
        "opSpeedPeakWindowSec" to opSpeedPeakWindowSec,
        "opSpeedMinSamples" to opSpeedMinSamples,
        "opSpeedMinTravelCm" to opSpeedMinTravelCm,
        "opSpeedMinAscentSec" to opSpeedMinAscentSec,
        "setupCueRepeatCooldownSec" to setupCueRepeatCooldownSec,
        "cueMuteMinThumbsDown" to cueMuteMinThumbsDown,
        "cueMuteLookbackDays" to cueMuteLookbackDays,
        "setupPassHoldSec" to setupPassHoldSec,
        "minPoseFpsForCue" to minPoseFpsForCue,
        "ghostAngleDiffMarginDeg" to ghostAngleDiffMarginDeg,
        "frmReadyGreenHoldSec" to frmReadyGreenHoldSec,
        "vbtMvtSquatMpS" to vbtMvtSquatMpS,
        "vbtMvtDeadliftMpS" to vbtMvtDeadliftMpS,
        "vbtMvtBenchMpS" to vbtMvtBenchMpS,
        "vbtMvtOhpMpS" to vbtMvtOhpMpS,
        "vbtLowFatigueSlowdownPct" to vbtLowFatigueSlowdownPct,
        "vbtVeryHighFatigueSlowdownPct" to vbtVeryHighFatigueSlowdownPct,
        "vbtMoreInTankMinReserveMpS" to vbtMoreInTankMinReserveMpS,
        "vbtAddWeightMinKg" to vbtAddWeightMinKg,
        "vbtAddWeightMaxKg" to vbtAddWeightMaxKg,
        "vbtRpeModelMinSets" to vbtRpeModelMinSets,
        "vbtRpeModelMinSpanRpe" to vbtRpeModelMinSpanRpe,
        "vbtRpeModelMinRSquared" to vbtRpeModelMinRSquared,
        "vbtRpeModelMaxResidualRpe" to vbtRpeModelMaxResidualRpe,
        "vbtRpeModelMinLoggedRpe" to vbtRpeModelMinLoggedRpe,
        "vbtRpeModelExtrapolationMarginMpS" to vbtRpeModelExtrapolationMarginMpS,
        "vbtE1rmMinLoggedRpe" to vbtE1rmMinLoggedRpe,
        "vbtE1rmMaxRepsToFailure" to vbtE1rmMaxRepsToFailure,
        "vbtE1rmRpeUncertaintyRpe" to vbtE1rmRpeUncertaintyRpe,
        "vbtE1rmModelErrorPct" to vbtE1rmModelErrorPct,
        "vbtE1rmMaxRangeHalfWidthPct" to vbtE1rmMaxRangeHalfWidthPct,
        "vbtE1rmLvMinSets" to vbtE1rmLvMinSets,
        "vbtE1rmLvMinLoadSpreadPct" to vbtE1rmLvMinLoadSpreadPct,
        "vbtE1rmLvMinRSquared" to vbtE1rmLvMinRSquared,
        "vbtE1rmLvMinTopSetPct" to vbtE1rmLvMinTopSetPct,
        "vbtE1rmLvMvtUncertaintyMpS" to vbtE1rmLvMvtUncertaintyMpS,
        "vbtE1rmLvVelocityErrorMpS" to vbtE1rmLvVelocityErrorMpS,
        "vbtLoadBucketStepKg" to vbtLoadBucketStepKg,
        "vbtMaxUnbucketedChartPoints" to vbtMaxUnbucketedChartPoints,
        "vbtRpePromptFreshWindowSec" to vbtRpePromptFreshWindowSec,
        "dl7EarlyBarTravelFraction" to dl7EarlyBarTravelFraction,
        "dl7MaxShoulderXDiffRatio" to dl7MaxShoulderXDiffRatio,
        "dl9MinMeasuredLockoutFraction" to dl9MinMeasuredLockoutFraction,
        "ovlIssuePauseSec" to ovlIssuePauseSec,
        "ovlIssueSlowMoSpeed" to ovlIssueSlowMoSpeed,
        "ovlAnnotationMomentWindowSec" to ovlAnnotationMomentWindowSec,
        "ovlFilmingCueMinHiddenSec" to ovlFilmingCueMinHiddenSec,
        "ovlFilmingCueBoxPaddingFraction" to ovlFilmingCueBoxPaddingFraction,
        "ovlFilmingCueMaxDriftToBoxSize" to ovlFilmingCueMaxDriftToBoxSize,
        "ovlFilmingCueBenchMaxSeenFraction" to ovlFilmingCueBenchMaxSeenFraction,
        "frmTrackingCheckWindowSec" to frmTrackingCheckWindowSec,
        "frmTrackingCheckMinSeenFraction" to frmTrackingCheckMinSeenFraction,
        "frmTrackingCheckMinVisibility" to frmTrackingCheckMinVisibility,
        "frmTrackingCheckMinFrames" to frmTrackingCheckMinFrames,
        "frmCloudCameraCheckEnabled" to frmCloudCameraCheckEnabled,
        "frmCameraCheckTimeoutSec" to frmCameraCheckTimeoutSec,
        "frmCameraCheckMaxEdgePx" to frmCameraCheckMaxEdgePx,
        "frmFirstRepMaxLostFraction" to frmFirstRepMaxLostFraction,
        "frmStartNotFoundNoticeSec" to frmStartNotFoundNoticeSec,
        "frmNoticeGapAfterSpeechSec" to frmNoticeGapAfterSpeechSec,
        "frmFormCueGateSettleSec" to frmFormCueGateSettleSec,
        "frmFormCueGateReopenSec" to frmFormCueGateReopenSec,
        "frmShortNoticeWindowMin" to frmShortNoticeWindowMin,
        "liveCueMinRepPoseSeenFraction" to liveCueMinRepPoseSeenFraction,
        "frmBenchStraightOnMinShoulderTorsoRatio" to frmBenchStraightOnMinShoulderTorsoRatio,
        "frmBenchStraightOnMaxTorsoXRatio" to frmBenchStraightOnMaxTorsoXRatio,
        "gemAiRepCountMaxPlausibleReps" to gemAiRepCountMaxPlausibleReps,
        "gemAiMinRepsOutsidePhoneSpan" to gemAiMinRepsOutsidePhoneSpan,
        "gemAiKeepRepsItTimed" to gemAiKeepRepsItTimed,
        "frgGoodMinSeenFraction" to frgGoodMinSeenFraction,
        "frgPoorBelowSeenFraction" to frgPoorBelowSeenFraction,
        "frgBenchMinLifterHeightFraction" to frgBenchMinLifterHeightFraction,
        "frgLyingMaxTorsoRiseFraction" to frgLyingMaxTorsoRiseFraction,
        "frgLastSetMaxAgeMin" to frgLastSetMaxAgeMin,
        "sq1PhoneDepthEnabled" to sq1PhoneDepthEnabled,
        "sq4PhoneHeelsEnabled" to sq4PhoneHeelsEnabled,
        "sq6PhoneLockoutEnabled" to sq6PhoneLockoutEnabled,
        "sq11PhoneHipShiftEnabled" to sq11PhoneHipShiftEnabled,
        "sq3MaxFarFootDisagreementCm" to sq3MaxFarFootDisagreementCm,
        "sqSagittalMaxHeelXDiffCm" to sqSagittalMaxHeelXDiffCm,
        "sq3MaxNearFootDriftCm" to sq3MaxNearFootDriftCm,
        "pltEnabled" to pltEnabled,
        "pltStandardPlateDiameterCm" to pltStandardPlateDiameterCm,
        "pltMinTrackConfidence" to pltMinTrackConfidence,
        "pltMinLockedRepFraction" to pltMinLockedRepFraction,
        "pltTrackTargetWidthPx" to pltTrackTargetWidthPx,
        "pltSmallPlateTargetWidthPx" to pltSmallPlateTargetWidthPx,
        "pltWaveHysteresisCm" to pltWaveHysteresisCm,
        "pltWaveMinRepRomCm" to pltWaveMinRepRomCm,
        "pltWaveMinRomFractionOfP75" to pltWaveMinRomFractionOfP75,
        "pltWaveMinRepDurationMs" to pltWaveMinRepDurationMs,
        "pltWaveMaxRepDurationMs" to pltWaveMaxRepDurationMs,
        "pltWavePlateauMinRomFraction" to pltWavePlateauMinRomFraction,
        "pltWavePlateauMaxVelCmPerS" to pltWavePlateauMaxVelCmPerS,
        "pltWavePlateauHoldSec" to pltWavePlateauHoldSec,
        "pltOfflineMinScore" to pltOfflineMinScore,
        "pltOfflineMinMotionEnergy" to pltOfflineMinMotionEnergy,
        "pltOfflineEarlyExitScore" to pltOfflineEarlyExitScore,
        "pltOfflineEarlyExitMotion" to pltOfflineEarlyExitMotion,
        "pltOfflineDefaultPlateDiameterCm" to pltOfflineDefaultPlateDiameterCm,
        "pltOfflineSmallPlateBelowCm" to pltOfflineSmallPlateBelowCm,
        "pltFaceDiameterCm" to pltFaceDiameterCm,
        "pltOfflineMaxBoxWidthFrac" to pltOfflineMaxBoxWidthFrac,
        "pltOfflineFaceRescueMinScore" to pltOfflineFaceRescueMinScore,
        "pltOfflineFaceRescueMinMotion" to pltOfflineFaceRescueMinMotion,
        "pltOfflineFaceEllipseEnabled" to pltOfflineFaceEllipseEnabled,
        "pltOfflineKensui25DiameterCm" to pltOfflineKensui25DiameterCm,
        "pltFaceMinPixels" to pltFaceMinPixels,
        "pltFaceMinChroma" to pltFaceMinChroma,
        "pltFaceMinGreenRatio" to pltFaceMinGreenRatio,
        "pltFaceMinCoverage" to pltFaceMinCoverage,
        "pltFaceMinPrintFraction" to pltFaceMinPrintFraction,
        "pltFaceMinPrintContrast" to pltFaceMinPrintContrast,
        "pltFaceMinMotionRatio" to pltFaceMinMotionRatio,
        "pltOfflineMinPlateCm" to pltOfflineMinPlateCm,
        "pltOfflineMaxPlateHeightCm" to pltOfflineMaxPlateHeightCm,
        "pltOfflineLifterJointMinVisibility" to pltOfflineLifterJointMinVisibility,
        "pltOfflineLifterPoseMaxGapMs" to pltOfflineLifterPoseMaxGapMs,
        "pltOfflineRetryStepMs" to pltOfflineRetryStepMs,
        "pltOfflineMaxExtraFrames" to pltOfflineMaxExtraFrames,
        "pltTravelCheckMinOtherSets" to pltTravelCheckMinOtherSets,
        "pltTravelCheckMaxDeviationPct" to pltTravelCheckMaxDeviationPct,
        "pltCountNeedsSecondCounter" to pltCountNeedsSecondCounter,
        "pltTrackBeforeDebrief" to pltTrackBeforeDebrief,
        "pltReadDeclaredVideoColours" to pltReadDeclaredVideoColours,
        "pltEdgeClipMarginPx" to pltEdgeClipMarginPx,
        "pltEdgeClipMinFrames" to pltEdgeClipMinFrames,
        "pltCloudVisualSizingEnabled" to pltCloudVisualSizingEnabled,
        "gemFilesApiMinFileMb" to gemFilesApiMinFileMb,
        "gemMaxPhaseStills" to gemMaxPhaseStills,
        "gemCalibratedHybridPromptEnabled" to gemCalibratedHybridPromptEnabled,
        "gemPreviousSetMaxGapMin" to gemPreviousSetMaxGapMin,
        "camMaxVideoStartOffsetMs" to camMaxVideoStartOffsetMs,
        "segRackOutMaxRomFraction" to segRackOutMaxRomFraction,
        "segRackOutMaxEccentricFraction" to segRackOutMaxEccentricFraction,
        "segRackOutMinPriorReps" to segRackOutMinPriorReps,
        "segCountOnlyMinReps" to segCountOnlyMinReps,
        "segCountOnlyReachPercentile" to segCountOnlyReachPercentile,
        "segCountOnlyArmsUpFraction" to segCountOnlyArmsUpFraction,
        "segCountOnlyArmsDownFraction" to segCountOnlyArmsDownFraction,
        "segCountOnlyMinArmsDownFrames" to segCountOnlyMinArmsDownFrames,
        "segCountOnlyRhythmToleranceFraction" to segCountOnlyRhythmToleranceFraction,
        "segCountOnlyMinRepSec" to segCountOnlyMinRepSec,
        "segCountOnlyMaxRepSec" to segCountOnlyMaxRepSec,
        "segCountOnlyMaxRestSec" to segCountOnlyMaxRestSec,
        "segCountOnlyMaxLyingBackAngleDeg" to segCountOnlyMaxLyingBackAngleDeg,
        "segGlitchMaxDeviationToTorso" to segGlitchMaxDeviationToTorso,
        "segGlitchNeighborFrames" to segGlitchNeighborFrames,
        "segGlitchWindowSec" to segGlitchWindowSec,
        "segGlitchMaxTorsoInvertSin" to segGlitchMaxTorsoInvertSin,
        "segMaxPoseJumpToFrameWidth" to segMaxPoseJumpToFrameWidth,
        "segPoseReacquireHoldFrames" to segPoseReacquireHoldFrames,
        "segWalkOffIdleSec" to segWalkOffIdleSec,
        "segWalkOffDropoutFrames" to segWalkOffDropoutFrames,
        "segFailedRepMinDropFraction" to segFailedRepMinDropFraction,
        "segMissedRepMinTravelFraction" to segMissedRepMinTravelFraction,
        "segMissedRepMinRiseFraction" to segMissedRepMinRiseFraction,
        "segMissedPullMinElbowDeg" to segMissedPullMinElbowDeg,
        "segTopReversalMinTopSec" to segTopReversalMinTopSec,
        "segTopReversalMinTopFrames" to segTopReversalMinTopFrames,
        "segSquatRomLookbackMs" to segSquatRomLookbackMs,
        "segSquatRomMinLeadFrames" to segSquatRomMinLeadFrames,
        "segSquatRomMaxGapMs" to segSquatRomMaxGapMs,
        "segSquatRomMaxSpeedCmPerS" to segSquatRomMaxSpeedCmPerS,
        "segSpeedSettleAfterLossSec" to segSpeedSettleAfterLossSec,
        "segPoorTrackingLostFraction" to segPoorTrackingLostFraction,
        "segPoorTrackingMaxGapSec" to segPoorTrackingMaxGapSec,
        "segLockoutUprightBackAngleDeg" to segLockoutUprightBackAngleDeg,
        "segTrailingPullMaxSpeedFraction" to segTrailingPullMaxSpeedFraction,
        "segTrailingPullHoldSec" to segTrailingPullHoldSec,
        "segDeadStopMaxVelocityCmPerS" to segDeadStopMaxVelocityCmPerS,
        "segTopStartMinBackAngleDeg" to segTopStartMinBackAngleDeg,
        "segTopStartMinJointAngleDeg" to segTopStartMinJointAngleDeg,
        "segTopLockoutMinJointAngleDeg" to segTopLockoutMinJointAngleDeg,
        "segTopHandBelowHipMaxCm" to segTopHandBelowHipMaxCm,
        "segTopHandAboveHipMaxCm" to segTopHandAboveHipMaxCm,
        "segTopStartFrames" to segTopStartFrames,
        "segTopDepartDropCm" to segTopDepartDropCm,
        "segTopDepartWindowSec" to segTopDepartWindowSec,
        "segTopMinDescentCm" to segTopMinDescentCm,
        "segTopMinRepSec" to segTopMinRepSec,
        "segTopNearBottomBandCm" to segTopNearBottomBandCm,
        "segTopFloorRestSec" to segTopFloorRestSec,
        "segTopPutDownDeeperCm" to segTopPutDownDeeperCm,
        "segOfflineDeadliftFromTopEnabled" to segOfflineDeadliftFromTopEnabled,
        "segSquatWalkAwayHoldSec" to segSquatWalkAwayHoldSec,
        "segSquatWalkAwayCm" to segSquatWalkAwayCm,
        "segPressElbowSplitRatio" to segPressElbowSplitRatio,
        "segPressShoulderSplitRatio" to segPressShoulderSplitRatio,
        "segRdlLabelMinReps" to segRdlLabelMinReps,
        "segBenchMaxPlausibleRomCm" to segBenchMaxPlausibleRomCm,
        "segGlitchMinReferenceHeightRatio" to segGlitchMinReferenceHeightRatio,
        "segBarProxyMaxWristYDiffRatio" to segBarProxyMaxWristYDiffRatio,
        "segBenchMinDescentCm" to segBenchMinDescentCm,
        "segBenchMaxRepDropoutSec" to segBenchMaxRepDropoutSec,
        "bpCloseGripMaxWristToShoulderRatio" to bpCloseGripMaxWristToShoulderRatio,
        "bpInclineMinShoulderElevationCm" to bpInclineMinShoulderElevationCm,
        "poseMinDetectionConfidence" to poseMinDetectionConfidence,
        "poseMinPresenceConfidence" to poseMinPresenceConfidence,
        "poseMinTrackingConfidence" to poseMinTrackingConfidence,
        "segTrailingSetupGapSec" to segTrailingSetupGapSec,
        "segMissedRepTailSec" to segMissedRepTailSec,
        "segTrimIslandGapSec" to segTrimIslandGapSec,
        "segTrimMinIslandSec" to segTrimMinIslandSec,
        "sqSsbMinPoseCoverage" to sqSsbMinPoseCoverage,
        "sqSsbMinNearWristVisibleFraction" to sqSsbMinNearWristVisibleFraction,
        "sqSsbMinElbowForwardOffsetCm" to sqSsbMinElbowForwardOffsetCm,
        "sqPhoneVariantAutoDetectEnabled" to sqPhoneVariantAutoDetectEnabled,
        "sqAiVariantConfirmSets" to sqAiVariantConfirmSets,
        "sqAiVariantSameWorkoutMaxGapMin" to sqAiVariantSameWorkoutMaxGapMin,
        "gem13MaxDeliveryLatencySec" to gem13MaxDeliveryLatencySec,
        "gem14MinPauseDurationSec" to gem14MinPauseDurationSec,
        "nfr5MinFreeStorageGb" to nfr5MinFreeStorageGb
    )

    val vbtLowFatigueSlowdownPct: Double get() = vbtEffort.vbtLowFatigueSlowdownPct
    val vbtVeryHighFatigueSlowdownPct: Double get() = vbtEffort.vbtVeryHighFatigueSlowdownPct
    val vbtMoreInTankMinReserveMpS: Double get() = vbtEffort.vbtMoreInTankMinReserveMpS
    val vbtAddWeightMinKg: Double get() = vbtEffort.vbtAddWeightMinKg
    val vbtAddWeightMaxKg: Double get() = vbtEffort.vbtAddWeightMaxKg
    val vbtRpeModelMinSets: Double get() = vbtEffort.vbtRpeModelMinSets
    val vbtRpeModelMinSpanRpe: Double get() = vbtEffort.vbtRpeModelMinSpanRpe
    val vbtRpeModelMinRSquared: Double get() = vbtEffort.vbtRpeModelMinRSquared
    val vbtRpeModelMaxResidualRpe: Double get() = vbtEffort.vbtRpeModelMaxResidualRpe
    val vbtRpeModelMinLoggedRpe: Double get() = vbtEffort.vbtRpeModelMinLoggedRpe
    val vbtRpeModelExtrapolationMarginMpS: Double get() = vbtEffort.vbtRpeModelExtrapolationMarginMpS
    val vbtE1rmMinLoggedRpe: Double get() = vbtEffort.vbtE1rmMinLoggedRpe
    val vbtE1rmMaxRepsToFailure: Double get() = vbtEffort.vbtE1rmMaxRepsToFailure
    val vbtE1rmRpeUncertaintyRpe: Double get() = vbtEffort.vbtE1rmRpeUncertaintyRpe
    val vbtE1rmModelErrorPct: Double get() = vbtEffort.vbtE1rmModelErrorPct
    val vbtE1rmMaxRangeHalfWidthPct: Double get() = vbtEffort.vbtE1rmMaxRangeHalfWidthPct
    val vbtE1rmLvMinSets: Double get() = vbtEffort.vbtE1rmLvMinSets
    val vbtE1rmLvMinLoadSpreadPct: Double get() = vbtEffort.vbtE1rmLvMinLoadSpreadPct
    val vbtE1rmLvMinRSquared: Double get() = vbtEffort.vbtE1rmLvMinRSquared
    val vbtE1rmLvMinTopSetPct: Double get() = vbtEffort.vbtE1rmLvMinTopSetPct
    val vbtE1rmLvMvtUncertaintyMpS: Double get() = vbtEffort.vbtE1rmLvMvtUncertaintyMpS
    val vbtE1rmLvVelocityErrorMpS: Double get() = vbtEffort.vbtE1rmLvVelocityErrorMpS
    val vbtLoadBucketStepKg: Double get() = vbtEffort.vbtLoadBucketStepKg
    val vbtMaxUnbucketedChartPoints: Double get() = vbtEffort.vbtMaxUnbucketedChartPoints
    val vbtRpePromptFreshWindowSec: Double get() = vbtEffort.vbtRpePromptFreshWindowSec

    val dl7EarlyBarTravelFraction: Double get() = reviewOverlay.dl7EarlyBarTravelFraction
    val dl7MaxShoulderXDiffRatio: Double get() = reviewOverlay.dl7MaxShoulderXDiffRatio
    val dl9MinMeasuredLockoutFraction: Double get() = reviewOverlay.dl9MinMeasuredLockoutFraction
    val ovlIssuePauseSec: Double get() = reviewOverlay.ovlIssuePauseSec
    val ovlIssueSlowMoSpeed: Double get() = reviewOverlay.ovlIssueSlowMoSpeed
    val ovlAnnotationMomentWindowSec: Double get() = reviewOverlay.ovlAnnotationMomentWindowSec
    val ovlFilmingCueMinHiddenSec: Double get() = reviewOverlay.ovlFilmingCueMinHiddenSec
    val ovlFilmingCueBoxPaddingFraction: Double get() = reviewOverlay.ovlFilmingCueBoxPaddingFraction
    val ovlFilmingCueMaxDriftToBoxSize: Double get() = reviewOverlay.ovlFilmingCueMaxDriftToBoxSize
    val ovlFilmingCueBenchMaxSeenFraction: Double get() = reviewOverlay.ovlFilmingCueBenchMaxSeenFraction
    val frmTrackingCheckWindowSec: Double get() = reviewOverlay.frmTrackingCheckWindowSec
    val frmTrackingCheckMinSeenFraction: Double get() = reviewOverlay.frmTrackingCheckMinSeenFraction
    val frmTrackingCheckMinVisibility: Double get() = reviewOverlay.frmTrackingCheckMinVisibility
    val frmTrackingCheckMinFrames: Double get() = reviewOverlay.frmTrackingCheckMinFrames
    val frmCloudCameraCheckEnabled: Double get() = reviewOverlay.frmCloudCameraCheckEnabled
    val frmCameraCheckTimeoutSec: Double get() = reviewOverlay.frmCameraCheckTimeoutSec
    val frmCameraCheckMaxEdgePx: Double get() = reviewOverlay.frmCameraCheckMaxEdgePx
    val frmFirstRepMaxLostFraction: Double get() = reviewOverlay.frmFirstRepMaxLostFraction
    val frmStartNotFoundNoticeSec: Double get() = reviewOverlay.frmStartNotFoundNoticeSec
    val frmNoticeGapAfterSpeechSec: Double get() = reviewOverlay.frmNoticeGapAfterSpeechSec
    val frmFormCueGateSettleSec: Double get() = reviewOverlay.frmFormCueGateSettleSec
    val frmFormCueGateReopenSec: Double get() = reviewOverlay.frmFormCueGateReopenSec
    val frmShortNoticeWindowMin: Double get() = reviewOverlay.frmShortNoticeWindowMin
    val liveCueMinRepPoseSeenFraction: Double get() = reviewOverlay.liveCueMinRepPoseSeenFraction
    val frmBenchStraightOnMinShoulderTorsoRatio: Double get() = reviewOverlay.frmBenchStraightOnMinShoulderTorsoRatio
    val frmBenchStraightOnMaxTorsoXRatio: Double get() = reviewOverlay.frmBenchStraightOnMaxTorsoXRatio
    val gemAiRepCountMaxPlausibleReps: Double get() = reviewOverlay.gemAiRepCountMaxPlausibleReps
    val gemAiMinRepsOutsidePhoneSpan: Double get() = reviewOverlay.gemAiMinRepsOutsidePhoneSpan
    val gemAiKeepRepsItTimed: Double get() = reviewOverlay.gemAiKeepRepsItTimed
    /** REP-AI-4: true while the AI review cannot remove a phone rep that one of its own rep times lies on. */
    val aiCannotRemoveRepsItTimed: Boolean get() = gemAiKeepRepsItTimed >= 0.5
    val frgGoodMinSeenFraction: Double get() = reviewOverlay.frgGoodMinSeenFraction
    val frgPoorBelowSeenFraction: Double get() = reviewOverlay.frgPoorBelowSeenFraction
    val frgBenchMinLifterHeightFraction: Double get() = reviewOverlay.frgBenchMinLifterHeightFraction
    val frgLyingMaxTorsoRiseFraction: Double get() = reviewOverlay.frgLyingMaxTorsoRiseFraction
    val frgLastSetMaxAgeMin: Double get() = reviewOverlay.frgLastSetMaxAgeMin
    val sq1PhoneDepthEnabled: Double get() = reviewOverlay.sq1PhoneDepthEnabled
    /** DPT-1: true when the phone's own squat depth reading is in use ([sq1PhoneDepthEnabled] switched on). */
    val phoneMeasuresSquatDepth: Boolean get() = sq1PhoneDepthEnabled >= 0.5
    val sq4PhoneHeelsEnabled: Double get() = reviewOverlay.sq4PhoneHeelsEnabled
    /** SQ-4 / CUE-7 (M_CUE2): true when the phone's own heel-lift reading is in use ([sq4PhoneHeelsEnabled] on). */
    val phoneMeasuresSquatHeels: Boolean get() = sq4PhoneHeelsEnabled >= 0.5
    val sq6PhoneLockoutEnabled: Double get() = reviewOverlay.sq6PhoneLockoutEnabled
    /** SQ-6 / CUE-7 (M_CUE2): true when the phone's own squat lockout reading is in use ([sq6PhoneLockoutEnabled] on). */
    val phoneMeasuresSquatLockout: Boolean get() = sq6PhoneLockoutEnabled >= 0.5
    val sq11PhoneHipShiftEnabled: Double get() = reviewOverlay.sq11PhoneHipShiftEnabled
    /** SQ-11 / CUE-7 (M_CUE3, ADR 19): true when the phone's own squat lateral hip-shift reading is in use. */
    val phoneMeasuresSquatHipShift: Boolean get() = sq11PhoneHipShiftEnabled >= 0.5
    val sq3MaxFarFootDisagreementCm: Double get() = reviewOverlay.sq3MaxFarFootDisagreementCm
    val sqSagittalMaxHeelXDiffCm: Double get() = reviewOverlay.sqSagittalMaxHeelXDiffCm
    val sq3MaxNearFootDriftCm: Double get() = reviewOverlay.sq3MaxNearFootDriftCm
    val pltEnabled: Double get() = reviewOverlay.pltEnabled
    val pltStandardPlateDiameterCm: Double get() = reviewOverlay.pltStandardPlateDiameterCm
    val pltMinTrackConfidence: Double get() = reviewOverlay.pltMinTrackConfidence
    val pltMinLockedRepFraction: Double get() = reviewOverlay.pltMinLockedRepFraction
    val pltTrackTargetWidthPx: Double get() = reviewOverlay.pltTrackTargetWidthPx
    val pltSmallPlateTargetWidthPx: Double get() = reviewOverlay.pltSmallPlateTargetWidthPx
    val pltWaveHysteresisCm: Double get() = reviewOverlay.pltWaveHysteresisCm
    val pltWaveMinRepRomCm: Double get() = reviewOverlay.pltWaveMinRepRomCm
    val pltWaveMinRomFractionOfP75: Double get() = reviewOverlay.pltWaveMinRomFractionOfP75
    val pltWaveMinRepDurationMs: Double get() = reviewOverlay.pltWaveMinRepDurationMs
    val pltWaveMaxRepDurationMs: Double get() = reviewOverlay.pltWaveMaxRepDurationMs
    val pltWavePlateauMinRomFraction: Double get() = reviewOverlay.pltWavePlateauMinRomFraction
    val pltWavePlateauMaxVelCmPerS: Double get() = reviewOverlay.pltWavePlateauMaxVelCmPerS
    val pltWavePlateauHoldSec: Double get() = reviewOverlay.pltWavePlateauHoldSec
    val pltOfflineMinScore: Double get() = reviewOverlay.pltOfflineMinScore
    val pltOfflineMinMotionEnergy: Double get() = reviewOverlay.pltOfflineMinMotionEnergy
    val pltOfflineEarlyExitScore: Double get() = reviewOverlay.pltOfflineEarlyExitScore
    val pltOfflineEarlyExitMotion: Double get() = reviewOverlay.pltOfflineEarlyExitMotion
    val pltOfflineDefaultPlateDiameterCm: Double get() = reviewOverlay.pltOfflineDefaultPlateDiameterCm
    val pltOfflineSmallPlateBelowCm: Double get() = reviewOverlay.pltOfflineSmallPlateBelowCm
    val pltFaceDiameterCm: Double get() = reviewOverlay.pltFaceDiameterCm
    val pltOfflineMaxBoxWidthFrac: Double get() = reviewOverlay.pltOfflineMaxBoxWidthFrac
    val pltOfflineFaceRescueMinScore: Double get() = reviewOverlay.pltOfflineFaceRescueMinScore
    val pltOfflineFaceRescueMinMotion: Double get() = reviewOverlay.pltOfflineFaceRescueMinMotion
    val pltOfflineFaceEllipseEnabled: Double get() = reviewOverlay.pltOfflineFaceEllipseEnabled
    val pltOfflineKensui25DiameterCm: Double get() = reviewOverlay.pltOfflineKensui25DiameterCm
    val pltFaceMinPixels: Double get() = reviewOverlay.pltFaceMinPixels
    val pltFaceMinChroma: Double get() = reviewOverlay.pltFaceMinChroma
    val pltFaceMinGreenRatio: Double get() = reviewOverlay.pltFaceMinGreenRatio
    val pltFaceMinCoverage: Double get() = reviewOverlay.pltFaceMinCoverage
    val pltFaceMinPrintFraction: Double get() = reviewOverlay.pltFaceMinPrintFraction
    val pltFaceMinPrintContrast: Double get() = reviewOverlay.pltFaceMinPrintContrast
    val pltFaceMinMotionRatio: Double get() = reviewOverlay.pltFaceMinMotionRatio
    val pltOfflineMinPlateCm: Double get() = reviewOverlay.pltOfflineMinPlateCm
    val pltOfflineMaxPlateHeightCm: Double get() = reviewOverlay.pltOfflineMaxPlateHeightCm
    val pltOfflineLifterJointMinVisibility: Double get() = reviewOverlay.pltOfflineLifterJointMinVisibility
    val pltOfflineLifterPoseMaxGapMs: Double get() = reviewOverlay.pltOfflineLifterPoseMaxGapMs
    val pltOfflineRetryStepMs: Double get() = reviewOverlay.pltOfflineRetryStepMs
    val pltOfflineMaxExtraFrames: Double get() = reviewOverlay.pltOfflineMaxExtraFrames
    val pltTravelCheckMinOtherSets: Double get() = reviewOverlay.pltTravelCheckMinOtherSets
    val pltTravelCheckMaxDeviationPct: Double get() = reviewOverlay.pltTravelCheckMaxDeviationPct
    val pltCountNeedsSecondCounter: Double get() = reviewOverlay.pltCountNeedsSecondCounter
    /** PLT-21: true while a plate count that stands alone against body tracking and the AI review is not taken. */
    val plateCountNeedsSecondCounter: Boolean get() = pltCountNeedsSecondCounter >= 0.5
    val pltTrackBeforeDebrief: Double get() = reviewOverlay.pltTrackBeforeDebrief
    val trackPlateBeforeDebrief: Boolean get() = pltTrackBeforeDebrief >= 0.5
    val pltReadDeclaredVideoColours: Double get() = reviewOverlay.pltReadDeclaredVideoColours
    val pltEdgeClipMarginPx: Double get() = reviewOverlay.pltEdgeClipMarginPx
    val pltEdgeClipMinFrames: Double get() = reviewOverlay.pltEdgeClipMinFrames
    val pltCloudVisualSizingEnabled: Double get() = reviewOverlay.pltCloudVisualSizingEnabled
    /** PLT-13 / PLT-15 / PLT-16 (M_PSZ3, ADR 18): true while unverified on-device plates are visually sized online. */
    val cloudVisualPlateSizingEnabled: Boolean get() = pltCloudVisualSizingEnabled >= 0.5
    /** PLT-20: true while the plate tracker reads a video's frames by the colour range and matrix the video declares. */
    val plateFramesReadAsDeclared: Boolean get() = pltReadDeclaredVideoColours >= 0.5
    val gemFilesApiMinFileMb: Double get() = reviewOverlay.gemFilesApiMinFileMb
    val gemMaxPhaseStills: Double get() = reviewOverlay.gemMaxPhaseStills
    val maxPhaseStills: Int get() = kotlin.math.round(gemMaxPhaseStills).toInt().coerceAtLeast(0)
    val gemCalibratedHybridPromptEnabled: Double get() = reviewOverlay.gemCalibratedHybridPromptEnabled
    /** GEM-2 / CUE-7 (M_HYBRID1, ADR 17): true while debrief requests use the calibrated hybrid prompt & compact JSON. */
    val calibratedHybridPromptEnabled: Boolean get() = gemCalibratedHybridPromptEnabled >= 0.5
    val gemPreviousSetMaxGapMin: Double get() = reviewOverlay.gemPreviousSetMaxGapMin
    val camMaxVideoStartOffsetMs: Double get() = reviewOverlay.camMaxVideoStartOffsetMs

    val segRackOutMaxRomFraction: Double get() = segRefinement.segRackOutMaxRomFraction
    val segRackOutMaxEccentricFraction: Double get() = segRefinement.segRackOutMaxEccentricFraction
    val segRackOutMinPriorReps: Double get() = segRefinement.segRackOutMinPriorReps
    val segCountOnlyMinReps: Double get() = segRefinement.segCountOnlyMinReps
    val segCountOnlyReachPercentile: Double get() = segRefinement.segCountOnlyReachPercentile
    val segCountOnlyArmsUpFraction: Double get() = segRefinement.segCountOnlyArmsUpFraction
    val segCountOnlyArmsDownFraction: Double get() = segRefinement.segCountOnlyArmsDownFraction
    val segCountOnlyMinArmsDownFrames: Double get() = segRefinement.segCountOnlyMinArmsDownFrames
    val segCountOnlyRhythmToleranceFraction: Double get() = segRefinement.segCountOnlyRhythmToleranceFraction
    val segCountOnlyMinRepSec: Double get() = segRefinement.segCountOnlyMinRepSec
    val segCountOnlyMaxRepSec: Double get() = segRefinement.segCountOnlyMaxRepSec
    val segCountOnlyMaxRestSec: Double get() = segRefinement.segCountOnlyMaxRestSec
    val segCountOnlyMaxLyingBackAngleDeg: Double get() = segRefinement.segCountOnlyMaxLyingBackAngleDeg
    val segGlitchMaxDeviationToTorso: Double get() = segRefinement.segGlitchMaxDeviationToTorso
    val segGlitchNeighborFrames: Double get() = segRefinement.segGlitchNeighborFrames
    val segGlitchWindowSec: Double get() = segRefinement.segGlitchWindowSec
    val segGlitchMaxTorsoInvertSin: Double get() = segRefinement.segGlitchMaxTorsoInvertSin
    val segMaxPoseJumpToFrameWidth: Double get() = segRefinement.segMaxPoseJumpToFrameWidth
    val segPoseReacquireHoldFrames: Double get() = segRefinement.segPoseReacquireHoldFrames
    val segWalkOffIdleSec: Double get() = segRefinement.segWalkOffIdleSec
    val segWalkOffDropoutFrames: Double get() = segRefinement.segWalkOffDropoutFrames
    val segFailedRepMinDropFraction: Double get() = segRefinement.segFailedRepMinDropFraction
    val segMissedRepMinTravelFraction: Double get() = segRefinement.segMissedRepMinTravelFraction
    val segMissedRepMinRiseFraction: Double get() = segRefinement.segMissedRepMinRiseFraction
    val segMissedPullMinElbowDeg: Double get() = segRefinement.segMissedPullMinElbowDeg
    val segTopReversalMinTopSec: Double get() = segRefinement.segTopReversalMinTopSec
    val segTopReversalMinTopFrames: Double get() = segRefinement.segTopReversalMinTopFrames
    val segSquatRomLookbackMs: Double get() = segRefinement.segSquatRomLookbackMs
    val segSquatRomMinLeadFrames: Double get() = segRefinement.segSquatRomMinLeadFrames
    val segSquatRomMaxGapMs: Double get() = segRefinement.segSquatRomMaxGapMs
    val segSquatRomMaxSpeedCmPerS: Double get() = segRefinement.segSquatRomMaxSpeedCmPerS
    val segSpeedSettleAfterLossSec: Double get() = segRefinement.segSpeedSettleAfterLossSec
    val segPoorTrackingLostFraction: Double get() = segRefinement.segPoorTrackingLostFraction
    val segPoorTrackingMaxGapSec: Double get() = segRefinement.segPoorTrackingMaxGapSec
    val segLockoutUprightBackAngleDeg: Double get() = segRefinement.segLockoutUprightBackAngleDeg
    val segTrailingPullMaxSpeedFraction: Double get() = segRefinement.segTrailingPullMaxSpeedFraction
    val segTrailingPullHoldSec: Double get() = segRefinement.segTrailingPullHoldSec
    val segDeadStopMaxVelocityCmPerS: Double get() = segRefinement.segDeadStopMaxVelocityCmPerS
    val segTopStartMinBackAngleDeg: Double get() = segRefinement.segTopStartMinBackAngleDeg
    val segTopStartMinJointAngleDeg: Double get() = segRefinement.segTopStartMinJointAngleDeg
    val segTopLockoutMinJointAngleDeg: Double get() = segRefinement.segTopLockoutMinJointAngleDeg
    val segTopHandBelowHipMaxCm: Double get() = segRefinement.segTopHandBelowHipMaxCm
    val segTopHandAboveHipMaxCm: Double get() = segRefinement.segTopHandAboveHipMaxCm
    val segTopStartFrames: Double get() = segRefinement.segTopStartFrames
    val segTopDepartDropCm: Double get() = segRefinement.segTopDepartDropCm
    val segTopDepartWindowSec: Double get() = segRefinement.segTopDepartWindowSec
    val segTopMinDescentCm: Double get() = segRefinement.segTopMinDescentCm
    val segTopMinRepSec: Double get() = segRefinement.segTopMinRepSec
    val segTopNearBottomBandCm: Double get() = segRefinement.segTopNearBottomBandCm
    val segTopFloorRestSec: Double get() = segRefinement.segTopFloorRestSec
    val segTopPutDownDeeperCm: Double get() = segRefinement.segTopPutDownDeeperCm
    val segOfflineDeadliftFromTopEnabled: Double get() = segRefinement.segOfflineDeadliftFromTopEnabled
    val segSquatWalkAwayHoldSec: Double get() = segRefinement.segSquatWalkAwayHoldSec
    val segSquatWalkAwayCm: Double get() = segRefinement.segSquatWalkAwayCm
    val segPressElbowSplitRatio: Double get() = segRefinement.segPressElbowSplitRatio
    val segPressShoulderSplitRatio: Double get() = segRefinement.segPressShoulderSplitRatio
    val segRdlLabelMinReps: Double get() = segRefinement.segRdlLabelMinReps
    /** SEG-8 (M_RDL2): true when post-set [SetLocalizer] segments top-start RDLs ([segOfflineDeadliftFromTopEnabled] >= 0.5). */
    val offlineDeadliftFromTopEnabled: Boolean get() = segOfflineDeadliftFromTopEnabled >= 0.5
    val segBenchMaxPlausibleRomCm: Double get() = segRefinement.segBenchMaxPlausibleRomCm
    val segGlitchMinReferenceHeightRatio: Double get() = segRefinement.segGlitchMinReferenceHeightRatio
    val segBarProxyMaxWristYDiffRatio: Double get() = segRefinement.segBarProxyMaxWristYDiffRatio
    val segBenchMinDescentCm: Double get() = segRefinement.segBenchMinDescentCm
    val segBenchMaxRepDropoutSec: Double get() = segRefinement.segBenchMaxRepDropoutSec
    val bpCloseGripMaxWristToShoulderRatio: Double get() = segRefinement.bpCloseGripMaxWristToShoulderRatio
    val bpInclineMinShoulderElevationCm: Double get() = segRefinement.bpInclineMinShoulderElevationCm
    val poseMinDetectionConfidence: Double get() = segRefinement.poseMinDetectionConfidence
    val poseMinPresenceConfidence: Double get() = segRefinement.poseMinPresenceConfidence
    val poseMinTrackingConfidence: Double get() = segRefinement.poseMinTrackingConfidence
    val segTrailingSetupGapSec: Double get() = segRefinement.segTrailingSetupGapSec
    val segMissedRepTailSec: Double get() = segRefinement.segMissedRepTailSec
    val segTrimIslandGapSec: Double get() = segRefinement.segTrimIslandGapSec
    val segTrimMinIslandSec: Double get() = segRefinement.segTrimMinIslandSec
    val sqSsbMinPoseCoverage: Double get() = segRefinement.sqSsbMinPoseCoverage
    val sqSsbMinNearWristVisibleFraction: Double get() = segRefinement.sqSsbMinNearWristVisibleFraction
    val sqSsbMinElbowForwardOffsetCm: Double get() = segRefinement.sqSsbMinElbowForwardOffsetCm
    val sqPhoneVariantAutoDetectEnabled: Double get() = segRefinement.sqPhoneVariantAutoDetectEnabled
    val phoneAutoDetectsSquatVariant: Boolean get() = sqPhoneVariantAutoDetectEnabled >= 0.5
    val sqAiVariantConfirmSets: Double get() = segRefinement.sqAiVariantConfirmSets
    val aiSquatVariantConfirmSets: Int get() = kotlin.math.round(sqAiVariantConfirmSets).toInt().coerceAtLeast(1)
    val sqAiVariantSameWorkoutMaxGapMin: Double get() = segRefinement.sqAiVariantSameWorkoutMaxGapMin

    /** Per-lift "significant slowdown" fraction (DL-13 / SQ-10 / BP-10 / OP-7). */
    fun velocityLossWarnFractionFor(liftType: LiftType): Double = when (liftType) {
        LiftType.DEADLIFT -> dl13VelocityLossWarnFraction
        LiftType.BACK_SQUAT -> sq10VelocityLossWarnFraction
        LiftType.BENCH_PRESS -> bp10VelocityLossWarnFraction
        LiftType.OVERHEAD_PRESS -> op7VelocityLossWarnFraction
    }

    fun mvtForLift(liftType: LiftType): Double = when (liftType) {
        LiftType.BACK_SQUAT -> vbtMvtSquatMpS
        LiftType.DEADLIFT -> vbtMvtDeadliftMpS
        LiftType.BENCH_PRESS -> vbtMvtBenchMpS
        LiftType.OVERHEAD_PRESS -> vbtMvtOhpMpS
    }

    fun getValue(key: String): Double {
        return toMap()[key] ?: DEFAULTS.toMap()[key] ?: 0.0
    }

    fun withOverride(key: String, value: Double): ThresholdConfig {
        val updated = toMap().toMutableMap()
        if (updated.containsKey(key)) {
            updated[key] = value
        }
        return fromMap(updated)
    }

    fun leadInSecondsFor(liftType: LiftType): Double = when (liftType) {
        LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> leadInSquatBenchSec
        LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS -> leadInDeadliftPressSec
    }

    companion object {
        const val DEFAULT_SHORT_CLIP_MAX_SEC = 60.0
        const val DEFAULT_MAX_UPLOAD_CLIP_SEC = 90.0
        /** GEM-4/GEM-18: AI review network timeouts (internal; not a lifter setting). */
        const val GEMINI_CONNECT_TIMEOUT_SEC = 20L
        const val GEMINI_WRITE_TIMEOUT_SEC = 120L
        /**
         * Longest silence allowed while waiting for the review to start or continue streaming. Tried at 240 s on
         * 2026-11-21; a request that got no answer then cost four minutes before its retry, which answered in
         * 17 s (owner-confirmed back to 120 s, 2026-11-22).
         */
        const val GEMINI_READ_TIMEOUT_SEC = 120L

        val DEFAULTS = ThresholdConfig()

        fun resetToDefaults(): ThresholdConfig = DEFAULTS

        fun fromMap(map: Map<String, Double>): ThresholdConfig {
            val d = DEFAULTS
            return ThresholdConfig(
                frmMinVisibility = map["frmMinVisibility"] ?: d.frmMinVisibility,
                frmFrameMarginRatio = map["frmFrameMarginRatio"] ?: d.frmFrameMarginRatio,
                frmSideViewMaxShoulderTorsoRatio = map["frmSideViewMaxShoulderTorsoRatio"] ?: d.frmSideViewMaxShoulderTorsoRatio,
                frmSideViewMaxShoulderXDiffRatio = map["frmSideViewMaxShoulderXDiffRatio"] ?: d.frmSideViewMaxShoulderXDiffRatio,
                frmMinStandingHeightRatio = map["frmMinStandingHeightRatio"] ?: d.frmMinStandingHeightRatio,
                frmMaxStandingHeightRatio = map["frmMaxStandingHeightRatio"] ?: d.frmMaxStandingHeightRatio,
                frmPerspectiveRatioTolerance = map["frmPerspectiveRatioTolerance"] ?: d.frmPerspectiveRatioTolerance,
                frmMinLuminance = map["frmMinLuminance"] ?: d.frmMinLuminance,
                frmMaxLuminance = map["frmMaxLuminance"] ?: d.frmMaxLuminance,
                frmBacklightMinSubjectToBgRatio = map["frmBacklightMinSubjectToBgRatio"] ?: d.frmBacklightMinSubjectToBgRatio,
                frmBottomMarginRatio = map["frmBottomMarginRatio"] ?: d.frmBottomMarginRatio,
                frmOhpClearanceArmLengths = map["frmOhpClearanceArmLengths"] ?: d.frmOhpClearanceArmLengths,
                frmOhpMinHeadroomTorsoRatio = map["frmOhpMinHeadroomTorsoRatio"] ?: d.frmOhpMinHeadroomTorsoRatio,
                frmFrontViewMinShoulderTorsoRatio = map["frmFrontViewMinShoulderTorsoRatio"] ?: d.frmFrontViewMinShoulderTorsoRatio,
                oneEuroMinCutoff = map["oneEuroMinCutoff"] ?: d.oneEuroMinCutoff,
                oneEuroBeta = map["oneEuroBeta"] ?: d.oneEuroBeta,
                angleSmoothingAlpha = map["angleSmoothingAlpha"] ?: d.angleSmoothingAlpha,
                maxHoldLowVisFrames = map["maxHoldLowVisFrames"] ?: d.maxHoldLowVisFrames,
                nearSideWindowSec = map["nearSideWindowSec"] ?: d.nearSideWindowSec,
                farSideBlendVisibility = map["farSideBlendVisibility"] ?: d.farSideBlendVisibility,
                minLandmarkVisibility = map["minLandmarkVisibility"] ?: d.minLandmarkVisibility,
                midfootFallbackFootLengthRatio = map["midfootFallbackFootLengthRatio"] ?: d.midfootFallbackFootLengthRatio,
                leadInSquatBenchSec = map["leadInSquatBenchSec"] ?: d.leadInSquatBenchSec,
                leadInDeadliftPressSec = map["leadInDeadliftPressSec"] ?: d.leadInDeadliftPressSec,
                leadOutSec = map["leadOutSec"] ?: d.leadOutSec,
                snippetPaddingSec = map["snippetPaddingSec"] ?: d.snippetPaddingSec,
                autoArmStaticVelocityCmPerS = map["autoArmStaticVelocityCmPerS"] ?: d.autoArmStaticVelocityCmPerS,
                autoArmHoldSec = map["autoArmHoldSec"] ?: d.autoArmHoldSec,
                manualStartCountdownSec = map["manualStartCountdownSec"] ?: d.manualStartCountdownSec,
                minPhaseDurationMs = map["minPhaseDurationMs"] ?: d.minPhaseDurationMs,
                minRomFraction = map["minRomFraction"] ?: d.minRomFraction,
                autoEndIdleSec = map["autoEndIdleSec"] ?: d.autoEndIdleSec,
                hardCapSetDurationSec = map["hardCapSetDurationSec"] ?: d.hardCapSetDurationSec,
                pauseMaxVelocityCmPerS = map["pauseMaxVelocityCmPerS"] ?: d.pauseMaxVelocityCmPerS,
                pauseMinDurationSec = map["pauseMinDurationSec"] ?: d.pauseMinDurationSec,
                dl1BarMidfootMaxOffsetCm = map["dl1BarMidfootMaxOffsetCm"] ?: d.dl1BarMidfootMaxOffsetCm,
                dl2ShoulderAheadMaxCm = map["dl2ShoulderAheadMaxCm"] ?: d.dl2ShoulderAheadMaxCm,
                dl3ShoulderBehindMinCm = map["dl3ShoulderBehindMinCm"] ?: d.dl3ShoulderBehindMinCm,
                dl4BackAngleMinDeg = map["dl4BackAngleMinDeg"] ?: d.dl4BackAngleMinDeg,
                dl4BaselineDeltaDeg = map["dl4BaselineDeltaDeg"] ?: d.dl4BaselineDeltaDeg,
                dl5BackAngleMaxDeg = map["dl5BackAngleMaxDeg"] ?: d.dl5BackAngleMaxDeg,
                dl5BaselineDeltaDeg = map["dl5BaselineDeltaDeg"] ?: d.dl5BaselineDeltaDeg,
                dl6MinElbowAngleDeg = map["dl6MinElbowAngleDeg"] ?: d.dl6MinElbowAngleDeg,
                dl7MaxHipShoulderRiseRatio = map["dl7MaxHipShoulderRiseRatio"] ?: d.dl7MaxHipShoulderRiseRatio,
                dl7MaxBackAngleDropDeg = map["dl7MaxBackAngleDropDeg"] ?: d.dl7MaxBackAngleDropDeg,
                dl8MaxBarForwardDriftCm = map["dl8MaxBarForwardDriftCm"] ?: d.dl8MaxBarForwardDriftCm,
                dl9MinLockoutAngleDeg = map["dl9MinLockoutAngleDeg"] ?: d.dl9MinLockoutAngleDeg,
                dl9MinLockoutHoldMs = map["dl9MinLockoutHoldMs"] ?: d.dl9MinLockoutHoldMs,
                dl10MaxHyperextensionDeg = map["dl10MaxHyperextensionDeg"] ?: d.dl10MaxHyperextensionDeg,
                dl11MaxEarlyKneeBendDeg = map["dl11MaxEarlyKneeBendDeg"] ?: d.dl11MaxEarlyKneeBendDeg,
                dl13VelocityLossWarnFraction = map["dl13VelocityLossWarnFraction"] ?: d.dl13VelocityLossWarnFraction,
                sq1DepthBelowKneeCm = map["sq1DepthBelowKneeCm"] ?: d.sq1DepthBelowKneeCm,
                sq2MaxHipShoulderRiseRatio = map["sq2MaxHipShoulderRiseRatio"] ?: d.sq2MaxHipShoulderRiseRatio,
                sq2MaxTrunkInclinationIncreaseDeg = map["sq2MaxTrunkInclinationIncreaseDeg"] ?: d.sq2MaxTrunkInclinationIncreaseDeg,
                sq3MaxBarForwardDriftCm = map["sq3MaxBarForwardDriftCm"] ?: d.sq3MaxBarForwardDriftCm,
                sq4MaxHeelRiseCm = map["sq4MaxHeelRiseCm"] ?: d.sq4MaxHeelRiseCm,
                sq5MinEccentricDurationSec = map["sq5MinEccentricDurationSec"] ?: d.sq5MinEccentricDurationSec,
                sq6MinLockoutAngleDeg = map["sq6MinLockoutAngleDeg"] ?: d.sq6MinLockoutAngleDeg,
                sq7BarPathDeviationFlagCm = map["sq7BarPathDeviationFlagCm"] ?: d.sq7BarPathDeviationFlagCm,
                sq8FrontKneeValgusDropRatio = map["sq8FrontKneeValgusDropRatio"] ?: d.sq8FrontKneeValgusDropRatio,
                sq10VelocityLossWarnFraction = map["sq10VelocityLossWarnFraction"] ?: d.sq10VelocityLossWarnFraction,
                sq11MaxLateralHipShiftCm = map["sq11MaxLateralHipShiftCm"] ?: d.sq11MaxLateralHipShiftCm,
                sqBaselineBackAngleDeltaDeg = map["sqBaselineBackAngleDeltaDeg"] ?: d.sqBaselineBackAngleDeltaDeg,
                sqSsbMinForwardHandOffsetCm = map["sqSsbMinForwardHandOffsetCm"] ?: d.sqSsbMinForwardHandOffsetCm,
                sqSsbYokeForwardOffsetCm = map["sqSsbYokeForwardOffsetCm"] ?: d.sqSsbYokeForwardOffsetCm,
                sqBoxMinBottomDwellSec = map["sqBoxMinBottomDwellSec"] ?: d.sqBoxMinBottomDwellSec,
                sqBoxMaxDepthStdDevCm = map["sqBoxMaxDepthStdDevCm"] ?: d.sqBoxMaxDepthStdDevCm,
                sqBoxMissedTouchMarginCm = map["sqBoxMissedTouchMarginCm"] ?: d.sqBoxMissedTouchMarginCm,
                sqBoxMinRepsForKinematicBox = map["sqBoxMinRepsForKinematicBox"] ?: d.sqBoxMinRepsForKinematicBox,
                bp1MinCaudalTouchCm = map["bp1MinCaudalTouchCm"] ?: d.bp1MinCaudalTouchCm,
                bp2MaxForearmAngleFromVerticalDeg = map["bp2MaxForearmAngleFromVerticalDeg"] ?: d.bp2MaxForearmAngleFromVerticalDeg,
                bp3MinCranialTravelCm = map["bp3MinCranialTravelCm"] ?: d.bp3MinCranialTravelCm,
                bp4MaxHipRiseCm = map["bp4MaxHipRiseCm"] ?: d.bp4MaxHipRiseCm,
                bp4HipRiseCheckEnabled = map["bp4HipRiseCheckEnabled"] ?: d.bp4HipRiseCheckEnabled,
                bp5MinTouchDwellMs = map["bp5MinTouchDwellMs"] ?: d.bp5MinTouchDwellMs,
                bp5MaxReversalAccelCmPerS2 = map["bp5MaxReversalAccelCmPerS2"] ?: d.bp5MaxReversalAccelCmPerS2,
                bp6MaxWristExtensionDeg = map["bp6MaxWristExtensionDeg"] ?: d.bp6MaxWristExtensionDeg,
                bp7MinLockoutElbowAngleDeg = map["bp7MinLockoutElbowAngleDeg"] ?: d.bp7MinLockoutElbowAngleDeg,
                bpPausedBenchMinDwellMs = map["bpPausedBenchMinDwellMs"] ?: d.bpPausedBenchMinDwellMs,
                bpInclineMinTorsoAngleDeg = map["bpInclineMinTorsoAngleDeg"] ?: d.bpInclineMinTorsoAngleDeg,
                bp8FrontBarTiltMaxCm = map["bp8FrontBarTiltMaxCm"] ?: d.bp8FrontBarTiltMaxCm,
                bp10VelocityLossWarnFraction = map["bp10VelocityLossWarnFraction"] ?: d.bp10VelocityLossWarnFraction,
                bpMinEccentricDurationSec = map["bpMinEccentricDurationSec"] ?: d.bpMinEccentricDurationSec,
                op1MaxLaybackDeg = map["op1MaxLaybackDeg"] ?: d.op1MaxLaybackDeg,
                op2MaxBarForwardMidRangeCm = map["op2MaxBarForwardMidRangeCm"] ?: d.op2MaxBarForwardMidRangeCm,
                op3MaxLockoutOffsetCm = map["op3MaxLockoutOffsetCm"] ?: d.op3MaxLockoutOffsetCm,
                op3MinLockoutElbowAngleDeg = map["op3MinLockoutElbowAngleDeg"] ?: d.op3MinLockoutElbowAngleDeg,
                op4MinElbowAheadOfWristCm = map["op4MinElbowAheadOfWristCm"] ?: d.op4MinElbowAheadOfWristCm,
                op5MaxKneeDipDeg = map["op5MaxKneeDipDeg"] ?: d.op5MaxKneeDipDeg,
                op5MinPushPressDipDeg = map["op5MinPushPressDipDeg"] ?: d.op5MinPushPressDipDeg,
                op6MaxRackForwardCm = map["op6MaxRackForwardCm"] ?: d.op6MaxRackForwardCm,
                op7VelocityLossWarnFraction = map["op7VelocityLossWarnFraction"] ?: d.op7VelocityLossWarnFraction,
                op8FrontBarTiltMaxCm = map["op8FrontBarTiltMaxCm"] ?: d.op8FrontBarTiltMaxCm,
                opBaselineLaybackDeltaDeg = map["opBaselineLaybackDeltaDeg"] ?: d.opBaselineLaybackDeltaDeg,
                opMinEccentricDurationSec = map["opMinEccentricDurationSec"] ?: d.opMinEccentricDurationSec,
                opStartMaxTorsoLeanRatio = map["opStartMaxTorsoLeanRatio"] ?: d.opStartMaxTorsoLeanRatio,
                opSizeSteadyTolerance = map["opSizeSteadyTolerance"] ?: d.opSizeSteadyTolerance,
                opSizeSteadyMinFraction = map["opSizeSteadyMinFraction"] ?: d.opSizeSteadyMinFraction,
                opSizeMinStandingFrames = map["opSizeMinStandingFrames"] ?: d.opSizeMinStandingFrames,
                opSpeedLowTravelFraction = map["opSpeedLowTravelFraction"] ?: d.opSpeedLowTravelFraction,
                opSpeedHighTravelFraction = map["opSpeedHighTravelFraction"] ?: d.opSpeedHighTravelFraction,
                opSpeedPeakWindowSec = map["opSpeedPeakWindowSec"] ?: d.opSpeedPeakWindowSec,
                opSpeedMinSamples = map["opSpeedMinSamples"] ?: d.opSpeedMinSamples,
                opSpeedMinTravelCm = map["opSpeedMinTravelCm"] ?: d.opSpeedMinTravelCm,
                opSpeedMinAscentSec = map["opSpeedMinAscentSec"] ?: d.opSpeedMinAscentSec,
                setupCueRepeatCooldownSec = map["setupCueRepeatCooldownSec"] ?: d.setupCueRepeatCooldownSec,
                cueMuteMinThumbsDown = map["cueMuteMinThumbsDown"] ?: d.cueMuteMinThumbsDown,
                cueMuteLookbackDays = map["cueMuteLookbackDays"] ?: d.cueMuteLookbackDays,
                setupPassHoldSec = map["setupPassHoldSec"] ?: d.setupPassHoldSec,
                minPoseFpsForCue = map["minPoseFpsForCue"] ?: d.minPoseFpsForCue,
                ghostAngleDiffMarginDeg = map["ghostAngleDiffMarginDeg"] ?: d.ghostAngleDiffMarginDeg,
                frmReadyGreenHoldSec = map["frmReadyGreenHoldSec"] ?: d.frmReadyGreenHoldSec,
                vbtMvtSquatMpS = map["vbtMvtSquatMpS"] ?: d.vbtMvtSquatMpS,
                vbtMvtDeadliftMpS = map["vbtMvtDeadliftMpS"] ?: d.vbtMvtDeadliftMpS,
                vbtMvtBenchMpS = map["vbtMvtBenchMpS"] ?: d.vbtMvtBenchMpS,
                vbtMvtOhpMpS = map["vbtMvtOhpMpS"] ?: d.vbtMvtOhpMpS,
                reviewOverlay = ReviewOverlayThresholds(
                    dl7EarlyBarTravelFraction = map["dl7EarlyBarTravelFraction"] ?: d.reviewOverlay.dl7EarlyBarTravelFraction,
                    dl7MaxShoulderXDiffRatio = map["dl7MaxShoulderXDiffRatio"] ?: d.reviewOverlay.dl7MaxShoulderXDiffRatio,
                    dl9MinMeasuredLockoutFraction = map["dl9MinMeasuredLockoutFraction"] ?: d.reviewOverlay.dl9MinMeasuredLockoutFraction,
                    ovlIssuePauseSec = map["ovlIssuePauseSec"] ?: d.reviewOverlay.ovlIssuePauseSec,
                    ovlIssueSlowMoSpeed = map["ovlIssueSlowMoSpeed"] ?: d.reviewOverlay.ovlIssueSlowMoSpeed,
                    ovlAnnotationMomentWindowSec = map["ovlAnnotationMomentWindowSec"] ?: d.reviewOverlay.ovlAnnotationMomentWindowSec,
                    ovlFilmingCueMinHiddenSec = map["ovlFilmingCueMinHiddenSec"] ?: d.reviewOverlay.ovlFilmingCueMinHiddenSec,
                    ovlFilmingCueBoxPaddingFraction = map["ovlFilmingCueBoxPaddingFraction"] ?: d.reviewOverlay.ovlFilmingCueBoxPaddingFraction,
                    ovlFilmingCueMaxDriftToBoxSize = map["ovlFilmingCueMaxDriftToBoxSize"] ?: d.reviewOverlay.ovlFilmingCueMaxDriftToBoxSize,
                    ovlFilmingCueBenchMaxSeenFraction = map["ovlFilmingCueBenchMaxSeenFraction"] ?: d.reviewOverlay.ovlFilmingCueBenchMaxSeenFraction,
                    frmTrackingCheckWindowSec = map["frmTrackingCheckWindowSec"] ?: d.reviewOverlay.frmTrackingCheckWindowSec,
                    frmTrackingCheckMinSeenFraction = map["frmTrackingCheckMinSeenFraction"] ?: d.reviewOverlay.frmTrackingCheckMinSeenFraction,
                    frmTrackingCheckMinVisibility = map["frmTrackingCheckMinVisibility"] ?: d.reviewOverlay.frmTrackingCheckMinVisibility,
                    frmTrackingCheckMinFrames = map["frmTrackingCheckMinFrames"] ?: d.reviewOverlay.frmTrackingCheckMinFrames,
                    frmCloudCameraCheckEnabled = map["frmCloudCameraCheckEnabled"] ?: d.reviewOverlay.frmCloudCameraCheckEnabled,
                    frmCameraCheckTimeoutSec = map["frmCameraCheckTimeoutSec"] ?: d.reviewOverlay.frmCameraCheckTimeoutSec,
                    frmCameraCheckMaxEdgePx = map["frmCameraCheckMaxEdgePx"] ?: d.reviewOverlay.frmCameraCheckMaxEdgePx,
                    frmFirstRepMaxLostFraction = map["frmFirstRepMaxLostFraction"] ?: d.reviewOverlay.frmFirstRepMaxLostFraction,
                    frmStartNotFoundNoticeSec = map["frmStartNotFoundNoticeSec"] ?: d.reviewOverlay.frmStartNotFoundNoticeSec,
                    frmNoticeGapAfterSpeechSec = map["frmNoticeGapAfterSpeechSec"] ?: d.reviewOverlay.frmNoticeGapAfterSpeechSec,
                    frmFormCueGateSettleSec = map["frmFormCueGateSettleSec"] ?: d.reviewOverlay.frmFormCueGateSettleSec,
                    frmFormCueGateReopenSec = map["frmFormCueGateReopenSec"] ?: d.reviewOverlay.frmFormCueGateReopenSec,
                    frmShortNoticeWindowMin = map["frmShortNoticeWindowMin"] ?: d.reviewOverlay.frmShortNoticeWindowMin,
                    liveCueMinRepPoseSeenFraction = map["liveCueMinRepPoseSeenFraction"] ?: d.reviewOverlay.liveCueMinRepPoseSeenFraction,
                    frmBenchStraightOnMinShoulderTorsoRatio = map["frmBenchStraightOnMinShoulderTorsoRatio"] ?: d.reviewOverlay.frmBenchStraightOnMinShoulderTorsoRatio,
                    frmBenchStraightOnMaxTorsoXRatio = map["frmBenchStraightOnMaxTorsoXRatio"] ?: d.reviewOverlay.frmBenchStraightOnMaxTorsoXRatio,
                    gemAiRepCountMaxPlausibleReps = map["gemAiRepCountMaxPlausibleReps"] ?: d.reviewOverlay.gemAiRepCountMaxPlausibleReps,
                    gemAiMinRepsOutsidePhoneSpan = map["gemAiMinRepsOutsidePhoneSpan"]
                        ?: d.reviewOverlay.gemAiMinRepsOutsidePhoneSpan,
                    gemAiKeepRepsItTimed = map["gemAiKeepRepsItTimed"] ?: d.reviewOverlay.gemAiKeepRepsItTimed,
                    frgGoodMinSeenFraction = map["frgGoodMinSeenFraction"] ?: d.reviewOverlay.frgGoodMinSeenFraction,
                    frgPoorBelowSeenFraction = map["frgPoorBelowSeenFraction"] ?: d.reviewOverlay.frgPoorBelowSeenFraction,
                    frgBenchMinLifterHeightFraction = map["frgBenchMinLifterHeightFraction"]
                        ?: d.reviewOverlay.frgBenchMinLifterHeightFraction,
                    frgLyingMaxTorsoRiseFraction = map["frgLyingMaxTorsoRiseFraction"]
                        ?: d.reviewOverlay.frgLyingMaxTorsoRiseFraction,
                    frgLastSetMaxAgeMin = map["frgLastSetMaxAgeMin"] ?: d.reviewOverlay.frgLastSetMaxAgeMin,
                    sq1PhoneDepthEnabled = map["sq1PhoneDepthEnabled"] ?: d.reviewOverlay.sq1PhoneDepthEnabled,
                    sq4PhoneHeelsEnabled = map["sq4PhoneHeelsEnabled"] ?: d.reviewOverlay.sq4PhoneHeelsEnabled,
                    sq6PhoneLockoutEnabled = map["sq6PhoneLockoutEnabled"] ?: d.reviewOverlay.sq6PhoneLockoutEnabled,
                    sq11PhoneHipShiftEnabled = map["sq11PhoneHipShiftEnabled"] ?: d.reviewOverlay.sq11PhoneHipShiftEnabled,
                    sq3MaxFarFootDisagreementCm = map["sq3MaxFarFootDisagreementCm"] ?: d.reviewOverlay.sq3MaxFarFootDisagreementCm,
                    sqSagittalMaxHeelXDiffCm = map["sqSagittalMaxHeelXDiffCm"] ?: d.reviewOverlay.sqSagittalMaxHeelXDiffCm,
                    sq3MaxNearFootDriftCm = map["sq3MaxNearFootDriftCm"] ?: d.reviewOverlay.sq3MaxNearFootDriftCm,
                    pltEnabled = map["pltEnabled"] ?: d.reviewOverlay.pltEnabled,
                    pltStandardPlateDiameterCm = map["pltStandardPlateDiameterCm"] ?: d.reviewOverlay.pltStandardPlateDiameterCm,
                    pltMinTrackConfidence = map["pltMinTrackConfidence"] ?: d.reviewOverlay.pltMinTrackConfidence,
                    pltMinLockedRepFraction = map["pltMinLockedRepFraction"] ?: d.reviewOverlay.pltMinLockedRepFraction,
                    pltTrackTargetWidthPx = map["pltTrackTargetWidthPx"] ?: d.reviewOverlay.pltTrackTargetWidthPx,
                    pltSmallPlateTargetWidthPx = map["pltSmallPlateTargetWidthPx"] ?: d.reviewOverlay.pltSmallPlateTargetWidthPx,
                    pltWaveHysteresisCm = map["pltWaveHysteresisCm"] ?: d.reviewOverlay.pltWaveHysteresisCm,
                    pltWaveMinRepRomCm = map["pltWaveMinRepRomCm"] ?: d.reviewOverlay.pltWaveMinRepRomCm,
                    pltWaveMinRomFractionOfP75 = map["pltWaveMinRomFractionOfP75"] ?: d.reviewOverlay.pltWaveMinRomFractionOfP75,
                    pltWaveMinRepDurationMs = map["pltWaveMinRepDurationMs"] ?: d.reviewOverlay.pltWaveMinRepDurationMs,
                    pltWaveMaxRepDurationMs = map["pltWaveMaxRepDurationMs"] ?: d.reviewOverlay.pltWaveMaxRepDurationMs,
                    pltWavePlateauMinRomFraction = map["pltWavePlateauMinRomFraction"] ?: d.reviewOverlay.pltWavePlateauMinRomFraction,
                    pltWavePlateauMaxVelCmPerS = map["pltWavePlateauMaxVelCmPerS"] ?: d.reviewOverlay.pltWavePlateauMaxVelCmPerS,
                    pltWavePlateauHoldSec = map["pltWavePlateauHoldSec"] ?: d.reviewOverlay.pltWavePlateauHoldSec,
                    pltOfflineMinScore = map["pltOfflineMinScore"] ?: d.reviewOverlay.pltOfflineMinScore,
                    pltOfflineMinMotionEnergy = map["pltOfflineMinMotionEnergy"] ?: d.reviewOverlay.pltOfflineMinMotionEnergy,
                    pltOfflineEarlyExitScore = map["pltOfflineEarlyExitScore"] ?: d.reviewOverlay.pltOfflineEarlyExitScore,
                    pltOfflineEarlyExitMotion = map["pltOfflineEarlyExitMotion"] ?: d.reviewOverlay.pltOfflineEarlyExitMotion,
                    pltOfflineDefaultPlateDiameterCm = map["pltOfflineDefaultPlateDiameterCm"] ?: d.reviewOverlay.pltOfflineDefaultPlateDiameterCm,
                    pltOfflineSmallPlateBelowCm = map["pltOfflineSmallPlateBelowCm"] ?: d.reviewOverlay.pltOfflineSmallPlateBelowCm,
                    pltFaceDiameterCm = map["pltFaceDiameterCm"] ?: d.reviewOverlay.pltFaceDiameterCm,
                    pltOfflineMaxBoxWidthFrac = map["pltOfflineMaxBoxWidthFrac"] ?: d.reviewOverlay.pltOfflineMaxBoxWidthFrac,
                    pltOfflineFaceRescueMinScore = map["pltOfflineFaceRescueMinScore"] ?: d.reviewOverlay.pltOfflineFaceRescueMinScore,
                    pltOfflineFaceRescueMinMotion = map["pltOfflineFaceRescueMinMotion"] ?: d.reviewOverlay.pltOfflineFaceRescueMinMotion,
                    pltOfflineFaceEllipseEnabled = map["pltOfflineFaceEllipseEnabled"] ?: d.reviewOverlay.pltOfflineFaceEllipseEnabled,
                    pltOfflineKensui25DiameterCm = map["pltOfflineKensui25DiameterCm"] ?: d.reviewOverlay.pltOfflineKensui25DiameterCm,
                    pltFaceMinPixels = map["pltFaceMinPixels"] ?: d.reviewOverlay.pltFaceMinPixels,
                    pltFaceMinChroma = map["pltFaceMinChroma"] ?: d.reviewOverlay.pltFaceMinChroma,
                    pltFaceMinGreenRatio = map["pltFaceMinGreenRatio"] ?: d.reviewOverlay.pltFaceMinGreenRatio,
                    pltFaceMinCoverage = map["pltFaceMinCoverage"] ?: d.reviewOverlay.pltFaceMinCoverage,
                    pltFaceMinPrintFraction = map["pltFaceMinPrintFraction"] ?: d.reviewOverlay.pltFaceMinPrintFraction,
                    pltFaceMinPrintContrast = map["pltFaceMinPrintContrast"] ?: d.reviewOverlay.pltFaceMinPrintContrast,
                    pltFaceMinMotionRatio = map["pltFaceMinMotionRatio"] ?: d.reviewOverlay.pltFaceMinMotionRatio,
                    pltOfflineMinPlateCm = map["pltOfflineMinPlateCm"] ?: d.reviewOverlay.pltOfflineMinPlateCm,
                    pltOfflineMaxPlateHeightCm = map["pltOfflineMaxPlateHeightCm"] ?: d.reviewOverlay.pltOfflineMaxPlateHeightCm,
                    pltOfflineLifterJointMinVisibility = map["pltOfflineLifterJointMinVisibility"]
                        ?: d.reviewOverlay.pltOfflineLifterJointMinVisibility,
                    pltOfflineLifterPoseMaxGapMs = map["pltOfflineLifterPoseMaxGapMs"] ?: d.reviewOverlay.pltOfflineLifterPoseMaxGapMs,
                    pltOfflineRetryStepMs = map["pltOfflineRetryStepMs"] ?: d.reviewOverlay.pltOfflineRetryStepMs,
                    pltOfflineMaxExtraFrames = map["pltOfflineMaxExtraFrames"] ?: d.reviewOverlay.pltOfflineMaxExtraFrames,
                    pltTravelCheckMinOtherSets = map["pltTravelCheckMinOtherSets"] ?: d.reviewOverlay.pltTravelCheckMinOtherSets,
                    pltTravelCheckMaxDeviationPct = map["pltTravelCheckMaxDeviationPct"]
                        ?: d.reviewOverlay.pltTravelCheckMaxDeviationPct,
                    pltCountNeedsSecondCounter = map["pltCountNeedsSecondCounter"] ?: d.reviewOverlay.pltCountNeedsSecondCounter,
                    pltTrackBeforeDebrief = map["pltTrackBeforeDebrief"] ?: d.reviewOverlay.pltTrackBeforeDebrief,
                    pltReadDeclaredVideoColours = map["pltReadDeclaredVideoColours"]
                        ?: d.reviewOverlay.pltReadDeclaredVideoColours,
                    pltEdgeClipMarginPx = map["pltEdgeClipMarginPx"] ?: d.reviewOverlay.pltEdgeClipMarginPx,
                    pltEdgeClipMinFrames = map["pltEdgeClipMinFrames"] ?: d.reviewOverlay.pltEdgeClipMinFrames,
                    pltCloudVisualSizingEnabled = map["pltCloudVisualSizingEnabled"]
                        ?: d.reviewOverlay.pltCloudVisualSizingEnabled,
                    gemFilesApiMinFileMb = map["gemFilesApiMinFileMb"] ?: d.reviewOverlay.gemFilesApiMinFileMb,
                    gemMaxPhaseStills = map["gemMaxPhaseStills"] ?: d.reviewOverlay.gemMaxPhaseStills,
                    gemCalibratedHybridPromptEnabled = map["gemCalibratedHybridPromptEnabled"]
                        ?: d.reviewOverlay.gemCalibratedHybridPromptEnabled,
                    gemPreviousSetMaxGapMin = map["gemPreviousSetMaxGapMin"] ?: d.reviewOverlay.gemPreviousSetMaxGapMin,
                    camMaxVideoStartOffsetMs = map["camMaxVideoStartOffsetMs"] ?: d.reviewOverlay.camMaxVideoStartOffsetMs,
                ),
                segRefinement = SegmentationRefinementThresholds(
                    segRackOutMaxRomFraction = map["segRackOutMaxRomFraction"] ?: d.segRefinement.segRackOutMaxRomFraction,
                    segRackOutMaxEccentricFraction = map["segRackOutMaxEccentricFraction"] ?: d.segRefinement.segRackOutMaxEccentricFraction,
                    segRackOutMinPriorReps = map["segRackOutMinPriorReps"] ?: d.segRefinement.segRackOutMinPriorReps,
                    segCountOnlyMinReps = map["segCountOnlyMinReps"] ?: d.segRefinement.segCountOnlyMinReps,
                    segCountOnlyReachPercentile = map["segCountOnlyReachPercentile"] ?: d.segRefinement.segCountOnlyReachPercentile,
                    segCountOnlyArmsUpFraction = map["segCountOnlyArmsUpFraction"] ?: d.segRefinement.segCountOnlyArmsUpFraction,
                    segCountOnlyArmsDownFraction = map["segCountOnlyArmsDownFraction"] ?: d.segRefinement.segCountOnlyArmsDownFraction,
                    segCountOnlyMinArmsDownFrames = map["segCountOnlyMinArmsDownFrames"] ?: d.segRefinement.segCountOnlyMinArmsDownFrames,
                    segCountOnlyRhythmToleranceFraction = map["segCountOnlyRhythmToleranceFraction"] ?: d.segRefinement.segCountOnlyRhythmToleranceFraction,
                    segCountOnlyMinRepSec = map["segCountOnlyMinRepSec"] ?: d.segRefinement.segCountOnlyMinRepSec,
                    segCountOnlyMaxRepSec = map["segCountOnlyMaxRepSec"] ?: d.segRefinement.segCountOnlyMaxRepSec,
                    segCountOnlyMaxRestSec = map["segCountOnlyMaxRestSec"] ?: d.segRefinement.segCountOnlyMaxRestSec,
                    segCountOnlyMaxLyingBackAngleDeg = map["segCountOnlyMaxLyingBackAngleDeg"] ?: d.segRefinement.segCountOnlyMaxLyingBackAngleDeg,
                    segGlitchMaxDeviationToTorso = map["segGlitchMaxDeviationToTorso"] ?: d.segRefinement.segGlitchMaxDeviationToTorso,
                    segGlitchNeighborFrames = map["segGlitchNeighborFrames"] ?: d.segRefinement.segGlitchNeighborFrames,
                    segGlitchWindowSec = map["segGlitchWindowSec"] ?: d.segRefinement.segGlitchWindowSec,
                    segGlitchMaxTorsoInvertSin = map["segGlitchMaxTorsoInvertSin"] ?: d.segRefinement.segGlitchMaxTorsoInvertSin,
                    segMaxPoseJumpToFrameWidth = map["segMaxPoseJumpToFrameWidth"] ?: d.segRefinement.segMaxPoseJumpToFrameWidth,
                    segPoseReacquireHoldFrames = map["segPoseReacquireHoldFrames"] ?: d.segRefinement.segPoseReacquireHoldFrames,
                    segWalkOffIdleSec = map["segWalkOffIdleSec"] ?: d.segRefinement.segWalkOffIdleSec,
                    segWalkOffDropoutFrames = map["segWalkOffDropoutFrames"] ?: d.segRefinement.segWalkOffDropoutFrames,
                    segFailedRepMinDropFraction = map["segFailedRepMinDropFraction"] ?: d.segRefinement.segFailedRepMinDropFraction,
                    segMissedRepMinTravelFraction = map["segMissedRepMinTravelFraction"]
                        ?: d.segRefinement.segMissedRepMinTravelFraction,
                    segMissedRepMinRiseFraction = map["segMissedRepMinRiseFraction"]
                        ?: d.segRefinement.segMissedRepMinRiseFraction,
                    segMissedPullMinElbowDeg = map["segMissedPullMinElbowDeg"]
                        ?: d.segRefinement.segMissedPullMinElbowDeg,
                    segTopReversalMinTopSec = map["segTopReversalMinTopSec"] ?: d.segRefinement.segTopReversalMinTopSec,
                    segTopReversalMinTopFrames = map["segTopReversalMinTopFrames"] ?: d.segRefinement.segTopReversalMinTopFrames,
                    segSquatRomLookbackMs = map["segSquatRomLookbackMs"] ?: d.segRefinement.segSquatRomLookbackMs,
                    segSquatRomMinLeadFrames = map["segSquatRomMinLeadFrames"] ?: d.segRefinement.segSquatRomMinLeadFrames,
                    segSquatRomMaxGapMs = map["segSquatRomMaxGapMs"] ?: d.segRefinement.segSquatRomMaxGapMs,
                    segSquatRomMaxSpeedCmPerS = map["segSquatRomMaxSpeedCmPerS"] ?: d.segRefinement.segSquatRomMaxSpeedCmPerS,
                    segSpeedSettleAfterLossSec = map["segSpeedSettleAfterLossSec"] ?: d.segRefinement.segSpeedSettleAfterLossSec,
                    segPoorTrackingLostFraction = map["segPoorTrackingLostFraction"] ?: d.segRefinement.segPoorTrackingLostFraction,
                    segPoorTrackingMaxGapSec = map["segPoorTrackingMaxGapSec"] ?: d.segRefinement.segPoorTrackingMaxGapSec,
                    segLockoutUprightBackAngleDeg = map["segLockoutUprightBackAngleDeg"] ?: d.segRefinement.segLockoutUprightBackAngleDeg,
                    segTrailingPullMaxSpeedFraction = map["segTrailingPullMaxSpeedFraction"] ?: d.segRefinement.segTrailingPullMaxSpeedFraction,
                    segTrailingPullHoldSec = map["segTrailingPullHoldSec"] ?: d.segRefinement.segTrailingPullHoldSec,
                    segDeadStopMaxVelocityCmPerS = map["segDeadStopMaxVelocityCmPerS"] ?: d.segRefinement.segDeadStopMaxVelocityCmPerS,
                    segTopStartMinBackAngleDeg = map["segTopStartMinBackAngleDeg"] ?: d.segRefinement.segTopStartMinBackAngleDeg,
                    segTopStartMinJointAngleDeg = map["segTopStartMinJointAngleDeg"] ?: d.segRefinement.segTopStartMinJointAngleDeg,
                    segTopLockoutMinJointAngleDeg = map["segTopLockoutMinJointAngleDeg"] ?: d.segRefinement.segTopLockoutMinJointAngleDeg,
                    segTopHandBelowHipMaxCm = map["segTopHandBelowHipMaxCm"] ?: d.segRefinement.segTopHandBelowHipMaxCm,
                    segTopHandAboveHipMaxCm = map["segTopHandAboveHipMaxCm"] ?: d.segRefinement.segTopHandAboveHipMaxCm,
                    segTopStartFrames = map["segTopStartFrames"] ?: d.segRefinement.segTopStartFrames,
                    segTopDepartDropCm = map["segTopDepartDropCm"] ?: d.segRefinement.segTopDepartDropCm,
                    segTopDepartWindowSec = map["segTopDepartWindowSec"] ?: d.segRefinement.segTopDepartWindowSec,
                    segTopMinDescentCm = map["segTopMinDescentCm"] ?: d.segRefinement.segTopMinDescentCm,
                    segTopMinRepSec = map["segTopMinRepSec"] ?: d.segRefinement.segTopMinRepSec,
                    segTopNearBottomBandCm = map["segTopNearBottomBandCm"] ?: d.segRefinement.segTopNearBottomBandCm,
                    segTopFloorRestSec = map["segTopFloorRestSec"] ?: d.segRefinement.segTopFloorRestSec,
                    segTopPutDownDeeperCm = map["segTopPutDownDeeperCm"] ?: d.segRefinement.segTopPutDownDeeperCm,
                    segOfflineDeadliftFromTopEnabled = map["segOfflineDeadliftFromTopEnabled"] ?: d.segRefinement.segOfflineDeadliftFromTopEnabled,
                    segSquatWalkAwayHoldSec = map["segSquatWalkAwayHoldSec"] ?: d.segRefinement.segSquatWalkAwayHoldSec,
                    segSquatWalkAwayCm = map["segSquatWalkAwayCm"] ?: d.segRefinement.segSquatWalkAwayCm,
                    segPressElbowSplitRatio = map["segPressElbowSplitRatio"] ?: d.segRefinement.segPressElbowSplitRatio,
                    segPressShoulderSplitRatio = map["segPressShoulderSplitRatio"] ?: d.segRefinement.segPressShoulderSplitRatio,
                    segRdlLabelMinReps = map["segRdlLabelMinReps"] ?: d.segRefinement.segRdlLabelMinReps,
                    segBenchMaxPlausibleRomCm = map["segBenchMaxPlausibleRomCm"] ?: d.segRefinement.segBenchMaxPlausibleRomCm,
                    segGlitchMinReferenceHeightRatio = map["segGlitchMinReferenceHeightRatio"] ?: d.segRefinement.segGlitchMinReferenceHeightRatio,
                    segBarProxyMaxWristYDiffRatio = map["segBarProxyMaxWristYDiffRatio"] ?: d.segRefinement.segBarProxyMaxWristYDiffRatio,
                    segBenchMinDescentCm = map["segBenchMinDescentCm"] ?: d.segRefinement.segBenchMinDescentCm,
                    segBenchMaxRepDropoutSec = map["segBenchMaxRepDropoutSec"] ?: d.segRefinement.segBenchMaxRepDropoutSec,
                    bpCloseGripMaxWristToShoulderRatio = map["bpCloseGripMaxWristToShoulderRatio"] ?: d.segRefinement.bpCloseGripMaxWristToShoulderRatio,
                    bpInclineMinShoulderElevationCm = map["bpInclineMinShoulderElevationCm"] ?: d.segRefinement.bpInclineMinShoulderElevationCm,
                    poseMinDetectionConfidence = map["poseMinDetectionConfidence"] ?: d.segRefinement.poseMinDetectionConfidence,
                    poseMinPresenceConfidence = map["poseMinPresenceConfidence"] ?: d.segRefinement.poseMinPresenceConfidence,
                    poseMinTrackingConfidence = map["poseMinTrackingConfidence"] ?: d.segRefinement.poseMinTrackingConfidence,
                    segTrailingSetupGapSec = map["segTrailingSetupGapSec"] ?: d.segRefinement.segTrailingSetupGapSec,
                    segMissedRepTailSec = map["segMissedRepTailSec"] ?: d.segRefinement.segMissedRepTailSec,
                    segTrimIslandGapSec = map["segTrimIslandGapSec"] ?: d.segRefinement.segTrimIslandGapSec,
                    segTrimMinIslandSec = map["segTrimMinIslandSec"] ?: d.segRefinement.segTrimMinIslandSec,
                    sqSsbMinPoseCoverage = map["sqSsbMinPoseCoverage"] ?: d.segRefinement.sqSsbMinPoseCoverage,
                    sqSsbMinNearWristVisibleFraction = map["sqSsbMinNearWristVisibleFraction"]
                        ?: d.segRefinement.sqSsbMinNearWristVisibleFraction,
                    sqSsbMinElbowForwardOffsetCm = map["sqSsbMinElbowForwardOffsetCm"]
                        ?: d.segRefinement.sqSsbMinElbowForwardOffsetCm,
                    sqPhoneVariantAutoDetectEnabled = map["sqPhoneVariantAutoDetectEnabled"]
                        ?: d.segRefinement.sqPhoneVariantAutoDetectEnabled,
                    sqAiVariantConfirmSets = map["sqAiVariantConfirmSets"]
                        ?: d.segRefinement.sqAiVariantConfirmSets,
                    sqAiVariantSameWorkoutMaxGapMin = map["sqAiVariantSameWorkoutMaxGapMin"]
                        ?: d.segRefinement.sqAiVariantSameWorkoutMaxGapMin,
                ),
                vbtEffort = VbtEffortThresholds(
                    vbtLowFatigueSlowdownPct = map["vbtLowFatigueSlowdownPct"] ?: d.vbtEffort.vbtLowFatigueSlowdownPct,
                    vbtVeryHighFatigueSlowdownPct = map["vbtVeryHighFatigueSlowdownPct"] ?: d.vbtEffort.vbtVeryHighFatigueSlowdownPct,
                    vbtMoreInTankMinReserveMpS = map["vbtMoreInTankMinReserveMpS"] ?: d.vbtEffort.vbtMoreInTankMinReserveMpS,
                    vbtAddWeightMinKg = map["vbtAddWeightMinKg"] ?: d.vbtEffort.vbtAddWeightMinKg,
                    vbtAddWeightMaxKg = map["vbtAddWeightMaxKg"] ?: d.vbtEffort.vbtAddWeightMaxKg,
                    vbtRpeModelMinSets = map["vbtRpeModelMinSets"] ?: d.vbtEffort.vbtRpeModelMinSets,
                    vbtRpeModelMinSpanRpe = map["vbtRpeModelMinSpanRpe"] ?: d.vbtEffort.vbtRpeModelMinSpanRpe,
                    vbtRpeModelMinRSquared = map["vbtRpeModelMinRSquared"] ?: d.vbtEffort.vbtRpeModelMinRSquared,
                    vbtRpeModelMaxResidualRpe = map["vbtRpeModelMaxResidualRpe"] ?: d.vbtEffort.vbtRpeModelMaxResidualRpe,
                    vbtRpeModelMinLoggedRpe = map["vbtRpeModelMinLoggedRpe"] ?: d.vbtEffort.vbtRpeModelMinLoggedRpe,
                    vbtRpeModelExtrapolationMarginMpS = map["vbtRpeModelExtrapolationMarginMpS"] ?: d.vbtEffort.vbtRpeModelExtrapolationMarginMpS,
                    vbtE1rmMinLoggedRpe = map["vbtE1rmMinLoggedRpe"] ?: d.vbtEffort.vbtE1rmMinLoggedRpe,
                    vbtE1rmMaxRepsToFailure = map["vbtE1rmMaxRepsToFailure"] ?: d.vbtEffort.vbtE1rmMaxRepsToFailure,
                    vbtE1rmRpeUncertaintyRpe = map["vbtE1rmRpeUncertaintyRpe"] ?: d.vbtEffort.vbtE1rmRpeUncertaintyRpe,
                    vbtE1rmModelErrorPct = map["vbtE1rmModelErrorPct"] ?: d.vbtEffort.vbtE1rmModelErrorPct,
                    vbtE1rmMaxRangeHalfWidthPct = map["vbtE1rmMaxRangeHalfWidthPct"] ?: d.vbtEffort.vbtE1rmMaxRangeHalfWidthPct,
                    vbtE1rmLvMinSets = map["vbtE1rmLvMinSets"] ?: d.vbtEffort.vbtE1rmLvMinSets,
                    vbtE1rmLvMinLoadSpreadPct = map["vbtE1rmLvMinLoadSpreadPct"] ?: d.vbtEffort.vbtE1rmLvMinLoadSpreadPct,
                    vbtE1rmLvMinRSquared = map["vbtE1rmLvMinRSquared"] ?: d.vbtEffort.vbtE1rmLvMinRSquared,
                    vbtE1rmLvMinTopSetPct = map["vbtE1rmLvMinTopSetPct"] ?: d.vbtEffort.vbtE1rmLvMinTopSetPct,
                    vbtE1rmLvMvtUncertaintyMpS = map["vbtE1rmLvMvtUncertaintyMpS"] ?: d.vbtEffort.vbtE1rmLvMvtUncertaintyMpS,
                    vbtE1rmLvVelocityErrorMpS = map["vbtE1rmLvVelocityErrorMpS"] ?: d.vbtEffort.vbtE1rmLvVelocityErrorMpS,
                    vbtLoadBucketStepKg = map["vbtLoadBucketStepKg"] ?: d.vbtEffort.vbtLoadBucketStepKg,
                    vbtMaxUnbucketedChartPoints = map["vbtMaxUnbucketedChartPoints"] ?: d.vbtEffort.vbtMaxUnbucketedChartPoints,
                    vbtRpePromptFreshWindowSec = map["vbtRpePromptFreshWindowSec"] ?: d.vbtEffort.vbtRpePromptFreshWindowSec,
                ),
                gem13MaxDeliveryLatencySec = map["gem13MaxDeliveryLatencySec"] ?: d.gem13MaxDeliveryLatencySec,
                gem14MinPauseDurationSec = map["gem14MinPauseDurationSec"] ?: d.gem14MinPauseDurationSec,
                nfr5MinFreeStorageGb = map["nfr5MinFreeStorageGb"] ?: d.nfr5MinFreeStorageGb
            )
        }

        val DESCRIPTORS: List<ThresholdDescriptor> by lazy {
            DEFAULTS.toMap().map { (key, defaultVal) ->
                val section = when {
                    // First, so lift/plate keys are never claimed by a broader rule below (e.g. one containing "Vis").
                    key.startsWith("plt") -> "Plate Tracking"
                    key.startsWith("sq") -> "Back Squat"
                    key.startsWith("frm") -> "Framing"
                    key.startsWith("pose") || key.startsWith("oneEuro") || key.startsWith("angle") || key.contains("Vis") || key.startsWith("nearSide") || key.startsWith("farSide") || key.startsWith("midfoot") -> "Pose"
                    key.startsWith("lead") || key.startsWith("snippet") || key.startsWith("cam") -> "Recording"
                    key.startsWith("auto") || key.startsWith("manual") || key.startsWith("min") || key.startsWith("hardCap") || key.startsWith("pause") || key.startsWith("seg") -> "Segmentation"
                    key.startsWith("dl") -> "Deadlift"
                    key.startsWith("bp") -> "Bench Press"
                    key.startsWith("op") -> "Overhead Press"
                    key.startsWith("vbt") -> "VBT & Trends"
                    key.startsWith("ovl") -> "Overlays"
                    key.startsWith("gem") || key.startsWith("nfr") -> "Gemini & Storage"
                    else -> "Cue Engine"
                }
                val unit = when {
                    key.endsWith("Pixels") || key.endsWith("Px") -> "px"
                    key == "pltFaceMinChroma" -> "RGB"
                    key.endsWith("Pct") -> "%"
                    key.endsWith("Kg") -> "kg"
                    key.endsWith("Rpe") -> "RPE"
                    key.endsWith("Sets") -> "sets"
                    key.endsWith("Points") -> "pts"
                    key.endsWith("RepsToFailure") || key.endsWith("Reps") -> "reps"
                    key.endsWith("Cm") -> "cm"
                    key.endsWith("Deg") -> "deg"
                    key.endsWith("Sec") -> "s"
                    key.endsWith("Ms") -> "ms"
                    key.endsWith("Min") -> "min"
                    key.endsWith("MpS") -> "m/s"
                    key.endsWith("Gb") -> "GB"
                    key.endsWith("Mb") -> "MB"
                    key.endsWith("CmPerS") -> "cm/s"
                    key.endsWith("CmPerS2") -> "cm/s²"
                    else -> "ratio"
                }
                ThresholdDescriptor(
                    key = key,
                    displayName = key,
                    section = section,
                    unit = unit,
                    defaultValue = defaultVal,
                    minValue = if (defaultVal < 0.0) defaultVal * 5.0 else 0.0,
                    maxValue = if (defaultVal <= 0.0) 50.0 else defaultVal * 3.0
                )
            }
        }
    }
}
