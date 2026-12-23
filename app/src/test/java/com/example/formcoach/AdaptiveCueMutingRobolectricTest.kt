package com.example.formcoach

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.cues.FeedbackCuePolicy
import com.example.formcoach.core.cues.IssueFeedbackRecord
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FeedbackEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.RecordingGeminiClient
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveCueMutingRobolectricTest {
    private lateinit var context: Context
    private lateinit var db: FormCoachDatabase
    private lateinit var tempDir: File
    private lateinit var dsScope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private val now = 1_800_000_000_000L
    private val dayMs = 86_400_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = File(context.cacheDir, "fb1_${System.nanoTime()}").apply { mkdirs() }
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        settings = SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { File(tempDir, "fb1.preferences_pb") },
            apiKeyStore = InMemoryApiKeyStore()
        )
    }

    @After
    fun tearDown() {
        dsScope.cancel()
        db.close()
        tempDir.deleteRecursively()
    }

    private suspend fun insertFeedback(lift: LiftType, faultId: String, thumbs: String, createdAt: Long): Long {
        val dao = db.dao()
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = createdAt, endedAt = createdAt + 5000L))
        val setId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = lift.name,
                variant = LiftVariant.STRICT_PRESS.name,
                load = 95.0,
                units = "lb",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "BACK",
                nearSide = "LEFT",
                framingStatus = "GREEN",
                scalePxPerCm = 3.5,
                videoUri = null,
                landmarkFileUri = null,
                videoDurationMs = 5000L,
                trimmedStartMs = 0L,
                trimmedEndMs = 5000L,
                recordingFps = 30,
                poseFpsStatsJson = "{}",
                status = "analyzed",
                notes = "",
                createdAt = createdAt
            )
        )
        val reportId = dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = "fake",
                mode = "deep",
                requestTokenEstimate = 100,
                latencyMs = 100L,
                rawJson = "{}",
                summary = "ok",
                issuesJson = "[]",
                positivesJson = "[]",
                nextSetFocus = "",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = createdAt
            )
        )
        dao.insertFeedback(
            FeedbackEntity(
                reportIssueId = reportId,
                reportId = reportId,
                issueIndex = 0,
                issueFaultId = faultId,
                thumbs = thumbs,
                note = null
            )
        )
        return reportId
    }

    @Test
    fun `CUE-12 Room join, unmute preserving raw rows, and OfflinePosePass prompt deprioritization`() = runBlocking {
        val dao = db.dao()
        insertFeedback(LiftType.OVERHEAD_PRESS, "OP-1", "down", now - 3 * dayMs)
        insertFeedback(LiftType.OVERHEAD_PRESS, "OP-1", "down", now - 1 * dayMs)
        insertFeedback(LiftType.OVERHEAD_PRESS, "OVERALL_REPORT", "down", now - 1 * dayMs)
        insertFeedback(LiftType.BACK_SQUAT, "SQ-2", "down", now - 2 * dayMs)

        val joined = dao.observeAllIssueFeedbackWithLift().first()
        assertEquals(3, joined.size)
        assertTrue(joined.none { it.issueFaultId == "OVERALL_REPORT" })

        val records = joined.map {
            IssueFeedbackRecord(it.lift, it.issueFaultId, it.thumbs == "down", it.createdAt)
        }
        val state = FeedbackCuePolicy.evaluateForLift("OVERHEAD_PRESS", records, now, settings.getCueUnmutedAtMs(), ThresholdConfig.DEFAULTS)
        assertEquals(setOf("OP-1"), state.mutedFaultIds)
        assertEquals(mapOf("OP-1" to 2), state.recentDownCounts)

        // OfflinePosePass attaches deprioritizedFaultIds for OVERHEAD_PRESS only
        val recorder = FakeGeminiClient()
        val pass = OfflinePosePass(
            context = context,
            database = db,
            geminiClient = recorder,
            settingsRepository = settings,
            clock = FakeClock(now)
        )
        val video = File(tempDir, "ohp_fb1.mp4").also {
            VideoProcessor.writeSyntheticTestMp4IfNeeded(it)
            if (it.length() <= 40_000L) it.appendBytes(ByteArray(48_000))
        }
        val spec = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 2)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                loadKgOrLb = 95.0,
                rawVideoFile = video,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                appSettings = ModelAndAppSettings(uploadPolicy = UploadPolicy.WIFI_ONLY)
            )
        )
        assertEquals(1, recorder.recordedRequests.size)
        assertEquals(mapOf("OP-1" to 2), recorder.recordedRequests.single().deprioritizedFaultIds)

        // Unmute preserves raw feedback rows while clearing the mute
        settings.unmuteCue("OVERHEAD_PRESS", "OP-1", now)
        assertEquals(3, dao.getAllIssueFeedbackWithLift().size)
        val afterUnmute = FeedbackCuePolicy.evaluateForLift("OVERHEAD_PRESS", records, now, settings.getCueUnmutedAtMs(), ThresholdConfig.DEFAULTS)
        assertTrue(afterUnmute.mutedFaultIds.isEmpty())

        // unmuteAllCues marks remaining entries unmuted while keeping raw feedback rows intact
        insertFeedback(LiftType.BACK_SQUAT, "SQ-2", "down", now - 1 * dayMs)
        val allBefore = FeedbackCuePolicy.allMutedEntries(
            dao.getAllIssueFeedbackWithLift().map { IssueFeedbackRecord(it.lift, it.issueFaultId, it.thumbs == "down", it.createdAt) },
            now, settings.getCueUnmutedAtMs(), ThresholdConfig.DEFAULTS
        )
        assertEquals(1, allBefore.size)
        settings.unmuteAllCues(allBefore, now)
        assertEquals(4, dao.getAllIssueFeedbackWithLift().size)
        assertTrue(
            FeedbackCuePolicy.allMutedEntries(
                dao.getAllIssueFeedbackWithLift().map { IssueFeedbackRecord(it.lift, it.issueFaultId, it.thumbs == "down", it.createdAt) },
                now, settings.getCueUnmutedAtMs(), ThresholdConfig.DEFAULTS
            ).isEmpty()
        )

        // clearAllSettingsAndKeys wipes unmute map
        settings.clearAllSettingsAndKeys()
        assertTrue(settings.getCueUnmutedAtMs().isEmpty())
    }
}
