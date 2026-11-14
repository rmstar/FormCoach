package com.example.formcoach.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.remember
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
import com.example.formcoach.core.gemini.BarPathSampleCm
import com.example.formcoach.data.db.RepEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * PRD Section 10 (OVL-3) & Section 11 (Post-Set Review -> Bar Path tab):
 * Overlays all counted reps' bar paths on one reference still from the set, colored by rep index,
 * with a vertical plumb line through start/midfoot and per-rep horizontal deviation listed below.
 */
private val REP_PALETTE = listOf(
    Color(0xFF00E5FF), // Rep 1: Cyan
    Color(0xFF00E676), // Rep 2: Emerald
    Color(0xFFFFB300), // Rep 3: Amber
    Color(0xFFEA80FC), // Rep 4: Magenta
    Color(0xFFFF8A65), // Rep 5: Coral
    Color(0xFF80CBC4)  // Rep 6+: Teal
)

@Composable
fun BarPathComparisonTab(
    reps: List<RepEntity>,
    referenceStillJpeg: ByteArray?,
    modifier: Modifier = Modifier
) {
    val json = remember { Json { ignoreUnknownKeys = true } }
    val countedReps = remember(reps) { reps.filter { it.counted } }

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

    Column(
        modifier = modifier.fillMaxSize().testTag("tab_content_bar_path"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Bar path across reps",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp
        )
        Text(
            text = "Shows vertical bar travel (top-to-bottom) and horizontal drift away from a straight vertical line from each rep's start position.",
            color = Color(0xFF94A3B8),
            fontSize = 12.sp
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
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
                text = "Dashed line = straight vertical path from start • Dot = bottom / lockout turnaround",
                color = Color(0xFFB0BEC5),
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
            )
        }

        if (countedReps.isEmpty()) {
            Text("No counted reps recorded in this set.", color = Color(0xFFB0BEC5), fontSize = 13.sp)
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(countedReps) { idx, rep ->
                    val swatchColor = REP_PALETTE[idx % REP_PALETTE.size]
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF18222C)),
                        modifier = Modifier.fillMaxWidth().testTag("bar_path_rep_row_${rep.repIndex}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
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
                                        text = "Rep #${rep.repIndex}",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "Vertical travel: %.0f cm • Upward speed: %.2f m/s",
                                            rep.romCm,
                                            rep.meanVelocityMpS
                                        ),
                                        color = Color(0xFFB0BEC5),
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Text(
                                text = String.format(Locale.US, "Horiz. drift: %.1f cm", rep.maxBarDeviationCm),
                                color = if (rep.maxBarDeviationCm > 6.0) Color(0xFFFF8A65) else Color(0xFF00E676),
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
