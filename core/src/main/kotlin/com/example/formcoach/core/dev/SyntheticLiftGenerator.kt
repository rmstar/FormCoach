package com.example.formcoach.core.dev

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@Serializable
enum class Anthropometry(
    val heightCm: Double,
    val shankCm: Double,
    val thighCm: Double,
    val torsoCm: Double,
    val upperArmCm: Double,
    val forearmCm: Double,
    val footLengthCm: Double
) {
    SHORT(162.0, 38.0, 39.0, 48.0, 28.0, 24.0, 24.0),
    AVERAGE(175.0, 42.0, 43.0, 52.0, 31.0, 26.0, 26.0),
    TALL(190.0, 47.0, 48.0, 56.0, 34.0, 29.0, 29.0)
}

@Serializable
data class FaultInjection(
    val faultId: String,
    val magnitude: Double,
    val targetRepNumbers: Set<Int> = emptySet() // empty = all reps
) {
    fun appliesToRep(repNum: Int): Boolean = targetRepNumbers.isEmpty() || repNum in targetRepNumbers
}

@Serializable
data class SyntheticSetSpec(
    val liftType: LiftType,
    val variant: LiftVariant = defaultVariantFor(liftType),
    val anthropometry: Anthropometry = Anthropometry.AVERAGE,
    val repCount: Int = 3,
    val fps: Int = 30,
    val leadInSec: Double = 0.0,
    val leadOutSec: Double = 1.0,
    val includeTorsoCloseUpInLeadIn: Boolean = false,
    val includePasserByInLeadIn: Boolean = false,
    val includeUnrackWalkoutInLeadIn: Boolean = false,
    val setupHoldSec: Double = 1.2,
    val eccentricSec: Double = 1.0,
    val bottomDwellSec: Double = 0.28,
    val concentricSec: Double = 1.0,
    val lockoutHoldSec: Double = 0.35,
    val interRepPauseSec: Double = 1.0,
    val scalePxPerCm: Double = 3.5,
    val frameWidthPx: Int = 1280,
    val frameHeightPx: Int = 720,
    val nearSide: BodySide = BodySide.LEFT,
    val cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE,
    val noiseJitterCm: Double = 0.0,
    val randomSeed: Int = 42,
    val dropoutFrameRanges: List<Pair<Int, Int>> = emptyList(),
    val twoPersonFrameRanges: List<Pair<Int, Int>> = emptyList(),
    val failedRepNumbers: Set<Int> = emptySet(),
    val walkOffAfterRep: Int? = null,
    val velocityDecayLastRepFraction: Double = 0.0,
    val injectedFaults: List<FaultInjection> = emptyList()
) {
    companion object {
        fun defaultVariantFor(liftType: LiftType): LiftVariant = when (liftType) {
            LiftType.DEADLIFT -> LiftVariant.CONVENTIONAL
            LiftType.BACK_SQUAT -> LiftVariant.HIGH_BAR
            LiftType.BENCH_PRESS -> LiftVariant.FLAT_BENCH
            LiftType.OVERHEAD_PRESS -> LiftVariant.STRICT_PRESS
        }
    }
}

/**
 * DEV-9 (SEG-8): one stretch of [SyntheticLiftGenerator.generateDeadliftMoves]: the lifter moves to [toDepth] over
 * [seconds]. Depth 0.0 is standing with the bar; 1.0 is the start position of a pull from the floor; about 0.6
 * puts the hands at the knees.
 */
data class DeadliftMove(val toDepth: Double, val seconds: Double)

/**
 * DEV-9: Pure-Kotlin parametric 2-D/3-D synthetic lift generator producing landmark streams
 * in the DEV-1 format across anthropometries, lead-in/lead-out scenarios, dropout bursts,
 * and fault injections.
 */
object SyntheticLiftGenerator {

    fun generateStreamFile(
        spec: SyntheticSetSpec,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): LandmarkStreamFile {
        val rawFrames = generateRawFrames(spec)
        val smoother = PoseFrameSmoother(thresholds)
        val recordedFrames = rawFrames.map { raw ->
            val smoothed = smoother.smooth(raw)
            val framing = FramingEvaluator.evaluate(smoothed, spec.liftType, spec.nearSide, thresholds)
            RecordedLandmarkFrame(
                rawFrame = raw,
                smoothedFrame = smoothed,
                framingStatus = framing
            )
        }
        return LandmarkStreamFile(
            liftType = spec.liftType,
            variant = spec.variant,
            nearSide = spec.nearSide,
            scalePxPerCm = spec.scalePxPerCm,
            profileHeightCm = spec.anthropometry.heightCm,
            recordingFps = spec.fps,
            frames = recordedFrames,
            expectedFaultIds = spec.injectedFaults.map { it.faultId }
        )
    }

    fun generateRawFrames(spec: SyntheticSetSpec): List<PoseFrame> {
        val rng = Random(spec.randomSeed)
        val frames = mutableListOf<PoseFrame>()
        var currentFrameIdx = 0

        fun addPose(poseBuilder: (Int, Long) -> PoseFrame) {
            val tsMs = ((currentFrameIdx * 1000.0) / spec.fps).roundToInt().toLong()
            var f = poseBuilder(currentFrameIdx, tsMs)

            // Apply dropout bursts if configured
            val inDropout = spec.dropoutFrameRanges.any { currentFrameIdx in it.first..it.second }
            if (inDropout) {
                f = f.copy(
                    imageLandmarks = f.imageLandmarks.map { it.copy(visibility = 0.1) },
                    worldLandmarks = f.worldLandmarks.map { it.copy(visibility = 0.1) }
                )
            }

            // Apply two-person indicator if configured
            val inTwoPerson = spec.twoPersonFrameRanges.any { currentFrameIdx in it.first..it.second }
            if (inTwoPerson) {
                f = f.copy(numPosesDetected = 2)
            }

            frames += f
            currentFrameIdx += 1
        }

        // 1. Lead-in frames (REC-1, REC-2, REC-7)
        val leadInFrames = (spec.leadInSec * spec.fps).roundToInt()
        for (i in 0 until leadInFrames) {
            val frac = if (leadInFrames > 1) i.toDouble() / (leadInFrames - 1) else 0.0
            addPose { idx, ts ->
                buildLeadInFrame(idx, ts, frac, spec)
            }
        }

        // 2. Initial static setup window (SEG-1)
        val setupFramesCount = (spec.setupHoldSec * spec.fps).roundToInt().coerceAtLeast(25)
        for (i in 0 until setupFramesCount) {
            addPose { idx, ts ->
                buildLiftFrame(
                    frameIdx = idx,
                    timestampMs = ts,
                    spec = spec,
                    repNumber = 1,
                    phase = SynthPhase.SETUP,
                    phaseProgress = i.toDouble() / setupFramesCount.coerceAtLeast(1),
                    rng = rng
                )
            }
        }

        // 3. Reps
        for (repNum in 1..spec.repCount) {
            val isFailed = repNum in spec.failedRepNumbers
            val isLastRepWithFatigue = repNum == spec.repCount && spec.velocityDecayLastRepFraction > 0.0
            val concMultiplier = if (isLastRepWithFatigue) {
                1.0 / (1.0 - spec.velocityDecayLastRepFraction).coerceAtLeast(0.3)
            } else {
                1.0
            }

            val sq5Fault = spec.injectedFaults.firstOrNull { it.faultId == "SQ-5" && it.appliesToRep(repNum) }
            val effectiveEccSec = sq5Fault?.magnitude ?: spec.eccentricSec
            val bp5Fault = spec.injectedFaults.firstOrNull { it.faultId == "BP-5" && it.appliesToRep(repNum) }
            val effectiveDwellSec = bp5Fault?.let { it.magnitude / 1000.0 } ?: spec.bottomDwellSec

            val eccFramesCount = (effectiveEccSec * spec.fps).roundToInt().coerceAtLeast(5)
            val dwellFramesCount = when {
                bp5Fault != null && bp5Fault.magnitude < 80.0 -> 0
                bp5Fault != null && spec.variant == LiftVariant.PAUSED_BENCH ->
                    (effectiveDwellSec * spec.fps).roundToInt().coerceAtLeast(2)
                sq5Fault != null && sq5Fault.magnitude < 0.60 -> 1
                spec.liftType == LiftType.BENCH_PRESS && spec.variant == LiftVariant.PAUSED_BENCH ->
                    (maxOf(effectiveDwellSec, 0.62) * spec.fps).roundToInt().coerceAtLeast(19)
                spec.liftType == LiftType.BENCH_PRESS && bp5Fault == null && spec.bottomDwellSec <= 0.30 ->
                    6
                spec.liftType == LiftType.BACK_SQUAT && spec.variant.isBoxSquat ->
                    (maxOf(effectiveDwellSec, 0.58) * spec.fps).roundToInt().coerceAtLeast(16)
                spec.liftType == LiftType.BACK_SQUAT ->
                    if (spec.bottomDwellSec > 0.35) (spec.bottomDwellSec * spec.fps).roundToInt() else 5
                else -> (effectiveDwellSec * spec.fps).roundToInt().coerceAtLeast(6) + 3
            }
            val concFramesCount = (spec.concentricSec * concMultiplier * spec.fps).roundToInt().coerceAtLeast(8)
            val lockFramesCount = (spec.lockoutHoldSec * spec.fps).roundToInt().coerceAtLeast(6)

            when (spec.liftType) {
                LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS -> {
                    // Concentric -> Lockout -> Eccentric
                    for (i in 0 until concFramesCount) {
                        val p = i.toDouble() / (concFramesCount - 1).coerceAtLeast(1)
                        val effectiveP = if (isFailed) (if (p <= 0.5) p else 1.0 - p) else p
                        addPose { idx, ts ->
                            buildLiftFrame(idx, ts, spec, repNum, SynthPhase.CONCENTRIC, effectiveP, rng)
                        }
                    }
                    if (!isFailed) {
                        for (i in 0 until lockFramesCount) {
                            val p = i.toDouble() / (lockFramesCount - 1).coerceAtLeast(1)
                            addPose { idx, ts ->
                                buildLiftFrame(idx, ts, spec, repNum, SynthPhase.LOCKOUT, p, rng)
                            }
                        }
                        for (i in 0 until eccFramesCount) {
                            val p = i.toDouble() / (eccFramesCount - 1).coerceAtLeast(1)
                            addPose { idx, ts ->
                                buildLiftFrame(idx, ts, spec, repNum, SynthPhase.ECCENTRIC, p, rng)
                            }
                        }
                    }
                }

                LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> {
                    // Eccentric -> Bottom/Touch -> Concentric -> Lockout
                    for (i in 0 until eccFramesCount) {
                        val p = i.toDouble() / (eccFramesCount - 1).coerceAtLeast(1)
                        addPose { idx, ts ->
                            buildLiftFrame(idx, ts, spec, repNum, SynthPhase.ECCENTRIC, p, rng)
                        }
                    }
                    for (i in 0 until dwellFramesCount) {
                        val p = i.toDouble() / (dwellFramesCount - 1).coerceAtLeast(1)
                        addPose { idx, ts ->
                            buildLiftFrame(idx, ts, spec, repNum, SynthPhase.BOTTOM, p, rng)
                        }
                    }
                    for (i in 0 until concFramesCount) {
                        val p = (i + 1).toDouble() / concFramesCount.coerceAtLeast(1)
                        val effectiveP = if (isFailed) (if (p <= 0.45) p else 0.90 - p) else p
                        addPose { idx, ts ->
                            buildLiftFrame(idx, ts, spec, repNum, SynthPhase.CONCENTRIC, effectiveP, rng)
                        }
                    }
                    if (!isFailed) {
                        for (i in 0 until lockFramesCount) {
                            val p = i.toDouble() / (lockFramesCount - 1).coerceAtLeast(1)
                            addPose { idx, ts ->
                                buildLiftFrame(idx, ts, spec, repNum, SynthPhase.LOCKOUT, p, rng)
                            }
                        }
                    }
                }
            }

            // Post-rep pause in start posture so the rep settles cleanly before next rep or walk-off
            val pauseSec = if (repNum < spec.repCount && spec.walkOffAfterRep != repNum) spec.interRepPauseSec else 0.4
            val pauseFramesCount = (pauseSec * spec.fps).roundToInt().coerceAtLeast(10)
            for (i in 0 until pauseFramesCount) {
                val p = i.toDouble() / (pauseFramesCount - 1).coerceAtLeast(1)
                addPose { idx, ts ->
                    buildLiftFrame(idx, ts, spec, (repNum + 1).coerceAtMost(spec.repCount), SynthPhase.SETUP, p, rng)
                }
            }

            if (spec.walkOffAfterRep == repNum) {
                val walkOffFrames = (9.0 * spec.fps).roundToInt()
                repeat(walkOffFrames) {
                    addPose { idx, ts ->
                        buildEmptyOrWalkOffFrame(idx, ts, spec)
                    }
                }
                return frames
            }
        }

        // 4. Lead-out frames
        val leadOutFrames = (spec.leadOutSec * spec.fps).roundToInt()
        repeat(leadOutFrames) {
            addPose { idx, ts ->
                buildEmptyOrWalkOffFrame(idx, ts, spec)
            }
        }

        return frames
    }

    /**
     * DEV-9 (SEG-8): a deadlift-family sequence the fixed rep loop of [generateRawFrames] cannot express: an RDL
     * done from the top, the bar taken from a rack, the bar put down. The lifter starts at [startDepth] and goes
     * through [moves] in order, each at a steady speed (a hold when the depth does not change). The poses are
     * those of the deadlift's lowering: a hip hinge down to about the knees, then the knees bend to the floor.
     */
    fun generateDeadliftMoves(
        spec: SyntheticSetSpec,
        moves: List<DeadliftMove>,
        startDepth: Double = 0.0
    ): List<PoseFrame> {
        val deadlift = spec.copy(liftType = LiftType.DEADLIFT)
        val rng = Random(spec.randomSeed)
        val frames = mutableListOf<PoseFrame>()
        var depth = startDepth.coerceIn(0.0, 1.0)
        for (move in moves) {
            val target = move.toDepth.coerceIn(0.0, 1.0)
            val count = (move.seconds * spec.fps).roundToInt().coerceAtLeast(1)
            for (i in 1..count) {
                val d = depth + (target - depth) * i / count
                val idx = frames.size
                val ts = ((idx * 1000.0) / spec.fps).roundToInt().toLong()
                frames += buildLiftFrame(idx, ts, deadlift, 1, SynthPhase.ECCENTRIC, d, rng)
            }
            depth = target
        }
        return frames
    }

    /**
     * DEV-9 (SEG-8): an RDL done from the top: standing with the bar, then [SyntheticSetSpec.repCount] reps down to
     * the knees and back up with a short rest standing after each. The set the camera screen plays for a
     * Straight-Leg / RDL when there is no live camera (TEST-1).
     */
    fun generateRdlFromTop(spec: SyntheticSetSpec): List<PoseFrame> = generateDeadliftMoves(
        spec,
        listOf(DeadliftMove(0.0, 1.5)) +
            List(spec.repCount) { listOf(DeadliftMove(0.6, 1.2), DeadliftMove(0.0, 1.0), DeadliftMove(0.0, 0.8)) }.flatten() +
            DeadliftMove(0.0, 1.0)
    )

    private enum class SynthPhase {
        SETUP,
        ECCENTRIC,
        BOTTOM,
        CONCENTRIC,
        LOCKOUT
    }

    private fun buildLeadInFrame(
        frameIdx: Int,
        timestampMs: Long,
        progress: Double,
        spec: SyntheticSetSpec
    ): PoseFrame {
        // First 25% of lead-in: torso close to lens (ankle/feet out of frame -> fails FRM-1) or empty frame
        if (spec.includeTorsoCloseUpInLeadIn && progress < 0.30) {
            val lms2d = MutableList(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.5, 0.5, 0.95) }
            // Put ankles out of frame (y = 1.15) so FRM-1 is false
            lms2d[LandmarkIndex.LEFT_ANKLE.index] = Landmark2D(0.5, 1.15, 0.2)
            lms2d[LandmarkIndex.RIGHT_ANKLE.index] = Landmark2D(0.5, 1.15, 0.2)
            val lms3d = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.9) }
            return PoseFrame(
                frameIndex = frameIdx,
                timestampMs = timestampMs,
                imageLandmarks = lms2d,
                worldLandmarks = lms3d,
                frameWidthPx = spec.frameWidthPx,
                frameHeightPx = spec.frameHeightPx,
                numPosesDetected = 1
            )
        }

        // Middle of lead-in: passer-by (numPosesDetected = 2 or walking across frame)
        if (spec.includePasserByInLeadIn && progress in 0.30..0.60) {
            val empty2d = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.02, 0.5, 0.3) }
            val empty3d = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.3) }
            return PoseFrame(
                frameIndex = frameIdx,
                timestampMs = timestampMs,
                imageLandmarks = empty2d,
                worldLandmarks = empty3d,
                frameWidthPx = spec.frameWidthPx,
                frameHeightPx = spec.frameHeightPx,
                numPosesDetected = 2
            )
        }

        // Unrack + walkout or walking to bar: hands down at sides (not in setup posture yet) and moving horizontally
        if (spec.includeUnrackWalkoutInLeadIn && progress in 0.60..0.85) {
            val walkOffsetCm = 25.0 + 18.0 * sin(timestampMs / 180.0)
            return buildWalkingFrameWithHandsDown(frameIdx, timestampMs, spec, walkOffsetCm)
        }

        // Default lead-in: no person in frame yet
        return buildEmptyOrWalkOffFrame(frameIdx, timestampMs, spec)
    }

    private fun buildEmptyOrWalkOffFrame(
        frameIdx: Int,
        timestampMs: Long,
        spec: SyntheticSetSpec
    ): PoseFrame {
        val lms2d = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.0, 0.0, 0.0) }
        val lms3d = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.0) }
        return PoseFrame(
            frameIndex = frameIdx,
            timestampMs = timestampMs,
            imageLandmarks = lms2d,
            worldLandmarks = lms3d,
            frameWidthPx = spec.frameWidthPx,
            frameHeightPx = spec.frameHeightPx,
            numPosesDetected = 0
        )
    }

    private fun buildWalkingFrameWithHandsDown(
        frameIdx: Int,
        timestampMs: Long,
        spec: SyntheticSetSpec,
        horizOffsetCm: Double
    ): PoseFrame {
        val base = buildLiftFrame(frameIdx, timestampMs, spec, 1, SynthPhase.LOCKOUT, 0.0, Random(0))
        val dxNorm = (horizOffsetCm * spec.scalePxPerCm) / spec.frameWidthPx
        val lms = base.imageLandmarks.map { it.copy(x = (it.x - dxNorm).coerceIn(0.01, 0.99)) }.toMutableList()
        val hipY = lms[LandmarkIndex.LEFT_HIP.index].y
        lms[LandmarkIndex.LEFT_WRIST.index] = lms[LandmarkIndex.LEFT_WRIST.index].copy(y = hipY)
        lms[LandmarkIndex.RIGHT_WRIST.index] = lms[LandmarkIndex.RIGHT_WRIST.index].copy(y = hipY)
        return base.copy(imageLandmarks = lms)
    }

    private fun buildLiftFrame(
        frameIdx: Int,
        timestampMs: Long,
        spec: SyntheticSetSpec,
        repNumber: Int,
        phase: SynthPhase,
        phaseProgress: Double,
        rng: Random
    ): PoseFrame {
        val anth = spec.anthropometry
        val scale = spec.scalePxPerCm
        val wPx = spec.frameWidthPx.toDouble()
        val hPx = spec.frameHeightPx.toDouble()

        fun faultMag(id: String): Double? =
            spec.injectedFaults.firstOrNull { it.faultId == id && it.appliesToRep(repNumber) }?.magnitude

        // Midfoot anchor at center-bottom of frame (passes FRM-1 & FRM-6 with >= 10% bottom margin)
        val midfootXCm = (wPx * 0.50) / scale
        val floorYCm = if (spec.liftType == LiftType.OVERHEAD_PRESS) {
            (hPx * 0.08) / scale
        } else {
            (hPx * 0.11) / scale
        }

        val heelXCm = midfootXCm - anth.footLengthCm * 0.5
        val toeXCm = midfootXCm + anth.footLengthCm * 0.5
        val ankleXCm = midfootXCm - anth.footLengthCm * 0.15
        val ankleYCm = floorYCm + 6.0

        var heelYCm = floorYCm
        val toeYCm = floorYCm

        var kneeXCm: Double
        var kneeYCm: Double
        var hipXCm: Double
        var hipYCm: Double
        var shoulderXCm: Double
        var shoulderYCm: Double
        var elbowXCm: Double
        var elbowYCm: Double
        var wristXCm: Double
        var wristYCm: Double
        var indexXCm: Double
        var indexYCm: Double
        var noseXCm: Double
        var noseYCm: Double

        when (spec.liftType) {
            LiftType.DEADLIFT -> {
                // Progress u: 0.0 = floor setup, 1.0 = standing lockout
                val u = when (phase) {
                    SynthPhase.SETUP -> 0.0
                    SynthPhase.CONCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                    SynthPhase.LOCKOUT -> 1.0
                    SynthPhase.ECCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
                    SynthPhase.BOTTOM -> 0.0
                }

                // Back angle at setup: default 32 deg; overridden by DL-4 or DL-5
                val startBackDeg = faultMag("DL-4") ?: faultMag("DL-5") ?: 32.0
                // DL-10 hyperextension at lockout (e.g. 15 deg behind vertical -> 105 deg from +x or trunk inclination -15)
                val lockoutLeanBackDeg = if (phase == SynthPhase.LOCKOUT) (faultMag("DL-10") ?: 0.0) else 0.0
                // DL-9 soft lockout (e.g. hip angle < 165)
                val dl9LockoutAngle = faultMag("DL-9")

                // DL-7: hips rise early -> hip rises faster than shoulder in first 40% of concentric
                val dl7Ratio = faultMag("DL-7")
                val hipU = when {
                    phase == SynthPhase.CONCENTRIC && dl7Ratio != null && u <= 0.5 ->
                        (u * (dl7Ratio / 1.35)).coerceAtMost(0.95)
                    phase == SynthPhase.ECCENTRIC -> {
                        val dl11EarlyBend = faultMag("DL-11")
                        if (dl11EarlyBend == null && phaseProgress <= 0.70) {
                            // Clean hip hinge: hips stay high while bar descends past knee height
                            1.0 - phaseProgress * 0.08
                        } else if (dl11EarlyBend == null) {
                            0.944 - ((phaseProgress - 0.70) / 0.30) * 0.944
                        } else {
                            u
                        }
                    }
                    else -> u
                }
                val shoulderU = if (dl7Ratio != null && phase == SynthPhase.CONCENTRIC && u <= 0.5) {
                    (u * 0.65).coerceAtMost(0.95)
                } else {
                    u
                }

                // DL-11: knees-first descent -> on clean descent, knees stay extended until bar passes knee (phaseProgress > 0.70)
                val dl11EarlyBendDeg = faultMag("DL-11")
                val shinTiltDeg = when {
                    phase == SynthPhase.ECCENTRIC && phaseProgress <= 0.70 -> {
                        if (dl11EarlyBendDeg != null) dl11EarlyBendDeg * 0.45 else 0.2 * phaseProgress
                    }
                    else -> (1.0 - hipU) * 12.0
                }
                val shinRad = shinTiltDeg * PI / 180.0
                kneeXCm = ankleXCm + anth.shankCm * sin(shinRad)
                kneeYCm = ankleYCm + anth.shankCm * cos(shinRad)

                val setupHipYCm = kneeYCm + anth.thighCm * 0.55
                val lockHipYCm = ankleYCm + anth.shankCm + anth.thighCm - (if (dl9LockoutAngle != null && u > 0.85) 5.0 else 0.0)
                hipYCm = if (phase == SynthPhase.ECCENTRIC && dl11EarlyBendDeg != null && phaseProgress <= 0.70) {
                    kneeYCm + anth.thighCm * cos((dl11EarlyBendDeg * 0.45) * PI / 180.0)
                } else {
                    setupHipYCm + (lockHipYCm - setupHipYCm) * hipU
                }

                val currentBackDeg = if (dl7Ratio != null && dl7Ratio > 1.5 && phase == SynthPhase.CONCENTRIC && u in 0.15..0.55) {
                    (startBackDeg - 16.0).coerceAtLeast(5.0)
                } else if (dl9LockoutAngle != null && u > 0.85) {
                    90.0 - (180.0 - dl9LockoutAngle) * 0.55
                } else {
                    startBackDeg + (90.0 - startBackDeg) * shoulderU
                }
                val backRad = currentBackDeg * PI / 180.0
                val leanBackShiftCm = if (lockoutLeanBackDeg > 0.0) {
                    -anth.torsoCm * sin(lockoutLeanBackDeg * PI / 180.0)
                } else 0.0

                // Bar position (DL-1 at setup, DL-8 during concentric)
                val dl1Offset = if (phase == SynthPhase.SETUP || u < 0.15) (faultMag("DL-1") ?: 0.0) else 0.0
                val dl8Drift = if (phase == SynthPhase.CONCENTRIC && u in 0.15..0.85) (faultMag("DL-8") ?: 0.0) else 0.0
                wristXCm = midfootXCm + dl1Offset + dl8Drift

                // DL-2 / DL-3 shoulder offset at setup (default clean setup = +4.0 cm ahead of bar)
                val setupShoulderOffsetCm = faultMag("DL-2") ?: faultMag("DL-3") ?: 4.0
                val lockShoulderXCm = kneeXCm + leanBackShiftCm
                val setupShoulderXCm = wristXCm + setupShoulderOffsetCm
                shoulderXCm = setupShoulderXCm + (lockShoulderXCm - setupShoulderXCm) * shoulderU

                val softLockoutHipShift = if (dl9LockoutAngle != null && u > 0.85) {
                    val bendRad = ((180.0 - dl9LockoutAngle) * 0.5) * PI / 180.0
                    -anth.thighCm * sin(bendRad)
                } else 0.0
                hipXCm = if (lockoutLeanBackDeg > 0.0) {
                    kneeXCm
                } else if (phase == SynthPhase.ECCENTRIC && dl11EarlyBendDeg != null && phaseProgress <= 0.70) {
                    kneeXCm - anth.thighCm * sin((dl11EarlyBendDeg * 0.45) * PI / 180.0)
                } else if (phase == SynthPhase.ECCENTRIC && dl11EarlyBendDeg == null && phaseProgress <= 0.70) {
                    kneeXCm - 1.5 * phaseProgress
                } else {
                    (shoulderXCm - anth.torsoCm * cos(backRad)) * (1.0 - hipU) + (kneeXCm + softLockoutHipShift) * hipU
                }
                shoulderYCm = if (lockoutLeanBackDeg > 0.0) {
                    hipYCm + anth.torsoCm * cos(lockoutLeanBackDeg * PI / 180.0)
                } else {
                    hipYCm + anth.torsoCm * sin(backRad)
                }

                val startWristYCm = ankleYCm + 8.0
                val lockWristYCm = lockHipYCm - 4.0
                wristYCm = startWristYCm + (lockWristYCm - startWristYCm) * shoulderU

                // DL-6 bent arms at concentric start
                val dl6ElbowAngle = if (phase == SynthPhase.CONCENTRIC && u <= 0.30) faultMag("DL-6") else null
                if (dl6ElbowAngle != null) {
                    val halfSupplementRad = ((180.0 - dl6ElbowAngle) * 0.5) * PI / 180.0
                    val halfDist = kotlin.math.hypot(shoulderXCm - wristXCm, shoulderYCm - wristYCm) * 0.5
                    val bendOffsetCm = halfDist * kotlin.math.tan(halfSupplementRad)
                    elbowXCm = (shoulderXCm + wristXCm) * 0.5 + bendOffsetCm
                    elbowYCm = (shoulderYCm + wristYCm) * 0.5
                } else {
                    elbowXCm = (shoulderXCm + wristXCm) * 0.5
                    elbowYCm = (shoulderYCm + wristYCm) * 0.5
                }
                indexXCm = wristXCm
                indexYCm = wristYCm - 4.0
                noseXCm = shoulderXCm + 4.0
                noseYCm = shoulderYCm + 18.0
            }

            LiftType.BACK_SQUAT -> {
                // u: 0.0 = standing top, 1.0 = squat bottom
                val u = when (phase) {
                    SynthPhase.SETUP, SynthPhase.LOCKOUT -> 0.0
                    SynthPhase.ECCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                    SynthPhase.BOTTOM -> 1.0
                    SynthPhase.CONCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
                }

                // SQ-4 heels rising at bottom
                val sq4HeelRise = if (u > 0.7) (faultMag("SQ-4") ?: 0.0) else 0.0
                heelYCm = floorYCm + sq4HeelRise

                val maxShinForwardCm = if (spec.variant.isBoxSquat) 3.5 else 12.0
                val shinForwardCm = maxShinForwardCm * u
                kneeXCm = ankleXCm + shinForwardCm
                kneeYCm = ankleYCm + kotlin.math.sqrt((anth.shankCm * anth.shankCm - shinForwardCm * shinForwardCm).coerceAtLeast(10.0))

                // SQ-1 depth at bottom: positive depthBelowKneeCm means hip is LOWER than knee (smaller hipYCm from floor)
                val defaultDepthBelowKneeCm = if (spec.variant.isBoxSquat) 0.5 else 5.0
                val targetDepthBelowKneeCm = faultMag("SQ-1") ?: defaultDepthBelowKneeCm
                val bottomHipYCm = kneeYCm - targetDepthBelowKneeCm
                val sq6LockoutAngle = if (phase == SynthPhase.LOCKOUT || (phase == SynthPhase.CONCENTRIC && u < 0.25)) faultMag("SQ-6") else null
                val topHipYCm = ankleYCm + anth.shankCm + anth.thighCm

                // SQ-2 hips shoot up out of the hole
                val sq2Ratio = faultMag("SQ-2")
                val hipAscentProgress = 1.0 - u
                hipYCm = bottomHipYCm + (topHipYCm - bottomHipYCm) * hipAscentProgress

                val bottomTorsoTiltDeg = if (spec.variant == LiftVariant.LOW_BAR) 52.0 else 32.0
                val backDeg = if (sq6LockoutAngle != null) {
                    90.0 - (180.0 - sq6LockoutAngle)
                } else {
                    89.0 - bottomTorsoTiltDeg * (1.0 - hipAscentProgress)
                }
                val backRad = backDeg * PI / 180.0
                val sq3Or7Drift = if (u > 0.3) (faultMag("SQ-3") ?: faultMag("SQ-7") ?: 0.0) else 0.0
                val ssbShoulderAnchorOffsetCm = if (spec.variant.isSsb) -2.5 else 0.0

                val bottomBackRefDeg = 90.0 - bottomTorsoTiltDeg
                val bottomShoulderYCm = bottomHipYCm + anth.torsoCm * sin(bottomBackRefDeg * PI / 180.0)
                val topShoulderYCm = topHipYCm + anth.torsoCm * sin(88.0 * PI / 180.0)
                shoulderYCm = if (sq2Ratio != null && phase == SynthPhase.CONCENTRIC) {
                    val hipRiseSoFar = (hipYCm - bottomHipYCm).coerceAtLeast(0.0)
                    if (phaseProgress <= 0.55) {
                        bottomShoulderYCm + (hipRiseSoFar / sq2Ratio)
                    } else {
                        val midShoulderY = bottomShoulderYCm + ((topHipYCm - bottomHipYCm) * 0.55) / sq2Ratio
                        val remFrac = ((phaseProgress - 0.55) / 0.45).coerceIn(0.0, 1.0)
                        midShoulderY + (topShoulderYCm - midShoulderY) * remFrac
                    }
                } else {
                    hipYCm + anth.torsoCm * sin(backRad)
                }

                // Preserve true torso bone length horizontally so Low-Bar & SQ-2 forward lean produce realistic trunk angles!
                val torsoDy = (shoulderYCm - hipYCm).coerceIn(4.0, anth.torsoCm * 0.995)
                val torsoDx = kotlin.math.sqrt((anth.torsoCm * anth.torsoCm - torsoDy * torsoDy).coerceAtLeast(1.0))
                if (sq6LockoutAngle != null) {
                    hipXCm = kneeXCm - 14.0 * (1.0 - hipAscentProgress)
                    shoulderXCm = hipXCm + anth.torsoCm * cos(backRad)
                } else {
                    shoulderXCm = midfootXCm + ssbShoulderAnchorOffsetCm + sq3Or7Drift
                    hipXCm = shoulderXCm - torsoDx
                }

                if (spec.variant.isSsb) {
                    // Safety Squat Bar: hands hold the forward-projecting handles in front of sternum
                    wristXCm = shoulderXCm + 15.0
                    wristYCm = shoulderYCm - 12.0
                    elbowXCm = shoulderXCm + 9.0
                    elbowYCm = shoulderYCm - 21.0
                    indexXCm = wristXCm + 2.0
                    indexYCm = wristYCm + 3.0
                } else {
                    wristXCm = shoulderXCm
                    wristYCm = shoulderYCm - 2.0
                    elbowXCm = shoulderXCm - 6.0
                    elbowYCm = shoulderYCm - 14.0
                    indexXCm = wristXCm
                    indexYCm = wristYCm + 3.0
                }
                noseXCm = shoulderXCm + 4.0
                noseYCm = shoulderYCm + 12.0
            }

            LiftType.BENCH_PRESS -> {
                // Lying on bench: head at left (-x), feet at right (+x); caudal = +x (or down-right on INCLINE_BENCH)
                val benchYCm = floorYCm + 42.0
                val u = when (phase) {
                    SynthPhase.SETUP, SynthPhase.LOCKOUT -> 0.0 // lockout
                    SynthPhase.ECCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                    SynthPhase.BOTTOM -> 1.0 // chest touch
                    SynthPhase.CONCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
                }

                val inclineDeg = if (spec.variant == LiftVariant.INCLINE_BENCH) 30.0 else 0.0
                val incRad = inclineDeg * PI / 180.0
                val bp4HipRise = if (phase == SynthPhase.CONCENTRIC && phaseProgress in 0.2..0.85) (faultMag("BP-4") ?: 0.0) else 0.0

                if (inclineDeg > 0.0) {
                    hipXCm = midfootXCm + 16.0
                    hipYCm = benchYCm - 10.0 + bp4HipRise
                    shoulderXCm = hipXCm - anth.torsoCm * cos(incRad)
                    shoulderYCm = hipYCm + anth.torsoCm * sin(incRad)
                } else {
                    shoulderXCm = midfootXCm - 24.0
                    shoulderYCm = benchYCm
                    hipXCm = shoulderXCm + anth.torsoCm
                    hipYCm = benchYCm - 2.0 + bp4HipRise
                }

                kneeXCm = hipXCm + anth.thighCm * 0.85
                kneeYCm = (if (inclineDeg > 0.0) benchYCm - 12.0 else benchYCm - 6.0)

                // BP-1 touch caudal offset (default 12 cm on flat, 2.5 cm upper-chest on incline)
                val defaultTouchCaudalCm = if (inclineDeg > 0.0) 2.5 else 12.0
                val touchCaudalCm = faultMag("BP-1") ?: defaultTouchCaudalCm
                // BP-3 cranial travel from touch to lockout (default 8 cm on flat, 1.5 cm vertical path on incline)
                val defaultCranialTravelCm = if (inclineDeg > 0.0) 1.5 else 8.0
                val cranialTravelCm = faultMag("BP-3") ?: defaultCranialTravelCm
                val lockCaudalCm = touchCaudalCm - cranialTravelCm

                val currentCaudalCm = lockCaudalCm + (touchCaudalCm - lockCaudalCm) * u
                val torsoUx = cos(incRad)
                val torsoUy = -sin(incRad)
                val bp7ElbowAngle = if (phase == SynthPhase.LOCKOUT || (phase == SynthPhase.CONCENTRIC && u < 0.25)) faultMag("BP-7") else null
                val lockHeightAboveChestCm = anth.upperArmCm + anth.forearmCm - (if (bp7ElbowAngle != null) 4.0 else 0.5)
                val touchHeightAboveChestCm = 14.0
                val curHeightAboveChestCm = lockHeightAboveChestCm - (lockHeightAboveChestCm - touchHeightAboveChestCm) * u

                wristXCm = shoulderXCm + currentCaudalCm * torsoUx
                wristYCm = shoulderYCm + currentCaudalCm * torsoUy + curHeightAboveChestCm

                if (bp7ElbowAngle != null) {
                    val halfSupRad = ((180.0 - bp7ElbowAngle) * 0.5) * PI / 180.0
                    val halfDist = kotlin.math.hypot(shoulderXCm - wristXCm, shoulderYCm - wristYCm) * 0.5
                    elbowXCm = (shoulderXCm + wristXCm) * 0.5 + halfDist * kotlin.math.tan(halfSupRad)
                    elbowYCm = (shoulderYCm + wristYCm) * 0.5
                } else {
                    // BP-2 forearm verticality at touch
                    val bp2ForearmAngleDeg = if (u > 0.7) (faultMag("BP-2") ?: 3.0) else 2.0
                    val forearmRad = bp2ForearmAngleDeg * PI / 180.0
                    elbowXCm = wristXCm - anth.forearmCm * sin(forearmRad)
                    elbowYCm = wristYCm - anth.forearmCm * cos(forearmRad)
                }

                // BP-6 wrist extension (angle between E->W and W->Index)
                val bp6WristExtDeg = faultMag("BP-6") ?: 5.0
                val ewAngleRad = kotlin.math.atan2(wristYCm - elbowYCm, wristXCm - elbowXCm)
                val handAngleRad = ewAngleRad + (bp6WristExtDeg * PI / 180.0)
                indexXCm = wristXCm + 6.0 * cos(handAngleRad)
                indexYCm = wristYCm + 6.0 * sin(handAngleRad)

                noseXCm = shoulderXCm - 14.0
                noseYCm = shoulderYCm + 6.0
            }

            LiftType.OVERHEAD_PRESS -> {
                // u: 0.0 = rack setup, 1.0 = overhead lockout
                val u = when (phase) {
                    SynthPhase.SETUP -> 0.0
                    SynthPhase.CONCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                    SynthPhase.LOCKOUT -> 1.0
                    SynthPhase.ECCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
                    SynthPhase.BOTTOM -> 0.0
                }

                // OP-5 knee dip at start of concentric (or intentional leg drive on PUSH_PRESS)
                val defaultDipDeg = if (spec.variant == LiftVariant.PUSH_PRESS) 26.0 else 0.0
                val op5KneeDipDeg = if (phase == SynthPhase.CONCENTRIC && u in 0.02..0.35) {
                    faultMag("OP-5") ?: defaultDipDeg
                } else {
                    0.0
                }
                val dipHalfRad = (op5KneeDipDeg * 0.5) * PI / 180.0
                val legScale = 0.84
                kneeXCm = ankleXCm + (anth.shankCm * legScale) * sin(dipHalfRad)
                kneeYCm = ankleYCm + (anth.shankCm * legScale) * cos(dipHalfRad)

                hipXCm = ankleXCm
                hipYCm = kneeYCm + (anth.thighCm * legScale) * cos(dipHalfRad)

                // OP-1 layback during concentric
                val op1LaybackDeg = if (phase == SynthPhase.CONCENTRIC && u in 0.15..0.95) (faultMag("OP-1") ?: 3.0) else 1.0
                val laybackRad = op1LaybackDeg * PI / 180.0
                shoulderXCm = hipXCm - anth.torsoCm * sin(laybackRad)
                shoulderYCm = hipYCm + anth.torsoCm * cos(laybackRad)

                noseXCm = shoulderXCm + 2.0
                noseYCm = shoulderYCm + 14.0

                // OP-6 rack forward at setup; OP-2 bar forward in mid-range; OP-3 lockout offset (<90 = cm offset, >=90 = soft elbow deg)
                val op6RackOffset = if (phase == SynthPhase.SETUP || u < 0.15) (faultMag("OP-6") ?: 2.0) else 2.0
                val op2MidOffset = if (phase == SynthPhase.CONCENTRIC && u in 0.20..0.80) (faultMag("OP-2") ?: 1.5) else 0.0
                val rawOp3 = faultMag("OP-3")
                val op3SoftElbowDeg = if (rawOp3 != null && rawOp3 >= 90.0 && (phase == SynthPhase.LOCKOUT || u > 0.82)) rawOp3 else null
                val op3LockOffset = if (phase == SynthPhase.LOCKOUT || u > 0.85) {
                    if (rawOp3 != null && rawOp3 < 90.0) rawOp3 else 1.0
                } else {
                    1.0
                }

                wristXCm = when {
                    phase == SynthPhase.SETUP || u < 0.15 -> shoulderXCm + op6RackOffset
                    phase == SynthPhase.LOCKOUT || u > 0.85 -> shoulderXCm + op3LockOffset
                    else -> midfootXCm + op2MidOffset
                }

                val rackYCm = shoulderYCm + 2.0
                val lockYCm = shoulderYCm + anth.upperArmCm + anth.forearmCm - (if (op3SoftElbowDeg != null) 5.0 else 1.0)
                wristYCm = rackYCm + (lockYCm - rackYCm) * u

                // OP-4 elbows behind bar at start; OP-3 soft elbow bend at lockout
                val op4ElbowOffset = if (phase == SynthPhase.SETUP || u < 0.15) (faultMag("OP-4") ?: 3.0) else 0.0
                if (op3SoftElbowDeg != null) {
                    val halfSupRad = ((180.0 - op3SoftElbowDeg) * 0.5) * PI / 180.0
                    val halfDist = kotlin.math.hypot(shoulderXCm - wristXCm, shoulderYCm - wristYCm) * 0.5
                    elbowXCm = (shoulderXCm + wristXCm) * 0.5 + halfDist * kotlin.math.tan(halfSupRad)
                    elbowYCm = (shoulderYCm + wristYCm) * 0.5
                } else {
                    elbowXCm = if (phase == SynthPhase.SETUP || u < 0.15) {
                        wristXCm + op4ElbowOffset
                    } else {
                        (shoulderXCm + wristXCm) * 0.5
                    }
                    elbowYCm = if (phase == SynthPhase.SETUP || u < 0.15) {
                        shoulderYCm - 12.0
                    } else {
                        (shoulderYCm + wristYCm) * 0.5
                    }
                }

                indexXCm = wristXCm
                indexYCm = wristYCm + 4.0
            }
        }

        val jitterX = if (spec.noiseJitterCm > 0.0) (rng.nextDouble(-1.0, 1.0) * spec.noiseJitterCm) else 0.0
        val jitterY = if (spec.noiseJitterCm > 0.0) (rng.nextDouble(-1.0, 1.0) * spec.noiseJitterCm) else 0.0

        fun toNorm2D(xCm: Double, yCmFromBottom: Double, vis: Double = 0.96): Landmark2D {
            val pxX = (xCm + jitterX) * scale
            val pxY = hPx - (yCmFromBottom + jitterY) * scale
            return Landmark2D(
                x = (pxX / wPx).coerceIn(0.01, 0.99),
                y = (pxY / hPx).coerceIn(0.01, 0.99),
                visibility = vis
            )
        }

        fun toWorld3D(xCm: Double, yCmFromBottom: Double, zCm: Double = 0.0, vis: Double = 0.96): Landmark3D {
            return Landmark3D(
                x = ((xCm - hipXCm) + jitterX) / 100.0,
                y = ((hipYCm - yCmFromBottom) + jitterY) / 100.0, // downward positive in MediaPipe world coordinates
                z = zCm / 100.0,
                visibility = vis
            )
        }

        val lms2d = MutableList(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.5, 0.5, 0.90) }
        val lms3d = MutableList(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.90) }

        fun setPair(leftIdx: LandmarkIndex, rightIdx: LandmarkIndex, xCm: Double, yCm: Double) {
            val nearIsLeft = spec.nearSide == BodySide.LEFT
            val nearVis = 0.97
            val farVis = 0.82
            val l2Near = toNorm2D(xCm, yCm, nearVis)
            val l2Far = toNorm2D(xCm + 0.4, yCm + 0.3, farVis)
            val l3Near = toWorld3D(xCm, yCm, -8.0, nearVis)
            val l3Far = toWorld3D(xCm, yCm, 8.0, farVis)

            if (nearIsLeft) {
                lms2d[leftIdx.index] = l2Near
                lms2d[rightIdx.index] = l2Far
                lms3d[leftIdx.index] = l3Near
                lms3d[rightIdx.index] = l3Far
            } else {
                lms2d[rightIdx.index] = l2Near
                lms2d[leftIdx.index] = l2Far
                lms3d[rightIdx.index] = l3Near
                lms3d[leftIdx.index] = l3Far
            }
        }

        if (spec.cameraViewAngle == CameraViewAngle.FRONT_REAR && spec.liftType == LiftType.BACK_SQUAT) {
            val uFront = when (phase) {
                SynthPhase.SETUP, SynthPhase.LOCKOUT -> 0.0
                SynthPhase.ECCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                SynthPhase.BOTTOM -> 1.0
                SynthPhase.CONCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
            }
            val valgusDrop = if (uFront > 0.55) (faultMag("SQ-8") ?: 0.0) else 0.0
            val lateralHipShiftCm = if (uFront > 0.50) {
                (faultMag("SQ-11") ?: 0.0) * ((uFront - 0.50) / 0.50).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            // Facing camera: anatomical LEFT is at +X (viewer's right), anatomical RIGHT is at -X (viewer's left)
            val ankleHalfSpanCm = 21.0
            val hipHalfSpanCm = 14.0
            val shoulderHalfSpanCm = 19.5
            val baseKneeHalfSpanCm = 20.5
            val kneeHalfSpanCm = (baseKneeHalfSpanCm - ankleHalfSpanCm * valgusDrop).coerceAtLeast(4.0)

            fun setFrontBilateral(
                leftIdx: LandmarkIndex,
                rightIdx: LandmarkIndex,
                halfSpanCm: Double,
                centerShiftXCm: Double,
                yCm: Double,
                sagittalXCmFor3D: Double
            ) {
                lms2d[leftIdx.index] = toNorm2D(midfootXCm + centerShiftXCm + halfSpanCm, yCm, 0.96)
                lms2d[rightIdx.index] = toNorm2D(midfootXCm + centerShiftXCm - halfSpanCm, yCm, 0.96)
                lms3d[leftIdx.index] = toWorld3D(sagittalXCmFor3D, yCm, -halfSpanCm, 0.96)
                lms3d[rightIdx.index] = toWorld3D(sagittalXCmFor3D, yCm, halfSpanCm, 0.96)
            }

            lms2d[LandmarkIndex.NOSE.index] = toNorm2D(midfootXCm + lateralHipShiftCm * 0.5, noseYCm, 0.97)
            lms3d[LandmarkIndex.NOSE.index] = toWorld3D(noseXCm, noseYCm, 0.0, 0.97)

            setFrontBilateral(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER, shoulderHalfSpanCm, lateralHipShiftCm * 0.6, shoulderYCm, shoulderXCm)
            setFrontBilateral(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW, shoulderHalfSpanCm + 8.0, lateralHipShiftCm * 0.6, elbowYCm, elbowXCm)
            setFrontBilateral(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST, shoulderHalfSpanCm + 14.0, lateralHipShiftCm * 0.6, wristYCm, wristXCm)
            setFrontBilateral(LandmarkIndex.LEFT_INDEX, LandmarkIndex.RIGHT_INDEX, shoulderHalfSpanCm + 15.0, lateralHipShiftCm * 0.6, indexYCm, indexXCm)
            setFrontBilateral(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP, hipHalfSpanCm, lateralHipShiftCm, hipYCm, hipXCm)
            setFrontBilateral(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, kneeHalfSpanCm, lateralHipShiftCm * 0.3, kneeYCm, kneeXCm)
            setFrontBilateral(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE, ankleHalfSpanCm, 0.0, ankleYCm, ankleXCm)
            setFrontBilateral(LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, ankleHalfSpanCm - 1.5, 0.0, heelYCm, heelYCm.let { ankleXCm })
            setFrontBilateral(LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX, ankleHalfSpanCm + 2.5, 0.0, toeYCm, toeXCm)
        } else if (spec.cameraViewAngle == CameraViewAngle.FRONT_REAR && spec.liftType == LiftType.OVERHEAD_PRESS) {
            val uPress = when (phase) {
                SynthPhase.SETUP, SynthPhase.BOTTOM -> 0.0
                SynthPhase.CONCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                SynthPhase.LOCKOUT -> 1.0
                SynthPhase.ECCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
            }
            // OP-8 bilateral wrist tilt (+ = left hand higher / right lagging; - = right hand higher / left lagging)
            val op8TiltCm = if (uPress > 0.45) {
                (faultMag("OP-8") ?: 0.0) * ((uPress - 0.45) / 0.45).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val rawOp3 = faultMag("OP-3")
            val op3SoftElbowDeg = if (rawOp3 != null && rawOp3 >= 90.0 && uPress > 0.82) rawOp3 else null
            val ankleHalfSpanCm = 18.0
            val hipHalfSpanCm = 14.0
            val shoulderHalfSpanCm = 19.5
            val wristHalfSpanCm = 22.5
            val softBendOutCm = if (op3SoftElbowDeg != null) {
                val halfSupRad = ((180.0 - op3SoftElbowDeg) * 0.5) * PI / 180.0
                val halfDist = ((wristYCm - shoulderYCm).coerceAtLeast(10.0)) * 0.5
                halfDist * kotlin.math.tan(halfSupRad)
            } else {
                0.0
            }
            val elbowHalfSpanCm = if (uPress < 0.20) {
                23.5
            } else {
                ((shoulderHalfSpanCm + wristHalfSpanCm) * 0.5) + softBendOutCm
            }

            fun setFrontAsym(
                leftIdx: LandmarkIndex,
                rightIdx: LandmarkIndex,
                halfSpanCm: Double,
                leftYCm: Double,
                rightYCm: Double,
                sagittalXCmFor3D: Double
            ) {
                lms2d[leftIdx.index] = toNorm2D(midfootXCm + halfSpanCm, leftYCm, 0.96)
                lms2d[rightIdx.index] = toNorm2D(midfootXCm - halfSpanCm, rightYCm, 0.96)
                lms3d[leftIdx.index] = toWorld3D(sagittalXCmFor3D, leftYCm, -halfSpanCm, 0.96)
                lms3d[rightIdx.index] = toWorld3D(sagittalXCmFor3D, rightYCm, halfSpanCm, 0.96)
            }

            lms2d[LandmarkIndex.NOSE.index] = toNorm2D(midfootXCm, noseYCm, 0.97)
            lms3d[LandmarkIndex.NOSE.index] = toWorld3D(noseXCm, noseYCm, 0.0, 0.97)

            val leftWristY = wristYCm + op8TiltCm * 0.5
            val rightWristY = wristYCm - op8TiltCm * 0.5
            val leftElbowY = if (uPress < 0.20) elbowYCm else (shoulderYCm + leftWristY) * 0.5
            val rightElbowY = if (uPress < 0.20) elbowYCm else (shoulderYCm + rightWristY) * 0.5

            setFrontAsym(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER, shoulderHalfSpanCm, shoulderYCm, shoulderYCm, shoulderXCm)
            setFrontAsym(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW, elbowHalfSpanCm, leftElbowY, rightElbowY, elbowXCm)
            setFrontAsym(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST, wristHalfSpanCm, leftWristY, rightWristY, wristXCm)
            setFrontAsym(LandmarkIndex.LEFT_INDEX, LandmarkIndex.RIGHT_INDEX, wristHalfSpanCm + 0.5, leftWristY + 4.0, rightWristY + 4.0, indexXCm)
            setFrontAsym(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP, hipHalfSpanCm, hipYCm, hipYCm, hipXCm)
            setFrontAsym(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, ankleHalfSpanCm - 1.0, kneeYCm, kneeYCm, kneeXCm)
            setFrontAsym(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE, ankleHalfSpanCm, ankleYCm, ankleYCm, ankleXCm)
            setFrontAsym(LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, ankleHalfSpanCm - 1.5, heelYCm, heelYCm, heelXCm)
            setFrontAsym(LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX, ankleHalfSpanCm + 2.0, toeYCm, toeYCm, toeXCm)
        } else if (spec.cameraViewAngle == CameraViewAngle.FRONT_REAR && spec.liftType == LiftType.BENCH_PRESS) {
            val uTouch = when (phase) {
                SynthPhase.SETUP, SynthPhase.LOCKOUT -> 0.0
                SynthPhase.ECCENTRIC -> phaseProgress.coerceIn(0.0, 1.0)
                SynthPhase.BOTTOM -> 1.0
                SynthPhase.CONCENTRIC -> (1.0 - phaseProgress).coerceIn(0.0, 1.0)
            }
            // Head/foot bench view: bilateral wrists above chest, BP-8 tilts one wrist higher/lower near lockout
            val bp8TiltCm = if (uTouch < 0.55) {
                (faultMag("BP-8") ?: 0.0) * ((0.55 - uTouch) / 0.55).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val shoulderHalfSpanCm = 19.5
            val wristHalfSpanCm = if (spec.variant == LiftVariant.CLOSE_GRIP_BENCH) {
                shoulderHalfSpanCm * 1.15
            } else {
                shoulderHalfSpanCm * 2.0
            }
            val hipHalfSpanCm = 15.0
            val ankleHalfSpanCm = 22.0
            val frontHipYCm = shoulderYCm - 24.0 // foreshortened lower body in foot-end camera view so torsoLenPx >= 24cm * scale

            fun setBenchFrontAsym(
                leftIdx: LandmarkIndex,
                rightIdx: LandmarkIndex,
                halfSpanCm: Double,
                leftYCm: Double,
                rightYCm: Double,
                sagittalXCmFor3D: Double
            ) {
                lms2d[leftIdx.index] = toNorm2D(midfootXCm + halfSpanCm, leftYCm, 0.96)
                lms2d[rightIdx.index] = toNorm2D(midfootXCm - halfSpanCm, rightYCm, 0.96)
                lms3d[leftIdx.index] = toWorld3D(sagittalXCmFor3D, leftYCm, -halfSpanCm, 0.96)
                lms3d[rightIdx.index] = toWorld3D(sagittalXCmFor3D, rightYCm, halfSpanCm, 0.96)
            }

            lms2d[LandmarkIndex.NOSE.index] = toNorm2D(midfootXCm, shoulderYCm + 8.0, 0.97)
            lms3d[LandmarkIndex.NOSE.index] = toWorld3D(noseXCm, shoulderYCm + 8.0, 0.0, 0.97)

            val leftWristY = wristYCm + bp8TiltCm * 0.5
            val rightWristY = wristYCm - bp8TiltCm * 0.5
            val leftElbowY = (shoulderYCm + leftWristY) * 0.5 - 6.0 * uTouch
            val rightElbowY = (shoulderYCm + rightWristY) * 0.5 - 6.0 * uTouch
            val elbowHalfSpanCm = (shoulderHalfSpanCm + wristHalfSpanCm) * 0.5 + 4.0 * uTouch

            setBenchFrontAsym(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER, shoulderHalfSpanCm, shoulderYCm, shoulderYCm, shoulderXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW, elbowHalfSpanCm, leftElbowY, rightElbowY, elbowXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST, wristHalfSpanCm, leftWristY, rightWristY, wristXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_INDEX, LandmarkIndex.RIGHT_INDEX, wristHalfSpanCm + 0.5, leftWristY + 4.0, rightWristY + 4.0, indexXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP, hipHalfSpanCm, frontHipYCm, frontHipYCm, hipXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, ankleHalfSpanCm, frontHipYCm - 6.0, frontHipYCm - 6.0, kneeXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE, ankleHalfSpanCm, ankleYCm, ankleYCm, ankleXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, ankleHalfSpanCm - 1.5, heelYCm, heelYCm, heelXCm)
            setBenchFrontAsym(LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX, ankleHalfSpanCm + 2.0, toeYCm, toeYCm, toeXCm)
        } else if (spec.cameraViewAngle == CameraViewAngle.OBLIQUE && spec.liftType == LiftType.BENCH_PRESS) {
            // 45° foot-side oblique bench: bench runs diagonally so shoulders & hips are horizontally separated
            // (|shoulderMidX - hipMidX| / torsoLenPx ~ 0.85..0.98) while bilateral shoulder/wrist width is visible.
            val shoulderHalfSpanCm = 13.0
            val wristHalfSpanCm = if (spec.variant == LiftVariant.CLOSE_GRIP_BENCH) {
                shoulderHalfSpanCm * 1.45
            } else {
                shoulderHalfSpanCm * 2.35
            }
            val hipHalfSpanCm = 8.0

            fun setBenchOblique(
                leftIdx: LandmarkIndex,
                rightIdx: LandmarkIndex,
                centerXCm: Double,
                halfSpanCm: Double,
                yCm: Double
            ) {
                val nearIsLeft = spec.nearSide == BodySide.LEFT
                val leftVis = if (nearIsLeft) 0.97 else 0.84
                val rightVis = if (nearIsLeft) 0.84 else 0.97
                lms2d[leftIdx.index] = toNorm2D(centerXCm - halfSpanCm, yCm, leftVis)
                lms2d[rightIdx.index] = toNorm2D(centerXCm + halfSpanCm, yCm, rightVis)
                lms3d[leftIdx.index] = toWorld3D(centerXCm, yCm, -halfSpanCm, leftVis)
                lms3d[rightIdx.index] = toWorld3D(centerXCm, yCm, halfSpanCm, rightVis)
            }

            lms2d[LandmarkIndex.NOSE.index] = toNorm2D(noseXCm, noseYCm, 0.97)
            lms3d[LandmarkIndex.NOSE.index] = toWorld3D(noseXCm, noseYCm, 0.0, 0.97)

            setBenchOblique(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER, shoulderXCm, shoulderHalfSpanCm, shoulderYCm)
            setBenchOblique(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW, elbowXCm, (shoulderHalfSpanCm + wristHalfSpanCm) * 0.5, elbowYCm)
            setBenchOblique(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST, wristXCm, wristHalfSpanCm, wristYCm)
            setBenchOblique(LandmarkIndex.LEFT_INDEX, LandmarkIndex.RIGHT_INDEX, indexXCm, wristHalfSpanCm + 0.5, indexYCm)
            setBenchOblique(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP, hipXCm, hipHalfSpanCm, hipYCm)
            setBenchOblique(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, kneeXCm, hipHalfSpanCm + 2.0, kneeYCm)
            setBenchOblique(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE, ankleXCm, hipHalfSpanCm + 2.0, ankleYCm)
            setBenchOblique(LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, heelXCm, hipHalfSpanCm + 1.5, heelYCm)
            setBenchOblique(LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX, toeXCm, hipHalfSpanCm + 2.5, toeYCm)
        } else {
            lms2d[LandmarkIndex.NOSE.index] = toNorm2D(noseXCm, noseYCm, 0.97)
            lms3d[LandmarkIndex.NOSE.index] = toWorld3D(noseXCm, noseYCm, 0.0, 0.97)

            setPair(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER, shoulderXCm, shoulderYCm)
            setPair(LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW, elbowXCm, elbowYCm)
            setPair(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST, wristXCm, wristYCm)
            setPair(LandmarkIndex.LEFT_INDEX, LandmarkIndex.RIGHT_INDEX, indexXCm, indexYCm)
            setPair(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP, hipXCm, hipYCm)
            setPair(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE, kneeXCm, kneeYCm)
            setPair(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE, ankleXCm, ankleYCm)
            setPair(LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL, heelXCm, heelYCm)
            setPair(LandmarkIndex.LEFT_FOOT_INDEX, LandmarkIndex.RIGHT_FOOT_INDEX, toeXCm, toeYCm)
        }

        return PoseFrame(
            frameIndex = frameIdx,
            timestampMs = timestampMs,
            imageLandmarks = lms2d,
            worldLandmarks = lms3d,
            frameWidthPx = spec.frameWidthPx,
            frameHeightPx = spec.frameHeightPx,
            numPosesDetected = 1,
            personBoxLuminance = 135.0,
            backgroundLuminance = 120.0
        )
    }
}
