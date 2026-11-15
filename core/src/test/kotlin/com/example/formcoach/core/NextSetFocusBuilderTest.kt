package com.example.formcoach.core

import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.rules.NextSetFocusBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextSetFocusBuilderTest {

    private fun issue(id: String, severity: Int, reps: List<Int>, cue: String, title: String = id) = CoachReportIssueDto(
        id = id,
        title = title,
        severity = severity,
        source = IssueSource.VISUAL,
        confidence = 0.85,
        reps = reps,
        timestamps = emptyList(),
        whatISee = "seen",
        whyItMatters = "matters",
        correctionCue = cue,
        drill = ""
    )

    @Test
    fun `focus items are prioritized by severity, deduplicated, capped at 3, and labeled with compact rep ranges`() {
        val issues = listOf(
            issue("SQ-6", 1, listOf(2), "stand all the way up."),
            issue("SQ-2", 3, listOf(5, 6, 7, 8), "Chest up out of the hole."),
            issue("SQ-5", 1, listOf(1, 2, 3), "Control the descent."),
            issue("SQ-5", 1, listOf(4), "Control the descent."),
            issue("SQ-4", 2, listOf(1, 3), "Keep your heels down.")
        )
        val items = NextSetFocusBuilder.build(issues, nextSetFocus = "Sit deeper.", countedRepCount = 8)

        assertEquals(NextSetFocusBuilder.MAX_ITEMS, items.size)
        // Highest severity (SQ-2) first, then severity 2 (SQ-4), then the severity-1 issue affecting the most reps
        assertEquals("Chest up out of the hole.", items[0].action)
        assertEquals(1, items[0].issueIndex)
        assertTrue(items[0].context!!.startsWith("Reps 5–8"))
        assertEquals(listOf(5, 6, 7, 8), items[0].reps)
        assertEquals("Keep your heels down.", items[1].action)
        assertTrue(items[1].context!!.startsWith("Reps 1, 3"))
        assertEquals("Control the descent.", items[2].action)
        assertTrue(items[2].context!!.startsWith("Reps 1–3"))
        // AI next_set_focus is NOT appended when issue-backed actions exist (avoids redundant bullets)
        assertTrue(items.none { it.action == "Sit deeper." })
    }

    @Test
    fun `no issues falls back to next_set_focus sentences, then to a reassuring repeat item, and empty for zero reps`() {
        val fromFocus = NextSetFocusBuilder.build(
            issues = emptyList(),
            nextSetFocus = "Squeeze your glutes to finish tall. Keep the bar close to your legs! ok.",
            countedRepCount = 8
        )
        assertEquals(
            listOf("Squeeze your glutes to finish tall.", "Keep the bar close to your legs!"),
            fromFocus.map { it.action }
        )
        assertTrue(fromFocus.all { it.issueIndex == null && it.reps.isEmpty() })

        val clean = NextSetFocusBuilder.build(emptyList(), nextSetFocus = "  ", countedRepCount = 5)
        assertEquals(1, clean.size)
        assertTrue(clean.first().action.startsWith("Repeat this set"))

        assertTrue(NextSetFocusBuilder.build(emptyList(), null, countedRepCount = 0).isEmpty())
    }

    @Test
    fun `compact rep labels collapse consecutive runs and recognize every rep`() {
        assertNull(NextSetFocusBuilder.compactRepLabel(emptyList(), 5))
        assertEquals("Rep 3", NextSetFocusBuilder.compactRepLabel(listOf(3), 5))
        assertEquals("Reps 1, 2", NextSetFocusBuilder.compactRepLabel(listOf(2, 1), 5))
        assertEquals("Reps 1–3, 5", NextSetFocusBuilder.compactRepLabel(listOf(5, 1, 2, 3), 6))
        assertEquals("All reps", NextSetFocusBuilder.compactRepLabel(listOf(1, 2, 3, 4, 5), 5))
        assertEquals("Rep 1", NextSetFocusBuilder.compactRepLabel(listOf(1), 1))
    }
}
