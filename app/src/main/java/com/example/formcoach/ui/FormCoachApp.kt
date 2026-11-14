package com.example.formcoach.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.formcoach.audio.CueAudioPlayer
import com.example.formcoach.audio.CueLatencySample
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.KinematicRepDurationsSec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.live.LiveFrameOutcome
import com.example.formcoach.core.overlay.CorrectedPoseGhostSpec
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.ReferenceRepGhostCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.state.SetState
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.voice.VoiceCommand
import com.example.formcoach.core.voice.VoiceCommandContextState
import com.example.formcoach.audio.VoiceCommandSource
import com.example.formcoach.data.StorageStatusSummary
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.UsageSummary
import com.example.formcoach.dev.DeviceSelfTestReport
import com.example.formcoach.dev.GroundTruthLabelScreen
import com.example.formcoach.dev.LandmarkReplayer
import com.example.formcoach.dev.ReplaySessionResult
import com.example.formcoach.dev.RequestInspectorScreen
import com.example.formcoach.dev.StarterFixtures
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.pipeline.CameraXFrameSource
import com.example.formcoach.pipeline.FileFrameSource
import com.example.formcoach.pipeline.MediaPipePoseDetector
import com.example.formcoach.pipeline.ReplaySpeedMode
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.ThermalDegradationAction
import com.example.formcoach.pipeline.ThermalStateSnapshot
import com.example.formcoach.ui.overlay.DebugOverlayCard
import com.example.formcoach.ui.overlay.IssueBeforeAndFaultComparisonCard
import com.example.formcoach.ui.overlay.PlaybackOverlayControls
import com.example.formcoach.ui.overlay.SkeletonOverlay
import com.example.formcoach.ui.overlay.VideoFrameBitmapCache
import com.google.mediapipe.tasks.vision.core.RunningMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

fun formatWorkoutTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val fmt = SimpleDateFormat("EEE, MMM d • h:mm a", Locale.US)
    return fmt.format(Date(epochMs))
}

@Composable
private fun VideoFrameThumbnail(
    videoFile: File?,
    sampleAtMs: Long = 1000L,
    modifier: Modifier = Modifier
) {
    val isRobolectric = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    var imageBitmap by remember(videoFile?.absolutePath, sampleAtMs) {
        mutableStateOf(
            if (isRobolectric) {
                null
            } else {
                VideoFrameBitmapCache.getCached(
                    file = videoFile,
                    sampleAtMs = sampleAtMs,
                    option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxDimPx = 240
                )
            }
        )
    }
    LaunchedEffect(videoFile?.absolutePath, sampleAtMs) {
        if (!isRobolectric && imageBitmap == null && videoFile != null) {
            imageBitmap = VideoFrameBitmapCache.decodeAsync(
                file = videoFile,
                sampleAtMs = sampleAtMs,
                option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxDimPx = 240
            )
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0F172A))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        val bmp = imageBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = "Set video preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Surface(
            color = Color(0xAA000000),
            shape = CircleShape
        ) {
            Text(
                text = "▶",
                color = Color(0xFF00E676),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

enum class AppScreen {
    FIRST_LAUNCH,
    HOME,
    LIFTER_PROFILE,
    SET_SETUP,
    FRAMING_AND_ACTIVE_SET,
    POST_SET_REVIEW,
    HISTORY,
    REPLAYER,
    SELF_TEST,
    SETTINGS,
    THRESHOLD_EDITOR,
    USAGE,
    REQUEST_INSPECTOR,
    GROUND_TRUTH_LABEL
}

private val HighContrastDarkColors = darkColorScheme(
    primary = Color(0xFF00E676),
    onPrimary = Color(0xFF08120C),
    secondary = Color(0xFF00E5FF),
    secondaryContainer = Color(0xFF064E3B),
    onSecondaryContainer = Color(0xFF69F0AE),
    background = Color(0xFF0D1117),
    surface = Color(0xFF161B22),
    surfaceVariant = Color(0xFF1E2631),
    onSurfaceVariant = Color(0xFFCBD5E1),
    onBackground = Color.White,
    onSurface = Color.White
)

@Composable
fun FormCoachApp(
    controller: FormCoachController,
    startOnHomeIfAcknowledged: Boolean = true
) {
    val appSettings by controller.appSettingsState.collectAsState()
    val thresholds by controller.thresholdsState.collectAsState()
    val usageSummary by controller.usageSummaryState.collectAsState()
    val usageLedger by controller.usageLedgerState.collectAsState()
    val inspectorSnapshot by controller.inspectorSnapshotState.collectAsState()
    val allSets by controller.allSetsState.collectAsState()
    val allReps by controller.allRepsState.collectAsState()
    val allFaults by controller.allFaultsState.collectAsState()
    val allReports by controller.allReportsState.collectAsState()
    val storageStatus by controller.storageStatusState.collectAsState()
    val lifterProfile by controller.lifterProfileState.collectAsState()
    val allBaselines by controller.allBaselinesState.collectAsState()
    val setupState by controller.setupState.collectAsState()
    val reviewState by controller.reviewDetailState.collectAsState()
    val selfTestReport by controller.selfTestReport.collectAsState()
    val replayResult by controller.lastReplayResult.collectAsState()
    val exportedDiagnosticsFile by controller.lastExportedDiagnosticsFile.collectAsState()
    val hasApiKey by controller.settingsRepository.apiKeyStore.hasApiKeyFlow.collectAsState()
    val thermalState by controller.thermalStateFlow.collectAsState()
    val lastCueLatency by controller.lastCueLatencyFlow.collectAsState()
    var initialReviewTab by rememberSaveable { mutableIntStateOf(0) }

    val visibleHistorySets = remember(allSets, appSettings.developerModeEnabled, controller.preferLiveCameraByDefault) {
        if (!controller.preferLiveCameraByDefault || appSettings.developerModeEnabled) {
            allSets
        } else {
            allSets.filterNot { s ->
                val f = s.videoUri?.let(::File)
                f != null && f.name.startsWith("set_") && (!f.exists() || f.length() <= 128L)
            }
        }
    }
    val repCountsBySetId = remember(allReps) {
        allReps.groupBy { it.setId }.mapValues { (_, reps) -> reps.count { it.counted } }
    }
    val trendSetInputs = remember(visibleHistorySets, allReps, allFaults) {
        val repsBySet = allReps.groupBy { it.setId }
        val faultsByRep = allFaults.groupBy { it.repId }
        val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
        visibleHistorySets.mapNotNull { se ->
            val lt = runCatching { LiftType.valueOf(se.lift) }.getOrNull() ?: return@mapNotNull null
            val lv = runCatching { LiftVariant.valueOf(se.variant) }
                .getOrDefault(SetProcessingRequest.defaultVariantFor(lt))
            val units = if (se.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
            val repInputs = repsBySet[se.id].orEmpty().map { re ->
                val (ecc, dwell, conc) = LongitudinalTrendsCalculator.parseDurationsJson(re.durationsJson)
                val depthCm = LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson(re.anglesAtKeyInstantsJson)
                val dbFaults = faultsByRep[re.id].orEmpty().map { it.faultId to it.severity }
                val effectiveFaults = dbFaults.ifEmpty {
                    val summaryIds = runCatching {
                        lenientJson.decodeFromString(ListSerializer(String.serializer()), re.faultsSummaryJson)
                    }.getOrDefault(emptyList())
                    summaryIds.map { fid -> fid to 2 }
                }
                TrendRepInput(
                    repIndex = re.repIndex,
                    counted = re.counted,
                    isReference = re.isReference,
                    meanVelocityMpS = re.meanVelocityMpS,
                    peakVelocityMpS = re.peakVelocityMpS,
                    romCm = re.romCm,
                    maxBarDeviationCm = re.maxBarDeviationCm,
                    eccentricSec = ecc,
                    bottomDwellSec = dwell,
                    concentricSec = conc,
                    squatDepthRelativeToKneeCm = depthCm,
                    faultIdsWithSeverities = effectiveFaults
                )
            }
            TrendSetInput(
                setId = se.id,
                sessionId = se.sessionId,
                createdAtMs = se.createdAt,
                liftType = lt,
                variant = lv,
                load = se.load,
                units = units,
                reps = repInputs
            )
        }
    }
    val summariesBySetId = remember(allReports) {
        val map = mutableMapOf<Long, String>()
        for (rep in allReports) {
            if (rep.setId !in map && rep.summary.isNotBlank()) {
                map[rep.setId] = rep.summary
            }
        }
        map
    }

    var savedScreenName by rememberSaveable {
        mutableStateOf(
            if (startOnHomeIfAcknowledged && appSettings.disclaimerAcknowledged) {
                AppScreen.HOME.name
            } else {
                AppScreen.FIRST_LAUNCH.name
            }
        )
    }

    LaunchedEffect(appSettings.disclaimerAcknowledged) {
        if (startOnHomeIfAcknowledged && appSettings.disclaimerAcknowledged && savedScreenName == AppScreen.FIRST_LAUNCH.name) {
            savedScreenName = AppScreen.HOME.name
        } else if (!appSettings.disclaimerAcknowledged && savedScreenName == AppScreen.HOME.name && !startOnHomeIfAcknowledged) {
            savedScreenName = AppScreen.FIRST_LAUNCH.name
        }
    }

    var reviewBackTargetName by rememberSaveable { mutableStateOf(AppScreen.HOME.name) }
    val reviewBackTarget = runCatching { AppScreen.valueOf(reviewBackTargetName) }.getOrDefault(AppScreen.HOME)
    val currentScreen = runCatching { AppScreen.valueOf(savedScreenName) }.getOrDefault(AppScreen.HOME)
    LaunchedEffect(currentScreen, appSettings.voiceCommandsEnabled) {
        controller.isUserOnActiveCoachingOrReviewScreen =
            currentScreen == AppScreen.FRAMING_AND_ACTIVE_SET || currentScreen == AppScreen.POST_SET_REVIEW
        if (currentScreen != AppScreen.FRAMING_AND_ACTIVE_SET && currentScreen != AppScreen.POST_SET_REVIEW) {
            controller.voiceCommandSource.updateListeningState(
                voiceCommandsEnabled = appSettings.voiceCommandsEnabled,
                contextState = VoiceCommandContextState.INACTIVE_SCREEN
            )
        }
    }

    fun navigateTo(screen: AppScreen) {
        savedScreenName = screen.name
    }

    // System Back gesture support so the user is never trapped on any sub-screen
    BackHandler(enabled = currentScreen != AppScreen.HOME && currentScreen != AppScreen.FIRST_LAUNCH) {
        val target = when (currentScreen) {
            AppScreen.POST_SET_REVIEW -> reviewBackTarget
            AppScreen.LIFTER_PROFILE,
            AppScreen.SET_SETUP,
            AppScreen.FRAMING_AND_ACTIVE_SET,
            AppScreen.HISTORY,
            AppScreen.REPLAYER,
            AppScreen.SETTINGS -> AppScreen.HOME
            AppScreen.SELF_TEST,
            AppScreen.THRESHOLD_EDITOR,
            AppScreen.USAGE -> AppScreen.SETTINGS
            AppScreen.REQUEST_INSPECTOR -> if (reviewState.setEntity != null) AppScreen.POST_SET_REVIEW else AppScreen.SETTINGS
            AppScreen.GROUND_TRUTH_LABEL -> AppScreen.POST_SET_REVIEW
            else -> AppScreen.HOME
        }
        navigateTo(target)
    }

    val scope = rememberCoroutineScope()

    MaterialTheme(colorScheme = HighContrastDarkColors) {
        Scaffold(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            bottomBar = {
                if (currentScreen != AppScreen.FIRST_LAUNCH && currentScreen != AppScreen.FRAMING_AND_ACTIVE_SET) {
                    BottomNavBar(
                        currentScreen = currentScreen,
                        developerModeEnabled = appSettings.developerModeEnabled,
                        onNavigate = { navigateTo(it) }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                when (currentScreen) {
                    AppScreen.FIRST_LAUNCH -> FirstLaunchScreen(
                        onComplete = { heightCm, apiKey ->
                            controller.acknowledgeDisclaimer(heightCm, apiKey)
                            navigateTo(AppScreen.HOME)
                        }
                    )

                    AppScreen.HOME -> HomeScreen(
                        recentSetsCount = visibleHistorySets.size,
                        lifterProfile = lifterProfile,
                        storageStatus = storageStatus,
                        developerModeEnabled = appSettings.developerModeEnabled,
                        onStartLift = { lift ->
                            controller.selectLiftForNewSet(lift)
                            navigateTo(AppScreen.FRAMING_AND_ACTIVE_SET)
                        },
                        onQuickImportFixtureAndAnalyze = { lift ->
                            controller.selectLiftForNewSet(lift)
                            scope.launch {
                                val spec = FormCoachController.defaultFixtureSpecForLift(lift)
                                controller.executeSetAnalysisFromSpec(spec)
                                initialReviewTab = 0
                                reviewBackTargetName = AppScreen.HOME.name
                                navigateTo(AppScreen.POST_SET_REVIEW)
                            }
                        },
                        onNavigateProfile = { navigateTo(AppScreen.LIFTER_PROFILE) },
                        onNavigateHistory = { navigateTo(AppScreen.HISTORY) },
                        onNavigateReplayer = { navigateTo(AppScreen.REPLAYER) },
                        onNavigateSelfTest = { navigateTo(AppScreen.SELF_TEST) },
                        onNavigateSettings = { navigateTo(AppScreen.SETTINGS) }
                    )

                    AppScreen.LIFTER_PROFILE -> LifterProfileScreen(
                        profile = lifterProfile,
                        defaultUnits = appSettings.defaultUnits,
                        baselines = allBaselines,
                        onDeleteBaseline = { baselineId -> controller.deleteBaseline(baselineId) },
                        onSave = { heightCm, units, expLevel, notes ->
                            controller.saveLifterProfile(heightCm, units, expLevel, notes)
                            navigateTo(AppScreen.HOME)
                        },
                        onBack = { navigateTo(AppScreen.HOME) }
                    )

                    AppScreen.SET_SETUP -> SetSetupScreen(
                        setupState = setupState,
                        uploadPolicy = appSettings.uploadPolicy,
                        onUpdateSetup = { transform -> controller.updateSetupState(transform) },
                        onProceedToFraming = { navigateTo(AppScreen.FRAMING_AND_ACTIVE_SET) },
                        onBack = { navigateTo(AppScreen.HOME) }
                    )

                    AppScreen.FRAMING_AND_ACTIVE_SET -> FramingAndActiveSetScreen(
                        setupState = setupState,
                        appSettings = appSettings,
                        thresholds = thresholds,
                        lifterHeightCm = lifterProfile?.heightCm ?: 175.0,
                        personalBaseline = controller.activePersonalBaselineFor(setupState.liftType, setupState.liftVariant),
                        preferLiveCameraByDefault = controller.preferLiveCameraByDefault,
                        cueAudioPlayer = controller.cueAudioPlayer,
                        voiceCommandSource = controller.voiceCommandSource,
                        thermalState = thermalState,
                        lastCueLatencySample = lastCueLatency,
                        onUpdateSetup = { transform -> controller.updateSetupState(transform) },
                        onUpdateAppSettings = { transform ->
                            scope.launch { controller.settingsRepository.updateAppSettings(transform) }
                        },
                        onToggleDimPreview = { enabled ->
                            scope.launch {
                                controller.settingsRepository.updateAppSettings {
                                    it.copy(dimPreviewDuringSet = enabled)
                                }
                            }
                        },
                        onFinishLiveSummary = { liveSummary, recordedVideoFile ->
                            initialReviewTab = 0
                            reviewBackTargetName = AppScreen.HOME.name
                            if (controller.preferLiveCameraByDefault) {
                                // Navigate immediately & analyze on controller SupervisorJob scope so sets are never orphaned
                                controller.startBackgroundLiveSetAnalysis(
                                    liveSummary = liveSummary,
                                    rawVideoFile = recordedVideoFile
                                )
                                navigateTo(AppScreen.POST_SET_REVIEW)
                            } else {
                                scope.launch {
                                    controller.executeSetAnalysisFromLiveSummary(
                                        liveSummary = liveSummary,
                                        rawVideoFile = recordedVideoFile
                                    )
                                    navigateTo(AppScreen.POST_SET_REVIEW)
                                }
                            }
                        },
                        onFinishAndAnalyzeSet = { liveFrames, recordedVideoFile ->
                            initialReviewTab = 0
                            reviewBackTargetName = AppScreen.HOME.name
                            scope.launch {
                                if (liveFrames.isNotEmpty() && recordedVideoFile != null) {
                                    controller.executeSetAnalysisFromFrames(
                                        rawFrames = liveFrames,
                                        rawVideoFile = recordedVideoFile
                                    )
                                    navigateTo(AppScreen.POST_SET_REVIEW)
                                } else if (!controller.preferLiveCameraByDefault) {
                                    val spec = FormCoachController.defaultFixtureSpecForLift(setupState.liftType)
                                    controller.executeSetAnalysisFromSpec(spec)
                                    navigateTo(AppScreen.POST_SET_REVIEW)
                                } else {
                                    // Never fabricate fake synthetic sets when stopping an empty camera recording!
                                    navigateTo(AppScreen.HOME)
                                }
                            }
                        },
                        onCancel = { navigateTo(AppScreen.HOME) }
                    )

                    AppScreen.POST_SET_REVIEW -> PostSetReviewScreen(
                        reviewState = reviewState,
                        appSettings = appSettings,
                        thresholds = thresholds,
                        hasApiKey = hasApiKey,
                        initialTab = initialReviewTab,
                        onNavigateBack = { navigateTo(reviewBackTarget) },
                        onFeedback = { reportId, thumbs ->
                            controller.submitFeedback(reportId, thumbs)
                        },
                        onIssueFeedback = { reportId, issueIndex, faultId, thumbs ->
                            controller.submitIssueFeedback(reportId, issueIndex, faultId, thumbs)
                        },
                        onAnalyzeNow = { setId ->
                            scope.launch { controller.reanalyzeSet(setId, mode = DebriefMode.DEEP) }
                        },
                        onQuickFlashDebrief = { setId ->
                            scope.launch { controller.reanalyzeSet(setId, mode = DebriefMode.FLASH) }
                        },
                        onReanalyzeDeep = { setId ->
                            scope.launch { controller.reanalyzeSet(setId, mode = DebriefMode.DEEP, deepHighDetail = true) }
                        },
                        onSaveNotes = { notes -> controller.updateCurrentSetNotes(notes) },
                        onSaveLoad = { load, units -> controller.updateCurrentSetLoad(load, units) },
                        onSpeakSummary = { controller.speakCurrentReviewSummary() },
                        voiceCommandSource = controller.voiceCommandSource,
                        onSaveAsBaseline = { controller.saveCurrentSetAsBaseline() },
                        onPinReferenceRep = { setId, repId -> controller.pinReferenceRep(setId, repId) },
                        onDeleteVideoKeepMetrics = { controller.deleteCurrentSetVideoKeepMetrics() },
                        onOpenGroundTruth = { navigateTo(AppScreen.GROUND_TRUTH_LABEL) },
                        onOpenInspector = { navigateTo(AppScreen.REQUEST_INSPECTOR) },
                        onExportFixture = { controller.exportCurrentSetAsFixture() },
                        onBackToHome = { navigateTo(AppScreen.HOME) },
                        onGoToHistory = { navigateTo(AppScreen.HISTORY) }
                    )

                    AppScreen.HISTORY -> {
                        LaunchedEffect(visibleHistorySets) {
                            controller.prefetchHistoryLandmarks(visibleHistorySets.map { it.id })
                        }
                        HistoryScreen(
                            sets = visibleHistorySets,
                            trendSetInputs = trendSetInputs,
                            thresholds = thresholds,
                            repCountsBySetId = repCountsBySetId,
                            summariesBySetId = summariesBySetId,
                            onSelectSet = { setId ->
                                initialReviewTab = 0
                                reviewBackTargetName = AppScreen.HISTORY.name
                                controller.openSetReviewFast(setId)
                                navigateTo(AppScreen.POST_SET_REVIEW)
                            },
                            onWatchSetVideo = { setId ->
                                initialReviewTab = 2
                                reviewBackTargetName = AppScreen.HISTORY.name
                                controller.openSetReviewFast(setId)
                                navigateTo(AppScreen.POST_SET_REVIEW)
                            },
                            onDeleteSet = { setId ->
                                controller.deleteSet(setId)
                            }
                        )
                    }

                    AppScreen.REPLAYER -> ReplayerScreen(
                        replayResult = replayResult,
                        savedLandmarkFiles = controller.listSavedLandmarkFiles(),
                        thresholds = thresholds,
                        onRunPreset = { spec, speedMode ->
                            scope.launch { controller.runPresetReplay(spec, speedMode) }
                        },
                        onRunSavedFile = { file, speedMode ->
                            scope.launch { controller.runSavedFileReplay(file, speedMode) }
                        },
                        onOpenThresholdEditor = { navigateTo(AppScreen.THRESHOLD_EDITOR) }
                    )

                    AppScreen.SELF_TEST -> SelfTestScreen(
                        report = selfTestReport,
                        onRunSelfTest = {
                            scope.launch { controller.runSelfTest() }
                        }
                    )

                    AppScreen.SETTINGS -> SettingsScreen(
                        appSettings = appSettings,
                        usageSummary = usageSummary,
                        hasApiKey = hasApiKey,
                        requireHardwarePermissions = controller.preferLiveCameraByDefault,
                        exportedDiagnosticsFile = exportedDiagnosticsFile,
                        onSaveApiKey = { key -> controller.settingsRepository.apiKeyStore.setApiKey(key) },
                        onUpdateSettings = { transform ->
                            controller.updateAppSettings(transform)
                        },
                        onOpenThresholdEditor = { navigateTo(AppScreen.THRESHOLD_EDITOR) },
                        onOpenUsageScreen = { navigateTo(AppScreen.USAGE) },
                        onOpenRequestInspector = { navigateTo(AppScreen.REQUEST_INSPECTOR) },
                        onImportStarterFixture = { preset ->
                            scope.launch {
                                controller.importStarterFixture(preset)
                                navigateTo(AppScreen.POST_SET_REVIEW)
                            }
                        },
                        onOpenSelfTest = { navigateTo(AppScreen.SELF_TEST) },
                        onOpenReplayer = { navigateTo(AppScreen.REPLAYER) },
                        onExportDiagnostics = {
                            scope.launch { controller.exportDiagnostics() }
                        },
                        onDeleteAllData = {
                            controller.deleteAllUserData()
                        }
                    )

                    AppScreen.THRESHOLD_EDITOR -> ThresholdEditorScreen(
                        thresholds = thresholds,
                        baselines = allBaselines,
                        onUpdateThreshold = { key, value ->
                            scope.launch {
                                controller.settingsRepository.updateThreshold(key, value)
                            }
                        },
                        onResetDefaults = {
                            scope.launch {
                                controller.settingsRepository.resetThresholdsToDefaults()
                            }
                        },
                        onBack = { navigateTo(AppScreen.SETTINGS) }
                    )

                    AppScreen.USAGE -> UsageScreen(
                        usageSummary = usageSummary,
                        ledgerEntries = usageLedger,
                        appSettings = appSettings,
                        onBack = { navigateTo(AppScreen.SETTINGS) }
                    )

                    AppScreen.REQUEST_INSPECTOR -> RequestInspectorScreen(
                        snapshot = inspectorSnapshot,
                        activeSetId = reviewState.setEntity?.id ?: inspectorSnapshot?.setId,
                        onResendVariant = { variantCfg, addendum ->
                            val targetId = reviewState.setEntity?.id ?: inspectorSnapshot?.setId
                            if (targetId != null) {
                                scope.launch {
                                    controller.reanalyzeSet(
                                        setId = targetId,
                                        mode = variantCfg.mode,
                                        variantOverride = variantCfg,
                                        customPromptAddendum = addendum
                                    )
                                }
                            }
                        },
                        onBack = {
                            if (reviewState.setEntity != null) {
                                navigateTo(AppScreen.POST_SET_REVIEW)
                            } else {
                                navigateTo(AppScreen.SETTINGS)
                            }
                        }
                    )

                    AppScreen.GROUND_TRUTH_LABEL -> GroundTruthLabelScreen(
                        setEntity = reviewState.setEntity,
                        reps = reviewState.reps,
                        report = reviewState.report,
                        existingLabels = reviewState.groundTruthLabels,
                        exportedBundlePath = reviewState.exportedCorpusBundlePath,
                        onSaveRepLabel = { label -> controller.saveGroundTruthRepLabel(label) },
                        onSaveEvalRating = { variantTag, ratings, actionability ->
                            controller.saveSetEvalRating(variantTag, ratings, actionability)
                        },
                        onExportCorpusBundle = { controller.exportCurrentSetCorpusBundle() },
                        onBack = { navigateTo(AppScreen.POST_SET_REVIEW) }
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomNavBar(
    currentScreen: AppScreen,
    developerModeEnabled: Boolean = false,
    onNavigate: (AppScreen) -> Unit
) {
    Surface(color = Color(0xFF161B22)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(vertical = 8.dp, horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            TextButton(
                onClick = { onNavigate(AppScreen.HOME) },
                modifier = Modifier.testTag("nav_home")
            ) {
                Text(
                    "Record",
                    color = if (currentScreen == AppScreen.HOME) Color(0xFF00E676) else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
            TextButton(
                onClick = { onNavigate(AppScreen.HISTORY) },
                modifier = Modifier.testTag("nav_history")
            ) {
                Text(
                    "History",
                    color = if (currentScreen == AppScreen.HISTORY) Color(0xFF00E676) else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
            if (developerModeEnabled) {
                TextButton(
                    onClick = { onNavigate(AppScreen.REPLAYER) },
                    modifier = Modifier.testTag("nav_replayer")
                ) {
                    Text(
                        "Replayer",
                        color = if (currentScreen == AppScreen.REPLAYER) Color(0xFF00E676) else Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            TextButton(
                onClick = { onNavigate(AppScreen.SETTINGS) },
                modifier = Modifier.testTag("nav_settings")
            ) {
                Text(
                    "Settings",
                    color = if (currentScreen == AppScreen.SETTINGS) Color(0xFF00E676) else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/**
 * Section 11.2 #1 & SAFE-1: First launch coaching disclaimer, height profile, and skippable API key entry.
 */
@Composable
fun FirstLaunchScreen(
    onComplete: (Double, String) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var heightText by rememberSaveable { mutableStateOf("175") }
    var apiKeyText by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .testTag("screen_first_launch"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "FormCoach",
            fontSize = 30.sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White
        )
        Text(
            text = "Real-time barbell video tracking & AI technique coaching",
            fontSize = 15.sp,
            color = Color(0xFFB0BEC5)
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1F2937))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Safety Note",
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFFB300),
                    fontSize = 17.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "FormCoach is a training aid, not a substitute for a qualified coach or medical advice. Stop immediately if you feel pain or dizziness.",
                    color = Color.White,
                    fontSize = 14.sp
                )
            }
        }

        OutlinedTextField(
            value = heightText,
            onValueChange = { heightText = it },
            label = { Text("Your Height (cm)") },
            supportingText = { Text("Used to calibrate bar travel distance and velocity") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            modifier = Modifier.fillMaxWidth().testTag("input_lifter_height")
        )

        OutlinedTextField(
            value = apiKeyText,
            onValueChange = { apiKeyText = it },
            label = { Text("Gemini API Key (Optional)") },
            supportingText = { Text("Leave blank to use offline on-device coaching; you can add a key anytime in Settings") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            modifier = Modifier.fillMaxWidth().testTag("input_first_launch_api_key")
        )

        Button(
            onClick = {
                focusManager.clearFocus()
                val h = heightText.toDoubleOrNull() ?: 175.0
                onComplete(h, apiKeyText)
            },
            modifier = Modifier.fillMaxWidth().height(56.dp).testTag("btn_accept_disclaimer")
        ) {
            Text("Continue to FormCoach", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Section 11.2 #2: Lifter Profile Screen (height, units, experience level, notes).
 */
@Composable
fun LifterProfileScreen(
    profile: LifterProfileEntity?,
    defaultUnits: LoadUnits,
    baselines: List<BaselineEntity> = emptyList(),
    onDeleteBaseline: (Long) -> Unit = {},
    onSave: (Double, LoadUnits, String, String) -> Unit,
    onBack: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    var heightText by rememberSaveable(profile?.heightCm) {
        mutableStateOf((profile?.heightCm ?: 175.0).toInt().toString())
    }
    var selectedUnits by rememberSaveable(profile?.units) {
        mutableStateOf(
            if (profile?.units?.equals("lb", ignoreCase = true) == true) LoadUnits.LB else defaultUnits
        )
    }
    var experienceLevel by rememberSaveable(profile?.experienceLevel) {
        mutableStateOf(profile?.experienceLevel ?: "INTERMEDIATE")
    }
    var coachNotes by rememberSaveable(profile?.coachNotes) {
        mutableStateOf(profile?.coachNotes ?: "")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(20.dp)
            .testTag("screen_lifter_profile")
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Lifter Profile",
                fontSize = 26.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            OutlinedTextField(
                value = heightText,
                onValueChange = { heightText = it },
                label = { Text("Height (cm)") },
                supportingText = { Text("Used to calibrate bar travel distance and speed") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag("input_profile_height")
            )
            Text("Training Experience", color = Color(0xFFB0BEC5), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (lvl in listOf("BEGINNER", "INTERMEDIATE", "ADVANCED")) {
                    FilterChip(
                        selected = experienceLevel == lvl,
                        onClick = { experienceLevel = lvl },
                        label = { Text(lvl.lowercase().replaceFirstChar { it.uppercase() }) }
                    )
                }
            }
            OutlinedTextField(
                value = coachNotes,
                onValueChange = { coachNotes = it },
                label = { Text("Coaching / Mobility Notes (Optional)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag("input_profile_notes")
            )

            HorizontalDivider(color = Color(0xFF334155))
            Text(
                text = "Personal Baselines",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            if (baselines.isEmpty()) {
                Text(
                    text = "No personal baselines saved yet. Open any clean set in Workout History and tap \"Save Set as Personal Baseline\" to calibrate your natural proportions.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("profile_no_baselines")
                )
            } else {
                for (bl in baselines) {
                    val liftName = runCatching { LiftType.valueOf(bl.lift).displayName }.getOrDefault(bl.lift)
                    val variantName = runCatching { LiftVariant.valueOf(bl.variant).displayName }.getOrDefault(bl.variant)
                    val angles = BaselineCalculator.decodeStartAnglesJson(bl.startAnglesJson)
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                        modifier = Modifier.fillMaxWidth().testTag("profile_baseline_card_${bl.id}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "$liftName • $variantName",
                                    color = Color(0xFF00E676),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "Start back %.0f° • Calibrated ROM %.0f cm",
                                        angles?.backAngleDeg ?: 0.0,
                                        bl.romCm
                                    ),
                                    color = Color(0xFFB0BEC5),
                                    fontSize = 12.sp
                                )
                                val dateStr = formatWorkoutTimestamp(bl.createdAt)
                                if (dateStr.isNotBlank()) {
                                    Text(text = dateStr, color = Color(0xFF94A3B8), fontSize = 11.sp)
                                }
                            }
                            OutlinedButton(
                                onClick = { onDeleteBaseline(bl.id) },
                                modifier = Modifier.testTag("btn_clear_baseline_${bl.id}")
                            ) {
                                Text("Clear", color = Color(0xFFFF8A80), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = {
                    focusManager.clearFocus()
                    onBack()
                },
                modifier = Modifier.weight(1f).height(52.dp).testTag("btn_cancel_profile")
            ) {
                Text("Back")
            }
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onSave(heightText.toDoubleOrNull() ?: 175.0, selectedUnits, experienceLevel, coachNotes)
                },
                modifier = Modifier.weight(1f).height(52.dp).testTag("btn_save_profile")
            ) {
                Text("Save Profile", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Section 11.2: Clean consumer Home Screen — tap any lift to jump straight into the Camera!
 */
@Composable
fun HomeScreen(
    recentSetsCount: Int,
    lifterProfile: LifterProfileEntity?,
    storageStatus: StorageStatusSummary = StorageStatusSummary(),
    developerModeEnabled: Boolean = false,
    onStartLift: (LiftType) -> Unit,
    onQuickImportFixtureAndAnalyze: (LiftType) -> Unit,
    onNavigateProfile: () -> Unit,
    onNavigateHistory: () -> Unit,
    onNavigateReplayer: () -> Unit,
    onNavigateSelfTest: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    var showDevTools by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("screen_home"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Record a Set",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
                Text(
                    text = "$recentSetsCount sets logged • ${(lifterProfile?.heightCm ?: 175.0).toInt()} cm",
                    fontSize = 14.sp,
                    color = Color(0xFFB0BEC5),
                    modifier = Modifier.testTag("home_logged_sets_count")
                )
            }
            OutlinedButton(
                onClick = onNavigateProfile,
                modifier = Modifier.testTag("btn_home_profile")
            ) {
                Text("Profile")
            }
        }

        if (storageStatus.isLowStorageWarning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF4A1D1D)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().testTag("banner_low_storage")
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "Low phone storage (%.2f GB free). Free up space or delete old set videos in History so recordings don't stop early.",
                        storageStatus.freeStorageGb
                    ),
                    color = Color(0xFFFFCA28),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        for (lift in LiftType.entries) {
            val setupHint = when (lift) {
                LiftType.DEADLIFT -> "Side view • Place phone at hip-to-knee height (2.5–4 m away)"
                LiftType.BACK_SQUAT -> "Side or front view • Barbell, SSB & Box Squat auto-detected (2.5–4 m away)"
                LiftType.BENCH_PRESS -> "Side or foot-end view • Flat, Paused, Close-Grip & Incline auto-detected"
                LiftType.OVERHEAD_PRESS -> "Side or front view • Strict & Push Press auto-detected • Leave overhead room"
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A222D)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onStartLift(lift) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = lift.displayName,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = setupHint,
                            fontSize = 13.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Button(
                        onClick = { onStartLift(lift) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(48.dp).testTag("btn_start_${lift.name.lowercase()}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VideoCameraGlyph(color = Color(0xFF08120C), modifier = Modifier.size(18.dp))
                            Text("Record", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Developer & Demo Tools are shown only when Developer Mode is enabled in Settings
        if (developerModeEnabled) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF131920)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDevTools = !showDevTools }
                            .testTag("btn_toggle_home_dev_tools"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Developer & Demo Tools",
                            color = Color(0xFF94A3B8),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = if (showDevTools) "Hide ▴" else "Show ▾",
                            color = Color(0xFF00E5FF),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (showDevTools) {
                        Text(
                            text = "Try sample set analysis without recording:",
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp
                        )
                        for (lift in LiftType.entries) {
                            OutlinedButton(
                                onClick = { onQuickImportFixtureAndAnalyze(lift) },
                                modifier = Modifier.fillMaxWidth().testTag("btn_import_fixture_${lift.name.lowercase()}")
                            ) {
                                Text("Sample ${lift.displayName} Analysis")
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onNavigateHistory,
                                modifier = Modifier.weight(1f).testTag("btn_home_history")
                            ) {
                                Text("History", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = onNavigateReplayer,
                                modifier = Modifier.weight(1f).testTag("btn_home_replayer")
                            ) {
                                Text("Replayer", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = onNavigateSelfTest,
                                modifier = Modifier.weight(1f).testTag("btn_home_selftest")
                            ) {
                                Text("Self-Test", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = onNavigateSettings,
                                modifier = Modifier.weight(1f).testTag("btn_home_settings")
                            ) {
                                Text("Settings", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Crisp vector video-camera icon drawn directly on Canvas (no asset bloat).
 */
@Composable
fun VideoCameraGlyph(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bodyW = w * 0.66f
        val bodyH = h * 0.64f
        val bodyTop = (h - bodyH) / 2f
        drawRoundRect(
            color = color,
            topLeft = Offset(0f, bodyTop),
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f)
        )
        val lensPath = Path().apply {
            moveTo(bodyW + w * 0.04f, h * 0.42f)
            lineTo(w, h * 0.24f)
            lineTo(w, h * 0.76f)
            lineTo(bodyW + w * 0.04f, h * 0.58f)
            close()
        }
        drawPath(path = lensPath, color = color)
    }
}

/**
 * Legacy SetSetupScreen kept keyboard-safe with sticky bottom actions in case opened directly.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetSetupScreen(
    setupState: SetSetupUiState,
    uploadPolicy: UploadPolicy = UploadPolicy.WIFI_ONLY,
    onUpdateSetup: ((SetSetupUiState) -> SetSetupUiState) -> Unit,
    onProceedToFraming: () -> Unit,
    onBack: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val variantsForLift = remember(setupState.liftType) {
        LiftVariant.entries.filter { it.liftType == setupState.liftType }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(20.dp)
            .testTag("screen_set_setup")
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "${setupState.liftType.displayName} Options",
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )

            if (variantsForLift.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (v in variantsForLift) {
                        FilterChip(
                            selected = setupState.liftVariant == v,
                            onClick = { onUpdateSetup { it.copy(liftVariant = v) } },
                            label = { Text(v.displayName) },
                            modifier = Modifier.testTag("chip_setup_variant_${v.name.lowercase()}")
                        )
                    }
                }
            }

            FramingGuideCard(
                liftType = setupState.liftType,
                uploadPolicy = uploadPolicy
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = setupState.loadText,
                    onValueChange = { text -> onUpdateSetup { it.copy(loadText = text) } },
                    label = { Text("Weight (${setupState.loadUnits.symbol})") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.weight(1f).testTag("input_set_load")
                )
                for (u in LoadUnits.entries) {
                    FilterChip(
                        selected = setupState.loadUnits == u,
                        onClick = { onUpdateSetup { it.copy(loadUnits = u) } },
                        label = { Text(u.symbol) },
                        modifier = Modifier.testTag("chip_setup_units_${u.symbol}")
                    )
                }
            }

            OutlinedTextField(
                value = setupState.targetRepsText,
                onValueChange = { text -> onUpdateSetup { it.copy(targetRepsText = text) } },
                label = { Text("Target Reps") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag("input_target_reps")
            )

            Text("Voice Coaching", color = Color.White, fontWeight = FontWeight.Bold)
            for (mode in CueTimingMode.entries) {
                FilterChip(
                    selected = setupState.cueTimingMode == mode,
                    onClick = { onUpdateSetup { it.copy(cueTimingMode = mode) } },
                    label = { Text(mode.label) }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = {
                    focusManager.clearFocus()
                    onBack()
                },
                modifier = Modifier.weight(1f).height(52.dp).testTag("btn_setup_back")
            ) {
                Text("Back")
            }
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onProceedToFraming()
                },
                modifier = Modifier.weight(1f).height(52.dp).testTag("btn_proceed_framing")
            ) {
                Text("Open Camera", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Full-Screen Camera & Live Coaching Screen:
 * - Opens directly from Home (no intermediate form trap).
 * - Defaults to real CameraX on devices (`preferLiveCameraByDefault = true`).
 * - Quiet Framing Mode before recording starts: zero fake rep counts, zero unsolicited fault TTS, zero green fault banners.
 * - Spoken Voice Countdown ("5 ... 4 ... 3 ... 2 ... 1 ... Recording.") when starting with a timer.
 * - Pixel-Camera-style Record/Stop shutter button + prominent top-center red Video Camera `REC MM:SS` badge while recording.
 * - Slide-up Set Options bottom sheet (`100 kg × 5 ⚙`) with +/- steppers and keyboard-safe `imePadding`.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FramingAndActiveSetScreen(
    setupState: SetSetupUiState,
    appSettings: ModelAndAppSettings,
    thresholds: ThresholdConfig,
    lifterHeightCm: Double = 175.0,
    personalBaseline: PersonalBaseline? = null,
    preferLiveCameraByDefault: Boolean = false,
    cueAudioPlayer: CueAudioPlayer = remember { FakeCueAudioPlayer() },
    voiceCommandSource: VoiceCommandSource? = null,
    thermalState: ThermalStateSnapshot = ThermalStateSnapshot(),
    lastCueLatencySample: CueLatencySample? = null,
    onUpdateSetup: ((SetSetupUiState) -> SetSetupUiState) -> Unit = {},
    onUpdateAppSettings: ((ModelAndAppSettings) -> ModelAndAppSettings) -> Unit = {},
    onToggleDimPreview: (Boolean) -> Unit = {},
    onFinishLiveSummary: ((LiveCompletedSetSummary, File?) -> Unit)? = null,
    onFinishAndAnalyzeSet: (List<PoseFrame>, File?) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hostView = LocalView.current
    val focusManager = LocalFocusManager.current

    // CAM-7: Keep screen awake while camera framing or active set is open
    DisposableEffect(hostView) {
        val prev = hostView.keepScreenOn
        hostView.keepScreenOn = true
        onDispose {
            hostView.keepScreenOn = prev
        }
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var useLiveCameraSource by rememberSaveable(preferLiveCameraByDefault) {
        mutableStateOf(preferLiveCameraByDefault)
    }
    var showOptionsSheet by rememberSaveable { mutableStateOf(false) }
    var inspectSetupGhostMode by rememberSaveable { mutableStateOf(false) }
    var dimPreviewActive by rememberSaveable(appSettings.dimPreviewDuringSet) {
        mutableStateOf(appSettings.dimPreviewDuringSet)
    }

    // Active recording lifecycle state (strictly false while framing before user presses Record)
    var isRecordingSessionActive by rememberSaveable { mutableStateOf(false) }
    var voiceCountdownRemaining by rememberSaveable { mutableIntStateOf(0) }
    var recordingElapsedSec by rememberSaveable { mutableIntStateOf(0) }
    var displayedCueText by remember { mutableStateOf<String?>(null) }
    var displayedCueNonce by remember { mutableIntStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            useLiveCameraSource = true
        }
    }

    // Automatically request camera permission once when opening on a real device
    LaunchedEffect(preferLiveCameraByDefault) {
        if (preferLiveCameraByDefault && !hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Auto-fade live coaching cue banner after 3.5s so old cues don't stay stuck on screen
    LaunchedEffect(displayedCueNonce) {
        if (displayedCueNonce > 0 && displayedCueText != null) {
            delay(3500.milliseconds)
            displayedCueText = null
        }
    }

    val previewSpec = remember(setupState.liftType, setupState.liftVariant) {
        when (setupState.liftType) {
            LiftType.DEADLIFT -> SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = setupState.liftVariant,
                repCount = 3,
                setupHoldSec = 1.6,
                interRepPauseSec = 1.05,
                anthropometry = Anthropometry.AVERAGE,
                injectedFaults = listOf(
                    FaultInjection("DL-2", 14.5, setOf(1)),
                    FaultInjection("DL-7", 1.85, setOf(2))
                )
            )
            else -> FormCoachController.defaultFixtureSpecForLift(setupState.liftType).copy(
                variant = setupState.liftVariant,
                setupHoldSec = 1.5,
                interRepPauseSec = 0.85
            )
        }
    }

    val previewFrames = remember(previewSpec) {
        val uprightLead = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, setupHoldSec = 1.4)
        ).take(40)
        val setFrames = SyntheticLiftGenerator.generateRawFrames(previewSpec).mapIndexed { idx, f ->
            f.copy(
                frameIndex = uprightLead.size + idx,
                timestampMs = 1366L + f.timestampMs
            )
        }
        uprightLead + setFrames
    }

    val liveSession = remember(
        setupState.liftType,
        setupState.liftVariant,
        setupState.cueTimingMode,
        appSettings.positiveReinforcementEnabled,
        appSettings.countRepsAloud,
        appSettings.squatDepthMode,
        lifterHeightCm,
        personalBaseline,
        thresholds,
        useLiveCameraSource
    ) {
        LiveCoachingSession(
            liftType = setupState.liftType,
            variant = setupState.liftVariant,
            cueTimingMode = setupState.cueTimingMode,
            positiveReinforcementEnabled = appSettings.positiveReinforcementEnabled,
            countRepsAloud = appSettings.countRepsAloud,
            profileHeightCm = lifterHeightCm,
            baseline = personalBaseline,
            squatDepthMode = appSettings.squatDepthMode,
            thresholds = thresholds
        )
    }

    val liveCollectedFrames = remember(liveSession) { mutableListOf<PoseFrame>() }
    var latestOutcome by remember(liveSession) { mutableStateOf<LiveFrameOutcome?>(null) }
    var framingPreviewFrame by remember(liveSession) { mutableStateOf<PoseFrame?>(null) }
    var lastObservedSetupGhost by remember(liveSession) { mutableStateOf<CorrectedPoseGhostSpec?>(null) }
    var setupGhostFrame by remember(liveSession) { mutableStateOf<PoseFrame?>(null) }
    var liveOutputFile by remember(liveSession) { mutableStateOf<File?>(null) }
    var tripleFallbackTaken by remember { mutableStateOf(false) }
    var isCameraRecording by remember { mutableStateOf(false) }
    var livePoseFps by remember { mutableStateOf(30.0) }
    var thermalBannerText by remember { mutableStateOf<String?>(null) }
    var activeCameraSourceRef by remember { mutableStateOf<CameraXFrameSource?>(null) }
    var autoEndedAlready by remember(liveSession) { mutableStateOf(false) }

    val previewView = remember { PreviewView(context) }
    val activeScope = rememberCoroutineScope()
    val latestSetupState by rememberUpdatedState(setupState)

    fun speakSystemCueIfAudible(phrase: String) {
        if (latestSetupState.cueTimingMode != CueTimingMode.MODE_C) {
            cueAudioPlayer.playCue(phrase, frameTimestampMs = null, volume = appSettings.cueVolume)
        }
    }

    fun startRecordingNow() {
        recordingElapsedSec = 0
        displayedCueText = null
        liveCollectedFrames.clear()
        val camSrc = activeCameraSourceRef
        // Reset timestamp origin & frame barrier BEFORE enabling frame collection so t_rec starts cleanly at 0ms
        camSrc?.prepareForRecordingStart()
        isRecordingSessionActive = true
        speakSystemCueIfAudible(CueLibrary.RECORDING_START_CUE)
        if (useLiveCameraSource && camSrc != null && !camSrc.isRecordingFlow.value) {
            val outDir = File(context.filesDir, "sets").apply { mkdirs() }
            val liftSlug = latestSetupState.liftType.name.lowercase()
            val outFile = File(outDir, "live_set_${System.currentTimeMillis()}_${liftSlug}.mp4")
            liveOutputFile = outFile
            activeScope.launch {
                camSrc.startRecording(outFile)
            }
        }
    }

    fun stopRecordingAndAnalyze() {
        voiceCountdownRemaining = 0
        val wasRecording = isRecordingSessionActive
        isRecordingSessionActive = false
        if (wasRecording) {
            speakSystemCueIfAudible(CueLibrary.RECORDING_STOP_CUE)
        }
        val camRef = activeCameraSourceRef
        val outFile = liveOutputFile
        val endTs = latestOutcome?.smoothedFrame?.timestampMs ?: 0L
        val summary = liveSession.triggerManualEndSet(endTs)
        val collectedCopy = liveCollectedFrames.toList()
        if (useLiveCameraSource && camRef != null) {
            activeScope.launch {
                // Wait for CameraX VideoRecordEvent.Finalize so the MP4 moov atom is flushed before analysis
                camRef.stopRecordingAndAwaitFinalize(2_500L)
                if (onFinishLiveSummary != null && (summary.recordedFrames.isNotEmpty() || (outFile != null && outFile.exists() && outFile.length() > 1024L))) {
                    onFinishLiveSummary(summary, outFile)
                } else {
                    onFinishAndAnalyzeSet(collectedCopy, outFile)
                }
            }
        } else {
            camRef?.stopRecording()
            if (onFinishLiveSummary != null && summary.recordedFrames.isNotEmpty()) {
                onFinishLiveSummary(summary, outFile)
            } else {
                onFinishAndAnalyzeSet(collectedCopy, outFile)
            }
        }
    }

    // Spoken voice countdown ("5 ... 4 ... 3 ... 2 ... 1 ... Recording.")
    val activeVoiceContext = when {
        !isRecordingSessionActive -> VoiceCommandContextState.FRAMING
        latestOutcome?.stateSnapshot?.state == SetState.PAUSE -> VoiceCommandContextState.PAUSE
        else -> VoiceCommandContextState.ACTIVE_REP
    }
    LaunchedEffect(voiceCommandSource, appSettings.voiceCommandsEnabled, activeVoiceContext) {
        voiceCommandSource?.updateListeningState(appSettings.voiceCommandsEnabled, activeVoiceContext)
    }
    LaunchedEffect(voiceCommandSource) {
        voiceCommandSource?.commandsFlow?.collect { cmd ->
            when (cmd) {
                VoiceCommand.START_SET -> {
                    if (!isRecordingSessionActive && voiceCountdownRemaining == 0) {
                        if (latestSetupState.startCountdownSec > 0) {
                            voiceCountdownRemaining = latestSetupState.startCountdownSec
                        } else {
                            startRecordingNow()
                        }
                    }
                }
                VoiceCommand.END_SET -> {
                    if (isRecordingSessionActive || voiceCountdownRemaining > 0) {
                        stopRecordingAndAnalyze()
                    }
                }
                else -> {}
            }
        }
    }

    LaunchedEffect(voiceCountdownRemaining) {
        if (voiceCountdownRemaining > 0) {
            speakSystemCueIfAudible(voiceCountdownRemaining.toString())
            delay(1000.milliseconds)
            if (voiceCountdownRemaining == 1) {
                voiceCountdownRemaining = 0
                startRecordingNow()
            } else if (voiceCountdownRemaining > 1) {
                voiceCountdownRemaining -= 1
            }
        }
    }

    // Recording elapsed MM:SS ticker (skipped under Robolectric virtual clock so test idling stays deterministic)
    val isRobolectricRuntime = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    LaunchedEffect(isRecordingSessionActive) {
        if (isRecordingSessionActive && !isRobolectricRuntime) {
            while (isRecordingSessionActive) {
                delay(1000.milliseconds)
                recordingElapsedSec += 1
            }
        }
    }

    // TEST-1: FileFrameSource runs ONLY AFTER recording is started (never unsolicited during framing!)
    LaunchedEffect(liveSession, useLiveCameraSource, isRecordingSessionActive) {
        if (!useLiveCameraSource && isRecordingSessionActive && liveCollectedFrames.isEmpty()) {
            val fileSource = FileFrameSource(
                frames = previewFrames,
                speedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE
            )
            fileSource.applyThermalDegradation(thermalState.action)
            thermalBannerText = fileSource.thermalBannerFlow.value
            val outDir = File(context.filesDir, "sets").apply { mkdirs() }
            val outFile = File(outDir, "file_live_set_${System.currentTimeMillis()}.mp4")
            liveOutputFile = outFile
            fileSource.frameStream().collect { pf ->
                val out = liveSession.processFrame(pf, currentPoseFps = 30.0)
                if (out.shouldStartRecording && !fileSource.isRecordingFlow.value) {
                    fileSource.startRecording(outFile)
                }
                if (out.shouldStopRecording && fileSource.isRecordingFlow.value) {
                    fileSource.stopRecording()
                }
                if (out.setupGhostSpec != null && lastObservedSetupGhost == null) {
                    lastObservedSetupGhost = out.setupGhostSpec
                    setupGhostFrame = out.smoothedFrame
                }
                for (utt in out.utterancesToSpeak) {
                    cueAudioPlayer.playCue(utt.text, utt.frameTimestampMs, appSettings.cueVolume)
                    displayedCueText = utt.text
                    displayedCueNonce += 1
                }
                liveCollectedFrames.add(pf)
                latestOutcome = out
            }
        }
    }

    // CAM-1..8, POSE-1, POSE-10: Live CameraX + MediaPipe LIVE_STREAM
    DisposableEffect(useLiveCameraSource, hasCameraPermission, setupState.cameraFacing, liveSession) {
        var camSource: CameraXFrameSource? = null
        var detector: MediaPipePoseDetector? = null
        if (useLiveCameraSource && hasCameraPermission) {
            detector = MediaPipePoseDetector(
                context = context,
                runningMode = RunningMode.LIVE_STREAM
            )
            val source = CameraXFrameSource(
                context = context,
                lifecycleOwner = lifecycleOwner,
                previewSurfaceProvider = previewView.surfaceProvider,
                cameraFacing = setupState.cameraFacing,
                recordingPreset = appSettings.recordingPreset,
                recordAudio = appSettings.recordAudio,
                hardCapSetDurationSec = thresholds.hardCapSetDurationSec,
                poseDetector = detector
            )
            camSource = source
            activeCameraSourceRef = source
            source.bindUseCases()
            source.applyThermalDegradation(thermalState.action)

            activeScope.launch {
                source.tripleBindingFallbackTakenFlow.collect { fallback ->
                    tripleFallbackTaken = fallback
                }
            }
            activeScope.launch {
                source.isRecordingFlow.collect { rec ->
                    isCameraRecording = rec
                }
            }
            activeScope.launch {
                source.poseFpsFlow.collect { fps ->
                    if (fps > 0.0) livePoseFps = fps
                }
            }
            activeScope.launch {
                source.thermalBannerFlow.collect { banner ->
                    thermalBannerText = banner
                }
            }
            activeScope.launch {
                source.frameStream().collect { pf ->
                    framingPreviewFrame = pf
                    // Only run active rep/fault coaching once user has started recording!
                    if (isRecordingSessionActive) {
                        liveCollectedFrames.add(pf)
                        val effFps = if (source.poseFpsFlow.value > 0.5) source.poseFpsFlow.value else 25.0
                        val out = liveSession.processFrame(pf, currentPoseFps = effFps)
                        latestOutcome = out

                        if (out.setupGhostSpec != null) {
                            lastObservedSetupGhost = out.setupGhostSpec
                            setupGhostFrame = out.smoothedFrame
                        }
                        for (utt in out.utterancesToSpeak) {
                            // Do not repeat "Ready." once already recording
                            if (utt.eventOrFaultId != "FRAMING_READY") {
                                cueAudioPlayer.playCue(utt.text, utt.frameTimestampMs, appSettings.cueVolume)
                                displayedCueText = utt.text
                                displayedCueNonce += 1
                            }
                        }
                        if (out.shouldStopRecording && setupState.autoEndSetEnabled && !autoEndedAlready) {
                            autoEndedAlready = true
                            stopRecordingAndAnalyze()
                        }
                    }
                }
            }
        }
        onDispose {
            activeCameraSourceRef = null
            camSource?.close()
            detector?.close()
        }
    }

    LaunchedEffect(thermalState.action, activeCameraSourceRef) {
        activeCameraSourceRef?.applyThermalDegradation(thermalState.action)
    }

    val rawDisplayFrame = when {
        inspectSetupGhostMode && setupGhostFrame != null -> setupGhostFrame
        useLiveCameraSource && isRecordingSessionActive && latestOutcome != null -> latestOutcome?.smoothedFrame
        useLiveCameraSource -> framingPreviewFrame
        isRecordingSessionActive && latestOutcome != null -> latestOutcome?.smoothedFrame
        else -> previewFrames.firstOrNull()
    }

    val activeFramingStatus = if (isRecordingSessionActive && latestOutcome != null) {
        latestOutcome?.framingStatus
    } else {
        remember(rawDisplayFrame, setupState.liftType, thresholds) {
            rawDisplayFrame?.takeIf { it.numPosesDetected > 0 }?.let {
                FramingEvaluator.evaluate(it, setupState.liftType, BodySide.LEFT, thresholds)
            }
        }
    }
    val activeSetupGhost = if (inspectSetupGhostMode) {
        lastObservedSetupGhost ?: latestOutcome?.setupGhostSpec
    } else if (isRecordingSessionActive) {
        latestOutcome?.setupGhostSpec
    } else {
        null
    }

    val recordingVisualActive = isRecordingSessionActive || (useLiveCameraSource && isCameraRecording)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("screen_framing_active_set")
    ) {
        // 1. Camera Viewport (or Camera Permission Prompt if needed on real device)
        if (useLiveCameraSource && hasCameraPermission) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize().testTag("camerax_preview_view")
            )
        } else if (useLiveCameraSource && !hasCameraPermission) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A222D)),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VideoCameraGlyph(color = Color(0xFF00E676), modifier = Modifier.size(40.dp))
                    Text(
                        text = "Camera Access Needed",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Allow camera access so FormCoach can show your live framing view and record your set.",
                        color = Color(0xFFB0BEC5),
                        fontSize = 14.sp
                    )
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.fillMaxWidth().testTag("btn_grant_camera_permission")
                    ) {
                        Text("Allow Camera", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 2. CAM-7: Optional battery-saving dim preview scrim (active ONLY while recording a set if enabled in Settings)
        if (appSettings.dimPreviewDuringSet && recordingVisualActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xD805070A))
                    .testTag("scrim_dim_preview")
            )
        }

        // 3. Skeleton & Active Recording Overlay (quiet while framing; shows reps & cues ONLY while recording)
        SkeletonOverlay(
            frame = rawDisplayFrame,
            recentFramesForTrail = if (isRecordingSessionActive && liveCollectedFrames.isNotEmpty()) {
                liveCollectedFrames.takeLast(60)
            } else {
                emptyList()
            },
            liftType = setupState.liftType,
            nearSide = latestOutcome?.nearSide ?: BodySide.LEFT,
            scalePxPerCm = latestOutcome?.scalePxPerCm ?: previewSpec.scalePxPerCm,
            repCount = if (isRecordingSessionActive) (latestOutcome?.stateSnapshot?.repCount ?: 0) else 0,
            currentPhase = if (isRecordingSessionActive) (latestOutcome?.stateSnapshot?.subPhase ?: RepPhase.SETUP) else RepPhase.NONE,
            lastCueText = if (isRecordingSessionActive) displayedCueText else null,
            lowConfidence = isRecordingSessionActive && (latestOutcome?.lowConfidenceActive == true),
            isRecording = recordingVisualActive,
            setupGhostSpec = activeSetupGhost,
            liftVariant = setupState.liftVariant,
            squatDepthMode = appSettings.squatDepthMode,
            currentSetState = if (isRecordingSessionActive) (latestOutcome?.stateSnapshot?.state ?: SetState.SETUP) else SetState.FRAMING,
            elapsedSetSec = if (recordingVisualActive) recordingElapsedSec else null,
            thresholds = thresholds,
            modifier = Modifier.fillMaxSize()
        )

        // 4. Top Camera Header Bar: [✕ Back + Lift]   [📹 ● REC 00:12]   [100 kg × 5 ⚙]
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = 14.dp, start = 14.dp, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        activeCameraSourceRef?.stopRecording()
                        onCancel()
                    },
                    modifier = Modifier.testTag("btn_camera_close")
                ) {
                    Text(
                        text = "✕ ${setupState.liftType.displayName}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Prominent Camera App Recording Indicator (`📹 ● REC MM:SS`)
                if (recordingVisualActive) {
                    val mins = recordingElapsedSec / 60
                    val secs = recordingElapsedSec % 60
                    Surface(
                        color = Color(0xEECC162B),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.testTag("badge_recording_active")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VideoCameraGlyph(color = Color.White, modifier = Modifier.size(18.dp))
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .background(Color.White, CircleShape)
                            )
                            Text(
                                text = String.format(Locale.US, "REC %02d:%02d", mins, secs),
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = { showOptionsSheet = true },
                    modifier = Modifier.testTag("btn_camera_quick_options")
                ) {
                    Text(
                        text = "Options ⚙",
                        color = Color(0xFFE2E8F0),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            FramingChecklistCard(framingStatus = activeFramingStatus)

            if (lastObservedSetupGhost != null) {
                Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = inspectSetupGhostMode,
                        onClick = { inspectSetupGhostMode = !inspectSetupGhostMode },
                        label = { Text("Show Form Fix Guide") },
                        modifier = Modifier.testTag("chip_preview_ovl8_ghost")
                    )
                }
            }

            if (tripleFallbackTaken) {
                Surface(
                    color = Color(0xFFFFB300),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("banner_cam6_fallback")
                ) {
                    Text(
                        text = "Live coaching only — video saving unavailable on this camera.",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            val effectiveThermalBanner = thermalBannerText ?: when (thermalState.action) {
                ThermalDegradationAction.SWITCH_TO_LITE_960x540 ->
                    "Phone warm: switched to power-saving pose model"
                ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING ->
                    "Phone hot: video saving paused — live voice coaching active"
                ThermalDegradationAction.NORMAL -> null
            }
            if (effectiveThermalBanner != null) {
                Surface(
                    color = Color(0xFFD32F2F),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("banner_cam8_thermal")
                ) {
                    Text(
                        text = effectiveThermalBanner,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (appSettings.debugOverlayEnabled) {
                DebugOverlayCard(
                    frame = rawDisplayFrame,
                    nearSide = latestOutcome?.nearSide ?: BodySide.LEFT,
                    state = if (isRecordingSessionActive) (latestOutcome?.stateSnapshot?.state ?: SetState.SETUP) else SetState.FRAMING,
                    subPhase = latestOutcome?.stateSnapshot?.subPhase ?: RepPhase.NONE,
                    framingStatus = activeFramingStatus,
                    poseFps = if (useLiveCameraSource) livePoseFps else 30.0,
                    thermalStatus = thermalState.statusName,
                    cueLatencyMs = lastCueLatencySample?.frameToAudioMs,
                    thresholds = thresholds
                )
            }
        }

        // 5. Bottom Camera Control Dock (Pixel-Camera-style floating pill: Voice Timer + Record/Stop Shutter + Flip Lens)
        Surface(
            color = Color(0xD90B0F14),
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Self-timer start delay selector (hidden while recording so the Stop bar stays clean)
                if (!recordingVisualActive) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Start Delay:",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        for (sec in listOf(0, 3, 5, 10)) {
                            FilterChip(
                                selected = setupState.startCountdownSec == sec,
                                onClick = { onUpdateSetup { it.copy(startCountdownSec = sec) } },
                                label = { Text(if (sec == 0) "Now" else "${sec}s", fontSize = 12.sp) },
                                modifier = Modifier.testTag("chip_voice_timer_$sec")
                            )
                        }
                    }
                }

                val isVoiceMuted = setupState.cueTimingMode == CueTimingMode.MODE_C
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left: Clear Voice On / Muted toggle (weighted 1f so center shutter stays dead-center)
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        FilterChip(
                            selected = !isVoiceMuted,
                            onClick = {
                                val nextMode = if (latestSetupState.cueTimingMode == CueTimingMode.MODE_C) {
                                    CueTimingMode.MODE_A
                                } else {
                                    CueTimingMode.MODE_C
                                }
                                onUpdateSetup { it.copy(cueTimingMode = nextMode) }
                            },
                            label = {
                                Text(
                                    text = if (isVoiceMuted) "🔇 Muted" else "🔊 Voice On",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier.testTag("chip_voice_mute_toggle")
                        )
                    }

                    // Center: Classic Camera Record / Voice-Countdown-Cancel / Stop Shutter Button
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        when {
                            voiceCountdownRemaining > 0 -> {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .testTag("btn_cancel_countdown")
                                        .size(78.dp)
                                        .border(4.dp, Color(0xFFFFB300), CircleShape)
                                        .clickable { voiceCountdownRemaining = 0 }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(62.dp)
                                            .background(Color(0xFF332407), CircleShape)
                                    ) {
                                        Text(
                                            text = "$voiceCountdownRemaining",
                                            color = Color(0xFFFFCA28),
                                            fontSize = 26.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Tap to Cancel", color = Color(0xFFFFCA28), fontSize = 11.sp)
                            }

                            recordingVisualActive -> {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .testTag("btn_end_set_analyze")
                                        .size(78.dp)
                                        .border(4.dp, Color(0xFFFF5252), CircleShape)
                                        .clickable { stopRecordingAndAnalyze() }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(62.dp)
                                            .background(Color(0xFF2B1216), CircleShape)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .background(Color(0xFFFF1744), RoundedCornerShape(6.dp))
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Stop • or step away to finish", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }

                            else -> {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .testTag("btn_record_shutter")
                                        .size(78.dp)
                                        .border(4.dp, Color.White, CircleShape)
                                        .clickable {
                                            if (latestSetupState.startCountdownSec > 0) {
                                                voiceCountdownRemaining = latestSetupState.startCountdownSec
                                            } else {
                                                startRecordingNow()
                                            }
                                        }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(62.dp)
                                            .background(Color(0xFFE53935), CircleShape)
                                    ) {
                                        VideoCameraGlyph(color = Color.White, modifier = Modifier.size(26.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (setupState.startCountdownSec > 0) {
                                        if (isVoiceMuted) {
                                            "Starts in ${setupState.startCountdownSec}s (muted)"
                                        } else {
                                            "Counts down ${setupState.startCountdownSec}s aloud, then records"
                                        }
                                    } else {
                                        "Records immediately"
                                    },
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    // Right: Intuitive Flip Camera Lens button (weighted 1f so center shutter stays dead-center)
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        OutlinedButton(
                            onClick = {
                                val nextLens = if (latestSetupState.cameraFacing == CameraFacing.REAR) {
                                    CameraFacing.FRONT
                                } else {
                                    CameraFacing.REAR
                                }
                                onUpdateSetup { it.copy(cameraFacing = nextLens) }
                            },
                            modifier = Modifier.testTag("btn_flip_camera")
                        ) {
                            Text(
                                text = if (setupState.cameraFacing == CameraFacing.REAR) "↻ Front" else "↻ Rear",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // 6. Keyboard-Safe Set Options Bottom Sheet (replaces the old SetSetupScreen!)
        if (showOptionsSheet) {
            val variantsForLift = remember(setupState.liftType) {
                LiftVariant.entries.filter { it.liftType == setupState.liftType }
            }
            val optionsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = {
                    focusManager.clearFocus()
                    showOptionsSheet = false
                },
                sheetState = optionsSheetState,
                shape = RoundedCornerShape(24.dp),
                containerColor = Color(0xFF161B22)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .testTag("sheet_set_options")
                ) {
                    // Sticky top header so Done never scrolls away or gets hidden by the keyboard
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${setupState.liftType.displayName} Setup",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                showOptionsSheet = false
                            },
                            modifier = Modifier.testTag("btn_close_set_options")
                        ) {
                            Text("Done", fontWeight = FontWeight.Bold)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = "FormCoach automatically counts your reps from the video and stops recording when you step away from the bar.",
                            color = Color(0xFF94A3B8),
                            fontSize = 13.sp
                        )

                        if (variantsForLift.size > 1) {
                            Text("Style / Bar Variation", color = Color(0xFFB0BEC5), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = !setupState.variantLockedByUser,
                                    onClick = {
                                        onUpdateSetup {
                                            it.copy(
                                                liftVariant = SetProcessingRequest.defaultVariantFor(setupState.liftType),
                                                variantLockedByUser = false
                                            )
                                        }
                                    },
                                    label = { Text("Auto-detect") },
                                    modifier = Modifier.testTag("chip_setup_variant_auto")
                                )
                                for (v in variantsForLift) {
                                    FilterChip(
                                        selected = setupState.variantLockedByUser && setupState.liftVariant == v,
                                        onClick = {
                                            onUpdateSetup {
                                                it.copy(liftVariant = v, variantLockedByUser = true)
                                            }
                                        },
                                        label = { Text(v.displayName) },
                                        modifier = Modifier.testTag("chip_setup_variant_${v.name.lowercase()}")
                                    )
                                }
                            }
                        }

                        if (setupState.liftType == LiftType.BACK_SQUAT) {
                            Text("Squat Depth Standard", color = Color(0xFFB0BEC5), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                for (depthMode in SquatDepthMode.entries) {
                                    val label = if (depthMode == SquatDepthMode.COMPETITION) {
                                        "Competition (Below Parallel)"
                                    } else {
                                        "Parallel"
                                    }
                                    FilterChip(
                                        selected = appSettings.squatDepthMode == depthMode,
                                        onClick = { onUpdateAppSettings { it.copy(squatDepthMode = depthMode) } },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("chip_squat_depth_${depthMode.name.lowercase()}")
                                    )
                                }
                            }
                        }

                        Text("Live Voice Coaching", color = Color(0xFFB0BEC5), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (mode in CueTimingMode.entries) {
                                FilterChip(
                                    selected = setupState.cueTimingMode == mode,
                                    onClick = { onUpdateSetup { it.copy(cueTimingMode = mode) } },
                                    label = { Text(mode.label) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Auto-stop when you step away", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text("Ends recording automatically ~2s after you finish and step away", color = Color(0xFF94A3B8), fontSize = 12.sp)
                            }
                            Switch(
                                checked = setupState.autoEndSetEnabled,
                                onCheckedChange = { enabled -> onUpdateSetup { it.copy(autoEndSetEnabled = enabled) } },
                                modifier = Modifier.testTag("switch_auto_end_set")
                            )
                        }

                        FramingGuideCard(
                            liftType = setupState.liftType,
                            uploadPolicy = appSettings.uploadPolicy
                        )

                        if (appSettings.developerModeEnabled) {
                            HorizontalDivider(color = Color(0xFF334155))
                            Text("Developer Video Input", color = Color(0xFF94A3B8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = useLiveCameraSource,
                                    onClick = {
                                        if (hasCameraPermission) {
                                            useLiveCameraSource = true
                                        } else {
                                            permissionLauncher.launch(Manifest.permission.CAMERA)
                                        }
                                    },
                                    label = { Text("Phone Camera") },
                                    modifier = Modifier.testTag("chip_source_camerax")
                                )
                                FilterChip(
                                    selected = !useLiveCameraSource,
                                    onClick = { useLiveCameraSource = false },
                                    label = { Text("Simulated Demo Lift") },
                                    modifier = Modifier.testTag("chip_source_file")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

/**
 * Section 11.2 #6, GEM-1..11, OVL-2, OVL-7:
 * Post-Set Review Screen with Set Metrics Header, Queued/Flash/Deep debrief controls,
 * GEM-9 unverified & GEM-10 visual confidence badges, GEM-4 collapsed schema-failure raw output,
 * GEM-11 per-issue feedback, DEV-8 Ground Truth Labeler, DEV-5 Request Inspector,
 * and Media3 SnippetVideoPlayer + SkeletonOverlay + FaultEvidenceOverlay.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PostSetReviewScreen(
    reviewState: SetReviewDetailState,
    appSettings: ModelAndAppSettings,
    thresholds: ThresholdConfig,
    hasApiKey: Boolean = false,
    initialTab: Int = 0,
    onNavigateBack: () -> Unit = {},
    onFeedback: (Long, String) -> Unit,
    onIssueFeedback: (Long, Int, String, String) -> Unit = { _, _, _, _ -> },
    onAnalyzeNow: (Long) -> Unit = {},
    onQuickFlashDebrief: (Long) -> Unit = {},
    onReanalyzeDeep: (Long) -> Unit = {},
    onSaveNotes: (String) -> Unit = {},
    onSaveLoad: (Double?, LoadUnits) -> Unit = { _, _ -> },
    onSpeakSummary: () -> Unit = {},
    voiceCommandSource: VoiceCommandSource? = null,
    onSaveAsBaseline: () -> Unit = {},
    onPinReferenceRep: (Long, Long) -> Unit = { _, _ -> },
    onDeleteVideoKeepMetrics: () -> Unit = {},
    onOpenGroundTruth: () -> Unit = {},
    onOpenInspector: () -> Unit = {},
    onExportFixture: () -> Unit,
    onBackToHome: () -> Unit,
    onGoToHistory: () -> Unit
) {
    var selectedTab by rememberSaveable(reviewState.setEntity?.id, initialTab) { mutableIntStateOf(initialTab) }
    var showWhyDialog by rememberSaveable { mutableStateOf(false) }
    var submittedReportThumbs by rememberSaveable { mutableStateOf<String?>(null) }
    var showRawSchemaOutput by rememberSaveable { mutableStateOf(false) }
    var selectedOverlayIdx by rememberSaveable { mutableIntStateOf(0) }
    var activeSnippetStartRawMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var activeSnippetEndRawMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedRepClipNumber by rememberSaveable { mutableStateOf<Int?>(null) }
    var playingIssueSnippetMode by rememberSaveable { mutableStateOf(false) }
    var videoSelectionNonce by rememberSaveable { mutableIntStateOf(0) }
    var externalSeekOffsetMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var externalSeekNonce by rememberSaveable { mutableIntStateOf(0) }
    var notesInput by rememberSaveable(reviewState.setEntity?.id, reviewState.setEntity?.notes) {
        mutableStateOf(reviewState.setEntity?.notes ?: "")
    }
    val isRobolectricTest = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    val hasRealSetVideo = remember(reviewState.setEntity?.videoUri) {
        val f = reviewState.setEntity?.videoUri?.let(::File)
        !isRobolectricTest && f != null && f.exists() && f.length() > 1024L
    }

    val json = remember { Json { ignoreUnknownKeys = true } }
    val issues: List<CoachReportIssueDto> = remember(reviewState.report?.issuesJson) {
        val raw = reviewState.report?.issuesJson
        if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching {
                json.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), raw)
            }.getOrDefault(emptyList())
        }
    }

    val measuredFaultIdsInSet: Set<String> = remember(reviewState.reps) {
        reviewState.reps.flatMap { rep ->
            runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
            }.getOrDefault(emptyList())
        }.toSet()
    }

    val positives: List<String> = remember(
        reviewState.report?.positivesJson,
        reviewState.setEntity?.lift,
        reviewState.reps,
        measuredFaultIdsInSet
    ) {
        val rawPositives = reviewState.report?.positivesJson
        val decoded = if (rawPositives.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), rawPositives)
            }.getOrDefault(emptyList())
                .map { FaultDisplayNames.sanitizeUserText(it) }
                .filter { it.isNotBlank() }
        }
        if (decoded.isNotEmpty()) {
            decoded
        } else {
            val countedCount = reviewState.reps.count { it.counted }
            if (countedCount > 0) {
                val lt = runCatching {
                    LiftType.valueOf(reviewState.setEntity?.lift ?: "DEADLIFT")
                }.getOrDefault(LiftType.DEADLIFT)
                FaultDisplayNames.positiveHighlightsForSet(lt, countedCount, measuredFaultIdsInSet)
            } else {
                emptyList()
            }
        }
    }

    val nearSideForReview = remember(reviewState.setEntity?.nearSide) {
        runCatching { BodySide.valueOf(reviewState.setEntity?.nearSide ?: "LEFT") }.getOrDefault(BodySide.LEFT)
    }

    val playbackFrames = remember(reviewState.processedBundle, reviewState.smoothedFrames) {
        reviewState.processedBundle?.localizedSet?.smoothedFrames ?: reviewState.smoothedFrames
    }

    // Slice frames to the active issue snippet window when watching a specific rep's clip
    val displayedPlaybackFrames = remember(playbackFrames, activeSnippetStartRawMs, activeSnippetEndRawMs) {
        val sMs = activeSnippetStartRawMs
        val eMs = activeSnippetEndRawMs
        if (sMs != null && eMs != null && eMs > sMs) {
            val sliced = playbackFrames.filter { it.timestampMs in sMs..eMs }
            sliced.ifEmpty { playbackFrames }
        } else {
            playbackFrames
        }
    }

    val overlaySpecs: List<FaultEvidenceOverlaySpec> = remember(
        reviewState.snippets,
        issues,
        playbackFrames,
        nearSideForReview
    ) {
        val fromSnippets = reviewState.snippets.mapNotNull { snip ->
            runCatching {
                json.decodeFromString(FaultEvidenceOverlaySpec.serializer(), snip.overlayConfigJson)
            }.getOrNull()
        }
        if (fromSnippets.isNotEmpty()) {
            fromSnippets
        } else if (playbackFrames.isNotEmpty() && issues.isNotEmpty()) {
            val midFrame = playbackFrames[playbackFrames.size / 2]
            issues.map { iss ->
                FaultEvidenceCalculator.compute(
                    faultId = iss.id,
                    currentFrame = midFrame,
                    nearSide = nearSideForReview,
                    scalePxPerCm = reviewState.setEntity?.scalePxPerCm ?: 3.5,
                    thresholds = thresholds,
                    issueTitle = iss.title,
                    whatISee = iss.whatISee,
                    confidence = iss.confidence
                )
            }
        } else {
            emptyList()
        }
    }

    var currentFrameIdx by remember(displayedPlaybackFrames.size, activeSnippetStartRawMs) {
        mutableIntStateOf(0)
    }
    var playbackSpeed by rememberSaveable { mutableFloatStateOf(1.0f) }
    var isPlaying by rememberSaveable(reviewState.setEntity?.id, initialTab) {
        mutableStateOf(!isRobolectricTest && initialTab == 2)
    }
    var loopEnabled by rememberSaveable { mutableStateOf(true) }

    // Only run synthetic frame ticker when no real MP4 video exists (otherwise ExoPlayer drives currentFrameIdx cleanly)
    LaunchedEffect(isPlaying, playbackSpeed, loopEnabled, displayedPlaybackFrames.size, hasRealSetVideo) {
        if (isPlaying && !hasRealSetVideo && !isRobolectricTest && displayedPlaybackFrames.size > 1) {
            val delayMs = (33f / playbackSpeed.coerceAtLeast(0.1f)).toLong().coerceAtLeast(16L)
            while (isPlaying) {
                delay(delayMs.milliseconds)
                val next = currentFrameIdx + 1
                if (next <= displayedPlaybackFrames.lastIndex) {
                    currentFrameIdx = next
                } else if (loopEnabled) {
                    currentFrameIdx = 0
                } else {
                    isPlaying = false
                }
            }
        }
    }

    val countedReps = remember(reviewState.reps) { reviewState.reps.filter { it.counted } }
    val setVbtSummary = remember(reviewState.setEntity, reviewState.reps, thresholds) {
        val se = reviewState.setEntity ?: return@remember null
        val lt = runCatching { LiftType.valueOf(se.lift) }.getOrDefault(LiftType.DEADLIFT)
        val lv = runCatching { LiftVariant.valueOf(se.variant) }
            .getOrDefault(SetProcessingRequest.defaultVariantFor(lt))
        val u = if (se.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
        val repInputs = reviewState.reps.map { re ->
            val (ecc, dwell, conc) = LongitudinalTrendsCalculator.parseDurationsJson(re.durationsJson)
            val depthCm = LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson(re.anglesAtKeyInstantsJson)
            val fIds = runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), re.faultsSummaryJson)
            }.getOrDefault(emptyList())
            TrendRepInput(
                repIndex = re.repIndex,
                counted = re.counted,
                isReference = re.isReference,
                meanVelocityMpS = re.meanVelocityMpS,
                peakVelocityMpS = re.peakVelocityMpS,
                romCm = re.romCm,
                maxBarDeviationCm = re.maxBarDeviationCm,
                eccentricSec = ecc,
                bottomDwellSec = dwell,
                concentricSec = conc,
                squatDepthRelativeToKneeCm = depthCm,
                faultIdsWithSeverities = fIds.map { it to 2 }
            )
        }
        LongitudinalTrendsCalculator.summarizeSet(
            TrendSetInput(
                setId = se.id,
                sessionId = se.sessionId,
                createdAtMs = se.createdAt,
                liftType = lt,
                variant = lv,
                load = se.load,
                units = u,
                reps = repInputs
            ),
            thresholds = thresholds
        )
    }

    LaunchedEffect(voiceCommandSource, appSettings.voiceCommandsEnabled) {
        voiceCommandSource?.updateListeningState(appSettings.voiceCommandsEnabled, VoiceCommandContextState.REVIEW)
    }
    LaunchedEffect(voiceCommandSource, countedReps) {
        voiceCommandSource?.commandsFlow?.collect { cmd ->
            when (cmd) {
                VoiceCommand.WHAT_HAPPENED -> onSpeakSummary()
                VoiceCommand.REPLAY_LAST_REP -> {
                    val lastRep = countedReps.lastOrNull()
                    if (lastRep != null) {
                        val pts = runCatching {
                            json.decodeFromString(PhaseTimestamps.serializer(), lastRep.phaseTimestampsJson)
                        }.getOrNull()
                        if (pts != null && pts.repEndMs > pts.repStartMs) {
                            activeSnippetStartRawMs = (pts.repStartMs - 400L).coerceAtLeast(0L)
                            activeSnippetEndRawMs = pts.repEndMs + 400L
                        } else {
                            activeSnippetStartRawMs = null
                            activeSnippetEndRawMs = null
                        }
                        selectedRepClipNumber = lastRep.repIndex
                        playingIssueSnippetMode = false
                        videoSelectionNonce += 1
                        selectedTab = 2
                    }
                }
                else -> {}
            }
        }
    }
    val meanVel = remember(countedReps) {
        if (countedReps.isEmpty()) 0.0 else countedReps.map { it.meanVelocityMpS }.average()
    }
    val velocityLossPct = remember(countedReps) {
        val best = countedReps.maxOfOrNull { it.meanVelocityMpS } ?: 0.0
        val last = countedReps.lastOrNull()?.meanVelocityMpS ?: 0.0
        if (best > 0.05 && countedReps.size >= 2) ((best - last) / best * 100.0).coerceAtLeast(0.0) else 0.0
    }
    val clipDurationSec = remember(reviewState.setEntity) {
        val se = reviewState.setEntity
        if (se != null) {
            val trimmedSpan = se.trimmedEndMs - se.trimmedStartMs
            val effectiveMs = if (trimmedSpan > 500L) trimmedSpan else se.videoDurationMs.coerceAtLeast(1000L)
            effectiveMs / 1000.0
        } else {
            15.0
        }
    }

    val friendlyLiftName = remember(reviewState.setEntity?.lift) {
        runCatching { LiftType.valueOf(reviewState.setEntity?.lift ?: "").displayName }
            .getOrDefault(reviewState.setEntity?.lift ?: "Set")
    }
    val friendlyVariantName = remember(reviewState.setEntity?.variant) {
        runCatching { LiftVariant.valueOf(reviewState.setEntity?.variant ?: "").displayName }
            .getOrDefault("")
    }
    val friendlyStatusLabel = remember(
        reviewState.setEntity?.status,
        reviewState.report?.mode,
        reviewState.isAnalyzing,
        countedReps.size
    ) {
        when {
            reviewState.isAnalyzing -> "Analyzing…"
            reviewState.setEntity?.status == "queued" -> "Waiting for Wi-Fi (AI Queued)"
            countedReps.isEmpty() -> "0 Reps Detected"
            reviewState.setEntity?.status == "analyzed" && reviewState.report?.mode != "rules_only" -> "AI Video + Pose"
            else -> "On-Device Pose Only"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(16.dp)
            .testTag("screen_post_set_review")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                OutlinedButton(
                    onClick = onNavigateBack,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(36.dp).testTag("btn_review_back")
                ) {
                    Text(
                        text = "← Back",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = "$friendlyLiftName Review",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    maxLines = 1
                )
            }
            Text(
                text = friendlyStatusLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    reviewState.setEntity?.status == "queued" || countedReps.isEmpty() -> Color(0xFFFFB300)
                    reviewState.setEntity?.status == "analyzed" && reviewState.report?.mode != "rules_only" -> Color(0xFF00E676)
                    else -> Color(0xFF38BDF8)
                },
                modifier = Modifier.testTag("review_set_status")
            )
        }

        // Clean, weight-free Set Metrics Header + Workout Timestamp
        reviewState.setEntity?.let { se ->
            val repSummary = "${countedReps.size} ${if (countedReps.size == 1) "rep" else "reps"}"
            val variantPrefix = if (friendlyVariantName.isNotBlank()) "$friendlyVariantName • " else ""
            val speedLossSuffix = if (countedReps.size >= 2 && velocityLossPct >= 3.0) {
                String.format(Locale.US, " • %.0f%% speed drop", velocityLossPct)
            } else ""
            val tsFormatted = formatWorkoutTimestamp(se.createdAt)
            OptionalPostSetWeightChipRow(
                timestampLabel = tsFormatted,
                currentLoad = se.load,
                currentUnits = se.units,
                onSaveLoad = onSaveLoad
            )
            Text(
                text = String.format(
                    Locale.US,
                    "%s%s • %.0fs set • Avg bar speed %.2f m/s%s",
                    variantPrefix,
                    repSummary,
                    clipDurationSec,
                    meanVel,
                    speedLossSuffix
                ),
                color = Color(0xFFB0BEC5),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp).testTag("review_metrics_header")
            )
        }

        if (reviewState.report?.safetyFlag == true) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFB71C1C)),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("banner_safety_flag")
            ) {
                Text(
                    text = "Safety Warning: Potentially unsafe form detected. Lower the weight and consult a qualified coach.",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Summary", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_debrief")
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Reps (${countedReps.size})", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_reps")
            )
            Tab(
                selected = selectedTab == 2,
                onClick = {
                    activeSnippetStartRawMs = null
                    activeSnippetEndRawMs = null
                    selectedRepClipNumber = null
                    playingIssueSnippetMode = false
                    videoSelectionNonce += 1
                    isPlaying = !isRobolectricTest
                    selectedTab = 2
                },
                text = { Text("Video", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_video_overlay")
            )
            Tab(
                selected = selectedTab == 3,
                onClick = { selectedTab = 3 },
                text = { Text("Bar Path", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_bar_path")
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (selectedTab) {
            0 -> Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val setEnt = reviewState.setEntity
                if (setEnt != null && setEnt.status == "queued") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF283593)),
                        modifier = Modifier.fillMaxWidth().testTag("banner_set_queued")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Waiting for Wi-Fi to Run AI Video Review", color = Color.White, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "On-device pose summary is shown below. Tap Analyze Now to upload immediately.",
                                    color = Color(0xFFE0E7FF),
                                    fontSize = 12.sp
                                )
                            }
                            Button(
                                onClick = { onAnalyzeNow(setEnt.id) },
                                modifier = Modifier.testTag("btn_analyze_now")
                            ) {
                                Text("Analyze Now", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                // Refresh / Developer Evaluation Action Bar
                if (setEnt != null && appSettings.developerModeEnabled) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onQuickFlashDebrief(setEnt.id) },
                            enabled = !reviewState.isAnalyzing,
                            modifier = Modifier.testTag("btn_quick_flash_debrief")
                        ) {
                            Text("Quick Summary", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { onReanalyzeDeep(setEnt.id) },
                            enabled = !reviewState.isAnalyzing,
                            modifier = Modifier.testTag("btn_reanalyze_deep")
                        ) {
                            Text("Detailed Re-Analysis", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenGroundTruth,
                            modifier = Modifier.testTag("btn_open_ground_truth")
                        ) {
                            Text("Ground Truth Labeler", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenInspector,
                            modifier = Modifier.testTag("btn_review_inspector")
                        ) {
                            Text("Request Inspector", fontSize = 12.sp)
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Coach Summary",
                            color = Color(0xFF00E5FF),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        val rawSummary = reviewState.report?.summary
                            ?: reviewState.streamingSummary.ifBlank { "Analyzing your video…" }
                        Text(
                            text = FaultDisplayNames.sanitizeUserText(rawSummary),
                            color = Color.White,
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.testTag("review_summary_text")
                        )
                    }
                }

                // Upgrade to Gemini Carbon video review in one tap when API key is present on an on-device set
                if (hasApiKey && setEnt != null && setEnt.videoUri != null && reviewState.report?.mode == "rules_only") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A283B)),
                        modifier = Modifier.fillMaxWidth().testTag("card_run_carbon_review")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Gemini Carbon Video Review Ready",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = "Send your set video to Gemini Carbon for deeper visual form coaching.",
                                    color = Color(0xFFCBD5E1),
                                    fontSize = 12.sp
                                )
                            }
                            Button(
                                onClick = { onAnalyzeNow(setEnt.id) },
                                enabled = !reviewState.isAnalyzing,
                                modifier = Modifier.testTag("btn_run_carbon_review")
                            ) {
                                Text("Analyze Video", fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                // Positive habit reinforcement: highlight what went well on the lift!
                if (positives.isNotEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF102A22)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().testTag("card_what_went_well")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "What You Did Well",
                                color = Color(0xFF00E676),
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                            for (pos in positives) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "✓",
                                        color = Color(0xFF00E676),
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = pos,
                                        color = Color(0xFFE2E8F0),
                                        fontSize = 14.sp,
                                        lineHeight = 20.sp
                                    )
                                }
                            }
                        }
                    }
                }

                // Direct Set Video & Rep Snippet Correlator right on Summary tab (works even on 0-issue sets!)
                if (setEnt != null && (setEnt.videoUri != null || playbackFrames.isNotEmpty())) {
                    val setVideoFile = setEnt.videoUri?.let(::File)
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF18222C)),
                        modifier = Modifier.fillMaxWidth().testTag("card_set_video_clips")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                VideoFrameThumbnail(
                                    videoFile = setVideoFile,
                                    sampleAtMs = 1000L,
                                    modifier = Modifier
                                        .size(width = 76.dp, height = 56.dp)
                                        .clickable {
                                            activeSnippetStartRawMs = null
                                            activeSnippetEndRawMs = null
                                            selectedRepClipNumber = null
                                            playingIssueSnippetMode = false
                                            videoSelectionNonce += 1
                                            currentFrameIdx = 0
                                            playbackSpeed = 1.0f
                                            isPlaying = !isRobolectricTest
                                            selectedTab = 2
                                        }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Set Video & Rep Snippets",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "Watch the full set or tap any rep to replay it",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 12.sp
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        activeSnippetStartRawMs = null
                                        activeSnippetEndRawMs = null
                                        selectedRepClipNumber = null
                                        playingIssueSnippetMode = false
                                        videoSelectionNonce += 1
                                        currentFrameIdx = 0
                                        playbackSpeed = 1.0f
                                        isPlaying = !isRobolectricTest
                                        selectedTab = 2
                                    },
                                    modifier = Modifier.testTag("btn_watch_full_set_video")
                                ) {
                                    Text("▶ Full Set", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                }
                            }
                            if (countedReps.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    for (rep in countedReps) {
                                        val pts = runCatching {
                                            json.decodeFromString(PhaseTimestamps.serializer(), rep.phaseTimestampsJson)
                                        }.getOrNull()
                                        FilterChip(
                                            selected = false,
                                            onClick = {
                                                if (pts != null) {
                                                    activeSnippetStartRawMs = (pts.repStartMs - 300L).coerceAtLeast(0L)
                                                    activeSnippetEndRawMs = pts.repEndMs + 300L
                                                } else {
                                                    activeSnippetStartRawMs = null
                                                    activeSnippetEndRawMs = null
                                                }
                                                selectedRepClipNumber = rep.repIndex
                                                playingIssueSnippetMode = false
                                                videoSelectionNonce += 1
                                                currentFrameIdx = 0
                                                playbackSpeed = 1.0f
                                                loopEnabled = true
                                                isPlaying = !isRobolectricTest
                                                selectedTab = 2
                                            },
                                            label = { Text("▶ Rep ${rep.repIndex}", fontSize = 12.sp) },
                                            modifier = Modifier.testTag("btn_watch_rep_clip_${rep.repIndex}")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                for ((idx, issue) in issues.withIndex()) {
                    val isVisualOnly = issue.source.name == "VISUAL" || issue.id in RulesEngine.VISUAL_ONLY_FAULT_IDS || issue.id == "other"
                    val isUnverifiedModelClaim = !isVisualOnly &&
                        issue.id in FaultEvidenceCalculator.MEASURED_CATALOG_IDS &&
                        issue.id !in measuredFaultIdsInSet
                    val badgeText = when {
                        isVisualOnly -> "Video check"
                        isUnverifiedModelClaim -> "Visual note"
                        else -> "Pose verified"
                    }
                    val badgeColor = when {
                        isVisualOnly -> Color(0xFFFFD54F)
                        isUnverifiedModelClaim -> Color(0xFFFF8A65)
                        else -> Color(0xFF00E5FF)
                    }

                    val humanTitle = FaultDisplayNames.titleFor(issue.id, issue.title)
                    val repNumbersLabel = if (issue.reps.isEmpty()) {
                        "Set"
                    } else if (issue.reps.size == 1) {
                        "Rep ${issue.reps.first()}"
                    } else {
                        "Reps ${issue.reps.joinToString(", ")}"
                    }

                    val matchingSnippet = reviewState.snippets.getOrNull(idx)
                    val issueFeedback = reviewState.feedbackByIssueIndex[idx + 1]

                    // Locate the exact biomechanically relevant phase frame(s) for the Coach Telestrator card
                    val targetRepNum = issue.reps.firstOrNull() ?: 1
                    val visualExampleRepLabel = when {
                        issue.reps.isEmpty() -> "Example Rep"
                        issue.reps.size == 1 -> "Rep ${issue.reps.first()}"
                        else -> "Example: Rep $targetRepNum"
                    }
                    val targetRepEntity = reviewState.reps.firstOrNull { it.repIndex == targetRepNum }
                        ?: reviewState.reps.firstOrNull()
                    val repPhaseTs = remember(targetRepEntity?.phaseTimestampsJson) {
                        targetRepEntity?.phaseTimestampsJson?.let { rawTs ->
                            runCatching { json.decodeFromString(PhaseTimestamps.serializer(), rawTs) }.getOrNull()
                        }
                    }
                    val comparisonFrames: Pair<PoseFrame, PoseFrame>? = remember(
                        playbackFrames,
                        repPhaseTs,
                        issue.id,
                        nearSideForReview
                    ) {
                        if (playbackFrames.size < 2) {
                            null
                        } else if (repPhaseTs != null) {
                            val startTs = repPhaseTs.concentricStartMs.takeIf { it > 0L } ?: repPhaseTs.repStartMs
                            val startF = playbackFrames.minByOrNull { kotlin.math.abs(it.timestampMs - startTs) }
                                ?: playbackFrames.first()
                            val faultF = when (issue.id.trim().uppercase()) {
                                // Static setup faults: show actual setup posture on the floor/rack (never mid-pull!)
                                "DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "OP-4", "OP-6", "BP-2", "BP-6" -> startF

                                // Liftoff / launch faults: right as the bar breaks the floor/shoulders
                                "DL-6", "OP-5" -> {
                                    val liftOffTs = startTs + 120L
                                    playbackFrames.minByOrNull { kotlin.math.abs(it.timestampMs - liftOffTs) } ?: startF
                                }

                                // Two-step hip-shoot sequence: liftoff vs peak early hip rise
                                "DL-7", "SQ-2" -> {
                                    val firstPullFrames = playbackFrames.filter {
                                        it.timestampMs in (startTs + 50L)..repPhaseTs.midPointMs
                                    }
                                    firstPullFrames.minByOrNull { f ->
                                        com.example.formcoach.core.pose.Geometry.backAngle(f, nearSideForReview, thresholds)?.degrees ?: 90.0
                                    } ?: playbackFrames.minByOrNull {
                                        val span = (repPhaseTs.midPointMs - startTs).coerceAtLeast(180L)
                                        kotlin.math.abs(it.timestampMs - (startTs + (span * 40L) / 100L))
                                    } ?: playbackFrames.last()
                                }

                                // Bar horizontal drift during concentric pull/press/ascent
                                "DL-8", "SQ-3", "SQ-7", "OP-2", "BP-3" -> {
                                    val concEnd = (repPhaseTs.lockoutMs - 60L).coerceAtLeast(startTs + 80L)
                                    val concFrames = playbackFrames.filter { it.timestampMs in (startTs + 60L)..concEnd }
                                    val wrIdx = com.example.formcoach.core.pose.SideLandmarkIndices.wrist(nearSideForReview)
                                    val anIdx = com.example.formcoach.core.pose.SideLandmarkIndices.ankle(nearSideForReview)
                                    concFrames.maxByOrNull { f ->
                                        kotlin.math.abs(f.imageLandmark(wrIdx).x - f.imageLandmark(anIdx).x)
                                    } ?: playbackFrames.minByOrNull {
                                        kotlin.math.abs(it.timestampMs - repPhaseTs.midPointMs)
                                    } ?: playbackFrames.last()
                                }

                                // Bottom of squat / bench chest touch
                                "SQ-1", "SQ-4", "SQ-5", "SQ-8", "SQ-9", "BP-1", "BP-4", "BP-5", "BP-8", "BP-9" -> {
                                    val bTs = repPhaseTs.bottomMs ?: repPhaseTs.midPointMs
                                    playbackFrames.minByOrNull { kotlin.math.abs(it.timestampMs - bTs) } ?: playbackFrames.last()
                                }

                                // Top lockout
                                "DL-9", "DL-10", "SQ-6", "BP-7", "OP-1", "OP-3" -> {
                                    val topTs = if (repPhaseTs.eccentricStartMs > repPhaseTs.lockoutMs + 350L) {
                                        (repPhaseTs.lockoutMs + repPhaseTs.eccentricStartMs) / 2L
                                    } else {
                                        repPhaseTs.lockoutMs
                                    }
                                    playbackFrames.minByOrNull { kotlin.math.abs(it.timestampMs - topTs) } ?: playbackFrames.last()
                                }

                                // Deadlift descent: early knee bend as the bar approaches knee height on the way down
                                "DL-11" -> {
                                    val eccStart = repPhaseTs.eccentricStartMs.takeIf { it >= repPhaseTs.lockoutMs }
                                        ?: repPhaseTs.lockoutMs
                                    val eccSpan = (repPhaseTs.repEndMs - eccStart).coerceAtLeast(350L)
                                    val descentTs = eccStart + (eccSpan * 38L) / 100L
                                    playbackFrames.minByOrNull { kotlin.math.abs(it.timestampMs - descentTs) } ?: playbackFrames.last()
                                }

                                else -> {
                                    val midTs = (startTs + repPhaseTs.lockoutMs) / 2L
                                    playbackFrames.minByOrNull { kotlin.math.abs(it.timestampMs - midTs) } ?: playbackFrames.last()
                                }
                            }
                            startF to faultF
                        } else {
                            playbackFrames.first() to playbackFrames[playbackFrames.size / 2]
                        }
                    }

                    val hasPlayableMedia = setEnt?.videoUri != null || playbackFrames.isNotEmpty()
                    val triggerWatchIssueSlowMo: (() -> Unit)? = if (matchingSnippet != null || (hasPlayableMedia && repPhaseTs != null)) {
                        {
                            if (matchingSnippet != null) {
                                val rawSpan = matchingSnippet.endTsRawMs - matchingSnippet.startTsRawMs
                                if (rawSpan < 2_000L && repPhaseTs != null) {
                                    activeSnippetStartRawMs = (repPhaseTs.repStartMs - 300L).coerceAtLeast(0L)
                                    activeSnippetEndRawMs = repPhaseTs.repEndMs + 300L
                                } else {
                                    activeSnippetStartRawMs = matchingSnippet.startTsRawMs
                                    activeSnippetEndRawMs = matchingSnippet.endTsRawMs
                                }
                            } else if (repPhaseTs != null) {
                                activeSnippetStartRawMs = (repPhaseTs.repStartMs - 300L).coerceAtLeast(0L)
                                activeSnippetEndRawMs = repPhaseTs.repEndMs + 300L
                            }
                            selectedRepClipNumber = issue.reps.firstOrNull()
                            playingIssueSnippetMode = true
                            videoSelectionNonce += 1
                            currentFrameIdx = 0
                            playbackSpeed = 0.5f
                            loopEnabled = true
                            isPlaying = !isRobolectricTest
                            if (idx in overlaySpecs.indices) selectedOverlayIdx = idx
                            selectedTab = 2
                        }
                    } else {
                        null
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1F2937)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().testTag("issue_card_${idx + 1}")
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = humanTitle,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFFB300),
                                    fontSize = 17.sp,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Surface(
                                    color = Color(0xFF111827),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "$repNumbersLabel • $badgeText",
                                        color = badgeColor,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                            .testTag("issue_badge_${idx + 1}")
                                    )
                                }
                            }

                            val cleanWhatISee = FaultDisplayNames.sanitizeUserText(issue.whatISee)
                            val cleanCue = FaultDisplayNames.directionalCueFor(
                                faultId = issue.id,
                                measuredValue = null,
                                fallbackCue = issue.correctionCue
                            )
                            val cleanWhy = FaultDisplayNames.sanitizeUserText(issue.whyItMatters)
                            val cleanDrill = FaultDisplayNames.sanitizeUserText(issue.drill)

                            Text(cleanWhatISee, color = Color.White, fontSize = 14.sp, lineHeight = 20.sp)

                            // Annotated Coach Telestrator freeze-frame (or 2-step liftoff->pull sequence for DL-7/SQ-2)
                            if (comparisonFrames != null) {
                                val setTrimStartMs = reviewState.setEntity?.trimmedStartMs ?: 0L
                                val setScalePxPerCm = reviewState.setEntity?.scalePxPerCm ?: 3.5
                                IssueBeforeAndFaultComparisonCard(
                                    faultId = issue.id,
                                    repLabel = visualExampleRepLabel,
                                    startFrame = comparisonFrames.first,
                                    faultFrame = comparisonFrames.second,
                                    overlaySpec = overlaySpecs.getOrNull(idx),
                                    videoFile = reviewState.setEntity?.videoUri?.let(::File),
                                    videoStartOffsetRawMs = setTrimStartMs,
                                    nearSide = nearSideForReview,
                                    scalePxPerCm = setScalePxPerCm,
                                    thresholds = thresholds,
                                    onWatchSlowMo = triggerWatchIssueSlowMo
                                )
                            }

                            Surface(
                                color = Color(0xFF064E3B),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("Next-set cue", color = Color(0xFF69F0AE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    Text(
                                        text = "\"$cleanCue\"",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                }
                            }

                            Text("Why it matters: $cleanWhy", color = Color(0xFFD1D5DB), fontSize = 13.sp)
                            if (cleanDrill.isNotBlank()) {
                                Text("Helpful drill: $cleanDrill", color = Color(0xFF80CBC4), fontSize = 13.sp)
                            }

                            if (matchingSnippet != null && triggerWatchIssueSlowMo != null) {
                                val clipDurationLabel = String.format(
                                    Locale.US,
                                    "%.1fs",
                                    ((matchingSnippet.endTsRawMs - matchingSnippet.startTsRawMs).coerceAtLeast(1000L)) / 1000.0
                                )
                                Button(
                                    onClick = triggerWatchIssueSlowMo,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("btn_play_snippet_${idx + 1}")
                                ) {
                                    Text(
                                        text = "▶ Watch $repNumbersLabel Clip in Slow Motion (0.5× • $clipDurationLabel)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }

                            // Per-issue accuracy feedback (single-line horizontal buttons, never cramped)
                            val repId = reviewState.report?.id
                            if (repId != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Was this accurate?",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 12.sp
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = { onIssueFeedback(repId, idx + 1, issue.id, "up") },
                                            modifier = Modifier.testTag("btn_issue_up_${idx + 1}")
                                        ) {
                                            Text(
                                                text = if (issueFeedback == "up") "✓ Accurate" else "👍 Accurate",
                                                color = if (issueFeedback == "up") Color(0xFF00E676) else Color.White,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { onIssueFeedback(repId, idx + 1, issue.id, "down") },
                                            modifier = Modifier.testTag("btn_issue_down_${idx + 1}")
                                        ) {
                                            Text(
                                                text = if (issueFeedback == "down") "✓ Flagged" else "👎 Off",
                                                color = if (issueFeedback == "down") Color(0xFFFF5252) else Color.White,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (reviewState.report != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF18222C)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Focus for Next Set", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                            Text(
                                text = FaultDisplayNames.sanitizeUserText(reviewState.report.nextSetFocus),
                                color = Color.White,
                                fontSize = 15.sp
                            )
                            if (!reviewState.report.disagreementNotes.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Note: ${reviewState.report.disagreementNotes}",
                                    color = Color(0xFFFFB300),
                                    fontSize = 13.sp,
                                    modifier = Modifier.testTag("review_disagreement_note")
                                )
                            }
                            if (!reviewState.report.cameraFeedback.isNullOrBlank()) {
                                Text(
                                    text = "Camera tip: ${reviewState.report.cameraFeedback}",
                                    color = Color(0xFF80CBC4),
                                    fontSize = 12.sp
                                )
                            }
                            if (appSettings.developerModeEnabled) {
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "Model: %s (%s) • TTFS: %d ms • Total: %d ms • Tokens: %,d in / %,d out / %,d cached • Cost: $%.4f",
                                        reviewState.report.model,
                                        reviewState.report.mode,
                                        reviewState.report.timeToSummaryMs,
                                        reviewState.report.latencyMs,
                                        reviewState.report.promptTokenCount,
                                        reviewState.report.candidatesTokenCount,
                                        reviewState.report.cachedTokenCount,
                                        reviewState.report.actualCostUsd
                                    ),
                                    color = Color(0xFF9CA3AF),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 4.dp).testTag("txt_report_telemetry_footer")
                                )
                            }
                        }
                    }

                    if (appSettings.developerModeEnabled && !reviewState.report.schemaFailedRawOutput.isNullOrBlank()) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF311B1B)),
                            modifier = Modifier.fillMaxWidth().testTag("card_schema_failed_raw")
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Raw Model Output (Fallback)",
                                        color = Color(0xFFFF8A80),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    TextButton(
                                        onClick = { showRawSchemaOutput = !showRawSchemaOutput },
                                        modifier = Modifier.testTag("btn_toggle_raw_schema_output")
                                    ) {
                                        Text(if (showRawSchemaOutput) "Hide" else "Show")
                                    }
                                }
                                if (showRawSchemaOutput) {
                                    Text(
                                        text = reviewState.report.schemaFailedRawOutput,
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.testTag("txt_raw_schema_output")
                                    )
                                }
                            }
                        }
                    }

                    // Overall coaching feedback card — equal-width horizontal buttons so text NEVER wraps vertically!
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF161D26)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Was this coaching summary helpful?",
                                color = Color(0xFFCBD5E1),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        onFeedback(reviewState.report.id, "up")
                                        submittedReportThumbs = "up"
                                    },
                                    modifier = Modifier.weight(1f).testTag("btn_feedback_up")
                                ) {
                                    Text(
                                        text = if (submittedReportThumbs == "up") "✓ Helpful" else "👍 Helpful",
                                        color = if (submittedReportThumbs == "up") Color(0xFF00E676) else Color.White,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        onFeedback(reviewState.report.id, "down")
                                        submittedReportThumbs = "down"
                                    },
                                    modifier = Modifier.weight(1f).testTag("btn_feedback_down")
                                ) {
                                    Text(
                                        text = if (submittedReportThumbs == "down") "✓ Not Accurate" else "👎 Not Accurate",
                                        color = if (submittedReportThumbs == "down") Color(0xFFFF5252) else Color.White,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    // Personal Baseline Calibration (BASE-1..3)
                    if (countedReps.isNotEmpty()) {
                        val activeBl = reviewState.activeBaselineEntity
                        val setRefRepId = countedReps.firstOrNull { it.isReference }?.id
                        val isCurrentSetSavedBaseline = activeBl != null &&
                            activeBl.lift == reviewState.setEntity?.lift &&
                            activeBl.variant == reviewState.setEntity?.variant &&
                            (setRefRepId != null && activeBl.referenceRepId == setRefRepId)
                        OutlinedButton(
                            onClick = onSaveAsBaseline,
                            modifier = Modifier.fillMaxWidth().testTag("btn_save_personal_baseline")
                        ) {
                            Text(
                                text = if (isCurrentSetSavedBaseline) {
                                    "✓ Saved as Personal Baseline"
                                } else {
                                    "Save Set as Personal Baseline"
                                },
                                color = if (isCurrentSetSavedBaseline) Color(0xFF00E676) else Color(0xFF38BDF8),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    // Set Notes & Storage Management (clear plain-English labels, no "Keep Metrics" or "DEV-6" jargon)
                    val reviewFocus = LocalFocusManager.current
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = notesInput,
                            onValueChange = { notesInput = it },
                            label = { Text("Personal Set Notes (optional)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { reviewFocus.clearFocus() }),
                            modifier = Modifier.weight(1f).testTag("input_set_notes")
                        )
                        OutlinedButton(
                            onClick = {
                                reviewFocus.clearFocus()
                                onSaveNotes(notesInput)
                            },
                            modifier = Modifier.testTag("btn_save_set_notes")
                        ) {
                            Text("Save", maxLines = 1, softWrap = false)
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            onClick = onDeleteVideoKeepMetrics,
                            enabled = reviewState.setEntity?.videoUri != null,
                            modifier = Modifier.fillMaxWidth().testTag("btn_delete_video_keep_metrics")
                        ) {
                            Text(
                                text = if (reviewState.setEntity?.videoUri == null) {
                                    "Video Deleted • Coaching Summary Saved"
                                } else {
                                    "Delete Video from Phone"
                                },
                                color = if (reviewState.setEntity?.videoUri == null) Color.Gray else Color(0xFFFF8A80),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Text(
                            text = "Frees storage space on your phone while keeping your coaching summary and rep history.",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
                    }

                    if (appSettings.developerModeEnabled) {
                        OutlinedButton(
                            onClick = onExportFixture,
                            modifier = Modifier.fillMaxWidth().testTag("btn_export_fixture")
                        ) {
                            Text(
                                text = if (reviewState.exportedFixtureName != null) {
                                    "Exported Test Recording: ${reviewState.exportedFixtureName}"
                                } else {
                                    "Export Landmark Test Recording"
                                },
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            1 -> Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Rep-by-Rep Breakdown",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    OutlinedButton(
                        onClick = { showWhyDialog = true },
                        modifier = Modifier.testTag("btn_why_cue_log")
                    ) {
                        Text("Voice Cues (${reviewState.cueLogs.size})", maxLines = 1, softWrap = false)
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).testTag("reps_lazy_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(reviewState.reps) { rep ->
                        val durations = runCatching {
                            json.decodeFromString(KinematicRepDurationsSec.serializer(), rep.durationsJson)
                        }.getOrNull()
                        val faultIds = runCatching {
                            json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
                        }.getOrDefault(emptyList())
                        val humanFaultNames = faultIds.map { FaultDisplayNames.shortLabelForFaultId(it) }
                        val matchingCue = reviewState.cueLogs.firstOrNull { log ->
                            log.triggerValues.contains("rep=${rep.repIndex}") ||
                                (faultIds.isNotEmpty() && log.faultIdOrEvent in faultIds)
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                            modifier = Modifier.fillMaxWidth().testTag("rep_row_${rep.repIndex}")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (rep.counted) "Rep ${rep.repIndex}" else "Rep ${rep.repIndex} (Incomplete)",
                                        fontWeight = FontWeight.Bold,
                                        color = if (rep.counted) Color.White else Color(0xFFFF8A80),
                                        fontSize = 16.sp
                                    )
                                    if (rep.counted) {
                                        FilterChip(
                                            selected = rep.isReference,
                                            onClick = {
                                                reviewState.setEntity?.id?.let { sid ->
                                                    onPinReferenceRep(sid, rep.id)
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = if (rep.isReference) "★ Best Rep" else "Pin Best Rep",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            },
                                            modifier = Modifier.testTag("btn_pin_rep_${rep.repIndex}")
                                        )
                                    }
                                }
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "Vertical travel: %.0f cm • Upward speed: %.2f m/s • Horiz. drift: %.1f cm",
                                        rep.romCm,
                                        rep.meanVelocityMpS,
                                        rep.maxBarDeviationCm
                                    ),
                                    color = Color(0xFFB0BEC5),
                                    fontSize = 13.sp
                                )
                                if (durations != null) {
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "Lowering: %.1fs • Lifting: %.1fs",
                                            durations.eccentricSec,
                                            durations.concentricSec
                                        ),
                                        color = Color(0xFF80CBC4),
                                        fontSize = 12.sp
                                    )
                                }
                                Text(
                                    text = if (humanFaultNames.isEmpty()) {
                                        "✓ Clean rep"
                                    } else {
                                        "Form note: ${humanFaultNames.joinToString(", ")}"
                                    },
                                    color = if (humanFaultNames.isEmpty()) Color(0xFF00E676) else Color(0xFFFFB300),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (matchingCue != null && matchingCue.text.isNotBlank()) {
                                    Text(
                                        text = "Coach cue: \"${matchingCue.text}\"",
                                        color = Color(0xFF00E5FF),
                                        fontSize = 12.sp
                                    )
                                }
                                val repPts = runCatching {
                                    json.decodeFromString(PhaseTimestamps.serializer(), rep.phaseTimestampsJson)
                                }.getOrNull()
                                if (repPts != null) {
                                    OutlinedButton(
                                        onClick = {
                                            activeSnippetStartRawMs = (repPts.repStartMs - 300L).coerceAtLeast(0L)
                                            activeSnippetEndRawMs = repPts.repEndMs + 300L
                                            selectedRepClipNumber = rep.repIndex
                                            playingIssueSnippetMode = false
                                            videoSelectionNonce += 1
                                            currentFrameIdx = 0
                                            playbackSpeed = 1.0f
                                            loopEnabled = true
                                            isPlaying = !isRobolectricTest
                                            selectedTab = 2
                                        },
                                        modifier = Modifier.padding(top = 4.dp).testTag("btn_rep_tab_watch_${rep.repIndex}")
                                    ) {
                                        Text("▶ Watch Rep ${rep.repIndex}", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                    if (setVbtSummary != null && setVbtSummary.countedRepCount > 0) {
                        item(key = "vbt_summary_footer") {
                            SetReviewVbtSummaryAndTable(summary = setVbtSummary)
                        }
                    }
                }
            }

            2 -> Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val liftType = runCatching {
                    LiftType.valueOf(reviewState.setEntity?.lift ?: "DEADLIFT")
                }.getOrDefault(LiftType.DEADLIFT)
                val liftVariant = runCatching {
                    LiftVariant.valueOf(reviewState.setEntity?.variant ?: "")
                }.getOrDefault(SetProcessingRequest.defaultVariantFor(liftType))

                val curFrame = displayedPlaybackFrames.getOrNull(currentFrameIdx)
                val repPhaseList = remember(countedReps) {
                    countedReps.mapNotNull { r ->
                        runCatching {
                            r to json.decodeFromString(PhaseTimestamps.serializer(), r.phaseTimestampsJson)
                        }.getOrNull()
                    }
                }
                val currentSegRepForFrame: SegmentedRep? = remember(curFrame, repPhaseList, displayedPlaybackFrames) {
                    val ts = curFrame?.timestampMs ?: return@remember null
                    val match = repPhaseList.firstOrNull { (_, pts) ->
                        ts in (pts.repStartMs - 150L)..(pts.repEndMs + 150L)
                    } ?: repPhaseList.minByOrNull { (_, pts) ->
                        kotlin.math.abs(((pts.repStartMs + pts.repEndMs) / 2L) - ts)
                    }
                    match?.let { (r, pts) ->
                        val framesInRep = displayedPlaybackFrames.filter { it.timestampMs in pts.repStartMs..pts.repEndMs }
                            .ifEmpty { listOfNotNull(curFrame) }
                        SegmentedRep(
                            repNumber = r.repIndex,
                            counted = r.counted,
                            isFailedRep = !r.counted,
                            phaseTimestamps = pts,
                            eccentricDurationSec = ((pts.bottomMs ?: pts.repEndMs) - pts.eccentricStartMs).coerceAtLeast(100L) / 1000.0,
                            concentricDurationSec = (pts.lockoutMs - pts.concentricStartMs).coerceAtLeast(100L) / 1000.0,
                            bottomDwellSec = pts.bottomMs?.let { (pts.concentricStartMs - it).coerceAtLeast(0L) / 1000.0 } ?: 0.0,
                            romCm = r.romCm,
                            peakConcentricVelocityMpS = r.peakVelocityMpS,
                            meanConcentricVelocityMpS = r.meanVelocityMpS,
                            frames = framesInRep,
                            setupFrames = framesInRep.take(3)
                        )
                    }
                }
                val liveGhostSpec = remember(
                    curFrame,
                    currentSegRepForFrame,
                    reviewState.referenceGhostSequence,
                    nearSideForReview,
                    thresholds
                ) {
                    val seq = reviewState.referenceGhostSequence
                    if (curFrame != null && seq != null) {
                        ReferenceRepGhostCalculator.computeGhost(
                            currentFrame = curFrame,
                            currentRep = currentSegRepForFrame,
                            referenceSequence = seq,
                            nearSide = nearSideForReview,
                            thresholds = thresholds
                        )
                    } else {
                        null
                    }
                }
                val faultFrameIndices: List<Pair<Int, String>> = remember(
                    displayedPlaybackFrames,
                    repPhaseList,
                    issues
                ) {
                    if (displayedPlaybackFrames.isEmpty()) {
                        emptyList()
                    } else {
                        buildList {
                            for ((repEnt, pts) in repPhaseList) {
                                val fIds = runCatching {
                                    json.decodeFromString(ListSerializer(String.serializer()), repEnt.faultsSummaryJson)
                                }.getOrDefault(emptyList())
                                for (fid in fIds) {
                                    val anchorTs = when (fid.uppercase()) {
                                        "DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "BP-2", "BP-6", "OP-4", "OP-6" -> pts.repStartMs
                                        "SQ-1", "SQ-4", "SQ-5", "SQ-7", "SQ-8", "SQ-9", "SQ-11", "SQ-12", "BP-1", "BP-4" -> pts.bottomMs ?: pts.midPointMs
                                        "DL-9", "DL-10", "SQ-6", "BP-7", "OP-1", "OP-3" -> pts.lockoutMs
                                        else -> (pts.concentricStartMs + pts.lockoutMs) / 2L
                                    }
                                    val nearestIdx = displayedPlaybackFrames.indices.minByOrNull { i ->
                                        kotlin.math.abs(displayedPlaybackFrames[i].timestampMs - anchorTs)
                                    }
                                    if (nearestIdx != null && kotlin.math.abs(displayedPlaybackFrames[nearestIdx].timestampMs - anchorTs) <= 1_500L) {
                                        add(nearestIdx to fid)
                                    }
                                }
                            }
                            if (isEmpty() && issues.isNotEmpty()) {
                                for (iss in issues) {
                                    for (rNum in iss.reps) {
                                        val pts = repPhaseList.firstOrNull { it.first.repIndex == rNum }?.second ?: continue
                                        val anchorTs = pts.bottomMs ?: pts.midPointMs
                                        val nearestIdx = displayedPlaybackFrames.indices.minByOrNull { i ->
                                            kotlin.math.abs(displayedPlaybackFrames[i].timestampMs - anchorTs)
                                        }
                                        if (nearestIdx != null) add(nearestIdx to iss.id)
                                    }
                                }
                            }
                        }
                    }
                }
                val activeSpec = overlaySpecs.getOrNull(selectedOverlayIdx)
                val fullSetVideoFile = reviewState.setEntity?.videoUri?.let(::File)
                val hasFullSetVideo = fullSetVideoFile != null && fullSetVideoFile.exists() && fullSetVideoFile.length() > 1024L
                val matchingIssueSnippet = if (playingIssueSnippetMode && !hasFullSetVideo && activeSnippetStartRawMs != null) {
                    reviewState.snippets.getOrNull(selectedOverlayIdx)
                } else {
                    null
                }
                val preCutSnippetFile = matchingIssueSnippet?.fileUri?.let(::File)?.takeIf { it.exists() && it.length() > 1024L }
                val activeSnippetFile = preCutSnippetFile ?: fullSetVideoFile
                val baseTrimStartRawMs = (reviewState.setEntity?.trimmedStartMs ?: 0L).let { start ->
                    val end = reviewState.setEntity?.trimmedEndMs ?: 0L
                    if (end >= start) start else 0L
                }
                val snippetOffsetRawMs = if (preCutSnippetFile != null) {
                    matchingIssueSnippet.startTsRawMs
                } else {
                    baseTrimStartRawMs
                }
                val clipStartOffsetInSetVideoMs = if (preCutSnippetFile == null && activeSnippetStartRawMs != null) {
                    (activeSnippetStartRawMs!! - baseTrimStartRawMs).coerceAtLeast(0L)
                } else {
                    null
                }
                val clipEndOffsetInSetVideoMs = if (preCutSnippetFile == null && activeSnippetEndRawMs != null) {
                    val startOff = clipStartOffsetInSetVideoMs ?: 0L
                    (activeSnippetEndRawMs!! - baseTrimStartRawMs).coerceAtLeast(startOff + 600L)
                } else {
                    null
                }
                val refFrame = remember(displayedPlaybackFrames, activeSpec) {
                    if (displayedPlaybackFrames.isEmpty()) null else {
                        val frac = activeSpec?.visualHighlight?.referencePhaseFraction ?: 0.25
                        displayedPlaybackFrames[(frac.coerceIn(0.0, 1.0) * displayedPlaybackFrames.lastIndex).roundToInt()]
                    }
                }

                // Direct Rep Selector Chips right above the Video Player (`Full Set | Rep 1 | Rep 2 ...`)
                if (countedReps.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = activeSnippetStartRawMs == null,
                            onClick = {
                                activeSnippetStartRawMs = null
                                activeSnippetEndRawMs = null
                                selectedRepClipNumber = null
                                playingIssueSnippetMode = false
                                videoSelectionNonce += 1
                                currentFrameIdx = 0
                                isPlaying = !isRobolectricTest
                            },
                            label = { Text("Full Set", fontSize = 12.sp) },
                            modifier = Modifier.testTag("chip_video_rep_all")
                        )
                        for (rep in countedReps) {
                            val pts = runCatching {
                                json.decodeFromString(PhaseTimestamps.serializer(), rep.phaseTimestampsJson)
                            }.getOrNull()
                            FilterChip(
                                selected = selectedRepClipNumber == rep.repIndex && !playingIssueSnippetMode,
                                onClick = {
                                    if (pts != null) {
                                        activeSnippetStartRawMs = (pts.repStartMs - 300L).coerceAtLeast(0L)
                                        activeSnippetEndRawMs = pts.repEndMs + 300L
                                    } else {
                                        activeSnippetStartRawMs = null
                                        activeSnippetEndRawMs = null
                                    }
                                    selectedRepClipNumber = rep.repIndex
                                    playingIssueSnippetMode = false
                                    videoSelectionNonce += 1
                                    currentFrameIdx = 0
                                    loopEnabled = true
                                    isPlaying = !isRobolectricTest
                                },
                                label = { Text("Rep ${rep.repIndex}", fontSize = 12.sp) },
                                modifier = Modifier.testTag("chip_video_rep_${rep.repIndex}")
                            )
                        }
                    }
                }

                SnippetVideoPlayer(
                    videoFile = activeSnippetFile,
                    currentFrame = curFrame,
                    recentFramesForTrail = displayedPlaybackFrames.take((currentFrameIdx + 1).coerceAtLeast(1)),
                    referenceFrame = refFrame,
                    liftType = liftType,
                    nearSide = nearSideForReview,
                    scalePxPerCm = reviewState.setEntity?.scalePxPerCm ?: 3.5,
                    countedRepCount = countedReps.size,
                    currentPhase = RepPhase.CONCENTRIC,
                    activeOverlaySpec = activeSpec,
                    availableOverlaySpecs = overlaySpecs,
                    selectedOverlayIndex = selectedOverlayIdx,
                    onSelectOverlayIndex = { idx ->
                        selectedOverlayIdx = idx
                        val snip = reviewState.snippets.getOrNull(idx)
                        if (snip != null) {
                            activeSnippetStartRawMs = snip.startTsRawMs
                            activeSnippetEndRawMs = snip.endTsRawMs
                            playingIssueSnippetMode = true
                            videoSelectionNonce += 1
                            currentFrameIdx = 0
                        }
                    },
                    isPlaying = isPlaying,
                    loopEnabled = loopEnabled,
                    playbackSpeed = playbackSpeed,
                    debugOverlayEnabled = appSettings.debugOverlayEnabled,
                    thresholds = thresholds,
                    snippetStartRawMs = snippetOffsetRawMs,
                    clipStartOffsetMs = clipStartOffsetInSetVideoMs,
                    clipEndOffsetMs = clipEndOffsetInSetVideoMs,
                    selectionNonce = videoSelectionNonce,
                    externalSeekOffsetMs = externalSeekOffsetMs,
                    externalSeekNonce = externalSeekNonce,
                    showFormGuideInitially = playingIssueSnippetMode,
                    liftVariant = liftVariant,
                    squatDepthMode = appSettings.squatDepthMode,
                    referenceGhostSpec = liveGhostSpec,
                    hasReferenceGhostAvailable = reviewState.referenceGhostSequence != null,
                    onTogglePlayPause = { isPlaying = !isPlaying },
                    videoHeight = 360.dp,
                    onPlaybackPositionRawMs = { rawMs ->
                        if (displayedPlaybackFrames.isNotEmpty()) {
                            val bestIdx = displayedPlaybackFrames.indices.minByOrNull { i ->
                                kotlin.math.abs(displayedPlaybackFrames[i].timestampMs - rawMs)
                            }
                            if (bestIdx != null) {
                                currentFrameIdx = bestIdx
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                PlaybackOverlayControls(
                    currentFrameIndex = currentFrameIdx,
                    totalFrames = displayedPlaybackFrames.size.coerceAtLeast(1),
                    currentFrame = curFrame,
                    nearSide = nearSideForReview,
                    playbackSpeed = playbackSpeed,
                    faultFrameIndices = faultFrameIndices,
                    thresholds = thresholds,
                    isPlaying = isPlaying,
                    loopEnabled = loopEnabled,
                    onTogglePlay = { isPlaying = !isPlaying },
                    onToggleLoop = { loopEnabled = !loopEnabled },
                    onScrubToFrame = { targetIdx ->
                        isPlaying = false
                        currentFrameIdx = targetIdx
                        val targetFrame = displayedPlaybackFrames.getOrNull(targetIdx)
                        if (targetFrame != null) {
                            externalSeekOffsetMs = (targetFrame.timestampMs - snippetOffsetRawMs).coerceAtLeast(0L)
                            externalSeekNonce += 1
                        }
                    },
                    onStepFrame = { delta ->
                        isPlaying = false
                        if (displayedPlaybackFrames.isNotEmpty()) {
                            val nextIdx = (currentFrameIdx + delta).coerceIn(0, displayedPlaybackFrames.lastIndex)
                            currentFrameIdx = nextIdx
                            val targetFrame = displayedPlaybackFrames.getOrNull(nextIdx)
                            if (targetFrame != null) {
                                externalSeekOffsetMs = (targetFrame.timestampMs - snippetOffsetRawMs).coerceAtLeast(0L)
                                externalSeekNonce += 1
                            }
                        }
                    },
                    onSelectSpeed = { playbackSpeed = it }
                )
            }

            3 -> BarPathComparisonTab(
                reps = reviewState.reps,
                referenceStillJpeg = reviewState.processedBundle?.phaseStills?.firstOrNull()?.jpegBytes,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onBackToHome,
                modifier = Modifier.weight(1f).testTag("btn_review_done_home")
            ) {
                Text("Record Another Set", maxLines = 1, softWrap = false)
            }
            Button(
                onClick = onGoToHistory,
                modifier = Modifier.weight(1f).testTag("btn_review_go_history")
            ) {
                Text("All History", maxLines = 1, softWrap = false)
            }
        }
    }

    if (showWhyDialog) {
        AlertDialog(
            onDismissRequest = { showWhyDialog = false },
            title = { Text("Voice Cues During This Set") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (reviewState.cueLogs.isEmpty()) {
                        Text("No live voice cues were spoken during this set.")
                    } else {
                        for (log in reviewState.cueLogs) {
                            val label = FaultDisplayNames.shortLabelForFaultId(log.faultIdOrEvent)
                            val statusLabel = if (log.delivered) "Spoken aloud" else "Muted during set"
                            val lineText = if (appSettings.developerModeEnabled) {
                                "[${log.timestampMs}ms] $label: \"${log.text}\" ($statusLabel • ${log.triggerValues})"
                            } else {
                                "• $label: \"${log.text}\" ($statusLabel)"
                            }
                            Text(
                                text = lineText,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showWhyDialog = false },
                    modifier = Modifier.testTag("btn_close_why_dialog")
                ) {
                    Text("Close")
                }
            }
        )
    }
}

/**
 * Section 11.2 #7: Clean History Screen with human-readable Lift & Status filters.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    sets: List<SetEntity>,
    trendSetInputs: List<TrendSetInput> = emptyList(),
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    repCountsBySetId: Map<Long, Int> = emptyMap(),
    summariesBySetId: Map<Long, String> = emptyMap(),
    onSelectSet: (Long) -> Unit,
    onWatchSetVideo: (Long) -> Unit = onSelectSet,
    onDeleteSet: (Long) -> Unit = {}
) {
    var selectedViewMode by rememberSaveable { mutableStateOf("SETS") }
    var selectedLiftFilter by rememberSaveable { mutableStateOf("ALL") }
    var selectedDateRangeName by rememberSaveable { mutableStateOf(TrendDateRange.ALL_TIME.name) }
    var minLoadText by rememberSaveable { mutableStateOf("") }
    var maxLoadText by rememberSaveable { mutableStateOf("") }
    var filterUnitsName by rememberSaveable { mutableStateOf(LoadUnits.KG.name) }

    val selectedDateRange = runCatching { TrendDateRange.valueOf(selectedDateRangeName) }
        .getOrDefault(TrendDateRange.ALL_TIME)
    val filterUnits = runCatching { LoadUnits.valueOf(filterUnitsName) }.getOrDefault(LoadUnits.KG)
    val selectedLiftEnum = if (selectedLiftFilter == "ALL") null else runCatching { LiftType.valueOf(selectedLiftFilter) }.getOrNull()
    val minLoadVal = minLoadText.trim().toDoubleOrNull()
    val maxLoadVal = maxLoadText.trim().toDoubleOrNull()
    val nowAnchorMs = remember(sets) {
        maxOf(System.currentTimeMillis(), sets.maxOfOrNull { it.createdAt } ?: 0L)
    }

    val trendReport = remember(
        trendSetInputs,
        selectedLiftEnum,
        selectedDateRange,
        minLoadVal,
        maxLoadVal,
        filterUnits,
        thresholds,
        nowAnchorMs
    ) {
        LongitudinalTrendsCalculator.buildReport(
            sets = trendSetInputs,
            nowMs = nowAnchorMs,
            liftFilter = selectedLiftEnum,
            dateRange = selectedDateRange,
            minLoadFilter = minLoadVal,
            maxLoadFilter = maxLoadVal,
            filterUnits = filterUnits,
            thresholds = thresholds
        )
    }

    val filteredSets = remember(sets, selectedLiftFilter, selectedDateRange, minLoadVal, maxLoadVal, filterUnits, nowAnchorMs) {
        val cutoffMs = selectedDateRange.maxAgeDays?.let { nowAnchorMs - it * 86_400_000L }
        sets.filter { s ->
            val liftOk = selectedLiftFilter == "ALL" || s.lift.equals(selectedLiftFilter, ignoreCase = true)
            val dateOk = cutoffMs == null || s.createdAt >= cutoffMs
            val loadOk = if (minLoadVal == null && maxLoadVal == null) {
                true
            } else {
                val raw = s.load
                if (raw == null || raw <= 0.0) {
                    false
                } else {
                    val srcUnits = if (s.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
                    val norm = LongitudinalTrendsCalculator.normalizeLoadToUnit(raw, srcUnits, filterUnits)
                    (minLoadVal == null || norm >= minLoadVal - 0.25) &&
                        (maxLoadVal == null || norm <= maxLoadVal + 0.25)
                }
            }
            liftOk && dateOk && loadOk
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
            .testTag("screen_history"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Workout History",
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White,
            modifier = Modifier.semantics { heading() }
        )

        HistoryFilterAndModeHeader(
            selectedViewMode = selectedViewMode,
            onSelectViewMode = { selectedViewMode = it },
            selectedLiftFilter = selectedLiftFilter,
            onSelectLiftFilter = { selectedLiftFilter = it },
            selectedDateRange = selectedDateRange,
            onSelectDateRange = { selectedDateRangeName = it.name },
            minLoadText = minLoadText,
            onMinLoadTextChange = { minLoadText = it },
            maxLoadText = maxLoadText,
            onMaxLoadTextChange = { maxLoadText = it },
            filterUnits = filterUnits,
            onToggleFilterUnits = {
                filterUnitsName = if (filterUnits == LoadUnits.KG) LoadUnits.LB.name else LoadUnits.KG.name
            }
        )

        if (selectedViewMode == "TRENDS") {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .testTag("history_trends_scroll")
            ) {
                LongitudinalTrendsHybridSection(
                    report = trendReport,
                    totalMatchingSetsCount = filteredSets.size,
                    onOpenSetReview = onSelectSet
                )
            }
        } else if (filteredSets.isEmpty()) {
            Text("No recorded sets yet. Tap Record below to film your first set.", color = Color(0xFFB0BEC5))
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredSets, key = { it.id }) { set ->
                    val liftLabel = runCatching { LiftType.valueOf(set.lift).displayName }.getOrDefault(set.lift)
                    val variantLabel = runCatching { LiftVariant.valueOf(set.variant).displayName }.getOrDefault("")
                    val trimmedSpan = set.trimmedEndMs - set.trimmedStartMs
                    val durationSec = ((if (trimmedSpan > 500L) trimmedSpan else set.videoDurationMs.coerceAtLeast(1000L))) / 1000L
                    val repCount = repCountsBySetId[set.id] ?: 0
                    val repLabel = "$repCount ${if (repCount == 1) "rep" else "reps"}"
                    val timestampLabel = formatWorkoutTimestamp(set.createdAt)
                    val summaryPreview = summariesBySetId[set.id]?.let(FaultDisplayNames::sanitizeUserText)
                    val videoFile = set.videoUri?.let(::File)
                    val statusDisplay = when {
                        set.status == "queued" -> "Waiting for Wi-Fi (AI Queued)"
                        repCount == 0 -> "0 Reps Detected (No AI Run)"
                        set.status == "analyzed" -> "AI Video + Pose"
                        else -> "On-Device Pose Only"
                    }
                    val statusBadgeColor = when {
                        set.status == "queued" || repCount == 0 -> Color(0xFFFFB300)
                        set.status == "analyzed" -> Color(0xFF00E676)
                        else -> Color(0xFF38BDF8)
                    }
                    val loadInfo = set.load?.let { ld ->
                        String.format(Locale.US, " • %.0f %s", ld, set.units)
                    } ?: ""
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSet(set.id) }
                            .testTag("history_set_item_${set.id}")
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (variantLabel.isNotBlank()) "$liftLabel • $variantLabel" else liftLabel,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Surface(
                                    color = statusBadgeColor.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = statusDisplay,
                                        color = statusBadgeColor,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            if (timestampLabel.isNotBlank()) {
                                Text(
                                    text = timestampLabel,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.testTag("history_timestamp_${set.id}")
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (videoFile != null) {
                                    VideoFrameThumbnail(
                                        videoFile = videoFile,
                                        sampleAtMs = 1000L,
                                        modifier = Modifier
                                            .size(width = 68.dp, height = 50.dp)
                                            .clickable { onWatchSetVideo(set.id) }
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = "$repLabel$loadInfo • ${durationSec}s set",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        modifier = Modifier.testTag("history_reps_${set.id}")
                                    )
                                    if (!summaryPreview.isNullOrBlank()) {
                                        Text(
                                            text = summaryPreview,
                                            color = Color(0xFFB0BEC5),
                                            fontSize = 12.sp,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }

                            if (set.notes.isNotBlank()) {
                                Text(
                                    text = "Note: ${set.notes}",
                                    color = Color(0xFF80CBC4),
                                    fontSize = 12.sp
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = { onWatchSetVideo(set.id) },
                                    modifier = Modifier.testTag("btn_history_watch_video_${set.id}")
                                ) {
                                    Text("▶ Watch Video", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                }
                                TextButton(
                                    onClick = { onDeleteSet(set.id) },
                                    modifier = Modifier.testTag("btn_history_delete_${set.id}")
                                ) {
                                    Text("Delete", color = Color(0xFFFF5252), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * DEV-2 & DEV-4: In-app Landmark Replayer Screen.
 */
@Composable
fun ReplayerScreen(
    replayResult: ReplaySessionResult?,
    savedLandmarkFiles: List<File>,
    thresholds: ThresholdConfig,
    onRunPreset: (SyntheticSetSpec, ReplaySpeedMode) -> Unit,
    onRunSavedFile: (File, ReplaySpeedMode) -> Unit,
    onOpenThresholdEditor: () -> Unit
) {
    val presets = remember { LandmarkReplayer.builtInPresets() }
    var speedMode by rememberSaveable { mutableStateOf(ReplaySpeedMode.AS_FAST_AS_POSSIBLE) }
    var scrubIdx by remember(replayResult?.replayedFrames?.size) {
        mutableIntStateOf(((replayResult?.replayedFrames?.size ?: 0) / 2).coerceAtLeast(0))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("screen_replayer"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Landmark Replayer (DEV-2)",
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            OutlinedButton(
                onClick = onOpenThresholdEditor,
                modifier = Modifier.testTag("btn_replayer_thresholds")
            ) {
                Text("Edit Thresholds (DEV-4)")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = speedMode == ReplaySpeedMode.AS_FAST_AS_POSSIBLE,
                onClick = { speedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE },
                label = { Text("Fast (Max Speed)") },
                modifier = Modifier.testTag("chip_replay_fast")
            )
            FilterChip(
                selected = speedMode == ReplaySpeedMode.REALTIME_1X,
                onClick = { speedMode = ReplaySpeedMode.REALTIME_1X },
                label = { Text("Realtime (1x)") },
                modifier = Modifier.testTag("chip_replay_1x")
            )
        }

        Text(
            text = "Synthetic Presets (DEV-9):",
            color = Color(0xFFB0BEC5),
            fontSize = 14.sp
        )

        for ((idx, pair) in presets.withIndex()) {
            val (label, spec) = pair
            Button(
                onClick = { onRunPreset(spec, speedMode) },
                modifier = Modifier.fillMaxWidth().testTag("btn_replay_preset_$idx")
            ) {
                Text("Replay: $label")
            }
        }

        if (savedLandmarkFiles.isNotEmpty()) {
            Text(
                text = "Saved Landmark Recordings (DEV-1):",
                color = Color(0xFF00E5FF),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            for ((idx, file) in savedLandmarkFiles.take(5).withIndex()) {
                OutlinedButton(
                    onClick = { onRunSavedFile(file, speedMode) },
                    modifier = Modifier.fillMaxWidth().testTag("btn_replay_saved_$idx")
                ) {
                    Text("Saved: ${file.name}")
                }
            }
        }

        if (replayResult != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                modifier = Modifier.fillMaxWidth().testTag("replayer_result_card")
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Replay Result: ${replayResult.liftType.displayName} (${replayResult.sourceName})",
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF00E676),
                        fontSize = 18.sp
                    )
                    Text(
                        text = "Frames Replayed: ${replayResult.totalFramesReplayed} | Counted Reps: ${replayResult.localizedSet.stateMachineSnapshot.repCount}",
                        color = Color.White
                    )
                    val faultsList = replayResult.ruleEvaluation.repEvaluations.flatMap { r ->
                        r.faults.map { "Rep ${r.repNumber}: ${it.faultId} (val=${String.format(Locale.US, "%.2f", it.measuredValue)}, thr=${it.thresholdUsed})" }
                    }
                    Text(
                        text = "Detected Faults: ${if (faultsList.isEmpty()) "None (Clean Set)" else faultsList.joinToString("; ")}",
                        color = Color(0xFFFFB300),
                        modifier = Modifier.testTag("replayer_detected_faults")
                    )
                    Text(
                        text = "Cues Emitted: ${replayResult.cueLogs.joinToString(" | ") { "${it.faultIdOrEvent}: ${it.text}" }}",
                        color = Color(0xFF00E5FF)
                    )
                    Text(
                        text = "Active DL-7 Threshold: ${thresholds.dl7MaxHipShoulderRiseRatio}",
                        color = Color(0xFFB0BEC5),
                        fontSize = 12.sp
                    )

                    if (replayResult.replayedFrames.isNotEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth().height(220.dp)) {
                            SkeletonOverlay(
                                frame = replayResult.replayedFrames.getOrNull(scrubIdx),
                                recentFramesForTrail = replayResult.replayedFrames.take((scrubIdx + 1).coerceAtLeast(1)),
                                liftType = replayResult.liftType,
                                nearSide = replayResult.localizedSet.nearSide,
                                scalePxPerCm = replayResult.localizedSet.scalePxPerCm,
                                repCount = replayResult.localizedSet.stateMachineSnapshot.repCount,
                                currentPhase = RepPhase.CONCENTRIC,
                                lastCueText = replayResult.cueLogs.lastOrNull()?.text,
                                lowConfidence = false,
                                isRecording = false,
                                thresholds = thresholds
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * DEV-10: In-App Self-Test Screen.
 */
@Composable
fun SelfTestScreen(
    report: DeviceSelfTestReport?,
    onRunSelfTest: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("screen_self_test"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Device & Pipeline Self-Test (DEV-10)",
            fontSize = 24.sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White
        )

        Button(
            onClick = onRunSelfTest,
            modifier = Modifier.fillMaxWidth().height(52.dp).testTag("btn_run_self_test")
        ) {
            Text("Run Full 8-Point Self-Test", fontWeight = FontWeight.Bold)
        }

        if (report != null) {
            Text(
                text = "Device: ${report.deviceModel} (SDK ${report.androidSdkInt}) • Thermal: ${report.thermalStatus} • All Passed: ${report.allPassed}",
                color = if (report.allPassed) Color(0xFF00E676) else Color(0xFFFFB300),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("self_test_summary")
            )
            for (item in report.items) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${if (item.passed) "PASS" else "FAIL"} — ${item.title}",
                            color = if (item.passed) Color(0xFF00E676) else Color(0xFFFF5252),
                            fontWeight = FontWeight.Bold
                        )
                        Text(item.measuredDetail, color = Color(0xFFB0BEC5), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/**
 * Section 11.2 #8: Settings Screen (API Key SEC-1, Model IDs, FPS, Media Resolution, Thinking Level,
 * Agentic Video Mode GEM-15, Upload Policy PRIV-1, Usage Dashboard + Ledger GEM-8,
 * Developer Tools DEV-2..8/10/11, About/Disclaimer SAFE-1, Delete All Data).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    appSettings: ModelAndAppSettings,
    usageSummary: UsageSummary,
    hasApiKey: Boolean,
    requireHardwarePermissions: Boolean = false,
    exportedDiagnosticsFile: File?,
    onSaveApiKey: (String) -> Unit,
    onUpdateSettings: ((ModelAndAppSettings) -> ModelAndAppSettings) -> Unit,
    onOpenThresholdEditor: () -> Unit,
    onOpenUsageScreen: () -> Unit = {},
    onOpenRequestInspector: () -> Unit = {},
    onImportStarterFixture: (StarterFixtures.StarterFixturePreset) -> Unit = {},
    onOpenSelfTest: () -> Unit,
    onOpenReplayer: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onDeleteAllData: () -> Unit
) {
    val settingsFocus = LocalFocusManager.current
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var debriefModelInput by remember(appSettings.debriefModelId) { mutableStateOf(appSettings.debriefModelId) }
    var flashModelInput by remember(appSettings.flashModelId) { mutableStateOf(appSettings.flashModelId) }
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("screen_settings"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Settings",
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White
        )

        // 1. AI Video Coaching (Optional Gemini API Key + Network Preference)
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631))) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "AI Video Coaching • ${if (hasApiKey) "Connected" else "On-device mode"}",
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF00E676),
                    modifier = Modifier.testTag("settings_api_key_status")
                )
                Text(
                    text = "Add a Gemini API key to get AI video coaching summaries after each set, or leave blank to use offline pose coaching.",
                    color = Color(0xFFB0BEC5),
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("Gemini API Key (Optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { settingsFocus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().testTag("input_settings_api_key")
                )
                Button(
                    onClick = {
                        settingsFocus.clearFocus()
                        onSaveApiKey(apiKeyInput)
                        apiKeyInput = ""
                    },
                    modifier = Modifier.testTag("btn_save_api_key")
                ) {
                    Text("Save Key")
                }

                if (hasApiKey || appSettings.developerModeEnabled) {
                    HorizontalDivider(color = Color(0xFF334155))
                    Text(
                        text = "When to Upload Videos for AI Review",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Live voice coaching and rep counting always run on your phone without internet. Choose which network may upload finished set clips to Gemini:",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (pol in UploadPolicy.entries) {
                            FilterChip(
                                selected = appSettings.uploadPolicy == pol,
                                onClick = { onUpdateSettings { it.copy(uploadPolicy = pol) } },
                                label = { Text(pol.label) },
                                modifier = Modifier.testTag("chip_upload_${pol.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        }

        // 2. Live Voice & Camera Preferences (simple consumer toggles, zero PRD codes)
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631))) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Voice & Camera", fontWeight = FontWeight.Bold, color = Color.White)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Count Reps Aloud", color = Color.White, modifier = Modifier.weight(1f))
                    Switch(
                        checked = appSettings.countRepsAloud,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(countRepsAloud = enabled) } },
                        modifier = Modifier.testTag("switch_count_reps_aloud")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Encouragement Cues (\"Good.\" / \"Better.\")", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = appSettings.positiveReinforcementEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(positiveReinforcementEnabled = enabled) } },
                        modifier = Modifier.testTag("switch_positive_reinforcement")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Battery Saver: Dim Screen While Recording", color = Color.White, fontSize = 14.sp)
                        Text(
                            text = "Lowers screen brightness during active sets to save battery and keep your phone cool",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appSettings.dimPreviewDuringSet,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(dimPreviewDuringSet = enabled) } },
                        modifier = Modifier.testTag("switch_dim_preview")
                    )
                }

                val micPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) {
                        onUpdateSettings { it.copy(voiceCommandsEnabled = true) }
                    }
                }
                val settingsContext = LocalContext.current
                val toggleVoiceCommands: (Boolean) -> Unit = { enabled ->
                    if (enabled && requireHardwarePermissions &&
                        ContextCompat.checkSelfPermission(settingsContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    ) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        onUpdateSettings { it.copy(voiceCommandsEnabled = enabled) }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { toggleVoiceCommands(!appSettings.voiceCommandsEnabled) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Hands-Free Voice Commands", color = Color.White, fontSize = 14.sp)
                        Text(
                            text = "Say \"Coach, start\", \"Coach, end set\", \"Coach, replay last rep\", or \"Coach, what happened\" during framing, rest, or review",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appSettings.voiceCommandsEnabled,
                        onCheckedChange = toggleVoiceCommands,
                        modifier = Modifier.testTag("switch_voice_commands")
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateSettings { it.copy(postRepEnrichmentEnabled = !appSettings.postRepEnrichmentEnabled) }
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Between-Rep AI Cue Enrichment", color = Color.White, fontSize = 14.sp)
                        Text(
                            text = "Optional Flash check on long-rest sets; speaks within 4 s if no live cue fired, auto-off on touch-and-go sets",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appSettings.postRepEnrichmentEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(postRepEnrichmentEnabled = enabled) } },
                        modifier = Modifier.testTag("switch_post_rep_enrichment")
                    )
                }

                HorizontalDivider(color = Color(0xFF334155))
                Text("Auto-Delete Full Set Videos (Keep Metrics & Snippets)", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (days in listOf(7, 14, 30, 0)) {
                        val label = if (days == 0) "Keep Forever" else "${days}d"
                        FilterChip(
                            selected = appSettings.rawVideoRetentionDays == days,
                            onClick = { onUpdateSettings { it.copy(rawVideoRetentionDays = days) } },
                            label = { Text(label) },
                            modifier = Modifier.testTag("chip_retention_days_$days")
                        )
                    }
                }

                HorizontalDivider(color = Color(0xFF334155))
                Text("Squat Depth Standard", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (depthMode in SquatDepthMode.entries) {
                        val label = if (depthMode == SquatDepthMode.COMPETITION) {
                            "Competition (Below Parallel)"
                        } else {
                            "Parallel"
                        }
                        FilterChip(
                            selected = appSettings.squatDepthMode == depthMode,
                            onClick = { onUpdateSettings { it.copy(squatDepthMode = depthMode) } },
                            label = { Text(label) },
                            modifier = Modifier.testTag("settings_squat_depth_${depthMode.name.lowercase()}")
                        )
                    }
                }
            }
        }

        // 3. About & Privacy
        OutlinedButton(
            onClick = { showAboutDialog = true },
            modifier = Modifier.fillMaxWidth().testTag("btn_about_disclaimer")
        ) {
            Text("Safety & Camera Tips")
        }

        OutlinedButton(
            onClick = onDeleteAllData,
            modifier = Modifier.fillMaxWidth().testTag("btn_delete_all_data")
        ) {
            Text("Delete All Workout History", color = Color(0xFFFF5252))
        }

        // 4. Advanced / Developer Mode (collapsed by default so normal users never see developer clutter)
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF161D26))) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Developer Mode", fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            text = "Show advanced model tuning, pose debug overlays, and test diagnostics",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appSettings.developerModeEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings {
                                it.copy(developerModeEnabled = enabled, developerModeUserSelected = true)
                            }
                        },
                        modifier = Modifier.testTag("switch_developer_mode")
                    )
                }

                if (appSettings.developerModeEnabled) {
                    HorizontalDivider(color = Color(0xFF334155))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live Pose Debug Overlay", color = Color.White)
                        Switch(
                            checked = appSettings.debugOverlayEnabled,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(debugOverlayEnabled = enabled) } },
                            modifier = Modifier.testTag("switch_debug_overlay")
                        )
                    }

                    OutlinedTextField(
                        value = debriefModelInput,
                        onValueChange = {
                            debriefModelInput = it
                            onUpdateSettings { s -> s.copy(debriefModelId = it) }
                        },
                        label = { Text("Deep Debrief Model ID") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { settingsFocus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("input_debrief_model_id")
                    )
                    OutlinedTextField(
                        value = flashModelInput,
                        onValueChange = {
                            flashModelInput = it
                            onUpdateSettings { s -> s.copy(flashModelId = it) }
                        },
                        label = { Text("Quick Summary Model ID") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { settingsFocus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("input_flash_model_id")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (res in MediaResolution.entries) {
                            FilterChip(
                                selected = appSettings.videoMediaResolution == res,
                                onClick = { onUpdateSettings { s -> s.copy(videoMediaResolution = res) } },
                                label = { Text("Video: ${res.name}") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (tl in ThinkingLevel.entries) {
                            FilterChip(
                                selected = appSettings.thinkingLevel == tl,
                                onClick = { onUpdateSettings { s -> s.copy(thinkingLevel = tl) } },
                                label = { Text("Thinking: ${tl.name}") }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Experimental Agentic Video Mode", color = Color.White)
                        Switch(
                            checked = appSettings.agenticVideoMode,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(agenticVideoMode = enabled) } },
                            modifier = Modifier.testTag("switch_agentic_video")
                        )
                    }

                    Text(
                        text = String.format(
                            Locale.US,
                            "API Calls: %d • Input: %d tok • Output: %d tok • Cache Hit: %.1f%% • Est Cost: $%.4f",
                            usageSummary.requestCount,
                            usageSummary.totalInputTokens,
                            usageSummary.totalOutputTokens,
                            usageSummary.cacheHitRatePercent,
                            usageSummary.totalEstimatedCostUsd
                        ),
                        color = Color(0xFFB0BEC5),
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("txt_usage_dashboard")
                    )
                    OutlinedButton(
                        onClick = onOpenUsageScreen,
                        modifier = Modifier.fillMaxWidth().testTag("btn_open_usage_ledger")
                    ) {
                        Text("Open AI Usage & Cost History")
                    }
                    Button(
                        onClick = onOpenThresholdEditor,
                        modifier = Modifier.fillMaxWidth().testTag("btn_open_threshold_editor")
                    ) {
                        Text("Biomechanics Threshold Editor")
                    }
                    OutlinedButton(
                        onClick = onOpenRequestInspector,
                        modifier = Modifier.fillMaxWidth().testTag("btn_open_request_inspector")
                    ) {
                        Text("AI Request Inspector")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onOpenReplayer,
                            modifier = Modifier.weight(1f).testTag("btn_settings_replayer")
                        ) {
                            Text("Replayer")
                        }
                        OutlinedButton(
                            onClick = onOpenSelfTest,
                            modifier = Modifier.weight(1f).testTag("btn_settings_selftest")
                        ) {
                            Text("Self-Test")
                        }
                    }
                    Text("Sample Demo Sets:", color = Color(0xFF00E5FF), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    for (preset in StarterFixtures.ALL) {
                        OutlinedButton(
                            onClick = { onImportStarterFixture(preset) },
                            modifier = Modifier.fillMaxWidth().testTag("btn_starter_fixture_${preset.id}")
                        ) {
                            Text(preset.title, fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onExportDiagnostics,
                        modifier = Modifier.fillMaxWidth().testTag("btn_export_diagnostics")
                    ) {
                        Text("Export Diagnostics Bundle")
                    }
                    if (exportedDiagnosticsFile != null) {
                        Text(
                            text = "Exported: ${exportedDiagnosticsFile.name}",
                            color = Color(0xFF00E676),
                            fontSize = 12.sp,
                            modifier = Modifier.testTag("txt_exported_diagnostics")
                        )
                    }
                }
            }
        }
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("Safety & Camera Tips") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "FormCoach is a training aid, not a substitute for a qualified strength coach or medical advice. Automated feedback can be wrong, lift within your ability, and remember the app cannot spot you. Stop immediately if you feel sharp pain or dizziness."
                    )
                    Text(
                        "Camera & Occlusion Limitations: Prop your phone 2.5–4 m away on a stable tripod (hip-to-knee height for Deadlift/Squat, bench-pad height for Bench, chest height with overhead clearance for Press). Single side-view cameras cannot directly measure intervertebral lumbar rounding or frontal-plane knee cave; those are reviewed visually via Gemini with confidence badges, while front/foot-end views measure bilateral knee tracking and bar tilt. When plates or bystanders hide a joint, FormCoach stays quiet rather than guessing."
                    )
                    Text(
                        "Bluetooth Audio Latency: Wireless earbuds add ~150–250 ms of audio delay. Cue Mode A (setup + between reps) works well over Bluetooth, whereas Mode B (mid-descent cues) works best through the phone speaker."
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showAboutDialog = false },
                    modifier = Modifier.testTag("btn_close_about_dialog")
                ) {
                    Text("Close")
                }
            }
        )
    }
}

/**
 * DEV-4 & Section 0 #3: Threshold Editor screen exposing every named threshold constant with Reset to Defaults.
 */
@Composable
fun ThresholdEditorScreen(
    thresholds: ThresholdConfig,
    baselines: List<BaselineEntity> = emptyList(),
    onUpdateThreshold: (String, Double) -> Unit,
    onResetDefaults: () -> Unit,
    onBack: () -> Unit
) {
    val descriptors = remember { ThresholdConfig.DESCRIPTORS }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
            .testTag("screen_threshold_editor"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Threshold Editor (${descriptors.size} Constants)",
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            OutlinedButton(
                onClick = onResetDefaults,
                modifier = Modifier.testTag("btn_reset_thresholds")
            ) {
                Text("Reset to Defaults")
            }
        }

        if (baselines.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF13221C)),
                modifier = Modifier.fillMaxWidth().testTag("threshold_editor_baselines_card")
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Active Personal Baselines (override static angle defaults)",
                        color = Color(0xFF00E676),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    for (bl in baselines.take(3)) {
                        val angles = BaselineCalculator.decodeStartAnglesJson(bl.startAnglesJson)
                        Text(
                            text = "${bl.lift} (${bl.variant}): Start Back ${String.format(Locale.US, "%.0f°", angles?.backAngleDeg ?: 0.0)} • ROM ${String.format(Locale.US, "%.0f cm", bl.romCm)}",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).testTag("threshold_lazy_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(descriptors) { desc ->
                val currentVal = thresholds.getValue(desc.key)
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${desc.section}: ${desc.displayName}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                text = "Key: ${desc.key} • Current: $currentVal ${desc.unit} (Default: ${desc.defaultValue})",
                                color = Color(0xFFB0BEC5),
                                fontSize = 12.sp,
                                modifier = Modifier.testTag("threshold_val_${desc.key}")
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { onUpdateThreshold(desc.key, currentVal - 0.5) },
                                modifier = Modifier.testTag("btn_dec_${desc.key}")
                            ) {
                                Text("-0.5")
                            }
                            OutlinedButton(
                                onClick = { onUpdateThreshold(desc.key, currentVal + 0.5) },
                                modifier = Modifier.testTag("btn_inc_${desc.key}")
                            ) {
                                Text("+0.5")
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        Button(
            onClick = onBack,
            modifier = Modifier.fillMaxWidth().testTag("btn_threshold_back")
        ) {
            Text("Done")
        }
    }
}
