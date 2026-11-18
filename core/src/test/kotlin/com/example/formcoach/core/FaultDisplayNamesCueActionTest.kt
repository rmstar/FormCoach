package com.example.formcoach.core

import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.rules.FaultDisplayNames
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CUE-8: Verifies that every catalog fault resolves to an imperative action cue telling the lifter
 * what to do (never a symptom-only fault description like "Bar drifted away from your legs"),
 * and that spoken cue word counts obey PRD Section 8 limits.
 */
class FaultDisplayNamesCueActionTest {

    private val allCatalogFaultIds = listOf(
        "DL-1", "DL-2", "DL-3", "DL-4", "DL-5", "DL-6", "DL-7", "DL-8", "DL-9", "DL-10", "DL-11", "DL-12", "DL-13",
        "SQ-1", "SQ-2", "SQ-3", "SQ-4", "SQ-5", "SQ-6", "SQ-7", "SQ-8", "SQ-9", "SQ-10", "SQ-11", "SQ-12",
        "BP-1", "BP-2", "BP-3", "BP-4", "BP-5", "BP-6", "BP-7", "BP-8", "BP-9", "BP-10", "BP-ECC",
        "OP-1", "OP-2", "OP-3", "OP-4", "OP-5", "OP-6", "OP-7", "OP-8", "OP-ECC"
    )

    @Test
    fun `every catalog fault has a dedicated non-generic imperative action cue`() {
        val genericFallback = "Stay braced and balanced through the middle of your foot."
        for (faultId in allCatalogFaultIds) {
            val cue = FaultDisplayNames.directionalCueFor(faultId, measuredValue = null, fallbackCue = null)
            assertTrue("Expected non-blank cue for $faultId", cue.isNotBlank())
            assertFalse("Fault $faultId fell through to generic fallback cue", cue == genericFallback)
            assertFalse(
                "Fault $faultId cue '$cue' must tell the lifter what to do, not what went wrong",
                FaultDisplayNames.isSymptomOnlyCue(cue, faultId)
            )
        }
    }

    @Test
    fun `passing a fault title or symptom-only text as fallbackCue never overrides the action cue`() {
        for (faultId in allCatalogFaultIds) {
            val title = FaultDisplayNames.titleFor(faultId)
            val cueWithTitleFallback = FaultDisplayNames.directionalCueFor(faultId, null, title)
            assertFalse(
                "Fault $faultId returned fault title '$cueWithTitleFallback' as cue",
                cueWithTitleFallback.equals(title, ignoreCase = true)
            )
            assertFalse(
                "Fault $faultId returned symptom-only cue '$cueWithTitleFallback'",
                FaultDisplayNames.isSymptomOnlyCue(cueWithTitleFallback, faultId)
            )
        }
        val dl8 = FaultDisplayNames.directionalCueFor("DL-8", null, "Bar drifted away from legs")
        assertTrue("Expected DL-8 cue to instruct keeping bar close, got '$dl8'", dl8.contains("Keep the bar close", ignoreCase = true))
    }

    @Test
    fun `custom imperative AI cues are preserved while legacy symptom cues are replaced`() {
        val customAiCue = "Squeeze your lats hard and drag the bar up your thighs."
        assertTrue(
            FaultDisplayNames.directionalCueFor("DL-8", null, customAiCue) == customAiCue
        )
        val legacy = FaultDisplayNames.directionalCueFor("DL-7", null, "Hips shot up early — push the floor away.")
        assertTrue(legacy.startsWith("Push the floor away"))
    }

    @Test
    fun `all spoken CueLibrary entries are action-oriented and obey CUE-8 word limits`() {
        for (entry in CueLibrary.ENTRIES) {
            entry.liveCue?.let { live ->
                val wc = CueLibrary.countWords(live)
                assertTrue("${entry.faultId} liveCue '$live' exceeds 6 words ($wc)", wc <= 6)
                assertFalse(
                    "${entry.faultId} liveCue '$live' must be action-oriented",
                    FaultDisplayNames.isSymptomOnlyCue(live, entry.faultId)
                )
            }
            entry.betweenRepCue?.let { between ->
                val wc = CueLibrary.countWords(between)
                assertTrue("${entry.faultId} betweenRepCue '$between' exceeds 12 words ($wc)", wc <= 12)
                assertFalse(
                    "${entry.faultId} betweenRepCue '$between' must be action-oriented",
                    FaultDisplayNames.isSymptomOnlyCue(between, entry.faultId)
                )
            }
        }
    }

    @Test
    fun `sanitizeUserText upgrades legacy Next-set cue label to Correction cue`() {
        val sanitized = FaultDisplayNames.sanitizeUserText(
            "Completed 5 deadlift reps with solid effort. Next set cue: Keep the bar close to your legs."
        )
        assertTrue(sanitized.contains("Correction cue:"))
        assertFalse(sanitized.contains("Next set cue:", ignoreCase = true))

        val hyphenated = FaultDisplayNames.sanitizeUserText("Next-set cue: Push the floor away.")
        assertTrue(hyphenated.startsWith("Correction cue:"))
    }
}
