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
 * PRD GEM-8 & Appendix E (M_PRICE2): end-to-end tests through the real pipeline, Room DB,
 * DataStore ledger, Ask AI, and cloud plate search using latest active model rates (no date brackets).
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
    fun `Carbon, Helium, and Flash debriefs store exact latest active costs in report, ledger, and running total`() = runBlocking {
        val nowMs = pacificMs(2026, 12, 24, 17, 0, 0)
        val clock = FakeClock(nowMs)
        val fakeGemini = FakeGeminiClient(clock = clock)
        val pass = newPass(clock, fakeGemini)
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 0.5)
        )
        val carbonSettings = ModelAndAppSettings(
            debriefModelId = "gemini-4-carbon",
            debriefModelUserSelected = true,
            plateDetectionMode = PlateDetectionMode.OFFLINE_ONLY,
            retainUntrimmedRecordingHours = 24
        )
        settingsRepository.updateAppSettings { carbonSettings }

        // 1. Carbon debrief ($4/$20)
        val carbonBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = testVideo("carbon_dl.mp4"),
                preRecordedFrames = frames,
                runGeminiDebrief = true,
                appSettings = carbonSettings
            )
        )
        assertTrue(carbonBundle.usedGemini)
        val carbonReport = database.dao().getLatestReportForSet(carbonBundle.setId)!!
        val usage = UsageMetadata(
            promptTokenCount = carbonReport.promptTokenCount,
            candidatesTokenCount = carbonReport.candidatesTokenCount,
            thoughtsTokenCount = carbonReport.thoughtsTokenCount,
            cachedContentTokenCount = carbonReport.cachedTokenCount
        )
        val expectedCarbonCost = GeminiPrices.calculateCostUsd("gemini-4-carbon", usage)
        assertEquals(expectedCarbonCost, carbonReport.actualCostUsd, 1e-12)

        // 2. Default Helium debrief ($1.50/$7.50 = 37.5% of Carbon on identical tokens)
        assertEquals("gemini-helium", ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID)
        val heliumSettings = carbonSettings.copy(
            debriefModelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            debriefModelUserSelected = false
        )
        val heliumBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = testVideo("helium_dl.mp4"),
                preRecordedFrames = frames,
                runGeminiDebrief = true,
                appSettings = heliumSettings
            )
        )
        val heliumReport = database.dao().getLatestReportForSet(heliumBundle.setId)!!
        val expectedHeliumCost = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, usage)
        assertEquals(expectedCarbonCost * 0.375, expectedHeliumCost, 1e-12)
        assertEquals(expectedHeliumCost, heliumReport.actualCostUsd, 1e-12)

        // 3. Flash re-analysis ($1.50/$7.50)
        val flashReport = pass.reanalyzeExistingSet(carbonBundle.setId, mode = DebriefMode.FLASH)!!
        val expectedFlashCost = GeminiPrices.calculateCostUsd(ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID, usage)
        assertEquals(expectedFlashCost, flashReport.actualCostUsd, 1e-12)

        val summary = settingsRepository.usageSummaryFlow.first()
        assertEquals(3, summary.requestCount)
        assertEquals(expectedCarbonCost + expectedHeliumCost + expectedFlashCost, summary.totalEstimatedCostUsd, 1e-12)
    }

    @Test
    fun `Ask AI and cloud plate search use latest active model rates`() = runBlocking {
        val nowMs = pacificMs(2026, 12, 24, 17, 15, 0)
        val clock = FakeClock(nowMs)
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
            simulatedPlateFailureByModel = mapOf(
                ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID to "http_503",
                ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID to "http_503"
            )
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
            )
        )
        assertEquals(expectedPlateCost, plateEntry.costUsd, 1e-12)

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
            // Hydrogen: (6,000 * 1.50 + 4,000 * 0.075 + 300 * 7.50) / 1M = 0.01155
            assertEquals(0.01155, storedQuestion.costUsd, 1e-12)
            val askEntry = settingsRepository.usageLedgerFlow.first().first { it.mode == FormCoachController.ASK_AI_LEDGER_MODE }
            assertEquals(0.01155, askEntry.costUsd, 1e-12)
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun `already stored historical report and ledger costs stay untouched on startup`() = runBlocking {
        val dao = database.dao()
        val nov30Ts = pacificMs(2026, 11, 30, 21, 36, 44)
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = nov30Ts, endedAt = nov30Ts))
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
                createdAt = nov30Ts
            )
        )
        val historicalCost = 0.097746
        val reportId = dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = "gemini-4-carbon",
                mode = "deep",
                requestTokenEstimate = 45_783,
                promptTokenCount = 45_783,
                candidatesTokenCount = 618,
                thoughtsTokenCount = 0,
                cachedTokenCount = 0,
                actualCostUsd = historicalCost,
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
                createdAt = nov30Ts
            )
        )
        settingsRepository.recordDetailedGeminiUsage(
            UsageLedgerEntry(setId, sessionId, nov30Ts, "gemini-4-carbon", "deep", 45_783, 45_783, 618, 0, 0, historicalCost, 5_000L, 10_000L)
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
                clock = FakeClock(pacificMs(2026, 12, 24, 18, 0, 0)),
                scope = controllerScope
            )
            repeat(5) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            assertEquals(historicalCost, controller.usageSummaryState.value.totalEstimatedCostUsd, 1e-12)
            assertEquals(historicalCost, dao.observeAllCoachReports().first().single { it.id == reportId }.actualCostUsd, 1e-12)
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun `M_HELIUM1 implicit legacy Carbon default upgrades to gemini-helium while explicit user choice is preserved`() = runBlocking {
        // 1. Older install saved implicit "gemini-4-carbon" with debriefModelUserSelected=false -> upgrades to gemini-helium
        settingsRepository.updateAppSettings {
            ModelAndAppSettings(debriefModelId = ModelAndAppSettings.LEGACY_CARBON_MODEL_ID, debriefModelUserSelected = false)
        }
        val upgraded = settingsRepository.getAppSettings()
        assertEquals(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, upgraded.debriefModelId)
        assertEquals("gemini-helium", upgraded.debriefModelId)

        // 2. Lifter explicitly chooses "gemini-4-carbon" in Settings -> preserved across reads
        settingsRepository.updateAppSettings {
            it.copy(debriefModelId = ModelAndAppSettings.LEGACY_CARBON_MODEL_ID, debriefModelUserSelected = true)
        }
        val explicitCarbon = settingsRepository.getAppSettings()
        assertEquals("gemini-4-carbon", explicitCarbon.debriefModelId)

        // 3. Retired "gemini-4-argon" still migrates to the current default
        settingsRepository.updateAppSettings {
            it.copy(debriefModelId = ModelAndAppSettings.LEGACY_ARGON_MODEL_ID, debriefModelUserSelected = true)
        }
        assertEquals("gemini-helium", settingsRepository.getAppSettings().debriefModelId)
    }
}
