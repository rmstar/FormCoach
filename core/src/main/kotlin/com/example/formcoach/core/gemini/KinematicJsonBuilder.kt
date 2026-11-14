package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.NotEvaluatedReason
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
data class BarPathSampleCm(
    @SerialName("t_s") val timeClipSec: Double,
    @SerialName("x_cm") val xCm: Double,
    @SerialName("y_cm") val yCm: Double
)

@Serializable
data class KeyAnglesAtInstants(
    @SerialName("back_angle_start_deg") val backAngleStartDeg: Double?,
    @SerialName("back_angle_bar_at_knee_deg") val backAngleBarAtKneeDeg: Double?,
    @SerialName("back_angle_lockout_deg") val backAngleLockoutDeg: Double?,
    @SerialName("hip_angle_start_deg") val hipAngleStartDeg: Double?,
    @SerialName("hip_angle_bottom_deg") val hipAngleBottomDeg: Double?,
    @SerialName("hip_angle_lockout_deg") val hipAngleLockoutDeg: Double?,
    @SerialName("knee_angle_start_deg") val kneeAngleStartDeg: Double?,
    @SerialName("knee_angle_bottom_deg") val kneeAngleBottomDeg: Double?,
    @SerialName("knee_angle_lockout_deg") val kneeAngleLockoutDeg: Double?,
    @SerialName("elbow_angle_start_deg") val elbowAngleStartDeg: Double?,
    @SerialName("elbow_angle_bottom_deg") val elbowAngleBottomDeg: Double?,
    @SerialName("elbow_angle_lockout_deg") val elbowAngleLockoutDeg: Double?,
    @SerialName("trunk_inclination_max_deg") val trunkInclinationMaxDeg: Double?,
    @SerialName("squat_depth_relative_to_knee_cm") val squatDepthRelativeToKneeCm: Double? = null
)

@Serializable
data class KinematicFaultFlag(
    @SerialName("fault_id") val faultId: String,
    val severity: Int,
    val confidence: Double,
    val phase: String,
    @SerialName("measured_value") val measuredValue: Double,
    @SerialName("threshold_used") val thresholdUsed: Double
)

@Serializable
data class KinematicNotEvaluated(
    @SerialName("fault_id") val faultId: String,
    val reason: String
)

@Serializable
data class KinematicPhaseTimestampsSec(
    @SerialName("rep_start_s") val repStartSec: Double,
    @SerialName("concentric_start_s") val concentricStartSec: Double,
    @SerialName("mid_point_s") val midPointSec: Double,
    @SerialName("lockout_s") val lockoutSec: Double,
    @SerialName("eccentric_start_s") val eccentricStartSec: Double,
    @SerialName("bottom_s") val bottomSec: Double? = null,
    @SerialName("rep_end_s") val repEndSec: Double
)

@Serializable
data class KinematicRepDurationsSec(
    @SerialName("eccentric_s") val eccentricSec: Double,
    @SerialName("concentric_s") val concentricSec: Double,
    @SerialName("bottom_dwell_s") val bottomDwellSec: Double,
    @SerialName("pause_after_s") val pauseAfterSec: Double
)

@Serializable
data class KinematicRepPayload(
    @SerialName("rep_index") val repIndex: Int,
    @SerialName("phase_timestamps") val phaseTimestamps: KinematicPhaseTimestampsSec,
    val durations: KinematicRepDurationsSec,
    @SerialName("rom_cm") val romCm: Double,
    @SerialName("bar_path_cm") val barPathCm: List<BarPathSampleCm>,
    @SerialName("max_horizontal_bar_deviation_cm") val maxHorizontalBarDeviationCm: Double,
    @SerialName("peak_concentric_velocity_m_s") val peakConcentricVelocityMpS: Double,
    @SerialName("mean_concentric_velocity_m_s") val meanConcentricVelocityMpS: Double,
    @SerialName("key_angles") val keyAngles: KeyAnglesAtInstants,
    @SerialName("hip_vs_shoulder_rise_ratio") val hipVsShoulderRiseRatio: Double?,
    @SerialName("fault_flags") val faultFlags: List<KinematicFaultFlag>,
    @SerialName("not_evaluated") val notEvaluated: List<KinematicNotEvaluated>
)

@Serializable
data class PoseFpsStats(
    @SerialName("mean_fps") val meanFps: Double,
    @SerialName("min_fps") val minFps: Double
)

@Serializable
data class KinematicSetPayload(
    val lift: String,
    val variant: String,
    val load: Double?,
    val units: String,
    @SerialName("camera_side") val cameraSide: String,
    @SerialName("framing_status") val framingStatus: String,
    @SerialName("scale_px_per_cm") val scalePxPerCm: Double,
    @SerialName("pose_fps_stats") val poseFpsStats: PoseFpsStats,
    @SerialName("rep_count") val repCount: Int,
    @SerialName("failed_reps") val failedReps: Int,
    @SerialName("set_duration_s") val setDurationSec: Double,
    val reps: List<KinematicRepPayload>
)

/**
 * PRD Section 9.4: Builds deterministic kinematic JSON for the Gemini debrief.
 * Converts raw recording timestamps (`t_rec`) to clip timestamps (`t_clip` or `t_up`) at the
 * Gemini boundary (REC-4) and downsamples bar path polylines to ~20 Hz so the payload stays well under 8k tokens.
 */
object KinematicJsonBuilder {

    private val jsonFormat = Json {
        prettyPrint = false
        encodeDefaults = true
    }

    fun buildPayload(
        liftType: LiftType,
        variant: LiftVariant,
        load: Double?,
        units: LoadUnits,
        nearSide: BodySide,
        framingState: FramingOverallState,
        scalePxPerCm: Double,
        poseFpsStats: PoseFpsStats,
        segmentedReps: List<SegmentedRep>,
        ruleEvaluation: SetRuleEvaluation,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): KinematicSetPayload {
        val countedReps = segmentedReps.filter { it.counted && !it.isFailedRep }
        val evalByRep = ruleEvaluation.repEvaluations.associateBy { it.repNumber }

        val repPayloads = countedReps.map { rep ->
            val eval = evalByRep[rep.repNumber]
            buildRepPayload(
                rep = rep,
                liftType = liftType,
                variant = variant,
                faults = eval?.faults ?: emptyList(),
                notEvaluated = eval?.notEvaluated ?: emptyList(),
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                timeMapping = timeMapping,
                thresholds = thresholds
            )
        }

        val setDurationSec = round2(timeMapping.sentDurationMs / 1000.0)
        return KinematicSetPayload(
            lift = liftType.name,
            variant = variant.name,
            load = load?.let { round2(it) },
            units = units.symbol,
            cameraSide = if (nearSide == BodySide.LEFT) "L" else "R",
            framingStatus = framingState.name,
            scalePxPerCm = round2(scalePxPerCm),
            poseFpsStats = PoseFpsStats(
                meanFps = round2(poseFpsStats.meanFps),
                minFps = round2(poseFpsStats.minFps)
            ),
            repCount = countedReps.size,
            failedReps = segmentedReps.count { it.isFailedRep },
            setDurationSec = setDurationSec,
            reps = repPayloads
        )
    }

    fun buildJsonString(payload: KinematicSetPayload): String =
        jsonFormat.encodeToString(KinematicSetPayload.serializer(), payload)

    private fun buildRepPayload(
        rep: SegmentedRep,
        liftType: LiftType,
        variant: LiftVariant,
        faults: List<DetectedFault>,
        notEvaluated: List<NotEvaluatedReason>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
    ): KinematicRepPayload {
        val ts = rep.phaseTimestamps
        val phaseTimestampsSec = KinematicPhaseTimestampsSec(
            repStartSec = round2(timeMapping.rawToSentMs(ts.repStartMs) / 1000.0),
            concentricStartSec = round2(timeMapping.rawToSentMs(ts.concentricStartMs) / 1000.0),
            midPointSec = round2(timeMapping.rawToSentMs(ts.midPointMs) / 1000.0),
            lockoutSec = round2(timeMapping.rawToSentMs(ts.lockoutMs) / 1000.0),
            eccentricStartSec = round2(timeMapping.rawToSentMs(ts.eccentricStartMs) / 1000.0),
            bottomSec = ts.bottomMs?.let { round2(timeMapping.rawToSentMs(it) / 1000.0) },
            repEndSec = round2(timeMapping.rawToSentMs(ts.repEndMs) / 1000.0)
        )

        val durations = KinematicRepDurationsSec(
            eccentricSec = round2(rep.eccentricDurationSec),
            concentricSec = round2(rep.concentricDurationSec),
            bottomDwellSec = round2(rep.bottomDwellSec),
            pauseAfterSec = round2(rep.pauseAfterSec)
        )

        val (barPath, maxDevCm) = downsampleBarPath20Hz(rep.frames, variant, nearSide, scalePxPerCm, timeMapping, thresholds)

        val startFrame = rep.frames.firstOrNull()
        val midFrame = findClosestFrame(rep.frames, ts.midPointMs)
        val bottomFrame = ts.bottomMs?.let { findClosestFrame(rep.frames, it) } ?: midFrame
        val lockoutFrame = findClosestFrame(rep.frames, ts.lockoutMs)

        val trunkMax = rep.frames.mapNotNull {
            Geometry.trunkInclination(it, nearSide, thresholds)?.degrees
        }.maxByOrNull { abs(it) }

        val squatDepthRelKneeCm = if (liftType == LiftType.BACK_SQUAT) {
            bottomFrame?.let { Geometry.squatHipBelowKneeCm(it, nearSide, scalePxPerCm, thresholds) }?.let { round2(-it) }
        } else {
            null
        }

        val keyAngles = KeyAnglesAtInstants(
            backAngleStartDeg = startFrame?.let { Geometry.backAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            backAngleBarAtKneeDeg = midFrame?.let { Geometry.backAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            backAngleLockoutDeg = lockoutFrame?.let { Geometry.backAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            hipAngleStartDeg = startFrame?.let { Geometry.hipAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            hipAngleBottomDeg = bottomFrame?.let { Geometry.hipAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            hipAngleLockoutDeg = lockoutFrame?.let { Geometry.hipAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            kneeAngleStartDeg = startFrame?.let { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            kneeAngleBottomDeg = bottomFrame?.let { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            kneeAngleLockoutDeg = lockoutFrame?.let { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            elbowAngleStartDeg = startFrame?.let { Geometry.elbowAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            elbowAngleBottomDeg = bottomFrame?.let { Geometry.elbowAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            elbowAngleLockoutDeg = lockoutFrame?.let { Geometry.elbowAngle(it, nearSide, thresholds)?.degrees }?.let(::round2),
            trunkInclinationMaxDeg = trunkMax?.let(::round2),
            squatDepthRelativeToKneeCm = squatDepthRelKneeCm
        )

        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }
        val riseRatio = if (concFrames.size >= 2) {
            val earlyIdx = maxOf(1, (concFrames.size * 0.35).toInt().coerceAtMost(concFrames.lastIndex))
            Geometry.hipShoulderRiseRatio(concFrames.first(), concFrames[earlyIdx], nearSide, thresholds)?.let(::round2)
        } else null

        return KinematicRepPayload(
            repIndex = rep.repNumber,
            phaseTimestamps = phaseTimestampsSec,
            durations = durations,
            romCm = round2(rep.romCm),
            barPathCm = barPath,
            maxHorizontalBarDeviationCm = round2(maxDevCm),
            peakConcentricVelocityMpS = round2(rep.peakConcentricVelocityMpS),
            meanConcentricVelocityMpS = round2(rep.meanConcentricVelocityMpS),
            keyAngles = keyAngles,
            hipVsShoulderRiseRatio = riseRatio,
            faultFlags = faults.map {
                KinematicFaultFlag(
                    faultId = it.faultId,
                    severity = it.severity,
                    confidence = round2(it.confidence),
                    phase = it.phase.name,
                    measuredValue = round2(it.measuredValue),
                    thresholdUsed = round2(it.thresholdUsed)
                )
            },
            notEvaluated = notEvaluated.map {
                KinematicNotEvaluated(faultId = it.faultId, reason = it.reason)
            }
        )
    }

    private fun downsampleBarPath20Hz(
        frames: List<PoseFrame>,
        variant: LiftVariant,
        nearSide: BodySide,
        scalePxPerCm: Double,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
    ): Pair<List<BarPathSampleCm>, Double> {
        if (frames.isEmpty() || scalePxPerCm <= 0.0) return emptyList<BarPathSampleCm>() to 0.0
        fun loadPoint(f: PoseFrame) = if (variant.isSsb) {
            Geometry.squatLoadProxy(f, nearSide, variant, scalePxPerCm, thresholds)?.pointPx
        } else {
            Geometry.barProxy(f, nearSide, thresholds)?.pointPx
        }
        val startBar = frames.firstNotNullOfOrNull { loadPoint(it) }
            ?: return emptyList<BarPathSampleCm>() to 0.0
        val toeSign = Geometry.toeDirectionSign(frames.first(), nearSide, thresholds)

        val samples = mutableListOf<BarPathSampleCm>()
        var lastSampleSentMs = Long.MIN_VALUE
        var maxHorizDevCm = 0.0

        for (f in frames) {
            val bp = loadPoint(f) ?: continue
            val dxCm = ((bp.x - startBar.x) * toeSign) / scalePxPerCm
            val dyCm = (startBar.y - bp.y) / scalePxPerCm
            maxHorizDevCm = maxOf(maxHorizDevCm, abs(dxCm))

            val sentMs = timeMapping.rawToSentMs(f.timestampMs)
            // ~20 Hz = 50 ms step
            if (lastSampleSentMs == Long.MIN_VALUE || (sentMs - lastSampleSentMs) >= 45L) {
                lastSampleSentMs = sentMs
                samples += BarPathSampleCm(
                    timeClipSec = round2(sentMs / 1000.0),
                    xCm = round2(dxCm),
                    yCm = round2(dyCm)
                )
            }
        }
        return samples to maxHorizDevCm
    }

    private fun findClosestFrame(frames: List<PoseFrame>, targetMs: Long): PoseFrame? =
        frames.minByOrNull { abs(it.timestampMs - targetMs) }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}
