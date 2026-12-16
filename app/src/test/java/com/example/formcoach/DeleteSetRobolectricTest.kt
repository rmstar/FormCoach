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
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.StorageRetentionManager
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.db.SnippetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.NetworkStatusSnapshot
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
 * M_DEL1 (REC-6, REC-2, REC-3, GEM-8). Owner report 2026-12-14: a press set deleted from History came back by
 * itself as a new set and was sent to the AI review, and billed, a second time.
 *
 * Delete removed the trimmed clip and left the untrimmed recording the app keeps beside it for 24 hours (REC-6).
 * The import of unsaved recordings (REC-2) then took that recording for a set that had never been saved.
 *
 * The first test drives the real path end to end: a live set saved by the controller, History's delete, then
 * the same import the app runs at launch and on every return to Home or History.
 *
 * M_DEL1B (Section 12 Retention, REC-6, REC-2, GEM-8): the same hole had other ways in. "Delete Video from Phone"
 * and the retention sweep deleted the clip and left the untrimmed recording, and the copy of a clip made for
 * upload looked like a recording to the import. Each has a test below.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeleteSetRobolectricTest {

    private companion object {
        const val NOW_MS = 1_797_321_000_000L
        const val DELETED_SET_RECORDED_AT_MS = 1_797_320_405_965L
        const val UNSAVED_RECORDING_AT_MS = 1_797_320_900_000L

        /** The import ignores files of 32 KB or less; a real recording is far larger. */
        const val RECORDING_BYTES = 40_000
    }

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var setsDir: File
    private lateinit var database: FormCoachDatabase
    private val openScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "delete_set_test_${System.nanoTime()}").apply { mkdirs() }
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
        openScopes.forEach { it.cancel() }
        openScopes.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
        tempDir.deleteRecursively()
        setsDir.deleteRecursively()
    }

    private fun newController(gemini: FakeGeminiClient): FormCoachController {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) {
            File(tempDir, "settings_${System.nanoTime()}.preferences_pb")
        }
        // A key and unmetered Wi-Fi: nothing in the settings stops an AI review from being requested.
        val settingsRepo = SettingsRepository(dataStore, InMemoryApiKeyStore("AIzaSyFakeKeyForDeleteSetTests00000000"))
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

    /** A live press set saved the way the app saves one; returns the set id and its untrimmed recording. */
    private suspend fun saveLiveSet(controller: FormCoachController, recordedAtMs: Long): Pair<Long, File> {
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.STRICT_PRESS, repCount = 3)
        )
        val liveSession = LiveCoachingSession(
            liftType = LiftType.OVERHEAD_PRESS,
            variant = LiftVariant.STRICT_PRESS,
            profileHeightCm = 175.0
        )
        frames.forEach { liveSession.processFrame(it) }
        val liveSummary = liveSession.triggerManualEndSet(frames.last().timestampMs)
        val fullRecording = recording("live_set_${recordedAtMs}_overhead_press.mp4")
        val bundle = controller.executeSetAnalysisFromLiveSummary(liveSummary = liveSummary, rawVideoFile = fullRecording)
        return bundle.setId to fullRecording
    }

    private fun recording(name: String): File =
        File(setsDir, name).apply { writeBytes(ByteArray(RECORDING_BYTES) { 0x11 }) }

    private fun smallFile(name: String): File = File(setsDir, name).apply { writeBytes(ByteArray(512) { 0x22 }) }

    private suspend fun awaitTrue(what: String, timeoutMs: Long = 20_000L, condition: suspend () -> Boolean) {
        var waitedMs = 0L
        while (!condition()) {
            assertTrue("Timed out waiting until $what", waitedMs < timeoutMs)
            delay(50L)
            waitedMs += 50L
        }
    }

    /** Runs the import of unsaved recordings until it has imported [unsavedRecordedAtMs], proving that it ran. */
    private suspend fun runImportOfUnsavedRecordings(controller: FormCoachController, unsavedRecordedAtMs: Long) {
        awaitTrue("the import of unsaved recordings has imported the recording planted for it") {
            controller.reconcileAndRepairRealWorkoutHistory()
            database.dao().getAllSets().any { it.createdAt == unsavedRecordedAtMs }
        }
    }

    private suspend fun insertSet(createdAtMs: Long, clip: File?, landmarks: File?, uploadProxy: File? = null): Long {
        val dao = database.dao()
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = createdAtMs, endedAt = createdAtMs))
        return dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = LiftType.BENCH_PRESS.name,
                variant = LiftVariant.CLOSE_GRIP_BENCH.name,
                load = 135.0,
                units = "lb",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "RIGHT",
                framingStatus = "GREEN",
                scalePxPerCm = 3.0,
                videoUri = clip?.absolutePath,
                proxyVideoUri = uploadProxy?.absolutePath,
                landmarkFileUri = landmarks?.absolutePath,
                videoDurationMs = 20_000L,
                trimmedStartMs = 0L,
                trimmedEndMs = 20_000L,
                recordingFps = 30,
                poseFpsStatsJson = "{}",
                status = "analyzed",
                createdAt = createdAtMs
            )
        )
    }

    private suspend fun insertReviewWithSnippets(setId: Long, createdAtMs: Long, snippetFiles: List<File>): Long {
        val dao = database.dao()
        val reportId = dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = "gemini-4-carbon",
                mode = "deep",
                requestTokenEstimate = 100,
                promptTokenCount = 100,
                candidatesTokenCount = 50,
                latencyMs = 1000L,
                rawJson = "{}",
                summary = "A review.",
                issuesJson = "[]",
                positivesJson = "[]",
                nextSetFocus = "",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = createdAtMs
            )
        )
        dao.insertSnippets(
            snippetFiles.mapIndexed { idx, file ->
                SnippetEntity(
                    reportId = reportId,
                    issueFaultId = "BP-${idx + 1}",
                    repIndicesJson = "[1]",
                    startTsRawMs = 1000L * idx,
                    endTsRawMs = 1000L * idx + 900L,
                    fileUri = file.absolutePath,
                    overlayConfigJson = "{}"
                )
            }
        )
        return reportId
    }

    @Test
    fun `REC-6 REC-2 GEM-8 a deleted live set is not imported again and not reviewed again`() = runBlocking {
        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        val dao = database.dao()

        // 1. A live set, saved the way the app saves one: the recording is kept beside the trimmed clip (REC-6).
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.STRICT_PRESS, repCount = 3)
        )
        val liveSession = LiveCoachingSession(
            liftType = LiftType.OVERHEAD_PRESS,
            variant = LiftVariant.STRICT_PRESS,
            profileHeightCm = 175.0
        )
        frames.forEach { liveSession.processFrame(it) }
        val liveSummary = liveSession.triggerManualEndSet(frames.last().timestampMs)
        val fullRecording = recording("live_set_${DELETED_SET_RECORDED_AT_MS}_overhead_press.mp4")

        val bundle = controller.executeSetAnalysisFromLiveSummary(liveSummary = liveSummary, rawVideoFile = fullRecording)

        val saved = dao.getSetById(bundle.setId)
        assertNotNull("the live set is saved", saved)
        val clip = File(saved!!.videoUri!!)
        val landmarks = File(saved.landmarkFileUri!!)
        assertEquals("live_set_${DELETED_SET_RECORDED_AT_MS}_overhead_press_trimmed.mp4", clip.name)
        assertTrue("the trimmed clip is stored", clip.exists())
        assertTrue("the tracking file is stored", landmarks.exists())
        assertTrue("REC-6: the full recording is kept beside the clip", fullRecording.exists())
        assertEquals("the set was sent to the AI review once", 1, gemini.callCount)
        assertEquals(1, dao.getAllSets().size)

        // 2. History's delete.
        controller.deleteSet(bundle.setId)
        awaitTrue("the set is gone from the database") { dao.getSetById(bundle.setId) == null }

        assertFalse("the clip is deleted", clip.exists())
        assertFalse("the tracking file is deleted", landmarks.exists())
        assertFalse("REC-6: the full recording is deleted with the set", fullRecording.exists())

        // 3. The import of unsaved recordings. A recording that really was never saved is planted beside it, so
        //    the test knows the import ran and still does its job.
        recording("live_set_${UNSAVED_RECORDING_AT_MS}_deadlift.mp4")
        runImportOfUnsavedRecordings(controller, UNSAVED_RECORDING_AT_MS)

        val setsAfter = dao.getAllSets()
        assertEquals(
            "only the recording that was never saved becomes a set; the deleted set stays deleted",
            listOf(UNSAVED_RECORDING_AT_MS),
            setsAfter.map { it.createdAt }
        )
        assertEquals(LiftType.DEADLIFT.name, setsAfter.single().lift)
        assertEquals(
            "one more AI review, for the recording that was never saved; none for the deleted set",
            2,
            gemini.callCount
        )
        assertTrue(
            "no file of the deleted set is left in the sets folder",
            setsDir.listFiles().orEmpty().none { it.name.contains(DELETED_SET_RECORDED_AT_MS.toString()) }
        )
    }

    @Test
    fun `REC-6 deleting a set deletes the snippet clips of every review of it`() = runBlocking {
        val controller = newController(FakeGeminiClient())
        val dao = database.dao()
        val clip = smallFile("live_set_1797000000000_bench_press_trimmed.mp4")
        val uploadProxy = smallFile("live_set_1797000000000_bench_press_trimmed_upload_proxy.mp4")
        val landmarks = smallFile("live_set_1797000000000_bench_press_landmarks.json")
        val snippet1 = smallFile("live_set_1797000000000_bench_press_trimmed_snippet_1.mp4")
        val snippet2 = smallFile("live_set_1797000000000_bench_press_trimmed_snippet_2.mp4")
        val snippet3 = smallFile("live_set_1797000000000_bench_press_trimmed_snippet_3.mp4")
        val setId = insertSet(createdAtMs = 1_797_000_000_000L, clip = clip, landmarks = landmarks, uploadProxy = uploadProxy)
        // The first review cut three clips; the review that was run again later cut two, under the same names.
        insertReviewWithSnippets(setId, createdAtMs = 1_797_000_100_000L, snippetFiles = listOf(snippet1, snippet2, snippet3))
        insertReviewWithSnippets(setId, createdAtMs = 1_797_000_200_000L, snippetFiles = listOf(snippet1, snippet2))
        // A set that has nothing to do with it keeps everything.
        val otherClip = smallFile("live_set_1797000500000_deadlift_trimmed.mp4")
        val otherSnippet = smallFile("live_set_1797000500000_deadlift_trimmed_snippet_1.mp4")
        val otherSetId = insertSet(createdAtMs = 1_797_000_500_000L, clip = otherClip, landmarks = null)
        insertReviewWithSnippets(otherSetId, createdAtMs = 1_797_000_600_000L, snippetFiles = listOf(otherSnippet))

        controller.deleteSet(setId)
        awaitTrue("the set is gone from the database") { dao.getSetById(setId) == null }

        assertFalse(clip.exists())
        assertFalse("the copy made for upload is deleted", uploadProxy.exists())
        assertFalse(landmarks.exists())
        assertFalse("a clip of the latest review is deleted", snippet1.exists())
        assertFalse("a clip of the latest review is deleted", snippet2.exists())
        assertFalse("a clip only the earlier review has is deleted too", snippet3.exists())
        assertNotNull("the other set is untouched", dao.getSetById(otherSetId))
        assertTrue(otherClip.exists())
        assertTrue(otherSnippet.exists())
        assertEquals(listOf(otherSnippet.absolutePath), dao.getSnippetFileUrisForSet(otherSetId))
    }

    @Test
    fun `REC-6 a file another set still uses is kept, and goes when the last set using it is deleted`() = runBlocking {
        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        val dao = database.dao()
        // One recording saved as two sets (on the owner's phone: the Nov 29 3:06 PM bench set). Recorded a few
        // hours before the test's clock, so the retention sweep at start-up has nothing to delete here.
        val recordedAtMs = NOW_MS - 6L * 3_600_000L
        val clip = smallFile("live_set_${recordedAtMs}_bench_press_trimmed.mp4")
        val landmarks = smallFile("live_set_${recordedAtMs}_bench_press_landmarks.json")
        val snippet = smallFile("live_set_${recordedAtMs}_bench_press_trimmed_snippet_1.mp4")
        val fullRecording = recording("live_set_${recordedAtMs}_bench_press.mp4")
        val firstId = insertSet(createdAtMs = recordedAtMs, clip = clip, landmarks = landmarks)
        val secondId = insertSet(createdAtMs = recordedAtMs, clip = clip, landmarks = landmarks)
        insertReviewWithSnippets(firstId, createdAtMs = recordedAtMs + 60_000L, snippetFiles = listOf(snippet))
        insertReviewWithSnippets(secondId, createdAtMs = recordedAtMs + 120_000L, snippetFiles = listOf(snippet))

        controller.deleteSet(secondId)
        awaitTrue("the second copy is gone from the database") { dao.getSetById(secondId) == null }

        assertNotNull("the first copy is still there", dao.getSetById(firstId))
        assertTrue("the clip the first copy uses is kept", clip.exists())
        assertTrue("the tracking file the first copy uses is kept", landmarks.exists())
        assertTrue("the snippet clip the first copy uses is kept", snippet.exists())
        assertTrue("the full recording beside the first copy's clip is kept", fullRecording.exists())

        // The kept recording still belongs to the first copy: the import must not make a third set of it.
        recording("live_set_${UNSAVED_RECORDING_AT_MS}_deadlift.mp4")
        runImportOfUnsavedRecordings(controller, UNSAVED_RECORDING_AT_MS)
        assertEquals(
            setOf(recordedAtMs, UNSAVED_RECORDING_AT_MS),
            dao.getAllSets().map { it.createdAt }.toSet()
        )
        assertEquals(2, dao.getAllSets().size)

        controller.deleteSet(firstId)
        awaitTrue("the first copy is gone from the database") { dao.getSetById(firstId) == null }

        assertFalse(clip.exists())
        assertFalse(landmarks.exists())
        assertFalse(snippet.exists())
        assertFalse("with no set left using it, the full recording is deleted", fullRecording.exists())
    }

    @Test
    fun `REC-2 every file is deleted while the set is still in the database`() = runBlocking {
        val retention = StorageRetentionManager(context, database, FakeClock(NOW_MS))
        val dao = database.dao()
        val clip = smallFile("live_set_1797320000000_deadlift_trimmed.mp4")
        val landmarks = smallFile("live_set_1797320000000_deadlift_landmarks.json")
        val snippet = smallFile("live_set_1797320000000_deadlift_trimmed_snippet_1.mp4")
        val fullRecording = recording("live_set_1797320000000_deadlift.mp4")
        val setId = insertSet(createdAtMs = 1_797_320_000_000L, clip = clip, landmarks = landmarks)
        // Two reviews pointing at one snippet clip: it is deleted once.
        insertReviewWithSnippets(setId, createdAtMs = 1_797_320_100_000L, snippetFiles = listOf(snippet))
        insertReviewWithSnippets(setId, createdAtMs = 1_797_320_200_000L, snippetFiles = listOf(snippet))
        val setWasThereWhenDeleted = mutableListOf<Pair<String, Boolean>>()

        // The import of unsaved recordings reads the sets first and the folder second. A recording that is
        // deleted before its set can therefore never be seen without a set.
        retention.deleteSetWithStoredFiles(setId) { file ->
            setWasThereWhenDeleted += file.name to (runBlocking { dao.getSetById(setId) } != null)
            file.delete()
        }

        assertEquals(
            setOf(clip.name to true, landmarks.name to true, fullRecording.name to true, snippet.name to true),
            setWasThereWhenDeleted.toSet()
        )
        assertEquals("each file is deleted once", 4, setWasThereWhenDeleted.size)
        assertNull(dao.getSetById(setId))
        assertTrue(listOf(clip, landmarks, snippet, fullRecording).none { it.exists() })
    }

    @Test
    fun `REC-6 deleting a set whose video was already cleared, or a set that is not there, does nothing else`() = runBlocking {
        val retention = StorageRetentionManager(context, database, FakeClock(NOW_MS))
        val dao = database.dao()
        val keptClip = smallFile("live_set_1797000900000_back_squat_trimmed.mp4")
        val keptSetId = insertSet(createdAtMs = 1_797_000_900_000L, clip = keptClip, landmarks = null)
        // Retention has already cleared this set's video; only its numbers are left.
        val clearedSetId = insertSet(createdAtMs = 1_790_000_000_000L, clip = null, landmarks = null)

        retention.deleteSetWithStoredFiles(clearedSetId)
        retention.deleteSetWithStoredFiles(987_654L)

        assertNull(dao.getSetById(clearedSetId))
        assertNotNull(dao.getSetById(keptSetId))
        assertTrue(keptClip.exists())
        assertEquals(
            listOf(keptClip.absolutePath),
            StorageRetentionManager.storedFilesOf(dao.getSetById(keptSetId)!!).filter { it.exists() }.map { it.absolutePath }
        )
    }

    @Test
    fun `M_DEL1B Delete Video from Phone removes the untrimmed recording and the set is not saved a second time`() = runBlocking {
        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        val dao = database.dao()
        val (setId, fullRecording) = saveLiveSet(controller, DELETED_SET_RECORDED_AT_MS)
        val saved = dao.getSetById(setId)!!
        val clip = File(saved.videoUri!!)
        val landmarks = File(saved.landmarkFileUri!!)
        assertTrue(clip.exists())
        assertTrue("REC-6: the full recording is kept beside the clip", fullRecording.exists())
        assertEquals(1, gemini.callCount)
        val repsBefore = dao.getRepsForSet(setId).size
        assertTrue(repsBefore > 0)

        // The set review's "Delete Video from Phone". The review of a set that was just recorded is already open
        // and fully loaded, so nothing else is writing the review state while the video is deleted.
        assertEquals(setId, controller.reviewDetailState.value.setEntity?.id)
        controller.deleteCurrentSetVideoKeepMetrics()
        awaitTrue("the set no longer points at a video") { dao.getSetById(setId)?.videoUri == null }

        assertFalse("the clip is deleted", clip.exists())
        assertFalse("the full recording is deleted too: no copy of the video stays on the phone", fullRecording.exists())
        assertTrue("the tracking file is kept", landmarks.exists())
        assertEquals("the set's numbers are kept", repsBefore, dao.getRepsForSet(setId).size)
        awaitTrue("the open review shows the video as deleted") { controller.reviewDetailState.value.setEntity?.videoUri == null }

        // The import of unsaved recordings, with a recording that really was never saved planted beside it
        recording("live_set_${UNSAVED_RECORDING_AT_MS}_deadlift.mp4")
        runImportOfUnsavedRecordings(controller, UNSAVED_RECORDING_AT_MS)

        assertEquals(
            "the set whose video was deleted is not saved a second time",
            setOf(setId to DELETED_SET_RECORDED_AT_MS),
            dao.getAllSets().filter { it.createdAt != UNSAVED_RECORDING_AT_MS }.map { it.id to it.createdAt }.toSet()
        )
        assertEquals(2, dao.getAllSets().size)
        assertEquals("one more AI review, for the recording that was never saved", 2, gemini.callCount)
        assertNull("the video stays deleted", dao.getSetById(setId)?.videoUri)
    }

    @Test
    fun `M_DEL1B the retention sweep removes the untrimmed recording with an expired clip and the set is not saved a second time`() = runBlocking {
        val dao = database.dao()
        val dayMs = 86_400_000L
        val hourMs = 3_600_000L
        // Past the 14 days: the app was not opened between a day and two weeks after the set, so the recording
        // kept for 24 hours is still on disk when the clip expires.
        val expiredAt = NOW_MS - 20L * dayMs
        val expiredClip = smallFile("live_set_${expiredAt}_deadlift_trimmed.mp4")
        val expiredRecording = recording("live_set_${expiredAt}_deadlift.mp4")
        val expiredLandmarks = smallFile("live_set_${expiredAt}_deadlift_landmarks.json")
        val expiredSnippet = smallFile("live_set_${expiredAt}_deadlift_trimmed_snippet_1.mp4")
        val expiredId = insertSet(createdAtMs = expiredAt, clip = expiredClip, landmarks = expiredLandmarks)
        insertReviewWithSnippets(expiredId, createdAtMs = expiredAt + 60_000L, snippetFiles = listOf(expiredSnippet))
        // Two days old: inside the 14 days, past the 24 hours
        val twoDaysAt = NOW_MS - 2L * dayMs
        val twoDaysClip = smallFile("live_set_${twoDaysAt}_deadlift_trimmed.mp4")
        val twoDaysRecording = recording("live_set_${twoDaysAt}_deadlift.mp4")
        val twoDaysId = insertSet(createdAtMs = twoDaysAt, clip = twoDaysClip, landmarks = null)
        // Two hours old: inside both
        val freshAt = NOW_MS - 2L * hourMs
        val freshClip = smallFile("live_set_${freshAt}_deadlift_trimmed.mp4")
        val freshRecording = recording("live_set_${freshAt}_deadlift.mp4")
        val freshId = insertSet(createdAtMs = freshAt, clip = freshClip, landmarks = null)

        val status = StorageRetentionManager(context, database, FakeClock(NOW_MS)).enforceRetentionAndEvaluateStorage(
            ModelAndAppSettings(rawVideoRetentionDays = 14)
        )

        assertEquals(1, status.deletedExpiredSetVideosCount)
        assertFalse("the expired clip is deleted", expiredClip.exists())
        assertFalse("its untrimmed recording is deleted with it", expiredRecording.exists())
        assertNull(dao.getSetById(expiredId)?.videoUri)
        assertTrue("the tracking file is kept", expiredLandmarks.exists())
        assertTrue("snippet clips are kept (Section 12)", expiredSnippet.exists())
        assertEquals("REC-6: past 24 hours the recording goes and the clip stays", 1, status.deletedUntrimmedRecordingsCount)
        assertTrue(twoDaysClip.exists())
        assertFalse(twoDaysRecording.exists())
        assertEquals(twoDaysClip.absolutePath, dao.getSetById(twoDaysId)?.videoUri)
        assertTrue(freshClip.exists())
        assertTrue("REC-6: inside 24 hours the recording is kept", freshRecording.exists())
        assertEquals(freshClip.absolutePath, dao.getSetById(freshId)?.videoUri)

        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        recording("live_set_${UNSAVED_RECORDING_AT_MS}_deadlift.mp4")
        runImportOfUnsavedRecordings(controller, UNSAVED_RECORDING_AT_MS)

        assertEquals(
            "no set is saved a second time from a recording the sweep left behind",
            setOf(expiredAt, twoDaysAt, freshAt, UNSAVED_RECORDING_AT_MS),
            dao.getAllSets().map { it.createdAt }.toSet()
        )
        assertEquals(4, dao.getAllSets().size)
        assertEquals("the only AI review is for the recording that was never saved", 1, gemini.callCount)
    }

    @Test
    fun `M_DEL1B the copy of a clip made for upload is never taken for an unsaved recording`() = runBlocking {
        val gemini = FakeGeminiClient()
        val controller = newController(gemini)
        val dao = database.dao()
        val recordedAtMs = NOW_MS - 3L * 3_600_000L
        val clip = smallFile("live_set_${recordedAtMs}_bench_press_trimmed.mp4")
        // As large as a real upload copy: the import ignores files of 32 KB or less
        val uploadCopy = recording("live_set_${recordedAtMs}_bench_press_trimmed${VideoProcessor.UPLOAD_PROXY_SUFFIX}.mp4")
        val setId = insertSet(createdAtMs = recordedAtMs, clip = clip, landmarks = null, uploadProxy = uploadCopy)
        // An upload copy whose set is gone is not a recording either
        val strayUploadCopy = recording("live_set_${recordedAtMs - 600_000L}_deadlift_trimmed${VideoProcessor.UPLOAD_PROXY_SUFFIX}.mp4")

        recording("live_set_${UNSAVED_RECORDING_AT_MS}_deadlift.mp4")
        runImportOfUnsavedRecordings(controller, UNSAVED_RECORDING_AT_MS)

        assertEquals(setOf(recordedAtMs, UNSAVED_RECORDING_AT_MS), dao.getAllSets().map { it.createdAt }.toSet())
        assertEquals("no set is made of an upload copy", 2, dao.getAllSets().size)
        assertEquals("the only AI review is for the recording that was never saved", 1, gemini.callCount)
        assertTrue(uploadCopy.exists())
        assertTrue(strayUploadCopy.exists())
        assertEquals(uploadCopy.absolutePath, dao.getSetById(setId)?.proxyVideoUri)

        // The rule itself, file by file
        val saved = setOf("live_set_100_squat")
        fun file(name: String, bytes: Int = RECORDING_BYTES) = File(tempDir, name).apply { writeBytes(ByteArray(bytes) { 0x33 }) }
        assertTrue("a recording no set was saved from", StorageRetentionManager.isRecordingWithNoSet(file("live_set_200_squat.mp4"), saved))
        assertFalse("a recording a set was saved from", StorageRetentionManager.isRecordingWithNoSet(file("live_set_100_squat.mp4"), saved))
        assertFalse("a trimmed clip", StorageRetentionManager.isRecordingWithNoSet(file("live_set_200_squat_trimmed.mp4"), saved))
        assertFalse("a snippet clip", StorageRetentionManager.isRecordingWithNoSet(file("live_set_200_squat_snippet_1.mp4"), saved))
        assertFalse("a snippet of a trimmed clip", StorageRetentionManager.isRecordingWithNoSet(file("live_set_200_squat_trimmed_snippet_2.mp4"), saved))
        assertFalse("an upload copy", StorageRetentionManager.isRecordingWithNoSet(file("live_set_200_squat_trimmed_upload_proxy.mp4"), saved))
        assertFalse("a placeholder", StorageRetentionManager.isRecordingWithNoSet(file("live_set_300_squat.mp4", bytes = 32_768), saved))
        assertTrue("just over the placeholder size", StorageRetentionManager.isRecordingWithNoSet(file("live_set_301_squat.mp4", bytes = 32_769), saved))
        assertFalse("a tracking file", StorageRetentionManager.isRecordingWithNoSet(file("live_set_200_squat_landmarks.json"), saved))
        assertFalse("not a live recording", StorageRetentionManager.isRecordingWithNoSet(file("set_200_squat.mp4"), saved))
        assertFalse("a folder", StorageRetentionManager.isRecordingWithNoSet(tempDir, saved))
        assertEquals("live_set_100_squat", StorageRetentionManager.recordingNameOf("/x/live_set_100_squat_trimmed.mp4"))
        assertEquals("live_set_100_squat", StorageRetentionManager.recordingNameOf("/x/live_set_100_squat.mp4"))
        assertNull(StorageRetentionManager.recordingNameOf(null))
        assertNull(StorageRetentionManager.recordingNameOf(""))
    }

    @Test
    fun `M_DEL1B deleting only the video deletes the files before the row is changed and keeps a file another set uses`() = runBlocking {
        val retention = StorageRetentionManager(context, database, FakeClock(NOW_MS))
        val dao = database.dao()
        val recordedAtMs = NOW_MS - 6L * 3_600_000L
        // One recording saved as two sets
        val clip = smallFile("live_set_${recordedAtMs}_bench_press_trimmed.mp4")
        val fullRecording = recording("live_set_${recordedAtMs}_bench_press.mp4")
        val landmarks = smallFile("live_set_${recordedAtMs}_bench_press_landmarks.json")
        val firstId = insertSet(createdAtMs = recordedAtMs, clip = clip, landmarks = landmarks)
        val secondId = insertSet(createdAtMs = recordedAtMs, clip = clip, landmarks = landmarks)

        val deletedForSecond = mutableListOf<String>()
        retention.deleteSetVideoKeepMetrics(secondId) { file -> deletedForSecond += file.name; file.delete() }

        assertEquals("the first copy still uses every file", emptyList<String>(), deletedForSecond)
        assertNull(dao.getSetById(secondId)?.videoUri)
        assertEquals(clip.absolutePath, dao.getSetById(firstId)?.videoUri)
        assertTrue(clip.exists())
        assertTrue(fullRecording.exists())

        val rowStillPointedAtVideo = mutableListOf<Pair<String, Boolean>>()
        retention.deleteSetVideoKeepMetrics(firstId) { file ->
            rowStillPointedAtVideo += file.name to (runBlocking { dao.getSetById(firstId) }?.videoUri != null)
            file.delete()
        }

        // The import reads the sets first and the folder second: the recording must be gone before the set
        // stops pointing at its clip.
        assertEquals(setOf(clip.name to true, fullRecording.name to true), rowStillPointedAtVideo.toSet())
        assertEquals(2, rowStillPointedAtVideo.size)
        assertNull(dao.getSetById(firstId)?.videoUri)
        assertFalse(clip.exists())
        assertFalse(fullRecording.exists())
        assertTrue("the tracking file is kept", landmarks.exists())

        // A set that is not there, and a set whose video is already gone: nothing happens
        retention.deleteSetVideoKeepMetrics(987_654L) { error("nothing to delete") }
        retention.deleteSetVideoKeepMetrics(firstId) { error("nothing to delete") }
    }

    @Test
    fun `M_DEL1B a set whose stored video is the recording itself loses the trimmed clip beside it too`() = runBlocking {
        val retention = StorageRetentionManager(context, database, FakeClock(NOW_MS))
        val dao = database.dao()
        val recordedAtMs = NOW_MS - 5L * 3_600_000L
        // Sets saved by older installs point at the recording and keep a trimmed clip beside it
        val storedRecording = smallFile("live_set_${recordedAtMs}_back_squat.mp4")
        val clipBeside = smallFile("live_set_${recordedAtMs}_back_squat_trimmed.mp4")
        val uploadCopy = smallFile("live_set_${recordedAtMs}_back_squat_trimmed_upload_proxy.mp4")
        val setId = insertSet(createdAtMs = recordedAtMs, clip = storedRecording, landmarks = null, uploadProxy = uploadCopy)

        retention.deleteSetVideoKeepMetrics(setId)

        assertFalse(storedRecording.exists())
        assertFalse("the trimmed clip beside the recording is deleted", clipBeside.exists())
        assertFalse("the upload copy is deleted", uploadCopy.exists())
        val after = dao.getSetById(setId)!!
        assertNull(after.videoUri)
        assertNull(after.proxyVideoUri)
        assertEquals(
            listOf(storedRecording.name, uploadCopy.name, clipBeside.name),
            StorageRetentionManager.videoFilesOf(
                after.copy(videoUri = storedRecording.absolutePath, proxyVideoUri = uploadCopy.absolutePath)
            ).map { it.name }
        )
        assertNull(StorageRetentionManager.trimmedClipBesideRecording(clipBeside.absolutePath))
        assertNull(StorageRetentionManager.trimmedClipBesideRecording(null))
    }
}
