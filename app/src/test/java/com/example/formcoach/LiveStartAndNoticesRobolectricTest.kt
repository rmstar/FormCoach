package com.example.formcoach

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.audio.FakeVoiceCommandSource
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.cues.LiveCueViewHolds
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.voice.VoiceCommand
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_LIVE1 (SEG-1, SEG-6, FRM-9, TRK-4, TRK-6, CUE-10) through the app: the camera screen, the coach it builds, the
 * cue player and the database.
 *
 * Owner report 2026-12-13/14: counts and cues on two sets of eight, and no word about why. The app built the coach
 * so that it waited for the whole camera checklist; here the checklist fails and the coach starts all the same,
 * counts on screen and aloud, and says so when it cannot give form cues.
 *
 * The set is the app's own file-driven one (the frames the camera screen plays when there is no live camera); the
 * picture is made to fail by changing the named limits the checks read, the way Settings changes them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class LiveStartAndNoticesRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var fakeCuePlayer: FakeCueAudioPlayer
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File
    private val clock = FakeClock(1_797_400_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "live_notices_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "live_notices_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        fakeCuePlayer = FakeCueAudioPlayer()
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = fakeCuePlayer,
            preferLiveCameraByDefault = false,
            clock = clock,
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        val controllerEnded = cancelAndAwait(controllerScope)
        val settingsEnded = cancelAndAwait(dsScope)
        database.close()
        tempDir.deleteRecursively()
        assertTrue("the controller's jobs ended within 30 s of being cancelled", controllerEnded)
        assertTrue("the settings store's jobs ended within 30 s of being cancelled", settingsEnded)
    }

    /** Cancels [scope] and waits for its jobs with the main looper turning (see FormCoachUiFlowRobolectricTest). */
    private fun cancelAndAwait(scope: CoroutineScope): Boolean {
        val job = scope.coroutineContext[Job] ?: return true
        job.cancel()
        val deadline = System.currentTimeMillis() + 30_000L
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (!job.isCompleted) Thread.sleep(5L)
        }
        return job.isCompleted
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (!condition() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue(what, condition())
    }

    /** Changes a named limit the way the Settings screen does, and waits until the controller has it. */
    private fun setThreshold(key: String, value: Double) {
        dsScope.launch { settingsRepository.updateThreshold(key, value) }
        await("Settings hold $key = $value") { controller.thresholdsState.value.toMap()[key] == value }
    }

    private fun openHome(voiceCommands: Boolean = false) {
        org.robolectric.Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.acknowledgeDisclaimer(176.0, "")
        // Count aloud is on, on the owner's phone
        controller.updateAppSettings { it.copy(countRepsAloud = true, voiceCommandsEnabled = voiceCommands) }
        await("settings saved") {
            val s = controller.appSettingsState.value
            s.disclaimerAcknowledged && s.countRepsAloud && s.voiceCommandsEnabled == voiceCommands
        }
        composeRule.setContent { FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openSquatCamera() {
        composeRule.onNodeWithTag("btn_start_back_squat").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        composeRule.waitForIdle()
    }

    private fun waitForRepsOnScreen(reps: Int) {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithText("REPS: $reps").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("hud_rep_counter").assertIsDisplayed()
    }

    private fun endSetAndWaitForReview(): Long {
        composeRule.onNodeWithTag("btn_end_set_analyze").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity != null
        }
        return controller.reviewDetailState.value.setEntity!!.id
    }

    /** What the coach said during the set: the cues that carry a frame time (the countdown and "Recording." do not). */
    private fun saidDuringSet(): List<String> = fakeCuePlayer.playedCues.filter { it.frameTimestampMs != null }.map { it.text }

    private fun countsSaid(): List<String> = saidDuringSet().filter { it.toIntOrNull() != null }

    private fun noticesSaid(): List<String> = saidDuringSet().filter { it.startsWith("Counting only") || it.startsWith("I can't") }

    /**
     * The squat camera with the checklist's distance item failing, then "Coach, start": runs until the third rep is
     * on the screen and checks what does not depend on the depth switch.
     */
    private fun coachStartWithTheDistanceItemFailing() {
        // The checklist's distance item (FRM-3) cannot pass: the lifter would have to fill 95% of the picture's height
        setThreshold("frmMinStandingHeightRatio", 0.95)
        val startFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, setupHoldSec = 1.4)
        ).first()
        val checklist = FramingEvaluator.evaluate(startFrame, LiftType.BACK_SQUAT, BodySide.LEFT, controller.thresholdsState.value)
        assertFalse("fixture: the distance item fails", checklist.distanceOk)
        assertTrue("fixture: the checklist is not green", checklist.overallState != FramingOverallState.GREEN)
        assertTrue("fixture: the whole body is in the picture", checklist.fullBodyVisible)

        openHome(voiceCommands = true)
        openSquatCamera()
        val fakeVoice = controller.voiceCommandSource as FakeVoiceCommandSource
        fakeCuePlayer.playedCues.clear()
        assertEquals(VoiceCommand.START_SET, fakeVoice.simulateSpokenTranscript("Coach, start"))

        waitForRepsOnScreen(3)
        assertEquals(CueLibrary.RECORDING_START_CUE, fakeCuePlayer.playedCues.first().text)
        assertEquals("SEG-6: every rep is counted aloud", listOf("1", "2", "3"), countsSaid())
        assertTrue(
            "CUE-7 (owner decision 2026-12-16): the depth cue is not spoken, from the side either (rep 2 is high): ${saidDuringSet()}",
            saidDuringSet().none { it.startsWith("Sit deeper") }
        )
        assertEquals("nothing is wrong that the lifter must change, so no notice", emptyList<String>(), noticesSaid())
        assertTrue(composeRule.onAllNodesWithTag("tracking_check_result").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `SEG-1 Coach start with the camera checklist failing starts the coach, which counts on screen and aloud and gives form cues`() {
        coachStartWithTheDistanceItemFailing()
        assertFalse(
            "DPT-5: no squat rep is called good while the phone does not measure depth: ${saidDuringSet()}",
            saidDuringSet().contains(CueLibrary.CLEAN_REP_CUE)
        )

        val setId = endSetAndWaitForReview()
        assertEquals(3, controller.reviewDetailState.value.reps.count { it.counted })
        val stored = runBlocking { database.dao().getCueLogsForSet(setId) }
        assertTrue(stored.none { it.faultIdOrEvent.startsWith("TRK-") })
        // FRM-9: the distance item does not turn form cues off. The coach judged the reps, and held back "Good."
        // for one reason only: their depth was not measured.
        val withheld = stored.filter { it.faultIdOrEvent == "CLEAN_REP" }
        assertTrue("form cues were on: \"Good.\" was due: ${stored.map { it.faultIdOrEvent to it.suppressedReason }}", withheld.isNotEmpty())
        assertTrue(withheld.all { !it.delivered && !it.spoken && it.suppressedReason == SquatDepthNotMeasured.REASON })
        // DPT-1: nothing about depth is stored as a cue or a flag (rep 2 is high), and every rep says it was not measured
        assertTrue(stored.none { it.faultIdOrEvent == "SQ-1" })
        assertTrue(runBlocking { database.dao().getFaultsForSet(setId) }.none { it.faultId == "SQ-1" })
        val reps = runBlocking { database.dao().getRepsForSet(setId) }.filter { it.counted }
        assertEquals(3, reps.size)
        assertTrue(reps.all { it.notEvaluatedJson.contains(SquatDepthNotMeasured.STORED_ENTRY) })
        assertNull("no notice to shorten on the next set", controller.countingOnlyNoticeOfPreviousSet())
    }

    @Test
    fun `CUE-7 with the phone's depth reading switched on the depth cue is still held and the flag stays on the set`() {
        // The second lock: the hold of M_DEPTH1 is in force whenever the phone's squat checks are switched back on
        setThreshold(PHONE_DEPTH_SWITCH, 1.0)
        setThreshold("sq4PhoneHeelsEnabled", 1.0)
        setThreshold("sq6PhoneLockoutEnabled", 1.0)
        coachStartWithTheDistanceItemFailing()
        assertTrue(
            "FRM-9: the distance item does not turn form cues off (the clean first rep is praised): ${saidDuringSet()}",
            saidDuringSet().contains(CueLibrary.CLEAN_REP_CUE)
        )

        val setId = endSetAndWaitForReview()
        assertEquals(3, controller.reviewDetailState.value.reps.count { it.counted })
        val stored = runBlocking { database.dao().getCueLogsForSet(setId) }
        assertTrue(stored.none { it.faultIdOrEvent.startsWith("TRK-") })
        val depth = stored.filter { it.faultIdOrEvent == "SQ-1" }
        assertEquals(
            "the depth cue is stored as held, not as spoken",
            listOf(LiveCueViewHolds.SUPPRESSED_REASON),
            depth.map { it.suppressedReason }
        )
        assertTrue(depth.none { it.delivered || it.spoken })
        assertTrue(
            "the depth flag stays on the set: the review still shows it",
            runBlocking { database.dao().getFaultsForSet(setId) }.any { it.faultId == "SQ-1" }
        )
        assertNull("no notice to shorten on the next set", controller.countingOnlyNoticeOfPreviousSet())
    }

    @Test
    fun `TRK-6 at the edge of the picture the coach counts, says once why there are no form cues, shows it, and says it short on the next set`() {
        // The lifter's feet and head are inside the picture, and inside the margin the form checks want around it
        setThreshold("frmFrameMarginRatio", 0.15)
        // The first-rep check (TRK-4) would speak on every set: see the test below
        setThreshold("frmFirstRepMaxLostFraction", 0.0)
        openHome()

        // ---- Set 1: the whole sentence ----
        openSquatCamera()
        fakeCuePlayer.playedCues.clear()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        waitForRepsOnScreen(3)

        assertEquals("the coach still counts aloud", listOf("1", "2", "3"), countsSaid())
        assertEquals("said once, in full", listOf(LiveNotices.AT_EDGE), noticesSaid())
        assertEquals("Counting only. You're at the edge of the picture. Move the phone back.", LiveNotices.AT_EDGE)
        assertTrue(
            "said before the first count",
            saidDuringSet().indexOf(LiveNotices.AT_EDGE) < saidDuringSet().indexOf("1")
        )
        assertEquals(
            "FRM-9: no form cue is spoken (rep 2 is high)",
            emptyList<String>(),
            saidDuringSet().filter { it !in countsSaid() && it !in noticesSaid() }
        )
        assertTrue(
            "TRK-4: the first-rep check does not add a second notice",
            fakeCuePlayer.playedCues.none { it.text.contains("lost sight") }
        )
        composeRule.onNodeWithTag("tracking_check_result").assertIsDisplayed()
        assertTrue(
            "the notice is on screen",
            composeRule.onAllNodesWithText(LiveNotices.AT_EDGE).fetchSemanticsNodes().isNotEmpty()
        )

        val firstSetId = endSetAndWaitForReview()
        assertEquals(3, controller.reviewDetailState.value.reps.count { it.counted })
        val logged = runBlocking { database.dao().getCueLogsForSet(firstSetId) }.filter { it.faultIdOrEvent == "TRK-6" }
        assertEquals("CUE-10: kept with the set's voice cues", listOf(LiveNotices.AT_EDGE), logged.map { it.text })
        assertTrue("and marked as heard", logged.single().delivered && logged.single().spoken)
        assertEquals(LiveNotices.AT_EDGE, controller.countingOnlyNoticeOfPreviousSet())

        // ---- Set 2, ten minutes later, same problem: the short form, the whole sentence still on screen ----
        clock.advanceByMs(10 * 60_000L)
        composeRule.onNodeWithTag("btn_review_back").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }
        openSquatCamera()
        fakeCuePlayer.playedCues.clear()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        waitForRepsOnScreen(3)

        assertEquals(listOf("1", "2", "3"), countsSaid())
        assertEquals("said short", listOf("Counting only."), noticesSaid())
        assertTrue(
            "the screen shows the whole sentence",
            composeRule.onAllNodesWithText(LiveNotices.AT_EDGE).fetchSemanticsNodes().isNotEmpty()
        )
        val secondSetId = endSetAndWaitForReview()
        assertEquals(
            listOf("Counting only."),
            runBlocking { database.dao().getCueLogsForSet(secondSetId) }.filter { it.faultIdOrEvent == "TRK-6" }.map { it.text }
        )

        // ---- The short form is for sets a short while apart (frmShortNoticeWindowMin, 30 minutes) ----
        assertEquals(LiveNotices.AT_EDGE, controller.countingOnlyNoticeOfPreviousSet())
        clock.advanceByMs(29 * 60_000L)
        assertEquals("29 minutes after the set", LiveNotices.AT_EDGE, controller.countingOnlyNoticeOfPreviousSet())
        clock.advanceByMs(2 * 60_000L)
        assertNull("31 minutes after the set the whole sentence is due again", controller.countingOnlyNoticeOfPreviousSet())
        setThreshold("frmShortNoticeWindowMin", 45.0)
        assertEquals("the window is a named setting", LiveNotices.AT_EDGE, controller.countingOnlyNoticeOfPreviousSet())

        // A set that is not told anything clears it
        controller.rememberCountingOnlyNotice(null)
        assertNull(controller.countingOnlyNoticeOfPreviousSet())
    }

    @Test
    fun `SEG-8 an RDL is counted from the top on screen and aloud, and nothing else is said or shown`() {
        // With this limit at zero the first-rep check (TRK-4) speaks on every set (the test below)
        setThreshold("frmFirstRepMaxLostFraction", 0.0)
        openHome()
        composeRule.onNodeWithTag("btn_start_deadlift").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_framing_active_set").assertIsDisplayed()
        // With no live camera the screen plays a made-up set; for a Straight-Leg / RDL it is one done from the top
        composeRule.onNodeWithTag("btn_camera_quick_options").performClick()
        composeRule.onNodeWithTag("chip_setup_variant_straight_leg").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_close_set_options").performClick()
        composeRule.waitForIdle()
        assertEquals(LiftVariant.STRAIGHT_LEG, controller.setupState.value.liftVariant)
        fakeCuePlayer.playedCues.clear()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        waitForRepsOnScreen(3)

        assertEquals("SEG-6: every rep is counted aloud", listOf("1", "2", "3"), countsSaid())
        // The made-up set's standing lifter passes the camera checklist, and this screen without a camera plays
        // its "Ready." (FRM-8); with the live camera that is dropped once recording has begun.
        assertEquals(
            "owner's choice C: nothing is said during the set but the count",
            listOf("1", "2", "3"),
            saidDuringSet().filter { it != CueLibrary.FRAMING_READY_CUE }
        )
        assertTrue(
            "TRK-4: the first-rep check stays silent",
            fakeCuePlayer.playedCues.none { it.text.contains("lost sight") }
        )
        assertTrue(
            "nothing is shown where the notices are shown",
            composeRule.onAllNodesWithTag("tracking_check_result").fetchSemanticsNodes().isEmpty()
        )

        val setId = endSetAndWaitForReview()
        val record = runBlocking { database.dao().getCueLogsForSet(setId) }
        assertEquals(
            "the set's cue record says, once and silently, that it was counted from the top",
            listOf(LiveCoachingSession.COUNTED_FROM_TOP_REASON),
            record.filter { it.faultIdOrEvent == LiveCoachingSession.COUNTED_FROM_TOP_EVENT }.map { it.suppressedReason }
        )
        assertTrue(
            "no cue in the record was spoken or shown",
            record.filter { it.faultIdOrEvent != LiveCoachingSession.FRAMING_READY_EVENT }.none { it.delivered || it.spoken }
        )
        assertTrue(record.none { it.faultIdOrEvent.startsWith("TRK-") })
        assertNull("no notice to shorten on the next set", controller.countingOnlyNoticeOfPreviousSet())
    }

    @Test
    fun `TRK-4 the first-rep check still speaks on a set that is not told it is counting only`() {
        // With this limit at zero the first-rep check finds every part "lost" on every set (the fixture of the
        // test above, without the edge problem)
        setThreshold("frmFirstRepMaxLostFraction", 0.0)
        openHome()
        openSquatCamera()
        fakeCuePlayer.playedCues.clear()
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        waitForRepsOnScreen(3)

        assertEquals(emptyList<String>(), noticesSaid().filter { it.startsWith("Counting only") })
        assertEquals(
            "the first-rep check speaks once",
            1,
            fakeCuePlayer.playedCues.count { it.text.contains("lost sight") }
        )
        assertEquals(listOf("1", "2", "3"), countsSaid())
        endSetAndWaitForReview()
        assertNull(controller.countingOnlyNoticeOfPreviousSet())
    }
}
