package com.example.formcoach.ui.overlay

import kotlin.math.abs
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.overlay.CorrectedPoseGhostSpec
import com.example.formcoach.core.overlay.ReferenceRepGhostSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingStatus
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.ui.theme.LocalFormCoachColors
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SetState
import java.util.Locale

/**
 * OVL-1 & OVL-2: Live and playback skeleton overlay rendering:
 * - Near-side skeleton bold (strokeWidth = 8f), far-side skeleton thin (strokeWidth = 3f)
 * - Bar-proxy dot + 2-second trail
 * - Vertical reference plumb line through midfoot (deadlift/squat/OHP) or shoulder (bench)
 * - Squat depth line (knee height) that turns green when hip crease is below knee
 * - Phase color ring (setup amber / eccentric blue / concentric green / lockout white)
 * - Large rep counter (>= 48 sp per Section 11.1), last cue text (>= 32 sp), low-confidence glyph, recording indicator
 */
/**
 * OVL-1 / DPT-4: whether the squat's knee-height depth line is drawn (live and in playback). Never while the phone
 * does not measure squat depth: the line compares the phone's hip point with knee height, which is the reading
 * that is switched off.
 */
internal fun squatDepthLineShown(liftType: LiftType, mutedForIssue: Boolean, thresholds: ThresholdConfig): Boolean =
    liftType == LiftType.BACK_SQUAT && !mutedForIssue && thresholds.phoneMeasuresSquatDepth

@Composable
fun SkeletonOverlay(
    frame: PoseFrame?,
    recentFramesForTrail: List<PoseFrame>,
    liftType: LiftType,
    nearSide: BodySide,
    scalePxPerCm: Double,
    repCount: Int,
    currentPhase: RepPhase,
    lastCueText: String?,
    lowConfidence: Boolean,
    isRecording: Boolean,
    setupGhostSpec: CorrectedPoseGhostSpec? = null,
    referenceGhostSpec: ReferenceRepGhostSpec? = null,
    /** When an issue drawing is shown, the skeleton turns neutral grey so red / green only mean the issue colors. */
    mutedForIssue: Boolean = false,
    liftVariant: LiftVariant? = null,
    squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
    currentSetState: SetState? = null,
    elapsedSetSec: Int? = null,
    showHudBadges: Boolean = true,
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize().testTag("skeleton_overlay")) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val currentFrame = frame ?: return@Canvas
            if (currentFrame.numPosesDetected <= 0) return@Canvas

            val w = size.width
            val h = size.height

            fun lmOffset(index: LandmarkIndex): Offset? {
                val lm = currentFrame.imageLandmark(index)
                if (lm.visibility < thresholds.minLandmarkVisibility) return null
                return Offset((lm.x * w).toFloat(), (lm.y * h).toFloat())
            }

            // 1. Vertical reference plumb line through midfoot (or shoulder for bench, with far-side fallback under plate occlusion)
            val plumbX: Float? = if (liftType == LiftType.BENCH_PRESS) {
                Geometry.effectiveJoint2D(
                    currentFrame,
                    SideLandmarkIndices.shoulder(nearSide),
                    SideLandmarkIndices.shoulder(nearSide.opposite()),
                    thresholds
                )?.let { ((it.pointPx.x / currentFrame.frameWidthPx.coerceAtLeast(1)) * w).toFloat() }
            } else {
                val mf = Geometry.midfoot(currentFrame, nearSide, scalePxPerCm, thresholds = thresholds)
                mf?.let { ((it.pointPx.x / currentFrame.frameWidthPx) * w).toFloat() }
            }
            if (plumbX != null) {
                drawLine(
                    color = Color(0x8800E5FF),
                    start = Offset(plumbX, 0f),
                    end = Offset(plumbX, h),
                    strokeWidth = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
                )
            }

            // 2. Squat depth line at target hip-crease depth (turns green when target depth is met);
            //    hidden while an issue drawing is shown so only the issue's red / green colors remain
            //    DPT-4: not drawn at all while the phone does not measure squat depth
            if (squatDepthLineShown(liftType, mutedForIssue, thresholds)) {
                val kneeOff = lmOffset(SideLandmarkIndices.knee(nearSide))
                val hipOff = lmOffset(SideLandmarkIndices.hip(nearSide))
                if (kneeOff != null && hipOff != null) {
                    val marginPx = if (squatDepthMode == SquatDepthMode.COMPETITION) {
                        ((thresholds.sq1DepthBelowKneeCm * scalePxPerCm.coerceAtLeast(1.0)) /
                            currentFrame.frameHeightPx.coerceAtLeast(1)) * h
                    } else {
                        0.0
                    }
                    val targetDepthY = (kneeOff.y + marginPx.toFloat()).coerceIn(0f, h)
                    val depthMet = hipOff.y >= targetDepthY - 1f
                    val depthColor = if (depthMet) Color(0xFF00E676) else Color(0xFFFFB300)
                    drawLine(
                        color = depthColor,
                        start = Offset(0f, targetDepthY),
                        end = Offset(w, targetDepthY),
                        strokeWidth = 4f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 8f))
                    )
                }
            }

            // 3. Draw far-side skeleton thin, near-side skeleton bold
            for (side in listOf(nearSide.opposite(), nearSide)) {
                val isNear = side == nearSide
                val strokeW = if (isNear) 8f else 3f
                val boneColor = when {
                    mutedForIssue && isNear -> Color(0x99CBD5E1)
                    mutedForIssue -> Color(0x4490A4AE)
                    isNear -> Color(0xFF00E676)
                    else -> Color(0x7790A4AE)
                }
                val pairs = listOf(
                    SideLandmarkIndices.shoulder(side) to SideLandmarkIndices.elbow(side),
                    SideLandmarkIndices.elbow(side) to SideLandmarkIndices.wrist(side),
                    SideLandmarkIndices.shoulder(side) to SideLandmarkIndices.hip(side),
                    SideLandmarkIndices.hip(side) to SideLandmarkIndices.knee(side),
                    SideLandmarkIndices.knee(side) to SideLandmarkIndices.ankle(side),
                    SideLandmarkIndices.ankle(side) to SideLandmarkIndices.heel(side),
                    SideLandmarkIndices.heel(side) to SideLandmarkIndices.footIndex(side)
                )
                for ((a, b) in pairs) {
                    val oa = lmOffset(a)
                    val ob = lmOffset(b)
                    if (oa != null && ob != null) {
                        drawLine(
                            color = boneColor,
                            start = oa,
                            end = ob,
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round
                        )
                    }
                }
                val joints = listOf(
                    SideLandmarkIndices.shoulder(side),
                    SideLandmarkIndices.elbow(side),
                    SideLandmarkIndices.wrist(side),
                    SideLandmarkIndices.hip(side),
                    SideLandmarkIndices.knee(side),
                    SideLandmarkIndices.ankle(side)
                )
                for (j in joints) {
                    val oj = lmOffset(j)
                    if (oj != null) {
                        drawCircle(
                            color = if (isNear) Color.White else Color(0x99B0BEC5),
                            radius = if (isNear) 7f else 4f,
                            center = oj
                        )
                    }
                }
            }

            // 4. Bar-proxy 2-second trail + current dot + phase color ring (Back Squat tracks upper-back shoulder shelf)
            fun loadProxyFor(pf: PoseFrame) = if (liftType == LiftType.BACK_SQUAT) {
                Geometry.squatLoadProxy(pf, nearSide, liftVariant ?: LiftVariant.HIGH_BAR, scalePxPerCm, thresholds)
            } else {
                Geometry.barProxy(pf, nearSide, thresholds)
            }
            val cutoffTs = currentFrame.timestampMs - 2_000L
            val trailPoints = recentFramesForTrail
                .filter { it.timestampMs in cutoffTs..currentFrame.timestampMs }
                .mapNotNull { pf ->
                    val bp = loadProxyFor(pf) ?: return@mapNotNull null
                    Offset(
                        ((bp.pointPx.x / pf.frameWidthPx) * w).toFloat(),
                        ((bp.pointPx.y / pf.frameHeightPx) * h).toFloat()
                    )
                }
            for (i in 1 until trailPoints.size) {
                drawLine(
                    color = Color(0xCCFFEA00),
                    start = trailPoints[i - 1],
                    end = trailPoints[i],
                    strokeWidth = 5f,
                    cap = StrokeCap.Round
                )
            }

            val currentBp = loadProxyFor(currentFrame)
            if (currentBp != null) {
                val bpOffset = Offset(
                    ((currentBp.pointPx.x / currentFrame.frameWidthPx) * w).toFloat(),
                    ((currentBp.pointPx.y / currentFrame.frameHeightPx) * h).toFloat()
                )
                val ringColor = if (mutedForIssue) Color(0x99CBD5E1) else when (currentPhase) {
                    RepPhase.SETUP -> Color(0xFFFFB300) // Amber
                    RepPhase.ECCENTRIC, RepPhase.BOTTOM, RepPhase.TOUCH -> Color(0xFF29B6F6) // Blue
                    RepPhase.CONCENTRIC, RepPhase.BAR_AT_KNEE -> Color(0xFF00E676) // Green
                    RepPhase.LOCKOUT -> Color.White
                    else -> Color(0xFFB0BEC5)
                }
                drawCircle(
                    color = ringColor,
                    radius = 18f,
                    center = bpOffset,
                    style = Stroke(width = 4f)
                )
                drawCircle(
                    color = Color(0xFFFFEA00),
                    radius = 8f,
                    center = bpOffset
                )
            }

            // 5. OVL-8: Corrected-pose dashed ghost for static setup faults (derived from lifter's own skeleton)
            if (setupGhostSpec != null) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
                for (seg in setupGhostSpec.segments) {
                    val sOff = Offset((seg.start.x * w).toFloat(), (seg.start.y * h).toFloat())
                    val eOff = Offset((seg.end.x * w).toFloat(), (seg.end.y * h).toFloat())
                    drawLine(
                        color = if (seg.isAdjustedSegment) Color(0xEE00E676) else Color(0x9980DEEA),
                        start = sOff,
                        end = eOff,
                        strokeWidth = if (seg.isAdjustedSegment) 7f else 4f,
                        cap = StrokeCap.Round,
                        pathEffect = dash
                    )
                    drawCircle(
                        color = if (seg.isAdjustedSegment) Color(0xFF00E676) else Color(0xAA80DEEA),
                        radius = 5f,
                        center = eOff
                    )
                }
                setupGhostSpec.targetBarPoint?.let { tb ->
                    drawCircle(
                        color = Color(0xEE00E676),
                        radius = 14f,
                        center = Offset((tb.x * w).toFloat(), (tb.y * h).toFloat()),
                        style = Stroke(width = 3f, pathEffect = dash)
                    )
                }
            }

            // 6. OVL-4: Phase-normalized Reference-Rep Ghost Overlay (aligned at hip, scaled by torso length)
            if (referenceGhostSpec != null) {
                val ghostDash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                for (bone in referenceGhostSpec.bones) {
                    val sOff = Offset((bone.start.x * w).toFloat(), (bone.start.y * h).toFloat())
                    val eOff = Offset((bone.end.x * w).toFloat(), (bone.end.y * h).toFloat())
                    drawLine(
                        color = if (bone.exceedsMargin) Color(0xEEFF9100) else Color(0x9938BDF8),
                        start = sOff,
                        end = eOff,
                        strokeWidth = if (bone.exceedsMargin) 8f else 6f,
                        cap = StrokeCap.Round,
                        pathEffect = ghostDash
                    )
                }
                for (j in referenceGhostSpec.joints) {
                    val jOff = Offset((j.position.x * w).toFloat(), (j.position.y * h).toFloat())
                    if (j.exceedsMargin) {
                        drawCircle(
                            color = Color(0xFFFF5252),
                            radius = 12f,
                            center = jOff,
                            style = Stroke(width = 3.5f)
                        )
                        drawCircle(
                            color = Color(0xFFFFAB40),
                            radius = 5.5f,
                            center = jOff
                        )
                    } else {
                        drawCircle(
                            color = Color(0xBB38BDF8),
                            radius = 5.5f,
                            center = jOff
                        )
                    }
                }
            }
        }

        if (referenceGhostSpec != null) {
            val hasDiff = referenceGhostSpec.maxAngleDiffDeg > thresholds.ghostAngleDiffMarginDeg
            Surface(
                color = Color(0xCC0D1117),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .testTag("ovl4_reference_ghost_badge")
            ) {
                Text(
                    text = if (hasDiff) {
                        "Ghost Rep • Δ ${referenceGhostSpec.maxAngleDiffDeg.toInt()}°"
                    } else {
                        "Ghost Rep • Aligned"
                    },
                    color = if (hasDiff) Color(0xFFFFAB40) else Color(0xFF38BDF8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Subtle camera-style red border around viewport when actively recording
        if (isRecording) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(width = 3.dp, color = Color(0xCCFF1744))
            )
        }

        val showRepHud = showHudBadges && (isRecording || setupGhostSpec != null || currentSetState == null)
        if (showRepHud) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        top = if (currentSetState != null) 128.dp else 12.dp,
                        start = 16.dp,
                        end = 16.dp
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Surface(
                    color = Color(0xBB0D1117),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(
                            text = "REPS: $repCount",
                            fontSize = if (currentSetState != null) 48.sp else 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier
                                .testTag("hud_rep_counter")
                                .semantics { contentDescription = "Completed reps: $repCount" }
                        )
                        if (setupGhostSpec != null) {
                            Text(
                                text = setupGhostSpec.label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF00E676),
                                modifier = Modifier.testTag("ovl8_setup_ghost_badge")
                            )
                        }
                    }
                }

                if (lowConfidence && isRecording) {
                    Surface(
                        color = Color(0xFFD32F2F),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.testTag("hud_low_confidence")
                    ) {
                        Text(
                            text = "Adjust camera view",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        // Active coaching cue banner — ONLY shown during active recording (or post-set playback when HUD badges enabled)
        val allowCueBanner = showHudBadges && (isRecording || currentSetState == null) && !lastCueText.isNullOrBlank()
        if (allowCueBanner) {
            Surface(
                color = Color(0xE610161F),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        bottom = if (currentSetState != null) 172.dp else 16.dp
                    )
                    .fillMaxWidth()
            ) {
                Text(
                    text = lastCueText!!,
                    fontSize = 32.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier
                        .padding(horizontal = 18.dp, vertical = 14.dp)
                        .testTag("hud_last_cue")
                        .semantics { contentDescription = "Coaching cue: $lastCueText" }
                )
            }
        }
    }
}

/**
 * OVL-2: Clean, integrated playback control card for the Video tab with formatted time readout,
 * expandable joint-angle strip, tappable issue markers on the scrub bar, balanced 2-row transport
 * controls that never clip on narrow screens, segmented 0.25× / 0.5× / 1× speed control, and Loop.
 */
@Composable
fun PlaybackOverlayControls(
    currentFrameIndex: Int,
    totalFrames: Int,
    currentFrame: PoseFrame?,
    nearSide: BodySide,
    playbackSpeed: Float,
    faultFrameIndices: List<Pair<Int, String>>,
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    isPlaying: Boolean = false,
    loopEnabled: Boolean = true,
    onTogglePlay: () -> Unit = {},
    onToggleLoop: () -> Unit = {},
    onScrubToFrame: (Int) -> Unit,
    onStepFrame: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    modifier: Modifier = Modifier,
    faultMarkerLabels: List<String> = emptyList(),
    onMarkerTap: ((Int) -> Unit)? = null,
    currentClipLabel: String? = null,
    clipElapsedMs: Long? = null,
    clipDurationMs: Long? = null
) {
    val markerTextMeasurer = rememberTextMeasurer()
    var showAngles by rememberSaveable { mutableStateOf(false) }
    val colors = LocalFormCoachColors.current

    Surface(
        color = colors.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.hairline),
        modifier = modifier.fillMaxWidth().testTag("playback_overlay_controls")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Top bar: current clip + clean timer on left, expandable Angles toggle on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val timeLabel = buildString {
                    if (!currentClipLabel.isNullOrBlank()) {
                        append(currentClipLabel)
                        append("  •  ")
                    }
                    if (clipElapsedMs != null && clipDurationMs != null && clipDurationMs > 0L) {
                        append("${formatPlaybackClock(clipElapsedMs)} / ${formatPlaybackClock(clipDurationMs)}")
                    } else if (currentFrame != null) {
                        append(String.format(Locale.US, "%.1fs", currentFrame.timestampMs / 1000.0))
                    } else {
                        append("0:00")
                    }
                }
                Text(
                    text = timeLabel,
                    color = colors.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.testTag("playback_time_header")
                )

                if (currentFrame != null) {
                    Surface(
                        color = if (showAngles) colors.accentSoft else colors.cardSubtle,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showAngles = !showAngles }
                            .testTag("chip_toggle_angles")
                    ) {
                        Text(
                            text = if (showAngles) "Angles ▴" else "Angles ▾",
                            color = if (showAngles) colors.accent else colors.mutedInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (showAngles && currentFrame != null) {
                val backDeg = Geometry.backAngle(currentFrame, nearSide, thresholds)?.degrees
                val hipDeg = Geometry.hipAngle(currentFrame, nearSide, thresholds)?.degrees
                val kneeDeg = Geometry.kneeAngle(currentFrame, nearSide, thresholds)?.degrees
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("playback_angle_readouts"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AngleReadoutPill("Back", backDeg, Modifier.weight(1f))
                    AngleReadoutPill("Hip", hipDeg, Modifier.weight(1f))
                    AngleReadoutPill("Knee", kneeDeg, Modifier.weight(1f))
                }
            }

            if (totalFrames > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    if (faultFrameIndices.isNotEmpty()) {
                        val denom = (totalFrames - 1).coerceAtLeast(1).toFloat()
                        val markerDescription = faultFrameIndices.mapIndexed { i, (_, id) ->
                            "${faultMarkerLabels.getOrNull(i) ?: ""} ${FaultDisplayNames.shortLabelForFaultId(id)}".trim()
                        }.joinToString(", ")
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(22.dp)
                                .semantics { contentDescription = "Issue markers: $markerDescription" }
                                .pointerInput(faultFrameIndices, totalFrames, onMarkerTap) {
                                    detectTapGestures { tap ->
                                        val handler = onMarkerTap ?: return@detectTapGestures
                                        val nearest = faultFrameIndices.indices.minByOrNull { i ->
                                            abs((faultFrameIndices[i].first.coerceIn(0, totalFrames - 1) / denom) * size.width - tap.x)
                                        } ?: return@detectTapGestures
                                        val nx = (faultFrameIndices[nearest].first.coerceIn(0, totalFrames - 1) / denom) * size.width
                                        if (abs(nx - tap.x) <= 28.dp.toPx()) handler(nearest)
                                    }
                                }
                                .testTag("playback_fault_markers_bar")
                        ) {
                            val lineY = size.height - 5.dp.toPx()
                            drawLine(
                                color = colors.hairline,
                                start = Offset(0f, lineY),
                                end = Offset(size.width, lineY),
                                strokeWidth = 2.5f
                            )
                            faultFrameIndices.forEachIndexed { i, (fIdx, _) ->
                                val x = ((fIdx.coerceIn(0, totalFrames - 1) / denom) * size.width)
                                drawCircle(color = colors.danger, radius = 5f, center = Offset(x, lineY))
                                val label = faultMarkerLabels.getOrNull(i)
                                if (!label.isNullOrBlank()) {
                                    val layout = markerTextMeasurer.measure(
                                        AnnotatedString(label),
                                        style = TextStyle(color = colors.danger, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    )
                                    drawText(
                                        textLayoutResult = layout,
                                        topLeft = Offset(
                                            (x - layout.size.width / 2f).coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f)),
                                            0f
                                        )
                                    )
                                }
                            }
                        }
                    }
                    Slider(
                        value = currentFrameIndex.toFloat(),
                        onValueChange = { onScrubToFrame(it.toInt().coerceIn(0, totalFrames - 1)) },
                        valueRange = 0f..(totalFrames - 1).coerceAtLeast(1).toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accentFill,
                            activeTrackColor = colors.accentFill,
                            inactiveTrackColor = colors.hairline
                        ),
                        modifier = Modifier.fillMaxWidth().height(32.dp).testTag("playback_scrub_slider")
                    )
                }
            }

            // Row 1: Primary transport centered — spacious, never clips on narrow phones
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onStepFrame(-1) },
                    contentPadding = PaddingValues(0.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.hairline),
                    modifier = Modifier
                        .width(48.dp)
                        .height(48.dp)
                        .testTag("btn_frame_prev")
                        .semantics { contentDescription = "Previous frame" }
                ) {
                    Text("-1f", color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onTogglePlay,
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 0.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.segActiveBg,
                        contentColor = colors.segActiveInk
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .widthIn(min = 124.dp)
                        .testTag("btn_play_pause")
                ) {
                    Text(
                        text = if (isPlaying) "❚❚  Pause" else "▶  Play",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                OutlinedButton(
                    onClick = { onStepFrame(1) },
                    contentPadding = PaddingValues(0.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.hairline),
                    modifier = Modifier
                        .width(48.dp)
                        .height(48.dp)
                        .testTag("btn_frame_next")
                        .semantics { contentDescription = "Next frame" }
                ) {
                    Text("+1f", color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
            }

            // Row 2: Segmented speed pills on left + Loop toggle pill on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = colors.segTrack,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (spd in listOf(0.25f, 0.5f, 1.0f)) {
                            val isSelected = playbackSpeed == spd
                            val label = if (spd == 1.0f) "1×" else "${spd}×"
                            Surface(
                                color = if (isSelected) colors.segActiveBg else Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectSpeed(spd) }
                                    .testTag("chip_speed_$spd")
                                    .semantics { selected = isSelected }
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) colors.segActiveInk else colors.mutedInk,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                Surface(
                    color = if (loopEnabled) colors.accentSoft else colors.cardSubtle,
                    shape = RoundedCornerShape(10.dp),
                    border = if (loopEnabled) BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)) else BorderStroke(1.dp, colors.hairline),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onToggleLoop() }
                        .testTag("chip_loop")
                        .semantics { selected = loopEnabled }
                ) {
                    Text(
                        text = if (loopEnabled) "Loop rep: On" else "Loop rep",
                        color = if (loopEnabled) colors.accent else colors.mutedInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AngleReadoutPill(
    label: String,
    degrees: Double?,
    modifier: Modifier = Modifier
) {
    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.cardSubtle,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Text(
                text = degrees?.let { String.format(Locale.US, "%.0f°", it) } ?: "—",
                color = colors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun formatPlaybackClock(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

/**
 * DEV-3: Toggleable debug overlay showing live angle readouts, bar-proxy coordinates, midfoot
 * estimate, visibility per key joint, state machine state, pose fps, and thermal status.
 */
@Composable
fun DebugOverlayCard(
    frame: PoseFrame?,
    nearSide: BodySide,
    state: SetState,
    subPhase: RepPhase,
    framingStatus: FramingStatus?,
    poseFps: Double,
    thermalStatus: String,
    cueLatencyMs: Long? = null,
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color(0xDD0D1117),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.padding(8.dp).testTag("debug_overlay_card")
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = "DEV-3 DEBUG OVERLAY",
                color = Color(0xFF00E5FF),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            val latencyStr = cueLatencyMs?.let { " | Cue→Audio: ${it}ms" } ?: ""
            Text(
                text = "State: $state ($subPhase) | NearSide: $nearSide | Pose FPS: ${String.format(Locale.US, "%.1f", poseFps)} | Thermal: $thermalStatus$latencyStr",
                color = Color.White,
                fontSize = 12.sp
            )
            if (framingStatus != null) {
                Text(
                    text = "Framing: ${framingStatus.overallState} (body=${framingStatus.fullBodyVisible}, side=${framingStatus.sideViewDetected}, dist=${framingStatus.distanceOk})",
                    color = Color(0xFFB0BEC5),
                    fontSize = 12.sp
                )
            }
            if (frame != null) {
                val bp = Geometry.barProxy(frame, nearSide, thresholds)
                val mf = Geometry.midfoot(frame, nearSide, 3.5, thresholds = thresholds)
                val sVis = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide)).visibility
                val hVis = frame.imageLandmark(SideLandmarkIndices.hip(nearSide)).visibility
                val kVis = frame.imageLandmark(SideLandmarkIndices.knee(nearSide)).visibility
                val aVis = frame.imageLandmark(SideLandmarkIndices.ankle(nearSide)).visibility
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "BarProxy: ${bp?.let { "(${it.pointPx.x.toInt()}, ${it.pointPx.y.toInt()})" } ?: "N/A"} | " +
                        "Midfoot: ${mf?.let { "(${it.pointPx.x.toInt()}, ${it.pointPx.y.toInt()})" } ?: "N/A"}",
                    color = Color(0xFFB0BEC5),
                    fontSize = 11.sp
                )
                Text(
                    text = "Vis(S/H/K/A): ${String.format(Locale.US, "%.2f / %.2f / %.2f / %.2f", sVis, hVis, kVis, aVis)}",
                    color = Color(0xFFB0BEC5),
                    fontSize = 11.sp
                )
            }
        }
    }
}
