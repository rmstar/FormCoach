package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.overlay.PhaseComparisonRepInput
import com.example.formcoach.core.overlay.RepPhaseComparisonSelector
import com.example.formcoach.core.state.PhaseTimestamps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepPhaseComparisonSelectorTest {

    private fun dlPhases(offsetMs: Long) = PhaseTimestamps(
        repStartMs = offsetMs,
        concentricStartMs = offsetMs + 200L,
        midPointMs = offsetMs + 700L,
        lockoutMs = offsetMs + 1_300L,
        eccentricStartMs = offsetMs + 1_600L,
        bottomMs = null,
        repEndMs = offsetMs + 2_400L
    )

    private fun sqPhases(offsetMs: Long) = PhaseTimestamps(
        repStartMs = offsetMs,
        concentricStartMs = offsetMs + 1_200L,
        midPointMs = offsetMs + 1_100L,
        lockoutMs = offsetMs + 2_200L,
        eccentricStartMs = offsetMs + 200L,
        bottomMs = offsetMs + 1_050L,
        repEndMs = offsetMs + 2_600L
    )

    @Test
    fun returnsNullForSingleRepMissingOrInvalidPhases() {
        val single = listOf(PhaseComparisonRepInput(1, counted = true, isReference = true, meanVelocityMpS = 0.55, phases = dlPhases(2_000L)))
        assertNull(RepPhaseComparisonSelector.select(LiftType.DEADLIFT, single, trimmedStartMs = 1_000L))

        val missing = listOf(
            PhaseComparisonRepInput(1, counted = true, isReference = true, meanVelocityMpS = 0.55, phases = dlPhases(2_000L)),
            PhaseComparisonRepInput(2, counted = true, isReference = false, meanVelocityMpS = 0.50, phases = null),
            PhaseComparisonRepInput(3, counted = false, isReference = false, meanVelocityMpS = 0.45, phases = dlPhases(6_000L)),
            PhaseComparisonRepInput(4, counted = true, isReference = false, meanVelocityMpS = 0.40, phases = dlPhases(9_000L).copy(repEndMs = 9_000L))
        )
        assertNull(RepPhaseComparisonSelector.select(LiftType.DEADLIFT, missing, trimmedStartMs = 1_000L))
    }

    @Test
    fun selectsReferenceRepAndConvertsTrimmedStartOffsetsForDeadliftAndSquat() {
        val reps = listOf(
            PhaseComparisonRepInput(1, counted = true, isReference = false, meanVelocityMpS = 0.62, phases = dlPhases(3_000L)),
            PhaseComparisonRepInput(2, counted = true, isReference = true, meanVelocityMpS = 0.58, phases = dlPhases(7_000L)),
            PhaseComparisonRepInput(3, counted = true, isReference = false, meanVelocityMpS = 0.50, phases = dlPhases(11_000L))
        )
        val plan = RepPhaseComparisonSelector.select(LiftType.DEADLIFT, reps, targetRepIndex = 3, trimmedStartMs = 1_500L)
        assertNotNull(plan)
        assertEquals(3, plan!!.targetRepIndex)
        assertEquals(2, plan.comparisonRepIndex)
        assertTrue(plan.comparisonIsReference)
        assertEquals(listOf("Setup", "Knee", "Lockout"), plan.pairs.map { it.label })
        assertEquals(9_700L, plan.pairs[0].targetClipMs) // 11_200 - 1_500
        assertEquals(5_700L, plan.pairs[0].comparisonClipMs) // 7_200 - 1_500
        assertEquals(10_200L, plan.pairs[1].targetClipMs)
        assertEquals(10_800L, plan.pairs[2].targetClipMs)

        // When target IS the reference rep, picks fastest other distinct rep (rep 1)
        val vsOther = RepPhaseComparisonSelector.select(LiftType.DEADLIFT, reps, targetRepIndex = 2, trimmedStartMs = -500L)
        assertNotNull(vsOther)
        assertEquals(2, vsOther!!.targetRepIndex)
        assertEquals(1, vsOther.comparisonRepIndex)
        assertFalse(vsOther.comparisonIsReference)
        assertEquals(7_200L, vsOther.pairs[0].targetClipMs) // negative trim clamped to 0

        // Squat uses Bottom phase label with exact bottomMs
        val sqReps = listOf(
            PhaseComparisonRepInput(1, counted = true, isReference = false, meanVelocityMpS = 0.60, phases = sqPhases(2_000L)),
            PhaseComparisonRepInput(2, counted = true, isReference = false, meanVelocityMpS = 0.52, phases = sqPhases(6_000L))
        )
        val sqPlan = RepPhaseComparisonSelector.select(LiftType.BACK_SQUAT, sqReps, trimmedStartMs = 5_000L)
        assertNotNull(sqPlan)
        assertEquals(2, sqPlan!!.targetRepIndex) // defaults to last counted rep
        assertEquals(1, sqPlan.comparisonRepIndex) // fastest other
        assertEquals(listOf("Setup", "Bottom", "Lockout"), sqPlan.pairs.map { it.label })
        assertEquals(0L, sqPlan.pairs[0].comparisonClipMs) // 2_000 - 5_000 clamped to 0
        assertEquals(2_050L, sqPlan.pairs[1].targetClipMs) // 7_050 - 5_000
    }

    @Test
    fun selectsDefaultPhaseForFaultAndOhpMidLabel() {
        val ohpReps = listOf(
            PhaseComparisonRepInput(1, counted = true, isReference = false, meanVelocityMpS = Double.NaN, phases = dlPhases(1_000L)),
            PhaseComparisonRepInput(2, counted = true, isReference = false, meanVelocityMpS = 0.45, phases = dlPhases(4_000L))
        )
        val plan = RepPhaseComparisonSelector.select(LiftType.OVERHEAD_PRESS, ohpReps, targetRepIndex = 1)!!
        assertEquals(listOf("Setup", "Mid", "Lockout"), plan.pairs.map { it.label })
        assertEquals(2, plan.comparisonRepIndex)
        assertEquals("setup", RepPhaseComparisonSelector.defaultPhaseKey("OP-4", plan.pairs))
        assertEquals("lockout", RepPhaseComparisonSelector.defaultPhaseKey("OP-3", plan.pairs))
        assertEquals("mid", RepPhaseComparisonSelector.defaultPhaseKey("OP-2", plan.pairs))
        assertEquals("mid", RepPhaseComparisonSelector.defaultPhaseKey(null, plan.pairs))
        assertEquals("", RepPhaseComparisonSelector.defaultPhaseKey("DL-1", emptyList()))
    }
}
