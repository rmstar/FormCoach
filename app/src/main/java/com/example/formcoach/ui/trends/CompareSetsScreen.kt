package com.example.formcoach.ui.trends

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.trends.LoadBucket
import com.example.formcoach.core.trends.RpeScale
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class CompareTab { SPEED, TECHNIQUE, EFFORT }

/**
 * Editorial Minimal Compare sets view (`M_UX3`, Stitch `3c6a891efd02414095083e9ba616e74c`):
 * - Defaults to **All weights** with an optional canonical-mass weight filter chip and active date range.
 * - Segmented tabs: `Speed`, `Technique`, `Effort`.
 * - Every row displays `Date` and `Weight × reps`. Clear unit headers (`Best rep (m/s)`, `Speed loss`,
 *   `Reps left`, `Last rep (m/s)`, `Bar path deviation (cm)` — omitted for `BENCH_PRESS`).
 * - Backed by `LazyColumn` so arbitrarily many sets (never `take(6)`) stay accessible.
 * - Every row taps straight into that set's review and carries a full TalkBack description.
 * - Zero tracking-method labels (`Plate tracked` / `Body tracked` are never shown).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompareSetsScreen(
    variant: LiftVariant,
    dateRange: TrendDateRange,
    sets: List<SetVbtAndTechniqueSummary>,
    displayUnits: LoadUnits,
    thresholds: ThresholdConfig,
    showSquatDepth: Boolean,
    onOpenSet: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)
    val colors = LocalFormCoachColors.current
    val stepKg = thresholds.vbtLoadBucketStepKg
    val largeFont = LocalDensity.current.fontScale > 1.35f
    var activeTabName by rememberSaveable(variant.name) { mutableStateOf(CompareTab.SPEED.name) }
    val activeTab = runCatching { CompareTab.valueOf(activeTabName) }.getOrDefault(CompareTab.SPEED)
    var selectedWeightKey by rememberSaveable(variant.name, dateRange.name) { mutableStateOf<Long?>(null) }

    val sortedNewest = remember(sets) {
        sets.sortedWith(compareByDescending<SetVbtAndTechniqueSummary> { it.createdAtMs }.thenByDescending { it.setId })
    }
    val weightOptions: List<Pair<Long, String>> = remember(sortedNewest, displayUnits, stepKg) {
        sortedNewest.filter { (it.load ?: 0.0) > 0.0 }
            .groupBy { LoadBucket.key(it.load!!, it.units, stepKg) }
            .entries
            .sortedByDescending { it.key }
            .map { (bucketKey, group) ->
                val chrono = group.sortedBy { it.createdAtMs }.map { it.load!! to it.units }
                val disp = LoadBucket.displayLoad(chrono, displayUnits, bucketKey, stepKg)
                bucketKey to LoadBucket.formatLoad(disp, displayUnits)
            }
    }
    val effectiveWeightKey = selectedWeightKey?.takeIf { k -> weightOptions.any { it.first == k } }
    val filtered = remember(sortedNewest, effectiveWeightKey, stepKg) {
        if (effectiveWeightKey == null) sortedNewest
        else sortedNewest.filter { (it.load ?: 0.0) > 0.0 && LoadBucket.key(it.load!!, it.units, stepKg) == effectiveWeightKey }
    }
    val showBarPathDeviation = variant.liftType != LiftType.BENCH_PRESS

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas)
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 12.dp)
            .testTag("screen_compare_sets"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onBack,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 48.dp).testTag("btn_compare_back")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to Trends",
                    tint = colors.accent
                )
                Text(
                    text = "Trends",
                    color = colors.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Compare sets",
                color = colors.ink,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            val setWord = if (filtered.size == 1) "set" else "sets"
            Text(
                text = "${variant.fullName} · ${dateRange.label} · ${filtered.size} $setWord",
                color = colors.mutedInk,
                fontSize = 13.sp
            )
        }

        if (weightOptions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = effectiveWeightKey == null,
                    onClick = { selectedWeightKey = null },
                    label = { Text("All weights", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accent,
                        containerColor = colors.card,
                        labelColor = colors.mutedInk
                    ),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("chip_compare_weight_all")
                )
                for ((bucketKey, label) in weightOptions) {
                    FilterChip(
                        selected = effectiveWeightKey == bucketKey,
                        onClick = { selectedWeightKey = bucketKey },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                            containerColor = colors.card,
                            labelColor = colors.mutedInk
                        ),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("chip_compare_weight_$bucketKey")
                    )
                }
            }
        }

        EditorialSegmentedControl(
            options = listOf(
                Triple(CompareTab.SPEED.name, "Speed", "seg_compare_speed"),
                Triple(CompareTab.TECHNIQUE.name, "Technique", "seg_compare_technique"),
                Triple(CompareTab.EFFORT.name, "Effort", "seg_compare_effort")
            ),
            selectedKey = activeTab.name,
            onSelect = { activeTabName = it }
        )

        if (activeTab == CompareTab.TECHNIQUE && !showBarPathDeviation) {
            Text(
                text = "Bench press bar path naturally arcs back toward the shoulders, so sideways deviation is not scored.",
                color = colors.mutedInk,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.testTag("compare_bench_deviation_note")
            )
        }

        if (filtered.isEmpty()) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "No matching sets in this filter.",
                    color = colors.mutedInk,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("trends_compare_table")
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (!largeFont) {
                        item(key = "header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardSubtle)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Date", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.95f))
                                Text("Weight × reps", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.25f))
                                when (activeTab) {
                                    CompareTab.SPEED -> {
                                        Text("Best rep (m/s)", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(0.95f))
                                        Text("Avg (m/s)", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                                        Text("Speed loss", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(0.85f))
                                    }
                                    CompareTab.TECHNIQUE -> {
                                        if (showBarPathDeviation) {
                                            Text("Bar path deviation (cm)", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1.2f))
                                        }
                                        if (showSquatDepth && variant.liftType == LiftType.BACK_SQUAT) {
                                            Text("Depth", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                                        }
                                        Text("Flagged reps", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f))
                                    }
                                    CompareTab.EFFORT -> {
                                        Text("Reps left", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1.0f))
                                        Text("Last rep (m/s)", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1.05f))
                                    }
                                }
                            }
                            HorizontalDivider(color = colors.hairline)
                        }
                    }

                    itemsIndexed(filtered, key = { _, s -> s.setId }) { idx, s ->
                        val dateText = StrengthEstimator.shortDate(s.createdAtMs).ifBlank { "–" }
                        val loadReps = formatWeightByReps(s, displayUnits, stepKg)
                        val isMeasured = s.isMeasuredSpeed && s.countedRepCount > 0
                        val bestStr = if (isMeasured) String.format(Locale.US, "%.2f", s.bestRepVelocityMpS) else "–"
                        val avgStr = if (isMeasured) String.format(Locale.US, "%.2f", s.meanSetVelocityMpS) else "–"
                        val lossStr = s.velocityLossPctOrNull?.let { String.format(Locale.US, "%.0f%%", it) } ?: "–"
                        val devStr = if (isMeasured) String.format(Locale.US, "%.1f", s.meanBarDeviationCm) else "–"
                        val flaggedReps = if (s.hasEvaluatedChecks && s.countedRepCount > 0) {
                            "${s.repBreakdown.count { it.faultIds.isNotEmpty() }}/${s.countedRepCount}"
                        } else {
                            "–"
                        }
                        val depthStr = s.squatMeanDepthCm?.let(::compactDepthText) ?: "–"
                        val rirStr = formatRirCell(s.userRpe)
                        val lastStr = if (isMeasured) String.format(Locale.US, "%.2f", s.lastRepVelocityMpS) else "–"

                        val spokenDesc = when (activeTab) {
                            CompareTab.SPEED -> "$dateText, $loadReps. Best rep $bestStr meters per second, average $avgStr, speed loss $lossStr. Open set review."
                            CompareTab.TECHNIQUE -> buildString {
                                append("$dateText, $loadReps. ")
                                if (showBarPathDeviation) append("Bar path deviation $devStr centimeters. ")
                                if (showSquatDepth && variant.liftType == LiftType.BACK_SQUAT) append("Depth $depthStr. ")
                                append("Flagged reps $flaggedReps. Open set review.")
                            }
                            CompareTab.EFFORT -> "$dateText, $loadReps. Reps left $rirStr, last rep $lastStr meters per second. Open set review."
                        }

                        if (!largeFont) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clickable(role = Role.Button) { onOpenSet(s.setId) }
                                    .semantics(mergeDescendants = true) { contentDescription = spokenDesc }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("compare_set_row_${s.setId}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(dateText, color = colors.mutedInk, fontSize = 12.sp, modifier = Modifier.weight(0.95f))
                                Column(modifier = Modifier.weight(1.25f).padding(end = 4.dp)) {
                                    Text(loadReps, color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    if (!isMeasured) {
                                        Text(
                                            text = if (s.analysisSource == SetAnalysisSource.AI_ESTIMATE) "Estimated count" else "Speed unavailable",
                                            color = colors.mutedInk,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                                when (activeTab) {
                                    CompareTab.SPEED -> {
                                        Text(bestStr, color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(0.95f))
                                        Text(avgStr, color = colors.mutedInk, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                                        Text(lossStr, color = colors.ink, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.85f))
                                    }
                                    CompareTab.TECHNIQUE -> {
                                        if (showBarPathDeviation) {
                                            Text(devStr, color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.weight(1.2f))
                                        }
                                        if (showSquatDepth && variant.liftType == LiftType.BACK_SQUAT) {
                                            Text(depthStr, color = colors.ink, fontSize = 11.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                                        }
                                        Text(flaggedReps, color = colors.mutedInk, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f))
                                    }
                                    CompareTab.EFFORT -> {
                                        Text(rirStr, color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.weight(1.0f))
                                        Text(lastStr, color = colors.mutedInk, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1.05f))
                                    }
                                }
                            }
                        } else {
                            // 200% font-scale reflow: stacked card row so nothing clips horizontally
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable(role = Role.Button) { onOpenSet(s.setId) }
                                    .semantics(mergeDescendants = true) { contentDescription = spokenDesc }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("compare_set_row_${s.setId}"),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("$dateText · $loadReps", color = colors.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    when (activeTab) {
                                        CompareTab.SPEED -> {
                                            Text("Best rep (m/s): $bestStr", color = colors.mutedInk, fontSize = 12.sp)
                                            Text("Avg (m/s): $avgStr", color = colors.mutedInk, fontSize = 12.sp)
                                            Text("Speed loss: $lossStr", color = colors.mutedInk, fontSize = 12.sp)
                                        }
                                        CompareTab.TECHNIQUE -> {
                                            if (showBarPathDeviation) {
                                                Text("Bar path deviation (cm): $devStr", color = colors.mutedInk, fontSize = 12.sp)
                                            }
                                            if (showSquatDepth && variant.liftType == LiftType.BACK_SQUAT) {
                                                Text("Depth: $depthStr", color = colors.mutedInk, fontSize = 12.sp)
                                            }
                                            Text("Flagged reps: $flaggedReps", color = colors.mutedInk, fontSize = 12.sp)
                                        }
                                        CompareTab.EFFORT -> {
                                            Text("Reps left: $rirStr", color = colors.mutedInk, fontSize = 12.sp)
                                            Text("Last rep (m/s): $lastStr", color = colors.mutedInk, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                        if (idx < filtered.lastIndex) {
                            HorizontalDivider(color = colors.hairline)
                        }
                    }
                }
            }
        }
    }
}

internal fun formatWeightByReps(
    s: SetVbtAndTechniqueSummary,
    displayUnits: LoadUnits,
    stepKg: Double
): String {
    val reps = if (s.countedRepCount > 0) s.countedRepCount else s.countOnlyReps
    val load = s.load?.takeIf { it > 0.0 }
    return if (load != null && reps > 0) {
        val disp = LoadBucket.displayLoad(listOf(load to s.units), displayUnits, LoadBucket.key(load, s.units, stepKg), stepKg)
        "${LoadBucket.formatLoad(disp, displayUnits)} × $reps"
    } else if (reps > 0) {
        "$reps ${if (reps == 1) "rep" else "reps"}"
    } else if (load != null) {
        val disp = LoadBucket.displayLoad(listOf(load to s.units), displayUnits, LoadBucket.key(load, s.units, stepKg), stepKg)
        LoadBucket.formatLoad(disp, displayUnits)
    } else {
        "–"
    }
}

internal fun formatRirCell(rpe: Double?): String = when {
    rpe == null -> "–"
    rpe <= RpeScale.WARM_UP_RPE -> "Easy"
    rpe >= 10.0 -> "0 left"
    rpe >= 9.5 -> "0–1 left"
    else -> "${formatCompactNumber(RpeScale.repsInReserve(rpe))} left"
}

internal fun compactDepthText(depthRelKneeCm: Double): String {
    val cm = abs(depthRelKneeCm).roundToInt()
    return when {
        depthRelKneeCm <= -1.5 -> "$cm cm below"
        depthRelKneeCm <= 1.5 -> "At parallel"
        else -> "$cm cm above"
    }
}
