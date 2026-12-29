package com.example.formcoach

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.pipeline.FileFrameSource
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.ReplaySpeedMode
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SetReviewDetailState
import java.io.File
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CUE-10 / UI-REVIEW (owner feedback 2026-11-28): Voice Cues are shown only for cues whose audio actually
 * played. Covers the review UI, the post-set pass (no simulated cue logs), and the v10 -> v11 migration.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class VoiceCuesSpokenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "voice_cues_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun benchSet(id: Long, sessionId: Long = 1L): SetEntity = SetEntity(
        id = id,
        sessionId = sessionId,
        lift = LiftType.BENCH_PRESS.name,
        variant = LiftVariant.FLAT_BENCH.name,
        load = 190.0,
        units = "lb",
        targetReps = null,
        cueMode = "MODE_A",
        cameraFacing = "REAR",
        nearSide = "LEFT",
        framingStatus = "GREEN",
        scalePxPerCm = 3.5,
        videoUri = "/tmp/fake_bench_trimmed.mp4",
        videoDurationMs = 20_000L,
        trimmedStartMs = 0L,
        trimmedEndMs = 20_000L,
        recordingFps = 30,
        poseFpsStatsJson = "{}",
        status = "analyzed",
        createdAt = 1_795_842_692_037L,
        countOnlyReps = 0
    )

    private fun cue(faultId: String, text: String, timestampMs: Long, delivered: Boolean, spoken: Boolean) = CueLogEntity(
        setId = 77L,
        timestampMs = timestampMs,
        faultIdOrEvent = faultId,
        text = text,
        triggerValues = "measured=1.0, threshold=0.5",
        delivered = delivered,
        suppressedReason = if (delivered) null else "no_between_rep_pause",
        spoken = spoken
    )

    @Test
    fun `Voice Cues button and rep cue line appear only when a cue was actually spoken`() {
        val pts = """{"repStartMs":1000,"concentricStartMs":1200,"midPointMs":1600,"lockoutMs":2000,"eccentricStartMs":2300,"repEndMs":3000}"""
        val rep = RepEntity(
            id = 1, setId = 77L, repIndex = 1, counted = true, phaseTimestampsJson = pts, durationsJson = "{}", romCm = 34.0,
            barPathJson = "[]", maxBarDeviationCm = 2.0, peakVelocityMpS = 0.45, meanVelocityMpS = 0.39, anglesAtKeyInstantsJson = "{}",
            hipShoulderRiseRatio = null, faultsSummaryJson = """["BP-2"]""", notEvaluatedJson = "[]", isReference = false
        )
        val report = CoachReportEntity(
            setId = 77L, model = "test-model", mode = "deep", requestTokenEstimate = 0, latencyMs = 0L, timeToSummaryMs = 0L,
            rawJson = "{}", summary = "Solid bench set.", issuesJson = "[]", positivesJson = "[]", nextSetFocus = "",
            safetyFlag = false, disagreementNotes = null, cameraFeedback = null, createdAt = 1_795_842_700_000L
        )
        // What every pre-fix set looked like: the arbiter "delivered" the cue, but nothing was played
        var logs by mutableStateOf(
            listOf(cue("BP-2", "Stack wrists over elbows.", 3_100L, delivered = true, spoken = false))
        )
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = SetReviewDetailState(setEntity = benchSet(77L), reps = listOf(rep), cueLogs = logs, report = report),
                appSettings = ModelAndAppSettings(),
                thresholds = ThresholdConfig.DEFAULTS,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("tab_reps").performClick()
        // The header (where the button lives) must be on screen, or "button absent" would prove nothing
        assertEquals(1, composeRule.onAllNodesWithText("Your Reps").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("btn_why_cue_log").assertDoesNotExist()
        assertTrue(composeRule.onAllNodesWithText("Voice Cues", substring = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_row_1"))
        composeRule.onNodeWithTag("rep_row_1").assertExists()
        assertEquals(1, composeRule.onAllNodesWithText("34 cm bar travel", substring = true).fetchSemanticsNodes().size)
        assertTrue(composeRule.onAllNodesWithText("Coach cue:", substring = true).fetchSemanticsNodes().isEmpty())

        // One cue really played; two others were logged but never played
        logs = listOf(
            cue("BP-2", "Stack wrists over elbows.", 3_100L, delivered = true, spoken = true),
            cue("BP-6", "Straighten your wrists.", 6_200L, delivered = true, spoken = false),
            cue("BP-1", "Touch lower on your chest.", 9_300L, delivered = false, spoken = false)
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasTestTag("rep_row_1"))
        assertEquals(1, composeRule.onAllNodesWithText("Coach cue: \"Stack wrists over elbows.\"").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("reps_lazy_list").performScrollToNode(hasText("Your Reps"))
        composeRule.onNodeWithTag("btn_why_cue_log").assertExists()
        assertEquals(1, composeRule.onAllNodesWithText("Voice Cues (1)").fetchSemanticsNodes().size)

        // The dialog lists only the cue that was spoken
        composeRule.onNodeWithTag("btn_why_cue_log").performClick()
        assertEquals(1, composeRule.onAllNodesWithText("Spoken aloud", substring = true).fetchSemanticsNodes().size)
        assertTrue(composeRule.onAllNodesWithText("Straighten your wrists.", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Touch lower on your chest.", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Not spoken", substring = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("btn_close_why_dialog").performClick()
        assertTrue(composeRule.onAllNodesWithTag("btn_close_why_dialog").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a set processed without a live session stores no cue logs and no spoken faults`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java).allowMainThreadQueries().build()
        try {
            val clock = FakeClock(1_795_843_418_608L)
            val pass = OfflinePosePass(context = context, database = database, geminiClient = FakeGeminiClient(), clock = clock)
            val spec = SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                fps = 30,
                leadOutSec = 8.0,
                injectedFaults = listOf(FaultInjection("DL-7", 1.85, setOf(2)))
            )
            val rawVideoFile = File(tempDir, "orphan_like_deadlift.mp4")
            val frameSource = FileFrameSource(
                frames = SyntheticLiftGenerator.generateRawFrames(spec),
                speedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE,
                clock = clock
            )
            frameSource.startRecording(rawVideoFile)
            val streamedFrames = frameSource.frameStream().toList()
            frameSource.stopRecording()

            // Same shape as an orphan import or upload: recorded frames, but no live cue logs
            val bundle = pass.processRecordedSet(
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
            assertEquals(3, database.dao().getRepsForSet(bundle.setId).count { it.counted })
            assertTrue("no cue was spoken, so no cue log may be stored", bundle.cueLogs.isEmpty())
            assertTrue(database.dao().getCueLogsForSet(bundle.setId).isEmpty())

            val faults = database.dao().getFaultsForSet(bundle.setId)
            assertTrue("the set must still record its measured faults, got $faults", faults.any { it.faultId == "DL-7" })
            assertTrue(faults.none { it.cueSpoken })
            assertTrue(faults.all { it.cueText == null })
        } finally {
            database.close()
        }
    }

    @Test
    fun `a v10 database opens under Room v11 with history kept and every old cue log marked not spoken`() = runBlocking {
        val dbFile = File(tempDir, "room_v10_to_v11.db")
        fun openWithRoom(): FormCoachDatabase =
            // No destructive fallback here: a missing or wrong migration must fail this test, not wipe the data
            Room.databaseBuilder(context, FormCoachDatabase::class.java, dbFile.absolutePath)
                .addMigrations(*FormCoachDatabase.ALL_MIGRATIONS)
                .allowMainThreadQueries()
                .build()

        // 1. Let Room create the schema and some history
        val created = openWithRoom()
        val lifterId = created.dao().upsertLifterProfile(LifterProfileEntity(heightCm = 175.0, createdAt = 1L))
        val sessionId = created.dao().insertSession(
            SessionEntity(lifterId = lifterId, startedAt = 1_795_843_000_000L, endedAt = null, notes = "ohp")
        )
        val setId = created.dao().insertSet(benchSet(id = 0L, sessionId = sessionId))
        created.close()

        // 2. Rewind cue_logs to the exact v10 table (DDL copied from a v10 database) with two old rows
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL("DROP TABLE `cue_logs`")
            raw.execSQL(
                "CREATE TABLE `cue_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `set_id` INTEGER NOT NULL, " +
                    "`timestamp` INTEGER NOT NULL, `fault_id` TEXT NOT NULL, `text` TEXT NOT NULL, `trigger_values` TEXT NOT NULL, " +
                    "`delivered` INTEGER NOT NULL, `suppressed_reason` TEXT, " +
                    "FOREIGN KEY(`set_id`) REFERENCES `sets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
            )
            raw.execSQL("CREATE INDEX `index_cue_logs_set_id` ON `cue_logs` (`set_id`)")
            raw.execSQL(
                "INSERT INTO cue_logs (set_id, timestamp, fault_id, text, trigger_values, delivered, suppressed_reason) " +
                    "VALUES ($setId, 4200, 'OP-2', 'Bar close — chin back.', 'measured=9.1, threshold=8.0', 1, NULL)"
            )
            raw.execSQL(
                "INSERT INTO cue_logs (set_id, timestamp, fault_id, text, trigger_values, delivered, suppressed_reason) " +
                    "VALUES ($setId, 14167, 'OP-2', 'Bar close — chin back.', 'occurrence=4', 0, 'silenced_after_tip_escalation')"
            )
            raw.version = 10
        }

        // 3. Room v11 must migrate it (Room validates the migrated schema when it opens the file)
        val migrated = openWithRoom()
        val keptSet = migrated.dao().getSetById(setId)
        assertNotNull("the set must survive the migration", keptSet)
        assertEquals(190.0, keptSet!!.load ?: -1.0, 1e-9)
        val logs = migrated.dao().getCueLogsForSet(setId)
        assertEquals(2, logs.size)
        assertEquals(listOf(true, false), logs.map { it.delivered })
        assertEquals("Bar close — chin back.", logs.first().text)
        assertTrue("old rows cannot be told apart from simulated ones, so none is spoken", logs.none { it.spoken })

        // New rows can be stored as spoken
        migrated.dao().insertCueLogs(listOf(cue("OP-6", "Bar on your shoulders.", 6_433L, delivered = true, spoken = true).copy(setId = setId)))
        assertEquals(1, migrated.dao().getCueLogsForSet(setId).count { it.spoken })
        migrated.close()
    }

    @Test
    fun `MIGRATION_10_11 is registered, adds spoken with a zero default, and is harmless to run twice`() {
        assertEquals(FormCoachDatabase.SCHEMA_VERSION, FormCoachDatabase.ALL_MIGRATIONS.last().endVersion)
        assertTrue(FormCoachDatabase.ALL_MIGRATIONS.contains(FormCoachDatabase.MIGRATION_10_11))

        val dbFile = File(tempDir, "migration_v10_to_v11.db")
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE `cue_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `set_id` INTEGER NOT NULL, " +
                            "`timestamp` INTEGER NOT NULL, `fault_id` TEXT NOT NULL, `text` TEXT NOT NULL, `trigger_values` TEXT NOT NULL, " +
                            "`delivered` INTEGER NOT NULL, `suppressed_reason` TEXT)"
                    )
                    db.execSQL("INSERT INTO cue_logs VALUES (275, 76, 4200, 'OP-2', 'Bar close — chin back.', 'rep=1', 1, NULL)")
                    db.execSQL("INSERT INTO cue_logs VALUES (279, 76, 14167, 'OP-2', 'Bar close — chin back.', 'rep=5', 0, 'silenced_after_tip_escalation')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_10_11.migrate(db)
        FormCoachDatabase.MIGRATION_10_11.migrate(db)

        db.query("SELECT id, delivered, spoken FROM cue_logs ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(275, c.getInt(0)); assertEquals(1, c.getInt(1)); assertEquals(0, c.getInt(2))
            assertTrue(c.moveToNext())
            assertEquals(279, c.getInt(0)); assertEquals(0, c.getInt(1)); assertEquals(0, c.getInt(2))
            assertFalse(c.moveToNext())
        }
        var spokenColumns = 0
        db.query("PRAGMA table_info(`cue_logs`)").use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) if (c.getString(nameIdx) == "spoken") spokenColumns += 1
        }
        assertEquals(1, spokenColumns)
        helper.close()
    }

    @Test
    fun `M_TRK2 autoEndSetEnabled persists independently of voice commands and voice source records transcript`() = runBlocking {
        val dsScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        try {
            val ds = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { File(tempDir, "m_trk2_settings.preferences_pb") }
            )
            val repo = com.example.formcoach.data.settings.SettingsRepository(
                ds,
                com.example.formcoach.data.settings.InMemoryApiKeyStore()
            )
            assertTrue(repo.getAppSettings().autoEndSetEnabled)
            repo.updateAppSettings { it.copy(autoEndSetEnabled = false, voiceCommandsEnabled = true) }
            val updated = repo.getAppSettings()
            assertFalse(updated.autoEndSetEnabled)
            assertTrue(updated.voiceCommandsEnabled)
            repo.updateAppSettings { it.copy(autoEndSetEnabled = true) }
            assertTrue(repo.getAppSettings().autoEndSetEnabled)
        } finally {
            dsScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }

        val voice = com.example.formcoach.audio.FakeVoiceCommandSource()
        voice.updateListeningState(true, com.example.formcoach.core.voice.VoiceCommandContextState.PAUSE)
        assertEquals(
            com.example.formcoach.core.voice.VoiceCommand.END_SET,
            voice.simulateSpokenTranscript("coach end set")
        )
        assertTrue(voice.lastMatchedTranscript!!.contains("coach end set"))
    }
}
