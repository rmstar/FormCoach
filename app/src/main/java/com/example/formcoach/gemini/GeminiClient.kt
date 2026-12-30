package com.example.formcoach.gemini

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.gemini.CoachReportIssueDto
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.IssueSource
import com.example.formcoach.core.gemini.IssueTimestampRangeDto
import com.example.formcoach.core.gemini.KinematicSetPayload
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.PhaseStillSelector
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.gemini.PlateLocatorRequest
import com.example.formcoach.core.gemini.PlateLocatorResponse
import com.example.formcoach.core.gemini.CameraCheckContract
import com.example.formcoach.core.gemini.CameraCheckRequest
import com.example.formcoach.core.gemini.CameraCheckResponse
import com.example.formcoach.core.gemini.CameraCheckResult
import com.example.formcoach.core.gemini.PlateSizeRequest
import com.example.formcoach.core.gemini.PlateSizeResponse
import com.example.formcoach.core.gemini.PlateSizeResult
import com.example.formcoach.core.gemini.PostRepEnrichmentContract
import com.example.formcoach.core.gemini.PostRepEnrichmentDto
import com.example.formcoach.core.gemini.PreviousSetContext
import com.example.formcoach.core.gemini.SquatDepthContext
import com.example.formcoach.core.gemini.SseStreamChunkParser
import com.example.formcoach.core.gemini.StreamingSummaryExtractor
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.gemini.ValidatedIssue
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.rules.SetRuleEvaluation
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import com.example.formcoach.core.state.SegmentedRep
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.pipeline.ExtractedPhaseStill
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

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
    val timeMapping: RecordingTimeMapping,
    val ruleEvaluation: SetRuleEvaluation,
    val segmentedReps: List<SegmentedRep>,
    val lifterHeightCm: Double = 175.0,
    val lifterExperienceLevel: String = "INTERMEDIATE",
    val lifterCoachNotes: String = "",
    /**
     * S2S-2: the set this one is compared with (the set right before it by the owner's rule, with what its own
     * AI review said); null when there is none. It is written into the request once, in the set context.
     */
    val previousSet: PreviousSetContext? = null,
    val customPromptAddendum: String? = null,
    /**
     * DPT-3 / GEM-2: the lifter's squat depth standard and whether the phone measured depth; null for every lift
     * but the squat. Written into the request once, after the kinematic JSON.
     */
    val squatDepth: SquatDepthContext? = null,
    /** SEG-2 count-only fallback: reps counted without measurements (0 = not used); only shapes the rules-only fallback text. */
    val countOnlyRepCount: Int = 0,
    /** Set for a poorly tracked set: fraction of the set in which the lifter was not tracked. */
    val countOnlyLostTrackingFraction: Double? = null,
    /** GEM-18: trimmed videos at or above this size (MB) use Gemini Files API resumable upload first. */
    val filesApiMinFileMb: Double = ThresholdConfig.DEFAULTS.gemFilesApiMinFileMb,
    /** GEM-3 (M_DEPTH3): max extracted phase stills attached to the request (`gemMaxPhaseStills`). */
    val maxPhaseStills: Int = ThresholdConfig.DEFAULTS.maxPhaseStills,
    /** At set end the pipeline announces the local fallback after the final plate count is known. */
    val deferRulesOnlySummary: Boolean = false,
    /** CUE-12 / GEM-11 (M_FB1): recent thumbs-down counts per faultId for this lift; omitted from prompt when empty. */
    val deprioritizedFaultIds: Map<String, Int> = emptyMap(),
    /** GEM-2 / CUE-7 (M_HYBRID1, ADR 17): true while debrief requests use the calibrated hybrid prompt & compact JSON. */
    val calibratedHybridPrompt: Boolean = ThresholdConfig.DEFAULTS.calibratedHybridPromptEnabled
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
    val schemaFailedRawOutput: String? = null,
    /** GEM-8: how long each request attempt took, in order; a stalled attempt shows as one long entry. */
    val attemptDurationsMs: List<Long> = emptyList()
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
data class PostRepEnrichmentRequest(
    val setId: Long,
    val repNumber: Int,
    val liftType: LiftType,
    val variantDisplayName: String,
    val modelId: String = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID,
    val keyframeMediaResolution: MediaResolution = MediaResolution.MEDIUM,
    val repMetricsJson: String,
    val faultFlagsSummary: String,
    val keyframes: List<ExtractedPhaseStill>
)

data class PostRepEnrichmentResponse(
    val rawResponseJson: String,
    val enrichment: PostRepEnrichmentDto?,
    val isValid: Boolean,
    val latencyMs: Long,
    val usageMetadata: UsageMetadata = UsageMetadata(0, 0),
    val validationErrors: List<String> = emptyList()
)

interface GeminiClient {
    suspend fun generateDebrief(
        request: DebriefRequest,
        onSummaryReady: (String) -> Unit = {}
    ): GeminiDebriefResponse

    suspend fun enrichCompletedRep(
        request: PostRepEnrichmentRequest
    ): PostRepEnrichmentResponse

    suspend fun checkApiKeyValidity(
        apiKey: String,
        modelId: String = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID
    ): Boolean

    /** ASK-3/ASK-4: answers one follow-up question about a feedback card. */
    suspend fun askFollowUp(request: FollowUpRequest): FollowUpResponse

    /** PLT-1: locates the barbell's closest 45 cm weight plate on a single JPEG frame. */
    suspend fun locateBarbellPlate(request: PlateLocatorRequest): PlateLocatorResponse

    /** PLT-13 / PLT-23 (M_PSZ3, ADR 18): visually estimates the diameter (cm) of a cyan-highlighted plate box. */
    suspend fun sizeBarbellPlate(request: PlateSizeRequest): PlateSizeResponse

    /** TRK-2 / TRK-3 (M_TRK3, ADR 24): inspects one pre-set preview JPEG when MediaPipe returns NO_LIFTER. */
    suspend fun checkCameraFraming(request: CameraCheckRequest): CameraCheckResponse
}

object RulesOnlyReportBuilder {
    /** PLT-16: plate tracking measures travel and speed, not joint angles or quality of form. */
    fun withPlateMeasurement(
        report: CoachReportDto,
        liftType: LiftType,
        plateRepCount: Int,
        bodyRepCount: Int
    ): CoachReportDto {
        val unit = if (plateRepCount == 1) "rep" else "reps"
        val measurement = "Measured $plateRepCount ${liftType.displayName.lowercase()} $unit from the barbell plate."
        val detail = when {
            bodyRepCount == 0 -> " Body tracking couldn't check your form."
            bodyRepCount < plateRepCount -> " Body tracking couldn't check every rep."
            else -> report.issues.firstOrNull()?.let { " Correction cue: ${it.correctionCue}" }.orEmpty()
        }
        return report.copy(
            summary = (measurement + detail).take(240),
            // Review infers form praise when this list is empty. Give it only a verifiable fact
            // when the plate and pose counts differ, not credit for unmeasured form.
            positives = if (bodyRepCount == plateRepCount) report.positives else listOf(
                "Bar speed was measured for $plateRepCount $unit."
            ),
            nextSetFocus = if (bodyRepCount == 0 && report.cameraFeedback.isNullOrBlank()) {
                "Keep your full body in view for form checks."
            } else report.nextSetFocus
        )
    }

    /** PLT-22: plate reached a frame edge during counted reps; keep count, leave out speed/travel. */
    fun withPlateCountOnly(
        report: CoachReportDto,
        liftType: LiftType,
        plateRepCount: Int
    ): CoachReportDto {
        val unit = if (plateRepCount == 1) "rep" else "reps"
        val summary = "Counted $plateRepCount ${liftType.displayName.lowercase()} $unit from the barbell plate. " +
            "The plate reached the edge of the frame, so bar speed and travel were left out."
        return report.copy(
            summary = summary.take(240),
            positives = listOf("Counted $plateRepCount $unit from the barbell plate."),
            nextSetFocus = if (report.cameraFeedback.isNullOrBlank()) {
                "Step back or tilt the phone so the whole plate stays in frame."
            } else report.nextSetFocus
        )
    }

    /**
     * SEG-2 count-only fallback: the reps were counted, but nothing about them was measured. The report says
     * so plainly and tells the lifter how to film the next set; it never praises or criticises form.
     */
    fun buildCountOnlyReport(
        liftType: LiftType,
        countOnlyRepCount: Int,
        detectedVariant: String? = null,
        lostTrackingFraction: Double? = null
    ): CoachReportDto {
        val guide = FramingEvaluator.cameraSetupGuideFor(liftType)
        val repWord = if (countOnlyRepCount == 1) "rep" else "reps"
        val liftName = liftType.displayName.lowercase()
        val summary = if (lostTrackingFraction != null) {
            // Poorly tracked set: reps done while nothing was tracked are not in the count
            val lostPct = (lostTrackingFraction * 100.0).roundToInt()
            "Counted $countOnlyRepCount $liftName $repWord, but the camera lost sight of you for about $lostPct% of the " +
                "set, so some reps may be missing. Bar speed and form checks weren't possible."
        } else if (liftType == LiftType.BENCH_PRESS) {
            "Counted $countOnlyRepCount $liftName $repWord. Bar speed and form checks " +
                "weren't possible because the camera lost sight of your arm during the reps."
        } else {
            // The reason is given with the set (FB-7 / OPS-5); it is not always a hidden arm.
            "Counted $countOnlyRepCount $liftName $repWord. Bar speed and form checks weren't possible for this set."
        }
        return CoachReportDto(
            summary = summary.take(240),
            overallQuality = OverallQuality.CLEAN,
            issues = emptyList(),
            positives = emptyList(),
            nextSetFocus = ("Next set, film from the side at ${guide.heightRecommendation.replaceFirstChar { it.lowercase() }}, " +
                "${guide.distanceRecommendation}.").take(200),
            progressVsPrevious = null,
            disagreementWithMeasurements = null,
            cameraFeedback = countOnlyCameraFeedback(lostTrackingFraction != null).take(160),
            safetyFlag = false,
            safetyReason = null,
            detectedVariant = detectedVariant
        )
    }

    const val COUNT_ONLY_CAMERA_FEEDBACK: String =
        "The camera lost sight of your arm during the reps. Keep plates and rack posts out of the line between the camera and your shoulder."

    const val COUNT_ONLY_LOST_LIFTER_CAMERA_FEEDBACK: String =
        "The camera kept losing sight of you. Keep rack posts and plates out of the line between the camera and your body."

    fun countOnlyCameraFeedback(lifterWasLost: Boolean): String =
        if (lifterWasLost) COUNT_ONLY_LOST_LIFTER_CAMERA_FEEDBACK else COUNT_ONLY_CAMERA_FEEDBACK

    /**
     * GEM-8: Deterministic rules-only fallback report when offline, no API key, or Gemini fails after retry.
     */
    fun buildRulesOnlyFallbackReport(
        liftType: LiftType,
        ruleEvaluation: SetRuleEvaluation,
        segmentedReps: List<SegmentedRep>,
        timeMapping: RecordingTimeMapping,
        detectedVariant: String? = null,
        countOnlyRepCount: Int = 0,
        countOnlyLostTrackingFraction: Double? = null
    ): CoachReportDto {
        val countedReps = segmentedReps.filter { it.counted && !it.isFailedRep }
        val repCount = countedReps.size
        if (repCount == 0 && countOnlyRepCount > 0) {
            return buildCountOnlyReport(liftType, countOnlyRepCount, detectedVariant, countOnlyLostTrackingFraction)
        }
        val lastRepNum = countedReps.lastOrNull()?.repNumber ?: 1
        val allFaultsByRep = ruleEvaluation.repEvaluations.flatMap { repEval ->
            repEval.faults.map { repEval.repNumber to it }
        } + ruleEvaluation.setLevelFaults.map { lastRepNum to it }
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
            val consensusMeasured = FaultDisplayNames.consensusMeasuredValueForFault(
                faultId,
                pairs.map { it.second.measuredValue }
            )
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

            val plainTitle = FaultDisplayNames.directionalTitleFor(
                faultIdOrTitle = faultId,
                measuredValue = consensusMeasured
            ).take(60)
            val plainCue = FaultDisplayNames.directionalCueFor(
                faultId = faultId,
                measuredValue = consensusMeasured,
                fallbackCue = CueLibrary.spokenBetweenRepCueFor(faultId, consensusMeasured)
            )
            val plainObservation = FaultDisplayNames.plainEnglishObservation(
                faultId = faultId,
                measuredValue = consensusMeasured,
                affectedReps = affectedReps.ifEmpty { listOf(1) }
            )

            CoachReportIssueDto(
                id = faultId,
                title = plainTitle,
                severity = pairs.maxOf { it.second.severity }.coerceIn(1, 3),
                source = IssueSource.MEASURED,
                confidence = sampleFault.confidence.coerceIn(0.0, 1.0),
                reps = affectedReps.ifEmpty { listOf(1) },
                timestamps = timestampRanges.ifEmpty {
                    listOf(IssueTimestampRangeDto(0.5, 2.0))
                },
                whatISee = plainObservation,
                whyItMatters = FaultDisplayNames.whyItMattersFor(faultId, consensusMeasured).take(240),
                correctionCue = plainCue,
                drill = (cueEntry?.drill ?: "Controlled tempo reps at 70% working weight.").take(120)
            )
        }

        val repWord = if (repCount == 1) "rep" else "reps"
        val summary = when {
            repCount == 0 ->
                "No completed ${liftType.displayName.lowercase()} reps were detected in this clip. Keep your full body from head to feet visible in frame."
            issues.isEmpty() ->
                "Completed $repCount strong ${liftType.displayName.lowercase()} $repWord with clean alignment, steady tempo, and solid lockout."
            else -> {
                val primaryCue = issues.first().correctionCue
                "Completed $repCount ${liftType.displayName.lowercase()} $repWord with solid effort. Correction cue: $primaryCue"
            }
        }.take(240)

        val overallQuality = when {
            issues.isEmpty() -> OverallQuality.CLEAN
            issues.any { it.severity >= 3 } -> OverallQuality.NEEDS_WORK
            else -> OverallQuality.MINOR_ISSUES
        }

        val allDetectedFaultIds = (groupedByFaultId.keys + ruleEvaluation.setLevelFaults.map { it.faultId }).toSet()
        // DPT-4 / M_CUE2 / M_RDL2: unmeasured squat checks and top-start RDLs are not praised for skipped checks
        val notMeasuredFaultIds = buildSet {
            if (ruleEvaluation.repEvaluations.any { SquatDepthNotMeasured.appliesTo(it.notEvaluated) }) {
                add(SquatDepthNotMeasured.FAULT_ID)
            }
            if (ruleEvaluation.repEvaluations.any { SquatHeelsNotMeasured.appliesTo(it.notEvaluated) }) {
                add(SquatHeelsNotMeasured.FAULT_ID)
            }
            if (ruleEvaluation.repEvaluations.any { SquatLockoutNotMeasured.appliesTo(it.notEvaluated) }) {
                add(SquatLockoutNotMeasured.FAULT_ID)
            }
            if (ruleEvaluation.repEvaluations.any { r -> r.notEvaluated.any { it.reason == RulesEngine.COUNTED_FROM_TOP_REASON } }) {
                add(RulesEngine.COUNTED_FROM_TOP_NOT_EVALUATED_ID)
            }
            val countedRuleReps = ruleEvaluation.repEvaluations.filter { it.counted }
            if (countedRuleReps.isNotEmpty()) {
                for (fid in listOf("DL-6", "DL-7", "DL-9", "DL-10", "SQ-2", "BP-4", "BP-5", "BP-7", "OP-1", "OP-3", "OP-5")) {
                    if (countedRuleReps.all { r -> r.notEvaluated.any { it.faultId.equals(fid, ignoreCase = true) } }) {
                        add(fid)
                    }
                }
            }
        }
        val positives = FaultDisplayNames.positiveHighlightsForSet(
            liftType = liftType,
            repCount = repCount,
            detectedFaultIds = allDetectedFaultIds,
            notMeasuredFaultIds = notMeasuredFaultIds
        )

        val nextFocus = issues.firstOrNull()?.let {
            "On your next set, focus on: ${it.correctionCue}"
        } ?: "Keep the same controlled setup, bar path, and tall lockout on your next set."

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
            safetyReason = null,
            detectedVariant = detectedVariant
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
        forceTemperatureZero: Boolean = false,
        uploadedVideoFileUri: String? = null
    ): JsonObject {
        val videoByteLen = if (request.trimmedVideoFile.exists()) request.trimmedVideoFile.length() else 0L
        val cleanUploadedUri = uploadedVideoFileUri?.trim()?.takeIf { it.isNotEmpty() }
        // GEM-3 (M_DEPTH3): on Files API uploads the JSON body carries no inline video bytes, so never drop
        // phase stills at 12 MB; select up to maxPhaseStills prioritizing every rep's bottom still first.
        val effectiveStills = PhaseStillSelector.selectIndices(
            items = request.phaseStills,
            phaseLabelOf = { it.phaseLabel },
            videoByteLen = videoByteLen,
            usesFilesApi = cleanUploadedUri != null,
            maxPhaseStills = request.maxPhaseStills
        ).map { request.phaseStills[it] }
        val videoBase64 = if (cleanUploadedUri != null) {
            ""
        } else {
            val videoBytes = if (request.trimmedVideoFile.exists()) {
                request.trimmedVideoFile.readBytes()
            } else {
                ByteArray(0)
            }
            Base64.getEncoder().encodeToString(videoBytes)
        }
        val rawSentDurationSec = (request.timeMapping.sentDurationMs / 1000.0).coerceAtLeast(1.0)
        // GEM-3: Never send > 90 seconds of video in one request
        val wasCappedTo90Sec = rawSentDurationSec > ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC
        val clipDurationSec = rawSentDurationSec.coerceAtMost(ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC)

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
                cameraFollow = request.kinematicPayload.cameraFollow,
                sentClipDurationSec = clipDurationSec,
                wasClipCappedTo90Sec = wasCappedTo90Sec,
                sampledFps = request.samplingFps,
                kinematicJson = request.kinematicJson,
                previousSet = request.previousSet,
                customPromptAddendum = request.customPromptAddendum,
                squatDepth = request.squatDepth,
                deprioritizedFaultIds = request.deprioritizedFaultIds,
                calibratedHybridPrompt = request.calibratedHybridPrompt
            )
        )

        return buildJsonObject {
            // GEM-19 (M_COST1): Fixed coaching instructions sent once as systemInstruction (not repeated in user parts).
            put(
                "systemInstruction",
                buildJsonObject {
                    put(
                        "parts",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("text", GeminiContract.buildStaticCoachingPrefix(request.calibratedHybridPrompt))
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
                                    // 1. Trimmed set video with EXPLICIT sampling fps & mediaResolution (GEM-3, GEM-5, GEM-15, GEM-18)
                                    add(
                                        buildJsonObject {
                                            if (cleanUploadedUri != null) {
                                                put(
                                                    "fileData",
                                                    buildJsonObject {
                                                        put("mimeType", "video/mp4")
                                                        put("fileUri", cleanUploadedUri)
                                                    }
                                                )
                                            } else {
                                                put(
                                                    "inlineData",
                                                    buildJsonObject {
                                                        put("mimeType", "video/mp4")
                                                        put("data", videoBase64)
                                                    }
                                                )
                                            }
                                            put(
                                                "videoMetadata",
                                                buildJsonObject {
                                                    if (!request.agenticVideoMode) {
                                                        // GEM-3 / AGENTS.md Rule 5: ALWAYS set fps explicitly in static mode!
                                                        // (v1beta forbids startOffset/endOffset when mediaProcessing == AGENTIC)
                                                        put("fps", request.samplingFps)
                                                        put("startOffset", "0s")
                                                        put("endOffset", "${String.format(Locale.US, "%.2f", clipDurationSec)}s")
                                                    }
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
                                    for (still in effectiveStills) {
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
            // GEM-19 (M_COST1): opt out of paid implicit cache writes on Gemini 4 models (1.25x surcharge from 2027-01-12).
            put("cacheControl", GeminiContract.buildCacheControlOffJson())
        }
    }

    /** GEM-8: count the JPEGs selected for the planned upload, not every still decoded. */
    fun plannedStillCount(
        video: File,
        stills: List<ExtractedPhaseStill>,
        filesApiMinFileMb: Double,
        maxPhaseStills: Int
    ): Int {
        val bytes = video.length()
        val usesFilesApi = filesApiMinFileMb > 0.0 && bytes >= (filesApiMinFileMb * 1024.0 * 1024.0).toLong()
        return PhaseStillSelector.selectIndices(stills, { it.phaseLabel }, bytes, usesFilesApi, maxPhaseStills).size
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
                cameraFollow = request.kinematicPayload.cameraFollow,
                sentClipDurationSec = clipDurationSec,
                wasClipCappedTo90Sec = (request.timeMapping.sentDurationMs / 1000.0) > ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC,
                sampledFps = request.samplingFps,
                kinematicJson = request.kinematicJson,
                previousSet = request.previousSet,
                customPromptAddendum = request.customPromptAddendum,
                squatDepth = request.squatDepth,
                deprioritizedFaultIds = request.deprioritizedFaultIds,
                calibratedHybridPrompt = request.calibratedHybridPrompt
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
            val previewStillsCount = plannedStillCount(
                request.trimmedVideoFile, request.phaseStills, request.filesApiMinFileMb, request.maxPhaseStills
            )
            put("thinkingLevel", request.thinkingLevel.apiValue)
            put("cacheControlMode", GeminiContract.CACHE_CONTROL_MODE_OFF)
            put("calibratedHybridPrompt", request.calibratedHybridPrompt)
            put("keyframesCount", previewStillsCount)
            put("staticCoachingPrefixChars", GeminiContract.buildStaticCoachingPrefix(request.calibratedHybridPrompt).length)
        }.toString()
        return promptText to previewJson
    }
}

/**
 * GEM-18: Resumable Files API upload metadata for videos sent by `fileData.fileUri` instead of base64 inlineData.
 */
internal data class UploadedGeminiFile(
    val name: String,
    val uri: String
)

/**
 * Production REST implementation of GeminiClient using OkHttp with SSE streaming (GEM-1..19).
 */
class RealGeminiClient(
    private val apiKeyProvider: () -> String,
    private val clock: Clock = SystemClock,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(ThresholdConfig.GEMINI_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .writeTimeout(ThresholdConfig.GEMINI_WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(ThresholdConfig.GEMINI_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    private val filesApiPollDelayMs: Long = 1_500L,
    private val filesApiMaxPollAttempts: Int = 30,
    private val transientRetryDelaysMs: List<Long> = listOf(2_000L, 5_000L)
) : GeminiClient {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun generateDebrief(
        request: DebriefRequest,
        onSummaryReady: (String) -> Unit
    ): GeminiDebriefResponse = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()

        if (apiKey.isBlank()) {
            val fallback = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
                liftType = request.liftType,
                ruleEvaluation = request.ruleEvaluation,
                segmentedReps = request.segmentedReps,
                timeMapping = request.timeMapping,
                countOnlyRepCount = request.countOnlyRepCount,
                countOnlyLostTrackingFraction = request.countOnlyLostTrackingFraction
            )
            if (!request.deferRulesOnlySummary) onSummaryReady(fallback.summary)
            val validated = GeminiContract.validateAndParseReport(
                json.encodeToString(CoachReportDto.serializer(), fallback),
                request.timeMapping
            )
            return@withContext GeminiDebriefResponse(
                report = fallback,
                validatedIssues = validated.validatedIssues,
                rawResponseJson = json.encodeToString(CoachReportDto.serializer(), fallback),
                requestBodyJson = "{}",
                usedGemini = false,
                modelUsed = "rules-only",
                timeToSummaryMs = 0L,
                totalLatencyMs = 0L,
                usageMetadata = UsageMetadata(0, 0)
            )
        }

        val startMs = clock.nowMs()
        val filesApiThresholdBytes = (request.filesApiMinFileMb.coerceAtLeast(0.0) * 1024.0 * 1024.0).toLong()
        val shouldUseFilesApi = request.trimmedVideoFile.exists() &&
            request.trimmedVideoFile.length() > 0L &&
            request.trimmedVideoFile.length() >= filesApiThresholdBytes
        val uploadedFile: UploadedGeminiFile? = if (shouldUseFilesApi) {
            runCatching {
                uploadVideoViaFilesApi(
                    videoFile = request.trimmedVideoFile,
                    apiKey = apiKey,
                    displayName = "formcoach_set_${request.setId}.mp4"
                )
            }.getOrNull()
        } else {
            null
        }

        val requestBodyString = GeminiRequestPayloadBuilder.buildGenerateContentJson(
            request = request,
            uploadedVideoFileUri = uploadedFile?.uri
        ).toString()
        val retainedRequestJson = if (requestBodyString.length > 256_000) {
            """{"omittedInlineVideoRequestChars":${requestBodyString.length}}"""
        } else {
            requestBodyString
        }

        var summaryEmittedAtMs: Long? = null

        var totalCalls = 0
        var nonTransientAttempts = 0
        var transientRetriesUsed = 0
        var repairNote: String? = null
        var lastFailedCandidateText: String? = null
        val maxNonTransientAttempts = 2
        val attemptDurationsMs = mutableListOf<Long>()
        var attemptStartedAtMs = startMs

        try {
            while (nonTransientAttempts < maxNonTransientAttempts) {
                val attemptNowMs = clock.nowMs()
                if (totalCalls > 0) attemptDurationsMs += attemptNowMs - attemptStartedAtMs
                attemptStartedAtMs = attemptNowMs
                totalCalls += 1
                val summaryExtractor = StreamingSummaryExtractor()
                summaryEmittedAtMs = null
                val isRepairRetry = repairNote != null
                val currentPayload = if (!isRepairRetry) {
                    requestBodyString
                } else {
                    GeminiRequestPayloadBuilder.buildGenerateContentJson(
                        request = request,
                        repairInstruction = repairNote,
                        forceTemperatureZero = true, // GEM-4: retry at temperature 0
                        uploadedVideoFileUri = uploadedFile?.uri
                    ).toString()
                }

                try {
                    // GEM-17 & SEC-1: SSE streaming endpoint with API key in header (never in URL)
                    val url = "${baseUrl.trimEnd('/')}/models/${request.modelId}:streamGenerateContent?alt=sse"
                    val httpRequest = Request.Builder()
                        .url(url)
                        .header("x-goog-api-key", apiKey)
                        .header("Accept", "text/event-stream, application/json")
                        .post(currentPayload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()

                    httpClient.newCall(httpRequest).execute().use { response ->
                        if (response.code == 429 || response.code == 503) {
                            val errSnippet = runCatching { response.body?.string()?.take(500) }.getOrNull().orEmpty()
                            lastFailedCandidateText = "HTTP ${response.code}: $errSnippet"
                            if (transientRetriesUsed < transientRetryDelaysMs.size) {
                                val backoffMs = transientRetryDelaysMs[transientRetriesUsed]
                                transientRetriesUsed += 1
                                if (backoffMs > 0L) delay(backoffMs)
                                continue
                            }
                            break
                        }
                        if (response.code in 500..599) {
                            nonTransientAttempts += 1
                            val errSnippet = runCatching { response.body?.string()?.take(500) }.getOrNull().orEmpty()
                            lastFailedCandidateText = "HTTP ${response.code}: $errSnippet"
                            if (nonTransientAttempts < maxNonTransientAttempts) {
                                delay(500L * nonTransientAttempts)
                                continue
                            }
                            break
                        }
                        if (!response.isSuccessful) {
                            val errSnippet = runCatching { response.body?.string()?.take(500) }.getOrNull().orEmpty()
                            lastFailedCandidateText = "HTTP ${response.code}: $errSnippet"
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
                                requestBodyJson = retainedRequestJson,
                                usedGemini = true,
                                modelUsed = request.modelId,
                                timeToSummaryMs = summaryEmittedAtMs,
                                totalLatencyMs = totalMs,
                                usageMetadata = usage,
                                retryCount = totalCalls - 1,
                                attemptDurationsMs = attemptDurationsMs + (clock.nowMs() - attemptStartedAtMs)
                            )
                            recordInspectorSnapshot(request, resp, clock.nowMs())
                            return@withContext resp
                        } else {
                            nonTransientAttempts += 1
                            lastFailedCandidateText = candidateText
                            repairNote = "Previous JSON failed validation: ${validation.errors.joinToString("; ")}"
                        }
                    }
                } catch (e: Exception) {
                    nonTransientAttempts += 1
                    lastFailedCandidateText = "${e::class.java.simpleName}: ${e.message}"
                    if (nonTransientAttempts < maxNonTransientAttempts) {
                        delay(300L)
                    }
                }
            }
        } finally {
            if (uploadedFile != null) {
                deleteUploadedFileBestEffort(uploadedFile.name, apiKey)
            }
        }

        // GEM-4 & GEM-8: Fall back to deterministic rules-only report if network/schema fails
        val fallback = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            liftType = request.liftType,
            ruleEvaluation = request.ruleEvaluation,
            segmentedReps = request.segmentedReps,
            timeMapping = request.timeMapping,
            countOnlyRepCount = request.countOnlyRepCount,
            countOnlyLostTrackingFraction = request.countOnlyLostTrackingFraction
        )
        if (summaryEmittedAtMs == null && !request.deferRulesOnlySummary) {
            onSummaryReady(fallback.summary)
        }
        val fallbackJson = json.encodeToString(CoachReportDto.serializer(), fallback)
        val validatedFallback = GeminiContract.validateAndParseReport(fallbackJson, request.timeMapping)
        val fallbackResp = GeminiDebriefResponse(
            report = fallback,
            validatedIssues = validatedFallback.validatedIssues,
            rawResponseJson = fallbackJson,
            requestBodyJson = retainedRequestJson,
            usedGemini = false,
            modelUsed = "rules-only",
            timeToSummaryMs = clock.nowMs() - startMs,
            totalLatencyMs = clock.nowMs() - startMs,
            usageMetadata = UsageMetadata(0, 0),
            retryCount = totalCalls,
            schemaFailedRawOutput = lastFailedCandidateText,
            attemptDurationsMs = if (totalCalls > 0) attemptDurationsMs + (clock.nowMs() - attemptStartedAtMs) else emptyList()
        )
        recordInspectorSnapshot(request, fallbackResp, clock.nowMs())
        fallbackResp
    }

    /**
     * GEM-18 & SEC-1: Streams the trimmed MP4 to the Gemini Files API via resumable upload (avoiding base64
     * expansion & memory bloat) and polls until the uploaded file reaches state ACTIVE.
     */
    internal suspend fun uploadVideoViaFilesApi(
        videoFile: File,
        apiKey: String,
        displayName: String
    ): UploadedGeminiFile? {
        val fileLen = videoFile.length()
        if (!videoFile.exists() || fileLen <= 0L) return null
        val startUrl = uploadFilesStartUrl(baseUrl)
        val startBody = buildJsonObject {
            put(
                "file",
                buildJsonObject {
                    put("display_name", displayName)
                }
            )
        }.toString()
        val startReq = Request.Builder()
            .url(startUrl)
            .header("x-goog-api-key", apiKey)
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", fileLen.toString())
            .header("X-Goog-Upload-Header-Content-Type", "video/mp4")
            .post(startBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val uploadUrl = httpClient.newCall(startReq).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.header("x-goog-upload-url")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        }

        val uploadReq = Request.Builder()
            .url(uploadUrl)
            .header("x-goog-api-key", apiKey)
            .header("X-Goog-Upload-Offset", "0")
            .header("X-Goog-Upload-Command", "upload, finalize")
            .post(videoFile.asRequestBody("video/mp4".toMediaType()))
            .build()

        var fileName: String
        var fileUri: String
        var state: String
        httpClient.newCall(uploadReq).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bodyText = resp.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull() ?: return null
            val fileObj = root["file"]?.jsonObject ?: root
            fileName = fileObj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
            fileUri = fileObj["uri"]?.jsonPrimitive?.content?.trim().orEmpty()
            state = fileObj["state"]?.jsonPrimitive?.content?.trim().orEmpty()
        }
        if (fileName.isBlank() || fileUri.isBlank()) return null

        var pollCount = 0
        while (state.equals("PROCESSING", ignoreCase = true) && pollCount < filesApiMaxPollAttempts) {
            pollCount += 1
            if (filesApiPollDelayMs > 0L) delay(filesApiPollDelayMs)
            val statusUrl = "${baseUrl.trimEnd('/')}/${fileName.trimStart('/')}"
            val pollReq = Request.Builder()
                .url(statusUrl)
                .header("x-goog-api-key", apiKey)
                .get()
                .build()
            val pollResult = httpClient.newCall(pollReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bodyText = resp.body?.string().orEmpty()
                val root = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull() ?: return null
                val fileObj = root["file"]?.jsonObject ?: root
                val nextState = fileObj["state"]?.jsonPrimitive?.content?.trim().orEmpty()
                val nextUri = fileObj["uri"]?.jsonPrimitive?.content?.trim().orEmpty()
                nextState to nextUri
            }
            state = pollResult.first
            if (pollResult.second.isNotBlank()) fileUri = pollResult.second
        }

        if (state.equals("FAILED", ignoreCase = true) || state.equals("PROCESSING", ignoreCase = true)) {
            deleteUploadedFileBestEffort(fileName, apiKey)
            return null
        }
        return UploadedGeminiFile(name = fileName, uri = fileUri)
    }

    internal fun deleteUploadedFileBestEffort(fileName: String, apiKey: String) {
        if (fileName.isBlank() || apiKey.isBlank()) return
        runCatching {
            val delUrl = "${baseUrl.trimEnd('/')}/${fileName.trimStart('/')}"
            val req = Request.Builder()
                .url(delUrl)
                .header("x-goog-api-key", apiKey)
                .delete()
                .build()
            httpClient.newCall(req).execute().use { }
        }
    }

    companion object {
        internal fun uploadFilesStartUrl(baseUrl: String): String {
            val trimmed = baseUrl.trimEnd('/')
            return when {
                trimmed.endsWith("/v1beta") -> "${trimmed.removeSuffix("/v1beta")}/upload/v1beta/files"
                trimmed.endsWith("/v1") -> "${trimmed.removeSuffix("/v1")}/upload/v1/files"
                else -> "$trimmed/upload/v1beta/files"
            }
        }
    }

    override suspend fun enrichCompletedRep(
        request: PostRepEnrichmentRequest
    ): PostRepEnrichmentResponse = withContext(Dispatchers.IO) {
        val cleanKey = apiKeyProvider().trim()
        val startMs = clock.nowMs()
        if (cleanKey.isBlank()) {
            return@withContext PostRepEnrichmentResponse(
                rawResponseJson = "",
                enrichment = null,
                isValid = false,
                latencyMs = 0L,
                validationErrors = listOf("No API key configured")
            )
        }
        return@withContext try {
            val promptText = PostRepEnrichmentContract.buildPrompt(
                liftDisplayName = request.liftType.displayName,
                variantDisplayName = request.variantDisplayName,
                repNumber = request.repNumber,
                repMetricsJson = request.repMetricsJson,
                faultFlagsSummary = request.faultFlagsSummary
            )
            val payloadObj = buildJsonObject {
                put(
                    "contents",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                put(
                                    "parts",
                                    buildJsonArray {
                                        add(buildJsonObject { put("text", promptText) })
                                        for (still in request.keyframes.take(5)) {
                                            if (still.jpegBytes.isNotEmpty()) {
                                                val b64 = Base64.getEncoder().encodeToString(still.jpegBytes)
                                                add(
                                                    buildJsonObject {
                                                        put(
                                                            "inlineData",
                                                            buildJsonObject {
                                                                put("mimeType", "image/jpeg")
                                                                put("data", b64)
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
                        put("temperature", 0.1)
                        put("responseMimeType", "application/json")
                        put("responseSchema", PostRepEnrichmentContract.buildResponseSchema())
                        put(
                            "thinkingConfig",
                            buildJsonObject {
                                put("thinkingLevel", ThinkingLevel.LOW.apiValue)
                            }
                        )
                    }
                )
                put("cacheControl", GeminiContract.buildCacheControlOffJson())
            }
            val req = Request.Builder()
                .url("$baseUrl/models/${request.modelId}:generateContent")
                .header("x-goog-api-key", cleanKey)
                .post(payloadObj.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val elapsed = (clock.nowMs() - startMs).coerceAtLeast(1L)
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use PostRepEnrichmentResponse(
                        rawResponseJson = body,
                        enrichment = null,
                        isValid = false,
                        latencyMs = elapsed,
                        validationErrors = listOf("HTTP ${resp.code}")
                    )
                }
                val (candidateText, usage) = extractCandidateTextAndUsage(body)
                val parsed = PostRepEnrichmentContract.validateAndParse(candidateText)
                PostRepEnrichmentResponse(
                    rawResponseJson = candidateText,
                    enrichment = parsed.enrichment,
                    isValid = parsed.isValid,
                    latencyMs = elapsed,
                    usageMetadata = usage,
                    validationErrors = parsed.errors
                )
            }
        } catch (e: Exception) {
            PostRepEnrichmentResponse(
                rawResponseJson = "",
                enrichment = null,
                isValid = false,
                latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                validationErrors = listOf("Network error: ${e.message}")
            )
        }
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

    override suspend fun askFollowUp(request: FollowUpRequest): FollowUpResponse = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isBlank()) {
            return@withContext FollowUpResponse(
                answer = null,
                failureReason = FollowUpMessages.NO_API_KEY,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = 0L
            )
        }
        FollowUpExchange.run(request, clock) { payload, _ ->
            try {
                // SEC-1: API key in a header, never in the URL
                val httpRequest = Request.Builder()
                    .url("$baseUrl/models/${request.modelId}:generateContent")
                    .header("x-goog-api-key", apiKey)
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(httpRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        FollowUpTransportResult.HttpError(response.code)
                    } else {
                        val (text, usage) = FollowUpRequestPayloadBuilder.parseReply(body)
                        FollowUpTransportResult.Text(text, usage)
                    }
                }
            } catch (e: Exception) {
                FollowUpTransportResult.NetworkError("${e::class.java.simpleName}: ${e.message}")
            }
        }
    }

    override suspend fun locateBarbellPlate(request: PlateLocatorRequest): PlateLocatorResponse = withContext(Dispatchers.IO) {
        val startMs = clock.nowMs()
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isBlank()) {
            return@withContext PlateLocatorResponse(
                anchor = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = 0L,
                failureReason = "no_api_key"
            )
        }
        val jpegBase64 = Base64.getEncoder().encodeToString(request.jpegBytes)
        val payload = PlateAnchorContract.buildRequestPayload(request.liftType, jpegBase64)
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val plateHttp = httpClient.newBuilder()
            .readTimeout(35L, TimeUnit.SECONDS)
            .build()
        val retryDelaysMs = listOf(1_500L, 3_500L)
        var lastReason = "unknown_error"
        for (attempt in 1..3) {
            try {
                // SEC-1: API key in header, never in URL
                val httpRequest = Request.Builder()
                    .url("$baseUrl/models/${request.modelId}:generateContent")
                    .header("x-goog-api-key", apiKey)
                    .post(payload.toString().toRequestBody(mediaType))
                    .build()
                val result: PlateLocatorResponse? = plateHttp.newCall(httpRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        lastReason = "http_${response.code}"
                        android.util.Log.w("GeminiClient", "locateBarbellPlate(set=${request.setId}, attempt=$attempt): $lastReason")
                        if (attempt < 3 && (response.code == 429 || response.code >= 500)) null
                        else PlateLocatorResponse(
                            anchor = null,
                            usedGemini = true,
                            modelUsed = request.modelId,
                            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                            failureReason = lastReason
                        )
                    } else {
                        val (anchor, usage) = PlateAnchorContract.parseEnvelopeReply(body, request.anchorTimestampRawMs)
                        if (anchor == null) {
                            android.util.Log.w("GeminiClient", "locateBarbellPlate(set=${request.setId}): no_valid_plate_box body=${body.take(300)}")
                        }
                        PlateLocatorResponse(
                            anchor = anchor,
                            usedGemini = true,
                            modelUsed = request.modelId,
                            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                            usageMetadata = usage,
                            failureReason = if (anchor == null) "no_valid_plate_box" else null
                        )
                    }
                }
                if (result != null) return@withContext result
                delay(retryDelaysMs.getOrElse(attempt - 1) { 3_500L })
            } catch (e: Exception) {
                lastReason = "${e::class.java.simpleName}: ${e.message}"
                android.util.Log.w("GeminiClient", "locateBarbellPlate(set=${request.setId}, attempt=$attempt): $lastReason")
                if (attempt == 3) break
                delay(retryDelaysMs.getOrElse(attempt - 1) { 3_500L })
            }
        }
        PlateLocatorResponse(
            anchor = null,
            usedGemini = false,
            modelUsed = request.modelId,
            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
            failureReason = lastReason
        )
    }

    override suspend fun sizeBarbellPlate(request: PlateSizeRequest): PlateSizeResponse = withContext(Dispatchers.IO) {
        val startMs = clock.nowMs()
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isBlank()) {
            return@withContext PlateSizeResponse(
                result = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = 0L,
                failureReason = "no_api_key"
            )
        }
        val jpegBase64 = Base64.getEncoder().encodeToString(request.annotatedJpegBytes)
        val payload = PlateAnchorContract.buildSizingRequestPayload(request.liftType, request.anchorBox, jpegBase64)
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val plateHttp = httpClient.newBuilder()
            .readTimeout(35L, TimeUnit.SECONDS)
            .build()
        val retryDelaysMs = listOf(1_500L, 3_500L)
        var lastReason = "unknown_error"
        for (attempt in 1..3) {
            try {
                // SEC-1: API key in header, never in URL
                val httpRequest = Request.Builder()
                    .url("$baseUrl/models/${request.modelId}:generateContent")
                    .header("x-goog-api-key", apiKey)
                    .post(payload.toString().toRequestBody(mediaType))
                    .build()
                val outcome: PlateSizeResponse? = plateHttp.newCall(httpRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        lastReason = "http_${response.code}"
                        android.util.Log.w("GeminiClient", "sizeBarbellPlate(set=${request.setId}, attempt=$attempt): $lastReason")
                        if (attempt < 3 && (response.code == 429 || response.code >= 500)) null
                        else PlateSizeResponse(
                            result = null,
                            usedGemini = true,
                            modelUsed = request.modelId,
                            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                            failureReason = lastReason
                        )
                    } else {
                        val (parsed, usage) = PlateAnchorContract.parseSizingEnvelopeReply(body)
                        if (parsed == null) {
                            android.util.Log.w("GeminiClient", "sizeBarbellPlate(set=${request.setId}): no_valid_plate_size body=${body.take(300)}")
                        }
                        PlateSizeResponse(
                            result = parsed,
                            usedGemini = true,
                            modelUsed = request.modelId,
                            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                            usageMetadata = usage,
                            failureReason = if (parsed == null) "no_valid_plate_size" else null
                        )
                    }
                }
                if (outcome != null) return@withContext outcome
                delay(retryDelaysMs.getOrElse(attempt - 1) { 3_500L })
            } catch (e: Exception) {
                lastReason = "${e::class.java.simpleName}: ${e.message}"
                android.util.Log.w("GeminiClient", "sizeBarbellPlate(set=${request.setId}, attempt=$attempt): $lastReason")
                if (attempt == 3) break
                delay(retryDelaysMs.getOrElse(attempt - 1) { 3_500L })
            }
        }
        PlateSizeResponse(
            result = null,
            usedGemini = false,
            modelUsed = request.modelId,
            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
            failureReason = lastReason
        )
    }

    override suspend fun checkCameraFraming(request: CameraCheckRequest): CameraCheckResponse =
        withContext(Dispatchers.IO) {
            val startMs = clock.nowMs()
            val apiKey = apiKeyProvider().trim()
            if (apiKey.isBlank()) {
                return@withContext CameraCheckResponse(
                    result = null,
                    usedGemini = false,
                    modelUsed = request.modelId,
                    latencyMs = 0L,
                    failureReason = "no_api_key"
                )
            }
            if (request.jpegBytes.isEmpty()) {
                return@withContext CameraCheckResponse(
                    result = null,
                    usedGemini = false,
                    modelUsed = request.modelId,
                    latencyMs = 0L,
                    failureReason = "empty_image"
                )
            }
            val jpegBase64 = Base64.getEncoder().encodeToString(request.jpegBytes)
            val payload = CameraCheckContract.buildRequestPayload(request.liftType, jpegBase64)
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val timeoutMs = request.timeoutMs.coerceAtLeast(CameraCheckContract.MIN_TIMEOUT_MS)
            val checkHttp = httpClient.newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            // SEC-1: API key in header, never in URL.
            val httpRequest = Request.Builder()
                .url("$baseUrl/models/${request.modelId}:generateContent")
                .header("x-goog-api-key", apiKey)
                .post(payload.toString().toRequestBody(mediaType))
                .build()
            try {
                val call = checkHttp.newCall(httpRequest)
                suspendCancellableCoroutine { cont ->
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (!cont.isActive) return
                            val reason = "${e::class.java.simpleName}: ${e.message}"
                            android.util.Log.w("GeminiClient", "checkCameraFraming(${request.modelId}): $reason")
                            cont.resume(
                                CameraCheckResponse(
                                    result = null,
                                    usedGemini = false,
                                    modelUsed = request.modelId,
                                    latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                                    failureReason = reason
                                )
                            )
                        }

                        override fun onResponse(call: Call, response: Response) {
                            response.use { resp ->
                                val body = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                                val elapsed = (clock.nowMs() - startMs).coerceAtLeast(0L)
                                if (!cont.isActive) return
                                if (!resp.isSuccessful) {
                                    val reason = "http_${resp.code}"
                                    android.util.Log.w("GeminiClient", "checkCameraFraming(${request.modelId}): $reason")
                                    cont.resume(
                                        CameraCheckResponse(
                                            result = null,
                                            usedGemini = true,
                                            modelUsed = request.modelId,
                                            latencyMs = elapsed,
                                            failureReason = reason
                                        )
                                    )
                                } else {
                                    val (parsed, usage) = CameraCheckContract.parseEnvelopeReply(body)
                                    if (parsed == null) {
                                        android.util.Log.w(
                                            "GeminiClient",
                                            "checkCameraFraming(${request.modelId}): invalid_camera_check_json body=${body.take(300)}"
                                        )
                                    }
                                    cont.resume(
                                        CameraCheckResponse(
                                            result = parsed,
                                            usedGemini = true,
                                            modelUsed = request.modelId,
                                            usageMetadata = usage,
                                            latencyMs = elapsed,
                                            failureReason = if (parsed == null) "invalid_camera_check_json" else null
                                        )
                                    )
                                }
                            }
                        }
                    })
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val reason = "${e::class.java.simpleName}: ${e.message}"
                android.util.Log.w("GeminiClient", "checkCameraFraming(${request.modelId}): $reason")
                CameraCheckResponse(
                    result = null,
                    usedGemini = false,
                    modelUsed = request.modelId,
                    latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                    failureReason = reason
                )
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

    override suspend fun enrichCompletedRep(request: PostRepEnrichmentRequest): PostRepEnrichmentResponse =
        delegate.enrichCompletedRep(request)

    override suspend fun checkApiKeyValidity(apiKey: String, modelId: String): Boolean =
        delegate.checkApiKeyValidity(apiKey, modelId)

    override suspend fun askFollowUp(request: FollowUpRequest): FollowUpResponse = delegate.askFollowUp(request)

    override suspend fun locateBarbellPlate(request: PlateLocatorRequest): PlateLocatorResponse =
        delegate.locateBarbellPlate(request)

    override suspend fun sizeBarbellPlate(request: PlateSizeRequest): PlateSizeResponse =
        delegate.sizeBarbellPlate(request)

    override suspend fun checkCameraFraming(request: CameraCheckRequest): CameraCheckResponse =
        delegate.checkCameraFraming(request)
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
    var simulatedDetectedVariant: String? = null,
    var simulatedObservedRepCount: Int? = null,
    var simulatedFalseRepIndices: List<Int> = emptyList(),
    var simulatedRepCountNote: String? = null,
    private val clock: Clock = SystemClock
) : GeminiClient {

    private val json = Json { prettyPrint = false; encodeDefaults = true }
    val recordedRequests = mutableListOf<DebriefRequest>()
    val recordedRequestJsons = mutableListOf<JsonObject>()

    // FB-3: the extra answers of the AI review (lift seen, rep times in clip seconds, where the lifter is).
    var simulatedDetectedLift: String? = null
    var simulatedRepTimes: List<com.example.formcoach.core.gemini.IssueTimestampRangeDto> = emptyList()
    var simulatedLifterBox: com.example.formcoach.core.gemini.LifterBoxDto? = null
    /** S2S-2: the comparison sentence the fake review returns; null for none. */
    var simulatedProgressVsPrevious: String? = null
    val recordedEnrichmentRequests = mutableListOf<PostRepEnrichmentRequest>()
    var simulatedEnrichmentLatencyMs: Long = 850L
    var simulatedEnrichmentOverrideJson: String? = null
    var callCount: Int = 0
        private set

    // ASK: follow-up questions. Each call takes the next scripted reply; with none left it gives [defaultFollowUpReply].
    val recordedFollowUpRequests = mutableListOf<FollowUpRequest>()
    val recordedFollowUpPayloads = mutableListOf<JsonObject>()
    val scriptedFollowUpReplies = ArrayDeque<FollowUpTransportResult>()
    var followUpCallCount: Int = 0
        private set
    var simulatedFollowUpLatencyMs: Long = 900L

    // PLT-1 / PLT-10: single-frame barbell plate locator.
    val recordedPlateLocatorRequests = mutableListOf<PlateLocatorRequest>()
    var simulatedPlateAnchor: PlateAnchorBox? = null
    var simulatedPlateFailureReason: String? = null
    /** Optional per-model failure injection for testing the 3-model fallback chain (PLT-10). */
    var simulatedPlateFailureByModel: Map<String, String> = emptyMap()
    var plateLocatorCallCount: Int = 0
        private set

    // PLT-13 / M_PSZ3: single-frame box-guided barbell plate visual sizer.
    val recordedPlateSizeRequests = mutableListOf<PlateSizeRequest>()
    var simulatedPlateSizeResult: PlateSizeResult? = null
    var simulatedPlateSizeFailureReason: String? = null
    /** Optional per-model failure injection for testing Hydrogen -> Helium fallback (skipping Flash). */
    var simulatedPlateSizeFailureByModel: Map<String, String> = emptyMap()
    var plateSizeCallCount: Int = 0
        private set

    // TRK-2 / TRK-3 (M_TRK3, ADR 24): single-frame pre-set camera check fallback.
    val recordedCameraCheckRequests = mutableListOf<CameraCheckRequest>()
    var simulatedCameraCheckResult: CameraCheckResult? = null
    var simulatedCameraCheckFailureReason: String? = null
    var simulatedCameraCheckFailureByModel: Map<String, String> = emptyMap()
    var simulatedCameraCheckLatencyMs: Long = 0L
    var onCameraCheckHook: (suspend (CameraCheckRequest) -> CameraCheckResponse?)? = null
    var cameraCheckCallCount: Int = 0
        private set

    override suspend fun checkCameraFraming(request: CameraCheckRequest): CameraCheckResponse {
        cameraCheckCallCount += 1
        recordedCameraCheckRequests += request
        if (simulatedCameraCheckLatencyMs > 0L) {
            delay(simulatedCameraCheckLatencyMs)
        }
        onCameraCheckHook?.invoke(request)?.let { return it }
        val reason = simulatedCameraCheckFailureByModel[request.modelId] ?: simulatedCameraCheckFailureReason
        reason?.let { r ->
            return CameraCheckResponse(
                result = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = simulatedCameraCheckLatencyMs,
                failureReason = r
            )
        }
        val simulated = simulatedCameraCheckResult
        return if (simulated == null) {
            CameraCheckResponse(
                result = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = simulatedCameraCheckLatencyMs,
                failureReason = "no_simulated_camera_check"
            )
        } else {
            CameraCheckResponse(
                result = simulated,
                usedGemini = true,
                modelUsed = request.modelId,
                latencyMs = simulatedCameraCheckLatencyMs.coerceAtLeast(150L),
                usageMetadata = UsageMetadata(promptTokenCount = 820, candidatesTokenCount = 64, thoughtsTokenCount = 140),
                failureReason = null
            )
        }
    }

    override suspend fun sizeBarbellPlate(request: PlateSizeRequest): PlateSizeResponse {
        plateSizeCallCount += 1
        recordedPlateSizeRequests += request
        val reason = simulatedPlateSizeFailureByModel[request.modelId] ?: simulatedPlateSizeFailureReason
        reason?.let { r ->
            return PlateSizeResponse(
                result = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = 120L,
                failureReason = r
            )
        }
        val simulated = simulatedPlateSizeResult
        return if (simulated == null) {
            PlateSizeResponse(
                result = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = 120L,
                failureReason = "no_simulated_plate_size"
            )
        } else {
            PlateSizeResponse(
                result = simulated,
                usedGemini = true,
                modelUsed = request.modelId,
                latencyMs = 180L,
                usageMetadata = UsageMetadata(promptTokenCount = 1520, candidatesTokenCount = 48, thoughtsTokenCount = 180),
                failureReason = null
            )
        }
    }

    override suspend fun locateBarbellPlate(request: PlateLocatorRequest): PlateLocatorResponse {
        plateLocatorCallCount += 1
        recordedPlateLocatorRequests += request
        val reason = simulatedPlateFailureByModel[request.modelId] ?: simulatedPlateFailureReason
        reason?.let { r ->
            return PlateLocatorResponse(
                anchor = null,
                usedGemini = false,
                modelUsed = request.modelId,
                latencyMs = 120L,
                failureReason = r
            )
        }
        val anchor = simulatedPlateAnchor?.copy(timestampMs = request.anchorTimestampRawMs)
        return PlateLocatorResponse(
            anchor = anchor,
            usedGemini = true,
            modelUsed = request.modelId,
            latencyMs = 180L,
            usageMetadata = UsageMetadata(promptTokenCount = 1480, candidatesTokenCount = 72, thoughtsTokenCount = 210),
            failureReason = if (anchor == null) "no_simulated_plate" else null
        )
    }

    fun defaultFollowUpReply(request: FollowUpRequest): FollowUpTransportResult.Text = FollowUpTransportResult.Text(
        text = "This is a practice answer about \"${request.context.card.title}\". Keep working on the cue you were given.",
        usage = UsageMetadata(promptTokenCount = 620, candidatesTokenCount = 48, thoughtsTokenCount = 110)
    )

    override suspend fun askFollowUp(request: FollowUpRequest): FollowUpResponse {
        followUpCallCount += 1
        recordedFollowUpRequests += request
        return FollowUpExchange.run(request, clock) { payload, _ ->
            recordedFollowUpPayloads += payload
            if (clock is com.example.formcoach.core.time.FakeClock && simulatedFollowUpLatencyMs > 0L) {
                clock.advanceByMs(simulatedFollowUpLatencyMs)
            }
            scriptedFollowUpReplies.removeFirstOrNull() ?: defaultFollowUpReply(request)
        }
    }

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
            timeMapping = request.timeMapping,
            detectedVariant = simulatedDetectedVariant
                ?: request.kinematicPayload.variant.takeUnless {
                    it == com.example.formcoach.core.gemini.KinematicJsonBuilder.UNSPECIFIED_VARIANT_JSON
                },
            countOnlyRepCount = request.countOnlyRepCount,
            countOnlyLostTrackingFraction = request.countOnlyLostTrackingFraction
        ).copy(
            observedRepCount = simulatedObservedRepCount,
            falseRepIndices = simulatedFalseRepIndices,
            repCountNote = simulatedRepCountNote,
            detectedLift = simulatedDetectedLift,
            repTimes = simulatedRepTimes,
            lifterBox = simulatedLifterBox,
            progressVsPrevious = simulatedProgressVsPrevious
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
                if (!request.deferRulesOnlySummary) onSummaryReady(baseReport.summary)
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

    override suspend fun enrichCompletedRep(request: PostRepEnrichmentRequest): PostRepEnrichmentResponse {
        recordedEnrichmentRequests += request
        if (clock is com.example.formcoach.core.time.FakeClock && simulatedEnrichmentLatencyMs > 0L) {
            clock.advanceByMs(simulatedEnrichmentLatencyMs)
        }
        val primaryFault = request.faultFlagsSummary
            .split(",")
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: "clean"
        val defaultDto = PostRepEnrichmentDto(
            id = primaryFault,
            confidence = 0.89,
            correctionCue = FaultDisplayNames.directionalCueFor(primaryFault, null, "Drive smoothly off the bottom."),
            tip = "Stay tight through the transition and drive smoothly on the next rep."
        )
        val raw = simulatedEnrichmentOverrideJson
            ?: json.encodeToString(PostRepEnrichmentDto.serializer(), defaultDto)
        val parsed = PostRepEnrichmentContract.validateAndParse(raw)
        return PostRepEnrichmentResponse(
            rawResponseJson = raw,
            enrichment = parsed.enrichment,
            isValid = parsed.isValid,
            latencyMs = simulatedEnrichmentLatencyMs,
            usageMetadata = UsageMetadata(promptTokenCount = 1900, candidatesTokenCount = 85),
            validationErrors = parsed.errors
        )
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
