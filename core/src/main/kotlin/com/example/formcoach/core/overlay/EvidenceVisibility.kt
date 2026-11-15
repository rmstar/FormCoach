package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices

/**
 * Visibility gate for every fault drawing: the joints a fault's geometry depends on must meet the same visibility bar
 * the rules use ([ThresholdConfig.minLandmarkVisibility]); otherwise nothing is drawn (CUE-7 — no guessed points).
 */
object EvidenceVisibility {

    private val ARM_FAULTS = setOf("DL-6", "OP-3", "OP-4", "BP-3", "BP-7")
    private val LEG_FAULTS = setOf("DL-9", "DL-11", "SQ-1", "SQ-4", "SQ-6", "SQ-7")
    private val BAR_FOOT_FAULTS = setOf("DL-1", "DL-8")

    fun requiredLandmarks(faultId: String, nearSide: BodySide): List<LandmarkIndex> = when (faultId.uppercase()) {
        in ARM_FAULTS -> listOf(SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.wrist(nearSide))
        in LEG_FAULTS -> listOf(SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.ankle(nearSide))
        in BAR_FOOT_FAULTS -> listOf(SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.ankle(nearSide))
        else -> listOf(SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.hip(nearSide))
    }

    fun isClearlyVisible(
        frame: PoseFrame,
        faultId: String,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean = frame.numPosesDetected > 0 &&
        requiredLandmarks(faultId, nearSide).all { frame.imageLandmark(it).visibility >= thresholds.minLandmarkVisibility }
}
