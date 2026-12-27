package com.example.formcoach.core.live

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingStatus
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackedPart

/** FRM-9 / TRK-6: why the live form cues are off for a set. */
enum class FormCuesOffCause {
    /** A part of the body the form checks need (FRM-1) is at the edge of the picture or outside it. */
    AT_EDGE,

    /** The body is inside the picture, but a part the form checks need is hidden. */
    PARTS_HIDDEN,

    /** The whole body is in the picture, from a camera view the lift's form checks cannot use. */
    VIEW
}

/** FRM-9: whether the live form cues run for a set, judged from one frame or from several ([FormCueGate.combine]). */
data class FormCueGateResult(
    val cuesOn: Boolean,
    val viewAngle: CameraViewAngle,
    /** The note for the debrief: why cues were off, or which checks were skipped from this view; null for none. */
    val debriefNote: String?,
    val offCause: FormCuesOffCause? = null,
    /** With [FormCuesOffCause.PARTS_HIDDEN]: the hidden parts, worst first. */
    val hiddenParts: List<TrackedPart> = emptyList(),
    /** Nobody was tracked in the frame this was judged from, so it says nothing about the picture. */
    val noLifter: Boolean = false
)

/**
 * FRM-9: the gate on the live form cues. Counting does not depend on it.
 *
 * Form cues run when the whole body is in the picture (FRM-1) and the camera view is one the lift's checks can
 * use: the side view (FRM-2), the front or back for squat, press and bench (with the side-view checks skipped),
 * and the pure side for bench. The distance and camera-height items of the camera checklist (FRM-3, FRM-4) are
 * not part of it (owner decision 2026-12-14): on the owner's saved sets the live count was right as often with
 * them failing as with them passing.
 *
 * When the gate is closed the result says why (TRK-6), so the coach can tell the lifter what to change.
 */
object FormCueGate {

    fun evaluate(
        frame: PoseFrame,
        framing: FramingStatus,
        liftType: LiftType,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): FormCueGateResult {
        val view = framing.viewAngle
        if (!framing.fullBodyVisible) {
            if (frame.numPosesDetected < 1) {
                return FormCueGateResult(
                    cuesOn = false,
                    viewAngle = view,
                    debriefNote = LiveCheckNotes.NOT_IN_PICTURE,
                    offCause = FormCuesOffCause.PARTS_HIDDEN,
                    hiddenParts = partsOf(FramingEvaluator.requiredBodyLandmarks(liftType, nearSide)),
                    noLifter = true
                )
            }
            val problems = FramingEvaluator.bodyVisibilityProblems(frame, liftType, nearSide, thresholds)
            // A part outside the picture is usually reported as hard to see as well; the edge is the cause.
            return if (problems.atEdge.isNotEmpty()) {
                FormCueGateResult(false, view, LiveCheckNotes.NOT_IN_PICTURE, FormCuesOffCause.AT_EDGE)
            } else {
                FormCueGateResult(
                    cuesOn = false,
                    viewAngle = view,
                    debriefNote = LiveCheckNotes.NOT_IN_PICTURE,
                    offCause = FormCuesOffCause.PARTS_HIDDEN,
                    hiddenParts = partsOf(problems.hidden)
                )
            }
        }
        return when {
            framing.sideViewDetected -> FormCueGateResult(true, view, null)
            liftType == LiftType.BACK_SQUAT && view == CameraViewAngle.FRONT_REAR ->
                FormCueGateResult(
                    true,
                    view,
                    LiveCheckNotes.squatFrontRear(
                        phoneMeasuresSquatDepth = thresholds.phoneMeasuresSquatDepth,
                        phoneMeasuresSquatHipShift = thresholds.phoneMeasuresSquatHipShift
                    )
                )
            liftType == LiftType.OVERHEAD_PRESS && view == CameraViewAngle.FRONT_REAR ->
                FormCueGateResult(true, view, LiveCheckNotes.PRESS_FRONT_REAR)
            liftType == LiftType.BENCH_PRESS && view == CameraViewAngle.FRONT_REAR ->
                FormCueGateResult(true, view, LiveCheckNotes.BENCH_HEAD_FOOT)
            liftType == LiftType.BENCH_PRESS && view == CameraViewAngle.SIDE ->
                FormCueGateResult(true, view, null)
            else -> FormCueGateResult(false, view, LiveCheckNotes.SIDE_VIEW_CUES_OFF, FormCuesOffCause.VIEW)
        }
    }

    /**
     * The gate over several frames of one setup, oldest first: closed when more than half of the frames that
     * show the lifter close it. One bad frame at the moment the start position is found therefore does not decide
     * the set. The cause, view and hidden parts are those most of the deciding frames agree on.
     */
    fun combine(results: List<FormCueGateResult>): FormCueGateResult {
        require(results.isNotEmpty()) { "combine needs at least one result" }
        val judged = results.filter { !it.noLifter }.ifEmpty { return results.last() }
        val closed = judged.filter { !it.cuesOn }
        if (closed.size * 2 <= judged.size) {
            val open = judged.filter { it.cuesOn }
            return mostCommon(open) { it.viewAngle to it.debriefNote }
        }
        // Ties go to the cause the lifter can fix most simply: the edge, then a hidden part, then the view.
        val cause = closed.groupingBy { it.offCause }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<FormCuesOffCause?, Int>> { it.value }.thenBy { it.key?.ordinal ?: Int.MAX_VALUE })
            .first().key
        val ofCause = closed.filter { it.offCause == cause }
        val representative = mostCommon(ofCause) { it.viewAngle to it.debriefNote }
        if (cause != FormCuesOffCause.PARTS_HIDDEN) return representative.copy(hiddenParts = emptyList())
        val counts = ofCause.flatMap { it.hiddenParts.distinct() }.groupingBy { it }.eachCount()
        val oftenHidden = counts.filterValues { it * 2 >= ofCause.size }.entries
            .sortedWith(compareByDescending<Map.Entry<TrackedPart, Int>> { it.value }.thenBy { it.key.ordinal })
            .map { it.key }
        return representative.copy(hiddenParts = oftenHidden.ifEmpty { ofCause.last().hiddenParts })
    }

    private fun <K> mostCommon(results: List<FormCueGateResult>, key: (FormCueGateResult) -> K): FormCueGateResult {
        val winner = results.groupingBy(key).eachCount().maxByOrNull { it.value }!!.key
        return results.last { key(it) == winner }
    }

    private fun partsOf(landmarks: List<com.example.formcoach.core.pose.LandmarkIndex>): List<TrackedPart> =
        landmarks.mapNotNull { TrackedPart.forLandmark(it) }.distinct()

    /** CUE-7 / FRM-9 (M_CUE2): logged when a rep's live form cue is suppressed because pose coverage dropped too low. */
    const val LOW_REP_POSE_VISIBILITY_REASON = "low_rep_pose_visibility"

    /**
     * CUE-7 / FRM-9 (M_CUE2): share of raw camera frames inside `[startMs, endMs]` in which a pose was detected.
     * Uses the raw recorded stream (not `rep.frames`, which drops `numPosesDetected == 0` frames). Returns `1.0`
     * when no frames fall in the window so callers never divide by zero.
     */
    fun poseSeenFractionInWindow(
        frames: List<PoseFrame>,
        startMs: Long,
        endMs: Long
    ): Double {
        var total = 0
        var seen = 0
        for (f in frames) {
            if (f.timestampMs in startMs..endMs) {
                total += 1
                if (f.numPosesDetected > 0) seen += 1
            }
        }
        return if (total == 0) 1.0 else seen.toDouble() / total.toDouble()
    }
}
