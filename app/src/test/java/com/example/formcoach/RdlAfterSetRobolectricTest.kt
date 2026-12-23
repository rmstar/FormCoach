package com.example.formcoach

import android.content.Context
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.DeadliftMove
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.RepCardDepthTexts
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_RDL2 (SEG-8, REC-2, REC-3, POSE-13, CUE-7, Section 0 #3):
 * End-to-end Android verification that after-set RDLs count all reps from the top, preserve rep 1 in the trim window,
 * survive inverted-torso glitches at the bottom of a rep, avoid floor-deadlift praise, and show "No flags" on rep cards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class RdlAfterSetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var fakeGemini: FakeGeminiClient
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File
    private val clock = FakeClock(1_797_640_000_000L)
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "mrdl2_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "mrdl2_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        fakeGemini = FakeGeminiClient()
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = fakeGemini,
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = clock,
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        val cEnded = cancelAndAwait(controllerScope)
        val dEnded = cancelAndAwait(dsScope)
        database.close()
        tempDir.deleteRecursively()
        assertTrue("controller jobs ended", cEnded)
        assertTrue("settings jobs ended", dEnded)
    }

    private fun cancelAndAwait(scope: CoroutineScope): Boolean {
        val job = scope.coroutineContext[Job] ?: return true
        job.cancel()
        val deadline = System.currentTimeMillis() + 30_000L
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (!job.isCompleted) Thread.sleep(5L)
        }
        return job.isCompleted
    }

    private fun pass() = OfflinePosePass(
        context = context,
        database = database,
        geminiClient = fakeGemini,
        settingsRepository = settingsRepository,
        clock = clock
    )

    private fun makeRdl6WithBottomGlitch(): Pair<SyntheticSetSpec, List<com.example.formcoach.core.pose.PoseFrame>> {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, variant = LiftVariant.STRAIGHT_LEG, repCount = 6)
        val stand = DeadliftMove(0.0, 4.5)
        val rep = listOf(DeadliftMove(0.65, 1.0), DeadliftMove(0.0, 0.8), DeadliftMove(0.0, 0.9))
        val moves = buildList {
            add(stand)
            repeat(6) { addAll(rep) }
            add(DeadliftMove(0.0, 2.5))
        }
        val clean = SyntheticLiftGenerator.generateDeadliftMoves(spec, moves)
        val loc = SetLocalizer.localizeAndSegment(clean, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = spec.scalePxPerCm)
        val rep6Bot = loc.stateMachineSnapshot.completedReps[5].phaseTimestamps.bottomMs!!
        val glitchTs = clean.filter { it.timestampMs in (rep6Bot - 140L)..(rep6Bot + 140L) }
            .filterIndexed { i, _ -> i in setOf(0, 2, 4, 5) }
            .map { it.timestampMs }
            .toSet()
        val glitched = clean.map { f ->
            if (f.timestampMs !in glitchTs) f else {
                val dyNorm = (45.0 * spec.scalePxPerCm) / f.frameHeightPx
                val updated = f.imageLandmarks.mapIndexed { idx, lm ->
                    when (idx) {
                        LandmarkIndex.LEFT_SHOULDER.index, LandmarkIndex.RIGHT_SHOULDER.index ->
                            lm.copy(y = (f.imageLandmark(LandmarkIndex.LEFT_HIP).y + 0.14).coerceAtMost(0.98))
                        LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index ->
                            lm.copy(y = (lm.y + dyNorm).coerceAtMost(0.98))
                        else -> lm
                    }
                }
                f.copy(imageLandmarks = updated)
            }
        }
        return spec to glitched
    }

    @Test
    fun `SEG-8 REC-2 POSE-13 OfflinePosePass counts all 6 RDL reps from top, keeps rep 1 in trim, omits floor praise, and Review shows No flags`() {
        val (spec, frames) = makeRdl6WithBottomGlitch()
        val rawVideo = File(tempDir, "rdl6.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val bundle = runBlocking {
            pass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.STRAIGHT_LEG,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    thresholds = ThresholdConfig.DEFAULTS,
                    runGeminiDebrief = false
                )
            )
        }
        val dao = database.dao()
        val setEntity = runBlocking { dao.getSetById(bundle.setId) }!!
        val reps = runBlocking { dao.getRepsForSet(bundle.setId) }.filter { it.counted }
        assertEquals("all 6 RDL reps persisted", 6, reps.size)
        val rep1Start = bundle.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
        assertTrue(
            "trimmed clip keeps lead-in before rep 1: trimStart=${setEntity.trimmedStartMs}, rep1Start=$rep1Start",
            setEntity.trimmedStartMs <= rep1Start - 1_500L
        )
        for (rep in reps) {
            val faults = json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
            val notEval = json.decodeFromString(ListSerializer(String.serializer()), rep.notEvaluatedJson)
            assertTrue("no floor-deadlift faults on RDL rep ${rep.repIndex}: $faults", faults.isEmpty())
            assertTrue("stores DL:counted_from_top on rep ${rep.repIndex}: $notEval", RulesEngine.COUNTED_FROM_TOP_STORED_ENTRY in notEval)
        }
        val report = runBlocking { dao.getLatestReportForSet(bundle.setId) }!!
        assertFalse(
            "rules-only positives must not praise off-the-floor mechanics on RDL: ${report.positivesJson}",
            report.positivesJson.contains("floor", ignoreCase = true)
        )

        // Replace report positives with [] so PostSetReviewScreen exercises its local positives fallback too.
        runBlocking {
            dao.insertCoachReport(report.copy(positivesJson = "[]"))
        }

        // Review UI: Summary fallback omits floor praise, and Reps tab displays "No flags" (not "Clean rep").
        controller.acknowledgeDisclaimer(175.0, "")
        composeRule.setContent { FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("history_set_item_${bundle.setId}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_set_item_${bundle.setId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity?.id == bundle.setId &&
                composeRule.onAllNodesWithTag("card_what_went_well").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "fallback positives card shows generic steady-effort highlight",
            composeRule.onAllNodesWithText("consistent range of motion and steady effort", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            "fallback positives card never praises floor pull on top-start RDL",
            composeRule.onAllNodesWithText("off the floor", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty()
        )
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_flags_1"))
        composeRule.onNodeWithTag("rep_flags_1", useUnmergedTree = true).assertTextEquals(RepCardDepthTexts.NO_FLAGS)
    }

    @Test
    fun `SEG-8 RDL label survives missing AI and is rederived on repair unless pinned`() = runBlocking {
        val (spec, frames) = makeRdl6WithBottomGlitch()
        val dao = database.dao()
        for (pinned in listOf(false, true)) {
            val raw = File(tempDir, "top-$pinned.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
            val result = pass().processRecordedSet(SetProcessingRequest(
                liftType = LiftType.DEADLIFT, liftVariant = LiftVariant.CONVENTIONAL,
                variantLockedByUser = pinned, rawVideoFile = raw, preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm, runGeminiDebrief = false
            ))
            val expected = if (pinned) LiftVariant.CONVENTIONAL else LiftVariant.STRAIGHT_LEG
            val id = result.setId
            assertEquals(expected.name, dao.getSetById(id)!!.variant)
            assertEquals(expected.name, result.coachReport.detectedVariant)
            dao.updateSetVariant(id, LiftVariant.CONVENTIONAL.name, pinned)
            assertTrue(pass().repairSetSegmentationFromLandmarks(id, allowAiReanalysis = false))
            assertEquals(expected.name, dao.getSetById(id)!!.variant)
            assertEquals(pinned, dao.getSetById(id)!!.variantUserSelected)
            assertEquals(6, dao.getRepsForSet(id).count { it.counted })
        }
    }

    @Test
    fun `SEG-8 floor deadlift remains evaluated as before and Settings switches persist and reset`() = runBlocking {
        val floorSpec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, variant = LiftVariant.CONVENTIONAL, repCount = 2)
        val floorFrames = SyntheticLiftGenerator.generateRawFrames(floorSpec)
        val floorVideo = File(tempDir, "dl_floor.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val bundle = pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                rawVideoFile = floorVideo,
                preRecordedFrames = floorFrames,
                overrideScalePxPerCm = floorSpec.scalePxPerCm,
                thresholds = ThresholdConfig.DEFAULTS,
                runGeminiDebrief = false
            )
        )
        val reps = database.dao().getRepsForSet(bundle.setId).filter { it.counted }
        assertEquals(2, reps.size)
        assertTrue("floor deadlift is never marked counted_from_top", reps.none { it.notEvaluatedJson.contains(RulesEngine.COUNTED_FROM_TOP_STORED_ENTRY) })

        // Named Settings switches persist and reset to defaults cleanly.
        assertTrue(settingsRepository.getThresholds().offlineDeadliftFromTopEnabled)
        assertEquals(0.55, settingsRepository.getThresholds().segGlitchMaxTorsoInvertSin, 1e-9)
        settingsRepository.updateThreshold("segOfflineDeadliftFromTopEnabled", 0.0)
        settingsRepository.updateThreshold("segGlitchMaxTorsoInvertSin", 0.0)
        assertFalse(settingsRepository.getThresholds().offlineDeadliftFromTopEnabled)
        assertEquals(0.0, settingsRepository.getThresholds().segGlitchMaxTorsoInvertSin, 1e-9)
        settingsRepository.resetThresholdsToDefaults()
        assertTrue(settingsRepository.getThresholds().offlineDeadliftFromTopEnabled)
        assertEquals(0.55, settingsRepository.getThresholds().segGlitchMaxTorsoInvertSin, 1e-9)
    }
}
