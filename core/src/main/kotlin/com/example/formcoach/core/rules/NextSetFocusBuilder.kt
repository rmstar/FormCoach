package com.example.formcoach.core.rules

import com.example.formcoach.core.gemini.CoachReportIssueDto
import kotlinx.serialization.Serializable

/**
 * One plain-English action item for the Post-Set Review "Focus For Next Set" card.
 * [action] is the imperative cue the lifter should think about; [context] says which reps / what was seen.
 */
@Serializable
data class NextSetFocusItem(
    val action: String,
    val context: String?,
    val reps: List<Int>,
    val issueIndex: Int?
)

/**
 * Builds the short, prioritized "Focus For Next Set" list shown right under "What You Did Well":
 * 1. One item per coaching issue (highest severity first, then most reps affected), using the catalog cue so
 *    wording matches live voice cues (CUE-7: never invents new biomechanics), deduplicated, capped at [MAX_ITEMS].
 * 2. When the debrief raised no issues, the AI's `next_set_focus` text is split into short bullet sentences.
 * 3. A clean set with no guidance still gets one reassuring "repeat this" item.
 */
object NextSetFocusBuilder {

    const val MAX_ITEMS: Int = 3
    private const val MIN_SENTENCE_CHARS: Int = 8

    fun build(
        issues: List<CoachReportIssueDto>,
        nextSetFocus: String?,
        countedRepCount: Int,
        measuredValuesByFaultId: Map<String, Double?> = emptyMap()
    ): List<NextSetFocusItem> {
        val items = mutableListOf<NextSetFocusItem>()
        val seenActions = mutableSetOf<String>()

        val prioritized = issues.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<CoachReportIssueDto>> { it.value.severity }
                    .thenByDescending { it.value.reps.size }
                    .thenBy { it.index }
            )
        for ((idx, issue) in prioritized) {
            if (items.size >= MAX_ITEMS) break
            val measured = if (issue.source == com.example.formcoach.core.gemini.IssueSource.MEASURED ||
                issue.source == com.example.formcoach.core.gemini.IssueSource.BOTH
            ) {
                measuredValuesByFaultId[issue.id.trim().uppercase()]
            } else {
                null
            }
            val action = cleanSentence(
                FaultDisplayNames.directionalCueFor(issue.id, measuredValue = measured, fallbackCue = issue.correctionCue)
            )
            if (action.isBlank()) continue
            val key = normalizeKey(action)
            if (!seenActions.add(key)) continue
            val title = FaultDisplayNames.directionalTitleFor(issue.id, measuredValue = measured, fallbackTitle = issue.title)
            val repsLabel = compactRepLabel(issue.reps, countedRepCount)
            val context = listOfNotNull(repsLabel, title.takeIf { it.isNotBlank() }).joinToString(" • ").ifBlank { null }
            items += NextSetFocusItem(
                action = action,
                context = context,
                reps = issue.reps.distinct().sorted(),
                issueIndex = idx
            )
        }

        if (items.isEmpty() && !nextSetFocus.isNullOrBlank()) {
            val sentences = FaultDisplayNames.sanitizeUserText(nextSetFocus)
                .split(Regex("""(?<=[.!?])\s+"""))
                .map { cleanSentence(it) }
                .filter { it.length >= MIN_SENTENCE_CHARS }
            for (s in sentences) {
                if (items.size >= MAX_ITEMS) break
                if (seenActions.add(normalizeKey(s))) {
                    items += NextSetFocusItem(action = s, context = null, reps = emptyList(), issueIndex = null)
                }
            }
        }

        if (items.isEmpty() && countedRepCount > 0) {
            items += NextSetFocusItem(
                action = "Repeat this set's setup and tempo — no form fixes needed.",
                context = null,
                reps = emptyList(),
                issueIndex = null
            )
        }
        return items
    }

    /** "Rep 3", "Reps 1–3, 5", or "All reps" when every counted rep is affected. */
    fun compactRepLabel(reps: List<Int>, countedRepCount: Int): String? {
        val sorted = reps.distinct().sorted()
        if (sorted.isEmpty()) return null
        if (countedRepCount > 1 && sorted.size >= countedRepCount && sorted.first() == 1 && sorted.last() == countedRepCount) {
            return "All reps"
        }
        if (sorted.size == 1) return "Rep ${sorted.first()}"
        val runs = mutableListOf<String>()
        var runStart = sorted.first()
        var prev = runStart
        for (r in sorted.drop(1) + Int.MIN_VALUE) {
            if (r == prev + 1) {
                prev = r
                continue
            }
            runs += if (prev - runStart >= 2) "$runStart–$prev" else if (prev == runStart) "$runStart" else "$runStart, $prev"
            runStart = r
            prev = r
        }
        return "Reps ${runs.joinToString(", ")}"
    }

    private fun cleanSentence(raw: String): String {
        val trimmed = raw.trim().trim('"', '“', '”', '\'').trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private fun normalizeKey(s: String): String =
        s.lowercase().replace(Regex("""[^a-z0-9 ]"""), "").replace(Regex("""\s+"""), " ").trim()
}
