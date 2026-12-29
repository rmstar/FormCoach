package com.example.formcoach.ui.trends

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.trends.BenchmarkCandidate
import com.example.formcoach.core.trends.BenchmarkKind
import com.example.formcoach.core.trends.BenchmarkPoint
import com.example.formcoach.core.trends.LoadBucket
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.PerformedVariantSummary
import com.example.formcoach.core.trends.RpeScale
import com.example.formcoach.core.trends.SetCoachingReportInput
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.TrendsBenchmarkSelector
import com.example.formcoach.core.trends.TrendsCoachingSummaryCalculator
import com.example.formcoach.core.trends.TrendsLeadCue
import com.example.formcoach.core.trends.TrendsLeadKind
import com.example.formcoach.core.trends.TrendsLeadSelector
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class TrendsChartMode { STRENGTH, BAR_SPEED }
private enum class SpeedMetricMode { FASTEST, AVERAGE }

/**
 * Editorial Minimal History shell (`M_UX3`, ADR 21/22):
 * Combines `Set Log` and `Trends & VBT` plus the in-place `Compare sets` sub-view.
 * - Zero global single-weight filter; zero `Cue first` / `Speed first` layout toggle; zero
 *   `Plate tracked` / `Body tracked` labels or toggles.
 * - Trends date range defaults to `TrendDateRange.DAYS_90` (`90D`).
 * - Default entry: explicit variant (from set/Set Log) → last deliberately viewed confirmed variant
 *   → most recent confirmed variant → honest empty state.
 */
@Composable
fun HistoryAndTrendsScreen(
    sets: List<SetEntity>,
    trendSetInputs: List<TrendSetInput>,
    coachingReportsBySetId: Map<Long, SetCoachingReportInput>,
    thresholds: ThresholdConfig,
    repCountsBySetId: Map<Long, Int>,
    setSummariesBySetId: Map<Long, SetVbtAndTechniqueSummary>,
    aiRetryNeededSetIds: Set<Long>,
    displayUnits: LoadUnits,
    squatDepthMode: SquatDepthMode = SquatDepthMode.PARALLEL,
    initialMode: String = "SETS",
    initialTrendVariant: LiftVariant? = null,
    navigationNonce: Int = 0,
    lastViewedTrendVariantName: String? = null,
    pinnedTrendBenchmarks: Map<String, String> = emptyMap(),
    onRememberTrendVariant: (LiftVariant) -> Unit = {},
    onTogglePinBenchmark: (variantName: String, benchmarkKey: String?) -> Unit = { _, _ -> },
    onSelectSet: (Long) -> Unit,
    onWatchSetVideo: (Long) -> Unit,
    onReviewSetRep: (setId: Long, repIndex: Int) -> Unit = { sid, _ -> onWatchSetVideo(sid) },
    onResolveVariant: (setId: Long, chosenVariant: LiftVariant, rerunChecks: Boolean) -> Unit = { _, _, _ -> },
    onDeleteSet: (Long) -> Unit = {},
    onRecordSet: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    var selectedMode by rememberSaveable { mutableStateOf(initialMode) }
    var trendsDateRangeName by rememberSaveable { mutableStateOf(TrendDateRange.DEFAULT_TRENDS.name) }
    var chosenVariantName by rememberSaveable { mutableStateOf(initialTrendVariant?.name) }
    var showingCompareSets by rememberSaveable { mutableStateOf(false) }
    var showVariationPicker by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(navigationNonce, initialMode, initialTrendVariant) {
        if (navigationNonce > 0) {
            selectedMode = initialMode
            showingCompareSets = false
            if (initialTrendVariant != null) {
                chosenVariantName = initialTrendVariant.name
            }
        }
    }

    val performed: List<PerformedVariantSummary> = remember(trendSetInputs) {
        TrendsBenchmarkSelector.performedVariants(trendSetInputs)
    }
    val pendingTotalCount = remember(trendSetInputs, sets) {
        maxOf(
            trendSetInputs.count { it.isPendingVariationConfirmation },
            sets.count { !it.aiSuggestedVariant.isNullOrBlank() || runCatching { LiftVariant.valueOf(it.variant) }.isFailure }
        )
    }
    val chosenVariant = chosenVariantName?.let { runCatching { LiftVariant.valueOf(it) }.getOrNull() }
    val activeVariant: LiftVariant? = remember(chosenVariant, lastViewedTrendVariantName, performed) {
        val available = performed.map { it.variant }.toSet()
        val explicit = chosenVariant?.takeIf { it in available }
        TrendsBenchmarkSelector.defaultVariant(explicit, lastViewedTrendVariantName, performed)
    }
    val trendsDateRange = TrendDateRange.parseOrDefault(trendsDateRangeName, TrendDateRange.DEFAULT_TRENDS)
    val nowAnchorMs = remember(sets, trendSetInputs) {
        maxOf(
            System.currentTimeMillis(),
            sets.maxOfOrNull { it.createdAt } ?: 0L,
            trendSetInputs.maxOfOrNull { it.createdAtMs } ?: 0L
        )
    }

    // All confirmed summaries for the active variation (including count-only sets with honest `–` in Compare sets)
    val allConfirmedVariantSummaries = remember(trendSetInputs, activeVariant, thresholds) {
        if (activeVariant == null) emptyList()
        else trendSetInputs
            .filter { !it.isPendingVariationConfirmation && it.variant == activeVariant }
            .map { LongitudinalTrendsCalculator.summarizeSet(it, thresholds) }
            .filter { it.countedRepCount > 0 || it.countOnlyReps > 0 }
            .sortedWith(compareBy<SetVbtAndTechniqueSummary> { it.createdAtMs }.thenBy { it.setId })
    }
    val windowConfirmedVariantSummaries = remember(allConfirmedVariantSummaries, trendsDateRange, nowAnchorMs) {
        val cutoff = trendsDateRange.maxAgeDays?.let { nowAnchorMs - it * 86_400_000L }
        if (cutoff == null) allConfirmedVariantSummaries
        else allConfirmedVariantSummaries.filter { it.createdAtMs >= cutoff }
    }

    if (selectedMode == "TRENDS" && showingCompareSets && activeVariant != null) {
        CompareSetsScreen(
            variant = activeVariant,
            dateRange = trendsDateRange,
            sets = windowConfirmedVariantSummaries,
            displayUnits = displayUnits,
            thresholds = thresholds,
            showSquatDepth = thresholds.phoneMeasuresSquatDepth,
            onOpenSet = onSelectSet,
            onBack = { showingCompareSets = false },
            modifier = modifier
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas)
            .padding(horizontal = 20.dp)
            .padding(top = 20.dp, bottom = 10.dp)
            .testTag("screen_history"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "History",
            color = colors.ink,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
            modifier = Modifier.semantics { heading() }
        )

        EditorialSegmentedControl(
            options = listOf(
                Triple("SETS", "Set Log", "chip_history_mode_sets"),
                Triple("TRENDS", "Trends & VBT", "chip_history_mode_trends")
            ),
            selectedKey = selectedMode,
            onSelect = {
                selectedMode = it
                showingCompareSets = false
            }
        )

        if (selectedMode == "SETS") {
            SetLogSection(
                sets = sets,
                repCountsBySetId = repCountsBySetId,
                setSummariesBySetId = setSummariesBySetId,
                aiRetryNeededSetIds = aiRetryNeededSetIds,
                displayUnits = displayUnits,
                thresholds = thresholds,
                onSelectSet = onSelectSet,
                onWatchSetVideo = onWatchSetVideo,
                onOpenTrendsForVariant = { v ->
                    chosenVariantName = v.name
                    onRememberTrendVariant(v)
                    selectedMode = "TRENDS"
                    showingCompareSets = false
                },
                onResolveVariant = onResolveVariant,
                onDeleteSet = onDeleteSet,
                modifier = Modifier.weight(1f)
            )
        } else {
            TrendsOverviewBody(
                activeVariant = activeVariant,
                performedCount = performed.size,
                pendingTotalCount = pendingTotalCount,
                trendSetInputs = trendSetInputs,
                allConfirmedVariantSummaries = allConfirmedVariantSummaries,
                windowConfirmedVariantSummaries = windowConfirmedVariantSummaries,
                coachingReportsBySetId = coachingReportsBySetId,
                dateRange = trendsDateRange,
                nowAnchorMs = nowAnchorMs,
                displayUnits = displayUnits,
                squatDepthMode = squatDepthMode,
                thresholds = thresholds,
                pinnedBenchmarkKey = activeVariant?.let { pinnedTrendBenchmarks[it.name] },
                onOpenVariationPicker = { showVariationPicker = true },
                onSelectDateRange = { trendsDateRangeName = it.name },
                onTogglePinBenchmark = { key ->
                    activeVariant?.let { v -> onTogglePinBenchmark(v.name, key) }
                },
                onOpenCompareSets = { showingCompareSets = true },
                onOpenSet = onSelectSet,
                onReviewSetRep = onReviewSetRep,
                onGoToSetLog = { selectedMode = "SETS" },
                onRecordSet = onRecordSet,
                modifier = Modifier.weight(1f)
            )
        }
    }

    if (showVariationPicker) {
        VariationPickerSheet(
            performed = performed,
            activeVariant = activeVariant,
            onSelect = { picked ->
                chosenVariantName = picked.name
                onRememberTrendVariant(picked)
                showVariationPicker = false
            },
            onDismiss = { showVariationPicker = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrendsOverviewBody(
    activeVariant: LiftVariant?,
    performedCount: Int,
    pendingTotalCount: Int,
    trendSetInputs: List<TrendSetInput>,
    allConfirmedVariantSummaries: List<SetVbtAndTechniqueSummary>,
    windowConfirmedVariantSummaries: List<SetVbtAndTechniqueSummary>,
    coachingReportsBySetId: Map<Long, SetCoachingReportInput>,
    dateRange: TrendDateRange,
    nowAnchorMs: Long,
    displayUnits: LoadUnits,
    squatDepthMode: SquatDepthMode,
    thresholds: ThresholdConfig,
    pinnedBenchmarkKey: String?,
    onOpenVariationPicker: () -> Unit,
    onSelectDateRange: (TrendDateRange) -> Unit,
    onTogglePinBenchmark: (String?) -> Unit,
    onOpenCompareSets: () -> Unit,
    onOpenSet: (Long) -> Unit,
    onReviewSetRep: (Long, Int) -> Unit,
    onGoToSetLog: () -> Unit,
    onRecordSet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    if (activeVariant == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .testTag("trends_empty_state"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (pendingTotalCount > 0) {
                            "Confirm a variation to see trends"
                        } else {
                            "No confirmed lifts yet"
                        },
                        color = colors.ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (pendingTotalCount > 0) {
                            val word = if (pendingTotalCount == 1) "set awaits" else "sets await"
                            "$pendingTotalCount $word variation confirmation in Set Log. Disputed sets stay out of Trends until confirmed."
                        } else {
                            "Record a set to start tracking cues, strength benchmarks, and bar speed for each lift variation."
                        },
                        color = colors.mutedInk,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                    if (pendingTotalCount > 0) {
                        Button(
                            onClick = onGoToSetLog,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = Color.White),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("btn_trends_empty_confirm")
                        ) {
                            Text("Confirm variation")
                        }
                    } else {
                        Button(
                            onClick = onRecordSet,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = Color.White),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("btn_trends_empty_record")
                        ) {
                            Text("Record a set")
                        }
                    }
                }
            }
        }
        return
    }

    val stepKg = thresholds.vbtLoadBucketStepKg
    val maxPts = thresholds.vbtMaxUnbucketedChartPoints.toInt().coerceAtLeast(4)
    val report = remember(trendSetInputs, activeVariant, dateRange, displayUnits, thresholds, nowAnchorMs) {
        LongitudinalTrendsCalculator.buildReport(
            sets = trendSetInputs,
            nowMs = nowAnchorMs,
            liftFilter = activeVariant.liftType,
            dateRange = dateRange,
            filterUnits = displayUnits,
            thresholds = thresholds,
            variantFilter = activeVariant
        )
    }
    val lead = remember(report.chronologicalSets, coachingReportsBySetId) {
        TrendsLeadSelector.select(report.chronologicalSets, coachingReportsBySetId)
    }
    val benchmarkSelection = remember(windowConfirmedVariantSummaries, allConfirmedVariantSummaries, displayUnits, pinnedBenchmarkKey, thresholds) {
        TrendsBenchmarkSelector.select(
            windowSets = windowConfirmedVariantSummaries,
            allVariantSets = allConfirmedVariantSummaries,
            displayUnits = displayUnits,
            pinnedKey = pinnedBenchmarkKey,
            thresholds = thresholds
        )
    }
    val coachingSummary = remember(report, coachingReportsBySetId, thresholds.phoneMeasuresSquatDepth, thresholds.phoneMeasuresSquatHeels) {
        TrendsCoachingSummaryCalculator.buildSummary(
            report = report,
            reportsBySetId = coachingReportsBySetId,
            phoneMeasuresSquatDepth = thresholds.phoneMeasuresSquatDepth,
            phoneMeasuresSquatHeels = thresholds.phoneMeasuresSquatHeels
        )
    }
    val speedSeriesAll = remember(report.chronologicalSets, displayUnits, thresholds) {
        StrengthEstimator.sameLoadSpeedTrend(
            sets = report.chronologicalSets,
            displayUnits = displayUnits,
            thresholds = thresholds,
            minDays = 1
        )
    }
    val summaryById = remember(allConfirmedVariantSummaries) {
        allConfirmedVariantSummaries.associateBy { it.setId }
    }

    var chartModeName by rememberSaveable(activeVariant.name) { mutableStateOf(TrendsChartMode.STRENGTH.name) }
    val chartMode = runCatching { TrendsChartMode.valueOf(chartModeName) }.getOrDefault(TrendsChartMode.STRENGTH)
    var speedMetricName by rememberSaveable(activeVariant.name) { mutableStateOf(SpeedMetricMode.FASTEST.name) }
    val speedMetric = runCatching { SpeedMetricMode.valueOf(speedMetricName) }.getOrDefault(SpeedMetricMode.FASTEST)
    var manualBenchmarkKey by rememberSaveable(activeVariant.name, dateRange.name) { mutableStateOf<String?>(null) }
    var selectedSpeedBucketKey by rememberSaveable(activeVariant.name, dateRange.name) { mutableStateOf<Long?>(null) }
    var showBenchmarkPicker by rememberSaveable { mutableStateOf(false) }
    var showHowItWorks by rememberSaveable { mutableStateOf(false) }
    var positivesExpanded by rememberSaveable(activeVariant.name) { mutableStateOf(false) }

    val activeBenchmark: BenchmarkCandidate? = remember(benchmarkSelection, manualBenchmarkKey) {
        manualBenchmarkKey?.let { key -> benchmarkSelection.allCandidates.firstOrNull { it.key == key } }
            ?: benchmarkSelection.active
    }
    val activeSpeedSeries = remember(speedSeriesAll, selectedSpeedBucketKey) {
        selectedSpeedBucketKey?.let { k -> speedSeriesAll.firstOrNull { it.canonicalBucketKey == k } }
            ?: speedSeriesAll.firstOrNull()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .testTag("history_trends_scroll"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Variation selector button (recorded-only picker)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = performedCount >= 1, role = Role.Button) { onOpenVariationPicker() }
                    .semantics { contentDescription = "Selected lift: ${activeVariant.fullName}. Change lift." }
                    .testTag("btn_trends_variation_picker")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeVariant.fullName,
                        color = colors.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.mutedInk
                    )
                }
            }
            IconButton(
                onClick = { showHowItWorks = true },
                modifier = Modifier.heightIn(min = 48.dp).testTag("btn_trends_how_it_works")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = "How this comparison works",
                    tint = colors.mutedInk
                )
            }
        }

        // Date range selector (30D · 90D · 6M · 1Y · All — default 90D)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("row_trends_date_range"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (range in TrendDateRange.entries) {
                val isSel = range == dateRange
                FilterChip(
                    selected = isSel,
                    onClick = { onSelectDateRange(range) },
                    label = { Text(range.label, fontSize = 12.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.segActiveBg,
                        selectedLabelColor = colors.segActiveInk,
                        containerColor = colors.card,
                        labelColor = colors.mutedInk
                    ),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("chip_trends_range_${range.name.lowercase(Locale.US)}")
                )
            }
        }

        // Subtle banner when disputed/unconfirmed sets exist
        val pendingBannerCount = if (report.pendingConfirmationSetCount > 0) report.pendingConfirmationSetCount else pendingTotalCount
        if (pendingBannerCount > 0) {
            Surface(
                color = colors.warningContainer,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.3f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { onGoToSetLog() }
                    .testTag("trends_pending_confirmation_banner")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val word = if (pendingBannerCount == 1) "set needs" else "sets need"
                    Text(
                        text = "$pendingBannerCount $word variation confirmation before appearing here.",
                        color = colors.ink,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text("Review", color = colors.warning, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // 1. Cue-first hero (shown automatically ONLY when strong evidence exists; zero layout toggle)
        val leadCue = lead.cue
        if (lead.kind == TrendsLeadKind.STRONG_CUE && leadCue != null) {
            NextSetCueCard(
                cue = leadCue,
                summaryById = summaryById,
                displayUnits = displayUnits,
                stepKg = stepKg,
                onReviewRep = { onReviewSetRep(leadCue.targetSetId, leadCue.targetRepIndex) },
                onOpenSet = onOpenSet
            )
        }

        // 2. Strength vs Bar speed segmented control + main chart card
        EditorialSegmentedControl(
            options = listOf(
                Triple(TrendsChartMode.STRENGTH.name, "Strength", "seg_trends_strength"),
                Triple(TrendsChartMode.BAR_SPEED.name, "Bar speed", "seg_trends_bar_speed")
            ),
            selectedKey = chartMode.name,
            onSelect = { chartModeName = it }
        )

        Surface(
            color = colors.card,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, colors.hairline),
            modifier = Modifier.fillMaxWidth().testTag("trends_chart_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (chartMode == TrendsChartMode.STRENGTH) {
                    if (activeBenchmark != null) {
                        val hasAlternatives = benchmarkSelection.allCandidates.size > 1
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = benchmarkSelection.allCandidates.isNotEmpty(), role = Role.Button) {
                                    showBenchmarkPicker = true
                                }
                                .testTag("btn_trends_benchmark_picker"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = activeBenchmark.title,
                                        color = colors.accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (activeBenchmark.isPinned) {
                                        Text(
                                            text = "Pinned",
                                            color = colors.mutedInk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.testTag("trends_benchmark_pinned_badge")
                                        )
                                    }
                                    if (hasAlternatives) {
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = "Switch benchmark",
                                            tint = colors.accent
                                        )
                                    }
                                }
                                Text(
                                    text = activeBenchmark.headline,
                                    color = colors.ink,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("trends_benchmark_headline")
                                )
                                Text(
                                    text = activeBenchmark.subtitle,
                                    color = colors.mutedInk,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.testTag("trends_benchmark_subtitle")
                                )
                            }
                        }

                        TrendSeriesChart(
                            points = activeBenchmark.points,
                            chartTag = "trends_strength_chart",
                            chartDescription = "${activeBenchmark.title}: ${activeBenchmark.headline}. ${activeBenchmark.subtitle}",
                            formatValue = { pt ->
                                when (activeBenchmark.kind) {
                                    BenchmarkKind.WEIGHT_FOR_REPS -> LoadBucket.formatLoad(pt.value, displayUnits)
                                    BenchmarkKind.REPS_AT_LOAD -> "${pt.reps}"
                                    BenchmarkKind.EFFORT_AT_LOAD_AND_REPS -> "${formatCompactNumber(pt.value)} RIR"
                                    BenchmarkKind.ESTIMATED_1RM_REPS_RPE,
                                    BenchmarkKind.ESTIMATED_1RM_LV -> pt.loadDisplay.substringBefore(" ${displayUnits.symbol}")
                                }
                            },
                            formatDetail = { pt ->
                                val d = StrengthEstimator.shortDate(pt.dayStartMs)
                                when (activeBenchmark.kind) {
                                    BenchmarkKind.ESTIMATED_1RM_REPS_RPE,
                                    BenchmarkKind.ESTIMATED_1RM_LV -> "$d · Est. range ${pt.loadDisplay}"
                                    BenchmarkKind.EFFORT_AT_LOAD_AND_REPS -> "$d · ${pt.loadDisplay} × ${pt.reps} · ${formatRirCell(pt.rpe)}"
                                    else -> "$d · ${pt.loadDisplay} × ${pt.reps}" + (pt.rpe?.let { " · ${formatRirCell(it)}" }.orEmpty())
                                }
                            },
                            onOpenSet = onOpenSet,
                            bucketSetLabel = { sid ->
                                summaryById[sid]?.let { s ->
                                    "${StrengthEstimator.shortDate(s.createdAtMs)} · ${formatWeightByReps(s, displayUnits, stepKg)}"
                                } ?: "Set #$sid"
                            }
                        )
                    } else {
                        Text(
                            text = "Strength benchmark",
                            color = colors.mutedInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = benchmarkSelection.singleDaySummary
                                ?: "No sets recorded in the last ${dateRange.label.lowercase(Locale.US)}. Try widening the date range.",
                            color = colors.ink,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            modifier = Modifier.testTag("trends_strength_empty_message")
                        )
                    }
                } else {
                    // Bar speed mode: weight picker lives here only (never mixed-load average)
                    if (speedSeriesAll.isEmpty() || activeSpeedSeries == null) {
                        Text(
                            text = "Bar speed",
                            color = colors.mutedInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "No weighted sets with measured bar speed in this date range. Log the weight on a set to track speed at that load.",
                            color = colors.ink,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.testTag("trends_bar_speed_empty_message")
                        )
                    } else {
                        val activeLoadLabel = LoadBucket.formatLoad(activeSpeedSeries.load, displayUnits)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .testTag("row_trends_speed_weights"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (series in speedSeriesAll) {
                                val lbl = LoadBucket.formatLoad(series.load, displayUnits)
                                val isSel = series.canonicalBucketKey == activeSpeedSeries.canonicalBucketKey
                                FilterChip(
                                    selected = isSel,
                                    onClick = { selectedSpeedBucketKey = series.canonicalBucketKey },
                                    label = { Text(lbl, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.accentSoft,
                                        selectedLabelColor = colors.accent,
                                        containerColor = colors.cardSubtle,
                                        labelColor = colors.mutedInk
                                    ),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("chip_speed_weight_${series.canonicalBucketKey}")
                                )
                            }
                        }

                        EditorialSegmentedControl(
                            options = listOf(
                                Triple(SpeedMetricMode.FASTEST.name, "Fastest rep", "seg_speed_fastest"),
                                Triple(SpeedMetricMode.AVERAGE.name, "Set average", "seg_speed_average")
                            ),
                            selectedKey = speedMetric.name,
                            onSelect = { speedMetricName = it }
                        )

                        val rawSpeedPts = remember(activeSpeedSeries, speedMetric, activeLoadLabel) {
                            activeSpeedSeries.points.map { sp ->
                                val v = if (speedMetric == SpeedMetricMode.FASTEST) sp.bestRepVelocityMpS else sp.meanSetVelocityMpS
                                BenchmarkPoint(
                                    setId = sp.setId,
                                    dayStartMs = StrengthEstimator.dayStartMs(sp.createdAtMs),
                                    createdAtMs = sp.createdAtMs,
                                    value = v,
                                    loadDisplay = activeLoadLabel,
                                    reps = sp.repCount,
                                    rpe = summaryById[sp.setId]?.userRpe
                                )
                            }
                        }
                        val chartPts = remember(rawSpeedPts, maxPts) {
                            TrendsBenchmarkSelector.aggregateForChart(rawSpeedPts, maxPts)
                        }
                        val latestV = rawSpeedPts.last().value
                        val prevV = rawSpeedPts.getOrNull(rawSpeedPts.lastIndex - 1)?.value
                        val metricTitle = if (speedMetric == SpeedMetricMode.FASTEST) "Fastest rep at $activeLoadLabel" else "Set average at $activeLoadLabel"
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(metricTitle, color = colors.mutedInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = String.format(Locale.US, "%.2f m/s", latestV),
                                color = colors.ink,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (prevV != null) {
                                    val diff = latestV - prevV
                                    val sign = if (diff >= 0.0) "+" else ""
                                    val prevDate = StrengthEstimator.shortDate(rawSpeedPts[rawSpeedPts.lastIndex - 1].dayStartMs)
                                    String.format(Locale.US, "%s%.2f m/s vs %s · average upward speed per rep", sign, diff, prevDate)
                                } else {
                                    "One training day at $activeLoadLabel. Add another day to chart changes over time."
                                },
                                color = colors.mutedInk,
                                fontSize = 12.sp
                            )
                        }

                        TrendSeriesChart(
                            points = chartPts,
                            chartTag = "trends_bar_speed_chart",
                            chartDescription = "$metricTitle, latest ${String.format(Locale.US, "%.2f", latestV)} meters per second across ${rawSpeedPts.size} training days",
                            formatValue = { pt -> String.format(Locale.US, "%.2f", pt.value) },
                            formatDetail = { pt ->
                                val d = StrengthEstimator.shortDate(pt.dayStartMs)
                                String.format(Locale.US, "%s · %s × %d · %.2f m/s", d, activeLoadLabel, pt.reps, pt.value)
                            },
                            onOpenSet = onOpenSet,
                            bucketSetLabel = { sid ->
                                summaryById[sid]?.let { s ->
                                    val v = if (speedMetric == SpeedMetricMode.FASTEST) s.bestRepVelocityMpS else s.meanSetVelocityMpS
                                    String.format(Locale.US, "%s · %s · %.2f m/s", StrengthEstimator.shortDate(s.createdAtMs), formatWeightByReps(s, displayUnits, stepKg), v)
                                } ?: "Set #$sid"
                            }
                        )
                    }
                }
            }
        }

        // 3. Separate Latest set row (always keeps "today" distinct from the stable benchmark)
        benchmarkSelection.latestSet?.let { latest ->
            val s = latest.set
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button) { onOpenSet(s.setId) }
                    .testTag("trends_latest_set_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val lossPart = s.velocityLossPctOrNull?.let { String.format(Locale.US, " · %.0f%% speed loss", it) }.orEmpty()
                        val unmeasuredPart = if (!s.isMeasuredSpeed) {
                            if (s.analysisSource == SetAnalysisSource.AI_ESTIMATE) " · Estimated rep count" else " · Speed unavailable"
                        } else ""
                        Text(
                            text = "${latest.summaryLine}$lossPart$unmeasuredPart",
                            color = colors.ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        latest.detailLine?.let { detail ->
                            Text(
                                text = detail,
                                color = colors.mutedInk,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Open latest set", tint = colors.mutedInk)
                }
            }
        }

        // 4. Compare N sets · All weights navigation row
        if (windowConfirmedVariantSummaries.isNotEmpty()) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button) { onOpenCompareSets() }
                    .testTag("btn_trends_compare_sets")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val count = windowConfirmedVariantSummaries.size
                    val word = if (count == 1) "set" else "sets"
                    Text(
                        text = "Compare $count $word · All weights",
                        color = colors.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = colors.mutedInk)
                }
            }
        }

        // 5. Squat depth row — ONLY shown when phone depth measurement is explicitly enabled (DPT-4)
        if (thresholds.phoneMeasuresSquatDepth && activeVariant.liftType == LiftType.BACK_SQUAT) {
            val measuredReps = report.chronologicalSets.sumOf { s ->
                s.repBreakdown.count { it.squatDepthRelativeToKneeCm != null }
            }
            val totalReps = report.chronologicalSets.sumOf { it.countedRepCount }
            val standardLabel = if (squatDepthMode == SquatDepthMode.COMPETITION) {
                "Competition (hip crease below knee)"
            } else {
                "Parallel (hip crease level with knee)"
            }
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().testTag("trends_squat_depth_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Squat depth", color = colors.mutedInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    val avgDepth = report.squatOverallMeanDepthCm
                    if (measuredReps > 0 && avgDepth != null) {
                        val cm = abs(avgDepth).roundToInt()
                        val headline = when {
                            avgDepth <= -1.5 -> "Average $cm cm below parallel"
                            avgDepth <= 1.5 -> "Average at parallel"
                            else -> "Average $cm cm above parallel"
                        }
                        Text(headline, color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "$measuredReps of $totalReps measured reps · $standardLabel. Unmeasured reps are excluded.",
                            color = colors.mutedInk,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    } else {
                        Text(
                            text = "0 of $totalReps measured reps · $standardLabel.",
                            color = colors.mutedInk,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // 6. Collapsed "What you did well" disclosure (respects DPT-4)
        if (coachingSummary.whatYouDidWell.isNotEmpty()) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("trends_what_went_well_card")
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(role = Role.Button) { positivesExpanded = !positivesExpanded }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                            .testTag("btn_trends_toggle_positives"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "What you did well (${coachingSummary.whatYouDidWell.size})",
                            color = colors.ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (positivesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (positivesExpanded) "Collapse" else "Expand",
                            tint = colors.mutedInk
                        )
                    }
                    if (positivesExpanded) {
                        HorizontalDivider(color = colors.hairline)
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            for (item in coachingSummary.whatYouDidWell) {
                                Text(
                                    text = "• $item",
                                    color = colors.ink,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. Contextual Estimated 1RM unlock card (when no e1RM benchmark is currently plotted)
        val hasE1rmCandidate = benchmarkSelection.allCandidates.any {
            it.kind == BenchmarkKind.ESTIMATED_1RM_REPS_RPE || it.kind == BenchmarkKind.ESTIMATED_1RM_LV
        }
        val guidance = remember(activeVariant, benchmarkSelection.latestSet, hasE1rmCandidate, thresholds) {
            if (hasE1rmCandidate) null
            else StrengthEstimator.unlockGuidance(activeVariant.liftType, benchmarkSelection.latestSet?.set, thresholds)
        }
        if (guidance != null) {
            Surface(
                color = colors.cardSubtle,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().testTag("trends_e1rm_unlock_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Estimated 1RM · ${guidance.title}",
                        color = colors.ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = guidance.detail,
                        color = colors.mutedInk,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        }

        // 8. Personal RPE calibration table (explicitly labeled all-time, independent of date range)
        if (report.rpeSpeedTable.isNotEmpty() || report.personalRpeModel?.isReady == true) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().testTag("trends_rpe_calibration_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Personal speed by effort",
                        color = colors.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = report.rpeCalibrationScopeLabel,
                        color = colors.mutedInk,
                        fontSize = 11.sp
                    )
                    HorizontalDivider(color = colors.hairline, modifier = Modifier.padding(vertical = 2.dp))
                    for (row in report.rpeSpeedTable) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${RpeScale.displayLabel(row.rpe)} (${row.setCount})",
                                color = colors.ink,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = String.format(Locale.US, "Last rep %.2f m/s", row.meanLastRepVelocityMpS),
                                color = colors.mutedInk,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (showBenchmarkPicker && benchmarkSelection.allCandidates.isNotEmpty()) {
        BenchmarkPickerSheet(
            candidates = benchmarkSelection.allCandidates,
            activeKey = activeBenchmark?.key,
            onSelect = { candidate ->
                manualBenchmarkKey = candidate.key
                showBenchmarkPicker = false
            },
            onTogglePin = { candidate ->
                val nextPin = if (candidate.isPinned) null else candidate.key
                manualBenchmarkKey = if (nextPin != null) candidate.key else manualBenchmarkKey
                onTogglePinBenchmark(nextPin)
            },
            onDismiss = { showBenchmarkPicker = false }
        )
    }

    if (showHowItWorks) {
        AlertDialog(
            onDismissRequest = { showHowItWorks = false },
            modifier = Modifier.testTag("dialog_trends_how_it_works"),
            title = { Text("How this comparison works") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "• Each lift variation is kept strictly separate, and disputed sets stay out of Trends until confirmed in Set Log.",
                        fontSize = 13.sp
                    )
                    Text(
                        text = "• Strength matches one consistent benchmark across local training days (excluding warm-ups). Your latest set is shown separately whenever it doesn't match.",
                        fontSize = 13.sp
                    )
                    Text(
                        text = "• Bar speed tracks each rep's average upward speed (m/s) at the same weight across days. Switching pounds and kilograms changes labels only.",
                        fontSize = 13.sp
                    )
                    Text(
                        text = "• Estimated 1RM is shown only as a rough range when enough data supports it, with each estimation method kept separate (never for deadlifts).",
                        fontSize = 13.sp
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showHowItWorks = false },
                    modifier = Modifier.testTag("btn_close_how_it_works")
                ) {
                    Text("Got it")
                }
            }
        )
    }
}

@Composable
private fun NextSetCueCard(
    cue: TrendsLeadCue,
    summaryById: Map<Long, SetVbtAndTechniqueSummary>,
    displayUnits: LoadUnits,
    stepKg: Double,
    onReviewRep: () -> Unit,
    onOpenSet: (Long) -> Unit
) {
    val colors = LocalFormCoachColors.current
    var expanded by rememberSaveable(cue.faultId) { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.accentFill),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().testTag("trends_next_set_cue_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "NEXT SET",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Text(
                text = cue.cue,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 25.sp
            )
            Text(
                text = cue.observation,
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onReviewRep,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = colors.accent),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_trends_review_rep")
                ) {
                    Text("Review rep ${cue.targetRepIndex}", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                if (cue.affectedSetIds.size > 1) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("btn_trends_cue_evidence")
                    ) {
                        Text(
                            text = if (expanded) "Hide sets" else "See ${cue.affectedSetCount} sets",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            if (expanded) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.25f))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (sid in cue.affectedSetIds) {
                        val s = summaryById[sid]
                        val label = if (s != null) {
                            "${StrengthEstimator.shortDate(s.createdAtMs)} · ${formatWeightByReps(s, displayUnits, stepKg)}"
                        } else {
                            "Set #$sid"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) { onOpenSet(sid) }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text("Open", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BenchmarkPickerSheet(
    candidates: List<BenchmarkCandidate>,
    activeKey: String?,
    onSelect: (BenchmarkCandidate) -> Unit,
    onTogglePin: (BenchmarkCandidate) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalFormCoachColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(24.dp),
        containerColor = colors.card
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .testTag("sheet_benchmark_picker"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Choose benchmark",
                    color = colors.ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Close", color = colors.accent)
                }
            }
            Text(
                text = "Pin a benchmark to keep it as your default for this lift variation.",
                color = colors.mutedInk,
                fontSize = 12.sp
            )
            candidates.forEachIndexed { idx, candidate ->
                val isSelected = candidate.key == activeKey
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) colors.accentSoft else colors.card)
                        .clickable(role = Role.RadioButton) { onSelect(candidate) }
                        .semantics { selected = isSelected }
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("option_benchmark_${candidate.key}"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                        Text(
                            text = candidate.title,
                            color = if (isSelected) colors.accent else colors.ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${candidate.headline} · ${candidate.points.size} points",
                            color = colors.mutedInk,
                            fontSize = 12.sp
                        )
                    }
                    IconButton(
                        onClick = { onTogglePin(candidate) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("btn_pin_benchmark_${candidate.key}")
                    ) {
                        Icon(
                            imageVector = if (candidate.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                            contentDescription = if (candidate.isPinned) "Unpin ${candidate.title}" else "Pin ${candidate.title}",
                            tint = if (candidate.isPinned) colors.accent else colors.mutedInk
                        )
                    }
                }
                if (idx < candidates.lastIndex) {
                    HorizontalDivider(color = colors.hairline)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
