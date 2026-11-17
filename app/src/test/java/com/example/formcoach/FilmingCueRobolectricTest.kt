package com.example.formcoach

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.example.formcoach.core.overlay.FilmingCue
import com.example.formcoach.core.overlay.FilmingCueKind
import com.example.formcoach.core.overlay.NormalizedBox
import com.example.formcoach.ui.FilmingCueCard
import com.example.formcoach.ui.FilmingCueLabels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SEG-2 filming cue card: wording, clip-time conversion and the "video is gone" state. The still itself cannot
 * be decoded under Robolectric (no media codecs), so the picture and its dashed box are checked on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class FilmingCueRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val box = NormalizedBox(left = 0.27, top = 0.27, right = 0.64, bottom = 0.96)
    private val lifterLost = FilmingCue(
        kind = FilmingCueKind.LIFTER_LOST,
        momentMs = 16_667L,
        hiddenFromMs = 15_034L,
        hiddenToMs = 18_301L,
        lastSeenBox = box
    )

    @Test
    fun `caption gives the moment in clip time and how long the lifter was lost`() {
        // The saved clip starts 5 s into the recording, so 16.7 s raw is 0:11 in the clip the lifter watches.
        assertEquals("0:11", FilmingCueLabels.clipTime(rawMs = 16_667L, clipStartRawMs = 5_000L))
        assertEquals("1:06", FilmingCueLabels.clipTime(rawMs = 71_000L, clipStartRawMs = 5_000L))
        assertEquals("0:00", FilmingCueLabels.clipTime(rawMs = 1_000L, clipStartRawMs = 5_000L))
        assertEquals(
            "At 0:11 the camera lost you for 3.3 seconds. The dashed box is where it last saw you. " +
                "Look at what sits between the camera and that spot, and move the camera so nothing does.",
            FilmingCueLabels.caption(lifterLost, clipStartRawMs = 5_000L)
        )
    }

    @Test
    fun `bench caption names the rep only when one is known`() {
        val arm = lifterLost.copy(kind = FilmingCueKind.ARM_HIDDEN, repNumber = 6)
        val named = FilmingCueLabels.caption(arm, clipStartRawMs = 0L)
        assertTrue(named, named.startsWith("At 0:16, during rep 6, the camera could not follow your arm."))
        assertTrue(named, named.contains("at the top of the rep"))
        val unnamed = FilmingCueLabels.caption(arm.copy(repNumber = null), clipStartRawMs = 0L)
        assertTrue(unnamed, unnamed.startsWith("At 0:16 the camera lost sight of your arm for 3.3 seconds."))
        assertFalse(unnamed, unnamed.contains("rep"))
    }

    @Test
    fun `card shows title and caption, and says so when the video is gone`() {
        composeRule.setContent {
            FilmingCueCard(cue = lifterLost, videoFile = File("/nonexistent/set.mp4"), videoStartOffsetRawMs = 5_000L)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("filming_cue_title", useUnmergedTree = true).assertTextEquals(FilmingCueLabels.TITLE)
        composeRule.onNodeWithTag("filming_cue_caption", useUnmergedTree = true)
            .assertTextEquals(FilmingCueLabels.caption(lifterLost, 5_000L))
        composeRule.onNodeWithTag("filming_cue_no_picture", useUnmergedTree = true)
            .assertTextEquals(FilmingCueLabels.NO_PICTURE)
        assertTrue(composeRule.onAllNodesWithTag("filming_cue_still", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `card with a video on the phone does not claim the video is gone`() {
        val video = File.createTempFile("filming_cue", ".mp4").apply { writeBytes(ByteArray(2048)) }
        try {
            composeRule.setContent {
                FilmingCueCard(cue = lifterLost, videoFile = video, videoStartOffsetRawMs = 0L)
            }
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithTag("filming_cue_no_picture", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertEquals(1, composeRule.onAllNodesWithTag("filming_cue_caption", useUnmergedTree = true).fetchSemanticsNodes().size)
        } finally {
            video.delete()
        }
    }
}
