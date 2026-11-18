package com.example.formcoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.trends.SetCoachingReportInput
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.ui.HistoryScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * History / Trends & VBT variation tabs: SSB Box Squat and High Bar Squat sets get separate scopes so their
 * bar speeds are never averaged together; set cards are titled with the full variation name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class HistoryVariantTabsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val baseMs = 1_800_000_000_000L

    private fun set(id: Long, variant: LiftVariant, createdAt: Long) = SetEntity(
        id = id,
        sessionId = 1L,
        lift = variant.liftType.name,
        variant = variant.name,
        load = null,
        units = "kg",
        targetReps = null,
        cueMode = "BETWEEN_REPS",
        cameraFacing = "BACK",
        nearSide = "LEFT",
        framingStatus = "GREEN",
        scalePxPerCm = 4.0,
        videoUri = null,
        videoDurationMs = 20_000L,
        trimmedStartMs = 0L,
        trimmedEndMs = 20_000L,
        recordingFps = 30,
        poseFpsStatsJson = "{}",
        status = "analyzed",
        createdAt = createdAt
    )

    private fun trend(id: Long, variant: LiftVariant, createdAt: Long, vararg speeds: Double) = TrendSetInput(
        setId = id,
        sessionId = 1L,
        createdAtMs = createdAt,
        liftType = variant.liftType,
        variant = variant,
        load = null,
        units = LoadUnits.KG,
        reps = speeds.mapIndexed { i, v -> TrendRepInput(i + 1, true, i == 0, v, v * 1.4, 55.0, 2.0) }
    )

    @Test
    fun `squat with two variations defaults Trends to the latest variation and lets the lifter switch`() {
        val sets = listOf(
            set(3L, LiftVariant.BOX_SSB, baseMs + 3_000L),
            set(2L, LiftVariant.HIGH_BAR, baseMs + 2_000L),
            set(1L, LiftVariant.HIGH_BAR, baseMs + 1_000L)
        )
        val trends = listOf(
            trend(1L, LiftVariant.HIGH_BAR, baseMs + 1_000L, 0.60, 0.58, 0.55),
            trend(2L, LiftVariant.HIGH_BAR, baseMs + 2_000L, 0.62, 0.60, 0.57),
            trend(3L, LiftVariant.BOX_SSB, baseMs + 3_000L, 0.43, 0.40, 0.38)
        )
        composeRule.setContent {
            HistoryScreen(
                sets = sets,
                trendSetInputs = trends,
                repCountsBySetId = mapOf(1L to 3, 2L to 3, 3L to 3),
                onSelectSet = {}
            )
        }

        // Set cards are titled with the full variation name
        composeRule.onNodeWithText("SSB Box Squat").assertIsDisplayed()

        composeRule.onNodeWithTag("chip_history_lift_back_squat").performClick()
        composeRule.onNodeWithTag("row_history_variant_chips").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_history_variant_box_ssb").assertIsSelected()
        composeRule.onNodeWithText("SSB Box Squat (1)").assertIsDisplayed()
        composeRule.onNodeWithText("High Bar Squat (2)").assertIsDisplayed()
        // Set Log is scoped to the latest variation only
        assertEquals(1, composeRule.onAllNodesWithTag("history_set_item_3").fetchSemanticsNodes().size)
        assertTrue(composeRule.onAllNodesWithTag("history_set_item_1").fetchSemanticsNodes().isEmpty())

        // Set Log can show all variations together (it's just a list)...
        composeRule.onNodeWithTag("chip_history_variant_all").performClick()
        assertEquals(1, composeRule.onAllNodesWithTag("history_set_item_1").fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithTag("history_set_item_3").fetchSemanticsNodes().size)

        // ...but Trends never mixes them: no "All variations" chip, and it falls back to the latest variation
        composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
        assertTrue(composeRule.onAllNodesWithTag("chip_history_variant_all").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("chip_history_variant_box_ssb").assertIsSelected()
        composeRule.onNodeWithTag("trends_strength_effort_card").assertExists()
        composeRule.onNodeWithTag("chip_history_variant_high_bar").performClick()
        assertTrue(composeRule.onAllNodesWithText("High Bar Squat •", substring = true).fetchSemanticsNodes().isNotEmpty())
        composeRule.onNodeWithTag("trends_table_row_1").assertExists()
        assertTrue(composeRule.onAllNodesWithTag("trends_table_row_3").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("trends_mixed_variant_warning").fetchSemanticsNodes().isEmpty())

        // "All Lifts" in Trends = one card per variation; tapping a card opens that variation's trends
        composeRule.onNodeWithTag("chip_history_lift_all").performClick()
        composeRule.onNodeWithTag("trends_variant_overview").assertIsDisplayed()
        composeRule.onNodeWithTag("trends_variant_card_box_ssb").assertIsDisplayed()
        composeRule.onNodeWithTag("trends_variant_card_high_bar").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chip_history_variant_high_bar").assertIsSelected()
        composeRule.onNodeWithTag("trends_table_row_2").assertExists()

        // A lift with one variation shows no variation chips
        composeRule.onNodeWithTag("chip_history_lift_deadlift").performClick()
        assertTrue(composeRule.onAllNodesWithTag("row_history_variant_chips").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `Trends displays per-variant What You Did Well and Focus For Next Set with action Correction cues`() {
        val sets = listOf(
            set(1L, LiftVariant.CONVENTIONAL, baseMs + 1_000L),
            set(2L, LiftVariant.CONVENTIONAL, baseMs + 2_000L),
            set(3L, LiftVariant.STRAIGHT_LEG, baseMs + 3_000L)
        )
        val dl8Faults = listOf("DL-8" to 2)
        val dl7Faults = listOf("DL-7" to 3)
        val trends = listOf(
            TrendSetInput(
                setId = 1L,
                sessionId = 1L,
                createdAtMs = baseMs + 1_000L,
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                load = 140.0,
                units = LoadUnits.KG,
                reps = listOf(
                    TrendRepInput(1, true, true, 0.55, 0.78, 52.0, 2.0, faultIdsWithSeverities = dl8Faults),
                    TrendRepInput(2, true, false, 0.52, 0.74, 52.0, 2.5, faultIdsWithSeverities = dl8Faults)
                )
            ),
            TrendSetInput(
                setId = 2L,
                sessionId = 1L,
                createdAtMs = baseMs + 2_000L,
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                load = 140.0,
                units = LoadUnits.KG,
                reps = listOf(
                    TrendRepInput(1, true, true, 0.54, 0.76, 52.0, 2.1, faultIdsWithSeverities = dl8Faults),
                    TrendRepInput(2, true, false, 0.50, 0.71, 52.0, 2.4, faultIdsWithSeverities = dl8Faults)
                )
            ),
            TrendSetInput(
                setId = 3L,
                sessionId = 1L,
                createdAtMs = baseMs + 3_000L,
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.STRAIGHT_LEG,
                load = 100.0,
                units = LoadUnits.KG,
                reps = listOf(
                    TrendRepInput(1, true, true, 0.61, 0.82, 48.0, 1.5, faultIdsWithSeverities = dl7Faults),
                    TrendRepInput(2, true, false, 0.59, 0.80, 48.0, 1.6, faultIdsWithSeverities = dl7Faults)
                )
            )
        )
        val reports = mapOf(
            1L to SetCoachingReportInput(
                setId = 1L,
                createdAtMs = baseMs + 1_000L,
                mode = "deep",
                positives = listOf("Strong hip hinge and crisp lockout on every rep")
            ),
            2L to SetCoachingReportInput(
                setId = 2L,
                createdAtMs = baseMs + 2_000L,
                mode = "deep",
                positives = listOf("Strong hip hinge and crisp lockout across the set")
            ),
            3L to SetCoachingReportInput(
                setId = 3L,
                createdAtMs = baseMs + 3_000L,
                mode = "deep",
                positives = listOf("Controlled eccentric tempo on every RDL rep")
            )
        )
        composeRule.setContent {
            HistoryScreen(
                sets = sets,
                trendSetInputs = trends,
                repCountsBySetId = mapOf(1L to 2, 2L to 2, 3L to 2),
                coachingReportsBySetId = reports,
                onSelectSet = {}
            )
        }

        // Open Trends -> All Lifts overview card uses "Correction cue:" (action phrasing, never "Top fix: Bar drifted...")
        composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
        composeRule.onNodeWithTag("trends_variant_card_conventional").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Correction cue:", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Next-set cue", substring = true).fetchSemanticsNodes().isEmpty())

        // Drill into Conventional Deadlift -> sees aggregated What You Did Well + Focus For Next Set for Conventional ONLY
        composeRule.onNodeWithTag("trends_variant_card_conventional").performClick()
        composeRule.onNodeWithTag("trends_what_went_well_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("What You Did Well").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Strong hip hinge and crisp lockout", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_focus_next_set_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Focus For Next Set").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("trends_focus_item_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Keep the bar close to your legs", substring = true).performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Controlled eccentric tempo", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Next-set cue", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
