package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.state.PhaseTimestamps

/** Minimal rep metadata needed to pair two reps at matching lift phases (`M_UX4`, ADR 23). */
data class PhaseComparisonRepInput(
    val repIndex: Int,
    val counted: Boolean,
    val isReference: Boolean,
    val meanVelocityMpS: Double,
    val phases: PhaseTimestamps?
)

/** One phase-aligned pair of raw (`t_rec`) and clip-relative (`trimmedStartMs`) timestamps. */
data class RepPhasePair(
    val key: String,
    val label: String,
    val targetRawMs: Long,
    val comparisonRawMs: Long,
    val targetClipMs: Long,
    val comparisonClipMs: Long
)

/** Side-by-side phase-comparison plan comparing [targetRepIndex] with [comparisonRepIndex]. */
data class RepPhaseComparisonPlan(
    val targetRepIndex: Int,
    val comparisonRepIndex: Int,
    val comparisonIsReference: Boolean,
    val pairs: List<RepPhasePair>
)

/**
 * Pure-Kotlin selector (`M_UX4`, ADR 23, TEST-4) mapping two counted reps' `t_rec` phase timestamps
 * (`REC-4`) to clip-relative `OPTION_CLOSEST` still timestamps. Returns `null` on single-rep sets
 * or when valid phase timestamps are missing so callers omit `Compare with rep K`.
 */
object RepPhaseComparisonSelector {

    private val SETUP_FAULT_IDS = setOf("DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "OP-4", "OP-6", "BP-2", "BP-6")
    private val LOCKOUT_FAULT_IDS = setOf("DL-9", "DL-10", "SQ-6", "BP-7", "OP-1", "OP-3")

    fun select(
        liftType: LiftType,
        reps: List<PhaseComparisonRepInput>,
        targetRepIndex: Int? = null,
        trimmedStartMs: Long = 0L
    ): RepPhaseComparisonPlan? {
        val usable = reps
            .filter { it.counted && it.phases != null && isValidPhases(it.phases) }
            .sortedBy { it.repIndex }
        if (usable.size < 2) return null

        val target = targetRepIndex?.let { idx -> usable.firstOrNull { it.repIndex == idx } } ?: usable.last()
        val others = usable.filter { it.repIndex != target.repIndex }
        val comparison = others.firstOrNull { it.isReference }
            ?: others.maxWithOrNull(
                compareBy<PhaseComparisonRepInput> {
                    if (it.meanVelocityMpS.isFinite()) it.meanVelocityMpS else Double.NEGATIVE_INFINITY
                }.thenByDescending { it.repIndex }
            )
            ?: return null

        val tp = target.phases ?: return null
        val cp = comparison.phases ?: return null
        val trimStart = trimmedStartMs.coerceAtLeast(0L)

        fun pair(key: String, label: String, tRaw: Long, cRaw: Long): RepPhasePair = RepPhasePair(
            key = key,
            label = label,
            targetRawMs = tRaw,
            comparisonRawMs = cRaw,
            targetClipMs = (tRaw - trimStart).coerceAtLeast(0L),
            comparisonClipMs = (cRaw - trimStart).coerceAtLeast(0L)
        )

        val pairs = when {
            liftType == LiftType.BACK_SQUAT || liftType == LiftType.BENCH_PRESS || (tp.bottomMs != null && cp.bottomMs != null) -> listOf(
                pair("setup", "Setup", tp.repStartMs, cp.repStartMs),
                pair("bottom", "Bottom", tp.bottomMs ?: tp.midPointMs, cp.bottomMs ?: cp.midPointMs),
                pair("lockout", "Lockout", tp.lockoutMs, cp.lockoutMs)
            )
            liftType == LiftType.DEADLIFT -> listOf(
                pair("setup", "Setup", tp.concentricStartMs.takeIf { it > 0L } ?: tp.repStartMs, cp.concentricStartMs.takeIf { it > 0L } ?: cp.repStartMs),
                pair("knee", "Knee", tp.midPointMs, cp.midPointMs),
                pair("lockout", "Lockout", tp.lockoutMs, cp.lockoutMs)
            )
            else -> listOf(
                pair("setup", "Setup", tp.concentricStartMs.takeIf { it > 0L } ?: tp.repStartMs, cp.concentricStartMs.takeIf { it > 0L } ?: cp.repStartMs),
                pair("mid", "Mid", tp.midPointMs, cp.midPointMs),
                pair("lockout", "Lockout", tp.lockoutMs, cp.lockoutMs)
            )
        }

        return RepPhaseComparisonPlan(
            targetRepIndex = target.repIndex,
            comparisonRepIndex = comparison.repIndex,
            comparisonIsReference = comparison.isReference,
            pairs = pairs
        )
    }

    fun defaultPhaseKey(faultId: String?, pairs: List<RepPhasePair>): String {
        if (pairs.isEmpty()) return ""
        val norm = faultId?.trim()?.uppercase().orEmpty()
        val preferred = when {
            norm in SETUP_FAULT_IDS -> "setup"
            norm in LOCKOUT_FAULT_IDS -> "lockout"
            else -> pairs.getOrNull(1)?.key ?: pairs.first().key
        }
        return pairs.firstOrNull { it.key == preferred }?.key ?: pairs.first().key
    }

    private fun isValidPhases(p: PhaseTimestamps): Boolean =
        p.repStartMs >= 0L && p.repEndMs > p.repStartMs && p.lockoutMs >= 0L && p.midPointMs >= 0L
}
