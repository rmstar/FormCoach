package com.example.formcoach.core.pose

import kotlinx.serialization.Serializable

/**
 * POSE-1, POSE-2, POSE-4:
 * MediaPipe BlazePose 33-landmark topology (image coordinates + 3D world coordinates in meters).
 */
enum class LandmarkIndex(val index: Int) {
    NOSE(0),
    LEFT_EYE_INNER(1),
    LEFT_EYE(2),
    LEFT_EYE_OUTER(3),
    RIGHT_EYE_INNER(4),
    RIGHT_EYE(5),
    RIGHT_EYE_OUTER(6),
    LEFT_EAR(7),
    RIGHT_EAR(8),
    MOUTH_LEFT(9),
    MOUTH_RIGHT(10),
    LEFT_SHOULDER(11),
    RIGHT_SHOULDER(12),
    LEFT_ELBOW(13),
    RIGHT_ELBOW(14),
    LEFT_WRIST(15),
    RIGHT_WRIST(16),
    LEFT_PINKY(17),
    RIGHT_PINKY(18),
    LEFT_INDEX(19),
    RIGHT_INDEX(20),
    LEFT_THUMB(21),
    RIGHT_THUMB(22),
    LEFT_HIP(23),
    RIGHT_HIP(24),
    LEFT_KNEE(25),
    RIGHT_KNEE(26),
    LEFT_ANKLE(27),
    RIGHT_ANKLE(28),
    LEFT_HEEL(29),
    RIGHT_HEEL(30),
    LEFT_FOOT_INDEX(31),
    RIGHT_FOOT_INDEX(32);

    companion object {
        const val TOTAL_LANDMARKS = 33
        val SKELETON_CONNECTIONS: List<Pair<LandmarkIndex, LandmarkIndex>> = listOf(
            LEFT_SHOULDER to RIGHT_SHOULDER,
            LEFT_SHOULDER to LEFT_ELBOW,
            LEFT_ELBOW to LEFT_WRIST,
            LEFT_WRIST to LEFT_INDEX,
            RIGHT_SHOULDER to RIGHT_ELBOW,
            RIGHT_ELBOW to RIGHT_WRIST,
            RIGHT_WRIST to RIGHT_INDEX,
            LEFT_SHOULDER to LEFT_HIP,
            RIGHT_SHOULDER to RIGHT_HIP,
            LEFT_HIP to RIGHT_HIP,
            LEFT_HIP to LEFT_KNEE,
            LEFT_KNEE to LEFT_ANKLE,
            LEFT_ANKLE to LEFT_HEEL,
            LEFT_HEEL to LEFT_FOOT_INDEX,
            LEFT_ANKLE to LEFT_FOOT_INDEX,
            RIGHT_HIP to RIGHT_KNEE,
            RIGHT_KNEE to RIGHT_ANKLE,
            RIGHT_ANKLE to RIGHT_HEEL,
            RIGHT_HEEL to RIGHT_FOOT_INDEX,
            RIGHT_ANKLE to RIGHT_FOOT_INDEX
        )
    }
}

@Serializable
enum class BodySide {
    LEFT,
    RIGHT;

    fun opposite(): BodySide = if (this == LEFT) RIGHT else LEFT
}

@Serializable
data class Point2D(
    val x: Double,
    val y: Double
)

/**
 * Normalized image-space landmark where x, y are in [0, 1] (top-left origin: y increases downward).
 */
@Serializable
data class Landmark2D(
    val x: Double,
    val y: Double,
    val visibility: Double = 1.0
) {
    fun toPixelX(frameWidthPx: Int): Double = x * frameWidthPx
    fun toPixelY(frameHeightPx: Int): Double = y * frameHeightPx
}

/**
 * World-space landmark in meters (hip-centered, y increases downward in MediaPipe world convention).
 */
@Serializable
data class Landmark3D(
    val x: Double,
    val y: Double,
    val z: Double,
    val visibility: Double = 1.0
)

/**
 * Single pose frame with raw recording timestamp `timestampMs` (REC-4).
 */
@Serializable
data class PoseFrame(
    val frameIndex: Int,
    val timestampMs: Long,
    val imageLandmarks: List<Landmark2D>,
    val worldLandmarks: List<Landmark3D>,
    val frameWidthPx: Int = 1280,
    val frameHeightPx: Int = 720,
    val numPosesDetected: Int = 1,
    val personBoxLuminance: Double = 120.0,
    val backgroundLuminance: Double = 120.0
) {
    fun imageLandmark(idx: LandmarkIndex): Landmark2D =
        imageLandmarks.getOrElse(idx.index) { Landmark2D(0.0, 0.0, 0.0) }

    fun worldLandmark(idx: LandmarkIndex): Landmark3D =
        worldLandmarks.getOrElse(idx.index) { Landmark3D(0.0, 0.0, 0.0, 0.0) }

    fun pixelPoint(idx: LandmarkIndex): Point2D {
        val lm = imageLandmark(idx)
        return Point2D(lm.toPixelX(frameWidthPx), lm.toPixelY(frameHeightPx))
    }
}

object SideLandmarkIndices {
    fun shoulder(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_SHOULDER else LandmarkIndex.RIGHT_SHOULDER
    fun elbow(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_ELBOW else LandmarkIndex.RIGHT_ELBOW
    fun wrist(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_WRIST else LandmarkIndex.RIGHT_WRIST
    fun indexFinger(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_INDEX else LandmarkIndex.RIGHT_INDEX
    fun hip(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_HIP else LandmarkIndex.RIGHT_HIP
    fun knee(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_KNEE else LandmarkIndex.RIGHT_KNEE
    fun ankle(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_ANKLE else LandmarkIndex.RIGHT_ANKLE
    fun heel(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_HEEL else LandmarkIndex.RIGHT_HEEL
    fun footIndex(side: BodySide) = if (side == BodySide.LEFT) LandmarkIndex.LEFT_FOOT_INDEX else LandmarkIndex.RIGHT_FOOT_INDEX

    val KEY_JOINTS_LEFT = listOf(
        LandmarkIndex.LEFT_SHOULDER,
        LandmarkIndex.LEFT_ELBOW,
        LandmarkIndex.LEFT_WRIST,
        LandmarkIndex.LEFT_HIP,
        LandmarkIndex.LEFT_KNEE,
        LandmarkIndex.LEFT_ANKLE,
        LandmarkIndex.LEFT_HEEL,
        LandmarkIndex.LEFT_FOOT_INDEX
    )

    val KEY_JOINTS_RIGHT = listOf(
        LandmarkIndex.RIGHT_SHOULDER,
        LandmarkIndex.RIGHT_ELBOW,
        LandmarkIndex.RIGHT_WRIST,
        LandmarkIndex.RIGHT_HIP,
        LandmarkIndex.RIGHT_KNEE,
        LandmarkIndex.RIGHT_ANKLE,
        LandmarkIndex.RIGHT_HEEL,
        LandmarkIndex.RIGHT_FOOT_INDEX
    )
}
