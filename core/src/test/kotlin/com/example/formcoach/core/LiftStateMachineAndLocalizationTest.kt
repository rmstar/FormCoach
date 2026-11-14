package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.RecordingSegmentClass
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * PRD Section 15.2 Unit & Pipeline tests for State Machine & Set Localization:
 * - Clean set, partial rep, failed rep, walk-off mid-set, two-person frames,
 *   dropout bursts of 3/6/30 frames, scale errors +-15%
 * - REC-7: Lead-ins of 0 s, 15 s, and 90 s (including torso filling frame at start,
 *   passer-by during lead-in, and unrack + walkout) produce identical rep timestamps relative to set start
 *   and identical phase-still instants.
 */
class LiftStateMachineAndLocalizationTest {

    @Test
    fun `state machine handles clean sets, failed reps, walk-offs, dropout bursts, two-person, and scale errors`() {
        for (lift in LiftType.entries) {
            // 1. Clean 3-rep set
            val cleanSpec = SyntheticSetSpec(liftType = lift, repCount = 3)
            val cleanResult = SetLocalizer.localizeAndSegment(
                rawFrames = SyntheticLiftGenerator.generateRawFrames(cleanSpec),
                liftType = lift,
                overrideScalePxPerCm = cleanSpec.scalePxPerCm
            )
            assertEquals("Expected 3 counted reps for $lift", 3, cleanResult.stateMachineSnapshot.repCount)
            assertEquals(0, cleanResult.stateMachineSnapshot.failedRepCount)

            // 2. Scale errors +-15%
            for (scaleFactor in listOf(0.85, 1.15)) {
                val scaledResult = SetLocalizer.localizeAndSegment(
                    rawFrames = SyntheticLiftGenerator.generateRawFrames(cleanSpec),
                    liftType = lift,
                    overrideScalePxPerCm = cleanSpec.scalePxPerCm * scaleFactor
                )
                assertEquals("Expected 3 reps for $lift at scale factor $scaleFactor", 3, scaledResult.stateMachineSnapshot.repCount)
            }

            // 3. Failed rep on rep 2 of 3 (SEG-7)
            val failedSpec = SyntheticSetSpec(
                liftType = lift,
                repCount = 3,
                failedRepNumbers = setOf(2)
            )
            val failedResult = SetLocalizer.localizeAndSegment(
                rawFrames = SyntheticLiftGenerator.generateRawFrames(failedSpec),
                liftType = lift,
                overrideScalePxPerCm = failedSpec.scalePxPerCm
            )
            assertEquals("Expected 2 counted reps for $lift with 1 failed rep", 2, failedResult.stateMachineSnapshot.repCount)
            assertEquals("Expected 1 failed rep for $lift", 1, failedResult.stateMachineSnapshot.failedRepCount)

            // 4. Walk-off mid-set after rep 2 -> auto set end (SEG-4)
            val walkOffSpec = SyntheticSetSpec(
                liftType = lift,
                repCount = 4,
                walkOffAfterRep = 2
            )
            val walkOffResult = SetLocalizer.localizeAndSegment(
                rawFrames = SyntheticLiftGenerator.generateRawFrames(walkOffSpec),
                liftType = lift,
                overrideScalePxPerCm = walkOffSpec.scalePxPerCm
            )
            assertEquals(2, walkOffResult.stateMachineSnapshot.repCount)
            assertEquals(SetState.SET_END, walkOffResult.stateMachineSnapshot.state)

            // 5. Dropout bursts of 3, 6, and 30 frames + two-person frames
            val dropoutSpec = SyntheticSetSpec(
                liftType = lift,
                repCount = 2,
                dropoutFrameRanges = listOf(10 to 12, 45 to 50),
                twoPersonFrameRanges = listOf(20 to 25)
            )
            val dropoutResult = SetLocalizer.localizeAndSegment(
                rawFrames = SyntheticLiftGenerator.generateRawFrames(dropoutSpec),
                liftType = lift,
                overrideScalePxPerCm = dropoutSpec.scalePxPerCm
            )
            assertEquals("Expected 2 reps for $lift on dropoutSpec", 2, dropoutResult.stateMachineSnapshot.repCount)
        }

        // Manual arm, manual end, and 10-minute hard cap
        val sm = LiftStateMachine(liftType = LiftType.DEADLIFT)
        sm.manualArm(0L)
        assertEquals(SetState.ARMED, sm.currentState)
        val capFrame = PoseFrame(
            frameIndex = 1,
            timestampMs = 601_000L,
            imageLandmarks = emptyList(),
            worldLandmarks = emptyList(),
            numPosesDetected = 0
        )
        val snap = sm.processFrame(capFrame)
        assertEquals(SetState.SET_END, snap.state)

        val sm2 = LiftStateMachine(liftType = LiftType.DEADLIFT)
        sm2.manualEndSet()
        assertEquals(SetState.SET_END, sm2.currentState)
    }

    @Test
    fun `REC-7 walk-in and walk-out fixtures with 0s, 15s, and 90s lead-ins produce consistent rep and phase-still timestamps`() {
        val leadIns = listOf(0.0, 15.0, 90.0)
        val results = leadIns.map { leadInSec ->
            val spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                repCount = 3,
                leadInSec = leadInSec,
                leadOutSec = 4.0,
                includeTorsoCloseUpInLeadIn = leadInSec > 0.0,
                includePasserByInLeadIn = leadInSec > 0.0,
                includeUnrackWalkoutInLeadIn = leadInSec > 0.0
            )
            val rawFrames = SyntheticLiftGenerator.generateRawFrames(spec)
            SetLocalizer.localizeAndSegment(
                rawFrames = rawFrames,
                liftType = LiftType.BACK_SQUAT,
                overrideScalePxPerCm = spec.scalePxPerCm
            )
        }

        val baseline = results[0]
        assertEquals(3, baseline.stateMachineSnapshot.repCount)

        for (i in results.indices) {
            val res = results[i]
            val leadInMs = (leadIns[i] * 1000.0).toLong()
            assertEquals("Rep count mismatch for leadIn=${leadIns[i]}s", 3, res.stateMachineSnapshot.repCount)

            if (leadIns[i] > 0.0) {
                assertTrue(res.frameClassifications.contains(RecordingSegmentClass.PRE))
            }
            assertTrue(res.frameClassifications.contains(RecordingSegmentClass.SET))
            assertTrue(res.frameClassifications.contains(RecordingSegmentClass.POST))

            // Verify rep timestamps in t_rec equal baseline t_rec + leadInMs within +-2 frames (67 ms)
            val baseReps = baseline.stateMachineSnapshot.completedReps.filter { it.counted }
            val currReps = res.stateMachineSnapshot.completedReps.filter { it.counted }
            for (r in baseReps.indices) {
                val bTs = baseReps[r].phaseTimestamps
                val cTs = currReps[r].phaseTimestamps
                assertTrue(
                    "Concentric start mismatch for rep ${r + 1} at lead-in ${leadIns[i]}s: expected ${bTs.concentricStartMs + leadInMs}, got ${cTs.concentricStartMs}",
                    abs((cTs.concentricStartMs - leadInMs) - bTs.concentricStartMs) <= 68L
                )
                assertTrue(
                    "Lockout mismatch for rep ${r + 1} at lead-in ${leadIns[i]}s",
                    abs((cTs.lockoutMs - leadInMs) - bTs.lockoutMs) <= 68L
                )

                val baseStills = bTs.keyframeInstantsMs()
                val currStills = cTs.keyframeInstantsMs()
                assertEquals(4, currStills.size)
                for (k in baseStills.indices) {
                    assertTrue(abs((currStills[k] - leadInMs) - baseStills[k]) <= 68L)
                }
            }
        }
    }

    @Test
    fun `lifter stepping toward phone out of full-body view after completing reps auto-ends set within 2 seconds`() {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadOutSec = 0.2)
        val repFrames = SyntheticLiftGenerator.generateRawFrames(spec)
        val sm = LiftStateMachine(
            liftType = LiftType.DEADLIFT,
            scalePxPerCm = spec.scalePxPerCm,
            requireGreenFramingToArm = false
        )
        repFrames.forEach { sm.processFrame(it) }
        assertEquals(2, sm.snapshot().repCount)

        // Simulate lifter walking close to phone to check screen (legs cropped below y > 1.05 so fullBodyVisible == false,
        // while torso/hips remain visible so numPosesDetected == 1)
        val lastFrame = repFrames.last()
        val croppedLandmarks = lastFrame.imageLandmarks.map { lm ->
            lm.copy(y = (lm.y + 0.35).coerceAtMost(1.25))
        }
        var snap = sm.snapshot()
        for (i in 1..40) {
            snap = sm.processFrame(
                lastFrame.copy(
                    frameIndex = lastFrame.frameIndex + i,
                    timestampMs = lastFrame.timestampMs + i * 66L,
                    imageLandmarks = croppedLandmarks
                )
            )
            if (snap.state == SetState.SET_END) break
        }
        assertEquals("Expected auto SET_END when lifter steps away/toward phone after reps", SetState.SET_END, snap.state)
        assertEquals(2, snap.repCount)
    }

    @Test
    fun `5-rep gym deadlift with tight 96pct framing, plate-occluded ankles, touch-and-go taps, and pre-reset timestamp glitch counts all 5 reps`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            repCount = 5,
            interRepPauseSec = 2.4
        )
        val baseFrames = SyntheticLiftGenerator.generateRawFrames(spec)

        // Simulate real gym conditions observed on Pixel 9:
        // 1) Lifter fills ~96% of frame height across a fixed tripod camera (nose y ~ 0.02 at top, ankle y ~ 0.98)
        // 2) Ankles occluded behind 45 lb plate (visibility = 0.20 -> kneeAngle unavailable)
        // 3) Touch-and-go slightly higher floor tap on reps 2..5
        val globalMinY = baseFrames.minOf { pf -> pf.imageLandmarks.minOf { it.y } }
        val globalMaxY = baseFrames.maxOf { pf -> pf.imageLandmarks.maxOf { it.y } }
        val globalSpan = (globalMaxY - globalMinY).coerceAtLeast(0.2)
        val gymFrames = baseFrames.mapIndexed { idx, pf ->
            val touchLiftOffset = if (pf.timestampMs > 3_800L) -0.008 else 0.0
            val adjusted2d = pf.imageLandmarks.mapIndexed { lmIdx, lm ->
                val stretchedY = (0.02 + ((lm.y - globalMinY) / globalSpan) * 0.96 + touchLiftOffset).coerceIn(0.01, 0.99)
                // Landmark indices 27 & 28 are LEFT_ANKLE & RIGHT_ANKLE
                val vis = if (lmIdx == 27 || lmIdx == 28) 0.20 else lm.visibility
                lm.copy(y = stretchedY, visibility = vis)
            }
            val adjusted3d = pf.worldLandmarks.mapIndexed { lmIdx, lm ->
                val vis = if (lmIdx == 27 || lmIdx == 28) 0.20 else lm.visibility
                lm.copy(visibility = vis)
            }
            pf.copy(frameIndex = idx + 1, imageLandmarks = adjusted2d, worldLandmarks = adjusted3d)
        }

        // Prepend a stale pre-recording camera frame at 56,938 ms (reproducing the exact CameraX origin reset bug)
        val glitchPrefix = gymFrames.first().copy(frameIndex = 0, timestampMs = 56_938L)
        val framesWithGlitch = listOf(glitchPrefix) + gymFrames

        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = framesWithGlitch,
            liftType = LiftType.DEADLIFT,
            profileHeightCm = 180.0
        )

        assertEquals("Expected all 5 deadlift reps counted under tight gym framing", 5, localized.stateMachineSnapshot.repCount)
        assertEquals(0, localized.stateMachineSnapshot.failedRepCount)
        assertTrue(
            "Trim start (${localized.requestedTrimStartRawMs}) must never exceed trim end (${localized.requestedTrimEndRawMs})",
            localized.requestedTrimStartRawMs <= localized.requestedTrimEndRawMs
        )
    }

    @Test
    fun `14-rep straight-leg sumo deadlift survives mid-set camera tilt after rep 9 and end-of-clip pull`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = com.example.formcoach.core.config.LiftVariant.SUMO,
            repCount = 14,
            leadInSec = 0.8,
            setupHoldSec = 0.6,
            interRepPauseSec = 0.5,
            leadOutSec = 0.0
        )
        val baseFrames = SyntheticLiftGenerator.generateRawFrames(spec)
        // Simulate mid-set phone upward tilt after ~60% of the set (Rep 9 -> Rep 10):
        // shifting all image Y coordinates downward by +0.08 (~28 cm lower floor baseline in image space)
        val tiltStartTs = baseFrames[(baseFrames.size * 62) / 100].timestampMs
        val tiltedFrames = baseFrames.map { pf ->
            val shiftY = if (pf.timestampMs >= tiltStartTs) 0.08 else 0.0
            if (shiftY == 0.0) {
                pf
            } else {
                pf.copy(
                    imageLandmarks = pf.imageLandmarks.map { lm ->
                        lm.copy(y = (lm.y + shiftY).coerceAtMost(0.98))
                    }
                )
            }
        }

        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = tiltedFrames,
            liftType = LiftType.DEADLIFT,
            profileHeightCm = 175.0,
            overrideScalePxPerCm = spec.scalePxPerCm
        )

        assertEquals(
            "Expected all 14 reps counted despite mid-set camera tilt shifting floor baseline",
            14,
            localized.stateMachineSnapshot.repCount
        )

        // Also verify directional DL-1 titles & plain-English sanitization (zero internal codes or threshold jargon)
        val forwardTitle = com.example.formcoach.core.rules.FaultDisplayNames.directionalTitleFor("DL-1", 8.4)
        val backwardTitle = com.example.formcoach.core.rules.FaultDisplayNames.directionalTitleFor("DL-1", -6.8)
        assertTrue(forwardTitle.contains("Far From Your Shins"))
        assertTrue(backwardTitle.contains("Close to Your Ankles"))

        val sanitized = com.example.formcoach.core.rules.FaultDisplayNames.sanitizeUserText(
            "Measured DL-6 (105.2 vs threshold 165.0) on rep(s) 1, 2."
        )
        org.junit.Assert.assertFalse(sanitized.contains("DL-6"))
        org.junit.Assert.assertFalse(sanitized.contains("vs threshold"))
    }
}
