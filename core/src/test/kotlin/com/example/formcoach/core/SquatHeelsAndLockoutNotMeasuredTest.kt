package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueArbiter
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.gemini.SquatDepthContext
import com.example.formcoach.core.live.FormCueGate
import com.example.formcoach.core.live.LiveCoachingSession
import com.example.formcoach.core.overlay.FaultEvidenceCalculator
import com.example.formcoach.core.overlay.FaultEvidenceOverlaySpec
import com.example.formcoach.core.overlay.RepAnnotationBuilder
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.TrendsCoachingSummaryCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_CUE2 (SQ-4, SQ-6, CUE-6, CUE-7, FRM-9, GEM-2, OVL-1, Section 0 #3):
 * 1. Squat heels (SQ-4) and top lockout (SQ-6) default to "not measured" on the phone until each reading is fixed.
 * 2. Per-rep body-visibility gate suppresses live form cues (between-rep and Mode B eccentric) when pose coverage
 *    drops below `liveCueMinRepPoseSeenFraction` (default 0.80), while keeping rep counting intact.
 */
class SquatHeelsAndLockoutNotMeasuredTest {

    private val defaults = ThresholdConfig.DEFAULTS
    private val heelsOn = defaults.withOverride("sq4PhoneHeelsEnabled", 1.0)
    private val lockoutOn = defaults.withOverride("sq6PhoneLockoutEnabled", 1.0)
    private val allOn = PHONE_ALL_SQUAT_CHECKS_ON

    private fun evaluateSquat(
        spec: SyntheticSetSpec,
        thresholds: ThresholdConfig = defaults
    ) = SetLocalizer.localizeAndSegment(
        rawFrames = SyntheticLiftGenerator.generateRawFrames(spec),
        liftType = LiftType.BACK_SQUAT,
        profileHeightCm = spec.anthropometry.heightCm,
        overrideScalePxPerCm = spec.scalePxPerCm,
        thresholds = thresholds
    ).let { loc ->
        val eval = RulesEngine.evaluateSet(
            reps = loc.stateMachineSnapshot.completedReps,
            liftType = LiftType.BACK_SQUAT,
            nearSide = loc.nearSide,
            scalePxPerCm = loc.scalePxPerCm,
            profileHeightCm = spec.anthropometry.heightCm,
            thresholds = thresholds,
            variant = spec.variant,
            cameraViewAngle = spec.cameraViewAngle
        )
        loc to eval
    }

    @Test
    fun `Section 0 #3 M_CUE2 named Settings switches and visibility gate threshold`() {
        assertEquals(0.0, defaults.sq4PhoneHeelsEnabled, 1e-9)
        assertEquals(0.0, defaults.sq6PhoneLockoutEnabled, 1e-9)
        assertEquals(0.80, defaults.liveCueMinRepPoseSeenFraction, 1e-9)
        assertFalse(defaults.phoneMeasuresSquatHeels)
        assertFalse(defaults.phoneMeasuresSquatLockout)

        val d4 = ThresholdConfig.DESCRIPTORS.single { it.key == "sq4PhoneHeelsEnabled" }
        val d6 = ThresholdConfig.DESCRIPTORS.single { it.key == "sq6PhoneLockoutEnabled" }
        val dVis = ThresholdConfig.DESCRIPTORS.single { it.key == "liveCueMinRepPoseSeenFraction" }
        assertEquals("Back Squat", d4.section)
        assertEquals("Back Squat", d6.section)
        assertEquals("Cue Engine", dVis.section)

        assertTrue(defaults.withOverride("sq4PhoneHeelsEnabled", 0.5).phoneMeasuresSquatHeels)
        assertFalse(defaults.withOverride("sq4PhoneHeelsEnabled", 0.49).phoneMeasuresSquatHeels)
        assertTrue(defaults.withOverride("sq6PhoneLockoutEnabled", 0.5).phoneMeasuresSquatLockout)
        assertFalse(defaults.withOverride("sq6PhoneLockoutEnabled", 0.49).phoneMeasuresSquatLockout)

        val roundTripped = ThresholdConfig.fromMap(
            defaults.toMap() + mapOf(
                "sq4PhoneHeelsEnabled" to 1.0,
                "sq6PhoneLockoutEnabled" to 1.0,
                "liveCueMinRepPoseSeenFraction" to 0.75
            )
        )
        assertTrue(roundTripped.phoneMeasuresSquatHeels)
        assertTrue(roundTripped.phoneMeasuresSquatLockout)
        assertEquals(0.75, roundTripped.liveCueMinRepPoseSeenFraction, 1e-9)
    }

    @Test
    fun `SQ-4 SQ-6 CUE-7 rules default to not measured across every view and variation, while preserving occlusion`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 2,
            injectedFaults = listOf(FaultInjection("SQ-4", 3.5), FaultInjection("SQ-6", 150.0))
        )
        // By default, neither SQ-4 nor SQ-6 is ever flagged; both record not_measured entries.
        for (view in listOf(CameraViewAngle.SIDE, CameraViewAngle.FRONT_REAR, CameraViewAngle.OBLIQUE)) {
            val (_, eval) = evaluateSquat(spec.copy(cameraViewAngle = view), defaults)
            assertTrue("$view has reps", eval.repEvaluations.isNotEmpty())
            for (rep in eval.repEvaluations) {
                assertTrue("$view: no SQ-4 flag", rep.faults.none { it.faultId == "SQ-4" })
                assertTrue("$view: no SQ-6 flag", rep.faults.none { it.faultId == "SQ-6" })
                assertTrue("$view: SQ-4 not measured", SquatHeelsNotMeasured.appliesTo(rep.notEvaluated))
                assertTrue("$view: SQ-6 not measured", SquatLockoutNotMeasured.appliesTo(rep.notEvaluated))
                assertTrue(
                    "$view: no duplicate SQ-4 view reason",
                    rep.notEvaluated.none { it.faultId == "SQ-4" && it.reason.endsWith("_view") }
                )
            }
        }
        // With switches on, both SQ-4 and SQ-6 fire cleanly as before.
        val (_, evalOn) = evaluateSquat(spec, allOn)
        assertTrue("SQ-4 fires when switch on", evalOn.repEvaluations.any { r -> r.faults.any { it.faultId == "SQ-4" } })
        assertTrue("SQ-6 fires when switch on", evalOn.repEvaluations.any { r -> r.faults.any { it.faultId == "SQ-6" } })
        assertTrue("no heels_not_measured when on", evalOn.repEvaluations.none { SquatHeelsNotMeasured.appliesTo(it.notEvaluated) })
        assertTrue("no lockout_not_measured when on", evalOn.repEvaluations.none { SquatLockoutNotMeasured.appliesTo(it.notEvaluated) })

        // Occlusion signal is still preserved for CUE-7 when feet/hips are hidden even with switches off.
        val rawFrames = SyntheticLiftGenerator.generateRawFrames(spec)
        val loc = SetLocalizer.localizeAndSegment(
            rawFrames = rawFrames,
            liftType = LiftType.BACK_SQUAT,
            profileHeightCm = spec.anthropometry.heightCm,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val occludedReps = loc.stateMachineSnapshot.completedReps.map { rep ->
            rep.copy(frames = rep.frames.map { f ->
                val hide = setOf(
                    SideLandmarkIndices.heel(loc.nearSide).index,
                    SideLandmarkIndices.footIndex(loc.nearSide).index,
                    SideLandmarkIndices.hip(loc.nearSide).index,
                    SideLandmarkIndices.hip(loc.nearSide.opposite()).index
                )
                f.copy(
                    imageLandmarks = f.imageLandmarks.mapIndexed { i, lm -> if (i in hide) lm.copy(visibility = 0.05) else lm },
                    worldLandmarks = f.worldLandmarks.mapIndexed { i, lm -> if (i in hide) lm.copy(visibility = 0.05) else lm }
                )
            })
        }
        val occEval = RulesEngine.evaluateSet(occludedReps, LiftType.BACK_SQUAT, loc.nearSide, loc.scalePxPerCm, thresholds = defaults)
        val firstNotEval = occEval.repEvaluations.first().notEvaluated
        assertTrue(SquatHeelsNotMeasured.appliesTo(firstNotEval))
        assertTrue(SquatLockoutNotMeasured.appliesTo(firstNotEval))
        assertTrue(firstNotEval.any { it.faultId == "SQ-4" && it.reason == "occlusion" })
        assertTrue(firstNotEval.any { it.faultId == "SQ-6" && it.reason == "occlusion" })
    }

    @Test
    fun `CUE-6 CueArbiter suppresses Good when heels or lockout is not measured, while keeping Better`() {
        val arbiter = CueArbiter(cueTimingMode = CueTimingMode.MODE_A, positiveReinforcementEnabled = true)
        val heelsOnly = arbiter.onRepCompleted(
            timestampMs = 3_000L,
            repEval = RepRuleEvaluation(1, true, false, emptyList(), listOf(SquatHeelsNotMeasured.ENTRY)),
            inDetectedPause = true, framingGreen = true, poseFps = 30.0, landmarksValid = true
        )
        assertFalse(heelsOnly.shouldSpeak)
        assertEquals(SquatHeelsNotMeasured.REASON, heelsOnly.logEntry?.suppressedReason)

        val lockoutOnly = arbiter.onRepCompleted(
            timestampMs = 6_000L,
            repEval = RepRuleEvaluation(2, true, false, emptyList(), listOf(SquatLockoutNotMeasured.ENTRY)),
            inDetectedPause = true, framingGreen = true, poseFps = 30.0, landmarksValid = true
        )
        assertFalse(lockoutOnly.shouldSpeak)
        assertEquals(SquatLockoutNotMeasured.REASON, lockoutOnly.logEntry?.suppressedReason)

        assertTrue(SquatHeelsNotMeasured.appliesToStored(listOf(SquatHeelsNotMeasured.STORED_ENTRY)))
        assertTrue(SquatLockoutNotMeasured.appliesToStored(listOf(SquatLockoutNotMeasured.STORED_ENTRY)))
    }

    @Test
    fun `SQ-4 SQ-6 live coach never speaks heels or stand-tall cues by default in Mode A or Mode B`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 2,
            setupHoldSec = 1.2,
            interRepPauseSec = 1.2,
            eccentricSec = 1.2,
            injectedFaults = listOf(FaultInjection("SQ-4", 3.5), FaultInjection("SQ-6", 150.0))
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        for (mode in listOf(CueTimingMode.MODE_A, CueTimingMode.MODE_B)) {
            val session = LiveCoachingSession(
                liftType = LiftType.BACK_SQUAT,
                cueTimingMode = mode,
                initialScalePxPerCm = spec.scalePxPerCm,
                thresholds = defaults,
                requireGreenFramingForAutoArm = false
            )
            val spoken = frames.flatMap { session.processFrame(it, 30.0).utterancesToSpeak }
            assertTrue("$mode: never speaks SQ-4: $spoken", spoken.none { it.eventOrFaultId == "SQ-4" })
            assertTrue("$mode: never speaks SQ-6: $spoken", spoken.none { it.eventOrFaultId == "SQ-6" })
            assertEquals("$mode: still counts both reps", 2, session.triggerManualEndSet(frames.last().timestampMs).stateSnapshot.repCount)
        }
    }

    @Test
    fun `CUE-7 FRM-9 per-rep body-visibility gate suppresses between-rep and eccentric cues on occluded reps while keeping rep counts`() {
        // 1. Direct unit checks on FormCueGate.poseSeenFractionInWindow.
        val sample = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1)
        ).take(10).mapIndexed { i, f -> f.copy(timestampMs = i * 100L, numPosesDetected = if (i < 6) 1 else 0) }
        assertEquals(1.0, FormCueGate.poseSeenFractionInWindow(sample, 5_000L, 6_000L), 1e-9)
        assertEquals(0.60, FormCueGate.poseSeenFractionInWindow(sample, 0L, 900L), 1e-9)

        // 2. Between-rep cue (SQ-2 hips rise early): speaks at 100% pose coverage; suppressed at ~60% (Dec 17 side squat).
        val sq2Spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 2,
            setupHoldSec = 1.4,
            interRepPauseSec = 1.4,
            injectedFaults = listOf(FaultInjection("SQ-2", 1.75, setOf(1)))
        )
        val cleanFrames = SyntheticLiftGenerator.generateRawFrames(sq2Spec)
        val loc = SetLocalizer.localizeAndSegment(
            rawFrames = cleanFrames,
            liftType = LiftType.BACK_SQUAT,
            profileHeightCm = sq2Spec.anthropometry.heightCm,
            overrideScalePxPerCm = sq2Spec.scalePxPerCm
        )
        val rep1 = loc.stateMachineSnapshot.completedReps.first()
        val rep1SpanStart = rep1.phaseTimestamps.repStartMs
        val rep1SpanEnd = rep1.phaseTimestamps.repEndMs
        // Drop pose detection during rep 1's eccentric/bottom (after setup so the pre-rep FormCueGate stays open,
        // mirroring Dec 17 side squats where plates hid the lifter mid-rep), leaving ~68% pose seen across rep 1.
        val rep1DropStart = rep1.phaseTimestamps.eccentricStartMs + 50L
        val rep1Bottom = rep1.phaseTimestamps.bottomMs ?: rep1.phaseTimestamps.midPointMs
        val lateConcentricStart = rep1.phaseTimestamps.concentricStartMs + ((rep1SpanEnd - rep1.phaseTimestamps.concentricStartMs) * 0.55).toLong()
        val dropTsSet = cleanFrames
            .filter {
                it.timestampMs in rep1DropStart..(rep1Bottom - 60L) ||
                    it.timestampMs in lateConcentricStart..(rep1SpanEnd - 120L)
            }
            .filterIndexed { i, _ -> i % 4 != 0 } // drops eccentric + late concentric, leaving setup & early concentric (SQ-2) intact
            .map { it.timestampMs }
            .toSet()
        val occludedFrames = cleanFrames.map { f ->
            if (f.timestampMs in dropTsSet) f.copy(numPosesDetected = 0) else f
        }
        val seenShare = FormCueGate.poseSeenFractionInWindow(occludedFrames, rep1SpanStart, rep1SpanEnd)
        assertTrue("expected occluded rep1 share in 0.50..0.79, got $seenShare", seenShare in 0.50..0.79)
        fun runLive(frames: List<PoseFrame>, t: ThresholdConfig) =
            LiveCoachingSession(
                liftType = LiftType.BACK_SQUAT,
                cueTimingMode = CueTimingMode.MODE_A,
                countRepsAloud = true,
                initialScalePxPerCm = sq2Spec.scalePxPerCm,
                thresholds = t,
                requireGreenFramingForAutoArm = false
            ).let { s ->
                val utts = frames.flatMap { s.processFrame(it, 30.0).utterancesToSpeak }
                utts to s.triggerManualEndSet(frames.last().timestampMs)
            }

        val (cleanUtts, _) = runLive(cleanFrames, defaults)
        assertTrue("clean rep speaks SQ-2", cleanUtts.any { it.eventOrFaultId == "SQ-2" })

        val (occludedUtts, occludedSummary) = runLive(occludedFrames, defaults)
        assertTrue("occluded rep suppresses SQ-2 speech: $occludedUtts", occludedUtts.none { it.eventOrFaultId == "SQ-2" })
        assertTrue(
            "occluded rep still counts aloud",
            occludedUtts.any { it.eventOrFaultId == "REP_COUNT" && it.text == "1" }
        )
        assertTrue(
            "cue log records low_rep_pose_visibility",
            occludedSummary.cueLogs.any { it.suppressedReason == FormCueGate.LOW_REP_POSE_VISIBILITY_REASON && !it.delivered }
        )

        // Setting liveCueMinRepPoseSeenFraction = 0.0 disables the per-rep visibility gate.
        val (gateOffUtts, gateOffSummary) = runLive(occludedFrames, defaults.withOverride("liveCueMinRepPoseSeenFraction", 0.0))
        assertTrue(
            "gate off speaks SQ-2 again (utts=$gateOffUtts, cues=${gateOffSummary.cueLogs}, faults=${gateOffSummary.ruleEvaluation.repEvaluations.map { it.faults.map { f -> f.faultId } }})",
            gateOffUtts.any { it.eventOrFaultId == "SQ-2" }
        )

        // 3. Mode B eccentric cue (tested with heelsOn on a 1.2 s eccentric) is suppressed when eccentric pose
        //    coverage drops below 80%, and speaks again when the visibility gate is turned off.
        val eccSpec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 1,
            setupHoldSec = 1.2,
            eccentricSec = 1.8,
            injectedFaults = listOf(FaultInjection("SQ-4", 5.5, setOf(1)))
        )
        val eccClean = SyntheticLiftGenerator.generateRawFrames(eccSpec)
        fun runModeB(frames: List<PoseFrame>, t: ThresholdConfig) =
            LiveCoachingSession(
                liftType = LiftType.BACK_SQUAT,
                cueTimingMode = CueTimingMode.MODE_B,
                initialScalePxPerCm = eccSpec.scalePxPerCm,
                thresholds = t,
                requireGreenFramingForAutoArm = false
            ).let { s ->
                val utts = frames.flatMap { s.processFrame(it, 30.0).utterancesToSpeak }
                utts to s.triggerManualEndSet(frames.last().timestampMs)
            }

        val (cleanEccUtts, cleanEccSummary) = runModeB(eccClean, heelsOn)
        val cleanSq4Ts = cleanEccUtts.firstOrNull { it.eventOrFaultId == "SQ-4" }?.frameTimestampMs
        assertTrue("clean Mode B speaks SQ-4 when heels switch on: $cleanEccUtts", cleanSq4Ts != null)

        // Contiguous 250 ms plate-occlusion blackout right after ECCENTRIC begins (within minPhaseMs / shallow
        // descent so ECCENTRIC continues cleanly to u>0.7 heel rise, while eccentric pose coverage drops < 80%).
        val eccOccluded = eccClean.map { f ->
            if (f.timestampMs in (cleanSq4Ts!! - 950L)..(cleanSq4Ts - 700L)) {
                f.copy(numPosesDetected = 0)
            } else {
                f
            }
        }

        val (occEccUtts, occEccSummary) = runModeB(eccOccluded, heelsOn)
        val (occGateOffUtts, occGateOffSummary) = runModeB(eccOccluded, heelsOn.withOverride("liveCueMinRepPoseSeenFraction", 0.0))
        assertTrue("occluded Mode B suppresses SQ-4: $occEccUtts", occEccUtts.none { it.eventOrFaultId == "SQ-4" })
        assertTrue(
            "occluded Mode B logs low_rep_pose_visibility (cleanSq4Ts=$cleanSq4Ts, cleanLogs=${cleanEccSummary.cueLogs}, occLogs=${occEccSummary.cueLogs}, gateOffUtts=$occGateOffUtts, gateOffLogs=${occGateOffSummary.cueLogs})",
            occEccSummary.cueLogs.any { it.suppressedReason == FormCueGate.LOW_REP_POSE_VISIBILITY_REASON && !it.delivered }
        )

        assertTrue("occluded Mode B speaks SQ-4 when visibility gate off", occGateOffUtts.any { it.eventOrFaultId == "SQ-4" })
    }

    @Test
    fun `OVL-1 GEM-2 drawings, praise, Trends, and AI prompt respect SQ-4 and SQ-6 switches`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            repCount = 1,
            injectedFaults = listOf(FaultInjection("SQ-4", 3.5), FaultInjection("SQ-6", 150.0))
        )
        val (loc, evalOff) = evaluateSquat(spec, defaults)
        val rep = loc.stateMachineSnapshot.completedReps.first()
        val bottom = rep.frames.minBy { kotlin.math.abs(it.timestampMs - (rep.phaseTimestamps.bottomMs ?: rep.phaseTimestamps.midPointMs)) }
        val top = rep.frames.last()

        // 1. RepAnnotationBuilder hides SQ-6 by default and draws it when on.
        val sq6Off = RepAnnotationBuilder.build(
            "SQ-6", rep.frames, rep.phaseTimestamps, top, rep.phaseTimestamps.lockoutMs, loc.nearSide, loc.scalePxPerCm, defaults
        )
        assertEquals(RepAnnotationBuilder.LOCKOUT_NOT_MEASURED_REASON, sq6Off.hiddenReason)
        assertFalse(sq6Off.hasDrawing)
        val sq6On = RepAnnotationBuilder.build(
            "SQ-6", rep.frames, rep.phaseTimestamps, top, rep.phaseTimestamps.lockoutMs, loc.nearSide, loc.scalePxPerCm, lockoutOn
        )
        assertNull(sq6On.hiddenReason)
        assertTrue(sq6On.hasDrawing)

        // 2. FaultEvidenceCalculator hides SQ-4 and SQ-6 by default (drawingHiddenReason, compute, presentable).
        assertEquals(RepAnnotationBuilder.HEELS_NOT_MEASURED_REASON, FaultEvidenceCalculator.drawingHiddenReason("SQ-4", CameraViewAngle.SIDE, defaults))
        assertNull(FaultEvidenceCalculator.drawingHiddenReason("SQ-4", CameraViewAngle.SIDE, heelsOn))
        assertEquals(RepAnnotationBuilder.LOCKOUT_NOT_MEASURED_REASON, FaultEvidenceCalculator.drawingHiddenReason("SQ-6", CameraViewAngle.SIDE, defaults))
        assertNull(FaultEvidenceCalculator.drawingHiddenReason("SQ-6", CameraViewAngle.SIDE, lockoutOn))

        val calcHeelsOff = FaultEvidenceCalculator.compute("SQ-4", bottom, loc.nearSide, loc.scalePxPerCm, thresholds = defaults, rep = rep)
        val calcHeelsOn = FaultEvidenceCalculator.compute("SQ-4", bottom, loc.nearSide, loc.scalePxPerCm, thresholds = heelsOn, rep = rep)
        assertTrue(calcHeelsOff.isVisualOnly)
        assertFalse(calcHeelsOn.isVisualOnly)
        assertEquals(
            FaultEvidenceOverlaySpec(faultId = "SQ-4", title = calcHeelsOn.title, isVisualOnly = false),
            FaultEvidenceCalculator.presentable(calcHeelsOn, defaults)
        )
        assertEquals(calcHeelsOn, FaultEvidenceCalculator.presentable(calcHeelsOn, heelsOn))

        val calcLockOff = FaultEvidenceCalculator.compute("SQ-6", top, loc.nearSide, loc.scalePxPerCm, thresholds = defaults, rep = rep)
        val calcLockOn = FaultEvidenceCalculator.compute("SQ-6", top, loc.nearSide, loc.scalePxPerCm, thresholds = lockoutOn, rep = rep)
        assertTrue(calcLockOff.isVisualOnly)
        assertFalse(calcLockOn.isVisualOnly)
        assertEquals(
            FaultEvidenceOverlaySpec(faultId = "SQ-6", title = calcLockOn.title, isVisualOnly = false),
            FaultEvidenceCalculator.presentable(calcLockOn, defaults)
        )
        assertEquals(calcLockOn, FaultEvidenceCalculator.presentable(calcLockOn, lockoutOn))

        // 3. Praise and Trends never praise heels when SQ-4 is not measured.
        val posOff = FaultDisplayNames.positiveHighlightsForSet(LiftType.BACK_SQUAT, 3, emptySet(), setOf("SQ-1", "SQ-4"))
        assertTrue(posOff.none { it.contains("heels", ignoreCase = true) })
        val posOn = FaultDisplayNames.positiveHighlightsForSet(LiftType.BACK_SQUAT, 3, emptySet(), setOf("SQ-1"))
        assertTrue(posOn.any { it.contains("heels", ignoreCase = true) })

        val now = 1_797_600_000_000L
        fun makeRep(idx: Int) = TrendRepInput(
            repIndex = idx, counted = true, meanVelocityMpS = 0.5, peakVelocityMpS = 0.8,
            romCm = 55.0, maxBarDeviationCm = 2.0, eccentricSec = 1.5, concentricSec = 0.9,
            faultIdsWithSeverities = emptyList()
        )
        val trendReport = LongitudinalTrendsCalculator.buildReport(
            sets = listOf(
                TrendSetInput(1L, 1L, now, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, reps = listOf(makeRep(1))),
                TrendSetInput(2L, 2L, now + 3_600_000L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, reps = listOf(makeRep(1)))
            ),
            nowMs = now + 7_200_000L,
            liftFilter = LiftType.BACK_SQUAT,
            variantFilter = LiftVariant.HIGH_BAR
        )
        val trendsDefault = TrendsCoachingSummaryCalculator.buildSummary(trendReport, emptyMap())
        assertTrue("default Trends does not praise heels: ${trendsDefault.whatYouDidWell}", trendsDefault.whatYouDidWell.none { it.contains("heels", ignoreCase = true) })
        val trendsHeelsOn = TrendsCoachingSummaryCalculator.buildSummary(trendReport, emptyMap(), phoneMeasuresSquatDepth = false, phoneMeasuresSquatHeels = true)
        assertTrue("Trends praises heels when switch on", trendsHeelsOn.whatYouDidWell.any { it.contains("heels", ignoreCase = true) })

        // 4. AI prompt & kinematic JSON carry SQ-4 / SQ-6 not_evaluated and tell Gemini not to infer from JSON angles.
        val kinematicJson = KinematicJsonBuilder.buildJsonString(
            KinematicJsonBuilder.buildPayload(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.HIGH_BAR,
                load = 135.0,
                units = LoadUnits.LB,
                nearSide = loc.nearSide,
                scalePxPerCm = loc.scalePxPerCm,
                poseFpsStats = PoseFpsStats(30.0, 28.0),
                segmentedReps = loc.stateMachineSnapshot.completedReps,
                ruleEvaluation = evalOff,
                timeMapping = RecordingTimeMapping(0L, 10_000L, RestCompressionTable.identity(10_000L)),
                thresholds = defaults
            )
        )
        assertTrue(kinematicJson.contains("SQ-4") && kinematicJson.contains("heels_not_measured"))
        assertTrue(kinematicJson.contains("SQ-6") && kinematicJson.contains("lockout_not_measured"))
        val promptOff = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = "Back Squat", variantDisplayName = "High Bar", loadValue = 135.0, loadUnitsSymbol = "lb",
                targetReps = 5, lifterHeightCm = 175.0, experienceLevel = "intermediate", coachNotes = "",
                sentClipDurationSec = 10.0, wasClipCappedTo90Sec = false, sampledFps = 8, kinematicJson = kinematicJson,
                squatDepth = SquatDepthContext.forSet(LiftType.BACK_SQUAT, SquatDepthMode.PARALLEL, defaults)
            )
        )
        assertTrue(promptOff.contains(GeminiDynamicPromptBuilder.SQUAT_HEELS_NOT_MEASURED_LINE))
        assertTrue(promptOff.contains(GeminiDynamicPromptBuilder.SQUAT_LOCKOUT_NOT_MEASURED_LINE))
        val promptOn = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = "Back Squat", variantDisplayName = "High Bar", loadValue = 135.0, loadUnitsSymbol = "lb",
                targetReps = 5, lifterHeightCm = 175.0, experienceLevel = "intermediate", coachNotes = "",
                sentClipDurationSec = 10.0, wasClipCappedTo90Sec = false, sampledFps = 8, kinematicJson = kinematicJson,
                squatDepth = SquatDepthContext.forSet(LiftType.BACK_SQUAT, SquatDepthMode.PARALLEL, allOn)
            )
        )
        assertFalse(promptOn.contains(GeminiDynamicPromptBuilder.SQUAT_HEELS_NOT_MEASURED_LINE))
        assertFalse(promptOn.contains(GeminiDynamicPromptBuilder.SQUAT_LOCKOUT_NOT_MEASURED_LINE))
    }
}
