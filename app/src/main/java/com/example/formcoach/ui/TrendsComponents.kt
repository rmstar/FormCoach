package com.example.formcoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.trends.LongitudinalTrendReport
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.VbtFatigueZone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * PRD Section 11 (History & Trends), Appendix D (VBT) & NFR-9 (Accessibility):
 * User-friendly 3-Layer Hybrid Presentation:
 *   Layer 0 — Scope Header & Actionable Next-Set Coaching Focus
 *   Layer 1 — Context-Labeled, Jargon-Free KPI Cards
 *   Layer 2 — Interactive Bar-Speed, Form-Quality, Bar-Sway & Squat-Depth Charts
 *   Layer 3 — Scannable Set & Rep Comparison Tables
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
    onToggleFilterUnits: () -> Unit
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
    totalMatchingSetsCount: Int = report.chronologicalSets.size,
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
    val singleLift: LiftType? = report.liftFilter ?: distinctLifts.singleOrNull()
    val scopeLiftTitle = singleLift?.displayName ?: "All Lifts (${distinctLifts.size} exercises)"
    val totalCountedReps = remember(setsChrono) { setsChrono.sumOf { it.countedRepCount } }
    val totalCleanReps = remember(setsChrono) { setsChrono.sumOf { it.cleanRepCount } }
    val skippedZeroRepCount = (totalMatchingSetsCount - setsChrono.size).coerceAtLeast(0)

    Column(
        modifier = Modifier.fillMaxWidth().testTag("trends_hybrid_root"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // LAYER 0: Clear Scope Header + Plain-English Actionable Next-Set Takeaway
        TrendsScopeAndActionCard(
            scopeLiftTitle = scopeLiftTitle,
            singleLift = singleLift,
            dateRangeLabel = report.dateRange.label,
            analyzedSetCount = setsChrono.size,
            totalCountedReps = totalCountedReps,
            skippedZeroRepCount = skippedZeroRepCount,
            latestSet = setsChrono.last(),
            report = report
        )

        // LAYER 1: Context-Labeled, Jargon-Free KPI Cards
        FlowRow(
            modifier = Modifier.fillMaxWidth().testTag("trends_kpi_strip"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val delta = report.cleanRepRateDeltaPct
            val cleanContext = if (delta != null) {
                String.format(Locale.US, "%d/%d reps • %s%.0f%% vs earlier", totalCleanReps, totalCountedReps, if (delta >= 0) "+" else "", delta)
            } else {
                "$totalCleanReps of $totalCountedReps reps fault-free"
            }
            TrendKpiCard(
                title = "Form Consistency",
                primaryValue = String.format(Locale.US, "%.0f%%", report.overallCleanRepRatePct),
                subLabel = cleanContext,
                accentColor = when {
                    report.overallCleanRepRatePct >= 75.0 -> Color(0xFF00E676)
                    report.overallCleanRepRatePct >= 40.0 -> Color(0xFFFFCA28)
                    else -> Color(0xFFFF8A80)
                },
                modifier = Modifier.weight(1f).testTag("kpi_clean_rep_rate")
            )

            val speedScopeSub = when {
                setsChrono.size == 1 ->
                    String.format(Locale.US, "1 set • %.0f%% slowdown by end", setsChrono.first().velocityLossPct)
                singleLift != null ->
                    String.format(Locale.US, "Avg of %d sets • %.0f%% slowdown", setsChrono.size, report.meanVelocityLossPct)
                else ->
                    String.format(Locale.US, "Across %d sets • Pick a lift above", setsChrono.size)
            }
            TrendKpiCard(
                title = if (setsChrono.size == 1) "Fastest Rep Speed" else "Avg Best Rep Speed",
                primaryValue = String.format(Locale.US, "%.2f m/s", report.meanBestVelocityMpS),
                subLabel = speedScopeSub,
                accentColor = Color(0xFF38BDF8),
                modifier = Modifier.weight(1f).testTag("kpi_best_velocity")
            )

            val sqMeanDepth = report.squatOverallMeanDepthCm
            if (sqMeanDepth != null && singleLift == LiftType.BACK_SQUAT) {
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
                    "Balanced path (goal ≤ 5 cm)"
                } else {
                    "Keep bar closer over mid-foot"
                }
                TrendKpiCard(
                    title = "Bar Path Sway",
                    primaryValue = String.format(Locale.US, "%.1f cm", report.meanBarDriftCm),
                    subLabel = driftSub,
                    accentColor = if (report.meanBarDriftCm <= 5.0) Color(0xFF00E676) else Color(0xFFFFB300),
                    modifier = Modifier.weight(1f).testTag("kpi_bar_drift")
                )
            }
        }

        // LAYER 2A: Interactive Bar Speed & Fatigue Range Chart
        VbtRangeStemChartCard(
            sets = setsChrono,
            singleLift = singleLift,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it },
            onOpenSelectedSet = { onOpenSetReview(inspectedSet.setId) }
        )

        // LAYER 2B: Form Quality per Set + Actionable Top Fixes
        FaultFrequencyStackedCard(
            sets = setsChrono,
            topRecurringFaults = report.topRecurringFaults,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it }
        )

        // LAYER 2C: Forward / Backward Bar Sway Over Time
        BarPathDeviationChartCard(
            sets = setsChrono,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it }
        )

        // LAYER 2D: Squat Depth Consistency (shown whenever Squat sets have depth measurements)
        val squatSets = setsChrono.filter { it.squatMeanDepthCm != null }
        if (squatSets.isNotEmpty()) {
            SquatDepthConsistencyChartCard(squatSets = squatSets)
        }

        // LAYER 3: Set-by-Set Comparison Table
        ComparativeSetLogTableCard(
            sets = report.reverseChronologicalSets,
            onSelectSet = onOpenSetReview
        )
    }
}

@Composable
private fun TrendsScopeAndActionCard(
    scopeLiftTitle: String,
    singleLift: LiftType?,
    dateRangeLabel: String,
    analyzedSetCount: Int,
    totalCountedReps: Int,
    skippedZeroRepCount: Int,
    latestSet: SetVbtAndTechniqueSummary,
    report: LongitudinalTrendReport
) {
    val topFault = report.topRecurringFaults.firstOrNull()
    val focusHeadline: String
    val focusCue: String
    if (topFault != null) {
        focusHeadline = "Top focus: ${topFault.displayTitle} (${topFault.affectedRepCount} of $totalCountedReps reps)"
        focusCue = "Next-set cue: \"${FaultDisplayNames.directionalCueFor(topFault.faultId, null, topFault.displayTitle)}\""
    } else {
        focusHeadline = "Strong technique consistency across all $totalCountedReps reps"
        focusCue = "Next-set cue: Keep the same controlled setup, steady brace, and tall lockout."
    }

    val speedTakeaway = if (analyzedSetCount == 1) {
        String.format(
            Locale.US,
            "Latest set (%s): fastest rep %.2f m/s → final rep %.2f m/s (%s).",
            shortSetDateWithTime(latestSet.createdAtMs),
            latestSet.bestRepVelocityMpS,
            latestSet.lastRepVelocityMpS,
            plainEffortSummary(latestSet)
        )
    } else {
        String.format(
            Locale.US,
            "Speed across %d sets: best reps averaged %.2f m/s with %.0f%% average slowdown by the final rep.",
            analyzedSetCount,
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
                " • $skippedZeroRepCount clip${if (skippedZeroRepCount == 1) "" else "s"} with 0 detected reps excluded"
            } else ""
            Text(
                text = "Based on $analyzedSetCount ${if (analyzedSetCount == 1) "set" else "sets"} ($totalCountedReps completed ${if (totalCountedReps == 1) "rep" else "reps"})$skippedNote",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )
            if (singleLift == null) {
                Text(
                    text = "Tip: Select a single lift above so bar speeds are compared on the same exercise.",
                    color = Color(0xFFFFCA28),
                    fontSize = 11.sp
                )
            }

            Surface(
                color = Color(0xFF0F172A),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().testTag("trends_actionable_focus_card")
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = focusHeadline,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = focusCue,
                        color = Color(0xFF69F0AE),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = speedTakeaway,
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.sp
                    )
                }
            }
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
            Text(subLabel, color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun VbtRangeStemChartCard(
    sets: List<SetVbtAndTechniqueSummary>,
    singleLift: LiftType?,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpenSelectedSet: () -> Unit
) {
    val selected = sets.getOrElse(selectedIndex) { sets.last() }
    val mvtFloor = selected.mvtThresholdMpS
    val maxVel = max(0.85, sets.maxOf { it.bestRepVelocityMpS } + 0.08)
    val minVel = 0.0
    val liftContext = singleLift?.displayName ?: selected.liftType.displayName

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_vbt_range_chart")
            .semantics {
                contentDescription = String.format(
                    Locale.US,
                    "Velocity range chart across %d sets. Selected %s set fastest rep %.2f meters per second, final rep %.2f meters per second, %.0f percent slowdown, %s.",
                    sets.size,
                    selected.liftType.displayName,
                    selected.bestRepVelocityMpS,
                    selected.lastRepVelocityMpS,
                    selected.velocityLossPct,
                    plainEffortSummary(selected)
                )
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Bar Speed per Set — Fastest vs. Final Rep",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Green dot = Fastest rep • Cyan bar = Set average • Bottom dot = Final rep • Red dashed line = Max-effort grind speed for $liftContext (${String.format(Locale.US, "%.2f", mvtFloor)} m/s)",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(155.dp)
                    .pointerInput(sets.size) {
                        detectTapGestures { offset ->
                            if (sets.isNotEmpty() && size.width > 0) {
                                val slotW = size.width.toFloat() / sets.size
                                val idx = (offset.x / slotW).toInt().coerceIn(0, sets.lastIndex)
                                onSelectIndex(idx)
                            }
                        }
                    }
            ) {
                val padTop = 14f
                val padBottom = 18f
                val h = (size.height - padTop - padBottom).coerceAtLeast(10f)
                fun yForVel(v: Double): Float {
                    val norm = ((v - minVel) / (maxVel - minVel)).coerceIn(0.0, 1.0)
                    return padTop + ((1.0 - norm) * h).toFloat()
                }

                for (g in listOf(0.30, 0.50, 0.75)) {
                    if (g < maxVel) {
                        val gy = yForVel(g)
                        drawLine(
                            color = Color(0xFF2D3748),
                            start = Offset(0f, gy),
                            end = Offset(size.width, gy),
                            strokeWidth = 1.dp.toPx()
                        )
                    }
                }

                // Dashed max-effort grind floor
                val mvtY = yForVel(mvtFloor)
                drawLine(
                    color = Color(0xFFFF5252),
                    start = Offset(0f, mvtY),
                    end = Offset(size.width, mvtY),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                )

                val slotW = size.width / sets.size.coerceAtLeast(1)
                sets.forEachIndexed { idx, s ->
                    val cx = slotW * (idx + 0.5f)
                    val topY = yForVel(s.bestRepVelocityMpS)
                    val meanY = yForVel(s.meanSetVelocityMpS)
                    val botY = yForVel(s.lastRepVelocityMpS)

                    if (idx == selectedIndex) {
                        drawRoundRect(
                            color = Color(0x2838BDF8),
                            topLeft = Offset(cx - slotW * 0.38f, 4f),
                            size = Size(slotW * 0.76f, size.height - 8f),
                            cornerRadius = CornerRadius(10f, 10f)
                        )
                    }

                    val stemColor = when (s.fatigueZone) {
                        VbtFatigueZone.HIGH_FATIGUE_GRIND -> Color(0xFFFF7043)
                        VbtFatigueZone.HYPERTROPHY_VOLUME -> Color(0xFFFFCA28)
                        else -> Color(0xFF38BDF8)
                    }
                    drawLine(
                        color = stemColor,
                        start = Offset(cx, topY),
                        end = Offset(cx, botY),
                        strokeWidth = 4.dp.toPx(),
                        cap = StrokeCap.Round
                    )

                    drawLine(
                        color = Color(0xFF00E5FF),
                        start = Offset(cx - 7.dp.toPx(), meanY),
                        end = Offset(cx + 7.dp.toPx(), meanY),
                        strokeWidth = 2.5.dp.toPx()
                    )

                    drawCircle(color = Color(0xFF00E676), radius = 5.5.dp.toPx(), center = Offset(cx, topY))

                    val lastDotColor = if (s.mvtReserveMpS <= 0.06) Color(0xFFFF5252) else Color(0xFFFFCA28)
                    drawCircle(color = lastDotColor, radius = 5.dp.toPx(), center = Offset(cx, botY))
                }
            }

            // Selected Set Plain-English Callout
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
                            text = "${shortSetDateWithTime(selected.createdAtMs)} • ${selected.liftType.displayName} (${selected.countedRepCount} reps)$loadStr",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "Fastest %.2f m/s (Rep %d) → Final %.2f m/s • %.0f%% slowdown • %s",
                                selected.bestRepVelocityMpS,
                                selected.bestRepIndex.coerceAtLeast(1),
                                selected.lastRepVelocityMpS,
                                selected.velocityLossPct,
                                plainEffortSummary(selected)
                            ),
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        text = "View Set →",
                        color = Color(0xFF38BDF8),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FaultFrequencyStackedCard(
    sets: List<SetVbtAndTechniqueSummary>,
    topRecurringFaults: List<com.example.formcoach.core.trends.RecurringFaultFrequency>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit
) {
    val maxReps = sets.maxOf { it.countedRepCount }.coerceAtLeast(1)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_fault_stacked_chart")
            .semantics {
                contentDescription = "Form quality stacked bar chart across ${sets.size} sets"
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Form Quality by Set & Recurring Fixes",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Each bar = 1 set • Green = Solid form • Amber = Minor form drift • Red = Priority fix",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(115.dp)
                    .pointerInput(sets.size) {
                        detectTapGestures { offset ->
                            if (sets.isNotEmpty() && size.width > 0) {
                                val slotW = size.width.toFloat() / sets.size
                                onSelectIndex((offset.x / slotW).toInt().coerceIn(0, sets.lastIndex))
                            }
                        }
                    }
            ) {
                val slotW = size.width / sets.size.coerceAtLeast(1)
                val barW = (slotW * 0.56f).coerceIn(10f, 36.dp.toPx())
                val usableH = (size.height - 12f).coerceAtLeast(10f)

                sets.forEachIndexed { idx, s ->
                    val left = slotW * idx + (slotW - barW) * 0.5f
                    var cursorBottom = size.height - 4f

                    fun drawSegment(repCnt: Int, color: Color) {
                        if (repCnt <= 0) return
                        val segH = (repCnt.toFloat() / maxReps) * usableH
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(left, cursorBottom - segH),
                            size = Size(barW, segH.coerceAtLeast(3f)),
                            cornerRadius = CornerRadius(4f, 4f)
                        )
                        cursorBottom -= segH
                    }

                    drawSegment(s.cleanRepCount, Color(0xFF00E676))
                    drawSegment(s.minorFaultRepCount, Color(0xFFFFB300))
                    drawSegment(s.severeFaultRepCount, Color(0xFFFF5252))

                    if (idx == selectedIndex) {
                        drawCircle(
                            color = Color.White,
                            radius = 3.dp.toPx(),
                            center = Offset(left + barW * 0.5f, 4f)
                        )
                    }
                }
            }

            if (topRecurringFaults.isNotEmpty()) {
                HorizontalDivider(color = Color(0xFF2D3748))
                Text(
                    text = "What to Work On Most",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                for (item in topRecurringFaults.take(3)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.displayTitle,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Text(
                                text = "${item.affectedRepCount} ${if (item.affectedRepCount == 1) "rep" else "reps"} • ${item.affectedSetCount} ${if (item.affectedSetCount == 1) "set" else "sets"}",
                                color = Color(0xFFFFB300),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "Cue: \"${FaultDisplayNames.directionalCueFor(item.faultId, null, item.displayTitle)}\"",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BarPathDeviationChartCard(
    sets: List<SetVbtAndTechniqueSummary>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit
) {
    val maxDrift = max(8.0, sets.maxOf { it.maxBarDeviationCm } + 1.5)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_bar_drift_chart")
            .semantics {
                contentDescription = "Forward and backward bar sway trend across ${sets.size} sets"
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Forward / Backward Bar Sway",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Green shaded zone (0–5 cm) = balanced vertical bar path over your mid-foot",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp
            )
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(105.dp)
                    .pointerInput(sets.size) {
                        detectTapGestures { offset ->
                            if (sets.isNotEmpty() && size.width > 0) {
                                val slotW = size.width.toFloat() / sets.size
                                onSelectIndex((offset.x / slotW).toInt().coerceIn(0, sets.lastIndex))
                            }
                        }
                    }
            ) {
                val padY = 10f
                val h = (size.height - padY * 2f).coerceAtLeast(10f)
                fun yForCm(cm: Double): Float {
                    val norm = (cm / maxDrift).coerceIn(0.0, 1.0)
                    return padY + ((1.0 - norm) * h).toFloat()
                }

                val y5 = yForCm(5.0)
                val y0 = yForCm(0.0)
                drawRect(
                    color = Color(0x1F00E676),
                    topLeft = Offset(0f, y5),
                    size = Size(size.width, (y0 - y5).coerceAtLeast(2f))
                )

                val slotW = size.width / sets.size.coerceAtLeast(1)
                var prevPt: Offset? = null
                sets.forEachIndexed { idx, s ->
                    val pt = Offset(slotW * (idx + 0.5f), yForCm(s.meanBarDeviationCm))
                    prevPt?.let { prev ->
                        drawLine(
                            color = Color(0xFF38BDF8),
                            start = prev,
                            end = pt,
                            strokeWidth = 2.5.dp.toPx()
                        )
                    }
                    prevPt = pt
                    drawCircle(
                        color = if (s.meanBarDeviationCm <= 5.0) Color(0xFF00E676) else Color(0xFFFF7043),
                        radius = if (idx == selectedIndex) 6.dp.toPx() else 4.5.dp.toPx(),
                        center = pt
                    )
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
                text = "Squat Bottom Depth vs. Parallel",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Dashed green line = Parallel (hip level with knee) • Green dots below line = Below parallel • Amber dots above line = Above parallel",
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
                    // cm <= 0 is below knee (plotted lower in green zone); cm > 0 is above knee (plotted higher)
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

@Composable
private fun ComparativeSetLogTableCard(
    sets: List<SetVbtAndTechniqueSummary>,
    onSelectSet: (Long) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A222D)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("trends_set_comparison_table")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Set-by-Set Comparison",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Set", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.4f))
                Text("Fast→Final", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
                Text("Slowdown", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f))
                Text("Depth / Sway", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.0f))
                Text("Clean", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.6f))
            }
            HorizontalDivider(color = Color(0xFF2D3748))

            sets.forEach { s ->
                val loadSuffix = s.load?.let { String.format(Locale.US, " • %.0f%s", it, s.units.symbol) } ?: ""
                val sqDepthCm = s.squatMeanDepthCm
                val techMetric = if (s.liftType == LiftType.BACK_SQUAT && sqDepthCm != null) {
                    compactSquatDepthBadge(sqDepthCm)
                } else {
                    String.format(Locale.US, "%.1f cm sway", s.meanBarDeviationCm)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onSelectSet(s.setId) }
                        .padding(vertical = 4.dp)
                        .testTag("trends_table_row_${s.setId}")
                        .semantics(mergeDescendants = true) {
                            contentDescription = String.format(
                                Locale.US,
                                "%s %s, %d of %d clean reps, fastest rep %.2f to final rep %.2f meters per second, %.0f percent slowdown",
                                s.liftType.displayName,
                                shortSetDate(s.createdAtMs),
                                s.cleanRepCount,
                                s.countedRepCount,
                                s.bestRepVelocityMpS,
                                s.lastRepVelocityMpS,
                                s.velocityLossPct
                            )
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1.4f).padding(end = 4.dp)) {
                        Text(
                            text = "${shortSetDate(s.createdAtMs)}$loadSuffix",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${s.liftType.displayName} (${s.countedRepCount}r)",
                            color = Color(0xFF94A3B8),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = String.format(Locale.US, "%.2f→%.2f", s.bestRepVelocityMpS, s.lastRepVelocityMpS),
                        color = Color(0xFF38BDF8),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1.1f)
                    )
                    Text(
                        text = String.format(Locale.US, "%.0f%%", s.velocityLossPct),
                        color = if (s.velocityLossPct > 25.0) Color(0xFFFFB300) else Color(0xFFE2E8F0),
                        fontSize = 12.sp,
                        modifier = Modifier.weight(0.8f)
                    )
                    Text(
                        text = techMetric,
                        color = Color(0xFFE2E8F0),
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1.0f)
                    )
                    Text(
                        text = "${s.cleanRepCount}/${s.countedRepCount}",
                        color = if (s.cleanRepCount == s.countedRepCount) Color(0xFF00E676) else Color(0xFFFFCA28),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(0.6f)
                    )
                }
                HorizontalDivider(color = Color(0xFF1F2937))
            }
        }
    }
}

/**
 * Post-Set Review -> Reps Tab VBT Summary Card + Rep-by-Rep Velocity Table,
 * plus optional zero-friction post-set weight logger pill.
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
                            "Fastest %.2f m/s (Rep %d) • First→Final %.2f→%.2f m/s • %.0f%% slowdown",
                            summary.bestRepVelocityMpS,
                            summary.bestRepIndex.coerceAtLeast(1),
                            summary.firstRepVelocityMpS,
                            summary.lastRepVelocityMpS,
                            summary.velocityLossPct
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

                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("Rep", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.75f))
                    Text("Avg m/s", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.95f))
                    Text("Peak", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.85f))
                    Text("Slowdown", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.85f))
                    Text("Down / Up", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
                }

                for (r in summary.repBreakdown) {
                    val badge = if (r.isBestRep) " ★" else ""
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("vbt_rep_row_${r.repIndex}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "R${r.repIndex}$badge",
                            color = if (r.isBestRep) Color(0xFF00E676) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (r.isBestRep) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.weight(0.75f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", r.meanVelocityMpS),
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(0.95f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", r.peakVelocityMpS),
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(0.85f)
                        )
                        Text(
                            text = if (r.velocityDropFromBestPct < 0.5) "Fastest" else String.format(Locale.US, "-%.0f%%", r.velocityDropFromBestPct),
                            color = when {
                                r.velocityDropFromBestPct < 0.5 -> Color(0xFF00E676)
                                r.velocityDropFromBestPct > 20.0 -> Color(0xFFFFB300)
                                else -> Color(0xFF94A3B8)
                            },
                            fontSize = 11.sp,
                            modifier = Modifier.weight(0.85f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.1fs / %.1fs", r.eccentricSec, r.concentricSec),
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1.1f)
                        )
                    }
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
    onSaveLoad: (Double?, LoadUnits) -> Unit
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var textVal by rememberSaveable(currentLoad) {
        mutableStateOf(currentLoad?.let { if (abs(it - it.roundToInt()) < 0.05) "${it.roundToInt()}" else "$it" } ?: "")
    }
    var selectedUnits by rememberSaveable(currentUnits) {
        mutableStateOf(if (currentUnits.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG)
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

private fun plainEffortSummary(summary: SetVbtAndTechniqueSummary): String = when {
    summary.mvtReserveMpS <= 0.05 -> "Near max effort (~0–1 reps left)"
    summary.mvtReserveMpS <= 0.12 -> "Hard set (~1–2 reps in reserve)"
    summary.mvtReserveMpS <= 0.22 -> "Solid working set (~2–3 reps in reserve)"
    else -> "Fast submaximal pace (3+ reps in reserve)"
}

private fun shortSetDate(epochMs: Long): String =
    runCatching { SimpleDateFormat("MMM d", Locale.US).format(Date(epochMs)) }.getOrDefault("")

private fun shortSetDateWithTime(epochMs: Long): String =
    runCatching { SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(epochMs)) }.getOrDefault("")
