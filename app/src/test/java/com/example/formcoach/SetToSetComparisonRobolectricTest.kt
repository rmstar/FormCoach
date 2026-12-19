package com.example.formcoach

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.RecordedLandmarkFrame
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.PreviousSetComparison
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.pipeline.AiReviewTrigger
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SetAnalysisNotices
import com.example.formcoach.ui.SetReviewDetailState
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S2S-1..S2S-4 (owner's rule of 2026-12-11) end to end over the real OfflinePosePass, Room, the request builder
 * and the review screen: a set's AI review is compared with the set right before it (same lift, variation and
 * load, same day, at most 30 minutes earlier), that set is described once in the request, the review stores which
 * set it was compared with, and the screen shows the comparison under the Coach Summary.
 *
 * Also the database side of the milestone: format v11 opens as v12 with every row kept, a newer format is never
 * erased, and the app's version code keeps pace with the format.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class SetToSetComparisonRobolectricTest {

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

    /** The zone in which "the same calendar day" is judged in these tests, whatever the machine's own zone is. */
    private val zone: ZoneId = ZoneId.of("America/Los_Angeles")

    /** Epoch ms of a local evening time on Nov 28, 2026. */
    private fun at(hour: Int, minute: Int): Long =
        ZonedDateTime.of(2026, 11, 28, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "s2s_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "s2s_settings.preferences_pb") }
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
            clock = FakeClock(at(21, 0)),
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

    private fun <T> onIo(block: suspend () -> T): T {
        val job = dsScope.async { block() }
        val deadline = System.currentTimeMillis() + 30_000L
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue("finished in time", job.isCompleted)
        return runBlocking { job.await() }
    }

    private fun pass() = OfflinePosePass(
        context = context,
        database = database,
        geminiClient = fakeGemini,
        settingsRepository = settingsRepository,
        clock = FakeClock(at(21, 0)),
        zoneId = zone
    )

    private val deadliftSpec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3)
    private val squatSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3)

    /** A saved set as the app stores it: landmark file, clip, and a row recorded at [recordedAtMs]. */
    private fun seedSavedSet(
        recordedAtMs: Long,
        spec: SyntheticSetSpec,
        storedLift: LiftType,
        storedVariant: LiftVariant,
        load: Double? = 260.0
    ): Long {
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val smoother = PoseFrameSmoother()
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val tag = storedLift.name.lowercase()
        val video = File(setsDir, "live_set_${recordedAtMs}_${tag}_trimmed.mp4").apply { writeBytes(ByteArray(8_192) { 0x42 }) }
        val landmarks = File(setsDir, "live_set_${recordedAtMs}_${tag}_landmarks.json")
        landmarks.writeText(
            LandmarkStreamFile.toJsonString(
                LandmarkStreamFile(
                    liftType = storedLift,
                    variant = storedVariant,
                    nearSide = BodySide.LEFT,
                    scalePxPerCm = spec.scalePxPerCm,
                    profileHeightCm = 175.0,
                    recordingFps = 30,
                    frames = frames.map { raw ->
                        val smoothed = smoother.smooth(raw)
                        RecordedLandmarkFrame(raw, smoothed, FramingEvaluator.evaluate(smoothed, storedLift))
                    }
                )
            )
        )
        val dao = database.dao()
        val sessionId = runBlocking { dao.insertSession(SessionEntity(lifterId = 1L, startedAt = recordedAtMs, endedAt = recordedAtMs)) }
        return runBlocking {
            dao.insertSet(
                SetEntity(
                    sessionId = sessionId,
                    lift = storedLift.name,
                    variant = storedVariant.name,
                    load = load,
                    units = "lb",
                    targetReps = null,
                    cueMode = "MODE_A",
                    cameraFacing = "REAR",
                    nearSide = "LEFT",
                    framingStatus = "GREEN",
                    scalePxPerCm = spec.scalePxPerCm,
                    videoUri = video.absolutePath,
                    landmarkFileUri = landmarks.absolutePath,
                    videoDurationMs = frames.last().timestampMs,
                    trimmedStartMs = 0L,
                    trimmedEndMs = frames.last().timestampMs,
                    recordingFps = 30,
                    poseFpsStatsJson = """{"mean_fps":30.0,"min_fps":27.0}""",
                    status = "rules_only",
                    createdAt = recordedAtMs
                )
            )
        }
    }

    private fun review(setId: Long): CoachReportEntity = onIo {
        pass().reanalyzeExistingSet(setId = setId, mode = DebriefMode.DEEP, trigger = AiReviewTrigger.BUTTON)
    }!!

    @Test
    fun `S2S-1 S2S-2 S2S-4 a review is compared with the set right before it, described once, and stores which set that was`() {
        val first = seedSavedSet(at(20, 6), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL)
        val second = seedSavedSet(at(20, 18), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL)
        val sumo = seedSavedSet(at(20, 25), deadliftSpec, LiftType.DEADLIFT, LiftVariant.SUMO)
        awaitSettingsLoaded()
        fakeGemini.simulatedDetectedLift = "DEADLIFT"
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedProgressVsPrevious = "Hips rose with the chest this time."

        // The first set of the workout: nothing to compare with. The model wrote a comparison anyway; it is dropped.
        val firstReview = review(first)
        assertNull(fakeGemini.recordedRequests.last().previousSet)
        assertNull(firstReview.comparedWithSetId)
        assertNull(PreviousSetComparison.sentenceOf(firstReview.rawJson))
        val firstRequestText = fakeGemini.recordedRequestJsons.last().toString()
        assertTrue(firstRequestText.contains("There is no earlier set to compare this one with"))
        assertFalse(firstRequestText.contains("Recorded "))

        // The second set, twelve minutes later: compared with the first, as its review described it.
        val secondReview = review(second)
        val described = fakeGemini.recordedRequests.last().previousSet
        assertNotNull(described)
        assertEquals(first, described!!.setId)
        assertEquals(12.0, described.minutesBefore, 1e-9)
        assertEquals(260.0, described.load!!, 1e-9)
        assertEquals("lb", described.loadUnitsSymbol)
        assertEquals(3, described.repCount)
        assertEquals(firstReview.summary, described.summary)
        val firstIssues = json.decodeFromString(ListSerializer(CoachReportIssueDto.serializer()), firstReview.issuesJson)
        assertEquals(firstIssues.map { Triple(it.id, it.title, it.reps) }, described.issues.map { Triple(it.id, it.title, it.reps) })
        assertEquals(first, secondReview.comparedWithSetId)
        assertEquals("Hips rose with the chest this time.", PreviousSetComparison.sentenceOf(secondReview.rawJson))
        // In the request body the previous set appears once.
        val secondRequestText = fakeGemini.recordedRequestJsons.last().toString()
        assertEquals(1, Regex(Regex.escape(GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER)).findAll(secondRequestText).count())
        assertEquals(1, Regex("Recorded 12 min before this set").findAll(secondRequestText).count())
        assertFalse(secondRequestText.contains("PREVIOUS SET SUMMARIES FOR CONTINUITY"))

        // A different variation is a different lift: the sumo set seven minutes later has no previous set.
        val sumoReview = review(sumo)
        assertNull(fakeGemini.recordedRequests.last().previousSet)
        assertNull(sumoReview.comparedWithSetId)

        // Reviewing the first set again, now that later sets exist: still nothing to compare with.
        val firstAgain = review(first)
        assertNull(fakeGemini.recordedRequests.last().previousSet)
        assertNull(firstAgain.comparedWithSetId)

        // The review screen gets the time of the set the review was compared with.
        runBlocking { controller.loadSetReview(second) }
        assertEquals(at(20, 6), controller.reviewDetailState.value.comparedWithSetRecordedAtMs)
        runBlocking { controller.loadSetReview(first) }
        assertNull(controller.reviewDetailState.value.comparedWithSetRecordedAtMs)
    }

    @Test
    fun `S2S-1 S2S-2 no comparison when the previous set has no AI review, is too long ago or had another load`() {
        val unreviewed = seedSavedSet(at(20, 0), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL)
        val next = seedSavedSet(at(20, 10), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL)
        val late = seedSavedSet(at(20, 45), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL)
        val heavier = seedSavedSet(at(20, 52), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, load = 270.0)
        val loadNotEntered = seedSavedSet(at(20, 58), deadliftSpec, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, load = null)
        awaitSettingsLoaded()
        fakeGemini.simulatedDetectedLift = "DEADLIFT"
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedProgressVsPrevious = "Same as before."

        // The set before it was never reviewed by the AI: there is nothing of it to compare against.
        val nextReview = review(next)
        assertNull(fakeGemini.recordedRequests.last().previousSet)
        assertNull(nextReview.comparedWithSetId)
        assertNull(PreviousSetComparison.sentenceOf(nextReview.rawJson))

        // 35 minutes after the set before it: over the 30-minute limit, although that set has a review now.
        val lateReview = review(late)
        assertNull(fakeGemini.recordedRequests.last().previousSet)
        assertNull(lateReview.comparedWithSetId)

        // 7 minutes later but 10 lb heavier: a different load.
        review(heavier)
        assertNull(fakeGemini.recordedRequests.last().previousSet)

        // 6 minutes later with no load entered: taken to be the same load, so it is compared with the 270 lb set.
        val notEnteredReview = review(loadNotEntered)
        assertEquals(heavier, fakeGemini.recordedRequests.last().previousSet!!.setId)
        assertEquals(heavier, notEnteredReview.comparedWithSetId)

        // The limit is the threshold from Settings: at 40 minutes the late set is compared with the set before it.
        onIo { settingsRepository.updateThreshold("gemPreviousSetMaxGapMin", 40.0) }
        val lateAgain = review(late)
        assertEquals(next, fakeGemini.recordedRequests.last().previousSet!!.setId)
        assertEquals(next, lateAgain.comparedWithSetId)
    }

    @Test
    fun `S2S-1 FB-4 after the app corrects a wrongly selected lift the review is compared with the corrected lift's previous set`() {
        // 9:07 PM: a squat set, reviewed. 9:18 PM: another squat set, filmed with Bench Press selected.
        val squat = seedSavedSet(at(21, 7), squatSpec, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, load = 225.0)
        val filmedAsBench = seedSavedSet(at(21, 18), squatSpec, LiftType.BENCH_PRESS, LiftVariant.FLAT_BENCH, load = 225.0)
        awaitSettingsLoaded()
        fakeGemini.simulatedDetectedLift = "BACK_SQUAT"
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedProgressVsPrevious = "Depth matched the last set."
        review(squat)
        val squatVariant = runBlocking { database.dao().getSetById(squat) }!!.variant
        val requestsBefore = fakeGemini.recordedRequests.size

        val finalReview = review(filmedAsBench)

        val relabelled = runBlocking { database.dao().getSetById(filmedAsBench) }!!
        assertEquals("BACK_SQUAT", relabelled.lift)
        assertEquals("BENCH_PRESS", relabelled.filmedAsLift)
        assertEquals("both sets are stored as the same squat variation", squatVariant, relabelled.variant)
        val requests = fakeGemini.recordedRequests.drop(requestsBefore)
        assertEquals(listOf(LiftType.BENCH_PRESS, LiftType.BACK_SQUAT), requests.map { it.liftType })
        // As a bench press it had no previous set; as the squat it was, it is compared with the 9:07 PM squat.
        assertNull(requests[0].previousSet)
        assertEquals(squat, requests[1].previousSet!!.setId)
        assertEquals(11.0, requests[1].previousSet!!.minutesBefore, 1e-9)
        assertEquals(squat, finalReview.comparedWithSetId)
        assertEquals("Depth matched the last set.", PreviousSetComparison.sentenceOf(finalReview.rawJson))
    }

    @Test
    fun `S2S-1 S2S-3 S2S-4 at set end the second set of a lift is compared with the first and the screen names it`() {
        awaitSettingsLoaded()
        fakeGemini.simulatedDetectedLift = "DEADLIFT"
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedProgressVsPrevious = "Bar stayed closer to your legs than last set."
        val frames = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.6))
        fun recordSet(name: String, recordedAtMs: Long) = runBlocking {
            pass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.CONVENTIONAL,
                    loadKgOrLb = 225.0,
                    targetReps = 3,
                    rawVideoFile = File(tempDir, name).also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) },
                    preRecordedFrames = frames,
                    runGeminiDebrief = true,
                    appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24),
                    overrideCreatedAtMs = recordedAtMs
                )
            )
        }

        val firstBundle = recordSet("s2s_first.mp4", at(20, 6))
        assertTrue(firstBundle.usedGemini)
        assertNull(fakeGemini.recordedRequests.last().previousSet)
        val dao = database.dao()
        val firstReport = runBlocking { dao.getLatestReportForSet(firstBundle.setId) }!!
        assertNull(firstReport.comparedWithSetId)
        assertNull("nothing to compare the first set with", PreviousSetComparison.sentenceOf(firstReport.rawJson))

        val secondBundle = recordSet("s2s_second.mp4", at(20, 15))
        assertEquals(firstBundle.setId, fakeGemini.recordedRequests.last().previousSet!!.setId)
        assertEquals(9.0, fakeGemini.recordedRequests.last().previousSet!!.minutesBefore, 1e-9)
        val secondReport = runBlocking { dao.getLatestReportForSet(secondBundle.setId) }!!
        assertEquals(firstBundle.setId, secondReport.comparedWithSetId)

        // The review screen: the comparison sits under the Coach Summary and names the earlier set by its time.
        runBlocking { controller.loadSetReview(secondBundle.setId, secondBundle) }
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = controller.reviewDetailState.value,
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_comparison_text", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("review_comparison_label", useUnmergedTree = true)
            .assertTextEquals(SetAnalysisNotices.comparedWithSetLabel(at(20, 6)))
        composeRule.onNodeWithTag("review_comparison_text", useUnmergedTree = true)
            .assertTextEquals("Bar stayed closer to your legs than last set.")
        assertTrue(Regex("Compared with your \\d{1,2}:\\d{2} [AP]M set").matches(SetAnalysisNotices.comparedWithSetLabel(at(20, 6))))
    }

    private fun reportEntity(
        rawJson: String,
        mode: String = "deep",
        comparedWithSetId: Long? = null
    ) = CoachReportEntity(
        setId = 81L,
        model = if (mode == "rules_only") "rules-only" else "test-model",
        mode = mode,
        requestTokenEstimate = 0,
        latencyMs = 0L,
        timeToSummaryMs = 0L,
        rawJson = rawJson,
        summary = "Six solid conventional deadlifts.",
        issuesJson = "[]",
        positivesJson = "[]",
        nextSetFocus = "Stand tall at the top.",
        safetyFlag = false,
        disagreementNotes = null,
        cameraFeedback = null,
        createdAt = at(20, 19),
        comparedWithSetId = comparedWithSetId
    )

    private fun savedSet(id: Long, recordedAtMs: Long) = SetEntity(
        id = id,
        sessionId = 1L,
        lift = LiftType.DEADLIFT.name,
        variant = LiftVariant.CONVENTIONAL.name,
        load = 260.0,
        units = "lb",
        targetReps = null,
        cueMode = "MODE_A",
        cameraFacing = "REAR",
        nearSide = "LEFT",
        framingStatus = "GREEN",
        scalePxPerCm = 3.5,
        videoUri = null,
        videoDurationMs = 50_000L,
        trimmedStartMs = 0L,
        trimmedEndMs = 50_000L,
        recordingFps = 30,
        poseFpsStatsJson = "{}",
        status = "analyzed",
        createdAt = recordedAtMs
    )

    private val withSentence =
        """{"summary":"Six solid conventional deadlifts.","progress_vs_previous":"Clear improvement: early hip rise dropped to a minor blip on rep 2."}"""

    @Test
    fun `S2S-3 the comparison line names the set, falls back for old reviews and deleted sets, and is absent without a sentence`() {
        val sentence = "Clear improvement: early hip rise dropped to a minor blip on rep 2."
        // A review that names the set it was compared with.
        val named = SetAnalysisNotices.comparisonLine(reportEntity(withSentence, comparedWithSetId = 80L), at(20, 6))!!
        assertEquals(SetAnalysisNotices.comparedWithSetLabel(at(20, 6)), named.label)
        assertEquals(sentence, named.sentence)
        // That set has been deleted since.
        assertEquals(
            SetAnalysisNotices.COMPARED_WITH_THE_SET_BEFORE,
            SetAnalysisNotices.comparisonLine(reportEntity(withSentence, comparedWithSetId = 80L), null)!!.label
        )
        // A review from before 2026-12-11 names no set: it was compared with earlier reviews of the lift.
        val old = SetAnalysisNotices.comparisonLine(reportEntity(withSentence), null)!!
        assertEquals("Compared with earlier sets", old.label)
        assertEquals(sentence, old.sentence)
        // Nothing to show: no sentence, an empty one, a rules-only report, no report.
        assertNull(SetAnalysisNotices.comparisonLine(reportEntity("""{"summary":"s"}""", comparedWithSetId = 80L), at(20, 6)))
        assertNull(SetAnalysisNotices.comparisonLine(reportEntity("""{"summary":"s","progress_vs_previous":" "}"""), null))
        assertNull(SetAnalysisNotices.comparisonLine(reportEntity(withSentence, mode = "rules_only"), null))
        assertNull(SetAnalysisNotices.comparisonLine(null, at(20, 6)))
        // Fault codes the model slipped into the sentence are not shown to the lifter.
        val coded = SetAnalysisNotices.comparisonLine(
            reportEntity("""{"summary":"s","progress_vs_previous":"DL-7 improved on every rep."}""", comparedWithSetId = 80L), at(20, 6)
        )!!
        assertFalse(coded.sentence, coded.sentence.contains("DL-7"))

        // On the screen: an old review shows the neutral label.
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(setEntity = savedSet(81L, at(20, 18)), report = reportEntity(withSentence)),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("review_comparison_label", useUnmergedTree = true).assertTextEquals("Compared with earlier sets")
        composeRule.onNodeWithTag("review_comparison_text", useUnmergedTree = true).assertTextEquals(sentence)
    }

    @Test
    fun `S2S-3 a review without a comparison shows no comparison line`() {
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(
                    setEntity = savedSet(81L, at(20, 18)),
                    report = reportEntity("""{"summary":"Six solid conventional deadlifts."}""", comparedWithSetId = 80L),
                    comparedWithSetRecordedAtMs = at(20, 6)
                ),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("review_summary_text", useUnmergedTree = true).assertTextEquals("Six solid conventional deadlifts.")
        assertTrue(composeRule.onAllNodesWithTag("review_comparison_label", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("review_comparison_text", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    // ---- The database: v11 opens as v12 with everything kept, and a format this build cannot read is never erased ----

    private fun counts(file: File): Map<String, Long> = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
        listOf("sets", "reps", "faults", "cue_logs", "coach_reports", "snippets", "sessions").associateWith { table ->
            raw.rawQuery("SELECT COUNT(*) FROM `$table`", null).use { c -> c.moveToFirst(); c.getLong(0) }
        }
    }

    @Test
    fun `S2S-4 a v11 database opens as v12 through the app's own builder with every row kept and old reviews compared with no set`() = runBlocking {
        val dbFile = File(tempDir, "room_v11_to_v12.db")
        // The app's builder (FormCoachDatabase.builderFor): no destructive fallback, so a wrong migration fails here.
        fun openAsTheAppDoes(): FormCoachDatabase =
            FormCoachDatabase.builderFor(context, dbFile.absolutePath).allowMainThreadQueries().build()

        // 1. Let Room create the schema and some history.
        val created = openAsTheAppDoes()
        val lifterId = created.dao().upsertLifterProfile(LifterProfileEntity(heightCm = 175.0, createdAt = 1L))
        val sessionId = created.dao().insertSession(SessionEntity(lifterId = lifterId, startedAt = at(20, 18), endedAt = null, notes = "dl"))
        val setId = created.dao().insertSet(savedSet(0L, at(20, 18)).copy(sessionId = sessionId))
        created.close()

        // 2. Rewind coach_reports to the exact v11 table (no compared_with_set_id), with one old review in it.
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            val v12Ddl = raw.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='coach_reports'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            assertTrue(v12Ddl, v12Ddl.contains("`compared_with_set_id` INTEGER"))
            val v11Ddl = v12Ddl.replace(", `compared_with_set_id` INTEGER", "")
            assertFalse(v11Ddl.contains("compared_with_set_id"))
            val indexDdl = raw.rawQuery("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='coach_reports' AND sql IS NOT NULL", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            raw.execSQL("DROP TABLE `coach_reports`")
            raw.execSQL(v11Ddl)
            indexDdl.forEach { raw.execSQL(it) }
            raw.execSQL(
                "INSERT INTO coach_reports (set_id, model, mode, request_token_estimate, prompt_tokens, candidates_tokens, thoughts_tokens, " +
                    "cached_tokens, actual_cost_usd, latency_ms, time_to_summary_ms, raw_json, schema_failed_raw_output, summary, issues, positives, " +
                    "next_set_focus, safety_flag, disagreement_notes, camera_feedback, created_at) VALUES " +
                    "($setId, 'gemini-4-carbon', 'deep', 60000, 64755, 1227, 900, 0, 0.1418, 91875, 79034, " +
                    "'{\"summary\":\"Six solid conventional deadlifts.\",\"progress_vs_previous\":\"Clear improvement.\"}', NULL, " +
                    "'Six solid conventional deadlifts.', '[]', '[]', 'Stand tall.', 0, NULL, NULL, ${at(20, 19)})"
            )
            raw.version = 11
        }
        val before = counts(dbFile)
        assertEquals(1L, before["coach_reports"])
        assertEquals(1L, before["sets"])

        // 3. The app's builder migrates it (Room validates the migrated schema when it opens the file).
        val migrated = openAsTheAppDoes()
        val keptSet = migrated.dao().getSetById(setId)
        assertNotNull("the set must survive the migration", keptSet)
        val oldReview = migrated.dao().getLatestAiReportForSet(setId)!!
        assertEquals("gemini-4-carbon", oldReview.model)
        assertEquals(0.1418, oldReview.actualCostUsd, 1e-9)
        assertNull("a review made before the change was compared with no single set", oldReview.comparedWithSetId)
        assertEquals("Clear improvement.", PreviousSetComparison.sentenceOf(oldReview.rawJson))
        assertEquals(FormCoachDatabase.SCHEMA_VERSION, migrated.openHelper.readableDatabase.version)
        assertTrue(FormCoachDatabase.SCHEMA_VERSION >= 12)
        // New reviews can name the set they were compared with.
        val newId = migrated.dao().insertCoachReport(oldReview.copy(id = 0L, comparedWithSetId = setId, createdAt = at(20, 30)))
        assertEquals(setId, migrated.dao().getLatestAiReportForSet(setId)!!.comparedWithSetId)
        assertTrue(newId > oldReview.id)
        migrated.close()
        val after = counts(dbFile)
        assertEquals(before + ("coach_reports" to 2L), after)

        // 4. Running the migration again on an already migrated table changes nothing.
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw -> raw.version = 11 }
        val again = openAsTheAppDoes()
        assertEquals(setId, again.dao().getLatestAiReportForSet(setId)!!.comparedWithSetId)
        again.close()
        assertEquals(after, counts(dbFile))
    }

    @Test
    fun `a database written by a newer build is not erased - opening it fails and the file keeps its rows`() = runBlocking {
        val dbFile = File(tempDir, "room_newer_format.db")
        fun openAsTheAppDoes(): FormCoachDatabase =
            FormCoachDatabase.builderFor(context, dbFile.absolutePath).allowMainThreadQueries().build()
        val created = openAsTheAppDoes()
        val lifterId = created.dao().upsertLifterProfile(LifterProfileEntity(heightCm = 175.0, createdAt = 1L))
        val sessionId = created.dao().insertSession(SessionEntity(lifterId = lifterId, startedAt = at(20, 18), endedAt = null, notes = "dl"))
        val setId = created.dao().insertSet(savedSet(0L, at(20, 18)).copy(sessionId = sessionId))
        created.dao().insertCoachReport(reportEntity(withSentence).copy(setId = setId))
        created.close()
        val newer = FormCoachDatabase.SCHEMA_VERSION + 1
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw -> raw.version = newer }
        val before = counts(dbFile)
        assertEquals(1L, before["sets"])
        assertEquals(1L, before["coach_reports"])

        // This build cannot read the newer format. Until 2026-12-11 it dropped every table here.
        val db = openAsTheAppDoes()
        val failure = runCatching { db.dao().getSetById(setId) }.exceptionOrNull()
        assertNotNull("opening a newer format must fail, not start over", failure)
        assertTrue(failure.toString(), failure is IllegalStateException)
        runCatching { db.close() }

        // The file is as it was: same rows, still the newer format.
        assertEquals(before, counts(dbFile))
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            assertEquals(newer, raw.version)
        }
    }

    @Test
    fun `the app's version code is at least the database format version so an older build cannot be installed over a newer one`() {
        // Builds made before 2026-12-11 erase the database when they meet a newer format. Android refuses to install
        // a build with a lower version code over one with a higher code, which keeps those builds off newer data.
        assertTrue(
            "raise versionCode in app/build.gradle.kts together with FormCoachDatabase.SCHEMA_VERSION",
            BuildConfig.VERSION_CODE >= FormCoachDatabase.SCHEMA_VERSION
        )
    }

    /**
     * Dry run of this build's database upgrade on a copy of a real database, e.g. one pulled from the phone before
     * an install. Does nothing unless FORMCOACH_DB_DRY_RUN_DIR names a folder holding formcoach.db (with its -wal
     * and -shm files when present). The files are copied; the originals are never opened.
     */
    @Test
    fun `opt-in dry run - a copy of a real database opens with this build and keeps every row`() = runBlocking {
        val dir = System.getenv("FORMCOACH_DB_DRY_RUN_DIR")?.trim()?.takeIf { it.isNotEmpty() }?.let(::File) ?: return@runBlocking
        val source = File(dir, "formcoach.db")
        assertTrue("no formcoach.db in $dir", source.exists())
        val copy = File(tempDir, "dry_run_formcoach.db")
        source.copyTo(copy)
        listOf("-wal", "-shm").forEach { suffix ->
            File(dir, "formcoach.db$suffix").takeIf { it.exists() }?.copyTo(File(tempDir, "dry_run_formcoach.db$suffix"))
        }
        val versionBefore = SQLiteDatabase.openDatabase(copy.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { it.version }
        val before = counts(copy)
        val reviewsBefore = SQLiteDatabase.openDatabase(copy.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            raw.rawQuery("SELECT COUNT(*), COALESCE(SUM(LENGTH(raw_json)), 0) FROM coach_reports", null).use { c -> c.moveToFirst(); c.getLong(0) to c.getLong(1) }
        }

        val db = FormCoachDatabase.builderFor(context, copy.absolutePath).allowMainThreadQueries().build()
        val sets = db.dao().getAllSets()
        val withLink = sets.count { set -> db.dao().getLatestReportForSet(set.id)?.comparedWithSetId != null }
        val versionAfter = db.openHelper.readableDatabase.version
        val integrity = db.openHelper.readableDatabase.query("PRAGMA integrity_check").use { c -> c.moveToFirst(); c.getString(0) }
        db.close()
        val after = counts(copy)
        val reviewsAfter = SQLiteDatabase.openDatabase(copy.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            raw.rawQuery("SELECT COUNT(*), COALESCE(SUM(LENGTH(raw_json)), 0) FROM coach_reports", null).use { c -> c.moveToFirst(); c.getLong(0) to c.getLong(1) }
        }
        println(
            "DB_DRY_RUN version $versionBefore -> $versionAfter | integrity $integrity | rows before $before | rows after $after | " +
                "sets read through Room ${sets.size} | reviews naming a compared set $withLink | review text bytes ${reviewsBefore.second} -> ${reviewsAfter.second}"
        )
        assertEquals("ok", integrity)
        assertEquals(FormCoachDatabase.SCHEMA_VERSION, versionAfter)
        assertEquals(before, after)
        assertEquals(reviewsBefore, reviewsAfter)
        assertEquals(before["sets"], sets.size.toLong())
        assertEquals("no old review names a compared set", 0, withLink)
    }
}
