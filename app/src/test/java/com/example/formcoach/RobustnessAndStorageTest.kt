package com.example.formcoach

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeSummarySpeaker
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.GroundTruthRepLabel
import com.example.formcoach.core.eval.IssueEvaluationRating
import com.example.formcoach.core.eval.IssueJudgeVerdict
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.FeedbackEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.db.SnippetEntity
import com.example.formcoach.data.settings.EncryptedApiKeyStore
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.dev.DeviceSelfTest
import com.example.formcoach.dev.DiagnosticsBundle
import com.example.formcoach.dev.DiagnosticsBundleExporter
import com.example.formcoach.dev.StarterFixtures
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.pipeline.MediaPipePoseDetector
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.ui.FormCoachController
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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
import org.robolectric.annotation.Config

/**
 * PRD Section 15.2 (#5 Robustness Tests), Section 12 Room Schema, Settings & Threshold Persistence,
 * DEV-10 Self-Test, DEV-11 Diagnostics Bundle (SEC-1 API key redaction), and FormCoachController E2E.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RobustnessAndStorageTest {

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var dsScope: CoroutineScope
    private lateinit var tempDir: File
    private val lenientJson = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "robustness_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "test_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(
            dataStore = dataStore,
            apiKeyStore = InMemoryApiKeyStore()
        )
    }

    @After
    fun tearDown() {
        database.close()
        dsScope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun `Section 12 Room 10-entity schema CRUD foreign-key cascade and delete-all verification`() = runBlocking {
        val dao = database.dao()
        val profileId = dao.upsertLifterProfile(
            LifterProfileEntity(heightCm = 182.0, units = "kg", createdAt = 1000L)
        )
        dao.insertBaseline(
            BaselineEntity(
                lifterId = profileId,
                lift = "DEADLIFT",
                variant = "CONVENTIONAL",
                startAnglesJson = """{"hip":72.0}""",
                romCm = 52.0,
                referenceRepId = null,
                normalizedLandmarkSequenceJson = "[]",
                createdAt = 1000L
            )
        )
        assertNotNull(dao.getLatestBaselineForLift("DEADLIFT"))

        val sessionId = dao.insertSession(SessionEntity(lifterId = profileId, startedAt = 2000L, endedAt = 3000L))
        val setId = dao.insertSet(
            SetEntity(
                sessionId = sessionId,
                lift = "DEADLIFT",
                variant = "CONVENTIONAL",
                load = 160.0,
                units = "kg",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "LEFT",
                framingStatus = "GREEN",
                scalePxPerCm = 3.6,
                videoUri = "/tmp/set.mp4",
                landmarkFileUri = "/tmp/set_landmarks.json",
                videoDurationMs = 25_000L,
                trimmedStartMs = 3_000L,
                trimmedEndMs = 21_000L,
                recordingFps = 30,
                poseFpsStatsJson = """{"meanFps":30.0,"minFps":28.0}""",
                status = "analyzed",
                createdAt = 2500L
            )
        )
        val repId = dao.insertRep(
            RepEntity(
                setId = setId,
                repIndex = 1,
                counted = true,
                phaseTimestampsJson = """{"repStartMs":4000,"repEndMs":7200}""",
                durationsJson = """{"concentricSec":1.4}""",
                romCm = 54.0,
                barPathJson = "[]",
                maxBarDeviationCm = 2.1,
                peakVelocityMpS = 0.65,
                meanVelocityMpS = 0.42,
                anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = 1.12,
                faultsSummaryJson = """["DL-7"]""",
                notEvaluatedJson = "[]",
                isReference = true
            )
        )
        dao.insertFaults(
            listOf(
                FaultEntity(
                    repId = repId,
                    faultId = "DL-7",
                    severity = 2,
                    confidence = 0.91,
                    phase = "CONCENTRIC",
                    frameRangeJson = """{"startMs":4100,"endMs":4600}""",
                    measuredValue = 1.78,
                    thresholdUsed = 1.5,
                    cueSpoken = true,
                    cueText = "Push the floor away."
                )
            )
        )
        dao.insertCueLogs(
            listOf(
                CueLogEntity(
                    setId = setId,
                    timestampMs = 7250L,
                    faultIdOrEvent = "DL-7",
                    text = "Chest and hips rise together off the floor.",
                    triggerValues = "ratio=1.78>1.50",
                    delivered = true,
                    suppressedReason = null
                )
            )
        )
        val reportId = dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = "gemini-4-argon",
                mode = "deep",
                requestTokenEstimate = 10_400,
                latencyMs = 1500L,
                timeToSummaryMs = 350L,
                rawJson = "{}",
                summary = "Solid set.",
                issuesJson = "[]",
                positivesJson = """["Strong lockout"]""",
                nextSetFocus = "Drive legs first.",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = 3100L
            )
        )
        dao.insertSnippets(
            listOf(
                SnippetEntity(
                    reportId = reportId,
                    issueFaultId = "DL-7",
                    repIndicesJson = "[1]",
                    startTsRawMs = 3600L,
                    endTsRawMs = 7600L,
                    fileUri = "/tmp/snip1.mp4",
                    overlayConfigJson = "{}"
                )
            )
        )
        dao.insertFeedback(FeedbackEntity(reportIssueId = reportId, thumbs = "up", note = "Spot on"))

        assertEquals(1, dao.getRepsForSet(setId).size)
        assertEquals(1, dao.getFaultsForRep(repId).size)
        assertEquals(1, dao.getCueLogsForSet(setId).size)
        assertEquals(1, dao.getSnippetsForReport(reportId).size)
        assertEquals(1, dao.getFeedbackForIssue(reportId).size)

        // Foreign-key cascade: deleting sessions cascades to sets -> reps -> faults, cue_logs, coach_reports -> snippets
        dao.deleteAllSessions()
        assertNull(dao.getSetById(setId))
        assertTrue(dao.getRepsForSet(setId).isEmpty())
        assertTrue(dao.getCueLogsForSet(setId).isEmpty())
        assertNull(dao.getLatestReportForSet(setId))

        database.clearAllUserTables()
        assertNull(dao.getPrimaryLifterProfile())
    }

    @Test
    fun `SettingsRepository DEV-4 threshold round-trip EncryptedApiKeyStore and PRIV-1 UploadPolicy NEVER`() = runBlocking {
        // EncryptedApiKeyStore fallback on JVM/Robolectric round-trip
        val encryptedStore = EncryptedApiKeyStore(context)
        encryptedStore.setApiKey("AIza_test_roundtrip_key")
        assertEquals("AIza_test_roundtrip_key", encryptedStore.getApiKey())
        assertTrue(encryptedStore.hasApiKeyFlow.value)
        encryptedStore.clearApiKey()
        assertEquals("", encryptedStore.getApiKey())
        assertFalse(encryptedStore.hasApiKeyFlow.value)

        // ModelAndAppSettings & Threshold overrides + reset to defaults
        settingsRepository.updateAppSettings {
            it.copy(
                debriefModelId = "gemini-4-argon-custom",
                uploadPolicy = UploadPolicy.NEVER,
                agenticVideoMode = true
            )
        }
        val loadedSettings = settingsRepository.getAppSettings()
        assertEquals("gemini-4-argon-custom", loadedSettings.debriefModelId)
        assertEquals(UploadPolicy.NEVER, loadedSettings.uploadPolicy)
        assertTrue(loadedSettings.agenticVideoMode)

        settingsRepository.updateThreshold("dl1BarMidfootMaxOffsetCm", 8.5)
        assertEquals(8.5, settingsRepository.getThresholds().dl1BarMidfootMaxOffsetCm, 1e-6)

        settingsRepository.resetThresholdsToDefaults()
        assertEquals(
            ThresholdConfig.DEFAULTS.dl1BarMidfootMaxOffsetCm,
            settingsRepository.getThresholds().dl1BarMidfootMaxOffsetCm,
            1e-6
        )

        // PRIV-1: UploadPolicy.NEVER prevents Gemini upload even when GeminiClient is supplied
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = fakeGemini,
            settingsRepository = settingsRepository
        )
        val rawVideo = File(tempDir, "priv_never.mp4")
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2)
        val bundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.DEADLIFT,
                rawVideoFile = rawVideo,
                preRecordedFrames = com.example.formcoach.core.dev.SyntheticLiftGenerator.generateRawFrames(spec),
                appSettings = loadedSettings
            )
        )
        assertFalse("Gemini must not be called when UploadPolicy is NEVER", bundle.usedGemini)
        assertEquals(0, fakeGemini.callCount)
        assertEquals("rules_only", database.dao().getSetById(bundle.setId)?.status)
    }

    @Test
    fun `DEV-10 SelfTest and DEV-11 DiagnosticsBundleExporter redact SEC-1 API key completely`() = runBlocking {
        val canarySecret = "AIzaSy_SUPER_SECRET_CANARY_KEY_DO_NOT_LEAK_98765"
        settingsRepository.apiKeyStore.setApiKey(canarySecret)

        val fakeGemini = FakeGeminiClient()
        val clock = FakeClock(1_750_000_000_000L)
        val selfTest = DeviceSelfTest(context, settingsRepository, fakeGemini, clock)
        val report = selfTest.runFullSelfTest()

        assertEquals(9, report.items.size)
        assertTrue("Expected all 9 self-test items (including MICROPHONE) to pass, got: ${report.items}", report.allPassed)
        assertTrue(report.items.any { it.checkId == "MICROPHONE" })
        assertTrue(File(context.filesDir, "self_test_latest.json").exists())

        val exporter = DiagnosticsBundleExporter(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            selfTest = selfTest,
            clock = clock
        )
        val exportedFile = exporter.exportDiagnosticsBundle(File(tempDir, "diag_out"))
        assertTrue(exportedFile.exists())
        val rawExportText = exportedFile.readText()

        // SEC-1 CRITICAL GATE: API key must NEVER appear anywhere in diagnostics bundle!
        assertFalse("SEC-1 VIOLATION: API key leaked into diagnostics bundle!", rawExportText.contains(canarySecret))

        val decoded = lenientJson.decodeFromString(DiagnosticsBundle.serializer(), rawExportText)
        assertFalse(decoded.apiKeyIncluded)
        assertEquals(9, decoded.selfTestReport.items.size)
    }

    @Test
    fun `NFR-8 robustness on missing pose model corrupt video zero-rep set clock jump and controller E2E`() = runBlocking {
        // 1. Missing MediaPipe model asset -> clean false initialization without crashing
        val detector = MediaPipePoseDetector(context, modelAssetName = "missing_model_bundle.task")
        assertFalse(detector.initialize())
        assertEquals("FALLBACK_SYNTHETIC", detector.activeDelegateName)
        detector.close()

        // 2. Corrupt / garbage video file + zero-rep idle frames + clock jump mid-stream
        val corruptVideo = File(tempDir, "corrupt_input.mp4").apply {
            writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05))
        }
        val clock = FakeClock(10_000L)
        val idleFrames = List(45) { idx ->
            if (idx == 20) clock.advanceByMs(3_600_000L) // +1h NTP clock jump mid-session
            PoseFrame(
                frameIndex = idx,
                timestampMs = idx * 33L,
                imageLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.5, 0.5, 0.1) },
                worldLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.1) },
                frameWidthPx = 1280,
                frameHeightPx = 720,
                numPosesDetected = 0
            )
        }
        val fakeGemini = FakeGeminiClient()
        val pass = OfflinePosePass(
            context = context,
            database = database,
            geminiClient = fakeGemini,
            settingsRepository = settingsRepository,
            poseDetector = detector,
            clock = clock
        )
        val zeroRepBundle = pass.processRecordedSet(
            SetProcessingRequest(
                liftType = LiftType.BACK_SQUAT,
                rawVideoFile = corruptVideo,
                preRecordedFrames = idleFrames
            )
        )
        assertEquals(0, zeroRepBundle.localizedSet.stateMachineSnapshot.repCount)
        assertFalse(zeroRepBundle.usedGemini)
        assertEquals(0, fakeGemini.callCount)

        // 3. FormCoachController workflow E2E + M1 SummarySpeaker, per-issue feedback, notes, delete-video-keep-metrics
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fakeSpeaker = FakeSummarySpeaker()
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = fakeGemini,
            summarySpeaker = fakeSpeaker,
            clock = clock,
            scope = controllerScope
        )
        controller.acknowledgeDisclaimer(heightCm = 180.0, apiKey = "AIza_controller_key")
        controller.saveLifterProfile(180.0, LoadUnits.KG, "ADVANCED", "Healthy knees")
        controller.selectLiftForNewSet(LiftType.DEADLIFT)

        val analyzed = controller.executeSetAnalysisFromSpec(
            FormCoachController.defaultFixtureSpecForLift(LiftType.DEADLIFT)
        )
        assertEquals(3, analyzed.localizedSet.stateMachineSnapshot.repCount)
        assertTrue(analyzed.usedGemini)
        assertTrue(settingsRepository.usageSummaryFlow.first().requestCount >= 1)
        assertTrue(settingsRepository.usageLedgerFlow.first().isNotEmpty())
        assertEquals(1, fakeSpeaker.spokenSummaries.size)

        // Mode C (silent) suppresses summary TTS
        controller.updateSetupState { it.copy(cueTimingMode = CueTimingMode.MODE_C) }
        controller.importStarterFixture(StarterFixtures.ALL.first())
        assertEquals("MODE_C must suppress spoken summary", 1, fakeSpeaker.spokenSummaries.size)

        // GEM-11 per-issue feedback, set notes, DEV-8 labels/ratings, and PRIV-3 delete video keep metrics
        controller.loadSetReview(analyzed.setId, analyzed)
        controller.submitIssueFeedback(analyzed.reportId, 1, "DL-7", "up", "Spot on")
        assertEquals("up", controller.reviewDetailState.value.feedbackByIssueIndex[1])

        controller.updateCurrentSetNotes("RPE 8 beltless")
        kotlinx.coroutines.delay(50.milliseconds)
        assertEquals("RPE 8 beltless", database.dao().getSetById(analyzed.setId)?.notes)

        controller.saveGroundTruthRepLabel(
            GroundTruthRepLabel(
                repNumber = 2,
                faultIds = listOf("DL-7"),
                maxSeverity = 2,
                primaryFaultClipSec = 4.2,
                isDeliberateExaggeratedFault = true,
                freeTextNote = "Hip rise"
            )
        )
        controller.saveSetEvalRating(
            variantTag = "static_8fps_low",
            ratings = listOf(IssueEvaluationRating(0, "DL-7", IssueJudgeVerdict.RIGHT)),
            actionabilityScore = 5
        )
        kotlinx.coroutines.delay(50.milliseconds)
        assertEquals(1, database.dao().getGroundTruthLabelsForSet(analyzed.setId).size)
        assertEquals(1, database.dao().getEvalRatingsForSet(analyzed.setId).size)

        controller.deleteCurrentSetVideoKeepMetrics()
        // Wait briefly for IO dispatch if needed
        kotlinx.coroutines.delay(50.milliseconds)
        assertNull(database.dao().getSetById(analyzed.setId)?.videoUri)
        assertEquals(3, database.dao().getRepsForSet(analyzed.setId).size)

        controller.deleteAllUserData()
        controllerScope.cancel()
    }

    @Test
    fun `M1 Room MIGRATION_1_2 upgrades v1 schema preserving rows and creating v2 columns and tables`() {
        val dbFile = File(tempDir, "migration_v1_to_v2.db")
        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `session_id` INTEGER NOT NULL, `lift` TEXT NOT NULL, `variant` TEXT NOT NULL, `load` REAL, `units` TEXT NOT NULL, `target_reps` INTEGER, `cue_mode` TEXT NOT NULL, `camera_facing` TEXT NOT NULL, `near_side` TEXT NOT NULL, `framing_status` TEXT NOT NULL, `scale_px_per_cm` REAL NOT NULL, `video_uri` TEXT, `landmark_file_uri` TEXT, `video_duration_ms` INTEGER NOT NULL, `trimmed_start_ms` INTEGER NOT NULL, `trimmed_end_ms` INTEGER NOT NULL, `recording_fps` INTEGER NOT NULL, `pose_fps_stats` TEXT NOT NULL, `status` TEXT NOT NULL, `created_at` INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `coach_reports` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `set_id` INTEGER NOT NULL, `model` TEXT NOT NULL, `mode` TEXT NOT NULL, `request_token_estimate` INTEGER NOT NULL, `latency_ms` INTEGER NOT NULL, `time_to_summary_ms` INTEGER NOT NULL, `raw_json` TEXT NOT NULL, `summary` TEXT NOT NULL, `issues` TEXT NOT NULL, `positives` TEXT NOT NULL, `next_set_focus` TEXT NOT NULL, `safety_flag` INTEGER NOT NULL, `disagreement_notes` TEXT, `camera_feedback` TEXT, `created_at` INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `feedback` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `report_issue_id` INTEGER NOT NULL, `thumbs` TEXT NOT NULL, `note` TEXT)")
                    db.execSQL("INSERT INTO `sets` VALUES (7, 1, 'DEADLIFT', 'CONVENTIONAL', 140.0, 'kg', 5, 'MODE_A', 'REAR', 'LEFT', 'GREEN', 3.5, '/tmp/v1.mp4', '/tmp/v1.json', 15000, 1000, 12000, 30, '{}', 'analyzed', 1700000000000)")
                    db.execSQL("INSERT INTO `coach_reports` VALUES (11, 7, 'gemini-4-argon', 'deep', 9500, 3200, 1100, '{}', 'Good pull.', '[]', '[]', 'Brace harder', 0, NULL, NULL, 1700000001000)")
                    db.execSQL("INSERT INTO `feedback` VALUES (3, 11, 'up', 'Nice')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        val sqliteDb = helper.writableDatabase
        FormCoachDatabase.MIGRATION_1_2.migrate(sqliteDb)

        sqliteDb.query("SELECT notes, proxy_video_uri FROM sets WHERE id = 7").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("", c.getString(0))
            assertTrue(c.isNull(1))
        }
        sqliteDb.query("SELECT prompt_tokens, cached_tokens, actual_cost_usd FROM coach_reports WHERE id = 11").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
            assertEquals(0, c.getInt(1))
            assertEquals(0.0, c.getDouble(2), 1e-6)
        }
        sqliteDb.execSQL("INSERT INTO `ground_truth_rep_labels` (`set_id`, `rep_number`, `fault_ids_json`, `max_severity`, `primary_fault_clip_sec`, `is_deliberate_fault`, `free_text_note`, `labeled_blind`, `updated_at`) VALUES (7, 1, '[]', 0, NULL, 0, 'clean', 1, 1700000002000)")
        sqliteDb.query("SELECT COUNT(*) FROM ground_truth_rep_labels WHERE set_id = 7").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        helper.close()
    }

    @Test
    fun `reconcileAndRepairRealWorkoutHistory removes phantom synthetic OHP row and repairs 0-rep 5-rep deadlift set`() = runBlocking {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "repair_settings.preferences_pb") }
        )
        val settingsRepo = SettingsRepository(dataStore, InMemoryApiKeyStore())
        val controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepo,
            geminiClient = FakeGeminiClient(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_794_373_849_951L),
            scope = controllerScope
        )

        // 1. Seed a phantom synthetic Overhead Press row (24-byte synthetic MP4)
        val ohpSpec = com.example.formcoach.core.dev.SyntheticSetSpec(
            liftType = com.example.formcoach.core.config.LiftType.OVERHEAD_PRESS,
            repCount = 3
        )
        controller.executeSetAnalysisFromSpec(ohpSpec)

        // 2. Seed a real 5-rep Deadlift landmark file whose initial DB row was saved with 0 reps & inverted trim bounds
        val dlSpec = com.example.formcoach.core.dev.SyntheticSetSpec(
            liftType = com.example.formcoach.core.config.LiftType.DEADLIFT,
            repCount = 5
        )
        val rawFrames = com.example.formcoach.core.dev.SyntheticLiftGenerator.generateRawFrames(dlSpec)
        val glitchedFrames = listOf(rawFrames.first().copy(frameIndex = 0, timestampMs = 56_938L)) + rawFrames
        val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
        val realTrimmedVideo = File(setsDir, "live_set_1794373623599_trimmed.mp4").apply {
            writeBytes(ByteArray(8_192) { 0x42 })
        }
        val realLandmarkFile = File(setsDir, "live_set_1794373623599_landmarks.json")
        val stream = com.example.formcoach.core.dev.LandmarkStreamFile(
            liftType = com.example.formcoach.core.config.LiftType.DEADLIFT,
            variant = com.example.formcoach.core.config.LiftVariant.CONVENTIONAL,
            nearSide = com.example.formcoach.core.pose.BodySide.RIGHT,
            scalePxPerCm = 3.93,
            profileHeightCm = 180.0,
            recordingFps = 30,
            frames = glitchedFrames.map { pf ->
                com.example.formcoach.core.dev.RecordedLandmarkFrame(
                    rawFrame = pf,
                    smoothedFrame = pf,
                    framingStatus = com.example.formcoach.core.pose.FramingEvaluator.evaluate(
                        pf,
                        com.example.formcoach.core.config.LiftType.DEADLIFT
                    )
                )
            }
        )
        realLandmarkFile.writeText(com.example.formcoach.core.dev.LandmarkStreamFile.toJsonString(stream))

        val sessionId = database.dao().insertSession(
            com.example.formcoach.data.db.SessionEntity(lifterId = 1L, startedAt = 1_794_373_849_951L, endedAt = 1_794_373_849_951L)
        )
        val brokenSetId = database.dao().insertSet(
            com.example.formcoach.data.db.SetEntity(
                sessionId = sessionId,
                lift = "DEADLIFT",
                variant = "CONVENTIONAL",
                load = 100.0,
                units = "kg",
                targetReps = 5,
                cueMode = "MODE_A",
                cameraFacing = "REAR",
                nearSide = "RIGHT",
                framingStatus = "AMBER",
                scalePxPerCm = 3.93,
                videoUri = realTrimmedVideo.absolutePath,
                landmarkFileUri = realLandmarkFile.absolutePath,
                videoDurationMs = 35_736L,
                trimmedStartMs = 56_938L,
                trimmedEndMs = 35_736L,
                recordingFps = 30,
                poseFpsStatsJson = """{"mean_fps":30.0,"min_fps":27.0}""",
                status = "analyzed",
                createdAt = 1_794_373_849_951L
            )
        )

        // Run maintenance reconciliation
        controller.reconcileAndRepairRealWorkoutHistory()

        val remainingSets = database.dao().getAllSets()
        assertEquals("Synthetic OHP set must be removed leaving only the real Deadlift set", 1, remainingSets.size)
        val repairedSet = remainingSets.single()
        assertEquals(brokenSetId, repairedSet.id)
        assertEquals("DEADLIFT", repairedSet.lift)
        assertEquals("Recording timestamp from filename must be restored", 1_794_373_623_599L, repairedSet.createdAt)
        assertTrue(
            "Inverted trim bounds must be fixed",
            repairedSet.trimmedStartMs < repairedSet.trimmedEndMs
        )
        val repairedReps = database.dao().getRepsForSet(brokenSetId)
        assertEquals("All 5 deadlift reps must be recovered", 5, repairedReps.count { it.counted })

        controllerScope.cancel()
        dsScope.cancel()
    }

    @Test
    fun `M6 NFR-5 StorageRetentionManager deletes expired unpinned raw videos keeps snippets metrics and baseline sets and warns below 2GB`() = runBlocking {
        val nowMs = 1_800_000_000_000L
        val dayMs = 86_400_000L
        val clock = FakeClock(nowMs)
        val dao = database.dao()

        val sessionId = dao.insertSession(com.example.formcoach.data.db.SessionEntity(lifterId = 1L, startedAt = nowMs - 25 * dayMs, endedAt = nowMs))

        // 1. Expired unpinned set (20 days old > 14-day retention): video deleted, metrics & snippet kept!
        val expiredVideo = File(tempDir, "expired_20d.mp4").apply { writeBytes(ByteArray(512) { 0x11 }) }
        val keptSnippet = File(tempDir, "kept_snippet.mp4").apply { writeBytes(ByteArray(256) { 0x22 }) }
        val expiredSetId = dao.insertSet(
            com.example.formcoach.data.db.SetEntity(
                sessionId = sessionId, lift = "DEADLIFT", variant = "CONVENTIONAL",
                load = 120.0, units = "kg", targetReps = 3, cueMode = "MODE_A", cameraFacing = "REAR",
                nearSide = "LEFT", framingStatus = "GREEN", scalePxPerCm = 3.5,
                videoUri = expiredVideo.absolutePath, videoDurationMs = 12_000L, trimmedStartMs = 0L, trimmedEndMs = 12_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", createdAt = nowMs - 20 * dayMs
            )
        )
        dao.insertRep(
            com.example.formcoach.data.db.RepEntity(
                setId = expiredSetId, repIndex = 1, counted = true, phaseTimestampsJson = "{}", durationsJson = "{}",
                romCm = 52.0, barPathJson = "[]", maxBarDeviationCm = 2.0, peakVelocityMpS = 0.72, meanVelocityMpS = 0.54,
                anglesAtKeyInstantsJson = "{}", hipShoulderRiseRatio = 1.1, faultsSummaryJson = "[]", notEvaluatedJson = "[]"
            )
        )
        val reportId = dao.insertCoachReport(
            com.example.formcoach.data.db.CoachReportEntity(
                setId = expiredSetId, model = "gemini-4-carbon", mode = "deep", requestTokenEstimate = 5000,
                latencyMs = 1000L, timeToSummaryMs = 300L, rawJson = "{}", summary = "Clean set.", issuesJson = "[]",
                positivesJson = "[]", nextSetFocus = "Stay tight", safetyFlag = false, disagreementNotes = null,
                cameraFeedback = null, createdAt = nowMs - 20 * dayMs
            )
        )
        dao.insertSnippets(
            listOf(
                com.example.formcoach.data.db.SnippetEntity(
                    reportId = reportId, issueFaultId = "DL-7", repIndicesJson = "[1]", startTsRawMs = 1000L, endTsRawMs = 4000L,
                    fileUri = keptSnippet.absolutePath, overlayConfigJson = "{}"
                )
            )
        )

        // 2. Expired Personal-Baseline-pinned set (30 days old, referenced by BaselineEntity): video MUST survive!
        val pinnedVideo = File(tempDir, "pinned_baseline_30d.mp4").apply { writeBytes(ByteArray(512) { 0x33 }) }
        val pinnedSetId = dao.insertSet(
            com.example.formcoach.data.db.SetEntity(
                sessionId = sessionId, lift = "BACK_SQUAT", variant = "HIGH_BAR",
                load = 100.0, units = "kg", targetReps = 3, cueMode = "MODE_A", cameraFacing = "REAR",
                nearSide = "LEFT", framingStatus = "GREEN", scalePxPerCm = 3.5,
                videoUri = pinnedVideo.absolutePath, videoDurationMs = 12_000L, trimmedStartMs = 0L, trimmedEndMs = 12_000L,
                recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", createdAt = nowMs - 30 * dayMs
            )
        )
        val pinnedRepId = dao.insertRep(
            com.example.formcoach.data.db.RepEntity(
                setId = pinnedSetId, repIndex = 1, counted = true, phaseTimestampsJson = "{}", durationsJson = "{}",
                romCm = 58.0, barPathJson = "[]", maxBarDeviationCm = 2.0, peakVelocityMpS = 0.80, meanVelocityMpS = 0.60,
                anglesAtKeyInstantsJson = "{}", hipShoulderRiseRatio = 1.0, faultsSummaryJson = "[]", notEvaluatedJson = "[]",
                isReference = true
            )
        )
        dao.insertBaseline(
            com.example.formcoach.data.db.BaselineEntity(
                lifterId = 1L, lift = "BACK_SQUAT", variant = "HIGH_BAR", startAnglesJson = "{}",
                romCm = 58.0, referenceRepId = pinnedRepId, normalizedLandmarkSequenceJson = "{}", createdAt = nowMs - 30 * dayMs
            )
        )

        // Simulate 1.2 GB free (< 2.0 GB NFR-5 threshold)
        val manager = com.example.formcoach.data.StorageRetentionManager(
            context = context,
            database = database,
            clock = clock,
            freeBytesProvider = { (1.2 * 1024 * 1024 * 1024).toLong() }
        )
        val status = manager.enforceRetentionAndEvaluateStorage(
            appSettings = com.example.formcoach.core.config.ModelAndAppSettings(rawVideoRetentionDays = 14)
        )

        assertEquals(1, status.deletedExpiredSetVideosCount)
        assertTrue(status.isLowStorageWarning)
        assertFalse("Expired unpinned video file must be deleted", expiredVideo.exists())
        assertNull(dao.getSetById(expiredSetId)?.videoUri)
        assertEquals("Metrics/reps must be retained after video auto-deletion", 1, dao.getRepsForSet(expiredSetId).size)
        assertTrue("Snippet clip must be retained after full-video auto-deletion", keptSnippet.exists())
        assertTrue("Pinned Personal Baseline set video must be retained", pinnedVideo.exists())
        assertNotNull(dao.getSetById(pinnedSetId)?.videoUri)
    }

    @Test
    fun `REC-6 the untrimmed recording is kept beside the clip for a day and then deleted`() = runBlocking {
        assertEquals(24, com.example.formcoach.core.config.ModelAndAppSettings().retainUntrimmedRecordingHours)
        val dao = database.dao()
        val recDir = File(tempDir, "rec6_untrimmed").apply { deleteRecursively(); mkdirs() }
        val nowMs = 1_800_000_000_000L
        val hourMs = 3_600_000L
        val clock = FakeClock(nowMs)
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = nowMs, endedAt = nowMs))
        suspend fun addSet(name: String, ageHours: Long, withTrimmed: Boolean = true): Triple<Long, File, File> {
            val raw = File(recDir, "$name.mp4").apply { writeBytes(ByteArray(256) { 1 }) }
            val trimmed = File(recDir, "${name}_trimmed.mp4")
            if (withTrimmed) trimmed.writeBytes(ByteArray(128) { 2 })
            val id = dao.insertSet(
                com.example.formcoach.data.db.SetEntity(
                    sessionId = sessionId, lift = "DEADLIFT", variant = "CONVENTIONAL",
                    load = 100.0, units = "kg", targetReps = 5, cueMode = "MODE_A", cameraFacing = "REAR",
                    nearSide = "LEFT", framingStatus = "GREEN", scalePxPerCm = 3.5,
                    videoUri = trimmed.absolutePath, videoDurationMs = 30_000L, trimmedStartMs = 0L, trimmedEndMs = 20_000L,
                    recordingFps = 30, poseFpsStatsJson = "{}", status = "analyzed", createdAt = nowMs - ageHours * hourMs
                )
            )
            return Triple(id, raw, trimmed)
        }
        val (_, freshRaw, freshTrimmed) = addSet("live_set_fresh", ageHours = 2)
        val (oldId, oldRaw, oldTrimmed) = addSet("live_set_old", ageHours = 30)
        val (_, orphanRaw, _) = addSet("live_set_no_clip", ageHours = 30, withTrimmed = false)

        val manager = com.example.formcoach.data.StorageRetentionManager(
            context = context, database = database, clock = clock, freeBytesProvider = { 10L * 1024 * 1024 * 1024 }
        )
        val status = manager.enforceRetentionAndEvaluateStorage(com.example.formcoach.core.config.ModelAndAppSettings())

        assertEquals(1, status.deletedUntrimmedRecordingsCount)
        assertTrue("Within 24 h the untrimmed recording is kept", freshRaw.exists())
        assertTrue(freshTrimmed.exists())
        assertFalse("After 24 h the untrimmed recording is deleted", oldRaw.exists())
        assertTrue("The stored clip is never touched", oldTrimmed.exists())
        assertEquals(oldTrimmed.absolutePath, dao.getSetById(oldId)?.videoUri)
        assertTrue("A recording whose clip is missing is the only video left and is kept", orphanRaw.exists())

        // Retention switched off: the remaining untrimmed recording goes on the next pass.
        val off = manager.enforceRetentionAndEvaluateStorage(
            com.example.formcoach.core.config.ModelAndAppSettings(retainUntrimmedRecordingHours = 0)
        )
        assertEquals(1, off.deletedUntrimmedRecordingsCount)
        assertFalse(freshRaw.exists())
    }

    @Test
    fun `REC-6 a stored retention of 0 hours from an older install becomes 24 unless the lifter chose it`() = runBlocking {
        settingsRepository.updateAppSettings { it.copy(retainUntrimmedRecordingHours = 0) }
        assertEquals(24, settingsRepository.getAppSettings().retainUntrimmedRecordingHours)

        settingsRepository.updateAppSettings {
            it.copy(retainUntrimmedRecordingHours = 0, retainUntrimmedRecordingHoursUserSelected = true)
        }
        assertEquals(0, settingsRepository.getAppSettings().retainUntrimmedRecordingHours)
    }
}
