package com.example.formcoach.core.trends

import com.example.formcoach.core.config.LoadUnits
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * M_UX2 (ADR 22, NFR-10):
 * Unit-independent canonical physical-mass bucketing in kilograms. Switching display units (`lb ↔ kg`)
 * changes formatted labels only and never splits or merges comparison groups.
 */
object LoadBucket {
    const val LB_TO_KG: Double = 0.45359237
    const val DEFAULT_STEP_KG: Double = 0.5

    fun toKg(load: Double, units: LoadUnits): Double =
        if (units == LoadUnits.KG) load else load * LB_TO_KG

    fun fromKg(kg: Double, units: LoadUnits): Double =
        if (units == LoadUnits.KG) kg else kg / LB_TO_KG

    /** Stable integer bucket key computed strictly in canonical kg, independent of display unit. */
    fun key(load: Double, units: LoadUnits, stepKg: Double = DEFAULT_STEP_KG): Long {
        val safeStep = if (stepKg.isFinite() && stepKg > 0.0) stepKg else DEFAULT_STEP_KG
        return round(toKg(load, units) / safeStep).toLong()
    }

    fun canonicalKg(bucketKey: Long, stepKg: Double = DEFAULT_STEP_KG): Double {
        val safeStep = if (stepKg.isFinite() && stepKg > 0.0) stepKg else DEFAULT_STEP_KG
        return bucketKey * safeStep
    }

    /**
     * Picks a clean display load for a canonical bucket: prefers the most recent member recorded in
     * [displayUnits] so `315 lb` renders as `315` rather than `315.26`, otherwise converts the bucket's
     * representative mass (rounded to 0.5 increments).
     */
    fun displayLoad(
        membersChrono: List<Pair<Double, LoadUnits>>,
        displayUnits: LoadUnits,
        bucketKey: Long,
        stepKg: Double = DEFAULT_STEP_KG
    ): Double {
        val matchingUnit = membersChrono.lastOrNull { it.second == displayUnits }
        if (matchingUnit != null) return matchingUnit.first
        val latest = membersChrono.lastOrNull()
        val rawKg = if (latest != null) toKg(latest.first, latest.second) else canonicalKg(bucketKey, stepKg)
        val converted = fromKg(rawKg, displayUnits)
        return round(converted * 2.0) / 2.0
    }

    fun formatLoad(load: Double, units: LoadUnits): String {
        val rounded = round(load)
        val num = if (abs(load - rounded) < 1e-6) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", load).trimEnd('0').trimEnd('.')
        }
        return "$num ${units.symbol}"
    }
}
