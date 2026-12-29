package com.example.formcoach.ui.trends

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.trends.BenchmarkPoint
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * Editorial Minimal scalable trend chart (`M_UX3`, ADR 21/22):
 * - Renders line-and-point series (strength benchmarks, bar speed) and shaded vertical range bands
 *   (estimated 1RM ranges when `lowValue` / `highValue` are present).
 * - Never silently truncates long histories (replaces legacy `takeLast(8)` / `take(6)`): points are
 *   horizontally scrollable at `>= 56 dp` slot width once > 5 points exist, and callers pre-aggregate
 *   very long ranges via `TrendsBenchmarkSelector.aggregateForChart` while preserving `bucketSetIds`.
 * - Every point exposes a `>= 48 dp` tappable column with TalkBack semantics and bucket drill-down.
 */
@Composable
fun TrendSeriesChart(
    points: List<BenchmarkPoint>,
    chartTag: String,
    chartDescription: String,
    formatValue: (BenchmarkPoint) -> String,
    formatDetail: (BenchmarkPoint) -> String,
    onOpenSet: (Long) -> Unit,
    bucketSetLabel: (Long) -> String,
    modifier: Modifier = Modifier
) {
    if (points.isEmpty()) return
    val colors = LocalFormCoachColors.current
    var selectedIdx by rememberSaveable(chartTag, points.size, points.lastOrNull()?.setId) {
        mutableIntStateOf(points.lastIndex)
    }
    val safeIdx = selectedIdx.coerceIn(0, points.lastIndex)
    val isRangeSeries = points.any { it.lowValue != null && it.highValue != null }
    val scrollable = points.size > 5
    val slotWidth = 62.dp
    val hScroll = rememberScrollState()

    LaunchedEffect(scrollable, points.size) {
        if (scrollable) {
            hScroll.scrollTo(hScroll.maxValue)
        }
    }

    val allVals = remember(points) {
        points.flatMap { listOfNotNull(it.value, it.lowValue, it.highValue) }
    }
    val rawMin = allVals.minOrNull() ?: 0.0
    val rawMax = allVals.maxOrNull() ?: 1.0
    val span = max(rawMax - rawMin, max(abs(rawMax) * 0.08, 0.05))
    val minY = rawMin - span * 0.18
    val maxY = rawMax + span * 0.18
    val rangeY = (maxY - minY).coerceAtLeast(1e-6)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(chartTag)
            .semantics { contentDescription = chartDescription },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (scrollable) Modifier.horizontalScroll(hScroll) else Modifier)
        ) {
            val contentModifier = if (scrollable) {
                Modifier.width(slotWidth * points.size)
            } else {
                Modifier.fillMaxWidth()
            }
            Column(modifier = contentModifier) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    if (w <= 0f || h <= 0f) return@Canvas
                    val topPad = 14.dp.toPx()
                    val bottomPad = 14.dp.toPx()
                    val plotH = (h - topPad - bottomPad).coerceAtLeast(1f)
                    val stepX = w / points.size.toFloat()

                    fun yFor(v: Double): Float {
                        val frac = ((v - minY) / rangeY).toFloat().coerceIn(0f, 1f)
                        return topPad + (1f - frac) * plotH
                    }

                    // Three quiet horizontal hairlines
                    for (g in 0..2) {
                        val gy = topPad + plotH * (g / 2f)
                        drawLine(
                            color = colors.hairline,
                            start = Offset(0f, gy),
                            end = Offset(w, gy),
                            strokeWidth = 1.dp.toPx()
                        )
                    }

                    if (isRangeSeries) {
                        // Subtle connector between midpoints
                        if (points.size >= 2) {
                            val midPath = Path()
                            points.forEachIndexed { idx, pt ->
                                val cx = stepX * (idx + 0.5f)
                                val cy = yFor(pt.value)
                                if (idx == 0) midPath.moveTo(cx, cy) else midPath.lineTo(cx, cy)
                            }
                            drawPath(
                                path = midPath,
                                color = colors.chartMuted.copy(alpha = 0.7f),
                                style = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                        points.forEachIndexed { idx, pt ->
                            val cx = stepX * (idx + 0.5f)
                            val loY = yFor(pt.lowValue ?: pt.value)
                            val hiY = yFor(pt.highValue ?: pt.value)
                            val isSel = idx == safeIdx
                            val barColor = if (isSel) colors.accentFill else colors.chartMuted
                            drawLine(
                                color = barColor.copy(alpha = if (isSel) 0.32f else 0.28f),
                                start = Offset(cx, hiY),
                                end = Offset(cx, loY),
                                strokeWidth = 14.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            drawCircle(
                                color = barColor,
                                radius = if (isSel) 5.5.dp.toPx() else 3.75.dp.toPx(),
                                center = Offset(cx, yFor(pt.value))
                            )
                        }
                    } else {
                        if (points.size >= 2) {
                            val linePath = Path()
                            points.forEachIndexed { idx, pt ->
                                val cx = stepX * (idx + 0.5f)
                                val cy = yFor(pt.value)
                                if (idx == 0) linePath.moveTo(cx, cy) else linePath.lineTo(cx, cy)
                            }
                            drawPath(
                                path = linePath,
                                color = colors.accentFill,
                                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                        points.forEachIndexed { idx, pt ->
                            val cx = stepX * (idx + 0.5f)
                            val cy = yFor(pt.value)
                            val isSel = idx == safeIdx
                            val isLatest = idx == points.lastIndex
                            if (isSel) {
                                drawCircle(
                                    color = colors.accentSoft,
                                    radius = 10.dp.toPx(),
                                    center = Offset(cx, cy)
                                )
                            }
                            drawCircle(
                                color = if (isSel || isLatest) colors.accentFill else colors.card,
                                radius = if (isSel) 5.dp.toPx() else 4.dp.toPx(),
                                center = Offset(cx, cy)
                            )
                            if (!isSel && !isLatest) {
                                drawCircle(
                                    color = colors.accentFill,
                                    radius = 4.dp.toPx(),
                                    center = Offset(cx, cy),
                                    style = Stroke(width = 2.dp.toPx())
                                )
                            }
                        }
                    }
                }

                // Tappable value + date columns (>= 48 dp touch target per point)
                Row(modifier = Modifier.fillMaxWidth()) {
                    points.forEachIndexed { idx, pt ->
                        val isSel = idx == safeIdx
                        val dateText = StrengthEstimator.shortDate(pt.dayStartMs)
                        val valText = formatValue(pt)
                        Column(
                            modifier = Modifier
                                .then(if (scrollable) Modifier.width(slotWidth) else Modifier.weight(1f))
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) colors.accentSoft else Color.Transparent)
                                .clickable(role = Role.Button) { selectedIdx = idx }
                                .semantics {
                                    selected = isSel
                                    contentDescription = "$dateText: $valText"
                                }
                                .padding(horizontal = 2.dp, vertical = 6.dp)
                                .testTag("${chartTag}_point_$idx"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = valText,
                                color = if (isSel) colors.accent else colors.ink,
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = if (pt.bucketSetIds.size > 1) "$dateText ·${pt.bucketSetIds.size}" else dateText,
                                color = colors.mutedInk,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        if (scrollable) {
            Text(
                text = "Showing all ${points.size} points — swipe chart to view earlier dates",
                color = colors.mutedInk,
                fontSize = 11.sp,
                modifier = Modifier.testTag("${chartTag}_scroll_hint")
            )
        }

        // Selected point readout / aggregated bucket drill-down
        val activePt = points[safeIdx]
        Surface(
            color = colors.cardSubtle,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, colors.hairline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${chartTag}_selected_detail")
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatDetail(activePt),
                        color = colors.ink,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    if (activePt.bucketSetIds.size == 1 && activePt.setId > 0L) {
                        Text(
                            text = "Open set",
                            color = colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) { onOpenSet(activePt.setId) }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("${chartTag}_open_selected_set")
                        )
                    }
                }
                if (activePt.bucketSetIds.size > 1) {
                    HorizontalDivider(color = colors.hairline)
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("trends_bucket_drilldown"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Grouped average of ${activePt.bucketSetIds.size} sets — tap to inspect:",
                            color = colors.mutedInk,
                            fontSize = 11.sp
                        )
                        for (sid in activePt.bucketSetIds) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) { onOpenSet(sid) }
                                    .padding(horizontal = 6.dp, vertical = 6.dp)
                                    .testTag("trends_bucket_set_$sid"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = bucketSetLabel(sid),
                                    color = colors.ink,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Open", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun formatCompactNumber(value: Double): String =
    if (abs(value - round(value)) < 0.05) {
        round(value).toLong().toString()
    } else {
        String.format(Locale.US, "%.1f", value)
    }

/** Shared compact 2- or 3-way segmented control in Editorial Minimal style (`>= 48 dp` height). */
@Composable
fun EditorialSegmentedControl(
    options: List<Triple<String, String, String>>, // (key, label, testTag)
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.segTrack,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for ((key, label, tag) in options) {
                val isSelected = key == selectedKey
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (isSelected) colors.segActiveBg else Color.Transparent)
                        .clickable(role = Role.Tab) { onSelect(key) }
                        .semantics { selected = isSelected }
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                        .testTag(tag)
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) colors.segActiveInk else colors.mutedInk,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
