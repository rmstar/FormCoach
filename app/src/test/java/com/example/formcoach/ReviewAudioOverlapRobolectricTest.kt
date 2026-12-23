package com.example.formcoach

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.AndroidSummarySpeaker
import com.example.formcoach.audio.FakeSummarySpeaker
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefRequest
import com.example.formcoach.gemini.FakeGeminiBehavior
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiClient
import com.example.formcoach.gemini.GeminiDebriefResponse
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviewAudioOverlapRobolectricTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val speaker = FakeSummarySpeaker()
    private val fake = FakeGeminiClient()
    private val started = CompletableDeferred<Long>()
    private val resume = CompletableDeferred<Unit>()
    private lateinit var db: FormCoachDatabase
    private lateinit var controller: FormCoachController
    private lateinit var dir: File
    private val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2)
    private val frames = SyntheticLiftGenerator.generateRawFrames(spec)
    private fun video(name: String) = File(dir, "$name.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dir = File(context.cacheDir, "overlap_${System.nanoTime()}").apply { mkdirs() }
        db = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java).allowMainThreadQueries().build()
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope,
            produceFile = { File(dir, "test.preferences_pb") }), InMemoryApiKeyStore())
        val delayed = object : GeminiClient by fake {
            override suspend fun generateDebrief(request: DebriefRequest, onSummaryReady: (String) -> Unit): GeminiDebriefResponse {
                if (started.complete(request.setId)) resume.await()
                return fake.generateDebrief(request, onSummaryReady)
            }
        }
        controller = FormCoachController(context, db, settings, geminiClient = delayed, summarySpeaker = speaker, scope = scope)
    }

    @After fun cleanup() {
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        db.close()
        dir.deleteRecursively()
    }

    private fun live() = LiveCoachingSession(liftType = spec.liftType, countRepsAloud = true,
        requireGreenFramingForAutoArm = false).let { session ->
        frames.forEach { session.processFrame(it) }
        session.triggerManualEndSet(frames.last().timestampMs)
    }

    @Test fun `GEM-7 late review during next capture saves silently even when speech is pending`() = runBlocking {
        withTimeout(15000L) {
            val a = async { controller.executeSetAnalysisFromLiveSummary(live(), video("a")) }
            val id = started.await()
            controller.setReviewVisible(false)
            resume.complete(Unit)
            a.await()
            assertTrue(speaker.spokenSummaries.isEmpty())
            assertEquals("", controller.reviewDetailState.value.streamingSummary)
            assertNull(controller.reviewDetailState.value.setEntity)
            assertTrue(db.dao().getLatestReportForSet(id) != null)
        }
    }

    @Test fun `GEM-17 returning to review does not revive stale fallback audio or replace B`() = runBlocking {
        withTimeout(15000L) {
            val a = async { controller.executeSetAnalysisFromLiveSummary(live(), video("a")) }
            val id = started.await()
            controller.setReviewVisible(false)
            controller.setReviewVisible(true)
            val b = controller.executeSetAnalysisFromLiveSummary(live(), video("b"))
            assertEquals(listOf(b.coachReport.summary), speaker.spokenSummaries)
            fake.behavior = FakeGeminiBehavior.TIMEOUT_FALLBACK_RULES
            resume.complete(Unit)
            a.await()
            assertEquals(b.setId, controller.reviewDetailState.value.setEntity?.id)
            assertEquals("rules_only", db.dao().getLatestReportForSet(id)?.mode)
            assertEquals(2, db.dao().getAllSets().size)
            assertEquals(1, speaker.spokenSummaries.size)
            val stops = speaker.stopCount
            controller.setReviewVisible(false)
            assertTrue(speaker.stopCount > stops)
            assertNull(speaker.lastSpokenSummaryFlow.value)
        }
    }

    @Test fun `GEM-7 delayed camera finalization cannot take back the screen or silence the next count`() = runBlocking {
        withTimeout(15000L) {
            val done = CompletableDeferred<Unit>()
            val delayed = CompletableDeferred<Unit>()
            controller.startBackgroundLiveSetAnalysis(live(), video("a"), beforeAnalyze = { done.complete(Unit); delayed.await() })
            done.await()
            controller.setReviewVisible(false)
            controller.setReviewVisible(true)
            val b = controller.executeSetAnalysisFromLiveSummary(live(), video("b"), runGeminiDebrief = false)
            delayed.complete(Unit)
            val id = started.await()
            assertEquals(b.setId, controller.reviewDetailState.value.setEntity?.id)
            resume.complete(Unit)
            db.dao().observeLatestReportForSet(id).first { it != null }
            assertEquals(b.setId, controller.reviewDetailState.value.setEntity?.id)
            assertEquals(1, speaker.spokenSummaries.size)
        }
    }

    @Test fun `GEM-7 opening history while a manual retry waits keeps the selected set`() = runBlocking {
        withTimeout(15000L) {
            val a = controller.executeSetAnalysisFromLiveSummary(live(), video("a"), runGeminiDebrief = false)
            val b = controller.executeSetAnalysisFromLiveSummary(live(), video("b"), runGeminiDebrief = false)
            val retry = async { controller.reanalyzeSet(b.setId) }
            started.await()
            controller.openSetReviewFast(a.setId)
            controller.reviewDetailState.first { it.setEntity?.id == a.setId }
            resume.complete(Unit)
            retry.await()
            assertEquals(a.setId, controller.reviewDetailState.value.setEntity?.id)
            assertEquals(2, speaker.spokenSummaries.size)
            assertEquals("deep", db.dao().getLatestReportForSet(b.setId)?.mode)
        }
    }

    @Test fun `GEM-7 leaving before Android speech initialization clears queued text and stops playback`() {
        val androidSpeaker = AndroidSummarySpeaker(ApplicationProvider.getApplicationContext())
        try {
            val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            androidSpeaker.speakSummaryIfEligible("Old set", true, false)
            assertNull(engine.lastSpokenText)
            androidSpeaker.stop()
            engine.onInitListener.onInit(TextToSpeech.SUCCESS)
            assertNull(engine.lastSpokenText)
            androidSpeaker.speakSummaryIfEligible("New set", true, false)
            assertEquals("New set", engine.lastSpokenText)
            androidSpeaker.stop()
            assertTrue(engine.isStopped)
        } finally {
            androidSpeaker.shutdown()
        }
    }

    @Test fun `GEM-7 manual playback and silent mode still work`() = runBlocking {
        controller.updateSetupState { it.copy(cueTimingMode = CueTimingMode.MODE_C) }
        val result = controller.executeSetAnalysisFromLiveSummary(live(), video("silent"), runGeminiDebrief = false)
        assertTrue(speaker.spokenSummaries.isEmpty())
        controller.speakCurrentReviewSummary()
        assertEquals(listOf(result.coachReport.summary), speaker.spokenSummaries)
    }
}
