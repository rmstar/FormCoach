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
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FollowBand
import com.example.formcoach.core.pose.FollowScore
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.data.db.SetEntity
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
            Text(
                text = "Bar speed & path track the barbell plate directly — keep the nearest weight plate visible in frame.",
                color = Color(0xFF7DD3FC),
                fontSize = 11.sp
            )
        }
    }
}

/** FRG-7: what the camera screen carries over from the last set of the same lift. */
data class CameraFollowAdvice(val fact: String, val fix: String)

/** FRG-3, FRG-7: reads a set's stored follow score and decides what, if anything, is said about the camera. */
object CameraFollowNotes {

    fun scoreOf(set: SetEntity?): FollowScore? = FollowScoreCalculator.decode(set?.followScoreJson)

    fun isPoor(set: SetEntity?, thresholds: ThresholdConfig): Boolean =
        scoreOf(set)?.let { FollowScoreCalculator.band(it, thresholds) == FollowBand.POOR } == true

    /**
     * FRG-7: the fix to show before the next set. Only the most recent set of [liftType] counts, only when it
     * is recent enough to be the same session, and only when the camera followed it poorly and a fix applies.
     * Null (nothing is shown) in every other case.
     */
    fun adviceToCarry(
        sets: List<SetEntity>,
        liftType: LiftType,
        nowMs: Long,
        thresholds: ThresholdConfig
    ): CameraFollowAdvice? {
        val last = sets.filter { it.lift == liftType.name }.maxByOrNull { it.createdAt } ?: return null
        val maxAgeMs = (thresholds.frgLastSetMaxAgeMin * 60_000.0).toLong()
        if (nowMs - last.createdAt > maxAgeMs) return null
        val score = scoreOf(last) ?: return null
        val fix = FollowScoreCalculator.fixSentence(score, thresholds) ?: return null
        return CameraFollowAdvice(fact = FollowScoreCalculator.factSentence(score), fix = fix)
    }
}

/** Camera screen: the way to the lift's camera tips (FRM-7). It replaces the coloured framing banner (FRG-8). */
@Composable
fun AngleTipsChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = Color(0xCC1E293B),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .clickable(onClick = onClick)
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

/** FRG-7: shown on the camera screen before a set, only when the last set of this lift was followed poorly. */
@Composable
fun LastSetCameraCard(advice: CameraFollowAdvice, modifier: Modifier = Modifier) {
    Surface(
        color = Color(0xE60F172A),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().testTag("camera_last_set_follow")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "Last set: ${advice.fact}",
                color = Color(0xFFCBD5E1),
                fontSize = 12.sp
            )
            Text(
                text = advice.fix,
                color = Color(0xFFFFCA28),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("camera_last_set_fix")
            )
        }
    }
}

/**
 * FRG-3: one line on the review screen saying how much of the set the camera followed. The fix is added only
 * when the score is poor and a fix applies; a good or fair score is a plain fact.
 */
@Composable
fun CameraFollowNote(score: FollowScore, thresholds: ThresholdConfig, modifier: Modifier = Modifier) {
    val fix = FollowScoreCalculator.fixSentence(score, thresholds)
    Column(
        modifier = modifier.fillMaxWidth().testTag("review_camera_follow"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = FollowScoreCalculator.factSentence(score),
            color = Color(0xFF94A3B8),
            fontSize = 12.sp,
            modifier = Modifier.testTag("review_camera_follow_fact")
        )
        if (fix != null) {
            Text(
                text = "For your next set: $fix",
                color = Color(0xFFFFCA28),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("review_camera_follow_fix")
            )
        }
    }
}
