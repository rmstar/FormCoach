package com.example.formcoach

import android.content.Context
import android.os.PowerManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.AndroidCueAudioEngine
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.BarPathSampleCm
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveNotices
import com.example.formcoach.core.overlay.CorrectedPoseGhostSpec
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiInspectorStore
import com.example.formcoach.pipeline.FakeThermalMonitor
import com.example.formcoach.pipeline.FileFrameSource
import com.example.formcoach.pipeline.ReplaySpeedMode
import com.example.formcoach.pipeline.ThermalDegradationAction
import com.example.formcoach.pipeline.ThermalDegradationLadder
import com.example.formcoach.ui.FormCoachController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * PRD Milestone 2 Pipeline, Audio Latency, FRM-9 & CAM-8 Thermal Integration Tests:
 * Exercises the full live Deadlift coaching pipeline over `FileFrameSource` -> `LiveCoachingSession` ->
 * `CueAudioPlayer` -> `FormCoachController.executeSetAnalysisFromLiveSummary` -> `OfflinePosePass` -> Room.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LivePipelineAndThermalTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var fakeCuePlayer: FakeCueAudioPlayer
    private lateinit var fakeThermalMonitor: FakeThermalMonitor
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "m2_live_test_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "m2_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(
            dataStore = dataStore,
            apiKeyStore = InMemoryApiKeyStore()
        )
        fakeCuePlayer = FakeCueAudioPlayer(simulatedLatencyMs = 14L)
        fakeThermalMonitor = FakeThermalMonitor()
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = fakeCuePlayer,
            thermalMonitor = fakeThermalMonitor,
            clock = FakeClock(1_730_000_000_000L),
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        database.close()
        controllerScope.cancel()
        dsScope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun `Live FileFrameSource Deadlift stream emits Ready OVL-8 setup ghost between-rep cues and persists OVL-3 bar paths`() = runBlocking {
        val uprightLead = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, setupHoldSec = 1.4)
        ).take(40)
        val deadliftSpec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 3,
            setupHoldSec = 1.6,
            interRepPauseSec = 1.05,
            anthropometry = Anthropometry.AVERAGE,
            injectedFaults = listOf(
                FaultInjection("DL-2", 14.5, setOf(1)),
                FaultInjection("DL-7", 1.85, setOf(2))
            )
        )
        val setFrames = SyntheticLiftGenerator.generateRawFrames(deadliftSpec).mapIndexed { idx, f ->
            f.copy(frameIndex = uprightLead.size + idx, timestampMs = 1366L + f.timestampMs)
        }
        val streamFrames = uprightLead + setFrames

        val fileSource = FileFrameSource(
            frames = streamFrames,
            speedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE
        )
        val session = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            cueTimingMode = CueTimingMode.MODE_A,
            positiveReinforcementEnabled = true,
            countRepsAloud = true,
            profileHeightCm = 178.0
        )

        val videoOut = File(tempDir, "live_deadlift_recorded.mp4")
        var observedGhost: CorrectedPoseGhostSpec? = null
        var lastTs = 0L

        fileSource.frameStream().collect { frame ->
            val out = session.processFrame(frame, currentPoseFps = 30.0)
            lastTs = out.smoothedFrame.timestampMs
            if (out.shouldStartRecording && !fileSource.isRecordingFlow.value) {
                fileSource.startRecording(videoOut)
            }
            if (out.setupGhostSpec != null && observedGhost == null) {
                observedGhost = out.setupGhostSpec
            }
            for (utt in out.utterancesToSpeak) {
                // CUE-10: simulate the audio engine failing to start the DL-7 between-rep cue; every other cue plays
                fakeCuePlayer.audioStarts = utt.eventOrFaultId != "DL-7"
                val played = fakeCuePlayer.playCue(utt.text, utt.frameTimestampMs, 1.0f)
                if (played?.audioStarted == true) session.markUtteranceSpoken(utt)
            }
        }

        val liveSummary = session.triggerManualEndSet(lastTs)
        fileSource.stopRecording()

        // Verify live cues & OVL-8 setup ghost
        val spokenTexts = fakeCuePlayer.playedCues.map { it.text }
        assertTrue("FRM-8: Expected 'Ready.' cue in $spokenTexts", spokenTexts.contains(CueLibrary.FRAMING_READY_CUE))
        assertTrue(
            "DL-2: Expected imperative action live setup cue in $spokenTexts",
            spokenTexts.contains("Drop hips — shoulders over bar.")
        )
        assertTrue("SEG-6: Expected spoken rep count '1' in $spokenTexts", spokenTexts.contains("1"))
        val expectedDl7Cue = CueLibrary.entryFor("DL-7")!!.betweenRepCue!!
        assertTrue(
            "DL-7: Expected between-rep cue '$expectedDl7Cue' in $spokenTexts",
            spokenTexts.contains(expectedDl7Cue)
        )
        assertTrue(
            "NFR-1: Every cue dispatch latency must be <= 300ms",
            fakeCuePlayer.playedCues.all { it.latencyMs <= 300L }
        )
        assertNotNull("OVL-8: Expected CorrectedPoseGhostSpec during DL-2 setup", observedGhost)
        assertEquals("DL-2", observedGhost!!.faultId)

        // Run post-set offline pass & persistence (POSE-12)
        val bundle = controller.executeSetAnalysisFromLiveSummary(
            liveSummary = liveSummary,
            rawVideoFile = videoOut
        )

        val persistedReps = database.dao().getRepsForSet(bundle.setId)
        val persistedCueLogs = database.dao().getCueLogsForSet(bundle.setId)
        assertEquals(3, persistedReps.count { it.counted })
        assertTrue(
            "Expected live FRAMING_READY and DL-2 cues preserved in Room cue_logs",
            persistedCueLogs.any { it.faultIdOrEvent == "FRAMING_READY" } &&
                persistedCueLogs.any { it.faultIdOrEvent == "DL-2" }
        )
        // CUE-10: only cues whose audio actually started are stored as spoken
        val spokenLogs = persistedCueLogs.filter { it.spoken }
        assertTrue(
            "CUE-10: cues that played must be stored as spoken, got $persistedCueLogs",
            spokenLogs.any { it.faultIdOrEvent == "FRAMING_READY" } && spokenLogs.any { it.faultIdOrEvent == "DL-2" }
        )
        val dl7Logs = persistedCueLogs.filter { it.faultIdOrEvent == "DL-7" }
        assertTrue("CUE-10: the arbiter delivered the DL-7 cue", dl7Logs.any { it.delivered })
        assertTrue("CUE-10: DL-7 audio never started, so it is not spoken", dl7Logs.none { it.spoken })
        assertTrue("CUE-10: an undelivered cue is never spoken", persistedCueLogs.filter { !it.delivered }.none { it.spoken })
        val persistedFaults = database.dao().getFaultsForSet(bundle.setId)
        assertTrue("CUE-10: faults carry cue_spoken only for spoken cues", persistedFaults.filter { it.faultId == "DL-7" }.none { it.cueSpoken })
        assertTrue(persistedFaults.filter { it.cueSpoken }.all { f -> spokenLogs.any { it.faultIdOrEvent == f.faultId } })

        // Verify OVL-3 bar path trajectories are persisted for every counted rep
        val json = Json { ignoreUnknownKeys = true }
        for (rep in persistedReps.filter { it.counted }) {
            val samples = json.decodeFromString(
                ListSerializer(BarPathSampleCm.serializer()),
                rep.barPathJson
            )
            assertTrue("OVL-3: Expected non-empty bar path samples for rep ${rep.repIndex}", samples.size >= 4)
        }
    }

    @Test
    fun `FRM-9 starting set at oblique 45-degree angle disables side-view live cues and notes framing in debrief`() = runBlocking {
        settingsRepository.updateAppSettings { it.copy(uploadPolicy = UploadPolicy.NEVER) }

        val rawObliqueFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 2,
                setupHoldSec = 1.4,
                interRepPauseSec = 0.9,
                injectedFaults = listOf(FaultInjection("DL-7", 1.95, setOf(1, 2)))
            )
        ).map { frame ->
            val shifted = frame.imageLandmarks.toMutableList()
            val rShoulder = shifted[LandmarkIndex.RIGHT_SHOULDER.index]
            val rHip = shifted[LandmarkIndex.RIGHT_HIP.index]
            shifted[LandmarkIndex.RIGHT_SHOULDER.index] = rShoulder.copy(x = (rShoulder.x + 0.20).coerceAtMost(0.92))
            shifted[LandmarkIndex.RIGHT_HIP.index] = rHip.copy(x = (rHip.x + 0.20).coerceAtMost(0.92))
            frame.copy(imageLandmarks = shifted)
        }

        val session = LiveCoachingSession(
            liftType = LiftType.DEADLIFT,
            cueTimingMode = CueTimingMode.MODE_A
        )
        session.processFrame(rawObliqueFrames.first(), currentPoseFps = 30.0)
        session.triggerManualStart(rawObliqueFrames.first().timestampMs, countdownSec = 0.0)

        for (f in rawObliqueFrames.drop(1)) {
            val out = session.processFrame(f, currentPoseFps = 30.0)
            for (utt in out.utterancesToSpeak) {
                fakeCuePlayer.playCue(utt.text, utt.frameTimestampMs, 1.0f)
            }
        }

        assertTrue("FRM-9: Expected sideViewChecksDisabled=true", session.sideViewChecksDisabled)
        // TRK-6 (M_LIVE1): the form cues are off and the lifter is told so, once, with what to change
        assertEquals(
            "FRM-9: no live fault cue is spoken; TRK-6: the lifter is told once that the coach is counting only",
            listOf(LiveNotices.DEADLIFT_NOT_FROM_SIDE),
            fakeCuePlayer.playedCues.map { it.text }
        )

        val summary = session.triggerManualEndSet(rawObliqueFrames.last().timestampMs)
        val bundle = controller.executeSetAnalysisFromLiveSummary(summary, rawVideoFile = null)
        val report = database.dao().getLatestReportForSet(bundle.setId)
        assertNotNull(report)
        assertTrue(
            "FRM-9: Expected degraded camera angle noted in post-set report cameraFeedback, got ${report?.cameraFeedback}",
            report!!.cameraFeedback?.contains("side view", ignoreCase = true) == true
        )

        // Also verify Gemini request prompt receives the set re-analysis cleanly
        settingsRepository.updateAppSettings { it.copy(uploadPolicy = UploadPolicy.ANY_NETWORK) }
        controller.reanalyzeSet(bundle.setId)
        val snap = GeminiInspectorStore.lastSnapshotFlow.value
        assertNotNull(snap)
        assertEquals(bundle.setId, snap!!.setId)
    }

    @Test
    fun `CAM-8 thermal degradation ladder switches to lite 960x540 at SEVERE and stops recording while keeping coaching at CRITICAL`() = runBlocking {
        assertEquals(
            ThermalDegradationAction.NORMAL,
            ThermalDegradationLadder.evaluate(PowerManager.THERMAL_STATUS_NONE).action
        )
        assertEquals(
            ThermalDegradationAction.NORMAL,
            ThermalDegradationLadder.evaluate(PowerManager.THERMAL_STATUS_MODERATE).action
        )
        assertEquals(
            ThermalDegradationAction.SWITCH_TO_LITE_960x540,
            ThermalDegradationLadder.evaluate(PowerManager.THERMAL_STATUS_SEVERE).action
        )
        assertEquals(
            ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING,
            ThermalDegradationLadder.evaluate(PowerManager.THERMAL_STATUS_CRITICAL).action
        )
        assertEquals(
            ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING,
            ThermalDegradationLadder.evaluate(PowerManager.THERMAL_STATUS_EMERGENCY).action
        )

        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2)
        )
        val source = FileFrameSource(frames = frames, speedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE)
        val outVideo = File(tempDir, "thermal_test.mp4")
        source.startRecording(outVideo)
        assertTrue(source.isRecordingFlow.value)
        assertNull(source.thermalBannerFlow.value)

        // Escalate to SEVERE -> lite 960x540, recording still active
        fakeThermalMonitor.emitThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        source.applyThermalDegradation(fakeThermalMonitor.thermalStateFlow.value.action)
        assertEquals(ThermalDegradationAction.SWITCH_TO_LITE_960x540, source.lastAppliedThermalAction)
        assertTrue("Recording must stay active under SEVERE thermal", source.isRecordingFlow.value)
        assertTrue(source.thermalBannerFlow.value?.contains("SEVERE") == true)

        // Escalate to CRITICAL -> recording stops, banner updates, live coaching frame stream keeps flowing
        fakeThermalMonitor.emitThermalStatus(PowerManager.THERMAL_STATUS_CRITICAL)
        source.applyThermalDegradation(fakeThermalMonitor.thermalStateFlow.value.action)
        assertEquals(ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING, source.lastAppliedThermalAction)
        assertFalse("CAM-8: Recording must stop at CRITICAL thermal", source.isRecordingFlow.value)
        assertTrue(source.thermalBannerFlow.value?.contains("Critical thermal", ignoreCase = true) == true)

        val session = LiveCoachingSession(liftType = LiftType.DEADLIFT, initialScalePxPerCm = 3.5)
        var deliveredAfterCritical = 0
        source.frameStream().collect { pf ->
            session.processFrame(pf, currentPoseFps = 30.0)
            deliveredAfterCritical += 1
        }
        assertEquals("Live coaching stream must continue uninterrupted after CRITICAL stopRecording", frames.size, deliveredAfterCritical)
        assertEquals(2, session.buildCompletedSetSummary().stateSnapshot.repCount)
    }

    @Test
    fun `CUE-9 and NFR-1 AndroidCueAudioEngine warms phrase cache and dispatches cues under 300ms`() = runBlocking {
        val engine = AndroidCueAudioEngine(context, FakeClock(1_730_000_050_000L), dsScope)
        try {
            val status = engine.warmUpCache()
            assertEquals(CueLibrary.allCacheablePhrases().size, status.totalPhrases)
            assertTrue(status.isReady)

            val s1 = engine.playCue(CueLibrary.FRAMING_READY_CUE, frameTimestampMs = 1000L, volume = 0.9f)
            val s2 = engine.playCue("Hips down, chest up.", frameTimestampMs = 2500L, volume = 0.9f)
            val s3 = engine.playCue(CueLibrary.SET_READY_CUE, frameTimestampMs = 3100L, volume = 0.9f)

            assertNotNull(s1)
            assertNotNull(s2)
            assertNotNull(s3)
            assertTrue("NFR-1: Expected <= 300ms frame-to-audio dispatch", s1!!.frameToAudioMs <= 300L)
            assertEquals(3, engine.recentLatencySamples().size)
        } finally {
            engine.shutdown()
        }
    }
}
