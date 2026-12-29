package com.example.formcoach.ui.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.overlay.CorrectedPoseGhostCalculator
import com.example.formcoach.core.overlay.CorrectedPoseGhostSpec
import com.example.formcoach.core.overlay.EvidenceRole
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.EvidenceVisibility
import com.example.formcoach.core.overlay.NormPoint
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.ui.theme.LocalFormCoachColors
import java.io.File
import java.util.Collections
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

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
    showFloatingTextCards: Boolean = false,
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

        // Optional floating text cards — disabled by default on video replay so text never occludes the lifter
        if (showFloatingTextCards) {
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
        }

        // Timer bar pill (only when floating text cards are enabled)
        if (showFloatingTextCards) spec.timerBar?.let { timer ->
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

        // Inset sparkline card (only when floating text cards are enabled)
        if (showFloatingTextCards) spec.insetGraph?.let { graph ->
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

        // Visual-only side-by-side reference rep pose comparison card (only when floating text cards are enabled)
        if (showFloatingTextCards) spec.visualHighlight?.let { vh ->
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
 * Shared bounded LRU video-frame cache + hardware MediaCodec concurrency limiter (`Semaphore(2)`).
 * Eliminates UI-thread MediaMetadataRetriever freezes when opening Deadlift Review or scrolling History.
 */
object VideoFrameBitmapCache {
    private val decodeSemaphore = Semaphore(2)
    private val cache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(36, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 32
        }
    )

    private fun keyFor(file: File, timeUs: Long, option: Int, maxDimPx: Int): String =
        "${file.absolutePath}|${file.lastModified()}|$timeUs|$option|$maxDimPx"

    fun getCached(
        file: File?,
        sampleAtMs: Long,
        option: Int = MediaMetadataRetriever.OPTION_CLOSEST,
        maxDimPx: Int = 720
    ): ImageBitmap? {
        if (file == null) return null
        val timeUs = sampleAtMs.coerceAtLeast(0L) * 1000L
        return cache[keyFor(file, timeUs, option, maxDimPx)]
    }

    suspend fun decodeAsync(
        file: File?,
        sampleAtMs: Long,
        option: Int = MediaMetadataRetriever.OPTION_CLOSEST,
        maxDimPx: Int = 720
    ): ImageBitmap? {
        if (file == null || !file.exists() || file.length() < 1024L) return null
        val timeUs = sampleAtMs.coerceAtLeast(0L) * 1000L
        val cacheKey = keyFor(file, timeUs, option, maxDimPx)
        cache[cacheKey]?.let { return it }

        return withContext(Dispatchers.IO) {
            cache[cacheKey]?.let { return@withContext it }
            decodeSemaphore.withPermit {
                cache[cacheKey]?.let { return@withPermit it }
                val retriever = MediaMetadataRetriever()
                val decoded: Bitmap? = try {
                    retriever.setDataSource(file.absolutePath)
                    retriever.getScaledFrameAtTime(timeUs, option, maxDimPx, maxDimPx)
                        ?: retriever.getFrameAtTime(timeUs, option)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
                decoded?.asImageBitmap()?.also { img ->
                    cache[cacheKey] = img
                }
            }
        }
    }
}

/**
 * Pixel-locked crop window in source-bitmap pixel coordinates so `Canvas.drawImage` and
 * normalized MediaPipe landmark projections (`mapNormalizedToCanvas`) share the exact same
 * sub-pixel coordinate transform without stretching or padding drift.
 */
internal data class AlignedCropWindow(
    val srcOffset: IntOffset,
    val srcSize: IntSize,
    val cropLeftPx: Float,
    val cropTopPx: Float,
    val cropWidthPx: Float,
    val cropHeightPx: Float,
    val sourceWidthPx: Float,
    val sourceHeightPx: Float
) {
    fun mapNormalizedToCanvas(nx: Double, ny: Double, canvasWidth: Float, canvasHeight: Float): Offset {
        val srcX = (nx * sourceWidthPx).toFloat()
        val srcY = (ny * sourceHeightPx).toFloat()
        return Offset(
            x = ((srcX - cropLeftPx) / cropWidthPx) * canvasWidth,
            y = ((srcY - cropTopPx) / cropHeightPx) * canvasHeight
        )
    }
}

internal fun computeAlignedCropWindow(
    normalizedPoints: List<NormPoint>,
    sourceWidthPx: Int,
    sourceHeightPx: Int,
    canvasWidthPx: Float,
    canvasHeightPx: Float
): AlignedCropWindow {
    val imgW = sourceWidthPx.coerceAtLeast(1).toFloat()
    val imgH = sourceHeightPx.coerceAtLeast(1).toFloat()
    val panelAspect = if (canvasHeightPx > 1f && canvasWidthPx > 1f) {
        canvasWidthPx / canvasHeightPx
    } else {
        imgW / imgH
    }

    val minXPx = normalizedPoints.minOfOrNull { (it.x.coerceIn(0.0, 1.0) * imgW).toFloat() } ?: (imgW * 0.2f)
    val maxXPx = normalizedPoints.maxOfOrNull { (it.x.coerceIn(0.0, 1.0) * imgW).toFloat() } ?: (imgW * 0.8f)
    val minYPx = normalizedPoints.minOfOrNull { (it.y.coerceIn(0.0, 1.0) * imgH).toFloat() } ?: (imgH * 0.18f)
    val maxYPx = normalizedPoints.maxOfOrNull { (it.y.coerceIn(0.0, 1.0) * imgH).toFloat() } ?: (imgH * 0.88f)

    val bodyW = (maxXPx - minXPx).coerceAtLeast(imgW * 0.30f)
    val bodyH = (maxYPx - minYPx).coerceAtLeast(imgH * 0.44f)
    val padX = bodyW * 0.34f
    val padTop = bodyH * 0.28f
    val padBottom = bodyH * 0.22f

    val centerX = (minXPx + maxXPx) * 0.5f
    val centerY = ((minYPx - padTop) + (maxYPx + padBottom)) * 0.5f

    var wantW = bodyW + 2f * padX
    var wantH = bodyH + padTop + padBottom

    if (wantW / wantH < panelAspect) {
        wantW = wantH * panelAspect
    } else {
        wantH = wantW / panelAspect
    }

    if (wantW > imgW) {
        wantW = imgW
        wantH = (imgW / panelAspect).coerceAtMost(imgH)
    }
    if (wantH > imgH) {
        wantH = imgH
        wantW = (imgH * panelAspect).coerceAtMost(imgW)
    }

    wantW = wantW.coerceAtLeast(1f)
    wantH = wantH.coerceAtLeast(1f)

    val left = (centerX - wantW * 0.5f).coerceIn(0f, (imgW - wantW).coerceAtLeast(0f))
    val top = (centerY - wantH * 0.5f).coerceIn(0f, (imgH - wantH).coerceAtLeast(0f))

    val intLeft = left.roundToInt().coerceIn(0, (sourceWidthPx - 1).coerceAtLeast(0))
    val intTop = top.roundToInt().coerceIn(0, (sourceHeightPx - 1).coerceAtLeast(0))
    val intW = wantW.roundToInt().coerceIn(1, (sourceWidthPx - intLeft).coerceAtLeast(1))
    val intH = wantH.roundToInt().coerceIn(1, (sourceHeightPx - intTop).coerceAtLeast(1))

    return AlignedCropWindow(
        srcOffset = IntOffset(intLeft, intTop),
        srcSize = IntSize(intW, intH),
        cropLeftPx = intLeft.toFloat(),
        cropTopPx = intTop.toFloat(),
        cropWidthPx = intW.toFloat(),
        cropHeightPx = intH.toFloat(),
        sourceWidthPx = imgW,
        sourceHeightPx = imgH
    )
}

/**
 * OnForm / Coach's Eye style annotated telestrator card embedded inside each Coaching Card:
 * - For single-moment positional faults (Setup, Bar Drift, Squat Depth, Lockout, Descent), shows
 *   ONE large, pixel-aligned freeze-frame at the exact phase of the fault with Red ("Your position")
 *   vs. Dashed Green + Arrow ("Target fix").
 * - For dynamic timing faults (`DL-7` Hips Shot Up Early, `SQ-2` Hips Rose Faster Than Chest), shows
 *   a clear 2-step sequence (`1. At Liftoff` → `2. Early Pull`) illustrating how the back angle shifted.
 * - Decodes frames asynchronously off the UI thread (`OPTION_CLOSEST`) via `VideoFrameBitmapCache`.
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
    scalePxPerCm: Double = 3.5,
    measuredValue: Double? = null,
    thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    onWatchSlowMo: (() -> Unit)? = null,
    /** When set, the frame is shown without any drawing and this plain-English reason replaces the legend. */
    drawingHiddenReason: String? = null,
    modifier: Modifier = Modifier
) {
    val isInspection = LocalInspectionMode.current
    val isRobolectric = remember { android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    val normFaultId = remember(faultId) { faultId.trim().uppercase() }
    val guide = remember(normFaultId, measuredValue) {
        FaultDisplayNames.visualCoachingGuideFor(normFaultId, measuredValue)
    }

    val relStartMs = (startFrame.timestampMs - videoStartOffsetRawMs).coerceAtLeast(0L)
    val relFaultMs = (faultFrame.timestampMs - videoStartOffsetRawMs).coerceAtLeast(0L)

    var startBitmap by remember(videoFile?.absolutePath, relStartMs, guide.isTwoStepSequence) {
        mutableStateOf(
            if (!guide.isTwoStepSequence || isInspection || isRobolectric) {
                null
            } else {
                VideoFrameBitmapCache.getCached(
                    file = videoFile,
                    sampleAtMs = relStartMs,
                    option = MediaMetadataRetriever.OPTION_CLOSEST
                )
            }
        )
    }
    var faultBitmap by remember(videoFile?.absolutePath, relFaultMs) {
        mutableStateOf(
            if (isInspection || isRobolectric) {
                null
            } else {
                VideoFrameBitmapCache.getCached(
                    file = videoFile,
                    sampleAtMs = relFaultMs,
                    option = MediaMetadataRetriever.OPTION_CLOSEST
                )
            }
        )
    }

    LaunchedEffect(videoFile?.absolutePath, relStartMs, relFaultMs, guide.isTwoStepSequence) {
        if (!isInspection && !isRobolectric && videoFile != null) {
            if (faultBitmap == null) {
                faultBitmap = VideoFrameBitmapCache.decodeAsync(
                    file = videoFile,
                    sampleAtMs = relFaultMs,
                    option = MediaMetadataRetriever.OPTION_CLOSEST
                )
            }
            if (guide.isTwoStepSequence && startBitmap == null) {
                startBitmap = VideoFrameBitmapCache.decodeAsync(
                    file = videoFile,
                    sampleAtMs = relStartMs,
                    option = MediaMetadataRetriever.OPTION_CLOSEST
                )
            }
        }
    }

    val setupGhostSpec = remember(normFaultId, faultFrame, nearSide, scalePxPerCm, thresholds) {
        if (normFaultId in CorrectedPoseGhostCalculator.SUPPORTED_STATIC_SETUP_FAULT_IDS) {
            CorrectedPoseGhostCalculator.compute(
                faultId = normFaultId,
                frame = faultFrame,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm.takeIf { it > 0.1 } ?: 3.5,
                thresholds = thresholds
            )
        } else {
            null
        }
    }

    val startBackDeg = Geometry.backAngle(startFrame, nearSide, thresholds)?.degrees?.roundToInt()
    val faultBackDeg = Geometry.backAngle(faultFrame, nearSide, thresholds)?.degrees?.roundToInt()

    val redLegendText = remember(guide, startBackDeg, faultBackDeg) {
        if (guide.isTwoStepSequence && startBackDeg != null && faultBackDeg != null && startBackDeg > faultBackDeg + 2) {
            "Hips shot up after liftoff, tipping your back from ${startBackDeg}° down to ${faultBackDeg}° (red line)."
        } else {
            guide.redWhatHappened
        }
    }

    val deltaSecLabel = remember(startFrame.timestampMs, faultFrame.timestampMs) {
        val dtSec = ((faultFrame.timestampMs - startFrame.timestampMs).coerceAtLeast(100L)) / 1000.0
        String.format(Locale.US, "+%.1fs", dtSec)
    }

    val colors = LocalFormCoachColors.current
    Surface(
        color = colors.cardSubtle,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
            .testTag("issue_visual_comparison_${faultId.lowercase()}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top context strip: Example Rep + Phase on left, "Yours vs Target" color legend on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$repLabel • ${guide.phaseTitle}",
                    color = colors.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                )
                if (drawingHiddenReason == null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LegendDotChip(color = Color(0xFFFF5252), label = "Yours")
                        LegendDotChip(color = Color(0xFF00E676), label = "Target")
                    }
                }
            }

            if (guide.isTwoStepSequence) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { base -> if (onWatchSlowMo != null) base.clickable { onWatchSlowMo() } else base },
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelestratorPosePanel(
                        headerText = if (normFaultId == "SQ-2") "1. Bottom" else "1. At Liftoff",
                        badgeText = startBackDeg?.let { "${it}°" } ?: "Start",
                        badgeColor = Color(0xFF00E676),
                        backdrop = startBitmap,
                        frame = startFrame,
                        referenceStartFrame = null,
                        setupGhostSpec = null,
                        faultId = normFaultId,
                        nearSide = nearSide,
                        thresholds = thresholds,
                        isReferenceStartStep = true,
                        showSlowMoHint = false,
                        modifier = Modifier.weight(1f).height(166.dp)
                    )
                    TelestratorPosePanel(
                        headerText = if (normFaultId == "SQ-2") "2. Ascent ($deltaSecLabel)" else "2. Pull ($deltaSecLabel)",
                        badgeText = faultBackDeg?.let { "${it}°" } ?: "Hips ↑",
                        badgeColor = Color(0xFFFF5252),
                        backdrop = faultBitmap,
                        frame = faultFrame,
                        referenceStartFrame = startFrame,
                        setupGhostSpec = null,
                        faultId = normFaultId,
                        nearSide = nearSide,
                        thresholds = thresholds,
                        isReferenceStartStep = false,
                        showSlowMoHint = onWatchSlowMo != null,
                        modifier = Modifier.weight(1f).height(166.dp)
                    )
                }
            } else {
                TelestratorPosePanel(
                    headerText = guide.phaseTitle,
                    badgeText = null,
                    badgeColor = Color(0xFFFF5252),
                    backdrop = faultBitmap,
                    frame = faultFrame,
                    referenceStartFrame = null,
                    setupGhostSpec = setupGhostSpec,
                    faultId = normFaultId,
                    nearSide = nearSide,
                    thresholds = thresholds,
                    isReferenceStartStep = false,
                    showSlowMoHint = onWatchSlowMo != null,
                    drawGraphics = drawingHiddenReason == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(212.dp)
                        .let { base -> if (onWatchSlowMo != null) base.clickable { onWatchSlowMo() } else base }
                )
            }

            if (drawingHiddenReason != null) {
                // Nothing was measured from this camera angle, so there are no red/green lines to explain
                Text(
                    text = drawingHiddenReason,
                    color = colors.mutedInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("issue_drawing_hidden_reason")
                )
            } else
            // Explicit 2-line coach legend directly linking the red & green telestrator lines to action
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                VisualKeyRow(
                    dotColor = Color(0xFFFF5252),
                    prefix = "What happened:",
                    body = redLegendText
                )
                VisualKeyRow(
                    dotColor = Color(0xFF00E676),
                    prefix = "How to fix:",
                    body = guide.greenHowToFix
                )
            }
        }
    }
}

@Composable
private fun LegendDotChip(color: Color, label: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            color = LocalFormCoachColors.current.mutedInk,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun VisualKeyRow(
    dotColor: Color,
    prefix: String,
    body: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = "$prefix $body",
            color = LocalFormCoachColors.current.ink,
            fontSize = 12.sp,
            lineHeight = 16.sp
        )
    }
}

@Composable
private fun TelestratorPosePanel(
    headerText: String,
    badgeText: String?,
    badgeColor: Color,
    backdrop: ImageBitmap?,
    frame: PoseFrame,
    referenceStartFrame: PoseFrame?,
    setupGhostSpec: CorrectedPoseGhostSpec?,
    faultId: String,
    nearSide: BodySide,
    thresholds: ThresholdConfig,
    isReferenceStartStep: Boolean,
    showSlowMoHint: Boolean,
    drawGraphics: Boolean = true,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A0F16))
            .border(
                width = 1.dp,
                color = if (isReferenceStartStep) Color(0x5500E676) else Color(0x55FF5252),
                shape = RoundedCornerShape(10.dp)
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@Canvas

            val srcW = backdrop?.width ?: frame.frameWidthPx.takeIf { it > 0 } ?: 720
            val srcH = backdrop?.height ?: frame.frameHeightPx.takeIf { it > 0 } ?: 1280

            if (frame.numPosesDetected <= 0) {
                if (backdrop != null) {
                    drawImage(
                        image = backdrop,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                        alpha = 0.86f
                    )
                }
                return@Canvas
            }

            val keyIndices = buildList {
                add(SideLandmarkIndices.shoulder(nearSide))
                add(SideLandmarkIndices.elbow(nearSide))
                add(SideLandmarkIndices.wrist(nearSide))
                add(SideLandmarkIndices.hip(nearSide))
                add(SideLandmarkIndices.knee(nearSide))
                add(SideLandmarkIndices.ankle(nearSide))
                add(SideLandmarkIndices.heel(nearSide))
                add(SideLandmarkIndices.footIndex(nearSide))
                if (faultId == "BP-6") {
                    add(SideLandmarkIndices.indexFinger(nearSide))
                }
                if (faultId == "SQ-8" || faultId == "SQ-11" || faultId == "OP-8" || faultId == "BP-8") {
                    val opp = nearSide.opposite()
                    add(SideLandmarkIndices.shoulder(opp))
                    add(SideLandmarkIndices.elbow(opp))
                    add(SideLandmarkIndices.wrist(opp))
                    add(SideLandmarkIndices.hip(opp))
                    add(SideLandmarkIndices.knee(opp))
                    add(SideLandmarkIndices.ankle(opp))
                }
            }
            val normBoundsPts = buildList {
                for (idx in keyIndices) {
                    val lm = frame.imageLandmark(idx)
                    add(NormPoint(lm.x, lm.y))
                }
                referenceStartFrame?.takeIf { it.numPosesDetected > 0 }?.let { rf ->
                    for (idx in keyIndices) {
                        val lm = rf.imageLandmark(idx)
                        add(NormPoint(lm.x, lm.y))
                    }
                }
                setupGhostSpec?.segments?.forEach { seg ->
                    add(seg.start)
                    add(seg.end)
                }
            }

            val crop = computeAlignedCropWindow(
                normalizedPoints = normBoundsPts,
                sourceWidthPx = srcW,
                sourceHeightPx = srcH,
                canvasWidthPx = w,
                canvasHeightPx = h
            )

            if (backdrop != null) {
                drawImage(
                    image = backdrop,
                    srcOffset = crop.srcOffset,
                    srcSize = crop.srcSize,
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                    alpha = 0.86f
                )
            }

            if (drawGraphics) drawFaultTelestratorGraphics(
                crop = crop,
                frame = frame,
                referenceStartFrame = referenceStartFrame,
                setupGhostSpec = setupGhostSpec,
                faultId = faultId,
                nearSide = nearSide,
                thresholds = thresholds,
                isReferenceStartStep = isReferenceStartStep
            )
        }

        if (badgeText != null || isReferenceStartStep || faultId == "DL-7" || faultId == "SQ-2") {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color(0xB8080C12))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = headerText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                if (badgeText != null) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1
                    )
                }
            }
        }

        if (showSlowMoHint) {
            Surface(
                color = Color(0xCC0B1120),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(999.dp))
            ) {
                Text(
                    text = "▶ 0.5× Slow-Mo",
                    color = Color(0xFF7DD3FC),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

private fun DrawScope.drawOutlinedSegment(
    start: Offset,
    end: Offset,
    color: Color,
    strokePx: Float,
    dashed: Boolean = false
) {
    val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 8f)) else null
    drawLine(
        color = Color(0xAA000000),
        start = start,
        end = end,
        strokeWidth = strokePx + 3.5f,
        cap = StrokeCap.Round,
        pathEffect = dash
    )
    drawLine(
        color = color,
        start = start,
        end = end,
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
        pathEffect = dash
    )
}

private fun DrawScope.drawJointRing(center: Offset, fill: Color, radiusPx: Float = 6.5f) {
    drawCircle(color = Color(0xCC000000), radius = radiusPx + 2.2f, center = center)
    drawCircle(color = fill, radius = radiusPx, center = center)
}

/**
 * Hip-shift drawing (SQ-11): the arrow starts on the stance centre line, level with the pelvis, and ends at the
 * pelvis centre, i.e. it points in the direction the hips shifted.
 */
internal fun hipShiftArrowEndpoints(pelvisCenter: Offset, stanceCenterX: Float): Pair<Offset, Offset> =
    Offset(stanceCenterX, pelvisCenter.y) to pelvisCenter

private fun DrawScope.drawFaultTelestratorGraphics(
    crop: AlignedCropWindow,
    frame: PoseFrame,
    referenceStartFrame: PoseFrame?,
    setupGhostSpec: CorrectedPoseGhostSpec?,
    faultId: String,
    nearSide: BodySide,
    thresholds: ThresholdConfig,
    isReferenceStartStep: Boolean
) {
    val w = size.width
    val h = size.height
    val coral = Color(0xFFFF5252)
    val green = Color(0xFF00E676)
    val barGold = Color(0xFFFFEA00)
    val contextBone = Color(0xAA94A3B8)

    fun pt(f: PoseFrame, idx: LandmarkIndex): Offset {
        val lm = f.imageLandmark(idx)
        return crop.mapNormalizedToCanvas(lm.x, lm.y, w, h)
    }

    fun normPt(np: NormPoint): Offset = crop.mapNormalizedToCanvas(np.x, np.y, w, h)

    // Visibility gate (same bar as the rules): draw nothing rather than lines through joints the camera couldn't see
    if (!EvidenceVisibility.isClearlyVisible(frame, faultId, nearSide, thresholds)) return

    val sh = pt(frame, SideLandmarkIndices.shoulder(nearSide))
    val el = pt(frame, SideLandmarkIndices.elbow(nearSide))
    val wr = pt(frame, SideLandmarkIndices.wrist(nearSide))
    val hip = pt(frame, SideLandmarkIndices.hip(nearSide))
    val kn = pt(frame, SideLandmarkIndices.knee(nearSide))
    val an = pt(frame, SideLandmarkIndices.ankle(nearSide))
    val heel = pt(frame, SideLandmarkIndices.heel(nearSide))
    val toe = pt(frame, SideLandmarkIndices.footIndex(nearSide))
    val midfootX = an.x * 0.45f + toe.x * 0.55f

    // Subtle body context skeleton so the lifter sees how joints connect on the photo
    val contextSegments = listOf(hip to kn, kn to an, sh to el, el to wr, sh to hip)
    for ((a, b) in contextSegments) {
        drawLine(
            color = Color(0x66000000),
            start = a,
            end = b,
            strokeWidth = 6f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = contextBone,
            start = a,
            end = b,
            strokeWidth = 3.2f,
            cap = StrokeCap.Round
        )
    }

    if (isReferenceStartStep) {
        // Step 1 of DL-7 / SQ-2 sequence: clean green starting torso wedge
        drawOutlinedSegment(start = hip, end = sh, color = green, strokePx = 6.5f)
        drawJointRing(hip, green, 6.5f)
        drawJointRing(sh, Color.White, 5.5f)
        drawJointRing(wr, barGold, 6f)
        return
    }

    when (faultId) {
        "DL-1" -> {
            // Vertical dashed green mid-foot plumb line + coral bar offset + green arrow to mid-foot
            val plumbTopY = min(kn.y, wr.y) - h * 0.16f
            val plumbBottomY = (maxOf(an.y, toe.y) + h * 0.04f).coerceAtMost(h - 6f)
            drawOutlinedSegment(
                start = Offset(midfootX, plumbBottomY),
                end = Offset(midfootX, plumbTopY.coerceAtLeast(8f)),
                color = green,
                strokePx = 4.5f,
                dashed = true
            )
            drawOutlinedSegment(
                start = wr,
                end = Offset(wr.x, plumbBottomY),
                color = coral,
                strokePx = 4.5f
            )
            val targetAtBarY = Offset(midfootX, wr.y)
            if (abs(wr.x - midfootX) > 8f) {
                drawArrowWithHead(
                    start = wr,
                    end = targetAtBarY,
                    color = green,
                    strokePx = 5.5f
                )
            }
            drawJointRing(wr, coral, 7.5f)
            drawJointRing(targetAtBarY, green, 6.5f)
        }

        "DL-2", "DL-3" -> {
            // Keep hands anchored on the barbell; stack target shoulder over the bar and sit hips into a clean wedge!
            val toeDir = Geometry.toeDirectionSign(frame, nearSide, thresholds).toFloat()
            val armLenPx = hypot((sh.x - wr.x).toDouble(), (sh.y - wr.y).toDouble()).toFloat().coerceAtLeast(36f)
            val torsoLenPx = hypot((sh.x - hip.x).toDouble(), (sh.y - hip.y).toDouble()).toFloat().coerceAtLeast(42f)

            // Vertical reference line straight up from the barbell so shoulder-ahead-of-bar offset is unmistakable
            drawOutlinedSegment(
                start = wr,
                end = Offset(wr.x, (min(sh.y, wr.y - armLenPx) - h * 0.08f).coerceAtLeast(8f)),
                color = Color(0xBBE2E8F0),
                strokePx = 3f,
                dashed = true
            )

            // Current forward-tipped setup: coral torso + coral arm to bar
            drawOutlinedSegment(start = hip, end = sh, color = coral, strokePx = 6f)
            drawOutlinedSegment(start = sh, end = wr, color = coral, strokePx = 4.8f)

            // Target setup with hands STILL on the barbell: shoulder stacked just over bar, hip sitting back & down
            val targetShOffsetX = toeDir * (w * 0.02f)
            val targetShDy = kotlin.math.sqrt((armLenPx * armLenPx - targetShOffsetX * targetShOffsetX).coerceAtLeast(16f))
            val targetSh = Offset(
                x = (wr.x + targetShOffsetX).coerceIn(14f, w - 14f),
                y = (wr.y - targetShDy).coerceIn(14f, h - 24f)
            )
            val targetHipY = if (faultId == "DL-2") {
                (hip.y + torsoLenPx * 0.24f).coerceIn(targetSh.y + torsoLenPx * 0.25f, h - 18f)
            } else {
                (hip.y - torsoLenPx * 0.16f).coerceIn(targetSh.y + torsoLenPx * 0.15f, h - 18f)
            }
            val hipDy = targetHipY - targetSh.y
            val hipDxMag = kotlin.math.sqrt((torsoLenPx * torsoLenPx - hipDy * hipDy).coerceAtLeast(16f))
            val targetHip = Offset(
                x = (targetSh.x - toeDir * hipDxMag).coerceIn(14f, w - 14f),
                y = targetHipY
            )

            drawOutlinedSegment(start = targetHip, end = targetSh, color = green, strokePx = 5.2f, dashed = true)
            drawOutlinedSegment(start = targetSh, end = wr, color = green, strokePx = 4.6f, dashed = true)

            if (hypot((targetSh.x - sh.x).toDouble(), (targetSh.y - sh.y).toDouble()) > 9.0) {
                drawArrowWithHead(start = sh, end = targetSh, color = green, strokePx = 4.8f)
            }
            if (hypot((targetHip.x - hip.x).toDouble(), (targetHip.y - hip.y).toDouble()) > 9.0) {
                drawArrowWithHead(start = hip, end = targetHip, color = green, strokePx = 5f)
            }

            drawJointRing(hip, coral, 6.5f)
            drawJointRing(sh, coral, 6.5f)
            drawJointRing(targetHip, green, 6f)
            drawJointRing(targetSh, green, 6f)
            drawJointRing(wr, barGold, 6.5f)
        }

        "DL-4", "DL-5", "OP-4", "OP-6", "BP-2", "BP-6" -> {
            // Static setup fault: current posture in coral + lifter's bone-length-preserving target ghost in dashed green!
            drawOutlinedSegment(start = hip, end = sh, color = coral, strokePx = 6f)
            if (faultId == "BP-2" || faultId == "BP-6" || faultId == "OP-4" || faultId == "OP-6") {
                drawOutlinedSegment(start = sh, end = el, color = coral, strokePx = 5.5f)
                drawOutlinedSegment(start = el, end = wr, color = coral, strokePx = 5.5f)
            }
            if (setupGhostSpec != null) {
                for (seg in setupGhostSpec.segments) {
                    if (seg.isAdjustedSegment) {
                        drawOutlinedSegment(
                            start = normPt(seg.start),
                            end = normPt(seg.end),
                            color = green,
                            strokePx = 5f,
                            dashed = true
                        )
                    }
                }
                val torsoSeg = setupGhostSpec.segments.firstOrNull { it.name == "torso" }
                if (torsoSeg != null) {
                    val targetHip = normPt(torsoSeg.start)
                    val targetSh = normPt(torsoSeg.end)
                    if (hypot((targetHip.x - hip.x).toDouble(), (targetHip.y - hip.y).toDouble()) > 10.0) {
                        drawArrowWithHead(start = hip, end = targetHip, color = green, strokePx = 5f)
                    } else if (hypot((targetSh.x - sh.x).toDouble(), (targetSh.y - sh.y).toDouble()) > 10.0) {
                        drawArrowWithHead(start = sh, end = targetSh, color = green, strokePx = 5f)
                    }
                }
            } else {
                // Fallback target guide if a landmark was occluded for inverse kinematics
                val dyDir = if (faultId == "DL-5") -h * 0.11f else h * 0.11f
                val targetHip = Offset(hip.x, (hip.y + dyDir).coerceIn(12f, h - 12f))
                drawOutlinedSegment(start = targetHip, end = sh, color = green, strokePx = 5f, dashed = true)
                drawArrowWithHead(start = hip, end = targetHip, color = green, strokePx = 5f)
            }
            drawJointRing(hip, coral, 6.5f)
            drawJointRing(sh, coral, 6f)
            drawJointRing(wr, barGold, 6f)
        }

        "DL-6" -> {
            // Bent arm vs straight taut cable arm
            drawOutlinedSegment(start = sh, end = wr, color = green, strokePx = 5f, dashed = true)
            drawOutlinedSegment(start = sh, end = el, color = coral, strokePx = 6f)
            drawOutlinedSegment(start = el, end = wr, color = coral, strokePx = 6f)
            val midArm = Offset((sh.x + wr.x) * 0.5f, (sh.y + wr.y) * 0.5f)
            if (hypot((midArm.x - el.x).toDouble(), (midArm.y - el.y).toDouble()) > 8.0) {
                drawArrowWithHead(start = el, end = midArm, color = green, strokePx = 4.5f)
            }
            drawJointRing(el, coral, 7f)
            drawJointRing(sh, Color.White, 5.5f)
            drawJointRing(wr, barGold, 6f)
        }

        "DL-7", "SQ-2" -> {
            // Step 2 of hip-shoot sequence: current collapsed torso (coral) vs parallel liftoff torso angle (dashed green)
            if (referenceStartFrame != null && referenceStartFrame.numPosesDetected > 0) {
                val refHip = pt(referenceStartFrame, SideLandmarkIndices.hip(nearSide))
                val refSh = pt(referenceStartFrame, SideLandmarkIndices.shoulder(nearSide))
                val idealSh = Offset(
                    x = (hip.x + (refSh.x - refHip.x)).coerceIn(8f, w - 8f),
                    y = (hip.y + (refSh.y - refHip.y)).coerceIn(8f, h - 8f)
                )
                drawOutlinedSegment(start = hip, end = idealSh, color = green, strokePx = 5f, dashed = true)
                if (refHip.y - hip.y > 8f) {
                    drawArrowWithHead(
                        start = Offset(hip.x, refHip.y),
                        end = hip,
                        color = coral,
                        strokePx = 4.5f
                    )
                }
                if (hypot((idealSh.x - sh.x).toDouble(), (idealSh.y - sh.y).toDouble()) > 10.0) {
                    drawArrowWithHead(start = sh, end = idealSh, color = green, strokePx = 4.5f)
                }
            }
            drawOutlinedSegment(start = hip, end = sh, color = coral, strokePx = 6.5f)
            drawJointRing(hip, coral, 6.5f)
            drawJointRing(sh, Color.White, 5.5f)
            drawJointRing(wr, barGold, 6f)
        }

        "DL-8", "SQ-3", "SQ-7", "OP-2", "BP-3" -> {
            // Bar forward drift vs vertical mid-foot (or shoulder stack for BP-3) plumb line
            val refX = if (faultId == "BP-3") sh.x else midfootX
            val topY = (min(sh.y, wr.y) - h * 0.10f).coerceAtLeast(10f)
            val botY = (maxOf(an.y, wr.y) + h * 0.05f).coerceAtMost(h - 8f)
            drawOutlinedSegment(
                start = Offset(refX, botY),
                end = Offset(refX, topY),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            val targetBar = Offset(refX, wr.y)
            drawOutlinedSegment(start = wr, end = targetBar, color = coral, strokePx = 4.5f)
            if (abs(wr.x - refX) > 8f) {
                drawArrowWithHead(start = wr, end = targetBar, color = green, strokePx = 5.5f)
            }
            drawJointRing(wr, coral, 7.5f)
            drawJointRing(targetBar, green, 6f)
        }

        "DL-9", "DL-10", "SQ-6", "OP-1", "OP-3", "BP-7" -> {
            if (faultId == "BP-7") {
                drawOutlinedSegment(start = sh, end = Offset(sh.x, wr.y), color = green, strokePx = 5f, dashed = true)
                drawOutlinedSegment(start = sh, end = el, color = coral, strokePx = 6f)
                drawOutlinedSegment(start = el, end = wr, color = coral, strokePx = 6f)
                drawJointRing(el, coral, 6.5f)
            } else if (faultId == "OP-3") {
                val elbowDeg = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 180.0
                val targetTop = Offset(sh.x, wr.y)
                drawOutlinedSegment(start = sh, end = targetTop, color = green, strokePx = 5f, dashed = true)
                if (elbowDeg < thresholds.op3MinLockoutElbowAngleDeg && abs(wr.x - sh.x) <= 10f) {
                    drawOutlinedSegment(start = sh, end = el, color = coral, strokePx = 6f)
                    drawOutlinedSegment(start = el, end = wr, color = coral, strokePx = 6f)
                    drawJointRing(el, coral, 6.8f)
                } else {
                    drawOutlinedSegment(start = sh, end = wr, color = coral, strokePx = 6f)
                    if (abs(wr.x - sh.x) > 8f) {
                        drawArrowWithHead(start = wr, end = targetTop, color = green, strokePx = 5f)
                    }
                }
                drawJointRing(wr, coral, 7f)
            } else {
                // Standing lockout: vertical 90° plumb line from hip vs actual leaned torso
                val torsoLenPx = hypot((sh.x - hip.x).toDouble(), (sh.y - hip.y).toDouble()).toFloat().coerceAtLeast(36f)
                val targetTallSh = Offset(hip.x, (hip.y - torsoLenPx).coerceAtLeast(10f))
                drawOutlinedSegment(start = hip, end = targetTallSh, color = green, strokePx = 5f, dashed = true)
                drawOutlinedSegment(start = hip, end = sh, color = coral, strokePx = 6.5f)
                if (hypot((targetTallSh.x - sh.x).toDouble(), (targetTallSh.y - sh.y).toDouble()) > 9.0) {
                    drawArrowWithHead(start = sh, end = targetTallSh, color = green, strokePx = 5f)
                }
                drawJointRing(hip, green, 6f)
                drawJointRing(sh, coral, 6.5f)
            }
        }

        "DL-11" -> {
            // Early knee bend on descent: forward shin blocking vertical bar path vs hip-hinge back arrow
            val barPathBottom = Offset(wr.x, an.y)
            drawOutlinedSegment(start = wr, end = barPathBottom, color = Color(0xAACBD5E1), strokePx = 3.2f, dashed = true)
            drawOutlinedSegment(start = an, end = kn, color = coral, strokePx = 6.5f)
            drawOutlinedSegment(start = kn, end = hip, color = coral, strokePx = 6f)
            // Target vertical shin + hip pushed back away from bar
            val toeDir = Geometry.toeDirectionSign(frame, nearSide, thresholds).toFloat()
            val shinLen = hypot((kn.x - an.x).toDouble(), (kn.y - an.y).toDouble()).toFloat().coerceAtLeast(30f)
            val targetKnee = Offset(an.x, (an.y - shinLen).coerceAtLeast(12f))
            val hipBackTarget = Offset(
                x = (hip.x - toeDir * w * 0.13f).coerceIn(12f, w - 12f),
                y = hip.y
            )
            drawOutlinedSegment(start = an, end = targetKnee, color = green, strokePx = 4.8f, dashed = true)
            drawOutlinedSegment(start = targetKnee, end = hipBackTarget, color = green, strokePx = 4.8f, dashed = true)
            drawArrowWithHead(start = hip, end = hipBackTarget, color = green, strokePx = 5.5f)
            drawJointRing(kn, coral, 7f)
            drawJointRing(hip, coral, 6.5f)
            drawJointRing(wr, barGold, 6f)
        }

        "SQ-1" -> {
            // Squat depth: horizontal parallel target line at knee level + downward arrow from hip
            val leftX = (min(hip.x, kn.x) - w * 0.14f).coerceAtLeast(8f)
            val rightX = (maxOf(hip.x, kn.x) + w * 0.14f).coerceAtMost(w - 8f)
            drawOutlinedSegment(
                start = Offset(leftX, kn.y),
                end = Offset(rightX, kn.y),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            drawOutlinedSegment(start = hip, end = kn, color = coral, strokePx = 6.5f)
            val targetHipDepth = Offset(hip.x, (kn.y + 4f).coerceAtMost(h - 10f))
            if (targetHipDepth.y - hip.y > 6f) {
                drawArrowWithHead(start = hip, end = targetHipDepth, color = green, strokePx = 5.5f)
            }
            drawJointRing(hip, coral, 7f)
            drawJointRing(kn, green, 6f)
        }

        "SQ-4" -> {
            // Heel lift: flat floor line through toe + downward arrow on lifted heel
            val floorY = maxOf(toe.y, an.y)
            drawOutlinedSegment(
                start = Offset((min(heel.x, toe.x) - 24f).coerceAtLeast(6f), floorY),
                end = Offset((maxOf(heel.x, toe.x) + 24f).coerceAtMost(w - 6f), floorY),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            drawArrowWithHead(
                start = heel,
                end = Offset(heel.x, floorY),
                color = green,
                strokePx = 5f
            )
            drawJointRing(heel, coral, 7f)
        }

        "SQ-8" -> {
            // Knees caving inward: bilateral ankle/toe tracking lines (dashed green) vs inward knee path (coral) + outward arrows
            val lHip = pt(frame, LandmarkIndex.LEFT_HIP)
            val rHip = pt(frame, LandmarkIndex.RIGHT_HIP)
            val lKn = pt(frame, LandmarkIndex.LEFT_KNEE)
            val rKn = pt(frame, LandmarkIndex.RIGHT_KNEE)
            val lAn = pt(frame, LandmarkIndex.LEFT_ANKLE)
            val rAn = pt(frame, LandmarkIndex.RIGHT_ANKLE)
            val stanceSpanPx = abs(lAn.x - rAn.x)
            if (stanceSpanPx > w * 0.10f) {
                val leftTargetKnee = Offset(lAn.x, lKn.y)
                val rightTargetKnee = Offset(rAn.x, rKn.y)
                drawOutlinedSegment(start = lHip, end = leftTargetKnee, color = green, strokePx = 4.5f, dashed = true)
                drawOutlinedSegment(start = leftTargetKnee, end = lAn, color = green, strokePx = 4.5f, dashed = true)
                drawOutlinedSegment(start = rHip, end = rightTargetKnee, color = green, strokePx = 4.5f, dashed = true)
                drawOutlinedSegment(start = rightTargetKnee, end = rAn, color = green, strokePx = 4.5f, dashed = true)

                drawOutlinedSegment(start = lHip, end = lKn, color = coral, strokePx = 6f)
                drawOutlinedSegment(start = lKn, end = lAn, color = coral, strokePx = 6f)
                drawOutlinedSegment(start = rHip, end = rKn, color = coral, strokePx = 6f)
                drawOutlinedSegment(start = rKn, end = rAn, color = coral, strokePx = 6f)

                if (abs(leftTargetKnee.x - lKn.x) > 7f) {
                    drawArrowWithHead(start = lKn, end = leftTargetKnee, color = green, strokePx = 5f)
                }
                if (abs(rightTargetKnee.x - rKn.x) > 7f) {
                    drawArrowWithHead(start = rKn, end = rightTargetKnee, color = green, strokePx = 5f)
                }
                drawJointRing(lKn, coral, 6.8f)
                drawJointRing(rKn, coral, 6.8f)
            } else {
                drawOutlinedSegment(start = hip, end = kn, color = coral, strokePx = 6f)
                drawOutlinedSegment(start = kn, end = an, color = coral, strokePx = 6f)
                val targetKnee = Offset(an.x, kn.y)
                drawOutlinedSegment(start = an, end = targetKnee, color = green, strokePx = 4.8f, dashed = true)
                drawJointRing(kn, coral, 7f)
            }
        }

        "SQ-11" -> {
            // Lateral hip shift left/right: vertical stance-center plumb line (dashed green) vs shifted pelvis center (coral)
            val lHip = pt(frame, LandmarkIndex.LEFT_HIP)
            val rHip = pt(frame, LandmarkIndex.RIGHT_HIP)
            val lAn = pt(frame, LandmarkIndex.LEFT_ANKLE)
            val rAn = pt(frame, LandmarkIndex.RIGHT_ANKLE)
            val lSh = pt(frame, LandmarkIndex.LEFT_SHOULDER)
            val rSh = pt(frame, LandmarkIndex.RIGHT_SHOULDER)
            val stanceCenterX = (lAn.x + rAn.x) * 0.5f
            val pelvisCenter = Offset((lHip.x + rHip.x) * 0.5f, (lHip.y + rHip.y) * 0.5f)
            val topY = (min(lSh.y, rSh.y) - h * 0.08f).coerceAtLeast(8f)
            val botY = (maxOf(lAn.y, rAn.y) + h * 0.04f).coerceAtMost(h - 8f)
            drawOutlinedSegment(
                start = Offset(stanceCenterX, botY),
                end = Offset(stanceCenterX, topY),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            drawOutlinedSegment(start = lHip, end = rHip, color = coral, strokePx = 6f)
            val (shiftStart, shiftEnd) = hipShiftArrowEndpoints(pelvisCenter, stanceCenterX)
            if (abs(pelvisCenter.x - stanceCenterX) > 7f) {
                // Red = what you did: the arrow runs from the centre line to where the hips went, so it points
                // the same way the words say the hips shifted (it used to point back toward the centre).
                drawArrowWithHead(start = shiftStart, end = shiftEnd, color = coral, strokePx = 5.5f)
            }
            drawJointRing(shiftEnd, coral, 7.2f)
            drawJointRing(shiftStart, green, 6f)
        }

        "SQ-12" -> {
            // Upper-back / SSB thoracic fold: collapsed upper torso (coral) vs proud upright chest angle (dashed green)
            val toeDir = Geometry.toeDirectionSign(frame, nearSide, thresholds).toFloat()
            val torsoLenPx = hypot((sh.x - hip.x).toDouble(), (sh.y - hip.y).toDouble()).toFloat().coerceAtLeast(38f)
            val proudSh = Offset(
                x = (sh.x - toeDir * torsoLenPx * 0.22f).coerceIn(10f, w - 10f),
                y = (sh.y - torsoLenPx * 0.16f).coerceIn(10f, h - 14f)
            )
            drawOutlinedSegment(start = hip, end = proudSh, color = green, strokePx = 5f, dashed = true)
            drawOutlinedSegment(start = hip, end = sh, color = coral, strokePx = 6.5f)
            if (hypot((proudSh.x - sh.x).toDouble(), (proudSh.y - sh.y).toDouble()) > 8.0) {
                drawArrowWithHead(start = sh, end = proudSh, color = green, strokePx = 5f)
            }
            drawJointRing(sh, coral, 6.8f)
            drawJointRing(hip, Color.White, 5.5f)
        }

        "OP-5" -> {
            // Unintended knee dip on Strict Press: dipped knee/shin (coral) vs locked rigid leg line (dashed green)
            val shankLenPx = hypot((kn.x - an.x).toDouble(), (kn.y - an.y).toDouble()).toFloat().coerceAtLeast(28f)
            val thighLenPx = hypot((hip.x - kn.x).toDouble(), (hip.y - kn.y).toDouble()).toFloat().coerceAtLeast(28f)
            val targetKnee = Offset(an.x, (an.y - shankLenPx).coerceAtLeast(14f))
            val targetHip = Offset(an.x, (targetKnee.y - thighLenPx).coerceAtLeast(10f))
            drawOutlinedSegment(start = an, end = targetKnee, color = green, strokePx = 4.8f, dashed = true)
            drawOutlinedSegment(start = targetKnee, end = targetHip, color = green, strokePx = 4.8f, dashed = true)
            drawOutlinedSegment(start = an, end = kn, color = coral, strokePx = 6.2f)
            drawOutlinedSegment(start = kn, end = hip, color = coral, strokePx = 6.2f)
            if (hypot((targetKnee.x - kn.x).toDouble(), (targetKnee.y - kn.y).toDouble()) > 6.5) {
                drawArrowWithHead(start = kn, end = targetKnee, color = green, strokePx = 5f)
            }
            drawJointRing(kn, coral, 7f)
            drawJointRing(targetKnee, green, 5.8f)
        }

        "OP-8", "BP-8" -> {
            // Uneven press / tilted lockout: bilateral wrist bar line (coral) vs horizontal level bar line (dashed green)
            val lWr = pt(frame, LandmarkIndex.LEFT_WRIST)
            val rWr = pt(frame, LandmarkIndex.RIGHT_WRIST)
            val lEl = pt(frame, LandmarkIndex.LEFT_ELBOW)
            val rEl = pt(frame, LandmarkIndex.RIGHT_ELBOW)
            val lSh = pt(frame, LandmarkIndex.LEFT_SHOULDER)
            val rSh = pt(frame, LandmarkIndex.RIGHT_SHOULDER)
            val handSpanPx = abs(lWr.x - rWr.x)
            if (handSpanPx > w * 0.08f) {
                val levelY = min(lWr.y, rWr.y)
                drawOutlinedSegment(
                    start = Offset(rWr.x, levelY),
                    end = Offset(lWr.x, levelY),
                    color = green,
                    strokePx = 4.8f,
                    dashed = true
                )
                drawOutlinedSegment(start = lSh, end = lEl, color = coral, strokePx = 5f)
                drawOutlinedSegment(start = lEl, end = lWr, color = coral, strokePx = 5f)
                drawOutlinedSegment(start = rSh, end = rEl, color = coral, strokePx = 5f)
                drawOutlinedSegment(start = rEl, end = rWr, color = coral, strokePx = 5f)
                drawOutlinedSegment(start = rWr, end = lWr, color = coral, strokePx = 6.2f)
                val laggingWr = if (lWr.y > rWr.y) lWr else rWr
                val targetWr = Offset(laggingWr.x, levelY)
                if (abs(laggingWr.y - levelY) > 6f) {
                    drawArrowWithHead(start = laggingWr, end = targetWr, color = green, strokePx = 5.5f)
                }
                drawJointRing(lWr, coral, 6.8f)
                drawJointRing(rWr, coral, 6.8f)
                drawJointRing(targetWr, green, 6f)
            } else {
                val targetTop = Offset(sh.x, wr.y)
                drawOutlinedSegment(start = sh, end = targetTop, color = green, strokePx = 5f, dashed = true)
                drawOutlinedSegment(start = sh, end = el, color = coral, strokePx = 5.8f)
                drawOutlinedSegment(start = el, end = wr, color = coral, strokePx = 5.8f)
                drawJointRing(wr, coral, 7f)
            }
        }

        "BP-1" -> {
            // Touch point too high toward neck: shoulder line + lower-sternum green target zone + caudal arrow
            val caudalSign = if (hip.x >= sh.x) 1f else -1f
            val torsoSpanPx = abs(hip.x - sh.x).coerceAtLeast(36f)
            val targetTouchX = (sh.x + caudalSign * torsoSpanPx * 0.26f).coerceIn(14f, w - 14f)
            val targetPoint = Offset(targetTouchX, wr.y)
            drawOutlinedSegment(
                start = Offset(sh.x, (min(sh.y, wr.y) - h * 0.10f).coerceAtLeast(8f)),
                end = Offset(sh.x, (maxOf(sh.y, hip.y) + h * 0.06f).coerceAtMost(h - 8f)),
                color = Color(0xAACBD5E1),
                strokePx = 3.2f,
                dashed = true
            )
            drawOutlinedSegment(
                start = Offset(targetTouchX, (wr.y - h * 0.08f).coerceAtLeast(10f)),
                end = Offset(targetTouchX, (sh.y + h * 0.04f).coerceAtMost(h - 10f)),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            drawOutlinedSegment(start = sh, end = el, color = coral, strokePx = 5.6f)
            drawOutlinedSegment(start = el, end = wr, color = coral, strokePx = 5.6f)
            if (abs(targetPoint.x - wr.x) > 7f) {
                drawArrowWithHead(start = wr, end = targetPoint, color = green, strokePx = 5.5f)
            }
            drawJointRing(wr, coral, 7.2f)
            drawJointRing(targetPoint, green, 6.2f)
        }

        "BP-4" -> {
            // Hips lifted off bench pad: horizontal bench pad line (dashed green) vs bridged hip (coral) + downward arrow
            val padY = (maxOf(sh.y, hip.y) + h * 0.04f).coerceAtMost(h - 12f)
            val leftPadX = (min(sh.x, kn.x) - w * 0.08f).coerceAtLeast(8f)
            val rightPadX = (maxOf(sh.x, kn.x) + w * 0.08f).coerceAtMost(w - 8f)
            drawOutlinedSegment(
                start = Offset(leftPadX, padY),
                end = Offset(rightPadX, padY),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            drawOutlinedSegment(start = sh, end = hip, color = coral, strokePx = 6.2f)
            drawOutlinedSegment(start = hip, end = kn, color = coral, strokePx = 5.8f)
            val plantedHip = Offset(hip.x, padY)
            if (plantedHip.y - hip.y > 6f) {
                drawArrowWithHead(start = hip, end = plantedHip, color = green, strokePx = 5.5f)
            }
            drawJointRing(hip, coral, 7.2f)
            drawJointRing(plantedHip, green, 6f)
        }

        "BP-5" -> {
            // Chest bounce: controlled pause shelf on sternum (dashed green) vs rebound arrow (coral)
            val shelfLeft = (wr.x - w * 0.12f).coerceAtLeast(10f)
            val shelfRight = (wr.x + w * 0.12f).coerceAtMost(w - 10f)
            drawOutlinedSegment(
                start = Offset(shelfLeft, wr.y),
                end = Offset(shelfRight, wr.y),
                color = green,
                strokePx = 4.8f,
                dashed = true
            )
            drawArrowWithHead(
                start = wr,
                end = Offset(wr.x, (wr.y - h * 0.14f).coerceAtLeast(10f)),
                color = coral,
                strokePx = 5f
            )
            drawJointRing(wr, green, 7.2f)
        }

        else -> {
            // No rule geometry for this issue (e.g. visual-only checks): highlight the region only — no invented target
            drawOutlinedSegment(start = hip, end = sh, color = coral, strokePx = 6f)
            drawJointRing(hip, coral, 6.5f)
            drawJointRing(sh, Color.White, 5.5f)
        }
    }
}
