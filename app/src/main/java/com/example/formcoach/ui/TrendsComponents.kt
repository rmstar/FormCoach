package com.example.formcoach.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.core.trends.VbtPlainLanguage
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Post-Set Review VBT helpers retained after `M_UX3` moved History / Trends & VBT / Compare sets
 * into `ui/trends/`. Migrated to Editorial Minimal in `M_UX4`.
 */
@Composable
fun SetReviewVbtSummaryAndTable(
    summary: SetVbtAndTechniqueSummary
) {
    if (summary.countedRepCount == 0) return
    val colors = LocalFormCoachColors.current
    var showRepTable by rememberSaveable { mutableStateOf(true) }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = Modifier.fillMaxWidth().testTag("review_vbt_summary_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Bar Speed & Effort • ${plainEffortSummary(summary)}",
                        color = colors.ink,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = if (summary.countedRepCount >= 2 && summary.velocityLossPctOrNull != null) {
                            String.format(
                                Locale.US,
                                "Avg %.2f m/s • 1st rep %.2f • Last rep %.2f m/s • %.0f cm ROM\n%s",
                                summary.meanSetVelocityMpS,
                                summary.firstRepVelocityMpS,
                                summary.lastRepVelocityMpS,
                                summary.meanRomCm,
                                VbtPlainLanguage.slowdownVsFastestSentence(summary)
                            )
                        } else {
                            String.format(
                                Locale.US,
                                "Avg %.2f m/s • %.0f cm ROM",
                                summary.meanSetVelocityMpS,
                                summary.meanRomCm
                            )
                        },
                        color = colors.mutedInk,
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
                HorizontalDivider(color = colors.hairline)

                // Each row is one rep, so "average" here is within that rep (the set average is in the line above)
                Text(
                    text = VbtPlainLanguage.REP_TABLE_EXPLAINER,
                    color = colors.mutedInk,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.testTag("vbt_rep_table_explainer")
                )

                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("Rep", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.7f), maxLines = 1, softWrap = false)
                    Text("Speed m/s", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.95f), maxLines = 1, softWrap = false)
                    Text("vs best", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f), maxLines = 1, softWrap = false)
                    Text("ROM", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f), maxLines = 1, softWrap = false)
                    Text("Up Time", color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.85f), maxLines = 1, softWrap = false)
                }

                for (r in summary.repBreakdown) {
                    val badge = if (r.isBestRep) "★" else ""
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("vbt_rep_row_${r.repIndex}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "R${r.repIndex}$badge",
                            color = if (r.isBestRep) colors.accent else colors.ink,
                            fontSize = 12.sp,
                            fontWeight = if (r.isBestRep) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.7f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", r.meanVelocityMpS),
                            color = colors.ink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.95f)
                        )
                        Text(
                            text = if (r.velocityDropFromBestPct < 0.5) "Best" else String.format(Locale.US, "-%.0f%%", r.velocityDropFromBestPct),
                            color = when {
                                r.velocityDropFromBestPct < 0.5 -> colors.accent
                                r.velocityDropFromBestPct > 20.0 -> colors.warning
                                else -> colors.mutedInk
                            },
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.8f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.0fcm", r.romCm),
                            color = colors.ink,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(0.8f)
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fs", r.concentricSec),
                            color = colors.mutedInk,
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
    val colors = LocalFormCoachColors.current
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
                    color = colors.mutedInk,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp).testTag("review_timestamp_header")
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (rpeChipLabel != null) {
                Surface(
                    color = if (rpeChipLabel.startsWith("+")) colors.cardSubtle else colors.accentSoft,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, if (rpeChipLabel.startsWith("+")) colors.hairline else colors.accent.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .clickable { onRpeChipClick() }
                        .testTag("chip_post_set_rpe")
                ) {
                    Text(
                        text = rpeChipLabel,
                        color = colors.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Surface(
                color = if (currentLoad != null) colors.accentSoft else colors.cardSubtle,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (currentLoad != null) colors.accent.copy(alpha = 0.35f) else colors.hairline),
                modifier = Modifier
                    .clickable { editing = true }
                    .testTag("chip_post_set_log_weight")
            ) {
                val lbl = currentLoad?.let {
                    String.format(Locale.US, "%.0f %s ✎", it, selectedUnits.symbol)
                } ?: "+ Add Weight"
                Text(
                    text = lbl,
                    color = colors.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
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
                    Text("Empty Bar ($emptyBarVal ${selectedUnits.symbol})", color = colors.accent, fontSize = 11.sp)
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
                        Text("Clear Weight", color = colors.danger, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}


/**
 * Effort wording from the within-set slowdown only. Numeric reps-in-reserve / RPE are shown only once the lifter's
 * own ratings calibrate them (PersonalRpeCalibrator) — generic speed-to-RIR guesses are not shown (CUE-7).
 */
private fun plainEffortSummary(summary: SetVbtAndTechniqueSummary): String {
    val loss = summary.velocityLossPctOrNull
    return if (summary.countedRepCount < 2 || loss == null) {
        "Single rep"
    } else {
        String.format(
            Locale.US,
            "%s (%.0f%% slowdown)",
            VbtPlainLanguage.fatigueLabel(loss, summary.liftType),
            loss
        )
    }
}

