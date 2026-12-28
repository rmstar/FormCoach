package com.example.formcoach.core.live

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueArbiter
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.cues.LiveCueViewHolds
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.RecordedLandmarkFrame
import com.example.formcoach.core.overlay.CorrectedPoseGhostCalculator
import com.example.formcoach.core.overlay.CorrectedPoseGhostSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.FramingStatus
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.NearSideSelector
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.state.SetState
import com.example.formcoach.core.state.StateMachineSnapshot
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

/**
 * PRD Sections 4.1 (L1 Live Loop), 5.2 (FRM-1..9), 6 (SEG-1..7), 7 (DL-1..13, SQ, BP, OP),
 * 8 (CUE-1..11), and 10 (OVL-1, OVL-8):
 *
 * Frame-by-frame pure-Kotlin live coaching engine consumed identically by `CameraXFrameSource`
 * and `FileFrameSource` (TEST-1).
 */
@Serializable
data class LiveSpokenUtterance(
    val text: String,
    val eventOrFaultId: String,
    val frameTimestampMs: Long
)

@Serializable
data class LiveRepSummaryCard(
    val repNumber: Int,
    val counted: Boolean,
    val isFailedRep: Boolean,
    val romCm: Double,
    val meanConcentricVelocityMpS: Double,
    val peakConcentricVelocityMpS: Double,
    val eccentricDurationSec: Double,
    val concentricDurationSec: Double,
    val faultIds: List<String>,
    val cueText: String?
)

@Serializable
data class LiveFrameOutcome(
    val rawFrame: PoseFrame,
    val smoothedFrame: PoseFrame,
    val framingStatus: FramingStatus,
    val nearSide: BodySide,
    val scalePxPerCm: Double,
    val stateSnapshot: StateMachineSnapshot,
    val manualCountdownRemainingSec: Double?,
    val shouldStartRecording: Boolean,
    val shouldStopRecording: Boolean,
    val utterancesToSpeak: List<LiveSpokenUtterance>,
    val lastDisplayedCueText: String?,
    val lowConfidenceActive: Boolean,
    val sideViewChecksDisabled: Boolean,
    val setupGhostSpec: CorrectedPoseGhostSpec?,
    val latestRepCards: List<LiveRepSummaryCard>,
    val poseFps: Double,
    /** TRK-6 / TRK-7: set on the frame the coach tells the lifter it cannot coach as usual; shown on screen. */
    val notice: LiveNotice? = null
)

@Serializable
data class LiveCompletedSetSummary(
    val liftType: LiftType,
    val variant: LiftVariant,
    val nearSide: BodySide,
    val scalePxPerCm: Double,
    val profileHeightCm: Double,
    val framingDegradedNote: String?,
    val sideViewChecksDisabled: Boolean,
    val recordedFrames: List<RecordedLandmarkFrame>,
    val stateSnapshot: StateMachineSnapshot,
    val ruleEvaluation: SetRuleEvaluation,
    val cueLogs: List<CueLogEntry>,
    val repCards: List<LiveRepSummaryCard>,
    /** TRK-6: the whole sentence of the counting-only notice this set was given; null when it got none. */
    val countingOnlyNotice: String? = null
) {
    fun toLandmarkStreamFile(recordingFps: Int = 30): LandmarkStreamFile = LandmarkStreamFile(
        liftType = liftType,
        variant = variant,
        nearSide = nearSide,
        scalePxPerCm = scalePxPerCm,
        profileHeightCm = profileHeightCm,
        recordingFps = recordingFps,
        frames = recordedFrames
    )
}

class LiveCoachingSession(
    val liftType: LiftType,
    val variant: LiftVariant = defaultVariant(liftType),
    val cueTimingMode: CueTimingMode = CueTimingMode.MODE_A,
    val positiveReinforcementEnabled: Boolean = true,
    val countRepsAloud: Boolean = false,
    val profileHeightCm: Double = 175.0,
    initialScalePxPerCm: Double? = null,
    val baseline: PersonalBaseline? = null,
    val squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
    val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    /**
     * SEG-1: true makes the coach wait for the whole camera checklist before it looks for the start position
     * (auto-arm). The app passes false: its frames reach the coach only after Start or "Coach, start", and a
     * manual Start starts the coach by the rule the phone uses after the set (owner decision 2026-12-14).
     */
    requireGreenFramingForAutoArm: Boolean = true,
    /**
     * TRK-6: the counting-only notice of the lifter's previous set, when that set was a short while ago (the app
     * decides, frmShortNoticeWindowMin). The same notice on this set is said in its short form.
     */
    val previousCountingOnlyNotice: String? = null,
    /**
     * SEG-8: under Deadlift, standing with the bar is a start position too, and a set done from there (an RDL) is
     * counted when the lifter is back at the top. Such a set is counted only: no form cue, and nothing is said
     * about it (owner decisions 2026-12-14 and 2026-12-15).
     */
    countDeadliftFromTop: Boolean = true,
    /** CUE-12 (M_FB1): fault IDs muted from spoken live cues via recent thumbs-down feedback on this lift. */
    val mutedFaultIds: Set<String> = emptySet()
) {
    private val smoother = PoseFrameSmoother(thresholds)
    private val anchorJumpFilter = PoseGlitchFilter.AnchorJumpFilter(thresholds)
    private val cueArbiter = CueArbiter(
        cueTimingMode = cueTimingMode,
        positiveReinforcementEnabled = positiveReinforcementEnabled,
        thresholds = thresholds,
        mutedFaultIds = mutedFaultIds
    )

    private var nearSide: BodySide = BodySide.LEFT
    private var scalePxPerCm: Double = initialScalePxPerCm ?: 3.5
    private val hasExplicitScaleOverride: Boolean = initialScalePxPerCm != null

    private val stateMachine = LiftStateMachine(
        liftType = liftType,
        nearSide = nearSide,
        scalePxPerCm = scalePxPerCm,
        profileHeightCm = profileHeightCm,
        calibratedRomCm = baseline?.romCm,
        thresholds = thresholds,
        requireGreenFramingToArm = requireGreenFramingForAutoArm,
        deadliftFromTopEnabled = countDeadliftFromTop
    )

    private val recordedFrames = mutableListOf<RecordedLandmarkFrame>()
    private val recentSmoothedWindow = ArrayDeque<PoseFrame>()
    private val liveSetupWindow = ArrayDeque<PoseFrame>()
    private val currentEccentricFrames = mutableListOf<PoseFrame>()
    private var eccentricCueEvaluatedForCurrentRep: Boolean = false

    private var framingGreenSinceMs: Long? = null
    private var framingReadyAnnounced: Boolean = false

    private var manualCountdownTargetArmMs: Long? = null
    private var recordingStartedEmitted: Boolean = false
    private var recordingStoppedEmitted: Boolean = false

    var sideViewChecksDisabled: Boolean = false
        private set
    var framingDegradedNote: String? = null
        private set
    var activeCameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
        private set

    // FRM-9: the form-cue gate, decided over the first moments of the setup (see updateFormCueGate)
    private var formCueGate: FormCueGateResult? = null
    private val setupGateWindow = ArrayDeque<Pair<Long, FormCueGateResult>>()
    private var setupEnteredMs: Long? = null
    private var formCueGateDecided: Boolean = false
    private var formCueGateFrozen: Boolean = false
    private var pictureRightSinceMs: Long? = null

    /** True once the coach has found the start position (or the first rep) at least once. */
    private var setEverStarted: Boolean = false

    // SEG-8: the set is being counted from the top (an RDL)
    private var wasCountingFromTop: Boolean = false
    private var countedFromTopLogged: Boolean = false

    /**
     * SEG-8 / FRM-9: during a descent from the top, what the form-cue gate makes of the pictures of the first
     * frmFormCueGateSettleSec after the lifter reached the bar and held still there. Used if the bar turns out to
     * rest on the floor: the picture is then judged as it would have been had the lifter been found at the bar.
     */
    private val gateSeenAtTheBar = ArrayDeque<FormCueGateResult>()

    /**
     * TRK-4: true when the first-rep check stays silent on this set: the set has been, or is about to be, told it
     * is counting only (TRK-6), or it is counted from the top (SEG-8), where nothing is said but the count.
     */
    val firstRepCheckSilent: Boolean
        get() = countingOnlyNoticeGivenOrDue || stateMachine.countsFromTop

    /** SEG-8: true while the set is being counted from the top (an RDL): counting only, no form cues. */
    val countingFromTop: Boolean
        get() = stateMachine.countsFromTop

    /** SEG-8: true while the lifter stands at the top of a deadlift with no rep under way. */
    val atDeadliftTop: Boolean
        get() = stateMachine.isAtDeadliftTop

    // TRK-6 / TRK-7: the spoken notices
    private var firstFrameMs: Long? = null
    private var lastSpeechStartMs: Long = 0L
    private var countingOnlyNoticeDone: Boolean = false
    private var countingOnlyNoticeGiven: String? = null
    private var startNotFoundNoticeDone: Boolean = false

    /**
     * TRK-6: true when this set has been told it is counting only, or will be at the next still moment. The
     * first-rep check (TRK-4) then stays silent, so the lifter is told once and two notices never overlap.
     */
    val countingOnlyNoticeGivenOrDue: Boolean
        get() = countingOnlyNoticeGiven != null ||
            (!countingOnlyNoticeDone && setEverStarted &&
                formCueGate?.let { LiveNotices.countingOnly(liftType, it) != null } == true)

    private var processedCompletedRepCount: Int = 0
    private var pendingRepForBetweenRepCue: Pair<SegmentedRep, RepRuleEvaluation>? = null
    private val repEvaluations = mutableListOf<RepRuleEvaluation>()
    private val repCards = mutableListOf<LiveRepSummaryCard>()
    private val extraCueLogs = mutableListOf<CueLogEntry>()

    /** CUE-10: (event or fault id, frame timestamp) of every utterance whose audio playback was confirmed. */
    private val spokenUtteranceKeys = mutableSetOf<Pair<String, Long>>()

    private var lastDisplayedCueText: String? = null
    private var lastSetupEvalTimestampMs: Long = -10_000L

    /**
     * SEG-1: Manual "Start" button with configurable countdown (default 10 s; pass 0.0 for immediate arm).
     */
    fun triggerManualStart(currentTimestampMs: Long, countdownSec: Double = thresholds.manualStartCountdownSec) {
        if (countdownSec <= 0.0) {
            manualCountdownTargetArmMs = null
            armFromManualTrigger(currentTimestampMs)
        } else {
            manualCountdownTargetArmMs = currentTimestampMs + (countdownSec * 1000.0).roundToLong()
        }
    }

    /**
     * CUE-10: called by the app once the audio engine reports that playback of [utterance] started.
     * Only cue logs confirmed this way are stored as spoken; an utterance that was merely emitted is not.
     */
    fun markUtteranceSpoken(utterance: LiveSpokenUtterance) {
        spokenUtteranceKeys += utterance.eventOrFaultId to utterance.frameTimestampMs
    }

    /**
     * SEG-4: Manual, voice, or auto-end set completion.
     */
    fun triggerManualEndSet(
        currentTimestampMs: Long,
        endReasonEvent: String? = null,
        endReasonText: String = "",
        endReasonDetail: String = ""
    ): LiveCompletedSetSummary {
        flushSuppressedPendingPauseCueIfAny(currentTimestampMs, "set_ended_before_pause")
        if (endReasonEvent != null) {
            extraCueLogs += CueLogEntry(
                timestampMs = currentTimestampMs,
                faultIdOrEvent = endReasonEvent,
                text = endReasonText,
                triggerValues = endReasonDetail,
                delivered = false,
                suppressedReason = "set_end_marker"
            )
        }
        stateMachine.manualEndSet()
        emitMissedRepEndNoteIfAny(currentTimestampMs)
        return buildCompletedSetSummary()
    }

    fun processFrame(rawFrame: PoseFrame, currentPoseFps: Double = 30.0): LiveFrameOutcome {
        // POSE-13: reject inverted torsos, contradictory press arms, and brief background-object pose teleports
        // before One-Euro smoothing, while keeping the untouched rawFrame in recordedFrames (REC-4).
        val upright = PoseGlitchFilter.dropStandingGlitch(rawFrame, liftType, thresholds)
        val frameForSmoothing = anchorJumpFilter.filter(upright)
        val smoothed = smoother.smooth(frameForSmoothing)
        if (firstFrameMs == null) {
            firstFrameMs = smoothed.timestampMs
            // The app says "Recording." as the first frame arrives; a notice waits for it (TRK-6/TRK-7)
            lastSpeechStartMs = smoothed.timestampMs
        }
        recentSmoothedWindow.addLast(smoothed)
        val windowCutoffMs = smoothed.timestampMs - (thresholds.nearSideWindowSec * 1000.0).roundToLong()
        while (recentSmoothedWindow.size > 2 && recentSmoothedWindow.first().timestampMs < windowCutoffMs) {
            recentSmoothedWindow.removeFirst()
        }

        val prevState = stateMachine.currentState
        // Update nearSide & standing scale while in IDLE / FRAMING from upright standing frames only (POSE-4, POSE-8)
        if (prevState == SetState.IDLE || prevState == SetState.FRAMING) {
            val validRecent = recentSmoothedWindow.filter { it.numPosesDetected >= 1 }
            if (validRecent.isNotEmpty()) {
                nearSide = NearSideSelector.selectNearSide(validRecent)
                if (!hasExplicitScaleOverride) {
                    val uprightFrames = validRecent.filter { f ->
                        val hipDeg = Geometry.hipAngle(f, nearSide, thresholds)?.degrees ?: 0.0
                        val kneeDeg = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees ?: 0.0
                        val shY = f.imageLandmark(SideLandmarkIndices.shoulder(nearSide)).y
                        val hipY = f.imageLandmark(SideLandmarkIndices.hip(nearSide)).y
                        val torsoNorm = kotlin.math.abs(hipY - shY)
                        hipDeg >= 150.0 && kneeDeg >= 150.0 && torsoNorm in 0.08..0.34
                    }
                    if (uprightFrames.size >= 3) {
                        val estScale = Geometry.standingScalePxPerCm(uprightFrames, profileHeightCm, thresholds)
                        if (estScale != null && estScale > 0.2) {
                            scalePxPerCm = estScale
                        }
                    } else if (liftType == LiftType.BENCH_PRESS && validRecent.size >= 3) {
                        val estBenchScale = Geometry.benchScalePxPerCm(validRecent, profileHeightCm, nearSide, thresholds)
                        if (estBenchScale != null && estBenchScale > 0.2) {
                            scalePxPerCm = estBenchScale
                        }
                    }
                }
                stateMachine.updateCalibrationWhileFraming(nearSide, scalePxPerCm)
            }
        }

        val framing = FramingEvaluator.evaluate(smoothed, liftType, nearSide, thresholds)
        recordedFrames += RecordedLandmarkFrame(rawFrame, smoothed, framing)

        val utterances = mutableListOf<LiveSpokenUtterance>()
        var lowConfidence = false
        var activeGhost: CorrectedPoseGhostSpec? = null

        // Check manual countdown completion
        var countdownRemainingSec: Double? = null
        val targetArmMs = manualCountdownTargetArmMs
        if (targetArmMs != null) {
            if (smoothed.timestampMs >= targetArmMs) {
                manualCountdownTargetArmMs = null
                armFromManualTrigger(smoothed.timestampMs, framing)
            } else {
                countdownRemainingSec = (targetArmMs - smoothed.timestampMs) / 1000.0
            }
        }

        // FRM-8: Announce "Ready." once framing has been continuously GREEN for frmReadyGreenHoldSec (1.0 s)
        if (stateMachine.currentState == SetState.IDLE || stateMachine.currentState == SetState.FRAMING) {
            if (framing.overallState == FramingOverallState.GREEN) {
                val greenStart = framingGreenSinceMs ?: smoothed.timestampMs.also { framingGreenSinceMs = it }
                val requiredHoldMs = (thresholds.frmReadyGreenHoldSec * 1000.0).roundToLong()
                if (!framingReadyAnnounced && (smoothed.timestampMs - greenStart) >= requiredHoldMs) {
                    framingReadyAnnounced = true
                    val speak = cueTimingMode != CueTimingMode.MODE_C
                    extraCueLogs += CueLogEntry(
                        timestampMs = smoothed.timestampMs,
                        faultIdOrEvent = FRAMING_READY_EVENT,
                        text = CueLibrary.FRAMING_READY_CUE,
                        triggerValues = "green_hold_ms=${smoothed.timestampMs - greenStart}",
                        delivered = speak,
                        suppressedReason = if (speak) null else "mode_c_silent"
                    )
                    if (speak) {
                        utterances += LiveSpokenUtterance(
                            text = CueLibrary.FRAMING_READY_CUE,
                            eventOrFaultId = FRAMING_READY_EVENT,
                            frameTimestampMs = smoothed.timestampMs
                        )
                    }
                    lastDisplayedCueText = CueLibrary.FRAMING_READY_CUE
                }
            } else {
                framingGreenSinceMs = null
            }
        }

        val snap = stateMachine.processFrame(smoothed)

        // FRM-9: which form checks run for the set is decided over the setup, until the first rep begins
        updateFormCueGate(prevState, snap.state, smoothed, framing)

        // CAM-4: Start recording when entering ARMED or SETUP
        var shouldStartRec = false
        if (!recordingStartedEmitted &&
            (snap.state == SetState.ARMED || snap.state == SetState.SETUP || snap.state == SetState.REP)
        ) {
            recordingStartedEmitted = true
            shouldStartRec = true
        }

        // CUE-4: If lifter began a new rep before pausing >= 0.6 s, suppress the pending between-rep speech
        if (snap.state == SetState.REP && pendingRepForBetweenRepCue != null) {
            flushSuppressedPendingPauseCueIfAny(smoothed.timestampMs, "next_rep_started_before_pause")
        }

        // Track newly completed reps
        if (snap.completedReps.size > processedCompletedRepCount) {
            for (idx in processedCompletedRepCount until snap.completedReps.size) {
                val completedRep = snap.completedReps[idx]
                handleNewlyCompletedRep(completedRep, utterances)
            }
            processedCompletedRepCount = snap.completedReps.size
        }

        // Deliver pending between-rep cue once pause is detected (SEG-5, CUE-4)
        val pending = pendingRepForBetweenRepCue
        if (pending != null && snap.state == SetState.PAUSE && snap.isPausedBetweenReps) {
            pendingRepForBetweenRepCue = null
            val (rep, repEval) = pending
            if (sideViewChecksDisabled) {
                extraCueLogs += CueLogEntry(
                    timestampMs = smoothed.timestampMs,
                    faultIdOrEvent = repEval.faults.firstOrNull()?.faultId ?: "REP_${rep.repNumber}",
                    text = "",
                    triggerValues = "rep=${rep.repNumber}",
                    delivered = false,
                    suppressedReason = "side_view_framing_degraded"
                )
            } else {
                val repPoseSeenFraction = FormCueGate.poseSeenFractionInWindow(
                    frames = recordedFrames.map { it.rawFrame },
                    startMs = rep.phaseTimestamps.repStartMs,
                    endMs = rep.phaseTimestamps.repEndMs
                )
                val minRepPoseSeen = thresholds.liveCueMinRepPoseSeenFraction
                if (minRepPoseSeen > 0.0 && repPoseSeenFraction < minRepPoseSeen) {
                    lowConfidence = true
                    extraCueLogs += CueLogEntry(
                        timestampMs = smoothed.timestampMs,
                        faultIdOrEvent = repEval.faults.firstOrNull()?.faultId ?: "REP_${rep.repNumber}",
                        text = "",
                        triggerValues = String.format(
                            java.util.Locale.US,
                            "rep=%d, pose_seen=%.2f, min=%.2f",
                            rep.repNumber,
                            repPoseSeenFraction,
                            minRepPoseSeen
                        ),
                        delivered = false,
                        suppressedReason = FormCueGate.LOW_REP_POSE_VISIBILITY_REASON
                    )
                } else {
                    val landmarksValid = repEval.notEvaluated.none { it.reason == "occlusion" }
                    val viewAllowsCues = framing.sideViewDetected ||
                        ((liftType == LiftType.BACK_SQUAT || liftType == LiftType.OVERHEAD_PRESS || liftType == LiftType.BENCH_PRESS) &&
                            activeCameraViewAngle == CameraViewAngle.FRONT_REAR) ||
                        (liftType == LiftType.BENCH_PRESS && activeCameraViewAngle == CameraViewAngle.SIDE)
                    val decision = cueArbiter.onRepCompleted(
                        timestampMs = smoothed.timestampMs,
                        repEval = repEval,
                        inDetectedPause = true,
                        framingGreen = framing.fullBodyVisible && viewAllowsCues,
                        poseFps = currentPoseFps,
                        landmarksValid = landmarksValid,
                        heldFaultIds = LiveCueViewHolds.heldFaultIds(liftType, activeCameraViewAngle)
                    )
                    if (decision.lowConfidenceFlag) {
                        lowConfidence = true
                    }
                    if (decision.repCardCueText != null) {
                        updateRepCardCueText(rep.repNumber, decision.repCardCueText)
                        lastDisplayedCueText = decision.repCardCueText
                    }
                    if (decision.shouldSpeak && decision.textToSpeak != null) {
                        utterances += LiveSpokenUtterance(
                            text = decision.textToSpeak,
                            eventOrFaultId = decision.logEntry?.faultIdOrEvent ?: "BETWEEN_REP",
                            frameTimestampMs = smoothed.timestampMs
                        )
                    }
                }
            }
        }

        // Live Setup checks (DL-1..5, OP-4/6, BP-2/6) & OVL-8 Corrected-Pose Ghost
        if (snap.state == SetState.SETUP) {
            liveSetupWindow.addLast(smoothed)
            while (liveSetupWindow.size > 15) {
                liveSetupWindow.removeFirst()
            }
            if (liveSetupWindow.size >= 5 && (smoothed.timestampMs - lastSetupEvalTimestampMs) >= 150L) {
                lastSetupEvalTimestampMs = smoothed.timestampMs
                if (!sideViewChecksDisabled) {
                    val (setupFaults, setupNotEval) = RulesEngine.evaluateSetupWindow(
                        setupFrames = liveSetupWindow.toList(),
                        liftType = liftType,
                        nearSide = nearSide,
                        scalePxPerCm = scalePxPerCm,
                        profileHeightCm = profileHeightCm,
                        baseline = baseline,
                        thresholds = thresholds,
                        variant = variant,
                        cameraViewAngle = activeCameraViewAngle
                    )
                    val primarySetupFault = setupFaults
                        .sortedWith(
                            compareByDescending<DetectedFault> { it.severity }
                                .thenBy { CueLibrary.entryFor(it.faultId)?.priorityRank ?: 999 }
                        )
                        .firstOrNull()
                    if (primarySetupFault != null) {
                        activeGhost = CorrectedPoseGhostCalculator.compute(
                            faultId = primarySetupFault.faultId,
                            frame = smoothed,
                            nearSide = nearSide,
                            scalePxPerCm = scalePxPerCm,
                            profileHeightCm = profileHeightCm,
                            baseline = baseline,
                            thresholds = thresholds
                        )
                    }
                    val setupViewAllowsCues = framing.sideViewDetected ||
                        (liftType == LiftType.BENCH_PRESS && activeCameraViewAngle == CameraViewAngle.SIDE)
                    val setupDecision = cueArbiter.onSetupEvaluated(
                        timestampMs = smoothed.timestampMs,
                        setupFaults = setupFaults,
                        framingGreen = framing.fullBodyVisible && setupViewAllowsCues,
                        poseFps = currentPoseFps,
                        landmarksValid = setupNotEval.isEmpty()
                    )
                    if (setupDecision.lowConfidenceFlag) {
                        lowConfidence = true
                    }
                    if (setupDecision.repCardCueText != null) {
                        lastDisplayedCueText = setupDecision.repCardCueText
                    }
                    if (setupDecision.shouldSpeak && setupDecision.textToSpeak != null) {
                        utterances += LiveSpokenUtterance(
                            text = setupDecision.textToSpeak,
                            eventOrFaultId = setupDecision.logEntry?.faultIdOrEvent ?: "SETUP",
                            frameTimestampMs = smoothed.timestampMs
                        )
                    }
                }
            }
        } else {
            liveSetupWindow.clear()
        }

        // Mode B Eccentric live checks (CUE-1: ONLY during ECCENTRIC; NEVER during CONCENTRIC)
        if (snap.state == SetState.REP && snap.subPhase == RepPhase.ECCENTRIC) {
            if (smoothed.numPosesDetected > 0) {
                currentEccentricFrames += smoothed
            }
            if (!eccentricCueEvaluatedForCurrentRep && currentEccentricFrames.size >= 8 && !sideViewChecksDisabled) {
                val eccFaults = detectLiveEccentricFaults(currentEccentricFrames)
                if (eccFaults.isNotEmpty()) {
                    eccentricCueEvaluatedForCurrentRep = true
                    val eccWindowStartMs = minOf(
                        currentEccentricFrames.first().timestampMs,
                        (smoothed.timestampMs - 1_000L).coerceAtLeast(firstFrameMs ?: 0L)
                    )
                    val eccPoseSeenFraction = FormCueGate.poseSeenFractionInWindow(
                        frames = recordedFrames.map { it.rawFrame },
                        startMs = eccWindowStartMs,
                        endMs = smoothed.timestampMs
                    )
                    val minRepPoseSeen = thresholds.liveCueMinRepPoseSeenFraction
                    if (minRepPoseSeen > 0.0 && eccPoseSeenFraction < minRepPoseSeen) {
                        lowConfidence = true
                        extraCueLogs += CueLogEntry(
                            timestampMs = smoothed.timestampMs,
                            faultIdOrEvent = eccFaults.first().faultId,
                            text = "",
                            triggerValues = String.format(
                                java.util.Locale.US,
                                "eccentric_pose_seen=%.2f, min=%.2f",
                                eccPoseSeenFraction,
                                minRepPoseSeen
                            ),
                            delivered = false,
                            suppressedReason = FormCueGate.LOW_REP_POSE_VISIBILITY_REASON
                        )
                    } else {
                        val viewAllowsEccCues = framing.sideViewDetected ||
                            ((liftType == LiftType.BACK_SQUAT || liftType == LiftType.OVERHEAD_PRESS || liftType == LiftType.BENCH_PRESS) &&
                                activeCameraViewAngle == CameraViewAngle.FRONT_REAR) ||
                            (liftType == LiftType.BENCH_PRESS && activeCameraViewAngle == CameraViewAngle.SIDE)
                        val eccDecision = cueArbiter.onEccentricFaultDetected(
                            timestampMs = smoothed.timestampMs,
                            eccentricFaults = eccFaults,
                            framingGreen = framing.fullBodyVisible && viewAllowsEccCues,
                            poseFps = currentPoseFps,
                            landmarksValid = true
                        )
                        if (eccDecision.lowConfidenceFlag) lowConfidence = true
                        if (eccDecision.shouldSpeak && eccDecision.textToSpeak != null) {
                            lastDisplayedCueText = eccDecision.textToSpeak
                            utterances += LiveSpokenUtterance(
                                text = eccDecision.textToSpeak,
                                eventOrFaultId = eccDecision.logEntry?.faultIdOrEvent ?: "ECCENTRIC",
                                frameTimestampMs = smoothed.timestampMs
                            )
                        }
                    }
                }
            }
        } else if (snap.state != SetState.REP) {
            currentEccentricFrames.clear()
            eccentricCueEvaluatedForCurrentRep = false
        }

        if (currentPoseFps < thresholds.minPoseFpsForCue) {
            lowConfidence = true
        }

        // TRK-6 / TRK-7: say so when the coach cannot coach, after everything else this frame has to say
        // ("Ready." is not said once recording has begun: the app drops it)
        if (utterances.any { it.eventOrFaultId != FRAMING_READY_EVENT }) lastSpeechStartMs = smoothed.timestampMs
        val notice = countingOnlyNoticeIfDue(snap.state, smoothed.timestampMs, utterances)
            ?: startNotFoundNoticeIfDue(smoothed.timestampMs, utterances)

        var shouldStopRec = false
        if (!recordingStoppedEmitted && recordingStartedEmitted && snap.state == SetState.SET_END) {
            recordingStoppedEmitted = true
            shouldStopRec = true
            flushSuppressedPendingPauseCueIfAny(smoothed.timestampMs, "set_ended_before_pause")
            emitMissedRepEndNoteIfAny(smoothed.timestampMs)
        }

        return LiveFrameOutcome(
            rawFrame = rawFrame,
            smoothedFrame = smoothed,
            framingStatus = framing,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            stateSnapshot = snap,
            manualCountdownRemainingSec = countdownRemainingSec,
            shouldStartRecording = shouldStartRec,
            shouldStopRecording = shouldStopRec,
            utterancesToSpeak = utterances,
            lastDisplayedCueText = lastDisplayedCueText,
            lowConfidenceActive = lowConfidence,
            sideViewChecksDisabled = sideViewChecksDisabled,
            setupGhostSpec = activeGhost,
            latestRepCards = repCards.toList(),
            poseFps = currentPoseFps,
            notice = notice
        )
    }

    fun buildCompletedSetSummary(): LiveCompletedSetSummary {
        val snap = stateMachine.snapshot()
        val fullSetEval = RulesEngine.evaluateSet(
            reps = snap.completedReps,
            liftType = liftType,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            profileHeightCm = profileHeightCm,
            baseline = baseline,
            squatDepthMode = squatDepthMode,
            thresholds = thresholds,
            variant = variant,
            cameraViewAngle = activeCameraViewAngle
        )
        val mergedLogs = (extraCueLogs + cueArbiter.getCueLog())
            .sortedBy { it.timestampMs }
            .map { log ->
                val playbackConfirmed = log.delivered && (log.faultIdOrEvent to log.timestampMs) in spokenUtteranceKeys
                if (playbackConfirmed) log.copy(spoken = true) else log
            }
        return LiveCompletedSetSummary(
            liftType = liftType,
            variant = variant,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            profileHeightCm = profileHeightCm,
            framingDegradedNote = framingDegradedNote,
            sideViewChecksDisabled = sideViewChecksDisabled,
            recordedFrames = recordedFrames.toList(),
            stateSnapshot = snap,
            ruleEvaluation = fullSetEval,
            cueLogs = mergedLogs,
            repCards = repCards.toList(),
            countingOnlyNotice = countingOnlyNoticeGiven
        )
    }

    private fun armFromManualTrigger(timestampMs: Long, framing: FramingStatus? = null) {
        val lastRecorded = recordedFrames.lastOrNull()
        val effectiveFraming = framing ?: lastRecorded?.framingStatus
        if (effectiveFraming != null && lastRecorded != null) {
            applyFormCueGate(FormCueGate.evaluate(lastRecorded.smoothedFrame, effectiveFraming, liftType, nearSide, thresholds))
        }
        stateMachine.manualArm(timestampMs)
    }

    private fun applyFormCueGate(gate: FormCueGateResult) {
        formCueGate = gate
        activeCameraViewAngle = gate.viewAngle
        sideViewChecksDisabled = !gate.cuesOn
        framingDegradedNote = gate.debriefNote
    }

    /**
     * FRM-9: which form checks run for a set.
     *
     * - It is decided over the first frmFormCueGateSettleSec of the setup ([FormCueGate.combine]), not on the one
     *   frame in which the coach finds the start position: one bad frame does not decide the set. A set that goes
     *   straight into its first rep is decided on the frames there were.
     * - Decided open, it stays open. A lifter who then bends to the bar, turns the head or is half hidden by the
     *   plates has not moved the camera, and the checks that cannot see what they need are held one by one (CUE-7).
     * - Decided closed, it opens again when the picture has been right for frmFormCueGateSettleSec without a break:
     *   a lifter who fixes the picture before the first rep gets the form cues back. Once the lifter has been told
     *   the coach is counting only (TRK-6), that takes frmFormCueGateReopenSec: moving the phone and getting back
     *   into position leaves the picture right for seconds, and a moment in which the lifter happens to look right
     *   does not make the coach go back on what it said.
     * - From the first rep on it stays as it is ("when the set starts anyway").
     */
    private fun updateFormCueGate(prevState: SetState, state: SetState, frame: PoseFrame, framing: FramingStatus) {
        // SEG-8: a set counted from the top (an RDL) is counted only. The deadlift's form checks were written for a
        // pull from the floor, and the owner chose that nothing is said about it: no cue, no notice, no review note.
        if (stateMachine.countsFromTop) {
            wasCountingFromTop = true
            setEverStarted = true
            formCueGateDecided = true
            formCueGateFrozen = true
            pictureRightSinceMs = null
            applyFormCueGate(FormCueGateResult(cuesOn = false, viewAngle = framing.viewAngle, debriefNote = null))
            // Should this descent end with the bar resting on the floor: what the gate makes of the lifter at the bar
            val atTheBarSinceMs = stateMachine.deadliftFloorSetupSinceMs
            val settleMs = (thresholds.frmFormCueGateSettleSec * 1000.0).roundToLong()
            if (atTheBarSinceMs == null) {
                gateSeenAtTheBar.clear()
            } else if (frame.timestampMs - atTheBarSinceMs <= settleMs) {
                gateSeenAtTheBar.addLast(FormCueGate.evaluate(frame, framing, liftType, nearSide, thresholds))
            }
            return
        }
        // The bar came to rest on the floor: a deadlift from the floor from here on, with its form checks. The
        // picture is judged as it was when the lifter reached the bar (FRM-9: the first moments of the setup), not
        // as it is now, seconds into the setup, with the lifter bent over the bar and the plates in front of the feet.
        val handedToTheFloor = wasCountingFromTop
        wasCountingFromTop = false
        val seenAtTheBar = gateSeenAtTheBar.toList()
        gateSeenAtTheBar.clear()
        if (handedToTheFloor && (state == SetState.PAUSE || state == SetState.REP)) {
            // With reps already counted the gate stays as it is decided here (from the first rep on it does not move)
            applyFormCueGate(
                if (seenAtTheBar.isNotEmpty()) {
                    FormCueGate.combine(seenAtTheBar)
                } else {
                    FormCueGate.evaluate(frame, framing, liftType, nearSide, thresholds)
                }
            )
            return
        }
        val wasBeforeSet = prevState == SetState.IDLE || prevState == SetState.FRAMING || prevState == SetState.ARMED
        // With no rep counted yet the lifter is setting up at the bar: the setup begins here, as from before the set
        val setupAfterTheTop = handedToTheFloor && state == SetState.SETUP
        val setBegins = (wasBeforeSet && (state == SetState.SETUP || state == SetState.REP)) || setupAfterTheTop
        if (setBegins) {
            setEverStarted = true
            formCueGateDecided = false
            formCueGateFrozen = false
            pictureRightSinceMs = null
            setupGateWindow.clear()
            setupEnteredMs = frame.timestampMs
        }
        if (setupAfterTheTop && seenAtTheBar.isNotEmpty()) {
            applyFormCueGate(FormCueGate.combine(seenAtTheBar))
            formCueGateDecided = true
        }
        if (!setEverStarted || formCueGateFrozen) return
        val settleMs = (thresholds.frmFormCueGateSettleSec * 1000.0).roundToLong()
        val reopenMs = if (countingOnlyNoticeGiven != null) {
            (thresholds.frmFormCueGateReopenSec * 1000.0).roundToLong()
        } else {
            settleMs
        }
        when (state) {
            SetState.SETUP -> {
                setupGateWindow.addLast(frame.timestampMs to FormCueGate.evaluate(frame, framing, liftType, nearSide, thresholds))
                while (setupGateWindow.size > 1 && setupGateWindow.first().first < frame.timestampMs - settleMs) {
                    setupGateWindow.removeFirst()
                }
                val overWindow = FormCueGate.combine(setupGateWindow.map { it.second })
                if (!formCueGateDecided) {
                    applyFormCueGate(overWindow)
                    formCueGateDecided = frame.timestampMs - (setupEnteredMs ?: frame.timestampMs) >= settleMs
                } else if (formCueGate?.cuesOn == false) {
                    if (overWindow.cuesOn) {
                        val rightSince = pictureRightSinceMs ?: frame.timestampMs.also { pictureRightSinceMs = it }
                        if (frame.timestampMs - rightSince >= reopenMs) applyFormCueGate(overWindow)
                    } else {
                        pictureRightSinceMs = null
                        // Still closed: keep the reason current, so the notice names what is wrong now
                        applyFormCueGate(overWindow)
                    }
                }
            }
            SetState.REP, SetState.PAUSE, SetState.SET_END -> {
                // Straight into the first rep with no setup seen: this frame decides
                if (setBegins) applyFormCueGate(FormCueGate.evaluate(frame, framing, liftType, nearSide, thresholds))
                formCueGateFrozen = true
            }
            // Back before the set (the start position was given up): the next start decides afresh
            else -> Unit
        }
    }

    private fun noticeGapPassed(nowMs: Long): Boolean =
        nowMs - lastSpeechStartMs >= (thresholds.frmNoticeGapAfterSpeechSec * 1000.0).roundToLong()

    /**
     * TRK-6: tells the lifter, once a set, that the coach is counting only and what to change. It waits for the
     * last thing said to be over (frmNoticeGapAfterSpeechSec) and for a moment the lifter is still: the start
     * position, once the gate has been decided and while the picture is still wrong, or the rest after a rep. It
     * never starts during a rep.
     */
    private fun countingOnlyNoticeIfDue(
        state: SetState,
        nowMs: Long,
        utterances: MutableList<LiveSpokenUtterance>
    ): LiveNotice? {
        val gate = formCueGate
        if (countingOnlyNoticeDone || !setEverStarted || gate == null || gate.cuesOn) return null
        val lifterIsStill = when (state) {
            // In the start position, once the gate has been decided; not while the picture has come right and the
            // gate is about to open again
            SetState.SETUP -> formCueGateDecided && pictureRightSinceMs == null
            SetState.PAUSE -> true
            else -> false
        }
        if (!lifterIsStill || !noticeGapPassed(nowMs)) return null
        // Nothing to say for this reason (a set counted from the top, SEG-8): not said, and looked at again later
        val sentence = LiveNotices.countingOnly(liftType, gate) ?: return null
        countingOnlyNoticeDone = true
        countingOnlyNoticeGiven = sentence
        val spoken = if (sentence == previousCountingOnlyNotice) LiveNotices.COUNTING_ONLY_SHORT else sentence
        return giveNotice(
            eventId = LiveNotices.COUNTING_ONLY_EVENT,
            sentence = sentence,
            spokenText = spoken,
            nowMs = nowMs,
            trigger = "cause=${gate.offCause}, view=${gate.viewAngle}",
            utterances = utterances
        )
    }

    /**
     * TRK-7: tells the lifter, once, that the start position has not been found frmStartNotFoundNoticeSec after
     * Start, with what the camera check (TRK-2) says about the last seconds. It cannot wait for a still moment:
     * the coach does not know what the lifter is doing.
     */
    private fun startNotFoundNoticeIfDue(nowMs: Long, utterances: MutableList<LiveSpokenUtterance>): LiveNotice? {
        val startedAtMs = firstFrameMs ?: return null
        // SEG-8: a lifter the coach has seen standing at the top of a deadlift has been found
        if (startNotFoundNoticeDone || setEverStarted || stateMachine.deadliftTopSeen) return null
        val delayMs = (thresholds.frmStartNotFoundNoticeSec * 1000.0).roundToLong()
        if (nowMs - startedAtMs < delayMs || !noticeGapPassed(nowMs)) return null
        val windowMs = (thresholds.frmTrackingCheckWindowSec * 1000.0).roundToLong()
        val recent = recordedFrames.takeLastWhile { it.rawFrame.timestampMs >= nowMs - windowMs }.map { it.rawFrame }
        val check = TrackingCheck.evaluateBeforeSet(recent, liftType, thresholds)
        // Too few frames to say yet: look again on the next one
        val sentence = LiveNotices.startNotFound(check) ?: return null
        startNotFoundNoticeDone = true
        return giveNotice(
            eventId = LiveNotices.START_NOT_FOUND_EVENT,
            sentence = sentence,
            spokenText = sentence,
            nowMs = nowMs,
            trigger = "verdict=${check.verdict}",
            utterances = utterances
        )
    }

    /** CUE-10: a notice is logged with the set's voice cues; in silent mode it is shown and not spoken. */
    private fun giveNotice(
        eventId: String,
        sentence: String,
        spokenText: String,
        nowMs: Long,
        trigger: String,
        utterances: MutableList<LiveSpokenUtterance>
    ): LiveNotice {
        val speak = cueTimingMode != CueTimingMode.MODE_C
        extraCueLogs += CueLogEntry(
            timestampMs = nowMs,
            faultIdOrEvent = eventId,
            text = if (speak) spokenText else sentence,
            triggerValues = trigger,
            delivered = speak,
            suppressedReason = if (speak) null else "mode_c_silent"
        )
        if (speak) {
            utterances += LiveSpokenUtterance(text = spokenText, eventOrFaultId = eventId, frameTimestampMs = nowMs)
            lastSpeechStartMs = nowMs
        }
        return LiveNotice(eventId = eventId, text = sentence, spokenText = if (speak) spokenText else null)
    }

    private fun handleNewlyCompletedRep(
        rep: SegmentedRep,
        utterances: MutableList<LiveSpokenUtterance>
    ) {
        val repEval = RulesEngine.evaluateRep(
            rep = rep,
            liftType = liftType,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            profileHeightCm = profileHeightCm,
            baseline = baseline,
            squatDepthMode = squatDepthMode,
            thresholds = thresholds,
            variant = variant,
            cameraViewAngle = activeCameraViewAngle
        )
        repEvaluations += repEval

        val fallbackCardCue = if (rep.isFailedRep || !rep.counted) {
            CueLibrary.MISSED_REP_END_SET_NOTE
        } else {
            repEval.faults
                .sortedByDescending { it.severity }
                .firstNotNullOfOrNull { CueLibrary.spokenBetweenRepCueFor(it.faultId, it.measuredValue) }
        }

        repCards += LiveRepSummaryCard(
            repNumber = rep.repNumber,
            counted = rep.counted,
            isFailedRep = rep.isFailedRep,
            romCm = rep.romCm,
            meanConcentricVelocityMpS = rep.meanConcentricVelocityMpS,
            peakConcentricVelocityMpS = rep.peakConcentricVelocityMpS,
            eccentricDurationSec = rep.eccentricDurationSec,
            concentricDurationSec = rep.concentricDurationSec,
            faultIds = repEval.faults.map { it.faultId },
            cueText = fallbackCardCue
        )

        if (rep.isFailedRep || !rep.counted) {
            // SEG-7 & CUE-11: Failed rep logs silently; never speaks mid-set
            cueArbiter.onRepCompleted(
                timestampMs = rep.phaseTimestamps.repEndMs,
                repEval = repEval,
                inDetectedPause = false,
                framingGreen = true,
                poseFps = 30.0,
                landmarksValid = true
            )
            return
        }

        // SEG-6: Count reps aloud only if setting is enabled (default off) and not MODE_C
        if (countRepsAloud && cueTimingMode != CueTimingMode.MODE_C) {
            utterances += LiveSpokenUtterance(
                text = rep.repNumber.toString(),
                eventOrFaultId = "REP_COUNT",
                frameTimestampMs = rep.phaseTimestamps.repEndMs
            )
        }

        if (rep.startedFromTop) {
            // SEG-8: counted only. No form cue and no praise: the rep was not checked. One silent entry in the set's
            // cue record says so, for whoever reads the record.
            if (!countedFromTopLogged) {
                countedFromTopLogged = true
                extraCueLogs += CueLogEntry(
                    timestampMs = rep.phaseTimestamps.repEndMs,
                    faultIdOrEvent = COUNTED_FROM_TOP_EVENT,
                    text = "",
                    triggerValues = "rep=${rep.repNumber}",
                    delivered = false,
                    suppressedReason = COUNTED_FROM_TOP_REASON
                )
            }
            return
        }

        // Hold for CUE-4 between-rep pause detection (SEG-5: under pauseMaxVelocityCmPerS for pauseMinDurationSec)
        pendingRepForBetweenRepCue = rep to repEval
    }

    private fun flushSuppressedPendingPauseCueIfAny(timestampMs: Long, reason: String) {
        val pending = pendingRepForBetweenRepCue ?: return
        pendingRepForBetweenRepCue = null
        val (rep, repEval) = pending
        val held = LiveCueViewHolds.heldFaultIds(liftType, activeCameraViewAngle)
        val topFault = repEval.faults.filter { it.faultId !in held }.maxByOrNull { it.severity }
        val cueText = topFault?.let { CueLibrary.spokenBetweenRepCueFor(it.faultId, it.measuredValue) } ?: ""
        extraCueLogs += CueLogEntry(
            timestampMs = timestampMs,
            faultIdOrEvent = topFault?.faultId ?: "REP_${rep.repNumber}",
            text = cueText,
            triggerValues = "rep=${rep.repNumber}",
            delivered = false,
            suppressedReason = reason
        )
    }

    private fun emitMissedRepEndNoteIfAny(timestampMs: Long) {
        val missedCount = stateMachine.snapshot().failedRepCount
        if (missedCount > 0) {
            lastDisplayedCueText = CueLibrary.MISSED_REP_END_SET_NOTE
            extraCueLogs += CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = "MISSED_REP_SUMMARY",
                text = CueLibrary.MISSED_REP_END_SET_NOTE,
                triggerValues = "failed_reps=$missedCount",
                delivered = false,
                suppressedReason = "set_end_summary_only"
            )
        }
    }

    private fun updateRepCardCueText(repNumber: Int, cueText: String) {
        val idx = repCards.indexOfFirst { it.repNumber == repNumber && it.counted }
        if (idx >= 0) {
            repCards[idx] = repCards[idx].copy(cueText = cueText)
        }
    }

    private fun detectLiveEccentricFaults(eccFrames: List<PoseFrame>): List<DetectedFault> {
        val faults = mutableListOf<DetectedFault>()
        if (liftType == LiftType.BACK_SQUAT && eccFrames.size >= 4) {
            val firstF = eccFrames.first()
            val curF = eccFrames.last()

            // SQ-4 (Mode B live heel-rise check — only when phone heel reading is enabled in Settings, M_CUE2)
            if (thresholds.phoneMeasuresSquatHeels && activeCameraViewAngle == CameraViewAngle.SIDE) {
                val heelIdx = SideLandmarkIndices.heel(nearSide)
                val toeIdx = SideLandmarkIndices.footIndex(nearSide)
                val h0 = firstF.imageLandmark(heelIdx)
                val t0 = firstF.imageLandmark(toeIdx)
                val h1 = curF.imageLandmark(heelIdx)
                val t1 = curF.imageLandmark(toeIdx)
                if (minOf(h0.visibility, t0.visibility, h1.visibility, t1.visibility) >= thresholds.minLandmarkVisibility) {
                    val baseDiffPx = (t0.y - h0.y) * firstF.frameHeightPx
                    val curDiffPx = (t1.y - h1.y) * curF.frameHeightPx
                    val heelRiseCm = (curDiffPx - baseDiffPx) / scalePxPerCm
                    if (heelRiseCm > thresholds.sq4MaxHeelRiseCm) {
                        faults += DetectedFault(
                            faultId = "SQ-4",
                            severity = 2,
                            confidence = 0.85,
                            phase = RepPhase.ECCENTRIC,
                            startFrameIndex = firstF.frameIndex,
                            endFrameIndex = curF.frameIndex,
                            startTimestampMs = firstF.timestampMs,
                            endTimestampMs = curF.timestampMs,
                            measuredValue = heelRiseCm,
                            thresholdUsed = thresholds.sq4MaxHeelRiseCm
                        )
                    }
                }
            }

            // SQ-5 (Mode B live uncontrolled fast descent check: "Control the descent.")
            val dtSec = (curF.timestampMs - firstF.timestampMs) / 1000.0
            if (dtSec >= 0.16 && scalePxPerCm > 0.2) {
                val farSide = nearSide.opposite()
                val hip0 = Geometry.effectiveJoint2D(firstF, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                val hip1 = Geometry.effectiveJoint2D(curF, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                if (hip0 != null && hip1 != null) {
                    val dropCm = (hip1.pointPx.y - hip0.pointPx.y) / scalePxPerCm
                    val dropSpeedCmPerS = dropCm / dtSec
                    val maxControlledDropSpeedCmPerS = 54.0 / thresholds.sq5MinEccentricDurationSec.coerceAtLeast(0.25)
                    if (dropCm >= 16.0 && dropSpeedCmPerS > maxControlledDropSpeedCmPerS) {
                        val projectedEccSec = (38.0 / dropSpeedCmPerS).coerceAtLeast(0.15)
                        faults += DetectedFault(
                            faultId = "SQ-5",
                            severity = 1,
                            confidence = 0.85,
                            phase = RepPhase.ECCENTRIC,
                            startFrameIndex = firstF.frameIndex,
                            endFrameIndex = curF.frameIndex,
                            startTimestampMs = firstF.timestampMs,
                            endTimestampMs = curF.timestampMs,
                            measuredValue = projectedEccSec,
                            thresholdUsed = thresholds.sq5MinEccentricDurationSec
                        )
                    }
                }
            }
        } else if (liftType == LiftType.OVERHEAD_PRESS && eccFrames.size >= 4) {
            val firstF = eccFrames.first()
            val curF = eccFrames.last()
            val dtSec = (curF.timestampMs - firstF.timestampMs) / 1000.0
            if (dtSec >= 0.14 && scalePxPerCm > 0.2) {
                val bar0 = Geometry.barProxy(firstF, nearSide, thresholds)
                val bar1 = Geometry.barProxy(curF, nearSide, thresholds)
                if (bar0 != null && bar1 != null) {
                    val dropCm = (bar1.pointPx.y - bar0.pointPx.y) / scalePxPerCm
                    val dropSpeedCmPerS = dropCm / dtSec
                    val maxControlledDropSpeedCmPerS = 54.0 / thresholds.opMinEccentricDurationSec.coerceAtLeast(0.25)
                    if (dropCm >= 16.0 && dropSpeedCmPerS > maxControlledDropSpeedCmPerS) {
                        val projectedEccSec = (48.0 / dropSpeedCmPerS).coerceAtLeast(0.15)
                        faults += DetectedFault(
                            faultId = "OP-ECC",
                            severity = 1,
                            confidence = 0.85,
                            phase = RepPhase.ECCENTRIC,
                            startFrameIndex = firstF.frameIndex,
                            endFrameIndex = curF.frameIndex,
                            startTimestampMs = firstF.timestampMs,
                            endTimestampMs = curF.timestampMs,
                            measuredValue = projectedEccSec,
                            thresholdUsed = thresholds.opMinEccentricDurationSec
                        )
                    }
                }
            }
        } else if (liftType == LiftType.BENCH_PRESS && eccFrames.size >= 4) {
            val firstF = eccFrames.first()
            val curF = eccFrames.last()
            val dtSec = (curF.timestampMs - firstF.timestampMs) / 1000.0
            if (dtSec >= 0.14 && scalePxPerCm > 0.2) {
                val bar0 = Geometry.barProxy(firstF, nearSide, thresholds)
                val bar1 = Geometry.barProxy(curF, nearSide, thresholds)
                if (bar0 != null && bar1 != null) {
                    val dropCm = (bar1.pointPx.y - bar0.pointPx.y) / scalePxPerCm
                    val dropSpeedCmPerS = dropCm / dtSec
                    val maxControlledDropSpeedCmPerS = 40.0 / thresholds.bpMinEccentricDurationSec.coerceAtLeast(0.25)
                    if (dropCm >= 14.0 && dropSpeedCmPerS > maxControlledDropSpeedCmPerS) {
                        val projectedEccSec = (36.0 / dropSpeedCmPerS).coerceAtLeast(0.15)
                        faults += DetectedFault(
                            faultId = "BP-ECC",
                            severity = 1,
                            confidence = 0.85,
                            phase = RepPhase.ECCENTRIC,
                            startFrameIndex = firstF.frameIndex,
                            endFrameIndex = curF.frameIndex,
                            startTimestampMs = firstF.timestampMs,
                            endTimestampMs = curF.timestampMs,
                            measuredValue = projectedEccSec,
                            thresholdUsed = thresholds.bpMinEccentricDurationSec
                        )
                    }
                }
            }
        }
        return faults
    }

    companion object {
        /** FRM-8: the event id of the "Ready." announcement. */
        const val FRAMING_READY_EVENT = "FRAMING_READY"

        /** SEG-8: the silent entry in a set's cue record that says the set was counted from the top. */
        const val COUNTED_FROM_TOP_EVENT = "SEG-8"
        const val COUNTED_FROM_TOP_REASON = "counted_from_top_no_form_checks"

        fun defaultVariant(liftType: LiftType): LiftVariant = when (liftType) {
            LiftType.DEADLIFT -> LiftVariant.CONVENTIONAL
            LiftType.BACK_SQUAT -> LiftVariant.HIGH_BAR
            LiftType.BENCH_PRESS -> LiftVariant.FLAT_BENCH
            LiftType.OVERHEAD_PRESS -> LiftVariant.STRICT_PRESS
        }
    }
}
