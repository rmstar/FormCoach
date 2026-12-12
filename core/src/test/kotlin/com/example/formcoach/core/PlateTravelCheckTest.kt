package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.PlateTravelCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PLT-19 (M_PLT7): the bar-travel check of a plate-measured set against the lifter's other sets. */
class PlateTravelCheckTest {

    @Test
    fun `PLT-19 a set is far from the usual travel only beyond the limit, on either side`() {
        // Three other sets: the usual travel is their median, 64 cm.
        val others = listOf(60.0, 64.0, 70.0)
        fun verdictAt(travelCm: Double) = PlateTravelCheck.check(listOf(travelCm), others)!!

        val atUsual = verdictAt(64.0)
        assertEquals(64.0, atUsual.usualTravelCm, 1e-9)
        assertEquals(3, atUsual.otherSets)
        assertEquals(0.25, atUsual.maxDeviationFraction, 1e-9)
        assertEquals(0.0, atUsual.deviationFraction, 1e-9)
        assertFalse(atUsual.farFromUsual)

        // Exactly 25% short and 25% long are still inside the limit.
        assertEquals(-0.25, verdictAt(48.0).deviationFraction, 1e-12)
        assertFalse(verdictAt(48.0).farFromUsual)
        assertEquals(0.25, verdictAt(80.0).deviationFraction, 1e-12)
        assertFalse(verdictAt(80.0).farFromUsual)
        // Just beyond it, on either side.
        assertTrue(verdictAt(47.9).farFromUsual)
        assertTrue(verdictAt(80.1).farFromUsual)
        assertTrue("short reads negative", verdictAt(47.9).deviationFraction < 0.0)
        assertTrue("long reads positive", verdictAt(80.1).deviationFraction > 0.0)
    }

    @Test
    fun `PLT-19 the set's travel and the usual travel are medians, so one odd rep or one odd set does not decide`() {
        // One rep of the set read far too long (the tracker lost the plate once): the median ignores it.
        assertEquals(54.0, PlateTravelCheck.typicalTravelCm(listOf(53.0, 54.0, 55.0, 110.0, 52.0))!!, 1e-9)
        // An even number of reps: the middle two are averaged.
        assertEquals(53.5, PlateTravelCheck.typicalTravelCm(listOf(52.0, 53.0, 54.0, 56.0))!!, 1e-9)
        // Travel that is zero, negative or not a number is no travel at all.
        assertEquals(50.0, PlateTravelCheck.typicalTravelCm(listOf(0.0, -3.0, Double.NaN, 50.0, Double.POSITIVE_INFINITY))!!, 1e-9)
        assertNull(PlateTravelCheck.typicalTravelCm(emptyList()))
        assertNull(PlateTravelCheck.typicalTravelCm(listOf(0.0, Double.NaN)))

        // One of the other sets is itself wrong (21 cm among sets of about 54): the usual travel stays 54.
        val verdict = PlateTravelCheck.check(listOf(54.0, 55.0, 53.0), listOf(53.0, 21.0, 54.0, 56.0, 55.0))!!
        assertEquals(54.0, verdict.usualTravelCm, 1e-9)
        assertEquals(54.0, verdict.setTravelCm, 1e-9)
        assertFalse(verdict.farFromUsual)
    }

    @Test
    fun `PLT-19 with too little history nothing is said`() {
        val farOff = listOf(21.0, 22.0, 20.0)
        // Two other sets are not enough; three are.
        assertNull(PlateTravelCheck.check(farOff, listOf(54.0, 55.0)))
        assertNull(PlateTravelCheck.check(farOff, emptyList()))
        val withThree = PlateTravelCheck.check(farOff, listOf(54.0, 55.0, 53.0))
        assertNotNull(withThree)
        assertTrue(withThree!!.farFromUsual)
        // Other sets without a usable travel do not count toward the three.
        assertNull(PlateTravelCheck.check(farOff, listOf(54.0, 55.0, 0.0, Double.NaN)))
        // A set with no usable travel of its own gets no verdict either.
        assertNull(PlateTravelCheck.check(emptyList(), listOf(54.0, 55.0, 53.0)))
        assertNull(PlateTravelCheck.check(listOf(0.0), listOf(54.0, 55.0, 53.0)))
    }

    @Test
    fun `PLT-19 the limit and the number of other sets are named thresholds listed in Settings`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(25.0, defaults.pltTravelCheckMaxDeviationPct, 1e-9)
        assertEquals(3.0, defaults.pltTravelCheckMinOtherSets, 1e-9)
        val others = listOf(60.0, 64.0, 70.0)
        // 44 cm against 64 is 31% short: flagged at 25%, not at 40%.
        assertTrue(PlateTravelCheck.check(listOf(44.0), others)!!.farFromUsual)
        val looser = ThresholdConfig.fromMap(defaults.toMap() + ("pltTravelCheckMaxDeviationPct" to 40.0))
        val atForty = PlateTravelCheck.check(listOf(44.0), others, looser)!!
        assertEquals(0.40, atForty.maxDeviationFraction, 1e-9)
        assertFalse(atForty.farFromUsual)
        // Asking for five other sets: three are not enough any more, five are.
        val needsFive = ThresholdConfig.fromMap(defaults.toMap() + ("pltTravelCheckMinOtherSets" to 5.0))
        assertNull(PlateTravelCheck.check(listOf(44.0), others, needsFive))
        assertNotNull(PlateTravelCheck.check(listOf(44.0), others + listOf(62.0, 66.0), needsFive))
        // A setting below one still needs one other set to compare with.
        val needsNone = ThresholdConfig.fromMap(defaults.toMap() + ("pltTravelCheckMinOtherSets" to 0.0))
        assertNull(PlateTravelCheck.check(listOf(44.0), emptyList(), needsNone))
        assertNotNull(PlateTravelCheck.check(listOf(44.0), listOf(64.0), needsNone))

        // Both are in the Settings list, under Plate Tracking, with their units, and survive a round trip.
        val limit = ThresholdConfig.DESCRIPTORS.single { it.key == "pltTravelCheckMaxDeviationPct" }
        assertEquals("Plate Tracking", limit.section)
        assertEquals("%", limit.unit)
        assertEquals(25.0, limit.defaultValue, 1e-9)
        val minSets = ThresholdConfig.DESCRIPTORS.single { it.key == "pltTravelCheckMinOtherSets" }
        assertEquals("Plate Tracking", minSets.section)
        assertEquals("sets", minSets.unit)
        assertEquals(3.0, minSets.defaultValue, 1e-9)
        assertEquals(40.0, ThresholdConfig.fromMap(looser.toMap()).pltTravelCheckMaxDeviationPct, 1e-9)
        assertEquals(5.0, ThresholdConfig.fromMap(needsFive.toMap()).pltTravelCheckMinOtherSets, 1e-9)
        assertEquals(40.0, defaults.withOverride("pltTravelCheckMaxDeviationPct", 40.0).pltTravelCheckMaxDeviationPct, 1e-9)
    }

    /** One of the owner's plate-measured sets: its typical bar travel (median over its reps, cm) as stored on the phone. */
    private data class OwnerSet(val id: Int, val recorded: String, val lift: LiftType, val variant: LiftVariant, val travelCm: Double)

    /** The owner's 45 plate-measured sets as stored on the Pixel 9 on 2026-12-12 after the `M_PLT6` re-measures. */
    private val ownerSets = listOf(
        OwnerSet(106, "Dec 7 6:12 PM", LiftType.BACK_SQUAT, LiftVariant.BOX_BARBELL, 63.2),
        OwnerSet(83, "Nov 28 8:49 PM", LiftType.BACK_SQUAT, LiftVariant.BOX_SSB, 54.4),
        OwnerSet(84, "Nov 28 9:21 PM", LiftType.BACK_SQUAT, LiftVariant.BOX_SSB, 57.2),
        OwnerSet(85, "Nov 28 9:32 PM", LiftType.BACK_SQUAT, LiftVariant.BOX_SSB, 55.7),
        OwnerSet(101, "Dec 5 8:31 PM", LiftType.BACK_SQUAT, LiftVariant.BOX_SSB, 52.8),
        OwnerSet(102, "Dec 5 8:38 PM", LiftType.BACK_SQUAT, LiftVariant.BOX_SSB, 58.5),
        OwnerSet(56, "Nov 23 8:13 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 65.3),
        OwnerSet(97, "Nov 30 9:07 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 63.2),
        OwnerSet(98, "Nov 30 9:18 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 63.7),
        OwnerSet(103, "Dec 7 5:43 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 65.2),
        OwnerSet(104, "Dec 7 5:51 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 69.9),
        OwnerSet(105, "Dec 7 6:01 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 72.6),
        OwnerSet(107, "Dec 7 6:18 PM", LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, 65.2),
        OwnerSet(68, "Nov 24 6:52 PM", LiftType.BENCH_PRESS, LiftVariant.CLOSE_GRIP_BENCH, 43.7),
        OwnerSet(69, "Nov 24 7:01 PM", LiftType.BENCH_PRESS, LiftVariant.CLOSE_GRIP_BENCH, 36.2),
        OwnerSet(74, "Nov 27 9:06 PM", LiftType.BENCH_PRESS, LiftVariant.CLOSE_GRIP_BENCH, 33.7),
        OwnerSet(89, "Nov 29 3:06 PM", LiftType.BENCH_PRESS, LiftVariant.CLOSE_GRIP_BENCH, 41.1),
        OwnerSet(90, "Nov 29 3:06 PM", LiftType.BENCH_PRESS, LiftVariant.CLOSE_GRIP_BENCH, 39.5),
        OwnerSet(88, "Nov 29 3:11 PM", LiftType.BENCH_PRESS, LiftVariant.CLOSE_GRIP_BENCH, 38.4),
        OwnerSet(75, "Nov 27 9:11 PM", LiftType.BENCH_PRESS, LiftVariant.FLAT_BENCH, 34.2),
        OwnerSet(71, "Nov 24 7:41 PM", LiftType.BENCH_PRESS, LiftVariant.INCLINE_BENCH, 41.1),
        OwnerSet(73, "Nov 24 9:12 PM", LiftType.BENCH_PRESS, LiftVariant.INCLINE_BENCH, 39.2),
        OwnerSet(91, "Nov 29 3:18 PM", LiftType.BENCH_PRESS, LiftVariant.INCLINE_BENCH, 43.2),
        OwnerSet(92, "Nov 29 3:23 PM", LiftType.BENCH_PRESS, LiftVariant.INCLINE_BENCH, 43.4),
        OwnerSet(78, "Nov 28 7:50 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 56.7),
        OwnerSet(79, "Nov 28 7:56 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 54.3),
        OwnerSet(80, "Nov 28 8:06 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 53.8),
        OwnerSet(81, "Nov 28 8:18 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 55.9),
        OwnerSet(82, "Nov 28 8:30 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 57.3),
        OwnerSet(93, "Nov 29 9:28 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 53.8),
        OwnerSet(94, "Nov 29 9:34 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 50.3),
        OwnerSet(95, "Nov 29 9:42 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 48.3),
        OwnerSet(96, "Nov 29 9:50 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 46.5),
        OwnerSet(108, "Dec 7 9:15 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 54.5),
        OwnerSet(109, "Dec 7 9:19 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 55.6),
        OwnerSet(110, "Dec 7 9:25 PM", LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, 52.4),
        OwnerSet(64, "Nov 23 9:21 PM", LiftType.DEADLIFT, LiftVariant.STRAIGHT_LEG, 41.7),
        OwnerSet(99, "Nov 30 9:34 PM", LiftType.DEADLIFT, LiftVariant.STRAIGHT_LEG, 36.8),
        OwnerSet(100, "Nov 30 9:41 PM", LiftType.DEADLIFT, LiftVariant.STRAIGHT_LEG, 39.0),
        OwnerSet(65, "Nov 24 6:18 PM", LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, 52.1),
        OwnerSet(67, "Nov 24 6:31 PM", LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, 58.8),
        OwnerSet(76, "Nov 27 9:19 PM", LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, 54.9),
        OwnerSet(77, "Nov 27 9:23 PM", LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, 50.1),
        OwnerSet(86, "Nov 29 2:56 PM", LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, 54.6),
        OwnerSet(87, "Nov 29 3:01 PM", LiftType.OVERHEAD_PRESS, LiftVariant.STRICT_PRESS, 54.1)
    )

    /** The check for one of the owner's sets against the others of the same lift and variation, at [travelCm]. */
    private fun ownerVerdict(setId: Int, travelCm: Double? = null) = ownerSets.single { it.id == setId }.let { set ->
        PlateTravelCheck.check(
            setRepTravelsCm = listOf(travelCm ?: set.travelCm),
            otherSetsTravelCm = ownerSets.filter { it.id != set.id && it.lift == set.lift && it.variant == set.variant }.map { it.travelCm }
        )
    }

    @Test
    fun `PLT-19 none of the owner's 45 plate-measured sets is flagged as they stand, and five have too little history`() {
        assertEquals(45, ownerSets.size)
        assertEquals(45, ownerSets.map { it.id }.toSet().size)
        val verdicts = ownerSets.associate { it.id to ownerVerdict(it.id) }
        // A lone box squat, a lone flat bench and the three straight-leg deadlifts have fewer than three others.
        assertEquals(setOf(106, 75, 64, 99, 100), verdicts.filterValues { it == null }.keys)
        val judged = verdicts.values.filterNotNull()
        assertEquals(40, judged.size)
        assertTrue("no set is flagged: ${verdicts.filterValues { it?.farFromUsual == true }.keys}", judged.none { it.farFromUsual })
        // The furthest from its usual travel is the Nov 27 9:06 PM close-grip bench, 14.7% short.
        val furthest = judged.maxOf { kotlin.math.abs(it.deviationFraction) }
        assertEquals(0.147, furthest, 0.002)
        assertEquals(-0.147, verdicts.getValue(74)!!.deviationFraction, 0.002)
    }

    @Test
    fun `PLT-19 of the seven wrong measurements the owner has had, the five that were more than a quarter off are flagged`() {
        // Each wrong measurement as it was stored, against the other sets as they stand now.
        data class Wrong(val setId: Int, val what: String, val travelCm: Double, val expectedDeviation: Double, val flagged: Boolean)
        val wrong = listOf(
            Wrong(93, "Nov 29 9:28 PM deadlift, box on the lifter's upper body", 21.3, -0.608, true),
            Wrong(85, "Nov 28 9:32 PM box squat, the lifter's height as the ruler", 86.8, 0.555, true),
            Wrong(91, "Nov 29 3:18 PM incline bench, the lifter's height as the ruler", 61.1, 0.487, true),
            Wrong(92, "Nov 29 3:23 PM incline bench, the lifter's height as the ruler", 60.6, 0.475, true),
            Wrong(107, "Dec 7 6:18 PM squat, a box on the lifter's back with the plate's ruler", 45.1, -0.309, true),
            Wrong(87, "Nov 29 3:01 PM overhead press, the lifter's height as the ruler", 67.7, 0.240, false),
            Wrong(83, "Nov 28 8:49 PM box squat, the lifter's height as the ruler", 67.7, 0.199, false)
        )
        for (w in wrong) {
            val verdict = ownerVerdict(w.setId, w.travelCm)
            assertNotNull(w.what, verdict)
            assertEquals(w.what, w.expectedDeviation, verdict!!.deviationFraction, 0.003)
            assertEquals(w.what, w.flagged, verdict.farFromUsual)
        }
        assertEquals(5, wrong.count { it.flagged })
    }
}
