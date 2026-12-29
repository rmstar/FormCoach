package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.buildVideoIssueTargets
import com.example.formcoach.ui.faultMomentMs
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Video tab Issues: measured faults are stored with their exact moment, listed as plain-English issue chips, and
 * selecting one shows a frame-synced annotation + the rule's numbers + the catalog cue; labeled scrub markers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class VideoIssuesRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "video_issues_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "video_issue_settings.preferences_pb") }
        )
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore()),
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
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `hips-shot-up issue jumps to its rep, shows the synced drawing, the rule's numbers and the cue`() {
        val bundle = runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(
                    liftType = LiftType.DEADLIFT,
                    repCount = 2,
                    injectedFaults = listOf(FaultInjection("DL-7", 1.9, setOf(2)))
                )
            )
        }
        // Faults are stored with the exact moment the rule measured them
        val faults = runBlocking { database.dao().getFaultsForSet(bundle.setId) }
        val dl7 = faults.firstOrNull { it.faultId == "DL-7" }
        assertNotNull(dl7)
        assertNotNull(dl7!!.momentMs)
        assertTrue(dl7.metricUnit == "ratio" || dl7.metricUnit == "deg")
        assertEquals(dl7.momentMs, faultMomentMs(dl7))

        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = controller.thresholdsState.value,
                initialTab = 2,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("row_video_issues").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Form Guide").assertDoesNotExist()
        val dl7ChipIdx = controller.reviewDetailState.value.let { st ->
            buildVideoIssueTargets(st.faults, st.reps, emptyList()).indexOfFirst { it.faultId == "DL-7" } + 1
        }
        assertTrue(dl7ChipIdx >= 1)
        // M_UX4 (ADR 23): Video playback is clean by default — skeleton and issue overlays stay off until opted in
        composeRule.onNodeWithTag("skeleton_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertDoesNotExist()
        composeRule.onNodeWithTag("card_video_form_checks").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_video_issue_$dl7ChipIdx").performScrollTo().assertTextContains("Rep 2", substring = true).performClick()
        composeRule.onNodeWithTag("chip_video_issue_$dl7ChipIdx").assertIsSelected()
        composeRule.onNodeWithTag("video_issue_caption").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_issue_metrics").assertTextContains("Hips +", substring = true)
        // Correction cues live on the Coach tab; Video tab Form Checks is a concise evidence index
        composeRule.onNodeWithText("Correction cue:").assertDoesNotExist()
        composeRule.onNodeWithText("Next-set cue", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertDoesNotExist()
        // Labeled marker at the fault's exact moment on the scrub bar
        composeRule.onNodeWithTag("playback_fault_markers_bar").performScrollTo().assertIsDisplayed()

        // Collapsible Angles readout toggle & opt-in Overlays card keep the Video tab uncluttered by default
        composeRule.onNodeWithTag("playback_angle_readouts").assertDoesNotExist()
        composeRule.onNodeWithTag("chip_toggle_angles").performScrollTo().performClick()
        composeRule.onNodeWithTag("playback_angle_readouts").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("chip_toggle_issue_overlays").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_toggle_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("chip_toggle_issue_overlays").performScrollTo().performClick()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertExists()
        composeRule.onNodeWithText("Red = what you did • green dashed = where you started", substring = true).assertExists()

        composeRule.onNodeWithTag("video_overlay_explainers").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_toggle_overlay_legend").performScrollTo().performClick()
        composeRule.onNodeWithTag("video_overlay_explainers").performScrollTo().assertIsDisplayed()

        // Tapping the selected issue again clears the issue view
        composeRule.onNodeWithTag("chip_video_issue_$dl7ChipIdx").performScrollTo().performClick()
        composeRule.onNodeWithTag("video_issue_caption").assertDoesNotExist()
        composeRule.onNodeWithTag("rep_annotation_canvas").assertDoesNotExist()
    }

    @Test
    fun `issue targets group reps per fault, skip info flags, and fall back to the fault window for older rows`() {
        val pts = """{"repStartMs":1000,"concentricStartMs":1200,"midPointMs":1600,"lockoutMs":2000,"eccentricStartMs":2300,"repEndMs":3000}"""
        val reps = listOf(
            RepEntity(id = 1, setId = 9, repIndex = 1, counted = true, phaseTimestampsJson = pts, durationsJson = "{}", romCm = 50.0,
                barPathJson = "[]", maxBarDeviationCm = 1.0, peakVelocityMpS = 0.6, meanVelocityMpS = 0.4, anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = null, faultsSummaryJson = "[]", notEvaluatedJson = "[]", isReference = false),
            RepEntity(id = 2, setId = 9, repIndex = 2, counted = true, phaseTimestampsJson = pts, durationsJson = "{}", romCm = 50.0,
                barPathJson = "[]", maxBarDeviationCm = 1.0, peakVelocityMpS = 0.6, meanVelocityMpS = 0.4, anglesAtKeyInstantsJson = "{}",
                hipShoulderRiseRatio = null, faultsSummaryJson = "[]", notEvaluatedJson = "[]", isReference = false)
        )
        fun fault(repId: Long, id: String, sev: Int, phase: String, moment: Long?) = FaultEntity(
            repId = repId, faultId = id, severity = sev, confidence = 0.9, phase = phase,
            frameRangeJson = """{"startFrame":1,"endFrame":9,"startMs":1200,"endMs":1800}""",
            measuredValue = 1.9, thresholdUsed = 1.5, cueSpoken = false, cueText = null, momentMs = moment
        )
        val targets = buildVideoIssueTargets(
            faults = listOf(
                fault(1, "DL-7", 3, "CONCENTRIC", 1400L),
                fault(2, "dl-7", 3, "CONCENTRIC", null),
                fault(2, "DL-1", 2, "SETUP", null),
                fault(1, "DL-13", 0, "CONCENTRIC", null)
            ),
            reps = reps,
            aiIssues = emptyList()
        )
        assertEquals(listOf("DL-7", "DL-1"), targets.map { it.faultId })
        assertEquals(listOf(1, 2), targets.first().reps.map { it.repIndex })
        assertEquals(1400L, targets.first().momentFor(1)!!.momentMs)
        assertEquals(1500L, targets.first().momentFor(2)!!.momentMs) // middle of the 1200–1800 window
        assertEquals(1800L, targets[1].reps.first().momentMs) // setup faults: end of the setup window
        assertEquals("Reps 1, 2", targets.first().chip().repsLabel)

        // AI-only issues: listed after measured ones and placed where the matching rule would measure (SQ-2: mid-drive)
        val ai = com.example.formcoach.core.gemini.CoachReportIssueDto(
            id = "SQ-2", title = "Hips rise faster than chest", severity = 2,
            source = com.example.formcoach.core.gemini.IssueSource.VISUAL, confidence = 0.8, reps = listOf(2),
            timestamps = emptyList(), whatISee = "", whyItMatters = "", correctionCue = "Chest up out of the hole.", drill = ""
        )
        val withAi = buildVideoIssueTargets(emptyList(), reps, listOf(ai))
        assertEquals(1, withAi.size)
        assertTrue(withAi.first().fromAiReview)
        assertEquals(1600L, withAi.first().reps.first().momentMs) // 1200 + (2000 - 1200) / 2

        // M_CUE4: DL-1 < 0 uses behind mid-foot title, mixed OP-3 (cm + deg) stays neutral, AI-only DL-1 keeps its title
        val dl1BackTargets = buildVideoIssueTargets(
            faults = listOf(fault(1, "DL-1", 2, "SETUP", null).copy(measuredValue = -5.03)),
            reps = reps,
            aiIssues = emptyList()
        )
        assertEquals("Bar started too far back (behind mid-foot)", dl1BackTargets.single().title)

        val mixedOp3Targets = buildVideoIssueTargets(
            faults = listOf(
                fault(1, "OP-3", 2, "LOCKOUT", null).copy(measuredValue = 8.0),
                fault(2, "OP-3", 2, "LOCKOUT", null).copy(measuredValue = 150.0)
            ),
            reps = reps,
            aiIssues = emptyList()
        )
        assertEquals("Overhead lockout was incomplete or forward", mixedOp3Targets.single().title)

        val aiDl1 = ai.copy(
            id = "DL-1",
            title = "Bar started too far back",
            correctionCue = "Roll the bar slightly forward over your shoelaces."
        )
        val aiDl1Targets = buildVideoIssueTargets(emptyList(), reps, listOf(aiDl1))
        assertEquals("Bar started too far back", aiDl1Targets.single().title)
    }

    @Test
    fun `Room MIGRATION_4_5 adds nullable fault moment and unit columns without touching existing faults`() {
        val dbFile = File(tempDir, "migration_v4_to_v5.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `faults` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `rep_id` INTEGER NOT NULL, " +
                            "`fault_id` TEXT NOT NULL, `severity` INTEGER NOT NULL, `measured_value` REAL NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `faults` VALUES (5, 41, 'DL-7', 3, 1.9)")
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_4_5.migrate(db)
        db.query("SELECT fault_id, measured_value, moment_ms, metric_unit FROM faults WHERE id = 5").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("DL-7", c.getString(0))
            assertEquals(1.9, c.getDouble(1), 1e-9)
            assertTrue(c.isNull(2))
            assertTrue(c.isNull(3))
        }
        helper.close()
    }
}
