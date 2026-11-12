package com.example.formcoach.ui

import android.content.Context
import com.example.formcoach.audio.CueAudioPlayer
import com.example.formcoach.audio.CueLatencySample
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.audio.FakeSummarySpeaker
import com.example.formcoach.audio.SummarySpeaker
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.GroundTruthRepLabel
import com.example.formcoach.core.eval.IssueEvaluationRating
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FeedbackEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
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
import com.example.formcoach.gemini.GeminiClient
import com.example.formcoach.gemini.GeminiInspectorSnapshot
import com.example.formcoach.gemini.GeminiInspectorStore
import com.example.formcoach.gemini.NetworkStatusProvider
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.gemini.UploadGateDecision
import com.example.formcoach.pipeline.FakeThermalMonitor
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.ProcessedSetBundle
import com.example.formcoach.pipeline.ReplaySpeedMode
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.ThermalMonitor
import com.example.formcoach.pipeline.ThermalStateSnapshot
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

data class SetSetupUiState(
    val liftType: LiftType = LiftType.DEADLIFT,
    val liftVariant: LiftVariant = LiftVariant.CONVENTIONAL,
    val loadText: String = "100",
    val loadUnits: LoadUnits = LoadUnits.KG,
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
    val streamingSummary: String = "",
    val isAnalyzing: Boolean = false,
    val exportedFixtureName: String? = null,
    val groundTruthLabels: List<GroundTruthRepLabelEntity> = emptyList(),
    val feedbackByIssueIndex: Map<Int, String> = emptyMap(),
    val exportedCorpusBundlePath: String? = null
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

    val allReportsState: StateFlow<List<CoachReportEntity>> = database.dao().observeAllCoachReports()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val lifterProfileState: StateFlow<LifterProfileEntity?> = database.dao().observePrimaryLifterProfile()
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val _setupState = MutableStateFlow(
        SetSetupUiState(startCountdownSec = if (preferLiveCameraByDefault) 5 else 0)
    )
    val setupState: StateFlow<SetSetupUiState> = _setupState.asStateFlow()

    private val _reviewDetailState = MutableStateFlow(SetReviewDetailState())
    val reviewDetailState: StateFlow<SetReviewDetailState> = _reviewDetailState.asStateFlow()

    private val _selfTestReport = MutableStateFlow<DeviceSelfTestReport?>(null)
    val selfTestReport: StateFlow<DeviceSelfTestReport?> = _selfTestReport.asStateFlow()

    private val _lastReplayResult = MutableStateFlow<ReplaySessionResult?>(null)
    val lastReplayResult: StateFlow<ReplaySessionResult?> = _lastReplayResult.asStateFlow()

    private val _lastExportedDiagnosticsFile = MutableStateFlow<File?>(null)
    val lastExportedDiagnosticsFile: StateFlow<File?> = _lastExportedDiagnosticsFile.asStateFlow()

    @Volatile
    var isUserOnActiveCoachingOrReviewScreen: Boolean = true

    init {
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
            kotlinx.coroutines.delay(600L)
            if (preferLiveCameraByDefault) {
                reconcileAndRepairRealWorkoutHistory()
            }
        }
    }

    fun updateSetupState(transform: (SetSetupUiState) -> SetSetupUiState) {
        _setupState.value = transform(_setupState.value)
    }

    fun selectLiftForNewSet(liftType: LiftType) {
        _setupState.value = _setupState.value.copy(
            liftType = liftType,
            liftVariant = SetProcessingRequest.defaultVariantFor(liftType)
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
            settingsRepository.updateAppSettings { it.copy(defaultUnits = units) }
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
        _reviewDetailState.value = SetReviewDetailState(isAnalyzing = true)
        val setup = _setupState.value
        var spokeSummaryForSet = false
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
                loadKgOrLb = setup.loadText.toDoubleOrNull() ?: 100.0,
                loadUnits = setup.loadUnits,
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
            onStreamingSummary = { partialSummary ->
                _reviewDetailState.value = _reviewDetailState.value.copy(streamingSummary = partialSummary)
                if (!spokeSummaryForSet && partialSummary.isNotBlank()) {
                    spokeSummaryForSet = true
                    summarySpeaker.speakSummaryIfEligible(
                        summary = partialSummary,
                        isUserOnActiveScreen = isUserOnActiveCoachingOrReviewScreen,
                        silentMode = setup.cueTimingMode == CueTimingMode.MODE_C
                    )
                }
            }
        )

        loadSetReview(bundle.setId, bundle)
        return bundle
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
        runGeminiDebrief: Boolean = true
    ): ProcessedSetBundle {
        _reviewDetailState.value = SetReviewDetailState(isAnalyzing = true)
        val setup = _setupState.value
        val effectiveVideoFile = if (rawVideoFile != null && rawVideoFile.exists()) {
            rawVideoFile
        } else {
            val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
            File(setsDir, "live_set_${clock.nowMs()}_${liveSummary.liftType.name.lowercase()}.mp4").also {
                VideoProcessor.writeSyntheticTestMp4IfNeeded(it)
            }
        }
        var spokeSummaryForSet = false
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
                liftType = liveSummary.liftType,
                liftVariant = liveSummary.variant,
                loadKgOrLb = setup.loadText.toDoubleOrNull() ?: 100.0,
                loadUnits = setup.loadUnits,
                targetReps = setup.targetRepsText.toIntOrNull(),
                cueTimingMode = setup.cueTimingMode,
                cameraFacing = setup.cameraFacing,
                lifterHeightCm = liveSummary.profileHeightCm,
                rawVideoFile = effectiveVideoFile,
                preRecordedFrames = liveSummary.recordedFrames.map { it.rawFrame }.ifEmpty { null },
                overrideScalePxPerCm = liveSummary.scalePxPerCm,
                thresholds = thresholdsState.value,
                appSettings = appSettingsState.value,
                debriefMode = debriefMode,
                runGeminiDebrief = runGeminiDebrief,
                liveCueLogs = liveSummary.cueLogs,
                liveFramingDegradedNote = liveSummary.framingDegradedNote,
                preferOfflineVideoPosePass = true
            ),
            onStreamingSummary = { partialSummary ->
                _reviewDetailState.value = _reviewDetailState.value.copy(streamingSummary = partialSummary)
                if (!spokeSummaryForSet && partialSummary.isNotBlank()) {
                    spokeSummaryForSet = true
                    summarySpeaker.speakSummaryIfEligible(
                        summary = partialSummary,
                        isUserOnActiveScreen = isUserOnActiveCoachingOrReviewScreen,
                        silentMode = setup.cueTimingMode == CueTimingMode.MODE_C
                    )
                }
            }
        )
        loadSetReview(bundle.setId, bundle)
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
        _reviewDetailState.value = _reviewDetailState.value.copy(isAnalyzing = true)
        var spoke = false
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
            onStreamingSummary = { partial ->
                _reviewDetailState.value = _reviewDetailState.value.copy(streamingSummary = partial)
                if (!spoke && partial.isNotBlank()) {
                    spoke = true
                    summarySpeaker.speakSummaryIfEligible(
                        summary = partial,
                        isUserOnActiveScreen = isUserOnActiveCoachingOrReviewScreen,
                        silentMode = appSettingsState.value.cueTimingMode == CueTimingMode.MODE_C
                    )
                }
            }
        )
        loadSetReview(setId, _reviewDetailState.value.processedBundle)
        return updatedReport
    }

    /**
     * GEM-1: Automatically drains queued sets when network connectivity satisfies UploadPolicy.
     */
    suspend fun drainQueuedSetsIfEligible(): Int {
        val net = networkStatusProvider ?: return 0
        val settings = appSettingsState.value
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
            val res = pass.reanalyzeExistingSet(setId = set.id, mode = DebriefMode.DEEP)
            if (res != null) drained += 1
        }
        val currentId = _reviewDetailState.value.setEntity?.id
        if (currentId != null && queued.any { it.id == currentId }) {
            loadSetReview(currentId)
        }
        return drained
    }

    suspend fun loadSetReview(setId: Long, inMemoryBundle: ProcessedSetBundle? = null) {
        val dao = database.dao()
        val setEntity = dao.getSetById(setId)
        val reps = dao.getRepsForSet(setId)
        val cueLogs = dao.getCueLogsForSet(setId)
        val report = dao.getLatestReportForSet(setId)
        val snippets = if (report != null) dao.getSnippetsForReport(report.id) else emptyList()
        val gtLabels = dao.getGroundTruthLabelsForSet(setId)
        val feedbackList = if (report != null) {
            dao.observeFeedbackForReport(report.id).first()
        } else {
            emptyList()
        }
        val fbMap = feedbackList.associate { it.issueIndex to it.thumbs }
        _reviewDetailState.value = SetReviewDetailState(
            setEntity = setEntity,
            reps = reps,
            cueLogs = cueLogs,
            report = report,
            snippets = snippets,
            processedBundle = inMemoryBundle,
            streamingSummary = report?.summary ?: inMemoryBundle?.coachReport?.summary.orEmpty(),
            isAnalyzing = false,
            groundTruthLabels = gtLabels,
            feedbackByIssueIndex = fbMap,
            exportedCorpusBundlePath = _reviewDetailState.value.exportedCorpusBundlePath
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

    fun deleteCurrentSetVideoKeepMetrics() {
        val currentSet = _reviewDetailState.value.setEntity ?: return
        scope.launch(Dispatchers.IO) {
            currentSet.videoUri?.let { path ->
                val rawFile = File(path)
                rawFile.delete()
                val trimmedSibling = File(rawFile.parentFile, "${rawFile.nameWithoutExtension}_trimmed.mp4")
                trimmedSibling.delete()
            }
            currentSet.proxyVideoUri?.let { File(it).delete() }
            database.dao().clearSetVideoKeepMetrics(currentSet.id)
            val refreshed = database.dao().getSetById(currentSet.id)
            _reviewDetailState.value = _reviewDetailState.value.copy(setEntity = refreshed)
        }
    }

    fun deleteSet(setId: Long) {
        scope.launch(Dispatchers.IO) {
            val existing = database.dao().getSetById(setId)
            existing?.videoUri?.let { File(it).delete() }
            existing?.proxyVideoUri?.let { File(it).delete() }
            existing?.landmarkFileUri?.let { File(it).delete() }
            val latestReport = database.dao().getLatestReportForSet(setId)
            if (latestReport != null) {
                database.dao().getSnippetsForReport(latestReport.id).forEach { snip ->
                    snip.fileUri?.let { File(it).delete() }
                }
            }
            database.dao().deleteSetById(setId)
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
        rawVideoFile: File?
    ) {
        _reviewDetailState.value = SetReviewDetailState(isAnalyzing = true)
        scope.launch {
            runCatching {
                executeSetAnalysisFromLiveSummary(
                    liveSummary = liveSummary,
                    rawVideoFile = rawVideoFile
                )
            }.onFailure {
                _reviewDetailState.value = _reviewDetailState.value.copy(isAnalyzing = false)
            }
        }
    }

    /**
     * Automatically cleans up synthetic 24-byte demo/fixture rows that leaked into a consumer
     * device database, re-segments any live set affected by pre-fix timestamp/framing bugs,
     * and imports any orphaned `live_set_*.mp4` recordings in `files/sets/`.
     */
    suspend fun reconcileAndRepairRealWorkoutHistory() {
        val dao = database.dao()
        val settings = settingsRepository.getAppSettings()
        val existingSets = dao.getAllSets()

        // 1. Remove synthetic placeholder sets (24-byte dummy MP4s) when not in Developer Mode
        if (!settings.developerModeEnabled) {
            for (s in existingSets) {
                val vidFile = s.videoUri?.let(::File)
                val isSyntheticPlaceholder = vidFile != null &&
                    vidFile.name.startsWith("set_") &&
                    (!vidFile.exists() || vidFile.length() <= 128L)
                if (isSyntheticPlaceholder) {
                    s.landmarkFileUri?.let { File(it).delete() }
                    vidFile?.delete()
                    dao.getLatestReportForSet(s.id)?.let { rep ->
                        dao.getSnippetsForReport(rep.id).forEach { sn -> sn.fileUri?.let { File(it).delete() } }
                    }
                    dao.deleteSetById(s.id)
                }
            }
        }

        // 2. Repair any real live set whose trim bounds were inverted or counted 0 reps despite having landmarks
        val remainingSets = dao.getAllSets()
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = geminiClient,
            settingsRepository = settingsRepository,
            networkStatusProvider = networkStatusProvider,
            clock = clock
        )
        for (s in remainingSets) {
            val reps = dao.getRepsForSet(s.id)
            val lmFile = s.landmarkFileUri?.let(::File)
            val needsRepair = lmFile != null && lmFile.exists() && lmFile.length() > 4096L &&
                (s.trimmedStartMs > s.trimmedEndMs || reps.none { it.counted })
            if (needsRepair) {
                runCatching { pass.repairSetSegmentationFromLandmarks(s.id) }
            }
        }

        // 3. Recover any orphaned real `live_set_*.mp4` files in `files/sets/` not yet recorded in Room
        val setsDir = File(context.filesDir, "sets")
        if (setsDir.exists()) {
            val updatedSets = dao.getAllSets()
            val trackedPrefixes = updatedSets.mapNotNull { s ->
                s.videoUri?.let(::File)?.nameWithoutExtension?.removeSuffix("_trimmed")
            }.toSet()
            val orphanVideos = setsDir.listFiles { f ->
                f.isFile &&
                    f.name.startsWith("live_set_") &&
                    f.extension.equals("mp4", ignoreCase = true) &&
                    !f.nameWithoutExtension.endsWith("_trimmed") &&
                    !f.nameWithoutExtension.contains("_snippet_") &&
                    f.length() > 32_768L &&
                    f.nameWithoutExtension !in trackedPrefixes
            }?.sortedBy { it.name }.orEmpty()

            val fallbackLift = updatedSets.firstOrNull()?.lift?.let {
                runCatching { LiftType.valueOf(it) }.getOrNull()
            } ?: LiftType.DEADLIFT

            for (orphan in orphanVideos) {
                val lowerName = orphan.nameWithoutExtension.lowercase()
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
                }
            }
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

    fun deleteAllUserData() {
        scope.launch {
            database.clearAllUserTables()
            settingsRepository.clearAllSettingsAndKeys()
            File(context.filesDir, "sets").deleteRecursively()
            File(context.filesDir, "diagnostics").deleteRecursively()
            File(context.filesDir, "exported_fixtures").deleteRecursively()
            File(context.filesDir, "eval_corpus").deleteRecursively()
            _reviewDetailState.value = SetReviewDetailState()
        }
    }

    companion object {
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
