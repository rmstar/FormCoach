package com.example.formcoach.core.rules

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.overlay.PhaseNormalizedRepSequence
import com.example.formcoach.core.overlay.ReferenceRepGhostCalculator
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.state.SegmentedRep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class BaselineStartAngles(
    val backAngleDeg: Double,
    val shinAngleDeg: Double,
    val shoulderToBarOffsetCm: Double
)

@Serializable
data class CalibratedBaselineData(
    val liftType: LiftType,
    val variant: LiftVariant,
    val startAngles: BaselineStartAngles,
    val romCm: Double,
    val referenceRepNumber: Int,
    val normalizedSequence: PhaseNormalizedRepSequence
) {
    fun toPersonalBaseline(referenceRepId: Long? = null): PersonalBaseline = PersonalBaseline(
        liftType = liftType,
        startBackAngleDeg = startAngles.backAngleDeg,
        startShinAngleDeg = startAngles.shinAngleDeg,
        startShoulderToBarOffsetCm = startAngles.shoulderToBarOffsetCm,
        romCm = romCm,
        referenceRepId = referenceRepId,
        variant = variant
    )
}

/**
 * PRD Section 7.5 (`BASE-1`, `BASE-2`, `BASE-3`):
 * Computes a personal baseline from a calibration set:
 * - Median start-position angles (`backAngleDeg`, `shinAngleDeg`, `shoulderToBarOffsetCm`)
 * - Median calibrated `romCm` across counted reps
 * - Auto-selected (or user-pinned) reference ("best") rep (`BASE-3`: fewest faults weighted by severity,
 *   tie-break on highest mean concentric velocity)
 * - Phase-normalized landmark sequence (`eccentric 0->1`, `concentric 0->1`) for `OVL-4` ghost playback.
 */
object BaselineCalculator {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun buildFromSet(
        liftType: LiftType,
        variant: LiftVariant,
        reps: List<SegmentedRep>,
        repEvaluations: List<RepRuleEvaluation>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        pinnedRepNumber: Int? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): CalibratedBaselineData? {
        val counted = reps.filter { it.counted && !it.isFailedRep }
        if (counted.isEmpty()) return null

        val bestRepNum = pinnedRepNumber?.takeIf { num -> counted.any { it.repNumber == num } }
            ?: RulesEngine.selectBestRepNumber(counted, repEvaluations)
            ?: counted.first().repNumber
        val referenceRep = counted.firstOrNull { it.repNumber == bestRepNum } ?: counted.first()

        val safeScale = if (scalePxPerCm > 0.2) scalePxPerCm else 3.5

        val startFrames = counted.flatMap { rep ->
            rep.setupFrames.ifEmpty { rep.frames.take(5) }
        }.ifEmpty { referenceRep.frames.take(5) }

        val backAngles = startFrames.mapNotNull { Geometry.backAngle(it, nearSide, thresholds)?.degrees }
        val shinAngles = startFrames.mapNotNull { Geometry.shinAngle(it, nearSide, thresholds)?.degrees }
        val shOffsets = startFrames.mapNotNull { Geometry.shoulderToBarOffsetCm(it, nearSide, safeScale, thresholds) }
        val roms = counted.map { it.romCm }.filter { it > 1.0 }

        val medianBackDeg = median(backAngles) ?: if (liftType == LiftType.DEADLIFT) 32.0 else 86.0
        val medianShinDeg = median(shinAngles) ?: 8.0
        val medianShOffsetCm = median(shOffsets) ?: 0.0
        val medianRomCm = median(roms) ?: referenceRep.romCm.coerceAtLeast(15.0)

        val normSeq = ReferenceRepGhostCalculator.encodeReferenceSequence(
            rep = referenceRep,
            liftType = liftType,
            variant = variant,
            nearSide = nearSide,
            thresholds = thresholds
        ) ?: return null

        return CalibratedBaselineData(
            liftType = liftType,
            variant = variant,
            startAngles = BaselineStartAngles(
                backAngleDeg = medianBackDeg,
                shinAngleDeg = medianShinDeg,
                shoulderToBarOffsetCm = medianShOffsetCm
            ),
            romCm = medianRomCm,
            referenceRepNumber = referenceRep.repNumber,
            normalizedSequence = normSeq
        )
    }

    fun encodeStartAnglesJson(angles: BaselineStartAngles): String =
        json.encodeToString(BaselineStartAngles.serializer(), angles)

    fun decodeStartAnglesJson(raw: String): BaselineStartAngles? = runCatching {
        json.decodeFromString(BaselineStartAngles.serializer(), raw)
    }.getOrNull()

    fun encodeSequenceJson(sequence: PhaseNormalizedRepSequence): String =
        json.encodeToString(PhaseNormalizedRepSequence.serializer(), sequence)

    fun decodeSequenceJson(raw: String): PhaseNormalizedRepSequence? = runCatching {
        json.decodeFromString(PhaseNormalizedRepSequence.serializer(), raw)
    }.getOrNull()

    fun toPersonalBaselineFromStored(
        liftType: LiftType,
        variant: LiftVariant,
        startAnglesJson: String,
        romCm: Double,
        referenceRepId: Long?
    ): PersonalBaseline? {
        val angles = decodeStartAnglesJson(startAnglesJson) ?: return null
        return PersonalBaseline(
            liftType = liftType,
            startBackAngleDeg = angles.backAngleDeg,
            startShinAngleDeg = angles.shinAngleDeg,
            startShoulderToBarOffsetCm = angles.shoulderToBarOffsetCm,
            romCm = romCm,
            referenceRepId = referenceRepId,
            variant = variant
        )
    }

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5
    }
}
