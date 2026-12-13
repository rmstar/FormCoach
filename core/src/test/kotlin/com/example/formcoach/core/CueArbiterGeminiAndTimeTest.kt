package com.example.formcoach.core

import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.RecordingPreset
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.cues.CueArbiter
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.gemini.StreamingSummaryExtractor
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.time.PiecewiseSegment
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import com.example.formcoach.core.time.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CueArbiterGeminiAndTimeTest {

    @Test
    fun `CueLibrary word count limits and CUE-11 forbidden phrases check`() {
        val forbiddenPhrases = listOf("push through", "keep going", "don't quit")
        for (entry in CueLibrary.ENTRIES) {
            entry.liveCue?.let { cue ->
                val wc = CueLibrary.countWords(cue)
                assertTrue("Live cue '${entry.faultId}' exceeds 6 words ($wc): $cue", wc <= 6)
                forbiddenPhrases.forEach { bad -> assertFalse(cue.lowercase().contains(bad)) }
                assertFalse(cue.trim().equals("stop.", ignoreCase = true))
            }
            entry.betweenRepCue?.let { cue ->
                val wc = CueLibrary.countWords(cue)
                assertTrue("Between-rep cue '${entry.faultId}' exceeds 12 words ($wc): $cue", wc <= 12)
                forbiddenPhrases.forEach { bad -> assertFalse(cue.lowercase().contains(bad)) }
                assertFalse(cue.trim().equals("stop.", ignoreCase = true))
            }
            entry.tip?.let { tip ->
                val wc = CueLibrary.countWords(tip)
                assertTrue("Tip '${entry.faultId}' exceeds 25 words ($wc): $tip", wc <= 25)
                forbiddenPhrases.forEach { bad -> assertFalse(tip.lowercase().contains(bad)) }
            }
        }
    }

    @Test
    fun `CueArbiter enforces priority, setup cooldown, escalation, pause gate, confidence gate, and modes A B C`() {
        val arbiter = CueArbiter(
            cueTimingMode = CueTimingMode.MODE_A,
            positiveReinforcementEnabled = true
        )

        val dl1Fault = DetectedFault("DL-1", 2, 0.9, RepPhase.SETUP, 0, 5, 0L, 150L, 6.5, 5.0)
        val dl2Fault = DetectedFault("DL-2", 2, 0.9, RepPhase.SETUP, 0, 5, 0L, 150L, 12.0, 10.0)

        // Confidence gate: low fps or framing not green -> no speech, lowConfidenceFlag = true (CUE-7)
        val lowConf = arbiter.onSetupEvaluated(
            timestampMs = 100L,
            setupFaults = listOf(dl1Fault),
            framingGreen = false,
            poseFps = 30.0,
            landmarksValid = true
        )
        assertFalse(lowConf.shouldSpeak)
        assertTrue(lowConf.lowConfidenceFlag)

        // Priority tie-break: DL-2 has rank 3, DL-1 has rank 5 -> DL-2 chosen first (CUE-2)
        val setup1 = arbiter.onSetupEvaluated(
            timestampMs = 500L,
            setupFaults = listOf(dl1Fault, dl2Fault),
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertTrue(setup1.shouldSpeak)
        assertEquals("Drop hips — shoulders over bar.", setup1.textToSpeak)

        // Cooldown: within 3 s -> silent (CUE-3)
        val setupCooldown = arbiter.onSetupEvaluated(
            timestampMs = 2000L,
            setupFaults = listOf(dl2Fault),
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertFalse(setupCooldown.shouldSpeak)

        // Setup clean for >= 0.5 s -> announces "Set." (CUE-3)
        arbiter.onSetupEvaluated(3600L, emptyList(), true, 28.0, true)
        val setReady = arbiter.onSetupEvaluated(4200L, emptyList(), true, 28.0, true)
        assertTrue(setReady.shouldSpeak)
        assertEquals("Set.", setReady.textToSpeak)

        // Mode A mid-rep eccentric fault -> not spoken, only on rep card (CUE-1)
        val sq5Fault = DetectedFault("SQ-5", 1, 0.9, RepPhase.ECCENTRIC, 10, 20, 4500L, 4900L, 0.4, 0.6)
        val eccModeA = arbiter.onEccentricFaultDetected(4900L, listOf(sq5Fault), true, 28.0, true)
        assertFalse(eccModeA.shouldSpeak)
        assertEquals("Control the descent.", eccModeA.repCardCueText)

        // Mode B speaks mid-rep eccentric fault
        val arbiterModeB = CueArbiter(cueTimingMode = CueTimingMode.MODE_B)
        val eccModeB = arbiterModeB.onEccentricFaultDetected(4900L, listOf(sq5Fault), true, 28.0, true)
        assertTrue(eccModeB.shouldSpeak)
        assertEquals("Control the descent.", eccModeB.textToSpeak)

        // Mode C is always silent
        val arbiterModeC = CueArbiter(cueTimingMode = CueTimingMode.MODE_C)
        val repModeC = arbiterModeC.onRepCompleted(
            timestampMs = 6000L,
            repEval = RepRuleEvaluation(1, true, false, listOf(dl1Fault), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertFalse(repModeC.shouldSpeak)
        assertNotNull(repModeC.repCardCueText)

        // Between-rep pause gating (CUE-4) & consecutive-rep suppression + 3rd occurrence escalation to Tip (CUE-5)
        val dl7Fault = DetectedFault("DL-7", 3, 0.95, RepPhase.CONCENTRIC, 10, 30, 5000L, 5800L, 1.8, 1.5)
        // Occurrence 1 (in pause) -> spoken between-rep cue
        val rep1 = arbiter.onRepCompleted(
            timestampMs = 6000L,
            repEval = RepRuleEvaluation(1, true, false, listOf(dl7Fault), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertTrue(rep1.shouldSpeak)
        assertEquals("Push the floor away — chest and hips together.", rep1.textToSpeak)

        // Occurrence 2 on consecutive rep -> suppressed (not spoken on consecutive reps, CUE-5)
        val rep2 = arbiter.onRepCompleted(
            timestampMs = 10000L,
            repEval = RepRuleEvaluation(2, true, false, listOf(dl7Fault), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertFalse(rep2.shouldSpeak)
        assertEquals("consecutive_rep_repeat_suppressed", rep2.logEntry?.suppressedReason)

        // Occurrence 3 -> escalates to Tip variant, then silenced for rest of set (CUE-5)
        val rep3 = arbiter.onRepCompleted(
            timestampMs = 14000L,
            repEval = RepRuleEvaluation(3, true, false, listOf(dl7Fault), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertTrue(rep3.shouldSpeak)
        assertTrue(rep3.textToSpeak!!.startsWith("Think leg press off the floor"))

        // Occurrence 4 -> silenced for remainder of set (CUE-5)
        val rep4 = arbiter.onRepCompleted(
            timestampMs = 18000L,
            repEval = RepRuleEvaluation(4, true, false, listOf(dl7Fault), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertFalse(rep4.shouldSpeak)
        assertEquals("silenced_after_tip_escalation", rep4.logEntry?.suppressedReason)

        // Rep 5 is clean after previous fault -> says "Better." (CUE-6)
        val rep5Clean = arbiter.onRepCompleted(
            timestampMs = 22000L,
            repEval = RepRuleEvaluation(5, true, false, emptyList(), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertTrue(rep5Clean.shouldSpeak)
        assertEquals("Better.", rep5Clean.textToSpeak)

        // Rep 6 is also clean -> says "Good." (CUE-6)
        val rep6Clean = arbiter.onRepCompleted(
            timestampMs = 26000L,
            repEval = RepRuleEvaluation(6, true, false, emptyList(), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertTrue(rep6Clean.shouldSpeak)
        assertEquals("Good.", rep6Clean.textToSpeak)

        // Rep 7 is a failed rep -> silent until set end (CUE-11, SEG-7)
        val rep7Failed = arbiter.onRepCompleted(
            timestampMs = 30000L,
            repEval = RepRuleEvaluation(7, false, true, emptyList(), emptyList()),
            inDetectedPause = true,
            framingGreen = true,
            poseFps = 28.0,
            landmarksValid = true
        )
        assertFalse(rep7Failed.shouldSpeak)
        assertEquals("Logged a missed rep", rep7Failed.repCardCueText)
        assertTrue(arbiter.getCueLog().isNotEmpty())
    }

    @Test
    fun `TimeBase conversions, rest-compression remap, snippet window math, and Clock work accurately`() {
        val fakeClock = FakeClock(1000L)
        assertEquals(1000L, fakeClock.nowMs())
        assertEquals(1_000_000_000L, fakeClock.nanoTime())
        fakeClock.advanceByMs(250L)
        assertEquals(1250L, fakeClock.nowMs())
        fakeClock.setNowMs(5000L)
        assertEquals(5000L, fakeClock.nowMs())
        assertTrue(SystemClock.nowMs() > 0L)
        assertTrue(SystemClock.nanoTime() > 0L)

        // Rest compression: 30s clip with a 6s rest from 10s..16s compressed to 1s -> sent clip is 25s
        val table = RestCompressionTable.fromPauseWindows(
            clipDurationMs = 30_000L,
            pauseRangesClipMs = listOf(10_000L..16_000L),
            maxRestBeforeCompressMs = 3_000L,
            compressedRestMs = 1_000L
        )
        assertEquals(30_000L, table.totalClipDurationMs)
        assertEquals(25_000L, table.totalUpDurationMs)

        // Round-trip conversion outside and inside compressed rest
        assertEquals(5_000L, table.upToClipMs(table.clipToUpMs(5_000L)))
        assertEquals(20_000L, table.upToClipMs(table.clipToUpMs(20_000L)))
        assertEquals(15_000L, table.clipToUpMs(20_000L))

        val mapping = RecordingTimeMapping(
            actualSyncTrimStartMs = 15_000L,
            storedClipDurationMs = 30_000L,
            restCompressionTable = table
        )
        assertEquals(25_000L, mapping.sentDurationMs)
        assertEquals(35_000L, mapping.sentToRawMs(15_000L))
        assertEquals(15_000L, mapping.rawToSentMs(35_000L))

        // Validate in-range and out-of-range Gemini timestamps (REC-4)
        val validRange = mapping.validateAndConvertGeminiRange(2.0, 4.0)
        assertFalse(validRange.wasOutOfRange)
        assertEquals(17_000L, validRange.rawStartMs)
        assertEquals(19_000L, validRange.rawEndMs)

        val outOfRange = mapping.validateAndConvertGeminiRange(-2.0, 99.0)
        assertTrue(outOfRange.wasOutOfRange)
        assertEquals(15_000L, outOfRange.rawStartMs)
        assertEquals(45_000L, outOfRange.rawEndMs)

        // Snippet window math (+- 500 ms padding clamped to stored clip bounds, GEM-6, REC-5)
        val snippet = mapping.computeSnippetWindow(15_200L, 17_000L, paddingMs = 500L)
        assertEquals(15_000L, snippet.rawStartMs)
        assertEquals(17_500L, snippet.rawEndMs)
        assertEquals(0L, snippet.clipStartMs)
        assertEquals(2_500L, snippet.clipEndMs)

        // PiecewiseSegment validation
        val seg = PiecewiseSegment(0L, 1000L, 0L, 1000L)
        assertEquals(1000L, seg.clipDurationMs)
        assertEquals(1000L, seg.upDurationMs)
    }

    @Test
    fun `GeminiContract schema validation, StreamingSummaryExtractor, CostEstimator, and KinematicJsonBuilder`() {
        val estimator = CostEstimator()
        // Appendix E.3 worked example: 60s set at 8 fps low video (33,600), 20 keyframes medium (11,200), ~7,700 words text (10,010) -> ~54,810 input tokens
        val nov30Ms = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS - 1_000L
        val dec1Ms = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS + 1_000L
        val dec31Ms = GeminiPrices.FLASH_JAN_2027_EFFECTIVE_MS - 1_000L
        val jan1Ms = GeminiPrices.FLASH_JAN_2027_EFFECTIVE_MS + 1_000L

        val estCarbonNov = estimator.estimateDebriefCost(
            clipDurationSec = 60.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 20,
            keyframeResolution = MediaResolution.MEDIUM,
            textWordCount = 7_692,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            atEpochMs = nov30Ms
        )
        val estCarbonDec = estimator.estimateDebriefCost(
            clipDurationSec = 60.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 20,
            keyframeResolution = MediaResolution.MEDIUM,
            textWordCount = 7_692,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            atEpochMs = dec1Ms
        )
        assertEquals(480, estCarbonDec.videoFramesCount)
        assertEquals(33_600, estCarbonDec.videoInputTokens)
        assertEquals(11_200, estCarbonDec.keyframeInputTokens)
        assertEquals(54_800.0, estCarbonDec.totalInputTokens.toDouble(), 25.0)
        assertEquals(4_500, estCarbonDec.totalOutputTokens)
        assertEquals(0.155, estCarbonNov.estimatedCostUsd, 0.01)
        assertEquals(0.309, estCarbonDec.estimatedCostUsd, 0.01)

        val estFlashDec = estimator.estimateDebriefCost(
            clipDurationSec = 60.0,
            sampledFps = 8,
            keyframeCount = 20,
            modelId = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID,
            atEpochMs = dec31Ms
        )
        val estFlashJan = estimator.estimateDebriefCost(
            clipDurationSec = 60.0,
            sampledFps = 8,
            keyframeCount = 20,
            modelId = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID,
            atEpochMs = jan1Ms
        )
        assertEquals(0.058, estFlashDec.estimatedCostUsd, 0.01)
        assertEquals(0.116, estFlashJan.estimatedCostUsd, 0.01)

        val actualUsage = UsageMetadata(
            promptTokenCount = 56_000,
            candidatesTokenCount = 1_400,
            thoughtsTokenCount = 2_800,
            cachedContentTokenCount = 6_500
        )
        assertTrue(estimator.calculateActualCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, actualUsage, dec1Ms) > 0.0)
        assertTrue(estimator.calculateActualCostUsd(ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID, actualUsage, jan1Ms) > 0.0)
        estimator.calibrateWithActualUsage(estCarbonDec.totalInputTokens, actualUsage)
        assertTrue(estimator.currentCalibrationMultiplier() in 0.9..1.2)

        // GEM-19 (M_COST1): single-copy fixed coaching text with one worked example (no 17-copy padding)
        val staticPrefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(staticPrefix.contains("WORKED REFERENCE CASE #1:"))
        assertFalse(staticPrefix.contains("WORKED REFERENCE CASE #2:"))
        assertTrue("Expected trimmed fixed coaching text, got ${staticPrefix.length} chars", staticPrefix.length in 28_000..36_000)

        val schemaObj = GeminiContract.buildResponseSchemaJsonObject()
        assertTrue(schemaObj.toString().contains("\"summary\""))

        // GEM-17 StreamingSummaryExtractor across mid-field chunk boundaries
        val fullJson = """
            {
              "summary": "Solid set of three deadlifts. Keep the bar closer to your shins off the floor.",
              "overall_quality": "minor_issues",
              "issues": [
                {
                  "id": "DL-7",
                  "title": "Hips rising early off the floor",
                  "severity": 3,
                  "source": "both",
                  "confidence": 0.92,
                  "reps": [2],
                  "timestamps": [{"start_s": 4.2, "end_s": 5.8}],
                  "what_i_see": "On rep 2 your hips rose noticeably faster than your shoulders before the bar reached knee height.",
                  "why_it_matters": "Early hip rise shifts load onto the lower back and reduces leg drive from the quads.",
                  "correction_cue": "Push the floor away with your legs.",
                  "drill": "Paused deadlifts 2 cm off the floor for 3 reps"
                }
              ],
              "positives": ["Consistent lockout without lumbar hyperextension"],
              "next_set_focus": "Drive your chest and hips up together off the floor on every rep.",
              "progress_vs_previous": "Bar setup over midfoot improved compared to last session.",
              "disagreement_with_measurements": "Visual video suggests slight lumbar rounding on rep 2.",
              "camera_feedback": null,
              "safety_flag": false,
              "safety_reason": null
            }
        """.trimIndent()

        val streamExtractor = StreamingSummaryExtractor()
        val chunks = fullJson.chunked(11) // split right through keys and string values
        var emittedSummary: String? = null
        var emittedAtChunk = -1
        for ((idx, chunk) in chunks.withIndex()) {
            val res = streamExtractor.onChunk(chunk)
            if (res != null) {
                emittedSummary = res
                emittedAtChunk = idx
            }
        }
        assertEquals(
            "Solid set of three deadlifts. Keep the bar closer to your shins off the floor.",
            emittedSummary
        )
        assertTrue("Expected summary to emit well before end of stream", emittedAtChunk in 1 until chunks.size / 3)

        // Validate valid report vs invalid reports (GEM-4)
        val mapping = RecordingTimeMapping(actualSyncTrimStartMs = 2000L, storedClipDurationMs = 20_000L)
        val validParsed = GeminiContract.validateAndParseReport(fullJson, mapping)
        assertTrue("Expected valid report, errors: ${validParsed.errors}", validParsed.isValid)
        assertEquals(1, validParsed.validatedIssues.size)
        assertEquals(6200L, validParsed.validatedIssues.first().convertedRawTimestampRanges.first().rawStartMs)

        val malformed = GeminiContract.validateAndParseReport("{not valid json", mapping)
        assertFalse(malformed.isValid)

        val unsafeMissingReason = fullJson
            .replace("\"safety_flag\": false", "\"safety_flag\": true")
        assertFalse(GeminiContract.validateAndParseReport(unsafeMissingReason, mapping).isValid)

        // KinematicJsonBuilder test
        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 2)
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = SyntheticLiftGenerator.generateRawFrames(spec),
            liftType = LiftType.DEADLIFT,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val ruleEval = RulesEngine.evaluateSet(
            reps = localized.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm
        )
        val payload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            load = 140.0,
            units = LoadUnits.KG,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = PoseFpsStats(29.8, 27.5),
            segmentedReps = localized.stateMachineSnapshot.completedReps,
            ruleEvaluation = ruleEval,
            timeMapping = mapping
        )
        val kinematicJson = KinematicJsonBuilder.buildJsonString(payload)
        assertTrue(kinematicJson.contains("\"lift\":\"DEADLIFT\""))
        assertTrue(kinematicJson.contains("\"rep_count\":2"))
        assertTrue(kinematicJson.length < 24_000) // well under 8k tokens

        // ThresholdConfig and ModelAndAppSettings serialization round-trip
        val defaults = ThresholdConfig.resetToDefaults()
        val modified = defaults.withOverride("dl1BarMidfootMaxOffsetCm", 6.5)
        assertEquals(6.5, modified.dl1BarMidfootMaxOffsetCm, 1e-6)
        assertEquals(6.5, modified.getValue("dl1BarMidfootMaxOffsetCm"), 1e-6)
        assertEquals(0.0, modified.getValue("nonExistentKey"), 1e-6)
        val roundTripThresholds = ThresholdConfig.fromMap(modified.toMap())
        assertEquals(6.5, roundTripThresholds.dl1BarMidfootMaxOffsetCm, 1e-6)
        assertTrue(ThresholdConfig.DESCRIPTORS.size >= 45)

        val appSettings = ModelAndAppSettings(
            recordingPreset = RecordingPreset.HIGH_QUALITY_1080P_30,
            uploadPolicy = UploadPolicy.ANY_NETWORK,
            squatDepthMode = SquatDepthMode.PARALLEL
        )
        assertEquals(8, appSettings.effectiveSamplingFps(45.0))
        assertEquals(5, appSettings.effectiveSamplingFps(75.0))
        assertEquals(CameraFacing.REAR, CameraFacing.valueOf("REAR"))
    }
}
