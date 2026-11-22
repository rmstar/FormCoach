package com.example.formcoach

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.ui.SetAnalysisNoticeCard
import com.example.formcoach.ui.SetAnalysisNotices
import com.example.formcoach.ui.CountOnlyRepsCard
import com.example.formcoach.ui.HistoryScreen
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SetReviewDetailState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-HISTORY, FRM-2, REP-AI-2, GEM-4, GEM-18:
 * Verifies History delete confirmation dialog (preventing accidental single-tap deletion),
 * CountOnlyRepsCard oblique bench guidance + Gemini camera_feedback precedence, and
 * PostSetReviewScreen actionable timeout/error retry notice without leaking raw exceptions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class BenchBugsUiAndHistoryRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun benchSet(
        id: Long = 26L,
        status: String = "rules_only",
        countOnlyReps: Int = 10,
        videoUri: String? = "/tmp/fake_bench_trimmed.mp4"
    ): SetEntity = SetEntity(
        id = id,
        sessionId = 1L,
        lift = LiftType.BENCH_PRESS.name,
        variant = LiftVariant.INCLINE_BENCH.name,
        load = 135.0,
        units = "lb",
        targetReps = null,
        cueMode = "MODE_A",
        cameraFacing = "REAR",
        nearSide = "LEFT",
        framingStatus = "GREEN",
        scalePxPerCm = 3.5,
        videoUri = videoUri,
        videoDurationMs = 35_000L,
        trimmedStartMs = 0L,
        trimmedEndMs = 35_000L,
        recordingFps = 30,
        poseFpsStatsJson = "{}",
        status = status,
        createdAt = 1_795_000_000_000L,
        countOnlyReps = countOnlyReps
    )

    private fun reportEntity(
        setId: Long = 26L,
        mode: String = "rules_only",
        cameraFeedback: String? = null,
        schemaFailedRawOutput: String? = null
    ): CoachReportEntity = CoachReportEntity(
        setId = setId,
        model = if (mode == "rules_only") "rules-only" else "test-model",
        mode = mode,
        requestTokenEstimate = 0,
        latencyMs = 0L,
        timeToSummaryMs = 0L,
        rawJson = "{}",
        schemaFailedRawOutput = schemaFailedRawOutput,
        summary = "Counted 10 bench press reps.",
        issuesJson = "[]",
        positivesJson = "[]",
        nextSetFocus = "Place the camera at a 35°–55° angle.",
        safetyFlag = false,
        disagreementNotes = null,
        cameraFeedback = cameraFeedback,
        createdAt = 1_795_000_010_000L
    )

    @Test
    fun `UI-HISTORY tapping Delete opens confirmation dialog, Cancel preserves set, Confirm deletes it`() {
        val deletedIds = mutableListOf<Long>()
        val sets = listOf(
            benchSet(id = 26L, status = "analyzed"),
            benchSet(id = 28L, status = "rules_only")
        )
        composeRule.setContent {
            HistoryScreen(
                sets = sets,
                repCountsBySetId = mapOf(26L to 10, 28L to 0),
                onSelectSet = {},
                onDeleteSet = { deletedIds += it }
            )
        }

        // Single tap on Delete must NOT delete immediately — it must open the confirmation dialog
        composeRule.onNodeWithTag("btn_history_delete_26").performClick()
        assertTrue("Set must not be deleted before user confirms", deletedIds.isEmpty())
        composeRule.onNodeWithTag("dialog_confirm_delete_set").assertIsDisplayed()
        composeRule.onNodeWithText("Delete this set?").assertIsDisplayed()

        // Tapping Cancel closes dialog without deleting
        composeRule.onNodeWithTag("btn_cancel_delete_set").performClick()
        assertTrue("Cancelling dialog must preserve set", deletedIds.isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("dialog_confirm_delete_set").fetchSemanticsNodes().isEmpty())

        // Re-tap Delete and confirm -> deletes exactly set 26
        composeRule.onNodeWithTag("btn_history_delete_26").performClick()
        composeRule.onNodeWithTag("btn_confirm_delete_set").performClick()
        assertEquals(listOf(26L), deletedIds)
    }

    private fun aiEstimatedSet(): SetEntity = benchSet(id = 45L, status = "analyzed", countOnlyReps = 8).copy(
        trimmedStartMs = 2_000L,
        analysisSource = "AI_ESTIMATE",
        analysisReason = "NO_REPS_FOUND",
        aiDetectedLift = LiftType.BENCH_PRESS.name,
        // Raw recording time; the clip starts 2 s in, so the first rep is at 0:07-0:10 of the clip.
        aiRepTimesJson = (0 until 8).joinToString(prefix = "[", postfix = "]") {
            """{"startMs":${9_000 + it * 5_000},"endMs":${12_000 + it * 5_000}}"""
        }
    )

    @Test
    fun `FB-5 FB-7 an AI-estimated set says so, lists the reps the AI counted and plays one when tapped`() {
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(setEntity = aiEstimatedSet(), report = reportEntity(setId = 45L, mode = "deep")),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                initialTab = 1,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        // One compact line by default; the reason is one tap away and is said once, in the count card.
        assertTrue(composeRule.onAllNodesWithTag("text_set_analysis", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("review_count_only_reason", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_count_only_reason", useUnmergedTree = true)
            .assertTextContains("AI estimate. The phone could not find your reps in this recording", substring = true)
        // Tapping again folds it away
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        assertTrue(composeRule.onAllNodesWithTag("review_count_only_reason", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // No model name in what the lifter reads
        assertTrue(composeRule.onAllNodesWithText("gemini", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("text_not_measured_bar_speed", useUnmergedTree = true)
            .assertTextContains("Bar speed is not shown for this set", substring = true)
        composeRule.onNodeWithTag("ai_rep_row_1").assertExists()
        composeRule.onNodeWithText("0:07 – 0:10 · AI estimate", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("ai_rep_row_2").assertExists()
        assertTrue(composeRule.onAllNodesWithTag("btn_undo_lift_relabel").fetchSemanticsNodes().isEmpty())

        // Tapping a rep goes to the video
        composeRule.onNodeWithTag("ai_rep_row_1").performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("reps_lazy_list").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `FB-5 the bar path view of a set that was not measured says why instead of being blank`() {
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(setEntity = aiEstimatedSet(), report = reportEntity(setId = 45L, mode = "deep")),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                initialTab = 3,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("text_not_measured_bar_path", useUnmergedTree = true)
            .assertTextContains("Bar path is not shown for this set: nothing was measured on the phone", substring = true)
    }

    @Test
    fun `the video can be shown full screen, which hides the header cards and the bottom buttons`() {
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(setEntity = aiEstimatedSet(), report = reportEntity(setId = 45L, mode = "deep")),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                initialTab = 2,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("review_count_only_card").assertExists()
        composeRule.onNodeWithTag("btn_review_go_history").assertExists()
        composeRule.onNodeWithTag("btn_video_fullscreen").assertTextContains("Full screen", substring = true)

        composeRule.onNodeWithTag("btn_video_fullscreen").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("review_count_only_card").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("btn_review_go_history").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("btn_video_fullscreen").assertTextContains("Exit full screen")

        composeRule.onNodeWithTag("btn_video_fullscreen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_count_only_card").assertExists()
        composeRule.onNodeWithTag("btn_review_go_history").assertExists()
    }

    @Test
    fun `FB-4 a relabelled set says what it was filmed as and Undo reports the set`() {
        val undone = mutableListOf<Long>()
        val relabelled = benchSet(id = 38L, status = "analyzed", countOnlyReps = 0).copy(
            lift = LiftType.DEADLIFT.name,
            variant = LiftVariant.CONVENTIONAL.name,
            filmedAsLift = LiftType.BACK_SQUAT.name
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(setEntity = relabelled, report = reportEntity(setId = 38L, mode = "deep")),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onUndoLiftRelabel = { undone += it },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("text_lift_relabel", useUnmergedTree = true).assertTextContains(
            "Filmed as ${LiftType.BACK_SQUAT.displayName}, analyzed as ${LiftType.DEADLIFT.displayName}.",
            substring = true
        )
        composeRule.onNodeWithTag("btn_undo_lift_relabel").performClick()
        assertEquals(listOf(38L), undone)
    }

    @Test
    fun `FB-7 a set measured on the phone shows no analysis notice and history labels an AI estimate`() {
        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                SetAnalysisNoticeCard(set = benchSet(id = 26L, status = "analyzed", countOnlyReps = 0), onUndoRelabel = {})
                androidx.compose.material3.Text(
                    SetAnalysisNotices.historyRepLabel(aiEstimatedSet(), 8).orEmpty(),
                    modifier = androidx.compose.ui.Modifier.testTag("label_under_test")
                )
            }
        }
        assertTrue(composeRule.onAllNodesWithTag("card_set_analysis_notice").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("label_under_test").assertTextContains("8 reps (AI estimate)")
        // A count the phone made itself keeps its own label.
        assertEquals(null, SetAnalysisNotices.historyRepLabel(benchSet(id = 16L, countOnlyReps = 7), 7))
        assertEquals("0:07", SetAnalysisNotices.clipTime(7_000L))
        assertEquals("1:15", SetAnalysisNotices.clipTime(75_400L))
    }

    @Test
    fun `FRM-2 CountOnlyRepsCard shows 35-55 oblique bench guidance by default and prefers Gemini camera_feedback when AI reviewed`() {
        // 1. Standalone default bench guidance
        composeRule.setContent {
            CountOnlyRepsCard(
                repCount = 8,
                liftType = LiftType.BENCH_PRESS
            )
        }
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_count_only_fix", useUnmergedTree = true)
            .assertTextContains("35°–55°", substring = true)
        composeRule.onNodeWithTag("review_count_only_fix", useUnmergedTree = true)
            .assertTextContains("bench-pad height", substring = true)
    }

    @Test
    fun `REP-AI-2 PostSetReviewScreen count-only card displays Gemini camera_feedback over generic fallback`() {
        val geminiCameraTip = "Move out from straight behind your feet to a 45° diagonal so your elbows stay clear."
        val state = SetReviewDetailState(
            setEntity = benchSet(id = 28L, status = "analyzed", countOnlyReps = 10),
            report = reportEntity(
                setId = 28L,
                mode = "deep",
                cameraFeedback = geminiCameraTip
            )
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = state,
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_count_only_fix", useUnmergedTree = true)
            .assertTextContains(geminiCameraTip, substring = true)
    }

    @Test
    fun `GEM-4 and GEM-18 PostSetReviewScreen surfaces timeout Retry notice without leaking raw exception or model id`() {
        val retriedIds = mutableListOf<Long>()
        val state = SetReviewDetailState(
            setEntity = benchSet(id = 28L, status = "rules_only", countOnlyReps = 10),
            report = reportEntity(
                setId = 28L,
                mode = "rules_only",
                schemaFailedRawOutput = "SocketTimeoutException: timeout"
            )
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = state,
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onAnalyzeNow = { retriedIds += it },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }

        // Promoted to the top of the Coach tab (visible above the fold without scrolling)
        composeRule.onNodeWithTag("card_run_carbon_review").assertIsDisplayed()
        composeRule.onNodeWithText("AI Video Review Timed Out", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_carbon_review").assertTextContains("Retry", substring = false)
        // Consumer UI must never leak raw exception class names or internal model IDs
        assertTrue(composeRule.onAllNodesWithText("SocketTimeoutException", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("gemini-4-carbon", substring = true).fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("btn_run_carbon_review").performClick()
        assertEquals(listOf(28L), retriedIds)
    }

    @Test
    fun `GEM-4 HTTP 503 high-demand shows AI Service Busy above the fold with Retry and Quick AI buttons`() {
        val deepRetries = mutableListOf<Long>()
        val flashRetries = mutableListOf<Long>()
        val busyState = SetReviewDetailState(
            setEntity = benchSet(id = 28L, status = "rules_only", countOnlyReps = 7),
            report = reportEntity(
                setId = 28L,
                mode = "rules_only",
                schemaFailedRawOutput = """HTTP 503: {"error":{"code":503,"message":"This model is currently experiencing high demand.","status":"UNAVAILABLE"}}"""
            )
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = busyState,
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onAnalyzeNow = { deepRetries += it },
                onQuickFlashDebrief = { flashRetries += it },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("card_run_carbon_review").assertIsDisplayed()
        composeRule.onNodeWithText("AI Service Busy", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_carbon_review").assertTextContains("Retry", substring = false)
        composeRule.onNodeWithTag("btn_quick_flash_retry").assertTextContains("Quick AI", substring = false)
        // Never leak raw HTTP JSON error details
        assertTrue(composeRule.onAllNodesWithText("UNAVAILABLE", substring = true).fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("btn_run_carbon_review").performClick()
        composeRule.onNodeWithTag("btn_quick_flash_retry").performClick()
        assertEquals(listOf(28L), deepRetries)
        assertEquals(listOf(28L), flashRetries)
    }

    @Test
    fun `GEM-4 generic AI failure shows Couldn't Finish banner above the fold`() {
        val failedState = SetReviewDetailState(
            setEntity = benchSet(id = 29L, status = "rules_only", countOnlyReps = 8),
            report = reportEntity(
                setId = 29L,
                mode = "rules_only",
                schemaFailedRawOutput = "HTTP 500: internal server error"
            )
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = failedState,
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("card_run_carbon_review").assertIsDisplayed()
        composeRule.onNodeWithText("AI Video Review Couldn't Finish", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_carbon_review").assertTextContains("Retry", substring = false)
    }

    @Test
    fun `UI-HISTORY HistoryScreen shows AI Retry Needed badge when latest report failed instead of plain Rep Count Only`() {
        val sets = listOf(
            benchSet(id = 28L, status = "rules_only", countOnlyReps = 7),
            benchSet(id = 30L, status = "rules_only", countOnlyReps = 5)
        )
        composeRule.setContent {
            HistoryScreen(
                sets = sets,
                repCountsBySetId = mapOf(28L to 0, 30L to 0),
                aiRetryNeededSetIds = setOf(28L),
                onSelectSet = {}
            )
        }
        composeRule.onNodeWithText("AI Retry Needed").assertIsDisplayed()
        composeRule.onNodeWithText("Rep Count Only").assertIsDisplayed()
    }
}
