package com.example.formcoach.gemini

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.KinematicSetPayload
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.PreviousDebriefContext
import com.example.formcoach.core.gemini.SseStreamChunkParser
import com.example.formcoach.core.gemini.StreamingSummaryExtractor
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.gemini.ValidatedIssue
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.pipeline.ExtractedPhaseStill
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

enum class DebriefMode {
    FLASH,
    DEEP
}

data class DebriefRequest(
    val setId: Long,
    val liftType: LiftType,
    val mode: DebriefMode,
    val modelId: String,
    val samplingFps: Int,
    val videoMediaResolution: MediaResolution,
    val keyframeMediaResolution: MediaResolution,
    val thinkingLevel: ThinkingLevel,
    val agenticVideoMode: Boolean,
    val trimmedVideoFile: File,
    val phaseStills: List<ExtractedPhaseStill>,
    val kinematicPayload: KinematicSetPayload,
    val kinematicJson: String,
    val previousSetSummaries: List<String>,
    val timeMapping: RecordingTimeMapping,
    val ruleEvaluation: SetRuleEvaluation,
    val segmentedReps: List<SegmentedRep>,
    val lifterHeightCm: Double = 175.0,
    val lifterExperienceLevel: String = "INTERMEDIATE",
    val lifterCoachNotes: String = "",
    val previousDebriefContexts: List<PreviousDebriefContext> = emptyList(),
    val customPromptAddendum: String? = null
)

data class GeminiDebriefResponse(
    val report: CoachReportDto,
    val validatedIssues: List<ValidatedIssue>,
    val rawResponseJson: String,
    val requestBodyJson: String,
    val usedGemini: Boolean,
    val modelUsed: String,
    val timeToSummaryMs: Long,
    val totalLatencyMs: Long,
    val usageMetadata: UsageMetadata,
    val validationErrors: List<String> = emptyList(),
    val retryCount: Int = 0,
    val schemaFailedRawOutput: String? = null
)

/**
 * DEV-5: Redacted snapshot of the most recent Gemini request & response for the Developer Request Inspector.
 * Binary base64 video/image blobs and API keys are never retained in [redactedRequestPreviewJson].
 */
@Serializable
data class GeminiInspectorSnapshot(
    val setId: Long,
    val timestampMs: Long,
    val modelId: String,
    val samplingFps: Int,
    val videoMediaResolution: String,
    val thinkingLevel: String,
    val agenticVideoMode: Boolean,
    val sentVideoDurationSec: Double,
    val keyframeSummaries: List<String>,
    val dynamicPromptText: String,
    val redactedRequestPreviewJson: String,
    val rawResponseText: String,
    val schemaFailedRawOutput: String? = null,
    val usedGemini: Boolean,
    val timeToSummaryMs: Long,
    val totalLatencyMs: Long,
    val usageMetadata: UsageMetadata
)

object GeminiInspectorStore {
    private val _lastSnapshot = MutableStateFlow<GeminiInspectorSnapshot?>(null)
    val lastSnapshotFlow: StateFlow<GeminiInspectorSnapshot?> = _lastSnapshot.asStateFlow()

    fun record(snapshot: GeminiInspectorSnapshot) {
        _lastSnapshot.value = snapshot
    }
}

/**
 * TEST-3, GEM-1..11, GEM-15..19:
 * Interface for Gemini post-set debrief & quick summary calls with three implementations:
 * 1) RealGeminiClient (production REST client with explicit videoMetadata.fps, mediaResolution, thinkingLevel, responseSchema)
 * 2) RecordingGeminiClient (wraps RealGeminiClient and records fixtures)
 * 3) FakeGeminiClient (deterministic test/emulator implementation with failure injection)
 */
interface GeminiClient {
    suspend fun generateDebrief(
        request: DebriefRequest,
        onSummaryReady: (String) -> Unit = {}
    ): GeminiDebriefResponse

    suspend fun checkApiKeyValidity(
        apiKey: String,
        modelId: String = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID
    ): Boolean
}

object RulesOnlyReportBuilder {
    /**
     * GEM-8: Deterministic rules-only fallback report when offline, no API key, or Gemini fails after retry.
     */
    fun buildRulesOnlyFallbackReport(
        liftType: LiftType,
        ruleEvaluation: SetRuleEvaluation,
        segmentedReps: List<SegmentedRep>,
        timeMapping: RecordingTimeMapping
    ): CoachReportDto {
        val countedReps = segmentedReps.filter { it.counted && !it.isFailedRep }
        val repCount = countedReps.size
        val allFaultsByRep = ruleEvaluation.repEvaluations.flatMap { repEval ->
            repEval.faults.map { repEval.repNumber to it }
        }
        val groupedByFaultId = allFaultsByRep.groupBy { it.second.faultId }

        val topFaultGroups = groupedByFaultId.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, List<Pair<Int, com.example.formcoach.core.rules.DetectedFault>>>> { entry ->
                    entry.value.maxOf { it.second.severity }
                }.thenBy { entry ->
                    CueLibrary.entryFor(entry.key)?.priorityRank ?: 999
                }
            )
            .take(3)

        val issues = topFaultGroups.map { (faultId, pairs) ->
            val sampleFault = pairs.first().second
            val cueEntry = CueLibrary.entryFor(faultId)
            val affectedReps = pairs.map { it.first }.distinct().sorted()
            val timestampRanges = pairs.map { (_, fault) ->
                val startSentSec = (timeMapping.rawToSentMs(fault.startTimestampMs) / 1000.0).coerceAtLeast(0.0)
                val endSentSec = (timeMapping.rawToSentMs(fault.endTimestampMs) / 1000.0)
                    .coerceAtLeast(startSentSec + 0.5)
                IssueTimestampRangeDto(
                    startSec = kotlin.math.round(startSentSec * 100.0) / 100.0,
                    endSec = kotlin.math.round(endSentSec * 100.0) / 100.0
                )
            }.take(3)

            CoachReportIssueDto(
                id = faultId,
                title = (cueEntry?.betweenRepCue ?: "Technique fault $faultId").take(60),
                severity = sampleFault.severity.coerceIn(1, 3),
                source = IssueSource.MEASURED,
                confidence = sampleFault.confidence.coerceIn(0.0, 1.0),
                reps = affectedReps.ifEmpty { listOf(1) },
                timestamps = timestampRanges.ifEmpty {
                    listOf(IssueTimestampRangeDto(0.5, 2.0))
                },
                whatISee = "Measured $faultId (${String.format(Locale.US, "%.1f", sampleFault.measuredValue)} vs threshold ${String.format(Locale.US, "%.1f", sampleFault.thresholdUsed)}) on rep(s) ${affectedReps.joinToString(", ")}.",
                whyItMatters = (cueEntry?.tip ?: "Maintaining consistent leverage improves bar speed and joint alignment.").take(240),
                correctionCue = cueEntry?.betweenRepCue ?: cueEntry?.liveCue ?: "Stay tight and balanced.",
                drill = (cueEntry?.drill ?: "Tempo paused reps at 70% working load.").take(120)
            )
        }

        val summary = if (issues.isEmpty()) {
            "Completed $repCount clean ${liftType.displayName.lowercase()} rep(s) with consistent bar path and solid lockout."
        } else {
            val primaryCue = issues.first().correctionCue
            "Completed $repCount ${liftType.displayName.lowercase()} rep(s). Primary focus: $primaryCue"
        }.take(240)

        val overallQuality = when {
            issues.isEmpty() -> OverallQuality.CLEAN
            issues.any { it.severity >= 3 } -> OverallQuality.NEEDS_WORK
            else -> OverallQuality.MINOR_ISSUES
        }

        val positives = buildList {
            add("Completed $repCount working rep(s) with full range of motion.")
            if (ruleEvaluation.setLevelFaults.isEmpty()) {
                add("Maintained consistent concentric bar speed across the set.")
            }
        }

        val nextFocus = issues.firstOrNull()?.let {
            "On the next set, focus on: ${it.correctionCue}"
        } ?: "Maintain the same setup tension and bar path on the next set."

        return CoachReportDto(
            summary = summary,
            overallQuality = overallQuality,
            issues = issues,
            positives = positives,
            nextSetFocus = nextFocus.take(200),
            progressVsPrevious = null,
            disagreementWithMeasurements = null,
            cameraFeedback = null,
            safetyFlag = false,
            safetyReason = null
        )
    }
}

/**
 * GEM-1, GEM-2, GEM-3, GEM-4, GEM-15..19:
 * Builder for the exact Gemini REST request payload so unit and integration tests can inspect
 * every field (`videoMetadata.fps`, `mediaResolution`, `thinkingConfig.thinkingLevel`,
 * `responseSchema`, static prefix ordering, and inline phase stills).
 */
object GeminiRequestPayloadBuilder {

    fun buildGenerateContentJson(
        request: DebriefRequest,
        repairInstruction: String? = null,
        forceTemperatureZero: Boolean = false
    ): JsonObject {
        val videoBytes = if (request.trimmedVideoFile.exists()) {
            request.trimmedVideoFile.readBytes()
        } else {
            ByteArray(0)
        }
        val videoBase64 = Base64.getEncoder().encodeToString(videoBytes)
        val rawSentDurationSec = (request.timeMapping.sentDurationMs / 1000.0).coerceAtLeast(1.0)
        // GEM-3: Never send > 90 seconds of video in one request
        val wasCappedTo90Sec = rawSentDurationSec > ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC
        val clipDurationSec = rawSentDurationSec.coerceAtMost(ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC)

        val continuityContexts = if (request.previousDebriefContexts.isNotEmpty()) {
            request.previousDebriefContexts
        } else {
            request.previousSetSummaries.mapIndexed { idx, s ->
                PreviousDebriefContext(setId = (idx + 1).toLong(), summary = s, issueIds = emptyList())
            }
        }

        val dynamicContextText = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = request.liftType.displayName,
                variantDisplayName = request.kinematicPayload.variant,
                loadValue = request.kinematicPayload.load,
                loadUnitsSymbol = request.kinematicPayload.units,
                targetReps = request.kinematicPayload.repCount,
                lifterHeightCm = request.lifterHeightCm,
                experienceLevel = request.lifterExperienceLevel,
                coachNotes = request.lifterCoachNotes,
                framingStatus = request.kinematicPayload.framingStatus,
                sentClipDurationSec = clipDurationSec,
                wasClipCappedTo90Sec = wasCappedTo90Sec,
                sampledFps = request.samplingFps,
                kinematicJson = request.kinematicJson,
                previousDebriefs = continuityContexts,
                customPromptAddendum = request.customPromptAddendum
            )
        )

        return buildJsonObject {
            // GEM-19: Static coaching system instruction placed first for implicit context caching
            put(
                "systemInstruction",
                buildJsonObject {
                    put(
                        "parts",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("text", GeminiContract.buildStaticCoachingPrefix())
                                }
                            )
                        }
                    )
                }
            )

            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    // 1. Static prefix repeated at top of user content for prefix cache matching
                                    add(
                                        buildJsonObject {
                                            put("text", GeminiContract.buildStaticCoachingPrefix())
                                        }
                                    )

                                    // 2. Lifter context & prior set summaries (GEM-2, GEM-7)
                                    if (request.previousSetSummaries.isNotEmpty() || request.previousDebriefContexts.isNotEmpty()) {
                                        add(
                                            buildJsonObject {
                                                put(
                                                    "text",
                                                    "PREVIOUS SET SUMMARIES FOR CONTINUITY:\n" +
                                                        continuityContexts.joinToString("\n- ", prefix = "- ") {
                                                            if (it.issueIds.isEmpty()) it.summary else "${it.summary} [issues: ${it.issueIds.joinToString(",")}]"
                                                        }
                                                )
                                            }
                                        )
                                    }

                                    // 3. Trimmed set video with EXPLICIT sampling fps & mediaResolution (GEM-3, GEM-5, GEM-15)
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inlineData",
                                                buildJsonObject {
                                                    put("mimeType", "video/mp4")
                                                    put("data", videoBase64)
                                                }
                                            )
                                            put(
                                                "videoMetadata",
                                                buildJsonObject {
                                                    if (!request.agenticVideoMode) {
                                                        // GEM-3 / AGENTS.md Rule 5: ALWAYS set fps explicitly in static mode!
                                                        put("fps", request.samplingFps)
                                                    }
                                                    put("startOffset", "0s")
                                                    put("endOffset", "${String.format(Locale.US, "%.2f", clipDurationSec)}s")
                                                }
                                            )
                                            if (request.agenticVideoMode) {
                                                // GEM-15: Agentic video mode replaces static fps + media_resolution
                                                put("mediaProcessing", "AGENTIC")
                                            } else {
                                                // v1beta Part.mediaResolution message wrapper: {"level": "MEDIA_RESOLUTION_LOW"}
                                                put(
                                                    "mediaResolution",
                                                    buildJsonObject {
                                                        put("level", request.videoMediaResolution.apiValue)
                                                    }
                                                )
                                            }
                                        }
                                    )

                                    // 4. Per-rep phase stills at MEDIUM resolution (GEM-3)
                                    for (still in request.phaseStills) {
                                        val sentSec = request.timeMapping.rawToSentMs(still.rawTimestampMs) / 1000.0
                                        add(
                                            buildJsonObject {
                                                put(
                                                    "text",
                                                    "Keyframe Rep ${still.repNumber} (${still.phaseLabel}, ${still.widthPx}x${still.heightPx}px) at t=${String.format(Locale.US, "%.2f", sentSec)}s:"
                                                )
                                            }
                                        )
                                        add(
                                            buildJsonObject {
                                                put(
                                                    "inlineData",
                                                    buildJsonObject {
                                                        put("mimeType", "image/jpeg")
                                                        put("data", Base64.getEncoder().encodeToString(still.jpegBytes))
                                                    }
                                                )
                                                put(
                                                    "mediaResolution",
                                                    buildJsonObject {
                                                        put("level", request.keyframeMediaResolution.apiValue)
                                                    }
                                                )
                                            }
                                        )
                                    }

                                    // 5. Authoritative Kinematic JSON & Lifter Context (GEM-2, Section 9.4)
                                    add(
                                        buildJsonObject {
                                            put(
                                                "text",
                                                "AUTHORITATIVE ON-DEVICE KINEMATIC JSON:\n$dynamicContextText"
                                            )
                                        }
                                    )

                                    if (!repairInstruction.isNullOrBlank()) {
                                        add(
                                            buildJsonObject {
                                                put("text", "SCHEMA REPAIR INSTRUCTION: $repairInstruction")
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    )
                }
            )

            put(
                "generationConfig",
                buildJsonObject {
                    put("responseMimeType", "application/json")
                    put("responseSchema", GeminiContract.buildResponseSchemaJsonObject())
                    if (forceTemperatureZero) {
                        // GEM-4: Schema repair retry runs at temperature 0
                        put("temperature", 0.0)
                    }
                    if (!request.agenticVideoMode) {
                        put("mediaResolution", request.videoMediaResolution.apiValue)
                    }
                    put(
                        "thinkingConfig",
                        buildJsonObject {
                            put("thinkingLevel", request.thinkingLevel.apiValue)
                        }
                    )
                }
            )
        }
    }

    fun buildRedactedInspectorPreview(request: DebriefRequest): Pair<String, String> {
        val clipDurationSec = (request.timeMapping.sentDurationMs / 1000.0)
            .coerceIn(1.0, ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC)
        val promptText = GeminiDynamicPromptBuilder.buildUserContextText(
            GeminiDynamicPromptParams(
                liftDisplayName = request.liftType.displayName,
                variantDisplayName = request.kinematicPayload.variant,
                loadValue = request.kinematicPayload.load,
                loadUnitsSymbol = request.kinematicPayload.units,
                targetReps = request.kinematicPayload.repCount,
                lifterHeightCm = request.lifterHeightCm,
                experienceLevel = request.lifterExperienceLevel,
                coachNotes = request.lifterCoachNotes,
                framingStatus = request.kinematicPayload.framingStatus,
                sentClipDurationSec = clipDurationSec,
                wasClipCappedTo90Sec = (request.timeMapping.sentDurationMs / 1000.0) > ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC,
                sampledFps = request.samplingFps,
                kinematicJson = request.kinematicJson,
                previousDebriefs = request.previousDebriefContexts,
                customPromptAddendum = request.customPromptAddendum
            )
        )
        val previewJson = buildJsonObject {
            put("model", request.modelId)
            put("endpoint", ":streamGenerateContent?alt=sse")
            put(
                "videoMetadata",
                buildJsonObject {
                    if (!request.agenticVideoMode) put("fps", request.samplingFps)
                    put("endOffset", "${String.format(Locale.US, "%.2f", clipDurationSec)}s")
                    put("mediaProcessing", if (request.agenticVideoMode) "AGENTIC" else "STATIC")
                    put("videoMediaResolution", request.videoMediaResolution.apiValue)
                }
            )
            put("thinkingLevel", request.thinkingLevel.apiValue)
            put("keyframesCount", request.phaseStills.size)
            put("staticCoachingPrefixChars", GeminiContract.buildStaticCoachingPrefix().length)
        }.toString()
        return promptText to previewJson
    }
}

/**
 * Production REST implementation of GeminiClient using OkHttp with SSE streaming (GEM-1..19).
 */
class RealGeminiClient(
    private val apiKeyProvider: () -> String,
    private val clock: Clock = SystemClock,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta"
) : GeminiClient {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun generateDebrief(
        request: DebriefRequest,
        onSummaryReady: (String) -> Unit
    ): GeminiDebriefResponse = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        val requestJsonObj = GeminiRequestPayloadBuilder.buildGenerateContentJson(request)
        val requestBodyString = requestJsonObj.toString()

        if (apiKey.isBlank()) {
            val fallback = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
                liftType = request.liftType,
                ruleEvaluation = request.ruleEvaluation,
                segmentedReps = request.segmentedReps,
                timeMapping = request.timeMapping
            )
            onSummaryReady(fallback.summary)
            val validated = GeminiContract.validateAndParseReport(
                json.encodeToString(CoachReportDto.serializer(), fallback),
                request.timeMapping
            )
            return@withContext GeminiDebriefResponse(
                report = fallback,
                validatedIssues = validated.validatedIssues,
                rawResponseJson = json.encodeToString(CoachReportDto.serializer(), fallback),
                requestBodyJson = requestBodyString,
                usedGemini = false,
                modelUsed = "rules-only",
                timeToSummaryMs = 0L,
                totalLatencyMs = 0L,
                usageMetadata = UsageMetadata(0, 0)
            )
        }

        val startMs = clock.nowMs()
        var summaryEmittedAtMs: Long? = null

        var attempt = 0
        var repairNote: String? = null
        var lastFailedCandidateText: String? = null
        val maxAttempts = 2

        while (attempt < maxAttempts) {
            attempt += 1
            val summaryExtractor = StreamingSummaryExtractor()
            summaryEmittedAtMs = null
            val isRepairRetry = repairNote != null
            val currentPayload = if (!isRepairRetry) {
                requestBodyString
            } else {
                GeminiRequestPayloadBuilder.buildGenerateContentJson(
                    request = request,
                    repairInstruction = repairNote,
                    forceTemperatureZero = true // GEM-4: retry at temperature 0
                ).toString()
            }

            try {
                // GEM-17 & SEC-1: SSE streaming endpoint with API key in header (never in URL)
                val url = "$baseUrl/models/${request.modelId}:streamGenerateContent?alt=sse"
                val httpRequest = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", apiKey)
                    .header("Accept", "text/event-stream, application/json")
                    .post(currentPayload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                httpClient.newCall(httpRequest).execute().use { response ->
                    if (response.code == 429 || response.code in 500..599) {
                        if (attempt < maxAttempts) {
                            delay(500L * attempt)
                            continue
                        }
                    }
                    if (!response.isSuccessful) {
                        break
                    }

                    val body = response.body
                    val rawLines = mutableListOf<String>()
                    val streamedCandidateBuilder = StringBuilder()
                    var parsedAnySse = false
                    var latestUsage = UsageMetadata(0, 0)

                    body?.charStream()?.buffered()?.useLines { lines ->
                        for (line in lines) {
                            rawLines += line
                            val sseChunk = SseStreamChunkParser.parseSseLine(line)
                            if (sseChunk != null) {
                                parsedAnySse = true
                                if (sseChunk.textDelta.isNotEmpty()) {
                                    streamedCandidateBuilder.append(sseChunk.textDelta)
                                    val extracted = summaryExtractor.onChunk(sseChunk.textDelta)
                                    if (extracted != null && summaryEmittedAtMs == null) {
                                        summaryEmittedAtMs = clock.nowMs() - startMs
                                        onSummaryReady(extracted)
                                    }
                                }
                                sseChunk.usageMetadata?.let { latestUsage = it }
                            }
                        }
                    }

                    val (candidateText, usage) = if (parsedAnySse) {
                        streamedCandidateBuilder.toString() to latestUsage
                    } else {
                        val fullBodyStr = rawLines.joinToString("\n")
                        val pair = extractCandidateTextAndUsage(fullBodyStr)
                        // Feed non-SSE envelope response in chunks so summary callback still fires
                        val chunkStep = 32
                        var cursor = 0
                        while (cursor < pair.first.length) {
                            val end = minOf(pair.first.length, cursor + chunkStep)
                            val extracted = summaryExtractor.onChunk(pair.first.substring(cursor, end))
                            if (extracted != null && summaryEmittedAtMs == null) {
                                summaryEmittedAtMs = clock.nowMs() - startMs
                                onSummaryReady(extracted)
                            }
                            cursor = end
                        }
                        pair
                    }

                    val validation = GeminiContract.validateAndParseReport(candidateText, request.timeMapping)
                    val validReport = validation.report
                    if (validation.isValid && validReport != null) {
                        val totalMs = clock.nowMs() - startMs
                        if (summaryEmittedAtMs == null) {
                            summaryEmittedAtMs = totalMs
                            onSummaryReady(validReport.summary)
                        }
                        val resp = GeminiDebriefResponse(
                            report = validReport,
                            validatedIssues = validation.validatedIssues,
                            rawResponseJson = candidateText,
                            requestBodyJson = currentPayload,
                            usedGemini = true,
                            modelUsed = request.modelId,
                            timeToSummaryMs = summaryEmittedAtMs,
                            totalLatencyMs = totalMs,
                            usageMetadata = usage,
                            retryCount = attempt - 1
                        )
                        recordInspectorSnapshot(request, resp, clock.nowMs())
                        return@withContext resp
                    } else {
                        lastFailedCandidateText = candidateText
                        repairNote = "Previous JSON failed validation: ${validation.errors.joinToString("; ")}"
                    }
                }
            } catch (_: Exception) {
                if (attempt < maxAttempts) {
                    delay(300L)
                }
            }
        }

        // GEM-4 & GEM-8: Fall back to deterministic rules-only report if network/schema fails
        val fallback = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            liftType = request.liftType,
            ruleEvaluation = request.ruleEvaluation,
            segmentedReps = request.segmentedReps,
            timeMapping = request.timeMapping
        )
        if (summaryEmittedAtMs == null) {
            onSummaryReady(fallback.summary)
        }
        val fallbackJson = json.encodeToString(CoachReportDto.serializer(), fallback)
        val validatedFallback = GeminiContract.validateAndParseReport(fallbackJson, request.timeMapping)
        val fallbackResp = GeminiDebriefResponse(
            report = fallback,
            validatedIssues = validatedFallback.validatedIssues,
            rawResponseJson = fallbackJson,
            requestBodyJson = requestBodyString,
            usedGemini = false,
            modelUsed = "rules-only",
            timeToSummaryMs = clock.nowMs() - startMs,
            totalLatencyMs = clock.nowMs() - startMs,
            usageMetadata = UsageMetadata(0, 0),
            retryCount = attempt,
            schemaFailedRawOutput = lastFailedCandidateText
        )
        recordInspectorSnapshot(request, fallbackResp, clock.nowMs())
        fallbackResp
    }

    override suspend fun checkApiKeyValidity(apiKey: String, modelId: String): Boolean = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) return@withContext false
        return@withContext try {
            val payload = """{"contents":[{"parts":[{"text":"Reply OK"}]}]}"""
            val req = Request.Builder()
                .url("$baseUrl/models/$modelId:generateContent")
                .header("x-goog-api-key", cleanKey)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun extractCandidateTextAndUsage(rawEnvelopeJson: String): Pair<String, UsageMetadata> {
        return try {
            val root = json.parseToJsonElement(rawEnvelopeJson).jsonObject
            val candidates = root["candidates"]?.jsonArray
            val parts = candidates?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
            val nonThoughtText = parts?.mapNotNull { el ->
                val obj = el.jsonObject
                val isThought = obj["thought"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
                if (!isThought) obj["text"]?.jsonPrimitive?.content else null
            }?.joinToString("")?.takeIf { it.isNotEmpty() } ?: rawEnvelopeJson

            val usageObj = root["usageMetadata"]?.jsonObject
            val usage = if (usageObj != null) {
                UsageMetadata(
                    promptTokenCount = usageObj["promptTokenCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    candidatesTokenCount = usageObj["candidatesTokenCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    thoughtsTokenCount = usageObj["thoughtsTokenCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    cachedContentTokenCount = usageObj["cachedContentTokenCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                )
            } else {
                UsageMetadata(0, 0)
            }
            nonThoughtText to usage
        } catch (_: Exception) {
            rawEnvelopeJson to UsageMetadata(0, 0)
        }
    }
}

private fun recordInspectorSnapshot(
    request: DebriefRequest,
    response: GeminiDebriefResponse,
    nowMs: Long
) {
    val (dynamicPrompt, previewJson) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(request)
    val clipDurationSec = (request.timeMapping.sentDurationMs / 1000.0)
        .coerceIn(1.0, ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC)
    GeminiInspectorStore.record(
        GeminiInspectorSnapshot(
            setId = request.setId,
            timestampMs = nowMs,
            modelId = request.modelId,
            samplingFps = request.samplingFps,
            videoMediaResolution = request.videoMediaResolution.apiValue,
            thinkingLevel = request.thinkingLevel.apiValue,
            agenticVideoMode = request.agenticVideoMode,
            sentVideoDurationSec = clipDurationSec,
            keyframeSummaries = request.phaseStills.map { still ->
                val sentSec = request.timeMapping.rawToSentMs(still.rawTimestampMs) / 1000.0
                "Rep ${still.repNumber} • ${still.phaseLabel} (${still.widthPx}x${still.heightPx}px @ ${String.format(Locale.US, "%.2f", sentSec)}s)"
            },
            dynamicPromptText = dynamicPrompt,
            redactedRequestPreviewJson = previewJson,
            rawResponseText = response.rawResponseJson,
            schemaFailedRawOutput = response.schemaFailedRawOutput,
            usedGemini = response.usedGemini,
            timeToSummaryMs = response.timeToSummaryMs,
            totalLatencyMs = response.totalLatencyMs,
            usageMetadata = response.usageMetadata
        )
    )
}

@Serializable
data class RecordedGeminiFixture(
    val setId: Long,
    val modelUsed: String,
    val requestBodyJson: String,
    val rawResponseJson: String
)

/**
 * TEST-3: Wraps RealGeminiClient and writes the request and raw response to a fixture file.
 */
class RecordingGeminiClient(
    private val delegate: GeminiClient,
    private val outputDirectory: File
) : GeminiClient {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    override suspend fun generateDebrief(
        request: DebriefRequest,
        onSummaryReady: (String) -> Unit
    ): GeminiDebriefResponse {
        val resp = delegate.generateDebrief(request, onSummaryReady)
        runCatching {
            outputDirectory.mkdirs()
            val file = File(outputDirectory, "gemini_fixture_set_${request.setId}.json")
            file.writeText(
                json.encodeToString(
                    RecordedGeminiFixture.serializer(),
                    RecordedGeminiFixture(
                        setId = request.setId,
                        modelUsed = resp.modelUsed,
                        requestBodyJson = resp.requestBodyJson,
                        rawResponseJson = resp.rawResponseJson
                    )
                )
            )
        }
        return resp
    }

    override suspend fun checkApiKeyValidity(apiKey: String, modelId: String): Boolean =
        delegate.checkApiKeyValidity(apiKey, modelId)
}

enum class FakeGeminiBehavior {
    VALID_FROM_KINEMATICS,
    MISSING_REQUIRED_FIELDS_THEN_REPAIR,
    ALWAYS_INVALID_SCHEMA_FALLBACK_RULES,
    OUT_OF_RANGE_TIMESTAMPS,
    SAFETY_FLAG_TRIGGERED,
    STREAMING_SPLIT_MID_SUMMARY,
    HTTP_429_RETRY_THEN_SUCCESS,
    HTTP_500_FALLBACK_RULES,
    TIMEOUT_FALLBACK_RULES,
    VISUAL_ONLY_FAULT_ADDED,
    DISAGREEMENT_WITH_MEASUREMENTS
}

/**
 * TEST-3 & Section 15.2 (#3): Deterministic FakeGeminiClient that inspects the request,
 * records every request for assertions, and supports failure injection across all schema
 * and network failure modes.
 */
class FakeGeminiClient(
    var behavior: FakeGeminiBehavior = FakeGeminiBehavior.VALID_FROM_KINEMATICS,
    private val clock: Clock = SystemClock
) : GeminiClient {

    private val json = Json { prettyPrint = false; encodeDefaults = true }
    val recordedRequests = mutableListOf<DebriefRequest>()
    val recordedRequestJsons = mutableListOf<JsonObject>()
    var callCount: Int = 0
        private set

    override suspend fun generateDebrief(
        request: DebriefRequest,
        onSummaryReady: (String) -> Unit
    ): GeminiDebriefResponse {
        callCount += 1
        recordedRequests += request
        val reqJson = GeminiRequestPayloadBuilder.buildGenerateContentJson(request)
        recordedRequestJsons += reqJson
        val reqJsonString = reqJson.toString()

        val baseReport = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            liftType = request.liftType,
            ruleEvaluation = request.ruleEvaluation,
            segmentedReps = request.segmentedReps,
            timeMapping = request.timeMapping
        )

        return when (behavior) {
            FakeGeminiBehavior.VALID_FROM_KINEMATICS -> {
                val raw = json.encodeToString(CoachReportDto.serializer(), baseReport)
                emitInStreamingChunks(raw, chunkSize = 24, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = baseReport,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 320L,
                    totalLatencyMs = 1450L,
                    usageMetadata = UsageMetadata(
                        promptTokenCount = 10_400,
                        candidatesTokenCount = 310,
                        thoughtsTokenCount = 1_200,
                        cachedContentTokenCount = 6_400
                    )
                )
            }

            FakeGeminiBehavior.STREAMING_SPLIT_MID_SUMMARY -> {
                // Split right in the middle of the "summary" key and string value
                val raw = json.encodeToString(CoachReportDto.serializer(), baseReport)
                emitInStreamingChunks(raw, chunkSize = 5, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = baseReport,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 280L,
                    totalLatencyMs = 1200L,
                    usageMetadata = UsageMetadata(promptTokenCount = 9800, candidatesTokenCount = 290, cachedContentTokenCount = 6200)
                )
            }

            FakeGeminiBehavior.OUT_OF_RANGE_TIMESTAMPS -> {
                val outOfRangeIssue = CoachReportIssueDto(
                    id = "DL-7",
                    title = "Hips rise early off floor",
                    severity = 2,
                    source = IssueSource.BOTH,
                    confidence = 0.88,
                    reps = listOf(1),
                    timestamps = listOf(IssueTimestampRangeDto(startSec = -4.5, endSec = 999.0)),
                    whatISee = "Hips rose faster than shoulders off the floor.",
                    whyItMatters = "Increases lumbar shear and reduces knee extension leverage.",
                    correctionCue = "Push the floor away; chest and hips rise together.",
                    drill = "Paused deadlifts 2 cm off the floor."
                )
                val reportWithOor = baseReport.copy(issues = listOf(outOfRangeIssue))
                val raw = json.encodeToString(CoachReportDto.serializer(), reportWithOor)
                emitInStreamingChunks(raw, chunkSize = 30, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = reportWithOor,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 300L,
                    totalLatencyMs = 1300L,
                    usageMetadata = UsageMetadata(promptTokenCount = 9500, candidatesTokenCount = 300)
                )
            }

            FakeGeminiBehavior.SAFETY_FLAG_TRIGGERED -> {
                val unsafeReport = baseReport.copy(
                    overallQuality = OverallQuality.UNSAFE,
                    safetyFlag = true,
                    safetyReason = "Severe lumbar flexion observed under load on reps 2 and 3. Reduce load and consult a qualified coach."
                )
                val raw = json.encodeToString(CoachReportDto.serializer(), unsafeReport)
                emitInStreamingChunks(raw, chunkSize = 30, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = unsafeReport,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 250L,
                    totalLatencyMs = 1100L,
                    usageMetadata = UsageMetadata(promptTokenCount = 9500, candidatesTokenCount = 300)
                )
            }

            FakeGeminiBehavior.VISUAL_ONLY_FAULT_ADDED -> {
                val visualIssue = CoachReportIssueDto(
                    id = "DL-12",
                    title = "Lumbar flexion off the floor",
                    severity = 3,
                    source = IssueSource.VISUAL,
                    confidence = 0.84,
                    reps = listOf(1),
                    timestamps = listOf(IssueTimestampRangeDto(startSec = 0.5, endSec = 2.2)),
                    whatISee = "Lower back rounded visibly during the first 150 ms of the pull.",
                    whyItMatters = "Spinal flexion under load increases disc and ligament stress.",
                    correctionCue = "Brace hard and lock lats before pulling.",
                    drill = "3-second eccentric tempo deadlifts at 65%."
                )
                val reportWithVisual = baseReport.copy(issues = (listOf(visualIssue) + baseReport.issues).take(3))
                val raw = json.encodeToString(CoachReportDto.serializer(), reportWithVisual)
                emitInStreamingChunks(raw, chunkSize = 30, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = reportWithVisual,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 290L,
                    totalLatencyMs = 1250L,
                    usageMetadata = UsageMetadata(promptTokenCount = 9600, candidatesTokenCount = 320)
                )
            }

            FakeGeminiBehavior.MISSING_REQUIRED_FIELDS_THEN_REPAIR,
            FakeGeminiBehavior.HTTP_429_RETRY_THEN_SUCCESS -> {
                if (clock is com.example.formcoach.core.time.FakeClock) {
                    clock.advanceByMs(500L)
                }
                val raw = json.encodeToString(CoachReportDto.serializer(), baseReport)
                emitInStreamingChunks(raw, chunkSize = 28, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = baseReport,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 600L,
                    totalLatencyMs = 1800L,
                    usageMetadata = UsageMetadata(promptTokenCount = 10_000, candidatesTokenCount = 300),
                    retryCount = 1
                )
            }

            FakeGeminiBehavior.ALWAYS_INVALID_SCHEMA_FALLBACK_RULES,
            FakeGeminiBehavior.HTTP_500_FALLBACK_RULES,
            FakeGeminiBehavior.TIMEOUT_FALLBACK_RULES -> {
                onSummaryReady(baseReport.summary)
                val raw = json.encodeToString(CoachReportDto.serializer(), baseReport)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                val failedRaw = if (behavior == FakeGeminiBehavior.ALWAYS_INVALID_SCHEMA_FALLBACK_RULES) {
                    """{"broken_schema": true, "issues": ["not_an_object"]}"""
                } else null
                GeminiDebriefResponse(
                    report = baseReport,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = false,
                    modelUsed = "rules-only",
                    timeToSummaryMs = 50L,
                    totalLatencyMs = 50L,
                    usageMetadata = UsageMetadata(0, 0),
                    validationErrors = listOf("Fallback to rules-only triggered by ${behavior.name}"),
                    retryCount = 1,
                    schemaFailedRawOutput = failedRaw
                )
            }

            FakeGeminiBehavior.DISAGREEMENT_WITH_MEASUREMENTS -> {
                val disagreeReport = baseReport.copy(
                    disagreementWithMeasurements = "Model visually observed slight knee valgus on rep 2 despite clean 2D sagittal measurements."
                )
                val raw = json.encodeToString(CoachReportDto.serializer(), disagreeReport)
                emitInStreamingChunks(raw, chunkSize = 28, onSummaryReady)
                val validated = GeminiContract.validateAndParseReport(raw, request.timeMapping)
                GeminiDebriefResponse(
                    report = disagreeReport,
                    validatedIssues = validated.validatedIssues,
                    rawResponseJson = raw,
                    requestBodyJson = reqJsonString,
                    usedGemini = true,
                    modelUsed = request.modelId,
                    timeToSummaryMs = 310L,
                    totalLatencyMs = 1320L,
                    usageMetadata = UsageMetadata(promptTokenCount = 9600, candidatesTokenCount = 315)
                )
            }
        }.also { resp ->
            recordInspectorSnapshot(request, resp, clock.nowMs())
        }
    }

    override suspend fun checkApiKeyValidity(apiKey: String, modelId: String): Boolean {
        return apiKey.isNotBlank()
    }

    private fun emitInStreamingChunks(
        fullJson: String,
        chunkSize: Int,
        onSummaryReady: (String) -> Unit
    ) {
        val extractor = StreamingSummaryExtractor()
        var idx = 0
        while (idx < fullJson.length) {
            val end = minOf(fullJson.length, idx + chunkSize)
            val summary = extractor.onChunk(fullJson.substring(idx, end))
            if (summary != null) {
                onSummaryReady(summary)
            }
            idx = end
        }
    }
}
