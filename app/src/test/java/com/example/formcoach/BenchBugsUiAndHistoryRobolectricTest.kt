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
import com.example.formcoach.core.pose.FollowScore
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.ui.AngleTipsChip
import com.example.formcoach.ui.CameraFollowNotes
import com.example.formcoach.ui.LastSetCameraCard
import com.example.formcoach.ui.SetAnalysisNoticeCard
import com.example.formcoach.ui.SetAnalysisNotices
import com.example.formcoach.ui.CountOnlyRepsCard
import com.example.formcoach.ui.HistoryScreen
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SetReviewDetailState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `FRG-3 FRG-6 CountOnlyRepsCard carries no camera recipe`() {
        composeRule.setContent {
            CountOnlyRepsCard(
                repCount = 8,
                liftType = LiftType.BENCH_PRESS
            )
        }
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_count_only_reason", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("review_count_only_fix", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("35°–55°", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    private fun followJson(seen: Double, lifterHeight: Double): String = FollowScoreCalculator.encode(
        FollowScore(
            lift = LiftType.BENCH_PRESS.name,
            seenByPart = mapOf("SHOULDERS" to 0.99, "ELBOWS" to seen, "HANDS" to 0.97),
            score = seen,
            leastSeenPart = "ELBOWS",
            lifterHeightFraction = lifterHeight,
            frames = 600,
            overReps = true
        )
    )

    private fun showReview(set: SetEntity, cameraFeedback: String?, mode: String = "deep") {
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    report = reportEntity(setId = set.id, mode = mode, cameraFeedback = cameraFeedback)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
    }

    @Test
    fun `FRG-3 FRG-4 FRG-6 review of a poorly followed small bench set says move closer and shows the AI camera feedback`() {
        val aiTip = "The plates hide your elbows for most of the set."
        showReview(
            benchSet(id = 28L, status = "analyzed", countOnlyReps = 10).copy(followScoreJson = followJson(seen = 0.54, lifterHeight = 0.33)),
            cameraFeedback = aiTip
        )
        composeRule.onNodeWithTag("review_camera_follow_fact", useUnmergedTree = true)
            .assertTextContains("The camera saw your elbows for 54% of this set.")
        composeRule.onNodeWithTag("review_camera_follow_fix", useUnmergedTree = true)
            .assertTextContains("Move the camera closer", substring = true)
        assertEquals(1, composeRule.onAllNodesWithText(aiTip, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `FRG-3 FRG-6 review of a poorly followed bench set that was large enough names the hidden part`() {
        showReview(
            benchSet(id = 28L, status = "analyzed", countOnlyReps = 10).copy(followScoreJson = followJson(seen = 0.54, lifterHeight = 0.45)),
            cameraFeedback = null
        )
        composeRule.onNodeWithTag("review_camera_follow_fix", useUnmergedTree = true)
            .assertTextContains("Move the camera so nothing is between it and your elbows.", substring = true)
    }

    @Test
    fun `FRG-3 FRG-4 review of a well followed set states the fact and gives no camera advice even when the AI wrote some`() {
        val aiTip = "Move out from straight behind your feet to a 45° diagonal so your elbows stay clear."
        showReview(
            benchSet(id = 28L, status = "analyzed", countOnlyReps = 10).copy(followScoreJson = followJson(seen = 0.94, lifterHeight = 0.33)),
            cameraFeedback = aiTip
        )
        composeRule.onNodeWithTag("review_camera_follow_fact", useUnmergedTree = true)
            .assertTextContains("The camera saw your elbows for 94% of this set.")
        assertTrue(composeRule.onAllNodesWithTag("review_camera_follow_fix", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText(aiTip, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("focus_camera_tip", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `FRG-3 FRG-8 review of a set without a follow score says nothing about the camera`() {
        // A fair score is a fact only; a set never scored shows no camera line; a rules-only camera note is never shown.
        showReview(
            benchSet(id = 28L, status = "rules_only", countOnlyReps = 10),
            cameraFeedback = "Pure side bench view: plates may block your wrists.",
            mode = "rules_only"
        )
        assertTrue(composeRule.onAllNodesWithTag("review_camera_follow", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Pure side bench view", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `FRG-10 the live-check note is its own line on a well followed set and is not shown as a camera tip`() {
        val note = com.example.formcoach.core.live.LiveCheckNotes.BENCH_HEAD_FOOT
        showReview(
            benchSet(id = 28L, status = "analyzed", countOnlyReps = 10).copy(followScoreJson = followJson(seen = 0.94, lifterHeight = 0.45)),
            cameraFeedback = note
        )
        composeRule.onNodeWithTag("review_live_checks_note", useUnmergedTree = true)
            .assertTextContains("Camera was at the head or foot end", substring = true)
        assertTrue(composeRule.onAllNodesWithTag("focus_camera_tip", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("review_camera_follow_fix", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `FRG-10 on a poorly followed set the live-check note appears once beside the fix and never as advice`() {
        val note = com.example.formcoach.core.live.LiveCheckNotes.SIDE_VIEW_CUES_OFF
        showReview(
            benchSet(id = 28L, status = "rules_only", countOnlyReps = 10).copy(followScoreJson = followJson(seen = 0.54, lifterHeight = 0.33)),
            cameraFeedback = note,
            mode = "rules_only"
        )
        composeRule.onNodeWithTag("review_camera_follow_fix", useUnmergedTree = true)
            .assertTextContains("Move the camera closer", substring = true)
        assertEquals(1, composeRule.onAllNodesWithText(note, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(composeRule.onAllNodesWithTag("focus_camera_tip", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `OPS-5 a press set whose size could not be judged shows the count and says why nothing was measured`() {
        val set = benchSet(id = 54L, status = "rules_only", countOnlyReps = 8).copy(
            lift = LiftType.OVERHEAD_PRESS.name,
            variant = LiftVariant.STRICT_PRESS.name,
            analysisSource = "NOT_ANALYZED",
            analysisReason = "SIZE_UNKNOWN"
        )
        showReview(set, cameraFeedback = null, mode = "rules_only")
        composeRule.onNodeWithTag("review_count_only_reps", useUnmergedTree = true).assertTextContains("8")
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_count_only_reason", useUnmergedTree = true)
            .assertTextContains("could not judge your size in the picture", substring = true)
        // No speed is shown for the set.
        assertTrue(composeRule.onAllNodesWithTag("tile_review_avg_speed").fetchSemanticsNodes().isEmpty())
        // The rules-only summary of a non-bench count does not blame a hidden arm.
        val press = com.example.formcoach.gemini.RulesOnlyReportBuilder.buildCountOnlyReport(LiftType.OVERHEAD_PRESS, 8)
        assertEquals("Counted 8 overhead press reps. Bar speed and form checks weren't possible for this set.", press.summary)
        val bench = com.example.formcoach.gemini.RulesOnlyReportBuilder.buildCountOnlyReport(LiftType.BENCH_PRESS, 8)
        assertTrue(bench.summary.contains("lost sight of your arm"))
    }

    @Test
    fun `FRG-7 camera screen carries the last set of the same lift only when it was followed poorly and is recent`() {
        val now = 1_795_000_000_000L + 10 * 60_000L
        val t = ThresholdConfig.DEFAULTS
        val poor = benchSet(id = 50L).copy(followScoreJson = followJson(seen = 0.73, lifterHeight = 0.33))
        val advice = CameraFollowNotes.adviceToCarry(listOf(poor), LiftType.BENCH_PRESS, now, t)!!
        assertEquals("The camera saw your elbows for 73% of this set.", advice.fact)
        assertEquals("You were small in the picture. Move the camera closer.", advice.fix)

        // A later good or fair set of the same lift replaces it: nothing is shown.
        val laterGood = benchSet(id = 51L).copy(createdAt = poor.createdAt + 60_000L, followScoreJson = followJson(seen = 0.95, lifterHeight = 0.45))
        assertEquals(null, CameraFollowNotes.adviceToCarry(listOf(poor, laterGood), LiftType.BENCH_PRESS, now, t))
        val laterFair = laterGood.copy(followScoreJson = followJson(seen = 0.85, lifterHeight = 0.33))
        assertEquals(null, CameraFollowNotes.adviceToCarry(listOf(poor, laterFair), LiftType.BENCH_PRESS, now, t))
        // Another lift, an old set, a set never scored: nothing.
        assertEquals(null, CameraFollowNotes.adviceToCarry(listOf(poor), LiftType.DEADLIFT, now, t))
        val tooLate = poor.createdAt + (t.frgLastSetMaxAgeMin * 60_000.0).toLong() + 1L
        assertEquals(null, CameraFollowNotes.adviceToCarry(listOf(poor), LiftType.BENCH_PRESS, tooLate, t))
        assertEquals(null, CameraFollowNotes.adviceToCarry(listOf(benchSet(id = 52L)), LiftType.BENCH_PRESS, now, t))

        var tipsOpened = 0
        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                AngleTipsChip(onClick = { tipsOpened += 1 })
                LastSetCameraCard(advice = advice)
            }
        }
        composeRule.onNodeWithTag("camera_last_set_fix", useUnmergedTree = true)
            .assertTextContains("Move the camera closer", substring = true)
        composeRule.onNodeWithTag("btn_camera_angle_guide").performClick()
        assertEquals(1, tipsOpened)
        // FRG-8: the coloured framing banner is gone.
        assertTrue(composeRule.onAllNodesWithTag("framing_checklist_card").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("framing_overall_state").fetchSemanticsNodes().isEmpty())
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

    @Test
    fun `PLT-4 PLATE_TRACKED set displays Reps and Speed tiles with no count-only card and no analysis notice`() {
        val set = benchSet(id = 56L, status = "analyzed", countOnlyReps = 0).copy(
            lift = LiftType.BACK_SQUAT.name,
            variant = LiftVariant.HIGH_BAR.name,
            analysisSource = "PLATE_TRACKED",
            analysisReason = "NONE"
        )
        val reps = listOf(
            com.example.formcoach.data.db.RepEntity(
                id = 1L,
                setId = 56L,
                repIndex = 1,
                counted = true,
                phaseTimestampsJson = """{"repStartMs":14600,"concentricStartMs":16400,"midPointMs":16400,"lockoutMs":18400,"eccentricStartMs":14600,"bottomMs":16400,"repEndMs":18800}""",
                durationsJson = """{"eccentricSec":1.8,"concentricSec":2.0,"bottomDwellSec":0.1,"pauseAfterSec":2.2}""",
                romCm = 62.5,
                barPathJson = """[{"timeClipSec":14.6,"xCm":0.0,"yCm":0.0},{"timeClipSec":16.4,"xCm":4.2,"yCm":-62.5},{"timeClipSec":18.4,"xCm":0.5,"yCm":0.0}]""",
                maxBarDeviationCm = 4.2,
                peakVelocityMpS = 0.68,
                meanVelocityMpS = 0.46,
                anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = null,
                faultsSummaryJson = "[]",
                notEvaluatedJson = "[]",
                isReference = true
            ),
            com.example.formcoach.data.db.RepEntity(
                id = 2L,
                setId = 56L,
                repIndex = 2,
                counted = true,
                phaseTimestampsJson = """{"repStartMs":21000,"concentricStartMs":22600,"midPointMs":22600,"lockoutMs":24400,"eccentricStartMs":21000,"bottomMs":22600,"repEndMs":24800}""",
                durationsJson = """{"eccentricSec":1.6,"concentricSec":1.8,"bottomDwellSec":0.1,"pauseAfterSec":0.0}""",
                romCm = 63.1,
                barPathJson = """[{"timeClipSec":21.0,"xCm":0.0,"yCm":0.0},{"timeClipSec":22.6,"xCm":3.8,"yCm":-63.1},{"timeClipSec":24.4,"xCm":0.2,"yCm":0.0}]""",
                maxBarDeviationCm = 3.8,
                peakVelocityMpS = 0.62,
                meanVelocityMpS = 0.40,
                anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = null,
                faultsSummaryJson = "[]",
                notEvaluatedJson = "[]",
                isReference = false
            )
        )
        assertEquals(null, SetAnalysisNotices.analysisSentence(set))
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    reps = reps,
                    report = reportEntity(setId = 56L, mode = "deep", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("tile_review_reps", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("tile_review_avg_speed", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("review_count_only_card").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("card_set_analysis_notice").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("review_ai_rep_count_note").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("card_measure_plate_speed").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `PLT-7 AI_ESTIMATE set with saved rep times shows one-tap Measure Bar Speed button and invokes callback`() {
        val clicked = mutableListOf<Long>()
        val set = aiEstimatedSet().copy(
            id = 62L,
            lift = LiftType.DEADLIFT.name,
            videoUri = "/tmp/set_62_trimmed.mp4"
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    report = reportEntity(setId = 62L, mode = "deep", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onMeasurePlateSpeed = { clicked += it },
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("card_measure_plate_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_measure_plate_speed").performClick()
        assertEquals(listOf(62L), clicked)
    }

    @Test
    fun `PLT-11 AI_ESTIMATE set without saved aiRepTimesJson still displays Measure Bar Speed card`() {
        val clicked = mutableListOf<Long>()
        val set = aiEstimatedSet().copy(
            id = 70L,
            lift = LiftType.BENCH_PRESS.name,
            aiRepTimesJson = null, // Set 70 scenario: observed_rep_count mismatch cleared strict rep_times
            videoUri = "/tmp/set_70_trimmed.mp4"
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    report = reportEntity(setId = 70L, mode = "deep", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onMeasurePlateSpeed = { clicked += it },
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("card_measure_plate_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_measure_plate_speed").performClick()
        assertEquals(listOf(70L), clicked)
    }

    @Test
    fun `PLT-11 MEASURED set exposes Re-measure from Barbell Plate inside More options`() {
        val clicked = mutableListOf<Long>()
        val set = benchSet(id = 72L, status = "analyzed", countOnlyReps = 0).copy(
            lift = LiftType.BENCH_PRESS.name,
            variant = LiftVariant.INCLINE_BENCH.name,
            analysisSource = "MEASURED",
            analysisReason = "NONE",
            videoUri = "/tmp/set_72_trimmed.mp4"
        )
        val reps = listOf(
            com.example.formcoach.data.db.RepEntity(
                id = 1L,
                setId = 72L,
                repIndex = 1,
                counted = true,
                phaseTimestampsJson = """{"repStartMs":2000,"concentricStartMs":3200,"midPointMs":3200,"lockoutMs":4100,"eccentricStartMs":2000,"repEndMs":4100}""",
                durationsJson = """{"eccentricSec":1.2,"concentricSec":0.9,"bottomDwellSec":0.1,"pauseAfterSec":0.5}""",
                romCm = 35.0,
                barPathJson = """[{"timeClipSec":2.0,"xCm":0.0,"yCm":0.0},{"timeClipSec":3.2,"xCm":1.5,"yCm":-35.0},{"timeClipSec":4.1,"xCm":0.0,"yCm":0.0}]""",
                maxBarDeviationCm = 1.5,
                peakVelocityMpS = 0.55,
                meanVelocityMpS = 0.40,
                anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = null,
                faultsSummaryJson = "[]",
                notEvaluatedJson = "[]",
                isReference = true
            )
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    reps = reps,
                    report = reportEntity(setId = 72L, mode = "deep", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onMeasurePlateSpeed = { clicked += it },
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_remeasure_from_plate").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf(72L), clicked)
    }

    @Test
    fun `PLT-16 a plate-measured set offers the re-measure when the phone found its plate by itself, whatever ruler it was measured with`() {
        // The saved plate picks as the phone stores them. The first two the phone found by itself: one from a set
        // measured with the lifter's height (its plate looked bigger than 55 cm next to the lifter), one with the
        // plate's 45 cm ruler. The third was made by hand, the fourth came from the cloud locator.
        val standingHeightPick = """{"timestamp_ms":7140,"left":0.2725,"top":0.4221,"right":0.4249,"bottom":0.5536,"is_standard_45cm":false,"label":"on-device plate (standing height)","estimated_diameter_cm":null,"diameter_confidence":"LOW"}"""
        val plateRulerPick = """{"timestamp_ms":8328,"left":0.344,"top":0.489,"right":0.513,"bottom":0.617,"is_standard_45cm":true,"label":"on-device 45cm plate","estimated_diameter_cm":45.0,"diameter_confidence":"HIGH"}"""
        val handMadePick = """{"timestamp_ms":1000,"left":0.3322,"top":0.0675,"right":0.6904,"bottom":0.2690,"is_standard_45cm":true,"label":"manual 45cm plate","estimated_diameter_cm":45.0,"diameter_confidence":"HIGH"}"""
        val cloudPick = """{"timestamp_ms":6676,"left":0.474,"top":0.354,"right":0.795,"bottom":0.535,"is_standard_45cm":true,"label":"55 lb bumper plate","estimated_diameter_cm":45.0,"diameter_confidence":"HIGH"}"""
        fun offered(source: String, pick: String?, aiDiffers: Boolean = false, video: Boolean = true, enabled: Boolean = true) =
            SetAnalysisNotices.offersPlateRemeasure(source, video, aiDiffers, pick, enabled)
        assertTrue(SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("PLATE_TRACKED", standingHeightPick))
        assertTrue(SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("PLATE_TRACKED", plateRulerPick))
        assertFalse(SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("PLATE_TRACKED", handMadePick))
        assertFalse(SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("PLATE_TRACKED", cloudPick))
        assertFalse(SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("PLATE_TRACKED", null))
        assertFalse("a pick that cannot be read is not the phone's own", SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("PLATE_TRACKED", "{not json"))
        assertFalse("a set measured from the body was not measured from a pick", SetAnalysisNotices.plateMeasuredFromPhonesOwnPick("MEASURED", plateRulerPick))
        assertTrue(offered("PLATE_TRACKED", standingHeightPick))
        assertTrue("a healthy pick of the phone's own is looked for afresh too", offered("PLATE_TRACKED", plateRulerPick))
        assertFalse("a plate picked by hand has nothing to re-measure", offered("PLATE_TRACKED", handMadePick))
        assertFalse("a plate the cloud locator picked has nothing to re-measure", offered("PLATE_TRACKED", cloudPick))
        assertFalse("a plate-measured set without a saved pick has nothing to re-measure", offered("PLATE_TRACKED", null))
        assertTrue("the AI counting differently still offers it", offered("PLATE_TRACKED", cloudPick, aiDiffers = true))
        assertTrue(offered("PLATE_TRACKED", handMadePick, aiDiffers = true))
        assertTrue("a set not measured from the plate always gets it", offered("MEASURED", null))
        assertTrue(offered("AI_ESTIMATE", null))
        assertFalse("no video, nothing to measure", offered("PLATE_TRACKED", plateRulerPick, video = false))
        assertFalse("plate tracking switched off", offered("PLATE_TRACKED", plateRulerPick, enabled = false))
        assertFalse(offered("MEASURED", null, enabled = false))

        // On the screen: a healthy plate-measured set whose plate the phone found by itself.
        val clicked = mutableListOf<Long>()
        val set = benchSet(id = 91L, status = "analyzed", countOnlyReps = 0).copy(
            lift = LiftType.BENCH_PRESS.name,
            variant = LiftVariant.INCLINE_BENCH.name,
            analysisSource = "PLATE_TRACKED",
            analysisReason = "NONE",
            videoUri = "/tmp/set_91_trimmed.mp4",
            aiPlateBoxJson = plateRulerPick
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    reps = listOf(plateMeasuredRep(setId = 91L)),
                    report = reportEntity(setId = 91L, mode = "deep", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onMeasurePlateSpeed = { clicked += it },
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_remeasure_from_plate").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf(91L), clicked)
    }

    /** One counted rep of a plate-measured bench set; with it the review screen shows its set tools. */
    private fun plateMeasuredRep(setId: Long) = com.example.formcoach.data.db.RepEntity(
        id = 1L,
        setId = setId,
        repIndex = 1,
        counted = true,
        phaseTimestampsJson = """{"repStartMs":2000,"concentricStartMs":3200,"midPointMs":3200,"lockoutMs":4100,"eccentricStartMs":2000,"repEndMs":4100}""",
        durationsJson = """{"eccentricSec":1.2,"concentricSec":0.9,"bottomDwellSec":0.1,"pauseAfterSec":0.5}""",
        romCm = 38.0,
        barPathJson = """[{"timeClipSec":2.0,"xCm":0.0,"yCm":0.0},{"timeClipSec":3.2,"xCm":1.5,"yCm":-38.0},{"timeClipSec":4.1,"xCm":0.0,"yCm":0.0}]""",
        maxBarDeviationCm = 1.5,
        peakVelocityMpS = 0.55,
        meanVelocityMpS = 0.42,
        anglesAtKeyInstantsJson = "{}",
        hipShoulderRiseRatio = null,
        faultsSummaryJson = "[]",
        notEvaluatedJson = "[]",
        isReference = true
    )

    @Test
    fun `PLT-16 a plate-measured set whose plate was picked by hand has no re-measure button but can be picked again`() {
        val handMadePick = """{"timestamp_ms":1000,"left":0.3322,"top":0.0675,"right":0.6904,"bottom":0.2690,"is_standard_45cm":true,"label":"manual 45cm plate","estimated_diameter_cm":45.0,"diameter_confidence":"HIGH"}"""
        val set = benchSet(id = 71L, status = "analyzed", countOnlyReps = 0).copy(
            lift = LiftType.BENCH_PRESS.name,
            variant = LiftVariant.INCLINE_BENCH.name,
            analysisSource = "PLATE_TRACKED",
            analysisReason = "NONE",
            videoUri = "/tmp/set_71_trimmed.mp4",
            aiPlateBoxJson = handMadePick
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    reps = listOf(plateMeasuredRep(setId = 71L)),
                    report = reportEntity(setId = 71L, mode = "deep", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onMeasurePlateSpeed = {},
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        // The set's tools are on screen (the hand picker is one of them), so a missing button means "not offered".
        composeRule.onNodeWithTag("btn_pick_plate_manually_tools").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("btn_remeasure_from_plate", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `PLT-17 offline Measure card and 1-tap PlatePickerDialog work without Gemini API key`() {
        val manualPicks = mutableListOf<Pair<Long, com.example.formcoach.core.gemini.PlateAnchorBox>>()
        val set = aiEstimatedSet().copy(
            id = 74L,
            lift = LiftType.BENCH_PRESS.name,
            aiRepTimesJson = null,
            videoUri = "/tmp/set_74_offline.mp4"
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = set,
                    report = reportEntity(setId = 74L, mode = "rules_only", cameraFeedback = null)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = false, // PLT-17: strictly NO Gemini API key!
                onMeasurePlateManually = { setId, box -> manualPicks += setId to box },
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        // Measure card and Pick Plate Manually button appear even with hasApiKey = false
        composeRule.onNodeWithTag("card_measure_plate_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_pick_plate_manually").performClick()
        composeRule.onNodeWithTag("dialog_manual_plate_picker").assertIsDisplayed()
        // Pick 23 cm (10 lb) metal plate preset and confirm
        composeRule.onNodeWithTag("plate_preset_23").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_confirm_manual_plate").performScrollTo().performClick()
        assertEquals(1, manualPicks.size)
        assertEquals(74L, manualPicks.first().first)
        assertEquals(23.0, manualPicks.first().second.estimatedDiameterCm!!, 1e-6)
        assertEquals(false, manualPicks.first().second.isStandard45cm)
    }
}
