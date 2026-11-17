package com.example.formcoach

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertTextEquals
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.ui.overlay.IssueBeforeAndFaultComparisonCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Owner decision 2026-11-16: the hip-shift / knee-cave picture on a Coach-tab card is only drawn when the set
 * was filmed from straight in front or behind. From an angle the card shows the frame with a plain reason.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class IssueDrawingGateRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val frames = SyntheticLiftGenerator.generateRawFrames(
        SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, cameraViewAngle = CameraViewAngle.FRONT_REAR)
    )
    private val bottom = frames.maxBy { it.imageLandmark(LandmarkIndex.LEFT_HIP).y }

    private fun showCard(viewAngle: CameraViewAngle) {
        composeRule.setContent {
            IssueBeforeAndFaultComparisonCard(
                faultId = "SQ-11",
                repLabel = "Example: Rep 2",
                startFrame = frames.first(),
                faultFrame = bottom,
                overlaySpec = null,
                videoFile = null,
                drawingHiddenReason = FaultEvidenceCalculator.drawingHiddenReason("SQ-11", viewAngle)
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `angled view shows the reason instead of a hip-shift drawing`() {
        showCard(CameraViewAngle.OBLIQUE)
        composeRule.onNodeWithTag("issue_drawing_hidden_reason").assertTextEquals(FaultEvidenceCalculator.FRONT_OR_BACK_ONLY_REASON)
        // No red/green legend and no "centre line" instruction when nothing is drawn
        assertTrue(composeRule.onAllNodesWithText("Yours").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Target").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("dashed green center line", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `straight front or rear view keeps the drawing and its legend`() {
        showCard(CameraViewAngle.FRONT_REAR)
        assertTrue(composeRule.onAllNodesWithTag("issue_drawing_hidden_reason").fetchSemanticsNodes().isEmpty())
        assertEquals(1, composeRule.onAllNodesWithText("Yours").fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithText("Target").fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithText("dashed green center line", substring = true).fetchSemanticsNodes().size)
    }
}
