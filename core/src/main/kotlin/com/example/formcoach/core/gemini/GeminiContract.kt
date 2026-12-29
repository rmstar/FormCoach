package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.RepKeyframe
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.ValidatedTimestampRange
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

@Serializable
enum class OverallQuality {
    @SerialName("clean") CLEAN,
    @SerialName("minor_issues") MINOR_ISSUES,
    @SerialName("needs_work") NEEDS_WORK,
    @SerialName("unsafe") UNSAFE
}

@Serializable
enum class IssueSource {
    @SerialName("measured") MEASURED,
    @SerialName("visual") VISUAL,
    @SerialName("both") BOTH
}

@Serializable
data class IssueTimestampRangeDto(
    @SerialName("start_s") val startSec: Double,
    @SerialName("end_s") val endSec: Double
)

@Serializable
data class CoachReportIssueDto(
    val id: String,
    val title: String,
    val severity: Int,
    val source: IssueSource,
    val confidence: Double,
    val reps: List<Int>,
    val timestamps: List<IssueTimestampRangeDto>,
    @SerialName("what_i_see") val whatISee: String,
    @SerialName("why_it_matters") val whyItMatters: String,
    @SerialName("correction_cue") val correctionCue: String,
    val drill: String
)

/** FB-3: the part of the picture that contains the lifter, as fractions of the frame (0..1). */
@Serializable
data class LifterBoxDto(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double
) {
    fun isUsable(): Boolean =
        listOf(left, top, right, bottom).all { it.isFinite() && it in 0.0..1.0 } && right > left && bottom > top
}

/**
 * PRD Appendix C & GEM-4, GEM-9, GEM-10, GEM-17:
 * Strict JSON schema contract for the post-set debrief.
 * Note: `summary` is the FIRST field so streaming responses can speak the summary early (GEM-17).
 */
@Serializable
data class CoachReportDto(
    val summary: String,
    @SerialName("overall_quality") val overallQuality: OverallQuality,
    val issues: List<CoachReportIssueDto>,
    val positives: List<String>,
    @SerialName("next_set_focus") val nextSetFocus: String,
    @SerialName("progress_vs_previous") val progressVsPrevious: String? = null,
    @SerialName("disagreement_with_measurements") val disagreementWithMeasurements: String? = null,
    @SerialName("camera_feedback") val cameraFeedback: String? = null,
    @SerialName("safety_flag") val safetyFlag: Boolean,
    @SerialName("safety_reason") val safetyReason: String? = null,
    @SerialName("detected_variant") val detectedVariant: String? = null,
    @SerialName("observed_rep_count") val observedRepCount: Int? = null,
    @SerialName("false_rep_indices") val falseRepIndices: List<Int> = emptyList(),
    @SerialName("rep_count_note") val repCountNote: String? = null,
    /** FB-3: the lift performed in the video (a LiftType name or "OTHER"), judged from the video alone. */
    @SerialName("detected_lift") val detectedLift: String? = null,
    /** FB-3: start and end of every rep the model counted, in seconds from the start of the sent clip. */
    @SerialName("rep_times") val repTimes: List<IssueTimestampRangeDto> = emptyList(),
    /** FB-3: where the lifter is in the picture. */
    @SerialName("lifter_box") val lifterBox: LifterBoxDto? = null
)

@Serializable
data class ValidatedIssue(
    val issue: CoachReportIssueDto,
    val isVisualOnlyAssessment: Boolean,
    val convertedRawTimestampRanges: List<ValidatedTimestampRange>
)

@Serializable
data class CoachReportValidationResult(
    val isValid: Boolean,
    val report: CoachReportDto? = null,
    val validatedIssues: List<ValidatedIssue> = emptyList(),
    val errors: List<String> = emptyList(),
    val hadClampedTimestamps: Boolean = false,
    /** GEM-4: text fields that ran past their Appendix C length (kept, or cut when far past it). Never an error. */
    val lengthNotes: List<String> = emptyList(),
    /** FB-3: the lift the model saw; null when it did not say, said "other" or named nothing the app knows. */
    val detectedLift: LiftType? = null,
    /**
     * FB-3: the model's rep times in raw recording time (REC-4), in order. Empty unless there is exactly one
     * usable entry per rep it counted, so a rep list is never shown that disagrees with the count beside it.
     */
    val repTimes: List<ValidatedTimestampRange> = emptyList(),
    /**
     * PLT-10: all valid rep timestamp ranges in raw recording time even when `observed_rep_count`
     * was off by 1, kept as an anchor-frame hint so an LLM arithmetic slip never blocks plate tracking.
     */
    val usableRepTimes: List<ValidatedTimestampRange> = emptyList(),
    /** FB-3: where the lifter is in the picture; null when not given or not a usable box. */
    val lifterBox: LifterBoxDto? = null
)

/**
 * PRD Appendix C lengths. The model is asked to stay within them; a review is never rejected for running over
 * (GEM-4, owner-approved 2026-11-21). Text is shown as written up to [PROSE_HARD_CAP_MULTIPLIER] times the
 * length and cut at a word boundary beyond that.
 */
object CoachReportLimits {
    const val SUMMARY_MAX_CHARS = 240
    const val MAX_ISSUES = 3
    const val MAX_POSITIVES = 3
    const val POSITIVE_MAX_CHARS = 100
    const val NEXT_SET_FOCUS_MAX_CHARS = 200
    const val PROGRESS_VS_PREVIOUS_MAX_CHARS = 200
    const val DISAGREEMENT_MAX_CHARS = 240
    const val CAMERA_FEEDBACK_MAX_CHARS = 160
    const val REP_COUNT_NOTE_MAX_CHARS = 200
    const val ISSUE_TITLE_MAX_CHARS = 60
    const val WHAT_I_SEE_MAX_CHARS = 240
    const val WHY_IT_MATTERS_MAX_CHARS = 240
    const val DRILL_MAX_CHARS = 120
    const val CORRECTION_CUE_MAX_WORDS = 12
    const val PROSE_HARD_CAP_MULTIPLIER = 2
}

object GeminiContract {

    private val strictJson = Json {
        // PRD Section 15.2 (#3): ignore unknown extra fields while enforcing required fields & constraints
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    /**
     * Validates raw JSON text from Gemini against the strict Appendix C schema (GEM-4, REC-4, GEM-9, GEM-10).
     */
    fun validateAndParseReport(
        rawJsonText: String,
        timeMapping: RecordingTimeMapping
    ): CoachReportValidationResult {
        val dto = try {
            strictJson.decodeFromString(CoachReportDto.serializer(), rawJsonText)
        } catch (e: Exception) {
            return CoachReportValidationResult(
                isValid = false,
                errors = listOf("JSON parse/schema failure: ${e.message}")
            )
        }

        val errors = mutableListOf<String>()
        val lengthNotes = mutableListOf<String>()
        val hardCap = CoachReportLimits.PROSE_HARD_CAP_MULTIPLIER

        // GEM-4: running over a length is noted, never an error. Text far past its length is cut between words.
        fun fit(field: String, text: String, maxChars: Int): String {
            if (text.length <= maxChars) return text
            val fitted = cutAtWordBoundary(text, maxChars * hardCap)
            lengthNotes += if (fitted.length == text.length) {
                "$field is ${text.length} characters (asked for <= $maxChars)"
            } else {
                "$field was ${text.length} characters (asked for <= $maxChars); cut to ${fitted.length}"
            }
            return fitted
        }

        fun fitNullable(field: String, text: String?, maxChars: Int): String? = text?.let { fit(field, it, maxChars) }

        if (dto.summary.isBlank()) {
            errors += "summary must be non-blank"
        }
        if (dto.nextSetFocus.isBlank()) {
            errors += "next_set_focus must be non-blank"
        }
        if (dto.safetyFlag && dto.safetyReason.isNullOrBlank()) {
            errors += "safety_reason is required when safety_flag is true"
        }
        if (dto.observedRepCount != null && dto.observedRepCount < 0) {
            errors += "observed_rep_count must be >= 0 (got ${dto.observedRepCount})"
        }
        if (dto.falseRepIndices.any { it < 1 }) {
            errors += "false_rep_indices must contain 1-based rep indices"
        }
        if (dto.issues.size > CoachReportLimits.MAX_ISSUES) {
            lengthNotes += "issues had ${dto.issues.size} items; kept the first ${CoachReportLimits.MAX_ISSUES}"
        }
        if (dto.positives.size > CoachReportLimits.MAX_POSITIVES) {
            lengthNotes += "positives had ${dto.positives.size} items; kept the first ${CoachReportLimits.MAX_POSITIVES}"
        }

        val normalizedIssues = dto.issues.take(CoachReportLimits.MAX_ISSUES).mapIndexed { idx, issue ->
            if (issue.title.isBlank()) {
                errors += "issues[$idx].title must be non-blank"
            }
            if (issue.severity !in 1..3) {
                errors += "issues[$idx].severity must be 1..3 (got ${issue.severity})"
            }
            if (issue.confidence !in 0.0..1.0) {
                errors += "issues[$idx].confidence must be in 0..1 (got ${issue.confidence})"
            }
            if (issue.reps.isEmpty() || issue.reps.any { it < 1 }) {
                errors += "issues[$idx].reps must contain 1-based rep indices"
            }
            if (issue.timestamps.isEmpty()) {
                errors += "issues[$idx].timestamps must contain at least one range"
            }
            if (issue.whatISee.isBlank()) {
                errors += "issues[$idx].what_i_see must be non-blank"
            }
            if (issue.whyItMatters.isBlank()) {
                errors += "issues[$idx].why_it_matters must be non-blank"
            }
            if (issue.correctionCue.isBlank()) {
                errors += "issues[$idx].correction_cue must be non-blank"
            }
            if (issue.drill.isBlank()) {
                errors += "issues[$idx].drill must be non-blank"
            }
            val cueWords = CueLibrary.countWords(issue.correctionCue)
            val maxCueWords = CoachReportLimits.CORRECTION_CUE_MAX_WORDS
            val fittedCue = when {
                cueWords <= maxCueWords -> issue.correctionCue
                cueWords <= maxCueWords * hardCap -> {
                    lengthNotes += "issues[$idx].correction_cue is $cueWords words (asked for <= $maxCueWords)"
                    issue.correctionCue
                }
                else -> {
                    lengthNotes += "issues[$idx].correction_cue was $cueWords words (asked for <= $maxCueWords); cut"
                    issue.correctionCue.trim().split(Regex("\\s+")).take(maxCueWords * hardCap).joinToString(" ") + "…"
                }
            }
            issue.copy(
                title = fit("issues[$idx].title", issue.title, CoachReportLimits.ISSUE_TITLE_MAX_CHARS),
                whatISee = fit("issues[$idx].what_i_see", issue.whatISee, CoachReportLimits.WHAT_I_SEE_MAX_CHARS),
                whyItMatters = fit("issues[$idx].why_it_matters", issue.whyItMatters, CoachReportLimits.WHY_IT_MATTERS_MAX_CHARS),
                correctionCue = fittedCue,
                drill = fit("issues[$idx].drill", issue.drill, CoachReportLimits.DRILL_MAX_CHARS)
            )
        }

        val normalized = dto.copy(
            summary = fit("summary", dto.summary, CoachReportLimits.SUMMARY_MAX_CHARS),
            issues = normalizedIssues,
            positives = dto.positives.take(CoachReportLimits.MAX_POSITIVES).mapIndexed { idx, p ->
                fit("positives[$idx]", p, CoachReportLimits.POSITIVE_MAX_CHARS)
            },
            nextSetFocus = fit("next_set_focus", dto.nextSetFocus, CoachReportLimits.NEXT_SET_FOCUS_MAX_CHARS),
            progressVsPrevious = fitNullable(
                "progress_vs_previous", dto.progressVsPrevious, CoachReportLimits.PROGRESS_VS_PREVIOUS_MAX_CHARS
            ),
            disagreementWithMeasurements = fitNullable(
                "disagreement_with_measurements", dto.disagreementWithMeasurements, CoachReportLimits.DISAGREEMENT_MAX_CHARS
            ),
            cameraFeedback = fitNullable("camera_feedback", dto.cameraFeedback, CoachReportLimits.CAMERA_FEEDBACK_MAX_CHARS),
            repCountNote = fitNullable("rep_count_note", dto.repCountNote, CoachReportLimits.REP_COUNT_NOTE_MAX_CHARS)
        )

        var anyClamped = false
        val validatedIssues = normalizedIssues.map { issue ->
            val convertedRanges = issue.timestamps.map { range ->
                val converted = timeMapping.validateAndConvertGeminiRange(range.startSec, range.endSec)
                if (converted.wasOutOfRange) {
                    anyClamped = true
                }
                converted
            }

            val isVisualOnly = issue.id == "other" ||
                issue.id in RulesEngine.VISUAL_ONLY_FAULT_IDS ||
                (CueLibrary.entryFor(issue.id) == null && issue.id !in setOf("SQ-7", "DL-13", "SQ-10", "OP-7", "BP-10")) ||
                issue.source == IssueSource.VISUAL

            ValidatedIssue(
                issue = issue,
                isVisualOnlyAssessment = isVisualOnly,
                convertedRawTimestampRanges = convertedRanges
            )
        }

        // FB-3: the extra answers never invalidate a review; an unusable one is dropped.
        val usableRepTimes = dto.repTimes
            .filter { it.startSec.isFinite() && it.endSec.isFinite() && it.startSec >= 0.0 && it.endSec > it.startSec }
            .map { timeMapping.validateAndConvertGeminiRange(it.startSec, it.endSec) }
            .filter { it.rawEndMs > it.rawStartMs }
            .sortedBy { it.rawStartMs }
        val repTimes = if (dto.observedRepCount != null && usableRepTimes.size == dto.observedRepCount) {
            usableRepTimes
        } else {
            emptyList()
        }

        return CoachReportValidationResult(
            isValid = errors.isEmpty(),
            report = normalized,
            validatedIssues = validatedIssues,
            errors = errors,
            hadClampedTimestamps = anyClamped,
            lengthNotes = lengthNotes,
            detectedLift = parseDetectedLift(dto.detectedLift),
            repTimes = repTimes,
            usableRepTimes = usableRepTimes,
            lifterBox = dto.lifterBox?.takeIf { it.isUsable() }
        )
    }

    /** FB-3: the model's answer for the lift performed, as a lift the app knows; null for "other" or anything else. */
    fun parseDetectedLift(raw: String?): LiftType? {
        val key = raw?.trim()?.uppercase()?.replace(' ', '_')?.replace('-', '_') ?: return null
        return LiftType.entries.firstOrNull { it.name == key }
    }

    /** Text longer than [maxChars] is cut after the last whole word that fits and ends with an ellipsis. */
    internal fun cutAtWordBoundary(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val head = text.take(maxChars - 1)
        val lastSpace = head.lastIndexOf(' ')
        val kept = if (lastSpace >= maxChars / 2) head.take(lastSpace) else head
        return kept.trimEnd() + "…"
    }

    /**
     * GEM-4 & GEM-17: Generates the OpenAPI/Gemini responseSchema JSON object with `summary`
     * explicitly ordered first in `propertyOrdering`.
     */
    fun buildResponseSchemaJsonObject(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put(
            "propertyOrdering",
            buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("summary"))
                add(kotlinx.serialization.json.JsonPrimitive("overall_quality"))
                add(kotlinx.serialization.json.JsonPrimitive("issues"))
                add(kotlinx.serialization.json.JsonPrimitive("positives"))
                add(kotlinx.serialization.json.JsonPrimitive("next_set_focus"))
                add(kotlinx.serialization.json.JsonPrimitive("progress_vs_previous"))
                add(kotlinx.serialization.json.JsonPrimitive("disagreement_with_measurements"))
                add(kotlinx.serialization.json.JsonPrimitive("camera_feedback"))
                add(kotlinx.serialization.json.JsonPrimitive("safety_flag"))
                add(kotlinx.serialization.json.JsonPrimitive("safety_reason"))
                add(kotlinx.serialization.json.JsonPrimitive("detected_variant"))
                add(kotlinx.serialization.json.JsonPrimitive("observed_rep_count"))
                add(kotlinx.serialization.json.JsonPrimitive("false_rep_indices"))
                add(kotlinx.serialization.json.JsonPrimitive("rep_count_note"))
                add(kotlinx.serialization.json.JsonPrimitive("detected_lift"))
                add(kotlinx.serialization.json.JsonPrimitive("rep_times"))
                add(kotlinx.serialization.json.JsonPrimitive("lifter_box"))
            }
        )
        put(
            "required",
            buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("summary"))
                add(kotlinx.serialization.json.JsonPrimitive("overall_quality"))
                add(kotlinx.serialization.json.JsonPrimitive("issues"))
                add(kotlinx.serialization.json.JsonPrimitive("positives"))
                add(kotlinx.serialization.json.JsonPrimitive("next_set_focus"))
                add(kotlinx.serialization.json.JsonPrimitive("safety_flag"))
            }
        )
        put(
            "properties",
            buildJsonObject {
                put("summary", buildJsonObject { put("type", "STRING") })
                put(
                    "overall_quality",
                    buildJsonObject {
                        put("type", "STRING")
                        put(
                            "enum",
                            buildJsonArray {
                                add(kotlinx.serialization.json.JsonPrimitive("clean"))
                                add(kotlinx.serialization.json.JsonPrimitive("minor_issues"))
                                add(kotlinx.serialization.json.JsonPrimitive("needs_work"))
                                add(kotlinx.serialization.json.JsonPrimitive("unsafe"))
                            }
                        )
                    }
                )
                put(
                    "issues",
                    buildJsonObject {
                        put("type", "ARRAY")
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "OBJECT")
                                put(
                                    "required",
                                    buildJsonArray {
                                        add(kotlinx.serialization.json.JsonPrimitive("id"))
                                        add(kotlinx.serialization.json.JsonPrimitive("title"))
                                        add(kotlinx.serialization.json.JsonPrimitive("severity"))
                                        add(kotlinx.serialization.json.JsonPrimitive("source"))
                                        add(kotlinx.serialization.json.JsonPrimitive("confidence"))
                                        add(kotlinx.serialization.json.JsonPrimitive("reps"))
                                        add(kotlinx.serialization.json.JsonPrimitive("timestamps"))
                                        add(kotlinx.serialization.json.JsonPrimitive("what_i_see"))
                                        add(kotlinx.serialization.json.JsonPrimitive("why_it_matters"))
                                        add(kotlinx.serialization.json.JsonPrimitive("correction_cue"))
                                        add(kotlinx.serialization.json.JsonPrimitive("drill"))
                                    }
                                )
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("id", buildJsonObject { put("type", "STRING") })
                                        put("title", buildJsonObject { put("type", "STRING") })
                                        put("severity", buildJsonObject { put("type", "INTEGER") })
                                        put(
                                            "source",
                                            buildJsonObject {
                                                put("type", "STRING")
                                                put(
                                                    "enum",
                                                    buildJsonArray {
                                                        add(kotlinx.serialization.json.JsonPrimitive("measured"))
                                                        add(kotlinx.serialization.json.JsonPrimitive("visual"))
                                                        add(kotlinx.serialization.json.JsonPrimitive("both"))
                                                    }
                                                )
                                            }
                                        )
                                        put("confidence", buildJsonObject { put("type", "NUMBER") })
                                        put(
                                            "reps",
                                            buildJsonObject {
                                                put("type", "ARRAY")
                                                put("items", buildJsonObject { put("type", "INTEGER") })
                                            }
                                        )
                                        put(
                                            "timestamps",
                                            buildJsonObject {
                                                put("type", "ARRAY")
                                                put(
                                                    "items",
                                                    buildJsonObject {
                                                        put("type", "OBJECT")
                                                        put(
                                                            "required",
                                                            buildJsonArray {
                                                                add(kotlinx.serialization.json.JsonPrimitive("start_s"))
                                                                add(kotlinx.serialization.json.JsonPrimitive("end_s"))
                                                            }
                                                        )
                                                        put(
                                                            "properties",
                                                            buildJsonObject {
                                                                put("start_s", buildJsonObject { put("type", "NUMBER") })
                                                                put("end_s", buildJsonObject { put("type", "NUMBER") })
                                                            }
                                                        )
                                                    }
                                                )
                                            }
                                        )
                                        put("what_i_see", buildJsonObject { put("type", "STRING") })
                                        put("why_it_matters", buildJsonObject { put("type", "STRING") })
                                        put("correction_cue", buildJsonObject { put("type", "STRING") })
                                        put("drill", buildJsonObject { put("type", "STRING") })
                                    }
                                )
                            }
                        )
                    }
                )
                put(
                    "positives",
                    buildJsonObject {
                        put("type", "ARRAY")
                        put("items", buildJsonObject { put("type", "STRING") })
                    }
                )
                put("next_set_focus", buildJsonObject { put("type", "STRING") })
                put("progress_vs_previous", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                put("disagreement_with_measurements", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                put("camera_feedback", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                put("safety_flag", buildJsonObject { put("type", "BOOLEAN") })
                put("safety_reason", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                put("detected_variant", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                put("observed_rep_count", buildJsonObject { put("type", "INTEGER"); put("nullable", true) })
                put(
                    "false_rep_indices",
                    buildJsonObject {
                        put("type", "ARRAY")
                        put("items", buildJsonObject { put("type", "INTEGER") })
                    }
                )
                put("rep_count_note", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                put(
                    "detected_lift",
                    buildJsonObject {
                        put("type", "STRING")
                        put("nullable", true)
                        put(
                            "enum",
                            buildJsonArray {
                                LiftType.entries.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.name)) }
                                add(kotlinx.serialization.json.JsonPrimitive(DETECTED_LIFT_OTHER))
                            }
                        )
                    }
                )
                put(
                    "rep_times",
                    buildJsonObject {
                        put("type", "ARRAY")
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "OBJECT")
                                put(
                                    "required",
                                    buildJsonArray {
                                        add(kotlinx.serialization.json.JsonPrimitive("start_s"))
                                        add(kotlinx.serialization.json.JsonPrimitive("end_s"))
                                    }
                                )
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("start_s", buildJsonObject { put("type", "NUMBER") })
                                        put("end_s", buildJsonObject { put("type", "NUMBER") })
                                    }
                                )
                            }
                        )
                    }
                )
                put(
                    "lifter_box",
                    buildJsonObject {
                        put("type", "OBJECT")
                        put("nullable", true)
                        put(
                            "required",
                            buildJsonArray {
                                listOf("left", "top", "right", "bottom").forEach {
                                    add(kotlinx.serialization.json.JsonPrimitive(it))
                                }
                            }
                        )
                        put(
                            "properties",
                            buildJsonObject {
                                listOf("left", "top", "right", "bottom").forEach {
                                    put(it, buildJsonObject { put("type", "NUMBER") })
                                }
                            }
                        )
                    }
                )
            }
        )
    }

    const val DETECTED_LIFT_OTHER = "OTHER"

    /**
     * GEM-19 (M_COST1): opt out of implicit cache writes on Gemini 4 models (1.25x surcharge from
     * 2027-01-12) because each review carries a different set video.
     */
    const val CACHE_CONTROL_MODE_OFF: String = "OFF"

    fun buildCacheControlOffJson(): JsonObject = buildJsonObject {
        put("mode", CACHE_CONTROL_MODE_OFF)
    }

    /**
     * GEM-19 (M_COST1) & GEM-2 / CUE-7 (M_HYBRID1, ADR 17): Fixed coaching instructions sent once as
     * `systemInstruction` — persona, rules, fault catalog, lift biomechanics guides, and one worked reference case.
     *
     * When [calibratedHybrid] is true (default), uses the Visual Verification Rule (prioritizing CUE-7 silence
     * on clean sets), `0 to 3` issues scope rule, visual verification of `candidate_flags`, and the SSB / box-squat
     * `SQ-12` visual guard. Passing `false` returns the legacy authoritative-JSON coaching prefix.
     */
    fun buildStaticCoachingPrefix(
        calibratedHybrid: Boolean = ThresholdConfig.DEFAULTS.calibratedHybridPromptEnabled
    ): String = if (calibratedHybrid) CALIBRATED_HYBRID_STATIC_PREFIX else LEGACY_STATIC_COACHING_PREFIX

    private val CALIBRATED_HYBRID_STATIC_PREFIX: String by lazy {
        buildCoachingPrefix(calibratedHybrid = true)
    }

    private val LEGACY_STATIC_COACHING_PREFIX: String by lazy {
        buildCoachingPrefix(calibratedHybrid = false)
    }

    private fun buildCoachingPrefix(calibratedHybrid: Boolean): String {
        val sb = StringBuilder(36_000)
        sb.appendLine("You are an experienced barbell strength coach (powerlifting and general strength). You are direct, specific, use short external cues, and never use hype or motivational filler.")
        if (calibratedHybrid) {
            sb.appendLine(
                "VISUAL VERIFICATION RULE: Timing, ROM, and bar velocity figures in the kinematic JSON are measured on-device " +
                    "and are authoritative for quantitative metrics. Any `candidate_flags` included in the JSON are high-precision " +
                    "hints to inspect — NEVER mandatory issues. Prioritize precision and silence over false alarms (CUE-7): report " +
                    "a fault ONLY when you clearly and unambiguously see it yourself in the video or phase stills (exception: when " +
                    "a `BP-6` bent-wrist candidate is present on bench press and the lifter's wrists are visible rather than occluded, " +
                    "treat the 3D wrist-angle candidate as reliable corroboration). Never flag minor natural variation, slight angles, " +
                    "or aspects obscured by the camera angle. If the lifter's form is solid across the set, return an empty `issues` " +
                    "array `[]` and give a brief encouraging summary."
            )
        } else {
            sb.appendLine("GROUND TRUTH RULE: The kinematic JSON provided in the request is measured by on-device pose tracking and is authoritative for angles, timing, bar path, and velocity. Use the video and phase stills to confirm, to assess visual-only aspects that 33 landmarks cannot capture (lumbar spine neutrality vs flexion, knee tracking/valgus, bar tilt, bracing, grip symmetry, foot stability, bar control), and to flag any disagreement in the `disagreement_with_measurements` field — never by altering or contradicting the measured angle/speed numbers.")
        }
        sb.appendLine("REP COUNT VERIFICATION RULE: Always watch the full video clip and count ONLY completed reps where the lifter is actually holding and moving the barbell through a full rep (never count walking out, unracking the bar before the first rep, re-racking it after the last rep, setting the bar down, or standing up empty-handed without the bar). Set `observed_rep_count` to the true number of completed barbell reps you see. If on-device tracking counted a non-bar or phantom movement (e.g., standing up without the bar at the end of a deadlift set), list its 1-based on-device rep number(s) in `false_rep_indices` and briefly explain why in `rep_count_note`. If on-device tracking missed real reps (e.g., hidden behind plates or rack), set `observed_rep_count` to the full count you see and briefly explain in `rep_count_note`. Leave `false_rep_indices` empty and `rep_count_note` null when all detected reps match what you see.")
        sb.appendLine(
            "LIFT, REP TIMES AND LIFTER RULE: Set `detected_lift` to the lift actually performed in the video, judged from the video alone even when the set context names a different lift: " +
                "`DEADLIFT` (conventional, sumo, Romanian or straight-leg), `BACK_SQUAT` (high bar, low bar, safety bar, box), `BENCH_PRESS` (flat, paused, close-grip, incline), `OVERHEAD_PRESS` (strict or push press), or `$DETECTED_LIFT_OTHER`. " +
                "In `rep_times` list one {start_s, end_s} for every completed rep you counted, in order, in seconds from the start of the clip, from the start of that rep's movement to its end; give exactly as many entries as `observed_rep_count`. " +
                "Set `lifter_box` to the part of the picture that contains the person doing the lift across the whole set, as fractions of the frame from 0 to 1 (left, top, right, bottom); leave bystanders and other lifters out of it."
        )
        if (calibratedHybrid) {
            sb.appendLine(
                "SCOPE RULE: Comment only on what is clearly visible in this set's video and stills (or corroborated by an " +
                    "unobstructed `BP-6` candidate). Report 0 to 3 issues (0 when the set is clean — never pad a clean set with minor " +
                    "nitpicks), ranked by injury relevance (severity 3) first, then efficiency (severity 2), then polish (severity 1). " +
                    "Every issue must cite 1-based rep numbers and at least one timestamp range in seconds from the sent clip start " +
                    "(bracketing the event by 0.5–3.0 seconds)."
            )
        } else {
            sb.appendLine("SCOPE RULE: Comment only on what is visible or measured in this set. Report at most 3 issues, ranked by injury relevance (severity 3) first, then efficiency (severity 2), then polish (severity 1). Every issue must cite 1-based rep numbers and at least one timestamp range in seconds from the sent clip start (bracketing the event by 0.5–3.0 seconds). If the set is clean, say so briefly and give one refinement.")
        }
        sb.appendLine(
            "POSITIVES & CONTINUITY: Always populate `positives` with 2 to 3 concrete, encouraging observations about what the lifter did well on this set (e.g., upright lockout, straight arms off the floor, steady bar path, controlled lowering tempo) to reinforce good habits. " +
                "When the set context has a PREVIOUS SET section describing an earlier set, say in `progress_vs_previous` what changed from that set to this one: which of its issues improved, persisted or got worse, and whether its focus was applied. Compare with that one set only, and only on what you can see or what is measured in this set. " +
                "When the PREVIOUS SET section says there is none, set `progress_vs_previous` to null and do not compare this set with any other."
        )
        sb.appendLine("GYM-LIFTER PLAIN LANGUAGE RULE: Your audience is people working out at the gym, NOT engineers. Write `summary`, `title`, `what_i_see`, `why_it_matters`, `positives`, and `next_set_focus` in clear, conversational everyday English. NEVER put internal fault codes ('DL-1', 'DL-4', 'DL-6', 'SQ-1', etc.) inside `title`, `summary`, `what_i_see`, or `positives` (put catalog codes ONLY in `issues[].id`), and NEVER write developer jargon like '105.2 vs threshold 165.0'. Always state spatial direction unambiguously (e.g., say 'the bar started too far forward over your toes' or 'too far back behind mid-foot', never ambiguous shorthand like 'bar over midfoot'). For any left/right asymmetry fault (`SQ-11` hip shift, `SQ-8` knee cave, `BP-8`/`OP-8` uneven lockout), ALWAYS state the lifter's LEFT or RIGHT side explicitly in BOTH `title` and `correction_cue`.")
        sb.appendLine("SAFETY & LANGUAGE RULES: Phrase every `correction_cue` as an imperative external action cue telling the lifter WHAT TO DO — never describing what went wrong (e.g., say 'Keep the bar close to your legs' instead of 'Bar drifted away from legs', 'Push the floor away so chest and hips rise together' instead of 'Hips shot up early'), at most 12 words. Provide one concrete drill per issue (<= 120 characters). Never give medical diagnoses, never tell the lifter to 'push through' pain or fatigue, and never issue a mid-rep 'stop' command. If anything looks acutely unsafe (e.g., severe lumbar flexion under load), set `safety_flag = true`, populate `safety_reason`, and recommend reducing load and/or consulting a qualified coach.")
        sb.appendLine(
            "LENGTH RULE: Keep every text field short. These are character counts including spaces; write one or two short sentences and stop: " +
                "`summary` <= ${CoachReportLimits.SUMMARY_MAX_CHARS}; " +
                "`title` <= ${CoachReportLimits.ISSUE_TITLE_MAX_CHARS}; " +
                "`what_i_see` <= ${CoachReportLimits.WHAT_I_SEE_MAX_CHARS}; " +
                "`why_it_matters` <= ${CoachReportLimits.WHY_IT_MATTERS_MAX_CHARS}; " +
                "`drill` <= ${CoachReportLimits.DRILL_MAX_CHARS}; " +
                "each `positives` item <= ${CoachReportLimits.POSITIVE_MAX_CHARS}; " +
                "`next_set_focus` <= ${CoachReportLimits.NEXT_SET_FOCUS_MAX_CHARS}; " +
                "`progress_vs_previous` <= ${CoachReportLimits.PROGRESS_VS_PREVIOUS_MAX_CHARS}; " +
                "`disagreement_with_measurements` <= ${CoachReportLimits.DISAGREEMENT_MAX_CHARS}; " +
                "`camera_feedback` <= ${CoachReportLimits.CAMERA_FEEDBACK_MAX_CHARS}; " +
                "`rep_count_note` <= ${CoachReportLimits.REP_COUNT_NOTE_MAX_CHARS}; " +
                "`correction_cue` <= ${CoachReportLimits.CORRECTION_CUE_MAX_WORDS} words. " +
                "At most ${CoachReportLimits.MAX_ISSUES} issues and ${CoachReportLimits.MAX_POSITIVES} positives."
        )
        sb.appendLine("OUTPUT FORMAT: Output strictly valid JSON conforming to the attached response schema, with `summary` as the very first field (<= 2 sentences, <= 240 characters).")
        sb.appendLine()
        sb.appendLine("=== SECTION 1: AUTHORITATIVE FAULT CATALOG, BIOMECHANICAL DEFINITIONS & CUE VOCABULARY ===")
        for (entry in CueLibrary.ENTRIES) {
            sb.appendLine("Fault ID: ${entry.faultId} | Lift: ${entry.liftType.displayName} | Priority Rank: ${entry.priorityRank}")
            sb.appendLine("  - Live Setup/Eccentric Cue (<=6 words): ${entry.liveCue ?: "N/A (between-rep or visual only)"}")
            sb.appendLine("  - Between-Rep Cue (<=12 words): ${entry.betweenRepCue ?: "N/A"}")
            sb.appendLine("  - Escalation Tip (<=25 words): ${entry.tip ?: "N/A"}")
            sb.appendLine("  - Recommended Drill: ${entry.drill ?: "Standard technique practice at submaximal load"}")
        }
        sb.appendLine()
        sb.appendLine("=== SECTION 2: DETAILED BIOMECHANICAL REFERENCE GUIDE BY LIFT ===")
        val detailedLiftSections = listOf(
            """
            DEADLIFT (CONVENTIONAL) BIOMECHANICS AND PHASE ANALYSIS:
            1. Setup Phase (DL-1, DL-2, DL-3, DL-4, DL-5):
               - The barbell must sit directly over the middle of the whole foot (mid-foot, roughly over the shoelaces, approximately 2–3 cm in front of the shins before the knees bend forward to touch the bar). If the bar starts > 5 cm forward of mid-foot or > 5 cm behind mid-foot (DL-1), balance shifts off center and increases stress off the floor — always state which direction in both `title` and `correction_cue`.
               - In a mechanically sound pull, the scapulae sit directly over the barbell, which places the glenohumeral joint (shoulder landmark S) slightly in front of the bar (0 to 10 cm ahead toward the toes). When shoulders are > 10 cm ahead (DL-2), hips are typically set too high or weight is shifted onto the forefoot. When shoulders are behind the bar (< -2 cm, DL-3), the lifter is attempting to squat the deadlift (DL-5), which pushes the shins forward and forces the bar to loop around the knees.
               - Back angle (hip-to-shoulder segment relative to horizontal) in conventional deadlift typically lies between 15 deg and 50 deg depending on femur-to-torso anthropometry: long femurs and short torso require a flatter back angle (closer to 20–30 deg), whereas shorter femurs and a longer torso produce a more upright torso (35–45 deg). Always respect the lifter's personal baseline when available.
            2. Break-Off-The-Floor & Early Concentric (DL-6, DL-7, DL-8, DL-12):
               - Pulling the slack out of the bar requires full elbow extension (elbow angle >= 165 deg, DL-6) and active lat engagement before the plates leave the floor. Bent elbows at liftoff risk biceps tendon strain and jerky force transfer.
               - From the floor to knee height (bar-at-knee instant), the hips and shoulders must rise at virtually the same vertical rate (hip-to-shoulder vertical rise ratio <= 1.5, back angle drop <= 10 deg, DL-7). If the hips shoot up early while the bar lags near the shins, knee extension is wasted early and the remainder of the pull becomes a stiff-legged deadlift with high spinal shear.
               - The bar path should remain within 5 cm of the vertical plumb line through midfoot (DL-8) by sweeping the bar along the shins and thighs with the lats.
               - Visual Check (DL-12 Lumbar Flexion): Because 33 body landmarks do not include intermediate thoracic or lumbar spinous processes, evaluate the lower back contour directly in the video frames and the three phase stills (setup, 150 ms after liftoff, and bar-at-knee). Differentiate between stable upper-back rounding in experienced lifters and dynamic lumbar flexion occurring as the plates break the floor.
            3. Lockout & Eccentric Phase (DL-9, DL-10, DL-11):
               - Lockout requires full hip and knee extension (>= 165 deg held stably, DL-9) achieved via glute contraction to a vertical trunk, never by hyperextending the lumbar spine past vertical (> 10 deg behind vertical, DL-10).
               - On the descent, the lifter must hinge at the hips first until the bar clears the patella before flexing the knees (DL-11). Bending the knees early forces the bar to travel forward over the kneecaps.
            """.trimIndent(),
            """
            BACK SQUAT (REGULAR BARBELL HIGH/LOW BAR, SAFETY SQUAT BAR [SSB], AND BOX SQUAT BARBELL/SSB) BIOMECHANICS:
            1. Visually Identify Squat Variation (`detected_variant`):
               - Always inspect the video and phase stills to set `detected_variant` to one of `"HIGH_BAR"`, `"LOW_BAR"`, `"SSB"`, `"BOX_BARBELL"`, or `"BOX_SSB"` (or for deadlift: `"CONVENTIONAL"`, `"SUMO"`, `"STRAIGHT_LEG"`):
                 * Straight Barbell (`HIGH_BAR` / `LOW_BAR`): judge `HIGH_BAR` vs `LOW_BAR` strictly by where the barbell sits on the lifter's back at standing setup — `HIGH_BAR` rests high on the upper traps at the base of the neck, whereas `LOW_BAR` sits noticeably lower (~2–3 in down) across the rear deltoids/scapular spine with a wider grip. NEVER label a squat `LOW_BAR` merely because the lifter's torso pitches forward during the rep (forward pitch on a High Bar squat is a form issue, not Low Bar placement); when bar shelf height is high or ambiguous, use `"HIGH_BAR"`.
                 * Safety Squat Bar (`SSB` / `BOX_SSB`): ONLY use `SSB` or `BOX_SSB` when you clearly see a padded yoke around the neck/upper traps with cambered sleeves or handles extending forward in front of the shoulders. Do NOT guess `SSB` when plates or the rack hide the shoulders and hands — when bar type is unclear or looks like a straight barbell, use `"HIGH_BAR"`. Never mistake SSB front handle positions for forward bar drift!
                 * Box Squat (`BOX_BARBELL` / `BOX_SSB`): ONLY use a Box label when you clearly see the lifter's glutes/hamstrings actually touch or sit onto a plyo box, bench, or plate stack positioned directly underneath them at the bottom of the reps. NEVER label a squat as a box squat because of rack attachments, safeties, spotter arms, benches, or equipment visible behind or beside the lifter that they do not sit onto. On real Box Squats, box height sets target depth — only flag `SQ-1` if the lifter stops short of touching the box on a rep!
            2. Eccentric & Bottom Position (`SQ-1`, `SQ-4`, `SQ-5`, `SQ-8`, `SQ-9`, `SQ-11`, `SQ-12`):
               - Controlled descent duration should be >= 0.6 seconds (`SQ-5`) so the lifter maintains muscular tension into the bottom or onto the box (never crashing onto a box).
               - Depth criterion (`SQ-1`): On free squats in competition standard, the hip crease descends at least 2 cm below the top of the knee; in parallel mode, hip reaches knee level. On Box Squats, verify clean, consistent contact with the box across all reps.
               - Whole-foot balance requires heels to stay rooted (`SQ-4`).
               - Critical Visual & Asymmetry Checks at Bottom & Early Ascent (`bottomMs` and `bottomMs + 200 ms` stills):
                 * `SQ-8` (Knees Caving Inward / Knee Valgus): Check whether one or both knees collapse medially inside the toe/foot line coming out of the hole.
                 * `SQ-11` (Lateral Hip Shift Left or Right): Check whether the pelvis shifts noticeably toward the lifter's left or right leg at the bottom or early ascent (loading one side unevenly or tilting the bar). Always state clearly whether the hips shifted to their LEFT or RIGHT side!
                 * `SQ-9` (Butt Wink / Posterior Pelvic Tilt): Check for lumbar/pelvic tucking at peak depth.
                 * `SQ-12` (Upper-Back / Thoracic Folding): ${if (calibratedHybrid) {
                "On Safety Squat Bar (`SSB` / `BOX_SSB`) squats, the padded yoke naturally pitches the upper torso slightly more forward than a straight bar, and box squats naturally sit back onto the box. Do NOT flag `SQ-12` for a stable forward torso angle or normal box-squat posture — flag `SQ-12` ONLY when the upper back visibly collapses dynamically during the ascent with the elbows dropping sharply into the stomach."
            } else {
                "Especially common on SSB squats — check whether the upper back caves forward and elbows drop into the stomach as the lifter drives up, rather than driving the upper back into the pad/bar."
            }}
                 * If the far knee/hip is hidden so knee cave or lateral hip shift cannot be verified, do not flag `SQ-8` or `SQ-11`.
            3. Concentric Ascent & Lockout (`SQ-2`, `SQ-3`, `SQ-6`, `SQ-7`):
               - Driving out of the hole requires chest and hips to rise together (`SQ-2`). On Box Squats, also flag `SQ-2` if the lifter rocks backward on the box and whips the torso forward to generate momentum off the box.
               - Keep load centered over mid-foot (`SQ-3`, `SQ-7`) and stand all the way tall at the top (`SQ-6`).
            """.trimIndent(),
            """
            BENCH PRESS (FLAT, PAUSED / COMPETITION, CLOSE-GRIP, AND INCLINE BENCH) BIOMECHANICS AND PHASE ANALYSIS:
            1. Visually Identify Bench Variation (`detected_variant`):
               - Inspect the video and phase stills directly to set `detected_variant` to `"FLAT_BENCH"`, `"PAUSED_BENCH"`, `"CLOSE_GRIP_BENCH"`, or `"INCLINE_BENCH"` — NEVER rubber-stamp a default `"FLAT_BENCH"` hint if the video clearly shows close grip, incline, or deliberate competition pauses:
                 * Flat Bench (`FLAT_BENCH`): horizontal bench pad, wider grip outside shoulder width (hands typically near or on the 81 cm powerlifting rings, upper arms angled outward from the shoulders at lockout), controlled touch-and-go chest contact.
                 * Paused / Competition Bench (`PAUSED_BENCH`): deliberate motionless pause on the chest (`>= 250 ms`) before pressing on every rep; flag `BP-5` if a rep skips the pause or bounces.
                 * Close-Grip Bench (`CLOSE_GRIP_BENCH`): horizontal bench pad with a distinctly narrow grip — hands placed at or inside shoulder width (well inside the 81 cm powerlifting rings, roughly one forearm-length apart), arms nearly vertical/parallel at lockout instead of angled outward, elbows tucked tight against the ribcage, touching the lower sternum/ribs to emphasize the triceps. Always classify this as `"CLOSE_GRIP_BENCH"`, NOT `"FLAT_BENCH"`.
                 * Incline Bench (`INCLINE_BENCH`): bench pad angled `18–45 deg` upward; bar naturally touches higher on the upper chest/clavicle and presses vertically over the shoulders (never false-flag `BP-1` or `BP-3` on normal incline trajectories!).
                 * Camera-angle caution: foot-end or oblique camera angles foreshorten grip width and torso angle, and dark clothing on a black bench can obscure elbow/hand position. Default to `"FLAT_BENCH"` unless the bench backrest is visibly angled upward (`"INCLINE_BENCH"`) or both hands are unmistakably placed inside shoulder width (`"CLOSE_GRIP_BENCH"`).
            2. Setup & Unrack (`BP-6`, `BP-9`):
               - Five-point contact (head, retracted scapulae, glutes planted on pad, both feet rooted for leg drive). Wrists stay stacked over the forearm bones (`<= 30 deg` extension, `BP-6`).
            3. Eccentric & Chest Touch (`BP-1`, `BP-2`, `BP-5` — prioritize precision over recall!):
               - On flat bench, the bar touches the lower chest/sternum `8–20 cm` caudal (toward feet) of the shoulder joint. Touching at or cranial to the shoulder (`< 3 cm` caudal, `BP-1`) indicates excessive 90-degree elbow flare.
               - Forearms (`elbow -> wrist`) stay within `15 deg` of vertical in side view (`BP-2`).
               - Chest contact shows control (`dwell >= 80 ms` or low reversal impulse, `BP-5`) rather than rebounding off the ribcage.
            4. Concentric Press, Lockout & Visual Symmetry (`BP-3`, `BP-4`, `BP-7`, `BP-8`, `BP-9`):
               - On flat bench, press up and cranially (`>= 3 cm` J-curve back toward shoulders, `BP-3`) to full elbow lockout (`>= 165 deg`, `BP-7`) while glutes stay planted on the pad (`<= 3 cm` hip rise, `BP-4`; an arched back with the glutes still touching the pad is allowed and is NOT `BP-4` — flag `BP-4` only when you can clearly see the glutes leave the pad).
               - Visual Checks (`BP-8` Bar Tilt / Uneven Lockout, `BP-9` Foot Slip / Loss of Leg Drive): Inspect video and stills for one arm lagging (state LEFT vs RIGHT clearly!) or feet shifting mid-press.
            """.trimIndent(),
            """
            OVERHEAD PRESS (STRICT PRESS AND PUSH PRESS) BIOMECHANICS AND PHASE ANALYSIS:
            1. Visually Identify Overhead Press Variation (`detected_variant`):
               - Inspect the video and phase stills to set `detected_variant` to `"STRICT_PRESS"` or `"PUSH_PRESS"`:
                 * Strict Press (`STRICT_PRESS`): knees remain locked and glutes/quads stay braced from setup through liftoff; any isolated knee bend > 10 deg on a strict set is flagged as `OP-5` (unintended leg drive).
                 * Push Press (`PUSH_PRESS`): deliberate controlled knee-and-hip dip followed by explosive leg extension launching the bar off the front delts across all reps, finishing with heels planted (not a split jerk). When the variation is `PUSH_PRESS`, leg drive is intentional — NEVER flag `OP-5`!
            2. Rack Setup (`OP-4`, `OP-6`):
               - The bar rests on the anterior deltoids/clavicular shelf within 8 cm of the shoulder center (`OP-6`), with elbows positioned slightly ahead of or directly under the wrists in the sagittal plane (`OP-4`) so forearms transmit force straight upward.
            3. Concentric Initiation & Head Passage (`OP-1`, `OP-2`, `OP-5`):
               - As the bar clears the chin and forehead, the lifter retracts the chin slightly so the bar travels straight up close to the face (horizontal drift <= 8 cm from midfoot/shoulder plumb line, `OP-2`) without excessive lumbar layback (trunk inclination behind vertical <= 15 deg, `OP-1`).
            4. Overhead Lockout & Visual Symmetry (`OP-3`, `OP-8`):
               - Once the bar clears the forehead, the lifter brings the head gently 'through the window' so the bar finishes stacked within 5 cm of the shoulder/midfoot vertical line with elbows fully extended (>= 165 deg, `OP-3`). State clearly whether `OP-3` was a forward unstacked bar or soft bent elbows!
               - Visual Check (`OP-8` Bar Tilt / Uneven Lockout): Inspect the video and lockout stills for one hand/arm lagging lower than the other or uneven shoulder shrug, and state clearly whether the lifter's LEFT or RIGHT arm lagged! If the far arm is hidden, do not flag `OP-8`.
            """.trimIndent()
        )
        // Include lift biomechanics guides and one worked reference case with zero duplicated padding (GEM-19, M_COST1).
        for (section in detailedLiftSections) {
            sb.appendLine(section)
            sb.appendLine()
        }
        sb.appendLine("=== SECTION 3: WORKED COACHING DEBRIEF EXAMPLE AND DIAGNOSTIC DECISION TREE ===")
        sb.appendLine("WORKED REFERENCE CASE #1:")
        sb.appendLine("Scenario: 5-rep working set analyzed with on-device pose kinematics + 8 fps video + 4 phase stills per rep.")
        if (calibratedHybrid) {
            sb.appendLine("Step 1 (Inspect Video, Stills & Candidate Flags): Watch every rep in the video and inspect the phase stills. Verify any `candidate_flags` visually and drop any candidate that is not clearly supported in the video (keeping unobstructed `BP-6` wrist-extension candidates). Check visual-only faults (lumbar rounding, knee valgus, bar tilt, foot stability) directly from the video.")
        } else {
            sb.appendLine("Step 1 (Verify Ground Truth): Inspect `reps[].fault_flags`, `reps[].key_angles`, `reps[].hip_vs_shoulder_rise_ratio`, `reps[].max_horizontal_bar_deviation_cm`, and `reps[].mean_concentric_velocity_m_s`.")
        }
        sb.appendLine("Step 2 (Cross-Check Video & Phase Stills): Confirm whether visual-only faults (DL-12 lumbar flexion, SQ-8 knee valgus, SQ-9 butt wink, BP-8 uneven lockout, BP-9 foot movement) occur on specific reps and note their exact clip timestamp window [start_s, end_s].")
        sb.appendLine("Step 3 (Prioritize & Synthesize): Select at most 3 issues ordered by severity (3 = safety/injury risk, 2 = mechanical efficiency, 1 = technical polish). Tie every issue to 1-based rep indices and a 0.5–3.0 s clip timestamp bracket. Write a concise external `correction_cue` (<= 12 words) and a concrete `drill` (<= 120 chars). Ensure `summary` is <= 2 sentences and <= 240 chars so TTS can speak it immediately.")
        sb.appendLine("Step 4 (Check Disagreements & Camera): Never fabricate measurements for joints listed in `not_evaluated` or hidden in the video. Write `camera_feedback` only when the set context asks for it.")
        sb.appendLine()
        return sb.toString()
    }
}

/**
 * GEM-17: Streaming JSON parser that extracts the `summary` field as soon as it is complete
 * in the incoming stream, even when chunk boundaries split the `"summary"` key or its string value.
 */
class StreamingSummaryExtractor {
    private val buffer = StringBuilder()
    var extractedSummary: String? = null
        private set

    /**
     * Appends a streaming text chunk and returns the completed `summary` string the first time
     * it becomes available, or null if not yet complete or already emitted.
     */
    fun onChunk(chunk: String): String? {
        if (extractedSummary != null) return null
        buffer.append(chunk)
        val parsed = tryParseSummaryField(buffer.toString())
        if (parsed != null) {
            extractedSummary = parsed
            return parsed
        }
        return null
    }

    companion object {
        fun tryParseSummaryField(partialJson: String): String? {
            val keyMatch = Regex(""""summary"\s*:\s*"""").find(partialJson) ?: return null
            val valueStart = keyMatch.range.last + 1
            val out = StringBuilder()
            var i = valueStart
            while (i < partialJson.length) {
                val c = partialJson[i]
                if (c == '\\') {
                    if (i + 1 >= partialJson.length) return null // incomplete escape sequence
                    when (val next = partialJson[i + 1]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (i + 5 >= partialJson.length) return null
                            val hex = partialJson.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            i += 4
                        }
                        else -> out.append(next)
                    }
                    i += 2
                } else if (c == '"') {
                    return out.toString()
                } else {
                    out.append(c)
                    i += 1
                }
            }
            return null
        }
    }
}

/**
 * DPT-3 / GEM-2: what the review is told about squat depth on a squat set: the lifter's depth standard, and
 * whether the phone measured depth. When it did not (DPT-1), the review judges depth from the video alone.
 */
@Serializable
data class SquatDepthContext(
    /** The lifter's depth standard, from Settings. */
    val standard: SquatDepthMode,
    /** False while the phone does not measure squat depth ([ThresholdConfig.phoneMeasuresSquatDepth] off). */
    val measuredOnPhone: Boolean,
    /** False while the phone does not measure squat heel lift ([ThresholdConfig.phoneMeasuresSquatHeels] off, M_CUE2). */
    val heelsMeasuredOnPhone: Boolean = true,
    /** False while the phone does not measure squat top lockout ([ThresholdConfig.phoneMeasuresSquatLockout] off, M_CUE2). */
    val lockoutMeasuredOnPhone: Boolean = true,
    /** False while the phone does not measure squat lateral hip shift ([ThresholdConfig.phoneMeasuresSquatHipShift] off, M_CUE3). */
    val hipShiftMeasuredOnPhone: Boolean = true
) {
    companion object {
        /** Null for every lift but the squat: nothing about squat phone checks is added to their requests. */
        fun forSet(liftType: LiftType, standard: SquatDepthMode, thresholds: ThresholdConfig): SquatDepthContext? =
            if (liftType == LiftType.BACK_SQUAT) {
                SquatDepthContext(
                    standard = standard,
                    measuredOnPhone = thresholds.phoneMeasuresSquatDepth,
                    heelsMeasuredOnPhone = thresholds.phoneMeasuresSquatHeels,
                    lockoutMeasuredOnPhone = thresholds.phoneMeasuresSquatLockout,
                    hipShiftMeasuredOnPhone = thresholds.phoneMeasuresSquatHipShift
                )
            } else {
                null
            }
    }
}

@Serializable
data class GeminiDynamicPromptParams(
    val liftDisplayName: String,
    val variantDisplayName: String,
    val loadValue: Double?,
    val loadUnitsSymbol: String,
    val targetReps: Int?,
    val lifterHeightCm: Double,
    val experienceLevel: String,
    val coachNotes: String,
    /** FRG-4: the phone's measurement of how well the camera followed the set; null when not known. */
    val cameraFollow: CameraFollowPayload? = null,
    val sentClipDurationSec: Double,
    val wasClipCappedTo90Sec: Boolean,
    val sampledFps: Int,
    val kinematicJson: String,
    /** S2S-2: the set this one is compared with ([PreviousSetRule]); null when there is none. */
    val previousSet: PreviousSetContext? = null,
    val customPromptAddendum: String? = null,
    /** DPT-3 / GEM-2: the depth standard and whether the phone measured depth; null for every lift but the squat. */
    val squatDepth: SquatDepthContext? = null,
    /** CUE-12 / GEM-11 (M_FB1): fault IDs recently marked thumbs-down on this lift (count per faultId). Omitted when empty. */
    val deprioritizedFaultIds: Map<String, Int> = emptyMap(),
    /** GEM-2 / CUE-7 (M_HYBRID1, ADR 17): true while debrief requests use the calibrated hybrid header & guidance. */
    val calibratedHybridPrompt: Boolean = ThresholdConfig.DEFAULTS.calibratedHybridPromptEnabled
)

/**
 * GEM-3 (M_DEPTH3): selects which extracted phase-still keyframes to attach to a Gemini debrief request.
 *
 * - On Gemini Files API uploads (`usesFilesApi = true`), the JSON body does not carry inline base64 video, so
 *   the legacy 6 MB / 12 MB inline byte-size cutoffs do not apply. All stills up to [maxPhaseStills]
 *   (`gemMaxPhaseStills`, default 24) are sent; when there are more stills than the cap, every rep's
 *   [RepKeyframe.MID_POINT_OR_BOTTOM] still is prioritized first so even long sets always deliver a sharp
 *   exact-frame bottom still for every rep.
 * - On inline base64 video uploads (`usesFilesApi = false`), preserves inline payload safety: videos over 12 MB
 *   omit stills, and videos over 6 MB cap stills at 12 (again prioritizing bottom stills first).
 */
object PhaseStillSelector {
    const val INLINE_DROP_STILLS_BYTES: Long = 12L * 1024L * 1024L
    const val INLINE_TRIM_STILLS_BYTES: Long = 6L * 1024L * 1024L
    const val INLINE_MEDIUM_MAX_STILLS: Int = 12

    fun <T> selectIndices(
        items: List<T>,
        phaseLabelOf: (T) -> String,
        videoByteLen: Long,
        usesFilesApi: Boolean,
        maxPhaseStills: Int = ThresholdConfig.DEFAULTS.maxPhaseStills
    ): List<Int> {
        if (items.isEmpty() || maxPhaseStills <= 0) return emptyList()
        val cap = if (usesFilesApi) {
            maxPhaseStills
        } else {
            when {
                videoByteLen > INLINE_DROP_STILLS_BYTES -> return emptyList()
                videoByteLen > INLINE_TRIM_STILLS_BYTES -> minOf(maxPhaseStills, INLINE_MEDIUM_MAX_STILLS)
                else -> maxPhaseStills
            }
        }
        if (items.size <= cap) return items.indices.toList()

        val selected = LinkedHashSet<Int>(cap)
        // Priority 1: keep every rep's bottom / mid-point still first (critical for squat depth, deadlift hinge, etc.)
        for (i in items.indices) {
            if (selected.size >= cap) break
            if (phaseLabelOf(items[i]) == RepKeyframe.MID_POINT_OR_BOTTOM) {
                selected += i
            }
        }
        // Priority 2: fill remaining budget evenly across the set from non-bottom stills
        if (selected.size < cap) {
            val remaining = items.indices.filter { it !in selected }
            val need = cap - selected.size
            if (remaining.size <= need) {
                selected.addAll(remaining)
            } else {
                for (slot in 0 until need) {
                    val idx = ((slot.toLong() * remaining.size) / need).toInt().coerceIn(0, remaining.lastIndex)
                    selected += remaining[idx]
                }
            }
        }
        return selected.sorted()
    }
}

object GeminiDynamicPromptBuilder {
    /** The band name (FollowBand.POOR) for which the AI is asked for camera feedback (FRG-4). */
    const val CAMERA_FOLLOW_POOR = "POOR"

    /** VAR-4 (M_VAR1): prompt wording when the lifter did not explicitly pick a squat variation. */
    const val UNSPECIFIED_VARIANT_PROMPT = "not specified — judge from video"

    /** GEM-2 / CUE-7 (M_HYBRID1, ADR 17): kinematic JSON header when calibrated hybrid prompt is enabled. */
    const val CALIBRATED_KINEMATICS_HEADER = "=== ON-DEVICE KINEMATICS & HIGH-CONFIDENCE CANDIDATE FLAGS (JSON) ==="

    /** GEM-2: clarifies the 10%–90% upward-travel window used by plate tracking and OPS-3 overhead press speed. */
    const val VELOCITY_WINDOW_NOTE =
        "Note: on plate-tracked sets (and pose-tracked overhead press), `mean_concentric_velocity_m_s` is averaged over the " +
            "middle 10%–90% of upward travel (excluding bottom dwell and lockout deceleration), so it reads higher than full 0%–100% rep velocity."

    /** Legacy kinematic JSON header used when `gemCalibratedHybridPromptEnabled` is switched off. */
    const val LEGACY_KINEMATICS_HEADER = "=== ON-DEVICE MEASURED KINEMATIC GROUND TRUTH (JSON) ==="

    /**
     * GEM-2 & GEM-3: Builds the dynamic per-set context prompt ordered AFTER the static coaching prefix (GEM-19).
     */
    fun buildUserContextText(params: GeminiDynamicPromptParams): String = buildString {
        appendLine("=== CURRENT SET CONTEXT ===")
        val headerVariant = if (params.variantDisplayName == KinematicJsonBuilder.UNSPECIFIED_VARIANT_JSON) {
            UNSPECIFIED_VARIANT_PROMPT
        } else {
            params.variantDisplayName
        }
        appendLine("Lift: ${params.liftDisplayName} ($headerVariant)")
        val loadStr = params.loadValue?.let { "$it ${params.loadUnitsSymbol}" } ?: "unloaded / unspecified"
        appendLine("Load: $loadStr | Target reps: ${params.targetReps ?: "unspecified"}")
        appendLine("Lifter profile: height=${params.lifterHeightCm} cm, experience=${params.experienceLevel}")
        if (params.coachNotes.isNotBlank()) {
            appendLine("Lifter injury/coach notes (respect strictly): ${params.coachNotes.trim()}")
        }
        com.example.formcoach.core.cues.FeedbackCuePolicy.promptDeprioritizationLine(params.deprioritizedFaultIds)
            ?.let { appendLine(it) }
        // FRG-4: measured shares instead of a framing colour; camera advice is asked for only on a poor score.
        val follow = params.cameraFollow
        if (follow != null) {
            val shares = follow.seenShare.entries.joinToString(", ") { "${it.key} ${(it.value * 100.0).roundToInt()}%" }
            appendLine(
                "Camera (measured on the phone; share of the set each body part was seen): $shares; " +
                    "lowest ${(follow.score * 100.0).roundToInt()}% (${follow.band.lowercase()})"
            )
        }
        if (follow?.band == CAMERA_FOLLOW_POOR) {
            appendLine(
                "The camera followed this set poorly. In `camera_feedback`, say in one sentence what in the video hides " +
                    "the lifter (for example plates, a rack post or another person). Do not recommend a camera angle or height."
            )
        } else {
            appendLine("Set `camera_feedback` to null and do not comment on camera placement or framing anywhere in the report.")
        }
        appendLine(
            "Uploaded video clip duration: ${params.sentClipDurationSec} s (sampled at ${params.sampledFps} fps)" +
                if (params.wasClipCappedTo90Sec) " [NOTE: clip capped to 90.0 s maximum per GEM-3]" else ""
        )
        appendLine()
        append(previousSetSection(params.previousSet))
        appendLine()
        if (params.calibratedHybridPrompt) {
            appendLine(CALIBRATED_KINEMATICS_HEADER)
            appendLine(
                "Timing, ROM, and bar velocity are measured on-device. Any `candidate_flags` are high-precision hints to verify " +
                    "against the video and stills — NOT mandatory faults. Report 0 issues (`issues: []`) if the set looks clean."
            )
            appendLine(VELOCITY_WINDOW_NOTE)
        } else {
            appendLine(LEGACY_KINEMATICS_HEADER)
        }
        appendLine(params.kinematicJson)
        if (params.squatDepth != null) {
            appendLine()
            append(squatDepthSection(params.squatDepth))
        }
        if (!params.customPromptAddendum.isNullOrBlank()) {
            appendLine()
            appendLine("=== DEVELOPER INSPECTOR OVERRIDE / ADDENDUM (DEV-5) ===")
            appendLine(params.customPromptAddendum.trim())
        }
        appendLine()
        appendLine("Return ONLY valid JSON conforming to the CoachReport schema with `summary` first.")
    }

    const val SQUAT_DEPTH_HEADER = "=== SQUAT DEPTH ==="

    /** DPT-3: the line that tells the review the phone has no depth reading for the set. */
    const val SQUAT_DEPTH_NOT_MEASURED_LINE =
        "The phone did NOT measure squat depth on this set. `SQ-1` is listed under `not_evaluated` on every rep and " +
            "`squat_depth_relative_to_knee_cm` is null. Do not work depth out from the joint angles in the JSON; " +
            "they are not a depth measurement. Judge depth yourself from the video and the bottom keyframes, one rep at a time."

    /** DPT-3 (owner decision 2026-12-16): depth is not praised; it is mentioned only when a rep is reported as high. */
    const val SQUAT_DEPTH_NO_PRAISE_LINE =
        "Do not praise squat depth, and do not say that depth was reached, anywhere in the report (`summary`, `positives`, " +
            "`next_set_focus`, `progress_vs_previous`). Mention depth only when you report `SQ-1`."

    /** GEM-2: the lifter's depth standard in words, as the review is given it. */
    fun squatDepthStandardSentence(standard: SquatDepthMode): String = when (standard) {
        SquatDepthMode.PARALLEL ->
            "The lifter's depth standard is PARALLEL: a rep is deep enough when, at its lowest point, the hip crease is " +
                "level with the top of the knee or lower."
        SquatDepthMode.COMPETITION ->
            "The lifter's depth standard is COMPETITION: a rep is deep enough when, at its lowest point, the hip crease is " +
                "clearly below the top of the knee."
    }

    /** SQ-4 / CUE-7 (M_CUE2): tells the review the phone did not measure heel lift on this set. */
    const val SQUAT_HEELS_NOT_MEASURED_LINE =
        "The phone did NOT measure heel lift (`SQ-4`) on this set (`SQ-4` is under `not_evaluated`). Judge heel lift " +
            "from the video only and report `SQ-4` (`source` = `visual`) only when a heel clearly rises off the floor."

    /** SQ-11 / CUE-7 (M_CUE3, ADR 19): tells the review the phone did not measure squat lateral hip shift. */
    const val SQUAT_HIP_SHIFT_NOT_MEASURED_LINE =
        "The phone did NOT measure lateral hip shift (`SQ-11`) on this set (`SQ-11` is under `not_evaluated` when filmed " +
            "from the front or back). Judge hip shift from the video only and report `SQ-11` (`source` = `visual`) only " +
            "when the pelvis clearly shifts to one side — always naming the lifter's LEFT or RIGHT side."

    /** SQ-6 / CUE-7 (M_CUE2): tells the review the phone did not measure squat top lockout on this set. */
    const val SQUAT_LOCKOUT_NOT_MEASURED_LINE =
        "The phone did NOT measure squat top lockout (`SQ-6`) on this set (`SQ-6` is under `not_evaluated`). Do not infer " +
            "`SQ-6` from the JSON hip/knee angles; report `SQ-6` (`source` = `visual`) only when the lifter clearly starts " +
            "the next rep short of standing tall."

    /**
     * DPT-3 / GEM-2 / M_CUE2: the squat checks section of a squat set's request. Always states the lifter's depth
     * standard, and notes any squat check the phone did not measure (depth, heels, top lockout) so the review judges
     * them visually from the video rather than inventing flags from pose angles.
     */
    fun squatDepthSection(depth: SquatDepthContext): String = buildString {
        appendLine(SQUAT_DEPTH_HEADER)
        if (depth.measuredOnPhone) {
            appendLine(squatDepthStandardSentence(depth.standard) + " On a box squat the box sets the depth instead.")
        } else {
            appendLine(SQUAT_DEPTH_NOT_MEASURED_LINE)
            val reportOnlyFor = when (depth.standard) {
                SquatDepthMode.PARALLEL -> "the hip crease clearly stays above the top of the knee"
                SquatDepthMode.COMPETITION -> "the hip crease clearly does not get below the top of the knee"
            }
            appendLine(
                squatDepthStandardSentence(depth.standard) +
                    " Report `SQ-1` (with `source` = `visual`) only for reps where $reportOnlyFor, and list exactly those " +
                    "rep numbers in `reps`. If every rep is deep enough, do not report `SQ-1`."
            )
            appendLine(
                "On a box squat the box sets the depth instead: report `SQ-1` only for reps where the lifter clearly does not touch the box."
            )
            appendLine(
                "If the hips or knees are hidden at the bottom of a rep so that its depth cannot be judged, do not report `SQ-1` " +
                    "for that rep; name those reps in `disagreement_with_measurements` and say that depth could not be judged " +
                    "from this camera position."
            )
            appendLine(SQUAT_DEPTH_NO_PRAISE_LINE)
        }
        if (!depth.heelsMeasuredOnPhone) {
            appendLine(SQUAT_HEELS_NOT_MEASURED_LINE)
        }
        if (!depth.lockoutMeasuredOnPhone) {
            appendLine(SQUAT_LOCKOUT_NOT_MEASURED_LINE)
        }
        if (!depth.hipShiftMeasuredOnPhone) {
            appendLine(SQUAT_HIP_SHIFT_NOT_MEASURED_LINE)
        }
    }

    const val PREVIOUS_SET_HEADER = "=== PREVIOUS SET (same lift, variation and load, earlier in this workout) ==="

    /** S2S-2: the line that tells the model there is nothing to compare this set with. */
    const val NO_PREVIOUS_SET_LINE =
        "None. There is no earlier set to compare this one with; set `progress_vs_previous` to null."

    /**
     * S2S-2: what the model is told about the previous set: how long ago it was, its load and rep count, and what
     * its own AI review reported (issues with their rep numbers, summary, focus). Always present, so the model is
     * told explicitly when there is nothing to compare with.
     */
    fun previousSetSection(previous: PreviousSetContext?): String = buildString {
        appendLine(PREVIOUS_SET_HEADER)
        if (previous == null) {
            appendLine(NO_PREVIOUS_SET_LINE)
            return@buildString
        }
        val minutes = previous.minutesBefore.roundToInt().coerceAtLeast(1)
        val load = previous.load?.let { "$it ${previous.loadUnitsSymbol}" } ?: "not entered (taken to be the same as this set)"
        val reps = previous.repCount?.toString() ?: "not counted"
        appendLine("Recorded $minutes min before this set | Load: $load | Reps: $reps")
        val issues = if (previous.issues.isEmpty()) {
            "none"
        } else {
            previous.issues.joinToString("; ") { issue ->
                val onReps = if (issue.reps.isEmpty()) "" else " on rep${if (issue.reps.size == 1) "" else "s"} ${issue.reps.joinToString(", ")}"
                "${issue.id} \"${issue.title}\"$onReps"
            }
        }
        appendLine("Issues its review reported: $issues")
        appendLine("Its summary: \"${previous.summary}\"")
        if (!previous.nextSetFocus.isNullOrBlank()) {
            appendLine("Focus it gave for the next set: \"${previous.nextSetFocus}\"")
        }
    }
}

@Serializable
data class SseParsedChunk(
    val textDelta: String,
    val usageMetadata: UsageMetadata? = null
)

/**
 * GEM-17: Parses Server-Sent Events (`data: {...}`) lines emitted by `:streamGenerateContent?alt=sse`.
 * Filters out thinking parts (`"thought": true`) so only output JSON tokens enter [StreamingSummaryExtractor]
 * and the final JSON buffer.
 */
object SseStreamChunkParser {
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseSseLine(rawLine: String): SseParsedChunk? {
        val trimmed = rawLine.trim()
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        return parseJsonChunk(payload)
    }

    fun parseJsonChunk(jsonPayload: String): SseParsedChunk? {
        val root = try {
            lenientJson.parseToJsonElement(jsonPayload) as? JsonObject ?: return null
        } catch (_: Exception) {
            return null
        }

        val textOut = StringBuilder()
        val candidates = root["candidates"] as? kotlinx.serialization.json.JsonArray
        val firstCandidate = candidates?.firstOrNull() as? JsonObject
        val content = firstCandidate?.get("content") as? JsonObject
        val parts = content?.get("parts") as? kotlinx.serialization.json.JsonArray
        if (parts != null) {
            for (el in parts) {
                val partObj = el as? JsonObject ?: continue
                val isThought = (partObj["thought"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.equals("true", ignoreCase = true) == true
                if (!isThought) {
                    val t = (partObj["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (t != null) textOut.append(t)
                }
            }
        }

        val usageObj = root["usageMetadata"] as? JsonObject
        val usage = if (usageObj != null) {
            val prompt = intField(usageObj, "promptTokenCount")
            val cand = intField(usageObj, "candidatesTokenCount")
            val thoughts = intField(usageObj, "thoughtsTokenCount")
            val cached = intField(usageObj, "cachedContentTokenCount")
            if (prompt > 0 || cand > 0 || thoughts > 0) {
                UsageMetadata(
                    promptTokenCount = prompt,
                    candidatesTokenCount = cand,
                    thoughtsTokenCount = thoughts,
                    cachedContentTokenCount = cached
                )
            } else null
        } else null

        if (textOut.isEmpty() && usage == null) return null
        return SseParsedChunk(textDelta = textOut.toString(), usageMetadata = usage)
    }

    private fun intField(obj: JsonObject, key: String): Int =
        (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0
}

/**
 * PRD Section 9.2 (GEM-12) & Appendix C (line 621):
 * Post-rep enrichment output schema subset: `id`, `confidence`, `correction_cue` (<= 12 words), `tip` (<= 25 words).
 */
@Serializable
data class PostRepEnrichmentDto(
    val id: String,
    val confidence: Double,
    @SerialName("correction_cue") val correctionCue: String,
    val tip: String
)

@Serializable
data class PostRepEnrichmentValidationResult(
    val isValid: Boolean,
    val enrichment: PostRepEnrichmentDto? = null,
    val errors: List<String> = emptyList()
)

object PostRepEnrichmentContract {

    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    private val bannedMotivationalOrStopPatterns = listOf(
        Regex("""\bpush\s+through\b""", RegexOption.IGNORE_CASE),
        Regex("""\bkeep\s+going\b""", RegexOption.IGNORE_CASE),
        Regex("""\bstop\s+now\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdrop\s+the\s+bar\b""", RegexOption.IGNORE_CASE),
        Regex("""^stop[.!]?$""", RegexOption.IGNORE_CASE)
    )

    fun countWords(text: String): Int =
        text.trim().split(Regex("""\s+""")).count { it.isNotEmpty() }

    fun validateAndParse(rawJsonText: String): PostRepEnrichmentValidationResult {
        val dto = try {
            strictJson.decodeFromString(PostRepEnrichmentDto.serializer(), rawJsonText)
        } catch (e: Exception) {
            return PostRepEnrichmentValidationResult(
                isValid = false,
                errors = listOf("PostRepEnrichment JSON parse failure: ${e.message}")
            )
        }

        val errors = mutableListOf<String>()
        if (dto.id.isBlank()) {
            errors += "id must be non-blank"
        }
        if (dto.confidence.isNaN() || dto.confidence < 0.0 || dto.confidence > 1.0) {
            errors += "confidence must be in [0.0, 1.0] (got ${dto.confidence})"
        }
        val cueWords = countWords(dto.correctionCue)
        if (dto.correctionCue.isBlank() || cueWords > 12) {
            errors += "correction_cue must be non-blank and <= 12 words (got $cueWords)"
        }
        val tipWords = countWords(dto.tip)
        if (dto.tip.isBlank() || tipWords > 25) {
            errors += "tip must be non-blank and <= 25 words (got $tipWords)"
        }
        val combined = "${dto.correctionCue} ${dto.tip}"
        if (bannedMotivationalOrStopPatterns.any { it.containsMatchIn(combined) }) {
            errors += "CUE-11 violation: post-rep enrichment must never issue motivational or spotter/stop commands"
        }

        return if (errors.isEmpty()) {
            PostRepEnrichmentValidationResult(isValid = true, enrichment = dto)
        } else {
            PostRepEnrichmentValidationResult(isValid = false, errors = errors)
        }
    }

    fun buildResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put(
            "properties",
            buildJsonObject {
                put("id", buildJsonObject { put("type", "STRING") })
                put("confidence", buildJsonObject { put("type", "NUMBER") })
                put("correction_cue", buildJsonObject { put("type", "STRING") })
                put("tip", buildJsonObject { put("type", "STRING") })
            }
        )
        put(
            "required",
            buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("id"))
                add(kotlinx.serialization.json.JsonPrimitive("confidence"))
                add(kotlinx.serialization.json.JsonPrimitive("correction_cue"))
                add(kotlinx.serialization.json.JsonPrimitive("tip"))
            }
        )
        put(
            "propertyOrdering",
            buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("id"))
                add(kotlinx.serialization.json.JsonPrimitive("confidence"))
                add(kotlinx.serialization.json.JsonPrimitive("correction_cue"))
                add(kotlinx.serialization.json.JsonPrimitive("tip"))
            }
        )
    }

    fun buildPrompt(
        liftDisplayName: String,
        variantDisplayName: String,
        repNumber: Int,
        repMetricsJson: String,
        faultFlagsSummary: String
    ): String = buildString {
        appendLine("You are an experienced barbell strength coach giving fast between-rep feedback (GEM-12).")
        appendLine("Lift: $liftDisplayName ($variantDisplayName) — Rep #$repNumber.")
        appendLine("Measured rep metrics JSON (authoritative ground truth): $repMetricsJson")
        appendLine("Deterministic rule flags on this rep: ${faultFlagsSummary.ifBlank { "none" }}")
        appendLine("Inspect the 3–5 exact-frame keyframes for this rep alongside the metrics.")
        appendLine("Return ONLY valid JSON with: `id` (catalog fault id such as DL-7, SQ-1, BP-1, OP-1, or \"other\" / \"clean\"), `confidence` (0..1), `correction_cue` (<= 12 words, concrete external cue, no motivational/stop words), and `tip` (<= 25 words).")
    }
}


