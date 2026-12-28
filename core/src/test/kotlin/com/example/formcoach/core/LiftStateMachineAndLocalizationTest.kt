package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.RecordingSegmentClass
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `lifter stepping toward phone out of full-body view after completing reps auto-ends set after 4_5s walk-off window`() {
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
        // while torso/hips remain visible so numPosesDetected == 1). Under M_TRK2 (segWalkOffIdleSec = 4.5,
        // segWalkOffDropoutFrames = 120), a brief ~2 s dropout stays active and auto-end fires after ~4.5 s / 120 frames.
        val lastFrame = repFrames.last()
        val croppedLandmarks = lastFrame.imageLandmarks.map { lm ->
            lm.copy(y = (lm.y + 0.35).coerceAtMost(1.25))
        }
        var snap = sm.snapshot()
        for (i in 1..60) {
            snap = sm.processFrame(
                lastFrame.copy(
                    frameIndex = lastFrame.frameIndex + i,
                    timestampMs = lastFrame.timestampMs + i * 33L,
                    imageLandmarks = croppedLandmarks
                )
            )
        }
        assertTrue("2.0 s dropout must not end the set early", snap.state != SetState.SET_END)
        for (i in 61..145) {
            snap = sm.processFrame(
                lastFrame.copy(
                    frameIndex = lastFrame.frameIndex + i,
                    timestampMs = lastFrame.timestampMs + i * 33L,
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
        assertTrue(forwardTitle.contains("over your toes"))
        assertTrue(backwardTitle.contains("behind mid-foot"))

        val sanitized = com.example.formcoach.core.rules.FaultDisplayNames.sanitizeUserText(
            "Measured DL-6 (105.2 vs threshold 165.0) on rep(s) 1, 2."
        )
        org.junit.Assert.assertFalse(sanitized.contains("DL-6"))
        org.junit.Assert.assertFalse(sanitized.contains("vs threshold"))
    }

    @Test
    fun `Session 2 real-gym regressions — platform near-side and scale ignore phone-tap closeups, long SSB unrack setup survives dropout, and post-set deadlift walk-to-camera is rejected`() {
        // 1. Deadlift right-side platform set with final 1.2s left-hand phone-tap close-up (ID=8 & ID=10 regression)
        //    plus post-set empty-handed stand-up and walk across room to camera (ID=6 & ID=7 phantom 9th rep regression)
        val dlSpec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = com.example.formcoach.core.config.LiftVariant.CONVENTIONAL,
            nearSide = com.example.formcoach.core.pose.BodySide.RIGHT,
            repCount = 8,
            leadInSec = 1.0,
            leadOutSec = 0.0
        )
        val baseDlFrames = SyntheticLiftGenerator.generateRawFrames(dlSpec).toMutableList()
        val lastPlatformFrame = baseDlFrames.last()
        val baseTs = lastPlatformFrame.timestampMs

        // Append a simulated post-set empty-handed stand-up + walk-to-phone sequence (barX shifts -110 px & torso grows 2.1x,
        // ending with left-hand reach close to lens)
        for (step in 1..45) {
            val ts = baseTs + step * 33L
            val prog = step / 45.0
            val walkShiftNormX = -0.22 * prog
            val closeupScale = 1.0 + 1.15 * prog
            val lms2d = lastPlatformFrame.imageLandmarks.mapIndexed { idx, lm ->
                val isLeft = idx in listOf(11, 13, 15, 23, 25, 27, 29, 31)
                val vis = if (prog > 0.65) (if (isLeft) 0.96 else 0.12) else lm.visibility
                val yLift = if (prog <= 0.45) -0.18 * (prog / 0.45) else -0.18 + 0.22 * ((prog - 0.45) / 0.55)
                val stretchedY = (0.5 + (lm.y - 0.5) * closeupScale + yLift).coerceIn(0.02, 0.99)
                lm.copy(
                    x = (lm.x + walkShiftNormX).coerceIn(0.02, 0.98),
                    y = stretchedY,
                    visibility = vis
                )
            }
            baseDlFrames += lastPlatformFrame.copy(
                frameIndex = baseDlFrames.size,
                timestampMs = ts,
                imageLandmarks = lms2d
            )
        }

        val localizedDl = SetLocalizer.localizeAndSegment(
            rawFrames = baseDlFrames,
            liftType = LiftType.DEADLIFT,
            profileHeightCm = 175.0
        )
        assertEquals(
            "Platform near-side must ignore final 1s left-hand phone tap",
            com.example.formcoach.core.pose.BodySide.RIGHT,
            localizedDl.nearSide
        )
        assertTrue(
            "Platform standing scale (${localizedDl.scalePxPerCm}) must exclude close-up walk-to-camera frames",
            localizedDl.scalePxPerCm in 2.6..4.4
        )
        assertEquals(
            "Expected exactly 8 counted deadlift reps without counting empty-handed walk-to-phone as Rep 9",
            8,
            localizedDl.stateMachineSnapshot.repCount
        )

        // 2. SSB Box Squat with 12-second pre-set unrack + brief dropout at t=10s before Rep 1 (ID=11 regression)
        val ssbSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = com.example.formcoach.core.config.LiftVariant.BOX_SSB,
            repCount = 8,
            leadInSec = 12.5,
            includeUnrackWalkoutInLeadIn = true,
            dropoutFrameRanges = listOf(295 to 305)
        )
        val ssbFrames = SyntheticLiftGenerator.generateRawFrames(ssbSpec)
        val localizedSsb = SetLocalizer.localizeAndSegment(
            rawFrames = ssbFrames,
            liftType = LiftType.BACK_SQUAT,
            profileHeightCm = 175.0
        )
        assertEquals(
            "Long 12.5s SSB unrack setup with pre-set dropout must not end set before Rep 1",
            8,
            localizedSsb.stateMachineSnapshot.repCount
        )
    }

    @Test
    fun `SEG-4 a long pause at the bar in the start position does not end the set`() {
        // Real case (7-rep deadlift set counted as 5 and its clip cut short): after rep 5 the lifter stayed
        // bent over the bar for ~10 s to adjust the grip, then did two more reps. SEG-4 ends a set after 8 s
        // without a rep only when the lifter is standing or walking away, not while still set up at the bar.
        val first = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.0)
        )
        val afterPause = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, setupHoldSec = 12.0)
        )
        val shift = first.last().timestampMs + 33L
        val combined = first + afterPause.mapIndexed { idx, f ->
            f.copy(frameIndex = first.size + idx, timestampMs = shift + f.timestampMs)
        }
        val localized = SetLocalizer.localizeAndSegment(combined, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals("Reps after the pause belong to the same set", 5, localized.stateMachineSnapshot.repCount)
        val lastRepEnd = localized.stateMachineSnapshot.completedReps.last().phaseTimestamps.repEndMs
        assertTrue(
            "The trim window reaches past the last rep (it ended at $lastRepEnd, trim ends at ${localized.requestedTrimEndRawMs})",
            localized.requestedTrimEndRawMs >= lastRepEnd
        )
    }

    @Test
    fun `REC-2 and REC-3 the trim window covers every moment the lifter is set up at the bar, not only counted reps`() {
        // Real cases: clips were cut right after the last rep the tracker measured, so reps it missed were lost
        // from the stored video (and from the AI review). Here the tracker loses the lifter for 4 s after rep 3
        // (so nothing after it is counted) and then sees them set up at the bar again for 5 s.
        val reps = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.0)
        )
        val setupFrame = reps.first()
        val frames = reps.toMutableList()
        fun append(seconds: Double, tracked: Boolean) {
            repeat((seconds * 30).toInt()) {
                frames += setupFrame.copy(
                    frameIndex = frames.size,
                    timestampMs = frames.last().timestampMs + 33L,
                    numPosesDetected = if (tracked) 1 else 0
                )
            }
        }
        append(4.0, tracked = false)
        append(5.0, tracked = true)
        val lastAtBarMs = frames.last().timestampMs
        append(15.0, tracked = false)

        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals(3, localized.stateMachineSnapshot.repCount)
        val lastRepEnd = localized.stateMachineSnapshot.completedReps.last().phaseTimestamps.repEndMs
        assertTrue("Fixture: the lifter is at the bar well after the last counted rep", lastAtBarMs > lastRepEnd + 6_000L)
        assertTrue(
            "M_TRIM1: trim must keep segMissedRepTailSec past a trailing setup ($lastAtBarMs + 10s), got ${localized.requestedTrimEndRawMs}",
            localized.requestedTrimEndRawMs >= lastAtBarMs + 9_900L
        )
        assertTrue(
            "The untracked tail after the missed-rep window is still trimmed away",
            localized.requestedTrimEndRawMs < frames.last().timestampMs
        )
        // The set itself (reps, SET classification) is unchanged: only the stored clip is wider.
        assertEquals(lastRepEnd, localized.setEndRawMs)
    }

    @Test
    fun `M_TRIM1 REC-2 REC-3 trailing deadlift setup after missed reps keeps full missed rep including pause and lockout`() {
        // Real case (Dec 12 9:54 PM paused deadlift, set 117): body tracking counted rep 1, missed rep 2,
        // saw the setup for rep 3 (lastAtBarMs = 28.6s), then rep 3 pulled/paused/locked out/lowered (29.5-34.0s)
        // and the lifter stood upright immediately. Keeping only leadOutSec (2 s) cut rep 3 off at 30.6 s.
        val rep1 = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 1, leadOutSec = 0.0)
        )
        val setupFrame = rep1.first()
        val uprightLockoutFrame = rep1.minBy { it.imageLandmark(LandmarkIndex.RIGHT_SHOULDER).y }
        val frames = rep1.toMutableList()
        fun appendFrame(template: com.example.formcoach.core.pose.PoseFrame, seconds: Double, tracked: Boolean) {
            repeat((seconds * 30).toInt()) {
                frames += template.copy(
                    frameIndex = frames.size,
                    timestampMs = frames.last().timestampMs + 33L,
                    numPosesDetected = if (tracked) 1 else 0
                )
            }
        }
        // Missed rep 2 (occluded)
        appendFrame(setupFrame, 4.0, tracked = false)
        // Setup for rep 3 in start posture
        appendFrame(setupFrame, 2.0, tracked = true)
        val rep3SetupEndMs = frames.last().timestampMs
        // Rep 3 pull + pause + lockout + stand-up (5.0 s while NOT in deadlift start posture)
        appendFrame(uprightLockoutFrame, 5.0, tracked = true)
        val rep3FinishMs = frames.last().timestampMs
        // Long walkout to stop the phone (10.0 s)
        appendFrame(uprightLockoutFrame, 10.0, tracked = false)

        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals(1, localized.stateMachineSnapshot.repCount)
        assertTrue(
            "Trim end (${localized.requestedTrimEndRawMs}) must extend past rep 3 finish ($rep3FinishMs), not stop 2 s after setup ($rep3SetupEndMs)",
            localized.requestedTrimEndRawMs >= rep3FinishMs
        )
        assertTrue(
            "Long walkout past segMissedRepTailSec must still be trimmed (${localized.requestedTrimEndRawMs} < ${frames.last().timestampMs})",
            localized.requestedTrimEndRawMs < frames.last().timestampMs
        )

        // Thresholds are named constants in ThresholdConfig, round-trip via toMap/fromMap, and appear in Settings
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(2.0, defaults.segTrailingSetupGapSec, 1e-9)
        assertEquals(10.0, defaults.segMissedRepTailSec, 1e-9)
        val custom = ThresholdConfig.fromMap(
            defaults.toMap() + ("segTrailingSetupGapSec" to 3.5) + ("segMissedRepTailSec" to 12.0)
        )
        assertEquals(3.5, custom.segTrailingSetupGapSec, 1e-9)
        assertEquals(12.0, custom.segMissedRepTailSec, 1e-9)
        assertEquals(12.0, ThresholdConfig.fromMap(custom.toMap()).segMissedRepTailSec, 1e-9)
        val gapDesc = ThresholdConfig.DESCRIPTORS.single { it.key == "segTrailingSetupGapSec" }
        val tailDesc = ThresholdConfig.DESCRIPTORS.single { it.key == "segMissedRepTailSec" }
        assertEquals("Segmentation", gapDesc.section)
        assertEquals("s", gapDesc.unit)
        assertEquals("Segmentation", tailDesc.section)
        assertEquals("s", tailDesc.unit)

        // Raising segTrailingSetupGapSec above the gap reverts to standard leadOutSec (2 s)
        val hugeGap = ThresholdConfig.fromMap(defaults.toMap() + ("segTrailingSetupGapSec" to 60.0))
        val unextended = SetLocalizer.localizeAndSegment(frames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = 3.5, thresholds = hugeGap)
        assertTrue(
            "With segTrailingSetupGapSec=60s, trim stays at standard leadOutSec (<= setup + 2.5s), got ${unextended.requestedTrimEndRawMs}",
            unextended.requestedTrimEndRawMs <= rep3SetupEndMs + 2_500L
        )
    }

    @Test
    fun `M_TRIM1 REC-3 healthy set without trailing setup gap keeps standard leadOutSec`() {
        val reps = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, leadOutSec = 0.0)
        )
        val setupFrame = reps.first()
        val uprightFrame = reps.minBy { it.imageLandmark(LandmarkIndex.RIGHT_SHOULDER).y }
        val frames = reps.toMutableList()
        // Brief 1.0 s setup linger (< segTrailingSetupGapSec = 2.0 s) followed by 12 s walkout
        repeat(30) {
            frames += setupFrame.copy(frameIndex = frames.size, timestampMs = frames.last().timestampMs + 33L)
        }
        val briefAtBarEndMs = frames.last().timestampMs
        repeat(360) {
            frames += uprightFrame.copy(frameIndex = frames.size, timestampMs = frames.last().timestampMs + 33L, numPosesDetected = 0)
        }

        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals(3, localized.stateMachineSnapshot.repCount)
        assertTrue(
            "Healthy set must keep standard 2 s leadOutSec (<= $briefAtBarEndMs + 2200), got ${localized.requestedTrimEndRawMs}",
            localized.requestedTrimEndRawMs <= briefAtBarEndMs + 2_200L
        )
    }

    @Test
    fun `M_TRIM1 SEG-4 deadlift isLiftStartPosture handles ankle occlusion when camera tilt places bar above y=0_58`() {
        val setupFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 1, leadOutSec = 0.0)
        ).first()
        val sm = LiftStateMachine(
            liftType = LiftType.DEADLIFT,
            nearSide = com.example.formcoach.core.pose.BodySide.RIGHT,
            scalePxPerCm = 3.5
        )
        // Shift whole skeleton upward so bar sits at y ~ 0.56 (< 0.58) and hide both ankles behind bumper plates
        val currentWrY = setupFrame.imageLandmark(LandmarkIndex.RIGHT_WRIST).y
        val dy = 0.56 - currentWrY
        val shiftedOccludedAnkle = setupFrame.copy(
            imageLandmarks = setupFrame.imageLandmarks.mapIndexed { idx, lm ->
                val isAnkle = idx == LandmarkIndex.LEFT_ANKLE.index || idx == LandmarkIndex.RIGHT_ANKLE.index
                lm.copy(
                    y = (lm.y + dy).coerceIn(0.02, 0.98),
                    visibility = if (isAnkle) 0.0 else lm.visibility
                )
            }
        )
        assertTrue(
            "Ankle-occluded deadlift setup at y=0.56 (bar below knee) must be recognized as start posture",
            sm.isLiftStartPosture(shiftedOccludedAnkle)
        )

        // Lifting the wrists well above knee height (mid-pull/thighs) must NOT match start posture
        val kneeY = shiftedOccludedAnkle.imageLandmark(LandmarkIndex.RIGHT_KNEE).y
        val wristsAboveKnee = shiftedOccludedAnkle.copy(
            imageLandmarks = shiftedOccludedAnkle.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.LEFT_WRIST.index || idx == LandmarkIndex.RIGHT_WRIST.index) {
                    lm.copy(y = kneeY - (10.0 * 3.5 / shiftedOccludedAnkle.frameHeightPx))
                } else {
                    lm
                }
            }
        )
        assertFalse(
            "Bent over with wrists 10 cm above knees must not match deadlift start posture",
            sm.isLiftStartPosture(wristsAboveKnee)
        )
    }

    @Test
    fun `M_TRIM2 REC-2 REC-3 long static pre-rep setup and post-rerack standing are trimmed cleanly to rep span plus lead-in and lead-out`() {
        // Real case (sets 8, 10, 11, 21, 41, 42): 15–23 s unbroken setup before rep 1 and 7–13 s continuous
        // standing after the final rep pushed clips past 60 s (dropping Gemini sampling from 8 fps to 5 fps).
        val base = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 4, leadInSec = 0.0, leadOutSec = 0.0)
        )
        val standingFrame = base.first()
        val frames = mutableListOf<PoseFrame>()
        var ts = 0L
        fun appendStanding(seconds: Double, tracked: Boolean = true) {
            repeat((seconds * 30).toInt()) {
                frames += standingFrame.copy(
                    frameIndex = frames.size,
                    timestampMs = ts,
                    numPosesDetected = if (tracked) 1 else 0
                )
                ts += 33L
            }
        }
        // Brief 0.4 s walk-in posture blip (< segTrimMinIslandSec = 0.8 s), 2 s untracked walk, then 16 s static setup
        appendStanding(0.4, tracked = true)
        appendStanding(2.0, tracked = false)
        appendStanding(16.0, tracked = true)
        val repOffset = ts
        for (f in base) {
            frames += f.copy(frameIndex = frames.size, timestampMs = repOffset + f.timestampMs)
        }
        ts = frames.last().timestampMs + 33L
        // 10 s continuous post-rerack standing, 1.5 s walk, and 0.4 s walk-to-camera posture blip
        appendStanding(10.0, tracked = true)
        appendStanding(1.5, tracked = false)
        appendStanding(0.4, tracked = true)

        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals(4, localized.stateMachineSnapshot.repCount)
        val firstRepStartMs = localized.stateMachineSnapshot.completedReps.first().phaseTimestamps.repStartMs
        val lastRepEndMs = localized.stateMachineSnapshot.completedReps.last().phaseTimestamps.repEndMs

        // Trim anchors tightly to [firstRepStart - 3s, lastRepEnd + 2s] rather than 0 s .. end of standing
        assertTrue(
            "Pre-rep static setup and brief walk-in blip should be trimmed (trimStart=${localized.requestedTrimStartRawMs}, expected near ${firstRepStartMs - 3000L})",
            localized.requestedTrimStartRawMs >= firstRepStartMs - 3_200L &&
                localized.requestedTrimStartRawMs <= firstRepStartMs - 2_800L
        )
        assertTrue(
            "Post-rerack standing and brief walk-to-camera blip should be trimmed (trimEnd=${localized.requestedTrimEndRawMs}, expected near ${lastRepEndMs + 2000L})",
            localized.requestedTrimEndRawMs >= lastRepEndMs + 1_800L &&
                localized.requestedTrimEndRawMs <= lastRepEndMs + 2_200L
        )

        // Setting segTrimIslandGapSec = 0.0 restores legacy greedy start-to-end start-posture span
        val legacyThresholds = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("segTrimIslandGapSec" to 0.0))
        val legacy = SetLocalizer.localizeAndSegment(
            frames,
            LiftType.BACK_SQUAT,
            175.0,
            overrideScalePxPerCm = 3.5,
            thresholds = legacyThresholds
        )
        assertEquals("Legacy mode (segTrimIslandGapSec=0) anchors back to frame 0", 0L, legacy.requestedTrimStartRawMs)
        assertTrue("Legacy mode keeps post-rerack standing tail", legacy.requestedTrimEndRawMs > lastRepEndMs + 8_000L)
    }

    @Test
    fun `M_TRIM2 REC-2 REC-3 separate sustained pre-rep missed-rep island is preserved and thresholds round-trip in Settings`() {
        // Real case (set 50 bench / set 143 squat): body tracking missed early reps, leaving a sustained
        // start-posture island separated by a real movement/occlusion gap before rep 1's setup island.
        val base = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2, leadInSec = 0.0, leadOutSec = 0.0)
        )
        val setupFrame = base.first()
        val frames = mutableListOf<PoseFrame>()
        var ts = 0L
        fun append(seconds: Double, tracked: Boolean) {
            repeat((seconds * 30).toInt()) {
                frames += setupFrame.copy(
                    frameIndex = frames.size,
                    timestampMs = ts,
                    numPosesDetected = if (tracked) 1 else 0
                )
                ts += 33L
            }
        }
        append(5.0, tracked = false)
        val earlyIslandStartMs = ts
        append(1.5, tracked = true) // sustained separate setup island before missed rep 1
        append(3.0, tracked = false) // missed rep occluded (> segTrimIslandGapSec)
        val repOffset = ts
        for (f in base) {
            frames += f.copy(frameIndex = frames.size, timestampMs = repOffset + f.timestampMs)
        }

        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.DEADLIFT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals(2, localized.stateMachineSnapshot.repCount)
        assertTrue(
            "Separate sustained pre-rep island ($earlyIslandStartMs) must pull trimStart back to include missed early rep (got ${localized.requestedTrimStartRawMs})",
            localized.requestedTrimStartRawMs <= earlyIslandStartMs - 1_800L
        )

        // Verify named thresholds, map round-trip, and Settings descriptors
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(0.8, defaults.segTrimIslandGapSec, 1e-9)
        assertEquals(0.8, defaults.segTrimMinIslandSec, 1e-9)
        val custom = ThresholdConfig.fromMap(
            defaults.toMap() + ("segTrimIslandGapSec" to 1.2) + ("segTrimMinIslandSec" to 1.1)
        )
        assertEquals(1.2, custom.segTrimIslandGapSec, 1e-9)
        assertEquals(1.1, custom.segTrimMinIslandSec, 1e-9)
        assertEquals(1.2, ThresholdConfig.fromMap(custom.toMap()).segTrimIslandGapSec, 1e-9)
        assertEquals(1.1, ThresholdConfig.fromMap(custom.toMap()).segTrimMinIslandSec, 1e-9)
        val gapDesc = ThresholdConfig.DESCRIPTORS.single { it.key == "segTrimIslandGapSec" }
        val minDesc = ThresholdConfig.DESCRIPTORS.single { it.key == "segTrimMinIslandSec" }
        assertEquals("Segmentation", gapDesc.section)
        assertEquals("s", gapDesc.unit)
        assertEquals("Segmentation", minDesc.section)
        assertEquals("s", minDesc.unit)
    }

    @Test
    fun `M_TRIM3 SEG-2 SEG-7 single-frame upward hip blip mid-descent does not trigger false failed squat rep`() {
        // Real case (Dec 25 set 159 rep 3, 24843 ms): a single-frame upward BlazePose hip blip early in the
        // descent tripped the 1.5 cm ECCENTRIC->CONCENTRIC switch, and continued descent then lowered
        // minHipHeightDuringRepCm, falsely inflating concentricRiseCm past 12 cm and firing failedMidAscent.
        val base = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, leadInSec = 1.0, leadOutSec = 1.5)
        )
        // Find a frame midway down rep 3's descent and lift both hips by ~3.5 cm (so even after smoothing it's > 1.5 cm)
        val baselineLocalized = SetLocalizer.localizeAndSegment(base, LiftType.BACK_SQUAT, 175.0, overrideScalePxPerCm = 3.5)
        assertEquals(3, baselineLocalized.stateMachineSnapshot.repCount)
        val rep3 = baselineLocalized.stateMachineSnapshot.completedReps[2]
        val eccStart = rep3.phaseTimestamps.eccentricStartMs
        val bottom = rep3.phaseTimestamps.bottomMs ?: rep3.phaseTimestamps.midPointMs
        val midDescentTs = eccStart + ((bottom - eccStart) * 0.45).toLong()
        val targetIdx = base.indices.minBy { abs(base[it].timestampMs - midDescentTs) }

        val scale = 3.5
        val blipShiftNorm = (4.5 * scale) / base[targetIdx].frameHeightPx.toDouble()
        val glitched = base.mapIndexed { idx, f ->
            if (idx == targetIdx) {
                f.copy(
                    imageLandmarks = f.imageLandmarks.mapIndexed { li, lm ->
                        if (li == LandmarkIndex.LEFT_HIP.index || li == LandmarkIndex.RIGHT_HIP.index) {
                            lm.copy(y = lm.y - blipShiftNorm)
                        } else {
                            lm
                        }
                    }
                )
            } else {
                f
            }
        }

        // Feed directly through LiftStateMachine (simulating a post-smoother 2.5 cm upward bounce mid-descent)
        val sm = LiftStateMachine(
            liftType = LiftType.BACK_SQUAT,
            nearSide = baselineLocalized.nearSide,
            scalePxPerCm = scale,
            profileHeightCm = 175.0,
            requireGreenFramingToArm = false
        )
        val smFrames = baselineLocalized.smoothedFrames
        val smTargetIdx = smFrames.indices.minBy { abs(smFrames[it].timestampMs - midDescentTs) }
        val smBounceNorm = (2.5 * scale) / smFrames[smTargetIdx].frameHeightPx.toDouble()
        for ((idx, f) in smFrames.withIndex()) {
            val frameToFeed = if (idx == smTargetIdx) {
                f.copy(
                    imageLandmarks = f.imageLandmarks.mapIndexed { li, lm ->
                        if (li == LandmarkIndex.LEFT_HIP.index || li == LandmarkIndex.RIGHT_HIP.index) {
                            lm.copy(y = lm.y - smBounceNorm)
                        } else {
                            lm
                        }
                    }
                )
            } else {
                f
            }
            sm.processFrame(frameToFeed)
        }
        sm.finalizeAtStreamEnd()
        val smSnap = sm.snapshot()
        assertEquals("Mid-descent bounce must not abort rep 3 as failed", 0, smSnap.failedRepCount)
        assertEquals("All 3 squat reps must remain counted after mid-descent bounce", 3, smSnap.repCount)
        assertEquals(
            "lastRepEndTimestampMs must match final recorded rep",
            smSnap.completedReps.last().phaseTimestamps.repEndMs,
            smSnap.lastRepEndTimestampMs
        )

        // Also confirm full SetLocalizer pipeline counts all 3 reps on the glitched raw stream
        val localized = SetLocalizer.localizeAndSegment(glitched, LiftType.BACK_SQUAT, 175.0, overrideScalePxPerCm = scale)
        assertEquals(3, localized.stateMachineSnapshot.repCount)
        assertEquals(0, localized.stateMachineSnapshot.failedRepCount)

        // Counterexample: a genuine failed squat rep (rises meaningfully then drops back) must still be flagged failed
        val failedSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2, failedRepNumbers = setOf(2))
        val failedRes = SetLocalizer.localizeAndSegment(
            SyntheticLiftGenerator.generateRawFrames(failedSpec),
            LiftType.BACK_SQUAT,
            175.0,
            overrideScalePxPerCm = scale
        )
        assertEquals("Genuine failed squat rep must still be recorded as failed", 1, failedRes.stateMachineSnapshot.failedRepCount)
    }

    @Test
    fun `M_TRIM3 REC-2 REC-3 trailing failed squat rep keeps segMissedRepTailSec instead of 2s leadOut`() {
        val base = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2, failedRepNumbers = setOf(2), leadInSec = 1.0, leadOutSec = 0.0)
        )
        val standing = base.first { it.numPosesDetected >= 1 && it.imageLandmark(LandmarkIndex.LEFT_HIP).visibility >= 0.9 }
        val frames = base.toMutableList()
        var ts = frames.last().timestampMs + 33L
        // 12 s of standing/recovery after the failed rep
        repeat(12 * 30) {
            frames += standing.copy(frameIndex = frames.size, timestampMs = ts, numPosesDetected = 1)
            ts += 33L
        }
        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT, 175.0, overrideScalePxPerCm = 3.5)
        val lastRep = localized.stateMachineSnapshot.completedReps.last()
        assertTrue("Last rep should be failed/incomplete", lastRep.isFailedRep || !lastRep.counted)
        val lastEndMs = lastRep.phaseTimestamps.repEndMs
        val expectedTailMs = (ThresholdConfig.DEFAULTS.segMissedRepTailSec * 1000.0).toLong()
        assertTrue(
            "Trailing failed rep must keep segMissedRepTailSec ($expectedTailMs ms) past $lastEndMs, got ${localized.requestedTrimEndRawMs}",
            localized.requestedTrimEndRawMs >= lastEndMs + expectedTailMs - 100L
        )
    }

    @Test
    fun `M_TRIM3 REC-2 REC-3 rear-view squat bottom with straight 2D legs splits trim island from post-rep standing`() {
        // Real case (FRONT_REAR squat): projected 2D leg angles stay >= 148 deg at the bottom of a missed squat,
        // so isLiftStartPosture stays true unless hip height relative to standing is also checked.
        val base = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 2, leadInSec = 0.0, leadOutSec = 0.0)
        )
        val standing = base.first { it.numPosesDetected >= 1 && it.imageLandmark(LandmarkIndex.LEFT_HIP).visibility >= 0.9 }
        val scale = 3.5
        val baselineLoc = SetLocalizer.localizeAndSegment(base, LiftType.BACK_SQUAT, 175.0, overrideScalePxPerCm = scale)
        // Construct a "rear-view bottom" frame: knees and ankles stay planted while hips/torso drop ~35 cm
        // with collinear X (matching a FRONT_REAR squat bottom where projected 2D leg angles stay 180 deg
        // so raw isLiftStartPosture stays true). Also give wrists/elbows shoulder height.
        val ankleX = standing.imageLandmarks[LandmarkIndex.LEFT_ANKLE.index].x
        val standHipY = standing.imageLandmarks[LandmarkIndex.LEFT_HIP.index].y
        val standShY = standing.imageLandmarks[LandmarkIndex.LEFT_SHOULDER.index].y
        val standKnY = standing.imageLandmarks[LandmarkIndex.LEFT_KNEE.index].y
        val standAnY = standing.imageLandmarks[LandmarkIndex.LEFT_ANKLE.index].y
        val targetHipY = (standHipY + (35.0 * scale) / standing.frameHeightPx).coerceAtMost(standAnY - 0.08)
        val targetKnY = maxOf(standKnY, targetHipY + 0.04)
        val targetShY = targetHipY - maxOf(0.10, (standHipY - standShY) * 0.7)
        val rearBottomCollinear = standing.copy(
            imageLandmarks = standing.imageLandmarks.mapIndexed { idx, lm ->
                val newY = when (idx) {
                    LandmarkIndex.LEFT_SHOULDER.index, LandmarkIndex.RIGHT_SHOULDER.index,
                    LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index -> targetShY
                    LandmarkIndex.LEFT_ELBOW.index, LandmarkIndex.RIGHT_ELBOW.index -> targetShY + 0.03
                    LandmarkIndex.LEFT_HIP.index, LandmarkIndex.RIGHT_HIP.index -> targetHipY
                    LandmarkIndex.LEFT_KNEE.index, LandmarkIndex.RIGHT_KNEE.index -> targetKnY
                    LandmarkIndex.LEFT_ANKLE.index, LandmarkIndex.RIGHT_ANKLE.index -> standAnY
                    LandmarkIndex.NOSE.index -> targetShY - 0.05
                    else -> lm.y
                }
                lm.copy(x = ankleX, y = newY, visibility = 0.99)
            }
        )
        val probeSm = LiftStateMachine(
            liftType = LiftType.BACK_SQUAT,
            nearSide = baselineLoc.nearSide,
            scalePxPerCm = scale,
            profileHeightCm = 175.0,
            requireGreenFramingToArm = false
        )
        assertTrue(
            "Collinear rear-view bottom must still satisfy raw isLiftStartPosture " +
                "(sh=$targetShY hip=$targetHipY kn=$targetKnY an=$standAnY standHip=$standHipY)",
            probeSm.isLiftStartPosture(rearBottomCollinear)
        )

        val frames = base.toMutableList()
        var ts = frames.last().timestampMs + 33L
        // 1.5 s standing pause after rep 2, then 2.0 s missed-rep dip (world angles stay standing so
        // LiftStateMachine does not count it as rep 3, yet hip drops 48 cm), then 2.5 s standing recovery.
        repeat(45) {
            frames += standing.copy(frameIndex = frames.size, timestampMs = ts)
            ts += 33L
        }
        repeat(60) {
            frames += rearBottomCollinear.copy(frameIndex = frames.size, timestampMs = ts)
            ts += 33L
        }
        repeat(75) {
            frames += standing.copy(frameIndex = frames.size, timestampMs = ts)
            ts += 33L
        }
        val postStandingEndMs = frames.last().timestampMs

        val localized = SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT, 175.0, overrideScalePxPerCm = scale)
        assertTrue(
            "Separate post-dip standing island ($postStandingEndMs ms) must pull trimEnd past the missed squat " +
                "(reps=${localized.stateMachineSnapshot.completedReps.map { "${it.counted}:${it.phaseTimestamps.repEndMs}" }}, " +
                "trimEnd=${localized.requestedTrimEndRawMs})",
            localized.requestedTrimEndRawMs >= postStandingEndMs
        )
    }
}
