package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import com.example.formcoach.ui.SetAnalysisNotices
import com.example.formcoach.ui.SetReviewDetailState
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
 * PLT-19 (M_PLT7) over the real Room database, the controller that loads a set's review and the review screen:
 * a plate-measured set whose bar travel is far from the lifter's other plate-measured sets of the same lift and
 * variation gets a warning under the speed tiles, with a button that opens Pick Barbell Plate Manually. The warning
 * changes no stored number and hides none.
 *
 * The deadlift numbers are the owner's own, as the Pixel 9 stored them on 2026-12-12: eleven conventional deadlift
 * sets, and the Nov 29 9:28 PM set both as it was measured from the lifter's upper body and as it reads since it
 * was measured again from the plate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class PlateTravelNoticeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var tempDir: File
    private var recordedAtMs = 1_795_000_000_000L

    /** Bar travel (cm) of every rep of the owner's eleven other plate-measured conventional deadlift sets. */
    private val ownersConventionalDeadlifts = listOf(
        listOf(56.7, 56.7, 56.8, 57.2, 56.5, 56.0),
        listOf(54.4, 54.5, 54.0, 54.3, 54.7, 54.0),
        listOf(53.6, 54.8, 53.0, 54.0, 53.4, 54.1),
        listOf(56.6, 56.5, 56.6, 55.3, 55.2, 55.0),
        listOf(58.4, 57.1, 56.3, 56.9, 57.9, 57.5),
        listOf(50.3, 50.3, 49.0),
        listOf(48.5, 47.8, 48.3),
        listOf(46.5, 46.8, 44.5),
        listOf(54.4, 57.7, 54.5),
        listOf(53.8, 55.6, 55.8),
        listOf(53.4, 52.0, 52.4)
    )

    /** The typical travel (median over the reps) of each of those sets; 54.35 cm is the one in the middle. */
    private val typicalOfOwnersDeadlifts = listOf(56.7, 54.35, 53.8, 55.9, 57.3, 50.3, 48.3, 46.5, 54.5, 55.6, 52.4)

    /** The Nov 29 9:28 PM deadlift as it was stored while its "plate" was the lifter's upper body. */
    private val wrongTravels = listOf(23.73, 20.56, 20.83, 21.27, 22.35)
    private val wrongSpeeds = listOf(0.03, 0.22, 0.22, 0.21, 0.20)

    /** The same set since it was measured again from the plate. */
    private val rightTravels = listOf(61.7, 56.4, 53.4, 52.0, 53.8)

    private val deadliftWarning =
        "Bar travel reads 21 cm here. Your other Conventional Deadlift sets read about 54 cm. " +
            "The plate may have been picked wrongly."

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "plate_travel_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "plate_travel_settings.preferences_pb") }
        )
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore())
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = FakeGeminiClient(),
            cueAudioPlayer = FakeCueAudioPlayer(),
            preferLiveCameraByDefault = false,
            clock = FakeClock(recordedAtMs),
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

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (!condition() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue(what, condition())
    }

    private fun awaitSettingsLoaded() {
        val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
        dsScope.launch {
            settingsRepository.getAppSettings()
            loaded.set(true)
        }
        await("settings finished loading") { loaded.get() }
    }

    /** Changes a threshold the way the Settings screen does, and waits until the controller has it. */
    private fun setThreshold(key: String, value: Double) {
        dsScope.launch { settingsRepository.updateThreshold(key, value) }
        await("Settings hold $key = $value") { controller.thresholdsState.value.toMap()[key] == value }
    }

    private fun rep(setId: Long, index: Int, travelCm: Double, counted: Boolean = true, meanSpeedMpS: Double = 0.55): RepEntity {
        val startMs = 2_000L + (index - 1) * 5_000L
        return RepEntity(
            setId = setId,
            repIndex = index,
            counted = counted,
            phaseTimestampsJson = """{"repStartMs":$startMs,"concentricStartMs":$startMs,"midPointMs":${startMs + 600},"lockoutMs":${startMs + 1200},"eccentricStartMs":${startMs + 1500},"repEndMs":${startMs + 2700}}""",
            durationsJson = """{"eccentricSec":1.2,"concentricSec":1.2,"bottomDwellSec":0.0,"pauseAfterSec":2.3}""",
            romCm = travelCm,
            barPathJson = """[{"timeClipSec":${startMs / 1000.0},"xCm":0.0,"yCm":0.0},{"timeClipSec":${(startMs + 1200) / 1000.0},"xCm":1.5,"yCm":$travelCm},{"timeClipSec":${(startMs + 2700) / 1000.0},"xCm":0.0,"yCm":0.0}]""",
            maxBarDeviationCm = 1.5,
            peakVelocityMpS = meanSpeedMpS * 1.4,
            meanVelocityMpS = meanSpeedMpS,
            anglesAtKeyInstantsJson = "{}",
            hipShoulderRiseRatio = null,
            faultsSummaryJson = "[]",
            notEvaluatedJson = "[]",
            isReference = index == 1
        )
    }

    private fun setRow(
        sessionId: Long,
        lift: LiftType,
        variant: LiftVariant,
        source: SetAnalysisSource,
        videoUri: String?
    ) = SetEntity(
        sessionId = sessionId,
        lift = lift.name,
        variant = variant.name,
        load = 225.0,
        units = "lb",
        targetReps = null,
        cueMode = "MODE_A",
        cameraFacing = "REAR",
        nearSide = "LEFT",
        framingStatus = "GREEN",
        scalePxPerCm = 3.5,
        videoUri = videoUri,
        videoDurationMs = 42_000L,
        trimmedStartMs = 0L,
        trimmedEndMs = 42_000L,
        recordingFps = 30,
        poseFpsStatsJson = "{}",
        status = "rules_only",
        createdAt = recordedAtMs,
        analysisSource = source.name
    )

    /**
     * Saves a set the way the app has it once its reps are measured: a set row, a rules-only report and one row per
     * rep. [travelsCm] is the bar travel of its counted reps, [uncountedTravelsCm] that of reps that were not counted.
     */
    private fun saveSet(
        travelsCm: List<Double>,
        lift: LiftType = LiftType.DEADLIFT,
        variant: LiftVariant = LiftVariant.CONVENTIONAL,
        source: SetAnalysisSource = SetAnalysisSource.PLATE_TRACKED,
        uncountedTravelsCm: List<Double> = emptyList(),
        meanSpeedsMpS: List<Double> = emptyList(),
        videoUri: String? = "/tmp/plate_travel_set.mp4"
    ): Long = runBlocking {
        val dao = database.dao()
        recordedAtMs += 7 * 60_000L
        val sessionId = dao.insertSession(SessionEntity(lifterId = 1L, startedAt = recordedAtMs, endedAt = recordedAtMs))
        val setId = dao.insertSet(setRow(sessionId, lift, variant, source, videoUri))
        dao.insertCoachReport(
            CoachReportEntity(
                setId = setId,
                model = "rules-only",
                mode = "rules_only",
                requestTokenEstimate = 0,
                latencyMs = 0L,
                rawJson = "{}",
                summary = "Counted ${travelsCm.size} reps.",
                issuesJson = "[]",
                positivesJson = "[]",
                nextSetFocus = "",
                safetyFlag = false,
                disagreementNotes = null,
                cameraFeedback = null,
                createdAt = recordedAtMs
            )
        )
        val reps = travelsCm.map { it to true } + uncountedTravelsCm.map { it to false }
        reps.forEachIndexed { i, (travel, counted) ->
            dao.insertRep(rep(setId, i + 1, travel, counted, meanSpeedsMpS.getOrElse(i) { 0.55 }))
        }
        setId
    }

    private fun load(setId: Long): SetReviewDetailState {
        runBlocking { controller.loadSetReview(setId) }
        return controller.reviewDetailState.value
    }

    private fun notice(state: SetReviewDetailState = controller.reviewDetailState.value) =
        SetAnalysisNotices.plateTravelNotice(state, controller.thresholdsState.value)

    private fun assertTravels(expected: List<Double>, actual: List<Double>) {
        assertEquals("number of other sets in $actual", expected.size, actual.size)
        expected.sorted().zip(actual.sorted()).forEach { (e, a) ->
            assertTrue("other sets' travel: expected ${expected.sorted()}, got ${actual.sorted()}", abs(e - a) < 1e-9)
        }
    }

    private fun showReviewOfLoadedSet(picks: MutableList<Pair<Long, PlateAnchorBox>>) {
        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            val thresholds by controller.thresholdsState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = thresholds,
                onMeasurePlateManually = { setId, box -> picks += setId to box },
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
    }

    private fun shown(tag: String): Boolean =
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `PLT-19 a plate-measured set whose bar travel is far from the lifter's other sets of the lift and variation gets the warning`() {
        ownersConventionalDeadlifts.forEachIndexed { i, travels ->
            // Two reps that were not counted sit in one of the sets: they are no part of its travel.
            saveSet(travels, uncountedTravelsCm = if (i == 5) listOf(12.0, 11.0) else emptyList())
        }
        // Sets that are not "the lifter's other plate-measured sets of this lift and variation":
        saveSet(listOf(36.7, 36.7, 36.9), variant = LiftVariant.STRAIGHT_LEG)
        saveSet(listOf(62.5, 63.1, 61.8), lift = LiftType.BACK_SQUAT, variant = LiftVariant.HIGH_BAR)
        saveSet(listOf(31.0, 30.5, 29.8), source = SetAnalysisSource.MEASURED)
        saveSet(emptyList(), source = SetAnalysisSource.AI_ESTIMATE)
        // The set itself also holds reps that were not counted; with them its travel would read 53 cm.
        val wrong = saveSet(
            wrongTravels,
            uncountedTravelsCm = listOf(54.0, 55.0, 53.0, 54.5, 56.0, 55.5),
            meanSpeedsMpS = wrongSpeeds
        )
        val dao = database.dao()
        val setBefore = runBlocking { dao.getSetById(wrong) }
        val repsBefore = runBlocking { dao.getRepsForSet(wrong) }

        val state = load(wrong)

        assertTravels(typicalOfOwnersDeadlifts, state.otherPlateSetsTravelCm)
        val notice = notice(state)
        assertNotNull(notice)
        assertEquals(deadliftWarning, notice!!.sentence)
        assertEquals(21.27, notice.verdict.setTravelCm, 1e-9)
        assertEquals(54.35, notice.verdict.usualTravelCm, 1e-9)
        assertEquals(11, notice.verdict.otherSets)
        assertEquals(-0.609, notice.verdict.deviationFraction, 0.001)
        // The warning is all that happens: the set and its reps are stored as they were.
        assertEquals(setBefore, runBlocking { dao.getSetById(wrong) })
        assertEquals(repsBefore, runBlocking { dao.getRepsForSet(wrong) })
    }

    @Test
    fun `PLT-19 the same set measured from the plate gets no warning, and neither does any of the lifter's other sets`() {
        val others = ownersConventionalDeadlifts.map { saveSet(it) }
        val right = saveSet(rightTravels)
        for (setId in others + right) {
            val state = load(setId)
            assertEquals("set $setId is compared with the other eleven", 11, state.otherPlateSetsTravelCm.size)
            assertNull("set $setId", notice(state))
        }
        // The set furthest from the others (46.5 cm against 54.35 cm, 14% short) is well inside the limit.
        val furthest = load(others[7])
        val verdict = com.example.formcoach.core.pose.PlateTravelCheck.check(
            furthest.reps.map { it.romCm },
            furthest.otherPlateSetsTravelCm,
            controller.thresholdsState.value
        )
        assertEquals(-0.144, verdict!!.deviationFraction, 0.001)
    }

    @Test
    fun `PLT-19 says nothing until there are three other sets, and nothing about a set measured from the body`() {
        // Made-up numbers: a lifter's first sumo deadlifts, one of them measured 60% short.
        saveSet(listOf(48.0, 48.4, 47.9), variant = LiftVariant.SUMO)
        saveSet(listOf(47.5, 48.1, 48.8), variant = LiftVariant.SUMO)
        val short = saveSet(listOf(19.0, 19.4, 18.7), variant = LiftVariant.SUMO)
        // Eleven conventional deadlift sets are no history for a sumo deadlift.
        ownersConventionalDeadlifts.forEach { saveSet(it) }

        val withTwoOthers = load(short)
        assertTravels(listOf(48.0, 48.1), withTwoOthers.otherPlateSetsTravelCm)
        assertNull("two other sets are too few to judge by", notice(withTwoOthers))

        saveSet(listOf(48.9, 47.7, 48.2), variant = LiftVariant.SUMO)
        val withThreeOthers = load(short)
        assertTravels(listOf(48.0, 48.1, 48.2), withThreeOthers.otherPlateSetsTravelCm)
        assertEquals(
            "Bar travel reads 19 cm here. Your other Sumo Deadlift sets read about 48 cm. The plate may have been picked wrongly.",
            notice(withThreeOthers)!!.sentence
        )

        // A set measured from the body is neither judged nor part of what the others are judged by.
        val bodyMeasured = saveSet(listOf(19.0, 19.4, 18.7), variant = LiftVariant.SUMO, source = SetAnalysisSource.MEASURED)
        val bodyState = load(bodyMeasured)
        assertTrue(bodyState.otherPlateSetsTravelCm.isEmpty())
        assertNull(notice(bodyState))
        assertNull(
            "handed the other sets' travel, the warning is still for plate-measured sets only",
            notice(bodyState.copy(otherPlateSetsTravelCm = listOf(48.0, 48.1, 48.2)))
        )
        assertTravels(listOf(48.0, 48.1, 48.2), load(short).otherPlateSetsTravelCm)
    }

    @Test
    fun `PLT-19 the limit and the number of other sets needed are the ones in Settings`() {
        ownersConventionalDeadlifts.forEach { saveSet(it) }
        val wrong = saveSet(wrongTravels)
        awaitSettingsLoaded()
        load(wrong)
        assertNotNull("25% and three sets, as shipped", notice())

        // The set reads 60.9% short of the lifter's usual travel.
        setThreshold("pltTravelCheckMaxDeviationPct", 61.0)
        assertNull(notice())
        setThreshold("pltTravelCheckMaxDeviationPct", 60.5)
        assertNotNull(notice())

        // There are eleven other sets.
        setThreshold("pltTravelCheckMaxDeviationPct", 25.0)
        setThreshold("pltTravelCheckMinOtherSets", 12.0)
        assertNull(notice())
        setThreshold("pltTravelCheckMinOtherSets", 11.0)
        assertNotNull(notice())
    }

    @Test
    fun `PLT-19 a set whose variation is changed is compared with the sets of the new variation only`() {
        ownersConventionalDeadlifts.forEach { saveSet(it) }
        // Made-up numbers: three sumo deadlift sets, and a sumo set that was stored as a conventional deadlift.
        saveSet(listOf(48.0, 48.4, 47.9), variant = LiftVariant.SUMO)
        saveSet(listOf(47.5, 48.1, 48.8), variant = LiftVariant.SUMO)
        saveSet(listOf(48.9, 47.7, 48.2), variant = LiftVariant.SUMO)
        val set = saveSet(listOf(35.0, 35.4, 34.8))
        load(set)
        assertEquals(
            "Bar travel reads 35 cm here. Your other Conventional Deadlift sets read about 54 cm. The plate may have been picked wrongly.",
            notice()!!.sentence
        )

        controller.updateCurrentSetVariant(LiftVariant.SUMO)

        // Until the set has been loaded again it has nothing to be compared with: no sentence may put the
        // conventional deadlifts' 54 cm next to the new name.
        val rightAfter = notice()?.sentence
        assertTrue("right after the change: $rightAfter", rightAfter == null || rightAfter.contains("about 48 cm"))
        await("the set has been loaded again as a sumo deadlift") {
            val state = controller.reviewDetailState.value
            state.setEntity?.variant == LiftVariant.SUMO.name && state.otherPlateSetsTravelCm.size == 3
        }
        assertEquals(
            "Bar travel reads 35 cm here. Your other Sumo Deadlift sets read about 48 cm. The plate may have been picked wrongly.",
            notice()!!.sentence
        )
    }

    @Test
    fun `PLT-19 a set opened from History gets the warning once its review has loaded`() {
        ownersConventionalDeadlifts.forEach { saveSet(it) }
        val wrong = saveSet(wrongTravels)
        controller.openSetReviewFast(wrong)
        await("the review of the set has loaded") {
            val state = controller.reviewDetailState.value
            state.setEntity?.id == wrong && state.otherPlateSetsTravelCm.size == 11
        }
        assertEquals(deadliftWarning, notice()!!.sentence)
    }

    @Test
    fun `PLT-19 the review screen shows the warning under the speed tiles, keeps the numbers, and its button opens Pick Barbell Plate Manually`() {
        ownersConventionalDeadlifts.forEach { saveSet(it) }
        val wrong = saveSet(wrongTravels, meanSpeedsMpS = wrongSpeeds, videoUri = "/tmp/nov29_928pm_deadlift.mp4")
        val right = saveSet(rightTravels, videoUri = "/tmp/nov29_928pm_deadlift_again.mp4")
        val dao = database.dao()
        val repsBefore = runBlocking { dao.getRepsForSet(wrong) }
        awaitSettingsLoaded()
        load(wrong)
        val picks = mutableListOf<Pair<Long, PlateAnchorBox>>()
        showReviewOfLoadedSet(picks)

        composeRule.onNodeWithTag("review_plate_travel_notice", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals(deadliftWarning)
        // It sits under the speed tiles and above the tabs.
        val tiles = composeRule.onNodeWithTag("tile_review_avg_speed").fetchSemanticsNode().boundsInRoot
        val card = composeRule.onNodeWithTag("card_plate_travel_notice", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val tabs = composeRule.onNodeWithTag("tab_debrief").fetchSemanticsNode().boundsInRoot
        assertTrue("the warning (top ${card.top}) is under the speed tiles (bottom ${tiles.bottom})", card.top >= tiles.bottom)
        assertTrue("the warning (bottom ${card.bottom}) is above the tabs (top ${tabs.top})", card.bottom <= tabs.top)
        // Nothing is hidden or changed: the tiles show the set's reps and speed as they are stored.
        composeRule.onNodeWithTag("tile_review_reps").assertIsDisplayed().assertTextContains("5", substring = true)
        composeRule.onNodeWithTag("tile_review_avg_speed").assertIsDisplayed().assertTextContains("0.18 m/s", substring = true)
        assertEquals(repsBefore, runBlocking { dao.getRepsForSet(wrong) })

        // The button leads to the plate picker, and the pick is handed on for this set.
        assertFalse(shown("dialog_manual_plate_picker"))
        composeRule.onNodeWithTag("btn_plate_travel_pick_manually").assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.onNodeWithTag("dialog_manual_plate_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_confirm_manual_plate").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(wrong), picks.map { it.first })
        assertFalse(shown("dialog_manual_plate_picker"))

        // The set measured from the right plate: tiles, and no warning.
        load(right)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tile_review_avg_speed").assertIsDisplayed()
        assertFalse(shown("card_plate_travel_notice"))
        assertFalse(shown("btn_plate_travel_pick_manually"))
    }

    @Test
    fun `PLT-19 the button is off while a measurement runs, and left out when the set has no video or plate tracking is off`() {
        val set = setRow(1L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, SetAnalysisSource.PLATE_TRACKED, "/tmp/nov29_928pm_deadlift.mp4")
            .copy(id = 93L)
        val reps = wrongTravels.mapIndexed { i, travel -> rep(93L, i + 1, travel).copy(id = i + 1L) }
        val warned = SetReviewDetailState(setEntity = set, reps = reps, otherPlateSetsTravelCm = typicalOfOwnersDeadlifts)
        var state by mutableStateOf(warned)
        var thresholds by mutableStateOf(ThresholdConfig.DEFAULTS)
        composeRule.setContent {
            PostSetReviewScreen(
                reviewState = state,
                appSettings = ModelAndAppSettings(),
                thresholds = thresholds,
                onFeedback = { _, _ -> },
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.onNodeWithTag("review_plate_travel_notice", useUnmergedTree = true).assertTextEquals(deadliftWarning)
        composeRule.onNodeWithTag("btn_plate_travel_pick_manually").assertIsEnabled()

        state = warned.copy(isMeasuringPlate = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_plate_travel_pick_manually").assertIsNotEnabled()

        // No video to pick the plate in: the warning stays, the button goes.
        state = warned.copy(setEntity = set.copy(videoUri = null))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_plate_travel_notice", useUnmergedTree = true).assertTextEquals(deadliftWarning)
        assertFalse(shown("btn_plate_travel_pick_manually"))

        // Plate tracking switched off in Settings: the same.
        state = warned
        thresholds = ThresholdConfig.DEFAULTS.withOverride("pltEnabled", 0.0)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_plate_travel_notice", useUnmergedTree = true).assertTextEquals(deadliftWarning)
        assertFalse(shown("btn_plate_travel_pick_manually"))

        // Without other sets to compare with there is no warning at all.
        thresholds = ThresholdConfig.DEFAULTS
        state = warned.copy(otherPlateSetsTravelCm = emptyList())
        composeRule.waitForIdle()
        assertFalse(shown("card_plate_travel_notice"))
        composeRule.onNodeWithTag("tile_review_reps").assertIsDisplayed()
    }
}
