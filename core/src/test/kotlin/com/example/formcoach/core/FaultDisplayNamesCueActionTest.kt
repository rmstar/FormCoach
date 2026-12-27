package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.rules.FaultDisplayNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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

        val legacyMidfoot = FaultDisplayNames.sanitizeUserText("Primary focus: Bar over midfoot.")
        assertEquals("Primary focus: Center the bar over the middle of your foot.", legacyMidfoot)
        assertFalse(legacyMidfoot.contains("roll", ignoreCase = true))
    }

    @Test
    fun `M_CUE4 DL-1 Option A and OP-3 directional cues obey CUE-8 limits, are pre-cached, and stay aligned`() {
        val cached = CueLibrary.allCacheablePhrases().toSet()
        val liveCues = listOf(CueLibrary.DL1_TOO_FAR_FORWARD_LIVE_CUE, CueLibrary.DL1_TOO_FAR_BACK_LIVE_CUE)
        val betweenCues = listOf(
            CueLibrary.DL1_TOO_FAR_FORWARD_BETWEEN_REP_CUE,
            CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE,
            CueLibrary.OP3_BENT_ELBOWS_BETWEEN_REP_CUE
        )
        val tips = listOf(
            CueLibrary.DL1_TOO_FAR_FORWARD_TIP,
            CueLibrary.DL1_TOO_FAR_BACK_TIP,
            CueLibrary.OP3_BENT_ELBOWS_TIP
        )
        for (c in liveCues) {
            assertTrue("Missing live cue from cache: $c", c in cached)
            assertTrue("Live cue exceeds 6 words: $c", CueLibrary.countWords(c) <= 6)
            assertFalse(FaultDisplayNames.isSymptomOnlyCue(c, "DL-1"))
        }
        for (c in betweenCues) {
            assertTrue("Missing between-rep cue from cache: $c", c in cached)
            assertTrue("Between-rep cue exceeds 12 words: $c", CueLibrary.countWords(c) <= 12)
            assertFalse(FaultDisplayNames.isSymptomOnlyCue(c))
        }
        for (t in tips) {
            assertTrue("Missing tip from cache: $t", t in cached)
            assertTrue("Tip exceeds 25 words: $t", CueLibrary.countWords(t) <= 25)
        }

        // DL-1 negative (too far back) -> forward cue, never back or closer to shins
        assertEquals("Bar started too far back (behind mid-foot)", FaultDisplayNames.directionalTitleFor("DL-1", -5.03))
        assertEquals("Bar started too far back (behind mid-foot)", FaultDisplayNames.shortLabelForFaultId("DL-1", -5.03))
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_LIVE_CUE, CueLibrary.spokenLiveCueFor("dl-1", -5.03))
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE, CueLibrary.spokenBetweenRepCueFor("DL-1", -5.03))
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE, FaultDisplayNames.directionalCueFor("DL-1", -5.03, null))
        assertEquals(CueLibrary.DL1_TOO_FAR_BACK_TIP, CueLibrary.spokenTipFor("DL-1", -5.03))
        assertTrue(FaultDisplayNames.plainEnglishObservation("DL-1", -5.03, listOf(3)).contains("behind mid-foot"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("DL-1", -5.03).greenHowToFix.contains("forward"))

        // DL-1 positive (too far forward) -> back cue
        assertEquals("Bar started too far forward (over your toes)", FaultDisplayNames.directionalTitleFor("DL-1", +6.5))
        assertEquals("Bar started too far forward (over your toes)", FaultDisplayNames.shortLabelForFaultId("DL-1", +6.5))
        assertEquals(CueLibrary.DL1_TOO_FAR_FORWARD_LIVE_CUE, CueLibrary.spokenLiveCueFor("DL-1", +6.5))
        assertEquals(CueLibrary.DL1_TOO_FAR_FORWARD_BETWEEN_REP_CUE, CueLibrary.spokenBetweenRepCueFor("DL-1", +6.5))
        assertEquals(CueLibrary.DL1_TOO_FAR_FORWARD_BETWEEN_REP_CUE, FaultDisplayNames.directionalCueFor("DL-1", +6.5, null))
        assertEquals(CueLibrary.DL1_TOO_FAR_FORWARD_TIP, CueLibrary.spokenTipFor("DL-1", +6.5))
        assertTrue(FaultDisplayNames.plainEnglishObservation("DL-1", +6.5, listOf(1)).contains("over your toes"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("DL-1", +6.5).greenHowToFix.contains("back"))

        // DL-1 neutral / mixed / zero / NaN preserves valid AI text and avoids guessing a direction
        for (neutral in listOf(null, 0.0, Double.NaN)) {
            assertEquals("Bar wasn't centered over your mid-foot", FaultDisplayNames.directionalTitleFor("DL-1", neutral))
            assertEquals("Center the bar over the middle of your foot.", FaultDisplayNames.directionalCueFor("DL-1", neutral, null))
            assertEquals("Center bar over mid-foot.", CueLibrary.spokenLiveCueFor("DL-1", neutral))
            assertEquals("Center the bar over the middle of your foot.", CueLibrary.spokenBetweenRepCueFor("DL-1", neutral))
            assertNull(CueLibrary.directionalLiveCueFor("DL-1", neutral))
            assertNull(CueLibrary.directionalTipFor("DL-1", neutral))
        }
        assertEquals(
            "Bar started behind midfoot",
            FaultDisplayNames.directionalTitleFor("DL-1", null, "Bar started behind midfoot")
        )
        assertEquals(
            "Bar wasn't centered over your mid-foot",
            FaultDisplayNames.directionalTitleFor("DL-1", null, "Bar over midfoot")
        )
        assertEquals(
            "Roll the bar slightly forward over your shoelaces.",
            FaultDisplayNames.directionalCueFor("DL-1", null, "Roll the bar slightly forward over your shoelaces.")
        )
        assertTrue(FaultDisplayNames.plainEnglishObservation("DL-1", null, listOf(1, 2)).contains("wasn't centered"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("DL-1", null).greenHowToFix.contains("Center"))

        // OP-3 bent elbows (>= 60 deg) vs forward bar (< 60 cm) vs neutral
        assertEquals("Elbows stopped short of full lockout", FaultDisplayNames.shortLabelForFaultId("OP-3", 150.0))
        assertEquals(CueLibrary.OP3_BENT_ELBOWS_BETWEEN_REP_CUE, CueLibrary.spokenBetweenRepCueFor("OP-3", 150.0))
        assertEquals(CueLibrary.OP3_BENT_ELBOWS_BETWEEN_REP_CUE, FaultDisplayNames.directionalCueFor("OP-3", 150.0, null))
        assertEquals(CueLibrary.OP3_BENT_ELBOWS_TIP, CueLibrary.spokenTipFor("OP-3", 150.0))

        assertEquals("Bar finished forward of your shoulders", FaultDisplayNames.directionalTitleFor("OP-3", 7.5))
        assertEquals("Bar finished forward of your shoulders", FaultDisplayNames.shortLabelForFaultId("OP-3", 7.5))
        assertTrue(CueLibrary.spokenBetweenRepCueFor("OP-3", 7.5)!!.contains("head through", ignoreCase = true))
        assertTrue(FaultDisplayNames.directionalCueFor("OP-3", 7.5, null).contains("head gently through"))
        assertTrue(FaultDisplayNames.plainEnglishObservation("OP-3", 7.5, listOf(1)).contains("in front of your shoulders"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-3", 7.5).greenHowToFix.contains("head gently through"))

        assertEquals("Overhead lockout was incomplete or forward", FaultDisplayNames.directionalTitleFor("OP-3", null))
        assertEquals(
            "Press all the way up and stack the bar over your ears.",
            FaultDisplayNames.directionalCueFor("OP-3", null, null)
        )
        assertEquals(
            "Lock both elbows out completely overhead.",
            FaultDisplayNames.directionalCueFor("OP-3", null, "Lock both elbows out completely overhead.")
        )
        assertTrue(FaultDisplayNames.plainEnglishObservation("OP-3", null, listOf(1)).contains("incomplete or slightly forward"))
        assertTrue(FaultDisplayNames.visualCoachingGuideFor("OP-3", null).redWhatHappened.contains("elbows stopped short"))

        // Consensus helper separates mixed OP-3 modes (cm vs deg)
        assertNull(FaultDisplayNames.consensusMeasuredValueForFault("OP-3", listOf(8.0, 150.0)))
        assertEquals(9.5, FaultDisplayNames.consensusMeasuredValueForFault("OP-3", listOf(7.0, 9.5, null))!!, 1e-9)
        assertEquals(158.0, FaultDisplayNames.consensusMeasuredValueForFault("OP-3", listOf(148.0, 158.0))!!, 1e-9)
        assertNull(FaultDisplayNames.consensusMeasuredValueForFault("DL-1", listOf(-5.5, +6.2)))
        assertEquals(-6.2, FaultDisplayNames.consensusMeasuredValueForFault("DL-1", listOf(-5.1, -6.2))!!, 1e-9)
    }

    @Test
    fun `M_CUE4 accuracy and plain-English polish cover SQ-1, DL-2, BP-8, whyItMatters, and remove jargon`() {
        assertEquals("Sit deeper — hip crease to knee level.", CueLibrary.entryFor("SQ-1")!!.betweenRepCue)
        assertEquals("Sit deeper until your hip crease reaches knee level.", FaultDisplayNames.directionalCueFor("SQ-1", null, null))
        assertTrue(CueLibrary.entryFor("DL-2")!!.tip!!.contains("shoulder blades"))
        assertTrue(FaultDisplayNames.directionalCueFor("DL-2", null, null).contains("shoulder blades"))
        assertFalse(FaultDisplayNames.titleFor("BP-8").contains("elbow flare", ignoreCase = true))
        assertEquals("Chest up out of the bottom.", CueLibrary.entryFor("SQ-2")!!.betweenRepCue)

        val bannedJargon = listOf("knurl", "sternum", "front delt", "out of the hole", "out of hole", "ssb pad", "caudal", "cranial")
        val genericWhy = FaultDisplayNames.whyItMattersFor("OTHER")
        for (faultId in allCatalogFaultIds) {
            val why = FaultDisplayNames.whyItMattersFor(faultId)
            assertNotEquals("Expected dedicated whyItMatters for $faultId", genericWhy, why)
            val entry = CueLibrary.entryFor(faultId)
            if (entry?.tip != null) {
                assertNotEquals("whyItMatters for $faultId must explain why, not duplicate tip", entry.tip, why)
            }
            val guide = FaultDisplayNames.visualCoachingGuideFor(faultId, measuredValue = 4.0)
            val texts = listOfNotNull(
                FaultDisplayNames.titleFor(faultId),
                FaultDisplayNames.directionalCueFor(faultId, null, null),
                FaultDisplayNames.plainEnglishObservation(faultId, 4.0, listOf(1)),
                guide.phaseTitle,
                guide.redWhatHappened,
                guide.greenHowToFix,
                why,
                entry?.liveCue,
                entry?.betweenRepCue,
                entry?.tip
            )
            for (text in texts) {
                val lower = text.lowercase()
                for (jargon in bannedJargon) {
                    assertFalse("Found jargon '$jargon' in $faultId text: '$text'", lower.contains(jargon))
                }
            }
        }
        assertTrue(FaultDisplayNames.whyItMattersFor("DL-1", -5.03).contains("behind mid-foot"))
        assertTrue(FaultDisplayNames.whyItMattersFor("DL-1", +6.5).contains("forward of mid-foot"))
        assertTrue(FaultDisplayNames.whyItMattersFor("OP-3", 150.0).contains("bent elbows"))
        assertTrue(FaultDisplayNames.whyItMattersFor("OP-3", 7.0).contains("forward of your shoulders"))
    }

    @Test
    fun `positiveHighlightsForSet skips checks marked not measured across all lifts`() {
        val dl = FaultDisplayNames.positiveHighlightsForSet(
            LiftType.DEADLIFT, 3, emptySet(), setOf("DL-7", "DL-9", "DL-10", "DL-6")
        )
        assertTrue(dl.none { it.contains("chest and hips") || it.contains("tall") || it.contains("arms long") })

        val sq = FaultDisplayNames.positiveHighlightsForSet(
            LiftType.BACK_SQUAT, 3, emptySet(), setOf("SQ-1", "SQ-2", "SQ-4")
        )
        assertEquals(listOf("Completed all 3 reps with consistent range of motion and steady effort."), sq)

        val bp = FaultDisplayNames.positiveHighlightsForSet(
            LiftType.BENCH_PRESS, 3, emptySet(), setOf("BP-4", "BP-5", "BP-7")
        )
        assertEquals(listOf("Completed all 3 reps with consistent range of motion and steady effort."), bp)

        val op = FaultDisplayNames.positiveHighlightsForSet(
            LiftType.OVERHEAD_PRESS, 3, emptySet(), setOf("OP-1", "OP-3", "OP-5")
        )
        assertEquals(listOf("Completed all 3 reps with consistent range of motion and steady effort."), op)
    }
}
