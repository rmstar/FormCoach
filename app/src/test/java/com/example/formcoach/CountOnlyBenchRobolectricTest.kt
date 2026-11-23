package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.RecordedLandmarkFrame
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.RulesOnlyReportBuilder
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.HistoryScreen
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SEG-2 count-only fallback (bench press) through the real pipeline: a set the camera could not
 * follow is saved with a rep count, no measured reps, and plain guidance; existing 0-rep bench sets
 * are re-checked once on launch without touching an AI review.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class CountOnlyBenchRobolectricTest {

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
        tempDir = File(context.cacheDir, "count_only_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "count_only_settings.preferences_pb") }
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
            clock = FakeClock(1_794_804_041_030L),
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

    /**
     * The controller starts loading settings on the main thread when it is created, and that first load
     * finishes on the main looper. Blocking the main thread (runBlocking) before then leaves the launch-time
     * repair waiting on the settings forever, so run the main looper until the settings have been read once.
     * The app itself runs the repair off the main thread, so this only concerns the test.
     */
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

    /** Five bench reps filmed with a plate in the way: the elbow is never seen and the arm vanishes mid-rep. */
    private fun benchFramesBehindPlate(armHiddenForMostOfEachRep: Boolean = false): List<PoseFrame> {
        val side = BodySide.LEFT
        val arm = (LandmarkIndex.LEFT_ELBOW.index..LandmarkIndex.RIGHT_THUMB.index).toSet()
        val elbows = setOf(LandmarkIndex.LEFT_ELBOW.index, LandmarkIndex.RIGHT_ELBOW.index)
        val clean = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, repCount = 5, leadOutSec = 0.5)
        )
        fun handHeightOf(f: PoseFrame) =
            f.imageLandmark(SideLandmarkIndices.shoulder(side)).y - f.imageLandmark(SideLandmarkIndices.wrist(side)).y
        // Either a narrow band mid-rep, or everything between the very top and the very bottom of the rep
        val hiddenBelow = if (armHiddenForMostOfEachRep) 0.9 * handHeightOf(clean.first()) else 0.20
        return clean.map { f ->
            val handHeight = handHeightOf(f)
            val hidden = if (handHeight > 0.10 && handHeight < hiddenBelow) arm else elbows
            f.copy(
                imageLandmarks = f.imageLandmarks.mapIndexed { i, lm -> if (i in hidden) lm.copy(visibility = 0.1) else lm },
                worldLandmarks = f.worldLandmarks.mapIndexed { i, lm -> if (i in hidden) lm.copy(visibility = 0.1) else lm }
            )
        }
    }

    private fun analyzeBenchSetBehindPlate(runAiReview: Boolean, armHiddenForMostOfEachRep: Boolean = false): Long {
        val videoFile = File(File(context.filesDir, "sets").apply { mkdirs() }, "set_1794804041030_bench_press.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(videoFile)
        return runBlocking {
            controller.executeSetAnalysisFromFrames(
                rawFrames = benchFramesBehindPlate(armHiddenForMostOfEachRep),
                rawVideoFile = videoFile,
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.FLAT_BENCH,
                runGeminiDebrief = runAiReview
            )
        }.setId
    }

    @Test
    fun `count-only bench set starts the AI video review automatically and is labelled as counted only`() {
        val setId = analyzeBenchSetBehindPlate(runAiReview = true)

        val dao = database.dao()
        val set = runBlocking { dao.getSetById(setId) }!!
        assertEquals(5, set.countOnlyReps)
        assertEquals("analyzed", set.status)
        assertTrue(runBlocking { dao.getRepsForSet(setId) }.isEmpty())
        // Owner decision 2026-11-16: the AI review runs even though no rep was measured on-device.
        assertEquals(1, fakeGemini.callCount)
        val request = fakeGemini.recordedRequests.single()
        assertEquals(5, request.countOnlyRepCount)
        assertTrue("no measured reps are sent as if they were measured", request.segmentedReps.isEmpty())
        assertTrue(request.kinematicPayload.reps.isEmpty())
        assertTrue(runBlocking { dao.getLatestReportForSet(setId) }!!.mode != "rules_only")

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
        composeRule.onNodeWithTag("review_count_only_reps", useUnmergedTree = true).assertTextEquals("5")
        composeRule.onNodeWithTag("review_set_status").assertTextEquals("AI Video + Rep Count")
        assertTrue(composeRule.onAllNodesWithTag("tile_review_avg_speed").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `count-only bench set shows the filming cue with the moment the camera lost the arm`() {
        val setId = analyzeBenchSetBehindPlate(runAiReview = false, armHiddenForMostOfEachRep = true)
        val set = runBlocking { database.dao().getSetById(setId) }!!
        assertEquals(5, set.countOnlyReps)
        // The cue is worked out on the phone from the saved landmarks: no AI call.
        assertEquals(0, fakeGemini.callCount)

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
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("filming_cue_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("filming_cue_title", useUnmergedTree = true).assertTextEquals("What the camera saw")
        val caption = composeRule.onNodeWithTag("filming_cue_caption", useUnmergedTree = true)
        caption.assertTextContains("the camera could not follow your arm", substring = true)
        caption.assertTextContains("The dashed box is where it last saw your arm clearly", substring = true)
        // It names one of the five counted reps and never claims what blocked the view.
        val captionText = caption.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text]
            .joinToString(" ") { part -> part.text }
        assertTrue(captionText, Regex("during rep [1-5],").containsMatchIn(captionText))
        assertFalse(captionText, captionText.contains("plate", ignoreCase = true))
        assertFalse(captionText, captionText.contains("rack", ignoreCase = true))
        assertEquals(0, fakeGemini.callCount)
    }

    @Test
    fun `bench set the camera could not follow is saved with a rep count, no measurements and plain guidance`() {
        val bundleSetId = analyzeBenchSetBehindPlate(runAiReview = false)

        val dao = database.dao()
        val set = runBlocking { dao.getSetById(bundleSetId) }!!
        assertEquals(5, set.countOnlyReps)
        assertEquals("rules_only", set.status)
        // Nothing was measured: no rep rows, so nothing can reach bar speed, effort or trends.
        assertTrue(runBlocking { dao.getRepsForSet(bundleSetId) }.isEmpty())
        assertEquals(0, fakeGemini.callCount)

        val report = runBlocking { dao.getLatestReportForSet(bundleSetId) }!!
        assertEquals("rules_only", report.mode)
        assertTrue(report.summary, report.summary.startsWith("Counted 5 bench press reps."))
        assertTrue(report.summary, report.summary.contains("Bar speed and form checks weren't possible"))
        assertEquals("[]", report.positivesJson.filterNot { it.isWhitespace() })
        assertEquals("[]", report.issuesJson.filterNot { it.isWhitespace() })
        assertTrue(report.nextSetFocus, report.nextSetFocus.contains("bench-pad height"))
        assertEquals(RulesOnlyReportBuilder.COUNT_ONLY_CAMERA_FEEDBACK, report.cameraFeedback)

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
        composeRule.onNodeWithTag("review_count_only_reps", useUnmergedTree = true).assertTextEquals("5")
        composeRule.onNodeWithTag("review_set_status").assertTextEquals("Rep Count Only")
        // The card is one line until tapped
        composeRule.onNodeWithTag("review_count_only_card").performClick()
        composeRule.onNodeWithTag("review_count_only_reason", useUnmergedTree = true)
            .assertTextContains("lost sight of your arm", substring = true)
        // FRG-3/FRG-6: no static camera recipe on the card.
        assertTrue(composeRule.onAllNodesWithTag("review_count_only_fix", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("review_count_only_card").assertIsDisplayed()
        // No speed, slowdown or effort is shown for a count-only set.
        listOf("tile_review_reps", "tile_review_avg_speed", "tile_review_slowdown", "tile_review_effort", "chip_post_set_rpe").forEach { tag ->
            assertTrue(tag, composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(composeRule.onAllNodesWithText("0 Reps Detected").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `existing 0-rep bench set is re-checked once on launch and its AI review keeps its issues`() {
        val dao = database.dao()
        val frames = benchFramesBehindPlate()
        val smoother = PoseFrameSmoother()
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val video = File(setsDir, "live_set_1794804041030_bench_press_trimmed.mp4").apply { writeBytes(ByteArray(8_192) { 0x42 }) }
        val landmarks = File(setsDir, "live_set_1794804041030_bench_press_landmarks.json")
        landmarks.writeText(
            LandmarkStreamFile.toJsonString(
                LandmarkStreamFile(
                    liftType = LiftType.BENCH_PRESS,
                    variant = LiftVariant.FLAT_BENCH,
                    nearSide = BodySide.LEFT,
                    scalePxPerCm = 3.5,
                    profileHeightCm = 175.0,
                    recordingFps = 30,
                    frames = frames.map { raw ->
                        val smoothed = smoother.smooth(raw)
                        RecordedLandmarkFrame(raw, smoothed, FramingEvaluator.evaluate(smoothed, LiftType.BENCH_PRESS))
                    }
                )
            )
        )
        val sessionId = runBlocking { dao.insertSession(SessionEntity(lifterId = 1L, startedAt = 1_794_804_041_030L, endedAt = 1_794_804_041_030L)) }
        // The set as an earlier build saved it: 0 reps, no count, already repaired at the current repair version.
        val setId = runBlocking {
            dao.insertSet(
                SetEntity(
                    sessionId = sessionId,
                    lift = LiftType.BENCH_PRESS.name,
                    variant = LiftVariant.FLAT_BENCH.name,
                    load = null,
                    units = "lb",
                    targetReps = null,
                    cueMode = "MODE_A",
                    cameraFacing = "REAR",
                    nearSide = "LEFT",
                    framingStatus = "AMBER",
                    scalePxPerCm = 3.5,
                    videoUri = video.absolutePath,
                    landmarkFileUri = landmarks.absolutePath,
                    videoDurationMs = frames.last().timestampMs,
                    trimmedStartMs = 0L,
                    trimmedEndMs = frames.last().timestampMs,
                    recordingFps = 30,
                    poseFpsStatsJson = """{"mean_fps":30.0,"min_fps":27.0}""",
                    status = "analyzed",
                    createdAt = 1_794_804_041_030L
                )
            )
        }
        val aiIssue = CoachReportIssueDto(
            id = "BP-4",
            title = "Hips Lifting Off the Bench",
            severity = 2,
            source = IssueSource.VISUAL,
            confidence = 0.85,
            reps = listOf(2, 3, 4),
            timestamps = listOf(IssueTimestampRangeDto(4.0, 9.0)),
            whatISee = "Your glutes rise slightly off the pad.",
            whyItMatters = "It leaks leg-drive stability.",
            correctionCue = "Keep your glutes on the bench.",
            drill = "Feet-up bench press."
        )
        val aiIssuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), listOf(aiIssue))
        runBlocking {
            dao.insertCoachReport(
                CoachReportEntity(
                    setId = setId,
                    model = "test-video-model",
                    mode = "deep",
                    requestTokenEstimate = 0,
                    latencyMs = 0L,
                    rawJson = "{}",
                    summary = "AI review of the bench set.",
                    issuesJson = aiIssuesJson,
                    positivesJson = "[]",
                    nextSetFocus = "Keep your glutes down.",
                    safetyFlag = false,
                    disagreementNotes = null,
                    cameraFeedback = null,
                    createdAt = 1_794_804_100_000L
                )
            )
        }
        val prefs = context.getSharedPreferences("formcoach_history_repair", Context.MODE_PRIVATE)
        prefs.edit().putInt("repair_logic_version_set_$setId", FormCoachController.HISTORY_REPAIR_LOGIC_VERSION).commit()

        awaitSettingsLoaded()
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }

        val repaired = runBlocking { dao.getSetById(setId) }!!
        assertEquals(5, repaired.countOnlyReps)
        assertEquals("analyzed", repaired.status)
        assertTrue(runBlocking { dao.getRepsForSet(setId) }.isEmpty())
        val latest = runBlocking { dao.getLatestReportForSet(setId) }!!
        assertEquals("the AI review is still the set's report", "deep", latest.mode)
        val keptIssues = json.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), latest.issuesJson)
        assertEquals(listOf("BP-4"), keptIssues.map { it.id })
        assertEquals(listOf(2, 3, 4), keptIssues.single().reps)
        assertEquals("the re-check never calls the AI", 0, fakeGemini.callCount)
        assertTrue(prefs.getBoolean("count_only_checked_set_$setId", false))
        // FRG-1: the re-check stores how much of the set the camera followed.
        val follow = com.example.formcoach.core.pose.FollowScoreCalculator.decode(repaired.followScoreJson)!!
        assertEquals(LiftType.BENCH_PRESS.name, follow.lift)
        assertEquals(setOf("SHOULDERS", "ELBOWS", "HANDS"), follow.seenByPart.keys)
        assertTrue("the arms were hidden through the reps of this set", follow.score < 0.80)

        // History shows the count and where it came from.
        composeRule.setContent {
            HistoryScreen(sets = listOf(repaired), repCountsBySetId = emptyMap(), onSelectSet = {})
        }
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodesWithText("5 reps (count only)", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithText("AI Video + Rep Count", substring = true).fetchSemanticsNodes().size)
        assertTrue(composeRule.onAllNodesWithText("0 Reps Detected", substring = true).fetchSemanticsNodes().isEmpty())

        // Once only: a set already re-checked is left alone on later launches.
        runBlocking { dao.updateSet(repaired.copy(countOnlyReps = 0)) }
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }
        assertEquals(0, runBlocking { dao.getSetById(setId) }!!.countOnlyReps)
    }

    @Test
    fun `Room MIGRATION_5_6 adds count_only_reps defaulting to zero and keeps existing rows`() {
        val dbFile = File(tempDir, "migration_v5_to_v6.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lift` TEXT NOT NULL, " +
                            "`variant` TEXT NOT NULL, `user_rpe` REAL, `variant_user_selected` INTEGER NOT NULL DEFAULT 0, `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `sets` VALUES (16, 'BENCH_PRESS', 'FLAT_BENCH', NULL, 0, 1794804041030)")
                    db.execSQL("INSERT INTO `sets` VALUES (18, 'OVERHEAD_PRESS', 'STRICT_PRESS', 7.5, 0, 1794806523337)")
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_5_6.migrate(db)
        db.query("SELECT id, lift, user_rpe, count_only_reps FROM sets ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(16, c.getInt(0))
            assertEquals("BENCH_PRESS", c.getString(1))
            assertTrue(c.isNull(2))
            assertEquals(0, c.getInt(3))
            assertTrue(c.moveToNext())
            assertEquals(18, c.getInt(0))
            assertEquals(7.5, c.getDouble(2), 1e-9)
            assertEquals(0, c.getInt(3))
            assertFalse(c.moveToNext())
        }
        helper.close()
    }
}
