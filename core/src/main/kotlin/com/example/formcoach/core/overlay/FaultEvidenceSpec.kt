package com.example.formcoach.core.overlay

import kotlinx.serialization.Serializable

/**
 * PRD Section 10 (OVL-7):
 * Pure-Kotlin geometric primitives for stick-figure Fault Evidence Overlays
 * ("show me where it's wrong"). All spatial coordinates are normalized to [0, 1]
 * in the video frame's coordinate space so Compose Canvas can render them at any display size.
 */
@Serializable
enum class EvidenceRole {
    MEASURED_RED,
    TARGET_GREEN,
    REFERENCE_NEUTRAL,
    PHASE_ECCENTRIC,
    PHASE_CONCENTRIC,
    VISUAL_HIGHLIGHT
}

@Serializable
data class NormPoint(
    val x: Double,
    val y: Double
)

@Serializable
data class EvidenceLine(
    val start: NormPoint,
    val end: NormPoint,
    val role: EvidenceRole,
    val dashed: Boolean = false,
    val strokeWidthDp: Float = 3f
)

@Serializable
data class EvidenceArrow(
    val start: NormPoint,
    val end: NormPoint,
    val role: EvidenceRole,
    val faint: Boolean = false
)

@Serializable
data class EvidenceBand(
    val topLeft: NormPoint,
    val bottomRight: NormPoint,
    val role: EvidenceRole = EvidenceRole.TARGET_GREEN,
    val label: String? = null
)

/**
 * Circular/angular wedge or arc centered at [vertex].
 * Angles are in canvas degrees (0° = +x right, 90° = +y down, -90° = -y up).
 */
@Serializable
data class EvidenceWedge(
    val vertex: NormPoint,
    val startAngleCanvasDeg: Double,
    val sweepAngleCanvasDeg: Double,
    val radiusNorm: Double,
    val role: EvidenceRole,
    val filled: Boolean = true
)

@Serializable
data class EvidenceArc(
    val vertex: NormPoint,
    val startAngleCanvasDeg: Double,
    val sweepAngleCanvasDeg: Double,
    val radiusNorm: Double,
    val valueDegrees: Double,
    val role: EvidenceRole,
    val labelText: String
)

@Serializable
data class EvidenceMarker(
    val position: NormPoint,
    val role: EvidenceRole,
    val radiusDp: Float = 5f,
    val tag: String? = null
)

@Serializable
data class EvidencePolyline(
    val points: List<NormPoint>,
    val role: EvidenceRole,
    val strokeWidthDp: Float = 2.5f
)

@Serializable
data class EvidenceLabel(
    val anchor: NormPoint,
    val text: String,
    val role: EvidenceRole
)

@Serializable
data class EvidenceTimerBar(
    val actualDurationSec: Double,
    val targetDurationSec: Double,
    val role: EvidenceRole,
    val labelText: String
)

@Serializable
data class InsetGraphPoint(
    val xNorm: Double,
    val yNorm: Double
)

@Serializable
data class EvidenceInsetGraph(
    val title: String,
    val primarySeries: List<InsetGraphPoint>,
    val secondarySeries: List<InsetGraphPoint> = emptyList(),
    val faultMarkerIndex: Int? = null,
    val annotationText: String
)

@Serializable
data class VisualRegionHighlight(
    val regionName: String,
    val topLeft: NormPoint,
    val bottomRight: NormPoint,
    val referencePhaseFraction: Double,
    val confidence: Double,
    val whatISee: String
)

@Serializable
data class FaultEvidenceOverlaySpec(
    val faultId: String,
    val title: String,
    val isVisualOnly: Boolean,
    val lines: List<EvidenceLine> = emptyList(),
    val arrows: List<EvidenceArrow> = emptyList(),
    val bands: List<EvidenceBand> = emptyList(),
    val wedges: List<EvidenceWedge> = emptyList(),
    val arcs: List<EvidenceArc> = emptyList(),
    val markers: List<EvidenceMarker> = emptyList(),
    val polylines: List<EvidencePolyline> = emptyList(),
    val labels: List<EvidenceLabel> = emptyList(),
    val timerBar: EvidenceTimerBar? = null,
    val insetGraph: EvidenceInsetGraph? = null,
    val visualHighlight: VisualRegionHighlight? = null
)
