package com.example.formcoach

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiRequestPayloadBuilder
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.SetProcessingRequest
import com.example.formcoach.pipeline.VideoProcessor
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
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
 * M_VAR1 (VAR-1, VAR-2, VAR-3, VAR-4, SQV-1..3, GEM-2, CUE-7, Section 0 #3):
 * End-to-end Android verification of Room MIGRATION_12_13, unpicked squat request hiding,
 * 2-consecutive-set auto-switch + backfill of set 1, one-tap Review UI suggestion Accept/Keep,
 * and Settings threshold persistence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class SquatVariantPolicyRobolectricTest {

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
    private val clock = FakeClock(1_797_700_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "mvar1_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "mvar1_settings.preferences_pb") }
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

    private fun squatRequest(
        name: String,
        specVariant: LiftVariant = LiftVariant.HIGH_BAR,
        requestVariant: LiftVariant = LiftVariant.HIGH_BAR,
        lockedByUser: Boolean = false
    ): SetProcessingRequest {
        val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = specVariant, repCount = 2)
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val video = File(tempDir, "$name.mp4").also { VideoProcessor.writeSyntheticTestMp4IfNeeded(it) }
        return SetProcessingRequest(
            liftType = LiftType.BACK_SQUAT,
            liftVariant = requestVariant,
            variantLockedByUser = lockedByUser,
            rawVideoFile = video,
            preRecordedFrames = frames,
            overrideScalePxPerCm = spec.scalePxPerCm,
            thresholds = ThresholdConfig.DEFAULTS,
            runGeminiDebrief = true
        )
    }

    @Test
    fun `VAR-3 Room MIGRATION_12_13 adds nullable ai_suggested_variant idempotently and preserves existing sets`() {
        assertEquals(13, FormCoachDatabase.SCHEMA_VERSION)
        assertEquals(FormCoachDatabase.SCHEMA_VERSION, FormCoachDatabase.ALL_MIGRATIONS.last().endVersion)
        assertTrue(FormCoachDatabase.ALL_MIGRATIONS.contains(FormCoachDatabase.MIGRATION_12_13))

        val dbFile = File(tempDir, "migration_v12_to_v13.db")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE `sets` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `session_id` INTEGER NOT NULL,
                                `lift` TEXT NOT NULL,
                                `variant` TEXT NOT NULL,
                                `created_at` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL("INSERT INTO `sets` VALUES (44, 44, 'BACK_SQUAT', 'BOX_SSB', 1795000000000)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_12_13.migrate(db)
        FormCoachDatabase.MIGRATION_12_13.migrate(db) // idempotent

        db.query("SELECT id, variant, ai_suggested_variant FROM sets WHERE id = 44").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(44L, c.getLong(0))
            assertEquals("BOX_SSB", c.getString(1))
            assertTrue("existing row defaults to null suggestion", c.isNull(2))
        }
        helper.close()
        assertTrue(SQLiteDatabase.deleteDatabase(dbFile))

        // End-to-end Room builder migration: rewind a real Room-created DB to v12 (without ai_suggested_variant)
        // and open through FormCoachDatabase.builderFor so Room's full schema validator checks MIGRATION_12_13.
        val roomDbFile = File(tempDir, "room_v12_to_v13.db")
        fun openAsApp(): FormCoachDatabase =
            FormCoachDatabase.builderFor(context, roomDbFile.absolutePath).allowMainThreadQueries().build()
        val created = openAsApp()
        val setId = runBlocking {
            val profileId = created.dao().upsertLifterProfile(
                com.example.formcoach.data.db.LifterProfileEntity(heightCm = 175.0, createdAt = 1L)
            )
            val sessionId = created.dao().insertSession(
                com.example.formcoach.data.db.SessionEntity(lifterId = profileId, startedAt = 1000L, endedAt = 1000L)
            )
            created.dao().insertSet(
                com.example.formcoach.data.db.SetEntity(
                    sessionId = sessionId,
                    lift = LiftType.BACK_SQUAT.name,
                    variant = LiftVariant.HIGH_BAR.name,
                    load = 100.0,
                    units = "kg",
                    targetReps = 5,
                    cueMode = "MODE_A",
                    cameraFacing = "REAR",
                    nearSide = "LEFT",
                    framingStatus = "GREEN",
                    scalePxPerCm = 3.5,
                    videoUri = null,
                    videoDurationMs = 10_000L,
                    trimmedStartMs = 0L,
                    trimmedEndMs = 10_000L,
                    recordingFps = 30,
                    poseFpsStatsJson = "{}",
                    status = "analyzed",
                    createdAt = 1000L
                )
            )
        }
        created.close()

        SQLiteDatabase.openDatabase(roomDbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            val v13Ddl = raw.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='sets'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            assertTrue(v13Ddl, v13Ddl.contains("`ai_suggested_variant` TEXT"))
            val v12Ddl = v13Ddl.replace(", `ai_suggested_variant` TEXT", "")
            assertFalse(v12Ddl.contains("ai_suggested_variant"))
            val indexDdl = raw.rawQuery("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='sets' AND sql IS NOT NULL", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            raw.execSQL("PRAGMA foreign_keys = OFF")
            raw.execSQL("ALTER TABLE `sets` RENAME TO `sets_v13`")
            raw.execSQL(v12Ddl)
            val cols = raw.rawQuery("PRAGMA table_info(`sets`)", null)
                .use { c -> buildList { while (c.moveToNext()) add("`" + c.getString(1) + "`") } }
            val colCsv = cols.joinToString(", ")
            raw.execSQL("INSERT INTO `sets` ($colCsv) SELECT $colCsv FROM `sets_v13`")
            raw.execSQL("DROP TABLE `sets_v13`")
            indexDdl.forEach { raw.execSQL(it) }
            raw.version = 12
        }

        val migrated = openAsApp()
        val kept = runBlocking { migrated.dao().getSetById(setId) }!!
        assertEquals(LiftVariant.HIGH_BAR.name, kept.variant)
        assertNull(kept.aiSuggestedVariant)
        assertEquals(13, migrated.openHelper.readableDatabase.version)
        migrated.close()
        assertTrue(SQLiteDatabase.deleteDatabase(roomDbFile))
    }

    @Test
    fun `VAR-1 VAR-3 VAR-4 unpicked squat hides phone guess from Gemini, 1st AI diff suggests, 2nd consecutive switches and backfills set 1`() = runBlocking {
        val dao = database.dao()

        // Set 1: unpicked squat (even with SSB-like frames) -> phone does not auto-guess SSB, Gemini gets UNSPECIFIED,
        // and single AI "BOX_SSB" keeps HIGH_BAR with one-tap suggestion BOX_SSB.
        fakeGemini.simulatedDetectedVariant = "BOX_SSB"
        val set1Bundle = pass().processRecordedSet(
            squatRequest("sq_set1", specVariant = LiftVariant.SSB, requestVariant = LiftVariant.HIGH_BAR, lockedByUser = false)
        )
        val req1 = fakeGemini.recordedRequests.last()
        assertEquals(KinematicJsonBuilder.UNSPECIFIED_VARIANT_JSON, req1.kinematicPayload.variant)
        assertTrue(req1.kinematicJson.contains("\"variant\":\"UNSPECIFIED\""))
        val preview1 = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(req1).first
        assertTrue(preview1.contains("Lift: Back Squat (${GeminiDynamicPromptBuilder.UNSPECIFIED_VARIANT_PROMPT})"))
        assertFalse(preview1.contains("Lift: Back Squat (SSB)"))
        assertTrue(fakeGemini.recordedRequestJsons.last().toString().contains(GeminiDynamicPromptBuilder.UNSPECIFIED_VARIANT_PROMPT))

        val set1After1 = dao.getSetById(set1Bundle.setId)!!
        assertEquals(LiftVariant.HIGH_BAR.name, set1After1.variant)
        assertFalse(set1After1.variantUserSelected)
        assertEquals(LiftVariant.BOX_SSB.name, set1After1.aiSuggestedVariant)

        // Set 2 (10 min later, same workout): AI also returns BOX_SSB -> switches Set 2 AND backfills Set 1!
        clock.advanceByMs(10L * 60_000L)
        fakeGemini.simulatedDetectedVariant = "BOX_SSB"
        val set2Bundle = pass().processRecordedSet(
            squatRequest("sq_set2", specVariant = LiftVariant.BOX_SSB, requestVariant = LiftVariant.HIGH_BAR, lockedByUser = false)
        )
        val set2After2 = dao.getSetById(set2Bundle.setId)!!
        val set1After2 = dao.getSetById(set1Bundle.setId)!!
        assertEquals(LiftVariant.BOX_SSB.name, set2After2.variant)
        assertNull(set2After2.aiSuggestedVariant)
        assertEquals("set 1 in the same workout backfills to BOX_SSB", LiftVariant.BOX_SSB.name, set1After2.variant)
        assertNull("set 1 suggestion cleared after backfill", set1After2.aiSuggestedVariant)
        val set1Lm = LandmarkStreamFile.fromJsonString(File(set1After2.landmarkFileUri!!).readText())
        assertEquals(LiftVariant.BOX_SSB, set1Lm.variant)

        // Set 3 (10 min later): AI returns LOW_BAR -> normalized to HIGH_BAR, never switches to LOW_BAR or suggests LOW_BAR
        clock.advanceByMs(10L * 60_000L)
        fakeGemini.simulatedDetectedVariant = "LOW_BAR"
        val set3Bundle = pass().processRecordedSet(
            squatRequest("sq_set3", specVariant = LiftVariant.HIGH_BAR, requestVariant = LiftVariant.HIGH_BAR, lockedByUser = false)
        )
        val set3 = dao.getSetById(set3Bundle.setId)!!
        assertEquals(LiftVariant.HIGH_BAR.name, set3.variant)
        assertNull(set3.aiSuggestedVariant)

        // Set 4 (explicitly picked SSB): Gemini receives "SSB", and AI "BOX_BARBELL" never overrides or suggests
        clock.advanceByMs(10L * 60_000L)
        fakeGemini.simulatedDetectedVariant = "BOX_BARBELL"
        val set4Bundle = pass().processRecordedSet(
            squatRequest("sq_set4", specVariant = LiftVariant.SSB, requestVariant = LiftVariant.SSB, lockedByUser = true)
        )
        val req4 = fakeGemini.recordedRequests.last()
        assertEquals(LiftVariant.SSB.name, req4.kinematicPayload.variant)
        val set4 = dao.getSetById(set4Bundle.setId)!!
        assertEquals(LiftVariant.SSB.name, set4.variant)
        assertTrue(set4.variantUserSelected)
        assertNull(set4.aiSuggestedVariant)
    }

    @Test
    fun `VAR-3 Review UI suggestion card supports one-tap Switch and Keep, and Keep blocks re-suggestion on re-analysis`() {
        val dao = database.dao()

        // Set A: single AI BOX_BARBELL -> suggestion card shown -> tap Switch
        fakeGemini.simulatedDetectedVariant = "BOX_BARBELL"
        val setA = runBlocking { pass().processRecordedSet(squatRequest("ui_set_a")) }

        // Set B (2 hours later so independent workout): single AI SSB -> suggestion card shown -> tap Keep
        clock.advanceByMs(120L * 60_000L)
        fakeGemini.simulatedDetectedVariant = "SSB"
        val setB = runBlocking { pass().processRecordedSet(squatRequest("ui_set_b")) }

        controller.acknowledgeDisclaimer(175.0, "")
        composeRule.setContent { FormCoachApp(controller = controller, startOnHomeIfAcknowledged = true) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("screen_home").fetchSemanticsNodes().isNotEmpty()
        }

        // Open Set A -> verify card -> tap Switch to Barbell Box Squat
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("history_set_item_${setA.setId}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_set_item_${setA.setId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_variant_suggestion_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_accept_variant_suggestion").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            val row = runBlocking { dao.getSetById(setA.setId) }
            row?.variant == LiftVariant.BOX_BARBELL.name &&
                row.variantUserSelected &&
                row.aiSuggestedVariant == null &&
                composeRule.onAllNodesWithTag("review_variant_suggestion_card").fetchSemanticsNodes().isEmpty()
        }

        // Open Set B -> verify card -> tap Keep High Bar Squat
        composeRule.onNodeWithTag("nav_history").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("history_set_item_${setB.setId}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_set_item_${setB.setId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("review_variant_suggestion_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_dismiss_variant_suggestion").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            val row = runBlocking { dao.getSetById(setB.setId) }
            row?.variant == LiftVariant.HIGH_BAR.name &&
                row.variantUserSelected &&
                row.aiSuggestedVariant == null &&
                composeRule.onAllNodesWithTag("review_variant_suggestion_card").fetchSemanticsNodes().isEmpty()
        }

        // Re-analyzing Set B with AI "SSB" must respect the lifter's Keep choice and never re-suggest
        fakeGemini.simulatedDetectedVariant = "SSB"
        runBlocking { pass().reanalyzeExistingSet(setB.setId, mode = DebriefMode.DEEP) }
        val afterReanalyze = runBlocking { dao.getSetById(setB.setId) }!!
        assertEquals(LiftVariant.HIGH_BAR.name, afterReanalyze.variant)
        assertTrue(afterReanalyze.variantUserSelected)
        assertNull(afterReanalyze.aiSuggestedVariant)
    }

    @Test
    fun `Section 0 #3 M_VAR1 Settings thresholds persist in DataStore and reset cleanly`() = runBlocking {
        assertFalse(settingsRepository.getThresholds().phoneAutoDetectsSquatVariant)
        assertEquals(2, settingsRepository.getThresholds().aiSquatVariantConfirmSets)
        assertEquals(60.0, settingsRepository.getThresholds().sqAiVariantSameWorkoutMaxGapMin, 1e-9)

        settingsRepository.updateThreshold("sqPhoneVariantAutoDetectEnabled", 1.0)
        settingsRepository.updateThreshold("sqAiVariantConfirmSets", 3.0)
        settingsRepository.updateThreshold("sqAiVariantSameWorkoutMaxGapMin", 45.0)

        val updated = settingsRepository.getThresholds()
        assertTrue(updated.phoneAutoDetectsSquatVariant)
        assertEquals(3, updated.aiSquatVariantConfirmSets)
        assertEquals(45.0, updated.sqAiVariantSameWorkoutMaxGapMin, 1e-9)

        settingsRepository.resetThresholdsToDefaults()
        val reset = settingsRepository.getThresholds()
        assertFalse(reset.phoneAutoDetectsSquatVariant)
        assertEquals(2, reset.aiSquatVariantConfirmSets)
        assertEquals(60.0, reset.sqAiVariantSameWorkoutMaxGapMin, 1e-9)
    }
}
