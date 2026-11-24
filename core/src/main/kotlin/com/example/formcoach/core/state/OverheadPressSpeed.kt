package com.example.formcoach.core.state

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame

/** OPS-3: the bar speed of one overhead press rep, measured over the way up. */
data class PressSpeed(
    val meanMpS: Double,
    val peakMpS: Double,
    /** Share of the camera frames on the way up in which the hands were really seen (not held or lost). */
    val ascentCoverage: Double
)

/**
 * OPS-3: bar speed of an overhead press from the hands' travel.
 *
 * The speed used to be the average of frame-to-frame upward steps between the state machine's start of the
 * press and its lockout. With a rack post or plates in front of the lifter the tracker keeps losing the hands
 * mid-press: the smoothed track is then a staircase with gaps, lockout is declared early, and averaging a few
 * upward steps over a fraction of a second gave values like 1.22 or 0.00 m/s.
 *
 * Here the speed is distance over time between two points of the press itself: where the hands leave the
 * bottom tenth of the rep's travel and where they reach the top tenth. Only frames in which the tracker
 * really saw a hand are used, so held or missing positions cannot shorten or stretch the time.
 */
object OverheadPressSpeed {

    private data class Sample(val tSec: Double, val heightCm: Double)

    /** Height of the hands above the bottom of the picture in px; null when no hand was really seen. */
    fun handHeightPx(frame: PoseFrame, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Double? {
        if (frame.numPosesDetected < 1) return null
        val ys = listOf(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST)
            .map { frame.imageLandmark(it) }
            .filter { it.visibility >= thresholds.minLandmarkVisibility && it.x in 0.0..1.0 && it.y in 0.0..1.0 }
            .map { it.y * frame.frameHeightPx }
        if (ys.isEmpty()) return null
        return frame.frameHeightPx - ys.average()
    }

    /**
     * [repFrames] are the unsmoothed camera frames from the start to the end of one rep, oldest first. Null
     * when the hands were seen too rarely or travelled too little to say anything.
     */
    fun measure(
        repFrames: List<PoseFrame>,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PressSpeed? {
        if (scalePxPerCm <= 0.0) return null
        val samples = repFrames.mapNotNull { f ->
            handHeightPx(f, thresholds)?.let { Sample(f.timestampMs / 1000.0, it / scalePxPerCm) }
        }
        if (samples.size < thresholds.opSpeedMinSamples.toInt().coerceAtLeast(3)) return null
        val sorted = samples.map { it.heightCm }.sorted()
        val low = percentile(sorted, 0.05)
        val high = percentile(sorted, 0.95)
        val travelCm = high - low
        if (travelCm < thresholds.opSpeedMinTravelCm) return null

        val topLine = low + thresholds.opSpeedHighTravelFraction * travelCm
        val bottomLine = low + thresholds.opSpeedLowTravelFraction * travelCm
        val topIdx = samples.indexOfFirst { it.heightCm >= topLine }
        if (topIdx <= 0) return null
        val bottomIdx = (topIdx downTo 0).firstOrNull { samples[it].heightCm <= bottomLine } ?: 0
        val bottom = samples[bottomIdx]
        val top = samples[topIdx]
        val ascentSec = top.tSec - bottom.tSec
        if (ascentSec < thresholds.opSpeedMinAscentSec) return null
        val meanMpS = (top.heightCm - bottom.heightCm) / 100.0 / ascentSec
        if (meanMpS <= 0.0) return null

        // Peak: the fastest stretch of at least the peak window on the way up.
        val window = thresholds.opSpeedPeakWindowSec
        var peak = meanMpS
        for (i in bottomIdx until topIdx) {
            val j = (i + 1..topIdx).firstOrNull { samples[it].tSec - samples[i].tSec >= window } ?: continue
            val v = (samples[j].heightCm - samples[i].heightCm) / 100.0 / (samples[j].tSec - samples[i].tSec)
            if (v > peak) peak = v
        }

        val framesOnTheWayUp = repFrames.count { it.timestampMs / 1000.0 in bottom.tSec..top.tSec }.coerceAtLeast(1)
        val coverage = (topIdx - bottomIdx + 1).toDouble() / framesOnTheWayUp
        return PressSpeed(meanMpS = meanMpS, peakMpS = peak, ascentCoverage = coverage.coerceIn(0.0, 1.0))
    }

    /**
     * Replaces the mean and peak speed of every counted rep with [measure]'s result. A rep that cannot be
     * measured this way keeps the values it had.
     */
    fun remeasure(
        reps: List<SegmentedRep>,
        rawFrames: List<PoseFrame>,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<SegmentedRep> = reps.map { rep ->
        if (!rep.counted || rep.isFailedRep) return@map rep
        val window = rawFrames.filter { it.timestampMs in rep.phaseTimestamps.repStartMs..rep.phaseTimestamps.repEndMs }
        val speed = measure(window, scalePxPerCm, thresholds) ?: return@map rep
        rep.copy(meanConcentricVelocityMpS = speed.meanMpS, peakConcentricVelocityMpS = speed.peakMpS)
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val pos = p * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = (lo + 1).coerceAtMost(sorted.lastIndex)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }
}
