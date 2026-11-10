package com.example.formcoach.ui.overlay

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.overlay.EvidenceRole
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.NormPoint
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.FaultDisplayNames
import java.io.File
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * PRD Section 10 (OVL-7):
 * Renders stick-figure Fault Evidence Overlays ("show me where it's wrong") on top of
 * playback / snippet frames:
 * - Translucent green target bands (#3300E676)
 * - Angular wedges & degree arcs
 * - Dashed/solid reference & measured lines
 * - Phase-colored polylines (eccentric blue / concentric green)
 * - Measured red (#FFFF5252) & target green (#FF00E676) directional arrows with arrowheads
 * - Joint/event markers & callout badges
 * - Timer bar pill (e.g. SQ-5 pause duration)
 * - Inset velocity/ratio sparkline card (e.g. DL-11, BP-5)
 * - Visual-only region highlight box + side-by-side reference rep pose comparison card (DL-12, SQ-8, SQ-9, BP-8, BP-9, other)
 */
@Composable
fun FaultEvidenceOverlay(
    spec: FaultEvidenceOverlaySpec,
    referenceFrame: PoseFrame? = null,
    nearSide: BodySide = BodySide.LEFT,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("fault_evidence_overlay_${spec.faultId}")
    ) {
        Canvas(modifier = Modifier.fillMaxSize().testTag("fault_evidence_canvas")) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            fun toOffset(pt: NormPoint): Offset = Offset(
                x = (pt.x.coerceIn(0.0, 1.0) * w).toFloat(),
                y = (pt.y.coerceIn(0.0, 1.0) * h).toFloat()
            )

            // 1. Target & tolerance bands
            for (band in spec.bands) {
                val tl = toOffset(band.topLeft)
                val br = toOffset(band.bottomRight)
                val rectLeft = min(tl.x, br.x)
                val rectTop = min(tl.y, br.y)
                val rectW = kotlin.math.abs(br.x - tl.x).coerceAtLeast(4f)
                val rectH = kotlin.math.abs(br.y - tl.y).coerceAtLeast(4f)
                drawRect(
                    color = fillColorForRole(band.role),
                    topLeft = Offset(rectLeft, rectTop),
                    size = Size(rectW, rectH)
                )
                drawRect(
                    color = strokeColorForRole(band.role).copy(alpha = 0.65f),
                    topLeft = Offset(rectLeft, rectTop),
                    size = Size(rectW, rectH),
                    style = Stroke(width = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
                )
            }

            // 2. Angular wedges
            for (wedge in spec.wedges) {
                val center = toOffset(wedge.vertex)
                val radiusPx = (wedge.radiusNorm * min(w, h)).toFloat().coerceAtLeast(16f)
                val topLeft = Offset(center.x - radiusPx, center.y - radiusPx)
                val arcSize = Size(radiusPx * 2f, radiusPx * 2f)
                if (wedge.filled) {
                    drawArc(
                        color = fillColorForRole(wedge.role),
                        startAngle = wedge.startAngleCanvasDeg.toFloat(),
                        sweepAngle = wedge.sweepAngleCanvasDeg.toFloat(),
                        useCenter = true,
                        topLeft = topLeft,
                        size = arcSize
                    )
                }
                drawArc(
                    color = strokeColorForRole(wedge.role),
                    startAngle = wedge.startAngleCanvasDeg.toFloat(),
                    sweepAngle = wedge.sweepAngleCanvasDeg.toFloat(),
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 2.5f)
                )
            }

            // 3. Degree arcs
            for (arc in spec.arcs) {
                val center = toOffset(arc.vertex)
                val radiusPx = (arc.radiusNorm * min(w, h)).toFloat().coerceAtLeast(18f)
                drawArc(
                    color = strokeColorForRole(arc.role),
                    startAngle = arc.startAngleCanvasDeg.toFloat(),
                    sweepAngle = arc.sweepAngleCanvasDeg.toFloat(),
                    useCenter = false,
                    topLeft = Offset(center.x - radiusPx, center.y - radiusPx),
                    size = Size(radiusPx * 2f, radiusPx * 2f),
                    style = Stroke(width = 4f, cap = StrokeCap.Round)
                )
            }

            // 4. Polylines (e.g., eccentric vs concentric bar path)
            for (poly in spec.polylines) {
                if (poly.points.size >= 2) {
                    val path = Path()
                    val first = toOffset(poly.points.first())
                    path.moveTo(first.x, first.y)
                    for (idx in 1 until poly.points.size) {
                        val pt = toOffset(poly.points[idx])
                        path.lineTo(pt.x, pt.y)
                    }
                    drawPath(
                        path = path,
                        color = strokeColorForRole(poly.role),
                        style = Stroke(width = with(density) { poly.strokeWidthDp.dp.toPx() }, cap = StrokeCap.Round)
                    )
                }
            }

            // 5. Reference and measured lines
            for (line in spec.lines) {
                val s = toOffset(line.start)
                val e = toOffset(line.end)
                drawLine(
                    color = strokeColorForRole(line.role),
                    start = s,
                    end = e,
                    strokeWidth = with(density) { line.strokeWidthDp.dp.toPx() },
                    cap = StrokeCap.Round,
                    pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 8f)) else null
                )
            }

            // 6. Arrows with arrowheads
            for (arrow in spec.arrows) {
                val s = toOffset(arrow.start)
                val e = toOffset(arrow.end)
                val baseColor = strokeColorForRole(arrow.role)
                val color = if (arrow.faint) baseColor.copy(alpha = 0.45f) else baseColor
                drawArrowWithHead(start = s, end = e, color = color, strokePx = with(density) { 3.dp.toPx() })
            }

            // 7. Joint & event markers
            for (marker in spec.markers) {
                val pos = toOffset(marker.position)
                val rPx = with(density) { marker.radiusDp.dp.toPx() }
                drawCircle(
                    color = Color(0xCC0D1117),
                    radius = rPx + 3f,
                    center = pos
                )
                drawCircle(
                    color = strokeColorForRole(marker.role),
                    radius = rPx,
                    center = pos
                )
            }

            // 8. Visual-only region highlight box
            val vh = spec.visualHighlight
            if (vh != null) {
                val tl = toOffset(vh.topLeft)
                val br = toOffset(vh.bottomRight)
                val left = min(tl.x, br.x)
                val top = min(tl.y, br.y)
                val rw = kotlin.math.abs(br.x - tl.x).coerceAtLeast(24f)
                val rh = kotlin.math.abs(br.y - tl.y).coerceAtLeast(24f)
                drawRect(
                    color = Color(0x26FFD54F),
                    topLeft = Offset(left, top),
                    size = Size(rw, rh)
                )
                drawRect(
                    color = Color(0xFFFFD54F),
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                    style = Stroke(
                        width = 4f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 8f))
                    )
                )
            }
        }

        // Top-left header pill showing clean human-readable coaching title (no internal fault IDs)
        Surface(
            color = Color(0xDD0D1117),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .testTag("ovl7_title_badge")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            color = if (spec.isVisualOnly) Color(0xFFFFD54F) else Color(0xFFFF5252),
                            shape = CircleShape
                        )
                )
                Text(
                    text = FaultDisplayNames.titleFor(spec.faultId, spec.title),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
            }
        }

        // Callout labels anchored in normalized space (rendered in a BoxWithConstraints-free proportional layout)
        if (spec.labels.isNotEmpty() || spec.arcs.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 8.dp, bottom = 52.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (arc in spec.arcs) {
                    if (arc.labelText.isNotBlank()) {
                        EvidenceCalloutPill(text = arc.labelText, role = arc.role)
                    }
                }
                for (lbl in spec.labels) {
                    EvidenceCalloutPill(text = lbl.text, role = lbl.role)
                }
            }
        }

        // Timer bar pill (e.g. SQ-5 pause squat timer)
        spec.timerBar?.let { timer ->
            Surface(
                color = Color(0xEE101820),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 44.dp)
                    .testTag("ovl7_timer_bar")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = timer.labelText,
                        color = strokeColorForRole(timer.role),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    val ratio = if (timer.targetDurationSec > 0.0) {
                        (timer.actualDurationSec / timer.targetDurationSec).coerceIn(0.0, 1.0).toFloat()
                    } else 1f
                    Canvas(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .width(140.dp)
                            .height(8.dp)
                    ) {
                        drawRect(color = Color(0xFF374151), size = size)
                        drawRect(
                            color = strokeColorForRole(timer.role),
                            size = Size(size.width * ratio, size.height)
                        )
                    }
                }
            }
        }

        // Inset sparkline card (e.g. DL-11 velocity drop / hitch, BP-5 sticking point)
        spec.insetGraph?.let { graph ->
            Surface(
                color = Color(0xEE0D1117),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .width(168.dp)
                    .testTag("ovl7_inset_graph")
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = graph.title,
                        color = Color(0xFF00E5FF),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .padding(vertical = 4.dp)
                    ) {
                        drawLine(
                            color = Color(0x44FFFFFF),
                            start = Offset(0f, size.height),
                            end = Offset(size.width, size.height),
                            strokeWidth = 1.5f
                        )
                        if (graph.secondarySeries.size >= 2) {
                            val secPath = Path()
                            graph.secondarySeries.forEachIndexed { idx, pt ->
                                val x = (pt.xNorm.coerceIn(0.0, 1.0) * size.width).toFloat()
                                val y = ((1.0 - pt.yNorm.coerceIn(0.0, 1.0)) * size.height).toFloat()
                                if (idx == 0) secPath.moveTo(x, y) else secPath.lineTo(x, y)
                            }
                            drawPath(secPath, color = Color(0x9900E676), style = Stroke(width = 2f))
                        }
                        if (graph.primarySeries.size >= 2) {
                            val priPath = Path()
                            graph.primarySeries.forEachIndexed { idx, pt ->
                                val x = (pt.xNorm.coerceIn(0.0, 1.0) * size.width).toFloat()
                                val y = ((1.0 - pt.yNorm.coerceIn(0.0, 1.0)) * size.height).toFloat()
                                if (idx == 0) priPath.moveTo(x, y) else priPath.lineTo(x, y)
                            }
                            drawPath(priPath, color = Color(0xFFFF5252), style = Stroke(width = 3f))
                        }
                        val fIdx = graph.faultMarkerIndex
                        if (fIdx != null && fIdx in graph.primarySeries.indices) {
                            val pt = graph.primarySeries[fIdx]
                            drawCircle(
                                color = Color(0xFFFFD54F),
                                radius = 5f,
                                center = Offset(
                                    (pt.xNorm.coerceIn(0.0, 1.0) * size.width).toFloat(),
                                    ((1.0 - pt.yNorm.coerceIn(0.0, 1.0)) * size.height).toFloat()
                                )
                            )
                        }
                    }
                    Text(
                        text = graph.annotationText,
                        color = Color(0xFFE5E7EB),
                        fontSize = 10.sp
                    )
                }
            }
        }

        // Visual-only side-by-side reference rep pose comparison card (PRD Section 10 Visual-only issues)
        spec.visualHighlight?.let { vh ->
            Surface(
                color = Color(0xEE111827),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset { IntOffset(0, 0) }
                    .padding(8.dp)
                    .width(184.dp)
                    .testTag("ovl7_visual_comparison_card")
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "Visual (%d%%) • %s",
                            (vh.confidence * 100.0).roundToInt(),
                            vh.regionName
                        ),
                        color = Color(0xFFFFD54F),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                    if (referenceFrame != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "Clean Ref Rep @ %.0f%% phase",
                                vh.referencePhaseFraction * 100.0
                            ),
                            color = Color(0xFF00E676),
                            fontSize = 10.sp
                        )
                        MiniReferenceStickFigure(
                            frame = referenceFrame,
                            nearSide = nearSide,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                        )
                    }
                    Text(
                        text = vh.whatISee,
                        color = Color(0xFFD1D5DB),
                        fontSize = 10.sp,
                        maxLines = 3
                    )
                }
            }
        }
    }
}

@Composable
private fun EvidenceCalloutPill(
    text: String,
    role: EvidenceRole
) {
    Surface(
        color = Color(0xDD0D1117),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            color = strokeColorForRole(role),
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun MiniReferenceStickFigure(
    frame: PoseFrame,
    nearSide: BodySide,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val segments: List<Pair<LandmarkIndex, LandmarkIndex>> = listOf(
            SideLandmarkIndices.shoulder(nearSide) to SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(nearSide) to SideLandmarkIndices.knee(nearSide),
            SideLandmarkIndices.knee(nearSide) to SideLandmarkIndices.ankle(nearSide),
            SideLandmarkIndices.shoulder(nearSide) to SideLandmarkIndices.elbow(nearSide),
            SideLandmarkIndices.elbow(nearSide) to SideLandmarkIndices.wrist(nearSide)
        )
        for ((a, b) in segments) {
            val la = frame.imageLandmark(a)
            val lb = frame.imageLandmark(b)
            drawLine(
                color = Color(0xFF00E676),
                start = Offset((la.x * size.width).toFloat(), (la.y * size.height).toFloat()),
                end = Offset((lb.x * size.width).toFloat(), (lb.y * size.height).toFloat()),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
        }
    }
}

private fun DrawScope.drawArrowWithHead(
    start: Offset,
    end: Offset,
    color: Color,
    strokePx: Float
) {
    drawLine(
        color = color,
        start = start,
        end = end,
        strokeWidth = strokePx,
        cap = StrokeCap.Round
    )
    val dx = end.x - start.x
    val dy = end.y - start.y
    if (dx * dx + dy * dy < 16f) return
    val angle = atan2(dy.toDouble(), dx.toDouble())
    val headLen = strokePx * 3.5f
    val spread = Math.toRadians(28.0)
    val p1 = Offset(
        x = (end.x - headLen * cos(angle - spread)).toFloat(),
        y = (end.y - headLen * sin(angle - spread)).toFloat()
    )
    val p2 = Offset(
        x = (end.x - headLen * cos(angle + spread)).toFloat(),
        y = (end.y - headLen * sin(angle + spread)).toFloat()
    )
    val headPath = Path().apply {
        moveTo(end.x, end.y)
        lineTo(p1.x, p1.y)
        lineTo(p2.x, p2.y)
        close()
    }
    drawPath(headPath, color = color)
}

private fun strokeColorForRole(role: EvidenceRole): Color = when (role) {
    EvidenceRole.MEASURED_RED -> Color(0xFFFF5252)
    EvidenceRole.TARGET_GREEN -> Color(0xFF00E676)
    EvidenceRole.REFERENCE_NEUTRAL -> Color(0xFFE0E0E0)
    EvidenceRole.PHASE_ECCENTRIC -> Color(0xFF40C4FF)
    EvidenceRole.PHASE_CONCENTRIC -> Color(0xFF00E676)
    EvidenceRole.VISUAL_HIGHLIGHT -> Color(0xFFFFD54F)
}

private fun fillColorForRole(role: EvidenceRole): Color = when (role) {
    EvidenceRole.MEASURED_RED -> Color(0x33FF5252)
    EvidenceRole.TARGET_GREEN -> Color(0x3300E676)
    EvidenceRole.REFERENCE_NEUTRAL -> Color(0x22FFFFFF)
    EvidenceRole.PHASE_ECCENTRIC -> Color(0x2240C4FF)
    EvidenceRole.PHASE_CONCENTRIC -> Color(0x2200E676)
    EvidenceRole.VISUAL_HIGHLIGHT -> Color(0x26FFD54F)
}

/**
 * Side-by-side "Start of Rep vs Moment of Fault" visual comparison strip embedded directly inside
 * each Coaching Card so the lifter can immediately see *how* their body position changed
 * (for example, how their hips shot up faster than their shoulders on Rep 2, tipping the torso forward).
 */
@Composable
fun IssueBeforeAndFaultComparisonCard(
    faultId: String,
    repLabel: String,
    startFrame: PoseFrame,
    faultFrame: PoseFrame,
    overlaySpec: FaultEvidenceOverlaySpec?,
    videoFile: File?,
    videoStartOffsetRawMs: Long = 0L,
    nearSide: BodySide = BodySide.LEFT,
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    modifier: Modifier = Modifier
) {
    val isInspection = LocalInspectionMode.current
    val isRobolectric = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }

    val (startBitmap, faultBitmap) = remember(
        videoFile?.absolutePath,
        startFrame.timestampMs,
        faultFrame.timestampMs,
        videoStartOffsetRawMs
    ) {
        if (isInspection || isRobolectric || videoFile == null || !videoFile.exists() || videoFile.length() < 1024L) {
            null to null
        } else {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoFile.absolutePath)
                val relStartUs = (startFrame.timestampMs - videoStartOffsetRawMs).coerceAtLeast(0L) * 1000L
                val relFaultUs = (faultFrame.timestampMs - videoStartOffsetRawMs).coerceAtLeast(0L) * 1000L
                val b1 = retriever.getFrameAtTime(relStartUs, MediaMetadataRetriever.OPTION_CLOSEST)?.asImageBitmap()
                val b2 = retriever.getFrameAtTime(relFaultUs, MediaMetadataRetriever.OPTION_CLOSEST)?.asImageBitmap()
                b1 to b2
            } catch (_: Throwable) {
                null to null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    val startBackDeg = Geometry.backAngle(startFrame, nearSide, thresholds)?.degrees?.roundToInt()
    val faultBackDeg = Geometry.backAngle(faultFrame, nearSide, thresholds)?.degrees?.roundToInt()
    val riseRatio = Geometry.hipShoulderRiseRatio(startFrame, faultFrame, nearSide, thresholds)
    val isHipShootFault = faultId.equals("DL-7", ignoreCase = true) || faultId.equals("SQ-2", ignoreCase = true)

    val rightBadge = when {
        isHipShootFault && faultBackDeg != null ->
            "Back ${faultBackDeg}°"
        isHipShootFault && riseRatio != null && riseRatio > 1.2 ->
            String.format(Locale.US, "Hips ↑ %.1f×", riseRatio.coerceAtMost(4.0))
        else -> "Focus"
    }

    val captionText = when {
        isHipShootFault && startBackDeg != null && faultBackDeg != null && startBackDeg > faultBackDeg + 2 ->
            "At the start of $repLabel your back angle was ${startBackDeg}°. As you pulled, your hips shot up faster than the bar—tipping your torso down to ${faultBackDeg}° (red line vs dashed green setup angle)."
        isHipShootFault && riseRatio != null ->
            String.format(
                Locale.US,
                "Off the floor on %s, your hips rose %.1f× faster than your shoulders—compare the red hip rise arrow against your dashed green setup line.",
                repLabel,
                riseRatio
            )
        overlaySpec?.labels?.isNotEmpty() == true ->
            overlaySpec.labels.first().text
        else ->
            "Left shows your position entering $repLabel; right highlights the exact moment to clean up."
    }

    Surface(
        color = Color(0xFF111822),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF283545), RoundedCornerShape(12.dp))
            .testTag("issue_visual_comparison_${faultId.lowercase()}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Panel 1: Start of Rep
                ComparisonPosePanel(
                    headerText = "1. Start ($repLabel)",
                    badgeText = startBackDeg?.let { "Back ${it}°" },
                    badgeColor = Color(0xFF00E676),
                    backdrop = startBitmap,
                    frame = startFrame,
                    referenceStartFrame = null,
                    nearSide = nearSide,
                    highlightFault = false,
                    isHipShootFault = isHipShootFault,
                    modifier = Modifier.weight(1f).height(138.dp)
                )

                // Panel 2: Fault Moment
                ComparisonPosePanel(
                    headerText = if (isHipShootFault) "2. Hips Rose Early" else "2. Key Moment",
                    badgeText = rightBadge,
                    badgeColor = Color(0xFFFF5252),
                    backdrop = faultBitmap,
                    frame = faultFrame,
                    referenceStartFrame = startFrame,
                    nearSide = nearSide,
                    highlightFault = true,
                    isHipShootFault = isHipShootFault,
                    modifier = Modifier.weight(1f).height(138.dp)
                )
            }

            Text(
                text = captionText,
                color = Color(0xFFCBD5E1),
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun ComparisonPosePanel(
    headerText: String,
    badgeText: String?,
    badgeColor: Color,
    backdrop: ImageBitmap?,
    frame: PoseFrame,
    referenceStartFrame: PoseFrame?,
    nearSide: BodySide,
    highlightFault: Boolean,
    isHipShootFault: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color(0xFF0A0F16))
            .border(
                width = 1.dp,
                color = if (highlightFault) Color(0x66FF5252) else Color(0x4400E676),
                shape = RoundedCornerShape(9.dp)
            )
    ) {
        if (backdrop != null) {
            Image(
                bitmap = backdrop,
                contentDescription = headerText,
                contentScale = ContentScale.Crop,
                alpha = 0.48f,
                modifier = Modifier.fillMaxSize()
            )
        }

        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 18.dp)) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f || frame.numPosesDetected <= 0) return@Canvas

            // Auto-crop/zoom around the lifter's bounding box so the posture change is large and unmistakable!
            val keyIndices = listOf(
                SideLandmarkIndices.shoulder(nearSide),
                SideLandmarkIndices.hip(nearSide),
                SideLandmarkIndices.knee(nearSide),
                SideLandmarkIndices.ankle(nearSide),
                SideLandmarkIndices.wrist(nearSide)
            )
            val allPts = buildList {
                keyIndices.forEach { add(frame.imageLandmark(it)) }
                referenceStartFrame?.let { rf ->
                    if (rf.numPosesDetected > 0) keyIndices.forEach { add(rf.imageLandmark(it)) }
                }
            }
            val minX = (allPts.minOf { it.x } - 0.10).coerceAtLeast(0.0)
            val maxX = (allPts.maxOf { it.x } + 0.10).coerceAtMost(1.0)
            val minY = (allPts.minOf { it.y } - 0.10).coerceAtLeast(0.0)
            val maxY = (allPts.maxOf { it.y } + 0.08).coerceAtMost(1.0)
            val spanX = (maxX - minX).coerceAtLeast(0.22)
            val spanY = (maxY - minY).coerceAtLeast(0.28)

            fun mapPt(f: PoseFrame, idx: LandmarkIndex): Offset {
                val lm = f.imageLandmark(idx)
                val nx = ((lm.x - minX) / spanX).coerceIn(0.04, 0.96)
                val ny = ((lm.y - minY) / spanY).coerceIn(0.04, 0.96)
                return Offset((nx * w).toFloat(), (ny * h).toFloat())
            }

            // If comparing fault moment, draw starting hip-height baseline + parallel green setup-angle line from current hip
            if (highlightFault && referenceStartFrame != null && referenceStartFrame.numPosesDetected > 0) {
                val refHip = mapPt(referenceStartFrame, SideLandmarkIndices.hip(nearSide))
                val refSh = mapPt(referenceStartFrame, SideLandmarkIndices.shoulder(nearSide))
                val curHip = mapPt(frame, SideLandmarkIndices.hip(nearSide))
                val idealShFromCurHip = Offset(
                    x = (curHip.x + (refSh.x - refHip.x)).coerceIn(4f, w - 4f),
                    y = (curHip.y + (refSh.y - refHip.y)).coerceIn(4f, h - 4f)
                )
                // Dashed green line anchored at current hip showing where chest SHOULD be if back angle stayed constant
                drawLine(
                    color = Color(0xDD00E676),
                    start = curHip,
                    end = idealShFromCurHip,
                    strokeWidth = 4.5f,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f))
                )
                if (isHipShootFault) {
                    // Subtle horizontal baseline at starting hip height + upward red arrow to current hip height
                    drawLine(
                        color = Color(0x8894A3B8),
                        start = Offset((curHip.x - 24f).coerceAtLeast(2f), refHip.y),
                        end = Offset((curHip.x + 24f).coerceAtMost(w - 2f), refHip.y),
                        strokeWidth = 2.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                    )
                    drawArrowWithHead(
                        start = Offset(curHip.x, refHip.y),
                        end = curHip,
                        color = Color(0xFFFF5252),
                        strokePx = 4.5f
                    )
                }
            }

            val limbs = listOf(
                SideLandmarkIndices.hip(nearSide) to SideLandmarkIndices.knee(nearSide),
                SideLandmarkIndices.knee(nearSide) to SideLandmarkIndices.ankle(nearSide),
                SideLandmarkIndices.shoulder(nearSide) to SideLandmarkIndices.elbow(nearSide),
                SideLandmarkIndices.elbow(nearSide) to SideLandmarkIndices.wrist(nearSide)
            )
            for ((a, b) in limbs) {
                drawLine(
                    color = Color(0xCC94A3B8),
                    start = mapPt(frame, a),
                    end = mapPt(frame, b),
                    strokeWidth = 4.5f,
                    cap = StrokeCap.Round
                )
            }

            // Highlight torso line (green on start frame, coral-red on fault frame)
            val hipOff = mapPt(frame, SideLandmarkIndices.hip(nearSide))
            val shOff = mapPt(frame, SideLandmarkIndices.shoulder(nearSide))
            val torsoColor = if (highlightFault) Color(0xFFFF5252) else Color(0xFF00E676)
            drawLine(
                color = torsoColor,
                start = hipOff,
                end = shOff,
                strokeWidth = 6.5f,
                cap = StrokeCap.Round
            )
            drawCircle(color = torsoColor, radius = 6.5f, center = hipOff)
            drawCircle(color = Color.White, radius = 5.5f, center = shOff)
            // Bar dot at wrist
            val wristOff = mapPt(frame, SideLandmarkIndices.wrist(nearSide))
            drawCircle(color = Color(0xFFFFEA00), radius = 6f, center = wristOff)
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color(0xBB080C12))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = headerText,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (badgeText != null) {
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
            }
        }
    }
}
