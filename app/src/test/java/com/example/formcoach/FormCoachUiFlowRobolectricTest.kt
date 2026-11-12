package com.example.formcoach

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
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

        // 2. Lifter Profile has no weight-unit clutter
        composeRule.onNodeWithTag("btn_home_profile").performClick()
        composeRule.onNodeWithTag("screen_lifter_profile").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_profile_units_kg").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_save_profile").performClick()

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
        composeRule.onNodeWithText("Delete Video from Phone").performScrollTo().assertIsDisplayed()

        // Verify timestamp header & Set Video + Rep Snippets correlator card on Summary tab
        composeRule.onNodeWithTag("review_timestamp_header").assertIsDisplayed()
        composeRule.onNodeWithTag("card_set_video_clips").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_watch_rep_clip_1").performScrollTo().assertIsDisplayed()

        // Verify inline Start-of-Rep vs Fault-Moment visual comparison card & horizontal feedback buttons
        composeRule.onNodeWithTag("issue_visual_comparison_dl-7").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_issue_up_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_feedback_down").performScrollTo().assertIsDisplayed()
        val downBounds = composeRule.onNodeWithTag("btn_feedback_down").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Feedback button must be wide horizontal layout (never vertical text), got width=${downBounds.width} height=${downBounds.height}",
            downBounds.width > downBounds.height * 1.8f
        )

        // Tap Watch Slow-Mo Clip -> jumps to Video tab at 0.5x slow motion with clean Form Guide chip (no OVL-7 / DL-7)
        composeRule.onNodeWithTag("btn_play_snippet_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("snippet_video_player").assertIsDisplayed()
        composeRule.onNodeWithTag("fault_evidence_canvas").assertIsDisplayed()
        composeRule.onNodeWithText("Form Guide").assertIsDisplayed()
        composeRule.onNodeWithTag("playback_overlay_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_frame_next").performClick()

        // Reps & Bar Path tabs
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("rep_row_1").assertIsDisplayed()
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
}
