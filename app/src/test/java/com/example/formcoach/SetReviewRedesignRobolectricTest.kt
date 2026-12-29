package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SQUAT_DEPTH_LINE_LEGEND
import com.example.formcoach.ui.buildVideoIssueTargets
import com.example.formcoach.ui.theme.FormCoachTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_UX4 (ADR 21, ADR 23, UI-REVIEW, OVL-2, OVL-4, OVL-7, DPT-4, NFR-9):
 * Verifies the Editorial Minimal Set Review redesign:
 * 1. Clean-default Video playback (skeleton & issue overlays off initially and after selecting a Form check).
 * 2. Collapsed opt-in Overlays restoring skeleton/issue drawings while obeying camera-angle & DPT-4 legend gates.
 * 3. No duplicated "Correction cue:" pill on the Video tab (kept on the Coach tab).
 * 4. "See rep N · m:ss.s" on the Coach tab's cobalt Next set hero card jumping to Video.
 * 5. "Compare with rep K" phase sheet (captions strictly outside frames; hidden on singles & deleted video).
 * 6. Honest Video unavailable state when video is removed/expired.
 * 7. Details tab zero-baseline rep-speed chart (strict velocity proportionality, no loss on singles, DPT-4 depth strip).
 * 8. 2.0f font scale reflow, TalkBack descriptions, >= 48 dp back/column targets, safety banner above header,
 *    and visual-only SQ-1 "appeared high" wording without tracking-method badges.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class SetReviewRedesignRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "review_redesign_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "review_redesign.preferences_pb") }
        )
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore()),
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_720_000_000_000L),
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `next set hero jumps to clean video playback and overlays stay opt-in with no duplicated cue`() {
        runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(
                    liftType = LiftType.DEADLIFT,
                    repCount = 3,
                    injectedFaults = listOf(FaultInjection("DL-7", 1.9, setOf(2)))
                )
            )
        }
        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                val reviewState by controller.reviewDetailState.collectAsState()
                val settings by controller.appSettingsState.collectAsState()
                val thresholds by controller.thresholdsState.collectAsState()
                PostSetReviewScreen(
                    reviewState = reviewState,
                    appSettings = settings,
                    thresholds = thresholds,
                    initialTab = 0,
                    onFeedback = { _, _ -> },
                    onExportFixture = {},
                    onBackToHome = {},
                    onGoToHistory = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("focus_item_1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("focus_item_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_focus_watch_1")
            .performScrollTo()
            .assertTextContains("See rep", substring = true)
            .assertTextContains("·", substring = true)
        assertTrue(
            "Coach tab keeps Correction cue",
            composeRule.onAllNodesWithText("Correction cue:", substring = true).fetchSemanticsNodes().isNotEmpty()
        )

        // Tap "See rep N · m:ss.s" -> jumps to Video tab with clean default playback
        composeRule.onNodeWithTag("btn_focus_watch_1").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("snippet_video_player").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("skeleton_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertDoesNotExist()
        composeRule.onNodeWithText("Correction cue:", substring = true).assertDoesNotExist()

        val dl7ChipIdx = controller.reviewDetailState.value.let { st ->
            buildVideoIssueTargets(st.faults, st.reps, emptyList()).indexOfFirst { it.faultId == "DL-7" } + 1
        }
        assertTrue("Expected DL-7 chip in Video form checks", dl7ChipIdx >= 1)

        // Tapping a Form check row stays clean (no forced overlay)
        val dl7Tag = "chip_video_issue_$dl7ChipIdx"
        composeRule.onNodeWithTag(dl7Tag).performScrollTo().performClick()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertDoesNotExist()
        composeRule.onNodeWithTag("skeleton_overlay").assertDoesNotExist()

        // Re-select issue, expand Overlays, and opt in to skeleton + issue drawings
        composeRule.onNodeWithTag(dl7Tag).performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_toggle_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("chip_toggle_skeleton").performScrollTo().performClick()
        composeRule.onNodeWithTag("skeleton_overlay").assertExists()
        composeRule.onNodeWithTag("chip_toggle_issue_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertExists()
    }

    @Test
    fun `compare reps sheet puts captions outside frames and hides on single rep or missing video`() {
        runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3)
            )
        }
        val baseState = controller.reviewDetailState.value
        val withVideoState = baseState.copy(setEntity = baseState.setEntity?.copy(videoUri = "/tmp/fake_dl_compare.mp4"))
        val noVideoState = baseState.copy(
            setEntity = baseState.setEntity?.copy(videoUri = null),
            snippets = emptyList()
        )
        val singleRepState = withVideoState.copy(reps = listOf(withVideoState.reps.first()))

        var activeState by mutableStateOf(withVideoState)
        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                val settings by controller.appSettingsState.collectAsState()
                PostSetReviewScreen(
                    reviewState = activeState,
                    appSettings = settings,
                    thresholds = ThresholdConfig.DEFAULTS,
                    initialTab = 2,
                    onFeedback = { _, _ -> },
                    onExportFixture = {},
                    onBackToHome = {},
                    onGoToHistory = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("btn_compare_reps").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_compare_reps").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("sheet_rep_phase_compare").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("seg_compare_phase_knee").assertIsDisplayed()
        composeRule.onNodeWithTag("seg_compare_phase_lockout").performClick()

        val targetFrame = composeRule.onNodeWithTag("compare_frame_target").getBoundsInRoot()
        val targetCaption = composeRule.onNodeWithTag("compare_caption_target").getBoundsInRoot()
        val refFrame = composeRule.onNodeWithTag("compare_frame_reference").getBoundsInRoot()
        val refCaption = composeRule.onNodeWithTag("compare_caption_reference").getBoundsInRoot()
        assertTrue(
            "Target caption (${targetCaption.top}) must sit below target frame (${targetFrame.bottom})",
            targetCaption.top >= targetFrame.bottom
        )
        assertTrue(
            "Reference caption (${refCaption.top}) must sit below reference frame (${refFrame.bottom})",
            refCaption.top >= refFrame.bottom
        )

        composeRule.onNodeWithTag("btn_close_compare_reps").performClick()
        composeRule.waitForIdle()

        // Single-rep set hides Compare with rep K
        composeRule.runOnIdle { activeState = singleRepState }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_compare_reps").assertDoesNotExist()

        // Missing/deleted video shows honest unavailable state and omits Compare with rep K
        composeRule.runOnIdle { activeState = noVideoState }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_unavailable_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("snippet_video_player").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_compare_reps").assertDoesNotExist()
    }

    @Test
    fun `details speed chart uses zero baseline, omits loss on singles, and respects DPT-4 depth gate`() {
        runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
            )
        }
        val base = controller.reviewDetailState.value
        val twoReps = base.reps.take(2).mapIndexed { idx, rep ->
            rep.copy(
                counted = true,
                meanVelocityMpS = if (idx == 0) 0.80 else 0.40,
                peakVelocityMpS = if (idx == 0) 1.00 else 0.60,
                anglesAtKeyInstantsJson = """{"squatDepthRelativeToKneeCm":${if (idx == 0) -2.0 else 3.0}}"""
            )
        }
        var activeState by mutableStateOf(base.copy(reps = twoReps))
        var activeThresholds by mutableStateOf(
            ThresholdConfig.DEFAULTS.copy(
                reviewOverlay = ThresholdConfig.DEFAULTS.reviewOverlay.copy(sq1PhoneDepthEnabled = 0.0)
            )
        )

        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                val settings by controller.appSettingsState.collectAsState()
                PostSetReviewScreen(
                    reviewState = activeState,
                    appSettings = settings,
                    thresholds = activeThresholds,
                    initialTab = 1,
                    onFeedback = { _, _ -> },
                    onExportFixture = {},
                    onBackToHome = {},
                    onGoToHistory = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("details_rep_speed_chart").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("details_rep_speed_loss_label").assertTextContains("50% speed loss")
        val bar1Height = composeRule.onNodeWithTag("rep_speed_bar_1", useUnmergedTree = true).getBoundsInRoot().height.value
        val bar2Height = composeRule.onNodeWithTag("rep_speed_bar_2", useUnmergedTree = true).getBoundsInRoot().height.value
        assertTrue("Expected bar1Height > 0", bar1Height > 0f)
        assertTrue("Expected bar2Height > 0", bar2Height > 0f)
        val ratio = bar1Height / bar2Height
        assertEquals("0.80 vs 0.40 m/s bars must have 2.0 ratio on zero baseline", 2.0f, ratio, 0.08f)

        composeRule.onNodeWithTag("rep_speed_col_1").assertHeightIsAtLeast(48.dp)
        val col1Desc = composeRule.onNodeWithTag("rep_speed_col_1")
            .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Expected velocity in TalkBack desc: $col1Desc", col1Desc.contains("0.80 meters per second"))
        assertTrue("Expected fastest rep in TalkBack desc: $col1Desc", col1Desc.contains("fastest rep"))

        // DPT-4 off: depth strip hidden & depth line omitted from Video overlay legend
        composeRule.onNodeWithTag("details_squat_depth_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("btn_toggle_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_toggle_overlay_legend").performScrollTo().performClick()
        assertTrue(composeRule.onAllNodesWithText(SQUAT_DEPTH_LINE_LEGEND).fetchSemanticsNodes().isEmpty())

        // DPT-4 on: depth strip appears on Details and legend includes depth line
        composeRule.runOnIdle {
            activeThresholds = ThresholdConfig.DEFAULTS.copy(
                reviewOverlay = ThresholdConfig.DEFAULTS.reviewOverlay.copy(sq1PhoneDepthEnabled = 1.0)
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodesWithText(SQUAT_DEPTH_LINE_LEGEND).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("details_squat_depth_strip").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("details_squat_depth_strip").assertIsDisplayed()

        // Single-rep set: omits speed loss and header slowdown tile
        composeRule.runOnIdle { activeState = base.copy(reps = listOf(twoReps.first())) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("details_rep_speed_loss_label").assertTextContains("Single rep")
        assertTrue(composeRule.onAllNodesWithText("% speed loss", substring = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("tile_review_slowdown").assertDoesNotExist()
        composeRule.onNodeWithTag("tile_review_effort").assertExists()
    }

    @Test
    fun `safety banner leads above header, visual SQ-1 says appeared high, and 200 pct font scale holds`() {
        runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
            )
        }
        val base = controller.reviewDetailState.value
        val visualSq1 = listOf(
            CoachReportIssueDto(
                id = "SQ-1",
                title = "Squat depth",
                severity = 2,
                source = IssueSource.VISUAL,
                confidence = 0.85,
                reps = listOf(2),
                timestamps = emptyList(),
                whatISee = "Rep 2 appeared slightly above parallel.",
                whyItMatters = "Consistent depth helps track strength.",
                correctionCue = "Sit a touch deeper between your knees.",
                drill = "Tempo box squats."
            )
        )
        val report = checkNotNull(base.report).copy(
            safetyFlag = true,
            issuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), visualSq1)
        )
        val flaggedState = base.copy(report = report, faults = emptyList())

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                    val settings by controller.appSettingsState.collectAsState()
                    PostSetReviewScreen(
                        reviewState = flaggedState,
                        appSettings = settings,
                        thresholds = ThresholdConfig.DEFAULTS,
                        initialTab = 0,
                        onFeedback = { _, _ -> },
                        onExportFixture = {},
                        onBackToHome = {},
                        onGoToHistory = {}
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("banner_safety_flag").fetchSemanticsNodes().isNotEmpty()
        }
        val bannerBounds = composeRule.onNodeWithTag("banner_safety_flag").getBoundsInRoot()
        val backBounds = composeRule.onNodeWithTag("btn_review_back").getBoundsInRoot()
        assertTrue(
            "Safety banner (${bannerBounds.bottom}) must sit above Back button (${backBounds.top})",
            bannerBounds.bottom <= backBounds.top + 1.dp
        )
        composeRule.onNodeWithTag("btn_review_back").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Visual check: appeared high (no cm depth or grade measured).")
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Plate tracked", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Body tracked", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("tab_debrief").assertExists()
        composeRule.onNodeWithTag("tab_video_overlay").assertExists()
        composeRule.onNodeWithTag("tab_reps").assertExists()
    }
}
