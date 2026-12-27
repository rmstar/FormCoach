package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PointMeasurement2D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.state.PhaseTimestamps
import kotlin.math.abs
import kotlin.math.roundToInt

/** Color role of an annotation element: what you did (red), where you started (green dashed), neutral reference. */
enum class AnnotationRole { CURRENT, START, REFERENCE }

data class AnnotationSegment(
    val from: NormPoint,
    val to: NormPoint,
    val role: AnnotationRole,
    val dashed: Boolean = false,
    val arrowHead: Boolean = false
)

data class AnnotationText(
    val at: NormPoint,
    val text: String,
    val role: AnnotationRole
)

/**
 * One frame of an on-video form-issue annotation (OVL-5 / OVL-7), built from the lifter's own landmarks for the
 * frame being shown so it stays glued to the body while the clip plays. Numbers in [metricsText] are frozen at the
 * fault moment so they match what the rule measured. When the joints needed weren't clearly visible, nothing is
 * drawn and [hiddenReason] explains why (CUE-7: no guessed points, no invented targets).
 */
data class RepAnnotation(
    val faultId: String,
    val title: String,
    val cue: String?,
    val metricsText: String? = null,
    val segments: List<AnnotationSegment> = emptyList(),
    val texts: List<AnnotationText> = emptyList(),
    val atFaultMoment: Boolean = false,
    val hiddenReason: String? = null,
    val isVisualOnly: Boolean = false,
    /** One plain-English line explaining this drawing's colors (shown only when something is drawn). */
    val legend: String? = null
) {
    val hasDrawing: Boolean get() = hiddenReason == null && (segments.isNotEmpty() || texts.isNotEmpty())
}

object RepAnnotationBuilder {

    /** Faults with frame-synced geometry (reliable from a side view). Everything else gets title + cue only. */
    val DRAWN_FAULT_IDS: Set<String> = setOf("DL-7", "SQ-2", "DL-4", "DL-5", "DL-10", "OP-1", "SQ-1", "DL-9", "SQ-6")

    /** Drawings that compare heights / angles in the side-on (sagittal) plane: only trustworthy from a side view. */
    val SIDE_VIEW_ONLY_FAULT_IDS: Set<String> = setOf("DL-7", "SQ-2", "DL-4", "DL-5", "DL-10", "OP-1", "SQ-1")

    const val ANGLED_VIEW_REASON =
        "Filmed at an angle (not side-on), so this can't be drawn reliably. Film from the side, phone level with your hips, to see it."
    const val FRONT_VIEW_REASON =
        "Filmed from the front or back, so this can't be drawn. Film from the side to see it."

    /** DPT-4: shown in place of the depth drawing while the phone does not measure squat depth. */
    const val DEPTH_NOT_MEASURED_REASON = "The phone does not measure squat depth, so nothing is drawn for this."

    /** SQ-4 / CUE-7 (M_CUE2): shown in place of the heel drawing while the phone does not measure heels. */
    const val HEELS_NOT_MEASURED_REASON = "The phone does not measure heel lift, so nothing is drawn for this."

    /** SQ-6 / CUE-7 (M_CUE2): shown in place of the squat lockout drawing while the phone does not measure it. */
    const val LOCKOUT_NOT_MEASURED_REASON = "The phone does not measure squat top lockout, so nothing is drawn for this."

    /** SQ-11 / CUE-7 (M_CUE3, ADR 19): shown in place of the hip-shift drawing while the phone does not measure it. */
    const val HIP_SHIFT_NOT_MEASURED_REASON = "The phone does not measure squat hip shift, so nothing is drawn for this."

    const val LEGEND_HIPS_RISE = "Red = what you did • green dashed = where you started (at lift-off)."
    const val LEGEND_VERTICAL = "Red = your torso • light dashed line = straight up (vertical)."
    const val LEGEND_HORIZONTAL = "Red = your torso • light dashed line = flat (horizontal)."
    const val LEGEND_DEPTH = "Light dashed line = knee level • red arrow = how far your hip is from it."
    const val LEGEND_LOCKOUT = "Red = the joint that didn't fully straighten • light = straight enough."

    /**
     * The instant to show for an issue flagged only by the AI review (no rule moment): the same point in the rep the
     * matching rule would measure at, so the drawing shows what the lifter's joints did there.
     */
    fun defaultMomentForIssue(faultId: String, phases: PhaseTimestamps): Long = when (faultId.uppercase()) {
        "DL-7" -> phases.concentricStartMs + ((phases.midPointMs - phases.concentricStartMs) * 0.3).toLong()
        "SQ-2" -> phases.concentricStartMs + (phases.lockoutMs - phases.concentricStartMs) / 2
        "DL-9", "SQ-6", "DL-10", "OP-1" -> phases.lockoutMs
        "DL-4", "DL-5" -> phases.concentricStartMs
        else -> phases.bottomMs ?: phases.midPointMs
    }

    private const val TICK_HALF_WIDTH = 0.035
    private const val LIVE_WINDOW_PAD_MS = 300L

    fun cueFor(faultId: String, measuredValue: Double? = null): String? =
        CueLibrary.spokenBetweenRepCueFor(faultId, measuredValue)
            ?: CueLibrary.spokenTipFor(faultId, measuredValue)

    fun build(
        faultId: String,
        repFrames: List<PoseFrame>,
        phases: PhaseTimestamps,
        currentFrame: PoseFrame?,
        faultMomentMs: Long,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        measuredValue: Double? = null,
        thresholdUsed: Double? = null,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
    ): RepAnnotation {
        val id = faultId.uppercase()
        val base = RepAnnotation(
            faultId = id,
            title = FaultDisplayNames.directionalTitleFor(id, measuredValue),
            cue = cueFor(id, measuredValue),
            isVisualOnly = id in RulesEngine.VISUAL_ONLY_FAULT_IDS
        )
        if (id !in DRAWN_FAULT_IDS || repFrames.isEmpty()) return base
        // DPT-4 / M_CUE2: while the phone does not measure squat depth or top lockout, nothing is drawn from its
        // pose reading. Issues from the AI review (or an older build) keep their title and cue.
        if (id == SquatDepthNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatDepth) {
            return base.copy(hiddenReason = DEPTH_NOT_MEASURED_REASON)
        }
        if (id == SquatLockoutNotMeasured.FAULT_ID && !thresholds.phoneMeasuresSquatLockout) {
            return base.copy(hiddenReason = LOCKOUT_NOT_MEASURED_REASON)
        }
        // Same camera-angle routing as the rules: side-on comparisons are never drawn from angled / front views
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR) return base.copy(hiddenReason = FRONT_VIEW_REASON)
        if (cameraViewAngle == CameraViewAngle.OBLIQUE && id in SIDE_VIEW_ONLY_FAULT_IDS) {
            return base.copy(hiddenReason = ANGLED_VIEW_REASON)
        }
        val momentWindowMs = (thresholds.ovlAnnotationMomentWindowSec * 1000.0).toLong()
        val atMoment = currentFrame != null && abs(currentFrame.timestampMs - faultMomentMs) <= momentWindowMs
        return when (id) {
            "DL-7", "SQ-2" -> hipsRiseEarly(base, repFrames, phases, currentFrame, faultMomentMs, atMoment, nearSide, scalePxPerCm, thresholds)
            "DL-4", "DL-5" -> setupBackAngle(base, repFrames, phases, currentFrame, faultMomentMs, nearSide, thresholds, measuredValue, thresholdUsed)
            "DL-10", "OP-1" -> leanBack(base, repFrames, currentFrame, faultMomentMs, atMoment, nearSide, thresholds, measuredValue, thresholdUsed)
            "DL-9", "SQ-6" -> lockout(base, repFrames, currentFrame, faultMomentMs, atMoment, nearSide, thresholds, measuredValue, thresholdUsed)
            else -> squatDepth(base, repFrames, phases, currentFrame, faultMomentMs, atMoment, nearSide, scalePxPerCm, thresholds, measuredValue, thresholdUsed)
        }
    }

    private fun frameNear(frames: List<PoseFrame>, ms: Long): PoseFrame? =
        frames.minByOrNull { abs(it.timestampMs - ms) }?.takeIf { abs(it.timestampMs - ms) <= 400L }

    private fun hip(f: PoseFrame, side: BodySide, t: ThresholdConfig): PointMeasurement2D? =
        Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(side), SideLandmarkIndices.hip(side.opposite()), t)

    private fun shoulder(f: PoseFrame, side: BodySide, t: ThresholdConfig): PointMeasurement2D? =
        Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(side), SideLandmarkIndices.shoulder(side.opposite()), t)

    private fun knee(f: PoseFrame, side: BodySide, t: ThresholdConfig): PointMeasurement2D? =
        Geometry.effectiveJoint2D(f, SideLandmarkIndices.knee(side), SideLandmarkIndices.knee(side.opposite()), t)

    private fun ankle(f: PoseFrame, side: BodySide, t: ThresholdConfig): PointMeasurement2D? =
        Geometry.effectiveJoint2D(f, SideLandmarkIndices.ankle(side), SideLandmarkIndices.ankle(side.opposite()), t)

    private fun PointMeasurement2D.norm() = NormPoint(normalizedPoint.x, normalizedPoint.y)

    private fun fmtSigned(v: Double): String {
        val r = v.roundToInt()
        return if (r >= 0) "+$r" else "$r"
    }

    /** DL-7 / SQ-2: hips rising faster than the shoulders off the floor / out of the hole. */
    private fun hipsRiseEarly(
        base: RepAnnotation,
        frames: List<PoseFrame>,
        phases: PhaseTimestamps,
        current: PoseFrame?,
        momentMs: Long,
        atMoment: Boolean,
        side: BodySide,
        scale: Double,
        t: ThresholdConfig
    ): RepAnnotation {
        val ref = frameNear(frames, phases.concentricStartMs)
        val mom = frameNear(frames, momentMs)
        val refHip = ref?.let { hip(it, side, t) }
        val refSh = ref?.let { shoulder(it, side, t) }
        val momHip = mom?.let { hip(it, side, t) }
        val momSh = mom?.let { shoulder(it, side, t) }
        if (refHip == null || refSh == null || momHip == null || momSh == null || scale <= 0.1) {
            return base.copy(hiddenReason = "Couldn't see your hips and shoulders clearly in this rep, so nothing is drawn.")
        }
        val hipRiseCm = (refHip.pointPx.y - momHip.pointPx.y) / scale
        val shRiseCm = (refSh.pointPx.y - momSh.pointPx.y) / scale
        val backStart = Geometry.backAngle(ref, side, t)?.degrees
        val backMom = Geometry.backAngle(mom, side, t)?.degrees
        val metrics = buildString {
            append("Hips ${fmtSigned(hipRiseCm)} cm · Shoulders ${fmtSigned(shRiseCm)} cm")
            if (backStart != null && backMom != null) append(" · Back ${backStart.roundToInt()}°→${backMom.roundToInt()}°")
        }
        val segments = mutableListOf<AnnotationSegment>()
        val texts = mutableListOf<AnnotationText>()
        // Where you started: dashed torso + height ticks at lift-off
        segments += AnnotationSegment(refHip.norm(), refSh.norm(), AnnotationRole.START, dashed = true)
        for (p in listOf(refHip.norm(), refSh.norm())) {
            segments += AnnotationSegment(
                NormPoint(p.x - TICK_HALF_WIDTH, p.y),
                NormPoint(p.x + TICK_HALF_WIDTH, p.y),
                AnnotationRole.START
            )
        }
        val liveEnd = maxOf(phases.midPointMs, momentMs) + LIVE_WINDOW_PAD_MS
        val curHip = current?.let { hip(it, side, t) }
        val curSh = current?.let { shoulder(it, side, t) }
        // Rise arrows only during the pull / drive (before lift-off there is no rise to show)
        val inLiveWindow = current != null && current.timestampMs in phases.concentricStartMs..liveEnd
        if (inLiveWindow && curHip != null && curSh != null) {
            val liveHipCm = (refHip.pointPx.y - curHip.pointPx.y) / scale
            val liveShCm = (refSh.pointPx.y - curSh.pointPx.y) / scale
            // Rise arrows: how far hips vs shoulders have come up since lift-off
            segments += AnnotationSegment(
                NormPoint(curHip.normalizedPoint.x, refHip.normalizedPoint.y), curHip.norm(), AnnotationRole.CURRENT, arrowHead = true
            )
            segments += AnnotationSegment(
                NormPoint(curSh.normalizedPoint.x, refSh.normalizedPoint.y), curSh.norm(), AnnotationRole.REFERENCE, arrowHead = true
            )
            texts += AnnotationText(NormPoint(curHip.normalizedPoint.x + 0.02, curHip.normalizedPoint.y + 0.03), "Hips ${fmtSigned(liveHipCm)} cm", AnnotationRole.CURRENT)
            texts += AnnotationText(NormPoint(curSh.normalizedPoint.x + 0.02, curSh.normalizedPoint.y - 0.03), "Shoulders ${fmtSigned(liveShCm)} cm", AnnotationRole.REFERENCE)
            if (atMoment) {
                // At the fault moment: your torso now (red) vs your starting back angle moved to your hip (green dashed)
                segments += AnnotationSegment(curHip.norm(), curSh.norm(), AnnotationRole.CURRENT)
                val dx = refSh.normalizedPoint.x - refHip.normalizedPoint.x
                val dy = refSh.normalizedPoint.y - refHip.normalizedPoint.y
                segments += AnnotationSegment(
                    curHip.norm(),
                    NormPoint(curHip.normalizedPoint.x + dx, curHip.normalizedPoint.y + dy),
                    AnnotationRole.START,
                    dashed = true
                )
            }
        }
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment, legend = LEGEND_HIPS_RISE)
    }

    /** DL-4 / DL-5: back angle at setup vs the acceptable range, read against horizontal (0° flat, 90° upright). */
    private fun setupBackAngle(
        base: RepAnnotation,
        frames: List<PoseFrame>,
        phases: PhaseTimestamps,
        current: PoseFrame?,
        momentMs: Long,
        side: BodySide,
        t: ThresholdConfig,
        measured: Double?,
        threshold: Double?
    ): RepAnnotation {
        val mom = frameNear(frames, momentMs)
        val momHip = mom?.let { hip(it, side, t) }
        val momSh = mom?.let { shoulder(it, side, t) }
        if (momHip == null || momSh == null) {
            return base.copy(hiddenReason = "Couldn't see your hips and shoulders clearly at the start, so nothing is drawn.")
        }
        val backDeg = measured ?: Geometry.backAngle(mom, side, t)?.degrees
        val limitText = when {
            threshold == null -> ""
            base.faultId == "DL-4" -> " (aim for at least ${threshold.roundToInt()}°)"
            else -> " (aim for at most ${threshold.roundToInt()}°)"
        }
        val metrics = backDeg?.let { "Back angle ${it.roundToInt()}° at the start$limitText" }
        val segments = mutableListOf<AnnotationSegment>()
        val texts = mutableListOf<AnnotationText>()
        val inSetup = current != null && current.timestampMs <= phases.concentricStartMs + LIVE_WINDOW_PAD_MS
        val curHip = current?.let { hip(it, side, t) }
        val curSh = current?.let { shoulder(it, side, t) }
        if (inSetup && curHip != null && curSh != null) {
            val torsoLen = kotlin.math.hypot(
                curSh.normalizedPoint.x - curHip.normalizedPoint.x,
                curSh.normalizedPoint.y - curHip.normalizedPoint.y
            )
            val dirX = if (curSh.normalizedPoint.x >= curHip.normalizedPoint.x) 1.0 else -1.0
            val refEndX = (curHip.normalizedPoint.x + dirX * torsoLen).coerceIn(0.02, 0.98)
            segments += AnnotationSegment(curHip.norm(), NormPoint(refEndX, curHip.normalizedPoint.y), AnnotationRole.REFERENCE, dashed = true)
            segments += AnnotationSegment(curHip.norm(), curSh.norm(), AnnotationRole.CURRENT)
            Geometry.backAngle(current, side, t)?.degrees?.let { live ->
                texts += AnnotationText(NormPoint(curHip.normalizedPoint.x + 0.02, curHip.normalizedPoint.y - 0.02), "Back ${live.roundToInt()}°", AnnotationRole.CURRENT)
            }
        }
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = inSetup, legend = LEGEND_HORIZONTAL)
    }

    /** DL-10 / OP-1: leaning back past vertical at lockout / during the press. */
    private fun leanBack(
        base: RepAnnotation,
        frames: List<PoseFrame>,
        current: PoseFrame?,
        momentMs: Long,
        atMoment: Boolean,
        side: BodySide,
        t: ThresholdConfig,
        measured: Double?,
        threshold: Double?
    ): RepAnnotation {
        val mom = frameNear(frames, momentMs)
        if (mom == null || hip(mom, side, t) == null || shoulder(mom, side, t) == null) {
            return base.copy(hiddenReason = "Couldn't see your hips and shoulders clearly at the top, so nothing is drawn.")
        }
        val leanDeg = measured ?: Geometry.trunkInclination(mom, side, t)?.degrees?.let { -it }
        val metrics = leanDeg?.let { lean ->
            "Leaned back ${lean.roundToInt()}° past vertical" + (threshold?.let { " (limit ${it.roundToInt()}°)" } ?: "")
        }
        val segments = mutableListOf<AnnotationSegment>()
        val texts = mutableListOf<AnnotationText>()
        val near = current != null && abs(current.timestampMs - momentMs) <= 2 * LIVE_WINDOW_PAD_MS
        val curHip = current?.let { hip(it, side, t) }
        val curSh = current?.let { shoulder(it, side, t) }
        if (near && curHip != null && curSh != null) {
            val torsoLen = kotlin.math.hypot(
                curSh.normalizedPoint.x - curHip.normalizedPoint.x,
                curSh.normalizedPoint.y - curHip.normalizedPoint.y
            )
            segments += AnnotationSegment(curHip.norm(), NormPoint(curHip.normalizedPoint.x, curHip.normalizedPoint.y - torsoLen), AnnotationRole.REFERENCE, dashed = true)
            segments += AnnotationSegment(curHip.norm(), curSh.norm(), AnnotationRole.CURRENT)
            Geometry.trunkInclination(current, side, t)?.degrees?.let { inc ->
                if (inc < 0.0) {
                    texts += AnnotationText(NormPoint(curSh.normalizedPoint.x + 0.02, curSh.normalizedPoint.y), "Back ${(-inc).roundToInt()}°", AnnotationRole.CURRENT)
                }
            }
        }
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment, legend = LEGEND_VERTICAL)
    }

    /** DL-9 / SQ-6: not fully standing at the top — hip and knee angles at the top frame (PRD OVL-7 lockout overlay). */
    private fun lockout(
        base: RepAnnotation,
        frames: List<PoseFrame>,
        current: PoseFrame?,
        momentMs: Long,
        atMoment: Boolean,
        side: BodySide,
        t: ThresholdConfig,
        measured: Double?,
        threshold: Double?
    ): RepAnnotation {
        val mom = frameNear(frames, momentMs)
        if (mom == null || shoulder(mom, side, t) == null || hip(mom, side, t) == null || knee(mom, side, t) == null ||
            ankle(mom, side, t) == null
        ) {
            return base.copy(hiddenReason = "Couldn't see your hips, knees and ankles clearly at the top, so nothing is drawn.")
        }
        val limit = threshold ?: if (base.faultId == "DL-9") t.dl9MinLockoutAngleDeg else t.sq6MinLockoutAngleDeg
        val metrics = measured?.let {
            "Straightest at the top: ${it.roundToInt()}° (standing tall = ${limit.roundToInt()}°+)"
        }
        val segments = mutableListOf<AnnotationSegment>()
        val texts = mutableListOf<AnnotationText>()
        val near = current != null && abs(current.timestampMs - momentMs) <= 2 * LIVE_WINDOW_PAD_MS
        val curSh = current?.let { shoulder(it, side, t) }
        val curHip = current?.let { hip(it, side, t) }
        val curKnee = current?.let { knee(it, side, t) }
        val curAnkle = current?.let { ankle(it, side, t) }
        if (near && curSh != null && curHip != null && curKnee != null && curAnkle != null) {
            val hipDeg = Geometry.hipAngle(current, side, t)?.degrees
            val kneeDeg = Geometry.kneeAngle(current, side, t)?.degrees
            val hipRole = if (hipDeg != null && hipDeg < limit) AnnotationRole.CURRENT else AnnotationRole.REFERENCE
            val kneeRole = if (kneeDeg != null && kneeDeg < limit) AnnotationRole.CURRENT else AnnotationRole.REFERENCE
            segments += AnnotationSegment(curSh.norm(), curHip.norm(), hipRole)
            segments += AnnotationSegment(curHip.norm(), curKnee.norm(), if (hipRole == AnnotationRole.CURRENT || kneeRole == AnnotationRole.CURRENT) AnnotationRole.CURRENT else AnnotationRole.REFERENCE)
            segments += AnnotationSegment(curKnee.norm(), curAnkle.norm(), kneeRole)
            hipDeg?.let { texts += AnnotationText(NormPoint(curHip.normalizedPoint.x + 0.025, curHip.normalizedPoint.y), "Hip ${it.roundToInt()}°", hipRole) }
            kneeDeg?.let { texts += AnnotationText(NormPoint(curKnee.normalizedPoint.x + 0.025, curKnee.normalizedPoint.y), "Knee ${it.roundToInt()}°", kneeRole) }
        }
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment, legend = LEGEND_LOCKOUT)
    }

    /** SQ-1: hip vs knee height at the bottom (2D estimate; the number comes from the rule). */
    private fun squatDepth(
        base: RepAnnotation,
        frames: List<PoseFrame>,
        phases: PhaseTimestamps,
        current: PoseFrame?,
        momentMs: Long,
        atMoment: Boolean,
        side: BodySide,
        scale: Double,
        t: ThresholdConfig,
        measured: Double?,
        threshold: Double?
    ): RepAnnotation {
        val mom = frameNear(frames, momentMs)
        if (mom == null || hip(mom, side, t) == null || knee(mom, side, t) == null) {
            return base.copy(hiddenReason = "Couldn't see your hip and knee clearly at the bottom, so nothing is drawn.")
        }
        val depthCm = measured ?: Geometry.squatHipBelowKneeCm(mom, side, scale, t)
        val metrics = depthCm?.let { d ->
            val where = if (d < 0) "about ${(-d).roundToInt()} cm above" else "only ${d.roundToInt()} cm below"
            val need = threshold?.let { thr -> if (thr > 0) " (needs ${thr.roundToInt()} cm below)" else " (needs knee level)" } ?: ""
            "Hip $where knee level at the bottom$need — estimate"
        }
        val segments = mutableListOf<AnnotationSegment>()
        val texts = mutableListOf<AnnotationText>()
        val bottom = phases.bottomMs ?: momentMs
        val near = current != null && abs(current.timestampMs - bottom) <= 2 * LIVE_WINDOW_PAD_MS
        val curHip = current?.let { hip(it, side, t) }
        val curKnee = current?.let { knee(it, side, t) }
        if (near && curHip != null && curKnee != null) {
            val ky = curKnee.normalizedPoint.y
            segments += AnnotationSegment(NormPoint(curKnee.normalizedPoint.x - 0.12, ky), NormPoint(curKnee.normalizedPoint.x + 0.12, ky), AnnotationRole.REFERENCE, dashed = true)
            segments += AnnotationSegment(NormPoint(curHip.normalizedPoint.x, curHip.normalizedPoint.y), NormPoint(curHip.normalizedPoint.x, ky), AnnotationRole.CURRENT, arrowHead = true)
            texts += AnnotationText(NormPoint(curKnee.normalizedPoint.x + 0.13, ky), "Knee level", AnnotationRole.REFERENCE)
        }
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment, legend = LEGEND_DEPTH)
    }

    /** "Rep 3" / "Reps 3, 5" label for issue chips and markers. */
    fun repsLabel(reps: List<Int>): String = when {
        reps.isEmpty() -> ""
        reps.size == 1 -> "Rep ${reps.first()}"
        else -> "Reps " + reps.sorted().joinToString(", ")
    }
}
