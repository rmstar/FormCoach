package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.state.BenchClassificationResult
import com.example.formcoach.core.state.OverheadPressClassificationResult
import com.example.formcoach.core.state.SquatClassificationResult
import com.example.formcoach.core.state.VariantReconciler
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.VbtPlainLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Variation labeling (LiftVariant.fullName + VariantReconciler), per-variation Trends & VBT scoping
 * (buildReport variantFilter), and plain-language slowdown phrasing (VbtPlainLanguage).
 */
class VariantTabsAndPlainVbtTest {

    private fun squatCls(variant: LiftVariant, ssb: Boolean = false, box: Boolean = false) = SquatClassificationResult(
        detectedVariant = variant,
        cameraViewAngle = CameraViewAngle.SIDE,
        isSsbDetected = ssb,
        isBoxSquatDetected = box,
        medianForwardHandOffsetCm = null,
        medianBottomDwellSec = null,
        estimatedBoxDepthBelowKneeCm = null
    )

    @Test
    fun `fullName gives every variation a distinct lifter-facing exercise name`() {
        val names = LiftVariant.entries.map { it.fullName }
        assertEquals(names.size, names.toSet().size)
        assertEquals("SSB Box Squat", LiftVariant.BOX_SSB.fullName)
        assertEquals("SSB Squat", LiftVariant.SSB.fullName)
        assertEquals("High Bar Squat", LiftVariant.HIGH_BAR.fullName)
        assertEquals("Low Bar Squat", LiftVariant.LOW_BAR.fullName)
        assertEquals("Box Squat", LiftVariant.BOX_BARBELL.fullName)
        assertEquals("Conventional Deadlift", LiftVariant.CONVENTIONAL.fullName)
        assertEquals("Sumo Deadlift", LiftVariant.SUMO.fullName)
        assertEquals("Straight-Leg Deadlift / RDL", LiftVariant.STRAIGHT_LEG.fullName)
        assertEquals("Bench Press", LiftVariant.FLAT_BENCH.fullName)
        assertEquals("Paused Bench Press", LiftVariant.PAUSED_BENCH.fullName)
        assertEquals("Close-Grip Bench Press", LiftVariant.CLOSE_GRIP_BENCH.fullName)
        assertEquals("Incline Bench Press", LiftVariant.INCLINE_BENCH.fullName)
        assertEquals("Strict Press", LiftVariant.STRICT_PRESS.fullName)
        assertEquals("Push Press", LiftVariant.PUSH_PRESS.fullName)
    }

    @Test
    fun `VariantReconciler merges the AI visual variant for every lift without crossing lifts or overriding pins`() {
        // No AI variant -> unchanged
        assertEquals(
            LiftVariant.SSB,
            VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.SSB, null, false, squatCls(LiftVariant.SSB, ssb = true))
        )
        assertEquals(
            LiftVariant.SSB,
            VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.SSB, "  ", false, squatCls(LiftVariant.SSB, ssb = true))
        )
        // SSB kinematics + box seen in the video -> SSB Box Squat (the 9:27 PM set)
        assertEquals(
            LiftVariant.BOX_SSB,
            VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.SSB, "BOX_SSB", false, squatCls(LiftVariant.SSB, ssb = true))
        )
        // Unpinned High Bar is never relabeled Low Bar by the model
        assertEquals(
            LiftVariant.HIGH_BAR,
            VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, "LOW_BAR", false, squatCls(LiftVariant.HIGH_BAR))
        )
        // Low Bar is only ever kept when the lifter picked it
        assertEquals(LiftVariant.HIGH_BAR, VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.LOW_BAR, null, false))
        assertEquals(LiftVariant.LOW_BAR, VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.LOW_BAR, null, true))
        assertEquals(LiftVariant.HIGH_BAR, VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, "low bar squat", false))
        assertEquals(LiftVariant.LOW_BAR, VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.LOW_BAR, "HIGH_BAR", true))
        // Pinned SSB + visual box -> SSB Box Squat
        assertEquals(
            LiftVariant.BOX_SSB,
            VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.SSB, "BOX_SSB", true, squatCls(LiftVariant.HIGH_BAR))
        )
        // Deadlift (no classifier): unpinned takes the parsed model variant, pinned keeps the user's pick
        assertEquals(
            LiftVariant.SUMO,
            VariantReconciler.reconcile(LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, "sumo deadlift", false)
        )
        assertEquals(
            LiftVariant.CONVENTIONAL,
            VariantReconciler.reconcile(LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, "SUMO", true)
        )
        // Unparseable model text keeps the current variant
        assertEquals(
            LiftVariant.CONVENTIONAL,
            VariantReconciler.reconcile(LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, "trap bar", false)
        )
        // Squat without a classification falls back to parsing (box + SSB words)
        assertEquals(
            LiftVariant.BOX_SSB,
            VariantReconciler.reconcile(LiftType.BACK_SQUAT, LiftVariant.SSB, "SSB box squat", false)
        )
        // Overhead press and bench route through their classifiers
        val ohpCls = OverheadPressClassificationResult(LiftVariant.STRICT_PRESS, CameraViewAngle.SIDE, false, null)
        val ohpResult = VariantReconciler.reconcile(
            LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, "STRICT_PRESS", false, ohpClassification = ohpCls
        )
        assertEquals(LiftType.OVERHEAD_PRESS, ohpResult.liftType)
        assertEquals(LiftVariant.STRICT_PRESS, ohpResult)
        val benchCls = BenchClassificationResult(LiftVariant.FLAT_BENCH, CameraViewAngle.SIDE, false, false, false, null, null)
        val benchResult = VariantReconciler.reconcile(
            LiftType.BENCH_PRESS, LiftVariant.FLAT_BENCH, "FLAT_BENCH", true, benchClassification = benchCls
        )
        assertEquals(LiftVariant.FLAT_BENCH, benchResult)
        // A variant from another lift is never applied
        assertEquals(
            LiftVariant.FLAT_BENCH,
            VariantReconciler.reconcile(LiftType.BENCH_PRESS, LiftVariant.FLAT_BENCH, "SUMO", false)
        )
    }

    private fun reps(vararg speeds: Double) = speeds.mapIndexed { i, v ->
        TrendRepInput(i + 1, true, i == 0, v, v * 1.4, 55.0, 2.0)
    }

    @Test
    fun `buildReport scopes Trends to one variation so SSB Box Squat speeds never mix with High Bar`() {
        val nowMs = 1_800_000_000_000L
        val sets = listOf(
            TrendSetInput(1L, 1L, nowMs - 3_000L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 60.0, LoadUnits.KG, reps(0.60, 0.58, 0.55)),
            TrendSetInput(2L, 1L, nowMs - 2_000L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 60.0, LoadUnits.KG, reps(0.62, 0.60, 0.57)),
            TrendSetInput(3L, 2L, nowMs - 1_000L, LiftType.BACK_SQUAT, LiftVariant.BOX_SSB, 60.0, LoadUnits.KG, reps(0.43, 0.40, 0.38)),
            TrendSetInput(4L, 2L, nowMs - 500L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 100.0, LoadUnits.KG, reps(0.40, 0.35))
        )
        val all = LongitudinalTrendsCalculator.buildReport(sets = sets, nowMs = nowMs, liftFilter = LiftType.BACK_SQUAT)
        assertNull(all.variantFilter)
        assertEquals(listOf(1L, 2L, 3L), all.chronologicalSets.map { it.setId })

        val highBar = LongitudinalTrendsCalculator.buildReport(
            sets = sets, nowMs = nowMs, liftFilter = LiftType.BACK_SQUAT, variantFilter = LiftVariant.HIGH_BAR
        )
        assertEquals(LiftVariant.HIGH_BAR, highBar.variantFilter)
        assertEquals(listOf(1L, 2L), highBar.chronologicalSets.map { it.setId })
        assertTrue(highBar.meanSetAvgVelocityMpS > 0.55)

        val ssbBox = LongitudinalTrendsCalculator.buildReport(
            sets = sets, nowMs = nowMs, liftFilter = LiftType.BACK_SQUAT, variantFilter = LiftVariant.BOX_SSB
        )
        assertEquals(listOf(3L), ssbBox.chronologicalSets.map { it.setId })
        assertEquals(0.403, ssbBox.meanSetAvgVelocityMpS, 0.005)
    }

    @Test
    fun `slowdown sentence always compares the last rep to the fastest rep in plain English`() {
        val t = ThresholdConfig.DEFAULTS
        fun summary(vararg speeds: Double) = LongitudinalTrendsCalculator.summarizeSet(
            TrendSetInput(1L, 1L, 0L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 100.0, LoadUnits.KG, reps(*speeds)), t
        )
        // First rep slowest, fastest mid-set (the confusing "1st 0.25 -> last 0.33, 19% slowdown" deadlift case)
        val midFastest = VbtPlainLanguage.slowdownVsFastestSentence(summary(0.25, 0.41, 0.38, 0.33))
        assertEquals("Last rep was 20% slower than your fastest rep (Rep 2, 0.41 m/s).", midFastest)
        // First rep fastest
        assertEquals(
            "Last rep was 25% slower than your first (and fastest) rep.",
            VbtPlainLanguage.slowdownVsFastestSentence(summary(0.40, 0.36, 0.30))
        )
        // Last rep fastest -> no slowdown
        assertEquals(
            "No slowdown — your last rep was as fast as your fastest.",
            VbtPlainLanguage.slowdownVsFastestSentence(summary(0.30, 0.35, 0.40))
        )
        // Negligible (<1%) slowdown is treated as none
        assertEquals(
            "No slowdown — your last rep was as fast as your fastest.",
            VbtPlainLanguage.slowdownVsFastestSentence(summary(0.400, 0.398))
        )
        assertEquals("Single rep — no slowdown to measure.", VbtPlainLanguage.slowdownVsFastestSentence(summary(0.40)))
    }
}
