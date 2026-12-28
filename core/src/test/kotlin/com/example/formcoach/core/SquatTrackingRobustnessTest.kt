package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.overlay.EvidenceRole
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SetState
import com.example.formcoach.core.state.SquatVariantClassifier
import com.example.formcoach.core.trends.VbtPlainLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Squats filmed through a rack (owner feedback 2026-11-16): the tracker loses the lifter or puts the
 * skeleton somewhere else for a frame or two at the bottom of a rep. That must not split a rep, end
 * it part-way up, call it failed, end the set, or relabel the bar (POSE-13, SEG-2, SEG-4, SEG-7).
 */
class SquatTrackingRobustnessTest {

    private val spec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 5, concentricSec = 1.8, interRepPauseSec = 2.0)
    private val clean: List<PoseFrame> = SyntheticLiftGenerator.generateRawFrames(spec)
    private val hipY: List<Double> = clean.map { it.imageLandmark(LandmarkIndex.LEFT_HIP).y }
    private val standingY = hipY.min()
    private val bottomY = hipY.max()

    /** Frame index, in each rep, where the hips have risen [fraction] of the way out of the bottom. */
    private fun ascentIndices(fraction: Double): List<Int> {
        val level = bottomY - fraction * (bottomY - standingY)
        return (1 until clean.size).filter { hipY[it - 1] > level && hipY[it] <= level }
    }

    private fun PoseFrame.lost(): PoseFrame = copy(
        numPosesDetected = 0,
        imageLandmarks = imageLandmarks.map { it.copy(visibility = 0.0) },
        worldLandmarks = worldLandmarks.map { it.copy(visibility = 0.0) }
    )

    /** The tracker puts the whole skeleton higher up for this frame (as if the lifter were already standing). */
    private fun PoseFrame.misplacedUp(): PoseFrame =
        copy(imageLandmarks = imageLandmarks.map { it.copy(y = it.y - 0.70 * (bottomY - standingY)) })

    private val lost: (PoseFrame) -> PoseFrame = { it.lost() }
    private val misplaced: (PoseFrame) -> PoseFrame = { it.misplacedUp() }

    private fun withTrackingTrouble(at: List<Int>, pattern: List<(PoseFrame) -> PoseFrame>): List<PoseFrame> {
        val out = clean.toMutableList()
        for (start in at) pattern.forEachIndexed { k, change -> out[start + k] = change(clean[start + k]) }
        return out
    }

    private fun segment(frames: List<PoseFrame>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS) =
        SetLocalizer.localizeAndSegment(frames, LiftType.BACK_SQUAT, spec.anthropometry.heightCm, thresholds = thresholds)
            .stateMachineSnapshot

    private val cleanReps = segment(clean).completedReps

    @Test
    fun `glitch filter drops only frames where the skeleton was briefly somewhere else`() {
        // Clean lifts of every kind: nothing is dropped.
        for (lift in LiftType.entries) {
            val frames = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = lift, repCount = 2))
            assertTrue("$lift", PoseGlitchFilter.glitchFrameIndices(frames).isEmpty())
            assertTrue(PoseGlitchFilter.dropGlitchFrames(frames) === frames)
        }

        // One misplaced frame per rep, and two in a row: exactly those frames are dropped.
        val single = ascentIndices(0.25)
        assertEquals(5, single.size)
        val oneFrame = withTrackingTrouble(single, listOf(misplaced))
        assertEquals(single.toSet(), PoseGlitchFilter.glitchFrameIndices(oneFrame))
        val twoFrames = withTrackingTrouble(single, listOf(misplaced, misplaced))
        assertEquals(single.flatMap { listOf(it, it + 1) }.toSet(), PoseGlitchFilter.glitchFrameIndices(twoFrames))

        val cleaned = PoseGlitchFilter.dropGlitchFrames(oneFrame)
        assertEquals(oneFrame.size, cleaned.size)
        cleaned.forEachIndexed { i, f ->
            assertEquals(oneFrame[i].timestampMs, f.timestampMs)
            if (i in single) {
                assertEquals(0, f.numPosesDetected)
                assertTrue(f.imageLandmarks.all { it.visibility == 0.0 })
            } else {
                assertTrue(f === oneFrame[i])
            }
        }

        // A position the lifter moves to and stays at is real movement, however sudden: kept.
        val stepAt = single.first()
        val movedAndStayed = clean.mapIndexed { i, f -> if (i >= stepAt) f.misplacedUp() else f }
        assertTrue(PoseGlitchFilter.glitchFrameIndices(movedAndStayed).isEmpty())
        // With no tracked frames on one side there is nothing to compare against: kept.
        val isolated = withTrackingTrouble(listOf(stepAt - 3), listOf(lost, lost, lost, misplaced))
            .take(stepAt + 1)
        assertFalse(stepAt in PoseGlitchFilter.glitchFrameIndices(isolated))
        // The limit is a named, tunable threshold.
        assertTrue(PoseGlitchFilter.glitchFrameIndices(oneFrame, ThresholdConfig.DEFAULTS.withOverride("segGlitchMaxDeviationToTorso", 50.0)).isEmpty())
    }

    @Test
    fun `misplaced or missing frames part-way up a squat do not split the rep or end it early`() {
        val partWayUp = ascentIndices(0.25)
        val scenarios: Map<String, List<(PoseFrame) -> PoseFrame>> = mapOf(
            "one misplaced frame" to listOf(misplaced),
            "lost, misplaced, lost" to listOf(lost, misplaced, lost),
            "lost, two misplaced, lost" to listOf(lost, misplaced, misplaced, lost, lost),
            "lost for three frames" to listOf(lost, lost, lost)
        )
        for ((name, pattern) in scenarios) {
            val snap = segment(withTrackingTrouble(partWayUp, pattern))
            assertEquals(name, 5, snap.repCount)
            assertEquals("$name: no extra or failed segments", 5, snap.completedReps.size)
            snap.completedReps.zip(cleanReps).forEach { (rep, cleanRep) ->
                // Same lockout moment and speed as the undisturbed set
                assertEquals(name, cleanRep.phaseTimestamps.lockoutMs, rep.phaseTimestamps.lockoutMs)
                assertEquals(name, cleanRep.concentricDurationSec, rep.concentricDurationSec, 0.05)
                assertEquals(name, cleanRep.meanConcentricVelocityMpS, rep.meanConcentricVelocityMpS, 0.03)
            }
        }

        // Without the protections the same recording is cut short part-way up (this is the bug being guarded).
        val unprotected = ThresholdConfig.DEFAULTS
            .withOverride("segGlitchMaxDeviationToTorso", 50.0)
            .withOverride("segSpeedSettleAfterLossSec", 0.0)
            .withOverride("segTopReversalMinTopFrames", 1.0)
            .withOverride("segTopReversalMinTopSec", 0.0)
        val broken = segment(withTrackingTrouble(partWayUp, scenarios.getValue("lost, misplaced, lost")), unprotected)
        assertTrue(broken.completedReps.first().concentricDurationSec < cleanReps.first().concentricDurationSec - 0.3)
    }

    @Test
    fun `small dip at the sticking point is not a failed rep but dropping back down is`() {
        // Hips sag 6 cm for a few frames half-way up, then the lifter finishes the rep.
        val halfWay = ascentIndices(0.45)
        val sagPx = 6.0 * spec.scalePxPerCm / spec.frameHeightPx
        val sag: (PoseFrame) -> PoseFrame = { f -> f.copy(imageLandmarks = f.imageLandmarks.map { it.copy(y = it.y + sagPx) }) }
        val dipped = segment(withTrackingTrouble(halfWay, List(4) { sag }))
        assertEquals(5, dipped.repCount)
        assertEquals(0, dipped.failedRepCount)

        // A rep that goes back down instead of finishing is still a failed rep (SEG-7).
        val failed = segment(SyntheticLiftGenerator.generateRawFrames(spec.copy(failedRepNumbers = setOf(3))))
        assertEquals(1, failed.failedRepCount)
        assertEquals(4, failed.repCount)
    }

    @Test
    fun `losing sight of the lifter during a rep does not end the set while they keep lifting`() {
        // Long rests: the third rep is in progress more than autoEndIdleSec after the second one ended.
        val slowSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, eccentricSec = 1.5, concentricSec = 3.0, interRepPauseSec = 5.5)
        val frames = SyntheticLiftGenerator.generateRawFrames(slowSpec)
        val ys = frames.map { it.imageLandmark(LandmarkIndex.LEFT_HIP).y }
        val lowest = ys.max()
        val bottoms = (1 until frames.size - 1).filter { ys[it] >= lowest - 1e-6 && ys[it - 1] < lowest - 1e-6 }
        assertEquals(3, bottoms.size)
        val thirdBottom = bottoms[2]

        // Lost for 2.5 s on the way up (well under the idle limit on its own), then seen again near the top.
        val lostBriefly = frames.mapIndexed { i, f -> if (i in (thirdBottom + 15) until (thirdBottom + 90)) f.lost() else f }
        val kept = SetLocalizer.localizeAndSegment(lostBriefly, LiftType.BACK_SQUAT, slowSpec.anthropometry.heightCm)
        // All three reps are found and the set runs to the last one. (Because the lifter was unseen for 2.5 s of a
        // rep, the set is reported as count-only rather than measured: see the poorly-tracked-set test.)
        assertEquals(3, kept.countOnlyReps?.repCount)
        assertTrue("the set runs to the last rep", kept.setEndRawMs >= frames[thirdBottom + 90].timestampMs)
        // With the count-only rule out of the picture the same three reps are measured, so the set itself continued.
        val measured = SetLocalizer.localizeAndSegment(
            lostBriefly, LiftType.BACK_SQUAT, slowSpec.anthropometry.heightCm,
            thresholds = ThresholdConfig.DEFAULTS.withOverride("segPoorTrackingMaxGapSec", 10.0).withOverride("segPoorTrackingLostFraction", 1.0)
        )
        assertEquals(3, measured.stateMachineSnapshot.repCount)

        // Lost for longer than the idle limit: the set does end.
        val gone = frames.take(thirdBottom + 15) + List(300) { k ->
            frames[thirdBottom + 15].lost().copy(frameIndex = thirdBottom + 15 + k, timestampMs = frames[thirdBottom + 15].timestampMs + k * 33L)
        }
        val ended = SetLocalizer.localizeAndSegment(gone, LiftType.BACK_SQUAT, slowSpec.anthropometry.heightCm)
        assertEquals(SetState.SET_END, ended.stateMachineSnapshot.state)
        assertEquals(2, ended.stateMachineSnapshot.repCount)
    }

    @Test
    fun `safety bar is only read from a side view, and an unpicked guess is dropped before re-checking`() {
        // From an angled camera the sideways width of the grip (about 27 cm either way on a straight bar) lands
        // in the same measurement as "hands in front of the shoulders".
        val obliqueSpec = SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 3, cameraViewAngle = CameraViewAngle.FRONT_REAR)
        val wideGrip = 27.0 * obliqueSpec.scalePxPerCm / obliqueSpec.frameWidthPx
        fun obliqueFrames(gripSign: Double) = SyntheticLiftGenerator.generateRawFrames(obliqueSpec).map { f ->
            val midShoulderX = (f.imageLandmark(LandmarkIndex.LEFT_SHOULDER).x + f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER).x) / 2.0
            f.copy(imageLandmarks = f.imageLandmarks.mapIndexed { i, lm ->
                when (i) {
                    LandmarkIndex.LEFT_WRIST.index, LandmarkIndex.RIGHT_WRIST.index -> lm.copy(x = midShoulderX + gripSign * wideGrip, visibility = 0.95)
                    // Perspective foot stagger of a 45-degree view
                    LandmarkIndex.RIGHT_ANKLE.index -> lm.copy(y = (lm.y + 0.06).coerceAtMost(0.95))
                    else -> lm
                }
            })
        }
        fun classifyOblique(gripSign: Double, fallback: LiftVariant): com.example.formcoach.core.state.SquatClassificationResult {
            val loc = SetLocalizer.localizeAndSegment(obliqueFrames(gripSign), LiftType.BACK_SQUAT, overrideScalePxPerCm = obliqueSpec.scalePxPerCm)
            return SquatVariantClassifier.classify(
                frames = loc.smoothedFrames,
                completedReps = loc.stateMachineSnapshot.completedReps,
                nearSide = loc.nearSide,
                scalePxPerCm = loc.scalePxPerCm,
                fallbackVariant = fallback
            )
        }
        for (gripSign in listOf(1.0, -1.0)) {
            val result = classifyOblique(gripSign, LiftVariant.HIGH_BAR)
            assertEquals(CameraViewAngle.OBLIQUE, result.cameraViewAngle)
            assertEquals("no hand measurement is taken from this angle", null, result.medianForwardHandOffsetCm)
            assertFalse(result.isSsbDetected)
            assertEquals(LiftVariant.HIGH_BAR, result.detectedVariant)
        }
        val guessed = classifyOblique(1.0, LiftVariant.HIGH_BAR)
        // The lifter's own pick (passed in as the fallback) is kept from any angle.
        assertEquals(LiftVariant.SSB, classifyOblique(1.0, LiftVariant.SSB).detectedVariant)

        // A side view still reads the safety bar from the hands when the opt-in phone classifier switch is on.
        val sideSsb = SyntheticLiftGenerator.generateRawFrames(SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, variant = LiftVariant.SSB, repCount = 3))
        val sideLoc = SetLocalizer.localizeAndSegment(sideSsb, LiftType.BACK_SQUAT)
        val sideResult = SquatVariantClassifier.classify(
            sideLoc.smoothedFrames,
            sideLoc.stateMachineSnapshot.completedReps,
            sideLoc.nearSide,
            sideLoc.scalePxPerCm,
            thresholds = PHONE_SQUAT_VARIANT_AUTO_ON
        )
        assertEquals(CameraViewAngle.SIDE, sideResult.cameraViewAngle)
        assertTrue(sideResult.isSsbDetected)

        // Re-checking a saved set: an unpicked safety-bar or Low Bar label is only an earlier guess.
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.fallbackForRecheck(LiftVariant.SSB, userSelected = false, aiSawBox = false))
        // SQV-2: a box is kept only when the AI review saw one (see SquatBoxLabelTest).
        assertEquals(LiftVariant.BOX_BARBELL, SquatVariantClassifier.fallbackForRecheck(LiftVariant.BOX_SSB, userSelected = false, aiSawBox = true))
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.fallbackForRecheck(LiftVariant.LOW_BAR, userSelected = false, aiSawBox = false))
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.fallbackForRecheck(LiftVariant.HIGH_BAR, userSelected = false, aiSawBox = false))
        assertEquals(LiftVariant.SSB, SquatVariantClassifier.fallbackForRecheck(LiftVariant.SSB, userSelected = true, aiSawBox = false))
        assertEquals(LiftVariant.LOW_BAR, SquatVariantClassifier.fallbackForRecheck(LiftVariant.LOW_BAR, userSelected = true, aiSawBox = false))
        // The AI review seeing a safety bar still makes it one; seeing a straight bar does not.
        assertEquals(LiftVariant.BOX_SSB, SquatVariantClassifier.reconcileWithModelVariant(guessed, "BOX_SSB"))
        assertEquals(LiftVariant.HIGH_BAR, SquatVariantClassifier.reconcileWithModelVariant(guessed, "LOW_BAR"))
    }

    @Test
    fun `hip-shift drawing points the way the hips went and the rep table explains its columns`() {
        val frontSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 1,
            cameraViewAngle = CameraViewAngle.FRONT_REAR,
            injectedFaults = listOf(com.example.formcoach.core.dev.FaultInjection("SQ-11", 6.0))
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(frontSpec)
        val bottomFrame = frames.maxBy { it.imageLandmark(LandmarkIndex.LEFT_HIP).y }
        val drawing = FaultEvidenceCalculator.compute(
            faultId = "SQ-11",
            currentFrame = bottomFrame,
            nearSide = frontSpec.nearSide,
            scalePxPerCm = frontSpec.scalePxPerCm,
            cameraViewAngle = CameraViewAngle.FRONT_REAR
        )
        val arrow = drawing.arrows.single()
        val pelvisX = (bottomFrame.imageLandmark(LandmarkIndex.LEFT_HIP).x + bottomFrame.imageLandmark(LandmarkIndex.RIGHT_HIP).x) / 2.0
        val stanceX = (bottomFrame.imageLandmark(LandmarkIndex.LEFT_ANKLE).x + bottomFrame.imageLandmark(LandmarkIndex.RIGHT_ANKLE).x) / 2.0
        assertTrue("the synthetic hips are off-centre", abs(pelvisX - stanceX) > 0.005)
        // Red = what you did: from the stance centre line to the pelvis, i.e. in the direction of the shift.
        assertEquals(EvidenceRole.MEASURED_RED, arrow.role)
        assertEquals(stanceX, arrow.start.x, 1e-6)
        assertEquals(pelvisX, arrow.end.x, 1e-6)

        assertTrue(VbtPlainLanguage.REP_TABLE_EXPLAINER.contains("Each row is one rep"))
        assertTrue(VbtPlainLanguage.REP_TABLE_EXPLAINER.contains("in that rep"))
        // Owner decision 2026-11-16: the fastest moment inside one rep is not shown (no coaching use, least reliable number)
        assertTrue(!VbtPlainLanguage.REP_TABLE_EXPLAINER.contains("Fastest ="))
        assertTrue(!VbtPlainLanguage.REP_TABLE_EXPLAINER.contains("quickest moment"))
    }

    @Test
    fun `squat set in which the camera kept losing the lifter is count-only, a well tracked one is measured`() {
        // Lost for 1.2 s on the way up in every rep: nothing measured across that gap can be trusted.
        val lostEachRep = withTrackingTrouble(ascentIndices(0.15), List(36) { lost })
        val poor = SetLocalizer.localizeAndSegment(lostEachRep, LiftType.BACK_SQUAT, spec.anthropometry.heightCm)
        val countOnly = poor.countOnlyReps
        assertTrue(countOnly != null)
        assertEquals(5, countOnly!!.repCount)
        assertEquals(5, countOnly.reps.size)
        assertTrue("says how much of the set was not tracked", countOnly.lostTrackingFraction!! in 0.10..0.40)
        // No measured reps are passed on: no speeds, no form rules, no trends.
        assertEquals(0, poor.stateMachineSnapshot.repCount)
        assertTrue(poor.stateMachineSnapshot.completedReps.isEmpty())
        // The set is still located in the recording (the saved clip is not cut short).
        assertTrue(poor.setEndRawMs >= countOnly.reps.last().endMs)

        // A few lost or misplaced frames per rep is normal: the set stays measured.
        val fine = SetLocalizer.localizeAndSegment(
            withTrackingTrouble(ascentIndices(0.25), listOf(lost, misplaced, lost)), LiftType.BACK_SQUAT, spec.anthropometry.heightCm
        )
        assertEquals(null, fine.countOnlyReps)
        assertEquals(5, fine.stateMachineSnapshot.repCount)
        assertEquals(null, SetLocalizer.localizeAndSegment(clean, LiftType.BACK_SQUAT, spec.anthropometry.heightCm).countOnlyReps)

        // Tunable: with the limits raised the same set is measured again.
        val lenient = ThresholdConfig.DEFAULTS.withOverride("segPoorTrackingLostFraction", 0.9).withOverride("segPoorTrackingMaxGapSec", 5.0)
        assertEquals(null, SetLocalizer.localizeAndSegment(lostEachRep, LiftType.BACK_SQUAT, spec.anthropometry.heightCm, thresholds = lenient).countOnlyReps)

        // Only squats were approved for this: a deadlift with the same kind of gap is left as it was.
        val dlSpec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, concentricSec = 2.4)
        val dlFrames = SyntheticLiftGenerator.generateRawFrames(dlSpec)
        val dlLost = dlFrames.mapIndexed { i, f -> if (i % 150 in 60 until 96) f.lost() else f }
        assertEquals(null, SetLocalizer.localizeAndSegment(dlLost, LiftType.DEADLIFT, dlSpec.anthropometry.heightCm).countOnlyReps)
    }

    @Test
    fun `hip-shift and knee-cave pictures are only drawn from straight in front or behind`() {
        val hipShiftOn = ThresholdConfig.DEFAULTS.withOverride("sq11PhoneHipShiftEnabled", 1.0)
        for (id in listOf("SQ-11", "SQ-8", "sq-11 ")) {
            assertEquals(FaultEvidenceCalculator.FRONT_OR_BACK_ONLY_REASON, FaultEvidenceCalculator.drawingHiddenReason(id, CameraViewAngle.OBLIQUE))
            assertEquals(FaultEvidenceCalculator.FRONT_OR_BACK_ONLY_REASON, FaultEvidenceCalculator.drawingHiddenReason(id, CameraViewAngle.SIDE))
            assertEquals(null, FaultEvidenceCalculator.drawingHiddenReason(id, CameraViewAngle.FRONT_REAR, hipShiftOn))
        }
        assertEquals(
            com.example.formcoach.core.overlay.RepAnnotationBuilder.HIP_SHIFT_NOT_MEASURED_REASON,
            FaultEvidenceCalculator.drawingHiddenReason("SQ-11", CameraViewAngle.FRONT_REAR)
        )
        assertEquals(null, FaultEvidenceCalculator.drawingHiddenReason("SQ-8", CameraViewAngle.FRONT_REAR))
        // Other drawings are not affected by this rule. (The depth picture has its own, DPT-4: it is drawn only with
        // the phone's depth reading switched on, as here.)
        for (id in listOf("SQ-2", "DL-7", "SQ-1", "OP-1")) {
            assertEquals(null, FaultEvidenceCalculator.drawingHiddenReason(id, CameraViewAngle.OBLIQUE, PHONE_DEPTH_ON))
        }
        assertTrue(FaultEvidenceCalculator.FRONT_OR_BACK_ONLY_REASON.contains("The AI spotted it in the video"))
    }

    @Test
    fun `new limits are surfaced in Settings`() {
        listOf(
            "segGlitchMaxDeviationToTorso", "segGlitchNeighborFrames", "segGlitchWindowSec",
            "segMaxPoseJumpToFrameWidth", "segPoseReacquireHoldFrames", "segWalkOffIdleSec", "segWalkOffDropoutFrames",
            "segFailedRepMinDropFraction", "segTopReversalMinTopSec", "segTopReversalMinTopFrames", "segSpeedSettleAfterLossSec",
            "segPoorTrackingLostFraction", "segPoorTrackingMaxGapSec"
        ).forEach { key ->
            val descriptor = ThresholdConfig.DESCRIPTORS.firstOrNull { it.key == key }
            assertTrue("$key is surfaced in Settings", descriptor != null && descriptor.section == "Segmentation")
            assertEquals(ThresholdConfig.DEFAULTS.toMap().getValue(key) * 2.0, ThresholdConfig.DEFAULTS.withOverride(key, ThresholdConfig.DEFAULTS.toMap().getValue(key) * 2.0).toMap().getValue(key), 1e-9)
        }
        assertEquals(0.25, ThresholdConfig.DEFAULTS.segMaxPoseJumpToFrameWidth, 1e-9)
        assertEquals(6.0, ThresholdConfig.DEFAULTS.segPoseReacquireHoldFrames, 1e-9)
        assertEquals(4.5, ThresholdConfig.DEFAULTS.segWalkOffIdleSec, 1e-9)
        assertEquals(120.0, ThresholdConfig.DEFAULTS.segWalkOffDropoutFrames, 1e-9)
    }

    @Test
    fun `M_TRK2 AnchorJumpFilter drops brief far-away upright bursts, re-acquires sustained moves, and supports disable`() {
        fun shiftX(f: PoseFrame, dx: Double) = f.copy(imageLandmarks = f.imageLandmarks.map { it.copy(x = it.x + dx) })
        fun hideFarSide(f: PoseFrame) = f.copy(
            imageLandmarks = f.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.RIGHT_HIP.index || idx == LandmarkIndex.RIGHT_SHOULDER.index) {
                    lm.copy(visibility = 0.0)
                } else lm
            }
        )
        fun hideShoulders(f: PoseFrame) = f.copy(
            imageLandmarks = f.imageLandmarks.mapIndexed { idx, lm ->
                if (idx == LandmarkIndex.LEFT_SHOULDER.index || idx == LandmarkIndex.RIGHT_SHOULDER.index) {
                    lm.copy(visibility = 0.0)
                } else lm
            }
        )

        val filter = PoseGlitchFilter.AnchorJumpFilter()
        val base = clean[10]
        // Single stray frame at t=0 followed by a blank does not lock the anchor onto the background
        assertEquals(1, filter.filter(shiftX(base, -0.48)).numPosesDetected)
        assertEquals(0, filter.filter(lost(base)).numPosesDetected)
        assertEquals(1, filter.filter(shiftX(base, -0.48)).numPosesDetected)
        // Lock anchor on the real lifter (6 consecutive frames)
        repeat(6) { assertEquals(1, filter.filter(base).numPosesDetected) }

        // Isolated 1-frame and 3-frame bursts on a far-away rack upright (even side-on with hidden far hip/shoulder)
        // are suppressed as no-pose
        assertEquals(0, filter.filter(hideFarSide(shiftX(base, -0.48))).numPosesDetected)
        assertEquals(0, filter.filter(lost(base)).numPosesDetected)
        repeat(3) { assertEquals(0, filter.filter(hideShoulders(shiftX(base, -0.48))).numPosesDetected) }
        // Jumping to a different third location resets the pending run
        assertEquals(0, filter.filter(shiftX(base, +0.40)).numPosesDetected)
        // Returning to the real lifter resets pending without dropping
        assertEquals(1, filter.filter(base).numPosesDetected)

        // A sustained move (6 consecutive frames) re-acquires the anchor on the 6th frame
        repeat(5) { assertEquals(0, filter.filter(shiftX(base, -0.48)).numPosesDetected) }
        assertEquals(1, filter.filter(shiftX(base, -0.48)).numPosesDetected)
        assertEquals(1, filter.filter(shiftX(base, -0.48)).numPosesDetected)

        // Setting either threshold to 0 disables filtering
        val disabled = PoseGlitchFilter.AnchorJumpFilter(ThresholdConfig.DEFAULTS.withOverride("segMaxPoseJumpToFrameWidth", 0.0))
        repeat(8) { disabled.filter(base) }
        assertEquals(1, disabled.filter(shiftX(base, -0.48)).numPosesDetected)
        val disabledHold = PoseGlitchFilter.AnchorJumpFilter(ThresholdConfig.DEFAULTS.withOverride("segPoseReacquireHoldFrames", 0.0))
        repeat(8) { disabledHold.filter(base) }
        assertEquals(1, disabledHold.filter(shiftX(base, -0.48)).numPosesDetected)
    }

    @Test
    fun `M_TRK2 OHP walk-off obeys named 4_5s and 120-frame grace period and set-end reason is logged`() {
        val ohpSpec = SyntheticSetSpec(liftType = LiftType.OVERHEAD_PRESS, repCount = 1, leadInSec = 1.0, leadOutSec = 0.2)
        val ohpFrames = SyntheticLiftGenerator.generateRawFrames(ohpSpec)
        val last = ohpFrames.last()
        fun dropoutAfter(count: Int, stepMs: Long = 33L): List<PoseFrame> =
            (1..count).map { k ->
                lost(last).copy(frameIndex = last.frameIndex + k, timestampMs = last.timestampMs + k * stepMs)
            }

        // 2.0 s (61 frames) dropout does NOT cut off OHP under default 4.5 s / 120 frames
        val shortDrop = SetLocalizer.localizeAndSegment(
            ohpFrames + dropoutAfter(61),
            LiftType.OVERHEAD_PRESS,
            ohpSpec.anthropometry.heightCm,
            overrideScalePxPerCm = ohpSpec.scalePxPerCm
        )
        assertEquals(1, shortDrop.stateMachineSnapshot.repCount)
        assertTrue("2.0 s dropout must not end OHP set", shortDrop.stateMachineSnapshot.state != SetState.SET_END)

        // Overriding to 2.0 s / 30 frames restores the shorter stop
        val shortCfg = ThresholdConfig.DEFAULTS
            .withOverride("segWalkOffIdleSec", 2.0)
            .withOverride("segWalkOffDropoutFrames", 30.0)
        val legacyShort = SetLocalizer.localizeAndSegment(
            ohpFrames + dropoutAfter(65),
            LiftType.OVERHEAD_PRESS,
            ohpSpec.anthropometry.heightCm,
            overrideScalePxPerCm = ohpSpec.scalePxPerCm,
            thresholds = shortCfg
        )
        assertEquals(SetState.SET_END, legacyShort.stateMachineSnapshot.state)

        // 4.6 s (145 frames) dropout DOES end OHP under defaults
        val longDrop = SetLocalizer.localizeAndSegment(
            ohpFrames + dropoutAfter(145),
            LiftType.OVERHEAD_PRESS,
            ohpSpec.anthropometry.heightCm,
            overrideScalePxPerCm = ohpSpec.scalePxPerCm
        )
        assertEquals(SetState.SET_END, longDrop.stateMachineSnapshot.state)

        // Distinct auto-stop cue is pre-cached and set-end markers are labeled and logged when passed
        assertTrue(com.example.formcoach.core.cues.CueLibrary.RECORDING_AUTO_STOP_CUE in com.example.formcoach.core.cues.CueLibrary.allCacheablePhrases())
        assertEquals("Auto-stopped set", com.example.formcoach.core.rules.FaultDisplayNames.titleFor("SET_END_AUTO"))
        assertEquals("Voice command: end set", com.example.formcoach.core.rules.FaultDisplayNames.titleFor("SET_END_VOICE"))
        assertEquals("Ended set manually", com.example.formcoach.core.rules.FaultDisplayNames.titleFor("SET_END_MANUAL"))
        val session = com.example.formcoach.core.live.LiveCoachingSession(LiftType.OVERHEAD_PRESS)
        val summary = session.triggerManualEndSet(10_218L, "SET_END_AUTO", "Auto-stopped.", "idle_or_walkoff")
        val marker = summary.cueLogs.single { it.faultIdOrEvent == "SET_END_AUTO" }
        assertEquals("idle_or_walkoff", marker.triggerValues)
        assertFalse(marker.spoken)
    }
}
