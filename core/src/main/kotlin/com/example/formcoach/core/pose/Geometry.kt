package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

@Serializable
data class AngleMeasurement(
    val degrees: Double,
    val usedImageFallback: Boolean,
    val confidence: Double
)

@Serializable
data class PointMeasurement2D(
    val pointPx: Point2D,
    val normalizedPoint: Point2D,
    val confidence: Double,
    val usedFallback: Boolean = false
)

/**
 * Pure-Kotlin geometry calculations implementing every quantity in PRD Appendix A and Section 5.3 (POSE-4..9).
 */
object Geometry {

    /**
     * POSE-4 & POSE-5: Returns the effective 2D landmark in pixel coordinates for the given near-side
     * and far-side indices. Uses near side, averaged with far side only when far-side visibility >=
     * [ThresholdConfig.farSideBlendVisibility] (default 0.7). Returns null if near-side visibility <
     * [ThresholdConfig.minLandmarkVisibility] (default 0.6).
     */
    fun effectiveJoint2D(
        frame: PoseFrame,
        nearIndex: LandmarkIndex,
        farIndex: LandmarkIndex,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PointMeasurement2D? {
        val near = frame.imageLandmark(nearIndex)
        if (near.visibility < thresholds.minLandmarkVisibility) return null
        val far = frame.imageLandmark(farIndex)
        val normX: Double
        val normY: Double
        val conf: Double
        if (far.visibility >= thresholds.farSideBlendVisibility) {
            normX = (near.x + far.x) * 0.5
            normY = (near.y + far.y) * 0.5
            conf = (near.visibility + far.visibility) * 0.5
        } else {
            normX = near.x
            normY = near.y
            conf = near.visibility
        }
        return PointMeasurement2D(
            pointPx = Point2D(normX * frame.frameWidthPx, normY * frame.frameHeightPx),
            normalizedPoint = Point2D(normX, normY),
            confidence = conf
        )
    }

    /**
     * POSE-4 & POSE-5: Returns the effective 3D world landmark in meters.
     */
    fun effectiveJoint3D(
        frame: PoseFrame,
        nearIndex: LandmarkIndex,
        farIndex: LandmarkIndex,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Landmark3D? {
        val near = frame.worldLandmark(nearIndex)
        if (near.visibility < thresholds.minLandmarkVisibility) return null
        val far = frame.worldLandmark(farIndex)
        return if (far.visibility >= thresholds.farSideBlendVisibility) {
            Landmark3D(
                x = (near.x + far.x) * 0.5,
                y = (near.y + far.y) * 0.5,
                z = (near.z + far.z) * 0.5,
                visibility = (near.visibility + far.visibility) * 0.5
            )
        } else {
            near
        }
    }

    /**
     * Determines horizontal sign (+1.0 if toes point toward +x, -1.0 if toes point toward -x).
     */
    fun toeDirectionSign(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double {
        val heel = frame.imageLandmark(SideLandmarkIndices.heel(nearSide))
        val toe = frame.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
        if (heel.visibility >= thresholds.minLandmarkVisibility && toe.visibility >= thresholds.minLandmarkVisibility) {
            val dx = toe.x - heel.x
            if (abs(dx) > 1e-4) return if (dx >= 0.0) 1.0 else -1.0
        }
        val hip = frame.imageLandmark(SideLandmarkIndices.hip(nearSide))
        val nose = frame.imageLandmark(LandmarkIndex.NOSE)
        if (hip.visibility >= thresholds.minLandmarkVisibility && nose.visibility >= thresholds.minLandmarkVisibility) {
            val dx = nose.x - hip.x
            if (abs(dx) > 1e-4) return if (dx >= 0.0) 1.0 else -1.0
        }
        return 1.0
    }

    /**
     * Angle at vertex B between segments B->A and B->C in degrees [0, 180].
     * Uses 3D world landmarks when all three are valid; falls back to 2D image coordinates with
     * `usedImageFallback = true` (Appendix A).
     */
    fun jointAngle(
        frame: PoseFrame,
        indexA: LandmarkIndex,
        indexB: LandmarkIndex,
        indexC: LandmarkIndex,
        farIndexA: LandmarkIndex,
        farIndexB: LandmarkIndex,
        farIndexC: LandmarkIndex,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val a3 = effectiveJoint3D(frame, indexA, farIndexA, thresholds)
        val b3 = effectiveJoint3D(frame, indexB, farIndexB, thresholds)
        val c3 = effectiveJoint3D(frame, indexC, farIndexC, thresholds)
        if (a3 != null && b3 != null && c3 != null) {
            val deg = angle3D(a3, b3, c3)
            if (deg != null) {
                val conf = minOf(a3.visibility, b3.visibility, c3.visibility)
                return AngleMeasurement(deg, usedImageFallback = false, confidence = conf)
            }
        }
        val a2 = effectiveJoint2D(frame, indexA, farIndexA, thresholds)
        val b2 = effectiveJoint2D(frame, indexB, farIndexB, thresholds)
        val c2 = effectiveJoint2D(frame, indexC, farIndexC, thresholds)
        if (a2 != null && b2 != null && c2 != null) {
            val deg = angle2D(a2.pointPx, b2.pointPx, c2.pointPx) ?: return null
            val conf = minOf(a2.confidence, b2.confidence, c2.confidence)
            return AngleMeasurement(deg, usedImageFallback = true, confidence = conf)
        }
        return null
    }

    /**
     * Appendix A: Hip angle = Angle at H between segments H->S and H->K (180 deg = fully extended).
     */
    fun hipAngle(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        return jointAngle(
            frame = frame,
            indexA = SideLandmarkIndices.shoulder(nearSide),
            indexB = SideLandmarkIndices.hip(nearSide),
            indexC = SideLandmarkIndices.knee(nearSide),
            farIndexA = SideLandmarkIndices.shoulder(farSide),
            farIndexB = SideLandmarkIndices.hip(farSide),
            farIndexC = SideLandmarkIndices.knee(farSide),
            thresholds = thresholds
        )
    }

    /**
     * Appendix A: Knee angle = Angle at K between K->H and K->A (180 deg = fully extended).
     */
    fun kneeAngle(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        return jointAngle(
            frame = frame,
            indexA = SideLandmarkIndices.hip(nearSide),
            indexB = SideLandmarkIndices.knee(nearSide),
            indexC = SideLandmarkIndices.ankle(nearSide),
            farIndexA = SideLandmarkIndices.hip(farSide),
            farIndexB = SideLandmarkIndices.knee(farSide),
            farIndexC = SideLandmarkIndices.ankle(farSide),
            thresholds = thresholds
        )
    }

    /**
     * Appendix A: Elbow angle = Angle at E between E->S and E->W (180 deg = fully extended).
     */
    fun elbowAngle(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        return jointAngle(
            frame = frame,
            indexA = SideLandmarkIndices.shoulder(nearSide),
            indexB = SideLandmarkIndices.elbow(nearSide),
            indexC = SideLandmarkIndices.wrist(nearSide),
            farIndexA = SideLandmarkIndices.shoulder(farSide),
            farIndexB = SideLandmarkIndices.elbow(farSide),
            farIndexC = SideLandmarkIndices.wrist(farSide),
            thresholds = thresholds
        )
    }

    /**
     * Appendix A: Back angle = Angle of segment H->S relative to horizontal (0 deg horizontal, 90 deg vertical).
     */
    fun backAngle(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        val h3 = effectiveJoint3D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
        val s3 = effectiveJoint3D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
        if (h3 != null && s3 != null) {
            val horiz = hypot(s3.x - h3.x, s3.z - h3.z)
            val vert = abs(h3.y - s3.y)
            if (horiz + vert > 1e-6) {
                val deg = atan2(vert, horiz) * (180.0 / PI)
                return AngleMeasurement(deg, usedImageFallback = false, confidence = minOf(h3.visibility, s3.visibility))
            }
        }
        val h2 = effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
        val s2 = effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
        if (h2 != null && s2 != null) {
            val horiz = abs(s2.pointPx.x - h2.pointPx.x)
            val vert = abs(h2.pointPx.y - s2.pointPx.y)
            if (horiz + vert > 1e-6) {
                val deg = atan2(vert, horiz) * (180.0 / PI)
                return AngleMeasurement(deg, usedImageFallback = true, confidence = minOf(h2.confidence, s2.confidence))
            }
        }
        return null
    }

    /**
     * Appendix A: Trunk inclination = 90 deg - back angle, signed:
     * positive when S is ahead of H (toward toes), negative when S is behind H (layback / hyperextension).
     */
    fun trunkInclination(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val back = backAngle(frame, nearSide, thresholds) ?: return null
        val toeSign = toeDirectionSign(frame, nearSide, thresholds)
        val farSide = nearSide.opposite()
        val h2 = effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
        val s2 = effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
        val dx = if (h2 != null && s2 != null) {
            (s2.pointPx.x - h2.pointPx.x) * toeSign
        } else {
            val h3 = effectiveJoint3D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return null
            val s3 = effectiveJoint3D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return null
            (s3.x - h3.x) * toeSign
        }
        val sign = if (dx >= 0.0) 1.0 else -1.0
        val mag = (90.0 - back.degrees).coerceAtLeast(0.0)
        return AngleMeasurement(
            degrees = sign * mag,
            usedImageFallback = back.usedImageFallback,
            confidence = back.confidence
        )
    }

    /**
     * Appendix A: Shin angle = Angle of K->A relative to vertical.
     */
    fun shinAngle(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        val k3 = effectiveJoint3D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)
        val a3 = effectiveJoint3D(frame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
        if (k3 != null && a3 != null) {
            val horiz = hypot(a3.x - k3.x, a3.z - k3.z)
            val vert = abs(a3.y - k3.y)
            if (horiz + vert > 1e-6) {
                return AngleMeasurement(
                    degrees = atan2(horiz, vert) * (180.0 / PI),
                    usedImageFallback = false,
                    confidence = minOf(k3.visibility, a3.visibility)
                )
            }
        }
        val k2 = effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)
        val a2 = effectiveJoint2D(frame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
        if (k2 != null && a2 != null) {
            val horiz = abs(a2.pointPx.x - k2.pointPx.x)
            val vert = abs(a2.pointPx.y - k2.pointPx.y)
            if (horiz + vert > 1e-6) {
                return AngleMeasurement(
                    degrees = atan2(horiz, vert) * (180.0 / PI),
                    usedImageFallback = true,
                    confidence = minOf(k2.confidence, a2.confidence)
                )
            }
        }
        return null
    }

    /**
     * Appendix A: Forearm verticality = Angle of E->W relative to vertical (0 deg = vertical).
     */
    fun forearmVerticality(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        val e3 = effectiveJoint3D(frame, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide), thresholds)
        val w3 = effectiveJoint3D(frame, SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(farSide), thresholds)
        if (e3 != null && w3 != null) {
            val horiz = hypot(w3.x - e3.x, w3.z - e3.z)
            val vert = abs(w3.y - e3.y)
            if (horiz + vert > 1e-6) {
                return AngleMeasurement(
                    degrees = atan2(horiz, vert) * (180.0 / PI),
                    usedImageFallback = false,
                    confidence = minOf(e3.visibility, w3.visibility)
                )
            }
        }
        val e2 = effectiveJoint2D(frame, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide), thresholds)
        val w2 = effectiveJoint2D(frame, SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(farSide), thresholds)
        if (e2 != null && w2 != null) {
            val horiz = abs(w2.pointPx.x - e2.pointPx.x)
            val vert = abs(w2.pointPx.y - e2.pointPx.y)
            if (horiz + vert > 1e-6) {
                return AngleMeasurement(
                    degrees = atan2(horiz, vert) * (180.0 / PI),
                    usedImageFallback = true,
                    confidence = minOf(e2.confidence, w2.confidence)
                )
            }
        }
        return null
    }

    /**
     * Appendix A & BP-6: Wrist extension = Angle between forearm (E->W) and hand (W->index-finger).
     * 0 deg = straight wrist continuation; larger angle = bent back wrist.
     */
    fun wristExtension(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        val interior = jointAngle(
            frame = frame,
            indexA = SideLandmarkIndices.elbow(nearSide),
            indexB = SideLandmarkIndices.wrist(nearSide),
            indexC = SideLandmarkIndices.indexFinger(nearSide),
            farIndexA = SideLandmarkIndices.elbow(farSide),
            farIndexB = SideLandmarkIndices.wrist(farSide),
            farIndexC = SideLandmarkIndices.indexFinger(farSide),
            thresholds = thresholds
        ) ?: return null
        return interior.copy(degrees = (180.0 - interior.degrees).coerceAtLeast(0.0))
    }

    /**
     * POSE-6 & Appendix A: Bar proxy = midpoint of left and right wrists (or near wrist alone if far is invalid)
     * in image space.
     */
    fun barProxy(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PointMeasurement2D? {
        val nearIdx = SideLandmarkIndices.wrist(nearSide)
        val farIdx = SideLandmarkIndices.wrist(nearSide.opposite())
        val nearW = frame.imageLandmark(nearIdx)
        val farW = frame.imageLandmark(farIdx)

        val nearValid = nearW.visibility >= thresholds.minLandmarkVisibility
        val farValid = farW.visibility >= thresholds.minLandmarkVisibility

        return when {
            nearValid && farValid -> {
                val nx = (nearW.x + farW.x) * 0.5
                val ny = (nearW.y + farW.y) * 0.5
                PointMeasurement2D(
                    pointPx = Point2D(nx * frame.frameWidthPx, ny * frame.frameHeightPx),
                    normalizedPoint = Point2D(nx, ny),
                    confidence = (nearW.visibility + farW.visibility) * 0.5
                )
            }
            nearValid -> {
                PointMeasurement2D(
                    pointPx = Point2D(nearW.x * frame.frameWidthPx, nearW.y * frame.frameHeightPx),
                    normalizedPoint = Point2D(nearW.x, nearW.y),
                    confidence = nearW.visibility
                )
            }
            farValid -> {
                PointMeasurement2D(
                    pointPx = Point2D(farW.x * frame.frameWidthPx, farW.y * frame.frameHeightPx),
                    normalizedPoint = Point2D(farW.x, farW.y),
                    confidence = farW.visibility,
                    usedFallback = true
                )
            }
            else -> null
        }
    }

    /**
     * POSE-7 & Appendix A: Midfoot = midpoint of heel and foot-index of the near foot;
     * if invalid, estimate as ankle.x + 40% of a nominal foot length derived from the scale;
     * if ankle is also invalid, returns null.
     */
    fun midfoot(
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PointMeasurement2D? {
        val heel = frame.imageLandmark(SideLandmarkIndices.heel(nearSide))
        val toe = frame.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
        if (heel.visibility >= thresholds.minLandmarkVisibility && toe.visibility >= thresholds.minLandmarkVisibility) {
            val nx = (heel.x + toe.x) * 0.5
            val ny = (heel.y + toe.y) * 0.5
            return PointMeasurement2D(
                pointPx = Point2D(nx * frame.frameWidthPx, ny * frame.frameHeightPx),
                normalizedPoint = Point2D(nx, ny),
                confidence = minOf(heel.visibility, toe.visibility),
                usedFallback = false
            )
        }
        val ankle = frame.imageLandmark(SideLandmarkIndices.ankle(nearSide))
        if (ankle.visibility >= thresholds.minLandmarkVisibility && scalePxPerCm > 0.0) {
            val nominalFootLengthCm = 0.15 * profileHeightCm
            val offsetPx = thresholds.midfootFallbackFootLengthRatio * nominalFootLengthCm * scalePxPerCm
            val toeSign = toeDirectionSign(frame, nearSide, thresholds)
            val anklePxX = ankle.toPixelX(frame.frameWidthPx)
            val anklePxY = ankle.toPixelY(frame.frameHeightPx)
            val mfPxX = (anklePxX + toeSign * offsetPx).coerceIn(0.0, frame.frameWidthPx.toDouble())
            return PointMeasurement2D(
                pointPx = Point2D(mfPxX, anklePxY),
                normalizedPoint = Point2D(mfPxX / frame.frameWidthPx, ankle.y),
                confidence = ankle.visibility,
                usedFallback = true
            )
        }
        return null
    }

    /**
     * Appendix A: Bar-to-midfoot offset = horizontal distance in cm between bar proxy and midfoot
     * (positive toward toes).
     */
    fun barToMidfootOffsetCm(
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.0) return null
        val bar = barProxy(frame, nearSide, thresholds) ?: return null
        val mf = midfoot(frame, nearSide, scalePxPerCm, profileHeightCm, thresholds) ?: return null
        val toeSign = toeDirectionSign(frame, nearSide, thresholds)
        return ((bar.pointPx.x - mf.pointPx.x) * toeSign) / scalePxPerCm
    }

    /**
     * Appendix A: Shoulder-to-bar offset = horizontal distance in cm between S and bar proxy
     * (positive = shoulder ahead of the bar, toward toes).
     */
    fun shoulderToBarOffsetCm(
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.0) return null
        val bar = barProxy(frame, nearSide, thresholds) ?: return null
        val shoulder = effectiveJoint2D(
            frame,
            SideLandmarkIndices.shoulder(nearSide),
            SideLandmarkIndices.shoulder(nearSide.opposite()),
            thresholds
        ) ?: return null
        val toeSign = toeDirectionSign(frame, nearSide, thresholds)
        return ((shoulder.pointPx.x - bar.pointPx.x) * toeSign) / scalePxPerCm
    }

    /**
     * Appendix A: Hip/shoulder rise ratio = (delta y of H) / (delta y of S), both upward, over a stated window.
     * In image coordinates where y increases downward, upward travel is `startFrame.y - endFrame.y`.
     */
    fun hipShoulderRiseRatio(
        startFrame: PoseFrame,
        endFrame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        val farSide = nearSide.opposite()
        val hStart = effectiveJoint2D(startFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return null
        val hEnd = effectiveJoint2D(endFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return null
        val sStart = effectiveJoint2D(startFrame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return null
        val sEnd = effectiveJoint2D(endFrame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return null

        val hipRisePx = hStart.pointPx.y - hEnd.pointPx.y
        val shoulderRisePx = sStart.pointPx.y - sEnd.pointPx.y
        if (shoulderRisePx <= 1.0 && hipRisePx <= 1.0) return null
        val safeShoulderRise = max(shoulderRisePx, 1.0)
        return max(0.0, hipRisePx) / safeShoulderRise
    }

    /**
     * Appendix A: Bar-at-knee instant = First frame in the concentric where bar-proxy y is above K y
     * (in top-left image space, `barProxy.y <= knee.y`).
     */
    fun barAtKneeInstant(
        concentricFrames: List<PoseFrame>,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PoseFrame? {
        val farSide = nearSide.opposite()
        for (frame in concentricFrames) {
            val bar = barProxy(frame, nearSide, thresholds) ?: continue
            val knee = effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds) ?: continue
            if (bar.pointPx.y <= knee.pointPx.y) {
                return frame
            }
        }
        return null
    }

    /**
     * POSE-9 & Appendix A: Central-difference derivatives of smoothed bar height (or hip height),
     * converted to m/s using the scale (upward velocity is positive).
     */
    fun centralDifferenceVelocitiesMpS(
        frames: List<PoseFrame>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<Double> {
        if (frames.isEmpty() || scalePxPerCm <= 0.0) return emptyList()
        if (frames.size == 1) return listOf(0.0)

        val yPositionsCm = frames.map { f ->
            val bp = barProxy(f, nearSide, thresholds)
            if (bp != null) {
                // Upward height in cm relative to bottom of frame
                (f.frameHeightPx - bp.pointPx.y) / scalePxPerCm
            } else {
                null
            }
        }

        return List(frames.size) { i ->
            val prevIdx = maxOf(0, i - 1)
            val nextIdx = minOf(frames.lastIndex, i + 1)
            val yPrev = yPositionsCm[prevIdx]
            val yNext = yPositionsCm[nextIdx]
            val dtSec = (frames[nextIdx].timestampMs - frames[prevIdx].timestampMs) / 1000.0
            if (yPrev != null && yNext != null && dtSec > 1e-4) {
                val cmPerSec = (yNext - yPrev) / dtSec
                cmPerSec / 100.0
            } else {
                0.0
            }
        }
    }

    /**
     * Appendix A: ROM = Vertical bar-proxy travel from start to lockout (cm).
     */
    fun romCm(
        startFrame: PoseFrame,
        lockoutFrame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.0) return null
        val startBar = barProxy(startFrame, nearSide, thresholds) ?: return null
        val lockoutBar = barProxy(lockoutFrame, nearSide, thresholds) ?: return null
        return abs(startBar.pointPx.y - lockoutBar.pointPx.y) / scalePxPerCm
    }

    /**
     * Appendix A & SQ-1: Squat depth at bottom frame.
     * Returns signed depth in cm where POSITIVE = hip below knee (e.g. +3.0 cm means hip is 3 cm below knee)
     * and NEGATIVE = hip above knee (depth short).
     * Uses world-landmark y of H vs K when valid, falling back to image landmarks scaled by [scalePxPerCm].
     */
    fun squatHipBelowKneeCm(
        bottomFrame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        val farSide = nearSide.opposite()
        val h3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
        val k3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)
        val a3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
        val s3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
        if (h3 != null && k3 != null) {
            val downSign = if (a3 != null && s3 != null && a3.y < s3.y) -1.0 else 1.0
            return (h3.y - k3.y) * downSign * 100.0
        }
        if (scalePxPerCm <= 0.0) return null
        val h2 = effectiveJoint2D(bottomFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return null
        val k2 = effectiveJoint2D(bottomFrame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds) ?: return null
        return (h2.pointPx.y - k2.pointPx.y) / scalePxPerCm
    }

    /**
     * POSE-8 & Appendix A: Scale = px/cm from standing pixel height / profile height,
     * measured over a standing window during framing.
     */
    fun standingScalePxPerCm(
        standingFrames: List<PoseFrame>,
        profileHeightCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (standingFrames.isEmpty() || profileHeightCm <= 50.0) return null
        val pixelHeights = standingFrames.mapNotNull { frame ->
            standingPixelHeight(frame, thresholds)
        }.sorted()
        if (pixelHeights.isEmpty()) return null
        val medianPx = pixelHeights[pixelHeights.size / 2]
        // Nose-to-heel/ankle spans ~92% of total stature; estimate full standing height in px
        val estimatedFullHeightPx = medianPx / 0.92
        return estimatedFullHeightPx / profileHeightCm
    }

    fun standingPixelHeight(
        frame: PoseFrame,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        val nose = frame.imageLandmark(LandmarkIndex.NOSE)
        if (nose.visibility < thresholds.frmMinVisibility) return null
        val bottomCandidates = listOf(
            frame.imageLandmark(LandmarkIndex.LEFT_HEEL),
            frame.imageLandmark(LandmarkIndex.RIGHT_HEEL),
            frame.imageLandmark(LandmarkIndex.LEFT_ANKLE),
            frame.imageLandmark(LandmarkIndex.RIGHT_ANKLE)
        ).filter { it.visibility >= thresholds.frmMinVisibility }
        if (bottomCandidates.isEmpty()) return null
        val lowestY = bottomCandidates.maxOf { it.y }
        val heightPx = (lowestY - nose.y) * frame.frameHeightPx
        return if (heightPx > 10.0) heightPx else null
    }

    private fun angle3D(a: Landmark3D, b: Landmark3D, c: Landmark3D): Double? {
        val ux = a.x - b.x
        val uy = a.y - b.y
        val uz = a.z - b.z
        val vx = c.x - b.x
        val vy = c.y - b.y
        val vz = c.z - b.z
        val normU = sqrt(ux * ux + uy * uy + uz * uz)
        val normV = sqrt(vx * vx + vy * vy + vz * vz)
        if (normU < 1e-6 || normV < 1e-6) return null
        val cosTheta = ((ux * vx + uy * vy + uz * vz) / (normU * normV)).coerceIn(-1.0, 1.0)
        return acos(cosTheta) * (180.0 / PI)
    }

    private fun angle2D(a: Point2D, b: Point2D, c: Point2D): Double? {
        val ux = a.x - b.x
        val uy = a.y - b.y
        val vx = c.x - b.x
        val vy = c.y - b.y
        val normU = hypot(ux, uy)
        val normV = hypot(vx, vy)
        if (normU < 1e-6 || normV < 1e-6) return null
        val cosTheta = ((ux * vx + uy * vy) / (normU * normV)).coerceIn(-1.0, 1.0)
        return acos(cosTheta) * (180.0 / PI)
    }
}
