package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.LiftType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * PLT-1: single-frame bounding box of the nearest unobstructed barbell plate mounted on the moving bar,
 * persisted with the set (`sets.ai_plate_box_json`) in raw recording time [timestampMs] (REC-4).
 * Coordinates [left], [top], [right], [bottom] are normalized 0..1 of the upright video frame.
 */
@Serializable
data class PlateAnchorBox(
    @SerialName("timestamp_ms") val timestampMs: Long,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    @SerialName("is_standard_45cm") val isStandard45cm: Boolean,
    val label: String = ""
) {
    val widthFrac: Double get() = (right - left).coerceAtLeast(0.0)
    val heightFrac: Double get() = (bottom - top).coerceAtLeast(0.0)
}

data class PlateLocatorRequest(
    val setId: Long,
    val liftType: LiftType,
    val modelId: String,
    /** Raw recording timestamp (t_rec) of the single anchor JPEG frame. */
    val anchorTimestampRawMs: Long,
    val jpegBytes: ByteArray
)

data class PlateLocatorResponse(
    val anchor: PlateAnchorBox?,
    val usedGemini: Boolean,
    val modelUsed: String,
    val usageMetadata: UsageMetadata = UsageMetadata(0, 0),
    val latencyMs: Long = 0L,
    val failureReason: String? = null
)

/**
 * PLT-1: request/response contract for single-frame Gemini `box_2d` barbell plate localization.
 * Uses Gemini's native `[ymin, xmin, ymax, xmax]` (0..1000) coordinate format on one sharp JPEG frame.
 */
object PlateAnchorContract {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Picks a raw recording timestamp inside the first rep where the moving barbell plate is clear and
     * mid-motion / near turnaround (proven 6/6 dead-center across squat, RDL, OHP, and bench).
     */
    fun chooseAnchorTimestampRawMs(liftType: LiftType, firstRep: AiRepTime): Long {
        val dur = (firstRep.endMs - firstRep.startMs).coerceAtLeast(0L)
        val frac = when (liftType) {
            LiftType.OVERHEAD_PRESS -> 0.40
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS, LiftType.DEADLIFT -> 0.45
        }
        return firstRep.startMs + (dur * frac).toLong()
    }

    fun buildResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put(
            "properties",
            buildJsonObject {
                put(
                    "box_2d",
                    buildJsonObject {
                        put("type", "ARRAY")
                        put("items", buildJsonObject { put("type", "INTEGER") })
                        put(
                            "description",
                            "[ymin, xmin, ymax, xmax] scaled 0..1000 tightly enclosing the nearest unobstructed circular bumper plate mounted ON THE MOVING BARBELL being lifted (never a stored plate hanging on the rack)."
                        )
                    }
                )
                put("is_standard_45cm", buildJsonObject { put("type", "BOOLEAN") })
                put("label", buildJsonObject { put("type", "STRING") })
            }
        )
        put(
            "required",
            buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("box_2d"))
                add(kotlinx.serialization.json.JsonPrimitive("is_standard_45cm"))
                add(kotlinx.serialization.json.JsonPrimitive("label"))
            }
        )
    }

    fun buildRequestPayload(liftType: LiftType, jpegBase64: String): JsonObject {
        val liftLabel = liftType.displayName.lowercase()
        val prompt = "This is a frame from a $liftLabel set. " +
            "Detect the NEAREST unobstructed circular bumper plate mounted ON THE BARBELL being lifted by the person " +
            "(ignore any plates stored on the weight rack or behind the lifter). " +
            "Return its tight outer-rim bounding box as box_2d = [ymin, xmin, ymax, xmax] normalized to 0..1000, " +
            "and set is_standard_45cm to true if it is a full-size 45 cm (17.7 in) Olympic bumper/45 lb plate."
        return buildJsonObject {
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
                                        }
                                    )
                                    add(buildJsonObject { put("text", prompt) })
                                }
                            )
                        }
                    )
                }
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("thinkingConfig", buildJsonObject { put("thinkingLevel", "LOW") })
                    put("responseMimeType", "application/json")
                    put("responseSchema", buildResponseSchema())
                }
            )
        }
    }

    /**
     * Parses a Gemini `:generateContent` JSON reply into a validated [PlateAnchorBox] and [UsageMetadata].
     * Returns null anchor if the box is missing, inverted, or implausibly tiny/huge.
     */
    fun parseEnvelopeReply(rawEnvelopeJson: String, anchorTimestampRawMs: Long): Pair<PlateAnchorBox?, UsageMetadata> {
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
        return parseCandidateJson(text, anchorTimestampRawMs) to usage
    }

    fun parseCandidateJson(candidateJson: String, anchorTimestampRawMs: Long): PlateAnchorBox? {
        val obj = runCatching { json.parseToJsonElement(candidateJson).jsonObject }.getOrNull() ?: return null
        val boxArr = obj["box_2d"]?.jsonArray ?: return null
        if (boxArr.size != 4) return null
        val coords = boxArr.map { it.jsonPrimitive.intOrNull ?: return null }
        val (ymin, xmin, ymax, xmax) = coords
        if (ymin !in 0..1000 || xmin !in 0..1000 || ymax !in 0..1000 || xmax !in 0..1000) return null
        if (ymax <= ymin || xmax <= xmin) return null
        val top = ymin / 1000.0
        val left = xmin / 1000.0
        val bottom = ymax / 1000.0
        val right = xmax / 1000.0
        val h = bottom - top
        val w = right - left
        // A visible 45 cm plate in gym video is at least 3% of frame height and at most 65%.
        if (h < 0.03 || h > 0.65 || w < 0.02 || w > 0.75) return null
        val isStd = obj["is_standard_45cm"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
        val label = obj["label"]?.jsonPrimitive?.content.orEmpty()
        return PlateAnchorBox(
            timestampMs = anchorTimestampRawMs,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            isStandard45cm = isStd,
            label = label
        )
    }

    fun encode(anchor: PlateAnchorBox): String = json.encodeToString(PlateAnchorBox.serializer(), anchor)

    fun decode(raw: String?): PlateAnchorBox? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(PlateAnchorBox.serializer(), raw) }.getOrNull()
    }
}
