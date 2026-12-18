package com.example.formcoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.trends.LongitudinalTrendReport
import com.example.formcoach.core.trends.SetCoachingReportInput
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendsCoachingSummary
import com.example.formcoach.core.trends.TrendsCoachingSummaryCalculator
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.core.trends.VbtFatigueZone
import com.example.formcoach.core.trends.VbtPlainLanguage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * PRD Section 11 (History & Trends), Appendix D (VBT) & NFR-9 (Accessibility):
 * User-friendly, OVR-Velocity inspired Trends & VBT presentation:
 *   Layer 0 — Scope Header & Actionable Next-Set Coaching Focus
 *   Layer 1 — Plain-English KPI Cards (Cue-Free Form %, True Avg Bar Speed, ROM / Depth)
 *   Layer 2A — Interactive OVR-Style Rep-by-Rep Velocity Chart & 6-Pod VBT Breakdown
 *   Layer 2B — Focused "What to Work On Most" Card (no cluttered stacked bars)
 *   Layer 2C — Unit-Labeled Forward/Backward Bar Sway (cm) Gauge List
 *   Layer 2D — Squat Bottom Depth vs. Parallel Consistency Chart
 *   Layer 3 — Crisp, Horizontally-Scrollable Set-by-Set Comparison Table
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryFilterAndModeHeader(
    selectedViewMode: String,
    onSelectViewMode: (String) -> Unit,
    selectedLiftFilter: String,
    onSelectLiftFilter: (String) -> Unit,
    selectedDateRange: TrendDateRange,
    onSelectDateRange: (TrendDateRange) -> Unit,
    minLoadText: String,
    onMinLoadTextChange: (String) -> Unit,
    maxLoadText: String,
    onMaxLoadTextChange: (String) -> Unit,
    filterUnits: LoadUnits,
    onToggleFilterUnits: () -> Unit,
    variantOptions: List<Pair<LiftVariant, Int>> = emptyList(),
    selectedVariantFilter: String = "ALL",
    onSelectVariantFilter: (String) -> Unit = {},
    showAllVariationsChip: Boolean = true
) {
    var showLoadFilter by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedViewMode == "SETS",
                    onClick = { onSelectViewMode("SETS") },
                    label = { Text("Set Log", fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chip_history_mode_sets")
                        .semantics { contentDescription = "Show workout set list" }
                )
                FilterChip(
                    selected = selectedViewMode == "TRENDS",
                    onClick = { onSelectViewMode("TRENDS") },
                    label = { Text("Trends & VBT", fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chip_history_mode_trends")
                        .semantics { contentDescription = "Show longitudinal trends and velocity analytics" }
                )
            }

            FilterChip(
                selected = showLoadFilter || minLoadText.isNotBlank() || maxLoadText.isNotBlank(),
                onClick = { showLoadFilter = !showLoadFilter },
                label = {
                    val activeLoad = minLoadText.isNotBlank() || maxLoadText.isNotBlank()
                    Text(if (activeLoad) "Weight ✓" else "Weight Filter", fontSize = 12.sp)
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("chip_toggle_load_filter")
            )
        }

        // Lift selector chips
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = selectedLiftFilter == "ALL",
                onClick = { onSelectLiftFilter("ALL") },
                label = { Text("All Lifts", fontSize = 12.sp) },
                modifier = Modifier.testTag("chip_history_lift_all")
            )
            for (lift in LiftType.entries) {
                FilterChip(
                    selected = selectedLiftFilter == lift.name,
                    onClick = { onSelectLiftFilter(lift.name) },
                    label = { Text(lift.displayName, fontSize = 12.sp) },
                    modifier = Modifier.testTag("chip_history_lift_${lift.name.lowercase()}")
                )
            }
        }

        // Variation chips (only when the selected lift has more than one variation on record):
        // e.g. "High Bar Squat (6)" vs "SSB Box Squat (1)" — their bar speeds are not comparable.
        val selectedLiftForVariants = runCatching { LiftType.valueOf(selectedLiftFilter) }.getOrNull()
        if (selectedLiftForVariants != null && variantOptions.size > 1) {
            Text(
                text = "Variation",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.testTag("row_history_variant_chips")
            ) {
                for ((variant, count) in variantOptions) {
                    FilterChip(
                        selected = selectedVariantFilter == variant.name,
                        onClick = { onSelectVariantFilter(variant.name) },
                        label = { Text("${variant.fullName} ($count)", fontSize = 12.sp) },
                        modifier = Modifier.testTag("chip_history_variant_${variant.name.lowercase()}")
                    )
                }
                if (showAllVariationsChip) {
                    FilterChip(
                        selected = selectedVariantFilter == "ALL",
                        onClick = { onSelectVariantFilter("ALL") },
                        label = { Text("All ${selectedLiftForVariants.displayName} variations", fontSize = 12.sp) },
                        modifier = Modifier.testTag("chip_history_variant_all")
                    )
                }
            }
        }

        // Date-range chips
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (range in TrendDateRange.entries) {
                FilterChip(
                    selected = selectedDateRange == range,
                    onClick = { onSelectDateRange(range) },
                    label = { Text(range.label, fontSize = 12.sp) },
                    modifier = Modifier.testTag("chip_history_date_${range.name.lowercase()}")
                )
            }
        }

        if (showLoadFilter) {
            Row(
                modifier = Modifier.fillMaxWidth().testTag("row_history_load_filter"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = minLoadText,
                    onValueChange = onMinLoadTextChange,
                    label = { Text("Min (${filterUnits.symbol})", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.weight(1f).testTag("input_history_min_load")
                )
                OutlinedTextField(
                    value = maxLoadText,
                    onValueChange = onMaxLoadTextChange,
                    label = { Text("Max (${filterUnits.symbol})", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.weight(1f).testTag("input_history_max_load")
                )
                OutlinedButton(
                    onClick = onToggleFilterUnits,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_history_load_units")
                ) {
                    Text(filterUnits.symbol.uppercase())
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LongitudinalTrendsHybridSection(
    report: LongitudinalTrendReport,
    coachingReportsBySetId: Map<Long, SetCoachingReportInput> = emptyMap(),
    totalMatchingSetsCount: Int = report.chronologicalSets.size,
    displayUnits: LoadUnits = LoadUnits.LB,
    /**
     * DPT-4: false while the phone does not measure squat depth ([ThresholdConfig.phoneMeasuresSquatDepth]). The
     * depth tile, the depth chart and the depth badge are then not shown: they hold the phone's hip reading.
     */
    showSquatDepth: Boolean = ThresholdConfig.DEFAULTS.phoneMeasuresSquatDepth,
    /** SQ-4 / M_CUE2: false while the phone does not measure squat heels ([ThresholdConfig.phoneMeasuresSquatHeels]). */
    showSquatHeels: Boolean = ThresholdConfig.DEFAULTS.phoneMeasuresSquatHeels,
    onOpenSetReview: (Long) -> Unit
) {
    val setsChrono = report.chronologicalSets
    if (setsChrono.isEmpty()) {
        val zeroRepHint = if (totalMatchingSetsCount > 0) {
            "Found $totalMatchingSetsCount recorded ${if (totalMatchingSetsCount == 1) "clip" else "clips"}, but 0 completed reps were detected in them. Open Set Log to inspect the video or check full-body camera framing."
        } else {
            "No matching sets in this date or weight window yet. Record a set or widen the filters above."
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
            modifier = Modifier.fillMaxWidth().testTag("trends_empty_card")
        ) {
            Text(
                text = zeroRepHint,
                color = Color(0xFFCBD5E1),
                fontSize = 14.sp,
                modifier = Modifier.padding(16.dp)
            )
        }
        return
    }

    var selectedIdx by remember(setsChrono.size, setsChrono.lastOrNull()?.setId) {
        mutableIntStateOf((setsChrono.size - 1).coerceAtLeast(0))
    }
    val inspectedSet = setsChrono.getOrElse(selectedIdx) { setsChrono.last() }

    val distinctLifts = remember(setsChrono) { setsChrono.map { it.liftType }.distinct() }
    val distinctVariants = remember(setsChrono) { setsChrono.map { it.variant }.distinct() }
    val singleLift: LiftType? = report.liftFilter ?: distinctLifts.singleOrNull()
    val singleVariant: LiftVariant? = report.variantFilter ?: distinctVariants.singleOrNull()
    val mixedVariantNames: List<String>? = if (singleLift != null && singleVariant == null) {
        distinctVariants.map { it.fullName }
    } else null
    val scopeLiftTitle = when {
        singleVariant != null -> singleVariant.fullName
        singleLift != null -> "${singleLift.displayName} (all variations)"
        else -> "All Lifts (${distinctLifts.size} exercises)"
    }
    val totalCountedReps = remember(setsChrono) { setsChrono.sumOf { it.countedRepCount } }
    val totalCleanReps = remember(setsChrono) { setsChrono.sumOf { it.cleanRepCount } }
    val skippedZeroRepCount = (totalMatchingSetsCount - setsChrono.size).coerceAtLeast(0)
    val coachingSummary = remember(report, coachingReportsBySetId, showSquatDepth, showSquatHeels) {
        TrendsCoachingSummaryCalculator.buildSummary(
            report,
            coachingReportsBySetId,
            phoneMeasuresSquatDepth = showSquatDepth,
            phoneMeasuresSquatHeels = showSquatHeels
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth().testTag("trends_hybrid_root"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // LAYER 0: Clear Scope Header + Speed Takeaway
        TrendsScopeAndActionCard(
            scopeLiftTitle = scopeLiftTitle,
            singleLift = singleLift,
            mixedVariantNames = mixedVariantNames,
            dateRangeLabel = report.dateRange.label,
            analyzedSetCount = setsChrono.size,
            totalCountedReps = totalCountedReps,
            skippedZeroRepCount = skippedZeroRepCount,
            latestSet = setsChrono.last(),
            report = report
        )

        // LAYER 1: Plain-English KPI Strip (Cue-Free Reps %, True Avg Bar Speed, ROM / Squat Depth)
        FlowRow(
            modifier = Modifier.fillMaxWidth().testTag("trends_kpi_strip"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val topFixCueShort = coachingSummary.focusForNextSet.firstOrNull()?.correctionCue
            val cleanContext = when {
                totalCleanReps == totalCountedReps -> "All $totalCountedReps reps cue-free"
                topFixCueShort != null -> "$totalCleanReps/$totalCountedReps cue-free"
                else -> "$totalCleanReps of $totalCountedReps reps cue-free"
            }
            TrendKpiCard(
                title = "Cue-Free Reps",
                primaryValue = String.format(Locale.US, "%.0f%%", report.overallCleanRepRatePct),
                subLabel = cleanContext,
                accentColor = when {
                    report.overallCleanRepRatePct >= 70.0 -> Color(0xFF00E676)
                    report.overallCleanRepRatePct >= 40.0 -> Color(0xFFFFCA28)
                    else -> Color(0xFFFF8A80)
                },
                modifier = Modifier.weight(1f).testTag("kpi_clean_rep_rate")
            )

            val avgVelDisplay = if (report.meanSetAvgVelocityMpS > 0.0) {
                report.meanSetAvgVelocityMpS
            } else {
                setsChrono.map { it.meanSetVelocityMpS }.average()
            }
            val speedScopeSub = when {
                setsChrono.size == 1 ->
                    String.format(
                        Locale.US,
                        "1st rep %.2f • Last rep %.2f",
                        setsChrono.first().firstRepVelocityMpS,
                        setsChrono.first().lastRepVelocityMpS
                    )
                singleLift != null ->
                    String.format(
                        Locale.US,
                        "Peak %.2f m/s • %.0f%% avg slowdown",
                        report.meanPeakVelocityMpS,
                        report.meanVelocityLossPct
                    )
                else ->
                    String.format(Locale.US, "Across %d sets • Pick a lift above", setsChrono.size)
            }
            TrendKpiCard(
                title = "Avg Bar Speed",
                primaryValue = String.format(Locale.US, "%.2f m/s", avgVelDisplay),
                subLabel = speedScopeSub,
                accentColor = Color(0xFF38BDF8),
                modifier = Modifier.weight(1f).testTag("kpi_best_velocity")
            )

            val sqMeanDepth = report.squatOverallMeanDepthCm
            if (showSquatDepth && sqMeanDepth != null && singleLift == LiftType.BACK_SQUAT) {
                val spread = report.squatOverallDepthStdDevCm ?: 0.0
                TrendKpiCard(
                    title = "Bottom Squat Depth",
                    primaryValue = plainSquatDepthHeadline(sqMeanDepth),
                    subLabel = plainSquatDepthConsistency(spread, totalCountedReps),
                    accentColor = if (sqMeanDepth <= 1.5) Color(0xFF00E676) else Color(0xFFFFB300),
                    modifier = Modifier.weight(1f).testTag("kpi_squat_depth")
                )
            } else {
                val driftSub = if (report.meanBarDriftCm <= 5.0) {
                    String.format(Locale.US, "%.0f cm ROM • Tight path (≤5 cm)", report.meanRomCm)
                } else {
                    String.format(Locale.US, "%.0f cm ROM • Keep bar closer", report.meanRomCm)
                }
                TrendKpiCard(
                    title = "Bar Sway",
                    primaryValue = String.format(Locale.US, "%.1f cm", report.meanBarDriftCm),
                    subLabel = driftSub,
                    accentColor = if (report.meanBarDriftCm <= 5.0) Color(0xFF00E676) else Color(0xFFFFB300),
                    modifier = Modifier.weight(1f).testTag("kpi_bar_drift")
                )
            }
        }

        // LAYER 1A: Aggregated Coaching Summary ("What You Did Well" + "Focus For Next Set")
        TrendsCoachingSummaryCards(
            summary = coachingSummary,
            scopeLiftTitle = scopeLiftTitle
        )

        // LAYER 1B: "Am I getting stronger?" — estimated max, speed at the same weight, personal speed-at-each-RPE
        if (singleVariant != null) {
            StrengthAndEffortTrendCard(
                report = report,
                liftType = singleVariant.liftType,
                exerciseName = singleVariant.fullName
            )
        }

        // LAYER 2A: OVR-Velocity Inspired Rep-by-Rep Speed Chart & 6-Metric VBT Pod Grid
        VbtOvrSetExplorerCard(
            sets = setsChrono,
            displayUnits = displayUnits,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it },
            onOpenSelectedSet = { onOpenSetReview(inspectedSet.setId) }
        )

        // LAYER 2B: Unit-Labeled Forward / Backward Bar Sway (cm) Card
        BarPathDeviationChartCard(
            sets = setsChrono,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it },
            onOpenSet = onOpenSetReview
        )

        // LAYER 2D: Squat Depth Consistency (shown whenever Squat sets have depth measurements)
        val squatSets = setsChrono.filter { it.squatMeanDepthCm != null }
        if (showSquatDepth && squatSets.isNotEmpty()) {
            SquatDepthConsistencyChartCard(squatSets = squatSets)
        }

        // LAYER 3: Properly Aligned Set-by-Set Comparison Table
        ComparativeSetLogTableCard(
            sets = report.reverseChronologicalSets,
            showSquatDepth = showSquatDepth,
            onSelectSet = onOpenSetReview
        )
    }
}

@Composable
private fun TrendsScopeAndActionCard(
    scopeLiftTitle: String,
    singleLift: LiftType?,
    mixedVariantNames: List<String>?,
    dateRangeLabel: String,
    analyzedSetCount: Int,
    totalCountedReps: Int,
    skippedZeroRepCount: Int,
    latestSet: SetVbtAndTechniqueSummary,
    report: LongitudinalTrendReport
) {
    val speedTakeaway = if (analyzedSetCount == 1) {
        String.format(
            Locale.US,
            "Latest set (%s): avg %.2f m/s • 1st rep %.2f • last rep %.2f m/s. %s (%s)",
            shortSetDateWithTime(latestSet.createdAtMs),
            latestSet.meanSetVelocityMpS,
            latestSet.firstRepVelocityMpS,
            latestSet.lastRepVelocityMpS,
            VbtPlainLanguage.slowdownVsFastestSentence(latestSet),
            plainEffortSummary(latestSet)
        )
    } else {
        String.format(
            Locale.US,
            "Across %d sets: avg bar speed %.2f m/s (best %.2f m/s). On average the last rep was %.0f%% slower than the fastest rep of its set.",
            analyzedSetCount,
            report.meanSetAvgVelocityMpS,
            report.meanBestVelocityMpS,
            report.meanVelocityLossPct
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF162231)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("trends_scope_banner")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "$scopeLiftTitle • $dateRangeLabel",
                color = Color(0xFF38BDF8),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            val skippedNote = if (skippedZeroRepCount > 0) {
                " • $skippedZeroRepCount short/0-rep clip${if (skippedZeroRepCount == 1) "" else "s"} excluded"
            } else ""
            Text(
                text = "Based on $analyzedSetCount ${if (analyzedSetCount == 1) "set" else "sets"} ($totalCountedReps completed ${if (totalCountedReps == 1) "rep" else "reps"})$skippedNote",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )
            if (singleLift == null) {
                Text(
                    text = "Tip: Select a single lift above so bar speeds and ROM are compared on the same exercise.",
                    color = Color(0xFFFFCA28),
                    fontSize = 11.sp
                )
            } else if (!mixedVariantNames.isNullOrEmpty()) {
                Text(
                    text = "Mixing ${mixedVariantNames.joinToString(" and ")}. Pick one variation above — bar speeds and depth aren't comparable between them.",
                    color = Color(0xFFFFCA28),
                    fontSize = 11.sp,
                    modifier = Modifier.testTag("trends_mixed_variant_warning")
                )
            }
            Text(
                text = speedTakeaway,
                color = Color(0xFFCBD5E1),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }
    }
}

@Composable
private fun TrendKpiCard(
    title: String,
    primaryValue: String,
    subLabel: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A222D)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "$title: $primaryValue, $subLabel"
        }
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(primaryValue, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                text = subLabel,
                color = accentColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * OVR-Velocity inspired Rep-by-Rep Bar Speed Explorer + 6-Pod VBT Stat Breakdown.
 * Replaces the old unlabeled range-stem graph with clear rep-by-rep m/s bars, fatigue color zones,
 * Peak & Avg velocity, Concentric lift time (s), and Vertical Bar Travel (ROM cm) consistency.
 */
@Composable
private fun VbtOvrSetExplorerCard(
    sets: List<SetVbtAndTechniqueSummary>,
    displayUnits: LoadUnits,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpenSelectedSet: () -> Unit
) {
    val selected = sets.getOrElse(selectedIndex) { sets.last() }
    val reps = selected.repBreakdown
    val maxRepVel = max(0.55, (reps.maxOfOrNull { it.meanVelocityMpS } ?: selected.bestRepVelocityMpS) * 1.15)
    val liftContext = selected.variant.fullName

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_vbt_range_chart")
            .semantics {
                contentDescription = String.format(
                    Locale.US,
                    "Velocity range chart across %d sets. Selected %s set average %.2f meters per second, first rep %.2f, final rep %.2f meters per second, %.0f percent slowdown, %s.",
                    sets.size,
                    selected.variant.fullName,
                    selected.meanSetVelocityMpS,
                    selected.firstRepVelocityMpS,
                    selected.lastRepVelocityMpS,
                    selected.velocityLossPct,
                    plainEffortSummary(selected)
                )
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Rep-by-Rep Bar Speed & VBT Breakdown",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = if (sets.size > 1) {
                        "Tap a set below to inspect every rep's upward speed (m/s), fatigue drop, lift time, and bar travel."
                    } else {
                        "Upward bar speed (m/s) on every rep, plus peak burst speed, lift time, and ROM consistency."
                    },
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp
                )
            }

            // Set selector strip (newest on right, matching chronological progression; latest selected by default)
            if (sets.size >= 2) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    sets.forEachIndexed { idx, s ->
                        val wt = s.load?.let { String.format(Locale.US, " • %.0f%s", it, s.units.symbol) } ?: ""
                        val chipLabel = "${compactSetTimeLabel(s.createdAtMs)}$wt"
                        FilterChip(
                            selected = idx == selectedIndex,
                            onClick = { onSelectIndex(idx) },
                            label = {
                                Text(
                                    text = chipLabel,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier.testTag("chip_vbt_select_set_${s.setId}")
                        )
                    }
                }
            }

            // OVR-style 6-Metric VBT Pod Grid (2 rows x 3 columns)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OvrMetricPod(
                        label = "Avg Speed",
                        value = String.format(Locale.US, "%.2f m/s", selected.meanSetVelocityMpS),
                        sub = plainIntensityZoneShort(selected),
                        valueColor = Color(0xFF38BDF8),
                        modifier = Modifier.weight(1f)
                    )
                    OvrMetricPod(
                        label = "Peak Speed",
                        value = String.format(Locale.US, "%.2f m/s", selected.peakSetVelocityMpS),
                        sub = String.format(Locale.US, "Avg peak %.2f", selected.meanPeakVelocityMpS),
                        valueColor = Color(0xFF00E5FF),
                        modifier = Modifier.weight(1f)
                    )
                    OvrMetricPod(
                        label = "1st → Last",
                        value = String.format(Locale.US, "%.2f→%.2f", selected.firstRepVelocityMpS, selected.lastRepVelocityMpS),
                        sub = String.format(Locale.US, "Best %.2f (R%d)", selected.bestRepVelocityMpS, selected.bestRepIndex.coerceAtLeast(1)),
                        valueColor = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val lossColor = when (selected.fatigueZone) {
                        VbtFatigueZone.POWER_LOW_FATIGUE -> Color(0xFF00E676)
                        VbtFatigueZone.STRENGTH_SWEET_SPOT -> Color(0xFF38BDF8)
                        VbtFatigueZone.HYPERTROPHY_VOLUME -> Color(0xFFFFCA28)
                        VbtFatigueZone.HIGH_FATIGUE_GRIND -> Color(0xFFFF7043)
                    }
                    OvrMetricPod(
                        label = "Slowdown",
                        value = String.format(Locale.US, "%.0f%%", selected.velocityLossPct),
                        sub = "Last vs fastest rep • " + plainFatigueGoalShort(selected.velocityLossPct),
                        valueColor = lossColor,
                        modifier = Modifier.weight(1f)
                    )
                    OvrMetricPod(
                        label = "Lift Time",
                        value = String.format(Locale.US, "%.2fs", selected.meanConcentricSec),
                        sub = String.format(Locale.US, "Final rep %.2fs", selected.lastRepConcentricSec),
                        valueColor = Color(0xFFE2E8F0),
                        modifier = Modifier.weight(1f)
                    )
                    val romConsistent = selected.romRangeSpreadCm <= 6.0
                    OvrMetricPod(
                        label = "Bar Travel",
                        value = String.format(Locale.US, "%.0f cm", selected.meanRomCm),
                        sub = if (selected.countedRepCount <= 1) "1 rep" else String.format(Locale.US, "±%.1f cm spread", selected.romRangeSpreadCm * 0.5),
                        valueColor = if (romConsistent) Color(0xFF00E676) else Color(0xFFFFCA28),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Labeled Rep-by-Rep Vertical Speed Bars (every bar explicitly shows its m/s speed & Rep #)
            if (reps.isNotEmpty()) {
                Surface(
                    color = Color(0xFF131B24),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(126.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            for (r in reps) {
                                val barColor = when {
                                    r.isBestRep -> Color(0xFF00E676)
                                    r.velocityDropFromBestPct <= 10.0 -> Color(0xFF38BDF8)
                                    r.velocityDropFromBestPct <= 20.0 -> Color(0xFFFFCA28)
                                    else -> Color(0xFFFF7043)
                                }
                                val heightFrac = (r.meanVelocityMpS / maxRepVel).toFloat().coerceIn(0.14f, 1.0f)
                                Column(
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Bottom
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%.2f", r.meanVelocityMpS),
                                        color = if (r.isBestRep) Color(0xFF00E676) else Color(0xFFE2E8F0),
                                        fontSize = 10.sp,
                                        fontWeight = if (r.isBestRep) FontWeight.ExtraBold else FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(0.74f)
                                            .height((82f * heightFrac).dp)
                                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                                            .background(barColor)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = if (r.isBestRep) "R${r.repIndex}★" else "R${r.repIndex}",
                                        color = if (r.isBestRep) Color(0xFF00E676) else Color(0xFF94A3B8),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "★ Green = Fastest rep • Blue ≤10%% drop (Power) • Amber 10–20%% (Strength) • Coral >20%% (Fatigue) • %s max-effort floor: %.2f m/s",
                                liftContext,
                                selected.mvtThresholdMpS
                            ),
                            color = Color(0xFF94A3B8),
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Selected Set Actionable Effort Callout + Open Set Button
            Surface(
                color = Color(0xFF111827),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenSelectedSet() }
                    .testTag("trends_vbt_selected_callout")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val loadStr = selected.load?.let { String.format(Locale.US, " • %.0f %s", it, selected.units.symbol) } ?: ""
                        Text(
                            text = "${shortSetDateWithTime(selected.createdAtMs)} • ${selected.variant.fullName} (${selected.countedRepCount} reps)$loadStr",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = "${plainEffortSummary(selected)} — ${actionableVbtAdvice(selected, displayUnits)}",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        text = "View Set →",
                        color = Color(0xFF38BDF8),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun OvrMetricPod(
    label: String,
    value: String,
    sub: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color(0xFF131B24),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                color = Color(0xFF94A3B8),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = value,
                color = valueColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = sub,
                color = Color(0xFFCBD5E1),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * TRENDS-SUMMARY & CUE-8:
 * High-level coaching summary aggregated across all sets of the selected exercise variant,
 * matching the Coach tab's "What You Did Well" (green) and "Focus For Next Set" (blue + green
 * Correction cue pill) visual language.
 */
@Composable
private fun TrendsCoachingSummaryCards(
    summary: TrendsCoachingSummary,
    scopeLiftTitle: String
) {
    if (summary.setCount <= 0) return
    val setWord = if (summary.setCount == 1) "set" else "sets"
    val scopeSub = buildString {
        append("Across ${summary.setCount} $scopeLiftTitle $setWord")
        if (summary.aiReviewedSetCount > 0) {
            append(" • ${summary.aiReviewedSetCount} AI ${if (summary.aiReviewedSetCount == 1) "review" else "reviews"}")
        }
    }

    if (summary.whatYouDidWell.isNotEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF102A22)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("trends_what_went_well_card")
                .semantics { contentDescription = "What you did well across ${summary.setCount} $setWord" }
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "What You Did Well",
                        color = Color(0xFF00E676),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = scopeSub,
                        color = Color(0xFF86EFAC).copy(alpha = 0.78f),
                        fontSize = 11.sp
                    )
                }
                for (pos in summary.whatYouDidWell) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "✓",
                            color = Color(0xFF00E676),
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = pos,
                            color = Color(0xFFE2E8F0),
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF14202E)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_focus_next_set_card")
            .semantics { contentDescription = "Focus for next set across ${summary.setCount} $setWord" }
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Focus For Next Set",
                    color = Color(0xFF38BDF8),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = scopeSub,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp
                )
            }

            if (summary.focusForNextSet.isEmpty()) {
                Text(
                    text = "✓ Strong technique consistency — no recurring form issues detected.",
                    color = Color(0xFFE2E8F0),
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                summary.cleanSetFallbackCue?.let { cue ->
                    Surface(
                        color = Color(0xFF064E3B),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = "Correction cue:",
                                color = Color(0xFF69F0AE),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = cue,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            } else {
                summary.focusForNextSet.forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("trends_focus_item_${idx + 1}"),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(22.dp)
                                .background(Color(0xFF1E3A5F), CircleShape)
                        ) {
                            Text(
                                text = "${idx + 1}",
                                color = Color(0xFF7DD3FC),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.sp
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.title,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                                )
                            }
                            Text(
                                text = item.context,
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp
                            )
                            Surface(
                                color = Color(0xFF064E3B),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "Correction cue:",
                                        color = Color(0xFF69F0AE),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = item.correctionCue,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unit-labeled Forward / Backward Bar Sway (cm) card:
 * Displays explicit cm scale markers (0 cm, 5 cm target, 10 cm) and each set's exact sway in cm.
 */
@Composable
private fun BarPathDeviationChartCard(
    sets: List<SetVbtAndTechniqueSummary>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpenSet: (Long) -> Unit
) {
    val scaleMaxCm = max(10.0, (sets.maxOfOrNull { it.meanBarDeviationCm } ?: 5.0) + 1.5)
    val targetLineFraction = (5.0 / scaleMaxCm).toFloat().coerceIn(0.2f, 0.85f)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_bar_drift_chart")
            .semantics {
                contentDescription = "Forward and backward bar sway in centimeters across ${sets.size} sets"
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Forward / Backward Bar Sway (cm)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "How far the bar strayed from a tight vertical path. Goal: 0–5.0 cm (green zone).",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )

            // Explicit cm scale legend header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("0 cm (Vertical)", color = Color(0xFF00E676), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text("5.0 cm Goal", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text(String.format(Locale.US, "%.0f cm", scaleMaxCm), color = Color(0xFFFF8A80), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }

            sets.asReversed().take(6).forEach { s ->
                val chronoIdx = sets.indexOfFirst { it.setId == s.setId }.coerceAtLeast(0)
                val cm = s.meanBarDeviationCm
                val fillFrac = (cm / scaleMaxCm).toFloat().coerceIn(0.04f, 1.0f)
                val barColor = when {
                    cm <= 5.0 -> Color(0xFF00E676)
                    cm <= 7.5 -> Color(0xFFFFCA28)
                    else -> Color(0xFFFF7043)
                }
                val statusWord = when {
                    cm <= 3.5 -> "Tight"
                    cm <= 5.0 -> "On target"
                    else -> "Drifted"
                }
                val wtStr = s.load?.let { String.format(Locale.US, " • %.0f %s", it, s.units.symbol) } ?: ""

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (chronoIdx == selectedIndex) Color(0xFF142030) else Color.Transparent)
                        .clickable {
                            onSelectIndex(chronoIdx)
                            onOpenSet(s.setId)
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${shortSetDateWithTime(s.createdAtMs)}$wtStr",
                            color = Color(0xFFE2E8F0),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f cm • %s", cm, statusWord),
                            color = barColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                    ) {
                        // Track background + subtle green 0..5 cm goal zone
                        drawRect(color = Color(0xFF0F172A), size = size)
                        drawRect(
                            color = Color(0x2200E676),
                            topLeft = Offset.Zero,
                            size = Size(size.width * targetLineFraction, size.height)
                        )
                        // Actual sway bar in cm
                        drawRect(
                            color = barColor,
                            topLeft = Offset.Zero,
                            size = Size(size.width * fillFrac, size.height)
                        )
                        // 5.0 cm target tick line
                        val targetX = size.width * targetLineFraction
                        drawLine(
                            color = Color.White.copy(alpha = 0.7f),
                            start = Offset(targetX, 0f),
                            end = Offset(targetX, size.height),
                            strokeWidth = 1.5.dp.toPx()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SquatDepthConsistencyChartCard(
    squatSets: List<SetVbtAndTechniqueSummary>
) {
    val minDepth = minOf(-8.0, squatSets.minOf { it.squatMinDepthCm ?: -4.0 } - 2.0)
    val maxDepth = maxOf(6.0, squatSets.maxOf { it.squatMaxDepthCm ?: 2.0 } + 2.0)
    val latestSq = squatSets.last()
    val latestMean = latestSq.squatMeanDepthCm ?: 0.0
    val latestSpread = latestSq.squatDepthStdDevCm ?: 0.0

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_squat_depth_chart")
            .semantics {
                contentDescription = "Squat depth consistency chart across ${squatSets.size} squat sets. Latest set ${plainSquatDepthHeadline(latestMean)}."
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Squat Bottom Depth vs. Parallel (cm)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Dashed green line = Parallel (0 cm, hip level with knee) • Below line = Below parallel • Above line = High",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
            ) {
                val padY = 12f
                val h = (size.height - padY * 2f).coerceAtLeast(10f)
                fun yForDepth(cm: Double): Float {
                    val norm = ((cm - minDepth) / (maxDepth - minDepth)).coerceIn(0.0, 1.0)
                    return padY + ((1.0 - norm) * h).toFloat()
                }

                val parallelY = yForDepth(0.0)
                drawRect(
                    color = Color(0x1800E676),
                    topLeft = Offset(0f, parallelY),
                    size = Size(size.width, (size.height - parallelY).coerceAtLeast(2f))
                )
                drawLine(
                    color = Color(0xFF00E676),
                    start = Offset(0f, parallelY),
                    end = Offset(size.width, parallelY),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                )

                val slotW = size.width / squatSets.size.coerceAtLeast(1)
                squatSets.forEachIndexed { idx, s ->
                    val cx = slotW * (idx + 0.5f)
                    val meanCm = s.squatMeanDepthCm ?: 0.0
                    val minCm = s.squatMinDepthCm ?: meanCm
                    val maxCm = s.squatMaxDepthCm ?: meanCm
                    drawLine(
                        color = Color(0xFF94A3B8),
                        start = Offset(cx, yForDepth(maxCm)),
                        end = Offset(cx, yForDepth(minCm)),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawCircle(
                        color = if (meanCm <= 1.5) Color(0xFF00E676) else Color(0xFFFFB300),
                        radius = 5.5.dp.toPx(),
                        center = Offset(cx, yForDepth(meanCm))
                    )
                }
            }
            Text(
                text = "Latest squat set: ${plainSquatDepthHeadline(latestMean)} • ${plainSquatDepthConsistency(latestSpread, latestSq.countedRepCount)}",
                color = Color(0xFFCBD5E1),
                fontSize = 11.sp
            )
        }
    }
}

/**
 * Crisp, properly aligned Set-by-Set Comparison table:
 * Uses fixed Dp column widths inside a horizontal scroll container with single-line cells so columns
 * never wrap, collide, or misalign on narrow screens or large font scales.
 */
@Composable
private fun ComparativeSetLogTableCard(
    sets: List<SetVbtAndTechniqueSummary>,
    showSquatDepth: Boolean,
    onSelectSet: (Long) -> Unit
) {
    val horizScroll = rememberScrollState()

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A222D)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("trends_set_comparison_table")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Set-by-Set Comparison",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = "Swipe ↔ for more",
                    color = Color(0xFF94A3B8),
                    fontSize = 10.sp
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(horizScroll)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TableHeaderCell("Set / Weight", width = 132.dp, align = TextAlign.Start)
                    TableHeaderCell("Avg", width = 66.dp)
                    TableHeaderCell("1st → Last", width = 98.dp)
                    TableHeaderCell("Slowdown", width = 74.dp)
                    TableHeaderCell("Peak", width = 64.dp)
                    TableHeaderCell("ROM", width = 62.dp)
                    TableHeaderCell(if (showSquatDepth) "Sway / Depth" else "Sway", width = 88.dp)
                    TableHeaderCell("Cue-Free", width = 68.dp)
                }
                HorizontalDivider(color = Color(0xFF2D3748), modifier = Modifier.width(652.dp))

                sets.forEach { s ->
                    val loadSuffix = s.load?.let { String.format(Locale.US, " • %.0f%s", it, s.units.symbol) } ?: ""
                    val sqDepthCm = s.squatMeanDepthCm
                    val techMetric = if (showSquatDepth && s.liftType == LiftType.BACK_SQUAT && sqDepthCm != null) {
                        compactSquatDepthBadge(sqDepthCm)
                    } else {
                        String.format(Locale.US, "%.1f cm", s.meanBarDeviationCm)
                    }
                    Row(
                        modifier = Modifier
                            .width(652.dp)
                            .heightIn(min = 48.dp)
                            .clickable { onSelectSet(s.setId) }
                            .padding(vertical = 6.dp)
                            .testTag("trends_table_row_${s.setId}")
                            .semantics(mergeDescendants = true) {
                                contentDescription = String.format(
                                    Locale.US,
                                    "%s %s, %d of %d cue-free reps, average %.2f, first %.2f to last %.2f meters per second, %.0f percent slowdown",
                                    s.variant.fullName,
                                    shortSetDate(s.createdAtMs),
                                    s.cleanRepCount,
                                    s.countedRepCount,
                                    s.meanSetVelocityMpS,
                                    s.firstRepVelocityMpS,
                                    s.lastRepVelocityMpS,
                                    s.velocityLossPct
                                )
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.width(132.dp).padding(end = 6.dp)) {
                            Text(
                                text = "${compactSetTimeLabel(s.createdAtMs)}$loadSuffix",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${s.variant.fullName} • ${s.countedRepCount} reps",
                                color = Color(0xFF94A3B8),
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TableValueCell(
                            text = String.format(Locale.US, "%.2f", s.meanSetVelocityMpS),
                            width = 66.dp,
                            color = Color.White,
                            bold = true
                        )
                        TableValueCell(
                            text = String.format(Locale.US, "%.2f→%.2f", s.firstRepVelocityMpS, s.lastRepVelocityMpS),
                            width = 98.dp,
                            color = Color(0xFF38BDF8),
                            bold = true
                        )
                        TableValueCell(
                            text = String.format(Locale.US, "%.0f%%", s.velocityLossPct),
                            width = 74.dp,
                            color = if (s.velocityLossPct > 25.0) Color(0xFFFFB300) else Color(0xFFE2E8F0)
                        )
                        TableValueCell(
                            text = String.format(Locale.US, "%.2f", s.peakSetVelocityMpS),
                            width = 64.dp,
                            color = Color(0xFFCBD5E1)
                        )
                        TableValueCell(
                            text = String.format(Locale.US, "%.0f cm", s.meanRomCm),
                            width = 62.dp,
                            color = Color(0xFFCBD5E1)
                        )
                        TableValueCell(
                            text = techMetric,
                            width = 88.dp,
                            color = Color(0xFFE2E8F0)
                        )
                        TableValueCell(
                            text = "${s.cleanRepCount}/${s.countedRepCount}",
                            width = 68.dp,
                            color = when {
                                s.cleanRepCount == s.countedRepCount -> Color(0xFF00E676)
                                s.cleanRepCount > 0 -> Color(0xFFFFCA28)
                                else -> Color(0xFFFF8A80)
                            },
                            bold = true
                        )
                    }
                    HorizontalDivider(color = Color(0xFF1F2937), modifier = Modifier.width(652.dp))
                }
            }
            Text(
                text = "Speeds in m/s. Slowdown = how much slower the last rep was than the fastest rep of that set.",
                color = Color(0xFF94A3B8),
                fontSize = 10.sp,
                modifier = Modifier.testTag("trends_table_legend")
            )
        }
    }
}

@Composable
private fun TableHeaderCell(
    text: String,
    width: androidx.compose.ui.unit.Dp,
    align: TextAlign = TextAlign.End
) {
    Text(
        text = text,
        color = Color(0xFF94A3B8),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        textAlign = align,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(width).padding(horizontal = 4.dp)
    )
}

@Composable
private fun TableValueCell(
    text: String,
    width: androidx.compose.ui.unit.Dp,
    color: Color,
    bold: Boolean = false,
    align: TextAlign = TextAlign.End
) {
    Text(
        text = text,
        color = color,
        fontSize = 12.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        textAlign = align,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(width).padding(horizontal = 4.dp)
    )
}

/**
 * Post-Set Review -> Reps Tab VBT Summary Card + OVR Rep-by-Rep Velocity & ROM Table.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetReviewVbtSummaryAndTable(
    summary: SetVbtAndTechniqueSummary
) {
    if (summary.countedRepCount == 0) return
    var showRepTable by rememberSaveable { mutableStateOf(true) }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF16202C)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("review_vbt_summary_card")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Bar Speed & Effort • ${plainEffortSummary(summary)}",
                        color = Color(0xFF38BDF8),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Avg %.2f m/s • 1st rep %.2f • Last rep %.2f m/s • %.0f cm ROM\n%s",
                            summary.meanSetVelocityMpS,
                            summary.firstRepVelocityMpS,
                            summary.lastRepVelocityMpS,
                            summary.meanRomCm,
                            VbtPlainLanguage.slowdownVsFastestSentence(summary)
                        ),
                        color = Color(0xFFE2E8F0),
                        fontSize = 11.sp
                    )
                }
                FilterChip(
                    selected = showRepTable,
                    onClick = { showRepTable = !showRepTable },
                    label = { Text(if (showRepTable) "Hide ▴" else "Speeds ▾", fontSize = 11.sp) },
                    modifier = Modifier.padding(start = 6.dp).testTag("chip_toggle_vbt_rep_table")
                )
            }

            if (showRepTable) {
                HorizontalDivider(color = Color(0xFF283546))

                // Each row is one rep, so "average" here is within that rep (the set average is in the line above)
                Text(
                    text = VbtPlainLanguage.REP_TABLE_EXPLAINER,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.testTag("vbt_rep_table_explainer")
                )

                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("Rep", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.7f), maxLines = 1, softWrap = false)
                    Text("Speed m/s", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.95f), maxLines = 1, softWrap = false)
                    Text("vs best", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f), maxLines = 1, softWrap = false)
                    Text("ROM", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f), maxLines = 1, softWrap = false)
                    Text("Up Time", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.85f), maxLines = 1, softWrap = false)
                }

                for (r in summary.repBreakdown) {
                    val badge = if (r.isBestRep) "★" else ""
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("vbt_rep_row_${r.repIndex}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "R${r.repIndex}$badge",
                            color = if (r.isBestRep) Color(0xFF00E676) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (r.isBestRep) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.7f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", r.meanVelocityMpS),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.95f)
                        )
                        Text(
                            text = if (r.velocityDropFromBestPct < 0.5) "Best" else String.format(Locale.US, "-%.0f%%", r.velocityDropFromBestPct),
                            color = when {
                                r.velocityDropFromBestPct < 0.5 -> Color(0xFF00E676)
                                r.velocityDropFromBestPct > 20.0 -> Color(0xFFFFB300)
                                else -> Color(0xFF94A3B8)
                            },
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.8f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.0fcm", r.romCm),
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.8f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fs", r.concentricSec),
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.85f)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Trends & VBT with "All Lifts": one card per lift VARIATION (never mixed — e.g. SSB Box Squat and High Bar Squat
 * bar speeds aren't comparable). Tap a card to open that variation's trends.
 */
@Composable
fun TrendsVariantOverview(
    reports: List<LongitudinalTrendReport>,
    totalMatchingSetsCount: Int,
    onSelectVariant: (LiftVariant) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("trends_variant_overview"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Pick an exercise to see its trends. Each variation is tracked on its own because bar speeds differ between them.",
            color = Color(0xFF94A3B8),
            fontSize = 12.sp
        )
        if (reports.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)), modifier = Modifier.fillMaxWidth().testTag("trends_empty_card")) {
                Text(
                    text = if (totalMatchingSetsCount > 0) {
                        "Found $totalMatchingSetsCount recorded clips, but no completed reps were detected in them."
                    } else {
                        "No matching sets in this date or weight window yet. Record a set or widen the filters above."
                    },
                    color = Color(0xFFCBD5E1),
                    fontSize = 14.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        for (r in reports) {
            val variant = r.variantFilter ?: continue
            val latest = r.chronologicalSets.lastOrNull() ?: continue
            val sets = r.chronologicalSets.size
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectVariant(variant) }
                    .testTag("trends_variant_card_${variant.name.lowercase()}")
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(variant.fullName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            "$sets ${if (sets == 1) "set" else "sets"} • last ${shortSetDate(latest.createdAtMs)}",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
                        Text(
                            text = buildString {
                                append(String.format(Locale.US, "Latest avg speed %.2f m/s", latest.meanSetVelocityMpS))
                                r.e1rmTrend.lastOrNull()?.let { append(" • Est. max ${StrengthEstimator.formatRange(it.estimate)}") }
                            },
                            color = Color(0xFF38BDF8),
                            fontSize = 12.sp
                        )
                        val topFault = r.topRecurringFaults.firstOrNull()
                        val topCue = topFault?.let { FaultDisplayNames.directionalCueFor(it.faultId, null, null) }
                        Text(
                            text = String.format(Locale.US, "%.0f%% cue-free reps", r.overallCleanRepRatePct),
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp
                        )
                        if (topCue != null) {
                            Text(
                                text = "Correction cue: $topCue",
                                color = Color(0xFF69F0AE),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Text("›", color = Color(0xFF64748B), fontSize = 22.sp, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
fun OptionalPostSetWeightChipRow(
    timestampLabel: String = "",
    currentLoad: Double?,
    currentUnits: String,
    onSaveLoad: (Double?, LoadUnits) -> Unit,
    defaultUnits: LoadUnits = LoadUnits.LB,
    editRequestNonce: Int = 0,
    rpeChipLabel: String? = null,
    onRpeChipClick: () -> Unit = {}
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(editRequestNonce) {
        if (editRequestNonce > 0) editing = true
    }
    var textVal by rememberSaveable(currentLoad) {
        mutableStateOf(currentLoad?.let { if (abs(it - it.roundToInt()) < 0.05) "${it.roundToInt()}" else "$it" } ?: "")
    }
    // A set with no weight yet uses the lifter's default units (lb unless they picked kg)
    var selectedUnits by rememberSaveable(currentUnits, currentLoad == null, defaultUnits) {
        mutableStateOf(
            when {
                currentLoad == null -> defaultUnits
                currentUnits.equals("lb", ignoreCase = true) -> LoadUnits.LB
                else -> LoadUnits.KG
            }
        )
    }
    val focusManager = LocalFocusManager.current

    if (!editing) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (timestampLabel.isNotBlank()) {
                Text(
                    text = timestampLabel,
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp).testTag("review_timestamp_header")
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (rpeChipLabel != null) {
                Surface(
                    color = if (rpeChipLabel.startsWith("+")) Color(0xFF1E293B) else Color(0xFF064E3B),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .clickable { onRpeChipClick() }
                        .testTag("chip_post_set_rpe")
                ) {
                    Text(
                        text = rpeChipLabel,
                        color = if (rpeChipLabel.startsWith("+")) Color(0xFF38BDF8) else Color(0xFF69F0AE),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Surface(
                color = if (currentLoad != null) Color(0xFF064E3B) else Color(0xFF1E293B),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .clickable { editing = true }
                    .testTag("chip_post_set_log_weight")
            ) {
                val lbl = currentLoad?.let {
                    String.format(Locale.US, "%.0f %s ✎", it, selectedUnits.symbol)
                } ?: "+ Add Weight"
                Text(
                    text = lbl,
                    color = if (currentLoad != null) Color(0xFF69F0AE) else Color(0xFF38BDF8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = textVal,
                    onValueChange = { textVal = it },
                    label = { Text("Weight (${selectedUnits.symbol})", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.weight(1f).testTag("input_post_set_weight")
                )
                OutlinedButton(
                    onClick = {
                        selectedUnits = if (selectedUnits == LoadUnits.KG) LoadUnits.LB else LoadUnits.KG
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_post_set_weight_unit")
                ) {
                    Text(selectedUnits.symbol.uppercase(), fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = {
                        focusManager.clearFocus()
                        onSaveLoad(textVal.trim().toDoubleOrNull(), selectedUnits)
                        editing = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("btn_save_post_set_weight")
                ) {
                    Text("Save", fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val emptyBarVal = if (selectedUnits == LoadUnits.LB) "45" else "20"
                TextButton(
                    onClick = {
                        focusManager.clearFocus()
                        onSaveLoad(emptyBarVal.toDouble(), selectedUnits)
                        editing = false
                    }
                ) {
                    Text("Empty Bar ($emptyBarVal ${selectedUnits.symbol})", color = Color(0xFF38BDF8), fontSize = 11.sp)
                }
                if (currentLoad != null) {
                    TextButton(
                        onClick = {
                            focusManager.clearFocus()
                            textVal = ""
                            onSaveLoad(null, selectedUnits)
                            editing = false
                        }
                    ) {
                        Text("Clear Weight", color = Color(0xFFFF8A80), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

private fun plainIntensityZoneShort(summary: SetVbtAndTechniqueSummary): String = when {
    summary.meanSetVelocityMpS >= 0.75 -> "Explosive speed"
    summary.meanSetVelocityMpS >= 0.50 -> "Strength-speed"
    summary.meanSetVelocityMpS >= 0.30 -> "Heavy strength"
    else -> "Max-effort grind"
}

private fun plainFatigueGoalShort(lossPct: Double): String = when {
    lossPct < 10.0 -> "Power (<10%)"
    lossPct <= 20.0 -> "Strength (10–20%)"
    lossPct <= 35.0 -> "Volume (20–35%)"
    else -> "High fatigue (>35%)"
}

private fun actionableVbtAdvice(summary: SetVbtAndTechniqueSummary, displayUnits: LoadUnits): String =
    VbtPlainLanguage.effortAdvice(summary, displayUnits)?.let { "${it.headline}. ${it.detail}" }
        ?: "Normal working-set slowdown."


private fun plainSquatDepthHeadline(depthRelKneeCm: Double): String {
    val cm = abs(depthRelKneeCm).roundToInt()
    return when {
        depthRelKneeCm <= -1.5 -> "$cm cm below parallel"
        depthRelKneeCm <= 1.5 -> "At parallel"
        else -> "$cm cm high"
    }
}

private fun compactSquatDepthBadge(depthRelKneeCm: Double): String {
    val cm = abs(depthRelKneeCm).roundToInt()
    return when {
        depthRelKneeCm <= -1.5 -> "${cm}cm deep"
        depthRelKneeCm <= 1.5 -> "Parallel"
        else -> "${cm}cm high"
    }
}

private fun plainSquatDepthConsistency(stdDevCm: Double, repCount: Int): String = when {
    repCount <= 1 -> "Single rep measured"
    stdDevCm <= 2.5 -> "Consistent depth rep-to-rep"
    else -> "Varied ~${(stdDevCm * 2.0).roundToInt().coerceAtLeast(3)} cm between reps"
}

/**
 * Effort wording from the within-set slowdown only. Numeric reps-in-reserve / RPE are shown only once the lifter's
 * own ratings calibrate them (PersonalRpeCalibrator) — generic speed-to-RIR guesses are not shown (CUE-7).
 */
private fun plainEffortSummary(summary: SetVbtAndTechniqueSummary): String =
    if (summary.countedRepCount < 2) {
        "Single rep"
    } else {
        String.format(
            Locale.US,
            "%s (%.0f%% slowdown)",
            VbtPlainLanguage.fatigueLabel(summary.velocityLossPct, summary.liftType),
            summary.velocityLossPct
        )
    }

private fun shortSetDate(epochMs: Long): String =
    runCatching { SimpleDateFormat("MMM d", Locale.US).format(Date(epochMs)) }.getOrDefault("")

private fun compactSetTimeLabel(epochMs: Long): String =
    runCatching { SimpleDateFormat("MMM d, h:mma", Locale.US).format(Date(epochMs)).lowercase(Locale.US).replaceFirstChar { it.uppercase() } }
        .getOrDefault("")

private fun shortSetDateWithTime(epochMs: Long): String =
    runCatching { SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(epochMs)) }.getOrDefault("")
