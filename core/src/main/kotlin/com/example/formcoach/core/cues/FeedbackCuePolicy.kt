package com.example.formcoach.core.cues

import com.example.formcoach.core.config.ThresholdConfig

/** CUE-12 (M_FB1): Single persisted thumbs-up/down feedback record joined with its set's lift and report timestamp. */
data class IssueFeedbackRecord(
    val lift: String,
    val faultId: String,
    val isThumbsDown: Boolean,
    val createdAtMs: Long
)

/** CUE-12 (M_FB1): A currently muted spoken cue shown in Settings with an Unmute action. */
data class MutedCueEntry(
    val lift: String,
    val faultId: String,
    val recentDownCount: Int
)

/** CUE-12 (M_FB1): Adaptive cue muting & AI deprioritization state for a single lift. */
data class MutedCueState(
    val mutedFaultIds: Set<String> = emptySet(),
    val recentDownCounts: Map<String, Int> = emptyMap()
)

/**
 * CUE-12 / GEM-11 (M_FB1): Computes which spoken cues to mute and which fault IDs to deprioritize in the
 * post-set AI debrief prompt from the lifter's recent per-issue thumbs-down ratings.
 *
 * Raw feedback rows are never deleted on unmute; callers store an unmute timestamp per `(lift, faultId)` in
 * DataStore so future training data stays intact while the lifter can restore any cue immediately.
 * A newer thumbs-up on the same `(lift, faultId)` clears older thumbs-down ratings.
 */
object FeedbackCuePolicy {
    const val SUPPRESSED_REASON = "muted_by_user_feedback"
    const val OVERALL_REPORT_ID = "OVERALL_REPORT"
    private const val MS_PER_DAY = 86_400_000.0

    fun unmuteKey(lift: String, faultId: String): String = "$lift:$faultId"

    fun evaluateForLift(
        lift: String,
        records: List<IssueFeedbackRecord>,
        nowMs: Long,
        unmutedAtMs: Map<String, Long> = emptyMap(),
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): MutedCueState {
        val lookbackDays = thresholds.cueMuteLookbackDays
        if (!lookbackDays.isFinite() || lookbackDays <= 0.0) return MutedCueState()
        val windowStartMs = nowMs - (lookbackDays * MS_PER_DAY).toLong()
        val grouped = LinkedHashMap<String, MutableList<IssueFeedbackRecord>>()
        for (r in records) {
            if (r.lift != lift) continue
            val fid = r.faultId.trim()
            if (fid.isEmpty() || fid == OVERALL_REPORT_ID) continue
            val cutoff = maxOf(windowStartMs, unmutedAtMs[unmuteKey(lift, fid)] ?: Long.MIN_VALUE)
            if (r.createdAtMs < cutoff) continue
            grouped.getOrPut(fid) { mutableListOf() }.add(r)
        }
        if (grouped.isEmpty()) return MutedCueState()
        val minDown = thresholds.cueMuteMinThumbsDown.takeIf { it.isFinite() && it >= 1.0 }?.toInt() ?: 0
        val muted = LinkedHashSet<String>()
        val counts = LinkedHashMap<String, Int>()
        for (fid in grouped.keys.sorted()) {
            val list = grouped.getValue(fid)
            val latestUpMs = list.filter { !it.isThumbsDown }.maxOfOrNull { it.createdAtMs } ?: Long.MIN_VALUE
            val downs = list.count { it.isThumbsDown && it.createdAtMs > latestUpMs }
            if (downs > 0) {
                counts[fid] = downs
                if (minDown >= 1 && downs >= minDown) {
                    muted.add(fid)
                }
            }
        }
        return MutedCueState(mutedFaultIds = muted, recentDownCounts = counts)
    }

    fun allMutedEntries(
        records: List<IssueFeedbackRecord>,
        nowMs: Long,
        unmutedAtMs: Map<String, Long> = emptyMap(),
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<MutedCueEntry> {
        val lifts = records.map { it.lift }.distinct().sorted()
        val out = mutableListOf<MutedCueEntry>()
        for (lift in lifts) {
            val state = evaluateForLift(lift, records, nowMs, unmutedAtMs, thresholds)
            for (fid in state.mutedFaultIds.sorted()) {
                out += MutedCueEntry(lift = lift, faultId = fid, recentDownCount = state.recentDownCounts[fid] ?: 0)
            }
        }
        return out
    }

    /**
     * GEM-2 / CUE-12: Single compact context line appended to `GeminiDynamicPromptBuilder` only when non-empty
     * so token counts are completely unchanged when there is no recent thumbs-down feedback.
     */
    fun promptDeprioritizationLine(recentDownCounts: Map<String, Int>): String? {
        if (recentDownCounts.isEmpty()) return null
        val items = recentDownCounts.entries.sortedBy { it.key }.joinToString(", ") { "${it.key} (${it.value}x)" }
        return "Lifter feedback: recently marked these fault IDs inaccurate on this lift: $items. " +
            "Deprioritize them and report them only if clearly visible in the video."
    }
}
