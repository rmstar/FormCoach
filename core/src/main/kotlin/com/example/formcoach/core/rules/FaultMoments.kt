package com.example.formcoach.core.rules

import com.example.formcoach.core.state.RepPhase

/**
 * The single "moment of the fault" used by the Video tab (jump + auto-pause + scrub markers) and by the
 * frame-synced annotations. Rules that measure at a specific instant store it on [DetectedFault.momentTimestampMs];
 * everything else falls back to a phase-appropriate instant inside the fault's own window.
 */
object FaultMoments {

    private val CATALOG_UNITS: Map<String, String> = mapOf(
        "DL-1" to "cm", "DL-2" to "cm", "DL-3" to "cm", "DL-4" to "deg", "DL-5" to "deg", "DL-6" to "deg",
        "DL-8" to "cm", "DL-9" to "deg", "DL-10" to "deg", "DL-11" to "deg",
        "SQ-1" to "cm", "SQ-3" to "cm", "SQ-5" to "s", "SQ-6" to "deg", "SQ-7" to "cm",
        "OP-1" to "deg", "OP-2" to "cm", "OP-3" to "deg", "OP-5" to "deg"
    )

    fun momentFor(fault: DetectedFault): Long =
        fault.momentTimestampMs ?: defaultMoment(fault.phase, fault.startTimestampMs, fault.endTimestampMs)

    /** Setup faults are judged at the end of the setup (just before the pull); others at the middle of their window. */
    fun defaultMoment(phase: RepPhase, startMs: Long, endMs: Long): Long {
        val lo = minOf(startMs, endMs)
        val hi = maxOf(startMs, endMs)
        return if (phase == RepPhase.SETUP) hi else lo + (hi - lo) / 2
    }

    fun metricUnitFor(faultId: String, stored: String?): String? = stored ?: CATALOG_UNITS[faultId.uppercase()]
}
