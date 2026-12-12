package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * REP-AI-1..3 end-to-end integration tests over the real OfflinePosePass + Room DB + FormCoachController + Compose UI:
 * - Dropping a flagged empty-handed / phantom rep recalculates set speed/fatigue and survives history repairs.
 * - Seeing more reps than on-device tracked converts the set to count-only at the AI's rep count (owner option b).
 * - Re-analyzing an already-saved set applies the AI rep-count fixup and remaps issue rep numbers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class AiRepCountFixupRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var fakeGemini: FakeGeminiClient
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var tempDir: File
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "ai_rep_fixup_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "ai_rep_fixup_settings.preferences_pb") }
        )
        fakeGemini = FakeGeminiClient()
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = fakeGemini,
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_794_900_000_000L),
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    private fun awaitSettingsLoaded() {
        val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
        dsScope.launch {
            settingsRepository.getAppSettings()
            loaded.set(true)
        }
        val deadline = System.currentTimeMillis() + 10_000L
        while (!loaded.get() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue("settings finished loading", loaded.get())
    }

    private fun createOfflinePass(): OfflinePosePass = OfflinePosePass(
        context = context,
        database = database,
        geminiClient = fakeGemini,
        settingsRepository = settingsRepository,
        clock = FakeClock(1_794_900_000_000L)
    )

    @Test
    fun `AI drops trailing empty-handed rep, recalculates speeds, renders note, and survives landmark repair`() {
        awaitSettingsLoaded()
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 5, leadOutSec = 0.6)
        )
        val rawVideo = File(tempDir, "deadlift_5rep.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }

        fakeGemini.simulatedObservedRepCount = 4
        fakeGemini.simulatedFalseRepIndices = listOf(5)
        fakeGemini.simulatedRepCountNote = "Rep 5 was standing up empty-handed after setting the bar down."

        val pass = createOfflinePass()
        val bundle = runBlocking {
            pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.CONVENTIONAL,
                    loadKgOrLb = 225.0,
                    targetReps = 4,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = rawFrames,
                    runGeminiDebrief = true
                )
            )
        }

        val dao = database.dao()
        val setEnt = runBlocking { dao.getSetById(bundle.setId) }!!
        val persistedReps = runBlocking { dao.getRepsForSet(bundle.setId) }.filter { it.counted }
        assertEquals(4, persistedReps.size)
        assertEquals(listOf(1, 2, 3, 4), persistedReps.map { it.repIndex })
        assertEquals(0, setEnt.countOnlyReps)
        assertEquals(4, bundle.kinematicPayload.repCount)
        assertEquals(4, bundle.ruleEvaluation.repEvaluations.count { it.counted })

        // Verify UI renders the adjusted 4-rep count and AI verification note
        runBlocking { controller.loadSetReview(bundle.setId, bundle) }
        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            val thresholds by controller.thresholdsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = thresholds,
                onFeedback = { _, _ -> },
                onSaveLoad = { load, units -> controller.updateCurrentSetLoad(load, units) },
                onSaveRpe = { rpe -> controller.updateCurrentSetRpe(rpe) },
                displayUnits = settings.defaultUnits,
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_ai_rep_count_note").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("tile_review_reps").assertTextContains("4", substring = true)
        composeRule.onNodeWithTag("review_ai_rep_count_note", useUnmergedTree = true)
            .assertTextContains("empty-handed", substring = true)

        // Running landmark repair afterwards must preserve the 4-rep AI fixup without restoring rep 5!
        val repaired = runBlocking { pass.repairSetSegmentationFromLandmarks(bundle.setId, allowAiReanalysis = false) }
        assertTrue(repaired)
        val repsAfterRepair = runBlocking { dao.getRepsForSet(bundle.setId) }.filter { it.counted }
        assertEquals(4, repsAfterRepair.size)
        assertEquals(listOf(1, 2, 3, 4), repsAfterRepair.map { it.repIndex })
    }

    @Test
    fun `AI seeing more reps converts set to count-only at AI count and survives repair`() {
        awaitSettingsLoaded()
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6)
        )
        val rawVideo = File(tempDir, "deadlift_partial_3of8.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }

        fakeGemini.simulatedObservedRepCount = 8
        // REP-AI-2 (2026-11-22): the AI's count replaces the phone's reps only when it places reps outside
        // the stretch they cover; here it sees eight reps starting right at the beginning of the clip.
        fakeGemini.simulatedRepTimes = (0 until 8).map {
            com.example.formcoach.core.gemini.IssueTimestampRangeDto(0.02 + it * 0.1, 0.10 + it * 0.1)
        }
        fakeGemini.simulatedFalseRepIndices = emptyList()
        fakeGemini.simulatedRepCountNote = "Camera missed 5 reps behind the plates; 8 completed reps visible."

        val pass = createOfflinePass()
        val bundle = runBlocking {
            pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.STRAIGHT_LEG,
                    loadKgOrLb = 185.0,
                    targetReps = 8,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = rawFrames,
                    runGeminiDebrief = true
                )
            )
        }

        val dao = database.dao()
        val setEnt = runBlocking { dao.getSetById(bundle.setId) }!!
        assertEquals(8, setEnt.countOnlyReps)
        assertTrue(runBlocking { dao.getRepsForSet(bundle.setId) }.isEmpty())

        runBlocking { controller.loadSetReview(bundle.setId, bundle) }
        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            val thresholds by controller.thresholdsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = thresholds,
                onFeedback = { _, _ -> },
                onSaveLoad = { load, units -> controller.updateCurrentSetLoad(load, units) },
                onSaveRpe = { rpe -> controller.updateCurrentSetRpe(rpe) },
                displayUnits = settings.defaultUnits,
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_count_only_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("review_count_only_reps", useUnmergedTree = true).assertTextEquals("8")
        // The card is one line until tapped
        assertTrue(composeRule.onAllNodesWithTag("review_ai_rep_count_note", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_ai_rep_count_note", useUnmergedTree = true)
            .assertTextContains("missed 5 reps", substring = true)
        assertTrue(composeRule.onAllNodesWithTag("tile_review_avg_speed").fetchSemanticsNodes().isEmpty())

        // Landmark repair must keep the set count-only at 8 reps
        val repaired = runBlocking { pass.repairSetSegmentationFromLandmarks(bundle.setId, allowAiReanalysis = false) }
        assertTrue(repaired)
        val setAfterRepair = runBlocking { dao.getSetById(bundle.setId) }!!
        assertEquals(8, setAfterRepair.countOnlyReps)
        assertTrue(runBlocking { dao.getRepsForSet(bundle.setId) }.isEmpty())
    }

    @Test
    fun `reanalyzeExistingSet drops flagged leading rep and remaps issue rep indices`() {
        awaitSettingsLoaded()
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                repCount = 5,
                leadOutSec = 0.6,
                injectedFaults = listOf(
                    com.example.formcoach.core.dev.FaultInjection(
                        faultId = "DL-7",
                        magnitude = 1.9,
                        targetRepNumbers = setOf(2)
                    )
                )
            )
        )
        val rawVideo = File(tempDir, "deadlift_reanalyze.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }

        val pass = createOfflinePass()
        val initialBundle = runBlocking {
            pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.CONVENTIONAL,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = rawFrames,
                    runGeminiDebrief = false
                )
            )
        }
        val dao = database.dao()
        assertEquals(5, runBlocking { dao.getRepsForSet(initialBundle.setId) }.count { it.counted })

        // Now run AI review flagging rep 1 as a walk-out / setup movement
        fakeGemini.simulatedObservedRepCount = 4
        fakeGemini.simulatedFalseRepIndices = listOf(1)
        fakeGemini.simulatedRepCountNote = "Rep 1 was walking into the bar before lifting."

        val updatedReport = runBlocking {
            pass.reanalyzeExistingSet(setId = initialBundle.setId, mode = DebriefMode.DEEP)
        }
        assertTrue(updatedReport != null)
        assertEquals("deep", updatedReport!!.mode)

        val updatedReps = runBlocking { dao.getRepsForSet(initialBundle.setId) }.filter { it.counted }
        assertEquals(4, updatedReps.size)
        assertEquals(listOf(1, 2, 3, 4), updatedReps.map { it.repIndex })

        val issues = json.decodeFromString(
            ListSerializer(CoachReportIssueDto.serializer()),
            updatedReport!!.issuesJson
        )
        val hipRiseIssue = issues.firstOrNull { it.id == "DL-7" }
        assertTrue("Expected DL-7 issue remapped from rep 2 to rep 1, got issues=$issues", hipRiseIssue != null)
        assertEquals(listOf(1), hipRiseIssue!!.reps)
    }

    private fun showReview() {
        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            val thresholds by controller.thresholdsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = thresholds,
                onFeedback = { _, _ -> },
                onSaveLoad = { load, units -> controller.updateCurrentSetLoad(load, units) },
                onSaveRpe = { rpe -> controller.updateCurrentSetRpe(rpe) },
                displayUnits = settings.defaultUnits,
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
    }

    /** A measured 3-rep deadlift whose AI review reports [aiReps] reps without naming any phone rep as false. */
    private fun measuredDeadliftReviewedAs(aiReps: Int, aiNote: String, fileName: String): com.example.formcoach.pipeline.ProcessedSetBundle {
        awaitSettingsLoaded()
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6)
        )
        val rawVideo = File(tempDir, fileName).also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        fakeGemini.simulatedObservedRepCount = aiReps
        fakeGemini.simulatedFalseRepIndices = emptyList()
        fakeGemini.simulatedRepCountNote = aiNote
        val bundle = runBlocking {
            createOfflinePass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.CONVENTIONAL,
                    loadKgOrLb = 225.0,
                    targetReps = 3,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = rawFrames,
                    runGeminiDebrief = true
                )
            )
        }
        assertEquals(3, runBlocking { database.dao().getRepsForSet(bundle.setId) }.count { it.counted })
        return bundle
    }

    @Test
    fun `REP-AI-2 a plate-measured set shows the AI's different count`() {
        // The Nov 30 9:07 PM situation: the phone measured 3 from the plate, the AI review counted 4, and the
        // screen said nothing about it.
        val bundle = measuredDeadliftReviewedAs(aiReps = 4, aiNote = "On-device tracking missed your 3rd rep.", fileName = "deadlift_plate_differs.mp4")
        val dao = database.dao()
        runBlocking { dao.updateSet(dao.getSetById(bundle.setId)!!.copy(analysisSource = "PLATE_TRACKED")) }
        assertEquals("the phone's reps are kept (REP-AI-2)", 3, runBlocking { dao.getRepsForSet(bundle.setId) }.count { it.counted })

        runBlocking { controller.loadSetReview(bundle.setId, bundle) }
        showReview()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_ai_rep_count_note", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("tile_review_reps").assertTextContains("3", substring = true)
        // The fixed sentence, without "Rep count verified by AI video review" in front of a count the AI disputes.
        composeRule.onNodeWithTag("review_ai_rep_count_note", useUnmergedTree = true)
            .assertTextEquals("The AI review counted 4 reps; the phone measured 3. The phone's measurements are shown.")
        // PLT-16: with the counts apart, the set can be measured from the plate again (the saved pick is re-checked).
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_remeasure_from_plate").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `REP-AI-2 a plate-measured set shows no AI count line when the counts agree`() {
        val bundle = measuredDeadliftReviewedAs(aiReps = 3, aiNote = "Three clean pulls counted.", fileName = "deadlift_plate_agrees.mp4")
        val dao = database.dao()
        runBlocking { dao.updateSet(dao.getSetById(bundle.setId)!!.copy(analysisSource = "PLATE_TRACKED")) }

        runBlocking { controller.loadSetReview(bundle.setId, bundle) }
        showReview()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("tile_review_reps").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("tile_review_reps").assertTextContains("3", substring = true)
        assertTrue(composeRule.onAllNodesWithTag("review_ai_rep_count_note", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // A plate-measured set the AI agrees with has nothing to re-measure when the phone did not find its plate by
        // itself (this set has no saved pick; PLT-16).
        composeRule.onNodeWithTag("btn_toggle_set_tools").performScrollTo().performClick()
        assertTrue(composeRule.onAllNodesWithTag("btn_remeasure_from_plate").fetchSemanticsNodes().isEmpty())

        // The rule behind the line, case by case.
        val differs = com.example.formcoach.ui.SetAnalysisNotices.aiCountDiffersNote(6, 5)
        assertEquals(differs, com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote("PLATE_TRACKED", 5, 6, "own note"))
        assertEquals(differs, com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote("MEASURED", 5, 6, "own note"))
        assertEquals(null, com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote("PLATE_TRACKED", 4, 4, "own note"))
        assertEquals(null, com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote("PLATE_TRACKED", 4, null, null))
        assertEquals("own note", com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote("MEASURED", 4, 4, "own note"))
        // Nothing measured on the phone (count-only): the AI's own note, as before.
        assertEquals("own note", com.example.formcoach.ui.SetAnalysisNotices.aiRepCountNote("AI_ESTIMATE", 0, 8, "own note"))
        assertTrue(com.example.formcoach.ui.SetAnalysisNotices.aiCountDiffers(3, 4))
        assertTrue(!com.example.formcoach.ui.SetAnalysisNotices.aiCountDiffers(0, 4))
        assertTrue(!com.example.formcoach.ui.SetAnalysisNotices.aiCountDiffers(3, null))
    }
}
