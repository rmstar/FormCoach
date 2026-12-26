package com.example.formcoach

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.EvaluationScorer
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.rules.BaselineCalculator
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.dev.CorpusBundleExporter
import com.example.formcoach.dev.LandmarkRecorder
import com.example.formcoach.dev.LandmarkReplayer
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.example.formcoach.pipeline.FileFrameSource
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.ReplaySpeedMode
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * PRD Section 15.2 (#2 Pipeline Integration Tests):
 * Runs the real FileFrameSource -> OfflinePosePass -> SetLocalizer -> RulesEngine -> CueArbiter ->
 * KinematicJsonBuilder -> FakeGeminiClient -> VideoProcessor -> Room DB pipeline without mocking
 * any stage under test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PipelineIntegrationTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var tempDir: File
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = File(context.cacheDir, "pipeline_it_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `REC-2 REC-4 REC-7 lead-in 0s 15s and 90s produce identical rep count faults and relative timestamps`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val clock = FakeClock(1_700_000_000_000L)
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = fakeGemini,
            clock = clock
        )

        val leadIns = listOf(0.0, 15.0, 90.0)
        val bundles = leadIns.map { leadInSec ->
            val spec = SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                fps = 30,
                leadInSec = leadInSec,
                leadOutSec = 8.0,
                includeTorsoCloseUpInLeadIn = leadInSec >= 15.0,
                includePasserByInLeadIn = leadInSec >= 15.0,
                injectedFaults = listOf(FaultInjection("DL-7", 1.85, setOf(2)))
            )

            // Feed through FileFrameSource (TEST-1)
            val generated = SyntheticLiftGenerator.generateRawFrames(spec)
            val rawVideoFile = File(tempDir, "deadlift_lead_${leadInSec.toInt()}s.mp4")
            val frameSource = FileFrameSource(
                frames = generated,
                speedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE,
                clock = clock
            )
            val recHandle = frameSource.startRecording(rawVideoFile)
            assertTrue(recHandle.outputFile.exists())
            val streamedFrames = frameSource.frameStream().toList()
            frameSource.stopRecording()

            pass.processRecordedSet(
                request = SetProcessingRequest(
                    liftType = LiftType.DEADLIFT,
                    liftVariant = LiftVariant.CONVENTIONAL,
                    loadKgOrLb = 140.0,
                    rawVideoFile = rawVideoFile,
                    preRecordedFrames = streamedFrames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24),
                    debriefMode = DebriefMode.DEEP
                )
            )
        }

        val baseline = bundles[0]
        assertEquals(3, baseline.localizedSet.stateMachineSnapshot.repCount)
        assertTrue(baseline.usedGemini)

        // GEM-3 / AGENTS.md Rule 6: Verify exact-frame OPTION_CLOSEST and <= 768px long edge
        assertEquals(12, baseline.phaseStills.size) // 3 reps * 4 phase stills
        for (still in baseline.phaseStills) {
            assertEquals(MediaMetadataRetriever.OPTION_CLOSEST, still.retrieverOptionUsed)
            assertTrue(max(still.widthPx, still.heightPx) <= VideoProcessor.MAX_PHASE_STILL_LONG_EDGE_PX)
            assertTrue(still.jpegBytes.isNotEmpty())
        }

        val baseFirstRepStart = baseline.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
        val baseFaultIds = baseline.ruleEvaluation.repEvaluations.flatMap { r -> r.faults.map { "${r.repNumber}:${it.faultId}" } }
        assertTrue("Expected DL-7 on rep 2, got $baseFaultIds", baseFaultIds.contains("2:DL-7"))

        for (other in bundles.drop(1)) {
            assertEquals(3, other.localizedSet.stateMachineSnapshot.repCount)
            val otherFaultIds = other.ruleEvaluation.repEvaluations.flatMap { r -> r.faults.map { "${r.repNumber}:${it.faultId}" } }
            assertEquals(baseFaultIds, otherFaultIds)

            val otherFirstRepStart = other.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
            for (i in 0 until 3) {
                val relBase = baseline.localizedSet.stateMachineSnapshot.completedReps[i].phaseTimestamps.repEndMs - baseFirstRepStart
                val relOther = other.localizedSet.stateMachineSnapshot.completedReps[i].phaseTimestamps.repEndMs - otherFirstRepStart
                assertTrue(
                    "Rep ${i + 1} relative end timestamp drifted by ${abs(relBase - relOther)}ms (> 2 frames @ 30fps)",
                    abs(relBase - relOther) <= 68L
                )
            }

            // REC-4: Verify Room persisted timestamps are in raw recording time t_rec (not clip-relative!)
            val dbReps = database.dao().getRepsForSet(other.setId)
            assertEquals(3, dbReps.size)
            val persistedRep1Ts = json.decodeFromString(PhaseTimestamps.serializer(), dbReps.first().phaseTimestampsJson)
            assertTrue(
                "Persisted repStartMs (${persistedRep1Ts.repStartMs}) must be >= trimmedStartMs (${other.trimmedVideoResult.actualSyncTrimStartMs}) in t_rec",
                persistedRep1Ts.repStartMs >= other.trimmedVideoResult.actualSyncTrimStartMs
            )

            // REC-5: Verify snippets persisted in t_rec and cut files exist
            assertTrue(other.snippets.isNotEmpty())
            for (snip in other.snippets) {
                assertTrue(snip.startTsRawMs >= other.trimmedVideoResult.actualSyncTrimStartMs)
                assertNotNull(snip.fileUri)
                assertTrue(File(snip.fileUri!!).exists())
            }
        }
    }

    @Test
    fun `All four lifts Squat Bench and OHP flow end-to-end into Room and Kinematic JSON`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini)

        val specs = listOf(
            SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.HIGH_BAR,
                repCount = 3,
                anthropometry = Anthropometry.TALL,
                leadInSec = 10.0,
                includeUnrackWalkoutInLeadIn = true,
                injectedFaults = listOf(FaultInjection("SQ-1", 0.5, setOf(1, 2)), FaultInjection("SQ-2", 1.75, setOf(2)))
            ),
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("BP-5", 30.0, setOf(1, 2)), FaultInjection("BP-3", 0.5, setOf(1, 2)))
            ),
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("OP-1", 20.0, setOf(2)), FaultInjection("OP-2", 10.5, setOf(2)))
            )
        )

        for (spec in specs) {
            val rawVideo = File(tempDir, "${spec.liftType.name.lowercase()}_raw.mp4")
            VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)
            val frames = SyntheticLiftGenerator.generateRawFrames(spec)

            val bundle = pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = spec.liftType,
                    liftVariant = spec.variant,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    // DPT-1: the squat's depth flag (SQ-1) flows into Room with the phone's reading switched on
                    thresholds = PHONE_DEPTH_ON,
                    appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 0)
                )
            )

            assertEquals(3, bundle.localizedSet.stateMachineSnapshot.repCount)
            assertTrue("Kinematic JSON must remain compact (<24KB)", bundle.kinematicJson.length < 24_000)
            val detectedIds = bundle.ruleEvaluation.repEvaluations.flatMap { it.faults.map { f -> f.faultId } }.toSet()
            for (injected in spec.injectedFaults) {
                assertTrue(
                    "Expected ${injected.faultId} in ${spec.liftType}, got $detectedIds",
                    detectedIds.contains(injected.faultId)
                )
            }

            // REC-6: retainUntrimmedRecordingHours == 0 deletes untrimmed raw video once trimmed clip exists
            val savedSet = database.dao().getSetById(bundle.setId)
            assertNotNull(savedSet)
            assertEquals(bundle.trimmedVideoResult.trimmedFile.absolutePath, savedSet!!.videoUri)
            assertFalse("Untrimmed raw video should be deleted per REC-6", rawVideo.exists())
        }

        // REC-6 default (24 h): the stored video is still the trimmed clip, and the untrimmed recording stays
        // beside it so a wrongly cut clip can be recovered.
        val keptSpec = specs.first()
        val keptRaw = File(tempDir, "kept_untrimmed_raw.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(keptRaw)
        val keptBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = keptSpec.liftType,
                liftVariant = keptSpec.variant,
                rawVideoFile = keptRaw,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(keptSpec),
                overrideScalePxPerCm = keptSpec.scalePxPerCm
            )
        )
        assertEquals(
            keptBundle.trimmedVideoResult.trimmedFile.absolutePath,
            database.dao().getSetById(keptBundle.setId)!!.videoUri
        )
        assertTrue("Untrimmed recording is kept by default (REC-6)", keptRaw.exists())
        assertEquals(
            keptRaw.absolutePath,
            com.example.formcoach.data.StorageRetentionManager
                .untrimmedRecordingFor(keptBundle.trimmedVideoResult.trimmedFile.absolutePath)?.absolutePath
        )
    }

    @Test
    fun `DEV-1 landmark recorder DEV-2 replayer DEV-4 live threshold override and DEV-6 fixture export`() = runBlocking {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 3,
            injectedFaults = listOf(FaultInjection("DL-7", 1.85, setOf(1, 2, 3)))
        )

        val savedLandmarkFile = LandmarkRecorder.generateAndSaveSyntheticFixture(
            outputDir = tempDir,
            name = "dl7_test",
            spec = spec
        )
        assertTrue(savedLandmarkFile.exists())
        val listed = LandmarkRecorder.listSavedLandmarkFiles(tempDir)
        assertTrue(listed.contains(savedLandmarkFile))

        val loadedStream = LandmarkStreamFile.fromJsonString(savedLandmarkFile.readText())
        assertEquals(LiftType.DEADLIFT, loadedStream.liftType)

        val replayer = LandmarkReplayer(FakeClock())
        // Replay with default threshold (1.5) -> DL-7 fires
        val defaultReplay = replayer.replaySavedFile(
            file = savedLandmarkFile,
            thresholds = ThresholdConfig.DEFAULTS
        )
        val defaultFaults = defaultReplay.ruleEvaluation.repEvaluations.flatMap { it.faults.map { f -> f.faultId } }
        assertTrue("DL-7 should fire at default threshold 1.5", defaultFaults.contains("DL-7"))

        // DEV-4: Relax DL-7 dual thresholds (rise ratio + back-angle drop) -> DL-7 no longer fires on exact same landmark file
        val relaxedThresholds = ThresholdConfig.DEFAULTS
            .withOverride("dl7MaxHipShoulderRiseRatio", 25.0)
            .withOverride("dl7MaxBackAngleDropDeg", 45.0)
        val relaxedReplay = replayer.replaySavedFile(
            file = savedLandmarkFile,
            thresholds = relaxedThresholds
        )
        val relaxedFaults = relaxedReplay.ruleEvaluation.repEvaluations.flatMap { it.faults.map { f -> f.faultId } }
        assertFalse("DL-7 should not fire when DL-7 thresholds are relaxed", relaxedFaults.contains("DL-7"))

        // DEV-6: Export fixture + ground-truth sidecar (zero video files)
        val exportDir = File(tempDir, "exported")
        val (landmarksOut, groundTruthOut) = LandmarkRecorder.exportSetAsTestFixture(
            landmarkFile = savedLandmarkFile,
            expectedRepCount = 3,
            expectedFaultIds = listOf("DL-7"),
            outputDir = exportDir
        )
        assertTrue(landmarksOut.exists())
        assertTrue(groundTruthOut.exists())
        assertTrue(groundTruthOut.readText().contains("\"expectedRepCount\":3"))
        assertTrue(groundTruthOut.readText().contains("\"DL-7\""))
    }

    @Test
    fun `M1 GEM-1 offline WIFI_ONLY queue drains on reconnect OVL-7 snippet spec and DEV-7 CorpusBundleExporter`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "m1_pipe_settings.preferences_pb") }
        )
        val canaryKey = "AIzaSy_M1_CANARY_KEY_MUST_BE_REDACTED_999999"
        val settingsRepo = SettingsRepository(
            dataStore = dataStore,
            apiKeyStore = InMemoryApiKeyStore(canaryKey)
        )
        val fakeNet = FakeNetworkStatusProvider()
        fakeNet.update(hasInternet = false, isUnmeteredWifi = false)

        val fakeGemini = FakeGeminiClient()
        val clock = FakeClock(1_760_000_000_000L)
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = fakeGemini,
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet,
            clock = clock
        )

        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 3,
            leadInSec = 5.0,
            injectedFaults = listOf(FaultInjection("DL-7", 1.90, setOf(2)))
        )
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(spec)
        val rawVideo = File(tempDir, "m1_queued_set.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)

        // 1. Offline under WIFI_ONLY -> set saved as status = "queued" with rules-only placeholder
        val queuedBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                liftVariant = LiftVariant.CONVENTIONAL,
                loadKgOrLb = 150.0,
                rawVideoFile = rawVideo,
                preRecordedFrames = rawFrames,
                overrideScalePxPerCm = spec.scalePxPerCm,
                appSettings = ModelAndAppSettings( retainUntrimmedRecordingHours = 24 )
            )
        )
        assertFalse(queuedBundle.usedGemini)
        assertEquals(0, fakeGemini.callCount)
        assertEquals("queued", database.dao().getSetById(queuedBundle.setId)?.status)
        assertEquals(1, database.dao().getQueuedSets().size)

        // Verify OVL-7 FaultEvidenceOverlaySpec is persisted in SnippetEntity.overlayConfigJson
        val initialSnippets = database.dao().getSnippetsForReport(queuedBundle.reportId)
        assertTrue(initialSnippets.isNotEmpty())
        val decodedSpec = json.decodeFromString(
            FaultEvidenceOverlaySpec.serializer(),
            initialSnippets.first().overlayConfigJson
        )
        assertEquals("DL-7", decodedSpec.faultId)
        assertTrue(decodedSpec.arrows.isNotEmpty() || decodedSpec.lines.isNotEmpty())

        // 2. Wi-Fi reconnects -> reanalyzeExistingSet drains queued set to "analyzed" via Gemini
        fakeNet.update(hasInternet = true, isUnmeteredWifi = true)
        var streamedText = ""
        val reanalyzedReport = pass.reanalyzeExistingSet(
            setId = queuedBundle.setId,
            mode = DebriefMode.DEEP,
            onStreamingSummary = { streamedText = it }
        )
        assertNotNull(reanalyzedReport)
        assertEquals(1, fakeGemini.callCount)
        assertTrue(streamedText.isNotBlank())
        assertEquals("analyzed", database.dao().getSetById(queuedBundle.setId)?.status)
        assertEquals(0, database.dao().getQueuedSets().size)

        // 3. Save blind ground-truth label (DEV-8) & export DEV-7 Corpus Bundle + Section 19 variant runner
        database.dao().upsertGroundTruthRepLabel(
            GroundTruthRepLabelEntity(
                setId = queuedBundle.setId,
                repNumber = 2,
                faultIdsJson = """["DL-7"]""",
                maxSeverity = 2,
                primaryFaultClipSec = 6.0,
                isDeliberateExaggeratedFault = true,
                freeTextNote = "Deliberate hip shoot on rep 2",
                labeledBeforeReportViewed = true,
                updatedAt = clock.nowMs()
            )
        )
        val corpusRoot = File(tempDir, "eval_corpus")
        val exported = CorpusBundleExporter.exportSetCorpusBundle(
            context = context,
            database = database,
            settingsRepository = settingsRepo,
            setId = queuedBundle.setId,
            variantTag = "static_8fps_low",
            outputRootDir = corpusRoot,
            clock = clock
        )
        assertNotNull(exported)
        assertTrue(File(exported!!.bundleDir, "trimmed.mp4").exists())
        assertTrue(File(exported.bundleDir, "landmarks.json").exists())
        assertTrue(File(exported.bundleDir, "kinematics.json").exists())
        assertTrue(File(exported.bundleDir, "rep_labels.json").exists())
        assertTrue(exported.manifestFile.exists())
        // SEC-1: Ensure canary API key never appears in exported corpus bundle or manifest
        for (f in exported.bundleDir.walkTopDown().filter { it.isFile }) {
            if (f.extension == "json" || f.extension == "jsonl") {
                assertFalse("SEC-1 violation in ${f.name}", f.readText().contains(canaryKey))
            }
        }
        val parsedManifest = EvaluationScorer.fromJsonLine(exported.manifestFile.readLines().first())
        assertEquals("gs://cdf-project-261000-formcoach-eval", parsedManifest.gcsTargetBucketUri)

        val variantSummaries = CorpusBundleExporter.rescoreSetAcrossVariants(
            setId = queuedBundle.setId,
            posePass = pass,
            database = database
        )
        assertEquals(CorpusBundleExporter.SECTION_19_VARIANTS.size, variantSummaries.size)
        val selected = EvaluationScorer.selectBestVariant(variantSummaries)
        assertNotNull(selected)

        dsScope.cancel()
    }

    @Test
    fun `M3 Section 15_3 Squat single high rep flags SQ-1 strictly on that rep across 0s 15s 90s walkouts and persists BASE-3 reference rep`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val clock = FakeClock(1_770_000_000_000L)
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini, clock = clock)

        val leadIns = listOf(0.0, 15.0, 90.0)
        val bundles = leadIns.map { leadSec ->
            val spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.HIGH_BAR,
                repCount = 5,
                fps = 30,
                leadInSec = leadSec,
                leadOutSec = 6.0,
                includeUnrackWalkoutInLeadIn = leadSec >= 15.0,
                includeTorsoCloseUpInLeadIn = leadSec >= 15.0,
                injectedFaults = listOf(FaultInjection("SQ-1", 0.5, setOf(3)))
            )
            val rawVideo = File(tempDir, "squat_lead_${leadSec.toInt()}s.mp4")
            VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)
            val frames = SyntheticLiftGenerator.generateRawFrames(spec)
            pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BACK_SQUAT,
                    liftVariant = LiftVariant.HIGH_BAR,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    // DPT-1 / Section 15: this row is the phone's depth reading, so it runs with the reading switched on
                    thresholds = PHONE_DEPTH_ON,
                    appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
                )
            )
        }

        val base = bundles.first()
        for ((idx, b) in bundles.withIndex()) {
            assertEquals("Expected 5 squat reps for leadIn=${leadIns[idx]}s", 5, b.localizedSet.stateMachineSnapshot.repCount)
            val sq1Reps = b.ruleEvaluation.repEvaluations
                .filter { r -> r.faults.any { it.faultId == "SQ-1" } }
                .map { it.repNumber }
            assertEquals("Section 15.3 #1: SQ-1 must fire strictly on rep 3 with 0 false positives on clean reps", listOf(3), sq1Reps)

            val dbReps = database.dao().getRepsForSet(b.setId)
            assertEquals(5, dbReps.size)
            val refReps = dbReps.filter { it.isReference }
            assertEquals("BASE-3: Exactly one rep must be persisted with isReference=true", 1, refReps.size)
            assertFalse("BASE-3: Faulted rep 3 must never be selected as reference rep", refReps.first().repIndex == 3)

            if (idx > 0) {
                val baseStart = base.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
                val curStart = b.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
                for (r in 0 until 5) {
                    val rel0 = base.localizedSet.stateMachineSnapshot.completedReps[r].phaseTimestamps.repEndMs - baseStart
                    val rel1 = b.localizedSet.stateMachineSnapshot.completedReps[r].phaseTimestamps.repEndMs - curStart
                    assertTrue("Squat rep ${r + 1} relative timestamp drift ${abs(rel0 - rel1)}ms > 68ms", abs(rel0 - rel1) <= 68L)
                }
            }
        }
    }

    @Test
    fun `M3 Squat auto-detects SSB Box Barbell Box SSB reconciles Gemini detected_variant and evaluates FRONT_REAR SQ-8 and SQ-11`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini)
        // M_VAR1: legacy opt-in phone squat auto-detect + immediate 1-set reconciliation path
        val legacySquatAutoThresholds = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + mapOf(
                "sqPhoneVariantAutoDetectEnabled" to 1.0,
                "sqAiVariantConfirmSets" to 1.0
            )
        )

        // 1. Auto-detect SSB, BOX_BARBELL, and BOX_SSB even when request starts at default HIGH_BAR (variantLockedByUser = false)
        for (targetVariant in listOf(LiftVariant.SSB, LiftVariant.BOX_BARBELL, LiftVariant.BOX_SSB)) {
            val spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = targetVariant,
                repCount = 3
            )
            val rawVideo = File(tempDir, "auto_${targetVariant.name.lowercase()}.mp4")
            VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)
            val frames = SyntheticLiftGenerator.generateRawFrames(spec)
            val bundle = pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BACK_SQUAT,
                    liftVariant = LiftVariant.HIGH_BAR,
                    variantLockedByUser = false,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    thresholds = legacySquatAutoThresholds
                )
            )
            val savedSet = database.dao().getSetById(bundle.setId)!!
            assertEquals("Expected auto-detected $targetVariant", targetVariant.name, savedSet.variant)
            val sq3Faults = bundle.ruleEvaluation.repEvaluations.flatMap { it.faults }.filter { it.faultId == "SQ-3" }
            assertTrue("Clean $targetVariant must not false-flag SQ-3 forward shift, got $sq3Faults", sq3Faults.isEmpty())
        }

        // 2. Reconcile kinematic SSB + visual Gemini variant when unlocked vs locked (VAR-2 / M_SQV2):
        // - Generic "box squat" (no bar type named) keeps kinematic SSB -> BOX_SSB
        // - Explicit straight-bar verdict ("BOX_BARBELL", "LOW_BAR") clears an unpinned kinematic SSB guess
        // - User pin keeps the bar type (straight bar, not SSB) and adds a box the AI visually sees
        val ssbSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, repCount = 3)
        val ssbFrames = SyntheticLiftGenerator.generateRawFrames(ssbSpec)

        fakeGemini.simulatedDetectedVariant = "box squat"
        val unlockedBoxVideo = File(tempDir, "reconcile_unlocked_box.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val reconciledBoxBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                variantLockedByUser = false,
                rawVideoFile = unlockedBoxVideo,
                preRecordedFrames = ssbFrames,
                overrideScalePxPerCm = ssbSpec.scalePxPerCm,
                thresholds = legacySquatAutoThresholds
            )
        )
        assertEquals("BOX_SSB", database.dao().getSetById(reconciledBoxBundle.setId)?.variant)

        fakeGemini.simulatedDetectedVariant = "LOW_BAR"
        val unlockedStraightVideo = File(tempDir, "reconcile_unlocked_straight.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val reconciledStraightBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                variantLockedByUser = false,
                rawVideoFile = unlockedStraightVideo,
                preRecordedFrames = ssbFrames,
                overrideScalePxPerCm = ssbSpec.scalePxPerCm,
                thresholds = legacySquatAutoThresholds
            )
        )
        assertEquals("HIGH_BAR", database.dao().getSetById(reconciledStraightBundle.setId)?.variant)

        fakeGemini.simulatedDetectedVariant = "BOX_BARBELL"
        val unlockedBoxBarbellVideo = File(tempDir, "reconcile_unlocked.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val reconciledBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                variantLockedByUser = false,
                rawVideoFile = unlockedBoxBarbellVideo,
                preRecordedFrames = ssbFrames,
                overrideScalePxPerCm = ssbSpec.scalePxPerCm,
                thresholds = legacySquatAutoThresholds
            )
        )
        assertEquals("BOX_BARBELL", database.dao().getSetById(reconciledBundle.setId)?.variant)

        val lockedVideo = File(tempDir, "reconcile_locked.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val lockedBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.LOW_BAR,
                variantLockedByUser = true,
                rawVideoFile = lockedVideo,
                preRecordedFrames = ssbFrames,
                overrideScalePxPerCm = ssbSpec.scalePxPerCm,
                thresholds = legacySquatAutoThresholds
            )
        )
        // User pin keeps the bar type (straight bar, not SSB); the box the AI visually sees is added on top
        assertEquals("BOX_BARBELL", database.dao().getSetById(lockedBundle.setId)?.variant)
        fakeGemini.simulatedDetectedVariant = null

        // 3. FRONT_REAR camera view detects SQ-8 (knee cave) & SQ-11 (left hip shift) with directional plain-English coaching + OVL-7 specs
        val frontSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            injectedFaults = listOf(
                FaultInjection("SQ-8", 1.0, setOf(2)),
                FaultInjection("SQ-11", 6.0, setOf(3))
            )
        )
        val frontVideo = File(tempDir, "front_squat.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val frontBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                rawVideoFile = frontVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(frontSpec),
                overrideScalePxPerCm = frontSpec.scalePxPerCm,
                // ADR 19 / M_CUE3: opt into phone SQ-11 to verify directional FRONT_REAR SQ-11 reporting.
                thresholds = ThresholdConfig.DEFAULTS.withOverride("sq11PhoneHipShiftEnabled", 1.0)
            )
        )
        val frontFaultIds = frontBundle.ruleEvaluation.repEvaluations.flatMap { it.faults.map { f -> f.faultId } }.toSet()
        assertTrue("Expected SQ-8 in FRONT_REAR squat, got $frontFaultIds", frontFaultIds.contains("SQ-8"))
        assertTrue("Expected SQ-11 in FRONT_REAR squat, got $frontFaultIds", frontFaultIds.contains("SQ-11"))
        val sq11Issue = frontBundle.coachReport.issues.firstOrNull { it.id == "SQ-11" }
        assertNotNull(sq11Issue)
        assertTrue("Expected directional left-shift title/observation, got ${sq11Issue!!.title} / ${sq11Issue.whatISee}",
            sq11Issue.title.contains("Left", ignoreCase = true) || sq11Issue.whatISee.contains("left", ignoreCase = true)
        )
    }

    @Test
    fun `M3 BASE-1 BASE-2 persisted BaselineEntity calibrates subsequent sets in OfflinePosePass`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini)

        // 1. Record a clean Low-Bar Squat set and calibrate a PersonalBaseline in Room
        val calSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.LOW_BAR, repCount = 3)
        val calVideo = File(tempDir, "cal_lowbar.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val calBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.LOW_BAR,
                variantLockedByUser = true,
                rawVideoFile = calVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(calSpec),
                overrideScalePxPerCm = calSpec.scalePxPerCm
            )
        )
        val calibrated = BaselineCalculator.buildFromSet(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.LOW_BAR,
            reps = calBundle.localizedSet.stateMachineSnapshot.completedReps,
            repEvaluations = calBundle.ruleEvaluation.repEvaluations,
            nearSide = calBundle.localizedSet.nearSide,
            scalePxPerCm = calBundle.localizedSet.scalePxPerCm
        )
        assertNotNull(calibrated)
        database.dao().insertBaseline(
            BaselineEntity(
                lifterId = 1L,
                lift = LiftType.BACK_SQUAT.name,
                variant = LiftVariant.LOW_BAR.name,
                startAnglesJson = BaselineCalculator.encodeStartAnglesJson(calibrated!!.startAngles),
                romCm = calibrated.romCm,
                referenceRepId = database.dao().getRepsForSet(calBundle.setId).first { it.isReference }.id,
                normalizedLandmarkSequenceJson = BaselineCalculator.encodeSequenceJson(calibrated.normalizedSequence),
                createdAt = 1_770_000_100_000L
            )
        )

        // 2. Subsequent clean Low-Bar set automatically loads stored BaselineEntity from Room without passing request.personalBaseline
        val nextVideo = File(tempDir, "next_lowbar.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val nextBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.LOW_BAR,
                variantLockedByUser = true,
                rawVideoFile = nextVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(calSpec),
                overrideScalePxPerCm = calSpec.scalePxPerCm
            )
        )
        assertEquals(3, nextBundle.localizedSet.stateMachineSnapshot.repCount)
        assertTrue(nextBundle.ruleEvaluation.repEvaluations.all { it.faults.isEmpty() })
    }

    @Test
    fun `M4 Section 15_3_4 Overhead Press single layback rep flags OP-1 strictly on that rep across 0s 15s 90s lead-ins and persists BASE-3 reference rep`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val clock = FakeClock(1_780_000_000_000L)
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini, clock = clock)

        val leadIns = listOf(0.0, 15.0, 90.0)
        val bundles = leadIns.map { leadSec ->
            val spec = SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                repCount = 5,
                fps = 30,
                leadInSec = leadSec,
                leadOutSec = 6.0,
                includeUnrackWalkoutInLeadIn = leadSec >= 15.0,
                includeTorsoCloseUpInLeadIn = leadSec >= 15.0,
                injectedFaults = listOf(FaultInjection("OP-1", 21.0, setOf(3)))
            )
            val rawVideo = File(tempDir, "ohp_lead_${leadSec.toInt()}s.mp4")
            VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)
            val frames = SyntheticLiftGenerator.generateRawFrames(spec)
            pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.OVERHEAD_PRESS,
                    liftVariant = LiftVariant.STRICT_PRESS,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = spec.scalePxPerCm,
                    appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
                )
            )
        }

        val base = bundles.first()
        for ((idx, b) in bundles.withIndex()) {
            assertEquals("Expected 5 OHP reps for leadIn=${leadIns[idx]}s", 5, b.localizedSet.stateMachineSnapshot.repCount)
            val op1Reps = b.ruleEvaluation.repEvaluations
                .filter { r -> r.faults.any { it.faultId == "OP-1" } }
                .map { it.repNumber }
            assertEquals("Section 15.3 #4: OP-1 must fire strictly on rep 3 with 0 false positives on clean reps", listOf(3), op1Reps)
            val otherFaults = b.ruleEvaluation.repEvaluations
                .filter { it.repNumber != 3 }
                .flatMap { it.faults }
            assertTrue("Expected 0 false positives on clean OHP reps, got $otherFaults", otherFaults.isEmpty())

            val dbReps = database.dao().getRepsForSet(b.setId)
            assertEquals(5, dbReps.size)
            val refReps = dbReps.filter { it.isReference }
            assertEquals("BASE-3: Exactly one rep must be persisted with isReference=true", 1, refReps.size)
            assertFalse("BASE-3: Faulted rep 3 must never be selected as reference rep", refReps.first().repIndex == 3)

            val snippets = database.dao().getSnippetsForReport(b.reportId)
            assertTrue(snippets.isNotEmpty())
            val op1Overlay = json.decodeFromString(FaultEvidenceOverlaySpec.serializer(), snippets.first().overlayConfigJson)
            assertEquals("OP-1", op1Overlay.faultId)
            assertFalse(op1Overlay.isVisualOnly)

            if (idx > 0) {
                val baseStart = base.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
                val curStart = b.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
                for (r in 0 until 5) {
                    val rel0 = base.localizedSet.stateMachineSnapshot.completedReps[r].phaseTimestamps.repEndMs - baseStart
                    val rel1 = b.localizedSet.stateMachineSnapshot.completedReps[r].phaseTimestamps.repEndMs - curStart
                    assertTrue("OHP rep ${r + 1} relative timestamp drift ${abs(rel0 - rel1)}ms > 68ms", abs(rel0 - rel1) <= 68L)
                }
            }
        }
    }

    @Test
    fun `M4 Overhead Press auto-detects Push Press vs Strict Press reconciles Gemini detected_variant and evaluates FRONT_REAR OP-8`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini)

        // 1. Auto-detect PUSH_PRESS when unlocked -> exempts OP-5 leg drive with 0 false positives
        val pushSpec = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.PUSH_PRESS, repCount = 3)
        val pushVideo = File(tempDir, "auto_push_press.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val pushBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                variantLockedByUser = false,
                rawVideoFile = pushVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(pushSpec),
                overrideScalePxPerCm = pushSpec.scalePxPerCm
            )
        )
        assertEquals("PUSH_PRESS", database.dao().getSetById(pushBundle.setId)?.variant)
        assertTrue(pushBundle.ruleEvaluation.repEvaluations.all { it.faults.isEmpty() })

        // 2. Gemini reconciliation: rejects PUSH_PRESS on 0-dip strict set, accepts on moderate-dip set, honors user pin
        fakeGemini.simulatedDetectedVariant = "PUSH_PRESS"
        val strictSpec = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.STRICT_PRESS, repCount = 3)
        val strictVideo = File(tempDir, "strict_no_dip.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val strictBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                variantLockedByUser = false,
                rawVideoFile = strictVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(strictSpec),
                overrideScalePxPerCm = strictSpec.scalePxPerCm
            )
        )
        assertEquals("STRICT_PRESS", database.dao().getSetById(strictBundle.setId)?.variant)

        val pinnedStrictVideo = File(tempDir, "pinned_strict.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val pinnedBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                variantLockedByUser = true,
                rawVideoFile = pinnedVideo(pinnedStrictVideo),
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(pushSpec),
                overrideScalePxPerCm = pushSpec.scalePxPerCm
            )
        )
        assertEquals("STRICT_PRESS", database.dao().getSetById(pinnedBundle.setId)?.variant)
        assertTrue("Pinned STRICT_PRESS must flag OP-5 when lifter uses 26 deg push-press dip",
            pinnedBundle.ruleEvaluation.repEvaluations.all { r -> r.faults.any { it.faultId == "OP-5" } }
        )
        fakeGemini.simulatedDetectedVariant = null

        // 3. FRONT_REAR Overhead Press detects OP-8 bar tilt with directional arm-lag coaching + geometric OVL-7 overlay
        val frontOhpSpec = SyntheticSetSpec(
            liftType = LiftType.OVERHEAD_PRESS,
            variant = LiftVariant.STRICT_PRESS,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            injectedFaults = listOf(FaultInjection("OP-8", 6.5, setOf(2)))
        )
        val frontVideo = File(tempDir, "front_ohp.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val frontBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                rawVideoFile = frontVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(frontOhpSpec),
                overrideScalePxPerCm = frontOhpSpec.scalePxPerCm
            )
        )
        val frontFaultIds = frontBundle.ruleEvaluation.repEvaluations.flatMap { it.faults.map { f -> f.faultId } }.toSet()
        assertTrue("Expected OP-8 in FRONT_REAR overhead press, got $frontFaultIds", frontFaultIds.contains("OP-8"))
        val op8Issue = frontBundle.coachReport.issues.firstOrNull { it.id == "OP-8" }
        assertNotNull(op8Issue)
        assertTrue(
            "Expected directional Right Arm Lagged title/cue, got ${op8Issue!!.title} / ${op8Issue.whatISee}",
            op8Issue.title.contains("Right", ignoreCase = true) || op8Issue.whatISee.contains("right", ignoreCase = true)
        )
    }

    @Test
    fun `M5 Section 15_3_5 Bench Press single flared-touch rep flags BP-1 strictly on that rep across 0s 15s 90s lead-ins and persists BASE-3 reference rep`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val clock = FakeClock(1_790_000_000_000L)
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini, clock = clock)

        val leadIns = listOf(0.0, 15.0, 90.0)
        val bundles = leadIns.map { leadSec ->
            val spec = SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 5,
                fps = 30,
                leadInSec = leadSec,
                leadOutSec = 6.0,
                includeUnrackWalkoutInLeadIn = leadSec >= 15.0,
                includeTorsoCloseUpInLeadIn = leadSec >= 15.0,
                includePasserByInLeadIn = leadSec >= 15.0,
                injectedFaults = listOf(FaultInjection("BP-1", 0.5, setOf(3)))
            )
            val rawVideo = File(tempDir, "bp_lead_${leadSec.toInt()}s.mp4")
            VideoProcessor.writeSyntheticTestMp4IfNeeded(rawVideo)
            val frames = SyntheticLiftGenerator.generateRawFrames(spec)
            pass.processRecordedSet(
                SetProcessingRequest(
                    liftType = LiftType.BENCH_PRESS,
                    liftVariant = LiftVariant.FLAT_BENCH,
                    lifterHeightCm = spec.anthropometry.heightCm,
                    rawVideoFile = rawVideo,
                    preRecordedFrames = frames,
                    overrideScalePxPerCm = if (leadSec == 0.0) null else spec.scalePxPerCm,
                    appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
                )
            )
        }

        val base = bundles.first()
        for ((idx, b) in bundles.withIndex()) {
            assertEquals("Expected 5 Bench reps for leadIn=${leadIns[idx]}s", 5, b.localizedSet.stateMachineSnapshot.repCount)
            val bp1Reps = b.ruleEvaluation.repEvaluations
                .filter { r -> r.faults.any { it.faultId == "BP-1" } }
                .map { it.repNumber }
            assertEquals("Section 15.3 #5: BP-1 must fire strictly on rep 3 with 0 false positives on clean reps", listOf(3), bp1Reps)
            val otherFaults = b.ruleEvaluation.repEvaluations
                .filter { it.repNumber != 3 }
                .flatMap { it.faults }
            assertTrue("Expected 0 false positives on clean Bench reps, got $otherFaults", otherFaults.isEmpty())

            val dbReps = database.dao().getRepsForSet(b.setId)
            assertEquals(5, dbReps.size)
            val refReps = dbReps.filter { it.isReference }
            assertEquals("BASE-3: Exactly one rep must be persisted with isReference=true", 1, refReps.size)
            assertFalse("BASE-3: Faulted rep 3 must never be selected as reference rep", refReps.first().repIndex == 3)

            val snippets = database.dao().getSnippetsForReport(b.reportId)
            assertTrue(snippets.isNotEmpty())
            val bp1Overlay = json.decodeFromString(FaultEvidenceOverlaySpec.serializer(), snippets.first().overlayConfigJson)
            assertEquals("BP-1", bp1Overlay.faultId)
            assertFalse(bp1Overlay.isVisualOnly)

            if (idx > 0) {
                val baseStart = base.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
                val curStart = b.localizedSet.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
                for (r in 0 until 5) {
                    val rel0 = base.localizedSet.stateMachineSnapshot.completedReps[r].phaseTimestamps.repEndMs - baseStart
                    val rel1 = b.localizedSet.stateMachineSnapshot.completedReps[r].phaseTimestamps.repEndMs - curStart
                    assertTrue("Bench rep ${r + 1} relative timestamp drift ${abs(rel0 - rel1)}ms > 68ms", abs(rel0 - rel1) <= 68L)
                }
            }
        }
    }

    @Test
    fun `M5 Bench Press auto-detects Paused and Incline Bench reconciles Gemini detected_variant and evaluates FRONT_REAR BP-8`() = runBlocking {
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(context = context, database = database, geminiClient = fakeGemini)

        // 1. Auto-detect PAUSED_BENCH and INCLINE_BENCH when unlocked -> 0 false positives
        val pausedSpec = SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.PAUSED_BENCH, repCount = 3)
        val pausedVideo = File(tempDir, "auto_paused_bench.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val pausedBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.FLAT_BENCH,
                variantLockedByUser = false,
                lifterHeightCm = pausedSpec.anthropometry.heightCm,
                rawVideoFile = pausedVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(pausedSpec),
                overrideScalePxPerCm = null
            )
        )
        assertEquals("PAUSED_BENCH", database.dao().getSetById(pausedBundle.setId)?.variant)
        assertTrue(pausedBundle.ruleEvaluation.repEvaluations.all { it.faults.isEmpty() })

        val inclineSpec = SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.INCLINE_BENCH, repCount = 3)
        val inclineVideo = File(tempDir, "auto_incline_bench.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val inclineBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.FLAT_BENCH,
                variantLockedByUser = false,
                lifterHeightCm = inclineSpec.anthropometry.heightCm,
                rawVideoFile = inclineVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(inclineSpec),
                overrideScalePxPerCm = null
            )
        )
        assertEquals("INCLINE_BENCH", database.dao().getSetById(inclineBundle.setId)?.variant)
        assertTrue(inclineBundle.ruleEvaluation.repEvaluations.all { it.faults.isEmpty() })

        // 2. Gemini reconciliation: accepts CLOSE_GRIP_BENCH on sagittal flat set, rejects PAUSED_BENCH on touch-and-go set, honors user pin
        fakeGemini.simulatedDetectedVariant = "CLOSE_GRIP_BENCH"
        val flatSpec = SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.FLAT_BENCH, repCount = 3)
        val closeGripVideo = File(tempDir, "gemini_close_grip.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val closeGripBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.FLAT_BENCH,
                variantLockedByUser = false,
                lifterHeightCm = flatSpec.anthropometry.heightCm,
                rawVideoFile = closeGripVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(flatSpec),
                overrideScalePxPerCm = flatSpec.scalePxPerCm
            )
        )
        assertEquals("CLOSE_GRIP_BENCH", database.dao().getSetById(closeGripBundle.setId)?.variant)

        fakeGemini.simulatedDetectedVariant = "PAUSED_BENCH"
        val tngVideo = File(tempDir, "tng_reject_paused.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val tngBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.FLAT_BENCH,
                variantLockedByUser = false,
                lifterHeightCm = flatSpec.anthropometry.heightCm,
                rawVideoFile = tngVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(flatSpec),
                overrideScalePxPerCm = flatSpec.scalePxPerCm
            )
        )
        assertEquals("FLAT_BENCH", database.dao().getSetById(tngBundle.setId)?.variant)

        val pinnedPausedVideo = File(tempDir, "pinned_paused.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val pinnedPausedBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.PAUSED_BENCH,
                variantLockedByUser = true,
                lifterHeightCm = flatSpec.anthropometry.heightCm,
                rawVideoFile = pinnedVideo(pinnedPausedVideo),
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(flatSpec),
                overrideScalePxPerCm = flatSpec.scalePxPerCm
            )
        )
        assertEquals("PAUSED_BENCH", database.dao().getSetById(pinnedPausedBundle.setId)?.variant)
        assertTrue(
            "Pinned PAUSED_BENCH must flag BP-5 when lifter skips chest pause",
            pinnedPausedBundle.ruleEvaluation.repEvaluations.all { r -> r.faults.any { it.faultId == "BP-5" } }
        )
        fakeGemini.simulatedDetectedVariant = null

        // 3. FRONT_REAR Bench Press detects BP-8 bar tilt with directional arm-lag coaching + geometric OVL-7 overlay
        val frontBenchSpec = SyntheticSetSpec(
            liftType = LiftType.BENCH_PRESS,
            variant = LiftVariant.FLAT_BENCH,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            repCount = 3,
            injectedFaults = listOf(FaultInjection("BP-8", 6.5, setOf(2)))
        )
        val frontBenchVideo = File(tempDir, "front_bench.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        val frontBenchBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BENCH_PRESS,
                liftVariant = LiftVariant.FLAT_BENCH,
                rawVideoFile = frontBenchVideo,
                preRecordedFrames = SyntheticLiftGenerator.generateRawFrames(frontBenchSpec),
                overrideScalePxPerCm = frontBenchSpec.scalePxPerCm
            )
        )
        val frontFaultIds = frontBenchBundle.ruleEvaluation.repEvaluations.flatMap { it.faults.map { f -> f.faultId } }.toSet()
        assertTrue("Expected BP-8 in FRONT_REAR bench press, got $frontFaultIds", frontFaultIds.contains("BP-8"))
        val bp8Issue = frontBenchBundle.coachReport.issues.firstOrNull { it.id == "BP-8" }
        assertNotNull(bp8Issue)
        assertTrue(
            "Expected directional Right Arm Lagged title/cue, got ${bp8Issue!!.title} / ${bp8Issue.whatISee}",
            bp8Issue.title.contains("Right", ignoreCase = true) || bp8Issue.whatISee.contains("right", ignoreCase = true)
        )
    }

    @Test
    fun `FB-2 a set in which the phone finds no rep goes to the AI review at set end and shows the AI count`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "fb2_no_reps_settings.preferences_pb") }
        )
        val settingsRepo = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore("AIzaSy_FB2_TEST_KEY"))
        val fakeNet = FakeNetworkStatusProvider()
        fakeNet.update(hasInternet = true, isUnmeteredWifi = true)
        val fakeGemini = FakeGeminiClient().apply { simulatedObservedRepCount = 8 }
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = fakeGemini,
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet,
            clock = FakeClock(1_760_000_000_000L)
        )
        // The lifter is in the picture for the whole recording, but the tracking never shows a rep.
        val standing = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 1))
            .first { it.numPosesDetected >= 1 }
        val frames = List(240) { i -> standing.copy(frameIndex = i, timestampMs = i * 33L) }
        val video = File(tempDir, "fb2_no_reps.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)
        if (video.length() <= 40_000L) video.appendBytes(ByteArray(48_000))

        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                loadKgOrLb = 95.0,
                rawVideoFile = video,
                preRecordedFrames = frames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        assertEquals("the AI review is started at set end, not on the next app start", 1, fakeGemini.callCount)
        assertTrue(bundle.usedGemini)
        val set = database.dao().getSetById(bundle.setId)!!
        assertTrue(database.dao().getRepsForSet(bundle.setId).none { it.counted })
        assertEquals("AI_ESTIMATE", set.analysisSource)
        assertEquals("NO_REPS_FOUND", set.analysisReason)
        assertEquals(8, set.countOnlyReps)

        // A recording too small to hold a set is not sent anywhere.
        val stub = File(tempDir, "fb2_stub.mp4").apply { writeBytes(ByteArray(2_000) { 0x42 }) }
        val stubBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                loadKgOrLb = 95.0,
                rawVideoFile = stub,
                preRecordedFrames = frames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        assertEquals(1, fakeGemini.callCount)
        assertFalse(stubBundle.usedGemini)
    }

    @Test
    fun `OPS-5 a press set whose size cannot be judged is stored as a count with the size as the reason`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "ops5_settings.preferences_pb") }
        )
        val settingsRepo = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore("AIzaSy_OPS5_TEST_KEY"))
        val fakeNet = FakeNetworkStatusProvider()
        fakeNet.update(hasInternet = false, isUnmeteredWifi = false)
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = FakeGeminiClient(),
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet,
            clock = FakeClock(1_760_000_000_000L)
        )
        val armIdx = setOf(11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22)
        // The tracker draws the body too small in stretches covering about half of the recording.
        val frames = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 5))
            .mapIndexed { n, f ->
                if ((n / 30) % 2 != 0) return@mapIndexed f
                val cx = (f.imageLandmarks[11].x + f.imageLandmarks[12].x) / 2.0
                val cy = (f.imageLandmarks[11].y + f.imageLandmarks[12].y) / 2.0
                f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                    if (i in armIdx) lm else lm.copy(x = cx + (lm.x - cx) * 0.7, y = cy + (lm.y - cy) * 0.7)
                })
            }
        val video = File(tempDir, "ops5_press.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)

        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.OVERHEAD_PRESS,
                liftVariant = LiftVariant.STRICT_PRESS,
                loadKgOrLb = 95.0,
                rawVideoFile = video,
                preRecordedFrames = frames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        val set = database.dao().getSetById(bundle.setId)!!
        assertEquals("the count stands", 5, set.countOnlyReps)
        assertTrue("no measured rep is stored", database.dao().getRepsForSet(bundle.setId).isEmpty())
        assertEquals("SIZE_UNKNOWN", set.analysisReason)
        assertEquals("NOT_ANALYZED", set.analysisSource)
        val report = database.dao().getLatestReportForSet(bundle.setId)!!
        assertEquals("Counted 5 overhead press reps. Bar speed and form checks weren't possible for this set.", report.summary)
    }

    @Test
    fun `PLT-1 PLT-4 PLT-5 Gemini rep times plus real BarbellPlateTracker populates Reps, Speed and Bar Path when MediaPipe finds 0 reps, and falls back for non-standard plates`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "plt4_settings.preferences_pb") }
        )
        val settingsRepo = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore("AIzaSy_PLT4_TEST_KEY"))
        val fakeNet = FakeNetworkStatusProvider().apply { update(hasInternet = true, isUnmeteredWifi = true) }

        // Build synthetic 2-rep squat RgbFrames (200x320, yellow 45 cm plate, 54 px diameter => 1.2 px/cm, 54 cm ROM)
        val w = 200
        val h = 320
        val radius = 27.0
        val scale = (2.0 * radius) / 45.0
        val topY = 95.0
        val botY = topY + 54.0 * scale
        val rgbFrames = mutableListOf<com.example.formcoach.core.pose.RgbFrame>()
        val repTimeDtos = mutableListOf<com.example.formcoach.core.gemini.IssueTimestampRangeDto>()
        var tMs = 0L
        fun drawFrame(ts: Long, cx: Double, cy: Double): com.example.formcoach.core.pose.RgbFrame {
            val buf = ByteArray(w * h * 3)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val p = (y * w + x) * 3
                    val d = kotlin.math.hypot(x - cx, y - cy)
                    if (d <= radius) {
                        val isHub = d < radius * 0.22
                        buf[p] = (if (isHub) 150 else 235).toByte()
                        buf[p + 1] = (if (isHub) 155 else 200).toByte()
                        buf[p + 2] = (if (isHub) 160 else 30).toByte()
                    } else {
                        buf[p] = 105.toByte()
                        buf[p + 1] = 108.toByte()
                        buf[p + 2] = 114.toByte()
                    }
                }
            }
            return com.example.formcoach.core.pose.RgbFrame(ts, w, h, buf)
        }
        repeat(10) { rgbFrames += drawFrame(tMs, 110.0, topY); tMs += 33L }
        repeat(2) {
            val rs = tMs
            for (k in 0..36) {
                val frac = k / 36.0
                rgbFrames += drawFrame(tMs, 110.0 + 3.0 * scale * kotlin.math.sin(Math.PI * frac), topY + (botY - topY) * frac)
                tMs += 33L
            }
            for (k in 1..30) {
                val frac = k / 30.0
                rgbFrames += drawFrame(tMs, 110.0 + 3.0 * scale * kotlin.math.sin(Math.PI * (1.0 - frac)), botY - (botY - topY) * frac)
                tMs += 33L
            }
            repTimeDtos += com.example.formcoach.core.gemini.IssueTimestampRangeDto(rs / 1000.0, (tMs - 33L) / 1000.0)
            repeat(10) { rgbFrames += drawFrame(tMs, 110.0, topY); tMs += 33L }
        }

        // Runner that feeds our synthetic frames through the REAL BarbellPlateTracker (never mocked)
        val realTrackerRunner = object : com.example.formcoach.pipeline.PlateTrackRunner {
            override fun extractAnchorJpegBytes(videoFile: File, anchorTimestampRawMs: Long, clipOriginRawMs: Long): ByteArray = ByteArray(64) { 0x42 }
            override fun findPeakMotionAnchorRawMs(videoFile: File, clipOriginRawMs: Long): Pair<Long, Long> =
                rgbFrames[12].timestampMs to rgbFrames[46].timestampMs
            override fun trackPlate(
                videoFile: File,
                anchorBox: com.example.formcoach.core.gemini.PlateAnchorBox,
                repWindowsRawMs: List<com.example.formcoach.core.gemini.AiRepTime>,
                liftType: LiftType,
                clipOriginRawMs: Long,
                timeMapping: com.example.formcoach.core.time.RecordingTimeMapping,
                thresholds: ThresholdConfig,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                preferWaveSegmentation: Boolean
            ): com.example.formcoach.core.pose.PlateTrackedSetResult {
                val (samples, plateH) = com.example.formcoach.core.pose.BarbellPlateTracker.trackBatch(rgbFrames, anchorBox, thresholds)
                return com.example.formcoach.core.pose.BarbellPlateTracker.extractReps(
                    samples = samples,
                    repWindowsRawMs = repWindowsRawMs,
                    liftType = liftType,
                    plateHeightPx = plateH,
                    isStandard45cm = anchorBox.isStandard45cm,
                    timeMapping = timeMapping,
                    thresholds = thresholds,
                    anchorBox = anchorBox,
                    poseScaleInTrackFramePxPerCm = poseScaleNormPerCm?.times(h.toDouble()),
                    poseSizeReliable = poseSizeReliable,
                    preferWaveSegmentation = preferWaveSegmentation
                )
            }
        }

        val fakeGemini = FakeGeminiClient().apply {
            simulatedObservedRepCount = 2
            simulatedRepTimes = repTimeDtos
            simulatedPlateAnchor = com.example.formcoach.core.gemini.PlateAnchorBox(
                timestampMs = 0L,
                left = (110.0 - radius) / w,
                top = (botY - radius) / h,
                right = (110.0 + radius) / w,
                bottom = (botY + radius) / h,
                isStandard45cm = true,
                estimatedDiameterCm = 45.0,
                diameterConfidence = "HIGH",
                label = "yellow 45 cm plate"
            )
        }
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = fakeGemini,
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet,
            clock = FakeClock(1_760_000_000_000L),
            plateTrackRunner = realTrackerRunner
        )
        // MediaPipe briefly sees the lifter walk in (5 frames < opSizeMinStandingFrames=15 -> size unreliable)
        // then loses sight of the lifter behind the rack (0 reps measured on-device).
        val standing = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1))
            .first { it.numPosesDetected >= 1 }
        val occludedPoseFrames = List(rgbFrames.size) { i ->
            standing.copy(frameIndex = i, timestampMs = i * 33L, numPosesDetected = if (i < 5) 1 else 0)
        }
        val video = File(tempDir, "plt4_squat.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)
        if (video.length() <= 40_000L) video.appendBytes(ByteArray(48_000))

        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 205.0,
                rawVideoFile = video,
                preRecordedFrames = occludedPoseFrames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        assertEquals(1, fakeGemini.plateLocatorCallCount)
        assertEquals(ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID, fakeGemini.recordedPlateLocatorRequests.first().modelId)
        val savedSet = database.dao().getSetById(bundle.setId)!!
        assertEquals("PLATE_TRACKED", savedSet.analysisSource)
        assertEquals("NONE", savedSet.analysisReason)
        assertEquals(0, savedSet.countOnlyReps)
        assertTrue(!savedSet.aiPlateBoxJson.isNullOrBlank())
        val savedReps = database.dao().getRepsForSet(bundle.setId)
        assertEquals(2, savedReps.size)
        for (rep in savedReps) {
            assertTrue(rep.counted)
            assertTrue("expected ~54 cm ROM, got ${rep.romCm}", rep.romCm in 48.0..60.0)
            assertTrue("expected ~0.55 m/s speed, got ${rep.meanVelocityMpS}", rep.meanVelocityMpS in 0.45..0.65)
            assertTrue("expected populated barPathJson", rep.barPathJson.length > 40)
        }

        // PLT-9 / PLT-10: Pure plate-wave segmentation + peak-motion anchor succeeds even when MediaPipe sees 0
        // poses AND Gemini rep_times is empty (or observed_rep_count is off by 1, e.g. Set 70)!
        fakeGemini.simulatedObservedRepCount = 3
        fakeGemini.simulatedRepTimes = emptyList()
        val waveBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 185.0,
                rawVideoFile = video,
                preRecordedFrames = occludedPoseFrames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        val waveSet = database.dao().getSetById(waveBundle.setId)!!
        assertEquals("PLATE_TRACKED", waveSet.analysisSource)
        assertEquals(2, database.dao().getRepsForSet(waveBundle.setId).size)

        // PLT-10: 3-model fallback chain — primary locator returns http_503 -> automatically falls back to Flash
        fakeGemini.simulatedPlateFailureByModel = mapOf(
            ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID to "http_503"
        )
        val fallbackModelCallsBefore = fakeGemini.plateLocatorCallCount
        val modelFallbackBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 185.0,
                rawVideoFile = video,
                preRecordedFrames = occludedPoseFrames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        assertEquals("PLATE_TRACKED", database.dao().getSetById(modelFallbackBundle.setId)!!.analysisSource)
        val attemptedModels = fakeGemini.recordedPlateLocatorRequests.drop(fallbackModelCallsBefore).map { it.modelId }
        assertEquals(
            listOf(ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID, ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID),
            attemptedModels
        )
        fakeGemini.simulatedPlateFailureByModel = emptyMap()

        // PLT-13: Small non-45 cm metal plate with HIGH confidence diameter estimate STILL succeeds!
        fakeGemini.simulatedObservedRepCount = 2
        fakeGemini.simulatedRepTimes = repTimeDtos
        fakeGemini.simulatedPlateAnchor = fakeGemini.simulatedPlateAnchor!!.copy(
            isStandard45cm = false,
            estimatedDiameterCm = 23.0,
            diameterConfidence = "HIGH",
            label = "10 lb metal plate"
        )
        val smallPlateBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 65.0,
                rawVideoFile = video,
                preRecordedFrames = occludedPoseFrames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        val smallPlateSet = database.dao().getSetById(smallPlateBundle.setId)!!
        assertEquals("PLATE_TRACKED", smallPlateSet.analysisSource)
        val smallPlateReps = database.dao().getRepsForSet(smallPlateBundle.setId)
        assertEquals(2, smallPlateReps.size)
        // With 23 cm ruler instead of 45 cm on the same pixel stroke, ROM scales proportionally (~27.6 cm)
        assertTrue("expected ~27.6 cm ROM, got ${smallPlateReps.first().romCm}", smallPlateReps.first().romCm in 24.0..32.0)

        // PLT-5 / PLT-13 / CUE-7: Uncalibrated LOW-confidence non-standard plate with no steady pose height
        // falls back cleanly to AI_ESTIMATE rather than fabricating speed.
        fakeGemini.simulatedPlateAnchor = fakeGemini.simulatedPlateAnchor!!.copy(
            isStandard45cm = false,
            estimatedDiameterCm = null,
            diameterConfidence = "LOW"
        )
        val fallbackBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 95.0,
                rawVideoFile = video,
                preRecordedFrames = occludedPoseFrames,
                appSettings = ModelAndAppSettings(retainUntrimmedRecordingHours = 24)
            )
        )
        val fallbackSet = database.dao().getSetById(fallbackBundle.setId)!!
        assertEquals("AI_ESTIMATE", fallbackSet.analysisSource)
        assertEquals(2, fallbackSet.countOnlyReps)
        assertTrue(database.dao().getRepsForSet(fallbackBundle.setId).isEmpty())

        // PLT-7 / PLT-10 on-demand backfill: transient HTTP 503 across all fallback models reports service-busy
        database.dao().updateSet(fallbackSet.copy(aiPlateBoxJson = null))
        fakeGemini.simulatedPlateFailureReason = "http_503"
        val busyErr = pass.trackPlateForExistingSet(fallbackBundle.setId)
        assertTrue("expected service-busy message, got $busyErr", busyErr?.contains("busy", ignoreCase = true) == true)
        fakeGemini.simulatedPlateFailureReason = null

        // PLT-7 / PLT-11 on-demand backfill: trackPlateForExistingSet works EVEN WITH aiRepTimesJson = null
        // and performs 0 full-video debrief uploads!
        fakeGemini.simulatedPlateAnchor = fakeGemini.simulatedPlateAnchor!!.copy(
            isStandard45cm = true,
            estimatedDiameterCm = 45.0,
            diameterConfidence = "HIGH"
        )
        database.dao().updateSet(fallbackSet.copy(aiPlateBoxJson = null, aiRepTimesJson = null))
        val debriefCallsBefore = fakeGemini.callCount
        val err = pass.trackPlateForExistingSet(fallbackBundle.setId)
        assertEquals(null, err)
        assertEquals("no full video re-upload needed", debriefCallsBefore, fakeGemini.callCount)
        val measuredAfter = database.dao().getSetById(fallbackBundle.setId)!!
        assertEquals("PLATE_TRACKED", measuredAfter.analysisSource)
        assertEquals(0, measuredAfter.countOnlyReps)
        assertEquals(2, database.dao().getRepsForSet(fallbackBundle.setId).size)

        // PLT-14 / PLT-16: 100% OFFLINE set end (UploadPolicy.NEVER, geminiClient = null) uses OfflinePlateDetector
        // + real BarbellPlateTracker with ZERO network calls and produces full PLATE_TRACKED reps, speed & bar path!
        var offlineDetectCalls = 0
        val syntheticOfflineDetector = object : com.example.formcoach.pipeline.OfflinePlateDetector {
            override fun isModelAvailable(): Boolean = true
            override fun detectMovingPlate(
                videoFile: File,
                clipOriginRawMs: Long,
                candidateTimestampsRawMs: List<Long>,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                thresholds: ThresholdConfig,
                lifterFrames: List<com.example.formcoach.core.pose.PoseFrame>
            ): com.example.formcoach.core.gemini.PlateAnchorBox {
                offlineDetectCalls += 1
                val ts = candidateTimestampsRawMs.firstOrNull() ?: rgbFrames[46].timestampMs
                return com.example.formcoach.core.pose.OfflinePlateSelector.buildOfflineAnchorBox(
                    timestampMs = ts,
                    candidate = com.example.formcoach.core.pose.RawPlateDetection(
                        left = (110.0 - radius) / w,
                        top = (botY - radius) / h,
                        right = (110.0 + radius) / w,
                        bottom = (botY + radius) / h,
                        score = 0.52,
                        motionEnergy = 34.0
                    ),
                    poseScaleNormPerCm = poseScaleNormPerCm,
                    poseSizeReliable = poseSizeReliable,
                    thresholds = thresholds
                )
            }
        }
        val offlineOnlyPass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = null, // strictly zero cloud client!
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet.apply { update(hasInternet = false, isUnmeteredWifi = false) },
            clock = FakeClock(1_760_000_050_000L),
            plateTrackRunner = realTrackerRunner,
            offlinePlateDetector = syntheticOfflineDetector
        )
        val offlineBundle = offlineOnlyPass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 225.0,
                rawVideoFile = video,
                preRecordedFrames = occludedPoseFrames,
                appSettings = ModelAndAppSettings(
                    uploadPolicy = com.example.formcoach.core.config.UploadPolicy.NEVER,
                    plateDetectionMode = com.example.formcoach.core.config.PlateDetectionMode.OFFLINE_FIRST,
                    retainUntrimmedRecordingHours = 24
                )
            )
        )
        assertEquals(1, offlineDetectCalls)
        assertFalse(offlineBundle.usedGemini)
        val offlineSet = database.dao().getSetById(offlineBundle.setId)!!
        assertEquals("PLATE_TRACKED", offlineSet.analysisSource)
        assertEquals("NONE", offlineSet.analysisReason)
        val offlineReps = database.dao().getRepsForSet(offlineBundle.setId)
        assertEquals(2, offlineReps.size)
        assertTrue("expected ~54 cm offline ROM, got ${offlineReps.first().romCm}", offlineReps.first().romCm in 48.0..60.0)

        // PLT-17: 100% offline manual 1-tap plate anchor with a small 10 lb (23 cm) metal plate scales ROM accurately
        val manualBox10lb = com.example.formcoach.core.pose.OfflinePlateSelector.buildManualAnchorBox(
            timestampMs = rgbFrames[46].timestampMs,
            centerXNorm = 110.0 / w,
            centerYNorm = botY / h,
            radiusYNorm = radius / h,
            aspectRatioWOverH = w.toDouble() / h.toDouble(),
            diameterCm = 23.0
        )
        val manualErr = offlineOnlyPass.trackPlateWithManualAnchor(offlineBundle.setId, manualBox10lb)
        assertEquals(null, manualErr)
        val manualReps = database.dao().getRepsForSet(offlineBundle.setId)
        assertEquals(2, manualReps.size)
        assertTrue("expected ~27.6 cm ROM with 23 cm manual plate, got ${manualReps.first().romCm}", manualReps.first().romCm in 24.0..32.0)
    }

    @Test
    fun `PLT-14 PLT-16 a saved pick that is the lifter is discarded and found again, a good pick of the phone's own is looked for afresh, a hand-made pick is kept`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "plt_lifter_check.preferences_pb") }
        )
        val settingsRepo = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        val fakeNet = FakeNetworkStatusProvider().apply { update(hasInternet = false, isUnmeteredWifi = false) }

        // Synthetic 2-rep squat video (200x320): a yellow 45 cm plate, 54 px across, travelling 54 cm.
        val w = 200
        val h = 320
        val radius = 27.0
        val scale = (2.0 * radius) / 45.0
        val topY = 95.0
        val botY = topY + 54.0 * scale
        val rgbFrames = mutableListOf<com.example.formcoach.core.pose.RgbFrame>()
        var tMs = 0L
        fun drawFrame(ts: Long, cx: Double, cy: Double): com.example.formcoach.core.pose.RgbFrame {
            val buf = ByteArray(w * h * 3)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val p = (y * w + x) * 3
                    val d = kotlin.math.hypot(x - cx, y - cy)
                    if (d <= radius) {
                        val isHub = d < radius * 0.22
                        buf[p] = (if (isHub) 150 else 235).toByte()
                        buf[p + 1] = (if (isHub) 155 else 200).toByte()
                        buf[p + 2] = (if (isHub) 160 else 30).toByte()
                    } else {
                        buf[p] = 105.toByte()
                        buf[p + 1] = 108.toByte()
                        buf[p + 2] = 114.toByte()
                    }
                }
            }
            return com.example.formcoach.core.pose.RgbFrame(ts, w, h, buf)
        }
        repeat(10) { rgbFrames += drawFrame(tMs, 110.0, topY); tMs += 33L }
        repeat(2) {
            for (k in 0..36) {
                val frac = k / 36.0
                rgbFrames += drawFrame(tMs, 110.0 + 3.0 * scale * kotlin.math.sin(Math.PI * frac), topY + (botY - topY) * frac)
                tMs += 33L
            }
            for (k in 1..30) {
                val frac = k / 30.0
                rgbFrames += drawFrame(tMs, 110.0 + 3.0 * scale * kotlin.math.sin(Math.PI * (1.0 - frac)), botY - (botY - topY) * frac)
                tMs += 33L
            }
            repeat(10) { rgbFrames += drawFrame(tMs, 110.0, topY); tMs += 33L }
        }
        val videoAspect = w.toDouble() / h.toDouble()

        // The synthetic frames go through the REAL BarbellPlateTracker (never mocked).
        val realTrackerRunner = object : com.example.formcoach.pipeline.PlateTrackRunner {
            override fun extractAnchorJpegBytes(videoFile: File, anchorTimestampRawMs: Long, clipOriginRawMs: Long): ByteArray = ByteArray(64) { 0x42 }
            override fun findPeakMotionAnchorRawMs(videoFile: File, clipOriginRawMs: Long): Pair<Long, Long> =
                rgbFrames[12].timestampMs to rgbFrames[46].timestampMs
            override fun videoAspectWOverH(videoFile: File): Double = videoAspect
            override fun trackPlate(
                videoFile: File,
                anchorBox: com.example.formcoach.core.gemini.PlateAnchorBox,
                repWindowsRawMs: List<com.example.formcoach.core.gemini.AiRepTime>,
                liftType: LiftType,
                clipOriginRawMs: Long,
                timeMapping: com.example.formcoach.core.time.RecordingTimeMapping,
                thresholds: ThresholdConfig,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                preferWaveSegmentation: Boolean
            ): com.example.formcoach.core.pose.PlateTrackedSetResult {
                val (samples, plateH) = com.example.formcoach.core.pose.BarbellPlateTracker.trackBatch(rgbFrames, anchorBox, thresholds)
                return com.example.formcoach.core.pose.BarbellPlateTracker.extractReps(
                    samples = samples,
                    repWindowsRawMs = repWindowsRawMs,
                    liftType = liftType,
                    plateHeightPx = plateH,
                    isStandard45cm = anchorBox.isStandard45cm,
                    timeMapping = timeMapping,
                    thresholds = thresholds,
                    anchorBox = anchorBox,
                    poseScaleInTrackFramePxPerCm = poseScaleNormPerCm?.times(h.toDouble()),
                    poseSizeReliable = poseSizeReliable,
                    preferWaveSegmentation = preferWaveSegmentation
                )
            }
        }

        // Body tracking sees the lifter in nine frames only (too few to judge size or find a rep). The lifter stands
        // at the left edge, except at frame 5, where shoulders, hips, knees and ankles all lie over the plate.
        val template = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1))
            .first { it.numPosesDetected >= 1 }
        fun lifterAt(x: Double, ys: List<Double>): List<com.example.formcoach.core.pose.Landmark2D> =
            template.imageLandmarks.mapIndexed { i, lm ->
                when (i) {
                    11, 12 -> com.example.formcoach.core.pose.Landmark2D(x, ys[0], 0.99)
                    23, 24 -> com.example.formcoach.core.pose.Landmark2D(x, ys[1], 0.99)
                    25, 26 -> com.example.formcoach.core.pose.Landmark2D(x, ys[2], 0.99)
                    27, 28 -> com.example.formcoach.core.pose.Landmark2D(x, ys[3], 0.99)
                    else -> lm
                }
            }
        val standingLeft = lifterAt(0.10, listOf(0.30, 0.50, 0.70, 0.85))
        val overThePlateAtTop = lifterAt(110.0 / w, listOf((topY - 20.0) / h, (topY - 7.0) / h, (topY + 7.0) / h, (topY + 20.0) / h))
        val seenFrames = setOf(4, 5, 6, 45, 46, 47, 59, 60, 61)
        val poseFrames = List(rgbFrames.size) { i ->
            template.copy(
                frameIndex = i,
                timestampMs = i * 33L,
                imageLandmarks = if (i == 5) overThePlateAtTop else standingLeft,
                frameWidthPx = w,
                frameHeightPx = h,
                numPosesDetected = if (i in seenFrames) 1 else 0
            )
        }

        // The plate finder always answers with the real plate at the bottom of rep 1 (frame 46).
        var detectCalls = 0
        var lifterFramesGivenToDetector = 0
        val plateFinder = object : com.example.formcoach.pipeline.OfflinePlateDetector {
            override fun isModelAvailable(): Boolean = true
            override fun detectMovingPlate(
                videoFile: File,
                clipOriginRawMs: Long,
                candidateTimestampsRawMs: List<Long>,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                thresholds: ThresholdConfig,
                lifterFrames: List<com.example.formcoach.core.pose.PoseFrame>
            ): com.example.formcoach.core.gemini.PlateAnchorBox {
                detectCalls += 1
                lifterFramesGivenToDetector = lifterFrames.count { it.numPosesDetected >= 1 }
                return com.example.formcoach.core.pose.OfflinePlateSelector.buildOfflineAnchorBox(
                    timestampMs = rgbFrames[46].timestampMs,
                    candidate = com.example.formcoach.core.pose.RawPlateDetection(
                        left = (110.0 - radius) / w,
                        top = (botY - radius) / h,
                        right = (110.0 + radius) / w,
                        bottom = (botY + radius) / h,
                        score = 0.52,
                        motionEnergy = 34.0
                    ),
                    poseScaleNormPerCm = poseScaleNormPerCm,
                    poseSizeReliable = poseSizeReliable,
                    thresholds = thresholds
                )
            }
        }
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = null,
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet,
            clock = FakeClock(1_796_000_000_000L),
            plateTrackRunner = realTrackerRunner,
            offlinePlateDetector = plateFinder
        )
        val video = File(tempDir, "plt_lifter_check_squat.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)
        if (video.length() <= 40_000L) video.appendBytes(ByteArray(48_000))

        // Set end, fully offline: the plate is found, tracked and measured, and the finder was given the lifter.
        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 225.0,
                rawVideoFile = video,
                preRecordedFrames = poseFrames,
                appSettings = ModelAndAppSettings(
                    uploadPolicy = com.example.formcoach.core.config.UploadPolicy.NEVER,
                    plateDetectionMode = com.example.formcoach.core.config.PlateDetectionMode.OFFLINE_FIRST,
                    retainUntrimmedRecordingHours = 24
                )
            )
        )
        val dao = database.dao()
        assertEquals(1, detectCalls)
        assertEquals(seenFrames.size, lifterFramesGivenToDetector)
        assertEquals("PLATE_TRACKED", dao.getSetById(bundle.setId)!!.analysisSource)
        assertEquals(2, dao.getRepsForSet(bundle.setId).size)
        val plateLeft = (110.0 - radius) / w

        // 1. The saved pick is replaced by a box around the lifter (shoulders, hips, knees and ankles inside it at
        //    its own moment), stored as if it were a 45 cm plate. Re-measuring must throw it away, search again
        //    and measure from the real plate.
        val lifterPick = com.example.formcoach.core.gemini.PlateAnchorBox(
            timestampMs = rgbFrames[60].timestampMs,
            left = 0.02, top = 0.25, right = 0.20, bottom = 0.90,
            isStandard45cm = true,
            label = "on-device 45cm plate",
            estimatedDiameterCm = 45.0,
            diameterConfidence = "HIGH"
        )
        dao.updateSet(
            dao.getSetById(bundle.setId)!!.copy(
                aiPlateBoxJson = com.example.formcoach.core.gemini.PlateAnchorContract.encode(lifterPick)
            )
        )
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("the lifter pick was not reused: the finder ran again", 2, detectCalls)
        val redone = com.example.formcoach.core.gemini.PlateAnchorContract.decode(dao.getSetById(bundle.setId)!!.aiPlateBoxJson)!!
        assertEquals(rgbFrames[46].timestampMs, redone.timestampMs)
        assertEquals(plateLeft, redone.left, 1e-6)
        assertEquals(2, dao.getRepsForSet(bundle.setId).size)

        // 2. A saved pick that passes the checks, found by the phone itself, is looked for afresh (M_PLT6): the
        //    finder is asked again.
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals(3, detectCalls)
        assertEquals(2, dao.getRepsForSet(bundle.setId).size)

        // 3. A pick made by hand is kept even though the lifter's joints lie inside it at that moment; the same
        //    box found automatically would be thrown away.
        val manualPick = com.example.formcoach.core.pose.OfflinePlateSelector.buildManualAnchorBox(
            timestampMs = rgbFrames[5].timestampMs,
            centerXNorm = 110.0 / w,
            centerYNorm = topY / h,
            radiusYNorm = radius / h,
            aspectRatioWOverH = videoAspect,
            diameterCm = 45.0
        )
        assertEquals(
            com.example.formcoach.core.pose.OfflinePlateSelector.REJECTION_LIFTER_BOX,
            com.example.formcoach.core.pose.OfflinePlateSelector.automaticAnchorRejection(
                anchor = manualPick.copy(label = "on-device 45cm plate"),
                lifterJoints = com.example.formcoach.core.pose.OfflinePlateSelector.lifterJointsAt(poseFrames, manualPick.timestampMs, videoAspect),
                poseScaleNormPerCm = null,
                poseSizeReliable = false
            )
        )
        assertEquals(null, pass.trackPlateWithManualAnchor(bundle.setId, manualPick))
        assertEquals(3, detectCalls)
        val kept = com.example.formcoach.core.gemini.PlateAnchorContract.decode(dao.getSetById(bundle.setId)!!.aiPlateBoxJson)!!
        assertTrue(com.example.formcoach.core.pose.OfflinePlateSelector.isManualAnchor(kept))
        assertEquals(2, dao.getRepsForSet(bundle.setId).size)
        // A saved hand-made pick is used again as it is when the set is measured again: the finder is not asked.
        val handMadeJson = dao.getSetById(bundle.setId)!!.aiPlateBoxJson
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals(3, detectCalls)
        assertEquals(handMadeJson, dao.getSetById(bundle.setId)!!.aiPlateBoxJson)
        assertEquals(2, dao.getRepsForSet(bundle.setId).size)
    }

    @Test
    fun `PLT-15 PLT-16 a plate nearer the camera than the lifter is measured with the plate's diameter, at set end and when a set measured with the lifter's height is measured again`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "plt_near_plate.preferences_pb") }
        )
        val settingsRepo = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        val fakeNet = FakeNetworkStatusProvider().apply { update(hasInternet = false, isUnmeteredWifi = false) }

        // Synthetic 2-rep squat video (200x320): a yellow 45 cm plate, 54 px across, travelling 54 cm; each way up
        // takes 30 frames (0.99 s), so the bar moves at 0.545 m/s.
        val w = 200
        val h = 320
        val radius = 27.0
        val plateScale = (2.0 * radius) / 45.0
        val topY = 95.0
        val botY = topY + 54.0 * plateScale
        val rgbFrames = mutableListOf<com.example.formcoach.core.pose.RgbFrame>()
        var tMs = 0L
        fun drawFrame(ts: Long, cy: Double): com.example.formcoach.core.pose.RgbFrame {
            val buf = ByteArray(w * h * 3)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val p = (y * w + x) * 3
                    val d = kotlin.math.hypot(x - 110.0, y - cy)
                    if (d <= radius) {
                        val isHub = d < radius * 0.22
                        buf[p] = (if (isHub) 150 else 235).toByte()
                        buf[p + 1] = (if (isHub) 155 else 200).toByte()
                        buf[p + 2] = (if (isHub) 160 else 30).toByte()
                    } else {
                        buf[p] = 105.toByte()
                        buf[p + 1] = 108.toByte()
                        buf[p + 2] = 114.toByte()
                    }
                }
            }
            return com.example.formcoach.core.pose.RgbFrame(ts, w, h, buf)
        }
        repeat(10) { rgbFrames += drawFrame(tMs, topY); tMs += 33L }
        repeat(2) {
            for (k in 0..36) { rgbFrames += drawFrame(tMs, topY + (botY - topY) * (k / 36.0)); tMs += 33L }
            for (k in 1..30) { rgbFrames += drawFrame(tMs, botY - (botY - topY) * (k / 30.0)); tMs += 33L }
            repeat(10) { rgbFrames += drawFrame(tMs, topY); tMs += 33L }
        }
        val realTrackerRunner = object : com.example.formcoach.pipeline.PlateTrackRunner {
            override fun extractAnchorJpegBytes(videoFile: File, anchorTimestampRawMs: Long, clipOriginRawMs: Long): ByteArray = ByteArray(64) { 0x42 }
            override fun findPeakMotionAnchorRawMs(videoFile: File, clipOriginRawMs: Long): Pair<Long, Long> =
                rgbFrames[12].timestampMs to rgbFrames[46].timestampMs
            override fun videoAspectWOverH(videoFile: File): Double = w.toDouble() / h.toDouble()
            override fun trackPlate(
                videoFile: File,
                anchorBox: com.example.formcoach.core.gemini.PlateAnchorBox,
                repWindowsRawMs: List<com.example.formcoach.core.gemini.AiRepTime>,
                liftType: LiftType,
                clipOriginRawMs: Long,
                timeMapping: com.example.formcoach.core.time.RecordingTimeMapping,
                thresholds: ThresholdConfig,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                preferWaveSegmentation: Boolean
            ): com.example.formcoach.core.pose.PlateTrackedSetResult {
                // The synthetic frames go through the REAL BarbellPlateTracker (never mocked).
                val (samples, plateH) = com.example.formcoach.core.pose.BarbellPlateTracker.trackBatch(rgbFrames, anchorBox, thresholds)
                return com.example.formcoach.core.pose.BarbellPlateTracker.extractReps(
                    samples = samples,
                    repWindowsRawMs = repWindowsRawMs,
                    liftType = liftType,
                    plateHeightPx = plateH,
                    isStandard45cm = anchorBox.isStandard45cm,
                    timeMapping = timeMapping,
                    thresholds = thresholds,
                    anchorBox = anchorBox,
                    poseScaleInTrackFramePxPerCm = poseScaleNormPerCm?.times(h.toDouble()),
                    poseSizeReliable = poseSizeReliable,
                    preferWaveSegmentation = preferWaveSegmentation
                )
            }
        }

        // Body tracking follows the lifter through the whole set, so the lifter's standing size is known. The lifter
        // is small in the picture next to the plate: the plate is on the near end of the bar, closer to the camera.
        val poseFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2, scalePxPerCm = 1.7, leadOutSec = 0.6)
        )
        val plateBox = com.example.formcoach.core.pose.RawPlateDetection(
            left = (110.0 - radius) / w,
            top = (botY - radius) / h,
            right = (110.0 + radius) / w,
            bottom = (botY + radius) / h,
            score = 0.52,
            motionEnergy = 34.0
        )
        var detectCalls = 0
        var sizeKnownToFinder = false
        var plateWorkedOutAtCm = 0.0
        var finderFindsNothing = false
        val plateFinder = object : com.example.formcoach.pipeline.OfflinePlateDetector {
            override fun isModelAvailable(): Boolean = true
            override fun detectMovingPlate(
                videoFile: File,
                clipOriginRawMs: Long,
                candidateTimestampsRawMs: List<Long>,
                poseScaleNormPerCm: Double?,
                poseSizeReliable: Boolean,
                thresholds: ThresholdConfig,
                lifterFrames: List<com.example.formcoach.core.pose.PoseFrame>
            ): com.example.formcoach.core.gemini.PlateAnchorBox? {
                detectCalls += 1
                if (finderFindsNothing) return null
                sizeKnownToFinder = poseSizeReliable && poseScaleNormPerCm != null
                plateWorkedOutAtCm = if (poseScaleNormPerCm != null) plateBox.heightFrac / poseScaleNormPerCm else 0.0
                return com.example.formcoach.core.pose.OfflinePlateSelector.buildOfflineAnchorBox(
                    timestampMs = rgbFrames[46].timestampMs,
                    candidate = plateBox,
                    poseScaleNormPerCm = poseScaleNormPerCm,
                    poseSizeReliable = poseSizeReliable,
                    thresholds = thresholds
                )
            }
        }
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = null,
            settingsRepository = settingsRepo,
            networkStatusProvider = fakeNet,
            clock = FakeClock(1_796_000_000_000L),
            plateTrackRunner = realTrackerRunner,
            offlinePlateDetector = plateFinder
        )
        val video = File(tempDir, "plt_near_plate_squat.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(video)
        if (video.length() <= 40_000L) video.appendBytes(ByteArray(48_000))

        // 1. Set end, fully offline.
        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                liftVariant = LiftVariant.HIGH_BAR,
                loadKgOrLb = 180.0,
                rawVideoFile = video,
                preRecordedFrames = poseFrames,
                appSettings = ModelAndAppSettings(
                    uploadPolicy = com.example.formcoach.core.config.UploadPolicy.NEVER,
                    plateDetectionMode = com.example.formcoach.core.config.PlateDetectionMode.OFFLINE_FIRST,
                    retainUntrimmedRecordingHours = 24
                )
            )
        )
        val dao = database.dao()
        assertEquals(1, detectCalls)
        assertTrue("the lifter's standing size must be known for this case", sizeKnownToFinder)
        // Next to the lifter the plate works out far bigger than any plate: the case that used to get the lifter's
        // height as the ruler (over 55 cm), which would have stretched 54 cm of travel to plateWorkedOutAtCm / 45 of it.
        assertTrue("plate worked out at $plateWorkedOutAtCm cm", plateWorkedOutAtCm in 60.0..90.0)
        val stretched = 54.0 * plateWorkedOutAtCm / 45.0
        suspend fun assertMeasuredWithThePlate(what: String) {
            val set = dao.getSetById(bundle.setId)!!
            assertEquals(what, "PLATE_TRACKED", set.analysisSource)
            val pick = com.example.formcoach.core.gemini.PlateAnchorContract.decode(set.aiPlateBoxJson)!!
            assertTrue(what, pick.isStandard45cm)
            assertEquals(what, com.example.formcoach.core.pose.OfflinePlateSelector.STANDARD_PLATE_LABEL, pick.label)
            assertFalse(what, com.example.formcoach.core.pose.OfflinePlateSelector.wasMeasuredWithStandingHeight(pick))
            val reps = dao.getRepsForSet(bundle.setId)
            assertEquals(what, 2, reps.size)
            for (rep in reps) {
                assertTrue("$what: travel ${rep.romCm} cm, true 54, stretched $stretched", rep.romCm in 50.0..58.0)
                assertTrue("$what: speed ${rep.meanVelocityMpS} m/s, true 0.545", rep.meanVelocityMpS in 0.48..0.61)
            }
        }
        assertMeasuredWithThePlate("at set end")
        // M_PLT6: a plate the phone found by itself can always be looked for afresh, so the re-measure is offered.
        assertTrue(
            com.example.formcoach.ui.SetAnalysisNotices.offersPlateRemeasure(
                analysisSource = "PLATE_TRACKED", hasVideo = true, aiCountDiffers = false,
                plateAnchorJson = dao.getSetById(bundle.setId)!!.aiPlateBoxJson, plateTrackingEnabled = true
            )
        )

        // 2. The same set as it was stored until 2026-12-11: the plate's box kept, the lifter's height as the ruler,
        //    every distance and speed stretched. It is offered a re-measure. Re-measuring looks for the plate afresh
        //    (M_PLT6: the finder is asked again), finds it, and measures with the plate's ruler.
        val storedPick = com.example.formcoach.core.gemini.PlateAnchorContract.decode(dao.getSetById(bundle.setId)!!.aiPlateBoxJson)!!
        val standingHeightPick = storedPick.copy(
            isStandard45cm = false,
            label = com.example.formcoach.core.pose.OfflinePlateSelector.STANDING_HEIGHT_LABEL,
            estimatedDiameterCm = null,
            diameterConfidence = "LOW"
        )
        val factor = plateWorkedOutAtCm / 45.0
        suspend fun storeAsMeasuredWithStandingHeight() {
            dao.updateSet(
                dao.getSetById(bundle.setId)!!.copy(
                    aiPlateBoxJson = com.example.formcoach.core.gemini.PlateAnchorContract.encode(standingHeightPick)
                )
            )
            dao.getRepsForSet(bundle.setId).forEach { rep ->
                // insertRep replaces the row with the same id
                dao.insertRep(
                    rep.copy(romCm = rep.romCm * factor, meanVelocityMpS = rep.meanVelocityMpS * factor, peakVelocityMpS = rep.peakVelocityMpS * factor)
                )
            }
            assertTrue(dao.getRepsForSet(bundle.setId).all { it.romCm > 70.0 })
            assertTrue(
                com.example.formcoach.ui.SetAnalysisNotices.offersPlateRemeasure(
                    analysisSource = "PLATE_TRACKED", hasVideo = true, aiCountDiffers = false,
                    plateAnchorJson = dao.getSetById(bundle.setId)!!.aiPlateBoxJson, plateTrackingEnabled = true
                )
            )
        }
        suspend fun assertSamePlateAsStored(what: String) {
            val kept = com.example.formcoach.core.gemini.PlateAnchorContract.decode(dao.getSetById(bundle.setId)!!.aiPlateBoxJson)!!
            assertEquals(what, storedPick.timestampMs, kept.timestampMs)
            assertEquals(what, storedPick.left, kept.left, 1e-9)
            assertEquals(what, storedPick.top, kept.top, 1e-9)
        }
        storeAsMeasuredWithStandingHeight()
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("the plate was looked for afresh: the finder ran again", 2, detectCalls)
        assertMeasuredWithThePlate("after the re-measure")
        assertSamePlateAsStored("after the re-measure")

        // 3. The same again, but this time the fresh search finds nothing: the saved plate stands in, and it gets the
        //    plate's ruler, not the lifter's height it was stored with.
        storeAsMeasuredWithStandingHeight()
        finderFindsNothing = true
        assertEquals(null, pass.trackPlateForExistingSet(bundle.setId))
        assertEquals("the finder was asked", 3, detectCalls)
        assertMeasuredWithThePlate("when the fresh search finds nothing")
        assertSamePlateAsStored("when the fresh search finds nothing")
        dsScope.cancel()
    }

    @Test
    fun `REC-2 REC-3 VAR-1 controller finalize hook, flat bench repair, and orphan recovery work`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) {
            File(tempDir, "nov27_fix_prefs.preferences_pb")
        }
        val settingsRepo = SettingsRepository(dataStore, InMemoryApiKeyStore())
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepo,
            geminiClient = FakeGeminiClient(),
            clock = FakeClock(1_795_843_500_000L),
            preferLiveCameraByDefault = false,
            scope = controllerScope
        )
        // 1. Seed an unpinned INCLINE_BENCH set whose Gemini report explicitly detected FLAT_BENCH
        //    and a user-pinned INCLINE_BENCH set (which must stay INCLINE_BENCH).
        val dao = database.dao()
        val lifterId = dao.upsertLifterProfile(
            com.example.formcoach.data.db.LifterProfileEntity(
                heightCm = 175.0,
                createdAt = 1_795_842_000_000L
            )
        )
        val sessionId = dao.insertSession(
            SessionEntity(lifterId = lifterId, startedAt = 1_795_842_600_000L, endedAt = null, notes = "bench")
        )
        val unpinnedId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = LiftType.BENCH_PRESS.name,
                variant = LiftVariant.INCLINE_BENCH.name,
                variantUserSelected = false,
                load = 190.0,
                units = "lb",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "RIGHT",
                framingStatus = "RED",
                scalePxPerCm = 2.74,
                videoUri = null,
                proxyVideoUri = null,
                landmarkFileUri = null,
                videoDurationMs = 19_000L,
                trimmedStartMs = 0L,
                trimmedEndMs = 19_000L,
                recordingFps = 30,
                poseFpsStatsJson = "{}",
                status = "analyzed",
                notes = "",
                createdAt = 1_795_842_692_037L
            )
        )
        dao.insertCoachReport(
            CoachReportEntity(
                setId = unpinnedId,
                model = "gemini-4-carbon",
                mode = "deep",
                requestTokenEstimate = 100,
                promptTokenCount = 100,
                candidatesTokenCount = 50,
                latencyMs = 1000L,
                rawJson = """{"detected_variant":"FLAT_BENCH","rep_count":4}""",
                summary = "Solid 4-rep flat bench set.",
                issuesJson = "[]",
                positivesJson = "[]",
                nextSetFocus = "",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = 1_795_842_692_037L
            )
        )
        val pinnedId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = LiftType.BENCH_PRESS.name,
                variant = LiftVariant.INCLINE_BENCH.name,
                variantUserSelected = true,
                load = 135.0,
                units = "lb",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "RIGHT",
                framingStatus = "GREEN",
                scalePxPerCm = 3.0,
                videoUri = null,
                proxyVideoUri = null,
                landmarkFileUri = null,
                videoDurationMs = 19_000L,
                trimmedStartMs = 0L,
                trimmedEndMs = 19_000L,
                recordingFps = 30,
                poseFpsStatsJson = "{}",
                status = "analyzed",
                notes = "",
                createdAt = 1_795_842_600_000L
            )
        )
        dao.insertCoachReport(
            CoachReportEntity(
                setId = pinnedId,
                model = "gemini-4-carbon",
                mode = "deep",
                requestTokenEstimate = 100,
                promptTokenCount = 100,
                candidatesTokenCount = 50,
                latencyMs = 1000L,
                rawJson = """{"detected_variant":"FLAT_BENCH","rep_count":5}""",
                summary = "User pinned incline.",
                issuesJson = "[]",
                positivesJson = "[]",
                nextSetFocus = "",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = 1_795_842_600_000L
            )
        )

        // 2. Plant an orphaned live_set_*_overhead_press.mp4 (>32 KB) in files/sets/
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val orphanOhp = File(setsDir, "live_set_1795843418608_overhead_press.mp4")
        orphanOhp.writeBytes(ByteArray(40_000) { 0x11 })

        controller.reconcileAndRepairRealWorkoutHistory()

        assertEquals(LiftVariant.FLAT_BENCH.name, dao.getSetById(unpinnedId)?.variant)
        assertEquals(LiftVariant.INCLINE_BENCH.name, dao.getSetById(pinnedId)?.variant)
        val recoveredOhp = dao.getAllSets().firstOrNull {
            it.lift == LiftType.OVERHEAD_PRESS.name && it.createdAt == 1_795_843_418_608L
        }
        assertNotNull("Orphaned OHP mp4 must be recovered into Room with filename epoch timestamp", recoveredOhp)

        // 3. Controller-scoped startBackgroundLiveSetAnalysis runs beforeAnalyze (finalize) before persisting
        var finalizedOnControllerScope = false
        val frames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, variant = LiftVariant.STRICT_PRESS, repCount = 2)
        )
        val liveSession = LiveCoachingSession(
            liftType = LiftType.OVERHEAD_PRESS,
            variant = LiftVariant.STRICT_PRESS,
            profileHeightCm = 175.0
        )
        frames.forEach { liveSession.processFrame(it) }
        val summary = liveSession.triggerManualEndSet(frames.last().timestampMs)
        val rawFile = File(setsDir, "live_set_1795843600000_overhead_press.mp4")
        controller.startBackgroundLiveSetAnalysis(
            liveSummary = summary,
            rawVideoFile = rawFile,
            beforeAnalyze = {
                finalizedOnControllerScope = true
                VideoProcessor.writeSyntheticTestMp4IfNeeded(rawFile)
            }
        )
        var waitedMs = 0L
        while (waitedMs < 5_000L && (!finalizedOnControllerScope || dao.getAllSets().none { it.videoUri?.contains("1795843600000") == true })) {
            kotlinx.coroutines.delay(50L)
            waitedMs += 50L
        }
        assertTrue("beforeAnalyze finalize hook must execute on controller scope", finalizedOnControllerScope)
        assertTrue(
            "Finalized live set must be persisted in Room",
            dao.getAllSets().any { it.videoUri?.contains("1795843600000") == true }
        )
        controllerScope.cancel()
        dsScope.cancel()
        orphanOhp.delete()
        rawFile.delete()
        Unit
    }

    private fun pinnedVideo(file: File): File = file
}
