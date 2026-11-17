package com.example.formcoach.core.gemini

import kotlin.math.abs

/** One earlier question and its answer on the same feedback card. */
data class FollowUpTurn(val question: String, val answer: String)

/** What the phone measured for one counted rep. Only numbers listed here may be quoted back to the lifter. */
data class FollowUpRepNumbers(
    val repNumber: Int,
    val meanSpeedMpS: Double? = null,
    val peakSpeedMpS: Double? = null,
    val barTravelCm: Double? = null
)

/** The feedback card the question is about, as the lifter sees it. */
data class FollowUpCard(
    val title: String,
    val whatWasSeen: String,
    val whyItMatters: String,
    val cue: String,
    val drill: String,
    val reps: List<Int>,
    /** True when the card comes from the on-device form checks, false when the AI video review spotted it. */
    val measuredOnDevice: Boolean,
    /** The measurement behind an on-device card in plain words, e.g. "back angle changed 14 degrees". */
    val measurementText: String? = null
)

/** Everything a follow-up question is sent with (ASK-3). Built for one set and one card only. */
data class FollowUpContext(
    val liftDisplayName: String,
    val variantDisplayName: String,
    /** "side", "front or back", "angled", or null when unknown. */
    val cameraView: String?,
    /** e.g. "225 lb", or null when the lifter did not enter a load. */
    val loadText: String?,
    val repCount: Int,
    /** True when the reps were only counted: there are no speeds or form measurements for this set. */
    val countOnly: Boolean,
    val repNumbers: List<FollowUpRepNumbers>,
    val card: FollowUpCard,
    val priorTurns: List<FollowUpTurn>,
    val question: String,
    /** True when the set's video is attached to this request ("look at the video again"). */
    val videoAttached: Boolean,
    /** What the attached video covers, e.g. "the whole set" or "only the reps this card is about". */
    val videoShows: String? = null
)

data class FollowUpAnswerValidation(
    /** The answer to show, or null when it must not be shown. */
    val answer: String?,
    val errors: List<String> = emptyList(),
    /** True when the answer ran past the sentence limit and the extra sentences were dropped. */
    val wasShortened: Boolean = false
) {
    val isValid: Boolean get() = answer != null && errors.isEmpty()
}

/**
 * ASK-3 / ASK-4: builds the request text for a follow-up question on a feedback card and checks the answer
 * before it is shown. The answer may explain and advise, but it may not quote a speed, angle or distance the
 * phone did not measure (CUE-7: no answer is better than a made-up one).
 */
object FollowUpContract {

    const val MAX_QUESTION_CHARS = 500

    /** Cleans up a typed or dictated question; null when there is nothing to ask. */
    fun sanitizeQuestion(raw: String): String? {
        val collapsed = raw.replace(Regex("""\s+"""), " ").trim()
        if (collapsed.isEmpty()) return null
        return collapsed.take(MAX_QUESTION_CHARS)
    }

    fun buildSystemInstruction(maxSentences: Int): String = buildString {
        appendLine("You are a strength coach answering a lifter's follow-up question about one piece of feedback on a set they filmed with their phone.")
        appendLine("Rules:")
        appendLine("- Answer in plain English in at most ${maxSentences.coerceAtLeast(1)} short sentences. No headings, lists, markdown or code names for faults.")
        appendLine("- Answer the question asked. Be specific to this lifter's set and this feedback card.")
        appendLine("- The only measurements you may quote are the ones listed under MEASURED NUMBERS and in the FEEDBACK CARD. Never estimate, round differently or invent a speed, angle or distance.")
        appendLine("- If the answer needs something that was not measured, or that the camera angle could not show, say so plainly instead of guessing.")
        appendLine("- If no video is attached you cannot re-watch the set. If the lifter asks you to look again, say they can tap \"Look at the video again\".")
        appendLine("- Do not quote timestamps. Refer to reps by number.")
        appendLine("- You are not a doctor. For pain or injury, say to stop and see a qualified professional.")
        append("- Reply with the answer text only.")
    }

    fun buildPrompt(context: FollowUpContext, maxPriorTurns: Int): String = buildString {
        appendLine("SET")
        appendLine("Lift: ${context.liftDisplayName} (${context.variantDisplayName})")
        appendLine("Load: ${context.loadText ?: "not entered"}")
        appendLine("Camera view: ${context.cameraView ?: "unknown"}")
        appendLine(
            if (context.countOnly) {
                "Reps: ${context.repCount} counted. The camera could not follow the lifter well enough to measure speed or form, so there are no measurements for this set."
            } else {
                "Reps: ${context.repCount}"
            }
        )
        appendLine()
        appendLine("MEASURED NUMBERS")
        val lines = if (context.countOnly) emptyList() else context.repNumbers.mapNotNull(::repLine)
        if (lines.isEmpty()) {
            appendLine("None.")
        } else {
            lines.forEach(::appendLine)
            appendLine("Speeds come from tracking the lifter's body on a phone camera and are approximate.")
        }
        appendLine()
        appendLine("FEEDBACK CARD")
        val card = context.card
        appendLine("Title: ${card.title}")
        appendLine(
            "Source: " + if (card.measuredOnDevice) {
                "measured on the phone from body tracking (no AI watched the video for this card)"
            } else {
                "spotted by the AI video review"
            }
        )
        appendLine("Reps: ${if (card.reps.isEmpty()) "not tied to specific reps" else card.reps.joinToString(", ")}")
        appendLine("What was seen: ${card.whatWasSeen}")
        card.measurementText?.takeIf { it.isNotBlank() }?.let { appendLine("Measurement: $it") }
        if (card.whyItMatters.isNotBlank()) appendLine("Why it matters: ${card.whyItMatters}")
        if (card.cue.isNotBlank()) appendLine("Cue given: ${card.cue}")
        if (card.drill.isNotBlank()) appendLine("Drill given: ${card.drill}")
        appendLine()
        val turns = context.priorTurns.takeLast(maxPriorTurns.coerceAtLeast(0))
        if (turns.isNotEmpty()) {
            appendLine("EARLIER QUESTIONS ON THIS CARD")
            turns.forEach { turn ->
                appendLine("Lifter: ${turn.question}")
                appendLine("Coach: ${turn.answer}")
            }
            appendLine()
        }
        appendLine(
            if (context.videoAttached) {
                "VIDEO: attached. It shows ${context.videoShows ?: "the set"}. Use it to check what you say, " +
                    "and do not describe anything it does not show."
            } else {
                "VIDEO: not attached. Answer from the card and the numbers above only."
            }
        )
        appendLine()
        append("QUESTION: ${context.question}")
    }

    private fun repLine(rep: FollowUpRepNumbers): String? {
        val parts = listOfNotNull(
            rep.meanSpeedMpS?.let { "average speed ${format2(it)} m/s" },
            rep.peakSpeedMpS?.let { "fastest ${format2(it)} m/s" },
            rep.barTravelCm?.let { "bar travel ${format0(it)} cm" }
        )
        return if (parts.isEmpty()) null else "Rep ${rep.repNumber}: ${parts.joinToString(", ")}"
    }

    private fun format2(value: Double): String = String.format(java.util.Locale.US, "%.2f", value)
    private fun format0(value: Double): String = String.format(java.util.Locale.US, "%.0f", value)

    /**
     * Checks an answer before it is shown (ASK-4):
     * - empty answers are rejected;
     * - markdown decoration is stripped and anything past [maxSentences] sentences is dropped;
     * - a speed (m/s), angle (degrees) or distance (cm) that is not among the numbers in [promptText] is an
     *   error: the answer is not shown.
     */
    fun validateAnswer(rawAnswer: String, promptText: String, maxSentences: Int): FollowUpAnswerValidation {
        val cleaned = rawAnswer
            .replace(Regex("""[*_`#>]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isEmpty()) return FollowUpAnswerValidation(answer = null, errors = listOf("answer was empty"))

        val sentences = splitSentences(cleaned)
        val limit = maxSentences.coerceAtLeast(1)
        val kept = sentences.take(limit).joinToString(" ")

        val allowed = NUMBER_REGEX.findAll(promptText).mapNotNull { it.value.toDoubleOrNull() }.toList()
        val invented = MEASUREMENT_REGEX.findAll(kept)
            .filter { match ->
                val value = match.groupValues[1].toDoubleOrNull() ?: return@filter false
                allowed.none { abs(it - value) < NUMBER_MATCH_TOLERANCE }
            }
            .map { it.value.trim() }
            .toList()
        if (invented.isNotEmpty()) {
            return FollowUpAnswerValidation(
                answer = null,
                errors = listOf("answer quotes a measurement that was not measured: ${invented.joinToString(", ")}")
            )
        }
        return FollowUpAnswerValidation(answer = kept, wasShortened = sentences.size > limit)
    }

    /** The note sent with the one retry after an answer failed [validateAnswer]. */
    fun buildRepairNote(errors: List<String>): String =
        "Your previous answer was not usable (${errors.joinToString("; ")}). Answer again. " +
            "Quote only numbers listed under MEASURED NUMBERS or in the FEEDBACK CARD; otherwise use no numbers with units."

    internal fun splitSentences(text: String): List<String> =
        text.split(Regex("""(?<=[.!?])\s+(?=[A-Z"“'(0-9])""")).map { it.trim() }.filter { it.isNotEmpty() }

    private const val NUMBER_MATCH_TOLERANCE = 0.005
    private val NUMBER_REGEX = Regex("""\d+(?:\.\d+)?""")
    private val MEASUREMENT_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*(?:m/s|meters? per second|metres? per second|°|degrees?\b|deg\b|cm\b|centimet(?:er|re)s?\b)""",
        RegexOption.IGNORE_CASE
    )
}
