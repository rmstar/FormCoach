package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.NearSideSelector
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.pose.StandingSize
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

@Serializable
enum class RecordingSegmentClass {
    PRE,
    SET,
    POST
}

@Serializable
data class LocalizedSetResult(
    val nearSide: BodySide,
    val scalePxPerCm: Double,
    val setStartRawMs: Long,
    val setEndRawMs: Long,
    val requestedTrimStartRawMs: Long,
    val requestedTrimEndRawMs: Long,
    val frameClassifications: List<RecordingSegmentClass>,
    val smoothedFrames: List<PoseFrame>,
    val stateMachineSnapshot: StateMachineSnapshot,
    /**
     * SEG-2 count-only fallback: set only when normal detection counted no reps but a clear repeated
     * pattern was found. The reps in [stateMachineSnapshot] stay empty, so no speed, range of motion
     * or form check is ever derived from this count.
     */
    val countOnlyReps: CountOnlyRepEstimate? = null
)

/**
 * REC-1..7 & POSE-12:
 * Runs over an offline landmark stream, smooths landmarks, selects the near side and scale,
 * localizes the set into PRE / SET / POST, and computes the trim window in raw recording time `t_rec`.
 */
object SetLocalizer {

    fun localizeAndSegment(
        rawFrames: List<PoseFrame>,
        liftType: LiftType,
        profileHeightCm: Double = 175.0,
        calibratedRomCm: Double? = null,
        overrideScalePxPerCm: Double? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): LocalizedSetResult {
        if (rawFrames.isEmpty()) {
            return LocalizedSetResult(
                nearSide = BodySide.LEFT,
                scalePxPerCm = overrideScalePxPerCm ?: 3.5,
                setStartRawMs = 0L,
                setEndRawMs = 0L,
                requestedTrimStartRawMs = 0L,
                requestedTrimEndRawMs = 0L,
                frameClassifications = emptyList(),
                smoothedFrames = emptyList(),
                stateMachineSnapshot = StateMachineSnapshot(
                    state = SetState.IDLE,
                    subPhase = RepPhase.NONE,
                    repCount = 0,
                    failedRepCount = 0,
                    isPausedBetweenReps = false,
                    firstStaticSetupTimestampMs = null,
                    lastRepEndTimestampMs = null,
                    multiPersonDetected = false,
                    completedReps = emptyList()
                )
            )
        }

        val sanitizedRawFrames = sanitizeMonotonicRecordingFrames(rawFrames)

        // Frames where the tracker briefly put the skeleton somewhere else — or flipped a standing torso upside down
        // (M_RDL2, POSE-13 / SEG-8) — are treated as "no pose" before smoothing so glitches never poison rep ROM or lockout.
        val trackedRawFrames = PoseGlitchFilter.dropGlitchFrames(sanitizedRawFrames, thresholds, liftType)

        val smoother = PoseFrameSmoother(thresholds)
        val smoothedFrames = trackedRawFrames.map { smoother.smooth(it) }

        val validFrames = smoothedFrames.filter { it.numPosesDetected >= 1 }
        val nearSide = NearSideSelector.selectNearSide(
            frames = validFrames.ifEmpty { smoothedFrames },
            windowMs = Long.MAX_VALUE
        )

        val scalePxPerCm = overrideScalePxPerCm ?: if (liftType == LiftType.BENCH_PRESS) {
            // Measure scale directly on lying bench frames so close-up walk-to-camera standing frames
            // before/after the set never inflate px/cm above the actual bench plane (POSE-8).
            Geometry.benchScalePxPerCm(validFrames, profileHeightCm, nearSide, thresholds)
                ?: Geometry.standingScalePxPerCm(validFrames, profileHeightCm, thresholds)
        } else {
            Geometry.standingScalePxPerCm(validFrames, profileHeightCm, thresholds)
        } ?: 3.5

        val stateMachine = LiftStateMachine(
            liftType = liftType,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            profileHeightCm = profileHeightCm,
            calibratedRomCm = calibratedRomCm,
            thresholds = thresholds,
            requireGreenFramingToArm = false,
            deadliftFromTopEnabled = thresholds.offlineDeadliftFromTopEnabled
        )

        smoothedFrames.forEach { stateMachine.processFrame(it) }
        stateMachine.finalizeAtStreamEnd()
        val snap = stateMachine.snapshot().let { s ->
            // OPS-3: overhead press speeds are re-measured from the hands' travel in the unsmoothed frames.
            if (liftType == LiftType.OVERHEAD_PRESS) {
                s.copy(completedReps = OverheadPressSpeed.remeasure(s.completedReps, sanitizedRawFrames, scalePxPerCm, thresholds))
            } else {
                s
            }
        }

        val countOnlyReps = if (snap.completedReps.none { it.counted && !it.isFailedRep }) {
            // Unsmoothed frames: smoothing lags the quick turnaround at the top of touch-and-go reps.
            CountOnlyRepCounter.estimate(sanitizedRawFrames, liftType, nearSide, thresholds)
        } else {
            poorlyTrackedSetCount(liftType, sanitizedRawFrames, smoothedFrames, snap, nearSide, thresholds)
        }
        // A count-only set carries no measured reps downstream: no speeds, no form rules, no trends.
        val reportedSnap = if (countOnlyReps != null && snap.completedReps.isNotEmpty()) {
            snap.copy(repCount = 0, failedRepCount = 0, completedReps = emptyList())
        } else {
            snap
        }

        val firstRecordingMs = smoothedFrames.first().timestampMs
        val lastRecordingMs = max(firstRecordingMs, smoothedFrames.last().timestampMs)

        // Never let a post-set static setup detection or partial count-only fragment chop off an
        // unsegmented or poorly tracked set (REC-2 / REC-5): keep the full recording when no measured
        // reps survived so Gemini always receives every rep in the clip.
        val hasMeasuredReps = reportedSnap.completedReps.isNotEmpty()
        val setStartRawMs = if (hasMeasuredReps) {
            val firstRepStartMs = reportedSnap.completedReps.first().phaseTimestamps.repStartMs
            val setupStartMs = reportedSnap.firstStaticSetupTimestampMs?.takeIf { it <= firstRepStartMs }
            setupStartMs ?: firstRepStartMs
        } else {
            firstRecordingMs
        }.coerceIn(firstRecordingMs, lastRecordingMs)

        val setEndRawMs = if (hasMeasuredReps) {
            reportedSnap.lastRepEndTimestampMs
                ?: reportedSnap.completedReps.last().phaseTimestamps.repEndMs
        } else {
            lastRecordingMs
        }.coerceIn(setStartRawMs, lastRecordingMs)

        val leadInMs = (thresholds.leadInSecondsFor(liftType) * 1000.0).roundToLong()
        val leadOutMs = (thresholds.leadOutSec * 1000.0).roundToLong()

        // REC-2 / REC-3 (owner decision 2026-11-21; tightened in M_TRIM2):
        // The stored clip must never drop a missed rep at either end, so any separate sustained start-posture
        // island (>= segTrimMinIslandSec separated by > segTrimIslandGapSec of movement/occlusion from the
        // measured reps) still pulls the clip outward (and keeps segMissedRepTailSec on a trailing missed rep,
        // M_TRIM1). Conversely, an unbroken static setup hold before Rep 1 (e.g. 15–23 s strapping into a
        // deadlift) or continuous standing after re-racking belongs to the same start-posture island as the
        // first/last measured rep and is anchored tightly to [firstRepStartMs - leadIn, setEndRawMs + leadOut]
        // so long sets stay under the 60 s 8-fps boundary and cut wasted video tokens.
        val firstRepStartMs = if (hasMeasuredReps) {
            reportedSnap.completedReps.first().phaseTimestamps.repStartMs.coerceIn(firstRecordingMs, lastRecordingMs)
        } else {
            firstRecordingMs
        }
        val lastRepEndMs = if (hasMeasuredReps) {
            reportedSnap.completedReps.last().phaseTimestamps.repEndMs.coerceIn(firstRepStartMs, lastRecordingMs)
        } else {
            lastRecordingMs
        }
        // M_TRIM3 (REC-2 / REC-3): from directly behind (FRONT_REAR), projected 2D leg angles stay >= 148°
        // even at the bottom of a squat, so isLiftStartPosture alone stays true right through a missed squat
        // and merges it into the standing island. Require the hip to stay near standing height for squat islands.
        val minStandingSquatHipHeightCm = if (liftType == LiftType.BACK_SQUAT && hasMeasuredReps && scalePxPerCm > 0.0) {
            val refReps = reportedSnap.completedReps.filter { it.counted && !it.isFailedRep }
                .ifEmpty { reportedSnap.completedReps }
            val repMaxHips = mutableListOf<Double>()
            val repHipRoms = mutableListOf<Double>()
            for (rep in refReps) {
                val hips = rep.frames.mapNotNull { hipHeightCmOf(it, nearSide, scalePxPerCm, thresholds) }
                if (hips.isNotEmpty()) {
                    val hi = hips.max()
                    val lo = hips.min()
                    repMaxHips += hi
                    repHipRoms += (hi - lo)
                }
            }
            val medianHipRom = medianDouble(repHipRoms)
            val standingHipCm = medianDouble(repMaxHips)
            if (repMaxHips.isNotEmpty() && medianHipRom >= SQUAT_ISLAND_MIN_HIP_ROM_CM) {
                standingHipCm - max(SQUAT_ISLAND_MIN_DROP_CM, SQUAT_ISLAND_DROP_ROM_FRACTION * medianHipRom)
            } else {
                null
            }
        } else {
            null
        }
        val atBarTimesMs = if (hasMeasuredReps) {
            smoothedFrames.asSequence()
                .filter { f ->
                    if (f.numPosesDetected < 1 || !stateMachine.isLiftStartPosture(f)) return@filter false
                    val floor = minStandingSquatHipHeightCm ?: return@filter true
                    val hipCm = hipHeightCmOf(f, nearSide, scalePxPerCm, thresholds) ?: return@filter true
                    hipCm >= floor
                }
                .map { it.timestampMs }
                .toList()
        } else {
            emptyList()
        }
        val trimIslandGapMs = (thresholds.segTrimIslandGapSec.coerceAtLeast(0.0) * 1000.0).roundToLong()
        val trimMinIslandMs = (thresholds.segTrimMinIslandSec.coerceAtLeast(0.0) * 1000.0).roundToLong()

        val trimAnchorStartMs: Long
        val trimAnchorEndMs: Long
        val trailingSetupAnchorMs: Long?
        if (!hasMeasuredReps) {
            trimAnchorStartMs = firstRecordingMs
            trimAnchorEndMs = lastRecordingMs
            trailingSetupAnchorMs = null
        } else if (trimIslandGapMs <= 0L) {
            trimAnchorStartMs = min(setStartRawMs, atBarTimesMs.firstOrNull() ?: setStartRawMs)
            val lastAtBarMs = atBarTimesMs.lastOrNull()
            trimAnchorEndMs = max(setEndRawMs, lastAtBarMs ?: setEndRawMs)
            trailingSetupAnchorMs = lastAtBarMs
        } else {
            val islands = buildStartPostureIslands(atBarTimesMs, trimIslandGapMs)

            val setupIslandStartMs = islands
                .filter { (startMs, endMs) ->
                    startMs <= firstRepStartMs + trimIslandGapMs && endMs >= firstRepStartMs - trimIslandGapMs
                }
                .minOfOrNull { it.first }
                ?: firstRepStartMs
            val earliestSeparatePreIslandStartMs = islands
                .firstOrNull { (startMs, endMs) ->
                    endMs < setupIslandStartMs - trimIslandGapMs && (endMs - startMs) >= trimMinIslandMs
                }?.first
            trimAnchorStartMs = min(firstRepStartMs, earliestSeparatePreIslandStartMs ?: firstRepStartMs)

            val finishIslandEndMs = islands
                .filter { (startMs, endMs) ->
                    startMs <= lastRepEndMs + trimIslandGapMs && endMs >= lastRepEndMs - trimIslandGapMs
                }
                .maxOfOrNull { it.second }
                ?: lastRepEndMs
            val latestSeparatePostIslandEndMs = islands
                .lastOrNull { (startMs, endMs) ->
                    startMs > finishIslandEndMs + trimIslandGapMs && (endMs - startMs) >= trimMinIslandMs
                }?.second
            trimAnchorEndMs = max(lastRepEndMs, latestSeparatePostIslandEndMs ?: lastRepEndMs)
            trailingSetupAnchorMs = latestSeparatePostIslandEndMs
        }

        val trailingSetupGapMs = (thresholds.segTrailingSetupGapSec.coerceAtLeast(0.0) * 1000.0).roundToLong()
        val missedRepTailMs = (thresholds.segMissedRepTailSec.coerceAtLeast(0.0) * 1000.0).roundToLong()
        // M_TRIM1 (REC-2 / REC-3 / SEG-4): when the lifter is still seen set up at the bar in a separate
        // trailing island well past the last body-tracked rep (e.g. a paused deadlift where body tracking
        // missed trailing reps), trailingSetupAnchorMs marks the start of a missed rep, not its end; keeping
        // only leadOutSec (2 s) chops off the rep mid-pull.
        val trailingRefEndMs = if (trimIslandGapMs <= 0L) setEndRawMs else lastRepEndMs
        val lastCompletedRep = reportedSnap.completedReps.lastOrNull()
        val trailingIncompleteRep = lastCompletedRep != null && (lastCompletedRep.isFailedRep || !lastCompletedRep.counted)
        val effectiveLeadOutMs = if (
            hasMeasuredReps && (
                trailingIncompleteRep || (
                    trailingSetupAnchorMs != null &&
                        trailingSetupAnchorMs > trailingRefEndMs + trailingSetupGapMs
                    )
                )
        ) {
            max(leadOutMs, missedRepTailMs)
        } else {
            leadOutMs
        }

        val requestedTrimStartRawMs = max(firstRecordingMs, trimAnchorStartMs - leadInMs)
        val requestedTrimEndRawMs = max(requestedTrimStartRawMs, min(lastRecordingMs, trimAnchorEndMs + effectiveLeadOutMs))

        val classifications = smoothedFrames.map { f ->
            when {
                f.timestampMs < setStartRawMs -> RecordingSegmentClass.PRE
                f.timestampMs <= setEndRawMs -> RecordingSegmentClass.SET
                else -> RecordingSegmentClass.POST
            }
        }

        return LocalizedSetResult(
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            setStartRawMs = setStartRawMs,
            setEndRawMs = setEndRawMs,
            requestedTrimStartRawMs = requestedTrimStartRawMs,
            requestedTrimEndRawMs = requestedTrimEndRawMs,
            frameClassifications = classifications,
            smoothedFrames = smoothedFrames,
            stateMachineSnapshot = reportedSnap,
            countOnlyReps = countOnlyReps
        )
    }

    /**
     * Owner decision 2026-11-16 & 2026-11-17 (SEG-2 / POSE-13 / CUE-7):
     * A squat set in which the camera kept losing the lifter — or a bench set whose tracking was lost
     * too often or whose wrist positions flipped onto foreground knees (impossible ROM > segBenchMaxPlausibleRomCm) —
     * is reported as count-only so bogus speeds and false form flags are never shown.
     */
    private fun poorlyTrackedSetCount(
        liftType: LiftType,
        sanitizedRawFrames: List<PoseFrame>,
        smoothedFrames: List<PoseFrame>,
        snap: StateMachineSnapshot,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): CountOnlyRepEstimate? {
        val counted = snap.completedReps.filter { it.counted && !it.isFailedRep }
        if (counted.isEmpty()) return null
        if (liftType == LiftType.OVERHEAD_PRESS) {
            // OPS-5: the reps were followed but the lifter's size in the picture cannot be judged: keep the
            // count, show no distance or speed.
            if (StandingSize.canBeJudged(sanitizedRawFrames, thresholds)) return null
            return CountOnlyRepEstimate(
                repCount = counted.size,
                reps = counted.map { CountOnlyRep(startMs = it.phaseTimestamps.repStartMs, endMs = it.phaseTimestamps.repEndMs) },
                sizeNotJudged = true
            )
        }
        if (liftType != LiftType.BACK_SQUAT && liftType != LiftType.BENCH_PRESS) return null
        val setStartMs = counted.first().phaseTimestamps.repStartMs
        val setEndMs = counted.last().phaseTimestamps.repEndMs
        val inSet = smoothedFrames.filter { it.timestampMs in setStartMs..setEndMs }
        if (inSet.isEmpty()) return null
        val lostFraction = inSet.count { !isTracked(it, liftType, nearSide, thresholds) }.toDouble() / inSet.size

        if (liftType == LiftType.BENCH_PRESS) {
            val sortedRoms = counted.map { it.romCm }.sorted()
            val medianRomCm = if (sortedRoms.size % 2 == 1) {
                sortedRoms[sortedRoms.size / 2]
            } else {
                (sortedRoms[sortedRoms.size / 2 - 1] + sortedRoms[sortedRoms.size / 2]) * 0.5
            }
            val implausibleRom = medianRomCm > thresholds.segBenchMaxPlausibleRomCm
            // If only 1 isolated rep survived inside a long recording where tracking was mostly lost
            // (e.g. pure side-view 55 lb plate blocking 12s of an 8-rep set), do not pretend that 1 rep
            // is the whole set or trim away the remaining reps.
            val overallLostFraction = if (smoothedFrames.isNotEmpty()) {
                smoothedFrames.count { !isTracked(it, liftType, nearSide, thresholds) }.toDouble() / smoothedFrames.size
            } else {
                0.0
            }
            val isolatedFragmentInLostRecording = counted.size <= 1 &&
                (smoothedFrames.last().timestampMs - smoothedFrames.first().timestampMs) >= 12_000L &&
                overallLostFraction >= thresholds.segPoorTrackingLostFraction * 1.5
            val poorlyTracked = implausibleRom ||
                lostFraction >= thresholds.segPoorTrackingLostFraction ||
                isolatedFragmentInLostRecording
            if (!poorlyTracked) return null
            val reportedLost = max(lostFraction, if (isolatedFragmentInLostRecording) overallLostFraction else 0.0)
            // When tracking was lost often on bench, prefer the dedicated cycle counter (which ignores
            // pre-unrack wiggles and post-set sit-ups) over noisy state-machine fragments.
            if (!implausibleRom) {
                val cycleEstimate = CountOnlyRepCounter.estimate(sanitizedRawFrames, liftType, nearSide, thresholds)
                if (cycleEstimate != null && cycleEstimate.repCount > 0) {
                    return cycleEstimate.copy(lostTrackingFraction = reportedLost)
                }
            }
            return CountOnlyRepEstimate(
                repCount = counted.size,
                reps = counted.map { CountOnlyRep(startMs = it.phaseTimestamps.repStartMs, endMs = it.phaseTimestamps.repEndMs) },
                lostTrackingFraction = reportedLost
            )
        }

        // Longest stretch without a tracked frame inside any one rep (descent to lockout)
        val longestGapInRepMs = counted.maxOf { rep ->
            val fromMs = rep.phaseTimestamps.eccentricStartMs
            val toMs = rep.phaseTimestamps.lockoutMs
            var lastSeenMs = fromMs
            var longestMs = 0L
            for (frame in rep.frames) {
                if (frame.timestampMs !in fromMs..toMs) continue
                longestMs = max(longestMs, frame.timestampMs - lastSeenMs)
                lastSeenMs = frame.timestampMs
            }
            max(longestMs, toMs - lastSeenMs)
        }
        val poorlyTracked = lostFraction >= thresholds.segPoorTrackingLostFraction ||
            longestGapInRepMs >= (thresholds.segPoorTrackingMaxGapSec * 1000.0).roundToLong()
        if (!poorlyTracked) return null
        return CountOnlyRepEstimate(
            repCount = counted.size,
            reps = counted.map { CountOnlyRep(startMs = it.phaseTimestamps.repStartMs, endMs = it.phaseTimestamps.repEndMs) },
            lostTrackingFraction = lostFraction
        )
    }

    private const val SQUAT_ISLAND_MIN_HIP_ROM_CM = 15.0
    private const val SQUAT_ISLAND_MIN_DROP_CM = 12.0
    private const val SQUAT_ISLAND_DROP_ROM_FRACTION = 0.45

    private fun hipHeightCmOf(
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): Double? {
        if (frame.numPosesDetected < 1 || scalePxPerCm <= 0.0) return null
        val hip = Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(nearSide.opposite()),
            thresholds
        ) ?: return null
        return (frame.frameHeightPx - hip.pointPx.y) / scalePxPerCm
    }

    private fun medianDouble(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5
    }

    private fun isTracked(frame: PoseFrame, liftType: LiftType, nearSide: BodySide, thresholds: ThresholdConfig): Boolean {
        if (frame.numPosesDetected < 1) return false
        return if (liftType == LiftType.BENCH_PRESS) {
            Geometry.barProxy(frame, nearSide, thresholds) != null
        } else {
            Geometry.effectiveJoint2D(
                frame,
                SideLandmarkIndices.hip(nearSide),
                SideLandmarkIndices.hip(nearSide.opposite()),
                thresholds
            ) != null
        }
    }

    /**
     * Groups monotonically ordered start-posture timestamps into continuous islands separated by gaps
     * strictly greater than [gapMs].
     */
    internal fun buildStartPostureIslands(
        atBarTimesMs: List<Long>,
        gapMs: Long
    ): List<Pair<Long, Long>> {
        if (atBarTimesMs.isEmpty()) return emptyList()
        val islands = mutableListOf<Pair<Long, Long>>()
        var runStart = atBarTimesMs.first()
        var runEnd = runStart
        for (i in 1 until atBarTimesMs.size) {
            val t = atBarTimesMs[i]
            if (t - runEnd > gapMs) {
                islands += runStart to runEnd
                runStart = t
                runEnd = t
            } else {
                runEnd = t
            }
        }
        islands += runStart to runEnd
        return islands
    }

    /**
     * Strips any leading pre-reset camera frames emitted before the recording presentation clock
     * origin reset (e.g. `[56938ms, 0ms, 33ms, ...]`) and enforces non-decreasing timestamps.
     */
    fun sanitizeMonotonicRecordingFrames(rawFrames: List<PoseFrame>): List<PoseFrame> {
        if (rawFrames.size < 2) return rawFrames
        var lastResetIdx = 0
        val earlySearchLimit = min(rawFrames.lastIndex, 30)
        for (i in 1..earlySearchLimit) {
            if (rawFrames[i].timestampMs + 500L < rawFrames[i - 1].timestampMs) {
                lastResetIdx = i
            }
        }
        val sliced = if (lastResetIdx > 0 && rawFrames.size - lastResetIdx >= 2) {
            rawFrames.subList(lastResetIdx, rawFrames.size)
        } else {
            rawFrames
        }
        var monotonicFloor = sliced.first().timestampMs.coerceAtLeast(0L)
        return sliced.mapIndexed { idx, pf ->
            val cleanTs = max(monotonicFloor, pf.timestampMs)
            monotonicFloor = cleanTs
            if (cleanTs == pf.timestampMs && pf.frameIndex == idx) {
                pf
            } else {
                pf.copy(frameIndex = idx, timestampMs = cleanTs)
            }
        }
    }
}
