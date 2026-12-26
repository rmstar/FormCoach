package com.example.formcoach

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.SquatDepthContext
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.state.RepKeyframe
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiRequestPayloadBuilder
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.ProcessedSetBundle
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.overlay.squatDepthLineShown
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_DEPTH2 through the app's own pipeline (recording -> body tracking -> rules -> the AI review request built by
 * the real request builder -> Room), with the stand-in review client that records what it was sent.
 *
 * DPT-1: by default the phone does not measure squat depth. DPT-2: every rep is stored as "depth not measured".
 * DPT-3 / GEM-2: the request carries no depth reading and states the lifter's standard. GEM-3: each keyframe is
 * labelled with its own moment. DPT-4: no depth praise, no depth line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DepthNotMeasuredRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var tempDir: File
    private val json = Json { ignoreUnknownKeys = true }
    private val strings = ListSerializer(String.serializer())

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = File(context.cacheDir, "depth_not_measured_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        tempDir.deleteRecursively()
    }

    /** Short of the Competition standard on every rep (hip 0.5 cm below the knee), hips first on every rep. */
    private val squat = SyntheticSetSpec(
        liftType = LiftType.BACK_SQUAT,
        variant = LiftVariant.HIGH_BAR,
        repCount = 3,
        leadOutSec = 6.0,
        injectedFaults = listOf(FaultInjection("SQ-1", 0.5), FaultInjection("SQ-2", 1.75))
    )

    private fun passWith(gemini: FakeGeminiClient?, settings: SettingsRepository? = null) = OfflinePosePass(
        context = context,
        database = database,
        geminiClient = gemini,
        settingsRepository = settings,
        clock = FakeClock(1_797_500_000_000L)
    )

    private suspend fun record(
        pass: OfflinePosePass,
        spec: SyntheticSetSpec,
        name: String,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        depthMode: SquatDepthMode = SquatDepthMode.PARALLEL
    ): ProcessedSetBundle {
        val rawVideo = File(tempDir, "$name.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)
        return pass.processRecordedSet(
            SetProcessingRequest(
                liftType = spec.liftType,
                liftVariant = spec.variant,
                rawVideoFile = rawVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(spec),
                overrideScalePxPerCm = spec.scalePxPerCm,
                thresholds = thresholds,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24, squatDepthMode = depthMode)
            )
        )
    }

    /** The text the model is sent, as the real request builder wrote it. */
    private fun userText(payload: JsonObject): String =
        payload.getValue("contents").jsonArray[0].jsonObject.getValue("parts").jsonArray
            .mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }.joinToString("\n")

    private val depthFlagInJson = Regex("\"fault_id\":\"SQ-1\",\"severity\"")
    private val depthNumberInJson = Regex("\"squat_depth_relative_to_knee_cm\":-?[0-9]")
    private val notMeasuredInJson = "{\"fault_id\":\"SQ-1\",\"reason\":\"depth_not_measured\"}"

    @Test
    fun `DPT-3 GEM-2 the request of a new squat set carries no depth reading, states the standard and rules out depth praise`() = runBlocking {
        val gemini = FakeGeminiClient()
        val pass = passWith(gemini)

        // The default: the phone does not measure depth; the lifter's standard is Parallel
        val bundle = record(pass, squat, "squat_parallel")
        assertEquals(3, bundle.localizedSet.stateMachineSnapshot.repCount)
        val request = gemini.recordedRequests.last()
        val payload = gemini.recordedRequestJsons.last()
        val text = userText(payload)
        assertEquals(
            SquatDepthContext(
                SquatDepthMode.PARALLEL,
                measuredOnPhone = false,
                heelsMeasuredOnPhone = false,
                lockoutMeasuredOnPhone = false,
                hipShiftMeasuredOnPhone = false
            ),
            request.squatDepth
        )
        assertFalse("no depth flag in the kinematic JSON", depthFlagInJson.containsMatchIn(text))
        assertFalse("no depth number in the kinematic JSON", depthNumberInJson.containsMatchIn(text))
        assertEquals("every rep lists depth as not evaluated", 3, Regex(Regex.escape(notMeasuredInJson)).findAll(text).count())
        // M_HYBRID1 (ADR 17): noisy SQ-2 is omitted from candidate_flags under calibrated hybrid default; legacy toggle keeps it.
        assertFalse("noisy SQ-2 is filtered out under calibrated hybrid default", text.contains("\"fault_id\":\"SQ-2\""))
        assertFalse("bar_path_cm is omitted under calibrated hybrid default", text.contains("\"bar_path_cm\""))
        val header = text.indexOf(GeminiDynamicPromptBuilder.SQUAT_DEPTH_HEADER)
        assertTrue("the depth section follows the kinematic JSON", header > text.indexOf(GeminiDynamicPromptBuilder.CALIBRATED_KINEMATICS_HEADER))
        assertTrue(header < text.indexOf("Return ONLY valid JSON"))
        assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NOT_MEASURED_LINE))
        assertTrue(text.contains(GeminiDynamicPromptBuilder.squatDepthStandardSentence(SquatDepthMode.PARALLEL)))
        assertTrue(text.contains("only for reps where the hip crease clearly stays above the top of the knee"))
        assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NO_PRAISE_LINE))
        // GEM-3: the video part still carries its sampling rate, written out
        assertTrue("explicit fps in the request", payload.toString().contains("\"fps\":${request.samplingFps}"))
        // DEV-5: the Request Inspector shows the same text the model is sent, depth section included
        val (inspectorText, _) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(request)
        assertTrue(inspectorText.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NOT_MEASURED_LINE))
        assertTrue(inspectorText.contains(GeminiDynamicPromptBuilder.squatDepthStandardSentence(SquatDepthMode.PARALLEL)))

        // Legacy prompt switch off: SQ-2 is still sent in fault_flags while depth stays not measured
        val legacyThresholds = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + ("gemCalibratedHybridPromptEnabled" to 0.0)
        )
        record(pass, squat, "squat_legacy_prompt", thresholds = legacyThresholds, depthMode = SquatDepthMode.PARALLEL)
        val legacyText = userText(gemini.recordedRequestJsons.last())
        assertTrue("legacy mode still sends SQ-2 flag", legacyText.contains("\"fault_id\":\"SQ-2\",\"severity\""))
        assertTrue("legacy mode uses legacy header", legacyText.contains(GeminiDynamicPromptBuilder.LEGACY_KINEMATICS_HEADER))
        assertFalse("no depth flag in legacy mode either", depthFlagInJson.containsMatchIn(legacyText))

        // The lifter's other standard
        record(pass, squat, "squat_competition", depthMode = SquatDepthMode.COMPETITION)
        val competition = userText(gemini.recordedRequestJsons.last())
        assertTrue(competition.contains(GeminiDynamicPromptBuilder.squatDepthStandardSentence(SquatDepthMode.COMPETITION)))
        assertTrue(competition.contains("only for reps where the hip crease clearly does not get below the top of the knee"))
        assertFalse(competition.contains("PARALLEL"))

        // The reading switched on: the phone's flag and number are sent as before, with the standard stated
        record(pass, squat, "squat_reading_on", thresholds = PHONE_DEPTH_ON, depthMode = SquatDepthMode.COMPETITION)
        val measured = userText(gemini.recordedRequestJsons.last())
        assertEquals(
            SquatDepthContext(
                SquatDepthMode.COMPETITION,
                measuredOnPhone = true,
                heelsMeasuredOnPhone = false,
                lockoutMeasuredOnPhone = false,
                hipShiftMeasuredOnPhone = false
            ),
            gemini.recordedRequests.last().squatDepth
        )
        assertEquals("every rep is flagged for depth", 3, depthFlagInJson.findAll(measured).count())
        assertEquals(3, depthNumberInJson.findAll(measured).count())
        assertFalse(measured.contains(notMeasuredInJson))
        assertTrue(measured.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_HEADER))
        assertTrue(measured.contains(GeminiDynamicPromptBuilder.squatDepthStandardSentence(SquatDepthMode.COMPETITION)))
        assertFalse(measured.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NOT_MEASURED_LINE))
        assertFalse(measured.contains("Do not praise squat depth"))

        // Another lift: nothing about squat depth
        record(pass, SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 6.0), "deadlift")
        assertNull(gemini.recordedRequests.last().squatDepth)
        val deadlift = userText(gemini.recordedRequestJsons.last())
        assertFalse(deadlift.contains("SQUAT DEPTH"))
        assertFalse(deadlift.contains("depth standard"))
    }

    @Test
    fun `GEM-3 in the request the picture taken at the bottom of a squat or bench rep is the one labelled as the bottom`() = runBlocking {
        val gemini = FakeGeminiClient()
        val pass = passWith(gemini)
        for (lift in listOf(LiftType.BACK_SQUAT, LiftType.BENCH_PRESS)) {
            val bundle = record(pass, SyntheticSetSpec(liftType = lift, repCount = 3, leadOutSec = 6.0), "keyframes_${lift.name}")
            val request = gemini.recordedRequests.last()
            val reps = bundle.localizedSet.stateMachineSnapshot.completedReps.filter { it.counted && !it.isFailedRep }
            assertEquals(3, reps.size)
            assertEquals("$lift: four pictures a rep", 12, request.phaseStills.size)
            for (rep in reps) {
                val stills = request.phaseStills.filter { it.repNumber == rep.repNumber }.sortedBy { it.phaseIndex }
                val bottom = rep.phaseTimestamps.bottomMs!!
                assertEquals(
                    "$lift rep ${rep.repNumber}: the bottom label is on the picture taken at the bottom",
                    listOf(bottom),
                    stills.filter { it.phaseLabel == RepKeyframe.MID_POINT_OR_BOTTOM }.map { it.rawTimestampMs }
                )
                assertEquals("in time order", stills.map { it.rawTimestampMs }.sorted(), stills.map { it.rawTimestampMs })
                assertEquals(rep.phaseTimestamps.keyframes().map { it.label }, stills.map { it.phaseLabel })
                assertEquals(RepKeyframe.SETUP_START, stills.first().phaseLabel)
                assertEquals(RepKeyframe.LOCKOUT, stills.last().phaseLabel)
            }
            // And that is what the model reads: per rep, the caption of the bottom picture carries the bottom's time
            val text = userText(gemini.recordedRequestJsons.last())
            for (rep in reps) {
                val bottomSec = request.timeMapping.rawToSentMs(rep.phaseTimestamps.bottomMs!!) / 1000.0
                val caption = "Keyframe Rep ${rep.repNumber} (${RepKeyframe.MID_POINT_OR_BOTTOM}, "
                val line = text.lineSequence().single { it.startsWith(caption) }
                assertTrue("$lift rep ${rep.repNumber}: $line", line.contains(String.format(java.util.Locale.US, "at t=%.2fs", bottomSec)))
            }
        }
        // A deadlift from the floor has no bottom: the labels come in the order they always had
        record(pass, SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 6.0), "keyframes_deadlift")
        val deadliftLabels = gemini.recordedRequests.last().phaseStills.filter { it.repNumber == 1 }.sortedBy { it.phaseIndex }.map { it.phaseLabel }
        assertEquals(listOf("setup_start", "early_concentric", "mid_point_or_bottom", "lockout"), deadliftLabels)
    }

    @Test
    fun `DPT-1 DPT-2 DPT-4 a new squat set is stored with depth not measured on every rep, no depth flag, number or praise`() = runBlocking {
        // No AI review: the report is the phone's own, so its strengths are the phone's words
        val offline = passWith(gemini = null)
        val bundle = record(offline, squat, "squat_offline")
        val dao = database.dao()
        val reps = dao.getRepsForSet(bundle.setId).filter { it.counted }
        assertEquals(3, reps.size)
        for (rep in reps) {
            assertTrue("rep ${rep.repIndex}", SquatDepthNotMeasured.appliesToStored(json.decodeFromString(strings, rep.notEvaluatedJson)))
            assertFalse("rep ${rep.repIndex}: no depth flag", "SQ-1" in json.decodeFromString(strings, rep.faultsSummaryJson))
            assertTrue("rep ${rep.repIndex}: the other flag is kept", "SQ-2" in json.decodeFromString(strings, rep.faultsSummaryJson))
            assertNull("rep ${rep.repIndex}: no depth number", LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson(rep.anglesAtKeyInstantsJson))
        }
        val faultRows = dao.getFaultsForSet(bundle.setId)
        assertTrue(faultRows.none { it.faultId == "SQ-1" })
        assertEquals(3, faultRows.count { it.faultId == "SQ-2" })
        assertTrue("no depth issue in the phone's report", bundle.coachReport.issues.none { it.id == "SQ-1" })
        assertTrue("no depth praise: ${bundle.coachReport.positives}", bundle.coachReport.positives.none { it.contains("depth", ignoreCase = true) })
        assertTrue(bundle.coachReport.positives.isNotEmpty())

        // The same recording with the reading on: flagged on every rep, the number stored, nothing "not measured"
        val measured = record(offline, squat, "squat_offline_reading_on", thresholds = PHONE_DEPTH_ON, depthMode = SquatDepthMode.COMPETITION)
        val measuredReps = dao.getRepsForSet(measured.setId).filter { it.counted }
        assertTrue(measuredReps.all { "SQ-1" in json.decodeFromString(strings, it.faultsSummaryJson) })
        assertTrue(measuredReps.none { SquatDepthNotMeasured.appliesToStored(json.decodeFromString(strings, it.notEvaluatedJson)) })
        assertTrue(measuredReps.all { LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson(it.anglesAtKeyInstantsJson) != null })

        // A squat that reaches depth, reading on: depth is praised, as before. By default it is not.
        val deep = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, leadOutSec = 6.0)
        val praised = record(offline, deep, "deep_reading_on", thresholds = PHONE_DEPTH_ON)
        assertTrue("${praised.coachReport.positives}", praised.coachReport.positives.any { it.contains("consistent squat depth") })
        val notPraised = record(offline, deep, "deep_default")
        assertTrue("${notPraised.coachReport.positives}", notPraised.coachReport.positives.none { it.contains("depth", ignoreCase = true) })
    }

    @Test
    fun `DPT-1 a saved squat set keeps its depth flags until an AI re-analysis, which stores it by the rule now in force`() = runBlocking {
        val gemini = FakeGeminiClient()
        // A set as a build before M_DEPTH2 stored it: measured from the body tracking, the phone's depth reading on
        val bundle = record(passWith(gemini), squat, "saved_squat", thresholds = PHONE_DEPTH_ON, depthMode = SquatDepthMode.COMPETITION)
        val dao = database.dao()
        assertEquals("MEASURED", dao.getSetById(bundle.setId)!!.analysisSource)
        fun flags() = runBlocking { dao.getRepsForSet(bundle.setId) }.filter { it.counted }.sortedBy { it.repIndex }
            .map { json.decodeFromString(strings, it.faultsSummaryJson).sorted() to json.decodeFromString(strings, it.notEvaluatedJson).sorted() }
        val saved = flags()
        assertEquals(3, saved.size)
        assertTrue("the saved set has its depth flags", saved.all { "SQ-1" in it.first })
        assertEquals(3, dao.getFaultsForSet(bundle.setId).count { it.faultId == "SQ-1" })

        // This build (no settings stored: the defaults, depth not measured) re-analyses the set
        val requestsBefore = gemini.recordedRequests.size
        val report = passWith(gemini).reanalyzeExistingSet(bundle.setId, DebriefMode.DEEP)
        assertTrue(report != null)
        assertEquals(requestsBefore + 1, gemini.recordedRequests.size)
        val text = userText(gemini.recordedRequestJsons.last())
        assertFalse("the new review is sent no depth flag", depthFlagInJson.containsMatchIn(text))
        assertTrue(text.contains(GeminiDynamicPromptBuilder.SQUAT_DEPTH_NOT_MEASURED_LINE))

        val after = flags()
        assertEquals(3, after.size)
        assertTrue("no rep keeps a depth flag: $after", after.none { "SQ-1" in it.first })
        assertTrue("every rep says depth was not measured: $after", after.all { SquatDepthNotMeasured.STORED_ENTRY in it.second })
        assertTrue(dao.getFaultsForSet(bundle.setId).none { it.faultId == "SQ-1" })
        assertEquals("the other flags are what they were", saved.map { it.first - "SQ-1" }, after.map { it.first })
        assertEquals(3, dao.getFaultsForSet(bundle.setId).count { it.faultId == "SQ-2" })
    }

    @Test
    fun `DPT-1 the switch is kept by Settings across a restart and goes back to off with Reset to Defaults`() = runBlocking {
        val file = File(tempDir, "depth_switch.preferences_pb")
        val firstRun = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settings = SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = firstRun, produceFile = { file }),
            apiKeyStore = InMemoryApiKeyStore()
        )
        assertFalse("off on a fresh install", settings.getThresholds().phoneMeasuresSquatDepth)
        settings.updateThreshold(PHONE_DEPTH_SWITCH, 0.5)
        assertTrue(settings.getThresholds().phoneMeasuresSquatDepth)
        firstRun.cancel()
        firstRun.coroutineContext[Job]!!.join()

        val secondRun = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val reopened = SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = secondRun, produceFile = { file }),
            apiKeyStore = InMemoryApiKeyStore()
        )
        assertEquals("remembered", 0.5, reopened.getThresholds().sq1PhoneDepthEnabled, 1e-9)
        // A pass that reads Settings follows it
        assertTrue(reopened.getThresholds().phoneMeasuresSquatDepth)
        reopened.resetThresholdsToDefaults()
        assertFalse(reopened.getThresholds().phoneMeasuresSquatDepth)
        secondRun.cancel()
        secondRun.coroutineContext[Job]!!.join()
    }

    @Test
    fun `DPT-4 OVL-1 the knee-height depth line is not drawn while depth is not measured`() {
        assertFalse(squatDepthLineShown(LiftType.BACK_SQUAT, mutedForIssue = false, thresholds = ThresholdConfig.DEFAULTS))
        assertTrue("with the reading on it is drawn, as before", squatDepthLineShown(LiftType.BACK_SQUAT, mutedForIssue = false, thresholds = PHONE_DEPTH_ON))
        assertFalse("never over an issue drawing", squatDepthLineShown(LiftType.BACK_SQUAT, mutedForIssue = true, thresholds = PHONE_DEPTH_ON))
        for (lift in LiftType.entries.filter { it != LiftType.BACK_SQUAT }) {
            assertFalse("$lift", squatDepthLineShown(lift, mutedForIssue = false, thresholds = PHONE_DEPTH_ON))
        }
    }
}
