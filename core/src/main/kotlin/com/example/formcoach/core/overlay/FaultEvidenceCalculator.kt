package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatHipShiftNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.Point2D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.SegmentedRep
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * PRD Section 10 (OVL-7):
 * Computes stick-figure Fault Evidence Overlays ("show me where it's wrong") in pure Kotlin
 * from the lifter's own [PoseFrame] and optional [SegmentedRep] context.
 */
object FaultEvidenceCalculator {

    val MEASURED_CATALOG_IDS: Set<String> = setOf(
        "DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "DL-6", "DL-7", "DL-8", "DL-9", "DL-10", "DL-11", "DL-13",
        "SQ-1", "SQ-2", "SQ-3", "SQ-4", "SQ-5", "SQ-6", "SQ-7", "SQ-10",
        "BP-1", "BP-2", "BP-3", "BP-4", "BP-5", "BP-6", "BP-7", "BP-10",
        "OP-1", "OP-2", "OP-3", "OP-4", "OP-5", "OP-6", "OP-7"
    )

    private val visualOnlyIds = setOf("DL-12", "SQ-8", "SQ-9", "SQ-11", "SQ-12", "BP-8", "BP-9", "OP-8", "other")

    /** Side-to-side checks the app only measures from straight in front of or behind the lifter. */
    private val FRONT_OR_BACK_ONLY_DRAWINGS = setOf("SQ-8", "SQ-11")

    const val FRONT_OR_BACK_ONLY_REASON: String =
        "No drawing for this one: a sideways shift can only be measured from straight in front of or behind you, " +
            "and this set was filmed from an angle. The AI spotted it in the video itself."

    /**
     * Owner decision 2026-11-16: hip-shift (SQ-11) and knee-cave (SQ-8) pictures are not drawn from an angled or
     * side camera. From there the offset between hips and feet is mostly perspective, so a centre line and a
     * "shifted" marker would look like a measurement that was never taken. Returns the plain-English reason to
     * show instead, or null when the drawing is valid for this camera angle.
     *
     * DPT-4 (2026-12-17): the same holds for the squat depth picture while the phone does not measure depth.
     */
    fun drawingHiddenReason(
        faultId: String,
        cameraViewAngle: CameraViewAngle,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): String? {
        val id = faultId.trim().uppercase()
        return when {
            // DPT-4 / M_CUE2: while the phone does not measure squat depth, heels, or top lockout, those issues are
            // shown with the frame and plain-English reason rather than pose-derived lines/arrows.
            id == SquatDepthNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatDepth -> RepAnnotationBuilder.DEPTH_NOT_MEASURED_REASON
            id == SquatHeelsNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatHeels -> RepAnnotationBuilder.HEELS_NOT_MEASURED_REASON
            id == SquatLockoutNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatLockout -> RepAnnotationBuilder.LOCKOUT_NOT_MEASURED_REASON
            id in FRONT_OR_BACK_ONLY_DRAWINGS && cameraViewAngle != CameraViewAngle.FRONT_REAR -> FRONT_OR_BACK_ONLY_REASON
            id == SquatHipShiftNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatHipShift -> RepAnnotationBuilder.HIP_SHIFT_NOT_MEASURED_REASON
            else -> null
        }
    }

    /**
     * DPT-4 / M_CUE2: a stored drawing as it may be shown now. While the phone does not measure squat depth, heels,
     * or top lockout, any pose-derived drawing stored by an older build is reduced to its title.
     */
    fun presentable(spec: FaultEvidenceOverlaySpec, thresholds: ThresholdConfig): FaultEvidenceOverlaySpec {
        val id = spec.faultId.trim()
        val suppressed = !spec.isVisualOnly && (
            (id == SquatDepthNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatDepth) ||
                (id == SquatHeelsNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatHeels) ||
                (id == SquatLockoutNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatLockout) ||
                (id == SquatHipShiftNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatHipShift)
            )
        return if (suppressed) {
            FaultEvidenceOverlaySpec(faultId = spec.faultId, title = spec.title, isVisualOnly = false)
        } else {
            spec
        }
    }

    fun isVisualOnlyFault(
        faultId: String,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
    ): Boolean {
        val norm = faultId.trim()
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR &&
            (norm == "SQ-8" || norm == "SQ-11" || norm == "OP-8" || norm == "BP-8")
        ) {
            return false
        }
        return norm in visualOnlyIds || norm !in MEASURED_CATALOG_IDS
    }

    fun compute(
        faultId: String,
        currentFrame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        rep: SegmentedRep? = null,
        baselineBackAngleDeg: Double? = null,
        issueTitle: String = faultId,
        whatISee: String = "",
        confidence: Double = 0.85,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
    ): FaultEvidenceOverlaySpec {
        val safeScale = if (scalePxPerCm > 0.1) scalePxPerCm else 3.5
        val normalizedId = faultId.trim()

        if (cameraViewAngle == CameraViewAngle.FRONT_REAR && normalizedId == "SQ-8") {
            return buildFrontKneeValgusSpec(normalizedId, issueTitle, currentFrame)
        }
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR && normalizedId == "SQ-11") {
            return buildFrontHipShiftSpec(normalizedId, issueTitle, currentFrame, safeScale, thresholds)
        }
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR && (normalizedId == "OP-8" || normalizedId == "BP-8")) {
            return buildFrontPressBarTiltSpec(normalizedId, issueTitle, currentFrame, safeScale, thresholds)
        }

        // DPT-4 / M_CUE2: while the phone does not measure squat depth, heels, or top lockout, those issues are
        // visual assessments only (no pose-derived line, arrow, or angle number from the phone).
        val phoneCheckNotMeasured =
            (normalizedId == SquatDepthNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatDepth) ||
                (normalizedId == SquatHeelsNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatHeels) ||
                (normalizedId == SquatLockoutNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatLockout)
        if (isVisualOnlyFault(normalizedId, cameraViewAngle) || phoneCheckNotMeasured) {
            return buildVisualOnlySpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                rep = rep,
                whatISee = whatISee,
                confidence = confidence
            )
        }

        // Visibility gate: never draw geometry from joints the camera couldn't see clearly (no guessed fallback points)
        if (!EvidenceVisibility.isClearlyVisible(currentFrame, normalizedId, nearSide, thresholds)) {
            return FaultEvidenceOverlaySpec(faultId = normalizedId, title = issueTitle, isVisualOnly = false)
        }
        // DL-7 / SQ-2 compare two instants of a rep; without the rep's frames there is nothing honest to measure
        if ((normalizedId == "DL-7" || normalizedId == "SQ-2") && (rep == null || rep.frames.size < 2)) {
            return FaultEvidenceOverlaySpec(faultId = normalizedId, title = issueTitle, isVisualOnly = false)
        }

        return when (normalizedId) {
            "DL-1", "SQ-3", "DL-8" -> buildBarVsMidfootSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                profileHeightCm = profileHeightCm,
                thresholds = thresholds,
                rep = rep
            )
            "DL-2", "DL-3" -> buildShoulderVsBarSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds
            )
            "DL-4", "DL-5" -> buildBackAngleSetupSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds,
                baselineBackAngleDeg = baselineBackAngleDeg
            )
            "DL-6" -> buildBentArmsSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds
            )
            "DL-7", "SQ-2" -> buildHipsRiseEarlySpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds,
                rep = rep
            )
            "DL-9", "SQ-6", "BP-7", "OP-3" -> buildLockoutSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds,
                rep = rep
            )
            "DL-10", "OP-1" -> buildLaybackSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds
            )
            "DL-11" -> buildKneesFirstDescentSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds,
                rep = rep
            )
            "SQ-1" -> buildSquatDepthSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds
            )
            "SQ-4" -> buildHeelRiseSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds,
                rep = rep
            )
            "SQ-5" -> buildFastEccentricSpec(
                faultId = normalizedId,
                title = issueTitle,
                thresholds = thresholds,
                rep = rep
            )
            "SQ-7", "BP-3", "DL-13", "SQ-10", "OP-7", "BP-10" -> buildBarPathSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                profileHeightCm = profileHeightCm,
                thresholds = thresholds,
                rep = rep
            )
            "BP-1" -> buildBenchTouchPointSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds
            )
            "BP-2" -> buildForearmStackSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds
            )
            "BP-4" -> buildBenchHipsOffSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds,
                rep = rep
            )
            "BP-5" -> buildBenchBounceSpec(
                faultId = normalizedId,
                title = issueTitle,
                nearSide = nearSide,
                thresholds = thresholds,
                rep = rep
            )
            "BP-6" -> buildWristExtensionSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds
            )
            "OP-2", "OP-6" -> buildPressBarForwardSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                profileHeightCm = profileHeightCm,
                thresholds = thresholds,
                rep = rep
            )
            "OP-4" -> buildElbowsBehindBarSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                scalePxPerCm = safeScale,
                thresholds = thresholds
            )
            "OP-5" -> buildPressKneeDipSpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                thresholds = thresholds,
                rep = rep
            )
            else -> buildVisualOnlySpec(
                faultId = normalizedId,
                title = issueTitle,
                frame = currentFrame,
                nearSide = nearSide,
                rep = rep,
                whatISee = whatISee,
                confidence = confidence
            )
        }
    }

    private fun buildBarVsMidfootSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val midfoot = Geometry.midfoot(frame, nearSide, scalePxPerCm, profileHeightCm, thresholds)?.normalizedPoint
            ?: NormPoint(0.5, 0.88).let { Point2D(it.x, it.y) }
        val bar = Geometry.barProxy(frame, nearSide, thresholds)?.normalizedPoint
            ?: Point2D(0.55, 0.65)
        val tolCm = when (faultId) {
            "SQ-3" -> thresholds.sq3MaxBarForwardDriftCm
            "DL-8" -> thresholds.dl8MaxBarForwardDriftCm
            else -> thresholds.dl1BarMidfootMaxOffsetCm
        }
        val bandHalfWidthNorm = ((tolCm * scalePxPerCm) / frame.frameWidthPx.coerceAtLeast(1)).coerceIn(0.01, 0.20)
        val offsetCm = ((bar.x - midfoot.x) * frame.frameWidthPx * Geometry.toeDirectionSign(frame, nearSide, thresholds)) / scalePxPerCm
        val isFault = abs(offsetCm) > tolCm
        val role = if (isFault) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        val trailPoints = rep?.frames?.mapNotNull { f ->
            Geometry.barProxy(f, nearSide, thresholds)?.normalizedPoint?.toNorm()
        }.orEmpty()

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(NormPoint(midfoot.x, 0.12), NormPoint(midfoot.x, 0.94), EvidenceRole.REFERENCE_NEUTRAL, dashed = true)
            ),
            bands = listOf(
                EvidenceBand(
                    topLeft = NormPoint((midfoot.x - bandHalfWidthNorm).coerceIn(0.0, 1.0), 0.12),
                    bottomRight = NormPoint((midfoot.x + bandHalfWidthNorm).coerceIn(0.0, 1.0), 0.94),
                    role = EvidenceRole.TARGET_GREEN,
                    label = "±${fmt1(tolCm)} cm"
                )
            ),
            markers = listOf(
                EvidenceMarker(bar.toNorm(), role, tag = "Bar"),
                EvidenceMarker(midfoot.toNorm(), EvidenceRole.TARGET_GREEN, tag = "Mid-foot")
            ),
            polylines = if (trailPoints.size >= 2) {
                listOf(EvidencePolyline(trailPoints, EvidenceRole.PHASE_CONCENTRIC))
            } else emptyList(),
            arrows = listOf(
                EvidenceArrow(NormPoint(midfoot.x, bar.y), bar.toNorm(), role)
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((midfoot.x + bar.x) * 0.5, (bar.y - 0.04).coerceAtLeast(0.06)),
                    text = "${signedFmt1(offsetCm)} cm vs mid-foot",
                    role = role
                )
            )
        )
    }

    private fun buildShoulderVsBarSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val bar = Geometry.barProxy(frame, nearSide, thresholds)?.normalizedPoint ?: Point2D(0.50, 0.72)
        val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.56, 0.44))
        val toeSign = Geometry.toeDirectionSign(frame, nearSide, thresholds)
        val bandWidthNorm = ((8.0 * scalePxPerCm) / frame.frameWidthPx.coerceAtLeast(1)).coerceIn(0.015, 0.20)
        val bandStartX = bar.x
        val bandEndX = (bar.x + toeSign * bandWidthNorm).coerceIn(0.0, 1.0)
        val leftX = minOf(bandStartX, bandEndX)
        val rightX = maxOf(bandStartX, bandEndX)

        val offsetCm = Geometry.shoulderToBarOffsetCm(frame, nearSide, scalePxPerCm, thresholds)
            ?: (((shoulder.x - bar.x) * frame.frameWidthPx * toeSign) / scalePxPerCm)
        val outsideBand = offsetCm < 0.0 || offsetCm > thresholds.dl2ShoulderAheadMaxCm
        val role = if (outsideBand) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
        val nearestBandX = shoulder.x.coerceIn(leftX, rightX)

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(NormPoint(bar.x, 0.15), NormPoint(bar.x, 0.90), EvidenceRole.REFERENCE_NEUTRAL, dashed = true)
            ),
            bands = listOf(
                EvidenceBand(
                    topLeft = NormPoint(leftX, 0.20),
                    bottomRight = NormPoint(rightX, 0.85),
                    role = EvidenceRole.TARGET_GREEN,
                    label = "0–8 cm ahead"
                )
            ),
            markers = listOf(
                EvidenceMarker(shoulder.toNorm(), role, tag = "Shoulder"),
                EvidenceMarker(bar.toNorm(), EvidenceRole.REFERENCE_NEUTRAL, tag = "Bar")
            ),
            arrows = if (abs(shoulder.x - nearestBandX) > 0.005) {
                listOf(EvidenceArrow(NormPoint(nearestBandX, shoulder.y), shoulder.toNorm(), role))
            } else emptyList(),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(shoulder.x, (shoulder.y - 0.05).coerceAtLeast(0.06)),
                    text = "Shoulder ${signedFmt1(offsetCm)} cm",
                    role = role
                )
            )
        )
    }

    private fun buildBackAngleSetupSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig,
        baselineBackAngleDeg: Double?
    ): FaultEvidenceOverlaySpec {
        val hip = jointNorm(frame, SideLandmarkIndices.hip(nearSide), Point2D(0.45, 0.58))
        val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.58, 0.42))
        val backDeg = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: 32.0

        val minDeg = baselineBackAngleDeg?.let { it - thresholds.dl4BaselineDeltaDeg } ?: thresholds.dl4BackAngleMinDeg
        val maxDeg = baselineBackAngleDeg?.let { it + thresholds.dl5BaselineDeltaDeg } ?: thresholds.dl5BackAngleMaxDeg
        val isFault = backDeg < minDeg || backDeg > maxDeg
        val role = if (isFault) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        val toeSign = Geometry.toeDirectionSign(frame, nearSide, thresholds)
        // Canvas angle: 0° = +x, -90° = straight up. If facing +x, horizontal ahead is 0° and back angle rises toward -90°.
        val startCanvas = if (toeSign >= 0.0) -maxDeg else -(180.0 - minDeg)
        val sweepCanvas = (maxDeg - minDeg).coerceAtLeast(5.0)

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                // Vertical reference line rising from hip
                EvidenceLine(hip.toNorm(), NormPoint(hip.x, (hip.y - 0.30).coerceAtLeast(0.08)), EvidenceRole.REFERENCE_NEUTRAL, dashed = true),
                // Torso segment hip -> shoulder
                EvidenceLine(hip.toNorm(), shoulder.toNorm(), role, strokeWidthDp = 4f)
            ),
            wedges = listOf(
                EvidenceWedge(
                    vertex = hip.toNorm(),
                    startAngleCanvasDeg = startCanvas,
                    sweepAngleCanvasDeg = sweepCanvas,
                    radiusNorm = 0.12,
                    role = EvidenceRole.TARGET_GREEN
                )
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((hip.x + shoulder.x) * 0.5, ((hip.y + shoulder.y) * 0.5 - 0.04).coerceAtLeast(0.06)),
                    text = "Back ${fmt1(backDeg)}° (target ${fmt0(minDeg)}–${fmt0(maxDeg)}°)",
                    role = role
                )
            )
        )
    }

    private fun buildBentArmsSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.54, 0.42))
        val elbow = jointNorm(frame, SideLandmarkIndices.elbow(nearSide), Point2D(0.52, 0.56))
        val wrist = jointNorm(frame, SideLandmarkIndices.wrist(nearSide), Point2D(0.54, 0.70))
        val elbowDeg = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 150.0
        val role = if (elbowDeg < thresholds.dl6MinElbowAngleDeg) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
        val arc = buildJointArc(shoulder, elbow, wrist, elbowDeg, role, "${fmt1(elbowDeg)}°")

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(shoulder.toNorm(), wrist.toNorm(), EvidenceRole.TARGET_GREEN, dashed = true),
                EvidenceLine(shoulder.toNorm(), elbow.toNorm(), role),
                EvidenceLine(elbow.toNorm(), wrist.toNorm(), role)
            ),
            arcs = listOf(arc),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((elbow.x + 0.04).coerceAtMost(0.92), elbow.y),
                    text = "Elbow ${fmt1(elbowDeg)}° (≥${fmt0(thresholds.dl6MinElbowAngleDeg)}°)",
                    role = role
                )
            )
        )
    }

    private fun buildHipsRiseEarlySpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val concFrames = rep?.frames?.filter {
            it.timestampMs in rep.phaseTimestamps.concentricStartMs..rep.phaseTimestamps.midPointMs
        }.orEmpty().ifEmpty {
            rep?.frames?.filter {
                it.timestampMs in rep.phaseTimestamps.concentricStartMs..rep.phaseTimestamps.lockoutMs
            }.orEmpty()
        }
        val fStart = concFrames.firstOrNull() ?: frame
        val fEarly = if (concFrames.size >= 2) {
            concFrames.drop(1).minByOrNull { f ->
                Geometry.backAngle(f, nearSide, thresholds)?.degrees ?: 90.0
            } ?: concFrames[maxOf(1, (concFrames.size * 0.40).toInt().coerceAtMost(concFrames.lastIndex))]
        } else {
            frame
        }

        val hipStart = jointNorm(fStart, SideLandmarkIndices.hip(nearSide), Point2D(0.44, 0.62))
        val hipEarly = jointNorm(fEarly, SideLandmarkIndices.hip(nearSide), Point2D(0.44, 0.50))
        val shStart = jointNorm(fStart, SideLandmarkIndices.shoulder(nearSide), Point2D(0.56, 0.46))
        val shEarly = jointNorm(fEarly, SideLandmarkIndices.shoulder(nearSide), Point2D(0.56, 0.41))

        val hipRiseNorm = (hipStart.y - hipEarly.y).coerceAtLeast(0.03)
        val shRiseNorm = (shStart.y - shEarly.y).coerceAtLeast(0.015)
        val ratio = Geometry.hipShoulderRiseRatio(fStart, fEarly, nearSide, thresholds)
            ?: (hipRiseNorm / shRiseNorm.coerceAtLeast(0.01))
        val maxRatio = if (faultId == "SQ-2") thresholds.sq2MaxHipShoulderRiseRatio else thresholds.dl7MaxHipShoulderRiseRatio
        val role = if (ratio > maxRatio) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        val startBack = Geometry.backAngle(fStart, nearSide, thresholds)?.degrees ?: 34.0
        val earlyBack = Geometry.backAngle(fEarly, nearSide, thresholds)?.degrees ?: 20.0

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                // Dashed green line: your starting back angle at the floor
                EvidenceLine(hipStart.toNorm(), shStart.toNorm(), EvidenceRole.TARGET_GREEN, dashed = true, strokeWidthDp = 3.5f),
                // Solid red/green line: your back angle 0.3s into the pull when hips rose
                EvidenceLine(hipEarly.toNorm(), shEarly.toNorm(), role, dashed = false, strokeWidthDp = 4.5f)
            ),
            markers = listOf(
                EvidenceMarker(hipEarly.toNorm(), role, radiusDp = 7f, tag = "Hips"),
                EvidenceMarker(shEarly.toNorm(), EvidenceRole.REFERENCE_NEUTRAL, radiusDp = 6f, tag = "Shoulders")
            ),
            arrows = listOf(
                // Measured hip & shoulder rise arrows
                EvidenceArrow(hipStart.toNorm(), NormPoint(hipStart.x, (hipStart.y - hipRiseNorm * 1.4).coerceAtLeast(0.08)), role),
                EvidenceArrow(shStart.toNorm(), NormPoint(shStart.x, (shStart.y - shRiseNorm * 1.4).coerceAtLeast(0.08)), role),
                // Green equal-length reference pair offset slightly horizontally
                EvidenceArrow(
                    NormPoint((hipStart.x - 0.04).coerceAtLeast(0.04), hipStart.y),
                    NormPoint((hipStart.x - 0.04).coerceAtLeast(0.04), (hipStart.y - shRiseNorm * 1.4).coerceAtLeast(0.08)),
                    EvidenceRole.TARGET_GREEN,
                    faint = true
                ),
                EvidenceArrow(
                    NormPoint((shStart.x + 0.04).coerceAtMost(0.96), shStart.y),
                    NormPoint((shStart.x + 0.04).coerceAtMost(0.96), (shStart.y - shRiseNorm * 1.4).coerceAtLeast(0.08)),
                    EvidenceRole.TARGET_GREEN,
                    faint = true
                )
            ),
            wedges = listOf(
                EvidenceWedge(
                    vertex = hipEarly.toNorm(),
                    startAngleCanvasDeg = -maxOf(startBack, earlyBack),
                    sweepAngleCanvasDeg = abs(startBack - earlyBack).coerceAtLeast(4.0),
                    radiusNorm = 0.10,
                    role = role
                )
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((hipStart.x + shStart.x) * 0.5, (minOf(hipEarly.y, shEarly.y) - 0.06).coerceAtLeast(0.06)),
                    text = "Hips rose ${fmt1(ratio)}× faster than shoulders (back tipped ${fmt0(startBack)}° → ${fmt0(earlyBack)}°)",
                    role = role
                )
            )
        )
    }

    private fun buildLockoutSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val topFrame = rep?.let { r ->
            r.frames.minByOrNull { abs(it.timestampMs - r.phaseTimestamps.lockoutMs) }
        } ?: frame

        val arcs = mutableListOf<EvidenceArc>()
        val lines = mutableListOf<EvidenceLine>()
        val arrows = mutableListOf<EvidenceArrow>()
        val labels = mutableListOf<EvidenceLabel>()

        val shoulder = jointNorm(topFrame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.50, 0.34))
        val hip = jointNorm(topFrame, SideLandmarkIndices.hip(nearSide), Point2D(0.50, 0.54))
        val knee = jointNorm(topFrame, SideLandmarkIndices.knee(nearSide), Point2D(0.50, 0.74))
        val ankle = jointNorm(topFrame, SideLandmarkIndices.ankle(nearSide), Point2D(0.50, 0.90))
        val elbow = jointNorm(topFrame, SideLandmarkIndices.elbow(nearSide), Point2D(0.50, 0.24))
        val wrist = jointNorm(topFrame, SideLandmarkIndices.wrist(nearSide), Point2D(0.50, 0.14))

        if (faultId == "DL-9" || faultId == "SQ-6") {
            val minLock = if (faultId == "DL-9") thresholds.dl9MinLockoutAngleDeg else thresholds.sq6MinLockoutAngleDeg
            val hipDeg = Geometry.hipAngle(topFrame, nearSide, thresholds)?.degrees ?: 160.0
            val kneeDeg = Geometry.kneeAngle(topFrame, nearSide, thresholds)?.degrees ?: 168.0
            val hipRole = if (hipDeg >= minLock) EvidenceRole.TARGET_GREEN else EvidenceRole.MEASURED_RED
            val kneeRole = if (kneeDeg >= minLock) EvidenceRole.TARGET_GREEN else EvidenceRole.MEASURED_RED
            arcs += buildJointArc(shoulder, hip, knee, hipDeg, hipRole, "Hip ${fmt0(hipDeg)}°")
            arcs += buildJointArc(hip, knee, ankle, kneeDeg, kneeRole, "Knee ${fmt0(kneeDeg)}°")
            labels += EvidenceLabel(
                anchor = NormPoint((hip.x + 0.05).coerceAtMost(0.90), hip.y),
                text = "Hip ${fmt0(hipDeg)}° / Knee ${fmt0(kneeDeg)}°",
                role = if (hipRole == EvidenceRole.MEASURED_RED || kneeRole == EvidenceRole.MEASURED_RED) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
            )
        } else {
            val minElbow = if (faultId == "BP-7") thresholds.bp7MinLockoutElbowAngleDeg else thresholds.op3MinLockoutElbowAngleDeg
            val elbowDeg = Geometry.elbowAngle(topFrame, nearSide, thresholds)?.degrees ?: 158.0
            val elbowRole = if (elbowDeg >= minElbow) EvidenceRole.TARGET_GREEN else EvidenceRole.MEASURED_RED
            arcs += buildJointArc(shoulder, elbow, wrist, elbowDeg, elbowRole, "Elbow ${fmt0(elbowDeg)}°")
            labels += EvidenceLabel(
                anchor = NormPoint((elbow.x + 0.05).coerceAtMost(0.90), elbow.y),
                text = "Elbow ${fmt0(elbowDeg)}° (≥${fmt0(minElbow)}°)",
                role = elbowRole
            )
            if (faultId == "OP-3") {
                val bar = Geometry.barProxy(topFrame, nearSide, thresholds)?.normalizedPoint ?: wrist
                val offsetCm = abs((bar.x - shoulder.x) * topFrame.frameWidthPx) / scalePxPerCm
                val stackRole = if (offsetCm <= thresholds.op3MaxLockoutOffsetCm) EvidenceRole.TARGET_GREEN else EvidenceRole.MEASURED_RED
                lines += EvidenceLine(NormPoint(shoulder.x, 0.08), NormPoint(shoulder.x, 0.65), EvidenceRole.TARGET_GREEN, dashed = true)
                arrows += EvidenceArrow(NormPoint(shoulder.x, bar.y), bar.toNorm(), stackRole)
                labels += EvidenceLabel(
                    anchor = NormPoint(bar.x, (bar.y - 0.04).coerceAtLeast(0.05)),
                    text = "Stack offset ${fmt1(offsetCm)} cm",
                    role = stackRole
                )
            }
        }

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = lines,
            arrows = arrows,
            arcs = arcs,
            labels = labels
        )
    }

    private fun buildLaybackSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val hip = jointNorm(frame, SideLandmarkIndices.hip(nearSide), Point2D(0.50, 0.56))
        val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.45, 0.34))
        val signedIncl = Geometry.trunkInclination(frame, nearSide, thresholds)?.degrees ?: -14.0
        val laybackDeg = abs(signedIncl)
        val maxAllowed = if (faultId == "DL-10") thresholds.dl10MaxHyperextensionDeg else thresholds.op1MaxLaybackDeg
        val role = if (laybackDeg > maxAllowed) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
        val toeSign = Geometry.toeDirectionSign(frame, nearSide, thresholds)
        val greenStart = if (toeSign >= 0.0) -90.0 - maxAllowed else -90.0

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(hip.toNorm(), NormPoint(hip.x, (hip.y - 0.30).coerceAtLeast(0.08)), EvidenceRole.REFERENCE_NEUTRAL, dashed = true),
                EvidenceLine(hip.toNorm(), shoulder.toNorm(), role, strokeWidthDp = 4f)
            ),
            wedges = listOf(
                EvidenceWedge(
                    vertex = hip.toNorm(),
                    startAngleCanvasDeg = greenStart,
                    sweepAngleCanvasDeg = maxAllowed,
                    radiusNorm = 0.11,
                    role = EvidenceRole.TARGET_GREEN
                ),
                EvidenceWedge(
                    vertex = hip.toNorm(),
                    startAngleCanvasDeg = -90.0 - laybackDeg,
                    sweepAngleCanvasDeg = laybackDeg.coerceAtLeast(2.0),
                    radiusNorm = 0.09,
                    role = role
                )
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(shoulder.x, (shoulder.y - 0.04).coerceAtLeast(0.05)),
                    text = "Lean back ${fmt1(laybackDeg)}° (≤${fmt0(maxAllowed)}°)",
                    role = role
                )
            )
        )
    }

    private fun buildKneesFirstDescentSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val eccFrames = rep?.frames?.filter {
            it.timestampMs >= rep.phaseTimestamps.eccentricStartMs
        }.orEmpty().ifEmpty { listOf(frame) }

        val startKnee = Geometry.kneeAngle(eccFrames.first(), nearSide, thresholds)?.degrees ?: 172.0
        var faultIdx: Int? = null
        val kneeSeries = mutableListOf<InsetGraphPoint>()
        val barSeries = mutableListOf<InsetGraphPoint>()

        val denom = (eccFrames.size - 1).coerceAtLeast(1).toDouble()
        eccFrames.forEachIndexed { idx, f ->
            val progress = idx / denom
            val kneeDeg = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees ?: startKnee
            val barY = Geometry.barProxy(f, nearSide, thresholds)?.normalizedPoint?.y ?: 0.55
            val kneeY = jointNorm(f, SideLandmarkIndices.knee(nearSide), Point2D(0.5, 0.72)).y
            val kneeFlexionDrop = (startKnee - kneeDeg).coerceAtLeast(0.0)
            if (faultIdx == null && barY < kneeY && kneeFlexionDrop > thresholds.dl11MaxEarlyKneeBendDeg) {
                faultIdx = idx
            }
            kneeSeries += InsetGraphPoint(progress, ((kneeDeg - 90.0) / 90.0).coerceIn(0.0, 1.0))
            barSeries += InsetGraphPoint(progress, (1.0 - barY).coerceIn(0.0, 1.0))
        }

        val kneePt = jointNorm(frame, SideLandmarkIndices.knee(nearSide), Point2D(0.52, 0.72))
        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            markers = listOf(EvidenceMarker(kneePt.toNorm(), EvidenceRole.MEASURED_RED, tag = "Knee")),
            insetGraph = EvidenceInsetGraph(
                title = "Eccentric knee angle vs. bar height",
                primarySeries = kneeSeries,
                secondarySeries = barSeries,
                faultMarkerIndex = faultIdx ?: (kneeSeries.size / 3),
                annotationText = "Knee bent >${fmt0(thresholds.dl11MaxEarlyKneeBendDeg)}° before bar passed knee"
            )
        )
    }

    private fun buildSquatDepthSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val knee = jointNorm(frame, SideLandmarkIndices.knee(nearSide), Point2D(0.55, 0.68))
        val hip = jointNorm(frame, SideLandmarkIndices.hip(nearSide), Point2D(0.42, 0.64))
        val depthBelowCm = Geometry.squatHipBelowKneeCm(frame, nearSide, scalePxPerCm, thresholds)
            ?: (((hip.y - knee.y) * frame.frameHeightPx) / scalePxPerCm)
        val isBelow = depthBelowCm >= 0.0
        val role = if (isBelow) EvidenceRole.TARGET_GREEN else EvidenceRole.MEASURED_RED
        val shortfallCm = (-depthBelowCm).coerceAtLeast(0.0)

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(NormPoint(0.15, knee.y), NormPoint(0.85, knee.y), if (isBelow) EvidenceRole.TARGET_GREEN else EvidenceRole.REFERENCE_NEUTRAL, dashed = true)
            ),
            markers = listOf(
                EvidenceMarker(hip.toNorm(), role, tag = "Hip"),
                EvidenceMarker(knee.toNorm(), EvidenceRole.TARGET_GREEN, tag = "Knee")
            ),
            arrows = listOf(
                EvidenceArrow(hip.toNorm(), NormPoint(hip.x, knee.y), role)
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((hip.x - 0.04).coerceAtLeast(0.08), (minOf(hip.y, knee.y) - 0.04).coerceAtLeast(0.06)),
                    text = if (isBelow) "Depth +${fmt1(depthBelowCm)} cm below knee" else "Short by ${fmt1(shortfallCm)} cm",
                    role = role
                )
            )
        )
    }

    private fun buildHeelRiseSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val heel = jointNorm(frame, SideLandmarkIndices.heel(nearSide), Point2D(0.44, 0.86))
        val toe = jointNorm(frame, SideLandmarkIndices.footIndex(nearSide), Point2D(0.56, 0.90))
        val setupHeelY = rep?.frames?.firstOrNull()?.let {
            jointNorm(it, SideLandmarkIndices.heel(nearSide), Point2D(heel.x, toe.y)).y
        } ?: toe.y
        val riseCm = (((setupHeelY - heel.y) * frame.frameHeightPx) / scalePxPerCm).coerceAtLeast(0.0)
        val role = if (riseCm > thresholds.sq4MaxHeelRiseCm) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            markers = listOf(
                EvidenceMarker(heel.toNorm(), role, tag = "Heel"),
                EvidenceMarker(toe.toNorm(), EvidenceRole.TARGET_GREEN, tag = "Toe")
            ),
            arrows = listOf(
                EvidenceArrow(NormPoint(heel.x, setupHeelY), heel.toNorm(), role)
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(heel.x, (heel.y - 0.05).coerceAtLeast(0.08)),
                    text = "Heel rise ${fmt1(riseCm)} cm",
                    role = role
                )
            )
        )
    }

    private fun buildFastEccentricSpec(
        faultId: String,
        title: String,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val actualSec = rep?.eccentricDurationSec ?: 0.45
        val targetSec = thresholds.sq5MinEccentricDurationSec
        val role = if (actualSec < targetSec) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            timerBar = EvidenceTimerBar(
                actualDurationSec = actualSec,
                targetDurationSec = targetSec,
                role = role,
                labelText = "Eccentric ${fmt2(actualSec)} s (target ≥${fmt2(targetSec)} s)"
            )
        )
    }

    private fun buildBarPathSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val frames = rep?.frames.orEmpty().ifEmpty { listOf(frame) }
        val bottomMs = rep?.phaseTimestamps?.bottomMs ?: frames[frames.size / 2].timestampMs
        val eccPts = frames.filter { it.timestampMs <= bottomMs }.mapNotNull {
            Geometry.barProxy(it, nearSide, thresholds)?.normalizedPoint?.toNorm()
        }
        val concPts = frames.filter { it.timestampMs >= bottomMs }.mapNotNull {
            Geometry.barProxy(it, nearSide, thresholds)?.normalizedPoint?.toNorm()
        }

        val refX = if (faultId == "BP-3") {
            jointNorm(frames.last(), SideLandmarkIndices.shoulder(nearSide), Point2D(0.45, 0.62)).x
        } else {
            Geometry.midfoot(frame, nearSide, scalePxPerCm, profileHeightCm, thresholds)?.normalizedPoint?.x ?: 0.50
        }

        val allPts = (eccPts + concPts).ifEmpty {
            listOf(Geometry.barProxy(frame, nearSide, thresholds)?.normalizedPoint?.toNorm() ?: NormPoint(0.54, 0.50))
        }
        val maxDevPt = allPts.maxByOrNull { abs(it.x - refX) } ?: allPts.first()
        val maxDevCm = (abs(maxDevPt.x - refX) * frame.frameWidthPx) / scalePxPerCm

        val arrows = mutableListOf(
            EvidenceArrow(NormPoint(refX, maxDevPt.y), maxDevPt, EvidenceRole.MEASURED_RED)
        )
        if (faultId == "BP-3") {
            val touchPt = concPts.firstOrNull() ?: maxDevPt
            val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(refX, 0.62))
            arrows += EvidenceArrow(
                start = touchPt,
                end = NormPoint(shoulder.x, (touchPt.y - 0.18).coerceAtLeast(0.12)),
                role = EvidenceRole.TARGET_GREEN,
                faint = true
            )
        }

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(NormPoint(refX, 0.12), NormPoint(refX, 0.90), EvidenceRole.REFERENCE_NEUTRAL, dashed = true)
            ),
            polylines = buildList {
                if (eccPts.size >= 2) add(EvidencePolyline(eccPts, EvidenceRole.PHASE_ECCENTRIC))
                if (concPts.size >= 2) add(EvidencePolyline(concPts, EvidenceRole.PHASE_CONCENTRIC))
            },
            arrows = arrows,
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(maxDevPt.x, (maxDevPt.y - 0.04).coerceAtLeast(0.06)),
                    text = "Max drift ${fmt1(maxDevCm)} cm",
                    role = EvidenceRole.MEASURED_RED
                )
            )
        )
    }

    private fun buildBenchTouchPointSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.38, 0.58))
        val hip = jointNorm(frame, SideLandmarkIndices.hip(nearSide), Point2D(0.64, 0.60))
        val touch = Geometry.barProxy(frame, nearSide, thresholds)?.normalizedPoint ?: Point2D(0.40, 0.52)
        val caudalSign = if (hip.x >= shoulder.x) 1.0 else -1.0
        val minBandNorm = (8.0 * scalePxPerCm) / frame.frameWidthPx.coerceAtLeast(1)
        val maxBandNorm = (20.0 * scalePxPerCm) / frame.frameWidthPx.coerceAtLeast(1)
        val b1 = (shoulder.x + caudalSign * minBandNorm).coerceIn(0.0, 1.0)
        val b2 = (shoulder.x + caudalSign * maxBandNorm).coerceIn(0.0, 1.0)
        val leftX = minOf(b1, b2)
        val rightX = maxOf(b1, b2)

        val caudalDistCm = ((touch.x - shoulder.x) * caudalSign * frame.frameWidthPx) / scalePxPerCm
        val role = if (caudalDistCm < thresholds.bp1MinCaudalTouchCm) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(NormPoint(shoulder.x, 0.30), NormPoint(shoulder.x, 0.78), EvidenceRole.REFERENCE_NEUTRAL, dashed = true)
            ),
            bands = listOf(
                EvidenceBand(
                    topLeft = NormPoint(leftX, 0.35),
                    bottomRight = NormPoint(rightX, 0.75),
                    role = EvidenceRole.TARGET_GREEN,
                    label = "8–20 cm below shoulder"
                )
            ),
            markers = listOf(EvidenceMarker(touch.toNorm(), role, tag = "Touch")),
            arrows = listOf(
                EvidenceArrow(NormPoint(leftX, touch.y), touch.toNorm(), role)
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(touch.x, (touch.y - 0.05).coerceAtLeast(0.08)),
                    text = "Touch ${fmt1(caudalDistCm)} cm below shoulder",
                    role = role
                )
            )
        )
    }

    private fun buildForearmStackSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val elbow = jointNorm(frame, SideLandmarkIndices.elbow(nearSide), Point2D(0.46, 0.66))
        val wrist = jointNorm(frame, SideLandmarkIndices.wrist(nearSide), Point2D(0.52, 0.48))
        val vertDeg = Geometry.forearmVerticality(frame, nearSide, thresholds)?.degrees ?: 20.0
        val role = if (vertDeg > thresholds.bp2MaxForearmAngleFromVerticalDeg) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(elbow.toNorm(), NormPoint(elbow.x, (elbow.y - 0.24).coerceAtLeast(0.08)), EvidenceRole.TARGET_GREEN, dashed = true),
                EvidenceLine(elbow.toNorm(), wrist.toNorm(), role, strokeWidthDp = 4f)
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(wrist.x, (wrist.y - 0.04).coerceAtLeast(0.06)),
                    text = "Forearm ${fmt1(vertDeg)}° from vertical",
                    role = role
                )
            )
        )
    }

    private fun buildBenchHipsOffSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val frames = rep?.frames.orEmpty().ifEmpty { listOf(frame) }
        val hipTrail = frames.map { jointNorm(it, SideLandmarkIndices.hip(nearSide), Point2D(0.62, 0.62)).toNorm() }
        val baseHipY = hipTrail.first().y
        val peakHip = hipTrail.minByOrNull { it.y } ?: hipTrail.first()
        val riseCm = (((baseHipY - peakHip.y) * frame.frameHeightPx) / scalePxPerCm).coerceAtLeast(0.0)
        val role = if (riseCm > thresholds.bp4MaxHipRiseCm) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            polylines = if (hipTrail.size >= 2) listOf(EvidencePolyline(hipTrail, role)) else emptyList(),
            arrows = listOf(EvidenceArrow(NormPoint(peakHip.x, baseHipY), peakHip, role)),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(peakHip.x, (peakHip.y - 0.05).coerceAtLeast(0.06)),
                    text = "Hip rise ${fmt1(riseCm)} cm",
                    role = role
                )
            )
        )
    }

    private fun buildBenchBounceSpec(
        faultId: String,
        title: String,
        nearSide: BodySide,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val dwellMs = (rep?.bottomDwellSec ?: 0.04) * 1000.0
        val frames = rep?.frames.orEmpty()
        val series = if (frames.size >= 2) {
            val denom = (frames.size - 1).toDouble()
            frames.mapIndexed { idx, f ->
                val y = Geometry.barProxy(f, nearSide, thresholds)?.normalizedPoint?.y ?: 0.55
                InsetGraphPoint(idx / denom, (1.0 - y).coerceIn(0.0, 1.0))
            }
        } else {
            listOf(InsetGraphPoint(0.0, 0.8), InsetGraphPoint(0.5, 0.2), InsetGraphPoint(1.0, 0.8))
        }
        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            insetGraph = EvidenceInsetGraph(
                title = "Bar height around chest touch",
                primarySeries = series,
                faultMarkerIndex = series.size / 2,
                annotationText = "Touch dwell ${fmt0(dwellMs)} ms (min ${fmt0(thresholds.bp5MinTouchDwellMs)} ms)"
            )
        )
    }

    private fun buildWristExtensionSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val elbow = jointNorm(frame, SideLandmarkIndices.elbow(nearSide), Point2D(0.48, 0.64))
        val wrist = jointNorm(frame, SideLandmarkIndices.wrist(nearSide), Point2D(0.48, 0.46))
        val indexPt = jointNorm(frame, SideLandmarkIndices.indexFinger(nearSide), Point2D(0.42, 0.40))
        val extDeg = Geometry.wristExtension(frame, nearSide, thresholds)?.degrees ?: 36.0
        val role = if (extDeg > thresholds.bp6MaxWristExtensionDeg) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        val dx = wrist.x - elbow.x
        val dy = wrist.y - elbow.y
        val len = hypot(dx, dy).coerceAtLeast(1e-4)
        val straightEnd = NormPoint(
            (wrist.x + (dx / len) * 0.10).coerceIn(0.0, 1.0),
            (wrist.y + (dy / len) * 0.10).coerceIn(0.0, 1.0)
        )
        val arc = buildJointArc(elbow, wrist, indexPt, extDeg, role, "${fmt0(extDeg)}°")

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(elbow.toNorm(), wrist.toNorm(), role),
                EvidenceLine(wrist.toNorm(), indexPt.toNorm(), role),
                EvidenceLine(wrist.toNorm(), straightEnd, EvidenceRole.TARGET_GREEN, dashed = true)
            ),
            arcs = listOf(arc),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((wrist.x + 0.04).coerceAtMost(0.92), wrist.y),
                    text = "Wrist ext ${fmt0(extDeg)}° (≤${fmt0(thresholds.bp6MaxWristExtensionDeg)}°)",
                    role = role
                )
            )
        )
    }

    private fun buildPressBarForwardSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val refX = if (faultId == "OP-6") {
            jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.48, 0.38)).x
        } else {
            Geometry.midfoot(frame, nearSide, scalePxPerCm, profileHeightCm, thresholds)?.normalizedPoint?.x ?: 0.48
        }
        val bar = Geometry.barProxy(frame, nearSide, thresholds)?.normalizedPoint ?: Point2D(0.56, 0.32)
        val tolCm = if (faultId == "OP-6") thresholds.op6MaxRackForwardCm else thresholds.op2MaxBarForwardMidRangeCm
        val bandHalfNorm = ((tolCm * scalePxPerCm) / frame.frameWidthPx.coerceAtLeast(1)).coerceIn(0.015, 0.20)
        val offsetCm = (abs(bar.x - refX) * frame.frameWidthPx) / scalePxPerCm
        val role = if (offsetCm > tolCm) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
        val trail = rep?.frames?.mapNotNull { Geometry.barProxy(it, nearSide, thresholds)?.normalizedPoint?.toNorm() }.orEmpty()

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(NormPoint(refX, 0.08), NormPoint(refX, 0.90), EvidenceRole.REFERENCE_NEUTRAL, dashed = true)
            ),
            bands = listOf(
                EvidenceBand(
                    topLeft = NormPoint((refX - bandHalfNorm).coerceIn(0.0, 1.0), 0.08),
                    bottomRight = NormPoint((refX + bandHalfNorm).coerceIn(0.0, 1.0), 0.90),
                    role = EvidenceRole.TARGET_GREEN,
                    label = "±${fmt0(tolCm)} cm"
                )
            ),
            polylines = if (trail.size >= 2) listOf(EvidencePolyline(trail, EvidenceRole.PHASE_CONCENTRIC)) else emptyList(),
            arrows = listOf(EvidenceArrow(NormPoint(refX, bar.y), bar.toNorm(), role)),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(bar.x, (bar.y - 0.04).coerceAtLeast(0.05)),
                    text = "Bar offset ${fmt1(offsetCm)} cm",
                    role = role
                )
            )
        )
    }

    private fun buildElbowsBehindBarSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val elbow = jointNorm(frame, SideLandmarkIndices.elbow(nearSide), Point2D(0.46, 0.44))
        val wrist = jointNorm(frame, SideLandmarkIndices.wrist(nearSide), Point2D(0.50, 0.34))
        val toeSign = Geometry.toeDirectionSign(frame, nearSide, thresholds)
        val elbowAheadCm = ((elbow.x - wrist.x) * toeSign * frame.frameWidthPx) / scalePxPerCm
        val role = if (elbowAheadCm < thresholds.op4MinElbowAheadOfWristCm) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            markers = listOf(
                EvidenceMarker(elbow.toNorm(), role, tag = "Elbow"),
                EvidenceMarker(wrist.toNorm(), EvidenceRole.REFERENCE_NEUTRAL, tag = "Wrist")
            ),
            arrows = listOf(EvidenceArrow(NormPoint(wrist.x, elbow.y), elbow.toNorm(), role)),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(elbow.x, (elbow.y + 0.04).coerceAtMost(0.94)),
                    text = if (elbowAheadCm >= 0.0) "Elbow +${fmt1(elbowAheadCm)} cm ahead" else "Elbow ${fmt1(abs(elbowAheadCm))} cm behind bar",
                    role = role
                )
            )
        )
    }

    private fun buildPressKneeDipSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig,
        rep: SegmentedRep?
    ): FaultEvidenceOverlaySpec {
        val hip = jointNorm(frame, SideLandmarkIndices.hip(nearSide), Point2D(0.48, 0.56))
        val knee = jointNorm(frame, SideLandmarkIndices.knee(nearSide), Point2D(0.52, 0.74))
        val ankle = jointNorm(frame, SideLandmarkIndices.ankle(nearSide), Point2D(0.48, 0.90))
        val startDeg = rep?.frames?.firstOrNull()?.let { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees } ?: 176.0
        val minDeg = rep?.frames?.mapNotNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }?.minOrNull()
            ?: (Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: 160.0)
        val dipDeg = (startDeg - minDeg).coerceAtLeast(0.0)
        val role = if (dipDeg > thresholds.op5MaxKneeDipDeg) EvidenceRole.MEASURED_RED else EvidenceRole.TARGET_GREEN
        val arc = buildJointArc(hip, knee, ankle, minDeg, role, "Dip ${fmt1(dipDeg)}°")

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            arcs = listOf(arc),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint((knee.x + 0.05).coerceAtMost(0.92), knee.y),
                    text = "Knee dip ${fmt1(dipDeg)}° (≤${fmt0(thresholds.op5MaxKneeDipDeg)}°)",
                    role = role
                )
            )
        )
    }

    private fun buildVisualOnlySpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        nearSide: BodySide,
        rep: SegmentedRep?,
        whatISee: String,
        confidence: Double
    ): FaultEvidenceOverlaySpec {
        val shoulder = jointNorm(frame, SideLandmarkIndices.shoulder(nearSide), Point2D(0.50, 0.38))
        val hip = jointNorm(frame, SideLandmarkIndices.hip(nearSide), Point2D(0.46, 0.58))
        val knee = jointNorm(frame, SideLandmarkIndices.knee(nearSide), Point2D(0.52, 0.74))
        val ankle = jointNorm(frame, SideLandmarkIndices.ankle(nearSide), Point2D(0.48, 0.88))
        val wristL = jointNorm(frame, LandmarkIndex.LEFT_WRIST, Point2D(0.46, 0.44))
        val wristR = jointNorm(frame, LandmarkIndex.RIGHT_WRIST, Point2D(0.54, 0.44))

        val (regionName, center, halfW, halfH) = when (faultId) {
            "DL-12" -> RegionBox(
                "Lower back",
                Point2D((shoulder.x + hip.x) * 0.5, (shoulder.y + hip.y) * 0.55),
                0.14,
                0.14
            )
            SquatDepthNotMeasured.FAULT_ID -> RegionBox(
                "Hips & knees",
                Point2D((hip.x + knee.x) * 0.5, (hip.y + knee.y) * 0.5),
                0.18,
                0.14
            )
            "SQ-8" -> RegionBox("Knees", knee, 0.14, 0.12)
            "SQ-9" -> RegionBox("Pelvis / lumbar", hip, 0.14, 0.12)
            "SQ-11" -> RegionBox("Pelvis & stance", hip, 0.18, 0.14)
            "SQ-12" -> RegionBox("Upper back", shoulder, 0.16, 0.14)
            "BP-8", "OP-8" -> RegionBox(
                "Bar & wrists",
                Point2D((wristL.x + wristR.x) * 0.5, (wristL.y + wristR.y) * 0.5),
                0.18,
                0.12
            )
            "BP-9" -> RegionBox("Feet", ankle, 0.15, 0.10)
            else -> RegionBox(
                "Visual check region",
                Point2D((shoulder.x + hip.x) * 0.5, (shoulder.y + knee.y) * 0.5),
                0.20,
                0.22
            )
        }

        val phaseFraction = rep?.let { r ->
            val span = (r.phaseTimestamps.repEndMs - r.phaseTimestamps.repStartMs).coerceAtLeast(1L).toDouble()
            ((frame.timestampMs - r.phaseTimestamps.repStartMs) / span).coerceIn(0.0, 1.0)
        } ?: 0.5

        val topLeft = NormPoint((center.x - halfW).coerceIn(0.02, 0.90), (center.y - halfH).coerceIn(0.02, 0.90))
        val bottomRight = NormPoint((center.x + halfW).coerceIn(0.08, 0.98), (center.y + halfH).coerceIn(0.08, 0.98))

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = true,
            visualHighlight = VisualRegionHighlight(
                regionName = regionName,
                topLeft = topLeft,
                bottomRight = bottomRight,
                referencePhaseFraction = phaseFraction,
                confidence = confidence.coerceIn(0.0, 1.0),
                whatISee = whatISee.ifBlank { title }
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(topLeft.x, (topLeft.y - 0.03).coerceAtLeast(0.04)),
                    text = "Visual assessment (${(confidence * 100).roundToInt()}%) — $regionName",
                    role = EvidenceRole.VISUAL_HIGHLIGHT
                )
            )
        )
    }

    private data class RegionBox(
        val name: String,
        val center: Point2D,
        val halfW: Double,
        val halfH: Double
    )

    private fun jointNorm(frame: PoseFrame, idx: LandmarkIndex, fallback: Point2D): Point2D {
        val lm = frame.imageLandmark(idx)
        return if (lm.visibility > 0.1) Point2D(lm.x.coerceIn(0.0, 1.0), lm.y.coerceIn(0.0, 1.0)) else fallback
    }

    private fun buildJointArc(
        a: Point2D,
        vertex: Point2D,
        c: Point2D,
        valueDeg: Double,
        role: EvidenceRole,
        label: String
    ): EvidenceArc {
        val angA = atan2(a.y - vertex.y, a.x - vertex.x) * 180.0 / PI
        val angC = atan2(c.y - vertex.y, c.x - vertex.x) * 180.0 / PI
        var sweep = angC - angA
        while (sweep <= -180.0) sweep += 360.0
        while (sweep > 180.0) sweep -= 360.0
        return EvidenceArc(
            vertex = vertex.toNorm(),
            startAngleCanvasDeg = angA,
            sweepAngleCanvasDeg = sweep,
            radiusNorm = 0.06,
            valueDegrees = valueDeg,
            role = role,
            labelText = label
        )
    }

    private fun buildFrontKneeValgusSpec(
        faultId: String,
        title: String,
        frame: PoseFrame
    ): FaultEvidenceOverlaySpec {
        val lh = jointNorm(frame, LandmarkIndex.LEFT_HIP, Point2D(0.44, 0.56))
        val rh = jointNorm(frame, LandmarkIndex.RIGHT_HIP, Point2D(0.56, 0.56))
        val lk = jointNorm(frame, LandmarkIndex.LEFT_KNEE, Point2D(0.46, 0.72))
        val rk = jointNorm(frame, LandmarkIndex.RIGHT_KNEE, Point2D(0.54, 0.72))
        val la = jointNorm(frame, LandmarkIndex.LEFT_ANKLE, Point2D(0.42, 0.88))
        val ra = jointNorm(frame, LandmarkIndex.RIGHT_ANKLE, Point2D(0.58, 0.88))

        val targetLeftKneeX = (lh.x + la.x) * 0.5
        val targetRightKneeX = (rh.x + ra.x) * 0.5

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(lh.toNorm(), la.toNorm(), EvidenceRole.TARGET_GREEN, dashed = true),
                EvidenceLine(rh.toNorm(), ra.toNorm(), EvidenceRole.TARGET_GREEN, dashed = true),
                EvidenceLine(lh.toNorm(), lk.toNorm(), EvidenceRole.MEASURED_RED, dashed = false),
                EvidenceLine(lk.toNorm(), la.toNorm(), EvidenceRole.MEASURED_RED, dashed = false),
                EvidenceLine(rh.toNorm(), rk.toNorm(), EvidenceRole.MEASURED_RED, dashed = false),
                EvidenceLine(rk.toNorm(), ra.toNorm(), EvidenceRole.MEASURED_RED, dashed = false)
            ),
            arrows = listOf(
                EvidenceArrow(
                    start = lk.toNorm(),
                    end = NormPoint(targetLeftKneeX.coerceIn(0.05, 0.95), lk.y),
                    role = EvidenceRole.TARGET_GREEN
                ),
                EvidenceArrow(
                    start = rk.toNorm(),
                    end = NormPoint(targetRightKneeX.coerceIn(0.05, 0.95), rk.y),
                    role = EvidenceRole.TARGET_GREEN
                )
            ),
            markers = listOf(
                EvidenceMarker(lk.toNorm(), EvidenceRole.MEASURED_RED, tag = "L Knee"),
                EvidenceMarker(rk.toNorm(), EvidenceRole.MEASURED_RED, tag = "R Knee")
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(((lk.x + rk.x) * 0.5).coerceIn(0.15, 0.85), (lk.y - 0.08).coerceIn(0.10, 0.90)),
                    text = "Track knees out over toes",
                    role = EvidenceRole.TARGET_GREEN
                )
            )
        )
    }

    private fun buildFrontHipShiftSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val lh = jointNorm(frame, LandmarkIndex.LEFT_HIP, Point2D(0.44, 0.56))
        val rh = jointNorm(frame, LandmarkIndex.RIGHT_HIP, Point2D(0.56, 0.56))
        val la = jointNorm(frame, LandmarkIndex.LEFT_ANKLE, Point2D(0.42, 0.88))
        val ra = jointNorm(frame, LandmarkIndex.RIGHT_ANKLE, Point2D(0.58, 0.88))

        val stanceMidX = (la.x + ra.x) * 0.5
        val pelvisMidX = (lh.x + rh.x) * 0.5
        val pelvisMidY = (lh.y + rh.y) * 0.5
        val shiftCm = Geometry.frontLateralHipShiftCm(frame, scalePxPerCm, thresholds) ?: 0.0
        val dirWord = if (shiftCm >= 0.0) "left" else "right"

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(
                    start = NormPoint(stanceMidX.coerceIn(0.05, 0.95), 0.24),
                    end = NormPoint(stanceMidX.coerceIn(0.05, 0.95), 0.92),
                    role = EvidenceRole.TARGET_GREEN,
                    dashed = true
                ),
                EvidenceLine(lh.toNorm(), rh.toNorm(), EvidenceRole.MEASURED_RED, dashed = false)
            ),
            // Red = what you did: from the stance centre line to where the hips went, so the arrow points the same
            // way as the "shifted left/right" label.
            arrows = listOf(
                EvidenceArrow(
                    start = NormPoint(stanceMidX.coerceIn(0.05, 0.95), pelvisMidY.coerceIn(0.05, 0.95)),
                    end = NormPoint(pelvisMidX.coerceIn(0.05, 0.95), pelvisMidY.coerceIn(0.05, 0.95)),
                    role = EvidenceRole.MEASURED_RED
                )
            ),
            markers = listOf(
                EvidenceMarker(NormPoint(pelvisMidX.coerceIn(0.05, 0.95), pelvisMidY.coerceIn(0.05, 0.95)), EvidenceRole.MEASURED_RED, tag = "Pelvis")
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(stanceMidX.coerceIn(0.15, 0.85), (pelvisMidY - 0.08).coerceIn(0.10, 0.90)),
                    text = "Hips shifted ${fmt1(abs(shiftCm))} cm $dirWord",
                    role = EvidenceRole.MEASURED_RED
                )
            )
        )
    }

    private fun buildFrontPressBarTiltSpec(
        faultId: String,
        title: String,
        frame: PoseFrame,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): FaultEvidenceOverlaySpec {
        val lw = jointNorm(frame, LandmarkIndex.LEFT_WRIST, Point2D(0.62, 0.24))
        val rw = jointNorm(frame, LandmarkIndex.RIGHT_WRIST, Point2D(0.38, 0.30))
        val tiltCm = Geometry.frontPressBarTiltCm(frame, scalePxPerCm, thresholds) ?: 0.0
        val higherY = minOf(lw.y, rw.y) // smaller y = higher overhead
        val laggingWrist = if (lw.y > rw.y) lw else rw
        val laggingSide = if (lw.y > rw.y) "Left" else "Right"

        return FaultEvidenceOverlaySpec(
            faultId = faultId,
            title = title,
            isVisualOnly = false,
            lines = listOf(
                EvidenceLine(
                    start = NormPoint(rw.x.coerceIn(0.05, 0.95), higherY.coerceIn(0.05, 0.95)),
                    end = NormPoint(lw.x.coerceIn(0.05, 0.95), higherY.coerceIn(0.05, 0.95)),
                    role = EvidenceRole.TARGET_GREEN,
                    dashed = true
                ),
                EvidenceLine(rw.toNorm(), lw.toNorm(), EvidenceRole.MEASURED_RED, dashed = false)
            ),
            arrows = listOf(
                EvidenceArrow(
                    start = laggingWrist.toNorm(),
                    end = NormPoint(laggingWrist.x.coerceIn(0.05, 0.95), higherY.coerceIn(0.05, 0.95)),
                    role = EvidenceRole.TARGET_GREEN
                )
            ),
            markers = listOf(
                EvidenceMarker(lw.toNorm(), EvidenceRole.MEASURED_RED, tag = "L Hand"),
                EvidenceMarker(rw.toNorm(), EvidenceRole.MEASURED_RED, tag = "R Hand")
            ),
            labels = listOf(
                EvidenceLabel(
                    anchor = NormPoint(((lw.x + rw.x) * 0.5).coerceIn(0.15, 0.85), (higherY - 0.06).coerceIn(0.06, 0.90)),
                    text = "$laggingSide hand ${fmt1(abs(tiltCm))} cm low",
                    role = EvidenceRole.MEASURED_RED
                )
            )
        )
    }

    private fun Point2D.toNorm(): NormPoint = NormPoint(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))

    private fun fmt0(v: Double): String = v.roundToInt().toString()
    private fun fmt1(v: Double): String = ((v * 10.0).roundToInt() / 10.0).toString()
    private fun fmt2(v: Double): String = ((v * 100.0).roundToInt() / 100.0).toString()
    private fun signedFmt1(v: Double): String = if (v >= 0.0) "+${fmt1(v)}" else fmt1(v)
}
