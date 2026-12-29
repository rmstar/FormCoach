package com.example.formcoach

import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.formcoach.gemini.FakeGeminiClient
import kotlinx.coroutines.launch
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PRD Section 15.2 (#4 UI / End-to-End Tests on Device & Emulator):
 * Verifies:
 * 1) Default Consumer UX (no developer clutter, no weight/target-rep fields, quiet camera framing,
 *    inline Start-vs-Fault comparison card, horizontal feedback buttons, 0.5x slow-motion snippet player).
 * 2) Optional Developer Mode toggle in Settings unlocking Self-Test (8-point hardware check),
 *    Threshold Editor, Diagnostics Export, Ground Truth Labeler, Request Inspector, and Replayer.
 * 3) Activity recreation preserving state.
 */
@RunWith(AndroidJUnit4::class)
class FormCoachEmulatorEndToEndTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun configureDeterministicPipeline() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.controller.geminiClient = FakeGeminiClient()
            activity.controller.preferLiveCameraByDefault = false
            activity.controller.updateSetupState { it.copy(startCountdownSec = 0) }
        }
    }

    @Test
    fun scriptedEndToEndJourneyOnFileFrameSourceAndRecreation() {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runCatching {
                composeRule.onAllNodesWithTag("screen_first_launch").fetchSemanticsNodes().isNotEmpty() ||
                    composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
        }
        // 1. First Launch (if not yet acknowledged) -> Home
        if (composeRule.onAllNodesWithTag("screen_first_launch").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("input_lifter_height").performTextClearance()
            composeRule.onNodeWithTag("input_lifter_height").performTextInput("180")
            composeRule.onNodeWithTag("btn_accept_disclaimer").performScrollTo().performClick()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()

        // 2. Lifter Profile screen round-trip via Settings (clean height + experience, no weight units)
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("btn_settings_profile").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_lifter_profile").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_profile_units_kg").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_save_profile").performClick()
        composeRule.onNodeWithTag("nav_home").performClick()
        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()

        // 3. Home -> Direct Deadlift Camera Launch -> Quiet Framing -> Simplified Options Sheet -> Record -> Stop
        composeRule.onNodeWithTag("btn_start_deadlift").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_camera_angle_guide").assertIsDisplayed()
        composeRule.onNodeWithTag("skeleton_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_last_cue").assertDoesNotExist()
        composeRule.onNodeWithTag("badge_recording_active").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_record_shutter").assertIsDisplayed()

        // Verify simplified Options sheet has zero weight/rep inputs and pinned Done button
        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()
        composeRule.onNodeWithTag("input_set_load").assertDoesNotExist()
        composeRule.onNodeWithTag("input_target_reps").assertDoesNotExist()
        composeRule.onNodeWithTag("framing_guide_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_close_set_options").assertIsDisplayed().performClick()

        // Verify Voice On / Muted toggle chip on Camera dock (no confusing Dim button on camera dock)
        composeRule.onNodeWithTag("chip_dim_preview").assertDoesNotExist()
        composeRule.onNodeWithTag("chip_voice_mute_toggle").performClick()
        composeRule.onNodeWithTag("chip_voice_mute_toggle").performClick()

        // Tap Record Shutter -> REC camera badge & Stop button appear
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.onNodeWithTag("badge_recording_active").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("chip_preview_ovl8_ghost").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("chip_preview_ovl8_ghost").performClick()
        composeRule.onNodeWithTag("ovl8_setup_ghost_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        // 4. Consumer Post-Set Review: Inline Before-vs-Fault comparison, horizontal feedback, Slow-Mo snippet, Reps, Bar Path
        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("review_summary_text").assertIsDisplayed()
        composeRule.onNodeWithTag("issue_visual_comparison_dl-7").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_issue_up_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_feedback_up").performScrollTo().performClick()

        // Watch Slow-Motion Snippet (0.5x) on Video tab
        composeRule.onNodeWithTag("btn_play_snippet_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("snippet_video_player").assertIsDisplayed()
        composeRule.onNodeWithTag("row_video_issues").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_issue_caption").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("playback_overlay_controls").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_frame_next").performScrollTo().performClick()

        // Reps tab & Voice Cues modal (CUE-10: the button exists only when a cue's audio actually played)
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("rep_row_1").assertIsDisplayed()
        if (composeRule.onAllNodesWithTag("btn_why_cue_log").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("btn_why_cue_log").performClick()
            composeRule.onNodeWithTag("btn_close_why_dialog").performClick()
        }

        // Bar Path Comparison Tab
        composeRule.onNodeWithTag("tab_bar_path").performClick()
        composeRule.onNodeWithTag("bar_path_comparison_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_content_bar_path").performScrollToNode(hasTestTag("bar_path_rep_row_1"))
        composeRule.onNodeWithTag("bar_path_rep_row_1").assertIsDisplayed()

        // 5. Activity recreation mid-review preserves navigation state
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty()
        }

        // 6. Settings -> API key (only populate test key if no real key is saved), Count Reps Aloud, then enable Developer Mode
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("screen_settings").assertIsDisplayed()
        var hadExistingRealKey = false
        composeRule.activityRule.scenario.onActivity { activity ->
            val current = activity.controller.settingsRepository.apiKeyStore.getApiKey()
            hadExistingRealKey = current.startsWith("AIzaSy") && !current.contains("emulator_test_key")
        }
        if (!hadExistingRealKey) {
            composeRule.onNodeWithTag("input_settings_api_key").performScrollTo().performTextInput("AIza_emulator_test_key")
            composeRule.onNodeWithTag("btn_save_api_key").performScrollTo().performClick()
            // Allow Pixel Gboard IME window-inset animation to settle after focus clear
            Thread.sleep(400L)
            composeRule.waitForIdle()
        }
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.controller.geminiClient = FakeGeminiClient()
            activity.controller.preferLiveCameraByDefault = false
            activity.controller.updateSetupState { it.copy(startCountdownSec = 0) }
        }
        composeRule.onNodeWithTag("switch_count_reps_aloud").performScrollTo().performClick()

        // Turn ON Developer Mode to verify 8-point hardware Self-Test, Threshold Editor, Diagnostics, Usage, Inspector, & Replayer
        if (composeRule.onAllNodesWithTag("nav_replayer").fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag("switch_developer_mode").performScrollTo().performClick()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("nav_replayer").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_open_threshold_editor").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_threshold_editor").assertIsDisplayed()
        composeRule.onNodeWithTag("threshold_lazy_list")
            .performScrollToNode(hasTestTag("btn_inc_dl1BarMidfootMaxOffsetCm"))
        composeRule.onNodeWithTag("btn_inc_dl1BarMidfootMaxOffsetCm").performClick()
        composeRule.onNodeWithTag("btn_reset_thresholds").performClick()
        composeRule.onNodeWithTag("btn_threshold_back").performClick()

        composeRule.onNodeWithTag("btn_export_diagnostics").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("txt_exported_diagnostics").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("btn_settings_selftest").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_self_test").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_self_test").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("self_test_summary").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.activityRule.scenario.onActivity { activity ->
            val stReport = activity.controller.selfTestReport.value
            assertNotNull("Expected non-null DeviceSelfTestReport", stReport)
            Log.i(
                "FormCoachSelfTest",
                "DEVICE=${stReport!!.deviceModel} SDK=${stReport.androidSdkInt} THERMAL=${stReport.thermalStatus} ALL_PASSED=${stReport.allPassed} ITEMS=${stReport.items}"
            )
            assertTrue("Expected all 9 DEV-10 self-test checks to pass: ${stReport.items}", stReport.allPassed)
        }

        composeRule.onNodeWithTag("nav_replayer").performClick()
        composeRule.onNodeWithTag("screen_replayer").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_replay_preset_1").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("replayer_result_card").fetchSemanticsNodes().isNotEmpty()
        }

        // Turn Developer Mode back OFF before finishing so app state remains clean consumer mode
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("switch_developer_mode").performScrollTo().performClick()

        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        val firstSetId = composeRule.activity.controller.allSetsState.value.first().id
        composeRule.onNodeWithTag("history_timestamp_$firstSetId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("history_reps_$firstSetId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_history_watch_video_$firstSetId").assertIsDisplayed()

        // 7. M3 Back Squat End-to-End Flow: 5 Squat Variations, Pin Best Rep, Personal Baseline, and OVL-4 Ghost Rep
        // DPT-1 (M_DEPTH2): this E2E flow checks the SQ-1 depth card and Trends depth chart, so enable the phone
        // depth switch for this fixture and restore it at cleanup (matches FormCoachUiFlowRobolectricTest).
        var priorDepthSwitch = 0.0
        composeRule.activityRule.scenario.onActivity { activity ->
            priorDepthSwitch = activity.controller.thresholdsState.value.sq1PhoneDepthEnabled
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                activity.controller.settingsRepository.updateThreshold("sq1PhoneDepthEnabled", 1.0)
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.activity.controller.thresholdsState.value.phoneMeasuresSquatDepth
        }
        composeRule.onNodeWithTag("nav_home").performClick()
        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_start_back_squat").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()

        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_ssb").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_box_ssb").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chip_squat_depth_competition").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()

        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(600L)
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("issue_visual_comparison_sq-1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_save_personal_baseline").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.activity.controller.allBaselinesState.value.isNotEmpty()
        }

        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("btn_pin_rep_1").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("btn_toggle_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("chip_toggle_reference_ghost").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("ovl4_reference_ghost_badge").performScrollTo().assertIsDisplayed()

        // 8. M4 Overhead Press End-to-End Flow: Strict vs Push Press Variations, OP-1 Telestrator, and OVL-4 Ghost Rep
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_start_overhead_press").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()

        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_strict_press").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_push_press").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()

        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(600L)
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("issue_visual_comparison_op-1").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("btn_toggle_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("chip_toggle_reference_ghost").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("ovl4_reference_ghost_badge").performScrollTo().assertIsDisplayed()

        // 9. M5 Bench Press End-to-End Flow: Flat / Paused / Close-Grip / Incline Variations, BP-5 Telestrator, and OVL-4 Ghost Rep
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_start_bench_press").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()

        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("sheet_set_options").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_flat_bench").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_paused_bench").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_close_grip_bench").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_incline_bench").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_setup_variant_auto").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()

        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule.onAllNodesWithTag("hud_rep_counter").fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(600L)
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()

        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("issue_visual_comparison_bp-5").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("tab_video_overlay").performClick()
        composeRule.onNodeWithTag("btn_toggle_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("chip_toggle_reference_ghost").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("ovl4_reference_ghost_badge").performScrollTo().assertIsDisplayed()

        // 10. M6 Longitudinal Trends, VBT Analytics & NFR Hardware Metrics Verification
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("review_vbt_summary_card"))
        composeRule.onNodeWithTag("review_vbt_summary_card").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.onNodeWithTag("screen_history").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
        composeRule.onNodeWithTag("btn_trends_variation_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("trends_chart_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_what_went_well_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_squat_depth_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_trends_compare_sets").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_compare_sets").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_compare_back").performClick()

        val rt = Runtime.getRuntime()
        val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
        val maxHeapMb = rt.maxMemory() / (1024.0 * 1024.0)
        android.util.Log.i(
            "FormCoachNFR",
            String.format(java.util.Locale.US, "JVM Heap used=%.1f MB / max=%.1f MB", usedHeapMb, maxHeapMb)
        )

        // Clean up test baseline and restore squat depth switch so device profile stays clean
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.controller.allBaselinesState.value.forEach { bl ->
                activity.controller.deleteBaseline(bl.id)
            }
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                activity.controller.settingsRepository.updateThreshold("sq1PhoneDepthEnabled", priorDepthSwitch)
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.activity.controller.thresholdsState.value.sq1PhoneDepthEnabled == priorDepthSwitch
        }
    }
}
