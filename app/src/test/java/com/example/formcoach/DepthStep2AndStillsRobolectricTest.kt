package com.example.formcoach

import android.content.Context
import android.media.MediaMetadataRetriever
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
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.state.RepKeyframe
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.DebriefRequest
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiRequestPayloadBuilder
import com.example.formcoach.pipeline.ExtractedPhaseStill
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.RepCardDepthTexts
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_DEPTH3 (GEM-3, REC-5, DPT-6, Section 9.4, Section 0 #3):
 * Verifies Files API keeps all sharp phase stills on > 12 MB videos, plate-tracked re-analysis extracts
 * stills for all stored plate reps, and squat Review UI shows "Depth: high (AI review)" on side views
 * and the plain-English rear-view angle note on front/rear views.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class DepthStep2AndStillsRobolectricTest {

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
    private val clock = FakeClock(1_797_720_000_000L)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "mdepth3_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "mdepth3_settings.preferences_pb") }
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

    @Test
    fun `GEM-3 Files API upload over 12 MB attaches all 24 phase stills while inline upload over 12 MB drops stills`() {
        val bigVideo = File(tempDir, "big_13mb.mp4")
        RandomAccessFile(bigVideo, "rw").use { it.setLength(13L * 1024L * 1024L) }

        val labels = listOf(
            RepKeyframe.SETUP_START,
            RepKeyframe.MID_POINT_OR_BOTTOM,
            RepKeyframe.EARLY_CONCENTRIC,
            RepKeyframe.LOCKOUT
        )
        val stills = buildList {
            for (rep in 1..6) {
                labels.forEachIndexed { idx, lbl ->
                    add(
                        ExtractedPhaseStill(
                            repNumber = rep,
                            phaseIndex = idx,
                            phaseLabel = lbl,
                            rawTimestampMs = rep * 4_000L + idx * 500L,
                            jpegBytes = byteArrayOf(1, 2, 3, 4),
                            widthPx = 320,
                            heightPx = 240,
                            retrieverOptionUsed = MediaMetadataRetriever.OPTION_CLOSEST
                        )
                    )
                }
            }
        }
        val mapping = RecordingTimeMapping(0L, 40_000L, RestCompressionTable.identity(40_000L))
        val payload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = BodySide.LEFT,
            scalePxPerCm = 3.5,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = emptyList(),
            ruleEvaluation = SetRuleEvaluation(emptyList(), emptyList(), null),
            timeMapping = mapping
        )
        val req = DebriefRequest(
            setId = 142L,
            liftType = LiftType.BACK_SQUAT,
            mode = DebriefMode.DEEP,
            modelId = "gemini-4-carbon",
            samplingFps = 5,
            videoMediaResolution = MediaResolution.LOW,
            keyframeMediaResolution = MediaResolution.MEDIUM,
            thinkingLevel = ThinkingLevel.LOW,
            agenticVideoMode = false,
            trimmedVideoFile = bigVideo,
            phaseStills = stills,
            kinematicPayload = payload,
            kinematicJson = KinematicJsonBuilder.buildJsonString(payload),
            timeMapping = mapping,
            ruleEvaluation = SetRuleEvaluation(emptyList(), emptyList(), null),
            segmentedReps = emptyList(),
            filesApiMinFileMb = 4.0,
            maxPhaseStills = 24
        )

        val filesApiJson = GeminiRequestPayloadBuilder.buildGenerateContentJson(
            request = req,
            uploadedVideoFileUri = "https://generativelanguage.googleapis.com/v1beta/files/test123"
        )
        val filesParts = filesApiJson["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        val filesJpegParts = filesParts.count { p ->
            p.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "image/jpeg"
        }
        assertEquals("Files API upload > 12 MB must keep all 24 stills", 24, filesJpegParts)

        val (_, previewJsonStr) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(req)
        assertTrue(previewJsonStr.contains("\"keyframesCount\":24"))
        val (_, inlinePreviewJsonStr) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(
            req.copy(filesApiMinFileMb = 0.0)
        )
        assertTrue(
            "Inspector preview must reflect inline > 12 MB still drop (0) instead of raw phaseStills.size",
            inlinePreviewJsonStr.contains("\"keyframesCount\":0")
        )

        // Inline fallback (no uploadedVideoFileUri) over 12 MB still drops stills for payload safety
        val inlineJson = GeminiRequestPayloadBuilder.buildGenerateContentJson(
            request = req,
            uploadedVideoFileUri = null
        )
        val inlineParts = inlineJson["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        val inlineJpegParts = inlineParts.count { p ->
            p.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "image/jpeg"
        }
        assertEquals("Inline upload > 12 MB drops stills to protect inline payload limit", 0, inlineJpegParts)
    }

    @Test
    fun `GEM-3 reanalyzeExistingSet on a PLATE_TRACKED set extracts stills for all stored plate reps when body tracking missed reps`() = runBlocking {
        // Record a 2-rep squat, then simulate PLATE_TRACKED having found 5 reps (e.g. occluded side squat).
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val rawVideo = File(tempDir, "plate_squat.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val bundle = pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = rawVideo,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                runGeminiDebrief = false
            )
        )
        val dao = database.dao()
        val saved = dao.getSetById(bundle.setId)!!
        dao.updateSet(saved.copy(analysisSource = SetAnalysisSource.PLATE_TRACKED.name))
        dao.deleteRepsForSet(bundle.setId)
        for (i in 1..5) {
            val pts = PhaseTimestamps(
                repStartMs = i * 3_000L,
                concentricStartMs = i * 3_000L + 1_200L,
                midPointMs = i * 3_000L + 1_200L,
                lockoutMs = i * 3_000L + 2_200L,
                eccentricStartMs = i * 3_000L + 200L,
                bottomMs = i * 3_000L + 1_200L,
                repEndMs = i * 3_000L + 2_400L
            )
            dao.insertRep(
                RepEntity(
                    setId = bundle.setId,
                    repIndex = i,
                    counted = true,
                    phaseTimestampsJson = json.encodeToString(PhaseTimestamps.serializer(), pts),
                    durationsJson = "{}",
                    romCm = 62.0,
                    barPathJson = "[]",
                    maxBarDeviationCm = 1.5,
                    peakVelocityMpS = 0.85,
                    meanVelocityMpS = 0.62,
                    anglesAtKeyInstantsJson = "{}",
                    hipShoulderRiseRatio = null,
                    faultsSummaryJson = "[]",
                    notEvaluatedJson = """["SQ-1:depth_not_measured"]"""
                )
            )
        }

        settingsRepository.updateThreshold("gemMaxPhaseStills", 12.0)
        pass().reanalyzeExistingSet(bundle.setId, mode = DebriefMode.DEEP)
        val sentReq = fakeGemini.recordedRequests.last()
        assertEquals("all 5 plate reps x 4 stills = 20 extracted", 20, sentReq.phaseStills.size)
        assertEquals("reanalyzeExistingSet forwards gemMaxPhaseStills", 12, sentReq.maxPhaseStills)
        val bottomReps = sentReq.phaseStills.filter { it.phaseLabel == RepKeyframe.MID_POINT_OR_BOTTOM }.map { it.repNumber }
        assertEquals(listOf(1, 2, 3, 4, 5), bottomReps)
        settingsRepository.resetThresholdsToDefaults()

        // REC-5: extractPhaseStillsForReps seeks at (rawTsMs - clipOriginRawMs) while keeping rawTimestampMs intact.
        val trimmedFile = File(tempDir, "trimmed_origin_test.mp4").apply { writeBytes(ByteArray(4096) { 7 }) }
        val markerBitmap = android.graphics.Bitmap.createBitmap(123, 234, android.graphics.Bitmap.Config.ARGB_8888)
        val ds = org.robolectric.shadows.util.DataSource.toDataSource(trimmedFile.absolutePath)
        // raw bottom = 7_500 ms, clipOriginRawMs = 2_000 ms -> must seek at 5_500_000 us (NOT 7_500_000 us!)
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addFrame(ds, 5_500_000L, markerBitmap)
        val ptsTrim = PhaseTimestamps(
            repStartMs = 6_000L,
            concentricStartMs = 7_500L,
            midPointMs = 7_500L,
            lockoutMs = 8_500L,
            eccentricStartMs = 6_200L,
            bottomMs = 7_500L,
            repEndMs = 8_800L
        )
        val extractedTrim = VideoProcessor.extractPhaseStillsForReps(
            videoFile = trimmedFile,
            repTimestamps = listOf(1 to ptsTrim),
            poseFrames = emptyList(),
            clipOriginRawMs = 2_000L
        )
        val bottomTrim = extractedTrim.first { it.phaseLabel == RepKeyframe.MID_POINT_OR_BOTTOM }
        assertEquals("persisted timestamp stays in raw recording time (REC-4)", 7_500L, bottomTrim.rawTimestampMs)
        assertEquals("decoder must seek at rawTsMs - clipOriginRawMs (5500 ms -> 123x234 marker frame)", 123, bottomTrim.widthPx)
        assertEquals(234, bottomTrim.heightPx)

        // processRecordedSet also forwards custom gemMaxPhaseStills into DebriefRequest
        val customThresholds = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("gemMaxPhaseStills" to 10.0))
        pass().processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = rawVideo,
                preRecordedFrames = frames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                thresholds = customThresholds,
                runGeminiDebrief = true
            )
        )
        assertEquals("processRecordedSet forwards gemMaxPhaseStills", 10, fakeGemini.recordedRequests.last().maxPhaseStills)
    }

    @Test
    fun `DPT-6 Review UI shows Depth high (AI review) on flagged side-view reps and rear-view note on behind squats`() {
        val dao = database.dao()

        // 1. Side-view 3-rep squat where AI review visually flagged SQ-1 on reps 1 and 2 only
        val sideSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            cameraViewAngle = CameraViewAngle.SIDE,
            repCount = 3
        )
        val sideVideo = File(tempDir, "side_sq.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val sideBundle = runBlocking {
            pass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BACK_SQUAT,
                    liftVariant = LiftVariant.HIGH_BAR,
                    rawVideoFile = sideVideo,
                    preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(sideSpec),
                    overrideScalePxPerCm = sideSpec.scalePxPerCm,
                    runGeminiDebrief = false
                )
            )
        }
        val sq1Issue = CoachReportIssueDto(
            id = "SQ-1",
            title = "Depth stayed above parallel",
            severity = 2,
            source = IssueSource.VISUAL,
            confidence = 0.9,
            reps = listOf(1, 2),
            timestamps = listOf(IssueTimestampRangeDto(2.0, 4.0)),
            whatISee = "Hips stayed above the knees on reps 1 and 2.",
            whyItMatters = "Consistent depth builds full strength.",
            correctionCue = "Sit deeper on every rep.",
            drill = "Pause squats at parallel."
        )
        val sideDto = CoachReportDto(
            summary = "Reps 1 and 2 stopped slightly above parallel.",
            overallQuality = OverallQuality.MINOR_ISSUES,
            issues = listOf(sq1Issue),
            positives = listOf("Chest stayed upright"),
            nextSetFocus = "Sit deeper on reps 1 and 2.",
            safetyFlag = false
        )
        runBlocking {
            dao.insertCoachReport(
                CoachReportEntity(
                    setId = sideBundle.setId,
                    model = "gemini-4-carbon",
                    mode = "deep",
                    requestTokenEstimate = 30_000,
                    latencyMs = 15_000L,
                    rawJson = json.encodeToString(CoachReportDto.serializer(), sideDto),
                    summary = sideDto.summary,
                    issuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), sideDto.issues),
                    positivesJson = """["Chest stayed upright"]""",
                    nextSetFocus = sideDto.nextSetFocus,
                    safetyFlag = false,
                    disagreementNotes = null,
                    cameraFeedback = null,
                    createdAt = clock.nowMs() + 1_000L
                )
            )
        }

        // 2. Rear-view 2-rep squat (even if an AI report lists SQ-1, rear view shows angle note & not-measured)
        clock.advanceByMs(5 * 60_000L)
        val rearSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 2
        )
        val rearVideo = File(tempDir, "rear_sq.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val rearBundle = runBlocking {
            pass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BACK_SQUAT,
                    liftVariant = LiftVariant.HIGH_BAR,
                    rawVideoFile = rearVideo,
                    preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(rearSpec),
                    overrideScalePxPerCm = rearSpec.scalePxPerCm,
                    runGeminiDebrief = false
                )
            )
        }
        runBlocking {
            dao.insertCoachReport(
                CoachReportEntity(
                    setId = rearBundle.setId,
                    model = "gemini-4-carbon",
                    mode = "deep",
                    requestTokenEstimate = 30_000,
                    latencyMs = 15_000L,
                    rawJson = json.encodeToString(CoachReportDto.serializer(), sideDto),
                    summary = sideDto.summary,
                    issuesJson = json.encodeToString(ListSerializer(CoachReportIssueDto.serializer()), sideDto.issues),
                    positivesJson = """["Chest stayed upright"]""",
                    nextSetFocus = sideDto.nextSetFocus,
                    safetyFlag = false,
                    disagreementNotes = null,
                    cameraFeedback = null,
                    createdAt = clock.nowMs() + 1_000L
                )
            )
        }

        // Pure helper guards: rules-only & legacy source=MEASURED issues are ignored; non-squat has no rear note
        assertTrue(RepCardDepthTexts.aiHighDepthRepIndices("rules_only", listOf(sq1Issue)).isEmpty())
        assertTrue(
            RepCardDepthTexts.aiHighDepthRepIndices("deep", listOf(sq1Issue.copy(source = IssueSource.MEASURED))).isEmpty()
        )
        assertNull(RepCardDepthTexts.rearViewDepthNote(LiftType.DEADLIFT, CameraViewAngle.FRONT_REAR, phoneMeasuresDepth = false))

        controller.acknowledgeDisclaimer(175.0, "")
        composeRule.setContent { FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // Open side-view squat -> NO rear-view note; Rep 1 & 2 say "Depth: high (AI review)", Rep 3 says "Depth: not measured"
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("history_set_item_${sideBundle.setId}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_set_item_${sideBundle.setId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_post_set_review").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity?.id == sideBundle.setId &&
                controller.reviewDetailState.value.smoothedFrames.isNotEmpty()
        }
        assertTrue(
            "side view must not display rear-view depth note",
            composeRule.onAllNodesWithTag("review_rear_view_depth_note").fetchSemanticsNodes().isEmpty()
        )
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_depth_ai_high_1"))
        composeRule.onNodeWithTag("rep_depth_ai_high_1", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.DEPTH_HIGH_AI_REVIEW)
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_depth_ai_high_2"))
        composeRule.onNodeWithTag("rep_depth_ai_high_2", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.DEPTH_HIGH_AI_REVIEW)
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_depth_not_measured_3"))
        composeRule.onNodeWithTag("rep_depth_not_measured_3", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.DEPTH_NO_AI_FLAG)
        composeRule.onNodeWithTag("rep_checks_not_measured_3", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.HEELS_AND_LOCKOUT_NO_AI_FLAG)

        // Open rear-view squat -> displays rear-view note, rep cards stay "Depth: not measured"
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("history_set_item_${rearBundle.setId}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_set_item_${rearBundle.setId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_rear_view_depth_note").fetchSemanticsNodes().isNotEmpty() &&
                controller.reviewDetailState.value.setEntity?.id == rearBundle.setId
        }
        composeRule.onNodeWithTag("review_rear_view_depth_note", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.REAR_VIEW_DEPTH_NOTE)
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_depth_not_measured_1"))
        composeRule.onNodeWithTag("rep_depth_not_measured_1", useUnmergedTree = true)
            .assertTextEquals(RepCardDepthTexts.DEPTH_NOT_MEASURED)
    }

    @Test
    fun `Section 0 #3 gemMaxPhaseStills persists in DataStore and resets cleanly`() = runBlocking {
        assertEquals(24, settingsRepository.getThresholds().maxPhaseStills)
        settingsRepository.updateThreshold("gemMaxPhaseStills", 16.0)
        assertEquals(16, settingsRepository.getThresholds().maxPhaseStills)
        settingsRepository.resetThresholdsToDefaults()
        assertEquals(24, settingsRepository.getThresholds().maxPhaseStills)
    }

    @Test
    fun `M_CUE3 RepCardDepthTexts 3A copy, buildVideoIssueTargets consensus, and directional SQ-11 UI`() {
        // 1. Option 3A helper matrix
        org.junit.Assert.assertFalse(RepCardDepthTexts.hasRealAiReview(null))
        org.junit.Assert.assertFalse(RepCardDepthTexts.hasRealAiReview("rules_only"))
        assertTrue(RepCardDepthTexts.hasRealAiReview("deep"))
        assertEquals(
            RepCardDepthTexts.DEPTH_NO_AI_FLAG,
            RepCardDepthTexts.depthLineForRep(true, 3, setOf(1), isFrontOrRearView = false, hasRealAiReview = true)
        )
        assertEquals(
            RepCardDepthTexts.DEPTH_NOT_MEASURED,
            RepCardDepthTexts.depthLineForRep(true, 3, emptySet(), isFrontOrRearView = false, hasRealAiReview = false)
        )
        assertEquals(
            RepCardDepthTexts.DEPTH_NOT_MEASURED,
            RepCardDepthTexts.depthLineForRep(true, 3, emptySet(), isFrontOrRearView = true, hasRealAiReview = true)
        )
        assertEquals(
            RepCardDepthTexts.HEELS_AND_LOCKOUT_NO_AI_FLAG,
            RepCardDepthTexts.heelsAndLockoutLine(true, true, repIndex = 1, hasRealAiReview = true, isFrontOrRearView = false)
        )
        // If AI flagged SQ-4 on rep 2, do NOT falsely display "no AI flag" on rep 2
        assertEquals(
            RepCardDepthTexts.HEELS_AND_LOCKOUT_NOT_MEASURED,
            RepCardDepthTexts.heelsAndLockoutLine(
                true, true, repIndex = 2, hasRealAiReview = true, isFrontOrRearView = false, aiHeelsFlaggedReps = setOf(2)
            )
        )
        assertEquals(
            RepCardDepthTexts.HEELS_AND_LOCKOUT_NOT_MEASURED,
            RepCardDepthTexts.heelsAndLockoutLine(true, true, repIndex = 1, hasRealAiReview = true, isFrontOrRearView = true)
        )

        // 2. End-to-end rear-view squat with sq11PhoneHipShiftEnabled = 1.0: verify opt-in fault + directional rep cards
        val rearSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 2,
            injectedFaults = listOf(com.example.formcoach.core.dev.FaultInjection("SQ-11", 6.0, setOf(1)))
        )
        val video = File(tempDir, "rear_sq11.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val bundle = runBlocking {
            pass().processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BACK_SQUAT,
                    liftVariant = LiftVariant.HIGH_BAR,
                    rawVideoFile = video,
                    preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(rearSpec),
                    overrideScalePxPerCm = rearSpec.scalePxPerCm,
                    thresholds = ThresholdConfig.DEFAULTS.withOverride("sq11PhoneHipShiftEnabled", 1.0),
                    runGeminiDebrief = false
                )
            )
        }
        val dao = database.dao()
        val storedReps = runBlocking { dao.getRepsForSet(bundle.setId) }
        val rep1 = storedReps.first { it.repIndex == 1 }
        val rep2 = storedReps.first { it.repIndex == 2 }
        // Add a right-side (-6.0) fault & spoken cue log with measured=9.64 to verify both consensus & Voice Cues dialog
        val leftFault = runBlocking { dao.getFaultsForSet(bundle.setId).first { it.faultId == "SQ-11" } }
        val rightFault = leftFault.copy(id = 0L, repId = rep2.id, measuredValue = -6.0)
        // Same-sign consensus -> directional title; mixed-sign -> neutral fallback
        val sameSign = com.example.formcoach.ui.buildVideoIssueTargets(listOf(leftFault), storedReps, emptyList())
        assertEquals("Hips shifted toward your left side", sameSign.single { it.faultId == "SQ-11" }.title)
        val mixedSign = com.example.formcoach.ui.buildVideoIssueTargets(listOf(leftFault, rightFault), storedReps, emptyList())
        assertEquals("Hips shifted to one side", mixedSign.single { it.faultId == "SQ-11" }.title)

        runBlocking {
            dao.insertCueLogs(
                listOf(
                    com.example.formcoach.data.db.CueLogEntity(
                        setId = bundle.setId,
                        timestampMs = 4_000L,
                        faultIdOrEvent = "SQ-11",
                        text = com.example.formcoach.core.cues.CueLibrary.SQ11_SHIFT_LEFT_CUE,
                        triggerValues = "measured=9.64, threshold=3.5",
                        delivered = true,
                        suppressedReason = null,
                        spoken = true
                    )
                )
            )
        }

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
                controller.reviewDetailState.value.faults.isNotEmpty()
        }
        composeRule.onNodeWithTag("tab_reps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_flags_1"))
        composeRule.onNodeWithTag("rep_flags_1", useUnmergedTree = true)
            .assertTextEquals("⚠ Hips shifted toward your left side")
    }
}
