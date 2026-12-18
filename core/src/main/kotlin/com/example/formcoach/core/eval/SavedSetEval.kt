package com.example.formcoach.core.eval

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.PlateCountAgreement
import com.example.formcoach.core.gemini.PlateCountVerdict
import com.example.formcoach.core.gemini.PreviousSetRule
import com.example.formcoach.core.gemini.RecordedSetRef
import com.example.formcoach.core.gemini.RepCountReconciler
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.core.state.BenchVariantClassifier
import com.example.formcoach.core.state.LocalizedSetResult
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatVariantClassifier
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.ZoneId
import java.util.Locale

/**
 * Saved-set regression eval: replays landmark streams of real recorded sets (kept outside the repository,
 * OSS-2) through the on-device pipeline and scores the result against rep counts and variations confirmed
 * by the lifter. A committed baseline turns the score into a regression gate: a set that was right before a
 * change and is wrong after it fails the run.
 */
@Serializable
data class SavedSetGroundTruth(
    val setId: Long,
    val lift: LiftType,
    val variant: LiftVariant? = null,
    /** Reps done during the whole recording (what the landmark stream covers); null when not known. */
    val performedReps: Int? = null,
    /** Reps visible in the stored (trimmed) clip, when that differs from [performedReps]. */
    val repsInStoredClip: Int? = null,
    /** Reps the lifter attempted and did not complete (SEG-7); null when not known. */
    val failedReps: Int? = null,
    val confirmedByLifter: Boolean = false,
    val note: String = "",
    /**
     * OPS-4: mean bar speed on the way up of each rep in m/s, measured from the set's video independently of
     * the pose tracking (the plate, with its known diameter as the scale). A null entry is a rep without a
     * usable reference. Compared rep by rep with the first reps the phone measured.
     */
    val videoMeanSpeedsMpS: List<Double?>? = null,
    /**
     * FB-4: the lift selected in the app when the set was filmed, when that was not the lift performed ([lift]).
     * Every stored AI review of such a set is expected to name the lift performed.
     */
    val filmedAsLift: LiftType? = null,
    /**
     * GEM-2: true when the AI review of this set was given reviews of the lifter's earlier sets and is expected
     * to say how this set compares with them (`progress_vs_previous`).
     */
    val expectsProgressNote: Boolean = false,
    /**
     * S2S-1: the set this set's AI review is to be compared with by the lifter's rule: the set recorded right
     * before it with the same lift and variation, on the same day and within the time limit. Checked against the
     * recording times in the dataset's manifest.
     */
    val previousSetId: Long? = null,
    /** S2S-1: true when the lifter's rule leaves this set with no previous set (the first set of a lift that day). */
    val noPreviousSet: Boolean = false
)

@Serializable
data class SavedSetGroundTruthFile(
    val datasetVersion: String,
    val sets: List<SavedSetGroundTruth>,
    /** S2S-1: the time zone the sets were recorded in; "the same calendar day" is judged in it. */
    val timeZoneId: String? = null
)

/** One row of the dataset's `manifest.jsonl`, as far as the eval reads it. */
@Serializable
data class SavedSetManifestRow(
    @SerialName("set_id") val setId: Long,
    @SerialName("app_variant_at_capture") val variantAtCapture: String? = null,
    /** When the recording started (epoch ms). */
    @SerialName("recorded_at_ms") val recordedAtMs: Long? = null,
    @SerialName("trimmed_start_ms") val trimmedStartMs: Long? = null,
    @SerialName("trimmed_end_ms") val trimmedEndMs: Long? = null,
    @SerialName("app_analysis_source_at_capture") val analysisSourceAtCapture: String? = null,
    @SerialName("app_counted_reps_at_capture") val countedRepsAtCapture: Int? = null,
    /** PLT-21: plate tracker's rep count when the set was measured from the plate at capture; null otherwise. */
    @SerialName("plate_reps_at_capture") val plateRepsAtCapture: Int? = null
) {
    /** Plate rep count captured for this set, if plate tracking was its source. */
    val plateReps: Int?
        get() = plateRepsAtCapture
            ?: countedRepsAtCapture?.takeIf { analysisSourceAtCapture == SetAnalysisSource.PLATE_TRACKED.name }
}

/**
 * PLT-21 / REP-AI-4 (M_CNT1): the final rep count shown for a set after combining body tracking, the latest stored
 * AI review (false-rep removal + timed-rep guard) and, for plate-measured sets, the plate-count agreement rule.
 */
data class SavedSetShownCountRow(
    val setId: Long,
    val expectedReps: Int,
    val bodyRawReps: Int,
    val bodyAfterAiReps: Int,
    val aiReps: Int?,
    val plateReps: Int?,
    val shownReps: Int,
    val shownSource: String,
    val keptAlthoughNamedFalse: List<Int> = emptyList(),
    val plateStoodAlone: Boolean = false
) {
    val correct: Boolean get() = shownReps == expectedReps
}

/** S2S-1 / FB-9: the set the previous-set rule picks for a set, against the lifter. Null ids mean "none". */
data class SavedSetPreviousSetRow(
    val setId: Long,
    val expectedPreviousSetId: Long?,
    val pickedPreviousSetId: Long?,
    /** Minutes between the start of the picked set and the start of this one; null when none was picked. */
    val minutesBefore: Double?
) {
    val correct: Boolean get() = expectedPreviousSetId == pickedPreviousSetId
}

@Serializable
enum class SavedSetVerdict {
    /** Rep count right, with measured reps (speeds, bar path). */
    CORRECT_MEASURED,

    /** Rep count right, but only as a count: nothing about the reps was measured. */
    CORRECT_COUNT_ONLY,

    /** Rep count wrong (including no reps found at all). */
    WRONG_COUNT,

    /** No confirmed rep count to score against. */
    NOT_SCORED
}

@Serializable
data class SavedSetEvalRow(
    val setId: Long,
    val lift: LiftType,
    val expectedReps: Int?,
    val measuredReps: Int,
    val failedReps: Int,
    val countOnlyReps: Int?,
    val poseFraction: Double,
    val expectedVariant: LiftVariant?,
    /** Variation found from the landmarks alone; only bench press is classified here, null otherwise. */
    val detectedVariant: LiftVariant?,
    val verdict: SavedSetVerdict,
    val variantCorrect: Boolean?,
    val expectedFailedReps: Int? = null,
    /** Whether the number of missed reps logged matches the lifter's; null when the lifter's number is not known. */
    val failedRepsCorrect: Boolean? = null,
    /** FRG-9: share of the set in which the least-seen needed part was seen; null when it could not be computed. */
    val followScore: Double? = null,
    val leastSeenPart: String? = null,
    /** FRG-9: the lifter's median height in the picture as a share of the picture height. */
    val lifterHeightFraction: Double? = null,
    val followBand: String? = null,
    /**
     * SQV-3: squats only. True when the phone, from the landmarks alone, labels a set a box squat that the
     * lifter says was not one; null when the lifter's variation is not known.
     */
    val falseBoxLabel: Boolean? = null,
    /** OPS-4: mean and largest difference (m/s) between the phone's rep speeds and the video reference. */
    val speedMeanAbsErrorMpS: Double? = null,
    val speedMaxAbsErrorMpS: Double? = null,
    val measuredMeanSpeedsMpS: List<Double> = emptyList()
)

@Serializable
data class SavedSetBaseline(
    val datasetVersion: String,
    val verdicts: Map<String, SavedSetVerdict>,
    val variantCorrect: Map<String, Boolean> = emptyMap(),
    val failedRepsCorrect: Map<String, Boolean> = emptyMap(),
    /** SQV-3: squat sets the phone did not wrongly label a box squat. */
    val noFalseBoxLabel: Map<String, Boolean> = emptyMap(),
    /** FB-4 / FB-9: sets filmed with the wrong lift selected, and whether every stored AI review named the lift performed. */
    val aiNamedLiftWhenWrongLiftSelected: Map<String, Boolean> = emptyMap(),
    /** GEM-2 / FB-9: sets whose AI review should compare them with earlier sets, and whether it does. */
    val aiComparedWithEarlierSets: Map<String, Boolean> = emptyMap(),
    /** S2S-1 / FB-9: sets whose previous set the lifter confirmed, and whether the rule picks that set. */
    val previousSetPicked: Map<String, Boolean> = emptyMap(),
    /** PLT-21 / REP-AI-4 (M_CNT1): sets whose combined shown rep count (body + AI review + plate agreement) is right. */
    val shownCountCorrect: Map<String, Boolean> = emptyMap()
)

/** One stored AI review of a set, as kept in the dataset's `reports/set_<id>.json`. */
@Serializable
data class StoredAiReport(
    @SerialName("report_id") val reportId: Long = 0L,
    val model: String = "",
    val mode: String = "",
    /** The review as stored: either the JSON text or the JSON object itself (dataset v1 stored the object). */
    val raw: kotlinx.serialization.json.JsonElement? = null
)

@Serializable
data class StoredAiReportsFile(
    @SerialName("set_id") val setId: Long,
    val reports: List<StoredAiReport> = emptyList()
)

/**
 * FB-9: what the latest stored AI review of a set said, against the lifter. The review watched the stored
 * clip, so its rep count is compared with the reps visible in that clip.
 */
data class SavedSetAiRow(
    val setId: Long,
    val model: String,
    val expectedRepsInClip: Int?,
    val aiReps: Int?,
    val repsCorrect: Boolean?,
    val expectedLift: LiftType,
    val aiLift: LiftType?,
    val liftCorrect: Boolean?,
    /** FB-4: the wrongly selected lift the set was filmed as; null for sets filmed as what they were. */
    val filmedAsLift: LiftType? = null,
    /**
     * FB-4: for a set filmed with the wrong lift selected, whether every stored AI review that named a lift named
     * the lift performed; null for other sets and when no review named a lift.
     */
    val everyReviewNamedLiftPerformed: Boolean? = null,
    /** GEM-2: for a set whose review should compare it with earlier sets, whether the latest review does. */
    val comparedWithEarlierSets: Boolean? = null
)

object SavedSetEval {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    const val EXIT_OK = 0
    const val EXIT_REGRESSION = 1
    const val EXIT_DATASET_MISSING = 2

    fun parseGroundTruth(text: String): SavedSetGroundTruthFile =
        json.decodeFromString(SavedSetGroundTruthFile.serializer(), text)

    fun parseBaseline(text: String): SavedSetBaseline =
        json.decodeFromString(SavedSetBaseline.serializer(), text)

    fun encodeBaseline(baseline: SavedSetBaseline): String =
        json.encodeToString(SavedSetBaseline.serializer(), baseline) + "\n"

    fun evaluateSet(
        truth: SavedSetGroundTruth,
        stream: LandmarkStreamFile,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SavedSetEvalRow {
        val raw = stream.rawFrames()
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = raw,
            liftType = truth.lift,
            profileHeightCm = stream.profileHeightCm,
            thresholds = thresholds
        )
        return evaluateSetFromLocalized(truth, raw, localized, thresholds)
    }

    private fun evaluateSetFromLocalized(
        truth: SavedSetGroundTruth,
        raw: List<com.example.formcoach.core.pose.PoseFrame>,
        localized: LocalizedSetResult,
        thresholds: ThresholdConfig
    ): SavedSetEvalRow {
        val snap = localized.stateMachineSnapshot
        val countOnly = localized.countOnlyReps?.repCount
        val detectedVariant = if (truth.lift == LiftType.BENCH_PRESS) {
            BenchVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = snap.completedReps,
                nearSide = localized.nearSide,
                fallbackVariant = LiftVariant.FLAT_BENCH,
                thresholds = thresholds
            ).detectedVariant
        } else {
            null
        }
        val allReps = snap.completedReps
        val follow = FollowScoreCalculator.compute(
            frames = raw,
            liftType = truth.lift,
            firstRepStartMs = allReps.minOfOrNull { it.phaseTimestamps.repStartMs },
            lastRepEndMs = allReps.maxOfOrNull { it.phaseTimestamps.repEndMs },
            thresholds = thresholds
        )
        val falseBoxLabel = if (truth.lift == LiftType.BACK_SQUAT && truth.variant != null) {
            SquatVariantClassifier.classify(
                frames = localized.smoothedFrames,
                completedReps = snap.completedReps,
                nearSide = localized.nearSide,
                scalePxPerCm = localized.scalePxPerCm,
                fallbackVariant = LiftVariant.HIGH_BAR,
                thresholds = thresholds
            ).isBoxSquatDetected && !truth.variant.isBoxSquat
        } else {
            null
        }
        val measuredSpeeds = snap.completedReps.filter { it.counted && !it.isFailedRep }.map { it.meanConcentricVelocityMpS }
        val speedErrors = truth.videoMeanSpeedsMpS?.let { reference ->
            reference.zip(measuredSpeeds).mapNotNull { (ref, measured) -> ref?.let { kotlin.math.abs(measured - it) } }
        }?.takeIf { it.isNotEmpty() }
        val expected = truth.performedReps
        val verdict = when {
            expected == null -> SavedSetVerdict.NOT_SCORED
            snap.repCount > 0 || countOnly == null ->
                if (snap.repCount == expected) SavedSetVerdict.CORRECT_MEASURED else SavedSetVerdict.WRONG_COUNT
            else ->
                if (countOnly == expected) SavedSetVerdict.CORRECT_COUNT_ONLY else SavedSetVerdict.WRONG_COUNT
        }
        return SavedSetEvalRow(
            setId = truth.setId,
            lift = truth.lift,
            expectedReps = expected,
            measuredReps = snap.repCount,
            failedReps = snap.failedRepCount,
            countOnlyReps = countOnly,
            poseFraction = if (raw.isEmpty()) 0.0 else raw.count { it.numPosesDetected > 0 }.toDouble() / raw.size,
            expectedVariant = truth.variant,
            detectedVariant = detectedVariant,
            verdict = verdict,
            variantCorrect = if (detectedVariant != null && truth.variant != null) detectedVariant == truth.variant else null,
            expectedFailedReps = truth.failedReps,
            failedRepsCorrect = truth.failedReps?.let { snap.failedRepCount == it },
            followScore = follow?.score,
            leastSeenPart = follow?.leastSeenPart,
            lifterHeightFraction = follow?.lifterHeightFraction,
            followBand = follow?.let { FollowScoreCalculator.band(it, thresholds).name },
            falseBoxLabel = falseBoxLabel,
            speedMeanAbsErrorMpS = speedErrors?.average(),
            speedMaxAbsErrorMpS = speedErrors?.maxOrNull(),
            measuredMeanSpeedsMpS = measuredSpeeds
        )
    }

    fun baselineOf(
        datasetVersion: String,
        rows: List<SavedSetEvalRow>,
        aiRows: List<SavedSetAiRow> = emptyList(),
        previousSetRows: List<SavedSetPreviousSetRow> = emptyList(),
        shownCountRows: List<SavedSetShownCountRow> = emptyList()
    ): SavedSetBaseline = SavedSetBaseline(
        datasetVersion = datasetVersion,
        verdicts = rows.associate { it.setId.toString() to it.verdict },
        variantCorrect = rows.mapNotNull { r -> r.variantCorrect?.let { r.setId.toString() to it } }.toMap(),
        failedRepsCorrect = rows.mapNotNull { r -> r.failedRepsCorrect?.let { r.setId.toString() to it } }.toMap(),
        noFalseBoxLabel = rows.mapNotNull { r -> r.falseBoxLabel?.let { r.setId.toString() to !it } }.toMap(),
        aiNamedLiftWhenWrongLiftSelected = aiRows
            .mapNotNull { r -> r.everyReviewNamedLiftPerformed?.let { r.setId.toString() to it } }.toMap(),
        aiComparedWithEarlierSets = aiRows
            .mapNotNull { r -> r.comparedWithEarlierSets?.let { r.setId.toString() to it } }.toMap(),
        previousSetPicked = previousSetRows.associate { it.setId.toString() to it.correct },
        shownCountCorrect = shownCountRows.associate { it.setId.toString() to it.correct }
    )

    private fun rank(verdict: SavedSetVerdict): Int = when (verdict) {
        SavedSetVerdict.CORRECT_MEASURED -> 2
        SavedSetVerdict.CORRECT_COUNT_ONLY -> 1
        SavedSetVerdict.WRONG_COUNT -> 0
        SavedSetVerdict.NOT_SCORED -> 0
    }

    /**
     * A regression is a set that got worse than the baseline: a right count that is now wrong, measured reps
     * that are now only a count, a variation that was right and is now wrong, or missed reps that were logged
     * correctly and no longer are (a movement that was not a rep now shows as a failed rep). On the AI side
     * ([aiRows], FB-9): a set filmed with the wrong lift selected whose stored reviews named the lift performed and
     * no longer all do, or a review that compared the set with earlier ones and no longer does. On the previous-set
     * rule ([previousSetRows], S2S-1): a set for which the rule picked the set the lifter named and no longer does.
     * Sets missing from the baseline (new sets) are never regressions.
     */
    fun regressions(
        baseline: SavedSetBaseline,
        rows: List<SavedSetEvalRow>,
        aiRows: List<SavedSetAiRow> = emptyList(),
        previousSetRows: List<SavedSetPreviousSetRow> = emptyList(),
        shownCountRows: List<SavedSetShownCountRow> = emptyList()
    ): List<String> {
        val found = mutableListOf<String>()
        for (shown in shownCountRows) {
            if (baseline.shownCountCorrect[shown.setId.toString()] == true && !shown.correct) {
                found += "set ${shown.setId}: shown rep count was right, now ${shown.shownReps} " +
                    "(${shown.shownSource}, expected ${shown.expectedReps}; body ${shown.bodyAfterAiReps}, " +
                    "ai ${shown.aiReps ?: "-"}, plate ${shown.plateReps ?: "-"})"
            }
        }
        for (previous in previousSetRows) {
            if (baseline.previousSetPicked[previous.setId.toString()] == true && !previous.correct) {
                found += "set ${previous.setId}: the previous-set rule now picks " +
                    "${previous.pickedPreviousSetId?.let { "set $it" } ?: "no set"} " +
                    "(lifter: ${previous.expectedPreviousSetId?.let { "set $it" } ?: "no set"})"
            }
        }
        for (ai in aiRows) {
            val key = ai.setId.toString()
            if (baseline.aiNamedLiftWhenWrongLiftSelected[key] == true && ai.everyReviewNamedLiftPerformed == false) {
                found += "set ${ai.setId}: filmed as ${ai.filmedAsLift}; an AI review no longer names the lift performed " +
                    "(${ai.expectedLift})"
            }
            if (baseline.aiComparedWithEarlierSets[key] == true && ai.comparedWithEarlierSets == false) {
                found += "set ${ai.setId}: the AI review no longer compares the set with earlier sets"
            }
        }
        for (row in rows) {
            val key = row.setId.toString()
            val before = baseline.verdicts[key]
            if (before != null && rank(row.verdict) < rank(before)) {
                found += "set ${row.setId}: rep count $before -> ${row.verdict} " +
                    "(expected ${row.expectedReps}, measured ${row.measuredReps}, count-only ${row.countOnlyReps})"
            }
            if (baseline.variantCorrect[key] == true && row.variantCorrect == false) {
                found += "set ${row.setId}: variation was right, now ${row.detectedVariant} (expected ${row.expectedVariant})"
            }
            if (baseline.failedRepsCorrect[key] == true && row.failedRepsCorrect == false) {
                found += "set ${row.setId}: missed reps were right, now ${row.failedReps} logged " +
                    "(expected ${row.expectedFailedReps})"
            }
            if (baseline.noFalseBoxLabel[key] == true && row.falseBoxLabel == true) {
                found += "set ${row.setId}: now labelled a box squat by the phone (lifter: ${row.expectedVariant})"
            }
        }
        return found
    }

    fun formatTable(rows: List<SavedSetEvalRow>): String {
        val sb = StringBuilder()
        sb.append(
            String.format(
                Locale.US, "%4s %-15s %8s %8s %6s %8s %9s %5s %-18s %-18s %-9s %6s %-9s %-5s %s%n",
                "set", "lift", "expected", "measured", "failed", "failedOk", "countOnly", "pose", "verdict", "variant", "variantOk",
                "follow", "least", "band", "size"
            )
        )
        for (r in rows) {
            sb.append(
                String.format(
                    Locale.US, "%4d %-15s %8s %8d %6d %8s %9s %5.2f %-18s %-18s %-9s %6s %-9s %-5s %s%n",
                    r.setId, r.lift.name, r.expectedReps?.toString() ?: "-", r.measuredReps, r.failedReps,
                    r.failedRepsCorrect?.toString() ?: "-",
                    r.countOnlyReps?.toString() ?: "-", r.poseFraction, r.verdict.name,
                    r.detectedVariant?.name ?: "-", r.variantCorrect?.toString() ?: "-",
                    r.followScore?.let { String.format(Locale.US, "%.2f", it) } ?: "-",
                    r.leastSeenPart?.lowercase(Locale.US) ?: "-", r.followBand?.lowercase(Locale.US) ?: "-",
                    r.lifterHeightFraction?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
                )
            )
        }
        val scored = rows.filter { it.verdict != SavedSetVerdict.NOT_SCORED }
        val variantScored = rows.filter { it.variantCorrect != null }
        sb.append(
            String.format(
                Locale.US,
                "rep count: %d/%d right (%d measured, %d count-only), %d wrong, %d not scored; variation (bench only): %d/%d right%n",
                scored.count { it.verdict != SavedSetVerdict.WRONG_COUNT }, scored.size,
                scored.count { it.verdict == SavedSetVerdict.CORRECT_MEASURED },
                scored.count { it.verdict == SavedSetVerdict.CORRECT_COUNT_ONLY },
                scored.count { it.verdict == SavedSetVerdict.WRONG_COUNT },
                rows.size - scored.size,
                variantScored.count { it.variantCorrect == true }, variantScored.size
            )
        )
        val boxScored = rows.filter { it.falseBoxLabel != null }
        if (boxScored.isNotEmpty()) {
            sb.append(
                String.format(
                    Locale.US, "box label (squat, phone alone): %d of %d sets wrongly labelled a box squat%s%n",
                    boxScored.count { it.falseBoxLabel == true }, boxScored.size,
                    boxScored.filter { it.falseBoxLabel == true }.joinToString(", ", prefix = " [", postfix = "]") { "set ${it.setId}" }
                        .takeIf { boxScored.any { r -> r.falseBoxLabel == true } } ?: ""
                )
            )
        }
        for (r in rows.filter { it.speedMeanAbsErrorMpS != null }) {
            sb.append(
                String.format(
                    Locale.US, "bar speed vs video, set %d: average difference %.2f m/s, largest %.2f m/s; phone: %s%n",
                    r.setId, r.speedMeanAbsErrorMpS, r.speedMaxAbsErrorMpS,
                    r.measuredMeanSpeedsMpS.joinToString(" ") { String.format(Locale.US, "%.2f", it) }
                )
            )
        }
        val failedScored = rows.filter { it.failedRepsCorrect != null }
        sb.append(
            String.format(
                Locale.US, "missed reps: %d/%d sets right%n",
                failedScored.count { it.failedRepsCorrect == true }, failedScored.size
            )
        )
        return sb.toString()
    }

    fun parseStoredAiReports(text: String): StoredAiReportsFile =
        json.decodeFromString(StoredAiReportsFile.serializer(), text)

    /**
     * FB-9: scores the latest stored AI review of a set (rep count, and the lift when the review named one).
     * Null when the set has no AI review.
     */
    fun evaluateStoredAiAnswers(truth: SavedSetGroundTruth, stored: StoredAiReportsFile): SavedSetAiRow? {
        fun reviewObject(report: StoredAiReport): kotlinx.serialization.json.JsonObject? = when (val raw = report.raw) {
            is kotlinx.serialization.json.JsonObject -> raw
            is kotlinx.serialization.json.JsonPrimitive ->
                if (raw.isString) runCatching { json.parseToJsonElement(raw.content).jsonObject }.getOrNull() else null
            else -> null
        }
        fun liftNamedBy(review: kotlinx.serialization.json.JsonObject): LiftType? =
            runCatching { review["detected_lift"]?.jsonPrimitive?.content }.getOrNull()
                ?.let { GeminiContract.parseDetectedLift(it) }
        val aiReviews = stored.reports.filter { it.mode != "rules_only" && reviewObject(it) != null }
        val latest = aiReviews.maxByOrNull { it.reportId } ?: return null
        val obj = reviewObject(latest) ?: return null
        val aiReps = runCatching { obj["observed_rep_count"]?.jsonPrimitive?.intOrNull }.getOrNull()
        val aiLift = liftNamedBy(obj)
        val expectedReps = truth.repsInStoredClip ?: truth.performedReps
        // FB-4: a review made while the wrong lift was selected is the hard case; one made after the app corrected
        // the lift must still agree. So every stored review that named a lift is held to the lift performed.
        val liftsNamed = if (truth.filmedAsLift != null) aiReviews.mapNotNull { r -> reviewObject(r)?.let(::liftNamedBy) } else emptyList()
        val comparison = runCatching { obj["progress_vs_previous"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        return SavedSetAiRow(
            setId = truth.setId,
            model = latest.model,
            expectedRepsInClip = expectedReps,
            aiReps = aiReps,
            repsCorrect = if (expectedReps != null && aiReps != null) aiReps == expectedReps else null,
            expectedLift = truth.lift,
            aiLift = aiLift,
            liftCorrect = aiLift?.let { it == truth.lift },
            filmedAsLift = truth.filmedAsLift,
            everyReviewNamedLiftPerformed = if (liftsNamed.isEmpty()) null else liftsNamed.all { it == truth.lift },
            comparedWithEarlierSets = if (truth.expectsProgressNote) !comparison.isNullOrBlank() else null
        )
    }

    fun formatAiTable(rows: List<SavedSetAiRow>): String {
        val sb = StringBuilder()
        sb.append(
            "AI review answers stored with the dataset (rep count and lift are reported; on sets filmed with the wrong " +
                "lift selected the lift, and where expected the comparison with earlier sets, are held to the baseline):\n"
        )
        sb.append(
            String.format(
                Locale.US, "%4s %-18s %8s %6s %7s %-15s %-7s %-15s %-9s %s%n",
                "set", "model", "inClip", "aiReps", "repsOk", "aiLift", "liftOk", "filmedAs", "allNamed", "compared"
            )
        )
        for (r in rows) {
            sb.append(
                String.format(
                    Locale.US, "%4d %-18s %8s %6s %7s %-15s %-7s %-15s %-9s %s%n",
                    r.setId, r.model.take(18), r.expectedRepsInClip?.toString() ?: "-", r.aiReps?.toString() ?: "-",
                    r.repsCorrect?.toString() ?: "-", r.aiLift?.name ?: "-", r.liftCorrect?.toString() ?: "-",
                    r.filmedAsLift?.name ?: "-", r.everyReviewNamedLiftPerformed?.toString() ?: "-",
                    r.comparedWithEarlierSets?.toString() ?: "-"
                )
            )
        }
        val wrongLift = rows.filter { it.everyReviewNamedLiftPerformed != null }
        val compared = rows.filter { it.comparedWithEarlierSets != null }
        sb.append(
            String.format(
                Locale.US, "Wrong lift selected: every AI review named the lift performed on %d/%d sets; " +
                    "comparison with earlier sets present on %d/%d sets%n",
                wrongLift.count { it.everyReviewNamedLiftPerformed == true }, wrongLift.size,
                compared.count { it.comparedWithEarlierSets == true }, compared.size
            )
        )
        val repsScored = rows.filter { it.repsCorrect != null }
        val liftScored = rows.filter { it.liftCorrect != null }
        sb.append(
            String.format(
                Locale.US, "AI rep count: %d/%d right; AI lift: %d/%d right; %d sets with an AI review%n",
                repsScored.count { it.repsCorrect == true }, repsScored.size,
                liftScored.count { it.liftCorrect == true }, liftScored.size, rows.size
            )
        )
        return sb.toString()
    }

    /** The dataset's `manifest.jsonl`: one JSON object per line. */
    fun parseManifest(text: String): List<SavedSetManifestRow> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .map { json.decodeFromString(SavedSetManifestRow.serializer(), it) }
            .toList()

    /**
     * S2S-1 / FB-9: applies the previous-set rule ([PreviousSetRule]) to the dataset's sets, by their recording
     * times in the manifest, for every set whose previous set the lifter confirmed (or confirmed to have none).
     *
     * Each set counts as the lift and variation the lifter confirmed, so a set filmed with the wrong lift selected
     * counts as the lift performed, as it does in the app once corrected (FB-4); where the lifter confirmed no
     * variation, the one the app stored at capture is used. Loads are not part of the dataset and are taken as not
     * entered, which the rule treats as the same load. A set without a recording time in the manifest is not checked
     * and is not a candidate.
     */
    fun evaluatePreviousSetPicks(
        truth: SavedSetGroundTruthFile,
        manifest: List<SavedSetManifestRow>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<SavedSetPreviousSetRow> {
        val zone = truth.timeZoneId?.let { ZoneId.of(it) } ?: ZoneId.systemDefault()
        val manifestById = manifest.associateBy { it.setId }
        val recorded = truth.sets.mapNotNull { set ->
            val row = manifestById[set.setId] ?: return@mapNotNull null
            val recordedAtMs = row.recordedAtMs ?: return@mapNotNull null
            RecordedSetRef(
                setId = set.setId,
                lift = set.lift.name,
                variant = set.variant?.name ?: row.variantAtCapture.orEmpty(),
                load = null,
                units = "",
                recordedAtMs = recordedAtMs
            )
        }
        val recordedById = recorded.associateBy { it.setId }
        return truth.sets
            .filter { it.previousSetId != null || it.noPreviousSet }
            .mapNotNull { set ->
                val current = recordedById[set.setId] ?: return@mapNotNull null
                val picked = PreviousSetRule.pick(current, recorded, thresholds, zone)
                SavedSetPreviousSetRow(
                    setId = set.setId,
                    expectedPreviousSetId = if (set.noPreviousSet) null else set.previousSetId,
                    pickedPreviousSetId = picked?.setId,
                    minutesBefore = picked?.let { PreviousSetRule.gapMinutes(it, current) }
                )
            }
    }

    fun formatPreviousSetTable(rows: List<SavedSetPreviousSetRow>): String {
        val sb = StringBuilder()
        sb.append("Previous set picked by the rule, against the lifter (recording times from the manifest; loads taken as not entered):\n")
        sb.append(String.format(Locale.US, "%4s %-9s %-9s %10s %s%n", "set", "lifter", "picked", "minBefore", "ok"))
        for (r in rows) {
            sb.append(
                String.format(
                    Locale.US, "%4d %-9s %-9s %10s %s%n",
                    r.setId, r.expectedPreviousSetId?.toString() ?: "none", r.pickedPreviousSetId?.toString() ?: "none",
                    r.minutesBefore?.let { String.format(Locale.US, "%.1f", it) } ?: "-", r.correct
                )
            )
        }
        sb.append(String.format(Locale.US, "Previous set: %d/%d sets right%n", rows.count { it.correct }, rows.size))
        return sb.toString()
    }

    /**
     * PLT-21 / REP-AI-4 (M_CNT1): scores the rep count the app's combination rules show for a set, using the
     * production [SetLocalizer], [RepCountReconciler] and [PlateCountAgreement] over the set's landmarks, latest
     * stored AI review and captured plate rep count. Null when the set has no confirmed `performedReps`.
     */
    fun evaluateShownCount(
        truth: SavedSetGroundTruth,
        stream: LandmarkStreamFile,
        storedReports: StoredAiReportsFile?,
        manifestRow: SavedSetManifestRow?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SavedSetShownCountRow? {
        if (truth.performedReps == null) return null
        val raw = stream.rawFrames()
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = raw,
            liftType = truth.lift,
            profileHeightCm = stream.profileHeightCm,
            thresholds = thresholds
        )
        return evaluateShownCountFromLocalized(truth, raw, localized, storedReports, manifestRow, thresholds)
    }

    private fun latestAiReportRawJson(storedReports: StoredAiReportsFile?): String? {
        if (storedReports == null) return null
        val aiReviews = storedReports.reports.filter { r ->
            r.mode != "rules_only" && when (val raw = r.raw) {
                is kotlinx.serialization.json.JsonObject -> true
                is kotlinx.serialization.json.JsonPrimitive -> raw.isString && raw.content.trim().startsWith("{")
                else -> false
            }
        }
        val latest = aiReviews.maxByOrNull { it.reportId } ?: return null
        return when (val raw = latest.raw) {
            is kotlinx.serialization.json.JsonObject -> raw.toString()
            is kotlinx.serialization.json.JsonPrimitive -> if (raw.isString) raw.content else null
            else -> null
        }
    }

    private fun evaluateShownCountFromLocalized(
        truth: SavedSetGroundTruth,
        raw: List<com.example.formcoach.core.pose.PoseFrame>,
        localized: LocalizedSetResult,
        storedReports: StoredAiReportsFile?,
        manifestRow: SavedSetManifestRow?,
        thresholds: ThresholdConfig
    ): SavedSetShownCountRow? {
        val expected = truth.performedReps ?: return null
        val snap = localized.stateMachineSnapshot
        val bodyCountOnly = localized.countOnlyReps?.repCount ?: 0
        val bodyRawReps = if (snap.repCount > 0) snap.repCount else bodyCountOnly
        val aiRawJson = latestAiReportRawJson(storedReports)

        val bodyMeasuredAfterAi: Int
        val bodyAfterAiReps: Int
        val aiReps: Int?
        val keptAlthoughNamedFalse: List<Int>
        if (aiRawJson != null) {
            val trimStart = (manifestRow?.trimmedStartMs ?: 0L).coerceAtLeast(0L)
            val lastRawMs = raw.lastOrNull()?.timestampMs ?: 1000L
            val trimEnd = manifestRow?.trimmedEndMs?.takeIf { it > trimStart } ?: maxOf(trimStart + 1000L, lastRawMs)
            val clipDurationMs = (trimEnd - trimStart).coerceAtLeast(1000L)
            val timeMapping = RecordingTimeMapping(
                actualSyncTrimStartMs = trimStart,
                storedClipDurationMs = clipDurationMs,
                restCompressionTable = RestCompressionTable.identity(clipDurationMs)
            )
            val parsed = GeminiContract.validateAndParseReport(aiRawJson, timeMapping)
            val aiFeedback = RepCountReconciler.extractFeedbackFromRawJson(aiRawJson)
            val reconciled = RepCountReconciler.reconcile(
                segmentedReps = snap.completedReps,
                existingCountOnlyReps = bodyCountOnly,
                feedback = aiFeedback,
                thresholds = thresholds,
                aiRepTimesRawMs = parsed.repTimes.map { it.rawStartMs to it.rawEndMs },
                aiTimedRepsRawMs = parsed.usableRepTimes.map { it.rawStartMs to it.rawEndMs }
            )
            bodyMeasuredAfterAi = reconciled.keptMeasuredReps.count { it.counted && !it.isFailedRep }
            bodyAfterAiReps = if (bodyMeasuredAfterAi > 0) bodyMeasuredAfterAi else reconciled.countOnlyReps
            aiReps = aiFeedback?.observedRepCount
            keptAlthoughNamedFalse = reconciled.keptAlthoughNamedFalse
        } else {
            bodyMeasuredAfterAi = snap.repCount
            bodyAfterAiReps = bodyRawReps
            aiReps = null
            keptAlthoughNamedFalse = emptyList()
        }

        val plateReps = manifestRow?.plateReps?.takeIf { it > 0 }
        val shownReps: Int
        val shownSource: String
        val plateStoodAlone: Boolean
        if (plateReps != null) {
            val verdict = PlateCountAgreement.decide(
                plateRepCount = plateReps,
                bodyRepCount = bodyMeasuredAfterAi,
                aiObservedRepCount = aiReps,
                thresholds = thresholds
            )
            if (verdict == PlateCountVerdict.KEEP_BODY_REPS) {
                shownReps = bodyMeasuredAfterAi
                shownSource = "BODY_KEPT"
                plateStoodAlone = true
            } else {
                shownReps = plateReps
                shownSource = "PLATE"
                plateStoodAlone = false
            }
        } else {
            shownReps = bodyAfterAiReps
            shownSource = when {
                bodyMeasuredAfterAi > 0 -> "BODY"
                bodyAfterAiReps > 0 -> "COUNT_ONLY"
                else -> "NONE"
            }
            plateStoodAlone = false
        }
        return SavedSetShownCountRow(
            setId = truth.setId,
            expectedReps = expected,
            bodyRawReps = bodyRawReps,
            bodyAfterAiReps = bodyAfterAiReps,
            aiReps = aiReps,
            plateReps = plateReps,
            shownReps = shownReps,
            shownSource = shownSource,
            keptAlthoughNamedFalse = keptAlthoughNamedFalse,
            plateStoodAlone = plateStoodAlone
        )
    }

    fun formatShownCountTable(rows: List<SavedSetShownCountRow>): String {
        val sb = StringBuilder()
        sb.append("Shown rep count after combining body tracking, stored AI review (REP-AI-4) and plate agreement (PLT-21):\n")
        sb.append(
            String.format(
                Locale.US, "%4s %8s %7s %8s %6s %6s %6s %-10s %5s %s%n",
                "set", "expected", "bodyRaw", "body+AI", "aiReps", "plate", "shown", "source", "ok", "notes"
            )
        )
        for (r in rows) {
            val notes = buildList {
                if (r.keptAlthoughNamedFalse.isNotEmpty()) add("kept=${r.keptAlthoughNamedFalse.joinToString(",")}")
                if (r.plateStoodAlone) add("plate_stood_alone")
            }.joinToString(" ")
            sb.append(
                String.format(
                    Locale.US, "%4d %8d %7d %8d %6s %6s %6d %-10s %5s %s%n",
                    r.setId, r.expectedReps, r.bodyRawReps, r.bodyAfterAiReps,
                    r.aiReps?.toString() ?: "-", r.plateReps?.toString() ?: "-",
                    r.shownReps, r.shownSource, r.correct, notes
                )
            )
        }
        sb.append(
            String.format(
                Locale.US, "Shown rep count: %d/%d sets right (%d kept against false-rep flag, %d plate stood alone)%n",
                rows.count { it.correct }, rows.size,
                rows.count { it.keptAlthoughNamedFalse.isNotEmpty() },
                rows.count { it.plateStoodAlone }
            )
        )
        return sb.toString()
    }

    /**
     * Runs the eval over `<datasetDir>/<datasetVersion>/landmarks/set_<id>.json` for every set in the ground
     * truth file. Returns [EXIT_OK], [EXIT_REGRESSION] or [EXIT_DATASET_MISSING].
     */
    fun run(
        datasetDir: File,
        groundTruthFile: File,
        baselineFile: File,
        writeBaseline: Boolean,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        out: (String) -> Unit
    ): Int {
        val truth = parseGroundTruth(groundTruthFile.readText())
        val landmarksDir = File(File(datasetDir, truth.datasetVersion), "landmarks")
        val missing = truth.sets.filter { !File(landmarksDir, "set_${it.setId}.json").exists() }
        if (missing.isNotEmpty()) {
            out(
                "Saved-set dataset not found: ${missing.size} of ${truth.sets.size} landmark files are missing under " +
                    "${landmarksDir.path}. Run scripts/sync-eval-dataset.sh (see eval/README.md)."
            )
            return EXIT_DATASET_MISSING
        }
        val localizedBySet = truth.sets.associate { set ->
            val stream = LandmarkStreamFile.fromJsonString(File(landmarksDir, "set_${set.setId}.json").readText())
            val raw = stream.rawFrames()
            val localized = SetLocalizer.localizeAndSegment(
                rawFrames = raw,
                liftType = set.lift,
                profileHeightCm = stream.profileHeightCm,
                thresholds = thresholds
            )
            set.setId to (raw to localized)
        }
        val rows = truth.sets.map { set ->
            val (raw, localized) = localizedBySet.getValue(set.setId)
            evaluateSetFromLocalized(set, raw, localized, thresholds)
        }
        out(formatTable(rows))
        // FB-9: the AI side, when the dataset's stored reviews were synced.
        val reportsDir = File(File(datasetDir, truth.datasetVersion), "reports")
        val storedReportsBySet = if (reportsDir.isDirectory) {
            truth.sets.mapNotNull { set ->
                val file = File(reportsDir, "set_${set.setId}.json")
                if (!file.exists()) return@mapNotNull null
                runCatching { set.setId to parseStoredAiReports(file.readText()) }.getOrNull()
            }.toMap()
        } else {
            emptyMap()
        }
        val aiRows = truth.sets.mapNotNull { set ->
            storedReportsBySet[set.setId]?.let { evaluateStoredAiAnswers(set, it) }
        }
        if (aiRows.isNotEmpty()) out(formatAiTable(aiRows))
        // S2S-1: the previous-set rule, when the dataset's manifest (recording times) was synced.
        val manifestFile = File(File(datasetDir, truth.datasetVersion), "manifest.jsonl")
        val manifestRows = if (manifestFile.isFile) parseManifest(manifestFile.readText()) else emptyList()
        val manifestBySet = manifestRows.associateBy { it.setId }
        val previousSetRows = if (manifestRows.isNotEmpty()) {
            evaluatePreviousSetPicks(truth, manifestRows, thresholds)
        } else {
            emptyList()
        }
        if (previousSetRows.isNotEmpty()) out(formatPreviousSetTable(previousSetRows))
        // PLT-21 / REP-AI-4: shown rep count when reports or manifest are synced.
        val shownCountRows = if (storedReportsBySet.isNotEmpty() || manifestBySet.isNotEmpty()) {
            truth.sets.mapNotNull { set ->
                val (raw, localized) = localizedBySet.getValue(set.setId)
                evaluateShownCountFromLocalized(set, raw, localized, storedReportsBySet[set.setId], manifestBySet[set.setId], thresholds)
            }
        } else {
            emptyList()
        }
        if (shownCountRows.isNotEmpty()) out(formatShownCountTable(shownCountRows))
        if (writeBaseline) {
            baselineFile.writeText(
                encodeBaseline(baselineOf(truth.datasetVersion, rows, aiRows, previousSetRows, shownCountRows))
            )
            out("Baseline written to ${baselineFile.path}")
            return EXIT_OK
        }
        if (!baselineFile.exists()) {
            out("No baseline at ${baselineFile.path}; run with -PwriteBaseline to create one.")
            return EXIT_OK
        }
        val baseline = parseBaseline(baselineFile.readText())
        val aiKeysInBaseline = baseline.aiNamedLiftWhenWrongLiftSelected.keys + baseline.aiComparedWithEarlierSets.keys
        val aiKeysScored = aiRows.map { it.setId.toString() }.toSet()
        val unscored = aiKeysInBaseline - aiKeysScored
        if (unscored.isNotEmpty()) {
            out(
                "AI checks not run for sets ${unscored.sorted().joinToString(", ")}: their stored reviews are missing " +
                    "under ${reportsDir.path} (scripts/sync-eval-dataset.sh fetches them)."
            )
        }
        val previousSetUnchecked = baseline.previousSetPicked.keys - previousSetRows.map { it.setId.toString() }.toSet()
        if (previousSetUnchecked.isNotEmpty()) {
            out(
                "Previous-set checks not run for sets ${previousSetUnchecked.sortedBy { it.toLongOrNull() ?: 0L }.joinToString(", ")}: " +
                    "their recording times are missing from ${manifestFile.path} (scripts/sync-eval-dataset.sh fetches it)."
            )
        }
        val shownUnchecked = baseline.shownCountCorrect.keys - shownCountRows.map { it.setId.toString() }.toSet()
        if (shownUnchecked.isNotEmpty()) {
            out(
                "Shown-count checks not run for sets ${shownUnchecked.sortedBy { it.toLongOrNull() ?: 0L }.joinToString(", ")}: " +
                    "reports or manifest are missing (scripts/sync-eval-dataset.sh fetches them)."
            )
        }
        val found = regressions(baseline, rows, aiRows, previousSetRows, shownCountRows)
        if (found.isEmpty()) {
            out("No regressions against the baseline.")
            return EXIT_OK
        }
        out("REGRESSIONS against the baseline:")
        found.forEach { out("  $it") }
        return EXIT_REGRESSION
    }
}
