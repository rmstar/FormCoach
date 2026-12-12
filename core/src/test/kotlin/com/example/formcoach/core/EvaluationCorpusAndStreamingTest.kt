package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.CorpusBundleManifestEntry
import com.example.formcoach.core.eval.EvaluationScorer
import com.example.formcoach.core.eval.GroundTruthRepLabel
import com.example.formcoach.core.eval.IssueEvaluationRating
import com.example.formcoach.core.eval.IssueJudgeVerdict
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.gemini.PreviousSetContext
import com.example.formcoach.core.gemini.PreviousSetIssue
import com.example.formcoach.core.gemini.SseStreamChunkParser
import com.example.formcoach.core.gemini.StreamingSummaryExtractor
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.LiftStateMachine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EvaluationCorpusAndStreamingTest {

    @Test
    fun `SseStreamChunkParser filters thinking parts and StreamingSummaryExtractor emits summary early`() {
        val extractor = StreamingSummaryExtractor()
        val sseLines = listOf(
            // Thinking token mentioning "summary" must be ignored!
            """data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"Let me plan \"summary\": \"internal thought\" first."}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"text":"{\"sum"}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"text":"mary\":\"Strong 5-rep deadlift set. Keep your hips down off the floor on rep 4.\",\"overall_quality\":"}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"text":"\"minor_issues\",\"issues\":[],\"positives\":[\"Consistent lockout\"],\"next_set_focus\":\"Leg press the floor\",\"safety_flag\":false}"}]}}],"usageMetadata":{"promptTokenCount":12400,"candidatesTokenCount":320,"thoughtsTokenCount":1850,"cachedContentTokenCount":8200}}""",
            """data: [DONE]"""
        )

        val fullJsonBuffer = StringBuilder()
        var emittedSummary: String? = null
        var emittedAtChunkIndex = -1
        var finalUsageTokens = 0

        sseLines.forEachIndexed { idx, line ->
            val chunk = SseStreamChunkParser.parseSseLine(line)
            if (chunk != null) {
                fullJsonBuffer.append(chunk.textDelta)
                val maybeSummary = extractor.onChunk(chunk.textDelta)
                if (maybeSummary != null) {
                    emittedSummary = maybeSummary
                    emittedAtChunkIndex = idx
                }
                chunk.usageMetadata?.let { finalUsageTokens = it.promptTokenCount }
            }
        }

        assertEquals(
            "Strong 5-rep deadlift set. Keep your hips down off the floor on rep 4.",
            emittedSummary
        )
        assertEquals("Summary should be extracted on chunk 2 before final chunk 3", 2, emittedAtChunkIndex)
        assertEquals(12400, finalUsageTokens)
        assertNull(SseStreamChunkParser.parseSseLine("event: ping"))

        val validation = GeminiContract.validateAndParseReport(
            rawJsonText = fullJsonBuffer.toString(),
            timeMapping = RecordingTimeMapping(actualSyncTrimStartMs = 0L, storedClipDurationMs = 20_000L)
        )
        assertTrue(validation.isValid)
    }

    @Test
    fun `GeminiContract responseSchema includes items for issues and positives and dynamic prompt includes continuity`() {
        val schema = GeminiContract.buildResponseSchemaJsonObject()
        val props = schema["properties"] as JsonObject
        val issuesObj = props["issues"] as JsonObject
        val positivesObj = props["positives"] as JsonObject
        assertNotNull("issues ARRAY schema must specify items for live Gemini REST", issuesObj["items"])
        assertNotNull("positives ARRAY schema must specify items for live Gemini REST", positivesObj["items"])

        val prompt = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = "Deadlift",
                variantDisplayName = "Conventional",
                loadValue = 140.0,
                loadUnitsSymbol = "kg",
                targetReps = 5,
                lifterHeightCm = 180.0,
                experienceLevel = "Intermediate",
                coachNotes = "Mild left L5 disc sensitivity; prioritize neutral lumbar spine",
                sentClipDurationSec = 90.0,
                wasClipCappedTo90Sec = true,
                sampledFps = 5,
                kinematicJson = """{"lift":"deadlift","rep_count":5}""",
                previousSet = PreviousSetContext(
                    setId = 101L,
                    minutesBefore = 9.0,
                    load = 140.0,
                    loadUnitsSymbol = "kg",
                    repCount = 5,
                    summary = "Hips rose early on rep 5.",
                    issues = listOf(PreviousSetIssue("DL-7", "Hips rising early", listOf(5))),
                    nextSetFocus = "Drive floor away"
                ),
                customPromptAddendum = "Focus closely on bar-at-knee transition."
            )
        )
        assertTrue(prompt.contains("Mild left L5 disc sensitivity"))
        // S2S-2: one previous set, with its issues by rep
        assertTrue(prompt.contains("Recorded 9 min before this set | Load: 140.0 kg | Reps: 5"))
        assertTrue(prompt.contains("Issues its review reported: DL-7 \"Hips rising early\" on rep 5"))
        assertTrue(prompt.contains("capped to 90.0 s maximum"))
        assertTrue(prompt.contains("Focus closely on bar-at-knee transition."))
    }

    @Test
    fun `Lead-in 0s 15s and 90s localization and Gemini snippet mapping land on exact target reps`() {
        for (leadInSec in listOf(0.0, 15.0, 90.0)) {
            val spec = SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                fps = 30,
                leadInSec = leadInSec,
                leadOutSec = 3.0,
                includeTorsoCloseUpInLeadIn = leadInSec >= 15.0,
                includePasserByInLeadIn = leadInSec >= 15.0,
                injectedFaults = listOf(FaultInjection("DL-7", magnitude = 1.0, targetRepNumbers = setOf(2)))
            )
            val rawFrames = SyntheticLiftGenerator.generateRawFrames(spec)
            val localized = SetLocalizer.localizeAndSegment(
                rawFrames = rawFrames,
                liftType = LiftType.DEADLIFT,
                profileHeightCm = 175.0,
                thresholds = ThresholdConfig.DEFAULTS
            )
            val snapshot = localized.stateMachineSnapshot
            assertEquals("Expected 3 segmented reps for leadIn=$leadInSec", 3, snapshot.completedReps.size)

            // Simulate sync-frame alignment up to 600 ms earlier than desired trimStartMs
            val syncTrimStartMs = (localized.requestedTrimStartRawMs - 450L).coerceAtLeast(0L)
            val storedClipDurationMs = (localized.requestedTrimEndRawMs - syncTrimStartMs).coerceAtLeast(1_000L)
            val mapping = RecordingTimeMapping(
                actualSyncTrimStartMs = syncTrimStartMs,
                storedClipDurationMs = storedClipDurationMs
            )

            val targetRep2 = snapshot.completedReps[1]
            val rep2ConcSentSec = mapping.rawToSentMs(targetRep2.phaseTimestamps.concentricStartMs) / 1000.0
            val rep2LockSentSec = mapping.rawToSentMs(targetRep2.phaseTimestamps.lockoutMs) / 1000.0

            // Gemini returns timestamps in sent clip time [t_up]
            val converted = mapping.validateAndConvertGeminiRange(rep2ConcSentSec, rep2LockSentSec)
            assertFalse("Timestamp should be in bounds for leadIn=$leadInSec", converted.wasOutOfRange)
            val snippet = mapping.computeSnippetWindow(converted.rawStartMs, converted.rawEndMs, paddingMs = 500L)

            // Assert snippet window covers Rep 2's concentric phase in canonical raw recording time (t_rec)
            assertTrue(
                "Snippet start ${snippet.rawStartMs} must precede rep 2 concentric ${targetRep2.phaseTimestamps.concentricStartMs}",
                snippet.rawStartMs <= targetRep2.phaseTimestamps.concentricStartMs
            )
            assertTrue(
                "Snippet end ${snippet.rawEndMs} must follow rep 2 lockout ${targetRep2.phaseTimestamps.lockoutMs}",
                snippet.rawEndMs >= targetRep2.phaseTimestamps.lockoutMs
            )
        }
    }

    @Test
    fun `Section 19 EvaluationScorer computes metrics a-h selects best variant and round-trips JSONL manifest`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 2,
            fps = 30,
            leadInSec = 1.0,
            leadOutSec = 1.0,
            injectedFaults = listOf(FaultInjection("DL-7", magnitude = 1.2, targetRepNumbers = setOf(2)))
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val sm = LiftStateMachine(LiftType.DEADLIFT, BodySide.LEFT, spec.scalePxPerCm, 175.0, requireGreenFramingToArm = false)
        frames.forEach { sm.processFrame(it) }
        val reps = sm.processFrame(frames.last()).completedReps
        val ruleEval = RulesEngine.evaluateSet(
            liftType = LiftType.DEADLIFT,
            reps = reps,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm,
            profileHeightCm = 175.0
        )
        val mapping = RecordingTimeMapping(0L, frames.last().timestampMs)
        val kinematics = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            load = 120.0,
            units = LoadUnits.KG,
            nearSide = BodySide.LEFT,
            scalePxPerCm = spec.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = reps,
            ruleEvaluation = ruleEval,
            timeMapping = mapping
        )

        val groundTruth = listOf(
            GroundTruthRepLabel(repNumber = 1, faultIds = emptyList(), maxSeverity = 0),
            GroundTruthRepLabel(
                repNumber = 2,
                faultIds = listOf("DL-7", "DL-12"),
                maxSeverity = 3,
                primaryFaultClipSec = 5.2,
                isDeliberateExaggeratedFault = true,
                freeTextNote = "Exaggerated hip shoot + lumbar rounding"
            )
        )

        val goodReport = CoachReportDto(
            summary = "Good first rep; hips shot up early with slight back rounding on rep 2.",
            overallQuality = OverallQuality.NEEDS_WORK,
            issues = listOf(
                CoachReportIssueDto(
                    id = "DL-7",
                    title = "Hips rise early off floor",
                    severity = 3,
                    source = IssueSource.BOTH,
                    confidence = 0.92,
                    reps = listOf(2),
                    timestamps = listOf(IssueTimestampRangeDto(4.8, 6.0)),
                    whatISee = "Hips rose faster than shoulders.",
                    whyItMatters = "Increases lumbar shear.",
                    correctionCue = "Push the floor away with chest up.",
                    drill = "Paused deadlifts 2 cm off floor"
                ),
                CoachReportIssueDto(
                    id = "DL-12",
                    title = "Lumbar flexion under load",
                    severity = 3,
                    source = IssueSource.VISUAL,
                    confidence = 0.80,
                    reps = listOf(2),
                    timestamps = listOf(IssueTimestampRangeDto(4.9, 5.8)),
                    whatISee = "Lower back rounds at liftoff.",
                    whyItMatters = "Spinal load risk.",
                    correctionCue = "Big breath and brace before pulling.",
                    drill = "Tempo RDLs"
                )
            ),
            positives = listOf("Solid lockout on rep 1"),
            nextSetFocus = "Push the floor away so hips and chest rise together",
            safetyFlag = false
        )

        val score8fps = EvaluationScorer.scoreSet(
            setId = 1L,
            variantTag = "static_8fps_low",
            groundTruth = groundTruth,
            report = goodReport,
            kinematics = kinematics,
            issueRatings = listOf(
                IssueEvaluationRating(0, "DL-7", IssueJudgeVerdict.RIGHT),
                IssueEvaluationRating(1, "DL-12", IssueJudgeVerdict.RIGHT)
            ),
            actionabilityScore = 5,
            costUsd = 0.082,
            timeToSummaryMs = 28_000L,
            timeToCompleteMs = 44_000L,
            promptTokenCount = 48_000,
            cachedTokenCount = 7_500
        )
        assertTrue(score8fps.topIssueAgreement)
        assertEquals(true, score8fps.timestampContainsLabeledInstant)
        assertEquals(0.0, score8fps.meanTimestampOffsetSec!!, 1e-6)
        assertEquals(0, score8fps.fabricationCount)
        assertEquals(1.0, score8fps.deliberateFaultRecall!!, 1e-6)
        assertEquals(1.0, score8fps.visualOnlyPrecision!!, 1e-6)
        assertEquals(1.0, score8fps.visualOnlyRecall!!, 1e-6)

        val hallucinatedReport = goodReport.copy(
            issues = listOf(
                goodReport.issues.first().copy(id = "DL-10", title = "Hyperextension")
            )
        )
        val score1fps = EvaluationScorer.scoreSet(
            setId = 1L,
            variantTag = "static_1fps_low",
            groundTruth = groundTruth,
            report = hallucinatedReport,
            kinematics = kinematics,
            issueRatings = listOf(IssueEvaluationRating(0, "DL-10", IssueJudgeVerdict.WRONG)),
            actionabilityScore = 2,
            costUsd = 0.025,
            timeToSummaryMs = 20_000L,
            timeToCompleteMs = 31_000L
        )
        assertFalse(score1fps.topIssueAgreement)
        assertEquals(1, score1fps.fabricationCount)
        assertTrue(score1fps.measuredVsModelDisagreementCount >= 1)

        val sum8 = EvaluationScorer.summarizeVariant("static_8fps_low", listOf(score8fps))
        val sum1 = EvaluationScorer.summarizeVariant("static_1fps_low", listOf(score1fps))
        assertTrue(sum8.meetsFabricationConstraint)
        assertFalse(sum1.meetsFabricationConstraint)
        assertEquals("static_8fps_low", EvaluationScorer.selectBestVariant(listOf(sum1, sum8))?.variantTag)

        val manifestEntry = CorpusBundleManifestEntry(
            bundleId = "set_1_static_8fps_low",
            createdAtEpochMs = 1_700_000_000_000L,
            setId = 1L,
            lift = "DEADLIFT",
            variant = "CONVENTIONAL",
            variantTag = "static_8fps_low",
            gcsTargetBucketUri = "gs://cdf-project-261000-formcoach-eval",
            trimmedClipRelativePath = "trimmed.mp4",
            keyframeRelativePaths = listOf("rep1_k1.jpg", "rep2_k1.jpg"),
            landmarksRelativePath = "landmarks.json",
            kinematicJsonRelativePath = "kinematics.json",
            geminiRequestRelativePath = "gemini_request.json",
            geminiRawResponseRelativePath = "gemini_response.json",
            parsedReportRelativePath = "coach_report.json",
            repLabelsRelativePath = "rep_labels.json",
            groundTruthLabels = groundTruth,
            issueRatings = listOf(IssueEvaluationRating(0, "DL-7", IssueJudgeVerdict.RIGHT)),
            section19Score = score8fps
        )
        val jsonl = EvaluationScorer.toJsonLine(manifestEntry)
        assertFalse("JSONL must be single-line", jsonl.contains('\n'))
        val decoded = EvaluationScorer.fromJsonLine(jsonl)
        assertEquals(manifestEntry, decoded)
    }
}
