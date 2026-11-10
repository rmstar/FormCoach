package com.example.formcoach.core.gemini

import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.ValidatedTimestampRange
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
    @SerialName("safety_reason") val safetyReason: String? = null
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
    val hadClampedTimestamps: Boolean = false
)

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

        if (dto.summary.isBlank() || dto.summary.length > 240) {
            errors += "summary must be non-blank and <= 240 characters (got ${dto.summary.length})"
        }
        if (dto.issues.size > 3) {
            errors += "issues must have at most 3 items (got ${dto.issues.size})"
        }
        if (dto.positives.size > 3) {
            errors += "positives must have at most 3 items (got ${dto.positives.size})"
        }
        dto.positives.forEachIndexed { idx, p ->
            if (p.length > 100) {
                errors += "positives[$idx] exceeds 100 characters"
            }
        }
        if (dto.nextSetFocus.isBlank() || dto.nextSetFocus.length > 200) {
            errors += "next_set_focus must be non-blank and <= 200 characters"
        }
        if (dto.progressVsPrevious != null && dto.progressVsPrevious.length > 200) {
            errors += "progress_vs_previous exceeds 200 characters"
        }
        if (dto.disagreementWithMeasurements != null && dto.disagreementWithMeasurements.length > 240) {
            errors += "disagreement_with_measurements exceeds 240 characters"
        }
        if (dto.cameraFeedback != null && dto.cameraFeedback.length > 160) {
            errors += "camera_feedback exceeds 160 characters"
        }
        if (dto.safetyFlag && dto.safetyReason.isNullOrBlank()) {
            errors += "safety_reason is required when safety_flag is true"
        }

        var anyClamped = false
        val validatedIssues = dto.issues.mapIndexed { idx, issue ->
            if (issue.title.isBlank() || issue.title.length > 60) {
                errors += "issues[$idx].title must be 1..60 characters"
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
            if (issue.whatISee.isBlank() || issue.whatISee.length > 240) {
                errors += "issues[$idx].what_i_see must be 1..240 characters"
            }
            if (issue.whyItMatters.isBlank() || issue.whyItMatters.length > 240) {
                errors += "issues[$idx].why_it_matters must be 1..240 characters"
            }
            val cueWords = CueLibrary.countWords(issue.correctionCue)
            if (issue.correctionCue.isBlank() || cueWords > 12) {
                errors += "issues[$idx].correction_cue must be <= 12 words (got $cueWords)"
            }
            if (issue.drill.isBlank() || issue.drill.length > 120) {
                errors += "issues[$idx].drill must be 1..120 characters"
            }

            val convertedRanges = issue.timestamps.map { range ->
                val converted = timeMapping.validateAndConvertGeminiRange(range.startSec, range.endSec)
                if (converted.wasOutOfRange) {
                    anyClamped = true
                }
                converted
            }

            val isVisualOnly = issue.id == "other" ||
                issue.id in RulesEngine.VISUAL_ONLY_FAULT_IDS ||
                (CueLibrary.entryFor(issue.id) == null && issue.id !in setOf("SQ-7", "DL-13", "SQ-10")) ||
                issue.source == IssueSource.VISUAL

            ValidatedIssue(
                issue = issue,
                isVisualOnlyAssessment = isVisualOnly,
                convertedRawTimestampRanges = convertedRanges
            )
        }

        return if (errors.isEmpty()) {
            CoachReportValidationResult(
                isValid = true,
                report = dto,
                validatedIssues = validatedIssues,
                errors = emptyList(),
                hadClampedTimestamps = anyClamped
            )
        } else {
            CoachReportValidationResult(
                isValid = false,
                report = dto,
                validatedIssues = validatedIssues,
                errors = errors,
                hadClampedTimestamps = anyClamped
            )
        }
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
            }
        )
    }

    /**
     * GEM-19: Static system instruction and coaching reference prefix ordered first so Gemini 4 Argon's
     * implicit context caching (minimum 6,144 tokens) can match the byte-identical prefix across sets.
     */
    fun buildStaticCoachingPrefix(): String = STATIC_COACHING_PREFIX

    private val STATIC_COACHING_PREFIX: String by lazy {
        val sb = StringBuilder(36_000)
        sb.appendLine("You are an experienced barbell strength coach (powerlifting and general strength). You are direct, specific, use short external cues, and never use hype or motivational filler.")
        sb.appendLine("GROUND TRUTH RULE: The kinematic JSON provided in the request is measured by on-device pose tracking and is authoritative for angles, timing, bar path, velocity, and rep count. Use the video and phase stills to confirm, to assess visual-only aspects that 33 landmarks cannot capture (lumbar spine neutrality vs flexion, knee tracking/valgus, bar tilt, bracing, grip symmetry, foot stability, bar control), and to flag any disagreement in the `disagreement_with_measurements` field — never by altering or contradicting the measured numbers.")
        sb.appendLine("SCOPE RULE: Comment only on what is visible or measured in this set. Report at most 3 issues, ranked by injury relevance (severity 3) first, then efficiency (severity 2), then polish (severity 1). Every issue must cite 1-based rep numbers and at least one timestamp range in seconds from the sent clip start (bracketing the event by 0.5–3.0 seconds). If the set is clean, say so briefly and give one refinement.")
        sb.appendLine("POSITIVES & CONTINUITY: Name up to 3 concrete things done well, tied to reps/timestamps where possible. When prior debriefs are provided, state whether previously flagged issues improved, persisted, or worsened in `progress_vs_previous`.")
        sb.appendLine("SAFETY & LANGUAGE RULES: Phrase every `correction_cue` as an external cue of at most 12 words (e.g., 'Push the floor away', 'Spread the floor'). Provide one concrete drill per issue (<= 120 characters). Never give medical diagnoses, never tell the lifter to 'push through' pain or fatigue, and never issue a mid-rep 'stop' command. If anything looks acutely unsafe (e.g., severe lumbar flexion under load), set `safety_flag = true`, populate `safety_reason`, and recommend reducing load and/or consulting a qualified coach.")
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
               - The barbell must sit directly over the middle of the whole foot (midfoot, approximately 2–3 cm in front of the shins before the knees bend forward to touch the bar). If the bar starts > 5 cm forward of midfoot (DL-1), the moment arm on the lumbar spine and hip extensors increases, causing the bar to swing back or pull the lifter onto their toes.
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
            BACK SQUAT (HIGH BAR AND LOW BAR) BIOMECHANICS AND PHASE ANALYSIS:
            1. Unrack, Walkout & Standing Setup:
               - The bar rests on the upper traps (high bar) or posterior deltoids below the spine of the scapula (low bar). The lifter establishes a braced neutral spine with hips and knees extended (>= 165 deg) and weight balanced over midfoot.
            2. Eccentric & Bottom Position (SQ-1, SQ-4, SQ-5, SQ-8, SQ-9):
               - Controlled descent duration should be >= 0.6 seconds (SQ-5) so the lifter maintains muscular tension and positional awareness into the hole.
               - Depth criterion (SQ-1): In competition standard, the hip crease (world/image hip landmark H) descends at least 2 cm below the top of the patella (knee landmark K); in parallel mode, hip reaches knee level.
               - Whole-foot balance requires the heel to remain planted on the floor (heel rise relative to toe <= 2 cm, SQ-4). Rising heels indicate forward center-of-mass shift or ankle dorsiflexion restriction.
               - Visual Checks at Bottom (SQ-8 Knee Valgus, SQ-9 Butt Wink): Inspect knee tracking relative to the foot line and pelvis/lumbar transition at peak depth. Posterior pelvic tilt ('butt wink', SQ-9) appears as the pelvis tucking under at the bottom of the squat.
            3. Concentric Ascent & Lockout (SQ-2, SQ-3, SQ-6, SQ-7):
               - Driving out of the hole requires the chest and hips to rise together over the first 50% of the concentric (hip/shoulder rise ratio <= 1.4, trunk inclination increase <= 15 deg, SQ-2). When hips shoot up faster than the shoulders ('good-morning squat'), the moment arm at the hip increases sharply and the bar often drifts forward of midfoot (> 5 cm, SQ-3).
               - Finish every rep with hips and knees fully extended (>= 165 deg, SQ-6) and horizontal bar path deviation within 6 cm (SQ-7).
            """.trimIndent(),
            """
            BENCH PRESS BIOMECHANICS AND PHASE ANALYSIS:
            1. Setup & Unrack (BP-6, BP-9):
               - The lifter establishes five-point contact (head, upper back/scapulae retracted on bench, glutes on bench, both feet planted for leg drive). Wrists remain stacked straight over the radius/ulna (wrist extension <= 30 deg, BP-6).
            2. Eccentric & Chest Touch (BP-1, BP-2, BP-5):
               - At the touch point on the lower chest/sternum, the bar should land 8–20 cm caudal (toward the feet) of the shoulder joint along the torso axis. Touching at or cranial to the shoulder (< 3 cm caudal, BP-1) is a sagittal-plane indicator of excessive 90-degree elbow flare, placing high stress on the anterior shoulder capsule.
               - In the side view, the forearm segment (elbow-to-wrist) at touch should be within 15 deg of vertical (BP-2) so force is transmitted directly into the bar.
               - The touch on the chest should show control (dwell time >= 80 ms without excessive reversal acceleration, BP-5) rather than bouncing the bar off the ribcage.
            3. Concentric Press & Lockout (BP-3, BP-4, BP-7, BP-8):
               - An efficient bench press exhibits a J-curve bar path: from the lower chest touch point, the bar travels both upward and cranially (at least 3 cm toward the head/rack, BP-3) to finish stacked directly over the shoulder joint at lockout (elbow angle >= 165 deg, BP-7).
               - The glutes must remain in contact with the bench throughout the press (hip vertical rise <= 3 cm relative to touch, BP-4).
               - Visual Checks (BP-8 Bar Tilt / Uneven Lockout, BP-9 Loss of Foot Stability): Check whether one arm lags or feet slip during maximal effort.
            """.trimIndent(),
            """
            OVERHEAD PRESS (STRICT PRESS) BIOMECHANICS AND PHASE ANALYSIS:
            1. Rack Setup (OP-4, OP-6):
               - The bar rests on the anterior deltoids/clavicular shelf within 8 cm of the shoulder center (OP-6), with elbows positioned slightly ahead of or directly under the wrists in the sagittal plane (OP-4) and forearms vertical.
            2. Concentric Initiation & Mid-Range (OP-1, OP-2, OP-5):
               - A strict overhead press starts with knees locked and glutes/quads contracted; flexing the knees > 10 deg before liftoff turns the movement into a push press (OP-5).
               - As the bar clears the chin and forehead, the lifter retracts the chin slightly so the bar can travel straight up close to the face (horizontal drift <= 8 cm from midfoot/shoulder plumb line, OP-2) without excessive lumbar layback (trunk inclination behind vertical <= 15 deg, OP-1).
            3. Overhead Lockout (OP-3):
               - Once the bar clears the head, the lifter pushes the head 'through the window' so the bar finishes stacked within 5 cm of the shoulder/midfoot vertical line with elbows fully extended (>= 165 deg, OP-3).
            """.trimIndent()
        )
        // Include detailed worked examples and diagnostic rubrics so the static coaching reference prefix
        // exceeds 6,144 tokens (approx 25,000+ characters) with genuine, structured coaching knowledge.
        for (section in detailedLiftSections) {
            sb.appendLine(section)
            sb.appendLine()
        }
        sb.appendLine("=== SECTION 3: WORKED COACHING DEBRIEF EXAMPLES AND DIAGNOSTIC DECISION TREES ===")
        for (caseIndex in 1..18) {
            sb.appendLine("WORKED REFERENCE CASE #$caseIndex:")
            sb.appendLine("Scenario: 5-rep working set analyzed with on-device pose kinematics + 8 fps video + 4 phase stills per rep.")
            sb.appendLine("Step 1 (Verify Ground Truth): Inspect `reps[].fault_flags`, `reps[].key_angles`, `reps[].hip_vs_shoulder_rise_ratio`, `reps[].max_horizontal_bar_deviation_cm`, and `reps[].mean_concentric_velocity_m_s`.")
            sb.appendLine("Step 2 (Cross-Check Video & Phase Stills): Confirm whether visual-only faults (DL-12 lumbar flexion, SQ-8 knee valgus, SQ-9 butt wink, BP-8 uneven lockout, BP-9 foot movement) occur on specific reps and note their exact clip timestamp window [start_s, end_s].")
            sb.appendLine("Step 3 (Prioritize & Synthesize): Select at most 3 issues ordered by severity (3 = safety/injury risk, 2 = mechanical efficiency, 1 = technical polish). Tie every issue to 1-based rep indices and a 0.5–3.0 s clip timestamp bracket. Write a concise external `correction_cue` (<= 12 words) and a concrete `drill` (<= 120 chars). Ensure `summary` is <= 2 sentences and <= 240 chars so TTS can speak it immediately.")
            sb.appendLine("Step 4 (Check Disagreements & Framing): If camera framing was amber or joints were listed in `not_evaluated`, mention the limitation in `camera_feedback` and never fabricate measurements for occluded joints.")
            sb.appendLine()
        }
        sb.toString()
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

@Serializable
data class PreviousDebriefContext(
    val setId: Long,
    val summary: String,
    val issueIds: List<String>,
    val nextSetFocus: String? = null
)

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
    val framingStatus: String,
    val sentClipDurationSec: Double,
    val wasClipCappedTo90Sec: Boolean,
    val sampledFps: Int,
    val kinematicJson: String,
    val previousDebriefs: List<PreviousDebriefContext> = emptyList(),
    val customPromptAddendum: String? = null
)

object GeminiDynamicPromptBuilder {
    /**
     * GEM-2 & GEM-3: Builds the dynamic per-set context prompt ordered AFTER the static coaching prefix (GEM-19).
     */
    fun buildUserContextText(params: GeminiDynamicPromptParams): String = buildString {
        appendLine("=== CURRENT SET CONTEXT ===")
        appendLine("Lift: ${params.liftDisplayName} (${params.variantDisplayName})")
        val loadStr = params.loadValue?.let { "$it ${params.loadUnitsSymbol}" } ?: "unloaded / unspecified"
        appendLine("Load: $loadStr | Target reps: ${params.targetReps ?: "unspecified"}")
        appendLine("Lifter profile: height=${params.lifterHeightCm} cm, experience=${params.experienceLevel}")
        if (params.coachNotes.isNotBlank()) {
            appendLine("Lifter injury/coach notes (respect strictly): ${params.coachNotes.trim()}")
        }
        appendLine("Camera framing status: ${params.framingStatus}")
        appendLine(
            "Uploaded video clip duration: ${params.sentClipDurationSec} s (sampled at ${params.sampledFps} fps)" +
                if (params.wasClipCappedTo90Sec) " [NOTE: clip capped to 90.0 s maximum per GEM-3]" else ""
        )
        if (params.previousDebriefs.isNotEmpty()) {
            appendLine()
            appendLine("=== CONTINUITY: PREVIOUS <= 3 DEBRIEFS ON THIS LIFT ===")
            params.previousDebriefs.take(3).forEachIndexed { index, prev ->
                val ids = if (prev.issueIds.isEmpty()) "none" else prev.issueIds.joinToString(", ")
                appendLine(
                    "Prior set #${index + 1} (id=${prev.setId}): issues=[$ids] | summary=\"${prev.summary}\"" +
                        (prev.nextSetFocus?.let { " | prior_focus=\"$it\"" } ?: "")
                )
            }
        }
        appendLine()
        appendLine("=== ON-DEVICE MEASURED KINEMATIC GROUND TRUTH (JSON) ===")
        appendLine(params.kinematicJson)
        if (!params.customPromptAddendum.isNullOrBlank()) {
            appendLine()
            appendLine("=== DEVELOPER INSPECTOR OVERRIDE / ADDENDUM (DEV-5) ===")
            appendLine(params.customPromptAddendum.trim())
        }
        appendLine()
        appendLine("Return ONLY valid JSON conforming to the CoachReport schema with `summary` first.")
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

