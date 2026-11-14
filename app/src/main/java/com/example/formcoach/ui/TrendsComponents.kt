package com.example.formcoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
 * 3-Layer Hybrid Presentation:
 *   Layer 1 — Top KPI Summary & Delta Cards
 *   Layer 2 — Interactive Range-Stem VBT, Stacked Fault, Bar-Drift & Squat-Depth Charts
 *   Layer 3 — Compact Scannable Set/Rep Comparison Tables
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
    onOpenSetReview: (Long) -> Unit
) {
    val setsChrono = report.chronologicalSets
    if (setsChrono.isEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
            modifier = Modifier.fillMaxWidth().testTag("trends_empty_card")
        ) {
            Text(
                text = "No matching sets in this date/weight window yet. Record a set or widen the filters above.",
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

    Column(
        modifier = Modifier.fillMaxWidth().testTag("trends_hybrid_root"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // LAYER 1: Top KPI Summary & Delta Cards
        FlowRow(
            modifier = Modifier.fillMaxWidth().testTag("trends_kpi_strip"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val cleanDeltaLabel = report.cleanRepRateDeltaPct?.let { d ->
                String.format(Locale.US, "%s%.0f%% vs earlier", if (d >= 0) "+" else "", d)
            } ?: "${setsChrono.size} ${if (setsChrono.size == 1) "set" else "sets"}"
            TrendKpiCard(
                title = "Clean Reps",
                primaryValue = String.format(Locale.US, "%.0f%%", report.overallCleanRepRatePct),
                subLabel = cleanDeltaLabel,
                accentColor = if ((report.cleanRepRateDeltaPct ?: 0.0) >= 0.0) Color(0xFF00E676) else Color(0xFFFFB300),
                modifier = Modifier.weight(1f).testTag("kpi_clean_rep_rate")
            )

            val velSubLabel = String.format(Locale.US, "Avg loss %.0f%%", report.meanVelocityLossPct)
            TrendKpiCard(
                title = "Best Rep Speed",
                primaryValue = String.format(Locale.US, "%.2f m/s", report.meanBestVelocityMpS),
                subLabel = velSubLabel,
                accentColor = Color(0xFF38BDF8),
                modifier = Modifier.weight(1f).testTag("kpi_best_velocity")
            )

            val sqMeanDepth = report.squatOverallMeanDepthCm
            if (sqMeanDepth != null &&
                (report.liftFilter == LiftType.BACK_SQUAT || setsChrono.all { it.liftType == LiftType.BACK_SQUAT })
            ) {
                val spread = report.squatOverallDepthStdDevCm ?: 0.0
                TrendKpiCard(
                    title = "Squat Depth",
                    primaryValue = String.format(Locale.US, "%.1f cm", sqMeanDepth),
                    subLabel = String.format(Locale.US, "±%.1f cm spread", spread),
                    accentColor = if (sqMeanDepth <= -2.0) Color(0xFF00E676) else Color(0xFFFFB300),
                    modifier = Modifier.weight(1f).testTag("kpi_squat_depth")
                )
            } else {
                val driftDeltaLabel = report.barDriftDeltaCm?.let { d ->
                    String.format(Locale.US, "%s%.1f cm", if (d >= 0) "+" else "", d)
                } ?: "Target ≤ 5.0 cm"
                TrendKpiCard(
                    title = "Avg Bar Drift",
                    primaryValue = String.format(Locale.US, "%.1f cm", report.meanBarDriftCm),
                    subLabel = driftDeltaLabel,
                    accentColor = if (report.meanBarDriftCm <= 5.0) Color(0xFF00E676) else Color(0xFFFF8A80),
                    modifier = Modifier.weight(1f).testTag("kpi_bar_drift")
                )
            }
        }

        // LAYER 2A: Interactive VBT Range-Stem Chart (Best Rep -> Mean -> Last Rep vs. MVT 1RM Floor)
        VbtRangeStemChartCard(
            sets = setsChrono,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it },
            onOpenSelectedSet = { onOpenSetReview(inspectedSet.setId) }
        )

        // LAYER 2B: Fault Frequency per Session (Stacked Bars) + Top Recurring Issues
        FaultFrequencyStackedCard(
            sets = setsChrono,
            topRecurringFaults = report.topRecurringFaults,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it }
        )

        // LAYER 2C: Bar-Path Deviation Over Time
        BarPathDeviationChartCard(
            sets = setsChrono,
            selectedIndex = selectedIdx,
            onSelectIndex = { selectedIdx = it }
        )

        // LAYER 2D: Squat Depth Consistency (shown whenever Squat sets are present)
        val squatSets = setsChrono.filter { it.squatMeanDepthCm != null }
        if (squatSets.isNotEmpty()) {
            SquatDepthConsistencyChartCard(squatSets = squatSets)
        }

        // LAYER 3: Compact Comparative Set Log Table
        ComparativeSetLogTableCard(
            sets = report.reverseChronologicalSets,
            onSelectSet = onOpenSetReview
        )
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
            Text(primaryValue, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
            Text(subLabel, color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun VbtRangeStemChartCard(
    sets: List<SetVbtAndTechniqueSummary>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpenSelectedSet: () -> Unit
) {
    val selected = sets.getOrElse(selectedIndex) { sets.last() }
    val mvtFloor = selected.mvtThresholdMpS
    val maxVel = max(0.85, sets.maxOf { it.bestRepVelocityMpS } + 0.08)
    val minVel = 0.0

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_vbt_range_chart")
            .semantics {
                contentDescription = String.format(
                    Locale.US,
                    "Velocity range chart across %d sets. Selected set best rep %.2f meters per second, last rep %.2f meters per second, %.0f percent velocity loss, %s.",
                    sets.size,
                    selected.bestRepVelocityMpS,
                    selected.lastRepVelocityMpS,
                    selected.velocityLossPct,
                    selected.estimatedRirLabel
                )
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Bar Speed & Fatigue Range (Best → Last Rep)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Green top dot = Best Rep • Cyan tick = Set Avg • Bottom dot = Last Rep • Dashed red = 1RM MVT floor (${String.format(Locale.US, "%.2f", mvtFloor)} m/s)",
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

                // Subtle grid lines at 0.30, 0.50, 0.75 m/s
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

                // Dashed MVT 1RM limit line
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

                    // Range stem (Best -> Last)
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

                    // Mean tick
                    drawLine(
                        color = Color(0xFF00E5FF),
                        start = Offset(cx - 7.dp.toPx(), meanY),
                        end = Offset(cx + 7.dp.toPx(), meanY),
                        strokeWidth = 2.5.dp.toPx()
                    )

                    // Best Rep dot (top)
                    drawCircle(color = Color(0xFF00E676), radius = 5.5.dp.toPx(), center = Offset(cx, topY))

                    // Last Rep dot (bottom — coral if near MVT)
                    val lastDotColor = if (s.mvtReserveMpS <= 0.06) Color(0xFFFF5252) else Color(0xFFFFCA28)
                    drawCircle(color = lastDotColor, radius = 5.dp.toPx(), center = Offset(cx, botY))
                }
            }

            // Selected Set VBT Callout Strip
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
                        val grooveNote = if (selected.secondRepGroovedFaster) " (Rep 2 fastest)" else ""
                        Text(
                            text = "${shortSetDate(selected.createdAtMs)} • ${selected.variant.displayName}$loadStr",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "First %.2f → Best %.2f%s → Last %.2f m/s • Loss %.0f%% • %s",
                                selected.firstRepVelocityMpS,
                                selected.bestRepVelocityMpS,
                                grooveNote,
                                selected.lastRepVelocityMpS,
                                selected.velocityLossPct,
                                selected.estimatedRirLabel
                            ),
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        text = "Open →",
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
                contentDescription = "Session fault frequency stacked bar chart across ${sets.size} sets"
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Technique Consistency per Set (Stacked Reps)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Green = Clean reps • Amber = Minor/moderate cue • Coral = Priority form fault",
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
                    text = "Most Frequent Technique Issues",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                for (item in topRecurringFaults.take(3)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.displayTitle,
                            color = Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            text = "${item.affectedRepCount} ${if (item.affectedRepCount == 1) "rep" else "reps"} (${item.affectedSetCount} ${if (item.affectedSetCount == 1) "set" else "sets"})",
                            color = Color(0xFFFFB300),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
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
                contentDescription = "Bar-path horizontal deviation trend across ${sets.size} sets"
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Bar-Path Horizontal Drift Over Time (cm)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Shaded green band = ≤ 5.0 cm tight vertical path",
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

                // Green target band 0..5 cm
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
    val minDepth = minOf(-8.0, squatSets.minOf { it.squatMinDepthCm ?: -4.0 } - 1.5)
    val maxDepth = maxOf(4.0, squatSets.maxOf { it.squatMaxDepthCm ?: 1.0 } + 1.5)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trends_squat_depth_chart")
            .semantics {
                contentDescription = "Squat depth consistency chart across ${squatSets.size} squat sets"
            }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Squat Depth Consistency (Hip vs. Knee Line)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Negative cm = hip crease below top of knee (Competition target ≤ -2.0 cm)",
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
                    // Deeper (more negative) plotted lower visually, high squats plotted above dashed parallel line
                    val norm = ((cm - minDepth) / (maxDepth - minDepth)).coerceIn(0.0, 1.0)
                    return padY + ((1.0 - norm) * h).toFloat()
                }

                val targetY = yForDepth(-2.0)
                drawLine(
                    color = Color(0xFF00E676),
                    start = Offset(0f, targetY),
                    end = Offset(size.width, targetY),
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
                        color = if (meanCm <= -2.0) Color(0xFF00E676) else Color(0xFFFFB300),
                        radius = 5.5.dp.toPx(),
                        center = Offset(cx, yForDepth(meanCm))
                    )
                }
            }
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
                text = "Set-by-Set VBT & Technique Table",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )
            // Table Header
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Set", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.35f))
                Text("Best→Last", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.15f))
                Text("Loss", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.65f))
                Text("Drift/Depth", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.95f))
                Text("Clean", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.65f))
            }
            HorizontalDivider(color = Color(0xFF2D3748))

            sets.forEach { s ->
                val loadSuffix = s.load?.let { String.format(Locale.US, " %.0f%s", it, s.units.symbol) } ?: ""
                val techMetric = if (s.liftType == LiftType.BACK_SQUAT && s.squatMeanDepthCm != null) {
                    String.format(Locale.US, "%.1f cm", s.squatMeanDepthCm)
                } else {
                    String.format(Locale.US, "%.1f cm", s.meanBarDeviationCm)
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
                                "%s %s, %d of %d clean reps, best rep %.2f to last rep %.2f meters per second, %.0f percent loss",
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
                    Column(modifier = Modifier.weight(1.35f).padding(end = 4.dp)) {
                        Text(
                            text = "${shortSetDate(s.createdAtMs)}$loadSuffix",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = s.variant.displayName,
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
                        modifier = Modifier.weight(1.15f)
                    )
                    Text(
                        text = String.format(Locale.US, "%.0f%%", s.velocityLossPct),
                        color = if (s.velocityLossPct > 25.0) Color(0xFFFFB300) else Color(0xFFE2E8F0),
                        fontSize = 12.sp,
                        modifier = Modifier.weight(0.65f)
                    )
                    Text(
                        text = techMetric,
                        color = Color(0xFFE2E8F0),
                        fontSize = 12.sp,
                        modifier = Modifier.weight(0.95f)
                    )
                    Text(
                        text = "${s.cleanRepCount}/${s.countedRepCount}",
                        color = if (s.cleanRepCount == s.countedRepCount) Color(0xFF00E676) else Color(0xFFFFCA28),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(0.65f)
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
                        text = "Velocity Profile • ${summary.estimatedRirLabel}",
                        color = Color(0xFF38BDF8),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Best %.2f m/s (R%d) • First→Last %.2f→%.2f • Loss %.0f%%",
                            summary.bestRepVelocityMpS,
                            summary.bestRepIndex,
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
                    label = { Text(if (showRepTable) "Hide ▴" else "VBT Table ▾", fontSize = 11.sp) },
                    modifier = Modifier.padding(start = 6.dp).testTag("chip_toggle_vbt_rep_table")
                )
            }

            if (showRepTable) {
                HorizontalDivider(color = Color(0xFF283546))

                // Compact Rep-by-Rep VBT Table
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("Rep", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.7f))
                    Text("Mean", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.9f))
                    Text("Peak", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.9f))
                    Text("Drop", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.75f))
                    Text("Tempo (E/C)", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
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
                            modifier = Modifier.weight(0.7f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", r.meanVelocityMpS),
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(0.9f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", r.peakVelocityMpS),
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(0.9f)
                        )
                        Text(
                            text = if (r.velocityDropFromBestPct < 0.5) "—" else String.format(Locale.US, "-%.0f%%", r.velocityDropFromBestPct),
                            color = if (r.velocityDropFromBestPct > 20.0) Color(0xFFFFB300) else Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(0.75f)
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
                } ?: "+ Log Weight"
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
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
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
    }
}

private fun shortSetDate(epochMs: Long): String =
    runCatching { SimpleDateFormat("MMM d", Locale.US).format(Date(epochMs)) }.getOrDefault("")
