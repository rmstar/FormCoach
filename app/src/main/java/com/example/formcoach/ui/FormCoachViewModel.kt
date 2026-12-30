package com.example.formcoach.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import com.example.formcoach.audio.CueAudioPlayer
import com.example.formcoach.audio.CueLatencySample
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.audio.FakeQuestionDictation
import com.example.formcoach.audio.FakeSummarySpeaker
import com.example.formcoach.audio.FakeVoiceCommandSource
import com.example.formcoach.audio.QuestionDictation
import com.example.formcoach.audio.SummarySpeaker
import com.example.formcoach.audio.VoiceCommandSource
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.GroundTruthRepLabel
import com.example.formcoach.core.eval.IssueEvaluationRating
import com.example.formcoach.core.gemini.CameraCheckContract
import com.example.formcoach.core.gemini.CameraCheckRequest
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.FollowUpCard
import com.example.formcoach.core.gemini.FollowUpContext
import com.example.formcoach.core.gemini.FollowUpContract
import com.example.formcoach.core.gemini.FollowUpRepNumbers
import com.example.formcoach.core.gemini.FollowUpTurn
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.live.PostRepEnrichmentCoordinator
import com.example.formcoach.core.live.PostRepEnrichmentDecision
import com.example.formcoach.core.overlay.PhaseNormalizedRepSequence
import com.example.formcoach.core.overlay.ReferenceRepGhostCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.PlateTravelCheck
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.state.SquatVariantClassifier
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.RecordingClockAligner
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.data.StagedWorkoutBackup
import com.example.formcoach.data.StorageRetentionManager
import com.example.formcoach.data.StorageStatusSummary
import com.example.formcoach.data.WorkoutBackupException
import com.example.formcoach.data.WorkoutBackupRepository
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.FeedbackEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
import com.example.formcoach.data.db.IssueQuestionEntity
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.db.SetEvalRatingEntity
import com.example.formcoach.data.db.SnippetEntity
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.data.settings.UsageLedgerEntry
import com.example.formcoach.data.settings.UsageSummary
import com.example.formcoach.dev.CorpusBundleExporter
import com.example.formcoach.dev.DeviceSelfTest
import com.example.formcoach.dev.DeviceSelfTestReport
import com.example.formcoach.dev.DiagnosticsBundleExporter
import com.example.formcoach.dev.LandmarkRecorder
import com.example.formcoach.dev.LandmarkReplayer
import com.example.formcoach.dev.ReplaySessionResult
import com.example.formcoach.dev.Section19VariantConfig
import com.example.formcoach.dev.StarterFixtures
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.DebriefUploadGate
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FollowUpMessages
import com.example.formcoach.gemini.FollowUpRequest
import com.example.formcoach.gemini.FollowUpResponse
import com.example.formcoach.gemini.GeminiClient
import com.example.formcoach.gemini.GeminiInspectorSnapshot
import com.example.formcoach.gemini.GeminiInspectorStore
import com.example.formcoach.gemini.NetworkStatusProvider
import com.example.formcoach.gemini.NetworkStatusSnapshot
import com.example.formcoach.gemini.PostRepEnrichmentRequest
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.gemini.UploadGateDecision
import com.example.formcoach.pipeline.FakeThermalMonitor
import com.example.formcoach.pipeline.AiReviewTrigger
import com.example.formcoach.pipeline.LiveRecordingClaims
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.ProcessedSetBundle
import com.example.formcoach.pipeline.ReplaySpeedMode
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.ThermalMonitor
import com.example.formcoach.pipeline.ThermalStateSnapshot
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

data class SetSetupUiState(
    val liftType: LiftType = LiftType.DEADLIFT,
    val liftVariant: LiftVariant = LiftVariant.CONVENTIONAL,
    val variantLockedByUser: Boolean = false,
    val loadText: String = "",
    val loadUnits: LoadUnits = LoadUnits.LB,
    val targetRepsText: String = "5",
    val cueTimingMode: CueTimingMode = CueTimingMode.MODE_A,
    val cameraFacing: CameraFacing = CameraFacing.REAR,
    val autoEndSetEnabled: Boolean = true,
    val startCountdownSec: Int = 0
)

data class SetReviewDetailState(
    val setEntity: SetEntity? = null,
    val reps: List<RepEntity> = emptyList(),
    val cueLogs: List<CueLogEntity> = emptyList(),
    val report: CoachReportEntity? = null,
    val snippets: List<SnippetEntity> = emptyList(),
    val processedBundle: ProcessedSetBundle? = null,
    val smoothedFrames: List<PoseFrame> = emptyList(),
    val streamingSummary: String = "",
    val isAnalyzing: Boolean = false,
    val isMeasuringPlate: Boolean = false,
    val plateMeasureNotice: String? = null,
    val exportedFixtureName: String? = null,
    val groundTruthLabels: List<GroundTruthRepLabelEntity> = emptyList(),
    val feedbackByIssueIndex: Map<Int, String> = emptyMap(),
    val exportedCorpusBundlePath: String? = null,
    val activeBaselineEntity: BaselineEntity? = null,
    val referenceGhostSequence: PhaseNormalizedRepSequence? = null,
    /** Detected faults of this set (with exact moments) for the Video tab Issues row and scrub markers. */
    val faults: List<FaultEntity> = emptyList(),
    /**
     * S2S-3: when the set the shown review was compared with was recorded (epoch ms); null when the review names
     * no such set, or that set has since been deleted.
     */
    val comparedWithSetRecordedAtMs: Long? = null,
    /**
     * PLT-19: the typical bar travel (cm) of each of the lifter's other plate-measured sets of this set's lift and
     * variation. Empty when this set is not measured from the plate. The review screen compares the set with them.
     */
    val otherPlateSetsTravelCm: List<Double> = emptyList()
)

/** ASK-1: what an Ask AI section under a feedback card is doing right now. */
data class AskAiCardState(
    val pending: Boolean = false,
    /** Plain-English reason the last question got no answer; null when there is nothing to report. */
    val error: String? = null
)

class FormCoachController(
    val context: Context,
    val database: FormCoachDatabase,
    val settingsRepository: SettingsRepository,
    var geminiClient: GeminiClient = FakeGeminiClient(),
    val networkStatusProvider: NetworkStatusProvider? = null,
    val summarySpeaker: SummarySpeaker = FakeSummarySpeaker(),
    val cueAudioPlayer: CueAudioPlayer = FakeCueAudioPlayer(),
    val thermalMonitor: ThermalMonitor = FakeThermalMonitor(),
    val voiceCommandSource: VoiceCommandSource = FakeVoiceCommandSource(),
    val questionDictation: QuestionDictation = FakeQuestionDictation(),
    var preferLiveCameraByDefault: Boolean = false,
    private val clock: Clock = SystemClock,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val appSettingsState: StateFlow<ModelAndAppSettings> = settingsRepository.appSettingsFlow
        .stateIn(scope, SharingStarted.Eagerly, ModelAndAppSettings())

    val thresholdsState: StateFlow<ThresholdConfig> = settingsRepository.thresholdsFlow
        .stateIn(scope, SharingStarted.Eagerly, ThresholdConfig.DEFAULTS)

    val usageSummaryState: StateFlow<UsageSummary> = settingsRepository.usageSummaryFlow
        .stateIn(scope, SharingStarted.Eagerly, UsageSummary())

    val usageLedgerState: StateFlow<List<UsageLedgerEntry>> = settingsRepository.usageLedgerFlow
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val inspectorSnapshotState: StateFlow<GeminiInspectorSnapshot?> = GeminiInspectorStore.lastSnapshotFlow

    val thermalStateFlow: StateFlow<ThermalStateSnapshot> = thermalMonitor.thermalStateFlow

    val lastCueLatencyFlow: StateFlow<CueLatencySample?> = cueAudioPlayer.lastLatencySampleFlow

    val allSetsState: StateFlow<List<SetEntity>> = database.dao().observeAllSets()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val allRepsState: StateFlow<List<RepEntity>> = database.dao().observeAllReps()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val allFaultsState: StateFlow<List<FaultEntity>> = database.dao().observeAllFaults()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val allReportsState: StateFlow<List<CoachReportEntity>> = database.dao().observeAllCoachReports()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** CUE-12 (M_FB1): All persisted per-issue thumbs feedback joined with lift and report timestamp. */
    val allIssueFeedbackState: StateFlow<List<com.example.formcoach.data.db.FeedbackWithLiftRow>> =
        database.dao().observeAllIssueFeedbackWithLift()
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** CUE-12 (M_FB1): Per-`(lift:faultId)` unmute timestamps (epoch ms). Raw feedback rows are preserved. */
    val cueUnmutedAtMsState: StateFlow<Map<String, Long>> = settingsRepository.cueUnmutedAtMsFlow
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** M_UX3 (ADR 22): UI-only Trends view preferences (last viewed variation & pinned benchmarks). */
    val lastViewedTrendVariantState: StateFlow<String?> = settingsRepository.lastViewedTrendVariantFlow
        .stateIn(scope, SharingStarted.Eagerly, null)

    val pinnedTrendBenchmarksState: StateFlow<Map<String, String>> = settingsRepository.pinnedTrendBenchmarksFlow
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val _storageStatusState = MutableStateFlow(StorageStatusSummary())
    val storageStatusState: StateFlow<StorageStatusSummary> = _storageStatusState.asStateFlow()

    val lifterProfileState: StateFlow<LifterProfileEntity?> = database.dao().observePrimaryLifterProfile()
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val _allBaselinesState = MutableStateFlow<List<BaselineEntity>>(emptyList())
    val allBaselinesState: StateFlow<List<BaselineEntity>> = _allBaselinesState.asStateFlow()

    private val _setupState = MutableStateFlow(
        SetSetupUiState(startCountdownSec = if (preferLiveCameraByDefault) 5 else 0)
    )
    val setupState: StateFlow<SetSetupUiState> = _setupState.asStateFlow()

    private val _reviewDetailState = MutableStateFlow(SetReviewDetailState())
    val reviewDetailState: StateFlow<SetReviewDetailState> = _reviewDetailState.asStateFlow()

    /** ASK-6: every follow-up question stored for the set that is open in review, oldest first. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val issueQuestionsState: StateFlow<List<IssueQuestionEntity>> = _reviewDetailState
        .map { it.setEntity?.id }
        .distinctUntilChanged()
        .flatMapLatest { setId ->
            if (setId == null) flowOf(emptyList()) else database.dao().observeIssueQuestionsForSet(setId)
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** ASK-1: pending / error state per feedback card, keyed by [askAiCardKey]. */
    private val _askAiCardStates = MutableStateFlow<Map<String, AskAiCardState>>(emptyMap())
    val askAiCardStates: StateFlow<Map<String, AskAiCardState>> = _askAiCardStates.asStateFlow()

    val networkStatusState: StateFlow<NetworkStatusSnapshot> =
        networkStatusProvider?.statusFlow ?: MutableStateFlow(NetworkStatusSnapshot()).asStateFlow()

    // Bounded LRU cache of parsed PoseFrame streams so History -> Set Review opens instantaneously
    private val landmarkFramesCache: MutableMap<Long, List<PoseFrame>> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, List<PoseFrame>>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<PoseFrame>>?): Boolean = size > 6
        }
    )
    private val prefetchingSetIds: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())

    private val _selfTestReport = MutableStateFlow<DeviceSelfTestReport?>(null)
    val selfTestReport: StateFlow<DeviceSelfTestReport?> = _selfTestReport.asStateFlow()

    private val _lastReplayResult = MutableStateFlow<ReplaySessionResult?>(null)
    val lastReplayResult: StateFlow<ReplaySessionResult?> = _lastReplayResult.asStateFlow()

    private val _lastExportedDiagnosticsFile = MutableStateFlow<File?>(null)
    val lastExportedDiagnosticsFile: StateFlow<File?> = _lastExportedDiagnosticsFile.asStateFlow()

    /** DATA-1..3 (ADR 20): Settings → Workout data export/backup/restore UI state. */
    private val _workoutDataUiState = MutableStateFlow(WorkoutDataUiState())
    val workoutDataUiState: StateFlow<WorkoutDataUiState> = _workoutDataUiState.asStateFlow()
    private val workoutDataLock = Any()
    private var workoutDataJob: Job? = null
    private var pendingStagedBackup: StagedWorkoutBackup? = null

    private fun newWorkoutBackupRepository(): WorkoutBackupRepository = WorkoutBackupRepository(
        context = context,
        database = database,
        clock = clock,
        operationMutex = repairHistoryMutex,
        activeApiKeyProvider = { settingsRepository.apiKeyStore.getApiKey() }
    )

    // GEM-7/17: a result belongs to the review that requested it, not whichever set
    // is in front when the network returns. Serialize invalidation with speech dispatch.
    private val reviewLock = Any()
    private var reviewOwner = Any()
    private var reviewVisible = true

    fun setReviewVisible(visible: Boolean) = synchronized(reviewLock) {
        reviewVisible = visible
        if (!visible) {
            reviewOwner = Any()
            summarySpeaker.stop()
        }
    }

    private fun beginReview(state: SetReviewDetailState? = null): Any = synchronized(reviewLock) {
        summarySpeaker.stop()
        reviewOwner = Any()
        if (state != null) _reviewDetailState.value = state
        reviewOwner
    }

    private fun currentReviewOwner(): Any = synchronized(reviewLock) { reviewOwner }

    private fun summaryCallback(owner: Any, silent: Boolean): (String) -> Unit {
        var spoken = false
        return { summary ->
            synchronized(reviewLock) {
                if (reviewOwner === owner && summary.isNotBlank()) {
                    _reviewDetailState.value = _reviewDetailState.value.copy(streamingSummary = summary)
                    if (reviewVisible && !spoken && !silent) {
                        spoken = true
                        summarySpeaker.speakSummaryIfEligible(summary, isUserOnActiveScreen = true, silentMode = false)
                    }
                }
            }
        }
    }

    init {
        scope.launch {
            database.dao().observeAllBaselines().collect { list ->
                _allBaselinesState.value = list
            }
        }
        networkStatusProvider?.let { netProvider ->
            scope.launch {
                netProvider.statusFlow.collect { snap ->
                    if (snap.hasInternet) {
                        drainQueuedSetsIfEligible()
                    }
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val persistedSettings = settingsRepository.getAppSettings()
                val persistedThresholds = settingsRepository.getThresholds()
                _setupState.value = _setupState.value.copy(autoEndSetEnabled = persistedSettings.autoEndSetEnabled)
                val retention = StorageRetentionManager(context, database, clock)
                _storageStatusState.value = retention.enforceRetentionAndEvaluateStorage(
                    appSettings = persistedSettings,
                    thresholds = persistedThresholds
                )
            }
            kotlinx.coroutines.delay(600L)
            if (preferLiveCameraByDefault) {
                reconcileAndRepairRealWorkoutHistory()
            }
        }
    }

    // TRK-6: the counting-only notice the last live set was given, and when
    private var lastCountingOnlyNotice: Pair<String, Long>? = null

    /** TRK-6: called when a live set ends, with the notice it was given (null for none). */
    fun rememberCountingOnlyNotice(notice: String?) {
        lastCountingOnlyNotice = notice?.let { it to clock.nowMs() }
    }

    /**
     * TRK-6: the notice of the previous live set, when that set ended at most frmShortNoticeWindowMin ago. A set
     * that gets the same notice is told in its short form ("Counting only."); after a longer break, or after the
     * app was restarted, the whole sentence is said again.
     */
    fun countingOnlyNoticeOfPreviousSet(thresholds: ThresholdConfig = thresholdsState.value): String? {
        val (notice, endedAtMs) = lastCountingOnlyNotice ?: return null
        val windowMs = (thresholds.frmShortNoticeWindowMin * 60_000.0).toLong()
        return notice.takeIf { clock.nowMs() - endedAtMs in 0L..windowMs }
    }

    fun updateSetupState(transform: (SetSetupUiState) -> SetSetupUiState) {
        _setupState.value = transform(_setupState.value)
    }

    fun updateAppSettings(transform: (ModelAndAppSettings) -> ModelAndAppSettings) {
        scope.launch(Dispatchers.IO) {
            settingsRepository.updateAppSettings(transform)
        }
    }

    fun selectLiftForNewSet(liftType: LiftType) {
        _setupState.value = _setupState.value.copy(
            liftType = liftType,
            liftVariant = SetProcessingRequest.defaultVariantFor(liftType),
            variantLockedByUser = false
        )
    }

    fun activePersonalBaselineFor(liftType: LiftType, variant: LiftVariant): PersonalBaseline? {
        val list = allBaselinesState.value
        val match = list.firstOrNull { it.lift == liftType.name && it.variant == variant.name }
            ?: list.firstOrNull { it.lift == liftType.name }
            ?: return null
        val resolvedVar = runCatching { LiftVariant.valueOf(match.variant) }.getOrDefault(variant)
        return BaselineCalculator.toPersonalBaselineFromStored(
            liftType = liftType,
            variant = resolvedVar,
            startAnglesJson = match.startAnglesJson,
            romCm = match.romCm,
            referenceRepId = match.referenceRepId
        )
    }

    fun acknowledgeDisclaimer(heightCm: Double = 175.0, apiKey: String = "") {
        scope.launch {
            if (apiKey.isNotBlank()) {
                settingsRepository.apiKeyStore.setApiKey(apiKey)
            }
            settingsRepository.updateAppSettings { it.copy(disclaimerAcknowledged = true) }
            val existing = database.dao().getPrimaryLifterProfile()
            database.dao().upsertLifterProfile(
                LifterProfileEntity(
                    id = existing?.id ?: 0L,
                    heightCm = heightCm,
                    units = appSettingsState.value.defaultUnits.symbol,
                    experienceLevel = existing?.experienceLevel ?: "INTERMEDIATE",
                    coachNotes = existing?.coachNotes ?: "",
                    createdAt = existing?.createdAt ?: clock.nowMs()
                )
            )
        }
    }

    fun saveLifterProfile(
        heightCm: Double,
        units: LoadUnits,
        experienceLevel: String,
        coachNotes: String
    ) {
        scope.launch {
            val existing = database.dao().getPrimaryLifterProfile()
            database.dao().upsertLifterProfile(
                LifterProfileEntity(
                    id = existing?.id ?: 0L,
                    heightCm = heightCm,
                    units = units.symbol,
                    experienceLevel = experienceLevel,
                    coachNotes = coachNotes,
                    createdAt = existing?.createdAt ?: clock.nowMs()
                )
            )
            settingsRepository.updateAppSettings { it.copy(defaultUnits = units, defaultUnitsUserSelected = true) }
            _setupState.value = _setupState.value.copy(loadUnits = units)
        }
    }

    /**
     * Runs a recorded or imported fixture set through OfflinePosePass -> SetLocalizer -> RulesEngine ->
     * CueArbiter -> GeminiClient -> SnippetCutter -> Room persistence.
     */
    suspend fun executeSetAnalysisFromSpec(
        spec: SyntheticSetSpec,
        debriefMode: DebriefMode = DebriefMode.DEEP,
        runGeminiDebrief: Boolean = true
    ): ProcessedSetBundle {
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(spec)
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val videoFile = File(setsDir, "set_${clock.nowMs()}_${spec.liftType.name.lowercase()}.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(videoFile)
        return executeSetAnalysisFromFrames(
            rawFrames = rawFrames,
            rawVideoFile = videoFile,
            liftType = spec.liftType,
            liftVariant = spec.variant,
            lifterHeightCm = lifterProfileState.value?.heightCm ?: spec.anthropometry.heightCm,
            overrideScalePxPerCm = spec.scalePxPerCm,
            debriefMode = debriefMode,
            runGeminiDebrief = runGeminiDebrief
        )
    }

    suspend fun importStarterFixture(preset: StarterFixtures.StarterFixturePreset): ProcessedSetBundle {
        _setupState.value = _setupState.value.copy(
            liftType = preset.spec.liftType,
            liftVariant = preset.spec.variant
        )
        return executeSetAnalysisFromSpec(preset.spec)
    }

    suspend fun executeSetAnalysisFromFrames(
        rawFrames: List<PoseFrame>,
        rawVideoFile: File,
        liftType: LiftType = _setupState.value.liftType,
        liftVariant: LiftVariant = _setupState.value.liftVariant,
        lifterHeightCm: Double = lifterProfileState.value?.heightCm ?: 175.0,
        overrideScalePxPerCm: Double? = null,
        debriefMode: DebriefMode = DebriefMode.DEEP,
        runGeminiDebrief: Boolean = true
    ): ProcessedSetBundle {
        val owner = beginReview(SetReviewDetailState(isAnalyzing = true))
        val setup = _setupState.value
        val recordingName = StorageRetentionManager.recordingNameOf(rawVideoFile.path)
        val claimed = LiveRecordingClaims.tryClaim(recordingName)
        return try {
            val pass = OfflinePosePass(
                context = context,
                database = database,
                geminiClient = geminiClient,
                settingsRepository = settingsRepository,
                networkStatusProvider = networkStatusProvider,
                clock = clock
            )
            val bundle = pass.processRecordedSet(
                request = SetProcessingRequest(
                    liftType = liftType,
                    liftVariant = liftVariant,
                    variantLockedByUser = setup.variantLockedByUser && setup.liftType == liftType,
                    loadKgOrLb = setup.loadText.toDoubleOrNull(),
                    // New sets inherit the lifter's default units (lb unless they picked kg) when no weight was typed
                    loadUnits = if (setup.loadText.isBlank()) appSettingsState.value.defaultUnits else setup.loadUnits,
                    targetReps = setup.targetRepsText.toIntOrNull(),
                    cueTimingMode = setup.cueTimingMode,
                    cameraFacing = setup.cameraFacing,
                    lifterHeightCm = lifterHeightCm,
                    rawVideoFile = rawVideoFile,
                    preRecordedFrames = rawFrames.ifEmpty { null },
                    overrideScalePxPerCm = overrideScalePxPerCm,
                    thresholds = thresholdsState.value,
                    appSettings = appSettingsState.value,
                    debriefMode = debriefMode,
                    runGeminiDebrief = runGeminiDebrief
                ),
                onStreamingSummary = summaryCallback(owner, setup.cueTimingMode == CueTimingMode.MODE_C)
            )

            // FB-4: the AI review saw a different lift; the set is re-run and reviewed again as that lift.
            val liftCorrected = runCatching { pass.correctLiftIfPending(bundle.setId) }.getOrDefault(false)
            loadOwnedReview(bundle.setId, bundle.takeUnless { liftCorrected }, owner)
            bundle
        } finally {
            if (claimed) LiveRecordingClaims.release(recordingName)
        }
    }

    /**
     * POSE-12, FRM-9, SEG-1..7, CUE-1..11:
     * Runs the post-set offline pass over a completed LiveCoachingSession, letting the offline
     * video pose pass (RunningMode.VIDEO) take precedence when a real video recording exists while
     * preserving live-emitted CueLogs and any FRM-9 degraded-framing note.
     */
    suspend fun executeSetAnalysisFromLiveSummary(
        liveSummary: LiveCompletedSetSummary,
        rawVideoFile: File?,
        debriefMode: DebriefMode = DebriefMode.DEEP,
        runGeminiDebrief: Boolean = true,
        videoStartOffsetMs: Long = 0L
    ): ProcessedSetBundle {
        val recordingName = StorageRetentionManager.recordingNameOf(rawVideoFile?.path)
        val claimed = LiveRecordingClaims.tryClaim(recordingName)
        return try {
            analyzeLiveSet(
                liveSummary,
                rawVideoFile,
                debriefMode,
                runGeminiDebrief,
                videoStartOffsetMs,
                beginReview(SetReviewDetailState(isAnalyzing = true)),
                _setupState.value
            )
        } finally {
            if (claimed) LiveRecordingClaims.release(recordingName)
        }
    }

    private suspend fun analyzeLiveSet(
        liveSummary: LiveCompletedSetSummary,
        rawVideoFile: File?,
        debriefMode: DebriefMode,
        runGeminiDebrief: Boolean,
        videoStartOffsetMs: Long,
        owner: Any,
        setup: SetSetupUiState
    ): ProcessedSetBundle {
        val maxOffsetMs = thresholdsState.value.camMaxVideoStartOffsetMs.toLong().coerceAtLeast(0L)
        val effectiveOffsetMs = if (videoStartOffsetMs in 1L..maxOffsetMs) videoStartOffsetMs else 0L
        val alignedSummary = if (effectiveOffsetMs > 0L) {
            android.util.Log.i(
                "FormCoach",
                "M_START1: aligning live landmarks and cues by ${effectiveOffsetMs}ms to recorded video start"
            )
            RecordingClockAligner.alignLiveSummary(liveSummary, effectiveOffsetMs)
        } else {
            liveSummary
        }
        val effectiveVideoFile = if (rawVideoFile != null && rawVideoFile.exists()) {
            rawVideoFile
        } else {
            val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
            File(setsDir, "live_set_${clock.nowMs()}_${alignedSummary.liftType.name.lowercase()}.mp4").also {
                VideoProcessor.writeSyntheticTestMp4IfNeeded(it)
            }
        }
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        val bundle = pass.processRecordedSet(
            request = SetProcessingRequest(
                liftType = alignedSummary.liftType,
                liftVariant = alignedSummary.variant,
                variantLockedByUser = setup.variantLockedByUser && setup.liftType == alignedSummary.liftType,
                loadKgOrLb = setup.loadText.toDoubleOrNull(),
                // New sets inherit the lifter's default units (lb unless they picked kg) when no weight was typed
                loadUnits = if (setup.loadText.isBlank()) appSettingsState.value.defaultUnits else setup.loadUnits,
                targetReps = setup.targetRepsText.toIntOrNull(),
                cueTimingMode = setup.cueTimingMode,
                cameraFacing = setup.cameraFacing,
                lifterHeightCm = alignedSummary.profileHeightCm,
                rawVideoFile = effectiveVideoFile,
                preRecordedFrames = alignedSummary.recordedFrames.map { it.rawFrame }.ifEmpty { null },
                overrideScalePxPerCm = if ((rawVideoFile != null && rawVideoFile.exists()) || alignedSummary.recordedFrames.size >= 15) {
                    null
                } else {
                    alignedSummary.scalePxPerCm
                },
                thresholds = thresholdsState.value,
                appSettings = appSettingsState.value,
                debriefMode = debriefMode,
                runGeminiDebrief = runGeminiDebrief,
                liveCueLogs = alignedSummary.cueLogs,
                liveFramingDegradedNote = alignedSummary.framingDegradedNote,
                preferOfflineVideoPosePass = true
            ),
            onStreamingSummary = summaryCallback(owner, setup.cueTimingMode == CueTimingMode.MODE_C)
        )
        // FB-4: the AI review saw a different lift; the set is re-run and reviewed again as that lift.
        val liftCorrected = runCatching { pass.correctLiftIfPending(bundle.setId) }.getOrDefault(false)
        loadOwnedReview(bundle.setId, bundle.takeUnless { liftCorrected }, owner)
        return bundle
    }

    /**
     * GEM-1, GEM-6, DEV-5:
     * Re-analyzes an existing set (queued offline set -> Analyze now, Quick debrief Flash,
     * Deep re-analyze with MEDIUM thinking + HIGH video resolution, or DEV-5 Request Inspector variant).
     */
    suspend fun reanalyzeSet(
        setId: Long,
        mode: DebriefMode = DebriefMode.DEEP,
        deepHighDetail: Boolean = false,
        variantOverride: Section19VariantConfig? = null,
        customPromptAddendum: String? = null
    ): CoachReportEntity? {
        val owner = beginReview(_reviewDetailState.value.copy(isAnalyzing = true))
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        val updatedReport = pass.reanalyzeExistingSet(
            setId = setId,
            mode = variantOverride?.mode ?: mode,
            overrideSamplingFps = variantOverride?.samplingFps,
            overrideVideoResolution = variantOverride?.videoResolution
                ?: if (deepHighDetail) MediaResolution.HIGH else null,
            overrideThinkingLevel = variantOverride?.thinkingLevel
                ?: if (deepHighDetail) ThinkingLevel.MEDIUM else null,
            overrideAgenticMode = variantOverride?.agenticMode,
            customPromptAddendum = customPromptAddendum,
            trigger = AiReviewTrigger.BUTTON,
            onStreamingSummary = summaryCallback(owner, appSettingsState.value.cueTimingMode == CueTimingMode.MODE_C)
        )
        loadOwnedReview(setId, _reviewDetailState.value.processedBundle?.takeIf { it.setId == setId }, owner)
        return updatedReport
    }

    /** FB-4: puts back the lift the set was filmed as after the app relabelled it. */
    suspend fun undoLiftRelabel(setId: Long) {
        OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        ).undoLiftRelabel(setId)
        loadSetReview(setId)
    }

    /** PLT-1..PLT-5, PLT-14..PLT-16: measures bar speed & bar path on an existing set (offline-first, zero upload). */
    suspend fun measurePlateForSet(setId: Long): Boolean {
        _reviewDetailState.value = _reviewDetailState.value.copy(
            isMeasuringPlate = true,
            plateMeasureNotice = null
        )
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        val failureMessage = runCatching { pass.trackPlateForExistingSet(setId) }
            .getOrElse { "Couldn't measure bar speed for this set (${it.message ?: "unexpected error"})." }
        loadSetReview(setId, _reviewDetailState.value.processedBundle)
        _reviewDetailState.value = _reviewDetailState.value.copy(
            isMeasuringPlate = false,
            plateMeasureNotice = failureMessage
        )
        return failureMessage == null
    }

    /** PLT-17: 100% offline measurement from a user-tapped barbell plate anchor & diameter. */
    suspend fun measurePlateWithManualAnchor(
        setId: Long,
        anchorBox: com.example.formcoach.core.gemini.PlateAnchorBox
    ): Boolean {
        _reviewDetailState.value = _reviewDetailState.value.copy(
            isMeasuringPlate = true,
            plateMeasureNotice = null
        )
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        val failureMessage = runCatching { pass.trackPlateWithManualAnchor(setId, anchorBox) }
            .getOrElse { "Couldn't measure bar speed from the marked plate (${it.message ?: "unexpected error"})." }
        loadSetReview(setId, _reviewDetailState.value.processedBundle)
        _reviewDetailState.value = _reviewDetailState.value.copy(
            isMeasuringPlate = false,
            plateMeasureNotice = failureMessage
        )
        return failureMessage == null
    }

    /**
     * GEM-1: Automatically drains queued sets when network connectivity satisfies UploadPolicy.
     */
    suspend fun drainQueuedSetsIfEligible(): Int {
        val net = networkStatusProvider ?: return 0
        val settings = settingsRepository.getAppSettings()
        val hasKey = settingsRepository.apiKeyStore.getApiKey().isNotBlank() || geminiClient !is RealGeminiClient
        val decision = DebriefUploadGate.evaluate(
            policy = settings.uploadPolicy,
            hasApiKey = hasKey,
            network = net.currentStatus()
        )
        if (decision != UploadGateDecision.PROCEED_NOW) return 0

        val queued = database.dao().getQueuedSets()
        var drained = 0
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        for (set in queued) {
            val res = pass.reanalyzeExistingSet(setId = set.id, mode = DebriefMode.DEEP, trigger = AiReviewTrigger.QUEUED_UPLOAD)
            if (res != null) drained += 1
        }
        val owner = currentReviewOwner()
        val currentId = _reviewDetailState.value.setEntity?.id
        if (currentId != null && queued.any { it.id == currentId }) {
            loadOwnedReview(currentId, null, owner)
        }
        return drained
    }

    /**
     * Instantaneous (< 1 ms) synchronous transition into Post-Set Review from Workout History:
     * populates SetEntity, Reps, CoachReport, and any pre-warmed PoseFrames immediately from
     * in-memory StateFlows so navigation happens on the very first frame without waiting on
     * SQLite queries, 15 MB JSON parsing, or video frame decoding.
     */
    fun openSetReviewFast(setId: Long) {
        val owner = beginReview()
        val fastSet = allSetsState.value.firstOrNull { it.id == setId }
        val fastReps = allRepsState.value.filter { it.setId == setId }.sortedBy { it.repIndex }
        val fastReport = allReportsState.value.firstOrNull { it.setId == setId }
        val cachedFrames = landmarkFramesCache[setId].orEmpty()
        val fastBaseline = fastSet?.let { s ->
            allBaselinesState.value.firstOrNull { it.lift == s.lift && it.variant == s.variant }
                ?: allBaselinesState.value.firstOrNull { it.lift == s.lift }
        }
        val fastGhostSeq = computeReferenceGhostSequence(fastSet, fastReps, cachedFrames, fastBaseline)
        val fastRepIds = fastReps.map { it.id }.toSet()
        _reviewDetailState.value = SetReviewDetailState(
            faults = allFaultsState.value.filter { it.repId in fastRepIds },
            setEntity = fastSet,
            reps = fastReps,
            report = fastReport,
            smoothedFrames = cachedFrames,
            streamingSummary = fastReport?.summary.orEmpty(),
            isAnalyzing = false,
            activeBaselineEntity = fastBaseline,
            referenceGhostSequence = fastGhostSeq
        )
        scope.launch(Dispatchers.IO) {
            loadOwnedReview(setId, null, owner)
        }
    }

    /**
     * Pre-warms LandmarkStreamFile JSON parsing on background threads for the top recent sets
     * while the user is browsing Workout History so tapping any card has frames ready in RAM.
     */
    fun prefetchHistoryLandmarks(setIds: List<Long>) {
        val candidates = setIds.take(4).filter { id ->
            !landmarkFramesCache.containsKey(id) && prefetchingSetIds.add(id)
        }
        if (candidates.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            for (id in candidates) {
                try {
                    val setEnt = allSetsState.value.firstOrNull { it.id == id }
                        ?: database.dao().getSetById(id)
                    val uri = setEnt?.landmarkFileUri
                    if (!uri.isNullOrBlank()) {
                        val file = File(uri)
                        if (file.exists()) {
                            val parsed = withContext(Dispatchers.Default) {
                                runCatching {
                                    LandmarkStreamFile.fromJsonString(file.readText()).smoothedFrames()
                                }.getOrDefault(emptyList())
                            }
                            if (parsed.isNotEmpty()) {
                                landmarkFramesCache[id] = parsed
                                val cur = _reviewDetailState.value
                                if (cur.setEntity?.id == id && cur.smoothedFrames.isEmpty()) {
                                    val ghost = computeReferenceGhostSequence(cur.setEntity, cur.reps, parsed, cur.activeBaselineEntity)
                                    _reviewDetailState.value = cur.copy(
                                        smoothedFrames = parsed,
                                        referenceGhostSequence = ghost ?: cur.referenceGhostSequence
                                    )
                                }
                            }
                        }
                    }
                } finally {
                    prefetchingSetIds.remove(id)
                }
            }
        }
    }

    suspend fun loadSetReview(setId: Long, inMemoryBundle: ProcessedSetBundle? = null) {
        val owner = synchronized(reviewLock) {
            if (_reviewDetailState.value.setEntity?.id == setId) reviewOwner else beginReview()
        }
        loadOwnedReview(setId, inMemoryBundle, owner)
    }

    private suspend fun loadOwnedReview(setId: Long, inMemoryBundle: ProcessedSetBundle?, owner: Any) {
        if (currentReviewOwner() !== owner) return
        inMemoryBundle?.localizedSet?.smoothedFrames?.takeIf { it.isNotEmpty() }?.let {
            landmarkFramesCache[setId] = it
        }
        val loaded = withContext(Dispatchers.IO) {
            val dao = database.dao()
            val s = dao.getSetById(setId)
            val r = dao.getRepsForSet(setId)
            val c = dao.getCueLogsForSet(setId)
            val rep = dao.getLatestReportForSet(setId)
            val snips = if (rep != null) dao.getSnippetsForReport(rep.id) else emptyList()
            val gt = dao.getGroundTruthLabelsForSet(setId)
            val fbList = if (rep != null) {
                dao.observeFeedbackForReport(rep.id).first()
            } else {
                emptyList()
            }
            val bl = if (s != null) {
                dao.getLatestBaselineForLiftAndVariant(s.lift, s.variant)
                    ?: dao.getLatestBaselineForLift(s.lift)
            } else {
                null
            }
            LoadedReviewDbData(
                setEntity = s,
                reps = r,
                cueLogs = c,
                report = rep,
                snippets = snips,
                gtLabels = gt,
                fbMap = fbList.associate { it.issueIndex to it.thumbs },
                baseline = bl,
                faults = dao.getFaultsForSet(setId),
                // S2S-3: when the set the review was compared with was recorded (it may have been deleted since)
                comparedWithSetRecordedAtMs = rep?.comparedWithSetId?.let { dao.getSetById(it)?.createdAt },
                // PLT-19: the bar travel of the lifter's other plate-measured sets of the same lift and variation
                otherPlateSetsTravelCm = if (s != null && s.analysisSource == SetAnalysisSource.PLATE_TRACKED.name) {
                    dao.getPlateMeasuredRepTravels(s.lift, s.variant)
                        .filter { it.setId != s.id }
                        .groupBy { it.setId }
                        .values
                        .mapNotNull { repsOfSet -> PlateTravelCheck.typicalTravelCm(repsOfSet.map { it.romCm }) }
                } else {
                    emptyList()
                }
            )
        }
        val (setEntity, reps, cueLogs, report, snippets, gtLabels, fbMap, activeBaseline) = loaded

        val immediateFrames = inMemoryBundle?.localizedSet?.smoothedFrames
            ?: landmarkFramesCache[setId].orEmpty()
        val immediateGhost = computeReferenceGhostSequence(setEntity, reps, immediateFrames, activeBaseline)

        val ready = SetReviewDetailState(
            setEntity = setEntity,
            reps = reps,
            cueLogs = cueLogs,
            report = report,
            snippets = snippets,
            processedBundle = inMemoryBundle,
            smoothedFrames = immediateFrames,
            streamingSummary = report?.summary ?: inMemoryBundle?.coachReport?.summary.orEmpty(),
            isAnalyzing = false,
            groundTruthLabels = gtLabels,
            feedbackByIssueIndex = fbMap,
            exportedCorpusBundlePath = _reviewDetailState.value.exportedCorpusBundlePath,
            activeBaselineEntity = activeBaseline,
            referenceGhostSequence = immediateGhost,
            faults = loaded.faults,
            comparedWithSetRecordedAtMs = loaded.comparedWithSetRecordedAtMs,
            otherPlateSetsTravelCm = loaded.otherPlateSetsTravelCm
        )
        synchronized(reviewLock) {
            if (reviewOwner !== owner) return
            _reviewDetailState.value = ready
        }

        if (immediateFrames.isEmpty()) {
            val uri = setEntity?.landmarkFileUri
            if (!uri.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.IO) {
                    val file = File(uri)
                    if (file.exists()) {
                        withContext(Dispatchers.Default) {
                            runCatching {
                                LandmarkStreamFile.fromJsonString(file.readText()).smoothedFrames()
                            }.getOrDefault(emptyList())
                        }
                    } else {
                        emptyList()
                    }
                }
                if (parsed.isNotEmpty()) {
                    landmarkFramesCache[setId] = parsed
                    synchronized(reviewLock) {
                        val cur = _reviewDetailState.value
                        if (reviewOwner === owner && cur.setEntity?.id == setId) {
                            val ghost = computeReferenceGhostSequence(cur.setEntity, cur.reps, parsed, cur.activeBaselineEntity)
                            _reviewDetailState.value = cur.copy(
                                smoothedFrames = parsed,
                                referenceGhostSequence = ghost ?: cur.referenceGhostSequence
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * BASE-3: Pins a specific rep in the current set as the reference ("best") rep and updates
     * the OVL-4 reference-rep ghost sequence immediately.
     */
    fun pinReferenceRep(setId: Long, repId: Long) {
        val cur = _reviewDetailState.value
        if (cur.setEntity?.id == setId) {
            val updatedReps = cur.reps.map { it.copy(isReference = it.id == repId) }
            val updatedGhost = computeReferenceGhostSequence(
                setEntity = cur.setEntity,
                reps = updatedReps,
                smoothedFrames = cur.smoothedFrames,
                activeBaseline = cur.activeBaselineEntity,
                preferInSetReference = true
            )
            _reviewDetailState.value = cur.copy(
                reps = updatedReps,
                referenceGhostSequence = updatedGhost ?: cur.referenceGhostSequence
            )
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                database.dao().setReferenceRepForSet(setId, repId)
            }
        }
    }

    /**
     * BASE-1: Calibrates and saves a PersonalBaseline for the current set's `(lift, variant)`
     * using median start angles, median ROM, and the reference rep's normalized landmark sequence.
     */
    fun saveCurrentSetAsBaseline() {
        scope.launch {
            saveCurrentSetAsBaselineSuspend()
        }
    }

    suspend fun saveCurrentSetAsBaselineSuspend(): BaselineEntity? {
        val cur = _reviewDetailState.value
        val setEnt = cur.setEntity ?: return null
        val liftType = runCatching { LiftType.valueOf(setEnt.lift) }.getOrNull() ?: return null
        val variant = runCatching { LiftVariant.valueOf(setEnt.variant) }
            .getOrDefault(SetProcessingRequest.defaultVariantFor(liftType))
        val nearSide = runCatching { BodySide.valueOf(setEnt.nearSide) }.getOrDefault(BodySide.LEFT)
        val thresholds = thresholdsState.value

        val frames = cur.smoothedFrames.ifEmpty {
            val uri = setEnt.landmarkFileUri
            if (!uri.isNullOrBlank() && File(uri).exists()) {
                withContext(Dispatchers.IO) {
                    runCatching { LandmarkStreamFile.fromJsonString(File(uri).readText()).smoothedFrames() }
                        .getOrDefault(emptyList())
                }
            } else {
                emptyList()
            }
        }
        if (frames.isEmpty()) return null

        val segReps = cur.processedBundle?.localizedSet?.stateMachineSnapshot?.completedReps
            ?.takeIf { it.isNotEmpty() }
            ?: cur.reps.mapNotNull { reconstructSegmentedRep(it, frames) }
        if (segReps.isEmpty()) return null

        val repEvals = cur.processedBundle?.ruleEvaluation?.repEvaluations
            ?: cur.reps.map { repEnt ->
                RepRuleEvaluation(
                    repNumber = repEnt.repIndex,
                    counted = repEnt.counted,
                    isFailedRep = !repEnt.counted,
                    faults = emptyList(),
                    notEvaluated = emptyList()
                )
            }

        val pinnedRepEntity = cur.reps.firstOrNull { it.isReference } ?: cur.reps.firstOrNull { it.counted }
        val calibrated = BaselineCalculator.buildFromSet(
            liftType = liftType,
            variant = variant,
            reps = segReps,
            repEvaluations = repEvals,
            nearSide = nearSide,
            scalePxPerCm = setEnt.scalePxPerCm,
            pinnedRepNumber = pinnedRepEntity?.repIndex,
            thresholds = thresholds
        ) ?: return null

        val savedEntity = withContext(Dispatchers.IO) {
            val dao = database.dao()
            val profileId = dao.getPrimaryLifterProfile()?.id ?: dao.upsertLifterProfile(
                LifterProfileEntity(heightCm = 175.0, units = setEnt.units, createdAt = clock.nowMs())
            )
            dao.deleteBaselinesForLiftAndVariant(liftType.name, variant.name)
            val entity = BaselineEntity(
                lifterId = profileId,
                lift = liftType.name,
                variant = variant.name,
                startAnglesJson = BaselineCalculator.encodeStartAnglesJson(calibrated.startAngles),
                romCm = calibrated.romCm,
                referenceRepId = pinnedRepEntity?.id,
                normalizedLandmarkSequenceJson = BaselineCalculator.encodeSequenceJson(calibrated.normalizedSequence),
                createdAt = clock.nowMs()
            )
            val newId = dao.insertBaseline(entity)
            val persisted = entity.copy(id = newId)
            _allBaselinesState.value = dao.getAllBaselines()
            val refreshedCur = _reviewDetailState.value
            if (refreshedCur.setEntity?.id == setEnt.id) {
                _reviewDetailState.value = refreshedCur.copy(
                    activeBaselineEntity = persisted,
                    referenceGhostSequence = refreshedCur.referenceGhostSequence ?: calibrated.normalizedSequence
                )
            }
            persisted
        }
        return savedEntity
    }

    fun deleteBaseline(baselineId: Long) {
        _allBaselinesState.value = _allBaselinesState.value.filterNot { it.id == baselineId }
        val cur = _reviewDetailState.value
        if (cur.activeBaselineEntity?.id == baselineId) {
            _reviewDetailState.value = cur.copy(activeBaselineEntity = null)
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                database.dao().deleteBaselineById(baselineId)
                _allBaselinesState.value = database.dao().getAllBaselines()
            }
        }
    }

    private fun computeReferenceGhostSequence(
        setEntity: SetEntity?,
        reps: List<RepEntity>,
        smoothedFrames: List<PoseFrame>,
        activeBaseline: BaselineEntity?,
        preferInSetReference: Boolean = false
    ): PhaseNormalizedRepSequence? {
        if (setEntity == null) return null
        val liftType = runCatching { LiftType.valueOf(setEntity.lift) }.getOrNull() ?: return null
        val variant = runCatching { LiftVariant.valueOf(setEntity.variant) }
            .getOrDefault(SetProcessingRequest.defaultVariantFor(liftType))
        val nearSide = runCatching { BodySide.valueOf(setEntity.nearSide) }.getOrDefault(BodySide.LEFT)

        val refRepEntity = reps.firstOrNull { it.isReference && it.counted }
            ?: reps.firstOrNull { it.counted }

        val countedCount = reps.count { it.counted }
        if (refRepEntity != null && smoothedFrames.isNotEmpty() && (preferInSetReference || countedCount >= 2 || activeBaseline == null)) {
            val seg = reconstructSegmentedRep(refRepEntity, smoothedFrames)
            if (seg != null) {
                ReferenceRepGhostCalculator.encodeReferenceSequence(
                    rep = seg,
                    liftType = liftType,
                    variant = variant,
                    nearSide = nearSide,
                    thresholds = thresholdsState.value
                )?.let { return it }
            }
        }
        return activeBaseline?.normalizedLandmarkSequenceJson?.let(BaselineCalculator::decodeSequenceJson)
    }

    private fun reconstructSegmentedRep(
        repEntity: RepEntity,
        smoothedFrames: List<PoseFrame>
    ): SegmentedRep? {
        if (smoothedFrames.isEmpty()) return null
        val pt = runCatching {
            json.decodeFromString(PhaseTimestamps.serializer(), repEntity.phaseTimestampsJson)
        }.getOrNull() ?: return null
        val repFrames = smoothedFrames.filter { it.timestampMs in pt.repStartMs..pt.repEndMs }
        if (repFrames.size < 2) return null
        val setupFrames = smoothedFrames.filter { it.timestampMs in (pt.repStartMs - 600L)..pt.concentricStartMs }
            .ifEmpty { repFrames.take(5) }
        val eccSec = ((pt.bottomMs ?: pt.repEndMs) - pt.eccentricStartMs).coerceAtLeast(100L) / 1000.0
        val concSec = (pt.lockoutMs - pt.concentricStartMs).coerceAtLeast(100L) / 1000.0
        val dwellSec = pt.bottomMs?.let {
            (pt.concentricStartMs - it).coerceAtLeast(0L) / 1000.0
        } ?: 0.0
        return SegmentedRep(
            repNumber = repEntity.repIndex,
            counted = repEntity.counted,
            isFailedRep = !repEntity.counted,
            phaseTimestamps = pt,
            eccentricDurationSec = eccSec,
            concentricDurationSec = concSec,
            bottomDwellSec = dwellSec,
            pauseAfterSec = 0.0,
            romCm = repEntity.romCm,
            peakConcentricVelocityMpS = repEntity.peakVelocityMpS,
            meanConcentricVelocityMpS = repEntity.meanVelocityMpS,
            frames = repFrames,
            setupFrames = setupFrames
        )
    }

    fun exportCurrentSetAsFixture() {
        val currentSet = _reviewDetailState.value.setEntity ?: return
        val landmarkPath = currentSet.landmarkFileUri ?: return
        val landmarkFile = File(landmarkPath)
        if (!landmarkFile.exists()) return
        scope.launch(Dispatchers.IO) {
            val reps = _reviewDetailState.value.reps
            val countedReps = reps.count { it.counted }
            val faultIds = _reviewDetailState.value.processedBundle?.ruleEvaluation?.repEvaluations
                ?.flatMap { r -> r.faults.map { it.faultId } }
                ?.distinct()
                .orEmpty()
            val fixturesDir = File(context.filesDir, "exported_fixtures")
            val (exported, _) = LandmarkRecorder.exportSetAsTestFixture(
                landmarkFile = landmarkFile,
                expectedRepCount = countedReps,
                expectedFaultIds = faultIds,
                outputDir = fixturesDir
            )
            _reviewDetailState.value = _reviewDetailState.value.copy(exportedFixtureName = exported.name)
        }
    }

    fun exportCurrentSetCorpusBundle(variantTag: String = "static_8fps_low") {
        val setId = _reviewDetailState.value.setEntity?.id ?: return
        scope.launch {
            val res = CorpusBundleExporter.exportSetCorpusBundle(
                context = context,
                database = database,
                settingsRepository = settingsRepository,
                setId = setId,
                variantTag = variantTag,
                clock = clock
            )
            if (res != null) {
                _reviewDetailState.value = _reviewDetailState.value.copy(
                    exportedCorpusBundlePath = res.bundleDir.absolutePath
                )
            }
        }
    }

    fun saveGroundTruthRepLabel(label: GroundTruthRepLabel) {
        val setId = _reviewDetailState.value.setEntity?.id ?: return
        scope.launch {
            database.dao().upsertGroundTruthRepLabel(
                GroundTruthRepLabelEntity(
                    setId = setId,
                    repNumber = label.repNumber,
                    faultIdsJson = json.encodeToString(ListSerializer(String.serializer()), label.faultIds),
                    maxSeverity = label.maxSeverity,
                    primaryFaultClipSec = label.primaryFaultClipSec,
                    isDeliberateExaggeratedFault = label.isDeliberateExaggeratedFault,
                    freeTextNote = label.freeTextNote,
                    labeledBeforeReportViewed = true,
                    updatedAt = clock.nowMs()
                )
            )
            val updated = database.dao().getGroundTruthLabelsForSet(setId)
            _reviewDetailState.value = _reviewDetailState.value.copy(groundTruthLabels = updated)
        }
    }

    fun saveSetEvalRating(
        variantTag: String,
        ratings: List<IssueEvaluationRating>,
        actionabilityScore: Int
    ) {
        val setId = _reviewDetailState.value.setEntity?.id ?: return
        val reportId = _reviewDetailState.value.report?.id ?: 0L
        scope.launch {
            database.dao().insertSetEvalRating(
                SetEvalRatingEntity(
                    setId = setId,
                    reportId = reportId,
                    variantTag = variantTag,
                    issueRatingsJson = json.encodeToString(
                        ListSerializer(IssueEvaluationRating.serializer()),
                        ratings
                    ),
                    actionabilityScore = actionabilityScore.coerceIn(1, 5),
                    createdAt = clock.nowMs()
                )
            )
        }
    }

    fun updateCurrentSetNotes(notes: String) {
        val current = _reviewDetailState.value.setEntity ?: return
        _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = current.copy(notes = notes))
        scope.launch {
            database.dao().updateSetNotes(current.id, notes)
            val refreshed = database.dao().getSetById(current.id)
            if (refreshed != null) {
                _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = refreshed)
            }
        }
    }

    fun updateCurrentSetLoad(load: Double?, units: LoadUnits) {
        val current = _reviewDetailState.value.setEntity ?: return
        _reviewDetailState.value = _reviewDetailState.value.copy(
            setEntity = current.copy(load = load, units = units.symbol)
        )
        scope.launch(Dispatchers.IO) {
            database.dao().updateSetLoad(current.id, load, units.symbol)
            val refreshed = database.dao().getSetById(current.id)
            if (refreshed != null) {
                _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = refreshed)
            }
        }
    }

    /**
     * "Change variation" on the review page: the lifter's pick is stored as final (repairs and AI reviews never relabel
     * it) and the on-device form checks re-run for the new variation (box depth, SSB yoke, sumo stance, paused bench…).
     * No AI call is made.
     */
    fun updateCurrentSetVariant(variant: LiftVariant) {
        val current = _reviewDetailState.value.setEntity ?: return
        if (variant.liftType.name != current.lift) return
        _reviewDetailState.value = _reviewDetailState.value.copy(
            setEntity = current.copy(variant = variant.name, variantUserSelected = true, aiSuggestedVariant = null),
            // PLT-19: the sets of the old variation are no comparison for the new one. Until the set has been loaded
            // again (below) there is nothing to compare it with, so no bar-travel warning is shown.
            otherPlateSetsTravelCm = emptyList()
        )
        scope.launch(Dispatchers.IO) {
            database.dao().updateSetVariant(current.id, variant.name, userSelected = true)
            val pass = OfflinePosePass(
                context = context,
                database = database,
                geminiClient = geminiClient,
                settingsRepository = settingsRepository,
                networkStatusProvider = networkStatusProvider,
                clock = clock
            )
            runCatching { pass.repairSetSegmentationFromLandmarks(current.id, allowAiReanalysis = false) }
            if (_reviewDetailState.value.setEntity?.id == current.id) {
                loadSetReview(current.id)
            }
        }
    }

    /** VAR-3 (M_VAR1): dismisses a one-tap squat variation suggestion and pins the current variation. */
    fun dismissCurrentSetVariantSuggestion() {
        val current = _reviewDetailState.value.setEntity ?: return
        _reviewDetailState.value = _reviewDetailState.value.copy(
            setEntity = current.copy(variantUserSelected = true, aiSuggestedVariant = null)
        )
        resolveSetVariantSuggestion(current.id, runCatching { LiftVariant.valueOf(current.variant) }.getOrNull(), rerunChecks = false)
    }

    /**
     * M_UX3 (VAR-3, ADR 22): resolves a disputed or unparseable variation directly from Set Log or Review,
     * persisting `userSelected = true` and clearing `aiSuggestedVariant` so the set immediately enters Trends.
     */
    fun resolveSetVariantSuggestion(setId: Long, chosenVariant: LiftVariant?, rerunChecks: Boolean = true) {
        scope.launch(Dispatchers.IO) {
            val existing = database.dao().getSetById(setId) ?: return@launch
            val finalVariantName = chosenVariant?.takeIf { it.liftType.name == existing.lift }?.name ?: existing.variant
            database.dao().updateSetVariantAndSuggestion(
                setId = setId,
                variant = finalVariantName,
                userSelected = true,
                suggestedVariant = null
            )
            if (rerunChecks && finalVariantName != existing.variant) {
                val pass = OfflinePosePass(
                    context = context,
                    database = database,
                    geminiClient = geminiClient,
                    settingsRepository = settingsRepository,
                    networkStatusProvider = networkStatusProvider,
                    clock = clock
                )
                runCatching { pass.repairSetSegmentationFromLandmarks(setId, allowAiReanalysis = false) }
            }
            if (_reviewDetailState.value.setEntity?.id == setId) {
                loadSetReview(setId)
            }
        }
    }

    /** M_UX3: persists the last deliberately viewed confirmed variation in Trends & VBT. */
    fun setLastViewedTrendVariant(variantName: String) {
        scope.launch(Dispatchers.IO) {
            settingsRepository.setLastViewedTrendVariant(variantName)
        }
    }

    /** M_UX3: pins or unpins (when [benchmarkKey] is null) a default benchmark for [variantName]. */
    fun setPinnedTrendBenchmark(variantName: String, benchmarkKey: String?) {
        scope.launch(Dispatchers.IO) {
            settingsRepository.setPinnedTrendBenchmark(variantName, benchmarkKey)
        }
    }

    /** One-tap "How hard was that set?" rating; null clears it. */
    fun updateCurrentSetRpe(rpe: Double?) {
        val current = _reviewDetailState.value.setEntity ?: return
        _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = current.copy(userRpe = rpe))
        scope.launch(Dispatchers.IO) {
            database.dao().updateSetRpe(current.id, rpe)
            val refreshed = database.dao().getSetById(current.id)
            if (refreshed != null) {
                _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = refreshed)
            }
        }
    }

    fun speakCurrentReviewSummary() {
        val summary = _reviewDetailState.value.report?.summary
            ?: _reviewDetailState.value.streamingSummary
        if (summary.isNotBlank()) {
            summarySpeaker.speakSummaryIfEligible(
                summary = summary,
                isUserOnActiveScreen = true,
                silentMode = false
            )
        }
    }

    suspend fun requestPostRepEnrichment(
        coordinator: PostRepEnrichmentCoordinator,
        request: PostRepEnrichmentRequest,
        isStillInPauseProvider: () -> Boolean,
        libraryCueAlreadySpoken: Boolean
    ): PostRepEnrichmentDecision? {
        if (!coordinator.shouldRequestEnrichment(repCounted = true, keyframeCount = request.keyframes.size.coerceAtLeast(1))) {
            return null
        }
        val t0 = clock.nowMs()
        val resp = geminiClient.enrichCompletedRep(request)
        val elapsed = (clock.nowMs() - t0).coerceAtLeast(resp.latencyMs)
        val decision = coordinator.evaluateResponseJson(
            rawResponseJson = resp.rawResponseJson,
            elapsedLatencyMs = elapsed,
            lifterStillInPause = isStillInPauseProvider(),
            libraryCueAlreadySpokenForRep = libraryCueAlreadySpoken,
            cueTimingMode = appSettingsState.value.cueTimingMode
        )
        if (decision.speakAloud && !decision.spokenText.isNullOrBlank()) {
            cueAudioPlayer.playCue(
                text = decision.spokenText!!,
                frameTimestampMs = clock.nowMs(),
                volume = appSettingsState.value.cueVolume
            )
        }
        return decision
    }

    /**
     * "Delete Video from Phone" on the set review. Section 12 / REC-6 / REC-2 / GEM-8 (M_DEL1B): the video goes in
     * every copy, the untrimmed recording included, so nothing of it stays on the phone and
     * [recoverOrphanedLiveSetVideosLocked] cannot save the recording as a second set.
     * See [StorageRetentionManager.deleteSetVideoKeepMetrics].
     */
    fun deleteCurrentSetVideoKeepMetrics() {
        val currentSet = _reviewDetailState.value.setEntity ?: return
        scope.launch(Dispatchers.IO) {
            StorageRetentionManager(context, database, clock).deleteSetVideoKeepMetrics(currentSet.id)
            val refreshed = database.dao().getSetById(currentSet.id)
            _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = refreshed)
        }
    }

    // ---- ASK-1..8: follow-up questions on feedback cards ----

    private fun hasUsableAiKey(): Boolean =
        settingsRepository.apiKeyStore.getApiKey().isNotBlank() || geminiClient !is RealGeminiClient

    // ---- TRK-2 / TRK-3 (M_TRK3, ADR 24): pre-set camera check cloud fallback ----

    fun canRunCloudCameraCheck(
        localVerdict: TrackingCheckVerdict,
        settings: ModelAndAppSettings = appSettingsState.value,
        thresholds: ThresholdConfig = thresholdsState.value,
        network: NetworkStatusSnapshot = networkStatusState.value
    ): Boolean = CameraCheckContract.shouldRunCloudFallback(
        localVerdict = localVerdict,
        thresholds = thresholds,
        settings = settings,
        hasUsableApiKey = hasUsableAiKey(),
        hasInternet = network.hasInternet
    )

    suspend fun runCloudCameraCheck(
        liftType: LiftType,
        captureBitmap: suspend () -> Bitmap?,
        settings: ModelAndAppSettings = appSettingsState.value,
        thresholds: ThresholdConfig = thresholdsState.value,
        network: NetworkStatusSnapshot = networkStatusState.value
    ): String {
        val offlineFallback = TrackingCheck.beforeSetOfflineNoLifterMessage(liftType)
        if (!canRunCloudCameraCheck(TrackingCheckVerdict.NO_LIFTER, settings, thresholds, network)) {
            return offlineFallback
        }
        val bitmap = captureBitmap() ?: return offlineFallback
        val maxEdgePx = CameraCheckContract.effectiveMaxEdgePx(thresholds)
        val jpegBytes = withContext(Dispatchers.IO) {
            encodeCameraCheckJpeg(bitmap, maxEdgePx)
        } ?: return offlineFallback
        val candidateModels = CameraCheckContract.candidateModels(
            cameraCheckModelId = settings.cameraCheckModelId,
            fallbackModelId = settings.plateLocatorModelId,
            debriefModelId = settings.debriefModelId
        )
        val totalBudgetMs = CameraCheckContract.effectiveTimeoutMs(thresholds)
        val deadlineMs = clock.nowMs() + totalBudgetMs
        val formatted = withTimeoutOrNull(totalBudgetMs) {
            for ((idx, modelId) in candidateModels.withIndex()) {
                val remainingMs = (deadlineMs - clock.nowMs()).coerceAtMost(totalBudgetMs)
                if (remainingMs < CameraCheckContract.MIN_TIMEOUT_MS) break
                val response = try {
                    geminiClient.checkCameraFraming(
                        CameraCheckRequest(
                            liftType = liftType,
                            modelId = modelId,
                            jpegBytes = jpegBytes,
                            timeoutMs = remainingMs
                        )
                    )
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    android.util.Log.w("FormCoach", "runCloudCameraCheck($modelId) threw", err)
                    null
                } ?: continue
                if (response.usedGemini && response.usageMetadata.promptTokenCount > 0) {
                    val costUsd = CostEstimator(settings.tokenCalibrationMultiplier)
                        .calculateActualCostUsd(response.modelUsed, response.usageMetadata)
                    withContext(kotlinx.coroutines.NonCancellable) {
                        runCatching {
                            settingsRepository.recordDetailedGeminiUsage(
                                entry = UsageLedgerEntry(
                                    setId = 0L,
                                    sessionId = 0L,
                                    timestampMs = clock.nowMs(),
                                    modelId = response.modelUsed,
                                    mode = CameraCheckContract.LEDGER_MODE,
                                    estimatedInputTokens = response.usageMetadata.promptTokenCount,
                                    promptTokens = response.usageMetadata.promptTokenCount,
                                    candidatesTokens = response.usageMetadata.candidatesTokenCount,
                                    thoughtsTokens = response.usageMetadata.thoughtsTokenCount,
                                    cachedTokens = response.usageMetadata.cachedContentTokenCount,
                                    costUsd = costUsd,
                                    timeToSummaryMs = response.latencyMs,
                                    latencyMs = response.latencyMs,
                                    trigger = CameraCheckContract.LEDGER_MODE,
                                    attempts = idx + 1,
                                    attemptMs = listOf(response.latencyMs)
                                )
                            )
                        }
                    }
                }
                val parsed = response.result
                if (parsed != null) {
                    return@withTimeoutOrNull CameraCheckContract.formatSpokenResult(parsed, liftType)
                }
            }
            null
        }
        return formatted ?: offlineFallback
    }

    internal fun encodeCameraCheckJpeg(bitmap: Bitmap, maxEdgePx: Int): ByteArray? = runCatching {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val longEdge = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longEdge > maxEdgePx) {
            val ratio = maxEdgePx.toFloat() / longEdge.toFloat()
            val targetW = kotlin.math.max(1, kotlin.math.round(bitmap.width * ratio).toInt())
            val targetH = kotlin.math.max(1, kotlin.math.round(bitmap.height * ratio).toInt())
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }
        try {
            java.io.ByteArrayOutputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, CameraCheckContract.JPEG_QUALITY, out)) {
                    null
                } else {
                    out.toByteArray().takeIf { it.isNotEmpty() }
                }
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }.getOrNull()

    /**
     * ASK-1: why Ask AI cannot be used right now, or null when it can. Text questions need a key and a
     * connection; they are small, so the Wi-Fi-only upload setting does not hold them back.
     */
    fun askAiDisabledReason(
        settings: ModelAndAppSettings = appSettingsState.value,
        network: NetworkStatusSnapshot = networkStatusState.value
    ): String? = when {
        !hasUsableAiKey() -> FollowUpMessages.NO_API_KEY
        settings.uploadPolicy == UploadPolicy.NEVER -> FollowUpMessages.AI_TURNED_OFF
        !network.hasInternet -> FollowUpMessages.OFFLINE
        else -> null
    }

    private data class FollowUpVideo(val file: File, val durationSec: Double, val shows: String)

    /** The clip "Look at the video again" would send for [issueKey], or the plain reason it cannot. */
    private fun followUpVideoFor(
        issueKey: String,
        state: SetReviewDetailState,
        settings: ModelAndAppSettings,
        network: NetworkStatusSnapshot
    ): Pair<FollowUpVideo?, String?> {
        // The video is an upload like the AI review's, so it follows the same Wi-Fi rule.
        if (settings.uploadPolicy == UploadPolicy.WIFI_ONLY && !network.isUnmeteredWifi) {
            return null to FollowUpMessages.VIDEO_NEEDS_WIFI
        }
        val snippet = state.snippets.firstOrNull { snip ->
            snip.issueFaultId.equals(issueKey, ignoreCase = true) && snip.fileUri?.let { File(it).exists() } == true
        }
        if (snippet != null) {
            val durationSec = (snippet.endTsRawMs - snippet.startTsRawMs).coerceAtLeast(0L) / 1000.0
            return FollowUpVideo(File(snippet.fileUri!!), durationSec, "only the part of the set this card is about") to null
        }
        val set = state.setEntity
        val setVideo = set?.videoUri?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
            ?: return null to FollowUpMessages.VIDEO_MISSING
        val durationSec = ((set.trimmedEndMs - set.trimmedStartMs).takeIf { it > 0L } ?: set.videoDurationMs) / 1000.0
        if (durationSec > ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC) return null to FollowUpMessages.VIDEO_TOO_LONG
        return FollowUpVideo(setVideo, durationSec, "the whole set") to null
    }

    /** ASK-1: why "Look at the video again" cannot be used for [issueKey] right now, or null when it can. */
    fun lookAgainDisabledReason(issueKey: String): String? =
        askAiDisabledReason() ?: followUpVideoFor(
            askAiCardKey(issueKey), _reviewDetailState.value, appSettingsState.value, networkStatusState.value
        ).second

    private fun setAskAiCardState(key: String, state: AskAiCardState?) {
        _askAiCardStates.value = if (state == null) _askAiCardStates.value - key else _askAiCardStates.value + (key to state)
    }

    fun clearAskAiError(issueKey: String) {
        val key = askAiCardKey(issueKey)
        if (_askAiCardStates.value[key]?.pending != true) setAskAiCardState(key, null)
    }

    fun askFollowUp(issueKey: String, card: FollowUpCard, question: String, askedByVoice: Boolean, lookAtVideo: Boolean) {
        scope.launch { askFollowUpSuspend(issueKey, card, question, askedByVoice, lookAtVideo) }
    }

    /**
     * ASK-3..8: sends one question about [card] for the set open in review, stores the answer with the set,
     * records the tokens and cost, and reads the answer aloud when it was asked by voice (ASK-5).
     * Returns null when nothing was sent (the card's state then holds the reason).
     */
    suspend fun askFollowUpSuspend(
        issueKey: String,
        card: FollowUpCard,
        question: String,
        askedByVoice: Boolean,
        lookAtVideo: Boolean
    ): FollowUpResponse? {
        val owner = currentReviewOwner()
        val key = askAiCardKey(issueKey)
        if (_askAiCardStates.value[key]?.pending == true) return null
        val cleanQuestion = FollowUpContract.sanitizeQuestion(question)
        if (cleanQuestion == null) {
            setAskAiCardState(key, AskAiCardState(error = FollowUpMessages.EMPTY_QUESTION))
            return null
        }
        val state = _reviewDetailState.value
        val set = state.setEntity
        if (set == null) {
            setAskAiCardState(key, AskAiCardState(error = FollowUpMessages.SET_NOT_FOUND))
            return null
        }
        val settings = settingsRepository.getAppSettings()
        val network = networkStatusState.value
        askAiDisabledReason(settings, network)?.let { reason ->
            setAskAiCardState(key, AskAiCardState(error = reason))
            return null
        }
        val video = if (lookAtVideo) {
            val (found, reason) = followUpVideoFor(key, state, settings, network)
            if (found == null) {
                setAskAiCardState(key, AskAiCardState(error = reason ?: FollowUpMessages.VIDEO_MISSING))
                return null
            }
            found
        } else {
            null
        }

        setAskAiCardState(key, AskAiCardState(pending = true))
        return try {
            val dao = database.dao()
            val priorTurns = withContext(Dispatchers.IO) {
                dao.getIssueQuestionsForSet(set.id).filter { it.issueKey == key }.map { FollowUpTurn(it.question, it.answer) }
            }
            val thresholds = thresholdsState.value
            val frames = state.processedBundle?.localizedSet?.smoothedFrames ?: state.smoothedFrames
            val cameraView = withContext(Dispatchers.Default) {
                val tracked = frames.filter { it.numPosesDetected > 0 }
                if (tracked.isEmpty()) null else SquatVariantClassifier.dominantViewAngle(tracked, thresholds)
            }
            val countedReps = state.reps.filter { it.counted }
            val liftType = runCatching { LiftType.valueOf(set.lift) }.getOrNull()
            val variant = runCatching { LiftVariant.valueOf(set.variant) }.getOrNull()
            val request = FollowUpRequest(
                setId = set.id,
                issueKey = key,
                modelId = settings.askAiModelId,
                context = FollowUpContext(
                    liftDisplayName = liftType?.displayName ?: set.lift,
                    variantDisplayName = variant?.displayName ?: set.variant,
                    cameraView = when (cameraView) {
                        CameraViewAngle.SIDE -> "side"
                        CameraViewAngle.FRONT_REAR -> "front or back"
                        CameraViewAngle.OBLIQUE -> "angled"
                        null -> null
                    },
                    loadText = set.load?.takeIf { it > 0.0 }?.let { load ->
                        val number = if (load % 1.0 == 0.0) load.toLong().toString() else load.toString()
                        "$number ${set.units.lowercase()}"
                    },
                    repCount = if (countedReps.isEmpty()) set.countOnlyReps else countedReps.size,
                    countOnly = countedReps.isEmpty() && set.countOnlyReps > 0,
                    repNumbers = countedReps.map { rep ->
                        FollowUpRepNumbers(
                            repNumber = rep.repIndex,
                            meanSpeedMpS = rep.meanVelocityMpS.takeIf { it > 0.0 },
                            peakSpeedMpS = rep.peakVelocityMpS.takeIf { it > 0.0 },
                            barTravelCm = rep.romCm.takeIf { it > 0.0 }
                        )
                    },
                    card = card,
                    priorTurns = priorTurns,
                    question = cleanQuestion,
                    videoAttached = video != null,
                    videoShows = video?.shows
                ),
                maxSentences = settings.askAiMaxSentences,
                maxPriorTurns = settings.askAiMaxPriorTurns,
                thinkingLevel = settings.thinkingLevel,
                videoFile = video?.file,
                videoDurationSec = video?.durationSec ?: 0.0,
                // GEM-3: explicit sampling rate from Settings, chosen by the clip's length like the AI review
                samplingFps = settings.effectiveSamplingFps(video?.durationSec ?: 0.0),
                videoMediaResolution = settings.videoMediaResolution
            )

            val response = geminiClient.askFollowUp(request)
            val nowMs = clock.nowMs()
            val usage = response.usageMetadata
            val costUsd = if (response.usedGemini) {
                CostEstimator().calculateActualCostUsd(response.modelUsed, usage)
            } else {
                0.0
            }
            if (response.usedGemini) {
                // ASK-8: recorded like an AI review, including questions whose answer could not be shown
                settingsRepository.recordDetailedGeminiUsage(
                    entry = UsageLedgerEntry(
                        setId = set.id,
                        sessionId = set.sessionId,
                        timestampMs = nowMs,
                        modelId = response.modelUsed,
                        mode = if (video != null) ASK_AI_VIDEO_LEDGER_MODE else ASK_AI_LEDGER_MODE,
                        estimatedInputTokens = usage.promptTokenCount,
                        promptTokens = usage.promptTokenCount,
                        candidatesTokens = usage.candidatesTokenCount,
                        thoughtsTokens = usage.thoughtsTokenCount,
                        cachedTokens = usage.cachedContentTokenCount,
                        costUsd = costUsd,
                        timeToSummaryMs = response.latencyMs,
                        latencyMs = response.latencyMs
                    )
                )
            }
            val answer = response.answer
            if (answer != null) {
                withContext(Dispatchers.IO) {
                    dao.insertIssueQuestion(
                        IssueQuestionEntity(
                            setId = set.id,
                            issueKey = key,
                            question = cleanQuestion,
                            answer = answer,
                            askedByVoice = askedByVoice,
                            usedVideo = video != null,
                            model = response.modelUsed,
                            promptTokenCount = usage.promptTokenCount,
                            candidatesTokenCount = usage.candidatesTokenCount,
                            thoughtsTokenCount = usage.thoughtsTokenCount,
                            cachedTokenCount = usage.cachedContentTokenCount,
                            costUsd = costUsd,
                            latencyMs = response.latencyMs,
                            createdAt = nowMs
                        )
                    )
                }
                setAskAiCardState(key, null)
                // ASK-5: spoken questions get a spoken answer; typed questions stay silent
                if (askedByVoice && settings.askAiSpeakVoiceAnswers) {
                    synchronized(reviewLock) {
                        if (reviewVisible && reviewOwner === owner) {
                            summarySpeaker.speakSummaryIfEligible(summary = answer, isUserOnActiveScreen = true, silentMode = false)
                        }
                    }
                }
            } else {
                setAskAiCardState(key, AskAiCardState(error = response.failureReason ?: FollowUpMessages.NO_ANSWER))
            }
            response
        } catch (e: kotlinx.coroutines.CancellationException) {
            setAskAiCardState(key, null)
            throw e
        } catch (e: Exception) {
            setAskAiCardState(key, AskAiCardState(error = FollowUpMessages.UNREACHABLE))
            null
        }
    }

    /**
     * History's Delete. REC-6 / REC-2 / GEM-8 (M_DEL1): every file stored for the set goes with it, the untrimmed
     * recording included, so [recoverOrphanedLiveSetVideosLocked] cannot import the deleted set again and have
     * it reviewed a second time. See [StorageRetentionManager.deleteSetWithStoredFiles].
     */
    fun deleteSet(setId: Long) {
        landmarkFramesCache.remove(setId)
        scope.launch(Dispatchers.IO) {
            StorageRetentionManager(context, database, clock).deleteSetWithStoredFiles(setId)
            if (_reviewDetailState.value.setEntity?.id == setId) {
                _reviewDetailState.value = SetReviewDetailState()
            }
        }
    }

    /**
     * Runs live-recorded set analysis on the controller's SupervisorJob scope (so navigating away
     * never aborts saving the set to Workout History).
     */
    fun startBackgroundLiveSetAnalysis(
        liveSummary: LiveCompletedSetSummary,
        rawVideoFile: File?,
        beforeAnalyze: (suspend () -> Unit)? = null,
        videoStartOffsetMsProvider: (() -> Long)? = null
    ) {
        if (scope.coroutineContext[Job]?.isActive == false) return
        // REC-2 / NFR-8 (M_DEL2): claim the recording synchronously BEFORE launching the coroutine so a
        // Home/History revisit firing recoverOrphanedLiveSetVideosAsync() cannot race while beforeAnalyze
        // awaits CameraX finalization or OfflinePosePass runs prior to dao.insertSet.
        val recordingName = StorageRetentionManager.recordingNameOf(rawVideoFile?.path)
        val claimed = if (recordingName != null) {
            if (!LiveRecordingClaims.tryClaim(recordingName)) {
                android.util.Log.w("FormCoach", "Skipping duplicate background live set analysis for $recordingName")
                return
            }
            true
        } else {
            false
        }
        // Reserve ownership before CameraX finalization can suspend, not when it returns.
        val owner = beginReview(SetReviewDetailState(isAnalyzing = true))
        val setup = _setupState.value
        val job = scope.launch {
            runCatching {
                beforeAnalyze?.invoke()
                val videoStartOffsetMs = videoStartOffsetMsProvider?.invoke() ?: 0L
                analyzeLiveSet(liveSummary, rawVideoFile, DebriefMode.DEEP, true, videoStartOffsetMs, owner, setup)
            }.onFailure { err ->
                android.util.Log.e("FormCoach", "Background live set analysis failed for ${rawVideoFile?.name}", err)
                synchronized(reviewLock) {
                    if (reviewOwner === owner) _reviewDetailState.value = _reviewDetailState.value.copy(isAnalyzing = false)
                }
            }
        }
        if (claimed) {
            job.invokeOnCompletion { LiveRecordingClaims.release(recordingName) }
        }
    }

    /**
     * REC-2/REC-3: Triggers lightweight orphan `live_set_*.mp4` recovery from Home/History revisits
     * (in addition to cold app launch) so a finalized recording is never left unimported while the
     * Android process stays warm.
     */
    fun recoverOrphanedLiveSetVideosAsync() {
        scope.launch(Dispatchers.IO) {
            if (!repairHistoryMutex.tryLock()) return@launch
            try {
                recoverOrphanedLiveSetVideosLocked()
            } catch (err: Throwable) {
                android.util.Log.e("FormCoach", "Orphan live set video recovery failed", err)
            } finally {
                repairHistoryMutex.unlock()
            }
        }
    }

    /**
     * Automatically cleans up synthetic 24-byte demo/fixture rows that leaked into a consumer
     * device database, re-segments any live set affected by pre-fix timestamp/framing bugs,
     * and imports any orphaned `live_set_*.mp4` recordings in `files/sets/`.
     */
    suspend fun reconcileAndRepairRealWorkoutHistory() {
        if (!repairHistoryMutex.tryLock()) return
        try {
            reconcileAndRepairRealWorkoutHistoryLocked()
        } finally {
            repairHistoryMutex.unlock()
        }
    }

    private suspend fun reconcileAndRepairRealWorkoutHistoryLocked() {
        val dao = database.dao()
        val existingSets = dao.getAllSets()

        // 1. Remove synthetic placeholder sets (24-byte dummy MP4s) on real device launch
        for (s in existingSets) {
            // NFR-8: never re-check saved sets while a set is being filmed.
            com.example.formcoach.pipeline.LiveCaptureState.awaitCameraIdle()
            val vidFile = s.videoUri?.let(::File)
            val isSyntheticPlaceholder = vidFile != null &&
                vidFile.name.startsWith("set_") &&
                (!vidFile.exists() || vidFile.length() <= 128L)
            if (isSyntheticPlaceholder) {
                s.landmarkFileUri?.let { File(it).delete() }
                vidFile.delete()
                dao.getLatestReportForSet(s.id)?.let { rep ->
                    dao.getSnippetsForReport(rep.id).forEach { sn -> sn.fileUri?.let { File(it).delete() } }
                }
                dao.deleteSetById(s.id)
            }
        }

        // 1b. Recover any orphaned real `live_set_*.mp4` files in `files/sets/` FIRST so a missing recording
        // is never blocked behind legacy history repairs (REC-2/REC-3).
        recoverOrphanedLiveSetVideosLocked()

        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )

        // PLT-7 / GEM-1: startup repairs are local. Leave queued rows to drainQueuedSetsIfEligible;
        // re-segmenting them here could replace their queued status or race the network callback.
        // 2a. Low Bar is only kept when the lifter picked it: relabel earlier auto-detected Low Bar squats as High Bar
        // and re-run their on-device form checks (idempotent; no AI call).
        // Also restore any unpinned INCLINE_BENCH set whose Gemini report explicitly detected FLAT_BENCH
        // (foot-end perspective bug fixed in BenchVariantClassifier).
        for (s in dao.getAllSets()) {
            if (s.status == "queued") continue
            // NFR-8: never re-check saved sets while a set is being filmed.
            com.example.formcoach.pipeline.LiveCaptureState.awaitCameraIdle()
            if (s.lift == LiftType.BACK_SQUAT.name && s.variant == LiftVariant.LOW_BAR.name && !s.variantUserSelected) {
                dao.updateSetVariant(s.id, LiftVariant.HIGH_BAR.name, userSelected = false)
                runCatching { pass.repairSetSegmentationFromLandmarks(s.id, allowAiReanalysis = false) }
            } else if (s.lift == LiftType.BENCH_PRESS.name && s.variant == LiftVariant.INCLINE_BENCH.name && !s.variantUserSelected) {
                val rep = dao.getLatestReportForSet(s.id)
                val modelDet = rep?.rawJson?.let { raw ->
                    Regex("\"detected_variant\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.getOrNull(1)
                }
                if (com.example.formcoach.core.state.BenchVariantClassifier.parseModelVariant(modelDet) == LiftVariant.FLAT_BENCH) {
                    dao.updateSetVariant(s.id, LiftVariant.FLAT_BENCH.name, userSelected = false)
                }
            }
        }

        // 2b. Repair any real live set whose trim bounds were inverted or counted 0 reps despite having landmarks.
        // Prioritize count-only / 0-rep sets first so any video recovery runs immediately on launch before Doze.
        val remainingSets = dao.getAllSets().sortedWith(
            compareByDescending<SetEntity> { it.countOnlyReps > 0 }
                .thenByDescending { it.createdAt }
        )
        val repairPrefs = context.getSharedPreferences(HISTORY_REPAIR_PREFS, android.content.Context.MODE_PRIVATE)
        for (s in remainingSets) {
            if (s.status == "queued") continue
            // NFR-8: never re-check saved sets while a set is being filmed.
            com.example.formcoach.pipeline.LiveCaptureState.awaitCameraIdle()
            val reps = dao.getRepsForSet(s.id)
            val latestReport = dao.getLatestReportForSet(s.id)
            val lmFile = s.landmarkFileUri?.let(::File)
            val hasLegacyFakeOrJargonReport = latestReport == null ||
                (latestReport.promptTokenCount == 10_400 && latestReport.candidatesTokenCount == 310) ||
                latestReport.model == ModelAndAppSettings.LEGACY_ARGON_MODEL_ID ||
                latestReport.summary.contains("Too far over the bar", ignoreCase = true) ||
                latestReport.issuesJson.contains("vs threshold", ignoreCase = true) ||
                latestReport.issuesJson.contains("Technique fault ", ignoreCase = true)
            val hasDuplicateRepIndices = reps.count { it.counted } != reps.filter { it.counted }.map { it.repIndex }.distinct().size
            val needsSixteenToFourteenTrimSync = s.videoUri?.endsWith("_trimmed.mp4") == true && reps.count { it.counted } in listOf(9, 13, 16)
            val countedRoms = reps.filter { it.counted }.map { it.romCm }
            val hasLegacySquatWristArtifact = s.lift == LiftType.BACK_SQUAT.name && reps.any { it.counted } && (
                reps.any { it.maxBarDeviationCm > 12.0 || it.romCm < 50.0 } ||
                    (countedRoms.size >= 2 && (countedRoms.maxOrNull()!! - countedRoms.minOrNull()!!) > 15.0)
                )
            val hasDeadliftWalkAwayOrSwayArtifact = s.lift == LiftType.DEADLIFT.name &&
                reps.any { it.counted && it.maxBarDeviationCm > 10.0 }
            val hasPollutedCloseUpScale = s.scalePxPerCm > 5.2 &&
                (s.videoUri?.contains("live_set_") == true || s.landmarkFileUri?.contains("live_set_") == true) &&
                s.videoDurationMs > 12_000L
            val hasUnpinnedLowBarMislabel = s.lift == LiftType.BACK_SQUAT.name &&
                s.variant == LiftVariant.LOW_BAR.name &&
                !s.variantUserSelected
            val isShortAbortedNoVideoClip = s.videoUri == null && s.videoDurationMs in 1L..12_000L
            val hasImpossibleVelocityOrDefaultLoad = reps.any { it.meanVelocityMpS > 2.4 || it.peakVelocityMpS > 3.5 } ||
                (s.load == 100.0 && s.videoUri?.contains("live_set_") == true) ||
                hasLegacySquatWristArtifact ||
                hasDeadliftWalkAwayOrSwayArtifact ||
                hasPollutedCloseUpScale ||
                hasUnpinnedLowBarMislabel
            // Each set is repaired at most once per repair-logic version, so repairs can never loop on every app launch
            // (earlier builds re-repaired 0-rep / flagged sets on every launch, compounding any repair side effects).
            val repairVersionKey = "repair_logic_version_set_${s.id}"
            val appliedRepairVersion = repairPrefs.getInt(repairVersionKey, 0)
            val hasLegacyArtifact = s.trimmedStartMs > s.trimmedEndMs ||
                reps.none { it.counted } ||
                hasDuplicateRepIndices ||
                needsSixteenToFourteenTrimSync ||
                hasImpossibleVelocityOrDefaultLoad ||
                hasLegacyFakeOrJargonReport
            val isLiveRecordedSet = s.videoUri?.contains("live_set_") == true || s.landmarkFileUri?.contains("live_set_") == true
            val isAlreadyPlateTracked = s.analysisSource == "PLATE_TRACKED" && reps.any { it.counted }
            val needsRepair = !isShortAbortedNoVideoClip &&
                !isAlreadyPlateTracked &&
                lmFile != null && lmFile.exists() && lmFile.length() > 4096L &&
                appliedRepairVersion < HISTORY_REPAIR_LOGIC_VERSION &&
                (hasLegacyArtifact || isLiveRecordedSet)
            // SEG-2 count-only fallback: a bench set that counted 0 reps is re-checked once, so a clear repeated
            // pattern in its stored landmarks is counted (on-device only, never an AI call).
            val countOnlyCheckedKey = "count_only_checked_set_${s.id}"
            val needsCountOnlyCheck = !isShortAbortedNoVideoClip &&
                s.lift == LiftType.BENCH_PRESS.name &&
                reps.none { it.counted } &&
                s.countOnlyReps == 0 &&
                lmFile != null && lmFile.exists() && lmFile.length() > 4096L &&
                !repairPrefs.getBoolean(countOnlyCheckedKey, false)
            if (needsRepair || needsCountOnlyCheck) {
                runCatching { pass.repairSetSegmentationFromLandmarks(s.id, allowAiReanalysis = false) }
                repairPrefs.edit().putInt(repairVersionKey, HISTORY_REPAIR_LOGIC_VERSION).apply()
            }
            if (needsCountOnlyCheck) {
                repairPrefs.edit().putBoolean(countOnlyCheckedKey, true).apply()
            }
        }

        val owner = currentReviewOwner()
        val openSetId = _reviewDetailState.value.setEntity?.id
        if (openSetId != null) {
            loadOwnedReview(openSetId, null, owner)
        }
    }

    internal suspend fun recoverOrphanedLiveSetVideosLocked() {
        val setsDir = File(context.filesDir, "sets")
        if (!setsDir.exists()) return
        com.example.formcoach.pipeline.LiveCaptureState.awaitCameraIdle()
        val dao = database.dao()
        val updatedSets = dao.getAllSets()
        val savedRecordingNames = savedRecordingNamesOf(updatedSets)
        // M_DEL1B / M_DEL2: skip derived files and any recording currently claimed by live save or delete.
        val orphanVideos = setsDir.listFiles { f ->
            StorageRetentionManager.isRecordingWithNoSet(f, savedRecordingNames) &&
                !LiveRecordingClaims.isClaimed(f.nameWithoutExtension)
        }?.sortedBy { it.name }.orEmpty()
        if (orphanVideos.isEmpty()) return

        val settings = settingsRepository.getAppSettings()
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        val fallbackLift = updatedSets.firstOrNull()?.lift?.let {
            runCatching { LiftType.valueOf(it) }.getOrNull()
        } ?: LiftType.DEADLIFT

        for (orphan in orphanVideos) {
            com.example.formcoach.pipeline.LiveCaptureState.awaitCameraIdle()
            val orphanName = orphan.nameWithoutExtension
            if (!LiveRecordingClaims.tryClaim(orphanName)) continue
            try {
                // Re-check DB and file existence while holding the claim in case background live analysis
                // just saved this set (or deleteSet just removed its files) while waiting.
                val stillUntracked = orphanName !in savedRecordingNamesOf(dao.getAllSets())
                if (!stillUntracked || !StorageRetentionManager.isRecordingWithNoSet(orphan, emptySet())) continue
                val lowerName = orphanName.lowercase()
                val inferredLift = when {
                    lowerName.contains("squat") -> LiftType.BACK_SQUAT
                    lowerName.contains("bench") -> LiftType.BENCH_PRESS
                    lowerName.contains("overhead") || lowerName.contains("press") -> LiftType.OVERHEAD_PRESS
                    lowerName.contains("deadlift") -> LiftType.DEADLIFT
                    else -> fallbackLift
                }
                val profileHeight = dao.getPrimaryLifterProfile()?.heightCm ?: 175.0
                val recordedEpochMs = SetProcessingRequest.extractEpochMsFromFileName(orphan)
                runCatching {
                    pass.processRecordedSet(
                        request = SetProcessingRequest(
                            liftType = inferredLift,
                            liftVariant = SetProcessingRequest.defaultVariantFor(inferredLift),
                            lifterHeightCm = profileHeight,
                            rawVideoFile = orphan,
                            thresholds = settingsRepository.getThresholds(),
                            appSettings = settings,
                            debriefMode = DebriefMode.DEEP,
                            runGeminiDebrief = true,
                            preferOfflineVideoPosePass = true,
                            overrideCreatedAtMs = recordedEpochMs
                        )
                    )
                }.onFailure { err ->
                    android.util.Log.e("FormCoach", "Failed to recover orphan video ${orphan.name}", err)
                }
            } finally {
                LiveRecordingClaims.release(orphanName)
            }
        }
    }

    private fun savedRecordingNamesOf(sets: List<SetEntity>): Set<String> = buildSet {
        for (s in sets) {
            StorageRetentionManager.recordingNameOf(s.videoUri)?.let(::add)
            StorageRetentionManager.recordingNameOfLandmark(s.landmarkFileUri)?.let(::add)
        }
    }

    fun listSavedLandmarkFiles(): List<File> {
        return LandmarkRecorder.listSavedLandmarkFiles(File(context.filesDir, "sets"))
    }

    fun submitFeedback(reportId: Long, thumbs: String, note: String? = null) {
        submitIssueFeedback(
            reportId = reportId,
            issueIndex = 0,
            issueFaultId = "OVERALL_REPORT",
            thumbs = thumbs,
            note = note
        )
    }

    /**
     * GEM-11: Per-issue thumbs up/down feedback persisted locally with report_id + issue_index + fault_id.
     */
    fun submitIssueFeedback(
        reportId: Long,
        issueIndex: Int,
        issueFaultId: String,
        thumbs: String,
        note: String? = null
    ) {
        val updatedMap = _reviewDetailState.value.feedbackByIssueIndex + (issueIndex to thumbs)
        _reviewDetailState.value = _reviewDetailState.value.copy(feedbackByIssueIndex = updatedMap)
        scope.launch {
            database.dao().deleteFeedbackForReportIssue(reportId, issueIndex)
            database.dao().insertFeedback(
                FeedbackEntity(
                    reportIssueId = reportId,
                    reportId = reportId,
                    issueIndex = issueIndex,
                    issueFaultId = issueFaultId,
                    thumbs = thumbs,
                    note = note
                )
            )
        }
    }

    /** CUE-12 (M_FB1): Restore a muted voice cue without deleting raw feedback rows. */
    fun unmuteCue(lift: String, faultId: String) {
        scope.launch {
            settingsRepository.unmuteCue(lift, faultId, clock.nowMs())
        }
    }

    /** CUE-12 (M_FB1): Restore all currently muted voice cues without deleting raw feedback rows. */
    fun unmuteAllCues(entries: List<com.example.formcoach.core.cues.MutedCueEntry>) {
        scope.launch {
            settingsRepository.unmuteAllCues(entries, clock.nowMs())
        }
    }

    suspend fun runSelfTest(): DeviceSelfTestReport {
        val tester = DeviceSelfTest(context, settingsRepository, geminiClient, clock, cueAudioPlayer)
        val report = tester.runFullSelfTest()
        _selfTestReport.value = report
        return report
    }

    suspend fun runPresetReplay(
        spec: SyntheticSetSpec,
        speedMode: ReplaySpeedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE
    ): ReplaySessionResult {
        val replayer = LandmarkReplayer(clock)
        val res = replayer.replaySyntheticSpec(
            spec = spec,
            thresholds = thresholdsState.value,
            cueTimingMode = appSettingsState.value.cueTimingMode,
            speedMode = speedMode
        )
        _lastReplayResult.value = res
        return res
    }

    suspend fun runSavedFileReplay(
        file: File,
        speedMode: ReplaySpeedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE
    ): ReplaySessionResult {
        val replayer = LandmarkReplayer(clock)
        val res = replayer.replaySavedFile(
            file = file,
            thresholds = thresholdsState.value,
            cueTimingMode = appSettingsState.value.cueTimingMode,
            speedMode = speedMode
        )
        _lastReplayResult.value = res
        return res
    }

    suspend fun exportDiagnostics(): File {
        val tester = DeviceSelfTest(context, settingsRepository, geminiClient, clock, cueAudioPlayer)
        val exporter = DiagnosticsBundleExporter(context, database, settingsRepository, tester, clock)
        val file = exporter.exportDiagnosticsBundle()
        _lastExportedDiagnosticsFile.value = file
        return file
    }

    fun requestExportCsvDialog() {
        launchEstimateForDialog(showCsv = true)
    }

    fun requestCreateBackupDialog() {
        launchEstimateForDialog(showCsv = false)
    }

    private fun launchEstimateForDialog(showCsv: Boolean) {
        if (_workoutDataUiState.value.isBusy) return
        discardPendingStagedBackup()
        val job = scope.launch {
            _workoutDataUiState.value = WorkoutDataUiState(
                busyKind = WorkoutDataBusyKind.ESTIMATING,
                busyMessage = if (showCsv) "Counting recorded sets…" else "Calculating backup contents…"
            )
            try {
                val repo = newWorkoutBackupRepository()
                val estimate = repo.estimateExport()
                _workoutDataUiState.value = WorkoutDataUiState(
                    exportEstimate = estimate,
                    showExportCsvDialog = showCsv,
                    showCreateBackupDialog = !showCsv
                )
            } catch (err: CancellationException) {
                _workoutDataUiState.value = WorkoutDataUiState()
                throw err
            } catch (err: Throwable) {
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Could not inspect workout history: ${err.message ?: "unknown error"}",
                    statusIsError = true
                )
            }
        }
        synchronized(workoutDataLock) { workoutDataJob = job }
    }

    fun exportWorkoutCsvToUri(uri: Uri) {
        if (_workoutDataUiState.value.isBusy) return
        val job = scope.launch {
            _workoutDataUiState.value = WorkoutDataUiState(
                busyKind = WorkoutDataBusyKind.EXPORTING_CSV,
                busyMessage = "Exporting workout CSV…"
            )
            try {
                val out = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                    ?: throw WorkoutBackupException("Could not open the selected file for writing.")
                val count = withContext(Dispatchers.IO) {
                    out.use { stream -> newWorkoutBackupRepository().exportCsv(stream) }
                }
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Exported $count ${if (count == 1) "set" else "sets"} to CSV.",
                    statusIsError = false
                )
            } catch (err: CancellationException) {
                deletePartialDocumentAsync(uri)
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "CSV export cancelled.",
                    statusIsError = false
                )
                throw err
            } catch (err: Throwable) {
                deletePartialDocumentAsync(uri)
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "CSV export failed: ${err.message ?: "unknown error"}",
                    statusIsError = true
                )
            }
        }
        synchronized(workoutDataLock) { workoutDataJob = job }
    }

    fun exportWorkoutBackupToUri(uri: Uri, includeMedia: Boolean) {
        if (_workoutDataUiState.value.isBusy) return
        val job = scope.launch {
            _workoutDataUiState.value = WorkoutDataUiState(
                busyKind = WorkoutDataBusyKind.EXPORTING_BACKUP,
                busyMessage = "Creating backup archive…"
            )
            try {
                val out = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                    ?: throw WorkoutBackupException("Could not open the selected file for writing.")
                val manifest = withContext(Dispatchers.IO) {
                    out.use { stream ->
                        newWorkoutBackupRepository().exportBackupArchive(
                            outputStream = stream,
                            includeMedia = includeMedia,
                            onProgress = { msg -> _workoutDataUiState.update { it.copy(busyMessage = msg) } }
                        )
                    }
                }
                val setsCount = manifest.counts.sets
                val mediaNote = if (manifest.media.isNotEmpty()) {
                    " and ${manifest.media.size} media ${if (manifest.media.size == 1) "file" else "files"}"
                } else {
                    ""
                }
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Backup saved ($setsCount ${if (setsCount == 1) "set" else "sets"}$mediaNote).",
                    statusIsError = false
                )
            } catch (err: CancellationException) {
                deletePartialDocumentAsync(uri)
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Backup cancelled.",
                    statusIsError = false
                )
                throw err
            } catch (err: Throwable) {
                deletePartialDocumentAsync(uri)
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Backup failed: ${err.message ?: "unknown error"}",
                    statusIsError = true
                )
            }
        }
        synchronized(workoutDataLock) { workoutDataJob = job }
    }

    fun inspectBackupUri(uri: Uri) {
        if (_workoutDataUiState.value.isBusy) return
        discardPendingStagedBackup()
        val job = scope.launch {
            _workoutDataUiState.value = WorkoutDataUiState(
                busyKind = WorkoutDataBusyKind.INSPECTING_BACKUP,
                busyMessage = "Validating backup archive…"
            )
            try {
                val repo = newWorkoutBackupRepository()
                val input = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                    ?: throw WorkoutBackupException("Could not open the selected backup file.")
                val staged = input.use { stream ->
                    repo.inspectAndStageBackup(
                        inputStream = stream,
                        onProgress = { msg -> _workoutDataUiState.update { it.copy(busyMessage = msg) } }
                    )
                }
                synchronized(workoutDataLock) { pendingStagedBackup = staged }
                _workoutDataUiState.value = WorkoutDataUiState(
                    pendingRestorePreview = staged.plan.preview
                )
            } catch (err: CancellationException) {
                discardPendingStagedBackup()
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Restore cancelled. No data was changed.",
                    statusIsError = false
                )
                throw err
            } catch (err: Throwable) {
                discardPendingStagedBackup()
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = err.message ?: "Backup could not be read. No data was changed.",
                    statusIsError = true
                )
            }
        }
        synchronized(workoutDataLock) { workoutDataJob = job }
    }

    fun confirmPendingRestore() {
        val staged = synchronized(workoutDataLock) {
            val s = pendingStagedBackup
            pendingStagedBackup = null
            s
        } ?: return
        val job = scope.launch {
            _workoutDataUiState.value = WorkoutDataUiState(
                busyKind = WorkoutDataBusyKind.RESTORING_BACKUP,
                busyMessage = "Restoring workouts…"
            )
            try {
                val result = newWorkoutBackupRepository().commitRestore(
                    staged = staged,
                    onProgress = { msg -> _workoutDataUiState.update { it.copy(busyMessage = msg) } }
                )
                val summary = buildString {
                    append("Restored ${result.setsAdded} ${if (result.setsAdded == 1) "set" else "sets"}")
                    if (result.repsAdded > 0) append(", ${result.repsAdded} reps")
                    if (result.reportsAdded > 0) append(", ${result.reportsAdded} reports")
                    if (result.baselinesAdded > 0) append(", ${result.baselinesAdded} baselines")
                    if (result.mediaFilesRestored > 0) append(", ${result.mediaFilesRestored} media files")
                    append(".")
                    if (result.duplicatesSkipped > 0 || result.conflictsSkipped > 0) {
                        append(" Skipped ${result.duplicatesSkipped} duplicate and ${result.conflictsSkipped} conflicting items (existing data kept).")
                    }
                }
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = summary,
                    statusIsError = false,
                    lastSkippedItems = result.skippedItems
                )
            } catch (err: CancellationException) {
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = "Restore cancelled. No data was changed.",
                    statusIsError = false
                )
                throw err
            } catch (err: Throwable) {
                _workoutDataUiState.value = WorkoutDataUiState(
                    statusMessage = err.message ?: "Restore failed. No data was changed.",
                    statusIsError = true
                )
            }
        }
        synchronized(workoutDataLock) { workoutDataJob = job }
    }

    fun cancelOrDismissWorkoutData() {
        val job = synchronized(workoutDataLock) {
            val current = workoutDataJob
            workoutDataJob = null
            current
        }
        job?.cancel()
        discardPendingStagedBackup()
        _workoutDataUiState.update {
            if (it.isBusy) {
                WorkoutDataUiState(statusMessage = "Operation cancelled.", statusIsError = false)
            } else {
                it.copy(
                    showExportCsvDialog = false,
                    showCreateBackupDialog = false,
                    pendingRestorePreview = null
                )
            }
        }
    }

    fun clearWorkoutDataStatus() {
        _workoutDataUiState.update {
            it.copy(statusMessage = null, statusIsError = false, lastSkippedItems = emptyList())
        }
    }

    private fun discardPendingStagedBackup() {
        val staged = synchronized(workoutDataLock) {
            val s = pendingStagedBackup
            pendingStagedBackup = null
            s
        } ?: return
        scope.launch(Dispatchers.IO) { staged.discard() }
    }

    private suspend fun deletePartialDocumentAsync(uri: Uri) {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            runCatching {
                if (DocumentsContract.isDocumentUri(context, uri)) {
                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                } else if (uri.scheme == "file") {
                    uri.path?.let { File(it).delete() }
                }
            }
        }
    }

    fun deleteAllUserData() {
        cancelOrDismissWorkoutData()
        clearWorkoutDataStatus()
        scope.launch {
            database.clearAllUserTables()
            settingsRepository.clearAllSettingsAndKeys()
            File(context.filesDir, "sets").deleteRecursively()
            File(context.filesDir, "diagnostics").deleteRecursively()
            File(context.filesDir, "exported_fixtures").deleteRecursively()
            File(context.filesDir, "eval_corpus").deleteRecursively()
            _allBaselinesState.value = emptyList()
            _reviewDetailState.value = SetReviewDetailState()
        }
    }

    companion object {
        private val repairHistoryMutex = kotlinx.coroutines.sync.Mutex()
        internal const val HISTORY_REPAIR_PREFS = "formcoach_history_repair"

        /** Bump whenever repair logic changes so every saved live set is re-processed exactly once with the new logic. */
        /** v2: re-run form checks once so stored faults get exact moments and the PRD DL-7 window (no AI calls). */
        /**
         * v3: re-segment once with glitch-frame rejection, the stricter failed-squat-rep rule and the side-view-only
         * safety-bar check, so squat sets filmed through a rack get the right rep count and variation (no AI calls).
         */
        /** v4: squat sets in which the camera kept losing the lifter become count-only (no speeds or form flags). */
        /**
         * v5: re-segment once so pulls whose knees are hidden by the plates at the top (RDLs) lock out, and a set
         * that ends standing keeps its last rep (no AI calls).
         */
        /** v6: re-run form checks once so "leaning back at the top" is dropped where the lockout could not be seen (no AI calls). */
        /** v7: incline bench oblique classification, single-frame flicker resilience, and implausible-ROM guard. */
        /**
         * v8: close-grip oblique bench press tracking & recognition (oblique wrist-to-shoulder grip width,
         * 3D incline elevation gate, unforeshortened bench lockout arm scale, mixed-bilateral angle fix,
         * bench barProxy vertical-outlier guard, glitch-filter lying-torso floor, and 0-rep/count-only trim guard).
         */
        /**
         * v17: a pause in the start position at the bar no longer ends the set (SEG-4), and the trim window
         * covers every moment the lifter is set up at the bar (REC-2/REC-3).
         */
        const val HISTORY_REPAIR_LOGIC_VERSION: Int = 25

        /** Usage-ledger labels for follow-up questions (ASK-8). */
        const val ASK_AI_LEDGER_MODE = "ask"
        const val ASK_AI_VIDEO_LEDGER_MODE = "ask_video"

        /** ASK-6: the key a card's thread is stored under (its fault id, case-insensitive). */
        fun askAiCardKey(issueId: String): String = issueId.trim().uppercase()

        fun defaultFixtureSpecForLift(liftType: LiftType): SyntheticSetSpec = when (liftType) {
            LiftType.DEADLIFT -> SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                anthropometry = Anthropometry.AVERAGE,
                injectedFaults = listOf(FaultInjection("DL-7", 1.85, setOf(2)))
            )
            LiftType.BACK_SQUAT -> SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.HIGH_BAR,
                repCount = 3,
                anthropometry = Anthropometry.AVERAGE,
                injectedFaults = listOf(FaultInjection("SQ-1", 0.5, setOf(2)))
            )
            LiftType.BENCH_PRESS -> SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 3,
                anthropometry = Anthropometry.AVERAGE,
                injectedFaults = listOf(FaultInjection("BP-5", 30.0, setOf(2)))
            )
            LiftType.OVERHEAD_PRESS -> SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                repCount = 3,
                anthropometry = Anthropometry.AVERAGE,
                injectedFaults = listOf(FaultInjection("OP-1", 20.0, setOf(2)))
            )
        }
    }
}

private data class LoadedReviewDbData(
    val setEntity: SetEntity?,
    val reps: List<RepEntity>,
    val cueLogs: List<CueLogEntity>,
    val report: CoachReportEntity?,
    val snippets: List<SnippetEntity>,
    val gtLabels: List<GroundTruthRepLabelEntity>,
    val fbMap: Map<Int, String>,
    val baseline: BaselineEntity?,
    val faults: List<FaultEntity> = emptyList(),
    val comparedWithSetRecordedAtMs: Long? = null,
    val otherPlateSetsTravelCm: List<Double> = emptyList()
)
