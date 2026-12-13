package com.example.formcoach

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.PlateDetectionMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.FollowUpCard
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.pose.PlateTrackedSetResult
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.data.settings.UsageLedgerEntry
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.FollowUpTransportResult
import com.example.formcoach.pipeline.OfflinePlateDetector
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.PlateTrackRunner
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * PRD GEM-8 & Appendix E (M_PRICE1): end-to-end tests through the real pipeline, Room DB,
 * DataStore ledger, Ask AI, cloud plate search, and the one-time December 2026 cost correction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiPricingAndMigrationRobolectricTest {

    private val pacific: ZoneId = ZoneId.of("America/Los_Angeles")

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository

    private fun pacificMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, second, 0, pacific).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "pricing_test_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "pricing_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore("AIzaSyFakeKeyForPricingTests000000000"))
    }

    @After
    fun tearDown() {
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    private fun newPass(
        clock: FakeClock,
        gemini: FakeGeminiClient,
        plateTrackRunner: PlateTrackRunner = stubPlateRunner(),
        offlinePlateDetector: OfflinePlateDetector = unavailableOfflineDetector
    ): OfflinePosePass = OfflinePosePass(
        context = context,
        database = database,
        geminiClient = gemini,
        settingsRepository = settingsRepository,
        networkStatusProvider = FakeNetworkStatusProvider(),
        clock = clock,
        plateTrackRunner = plateTrackRunner,
        offlinePlateDetector = offlinePlateDetector
    )

    private val unavailableOfflineDetector = object : OfflinePlateDetector {
        override fun isModelAvailable(): Boolean = false
        override fun detectMovingPlate(
            videoFile: File,
            clipOriginRawMs: Long,
            candidateTimestampsRawMs: List<Long>,
            poseScaleNormPerCm: Double?,
            poseSizeReliable: Boolean,
            thresholds: ThresholdConfig,
            lifterFrames: List<com.example.formcoach.core.pose.PoseFrame>
        ): PlateAnchorBox? = null
    }

    private fun stubPlateRunner(): PlateTrackRunner = object : PlateTrackRunner {
        override fun extractAnchorJpegBytes(videoFile: File, anchorTimestampRawMs: Long, clipOriginRawMs: Long): ByteArray =
            ByteArray(64) { 0x2A }

        override fun findPeakMotionAnchorRawMs(videoFile: File, clipOriginRawMs: Long): Pair<Long, Long> =
            1_000L to 2_000L

        override fun trackPlate(
            videoFile: File,
            anchorBox: PlateAnchorBox,
            repWindowsRawMs: List<AiRepTime>,
            liftType: LiftType,
            clipOriginRawMs: Long,
            timeMapping: RecordingTimeMapping,
            thresholds: ThresholdConfig,
            poseScaleNormPerCm: Double?,
            poseSizeReliable: Boolean,
            preferWaveSegmentation: Boolean
        ): PlateTrackedSetResult = PlateTrackedSetResult(
            reps = emptyList(),
            scalePxPerCm = 0.0,
            lockedRepFraction = 0.0,
            totalFramesTracked = 0,
            usable = false,
            rejectionReason = "stub"
        )
    }

    private fun testVideo(name: String): File =
        File(tempDir, name).also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }

    @Test
    fun `same debrief on Nov 30 and Dec 1 stores dated costs in report, ledger, and running total`() = runBlocking {
        val nov30Ms = pacificMs(2026, 11, 30, 21, 41, 12)
        val dec1Ms = pacificMs(2026, 12, 1, 0, 5, 0)
        val clock = FakeClock(nov30Ms)
        val fakeGemini = FakeGeminiClient(clock = clock)
        val pass = newPass(clock, fakeGemini)
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 0.5)
        )
        val settings = ModelAndAppSettings(
            debriefModelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            plateDetectionMode = PlateDetectionMode.OFFLINE_ONLY,
            retainUntrimmedRecordingHours = 24
        )

        val novBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = testVideo("nov30_dl.mp4"),
                preRecordedFrames = frames,
                runGeminiDebrief = true,
                appSettings = settings
            )
        )
        assertTrue(novBundle.usedGemini)
        val novReport = database.dao().getLatestReportForSet(novBundle.setId)!!
        val novUsage = UsageMetadata(
            promptTokenCount = novReport.promptTokenCount,
            candidatesTokenCount = novReport.candidatesTokenCount,
            thoughtsTokenCount = novReport.thoughtsTokenCount,
            cachedContentTokenCount = novReport.cachedTokenCount
        )
        val expectedNovCost = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, novUsage, nov30Ms)
        assertEquals(expectedNovCost, novReport.actualCostUsd, 1e-12)

        // Advance clock across the Dec 1 midnight Pacific boundary and run the identical review
        clock.setNowMs(dec1Ms)
        val decBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = testVideo("dec1_dl.mp4"),
                preRecordedFrames = frames,
                runGeminiDebrief = true,
                appSettings = settings
            )
        )
        assertTrue(decBundle.usedGemini)
        val decReport = database.dao().getLatestReportForSet(decBundle.setId)!!
        val expectedDecCost = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, novUsage, dec1Ms)

        // December cost is exactly double November's on identical tokens
        assertEquals(expectedNovCost * 2.0, expectedDecCost, 1e-12)
        assertEquals(expectedDecCost, decReport.actualCostUsd, 1e-12)
        assertEquals(novBundle.costEstimate.estimatedCostUsd * 2.0, decBundle.costEstimate.estimatedCostUsd, 1e-12)

        // Ledger and running total reflect both dated costs accurately
        val ledger = settingsRepository.usageLedgerFlow.first()
        assertEquals(2, ledger.size)
        assertEquals(expectedDecCost, ledger[0].costUsd, 1e-12)
        assertEquals(dec1Ms, ledger[0].timestampMs)
        assertEquals(expectedNovCost, ledger[1].costUsd, 1e-12)
        assertEquals(nov30Ms, ledger[1].timestampMs)

        val summary = settingsRepository.usageSummaryFlow.first()
        assertEquals(2, summary.requestCount)
        assertEquals(expectedNovCost + expectedDecCost, summary.totalEstimatedCostUsd, 1e-12)
    }

    @Test
    fun `re-review with Flash crosses Jan 1 price step and imported old video prices at request date`() = runBlocking {
        val nov15Ms = pacificMs(2026, 11, 15, 19, 0, 0)
        val dec31Ms = pacificMs(2026, 12, 31, 23, 50, 0)
        val jan1Ms = pacificMs(2027, 1, 1, 0, 10, 0)

        val clock = FakeClock(dec31Ms)
        val fakeGemini = FakeGeminiClient(clock = clock)
        val pass = newPass(clock, fakeGemini)
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 0.5)
        )
        val settings = ModelAndAppSettings(
            plateDetectionMode = PlateDetectionMode.OFFLINE_ONLY,
            retainUntrimmedRecordingHours = 24
        )
        settingsRepository.updateAppSettings { settings }

        // Import a recording whose filmed timestamp is Nov 15, while the API request runs on Dec 31
        val imported = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = testVideo("old_nov15_dl.mp4"),
                preRecordedFrames = frames,
                runGeminiDebrief = true,
                appSettings = settings,
                overrideCreatedAtMs = nov15Ms
            )
        )
        val savedSet = database.dao().getSetById(imported.setId)!!
        assertEquals("Set keeps its recording timestamp", nov15Ms, savedSet.createdAt)
        val importReport = database.dao().getLatestReportForSet(imported.setId)!!
        val importUsage = UsageMetadata(
            promptTokenCount = importReport.promptTokenCount,
            candidatesTokenCount = importReport.candidatesTokenCount,
            thoughtsTokenCount = importReport.thoughtsTokenCount,
            cachedContentTokenCount = importReport.cachedTokenCount
        )
        val expectedImportDecCost = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, importUsage, dec31Ms)
        assertEquals("API request is billed at Dec 31 Carbon rate, not Nov 15", expectedImportDecCost, importReport.actualCostUsd, 1e-12)
        assertEquals(dec31Ms, settingsRepository.usageLedgerFlow.first().first().timestampMs)

        // Re-analyze with Flash on Dec 31 vs Jan 1
        val flashDecReport = pass.reanalyzeExistingSet(imported.setId, mode = DebriefMode.FLASH)!!
        val expectedFlashDec = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID, importUsage, dec31Ms)
        assertEquals(expectedFlashDec, flashDecReport.actualCostUsd, 1e-12)

        clock.setNowMs(jan1Ms)
        val flashJanReport = pass.reanalyzeExistingSet(imported.setId, mode = DebriefMode.FLASH)!!
        val expectedFlashJan = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID, importUsage, jan1Ms)
        assertEquals(expectedFlashDec * 2.0, expectedFlashJan, 1e-12)
        assertEquals(expectedFlashJan, flashJanReport.actualCostUsd, 1e-12)

        val summary = settingsRepository.usageSummaryFlow.first()
        assertEquals(3, summary.requestCount)
        assertEquals(expectedImportDecCost + expectedFlashDec + expectedFlashJan, summary.totalEstimatedCostUsd, 1e-12)
    }

    @Test
    fun `Ask AI and cloud plate search use the dated price table`() = runBlocking {
        val dec12Ms = pacificMs(2026, 12, 12, 15, 0, 0)
        val clock = FakeClock(dec12Ms)
        val fakeGemini = FakeGeminiClient(clock = clock).apply {
            simulatedFollowUpLatencyMs = 0L
            simulatedPlateAnchor = PlateAnchorBox(
                timestampMs = 1_000L,
                left = 0.3,
                top = 0.3,
                right = 0.5,
                bottom = 0.6,
                isStandard45cm = true,
                estimatedDiameterCm = 45.0,
                diameterConfidence = "HIGH",
                label = "45 cm plate"
            )
            // Fail Hydrogen on plate locator so it falls back to Carbon, verifying dated Carbon rate ($4/$20)
            simulatedPlateFailureByModel = mapOf(
                ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID to "http_503",
                ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID to "http_503"
            )
            // Script Ask AI with cached tokens to verify Hydrogen's 0.075/1M cached rate
            scriptedFollowUpReplies += FollowUpTransportResult.Text(
                text = "Brace harder before pulling off the floor.",
                usage = UsageMetadata(
                    promptTokenCount = 10_000,
                    candidatesTokenCount = 100,
                    thoughtsTokenCount = 200,
                    cachedContentTokenCount = 4_000
                )
            )
        }

        val pass = newPass(clock, fakeGemini)
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 0.5)
        )
        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = testVideo("plate_and_ask.mp4"),
                preRecordedFrames = frames,
                runGeminiDebrief = true,
                appSettings = ModelAndAppSettings(
                    plateDetectionMode = PlateDetectionMode.GEMINI_FIRST,
                    retainUntrimmedRecordingHours = 24
                )
            )
        )

        // Cloud plate locator fell back to Carbon on Dec 12 ($4/$20)
        val ledgerAfterSet = settingsRepository.usageLedgerFlow.first()
        val plateEntry = ledgerAfterSet.firstOrNull { it.mode == "plate_locator" }
        assertNotNull("Expected cloud plate locator ledger entry", plateEntry)
        assertEquals(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, plateEntry!!.modelId)
        val expectedPlateCost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            usage = UsageMetadata(
                promptTokenCount = plateEntry.promptTokens,
                candidatesTokenCount = plateEntry.candidatesTokens,
                thoughtsTokenCount = plateEntry.thoughtsTokens,
                cachedContentTokenCount = plateEntry.cachedTokens
            ),
            atEpochMs = dec12Ms
        )
        assertEquals(expectedPlateCost, plateEntry.costUsd, 1e-12)

        // Ask AI uses Hydrogen with published 0.075 cached rate
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = FormCoachController(
                context = context,
                database = database,
                settingsRepository = settingsRepository,
                geminiClient = fakeGemini,
                networkStatusProvider = FakeNetworkStatusProvider(),
                cueAudioPlayer = FakeCueAudioPlayer(),
                preferLiveCameraByDefault = false,
                clock = clock,
                scope = controllerScope
            )
            controller.loadSetReview(bundle.setId, bundle)
            val followUpResp = controller.askFollowUpSuspend(
                issueKey = "summary",
                card = FollowUpCard(
                    title = "Summary",
                    whatWasSeen = "Two deadlift reps.",
                    whyItMatters = "Overall review.",
                    cue = "Push the floor away.",
                    drill = "",
                    reps = listOf(1, 2),
                    measuredOnDevice = true
                ),
                question = "How was my bracing?",
                askedByVoice = false,
                lookAtVideo = false
            )
            assertNotNull("Expected Ask AI response", followUpResp?.answer)
            val storedQuestion = database.dao().getIssueQuestionsForSet(bundle.setId).single()
            // (6,000 * 1.50 + 4,000 * 0.075 + 300 * 7.50) / 1M = (9,000 + 300 + 2,250) / 1M = 0.01155
            assertEquals(0.01155, storedQuestion.costUsd, 1e-12)
            val askEntry = settingsRepository.usageLedgerFlow.first().first { it.mode == FormCoachController.ASK_AI_LEDGER_MODE }
            assertEquals(0.01155, askEntry.costUsd, 1e-12)

            // Ask AI on Nov 30 with Carbon uses Nov 30 rate ($2/$10), proving clock time is passed (not wall clock)
            val nov30Ms = pacificMs(2026, 11, 30, 21, 0, 0)
            clock.setNowMs(nov30Ms)
            settingsRepository.updateAppSettings { it.copy(askAiModelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID) }
            fakeGemini.scriptedFollowUpReplies += FollowUpTransportResult.Text(
                text = "Keep lats tight.",
                usage = UsageMetadata(promptTokenCount = 10_000, candidatesTokenCount = 100, thoughtsTokenCount = 0)
            )
            val novResp = controller.askFollowUpSuspend(
                issueKey = "positives",
                card = FollowUpCard(
                    title = "What you did well",
                    whatWasSeen = "Clean bar path.",
                    whyItMatters = "Efficient pull.",
                    cue = "Keep doing that.",
                    drill = "",
                    reps = listOf(1, 2),
                    measuredOnDevice = true
                ),
                question = "Was lockout clean?",
                askedByVoice = false,
                lookAtVideo = false
            )
            assertNotNull(novResp?.answer)
            val novQuestion = database.dao().getIssueQuestionsForSet(bundle.setId)
                .first { it.issueKey.equals("positives", ignoreCase = true) }
            // Nov 30 Carbon: (10,000 * 2.00 + 100 * 10.00) / 1M = 0.021
            assertEquals(0.021, novQuestion.costUsd, 1e-12)

            // Cloud plate search on Nov 30 with Carbon fallback also uses Nov 30 rate ($2/$10), not wall clock
            val novPass = newPass(clock, fakeGemini)
            novPass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.CONVENTIONAL,
                    rawVideoFile = testVideo("plate_nov30.mp4"),
                    preRecordedFrames = frames,
                    runGeminiDebrief = true,
                    appSettings = ModelAndAppSettings(
                        plateDetectionMode = PlateDetectionMode.GEMINI_FIRST,
                        retainUntrimmedRecordingHours = 24
                    )
                )
            )
            val novPlateEntry = settingsRepository.usageLedgerFlow.first().first {
                it.mode == "plate_locator" && it.timestampMs == nov30Ms
            }
            val expectedNovPlateCost = GeminiPrices.calculateCostUsd(
                modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
                usage = UsageMetadata(
                    promptTokenCount = novPlateEntry.promptTokens,
                    candidatesTokenCount = novPlateEntry.candidatesTokens,
                    thoughtsTokenCount = novPlateEntry.thoughtsTokens,
                    cachedContentTokenCount = novPlateEntry.cachedTokens
                ),
                atEpochMs = nov30Ms
            )
            assertEquals(expectedNovPlateCost, novPlateEntry.costUsd, 1e-12)
            assertEquals(expectedPlateCost / 2.0, novPlateEntry.costUsd, 1e-12)
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun `one-time December correction doubles December reviews, keeps November and Dec-5 copy untouched, and is idempotent`() = runBlocking {
        val dao = database.dao()
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = 1_796_000_000_000L, endedAt = 1_796_000_000_000L))

        fun insertSet(id: Long, createdAt: Long) = runBlocking {
            dao.insertSet(
                SetEntity(
                    id = id,
                    sessionId = sessionId,
                    lift = LiftType.BACK_SQUAT.name,
                    variant = LiftVariant.HIGH_BAR.name,
                    load = 185.0,
                    units = "lb",
                    targetReps = 4,
                    cueMode = "MODE_A",
                    cameraFacing = "REAR",
                    nearSide = "RIGHT",
                    framingStatus = "GREEN",
                    scalePxPerCm = 5.0,
                    videoUri = null,
                    landmarkFileUri = null,
                    videoDurationMs = 20_000L,
                    trimmedStartMs = 0L,
                    trimmedEndMs = 20_000L,
                    recordingFps = 30,
                    poseFpsStatsJson = "{}",
                    status = "analyzed",
                    createdAt = createdAt
                )
            )
        }

        fun insertReport(
            setId: Long,
            model: String,
            mode: String,
            promptTokens: Int,
            candidatesTokens: Int,
            thoughtsTokens: Int,
            cachedTokens: Int,
            costUsd: Double,
            createdAt: Long
        ): Long = runBlocking {
            dao.insertCoachReport(
                CoachReportEntity(
                    setId = setId,
                    model = model,
                    mode = mode,
                    requestTokenEstimate = promptTokens,
                    promptTokenCount = promptTokens,
                    candidatesTokenCount = candidatesTokens,
                    thoughtsTokenCount = thoughtsTokens,
                    cachedTokenCount = cachedTokens,
                    actualCostUsd = costUsd,
                    latencyMs = 10_000L,
                    timeToSummaryMs = 5_000L,
                    rawJson = "{}",
                    summary = "Summary",
                    issuesJson = "[]",
                    positivesJson = "[]",
                    nextSetFocus = "Stay tight",
                    safetyFlag = false,
                    disagreementNotes = null,
                    cameraFeedback = null,
                    createdAt = createdAt
                )
            )
        }

        // Exact timestamps and token counts shaped like the owner's Pixel 9 database
        val nov30Set98Ts = pacificMs(2026, 11, 30, 21, 36, 44)
        val nov30Set100Ts = pacificMs(2026, 11, 30, 21, 41, 12)
        val dec5CopyOfSet98Ts = pacificMs(2026, 12, 5, 20, 30, 26)
        val dec5Set101Ts = pacificMs(2026, 12, 5, 20, 31, 21)
        val dec6CopyOfSet101Ts = pacificMs(2026, 12, 6, 10, 0, 0)
        val dec5Set102Ts = pacificMs(2026, 12, 5, 20, 38, 33)
        val dec7Set105Ts = pacificMs(2026, 12, 7, 18, 1, 11)

        insertSet(98L, nov30Set98Ts)
        insertSet(100L, nov30Set100Ts)
        insertSet(101L, dec5Set101Ts)
        insertSet(102L, dec5Set102Ts)
        insertSet(105L, dec7Set105Ts)

        // Pre-ledger historical spend (e.g. older entries evicted past the 200-entry ledger cap)
        val preLedgerSpendUsd = 5.00
        settingsRepository.recordGeminiUsage(1_000_000, 100_000, 0, preLedgerSpendUsd)

        // 1. Nov 30 set 98: original row + reconciled copy written on Dec 5 (like real phone row 242)
        val nov98OldCost = 0.165522
        val nov98OrigId = insertReport(98L, "gemini-4-carbon", "deep", 68_946, 1_349, 1_414, 0, nov98OldCost, nov30Set98Ts)
        val nov98Dec5CopyId = insertReport(98L, "gemini-4-carbon", "deep", 68_946, 1_349, 1_414, 0, nov98OldCost, dec5CopyOfSet98Ts)
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(98L, sessionId, nov30Set98Ts, "gemini-4-carbon", "deep", 68_946, 68_946, 1_349, 1_414, 0, nov98OldCost, 5_000L, 10_000L)
        )

        // 2. Nov 30 set 100
        val nov100OldCost = 0.097746
        val nov100Id = insertReport(100L, "gemini-4-carbon", "deep", 45_783, 618, 0, 0, nov100OldCost, nov30Set100Ts)
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(100L, sessionId, nov30Set100Ts, "gemini-4-carbon", "deep", 45_783, 45_783, 618, 0, 0, nov100OldCost, 5_000L, 10_000L)
        )

        // 3. Dec 5 set 101 (old November rate stored) + a later Dec 6 reconciled copy
        //    AND an earlier Nov 30 row on the same set with identical token counts (must stay at Nov rate!)
        val dec101OldCost = 0.136628
        val nov101SameTokensId = insertReport(101L, "gemini-4-carbon", "deep", 63_419, 979, 0, 0, dec101OldCost, nov30Set100Ts)
        val dec101OrigId = insertReport(101L, "gemini-4-carbon", "deep", 63_419, 979, 0, 0, dec101OldCost, dec5Set101Ts)
        val dec101CopyId = insertReport(101L, "gemini-4-carbon", "deep", 63_419, 979, 0, 0, dec101OldCost, dec6CopyOfSet101Ts)
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(101L, sessionId, dec5Set101Ts, "gemini-4-carbon", "deep", 63_419, 63_419, 979, 0, 0, dec101OldCost, 5_000L, 10_000L)
        )

        // 4. Dec 5 set 102: cached Carbon review + Hydrogen plate locator
        val dec102OldCost = 0.0210573
        val dec102Id = insertReport(102L, "gemini-4-carbon", "deep", 66_142, 1_055, 0, 64_093, dec102OldCost, dec5Set102Ts)
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(102L, sessionId, dec5Set102Ts, "gemini-4-carbon", "deep", 66_142, 66_142, 1_055, 0, 64_093, dec102OldCost, 5_000L, 10_000L)
        )
        val dec102LocatorCost = 0.0065985
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(102L, sessionId, dec5Set102Ts, "gemini-4-hydrogen", "plate_locator", 1_934, 1_934, 94, 399, 0, dec102LocatorCost, 2_000L, 2_000L)
        )

        // 5. Dec 7 set 105 (old November rate stored) + a rules_only report
        val dec105OldCost = 0.156934
        val dec105Id = insertReport(105L, "gemini-4-carbon", "deep", 72_872, 1_119, 0, 0, dec105OldCost, dec7Set105Ts)
        val rulesOnlyId = insertReport(105L, "rules-only", "rules_only", 0, 0, 0, 0, 0.0, dec7Set105Ts + 1_000L)
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(105L, sessionId, dec7Set105Ts, "gemini-4-carbon", "deep", 72_872, 72_872, 1_119, 0, 0, dec105OldCost, 5_000L, 10_000L)
        )

        val totalBefore = settingsRepository.usageSummaryFlow.first().totalEstimatedCostUsd
        val expectedDelta = dec101OldCost + dec102OldCost + dec105OldCost

        val firstRun = settingsRepository.repriceDecember2026UsageIfNeeded(dao)
        assertFalse(firstRun.alreadyCompleted)
        assertEquals(3, firstRun.updatedLedgerEntries)
        assertEquals(4, firstRun.updatedReportRows) // 3 originals + 1 Dec 6 reconciled copy of set 101
        assertEquals(expectedDelta, firstRun.deltaUsd, 1e-9)

        // Verify ledger entries
        val ledgerByKey = settingsRepository.usageLedgerFlow.first().associateBy { "${it.setId}:${it.mode}" }
        assertEquals(nov98OldCost, ledgerByKey["98:deep"]!!.costUsd, 1e-9)
        assertEquals(nov100OldCost, ledgerByKey["100:deep"]!!.costUsd, 1e-9)
        assertEquals(dec101OldCost * 2.0, ledgerByKey["101:deep"]!!.costUsd, 1e-9)
        assertEquals(dec102OldCost * 2.0, ledgerByKey["102:deep"]!!.costUsd, 1e-9)
        assertEquals(dec102LocatorCost, ledgerByKey["102:plate_locator"]!!.costUsd, 1e-9)
        assertEquals(dec105OldCost * 2.0, ledgerByKey["105:deep"]!!.costUsd, 1e-9)

        // Verify Room coach_reports rows
        val reportsById = dao.observeAllCoachReports().first().associateBy { it.id }
        assertEquals("Nov 30 set 98 original stays at Nov rate", nov98OldCost, reportsById[nov98OrigId]!!.actualCostUsd, 1e-9)
        assertEquals("Nov 30 set 98 copy with Dec 5 timestamp stays at Nov rate", nov98OldCost, reportsById[nov98Dec5CopyId]!!.actualCostUsd, 1e-9)
        assertEquals("Nov 30 set 100 stays at Nov rate", nov100OldCost, reportsById[nov100Id]!!.actualCostUsd, 1e-9)
        assertEquals("Earlier Nov 30 row on set 101 with same tokens stays at Nov rate", dec101OldCost, reportsById[nov101SameTokensId]!!.actualCostUsd, 1e-9)
        assertEquals("Dec 5 set 101 doubles", dec101OldCost * 2.0, reportsById[dec101OrigId]!!.actualCostUsd, 1e-9)
        assertEquals("Dec 6 reconciled copy of set 101 doubles", dec101OldCost * 2.0, reportsById[dec101CopyId]!!.actualCostUsd, 1e-9)
        assertEquals("Dec 5 cached set 102 doubles", dec102OldCost * 2.0, reportsById[dec102Id]!!.actualCostUsd, 1e-9)
        assertEquals("Dec 7 set 105 doubles", dec105OldCost * 2.0, reportsById[dec105Id]!!.actualCostUsd, 1e-9)
        assertEquals("rules_only row stays 0.0", 0.0, reportsById[rulesOnlyId]!!.actualCostUsd, 1e-12)

        // Running total shifted by exact delta, preserving the pre-ledger $5.00 balance
        val totalAfter = settingsRepository.usageSummaryFlow.first().totalEstimatedCostUsd
        assertEquals(totalBefore + expectedDelta, totalAfter, 1e-9)

        // Second run is a strict no-op
        val secondRun = settingsRepository.repriceDecember2026UsageIfNeeded(dao)
        assertTrue(secondRun.alreadyCompleted)
        assertEquals(0, secondRun.updatedLedgerEntries)
        assertEquals(0, secondRun.updatedReportRows)
        assertEquals(0.0, secondRun.deltaUsd, 1e-12)
        assertEquals(totalAfter, settingsRepository.usageSummaryFlow.first().totalEstimatedCostUsd, 1e-12)
    }

    @Test
    fun `FormCoachController runs the December cost correction automatically on startup`() = runBlocking {
        val dao = database.dao()
        val dec7Ts = pacificMs(2026, 12, 7, 18, 1, 11)
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = dec7Ts, endedAt = dec7Ts))
        val setId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = LiftType.BACK_SQUAT.name,
                variant = LiftVariant.HIGH_BAR.name,
                load = 185.0,
                units = "lb",
                targetReps = 4,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "RIGHT",
                framingStatus = "GREEN",
                scalePxPerCm = 5.0,
                videoUri = null,
                landmarkFileUri = null,
                videoDurationMs = 20_000L,
                trimmedStartMs = 0L,
                trimmedEndMs = 20_000L,
                recordingFps = 30,
                poseFpsStatsJson = "{}",
                status = "analyzed",
                createdAt = dec7Ts
            )
        )
        val oldCost = 0.156934
        val reportId = dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = "gemini-4-carbon",
                mode = "deep",
                requestTokenEstimate = 72_872,
                promptTokenCount = 72_872,
                candidatesTokenCount = 1_119,
                thoughtsTokenCount = 0,
                cachedTokenCount = 0,
                actualCostUsd = oldCost,
                latencyMs = 10_000L,
                timeToSummaryMs = 5_000L,
                rawJson = "{}",
                summary = "Summary",
                issuesJson = "[]",
                positivesJson = "[]",
                nextSetFocus = "Stay tight",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = dec7Ts
            )
        )
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(setId, sessionId, dec7Ts, "gemini-4-carbon", "deep", 72_872, 72_872, 1_119, 0, 0, oldCost, 5_000L, 10_000L)
        )

        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = FormCoachController(
                context = context,
                database = database,
                settingsRepository = settingsRepository,
                geminiClient = FakeGeminiClient(),
                cueAudioPlayer = FakeCueAudioPlayer(),
                preferLiveCameraByDefault = false,
                clock = FakeClock(pacificMs(2026, 12, 12, 18, 0, 0)),
                scope = controllerScope
            )
            val deadline = System.currentTimeMillis() + 5_000L
            while (controller.usageSummaryState.value.totalEstimatedCostUsd < 0.30 && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            assertEquals(oldCost * 2.0, controller.usageSummaryState.value.totalEstimatedCostUsd, 1e-9)
            assertEquals(oldCost * 2.0, dao.observeAllCoachReports().first().single { it.id == reportId }.actualCostUsd, 1e-9)
        } finally {
            controllerScope.cancel()
        }
    }
}
