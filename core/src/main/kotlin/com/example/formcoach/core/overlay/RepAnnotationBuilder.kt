package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PointMeasurement2D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RulesEngine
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
    val isVisualOnly: Boolean = false
) {
    val hasDrawing: Boolean get() = hiddenReason == null && (segments.isNotEmpty() || texts.isNotEmpty())
}

object RepAnnotationBuilder {

    /** Faults with frame-synced geometry (reliable from a side view). Everything else gets title + cue only. */
    val DRAWN_FAULT_IDS: Set<String> = setOf("DL-7", "SQ-2", "DL-4", "DL-5", "DL-10", "OP-1", "SQ-1")

    private const val TICK_HALF_WIDTH = 0.035
    private const val LIVE_WINDOW_PAD_MS = 300L

    fun cueFor(faultId: String): String? =
        CueLibrary.entryFor(faultId.uppercase())?.let { it.betweenRepCue ?: it.liveCue ?: it.tip }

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
        thresholdUsed: Double? = null
    ): RepAnnotation {
        val id = faultId.uppercase()
        val base = RepAnnotation(
            faultId = id,
            title = FaultDisplayNames.directionalTitleFor(id),
            cue = cueFor(id),
            isVisualOnly = id in RulesEngine.VISUAL_ONLY_FAULT_IDS
        )
        if (id !in DRAWN_FAULT_IDS || repFrames.isEmpty()) return base
        val momentWindowMs = (thresholds.ovlAnnotationMomentWindowSec * 1000.0).toLong()
        val atMoment = currentFrame != null && abs(currentFrame.timestampMs - faultMomentMs) <= momentWindowMs
        return when (id) {
            "DL-7", "SQ-2" -> hipsRiseEarly(base, repFrames, phases, currentFrame, faultMomentMs, atMoment, nearSide, scalePxPerCm, thresholds)
            "DL-4", "DL-5" -> setupBackAngle(base, repFrames, phases, currentFrame, faultMomentMs, nearSide, thresholds, measuredValue, thresholdUsed)
            "DL-10", "OP-1" -> leanBack(base, repFrames, currentFrame, faultMomentMs, atMoment, nearSide, thresholds, measuredValue, thresholdUsed)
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
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment)
    }

    /** DL-4 / DL-5: back angle at setup vs the acceptable range, read against vertical. */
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
            segments += AnnotationSegment(curHip.norm(), NormPoint(curHip.normalizedPoint.x, curHip.normalizedPoint.y - torsoLen), AnnotationRole.REFERENCE, dashed = true)
            segments += AnnotationSegment(curHip.norm(), curSh.norm(), AnnotationRole.CURRENT)
            Geometry.backAngle(current, side, t)?.degrees?.let { live ->
                texts += AnnotationText(NormPoint(curHip.normalizedPoint.x + 0.02, curHip.normalizedPoint.y - 0.02), "Back ${live.roundToInt()}°", AnnotationRole.CURRENT)
            }
        }
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = inSetup)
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
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment)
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
        return base.copy(metricsText = metrics, segments = segments, texts = texts, atFaultMoment = atMoment)
    }

    /** "Rep 3" / "Reps 3, 5" label for issue chips and markers. */
    fun repsLabel(reps: List<Int>): String = when {
        reps.isEmpty() -> ""
        reps.size == 1 -> "Rep ${reps.first()}"
        else -> "Reps " + reps.sorted().joinToString(", ")
    }
}
