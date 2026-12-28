package com.example.formcoach.core.rules

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.cues.CueLibrary

/**
 * Structured plain-English copy for the annotated telestrator visual card inside each Coaching Card.
 */
data class VisualCoachingGuide(
    val phaseTitle: String,
    val isTwoStepSequence: Boolean,
    val redWhatHappened: String,
    val greenHowToFix: String
)

/**
 * Maps internal biomechanical rule & event IDs (DL-*, SQ-*, BP-*, OP-*) to clear,
 * plain-English gym-lifter titles, directional cues, observations, and positive highlights
 * so internal catalog codes and developer threshold jargon never leak into user-facing screens.
 */
object FaultDisplayNames {

    private val TITLES: Map<String, String> = mapOf(
        // Deadlift
        "DL-1" to "Bar wasn't centered over your mid-foot",
        "DL-2" to "Shoulders started ahead of the bar",
        "DL-3" to "Shoulders started behind the bar",
        "DL-4" to "Hips started high at setup",
        "DL-5" to "Hips started too low (squatting the pull)",
        "DL-6" to "Elbows bent as the bar left the floor",
        "DL-7" to "Hips shot up early",
        "DL-8" to "Bar drifted away from your legs",
        "DL-9" to "Stopped slightly short of full lockout",
        "DL-10" to "Leaned back past vertical at lockout",
        "DL-11" to "Knees bent forward early on descent",
        "DL-12" to "Lower back rounded under load",
        "DL-13" to "Bar speed slowed on later reps",

        // Back Squat
        "SQ-1" to "Squat stopped above target depth",
        "SQ-2" to "Hips rose faster than your chest",
        "SQ-3" to "Bar drifted forward toward your toes",
        "SQ-4" to "Heels lifted off the floor",
        "SQ-5" to "Lowered too quickly into the bottom",
        "SQ-6" to "Stopped short of standing tall",
        "SQ-7" to "Forward-and-back bar path swing",
        "SQ-8" to "Knees caved inward on ascent",
        "SQ-9" to "Hips tucked under at the bottom",
        "SQ-10" to "Squat speed slowed across the set",
        "SQ-11" to "Hips shifted to one side",
        "SQ-12" to "Upper back folded forward under the bar",

        // Bench Press
        "BP-1" to "Bar touched too high toward neck",
        "BP-2" to "Forearms angled instead of stacked",
        "BP-3" to "Pressed straight up instead of back toward rack",
        "BP-4" to "Hips lifted off the bench",
        "BP-5" to "Bounced the bar off your chest",
        "BP-6" to "Wrists bent back under the bar",
        "BP-7" to "Elbows stopped short of full lockout",
        "BP-8" to "Uneven press or tilted lockout",
        "BP-9" to "Feet shifted during the press",
        "BP-10" to "Bench speed slowed across the set",
        "BP-ECC" to "Lowered too quickly to your chest",

        // Overhead Press
        "OP-1" to "Leaned back excessively during press",
        "OP-2" to "Bar looped out around your face",
        "OP-3" to "Overhead lockout was incomplete or forward",
        "OP-4" to "Elbows dropped behind the bar at setup",
        "OP-5" to "Used leg drive instead of strict press",
        "OP-6" to "Bar started too far in front of shoulders",
        "OP-7" to "Pressing speed slowed across the set",
        "OP-8" to "Uneven press or tilted lockout",
        "OP-ECC" to "Lowered too quickly to your shoulders",

        // Live coaching events
        "FRAMING_READY" to "Camera framed",
        "SET_READY" to "Setup ready",
        "POSITIVE_BETTER" to "Improved rep",
        "POSITIVE_GOOD" to "Clean rep",
        "SET_END_AUTO" to "Auto-stopped set",
        "SET_END_VOICE" to "Voice command: end set",
        "SET_END_MANUAL" to "Ended set manually"
    )

    fun toSentenceCase(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val prefixMatch = Regex("""^(#\d+\s+)""").find(trimmed)
        val prefix = prefixMatch?.value.orEmpty()
        val body = trimmed.removePrefix(prefix)
        if (body.isEmpty()) return trimmed
        val lowered = body.lowercase()
        val firstAlphaIdx = lowered.indexOfFirst { it.isLetter() }
        if (firstAlphaIdx < 0) return prefix + lowered
        return prefix +
            lowered.substring(0, firstAlphaIdx) +
            lowered[firstAlphaIdx].uppercaseChar() +
            lowered.substring(firstAlphaIdx + 1)
    }

    private val CODE_TOKEN_REGEX = Regex("""\b(?:DL|SQ|BP|OP)-\d+\b""", RegexOption.IGNORE_CASE)
    private val PAREN_CODE_REGEX = Regex(
        """\s*\((?:DL|SQ|BP|OP|DEV|OVL|GEM|SEG|CUE|CAM|FRM|POSE|PRIV|SAFE)-\d+[A-Za-z0-9_.\-]*\)""",
        RegexOption.IGNORE_CASE
    )
    private val TECHNIQUE_FAULT_PREFIX_REGEX = Regex(
        """^technique\s+fault\s*(?:(?:DL|SQ|BP|OP)-\d+)?\s*[:\-–—]?\s*""",
        RegexOption.IGNORE_CASE
    )
    private val MEASURED_JARGON_REGEX = Regex(
        """Measured\s+((?:DL|SQ|BP|OP)-\d+)\s*\([^)]*vs\s+threshold[^)]*\)\s*(?:on\s+rep\(s\)\s*([0-9,\s]+))?\.?""",
        RegexOption.IGNORE_CASE
    )

    private val DIRECTION_WORD_REGEX = Regex("""\b(left|right)\b""", RegexOption.IGNORE_CASE)
    private val TRIGGER_MEASURED_REGEX = Regex("""measured\s*=\s*([-+]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    /** True when [text] explicitly names "left" or "right" (M_CUE3: preserves directional AI titles/cues). */
    fun hasExplicitSide(text: String?): Boolean = text != null && DIRECTION_WORD_REGEX.containsMatchIn(text)

    /**
     * Returns the largest-magnitude non-zero finite value when every non-zero finite value shares the same sign
     * (all left or all right), or null when empty or mixed across sides so a grouped label never picks one side.
     */
    fun consensusSignedValue(values: Iterable<Double?>): Double? {
        var best: Double? = null
        var sign = 0
        for (v in values) {
            if (v == null || !v.isFinite() || v == 0.0) continue
            val s = if (v > 0.0) 1 else -1
            if (sign == 0) {
                sign = s
            } else if (sign != s) {
                return null
            }
            if (best == null || kotlin.math.abs(v) > kotlin.math.abs(best)) best = v
        }
        return best
    }

    /**
     * Like [consensusSignedValue], and for dual-unit `OP-3` (horizontal offset in cm `< 60` vs elbow angle
     * in degrees `>= 60`) returns `null` when both failure modes occur in the same set so a grouped label
     * stays neutral instead of picking one mode over the other.
     */
    fun consensusMeasuredValueForFault(faultId: String, values: Iterable<Double?>): Double? {
        if (faultId.trim().uppercase() == "OP-3") {
            var hasOffset = false
            var hasElbow = false
            for (v in values) {
                if (v == null || !v.isFinite() || v == 0.0) continue
                if (v >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD) hasElbow = true else hasOffset = true
                if (hasOffset && hasElbow) return null
            }
        }
        return consensusSignedValue(values)
    }

    /** Extracts a signed `measured=...` number recorded in [com.example.formcoach.core.cues.CueLogEntry.triggerValues]. */
    fun parseMeasuredValueFromTriggerValues(triggerValues: String?): Double? {
        if (triggerValues.isNullOrBlank()) return null
        return TRIGGER_MEASURED_REGEX.find(triggerValues)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    }

    fun directionalTitleFor(
        faultIdOrTitle: String,
        measuredValue: Double? = null,
        fallbackTitle: String? = null
    ): String {
        val normId = faultIdOrTitle.trim().uppercase()
        if (normId == "DL-1" && measuredValue != null && measuredValue.isFinite() && measuredValue != 0.0) {
            return if (measuredValue < 0.0) {
                "Bar started too far back (behind mid-foot)"
            } else {
                "Bar started too far forward (over your toes)"
            }
        }
        if (normId == "SQ-11" && measuredValue != null && measuredValue != 0.0) {
            return if (measuredValue > 0.0) {
                "Hips shifted toward your left side"
            } else {
                "Hips shifted toward your right side"
            }
        }
        if (normId == "OP-3" && measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0) {
            return if (measuredValue >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD) {
                "Elbows stopped short of full lockout"
            } else {
                "Bar finished forward of your shoulders"
            }
        }
        if (normId == "OP-8" && measuredValue != null && measuredValue != 0.0) {
            return if (measuredValue > 0.0) {
                "Right arm lagged behind your left"
            } else {
                "Left arm lagged behind your right"
            }
        }
        if (normId == "BP-8" && measuredValue != null && measuredValue != 0.0) {
            return if (measuredValue > 0.0) {
                "Right arm lagged behind your left"
            } else {
                "Left arm lagged behind your right"
            }
        }
        val mapped = TITLES[normId]
        val cleanFallback = fallbackTitle?.let(::sanitizeUserText)?.takeIf { it.isNotBlank() }?.let(::toSentenceCase)
        // For catalog faults, prefer our clear plain-English title over terse cues or raw model codes
        if (mapped != null) {
            val isGenericOrAmbiguousFallback = cleanFallback == null ||
                fallbackTitle.contains("Technique fault", ignoreCase = true) ||
                fallbackTitle.contains("bar over midfoot", ignoreCase = true) ||
                fallbackTitle.contains("bar over mid-foot", ignoreCase = true) ||
                cleanFallback.endsWith(".")
            if (isGenericOrAmbiguousFallback) {
                return mapped
            }
        }
        return cleanFallback ?: mapped ?: toSentenceCase(sanitizeUserText(faultIdOrTitle)).ifBlank { "Form adjustment" }
    }

    fun titleFor(faultIdOrTitle: String, fallbackTitle: String? = null): String {
        return directionalTitleFor(faultIdOrTitle, measuredValue = null, fallbackTitle = fallbackTitle)
    }

    fun shortLabelForFaultId(faultId: String, measuredValue: Double? = null): String {
        val normId = faultId.trim().uppercase()
        if (normId == "DL-1" && measuredValue != null && measuredValue.isFinite() && measuredValue != 0.0) {
            return if (measuredValue < 0.0) {
                "Bar started too far back (behind mid-foot)"
            } else {
                "Bar started too far forward (over your toes)"
            }
        }
        if (normId == "SQ-11" && measuredValue != null && measuredValue != 0.0) {
            return if (measuredValue > 0.0) "Hips shifted toward your left side" else "Hips shifted toward your right side"
        }
        if (normId == "OP-3" && measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0) {
            return if (measuredValue >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD) {
                "Elbows stopped short of full lockout"
            } else {
                "Bar finished forward of your shoulders"
            }
        }
        if (normId == "OP-8" && measuredValue != null && measuredValue != 0.0) {
            return if (measuredValue > 0.0) "Right arm lagged behind your left" else "Left arm lagged behind your right"
        }
        if (normId == "BP-8" && measuredValue != null && measuredValue != 0.0) {
            return if (measuredValue > 0.0) "Right arm lagged behind your left" else "Left arm lagged behind your right"
        }
        return TITLES[normId] ?: toSentenceCase(sanitizeUserText(faultId)).ifBlank { "Form check" }
    }

    private val SYMPTOM_ONLY_CUE_PREFIXES: List<String> = listOf(
        "bar drifted",
        "bar started",
        "bar wasn't centered",
        "bar touched",
        "bar looped",
        "bar finished",
        "bar speed",
        "hips shot up",
        "hips rose",
        "hips started",
        "hips lifted",
        "hips shifted",
        "hips tucked",
        "shoulders started",
        "elbows bent",
        "elbows dropped",
        "elbows stopped",
        "knees bent",
        "knees caved",
        "heels lifted",
        "squat stopped",
        "squat speed",
        "lowered too quickly",
        "lower back rounded",
        "upper back folded",
        "stopped slightly short",
        "stopped short",
        "leaned back",
        "bounced the bar",
        "wrists bent",
        "forearms angled",
        "pressed straight up",
        "uneven press",
        "feet shifted",
        "bench speed",
        "pressing speed",
        "used leg drive",
        "forward-and-back",
        "too far over the bar",
        "a bit high",
        "bar over midfoot",
        "overhead lockout"
    )

    private val LEGACY_SYMPTOM_CUES: Set<String> = setOf(
        "hips shot up early — push the floor away.",
        "too far over the bar — hips down.",
        "a bit high — sit deeper.",
        "keep weight centered — bar drifted forward.",
        "drive up evenly — hips shifted sideways.",
        "bar over midfoot."
    )

    /**
     * CUE-8: Returns true when a cue string describes what went wrong instead of telling the lifter
     * what to do (e.g., "Bar drifted away from legs" instead of "Keep the bar close to your legs").
     */
    fun isSymptomOnlyCue(rawCue: String?, faultId: String? = null): Boolean {
        val cleaned = rawCue?.trim()?.trimEnd('.')?.lowercase() ?: return true
        if (cleaned.isBlank()) return true
        val rawLower = rawCue.trim().lowercase()
        if (rawLower in LEGACY_SYMPTOM_CUES) return true
        if (faultId != null) {
            val catalogTitle = TITLES[faultId.trim().uppercase()]?.trim()?.trimEnd('.')?.lowercase()
            if (catalogTitle != null && cleaned == catalogTitle) return true
        }
        if (TITLES.values.any { it.trim().trimEnd('.').lowercase() == cleaned }) return true
        return SYMPTOM_ONLY_CUE_PREFIXES.any { cleaned.startsWith(it) }
    }

    fun directionalCueFor(faultId: String, measuredValue: Double?, fallbackCue: String?): String {
        val normId = faultId.trim().uppercase()
        if (normId == "DL-1") {
            CueLibrary.directionalBetweenRepCueFor(normId, measuredValue)?.let { return it }
        }
        if (normId == "SQ-3") {
            return "Keep your weight centered over your whole foot."
        }
        if (normId == "SQ-11") {
            CueLibrary.directionalBetweenRepCueFor(normId, measuredValue)?.let { return it }
            val cleanAi = fallbackCue?.let(::sanitizeUserText)?.takeIf {
                it.isNotBlank() && !isSymptomOnlyCue(it, normId) && hasExplicitSide(it)
            }
            return cleanAi ?: "Push evenly through both feet so your hips stay centered."
        }
        if (normId == "OP-3" && measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0) {
            return if (measuredValue >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD) {
                CueLibrary.OP3_BENT_ELBOWS_BETWEEN_REP_CUE
            } else {
                "Bring your head gently through to stack the bar over your ears."
            }
        }
        if (normId == "OP-8" || normId == "BP-8") {
            CueLibrary.directionalBetweenRepCueFor(normId, measuredValue)?.let { return it }
            val cleanAi = fallbackCue?.let(::sanitizeUserText)?.takeIf {
                it.isNotBlank() && !isSymptomOnlyCue(it, normId) && hasExplicitSide(it)
            }
            return cleanAi ?: "Press evenly with both arms to keep the bar level."
        }
        val cleanCue = fallbackCue?.let(::sanitizeUserText)?.takeIf { candidate ->
            candidate.isNotBlank() && !isSymptomOnlyCue(candidate, normId)
        }
        return cleanCue ?: when (normId) {
            "DL-1" -> "Center the bar over the middle of your foot."
            "DL-2" -> "Drop your hips slightly so your shoulder blades stack over the bar."
            "DL-3" -> "Bring your shoulder blades forward directly over the bar."
            "DL-4" -> "Drop your hips a touch and lift your chest."
            "DL-5" -> "Hinge your hips slightly higher before you pull."
            "DL-6" -> "Keep your arms long and pull the slack out."
            "DL-7" -> "Push the floor away so chest and hips rise together."
            "DL-8" -> "Keep the bar close to your legs from floor to lockout."
            "DL-9" -> "Stand tall and squeeze your glutes at the top."
            "DL-10" -> "Stand tall at the top without leaning back."
            "DL-11" -> "Push your hips back first before bending your knees."
            "DL-12" -> "Brace your core hard and keep your back flat."
            "DL-13", "SQ-10", "OP-7", "BP-10" -> "Take full rest before your next set to keep bar speed crisp."
            "SQ-1" -> "Sit deeper until your hip crease reaches knee level."
            "SQ-2" -> "Drive your chest and upper back up into the bar."
            "SQ-4" -> "Keep your heels planted flat through the whole rep."
            "SQ-5" -> "Lower smoothly under control for about two seconds."
            "SQ-6" -> "Stand all the way tall at the top of each rep."
            "SQ-7" -> "Keep the bar moving straight up and down over mid-foot."
            "SQ-8" -> "Push your knees outward in line with your toes."
            "SQ-9" -> "Brace your core and stop just above where your lower back tucks."
            "SQ-12" -> "Drive your upper back and elbows up into the bar."
            "BP-1" -> "Touch lower on your chest with elbows tucked ~45°."
            "BP-2" -> "Stack your wrists directly over your elbows at the chest."
            "BP-3" -> "Press up and slightly back toward your shoulders."
            "BP-4" -> "Drive feet into the floor while keeping glutes on the pad."
            "BP-5" -> "Pause the bar briefly on your chest before pressing."
            "BP-6" -> "Set the bar low in your palm stacked over your forearms."
            "BP-7" -> "Press all the way to full elbow lockout."
            "BP-9" -> "Plant your feet firmly and hold steady leg drive."
            "BP-ECC" -> "Lower the bar smoothly onto your lower chest under control."
            "OP-1" -> "Keep your ribs down and squeeze your glutes as you press."
            "OP-2" -> "Pull your chin back and press straight up close to your face."
            "OP-3" -> "Press all the way up and stack the bar over your ears."
            "OP-4" -> "Set your elbows slightly in front of the bar."
            "OP-5" -> "Lock your knees and squeeze your glutes before pressing."
            "OP-6" -> "Rest the bar back onto your front shoulders."
            "OP-ECC" -> "Lower the bar smoothly back to your shoulders under control."
            else -> "Stay braced and balanced through the middle of your foot."
        }
    }

    fun plainEnglishObservation(
        faultId: String,
        measuredValue: Double?,
        affectedReps: List<Int>
    ): String {
        val repsPhrase = when {
            affectedReps.isEmpty() -> "During this set"
            affectedReps.size == 1 -> "On Rep ${affectedReps.first()}"
            else -> "On Reps ${affectedReps.joinToString(", ")}"
        }
        return when (faultId.trim().uppercase()) {
            "DL-1" -> when {
                measuredValue != null && measuredValue.isFinite() && measuredValue < 0.0 ->
                    "$repsPhrase, the bar started too far back (behind mid-foot) instead of centered over your shoelaces."
                measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0 ->
                    "$repsPhrase, the bar started too far forward (over your toes) instead of centered over your shoelaces."
                else ->
                    "$repsPhrase, the bar wasn't centered over the middle of your foot at the start."
            }
            "DL-2" -> "$repsPhrase, your shoulders started well out in front of the bar, shifting balance toward your toes."
            "DL-3" -> "$repsPhrase, your shoulders started behind the bar with your shins pushed forward."
            "DL-4" -> "$repsPhrase, your hips started high with your torso nearly flat before the plates left the floor."
            "DL-5" -> "$repsPhrase, your hips dropped into a low squat position instead of a balanced deadlift hinge."
            "DL-6" -> "$repsPhrase, your elbows stayed slightly bent as you pulled off the floor instead of hanging straight."
            "DL-7" -> "$repsPhrase, your hips shot up faster than your chest off the floor, tipping your torso forward."
            "DL-8" -> "$repsPhrase, the bar drifted out away from your legs during the pull instead of staying close to your body."
            "DL-9" -> "$repsPhrase, you stopped just short of standing all the way tall with hips and knees locked."
            "DL-10" -> "$repsPhrase, you leaned your shoulders back past vertical at the top instead of finishing tall."
            "DL-11" -> "$repsPhrase, your knees bent forward on the way down before the bar cleared your kneecaps."
            "DL-12" -> "$repsPhrase, your lower back rounded as the weight came off the floor."
            "DL-13" -> "Your pulling speed slowed noticeably on the final reps as fatigue built up."
            "SQ-1" -> "$repsPhrase, your hips stopped slightly above parallel at the bottom of the squat."
            "SQ-2" -> "$repsPhrase, your hips rose faster than your chest coming out of the bottom."
            "SQ-3" -> "$repsPhrase, the bar drifted forward toward your toes instead of staying centered over your foot."
            "SQ-4" -> "$repsPhrase, your heels lifted slightly off the floor near the bottom."
            "SQ-5" -> "$repsPhrase, you dropped into the bottom very quickly instead of lowering under control."
            "SQ-6" -> "$repsPhrase, you stopped slightly short of standing fully upright between reps."
            "SQ-7" -> "$repsPhrase, the bar swung forward and back noticeably during the squat."
            "SQ-8" -> "$repsPhrase, your knees drifted inward as you drove up from the bottom."
            "SQ-9" -> "$repsPhrase, your hips tucked under slightly at the very bottom of the squat."
            "SQ-10" -> "Your upward squat speed slowed noticeably toward the end of the set."
            "SQ-11" -> when {
                measuredValue != null && measuredValue > 0.0 ->
                    "$repsPhrase, your hips shifted noticeably toward your left leg coming out of the bottom."
                measuredValue != null && measuredValue < 0.0 ->
                    "$repsPhrase, your hips shifted noticeably toward your right leg coming out of the bottom."
                else ->
                    "$repsPhrase, your hips shifted sideways toward one leg coming out of the bottom."
            }
            "SQ-12" -> "$repsPhrase, your upper back rounded forward under the bar as you drove out of the bottom."
            "BP-1" -> "$repsPhrase, the bar touched high toward your neck instead of your lower chest."
            "BP-2" -> "$repsPhrase, your wrists weren't stacked directly above your elbows at the chest."
            "BP-3" -> "$repsPhrase, the bar pressed straight up instead of arcing slightly back over your shoulders."
            "BP-4" -> "$repsPhrase, your hips lifted off the bench as you pressed the weight up."
            "BP-5" -> "$repsPhrase, the bar bounced quickly off your chest instead of pausing briefly under control."
            "BP-6" -> "$repsPhrase, your wrists bent backward under the weight of the bar."
            "BP-7" -> "$repsPhrase, your elbows stopped just short of full lockout at the top."
            "BP-8" -> when {
                measuredValue != null && measuredValue > 0.0 ->
                    "$repsPhrase, your right hand trailed lower than your left, tilting the bar."
                measuredValue != null && measuredValue < 0.0 ->
                    "$repsPhrase, your left hand trailed lower than your right, tilting the bar."
                else ->
                    "$repsPhrase, one arm lagged behind the other, tilting the bar during the press."
            }
            "BP-9" -> "$repsPhrase, your feet shifted on the floor, breaking steady leg drive."
            "BP-10" -> "Your bench pressing speed slowed noticeably toward the end of the set."
            "OP-1" -> "$repsPhrase, you leaned backward excessively to press the weight overhead."
            "OP-2" -> "$repsPhrase, the bar looped forward out around your face instead of traveling close."
            "OP-3" -> when {
                measuredValue != null && measuredValue.isFinite() && measuredValue >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD ->
                    "$repsPhrase, your elbows stopped slightly bent short of full lockout overhead."
                measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0 ->
                    "$repsPhrase, the bar finished slightly in front of your shoulders at the top."
                else ->
                    "$repsPhrase, your overhead lockout was incomplete or slightly forward of your shoulders."
            }
            "OP-4" -> "$repsPhrase, your elbows sat behind the bar in the start position instead of slightly in front."
            "OP-5" -> "$repsPhrase, your knees dipped to help drive the bar up instead of pressing strictly."
            "OP-6" -> "$repsPhrase, the bar started out in front of your shoulders instead of resting on your front shoulders."
            "OP-7" -> "Your upward pressing speed slowed noticeably toward the end of the set."
            "OP-8" -> when {
                measuredValue != null && measuredValue > 0.0 ->
                    "$repsPhrase, your right hand trailed lower than your left, tilting the bar."
                measuredValue != null && measuredValue < 0.0 ->
                    "$repsPhrase, your left hand trailed lower than your right, tilting the bar."
                else ->
                    "$repsPhrase, one arm lagged behind the other, tilting the bar during the press."
            }
            else -> "$repsPhrase, your position shifted slightly away from your strongest groove."
        }.take(240)
    }

    /**
     * Returns clear, gym-friendly telestrator phase header + "Red (Your position)" / "Green (Target fix)"
     * legend copy tailored to each fault so screenshots immediately explain both what went wrong and how to fix it.
     */
    fun visualCoachingGuideFor(
        faultId: String,
        measuredValue: Double? = null
    ): VisualCoachingGuide {
        return when (faultId.trim().uppercase()) {
            "DL-1" -> when {
                measuredValue != null && measuredValue.isFinite() && measuredValue < 0.0 -> VisualCoachingGuide(
                    phaseTitle = "Setup on the Floor",
                    isTwoStepSequence = false,
                    redWhatHappened = "Bar started too far back (behind mid-foot) instead of over your shoelaces.",
                    greenHowToFix = "Roll the bar slightly forward along the green arrow onto the dashed mid-foot line."
                )
                measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0 -> VisualCoachingGuide(
                    phaseTitle = "Setup on the Floor",
                    isTwoStepSequence = false,
                    redWhatHappened = "Bar started too far forward (over your toes) away from mid-foot.",
                    greenHowToFix = "Roll the bar slightly back along the green arrow onto the dashed mid-foot line."
                )
                else -> VisualCoachingGuide(
                    phaseTitle = "Setup on the Floor",
                    isTwoStepSequence = false,
                    redWhatHappened = "Bar started off-center from the middle of your foot.",
                    greenHowToFix = "Center the bar on the dashed green mid-foot line (over your shoelaces)."
                )
            }
            "DL-2" -> VisualCoachingGuide(
                phaseTitle = "Setup on the Floor",
                isTwoStepSequence = false,
                redWhatHappened = "Shoulders started out ahead of the bar, shifting weight toward your toes.",
                greenHowToFix = "Sit your hips back and down so your shoulder blades stack over the bar."
            )
            "DL-3" -> VisualCoachingGuide(
                phaseTitle = "Setup on the Floor",
                isTwoStepSequence = false,
                redWhatHappened = "Shoulders started behind the bar with shins pushed too far forward.",
                greenHowToFix = "Bring your shoulders forward into the dashed green posture above the bar."
            )
            "DL-4" -> VisualCoachingGuide(
                phaseTitle = "Setup on the Floor",
                isTwoStepSequence = false,
                redWhatHappened = "Hips started high, leaving your back nearly flat before liftoff.",
                greenHowToFix = "Lower your hips along the green arrow to match the dashed green back angle."
            )
            "DL-5" -> VisualCoachingGuide(
                phaseTitle = "Setup on the Floor",
                isTwoStepSequence = false,
                redWhatHappened = "Hips dropped into a low squat instead of a balanced deadlift hinge.",
                greenHowToFix = "Hinge your hips slightly higher into the dashed green setup posture."
            )
            "DL-6" -> VisualCoachingGuide(
                phaseTitle = "Pulling Off the Floor",
                isTwoStepSequence = false,
                redWhatHappened = "Arm bent at the elbow as the weight broke off the floor.",
                greenHowToFix = "Keep your arm long along the dashed green line before you pull."
            )
            "DL-7" -> VisualCoachingGuide(
                phaseTitle = "Liftoff → Early Pull",
                isTwoStepSequence = true,
                redWhatHappened = "From Liftoff (1) to Early Pull (2), your hips shot up while your chest stayed low.",
                greenHowToFix = "Push the floor away so your back keeps the dashed green liftoff angle."
            )
            "DL-8" -> VisualCoachingGuide(
                phaseTitle = "Mid-Pull Bar Path",
                isTwoStepSequence = false,
                redWhatHappened = "Bar drifted forward away from your legs during the pull.",
                greenHowToFix = "Squeeze your lats to keep the bar sliding along the dashed green mid-foot line."
            )
            "DL-9" -> VisualCoachingGuide(
                phaseTitle = "Top Lockout",
                isTwoStepSequence = false,
                redWhatHappened = "Torso stopped slightly leaned forward short of full lockout.",
                greenHowToFix = "Stand tall onto the dashed green vertical line and squeeze your glutes."
            )
            "DL-10" -> VisualCoachingGuide(
                phaseTitle = "Top Lockout",
                isTwoStepSequence = false,
                redWhatHappened = "Shoulders leaned backward past vertical at the top of the lift.",
                greenHowToFix = "Finish tall on the dashed green vertical line without arching your lower back."
            )
            "DL-11" -> VisualCoachingGuide(
                phaseTitle = "Lowering the Bar",
                isTwoStepSequence = false,
                redWhatHappened = "Knees bent forward early, pushing your shins into the bar's path down.",
                greenHowToFix = "Push your hips back first (green arrow) until the bar passes below your knees."
            )
            "DL-12" -> VisualCoachingGuide(
                phaseTitle = "Pulling Under Load",
                isTwoStepSequence = false,
                redWhatHappened = "Back rounded under load as the bar came off the floor.",
                greenHowToFix = "Brace your core hard and hold a flat spine along the dashed green guide."
            )
            "DL-13", "SQ-10", "OP-7", "BP-10" -> VisualCoachingGuide(
                phaseTitle = "Late-Set Speed",
                isTwoStepSequence = false,
                redWhatHappened = "Upward speed slowed noticeably compared with your crisp opening reps.",
                greenHowToFix = "Drive forcefully from the bottom and take full rest before your next set."
            )
            "SQ-1" -> VisualCoachingGuide(
                phaseTitle = "Bottom of Squat",
                isTwoStepSequence = false,
                redWhatHappened = "Hip crease stopped slightly above knee height at the bottom.",
                greenHowToFix = "Sink your hips down to the dashed green parallel line at knee level."
            )
            "SQ-2" -> VisualCoachingGuide(
                phaseTitle = "Bottom → Ascent",
                isTwoStepSequence = true,
                redWhatHappened = "Driving up from the bottom (1 to 2), your hips rose faster than your chest.",
                greenHowToFix = "Drive your upper back into the bar to keep the dashed green chest angle."
            )
            "SQ-3" -> VisualCoachingGuide(
                phaseTitle = "Mid-Squat Balance",
                isTwoStepSequence = false,
                redWhatHappened = "Bar shifted forward toward your toes away from mid-foot.",
                greenHowToFix = "Stay balanced over your whole foot along the dashed green mid-foot line."
            )
            "SQ-7" -> VisualCoachingGuide(
                phaseTitle = "Mid-Squat Balance",
                isTwoStepSequence = false,
                redWhatHappened = "Bar swung forward and back away from a straight vertical line over mid-foot.",
                greenHowToFix = "Keep the bar moving straight up and down along the dashed green mid-foot line."
            )
            "SQ-4" -> VisualCoachingGuide(
                phaseTitle = "Bottom of Squat",
                isTwoStepSequence = false,
                redWhatHappened = "Heel lifted slightly as weight shifted toward your toes.",
                greenHowToFix = "Keep your whole foot planted flat on the dashed green floor line."
            )
            "SQ-5" -> VisualCoachingGuide(
                phaseTitle = "Bottom of Squat",
                isTwoStepSequence = false,
                redWhatHappened = "Dropped rapidly into the bottom without controlled tension.",
                greenHowToFix = "Lower smoothly for ~2 seconds and stay tight into the dashed green bottom position."
            )
            "SQ-6" -> VisualCoachingGuide(
                phaseTitle = "Top of Squat",
                isTwoStepSequence = false,
                redWhatHappened = "Stopped slightly bent at the hips between reps.",
                greenHowToFix = "Stand all the way tall onto the dashed green vertical line."
            )
            "SQ-8" -> VisualCoachingGuide(
                phaseTitle = "Ascent Out of Bottom",
                isTwoStepSequence = false,
                redWhatHappened = "Knees drifted inward as you drove up from the bottom.",
                greenHowToFix = "Push your knees outward in line with your toes as you stand."
            )
            "SQ-9" -> VisualCoachingGuide(
                phaseTitle = "Bottom of Squat",
                isTwoStepSequence = false,
                redWhatHappened = "Pelvis tucked under slightly at the very bottom of the squat.",
                greenHowToFix = "Brace your core and stop just above the depth where your lower back tucks."
            )
            "SQ-11" -> VisualCoachingGuide(
                phaseTitle = "Ascent Out of Bottom",
                isTwoStepSequence = false,
                redWhatHappened = when {
                    measuredValue != null && measuredValue > 0.0 ->
                        "Pelvis shifted toward your left leg away from the center of your stance."
                    measuredValue != null && measuredValue < 0.0 ->
                        "Pelvis shifted toward your right leg away from the center of your stance."
                    else ->
                        "Pelvis shifted sideways toward one leg away from the center of your stance."
                },
                greenHowToFix = when {
                    measuredValue != null && measuredValue > 0.0 ->
                        "Push harder through your right foot to bring your hips onto the dashed green center line."
                    measuredValue != null && measuredValue < 0.0 ->
                        "Push harder through your left foot to bring your hips onto the dashed green center line."
                    else ->
                        "Push evenly through both feet to keep your hips on the dashed green center line."
                }
            )
            "SQ-12" -> VisualCoachingGuide(
                phaseTitle = "Driving Out of Bottom",
                isTwoStepSequence = false,
                redWhatHappened = "Upper back folded forward under the bar or pad.",
                greenHowToFix = "Drive your upper back and elbows up into the bar along the dashed green chest line."
            )
            "BP-1" -> VisualCoachingGuide(
                phaseTitle = "Touch on Chest",
                isTwoStepSequence = false,
                redWhatHappened = "Bar touched high toward your neck instead of your lower chest.",
                greenHowToFix = "Touch lower on your chest toward the green target point."
            )
            "BP-2" -> VisualCoachingGuide(
                phaseTitle = "Bottom on Chest",
                isTwoStepSequence = false,
                redWhatHappened = "Forearms angled away from a vertical stack under the bar.",
                greenHowToFix = "Stack your forearms straight up along the dashed green vertical line."
            )
            "BP-6" -> VisualCoachingGuide(
                phaseTitle = "Bottom on Chest",
                isTwoStepSequence = false,
                redWhatHappened = "Wrists bent backward under the weight of the bar.",
                greenHowToFix = "Set the bar low in your palms so your wrists stay straight along the dashed green line."
            )
            "BP-3" -> VisualCoachingGuide(
                phaseTitle = "Pressing Path",
                isTwoStepSequence = false,
                redWhatHappened = "Bar pressed straight up in front of your shoulders.",
                greenHowToFix = "Press up and slightly back along the green path over your shoulders."
            )
            "BP-4" -> VisualCoachingGuide(
                phaseTitle = "Pressing Off Chest",
                isTwoStepSequence = false,
                redWhatHappened = "Hips lifted up off the bench pad as you drove the bar up.",
                greenHowToFix = "Push feet back toward your shoulders to keep hips planted on the dashed green pad line."
            )
            "BP-5" -> VisualCoachingGuide(
                phaseTitle = "Chest Touch",
                isTwoStepSequence = false,
                redWhatHappened = "Bar rebounded rapidly off your chest instead of settling under control.",
                greenHowToFix = "Pause briefly on the dashed green chest line before pressing explosively."
            )
            "BP-8" -> VisualCoachingGuide(
                phaseTitle = "Top Lockout",
                isTwoStepSequence = false,
                redWhatHappened = when {
                    measuredValue != null && measuredValue > 0.0 ->
                        "Right hand trailed lower than your left, tilting the bar."
                    measuredValue != null && measuredValue < 0.0 ->
                        "Left hand trailed lower than your right, tilting the bar."
                    else ->
                        "One hand trailed lower than the other, tilting the bar."
                },
                greenHowToFix = when {
                    measuredValue != null && measuredValue > 0.0 ->
                        "Check that both hands match the grip rings and drive your right arm faster to level the bar."
                    measuredValue != null && measuredValue < 0.0 ->
                        "Check that both hands match the grip rings and drive your left arm faster to level the bar."
                    else ->
                        "Check that both hands match the grip rings and press evenly to the dashed green level bar line."
                }
            )
            "BP-9" -> VisualCoachingGuide(
                phaseTitle = "Leg Drive Base",
                isTwoStepSequence = false,
                redWhatHappened = "Feet shifted during the press, losing stable floor contact.",
                greenHowToFix = "Root your feet firmly before unrack and maintain steady tension."
            )
            "BP-7" -> VisualCoachingGuide(
                phaseTitle = "Top Lockout",
                isTwoStepSequence = false,
                redWhatHappened = "Elbows stopped just short of full extension at the top.",
                greenHowToFix = "Lock your arms cleanly along the dashed green stacked line."
            )
            "OP-1" -> VisualCoachingGuide(
                phaseTitle = "Overhead Press",
                isTwoStepSequence = false,
                redWhatHappened = "Torso leaned backward excessively as the bar went up.",
                greenHowToFix = "Squeeze glutes and abs to keep your torso near the dashed green vertical line."
            )
            "OP-2" -> VisualCoachingGuide(
                phaseTitle = "Mid-Press Bar Path",
                isTwoStepSequence = false,
                redWhatHappened = "Bar looped forward out away from your face.",
                greenHowToFix = "Tuck your chin slightly and press close along the dashed green vertical line."
            )
            "OP-3" -> when {
                measuredValue != null && measuredValue.isFinite() && measuredValue >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD ->
                    VisualCoachingGuide(
                        phaseTitle = "Top Lockout",
                        isTwoStepSequence = false,
                        redWhatHappened = "Elbows stopped slightly bent short of full extension overhead.",
                        greenHowToFix = "Lock both elbows all the way out overhead onto the dashed green stacked line."
                    )
                measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0 ->
                    VisualCoachingGuide(
                        phaseTitle = "Top Lockout",
                        isTwoStepSequence = false,
                        redWhatHappened = "Bar finished slightly out in front of your shoulders.",
                        greenHowToFix = "Bring your head gently through so the bar stacks on the dashed green line."
                    )
                else ->
                    VisualCoachingGuide(
                        phaseTitle = "Top Lockout",
                        isTwoStepSequence = false,
                        redWhatHappened = "Bar finished slightly forward of your shoulders or elbows stopped short of lockout.",
                        greenHowToFix = "Lock your elbows fully and stack the bar over your ears on the dashed green line."
                    )
            }
            "OP-4" -> VisualCoachingGuide(
                phaseTitle = "Rack Setup",
                isTwoStepSequence = false,
                redWhatHappened = "Elbows dropped behind the bar in the start position.",
                greenHowToFix = "Set your elbows slightly in front of the bar matching the dashed green setup posture."
            )
            "OP-6" -> VisualCoachingGuide(
                phaseTitle = "Rack Setup",
                isTwoStepSequence = false,
                redWhatHappened = "Bar started out in front of your shoulders instead of resting on them.",
                greenHowToFix = "Rest the bar back onto your front shoulders along the dashed green setup posture."
            )
            "OP-5" -> VisualCoachingGuide(
                phaseTitle = "Start of Press",
                isTwoStepSequence = false,
                redWhatHappened = "Knees dipped and redrove to launch the bar.",
                greenHowToFix = "Lock quads and glutes rigid along the dashed green leg line before pressing."
            )
            "OP-8" -> VisualCoachingGuide(
                phaseTitle = "Top Lockout",
                isTwoStepSequence = false,
                redWhatHappened = when {
                    measuredValue != null && measuredValue > 0.0 ->
                        "Right hand trailed lower than your left, tilting the bar overhead."
                    measuredValue != null && measuredValue < 0.0 ->
                        "Left hand trailed lower than your right, tilting the bar overhead."
                    else ->
                        "One hand trailed lower than the other, tilting the bar overhead."
                },
                greenHowToFix = when {
                    measuredValue != null && measuredValue > 0.0 ->
                        "Drive your right arm faster to finish level on the dashed green bar line overhead."
                    measuredValue != null && measuredValue < 0.0 ->
                        "Drive your left arm faster to finish level on the dashed green bar line overhead."
                    else ->
                        "Drive evenly through both hands to finish on the dashed green level bar line."
                }
            )
            else -> VisualCoachingGuide(
                phaseTitle = "Key Position",
                isTwoStepSequence = false,
                redWhatHappened = "Red highlight marks where your position drifted out of alignment.",
                greenHowToFix = "Aim toward the dashed green alignment guide on your next set."
            )
        }
    }

    /**
     * Plain-English rationale explaining why a fault matters (used in offline rules-only reports so
     * `why_it_matters` never repeats the how-to-fix tip or gives a wrong-direction cue).
     */
    fun whyItMattersFor(faultId: String, measuredValue: Double? = null): String {
        val normId = faultId.trim().uppercase()
        return when (normId) {
            "DL-1" -> when {
                measuredValue != null && measuredValue.isFinite() && measuredValue < 0.0 ->
                    "Starting behind mid-foot shifts balance back toward your heels and crowds your shins off the floor."
                measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0 ->
                    "Starting forward of mid-foot increases stress on your lower back and pulls your balance toward your toes."
                else ->
                    "Keeping the bar over mid-foot keeps your balance centered and gives the strongest pull off the floor."
            }
            "DL-2" -> "Starting too far ahead of the bar shifts weight onto your toes and makes the bar drift forward."
            "DL-3" -> "Starting behind the bar pushes your shins forward and forces the bar to loop around your knees."
            "DL-4" -> "Starting with hips very high shifts more of the lift onto your lower back and less onto your legs."
            "DL-5" -> "Starting too low turns the setup into a squat and pushes the bar forward around your knees."
            "DL-6" -> "Pulling with bent elbows puts extra strain on your biceps tendons and creates a jerky start."
            "DL-7" -> "When hips shoot up early, your lower back has to finish the pull on its own with higher shear."
            "DL-8" -> "Letting the bar drift away from your legs increases the lever arm on your lower back."
            "DL-9" -> "Finishing short leaves hip extension incomplete and cuts off the top of the lift."
            "DL-10" -> "Leaning back past vertical compresses the lower back without adding strength to the lockout."
            "DL-11" -> "Bending your knees early forces the bar forward around your kneecaps on the way down."
            "DL-12" -> "Rounding the lower back under heavy load increases stress on the spine."
            "SQ-1" -> "Stopping high shortens the range of motion and makes set-to-set progress harder to compare."
            "SQ-2" -> "When hips rise faster than your chest, the squat tips forward and loads the lower back more heavily."
            "SQ-3" -> "Drifting forward toward your toes costs balance and shifts work away from your strongest drive."
            "SQ-4" -> "Lifting your heels shrinks your base of support and shifts load forward onto your knees."
            "SQ-5" -> "Dropping too fast makes it harder to stay tight and balanced at the bottom."
            "SQ-6" -> "Stopping short keeps you slightly bent between reps instead of resetting your brace at the top."
            "SQ-7" -> "Extra forward-and-back swing wastes energy correcting balance instead of driving straight up."
            "SQ-8" -> "Letting your knees cave inward puts uneven stress on the knee joints during the drive up."
            "SQ-9" -> "Tucking the lower back under at the bottom adds flexion load to the spine."
            "SQ-11" -> "Shifting sideways loads one hip and leg harder than the other as you stand up."
            "SQ-12" -> "Folding through the upper back tips the bar forward and makes the drive up harder to hold."
            "BP-1" -> "Touching too high toward your neck flares the elbows and puts extra stress on the shoulders."
            "BP-2" -> "Angled forearms leak pressing force and put extra strain on your elbows and shoulders."
            "BP-3" -> "Pressing straight up leaves the bar out in front of your shoulders, making lockout harder."
            "BP-4" -> "Lifting your hips off the bench cuts out stable leg drive and compresses the lower back."
            "BP-5" -> "Bouncing the bar off your chest reduces control and relies on rebound instead of strength."
            "BP-6" -> "Bent wrists put extra strain on the wrist joint and keep the bar behind your forearm bones."
            "BP-7" -> "Stopping short leaves the rep incomplete at the top and reduces triceps lockout strength."
            "BP-8" -> "An uneven press loads one shoulder and arm harder than the other and tilts the bar."
            "BP-9" -> "Shifting your feet breaks your base of support and reduces stability on the bench."
            "OP-1" -> "Leaning far back shifts stress from your shoulders and upper back into your lower back."
            "OP-2" -> "Looping the bar out around your face adds leverage against your shoulders and slows the press."
            "OP-3" -> when {
                measuredValue != null && measuredValue.isFinite() && measuredValue >= CueLibrary.OP3_ELBOW_ANGLE_MIN_THRESHOLD ->
                    "Stopping with bent elbows leaves the lockout incomplete and puts extra strain on the arms."
                measuredValue != null && measuredValue.isFinite() && measuredValue > 0.0 ->
                    "Finishing forward of your shoulders makes the bar harder to hold overhead and stresses the shoulders."
                else ->
                    "Stacking the bar over your shoulders with straight elbows is the strongest, most stable lockout."
            }
            "OP-4" -> "Elbows behind the bar push the first part of the press forward instead of straight up."
            "OP-5" -> "Dipping your knees adds leg drive instead of testing strict overhead pressing strength."
            "OP-6" -> "Starting the bar out in front of your shoulders makes the launch heavier and less stable."
            "OP-8" -> "Tilting the bar overhead loads one shoulder and arm unevenly."
            "BP-ECC", "OP-ECC" ->
                "Lowering too quickly reduces control and tension right before you press back up."
            "DL-13", "SQ-10", "BP-10", "OP-7" ->
                "Noticeable speed drop across a set signals rising fatigue and makes technique harder to hold."
            else -> "Staying balanced and stacked over your base improves leverage and protects your joints."
        }
    }

    /**
     * Generates concrete, encouraging lift-specific positive habits to reinforce what the lifter did well.
     *
     * DPT-4: a check the phone did not make ([notMeasuredFaultIds]) is never praised. A fault that was not flagged
     * because it was not measured is not a strength: squat depth (SQ-1) while the phone does not measure it.
     */
    fun positiveHighlightsForSet(
        liftType: LiftType,
        repCount: Int,
        detectedFaultIds: Set<String>,
        notMeasuredFaultIds: Set<String> = emptySet()
    ): List<String> {
        if (repCount <= 0) {
            return listOf("Good camera check — step fully into view so every rep can be tracked.")
        }
        val repWord = if (repCount == 1) "1 full rep" else "all $repCount reps"
        return buildList {
            when (liftType) {
                LiftType.DEADLIFT -> {
                    // SEG-8 (M_RDL2): reps counted from the top (RDLs) skip floor-deadlift checks; never praise
                    // "off the floor" mechanics when those checks were not run.
                    if (RulesEngine.COUNTED_FROM_TOP_NOT_EVALUATED_ID !in notMeasuredFaultIds) {
                        if ("DL-7" !in detectedFaultIds && "DL-7" !in notMeasuredFaultIds) {
                            add("Drove smoothly off the floor with your chest and hips rising together.")
                        }
                        if ("DL-9" !in detectedFaultIds && "DL-10" !in detectedFaultIds &&
                            "DL-9" !in notMeasuredFaultIds && "DL-10" !in notMeasuredFaultIds
                        ) {
                            add("Finished tall and balanced at the top of $repWord without over-leaning back.")
                        } else if ("DL-10" !in detectedFaultIds && "DL-10" !in notMeasuredFaultIds) {
                            add("Kept a controlled top position without leaning your lower back past vertical.")
                        }
                        if ("DL-6" !in detectedFaultIds && "DL-6" !in notMeasuredFaultIds) {
                            add("Kept your arms long and straight for clean tension off the floor.")
                        }
                        if ("DL-13" !in detectedFaultIds && repCount >= 2) {
                            add("Maintained steady bar speed and controlled lowering across $repWord.")
                        }
                    }
                }
                LiftType.BACK_SQUAT -> {
                    if ("SQ-1" !in detectedFaultIds && "SQ-1" !in notMeasuredFaultIds) {
                        add("Hit solid, consistent squat depth across $repWord.")
                    }
                    if ("SQ-4" !in detectedFaultIds && "SQ-4" !in notMeasuredFaultIds) {
                        add("Kept your heels planted with stable balance through your feet.")
                    }
                    if ("SQ-2" !in detectedFaultIds && "SQ-2" !in notMeasuredFaultIds) {
                        add("Kept your chest tall driving up out of the bottom.")
                    }
                }
                LiftType.BENCH_PRESS -> {
                    if ("BP-4" !in detectedFaultIds && "BP-4" !in notMeasuredFaultIds) {
                        add("Kept your hips planted firmly on the bench throughout $repWord.")
                    }
                    if ("BP-5" !in detectedFaultIds && "BP-5" !in notMeasuredFaultIds) {
                        add("Controlled the bar cleanly onto your chest without bouncing.")
                    }
                    if ("BP-7" !in detectedFaultIds && "BP-7" !in notMeasuredFaultIds) {
                        add("Finished with strong, stable elbow lockouts at the top.")
                    }
                }
                LiftType.OVERHEAD_PRESS -> {
                    if ("OP-5" !in detectedFaultIds && "OP-5" !in notMeasuredFaultIds) {
                        add("Kept your legs braced for a clean strict press across $repWord.")
                    }
                    if ("OP-1" !in detectedFaultIds && "OP-1" !in notMeasuredFaultIds) {
                        add("Stayed tall through your core without leaning back excessively.")
                    }
                    if ("OP-3" !in detectedFaultIds && "OP-3" !in notMeasuredFaultIds) {
                        add("Stacked the bar cleanly overhead at the top of each rep.")
                    }
                }
            }
            if (isEmpty()) {
                add("Completed $repWord with consistent range of motion and steady effort.")
            }
        }.take(3)
    }

    /**
     * Strips internal catalog codes ("DL-4", "DL-6", "(DEV-6)") and rewrites any legacy
     * "Measured DL-6 (105.2 vs threshold 165.0)" developer strings into plain English.
     */
    fun stripInternalCodes(raw: String): String = sanitizeUserText(raw)

    fun sanitizeUserText(raw: String): String {
        if (raw.isBlank()) return raw
        MEASURED_JARGON_REGEX.find(raw)?.let { match ->
            val fId = match.groupValues[1]
            val reps = match.groupValues.getOrNull(2)
                ?.split(",")
                ?.mapNotNull { it.trim().toIntOrNull() }
                .orEmpty()
            return plainEnglishObservation(fId, measuredValue = null, affectedReps = reps)
        }
        val withoutParens = raw
            .replace(PAREN_CODE_REGEX, "")
            .replace(TECHNIQUE_FAULT_PREFIX_REGEX, "")
            .replace(Regex("""^(?:DL|SQ|BP|OP)-\d+\s*[:\-–—]\s*""", RegexOption.IGNORE_CASE), "")
            .replace(
                Regex("""Primary focus:\s*Bar over midfoot\.?""", RegexOption.IGNORE_CASE),
                "Primary focus: Center the bar over the middle of your foot."
            )
            .replace(
                Regex("""\bNext[\s-]set cue:""", RegexOption.IGNORE_CASE),
                "Correction cue:"
            )
        val replacedInlineCodes = CODE_TOKEN_REGEX.replace(withoutParens) { m ->
            TITLES[m.value.uppercase()] ?: ""
        }
        return replacedInlineCodes
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }
}
