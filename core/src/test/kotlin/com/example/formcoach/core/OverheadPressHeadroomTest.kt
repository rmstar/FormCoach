package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.live.FormCueGate
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverheadPressHeadroomTest {
    private val th = ThresholdConfig.DEFAULTS

    private fun portraitOhpFrames(shiftUp: Double, count: Int = 15, scale: Double = 3.5): List<PoseFrame> {
        val base = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                repCount = 1,
                frameWidthPx = 720,
                frameHeightPx = 1280,
                scalePxPerCm = scale
            )
        ).first()
        return (0 until count).map { i ->
            base.copy(
                frameIndex = i,
                timestampMs = i * 33L,
                imageLandmarks = base.imageLandmarks.map { lm ->
                    lm.copy(y = (lm.y - shiftUp).coerceIn(0.05, 0.96))
                }
            )
        }
    }

    @Test fun `FRM-6 TRK-3 tight standing OHP headroom triggers barRegionVisible false and spoken caution`() {
        // Default portrait: noseY ~ 0.50, torso ~ 0.142 -> ratio ~ 3.5 -> plenty of headroom
        val cleanFrames = portraitOhpFrames(shiftUp = 0.0)
        val cleanFraming = FramingEvaluator.evaluate(cleanFrames.first(), LiftType.OVERHEAD_PRESS, BodySide.LEFT, th)
        assertTrue(cleanFraming.barRegionVisible)
        val cleanCheck = TrackingCheck.evaluateBeforeSet(cleanFrames, LiftType.OVERHEAD_PRESS, th)
        assertEquals(TrackingCheckVerdict.GOOD, cleanCheck.verdict)
        assertEquals(TrackingCheck.GOOD_MESSAGE, cleanCheck.message)

        // Shift up so noseY ~ 0.23, torso ~ 0.142 -> ratio ~ 1.62 (< 2.0, matches clipped set 133)
        val tightFrames = portraitOhpFrames(shiftUp = 0.33)
        val tightFraming = FramingEvaluator.evaluate(tightFrames.first(), LiftType.OVERHEAD_PRESS, BodySide.LEFT, th)
        assertFalse(tightFraming.barRegionVisible)
        assertEquals(FramingOverallState.AMBER, tightFraming.overallState)
        assertTrue(tightFraming.guidanceMessage.contains("overhead", ignoreCase = true))

        val tightCheck = TrackingCheck.evaluateBeforeSet(tightFrames, LiftType.OVERHEAD_PRESS, th)
        assertEquals(TrackingCheckVerdict.GOOD, tightCheck.verdict)
        assertEquals(TrackingCheck.OHP_LOW_HEADROOM_MESSAGE, tightCheck.message)

        // FormCueGate remains open (warning-only, never blocks live cues or rep counting)
        val gate = FormCueGate.evaluate(tightFrames.first(), tightFraming, LiftType.OVERHEAD_PRESS, BodySide.LEFT, th)
        assertTrue(gate.cuesOn)

        // Zero-disable restores legacy behavior (ratio ~ 1.62 passes legacy 0.62 * 1.2 = 0.74)
        val off = th.withOverride("frmOhpMinHeadroomTorsoRatio", 0.0)
        assertTrue(FramingEvaluator.evaluate(tightFrames.first(), LiftType.OVERHEAD_PRESS, BodySide.LEFT, off).barRegionVisible)
        assertEquals(TrackingCheck.GOOD_MESSAGE, TrackingCheck.evaluateBeforeSet(tightFrames, LiftType.OVERHEAD_PRESS, off).message)
    }

    @Test fun `FRM-6 TRK-3 hidden parts take priority, non-OHP unaffected, and mid-press wrists skipped`() {
        val tightFrames = portraitOhpFrames(shiftUp = 0.33)

        // Hidden wrists -> PARTS_HIDDEN wins over low headroom
        val hiddenWrists = tightFrames.map { f ->
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.LEFT_WRIST.index || idx == LandmarkIndex.RIGHT_WRIST.index) {
                    lm.copy(visibility = 0.05)
                } else lm
            })
        }
        assertEquals(
            TrackingCheckVerdict.PARTS_HIDDEN,
            TrackingCheck.evaluateBeforeSet(hiddenWrists, LiftType.OVERHEAD_PRESS, th).verdict
        )

        // Non-OHP lifts unaffected
        assertTrue(FramingEvaluator.evaluate(tightFrames.first(), LiftType.DEADLIFT, BodySide.LEFT, th).barRegionVisible)
        assertEquals(TrackingCheck.GOOD_MESSAGE, TrackingCheck.evaluateBeforeSet(tightFrames, LiftType.DEADLIFT, th).message)

        // Mid-press frames (both wrists well above nose) do not trigger standing headroom warning
        val overheadWrists = tightFrames.map { f ->
            val ny = f.imageLandmark(LandmarkIndex.NOSE).y
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.LEFT_WRIST.index || idx == LandmarkIndex.RIGHT_WRIST.index) {
                    lm.copy(y = (ny - 0.12).coerceAtLeast(0.01))
                } else lm
            })
        }
        assertEquals(
            TrackingCheck.GOOD_MESSAGE,
            TrackingCheck.evaluateBeforeSet(overheadWrists, LiftType.OVERHEAD_PRESS, th).message
        )

        // Descriptor in Framing section and round-trip
        val d = ThresholdConfig.DESCRIPTORS.first { it.key == "frmOhpMinHeadroomTorsoRatio" }
        assertEquals("Framing", d.section)
        assertEquals(2.0, d.defaultValue, 0.0)
        assertEquals(2.4, th.withOverride(d.key, 2.4).toMap().getValue(d.key), 0.0)

        // Live counting still counts all reps on tight-headroom OHP when requireGreenFramingForAutoArm = false
        val tightSet = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 2)
        )
        val live = LiveCoachingSession(
            liftType = LiftType.OVERHEAD_PRESS,
            initialScalePxPerCm = 3.5,
            requireGreenFramingForAutoArm = false,
            thresholds = th
        )
        var last = live.processFrame(tightSet.first())
        for (i in 1 until tightSet.size) last = live.processFrame(tightSet[i])
        assertEquals(2, last.stateSnapshot.repCount)
    }
}
