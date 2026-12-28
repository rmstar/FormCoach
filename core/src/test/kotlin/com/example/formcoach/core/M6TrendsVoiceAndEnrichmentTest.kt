package com.example.formcoach.core

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PostRepEnrichmentContract
import com.example.formcoach.core.live.PostRepEnrichmentCoordinator
import com.example.formcoach.core.trends.LongitudinalTrendsCalculator
import com.example.formcoach.core.trends.TrendDateRange
import com.example.formcoach.core.trends.TrendRepInput
import com.example.formcoach.core.trends.TrendSetInput
import com.example.formcoach.core.trends.VbtFatigueZone
import com.example.formcoach.core.trends.VbtIntensityZone
import com.example.formcoach.core.voice.VoiceCommand
import com.example.formcoach.core.voice.VoiceCommandContextState
import com.example.formcoach.core.voice.VoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M6TrendsVoiceAndEnrichmentTest {

    @Test
    fun `VBT summary computes best rep, rep-2 groove, velocity loss zones, MVT reserve, grind ratio, and squat depth consistency`() {
        val thresholds = ThresholdConfig.DEFAULTS
        assertEquals(0.30, thresholds.mvtForLift(LiftType.BACK_SQUAT), 1e-6)
        assertEquals(0.18, thresholds.mvtForLift(LiftType.DEADLIFT), 1e-6)
        assertEquals(0.17, thresholds.mvtForLift(LiftType.BENCH_PRESS), 1e-6)
        assertEquals(0.20, thresholds.mvtForLift(LiftType.OVERHEAD_PRESS), 1e-6)

        val overridden = thresholds
            .withOverride("vbtMvtSquatMpS", 0.32)
            .withOverride("gem13MaxDeliveryLatencySec", 3.5)
            .withOverride("gem14MinPauseDurationSec", 2.5)
            .withOverride("nfr5MinFreeStorageGb", 1.5)
        assertEquals(0.32, overridden.vbtMvtSquatMpS, 1e-6)
        assertEquals(3.5, overridden.gem13MaxDeliveryLatencySec, 1e-6)
        assertEquals(2.5, overridden.gem14MinPauseDurationSec, 1e-6)
        assertEquals(1.5, overridden.nfr5MinFreeStorageGb, 1e-6)
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "vbtMvtSquatMpS" && it.unit == "m/s" })
        assertTrue(ThresholdConfig.DESCRIPTORS.any { it.key == "nfr5MinFreeStorageGb" && it.unit == "GB" })

        // Rep 2 grooved faster than Rep 1 (0.58 > 0.54), final rep 5 grinds at 0.34 m/s (0.04 above Squat MVT 0.30 -> 0-1 RIR)
        val squatSet = TrendSetInput(
            setId = 10L,
            sessionId = 1L,
            createdAtMs = 1_800_000_000_000L,
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            load = 140.0,
            units = LoadUnits.KG,
            reps = listOf(
                TrendRepInput(1, true, false, 0.54, 0.78, 58.0, 2.2, 1.8, 0.1, 1.1, -3.5, emptyList()),
                TrendRepInput(2, true, true, 0.58, 0.82, 59.0, 2.0, 1.9, 0.1, 1.0, -4.1, emptyList()),
                TrendRepInput(3, true, false, 0.51, 0.75, 58.5, 2.8, 1.8, 0.1, 1.2, -3.2, listOf("SQ-3" to 2)),
                TrendRepInput(4, true, false, 0.43, 0.72, 57.0, 3.6, 1.7, 0.1, 1.5, -2.5, emptyList()),
                TrendRepInput(5, true, false, 0.34, 0.68, 56.0, 5.4, 1.6, 0.1, 2.1, -0.5, listOf("SQ-1" to 3, "SQ-10" to 0))
            )
        )

        val summary = LongitudinalTrendsCalculator.summarizeSet(squatSet, thresholds)
        assertEquals(5, summary.countedRepCount)
        assertEquals(3, summary.cleanRepCount)
        assertEquals(1, summary.minorFaultRepCount)
        assertEquals(1, summary.severeFaultRepCount)
        assertEquals(0.54, summary.firstRepVelocityMpS, 1e-6)
        assertEquals(0.58, summary.bestRepVelocityMpS, 1e-6)
        assertEquals(2, summary.bestRepIndex)
        assertTrue(summary.secondRepGroovedFaster)
        assertEquals(0.34, summary.lastRepVelocityMpS, 1e-6)
        //Velocity loss = (0.58 - 0.34) / 0.58 * 100 = 41.38% -> HIGH_FATIGUE_GRIND
        assertEquals(41.38, summary.velocityLossPct, 0.1)
        // First-to-last drop = (0.54 - 0.34) / 0.54 * 100 = 37.04%
        assertEquals(37.04, summary.firstToLastDropPct, 0.1)
        assertEquals(0.75, summary.meanPeakVelocityMpS, 0.01)
        assertEquals(1.38, summary.meanConcentricSec, 0.01)
        assertEquals(2.1, summary.lastRepConcentricSec, 0.01)
        assertEquals(57.7, summary.meanRomCm, 0.05)
        assertEquals(3.0, summary.romRangeSpreadCm, 0.05)
        assertEquals(-2.0, summary.repBreakdown.last().romDeltaFromFirstCm, 0.05)
        assertEquals(37.04, summary.repBreakdown.last().velocityDropFromFirstPct, 0.1)
        assertEquals(VbtIntensityZone.STRENGTH_SPEED, summary.intensityZone)
        assertEquals(VbtFatigueZone.HIGH_FATIGUE_GRIND, summary.fatigueZone)
        assertEquals(0.04, summary.mvtReserveMpS, 1e-6)
        assertTrue(summary.estimatedRirLabel.startsWith("0–1 RIR"))
        assertEquals(2.0, summary.maxGrindRatio, 0.05) // 0.68 / 0.34 = 2.0 on Rep 5
        assertNotNull(summary.squatMeanDepthCm)
        assertNotNull(summary.squatDepthStdDevCm)
        assertEquals(-4.1, summary.squatMinDepthCm!!, 1e-6)
        assertEquals(-0.5, summary.squatMaxDepthCm!!, 1e-6)
        // Informational severity-0 SQ-10 is excluded from per-rep fault counts
        assertEquals(mapOf("SQ-3" to 1, "SQ-1" to 1), summary.faultCountsById)

        // Empty-rep set edge case & helper parsers
        val emptySummary = LongitudinalTrendsCalculator.summarizeSet(squatSet.copy(reps = emptyList()), thresholds)
        assertEquals(0, emptySummary.countedRepCount)

        val (ecc, dwell, conc) = LongitudinalTrendsCalculator.parseDurationsJson("""{"eccentricSec":1.75,"bottomDwellSec":0.35,"concentricSec":1.20}""")
        assertEquals(1.75, ecc, 1e-6)
        assertEquals(0.35, dwell, 1e-6)
        assertEquals(1.20, conc, 1e-6)
        assertEquals(Triple(0.0, 0.0, 0.0), LongitudinalTrendsCalculator.parseDurationsJson("not-json"))
        assertEquals(-3.8, LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson("""{"squatDepthRelativeToKneeCm":-3.8}""")!!, 1e-6)
        assertNull(LongitudinalTrendsCalculator.parseSquatDepthFromAnglesJson("{}"))

        // Zone boundary coverage
        assertEquals(VbtIntensityZone.SPEED, LongitudinalTrendsCalculator.classifyIntensityZone(0.82))
        assertEquals(VbtIntensityZone.HEAVY_STRENGTH, LongitudinalTrendsCalculator.classifyIntensityZone(0.40))
        assertEquals(VbtIntensityZone.MAXIMAL_GRIND, LongitudinalTrendsCalculator.classifyIntensityZone(0.24))
        assertEquals(VbtFatigueZone.POWER_LOW_FATIGUE, LongitudinalTrendsCalculator.classifyFatigueZone(8.0))
        assertEquals(VbtFatigueZone.STRENGTH_SWEET_SPOT, LongitudinalTrendsCalculator.classifyFatigueZone(16.0))
        assertEquals(VbtFatigueZone.HYPERTROPHY_VOLUME, LongitudinalTrendsCalculator.classifyFatigueZone(28.0))
        assertTrue(LongitudinalTrendsCalculator.estimateRirFromMvtReserve(0.09).startsWith("1–2"))
        assertTrue(LongitudinalTrendsCalculator.estimateRirFromMvtReserve(0.18).startsWith("2–3"))
        assertTrue(LongitudinalTrendsCalculator.estimateRirFromMvtReserve(0.35).startsWith("3+"))
    }

    @Test
    fun `LongitudinalTrendsCalculator filters by lift, date range, and cross-unit load while computing deltas and recurring faults`() {
        val nowMs = 1_800_000_000_000L
        val dayMs = 86_400_000L

        val sets = listOf(
            // 20 days ago: Deadlift 100 kg, 2 faults
            TrendSetInput(
                setId = 1L,
                sessionId = 1L,
                createdAtMs = nowMs - 20 * dayMs,
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                load = 100.0,
                units = LoadUnits.KG,
                reps = listOf(
                    TrendRepInput(1, true, true, 0.48, 0.65, 52.0, 5.8, faultIdsWithSeverities = listOf("DL-7" to 3)),
                    TrendRepInput(2, true, false, 0.44, 0.62, 52.0, 6.2, faultIdsWithSeverities = listOf("DL-7" to 3, "DL-8" to 2))
                )
            ),
            // 2 days ago: Deadlift 225 lb (~102.06 kg), 0 faults, faster & tighter bar path!
            TrendSetInput(
                setId = 2L,
                sessionId = 2L,
                createdAtMs = nowMs - 2 * dayMs,
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                load = 225.0,
                units = LoadUnits.LB,
                reps = listOf(
                    TrendRepInput(1, true, true, 0.56, 0.74, 53.0, 2.4),
                    TrendRepInput(2, true, false, 0.52, 0.70, 53.0, 2.6)
                )
            ),
            // 1 day ago: Bench Press unloaded (null load)
            TrendSetInput(
                setId = 3L,
                sessionId = 3L,
                createdAtMs = nowMs - 1 * dayMs,
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                load = null,
                units = LoadUnits.KG,
                reps = listOf(
                    TrendRepInput(1, true, true, 0.62, 0.80, 40.0, 2.1)
                )
            )
        )

        val dlReport30d = LongitudinalTrendsCalculator.buildReport(
            sets = sets,
            nowMs = nowMs,
            liftFilter = LiftType.DEADLIFT,
            dateRange = TrendDateRange.DAYS_30
        )
        assertEquals(2, dlReport30d.chronologicalSets.size)
        assertEquals(listOf(2L, 1L), dlReport30d.reverseChronologicalSets.map { it.setId })
        assertEquals(50.0, dlReport30d.overallCleanRepRatePct, 1e-6)
        // Clean rate improved from 0% -> 100% (+100%), best velocity improved +0.08 m/s, bar drift improved -3.5 cm
        assertEquals(100.0, dlReport30d.cleanRepRateDeltaPct!!, 1e-6)
        assertEquals(0.08, dlReport30d.bestVelocityDeltaMpS!!, 1e-6)
        assertEquals(-3.5, dlReport30d.barDriftDeltaCm!!, 1e-6)
        assertEquals("DL-7", dlReport30d.topRecurringFaults.first().faultId)
        assertEquals(2, dlReport30d.topRecurringFaults.first().affectedRepCount)

        // 30-day filter with an earlier anchor excludes the older 20-day-old set
        val dlReport30dNarrow = LongitudinalTrendsCalculator.buildReport(
            sets = sets,
            nowMs = nowMs + 15L * 86_400_000L,
            liftFilter = LiftType.DEADLIFT,
            dateRange = TrendDateRange.DAYS_30
        )
        assertEquals(1, dlReport30dNarrow.chronologicalSets.size)
        assertEquals(2L, dlReport30dNarrow.chronologicalSets.first().setId)

        // Cross-unit load filter (99..105 kg matches both 100 kg and 225 lb = 102.06 kg, excludes null-load set)
        val loadFiltered = LongitudinalTrendsCalculator.buildReport(
            sets = sets,
            nowMs = nowMs,
            minLoadFilter = 99.0,
            maxLoadFilter = 105.0,
            filterUnits = LoadUnits.KG
        )
        assertEquals(listOf(1L, 2L), loadFiltered.chronologicalSets.map { it.setId })
        assertEquals(220.46, LongitudinalTrendsCalculator.normalizeLoadToUnit(100.0, LoadUnits.KG, LoadUnits.LB), 0.1)
    }

    @Test
    fun `GEM-12_14 PostRepEnrichmentContract and Coordinator enforce schema, 4s pause window, library-cue priority, and 3s touch-and-go disable`() {
        val schema = PostRepEnrichmentContract.buildResponseSchema()
        assertEquals("OBJECT", schema["type"].toString().trim('"'))
        val prompt = PostRepEnrichmentContract.buildPrompt("Deadlift", "Conventional", 2, """{"meanVelocity":0.45}""", "DL-7")
        assertTrue(prompt.contains("Rep #2") && prompt.contains("DL-7"))

        val validJson = """
            {
              "id": "DL-7",
              "confidence": 0.88,
              "correction_cue": "Push the floor away so chest and hips rise together.",
              "tip": "Think leg press off the floor and keep your chest angle locked until the bar clears your knees."
            }
        """.trimIndent()

        // 1. Default settings: postRepEnrichmentEnabled == false -> never requests
        val defaultCoord = PostRepEnrichmentCoordinator()
        assertFalse(defaultCoord.shouldRequestEnrichment(repCounted = true, keyframeCount = 4))

        // 2. Enabled settings: speaks aloud when < 4.0 s, in PAUSE, no library cue spoken, and Mode A/B
        val enabledCoord = PostRepEnrichmentCoordinator(
            settings = ModelAndAppSettings(postRepEnrichmentEnabled = true, cueTimingMode = CueTimingMode.MODE_A)
        )
        assertTrue(enabledCoord.shouldRequestEnrichment(repCounted = true, keyframeCount = 4))
        assertFalse(enabledCoord.shouldRequestEnrichment(repCounted = false, keyframeCount = 4))
        assertFalse(enabledCoord.shouldRequestEnrichment(repCounted = true, keyframeCount = 0))

        val spoken = enabledCoord.evaluateResponseJson(
            rawResponseJson = validJson,
            elapsedLatencyMs = 2_400L,
            lifterStillInPause = true,
            libraryCueAlreadySpokenForRep = false
        )
        assertTrue(spoken.speakAloud)
        assertTrue(spoken.attachToRepCard)
        assertEquals("DL-7", spoken.faultId)

        // 3. GEM-13 card-only fallbacks: > 4.0 s latency, left pause, library cue already spoken, or Mode C
        val late = enabledCoord.evaluateResponseJson(validJson, 4_500L, lifterStillInPause = true, libraryCueAlreadySpokenForRep = false)
        assertFalse(late.speakAloud)
        assertTrue(late.attachToRepCard)

        val leftPause = enabledCoord.evaluateResponseJson(validJson, 1_800L, lifterStillInPause = false, libraryCueAlreadySpokenForRep = false)
        assertFalse(leftPause.speakAloud)
        assertTrue(leftPause.attachToRepCard)

        val libSpoken = enabledCoord.evaluateResponseJson(validJson, 1_800L, lifterStillInPause = true, libraryCueAlreadySpokenForRep = true)
        assertFalse(libSpoken.speakAloud)
        assertTrue(libSpoken.attachToRepCard)

        val silentMode = enabledCoord.evaluateResponseJson(validJson, 1_800L, true, false, cueTimingMode = CueTimingMode.MODE_C)
        assertFalse(silentMode.speakAloud)
        assertTrue(silentMode.attachToRepCard)

        // 4. GEM-14: observed inter-rep pause < 3.0 s auto-disables enrichment for rest of set
        enabledCoord.recordObservedInterRepPauseSec(3.4)
        assertFalse(enabledCoord.disabledForTouchAndGoSet)
        enabledCoord.recordObservedInterRepPauseSec(1.8)
        assertTrue(enabledCoord.disabledForTouchAndGoSet)
        assertFalse(enabledCoord.shouldRequestEnrichment(repCounted = true, keyframeCount = 4))
        val afterDisable = enabledCoord.evaluateResponseJson(validJson, 1_200L, true, false)
        assertFalse(afterDisable.speakAloud)
        assertTrue(afterDisable.attachToRepCard)
        enabledCoord.resetForNewSet()
        assertFalse(enabledCoord.disabledForTouchAndGoSet)

        // 5. Invalid JSON / >12 word cue / CUE-11 banned motivational phrase rejected
        assertFalse(enabledCoord.evaluateResponseJson("not json", 1_000L, true, false).attachToRepCard)
        val tooLongCue = """{"id":"DL-7","confidence":0.9,"correction_cue":"one two three four five six seven eight nine ten eleven twelve thirteen","tip":"Short tip."}"""
        assertFalse(PostRepEnrichmentContract.validateAndParse(tooLongCue).isValid)
        val bannedCue = """{"id":"DL-7","confidence":0.9,"correction_cue":"Push through the grind!","tip":"Keep going."}"""
        assertFalse(PostRepEnrichmentContract.validateAndParse(bannedCue).isValid)
    }

    @Test
    fun `VoiceCommandParser enforces wake word, supports far-field rack ASR homophones for start and end set, and disables review listening`() {
        assertFalse(VoiceCommandParser.isListeningAllowed(false, VoiceCommandContextState.FRAMING))
        assertTrue(VoiceCommandParser.isListeningAllowed(true, VoiceCommandContextState.FRAMING))
        assertTrue(VoiceCommandParser.isListeningAllowed(true, VoiceCommandContextState.PAUSE))
        assertFalse(VoiceCommandParser.isListeningAllowed(true, VoiceCommandContextState.REVIEW))
        assertFalse(VoiceCommandParser.isListeningAllowed(true, VoiceCommandContextState.ACTIVE_REP))
        assertFalse(VoiceCommandParser.isListeningAllowed(true, VoiceCommandContextState.INACTIVE_SCREEN))

        // Valid wake-prefixed rack commands & common far-field ASR transcriptions ("and set", "coatch", "couch", "stop")
        assertEquals(
            VoiceCommand.START_SET,
            VoiceCommandParser.parseTranscript("Hey Coach, start set", VoiceCommandContextState.FRAMING)
        )
        assertEquals(
            VoiceCommand.START_SET,
            VoiceCommandParser.parseTranscript("Coach, start recording", VoiceCommandContextState.FRAMING)
        )
        assertEquals(
            VoiceCommand.END_SET,
            VoiceCommandParser.parseTranscript("Coach, end set", VoiceCommandContextState.PAUSE)
        )
        assertEquals(
            VoiceCommand.END_SET,
            VoiceCommandParser.parseTranscript("Coatch, and set", VoiceCommandContextState.PAUSE)
        )
        assertEquals(
            VoiceCommand.END_SET,
            VoiceCommandParser.parseTranscript("Couch in set", VoiceCommandContextState.PAUSE)
        )
        assertEquals(
            VoiceCommand.END_SET,
            VoiceCommandParser.parseTranscript("Coach stop", VoiceCommandContextState.PAUSE)
        )
        assertEquals(
            VoiceCommand.END_SET,
            VoiceCommandParser.parseTranscript("Coach, done", VoiceCommandContextState.PAUSE)
        )

        // Un-prefixed gym chatter, removed review commands, & disallowed states are ignored
        assertNull(VoiceCommandParser.parseTranscript("start set", VoiceCommandContextState.FRAMING))
        assertNull(VoiceCommandParser.parseTranscript("end set", VoiceCommandContextState.PAUSE))
        assertNull(VoiceCommandParser.parseTranscript("Coach", VoiceCommandContextState.FRAMING))
        assertNull(VoiceCommandParser.parseTranscript("Coach nice rep", VoiceCommandContextState.PAUSE))
        assertNull(VoiceCommandParser.parseTranscript("Coach, what happened?", VoiceCommandContextState.REVIEW))
        assertNull(VoiceCommandParser.parseTranscript("Coach, replay last rep", VoiceCommandContextState.PAUSE))
        assertNull(VoiceCommandParser.parseTranscript("Coach, end set", VoiceCommandContextState.ACTIVE_REP))
    }
}
