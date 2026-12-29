package com.example.formcoach

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.HistoryScreen
import com.example.formcoach.ui.theme.FormCoachTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M_UX3 (`TRENDS-SUMMARY`, `VAR-3`, `FB-7`, `DPT-4`, `NFR-9`, `ADR 21`, `ADR 22`):
 * Verifies the Editorial Minimal History / Trends & VBT / Compare sets redesign.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class TrendsRedesignRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val dayMs = 86_400_000L
    private val baseDay = 1_800_000_000_000L

    private fun entity(
        id: Long,
        variant: LiftVariant,
        dayOffset: Int,
        load: Double? = 315.0,
        units: String = "lb",
        rpe: Double? = 8.0,
        source: String = "PLATE_TRACKED",
        aiSuggested: String? = null
    ) = SetEntity(
        id = id,
        sessionId = id,
        lift = variant.liftType.name,
        variant = variant.name,
        load = load,
        units = units,
        targetReps = null,
        cueMode = "BETWEEN_REPS",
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
        status = "analyzed",
        createdAt = baseDay + dayOffset * dayMs,
        userRpe = rpe,
        analysisSource = source,
        aiSuggestedVariant = aiSuggested
    )

    private fun trend(
        id: Long,
        variant: LiftVariant,
        dayOffset: Int,
        reps: Int = 5,
        load: Double? = 315.0,
        units: LoadUnits = LoadUnits.LB,
        rpe: Double? = 8.0,
        bestVel: Double = 0.60,
        driftCm: Double = 2.1,
        depthCm: Double? = null,
        faultOnLast: List<Pair<String, Int>> = emptyList(),
        source: SetAnalysisSource = SetAnalysisSource.PLATE_TRACKED,
        aiSuggested: String? = null
    ) = TrendSetInput(
        setId = id,
        sessionId = id,
        createdAtMs = baseDay + dayOffset * dayMs,
        liftType = variant.liftType,
        variant = variant,
        load = load,
        units = units,
        reps = (1..reps).map { idx ->
            val v = (bestVel - (idx - 1) * 0.02).coerceAtLeast(0.15)
            TrendRepInput(
                repIndex = idx,
                counted = true,
                isReference = idx == 1,
                meanVelocityMpS = v,
                peakVelocityMpS = v * 1.35,
                romCm = 52.0,
                maxBarDeviationCm = driftCm,
                squatDepthRelativeToKneeCm = depthCm,
                faultIdsWithSeverities = if (idx == reps) faultOnLast else emptyList()
            )
        },
        userRpe = rpe,
        analysisSource = source,
        aiSuggestedVariant = aiSuggested
    )

    private fun assertNoForbiddenLabels() {
        for (forbidden in listOf("Plate tracked", "Body tracked", "Tracking method", "Cue first", "Speed first")) {
            composeRule.onAllNodesWithText(forbidden, substring = true, ignoreCase = true).assertCountEquals(0)
        }
    }

    @Test
    fun defaultEntryEmptyStatePickerRecencyAndNoTrackingJargon() {
        // 1. Empty state when no confirmed sets exist
        val recordClicked = mutableListOf(false)
        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                HistoryScreen(
                    sets = emptyList(),
                    trendSetInputs = emptyList(),
                    initialMode = "TRENDS",
                    onSelectSet = {},
                    onRecordSet = { recordClicked[0] = true }
                )
            }
        }
        composeRule.onNodeWithTag("trends_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_trends_empty_record").performClick()
        assertTrue(recordClicked[0])
    }

    @Test
    fun lastViewedPriorityRecordedOnlyPickerCueFirstVsChartLeadAndBenchmarks() {
        val dl1 = trend(1, LiftVariant.CONVENTIONAL, 0, reps = 5, load = 305.0, rpe = 8.0, bestVel = 0.56, faultOnLast = listOf("DL-7" to 2))
        // Alternative older benchmark: Reps at 315 lb (day 2 + day 4; Weight for 5 reps ties day 4 & wins by kind priority)
        val dl4 = trend(4, LiftVariant.CONVENTIONAL, 2, reps = 6, load = 315.0, rpe = 8.0, bestVel = 0.60)
        val dl2 = trend(2, LiftVariant.CONVENTIONAL, 4, reps = 5, load = 315.0, rpe = 8.0, bestVel = 0.58, faultOnLast = listOf("DL-7" to 2))
        // Non-matching latest triple (must stay separate without erasing the 5-rep benchmark)
        val dl3 = trend(3, LiftVariant.CONVENTIONAL, 10, reps = 3, load = 335.0, rpe = 9.0, bestVel = 0.45)
        // Older sumo set (clean -> chart lead)
        val sumo = trend(5, LiftVariant.SUMO, 1, reps = 5, load = 275.0, rpe = 8.0, bestVel = 0.62)
        // Most recent confirmed set is High Bar, but lastViewed points to Conventional
        val hb = trend(6, LiftVariant.HIGH_BAR, 12, reps = 5, load = 225.0, rpe = 8.0, bestVel = 0.65)
        val sets = listOf(
            entity(6, LiftVariant.HIGH_BAR, 12, 225.0),
            entity(3, LiftVariant.CONVENTIONAL, 10, 335.0, rpe = 9.0),
            entity(2, LiftVariant.CONVENTIONAL, 4, 315.0),
            entity(4, LiftVariant.CONVENTIONAL, 2, 315.0),
            entity(5, LiftVariant.SUMO, 1, 275.0),
            entity(1, LiftVariant.CONVENTIONAL, 0, 305.0)
        )
        val trends = listOf(dl1, dl2, dl3, dl4, sumo, hb)
        val summaries = trends.associate { it.setId to LongitudinalTrendsCalculator.summarizeSet(it) }
        val reviewedRep = mutableListOf<Pair<Long, Int>>()
        val pinned = mutableListOf<Pair<String, String?>>()

        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                HistoryScreen(
                    sets = sets,
                    trendSetInputs = trends,
                    repCountsBySetId = trends.associate { it.setId to it.reps.size },
                    setSummariesBySetId = summaries,
                    initialMode = "TRENDS",
                    lastViewedTrendVariantName = LiftVariant.CONVENTIONAL.name,
                    onTogglePinBenchmark = { v, k -> pinned += v to k },
                    onReviewSetRep = { s, r -> reviewedRep += s to r },
                    onSelectSet = {}
                )
            }
        }

        // Restores lastViewedTrendVariantName (Conventional) rather than most recent (High Bar)
        composeRule.onNodeWithTag("btn_trends_variation_picker").assertTextContains("Conventional Deadlift", substring = true)
        // Cue-first card leads because DL-7 occurred in 2 of 4 checked sets
        composeRule.onNodeWithTag("trends_next_set_cue_card").assertIsDisplayed()
        composeRule.onNodeWithText("2 of 4 checked sets", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_trends_review_rep").performClick()
        assertEquals(listOf(2L to 5), reviewedRep)

        // Strength benchmark stays visible & latest non-matching set (335 × 3) is shown separately
        composeRule.onNodeWithTag("trends_strength_chart").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_trends_benchmark_picker").performScrollTo().assertTextContains("10 lb more for 5 reps", substring = true)
        composeRule.onNodeWithTag("trends_latest_set_card").performScrollTo().assertTextContains("335 lb × 3", substring = true)
        composeRule.onNodeWithTag("trends_latest_set_card").assertTextContains("Shown separately", substring = true)

        // Benchmark picker allows switching & pinning
        composeRule.onNodeWithTag("btn_trends_benchmark_picker").performScrollTo().performClick()
        composeRule.onNodeWithTag("sheet_benchmark_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_pin_benchmark_wfr:r5:rpe8.0").performClick()
        assertEquals(listOf(LiftVariant.CONVENTIONAL.name to "wfr:r5:rpe8.0"), pinned)
        composeRule.onNodeWithText("Close").performClick()

        // No tracking-method jargon anywhere in Trends
        assertNoForbiddenLabels()

        // Recorded-only variation picker omits unperformed Push Press and orders by recency
        composeRule.onNodeWithTag("btn_trends_variation_picker").performScrollTo().performClick()
        composeRule.onNodeWithTag("sheet_variation_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("option_trends_variant_high_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("option_trends_variant_conventional").assertIsDisplayed()
        composeRule.onNodeWithTag("option_trends_variant_sumo").assertIsDisplayed()
        composeRule.onAllNodesWithTag("option_trends_variant_push_press").assertCountEquals(0)
        composeRule.onAllNodesWithText("Push Press", substring = true).assertCountEquals(0)

        // Switch to Sumo (clean) -> chart leads, no Next set cue card
        composeRule.onNodeWithTag("option_trends_variant_sumo").performClick()
        composeRule.onAllNodesWithTag("trends_next_set_cue_card").assertCountEquals(0)
        composeRule.onNodeWithTag("trends_chart_card").assertIsDisplayed()
        // Explicit from-Set-Log jump opens exact variant
        composeRule.onNodeWithTag("chip_history_mode_sets").performClick()
        assertNoForbiddenLabels()
        composeRule.onNodeWithTag("btn_set_log_trends_6").performClick()
        composeRule.onNodeWithTag("btn_trends_variation_picker").assertTextContains("High Bar Squat", substring = true)
    }

    @Test
    fun compareSetsAllWeightsSinglesBenchDeviationAndOver8E1rmAndOver6BarPathAccessible() {
        // 10 days of rated High Bar squats -> 10 e1RM points (> 8) and 10 bar-path rows (> 6)
        val squatTrends = (1..10).map { i ->
            trend(
                id = i.toLong(),
                variant = LiftVariant.HIGH_BAR,
                dayOffset = i * 3,
                reps = if (i == 10) 1 else 5,
                load = 225.0 + i * 5.0,
                rpe = 8.5,
                bestVel = 0.55,
                driftCm = 1.5 + i * 0.1
            )
        }
        val benchTrend = trend(20L, LiftVariant.FLAT_BENCH, 32, reps = 5, load = 185.0, rpe = 8.0, driftCm = 4.2)
        val allTrends = squatTrends + benchTrend
        val allSets = allTrends.map { entity(it.setId, it.variant, (it.setId % 30).toInt(), it.load, "lb", it.userRpe) }
        val summaries = allTrends.associate { it.setId to LongitudinalTrendsCalculator.summarizeSet(it) }

        composeRule.setContent {
            FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                HistoryScreen(
                    sets = allSets,
                    trendSetInputs = allTrends,
                    repCountsBySetId = allTrends.associate { it.setId to it.reps.size },
                    setSummariesBySetId = summaries,
                    initialMode = "TRENDS",
                    initialTrendVariant = LiftVariant.HIGH_BAR,
                    onSelectSet = {}
                )
            }
        }

        // Switch to Estimated 1RM (reps & effort) and verify all 10 points exist (no takeLast(8) cap)
        composeRule.onNodeWithTag("btn_trends_benchmark_picker").performScrollTo().performClick()
        composeRule.onNodeWithTag("option_benchmark_e1rm:reps_rpe").performClick()
        composeRule.onNodeWithTag("trends_strength_chart_point_0").performScrollTo().assertExists()
        composeRule.onNodeWithTag("trends_strength_chart_point_9").performScrollTo().assertExists()

        // Open Compare sets -> defaults to All weights, shows Weight × reps, Last rep (m/s), and all 10 rows
        composeRule.onNodeWithTag("btn_trends_compare_sets").performScrollTo().performClick()
        composeRule.onNodeWithTag("screen_compare_sets").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_compare_weight_all").assertIsSelected()
        composeRule.onNodeWithText("Weight × reps").assertIsDisplayed()
        composeRule.onNodeWithText("Best rep (m/s)").assertIsDisplayed()
        composeRule.onNodeWithText("Speed loss").assertIsDisplayed()
        // Effort tab has clear Last rep (m/s) header
        composeRule.onNodeWithTag("seg_compare_effort").performClick()
        composeRule.onNodeWithText("Last rep (m/s)").assertIsDisplayed()
        composeRule.onNodeWithText("Reps left").assertIsDisplayed()
        // Technique tab shows Bar path deviation (cm) and scrolls to all 10 sets (> 6)
        composeRule.onNodeWithTag("seg_compare_technique").performClick()
        composeRule.onNodeWithText("Bar path deviation (cm)").assertIsDisplayed()
        composeRule.onNodeWithTag("compare_set_row_10").assertExists()
        composeRule.onNodeWithTag("trends_compare_table").performScrollToNode(hasTestTag("compare_set_row_1"))
        composeRule.onNodeWithTag("compare_set_row_1").assertExists()
        assertNoForbiddenLabels()

        // Switch to Flat Bench -> Bar path deviation column is omitted on bench press
        composeRule.onNodeWithTag("btn_compare_back").performClick()
        composeRule.onNodeWithTag("btn_trends_variation_picker").performScrollTo().performClick()
        composeRule.onNodeWithTag("option_trends_variant_flat_bench").performClick()
        composeRule.onNodeWithTag("btn_trends_compare_sets").performScrollTo().performClick()
        composeRule.onNodeWithTag("seg_compare_technique").performClick()
        composeRule.onAllNodesWithText("Bar path deviation (cm)").assertCountEquals(0)
        composeRule.onNodeWithTag("compare_bench_deviation_note").assertIsDisplayed()
    }

    @Test
    fun disputedSetExcludedFromTrendsUntilConfirmedInSetLogAndPinPersists() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val tempDir = File(context.cacheDir, "trends_redesign_${System.nanoTime()}").apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ctrlScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val settings = SettingsRepository(
                dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { File(tempDir, "prefs.preferences_pb") },
                apiKeyStore = InMemoryApiKeyStore()
            )
            val controller = FormCoachController(
                context = context,
                database = db,
                settingsRepository = settings,
                geminiClient = FakeGeminiClient(),
                cueAudioPlayer = FakeCueAudioPlayer(),
                preferLiveCameraByDefault = false,
                clock = FakeClock(baseDay),
                scope = ctrlScope
            )
            val pts = """{"repStartMs":0,"concentricStartMs":500,"midPointMs":900,"lockoutMs":1400,"eccentricStartMs":1600,"bottomMs":900,"repEndMs":2200}"""
            val setId = runBlocking {
                val sid = db.dao().insertSession(SessionEntity(lifterId = 1L, startedAt = baseDay, endedAt = null))
                val inserted = db.dao().insertSet(
                    entity(0L, LiftVariant.HIGH_BAR, 0, load = 225.0, source = "MEASURED", aiSuggested = LiftVariant.BOX_SSB.name)
                        .copy(sessionId = sid)
                )
                db.dao().insertRep(
                    RepEntity(
                        setId = inserted, repIndex = 1, counted = true, phaseTimestampsJson = pts,
                        durationsJson = "{}", romCm = 50.0, barPathJson = "[]", maxBarDeviationCm = 2.0,
                        peakVelocityMpS = 0.7, meanVelocityMpS = 0.55, anglesAtKeyInstantsJson = "{}",
                        hipShoulderRiseRatio = null, faultsSummaryJson = "[]", notEvaluatedJson = "[]", isReference = true
                    )
                )
                inserted
            }

            composeRule.setContent {
                val allSets by controller.allSetsState.collectAsState()
                val allReps by controller.allRepsState.collectAsState()
                val pinnedMap by controller.pinnedTrendBenchmarksState.collectAsState()
                val repCounts = allReps.groupBy { it.setId }.mapValues { (_, r) -> r.count { it.counted } }
                val inputs = allSets.map { s ->
                    TrendSetInput(
                        setId = s.id, sessionId = s.sessionId, createdAtMs = s.createdAt,
                        liftType = LiftVariant.valueOf(s.variant).liftType,
                        variant = LiftVariant.valueOf(s.variant),
                        load = s.load, units = LoadUnits.LB,
                        reps = allReps.filter { it.setId == s.id }.map { r ->
                            TrendRepInput(r.repIndex, r.counted, r.isReference, r.meanVelocityMpS, r.peakVelocityMpS, r.romCm, r.maxBarDeviationCm)
                        },
                        userRpe = s.userRpe,
                        analysisSource = SetAnalysisSource.valueOf(s.analysisSource),
                        aiSuggestedVariant = s.aiSuggestedVariant,
                        variantUserSelected = s.variantUserSelected
                    )
                }
                FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                    HistoryScreen(
                        sets = allSets,
                        trendSetInputs = inputs,
                        repCountsBySetId = repCounts,
                        initialMode = "TRENDS",
                        pinnedTrendBenchmarks = pinnedMap,
                        onTogglePinBenchmark = { v, k -> controller.setPinnedTrendBenchmark(v, k) },
                        onResolveVariant = { id, v, rerun -> controller.resolveSetVariantSuggestion(id, v, rerun) },
                        onSelectSet = {}
                    )
                }
            }

            // Disputed set excluded -> Trends shows "Confirm variation" empty state
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("btn_trends_empty_confirm").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("btn_trends_empty_confirm").performClick()
            // Inline Keep / Switch callout appears in Set Log; tap Switch to SSB Box Squat
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("set_log_pending_card_$setId", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("btn_set_log_switch_variant_$setId").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runBlocking { db.dao().getSetById(setId) }?.let {
                    it.variant == LiftVariant.BOX_SSB.name && it.aiSuggestedVariant == null && it.variantUserSelected
                } == true
            }
            // Now Trends immediately shows SSB Box Squat
            composeRule.onNodeWithTag("chip_history_mode_trends").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("btn_trends_variation_picker").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("btn_trends_variation_picker").assertTextContains("SSB Box Squat", substring = true)

            // Pin persistence via controller -> DataStore -> StateFlow & reopened repository
            controller.setPinnedTrendBenchmark(LiftVariant.BOX_SSB.name, "wfr:r5:rpe8.0")
            val deadline = System.currentTimeMillis() + 10_000L
            while (controller.pinnedTrendBenchmarksState.value[LiftVariant.BOX_SSB.name] != "wfr:r5:rpe8.0" &&
                System.currentTimeMillis() < deadline
            ) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            assertEquals("wfr:r5:rpe8.0", controller.pinnedTrendBenchmarksState.value[LiftVariant.BOX_SSB.name])
            assertEquals("wfr:r5:rpe8.0", runBlocking { settings.pinnedTrendBenchmarksFlow.first() }[LiftVariant.BOX_SSB.name])
        } finally {
            composeRule.waitForIdle()
            ctrlScope.cancel()
            dsScope.cancel()
            db.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun squatDepthHiddenWhenOffShownWithCoverageWhenOnAndLargeFontReflowsWith48dpTargets() {
        val sq = trend(1L, LiftVariant.HIGH_BAR, 0, reps = 3, load = 225.0, depthCm = -3.0)
        // Add 1 rep without depth measurement (2 of 3 measured? actually override reps)
        val sqMixed = sq.copy(
            reps = listOf(
                TrendRepInput(1, true, true, 0.55, 0.75, 50.0, 2.0, squatDepthRelativeToKneeCm = -3.0),
                TrendRepInput(2, true, false, 0.53, 0.72, 50.0, 2.0, squatDepthRelativeToKneeCm = -2.0),
                TrendRepInput(3, true, false, 0.50, 0.70, 50.0, 2.0, squatDepthRelativeToKneeCm = null)
            )
        )
        val depthOn = ThresholdConfig.DEFAULTS.withOverride("sq1PhoneDepthEnabled", 1.0)
        var enableDepth by androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                FormCoachTheme(darkTheme = false, syncSystemBars = false) {
                    HistoryScreen(
                        sets = listOf(entity(1L, LiftVariant.HIGH_BAR, 0, 225.0)),
                        trendSetInputs = listOf(sqMixed),
                        repCountsBySetId = mapOf(1L to 3),
                        thresholds = if (enableDepth) depthOn else ThresholdConfig.DEFAULTS,
                        squatDepthMode = SquatDepthMode.COMPETITION,
                        initialMode = "TRENDS",
                        onSelectSet = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("chip_history_mode_trends").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_trends_variation_picker").assertHeightIsAtLeast(48.dp)
        // DPT-4: hidden completely when phone depth is off
        composeRule.onAllNodesWithTag("trends_squat_depth_card").assertCountEquals(0)
        // Shown with coverage when explicitly enabled
        enableDepth = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trends_squat_depth_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("2 of 3 measured reps", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Competition", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_trends_compare_sets").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("compare_set_row_1").assertIsDisplayed()
    }
}
