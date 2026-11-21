package com.example.formcoach.core.pose

import com.example.formcoach.core.config.LiftVariant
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

data class CleanedSquatSample(
    val frame: PoseFrame,
    val absXCm: Double,
    val absYCm: Double,
    val refStartXCm: Double
)

data class CleanedSquatTrajectory(
    val samples: List<CleanedSquatSample>,
    val hadPlateOrMirrorOcclusion: Boolean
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
     * Computes the angle on the near limb and blends with the far limb's angle ONLY when all three
     * far-side joints meet [ThresholdConfig.farSideBlendVisibility], preventing cross-torso mixed
     * triangles when e.g. far shoulder & wrist are visible while far elbow is occluded.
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
        return jointAngle3D(frame, indexA, indexB, indexC, farIndexA, farIndexB, farIndexC, thresholds)
            ?: jointAngle2D(frame, indexA, indexB, indexC, farIndexA, farIndexB, farIndexC, thresholds)
    }

    private fun jointAngle3D(
        frame: PoseFrame,
        indexA: LandmarkIndex,
        indexB: LandmarkIndex,
        indexC: LandmarkIndex,
        farIndexA: LandmarkIndex,
        farIndexB: LandmarkIndex,
        farIndexC: LandmarkIndex,
        thresholds: ThresholdConfig
    ): AngleMeasurement? {
        val nearA = frame.worldLandmark(indexA)
        val nearB = frame.worldLandmark(indexB)
        val nearC = frame.worldLandmark(indexC)
        val farA = frame.worldLandmark(farIndexA)
        val farB = frame.worldLandmark(farIndexB)
        val farC = frame.worldLandmark(farIndexC)
        val nearValid = minOf(nearA.visibility, nearB.visibility, nearC.visibility) >= thresholds.minLandmarkVisibility
        val farValid = minOf(farA.visibility, farB.visibility, farC.visibility) >= thresholds.minLandmarkVisibility
        if (!nearValid && !farValid) {
            return null
        }
        val blendFar = nearValid && minOf(farA.visibility, farB.visibility, farC.visibility) >= thresholds.farSideBlendVisibility
        val a3 = when {
            blendFar -> Landmark3D((nearA.x + farA.x) * 0.5, (nearA.y + farA.y) * 0.5, (nearA.z + farA.z) * 0.5, (nearA.visibility + farA.visibility) * 0.5)
            nearValid -> nearA
            else -> farA
        }
        val b3 = when {
            blendFar -> Landmark3D((nearB.x + farB.x) * 0.5, (nearB.y + farB.y) * 0.5, (nearB.z + farB.z) * 0.5, (nearB.visibility + farB.visibility) * 0.5)
            nearValid -> nearB
            else -> farB
        }
        val c3 = when {
            blendFar -> Landmark3D((nearC.x + farC.x) * 0.5, (nearC.y + farC.y) * 0.5, (nearC.z + farC.z) * 0.5, (nearC.visibility + farC.visibility) * 0.5)
            nearValid -> nearC
            else -> farC
        }
        val deg = angle3D(a3, b3, c3) ?: return null
        return AngleMeasurement(deg, usedImageFallback = false, confidence = minOf(a3.visibility, b3.visibility, c3.visibility))
    }

    private fun jointAngle2D(
        frame: PoseFrame,
        indexA: LandmarkIndex,
        indexB: LandmarkIndex,
        indexC: LandmarkIndex,
        farIndexA: LandmarkIndex,
        farIndexB: LandmarkIndex,
        farIndexC: LandmarkIndex,
        thresholds: ThresholdConfig
    ): AngleMeasurement? {
        val nearA = frame.imageLandmark(indexA)
        val nearB = frame.imageLandmark(indexB)
        val nearC = frame.imageLandmark(indexC)
        val farA = frame.imageLandmark(farIndexA)
        val farB = frame.imageLandmark(farIndexB)
        val farC = frame.imageLandmark(farIndexC)
        val nearValid = minOf(nearA.visibility, nearB.visibility, nearC.visibility) >= thresholds.minLandmarkVisibility
        val farValid = minOf(farA.visibility, farB.visibility, farC.visibility) >= thresholds.minLandmarkVisibility
        if (!nearValid && !farValid) {
            return null
        }
        val blendFar = nearValid && minOf(farA.visibility, farB.visibility, farC.visibility) >= thresholds.farSideBlendVisibility
        val ax = (when {
            blendFar -> (nearA.x + farA.x) * 0.5
            nearValid -> nearA.x
            else -> farA.x
        }) * frame.frameWidthPx
        val ay = (when {
            blendFar -> (nearA.y + farA.y) * 0.5
            nearValid -> nearA.y
            else -> farA.y
        }) * frame.frameHeightPx
        val bx = (when {
            blendFar -> (nearB.x + farB.x) * 0.5
            nearValid -> nearB.x
            else -> farB.x
        }) * frame.frameWidthPx
        val by = (when {
            blendFar -> (nearB.y + farB.y) * 0.5
            nearValid -> nearB.y
            else -> farB.y
        }) * frame.frameHeightPx
        val cx = (when {
            blendFar -> (nearC.x + farC.x) * 0.5
            nearValid -> nearC.x
            else -> farC.x
        }) * frame.frameWidthPx
        val cy = (when {
            blendFar -> (nearC.y + farC.y) * 0.5
            nearValid -> nearC.y
            else -> farC.y
        }) * frame.frameHeightPx
        val deg = angle2D(Point2D(ax, ay), Point2D(bx, by), Point2D(cx, cy)) ?: return null
        val conf = when {
            blendFar -> minOf((nearA.visibility + farA.visibility) * 0.5, (nearB.visibility + farB.visibility) * 0.5, (nearC.visibility + farC.visibility) * 0.5)
            nearValid -> minOf(nearA.visibility, nearB.visibility, nearC.visibility)
            else -> minOf(farA.visibility, farB.visibility, farC.visibility)
        }
        return AngleMeasurement(deg, usedImageFallback = true, confidence = conf)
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
     * Cross-checks 2D image-plane arm alignment when 3D world landmarks are foreshortened in Z
     * (e.g. narrow Sumo grip or wrist passing behind a 45 lb bumper plate on a straight arm).
     */
    fun elbowAngle(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): AngleMeasurement? {
        val farSide = nearSide.opposite()
        val sNear = SideLandmarkIndices.shoulder(nearSide)
        val eNear = SideLandmarkIndices.elbow(nearSide)
        val wNear = SideLandmarkIndices.wrist(nearSide)
        val sFar = SideLandmarkIndices.shoulder(farSide)
        val eFar = SideLandmarkIndices.elbow(farSide)
        val wFar = SideLandmarkIndices.wrist(farSide)

        val base = jointAngle(
            frame = frame,
            indexA = sNear,
            indexB = eNear,
            indexC = wNear,
            farIndexA = sFar,
            farIndexB = eFar,
            farIndexC = wFar,
            thresholds = thresholds
        ) ?: run {
            val nearSh = frame.imageLandmark(sNear)
            val farSh = frame.imageLandmark(sFar)
            val nearEl = frame.imageLandmark(eNear)
            val farEl = frame.imageLandmark(eFar)
            val nearWr = frame.imageLandmark(wNear)
            val farWr = frame.imageLandmark(wFar)
            val nearArmConnected = nearSh.visibility >= 0.80 &&
                hypot(nearWr.x - nearSh.x, nearWr.y - nearSh.y) <= 0.45 &&
                hypot(nearEl.x - nearSh.x, nearEl.y - nearSh.y) <= 0.35
            val farArmConnected = farSh.visibility >= 0.80 &&
                hypot(farWr.x - farSh.x, farWr.y - farSh.y) <= 0.45 &&
                hypot(farEl.x - farSh.x, farEl.y - farSh.y) <= 0.35
            if (nearArmConnected || farArmConnected) {
                val relaxed = thresholds.copy(
                    minLandmarkVisibility = minOf(
                        thresholds.minLandmarkVisibility,
                        thresholds.segBenchPlateOccludedWristMinVisibility
                    )
                )
                jointAngle(frame, sNear, eNear, wNear, sFar, eFar, wFar, relaxed)
            } else {
                null
            }
        } ?: return null

        if (!base.usedImageFallback) {
            val deg2D = jointAngle2D(frame, sNear, eNear, wNear, sFar, eFar, wFar, thresholds)
            if (deg2D != null && (
                (deg2D.degrees >= 158.0 && deg2D.degrees > base.degrees) ||
                    (deg2D.degrees >= 145.0 && deg2D.degrees > base.degrees + 12.0)
                )
            ) {
                return AngleMeasurement(
                    degrees = deg2D.degrees,
                    usedImageFallback = false,
                    confidence = minOf(base.confidence, deg2D.confidence)
                )
            }
        }
        return base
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
        return segmentAngleFromVertical(
            frame = frame,
            nearA = SideLandmarkIndices.knee(nearSide),
            nearB = SideLandmarkIndices.ankle(nearSide),
            farA = SideLandmarkIndices.knee(farSide),
            farB = SideLandmarkIndices.ankle(farSide),
            thresholds = thresholds
        )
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
        return segmentAngleFromVertical(
            frame = frame,
            nearA = SideLandmarkIndices.elbow(nearSide),
            nearB = SideLandmarkIndices.wrist(nearSide),
            farA = SideLandmarkIndices.elbow(farSide),
            farB = SideLandmarkIndices.wrist(farSide),
            thresholds = thresholds
        )
    }

    private fun segmentAngleFromVertical(
        frame: PoseFrame,
        nearA: LandmarkIndex,
        nearB: LandmarkIndex,
        farA: LandmarkIndex,
        farB: LandmarkIndex,
        thresholds: ThresholdConfig
    ): AngleMeasurement? {
        val a3 = frame.worldLandmark(nearA)
        val b3 = frame.worldLandmark(nearB)
        if (minOf(a3.visibility, b3.visibility) >= thresholds.minLandmarkVisibility) {
            val horiz = hypot(b3.x - a3.x, b3.z - a3.z)
            val vert = abs(b3.y - a3.y)
            if (horiz + vert > 1e-6) {
                val nearDeg = atan2(horiz, vert) * (180.0 / PI)
                val nearConf = minOf(a3.visibility, b3.visibility)
                val fa3 = frame.worldLandmark(farA)
                val fb3 = frame.worldLandmark(farB)
                if (minOf(fa3.visibility, fb3.visibility) >= thresholds.farSideBlendVisibility) {
                    val fHoriz = hypot(fb3.x - fa3.x, fb3.z - fa3.z)
                    val fVert = abs(fb3.y - fa3.y)
                    if (fHoriz + fVert > 1e-6) {
                        val farDeg = atan2(fHoriz, fVert) * (180.0 / PI)
                        val farConf = minOf(fa3.visibility, fb3.visibility)
                        return AngleMeasurement(
                            degrees = (nearDeg + farDeg) * 0.5,
                            usedImageFallback = false,
                            confidence = (nearConf + farConf) * 0.5
                        )
                    }
                }
                return AngleMeasurement(nearDeg, usedImageFallback = false, confidence = nearConf)
            }
        }
        val a2 = frame.imageLandmark(nearA)
        val b2 = frame.imageLandmark(nearB)
        if (minOf(a2.visibility, b2.visibility) >= thresholds.minLandmarkVisibility) {
            val horiz = abs(b2.x - a2.x) * frame.frameWidthPx
            val vert = abs(b2.y - a2.y) * frame.frameHeightPx
            if (horiz + vert > 1e-6) {
                val nearDeg = atan2(horiz, vert) * (180.0 / PI)
                val nearConf = minOf(a2.visibility, b2.visibility)
                val fa2 = frame.imageLandmark(farA)
                val fb2 = frame.imageLandmark(farB)
                if (minOf(fa2.visibility, fb2.visibility) >= thresholds.farSideBlendVisibility) {
                    val fHoriz = abs(fb2.x - fa2.x) * frame.frameWidthPx
                    val fVert = abs(fb2.y - fa2.y) * frame.frameHeightPx
                    if (fHoriz + fVert > 1e-6) {
                        val farDeg = atan2(fHoriz, fVert) * (180.0 / PI)
                        val farConf = minOf(fa2.visibility, fb2.visibility)
                        return AngleMeasurement(
                            degrees = (nearDeg + farDeg) * 0.5,
                            usedImageFallback = true,
                            confidence = (nearConf + farConf) * 0.5
                        )
                    }
                }
                return AngleMeasurement(nearDeg, usedImageFallback = true, confidence = nearConf)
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
        val nearIdxLm = frame.imageLandmark(SideLandmarkIndices.indexFinger(nearSide))
        val farIdxLm = frame.imageLandmark(SideLandmarkIndices.indexFinger(farSide))
        val minIndexVis = maxOf(thresholds.minLandmarkVisibility, 0.65)
        if (nearIdxLm.visibility < minIndexVis && farIdxLm.visibility < 0.70) {
            return null
        }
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
     * in image space. When both wrists are visible but vertically split by more than
     * [ThresholdConfig.segBarProxyMaxWristYDiffRatio], rejects the occluded/collapsed outlier wrist; on
     * bench press ([preferHigherWristOnDisagreement] = true), prefers the higher wrist (smaller image y)
     * because occluded bench wrists collapse downward toward the elbow/chest rather than floating upward.
     */
    fun barProxy(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        preferHigherWristOnDisagreement: Boolean = false
    ): PointMeasurement2D? {
        val nearIdx = SideLandmarkIndices.wrist(nearSide)
        val farIdx = SideLandmarkIndices.wrist(nearSide.opposite())
        val nearW = frame.imageLandmark(nearIdx)
        val farW = frame.imageLandmark(farIdx)

        val nearValid = nearW.visibility >= thresholds.minLandmarkVisibility
        val farValid = farW.visibility >= thresholds.minLandmarkVisibility

        return when {
            nearValid && farValid -> {
                if (abs(nearW.y - farW.y) > thresholds.segBarProxyMaxWristYDiffRatio) {
                    val useNear = if (preferHigherWristOnDisagreement) {
                        val farConfident = farW.visibility >= thresholds.farSideBlendVisibility &&
                            farW.visibility >= nearW.visibility - 0.10
                        val nearConfident = nearW.visibility >= thresholds.farSideBlendVisibility &&
                            nearW.visibility >= farW.visibility - 0.10
                        when {
                            farConfident && nearConfident -> nearW.y <= farW.y
                            nearConfident -> true
                            farConfident -> false
                            else -> nearW.visibility >= farW.visibility - 0.10
                        }
                    } else {
                        nearW.visibility >= farW.visibility - 0.10
                    }
                    if (useNear) {
                        PointMeasurement2D(
                            pointPx = Point2D(nearW.x * frame.frameWidthPx, nearW.y * frame.frameHeightPx),
                            normalizedPoint = Point2D(nearW.x, nearW.y),
                            confidence = nearW.visibility
                        )
                    } else {
                        PointMeasurement2D(
                            pointPx = Point2D(farW.x * frame.frameWidthPx, farW.y * frame.frameHeightPx),
                            normalizedPoint = Point2D(farW.x, farW.y),
                            confidence = farW.visibility,
                            usedFallback = true
                        )
                    }
                } else {
                    val nx = (nearW.x + farW.x) * 0.5
                    val ny = (nearW.y + farW.y) * 0.5
                    PointMeasurement2D(
                        pointPx = Point2D(nx * frame.frameWidthPx, ny * frame.frameHeightPx),
                        normalizedPoint = Point2D(nx, ny),
                        confidence = (nearW.visibility + farW.visibility) * 0.5
                    )
                }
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
            preferHigherWristOnDisagreement -> {
                // POSE-12 / SEG-2: on bench press, a 45/55 lb plate rim can dim wrist visibility into 0.38..0.59
                // right at chest touch while the shoulder stays rock-solid (>= 0.80) and the wrist remains within
                // physical arm reach (<= 0.45 normalized distance).
                val plateFloor = thresholds.segBenchPlateOccludedWristMinVisibility
                val nearSh = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
                val farSh = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide.opposite()))
                val nearPlateOk = nearW.visibility >= plateFloor &&
                    nearSh.visibility >= 0.80 &&
                    hypot(nearW.x - nearSh.x, nearW.y - nearSh.y) <= 0.45
                val farPlateOk = farW.visibility >= plateFloor &&
                    farSh.visibility >= 0.80 &&
                    hypot(farW.x - farSh.x, farW.y - farSh.y) <= 0.45
                when {
                    nearPlateOk && (!farPlateOk || nearW.visibility >= farW.visibility) -> PointMeasurement2D(
                        pointPx = Point2D(nearW.x * frame.frameWidthPx, nearW.y * frame.frameHeightPx),
                        normalizedPoint = Point2D(nearW.x, nearW.y),
                        confidence = nearW.visibility,
                        usedFallback = true
                    )
                    farPlateOk -> PointMeasurement2D(
                        pointPx = Point2D(farW.x * frame.frameWidthPx, farW.y * frame.frameHeightPx),
                        normalizedPoint = Point2D(farW.x, farW.y),
                        confidence = farW.visibility,
                        usedFallback = true
                    )
                    else -> null
                }
            }
            else -> null
        }
    }

    /**
     * POSE-7 & Appendix A: Midfoot = midpoint of heel and foot-index of the near foot
     * (blended with far foot when both feet are visible so wide/oblique stances match bilateral barProxy);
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
        val farSide = nearSide.opposite()
        val heel = frame.imageLandmark(SideLandmarkIndices.heel(nearSide))
        val toe = frame.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
        if (heel.visibility >= thresholds.minLandmarkVisibility && toe.visibility >= thresholds.minLandmarkVisibility) {
            val nearNx = (heel.x + toe.x) * 0.5
            val nearNy = (heel.y + toe.y) * 0.5
            val farHeel = frame.imageLandmark(SideLandmarkIndices.heel(farSide))
            val farToe = frame.imageLandmark(SideLandmarkIndices.footIndex(farSide))
            val useBothFeet = farHeel.visibility >= thresholds.farSideBlendVisibility &&
                farToe.visibility >= thresholds.farSideBlendVisibility
            val nx = if (useBothFeet) (nearNx + (farHeel.x + farToe.x) * 0.5) * 0.5 else nearNx
            val ny = if (useBothFeet) (nearNy + (farHeel.y + farToe.y) * 0.5) * 0.5 else nearNy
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
     * Detects wide-stance (e.g. Sumo) or oblique camera foot projection where single-foot X vs
     * centered grip X reflects stance width rather than sagittal bar-to-shin offset (FRM-9 / CUE-7).
     */
    fun isWideStanceOrObliqueFootView(
        frame: PoseFrame,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean {
        val la3 = frame.worldLandmark(LandmarkIndex.LEFT_ANKLE)
        val ra3 = frame.worldLandmark(LandmarkIndex.RIGHT_ANKLE)
        if (abs(la3.z - ra3.z) >= 0.24) {
            return true
        }
        val ls = frame.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
        val rs = frame.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
        val lh = frame.imageLandmark(LandmarkIndex.LEFT_HIP)
        val rh = frame.imageLandmark(LandmarkIndex.RIGHT_HIP)
        val la = frame.imageLandmark(LandmarkIndex.LEFT_ANKLE)
        val ra = frame.imageLandmark(LandmarkIndex.RIGHT_ANKLE)
        val torsoLenPx = hypot(
            ((ls.x + rs.x) * 0.5 - (lh.x + rh.x) * 0.5) * frame.frameWidthPx,
            ((ls.y + rs.y) * 0.5 - (lh.y + rh.y) * 0.5) * frame.frameHeightPx
        )
        if (torsoLenPx > 10.0) {
            val shoulderXSpread = abs(ls.x - rs.x) * frame.frameWidthPx / torsoLenPx
            val ankleXSpread = abs(la.x - ra.x) * frame.frameWidthPx / torsoLenPx
            if (shoulderXSpread > thresholds.frmSideViewMaxShoulderXDiffRatio * 1.8 || ankleXSpread >= 0.16) {
                return true
            }
        }
        return false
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
        val farSide = nearSide.opposite()
        val nearSh = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
        val farSh = frame.imageLandmark(SideLandmarkIndices.shoulder(farSide))
        val nearWr = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
        val farWr = frame.imageLandmark(SideLandmarkIndices.wrist(farSide))
        if (nearSh.visibility < thresholds.minLandmarkVisibility) return null

        // Match bilateral vs single-side pairing so slight oblique angles never mix single-side shoulder with midpoint wrists
        val bothSidesValid = farSh.visibility >= thresholds.farSideBlendVisibility &&
            nearWr.visibility >= thresholds.minLandmarkVisibility &&
            farWr.visibility >= thresholds.farSideBlendVisibility
        val shX = if (bothSidesValid) {
            (nearSh.x + farSh.x) * 0.5 * frame.frameWidthPx
        } else {
            nearSh.x * frame.frameWidthPx
        }
        val barX = when {
            bothSidesValid -> (nearWr.x + farWr.x) * 0.5 * frame.frameWidthPx
            nearWr.visibility >= thresholds.minLandmarkVisibility -> nearWr.x * frame.frameWidthPx
            else -> barProxy(frame, nearSide, thresholds)?.pointPx?.x ?: return null
        }
        val toeSign = toeDirectionSign(frame, nearSide, thresholds)
        return ((shX - barX) * toeSign) / scalePxPerCm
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
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        preferHigherWristOnDisagreement: Boolean = false
    ): List<Double> {
        if (frames.isEmpty() || scalePxPerCm <= 0.0) return emptyList()
        if (frames.size == 1) return listOf(0.0)

        val yPositionsCm = frames.map { f ->
            val bp = barProxy(f, nearSide, thresholds, preferHigherWristOnDisagreement)
            if (bp != null) {
                // Upward height in cm relative to bottom of frame
                (f.frameHeightPx - bp.pointPx.y) / scalePxPerCm
            } else {
                null
            }
        }

        val rawVelocities = List(frames.size) { i ->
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
        return rejectLandmarkVelocitySpikes(rawVelocities)
    }

    /**
     * Occlusion-stabilized vertical bar velocity (m/s) for Back Squat concentric phases.
     * In a Back Squat the barbell rests directly on the upper traps/shoulders, while 45 lb bumper
     * plates or oblique rear angles frequently occlude the wrists (and occasionally snap the shoulder
     * landmark downward onto the plate edge). Tracks upper-back/shoulder rise when anatomically valid
     * above the hip and consistent with hip ascent, falling back seamlessly to hip ascent on occluded frames.
     */
    fun squatConcentricVelocitiesMpS(
        frames: List<PoseFrame>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<Double> {
        if (frames.isEmpty() || scalePxPerCm <= 0.0) return emptyList()
        if (frames.size == 1) return listOf(0.0)

        val farSide = nearSide.opposite()
        val hipHeightsCm = frames.map { f ->
            effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                ?.let { (f.frameHeightPx - it.pointPx.y) / scalePxPerCm }
        }
        val shoulderHeightsCm = frames.mapIndexed { idx, f ->
            val sh = effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
            val hipH = hipHeightsCm[idx]
            val shH = sh?.let { (f.frameHeightPx - it.pointPx.y) / scalePxPerCm }
            // Reject plate-occluded shoulder detections collapsed onto or below the hip (< 12 cm vertical torso span)
            if (shH != null && (hipH == null || (shH - hipH) >= 12.0)) shH else null
        }

        val raw = List(frames.size) { i ->
            val prevIdx = maxOf(0, i - 1)
            val nextIdx = minOf(frames.lastIndex, i + 1)
            val dtSec = (frames[nextIdx].timestampMs - frames[prevIdx].timestampMs) / 1000.0
            if (dtSec <= 1e-4) {
                0.0
            } else {
                val hPrev = hipHeightsCm[prevIdx]
                val hNext = hipHeightsCm[nextIdx]
                val vHip = if (hPrev != null && hNext != null) ((hNext - hPrev) / dtSec) / 100.0 else null
                val sPrev = shoulderHeightsCm[prevIdx]
                val sNext = shoulderHeightsCm[nextIdx]
                val vSh = if (sPrev != null && sNext != null) ((sNext - sPrev) / dtSec) / 100.0 else null
                when {
                    vSh != null && abs(vSh) <= 2.3 && (vHip == null || abs(vSh - vHip) <= 0.90) -> vSh
                    vHip != null && abs(vHip) <= 2.3 -> vHip
                    else -> 0.0
                }
            }
        }
        return rejectLandmarkVelocitySpikes(raw)
    }

    /**
     * POSE-13: Suppresses physically impossible single-frame landmark teleportation spikes
     * (> 2.6 m/s on barbell lifts caused by plate/rack occlusion snap-back).
     */
    private fun rejectLandmarkVelocitySpikes(velocities: List<Double>, maxPlausibleMpS: Double = 2.6): List<Double> {
        if (velocities.isEmpty()) return velocities
        return List(velocities.size) { i ->
            val v = velocities[i]
            if (abs(v) <= maxPlausibleMpS) {
                v
            } else {
                val neighbors = listOfNotNull(
                    velocities.getOrNull(i - 2),
                    velocities.getOrNull(i - 1),
                    velocities.getOrNull(i + 1),
                    velocities.getOrNull(i + 2)
                ).filter { abs(it) <= maxPlausibleMpS }.sorted()
                if (neighbors.isNotEmpty()) neighbors[neighbors.size / 2] else 0.0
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
     * Appendix A, Section 17 #5 & SQ-1: Squat depth at bottom frame.
     * Returns signed depth in cm where POSITIVE = hip below knee (e.g. +3.0 cm means hip is 3 cm below knee)
     * and NEGATIVE = hip above knee (depth short).
     * Prioritizes calibrated 2D image-plane y (`(hip.y - knee.y) / scalePxPerCm`, matching SkeletonOverlay's
     * depth line and avoiding monocular 3D world-landmark standing bias per Section 17 #5), falling back to
     * 3D world landmarks only when 2D landmarks or scale are unavailable.
     */
    fun squatHipBelowKneeCm(
        bottomFrame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        val farSide = nearSide.opposite()
        val d2dCm = if (scalePxPerCm > 0.0) {
            val h2 = effectiveJoint2D(bottomFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
            val k2 = effectiveJoint2D(bottomFrame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)
            if (h2 != null && k2 != null) (h2.pointPx.y - k2.pointPx.y) / scalePxPerCm else null
        } else {
            null
        }
        val h3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
        val k3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)
        val a3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
        val s3 = effectiveJoint3D(bottomFrame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
        val d3dCm = if (h3 != null && k3 != null) {
            val downSign = if (a3 != null && s3 != null && a3.y < s3.y) -1.0 else 1.0
            (h3.y - k3.y) * downSign * 100.0
        } else {
            null
        }
        return when {
            d2dCm != null && d3dCm != null -> if (abs(d3dCm - d2dCm) <= 2.5) max(d2dCm, d3dCm) else d2dCm
            d2dCm != null -> d2dCm
            else -> d3dCm
        }
    }

    /**
     * Squat load-center proxy:
     * In every Back Squat variation (`HIGH_BAR`, `LOW_BAR`, `BOX_BARBELL`, `SSB`, `BOX_SSB`), the barbell rests
     * directly on the upper traps / shoulder shelf while the hands grip wide out on the sleeves (and are often
     * occluded behind 45 lb plates or wide apart in 45° oblique / front / rear views). Anchoring consistently
     * to the upper-back shoulder shelf eliminates mid-rep wrist-to-shoulder switching loops in bar-path, ROM,
     * and horizontal drift while still applying `+ sqSsbYokeForwardOffsetCm` on Safety Squat Bar sets.
     */
    fun squatLoadProxy(
        frame: PoseFrame,
        nearSide: BodySide,
        variant: LiftVariant,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PointMeasurement2D? {
        if (frame.numPosesDetected == 0) return null
        val farSide = nearSide.opposite()
        val hip = effectiveJoint2D(
            frame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(farSide),
            thresholds
        )
        val lSh = frame.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
        val rSh = frame.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)

        val shoulderAnchor: PointMeasurement2D? = if (
            maxOf(lSh.visibility, rSh.visibility) >= thresholds.minLandmarkVisibility &&
            minOf(lSh.visibility, rSh.visibility) >= 0.25
        ) {
            val lx = lSh.x * frame.frameWidthPx
            val ly = lSh.y * frame.frameHeightPx
            val rx = rSh.x * frame.frameWidthPx
            val ry = rSh.y * frame.frameHeightPx
            val mx = (lx + rx) * 0.5
            val my = (ly + ry) * 0.5
            PointMeasurement2D(
                pointPx = Point2D(mx, my),
                normalizedPoint = Point2D((lSh.x + rSh.x) * 0.5, (lSh.y + rSh.y) * 0.5),
                confidence = minOf(lSh.visibility, rSh.visibility)
            )
        } else {
            effectiveJoint2D(
                frame,
                SideLandmarkIndices.shoulder(nearSide),
                SideLandmarkIndices.shoulder(nearSide.opposite()),
                thresholds
            )
        }

        val validShoulder = shoulderAnchor?.takeIf { sh ->
            hip == null || scalePxPerCm <= 0.0 || (hip.pointPx.y - sh.pointPx.y) >= 10.0 * scalePxPerCm
        } ?: return null

        if (!variant.isSsb) {
            return validShoulder
        }

        val toeSign = toeDirectionSign(frame, nearSide, thresholds)
        val camberOffsetPx = if (scalePxPerCm > 0.0) thresholds.sqSsbYokeForwardOffsetCm * scalePxPerCm else 0.0
        val pxX = (validShoulder.pointPx.x + toeSign * camberOffsetPx).coerceIn(0.0, frame.frameWidthPx.toDouble())
        val pxY = validShoulder.pointPx.y
        return PointMeasurement2D(
            pointPx = Point2D(pxX, pxY),
            normalizedPoint = Point2D(pxX / frame.frameWidthPx.coerceAtLeast(1), pxY / frame.frameHeightPx.coerceAtLeast(1)),
            confidence = validShoulder.confidence
        )
    }

    /**
     * Multi-gate occlusion-jump & torso-bone consistency filter (`POSE-6`, `POSE-13`) for Back Squat bar-path
     * and horizontal drift:
     * 1. Rejects wall-mirror / plate-occlusion frames where the pelvis landmark teleports forward onto the knee
     *    (`> 8 cm` toward the toes during squat descent/bottom in side view).
     * 2. De-snaps 90° side-view bumper-plate rim jumps: when `|L_SH.x - R_SH.x|` widens past `10 cm` in side view,
     *    selects the shoulder preserving standing 2D torso bone length & plumb rather than the front `45 cm` plate rim.
     * 3. Enforces rigid torso bone-length bounds (`0.52..1.26 × standingTorsoLen`) and `>= 10 cm` shoulder-above-hip height.
     * 4. Applies adjacent-frame speed-spike rejection + 5-point X / 3-point Y median smoothing, and de-biases the
     *    upright start reference across top-25% standing frames whenever plate occlusion occurred.
     */
    fun cleanSquatLoadTrajectory(
        frames: List<PoseFrame>,
        nearSide: BodySide,
        variant: LiftVariant,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): CleanedSquatTrajectory {
        if (scalePxPerCm <= 0.0) return CleanedSquatTrajectory(emptyList(), false)
        val validFrames = frames.filter { it.numPosesDetected > 0 }
        if (validFrames.isEmpty()) return CleanedSquatTrajectory(emptyList(), false)

        val signVotes = validFrames.map { toeDirectionSign(it, nearSide, thresholds) }
        val toeSign = if (signVotes.sum() >= 0.0) 1.0 else -1.0
        val camberOffsetPx = if (variant.isSsb) toeSign * thresholds.sqSsbYokeForwardOffsetCm * scalePxPerCm else 0.0

        val initWindow = (validFrames.take(6) + validFrames.takeLast(6)).distinctBy { it.timestampMs }
        val spans = mutableListOf<Double>()
        val torsoLens = mutableListOf<Double>()
        val startShXs = mutableListOf<Double>()
        val startHipXs = mutableListOf<Double>()
        val startHipYs = mutableListOf<Double>()

        for (f in initWindow) {
            val w = f.frameWidthPx.toDouble()
            val h = f.frameHeightPx.toDouble()
            val lSh = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rSh = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lHip = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rHip = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            if (minOf(lSh.visibility, rSh.visibility) >= 0.25) {
                spans += abs(lSh.x - rSh.x) * w
            }
            val hx = (lHip.x + rHip.x) * 0.5 * w
            val hy = (lHip.y + rHip.y) * 0.5 * h
            val sx = (lSh.x + rSh.x) * 0.5 * w
            val sy = (lSh.y + rSh.y) * 0.5 * h
            if (hy - sy >= 10.0 * scalePxPerCm) {
                torsoLens += hypot(sx - hx, hy - sy)
                startShXs += sx
                startHipXs += hx
                startHipYs += hy
            }
        }

        fun medOrDefault(vals: List<Double>, fallback: Double): Double =
            if (vals.isEmpty()) fallback else vals.sorted()[vals.size / 2]

        val baseSpanPx = if (spans.isEmpty()) 20.0 else spans.sorted()[spans.size / 4]
        val baseTorsoPx = medOrDefault(torsoLens, 50.0 * scalePxPerCm)
        val refStartShX = medOrDefault(startShXs, validFrames.first().frameWidthPx * 0.5)
        val baseHipX = medOrDefault(startHipXs, refStartShX)
        val baseHipY = medOrDefault(startHipYs, validFrames.first().frameHeightPx * 0.55)
        val isSideView = baseSpanPx < 15.0 * scalePxPerCm

        var hadOcclusion = false
        data class RawAccepted(val frame: PoseFrame, val absXCm: Double, val absYCm: Double)
        val accepted = mutableListOf<RawAccepted>()

        for (f in validFrames) {
            val w = f.frameWidthPx.toDouble()
            val h = f.frameHeightPx.toDouble()
            val lSh = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rSh = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lHip = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rHip = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            if (maxOf(lSh.visibility, rSh.visibility) < thresholds.minLandmarkVisibility) {
                hadOcclusion = true
                continue
            }
            val hx = (lHip.x + rHip.x) * 0.5 * w
            val hy = (lHip.y + rHip.y) * 0.5 * h

            // Gate 1: In side view, pelvis sits back during squat flexion — never > 8 cm forward toward toes
            if (isSideView && (hy - baseHipY) > 6.0 * scalePxPerCm && ((hx - baseHipX) * toeSign) > 8.0 * scalePxPerCm) {
                hadOcclusion = true
                continue
            }
            // Reject post-lockout walk-forward steps or full pelvis teleports (> 12 cm upright / > 26 cm flexed)
            if ((isSideView && abs(hy - baseHipY) <= 8.0 * scalePxPerCm && abs(hx - baseHipX) > 12.0 * scalePxPerCm) ||
                abs(hx - baseHipX) > 26.0 * scalePxPerCm
            ) {
                hadOcclusion = true
                continue
            }

            val lx = lSh.x * w
            val ly = lSh.y * h
            val rx = rSh.x * w
            val ry = rSh.y * h
            val curSpanPx = abs(lx - rx)

            // Gate 2: De-snap 90° side-view bumper-plate rim jumps when one shoulder splits > 10 cm away
            val (baseSx, baseSy) = if (
                minOf(lSh.visibility, rSh.visibility) >= 0.25 &&
                isSideView &&
                curSpanPx > maxOf(baseSpanPx + 8.0 * scalePxPerCm, 10.0 * scalePxPerCm)
            ) {
                hadOcclusion = true
                val lJump = abs(lx - refStartShX)
                val rJump = abs(rx - refStartShX)
                if (maxOf(lJump, rJump) > 16.0 * scalePxPerCm && abs(lJump - rJump) > 8.0 * scalePxPerCm) {
                    if (lJump <= rJump) lx to ly else rx to ry
                } else {
                    val lTorso = hypot(lx - hx, hy - ly)
                    val rTorso = hypot(rx - hx, hy - ry)
                    val lErr = abs(lTorso - baseTorsoPx) + 0.9 * lJump
                    val rErr = abs(rTorso - baseTorsoPx) + 0.9 * rJump
                    if (lErr <= rErr) lx to ly else rx to ry
                }
            } else if (minOf(lSh.visibility, rSh.visibility) >= 0.25) {
                ((lx + rx) * 0.5) to ((ly + ry) * 0.5)
            } else {
                val single = squatLoadProxy(f, nearSide, LiftVariant.HIGH_BAR, scalePxPerCm, thresholds)?.pointPx
                if (single == null) {
                    hadOcclusion = true
                    continue
                }
                single.x to single.y
            }

            // Gate 3: Rigid torso bone-length & shoulder-above-hip sanity check (POSE-6), plus sign-invariant
            // mirror-fusion check (in a real squat, leaning shoulders forward shifts hips backward — never both > 8–9 cm same way!)
            if ((hy - baseSy) < 10.0 * scalePxPerCm) {
                hadOcclusion = true
                continue
            }
            val shShiftPx = baseSx - refStartShX
            val hipShiftPx = hx - baseHipX
            if (isSideView &&
                shShiftPx * hipShiftPx > 0.0 &&
                abs(shShiftPx) > 9.0 * scalePxPerCm &&
                abs(hipShiftPx) > 8.0 * scalePxPerCm
            ) {
                hadOcclusion = true
                continue
            }
            val curTorsoPx = hypot(baseSx - hx, hy - baseSy)
            if (curTorsoPx !in (0.52 * baseTorsoPx)..(1.28 * baseTorsoPx)) {
                hadOcclusion = true
                continue
            }

            val finalPxX = (baseSx + camberOffsetPx).coerceIn(0.0, w)
            val candXCm = finalPxX / scalePxPerCm
            val candYCm = baseSy / scalePxPerCm

            // Gate 4: Adjacent-frame velocity spike guard (without locking across occlusion gaps)
            val prev = accepted.lastOrNull()
            if (prev != null) {
                val dtSec = (f.timestampMs - prev.frame.timestampMs) / 1000.0
                if (dtSec in 0.001..0.12) {
                    val safeDt = dtSec.coerceAtLeast(0.016)
                    val horizSpd = abs(candXCm - prev.absXCm) / safeDt
                    val spd2d = hypot(candXCm - prev.absXCm, candYCm - prev.absYCm) / safeDt
                    if (horizSpd > 150.0 || spd2d > 280.0) {
                        hadOcclusion = true
                        continue
                    }
                }
            }
            accepted += RawAccepted(f, candXCm, candYCm)
        }

        if (accepted.isEmpty()) return CleanedSquatTrajectory(emptyList(), hadOcclusion)

        val smoothed = accepted.indices.map { idx ->
            val winX = (-2..2).map { off -> accepted[(idx + off).coerceIn(0, accepted.lastIndex)].absXCm }.sorted()
            val winY = (-1..1).map { off -> accepted[(idx + off).coerceIn(0, accepted.lastIndex)].absYCm }.sorted()
            Triple(accepted[idx].frame, winX[winX.size / 2], winY[winY.size / 2])
        }

        val minY = smoothed.minOf { it.third }
        val maxY = smoothed.maxOf { it.third }
        val refStartXCm = if (hadOcclusion && (maxY - minY) > 10.0) {
            val topXs = smoothed.filter { it.third <= minY + 0.25 * (maxY - minY) }.map { it.second }.sorted()
            if (topXs.isNotEmpty()) topXs[topXs.size / 2] else smoothed.first().second
        } else {
            smoothed.first().second
        }

        return CleanedSquatTrajectory(
            samples = smoothed.map { (f, sx, sy) -> CleanedSquatSample(f, sx, sy, refStartXCm) },
            hadPlateOrMirrorOcclusion = hadOcclusion
        )
    }

    /**
     * Horizontal squat load-to-midfoot offset in cm (positive = forward toward toes), using [squatLoadProxy]
     * so SSB front handles never masquerade as forward bar drift.
     */
    fun squatLoadToMidfootOffsetCm(
        frame: PoseFrame,
        nearSide: BodySide,
        variant: LiftVariant,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.0) return null
        val load = squatLoadProxy(frame, nearSide, variant, scalePxPerCm, thresholds) ?: return null
        val mf = midfoot(frame, nearSide, scalePxPerCm, profileHeightCm, thresholds) ?: return null
        val toeSign = toeDirectionSign(frame, nearSide, thresholds)
        return ((load.pointPx.x - mf.pointPx.x) * toeSign) / scalePxPerCm
    }

    /**
     * 2D Frontal-Plane Knee-to-Ankle Width Ratio (`|leftKnee.x - rightKnee.x| / |leftAnkle.x - rightAnkle.x|`),
     * geometrically valid ONLY when [FramingEvaluator.classifyViewAngle] == [CameraViewAngle.FRONT_REAR].
     */
    fun frontKneeToAnkleWidthRatio(
        frame: PoseFrame,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        val lk = frame.imageLandmark(LandmarkIndex.LEFT_KNEE)
        val rk = frame.imageLandmark(LandmarkIndex.RIGHT_KNEE)
        val la = frame.imageLandmark(LandmarkIndex.LEFT_ANKLE)
        val ra = frame.imageLandmark(LandmarkIndex.RIGHT_ANKLE)
        if (minOf(lk.visibility, rk.visibility, la.visibility, ra.visibility) < thresholds.minLandmarkVisibility) {
            return null
        }
        val ankleSpanPx = abs(la.x - ra.x) * frame.frameWidthPx
        if (ankleSpanPx < 15.0) return null
        val kneeSpanPx = abs(lk.x - rk.x) * frame.frameWidthPx
        return kneeSpanPx / ankleSpanPx
    }

    /**
     * Maximum medial inward collapse (in cm) of either knee inside that side's ankle/stance vertical line
     * in a Front/Rear camera view (`SQ-8`). At squat depth `hip.y ≈ knee.y`, knees should track out over
     * the ankles/toes rather than collapsing medially toward the midline.
     */
    fun frontKneeMedialCollapseCm(
        frame: PoseFrame,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.0) return null
        val lk = frame.imageLandmark(LandmarkIndex.LEFT_KNEE)
        val rk = frame.imageLandmark(LandmarkIndex.RIGHT_KNEE)
        val la = frame.imageLandmark(LandmarkIndex.LEFT_ANKLE)
        val ra = frame.imageLandmark(LandmarkIndex.RIGHT_ANKLE)
        if (minOf(lk.visibility, rk.visibility, la.visibility, ra.visibility) < thresholds.minLandmarkVisibility) {
            return null
        }
        val stanceCenterX = (la.x + ra.x) * 0.5 * frame.frameWidthPx

        fun inwardInsideAnklePx(knee: Landmark2D, ankle: Landmark2D): Double {
            val kx = knee.x * frame.frameWidthPx
            val ax = ankle.x * frame.frameWidthPx
            val medialSign = if (stanceCenterX >= ax) 1.0 else -1.0
            return (kx - ax) * medialSign
        }

        val leftCollapsePx = inwardInsideAnklePx(lk, la)
        val rightCollapsePx = inwardInsideAnklePx(rk, ra)
        return max(leftCollapsePx, rightCollapsePx) / scalePxPerCm
    }

    /**
     * Signed 2D Frontal-Plane Lateral Hip Shift in cm (`SQ-11`), geometrically valid ONLY in `FRONT_REAR` view.
     * Returns pelvis midpoint offset relative to ankle-stance midpoint projected along anatomical Left-minus-Right:
     * - **Positive (+cm):** Hips shifted toward the lifter's **anatomical LEFT** side.
     * - **Negative (-cm):** Hips shifted toward the lifter's **anatomical RIGHT** side.
     * Invariant to whether the camera faces the lifter's front or back!
     */
    fun frontLateralHipShiftCm(
        frame: PoseFrame,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.0) return null
        val lh = frame.imageLandmark(LandmarkIndex.LEFT_HIP)
        val rh = frame.imageLandmark(LandmarkIndex.RIGHT_HIP)
        val la = frame.imageLandmark(LandmarkIndex.LEFT_ANKLE)
        val ra = frame.imageLandmark(LandmarkIndex.RIGHT_ANKLE)
        if (minOf(lh.visibility, rh.visibility, la.visibility, ra.visibility) < thresholds.minLandmarkVisibility) {
            return null
        }
        val ankleSpanPx = (la.x - ra.x) * frame.frameWidthPx
        if (abs(ankleSpanPx) < 15.0) return null
        val anatomicalLeftSign = if (ankleSpanPx >= 0.0) 1.0 else -1.0
        val pelvisMidPx = (lh.x + rh.x) * 0.5 * frame.frameWidthPx
        val stanceMidPx = (la.x + ra.x) * 0.5 * frame.frameWidthPx
        return ((pelvisMidPx - stanceMidPx) * anatomicalLeftSign) / scalePxPerCm
    }

    /**
     * POSE-8 & Appendix A: Scale = px/cm from standing pixel height / profile height,
     * measured over upright platform standing frames (excluding hinged/squatting postures and
     * close-up walk-to-camera frames where nose-to-ankle spans > 82% of frame height).
     */
    fun standingScalePxPerCm(
        standingFrames: List<PoseFrame>,
        profileHeightCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (standingFrames.isEmpty() || profileHeightCm <= 50.0) return null

        val uprightPlatformHeights = standingFrames.mapNotNull { frame ->
            if (frame.numPosesDetected < 1 || frame.frameHeightPx <= 0) return@mapNotNull null
            val px = standingPixelHeight(frame, thresholds) ?: return@mapNotNull null
            val heightRatio = px / frame.frameHeightPx.toDouble()
            if (heightRatio !in 0.24..0.82) return@mapNotNull null

            val nose = frame.imageLandmark(LandmarkIndex.NOSE)
            if (nose.y !in 0.015..0.68) return@mapNotNull null

            val lSh = frame.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rSh = frame.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lHip = frame.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rHip = frame.imageLandmark(LandmarkIndex.RIGHT_HIP)
            val lKnee = frame.imageLandmark(LandmarkIndex.LEFT_KNEE)
            val rKnee = frame.imageLandmark(LandmarkIndex.RIGHT_KNEE)
            val sh = if (lSh.visibility >= rSh.visibility) lSh else rSh
            val hip = if (lHip.visibility >= rHip.visibility) lHip else rHip
            val knee = if (lKnee.visibility >= rKnee.visibility) lKnee else rKnee
            if (minOf(sh.visibility, hip.visibility, knee.visibility) < thresholds.frmMinVisibility) {
                return@mapNotNull null
            }
            val torsoDy = hip.y - sh.y
            val torsoDx = abs(sh.x - hip.x) * (frame.frameWidthPx.toDouble() / frame.frameHeightPx.toDouble())
            val thighDy = knee.y - hip.y
            if (torsoDy !in 0.08..0.32 || torsoDx > 0.32 * torsoDy || thighDy < 0.60 * torsoDy) {
                return@mapNotNull null
            }
            px
        }.sorted()

        val pixelHeights = if (uprightPlatformHeights.size >= 3) {
            uprightPlatformHeights
        } else {
            val nonCloseupHeights = standingFrames.mapNotNull { frame ->
                val px = standingPixelHeight(frame, thresholds) ?: return@mapNotNull null
                val ratio = if (frame.frameHeightPx > 0) px / frame.frameHeightPx.toDouble() else 0.5
                if (ratio in 0.20..0.84) px else null
            }.sorted()
            nonCloseupHeights.ifEmpty {
                standingFrames.mapNotNull { standingPixelHeight(it, thresholds) }.sorted()
            }
        }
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

    /**
     * FRM-6 (Overhead Press): Estimates single-segment upper-arm / forearm reach in pixels from
     * visible arm landmarks so overhead lockout clearance above the head scales with the lifter's arms.
     */
    fun measuredArmSegmentReachPx(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        val sh = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
        val el = frame.imageLandmark(SideLandmarkIndices.elbow(nearSide))
        val wr = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
        if (sh.visibility < thresholds.frmMinVisibility ||
            el.visibility < thresholds.frmMinVisibility ||
            wr.visibility < thresholds.frmMinVisibility
        ) {
            return null
        }
        val upperPx = hypot((el.x - sh.x) * frame.frameWidthPx, (el.y - sh.y) * frame.frameHeightPx)
        val forePx = hypot((wr.x - el.x) * frame.frameWidthPx, (wr.y - el.y) * frame.frameHeightPx)
        val longer = maxOf(upperPx, forePx)
        return if (longer > 8.0) longer else null
    }

    /**
     * OP-8 (Frontal-Plane Overhead Press): Signed vertical height difference in cm between the
     * lifter's anatomical left and right wrists (`+` = left hand higher / right lagging, `-` = right higher / left lagging).
     */
    fun frontPressBarTiltCm(
        frame: PoseFrame,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.1) return null
        val lw = frame.imageLandmark(LandmarkIndex.LEFT_WRIST)
        val rw = frame.imageLandmark(LandmarkIndex.RIGHT_WRIST)
        if (lw.visibility < thresholds.minLandmarkVisibility || rw.visibility < thresholds.minLandmarkVisibility) {
            return null
        }
        // Smaller pixel y = higher in frame; positive when anatomical left wrist is higher than right wrist
        return ((rw.y - lw.y) * frame.frameHeightPx) / scalePxPerCm
    }

    /**
     * POSE-8 (Bench Press lying/inclined scale calibration):
     * Calibrates `px/cm` directly on lying/inclined bench frames from sagittal torso length
     * (`~0.296 * heightCm`) and near-side lockout arm reach (`upperArm + forearm ≈ 0.326 * heightCm`).
     * In a 35°–55° oblique camera view, the horizontal lying torso is foreshortened by camera yaw while
     * the vertical extended arm at lockout stays parallel to the image plane — so when median torso scale
     * is foreshortened below 85% of lockout arm scale (`p85`), lockout arm scale governs.
     */
    fun benchScalePxPerCm(
        benchFrames: List<PoseFrame>,
        profileHeightCm: Double,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (benchFrames.isEmpty() || profileHeightCm <= 50.0) return null
        val farSide = nearSide.opposite()
        val nominalTorsoCm = 0.296 * profileHeightCm
        val nominalArmCm = 0.326 * profileHeightCm

        val lyingFrames = benchFrames.filter { f ->
            if (f.numPosesDetected < 1) return@filter false
            val sh = effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx
                ?: return@filter false
            val hip = effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx
                ?: return@filter false
            val torsoPx = hypot(sh.x - hip.x, sh.y - hip.y)
            torsoPx > 25.0 && abs(sh.y - hip.y) <= 0.85 * torsoPx
        }
        val activeFrames = if (lyingFrames.size >= 3) lyingFrames else benchFrames

        val torsoScales = mutableListOf<Double>()
        val nearArmScales = mutableListOf<Double>()
        val fallbackArmScales = mutableListOf<Double>()
        for (f in activeFrames) {
            if (f.numPosesDetected < 1) continue
            val sh = effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx
            val hip = effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx
            if (sh != null && hip != null) {
                val torsoPx = hypot(sh.x - hip.x, sh.y - hip.y)
                if (torsoPx > 25.0) {
                    torsoScales += torsoPx / nominalTorsoCm
                }
            }

            val nearSh = f.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
            val nearEl = f.imageLandmark(SideLandmarkIndices.elbow(nearSide))
            val nearWr = f.imageLandmark(SideLandmarkIndices.wrist(nearSide))
            if (nearSh.visibility >= thresholds.minLandmarkVisibility &&
                nearEl.visibility >= thresholds.minLandmarkVisibility &&
                nearWr.visibility >= thresholds.minLandmarkVisibility
            ) {
                val armPx = hypot((nearEl.x - nearSh.x) * f.frameWidthPx, (nearEl.y - nearSh.y) * f.frameHeightPx) +
                    hypot((nearWr.x - nearEl.x) * f.frameWidthPx, (nearWr.y - nearEl.y) * f.frameHeightPx)
                if (armPx > 25.0) {
                    nearArmScales += armPx / nominalArmCm
                }
            } else if (sh != null) {
                val el = effectiveJoint2D(f, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide), thresholds)?.pointPx
                val wr = effectiveJoint2D(f, SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(farSide), thresholds)?.pointPx
                if (el != null && wr != null) {
                    val armPx = hypot(el.x - sh.x, el.y - sh.y) + hypot(wr.x - el.x, wr.y - el.y)
                    if (armPx > 25.0) {
                        fallbackArmScales += armPx / nominalArmCm
                    }
                }
            }
        }

        val medTorso = torsoScales.sorted().takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
        val armPool = (if (nearArmScales.size >= 3) nearArmScales else nearArmScales + fallbackArmScales).sorted()
        val p85Arm = armPool.takeIf { it.isNotEmpty() }?.let {
            val idx = ((it.size - 1) * 0.85).toInt().coerceIn(0, it.lastIndex)
            it[idx]
        }

        return when {
            medTorso != null && p85Arm != null -> {
                if (medTorso < 0.85 * p85Arm) p85Arm else medTorso * 0.5 + p85Arm * 0.5
            }
            p85Arm != null -> p85Arm
            else -> medTorso
        }
    }

    /**
     * BP-1 & BP-3 (PRD Section 7.3): Signed horizontal distance in cm from the shoulder joint to [barProxy]
     * toward the hips/feet (`caudalSign = sign(hip.x - shoulder.x)`), immune to thoracic arch height differences
     * between shoulder and hip on the bench pad.
     */
    fun benchCaudalOffsetFromShoulderCm(
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double? {
        if (scalePxPerCm <= 0.1) return null
        val farSide = nearSide.opposite()
        val bar = barProxy(frame, nearSide, thresholds, preferHigherWristOnDisagreement = true)?.pointPx ?: return null
        val sh = effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx
            ?: return null
        val hip = effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx
            ?: return null
        if (abs(hip.x - sh.x) < 8.0) return null
        val caudalSign = if (hip.x >= sh.x) 1.0 else -1.0
        return ((bar.x - sh.x) * caudalSign) / scalePxPerCm
    }

    /**
     * BP-5: Peak upward vertical bar acceleration (`cm/s²`) across the chest-touch reversal window
     * `[touchTimestampMs - 160ms .. touchTimestampMs + 160ms]`. Distinguishes high-impulse chest bounces
     * from smooth, controlled touch-and-go reversals.
     */
    fun benchTouchReversalAccelCmPerS2(
        repFrames: List<PoseFrame>,
        touchTimestampMs: Long,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Double {
        if (repFrames.size < 5 || scalePxPerCm <= 0.1) return 0.0
        val window = repFrames.filter { abs(it.timestampMs - touchTimestampMs) <= 220L }
        val seq = if (window.size >= 5) window else repFrames
        val heights = seq.mapNotNull { f ->
            val bp = barProxy(f, nearSide, thresholds, preferHigherWristOnDisagreement = true) ?: return@mapNotNull null
            f.timestampMs to ((f.frameHeightPx - bp.pointPx.y) / scalePxPerCm)
        }
        if (heights.size < 5) return 0.0
        var maxUpwardAccel = 0.0
        for (i in 2..(heights.lastIndex - 2)) {
            val dt1 = (heights[i].first - heights[i - 2].first) / 1000.0
            val dt2 = (heights[i + 2].first - heights[i].first) / 1000.0
            if (dt1 > 1e-4 && dt2 > 1e-4) {
                val vIn = (heights[i].second - heights[i - 2].second) / dt1
                val vOut = (heights[i + 2].second - heights[i].second) / dt2
                val dtMid = (dt1 + dt2) * 0.5
                val accel = (vOut - vIn) / dtMid
                if (accel > maxUpwardAccel) maxUpwardAccel = accel
            }
        }
        return maxUpwardAccel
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
