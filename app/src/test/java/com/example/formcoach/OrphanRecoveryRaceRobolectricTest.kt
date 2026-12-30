package com.example.formcoach

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.StorageRetentionManager
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.NetworkStatusSnapshot
import com.example.formcoach.pipeline.LiveCaptureState
import com.example.formcoach.pipeline.LiveRecordingClaims
import com.example.formcoach.ui.FormCoachController
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * M_DEL2 (REC-2, REC-3, REC-6, GEM-8, NFR-8): verifies that [LiveRecordingClaims] prevents
 * `recoverOrphanedLiveSetVideosLocked` from importing a recording a second time while a live save or
 * delete is in flight, while keeping failed/crashed recordings recoverable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrphanRecoveryRaceRobolectricTest {

    private companion object {
        const val NOW_MS = 1_798_609_900_000L
        const val LIVE_TS_MS = 1_798_609_595_081L
        const val OTHER_ORPHAN_TS_MS = 1_798_609_100_000L
        const val RECORDING_BYTES = 40_000
    }

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var setsDir: File
    private lateinit var database: FormCoachDatabase
    private val openScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        LiveCaptureState.resetForTest()
        LiveRecordingClaims.clearForTest()
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "orphan_race_${System.nanoTime()}").apply { mkdirs() }
        setsDir = File(context.filesDir, "sets").apply {
            deleteRecursively()
            mkdirs()
        }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() {
        for (s in openScopes) {
            val job = s.coroutineContext[Job]
            s.cancel()
            val deadline = System.currentTimeMillis() + 5_000L
            while (job != null && !job.isCompleted && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (!job.isCompleted) Thread.sleep(5L)
            }
        }
        openScopes.clear()
        LiveRecordingClaims.clearForTest()
        LiveCaptureState.resetForTest()
        database.close()
        tempDir.deleteRecursively()
        setsDir.deleteRecursively()
    }

    private fun newController(gemini: FakeGeminiClient = FakeGeminiClient()): FormCoachController {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) {
            File(tempDir, "settings_${System.nanoTime()}.preferences_pb")
        }
        val settingsRepo = SettingsRepository(dataStore, InMemoryApiKeyStore("AIzaSyFakeKeyForOrphanRaceTests0000000"))
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        return FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepo,
            geminiClient = gemini,
            networkStatusProvider = FakeNetworkStatusProvider(
                NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = true)
            ),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = controllerScope
        )
    }

    private fun recording(name: String): File =
        File(setsDir, name).apply { writeBytes(ByteArray(RECORDING_BYTES) { 0x11 }) }

    private fun completedBenchSummary(): LiveCompletedSetSummary {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.FLAT_BENCH, repCount = 3)
        )
        val session = LiveCoachingSession(
            liftType = LiftType.BENCH_PRESS,
            variant = LiftVariant.FLAT_BENCH,
            profileHeightCm = 175.0
        )
        frames.forEach { session.processFrame(it) }
        return session.triggerManualEndSet(
            currentTimestampMs = frames.last().timestampMs,
            endReasonEvent = "SET_END_VOICE",
            endReasonText = "Done.",
            endReasonDetail = "transcript=coach and set"
        )
    }

    private suspend fun awaitTrue(what: String, timeoutMs: Long = 20_000L, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            assertTrue("Timed out waiting for: $what", System.currentTimeMillis() < deadline)
            delay(25L)
        }
    }

    @Test
    fun `orphan recovery during background live save skips in-flight recording and preserves load and cue logs`() =
        runBlocking {
            val gemini = FakeGeminiClient()
            val controller = newController(gemini)
            controller.updateSetupState {
                it.copy(
                    liftType = LiftType.BENCH_PRESS,
                    liftVariant = LiftVariant.FLAT_BENCH,
                    loadText = "225",
                    loadUnits = LoadUnits.LB
                )
            }
            val liveFile = recording("live_set_${LIVE_TS_MS}_bench_press.mp4")
            // A separate genuine orphan proves recovery actually ran while the live save was suspended.
            recording("live_set_${OTHER_ORPHAN_TS_MS}_deadlift.mp4")

            val enteredBeforeAnalyze = CompletableDeferred<Unit>()
            val releaseBeforeAnalyze = CompletableDeferred<Unit>()

            controller.startBackgroundLiveSetAnalysis(
                liveSummary = completedBenchSummary(),
                rawVideoFile = liveFile,
                beforeAnalyze = {
                    enteredBeforeAnalyze.complete(Unit)
                    releaseBeforeAnalyze.await()
                }
            )
            // Claim is acquired synchronously BEFORE the coroutine even enters beforeAnalyze.
            assertTrue(LiveRecordingClaims.isClaimed(liveFile.nameWithoutExtension))
            // A duplicate startBackgroundLiveSetAnalysis on the same file is ignored.
            controller.startBackgroundLiveSetAnalysis(
                liveSummary = completedBenchSummary(),
                rawVideoFile = liveFile
            )

            enteredBeforeAnalyze.await()
            controller.recoverOrphanedLiveSetVideosLocked()

            val midSets = database.dao().getAllSets()
            assertEquals("only the genuine orphan was imported mid-save", listOf(OTHER_ORPHAN_TS_MS), midSets.map { it.createdAt })

            // Now let the live save finish.
            releaseBeforeAnalyze.complete(Unit)
            awaitTrue("live set saved and claim released") {
                database.dao().getAllSets().any { it.createdAt == LIVE_TS_MS } &&
                    !LiveRecordingClaims.isClaimed(liveFile.nameWithoutExtension)
            }

            // Subsequent recovery still sees only the single live set.
            controller.recoverOrphanedLiveSetVideosLocked()

            val liveRows = database.dao().getAllSets().filter { it.createdAt == LIVE_TS_MS }
            assertEquals("exactly one row for the live recording", 1, liveRows.size)
            val saved = liveRows.single()
            assertEquals(225.0, saved.load!!, 1e-6)
            assertEquals("lb", saved.units)
            val cues = database.dao().getCueLogsForSet(saved.id)
            assertTrue("SET_END_VOICE cue log preserved", cues.any { it.faultIdOrEvent == "SET_END_VOICE" })
            val liveGeminiCalls = gemini.recordedRequests.count { it.setId == saved.id }
            assertEquals("Gemini called once for the live set", 1, liveGeminiCalls)
        }

    @Test
    fun `executeSetAnalysisFromFrames claims the recording so recovery skips it`() = runBlocking {
        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        val liveFile = recording("live_set_${LIVE_TS_MS}_overhead_press.mp4")
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.STRICT_PRESS, repCount = 3)
        )

        val saveJob = async(Dispatchers.IO) {
            controller.executeSetAnalysisFromFrames(
                rawFrames = frames,
                rawVideoFile = liveFile,
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                runGeminiDebrief = false
            )
        }
        // Poll recovery repeatedly while executeSetAnalysisFromFrames runs.
        while (!saveJob.isCompleted) {
            controller.recoverOrphanedLiveSetVideosLocked()
            delay(10L)
        }
        saveJob.await()
        assertFalse(LiveRecordingClaims.isClaimed(liveFile.nameWithoutExtension))
        assertEquals(1, database.dao().getAllSets().count { it.createdAt == LIVE_TS_MS })
    }

    @Test
    fun `failed background live save releases claim so REC-2 crash recovery imports it later`() = runBlocking {
        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        val liveFile = recording("live_set_${LIVE_TS_MS}_bench_press.mp4")

        controller.startBackgroundLiveSetAnalysis(
            liveSummary = completedBenchSummary(),
            rawVideoFile = liveFile,
            beforeAnalyze = { error("simulated CameraX finalize failure") }
        )
        awaitTrue("claim released after failure") {
            !LiveRecordingClaims.isClaimed(liveFile.nameWithoutExtension)
        }
        assertTrue(database.dao().getAllSets().isEmpty())

        // Now recovery rescues the unsaved recording.
        controller.recoverOrphanedLiveSetVideosLocked()
        val recovered = database.dao().getAllSets().filter { it.createdAt == LIVE_TS_MS }
        assertEquals(1, recovered.size)
        assertFalse(LiveRecordingClaims.isClaimed(liveFile.nameWithoutExtension))
    }

    @Test
    fun `two separate controllers recovering concurrently import only one set`() = runBlocking {
        val geminiA = FakeGeminiClient()
        val geminiB = FakeGeminiClient()
        val controllerA = newController(geminiA)
        val controllerB = newController(geminiB)
        recording("live_set_${LIVE_TS_MS}_squat.mp4")

        listOf(
            async(Dispatchers.IO) { controllerA.recoverOrphanedLiveSetVideosLocked() },
            async(Dispatchers.IO) { controllerB.recoverOrphanedLiveSetVideosLocked() }
        ).awaitAll()

        assertEquals(1, database.dao().getAllSets().count { it.createdAt == LIVE_TS_MS })
        assertEquals(1, geminiA.callCount + geminiB.callCount)
        assertFalse(LiveRecordingClaims.isClaimed("live_set_${LIVE_TS_MS}_squat"))
    }

    @Test
    fun `deleteSetWithStoredFiles holds claim, preserves shared duplicate files, and landmark stem blocks re-import`() =
        runBlocking {
            val stem = "live_set_${LIVE_TS_MS}_bench_press"
            val untrimmed = recording("$stem.mp4")
            val trimmed = recording("${stem}_trimmed.mp4")
            val landmarks = File(setsDir, "${stem}_landmarks.json").apply { writeText("{}") }
            val dao = database.dao()
            val s1 = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = LIVE_TS_MS, endedAt = LIVE_TS_MS))
            val s2 = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = LIVE_TS_MS, endedAt = LIVE_TS_MS))
            val keepId = dao.insertSet(
                SetEntity(
                    sessionId = s1, lift = LiftType.BENCH_PRESS.name, variant = LiftVariant.FLAT_BENCH.name,
                    load = 225.0, units = "lb", targetReps = 3, cueMode = "MODE_A", cameraFacing = "REAR",
                    nearSide = "RIGHT", framingStatus = "AMBER", scalePxPerCm = 2.5,
                    videoUri = trimmed.absolutePath, landmarkFileUri = landmarks.absolutePath,
                    videoDurationMs = 20_000L, trimmedStartMs = 0L, trimmedEndMs = 20_000L,
                    recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", createdAt = LIVE_TS_MS
                )
            )
            val dupId = dao.insertSet(
                SetEntity(
                    sessionId = s2, lift = LiftType.BENCH_PRESS.name, variant = LiftVariant.FLAT_BENCH.name,
                    load = null, units = "lb", targetReps = 3, cueMode = "MODE_A", cameraFacing = "REAR",
                    nearSide = "RIGHT", framingStatus = "RED", scalePxPerCm = 1.0,
                    videoUri = trimmed.absolutePath, landmarkFileUri = landmarks.absolutePath,
                    videoDurationMs = 20_000L, trimmedStartMs = 0L, trimmedEndMs = 20_000L,
                    recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", createdAt = LIVE_TS_MS
                )
            )

            // Hold claim while deleting dupId and verify delete waits until released.
            assertTrue(LiveRecordingClaims.tryClaim(stem))
            val manager = StorageRetentionManager(context, database, FakeClock(NOW_MS))
            val deleteJob = launch(Dispatchers.IO) { manager.deleteSetWithStoredFiles(dupId) }
            delay(80L)
            assertTrue("delete waits for active claim", !deleteJob.isCompleted)
            assertTrue(dao.getSetById(dupId) != null)
            LiveRecordingClaims.release(stem)
            deleteJob.join()
            assertFalse(LiveRecordingClaims.isClaimed(stem))

            // Duplicate removed; original and all 3 shared files preserved.
            assertEquals(null, dao.getSetById(dupId))
            assertTrue(dao.getSetById(keepId) != null)
            assertTrue(untrimmed.exists())
            assertTrue(trimmed.exists())
            assertTrue(landmarks.exists())

            val controller = newController()
            controller.recoverOrphanedLiveSetVideosLocked()
            assertEquals(1, dao.getAllSets().count { it.createdAt == LIVE_TS_MS })

            // Secondary guard: even if videoUri is cleared while untrimmed survives, landmarkFileUri stem blocks re-import.
            dao.clearSetVideoKeepMetrics(keepId)
            controller.recoverOrphanedLiveSetVideosLocked()
            assertEquals(1, dao.getAllSets().count { it.createdAt == LIVE_TS_MS })
        }

    @Test
    fun `already-cancelled controller scope still releases synchronous claim`() {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) {
            File(tempDir, "settings_cancelled_${System.nanoTime()}.preferences_pb")
        }
        val cancelledScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).apply { cancel() }
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = SettingsRepository(dataStore, InMemoryApiKeyStore()),
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = cancelledScope
        )
        val liveFile = recording("live_set_${LIVE_TS_MS}_bench_press.mp4")
        controller.startBackgroundLiveSetAnalysis(completedBenchSummary(), liveFile)
        assertFalse(LiveRecordingClaims.isClaimed(liveFile.nameWithoutExtension))
    }
}
