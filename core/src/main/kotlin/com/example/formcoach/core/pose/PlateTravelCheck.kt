package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import kotlin.math.abs

/** PLT-19: what the bar-travel check says about one plate-measured set. */
data class PlateTravelVerdict(
    /** The set's typical bar travel: the median over its counted reps (cm). */
    val setTravelCm: Double,
    /** The lifter's usual bar travel: the median over the typical travel of the other sets (cm). */
    val usualTravelCm: Double,
    /** How many other sets the usual travel rests on. */
    val otherSets: Int,
    /** The limit that was applied, as a fraction of the usual travel (0.25 for 25%). */
    val maxDeviationFraction: Double
) {
    /** (set - usual) / usual: negative when the set reads short, positive when it reads long. */
    val deviationFraction: Double get() = (setTravelCm - usualTravelCm) / usualTravelCm

    /** True when the set's travel is further from the usual travel than the limit allows. */
    val farFromUsual: Boolean get() = abs(deviationFraction) > maxDeviationFraction
}

/**
 * PLT-19 (M_PLT7, owner-approved 2026-12-12): a check on the numbers of a plate-measured set that needs no AI.
 *
 * A lifter's bar travel for one lift and variation hardly changes from set to set: on the owner's 40 comparable
 * plate-measured sets it stayed within 15% of the usual travel. A set whose travel is far from the lifter's other
 * plate-measured sets of the same lift and variation was therefore probably measured from the wrong object or with
 * the wrong ruler. The wrong measurements the owner has had were 61% short (the plate search had boxed the lifter's
 * upper body), 31% short (a box on the lifter's back with the plate's ruler) and 20 to 56% long (the lifter's
 * standing height as the ruler).
 *
 * The check only warns (CUE-7). It changes no stored number, and with too little history it says nothing. It
 * cannot tell a wrong measurement from a real change in how the lift was done (a deficit, a different box height).
 */
object PlateTravelCheck {

    /** The typical bar travel of a set: the median of its reps' travel (cm). Null when no rep has a usable travel. */
    fun typicalTravelCm(repTravelsCm: List<Double>): Double? = median(repTravelsCm.filter(::usable))

    /**
     * Compares a plate-measured set with the lifter's other plate-measured sets of the same lift and variation.
     *
     * @param setRepTravelsCm the bar travel of each counted rep of the set
     * @param otherSetsTravelCm the typical travel ([typicalTravelCm]) of each other set
     * @return null when the set has no usable travel, or when fewer than `pltTravelCheckMinOtherSets` other sets have one
     */
    fun check(
        setRepTravelsCm: List<Double>,
        otherSetsTravelCm: List<Double>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateTravelVerdict? {
        val setTravel = typicalTravelCm(setRepTravelsCm) ?: return null
        val others = otherSetsTravelCm.filter(::usable)
        if (others.size < thresholds.pltTravelCheckMinOtherSets.toInt().coerceAtLeast(1)) return null
        val usual = median(others) ?: return null
        return PlateTravelVerdict(
            setTravelCm = setTravel,
            usualTravelCm = usual,
            otherSets = others.size,
            maxDeviationFraction = thresholds.pltTravelCheckMaxDeviationPct / 100.0
        )
    }

    private fun usable(travelCm: Double): Boolean = travelCm.isFinite() && travelCm > 0.0

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }
}
