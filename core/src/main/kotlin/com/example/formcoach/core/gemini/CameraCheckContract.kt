package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * TRK-2 / TRK-3 (M_TRK3, ADR 24): coarse camera-angle classification returned by the single-frame
 * pre-set Gemini camera-check fallback when on-device MediaPipe returns `NO_LIFTER`.
 */
@Serializable
enum class CameraAngleAssessment {
    GOOD,
    TOO_STRAIGHT_ON,
    TOO_SIDE_ON,
    UNKNOWN
}

/**
 * TRK-2 / TRK-3 (M_TRK3, ADR 24): primary framing or visibility issue observed in the single
 * pre-set camera-check frame when on-device MediaPipe returns `NO_LIFTER`.
 */
@Serializable
enum class CameraFramingIssue {
    NONE,
    TOO_FAR,
    TOO_CLOSE,
    CUT_OFF,
    OCCLUDED,
    HEAD_HIDDEN
}

/**
 * TRK-1..3 (M_TRK3, ADR 24): request for the on-demand pre-set Gemini visual camera check.
 * Sent only when on-device `TrackingCheck.evaluateBeforeSet` returns `NO_LIFTER`.
 */
data class CameraCheckRequest(
    val liftType: LiftType,
    val modelId: String,
    /** Single upright, scaled JPEG frame captured from the live camera preview. */
    val jpegBytes: ByteArray,
    /** Per-call HTTP read timeout in milliseconds (bounded by [CameraCheckContract.MIN_TIMEOUT_MS]). */
    val timeoutMs: Long = (ThresholdConfig.DEFAULTS.frmCameraCheckTimeoutSec * 1000.0).toLong()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CameraCheckRequest) return false
        return liftType == other.liftType &&
            modelId == other.modelId &&
            timeoutMs == other.timeoutMs &&
            jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int {
        var result = liftType.hashCode()
        result = 31 * result + modelId.hashCode()
        result = 31 * result + jpegBytes.contentHashCode()
        result = 31 * result + timeoutMs.hashCode()
        return result
    }
}

/**
 * TRK-2 / TRK-3 / CUE-7 (M_TRK3, ADR 24): validated structured verdict from Gemini for a single
 * pre-set camera frame.
 */
@Serializable
data class CameraCheckResult(
    val lifterVisible: Boolean,
    val angleAssessment: CameraAngleAssessment,
    val framingIssue: CameraFramingIssue,
    val postSetReviewUsable: Boolean,
    val plateVisible: Boolean,
    val blockingDetail: String = "",
    val spokenAdjustment: String = ""
)

data class CameraCheckResponse(
    val result: CameraCheckResult?,
    val usedGemini: Boolean,
    val modelUsed: String,
    val usageMetadata: UsageMetadata = UsageMetadata(0, 0),
    val latencyMs: Long = 0L,
    val failureReason: String? = null
)

/**
 * TRK-1..3 / GEM-19 / CUE-7 (M_TRK3, ADR 24): pure-Kotlin request/response contract, gating rule,
 * and deterministic spoken-message formatter for the on-demand single-frame Gemini fallback used by
 * `"Coach, check camera"` when on-device pose detection returns [TrackingCheckVerdict.NO_LIFTER].
 */
object CameraCheckContract {
    val MEDIA_RESOLUTION: MediaResolution = MediaResolution.MEDIUM
    val THINKING_LEVEL: ThinkingLevel = ThinkingLevel.LOW
    const val JPEG_QUALITY: Int = 85
    const val SNAPSHOT_CAPTURE_TIMEOUT_MS: Long = 1_000L
    const val CHECKING_MESSAGE: String = TrackingCheck.CHECKING_MESSAGE
    const val LEDGER_MODE: String = "camera_check"
    const val MIN_MAX_EDGE_PX: Int = 256
    const val MAX_MAX_EDGE_PX: Int = 1_600
    const val MIN_TIMEOUT_MS: Long = 1_000L
    const val MAX_BLOCKING_DETAIL_CHARS: Int = 140
    const val MAX_SPOKEN_ADJUSTMENT_CHARS: Int = 180

    const val USABLE_PREFIX: String =
        "I can see you, though live tracking can't lock on. Post-set review can still work."
    const val UNUSABLE_PREFIX: String =
        "I can see you, but this angle won't work well for review."
    const val BENCH_STRAIGHT_ON_PLATE_NOTE: String =
        "The plates are edge-on from straight ahead, so angle the camera about 45 degrees off the foot end for bar speed."

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val whitespaceRegex = Regex("\\s+")
    private val markdownCharsRegex = Regex("[*_`#]+")
    private val disallowedLiveClaimRegex = Regex(
        "(tracking looks good|live tracking (is )?(working|locked|looks good|good))",
        RegexOption.IGNORE_CASE
    )

    /**
     * Gate for the pre-set online camera check. Matches `Ask AI` text policy (`uploadPolicy != NEVER`
     * plus any internet connection, since a single `<= 768 px` JPEG is ~50–80 KB, not a video upload).
     * Only fires when on-device tracking returned [TrackingCheckVerdict.NO_LIFTER].
     */
    fun shouldRunCloudFallback(
        localVerdict: TrackingCheckVerdict,
        thresholds: ThresholdConfig,
        settings: ModelAndAppSettings,
        hasUsableApiKey: Boolean,
        hasInternet: Boolean
    ): Boolean = localVerdict == TrackingCheckVerdict.NO_LIFTER &&
        thresholds.frmCloudCameraCheckEnabled.isFinite() &&
        thresholds.frmCloudCameraCheckEnabled >= 0.5 &&
        hasUsableApiKey &&
        settings.uploadPolicy != UploadPolicy.NEVER &&
        hasInternet

    /**
     * Returns the ordered, deduplicated model IDs to try: primary [cameraCheckModelId] (default
     * `gemini-helium`), then [fallbackModelId] (default `gemini-4-hydrogen`), then [debriefModelId]
     * if distinct.
     */
    fun candidateModels(
        cameraCheckModelId: String = ModelAndAppSettings.DEFAULT_CAMERA_CHECK_MODEL_ID,
        fallbackModelId: String = ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID,
        debriefModelId: String = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID
    ): List<String> = listOf(cameraCheckModelId, fallbackModelId, debriefModelId)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .ifEmpty { listOf(ModelAndAppSettings.DEFAULT_CAMERA_CHECK_MODEL_ID) }

    fun effectiveMaxEdgePx(thresholds: ThresholdConfig): Int {
        val raw = thresholds.frmCameraCheckMaxEdgePx
        if (!raw.isFinite()) return 768
        return raw.toInt().coerceIn(MIN_MAX_EDGE_PX, MAX_MAX_EDGE_PX)
    }

    fun effectiveTimeoutMs(thresholds: ThresholdConfig): Long {
        val rawSec = thresholds.frmCameraCheckTimeoutSec
        if (!rawSec.isFinite() || rawSec <= 0.0) return 10_000L
        return (rawSec * 1_000.0).toLong().coerceAtLeast(MIN_TIMEOUT_MS)
    }

    fun buildResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put(
            "properties",
            buildJsonObject {
                put(
                    "lifter_visible",
                    buildJsonObject {
                        put("type", "BOOLEAN")
                        put(
                            "description",
                            "True if a real human lifter is visible in the frame (even if lying flat on a bench, partly occluded by plates/rack, or with their face hidden). False only if no lifter is in the frame (e.g., empty gym/rack or only a person on a wall TV)."
                        )
                    }
                )
                put(
                    "angle_assessment",
                    buildJsonObject {
                        put("type", "STRING")
                        put(
                            "enum",
                            buildJsonArray {
                                add(JsonPrimitive("GOOD"))
                                add(JsonPrimitive("TOO_STRAIGHT_ON"))
                                add(JsonPrimitive("TOO_SIDE_ON"))
                                add(JsonPrimitive("UNKNOWN"))
                            }
                        )
                        put(
                            "description",
                            "Whether the camera angle fits the selected lift. Use UNKNOWN when lifter_visible is false."
                        )
                    }
                )
                put(
                    "framing_issue",
                    buildJsonObject {
                        put("type", "STRING")
                        put(
                            "enum",
                            buildJsonArray {
                                add(JsonPrimitive("NONE"))
                                add(JsonPrimitive("TOO_FAR"))
                                add(JsonPrimitive("TOO_CLOSE"))
                                add(JsonPrimitive("CUT_OFF"))
                                add(JsonPrimitive("OCCLUDED"))
                                add(JsonPrimitive("HEAD_HIDDEN"))
                            }
                        )
                        put(
                            "description",
                            "Single primary framing/visibility problem affecting the lifter. Use NONE if framing is good or lifter_visible is false."
                        )
                    }
                )
                put(
                    "post_set_review_usable",
                    buildJsonObject {
                        put("type", "BOOLEAN")
                        put(
                            "description",
                            "True if a human coach watching a recorded video from this exact camera position could still judge the set's rep count and main form cues. False if the lifter is missing, mostly cut off, or heavily blocked."
                        )
                    }
                )
                put(
                    "plate_visible",
                    buildJsonObject {
                        put("type", "BOOLEAN")
                        put(
                            "description",
                            "True if at least one barbell weight plate mounted on the active bar shows enough of its circular/elliptical face to track vertical bar speed. False if the plates are completely edge-on, out of frame, hidden, or there are no plates on the bar."
                        )
                    }
                )
                put(
                    "blocking_detail",
                    buildJsonObject {
                        put("type", "STRING")
                        put(
                            "description",
                            "Short plain-English factual note of what is hiding the lifter or impairing the view (e.g., 'the near bumper plates hide your shoulder'), or empty string if none."
                        )
                    }
                )
                put(
                    "spoken_adjustment",
                    buildJsonObject {
                        put("type", "STRING")
                        put(
                            "description",
                            "At most one short, plain-English spoken sentence telling the lifter the single best camera tweak, or empty string if nothing needs changing or lifter_visible is false. No markdown, no jargon, and do NOT claim live tracking works or looks good."
                        )
                    }
                )
            }
        )
        put(
            "required",
            buildJsonArray {
                add(JsonPrimitive("lifter_visible"))
                add(JsonPrimitive("angle_assessment"))
                add(JsonPrimitive("framing_issue"))
                add(JsonPrimitive("post_set_review_usable"))
                add(JsonPrimitive("plate_visible"))
                add(JsonPrimitive("blocking_detail"))
                add(JsonPrimitive("spoken_adjustment"))
            }
        )
    }

    fun buildPrompt(liftType: LiftType): String {
        val liftGuidance = when (liftType) {
            LiftType.BENCH_PRESS ->
                "For bench press, the ideal angle is 35–55 degrees off the foot end, slightly above bench-pad height angled slightly down, and close enough that the lifter fills roughly 35–50% of the frame height. " +
                    "Straight-on from the foot end (0 degrees) is TOO_STRAIGHT_ON because legs/bench foreshorten the torso and barbell plates sit nearly edge-on. " +
                    "Pure 90-degree side view is TOO_SIDE_ON when plates hide the arms and shoulders. " +
                    "If the lifter is lying flat and arched so their chest hides their head/face from a low angle, mark HEAD_HIDDEN (unless TOO_FAR or OCCLUDED is clearly worse)."
            LiftType.BACK_SQUAT ->
                "For back squat, side (75–90 degrees), front/rear (0 degrees), or a 45-degree front angle are all usable (GOOD), though a pure side view where a large plate completely hides the lifter's head, torso, or hips can be marked TOO_SIDE_ON or OCCLUDED. " +
                    "Ensure head to feet stay inside the frame."
            LiftType.DEADLIFT ->
                "For deadlift, the ideal angle is a 75–90 degree side view (GOOD) showing the plates on the floor through full standing lockout with hip and back angle clear. " +
                    "Straight front or rear is TOO_STRAIGHT_ON."
            LiftType.OVERHEAD_PRESS ->
                "For overhead press, the ideal angle is a 70–90 degree side view (GOOD) or straight front view with enough headroom above the lifter's head for full overhead lockout and 45 cm plates. " +
                    "Mark CUT_OFF if the lifter is likely to press their hands/plates out of the top of the frame."
        }
        return "Our on-device pose tracker could not locate the lifter in this single pre-set camera frame for ${liftType.displayName.lowercase()}. " +
            "Inspect ONLY this image and report strictly what you clearly see — never invent obstructions. " +
            "Ignore people appearing on a TV screen or small reflections. " +
            "A lifter lying flat on a bench with their head partly behind their chest still counts as lifter_visible=true. " +
            "$liftGuidance " +
            "Keep spoken_adjustment to at most one concise, friendly spoken sentence (no markdown, no percentages, no jargon) focused on the single most helpful change, " +
            "or an empty string if the setup looks fine or no lifter is visible. " +
            "Because on-device live tracking already failed on this frame, never say 'tracking looks good' or claim live tracking is working."
    }

    /**
     * Builds a Gemini `:generateContent` JSON request payload using [MEDIA_RESOLUTION] (`MEDIUM`),
     * [THINKING_LEVEL] (`LOW`), strict JSON schema, and `cacheControl.mode = OFF` (`GEM-19`, ADR 12).
     */
    fun buildRequestPayload(
        liftType: LiftType,
        jpegBase64: String
    ): JsonObject = buildJsonObject {
        put(
            "contents",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put(
                            "parts",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put(
                                            "inlineData",
                                            buildJsonObject {
                                                put("mimeType", "image/jpeg")
                                                put("data", jpegBase64)
                                            }
                                        )
                                        put(
                                            "mediaResolution",
                                            buildJsonObject {
                                                put("level", MEDIA_RESOLUTION.apiValue)
                                            }
                                        )
                                    }
                                )
                                add(buildJsonObject { put("text", buildPrompt(liftType)) })
                            }
                        )
                    }
                )
            }
        )
        put(
            "generationConfig",
            buildJsonObject {
                put("thinkingConfig", buildJsonObject { put("thinkingLevel", THINKING_LEVEL.apiValue) })
                put("responseMimeType", "application/json")
                put("responseSchema", buildResponseSchema())
            }
        )
        // GEM-19 (M_COST1): opt out of paid cache writes on single-frame camera check requests.
        put("cacheControl", GeminiContract.buildCacheControlOffJson())
    }

    /**
     * Parses a Gemini `:generateContent` JSON envelope into a validated [CameraCheckResult] and
     * [UsageMetadata]. Returns a null result on malformed JSON, missing fields, or invalid enums.
     */
    fun parseEnvelopeReply(rawEnvelopeJson: String): Pair<CameraCheckResult?, UsageMetadata> {
        val root = runCatching { json.parseToJsonElement(rawEnvelopeJson).jsonObject }.getOrNull()
            ?: return null to UsageMetadata(0, 0)
        val usageObj = root["usageMetadata"]?.jsonObject
        val usage = if (usageObj != null) {
            UsageMetadata(
                promptTokenCount = usageObj["promptTokenCount"]?.jsonPrimitive?.intOrNull ?: 0,
                candidatesTokenCount = usageObj["candidatesTokenCount"]?.jsonPrimitive?.intOrNull ?: 0,
                thoughtsTokenCount = usageObj["thoughtsTokenCount"]?.jsonPrimitive?.intOrNull ?: 0,
                cachedContentTokenCount = usageObj["cachedContentTokenCount"]?.jsonPrimitive?.intOrNull ?: 0
            )
        } else {
            UsageMetadata(0, 0)
        }
        val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray
            ?: return null to usage
        val text = parts.mapNotNull { el ->
            val obj = el.jsonObject
            val isThought = obj["thought"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
            if (!isThought) obj["text"]?.jsonPrimitive?.content else null
        }.joinToString("").trim()
        if (text.isEmpty()) return null to usage
        return parseCandidateJson(text) to usage
    }

    fun parseCandidateJson(candidateJson: String): CameraCheckResult? {
        val obj = runCatching { json.parseToJsonElement(candidateJson).jsonObject }.getOrNull() ?: return null
        val lifterVisible = obj.strictBoolean("lifter_visible") ?: return null
        val postSetUsable = obj.strictBoolean("post_set_review_usable") ?: return null
        val plateVisible = obj.strictBoolean("plate_visible") ?: return null
        val angleRaw = obj["angle_assessment"]?.jsonPrimitive?.content?.trim()?.uppercase() ?: return null
        val angle = runCatching { CameraAngleAssessment.valueOf(angleRaw) }.getOrNull() ?: return null
        val issueRaw = obj["framing_issue"]?.jsonPrimitive?.content?.trim()?.uppercase() ?: return null
        val issue = runCatching { CameraFramingIssue.valueOf(issueRaw) }.getOrNull() ?: return null
        val blocking = sanitizePlainText(obj["blocking_detail"]?.jsonPrimitive?.content, MAX_BLOCKING_DETAIL_CHARS)
        val adjustment = sanitizePlainText(obj["spoken_adjustment"]?.jsonPrimitive?.content, MAX_SPOKEN_ADJUSTMENT_CHARS)
        return CameraCheckResult(
            lifterVisible = lifterVisible,
            angleAssessment = angle,
            framingIssue = issue,
            postSetReviewUsable = postSetUsable,
            plateVisible = plateVisible,
            blockingDetail = blocking,
            spokenAdjustment = adjustment
        )
    }

    /**
     * CUE-7 / TRK-3: deterministically formats [result] for TTS and the on-screen pill.
     * Never claims live tracking succeeded or returns [TrackingCheck.GOOD_MESSAGE].
     */
    fun formatSpokenResult(result: CameraCheckResult, liftType: LiftType): String {
        if (!result.lifterVisible) return TrackingCheck.NO_LIFTER_MESSAGE

        val prefix = if (result.postSetReviewUsable) USABLE_PREFIX else UNUSABLE_PREFIX
        val sanitizedModelAdjustment = sanitizePlainText(result.spokenAdjustment, MAX_SPOKEN_ADJUSTMENT_CHARS)
            .takeIf { it.isNotEmpty() && !disallowedLiveClaimRegex.containsMatchIn(it) }
            ?.let(::ensureSentenceEnd)
            .orEmpty()

        val benchStraightOnNoPlate = liftType == LiftType.BENCH_PRESS &&
            result.angleAssessment == CameraAngleAssessment.TOO_STRAIGHT_ON &&
            !result.plateVisible

        val adjustment = if (sanitizedModelAdjustment.isNotEmpty()) {
            sanitizedModelAdjustment
        } else {
            defaultAdjustmentFor(result, liftType, includePlateNote = benchStraightOnNoPlate)
        }

        val parts = mutableListOf(prefix)
        if (adjustment.isNotEmpty()) {
            parts += adjustment
        }
        if (benchStraightOnNoPlate) {
            val lower = adjustment.lowercase()
            val alreadyCoversAngleAndPlate = lower.contains("45") && lower.contains("plate")
            if (!alreadyCoversAngleAndPlate) {
                parts += BENCH_STRAIGHT_ON_PLATE_NOTE
            }
        }
        return parts.joinToString(" ")
    }

    private fun defaultAdjustmentFor(
        result: CameraCheckResult,
        liftType: LiftType,
        includePlateNote: Boolean
    ): String = when {
        result.angleAssessment == CameraAngleAssessment.TOO_STRAIGHT_ON ->
            when {
                liftType == LiftType.BENCH_PRESS && includePlateNote -> ""
                liftType == LiftType.BENCH_PRESS -> "Angle the camera about 45 degrees off the foot end."
                else -> "Move the camera more to the side."
            }
        result.angleAssessment == CameraAngleAssessment.TOO_SIDE_ON ->
            if (liftType == LiftType.BENCH_PRESS) {
                "Angle the camera about 45 degrees toward your feet so the plates clear your arms."
            } else {
                "Try a slight 45 degree front angle so the plates don't block you."
            }
        result.framingIssue == CameraFramingIssue.TOO_FAR -> "Move the camera closer."
        result.framingIssue == CameraFramingIssue.TOO_CLOSE -> "Move the camera back a bit."
        result.framingIssue == CameraFramingIssue.CUT_OFF -> "Adjust the camera so your full body stays in frame."
        result.framingIssue == CameraFramingIssue.HEAD_HIDDEN ->
            if (liftType == LiftType.BENCH_PRESS) {
                "Move the camera closer and slightly higher so your head stays above your chest."
            } else {
                "Adjust the angle so your head and shoulders stay visible."
            }
        result.framingIssue == CameraFramingIssue.OCCLUDED -> {
            val detail = sanitizePlainText(result.blockingDetail, MAX_BLOCKING_DETAIL_CHARS)
            if (detail.isNotEmpty()) {
                "Shift the camera slightly: ${ensureSentenceEnd(detail)}"
            } else {
                "Shift the camera slightly so nothing blocks you."
            }
        }
        else -> ""
    }

    private fun JsonObject.strictBoolean(key: String): Boolean? {
        val raw = this[key]?.jsonPrimitive ?: return null
        if (raw.isString) return null
        return when (raw.content.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun sanitizePlainText(raw: String?, maxChars: Int): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(markdownCharsRegex, "")
            .replace(whitespaceRegex, " ")
            .trim()
            .take(maxChars)
            .trim()
    }

    private fun ensureSentenceEnd(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.last() in charArrayOf('.', '!', '?')) trimmed else "$trimmed."
    }
}
