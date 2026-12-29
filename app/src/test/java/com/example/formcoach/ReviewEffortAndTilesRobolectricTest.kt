package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.data.db.SetEntity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.buildEffortSheetState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Post-Set Review: clickable header tiles (Avg bar speed -> rep speed table, Slowdown -> "How hard was that set?"
 * sheet), one-tap RPE rating persisted to Room, estimated max shown only once weight + RPE make it reliable,
 * and pounds as the default weight unit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class ReviewEffortAndTilesRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "effort_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "effort_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_720_000_000_000L),
            scope = controllerScope
        )
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        // Non-blocking cancel: joining a Main-dispatched scope from the test's main thread can deadlock
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `tiles jump to the speed table and open the effort sheet, RPE is one tap, estimated max needs weight and RPE`() {
        val bundle = runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 5)
            )
        }
        assertEquals(LoadUnits.LB, controller.appSettingsState.value.defaultUnits)
        assertEquals(LoadUnits.LB, controller.setupState.value.loadUnits)

        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            val thresholds by controller.thresholdsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = thresholds,
                onFeedback = { _, _ -> },
                onSaveLoad = { load, units -> controller.updateCurrentSetLoad(load, units) },
                onSaveRpe = { rpe -> controller.updateCurrentSetRpe(rpe) },
                displayUnits = settings.defaultUnits,
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("tile_review_avg_speed").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Avg bar speed tile -> Details › Reps & Speed, scrolled to the rep speed table
        composeRule.onNodeWithTag("tile_review_avg_speed").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chip_details_reps").assertIsDisplayed()
        composeRule.onNodeWithTag("review_vbt_summary_card").assertIsDisplayed()

        // 2. Reps tile -> back to the top of the rep list
        composeRule.onNodeWithTag("tile_review_reps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rep_row_1").assertIsDisplayed()

        // 3. Header RPE chip -> one-tap picker -> saved to Room and collapsed to "RPE 9 ✎"
        composeRule.onNodeWithTag("chip_post_set_rpe").assertTextContains("+ Rate RPE").performClick()
        composeRule.onNodeWithTag("rpe_quick_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_rpe_9").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { database.dao().getSetById(bundle.setId)?.userRpe } == 9.0
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("rpe_quick_picker").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("chip_post_set_rpe").assertTextContains("RPE 9 ✎")

        // 4. Slowdown tile -> "How hard was that set?" sheet
        composeRule.onNodeWithTag("tile_review_slowdown").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("sheet_effort_details").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("effort_slowdown_headline").assertIsDisplayed()
        composeRule.onNodeWithTag("effort_fatigue_gauge").performScrollTo().assertIsDisplayed()
        // Bar-speed RPE stays hidden until the lifter's own ratings calibrate it (no generic guess)
        composeRule.onNodeWithTag("effort_rpe_model_status").performScrollTo()
            .assertTextContains("to unlock bar-speed RPE estimates", substring = true)
        assertTrue(composeRule.onAllNodesWithTag("effort_predicted_rpe").fetchSemanticsNodes().isEmpty())
        // No weight yet -> no estimated max, with a clear way to add it
        composeRule.onNodeWithTag("effort_e1rm_missing").performScrollTo()
            .assertTextContains("Add the weight to see an estimated max.")
        assertTrue(composeRule.onAllNodesWithTag("effort_e1rm_range").fetchSemanticsNodes().isEmpty())

        // 5. Change the rating inside the sheet (one tap) and add the weight -> a reliable estimated-max range appears
        composeRule.onNodeWithTag("chip_rpe_8").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { database.dao().getSetById(bundle.setId)?.userRpe } == 8.0
        }
        controller.updateCurrentSetLoad(225.0, LoadUnits.LB)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("effort_e1rm_range").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("effort_e1rm_range").performScrollTo().assertTextContains(" lb", substring = true)
        composeRule.onNodeWithTag("btn_effort_how_it_works").performScrollTo().performClick()
        composeRule.onNodeWithText("Slowdown = how much slower your last rep was", substring = true).assertExists()
        composeRule.onNodeWithTag("btn_effort_sheet_done").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("sheet_effort_details").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("chip_post_set_rpe").assertTextContains("RPE 8 ✎")
    }

    @Test
    fun `Room MIGRATION_2_3 adds the nullable user_rpe column without touching existing workout history`() {
        val dbFile = File(tempDir, "migration_v2_to_v3.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `session_id` INTEGER NOT NULL, " +
                            "`lift` TEXT NOT NULL, `variant` TEXT NOT NULL, `load` REAL, `units` TEXT NOT NULL, `target_reps` INTEGER, " +
                            "`cue_mode` TEXT NOT NULL, `camera_facing` TEXT NOT NULL, `near_side` TEXT NOT NULL, `framing_status` TEXT NOT NULL, " +
                            "`scale_px_per_cm` REAL NOT NULL, `video_uri` TEXT, `proxy_video_uri` TEXT, `landmark_file_uri` TEXT, " +
                            "`video_duration` INTEGER NOT NULL, `trimmed_start` INTEGER NOT NULL, `trimmed_end` INTEGER NOT NULL, " +
                            "`recording_fps` INTEGER NOT NULL, `pose_fps_stats` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                            "`notes` TEXT NOT NULL DEFAULT '', `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "INSERT INTO `sets` VALUES (11, 1, 'BACK_SQUAT', 'BOX_SSB', NULL, 'kg', NULL, 'MODE_A', 'REAR', 'LEFT', 'GREEN', " +
                            "4.0, '/tmp/v.mp4', NULL, '/tmp/l.json', 41000, 0, 41000, 30, '{}', 'analyzed', '', 1794720455498)"
                    )
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_2_3.migrate(db)
        db.query("SELECT variant, created_at, user_rpe FROM sets WHERE id = 11").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("BOX_SSB", c.getString(0))
            assertEquals(1794720455498L, c.getLong(1))
            assertTrue(c.isNull(2))
        }
        db.execSQL("UPDATE sets SET user_rpe = 8.5 WHERE id = 11")
        db.query("SELECT user_rpe FROM sets WHERE id = 11").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(8.5, c.getDouble(0), 1e-9)
        }
        helper.close()
    }

    @Test
    fun `change variation from the review title sticks through repairs, and Low Bar is only kept when the lifter picks it`() {
        val bundle = runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 3)
            )
        }
        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = controller.thresholdsState.value,
                onFeedback = { _, _ -> },
                onChangeVariant = { v -> controller.updateCurrentSetVariant(v) },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("review_exercise_title", useUnmergedTree = true).assertTextEquals("High Bar Squat")

        // Tap the exercise name -> pick Low Bar
        composeRule.onNodeWithTag("btn_change_variation").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("sheet_change_variation").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("High bar and low bar look the same on video", substring = true).assertExists()
        composeRule.onNodeWithTag("option_variant_low_bar").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            val row = runBlocking { database.dao().getSetById(bundle.setId) }
            row?.variant == LiftVariant.LOW_BAR.name && row.variantUserSelected
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithText("Low Bar Squat").fetchSemanticsNodes().isNotEmpty()
        }

        // A later repair (re-segmentation + form checks) keeps the lifter's pick
        val pass = OfflinePosePass(context = context, database = database, settingsRepository = settingsRepository)
        assertTrue(runBlocking { pass.repairSetSegmentationFromLandmarks(bundle.setId, allowAiReanalysis = false) })
        assertEquals(LiftVariant.LOW_BAR.name, runBlocking { database.dao().getSetById(bundle.setId)?.variant })

        // Without the lifter's pick, a repair never keeps an auto-detected Low Bar
        runBlocking { database.dao().updateSetVariant(bundle.setId, LiftVariant.LOW_BAR.name, userSelected = false) }
        assertTrue(runBlocking { pass.repairSetSegmentationFromLandmarks(bundle.setId, allowAiReanalysis = false) })
        assertEquals(LiftVariant.HIGH_BAR.name, runBlocking { database.dao().getSetById(bundle.setId)?.variant })
    }

    @Test
    fun `history cleanup relabels unpicked Low Bar squats as High Bar but keeps the lifter's own Low Bar picks`() {
        val bundle = runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR, repCount = 2)
            )
        }
        val sessionId = runBlocking { database.dao().getSetById(bundle.setId)!!.sessionId }
        fun row(variant: LiftVariant, picked: Boolean) = SetEntity(
            sessionId = sessionId,
            lift = LiftType.BACK_SQUAT.name,
            variant = variant.name,
            load = null,
            units = "lb",
            targetReps = null,
            cueMode = "MODE_A",
            cameraFacing = "REAR",
            nearSide = "LEFT",
            framingStatus = "GREEN",
            scalePxPerCm = 4.0,
            videoUri = null,
            videoDurationMs = 20_000L,
            trimmedStartMs = 0L,
            trimmedEndMs = 20_000L,
            recordingFps = 30,
            poseFpsStatsJson = "{}",
            status = "rules_only",
            createdAt = 1_720_000_000_000L,
            variantUserSelected = picked
        )
        val unpickedId = runBlocking { database.dao().insertSet(row(LiftVariant.LOW_BAR, picked = false)) }
        val pickedId = runBlocking { database.dao().insertSet(row(LiftVariant.LOW_BAR, picked = true)) }
        runBlocking { controller.reconcileAndRepairRealWorkoutHistory() }
        assertEquals(LiftVariant.HIGH_BAR.name, runBlocking { database.dao().getSetById(unpickedId)?.variant })
        assertEquals(LiftVariant.LOW_BAR.name, runBlocking { database.dao().getSetById(pickedId)?.variant })
    }

    @Test
    fun `Room MIGRATION_3_4 adds variant_user_selected defaulting to not-picked and keeps existing rows`() {
        val dbFile = File(tempDir, "migration_v3_to_v4.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lift` TEXT NOT NULL, " +
                            "`variant` TEXT NOT NULL, `user_rpe` REAL, `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `sets` VALUES (2, 'BACK_SQUAT', 'HIGH_BAR', 8.0, 1794642870714)")
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_3_4.migrate(db)
        db.query("SELECT variant, user_rpe, variant_user_selected FROM sets WHERE id = 2").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("HIGH_BAR", c.getString(0))
            assertEquals(8.0, c.getDouble(1), 1e-9)
            assertEquals(0, c.getInt(2))
        }
        helper.close()
    }

    @Test
    fun `buildEffortSheetState calibrates personal RPE only from history matching the set analysis source`() {
        val thresholds = ThresholdConfig.DEFAULTS
        val pairs = listOf(10.0 to 0.25, 9.0 to 0.33, 8.5 to 0.37, 8.0 to 0.41, 7.0 to 0.49, 6.0 to 0.57)
        fun ratedSet(id: Long, rpe: Double?, lastVel: Double, source: SetAnalysisSource) = TrendSetInput(
            setId = id,
            sessionId = 1L,
            createdAtMs = 1_800_000_000_000L + id * 86_400_000L,
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            load = 225.0,
            units = LoadUnits.LB,
            reps = listOf(
                TrendRepInput(1, true, true, lastVel + 0.08, lastVel + 0.2, 50.0, 2.0),
                TrendRepInput(2, true, false, lastVel, lastVel + 0.12, 50.0, 2.0)
            ),
            userRpe = rpe,
            analysisSource = source
        )
        val poseHistory = pairs.mapIndexed { i, (rpe, v) -> ratedSet(i + 1L, rpe, v, SetAnalysisSource.MEASURED) }
        val plateTarget = LongitudinalTrendsCalculator.summarizeSet(
            ratedSet(99L, null, 0.56, SetAnalysisSource.PLATE_TRACKED),
            thresholds
        )

        val mismatched = buildEffortSheetState("High Bar Squat", plateTarget, poseHistory, LoadUnits.LB, thresholds)
        assertFalse(mismatched.personalModel.isReady)
        assertEquals(0, mismatched.personalModel.usableSetCount)
        assertNull(mismatched.predictedRpe)

        val plateHistory = pairs.mapIndexed { i, (rpe, v) -> ratedSet(20L + i, rpe, v + 0.15, SetAnalysisSource.PLATE_TRACKED) }
        val matched = buildEffortSheetState("High Bar Squat", plateTarget, poseHistory + plateHistory, LoadUnits.LB, thresholds)
        assertTrue(matched.personalModel.isReady)
        assertEquals(6, matched.personalModel.usableSetCount)
        assertNotNull(matched.predictedRpe)
        assertTrue(8.0 in matched.predictedRpe!!)
    }
}
