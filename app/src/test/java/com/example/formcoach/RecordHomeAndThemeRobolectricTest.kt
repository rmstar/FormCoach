package com.example.formcoach

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.data.StorageStatusSummary
import com.example.formcoach.ui.AppScreen
import com.example.formcoach.ui.FramingGuideCard
import com.example.formcoach.ui.RecordHomeScreen
import com.example.formcoach.ui.cameraPlacementHintFor
import com.example.formcoach.ui.theme.CaptureDarkColors
import com.example.formcoach.ui.theme.CaptureSemanticColors
import com.example.formcoach.ui.theme.EditorialLightColors
import com.example.formcoach.ui.theme.EditorialSemanticColors
import com.example.formcoach.ui.theme.FormCoachTheme
import com.example.formcoach.ui.usesDarkTheme
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_UX1 (ADR 21, NFR-5, NFR-9):
 * Verifies WCAG AA contrast of Editorial Minimal tokens, the dark-capture theme boundary,
 * compact 4-lift RecordHomeScreen, explicit `Camera:` hints, 200% font-scale reflow, and the
 * Bench Press 45° foot-side top-down framing diagram.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordHomeAndThemeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun editorialMinimalAndCaptureTokensMeetWcagAaContrast() {
        val e = EditorialSemanticColors
        val lightPairs = listOf(
            "ink/canvas" to (e.ink to e.canvas),
            "ink/card" to (e.ink to e.card),
            "mutedInk/canvas" to (e.mutedInk to e.canvas),
            "mutedInk/card" to (e.mutedInk to e.card),
            "accent/canvas" to (e.accent to e.canvas),
            "accent/card" to (e.accent to e.card),
            "accent/accentSoft" to (e.accent to e.accentSoft),
            "white/accentFill" to (Color.White to e.accentFill),
            "success/card" to (e.success to e.card),
            "success/successContainer" to (e.success to e.successContainer),
            "warning/card" to (e.warning to e.card),
            "warning/warningContainer" to (e.warning to e.warningContainer),
            "danger/card" to (e.danger to e.card),
            "danger/dangerContainer" to (e.danger to e.dangerContainer),
            "info/card" to (e.info to e.card),
            "segActive" to (e.segActiveInk to e.segActiveBg),
            "mutedInk/segTrack" to (e.mutedInk to e.segTrack)
        )
        for ((name, pair) in lightPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("Editorial token pair $name contrast %.2f < 4.5".format(ratio), ratio >= 4.5)
        }

        val c = CaptureSemanticColors
        val darkPairs = listOf(
            "ink/canvas" to (c.ink to c.canvas),
            "mutedInk/card" to (c.mutedInk to c.card),
            "accent/canvas" to (c.accent to c.canvas),
            "success/card" to (c.success to c.card),
            "warning/card" to (c.warning to c.card),
            "danger/card" to (c.danger to c.card),
            "segActive" to (c.segActiveInk to c.segActiveBg)
        )
        for ((name, pair) in darkPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("Capture token pair $name contrast %.2f < 4.5".format(ratio), ratio >= 4.5)
        }
    }

    @Test
    fun themeBoundaryKeepsCaptureDarkAndNonCameraScreensLight() {
        assertTrue(AppScreen.FRAMING_AND_ACTIVE_SET.usesDarkTheme())
        assertFalse(AppScreen.HOME.usesDarkTheme())
        assertFalse(AppScreen.HISTORY.usesDarkTheme())
        assertFalse(AppScreen.POST_SET_REVIEW.usesDarkTheme())
        assertFalse(AppScreen.FIRST_LAUNCH.usesDarkTheme())
        assertFalse(AppScreen.SETTINGS.usesDarkTheme())
        assertFalse(AppScreen.LIFTER_PROFILE.usesDarkTheme())
        assertFalse(AppScreen.SET_SETUP.usesDarkTheme())
        assertFalse(AppScreen.USAGE.usesDarkTheme())
        assertFalse(AppScreen.THRESHOLD_EDITOR.usesDarkTheme())
        assertFalse(AppScreen.REPLAYER.usesDarkTheme())
        assertFalse(AppScreen.SELF_TEST.usesDarkTheme())

        var lightBg: Color? = null
        var darkBg: Color? = null
        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                lightBg = MaterialTheme.colorScheme.background
            }
            FormCoachTheme(darkTheme = true, syncSystemBars = false) {
                darkBg = MaterialTheme.colorScheme.background
            }
        }
        composeRule.waitForIdle()
        assertEquals(EditorialLightColors.background, lightBg)
        assertEquals(CaptureDarkColors.background, darkBg)
    }

    @Test
    fun recordHomeShowsOnlyCompactFourLiftFieldGuideWithCameraHintsAndDirectLaunch() {
        val launched = mutableListOf<LiftType>()
        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                RecordHomeScreen(
                    storageStatus = StorageStatusSummary(freeStorageGb = 12.0, isLowStorageWarning = false),
                    onStartLift = { launched += it }
                )
            }
        }

        composeRule.onNodeWithTag("screen_home").assertIsDisplayed()
        composeRule.onAllNodesWithTag("home_logged_sets_count").assertCountEquals(0)
        composeRule.onAllNodesWithTag("btn_home_profile").assertCountEquals(0)
        composeRule.onAllNodesWithTag("btn_toggle_home_dev_tools").assertCountEquals(0)
        composeRule.onAllNodesWithTag("banner_low_storage").assertCountEquals(0)

        for (lift in LiftType.entries) {
            composeRule.onNodeWithTag("row_lift_${lift.name.lowercase()}").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(lift.displayName, substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Camera: ${cameraPlacementHintFor(lift)}", substring = true).assertIsDisplayed()
            composeRule.onNodeWithTag("btn_start_${lift.name.lowercase()}")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }
        assertEquals(LiftType.entries.toList(), launched)
        assertEquals(4, composeRule.onAllNodesWithText("Camera:", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun recordHomeShowsLowStorageBannerWhenLowAndReflowsAt200PercentFontScale() {
        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                    RecordHomeScreen(
                        storageStatus = StorageStatusSummary(freeStorageGb = 0.85, isLowStorageWarning = true),
                        onStartLift = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("banner_low_storage").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_start_overhead_press").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun benchPressFramingGuideShowsTopDownFootSideDiagram() {
        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                FramingGuideCard(liftType = LiftType.BENCH_PRESS)
            }
        }
        composeRule.onNodeWithTag("framing_guide_card").assertIsDisplayed()
        composeRule.onNodeWithTag("framing_angle_topdown_canvas").assertIsDisplayed()
        composeRule.onNodeWithText("45° foot-side").assertIsDisplayed()
        composeRule.onNodeWithText("Top-down · Head → Feet").assertIsDisplayed()
    }
}
