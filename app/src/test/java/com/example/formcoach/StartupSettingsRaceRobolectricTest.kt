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
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.StorageStatusSummary
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.NetworkStatusSnapshot
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

/**
 * M_RET1 (PRD Section 12 Retention, REC-6, NFR-5, PRIV-1, GEM-1):
 * Verifies that cold-start background tasks in [FormCoachController] read persisted
 * DataStore settings/thresholds via [SettingsRepository.getAppSettings] / [SettingsRepository.getThresholds]
 * instead of racing against the uninitialized [FormCoachController.appSettingsState] /
 * [FormCoachController.thresholdsState] defaults (rawVideoRetentionDays = 14, uploadPolicy = WIFI_ONLY,
 * nfr5MinFreeStorageGb = 2.0).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartupSettingsRaceRobolectricTest {

    private companion object {
        const val DAY_MS = 86_400_000L
        const val HOUR_MS = 3_600_000L
        const val NOW_MS = 1_797_134_400_000L // 2026-12-12 20:00 PST
    }

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var database: FormCoachDatabase
    private val openScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "startup_race_test_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() {
        openScopes.forEach { it.cancel() }
        openScopes.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
        tempDir.deleteRecursively()
    }

    private fun openFreshSettingsRepository(prefsFile: File): SettingsRepository {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        openScopes += dsScope
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { prefsFile }
        )
        return SettingsRepository(
            dataStore = dataStore,
            apiKeyStore = InMemoryApiKeyStore("AIzaSyFakeKeyForStartupRaceTests000")
        )
    }

    private suspend fun persistSettingsToDisk(
        prefsFile: File,
        settings: ModelAndAppSettings = ModelAndAppSettings(),
        minFreeStorageGb: Double? = null
    ) {
        val writerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val writerStore = PreferenceDataStoreFactory.create(
                scope = writerScope,
                produceFile = { prefsFile }
            )
            val writerRepo = SettingsRepository(
                dataStore = writerStore,
                apiKeyStore = InMemoryApiKeyStore("AIzaSyFakeKeyForStartupRaceTests000")
            )
            writerRepo.updateAppSettings { settings }
            if (minFreeStorageGb != null) {
                writerRepo.updateThreshold("nfr5MinFreeStorageGb", minFreeStorageGb)
            }
            // Ensure values are flushed to disk before closing the writer DataStore.
            assertEquals(settings.rawVideoRetentionDays, writerRepo.getAppSettings().rawVideoRetentionDays)
            assertEquals(settings.uploadPolicy, writerRepo.getAppSettings().uploadPolicy)
            if (minFreeStorageGb != null) {
                assertEquals(minFreeStorageGb, writerRepo.getThresholds().nfr5MinFreeStorageGb, 1e-9)
            }
        } finally {
            writerScope.cancel()
        }
    }

    private suspend fun insertSetWithVideo(
        createdAtMs: Long,
        fileName: String,
        status: String = "analyzed"
    ): Pair<Long, File> {
        val dao = database.dao()
        val sessionId = dao.insertSession(
            SessionEntity(lifterId = 1L, startedAt = createdAtMs, endedAt = createdAtMs)
        )
        val videoFile = File(tempDir, fileName).apply { writeBytes(ByteArray(4096) { 0x42 }) }
        val setId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = LiftType.DEADLIFT.name,
                variant = LiftVariant.CONVENTIONAL.name,
                load = 225.0,
                units = "lb",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "RIGHT",
                framingStatus = "GREEN",
                scalePxPerCm = 5.0,
                videoUri = videoFile.absolutePath,
                landmarkFileUri = null,
                videoDurationMs = 25_000L,
                trimmedStartMs = 0L,
                trimmedEndMs = 25_000L,
                recordingFps = 30,
                poseFpsStatsJson = "{}",
                status = status,
                createdAt = createdAtMs
            )
        )
        return setId to videoFile
    }

    private fun newColdStartScope(): CoroutineScope {
        // Dispatchers.Main (not immediate) leaves the Robolectric main looper un-pumped while
        // init's Dispatchers.IO block executes, reproducing the real Android cold-start window
        // before StateFlow.stateIn delivers DataStore's first emission.
        return CoroutineScope(SupervisorJob() + Dispatchers.Main).also { openScopes += it }
    }

    @Test
    fun `M_RET1 cold start with Keep Forever retention preserves videos older than 14 days`() = runBlocking {
        val prefsFile = File(tempDir, "keep_forever_settings.preferences_pb")
        persistSettingsToDisk(
            prefsFile = prefsFile,
            settings = ModelAndAppSettings(
                rawVideoRetentionDays = 0,
                retainUntrimmedRecordingHours = 24 * 30,
                retainUntrimmedRecordingHoursUserSelected = true
            )
        )
        // Reproduces Nov 28 sets 78/79 crossing 14 days old when rawVideoRetentionDays = 0 is saved.
        val (oldSetId, oldTrimmedFile) = insertSetWithVideo(
            createdAtMs = NOW_MS - 15L * DAY_MS,
            fileName = "live_set_old_deadlift_trimmed.mp4"
        )
        val untrimmedBesideOld = File(tempDir, "live_set_old_deadlift.mp4").apply {
            writeBytes(ByteArray(4096) { 0x24 })
        }

        val coldRepo = openFreshSettingsRepository(prefsFile)
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = coldRepo,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = newColdStartScope()
        )

        val storageStatus = withTimeout(5_000L) {
            controller.storageStatusState.first { it != StorageStatusSummary() }
        }

        assertEquals(0, storageStatus.deletedExpiredSetVideosCount)
        assertEquals(0, storageStatus.deletedUntrimmedRecordingsCount)
        assertTrue("15-day-old trimmed video must remain on disk when Keep Forever is persisted", oldTrimmedFile.exists())
        assertTrue("REC-6 untrimmed recording within persisted 30d window must remain on disk", untrimmedBesideOld.exists())
        assertEquals(
            oldTrimmedFile.absolutePath,
            database.dao().getSetById(oldSetId)?.videoUri
        )
    }

    @Test
    fun `M_RET1 cold start enforces persisted 30-day retention instead of default 14 days`() = runBlocking {
        val prefsFile = File(tempDir, "thirty_day_settings.preferences_pb")
        persistSettingsToDisk(
            prefsFile = prefsFile,
            settings = ModelAndAppSettings(rawVideoRetentionDays = 30)
        )
        val (keptSetId, keptFile) = insertSetWithVideo(
            createdAtMs = NOW_MS - 20L * DAY_MS,
            fileName = "live_set_20d_deadlift_trimmed.mp4"
        )
        val (expiredSetId, expiredFile) = insertSetWithVideo(
            createdAtMs = NOW_MS - 35L * DAY_MS,
            fileName = "live_set_35d_deadlift_trimmed.mp4"
        )

        val coldRepo = openFreshSettingsRepository(prefsFile)
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = coldRepo,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = newColdStartScope()
        )

        val storageStatus = withTimeout(5_000L) {
            controller.storageStatusState.first { it != StorageStatusSummary() }
        }

        assertEquals(1, storageStatus.deletedExpiredSetVideosCount)
        assertTrue("20-day-old video must be kept under persisted 30-day retention", keptFile.exists())
        assertEquals(keptFile.absolutePath, database.dao().getSetById(keptSetId)?.videoUri)
        assertFalse("35-day-old video must still be deleted under persisted 30-day retention", expiredFile.exists())
        assertNull(database.dao().getSetById(expiredSetId)?.videoUri)
    }

    @Test
    fun `M_RET1 NFR-5 cold start evaluates low-storage warning using persisted threshold`() = runBlocking {
        val prefsFile = File(tempDir, "nfr5_threshold_settings.preferences_pb")
        persistSettingsToDisk(
            prefsFile = prefsFile,
            settings = ModelAndAppSettings(rawVideoRetentionDays = 0),
            minFreeStorageGb = 1_000_000.0
        )

        val coldRepo = openFreshSettingsRepository(prefsFile)
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = coldRepo,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = newColdStartScope()
        )

        val storageStatus = withTimeout(5_000L) {
            controller.storageStatusState.first { it != StorageStatusSummary() }
        }

        assertTrue(
            "Low-storage warning must use persisted nfr5MinFreeStorageGb (1_000_000 GB), not default 2.0 GB",
            storageStatus.isLowStorageWarning
        )
    }

    // M_PLT8B: use a stored video above the old startup backfill cutoff, a configured key,
    // and live recording names so the real history-repair path also runs.
    private suspend fun savedSquat(repo: SettingsRepository, queued: Boolean, sequence: Int): Long {
        val created = NOW_MS - HOUR_MS + sequence
        val video = File(tempDir, "live_set_${created}_back_squat.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3)
        val bundle = OfflinePosePass(context = context, database = database, settingsRepository = repo,
            clock = FakeClock(created)).processRecordedSet(
            SetProcessingRequest(
                liftType = spec.liftType, rawVideoFile = video,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(spec),
                queueForGeminiIfDeferred = queued, runGeminiDebrief = false,
                appSettings = ModelAndAppSettings(uploadPolicy = UploadPolicy.WIFI_ONLY)
            )
        )
        val set = database.dao().getSetById(bundle.setId)!!
        File(set.videoUri!!).appendBytes(ByteArray(48_000))
        assertEquals(if (queued) "queued" else "rules_only", set.status)
        return bundle.setId
    }

    @Test
    fun `PLT-7 GEM-1 startup never backfills recent local or failed reports even with a key on wifi`() = runBlocking {
        val repo = openFreshSettingsRepository(File(tempDir, "recent.preferences_pb"))
        val local = savedSquat(repo, queued = false, sequence = 1)
        val failed = savedSquat(repo, queued = false, sequence = 2)
        val dao = database.dao()
        val reason = "SocketTimeoutException: timeout"
        dao.insertCoachReport(dao.getLatestReportForSet(failed)!!.copy(id = 0L,
            createdAt = NOW_MS - 1, schemaFailedRawOutput = reason))
        val client = FakeGeminiClient()
        val controller = FormCoachController(context, database, repo, geminiClient = client,
            networkStatusProvider = FakeNetworkStatusProvider(), clock = FakeClock(NOW_MS), scope = newColdStartScope())
        repeat(2) { controller.reconcileAndRepairRealWorkoutHistory() }
        assertEquals(0, client.callCount)
        assertEquals(0, client.plateLocatorCallCount)
        assertEquals(reason, dao.getUnresolvedAiReviewFailureForSet(failed))
        assertEquals("rules_only", dao.getSetById(local)!!.status)
        assertTrue(dao.getQueuedSets().isEmpty())
        assertEquals(0, controller.drainQueuedSetsIfEligible())
        // Explicit user retry remains available, and resolves the failure.
        val pass = OfflinePosePass(context = context, database = database, geminiClient = client,
            settingsRepository = repo, clock = FakeClock(NOW_MS + 1))
        assertEquals("deep", pass.reanalyzeExistingSet(failed, DebriefMode.DEEP)!!.mode)
        assertEquals(listOf(failed), client.recordedRequests.map { it.setId })
        assertNull(dao.getUnresolvedAiReviewFailureForSet(failed))
    }

    @Test
    fun `GEM-1 PRIV-1 startup repair keeps actual queue until eligible and drains it only once`() = runBlocking {
        val repo = openFreshSettingsRepository(File(tempDir, "queue.preferences_pb"))
        repo.updateAppSettings { it.copy(uploadPolicy = UploadPolicy.WIFI_ONLY) }
        val queued = savedSquat(repo, queued = true, sequence = 1)
        val local = savedSquat(repo, queued = false, sequence = 2)
        val client = FakeGeminiClient()
        val network = FakeNetworkStatusProvider(NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = false))
        val controller = FormCoachController(context, database, repo, geminiClient = client,
            networkStatusProvider = network, clock = FakeClock(NOW_MS), scope = newColdStartScope())
        val dao = database.dao()
        // An old unpinned label exercises the startup variation-repair pass as well as re-segmentation.
        dao.updateSetVariant(queued, LiftVariant.LOW_BAR.name, userSelected = false)
        val before = dao.getRepsForSet(queued)
        controller.reconcileAndRepairRealWorkoutHistory()
        assertEquals(LiftVariant.LOW_BAR.name, dao.getSetById(queued)!!.variant)
        assertEquals(listOf(queued), dao.getQueuedSets().map { it.id })
        assertEquals(before, dao.getRepsForSet(queued))
        assertEquals(0, controller.drainQueuedSetsIfEligible())
        assertEquals(0, client.callCount)
        network.update(hasInternet = true, isUnmeteredWifi = true)
        assertEquals(1, controller.drainQueuedSetsIfEligible())
        assertEquals(0, controller.drainQueuedSetsIfEligible())
        controller.reconcileAndRepairRealWorkoutHistory()
        assertEquals(listOf(queued), client.recordedRequests.map { it.setId })
        assertEquals("analyzed", dao.getSetById(queued)!!.status)
        assertEquals("rules_only", dao.getSetById(local)!!.status)
    }

    @Test
    fun `M_RET1 PRIV-1 GEM-1 cold start drainQueuedSetsIfEligible honors persisted ASK_EVERY_TIME upload policy`() = runBlocking {
        val prefsFile = File(tempDir, "ask_every_time_settings.preferences_pb")
        val offlineNet = FakeNetworkStatusProvider(
            NetworkStatusSnapshot(hasInternet = false, isUnmeteredWifi = false)
        )
        val setupRepo = openFreshSettingsRepository(prefsFile)
        setupRepo.updateAppSettings {
            it.copy(
                rawVideoRetentionDays = 0,
                uploadPolicy = UploadPolicy.ASK_EVERY_TIME
            )
        }
        val rawVideo = File(tempDir, "live_set_queued_squat.mp4").apply { writeBytes(ByteArray(8192) { 0x11 }) }
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                repCount = 3,
                fps = 30
            )
        )
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = FakeGeminiClient(),
            settingsRepository = setupRepo,
            networkStatusProvider = offlineNet,
            clock = FakeClock(NOW_MS - 1L * HOUR_MS)
        )
        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = rawVideo,
                preRecordedFrames = frames,
                appSettings = ModelAndAppSettings(
                    rawVideoRetentionDays = 0,
                    uploadPolicy = UploadPolicy.WIFI_ONLY
                ),
                debriefMode = DebriefMode.DEEP,
                runGeminiDebrief = true
            )
        )
        val savedQueued = database.dao().getSetById(bundle.setId)!!
        assertEquals("queued", savedQueued.status)
        assertNotNull(savedQueued.landmarkFileUri)

        // Close setup DataStore scope and open a fresh DataStore for a true cold start on Wi-Fi.
        openScopes.forEach { it.cancel() }
        openScopes.clear()

        val coldRepo = openFreshSettingsRepository(prefsFile)
        val onlineWifiNet = FakeNetworkStatusProvider(
            NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = true)
        )
        val gemini = FakeGeminiClient()
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = coldRepo,
            geminiClient = gemini,
            networkStatusProvider = onlineWifiNet,
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(NOW_MS),
            scope = newColdStartScope()
        )

        // Immediately invoke drain before appSettingsState's main-looper StateFlow has emitted.
        val drained = controller.drainQueuedSetsIfEligible()

        assertEquals(0, drained)
        assertEquals(0, gemini.callCount)
        assertEquals("queued", database.dao().getSetById(bundle.setId)?.status)
    }
}
