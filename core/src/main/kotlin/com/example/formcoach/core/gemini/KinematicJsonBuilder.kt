package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FollowScore
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.core.pose.TrackedPart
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
import kotlin.math.hypot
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

/**
 * FRG-4: what the phone measured about how well the camera followed the set: the share of the set each body
 * part the lift is counted from was seen, the lowest share, and its band (GOOD / FAIR / POOR).
 */
@Serializable
data class CameraFollowPayload(
    @SerialName("seen_share") val seenShare: Map<String, Double>,
    val score: Double,
    val band: String,
    @SerialName("lifter_height_share") val lifterHeightShare: Double? = null
)

@Serializable
data class KinematicSetPayload(
    val lift: String,
    val variant: String,
    val load: Double?,
    val units: String,
    @SerialName("camera_side") val cameraSide: String,
    @SerialName("camera_follow") val cameraFollow: CameraFollowPayload? = null,
    @SerialName("scale_px_per_cm") val scalePxPerCm: Double,
    @SerialName("pose_fps_stats") val poseFpsStats: PoseFpsStats,
    @SerialName("rep_count") val repCount: Int,
    @SerialName("failed_reps") val failedReps: Int,
    @SerialName("set_duration_s") val setDurationSec: Double,
    val reps: List<KinematicRepPayload>
)

/**
 * GEM-2 / GEM-19 / CUE-7 (M_HYBRID1, ADR 17): Compact per-rep JSON sent to Gemini when
 * [ThresholdConfig.calibratedHybridPromptEnabled] is on. Omits verbose `bar_path_cm` and raw `key_angles`
 * (eliminating noisy angle-leak false positives and saving ~5.8k input tokens/set) and replaces unfiltered
 * `fault_flags` with allowlisted `candidate_flags`. Room DB persistence continues using [KinematicRepPayload].
 */
@Serializable
data class CalibratedHybridRepPayload(
    @SerialName("rep_index") val repIndex: Int,
    @SerialName("phase_timestamps") val phaseTimestamps: KinematicPhaseTimestampsSec,
    val durations: KinematicRepDurationsSec,
    @SerialName("rom_cm") val romCm: Double,
    @SerialName("max_horizontal_bar_deviation_cm") val maxHorizontalBarDeviationCm: Double,
    @SerialName("peak_concentric_velocity_m_s") val peakConcentricVelocityMpS: Double,
    @SerialName("mean_concentric_velocity_m_s") val meanConcentricVelocityMpS: Double,
    @SerialName("hip_vs_shoulder_rise_ratio") val hipVsShoulderRiseRatio: Double? = null,
    @SerialName("squat_depth_relative_to_knee_cm") val squatDepthRelativeToKneeCm: Double? = null,
    @SerialName("candidate_flags") val candidateFlags: List<KinematicFaultFlag>? = null,
    @SerialName("not_evaluated") val notEvaluated: List<KinematicNotEvaluated> = emptyList()
)

@Serializable
data class CalibratedHybridSetPayload(
    val lift: String,
    val variant: String,
    val load: Double?,
    val units: String,
    @SerialName("camera_side") val cameraSide: String,
    @SerialName("camera_follow") val cameraFollow: CameraFollowPayload? = null,
    @SerialName("scale_px_per_cm") val scalePxPerCm: Double,
    @SerialName("pose_fps_stats") val poseFpsStats: PoseFpsStats,
    @SerialName("rep_count") val repCount: Int,
    @SerialName("failed_reps") val failedReps: Int,
    @SerialName("set_duration_s") val setDurationSec: Double,
    val reps: List<CalibratedHybridRepPayload>
)

/**
 * PRD Section 9.4: Builds deterministic kinematic JSON for the Gemini debrief.
 * Converts raw recording timestamps (`t_rec`) to clip timestamps (`t_clip` or `t_up`) at the
 * Gemini boundary (REC-4) and downsamples bar path polylines to ~20 Hz so the payload stays well under 8k tokens.
 */
object KinematicJsonBuilder {

    /**
     * VAR-4 (M_VAR1): sentinel emitted in `KinematicSetPayload.variant` when the lifter did not explicitly pick
     * a Back Squat variation, so the AI review is never primed with an on-device guess (e.g., false `SSB`).
     */
    const val UNSPECIFIED_VARIANT_JSON = "UNSPECIFIED"

    /**
     * GEM-2 / CUE-7 (M_HYBRID1, ADR 17): On-device rules that maintained 100% precision across all 22
     * human-labelled sets (Part 1 + Part 2 holdout). Only these fault IDs are forwarded as visual-verification
     * `candidate_flags` when [ThresholdConfig.calibratedHybridPromptEnabled] is on.
     */
    val CALIBRATED_HYBRID_CANDIDATE_FLAG_ALLOWLIST: Set<String> = setOf("BP-6", "SQ-3", "DL-7")

    private val jsonFormat = Json {
        prettyPrint = false
        encodeDefaults = true
    }

    private val compactJsonFormat = Json {
        prettyPrint = false
        encodeDefaults = true
        explicitNulls = false
    }

    fun buildPayload(
        liftType: LiftType,
        variant: LiftVariant,
        load: Double?,
        units: LoadUnits,
        nearSide: BodySide,
        scalePxPerCm: Double,
        poseFpsStats: PoseFpsStats,
        segmentedReps: List<SegmentedRep>,
        ruleEvaluation: SetRuleEvaluation,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        /** FRG-4: the set's follow score; replaces the framing status colour, which is no longer sent (FRG-8). */
        cameraFollow: FollowScore? = null,
        /** VAR-4 (M_VAR1): when false on Back Squat, hides unpicked variation guess from Gemini payload. */
        variantUserSelected: Boolean = true
    ): KinematicSetPayload {
        val countedReps = segmentedReps.filter { it.counted && !it.isFailedRep }
        // Section 9.4 (M_DEPTH3): only map counted non-failed rep evaluations so a missed attempt sharing a
        // repNumber never overwrites the real counted rep's faults or notEvaluated reasons in the Gemini JSON.
        val evalByRep = ruleEvaluation.repEvaluations
            .filter { it.counted && !it.isFailedRep }
            .associateBy { it.repNumber }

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
        val payloadVariant = if (liftType == LiftType.BACK_SQUAT && !variantUserSelected) {
            UNSPECIFIED_VARIANT_JSON
        } else {
            variant.name
        }
        return KinematicSetPayload(
            lift = liftType.name,
            variant = payloadVariant,
            load = load?.let { round2(it) },
            units = units.symbol,
            cameraSide = if (nearSide == BodySide.LEFT) "L" else "R",
            cameraFollow = cameraFollow?.let { cameraFollowPayload(it, thresholds) },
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

    fun cameraFollowPayload(score: FollowScore, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): CameraFollowPayload =
        CameraFollowPayload(
            seenShare = score.seenByPart.entries.associate { (name, share) ->
                (runCatching { TrackedPart.valueOf(name).spokenName }.getOrDefault(name.lowercase())) to round2(share)
            },
            score = round2(score.score),
            band = FollowScoreCalculator.band(score, thresholds).name,
            lifterHeightShare = score.lifterHeightFraction?.let(::round2)
        )

    fun buildJsonString(payload: KinematicSetPayload): String =
        jsonFormat.encodeToString(KinematicSetPayload.serializer(), payload)

    /**
     * GEM-2 / GEM-19 / CUE-7 (M_HYBRID1, ADR 17): Serializes [payload] for the Gemini debrief wire prompt.
     * When [ThresholdConfig.calibratedHybridPromptEnabled] is on, omits `bar_path_cm` and raw `key_angles`,
     * and filters phone flags to [CALIBRATED_HYBRID_CANDIDATE_FLAG_ALLOWLIST] under `candidate_flags`
     * (also forwarding `SQ-1` and `squat_depth_relative_to_knee_cm` only when the developer explicitly enables
     * [ThresholdConfig.phoneMeasuresSquatDepth]). When disabled, emits the full legacy [buildJsonString] payload.
     */
    fun buildDebriefJsonString(
        payload: KinematicSetPayload,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): String = buildDebriefJsonString(
        payload = payload,
        calibratedHybrid = thresholds.calibratedHybridPromptEnabled,
        includePhoneSquatDepth = thresholds.phoneMeasuresSquatDepth
    )

    fun buildDebriefJsonString(
        payload: KinematicSetPayload,
        calibratedHybrid: Boolean,
        includePhoneSquatDepth: Boolean = false
    ): String {
        if (!calibratedHybrid) return buildJsonString(payload)
        val allowlist = if (includePhoneSquatDepth) {
            CALIBRATED_HYBRID_CANDIDATE_FLAG_ALLOWLIST + "SQ-1"
        } else {
            CALIBRATED_HYBRID_CANDIDATE_FLAG_ALLOWLIST
        }
        val compactPayload = CalibratedHybridSetPayload(
            lift = payload.lift,
            variant = payload.variant,
            load = payload.load,
            units = payload.units,
            cameraSide = payload.cameraSide,
            cameraFollow = payload.cameraFollow,
            scalePxPerCm = payload.scalePxPerCm,
            poseFpsStats = payload.poseFpsStats,
            repCount = payload.repCount,
            failedReps = payload.failedReps,
            setDurationSec = payload.setDurationSec,
            reps = payload.reps.map { rep ->
                val dl7NotEvaluated = rep.notEvaluated.any { it.faultId == "DL-7" }
                val filteredCandidates = rep.faultFlags.filter {
                    it.faultId in allowlist && !(dl7NotEvaluated && it.faultId == "DL-7")
                }
                CalibratedHybridRepPayload(
                    repIndex = rep.repIndex,
                    phaseTimestamps = rep.phaseTimestamps,
                    durations = rep.durations,
                    romCm = rep.romCm,
                    maxHorizontalBarDeviationCm = rep.maxHorizontalBarDeviationCm,
                    peakConcentricVelocityMpS = rep.peakConcentricVelocityMpS,
                    meanConcentricVelocityMpS = rep.meanConcentricVelocityMpS,
                    hipVsShoulderRiseRatio = if (dl7NotEvaluated) null else rep.hipVsShoulderRiseRatio,
                    squatDepthRelativeToKneeCm = if (includePhoneSquatDepth) {
                        rep.keyAngles.squatDepthRelativeToKneeCm
                    } else {
                        null
                    },
                    candidateFlags = filteredCandidates.takeIf { it.isNotEmpty() },
                    notEvaluated = rep.notEvaluated
                )
            }
        )
        return compactJsonFormat.encodeToString(CalibratedHybridSetPayload.serializer(), compactPayload)
    }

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

        val activeStartMs = when (liftType) {
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> ts.eccentricStartMs
            LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS -> ts.concentricStartMs
        }
        val activeEndMs = when (liftType) {
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> maxOf(activeStartMs, ts.lockoutMs)
            LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS -> maxOf(activeStartMs, ts.repEndMs)
        }
        val activeBarFrames = rep.frames.filter {
            it.numPosesDetected > 0 && it.timestampMs in activeStartMs..activeEndMs
        }.ifEmpty { rep.frames.filter { it.numPosesDetected > 0 }.ifEmpty { rep.frames } }

        val (barPath, maxDevCm) = downsampleBarPath20Hz(activeBarFrames, liftType, variant, nearSide, scalePxPerCm, timeMapping, thresholds)

        val startFrame = rep.frames.firstOrNull()
        val midFrame = findClosestFrame(rep.frames, ts.midPointMs)
        val bottomFrame = ts.bottomMs?.let { findClosestFrame(rep.frames, it) } ?: midFrame
        val lockoutFrame = findClosestFrame(rep.frames, ts.lockoutMs)

        val trunkMax = rep.frames.mapNotNull {
            Geometry.trunkInclination(it, nearSide, thresholds)?.degrees
        }.maxByOrNull { abs(it) }

        // DPT-1 / DPT-3: no depth number while the phone does not measure squat depth
        val squatDepthRelKneeCm = if (liftType == LiftType.BACK_SQUAT && thresholds.phoneMeasuresSquatDepth) {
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

    private data class RawBarSampleCm(
        val timestampMs: Long,
        val absXCm: Double,
        val absYCm: Double
    )

    private fun downsampleBarPath20Hz(
        frames: List<PoseFrame>,
        liftType: LiftType,
        variant: LiftVariant,
        nearSide: BodySide,
        scalePxPerCm: Double,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
    ): Pair<List<BarPathSampleCm>, Double> {
        if (frames.isEmpty() || scalePxPerCm <= 0.0) return emptyList<BarPathSampleCm>() to 0.0
        val toeSign = Geometry.toeDirectionSign(frames.first(), nearSide, thresholds)

        if (liftType == LiftType.BACK_SQUAT) {
            val cleaned = Geometry.cleanSquatLoadTrajectory(frames, nearSide, variant, scalePxPerCm, thresholds)
            if (cleaned.samples.isEmpty()) return emptyList<BarPathSampleCm>() to 0.0
            val startYCm = cleaned.samples.first().absYCm
            val samples = mutableListOf<BarPathSampleCm>()
            var lastSampleSentMs = Long.MIN_VALUE
            var maxHorizDevCm = 0.0
            for (pt in cleaned.samples) {
                val dxCm = (pt.absXCm - pt.refStartXCm) * toeSign
                val dyCm = startYCm - pt.absYCm
                maxHorizDevCm = maxOf(maxHorizDevCm, abs(dxCm))
                val sentMs = timeMapping.rawToSentMs(pt.frame.timestampMs)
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

        val accepted = mutableListOf<RawBarSampleCm>()
        for (f in frames) {
            val bp = Geometry.barProxy(f, nearSide, thresholds)?.pointPx ?: continue
            val cand = RawBarSampleCm(
                timestampMs = f.timestampMs,
                absXCm = bp.x / scalePxPerCm,
                absYCm = bp.y / scalePxPerCm
            )
            val prev = accepted.lastOrNull()
            if (prev == null) {
                accepted += cand
            } else {
                val dtSec = ((cand.timestampMs - prev.timestampMs) / 1000.0).coerceAtLeast(0.016)
                val speed2DCmPerS = hypot(cand.absXCm - prev.absXCm, cand.absYCm - prev.absYCm) / dtSec
                val horizSpeedCmPerS = abs(cand.absXCm - prev.absXCm) / dtSec
                if (speed2DCmPerS <= 280.0 && horizSpeedCmPerS <= 150.0) {
                    accepted += cand
                }
            }
        }
        if (accepted.isEmpty()) return emptyList<BarPathSampleCm>() to 0.0

        val smoothed = accepted.indices.map { idx ->
            val winX = (-2..2).map { off -> accepted[(idx + off).coerceIn(0, accepted.lastIndex)].absXCm }.sorted()
            val winY = (-1..1).map { off -> accepted[(idx + off).coerceIn(0, accepted.lastIndex)].absYCm }.sorted()
            RawBarSampleCm(accepted[idx].timestampMs, winX[winX.size / 2], winY[winY.size / 2])
        }

        val startBar = smoothed.first()
        val lockoutIdx = if (liftType == LiftType.DEADLIFT) {
            smoothed.indices.minByOrNull { smoothed[it].absYCm } ?: smoothed.lastIndex
        } else {
            smoothed.lastIndex
        }
        val lockoutDxCm = (smoothed[lockoutIdx].absXCm - startBar.absXCm) * toeSign
        val pullHeightSpanCm = (startBar.absYCm - smoothed[lockoutIdx].absYCm).coerceAtLeast(1.0)
        val samples = mutableListOf<BarPathSampleCm>()
        var lastSampleSentMs = Long.MIN_VALUE
        var maxHorizDevCm = 0.0

        for ((idx, pt) in smoothed.withIndex()) {
            val dxCm = (pt.absXCm - startBar.absXCm) * toeSign
            val dyCm = startBar.absYCm - pt.absYCm
            if (liftType == LiftType.DEADLIFT) {
                if (idx <= lockoutIdx) {
                    // In a deadlift, sweeping slightly back into the shins/thighs toward lockout (dxCm <= 0) is ideal;
                    // unwanted sway is forward drift away from the body (dxCm > 0) or bowing away from the pull line.
                    val progress = (dyCm / pullHeightSpanCm).coerceIn(0.0, 1.0)
                    val expectedSweepDxCm = minOf(0.0, lockoutDxCm) * progress
                    val wobbleFromLineCm = abs(dxCm - expectedSweepDxCm)
                    val forwardDriftCm = maxOf(0.0, dxCm)
                    maxHorizDevCm = maxOf(maxHorizDevCm, forwardDriftCm, wobbleFromLineCm)
                }
            } else {
                maxHorizDevCm = maxOf(maxHorizDevCm, abs(dxCm))
            }

            val sentMs = timeMapping.rawToSentMs(pt.timestampMs)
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
