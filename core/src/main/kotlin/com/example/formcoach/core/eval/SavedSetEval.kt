package com.example.formcoach.core.eval

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.pose.FollowScoreCalculator
import com.example.formcoach.core.state.BenchVariantClassifier
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.state.SquatVariantClassifier
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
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
    val videoMeanSpeedsMpS: List<Double?>? = null
)

@Serializable
data class SavedSetGroundTruthFile(
    val datasetVersion: String,
    val sets: List<SavedSetGroundTruth>
)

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
    val noFalseBoxLabel: Map<String, Boolean> = emptyMap()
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
    val liftCorrect: Boolean?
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

    fun baselineOf(datasetVersion: String, rows: List<SavedSetEvalRow>): SavedSetBaseline = SavedSetBaseline(
        datasetVersion = datasetVersion,
        verdicts = rows.associate { it.setId.toString() to it.verdict },
        variantCorrect = rows.mapNotNull { r -> r.variantCorrect?.let { r.setId.toString() to it } }.toMap(),
        failedRepsCorrect = rows.mapNotNull { r -> r.failedRepsCorrect?.let { r.setId.toString() to it } }.toMap(),
        noFalseBoxLabel = rows.mapNotNull { r -> r.falseBoxLabel?.let { r.setId.toString() to !it } }.toMap()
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
     * correctly and no longer are (a movement that was not a rep now shows as a failed rep). Sets missing from the
     * baseline (new sets) are never regressions.
     */
    fun regressions(baseline: SavedSetBaseline, rows: List<SavedSetEvalRow>): List<String> {
        val found = mutableListOf<String>()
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
        val latest = stored.reports
            .filter { it.mode != "rules_only" && reviewObject(it) != null }
            .maxByOrNull { it.reportId } ?: return null
        val obj = reviewObject(latest) ?: return null
        val aiReps = runCatching { obj["observed_rep_count"]?.jsonPrimitive?.intOrNull }.getOrNull()
        val aiLift = runCatching { obj["detected_lift"]?.jsonPrimitive?.content }.getOrNull()
            ?.let { GeminiContract.parseDetectedLift(it) }
        val expectedReps = truth.repsInStoredClip ?: truth.performedReps
        return SavedSetAiRow(
            setId = truth.setId,
            model = latest.model,
            expectedRepsInClip = expectedReps,
            aiReps = aiReps,
            repsCorrect = if (expectedReps != null && aiReps != null) aiReps == expectedReps else null,
            expectedLift = truth.lift,
            aiLift = aiLift,
            liftCorrect = aiLift?.let { it == truth.lift }
        )
    }

    fun formatAiTable(rows: List<SavedSetAiRow>): String {
        val sb = StringBuilder()
        sb.append("AI review answers stored with the dataset (reported, not gated):\n")
        sb.append(String.format(Locale.US, "%4s %-18s %8s %6s %7s %-15s %s%n", "set", "model", "inClip", "aiReps", "repsOk", "aiLift", "liftOk"))
        for (r in rows) {
            sb.append(
                String.format(
                    Locale.US, "%4d %-18s %8s %6s %7s %-15s %s%n",
                    r.setId, r.model.take(18), r.expectedRepsInClip?.toString() ?: "-", r.aiReps?.toString() ?: "-",
                    r.repsCorrect?.toString() ?: "-", r.aiLift?.name ?: "-", r.liftCorrect?.toString() ?: "-"
                )
            )
        }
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

    /**
     * Runs the eval over `<datasetDir>/<datasetVersion>/landmarks/set_<id>.json` for every set in the ground
     * truth file. Returns [EXIT_OK], [EXIT_REGRESSION] or [EXIT_DATASET_MISSING].
     */
    fun run(
        datasetDir: File,
        groundTruthFile: File,
        baselineFile: File,
        writeBaseline: Boolean,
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
        val rows = truth.sets.map { set ->
            val stream = LandmarkStreamFile.fromJsonString(File(landmarksDir, "set_${set.setId}.json").readText())
            evaluateSet(set, stream)
        }
        out(formatTable(rows))
        // FB-9: the AI side, when the dataset's stored reviews were synced.
        val reportsDir = File(File(datasetDir, truth.datasetVersion), "reports")
        if (reportsDir.isDirectory) {
            val aiRows = truth.sets.mapNotNull { set ->
                val file = File(reportsDir, "set_${set.setId}.json")
                if (!file.exists()) return@mapNotNull null
                runCatching { evaluateStoredAiAnswers(set, parseStoredAiReports(file.readText())) }.getOrNull()
            }
            if (aiRows.isNotEmpty()) out(formatAiTable(aiRows))
        }
        if (writeBaseline) {
            baselineFile.writeText(encodeBaseline(baselineOf(truth.datasetVersion, rows)))
            out("Baseline written to ${baselineFile.path}")
            return EXIT_OK
        }
        if (!baselineFile.exists()) {
            out("No baseline at ${baselineFile.path}; run with -PwriteBaseline to create one.")
            return EXIT_OK
        }
        val found = regressions(parseBaseline(baselineFile.readText()), rows)
        if (found.isEmpty()) {
            out("No regressions against the baseline.")
            return EXIT_OK
        }
        out("REGRESSIONS against the baseline:")
        found.forEach { out("  $it") }
        return EXIT_REGRESSION
    }
}
