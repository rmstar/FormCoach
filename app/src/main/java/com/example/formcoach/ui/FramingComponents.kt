package com.example.formcoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.FramingStatus

/**
 * Section 6 (FRM-1..6) & Section 11.2 #3:
 * Visual sagittal camera-placement diagram on Set Setup showing ideal camera height,
 * 2.5–4.0 m distance, and 70°–110° side/oblique view for the selected lift.
 */
@Composable
fun FramingGuideCard(
    liftType: LiftType,
    uploadPolicy: UploadPolicy,
    modifier: Modifier = Modifier
) {
    val recommendedHeight = when (liftType) {
        LiftType.DEADLIFT -> "Hip-to-knee height (70–90 cm) • Strict side (90°)"
        LiftType.BACK_SQUAT -> "Hip height (85–100 cm) • Side or 15° front-oblique"
        LiftType.BENCH_PRESS -> "Bench-pad height (55–75 cm) • Side view of shoulder, hips & lockout"
        LiftType.OVERHEAD_PRESS -> "Chest height (110–130 cm) • ≥ 1.2× arm reach overhead"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF18222C)),
        modifier = modifier.fillMaxWidth().testTag("framing_guide_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Camera Placement Guide",
                color = Color(0xFF00E5FF),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .testTag("framing_guide_canvas")
            ) {
                val floorY = size.height * 0.86f
                // Gym floor
                drawLine(
                    color = Color(0xFF546E7A),
                    start = Offset(16f, floorY),
                    end = Offset(size.width - 16f, floorY),
                    strokeWidth = 3f
                )
                // Phone tripod icon on left
                val camX = size.width * 0.14f
                val camY = size.height * 0.50f
                drawLine(Color(0xFF90A4AE), Offset(camX, camY + 8f), Offset(camX - 10f, floorY), 2.5f)
                drawLine(Color(0xFF90A4AE), Offset(camX, camY + 8f), Offset(camX + 10f, floorY), 2.5f)
                drawCircle(Color(0xFF00E5FF), radius = 8f, center = Offset(camX, camY))

                // Lifter + barbell sagittal silhouette on right
                val lifterX = size.width * 0.78f
                val headY = if (liftType == LiftType.OVERHEAD_PRESS) size.height * 0.34f else size.height * 0.20f
                val fovTopY = if (liftType == LiftType.OVERHEAD_PRESS) size.height * 0.06f else headY - 8f
                // FOV cone
                drawLine(
                    color = Color(0x5500E676),
                    start = Offset(camX + 8f, camY),
                    end = Offset(lifterX, fovTopY),
                    strokeWidth = 2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
                )
                drawLine(
                    color = Color(0x5500E676),
                    start = Offset(camX + 8f, camY),
                    end = Offset(lifterX, floorY),
                    strokeWidth = 2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
                )
                // Distance line 2.5 - 4.0 m
                drawLine(
                    color = Color(0xFFFFB300),
                    start = Offset(camX + 18f, floorY - 12f),
                    end = Offset(lifterX - 18f, floorY - 12f),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round
                )
                // Stick lifter + plate
                if (liftType == LiftType.BENCH_PRESS) {
                    val padY = floorY * 0.68f
                    drawLine(Color(0xFF90A4AE), Offset(lifterX - 28f, padY), Offset(lifterX + 18f, padY), 4f)
                    drawLine(Color(0xFF90A4AE), Offset(lifterX - 22f, padY), Offset(lifterX - 22f, floorY), 2.5f)
                    drawLine(Color(0xFF90A4AE), Offset(lifterX + 10f, padY), Offset(lifterX + 10f, floorY), 2.5f)
                    drawCircle(Color.White, radius = 5.5f, center = Offset(lifterX - 26f, padY - 6f))
                    drawLine(Color.White, Offset(lifterX - 20f, padY - 5f), Offset(lifterX + 12f, padY - 5f), 3.5f)
                    drawLine(Color.White, Offset(lifterX + 12f, padY - 5f), Offset(lifterX + 20f, floorY), 3.2f)
                    val lockoutY = size.height * 0.20f
                    drawLine(Color.White, Offset(lifterX - 14f, padY - 5f), Offset(lifterX - 14f, lockoutY), 3.2f)
                    drawCircle(Color(0xFF00E676), radius = 9.5f, center = Offset(lifterX - 14f, lockoutY))
                } else {
                    drawCircle(Color.White, radius = 6f, center = Offset(lifterX, headY))
                    drawLine(Color.White, Offset(lifterX, headY + 6f), Offset(lifterX - 4f, floorY * 0.62f), 3.5f)
                    drawLine(Color.White, Offset(lifterX - 4f, floorY * 0.62f), Offset(lifterX, floorY), 3.5f)
                    if (liftType == LiftType.OVERHEAD_PRESS) {
                        val overheadBarY = size.height * 0.14f
                        drawLine(
                            color = Color(0xAA00E676),
                            start = Offset(lifterX - 24f, size.height * 0.06f),
                            end = Offset(lifterX + 24f, size.height * 0.06f),
                            strokeWidth = 2.5f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
                        )
                        drawLine(Color.White, Offset(lifterX, headY + 8f), Offset(lifterX + 2f, overheadBarY), 3.2f)
                        drawCircle(Color(0xFF00E676), radius = 9f, center = Offset(lifterX + 2f, overheadBarY))
                    } else {
                        drawCircle(Color(0xFF00E676), radius = 11f, center = Offset(lifterX + 12f, floorY * 0.65f))
                    }
                }
            }

            Text(
                text = "Distance: 2.5–4.0 m • $recommendedHeight",
                color = Color(0xFFD1D5DB),
                fontSize = 13.sp
            )
        }
    }
}

/**
 * Section 6 (FRM-1..6) & Section 16 M1:
 * Framing Assistant checklist card (visual icons + big state banner; no spoken framing cues in M1).
 */
@Composable
fun FramingChecklistCard(
    framingStatus: FramingStatus?,
    modifier: Modifier = Modifier
) {
    val state = framingStatus?.overallState ?: FramingOverallState.AMBER
    val bannerBg = when {
        framingStatus == null -> Color(0xCC161B22)
        state == FramingOverallState.GREEN -> Color(0xCC064E3B)
        state == FramingOverallState.AMBER -> Color(0xCC451A03)
        else -> Color(0xCC450A0A)
    }
    val bannerAccent = when {
        framingStatus == null -> Color(0xFF90CAF9)
        state == FramingOverallState.GREEN -> Color(0xFF00E676)
        state == FramingOverallState.AMBER -> Color(0xFFFFCA28)
        else -> Color(0xFFFF5252)
    }
    val statusHeadline = when {
        framingStatus == null -> "Point camera at lifting area"
        state == FramingOverallState.GREEN -> "✓ Side view framed"
        state == FramingOverallState.AMBER -> "Almost framed"
        else -> "Step into full side view"
    }
    val helperDetail = framingStatus?.guidanceMessage ?: when {
        framingStatus == null -> "Stand 2.5–4 m away with head & feet in frame"
        state == FramingOverallState.GREEN -> "Tap Record when ready"
        state == FramingOverallState.AMBER -> "Check side angle & lighting"
        else -> "Ensure head to feet are visible"
    }

    Surface(
        color = bannerBg,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().testTag("framing_checklist_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusHeadline,
                    color = bannerAccent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("framing_overall_state")
                )
                Text(
                    text = helperDetail,
                    color = Color(0xFFE5E7EB),
                    fontSize = 12.sp
                )
            }

            if (framingStatus != null && state != FramingOverallState.GREEN) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FramingCheckChip("Full Body", framingStatus.fullBodyVisible)
                    FramingCheckChip("Side View", framingStatus.sideViewDetected)
                    FramingCheckChip("Distance", framingStatus.distanceOk)
                    FramingCheckChip("Overhead", framingStatus.barRegionVisible)
                    FramingCheckChip("Lighting", framingStatus.lightingOk)
                }
            }
        }
    }
}

@Composable
private fun FramingCheckChip(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if (ok) "✓" else "!",
            color = if (ok) Color(0xFF00E676) else Color(0xFFFFB300),
            fontWeight = FontWeight.ExtraBold,
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.width(2.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp
        )
    }
}
