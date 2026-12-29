package com.example.formcoach.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.geometry.CornerRadius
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
import com.example.formcoach.ui.theme.LocalFormCoachColors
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
    val colors = LocalFormCoachColors.current
    val diagramBg = colors.cardSubtle
    val diagramLine = colors.mutedInk
    val diagramInk = colors.ink

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.hairline),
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
                    color = colors.ink,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Surface(
                    color = colors.accentSoft,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = if (liftType == LiftType.BENCH_PRESS) "45° foot-side" else guide.optimalAngleBadge,
                        color = colors.accent,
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
                    color = diagramBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1.15f)
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Side height & distance",
                            color = colors.mutedInk,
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
                                color = diagramLine,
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
                            drawLine(diagramLine, Offset(camX, camY + 6f), Offset(camX - 9f, floorY), 2.5f)
                            drawLine(diagramLine, Offset(camX, camY + 6f), Offset(camX + 9f, floorY), 2.5f)
                            drawCircle(colors.accent, radius = 7f, center = Offset(camX, camY))

                            val lifterX = size.width * 0.78f
                            val headY = if (liftType == LiftType.OVERHEAD_PRESS) size.height * 0.34f else size.height * 0.20f
                            val fovTopY = if (liftType == LiftType.OVERHEAD_PRESS) size.height * 0.06f else headY - 6f
                            drawLine(
                                color = colors.accent.copy(alpha = 0.38f),
                                start = Offset(camX + 7f, camY),
                                end = Offset(lifterX, fovTopY),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
                            )
                            drawLine(
                                color = colors.accent.copy(alpha = 0.38f),
                                start = Offset(camX + 7f, camY),
                                end = Offset(lifterX, floorY),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
                            )
                            drawLine(
                                color = colors.warning,
                                start = Offset(camX + 16f, floorY - 10f),
                                end = Offset(lifterX - 16f, floorY - 10f),
                                strokeWidth = 3f,
                                cap = StrokeCap.Round
                            )
                            if (liftType == LiftType.BENCH_PRESS) {
                                val padY = floorY * 0.68f
                                drawLine(diagramLine, Offset(lifterX - 24f, padY), Offset(lifterX + 16f, padY), 4f)
                                drawLine(diagramLine, Offset(lifterX - 18f, padY), Offset(lifterX - 18f, floorY), 2.5f)
                                drawLine(diagramLine, Offset(lifterX + 8f, padY), Offset(lifterX + 8f, floorY), 2.5f)
                                drawCircle(diagramInk, radius = 5f, center = Offset(lifterX - 22f, padY - 6f))
                                drawLine(diagramInk, Offset(lifterX - 16f, padY - 5f), Offset(lifterX + 10f, padY - 5f), 3.2f)
                                val lockoutY = size.height * 0.20f
                                drawLine(diagramInk, Offset(lifterX - 12f, padY - 5f), Offset(lifterX - 12f, lockoutY), 3f)
                                drawCircle(colors.accent, radius = 8f, center = Offset(lifterX - 12f, lockoutY))
                            } else {
                                drawCircle(diagramInk, radius = 5.5f, center = Offset(lifterX, headY))
                                drawLine(diagramInk, Offset(lifterX, headY + 6f), Offset(lifterX - 3f, floorY * 0.62f), 3.2f)
                                drawLine(diagramInk, Offset(lifterX - 3f, floorY * 0.62f), Offset(lifterX, floorY), 3.2f)
                                if (liftType == LiftType.OVERHEAD_PRESS) {
                                    val overheadBarY = size.height * 0.14f
                                    drawLine(diagramInk, Offset(lifterX, headY + 7f), Offset(lifterX + 2f, overheadBarY), 3f)
                                    drawCircle(colors.accent, radius = 7.5f, center = Offset(lifterX + 2f, overheadBarY))
                                } else {
                                    drawCircle(colors.accent, radius = 9.5f, center = Offset(lifterX + 8f, floorY * 0.58f))
                                }
                            }
                        }
                    }
                }

                // Bird's-eye top-down camera angle diagram (explicit bench-pad layout for Bench Press, M_UX1)
                Surface(
                    color = diagramBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (liftType == LiftType.BENCH_PRESS) "Top-down · Head → Feet" else "Top-down angle",
                            color = colors.mutedInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("framing_angle_topdown_canvas")
                        ) {
                            if (liftType == LiftType.BENCH_PRESS) {
                                // Horizontal bench pad: head at left, feet at right; camera 45° off the foot end.
                                val padW = size.width * 0.44f
                                val padH = size.height * 0.24f
                                val padLeft = size.width * 0.14f
                                val padTop = size.height * 0.20f
                                val padCy = padTop + padH * 0.5f
                                val headX = padLeft + padW * 0.18f
                                val chestX = padLeft + padW * 0.36f
                                val feetX = padLeft + padW
                                drawRoundRect(
                                    color = diagramLine.copy(alpha = 0.5f),
                                    topLeft = Offset(padLeft, padTop),
                                    size = Size(padW, padH),
                                    cornerRadius = CornerRadius(4f, 4f)
                                )
                                drawCircle(diagramInk, radius = 5f, center = Offset(headX, padCy))
                                drawLine(diagramInk, Offset(headX + 5f, padCy), Offset(feetX - 3f, padCy), 3f, StrokeCap.Round)
                                // Barbell across chest (vertical in top-down view) + plates
                                drawLine(diagramLine, Offset(chestX, padCy - 18f), Offset(chestX, padCy + 18f), 2.8f)
                                drawLine(colors.info, Offset(chestX - 5f, padCy - 14f), Offset(chestX + 5f, padCy - 14f), 3.5f)
                                drawLine(colors.info, Offset(chestX - 5f, padCy + 14f), Offset(chestX + 5f, padCy + 14f), 3.5f)
                                // 35°–55° arc off the foot end toward one side
                                val radius = minOf(size.width * 0.42f, size.height * 0.62f)
                                drawArc(
                                    color = colors.accent.copy(alpha = 0.22f),
                                    startAngle = 35f,
                                    sweepAngle = 20f,
                                    useCenter = true,
                                    topLeft = Offset(feetX - radius, padCy - radius),
                                    size = Size(radius * 2f, radius * 2f)
                                )
                                drawArc(
                                    color = colors.accent,
                                    startAngle = 35f,
                                    sweepAngle = 20f,
                                    useCenter = false,
                                    topLeft = Offset(feetX - radius, padCy - radius),
                                    size = Size(radius * 2f, radius * 2f),
                                    style = Stroke(width = 3.8f, cap = StrokeCap.Round)
                                )
                                val rad45 = 45.0 * PI / 180.0
                                val camX = feetX + (radius * cos(rad45)).toFloat()
                                val camY = padCy + (radius * sin(rad45)).toFloat()
                                drawLine(
                                    color = colors.accent.copy(alpha = 0.5f),
                                    start = Offset(camX, camY),
                                    end = Offset(chestX, padCy),
                                    strokeWidth = 1.8f,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
                                )
                                drawCircle(colors.accent, radius = 6.5f, center = Offset(camX, camY))
                            } else {
                                // Lifter at top-center facing DOWN (90° screen = 0° front of lifter; 180° screen = 90° left side)
                                val cx = size.width * 0.62f
                                val cy = size.height * 0.28f
                                val radius = minOf(size.width * 0.50f, size.height * 0.62f)

                                // Barbell shaft + plates from overhead
                                drawLine(diagramLine, Offset(cx - 22f, cy), Offset(cx + 22f, cy), 3f)
                                drawLine(colors.info, Offset(cx - 18f, cy - 7f), Offset(cx - 18f, cy + 7f), 4f)
                                drawLine(colors.info, Offset(cx + 18f, cy - 7f), Offset(cx + 18f, cy + 7f), 4f)
                                drawCircle(diagramInk, radius = 5.5f, center = Offset(cx, cy))
                                // Facing arrow (front = downward)
                                drawLine(diagramInk.copy(alpha = 0.55f), Offset(cx, cy + 7f), Offset(cx, cy + 20f), 2f)

                                val startCanvasDeg = 90f + guide.recommendedAngleDegRange.first
                                val sweepCanvasDeg = (guide.recommendedAngleDegRange.second - guide.recommendedAngleDegRange.first)
                                    .coerceAtLeast(12f)
                                drawArc(
                                    color = colors.accent.copy(alpha = 0.22f),
                                    startAngle = startCanvasDeg,
                                    sweepAngle = sweepCanvasDeg,
                                    useCenter = true,
                                    topLeft = Offset(cx - radius, cy - radius),
                                    size = Size(radius * 2f, radius * 2f)
                                )
                                drawArc(
                                    color = colors.accent,
                                    startAngle = startCanvasDeg,
                                    sweepAngle = sweepCanvasDeg,
                                    useCenter = false,
                                    topLeft = Offset(cx - radius, cy - radius),
                                    size = Size(radius * 2f, radius * 2f),
                                    style = Stroke(width = 4f, cap = StrokeCap.Round)
                                )

                                val midRad = ((startCanvasDeg + sweepCanvasDeg * 0.5f) * PI / 180.0)
                                val camDotX = cx + (radius * cos(midRad)).toFloat()
                                val camDotY = cy + (radius * sin(midRad)).toFloat()
                                drawCircle(colors.accent, radius = 6.5f, center = Offset(camDotX, camDotY))
                            }
                        }
                    }
                }
            }

            Text(
                text = "Height & distance: ${guide.heightRecommendation} • ${guide.distanceRecommendation}",
                color = colors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Why this angle works best: ${guide.poseAccuracyReason}",
                color = colors.mutedInk,
                fontSize = 12.sp
            )
            Text(
                text = "Avoid: ${guide.avoidTip}",
                color = colors.warning,
                fontSize = 12.sp
            )
            guide.alternateViewNote?.let { altNote ->
                Text(
                    text = altNote,
                    color = colors.mutedInk,
                    fontSize = 11.sp
                )
            }
            Text(
                text = if (liftType == LiftType.BENCH_PRESS) {
                    "Place the phone diagonally off the foot end (about 45° to either side) so the bar path, torso and nearest weight plate stay visible."
                } else {
                    "Keep the nearest weight plate visible in frame throughout every rep."
                },
                color = colors.info,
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
    val colors = LocalFormCoachColors.current
    Column(
        modifier = modifier.fillMaxWidth().testTag("review_camera_follow"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = FollowScoreCalculator.factSentence(score),
            color = colors.mutedInk,
            fontSize = 12.sp,
            modifier = Modifier.testTag("review_camera_follow_fact")
        )
        if (fix != null) {
            Text(
                text = "For your next set: $fix",
                color = colors.warning,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("review_camera_follow_fix")
            )
        }
    }
}
