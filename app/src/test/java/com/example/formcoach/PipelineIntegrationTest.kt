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
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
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
                    overrideScalePxPerCm = spec.scalePxPerCm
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

            // REC-6: Default retainUntrimmedRecordingHours == 0 deletes untrimmed raw video once trimmed clip exists
            val savedSet = database.dao().getSetById(bundle.setId)
            assertNotNull(savedSet)
            assertEquals(bundle.trimmedVideoResult.trimmedFile.absolutePath, savedSet!!.videoUri)
            assertFalse("Untrimmed raw video should be deleted per REC-6", rawVideo.exists())
        }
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
}
