package com.example.formcoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.trends.E1rmEstimate
import com.example.formcoach.core.trends.E1rmMethod
import com.example.formcoach.core.trends.EffortAdvice
import com.example.formcoach.core.trends.EffortAdviceKind
import com.example.formcoach.core.trends.LongitudinalTrendReport
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.PersonalRpeCalibrator
import com.example.formcoach.core.trends.PersonalRpeModel
import com.example.formcoach.core.trends.RpeScale
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.StrengthEstimator
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.VbtPlainLanguage
import java.util.Locale
import kotlin.math.max

/** Everything the "How hard was that set?" sheet shows, computed once from the set + same-variation history. */
data class EffortSheetUiState(
    val exerciseName: String,
    val summary: SetVbtAndTechniqueSummary,
    val userRpe: Double?,
    val personalModel: PersonalRpeModel,
    val predictedRpe: ClosedFloatingPointRange<Double>?,
    val e1rm: E1rmEstimate?,
    val e1rmSupported: Boolean,
    val e1rmMissingReason: String?,
    val advice: EffortAdvice?,
    val fatigueLabel: String,
    val thresholds: ThresholdConfig
)

fun buildEffortSheetState(
    exerciseName: String,
    summary: SetVbtAndTechniqueSummary,
    variantHistory: List<TrendSetInput>,
    displayUnits: LoadUnits,
    thresholds: ThresholdConfig
): EffortSheetUiState {
    // Calibrate on the lifter's OTHER rated sets of this exact variation (never on the set being judged).
    val historySummaries = variantHistory
        .filter { it.variant == summary.variant && it.setId != summary.setId }
        .map { LongitudinalTrendsCalculator.summarizeSet(it, thresholds) }
        .filter { it.countedRepCount > 0 }
    val model = PersonalRpeCalibrator.build(historySummaries, thresholds)
    val predicted = PersonalRpeCalibrator.predictRange(model, summary.lastRepVelocityMpS, thresholds)

    val supported = summary.liftType in StrengthEstimator.E1RM_SUPPORTED_LIFTS
    val sameDay = historySummaries.filter {
        StrengthEstimator.dayStartMs(it.createdAtMs) == StrengthEstimator.dayStartMs(summary.createdAtMs)
    } + summary
    val e1rm = if (!supported) null else listOfNotNull(
        StrengthEstimator.fromRepsAndRpe(summary.liftType, summary.load, summary.units, summary.countedRepCount, summary.userRpe, thresholds),
        StrengthEstimator.fromLoadVelocityProfile(sameDay, thresholds)
    ).minByOrNull { it.halfWidthPct }?.let { StrengthEstimator.convert(it, displayUnits) }

    val rpe = summary.userRpe
    val missingReason = when {
        !supported || e1rm != null -> null
        summary.load == null && rpe == null -> "Add the weight and rate how hard it felt to see an estimated max."
        summary.load == null -> "Add the weight to see an estimated max."
        rpe == null -> "Rate how hard it felt (RPE 7 or higher) to see an estimated max."
        rpe < thresholds.vbtE1rmMinLoggedRpe -> "An estimated max needs a harder set (RPE 7 or higher) to be reliable."
        summary.countedRepCount + RpeScale.repsInReserve(rpe) > thresholds.vbtE1rmMaxRepsToFailure ->
            "Too far from your limit to estimate reliably (reps + reps left must be 10 or fewer)."
        else -> "Not enough information to estimate reliably yet."
    }
    return EffortSheetUiState(
        exerciseName = exerciseName,
        summary = summary,
        userRpe = rpe,
        personalModel = model,
        predictedRpe = predicted,
        e1rm = e1rm,
        e1rmSupported = supported,
        e1rmMissingReason = missingReason,
        advice = VbtPlainLanguage.effortAdvice(summary, displayUnits, thresholds),
        fatigueLabel = VbtPlainLanguage.fatigueLabel(summary.velocityLossPct, summary.liftType, thresholds),
        thresholds = thresholds
    )
}

private fun rpeTag(rpe: Double): String = "chip_rpe_" + RpeScale.chipLabel(rpe).lowercase(Locale.US).replace(".", "_")

/** One-tap "How hard was that set?" picker (RIR-based RPE). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RpeQuickPicker(
    selectedRpe: Double?,
    onSelect: (Double) -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null
) {
    Column(modifier = modifier.fillMaxWidth().testTag("rpe_quick_picker"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("How hard was that set?", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("RPE 10 = couldn't do another rep", color = Color(0xFF94A3B8), fontSize = 11.sp)
            }
            if (onDismiss != null) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("btn_rpe_not_now")) {
                    Text(if (selectedRpe == null) "Not now" else "Done", fontSize = 12.sp)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (value in RpeScale.PICKER_VALUES) {
                FilterChip(
                    selected = selectedRpe != null && kotlin.math.abs(selectedRpe - value) < 1e-6,
                    onClick = { onSelect(value) },
                    label = { Text(RpeScale.chipLabel(value), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(rpeTag(value))
                        .semantics { contentDescription = "${RpeScale.displayLabel(value)}: ${RpeScale.repsLeftDescription(value)}" }
                )
            }
        }
        if (selectedRpe != null) {
            Text(
                text = "${RpeScale.displayLabel(selectedRpe)} — ${RpeScale.repsLeftDescription(selectedRpe)}",
                color = Color(0xFF69F0AE),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("rpe_selected_description")
            )
        }
    }
}

/** Compact effort line on the Coach tab: big-slowdown warning or "more in the tank". Tap opens the details sheet. */
@Composable
fun EffortAdviceCard(advice: EffortAdvice, onOpenDetails: () -> Unit) {
    val (icon, accent) = when (advice.kind) {
        EffortAdviceKind.MORE_IN_THE_TANK -> "⚡" to Color(0xFF69F0AE)
        EffortAdviceKind.HIGH_FATIGUE -> "⚠" to Color(0xFFFFCA28)
        EffortAdviceKind.VERY_HIGH_FATIGUE -> "⚠" to Color(0xFFFF7043)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF16202C)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Open effort details") { onOpenDetails() }
            .testTag("card_effort_advice")
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(icon, color = accent, fontSize = 18.sp, modifier = Modifier.padding(end = 10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(advice.headline, color = accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(advice.detail, color = Color(0xFFE2E8F0), fontSize = 12.sp)
            }
            Text("›", color = Color(0xFF94A3B8), fontSize = 20.sp, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun SheetSectionTitle(text: String) {
    Text(
        text = text.uppercase(Locale.US),
        color = Color(0xFF94A3B8),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 6.dp).semantics { heading() }
    )
}

@Composable
private fun ExpandableExplainer(title: String, testTag: String, lines: List<String>) {
    var open by rememberSaveable(testTag) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { open = !open }
                .testTag(testTag),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (open) "▾" else "▸", color = Color(0xFF38BDF8), fontSize = 14.sp, modifier = Modifier.padding(end = 8.dp))
            Text(title, color = Color(0xFF38BDF8), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (open) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(start = 22.dp, bottom = 6.dp)) {
                lines.forEach { Text("• $it", color = Color(0xFFCBD5E1), fontSize = 12.sp) }
            }
        }
    }
}

/** Rep speed bars with the fastest rep (green ★) and the last rep (outlined) highlighted. */
@Composable
fun SlowdownMiniChart(summary: SetVbtAndTechniqueSummary, modifier: Modifier = Modifier) {
    val reps = summary.repBreakdown
    if (reps.isEmpty()) return
    val maxVel = max(0.05, reps.maxOf { it.meanVelocityMpS })
    val lastIndex = reps.last().repIndex
    Row(
        modifier = modifier.fillMaxWidth().height(96.dp).testTag("effort_slowdown_chart"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        for (r in reps) {
            val isLast = r.repIndex == lastIndex
            val color = when {
                r.isBestRep -> Color(0xFF00E676)
                isLast -> Color(0xFFFFCA28)
                else -> Color(0xFF38BDF8)
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom
            ) {
                Text(String.format(Locale.US, "%.2f", r.meanVelocityMpS), color = color, fontSize = 9.sp, maxLines = 1, softWrap = false)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height((56f * (r.meanVelocityMpS / maxVel).toFloat().coerceIn(0.12f, 1f)).dp)
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(color)
                )
                Text(
                    text = when {
                        r.isBestRep -> "R${r.repIndex}★"
                        isLast -> "Last"
                        else -> "R${r.repIndex}"
                    },
                    color = Color(0xFF94A3B8),
                    fontSize = 9.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** Four fatigue zones; the zone this set landed in is highlighted. */
@Composable
private fun FatigueZoneGauge(lossPct: Double, liftType: LiftType, thresholds: ThresholdConfig) {
    val warn = thresholds.velocityLossWarnFractionFor(liftType) * 100.0
    val zones = listOf(
        Triple("Low", "<${thresholds.vbtLowFatigueSlowdownPct.toInt()}%", Color(0xFF00E676)),
        Triple("Moderate", "${thresholds.vbtLowFatigueSlowdownPct.toInt()}–${warn.toInt()}%", Color(0xFF38BDF8)),
        Triple("High", "${warn.toInt()}–${thresholds.vbtVeryHighFatigueSlowdownPct.toInt()}%", Color(0xFFFFCA28)),
        Triple("Very high", "${thresholds.vbtVeryHighFatigueSlowdownPct.toInt()}%+", Color(0xFFFF7043))
    )
    val active = when {
        lossPct < thresholds.vbtLowFatigueSlowdownPct -> 0
        lossPct < warn -> 1
        lossPct < thresholds.vbtVeryHighFatigueSlowdownPct -> 2
        else -> 3
    }
    Row(modifier = Modifier.fillMaxWidth().testTag("effort_fatigue_gauge"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        zones.forEachIndexed { idx, (name, range, color) ->
            val on = idx == active
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (on) 10.dp else 6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (on) color else color.copy(alpha = 0.25f))
                )
                Text(name, color = if (on) color else Color(0xFF64748B), fontSize = 10.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                Text(range, color = Color(0xFF64748B), fontSize = 9.sp)
            }
        }
    }
}

/**
 * "How hard was that set?" bottom sheet (opened from the Slowdown tile / effort card).
 * Casual view on top (your rating, what bar speed says, slowdown, estimated max); the math lives in expanders.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EffortDetailsSheet(
    state: EffortSheetUiState,
    onSelectRpe: (Double) -> Unit,
    onAddWeight: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val s = state.summary
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(24.dp),
        containerColor = Color(0xFF161B22)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .testTag("sheet_effort_details"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "How hard was that set?",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        "${state.exerciseName} • ${s.countedRepCount} ${if (s.countedRepCount == 1) "rep" else "reps"}",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("btn_effort_sheet_done")) { Text("Done") }
            }

            // 1. Your rating (one tap) — this is what personalizes everything else
            SheetSectionTitle("Your rating")
            RpeQuickPicker(selectedRpe = state.userRpe, onSelect = onSelectRpe)

            // 2. What bar speed says (only once the lifter's own ratings make it reliable)
            SheetSectionTitle("What your bar speed says")
            val predicted = state.predictedRpe
            if (predicted != null) {
                Text(
                    text = "About ${PersonalRpeCalibrator.formatRange(predicted)}",
                    color = Color(0xFF38BDF8),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.testTag("effort_predicted_rpe")
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "From your last rep (%.2f m/s) and %d rated %s sets.",
                        s.lastRepVelocityMpS,
                        state.personalModel.usableSetCount,
                        state.exerciseName
                    ),
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp
                )
            } else {
                val model = state.personalModel
                Text(
                    text = if (model.isReady) {
                        "This set's speed is outside the range of your rated sets, so no estimate."
                    } else {
                        model.notReadyReason ?: "Rate a few sets to unlock bar-speed RPE estimates."
                    },
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("effort_rpe_model_status")
                )
                if (!model.isReady && model.requiredSetCount > 0) {
                    LinearProgressIndicator(
                        progress = { (model.usableSetCount.toFloat() / model.requiredSetCount).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = Color(0xFF38BDF8),
                        trackColor = Color(0xFF1E293B)
                    )
                    Text(
                        "${model.usableSetCount} of ${model.requiredSetCount} rated ${state.exerciseName} sets",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp
                    )
                }
            }

            // 3. Slowdown (always shown for 2+ reps)
            if (s.countedRepCount >= 2) {
                SheetSectionTitle("Slowdown")
                Text(
                    text = String.format(Locale.US, "%.0f%% • %s", s.velocityLossPct, state.fatigueLabel),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.testTag("effort_slowdown_headline")
                )
                Text(VbtPlainLanguage.slowdownVsFastestSentence(s), color = Color(0xFFCBD5E1), fontSize = 12.sp)
                SlowdownMiniChart(summary = s)
                FatigueZoneGauge(lossPct = s.velocityLossPct, liftType = s.liftType, thresholds = state.thresholds)
            }
            state.advice?.let { adv ->
                Surface(color = Color(0xFF0F172A), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("effort_sheet_advice")) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(adv.headline, color = Color(0xFFFFCA28).takeIf { adv.kind != EffortAdviceKind.MORE_IN_THE_TANK } ?: Color(0xFF69F0AE), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(adv.detail, color = Color(0xFFE2E8F0), fontSize = 12.sp)
                    }
                }
            }

            // 4. Estimated max — only for lifts where it can be estimated reliably (never deadlifts)
            if (state.e1rmSupported) {
                SheetSectionTitle("Estimated max (1RM)")
                val est = state.e1rm
                if (est != null) {
                    Text(
                        text = StrengthEstimator.formatRange(est),
                        color = Color(0xFF69F0AE),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.testTag("effort_e1rm_range")
                    )
                    Text(
                        text = "Estimate from ${est.basis.replaceFirstChar { it.lowercase(Locale.US) }}.",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                } else {
                    Text(
                        text = state.e1rmMissingReason ?: "",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("effort_e1rm_missing")
                    )
                    if (s.load == null) {
                        OutlinedButton(onClick = onAddWeight, modifier = Modifier.testTag("btn_effort_add_weight")) {
                            Text("+ Add weight", fontSize = 12.sp)
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF1F2937), modifier = Modifier.padding(top = 4.dp))
            ExpandableExplainer(
                title = "How these numbers work",
                testTag = "btn_effort_how_it_works",
                lines = buildList {
                    add("Slowdown = how much slower your last rep was than your fastest rep. More slowdown = more fatigue.")
                    add("RPE: 10 = no reps left, 9 = one left, 8 = two left. Your one-tap ratings teach FormCoach what your bar speed means for you.")
                    add(
                        "Bar-speed RPE unlocks after ${state.personalModel.requiredSetCount} rated sets of this exact variation " +
                            "(e.g. SSB and straight-bar squats are tracked separately), using your last-rep speed."
                    )
                    if (state.e1rmSupported) {
                        add("Estimated max uses your reps + rating (RPE chart), or bar speed at 2+ different weights on the same day. It's only shown when the range is tight.")
                    } else {
                        add("Estimated max isn't shown for this lift because it can't be estimated reliably.")
                    }
                    add("Sources: Zourdos 2016 & Helms 2016 (RPE scale), Morán-Navarro 2019 (speed vs reps left), Tuchscherer RPE chart.")
                }
            )
            ExpandableExplainer(
                title = "Why they might be off",
                testTag = "btn_effort_caveats",
                lines = listOf(
                    "Bar speed comes from the camera tracking your body, not a sensor on the bar (typically within a few hundredths of a m/s).",
                    "Speed only reflects effort when every rep is pushed up as fast as possible — slow warm-ups or tempo reps read as harder than they were.",
                    "Different variations, boxes and pauses change bar speed, so each variation is calibrated on its own."
                )
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/**
 * Trends & VBT (single variation): "Am I getting stronger?" — estimated max trend, speed at the same weight,
 * and the lifter's personal speed-at-each-RPE table. Each part shows a one-line how-to-unlock when empty.
 */
@Composable
fun StrengthAndEffortTrendCard(
    report: LongitudinalTrendReport,
    liftType: LiftType,
    exerciseName: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2631)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("trends_strength_effort_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Strength & effort — $exerciseName",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.semantics { heading() }
            )

            if (liftType in StrengthEstimator.E1RM_SUPPORTED_LIFTS) {
                SheetSectionTitle("Estimated max")
                val trend = report.e1rmTrend
                if (trend.isNotEmpty()) {
                    val latest = trend.last()
                    Text(
                        text = "${StrengthEstimator.formatRange(latest.estimate)} (${StrengthEstimator.shortDate(latest.dayStartMs)})",
                        color = Color(0xFF69F0AE),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.testTag("trends_e1rm_latest")
                    )
                    if (trend.size >= 2) {
                        val delta = latest.estimate.pointLoad - trend.first().estimate.pointLoad
                        Text(
                            text = String.format(
                                Locale.US,
                                "%s%.0f %s vs %s",
                                if (delta >= 0) "▲ +" else "▼ ",
                                delta,
                                latest.estimate.units.symbol,
                                StrengthEstimator.shortDate(trend.first().dayStartMs)
                            ),
                            color = if (delta >= 0) Color(0xFF69F0AE) else Color(0xFFFFCA28),
                            fontSize = 12.sp
                        )
                        E1rmRangeBars(trend.map { it.dayStartMs to it.estimate })
                    }
                    Text(
                        text = if (latest.estimate.method == E1rmMethod.REPS_AND_RPE) "From reps + your RPE rating." else "From bar speed at different weights.",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp
                    )
                } else {
                    Text(
                        "Add the weight and rate RPE (7+) after your sets to see your estimated max here.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("trends_e1rm_empty")
                    )
                }
            }

            SheetSectionTitle("Speed at the same weight")
            if (report.sameLoadSpeedTrend.isNotEmpty()) {
                for (series in report.sameLoadSpeedTrend) {
                    val change = series.changePct
                    Row(
                        modifier = Modifier.fillMaxWidth().testTag("trends_same_load_${series.load.toInt()}"),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            String.format(Locale.US, "%.0f %s", series.load, series.units.symbol),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            String.format(
                                Locale.US,
                                "%.2f → %.2f m/s (%s%.0f%%) • %d days",
                                series.firstVelocityMpS,
                                series.latestVelocityMpS,
                                if (change >= 0) "+" else "",
                                change,
                                series.points.size
                            ),
                            color = if (change >= 0) Color(0xFF69F0AE) else Color(0xFFFFCA28),
                            fontSize = 12.sp
                        )
                    }
                }
                Text("Faster at the same weight = you're getting stronger (fastest rep of each day).", color = Color(0xFF64748B), fontSize = 11.sp)
            } else {
                Text(
                    "Log the weight on your sets. Repeat a weight on another day to see if it moves faster — a sign you're getting stronger.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("trends_same_load_empty")
                )
            }

            SheetSectionTitle("Your speed at each RPE")
            val model = report.personalRpeModel
            if (report.rpeSpeedTable.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    listOf("RPE" to 0.8f, "Sets" to 0.6f, "Last rep" to 1f, "Set avg" to 1f).forEach { (h, w) ->
                        Text(h, color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(w))
                    }
                }
                for (row in report.rpeSpeedTable) {
                    Row(modifier = Modifier.fillMaxWidth().testTag("trends_rpe_row_${RpeScale.chipLabel(row.rpe).lowercase(Locale.US).replace(".", "_")}")) {
                        Text(RpeScale.chipLabel(row.rpe), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.8f))
                        Text("${row.setCount}", color = Color(0xFFCBD5E1), fontSize = 12.sp, modifier = Modifier.weight(0.6f))
                        Text(String.format(Locale.US, "%.2f m/s", row.meanLastRepVelocityMpS), color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(String.format(Locale.US, "%.2f m/s", row.meanSetVelocityMpS), color = Color(0xFFCBD5E1), fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
                Text(
                    "RPE describes how close your last rep was to failure, so last-rep speed is the number to watch.",
                    color = Color(0xFF64748B),
                    fontSize = 11.sp
                )
            } else {
                Text(
                    "Rate how hard each set felt on the review screen to build your personal speed-vs-RPE table.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("trends_rpe_table_empty")
                )
            }
            if (model != null) {
                Text(
                    text = if (model.isReady) {
                        "✓ Bar-speed RPE estimates unlocked (${model.usableSetCount} rated sets)."
                    } else {
                        model.notReadyReason ?: ""
                    },
                    color = if (model.isReady) Color(0xFF69F0AE) else Color(0xFFCBD5E1),
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("trends_rpe_model_status")
                )
            }
        }
    }
}

/** Estimated-max range per training day (low–high bar with the point marked). */
@Composable
private fun E1rmRangeBars(points: List<Pair<Long, E1rmEstimate>>) {
    val lo = points.minOf { it.second.lowLoad }
    val hi = points.maxOf { it.second.highLoad }
    val span = (hi - lo).coerceAtLeast(1.0)
    Column(modifier = Modifier.fillMaxWidth().testTag("trends_e1rm_bars"), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        points.takeLast(8).forEach { (day, est) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(StrengthEstimator.shortDate(day), color = Color(0xFF94A3B8), fontSize = 10.sp, modifier = Modifier.width(48.dp))
                Box(modifier = Modifier.weight(1f).height(10.dp)) {
                    val startFrac = ((est.lowLoad - lo) / span).toFloat().coerceIn(0f, 1f)
                    val widthFrac = ((est.highLoad - est.lowLoad) / span).toFloat().coerceIn(0.02f, 1f - startFrac)
                    Row(modifier = Modifier.fillMaxWidth()) {
                        if (startFrac > 0f) Spacer(modifier = Modifier.weight(startFrac))
                        Box(
                            modifier = Modifier
                                .weight(widthFrac)
                                .height(10.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(Color(0xFF69F0AE).copy(alpha = 0.55f))
                                .border(1.dp, Color(0xFF69F0AE), RoundedCornerShape(5.dp))
                        )
                        val rest = 1f - startFrac - widthFrac
                        if (rest > 0f) Spacer(modifier = Modifier.weight(rest))
                    }
                }
                Text(
                    StrengthEstimator.formatRange(est).substringBefore(" ${est.units.symbol}"),
                    color = Color(0xFFCBD5E1),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(start = 6.dp).width(64.dp)
                )
            }
        }
    }
}
