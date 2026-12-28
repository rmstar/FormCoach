package com.example.formcoach.ui

import com.example.formcoach.core.state.SquatVariantClassifier
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.time.RecordingClockAligner
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.rememberLazyListState
import com.example.formcoach.core.trends.RpeScale
import com.example.formcoach.core.trends.SetCoachingReportInput
import android.Manifest
import android.net.Uri
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.platform.LocalConfiguration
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
import com.example.formcoach.core.config.PlateDetectionMode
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
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.RepCountReconciler
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.live.LiveFrameOutcome
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.live.LiveSpokenUtterance
import com.example.formcoach.core.overlay.CorrectedPoseGhostSpec
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.gemini.FollowUpCard
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.FilmingCue
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.overlay.FilmingCueCalculator
import com.example.formcoach.core.overlay.ReferenceRepGhostCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.NextSetFocusBuilder
import com.example.formcoach.core.rules.NextSetFocusItem
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.state.SetState
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.VbtPlainLanguage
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
import com.example.formcoach.core.live.LiveCheckNotes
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
    val askAiQuestions by controller.issueQuestionsState.collectAsState()
    val askAiCardStates by controller.askAiCardStates.collectAsState()
    val askAiNetwork by controller.networkStatusState.collectAsState()
    val inspectorSnapshot by controller.inspectorSnapshotState.collectAsState()
    val allSets by controller.allSetsState.collectAsState()
    val allReps by controller.allRepsState.collectAsState()
    val allFaults by controller.allFaultsState.collectAsState()
    val allReports by controller.allReportsState.collectAsState()
    val allIssueFeedback by controller.allIssueFeedbackState.collectAsState()
    val cueUnmutedAtMs by controller.cueUnmutedAtMsState.collectAsState()
    val mutedCues = remember(allIssueFeedback, cueUnmutedAtMs, thresholds) {
        com.example.formcoach.core.cues.FeedbackCuePolicy.allMutedEntries(
            records = allIssueFeedback.map {
                com.example.formcoach.core.cues.IssueFeedbackRecord(
                    lift = it.lift,
                    faultId = it.issueFaultId,
                    isThumbsDown = it.thumbs.equals("down", ignoreCase = true),
                    createdAtMs = it.createdAt
                )
            },
            nowMs = System.currentTimeMillis(),
            unmutedAtMs = cueUnmutedAtMs,
            thresholds = thresholds
        )
    }
    val storageStatus by controller.storageStatusState.collectAsState()
    val lifterProfile by controller.lifterProfileState.collectAsState()
    val allBaselines by controller.allBaselinesState.collectAsState()
    val setupState by controller.setupState.collectAsState()
    val reviewState by controller.reviewDetailState.collectAsState()
    val selfTestReport by controller.selfTestReport.collectAsState()
    val replayResult by controller.lastReplayResult.collectAsState()
    val exportedDiagnosticsFile by controller.lastExportedDiagnosticsFile.collectAsState()
    val workoutDataState by controller.workoutDataUiState.collectAsState()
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
    val latestReportBySetId = remember(allReports) {
        val map = mutableMapOf<Long, com.example.formcoach.data.db.CoachReportEntity>()
        for (rep in allReports) {
            if (rep.setId !in map) {
                map[rep.setId] = rep
            }
        }
        map
    }
    val coachingReportsBySetId = remember(latestReportBySetId) {
        val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
        latestReportBySetId.mapValues { (setId, rep) ->
            val positives = runCatching {
                lenientJson.decodeFromString(ListSerializer(String.serializer()), rep.positivesJson)
            }.getOrDefault(emptyList())
            val issues = runCatching {
                lenientJson.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), rep.issuesJson)
            }.getOrDefault(emptyList())
            SetCoachingReportInput(
                setId = setId,
                createdAtMs = rep.createdAt,
                mode = rep.mode,
                positives = positives,
                issues = issues
            )
        }
    }
    val trendSetInputs = remember(visibleHistorySets, allReps, allFaults, latestReportBySetId) {
        val repsBySet = allReps.groupBy { it.setId }
        val faultsByRep = allFaults.groupBy { it.repId }
        val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
        visibleHistorySets.mapNotNull { se ->
            val lt = runCatching { LiftType.valueOf(se.lift) }.getOrNull() ?: return@mapNotNull null
            val lv = runCatching { LiftVariant.valueOf(se.variant) }
                .getOrDefault(SetProcessingRequest.defaultVariantFor(lt))
            val units = if (se.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
            val latestReport = latestReportBySetId[se.id]
            val aiIssues: List<CoachReportIssueDto>? = if (latestReport != null && latestReport.mode != "rules_only") {
                runCatching {
                    lenientJson.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), latestReport.issuesJson)
                }.getOrNull()
            } else {
                null
            }
            val repInputs = repsBySet[se.id].orEmpty().map { re ->
                val (ecc, dwell, conc) = LongitudinalTrendsCalculator.parseDurationsJson(re.durationsJson)
                val depthCm = LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson(re.anglesAtKeyInstantsJson)
                val dbFaults = faultsByRep[re.id].orEmpty().map { it.faultId to it.severity }
                val effectiveFaults = if (aiIssues != null) {
                    val repDbFaultIds = dbFaults.map { it.first }.toSet()
                    aiIssues.filter { iss ->
                        re.repIndex in iss.reps &&
                            (iss.source != com.example.formcoach.core.gemini.IssueSource.MEASURED ||
                                dbFaults.isEmpty() ||
                                iss.id in repDbFaultIds)
                    }.map { it.id to it.severity }
                } else {
                    dbFaults.ifEmpty {
                        val summaryIds = runCatching {
                            lenientJson.decodeFromString(ListSerializer(String.serializer()), re.faultsSummaryJson)
                        }.getOrDefault(emptyList())
                        summaryIds.map { fid -> fid to 2 }
                    }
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
                reps = repInputs,
                userRpe = se.userRpe
            )
        }
    }
    val setSummariesBySetId = remember(trendSetInputs, thresholds) {
        trendSetInputs.associate { input ->
            input.setId to LongitudinalTrendsCalculator.summarizeSet(input, thresholds)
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
    val aiRetryNeededSetIds = remember(allReports) {
        val seen = mutableSetOf<Long>()
        val failed = mutableSetOf<Long>()
        for (rep in allReports) {
            if (seen.add(rep.setId) && rep.mode == "rules_only" && !rep.schemaFailedRawOutput.isNullOrBlank()) {
                failed += rep.setId
            }
        }
        failed.toSet()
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
    DisposableEffect(controller) {
        controller.setReviewVisible(currentScreen == AppScreen.POST_SET_REVIEW)
        onDispose { controller.setReviewVisible(false) }
    }
    LaunchedEffect(currentScreen, appSettings.voiceCommandsEnabled) {
        if (currentScreen != AppScreen.FRAMING_AND_ACTIVE_SET && currentScreen != AppScreen.POST_SET_REVIEW) {
            controller.voiceCommandSource.updateListeningState(
                voiceCommandsEnabled = appSettings.voiceCommandsEnabled,
                contextState = VoiceCommandContextState.INACTIVE_SCREEN
            )
        }
        if (controller.preferLiveCameraByDefault && (currentScreen == AppScreen.HOME || currentScreen == AppScreen.HISTORY)) {
            controller.recoverOrphanedLiveSetVideosAsync()
        }
    }

    fun navigateTo(screen: AppScreen) {
        // Invalidate speech synchronously, before the next camera or countdown can start.
        controller.setReviewVisible(screen == AppScreen.POST_SET_REVIEW)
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
                        lastSetCameraAdvice = remember(allSets, setupState.liftType, thresholds) {
                            CameraFollowNotes.adviceToCarry(allSets, setupState.liftType, System.currentTimeMillis(), thresholds)
                        },
                        previousCountingOnlyNotice = remember(thresholds) { controller.countingOnlyNoticeOfPreviousSet(thresholds) },
                        mutedFaultIds = remember(mutedCues, setupState.liftType) {
                            mutedCues.filter { it.lift == setupState.liftType.name }.map { it.faultId }.toSet()
                        },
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
                        onFinishLiveSummary = { liveSummary, recordedVideoFile, finalizeAndReadVideoOffsetMs ->
                            // TRK-6: the next set with the same notice gets its short form
                            controller.rememberCountingOnlyNotice(liveSummary.countingOnlyNotice)
                            initialReviewTab = 0
                            reviewBackTargetName = AppScreen.HOME.name
                            navigateTo(AppScreen.POST_SET_REVIEW)
                            var measuredVideoStartOffsetMs = 0L
                            controller.startBackgroundLiveSetAnalysis(
                                liveSummary = liveSummary,
                                rawVideoFile = recordedVideoFile,
                                beforeAnalyze = finalizeAndReadVideoOffsetMs?.let { finalize ->
                                    { measuredVideoStartOffsetMs = finalize() }
                                },
                                videoStartOffsetMsProvider = { measuredVideoStartOffsetMs }
                            )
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
                        onMeasurePlateSpeed = { setId ->
                            scope.launch { controller.measurePlateForSet(setId) }
                        },
                        onMeasurePlateManually = { setId, anchorBox ->
                            scope.launch { controller.measurePlateWithManualAnchor(setId, anchorBox) }
                        },
                        onUndoLiftRelabel = { setId -> scope.launch { controller.undoLiftRelabel(setId) } },
                        onQuickFlashDebrief = { setId ->
                            scope.launch { controller.reanalyzeSet(setId, mode = DebriefMode.FLASH) }
                        },
                        onReanalyzeDeep = { setId ->
                            scope.launch { controller.reanalyzeSet(setId, mode = DebriefMode.DEEP, deepHighDetail = true) }
                        },
                        onSaveNotes = { notes -> controller.updateCurrentSetNotes(notes) },
                        onSaveLoad = { load, units -> controller.updateCurrentSetLoad(load, units) },
                        onSaveRpe = { rpe -> controller.updateCurrentSetRpe(rpe) },
                        onChangeVariant = { v -> controller.updateCurrentSetVariant(v) },
                onDismissVariantSuggestion = { controller.dismissCurrentSetVariantSuggestion() },
                        variantHistory = trendSetInputs.filter { it.variant.name == reviewState.setEntity?.variant },
                        displayUnits = appSettings.defaultUnits,
                        onSpeakSummary = { controller.speakCurrentReviewSummary() },
                        voiceCommandSource = controller.voiceCommandSource,
                        askAiState = AskAiScreenState(
                            questions = askAiQuestions,
                            cardStates = askAiCardStates,
                            // Read hasApiKey / network / settings so the reason refreshes when any of them changes
                            disabledReason = remember(hasApiKey, askAiNetwork, appSettings.uploadPolicy) {
                                controller.askAiDisabledReason(appSettings, askAiNetwork)
                            },
                            lookAgainDisabledReason = { key -> controller.lookAgainDisabledReason(key) },
                            dictation = controller.questionDictation,
                            onAsk = { key, card, question, byVoice, withVideo ->
                                controller.askFollowUp(key, card, question, byVoice, withVideo)
                            },
                            onDismissError = { key -> controller.clearAskAiError(key) }
                        ),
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
                            coachingReportsBySetId = coachingReportsBySetId,
                            thresholds = thresholds,
                            repCountsBySetId = repCountsBySetId,
                            setSummariesBySetId = setSummariesBySetId,
                            summariesBySetId = summariesBySetId,
                            aiRetryNeededSetIds = aiRetryNeededSetIds,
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
                            },
                            defaultUnits = appSettings.defaultUnits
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
                        },
                        mutedCues = mutedCues,
                        onUnmuteCue = { lift, faultId -> controller.unmuteCue(lift, faultId) },
                        onUnmuteAllCues = { entries -> controller.unmuteAllCues(entries) },
                        workoutDataState = workoutDataState,
                        onRequestExportCsv = { controller.requestExportCsvDialog() },
                        onRequestCreateBackup = { controller.requestCreateBackupDialog() },
                        onExportCsvUri = { uri -> controller.exportWorkoutCsvToUri(uri) },
                        onExportBackupUri = { uri, includeMedia -> controller.exportWorkoutBackupToUri(uri, includeMedia) },
                        onInspectRestoreUri = { uri -> controller.inspectBackupUri(uri) },
                        onConfirmRestore = { controller.confirmPendingRestore() },
                        onCancelOrDismissWorkoutData = { controller.cancelOrDismissWorkoutData() },
                        onDismissWorkoutDataStatus = { controller.clearWorkoutDataStatus() }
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
                LiftType.BENCH_PRESS -> "35°–55° foot-side angle • Flat, Paused, Close-Grip & Incline auto-detected"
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
 * CAM-5 / SEG-1 (M_START1): drops pre-Start preview frames already buffered in the camera SharedFlow
 * once recording has armed its Start barrier frame index.
 */
internal fun shouldDropPreStartCameraFrame(
    isRecordingSessionActive: Boolean,
    frameIndex: Int,
    minRecordingFrameIndex: Int
): Boolean = isRecordingSessionActive && frameIndex < minRecordingFrameIndex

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
    onFinishLiveSummary: ((LiveCompletedSetSummary, File?, (suspend () -> Long)?) -> Unit)? = null,
    onFinishAndAnalyzeSet: (List<PoseFrame>, File?) -> Unit,
    onCancel: () -> Unit,
    /** FRG-7: the last set of this lift, when the camera followed it poorly; null shows nothing. */
    lastSetCameraAdvice: CameraFollowAdvice? = null,
    /** TRK-6: the counting-only notice of the previous set, when it was a short while ago; said short if it recurs. */
    previousCountingOnlyNotice: String? = null,
    /** CUE-12 (M_FB1): fault IDs muted from spoken live cues via recent thumbs-down feedback on this lift. */
    mutedFaultIds: Set<String> = emptySet()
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
    var activeRecordingMinFrameIndex by remember { mutableIntStateOf(0) }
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
        if (previewSpec.liftType == LiftType.DEADLIFT && previewSpec.variant == LiftVariant.STRAIGHT_LEG) {
            // SEG-8: a Straight-Leg / RDL is done from the top: standing with the bar, down to the knees and back
            SyntheticLiftGenerator.generateRdlFromTop(previewSpec)
        } else {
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
        useLiveCameraSource,
        previousCountingOnlyNotice,
        mutedFaultIds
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
            thresholds = thresholds,
            // SEG-1 (owner decision 2026-12-14): frames reach the coach only after Start or "Coach, start", and a
            // manual Start starts it by the rule the phone uses after the set. The camera checklist does not have
            // to pass; when form cues are off the coach says so (TRK-6).
            requireGreenFramingForAutoArm = false,
            previousCountingOnlyNotice = previousCountingOnlyNotice,
            mutedFaultIds = mutedFaultIds
        )
    }

    val liveCollectedFrames = remember(liveSession) { mutableListOf<PoseFrame>() }
    // TRK-1: the last few seconds of camera frames before the set, for "Coach, check camera"
    val recentPreviewFrames = remember(liveSession) { ArrayDeque<PoseFrame>() }
    var trackingCheckText by remember(liveSession) { mutableStateOf<String?>(null) }
    var trackingCheckNonce by remember(liveSession) { mutableIntStateOf(0) }
    var firstRepTrackingChecked by remember(liveSession) { mutableStateOf(false) }
    // The spoken tracking-check result stays on screen a little longer than a cue, then clears
    LaunchedEffect(trackingCheckNonce) {
        if (trackingCheckNonce > 0 && trackingCheckText != null) {
            delay(8000.milliseconds)
            trackingCheckText = null
        }
    }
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
    val latestThresholds by rememberUpdatedState(thresholds)
    val latestAppSettings by rememberUpdatedState(appSettings)

    // TRK-1..3: "Coach, check camera" before the set. Asked for out loud, so it is always answered out loud.
    fun runSpokenTrackingCheck() {
        val windowMs = (latestThresholds.frmTrackingCheckWindowSec * 1000.0).toLong()
        val frames = recentPreviewFrames.toList().ifEmpty {
            // No live camera (file-driven preview): the start of the preview stream is the start position
            val firstMs = previewFrames.firstOrNull()?.timestampMs ?: 0L
            previewFrames.takeWhile { it.timestampMs <= firstMs + windowMs }
        }
        val result = TrackingCheck.evaluateBeforeSet(frames, latestSetupState.liftType, latestThresholds)
        cueAudioPlayer.playCue(result.message, frameTimestampMs = null, volume = latestAppSettings.cueVolume)
        trackingCheckText = result.message
        trackingCheckNonce += 1
    }

    // TRK-4: once, right after the first rep of a set, say so when the camera lost the lifter during it.
    fun maybeSpeakFirstRepTrackingCheck(out: LiveFrameOutcome) {
        if (firstRepTrackingChecked || !latestAppSettings.firstRepTrackingCheckEnabled) return
        val firstRep = out.stateSnapshot.completedReps.firstOrNull() ?: return
        firstRepTrackingChecked = true
        // TRK-6: a set that is told it is counting only is told once; two notices are never spoken over each other.
        // SEG-8: on a set counted from the top (an RDL) nothing is said but the count.
        if (liveSession.firstRepCheckSilent) return
        val ts = firstRep.phaseTimestamps
        val repFrames = liveCollectedFrames.filter { it.timestampMs in ts.repStartMs..ts.repEndMs }
        val result = TrackingCheck.evaluateFirstRep(repFrames, latestSetupState.liftType, latestThresholds) ?: return
        if (latestSetupState.cueTimingMode != CueTimingMode.MODE_C) {
            cueAudioPlayer.playCue(result.message, out.smoothedFrame.timestampMs, latestAppSettings.cueVolume)
        }
        trackingCheckText = result.message
        trackingCheckNonce += 1
    }

    // TRK-6 / TRK-7: a notice is shown where the camera check's answer is shown, for as long
    fun showLiveNotice(out: LiveFrameOutcome) {
        val notice = out.notice ?: return
        trackingCheckText = notice.text
        trackingCheckNonce += 1
    }

    /** A notice is shown in its own place ([showLiveNotice]), not in the cue banner. */
    fun isLiveNotice(utt: LiveSpokenUtterance): Boolean =
        utt.eventOrFaultId == LiveNotices.COUNTING_ONLY_EVENT || utt.eventOrFaultId == LiveNotices.START_NOT_FOUND_EVENT

    fun speakSystemCueIfAudible(phrase: String) {
        if (latestSetupState.cueTimingMode != CueTimingMode.MODE_C) {
            cueAudioPlayer.playCue(phrase, frameTimestampMs = null, volume = appSettings.cueVolume)
        }
    }

    fun startRecordingNow() {
        recordingElapsedSec = 0
        displayedCueText = null
        firstRepTrackingChecked = false
        trackingCheckText = null
        liveCollectedFrames.clear()
        val camSrc = activeCameraSourceRef
        // CAM-5 / SEG-1 (M_START1): arm the Start barrier and reset timestamp origin once BEFORE enabling frame
        // collection so neither in-flight LIVE_STREAM frames nor frames buffered in the SharedFlow leak pre-Start times.
        activeRecordingMinFrameIndex = camSrc?.prepareForRecordingStart() ?: 0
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

    fun stopRecordingAndAnalyze(
        endReason: String = "SET_END_MANUAL",
        endDetail: String = "button"
    ) {
        voiceCountdownRemaining = 0
        val wasRecording = isRecordingSessionActive
        isRecordingSessionActive = false
        val stopCue = if (endReason == "SET_END_AUTO") {
            CueLibrary.RECORDING_AUTO_STOP_CUE
        } else {
            CueLibrary.RECORDING_STOP_CUE
        }
        if (wasRecording) {
            runCatching { android.util.Log.i("FormCoach", "stopRecordingAndAnalyze reason=$endReason detail=$endDetail") }
            speakSystemCueIfAudible(stopCue)
        }
        val camRef = activeCameraSourceRef
        val outFile = liveOutputFile
        val endTs = latestOutcome?.smoothedFrame?.timestampMs ?: 0L
        val summary = liveSession.triggerManualEndSet(
            currentTimestampMs = endTs,
            endReasonEvent = if (wasRecording) endReason else null,
            endReasonText = stopCue,
            endReasonDetail = endDetail
        )
        val collectedCopy = liveCollectedFrames.toList()
        if (useLiveCameraSource && camRef != null) {
            if (onFinishLiveSummary != null && (summary.recordedFrames.isNotEmpty() || outFile != null)) {
                // Hand off CameraX finalize + video-start offset + analysis directly to controller SupervisorJob scope
                // so leaving the camera screen can never cancel MP4 finalization or lose a recorded set (REC-2/REC-3/CAM-5).
                onFinishLiveSummary(summary, outFile) {
                    camRef.stopRecordingAndAwaitFinalize(3_000L)
                    camRef.measuredVideoStartOffsetMs(latestThresholds)
                }
            } else {
                activeScope.launch {
                    camRef.stopRecordingAndAwaitFinalize(2_500L)
                    val videoStartOffsetMs = camRef.measuredVideoStartOffsetMs(latestThresholds)
                    onFinishAndAnalyzeSet(
                        RecordingClockAligner.alignFrames(collectedCopy, videoStartOffsetMs),
                        outFile
                    )
                }
            }
        } else {
            camRef?.stopRecording()
            if (onFinishLiveSummary != null && summary.recordedFrames.isNotEmpty()) {
                onFinishLiveSummary(summary, outFile, null)
            } else {
                onFinishAndAnalyzeSet(collectedCopy, outFile)
            }
        }
    }

    // Hands-Free Rack Voice Commands ("Coach, start" & "Coach, end set"):
    // Keep SpeechRecognizer continuously active throughout the entire recording / countdown (never cycling off on rep transitions!)
    val activeVoiceContext = if (!isRecordingSessionActive && voiceCountdownRemaining == 0) {
        VoiceCommandContextState.FRAMING
    } else {
        VoiceCommandContextState.PAUSE
    }
    LaunchedEffect(voiceCommandSource, appSettings.voiceCommandsEnabled, activeVoiceContext) {
        voiceCommandSource?.updateListeningState(appSettings.voiceCommandsEnabled, activeVoiceContext)
    }
    DisposableEffect(voiceCommandSource) {
        onDispose {
            voiceCommandSource?.updateListeningState(false, VoiceCommandContextState.INACTIVE_SCREEN)
        }
    }
    LaunchedEffect(activeCameraSourceRef, appSettings.recordAudio, appSettings.voiceCommandsEnabled) {
        // Avoid microphone contention between CameraX VideoCapture AudioRecord and SpeechRecognizer when voice commands are enabled
        activeCameraSourceRef?.recordAudio = appSettings.recordAudio && !appSettings.voiceCommandsEnabled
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
                        val matched = voiceCommandSource?.lastMatchedTranscript.orEmpty()
                        stopRecordingAndAnalyze("SET_END_VOICE", "transcript=$matched")
                    }
                }
                VoiceCommand.CHECK_CAMERA -> {
                    if (!isRecordingSessionActive && voiceCountdownRemaining == 0) {
                        runSpokenTrackingCheck()
                    }
                }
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
                showLiveNotice(out)
                for (utt in out.utterancesToSpeak) {
                    val played = cueAudioPlayer.playCue(utt.text, utt.frameTimestampMs, appSettings.cueVolume)
                    // CUE-10: only a cue whose audio actually started is logged as spoken
                    if (played?.audioStarted == true) liveSession.markUtteranceSpoken(utt)
                    if (!isLiveNotice(utt)) {
                        displayedCueText = utt.text
                        displayedCueNonce += 1
                    }
                }
                liveCollectedFrames.add(pf)
                latestOutcome = out
                maybeSpeakFirstRepTrackingCheck(out)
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
                runningMode = RunningMode.LIVE_STREAM,
                thresholds = thresholds
            )
            // NFR-8: the re-check of saved sets waits while the live camera is running.
            com.example.formcoach.pipeline.LiveCaptureState.cameraStarted()
            val source = CameraXFrameSource(
                context = context,
                lifecycleOwner = lifecycleOwner,
                previewSurfaceProvider = previewView.surfaceProvider,
                cameraFacing = setupState.cameraFacing,
                recordingPreset = appSettings.recordingPreset,
                recordAudio = appSettings.recordAudio && !appSettings.voiceCommandsEnabled,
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
                    // CAM-5 / SEG-1 (M_START1): drop pre-Start preview frames already queued in the
                    // SharedFlow buffer when startRecordingNow() armed the Start barrier.
                    if (shouldDropPreStartCameraFrame(isRecordingSessionActive, pf.frameIndex, activeRecordingMinFrameIndex)) {
                        return@collect
                    }
                    framingPreviewFrame = pf
                    // Only run active rep/fault coaching once user has started recording!
                    if (!isRecordingSessionActive) {
                        // TRK-1: keep the last few seconds for "Coach, check camera"
                        recentPreviewFrames.addLast(pf)
                        val keepMs = (latestThresholds.frmTrackingCheckWindowSec * 2000.0).toLong()
                        while (recentPreviewFrames.size > 1 &&
                            (pf.timestampMs - recentPreviewFrames.first().timestampMs > keepMs ||
                                recentPreviewFrames.first().timestampMs > pf.timestampMs)
                        ) {
                            recentPreviewFrames.removeFirst()
                        }
                    }
                    if (isRecordingSessionActive) {
                        liveCollectedFrames.add(pf)
                        val effFps = if (source.poseFpsFlow.value > 0.5) source.poseFpsFlow.value else 25.0
                        val out = liveSession.processFrame(pf, currentPoseFps = effFps)
                        latestOutcome = out
                        maybeSpeakFirstRepTrackingCheck(out)

                        if (out.setupGhostSpec != null) {
                            lastObservedSetupGhost = out.setupGhostSpec
                            setupGhostFrame = out.smoothedFrame
                        }
                        showLiveNotice(out)
                        for (utt in out.utterancesToSpeak) {
                            // Do not repeat "Ready." once already recording
                            if (utt.eventOrFaultId != LiveCoachingSession.FRAMING_READY_EVENT) {
                                val played = cueAudioPlayer.playCue(utt.text, utt.frameTimestampMs, appSettings.cueVolume)
                                // CUE-10: only a cue whose audio actually started is logged as spoken
                                if (played?.audioStarted == true) liveSession.markUtteranceSpoken(utt)
                                if (!isLiveNotice(utt)) {
                                    displayedCueText = utt.text
                                    displayedCueNonce += 1
                                }
                            }
                        }
                        if (out.shouldStopRecording && latestAppSettings.autoEndSetEnabled && !autoEndedAlready) {
                            autoEndedAlready = true
                            stopRecordingAndAnalyze("SET_END_AUTO", "idle_or_walkoff")
                        }
                    }
                }
            }
        }
        onDispose {
            activeCameraSourceRef = null
            camSource?.close()
            if (detector != null) com.example.formcoach.pipeline.LiveCaptureState.cameraStopped()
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

            var showAngleGuideSheet by remember { mutableStateOf(false) }
            // FRG-7/FRG-8: no framing colour banner. Before a set: the camera tips, and the last set's fix when
            // the camera followed that set poorly. Nothing otherwise.
            if (!recordingVisualActive) {
                AngleTipsChip(onClick = { showAngleGuideSheet = true })
                lastSetCameraAdvice?.let { LastSetCameraCard(advice = it) }
            }

            trackingCheckText?.let { checkText ->
                Surface(
                    color = Color(0xE60F172A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.testTag("tracking_check_result")
                ) {
                    Text(
                        text = checkText,
                        color = if (checkText == TrackingCheck.GOOD_MESSAGE) Color(0xFF69F0AE) else Color(0xFFFFCA28),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            if (appSettings.voiceCommandsEnabled) {
                val hintPhrase = if (recordingVisualActive || voiceCountdownRemaining > 0) {
                    "🎙 Say \"Coach, end set\" when done"
                } else {
                    "🎙 Say \"Coach, start\" or \"Coach, check camera\""
                }
                Surface(
                    color = Color(0xCC0F172A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.testTag("badge_voice_command_hint")
                ) {
                    Text(
                        text = hintPhrase,
                        color = Color(0xFF69F0AE),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (showAngleGuideSheet) {
                var previewGuideLift by remember(setupState.liftType) { mutableStateOf(setupState.liftType) }
                ModalBottomSheet(
                    onDismissRequest = { showAngleGuideSheet = false },
                    containerColor = Color(0xFF111827),
                    modifier = Modifier.testTag("sheet_camera_angle_guide")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Optimal Camera Angle by Lift",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            TextButton(
                                onClick = { showAngleGuideSheet = false },
                                modifier = Modifier.testTag("btn_close_angle_guide")
                            ) {
                                Text("Done", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            for (lt in LiftType.entries) {
                                FilterChip(
                                    selected = previewGuideLift == lt,
                                    onClick = { previewGuideLift = lt },
                                    label = { Text(lt.displayName) },
                                    modifier = Modifier.testTag("chip_angle_guide_${lt.name.lowercase()}")
                                )
                            }
                        }
                        FramingGuideCard(
                            liftType = previewGuideLift,
                            uploadPolicy = appSettings.uploadPolicy
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }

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
                                val walkOffSecLabel = String.format(java.util.Locale.US, "%.1f", thresholds.segWalkOffIdleSec).removeSuffix(".0")
                                Text("Ends recording automatically ~${walkOffSecLabel}s after you finish and step away", color = Color(0xFF94A3B8), fontSize = 12.sp)
                            }
                            Switch(
                                checked = appSettings.autoEndSetEnabled,
                                onCheckedChange = { enabled ->
                                    onUpdateAppSettings { it.copy(autoEndSetEnabled = enabled) }
                                    onUpdateSetup { it.copy(autoEndSetEnabled = enabled) }
                                },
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
    onMeasurePlateSpeed: (Long) -> Unit = {},
    onMeasurePlateManually: (Long, PlateAnchorBox) -> Unit = { _, _ -> },
    onUndoLiftRelabel: (Long) -> Unit = {},
    onQuickFlashDebrief: (Long) -> Unit = {},
    onReanalyzeDeep: (Long) -> Unit = {},
    onSaveNotes: (String) -> Unit = {},
    onSaveLoad: (Double?, LoadUnits) -> Unit = { _, _ -> },
    onSaveRpe: (Double?) -> Unit = {},
    onChangeVariant: (LiftVariant) -> Unit = {},
    onDismissVariantSuggestion: () -> Unit = {},
    variantHistory: List<TrendSetInput> = emptyList(),
    displayUnits: LoadUnits = LoadUnits.LB,
    onSpeakSummary: () -> Unit = {},
    voiceCommandSource: VoiceCommandSource? = null,
    /** ASK-1: Ask AI under every feedback card. Null hides it (screens that embed the review without a controller). */
    askAiState: AskAiScreenState? = null,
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
    // Full-screen video: the header, notices and bottom buttons make room for a taller picture.
    var videoFullscreenRequested by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf(false) }
    val fullscreenVideo = videoFullscreenRequested && selectedTab == 2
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
    // DPT-6 (M_DEPTH3): camera angle of the reviewed set and reps flagged high by a real AI review.
    val reviewCameraViewAngle: CameraViewAngle? = remember(reviewState.setEntity?.id, reviewState.smoothedFrames, thresholds) {
        val validFrames = reviewState.smoothedFrames.filter { it.numPosesDetected > 0 }
        if (validFrames.isNotEmpty()) SquatVariantClassifier.dominantViewAngle(validFrames, thresholds) else null
    }
    val hasRealAiReview = RepCardDepthTexts.hasRealAiReview(reviewState.report?.mode)
    val aiDepthHighRepIndices: Set<Int> = remember(reviewState.report?.mode, issues) {
        RepCardDepthTexts.aiHighDepthRepIndices(reviewState.report?.mode, issues)
    }
    val aiHeelsFlaggedRepIndices: Set<Int> = remember(reviewState.report?.mode, issues) {
        RepCardDepthTexts.aiFlaggedRepIndices(reviewState.report?.mode, issues, "SQ-4")
    }
    val aiLockoutFlaggedRepIndices: Set<Int> = remember(reviewState.report?.mode, issues) {
        RepCardDepthTexts.aiFlaggedRepIndices(reviewState.report?.mode, issues, "SQ-6")
    }
    val faultsByRepId = remember(reviewState.faults) {
        reviewState.faults.groupBy { it.repId }
    }
    val consensusMeasuredByFaultId: Map<String, Double?> = remember(reviewState.faults) {
        reviewState.faults
            .groupBy { it.faultId.trim().uppercase() }
            .mapValues { (fid, list) -> FaultDisplayNames.consensusMeasuredValueForFault(fid, list.map { it.measuredValue }) }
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
                // DPT-4 / M_CUE2 / M_RDL2: unmeasured squat checks and top-start RDLs are not praised for skipped checks
                val notMeasuredFaultIds = buildSet {
                    if (reviewState.reps.any { it.counted && it.notEvaluatedJson.contains("\"${SquatDepthNotMeasured.STORED_ENTRY}\"") }) {
                        add(SquatDepthNotMeasured.FAULT_ID)
                    }
                    if (reviewState.reps.any { it.counted && it.notEvaluatedJson.contains("\"${SquatHeelsNotMeasured.STORED_ENTRY}\"") }) {
                        add(SquatHeelsNotMeasured.FAULT_ID)
                    }
                    if (reviewState.reps.any { it.counted && it.notEvaluatedJson.contains("\"${SquatLockoutNotMeasured.STORED_ENTRY}\"") }) {
                        add(SquatLockoutNotMeasured.FAULT_ID)
                    }
                    if (reviewState.reps.any { it.counted && it.notEvaluatedJson.contains("\"${RulesEngine.COUNTED_FROM_TOP_STORED_ENTRY}\"") }) {
                        add(RulesEngine.COUNTED_FROM_TOP_NOT_EVALUATED_ID)
                    }
                    val countedReps = reviewState.reps.filter { it.counted }
                    if (countedReps.isNotEmpty()) {
                        for (fid in listOf("DL-6", "DL-7", "DL-9", "DL-10", "SQ-2", "BP-4", "BP-5", "BP-7", "OP-1", "OP-3", "OP-5")) {
                            if (countedReps.all { it.notEvaluatedJson.contains("\"$fid:") }) {
                                add(fid)
                            }
                        }
                    }
                }
                FaultDisplayNames.positiveHighlightsForSet(lt, countedCount, measuredFaultIdsInSet, notMeasuredFaultIds)
            } else {
                emptyList()
            }
        }
    }

    // "Focus For Next Set": max 3 plain-English action items, highest-severity first, each tied to the reps it came from
    val focusItems: List<NextSetFocusItem> = remember(issues, reviewState.report?.nextSetFocus, reviewState.reps, consensusMeasuredByFaultId) {
        NextSetFocusBuilder.build(
            issues = issues,
            nextSetFocus = reviewState.report?.nextSetFocus,
            countedRepCount = reviewState.reps.count { it.counted },
            measuredValuesByFaultId = consensusMeasuredByFaultId
        )
    }
    val videoIssueTargets: List<VideoIssueTarget> = remember(reviewState.faults, reviewState.reps, issues) {
        buildVideoIssueTargets(reviewState.faults, reviewState.reps, issues)
    }
    // FRG-3/FRG-4: the camera is commented on only when it followed the set poorly. The AI's camera feedback is
    // shown only then, and never the note a rules-only report derives from the framing colour (FRG-8).
    val cameraFollowScore = remember(reviewState.setEntity?.followScoreJson) {
        CameraFollowNotes.scoreOf(reviewState.setEntity)
    }
    val cameraFollowPoor = CameraFollowNotes.isPoor(reviewState.setEntity, thresholds)
    // FRG-10: which live checks the camera angle turned off is a fact about the set, shown whatever the score.
    val liveCheckNote: String? = remember(reviewState.report?.cameraFeedback) {
        LiveCheckNotes.matching(reviewState.report?.cameraFeedback)
    }
    val cameraTipText: String? = remember(reviewState.report?.cameraFeedback, reviewState.report?.mode, cameraFollowPoor) {
        reviewState.report
            ?.takeIf { cameraFollowPoor && it.mode != "rules_only" && liveCheckNote == null }
            ?.cameraFeedback
            ?.let { FaultDisplayNames.sanitizeUserText(it) }
            ?.takeIf { it.isNotBlank() }
    }
    var showSetTools by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf(false) }
    // Clickable header tiles: Reps / Avg bar speed jump into Details › Reps & Speed; Slowdown opens the effort sheet
    var showEffortSheet by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf(false) }
    var showVariationPicker by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf(false) }
    var showPlatePickerDialog by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf(false) }
    // Video tab Issues: selected issue/rep, exact moment to auto-pause on, and a pending seek for paused playback
    var selectedIssueKey by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf<String?>(null) }
    var selectedIssueRepNum by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf<Int?>(null) }
    var issuePauseAtRawMs by remember(reviewState.setEntity?.id) { mutableStateOf<Long?>(null) }
    var issuePauseDoneThisLoop by remember(reviewState.setEntity?.id) { mutableStateOf(false) }
    var issueAutoPaused by remember(reviewState.setEntity?.id) { mutableStateOf(false) }
    var issueAutoPauseNonce by remember(reviewState.setEntity?.id) { mutableIntStateOf(0) }
    var pendingIssueSeekRawMs by remember(reviewState.setEntity?.id) { mutableStateOf<Long?>(null) }
    var pendingRepsScrollTarget by remember { mutableStateOf<String?>(null) }
    val repsListState = rememberLazyListState()
    var weightEditRequestNonce by remember { mutableIntStateOf(0) }
    val rpePromptFresh = remember(reviewState.setEntity?.id) {
        val se = reviewState.setEntity
        se != null && se.userRpe == null &&
            (System.currentTimeMillis() - se.createdAt) in 0L..(thresholds.vbtRpePromptFreshWindowSec * 1000.0).toLong()
    }
    var rpePickerExpanded by rememberSaveable(reviewState.setEntity?.id) { mutableStateOf(rpePromptFresh) }
    var expandedIssueDetails by remember(reviewState.setEntity?.id) { mutableStateOf(setOf<Int>()) }

    val nearSideForReview = remember(reviewState.setEntity?.nearSide) {
        runCatching { BodySide.valueOf(reviewState.setEntity?.nearSide ?: "LEFT") }.getOrDefault(BodySide.LEFT)
    }

    val playbackFrames = remember(reviewState.processedBundle, reviewState.smoothedFrames) {
        reviewState.processedBundle?.localizedSet?.smoothedFrames ?: reviewState.smoothedFrames
    }
    // Camera angle of this set (same detector the rules use), so Coach-tab pictures follow the rules' view routing
    val setCameraViewAngle = remember(playbackFrames, thresholds) {
        SquatVariantClassifier.dominantViewAngle(playbackFrames.filter { it.numPosesDetected > 0 }, thresholds)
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
        }.map { FaultEvidenceCalculator.presentable(it, thresholds) } // DPT-4: no stored depth drawing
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

    // Jump to an issue: open its rep in slow motion and pause at the exact moment the rule measured it
    val jumpToIssue: (String, Int?) -> Unit = { key, repNum ->
        val target = videoIssueTargets.firstOrNull { it.key == key }
        val rm = target?.momentFor(repNum)
        if (target != null && rm != null) {
            selectedIssueKey = target.key
            selectedIssueRepNum = rm.repIndex
            activeSnippetStartRawMs = minOf(rm.phases.repStartMs - 300L, rm.momentMs - 800L).coerceAtLeast(0L)
            activeSnippetEndRawMs = maxOf(rm.phases.repEndMs, rm.momentMs) + 300L
            selectedRepClipNumber = rm.repIndex
            playingIssueSnippetMode = false
            videoSelectionNonce += 1
            currentFrameIdx = 0
            playbackSpeed = thresholds.ovlIssueSlowMoSpeed.toFloat()
            loopEnabled = true
            issuePauseAtRawMs = rm.momentMs
            issuePauseDoneThisLoop = false
            issueAutoPaused = false
            isPlaying = !isRobolectricTest
            // When playback isn't running, show the exact moment right away
            pendingIssueSeekRawMs = if (isRobolectricTest) rm.momentMs else null
            selectedTab = 2
        }
    }
    val clearSelectedIssue: () -> Unit = {
        selectedIssueKey = null
        selectedIssueRepNum = null
        issuePauseAtRawMs = null
        issueAutoPaused = false
    }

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
    // REP-AI-2: what the latest AI review said about the rep count, and whether it differs from the phone's.
    val aiRepFeedback = remember(reviewState.report?.rawJson, reviewState.report?.mode) {
        reviewState.report
            ?.takeIf { it.mode != "rules_only" }
            ?.let { RepCountReconciler.extractFeedbackFromRawJson(it.rawJson) }
    }
    val aiCountDiffers = SetAnalysisNotices.aiCountDiffers(countedReps.size, aiRepFeedback?.observedRepCount)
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
                reps = repInputs,
                userRpe = se.userRpe
            ),
            thresholds = thresholds
        )
    }

    LaunchedEffect(voiceCommandSource) {
        voiceCommandSource?.updateListeningState(false, VoiceCommandContextState.REVIEW)
    }
    val reviewLiftType = remember(reviewState.setEntity?.lift) {
        runCatching { LiftType.valueOf(reviewState.setEntity?.lift ?: "") }.getOrDefault(LiftType.DEADLIFT)
    }
    val effortAdvice = remember(setVbtSummary, displayUnits, thresholds) {
        setVbtSummary?.let { VbtPlainLanguage.effortAdvice(it, displayUnits, thresholds) }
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
        runCatching { LiftVariant.valueOf(reviewState.setEntity?.variant ?: "").fullName }
            .getOrDefault("")
    }
    // SEG-2 count-only fallback: reps were counted but nothing about them was measured
    val countOnlyReps = if (countedReps.isEmpty()) reviewState.setEntity?.countOnlyReps ?: 0 else 0
    val hasAiReview = reviewState.setEntity?.status == "analyzed" && reviewState.report?.mode != "rules_only"
    // FB-5: reps the AI review counted, listed when nothing was measured on the phone.
    val aiRepTimes = remember(reviewState.setEntity?.aiRepTimesJson) {
        SetAnalysisNotices.decodeRepTimes(reviewState.setEntity?.aiRepTimesJson)
    }
    val notMeasuredOnPhone = countedReps.isEmpty() &&
        reviewState.setEntity?.let {
            it.analysisSource != "MEASURED" && it.analysisSource != "PLATE_TRACKED"
        } == true
    val showAiRepList = notMeasuredOnPhone && aiRepTimes.isNotEmpty() &&
        reviewState.setEntity?.analysisSource == "AI_ESTIMATE"
    val friendlyStatusLabel = remember(
        reviewState.setEntity?.status,
        reviewState.report?.mode,
        reviewState.isAnalyzing,
        countedReps.size,
        countOnlyReps
    ) {
        when {
            reviewState.isAnalyzing -> "Analyzing…"
            reviewState.setEntity?.status == "queued" -> "Waiting for Wi-Fi (AI Queued)"
            countOnlyReps > 0 -> CountOnlyLabels.statusLabel(hasAiReview)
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
                // Tap the exercise name to correct the variation (e.g. Low Bar vs High Bar)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            enabled = reviewState.setEntity != null,
                            role = Role.Button,
                            onClickLabel = "Change variation"
                        ) { showVariationPicker = true }
                        .testTag("btn_change_variation")
                ) {
                    Text(
                        text = friendlyVariantName.ifBlank { friendlyLiftName },
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag("review_exercise_title")
                    )
                    Text(" ✎", fontSize = 15.sp, color = Color(0xFF64748B), maxLines = 1)
                }
            }
            Text(
                text = friendlyStatusLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    countOnlyReps > 0 && hasAiReview && reviewState.setEntity?.status != "queued" -> Color(0xFF00E676)
                    reviewState.setEntity?.status == "queued" || countedReps.isEmpty() -> Color(0xFFFFB300)
                    reviewState.setEntity?.status == "analyzed" && reviewState.report?.mode != "rules_only" -> Color(0xFF00E676)
                    else -> Color(0xFF38BDF8)
                },
                modifier = Modifier.testTag("review_set_status")
            )
        }

        // Set-at-a-glance header: timestamp + weight chip, one-line variant subtitle, and 3 big stat tiles a lifter can read in 1 second
        reviewState.setEntity?.takeIf { !fullscreenVideo }?.let { se ->
            val firstVel = countedReps.firstOrNull()?.meanVelocityMpS ?: 0.0
            val lastVel = countedReps.lastOrNull()?.meanVelocityMpS ?: 0.0
            val tsFormatted = formatWorkoutTimestamp(se.createdAt)
            OptionalPostSetWeightChipRow(
                timestampLabel = tsFormatted,
                currentLoad = se.load,
                currentUnits = se.units,
                onSaveLoad = onSaveLoad,
                defaultUnits = displayUnits,
                editRequestNonce = weightEditRequestNonce,
                rpeChipLabel = if (countedReps.isEmpty()) null else se.userRpe?.let { "${RpeScale.displayLabel(it)} ✎" } ?: "+ Rate RPE",
                onRpeChipClick = { rpePickerExpanded = !rpePickerExpanded }
            )
            Text(
                text = String.format(Locale.US, "%s • %.0fs set", friendlyLiftName, clipDurationSec),
                color = Color(0xFF94A3B8),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp).testTag("review_metrics_header")
            )
            // REP-AI-2 / REP-AI-3: a different AI count is always shown, for plate-measured sets too (the phone's
            // reps are kept; the AI's own note would contradict them, so the fixed sentence is used).
            val aiRepCountNote = SetAnalysisNotices.aiRepCountNote(
                analysisSource = se.analysisSource,
                countedReps = countedReps.size,
                aiObservedReps = aiRepFeedback?.observedRepCount,
                aiOwnNote = aiRepFeedback?.repCountNote
            )
            if (countedReps.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .then(if (countedReps.size >= 2) Modifier.testTag("review_speed_breakdown") else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ReviewStatTile(
                        label = "Reps",
                        value = "${countedReps.size}",
                        caption = if (countedReps.size == 1) "completed rep" else "completed",
                        accent = Color.White,
                        onClick = {
                            selectedTab = 1
                            pendingRepsScrollTarget = "top"
                        },
                        onClickLabel = "Show each rep",
                        modifier = Modifier.weight(1f).testTag("tile_review_reps")
                    )
                    ReviewStatTile(
                        label = "Avg bar speed",
                        value = String.format(Locale.US, "%.2f m/s", meanVel),
                        caption = if (countedReps.size >= 2) {
                            String.format(Locale.US, "1st %.2f → last %.2f", firstVel, lastVel)
                        } else {
                            "upward speed"
                        },
                        accent = Color(0xFF38BDF8),
                        onClick = {
                            selectedTab = 1
                            pendingRepsScrollTarget = "speed_table"
                        },
                        onClickLabel = "Show the rep speed table",
                        modifier = Modifier.weight(1f).testTag("tile_review_avg_speed")
                    )
                    if (countedReps.size >= 2) {
                        val fatigueColor = when {
                            velocityLossPct < thresholds.vbtLowFatigueSlowdownPct -> Color(0xFF00E676)
                            velocityLossPct < thresholds.velocityLossWarnFractionFor(reviewLiftType) * 100.0 -> Color(0xFF38BDF8)
                            velocityLossPct < thresholds.vbtVeryHighFatigueSlowdownPct -> Color(0xFFFFCA28)
                            else -> Color(0xFFFF7043)
                        }
                        ReviewStatTile(
                            label = "Slowdown",
                            value = String.format(Locale.US, "%.0f%%", velocityLossPct),
                            caption = "last vs fastest rep\n" +
                                VbtPlainLanguage.fatigueLabel(velocityLossPct, reviewLiftType, thresholds).lowercase(Locale.US),
                            accent = fatigueColor,
                            onClick = { showEffortSheet = true },
                            onClickLabel = "Show how hard this set was",
                            modifier = Modifier.weight(1f).testTag("tile_review_slowdown")
                        )
                    } else {
                        ReviewStatTile(
                            label = "Effort",
                            value = se.userRpe?.let { RpeScale.displayLabel(it) } ?: "Rate",
                            caption = "how hard was it?",
                            accent = Color(0xFF69F0AE),
                            onClick = { showEffortSheet = true },
                            onClickLabel = "Show how hard this set was",
                            modifier = Modifier.weight(1f).testTag("tile_review_effort")
                        )
                    }
                }
                if (!aiRepCountNote.isNullOrBlank()) {
                    Surface(
                        color = Color(0xFF0E2936),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Text(
                            // "Verified" would be wrong above a count the AI disagrees with.
                            text = if (aiCountDiffers) aiRepCountNote else "Rep count verified by AI video review: $aiRepCountNote",
                            color = Color(0xFFBAE6FD),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                .testTag("review_ai_rep_count_note")
                        )
                    }
                }
                // PLT-21: the plate was followed, but its rep count stood alone against body tracking and the AI review;
                // the reps shown are the body's, and the set says so.
                val plateCountNote = SetAnalysisNotices.plateCountNote(se.analysisSource, se.analysisReason, countedReps.size)
                if (plateCountNote != null) {
                    Surface(
                        color = Color(0xFF0E2936),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Text(
                            text = plateCountNote,
                            color = Color(0xFFBAE6FD),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                .testTag("review_plate_count_note")
                        )
                    }
                }
                // PLT-19: a plate-measured set whose bar travel is far from the lifter's other plate-measured sets
                // of the same lift and variation was probably measured from the wrong object. The numbers stay as
                // they are; the lifter is told, and can pick the plate by hand from here.
                val plateTravelNotice = remember(se, reviewState.reps, reviewState.otherPlateSetsTravelCm, thresholds) {
                    SetAnalysisNotices.plateTravelNotice(reviewState, thresholds)
                }
                if (plateTravelNotice != null) {
                    PlateTravelNoticeCard(
                        notice = plateTravelNotice,
                        canPickManually = !se.videoUri.isNullOrBlank() && thresholds.pltEnabled >= 0.5,
                        pickEnabled = !reviewState.isMeasuringPlate,
                        onPickManually = { showPlatePickerDialog = true },
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                if (rpePickerExpanded) {
                    Surface(
                        color = Color(0xFF14202E),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        RpeQuickPicker(
                            selectedRpe = se.userRpe,
                            onSelect = { value ->
                                onSaveRpe(value)
                                rpePickerExpanded = false
                            },
                            onDismiss = { rpePickerExpanded = false },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            } else if (countOnlyReps > 0) {
                CountOnlyRepsCard(
                    repCount = countOnlyReps,
                    liftType = reviewLiftType,
                    aiRepCountNote = aiRepCountNote,
                    modifier = Modifier.padding(bottom = 8.dp),
                    // With an AI estimate the card says where the count came from; a count the phone made
                    // itself keeps its lift-specific wording.
                    analysisSentence = SetAnalysisNotices.analysisSentence(se)
                        .takeIf {
                            se.analysisSource == "AI_ESTIMATE" ||
                                se.analysisReason == "SIZE_UNKNOWN" ||
                                se.analysisReason == "PLATE_EDGE_CLIPPED"
                        }
                )
            } else if (!aiRepCountNote.isNullOrBlank()) {
                Surface(
                    color = Color(0xFF0E2936),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Text(
                        text = aiRepCountNote,
                        color = Color(0xFFBAE6FD),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                            .testTag("review_ai_rep_count_note")
                    )
                }
            }
        }

        if (reviewState.report?.safetyFlag == true && !fullscreenVideo) {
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

        // FB-4, FB-7: how the set was analyzed, when it was not simply measured on the phone.
        reviewState.setEntity?.takeIf { !fullscreenVideo }?.let { analyzedSet ->
            SetAnalysisNoticeCard(
                set = analyzedSet,
                onUndoRelabel = { onUndoLiftRelabel(analyzedSet.id) },
                modifier = Modifier.padding(bottom = 8.dp),
                // The count card already says why nothing was measured.
                showAnalysisSentence = countOnlyReps == 0
            )
            // VAR-3 (M_VAR1): one-tap suggestion when a single AI review saw a different squat variation.
            val variantSuggestion = remember(analyzedSet.variant, analyzedSet.variantUserSelected, analyzedSet.aiSuggestedVariant) {
                SetAnalysisNotices.variantSuggestionNotice(analyzedSet)
            }
            if (variantSuggestion != null) {
                VariantSuggestionCard(
                    notice = variantSuggestion,
                    onAccept = { onChangeVariant(variantSuggestion.suggestedVariant) },
                    onDismiss = onDismissVariantSuggestion,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            // DPT-6 (M_DEPTH3): tell the lifter plainly when a front/rear squat camera angle prevents depth judgment.
            val rearDepthNote = remember(reviewLiftType, reviewCameraViewAngle, thresholds) {
                RepCardDepthTexts.rearViewDepthNote(reviewLiftType, reviewCameraViewAngle, thresholds.phoneMeasuresSquatDepth)
            }
            if (rearDepthNote != null) {
                Surface(
                    color = Color(0xFF0E2936),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Text(
                        text = rearDepthNote,
                        color = Color(0xFFBAE6FD),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                            .testTag("review_rear_view_depth_note")
                    )
                }
            }
        }

        // Simplified 3-tab IA: Coach (actionable) | Video | Details (rep stats + bar path for power users).
        // Internal indices: 0 = Coach, 2 = Video, 1 = Details › Reps & Speed, 3 = Details › Bar Path.
        val tabPosition = when (selectedTab) {
            0 -> 0
            2 -> 1
            else -> 2
        }
        PrimaryTabRow(selectedTabIndex = tabPosition) {
            Tab(
                selected = tabPosition == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Coach", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_debrief")
            )
            Tab(
                selected = tabPosition == 1,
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
                selected = tabPosition == 2,
                onClick = { if (selectedTab != 1 && selectedTab != 3) selectedTab = 1 },
                text = { Text("Details", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_reps")
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (selectedTab == 1 || selectedTab == 3) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Reps & Speed", fontSize = 12.sp, maxLines = 1, softWrap = false) },
                    modifier = Modifier.testTag("chip_details_reps")
                )
                FilterChip(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    label = { Text("Bar Path", fontSize = 12.sp, maxLines = 1, softWrap = false) },
                    modifier = Modifier.testTag("tab_bar_path")
                )
            }
        }

        // PLT-14..PLT-17: Available offline too — no API key required!
        val canMeasurePlateSpeed = reviewState.setEntity?.let { se ->
            countedReps.isEmpty() &&
                !se.videoUri.isNullOrBlank() &&
                thresholds.pltEnabled >= 0.5
        } == true

        if (showPlatePickerDialog) {
            val se = reviewState.setEntity
            if (se != null && !se.videoUri.isNullOrBlank()) {
                PlatePickerDialog(
                    videoPath = se.videoUri,
                    clipOriginRawMs = se.trimmedStartMs.coerceAtLeast(0L),
                    clipDurationMs = (se.trimmedEndMs - se.trimmedStartMs).coerceAtLeast(1_000L),
                    thresholds = thresholds,
                    onDismiss = { showPlatePickerDialog = false },
                    onConfirm = { box ->
                        showPlatePickerDialog = false
                        onMeasurePlateManually(se.id, box)
                    }
                )
            }
        }

        when (selectedTab) {
            0 -> Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val setEnt = reviewState.setEntity
                val aiReviewSetId = setEnt
                    ?.takeIf { hasApiKey && it.videoUri != null && reviewState.report?.mode == "rules_only" }
                    ?.id
                val failedReasonRaw = reviewState.report?.schemaFailedRawOutput
                val hasPriorAiFailure = aiReviewSetId != null && !failedReasonRaw.isNullOrBlank()

                // FRG-3 / FRG-10: camera follow & live-check notes live inside the scrollable Coach tab so
                // Video, Reps & Speed, and Bar Path keep full viewport height.
                if (setEnt?.analysisSource != "PLATE_TRACKED") {
                    cameraFollowScore?.let { follow ->
                        CameraFollowNote(score = follow, thresholds = thresholds)
                    }
                }
                liveCheckNote?.let { note ->
                    Text(
                        text = note,
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("review_live_checks_note")
                    )
                }

                if (canMeasurePlateSpeed) {
                    val targetId = setEnt?.id
                    if (targetId != null) {
                        MeasureBarSpeedCard(
                            isMeasuring = reviewState.isMeasuringPlate,
                            notice = reviewState.plateMeasureNotice,
                            onMeasure = { onMeasurePlateSpeed(targetId) },
                            onPickManually = { showPlatePickerDialog = true }
                        )
                    }
                }

                // Surface failed / timed-out / 503-busy AI review right at the top of the Coach tab (above the fold)
                if (aiReviewSetId != null && hasPriorAiFailure) {
                    AiVideoReviewBannerCard(
                        failedReasonRaw = failedReasonRaw,
                        isAnalyzing = reviewState.isAnalyzing,
                        onAnalyzeDeep = { onAnalyzeNow(aiReviewSetId) },
                        onQuickFlash = { onQuickFlashDebrief(aiReviewSetId) }
                    )
                }

                // Filming cue for count-only sets lives inside the scrollable Coach tab so tabs & retry stay above the fold
                if (countedReps.isEmpty() && countOnlyReps > 0 && setEnt != null) {
                    val clipStartRawMs = setEnt.trimmedStartMs
                    val clipEndRawMs = setEnt.trimmedEndMs.takeIf { it > clipStartRawMs }
                    val filmingCue by produceState<FilmingCue?>(
                        initialValue = null,
                        playbackFrames,
                        reviewLiftType,
                        nearSideForReview,
                        clipStartRawMs,
                        clipEndRawMs,
                        countOnlyReps,
                        setEnt.aiLifterBoxJson,
                        thresholds
                    ) {
                        value = withContext(Dispatchers.Default) {
                            val lifterBox = setEnt.aiLifterBoxJson?.let { raw ->
                                runCatching {
                                    json.decodeFromString(
                                        com.example.formcoach.core.gemini.LifterBoxDto.serializer(),
                                        raw
                                    )
                                }.getOrNull()?.takeIf { it.isUsable() }?.let {
                                    com.example.formcoach.core.overlay.NormalizedBox(it.left, it.top, it.right, it.bottom)
                                }
                            }
                            FilmingCueCalculator.compute(
                                frames = playbackFrames,
                                liftType = reviewLiftType,
                                nearSide = nearSideForReview,
                                windowStartMs = clipStartRawMs,
                                windowEndMs = clipEndRawMs,
                                countedReps = countOnlyReps,
                                thresholds = thresholds,
                                lifterBox = lifterBox
                            )
                        }
                    }
                    filmingCue?.let { cue ->
                        FilmingCueCard(
                            cue = cue,
                            videoFile = setEnt.videoUri?.let(::File),
                            videoStartOffsetRawMs = clipStartRawMs
                        )
                    }
                }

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
                        // S2S-3: how this set compares with the one before it, in the AI review's words
                        val comparison = remember(reviewState.report?.id, reviewState.report?.rawJson, reviewState.comparedWithSetRecordedAtMs) {
                            SetAnalysisNotices.comparisonLine(reviewState.report, reviewState.comparedWithSetRecordedAtMs)
                        }
                        if (comparison != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = comparison.label,
                                color = Color(0xFF94A3B8),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                modifier = Modifier.testTag("review_comparison_label")
                            )
                            Text(
                                text = comparison.sentence,
                                color = Color(0xFFE2E8F0),
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                modifier = Modifier.padding(top = 2.dp).testTag("review_comparison_text")
                            )
                        }
                        // ASK-1: Ask AI on the summary card too (once there is a review to ask about)
                        if (askAiState != null && reviewState.report != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            AskAiSection(
                                cardTag = AskAiCards.SUMMARY_TAG,
                                issueKey = AskAiCards.SUMMARY_KEY,
                                card = FollowUpCard(
                                    title = "Coach summary of the set",
                                    whatWasSeen = FaultDisplayNames.sanitizeUserText(rawSummary),
                                    whyItMatters = "",
                                    cue = "",
                                    drill = "",
                                    reps = emptyList(),
                                    measuredOnDevice = reviewState.report.mode == "rules_only"
                                ),
                                state = askAiState
                            )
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
                            if (askAiState != null && reviewState.report != null) {
                                AskAiSection(
                                    cardTag = AskAiCards.POSITIVES_TAG,
                                    issueKey = AskAiCards.POSITIVES_KEY,
                                    card = FollowUpCard(
                                        title = "What the lifter did well in the set",
                                        whatWasSeen = positives.joinToString(" "),
                                        whyItMatters = "",
                                        cue = "",
                                        drill = "",
                                        reps = emptyList(),
                                        measuredOnDevice = reviewState.report.mode == "rules_only"
                                    ),
                                    state = askAiState
                                )
                            }
                        }
                    }
                }

                // Focus For Next Set: numbered, plain-English action items right below What You Did Well
                if (focusItems.isNotEmpty() || cameraTipText != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF14202E)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().testTag("card_next_set_focus")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Focus For Next Set",
                                color = Color(0xFF38BDF8),
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                            focusItems.forEachIndexed { fIdx, item ->
                                val watchRepIdx = item.reps.firstOrNull()
                                val watchRepPts = watchRepIdx?.let { rIdx ->
                                    reviewState.reps.firstOrNull { it.repIndex == rIdx }?.let { re ->
                                        runCatching { json.decodeFromString(PhaseTimestamps.serializer(), re.phaseTimestampsJson) }.getOrNull()
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().testTag("focus_item_${fIdx + 1}"),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(22.dp)
                                            .background(Color(0xFF1E3A5F), CircleShape)
                                    ) {
                                        Text(
                                            text = "${fIdx + 1}",
                                            color = Color(0xFF7DD3FC),
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.sp
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.action,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            lineHeight = 20.sp
                                        )
                                        val itemContext = item.context
                                        if (!itemContext.isNullOrBlank()) {
                                            Text(
                                                text = itemContext,
                                                color = Color(0xFF94A3B8),
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                    if (watchRepPts != null && (setEnt?.videoUri != null || playbackFrames.isNotEmpty())) {
                                        TextButton(
                                            onClick = {
                                                val focusIssueId = item.issueIndex?.let { issues.getOrNull(it)?.id?.uppercase() }
                                                val focusTarget = focusIssueId?.let { fid -> videoIssueTargets.firstOrNull { it.faultId == fid } }
                                                if (focusTarget != null) {
                                                    // Annotated issue view: slow motion, paused at the exact moment
                                                    jumpToIssue(focusTarget.key, watchRepIdx)
                                                } else {
                                                    activeSnippetStartRawMs = (watchRepPts.repStartMs - 300L).coerceAtLeast(0L)
                                                    activeSnippetEndRawMs = watchRepPts.repEndMs + 300L
                                                    selectedRepClipNumber = watchRepIdx
                                                    playingIssueSnippetMode = item.issueIndex != null
                                                    val focusIssueIdx = item.issueIndex
                                                    if (focusIssueIdx != null && focusIssueIdx in overlaySpecs.indices) {
                                                        selectedOverlayIdx = focusIssueIdx
                                                    }
                                                    clearSelectedIssue()
                                                    videoSelectionNonce += 1
                                                    currentFrameIdx = 0
                                                    playbackSpeed = thresholds.ovlIssueSlowMoSpeed.toFloat()
                                                    loopEnabled = true
                                                    isPlaying = !isRobolectricTest
                                                    selectedTab = 2
                                                }
                                            },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                            modifier = Modifier.testTag("btn_focus_watch_${fIdx + 1}")
                                        ) {
                                            Text("▶ See it", color = Color(0xFF38BDF8), fontSize = 12.sp, maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            }
                            if (cameraTipText != null) {
                                HorizontalDivider(color = Color(0xFF243447))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top,
                                    modifier = Modifier.testTag("focus_camera_tip")
                                ) {
                                    Text("📷", fontSize = 14.sp)
                                    Text(
                                        text = "Camera tip: $cameraTipText",
                                        color = Color(0xFF80CBC4),
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                            if (askAiState != null && reviewState.report != null) {
                                AskAiSection(
                                    cardTag = AskAiCards.NEXT_FOCUS_TAG,
                                    issueKey = AskAiCards.NEXT_FOCUS_KEY,
                                    card = FollowUpCard(
                                        title = "Focus for the next set",
                                        whatWasSeen = (
                                            focusItems.mapIndexed { i, item ->
                                                "${i + 1}. ${item.action}" + (item.context?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
                                            } + listOfNotNull(cameraTipText?.let { "Camera tip: $it" })
                                        ).joinToString(" "),
                                        whyItMatters = "",
                                        cue = "",
                                        drill = "",
                                        reps = focusItems.flatMap { it.reps }.distinct().sorted(),
                                        measuredOnDevice = reviewState.report.mode == "rules_only"
                                    ),
                                    state = askAiState
                                )
                            }
                        }
                    }
                }

                // Effort: big-slowdown fatigue warning or "more in the tank" (tap for the full effort breakdown)
                effortAdvice?.let { adv ->
                    EffortAdviceCard(advice = adv, onOpenDetails = { showEffortSheet = true })
                }

                // Upgrade to AI video review in one tap when API key is present on an on-device set
                // (when a prior attempt failed, this card is promoted to the very top of the Coach tab above).
                if (aiReviewSetId != null && !hasPriorAiFailure) {
                    AiVideoReviewBannerCard(
                        failedReasonRaw = null,
                        isAnalyzing = reviewState.isAnalyzing,
                        onAnalyzeDeep = { onAnalyzeNow(aiReviewSetId) },
                        onQuickFlash = { onQuickFlashDebrief(aiReviewSetId) }
                    )
                }

                if (issues.isNotEmpty()) {
                    Column(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "See It On Your Video",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            modifier = Modifier.testTag("section_issue_breakdown")
                        )
                        Text(
                            text = "Freeze-frames from your set showing what to fix, with a slow-motion replay.",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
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

                    val issueMeasuredValue = if (issue.source == IssueSource.MEASURED || issue.source == IssueSource.BOTH) {
                        val normId = issue.id.trim().uppercase()
                        val matchingRepIds = if (issue.reps.isNotEmpty()) {
                            reviewState.reps.filter { it.repIndex in issue.reps }.map { it.id }.toSet()
                        } else {
                            emptySet()
                        }
                        val matchingFaults = reviewState.faults.filter { f ->
                            f.faultId.trim().equals(normId, ignoreCase = true) &&
                                (matchingRepIds.isEmpty() || f.repId in matchingRepIds)
                        }
                        FaultDisplayNames.consensusMeasuredValueForFault(normId, matchingFaults.map { it.measuredValue })
                    } else {
                        null
                    }
                    val humanTitle = FaultDisplayNames.directionalTitleFor(issue.id, issueMeasuredValue, issue.title)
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
                            playbackSpeed = thresholds.ovlIssueSlowMoSpeed.toFloat()
                            loopEnabled = true
                            isPlaying = !isRobolectricTest
                            if (idx in overlaySpecs.indices) selectedOverlayIdx = idx
                            val matchingTarget = videoIssueTargets.firstOrNull { it.faultId == issue.id.uppercase() }
                            if (matchingTarget != null) {
                                selectedIssueKey = matchingTarget.key
                                selectedIssueRepNum = issue.reps.firstOrNull()
                                issuePauseAtRawMs = matchingTarget.momentFor(issue.reps.firstOrNull())?.momentMs
                                issuePauseDoneThisLoop = false
                                issueAutoPaused = false
                            }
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
                                measuredValue = issueMeasuredValue,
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
                                    measuredValue = issueMeasuredValue,
                                    thresholds = thresholds,
                                    onWatchSlowMo = triggerWatchIssueSlowMo,
                                    // DPT-4: no depth picture while the phone does not measure squat depth
                                    drawingHiddenReason = FaultEvidenceCalculator.drawingHiddenReason(issue.id, setCameraViewAngle, thresholds)
                                )
                            }

                            Surface(
                                color = Color(0xFF064E3B),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Correction cue:", color = Color(0xFF69F0AE), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Text(
                                        text = cleanCue,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                }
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
                                        text = "▶ Watch $repNumbersLabel in Slow Motion ($clipDurationLabel)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }

                            // Progressive disclosure: "why it matters" + drill for lifters who want to learn more
                            val detailsOpen = (idx + 1) in expandedIssueDetails
                            if (cleanWhy.isNotBlank() || cleanDrill.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        expandedIssueDetails = if (detailsOpen) {
                                            expandedIssueDetails - (idx + 1)
                                        } else {
                                            expandedIssueDetails + (idx + 1)
                                        }
                                    },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                    modifier = Modifier.testTag("btn_issue_more_${idx + 1}")
                                ) {
                                    Text(
                                        text = if (detailsOpen) "Hide why it matters ▴" else "Why it matters & a drill to fix it ▾",
                                        color = Color(0xFF7DD3FC),
                                        fontSize = 12.sp
                                    )
                                }
                                if (detailsOpen) {
                                    if (cleanWhy.isNotBlank()) {
                                        Text("Why it matters: $cleanWhy", color = Color(0xFFD1D5DB), fontSize = 13.sp)
                                    }
                                    if (cleanDrill.isNotBlank()) {
                                        Text("Helpful drill: $cleanDrill", color = Color(0xFF80CBC4), fontSize = 13.sp)
                                    }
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

                            // ASK-1: Ask AI under every feedback card (AI-spotted and on-device alike)
                            if (askAiState != null) {
                                AskAiSection(
                                    cardNumber = idx + 1,
                                    issueKey = issue.id,
                                    card = FollowUpCard(
                                        title = humanTitle,
                                        whatWasSeen = cleanWhatISee,
                                        whyItMatters = cleanWhy,
                                        cue = cleanCue,
                                        drill = cleanDrill,
                                        reps = issue.reps,
                                        measuredOnDevice = issue.source == IssueSource.MEASURED
                                    ),
                                    state = askAiState
                                )
                            }
                        }
                    }
                }

                    if (reviewState.report != null) {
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

                        // Progressive disclosure: power-user tools & AI notes live behind a single "More options" row
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF161D26)),
                            modifier = Modifier.fillMaxWidth().testTag("card_set_tools")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 40.dp)
                                        .clickable { showSetTools = !showSetTools }
                                        .testTag("btn_toggle_set_tools"),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("More options", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Text("Set notes, personal baseline, AI notes & storage", color = Color(0xFF94A3B8), fontSize = 12.sp)
                                    }
                                    Text(if (showSetTools) "▴" else "▾", color = Color(0xFF94A3B8), fontSize = 16.sp)
                                }
                                if (showSetTools) {
                                    if (!reviewState.report.disagreementNotes.isNullOrBlank()) {
                                        Text(
                                            text = "Note from the AI video review: ${FaultDisplayNames.sanitizeUserText(reviewState.report.disagreementNotes)}",
                                            color = Color(0xFFFFCA28),
                                            fontSize = 12.sp,
                                            modifier = Modifier.testTag("review_disagreement_note")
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
                                            modifier = Modifier.testTag("txt_report_telemetry_footer")
                                        )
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

                                    // PLT-11 / PLT-17: Allow re-measuring any set from the barbell plate (offline-first, no API key required).
                                    // PLT-16: a plate-measured set is offered a re-measure when the phone had found its plate
                                    // by itself (measuring again looks for the plate afresh) or when the AI review counted
                                    // differently. A plate picked by hand or by the cloud locator has nothing to re-measure.
                                    val canRemeasureFromPlate = reviewState.setEntity?.let { se ->
                                        SetAnalysisNotices.offersPlateRemeasure(
                                            analysisSource = se.analysisSource,
                                            hasVideo = !se.videoUri.isNullOrBlank(),
                                            aiCountDiffers = aiCountDiffers,
                                            plateAnchorJson = se.aiPlateBoxJson,
                                            plateTrackingEnabled = thresholds.pltEnabled >= 0.5
                                        )
                                    } == true
                                    if (canRemeasureFromPlate) {
                                        val targetSetId = reviewState.setEntity?.id
                                        OutlinedButton(
                                            onClick = { if (targetSetId != null) onMeasurePlateSpeed(targetSetId) },
                                            enabled = !reviewState.isMeasuringPlate,
                                            modifier = Modifier.fillMaxWidth().testTag("btn_remeasure_from_plate")
                                        ) {
                                            Text(
                                                text = if (reviewState.isMeasuringPlate) {
                                                    "Measuring from barbell plate…"
                                                } else {
                                                    "Re-measure from Barbell Plate"
                                                },
                                                color = Color(0xFF00E5FF),
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        if (!reviewState.plateMeasureNotice.isNullOrBlank()) {
                                            Text(
                                                text = reviewState.plateMeasureNotice,
                                                color = Color(0xFFFFCA28),
                                                fontSize = 12.sp,
                                                modifier = Modifier.testTag("text_remeasure_plate_notice")
                                            )
                                        }
                                    }
                                    val canPickPlateManually = reviewState.setEntity?.let { se ->
                                        !se.videoUri.isNullOrBlank() && thresholds.pltEnabled >= 0.5
                                    } == true
                                    if (canPickPlateManually) {
                                        OutlinedButton(
                                            onClick = { showPlatePickerDialog = true },
                                            enabled = !reviewState.isMeasuringPlate,
                                            modifier = Modifier.fillMaxWidth().testTag("btn_pick_plate_manually_tools")
                                        ) {
                                            Text(
                                                text = "Pick Barbell Plate Manually (Offline)",
                                                color = Color(0xFFCBD5E1),
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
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
                        }
                    }
            }

            1 -> {
                val bestRepSpeedForBars = countedReps.maxOfOrNull { it.meanVelocityMpS } ?: 0.0
                val footerIndex = 1 +
                    (if (canMeasurePlateSpeed) 1 else 0) +
                    (if (notMeasuredOnPhone) 1 else 0) +
                    (if (showAiRepList) aiRepTimes.size else 0) +
                    reviewState.reps.size
                LaunchedEffect(pendingRepsScrollTarget, selectedTab, reviewState.reps.size) {
                    when (pendingRepsScrollTarget) {
                        "top" -> repsListState.animateScrollToItem(0)
                        // The rep speed table is the footer item right after the rep cards
                        "speed_table" -> repsListState.animateScrollToItem(footerIndex)
                    }
                    pendingRepsScrollTarget = null
                }
                LazyColumn(
                    state = repsListState,
                    modifier = Modifier.weight(1f).testTag("reps_lazy_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "reps_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Your Reps",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                                // CUE-10: shown only when a cue's audio actually played during this set
                                val spokenCueCount = reviewState.cueLogs.count { it.spoken }
                                if (spokenCueCount > 0) {
                                    OutlinedButton(
                                        onClick = { showWhyDialog = true },
                                        modifier = Modifier.testTag("btn_why_cue_log")
                                    ) {
                                        Text("Voice Cues ($spokenCueCount)", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                            Text(
                                text = "Each bar shows how fast you drove the weight up. ★ = fastest rep. Bars getting shorter = you were tiring.",
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp
                            )
                        }
                    }
                    if (canMeasurePlateSpeed) {
                        val targetId = reviewState.setEntity?.id
                        item(key = "measure_plate_speed_reps") {
                            if (targetId != null) {
                                MeasureBarSpeedCard(
                                    isMeasuring = reviewState.isMeasuringPlate,
                                    notice = reviewState.plateMeasureNotice,
                                    onMeasure = { onMeasurePlateSpeed(targetId) },
                                    onPickManually = { showPlatePickerDialog = true }
                                )
                            }
                        }
                    }
                    if (notMeasuredOnPhone) {
                        item { NotMeasuredNote("Bar speed") }
                    }
                    if (showAiRepList) {
                        val clipStartMs = reviewState.setEntity?.trimmedStartMs ?: 0L
                        items(aiRepTimes.size) { idx ->
                            val aiRep = aiRepTimes[idx]
                            AiEstimatedRepRow(
                                number = idx + 1,
                                startInClipMs = aiRep.startMs - clipStartMs,
                                endInClipMs = aiRep.endMs - clipStartMs,
                                onWatch = {
                                    activeSnippetStartRawMs = (aiRep.startMs - 300L).coerceAtLeast(0L)
                                    activeSnippetEndRawMs = aiRep.endMs + 300L
                                    selectedRepClipNumber = idx + 1
                                    playingIssueSnippetMode = false
                                    videoSelectionNonce += 1
                                    currentFrameIdx = 0
                                    playbackSpeed = 1.0f
                                    loopEnabled = true
                                    isPlaying = !isRobolectricTest
                                    selectedTab = 2
                                }
                            )
                        }
                    }
                    items(reviewState.reps) { rep ->
                        val durations = runCatching {
                            json.decodeFromString(KinematicRepDurationsSec.serializer(), rep.durationsJson)
                        }.getOrNull()
                        val faultIds = runCatching {
                            json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
                        }.getOrDefault(emptyList())
                        val repFaultList = faultsByRepId[rep.id].orEmpty()
                        val humanFaultNames = faultIds.map { id ->
                            val measured = repFaultList.firstOrNull { it.faultId.equals(id, ignoreCase = true) }?.measuredValue
                            FaultDisplayNames.shortLabelForFaultId(id, measured)
                        }
                        // DPT-2 / M_CUE2: a squat rep whose depth, heels, or lockout the phone did not measure says so
                        // and is not called clean.
                        val storedNotEval = runCatching {
                            json.decodeFromString(ListSerializer(String.serializer()), rep.notEvaluatedJson)
                        }.getOrDefault(emptyList())
                        val depthNotMeasured = rep.counted && SquatDepthNotMeasured.appliesToStored(storedNotEval)
                        val heelsNotMeasured = rep.counted && SquatHeelsNotMeasured.appliesToStored(storedNotEval)
                        val lockoutNotMeasured = rep.counted && SquatLockoutNotMeasured.appliesToStored(storedNotEval)
                        val countedFromTop = rep.counted && RulesEngine.COUNTED_FROM_TOP_STORED_ENTRY in storedNotEval
                        val anyCheckNotMeasured = depthNotMeasured || heelsNotMeasured || lockoutNotMeasured || countedFromTop
                        val isFrontOrRearForRep = reviewCameraViewAngle == CameraViewAngle.FRONT_REAR
                        val heelsAndLockoutLine = RepCardDepthTexts.heelsAndLockoutLine(
                            heelsNotMeasured = heelsNotMeasured,
                            lockoutNotMeasured = lockoutNotMeasured,
                            repIndex = rep.repIndex,
                            hasRealAiReview = hasRealAiReview,
                            isFrontOrRearView = isFrontOrRearForRep,
                            aiHeelsFlaggedReps = aiHeelsFlaggedRepIndices,
                            aiLockoutFlaggedReps = aiLockoutFlaggedRepIndices
                        )
                        // CUE-10: the rep card only quotes a cue that was actually spoken during the set
                        val matchingCue = reviewState.cueLogs.firstOrNull { log ->
                            log.spoken && (
                                log.triggerValues.contains("rep=${rep.repIndex}") ||
                                    (faultIds.isNotEmpty() && log.faultIdOrEvent in faultIds)
                                )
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
                                    text = when {
                                        humanFaultNames.isNotEmpty() -> "⚠ ${humanFaultNames.joinToString(", ")}"
                                        anyCheckNotMeasured -> RepCardDepthTexts.NO_FLAGS
                                        else -> "✓ Clean rep"
                                    },
                                    color = when {
                                        humanFaultNames.isNotEmpty() -> Color(0xFFFFB300)
                                        anyCheckNotMeasured -> Color(0xFFCBD5E1)
                                        else -> Color(0xFF00E676)
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("rep_flags_${rep.repIndex}")
                                )
                                val repDepthLine = RepCardDepthTexts.depthLineForRep(
                                    depthNotMeasuredOnPhone = depthNotMeasured,
                                    repIndex = rep.repIndex,
                                    aiDepthHighRepIndices = aiDepthHighRepIndices,
                                    isFrontOrRearView = isFrontOrRearForRep,
                                    hasRealAiReview = hasRealAiReview
                                )
                                if (repDepthLine != null) {
                                    val isAiHigh = repDepthLine == RepCardDepthTexts.DEPTH_HIGH_AI_REVIEW
                                    Text(
                                        text = repDepthLine,
                                        color = if (isAiHigh) Color(0xFFFFB300) else Color(0xFF94A3B8),
                                        fontSize = 12.sp,
                                        fontWeight = if (isAiHigh) FontWeight.SemiBold else FontWeight.Normal,
                                        modifier = Modifier.testTag(
                                            if (isAiHigh) "rep_depth_ai_high_${rep.repIndex}" else "rep_depth_not_measured_${rep.repIndex}"
                                        )
                                    )
                                }
                                if (heelsAndLockoutLine != null) {
                                    Text(
                                        text = heelsAndLockoutLine,
                                        color = Color(0xFF94A3B8),
                                        fontSize = 12.sp,
                                        modifier = Modifier.testTag("rep_checks_not_measured_${rep.repIndex}")
                                    )
                                }
                                if (rep.counted && bestRepSpeedForBars > 0.01) {
                                    val speedFrac = (rep.meanVelocityMpS / bestRepSpeedForBars).toFloat().coerceIn(0.05f, 1f)
                                    val isFastest = rep.meanVelocityMpS >= bestRepSpeedForBars - 1e-6
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(8.dp)
                                                .background(Color(0xFF0F172A), RoundedCornerShape(4.dp))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(speedFrac)
                                                    .height(8.dp)
                                                    .background(
                                                        if (isFastest) Color(0xFF00E676) else Color(0xFF38BDF8),
                                                        RoundedCornerShape(4.dp)
                                                    )
                                            )
                                        }
                                        Text(
                                            text = String.format(Locale.US, "%.2f m/s%s", rep.meanVelocityMpS, if (isFastest) " ★" else ""),
                                            color = if (isFastest) Color(0xFF00E676) else Color(0xFFE2E8F0),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                                Text(
                                    text = buildString {
                                        append(String.format(Locale.US, "%.0f cm bar travel", rep.romCm))
                                        if (durations != null) {
                                            append(String.format(Locale.US, " • %.1fs down • %.1fs up", durations.eccentricSec, durations.concentricSec))
                                        }
                                        append(String.format(Locale.US, " • %.1f cm drift", rep.maxBarDeviationCm))
                                    },
                                    color = Color(0xFF7C8A9C),
                                    fontSize = 11.sp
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
                // Scrub markers at each issue's exact moment (labeled "R3", tap to jump there)
                val issueMarkers: List<Triple<Int, String, Int>> = remember(displayedPlaybackFrames, videoIssueTargets) {
                    if (displayedPlaybackFrames.isEmpty()) {
                        emptyList()
                    } else {
                        videoIssueTargets.flatMap { t ->
                            t.reps.mapNotNull { rm ->
                                val nearestIdx = displayedPlaybackFrames.indices.minByOrNull { i ->
                                    kotlin.math.abs(displayedPlaybackFrames[i].timestampMs - rm.momentMs)
                                } ?: return@mapNotNull null
                                if (kotlin.math.abs(displayedPlaybackFrames[nearestIdx].timestampMs - rm.momentMs) <= 400L) {
                                    Triple(nearestIdx, t.key, rm.repIndex)
                                } else {
                                    null
                                }
                            }
                        }.sortedBy { it.first }
                    }
                }
                val faultFrameIndices: List<Pair<Int, String>> = issueMarkers.map { (idx, key, _) ->
                    idx to (videoIssueTargets.firstOrNull { it.key == key }?.faultId ?: key)
                }
                // Phase ring follows the playing frame (setup / down / bottom / up / top)
                val playbackPhase: RepPhase = remember(curFrame, currentSegRepForFrame, liftType) {
                    val ts = curFrame?.timestampMs
                    val pts = currentSegRepForFrame?.phaseTimestamps
                    if (ts == null || pts == null) {
                        RepPhase.SETUP
                    } else if (liftType == LiftType.BACK_SQUAT || liftType == LiftType.BENCH_PRESS) {
                        val bottom = pts.bottomMs ?: pts.midPointMs
                        when {
                            ts < pts.eccentricStartMs -> RepPhase.SETUP
                            ts < bottom -> RepPhase.ECCENTRIC
                            ts < pts.concentricStartMs -> RepPhase.BOTTOM
                            ts <= pts.lockoutMs -> RepPhase.CONCENTRIC
                            else -> RepPhase.LOCKOUT
                        }
                    } else {
                        when {
                            ts < pts.concentricStartMs -> RepPhase.SETUP
                            ts <= pts.lockoutMs -> RepPhase.CONCENTRIC
                            ts < pts.eccentricStartMs -> RepPhase.LOCKOUT
                            else -> RepPhase.ECCENTRIC
                        }
                    }
                }
                // Camera angle of this set (same detector the rules use) so drawings follow the rules' view routing
                val reviewViewAngle = remember(playbackFrames, thresholds) {
                    SquatVariantClassifier.dominantViewAngle(playbackFrames.filter { it.numPosesDetected > 0 }, thresholds)
                }
                val selectedIssueTarget = videoIssueTargets.firstOrNull { it.key == selectedIssueKey }
                val selectedIssueMoment = selectedIssueTarget?.momentFor(selectedIssueRepNum)
                val issueAnnotation = remember(curFrame, selectedIssueTarget, selectedIssueMoment, playbackFrames, nearSideForReview, thresholds, reviewViewAngle) {
                    if (selectedIssueTarget == null || selectedIssueMoment == null) {
                        null
                    } else {
                        val ph = selectedIssueMoment.phases
                        val repFrames = playbackFrames.filter { it.timestampMs in (ph.repStartMs - 1_500L)..(ph.repEndMs + 300L) }
                        val built = RepAnnotationBuilder.build(
                            faultId = selectedIssueTarget.faultId,
                            repFrames = repFrames,
                            phases = ph,
                            currentFrame = curFrame,
                            faultMomentMs = selectedIssueMoment.momentMs,
                            nearSide = nearSideForReview,
                            scalePxPerCm = reviewState.setEntity?.scalePxPerCm ?: 3.5,
                            thresholds = thresholds,
                            measuredValue = selectedIssueMoment.measuredValue,
                            thresholdUsed = selectedIssueMoment.thresholdUsed,
                            cameraViewAngle = reviewViewAngle
                        )
                        if (selectedIssueTarget.fromAiReview) {
                            // Spotted by the AI review: still draw what the lifter's own joints did at that point (when
                            // the issue has a drawing), labeled as AI-spotted; numbers are measured, not the AI's.
                            val aiIssue = issues.firstOrNull { it.id.uppercase() == selectedIssueTarget.faultId }
                            val aiCue = aiIssue?.correctionCue?.let { FaultDisplayNames.sanitizeUserText(it) }?.takeIf { it.isNotBlank() }
                            val usableAiCue = aiCue?.takeIf { !FaultDisplayNames.isSymptomOnlyCue(it, selectedIssueTarget.faultId) }
                            val isDirectionalFault = selectedIssueTarget.faultId in setOf("DL-1", "OP-3", "SQ-11", "BP-8", "OP-8")
                            val resolvedAiCue = if (usableAiCue != null && (isDirectionalFault || FaultDisplayNames.hasExplicitSide(usableAiCue))) {
                                FaultDisplayNames.directionalCueFor(selectedIssueTarget.faultId, null, usableAiCue)
                            } else {
                                built.cue ?: usableAiCue
                            }
                            built.copy(
                                title = selectedIssueTarget.title,
                                cue = resolvedAiCue,
                                isVisualOnly = true
                            )
                        } else {
                            built
                        }
                    }
                }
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
                // Auto-pause at the selected issue's exact moment, then resume (and pause again on the next loop)
                val curFrameTs = curFrame?.timestampMs
                LaunchedEffect(curFrameTs, issuePauseAtRawMs) {
                    val target = issuePauseAtRawMs ?: return@LaunchedEffect
                    val ts = curFrameTs ?: return@LaunchedEffect
                    if (ts < target - 400L) {
                        issuePauseDoneThisLoop = false
                    } else if (isPlaying && !issuePauseDoneThisLoop && ts >= target - 20L) {
                        issuePauseDoneThisLoop = true
                        isPlaying = false
                        issueAutoPaused = true
                        val idx = displayedPlaybackFrames.indices.minByOrNull { i ->
                            kotlin.math.abs(displayedPlaybackFrames[i].timestampMs - target)
                        }
                        if (idx != null) {
                            currentFrameIdx = idx
                            externalSeekOffsetMs = (displayedPlaybackFrames[idx].timestampMs - snippetOffsetRawMs).coerceAtLeast(0L)
                            externalSeekNonce += 1
                        }
                        issueAutoPauseNonce += 1
                    }
                }
                LaunchedEffect(issueAutoPauseNonce) {
                    if (issueAutoPauseNonce > 0) {
                        delay((thresholds.ovlIssuePauseSec * 1000.0).toLong().milliseconds)
                        if (issueAutoPaused && issuePauseAtRawMs != null) {
                            issueAutoPaused = false
                            isPlaying = true
                        }
                    }
                }
                // Paused / no playback: show the selected issue's exact moment immediately
                LaunchedEffect(pendingIssueSeekRawMs, displayedPlaybackFrames) {
                    val target = pendingIssueSeekRawMs ?: return@LaunchedEffect
                    if (displayedPlaybackFrames.isNotEmpty()) {
                        val idx = displayedPlaybackFrames.indices.minByOrNull { i ->
                            kotlin.math.abs(displayedPlaybackFrames[i].timestampMs - target)
                        }
                        if (idx != null) {
                            currentFrameIdx = idx
                            externalSeekOffsetMs = (displayedPlaybackFrames[idx].timestampMs - snippetOffsetRawMs).coerceAtLeast(0L)
                            externalSeekNonce += 1
                        }
                        pendingIssueSeekRawMs = null
                    }
                }

                val issueRepIndices = remember(videoIssueTargets) {
                    videoIssueTargets.flatMap { t -> t.reps.map { it.repIndex } }.toSet()
                }
                val currentClipLabel = when {
                    selectedIssueMoment != null -> "Rep ${selectedIssueMoment.repIndex} • Form Check"
                    selectedRepClipNumber != null -> "Rep $selectedRepClipNumber"
                    else -> "Full Set"
                }
                val clipStartTsMs = displayedPlaybackFrames.firstOrNull()?.timestampMs
                val clipEndTsMs = displayedPlaybackFrames.lastOrNull()?.timestampMs
                val clipElapsedMs = if (curFrame != null && clipStartTsMs != null) {
                    (curFrame.timestampMs - clipStartTsMs).coerceAtLeast(0L)
                } else null
                val clipDurationMs = if (clipStartTsMs != null && clipEndTsMs != null) {
                    (clipEndTsMs - clipStartTsMs).coerceAtLeast(0L)
                } else null

                OutlinedButton(
                    onClick = { videoFullscreenRequested = !videoFullscreenRequested },
                    modifier = Modifier.testTag("btn_video_fullscreen")
                ) {
                    Text(if (fullscreenVideo) "Exit full screen" else "⛶ Full screen", maxLines = 1, softWrap = false)
                }
                SnippetVideoPlayer(
                    videoFile = activeSnippetFile,
                    currentFrame = curFrame,
                    recentFramesForTrail = displayedPlaybackFrames.take((currentFrameIdx + 1).coerceAtLeast(1)),
                    liftType = liftType,
                    nearSide = nearSideForReview,
                    scalePxPerCm = reviewState.setEntity?.scalePxPerCm ?: 3.5,
                    countedRepCount = countedReps.size,
                    currentPhase = playbackPhase,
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
                    issueChips = videoIssueTargets.map { it.chip() },
                    selectedIssueKey = selectedIssueKey,
                    onSelectIssue = { key ->
                        if (key == selectedIssueKey) clearSelectedIssue() else jumpToIssue(key, null)
                    },
                    issueRepOptions = selectedIssueTarget?.reps?.map { it.repIndex }.orEmpty(),
                    selectedIssueRep = selectedIssueMoment?.repIndex,
                    onSelectIssueRep = { repNum -> selectedIssueKey?.let { key -> jumpToIssue(key, repNum) } },
                    annotation = issueAnnotation,
                    liftVariant = liftVariant,
                    squatDepthMode = appSettings.squatDepthMode,
                    referenceGhostSpec = liveGhostSpec,
                    hasReferenceGhostAvailable = reviewState.referenceGhostSequence != null,
                    onTogglePlayPause = {
                        issueAutoPaused = false
                        isPlaying = !isPlaying
                    },
                    videoHeight = if (fullscreenVideo) {
                        (LocalConfiguration.current.screenHeightDp - 250).coerceAtLeast(320).dp
                    } else {
                        320.dp
                    },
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
                    playerControlsSlot = {
                        PlaybackOverlayControls(
                            currentFrameIndex = currentFrameIdx,
                            totalFrames = displayedPlaybackFrames.size.coerceAtLeast(1),
                            currentFrame = curFrame,
                            nearSide = nearSideForReview,
                            playbackSpeed = playbackSpeed,
                            faultFrameIndices = faultFrameIndices,
                            faultMarkerLabels = issueMarkers.map { "R${it.third}" },
                            onMarkerTap = { i -> issueMarkers.getOrNull(i)?.let { (_, key, repNum) -> jumpToIssue(key, repNum) } },
                            thresholds = thresholds,
                            isPlaying = isPlaying,
                            loopEnabled = loopEnabled,
                            onTogglePlay = {
                                issueAutoPaused = false
                                isPlaying = !isPlaying
                            },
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
                            onSelectSpeed = { playbackSpeed = it },
                            currentClipLabel = currentClipLabel,
                            clipElapsedMs = clipElapsedMs,
                            clipDurationMs = clipDurationMs
                        )
                    },
                    repClipsSlot = {
                        if (countedReps.isNotEmpty()) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF161E29)),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, Color(0xFF233042)),
                                modifier = Modifier.fillMaxWidth().testTag("card_video_rep_clips")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Clips & Reps",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${countedReps.size} ${if (countedReps.size == 1) "rep" else "reps"} • tap to loop",
                                            color = Color(0xFF94A3B8),
                                            fontSize = 11.sp
                                        )
                                    }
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
                                                clearSelectedIssue()
                                                videoSelectionNonce += 1
                                                currentFrameIdx = 0
                                                isPlaying = !isRobolectricTest
                                            },
                                            label = { Text("Full Set", fontSize = 12.sp, maxLines = 1, softWrap = false) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFF1E3A5F),
                                                selectedLabelColor = Color.White,
                                                containerColor = Color(0xFF0F172A),
                                                labelColor = Color(0xFFCBD5E1)
                                            ),
                                            modifier = Modifier.testTag("chip_video_rep_all")
                                        )
                                        for (rep in countedReps) {
                                            val pts = runCatching {
                                                json.decodeFromString(PhaseTimestamps.serializer(), rep.phaseTimestampsJson)
                                            }.getOrNull()
                                            val hasIssueOnRep = rep.repIndex in issueRepIndices
                                            FilterChip(
                                                selected = selectedRepClipNumber == rep.repIndex && !playingIssueSnippetMode && selectedIssueKey == null,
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
                                                    clearSelectedIssue()
                                                    videoSelectionNonce += 1
                                                    currentFrameIdx = 0
                                                    loopEnabled = true
                                                    isPlaying = !isRobolectricTest
                                                },
                                                label = {
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text("Rep ${rep.repIndex}", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                                        if (hasIssueOnRep) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(6.dp)
                                                                    .clip(CircleShape)
                                                                    .background(Color(0xFFFFCA28))
                                                            )
                                                        }
                                                    }
                                                },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = Color(0xFF1E3A5F),
                                                    selectedLabelColor = Color.White,
                                                    containerColor = Color(0xFF0F172A),
                                                    labelColor = Color(0xFFCBD5E1)
                                                ),
                                                modifier = Modifier.testTag("chip_video_rep_${rep.repIndex}")
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            3 -> if (notMeasuredOnPhone) {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (canMeasurePlateSpeed) {
                        reviewState.setEntity?.id?.let { targetId ->
                            MeasureBarSpeedCard(
                                isMeasuring = reviewState.isMeasuringPlate,
                                notice = reviewState.plateMeasureNotice,
                                onMeasure = { onMeasurePlateSpeed(targetId) },
                                onPickManually = { showPlatePickerDialog = true }
                            )
                        }
                    }
                    NotMeasuredNote("Bar path")
                }
            } else BarPathComparisonTab(
                reps = reviewState.reps,
                referenceStillJpeg = reviewState.processedBundle?.phaseStills?.firstOrNull()?.jpegBytes,
                liftType = runCatching { LiftType.valueOf(reviewState.setEntity?.lift ?: "") }.getOrNull(),
                thresholds = thresholds,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        if (!fullscreenVideo) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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

    val variationSet = reviewState.setEntity
    if (showVariationPicker && variationSet != null) {
        ChangeVariationSheet(
            liftType = reviewLiftType,
            currentVariant = runCatching { LiftVariant.valueOf(variationSet.variant) }.getOrNull(),
            onPick = { v ->
                showVariationPicker = false
                if (v.name != variationSet.variant || !variationSet.variantUserSelected) onChangeVariant(v)
            },
            onDismiss = { showVariationPicker = false }
        )
    }

    val effortSummaryForSheet = setVbtSummary
    if (showEffortSheet && effortSummaryForSheet != null && effortSummaryForSheet.countedRepCount > 0) {
        val sheetState = remember(effortSummaryForSheet, variantHistory, displayUnits, thresholds, friendlyVariantName) {
            buildEffortSheetState(
                exerciseName = friendlyVariantName.ifBlank { friendlyLiftName },
                summary = effortSummaryForSheet,
                variantHistory = variantHistory,
                displayUnits = displayUnits,
                thresholds = thresholds
            )
        }
        EffortDetailsSheet(
            state = sheetState,
            onSelectRpe = { value -> onSaveRpe(value) },
            onAddWeight = {
                showEffortSheet = false
                weightEditRequestNonce += 1
            },
            onDismiss = { showEffortSheet = false }
        )
    }

    if (showWhyDialog) {
        AlertDialog(
            onDismissRequest = { showWhyDialog = false },
            title = { Text("Voice Cues During This Set") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    // CUE-10: lifters see only cues whose audio actually played; developer mode lists every logged cue
                    val shownCueLogs = if (appSettings.developerModeEnabled) {
                        reviewState.cueLogs
                    } else {
                        reviewState.cueLogs.filter { it.spoken }
                    }
                    if (shownCueLogs.isEmpty()) {
                        Text("No live voice cues were spoken during this set.")
                    } else {
                        for (log in shownCueLogs) {
                            val loggedMeasured = FaultDisplayNames.parseMeasuredValueFromTriggerValues(log.triggerValues)
                            val label = FaultDisplayNames.shortLabelForFaultId(log.faultIdOrEvent, loggedMeasured)
                            val statusLabel = if (log.spoken) "Spoken aloud" else "Not spoken"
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
 * GEM-4 / GEM-5 / GEM-18: Actionable banner for running or retrying AI video review without exposing
 * internal model identifiers or raw exception text. When a prior call hit HTTP 503/429 high demand,
 * offers both Deep Retry and a 1-tap Quick AI (Flash) option.
 */
@Composable
private fun AiVideoReviewBannerCard(
    failedReasonRaw: String?,
    isAnalyzing: Boolean,
    onAnalyzeDeep: () -> Unit,
    onQuickFlash: () -> Unit
) {
    val hasPriorFailure = !failedReasonRaw.isNullOrBlank()
    val wasServiceBusy = failedReasonRaw?.let { raw ->
        raw.contains("HTTP 503", ignoreCase = true) ||
            raw.contains("HTTP 429", ignoreCase = true) ||
            raw.contains("high demand", ignoreCase = true) ||
            raw.contains("UNAVAILABLE", ignoreCase = true) ||
            raw.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
            raw.contains("rate_limited", ignoreCase = true)
    } == true
    val wasTimeout = !wasServiceBusy && failedReasonRaw?.let { raw ->
        raw.contains("timeout", ignoreCase = true) ||
            raw.contains("timed out", ignoreCase = true) ||
            raw.contains("SocketTimeoutException", ignoreCase = true)
    } == true
    val cardBg = if (hasPriorFailure) Color(0xFF2B2214) else Color(0xFF1A283B)
    val cardBorder = if (hasPriorFailure) BorderStroke(1.dp, Color(0xFFFFCA28).copy(alpha = 0.6f)) else null
    val titleText = when {
        wasServiceBusy -> "AI Service Busy"
        wasTimeout -> "AI Video Review Timed Out"
        hasPriorFailure -> "AI Video Review Couldn't Finish"
        else -> "AI Video Review Ready"
    }
    val subtitleText = when {
        wasServiceBusy -> "Gemini is experiencing high demand right now. Tap Retry, or use Quick AI for a faster review."
        wasTimeout -> "Video upload or analysis took too long. Tap Retry to run AI video review again."
        hasPriorFailure -> "Something interrupted AI video review for this set. Tap Retry to try again."
        else -> "Send your set video to Gemini for deeper visual form coaching."
    }
    val primaryButtonText = when {
        isAnalyzing -> "Analyzing…"
        hasPriorFailure -> "Retry"
        else -> "Analyze Video"
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = cardBorder,
        modifier = Modifier.fillMaxWidth().testTag("card_run_carbon_review")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = titleText,
                        color = if (hasPriorFailure) Color(0xFFFFE082) else Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = subtitleText,
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                }
                if (!wasServiceBusy) {
                    Button(
                        onClick = onAnalyzeDeep,
                        enabled = !isAnalyzing,
                        modifier = Modifier.testTag("btn_run_carbon_review")
                    ) {
                        Text(primaryButtonText, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (wasServiceBusy) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onAnalyzeDeep,
                        enabled = !isAnalyzing,
                        modifier = Modifier.weight(1f).testTag("btn_run_carbon_review")
                    ) {
                        Text(primaryButtonText, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onQuickFlash,
                        enabled = !isAnalyzing,
                        modifier = Modifier.weight(1f).testTag("btn_quick_flash_retry")
                    ) {
                        Text("Quick AI", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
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
    coachingReportsBySetId: Map<Long, SetCoachingReportInput> = emptyMap(),
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    repCountsBySetId: Map<Long, Int> = emptyMap(),
    setSummariesBySetId: Map<Long, com.example.formcoach.core.trends.SetVbtAndTechniqueSummary> = emptyMap(),
    summariesBySetId: Map<Long, String> = emptyMap(),
    aiRetryNeededSetIds: Set<Long> = emptySet(),
    onSelectSet: (Long) -> Unit,
    onWatchSetVideo: (Long) -> Unit = onSelectSet,
    onDeleteSet: (Long) -> Unit = {},
    defaultUnits: LoadUnits = LoadUnits.LB
) {
    var selectedViewMode by rememberSaveable { mutableStateOf("SETS") }
    var selectedLiftFilter by rememberSaveable { mutableStateOf("ALL") }
    var selectedDateRangeName by rememberSaveable { mutableStateOf(TrendDateRange.ALL_TIME.name) }
    var minLoadText by rememberSaveable { mutableStateOf("") }
    var maxLoadText by rememberSaveable { mutableStateOf("") }
    var filterUnitsName by rememberSaveable(defaultUnits) { mutableStateOf(defaultUnits.name) }
    var pendingDeleteSet by remember { mutableStateOf<SetEntity?>(null) }

    val selectedDateRange = runCatching { TrendDateRange.valueOf(selectedDateRangeName) }
        .getOrDefault(TrendDateRange.ALL_TIME)
    val filterUnits = runCatching { LoadUnits.valueOf(filterUnitsName) }.getOrDefault(defaultUnits)
    val selectedLiftEnum = if (selectedLiftFilter == "ALL") null else runCatching { LiftType.valueOf(selectedLiftFilter) }.getOrNull()
    // Variation tabs (e.g. High Bar vs SSB Box Squat): bar speeds of different variations are not comparable,
    // so each variation gets its own Trends & VBT scope. Options are newest-first with set counts.
    val variantOptions: List<Pair<LiftVariant, Int>> = remember(sets, selectedLiftEnum) {
        if (selectedLiftEnum == null) {
            emptyList()
        } else {
            sets.asSequence()
                .filter { it.lift.equals(selectedLiftEnum.name, ignoreCase = true) }
                .sortedByDescending { it.createdAt }
                .mapNotNull { s -> runCatching { LiftVariant.valueOf(s.variant) }.getOrNull() }
                .groupingBy { it }
                .eachCount()
                .entries
                .map { it.key to it.value }
        }
    }
    var selectedVariantFilter by rememberSaveable { mutableStateOf("ALL") }
    val pickedVariantEnum = if (selectedVariantFilter == "ALL") null else {
        runCatching { LiftVariant.valueOf(selectedVariantFilter) }.getOrNull()
            ?.takeIf { v -> variantOptions.any { it.first == v } }
    }
    val isTrendsMode = selectedViewMode == "TRENDS"
    // Trends never mix variations: with a lift picked, fall back to its most recent variation
    val selectedVariantEnum: LiftVariant? = if (isTrendsMode && selectedLiftEnum != null) {
        pickedVariantEnum ?: variantOptions.firstOrNull()?.first
    } else {
        pickedVariantEnum
    }
    val minLoadVal = minLoadText.trim().toDoubleOrNull()
    val maxLoadVal = maxLoadText.trim().toDoubleOrNull()
    val nowAnchorMs = remember(sets) {
        maxOf(System.currentTimeMillis(), sets.maxOfOrNull { it.createdAt } ?: 0L)
    }

    val trendReport = remember(
        trendSetInputs,
        selectedLiftEnum,
        selectedVariantEnum,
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
            thresholds = thresholds,
            variantFilter = selectedVariantEnum
        )
    }

    val variantOverviewReports = remember(
        trendSetInputs, isTrendsMode, selectedLiftEnum, selectedDateRange, minLoadVal, maxLoadVal, filterUnits, thresholds, nowAnchorMs
    ) {
        if (!isTrendsMode || selectedLiftEnum != null) {
            emptyList()
        } else {
            trendSetInputs.map { it.variant }.distinct().map { v ->
                LongitudinalTrendsCalculator.buildReport(
                    sets = trendSetInputs,
                    nowMs = nowAnchorMs,
                    liftFilter = v.liftType,
                    dateRange = selectedDateRange,
                    minLoadFilter = minLoadVal,
                    maxLoadFilter = maxLoadVal,
                    filterUnits = filterUnits,
                    thresholds = thresholds,
                    variantFilter = v
                )
            }.filter { it.chronologicalSets.isNotEmpty() }
                .sortedByDescending { it.chronologicalSets.last().createdAtMs }
        }
    }

    val filteredSets = remember(sets, selectedLiftFilter, selectedVariantEnum, selectedDateRange, minLoadVal, maxLoadVal, filterUnits, nowAnchorMs) {
        val cutoffMs = selectedDateRange.maxAgeDays?.let { nowAnchorMs - it * 86_400_000L }
        sets.filter { s ->
            val liftOk = (selectedLiftFilter == "ALL" || s.lift.equals(selectedLiftFilter, ignoreCase = true)) &&
                (selectedVariantEnum == null || s.variant.equals(selectedVariantEnum.name, ignoreCase = true))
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
            onSelectLiftFilter = { lift ->
                selectedLiftFilter = lift
                // Default to the most recent variation when a lift has several, so Trends never silently
                // mixes non-comparable bar speeds (e.g. SSB Box Squat vs High Bar Squat).
                val liftEnum = runCatching { LiftType.valueOf(lift) }.getOrNull()
                val liftVariants = if (liftEnum == null) emptyList() else sets
                    .filter { it.lift.equals(liftEnum.name, ignoreCase = true) }
                    .sortedByDescending { it.createdAt }
                    .mapNotNull { s -> runCatching { LiftVariant.valueOf(s.variant) }.getOrNull() }
                    .distinct()
                selectedVariantFilter = if (liftVariants.size > 1) liftVariants.first().name else "ALL"
            },
            variantOptions = variantOptions,
            selectedVariantFilter = selectedVariantEnum?.name ?: "ALL",
            onSelectVariantFilter = { selectedVariantFilter = it },
            showAllVariationsChip = !isTrendsMode,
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
                if (selectedLiftEnum == null) {
                    TrendsVariantOverview(
                        reports = variantOverviewReports,
                        totalMatchingSetsCount = filteredSets.size,
                        onSelectVariant = { v ->
                            selectedLiftFilter = v.liftType.name
                            selectedVariantFilter = v.name
                        }
                    )
                } else {
                    LongitudinalTrendsHybridSection(
                        report = trendReport,
                        coachingReportsBySetId = coachingReportsBySetId,
                        totalMatchingSetsCount = filteredSets.size,
                        displayUnits = defaultUnits,
                        showSquatDepth = thresholds.phoneMeasuresSquatDepth,
                        showSquatHeels = thresholds.phoneMeasuresSquatHeels,
                        onOpenSetReview = onSelectSet
                    )
                }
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
                    val variantFullName = runCatching { LiftVariant.valueOf(set.variant).fullName }.getOrDefault("")
                    val trimmedSpan = set.trimmedEndMs - set.trimmedStartMs
                    val durationSec = ((if (trimmedSpan > 500L) trimmedSpan else set.videoDurationMs.coerceAtLeast(1000L))) / 1000L
                    val repCount = repCountsBySetId[set.id] ?: 0
                    // SEG-2 count-only fallback: reps counted without measurements
                    val countOnlyReps = if (repCount == 0) set.countOnlyReps else 0
                    val repLabel = if (countOnlyReps > 0) {
                        SetAnalysisNotices.historyRepLabel(set, countOnlyReps) ?: CountOnlyLabels.repLabel(countOnlyReps)
                    } else {
                        "$repCount ${if (repCount == 1) "rep" else "reps"}"
                    }
                    val timestampLabel = formatWorkoutTimestamp(set.createdAt)
                    val summaryPreview = summariesBySetId[set.id]?.let(FaultDisplayNames::sanitizeUserText)
                    val videoFile = set.videoUri?.let(::File)
                    val aiRetryNeeded = set.id in aiRetryNeededSetIds && set.status != "analyzed"
                    val statusDisplay = when {
                        set.status == "queued" -> "Waiting for Wi-Fi (AI Queued)"
                        aiRetryNeeded -> "AI Retry Needed"
                        countOnlyReps > 0 -> CountOnlyLabels.statusLabel(hasAiReview = set.status == "analyzed")
                        repCount == 0 -> "0 Reps Detected (No AI Run)"
                        set.status == "analyzed" -> "AI Video + Pose"
                        else -> "On-Device Pose Only"
                    }
                    val statusBadgeColor = when {
                        aiRetryNeeded -> Color(0xFFFFB300)
                        countOnlyReps > 0 && set.status == "analyzed" -> Color(0xFF00E676)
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
                                    text = variantFullName.ifBlank { liftLabel },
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
                                    val setSummary = setSummariesBySetId[set.id]
                                    if (setSummary != null && setSummary.countedRepCount >= 1) {
                                        Text(
                                            text = if (setSummary.countedRepCount >= 2) {
                                                String.format(
                                                    Locale.US,
                                                    "Avg %.2f m/s • 1st rep %.2f • Last rep %.2f",
                                                    setSummary.meanSetVelocityMpS,
                                                    setSummary.firstRepVelocityMpS,
                                                    setSummary.lastRepVelocityMpS
                                                )
                                            } else {
                                                String.format(Locale.US, "Bar speed %.2f m/s", setSummary.meanSetVelocityMpS)
                                            },
                                            color = Color(0xFF38BDF8),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.testTag("history_speeds_${set.id}")
                                        )
                                        if (setSummary.countedRepCount >= 2) {
                                            Text(
                                                text = VbtPlainLanguage.slowdownVsFastestSentence(setSummary),
                                                color = Color(0xFF94A3B8),
                                                fontSize = 12.sp,
                                                modifier = Modifier.testTag("history_slowdown_${set.id}")
                                            )
                                        }
                                    }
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
                                    onClick = { pendingDeleteSet = set },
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

    pendingDeleteSet?.let { target ->
        val targetLiftLabel = runCatching { LiftVariant.valueOf(target.variant).fullName }
            .getOrElse { runCatching { LiftType.valueOf(target.lift).displayName }.getOrDefault(target.lift) }
        val targetTime = formatWorkoutTimestamp(target.createdAt)
        val detailsLine = if (targetTime.isNotBlank()) "$targetLiftLabel ($targetTime)" else targetLiftLabel
        AlertDialog(
            onDismissRequest = { pendingDeleteSet = null },
            modifier = Modifier.testTag("dialog_confirm_delete_set"),
            title = { Text("Delete this set?") },
            text = {
                Text("This permanently removes $detailsLine along with its video and analysis from this device.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteSet = null
                        onDeleteSet(target.id)
                    },
                    modifier = Modifier.testTag("btn_confirm_delete_set")
                ) {
                    Text("Delete", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteSet = null },
                    modifier = Modifier.testTag("btn_cancel_delete_set")
                ) {
                    Text("Cancel")
                }
            }
        )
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
    onDeleteAllData: () -> Unit,
    mutedCues: List<com.example.formcoach.core.cues.MutedCueEntry> = emptyList(),
    onUnmuteCue: (String, String) -> Unit = { _, _ -> },
    onUnmuteAllCues: (List<com.example.formcoach.core.cues.MutedCueEntry>) -> Unit = {},
    workoutDataState: WorkoutDataUiState = WorkoutDataUiState(),
    onRequestExportCsv: () -> Unit = {},
    onRequestCreateBackup: () -> Unit = {},
    onExportCsvUri: (Uri) -> Unit = {},
    onExportBackupUri: (Uri, Boolean) -> Unit = { _, _ -> },
    onInspectRestoreUri: (Uri) -> Unit = {},
    onConfirmRestore: () -> Unit = {},
    onCancelOrDismissWorkoutData: () -> Unit = {},
    onDismissWorkoutDataStatus: () -> Unit = {}
) {
    val settingsFocus = LocalFocusManager.current
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var debriefModelInput by remember(appSettings.debriefModelId) { mutableStateOf(appSettings.debriefModelId) }
    var flashModelInput by remember(appSettings.flashModelId) { mutableStateOf(appSettings.flashModelId) }
    var askAiModelInput by remember(appSettings.askAiModelId) { mutableStateOf(appSettings.askAiModelId) }
    var plateLocatorModelInput by remember(appSettings.plateLocatorModelId) { mutableStateOf(appSettings.plateLocatorModelId) }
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
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("First-Rep Camera Check", color = Color.White, fontSize = 14.sp)
                        Text(
                            text = "After the first rep of a set, say so if the camera lost sight of you during it.",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appSettings.firstRepTrackingCheckEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(firstRepTrackingCheckEnabled = enabled) } },
                        modifier = Modifier.testTag("switch_first_rep_tracking_check")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Read AI Answers Aloud", color = Color.White, fontSize = 14.sp)
                        Text(
                            text = "When you ask a question by voice. Typed questions are always answered silently.",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appSettings.askAiSpeakVoiceAnswers,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(askAiSpeakVoiceAnswers = enabled) } },
                        modifier = Modifier.testTag("switch_ask_ai_speak")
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
                            text = "Say \"Coach, check camera\" to hear if the camera can see you, \"Coach, start\" to begin recording and \"Coach, end set\" when you finish",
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

        // 2b. Muted Voice Cues (CUE-12 / M_FB1: adaptive muting from thumbs-down feedback)
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
            modifier = Modifier.testTag("card_muted_voice_cues")
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Muted Voice Cues", fontWeight = FontWeight.Bold, color = Color.White)
                    if (mutedCues.isNotEmpty()) {
                        TextButton(
                            onClick = { onUnmuteAllCues(mutedCues) },
                            modifier = Modifier.testTag("btn_unmute_all_cues")
                        ) {
                            Text("Unmute All")
                        }
                    }
                }
                Text(
                    text = "If you tap thumbs down on the same form issue twice within 30 days, the app stops saying that cue aloud for that lift. Your rep cards still show it.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp
                )
                if (mutedCues.isEmpty()) {
                    Text(
                        text = "No voice cues are currently muted.",
                        color = Color(0xFFB0BEC5),
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("txt_no_muted_cues")
                    )
                } else {
                    for (entry in mutedCues) {
                        val liftName = LiftType.entries.firstOrNull { it.name == entry.lift }?.displayName ?: entry.lift
                        val cueTitle = FaultDisplayNames.titleFor(entry.faultId)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(cueTitle, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "$liftName • marked ${entry.recentDownCount}× inaccurate",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                )
                            }
                            OutlinedButton(
                                onClick = { onUnmuteCue(entry.lift, entry.faultId) },
                                modifier = Modifier.testTag("btn_unmute_${entry.lift}_${entry.faultId}")
                            ) {
                                Text("Unmute")
                            }
                        }
                    }
                }
            }
        }

        // 2c. Workout data (DATA-1..3 / ADR 20: CSV export, portable backup archive & non-destructive restore)
        WorkoutDataSection(
            state = workoutDataState,
            onRequestExportCsv = onRequestExportCsv,
            onRequestCreateBackup = onRequestCreateBackup,
            onExportCsvUri = onExportCsvUri,
            onExportBackupUri = onExportBackupUri,
            onInspectRestoreUri = onInspectRestoreUri,
            onConfirmRestore = onConfirmRestore,
            onCancelOrDismiss = onCancelOrDismissWorkoutData,
            onDismissStatus = onDismissWorkoutDataStatus
        )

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
                            onUpdateSettings { s -> s.copy(debriefModelId = it, debriefModelUserSelected = true) }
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
                    OutlinedTextField(
                        value = askAiModelInput,
                        onValueChange = {
                            askAiModelInput = it
                            onUpdateSettings { s -> s.copy(askAiModelId = it) }
                        },
                        label = { Text("Ask AI (Follow-up Questions) Model ID") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { settingsFocus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("input_ask_ai_model_id")
                    )
                    Text("Barbell plate detection (PLT-16)", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (mode in PlateDetectionMode.entries) {
                            FilterChip(
                                selected = appSettings.plateDetectionMode == mode,
                                onClick = { onUpdateSettings { s -> s.copy(plateDetectionMode = mode) } },
                                label = { Text(mode.label, fontSize = 12.sp) },
                                modifier = Modifier.testTag("chip_plate_mode_${mode.name}")
                            )
                        }
                    }
                    OutlinedTextField(
                        value = plateLocatorModelInput,
                        onValueChange = {
                            plateLocatorModelInput = it
                            onUpdateSettings { s -> s.copy(plateLocatorModelId = it) }
                        },
                        label = { Text("Barbell Plate Locator Model ID (Cloud fallback)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { settingsFocus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("input_plate_locator_model_id")
                    )
                    Text("Ask AI: longest answer (sentences)", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (sentences in ASK_AI_SENTENCE_CHOICES) {
                            FilterChip(
                                selected = appSettings.askAiMaxSentences == sentences,
                                onClick = { onUpdateSettings { s -> s.copy(askAiMaxSentences = sentences) } },
                                label = { Text("$sentences") },
                                modifier = Modifier.testTag("chip_ask_ai_sentences_$sentences")
                            )
                        }
                    }
                    Text("Ask AI: earlier questions sent with a new one", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (turns in ASK_AI_PRIOR_TURN_CHOICES) {
                            FilterChip(
                                selected = appSettings.askAiMaxPriorTurns == turns,
                                onClick = { onUpdateSettings { s -> s.copy(askAiMaxPriorTurns = turns) } },
                                label = { Text("$turns") },
                                modifier = Modifier.testTag("chip_ask_ai_prior_turns_$turns")
                            )
                        }
                    }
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

/**
 * Post-Set Review "set at a glance" stat tile: one big number a lifter can read in one second,
 * a short label above it, and a plain-English caption below it.
 */
@Composable
private fun ReviewStatTile(
    label: String,
    value: String,
    caption: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null
) {
    Surface(
        color = Color(0xFF16202C),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = onClickLabel) { onClick() }
                } else {
                    Modifier
                }
            )
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $value, $caption"
            }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1f)
                )
                if (onClick != null) {
                    Text("›", color = Color(0xFF64748B), fontSize = 12.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            Text(value, color = accent, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
            Text(caption, color = Color(0xFFCBD5E1), fontSize = 11.sp, maxLines = 2, lineHeight = 14.sp)
        }
    }
}

/** ASK-7: choices offered in Settings for the Ask AI answer length and how much of a thread is sent along. */
private val ASK_AI_SENTENCE_CHOICES = listOf(2, 3, ModelAndAppSettings.DEFAULT_ASK_AI_MAX_SENTENCES, 6)
private val ASK_AI_PRIOR_TURN_CHOICES = listOf(0, 3, ModelAndAppSettings.DEFAULT_ASK_AI_MAX_PRIOR_TURNS, 10)
