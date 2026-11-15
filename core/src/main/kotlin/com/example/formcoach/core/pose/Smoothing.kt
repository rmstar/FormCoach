package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One-Euro filter for 1D signal (POSE-3).
 */
class OneEuroFilter1D(
    private val minCutoff: Double = 1.0,
    private val beta: Double = 0.007,
    private val derivativeCutoff: Double = 1.0
) {
    private var prevValue: Double? = null
    private var prevDerivative: Double = 0.0
    private var prevTimestampSec: Double? = null

    fun filter(value: Double, timestampSec: Double): Double {
        val lastVal = prevValue
        val lastTs = prevTimestampSec
        if (lastVal == null || lastTs == null || timestampSec <= lastTs) {
            prevValue = value
            prevTimestampSec = timestampSec
            return value
        }
        val dt = (timestampSec - lastTs).coerceAtLeast(1e-4)
        val rawDerivative = (value - lastVal) / dt
        val alphaD = smoothingFactor(dt, derivativeCutoff)
        val edValue = alphaD * rawDerivative + (1.0 - alphaD) * prevDerivative
        prevDerivative = edValue

        val cutoff = minCutoff + beta * abs(edValue) * 100.0
        val alpha = smoothingFactor(dt, cutoff)
        val filtered = alpha * value + (1.0 - alpha) * lastVal

        prevValue = filtered
        prevTimestampSec = timestampSec
        return filtered
    }

    fun reset() {
        prevValue = null
        prevDerivative = 0.0
        prevTimestampSec = null
    }

    private fun smoothingFactor(dt: Double, cutoff: Double): Double {
        val r = 2.0 * PI * cutoff * dt
        return r / (r + 1.0)
    }
}

/**
 * Exponential smoother for derived angles (POSE-3).
 */
class ExponentialAngleSmoother(private val alpha: Double = 0.4) {
    private var current: Double? = null

    fun update(newValue: Double?): Double? {
        if (newValue == null) return current
        val prev = current
        val next = if (prev == null) newValue else alpha * newValue + (1.0 - alpha) * prev
        current = next
        return next
    }

    fun reset() {
        current = null
    }
}

/**
 * Per-landmark One-Euro smoothing + low-visibility hold for <= [ThresholdConfig.maxHoldLowVisFrames]
 * consecutive frames, after which the joint is marked unavailable (POSE-3).
 */
class PoseFrameSmoother(private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS) {
    private val xFilters = Array(LandmarkIndex.TOTAL_LANDMARKS) {
        OneEuroFilter1D(thresholds.oneEuroMinCutoff, thresholds.oneEuroBeta, 1.0)
    }
    private val yFilters = Array(LandmarkIndex.TOTAL_LANDMARKS) {
        OneEuroFilter1D(thresholds.oneEuroMinCutoff, thresholds.oneEuroBeta, 1.0)
    }
    private val wxFilters = Array(LandmarkIndex.TOTAL_LANDMARKS) {
        OneEuroFilter1D(thresholds.oneEuroMinCutoff, thresholds.oneEuroBeta, 1.0)
    }
    private val wyFilters = Array(LandmarkIndex.TOTAL_LANDMARKS) {
        OneEuroFilter1D(thresholds.oneEuroMinCutoff, thresholds.oneEuroBeta, 1.0)
    }
    private val wzFilters = Array(LandmarkIndex.TOTAL_LANDMARKS) {
        OneEuroFilter1D(thresholds.oneEuroMinCutoff, thresholds.oneEuroBeta, 1.0)
    }

    private val lastValid2D = arrayOfNulls<Landmark2D>(LandmarkIndex.TOTAL_LANDMARKS)
    private val lastValid3D = arrayOfNulls<Landmark3D>(LandmarkIndex.TOTAL_LANDMARKS)
    private val lowVisCount = IntArray(LandmarkIndex.TOTAL_LANDMARKS)

    fun smooth(rawFrame: PoseFrame): PoseFrame {
        val tsSec = rawFrame.timestampMs / 1000.0
        val maxHold = thresholds.maxHoldLowVisFrames.roundToInt()
        val smoothed2D = ArrayList<Landmark2D>(LandmarkIndex.TOTAL_LANDMARKS)
        val smoothed3D = ArrayList<Landmark3D>(LandmarkIndex.TOTAL_LANDMARKS)

        for (i in 0 until LandmarkIndex.TOTAL_LANDMARKS) {
            val raw2d = rawFrame.imageLandmarks.getOrElse(i) { Landmark2D(0.0, 0.0, 0.0) }
            val raw3d = rawFrame.worldLandmarks.getOrElse(i) { Landmark3D(0.0, 0.0, 0.0, 0.0) }

            if (raw2d.visibility >= thresholds.minLandmarkVisibility) {
                lowVisCount[i] = 0
                val sx = xFilters[i].filter(raw2d.x, tsSec)
                val sy = yFilters[i].filter(raw2d.y, tsSec)
                val swx = wxFilters[i].filter(raw3d.x, tsSec)
                val swy = wyFilters[i].filter(raw3d.y, tsSec)
                val swz = wzFilters[i].filter(raw3d.z, tsSec)

                val l2 = Landmark2D(sx, sy, raw2d.visibility)
                val l3 = Landmark3D(swx, swy, swz, raw3d.visibility)
                lastValid2D[i] = l2
                lastValid3D[i] = l3
                smoothed2D.add(l2)
                smoothed3D.add(l3)
            } else {
                lowVisCount[i] += 1
                val held2 = lastValid2D[i]
                val held3 = lastValid3D[i]
                if (lowVisCount[i] <= maxHold && held2 != null && held3 != null && rawFrame.numPosesDetected > 0) {
                    smoothed2D.add(held2)
                    smoothed3D.add(held3)
                } else {
                    if (rawFrame.numPosesDetected == 0) {
                        xFilters[i].reset()
                        yFilters[i].reset()
                        wxFilters[i].reset()
                        wyFilters[i].reset()
                        wzFilters[i].reset()
                        lastValid2D[i] = null
                        lastValid3D[i] = null
                    }
                    smoothed2D.add(Landmark2D(raw2d.x, raw2d.y, 0.0))
                    smoothed3D.add(Landmark3D(raw3d.x, raw3d.y, raw3d.z, 0.0))
                }
            }
        }

        return rawFrame.copy(
            imageLandmarks = smoothed2D,
            worldLandmarks = smoothed3D
        )
    }

    fun reset() {
        xFilters.forEach { it.reset() }
        yFilters.forEach { it.reset() }
        wxFilters.forEach { it.reset() }
        wyFilters.forEach { it.reset() }
        wzFilters.forEach { it.reset() }
        lastValid2D.fill(null)
        lastValid3D.fill(null)
        lowVisCount.fill(0)
    }
}

/**
 * Selects the near body side based on mean visibility over a 1 s window (POSE-4).
 */
object NearSideSelector {
    fun selectNearSide(frames: List<PoseFrame>, windowMs: Long = 1000L): BodySide {
        if (frames.isEmpty()) return BodySide.LEFT
        val valid = frames.filter { it.numPosesDetected > 0 }.ifEmpty { frames }
        val endTs = valid.last().timestampMs
        val candidateWindow = if (windowMs >= Long.MAX_VALUE / 2) {
            valid
        } else {
            val startTs = endTs - windowMs
            valid.filter { it.timestampMs >= startTs }.ifEmpty { valid }
        }

        // Exclude close-up walk-to-phone frames (torso spanning > 34% of frame height) when platform frames exist
        val platformFrames = candidateWindow.filter { f ->
            val lSh = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rSh = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lHip = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rHip = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            val shY = if (lSh.visibility >= rSh.visibility) lSh.y else rSh.y
            val hipY = if (lHip.visibility >= rHip.visibility) lHip.y else rHip.y
            val torsoNorm = kotlin.math.abs(hipY - shY)
            torsoNorm in 0.05..0.34
        }
        val evalFrames = if (platformFrames.size >= 5) platformFrames else candidateWindow

        var leftSum = 0.0
        var rightSum = 0.0
        for (f in evalFrames) {
            for (idx in SideLandmarkIndices.KEY_JOINTS_LEFT) {
                leftSum += f.imageLandmark(idx).visibility
            }
            for (idx in SideLandmarkIndices.KEY_JOINTS_RIGHT) {
                rightSum += f.imageLandmark(idx).visibility
            }
        }
        return if (leftSum >= rightSum) BodySide.LEFT else BodySide.RIGHT
    }
}
