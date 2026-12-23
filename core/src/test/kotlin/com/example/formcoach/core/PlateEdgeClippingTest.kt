package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.gemini.SetTrustCheck
import com.example.formcoach.core.pose.BarbellPlateTracker
import com.example.formcoach.core.pose.PlateTrackSample
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos

class PlateEdgeClippingTest {

    /** Builds a clean 3-rep overhead press trajectory (bottom -> top -> bottom) in a 270x480 frame with 90x90 plate. */
    private fun pressSamples(
        minTopEdgePx: Double,
        preSetClipFrames: Int = 0,
        clippedRepFrames: Int = 12,
        frameHeightPx: Int = 480,
        boxHeightPx: Int = 90
    ): Pair<List<PlateTrackSample>, List<AiRepTime>> {
        val halfH = boxHeightPx / 2.0
        val topCy = minTopEdgePx + halfH
        val botCy = 260.0
        val samples = mutableListOf<PlateTrackSample>()
        var t = 0L
        // Lead-in (1.5 s)
        for (i in 0 until 45) {
            val cy = if (i < preSetClipFrames) halfH else botCy
            samples += PlateTrackSample(t, 135.0, cy, 0.9, true)
            t += 33L
        }
        val windows = mutableListOf<AiRepTime>()
        for (rep in 0 until 3) {
            val start = t
            val n = 60 // ~2 s per rep
            val holdHalf = clippedRepFrames / 2
            val mid = n / 2
            for (i in 0 until n) {
                val cy = if (rep == 1 && clippedRepFrames > 0 && i in (mid - holdHalf) until (mid - holdHalf + clippedRepFrames)) {
                    topCy
                } else {
                    val phase = i.toDouble() / (n - 1)
                    val up = 0.5 * (1.0 - cos(2.0 * PI * phase)) // 0 -> 1 -> 0
                    val peak = if (clippedRepFrames == 0) topCy else (halfH + 40.0)
                    botCy - up * (botCy - peak)
                }
                samples += PlateTrackSample(t, 135.0, cy, 0.9, true)
                t += 33L
            }
            windows += AiRepTime(start, t - 33L)
            for (i in 0 until 30) {
                samples += PlateTrackSample(t, 135.0, botCy, 0.9, true)
                t += 33L
            }
        }
        return samples to windows
    }

    @Test
    fun `PLT-22 flags edge-clipped rep while keeping rep count and hides usability`() {
        val (samples, windows) = pressSamples(minTopEdgePx = 0.0, clippedRepFrames = 8)
        val dur = samples.last().timestampMs
        val mapping = RecordingTimeMapping(0L, dur, RestCompressionTable.identity(dur))
        val res = BarbellPlateTracker.extractReps(
            samples = samples,
            repWindowsRawMs = windows,
            liftType = LiftType.OVERHEAD_PRESS,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = mapping,
            frameWidthPx = 270,
            frameHeightPx = 480,
            plateWidthPx = 90
        )
        assertTrue(res.edgeClipped)
        assertFalse(res.usable)
        assertEquals(3, res.reps.size)
        assertTrue(res.edgeClippedRepFrames >= 8)
        assertTrue(res.rejectionReason.orEmpty().startsWith("plate_edge_clipped"))
    }

    @Test
    fun `PLT-22 detects left, right, and bottom edge clipping too`() {
        val (base, windows) = pressSamples(minTopEdgePx = 40.0, clippedRepFrames = 0)
        val dur = base.last().timestampMs
        val mapping = RecordingTimeMapping(0L, dur, RestCompressionTable.identity(dur))
        val repIdx = base.indices.filter { base[it].timestampMs in windows[0].startMs..windows[0].endMs }.take(5)
        for ((name, mutate) in listOf(
            "left" to { s: PlateTrackSample -> s.copy(centerX = 45.0) },
            "right" to { s: PlateTrackSample -> s.copy(centerX = 225.0) },
            "bottom" to { s: PlateTrackSample -> s.copy(centerY = 435.0) }
        )) {
            val mod = base.mapIndexed { i, s -> if (i in repIdx) mutate(s) else s }
            val res = BarbellPlateTracker.extractReps(
                samples = mod,
                repWindowsRawMs = windows,
                liftType = LiftType.OVERHEAD_PRESS,
                plateHeightPx = 90,
                isStandard45cm = true,
                timeMapping = mapping,
                frameWidthPx = 270,
                frameHeightPx = 480,
                plateWidthPx = 90
            )
            assertTrue("Expected $name edge clip", res.edgeClipped)
            assertFalse("Expected $name not usable", res.usable)
            assertEquals(3, res.reps.size)
        }
    }

    @Test
    fun `PLT-22 keeps clean in-frame sets and ignores pre-set clipping outside reps`() {
        val (samples, windows) = pressSamples(minTopEdgePx = 5.0, preSetClipFrames = 20, clippedRepFrames = 0)
        val dur = samples.last().timestampMs
        val mapping = RecordingTimeMapping(0L, dur, RestCompressionTable.identity(dur))
        val res = BarbellPlateTracker.extractReps(
            samples = samples,
            repWindowsRawMs = windows,
            liftType = LiftType.OVERHEAD_PRESS,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = mapping,
            frameWidthPx = 270,
            frameHeightPx = 480,
            plateWidthPx = 90
        )
        assertFalse(res.edgeClipped)
        assertTrue(res.usable)
        assertEquals(0, res.edgeClippedRepFrames)
        assertEquals(3, res.reps.size)
    }

    @Test
    fun `PLT-22 respects min frame count and zero-disables threshold switches`() {
        val (few, windows) = pressSamples(minTopEdgePx = 0.0, clippedRepFrames = 2)
        val dur = few.last().timestampMs
        val mapping = RecordingTimeMapping(0L, dur, RestCompressionTable.identity(dur))
        val resFew = BarbellPlateTracker.extractReps(
            samples = few, repWindowsRawMs = windows, liftType = LiftType.OVERHEAD_PRESS,
            plateHeightPx = 90, isStandard45cm = true, timeMapping = mapping,
            frameWidthPx = 270, frameHeightPx = 480, plateWidthPx = 90
        )
        assertFalse("2 clipped frames below default 3 should not drop speeds", resFew.edgeClipped)
        assertTrue(resFew.usable)

        val (many, wMany) = pressSamples(minTopEdgePx = 0.0, clippedRepFrames = 10)
        val offMargin = ThresholdConfig.DEFAULTS.withOverride("pltEdgeClipMarginPx", 0.0)
        val resOffMargin = BarbellPlateTracker.extractReps(
            samples = many, repWindowsRawMs = wMany, liftType = LiftType.OVERHEAD_PRESS,
            plateHeightPx = 90, isStandard45cm = true, timeMapping = mapping,
            thresholds = offMargin, frameWidthPx = 270, frameHeightPx = 480, plateWidthPx = 90
        )
        assertFalse(resOffMargin.edgeClipped)
        assertTrue(resOffMargin.usable)

        val offFrames = ThresholdConfig.DEFAULTS.withOverride("pltEdgeClipMinFrames", 0.0)
        val resOffFrames = BarbellPlateTracker.extractReps(
            samples = many, repWindowsRawMs = wMany, liftType = LiftType.OVERHEAD_PRESS,
            plateHeightPx = 90, isStandard45cm = true, timeMapping = mapping,
            thresholds = offFrames, frameWidthPx = 270, frameHeightPx = 480, plateWidthPx = 90
        )
        assertFalse(resOffFrames.edgeClipped)
        assertTrue(resOffFrames.usable)

        // Threshold descriptors surfaced in Settings
        val keys = ThresholdConfig.DESCRIPTORS.map { it.key }.toSet()
        assertTrue("pltEdgeClipMarginPx" in keys)
        assertTrue("pltEdgeClipMinFrames" in keys)
        assertEquals(2.5, ThresholdConfig.fromMap(offMargin.toMap() + ("pltEdgeClipMarginPx" to 2.5)).pltEdgeClipMarginPx, 1e-9)
        assertEquals(5.0, ThresholdConfig.fromMap(offFrames.toMap() + ("pltEdgeClipMinFrames" to 5.0)).pltEdgeClipMinFrames, 1e-9)
    }

    @Test
    fun `PLT-22 SetTrustCheck returns NOT_ANALYZED and PLATE_EDGE_CLIPPED even after AI review`() {
        val verdict = SetTrustCheck.evaluate(
            selectedLift = LiftType.OVERHEAD_PRESS,
            measuredRepCount = 3,
            keptMeasuredRepCount = 0,
            lifterLost = false,
            lifterSeen = true,
            aiReviewed = true,
            aiObservedRepCount = 3,
            aiDetectedLift = LiftType.OVERHEAD_PRESS,
            plateTracked = false,
            plateEdgeClipped = true
        )
        assertEquals(SetAnalysisSource.NOT_ANALYZED, verdict.source)
        assertEquals(SetAnalysisReason.PLATE_EDGE_CLIPPED, verdict.reason)
        assertFalse(verdict.measuredOnDevice)
    }
}
