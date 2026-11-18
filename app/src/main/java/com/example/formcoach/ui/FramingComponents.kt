package com.example.formcoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.FramingStatus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Section 6 (FRM-1..6) & Section 11.2 #3:
 * Lift-specific camera-placement & angle guide showing both:
 * 1. Side-view height & distance diagram, and
 * 2. Top-down bird's-eye angle diagram highlighting the optimal camera angle arc for MediaPipe pose accuracy.
 */
@Composable
fun FramingGuideCard(
    liftType: LiftType,
    uploadPolicy: UploadPolicy = UploadPolicy.WIFI_ONLY,
    modifier: Modifier = Modifier
) {
    val guide = FramingEvaluator.cameraSetupGuideFor(liftType)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF18222C)),
        modifier = modifier.fillMaxWidth().testTag("framing_guide_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${liftType.displayName} Camera Setup",
                    color = Color(0xFF00E5FF),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Surface(
                    color = Color(0xFF064E3B),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = guide.optimalAngleBadge,
                        color = Color(0xFF6EE7B7),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Dual visual guide: [Side Height & Distance]  +  [Top-Down Optimal Angle Arc]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = Color(0xFF0F172A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1.15f)
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Side height & distance",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("framing_guide_canvas")
                        ) {
                            val floorY = size.height * 0.86f
                            drawLine(
                                color = Color(0xFF546E7A),
                                start = Offset(10f, floorY),
                                end = Offset(size.width - 10f, floorY),
                                strokeWidth = 3f
                            )
                            val camX = size.width * 0.16f
                            val camY = when (liftType) {
                                LiftType.BENCH_PRESS -> size.height * 0.62f
                                LiftType.OVERHEAD_PRESS -> size.height * 0.42f
                                else -> size.height * 0.52f
                            }
                            drawLine(Color(0xFF90A4AE), Offset(camX, camY + 6f), Offset(camX - 9f, floorY), 2.5f)
                            drawLine(Color(0xFF90A4AE), Offset(camX, camY + 6f), Offset(camX + 9f, floorY), 2.5f)
                            drawCircle(Color(0xFF00E5FF), radius = 7f, center = Offset(camX, camY))

                            val lifterX = size.width * 0.78f
                            val headY = if (liftType == LiftType.OVERHEAD_PRESS) size.height * 0.34f else size.height * 0.20f
                            val fovTopY = if (liftType == LiftType.OVERHEAD_PRESS) size.height * 0.06f else headY - 6f
                            drawLine(
                                color = Color(0x5500E676),
                                start = Offset(camX + 7f, camY),
                                end = Offset(lifterX, fovTopY),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
                            )
                            drawLine(
                                color = Color(0x5500E676),
                                start = Offset(camX + 7f, camY),
                                end = Offset(lifterX, floorY),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
                            )
                            drawLine(
                                color = Color(0xFFFFB300),
                                start = Offset(camX + 16f, floorY - 10f),
                                end = Offset(lifterX - 16f, floorY - 10f),
                                strokeWidth = 3f,
                                cap = StrokeCap.Round
                            )
                            if (liftType == LiftType.BENCH_PRESS) {
                                val padY = floorY * 0.68f
                                drawLine(Color(0xFF90A4AE), Offset(lifterX - 24f, padY), Offset(lifterX + 16f, padY), 4f)
                                drawLine(Color(0xFF90A4AE), Offset(lifterX - 18f, padY), Offset(lifterX - 18f, floorY), 2.5f)
                                drawLine(Color(0xFF90A4AE), Offset(lifterX + 8f, padY), Offset(lifterX + 8f, floorY), 2.5f)
                                drawCircle(Color.White, radius = 5f, center = Offset(lifterX - 22f, padY - 6f))
                                drawLine(Color.White, Offset(lifterX - 16f, padY - 5f), Offset(lifterX + 10f, padY - 5f), 3.2f)
                                val lockoutY = size.height * 0.20f
                                drawLine(Color.White, Offset(lifterX - 12f, padY - 5f), Offset(lifterX - 12f, lockoutY), 3f)
                                drawCircle(Color(0xFF00E676), radius = 8f, center = Offset(lifterX - 12f, lockoutY))
                            } else {
                                drawCircle(Color.White, radius = 5.5f, center = Offset(lifterX, headY))
                                drawLine(Color.White, Offset(lifterX, headY + 6f), Offset(lifterX - 3f, floorY * 0.62f), 3.2f)
                                drawLine(Color.White, Offset(lifterX - 3f, floorY * 0.62f), Offset(lifterX, floorY), 3.2f)
                                if (liftType == LiftType.OVERHEAD_PRESS) {
                                    val overheadBarY = size.height * 0.14f
                                    drawLine(Color.White, Offset(lifterX, headY + 7f), Offset(lifterX + 2f, overheadBarY), 3f)
                                    drawCircle(Color(0xFF00E676), radius = 7.5f, center = Offset(lifterX + 2f, overheadBarY))
                                } else {
                                    drawCircle(Color(0xFF00E676), radius = 9.5f, center = Offset(lifterX + 8f, floorY * 0.58f))
                                }
                            }
                        }
                    }
                }

                // Bird's-eye top-down camera angle diagram
                Surface(
                    color = Color(0xFF0F172A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Top-down angle",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("framing_angle_topdown_canvas")
                        ) {
                            // Lifter at top-center facing DOWN (90° screen = 0° front of lifter; 180° screen = 90° left side)
                            val cx = size.width * 0.62f
                            val cy = size.height * 0.28f
                            val radius = minOf(size.width * 0.50f, size.height * 0.62f)

                            // Barbell shaft + plates from overhead
                            drawLine(
                                color = Color(0xFF94A3B8),
                                start = Offset(cx - 22f, cy),
                                end = Offset(cx + 22f, cy),
                                strokeWidth = 3f
                            )
                            drawLine(Color(0xFF38BDF8), Offset(cx - 18f, cy - 7f), Offset(cx - 18f, cy + 7f), 4f)
                            drawLine(Color(0xFF38BDF8), Offset(cx + 18f, cy - 7f), Offset(cx + 18f, cy + 7f), 4f)
                            drawCircle(Color.White, radius = 5.5f, center = Offset(cx, cy))
                            // Facing arrow (front = downward)
                            drawLine(
                                color = Color(0x88FFFFFF),
                                start = Offset(cx, cy + 7f),
                                end = Offset(cx, cy + 20f),
                                strokeWidth = 2f
                            )

                            // Map lifter angle (0°=front=down=90° canvas, 90°=side=left=180° canvas)
                            val startCanvasDeg = 90f + guide.recommendedAngleDegRange.first
                            val sweepCanvasDeg = (guide.recommendedAngleDegRange.second - guide.recommendedAngleDegRange.first)
                                .coerceAtLeast(12f)
                            drawArc(
                                color = Color(0x4400E676),
                                startAngle = startCanvasDeg,
                                sweepAngle = sweepCanvasDeg,
                                useCenter = true,
                                topLeft = Offset(cx - radius, cy - radius),
                                size = Size(radius * 2f, radius * 2f)
                            )
                            drawArc(
                                color = Color(0xFF00E676),
                                startAngle = startCanvasDeg,
                                sweepAngle = sweepCanvasDeg,
                                useCenter = false,
                                topLeft = Offset(cx - radius, cy - radius),
                                size = Size(radius * 2f, radius * 2f),
                                style = Stroke(width = 4f, cap = StrokeCap.Round)
                            )

                            // Ideal camera dot at midpoint of recommended arc
                            val midRad = ((startCanvasDeg + sweepCanvasDeg * 0.5f) * PI / 180.0)
                            val camDotX = cx + (radius * cos(midRad)).toFloat()
                            val camDotY = cy + (radius * sin(midRad)).toFloat()
                            drawCircle(Color(0xFF00E5FF), radius = 6.5f, center = Offset(camDotX, camDotY))
                        }
                    }
                }
            }

            Text(
                text = "Height & distance: ${guide.heightRecommendation} • ${guide.distanceRecommendation}",
                color = Color(0xFFE2E8F0),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Why this angle works best: ${guide.poseAccuracyReason}",
                color = Color(0xFFCBD5E1),
                fontSize = 12.sp
            )
            Text(
                text = "Avoid: ${guide.avoidTip}",
                color = Color(0xFFFFCA28),
                fontSize = 12.sp
            )
            guide.alternateViewNote?.let { altNote ->
                Text(
                    text = altNote,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp
                )
            }
        }
    }
}

/**
 * Section 6 (FRM-1..6) & Section 16 M1:
 * Live Framing Assistant banner on the Camera screen showing real-time checklist status,
 * lift-specific optimal camera angle guidance, and a 1-tap `Angle Tips ⓘ` sheet trigger.
 */
@Composable
fun FramingChecklistCard(
    framingStatus: FramingStatus?,
    liftType: LiftType = LiftType.DEADLIFT,
    isRecording: Boolean = false,
    onShowAngleGuide: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val guide = FramingEvaluator.cameraSetupGuideFor(liftType)
    val state = framingStatus?.overallState ?: FramingOverallState.AMBER
    val squatObliqueOk = liftType == LiftType.BACK_SQUAT &&
        framingStatus != null &&
        framingStatus.fullBodyVisible &&
        framingStatus.distanceOk &&
        framingStatus.lightingOk &&
        framingStatus.viewAngle == CameraViewAngle.OBLIQUE

    val bannerBg = when {
        framingStatus == null -> Color(0xCC161B22)
        state == FramingOverallState.GREEN || squatObliqueOk -> Color(0xCC064E3B)
        state == FramingOverallState.AMBER -> Color(0xCC451A03)
        else -> Color(0xCC450A0A)
    }
    val bannerAccent = when {
        framingStatus == null -> Color(0xFF90CAF9)
        state == FramingOverallState.GREEN || squatObliqueOk -> Color(0xFF00E676)
        state == FramingOverallState.AMBER -> Color(0xFFFFCA28)
        else -> Color(0xFFFF5252)
    }
    val statusHeadline = when {
        framingStatus == null -> "Frame your ${liftType.displayName.lowercase()}"
        state == FramingOverallState.GREEN && liftType == LiftType.BENCH_PRESS && framingStatus.viewAngle == CameraViewAngle.OBLIQUE ->
            "✓ Ideal oblique bench view framed"
        state == FramingOverallState.GREEN -> "✓ Ideal side view framed"
        squatObliqueOk -> "✓ Oblique squat view framed"
        state == FramingOverallState.AMBER -> "Almost framed"
        else -> "Step fully into frame"
    }
    val helperDetail = framingStatus?.guidanceMessage ?: guide.quickBannerTip

    Surface(
        color = bannerBg,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().testTag("framing_checklist_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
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
                if (!isRecording && onShowAngleGuide != null) {
                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .clickable(onClick = onShowAngleGuide)
                            .testTag("btn_camera_angle_guide")
                    ) {
                        Text(
                            text = "Angle Tips ⓘ",
                            color = Color(0xFF38BDF8),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Text(
                text = if (!isRecording && (framingStatus == null || state == FramingOverallState.GREEN)) {
                    guide.quickBannerTip
                } else {
                    helperDetail
                },
                color = Color(0xFFE5E7EB),
                fontSize = 12.sp
            )

            if (framingStatus != null && state != FramingOverallState.GREEN && !isRecording) {
                val angleChipOk = framingStatus.sideViewDetected || squatObliqueOk
                val angleChipLabel = when {
                    squatObliqueOk -> "20°–45° View"
                    framingStatus.viewAngle == CameraViewAngle.FRONT_REAR -> "Front/Rear"
                    else -> "Angle"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FramingCheckChip("Full Body", framingStatus.fullBodyVisible)
                    FramingCheckChip(angleChipLabel, angleChipOk)
                    FramingCheckChip("Distance", framingStatus.distanceOk)
                    FramingCheckChip(
                        if (liftType == LiftType.OVERHEAD_PRESS) "Overhead" else "Clearance",
                        framingStatus.barRegionVisible
                    )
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
