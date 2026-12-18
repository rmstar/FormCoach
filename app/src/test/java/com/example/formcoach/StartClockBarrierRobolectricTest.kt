package com.example.formcoach

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.time.FakeClock
import kotlinx.serialization.json.Json
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.pipeline.CameraXFrameSource
import com.example.formcoach.pipeline.MediaPipePoseDetector
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.shouldDropPreStartCameraFrame
import com.google.mediapipe.tasks.vision.core.RunningMode
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_START1 (CAM-5, REC-4, SEG-1, TRK-7, Section 0 #3): End-to-end Android verification of:
 * 1. CameraXFrameSource Start barrier (in-flight LIVE_STREAM frames dropped immediately on Start),
 *    single origin reset across prepareForRecordingStart() + startRecording(), and video-start offset measurement.
 * 2. UI collector barrier dropping pre-Start preview frames already buffered in the SharedFlow so live squat
 *    rep counting and RDL TRK-7 notices are never poisoned by pre-Start framing timestamps.
 * 3. Controller handoff aligning persisted landmarks, rep timestamps, and Room cue_logs to frame 0 of the video
 *    while leaving existing saved sets untouched and honoring Settings camMaxVideoStartOffsetMs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartClockBarrierRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File
    private val clock = FakeClock(1_797_600_000_000L)

    private class DummyLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "start_clock_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "start_clock_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = true,
            clock = clock,
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        cancelAndAwait(controllerScope)
        cancelAndAwait(dsScope)
        database.close()
        tempDir.deleteRecursively()
    }

    private fun cancelAndAwait(scope: CoroutineScope) {
        val job = scope.coroutineContext[Job] ?: return
        job.cancel()
        runBlocking {
            withTimeout(15_000L) { job.join() }
        }
    }

    private fun msToNs(ms: Long) = ms * 1_000_000L

    @Test
    fun `CAM-5 SEG-1 CameraXFrameSource drops in-flight pre-Start frames, avoids double reset, and measures video-start offset`() = runBlocking {
        val wallNs = AtomicLong(msToNs(100_020L))
        val detector = MediaPipePoseDetector(
            context = context,
            runningMode = RunningMode.LIVE_STREAM,
            modelAssetName = "missing_model_bundle.task"
        )
        val cameraSource = CameraXFrameSource(
            context = context,
            lifecycleOwner = DummyLifecycleOwner(),
            previewSurfaceProvider = null,
            poseDetector = detector,
            clock = clock,
            elapsedRealtimeNanosProvider = { wallNs.get() }
        )
        val sampleFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1)
        ).first()
        val emitted = mutableListOf<PoseFrame>()
        val collectJob = launch(Dispatchers.Unconfined) {
            cameraSource.frameStream().collect { emitted.add(it) }
        }

        try {
            // Framing preview for 35 seconds before Start.
            val (f0, t0) = cameraSource.allocateFrameTimestamp(msToNs(100_000L))
            wallNs.set(msToNs(135_020L))
            val (f1, t1) = cameraSource.allocateFrameTimestamp(msToNs(135_000L))
            assertEquals(0, f0)
            assertEquals(0L, t0)
            assertEquals(1, f1)
            assertEquals(35_000L, t1)
            cameraSource.onLivePoseResult(sampleFrame.copy(frameIndex = f0, timestampMs = t0))
            assertEquals("preview frame passes before Start", 1, emitted.size)

            // User taps Start: prepareForRecordingStart() sets barrier = 2 synchronously.
            val barrier = cameraSource.prepareForRecordingStart()
            assertEquals(2, barrier)
            assertFalse("VideoCapture has not started yet", cameraSource.isRecordingFlow.value)

            // In-flight pre-Start frame f1 (35 000 ms) finishes in MediaPipe right after Start -> MUST be dropped!
            cameraSource.onLivePoseResult(sampleFrame.copy(frameIndex = f1, timestampMs = t1))
            assertEquals("in-flight pre-Start frame dropped even before isRecordingFlow flips true", 1, emitted.size)

            // First post-Start camera frame arrives -> stamped t = 0 ms at index 2.
            wallNs.set(msToNs(135_075L))
            val (f2, t2) = cameraSource.allocateFrameTimestamp(msToNs(135_050L))
            assertEquals(2, f2)
            assertEquals(0L, t2)
            cameraSource.onLivePoseResult(sampleFrame.copy(frameIndex = f2, timestampMs = t2))
            assertEquals("post-Start frame f2 emitted", 2, emitted.size)
            assertEquals(0L, emitted.last().timestampMs)

            // Async startRecording() runs 60 ms later: MUST NOT double-reset the presentation origin!
            val outFile = File(tempDir, "live_test.mp4")
            cameraSource.startRecording(outFile)
            wallNs.set(msToNs(135_140L))
            val (f3, t3) = cameraSource.allocateFrameTimestamp(msToNs(135_116L))
            assertEquals(3, f3)
            assertEquals("origin preserved across startRecording()", 66L, t3)

            // VideoCapture encoder reports Start + first Status with 33 ms recorded -> exact 240 ms lag from f2 pts.
            wallNs.set(msToNs(135_310L))
            cameraSource.onVideoEncoderStartEvent()
            assertEquals(260L, cameraSource.measuredVideoStartOffsetMs())
            wallNs.set(msToNs(135_323L))
            cameraSource.onVideoEncoderStatusEvent(recordedDurationNanos = msToNs(33L))
            assertEquals(240L, cameraSource.measuredVideoStartOffsetMs())

            // Finalize & stopRecording disarm barrier for preview while keeping the measured offset readable for handoff.
            val finalize = CompletableDeferred<Unit>()
            cameraSource.onVideoEncoderFinalizeEvent(finalize)
            assertTrue(finalize.isCompleted)
            cameraSource.stopRecording()
            assertEquals(240L, cameraSource.measuredVideoStartOffsetMs())
            assertEquals(
                "disabling camMaxVideoStartOffsetMs in Settings zeros offset",
                0L,
                cameraSource.measuredVideoStartOffsetMs(
                    ThresholdConfig.DEFAULTS.withOverride("camMaxVideoStartOffsetMs", 0.0)
                )
            )
        } finally {
            collectJob.cancel()
            cameraSource.close()
            detector.close()
        }
    }

    @Test
    fun `CAM-5 SEG-1 TRK-7 collector barrier drops pre-Start frames buffered in SharedFlow`() = runBlocking {
        // Real MutableSharedFlow with the exact extraBufferCapacity = 8 used by CameraXFrameSource.
        val sharedFlow = MutableSharedFlow<PoseFrame>(extraBufferCapacity = 8)
        val squatFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, setupHoldSec = 1.4, interRepPauseSec = 0.8)
        )
        // Before Start: 2 stale framing frames (35 s) are already queued in the SharedFlow buffer.
        val pre0 = squatFrames.first().copy(frameIndex = 0, timestampMs = 34_967L)
        val pre1 = squatFrames.first().copy(frameIndex = 1, timestampMs = 35_000L)
        val barrier = 2
        val session = LiveCoachingSession(liftType = LiftType.BACK_SQUAT, requireGreenFramingForAutoArm = false)

        // Verify helper semantics directly.
        assertFalse(shouldDropPreStartCameraFrame(isRecordingSessionActive = false, frameIndex = 0, minRecordingFrameIndex = barrier))
        assertTrue(shouldDropPreStartCameraFrame(isRecordingSessionActive = true, frameIndex = 0, minRecordingFrameIndex = barrier))
        assertTrue(shouldDropPreStartCameraFrame(isRecordingSessionActive = true, frameIndex = 1, minRecordingFrameIndex = barrier))
        assertFalse(shouldDropPreStartCameraFrame(isRecordingSessionActive = true, frameIndex = 2, minRecordingFrameIndex = barrier))

        val collected = mutableListOf<PoseFrame>()
        val done = CompletableDeferred<Unit>()
        val totalPost = squatFrames.size
        val collector = launch(Dispatchers.Unconfined) {
            sharedFlow.collect { pf ->
                if (shouldDropPreStartCameraFrame(true, pf.frameIndex, barrier)) return@collect
                collected.add(pf)
                session.processFrame(pf)
                if (collected.size == totalPost) done.complete(Unit)
            }
        }
        try {
            assertTrue(sharedFlow.tryEmit(pre0))
            assertTrue(sharedFlow.tryEmit(pre1))
            squatFrames.forEachIndexed { i, f ->
                sharedFlow.emit(f.copy(frameIndex = barrier + i))
            }
            withTimeout(5_000L) { done.await() }
            val summary = session.triggerManualEndSet(squatFrames.last().timestampMs)
            assertEquals("pre-Start buffered frames dropped cleanly", totalPost, collected.size)
            assertEquals(0L, collected.first().timestampMs)
            assertEquals("all 3 squat reps counted live", 3, summary.stateSnapshot.completedReps.size)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `CAM-5 REC-4 startBackgroundLiveSetAnalysis aligns saved landmarks, rep times, and cue_logs to video frame 0`() = runBlocking {
        // 1. Save a pre-existing historical set so we verify M_START1 never mutates older sets.
        val squatSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2, setupHoldSec = 1.4, interRepPauseSec = 0.8)
        val frames = SyntheticLiftGenerator.generateRawFrames(squatSpec)
        val rawCues = listOf(
            CueLogEntry(100L, LiveNotices.COUNTING_ONLY_EVENT, "Counting only.", "", delivered = true, spoken = true),
            CueLogEntry(3_240L, "SQ-8", "Push knees out", "", delivered = true, spoken = true)
        )
        fun makeSummary() = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            requireGreenFramingForAutoArm = false
        ).let { session ->
            frames.forEach { session.processFrame(it) }
            session.triggerManualEndSet(frames.last().timestampMs).copy(cueLogs = rawCues)
        }

        // Baseline run with offset = 0 ms (also acts as the pre-existing saved set).
        val baselineBundle = controller.executeSetAnalysisFromLiveSummary(
            liveSummary = makeSummary(),
            rawVideoFile = null,
            runGeminiDebrief = false,
            videoStartOffsetMs = 0L
        )
        val dao = database.dao()
        val json = Json { ignoreUnknownKeys = true }
        val baselineSetBefore = dao.getSetById(baselineBundle.setId)!!
        val baselineRepsBefore = dao.getRepsForSet(baselineBundle.setId)
        val baselineCuesBefore = dao.getCueLogsForSet(baselineBundle.setId)
        val baselineLandmarks = LandmarkStreamFile.fromJsonString(File(baselineSetBefore.landmarkFileUri!!).readText())
        assertEquals(listOf(100L, 3_240L), baselineCuesBefore.map { it.timestampMs })

        // 2. Background handoff with 240 ms measured encoder lag: beforeAnalyze MUST complete before offset is read!
        var finalized = false
        var providerSawFinalized = false
        val expectedSetCount = dao.getAllSets().size + 1
        controller.startBackgroundLiveSetAnalysis(
            liveSummary = makeSummary(),
            rawVideoFile = null,
            beforeAnalyze = { finalized = true },
            videoStartOffsetMsProvider = {
                providerSawFinalized = finalized
                if (finalized) 240L else 0L
            }
        )
        // Wait for background analysis to persist the new set.
        withTimeout(15_000L) {
            while (dao.getAllSets().size < expectedSetCount ||
                controller.reviewDetailState.value.isAnalyzing
            ) {
                kotlinx.coroutines.delay(25L)
            }
        }
        assertTrue("videoStartOffsetMsProvider ran strictly after beforeAnalyze finalize", providerSawFinalized)

        val alignedSet = dao.getAllSets().maxBy { it.id }
        assertTrue(alignedSet.id > baselineBundle.setId)
        val alignedLandmarks = LandmarkStreamFile.fromJsonString(File(alignedSet.landmarkFileUri!!).readText())
        val alignedCues = dao.getCueLogsForSet(alignedSet.id)
        val alignedReps = dao.getRepsForSet(alignedSet.id)

        assertTrue(
            "frames strictly before 240 ms dropped so landmarks start at video frame 0",
            alignedLandmarks.frames.size < baselineLandmarks.frames.size
        )
        assertTrue("every saved landmark timestamp >= 0", alignedLandmarks.frames.all { it.rawFrame.timestampMs >= 0L })
        assertEquals(
            "last landmark timestamp shifted back by 240 ms",
            baselineLandmarks.frames.last().rawFrame.timestampMs - 240L,
            alignedLandmarks.frames.last().rawFrame.timestampMs
        )
        assertEquals("cue_logs shifted back by 240 ms (clamped at 0)", listOf(0L, 3_000L), alignedCues.map { it.timestampMs })
        assertEquals(baselineRepsBefore.size, alignedReps.size)
        val baselineFirstTs = json.decodeFromString<PhaseTimestamps>(baselineRepsBefore.first().phaseTimestampsJson)
        val alignedFirstTs = json.decodeFromString<PhaseTimestamps>(alignedReps.first().phaseTimestampsJson)
        assertNotNull(baselineFirstTs.bottomMs)
        assertNotNull(alignedFirstTs.bottomMs)
        assertEquals(
            "first rep bottom timestamp shifted 240 ms closer to video frame 0",
            baselineFirstTs.bottomMs!! - 240L,
            alignedFirstTs.bottomMs!!
        )

        // 3. Disabling camMaxVideoStartOffsetMs in Settings disables the shift on new sets.
        settingsRepository.updateThreshold("camMaxVideoStartOffsetMs", 0.0)
        // Wait for controller's thresholdsState flow to reflect 0.0.
        withTimeout(5_000L) {
            while (controller.thresholdsState.value.camMaxVideoStartOffsetMs != 0.0) {
                kotlinx.coroutines.delay(15L)
            }
        }
        val unshiftedBundle = controller.executeSetAnalysisFromLiveSummary(
            liveSummary = makeSummary(),
            rawVideoFile = null,
            runGeminiDebrief = false,
            videoStartOffsetMs = 240L
        )
        val unshiftedCues = dao.getCueLogsForSet(unshiftedBundle.setId)
        assertEquals("Settings camMaxVideoStartOffsetMs=0 skips alignment", listOf(100L, 3_240L), unshiftedCues.map { it.timestampMs })

        // 4. Historical baseline set is completely untouched.
        assertEquals(baselineSetBefore, dao.getSetById(baselineBundle.setId))
        assertEquals(baselineRepsBefore, dao.getRepsForSet(baselineBundle.setId))
        assertEquals(baselineCuesBefore, dao.getCueLogsForSet(baselineBundle.setId))
    }
}
