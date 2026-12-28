package com.example.formcoach.core.trends

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

enum class EffortAdviceKind { MORE_IN_THE_TANK, HIGH_FATIGUE, VERY_HIGH_FATIGUE }

data class EffortAdvice(
    val kind: EffortAdviceKind,
    val headline: String,
    val detail: String
)

/**
 * Plain-English VBT phrasing shared by History cards, Post-Set Review, and Trends & VBT so "slowdown" always
 * means the same thing everywhere: how much slower the LAST rep was than the FASTEST rep in the set.
 */
object VbtPlainLanguage {

    /** Below this, the last rep is treated as matching the fastest rep (avoids "0% slower" noise). */
    const val NEGLIGIBLE_SLOWDOWN_PCT: Double = 1.0

    /** Logged RPE at/above which "you had more in the tank" is never suggested. */
    const val NO_MORE_IN_TANK_MIN_LOGGED_RPE: Double = 9.0

    /** Explains the per-rep speed table: every row is one rep, so its numbers are measured within that rep. */
    const val REP_TABLE_EXPLAINER: String =
        "Each row is one rep. Speed = the bar's average speed on the way up in that rep. " +
            "vs best = how much slower than your fastest rep."

    fun slowdownVsFastestSentence(summary: SetVbtAndTechniqueSummary): String {
        if (!summary.isMeasuredSpeed) return "Speed was not measured for this set."
        val pct = summary.velocityLossPctOrNull ?: if (summary.countedRepCount >= 2) summary.velocityLossPct else null
            ?: return "Single rep — no slowdown to measure."
        val firstRepIndex = summary.repBreakdown.firstOrNull()?.repIndex ?: 1
        val lastRepIndex = summary.repBreakdown.lastOrNull()?.repIndex ?: summary.countedRepCount
        return when {
            pct < NEGLIGIBLE_SLOWDOWN_PCT || summary.bestRepIndex == lastRepIndex ->
                "No slowdown — your last rep was as fast as your fastest."
            summary.bestRepIndex == firstRepIndex ->
                String.format(Locale.US, "Last rep was %.0f%% slower than your first (and fastest) rep.", pct)
            else ->
                String.format(
                    Locale.US,
                    "Last rep was %.0f%% slower than your fastest rep (Rep %d, %.2f m/s).",
                    pct,
                    summary.bestRepIndex,
                    summary.bestRepVelocityMpS
                )
        }
    }

    /**
     * Fatigue wording from the within-set slowdown only (self-normalized, so it does not depend on absolute speed
     * calibration). Zones follow Sánchez-Medina & González-Badillo 2011 / Appendix D.
     */
    fun fatigueLabel(
        lossPct: Double,
        liftType: LiftType,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): String = when {
        lossPct < thresholds.vbtLowFatigueSlowdownPct -> "Low fatigue"
        lossPct < thresholds.velocityLossWarnFractionFor(liftType) * 100.0 -> "Moderate fatigue"
        lossPct < thresholds.vbtVeryHighFatigueSlowdownPct -> "High fatigue"
        else -> "Very high fatigue"
    }

    fun addWeightRangeText(units: LoadUnits, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): String {
        val minKg = thresholds.vbtAddWeightMinKg
        val maxKg = thresholds.vbtAddWeightMaxKg
        return if (units == LoadUnits.LB) {
            fun toLb5(kg: Double) = max(5.0, round(kg / 0.45359237 / 5.0) * 5.0)
            String.format(Locale.US, "%.0f–%.0f lb", toLb5(minKg), toLb5(maxKg))
        } else {
            fun fmt(v: Double) = if (v % 1.0 == 0.0) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.1f", v)
            "${fmt(minKg)}–${fmt(maxKg)} kg"
        }
    }

    /**
     * One actionable effort line for the review page and Trends:
     * - big slowdown -> high fatigue warning (per-lift DL-13 / SQ-10 / BP-10 / OP-7 fraction)
     * - very big slowdown -> close to your limit
     * - fast throughout -> you likely had more in the tank (suppressed if the lifter rated the set RPE 9+)
     * Returns null for normal working-set slowdowns and single reps (no noise).
     */
    fun effortAdvice(
        summary: SetVbtAndTechniqueSummary,
        displayUnits: LoadUnits,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        userRpe: Double? = summary.userRpe
    ): EffortAdvice? {
        if (!summary.isMeasuredSpeed || summary.isTempo || summary.countedRepCount < 2) return null
        val loss = summary.velocityLossPctOrNull ?: return null
        val warnPct = thresholds.velocityLossWarnFractionFor(summary.liftType) * 100.0
        return when {
            loss >= thresholds.vbtVeryHighFatigueSlowdownPct -> EffortAdvice(
                kind = EffortAdviceKind.VERY_HIGH_FATIGUE,
                headline = String.format(Locale.US, "Large slowdown (%.0f%%)", loss),
                detail = "Consider resting 3–5 min before your next set, and staying at the same weight or lighter."
            )
            loss >= warnPct -> EffortAdvice(
                kind = EffortAdviceKind.HIGH_FATIGUE,
                headline = String.format(Locale.US, "Noticeable slowdown (%.0f%%)", loss),
                detail = "Consider resting a bit longer (3–4 min) before your next set."
            )
            loss < thresholds.vbtLowFatigueSlowdownPct &&
                summary.mvtReserveMpS > thresholds.vbtMoreInTankMinReserveMpS &&
                (userRpe == null || userRpe < NO_MORE_IN_TANK_MIN_LOGGED_RPE) -> EffortAdvice(
                kind = EffortAdviceKind.MORE_IN_THE_TANK,
                headline = String.format(Locale.US, "Bar speed stayed fast (%.0f%% slowdown) — you likely had more in the tank", loss),
                detail = "If you want, add ${addWeightRangeText(displayUnits, thresholds)} next set."
            )
            else -> null
        }
    }
}
