package com.example.formcoach

import android.media.MediaFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateCountAgreement
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.pose.YuvColorFormat
import com.example.formcoach.core.pose.YuvMatrix
import com.example.formcoach.core.pose.YuvRange
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.pipeline.VideoColorFormats
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SetReviewDetailState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_CNT1 (PLT-20, PLT-21):
 * - PLT-20: reading declared colour range and standard from Android's [MediaFormat] (decoder output over track,
 *   platform constant mirrors held to [MediaFormat.COLOR_RANGE_*] / [MediaFormat.COLOR_STANDARD_*], Settings switch).
 * - PLT-21: the post-set review screen shows the plain-English note when the plate's rep count stood alone and the
 *   body's reps were kept, and hides it on every other set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class PlateColorAndCountNoteRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun shown(tag: String): Boolean =
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `PLT-20 core's Android colour key mirrors match MediaFormat constants`() {
        assertEquals(MediaFormat.COLOR_RANGE_FULL, YuvColorFormat.ANDROID_COLOR_RANGE_FULL)
        assertEquals(MediaFormat.COLOR_RANGE_LIMITED, YuvColorFormat.ANDROID_COLOR_RANGE_LIMITED)
        assertEquals(MediaFormat.COLOR_STANDARD_BT709, YuvColorFormat.ANDROID_COLOR_STANDARD_BT709)
        assertEquals(MediaFormat.COLOR_STANDARD_BT601_PAL, YuvColorFormat.ANDROID_COLOR_STANDARD_BT601_PAL)
        assertEquals(MediaFormat.COLOR_STANDARD_BT601_NTSC, YuvColorFormat.ANDROID_COLOR_STANDARD_BT601_NTSC)
        assertEquals(MediaFormat.COLOR_STANDARD_BT2020, YuvColorFormat.ANDROID_COLOR_STANDARD_BT2020)
    }

    @Test
    fun `PLT-20 VideoColorFormats prefers decoder output over track per key, ignores 0, and obeys the Settings switch`() {
        val pixelTrack = MediaFormat().apply {
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
        }
        val full709 = YuvColorFormat(YuvRange.FULL, YuvMatrix.BT709)
        assertEquals(full709, VideoColorFormats.of(decoderOutput = null, track = pixelTrack))
        assertEquals(full709, VideoColorFormats.of(decoderOutput = pixelTrack, track = null))

        // Decoder output takes precedence per key; a missing or 0 (unspecified) key falls back to the track format.
        val decoderSaysLimitedOnly = MediaFormat().apply {
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, 0)
        }
        assertEquals(
            YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT709),
            VideoColorFormats.of(decoderOutput = decoderSaysLimitedOnly, track = pixelTrack)
        )
        val decoderSays2020Only = MediaFormat().apply {
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
        }
        assertEquals(
            YuvColorFormat(YuvRange.FULL, YuvMatrix.BT2020),
            VideoColorFormats.of(decoderOutput = decoderSays2020Only, track = pixelTrack)
        )

        // Nothing declared (or only 0) -> UNDECLARED (limited BT.601, matching pre-M_CNT1).
        val zeroed = MediaFormat().apply {
            setInteger(MediaFormat.KEY_COLOR_RANGE, 0)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, 0)
        }
        assertEquals(YuvColorFormat.UNDECLARED, VideoColorFormats.of(decoderOutput = zeroed, track = null))
        assertEquals(YuvColorFormat.UNDECLARED, VideoColorFormats.of(decoderOutput = null, track = null))

        // Settings switch: default on uses declared format; off returns UNDECLARED whatever the video declares.
        assertEquals(
            full709,
            VideoColorFormats.forPlateTracking(ThresholdConfig.DEFAULTS, decoderOutput = null, track = pixelTrack)
        )
        val switchOff = ThresholdConfig.DEFAULTS.withOverride("pltReadDeclaredVideoColours", 0.0)
        assertEquals(
            YuvColorFormat.UNDECLARED,
            VideoColorFormats.forPlateTracking(switchOff, decoderOutput = pixelTrack, track = pixelTrack)
        )
    }

    @Test
    fun `PLT-21 the review screen shows the plate-count note only when MEASURED with PLATE_COUNT_DIFFERS and counted reps`() {
        val baseSet = SetEntity(
            id = 139L,
            sessionId = 1L,
            lift = LiftType.BACK_SQUAT.name,
            variant = LiftVariant.HIGH_BAR.name,
            load = 135.0,
            units = "lb",
            targetReps = null,
            cueMode = "MODE_A",
            cameraFacing = "REAR",
            nearSide = "LEFT",
            framingStatus = "GREEN",
            scalePxPerCm = 3.5,
            videoUri = "/tmp/set_139.mp4",
            videoDurationMs = 24_000L,
            trimmedStartMs = 0L,
            trimmedEndMs = 24_000L,
            recordingFps = 30,
            poseFpsStatsJson = "{}",
            status = "analyzed",
            createdAt = 1_797_572_562_000L,
            analysisSource = SetAnalysisSource.MEASURED.name,
            analysisReason = SetAnalysisReason.PLATE_COUNT_DIFFERS.name
        )
        val reps = (1..6).map { i ->
            val startMs = 1_500L + (i - 1) * 3_500L
            RepEntity(
                id = i.toLong(),
                setId = baseSet.id,
                repIndex = i,
                counted = true,
                phaseTimestampsJson = """{"repStartMs":$startMs,"concentricStartMs":${startMs + 1000},"midPointMs":${startMs + 1500},"lockoutMs":${startMs + 2200},"eccentricStartMs":$startMs,"repEndMs":${startMs + 2500}}""",
                durationsJson = """{"eccentricSec":1.0,"concentricSec":1.2,"bottomDwellSec":0.0,"pauseAfterSec":1.0}""",
                romCm = 66.0,
                barPathJson = "[]",
                maxBarDeviationCm = 1.2,
                peakVelocityMpS = 0.72,
                meanVelocityMpS = 0.54,
                anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = null,
                faultsSummaryJson = "[]",
                notEvaluatedJson = """["SQ-1:depth_not_measured"]""",
                isReference = i == 1
            )
        }
        var state by mutableStateOf(SetReviewDetailState(setEntity = baseSet, reps = reps))
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = state,
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }

        composeRule.onNodeWithTag("review_plate_count_note", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals(PlateCountAgreement.SET_NOTE)

        // Normal MEASURED set (reason NONE): no plate-count note.
        state = state.copy(setEntity = baseSet.copy(analysisReason = SetAnalysisReason.NONE.name))
        composeRule.waitForIdle()
        assertFalse(shown("review_plate_count_note"))

        // PLATE_TRACKED set: no plate-count note.
        state = state.copy(setEntity = baseSet.copy(analysisSource = SetAnalysisSource.PLATE_TRACKED.name, analysisReason = SetAnalysisReason.NONE.name))
        composeRule.waitForIdle()
        assertFalse(shown("review_plate_count_note"))

        // Zero counted reps even with PLATE_COUNT_DIFFERS: no plate-count note.
        state = SetReviewDetailState(setEntity = baseSet, reps = emptyList())
        composeRule.waitForIdle()
        assertFalse(shown("review_plate_count_note"))
    }
}
