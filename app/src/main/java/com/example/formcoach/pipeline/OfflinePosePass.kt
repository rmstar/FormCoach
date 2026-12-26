package com.example.formcoach.pipeline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.PlateDetectionMode
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.RecordedLandmarkFrame
import com.example.formcoach.core.gemini.BarPathSampleCm
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.CostEstimate
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.SetTrustCheck
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.LifterBoxDto
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.KeyAnglesAtInstants
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.KinematicRepDurationsSec
import com.example.formcoach.core.gemini.KinematicSetPayload
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.PreviousSetComparison
import com.example.formcoach.core.gemini.PreviousSetContext
import com.example.formcoach.core.gemini.PreviousSetIssue
import com.example.formcoach.core.gemini.PreviousSetRule
import com.example.formcoach.core.gemini.RecordedSetRef
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.gemini.PlateCountAgreement
import com.example.formcoach.core.gemini.PlateCountVerdict
import com.example.formcoach.core.gemini.PlateLocatorRequest
import com.example.formcoach.core.gemini.PlateSizeRequest
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.gemini.SquatDepthContext
import com.example.formcoach.core.gemini.RepCountReconciler
import com.example.formcoach.core.gemini.RepCountReconciliationOutcome
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.gemini.ValidatedIssue
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FollowScore
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.core.pose.PlateTrackedRep
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.StandingSize
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.FaultMoments
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.state.BenchClassificationResult
import com.example.formcoach.core.state.BenchVariantClassifier
import com.example.formcoach.core.state.CountOnlyRepEstimate
import com.example.formcoach.core.state.LocalizedSetResult
import com.example.formcoach.core.state.OverheadPressClassificationResult
import com.example.formcoach.core.state.OverheadPressVariantClassifier
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatClassificationResult
import com.example.formcoach.core.state.SquatVariantClassifier
import com.example.formcoach.core.state.SquatVariantDecision
import com.example.formcoach.core.state.SquatVariantHistoryRef
import com.example.formcoach.core.state.SquatVariantPolicy
import com.example.formcoach.core.state.VariantReconciler
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.db.SnippetEntity
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.data.settings.UsageLedgerEntry
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.DebriefRequest
import com.example.formcoach.gemini.DebriefUploadGate
import com.example.formcoach.gemini.GeminiClient
import com.example.formcoach.gemini.GeminiRequestPayloadBuilder
import com.example.formcoach.gemini.NetworkStatusProvider
import com.example.formcoach.gemini.RulesOnlyReportBuilder
import com.example.formcoach.gemini.UploadGateDecision
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** FB-2: a recording smaller than this cannot hold a set worth sending to the AI review. */
private const val MIN_REVIEWABLE_VIDEO_BYTES = 32_768L

data class SetProcessingRequest(
    val liftType: LiftType,
    val liftVariant: LiftVariant = defaultVariantFor(liftType),
    val variantLockedByUser: Boolean = false,
    val loadKgOrLb: Double? = null,
    val loadUnits: LoadUnits = LoadUnits.LB,
    val targetReps: Int? = 5,
    val cueTimingMode: CueTimingMode = CueTimingMode.MODE_A,
    val cameraFacing: CameraFacing = CameraFacing.REAR,
    val lifterHeightCm: Double = 175.0,
    val rawVideoFile: File,
    val preRecordedFrames: List<PoseFrame>? = null,
    val personalBaseline: PersonalBaseline? = null,
    val overrideScalePxPerCm: Double? = null,
    val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    val appSettings: ModelAndAppSettings = ModelAndAppSettings(),
    val debriefMode: DebriefMode = DebriefMode.DEEP,
    val runGeminiDebrief: Boolean = true,
    val queueForGeminiIfDeferred: Boolean = false,
    val liveCueLogs: List<CueLogEntry>? = null,
    val liveFramingDegradedNote: String? = null,
    val preferOfflineVideoPosePass: Boolean = false,
    val overrideCreatedAtMs: Long? = null
) {
    companion object {
        fun defaultVariantFor(liftType: LiftType): LiftVariant = when (liftType) {
            LiftType.DEADLIFT -> LiftVariant.CONVENTIONAL
            LiftType.BACK_SQUAT -> LiftVariant.HIGH_BAR
            LiftType.BENCH_PRESS -> LiftVariant.FLAT_BENCH
            LiftType.OVERHEAD_PRESS -> LiftVariant.STRICT_PRESS
        }

        fun extractEpochMsFromFileName(file: File): Long? {
            val match = Regex("""(\d{13})""").find(file.nameWithoutExtension) ?: return null
            return match.groupValues[1].toLongOrNull()?.takeIf { it > 1_600_000_000_000L }
        }
    }
}

data class ProcessedSetBundle(
    val setId: Long,
    val reportId: Long,
    val localizedSet: LocalizedSetResult,
    val ruleEvaluation: SetRuleEvaluation,
    val cueLogs: List<CueLogEntry>,
    val timeMapping: RecordingTimeMapping,
    val kinematicPayload: KinematicSetPayload,
    val kinematicJson: String,
    val phaseStills: List<ExtractedPhaseStill>,
    val trimmedVideoResult: TrimmedVideoResult,
    val landmarkStreamFile: File,
    val coachReport: CoachReportDto,
    val validatedIssues: List<ValidatedIssue>,
    val snippets: List<SnippetEntity>,
    val costEstimate: CostEstimate,
    val usedGemini: Boolean,
    val timeToSummaryMs: Long,
    val totalGeminiLatencyMs: Long
)

/**
 * POSE-12, REC-2..6, GEM-3..11:
 * Coordinates the offline heavy/full pose pass over the recorded video (or file frame source),
 * set localization, video trimming, exact-frame phase still extraction, rules evaluation,
 * cue arbitration, kinematic JSON generation, Gemini debrief (or rules-only fallback / offline queue),
 * snippet generation, and Room persistence in raw recording time t_rec (REC-4).
 */
private const val MIN_FRAMES_FOR_RAW_RECOVERY: Int = 30
private const val OVERWRITTEN_RAW_FRACTION: Double = 0.90

/** GEM-8: what started an AI review, recorded with its usage. */
object AiReviewTrigger {
    const val SET_END = "set_end"
    const val BUTTON = "button"
    const val QUEUED_UPLOAD = "queued_upload"
    const val RECHECK = "recheck"
    const val LIFT_CORRECTED = "lift_corrected"
    const val DEV_EXPORT = "dev_export"
    const val UNSPECIFIED = "unspecified"
}

/**
 * GEM-1: only one AI review of a set runs at a time. Two reviews of the same set ran side by side on
 * 2026-11-22 (one waiting on a stalled request, one started while it waited) and both were paid for.
 */
object AiReviewGuard {
    private val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /** True when the caller may start a review of this set; false when one is already running. */
    fun tryStart(setId: Long): Boolean = inFlight.add(setId)

    fun finish(setId: Long) {
        inFlight.remove(setId)
    }

    fun isRunning(setId: Long): Boolean = setId in inFlight
}

class OfflinePosePass(
    private val context: Context,
    private val database: FormCoachDatabase,
    private val geminiClient: GeminiClient? = null,
    private val settingsRepository: SettingsRepository? = null,
    private val poseDetector: MediaPipePoseDetector? = null,
    private val networkStatusProvider: NetworkStatusProvider? = null,
    private val clock: Clock = SystemClock,
    private val plateTrackRunner: PlateTrackRunner = AndroidVideoPlateTrackRunner,
    private val offlinePlateDetector: OfflinePlateDetector = OnnxDfinePlateDetector(context),
    /** S2S-1: the time zone in which "the same calendar day" is judged. */
    private val zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault()
) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    suspend fun processRecordedSet(
        request: SetProcessingRequest,
        onStreamingSummary: (String) -> Unit = {}
    ): ProcessedSetBundle = withContext(Dispatchers.IO) {
        val hasDenseLiveFrames = (request.preRecordedFrames?.count { it.numPosesDetected > 0 } ?: 0) >= 25
        var rawFrames = if (!hasDenseLiveFrames && request.preferOfflineVideoPosePass && request.rawVideoFile.exists() && request.rawVideoFile.length() > 32_768L) {
            val offlineFrames = decodeVideoFramesOffline(request.rawVideoFile, thresholds = request.thresholds)
            if (offlineFrames.isNotEmpty()) offlineFrames else request.preRecordedFrames.orEmpty()
        } else if (!request.preRecordedFrames.isNullOrEmpty()) {
            request.preRecordedFrames
        } else {
            decodeVideoFramesOffline(request.rawVideoFile, thresholds = request.thresholds)
        }

        // 1. Localize the set & segment reps in raw recording time t_rec (REC-2, REC-4, SEG-1..7)
        var localized = SetLocalizer.localizeAndSegment(
            rawFrames = rawFrames,
            liftType = request.liftType,
            profileHeightCm = request.lifterHeightCm,
            overrideScalePxPerCm = request.overrideScalePxPerCm,
            thresholds = request.thresholds
        )

        // POSE-12 / SEG-2: On horizontal bench press in portrait video, BlazePose's upright person detector can
        // fail to re-acquire the sideways lying lifter once a 45/55 lb plate briefly covers the head at chest touch.
        // Re-decode with ±90° upright orientation normalization (and un-rotate landmarks back to raw video space).
        val initialPoseFrac = if (rawFrames.isNotEmpty()) {
            rawFrames.count { it.numPosesDetected > 0 }.toDouble() / rawFrames.size
        } else 1.0
        if (request.liftType == LiftType.BENCH_PRESS &&
            localized.stateMachineSnapshot.repCount == 0 &&
            initialPoseFrac < 0.75 &&
            request.rawVideoFile.exists() &&
            request.rawVideoFile.length() > 32_768L
        ) {
            recoverHorizontalBenchVideoOffline(
                videoFile = request.rawVideoFile,
                existingFrames = rawFrames,
                clipStartOffsetMs = 0L,
                profileHeightCm = request.lifterHeightCm,
                overrideScalePxPerCm = request.overrideScalePxPerCm,
                thresholds = request.thresholds,
                aiObservedRepCount = null,
                countOnlyRepCount = localized.countOnlyReps?.repCount
            )?.let { (recoveredFrames, recoveredLoc) ->
                rawFrames = recoveredFrames
                localized = recoveredLoc
            }
        }

        val rawDurationMs = max(
            rawFrames.lastOrNull()?.timestampMs ?: 0L,
            localized.requestedTrimEndRawMs
        )

        val segmentedReps = localized.stateMachineSnapshot.completedReps
        val squatClassification: SquatClassificationResult? = if (request.liftType == LiftType.BACK_SQUAT) {
            SquatVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                scalePxPerCm = localized.scalePxPerCm,
                fallbackVariant = request.liftVariant,
                thresholds = request.thresholds
            )
        } else {
            null
        }
        val ohpClassification: OverheadPressClassificationResult? = if (request.liftType == LiftType.OVERHEAD_PRESS) {
            OverheadPressVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                fallbackVariant = request.liftVariant,
                thresholds = request.thresholds
            )
        } else {
            null
        }
        val benchClassification: BenchClassificationResult? = if (request.liftType == LiftType.BENCH_PRESS) {
            BenchVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                fallbackVariant = request.liftVariant,
                thresholds = request.thresholds
            )
        } else {
            null
        }
        var effectiveVariant: LiftVariant = when {
            request.variantLockedByUser -> request.liftVariant
            squatClassification != null -> squatClassification.detectedVariant
            ohpClassification != null -> ohpClassification.detectedVariant
            benchClassification != null -> benchClassification.detectedVariant
            else -> VariantReconciler.fromTopStarts(
                request.liftType, request.liftVariant, request.variantLockedByUser, segmentedReps, request.thresholds
            )
        }
        val cameraViewAngle: CameraViewAngle = squatClassification?.cameraViewAngle
            ?: ohpClassification?.cameraViewAngle
            ?: benchClassification?.cameraViewAngle
            ?: SquatVariantClassifier.dominantViewAngle(
                frames = segmentedReps.flatMap { it.frames }.filter { it.numPosesDetected > 0 }
                    .ifEmpty { localized.smoothedFrames.filter { it.numPosesDetected > 0 } },
                thresholds = request.thresholds
            )
        val estimatedBoxDepthCm: Double? = squatClassification?.estimatedBoxDepthBelowKneeCm

        // 2. Save DEV-1 landmark recording alongside the video
        val landmarkFile = File(
            request.rawVideoFile.parentFile ?: context.filesDir,
            "${request.rawVideoFile.nameWithoutExtension}_landmarks.json"
        )
        val sanitizedRawFrames = SetLocalizer.sanitizeMonotonicRecordingFrames(rawFrames)
        val recordedFrames = sanitizedRawFrames.mapIndexed { idx, rawF ->
            val smoothF = localized.smoothedFrames.getOrElse(idx) { rawF }
            val framing = FramingEvaluator.evaluate(
                frame = smoothF,
                liftType = request.liftType,
                nearSide = localized.nearSide,
                thresholds = request.thresholds
            )
            RecordedLandmarkFrame(
                rawFrame = rawF,
                smoothedFrame = smoothF,
                framingStatus = framing
            )
        }
        val landmarkStream = LandmarkStreamFile(
            liftType = request.liftType,
            variant = effectiveVariant,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = request.lifterHeightCm,
            recordingFps = request.appSettings.recordingPreset.fps,
            frames = recordedFrames
        )
        landmarkFile.parentFile?.mkdirs()
        landmarkFile.writeText(LandmarkStreamFile.toJsonString(landmarkStream))

        // 3. Trim the video to [requestedTrimStartRawMs, requestedTrimEndRawMs] (REC-3)
        val trimmedVideoFile = File(
            request.rawVideoFile.parentFile ?: context.filesDir,
            "${request.rawVideoFile.nameWithoutExtension}_trimmed.mp4"
        )
        val trimResult = VideoProcessor.trimVideoToActiveWindow(
            context = context,
            sourceFile = request.rawVideoFile,
            outputFile = trimmedVideoFile,
            requestedTrimStartMs = localized.requestedTrimStartRawMs,
            requestedTrimEndMs = localized.requestedTrimEndRawMs
        )

        val storedClipDurationMs = max(1000L, localized.requestedTrimEndRawMs - trimResult.actualSyncTrimStartMs)
        val timeMapping = RecordingTimeMapping(
            actualSyncTrimStartMs = trimResult.actualSyncTrimStartMs,
            storedClipDurationMs = storedClipDurationMs,
            restCompressionTable = RestCompressionTable.identity(storedClipDurationMs)
        )

        // 4. Evaluate deterministic biomechanical rules (Section 7) with personal baseline (BASE-2)
        val dao = database.dao()
        val storedBaselineEntity = dao.getLatestBaselineForLiftAndVariant(request.liftType.name, effectiveVariant.name)
            ?: dao.getLatestBaselineForLift(request.liftType.name)
        val effectiveBaseline: PersonalBaseline? = request.personalBaseline ?: storedBaselineEntity?.let { ent ->
            BaselineCalculator.toPersonalBaselineFromStored(
                liftType = request.liftType,
                variant = runCatching { LiftVariant.valueOf(ent.variant) }.getOrDefault(effectiveVariant),
                startAnglesJson = ent.startAnglesJson,
                romCm = ent.romCm,
                referenceRepId = ent.referenceRepId
            )
        }
        val ruleEval = RulesEngine.evaluateSet(
            reps = segmentedReps,
            liftType = request.liftType,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = request.lifterHeightCm,
            squatDepthMode = request.appSettings.squatDepthMode,
            baseline = effectiveBaseline,
            thresholds = request.thresholds,
            variant = effectiveVariant,
            cameraViewAngle = cameraViewAngle,
            estimatedBoxDepthBelowKneeCm = estimatedBoxDepthCm
        )

        // 5. Cue logs (Section 8, CUE-10): only what the live session actually logged is stored. A set processed
        // without a live session (orphan import, repair, upload) stores none: nothing was spoken, so the post-set
        // pass must not simulate cues or mark them as delivered.
        val cueLogs = request.liveCueLogs.orEmpty()

        // 6. Build the body-only kinematics independently of the plate measurement.
        val overallFraming = recordedFrames.firstOrNull()?.framingStatus?.overallState ?: FramingOverallState.GREEN
        // FRG-1/FRG-4: how much of the set the camera followed; sent to the AI review instead of the framing colour.
        val followScore = followScoreOf(sanitizedRawFrames, request.liftType, segmentedReps, request.thresholds)
        val poseFpsStats = PoseFpsStats(meanFps = 30.0, minFps = 27.0)
        val kinematicPayload = KinematicJsonBuilder.buildPayload(
            liftType = request.liftType,
            variant = effectiveVariant,
            load = request.loadKgOrLb,
            units = request.loadUnits,
            nearSide = localized.nearSide,
            cameraFollow = followScore,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = poseFpsStats,
            segmentedReps = segmentedReps,
            ruleEvaluation = ruleEval,
            timeMapping = timeMapping,
            thresholds = request.thresholds,
            variantUserSelected = request.variantLockedByUser
        )
        val kinematicJson = KinematicJsonBuilder.buildDebriefJsonString(kinematicPayload, request.thresholds)

        // 7. Persist Session, Set, Reps, Faults, and CueLogs to Room in t_rec (REC-4)
        val nowMs = request.overrideCreatedAtMs
            ?: SetProcessingRequest.extractEpochMsFromFileName(request.rawVideoFile)
            ?: clock.nowMs()
        val profileId = dao.getPrimaryLifterProfile()?.id ?: dao.upsertLifterProfile(
            LifterProfileEntity(
                heightCm = request.lifterHeightCm,
                units = request.loadUnits.symbol,
                createdAt = nowMs
            )
        )
        val sessionId = dao.insertSession(
            SessionEntity(
                lifterId = profileId,
                startedAt = nowMs,
                endedAt = nowMs
            )
        )
        val setId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = request.liftType.name,
                variant = effectiveVariant.name,
                load = request.loadKgOrLb,
                units = request.loadUnits.symbol,
                targetReps = request.targetReps,
                cueMode = request.cueTimingMode.name,
                cameraFacing = request.cameraFacing.name,
                nearSide = localized.nearSide.name,
                framingStatus = overallFraming.name,
                scalePxPerCm = localized.scalePxPerCm,
                videoUri = request.rawVideoFile.absolutePath,
                landmarkFileUri = landmarkFile.absolutePath,
                videoDurationMs = rawDurationMs,
                trimmedStartMs = trimResult.actualSyncTrimStartMs,
                trimmedEndMs = max(trimResult.actualSyncTrimStartMs + 500L, localized.requestedTrimEndRawMs),
                recordingFps = request.appSettings.recordingPreset.fps,
                poseFpsStatsJson = json.encodeToString(PoseFpsStats.serializer(), poseFpsStats),
                status = "recorded",
                createdAt = nowMs,
                variantUserSelected = request.variantLockedByUser,
                countOnlyReps = localized.countOnlyReps?.repCount ?: 0
            )
        )

        persistRepsAndFaults(
            setId = setId,
            reps = segmentedReps,
            ruleEval = ruleEval,
            kinematicPayload = kinematicPayload,
            cueLogs = cueLogs
        )

        if (cueLogs.isNotEmpty()) {
            dao.insertCueLogs(
                cueLogs.map { log ->
                    CueLogEntity(
                        setId = setId,
                        timestampMs = log.timestampMs,
                        faultIdOrEvent = log.faultIdOrEvent,
                        text = log.text,
                        triggerValues = log.triggerValues,
                        delivered = log.delivered,
                        suppressedReason = log.suppressedReason,
                        spoken = log.spoken
                    )
                }
            )
        }

        // 8. PLT-16: stage the local measurement in memory. Body rows stay authoritative until the
        // lift and count are settled (FB-4 / PLT-21); no speculative writes or rollback are needed.
        val trimmedClipExists = trimResult.trimmedFile.exists() &&
            trimResult.trimmedFile.absolutePath != request.rawVideoFile.absolutePath
        val trackVideo = if (trimmedClipExists) trimResult.trimmedFile else request.rawVideoFile
        val storedVideoPath = trackVideo.absolutePath
        val clipOriginMs = if (trimmedClipExists) trimResult.actualSyncTrimStartMs else 0L
        val (poseScaleNormPerCm, poseSizeReliable) = computePoseScaleHint(
            sanitizedRawFrames, request.liftType, localized.scalePxPerCm, localized.countOnlyReps, request.thresholds
        )
        val earlyPlate = if (request.thresholds.trackPlateBeforeDebrief &&
            request.appSettings.plateDetectionMode != PlateDetectionMode.GEMINI_FIRST
        ) {
            measurePlate(
                setId = setId, sessionId = sessionId, liftType = request.liftType, videoFile = trackVideo,
                clipOriginRawMs = clipOriginMs, timeMapping = timeMapping, aiRepTimesRaw = emptyList(),
                cachedAnchorJson = null, settings = request.appSettings, thresholds = request.thresholds,
                nowMs = nowMs, poseScaleNormPerCm = poseScaleNormPerCm, poseSizeReliable = poseSizeReliable,
                allowCloudLocator = false, lifterFrames = sanitizedRawFrames
            )
        } else null

        // GEM-3 / REC-4: only the still instants can come from the plate. Decode against the raw
        // recording, not the trimmed clip or upload proxy. Keep body times on ties and shorter tracks.
        val bodyTimes = segmentedReps.filter { it.counted && !it.isFailedRep }
            .map { it.repNumber to it.phaseTimestamps }
        val plateReps = earlyPlate?.reps.orEmpty()
        val repTimestamps = if (plateReps.size > bodyTimes.size) {
            plateReps.map { it.repIndex to it.phaseTimestamps }
        } else bodyTimes
        val phaseStills = VideoProcessor.extractPhaseStillsForReps(
            videoFile = request.rawVideoFile,
            repTimestamps = repTimestamps,
            poseFrames = localized.smoothedFrames
        )

        // 9. Run Gemini Debrief (or queue / fall back to deterministic rules-only report per GEM-1 / GEM-8 / PRIV-1)
        val profile = dao.getPrimaryLifterProfile()
        // S2S-1 / S2S-2: the set this one is compared with (the set right before it, by the owner's rule).
        val previousSet = previousSetContextFor(
            current = RecordedSetRef(
                setId = setId,
                lift = request.liftType.name,
                variant = effectiveVariant.name,
                load = request.loadKgOrLb,
                units = request.loadUnits.symbol,
                recordedAtMs = nowMs,
                recordingKey = request.rawVideoFile.absolutePath
            ),
            thresholds = request.thresholds
        )

        val uploadClipFile = VideoProcessor.prepareGeminiUploadClip(
            context = context,
            trimmedClipFile = trimResult.trimmedFile,
            trimmedDurationMs = storedClipDurationMs,
            transcodeLowBitrateProxy = request.appSettings.recordingPreset.transcodeProxyForUpload,
            maxUploadDurationMs = (ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC * 1000.0).toLong()
        )
        val proxyPath = if (uploadClipFile.absolutePath != trimResult.trimmedFile.absolutePath) {
            uploadClipFile.absolutePath
        } else null

        val activeDurationSec = (timeMapping.sentDurationMs / 1000.0)
            .coerceIn(1.0, ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC)
        val samplingFps = request.appSettings.effectiveSamplingFps(activeDurationSec)
        val targetModelId = if (request.debriefMode == DebriefMode.DEEP) {
            request.appSettings.debriefModelId
        } else {
            request.appSettings.flashModelId
        }
        val costEstimator = CostEstimator(request.appSettings.tokenCalibrationMultiplier)
        val costEstimate = costEstimator.estimateDebriefCost(
            clipDurationSec = activeDurationSec,
            sampledFps = samplingFps,
            videoResolution = request.appSettings.videoMediaResolution,
            keyframeCount = GeminiRequestPayloadBuilder.plannedStillCount(
                uploadClipFile, phaseStills, request.thresholds.gemFilesApiMinFileMb, request.thresholds.maxPhaseStills
            ),
            keyframeResolution = request.appSettings.keyframeMediaResolution,
            thinkingLevel = request.appSettings.thinkingLevel,
            modelId = targetModelId
        )

        val gateDecision = if (networkStatusProvider != null && settingsRepository != null) {
            DebriefUploadGate.evaluate(
                policy = request.appSettings.uploadPolicy,
                hasApiKey = settingsRepository.apiKeyStore.getApiKey().isNotBlank() || geminiClient !is com.example.formcoach.gemini.RealGeminiClient,
                network = networkStatusProvider.currentStatus()
            )
        } else if (request.appSettings.uploadPolicy == UploadPolicy.NEVER) {
            UploadGateDecision.SKIP_RULES_ONLY
        } else {
            UploadGateDecision.PROCEED_NOW
        }

        val shouldQueue = request.queueForGeminiIfDeferred || gateDecision == UploadGateDecision.QUEUE_FOR_NETWORK
        val canCallGeminiNow = request.runGeminiDebrief &&
            !shouldQueue &&
            gateDecision == UploadGateDecision.PROCEED_NOW &&
            // Count-only sets (owner decision 2026-11-16) also start the AI video review: it is the only
            // source of form feedback when the pose tracking could not follow the reps.
            (
                segmentedReps.any { it.counted && !it.isFailedRep } ||
                    (localized.countOnlyReps?.repCount ?: 0) > 0 ||
                    // FB-2 (owner, 2026-11-23): when the phone finds no rep at all, the AI review watches the
                    // video at set end; it is the fallback for anything the pose tracking could not follow.
                    (request.rawVideoFile.exists() && request.rawVideoFile.length() > MIN_REVIEWABLE_VIDEO_BYTES)
            )

        var usedGemini = false
        var timeToSummaryMs = 0L
        var totalGeminiLatencyMs = 0L
        var reportModelName = "rules-only"
        var rawReportJson: String
        var schemaFailedRaw: String? = null
        var actualUsage = UsageMetadata(0, 0)
        var actualCostUsd = 0.0
        var geminiBilledAtMs: Long? = null
        val validatedIssues: List<ValidatedIssue>

        val finalReportDto: CoachReportDto = if (canCallGeminiNow && geminiClient != null) {
            val debriefReq = DebriefRequest(
                setId = setId,
                liftType = request.liftType,
                mode = request.debriefMode,
                modelId = targetModelId,
                samplingFps = samplingFps,
                videoMediaResolution = request.appSettings.videoMediaResolution,
                keyframeMediaResolution = request.appSettings.keyframeMediaResolution,
                thinkingLevel = request.appSettings.thinkingLevel,
                agenticVideoMode = request.appSettings.agenticVideoMode,
                trimmedVideoFile = uploadClipFile,
                phaseStills = phaseStills,
                kinematicPayload = kinematicPayload,
                kinematicJson = kinematicJson,
                timeMapping = timeMapping,
                ruleEvaluation = ruleEval,
                segmentedReps = segmentedReps,
                lifterHeightCm = profile?.heightCm ?: request.lifterHeightCm,
                lifterExperienceLevel = profile?.experienceLevel ?: "INTERMEDIATE",
                lifterCoachNotes = profile?.coachNotes.orEmpty(),
                previousSet = previousSet,
                customPromptAddendum = request.liveFramingDegradedNote,
                squatDepth = SquatDepthContext.forSet(request.liftType, request.appSettings.squatDepthMode, request.thresholds),
                countOnlyRepCount = localized.countOnlyReps?.repCount ?: 0,
                countOnlyLostTrackingFraction = localized.countOnlyReps?.lostTrackingFraction,
                filesApiMinFileMb = request.thresholds.gemFilesApiMinFileMb,
                maxPhaseStills = request.thresholds.maxPhaseStills,
                deferRulesOnlySummary = true,
                deprioritizedFaultIds = recentDeprioritizedFaultsForLift(request.liftType, request.thresholds, clock.nowMs()),
                calibratedHybridPrompt = request.thresholds.calibratedHybridPromptEnabled
            )
            AiReviewGuard.tryStart(setId)
            val resp = try {
                geminiClient.generateDebrief(debriefReq, onStreamingSummary)
            } finally {
                AiReviewGuard.finish(setId)
            }
            usedGemini = resp.usedGemini
            timeToSummaryMs = resp.timeToSummaryMs
            totalGeminiLatencyMs = resp.totalLatencyMs
            reportModelName = resp.modelUsed
            // S2S-2: a comparison is kept only when the request described a previous set.
            val groundedReport = PreviousSetComparison.keepOnlyWhenGrounded(resp.report, previousSet)
            rawReportJson = if (groundedReport === resp.report) {
                resp.rawResponseJson
            } else {
                json.encodeToString(CoachReportDto.serializer(), groundedReport)
            }
            schemaFailedRaw = resp.schemaFailedRawOutput
            actualUsage = resp.usageMetadata
            validatedIssues = resp.validatedIssues
            if (resp.usedGemini) {
                val billedAtMs = clock.nowMs()
                geminiBilledAtMs = billedAtMs
                val inputTok = if (resp.usageMetadata.promptTokenCount > 0) {
                    resp.usageMetadata.promptTokenCount
                } else {
                    costEstimate.totalInputTokens
                }
                actualCostUsd = if (resp.usageMetadata.promptTokenCount > 0) {
                    costEstimator.calculateActualCostUsd(resp.modelUsed, resp.usageMetadata)
                } else {
                    costEstimate.estimatedCostUsd
                }
                costEstimator.calibrateWithActualUsage(costEstimate.totalInputTokens, resp.usageMetadata)
                settingsRepository?.recordDetailedGeminiUsage(
                    entry = UsageLedgerEntry(
                        setId = setId,
                        sessionId = sessionId,
                        timestampMs = billedAtMs,
                        modelId = resp.modelUsed,
                        mode = request.debriefMode.name.lowercase(),
                        estimatedInputTokens = costEstimate.totalInputTokens,
                        promptTokens = inputTok,
                        candidatesTokens = resp.usageMetadata.candidatesTokenCount,
                        thoughtsTokens = resp.usageMetadata.thoughtsTokenCount,
                        cachedTokens = resp.usageMetadata.cachedContentTokenCount,
                        costUsd = actualCostUsd,
                        timeToSummaryMs = timeToSummaryMs,
                        latencyMs = totalGeminiLatencyMs,
                        trigger = AiReviewTrigger.SET_END,
                        attempts = resp.retryCount + 1,
                        attemptMs = resp.attemptDurationsMs
                    ),
                    calibratedMultiplier = costEstimator.currentCalibrationMultiplier()
                )
            }
            if (!request.liveFramingDegradedNote.isNullOrBlank() && groundedReport.cameraFeedback.isNullOrBlank()) {
                groundedReport.copy(cameraFeedback = request.liveFramingDegradedNote.take(160))
            } else {
                groundedReport
            }
        } else {
            val baseFallback = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
                liftType = request.liftType,
                ruleEvaluation = ruleEval,
                segmentedReps = segmentedReps,
                timeMapping = timeMapping,
                detectedVariant = effectiveVariant.name,
                countOnlyRepCount = localized.countOnlyReps?.repCount ?: 0,
                countOnlyLostTrackingFraction = localized.countOnlyReps?.lostTrackingFraction
            )
            val fallback = if (!request.liveFramingDegradedNote.isNullOrBlank() && baseFallback.cameraFeedback == null) {
                baseFallback.copy(cameraFeedback = request.liveFramingDegradedNote.take(160))
            } else {
                baseFallback
            }
            rawReportJson = json.encodeToString(CoachReportDto.serializer(), fallback)
            validatedIssues = GeminiContract.validateAndParseReport(rawReportJson, timeMapping).validatedIssues
            fallback
        }

        var suggestedVariantName: String? = null
        if (usedGemini && !finalReportDto.detectedVariant.isNullOrBlank()) {
            val reconciled = if (request.liftType == LiftType.BACK_SQUAT) {
                val decision = reconcileSquatVariantWithWorkoutHistory(
                    currentSetId = setId,
                    currentRecordedAtMs = nowMs,
                    currentVariant = effectiveVariant,
                    userPinnedVariant = request.variantLockedByUser,
                    modelDetectedVariantRaw = finalReportDto.detectedVariant,
                    currentRecordingKey = request.rawVideoFile.absolutePath,
                    squatClassification = squatClassification,
                    thresholds = request.thresholds
                )
                suggestedVariantName = decision.suggestedVariant?.name
                decision.finalVariant
            } else {
                VariantReconciler.reconcile(
                    liftType = request.liftType,
                    currentVariant = effectiveVariant,
                    modelDetectedVariantRaw = finalReportDto.detectedVariant,
                    userPinnedVariant = request.variantLockedByUser,
                    squatClassification = squatClassification,
                    ohpClassification = ohpClassification,
                    benchClassification = benchClassification
                )
            }
            if (reconciled != effectiveVariant) {
                effectiveVariant = reconciled
                runCatching {
                    landmarkFile.writeText(
                        LandmarkStreamFile.toJsonString(landmarkStream.copy(variant = effectiveVariant))
                    )
                }
            }
        }

        var effectiveReps = segmentedReps
        var effectiveCountOnlyReps = localized.countOnlyReps?.repCount ?: 0
        var effectiveRuleEval = ruleEval
        var effectiveKinematicPayload = kinematicPayload
        var effectiveKinematicJson = kinematicJson
        var effectiveReportDto = finalReportDto
        var effectiveRawReportJson = rawReportJson
        var effectiveValidatedIssues = validatedIssues

        if (usedGemini) {
            val repReconciled = RepCountReconciler.reconcile(
                segmentedReps = segmentedReps,
                existingCountOnlyReps = effectiveCountOnlyReps,
                feedback = RepCountReconciler.extractFeedback(effectiveReportDto),
                thresholds = request.thresholds,
                aiRepTimesRawMs = aiRepTimesRawMs(rawReportJson, timeMapping),
                aiTimedRepsRawMs = aiUsableRepTimesRawMs(rawReportJson, timeMapping)
            )
            if (repReconciled.wasAdjusted) {
                effectiveReps = repReconciled.keptMeasuredReps
                effectiveCountOnlyReps = repReconciled.countOnlyReps
                effectiveRuleEval = RulesEngine.evaluateSet(
                    reps = effectiveReps,
                    liftType = request.liftType,
                    nearSide = localized.nearSide,
                    scalePxPerCm = localized.scalePxPerCm,
                    profileHeightCm = request.lifterHeightCm,
                    squatDepthMode = request.appSettings.squatDepthMode,
                    baseline = effectiveBaseline,
                    thresholds = request.thresholds,
                    variant = effectiveVariant,
                    cameraViewAngle = cameraViewAngle,
                    estimatedBoxDepthBelowKneeCm = estimatedBoxDepthCm
                )
                effectiveKinematicPayload = KinematicJsonBuilder.buildPayload(
                    liftType = request.liftType,
                    variant = effectiveVariant,
                    load = request.loadKgOrLb,
                    units = request.loadUnits,
                    nearSide = localized.nearSide,
                    cameraFollow = followScore,
                    scalePxPerCm = localized.scalePxPerCm,
                    poseFpsStats = poseFpsStats,
                    segmentedReps = effectiveReps,
                    ruleEvaluation = effectiveRuleEval,
                    timeMapping = timeMapping,
                    thresholds = request.thresholds,
                    variantUserSelected = request.variantLockedByUser
                )
                effectiveKinematicJson = KinematicJsonBuilder.buildDebriefJsonString(effectiveKinematicPayload, request.thresholds)

                val remappedIssues = if (repReconciled.outcome == RepCountReconciliationOutcome.DROPPED_FALSE_REPS) {
                    RepCountReconciler.remapIssueReps(effectiveReportDto.issues, repReconciled)
                } else {
                    effectiveReportDto.issues
                }
                val resolvedNote = effectiveReportDto.repCountNote?.trim()?.takeIf { it.isNotBlank() }
                    ?: repReconciled.note
                effectiveReportDto = effectiveReportDto.copy(
                    issues = remappedIssues,
                    repCountNote = resolvedNote
                )
                effectiveRawReportJson = json.encodeToString(CoachReportDto.serializer(), effectiveReportDto)
                effectiveValidatedIssues = GeminiContract.validateAndParseReport(
                    effectiveRawReportJson,
                    timeMapping
                ).validatedIssues

                dao.deleteRepsForSet(setId)
                if (effectiveReps.isNotEmpty()) {
                    persistRepsAndFaults(
                        setId = setId,
                        reps = effectiveReps,
                        ruleEval = effectiveRuleEval,
                        kinematicPayload = effectiveKinematicPayload,
                        cueLogs = cueLogs
                    )
                }
            }
        }

        // REC-6: the trimmed clip is always the set's stored video. The untrimmed recording is deleted at once
        // only when retention is off; otherwise it stays beside the clip until StorageRetentionManager removes
        // it after retainUntrimmedRecordingHours.
        if (trimmedClipExists && request.appSettings.retainUntrimmedRecordingHours <= 0) {
            runCatching { request.rawVideoFile.delete() }
        }

        // PLT-1..PLT-5, PLT-9..PLT-16: Primary post-set barbell plate measurement.
        // Runs even when completely offline (UploadPolicy.NEVER / airplane mode / no API key) via on-device D-FINE ONNX!
        var plateTracked = false
        var plateCountStoodAlone = false
        var plateEdgeClipped = false
        var plateAnchorJson: String? = null
        val parsedAiForPlate = if (usedGemini) {
            GeminiContract.validateAndParseReport(effectiveRawReportJson, timeMapping)
        } else {
            null
        }
        val wrongLiftPending = parsedAiForPlate != null &&
            parsedAiForPlate.detectedLift != null &&
            parsedAiForPlate.detectedLift != request.liftType
        val aiRepsHint = parsedAiForPlate?.usableRepTimes?.map { AiRepTime(it.rawStartMs, it.rawEndMs) }.orEmpty()
        if (!wrongLiftPending) {
            val attempt = tryPlateTrackAndPersist(
                setId = setId,
                sessionId = sessionId,
                liftType = request.liftType,
                videoFile = trackVideo,
                clipOriginRawMs = clipOriginMs,
                timeMapping = timeMapping,
                aiRepTimesRaw = aiRepsHint,
                cachedAnchorJson = null,
                settings = request.appSettings,
                thresholds = request.thresholds,
                existingPoseReps = effectiveReps,
                existingRuleEval = effectiveRuleEval,
                existingKinematicPayload = effectiveKinematicPayload,
                existingCueLogs = cueLogs,
                nowMs = clock.nowMs(),
                poseScaleNormPerCm = poseScaleNormPerCm,
                poseSizeReliable = poseSizeReliable,
                allowCloudLocator = usedGemini && request.appSettings.plateDetectionMode != PlateDetectionMode.OFFLINE_ONLY,
                lifterFrames = sanitizedRawFrames,
                earlyPlate = earlyPlate,
                // PLT-21: the plate's count is held against the body's reps (existingPoseReps, after the AI's
                // false-rep removal) and the AI review's count
                aiObservedRepCount = if (usedGemini) effectiveReportDto.observedRepCount else null
            )
            plateTracked = attempt.succeeded
            plateAnchorJson = attempt.anchorJson
            plateCountStoodAlone = attempt.plateCountStoodAlone
            plateEdgeClipped = attempt.plateEdgeClipped
            if (plateTracked) {
                effectiveCountOnlyReps = 0
                if (!usedGemini) {
                    effectiveReportDto = RulesOnlyReportBuilder.withPlateMeasurement(
                        effectiveReportDto, request.liftType, attempt.plateRepCount, bodyTimes.size
                    )
                    effectiveRawReportJson = json.encodeToString(CoachReportDto.serializer(), effectiveReportDto)
                }
            } else if (plateEdgeClipped) {
                effectiveCountOnlyReps = attempt.plateRepCount
                if (!usedGemini) {
                    effectiveReportDto = RulesOnlyReportBuilder.withPlateCountOnly(
                        effectiveReportDto, request.liftType, attempt.plateRepCount
                    )
                    effectiveRawReportJson = json.encodeToString(CoachReportDto.serializer(), effectiveReportDto)
                }
            }
        }
        // GEM-4: a local summary must not speak a partial body count before the plate result arrives.
        if (!usedGemini) onStreamingSummary(effectiveReportDto.summary)

        val updatedStatus = when {
            usedGemini -> "analyzed"
            shouldQueue -> "queued"
            else -> "rules_only"
        }
        dao.getSetById(setId)?.let { existing ->
            dao.updateSet(
                existing.copy(
                    variant = effectiveVariant.name,
                    status = updatedStatus,
                    videoUri = storedVideoPath,
                    proxyVideoUri = proxyPath,
                    countOnlyReps = effectiveCountOnlyReps,
                    aiPlateBoxJson = plateAnchorJson ?: existing.aiPlateBoxJson,
                    aiSuggestedVariant = suggestedVariantName
                )
            )
        }

        val reportId = dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = reportModelName,
                mode = if (usedGemini) request.debriefMode.name.lowercase() else "rules_only",
                requestTokenEstimate = costEstimate.totalInputTokens,
                promptTokenCount = actualUsage.promptTokenCount,
                candidatesTokenCount = actualUsage.candidatesTokenCount,
                thoughtsTokenCount = actualUsage.thoughtsTokenCount,
                cachedTokenCount = actualUsage.cachedContentTokenCount,
                actualCostUsd = actualCostUsd,
                latencyMs = totalGeminiLatencyMs,
                timeToSummaryMs = timeToSummaryMs,
                rawJson = effectiveRawReportJson,
                schemaFailedRawOutput = schemaFailedRaw,
                summary = effectiveReportDto.summary,
                issuesJson = json.encodeToString(
                    ListSerializer(CoachReportIssueDto.serializer()),
                    effectiveReportDto.issues
                ),
                positivesJson = json.encodeToString(ListSerializer(String.serializer()), effectiveReportDto.positives),
                nextSetFocus = effectiveReportDto.nextSetFocus,
                safetyFlag = effectiveReportDto.safetyFlag,
                disagreementNotes = effectiveReportDto.disagreementWithMeasurements,
                cameraFeedback = effectiveReportDto.cameraFeedback,
                createdAt = geminiBilledAtMs ?: nowMs,
                // S2S-4: only an AI review is compared with anything
                comparedWithSetId = if (usedGemini) previousSet?.setId else null
            )
        )

        recordAnalysisOutcome(
            setId = setId,
            onDeviceMeasuredReps = localized.stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep },
            onDeviceLifterLost = localized.countOnlyReps != null,
            sizeUnknown = localized.countOnlyReps?.sizeNotJudged == true,
            lifterSeen = localized.smoothedFrames.any { it.numPosesDetected > 0 },
            timeMapping = timeMapping,
            followScore = followScore,
            plateTracked = plateTracked,
            plateCountStoodAlone = plateCountStoodAlone,
            plateEdgeClipped = plateEdgeClipped
        )

        // 10. Cut 3-6s feedback snippets from stored trimmed clip via TimeBase & compute OVL-7 specs
        val persistedSnippets = cutAndPersistIssueSnippets(
            reportId = reportId,
            validatedIssues = effectiveValidatedIssues,
            timeMapping = timeMapping,
            trimmedFile = trimResult.trimmedFile,
            baseName = request.rawVideoFile.nameWithoutExtension,
            smoothedFrames = localized.smoothedFrames,
            segmentedReps = effectiveReps,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = request.lifterHeightCm,
            thresholds = request.thresholds,
            cameraViewAngle = cameraViewAngle,
            baselineBackAngleDeg = effectiveBaseline?.startBackAngleDeg
        )

        ProcessedSetBundle(
            setId = setId,
            reportId = reportId,
            localizedSet = localized,
            ruleEvaluation = effectiveRuleEval,
            cueLogs = cueLogs,
            timeMapping = timeMapping,
            kinematicPayload = effectiveKinematicPayload,
            kinematicJson = effectiveKinematicJson,
            phaseStills = phaseStills,
            trimmedVideoResult = trimResult,
            landmarkStreamFile = landmarkFile,
            coachReport = effectiveReportDto,
            validatedIssues = effectiveValidatedIssues,
            snippets = persistedSnippets,
            costEstimate = costEstimate,
            usedGemini = usedGemini,
            timeToSummaryMs = timeToSummaryMs,
            totalGeminiLatencyMs = totalGeminiLatencyMs
        )
    }

    /**
     * GEM-1, GEM-6, DEV-5, DEV-7:
     * Re-analyzes an already-recorded set (e.g. queued offline set, Quick Flash debrief,
     * Deep re-analyze with MEDIUM thinking + HIGH media resolution, or DEV-5/DEV-7 variant override).
     */
    /**
     * Runs the AI review of a saved set. Returns null without sending anything when a review of the same set
     * is already running (GEM-1).
     */
    suspend fun reanalyzeExistingSet(
        setId: Long,
        mode: DebriefMode,
        overrideModelId: String? = null,
        overrideSamplingFps: Int? = null,
        overrideVideoResolution: MediaResolution? = null,
        overrideThinkingLevel: ThinkingLevel? = null,
        overrideAgenticMode: Boolean? = null,
        customPromptAddendum: String? = null,
        trigger: String = AiReviewTrigger.UNSPECIFIED,
        onStreamingSummary: (String) -> Unit = {}
    ): CoachReportEntity? {
        if (!AiReviewGuard.tryStart(setId)) return null
        val result = try {
            reanalyzeExistingSetUnguarded(
                setId, mode, overrideModelId, overrideSamplingFps, overrideVideoResolution, overrideThinkingLevel,
                overrideAgenticMode, customPromptAddendum, trigger, onStreamingSummary
            )
        } finally {
            AiReviewGuard.finish(setId)
        }
        // FB-4: the review saw a different lift; the set is re-run and reviewed again as that lift.
        if (result != null && correctLiftIfPending(setId)) return database.dao().getLatestReportForSet(setId)
        return result
    }

    private fun SetEntity.toRecordedSetRef(): RecordedSetRef = RecordedSetRef(
        setId = id,
        lift = lift,
        variant = variant,
        load = load,
        units = units,
        recordedAtMs = createdAt,
        recordingKey = videoUri
    )

    /**
     * S2S-1 / S2S-2: the set [current] is compared with, and what that set's latest AI review said.
     * Null when the owner's rule ([PreviousSetRule]) finds no previous set, and also when that set has no AI
     * review: its issues, summary and focus are what the comparison is made against.
     */
    private suspend fun previousSetContextFor(current: RecordedSetRef, thresholds: ThresholdConfig): PreviousSetContext? {
        val dao = database.dao()
        val others = dao.getSetsForLift(current.lift).map { it.toRecordedSetRef() }
        val previous = PreviousSetRule.pick(current, others, thresholds, zoneId) ?: return null
        val review = dao.getLatestAiReportForSet(previous.setId) ?: return null
        val issues = runCatching {
            json.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), review.issuesJson)
        }.getOrDefault(emptyList())
        val measuredReps = dao.getRepsForSet(previous.setId).count { it.counted }
        val countOnlyReps = dao.getSetById(previous.setId)?.countOnlyReps ?: 0
        return PreviousSetContext(
            setId = previous.setId,
            minutesBefore = PreviousSetRule.gapMinutes(previous, current),
            load = previous.load,
            loadUnitsSymbol = previous.units,
            repCount = measuredReps.takeIf { it > 0 } ?: countOnlyReps.takeIf { it > 0 },
            summary = review.summary,
            issues = issues.map { PreviousSetIssue(id = it.id, title = it.title, reps = it.reps) },
            nextSetFocus = review.nextSetFocus.takeIf { it.isNotBlank() }
        )
    }

    /** REP-AI-2: the AI review's rep times in raw recording time; empty unless it gave one per counted rep. */
    private fun aiRepTimesRawMs(reportRawJson: String?, timeMapping: RecordingTimeMapping): List<Pair<Long, Long>> {
        if (reportRawJson.isNullOrBlank()) return emptyList()
        return GeminiContract.validateAndParseReport(reportRawJson, timeMapping).repTimes
            .map { it.rawStartMs to it.rawEndMs }
    }

    /** REP-AI-4: every valid rep time the AI review gave in raw recording time, even if its count slipped. */
    private fun aiUsableRepTimesRawMs(reportRawJson: String?, timeMapping: RecordingTimeMapping): List<Pair<Long, Long>> {
        if (reportRawJson.isNullOrBlank()) return emptyList()
        return GeminiContract.validateAndParseReport(reportRawJson, timeMapping).usableRepTimes
            .map { it.rawStartMs to it.rawEndMs }
    }

    /** Reads the raw `detected_variant` string from the set's latest non-rules-only AI review, or null. */
    private suspend fun aiDetectedVariantOf(setId: Long): String? {
        val raw = database.dao().getLatestAiReportForSet(setId)?.rawJson ?: return null
        return runCatching {
            (json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject)
                ?.get("detected_variant")
                ?.let { it as? kotlinx.serialization.json.JsonPrimitive }
                ?.takeIf { it.isString }
                ?.content
        }.getOrNull()
    }

    /** SQV-2: whether the set's latest AI review saw a box squat in the video. */
    private suspend fun aiReviewSawBox(setId: Long): Boolean =
        SquatVariantClassifier.parseModelVariant(aiDetectedVariantOf(setId), LiftType.BACK_SQUAT)?.isBoxSquat == true

    /**
     * VAR-3 (M_VAR1): applies [SquatVariantPolicy] against other saved Back Squat sets in the workout,
     * backfilling any unpinned earlier/adjacent matching set in the same consecutive run when confirmed.
     */
    private suspend fun reconcileSquatVariantWithWorkoutHistory(
        currentSetId: Long,
        currentRecordedAtMs: Long,
        currentVariant: LiftVariant,
        userPinnedVariant: Boolean,
        modelDetectedVariantRaw: String?,
        currentRecordingKey: String?,
        squatClassification: SquatClassificationResult?,
        thresholds: ThresholdConfig
    ): SquatVariantDecision {
        // Opt-in compatibility when both legacy phone auto-detect and immediate 1-set AI confirm are enabled.
        if (thresholds.phoneAutoDetectsSquatVariant && thresholds.aiSquatVariantConfirmSets <= 1) {
            val legacy = VariantReconciler.reconcile(
                liftType = LiftType.BACK_SQUAT,
                currentVariant = currentVariant,
                modelDetectedVariantRaw = modelDetectedVariantRaw,
                userPinnedVariant = userPinnedVariant,
                squatClassification = squatClassification
            )
            return SquatVariantDecision(
                finalVariant = legacy,
                suggestedVariant = null,
                backfillSetIds = emptyList()
            )
        }
        val dao = database.dao()
        val otherSquatSets = dao.getSetsForLift(LiftType.BACK_SQUAT.name)
            .filter { it.id != currentSetId }
            .map { s ->
                val storedVar = runCatching { LiftVariant.valueOf(s.variant) }
                    .getOrDefault(LiftVariant.HIGH_BAR)
                val aiNorm = SquatVariantClassifier.normalizeAiSquatVariant(aiDetectedVariantOf(s.id))
                SquatVariantHistoryRef(
                    setId = s.id,
                    recordedAtMs = s.createdAt,
                    storedVariant = storedVar,
                    variantUserSelected = s.variantUserSelected,
                    aiNormalizedVariant = aiNorm,
                    recordingKey = s.videoUri
                )
            }
        val decision = SquatVariantPolicy.decide(
            currentSetId = currentSetId,
            currentRecordedAtMs = currentRecordedAtMs,
            currentVariant = currentVariant,
            userPinnedVariant = userPinnedVariant,
            modelDetectedVariantRaw = modelDetectedVariantRaw,
            otherSquatSets = otherSquatSets,
            currentRecordingKey = currentRecordingKey,
            thresholds = thresholds
        )
        for (backfillId in decision.backfillSetIds) {
            dao.updateSetVariantAndSuggestion(
                setId = backfillId,
                variant = decision.finalVariant.name,
                userSelected = false,
                suggestedVariant = null
            )
            val prevSet = dao.getSetById(backfillId)
            val lmPath = prevSet?.landmarkFileUri
            if (!lmPath.isNullOrBlank()) {
                val lmFile = File(lmPath)
                if (lmFile.exists()) {
                    runCatching {
                        val stream = LandmarkStreamFile.fromJsonString(lmFile.readText())
                        lmFile.writeText(LandmarkStreamFile.toJsonString(stream.copy(variant = decision.finalVariant)))
                    }
                }
            }
        }
        return decision
    }

    /** CUE-10: the set's cue log as the live session stored it. It says which fault rows a spoken cue belongs to. */
    private suspend fun savedCueLogs(setId: Long): List<CueLogEntry> =
        database.dao().getCueLogsForSet(setId).map { log ->
            CueLogEntry(
                timestampMs = log.timestampMs,
                faultIdOrEvent = log.faultIdOrEvent,
                text = log.text,
                triggerValues = log.triggerValues,
                delivered = log.delivered,
                suppressedReason = log.suppressedReason,
                spoken = log.spoken
            )
        }

    /**
     * The landmark frames that belong to the set's stored clip. A stored clip that was cut shorter than the
     * landmark recording is analysed over its own time window only, so rep count and replay match 1:1.
     */
    private fun framesOfStoredClip(setEntity: SetEntity, stream: LandmarkStreamFile): List<PoseFrame> {
        val existingVideo = setEntity.videoUri?.let(::File)
        val storedMp4DurationMs: Long? = if (
            existingVideo != null &&
            existingVideo.exists() &&
            existingVideo.length() > 1024L &&
            existingVideo.nameWithoutExtension.endsWith("_trimmed")
        ) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(existingVideo.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            null
        }
        val allRawFrames = stream.frames.map { it.rawFrame }
        val maxTs = allRawFrames.lastOrNull()?.timestampMs ?: 0L
        val clipStartMs = setEntity.trimmedStartMs.coerceAtLeast(0L)
        return if (
            storedMp4DurationMs != null &&
            storedMp4DurationMs > 1_000L &&
            maxTs > clipStartMs + storedMp4DurationMs + 1_000L
        ) {
            allRawFrames.filter { it.timestampMs in clipStartMs..(clipStartMs + storedMp4DurationMs + 150L) }
                .ifEmpty { allRawFrames }
        } else {
            allRawFrames
        }
    }

    /** PLT-11 / CUE-7: what body tracking and the form rules give for a saved set. */
    private class SavedSetBodyAnalysis(
        val localized: LocalizedSetResult,
        val squatClassification: SquatClassificationResult?,
        val ohpClassification: OverheadPressClassificationResult?,
        val benchClassification: BenchClassificationResult?,
        val cameraViewAngle: CameraViewAngle,
        val baseline: PersonalBaseline?,
        val ruleEval: SetRuleEvaluation
    )

    /**
     * PLT-11 / CUE-7: body-tracking reps of a saved set and the form rules for them, with the camera view the set
     * was filmed from, the lifter's personal baseline and the box depth. An AI re-analysis and a re-measure from
     * the barbell plate both go through here, so measuring a set again never runs a check that the camera view
     * switched off (a side-view check on a set filmed at an angle or from behind).
     */
    private suspend fun analyseSavedSetBodyTracking(
        setId: Long,
        setEntity: SetEntity,
        liftType: LiftType,
        variant: LiftVariant,
        rawFrames: List<PoseFrame>,
        profileHeightCm: Double,
        settings: ModelAndAppSettings,
        thresholds: ThresholdConfig
    ): SavedSetBodyAnalysis {
        val dao = database.dao()
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = rawFrames,
            liftType = liftType,
            profileHeightCm = profileHeightCm,
            overrideScalePxPerCm = setEntity.scalePxPerCm,
            thresholds = thresholds
        )
        val segmentedReps = localized.stateMachineSnapshot.completedReps
        val squatCls = if (liftType == LiftType.BACK_SQUAT) {
            SquatVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                scalePxPerCm = localized.scalePxPerCm,
                fallbackVariant = SquatVariantClassifier.fallbackForRecheck(
                    variant,
                    setEntity.variantUserSelected,
                    aiSawBox = aiReviewSawBox(setId)
                ),
                thresholds = thresholds
            )
        } else null
        val ohpCls = if (liftType == LiftType.OVERHEAD_PRESS) {
            OverheadPressVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                fallbackVariant = variant,
                thresholds = thresholds
            )
        } else null
        val benchCls = if (liftType == LiftType.BENCH_PRESS) {
            BenchVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                fallbackVariant = if (setEntity.variantUserSelected) variant else LiftVariant.FLAT_BENCH,
                thresholds = thresholds
            )
        } else null
        val cameraViewAngle = squatCls?.cameraViewAngle
            ?: ohpCls?.cameraViewAngle
            ?: benchCls?.cameraViewAngle
            ?: SquatVariantClassifier.dominantViewAngle(
                frames = segmentedReps.flatMap { it.frames }.filter { it.numPosesDetected > 0 }
                    .ifEmpty { localized.smoothedFrames.filter { it.numPosesDetected > 0 } },
                thresholds = thresholds
            )
        val storedBaseline = dao.getLatestBaselineForLiftAndVariant(liftType.name, variant.name)
            ?: dao.getLatestBaselineForLift(liftType.name)
        val baseline = storedBaseline?.let { ent ->
            BaselineCalculator.toPersonalBaselineFromStored(
                liftType = liftType,
                variant = runCatching { LiftVariant.valueOf(ent.variant) }.getOrDefault(variant),
                startAnglesJson = ent.startAnglesJson,
                romCm = ent.romCm,
                referenceRepId = ent.referenceRepId
            )
        }
        val ruleEval = RulesEngine.evaluateSet(
            reps = segmentedReps,
            liftType = liftType,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = profileHeightCm,
            baseline = baseline,
            squatDepthMode = settings.squatDepthMode,
            thresholds = thresholds,
            variant = variant,
            cameraViewAngle = cameraViewAngle,
            estimatedBoxDepthBelowKneeCm = squatCls?.estimatedBoxDepthBelowKneeCm
        )

        return SavedSetBodyAnalysis(
            localized = localized,
            squatClassification = squatCls,
            ohpClassification = ohpCls,
            benchClassification = benchCls,
            cameraViewAngle = cameraViewAngle,
            baseline = baseline,
            ruleEval = ruleEval
        )
    }

    /**
     * FRG-1: the set's follow score over the raw camera frames from the first to the last rep the phone found
     * (the whole recording when it found none).
     */
    private fun followScoreOf(
        frames: List<PoseFrame>,
        liftType: LiftType,
        reps: List<SegmentedRep>,
        thresholds: ThresholdConfig
    ): FollowScore? = FollowScoreCalculator.compute(
        frames = frames,
        liftType = liftType,
        firstRepStartMs = reps.minOfOrNull { it.phaseTimestamps.repStartMs },
        lastRepEndMs = reps.maxOfOrNull { it.phaseTimestamps.repEndMs },
        thresholds = thresholds
    )

    /**
     * FB-1, FB-7, FB-8: after reps and reports are stored, records how the set was analyzed and why, and keeps
     * the latest AI review's labels (lift seen, rep times in raw recording time, lifter box) with the set.
     */
    private suspend fun recordAnalysisOutcome(
        setId: Long,
        onDeviceMeasuredReps: Int,
        onDeviceLifterLost: Boolean,
        sizeUnknown: Boolean,
        lifterSeen: Boolean,
        timeMapping: RecordingTimeMapping,
        followScore: FollowScore?,
        plateTracked: Boolean = false,
        /**
         * PLT-21: whether this pass followed the plate and left its count aside because it stood alone. Null when
         * the pass made no plate attempt (a re-check from the saved landmarks): the set then keeps what it says.
         */
        plateCountStoodAlone: Boolean? = null,
        /** PLT-22: whether the plate reached a frame edge during counted reps; null keeps existing stored reason. */
        plateEdgeClipped: Boolean? = null
    ) {
        val dao = database.dao()
        val set = dao.getSetById(setId) ?: return
        val selectedLift = runCatching { LiftType.valueOf(set.lift) }.getOrNull() ?: return
        val aiReport = dao.getLatestAiReportForSet(setId)
        val ai = aiReport?.let { GeminiContract.validateAndParseReport(it.rawJson, timeMapping) }
        val aiCount = ai?.report?.observedRepCount
        val keptMeasuredReps = dao.getRepsForSet(setId).count { it.counted }
        // Once the lift was relabelled or the lifter undid a relabel, the lift is settled.
        val liftSettled = set.filmedAsLift != null || set.liftRelabelUndone
        val verdict = SetTrustCheck.evaluate(
            selectedLift = selectedLift,
            measuredRepCount = onDeviceMeasuredReps,
            keptMeasuredRepCount = keptMeasuredReps,
            lifterLost = onDeviceLifterLost,
            sizeUnknown = sizeUnknown,
            lifterSeen = lifterSeen,
            aiReviewed = aiReport != null,
            aiObservedRepCount = aiCount,
            aiDetectedLift = if (liftSettled) null else ai?.detectedLift,
            plateTracked = plateTracked,
            plateCountStoodAlone = plateCountStoodAlone
                ?: (set.analysisReason == SetAnalysisReason.PLATE_COUNT_DIFFERS.name),
            plateEdgeClipped = plateEdgeClipped
                ?: (set.analysisReason == SetAnalysisReason.PLATE_EDGE_CLIPPED.name)
        )
        dao.updateSet(
            set.copy(
                analysisSource = verdict.source.name,
                analysisReason = verdict.reason.name,
                aiDetectedLift = ai?.detectedLift?.name,
                aiRepTimesJson = ai?.repTimes?.takeIf { it.isNotEmpty() }?.let { times ->
                    json.encodeToString(
                        ListSerializer(AiRepTime.serializer()),
                        times.map { AiRepTime(startMs = it.rawStartMs, endMs = it.rawEndMs) }
                    )
                },
                aiLifterBoxJson = ai?.lifterBox?.let { json.encodeToString(LifterBoxDto.serializer(), it) },
                followScoreJson = followScore?.let(FollowScoreCalculator::encode) ?: set.followScoreJson
            )
        )
    }

    /**
     * FB-4: when the latest AI review saw a different lift from the one the set was filmed as, relabels the set,
     * re-runs the on-device analysis as that lift from the saved landmarks (no upload) and requests one new AI
     * review for it. Done at most once per set, and never after the lifter undid a relabel. Returns whether
     * the set was relabelled.
     */
    suspend fun correctLiftIfPending(setId: Long): Boolean {
        val dao = database.dao()
        val set = dao.getSetById(setId) ?: return false
        if (set.analysisReason != SetAnalysisReason.DIFFERENT_LIFT.name) return false
        if (set.filmedAsLift != null || set.liftRelabelUndone) return false
        val detected = set.aiDetectedLift?.let { runCatching { LiftType.valueOf(it) }.getOrNull() } ?: return false
        if (detected.name == set.lift) return false
        dao.updateSet(
            set.copy(
                lift = detected.name,
                variant = SetProcessingRequest.defaultVariantFor(detected).name,
                variantUserSelected = false,
                filmedAsLift = set.lift,
                countOnlyReps = 0
            )
        )
        runCatching { repairSetSegmentationFromLandmarks(setId, allowAiReanalysis = false) }
        runCatching { reanalyzeExistingSet(setId, mode = DebriefMode.DEEP, trigger = AiReviewTrigger.LIFT_CORRECTED) }
        return true
    }

    /**
     * FB-4: puts back the lift the set was filmed as and re-runs the on-device analysis for it. The lift is not
     * changed again afterwards. Returns false when the set was never relabelled.
     */
    suspend fun undoLiftRelabel(setId: Long): Boolean {
        val dao = database.dao()
        val set = dao.getSetById(setId) ?: return false
        val original = set.filmedAsLift?.let { runCatching { LiftType.valueOf(it) }.getOrNull() } ?: return false
        dao.updateSet(
            set.copy(
                lift = original.name,
                variant = SetProcessingRequest.defaultVariantFor(original).name,
                variantUserSelected = false,
                filmedAsLift = null,
                liftRelabelUndone = true,
                countOnlyReps = 0
            )
        )
        runCatching { repairSetSegmentationFromLandmarks(setId, allowAiReanalysis = false) }
        return true
    }

    private suspend fun reanalyzeExistingSetUnguarded(
        setId: Long,
        mode: DebriefMode,
        overrideModelId: String?,
        overrideSamplingFps: Int?,
        overrideVideoResolution: MediaResolution?,
        overrideThinkingLevel: ThinkingLevel?,
        overrideAgenticMode: Boolean?,
        customPromptAddendum: String?,
        trigger: String,
        onStreamingSummary: (String) -> Unit
    ): CoachReportEntity? = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val setEntity = dao.getSetById(setId) ?: return@withContext null
        val client = geminiClient ?: return@withContext null
        val settings = settingsRepository?.getAppSettings() ?: ModelAndAppSettings()
        val thresholds = settingsRepository?.getThresholds() ?: ThresholdConfig.DEFAULTS
        val profile = dao.getPrimaryLifterProfile()

        val landmarkPath = setEntity.landmarkFileUri ?: return@withContext null
        val landmarkFile = File(landmarkPath)
        if (!landmarkFile.exists()) return@withContext null
        val stream = LandmarkStreamFile.fromJsonString(landmarkFile.readText())

        val liftType = runCatching { LiftType.valueOf(setEntity.lift) }.getOrDefault(stream.liftType)
        val variant = runCatching { LiftVariant.valueOf(setEntity.variant) }.getOrDefault(stream.variant)
        val units = if (setEntity.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG

        val rawFrames = framesOfStoredClip(setEntity, stream)
        // PLT-11 / CUE-7: body tracking and the form rules of a saved set are worked out in one place; measuring
        // the set again from the plate (trackPlateForExistingSet) uses the same function.
        val bodyAnalysis = analyseSavedSetBodyTracking(
            setId = setId,
            setEntity = setEntity,
            liftType = liftType,
            variant = variant,
            rawFrames = rawFrames,
            profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
            settings = settings,
            thresholds = thresholds
        )
        val localized = bodyAnalysis.localized
        val segmentedReps = localized.stateMachineSnapshot.completedReps
        val reanalyzeSquatCls = bodyAnalysis.squatClassification
        val reanalyzeOhpCls = bodyAnalysis.ohpClassification
        val reanalyzeBenchCls = bodyAnalysis.benchClassification
        val cameraViewAngle = bodyAnalysis.cameraViewAngle
        val effectiveBaseline = bodyAnalysis.baseline
        val ruleEval = bodyAnalysis.ruleEval

        val storedClipDurationMs = max(1000L, setEntity.trimmedEndMs - setEntity.trimmedStartMs)
        val timeMapping = RecordingTimeMapping(
            actualSyncTrimStartMs = setEntity.trimmedStartMs,
            storedClipDurationMs = storedClipDurationMs,
            restCompressionTable = RestCompressionTable.identity(storedClipDurationMs)
        )

        val followScore = followScoreOf(rawFrames, liftType, segmentedReps, thresholds)
        val poseFpsStats = runCatching {
            json.decodeFromString(PoseFpsStats.serializer(), setEntity.poseFpsStatsJson)
        }.getOrDefault(PoseFpsStats(30.0, 27.0))

        val kinematicPayload = KinematicJsonBuilder.buildPayload(
            liftType = liftType,
            variant = variant,
            load = setEntity.load,
            units = units,
            nearSide = localized.nearSide,
            cameraFollow = followScore,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = poseFpsStats,
            segmentedReps = segmentedReps,
            ruleEvaluation = ruleEval,
            timeMapping = timeMapping,
            thresholds = thresholds,
            variantUserSelected = setEntity.variantUserSelected
        )
        val kinematicJson = KinematicJsonBuilder.buildDebriefJsonString(kinematicPayload, thresholds)

        val videoFile = (setEntity.proxyVideoUri ?: setEntity.videoUri)?.let(::File)
            ?.takeIf { it.exists() }
            ?: File(context.filesDir, "reanalyze_placeholder_$setId.mp4").also {
                VideoProcessor.writeSyntheticTestMp4IfNeeded(it)
            }

        val bodyRepTimestamps = segmentedReps.filter { it.counted && !it.isFailedRep }
            .map { it.repNumber to it.phaseTimestamps }
        // GEM-3 / DPT-6 (M_DEPTH3): on plate-tracked sets (e.g. side squats occluded behind a 45 cm plate),
        // use the stored plate rep timestamps when body tracking missed reps so every rep gets a sharp bottom still.
        val savedPlateReps = if (setEntity.analysisSource == SetAnalysisSource.PLATE_TRACKED.name) {
            dao.getRepsForSet(setId).filter { it.counted }
        } else emptyList()
        val storedPlateTimestamps = savedPlateReps.mapNotNull { rep ->
            runCatching {
                rep.repIndex to json.decodeFromString(PhaseTimestamps.serializer(), rep.phaseTimestampsJson)
            }.getOrNull()
        }
        val repTimestamps = if (storedPlateTimestamps.size > bodyRepTimestamps.size) {
            storedPlateTimestamps
        } else bodyRepTimestamps
        val phaseStills = VideoProcessor.extractPhaseStillsForReps(
            videoFile = setEntity.videoUri?.let(::File),
            repTimestamps = repTimestamps,
            poseFrames = localized.smoothedFrames,
            clipOriginRawMs = setEntity.trimmedStartMs.coerceAtLeast(0L)
        )

        val activeSec = (timeMapping.sentDurationMs / 1000.0).coerceIn(1.0, ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC)
        val fps = overrideSamplingFps ?: settings.effectiveSamplingFps(activeSec)
        val modelId = overrideModelId ?: if (mode == DebriefMode.FLASH) settings.flashModelId else settings.debriefModelId
        val videoRes = overrideVideoResolution ?: if (mode == DebriefMode.DEEP && overrideThinkingLevel == ThinkingLevel.MEDIUM) {
            MediaResolution.HIGH
        } else {
            settings.videoMediaResolution
        }
        val thinking = overrideThinkingLevel ?: settings.thinkingLevel
        val agentic = overrideAgenticMode ?: settings.agenticVideoMode

        // S2S-1 / S2S-2: the set this one is compared with. The rule looks only at sets recorded before this
        // one, so re-reviewing an older set never compares it with a later one.
        val previousSet = previousSetContextFor(
            current = setEntity.toRecordedSetRef().copy(lift = liftType.name, variant = variant.name),
            thresholds = thresholds
        )

        val estimator = CostEstimator(settings.tokenCalibrationMultiplier)
        val estimate = estimator.estimateDebriefCost(
            clipDurationSec = activeSec,
            sampledFps = fps,
            videoResolution = videoRes,
            keyframeCount = phaseStills.size,
            keyframeResolution = settings.keyframeMediaResolution,
            thinkingLevel = thinking,
            modelId = modelId
        )

        val req = DebriefRequest(
            setId = setId,
            liftType = liftType,
            mode = mode,
            modelId = modelId,
            samplingFps = fps,
            videoMediaResolution = videoRes,
            keyframeMediaResolution = settings.keyframeMediaResolution,
            thinkingLevel = thinking,
            agenticVideoMode = agentic,
            trimmedVideoFile = videoFile,
            phaseStills = phaseStills,
            kinematicPayload = kinematicPayload,
            kinematicJson = kinematicJson,
            timeMapping = timeMapping,
            ruleEvaluation = ruleEval,
            segmentedReps = segmentedReps,
            lifterHeightCm = profile?.heightCm ?: stream.profileHeightCm,
            lifterExperienceLevel = profile?.experienceLevel ?: "INTERMEDIATE",
            lifterCoachNotes = profile?.coachNotes.orEmpty(),
            previousSet = previousSet,
            customPromptAddendum = customPromptAddendum,
            squatDepth = SquatDepthContext.forSet(liftType, settings.squatDepthMode, thresholds),
            countOnlyRepCount = localized.countOnlyReps?.repCount ?: 0,
            countOnlyLostTrackingFraction = localized.countOnlyReps?.lostTrackingFraction,
            filesApiMinFileMb = thresholds.gemFilesApiMinFileMb,
            maxPhaseStills = thresholds.maxPhaseStills,
            deferRulesOnlySummary = savedPlateReps.isNotEmpty(),
            deprioritizedFaultIds = recentDeprioritizedFaultsForLift(liftType, thresholds, clock.nowMs()),
            calibratedHybridPrompt = thresholds.calibratedHybridPromptEnabled
        )

        val resp = client.generateDebrief(req, onStreamingSummary)
        val nowMs = clock.nowMs()
        val actualCost = if (resp.usedGemini && resp.usageMetadata.promptTokenCount > 0) {
            estimator.calculateActualCostUsd(resp.modelUsed, resp.usageMetadata)
        } else if (resp.usedGemini) {
            estimate.estimatedCostUsd
        } else 0.0

        var effectiveReps = segmentedReps
        var effectiveCountOnlyReps = localized.countOnlyReps?.repCount ?: 0
        // S2S-2: a comparison is kept only when the request described a previous set.
        var effectiveReport = PreviousSetComparison.keepOnlyWhenGrounded(resp.report, previousSet)
        var effectiveRawJson = if (effectiveReport === resp.report) {
            resp.rawResponseJson
        } else {
            json.encodeToString(CoachReportDto.serializer(), effectiveReport)
        }
        var effectiveValidatedIssues = resp.validatedIssues
        var plateTracked = false
        var plateCountStoodAlone = false
        var plateEdgeClipped = false
        var plateAnchorJson: String? = setEntity.aiPlateBoxJson

        if (resp.usedGemini) {
            estimator.calibrateWithActualUsage(estimate.totalInputTokens, resp.usageMetadata)
            settingsRepository?.recordDetailedGeminiUsage(
                entry = UsageLedgerEntry(
                    setId = setId,
                    sessionId = setEntity.sessionId,
                    timestampMs = nowMs,
                    modelId = resp.modelUsed,
                    mode = mode.name.lowercase(),
                    estimatedInputTokens = estimate.totalInputTokens,
                    promptTokens = resp.usageMetadata.promptTokenCount.takeIf { it > 0 } ?: estimate.totalInputTokens,
                    candidatesTokens = resp.usageMetadata.candidatesTokenCount,
                    thoughtsTokens = resp.usageMetadata.thoughtsTokenCount,
                    cachedTokens = resp.usageMetadata.cachedContentTokenCount,
                    costUsd = actualCost,
                    timeToSummaryMs = resp.timeToSummaryMs,
                    latencyMs = resp.totalLatencyMs,
                    trigger = trigger,
                    attempts = resp.retryCount + 1,
                    attemptMs = resp.attemptDurationsMs
                ),
                calibratedMultiplier = estimator.currentCalibrationMultiplier()
            )
            // A variation the lifter picked ("Change variation" or setup pin) is never overridden by the AI review
            var reanalyzedSuggestion: String? = null
            val reanalyzedVariant = if (setEntity.variantUserSelected) {
                variant
            } else if (liftType == LiftType.BACK_SQUAT) {
                val decision = reconcileSquatVariantWithWorkoutHistory(
                    currentSetId = setId,
                    currentRecordedAtMs = setEntity.createdAt,
                    currentVariant = variant,
                    userPinnedVariant = false,
                    modelDetectedVariantRaw = resp.report.detectedVariant,
                    currentRecordingKey = setEntity.videoUri,
                    squatClassification = reanalyzeSquatCls,
                    thresholds = thresholds
                )
                reanalyzedSuggestion = decision.suggestedVariant?.name
                decision.finalVariant
            } else {
                VariantReconciler.reconcile(
                    liftType = liftType,
                    currentVariant = VariantReconciler.fromTopStarts(
                        liftType, variant, setEntity.variantUserSelected, segmentedReps, thresholds
                    ),
                    modelDetectedVariantRaw = resp.report.detectedVariant,
                    userPinnedVariant = false,
                    squatClassification = reanalyzeSquatCls,
                    ohpClassification = reanalyzeOhpCls,
                    benchClassification = reanalyzeBenchCls
                )
            }
            val repReconciled = RepCountReconciler.reconcile(
                segmentedReps = segmentedReps,
                existingCountOnlyReps = effectiveCountOnlyReps,
                feedback = RepCountReconciler.extractFeedback(effectiveReport),
                thresholds = thresholds,
                aiRepTimesRawMs = aiRepTimesRawMs(effectiveRawJson, timeMapping),
                aiTimedRepsRawMs = aiUsableRepTimesRawMs(effectiveRawJson, timeMapping)
            )
            val storedReps = dao.getRepsForSet(setId)
            val existingMeasuredCount = storedReps.count { it.counted }
            val targetMeasuredCount = repReconciled.keptMeasuredReps.count { it.counted && !it.isFailedRep }
            // DPT-1 / M_CUE2: a squat set reviewed again follows the squat phone-check switches now in force.
            // Its reps are written again when any of depth (SQ-1), heels (SQ-4), or top lockout (SQ-6) was stored
            // under the opposite switch state. A plate-measured set is left to the plate step below.
            val squatRuleChanged = liftType == LiftType.BACK_SQUAT &&
                setEntity.analysisSource != SetAnalysisSource.PLATE_TRACKED.name &&
                storedReps.any { rep ->
                    rep.counted && (
                        rep.notEvaluatedJson.contains("\"${SquatDepthNotMeasured.STORED_ENTRY}\"") == thresholds.phoneMeasuresSquatDepth ||
                            rep.notEvaluatedJson.contains("\"${SquatHeelsNotMeasured.STORED_ENTRY}\"") == thresholds.phoneMeasuresSquatHeels ||
                            rep.notEvaluatedJson.contains("\"${SquatLockoutNotMeasured.STORED_ENTRY}\"") == thresholds.phoneMeasuresSquatLockout
                        )
                }
            val shouldSyncReps = repReconciled.wasAdjusted ||
                existingMeasuredCount != targetMeasuredCount ||
                setEntity.countOnlyReps != repReconciled.countOnlyReps ||
                squatRuleChanged

            if (repReconciled.wasAdjusted) {
                effectiveReps = repReconciled.keptMeasuredReps
                effectiveCountOnlyReps = repReconciled.countOnlyReps
                val remappedIssues = if (repReconciled.outcome == RepCountReconciliationOutcome.DROPPED_FALSE_REPS) {
                    RepCountReconciler.remapIssueReps(effectiveReport.issues, repReconciled)
                } else {
                    effectiveReport.issues
                }
                val resolvedNote = effectiveReport.repCountNote?.trim()?.takeIf { it.isNotBlank() }
                    ?: repReconciled.note
                effectiveReport = effectiveReport.copy(
                    issues = remappedIssues,
                    repCountNote = resolvedNote
                )
                effectiveRawJson = json.encodeToString(CoachReportDto.serializer(), effectiveReport)
                effectiveValidatedIssues = GeminiContract.validateAndParseReport(
                    effectiveRawJson,
                    timeMapping
                ).validatedIssues
            }

            var syncedRuleEvalForPlate = ruleEval
            var syncedKinematicForPlate = kinematicPayload
            if (shouldSyncReps) {
                dao.deleteRepsForSet(setId)
                if (effectiveReps.isNotEmpty()) {
                    val syncedRuleEval = if (repReconciled.wasAdjusted || reanalyzedVariant != variant) {
                        RulesEngine.evaluateSet(
                            reps = effectiveReps,
                            liftType = liftType,
                            nearSide = localized.nearSide,
                            scalePxPerCm = localized.scalePxPerCm,
                            profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
                            baseline = effectiveBaseline,
                            squatDepthMode = settings.squatDepthMode,
                            thresholds = thresholds,
                            variant = reanalyzedVariant,
                            cameraViewAngle = cameraViewAngle,
                            estimatedBoxDepthBelowKneeCm = reanalyzeSquatCls?.estimatedBoxDepthBelowKneeCm
                        )
                    } else {
                        ruleEval
                    }
                    val syncedKinematic = if (repReconciled.wasAdjusted || reanalyzedVariant != variant) {
                        KinematicJsonBuilder.buildPayload(
                            liftType = liftType,
                            variant = reanalyzedVariant,
                            load = setEntity.load,
                            units = units,
                            nearSide = localized.nearSide,
                            cameraFollow = followScore,
                            scalePxPerCm = localized.scalePxPerCm,
                            poseFpsStats = poseFpsStats,
                            segmentedReps = effectiveReps,
                            ruleEvaluation = syncedRuleEval,
                            timeMapping = timeMapping,
                            thresholds = thresholds,
                            variantUserSelected = setEntity.variantUserSelected
                        )
                    } else {
                        kinematicPayload
                    }
                    syncedRuleEvalForPlate = syncedRuleEval
                    syncedKinematicForPlate = syncedKinematic
                    persistRepsAndFaults(
                        setId = setId,
                        reps = effectiveReps,
                        ruleEval = syncedRuleEval,
                        kinematicPayload = syncedKinematic,
                        // CUE-10: the live session's cue log says which fault rows a spoken cue belongs to
                        cueLogs = savedCueLogs(setId)
                    )
                }
            }

            // PLT-1..PLT-5, PLT-9..PLT-16: Primary barbell plate measurement + pure plate-wave segmentation
            val parsedAi = GeminiContract.validateAndParseReport(effectiveRawJson, timeMapping)
            val liftSettled = setEntity.filmedAsLift != null || setEntity.liftRelabelUndone
            val wrongLiftPending = !liftSettled && parsedAi.detectedLift != null && parsedAi.detectedLift != liftType
            val aiRepsHint = parsedAi.usableRepTimes.map { AiRepTime(it.rawStartMs, it.rawEndMs) }
            if (!wrongLiftPending) {
                val trackVideo = setEntity.videoUri?.let(::File)?.takeIf { it.exists() } ?: videoFile
                val (poseScaleNormPerCm, poseSizeReliable) = computePoseScaleHint(
                    frames = rawFrames,
                    liftType = liftType,
                    scalePxPerCm = localized.scalePxPerCm,
                    countOnlyReps = localized.countOnlyReps,
                    thresholds = thresholds
                )
                val attempt = tryPlateTrackAndPersist(
                    setId = setId,
                    sessionId = setEntity.sessionId,
                    liftType = liftType,
                    videoFile = trackVideo,
                    clipOriginRawMs = setEntity.trimmedStartMs.coerceAtLeast(0L),
                    timeMapping = timeMapping,
                    aiRepTimesRaw = aiRepsHint,
                    cachedAnchorJson = setEntity.aiPlateBoxJson,
                    settings = settings,
                    thresholds = thresholds,
                    existingPoseReps = effectiveReps,
                    existingRuleEval = syncedRuleEvalForPlate,
                    existingKinematicPayload = syncedKinematicForPlate,
                    existingCueLogs = savedCueLogs(setId),
                    nowMs = nowMs,
                    poseScaleNormPerCm = poseScaleNormPerCm,
                    poseSizeReliable = poseSizeReliable,
                    allowCloudLocator = settings.plateDetectionMode != PlateDetectionMode.OFFLINE_ONLY,
                    lifterFrames = rawFrames,
                    // PLT-21: the plate's count is held against the body's reps and the AI review's count
                    aiObservedRepCount = effectiveReport.observedRepCount
                )
                // Even a successful AI review may fail to find the plate again. If neither pass
                // replaced the stored rows, they still represent the original plate measurement.
                plateEdgeClipped = attempt.plateEdgeClipped
                plateTracked = if (plateEdgeClipped) {
                    false
                } else {
                    attempt.succeeded || (!shouldSyncReps && savedPlateReps.isNotEmpty())
                }
                plateAnchorJson = attempt.anchorJson ?: plateAnchorJson
                // PLT-21: the set says so only when the reps it now holds are the body's: they were written again
                // above, or the set was not plate-measured before. A plate-measured set whose stored count equals
                // the body's keeps its stored plate reps, as when the plate is not found again.
                plateCountStoodAlone = !plateEdgeClipped && attempt.plateCountStoodAlone &&
                    (shouldSyncReps || setEntity.analysisSource != SetAnalysisSource.PLATE_TRACKED.name)
                if (plateTracked) {
                    effectiveCountOnlyReps = 0
                } else if (plateEdgeClipped) {
                    effectiveCountOnlyReps = attempt.plateRepCount
                }
            }

            dao.updateSet(
                setEntity.copy(
                    status = "analyzed",
                    variant = reanalyzedVariant.name,
                    countOnlyReps = effectiveCountOnlyReps,
                    aiPlateBoxJson = plateAnchorJson,
                    aiSuggestedVariant = reanalyzedSuggestion
                )
            )
        }

        // PLT-7 / GEM-4: a failed review has no new measurements. The client's fallback only
        // knows the body count; use the saved plate count for both speech and the stored report.
        if (!resp.usedGemini && savedPlateReps.isNotEmpty()) {
            effectiveReport = RulesOnlyReportBuilder.withPlateMeasurement(
                effectiveReport, liftType, savedPlateReps.size, bodyRepTimestamps.size
            )
            effectiveRawJson = json.encodeToString(CoachReportDto.serializer(), effectiveReport)
            onStreamingSummary(effectiveReport.summary)
        }

        val newReport = CoachReportEntity(
            setId = setId,
            model = resp.modelUsed,
            mode = if (resp.usedGemini) mode.name.lowercase() else "rules_only",
            requestTokenEstimate = estimate.totalInputTokens,
            promptTokenCount = resp.usageMetadata.promptTokenCount,
            candidatesTokenCount = resp.usageMetadata.candidatesTokenCount,
            thoughtsTokenCount = resp.usageMetadata.thoughtsTokenCount,
            cachedTokenCount = resp.usageMetadata.cachedContentTokenCount,
            actualCostUsd = actualCost,
            latencyMs = resp.totalLatencyMs,
            timeToSummaryMs = resp.timeToSummaryMs,
            rawJson = effectiveRawJson,
            schemaFailedRawOutput = resp.schemaFailedRawOutput,
            summary = effectiveReport.summary,
            issuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), effectiveReport.issues),
            positivesJson = json.encodeToString(ListSerializer(String.serializer()), effectiveReport.positives),
            nextSetFocus = effectiveReport.nextSetFocus,
            safetyFlag = effectiveReport.safetyFlag,
            disagreementNotes = effectiveReport.disagreementWithMeasurements,
            cameraFeedback = effectiveReport.cameraFeedback,
            createdAt = nowMs,
            // S2S-4: only an AI review is compared with anything
            comparedWithSetId = if (resp.usedGemini) previousSet?.setId else null
        )
        val reportId = dao.insertCoachReport(newReport)
        // Keep the previous source and PLT-21 verdict on failure. A saved box alone does not
        // prove that the plate was accepted, and a failed request never ran a fresh plate vote.
        if (resp.usedGemini) {
            recordAnalysisOutcome(
                setId = setId,
                onDeviceMeasuredReps = localized.stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep },
                onDeviceLifterLost = localized.countOnlyReps != null,
                sizeUnknown = localized.countOnlyReps?.sizeNotJudged == true,
                lifterSeen = localized.smoothedFrames.any { it.numPosesDetected > 0 },
                timeMapping = timeMapping,
                followScore = followScore,
                plateTracked = plateTracked,
                plateCountStoodAlone = plateCountStoodAlone,
                plateEdgeClipped = plateEdgeClipped
            )
        }
        cutAndPersistIssueSnippets(
            reportId = reportId,
            validatedIssues = effectiveValidatedIssues,
            timeMapping = timeMapping,
            trimmedFile = setEntity.videoUri?.let(::File) ?: videoFile,
            baseName = "set_${setId}_r${reportId}",
            smoothedFrames = localized.smoothedFrames,
            segmentedReps = effectiveReps,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
            thresholds = thresholds,
            cameraViewAngle = cameraViewAngle,
            baselineBackAngleDeg = effectiveBaseline?.startBackAngleDeg
        )
        dao.getLatestReportForSet(setId)
    }

    private suspend fun cutAndPersistIssueSnippets(
        reportId: Long,
        validatedIssues: List<ValidatedIssue>,
        timeMapping: RecordingTimeMapping,
        trimmedFile: File,
        baseName: String,
        smoothedFrames: List<PoseFrame>,
        segmentedReps: List<com.example.formcoach.core.state.SegmentedRep>,
        nearSide: com.example.formcoach.core.pose.BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        thresholds: ThresholdConfig,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE,
        baselineBackAngleDeg: Double? = null
    ): List<SnippetEntity> {
        val dao = database.dao()
        val paddingMs = (thresholds.snippetPaddingSec * 1000.0).toLong().coerceAtLeast(0L)
        val snippetEntities = mutableListOf<SnippetEntity>()
        for ((idx, issue) in validatedIssues.withIndex()) {
            val targetRep = segmentedReps.firstOrNull { it.repNumber in issue.issue.reps }
                ?: segmentedReps.firstOrNull()
            val firstRange = issue.convertedRawTimestampRanges.firstOrNull()
            val repStartFallback = targetRep?.phaseTimestamps?.repStartMs ?: timeMapping.actualSyncTrimStartMs
            val repEndFallback = targetRep?.phaseTimestamps?.repEndMs ?: (repStartFallback + 2500L)
            val window = timeMapping.computeSnippetWindow(
                issueRawStartMs = firstRange?.rawStartMs ?: repStartFallback,
                issueRawEndMs = firstRange?.rawEndMs ?: repEndFallback,
                paddingMs = paddingMs
            )
            val snippetFile = File(
                trimmedFile.parentFile ?: context.filesDir,
                "${baseName}_snippet_${idx + 1}.mp4"
            )
            VideoProcessor.cutSnippetForIssue(
                context = context,
                sourceVideoFile = trimmedFile,
                outputSnippetFile = snippetFile,
                window = window,
                sourceIsStoredTrimmedClip = true
            )
            val faultInstantRawMs = selectPeakFaultTimestampRawMs(
                faultId = issue.issue.id,
                targetRep = targetRep,
                window = window
            )
            val midFrame = smoothedFrames.minByOrNull { kotlin.math.abs(it.timestampMs - faultInstantRawMs) }
                ?: targetRep?.frames?.firstOrNull()
            val overlayJson = if (midFrame != null) {
                val spec = FaultEvidenceCalculator.compute(
                    faultId = issue.issue.id,
                    currentFrame = midFrame,
                    nearSide = nearSide,
                    scalePxPerCm = scalePxPerCm,
                    profileHeightCm = profileHeightCm,
                    thresholds = thresholds,
                    rep = targetRep,
                    baselineBackAngleDeg = baselineBackAngleDeg,
                    issueTitle = issue.issue.title,
                    whatISee = issue.issue.whatISee,
                    confidence = issue.issue.confidence,
                    cameraViewAngle = cameraViewAngle
                )
                json.encodeToString(FaultEvidenceOverlaySpec.serializer(), spec)
            } else {
                """{"faultId":"${issue.issue.id}","title":"${issue.issue.title}"}"""
            }

            snippetEntities += SnippetEntity(
                reportId = reportId,
                issueFaultId = issue.issue.id,
                repIndicesJson = issue.issue.reps.toString(),
                startTsRawMs = window.rawStartMs,
                endTsRawMs = window.rawEndMs,
                fileUri = snippetFile.absolutePath,
                overlayConfigJson = overlayJson
            )
        }
        if (snippetEntities.isNotEmpty()) {
            dao.insertSnippets(snippetEntities)
        }
        return dao.getSnippetsForReport(reportId)
    }

    /**
     * Selects the exact biomechanical instant within a rep where the given fault occurs
     * (e.g. 30% into concentric pull off the floor for DL-7 early hip rise, bottom for SQ-1,
     * lockout for DL-9/DL-10) rather than an arbitrary midpoint of the whole clip.
     */
    private fun selectPeakFaultTimestampRawMs(
        faultId: String,
        targetRep: com.example.formcoach.core.state.SegmentedRep?,
        window: com.example.formcoach.core.time.SnippetWindow
    ): Long {
        val pt = targetRep?.phaseTimestamps ?: return (window.rawStartMs + window.rawEndMs) / 2L
        return when (faultId.trim().uppercase()) {
            "DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "OP-4", "OP-6", "BP-6" ->
                pt.repStartMs
            "OP-5" ->
                pt.concentricStartMs
            "OP-2" ->
                pt.midPointMs
            "OP-1" -> {
                val concSpan = (pt.lockoutMs - pt.concentricStartMs).coerceAtLeast(200L)
                pt.concentricStartMs + (concSpan * 60L) / 100L
            }
            "BP-4" -> {
                val concSpan = (pt.lockoutMs - pt.concentricStartMs).coerceAtLeast(200L)
                pt.concentricStartMs + (concSpan * 50L) / 100L
            }
            "DL-7", "SQ-2" -> {
                val firstPullSpan = (pt.midPointMs - pt.concentricStartMs).coerceAtLeast(180L)
                pt.concentricStartMs + (firstPullSpan * 40L) / 100L
            }
            "SQ-1", "SQ-4", "SQ-5", "SQ-7", "SQ-8", "SQ-9", "SQ-11", "SQ-12", "BP-1", "BP-2", "BP-5" ->
                pt.bottomMs ?: pt.midPointMs
            "SQ-3" -> {
                val concSpan = (pt.lockoutMs - pt.concentricStartMs).coerceAtLeast(200L)
                pt.concentricStartMs + (concSpan * 35L) / 100L
            }
            "DL-9", "DL-10", "SQ-6", "BP-3", "BP-7", "BP-8", "OP-3", "OP-8" ->
                pt.lockoutMs
            "DL-11" -> {
                val eccSpan = (pt.repEndMs - pt.eccentricStartMs).coerceAtLeast(200L)
                pt.eccentricStartMs + (eccSpan * 35L) / 100L
            }
            else -> {
                val concSpan = (pt.lockoutMs - pt.concentricStartMs).coerceAtLeast(200L)
                pt.concentricStartMs + concSpan / 2L
            }
        }
    }

    /**
     * Re-runs deterministic localization, rep segmentation, rules evaluation, and snippet cutting
     * on an existing set whose `*_landmarks.json` is stored on disk (e.g. repairing a set affected
     * by an earlier timestamp-origin glitch or tight-framing false 0-rep count).
     */
    suspend fun repairSetSegmentationFromLandmarks(
        setId: Long,
        allowAiReanalysis: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val setEntity = dao.getSetById(setId) ?: return@withContext false
        val landmarkPath = setEntity.landmarkFileUri ?: return@withContext false
        val landmarkFile = File(landmarkPath)
        if (!landmarkFile.exists()) return@withContext false

        val stream = runCatching { LandmarkStreamFile.fromJsonString(landmarkFile.readText()) }.getOrNull()
            ?: return@withContext false
        val liftType = runCatching { LiftType.valueOf(setEntity.lift) }.getOrDefault(stream.liftType)
        val variant = runCatching { LiftVariant.valueOf(setEntity.variant) }.getOrDefault(stream.variant)
        val units = if (setEntity.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
        val thresholds = settingsRepository?.getThresholds() ?: ThresholdConfig.DEFAULTS
        val settings = settingsRepository?.getAppSettings() ?: ModelAndAppSettings()
        val profile = dao.getPrimaryLifterProfile()
        val heightCm = profile?.heightCm ?: stream.profileHeightCm

        val existingVideoFile = setEntity.videoUri?.let(::File)
        val actualStoredVideoDurationMs: Long? = if (
            existingVideoFile != null &&
            existingVideoFile.exists() &&
            existingVideoFile.length() > 1024L &&
            existingVideoFile.nameWithoutExtension.endsWith("_trimmed")
        ) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(existingVideoFile.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            null
        }

        // Older builds overwrote `rawFrame` with already-smoothed landmarks on every repair, so each later pass
        // re-smoothed the trajectory (lagging & flattening speeds). When a stream is detected as fully overwritten
        // and the full set video is still on the phone, re-run the offline pose pass on the video to recover raw data.
        val overwrittenFrameCount = stream.frames.count { it.rawFrame.imageLandmarks == it.smoothedFrame.imageLandmarks }
        val streamLooksOverwritten = stream.frames.size >= MIN_FRAMES_FOR_RAW_RECOVERY &&
            overwrittenFrameCount >= (stream.frames.size * OVERWRITTEN_RAW_FRACTION).toInt()
        val recoveredVideoFrames: List<PoseFrame>? = if (
            streamLooksOverwritten &&
            existingVideoFile != null && existingVideoFile.exists() && existingVideoFile.length() > 32_768L &&
            setEntity.trimmedStartMs <= 150L
        ) {
            decodeVideoFramesOffline(existingVideoFile, thresholds = thresholds)
                .takeIf { it.count { f -> f.numPosesDetected > 0 } >= MIN_FRAMES_FOR_RAW_RECOVERY }
                ?.map { f -> f.copy(timestampMs = f.timestampMs + setEntity.trimmedStartMs.coerceAtLeast(0L)) }
        } else {
            null
        }
        var rawStreamFrames = recoveredVideoFrames ?: stream.frames.map { it.rawFrame }
        val maxStreamTs = rawStreamFrames.lastOrNull()?.timestampMs ?: 0L
        val alreadyClippedStartMs = setEntity.trimmedStartMs.coerceAtLeast(0L)
        var framesMatchingStoredVideo = if (
            actualStoredVideoDurationMs != null &&
            actualStoredVideoDurationMs > 1_000L &&
            maxStreamTs > alreadyClippedStartMs + actualStoredVideoDurationMs + 1_000L
        ) {
            // Stored MP4 was previously clipped shorter than the raw landmark recording:
            // segment over the exact time window present in the stored MP4 so rep count & replay match 1:1.
            val windowEndMs = alreadyClippedStartMs + actualStoredVideoDurationMs + 150L
            rawStreamFrames.filter { it.timestampMs in alreadyClippedStartMs..windowEndMs }
                .ifEmpty { rawStreamFrames }
        } else {
            rawStreamFrames
        }

        var localized = SetLocalizer.localizeAndSegment(
            rawFrames = framesMatchingStoredVideo,
            liftType = liftType,
            profileHeightCm = heightCm,
            thresholds = thresholds
        )

        // Upright ±90° orientation-normalized recovery for horizontal bench sets where LIVE_STREAM lost its ROI
        val storedPoseFrac = if (framesMatchingStoredVideo.isNotEmpty()) {
            framesMatchingStoredVideo.count { it.numPosesDetected > 0 }.toDouble() / framesMatchingStoredVideo.size
        } else 1.0
        if (liftType == LiftType.BENCH_PRESS &&
            localized.stateMachineSnapshot.repCount == 0 &&
            storedPoseFrac < 0.75 &&
            existingVideoFile != null && existingVideoFile.exists() && existingVideoFile.length() > 32_768L &&
            alreadyClippedStartMs <= 500L
        ) {
            recoverHorizontalBenchVideoOffline(
                videoFile = existingVideoFile,
                existingFrames = framesMatchingStoredVideo,
                clipStartOffsetMs = alreadyClippedStartMs,
                profileHeightCm = heightCm,
                overrideScalePxPerCm = null,
                thresholds = thresholds,
                aiObservedRepCount = dao.getLatestReportForSet(setId)
                    ?.takeIf { it.mode != "rules_only" }
                    ?.let { RepCountReconciler.extractFeedbackFromRawJson(it.rawJson)?.observedRepCount },
                countOnlyRepCount = localized.countOnlyReps?.repCount
            )?.let { (recoveredFrames, recoveredLoc) ->
                if (recoveredFrames.size >= MIN_FRAMES_FOR_RAW_RECOVERY) {
                    rawStreamFrames = recoveredFrames
                    framesMatchingStoredVideo = recoveredFrames
                    localized = recoveredLoc
                }
            }
        }
        val segmentedReps = localized.stateMachineSnapshot.completedReps
        val safeTrimStart = if (actualStoredVideoDurationMs != null && actualStoredVideoDurationMs > 1_000L) {
            alreadyClippedStartMs
        } else {
            localized.requestedTrimStartRawMs.coerceAtLeast(0L)
        }
        val safeTrimEnd = if (actualStoredVideoDurationMs != null && actualStoredVideoDurationMs > 1_000L) {
            safeTrimStart + actualStoredVideoDurationMs
        } else {
            max(safeTrimStart + 1000L, localized.requestedTrimEndRawMs)
        }
        val storedClipDurationMs = max(1000L, safeTrimEnd - safeTrimStart)
        val timeMapping = RecordingTimeMapping(
            actualSyncTrimStartMs = safeTrimStart,
            storedClipDurationMs = storedClipDurationMs,
            restCompressionTable = RestCompressionTable.identity(storedClipDurationMs)
        )

        // Persist updated scale & side while ALWAYS keeping the original raw MediaPipe frames as `rawFrame`.
        // (Writing smoothed frames back as raw made every later repair re-smooth already-smoothed data, which
        // progressively lagged & flattened the bar trajectory — lowering speeds and inflating slowdown each pass.)
        if (framesMatchingStoredVideo.size == rawStreamFrames.size) {
            val sanitizedRawFrames = SetLocalizer.sanitizeMonotonicRecordingFrames(framesMatchingStoredVideo)
            if (sanitizedRawFrames.size == localized.smoothedFrames.size) {
                val sanitizedStream = stream.copy(
                    nearSide = localized.nearSide,
                    scalePxPerCm = localized.scalePxPerCm,
                    frames = sanitizedRawFrames.zip(localized.smoothedFrames) { raw, sf ->
                        RecordedLandmarkFrame(
                            rawFrame = raw,
                            smoothedFrame = sf,
                            framingStatus = FramingEvaluator.evaluate(sf, liftType, localized.nearSide, thresholds)
                        )
                    }
                )
                runCatching { landmarkFile.writeText(LandmarkStreamFile.toJsonString(sanitizedStream)) }
            }
        }

        val userPickedVariant = setEntity.variantUserSelected
        val repairFallbackVariant = SquatVariantClassifier.fallbackForRecheck(
            variant,
            userPickedVariant,
            aiSawBox = liftType == LiftType.BACK_SQUAT && aiReviewSawBox(setId)
        )
        val repairSquatCls = if (liftType == LiftType.BACK_SQUAT) {
            SquatVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                scalePxPerCm = localized.scalePxPerCm,
                fallbackVariant = repairFallbackVariant,
                thresholds = thresholds
            )
        } else null
        val repairOhpCls = if (liftType == LiftType.OVERHEAD_PRESS) {
            OverheadPressVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                fallbackVariant = variant,
                thresholds = thresholds
            )
        } else null
        val repairBenchCls = if (liftType == LiftType.BENCH_PRESS) {
            BenchVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = segmentedReps,
                nearSide = localized.nearSide,
                fallbackVariant = if (userPickedVariant) variant else LiftVariant.FLAT_BENCH,
                thresholds = thresholds
            )
        } else null
        val kinematicRepairVariant = repairSquatCls?.detectedVariant
            ?: repairOhpCls?.detectedVariant
            ?: repairBenchCls?.detectedVariant
            ?: VariantReconciler.fromTopStarts(liftType, variant, userPickedVariant, segmentedReps, thresholds)
        // Merge in the AI video review's visual variant & rep-count fixup so repairs never drop them
        val existingReport = dao.getLatestReportForSet(setId)
        val hasRealAiReport = existingReport != null && existingReport.mode != "rules_only"
        val priorAiDetectedVariant: String? = existingReport
            ?.takeIf { it.mode != "rules_only" }
            ?.let { rep -> runCatching { json.decodeFromString(CoachReportDto.serializer(), rep.rawJson).detectedVariant }.getOrNull() }
        val priorAiRepFeedback = if (hasRealAiReport) {
            RepCountReconciler.extractFeedbackFromRawJson(existingReport?.rawJson)
        } else {
            null
        }
        val repReconciled = RepCountReconciler.reconcile(
            segmentedReps = segmentedReps,
            existingCountOnlyReps = localized.countOnlyReps?.repCount ?: 0,
            feedback = priorAiRepFeedback,
            thresholds = thresholds,
            aiRepTimesRawMs = if (hasRealAiReport) aiRepTimesRawMs(existingReport?.rawJson, timeMapping) else emptyList(),
            aiTimedRepsRawMs = if (hasRealAiReport) aiUsableRepTimesRawMs(existingReport?.rawJson, timeMapping) else emptyList()
        )
        val finalReps = repReconciled.keptMeasuredReps
        val finalCountOnlyReps = repReconciled.countOnlyReps

        val inferredRecordedAt = setEntity.videoUri?.let { SetProcessingRequest.extractEpochMsFromFileName(File(it)) }
            ?: setEntity.createdAt
        var repairedSuggestedVariant: String? = null
        val effectiveVariant = if (userPickedVariant) {
            // The lifter's pick is final: repairs re-run the form checks for it but never relabel it
            variant
        } else if (liftType == LiftType.BACK_SQUAT) {
            val decision = reconcileSquatVariantWithWorkoutHistory(
                currentSetId = setId,
                currentRecordedAtMs = inferredRecordedAt,
                currentVariant = kinematicRepairVariant,
                userPinnedVariant = false,
                modelDetectedVariantRaw = priorAiDetectedVariant,
                currentRecordingKey = setEntity.videoUri,
                squatClassification = repairSquatCls,
                thresholds = thresholds
            )
            repairedSuggestedVariant = decision.suggestedVariant?.name
            decision.finalVariant
        } else {
            VariantReconciler.reconcile(
                liftType = liftType,
                currentVariant = kinematicRepairVariant,
                modelDetectedVariantRaw = priorAiDetectedVariant,
                userPinnedVariant = false,
                squatClassification = repairSquatCls,
                ohpClassification = repairOhpCls,
                benchClassification = repairBenchCls
            )
        }
        val cameraViewAngle = repairSquatCls?.cameraViewAngle
            ?: repairOhpCls?.cameraViewAngle
            ?: repairBenchCls?.cameraViewAngle
            ?: SquatVariantClassifier.dominantViewAngle(
                frames = segmentedReps.flatMap { it.frames }.filter { it.numPosesDetected > 0 }
                    .ifEmpty { localized.smoothedFrames.filter { it.numPosesDetected > 0 } },
                thresholds = thresholds
            )

        val ruleEval = RulesEngine.evaluateSet(
            reps = finalReps,
            liftType = liftType,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = heightCm,
            squatDepthMode = settings.squatDepthMode,
            thresholds = thresholds,
            variant = effectiveVariant,
            cameraViewAngle = cameraViewAngle,
            estimatedBoxDepthBelowKneeCm = repairSquatCls?.estimatedBoxDepthBelowKneeCm
        )
        val poseFpsStats = runCatching {
            json.decodeFromString(PoseFpsStats.serializer(), setEntity.poseFpsStatsJson)
        }.getOrDefault(PoseFpsStats(30.0, 27.0))
        val followScore = followScoreOf(framesMatchingStoredVideo, liftType, segmentedReps, thresholds)
        val cleanedLoad = if (setEntity.load == 100.0 && setEntity.videoUri?.contains("live_set_") == true) {
            null
        } else {
            setEntity.load
        }
        val kinematicPayload = KinematicJsonBuilder.buildPayload(
            liftType = liftType,
            variant = effectiveVariant,
            load = cleanedLoad,
            units = units,
            nearSide = localized.nearSide,
            cameraFollow = followScore,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = poseFpsStats,
            segmentedReps = finalReps,
            ruleEvaluation = ruleEval,
            timeMapping = timeMapping,
            thresholds = thresholds
        )

        // PLT-7: Landmark-only repairs never call Gemini and must preserve existing PLATE_TRACKED measurements
        val savedPlateCount = if (setEntity.analysisSource == SetAnalysisSource.PLATE_TRACKED.name) {
            dao.getRepsForSet(setId).count { it.counted }
        } else 0
        val preservePlateTracked = savedPlateCount > 0
        if (!preservePlateTracked) {
            dao.deleteRepsForSet(setId)
            if (finalReps.isNotEmpty()) {
                persistRepsAndFaults(
                    setId = setId,
                    reps = finalReps,
                    ruleEval = ruleEval,
                    kinematicPayload = kinematicPayload,
                    // CUE-10: the live session's cue log says which fault rows a spoken cue belongs to
                    cueLogs = savedCueLogs(setId)
                )
            }
        }

        dao.updateSet(
            setEntity.copy(
                variant = effectiveVariant.name,
                load = cleanedLoad,
                nearSide = localized.nearSide.name,
                scalePxPerCm = localized.scalePxPerCm,
                videoDurationMs = max(setEntity.videoDurationMs, safeTrimEnd),
                trimmedStartMs = safeTrimStart,
                trimmedEndMs = safeTrimEnd,
                status = if (hasRealAiReport) "analyzed" else "rules_only",
                createdAt = inferredRecordedAt,
                countOnlyReps = if (preservePlateTracked) 0 else finalCountOnlyReps,
                aiSuggestedVariant = repairedSuggestedVariant
            )
        )

        if (!hasRealAiReport) {
            val bodyReport = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
                liftType = liftType,
                ruleEvaluation = ruleEval,
                segmentedReps = finalReps,
                timeMapping = timeMapping,
                countOnlyRepCount = finalCountOnlyReps,
                countOnlyLostTrackingFraction = localized.countOnlyReps?.lostTrackingFraction
            )
            val fallback = if (preservePlateTracked) {
                RulesOnlyReportBuilder.withPlateMeasurement(
                    bodyReport, liftType, savedPlateCount, finalReps.count { it.counted && !it.isFailedRep }
                )
            } else bodyReport
            val rawReportJson = json.encodeToString(CoachReportDto.serializer(), fallback)
            val validatedIssues = GeminiContract.validateAndParseReport(rawReportJson, timeMapping).validatedIssues
            val reportId = dao.insertCoachReport(
                CoachReportEntity(
                    setId = setId,
                    model = "rules-only",
                    mode = "rules_only",
                    requestTokenEstimate = 0,
                    latencyMs = 0L,
                    rawJson = rawReportJson,
                    // GEM-4: keep the manual retry notice visible after a local re-check.
                    schemaFailedRawOutput = dao.getUnresolvedAiReviewFailureForSet(setId),
                    summary = fallback.summary,
                    issuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), fallback.issues),
                    positivesJson = json.encodeToString(ListSerializer(String.serializer()), fallback.positives),
                    nextSetFocus = fallback.nextSetFocus,
                    safetyFlag = fallback.safetyFlag,
                    disagreementNotes = fallback.disagreementWithMeasurements,
                    cameraFeedback = fallback.cameraFeedback,
                    createdAt = clock.nowMs()
                )
            )
            val trimmedFile = setEntity.videoUri?.let(::File)
            if (trimmedFile != null && trimmedFile.exists()) {
                cutAndPersistIssueSnippets(
                    reportId = reportId,
                    validatedIssues = validatedIssues,
                    timeMapping = timeMapping,
                    trimmedFile = trimmedFile,
                    baseName = "set_${setId}_repair_${reportId}",
                    smoothedFrames = localized.smoothedFrames,
                    segmentedReps = finalReps,
                    nearSide = localized.nearSide,
                    scalePxPerCm = localized.scalePxPerCm,
                    profileHeightCm = heightCm,
                    thresholds = thresholds
                )
            }
            if (allowAiReanalysis && finalReps.any { it.counted && !it.isFailedRep } && geminiClient != null) {
                runCatching { reanalyzeExistingSet(setId, mode = DebriefMode.DEEP, trigger = AiReviewTrigger.RECHECK) }
            }
        } else if (finalReps.any { it.counted && !it.isFailedRep }) {
            // Reconcile existing AI report's measured issues with repaired rep count & rule evaluation.
            // Skipped when nothing was measured on-device (0 reps or count-only): the AI review saw the video
            // itself, so its issues must not be stripped just because the pose tracking could not follow the reps.
            val countedLimit = finalReps.count { it.counted && !it.isFailedRep }
            val activeMeasuredFaultIds = ruleEval.repEvaluations
                .flatMap { it.faults }
                .filter { it.severity >= 1 }
                .map { it.faultId }
                .toSet()
            val parsedIssues = runCatching {
                json.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), existingReport.issuesJson)
            }.getOrDefault(emptyList())
            val reconciledIssues = parsedIssues.mapNotNull { iss ->
                if (iss.source == com.example.formcoach.core.gemini.IssueSource.MEASURED && iss.id !in activeMeasuredFaultIds) {
                    null
                } else {
                    val validReps = if (countedLimit > 0) iss.reps.filter { it in 1..countedLimit } else emptyList()
                    if (iss.reps.isNotEmpty() && validReps.isEmpty()) null else iss.copy(reps = validReps)
                }
            }
            if (reconciledIssues != parsedIssues) {
                dao.insertCoachReport(
                    existingReport.copy(
                        id = 0L,
                        issuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), reconciledIssues),
                        createdAt = clock.nowMs()
                    )
                )
            }
        }
        recordAnalysisOutcome(
            setId = setId,
            onDeviceMeasuredReps = localized.stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep },
            onDeviceLifterLost = localized.countOnlyReps != null,
            sizeUnknown = localized.countOnlyReps?.sizeNotJudged == true,
            lifterSeen = localized.smoothedFrames.any { it.numPosesDetected > 0 },
            timeMapping = timeMapping,
            followScore = followScore,
            plateTracked = preservePlateTracked
        )
        true
    }

    /**
     * PLT-17: 100% offline measurement from a user-tapped [anchorBox] + chosen plate diameter.
     * Skips both ML plate detection and Gemini cloud calls completely, runs `BarbellPlateTracker`
     * over the video, and preserves overlapping MediaPipe joint angles and form faults.
     */
    suspend fun trackPlateWithManualAnchor(
        setId: Long,
        anchorBox: PlateAnchorBox
    ): String? = trackPlateForExistingSetInternal(
        setId = setId,
        forceRelocate = false,
        manualAnchorOverride = anchorBox
    )

    /**
     * PLT-1..PLT-5, PLT-7, PLT-9..PLT-16: On-demand barbell plate measurement for ANY existing set with a
     * stored video — works offline via on-device D-FINE ONNX (default `OFFLINE_FIRST`), falling back to
     * Gemini's 3-model single-frame lookup when online, with zero full-video uploads and zero `rep_times` requirement.
     * Returns `null` on success or a plain-English explanation if tracking could not be trusted.
     *
     * PLT-16 (M_PLT6): a saved pick that the phone had found by itself is looked for afresh (like every search
     * on the phone, starting at the moments of most movement); the saved pick stands in only when that search
     * finds nothing. A saved pick from the cloud locator or one made by hand is kept. When the new pick cannot be
     * followed, the set keeps its numbers and its saved pick.
     * PLT-11 / CUE-7 / CUE-10 (M_PLT6): the form rules of the body-tracking reps are worked out as an AI
     * re-analysis works them out (camera view, personal baseline, box depth), and the fault rows keep the
     * "cue was spoken" mark of the set's cue log.
     */
    suspend fun trackPlateForExistingSet(
        setId: Long,
        forceRelocate: Boolean = false
    ): String? = trackPlateForExistingSetInternal(
        setId = setId,
        forceRelocate = forceRelocate,
        manualAnchorOverride = null
    )

    private suspend fun trackPlateForExistingSetInternal(
        setId: Long,
        forceRelocate: Boolean,
        manualAnchorOverride: PlateAnchorBox?
    ): String? = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val setEntity = dao.getSetById(setId) ?: return@withContext "Set not found."
        val liftType = runCatching { LiftType.valueOf(setEntity.lift) }.getOrNull()
            ?: return@withContext "Unsupported lift type."
        val videoFile = setEntity.videoUri?.let(::File)?.takeIf { it.exists() }
            ?: return@withContext "The video for this set is no longer on the phone."
        val settings = settingsRepository?.getAppSettings() ?: ModelAndAppSettings()
        val thresholds = settingsRepository?.getThresholds() ?: ThresholdConfig.DEFAULTS
        val storedClipDurationMs = max(1000L, setEntity.trimmedEndMs - setEntity.trimmedStartMs)
        val timeMapping = RecordingTimeMapping(
            actualSyncTrimStartMs = setEntity.trimmedStartMs,
            storedClipDurationMs = storedClipDurationMs,
            restCompressionTable = RestCompressionTable.identity(storedClipDurationMs)
        )

        // PLT-10/PLT-11: Optional anchor hint from stored rep times or latest AI report's usableRepTimes;
        // completely optional — when empty, on-device peak-motion anchor selection picks the anchor frame!
        val storedAiReps = setEntity.aiRepTimesJson
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { json.decodeFromString(ListSerializer(AiRepTime.serializer()), raw) }.getOrNull() }
            .orEmpty()
        val aiRepsHint = if (storedAiReps.isNotEmpty()) {
            storedAiReps
        } else {
            dao.getLatestAiReportForSet(setId)?.rawJson?.let { raw ->
                GeminiContract.validateAndParseReport(raw, timeMapping).usableRepTimes
                    .map { AiRepTime(it.rawStartMs, it.rawEndMs) }
            }.orEmpty()
        }

        // PLT-13/PLT-15: Load saved landmarks (if present) for small-plate scale cross-check and to preserve
        // overlapping MediaPipe joint angles/faults when re-measuring a previously MediaPipe-measured set.
        var poseScaleNormPerCm: Double? = null
        var poseSizeReliable = false
        var existingPoseReps: List<SegmentedRep> = emptyList()
        var existingRuleEval: SetRuleEvaluation? = null
        var existingKinematicPayload: KinematicSetPayload? = null
        var bodyAfterAiReview: SavedSetBodyReps? = null
        var lifterFrames: List<PoseFrame> = emptyList()
        val landmarkFile = setEntity.landmarkFileUri?.let(::File)?.takeIf { it.exists() }
        if (landmarkFile != null) {
            runCatching {
                val stream = LandmarkStreamFile.fromJsonString(landmarkFile.readText())
                val rawFrames = stream.frames.map { it.rawFrame }
                lifterFrames = rawFrames
                val scaleHint = computePoseScaleHint(
                    frames = rawFrames,
                    liftType = liftType,
                    scalePxPerCm = setEntity.scalePxPerCm,
                    countOnlyReps = if (setEntity.analysisReason == SetAnalysisReason.SIZE_UNKNOWN.name) {
                        CountOnlyRepEstimate(repCount = 0, reps = emptyList(), sizeNotJudged = true)
                    } else null,
                    thresholds = thresholds
                )
                poseScaleNormPerCm = scaleHint.first
                poseSizeReliable = scaleHint.second
                if (dao.getRepsForSet(setId).any { it.counted }) {
                    val profile = dao.getPrimaryLifterProfile()
                    val variant = runCatching { LiftVariant.valueOf(setEntity.variant) }.getOrDefault(stream.variant)
                    val units = if (setEntity.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
                    // PLT-11 / CUE-7: the form rules are worked out exactly as an AI re-analysis works them out
                    // (same frames, camera view, personal baseline, box depth), so a check that the view switched
                    // off stays off.
                    val clipFrames = framesOfStoredClip(setEntity, stream)
                    val body = analyseSavedSetBodyTracking(
                        setId = setId,
                        setEntity = setEntity,
                        liftType = liftType,
                        variant = variant,
                        rawFrames = clipFrames,
                        profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
                        settings = settings,
                        thresholds = thresholds
                    )
                    val bodyReps = body.localized.stateMachineSnapshot.completedReps
                    fun payloadOf(reps: List<SegmentedRep>, ruleEval: SetRuleEvaluation) = KinematicJsonBuilder.buildPayload(
                        liftType = liftType,
                        variant = variant,
                        load = setEntity.load,
                        units = units,
                        nearSide = body.localized.nearSide,
                        cameraFollow = followScoreOf(clipFrames, liftType, bodyReps, thresholds),
                        scalePxPerCm = body.localized.scalePxPerCm,
                        poseFpsStats = PoseFpsStats(30.0, 27.0),
                        segmentedReps = reps,
                        ruleEvaluation = ruleEval,
                        timeMapping = timeMapping,
                        thresholds = thresholds
                    )
                    val bodyPayload = payloadOf(bodyReps, body.ruleEval)
                    existingPoseReps = bodyReps
                    existingRuleEval = body.ruleEval
                    existingKinematicPayload = bodyPayload

                    // PLT-21: what the set holds from body tracking once the latest AI review's false reps are
                    // removed, as at the end of a set. The plate's count is held against this and the review's count.
                    val latestAiRaw = dao.getLatestAiReportForSet(setId)?.rawJson
                    val aiFeedback = RepCountReconciler.extractFeedbackFromRawJson(latestAiRaw)
                    val reconciled = RepCountReconciler.reconcile(
                        segmentedReps = bodyReps,
                        existingCountOnlyReps = body.localized.countOnlyReps?.repCount ?: 0,
                        feedback = aiFeedback,
                        thresholds = thresholds,
                        aiRepTimesRawMs = aiRepTimesRawMs(latestAiRaw, timeMapping),
                        aiTimedRepsRawMs = aiUsableRepTimesRawMs(latestAiRaw, timeMapping)
                    )
                    val keptReps = reconciled.keptMeasuredReps
                    val keptRuleEval = if (reconciled.wasAdjusted) {
                        RulesEngine.evaluateSet(
                            reps = keptReps,
                            liftType = liftType,
                            nearSide = body.localized.nearSide,
                            scalePxPerCm = body.localized.scalePxPerCm,
                            profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
                            baseline = body.baseline,
                            squatDepthMode = settings.squatDepthMode,
                            thresholds = thresholds,
                            variant = variant,
                            cameraViewAngle = body.cameraViewAngle,
                            estimatedBoxDepthBelowKneeCm = body.squatClassification?.estimatedBoxDepthBelowKneeCm
                        )
                    } else {
                        body.ruleEval
                    }
                    bodyAfterAiReview = SavedSetBodyReps(
                        reps = keptReps,
                        ruleEval = keptRuleEval,
                        kinematicPayload = if (reconciled.wasAdjusted) payloadOf(keptReps, keptRuleEval) else bodyPayload,
                        aiObservedRepCount = aiFeedback?.observedRepCount
                    )
                }
            }
        }

        // PLT-16: which saved plate pick is used again as it is, and which is looked for afresh.
        // - A pick made by hand just now (manualAnchorOverride) is used as given.
        // - A saved pick that the phone found by itself is looked for afresh on the phone, because a pick that is
        //   reused for ever keeps a set wrong when an older build chose it badly. The saved pick stands in only
        //   when the fresh search finds nothing (it then gets its ruler from the current rule, PLT-15).
        // - A saved pick from the cloud locator, or one made by hand earlier, is kept when it has a ruler
        //   (45 cm or an estimated diameter).
        val savedPick = PlateAnchorContract.decode(setEntity.aiPlateBoxJson)
        val savedPickHasRuler = savedPick
            ?.let { OfflinePlateSelector.withCurrentRuler(it, poseScaleNormPerCm, poseSizeReliable, thresholds) }
            ?.let { it.isStandard45cm || it.estimatedDiameterCm != null } == true
        val lookAfresh = manualAnchorOverride == null && !forceRelocate &&
            savedPick != null && OfflinePlateSelector.isOnDeviceAnchor(savedPick)
        val reusableCachedAnchor = when {
            manualAnchorOverride != null -> PlateAnchorContract.encode(manualAnchorOverride)
            forceRelocate || lookAfresh -> null
            else -> setEntity.aiPlateBoxJson?.takeIf { savedPickHasRuler }
        }
        val fallbackAnchorJson = if (lookAfresh) setEntity.aiPlateBoxJson?.takeIf { savedPickHasRuler } else null

        val hasCloudKey = settingsRepository?.apiKeyStore?.getApiKey()?.isNotBlank() == true ||
            (geminiClient != null && geminiClient !is com.example.formcoach.gemini.RealGeminiClient)
        val allowCloud = manualAnchorOverride == null &&
            settings.plateDetectionMode != PlateDetectionMode.OFFLINE_ONLY &&
            settings.uploadPolicy != UploadPolicy.NEVER &&
            geminiClient != null &&
            hasCloudKey

        val attempt = tryPlateTrackAndPersist(
            setId = setId,
            sessionId = setEntity.sessionId,
            liftType = liftType,
            videoFile = videoFile,
            clipOriginRawMs = setEntity.trimmedStartMs.coerceAtLeast(0L),
            timeMapping = timeMapping,
            aiRepTimesRaw = aiRepsHint,
            cachedAnchorJson = reusableCachedAnchor,
            settings = settings,
            thresholds = thresholds,
            existingPoseReps = existingPoseReps,
            existingRuleEval = existingRuleEval,
            existingKinematicPayload = existingKinematicPayload,
            // CUE-10: the live session's cue log says which fault rows a spoken cue belongs to
            existingCueLogs = savedCueLogs(setId),
            nowMs = clock.nowMs(),
            poseScaleNormPerCm = poseScaleNormPerCm,
            poseSizeReliable = poseSizeReliable,
            allowCloudLocator = allowCloud,
            lifterFrames = lifterFrames,
            fallbackAnchorJson = fallbackAnchorJson,
            aiObservedRepCount = bodyAfterAiReview?.aiObservedRepCount,
            bodyRepCountAfterAiReview = bodyAfterAiReview?.countedRepCount,
            plateWasPickedByHand = manualAnchorOverride != null
        )
        val latestSet = dao.getSetById(setId) ?: setEntity
        val bodyKept = bodyAfterAiReview
        if (attempt.succeeded) {
            dao.updateSet(
                latestSet.copy(
                    countOnlyReps = 0,
                    analysisSource = SetAnalysisSource.PLATE_TRACKED.name,
                    analysisReason = SetAnalysisReason.NONE.name,
                    aiPlateBoxJson = attempt.anchorJson ?: latestSet.aiPlateBoxJson
                )
            )
            null
        } else if (attempt.plateEdgeClipped) {
            dao.updateSet(
                latestSet.copy(
                    countOnlyReps = attempt.plateRepCount,
                    analysisSource = SetAnalysisSource.NOT_ANALYZED.name,
                    analysisReason = SetAnalysisReason.PLATE_EDGE_CLIPPED.name,
                    aiPlateBoxJson = attempt.anchorJson ?: latestSet.aiPlateBoxJson
                )
            )
            val unit = if (attempt.plateRepCount == 1) "rep" else "reps"
            "Counted ${attempt.plateRepCount} $unit, but the plate reached the edge of the frame so speed and travel were hidden."
        } else if (attempt.plateCountStoodAlone && bodyKept != null) {
            // PLT-21: the plate was followed, but its count stands alone against body tracking and the AI review.
            val agreedReps = bodyKept.countedRepCount
            val storedRepCount = dao.getRepsForSet(setId).count { it.counted }
            val storedArePlateReps = latestSet.analysisSource == SetAnalysisSource.PLATE_TRACKED.name
            // The pick is kept for a later measurement by hand; one the set already has is not replaced.
            val keptPick = latestSet.aiPlateBoxJson?.takeIf { it.isNotBlank() } ?: attempt.anchorJson
            val setNowShowsBodyReps = storedArePlateReps && storedRepCount != agreedReps
            when {
                // A set that showed a plate count nobody shares is given the body's reps.
                setNowShowsBodyReps -> {
                    dao.deleteRepsForSet(setId)
                    persistRepsAndFaults(
                        setId = setId,
                        reps = bodyKept.reps,
                        ruleEval = bodyKept.ruleEval,
                        kinematicPayload = bodyKept.kinematicPayload,
                        // CUE-10: the live session's cue log says which fault rows a spoken cue belongs to
                        cueLogs = savedCueLogs(setId)
                    )
                    dao.updateSet(
                        latestSet.copy(
                            countOnlyReps = 0,
                            analysisSource = SetAnalysisSource.MEASURED.name,
                            analysisReason = SetAnalysisReason.PLATE_COUNT_DIFFERS.name,
                            aiPlateBoxJson = keptPick
                        )
                    )
                }
                // A set measured from the body keeps its reps and says that the plate counted differently.
                latestSet.analysisSource == SetAnalysisSource.MEASURED.name -> dao.updateSet(
                    latestSet.copy(analysisReason = SetAnalysisReason.PLATE_COUNT_DIFFERS.name, aiPlateBoxJson = keptPick)
                )
                // A plate-measured set whose stored count is the agreed one keeps its stored reps.
                else -> if (latestSet.aiPlateBoxJson.isNullOrBlank() && keptPick != null) {
                    dao.updateSet(latestSet.copy(aiPlateBoxJson = keptPick))
                }
            }
            android.util.Log.i(
                "OfflinePosePass",
                "trackPlateForExistingSet(set=$setId): plate count ${attempt.plateRepCount} stood alone against $agreedReps; body reps written=$setNowShowsBodyReps"
            )
            PlateCountAgreement.remeasureMessage(attempt.plateRepCount, agreedReps, setNowShowsBodyReps)
        } else {
            // PLT-16: a set keeps its saved pick together with the numbers that were measured from it. The pick of a
            // failed attempt is stored only when the set had none, so that a pick the cloud locator was paid for
            // is not asked for twice.
            if (latestSet.aiPlateBoxJson.isNullOrBlank() && attempt.anchorJson != null) {
                dao.updateSet(latestSet.copy(aiPlateBoxJson = attempt.anchorJson))
            }
            val reason = attempt.failureReason.orEmpty()
            android.util.Log.w("OfflinePosePass", "trackPlateForExistingSet(set=$setId) failed: $reason")
            when {
                reason == "uncalibrated_non_standard_plate" || reason == "non_standard_plate" ->
                    "Couldn't determine the plate size automatically — tap Pick Plate Manually to choose the plate size."
                reason == "no_api_key" || reason == "offline_no_plate_detected" ->
                    "Couldn't spot the moving barbell plate automatically — tap Pick Plate Manually to mark it in one tap."
                reason.startsWith("http_503") || reason.startsWith("http_429") || reason.startsWith("http_5") ->
                    "AI service is temporarily busy — tap Measure again or use Pick Plate Manually."
                reason.contains("Timeout", ignoreCase = true) ||
                    reason.contains("UnknownHost", ignoreCase = true) ||
                    reason.contains("ConnectException", ignoreCase = true) ||
                    reason.contains("IOException", ignoreCase = true) ->
                    "Couldn't reach the AI service — tap Pick Plate Manually to measure offline."
                reason == "no_valid_plate_box" ->
                    "Couldn't clearly spot a barbell plate in this video — tap Pick Plate Manually to mark it."
                else ->
                    "Couldn't lock onto the barbell plate reliably across every rep — try Pick Plate Manually."
            }
        }
    }

    private data class PlateTrackAttempt(
        val succeeded: Boolean,
        val anchorJson: String?,
        val failureReason: String? = null,
        /** PLT-21: the plate was followed, but its rep count stood alone against body tracking and the AI review. */
        val plateCountStoodAlone: Boolean = false,
        /** PLT-22: the tracked plate reached a frame edge during counted reps; unreliable rep rows were dropped. */
        val plateEdgeClipped: Boolean = false,
        /** PLT-21 / PLT-22: the reps that plate track counted. */
        val plateRepCount: Int = 0
    )

    /**
     * PLT-21: what a saved set holds from body tracking once the latest AI review's false reps are removed
     * (REP-AI-2 / REP-AI-4), with the rule results and request numbers of those reps, and the review's own count.
     */
    private data class SavedSetBodyReps(
        val reps: List<SegmentedRep>,
        val ruleEval: SetRuleEvaluation,
        val kinematicPayload: KinematicSetPayload,
        val aiObservedRepCount: Int?
    ) {
        val countedRepCount: Int get() = reps.count { it.counted && !it.isFailedRep }
    }

    /**
     * PLT-13: Converts the pose-derived `scalePxPerCm` into resolution-independent normalized frame height
     * fraction per cm (`scalePxPerCm / poseFrameHeightPx`) together with whether the pose scale is steady.
     */
    private fun computePoseScaleHint(
        frames: List<PoseFrame>,
        liftType: LiftType,
        scalePxPerCm: Double,
        countOnlyReps: CountOnlyRepEstimate?,
        thresholds: ThresholdConfig
    ): Pair<Double?, Boolean> {
        val frameH = frames.firstOrNull { it.frameHeightPx > 0 }?.frameHeightPx ?: return null to false
        if (scalePxPerCm <= 0.1 || countOnlyReps?.sizeNotJudged == true) return null to false
        val reliable = when (liftType) {
            LiftType.BENCH_PRESS -> countOnlyReps == null && frames.count { it.numPosesDetected > 0 } >= 20
            else -> StandingSize.canBeJudged(frames, thresholds)
        }
        return (scalePxPerCm / frameH.toDouble()) to reliable
    }

    /** A provisional measurement. A miss remembers which frames were already searched on the phone. */
    private data class PlateMeasurement(
        val anchorJson: String?,
        val failureReason: String? = null,
        val reps: List<PlateTrackedRep> = emptyList(),
        val searchedMoments: List<Long> = emptyList(),
        val edgeClipped: Boolean = false
    )

    /** PLT-16: find and follow the plate without updating the set, its reps, or its faults. */
    private suspend fun measurePlate(
        setId: Long,
        sessionId: Long,
        liftType: LiftType,
        videoFile: File?,
        clipOriginRawMs: Long,
        timeMapping: RecordingTimeMapping,
        aiRepTimesRaw: List<AiRepTime>,
        cachedAnchorJson: String?,
        settings: ModelAndAppSettings,
        thresholds: ThresholdConfig,
        nowMs: Long,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        allowCloudLocator: Boolean,
        lifterFrames: List<PoseFrame>,
        fallbackAnchorJson: String? = null,
        earlier: PlateMeasurement? = null
    ): PlateMeasurement {
        if (thresholds.pltEnabled < 0.5) return earlier ?: PlateMeasurement(cachedAnchorJson, "disabled")
        if (videoFile == null || !videoFile.exists()) return earlier ?: PlateMeasurement(cachedAnchorJson, "missing_video")

        val canCloudSize = allowCloudLocator &&
            thresholds.cloudVisualPlateSizingEnabled &&
            settings.plateDetectionMode != PlateDetectionMode.OFFLINE_ONLY

        // PLT-13 / PLT-15 / PLT-23 (M_PSZ3, ADR 18): visually calibrate the physical diameter of an unverified
        // on-device D-FINE plate box (keeping D-FINE's exact box coordinates so cloud never jumps to a rack or
        // far plate). Skips manual picks, already cloud-sized picks, and offline PlateFaceMatcher matches.
        suspend fun tryCloudSize(candidate: PlateAnchorBox): PlateAnchorBox? {
            if (!canCloudSize) return null
            if (!OfflinePlateSelector.isUnverifiedOnDeviceAnchor(candidate, thresholds)) return null
            val client = geminiClient ?: return null
            val jpegBytes = plateTrackRunner.extractAnnotatedAnchorJpegBytes(videoFile, candidate, clipOriginRawMs)
                ?: return null
            val candidateModels = PlateAnchorContract.sizingCandidateModels(
                plateLocatorModelId = settings.plateLocatorModelId,
                debriefModelId = settings.debriefModelId
            )
            for (modelId in candidateModels) {
                val resp = runCatching {
                    client.sizeBarbellPlate(
                        PlateSizeRequest(
                            setId = setId,
                            liftType = liftType,
                            modelId = modelId,
                            anchorBox = candidate,
                            annotatedJpegBytes = jpegBytes
                        )
                    )
                }.onFailure {
                    android.util.Log.w("OfflinePosePass", "sizeBarbellPlate($modelId) threw on set=$setId", it)
                }.getOrNull() ?: continue
                if (resp.usedGemini && resp.usageMetadata.promptTokenCount > 0) {
                    val est = CostEstimator(settings.tokenCalibrationMultiplier)
                    val cost = est.calculateActualCostUsd(resp.modelUsed, resp.usageMetadata)
                    settingsRepository?.recordDetailedGeminiUsage(
                        entry = UsageLedgerEntry(
                            setId = setId,
                            sessionId = sessionId,
                            timestampMs = nowMs,
                            modelId = resp.modelUsed,
                            mode = "plate_sizer",
                            estimatedInputTokens = resp.usageMetadata.promptTokenCount,
                            promptTokens = resp.usageMetadata.promptTokenCount,
                            candidatesTokens = resp.usageMetadata.candidatesTokenCount,
                            thoughtsTokens = resp.usageMetadata.thoughtsTokenCount,
                            cachedTokens = resp.usageMetadata.cachedContentTokenCount,
                            costUsd = cost,
                            timeToSummaryMs = resp.latencyMs,
                            latencyMs = resp.latencyMs,
                            trigger = "plate_sizer",
                            attempts = 1,
                            attemptMs = listOf(resp.latencyMs)
                        ),
                        calibratedMultiplier = null
                    )
                }
                val sized = resp.result?.let { OfflinePlateSelector.applyCloudVisualSize(candidate, it, thresholds) }
                if (sized != null) {
                    android.util.Log.i(
                        "OfflinePosePass",
                        "PlateSize(set=$setId, model=$modelId): ${candidate.label} -> ${sized.label} (${sized.diameterConfidence})"
                    )
                    return sized
                }
                if (resp.failureReason == "no_api_key") break
                android.util.Log.w(
                    "OfflinePosePass",
                    "sizeBarbellPlate($modelId) gave no accepted size on set=$setId (${resp.failureReason}); trying fallback"
                )
            }
            return null
        }

        // A usable track is final input to the vote. If early offline staging found an unverified on-device
        // plate box and online sizing is now allowed, calibrate its diameter once: matching diameters reuse
        // early reps with zero re-tracking; non-45 cm discoveries re-track once with the calibrated ruler.
        var preSizedAnchor: PlateAnchorBox? = null
        if (earlier != null) {
            val canAskLocator = allowCloudLocator && earlier.anchorJson == null
            if (earlier.reps.isNotEmpty()) {
                if (!earlier.edgeClipped && canCloudSize) {
                    val earlyAnchor = PlateAnchorContract.decode(earlier.anchorJson)
                    if (earlyAnchor != null) {
                        val sized = tryCloudSize(earlyAnchor)
                        if (sized != null) {
                            if (OfflinePlateSelector.matchesDiameterWithinTolerance(earlyAnchor, sized, thresholds)) {
                                return earlier.copy(anchorJson = PlateAnchorContract.encode(sized))
                            }
                            preSizedAnchor = sized
                        }
                    }
                }
                if (preSizedAnchor == null) return earlier
            } else if (aiRepTimesRaw.isEmpty() && !canAskLocator) {
                return earlier
            }
        }

        // PLT-14 / PLT-15 / PLT-16: every pick that was found automatically (saved earlier, on-device, or by the
        // cloud locator) must not be the lifter and must not be bigger than any plate. A hand-made pick is kept.
        val videoAspectWOverH = if (lifterFrames.isEmpty()) {
            null
        } else {
            runCatching { plateTrackRunner.videoAspectWOverH(videoFile) }.getOrNull()
        }
        fun rejectionOf(candidate: PlateAnchorBox): String? = OfflinePlateSelector.automaticAnchorRejection(
            anchor = candidate,
            lifterJoints = videoAspectWOverH?.let {
                OfflinePlateSelector.lifterJointsAt(lifterFrames, candidate.timestampMs, it, thresholds)
            },
            poseScaleNormPerCm = poseScaleNormPerCm,
            poseSizeReliable = poseSizeReliable,
            thresholds = thresholds
        )
        fun PlateAnchorBox.ifPlausible(source: String): PlateAnchorBox? {
            val why = rejectionOf(this) ?: return this
            android.util.Log.i("OfflinePosePass", "PlateTrack(set=$setId): $source pick discarded ($why)")
            return null
        }

        // PLT-15: a saved pick the phone found by itself gets its ruler worked out again with the current rule.
        // A pick that did not yield a wave may still work with the AI's new rep windows.
        val savedPick = earlier?.anchorJson ?: cachedAnchorJson
        val savedAnchor = PlateAnchorContract.decode(savedPick)?.ifPlausible("saved")
        var anchor = preSizedAnchor
            ?: savedAnchor?.let { OfflinePlateSelector.withCurrentRuler(it, poseScaleNormPerCm, poseSizeReliable, thresholds) }
        var anchorJson = when {
            anchor == null -> null
            preSizedAnchor != null -> PlateAnchorContract.encode(anchor)
            anchor == savedAnchor -> savedPick
            else -> PlateAnchorContract.encode(anchor)
        }
        if (anchor == null) {
            val aiAnchorRawMs = aiRepTimesRaw.firstOrNull()?.let {
                PlateAnchorContract.chooseAnchorTimestampRawMs(liftType, it)
            }
            val motionCandidates = earlier?.searchedMoments ?: runCatching {
                plateTrackRunner.findPeakMotionAnchorCandidatesRawMs(videoFile, clipOriginRawMs)
            }.getOrDefault(emptyList())
            val fallbackMidRawMs = clipOriginRawMs + (timeMapping.storedClipDurationMs / 2L).coerceAtLeast(500L)
            // PLT-16 (M_PLT6B, owner's decision 2026-12-12): every search on the phone (at the end of a set, in an AI
            // re-analysis, in a re-measure) looks at the moments of most movement first and at the AI review's first
            // rep only after them. At the AI's moment the lifter can be standing still with the bar, and the search
            // then took the lifter's upper body for the plate (Nov 29 9:28 PM deadlift).
            val offlineCandidates = buildList<Long> {
                for (ts in motionCandidates) {
                    if (none { kotlin.math.abs(it - ts) < 800L }) add(ts)
                }
                if (aiAnchorRawMs != null && none { kotlin.math.abs(it - aiAnchorRawMs) < 800L }) add(aiAnchorRawMs)
                if (isEmpty()) add(fallbackMidRawMs)
            }
            // The frame sent to the cloud locator is not changed by M_PLT6B: the AI review's first rep when known.
            val cloudAnchorRawMs = aiAnchorRawMs ?: motionCandidates.firstOrNull() ?: fallbackMidRawMs

            fun tryOfflineDetect(): PlateAnchorBox? {
                val untried = if (earlier == null) offlineCandidates else offlineCandidates - earlier.searchedMoments.toSet()
                if (untried.isEmpty() || !offlinePlateDetector.isModelAvailable()) return null
                return runCatching {
                    offlinePlateDetector.detectMovingPlate(
                        videoFile = videoFile,
                        clipOriginRawMs = clipOriginRawMs,
                        candidateTimestampsRawMs = untried,
                        poseScaleNormPerCm = poseScaleNormPerCm,
                        poseSizeReliable = poseSizeReliable,
                        thresholds = thresholds,
                        lifterFrames = lifterFrames
                    )
                }.onFailure {
                    android.util.Log.w("OfflinePosePass", "offlinePlateDetector threw on set=$setId", it)
                }.getOrNull()?.ifPlausible("on-device")
            }

            suspend fun tryCloudLocate(): Pair<PlateAnchorBox?, String?> {
                val client = geminiClient ?: return null to "no_client"
                val jpegBytes = plateTrackRunner.extractAnchorJpegBytes(videoFile, cloudAnchorRawMs, clipOriginRawMs)
                    ?: return null to "extract_anchor_failed"
                val candidateModels = listOf(
                    settings.plateLocatorModelId,
                    settings.flashModelId,
                    settings.debriefModelId
                ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                var lastFailureReason: String? = null
                for (modelId in candidateModels) {
                    val locatorResp = runCatching {
                        client.locateBarbellPlate(
                            PlateLocatorRequest(
                                setId = setId,
                                liftType = liftType,
                                modelId = modelId,
                                anchorTimestampRawMs = cloudAnchorRawMs,
                                jpegBytes = jpegBytes
                            )
                        )
                    }.onFailure {
                        android.util.Log.w("OfflinePosePass", "locateBarbellPlate($modelId) threw on set=$setId", it)
                    }.getOrNull()
                    if (locatorResp == null) {
                        lastFailureReason = "locator_exception"
                        continue
                    }
                    if (locatorResp.usedGemini && locatorResp.usageMetadata.promptTokenCount > 0) {
                        val est = CostEstimator(settings.tokenCalibrationMultiplier)
                        val cost = est.calculateActualCostUsd(
                            locatorResp.modelUsed,
                            locatorResp.usageMetadata
                        )
                        settingsRepository?.recordDetailedGeminiUsage(
                            entry = UsageLedgerEntry(
                                setId = setId,
                                sessionId = sessionId,
                                timestampMs = nowMs,
                                modelId = locatorResp.modelUsed,
                                mode = "plate_locator",
                                estimatedInputTokens = locatorResp.usageMetadata.promptTokenCount,
                                promptTokens = locatorResp.usageMetadata.promptTokenCount,
                                candidatesTokens = locatorResp.usageMetadata.candidatesTokenCount,
                                thoughtsTokens = locatorResp.usageMetadata.thoughtsTokenCount,
                                cachedTokens = locatorResp.usageMetadata.cachedContentTokenCount,
                                costUsd = cost,
                                timeToSummaryMs = locatorResp.latencyMs,
                                latencyMs = locatorResp.latencyMs,
                                trigger = "plate_locator",
                                attempts = 1,
                                attemptMs = listOf(locatorResp.latencyMs)
                            ),
                            calibratedMultiplier = null
                        )
                    }
                    val located = locatorResp.anchor
                    val found = located?.ifPlausible("cloud")
                    if (found != null) {
                        return found to null
                    }
                    lastFailureReason = if (located != null) "no_valid_plate_box" else locatorResp.failureReason ?: "no_valid_plate_box"
                    if (lastFailureReason == "no_api_key") break
                    android.util.Log.w(
                        "OfflinePosePass",
                        "locateBarbellPlate($modelId) failed on set=$setId ($lastFailureReason); trying next fallback model"
                    )
                }
                return null to (lastFailureReason ?: "no_valid_plate_box")
            }

            // PLT-16: the saved pick of a set that is being measured again. It must still pass the checks, and it
            // gets its ruler from the current rule (PLT-15).
            val savedFallback = PlateAnchorContract.decode(fallbackAnchorJson)?.ifPlausible("saved")
            val fallbackAnchor = savedFallback
                ?.let { OfflinePlateSelector.withCurrentRuler(it, poseScaleNormPerCm, poseSizeReliable, thresholds) }
            var lastFailure: String? = null
            var savedPickStoodIn = false
            if (fallbackAnchor != null) {
                // Looked for afresh on the phone only: no AI request is made for a set that already has a pick.
                anchor = tryOfflineDetect()
                if (anchor == null) {
                    anchor = fallbackAnchor
                    savedPickStoodIn = true
                }
            } else when (settings.plateDetectionMode) {
                PlateDetectionMode.OFFLINE_ONLY -> {
                    anchor = tryOfflineDetect()
                    if (anchor == null) lastFailure = "offline_no_plate_detected"
                }
                PlateDetectionMode.OFFLINE_FIRST -> {
                    anchor = tryOfflineDetect()
                    if (anchor == null) {
                        if (allowCloudLocator) {
                            val (cloudAnchor, reason) = tryCloudLocate()
                            anchor = cloudAnchor
                            lastFailure = reason
                        } else {
                            lastFailure = "offline_no_plate_detected"
                        }
                    }
                }
                PlateDetectionMode.GEMINI_FIRST -> {
                    if (allowCloudLocator) {
                        val (cloudAnchor, reason) = tryCloudLocate()
                        anchor = cloudAnchor
                        lastFailure = reason
                    }
                    if (anchor == null) {
                        anchor = tryOfflineDetect()
                        if (anchor == null && lastFailure == null) {
                            lastFailure = "offline_no_plate_detected"
                        }
                    }
                }
            }
            val foundAnchor = anchor ?: return PlateMeasurement(
                cachedAnchorJson, lastFailure ?: "offline_no_plate_detected", searchedMoments = offlineCandidates
            )
            anchorJson = if (savedPickStoodIn && foundAnchor == savedFallback) {
                fallbackAnchorJson
            } else {
                PlateAnchorContract.encode(foundAnchor)
            }
        }
        var resolvedAnchor = anchor ?: return PlateMeasurement(cachedAnchorJson, "no_valid_plate_box")
        if (preSizedAnchor == null && canCloudSize) {
            val sized = tryCloudSize(resolvedAnchor)
            if (sized != null) {
                resolvedAnchor = sized
                anchorJson = PlateAnchorContract.encode(sized)
            }
        }

        val tracked = runCatching {
            plateTrackRunner.trackPlate(
                videoFile = videoFile,
                anchorBox = resolvedAnchor,
                repWindowsRawMs = aiRepTimesRaw,
                liftType = liftType,
                clipOriginRawMs = clipOriginRawMs,
                timeMapping = timeMapping,
                thresholds = thresholds,
                poseScaleNormPerCm = poseScaleNormPerCm,
                poseSizeReliable = poseSizeReliable,
                preferWaveSegmentation = true
            )
        }.onFailure {
            android.util.Log.w("OfflinePosePass", "trackPlate threw on set=$setId", it)
        }.getOrNull() ?: return PlateMeasurement(anchorJson, "tracker_exception")

        android.util.Log.i(
            "OfflinePosePass",
            "PlateTrack(set=$setId, lift=$liftType): usable=${tracked.usable} reps=${tracked.reps.size} lock=${tracked.lockedRepFraction} scale=${tracked.scalePxPerCm} (${tracked.scaleSource}) reason=${tracked.rejectionReason}"
        )
        if (tracked.edgeClipped && tracked.reps.isNotEmpty()) {
            return PlateMeasurement(anchorJson, tracked.rejectionReason, reps = tracked.reps, edgeClipped = true)
        }
        if (!tracked.usable || tracked.reps.isEmpty()) {
            return PlateMeasurement(anchorJson, tracked.rejectionReason ?: "low_lock_fraction")
        }

        return PlateMeasurement(anchorJson, reps = tracked.reps)
    }

    /** Apply PLT-21 to the reconciled body reps, then copy overlapping angles and cue marks once. */
    private suspend fun tryPlateTrackAndPersist(
        setId: Long,
        sessionId: Long,
        liftType: LiftType,
        videoFile: File?,
        clipOriginRawMs: Long,
        timeMapping: RecordingTimeMapping,
        aiRepTimesRaw: List<AiRepTime>,
        cachedAnchorJson: String?,
        settings: ModelAndAppSettings,
        thresholds: ThresholdConfig,
        existingPoseReps: List<SegmentedRep>,
        existingRuleEval: SetRuleEvaluation?,
        existingKinematicPayload: KinematicSetPayload?,
        existingCueLogs: List<CueLogEntry>,
        nowMs: Long,
        poseScaleNormPerCm: Double? = null,
        poseSizeReliable: Boolean = false,
        allowCloudLocator: Boolean = true,
        lifterFrames: List<PoseFrame> = emptyList(),
        /**
         * PLT-16: the saved pick of a set that is being measured again, when the phone had found that pick by
         * itself. The plate is looked for afresh on the phone; this pick stands in only when that search finds
         * nothing, and the cloud locator is not asked.
         */
        fallbackAnchorJson: String? = null,
        /** PLT-21: the reps the latest AI review counted; null without a review or without a count. */
        aiObservedRepCount: Int? = null,
        /**
         * PLT-21: the measured reps the set holds from body tracking after the AI review's false-rep removal. Null
         * when [existingPoseReps] are those reps already (the end of a set, an AI re-analysis).
         */
        bodyRepCountAfterAiReview: Int? = null,
        /** PLT-17 / PLT-21: the lifter picked this plate by hand just now, so its count is taken as it is. */
        plateWasPickedByHand: Boolean = false,
        earlyPlate: PlateMeasurement? = null
    ): PlateTrackAttempt {
        val measurement = measurePlate(
            setId = setId, sessionId = sessionId, liftType = liftType, videoFile = videoFile,
            clipOriginRawMs = clipOriginRawMs, timeMapping = timeMapping, aiRepTimesRaw = aiRepTimesRaw,
            cachedAnchorJson = cachedAnchorJson, settings = settings, thresholds = thresholds,
            nowMs = nowMs, poseScaleNormPerCm = poseScaleNormPerCm, poseSizeReliable = poseSizeReliable,
            allowCloudLocator = allowCloudLocator, lifterFrames = lifterFrames,
            fallbackAnchorJson = fallbackAnchorJson, earlier = earlyPlate
        )
        val anchorJson = measurement.anchorJson
        val plateReps = measurement.reps
        if (plateReps.isEmpty()) return PlateTrackAttempt(false, anchorJson, measurement.failureReason)

        // PLT-21: the plate's count needs a second counter. When it stands alone and body tracking and the AI
        // review agree with each other, the set keeps the body's reps; nothing is written here.
        if (!plateWasPickedByHand) {
            val bodyRepCount = bodyRepCountAfterAiReview ?: existingPoseReps.count { it.counted && !it.isFailedRep }
            val verdict = PlateCountAgreement.decide(
                plateRepCount = plateReps.size,
                bodyRepCount = bodyRepCount,
                aiObservedRepCount = aiObservedRepCount,
                thresholds = thresholds
            )
            if (verdict == PlateCountVerdict.KEEP_BODY_REPS) {
                android.util.Log.i(
                    "OfflinePosePass",
                    "PlateTrack(set=$setId): plate counted ${plateReps.size}, body tracking and the AI review both $bodyRepCount; the body's reps are kept"
                )
                return PlateTrackAttempt(
                    succeeded = false,
                    anchorJson = anchorJson,
                    failureReason = PlateCountAgreement.STOOD_ALONE_REASON,
                    plateCountStoodAlone = true,
                    plateRepCount = plateReps.size
                )
            }
        }

        val dao = database.dao()
        if (measurement.edgeClipped) {
            dao.deleteRepsForSet(setId)
            android.util.Log.i(
                "OfflinePosePass",
                "PlateTrack(set=$setId): edge-clipped (${measurement.failureReason}); keeping ${plateReps.size} count-only reps"
            )
            return PlateTrackAttempt(
                succeeded = false,
                anchorJson = anchorJson,
                failureReason = measurement.failureReason ?: "plate_edge_clipped",
                plateEdgeClipped = true,
                plateRepCount = plateReps.size
            )
        }
        val bestRepIdx = plateReps.maxByOrNull { it.meanConcentricVelocityMpS }?.repIndex ?: 1
        dao.deleteRepsForSet(setId)
        for (ptr in plateReps) {
            val matchedPose = existingPoseReps
                .filter { it.counted && !it.isFailedRep }
                .maxByOrNull { seg ->
                    val ovStart = max(seg.phaseTimestamps.repStartMs, ptr.phaseTimestamps.repStartMs)
                    val ovEnd = kotlin.math.min(seg.phaseTimestamps.repEndMs, ptr.phaseTimestamps.repEndMs)
                    (ovEnd - ovStart).coerceAtLeast(0L)
                }?.takeIf { seg ->
                    val ovStart = max(seg.phaseTimestamps.repStartMs, ptr.phaseTimestamps.repStartMs)
                    val ovEnd = kotlin.math.min(seg.phaseTimestamps.repEndMs, ptr.phaseTimestamps.repEndMs)
                    (ovEnd - ovStart) >= 250L
                }
            val matchedEval = matchedPose?.let { seg ->
                existingRuleEval?.repEvaluations?.firstOrNull { it.repNumber == seg.repNumber && it.counted && !it.isFailedRep }
            }
            val matchedKin = matchedPose?.let { seg ->
                existingKinematicPayload?.reps?.firstOrNull { it.repIndex == seg.repNumber }
            }

            val repId = dao.insertRep(
                RepEntity(
                    setId = setId,
                    repIndex = ptr.repIndex,
                    counted = true,
                    phaseTimestampsJson = json.encodeToString(PhaseTimestamps.serializer(), ptr.phaseTimestamps),
                    durationsJson = json.encodeToString(KinematicRepDurationsSec.serializer(), ptr.durations),
                    romCm = ptr.romCm,
                    barPathJson = json.encodeToString(ListSerializer(BarPathSampleCm.serializer()), ptr.barPathCm),
                    maxBarDeviationCm = ptr.maxHorizontalBarDeviationCm,
                    peakVelocityMpS = ptr.peakConcentricVelocityMpS,
                    meanVelocityMpS = ptr.meanConcentricVelocityMpS,
                    anglesAtKeyInstantsJson = matchedKin?.let {
                        json.encodeToString(KeyAnglesAtInstants.serializer(), it.keyAngles)
                    } ?: "{}",
                    hipShoulderRiseRatio = matchedKin?.hipVsShoulderRiseRatio,
                    faultsSummaryJson = json.encodeToString(
                        ListSerializer(String.serializer()),
                        matchedEval?.faults?.map { it.faultId } ?: emptyList()
                    ),
                    notEvaluatedJson = json.encodeToString(
                        ListSerializer(String.serializer()),
                        storedNotEvaluated(liftType, matchedEval, thresholds)
                    ),
                    isReference = ptr.repIndex == bestRepIdx
                )
            )
            if (matchedEval != null && matchedEval.faults.isNotEmpty()) {
                dao.insertFaults(
                    matchedEval.faults.map { f ->
                        val spokenCue = existingCueLogs.firstOrNull { it.faultIdOrEvent == f.faultId && it.spoken }
                        FaultEntity(
                            repId = repId,
                            faultId = f.faultId,
                            severity = f.severity,
                            confidence = f.confidence,
                            phase = f.phase.name,
                            frameRangeJson = """{"startFrame":${f.startFrameIndex},"endFrame":${f.endFrameIndex},"startMs":${f.startTimestampMs},"endMs":${f.endTimestampMs}}""",
                            measuredValue = f.measuredValue,
                            thresholdUsed = f.thresholdUsed,
                            cueSpoken = spokenCue != null,
                            cueText = spokenCue?.text,
                            momentMs = FaultMoments.momentFor(f),
                            metricUnit = FaultMoments.metricUnitFor(f.faultId, f.metricUnit)
                        )
                    }
                )
            }
        }
        return PlateTrackAttempt(true, anchorJson, plateRepCount = plateReps.size)
    }

    /**
     * DPT-1 / DPT-2 / M_CUE2: what a counted rep stores as not evaluated. While the phone does not measure squat depth
     * (SQ-1), heels (SQ-4), or top lockout (SQ-6), every counted squat rep carries those entries — including a rep
     * only the plate found, for which the body tracking has no evaluation.
     */
    private fun storedNotEvaluated(liftType: LiftType, eval: RepRuleEvaluation?, thresholds: ThresholdConfig): List<String> {
        val stored = eval?.notEvaluated?.map { "${it.faultId}:${it.reason}" } ?: emptyList()
        if (liftType != LiftType.BACK_SQUAT) return stored
        return buildList {
            addAll(stored)
            if (!thresholds.phoneMeasuresSquatDepth && !SquatDepthNotMeasured.appliesToStored(stored)) {
                add(SquatDepthNotMeasured.STORED_ENTRY)
            }
            if (!thresholds.phoneMeasuresSquatHeels && !SquatHeelsNotMeasured.appliesToStored(stored)) {
                add(SquatHeelsNotMeasured.STORED_ENTRY)
            }
            if (!thresholds.phoneMeasuresSquatLockout && !SquatLockoutNotMeasured.appliesToStored(stored)) {
                add(SquatLockoutNotMeasured.STORED_ENTRY)
            }
        }
    }

    private suspend fun persistRepsAndFaults(
        setId: Long,
        reps: List<SegmentedRep>,
        ruleEval: SetRuleEvaluation,
        kinematicPayload: KinematicSetPayload,
        cueLogs: List<CueLogEntry>
    ) {
        val dao = database.dao()
        for (repSeg in reps) {
            val repEval = if (repSeg.counted && !repSeg.isFailedRep) {
                ruleEval.repEvaluations.firstOrNull { it.repNumber == repSeg.repNumber && it.counted && !it.isFailedRep }
            } else {
                null
            }
            val kinematicRep = if (repSeg.counted && !repSeg.isFailedRep) {
                kinematicPayload.reps.firstOrNull { it.repIndex == repSeg.repNumber }
            } else {
                null
            }
            val repId = dao.insertRep(
                RepEntity(
                    setId = setId,
                    repIndex = repSeg.repNumber,
                    counted = repSeg.counted && !repSeg.isFailedRep,
                    // REC-4: Persist phase_timestamps in raw recording time t_rec!
                    phaseTimestampsJson = json.encodeToString(
                        PhaseTimestamps.serializer(),
                        repSeg.phaseTimestamps
                    ),
                    durationsJson = kinematicRep?.let {
                        json.encodeToString(
                            KinematicRepDurationsSec.serializer(),
                            it.durations
                        )
                    } ?: "{}",
                    romCm = repSeg.romCm,
                    barPathJson = kinematicRep?.let {
                        json.encodeToString(
                            ListSerializer(BarPathSampleCm.serializer()),
                            it.barPathCm
                        )
                    } ?: "[]",
                    maxBarDeviationCm = kinematicRep?.maxHorizontalBarDeviationCm ?: 0.0,
                    peakVelocityMpS = repSeg.peakConcentricVelocityMpS,
                    meanVelocityMpS = repSeg.meanConcentricVelocityMpS,
                    anglesAtKeyInstantsJson = kinematicRep?.let {
                        json.encodeToString(
                            KeyAnglesAtInstants.serializer(),
                            it.keyAngles
                        )
                    } ?: "{}",
                    hipShoulderRiseRatio = kinematicRep?.hipVsShoulderRiseRatio,
                    faultsSummaryJson = json.encodeToString(
                        ListSerializer(String.serializer()),
                        repEval?.faults?.map { it.faultId } ?: emptyList()
                    ),
                    notEvaluatedJson = json.encodeToString(
                        ListSerializer(String.serializer()),
                        repEval?.notEvaluated?.map { "${it.faultId}:${it.reason}" } ?: emptyList()
                    ),
                    isReference = (repSeg.counted && !repSeg.isFailedRep && repSeg.repNumber == ruleEval.bestRepNumber)
                )
            )
            if (repEval != null && repEval.faults.isNotEmpty()) {
                val faultEntities = repEval.faults.map { f ->
                    val spokenCue = cueLogs.firstOrNull { it.faultIdOrEvent == f.faultId && it.spoken }
                    FaultEntity(
                        repId = repId,
                        faultId = f.faultId,
                        severity = f.severity,
                        confidence = f.confidence,
                        phase = f.phase.name,
                        frameRangeJson = """{"startFrame":${f.startFrameIndex},"endFrame":${f.endFrameIndex},"startMs":${f.startTimestampMs},"endMs":${f.endTimestampMs}}""",
                        measuredValue = f.measuredValue,
                        thresholdUsed = f.thresholdUsed,
                        cueSpoken = spokenCue != null,
                        cueText = spokenCue?.text,
                        momentMs = FaultMoments.momentFor(f),
                        metricUnit = FaultMoments.metricUnitFor(f.faultId, f.metricUnit)
                    )
                }
                dao.insertFaults(faultEntities)
            }
        }
    }

    /**
     * POSE-12 / SEG-2: BlazePose's SSD person detector is trained for upright subjects and can drop a
     * horizontal bench-pressing lifter when a bumper plate briefly covers the head in portrait video.
     * Rotating the frame ±90° places the lying torso upright (shoulder above hip) for MediaPipe and then
     * un-rotates all 2D & 3D landmarks back into original video coordinates.
     */
    private data class NormCropRect(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double
    )

    private fun computeSubjectCropRect(existingFrames: List<PoseFrame>): NormCropRect {
        val coreIndices = listOf(
            LandmarkIndex.NOSE,
            LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER,
            LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST,
            LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP,
            LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE,
            LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE
        )
        val xs = mutableListOf<Double>()
        val ys = mutableListOf<Double>()
        for (f in existingFrames) {
            if (f.numPosesDetected < 1) continue
            for (idx in coreIndices) {
                val lm = f.imageLandmark(idx)
                if (lm.visibility >= 0.50 && lm.x in 0.01..0.99 && lm.y in 0.01..0.99) {
                    xs += lm.x
                    ys += lm.y
                }
            }
        }
        if (xs.size < 20) {
            return NormCropRect(left = 0.20, top = 0.15, right = 1.00, bottom = 0.88)
        }
        xs.sort()
        ys.sort()
        val p5X = xs[xs.size / 20]
        val p95X = xs[(xs.size * 19) / 20]
        val p5Y = ys[ys.size / 20]
        val p95Y = ys[(ys.size * 19) / 20]
        return NormCropRect(
            left = (p5X - 0.10).coerceIn(0.0, 0.45),
            top = (p5Y - 0.18).coerceIn(0.0, 0.45),
            right = (p95X + 0.08).coerceIn(0.55, 1.0),
            bottom = (p95Y + 0.14).coerceIn(0.55, 1.0)
        )
    }

    /**
     * POSE-12 / SEG-2: Recovers horizontal bench press videos where LIVE_STREAM lost its ROI behind a
     * bumper plate:
     *  1. Subject-cropped 0° 30-fps VIDEO pass (excludes competing background weight trees/racks and doubles
     *     effective resolution inside BlazePose's 224x224 person detector, then maps landmarks back to full frame).
     *  2. Subject-cropped 0° IMAGE pass (stateless per-frame re-detection inside the bench ROI).
     *  3. Upright ±90° VIDEO pass (rotates lying torso vertical and un-rotates 2D & 3D landmarks).
     */
    private fun recoverHorizontalBenchVideoOffline(
        videoFile: File,
        existingFrames: List<PoseFrame>,
        clipStartOffsetMs: Long,
        profileHeightCm: Double,
        overrideScalePxPerCm: Double?,
        thresholds: ThresholdConfig,
        aiObservedRepCount: Int?,
        countOnlyRepCount: Int?
    ): Pair<List<PoseFrame>, LocalizedSetResult>? {
        // A re-scan is only adopted when an independent count confirms its rep count; without one there is
        // nothing to check it against, so the (slow) re-scan is not attempted at all.
        if ((aiObservedRepCount ?: 0) <= 0 && (countOnlyRepCount ?: 0) <= 0) return null
        fun corroborated(loc: LocalizedSetResult): Boolean = RepCountReconciler.isRecoveredRepCountCorroborated(
            recoveredMeasuredReps = loc.stateMachineSnapshot.repCount,
            aiObservedRepCount = aiObservedRepCount,
            countOnlyRepCount = countOnlyRepCount
        )
        val subjectCrop = computeSubjectCropRect(existingFrames)
        val cropThresholds = thresholds.copy(
            segRefinement = thresholds.segRefinement.copy(
                poseMinDetectionConfidence = minOf(thresholds.poseMinDetectionConfidence, 0.35),
                poseMinPresenceConfidence = minOf(thresholds.poseMinPresenceConfidence, 0.35),
                poseMinTrackingConfidence = minOf(thresholds.poseMinTrackingConfidence, 0.30)
            )
        )

        val croppedPasses = listOf(
            Triple(RunningMode.VIDEO, 540, 80L)
        )
        for ((mode, maxEdge, stepMs) in croppedPasses) {
            val decoded = decodeVideoFramesOffline(
                videoFile = videoFile,
                runningMode = mode,
                maxEdgePx = maxEdge,
                thresholds = cropThresholds,
                preRotateDegrees = 0,
                stepMs = stepMs,
                cropNormRect = subjectCrop
            ).map { f -> f.copy(timestampMs = f.timestampMs + clipStartOffsetMs) }
            if (decoded.isEmpty()) continue
            val loc = SetLocalizer.localizeAndSegment(
                rawFrames = decoded,
                liftType = LiftType.BENCH_PRESS,
                profileHeightCm = profileHeightCm,
                overrideScalePxPerCm = overrideScalePxPerCm,
                thresholds = thresholds
            )
            val poseCnt = decoded.count { it.numPosesDetected > 0 }
            android.util.Log.i(
                "OfflinePosePass",
                "recoverHorizontalBench(${videoFile.name}, mode=$mode, crop=[${"%.2f".format(subjectCrop.left)}..${"%.2f".format(subjectCrop.right)}]): poses=$poseCnt/${decoded.size}, reps=${loc.stateMachineSnapshot.repCount}, failed=${loc.stateMachineSnapshot.failedRepCount}, co=${loc.countOnlyReps?.repCount}"
            )
            if (corroborated(loc)) {
                return decoded to loc
            }
        }

        val horizontalDxSamples = existingFrames.mapNotNull { f ->
            if (f.numPosesDetected < 1) return@mapNotNull null
            val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lh = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rh = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            val sh = if (rs.visibility >= ls.visibility) rs else ls
            val hp = if (rh.visibility >= lh.visibility) rh else lh
            if (sh.visibility < 0.45 || hp.visibility < 0.45) return@mapNotNull null
            val dx = sh.x - hp.x
            val dy = sh.y - hp.y
            if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) dx else null
        }.sorted()

        val candidateRotations = if (horizontalDxSamples.isNotEmpty()) {
            val medDx = horizontalDxSamples[horizontalDxSamples.size / 2]
            if (medDx < 0.0) listOf(90) else listOf(-90)
        } else {
            listOf(90, -90)
        }

        for (rotDeg in candidateRotations) {
            val decoded = decodeVideoFramesOffline(
                videoFile = videoFile,
                runningMode = RunningMode.VIDEO,
                maxEdgePx = 540,
                thresholds = thresholds,
                preRotateDegrees = rotDeg,
                stepMs = 80L
            ).map { f -> f.copy(timestampMs = f.timestampMs + clipStartOffsetMs) }
            if (decoded.isEmpty()) continue
            val loc = SetLocalizer.localizeAndSegment(
                rawFrames = decoded,
                liftType = LiftType.BENCH_PRESS,
                profileHeightCm = profileHeightCm,
                overrideScalePxPerCm = overrideScalePxPerCm,
                thresholds = thresholds
            )
            val poseCnt = decoded.count { it.numPosesDetected > 0 }
            android.util.Log.i(
                "OfflinePosePass",
                "recoverHorizontalBench(${videoFile.name}, mode=VIDEO, rot=$rotDeg): poses=$poseCnt/${decoded.size}, reps=${loc.stateMachineSnapshot.repCount}, failed=${loc.stateMachineSnapshot.failedRepCount}, co=${loc.countOnlyReps?.repCount}"
            )
            if (corroborated(loc)) {
                return decoded to loc
            }
        }
        return null
    }

    private fun decodeVideoFramesOffline(
        videoFile: File,
        runningMode: RunningMode = RunningMode.VIDEO,
        maxEdgePx: Int = 640,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        preRotateDegrees: Int = 0,
        stepMs: Long = 66L,
        cropNormRect: NormCropRect? = null
    ): List<PoseFrame> {
        if (!videoFile.exists() || videoFile.length() < 1024L) {
            return emptyList()
        }
        val retriever = MediaMetadataRetriever()
        val ownedDetector = if (poseDetector == null || runningMode != poseDetector.runningMode || preRotateDegrees != 0 || cropNormRect != null) {
            MediaPipePoseDetector(context = context, runningMode = runningMode, thresholds = thresholds)
        } else {
            null
        }
        val activeDetector = ownedDetector ?: poseDetector
        val rotMatrix = if (preRotateDegrees != 0) {
            Matrix().apply { postRotate(preRotateDegrees.toFloat()) }
        } else null
        val frames = mutableListOf<PoseFrame>()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val maxEdge = max(dispW, dispH).coerceAtLeast(1)
            val scale = (maxEdgePx.toDouble() / maxEdge).coerceAtMost(1.0)
            val scaledW = (dispW * scale).toInt().coerceAtLeast(160)
            val scaledH = (dispH * scale).toInt().coerceAtLeast(160)
            var idx = 0
            var tMs = 0L
            while (tMs <= durationMs) {
                val rawBmp = retriever.getScaledFrameAtTime(
                    tMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    scaledW,
                    scaledH
                ) ?: retriever.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                val bmp = if (rawBmp != null && rawBmp.config != Bitmap.Config.ARGB_8888) {
                    val copied = rawBmp.copy(Bitmap.Config.ARGB_8888, false)
                    rawBmp.recycle()
                    copied
                } else {
                    rawBmp
                }
                if (bmp != null && activeDetector != null) {
                    val origW = bmp.width
                    val origH = bmp.height
                    var cLeft = 0
                    var cTop = 0
                    var cWidth = origW
                    var cHeight = origH
                    val subBmp = if (cropNormRect != null) {
                        cLeft = (cropNormRect.left * origW).toInt().coerceIn(0, (origW - 64).coerceAtLeast(0))
                        cTop = (cropNormRect.top * origH).toInt().coerceIn(0, (origH - 64).coerceAtLeast(0))
                        val cRight = (cropNormRect.right * origW).toInt().coerceIn(cLeft + 64, origW)
                        val cBottom = (cropNormRect.bottom * origH).toInt().coerceIn(cTop + 64, origH)
                        cWidth = (cRight - cLeft).coerceAtLeast(1)
                        cHeight = (cBottom - cTop).coerceAtLeast(1)
                        Bitmap.createBitmap(bmp, cLeft, cTop, cWidth, cHeight)
                    } else {
                        bmp
                    }
                    val detBmp = if (rotMatrix != null) {
                        Bitmap.createBitmap(subBmp, 0, 0, subBmp.width, subBmp.height, rotMatrix, true)
                    } else {
                        subBmp
                    }
                    val rawPf = activeDetector.detectForVideoFrame(detBmp, idx, tMs)
                    if (detBmp !== subBmp) {
                        detBmp.recycle()
                    }
                    if (subBmp !== bmp) {
                        subBmp.recycle()
                    }
                    bmp.recycle()
                    if (rawPf != null) {
                        val unrotPf = if (preRotateDegrees != 0) {
                            unrotatePoseFrame(rawPf, cWidth, cHeight, preRotateDegrees)
                        } else {
                            rawPf
                        }
                        val mappedPf = if (cropNormRect != null) {
                            uncropPoseFrame(unrotPf, cLeft, cTop, cWidth, cHeight, origW, origH)
                        } else {
                            unrotPf
                        }
                        frames.add(mappedPf)
                    }
                }
                idx += 1
                tMs += stepMs
            }
        } catch (e: Throwable) {
            android.util.Log.w("OfflinePosePass", "decodeVideoFramesOffline(${videoFile.name}) stopped after ${frames.size} frames", e)
        } finally {
            ownedDetector?.close()
            runCatching { retriever.release() }
        }
        return frames
    }

    private fun uncropPoseFrame(
        pf: PoseFrame,
        cropLeftPx: Int,
        cropTopPx: Int,
        cropWidthPx: Int,
        cropHeightPx: Int,
        origWidthPx: Int,
        origHeightPx: Int
    ): PoseFrame {
        if (pf.numPosesDetected == 0) {
            return pf.copy(frameWidthPx = origWidthPx, frameHeightPx = origHeightPx)
        }
        val wDenom = origWidthPx.coerceAtLeast(1).toDouble()
        val hDenom = origHeightPx.coerceAtLeast(1).toDouble()
        return pf.copy(
            frameWidthPx = origWidthPx,
            frameHeightPx = origHeightPx,
            imageLandmarks = pf.imageLandmarks.map { lm ->
                Landmark2D(
                    x = (cropLeftPx + lm.x * cropWidthPx) / wDenom,
                    y = (cropTopPx + lm.y * cropHeightPx) / hDenom,
                    visibility = lm.visibility
                )
            }
        )
    }

    private fun unrotatePoseFrame(
        pf: PoseFrame,
        origWidthPx: Int,
        origHeightPx: Int,
        preRotateDegrees: Int
    ): PoseFrame {
        if (pf.numPosesDetected == 0) {
            return pf.copy(frameWidthPx = origWidthPx, frameHeightPx = origHeightPx)
        }
        return when (preRotateDegrees) {
            90 -> pf.copy(
                frameWidthPx = origWidthPx,
                frameHeightPx = origHeightPx,
                imageLandmarks = pf.imageLandmarks.map { lm ->
                    Landmark2D(x = lm.y, y = 1.0 - lm.x, visibility = lm.visibility)
                },
                worldLandmarks = pf.worldLandmarks.map { w ->
                    Landmark3D(x = w.y, y = -w.x, z = w.z, visibility = w.visibility)
                }
            )
            -90, 270 -> pf.copy(
                frameWidthPx = origWidthPx,
                frameHeightPx = origHeightPx,
                imageLandmarks = pf.imageLandmarks.map { lm ->
                    Landmark2D(x = 1.0 - lm.y, y = lm.x, visibility = lm.visibility)
                },
                worldLandmarks = pf.worldLandmarks.map { w ->
                    Landmark3D(x = -w.y, y = w.x, z = w.z, visibility = w.visibility)
                }
            )
            else -> pf
        }
    }

    /** CUE-12 (M_FB1): recent thumbs-down counts per faultId for [liftType], preserving raw feedback rows. */
    private suspend fun recentDeprioritizedFaultsForLift(
        liftType: LiftType,
        thresholds: ThresholdConfig,
        nowMs: Long
    ): Map<String, Int> {
        val rows = database.dao().getAllIssueFeedbackWithLift()
        if (rows.isEmpty()) return emptyMap()
        val unmuted = settingsRepository?.getCueUnmutedAtMs().orEmpty()
        val records = rows.map {
            com.example.formcoach.core.cues.IssueFeedbackRecord(
                lift = it.lift,
                faultId = it.issueFaultId,
                isThumbsDown = it.thumbs.equals("down", ignoreCase = true),
                createdAtMs = it.createdAt
            )
        }
        return com.example.formcoach.core.cues.FeedbackCuePolicy.evaluateForLift(
            lift = liftType.name,
            records = records,
            nowMs = nowMs,
            unmutedAtMs = unmuted,
            thresholds = thresholds
        ).recentDownCounts
    }
}
