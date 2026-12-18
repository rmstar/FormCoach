package com.example.formcoach

import android.content.Context
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.live.FormCueGate
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_CUE2 (SQ-4, SQ-6, CUE-6, CUE-7, FRM-9, GEM-2, OVL-1, Section 0 #3):
 * End-to-end Android verification across OfflinePosePass, Room, Gemini request builder, SettingsRepository,
 * FormCoachController, and the Review screen rep cards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class HeelsAndLockoutNotMeasuredRobolectricTest {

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
    private val clock = FakeClock(1_797_620_000_000L)
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "mcue2_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "mcue2_settings.preferences_pb") }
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
        val controllerEnded = cancelAndAwait(controllerScope)
        val settingsEnded = cancelAndAwait(dsScope)
        database.close()
        tempDir.deleteRecursively()
        assertTrue("controller jobs ended on teardown", controllerEnded)
        assertTrue("settings jobs ended on teardown", settingsEnded)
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

    private fun userText(payload: JsonObject): String =
        payload.getValue("contents").jsonArray[0].jsonObject.getValue("parts").jsonArray
            .mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
            .joinToString("\n")

    @Test
    fun `SQ-4 SQ-6 GEM-2 OfflinePosePass stores not-measured entries, updates Gemini request, avoids heel praise, and syncs on re-analysis`() = runBlocking {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            repCount = 2,
            injectedFaults = listOf(FaultInjection("SQ-4", 3.5), FaultInjection("SQ-6", 150.0))
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val video1 = File(tempDir, "squat_default.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }

        // 1. Default (switches off): rules-only report has no heel praise; Room reps carry all 3 not-measured entries
        //    and zero SQ-4 / SQ-6 flags.
        val bundleDefault = pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = video1,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                thresholds = ThresholdConfig.DEFAULTS,
                runGeminiDebrief = false
            )
        )
        val dao = database.dao()
        val repsDefault = dao.getRepsForSet(bundleDefault.setId)
        assertEquals(2, repsDefault.size)
        for (rep in repsDefault) {
            val faults = json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
            val notEval = json.decodeFromString(ListSerializer(String.serializer()), rep.notEvaluatedJson)
            assertFalse("no SQ-4 flag by default: $faults", "SQ-4" in faults)
            assertFalse("no SQ-6 flag by default: $faults", "SQ-6" in faults)
            assertTrue("depth not measured: $notEval", SquatDepthNotMeasured.appliesToStored(notEval))
            assertTrue("heels not measured: $notEval", SquatHeelsNotMeasured.appliesToStored(notEval))
            assertTrue("lockout not measured: $notEval", SquatLockoutNotMeasured.appliesToStored(notEval))
        }
        val rulesOnlyReport = dao.getLatestReportForSet(bundleDefault.setId)!!
        assertFalse(
            "rules-only positives must not praise heels when heels are not measured: ${rulesOnlyReport.positivesJson}",
            rulesOnlyReport.positivesJson.contains("heels", ignoreCase = true)
        )

        // 2. Gemini review request includes SQ-4 & SQ-6 not-measured lines and not_evaluated entries.
        val video2 = File(tempDir, "squat_ai.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = video2,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                thresholds = ThresholdConfig.DEFAULTS,
                runGeminiDebrief = true
            )
        )
        val reqText = userText(fakeGemini.recordedRequestJsons.last())
        assertTrue(reqText.contains(GeminiDynamicPromptBuilder.SQUAT_HEELS_NOT_MEASURED_LINE))
        assertTrue(reqText.contains(GeminiDynamicPromptBuilder.SQUAT_LOCKOUT_NOT_MEASURED_LINE))
        assertTrue(reqText.contains("\"heels_not_measured\""))
        assertTrue(reqText.contains("\"lockout_not_measured\""))

        // 3. Legacy set saved with SQ-4 & SQ-6 switches ON (and depth already off) keeps its flags until re-analysed,
        //    then syncs to not measured via squatRuleChanged! (Tests heels/lockout sync independently of depth.)
        val heelsOnlyOn = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + mapOf("sq4PhoneHeelsEnabled" to 1.0)
        )
        val videoHeels = File(tempDir, "squat_heels_only.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val heelsBundle = pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = videoHeels,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                thresholds = heelsOnlyOn,
                runGeminiDebrief = true
            )
        )
        assertTrue(
            "heels-only set stored SQ-4 flag when switch was on",
            dao.getRepsForSet(heelsBundle.setId).any { it.faultsSummaryJson.contains("SQ-4") }
        )
        pass().reanalyzeExistingSet(heelsBundle.setId, DebriefMode.DEEP)
        for (rep in dao.getRepsForSet(heelsBundle.setId)) {
            val faults = json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
            val notEval = json.decodeFromString(ListSerializer(String.serializer()), rep.notEvaluatedJson)
            assertFalse("heels-only re-analysis cleared SQ-4 flag: $faults", "SQ-4" in faults)
            assertTrue(SquatHeelsNotMeasured.appliesToStored(notEval))
        }

        val allOn = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + mapOf(
                "sq1PhoneDepthEnabled" to 1.0,
                "sq4PhoneHeelsEnabled" to 1.0,
                "sq6PhoneLockoutEnabled" to 1.0
            )
        )
        val videoLegacy = File(tempDir, "squat_legacy.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val legacyBundle = pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = videoLegacy,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                thresholds = allOn,
                runGeminiDebrief = true
            )
        )
        val reqOn = userText(fakeGemini.recordedRequestJsons.last())
        assertFalse(reqOn.contains(GeminiDynamicPromptBuilder.SQUAT_HEELS_NOT_MEASURED_LINE))
        assertFalse(reqOn.contains(GeminiDynamicPromptBuilder.SQUAT_LOCKOUT_NOT_MEASURED_LINE))
        val legacyRepsBefore = dao.getRepsForSet(legacyBundle.setId)
        assertTrue(
            "legacy set stored SQ-4 & SQ-6 flags when switches were on",
            legacyRepsBefore.any { it.faultsSummaryJson.contains("SQ-4") } &&
                legacyRepsBefore.any { it.faultsSummaryJson.contains("SQ-6") }
        )

        // Re-analyse under default thresholds (switches off): squatRuleChanged re-syncs stored reps to not measured!
        pass().reanalyzeExistingSet(legacyBundle.setId, DebriefMode.DEEP)
        val legacyRepsAfter = dao.getRepsForSet(legacyBundle.setId)
        for (rep in legacyRepsAfter) {
            val faults = json.decodeFromString(ListSerializer(String.serializer()), rep.faultsSummaryJson)
            val notEval = json.decodeFromString(ListSerializer(String.serializer()), rep.notEvaluatedJson)
            assertFalse("re-analysis cleared SQ-4 flag: $faults", "SQ-4" in faults)
            assertFalse("re-analysis cleared SQ-6 flag: $faults", "SQ-6" in faults)
            assertTrue(SquatHeelsNotMeasured.appliesToStored(notEval))
            assertTrue(SquatLockoutNotMeasured.appliesToStored(notEval))
        }
    }

    @Test
    fun `OVL-1 RepCardDepthTexts and Review screen show Heels and stand tall not measured alongside Depth not measured`() {
        assertNull(RepCardDepthTexts.heelsAndLockoutLine(heelsNotMeasured = false, lockoutNotMeasured = false))
        assertEquals(RepCardDepthTexts.HEELS_NOT_MEASURED, RepCardDepthTexts.heelsAndLockoutLine(true, false))
        assertEquals(RepCardDepthTexts.LOCKOUT_NOT_MEASURED, RepCardDepthTexts.heelsAndLockoutLine(false, true))
        assertEquals(RepCardDepthTexts.HEELS_AND_LOCKOUT_NOT_MEASURED, RepCardDepthTexts.heelsAndLockoutLine(true, true))

        controller.acknowledgeDisclaimer(176.0, "")
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val video = File(tempDir, "squat_ui.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val bundle = runBlocking {
            pass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BACK_SQUAT,
                    liftVariant = LiftVariant.HIGH_BAR,
                    rawVideoFile = video,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    thresholds = ThresholdConfig.DEFAULTS,
                    runGeminiDebrief = false
                )
            )
        }

        composeRule.setContent {
            FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }
        // Open History -> latest set -> Reps & Speed tab.
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("history_set_item_${bundle.setId}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_set_item_${bundle.setId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity?.id == bundle.setId
        }
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_checks_not_measured_1"))
        composeRule.onNodeWithTag("rep_flags_1", useUnmergedTree = true).assertTextEquals(RepCardDepthTexts.NO_FLAGS)
        composeRule.onNodeWithTag("rep_depth_not_measured_1", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.DEPTH_NOT_MEASURED)
        composeRule.onNodeWithTag("rep_checks_not_measured_1", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.HEELS_AND_LOCKOUT_NOT_MEASURED)
    }

    @Test
    fun `CUE-7 FRM-9 occluded live squat persists low_rep_pose_visibility in Room cue_logs without speaking SQ-2, SQ-4, or SQ-6`() = runBlocking {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            repCount = 2,
            setupHoldSec = 1.4,
            interRepPauseSec = 1.4,
            injectedFaults = listOf(
                FaultInjection("SQ-2", 1.75, setOf(1)),
                FaultInjection("SQ-4", 3.5, setOf(1)),
                FaultInjection("SQ-6", 150.0, setOf(1))
            )
        )
        val cleanFrames = SyntheticLiftGenerator.generateRawFrames(spec)
        val loc = SetLocalizer.localizeAndSegment(
            rawFrames = cleanFrames,
            liftType = LiftType.BACK_SQUAT,
            profileHeightCm = spec.anthropometry.heightCm,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val rep1 = loc.stateMachineSnapshot.completedReps.first()
        val rep1Bottom = rep1.phaseTimestamps.bottomMs ?: rep1.phaseTimestamps.midPointMs
        val rep1SpanEnd = rep1.phaseTimestamps.repEndMs
        val lateStart = rep1.phaseTimestamps.concentricStartMs + ((rep1SpanEnd - rep1.phaseTimestamps.concentricStartMs) * 0.55).toLong()
        val dropTs = cleanFrames
            .filter {
                it.timestampMs in (rep1.phaseTimestamps.eccentricStartMs + 50L)..(rep1Bottom - 60L) ||
                    it.timestampMs in lateStart..(rep1SpanEnd - 120L)
            }
            .filterIndexed { i, _ -> i % 4 != 0 }
            .map { it.timestampMs }
            .toSet()
        val occludedFrames = cleanFrames.map { f -> if (f.timestampMs in dropTs) f.copy(numPosesDetected = 0) else f }

        val session = LiveCoachingSession(
            liftType = LiftType.BACK_SQUAT,
            cueTimingMode = CueTimingMode.MODE_A,
            countRepsAloud = true,
            initialScalePxPerCm = spec.scalePxPerCm,
            thresholds = ThresholdConfig.DEFAULTS,
            requireGreenFramingForAutoArm = false
        )
        val utterances = occludedFrames.flatMap { session.processFrame(it, 30.0).utterancesToSpeak }
        val summary = session.triggerManualEndSet(occludedFrames.last().timestampMs)

        assertTrue("rep 1 still counted aloud", utterances.any { it.eventOrFaultId == "REP_COUNT" && it.text == "1" })
        assertTrue("SQ-2 suppressed by visibility gate", utterances.none { it.eventOrFaultId == "SQ-2" })
        assertTrue("SQ-4 not measured", utterances.none { it.eventOrFaultId == "SQ-4" })
        assertTrue("SQ-6 not measured", utterances.none { it.eventOrFaultId == "SQ-6" })

        val bundle = controller.executeSetAnalysisFromLiveSummary(
            liveSummary = summary,
            rawVideoFile = null,
            runGeminiDebrief = false
        )
        val savedCues = database.dao().getCueLogsForSet(bundle.setId)
        assertTrue(
            "Room cue_logs persists low_rep_pose_visibility suppression: $savedCues",
            savedCues.any { it.suppressedReason == FormCueGate.LOW_REP_POSE_VISIBILITY_REASON && !it.delivered }
        )
    }
}
