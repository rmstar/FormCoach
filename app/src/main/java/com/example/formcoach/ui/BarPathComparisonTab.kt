package com.example.formcoach.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.BarPathSampleCm
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * PRD Section 10 (OVL-3) & Section 11 (Post-Set Review -> Details › Bar Path):
 * Leads with a plain-English verdict ("Straight, efficient bar path" vs "Bar drifted on N reps" + the fix),
 * then overlays all counted reps' bar paths on one reference still, colored by rep, with per-rep ✓/⚠ chips.
 * The drift goal comes from the lift's existing threshold in Settings (no inline magic numbers).
 */
private val REP_PALETTE = listOf(
    Color(0xFF00E5FF), // Rep 1: Cyan
    Color(0xFF00E676), // Rep 2: Emerald
    Color(0xFFFFB300), // Rep 3: Amber
    Color(0xFFEA80FC), // Rep 4: Magenta
    Color(0xFFFF8A65), // Rep 5: Coral
    Color(0xFF80CBC4)  // Rep 6+: Teal
)

/** Lift-specific bar-drift goal (cm) taken from the existing Settings thresholds; null when drift is not a fault (bench J-curve). */
fun barPathDriftGoalCm(liftType: LiftType?, thresholds: ThresholdConfig): Double? = when (liftType) {
    LiftType.DEADLIFT -> thresholds.dl8MaxBarForwardDriftCm
    LiftType.BACK_SQUAT -> thresholds.sq7BarPathDeviationFlagCm
    LiftType.OVERHEAD_PRESS -> thresholds.op2MaxBarForwardMidRangeCm
    LiftType.BENCH_PRESS, null -> null
}

private fun barPathFixCue(liftType: LiftType?): String? = when (liftType) {
    LiftType.DEADLIFT -> FaultDisplayNames.directionalCueFor("DL-8", null, null)
    LiftType.BACK_SQUAT -> FaultDisplayNames.directionalCueFor("SQ-3", null, null)
    LiftType.OVERHEAD_PRESS -> FaultDisplayNames.directionalCueFor("OP-2", null, null)
    else -> null
}

@Composable
fun BarPathComparisonTab(
    reps: List<RepEntity>,
    referenceStillJpeg: ByteArray?,
    modifier: Modifier = Modifier,
    liftType: LiftType? = null,
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
) {
    val json = remember { Json { ignoreUnknownKeys = true } }
    val colors = LocalFormCoachColors.current
    val countedReps = remember(reps) { reps.filter { it.counted } }
    val driftGoalCm = barPathDriftGoalCm(liftType, thresholds)
    var showHowToRead by rememberSaveable { mutableStateOf(false) }

    val decodedTrajectories: List<Pair<RepEntity, List<BarPathSampleCm>>> = remember(countedReps) {
        countedReps.map { rep ->
            val samples = runCatching {
                json.decodeFromString(ListSerializer(BarPathSampleCm.serializer()), rep.barPathJson)
            }.getOrDefault(emptyList())
            rep to samples
        }
    }

    val backdropBitmap: ImageBitmap? = remember(referenceStillJpeg) {
        if (referenceStillJpeg == null || referenceStillJpeg.size < 32) {
            null
        } else {
            runCatching {
                BitmapFactory.decodeByteArray(referenceStillJpeg, 0, referenceStillJpeg.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("tab_content_bar_path"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Plain-English verdict first: what happened + what to do about it
        if (countedReps.isNotEmpty()) item(key = "bar_path_verdict") {
            val worstRep = countedReps.maxByOrNull { it.maxBarDeviationCm }
            val worstCm = worstRep?.maxBarDeviationCm ?: 0.0
            val overGoalCount = if (driftGoalCm != null) countedReps.count { it.maxBarDeviationCm > driftGoalCm } else 0
            val (headline, detail, accent) = when {
                driftGoalCm == null -> Triple(
                    "Bar path on bench press",
                    "The bar should travel in a slight arc back toward your shoulders as you press — that sideways movement is normal, so there's no drift score here.",
                    colors.info
                )
                overGoalCount == 0 -> Triple(
                    "✓ Straight, efficient bar path",
                    String.format(
                        Locale.US,
                        "Every rep stayed within %.1f cm of a straight line (goal: under %.0f cm). Keep doing what you're doing.",
                        worstCm,
                        driftGoalCm
                    ),
                    colors.success
                )
                else -> Triple(
                    "⚠ Bar drifted on $overGoalCount of ${countedReps.size} reps",
                    buildString {
                        append(
                            String.format(
                                Locale.US,
                                "Rep %d strayed %.1f cm off a straight line (goal: under %.0f cm).",
                                worstRep?.repIndex ?: 1,
                                worstCm,
                                driftGoalCm
                            )
                        )
                        barPathFixCue(liftType)?.let { append(" Fix: $it") }
                    },
                    colors.warning
                )
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth().testTag("bar_path_verdict_card")
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(headline, color = accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(detail, color = colors.ink, fontSize = 13.sp, lineHeight = 18.sp)
                    Text(
                        text = if (showHowToRead) "Hide how to read this chart ▴" else "How to read this chart ▾",
                        color = colors.accent,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .clickable { showHowToRead = !showHowToRead }
                            .testTag("btn_bar_path_how_to_read")
                    )
                    if (showHowToRead) {
                        Text(
                            text = "Each colored line traces one rep's bar, filmed from the side. The dashed line is a perfectly vertical path — the closer your lines hug it, the less energy you waste moving the bar sideways. The dot marks the bottom (or top) turnaround.",
                            color = colors.mutedInk,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }

        item(key = "bar_path_chart") {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(Color(0xFF0D131A), RoundedCornerShape(12.dp))
                .testTag("bar_path_comparison_box")
        ) {
            if (backdropBitmap != null) {
                Image(
                    bitmap = backdropBitmap,
                    contentDescription = "Set reference keyframe backdrop",
                    contentScale = ContentScale.Crop,
                    alpha = 0.38f,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Canvas(modifier = Modifier.fillMaxSize().testTag("bar_path_comparison_canvas")) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas

                val centerX = w * 0.5f
                val bottomY = h * 0.86f
                val topY = h * 0.12f

                // Dashed vertical plumb reference line at Δx = 0 cm
                drawLine(
                    color = Color(0x99FFFFFF),
                    start = Offset(centerX, topY * 0.5f),
                    end = Offset(centerX, h * 0.94f),
                    strokeWidth = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                )

                val allSamples = decodedTrajectories.flatMap { it.second }
                val maxAbsXCm = max(12.0, allSamples.maxOfOrNull { abs(it.xCm) } ?: 12.0)
                val rawMinYCm = allSamples.minOfOrNull { it.yCm } ?: 0.0
                val rawMaxYCm = allSamples.maxOfOrNull { it.yCm } ?: 55.0
                val spanYCm = max(35.0, rawMaxYCm - rawMinYCm)
                val xScalePxPerCm = (w * 0.36f) / maxAbsXCm.toFloat()
                val plotHeightPx = bottomY - topY
                val isTopDownLift = abs(rawMinYCm) > abs(rawMaxYCm)

                fun mapYToCanvas(yCm: Double): Float {
                    val normalizedFromBottom = ((yCm - rawMinYCm) / spanYCm).toFloat().coerceIn(0f, 1f)
                    return (bottomY - normalizedFromBottom * plotHeightPx).coerceIn(8f, h - 8f)
                }

                decodedTrajectories.forEachIndexed { idx, (_, samples) ->
                    if (samples.size >= 2) {
                        val repColor = REP_PALETTE[idx % REP_PALETTE.size]
                        val path = Path()
                        samples.forEachIndexed { sIdx, pt ->
                            val px = (centerX + pt.xCm.toFloat() * xScalePxPerCm).coerceIn(8f, w - 8f)
                            val py = mapYToCanvas(pt.yCm)
                            if (sIdx == 0) {
                                path.moveTo(px, py)
                            } else {
                                path.lineTo(px, py)
                            }
                        }
                        drawPath(
                            path = path,
                            color = repColor,
                            style = Stroke(width = 5.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                        val turnaroundPt = if (isTopDownLift) {
                            samples.minByOrNull { it.yCm } ?: samples.last()
                        } else {
                            samples.maxByOrNull { it.yCm } ?: samples.last()
                        }
                        val turnX = (centerX + turnaroundPt.xCm.toFloat() * xScalePxPerCm).coerceIn(8f, w - 8f)
                        val turnY = mapYToCanvas(turnaroundPt.yCm)
                        drawCircle(color = repColor, radius = 7f, center = Offset(turnX, turnY))
                    }
                }
            }

            Text(
                text = "Dashed line = perfectly straight path",
                color = Color(0xFFB0BEC5),
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
            )
        }

        }

        if (countedReps.isEmpty()) {
            item(key = "bar_path_empty") {
                Text("No counted reps recorded in this set.", color = colors.mutedInk, fontSize = 13.sp)
            }
        } else {
            run {
                itemsIndexed(countedReps, key = { _, r -> "bar_path_rep_${r.id}" }) { idx, rep ->
                    val swatchColor = REP_PALETTE[idx % REP_PALETTE.size]
                    val withinGoal = driftGoalCm == null || rep.maxBarDeviationCm <= driftGoalCm
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.hairline),
                        modifier = Modifier.fillMaxWidth().testTag("bar_path_rep_row_${rep.repIndex}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .background(swatchColor, CircleShape)
                                )
                                Column {
                                    Text(
                                        text = "Rep ${rep.repIndex}",
                                        color = colors.ink,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "%.0f cm bar travel • %.2f m/s",
                                            rep.romCm,
                                            rep.meanVelocityMpS
                                        ),
                                        color = colors.mutedInk,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            Text(
                                text = when {
                                    driftGoalCm == null -> String.format(Locale.US, "%.1f cm sideways", rep.maxBarDeviationCm)
                                    withinGoal -> String.format(Locale.US, "✓ Straight • %.1f cm", rep.maxBarDeviationCm)
                                    else -> String.format(Locale.US, "⚠ Drifted • %.1f cm", rep.maxBarDeviationCm)
                                },
                                color = when {
                                    driftGoalCm == null -> colors.mutedInk
                                    withinGoal -> colors.success
                                    else -> colors.warning
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                modifier = Modifier.testTag("bar_path_drift_${rep.repIndex}")
                            )
                        }
                    }
                }
            }
        }
    }
}
