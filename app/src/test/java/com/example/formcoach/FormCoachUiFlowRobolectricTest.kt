package com.example.formcoach

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.NormPoint
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.SQUAT_DEPTH_LINE_LEGEND
import com.example.formcoach.ui.RepCardDepthTexts
import com.example.formcoach.ui.overlay.IssueBeforeAndFaultComparisonCard
import com.example.formcoach.ui.overlay.computeAlignedCropWindow
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * PRD Section 15.2 (#4 UI / End-to-End Flow & Consumer Polish Verification under Robolectric Compose):
 * Exercises:
 * 1) Out-of-the-box Consumer Mode (`developerModeEnabled == false` by default):
 *    - Zero developer clutter on Home, BottomNavBar, Camera Options, or Post-Set Review
 *    - Zero weight or target-reps inputs (smart automatic rep counting & walk-away auto-stop)
 *    - Inline Start-of-Rep vs Fault-Moment visual comparison card (`issue_visual_comparison_dl-7`)
 *    - Plain-English labels everywhere (no `DEV-6`, `Keep Metrics`, `OVL-7`, `DL-7`, or `t_rec`)
 *    - Single-line horizontal feedback buttons (`👍 Helpful` / `👎 Not Accurate`)
 *    - 1-tap `0.5×` Slow-Motion snippet playback
 * 2) Developer Mode toggle (`switch_developer_mode` in Settings) unlocking full diagnostics (`Threshold Editor`, `Ground Truth`, `Inspector`, `Usage`, `Replayer`)
 * 3) Spoken voice countdown ("3", "2", "1", "Recording.") & mid-countdown cancellation
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class FormCoachUiFlowRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var fakeCuePlayer: FakeCueAudioPlayer
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "ui_flow_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "ui_settings.preferences_pb") }
        )
        val settingsRepository = SettingsRepository(
            dataStore = dataStore,
            apiKeyStore = InMemoryApiKeyStore()
        )
        fakeCuePlayer = FakeCueAudioPlayer()
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = fakeCuePlayer,
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_720_000_000_000L),
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        val controllerEnded = cancelAndAwait(controllerScope)
        val settingsEnded = cancelAndAwait(dsScope)
        database.close()
        tempDir.deleteRecursively()
        assertTrue("the controller's jobs ended within 30 s of being cancelled", controllerEnded)
        assertTrue("the settings store's jobs ended within 30 s of being cancelled", settingsEnded)
    }

    /**
     * Cancels [scope] and waits until its jobs have ended, with the main looper kept turning meanwhile.
     *
     * A controller job that is working on another thread when it is cancelled can only end on the main thread.
     * Waiting for it there with `runBlocking { cancelAndJoin() }` parks that thread, and the wait never ends. The Back
     * Squat flow ends by clearing the baseline, which starts such a job, so its clean-up could hang: measured on
     * 2026-12-12, the job was still on its way in one of five runs of the whole suite.
     */
    private fun cancelAndAwait(scope: CoroutineScope): Boolean {
        val job = scope.coroutineContext[Job] ?: return true
        job.cancel()
        val deadline = System.currentTimeMillis() + 30_000L
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (!job.isCompleted) Thread.sleep(5L)
        }
        return job.isCompleted
    }

    @Test
    fun `Consumer mode hides developer jargon and weight knobs while showing clear Rep 2 hip-rise comparison and slow-mo snippet`() {
        assertFalse("Developer mode must default to false for end users", controller.appSettingsState.value.developerModeEnabled)

        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = false)
        }

        // 1. First Launch -> Home
        composeRule.onNodeWithTag("screen_first_launch").assertIsDisplayed()
        composeRule.onNodeWithTag("input_lifter_height").performTextClearance()
        composeRule.onNodeWithTag("input_lifter_height").performTextInput("180")
        composeRule.onNodeWithTag("btn_accept_disclaimer").performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify consumer Home & BottomNavBar hide developer tools (`nav_replayer` & `btn_toggle_home_dev_tools` absent)
        composeRule.onNodeWithTag("nav_replayer").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_toggle_home_dev_tools").assertDoesNotExist()

        // 2. Lifter Profile lives in Settings (compact 4-lift Record home) and has no weight-unit clutter
        composeRule.onNodeWithTag("btn_home_profile").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("btn_settings_profile").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_lifter_profile").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_profile_units_kg").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_save_profile").performClick()
        composeRule.onNodeWithTag("nav_home").performClick()

        // 3. Direct-to-Camera Launch: quiet framing, no weight/target-rep inputs in Options sheet
        fakeCuePlayer.playedCues.clear()
        composeRule.onNodeWithTag("btn_start_deadlift").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_last_cue").assertDoesNotExist()
        composeRule.onNodeWithTag("badge_recording_active").assertDoesNotExist()
        assertTrue(fakeCuePlayer.playedCues.isEmpty())

        // Flip camera lens & verify Voice On / Muted toggle + clear Start Delay label (no Dim clutter on dock)
        composeRule.onNodeWithTag("chip_dim_preview").assertDoesNotExist()
        composeRule.onNodeWithText("Start Delay:").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_voice_mute_toggle").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("🔇 Muted").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_voice_mute_toggle").performClick()
        composeRule.onNodeWithText("🔊 Voice On").assertIsDisplayed()

        assertEquals(CameraFacing.REAR, controller.setupState.value.cameraFacing)
        composeRule.onNodeWithTag("btn_flip_camera").performClick()
        assertEquals(CameraFacing.FRONT, controller.setupState.value.cameraFacing)
        composeRule.onNodeWithTag("btn_flip_camera").performClick()

        // Options sheet has NO weight or target-reps inputs, NO confusing Wi-Fi badge on FramingGuideCard, and Done stays pinned at top
        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()
        composeRule.onNodeWithTag("input_set_load").assertDoesNotExist()
        composeRule.onNodeWithTag("input_target_reps").assertDoesNotExist()
        composeRule.onNodeWithTag("badge_upload_policy").assertDoesNotExist()
        composeRule.onNodeWithTag("framing_guide_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_close_set_options").assertIsDisplayed().performClick()

        // 4. Record set -> Stop -> Consumer Post-Set Review
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.onNodeWithTag("badge_recording_active").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("chip_preview_ovl8_ghost").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify zero developer buttons or internal jargon on Consumer Post-Set Review
        composeRule.onNodeWithTag("btn_export_fixture").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_open_ground_truth").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_review_inspector").assertDoesNotExist()
        composeRule.onNodeWithTag("txt_report_telemetry_footer").assertDoesNotExist()
        // Lifter-first layout: Focus For Next Set sits right below What You Did Well; power-user tools live under "More options"
        composeRule.onNodeWithTag("card_next_set_focus").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("focus_item_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Delete Video from Phone").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithText("Delete Video from Phone").performScrollTo().assertIsDisplayed()

        // Verify timestamp header, "Correction cue:" label, and removal of redundant Set Video card from Coach tab
        composeRule.onNodeWithTag("review_timestamp_header").assertIsDisplayed()
        composeRule.onNodeWithTag("card_set_video_clips").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_watch_rep_clip_1").assertDoesNotExist()
        assertTrue(composeRule.onAllNodesWithText("Correction cue:", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Next-set cue", substring = true).fetchSemanticsNodes().isEmpty())

        // Verify inline Start-of-Rep vs Fault-Moment visual comparison card & horizontal feedback buttons
        composeRule.onNodeWithTag("issue_visual_comparison_dl-7").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_issue_up_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_feedback_down").performScrollTo().assertIsDisplayed()
        val downBounds = composeRule.onNodeWithTag("btn_feedback_down").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Feedback button must be wide horizontal layout (never vertical text), got width=${downBounds.width} height=${downBounds.height}",
            downBounds.width > downBounds.height * 1.8f
        )

        // Tap Watch Slow-Mo Clip -> jumps to the Video tab's annotated Issues view (Hero video first, clean cards below)
        composeRule.onNodeWithTag("btn_play_snippet_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("snippet_video_player").assertIsDisplayed()
        composeRule.onNodeWithTag("playback_time_header").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("playback_overlay_controls").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("row_video_issues").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_issue_caption").performScrollTo().assertExists()
        composeRule.onNodeWithTag("hud_rep_counter").assertDoesNotExist()
        composeRule.onNodeWithTag("ovl7_title_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("debug_overlay_card").assertDoesNotExist()
        composeRule.onNodeWithText("Form Guide").assertDoesNotExist()
        composeRule.onNodeWithTag("card_video_overlays").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_toggle_skeleton").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("card_video_rep_clips").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_video_rep_1").performScrollTo().assertIsDisplayed().performClick()
        // Replaying a plain rep clip (`Rep 1`) clears the issue view for unobstructed video
        composeRule.onNodeWithTag("rep_annotation_canvas").assertDoesNotExist()
        composeRule.onNodeWithTag("video_issue_caption").assertDoesNotExist()
        composeRule.onNodeWithTag("fault_evidence_canvas").assertDoesNotExist()
        composeRule.onNodeWithTag("playback_overlay_controls").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_frame_next").performScrollTo().performClick()

        // Reps & Bar Path tabs
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("rep_row_1").assertIsDisplayed()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("btn_rep_tab_watch_1"))
        composeRule.onNodeWithTag("btn_rep_tab_watch_1").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_why_cue_log").performClick()
        composeRule.onNodeWithTag("btn_close_why_dialog").performClick()

        composeRule.onNodeWithTag("tab_bar_path").performClick()
        composeRule.onNodeWithTag("bar_path_comparison_canvas").assertIsDisplayed()

        // 5. Enable Developer Mode in Settings -> unlocks Threshold Editor, Ground Truth, Inspector, Usage, and Replayer
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("switch_developer_mode").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("nav_replayer").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("nav_replayer").assertIsDisplayed()

        composeRule.onNodeWithTag("btn_open_threshold_editor").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_threshold_editor").assertIsDisplayed()
        composeRule.onNodeWithTag("threshold_lazy_list")
            .performScrollToNode(hasTestTag("btn_inc_dl1BarMidfootMaxOffsetCm"))
        composeRule.onNodeWithTag("btn_inc_dl1BarMidfootMaxOffsetCm").performClick()
        composeRule.onNodeWithTag("btn_reset_thresholds").performClick()
        composeRule.onNodeWithTag("btn_threshold_back").performClick()

        composeRule.onNodeWithTag("btn_open_usage_ledger").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_usage").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_usage_back").performClick()

        composeRule.onNodeWithTag("btn_open_request_inspector").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_request_inspector").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_inspector_back").performClick()

        composeRule.onNodeWithTag("nav_replayer").performClick()
        composeRule.onNodeWithTag("screen_replayer").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_replay_preset_1").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("replayer_result_card").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        val firstSetId = controller.allSetsState.value.first().id
        composeRule.onNodeWithTag("history_timestamp_$firstSetId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("history_reps_$firstSetId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_history_watch_video_$firstSetId").assertIsDisplayed()
    }

    @Test
    fun `Spoken voice countdown speaks 3 2 1 Recording aloud and supports mid-countdown cancellation`() {
        controller.acknowledgeDisclaimer(178.0, "")
        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("btn_start_deadlift").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()

        // Select 3s Voice Timer and verify cancel mid-countdown
        composeRule.onNodeWithTag("chip_voice_timer_3").performClick()
        composeRule.waitForIdle()
        assertEquals(3, controller.setupState.value.startCountdownSec)
        fakeCuePlayer.playedCues.clear()

        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.onNodeWithTag("btn_cancel_countdown").assertIsDisplayed()
        assertEquals(listOf("3"), fakeCuePlayer.playedCues.map { it.text })

        // Cancel mid-countdown -> returns to idle shutter without starting recording
        composeRule.onNodeWithTag("btn_cancel_countdown").performClick()
        composeRule.onNodeWithTag("btn_record_shutter").assertIsDisplayed()
        composeRule.onNodeWithTag("badge_recording_active").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()

        // Start full 3s spoken countdown -> speaks "3", "2", "1", "Recording." and begins recording
        fakeCuePlayer.playedCues.clear()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.onNodeWithTag("btn_cancel_countdown").assertIsDisplayed()
        assertEquals(listOf("3"), fakeCuePlayer.playedCues.map { it.text })
        composeRule.mainClock.advanceTimeBy(1_050L)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_050L)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_050L)
        composeRule.waitForIdle()

        val spokenPrefix = fakeCuePlayer.playedCues.map { it.text }.take(4)
        assertEquals(
            "Expected spoken countdown '3', '2', '1', 'Recording.'",
            listOf("3", "2", "1", CueLibrary.RECORDING_START_CUE),
            spokenPrefix
        )
        composeRule.onNodeWithTag("badge_recording_active").assertIsDisplayed()
    }

    @Test
    fun `Deadlift Review shows Back button returning to History, What You Did Well card, and zero internal jargon`() {
        controller.acknowledgeDisclaimer(178.0, "")
        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // Record a deadlift set via UI flow (never blocking Robolectric Main Looper with runBlocking!)
        composeRule.onNodeWithTag("btn_start_deadlift").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("chip_preview_ovl8_ghost").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }

        val bundleSetId = controller.reviewDetailState.value.setEntity!!.id
        val report = controller.reviewDetailState.value.report!!
        assertFalse("Report issuesJson must not contain 'vs threshold'", report.issuesJson.contains("vs threshold"))
        assertFalse("Report issuesJson must not contain 'Technique fault'", report.issuesJson.contains("Technique fault"))
        assertFalse("Report summary must not say 'Bar over midfoot'", report.summary.contains("Bar over midfoot"))

        // Verify Back button right after recording returns to Home
        composeRule.onNodeWithTag("btn_review_back").assertIsDisplayed()
        composeRule.onNodeWithTag("card_what_went_well").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()

        // Open Workout History -> select the Deadlift set -> verify instantaneous (< 30 ms) synchronous state population & Back button
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()

        val t0Ns = System.nanoTime()
        controller.openSetReviewFast(bundleSetId)
        val fastOpenMs = (System.nanoTime() - t0Ns) / 1_000_000.0
        assertTrue("openSetReviewFast must populate state synchronously in < 30ms, took ${fastOpenMs}ms", fastOpenMs < 30.0)
        assertEquals(bundleSetId, controller.reviewDetailState.value.setEntity?.id)
        assertTrue(controller.reviewDetailState.value.reps.isNotEmpty())
        assertTrue(controller.reviewDetailState.value.smoothedFrames.isNotEmpty())

        composeRule.onNodeWithTag("history_set_item_$bundleSetId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("btn_review_back").assertIsDisplayed()
        composeRule.onNodeWithTag("card_what_went_well").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
    }

    @Test
    fun `Coach Telestrator card renders single-frame target guide for positional faults, never ambiguous Key Moment, and aligns crop pixels`() {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, variant = LiftVariant.SUMO, repCount = 2)
        )
        val sampleFrame = frames[frames.size / 3]
        var slowMoClicked = 0

        composeRule.setContent {
            IssueBeforeAndFaultComparisonCard(
                faultId = "DL-11",
                repLabel = "Example: Rep 1",
                startFrame = frames.first(),
                faultFrame = sampleFrame,
                overlaySpec = null,
                videoFile = null,
                onWatchSlowMo = { slowMoClicked += 1 }
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("issue_visual_comparison_dl-11").assertIsDisplayed()
        composeRule.onNodeWithText("Example: Rep 1 • Lowering the Bar").assertIsDisplayed()
        composeRule.onNodeWithText("Yours").assertIsDisplayed()
        composeRule.onNodeWithText("Target").assertIsDisplayed()
        composeRule.onNodeWithText("▶ 0.5× Slow-Mo").assertIsDisplayed().performClick()
        assertEquals(1, slowMoClicked)
        assertTrue(composeRule.onAllNodesWithText("2. Key Moment").fetchSemanticsNodes().isEmpty())

        // Verify pixel-locked crop alignment between Bitmap sub-rect and normalized landmarks
        val crop = computeAlignedCropWindow(
            normalizedPoints = listOf(NormPoint(0.45, 0.30), NormPoint(0.55, 0.78)),
            sourceWidthPx = 405,
            sourceHeightPx = 720,
            canvasWidthPx = 600f,
            canvasHeightPx = 400f
        )
        assertTrue(crop.srcOffset.x >= 0 && crop.srcOffset.y >= 0)
        assertTrue(crop.srcOffset.x + crop.srcSize.width <= 405)
        assertTrue(crop.srcOffset.y + crop.srcSize.height <= 720)
        // Top-left and bottom-right of crop window must project to (0, 0) and (canvasW, canvasH)
        val topLeftCanvas = crop.mapNormalizedToCanvas(
            nx = crop.cropLeftPx.toDouble() / 405.0,
            ny = crop.cropTopPx.toDouble() / 720.0,
            canvasWidth = 600f,
            canvasHeight = 400f
        )
        val bottomRightCanvas = crop.mapNormalizedToCanvas(
            nx = (crop.cropLeftPx + crop.cropWidthPx).toDouble() / 405.0,
            ny = (crop.cropTopPx + crop.cropHeightPx).toDouble() / 720.0,
            canvasWidth = 600f,
            canvasHeight = 400f
        )
        assertEquals(0f, topLeftCanvas.x, 0.05f)
        assertEquals(0f, topLeftCanvas.y, 0.05f)
        assertEquals(600f, bottomRightCanvas.x, 0.05f)
        assertEquals(400f, bottomRightCanvas.y, 0.05f)
    }

    @Test
    fun `M3 Back Squat UI flow covers 5 squat variations, Pin Best Rep, Personal Baseline calibration, OVL-4 Ghost Rep, and OVL-2 fault markers`() {
        org.robolectric.Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.acknowledgeDisclaimer(176.0, "")
        // DPT-1: this flow shows the phone's depth flag (its drawing, the best-rep choice), so the reading is switched on
        setPhoneDepthReading(true)
        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Open Back Squat Camera -> Options Sheet -> verify Auto-detect + all 5 Back Squat variations + Squat Depth Standard
        composeRule.onNodeWithTag("btn_start_back_squat").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()

        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_high_bar").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_low_bar").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_ssb").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(controller.setupState.value.variantLockedByUser)
        assertEquals(LiftVariant.SSB, controller.setupState.value.liftVariant)

        composeRule.onNodeWithTag("chip_setup_variant_box_barbell").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_box_ssb").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(LiftVariant.BOX_SSB, controller.setupState.value.liftVariant)

        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().performClick()
        assertFalse(controller.setupState.value.variantLockedByUser)

        composeRule.onNodeWithTag("chip_squat_depth_parallel").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chip_squat_depth_competition").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()

        // 2. Record simulated Back Squat set (3 reps, rep 2 has SQ-1 high depth) -> Stop & Analyze
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify SQ-1 telestrator card on Summary tab. With the reading on it is the depth picture with its legend.
        composeRule.onNodeWithTag("issue_visual_comparison_sq-1").performScrollTo().assertIsDisplayed()
        assertTrue("the depth picture's legend is shown", !noTextOnScreen("dashed green parallel line"))
        assertTrue(composeRule.onAllNodesWithText(RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON).fetchSemanticsNodes().isEmpty())

        // 3. Reps tab -> verify auto-selected reference rep is NOT faulted rep 2, then pin Rep 3 (`BASE-3`)
        composeRule.onNodeWithTag("tab_reps").performClick()
        val initialRefRep = controller.reviewDetailState.value.reps.first { it.isReference }
        assertFalse("Faulted rep 2 must not be auto-selected as Best Rep", initialRefRep.repIndex == 2)
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("btn_pin_rep_3"))
        composeRule.onNodeWithTag("btn_pin_rep_3").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(3, controller.reviewDetailState.value.reps.first { it.isReference }.repIndex)

        // 4. Summary tab -> Save Set as Personal Baseline (`BASE-1`)
        composeRule.onNodeWithTag("tab_debrief").performClick()
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_save_personal_baseline").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.allBaselinesState.value.isNotEmpty()
        }
        assertEquals(1, controller.allBaselinesState.value.size)
        composeRule.onNodeWithText("✓ Saved as Personal Baseline").performScrollTo().assertIsDisplayed()

        // 5. Video tab -> verify OVL-2 fault markers bar & toggle OVL-4 Ghost Rep (`chip_toggle_reference_ghost`)
        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("chip_toggle_reference_ghost").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("ovl4_reference_ghost_badge").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("playback_fault_markers_bar").performScrollTo().assertIsDisplayed()
        // With the reading on the depth line is drawn, and the legend lists it (DPT-4)
        composeRule.onNodeWithTag("btn_toggle_overlay_legend").performScrollTo().performClick()
        composeRule.onNodeWithTag("video_overlay_explainers").performScrollTo().assertIsDisplayed()
        assertEquals(1, composeRule.onAllNodesWithText(SQUAT_DEPTH_LINE_LEGEND).fetchSemanticsNodes().size)

        // 6. Navigate Back -> Settings -> Lifter Profile -> verify saved Personal Baseline card & Clear button
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("btn_settings_profile").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_lifter_profile").assertIsDisplayed()
        val savedBlId = controller.allBaselinesState.value.first().id
        composeRule.onNodeWithTag("profile_baseline_card_$savedBlId").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_clear_baseline_$savedBlId").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.allBaselinesState.value.isEmpty()
        }
    }

    /** DPT-1: sets the switch of the phone's own squat depth reading the way the Threshold Editor does, and waits for it. */
    private fun setPhoneDepthReading(on: Boolean) {
        dsScope.launch { controller.settingsRepository.updateThreshold(PHONE_DEPTH_SWITCH, if (on) 1.0 else 0.0) }
        val deadline = System.currentTimeMillis() + 10_000L
        while (controller.thresholdsState.value.phoneMeasuresSquatDepth != on && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertEquals("the depth switch", on, controller.thresholdsState.value.phoneMeasuresSquatDepth)
    }

    /** M_CUE2: toggles SQ-1, SQ-4, and SQ-6 switches together for pre-M_DEPTH2 saved-set fixtures. */
    private fun setAllPhoneSquatChecks(on: Boolean) {
        val value = if (on) 1.0 else 0.0
        dsScope.launch {
            controller.settingsRepository.updateThreshold(PHONE_DEPTH_SWITCH, value)
            controller.settingsRepository.updateThreshold("sq4PhoneHeelsEnabled", value)
            controller.settingsRepository.updateThreshold("sq6PhoneLockoutEnabled", value)
        }
        val deadline = System.currentTimeMillis() + 10_000L
        while (
            (controller.thresholdsState.value.phoneMeasuresSquatDepth != on ||
                controller.thresholdsState.value.phoneMeasuresSquatHeels != on ||
                controller.thresholdsState.value.phoneMeasuresSquatLockout != on) &&
            System.currentTimeMillis() < deadline
        ) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertEquals("depth switch", on, controller.thresholdsState.value.phoneMeasuresSquatDepth)
        assertEquals("heels switch", on, controller.thresholdsState.value.phoneMeasuresSquatHeels)
        assertEquals("lockout switch", on, controller.thresholdsState.value.phoneMeasuresSquatLockout)
    }

    /** Records the simulated 3-rep squat (rep 2 a little high) from the home screen and waits for its review. */
    private fun recordSimulatedSquat(previousSetId: Long?): Long {
        composeRule.onNodeWithTag("btn_start_back_squat").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            val review = controller.reviewDetailState.value
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                review.setEntity != null && review.setEntity?.id != previousSetId && review.reps.count { it.counted } == 3
        }
        return controller.reviewDetailState.value.setEntity!!.id
    }

    /** Opens a set from the Set Log of History and waits for its review. */
    private fun openFromHistory(setId: Long) {
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        composeRule.onNodeWithTag("history_set_item_$setId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity?.id == setId
        }
    }

    private fun noTextOnScreen(text: String) =
        composeRule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty()

    @Test
    fun `DPT-2 DPT-4 a new squat set says Depth not measured on every rep and shows no depth flag, praise or chart, and a saved set keeps its flag`() {
        org.robolectric.Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.acknowledgeDisclaimer(176.0, "")
        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse("this build's default: the phone does not measure squat depth", controller.thresholdsState.value.phoneMeasuresSquatDepth)

        // 1. A new set of the simulated squat (rep 2 is a little high): nothing about depth is flagged
        val newSetId = recordSimulatedSquat(previousSetId = null)
        assertTrue("no depth flag is stored", runBlocking { database.dao().getFaultsForSet(newSetId) }.none { it.faultId == "SQ-1" })
        assertTrue("no depth issue card", composeRule.onAllNodesWithTag("issue_visual_comparison_sq-1").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("tab_reps").performClick()
        for (repNumber in 1..3) {
            composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_depth_not_measured_$repNumber"))
            composeRule.onNodeWithTag("rep_depth_not_measured_$repNumber", useUnmergedTree = true)
                .assertTextEquals(RepCardDepthTexts.DEPTH_NO_AI_FLAG)
            composeRule.onNodeWithTag("rep_flags_$repNumber", useUnmergedTree = true).assertTextEquals(RepCardDepthTexts.NO_FLAGS)
        }
        assertEquals("Depth: not measured", RepCardDepthTexts.DEPTH_NOT_MEASURED)
        assertEquals("No flags", RepCardDepthTexts.NO_FLAGS)
        assertTrue("no rep is called clean", composeRule.onAllNodesWithText("✓ Clean rep").fetchSemanticsNodes().isEmpty())
        // The Video tab's legend lists the lines that are drawn: the depth line is not among them
        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("btn_toggle_overlay_legend").performScrollTo().performClick()
        composeRule.onNodeWithTag("video_overlay_explainers").performScrollTo().assertIsDisplayed()
        assertTrue("the legend is open", !noTextOnScreen("Yellow trail: bar path through the rep"))
        assertTrue("no depth line in the legend", composeRule.onAllNodesWithText(SQUAT_DEPTH_LINE_LEGEND).fetchSemanticsNodes().isEmpty())
        assertTrue(noTextOnScreen("depth line"))
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()

        // 2. With a review that names no strengths, the screen writes the phone's own: none of them is about depth or heels
        val review = runBlocking { database.dao().getLatestReportForSet(newSetId) }!!
        runBlocking { database.dao().insertCoachReport(review.copy(id = 0L, positivesJson = "[]", createdAt = review.createdAt + 1_000L)) }
        openFromHistory(newSetId)
        composeRule.onNodeWithTag("card_what_went_well").performScrollTo().assertIsDisplayed()
        assertTrue("the phone's own strengths are shown", !noTextOnScreen("chest tall"))
        assertTrue("depth is not praised on the set", noTextOnScreen("squat depth"))
        assertTrue("heels are not praised on the set", noTextOnScreen("heels planted"))
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()

        // 3. Trends of the squat, this one set: depth and heels are not written as strengths
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
        composeRule.onNodeWithTag("chip_history_lift_back_squat").performClick()
        composeRule.onNodeWithTag("trends_what_went_well_card").performScrollTo().assertIsDisplayed()
        assertTrue("the squat's other strengths are written", !noTextOnScreen("chest tall"))
        assertTrue("depth is not praised in Trends", noTextOnScreen("squat depth"))
        assertTrue("heels are not praised in Trends", noTextOnScreen("heels planted"))

        // 4. A set as a build before M_DEPTH2 stored it: recorded with the phone's squat checks on, rep 2 flagged
        setAllPhoneSquatChecks(true)
        composeRule.onNodeWithTag("nav_home").performClick()
        val savedSetId = recordSimulatedSquat(previousSetId = newSetId)
        assertTrue("fixture: the saved set has its depth flag", runBlocking { database.dao().getFaultsForSet(savedSetId) }.any { it.faultId == "SQ-1" })
        // With the reading on, its depth issue is shown with the depth picture and its legend
        composeRule.onNodeWithTag("issue_visual_comparison_sq-1").performScrollTo().assertIsDisplayed()
        assertTrue("fixture: the depth picture's legend", !noTextOnScreen("dashed green parallel line"))
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()
        setAllPhoneSquatChecks(false)

        // 5. Opened from History with the reading off: it keeps its depth flag and is not said to be "not measured"
        openFromHistory(savedSetId)
        // Its depth issue card stays, without the depth picture: the frame, and a line saying why nothing is drawn
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("issue_visual_comparison_sq-1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("issue_visual_comparison_sq-1").performScrollTo().assertIsDisplayed()
        assertEquals(
            "the saved set's depth issue says why nothing is drawn",
            1,
            composeRule.onAllNodesWithText(RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON).fetchSemanticsNodes().size
        )
        assertTrue("no legend of a line at knee height", noTextOnScreen("dashed green parallel line"))
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_flags_2"))
        composeRule.onNodeWithTag("rep_flags_2", useUnmergedTree = true)
            .assertTextEquals("⚠ ${FaultDisplayNames.shortLabelForFaultId("SQ-1")}")
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_flags_1"))
        composeRule.onNodeWithTag("rep_flags_1", useUnmergedTree = true).assertTextEquals("✓ Clean rep")
        assertTrue(composeRule.onAllNodesWithText(RepCardDepthTexts.DEPTH_NOT_MEASURED).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()

        // 6. Trends with both sets: no depth tile, no depth chart, no depth badge in the table
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
        composeRule.onNodeWithTag("chip_history_lift_back_squat").performClick()
        composeRule.onNodeWithTag("trends_kpi_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("trends_set_comparison_table").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("kpi_squat_depth").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("trends_squat_depth_chart").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Sway / Depth").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Sway").fetchSemanticsNodes().isNotEmpty())
        assertTrue("no depth badge in the table", noTextOnScreen("cm deep") && noTextOnScreen("cm high") && composeRule.onAllNodesWithText("Parallel").fetchSemanticsNodes().isEmpty())

        // 7. The switch is in Settings (the Threshold Editor), off; one press of "+0.5" turns the reading on
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("switch_developer_mode").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("btn_open_threshold_editor").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_open_threshold_editor").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_threshold_editor").assertIsDisplayed()
        composeRule.onNodeWithTag("threshold_lazy_list").performScrollToNode(hasTestTag("btn_inc_$PHONE_DEPTH_SWITCH"))
        composeRule.onNodeWithTag("threshold_val_$PHONE_DEPTH_SWITCH", useUnmergedTree = true)
            .assertTextContains("Current: 0.0", substring = true)
        composeRule.onNodeWithTag("btn_inc_$PHONE_DEPTH_SWITCH")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val deadline = System.currentTimeMillis() + 10_000L
        while (!controller.thresholdsState.value.phoneMeasuresSquatDepth && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue("one press of +0.5 switches the reading on", controller.thresholdsState.value.phoneMeasuresSquatDepth)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("threshold_val_$PHONE_DEPTH_SWITCH", useUnmergedTree = true)
            .assertTextContains("Current: 0.5", substring = true)
    }

    @Test
    fun `M4 Overhead Press UI flow covers Strict vs Push Press variations, OP-1 telestrator, Personal Baseline, and OVL-4 Ghost Rep`() {
        org.robolectric.Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.acknowledgeDisclaimer(176.0, "")
        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Open Overhead Press Camera -> Options Sheet -> verify Auto-detect, Strict Press, Push Press & OHP FramingGuideCard
        composeRule.onNodeWithTag("btn_start_overhead_press").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()

        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_strict_press").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_push_press").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(controller.setupState.value.variantLockedByUser)
        assertEquals(LiftVariant.PUSH_PRESS, controller.setupState.value.liftVariant)

        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().performClick()
        assertFalse(controller.setupState.value.variantLockedByUser)
        composeRule.onNodeWithTag("framing_guide_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()

        // 2. Record simulated Overhead Press set (3 reps, rep 2 has OP-1 excessive layback) -> Stop & Analyze
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify OP-1 telestrator card on Summary tab
        composeRule.onNodeWithTag("issue_visual_comparison_op-1").performScrollTo().assertIsDisplayed()

        // 3. Reps tab -> verify faulted Rep 2 is not auto-selected as Best Rep, then save OHP Personal Baseline
        composeRule.onNodeWithTag("tab_reps").performClick()
        val refRep = controller.reviewDetailState.value.reps.first { it.isReference }
        assertFalse("Faulted OHP rep 2 must not be auto-selected as Best Rep", refRep.repIndex == 2)

        composeRule.onNodeWithTag("tab_debrief").performClick()
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_save_personal_baseline").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.allBaselinesState.value.isNotEmpty()
        }
        assertEquals(LiftType.OVERHEAD_PRESS.name, controller.allBaselinesState.value.first().lift)

        // 4. Video tab -> toggle OVL-4 Ghost Rep (`chip_toggle_reference_ghost`)
        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("chip_toggle_reference_ghost").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("ovl4_reference_ghost_badge").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `M5 Bench Press UI flow covers Flat Paused Close-Grip and Incline variations, BP-5 telestrator, Personal Baseline, and OVL-4 Ghost Rep`() {
        org.robolectric.Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.acknowledgeDisclaimer(176.0, "")
        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Open Bench Press Camera -> Options Sheet -> verify Auto-detect + all 4 Bench variations & Bench FramingGuideCard
        composeRule.onNodeWithTag("btn_start_bench_press").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()

        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_flat_bench").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_paused_bench").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(controller.setupState.value.variantLockedByUser)
        assertEquals(LiftVariant.PAUSED_BENCH, controller.setupState.value.liftVariant)

        composeRule.onNodeWithTag("chip_setup_variant_close_grip_bench").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_incline_bench").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().performClick()
        assertFalse(controller.setupState.value.variantLockedByUser)
        composeRule.onNodeWithTag("framing_guide_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()

        // 2. Record simulated Bench Press set (3 reps, rep 2 has BP-5 chest bounce) -> Stop & Analyze
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify BP-5 telestrator card on Summary tab
        composeRule.onNodeWithTag("issue_visual_comparison_bp-5").performScrollTo().assertIsDisplayed()

        // 3. Reps tab -> verify faulted Rep 2 is not auto-selected as Best Rep, then save Bench Personal Baseline
        composeRule.onNodeWithTag("tab_reps").performClick()
        val refRep = controller.reviewDetailState.value.reps.first { it.isReference }
        assertFalse("Faulted Bench rep 2 must not be auto-selected as Best Rep", refRep.repIndex == 2)

        composeRule.onNodeWithTag("tab_debrief").performClick()
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_save_personal_baseline").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.allBaselinesState.value.isNotEmpty()
        }
        assertEquals(LiftType.BENCH_PRESS.name, controller.allBaselinesState.value.first().lift)

        // 4. Video tab -> toggle OVL-4 Ghost Rep (`chip_toggle_reference_ghost`)
        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("chip_toggle_reference_ghost").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("ovl4_reference_ghost_badge").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi", fontScale = 1.35f)
    fun `M6 Hybrid VBT Trends Charts and Tables, Post-Set Weight Logger, Hands-Free Voice Commands, Large FontScale, and TalkBack Semantics`() {
        org.robolectric.Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.acknowledgeDisclaimer(176.0, "")
        // DPT-1 / DPT-4: this flow shows the squat depth chart of Trends, so the phone's reading is switched on
        setPhoneDepthReading(true)
        val fakeVoice = controller.voiceCommandSource as com.example.formcoach.audio.FakeVoiceCommandSource
        val fakeSpeaker = controller.summarySpeaker as com.example.formcoach.audio.FakeSummarySpeaker

        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Settings -> enable Hands-Free Voice Commands & Between-Rep AI Enrichment (verifying TalkBack OnClick semantics)
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("switch_voice_commands")
            .performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("switch_voice_commands").fetchSemanticsNodes().isNotEmpty() &&
                controller.appSettingsState.value.voiceCommandsEnabled
        }
        composeRule.onNodeWithTag("switch_post_rep_enrichment")
            .performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("switch_post_rep_enrichment").fetchSemanticsNodes().isNotEmpty() &&
                controller.appSettingsState.value.postRepEnrichmentEnabled
        }

        // 2. Open Back Squat Camera -> trigger "Coach, start" hands-free voice command!
        composeRule.onNodeWithTag("nav_home").performClick()
        val stopsBeforeCamera = fakeSpeaker.stopCount
        composeRule.onNodeWithTag("btn_start_back_squat").performScrollTo().performClick()
        assertTrue("entering the camera silences review audio", fakeSpeaker.stopCount > stopsBeforeCamera)
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.waitForIdle()
        assertTrue("SpeechRecognizer must listen in FRAMING when voiceCommandsEnabled", fakeVoice.isActivelyListeningFlow.value)

        // TRK-1..3: "Coach, check camera" before the set is answered out loud and on screen, also when all is well
        fakeCuePlayer.playedCues.clear()
        assertEquals(
            com.example.formcoach.core.voice.VoiceCommand.CHECK_CAMERA,
            fakeVoice.simulateSpokenTranscript("Coach, check camera")
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("tracking_check_result").fetchSemanticsNodes().isNotEmpty()
        }
        // The file-source preview shows a standing side squat. Speak and display the same caution once.
        val expectedCheck = com.example.formcoach.core.pose.TrackingCheck.SQUAT_SIDE_ON_MESSAGE
        assertEquals(listOf(expectedCheck), fakeCuePlayer.playedCues.map { it.text })
        composeRule.onNodeWithText(expectedCheck).assertIsDisplayed()
        composeRule.onNodeWithText("Tracking looks good.").assertDoesNotExist()
        assertTrue("the check does not start the set", composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isEmpty())

        assertEquals(
            com.example.formcoach.core.voice.VoiceCommand.START_SET,
            fakeVoice.simulateSpokenTranscript("Coach, start")
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        // During the set the command is not listened for (TRK-4 speaks on its own if the first rep was lost)
        assertEquals(null, fakeVoice.simulateSpokenTranscript("Coach, check camera"))
        // Verify TalkBack semantics on live rep counter AND verify SpeechRecognizer stays continuously listening during recording!
        val repHudSemantics = composeRule.onNodeWithTag("hud_rep_counter").fetchSemanticsNode()
        assertTrue(
            repHudSemantics.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }
                .any { it.contains("Completed reps") }
        )
        assertTrue(
            "SpeechRecognizer must stay continuously active during recording so 'Coach, end set' works from the rack",
            fakeVoice.isActivelyListeningFlow.value
        )

        // Trigger "Coach, end set" hands-free from the rack (testing ASR homophone "Coatch, and set" too!)
        assertEquals(
            com.example.formcoach.core.voice.VoiceCommand.END_SET,
            fakeVoice.simulateSpokenTranscript("Coatch, end set")
        )
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("Streaming summary should speak aloud on set completion", fakeSpeaker.spokenSummaries.isNotEmpty())
        // TRK-4: the camera followed the first rep, so nothing was said about losing the lifter
        assertTrue(fakeCuePlayer.playedCues.none { it.text.contains("lost sight") })
        assertFalse("SpeechRecognizer must turn off on Review screen", fakeVoice.isActivelyListeningFlow.value)

        // 3. Optional Post-Set Weight Logger ("+ Log Weight" -> 140 kg), First/Last/% Slowdown Strip & VBT Rep Table
        composeRule.onNodeWithTag("review_speed_breakdown").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_post_set_log_weight").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("input_post_set_weight").performTextClearance()
        composeRule.onNodeWithTag("input_post_set_weight").performTextInput("140")
        composeRule.onNodeWithTag("btn_save_post_set_weight").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("chip_post_set_log_weight").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity?.load == 140.0
        }

        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("review_vbt_summary_card"))
        composeRule.onNodeWithTag("review_vbt_summary_card").assertIsDisplayed()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("vbt_rep_row_1"))
        composeRule.onNodeWithTag("vbt_rep_row_1").assertIsDisplayed()
        // The per-rep table says what its columns mean (each row is one rep; the set average is above it)
        composeRule.onNodeWithTag("vbt_rep_table_explainer").assertExists()
        // Owner decision 2026-11-16: no "fastest moment inside a rep" column
        assertTrue(composeRule.onAllNodesWithText("Fastest").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("Each row is one rep", substring = true).assertExists()
        composeRule.onNodeWithText("Speed m/s").assertExists()
        composeRule.onNodeWithText("vs best").assertExists()

        // 5. History -> verify Set Log shows per-set Avg / 1st -> Last / % slowdown, then switch to Trends & VBT
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        val loggedSetId = controller.allSetsState.value.first().id
        composeRule.onNodeWithTag("history_speeds_$loggedSetId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
        // "All Lifts" in Trends = one card per variation (never mixed); open the squat's trends
        composeRule.onNodeWithTag("trends_variant_overview").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_history_lift_back_squat").performClick()

        composeRule.onNodeWithTag("trends_kpi_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("kpi_clean_rep_rate").assertIsDisplayed()
        composeRule.onNodeWithTag("kpi_best_velocity").assertIsDisplayed()
        composeRule.onNodeWithTag("trends_vbt_range_chart").performScrollTo().assertIsDisplayed()
        val vbtChartSemantics = composeRule.onNodeWithTag("trends_vbt_range_chart").fetchSemanticsNode()
        assertTrue(
            vbtChartSemantics.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }
                .any { it.contains("Velocity range chart") }
        )
        composeRule.onNodeWithTag("trends_what_went_well_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_focus_next_set_card").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Next-set cue", substring = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("trends_bar_drift_chart").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_squat_depth_chart").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_set_comparison_table").performScrollTo().assertIsDisplayed()

        // Filter by logged 140 kg load
        composeRule.onNodeWithTag("chip_toggle_load_filter").performClick()
        composeRule.onNodeWithTag("input_history_min_load").performTextInput("135")
        composeRule.onNodeWithTag("input_history_max_load").performTextInput("145")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trends_table_row_$loggedSetId").performScrollTo().assertIsDisplayed()
    }
}
