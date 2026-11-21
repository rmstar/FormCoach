package com.example.formcoach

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

    @Test
    fun `FRM-2 CountOnlyRepsCard shows 35-55 oblique bench guidance by default and prefers Gemini camera_feedback when AI reviewed`() {
        // 1. Standalone default bench guidance
        composeRule.setContent {
            CountOnlyRepsCard(
                repCount = 8,
                liftType = LiftType.BENCH_PRESS
            )
        }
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
