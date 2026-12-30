package com.example.formcoach

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.audio.FakeVoiceCommandSource
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CameraAngleAssessment
import com.example.formcoach.core.gemini.CameraCheckContract
import com.example.formcoach.core.gemini.CameraCheckRequest
import com.example.formcoach.core.gemini.CameraCheckResponse
import com.example.formcoach.core.gemini.CameraCheckResult
import com.example.formcoach.core.gemini.CameraFramingIssue
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.voice.VoiceCommand
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.data.settings.UsageLedgerEntry
import com.example.formcoach.data.settings.UsageSummary
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.NetworkStatusSnapshot
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.gemini.RecordingGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.FramingAndActiveSetScreen
import com.example.formcoach.ui.SetSetupUiState
import com.example.formcoach.ui.UsageScreen
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_TRK3 (TRK-1..3, TRK-5, GEM-8, GEM-19, CUE-7, ADR 24): end-to-end verification of the on-demand
 * pre-set Gemini camera-check fallback when on-device pose detection returns NO_LIFTER.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class CameraCheckFallbackRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var fakeGemini: FakeGeminiClient
    private lateinit var fakeCuePlayer: FakeCueAudioPlayer
    private lateinit var fakeVoice: FakeVoiceCommandSource
    private lateinit var fakeNetwork: FakeNetworkStatusProvider
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File
    private val clock = FakeClock(1_798_609_595_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "cam_check_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "cam_check_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        fakeGemini = FakeGeminiClient(clock = clock)
        fakeCuePlayer = FakeCueAudioPlayer()
        fakeVoice = FakeVoiceCommandSource()
        fakeNetwork = FakeNetworkStatusProvider(NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = false))
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = fakeGemini,
            networkStatusProvider = fakeNetwork,
            cueAudioPlayer = fakeCuePlayer,
            voiceCommandSource = fakeVoice,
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
        assertTrue("controller jobs ended", controllerEnded)
        assertTrue("settings store jobs ended", settingsEnded)
    }

    private fun cancelAndAwait(scope: CoroutineScope): Boolean {
        val job = scope.coroutineContext[Job] ?: return true
        job.cancel()
        val deadline = System.currentTimeMillis() + 15_000L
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
            if (!condition()) Thread.sleep(15L)
        }
        assertTrue("Timed out waiting for: $what", condition())
    }

    private fun emptyPoseFrames(count: Int = 20): List<PoseFrame> = List(count) { i ->
        PoseFrame(
            frameIndex = i,
            timestampMs = i * 50L,
            imageLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.0, 0.0, 0.0) },
            worldLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.0) },
            frameWidthPx = 960,
            frameHeightPx = 1280,
            numPosesDetected = 0
        )
    }

    private fun testBitmap(w: Int = 960, h: Int = 1280): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    @Test
    fun `on-device GOOD skips Gemini fallback and stays instant`() {
        val goodFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, setupHoldSec = 2.0)
        ).take(40)
        composeRule.setContent {
            FramingAndActiveSetScreen(
                setupState = SetSetupUiState(liftType = LiftType.BACK_SQUAT, liftVariant = LiftVariant.HIGH_BAR),
                appSettings = ModelAndAppSettings(voiceCommandsEnabled = true),
                thresholds = ThresholdConfig.DEFAULTS,
                cueAudioPlayer = fakeCuePlayer,
                voiceCommandSource = fakeVoice,
                onFinishAndAnalyzeSet = { _, _ -> },
                onCancel = {},
                canRunCloudCameraCheck = { _, s, t -> controller.canRunCloudCameraCheck(TrackingCheckVerdict.NO_LIFTER, s, t) },
                onRunCloudCameraCheck = { lift, s, t, cap -> controller.runCloudCameraCheck(lift, cap, s, t) },
                capturePreviewBitmapOverride = { testBitmap() },
                previewFramesOverride = goodFrames
            )
        }
        composeRule.waitForIdle()
        fakeCuePlayer.playedCues.clear()
        assertEquals(VoiceCommand.CHECK_CAMERA, fakeVoice.simulateSpokenTranscript("Coach, check camera"))
        await("on-device verdict") { fakeCuePlayer.playedCues.isNotEmpty() }
        assertEquals(0, fakeGemini.cameraCheckCallCount)
        assertFalse(fakeCuePlayer.playedCues.any { it.text == TrackingCheck.CHECKING_MESSAGE })
    }

    @Test
    fun `NO_LIFTER bench on WIFI_ONLY with cellular calls Helium, scales JPEG, speaks result, and logs usage`() {
        fakeGemini.simulatedCameraCheckResult = CameraCheckResult(
            lifterVisible = true,
            angleAssessment = CameraAngleAssessment.GOOD,
            framingIssue = CameraFramingIssue.HEAD_HIDDEN,
            postSetReviewUsable = true,
            plateVisible = true,
            spokenAdjustment = "Move the phone closer and slightly higher."
        )
        val settings = ModelAndAppSettings(voiceCommandsEnabled = true, uploadPolicy = UploadPolicy.WIFI_ONLY)
        composeRule.setContent {
            FramingAndActiveSetScreen(
                setupState = SetSetupUiState(liftType = LiftType.BENCH_PRESS, liftVariant = LiftVariant.FLAT_BENCH),
                appSettings = settings,
                thresholds = ThresholdConfig.DEFAULTS,
                cueAudioPlayer = fakeCuePlayer,
                voiceCommandSource = fakeVoice,
                onFinishAndAnalyzeSet = { _, _ -> },
                onCancel = {},
                canRunCloudCameraCheck = { _, s, t ->
                    controller.canRunCloudCameraCheck(
                        TrackingCheckVerdict.NO_LIFTER,
                        s,
                        t,
                        NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = false)
                    )
                },
                onRunCloudCameraCheck = { lift, s, t, cap ->
                    controller.runCloudCameraCheck(
                        lift,
                        cap,
                        s,
                        t,
                        NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = false)
                    )
                },
                capturePreviewBitmapOverride = { testBitmap(1200, 1600) },
                previewFramesOverride = emptyPoseFrames()
            )
        }
        composeRule.waitForIdle()
        fakeCuePlayer.playedCues.clear()
        assertEquals(VoiceCommand.CHECK_CAMERA, fakeVoice.simulateSpokenTranscript("Coach, check camera"))

        val expected = "${CameraCheckContract.USABLE_PREFIX} Move the phone closer and slightly higher."
        await("cloud camera check result spoken") {
            fakeCuePlayer.playedCues.any { it.text == expected }
        }
        assertEquals(listOf(TrackingCheck.CHECKING_MESSAGE, expected), fakeCuePlayer.playedCues.map { it.text })
        assertEquals(1, fakeGemini.cameraCheckCallCount)
        val req = fakeGemini.recordedCameraCheckRequests.single()
        assertEquals("gemini-helium", req.modelId)
        assertEquals(LiftType.BENCH_PRESS, req.liftType)
        assertTrue(req.jpegBytes.isNotEmpty())
        val decoded = BitmapFactory.decodeByteArray(req.jpegBytes, 0, req.jpegBytes.size)
        if (decoded != null) {
            assertTrue("long edge <= 768, was ${decoded.width}x${decoded.height}", maxOf(decoded.width, decoded.height) <= 768)
        }

        val ledger = runBlocking { settingsRepository.usageLedgerFlow.first { it.isNotEmpty() } }
        val entry = ledger.first()
        assertEquals(0L, entry.setId)
        assertEquals(0L, entry.sessionId)
        assertEquals("gemini-helium", entry.modelId)
        assertEquals(CameraCheckContract.LEDGER_MODE, entry.mode)
        assertEquals(CameraCheckContract.LEDGER_MODE, entry.trigger)
        assertTrue(entry.costUsd > 0.0)
    }

    @Test
    fun `primary Helium failure falls back to Hydrogen and confirmed empty frame returns NO_LIFTER_MESSAGE`() = runBlocking {
        fakeGemini.simulatedCameraCheckFailureByModel = mapOf("gemini-helium" to "http_503")
        fakeGemini.simulatedCameraCheckResult = CameraCheckResult(
            lifterVisible = false,
            angleAssessment = CameraAngleAssessment.UNKNOWN,
            framingIssue = CameraFramingIssue.NONE,
            postSetReviewUsable = false,
            plateVisible = false
        )
        val msg = controller.runCloudCameraCheck(
            liftType = LiftType.BENCH_PRESS,
            captureBitmap = { testBitmap() },
            network = NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = true)
        )
        assertEquals(TrackingCheck.NO_LIFTER_MESSAGE, msg)
        assertEquals(
            listOf("gemini-helium", "gemini-4-hydrogen"),
            fakeGemini.recordedCameraCheckRequests.map { it.modelId }
        )
    }

    @Test
    fun `offline, NEVER, disabled, null snapshot, error, timeout, and missing RealGeminiClient key fall back cleanly`() =
        runBlocking {
            val online = NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = true)
            val offline = NetworkStatusSnapshot(hasInternet = false, isUnmeteredWifi = false)

            // Offline
            assertEquals(
                TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE,
                controller.runCloudCameraCheck(LiftType.BENCH_PRESS, { testBitmap() }, network = offline)
            )
            // UploadPolicy.NEVER
            assertEquals(
                TrackingCheck.GENERIC_OFFLINE_NO_LIFTER_MESSAGE,
                controller.runCloudCameraCheck(
                    LiftType.BACK_SQUAT,
                    { testBitmap() },
                    settings = ModelAndAppSettings(uploadPolicy = UploadPolicy.NEVER),
                    network = online
                )
            )
            // Disabled toggle
            assertEquals(
                TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE,
                controller.runCloudCameraCheck(
                    LiftType.BENCH_PRESS,
                    { testBitmap() },
                    thresholds = ThresholdConfig.DEFAULTS.withOverride("frmCloudCameraCheckEnabled", 0.0),
                    network = online
                )
            )
            // Null snapshot
            assertEquals(
                TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE,
                controller.runCloudCameraCheck(LiftType.BENCH_PRESS, { null }, network = online)
            )
            assertEquals(0, fakeGemini.cameraCheckCallCount)

            // Error on all models
            fakeGemini.simulatedCameraCheckFailureReason = "http_500"
            assertEquals(
                TrackingCheck.BENCH_OFFLINE_NO_LIFTER_MESSAGE,
                controller.runCloudCameraCheck(LiftType.BENCH_PRESS, { testBitmap() }, network = online)
            )
            assertEquals(2, fakeGemini.cameraCheckCallCount)

            // Timeout
            fakeGemini.simulatedCameraCheckFailureReason = null
            fakeGemini.simulatedCameraCheckLatencyMs = 3_000L
            assertEquals(
                TrackingCheck.GENERIC_OFFLINE_NO_LIFTER_MESSAGE,
                controller.runCloudCameraCheck(
                    LiftType.DEADLIFT,
                    { testBitmap() },
                    thresholds = ThresholdConfig.DEFAULTS.withOverride("frmCameraCheckTimeoutSec", 1.0),
                    network = online
                )
            )

            // Missing API key with RealGeminiClient
            val realClient = RealGeminiClient(apiKeyProvider = { "" }, clock = clock)
            val resp = realClient.checkCameraFraming(
                CameraCheckRequest(LiftType.BENCH_PRESS, "gemini-helium", byteArrayOf(1, 2, 3))
            )
            assertEquals("no_api_key", resp.failureReason)
            assertFalse(resp.usedGemini)
            controller.geminiClient = realClient
            assertFalse(controller.canRunCloudCameraCheck(TrackingCheckVerdict.NO_LIFTER, network = online))

            // RecordingGeminiClient delegates checkCameraFraming
            val inner = FakeGeminiClient(clock = clock).apply {
                simulatedCameraCheckResult = CameraCheckResult(
                    true, CameraAngleAssessment.GOOD, CameraFramingIssue.NONE, true, true
                )
            }
            val recording = RecordingGeminiClient(inner, tempDir)
            val recResp = recording.checkCameraFraming(
                CameraCheckRequest(LiftType.BENCH_PRESS, "gemini-helium", byteArrayOf(9, 8))
            )
            assertNotNull(recResp.result)
            assertEquals(1, inner.cameraCheckCallCount)
        }

    @Test
    fun `starting recording cancels in-flight camera check and never speaks stale reply`() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fakeGemini.onCameraCheckHook = { req ->
            started.complete(Unit)
            release.await()
            CameraCheckResponse(
                result = CameraCheckResult(
                    lifterVisible = true,
                    angleAssessment = CameraAngleAssessment.GOOD,
                    framingIssue = CameraFramingIssue.NONE,
                    postSetReviewUsable = true,
                    plateVisible = true,
                    spokenAdjustment = "STALE_RESULT_SHOULD_NOT_SPEAK"
                ),
                usedGemini = true,
                modelUsed = req.modelId,
                usageMetadata = UsageMetadata(500, 40)
            )
        }
        composeRule.setContent {
            FramingAndActiveSetScreen(
                setupState = SetSetupUiState(
                    liftType = LiftType.BENCH_PRESS,
                    liftVariant = LiftVariant.FLAT_BENCH,
                    startCountdownSec = 0
                ),
                appSettings = ModelAndAppSettings(voiceCommandsEnabled = true),
                thresholds = ThresholdConfig.DEFAULTS,
                cueAudioPlayer = fakeCuePlayer,
                voiceCommandSource = fakeVoice,
                onFinishAndAnalyzeSet = { _, _ -> },
                onCancel = {},
                canRunCloudCameraCheck = { _, s, t -> controller.canRunCloudCameraCheck(TrackingCheckVerdict.NO_LIFTER, s, t) },
                onRunCloudCameraCheck = { lift, s, t, cap -> controller.runCloudCameraCheck(lift, cap, s, t) },
                capturePreviewBitmapOverride = { testBitmap() },
                previewFramesOverride = emptyPoseFrames()
            )
        }
        composeRule.waitForIdle()
        fakeCuePlayer.playedCues.clear()

        assertEquals(VoiceCommand.CHECK_CAMERA, fakeVoice.simulateSpokenTranscript("Coach, check camera"))
        await("checking spoken and request started") {
            fakeCuePlayer.playedCues.any { it.text == TrackingCheck.CHECKING_MESSAGE } && started.isCompleted
        }

        // Start recording while cloud check is suspended
        composeRule.onNodeWithTag("btn_record_shutter").performClick()
        composeRule.waitForIdle()
        release.complete(Unit)
        Thread.sleep(100L)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        assertFalse(fakeCuePlayer.playedCues.any { it.text.contains("STALE_RESULT_SHOULD_NOT_SPEAK") })
        assertTrue(composeRule.onAllNodesWithText("STALE_RESULT_SHOULD_NOT_SPEAK", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `UsageScreen labels pre-set camera_check ledger entry without Set #0`() {
        composeRule.setContent {
            UsageScreen(
                usageSummary = UsageSummary(1, 700, 180, 0, 0.0024),
                ledgerEntries = listOf(
                    UsageLedgerEntry(
                        setId = 0L,
                        sessionId = 0L,
                        timestampMs = clock.nowMs(),
                        modelId = "gemini-helium",
                        mode = CameraCheckContract.LEDGER_MODE,
                        estimatedInputTokens = 700,
                        promptTokens = 700,
                        candidatesTokens = 60,
                        thoughtsTokens = 120,
                        cachedTokens = 0,
                        costUsd = 0.0024,
                        timeToSummaryMs = 1900L,
                        latencyMs = 1900L,
                        trigger = CameraCheckContract.LEDGER_MODE
                    )
                ),
                appSettings = ModelAndAppSettings(),
                onBack = {}
            )
        }
        composeRule.onNodeWithText("Pre-set • gemini-helium (camera_check)").assertIsDisplayed()
    }

    @Test
    fun `FileFrameSource returns null snapshot, detector snapshot times out cleanly, and countdown cancels stale check`() {
        runBlocking {
            val fileSource = com.example.formcoach.pipeline.FileFrameSource(frames = emptyPoseFrames())
            assertTrue(fileSource.captureLatestFrameBitmap(50L) == null)
            val detector = com.example.formcoach.pipeline.MediaPipePoseDetector(context = context)
            assertTrue(detector.captureNextOrientedBitmap(50L) == null)
            detector.close()
        }

        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fakeGemini.onCameraCheckHook = { req ->
            started.complete(Unit)
            release.await()
            CameraCheckResponse(
                result = CameraCheckResult(
                    true, CameraAngleAssessment.GOOD, CameraFramingIssue.NONE, true, true,
                    spokenAdjustment = "STALE_COUNTDOWN_REPLY"
                ),
                usedGemini = true,
                modelUsed = req.modelId
            )
        }
        composeRule.setContent {
            FramingAndActiveSetScreen(
                setupState = SetSetupUiState(
                    liftType = LiftType.BENCH_PRESS,
                    liftVariant = LiftVariant.FLAT_BENCH,
                    startCountdownSec = 3
                ),
                appSettings = ModelAndAppSettings(voiceCommandsEnabled = true),
                thresholds = ThresholdConfig.DEFAULTS,
                cueAudioPlayer = fakeCuePlayer,
                voiceCommandSource = fakeVoice,
                onFinishAndAnalyzeSet = { _, _ -> },
                onCancel = {},
                canRunCloudCameraCheck = { _, s, t -> controller.canRunCloudCameraCheck(TrackingCheckVerdict.NO_LIFTER, s, t) },
                onRunCloudCameraCheck = { lift, s, t, cap -> controller.runCloudCameraCheck(lift, cap, s, t) },
                capturePreviewBitmapOverride = { testBitmap() },
                previewFramesOverride = emptyPoseFrames()
            )
        }
        composeRule.waitForIdle()
        fakeCuePlayer.playedCues.clear()
        assertEquals(VoiceCommand.CHECK_CAMERA, fakeVoice.simulateSpokenTranscript("Coach, check camera"))
        await("countdown test request started") { started.isCompleted }
        assertEquals(VoiceCommand.START_SET, fakeVoice.simulateSpokenTranscript("Coach, start"))
        composeRule.waitForIdle()
        release.complete(Unit)
        Thread.sleep(100L)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        assertFalse(fakeCuePlayer.playedCues.any { it.text.contains("STALE_COUNTDOWN_REPLY") })
    }
}
