package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.rules.PersonalBaseline
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD Section 15.2 Unit (JVM) layer:
 * Every fault check in Section 7: >= 1 positive and >= 1 negative case from DEV-9 synthetic streams
 * at three anthropometries (SHORT, AVERAGE, TALL), plus boundary cases at +-1 deg / +-1 cm around
 * each default threshold proving the buffer zones.
 */
class RulesEngineAndGeneratorTest {

    private fun runSetAndEvaluate(
        liftType: LiftType,
        anthropometry: Anthropometry = Anthropometry.AVERAGE,
        repCount: Int = 2,
        velocityDecayLastRep: Double = 0.0,
        faults: List<FaultInjection> = emptyList(),
        baseline: PersonalBaseline? = null,
        squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
        thresholds: com.example.formcoach.core.config.ThresholdConfig = com.example.formcoach.core.config.ThresholdConfig.DEFAULTS
    ): Set<String> {
        val spec = SyntheticSetSpec(
            liftType = liftType,
            anthropometry = anthropometry,
            repCount = repCount,
            velocityDecayLastRepFraction = velocityDecayLastRep,
            injectedFaults = faults
        )
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = SyntheticLiftGenerator.generateRawFrames(spec),
            liftType = liftType,
            profileHeightCm = anthropometry.heightCm,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val setEval = RulesEngine.evaluateSet(
            reps = localized.stateMachineSnapshot.completedReps,
            liftType = liftType,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = anthropometry.heightCm,
            baseline = baseline,
            squatDepthMode = squatDepthMode,
            thresholds = thresholds
        )
        val repFaults = setEval.repEvaluations.flatMap { it.faults }.map { it.faultId }
        val setFaults = setEval.setLevelFaults.map { it.faultId }
        return (repFaults + setFaults).toSet()
    }

    @Test
    fun `clean sets produce zero faults across all four lifts and all three anthropometries`() {
        for (anth in Anthropometry.entries) {
            for (lift in LiftType.entries) {
                val detected = runSetAndEvaluate(liftType = lift, anthropometry = anth, repCount = 2)
                assertTrue("Expected zero faults for clean $lift ($anth), but got $detected", detected.isEmpty())
            }
        }
    }

    @Test
    fun `Deadlift fault checks DL-1 through DL-11 and DL-13 across SHORT, AVERAGE, TALL and boundary cases`() {
        val cases = listOf(
            // faultId, positiveMagnitude, negativeBoundaryMagnitude, positiveBoundaryMagnitude
            Triple("DL-1", 4.0, 6.2),   // threshold 5.0 cm
            Triple("DL-2", 9.0, 11.2),  // threshold 10.0 cm
            Triple("DL-3", -1.0, -3.2), // threshold -2.0 cm
            Triple("DL-4", 16.2, 13.8), // threshold 15.0 deg
            Triple("DL-5", 48.8, 51.5), // threshold 50.0 deg
            Triple("DL-6", 166.5, 155.0), // threshold 165.0 deg
            Triple("DL-7", 1.25, 1.85), // threshold 1.5 ratio
            Triple("DL-8", 4.0, 6.2),   // threshold 5.0 cm
            Triple("DL-9", 167.0, 152.0), // threshold 165.0 deg
            Triple("DL-10", 8.5, 12.0), // threshold 10.0 deg
            Triple("DL-11", 12.0, 22.0) // threshold 15.0 deg
        )

        for (anth in Anthropometry.entries) {
            for ((faultId, negBoundary, posBoundary) in cases) {
                val negResult = runSetAndEvaluate(
                    liftType = LiftType.DEADLIFT,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, negBoundary))
                )
                assertFalse("Expected $faultId NOT to trigger at safe boundary $negBoundary ($anth), got $negResult", faultId in negResult)

                val posResult = runSetAndEvaluate(
                    liftType = LiftType.DEADLIFT,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, posBoundary))
                )
                assertTrue("Expected $faultId TO trigger at fault boundary $posBoundary ($anth), got $posResult", faultId in posResult)
            }
        }

        // DL-13 velocity loss across set (> 20%)
        val dl13Pos = runSetAndEvaluate(
            liftType = LiftType.DEADLIFT,
            repCount = 3,
            velocityDecayLastRep = 0.35
        )
        assertTrue("Expected DL-13 velocity loss to trigger, got $dl13Pos", "DL-13" in dl13Pos)
    }

    @Test
    fun `DL-13 velocity loss compares last rep against fastest rep rather than first rep`() {
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3)
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = SyntheticLiftGenerator.generateStreamFile(spec).rawFrames(),
            liftType = LiftType.DEADLIFT,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val baseReps = localized.stateMachineSnapshot.completedReps.filter { it.counted }
        assertEquals(3, baseReps.size)

        fun evalWithSpeeds(speeds: List<Double>) = RulesEngine.evaluateSet(
            reps = baseReps.zip(speeds) { rep, v -> rep.copy(meanConcentricVelocityMpS = v) },
            liftType = LiftType.DEADLIFT,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm
        ).setLevelFaults

        // Rep 2 is fastest: first-to-last is 16.4% (<= 20%), best-to-last is 25.8% (> 20%) -> triggers DL-13.
        val triggered = evalWithSpeeds(listOf(0.55, 0.62, 0.46)).firstOrNull { it.faultId == "DL-13" }
        assertNotNull("Expected DL-13 when last rep drops >20% below fastest rep 2", triggered)
        assertEquals((0.62 - 0.46) / 0.62, triggered!!.measuredValue, 1e-6)

        // 19.4% below fastest rep 2 -> does not trigger.
        assertFalse(evalWithSpeeds(listOf(0.55, 0.62, 0.50)).any { it.faultId == "DL-13" })

        // Last rep is fastest -> does not trigger.
        assertFalse(evalWithSpeeds(listOf(0.50, 0.48, 0.55)).any { it.faultId == "DL-13" })
    }

    @Test
    fun `Squat fault checks SQ-1 through SQ-7 and SQ-10 across SHORT, AVERAGE, TALL and boundary cases`() {
        val cases = listOf(
            Triple("SQ-1", 3.2, 0.8),   // threshold 2.0 cm below knee
            Triple("SQ-2", 1.15, 1.75), // threshold 1.4 ratio
            Triple("SQ-3", 4.0, 6.2),   // threshold 5.0 cm
            Triple("SQ-4", 1.0, 3.2),   // threshold 2.0 cm heel rise
            Triple("SQ-5", 0.75, 0.45), // threshold 0.6 s eccentric duration
            Triple("SQ-6", 167.0, 152.0), // threshold 165.0 deg
            Triple("SQ-7", 4.5, 7.2)    // threshold 6.0 cm bar path deviation
        )

        for (anth in Anthropometry.entries) {
            for ((faultId, negBoundary, posBoundary) in cases) {
                // DPT-1 / M_CUE2: SQ-1, SQ-4, SQ-6 rule math is checked with those phone checks switched on
                val negResult = runSetAndEvaluate(
                    liftType = LiftType.BACK_SQUAT,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, negBoundary)),
                    thresholds = PHONE_ALL_SQUAT_CHECKS_ON
                )
                assertFalse("Expected $faultId NOT to trigger at $negBoundary ($anth), got $negResult", faultId in negResult)

                val posResult = runSetAndEvaluate(
                    liftType = LiftType.BACK_SQUAT,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, posBoundary)),
                    thresholds = PHONE_ALL_SQUAT_CHECKS_ON
                )
                assertTrue("Expected $faultId TO trigger at $posBoundary ($anth), got $posResult", faultId in posResult)
            }
        }

        // Parallel depth mode test (SQ-1 threshold becomes 0.0 cm)
        val parallelPass = runSetAndEvaluate(
            liftType = LiftType.BACK_SQUAT,
            repCount = 1,
            faults = listOf(FaultInjection("SQ-1", 0.8)),
            squatDepthMode = SquatDepthMode.PARALLEL,
            thresholds = PHONE_DEPTH_ON
        )
        assertFalse("SQ-1" in parallelPass)
        val parallelFail = runSetAndEvaluate(
            liftType = LiftType.BACK_SQUAT,
            repCount = 1,
            faults = listOf(FaultInjection("SQ-1", -3.0)),
            squatDepthMode = SquatDepthMode.PARALLEL,
            thresholds = PHONE_DEPTH_ON
        )
        assertTrue("a rep 3 cm above the knee is high by the Parallel standard too", "SQ-1" in parallelFail)

        // SQ-10 velocity loss across set
        val sq10Pos = runSetAndEvaluate(
            liftType = LiftType.BACK_SQUAT,
            repCount = 3,
            velocityDecayLastRep = 0.35
        )
        assertTrue("SQ-10" in sq10Pos)
    }

    @Test
    fun `Bench press fault checks BP-1 through BP-7 across SHORT, AVERAGE, TALL and boundary cases`() {
        val cases = listOf(
            Triple("BP-1", 4.2, 1.8),   // threshold 3.0 cm caudal of shoulder
            Triple("BP-2", 13.5, 16.5), // threshold 15.0 deg forearm verticality
            Triple("BP-3", 4.2, 1.8),   // threshold 3.0 cm cranial travel
            Triple("BP-4", 2.0, 4.2),   // threshold 3.0 cm hip rise
            Triple("BP-5", 130.0, 35.0), // threshold 80 ms touch dwell
            Triple("BP-6", 20.0, 35.0), // threshold 30.0 deg wrist extension
            Triple("BP-7", 167.0, 152.0) // threshold 165.0 deg lockout elbow
        )

        // BP-4 is switched off by default (owner decision 2026-11-22); its rule is still checked with it on.
        val bp4On = com.example.formcoach.core.config.ThresholdConfig.DEFAULTS.withOverride("bp4HipRiseCheckEnabled", 1.0)
        assertFalse(
            "BP-4 must not fire with the default settings",
            "BP-4" in runSetAndEvaluate(liftType = LiftType.BENCH_PRESS, repCount = 1, faults = listOf(FaultInjection("BP-4", 8.0)))
        )
        for (anth in Anthropometry.entries) {
            for ((faultId, negBoundary, posBoundary) in cases) {
                val th = if (faultId == "BP-4") bp4On else com.example.formcoach.core.config.ThresholdConfig.DEFAULTS
                val negResult = runSetAndEvaluate(
                    liftType = LiftType.BENCH_PRESS,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, negBoundary)),
                    thresholds = th
                )
                assertFalse("Expected $faultId NOT to trigger at $negBoundary ($anth), got $negResult", faultId in negResult)

                val posResult = runSetAndEvaluate(
                    liftType = LiftType.BENCH_PRESS,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, posBoundary)),
                    thresholds = th
                )
                assertTrue("Expected $faultId TO trigger at $posBoundary ($anth), got $posResult", faultId in posResult)
            }
        }
    }

    @Test
    fun `Overhead press fault checks OP-1 through OP-6 across SHORT, AVERAGE, TALL and boundary cases`() {
        val cases = listOf(
            Triple("OP-1", 13.8, 16.5), // threshold 15.0 deg layback
            Triple("OP-2", 6.8, 9.5),   // threshold 8.0 cm mid-range bar forward
            Triple("OP-3", 3.8, 6.5),   // threshold 5.0 cm lockout offset
            Triple("OP-4", 1.5, -2.0),  // threshold 0.0 cm elbow vs wrist
            Triple("OP-5", 4.0, 14.0),  // threshold 10.0 deg knee dip
            Triple("OP-6", 6.5, 9.5)    // threshold 8.0 cm rack forward
        )

        for (anth in Anthropometry.entries) {
            for ((faultId, negBoundary, posBoundary) in cases) {
                val negResult = runSetAndEvaluate(
                    liftType = LiftType.OVERHEAD_PRESS,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, negBoundary))
                )
                assertFalse("Expected $faultId NOT to trigger at $negBoundary ($anth), got $negResult", faultId in negResult)

                val posResult = runSetAndEvaluate(
                    liftType = LiftType.OVERHEAD_PRESS,
                    anthropometry = anth,
                    repCount = 1,
                    faults = listOf(FaultInjection(faultId, posBoundary))
                )
                assertTrue("Expected $faultId TO trigger at $posBoundary ($anth), got $posResult", faultId in posResult)
            }
        }
    }

    @Test
    fun `personal baseline overrides DL-4 and DL-5, and best rep selection BASE-3 works`() {
        val baseline = PersonalBaseline(
            liftType = LiftType.DEADLIFT,
            startBackAngleDeg = 35.0,
            startShinAngleDeg = 12.0,
            startShoulderToBarOffsetCm = 4.0,
            romCm = 45.0
        )
        // With baseline 35 deg +- 8 deg -> allowed range is [27, 43] deg.
        // Back angle of 22 deg (normally allowed under absolute 15 deg minimum) now triggers DL-4!
        val withBaseline = runSetAndEvaluate(
            liftType = LiftType.DEADLIFT,
            repCount = 1,
            faults = listOf(FaultInjection("DL-4", 22.0)),
            baseline = baseline
        )
        assertTrue("DL-4" in withBaseline)

        // Best rep selection: Rep 1 has DL-7 (sev 3), Rep 2 is clean -> Rep 2 selected as best rep
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            repCount = 2,
            injectedFaults = listOf(FaultInjection("DL-7", 1.9, targetRepNumbers = setOf(1)))
        )
        val streamFile = SyntheticLiftGenerator.generateStreamFile(spec)
        val jsonStr = LandmarkStreamFile.toJsonString(streamFile)
        val roundTrip = LandmarkStreamFile.fromJsonString(jsonStr)
        assertEquals(streamFile.frames.size, roundTrip.rawFrames().size)
        assertEquals(streamFile.frames.size, roundTrip.smoothedFrames().size)

        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = roundTrip.rawFrames(),
            liftType = LiftType.DEADLIFT,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val setEval = RulesEngine.evaluateSet(
            reps = localized.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm
        )
        assertEquals(2, setEval.bestRepNumber)
        assertTrue(RulesEngine.VISUAL_ONLY_FAULT_IDS.contains("DL-12"))

        // Also verify evaluateSetupWindow directly
        val (setupFaults, _) = RulesEngine.evaluateSetupWindow(
            setupFrames = localized.smoothedFrames.take(20),
            liftType = LiftType.DEADLIFT,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            thresholds = ThresholdConfig.DEFAULTS
        )
        assertTrue(setupFaults.isEmpty())
    }
}
