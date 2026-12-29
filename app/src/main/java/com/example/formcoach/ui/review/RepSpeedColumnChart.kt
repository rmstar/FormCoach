package com.example.formcoach.ui.review

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.trends.SetVbtAndTechniqueSummary
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Formats clip-relative milliseconds as `m:ss.s` for `See rep N · mm:ss.s` and phase captions. */
fun formatClipTimeWithTenth(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalTenths = (safe + 50L) / 100L
    val mins = totalTenths / 600L
    val secs = (totalTenths % 600L) / 10L
    val tenths = totalTenths % 10L
    return String.format(Locale.US, "%d:%02d.%d", mins, secs, tenths)
}

/**
 * Shared zero-baseline vertical column rep-speed chart (`M_UX4`, Stitch `511482c1fb0243d9a0eaa5dc3cc238dc`):
 * - Every column rises strictly from `0.00 m/s` with height proportional to `meanVelocityMpS / maxVel`
 *   (no artificial floor and no inline text inside bars distorting bar lengths).
 * - Fastest rep is highlighted in cobalt (`colors.accentFill`); remaining reps use `colors.chartMuted`.
 * - Each column is tappable (`>= 48 dp` tall) with TalkBack description; tapping reveals that rep's summary.
 */
@Composable
fun RepSpeedColumnChart(
    summary: SetVbtAndTechniqueSummary,
    onWatchRep: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val reps = summary.repBreakdown
    if (reps.isEmpty()) return
    val colors = LocalFormCoachColors.current
    val maxVel = max(0.05, reps.maxOf { it.meanVelocityMpS.coerceAtLeast(0.0) })
    val maxBarHeightDp = 96f
    var selectedRepIndex by rememberSaveable(summary.setId, reps.size) {
        mutableIntStateOf(reps.firstOrNull { it.isBestRep }?.repIndex ?: reps.first().repIndex)
    }

    Surface(
        color = colors.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier
            .fillMaxWidth()
            .testTag("details_rep_speed_chart")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Rep speed (m/s)",
                    color = colors.ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                val loss = summary.velocityLossPctOrNull
                Text(
                    text = if (loss != null) {
                        String.format(Locale.US, "%.0f%% speed loss", loss)
                    } else {
                        "Single rep"
                    },
                    color = colors.mutedInk,
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("details_rep_speed_loss_label")
                )
            }
            Text(
                text = "Average upward speed per rep from a shared zero baseline. Cobalt = fastest rep.",
                color = colors.mutedInk,
                fontSize = 11.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                for (rep in reps) {
                    val v = rep.meanVelocityMpS.coerceAtLeast(0.0)
                    val frac = (v / maxVel).toFloat().coerceIn(0f, 1f)
                    val barHeight = (maxBarHeightDp * frac).dp
                    val isSel = rep.repIndex == selectedRepIndex
                    val barColor = when {
                        rep.isBestRep -> colors.accentFill
                        isSel -> colors.ink
                        else -> colors.chartMuted
                    }
                    val label = String.format(Locale.US, "%.2f", v)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { selectedRepIndex = rep.repIndex }
                            .semantics {
                                selected = isSel
                                contentDescription = "Rep ${rep.repIndex}: $label meters per second" +
                                    if (rep.isBestRep) ", fastest rep" else ""
                            }
                            .testTag("rep_speed_col_${rep.repIndex}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        Text(
                            text = label,
                            color = if (rep.isBestRep) colors.accent else colors.ink,
                            fontSize = 10.sp,
                            fontWeight = if (rep.isBestRep || isSel) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center
                        )
                        Box(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .fillMaxWidth(0.72f)
                                .height(maxBarHeightDp.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(barHeight)
                                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                    .background(barColor)
                                    .testTag("rep_speed_bar_${rep.repIndex}")
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.hairline)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (rep in reps) {
                    Text(
                        text = if (rep.isBestRep) "R${rep.repIndex}★" else "R${rep.repIndex}",
                        color = if (rep.isBestRep) colors.accent else colors.mutedInk,
                        fontSize = 11.sp,
                        fontWeight = if (rep.isBestRep) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val selectedRep = reps.firstOrNull { it.repIndex == selectedRepIndex }
            if (selectedRep != null) {
                Surface(
                    color = colors.cardSubtle,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("details_rep_speed_selected")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val vsBest = if (selectedRep.isBestRep || selectedRep.velocityDropFromBestPct < 0.5) {
                            "fastest rep"
                        } else {
                            String.format(Locale.US, "-%.0f%% vs fastest", selectedRep.velocityDropFromBestPct)
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "Rep %d · %.2f m/s (%s) · %.0f cm ROM",
                                selectedRep.repIndex,
                                selectedRep.meanVelocityMpS,
                                vsBest,
                                selectedRep.romCm
                            ),
                            color = colors.ink,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        if (onWatchRep != null) {
                            Text(
                                text = "Watch",
                                color = colors.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .widthIn(min = 48.dp)
                                    .clickable(role = Role.Button) { onWatchRep(selectedRep.repIndex) }
                                    .padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Per-rep squat depth offset strip (`M_UX4`, `DPT-4`):
 * Rendered ONLY when `thresholds.phoneMeasuresSquatDepth` is explicitly enabled and `liftType == BACK_SQUAT`.
 */
@Composable
fun RepDepthOffsetStrip(
    summary: SetVbtAndTechniqueSummary,
    modifier: Modifier = Modifier
) {
    val reps = summary.repBreakdown
    val measured = reps.count { it.squatDepthRelativeToKneeCm != null }
    if (reps.isEmpty() || measured == 0) return
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("details_squat_depth_strip")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Squat depth ($measured of ${reps.size} measured reps)",
                color = colors.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (rep in reps) {
                    val d = rep.squatDepthRelativeToKneeCm
                    val text = when {
                        d == null -> "–"
                        d <= -1.5 -> "-${abs(d).roundToInt()}"
                        d <= 1.5 -> "0"
                        else -> "+${abs(d).roundToInt()}"
                    }
                    val tint = when {
                        d == null -> colors.mutedInk
                        d <= 1.5 -> colors.success
                        else -> colors.warning
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(text, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text("R${rep.repIndex}", color = colors.mutedInk, fontSize = 10.sp)
                    }
                }
            }
            Text(
                text = "Centimeters relative to knee level (negative = below parallel; unmeasured shown as –).",
                color = colors.mutedInk,
                fontSize = 11.sp
            )
        }
    }
}
