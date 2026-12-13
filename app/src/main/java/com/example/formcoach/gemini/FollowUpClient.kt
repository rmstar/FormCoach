package com.example.formcoach.gemini

import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.gemini.FollowUpContext
import com.example.formcoach.core.gemini.FollowUpContract
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.rules.FaultDisplayNames
import com.example.formcoach.core.time.Clock
import java.io.File
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** ASK-3: one follow-up question on a feedback card, ready to send. */
data class FollowUpRequest(
    val setId: Long,
    /** The card's fault id; the thread is stored under it. */
    val issueKey: String,
    val modelId: String,
    val context: FollowUpContext,
    val maxSentences: Int,
    val maxPriorTurns: Int,
    val thinkingLevel: ThinkingLevel,
    /** "Look at the video again": the clip to attach. Null for a question answered from the card and numbers. */
    val videoFile: File? = null,
    val videoDurationSec: Double = 0.0,
    /** GEM-3: frames per second the AI samples the attached clip at. Always sent when a clip is attached. */
    val samplingFps: Int,
    val videoMediaResolution: MediaResolution
)

data class FollowUpResponse(
    /** The answer to show, or null when there is none ([failureReason] says why, in plain words). */
    val answer: String?,
    val failureReason: String?,
    /** True when the AI was reached at least once (tokens were spent), even if the answer was not usable. */
    val usedGemini: Boolean,
    val modelUsed: String,
    val latencyMs: Long,
    val usageMetadata: UsageMetadata = UsageMetadata(0, 0),
    val retryCount: Int = 0,
    val wasShortened: Boolean = false
)

/** What came back from one attempt to reach the AI. */
sealed interface FollowUpTransportResult {
    data class Text(val text: String, val usage: UsageMetadata) : FollowUpTransportResult
    data class HttpError(val code: Int) : FollowUpTransportResult
    data class NetworkError(val message: String) : FollowUpTransportResult
}

/** Plain-English reasons shown under a card when a question could not be answered. No model names (ASK-7). */
object FollowUpMessages {
    const val NO_API_KEY = "Add your AI key in Settings to ask questions."
    const val OFFLINE = "You're offline. Connect to the internet to ask a question."
    const val AI_TURNED_OFF = "AI is turned off in Settings (uploads are set to Never)."
    const val UNREACHABLE = "Couldn't reach the AI. Check your connection and try again."
    const val NO_ANSWER = "The AI didn't give an answer. Try asking again."
    const val WITHHELD = "The AI's answer quoted a number the app didn't measure, so it isn't shown. Try asking again."
    const val VIDEO_MISSING = "The video for this set is no longer on the phone, so the AI can't look again."
    const val VIDEO_TOO_LONG = "This set's video is too long to send again."
    const val VIDEO_NEEDS_WIFI = "Sending the video again waits for Wi-Fi (your upload setting)."
    const val EMPTY_QUESTION = "Type or say a question first."
    const val SET_NOT_FOUND = "This set is no longer on the phone."

    fun refused(code: Int): String = "The AI service turned the question down (error $code). Try again in a moment."
}

/** Builds the REST body for a follow-up question. Every field the request depends on is explicit. */
object FollowUpRequestPayloadBuilder {

    /** Low but not zero: answers should be steady, not word-for-word identical. The retry runs at 0. */
    const val TEMPERATURE = 0.2

    fun promptText(request: FollowUpRequest): String =
        FollowUpContract.buildPrompt(request.context, request.maxPriorTurns)

    fun build(request: FollowUpRequest, videoBase64: String? = null, repairNote: String? = null): JsonObject {
        val userText = promptText(request) + (repairNote?.let { "\n\n$it" } ?: "")
        return buildJsonObject {
            put(
                "systemInstruction",
                buildJsonObject {
                    put(
                        "parts",
                        buildJsonArray {
                            add(buildJsonObject { put("text", FollowUpContract.buildSystemInstruction(request.maxSentences)) })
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
                                    add(buildJsonObject { put("text", userText) })
                                    if (videoBase64 != null) {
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
                                                        // GEM-3 / AGENTS.md: the sampling rate is always set explicitly
                                                        put("fps", request.samplingFps)
                                                        put("startOffset", "0s")
                                                        put(
                                                            "endOffset",
                                                            "${String.format(Locale.US, "%.2f", request.videoDurationSec.coerceAtLeast(0.1))}s"
                                                        )
                                                    }
                                                )
                                                put(
                                                    "mediaResolution",
                                                    buildJsonObject { put("level", request.videoMediaResolution.apiValue) }
                                                )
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
                    put("temperature", if (repairNote != null) 0.0 else TEMPERATURE)
                    if (videoBase64 != null) put("mediaResolution", request.videoMediaResolution.apiValue)
                    put("thinkingConfig", buildJsonObject { put("thinkingLevel", request.thinkingLevel.apiValue) })
                }
            )
            // GEM-19 (M_COST1): opt out of paid cache writes on follow-up requests.
            put("cacheControl", GeminiContract.buildCacheControlOffJson())
        }
    }

    /** The answer text and token counts from a generateContent reply. Empty text when the AI gave no answer. */
    fun parseReply(rawEnvelopeJson: String): Pair<String, UsageMetadata> {
        return try {
            val root = Json.parseToJsonElement(rawEnvelopeJson).jsonObject
            val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
            val text = parts?.mapNotNull { element ->
                val part = element.jsonObject
                val isThought = part["thought"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
                if (isThought) null else part["text"]?.jsonPrimitive?.content
            }?.joinToString("").orEmpty()
            val usageObj = root["usageMetadata"]?.jsonObject
            fun count(name: String) = usageObj?.get(name)?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            text to UsageMetadata(
                promptTokenCount = count("promptTokenCount"),
                candidatesTokenCount = count("candidatesTokenCount"),
                thoughtsTokenCount = count("thoughtsTokenCount"),
                cachedContentTokenCount = count("cachedContentTokenCount")
            )
        } catch (_: Exception) {
            "" to UsageMetadata(0, 0)
        }
    }
}

/**
 * ASK-4: the ask → check → (one retry) → answer loop, shared by the real and the fake client so tests with the
 * fake run the same checks the phone does. Only the transport ([send]) differs.
 */
object FollowUpExchange {

    const val MAX_ATTEMPTS = 2
    private const val RETRY_BACKOFF_MS = 500L

    suspend fun run(
        request: FollowUpRequest,
        clock: Clock,
        send: suspend (payload: JsonObject, attempt: Int) -> FollowUpTransportResult
    ): FollowUpResponse {
        val startMs = clock.nowMs()
        fun failure(reason: String, usage: UsageMetadata, attempts: Int) = FollowUpResponse(
            answer = null,
            failureReason = reason,
            usedGemini = usage.promptTokenCount > 0 || usage.totalOutputTokens > 0,
            modelUsed = request.modelId,
            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
            usageMetadata = usage,
            retryCount = (attempts - 1).coerceAtLeast(0)
        )

        val videoBase64 = request.videoFile?.let { file ->
            if (!file.exists() || file.length() <= 0L) {
                return failure(FollowUpMessages.VIDEO_MISSING, UsageMetadata(0, 0), attempts = 0)
            }
            Base64.getEncoder().encodeToString(file.readBytes())
        }
        val promptText = FollowUpRequestPayloadBuilder.promptText(request)

        var usage = UsageMetadata(0, 0)
        var repairNote: String? = null
        var lastFailure = FollowUpMessages.UNREACHABLE
        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            attempt += 1
            val payload = FollowUpRequestPayloadBuilder.build(request, videoBase64, repairNote)
            when (val result = send(payload, attempt)) {
                is FollowUpTransportResult.HttpError -> {
                    lastFailure = FollowUpMessages.refused(result.code)
                    val worthRetrying = result.code == 429 || result.code in 500..599
                    if (!worthRetrying) break
                    if (attempt < MAX_ATTEMPTS) delay(RETRY_BACKOFF_MS * attempt)
                }
                is FollowUpTransportResult.NetworkError -> {
                    lastFailure = FollowUpMessages.UNREACHABLE
                    if (attempt < MAX_ATTEMPTS) delay(RETRY_BACKOFF_MS)
                }
                is FollowUpTransportResult.Text -> {
                    usage = usage + result.usage
                    val checked = FollowUpContract.validateAnswer(result.text, promptText, request.maxSentences)
                    val answer = checked.answer
                    if (checked.isValid && answer != null) {
                        return FollowUpResponse(
                            // Fault code names never reach the lifter
                            answer = FaultDisplayNames.sanitizeUserText(answer),
                            failureReason = null,
                            usedGemini = true,
                            modelUsed = request.modelId,
                            latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                            usageMetadata = usage,
                            retryCount = attempt - 1,
                            wasShortened = checked.wasShortened
                        )
                    }
                    lastFailure = if (result.text.isBlank()) FollowUpMessages.NO_ANSWER else FollowUpMessages.WITHHELD
                    repairNote = FollowUpContract.buildRepairNote(checked.errors)
                }
            }
        }
        return failure(lastFailure, usage, attempt)
    }

    private operator fun UsageMetadata.plus(other: UsageMetadata) = UsageMetadata(
        promptTokenCount = promptTokenCount + other.promptTokenCount,
        candidatesTokenCount = candidatesTokenCount + other.candidatesTokenCount,
        thoughtsTokenCount = thoughtsTokenCount + other.thoughtsTokenCount,
        cachedContentTokenCount = cachedContentTokenCount + other.cachedContentTokenCount
    )
}
