package com.example.formcoach.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.example.formcoach.core.overlay.AnnotationRole
import com.example.formcoach.core.overlay.NormPoint
import com.example.formcoach.core.overlay.RepAnnotation
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Red = what you did, green dashed = where you started, light = neutral reference (vertical / knee level). */
fun annotationColor(role: AnnotationRole): Color = when (role) {
    AnnotationRole.CURRENT -> Color(0xFFFF5252)
    AnnotationRole.START -> Color(0xFF00E676)
    AnnotationRole.REFERENCE -> Color(0xFFE2E8F0)
}

/**
 * Draws a frame-synced [RepAnnotation] over the video (OVL-5: drawn in Compose over the video). The overlay box has
 * the video's aspect ratio, so normalized landmark coordinates map directly to the canvas.
 */
@Composable
fun RepAnnotationOverlay(annotation: RepAnnotation, modifier: Modifier = Modifier) {
    if (!annotation.hasDrawing) return
    val measurer = rememberTextMeasurer()
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = "${annotation.title}. ${annotation.metricsText.orEmpty()}" }
            .testTag("rep_annotation_canvas")
    ) {
        val w = size.width
        val h = size.height
        fun map(p: NormPoint) = Offset((p.x * w).toFloat(), (p.y * h).toFloat())
        for (seg in annotation.segments) {
            val color = annotationColor(seg.role)
            val a = map(seg.from)
            val b = map(seg.to)
            val stroke = if (seg.role == AnnotationRole.CURRENT) 7f else 5f
            // Dark outline first so lines stay readable on any background
            drawLine(Color(0x99000000), a, b, strokeWidth = stroke + 4f, cap = StrokeCap.Round,
                pathEffect = if (seg.dashed) PathEffect.dashPathEffect(floatArrayOf(18f, 12f)) else null)
            drawLine(color, a, b, strokeWidth = stroke, cap = StrokeCap.Round,
                pathEffect = if (seg.dashed) PathEffect.dashPathEffect(floatArrayOf(18f, 12f)) else null)
            if (seg.arrowHead) drawArrowHead(a, b, color)
        }
        for (txt in annotation.texts) {
            val layout = measurer.measure(
                AnnotatedString(txt.text),
                style = TextStyle(color = annotationColor(txt.role), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            )
            val origin = map(txt.at)
            val left = origin.x.coerceIn(0f, (w - layout.size.width).coerceAtLeast(0f))
            val top = (origin.y - layout.size.height / 2f).coerceIn(0f, (h - layout.size.height).coerceAtLeast(0f))
            drawRoundRectBackground(Offset(left - 6f, top - 3f), Size(layout.size.width + 12f, layout.size.height + 6f))
            drawText(textLayoutResult = layout, topLeft = Offset(left, top))
        }
    }
}

private fun DrawScope.drawArrowHead(from: Offset, to: Offset, color: Color) {
    val angle = atan2((to.y - from.y).toDouble(), (to.x - from.x).toDouble())
    val len = 22f
    val spread = Math.toRadians(28.0)
    for (sign in listOf(-1.0, 1.0)) {
        val a = angle + Math.PI + sign * spread
        val tip = Offset((to.x + len * cos(a)).toFloat(), (to.y + len * sin(a)).toFloat())
        drawLine(color, to, tip, strokeWidth = 6f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawRoundRectBackground(topLeft: Offset, size: Size) {
    drawRoundRect(
        color = Color(0xB3000000),
        topLeft = topLeft,
        size = size,
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f)
    )
}
