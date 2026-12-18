package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.SavedSetBaseline
import com.example.formcoach.core.eval.SavedSetEval
import com.example.formcoach.core.eval.SavedSetEvalRow
import com.example.formcoach.core.eval.SavedSetGroundTruth
import com.example.formcoach.core.eval.SavedSetGroundTruthFile
import com.example.formcoach.core.eval.SavedSetPreviousSetRow
import com.example.formcoach.core.eval.SavedSetVerdict
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEV-12 (saved-set regression eval): scoring against lifter-confirmed rep counts and the baseline gate.
 * Runs on synthetic landmark streams; the real dataset lives outside the repository (OSS-2).
 */
class SavedSetEvalTest {

    private fun stream(lift: LiftType, reps: Int, variant: LiftVariant? = null): LandmarkStreamFile =
        SyntheticLiftGenerator.generateStreamFile(
            if (variant != null) SyntheticSetSpec(liftType = lift, variant = variant, repCount = reps)
            else SyntheticSetSpec(liftType = lift, repCount = reps)
        )

    private fun row(id: Long, verdict: SavedSetVerdict, variantCorrect: Boolean? = null) = SavedSetEvalRow(
        setId = id,
        lift = LiftType.BENCH_PRESS,
        expectedReps = 5,
        measuredReps = 5,
        failedReps = 0,
        countOnlyReps = null,
        poseFraction = 1.0,
        expectedVariant = LiftVariant.FLAT_BENCH,
        detectedVariant = LiftVariant.FLAT_BENCH,
        verdict = verdict,
        variantCorrect = variantCorrect
    )

    @Test
    fun `DEV-12 a set is scored against the confirmed rep count and variation`() {
        val right = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(1L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, performedReps = 4, confirmedByLifter = true),
            stream(LiftType.DEADLIFT, 4)
        )
        assertEquals(4, right.measuredReps)
        assertEquals(SavedSetVerdict.CORRECT_MEASURED, right.verdict)
        assertNull("Only bench press variations are classified from landmarks here", right.variantCorrect)
        assertTrue(right.poseFraction > 0.9)

        val wrong = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(2L, LiftType.DEADLIFT, performedReps = 6, confirmedByLifter = true),
            stream(LiftType.DEADLIFT, 4)
        )
        assertEquals(SavedSetVerdict.WRONG_COUNT, wrong.verdict)

        val unknown = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(3L, LiftType.DEADLIFT, performedReps = null),
            stream(LiftType.DEADLIFT, 4)
        )
        assertEquals(SavedSetVerdict.NOT_SCORED, unknown.verdict)

        val bench = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(4L, LiftType.BENCH_PRESS, LiftVariant.INCLINE_BENCH, performedReps = 3, confirmedByLifter = true),
            stream(LiftType.BENCH_PRESS, 3, LiftVariant.FLAT_BENCH)
        )
        assertEquals(SavedSetVerdict.CORRECT_MEASURED, bench.verdict)
        assertEquals(LiftVariant.FLAT_BENCH, bench.detectedVariant)
        assertEquals("A flat set labelled incline by the lifter is a variation miss", false, bench.variantCorrect)
    }

    @Test
    fun `DEV-12 missed reps are scored against the lifter and a new false failed rep is a regression`() {
        val failedStream = SyntheticLiftGenerator.generateStreamFile(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 3, failedRepNumbers = setOf(2))
        )
        // The lifter says no rep was missed; the stream holds a pull that stalled, so one is logged.
        val wrong = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(1L, LiftType.DEADLIFT, performedReps = 2, failedReps = 0, confirmedByLifter = true),
            failedStream
        )
        assertEquals(1, wrong.failedReps)
        assertEquals(0, wrong.expectedFailedReps)
        assertEquals(false, wrong.failedRepsCorrect)
        assertEquals("The rep count itself is still right", SavedSetVerdict.CORRECT_MEASURED, wrong.verdict)

        val right = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(2L, LiftType.DEADLIFT, performedReps = 2, failedReps = 1, confirmedByLifter = true),
            failedStream
        )
        assertEquals(true, right.failedRepsCorrect)

        val unknown = SavedSetEval.evaluateSet(
            SavedSetGroundTruth(3L, LiftType.DEADLIFT, performedReps = 2, confirmedByLifter = true),
            failedStream
        )
        assertNull(unknown.failedRepsCorrect)

        val baseline = SavedSetEval.baselineOf("v2", listOf(right, wrong.copy(setId = 4L, failedRepsCorrect = true), unknown))
        assertEquals(mapOf("2" to true, "4" to true), baseline.failedRepsCorrect)
        val found = SavedSetEval.regressions(baseline, listOf(right, wrong.copy(setId = 4L), unknown))
        assertEquals(1, found.size)
        assertTrue(found.single(), found.single().startsWith("set 4: missed reps were right, now 1 logged (expected 0)"))
        // A set that was already wrong on missed reps, or was never scored, is not a regression.
        assertTrue(SavedSetEval.regressions(SavedSetEval.baselineOf("v2", listOf(wrong, unknown)), listOf(wrong, unknown)).isEmpty())
        assertTrue(SavedSetEval.formatTable(listOf(right, wrong, unknown)).contains("missed reps: 1/2 sets right"))
    }

    @Test
    fun `FB-9 the latest stored AI review is scored against the reps in the clip and the lift`() {
        val stored = SavedSetEval.parseStoredAiReports(
            """
            {"set_id": 42, "reports": [
              {"report_id": 130, "model": "rules-only", "mode": "rules_only", "created_at_ms": 1, "summary": "x", "raw": "{}"},
              {"report_id": 140, "model": "model-a", "mode": "deep", "created_at_ms": 2, "summary": "x", "raw": "{\"summary\":\"s\",\"observed_rep_count\":7}"},
              {"report_id": 156, "model": "model-b", "mode": "deep", "created_at_ms": 3, "summary": "x", "raw": "{\"summary\":\"s\",\"observed_rep_count\":5,\"detected_lift\":\"DEADLIFT\"}"},
              {"report_id": 160, "model": "rules-only", "mode": "rules_only", "created_at_ms": 4, "summary": "x", "raw": "{}"}
            ]}
            """.trimIndent()
        )
        // 7 reps were done, 5 are in the stored clip: the review is right when it says 5.
        val truth = SavedSetGroundTruth(42L, LiftType.DEADLIFT, performedReps = 7, repsInStoredClip = 5, confirmedByLifter = true)
        val row = SavedSetEval.evaluateStoredAiAnswers(truth, stored)!!
        assertEquals("model-b", row.model)
        assertEquals(5, row.aiReps)
        assertEquals(true, row.repsCorrect)
        assertEquals(LiftType.DEADLIFT, row.aiLift)
        assertEquals(true, row.liftCorrect)

        // Filmed as a squat in the app but a deadlift in truth: the review naming a squat is a lift miss.
        val squatSeen = SavedSetEval.evaluateStoredAiAnswers(
            truth,
            SavedSetEval.parseStoredAiReports("""{"set_id":42,"reports":[{"report_id":1,"model":"m","mode":"deep","raw":"{\"observed_rep_count\":6,\"detected_lift\":\"BACK_SQUAT\"}"}]}""")
        )!!
        assertEquals(false, squatSeen.repsCorrect)
        assertEquals(false, squatSeen.liftCorrect)

        // Older reviews say nothing about the lift, and a set with no AI review has no row.
        val noLift = SavedSetEval.evaluateStoredAiAnswers(
            truth,
            SavedSetEval.parseStoredAiReports("""{"set_id":42,"reports":[{"report_id":1,"model":"m","mode":"deep","raw":"{\"observed_rep_count\":5}"}]}""")
        )!!
        assertNull(noLift.liftCorrect)
        assertNull(
            SavedSetEval.evaluateStoredAiAnswers(
                truth,
                SavedSetEval.parseStoredAiReports("""{"set_id":42,"reports":[{"report_id":1,"model":"rules-only","mode":"rules_only","raw":"{}"}]}""")
            )
        )
        // Dataset v1 stored the review as a JSON object rather than as text.
        val objectForm = SavedSetEval.evaluateStoredAiAnswers(
            truth,
            SavedSetEval.parseStoredAiReports("""{"set_id":42,"reports":[{"report_id":1,"model":"m","mode":"deep","raw":{"summary":"s","observed_rep_count":5}}]}""")
        )!!
        assertEquals(5, objectForm.aiReps)
        assertEquals(true, objectForm.repsCorrect)
        val table = SavedSetEval.formatAiTable(listOf(row, squatSeen, noLift))
        assertTrue(table, table.contains("AI rep count: 2/3 right; AI lift: 1/2 right; 3 sets with an AI review"))
    }

    @Test
    fun `DEV-12 only sets that got worse than the baseline are regressions`() {
        val baseline = SavedSetBaseline(
            datasetVersion = "v1",
            verdicts = mapOf(
                "1" to SavedSetVerdict.CORRECT_MEASURED,
                "2" to SavedSetVerdict.CORRECT_MEASURED,
                "3" to SavedSetVerdict.WRONG_COUNT,
                "4" to SavedSetVerdict.CORRECT_COUNT_ONLY,
                "5" to SavedSetVerdict.CORRECT_MEASURED
            ),
            variantCorrect = mapOf("5" to true)
        )
        val rows = listOf(
            row(1L, SavedSetVerdict.CORRECT_MEASURED),
            row(2L, SavedSetVerdict.CORRECT_COUNT_ONLY), // lost its measurements
            row(3L, SavedSetVerdict.CORRECT_MEASURED), // improved
            row(4L, SavedSetVerdict.WRONG_COUNT), // count now wrong
            row(5L, SavedSetVerdict.CORRECT_MEASURED, variantCorrect = false), // variation now wrong
            row(6L, SavedSetVerdict.WRONG_COUNT) // new set, not in the baseline
        )
        val found = SavedSetEval.regressions(baseline, rows)
        assertEquals(3, found.size)
        assertTrue(found.any { it.startsWith("set 2:") })
        assertTrue(found.any { it.startsWith("set 4:") })
        assertTrue(found.any { it.startsWith("set 5:") && it.contains("variation") })
        assertTrue(SavedSetEval.regressions(baseline, rows.filter { it.setId in listOf(1L, 3L, 6L) }).isEmpty())

        val roundTrip = SavedSetEval.parseBaseline(SavedSetEval.encodeBaseline(SavedSetEval.baselineOf("v1", rows)))
        assertEquals(SavedSetVerdict.CORRECT_COUNT_ONLY, roundTrip.verdicts["2"])
        assertEquals(false, roundTrip.variantCorrect["5"])
        assertFalse(roundTrip.variantCorrect.containsKey("1"))
    }

    @Test
    fun `DEV-12 the runner reports a missing dataset, writes a baseline and fails on a regression`() {
        val root = Files.createTempDirectory("saved-set-eval").toFile()
        try {
            val dataset = File(root, "dataset")
            val truthFile = File(root, "ground_truth.json")
            val baselineFile = File(root, "baseline.json")
            fun writeTruth(reps: Int) = truthFile.writeText(
                """{"datasetVersion":"v9","sets":[{"setId":7,"lift":"DEADLIFT","variant":"CONVENTIONAL","performedReps":$reps,"confirmedByLifter":true}]}"""
            )
            writeTruth(3)
            val lines = mutableListOf<String>()

            // No dataset on disk: the repository must still build and the task must say what to do (OSS-1/OSS-2).
            assertEquals(SavedSetEval.EXIT_DATASET_MISSING, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.last().contains("sync-eval-dataset.sh"))

            val landmarks = File(File(dataset, "v9"), "landmarks").apply { mkdirs() }
            File(landmarks, "set_7.json").writeText(LandmarkStreamFile.toJsonString(stream(LiftType.DEADLIFT, 3)))

            // No baseline yet: prints the table and passes.
            lines.clear()
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.first().contains("CORRECT_MEASURED"))
            assertTrue(lines.first().contains("rep count: 1/1 right"))
            assertFalse(baselineFile.exists())

            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, true) { lines += it })
            assertTrue(baselineFile.exists())

            lines.clear()
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.last().contains("No regressions"))

            // The same recording now scores wrong (stand-in for a code change that breaks counting).
            writeTruth(5)
            lines.clear()
            assertEquals(SavedSetEval.EXIT_REGRESSION, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.any { it.contains("set 7:") })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun storedReviews(setId: Long, vararg reviews: Pair<Long, String>): String =
        """{"set_id": $setId, "reports": [""" + reviews.joinToString(",") { (id, raw) ->
            """{"report_id": $id, "model": "model-a", "mode": "deep", "created_at_ms": $id, "summary": "x", "raw": ${kotlinx.serialization.json.JsonPrimitive(raw)}}"""
        } + "]}"

    @Test
    fun `FB-4 FB-9 on a set filmed with the wrong lift selected every stored AI review must name the lift performed`() {
        // The Nov 30 9:18 PM case: Bench Press was selected, the lifter squatted. Two reviews were made while the
        // set was still tagged as a bench press and one after the app corrected it.
        val truth = SavedSetEval.parseGroundTruth(
            """{"datasetVersion":"v5","sets":[{"setId":98,"lift":"BACK_SQUAT","variant":"HIGH_BAR","performedReps":4,
               "confirmedByLifter":true,"filmedAsLift":"BENCH_PRESS"}]}"""
        ).sets.single()
        assertEquals(LiftType.BENCH_PRESS, truth.filmedAsLift)
        val allRight = SavedSetEval.evaluateStoredAiAnswers(
            truth,
            SavedSetEval.parseStoredAiReports(
                storedReviews(
                    98L,
                    237L to """{"summary":"s","observed_rep_count":4,"detected_lift":"BACK_SQUAT"}""",
                    238L to """{"summary":"s","observed_rep_count":4,"detected_lift":"BACK_SQUAT"}""",
                    240L to """{"summary":"s","observed_rep_count":4,"detected_lift":"BACK_SQUAT"}"""
                )
            )
        )!!
        assertEquals(LiftType.BENCH_PRESS, allRight.filmedAsLift)
        assertEquals(true, allRight.everyReviewNamedLiftPerformed)
        assertEquals(true, allRight.liftCorrect)
        assertNull(allRight.comparedWithEarlierSets)

        // One earlier review went along with the selected lift: the latest review is right, the set is not.
        val oneWentAlong = SavedSetEval.evaluateStoredAiAnswers(
            truth,
            SavedSetEval.parseStoredAiReports(
                storedReviews(
                    98L,
                    237L to """{"summary":"s","observed_rep_count":0,"detected_lift":"BENCH_PRESS"}""",
                    240L to """{"summary":"s","observed_rep_count":4,"detected_lift":"BACK_SQUAT"}"""
                )
            )
        )!!
        assertEquals(true, oneWentAlong.liftCorrect)
        assertEquals(false, oneWentAlong.everyReviewNamedLiftPerformed)

        // No review named a lift: nothing to score. A set filmed as what it was: not scored either.
        val silent = SavedSetEval.evaluateStoredAiAnswers(
            truth, SavedSetEval.parseStoredAiReports(storedReviews(98L, 240L to """{"summary":"s","observed_rep_count":4}"""))
        )!!
        assertNull(silent.everyReviewNamedLiftPerformed)
        val ordinary = SavedSetEval.evaluateStoredAiAnswers(
            truth.copy(filmedAsLift = null),
            SavedSetEval.parseStoredAiReports(storedReviews(98L, 237L to """{"summary":"s","detected_lift":"BENCH_PRESS"}"""))
        )!!
        assertNull(ordinary.everyReviewNamedLiftPerformed)
        assertEquals(false, ordinary.liftCorrect)

        // The baseline records it, and breaking it later is a regression; a set that was already failing is not.
        val baseline = SavedSetEval.baselineOf("v5", emptyList(), listOf(allRight))
        assertEquals(mapOf("98" to true), baseline.aiNamedLiftWhenWrongLiftSelected)
        assertTrue(baseline.aiComparedWithEarlierSets.isEmpty())
        assertTrue(SavedSetEval.regressions(baseline, emptyList(), listOf(allRight)).isEmpty())
        val found = SavedSetEval.regressions(baseline, emptyList(), listOf(oneWentAlong))
        assertEquals(1, found.size)
        assertTrue(found.single(), found.single().contains("set 98") && found.single().contains("BENCH_PRESS") && found.single().contains("BACK_SQUAT"))
        val failingBaseline = SavedSetEval.baselineOf("v5", emptyList(), listOf(oneWentAlong))
        assertEquals(mapOf("98" to false), failingBaseline.aiNamedLiftWhenWrongLiftSelected)
        assertTrue(SavedSetEval.regressions(failingBaseline, emptyList(), listOf(oneWentAlong)).isEmpty())
        // The new maps survive a round trip, and an older baseline without them still parses.
        assertEquals(baseline, SavedSetEval.parseBaseline(SavedSetEval.encodeBaseline(baseline)))
        assertTrue(SavedSetEval.parseBaseline("""{"datasetVersion":"v4","verdicts":{}}""").aiNamedLiftWhenWrongLiftSelected.isEmpty())
        val table = SavedSetEval.formatAiTable(listOf(allRight))
        assertTrue(table, table.contains("BENCH_PRESS") && table.contains("every AI review named the lift performed on 1/1 sets"))
    }

    @Test
    fun `GEM-2 FB-9 a review that should compare the set with earlier ones is held to it`() {
        // The Nov 28 8:18 PM deadlift: the review said how the set compared with the sets before it.
        val truth = SavedSetGroundTruth(
            81L, LiftType.DEADLIFT, performedReps = 6, confirmedByLifter = true, expectsProgressNote = true
        )
        val compares = SavedSetEval.evaluateStoredAiAnswers(
            truth,
            SavedSetEval.parseStoredAiReports(
                storedReviews(
                    81L,
                    217L to """{"summary":"s","observed_rep_count":6,"progress_vs_previous":"Clear improvement: early hip rise dropped to a minor blip on rep 2."}"""
                )
            )
        )!!
        assertEquals(true, compares.comparedWithEarlierSets)
        assertNull(compares.everyReviewNamedLiftPerformed)
        val blank = SavedSetEval.evaluateStoredAiAnswers(
            truth, SavedSetEval.parseStoredAiReports(storedReviews(81L, 217L to """{"summary":"s","progress_vs_previous":"  "}"""))
        )!!
        assertEquals(false, blank.comparedWithEarlierSets)
        val absent = SavedSetEval.evaluateStoredAiAnswers(
            truth, SavedSetEval.parseStoredAiReports(storedReviews(81L, 217L to """{"summary":"s","progress_vs_previous":null}"""))
        )!!
        assertEquals(false, absent.comparedWithEarlierSets)
        // A set that is not marked is not scored, whatever its review says.
        assertNull(
            SavedSetEval.evaluateStoredAiAnswers(
                truth.copy(expectsProgressNote = false),
                SavedSetEval.parseStoredAiReports(storedReviews(81L, 217L to """{"summary":"s","progress_vs_previous":"Better."}"""))
            )!!.comparedWithEarlierSets
        )

        val baseline = SavedSetEval.baselineOf("v5", emptyList(), listOf(compares))
        assertEquals(mapOf("81" to true), baseline.aiComparedWithEarlierSets)
        assertTrue(SavedSetEval.regressions(baseline, emptyList(), listOf(compares)).isEmpty())
        val found = SavedSetEval.regressions(baseline, emptyList(), listOf(blank))
        assertEquals(1, found.size)
        assertTrue(found.single(), found.single().contains("set 81") && found.single().contains("earlier sets"))
        assertTrue(SavedSetEval.formatAiTable(listOf(compares)).contains("comparison with earlier sets present on 1/1 sets"))
    }

    @Test
    fun `DEV-12 FB-9 the runner holds stored AI reviews to the baseline and says when they were not synced`() {
        val root = Files.createTempDirectory("saved-set-eval-ai").toFile()
        try {
            val dataset = File(root, "dataset")
            val truthFile = File(root, "ground_truth.json")
            val baselineFile = File(root, "baseline.json")
            truthFile.writeText(
                """{"datasetVersion":"v9","sets":[{"setId":7,"lift":"DEADLIFT","variant":"CONVENTIONAL","performedReps":3,
                   "confirmedByLifter":true,"filmedAsLift":"BACK_SQUAT","expectsProgressNote":true}]}"""
            )
            val landmarks = File(File(dataset, "v9"), "landmarks").apply { mkdirs() }
            File(landmarks, "set_7.json").writeText(LandmarkStreamFile.toJsonString(stream(LiftType.DEADLIFT, 3)))
            val reports = File(File(dataset, "v9"), "reports").apply { mkdirs() }
            val reportFile = File(reports, "set_7.json")
            fun writeReview(lift: String, comparison: String) = reportFile.writeText(
                storedReviews(7L, 300L to """{"summary":"s","observed_rep_count":3,"detected_lift":"$lift","progress_vs_previous":"$comparison"}""")
            )
            val lines = mutableListOf<String>()

            writeReview("DEADLIFT", "Hips rose with the chest this time.")
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, true) { lines += it })
            val written = SavedSetEval.parseBaseline(baselineFile.readText())
            assertEquals(mapOf("7" to true), written.aiNamedLiftWhenWrongLiftSelected)
            assertEquals(mapOf("7" to true), written.aiComparedWithEarlierSets)

            lines.clear()
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.last().contains("No regressions"))

            // A review that goes along with the wrongly selected lift and drops the comparison: two regressions.
            writeReview("BACK_SQUAT", "")
            lines.clear()
            assertEquals(SavedSetEval.EXIT_REGRESSION, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertEquals(2, lines.count { it.contains("set 7:") })

            // Reviews not on disk (landmarks-only sync of an older script): the run says so instead of passing silently.
            reportFile.delete()
            lines.clear()
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.any { it.contains("AI checks not run for sets 7") })
        } finally {
            root.deleteRecursively()
        }
    }

    private val pacific = "America/Los_Angeles"

    /** Epoch ms of a Pacific local time in November 2026. */
    private fun nov(day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, ZoneId.of(pacific)).toInstant().toEpochMilli()

    private fun manifestLine(setId: Long, recordedAtMs: Long?, variant: String = "CONVENTIONAL"): String =
        """{"set_id": $setId, "lift": "X", "app_variant_at_capture": "$variant", "video": "videos/set_$setId.mp4"""" +
            (recordedAtMs?.let { """, "recorded_at_ms": $it""" } ?: "") + "}"

    @Test
    fun `S2S-1 FB-9 the previous-set rule is held to the sets the lifter named, by the recording times in the manifest`() {
        // As in the dataset: two deadlifts 12 minutes apart on Nov 28; two squats 11 minutes apart on Nov 30, the
        // second filmed with Bench Press selected.
        val truth = SavedSetGroundTruthFile(
            datasetVersion = "v5",
            timeZoneId = pacific,
            sets = listOf(
                SavedSetGroundTruth(80L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL),
                SavedSetGroundTruth(81L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, previousSetId = 80L),
                SavedSetGroundTruth(97L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, noPreviousSet = true),
                SavedSetGroundTruth(98L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, filmedAsLift = LiftType.BENCH_PRESS, previousSetId = 97L)
            )
        )
        val manifest = SavedSetEval.parseManifest(
            listOf(
                manifestLine(80L, nov(28, 20, 6)),
                manifestLine(81L, nov(28, 20, 18)),
                "",
                manifestLine(97L, nov(30, 21, 7), "HIGH_BAR"),
                manifestLine(98L, nov(30, 21, 18), "HIGH_BAR")
            ).joinToString("\n")
        )
        assertEquals(4, manifest.size)
        assertEquals(nov(28, 20, 6), manifest.first().recordedAtMs)

        val rows = SavedSetEval.evaluatePreviousSetPicks(truth, manifest)
        // Set 80 has no expectation from the lifter, so it is not a row; it is still a candidate.
        assertEquals(listOf(81L, 97L, 98L), rows.map { it.setId })
        assertEquals(listOf<Long?>(80L, null, 97L), rows.map { it.pickedPreviousSetId })
        assertTrue(rows.all { it.correct })
        assertEquals(12.0, rows[0].minutesBefore!!, 1e-9)
        assertNull(rows[1].minutesBefore)
        // The wrongly selected lift does not matter: set 98 counts as the squat it was.
        assertEquals(11.0, rows[2].minutesBefore!!, 1e-9)
        val table = SavedSetEval.formatPreviousSetTable(rows)
        assertTrue(table, table.contains("Previous set: 3/3 sets right"))
        assertTrue(table, table.contains("none"))

        // The limit is the threshold: at 10 minutes neither pair qualifies, and the two named sets are wrong.
        val tenMinutes = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("gemPreviousSetMaxGapMin" to 10.0))
        val strict = SavedSetEval.evaluatePreviousSetPicks(truth, manifest, tenMinutes)
        assertEquals(listOf(false, true, false), strict.map { it.correct })
        assertEquals(listOf<Long?>(null, null, null), strict.map { it.pickedPreviousSetId })

        // The baseline holds the rule to it: a pick that was right and is no longer right is a regression.
        val baseline = SavedSetEval.baselineOf("v5", emptyList(), emptyList(), rows)
        assertEquals(mapOf("81" to true, "97" to true, "98" to true), baseline.previousSetPicked)
        assertTrue(SavedSetEval.regressions(baseline, emptyList(), emptyList(), rows).isEmpty())
        val found = SavedSetEval.regressions(baseline, emptyList(), emptyList(), strict)
        assertEquals(2, found.size)
        assertTrue(found[0], found[0].contains("set 81") && found[0].contains("no set") && found[0].contains("lifter: set 80"))
        assertTrue(found[1], found[1].contains("set 98") && found[1].contains("lifter: set 97"))
        // A set that was wrong in the baseline, or is new, is not a regression.
        val wrongBefore = SavedSetBaseline("v5", emptyMap(), previousSetPicked = mapOf("81" to false))
        assertTrue(SavedSetEval.regressions(wrongBefore, emptyList(), emptyList(), strict).isEmpty())
        // A set expected to have none that now gets one is named too.
        val pickedOne = SavedSetPreviousSetRow(97L, expectedPreviousSetId = null, pickedPreviousSetId = 22L, minutesBefore = 5.0)
        assertFalse(pickedOne.correct)
        val message = SavedSetEval.regressions(baseline, emptyList(), emptyList(), listOf(pickedOne)).single()
        assertTrue(message, message.contains("set 97") && message.contains("now picks set 22") && message.contains("lifter: no set"))
    }

    @Test
    fun `S2S-1 FB-9 the eval judges the day in the recording time zone and uses the stored variation where the lifter gave none`() {
        // 3:50 PM and 4:10 PM Pacific are one day there and two days in UTC (11:50 PM and 12:10 AM).
        val sets = listOf(
            SavedSetGroundTruth(1L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL),
            SavedSetGroundTruth(2L, LiftType.DEADLIFT, LiftVariant.CONVENTIONAL, previousSetId = 1L)
        )
        val manifest = SavedSetEval.parseManifest(manifestLine(1L, nov(28, 15, 50)) + "\n" + manifestLine(2L, nov(28, 16, 10)))
        assertEquals(1L, SavedSetEval.evaluatePreviousSetPicks(SavedSetGroundTruthFile("v5", sets, pacific), manifest).single().pickedPreviousSetId)
        assertNull(SavedSetEval.evaluatePreviousSetPicks(SavedSetGroundTruthFile("v5", sets, "UTC"), manifest).single().pickedPreviousSetId)

        // No variation confirmed by the lifter: the one the app stored at capture decides.
        val unconfirmed = listOf(
            SavedSetGroundTruth(1L, LiftType.DEADLIFT),
            SavedSetGroundTruth(2L, LiftType.DEADLIFT, previousSetId = 1L),
            SavedSetGroundTruth(3L, LiftType.DEADLIFT, noPreviousSet = true)
        )
        val mixed = SavedSetEval.parseManifest(
            listOf(
                manifestLine(1L, nov(28, 20, 0)), manifestLine(2L, nov(28, 20, 8)), manifestLine(3L, nov(28, 20, 15), "SUMO")
            ).joinToString("\n")
        )
        val picks = SavedSetEval.evaluatePreviousSetPicks(SavedSetGroundTruthFile("v5", unconfirmed, pacific), mixed)
        assertEquals(listOf<Long?>(1L, null), picks.map { it.pickedPreviousSetId })
        assertTrue(picks.all { it.correct })

        // A set with no recording time in the manifest is neither checked nor a candidate.
        val noTime = SavedSetEval.parseManifest(manifestLine(1L, null) + "\n" + manifestLine(2L, nov(28, 20, 8)))
        val withoutCandidate = SavedSetEval.evaluatePreviousSetPicks(SavedSetGroundTruthFile("v5", sets, pacific), noTime)
        assertNull(withoutCandidate.single().pickedPreviousSetId)
        val noTimeForChecked = SavedSetEval.parseManifest(manifestLine(1L, nov(28, 20, 0)) + "\n" + manifestLine(2L, null))
        assertTrue(SavedSetEval.evaluatePreviousSetPicks(SavedSetGroundTruthFile("v5", sets, pacific), noTimeForChecked).isEmpty())
        assertTrue(SavedSetEval.evaluatePreviousSetPicks(SavedSetGroundTruthFile("v5", sets, pacific), emptyList()).isEmpty())
    }

    @Test
    fun `DEV-12 S2S-1 the runner holds the previous-set rule to the baseline and says when the manifest was not synced`() {
        val root = Files.createTempDirectory("saved-set-eval-previous").toFile()
        try {
            val dataset = File(root, "dataset")
            val truthFile = File(root, "ground_truth.json")
            val baselineFile = File(root, "baseline.json")
            truthFile.writeText(
                """{"datasetVersion":"v9","timeZoneId":"$pacific","sets":[
                   {"setId":6,"lift":"DEADLIFT","variant":"CONVENTIONAL","performedReps":3,"confirmedByLifter":true,"noPreviousSet":true},
                   {"setId":7,"lift":"DEADLIFT","variant":"CONVENTIONAL","performedReps":3,"confirmedByLifter":true,"previousSetId":6}]}"""
            )
            val versionDir = File(dataset, "v9")
            val landmarks = File(versionDir, "landmarks").apply { mkdirs() }
            File(landmarks, "set_6.json").writeText(LandmarkStreamFile.toJsonString(stream(LiftType.DEADLIFT, 3)))
            File(landmarks, "set_7.json").writeText(LandmarkStreamFile.toJsonString(stream(LiftType.DEADLIFT, 3)))
            val manifestFile = File(versionDir, "manifest.jsonl")
            fun writeManifest(secondSetAtMs: Long) =
                manifestFile.writeText(manifestLine(6L, nov(28, 20, 6)) + "\n" + manifestLine(7L, secondSetAtMs) + "\n")
            val lines = mutableListOf<String>()

            writeManifest(nov(28, 20, 18))
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, true) { lines += it })
            assertTrue(lines.any { it.contains("Previous set: 2/2 sets right") })
            assertEquals(mapOf("6" to true, "7" to true), SavedSetEval.parseBaseline(baselineFile.readText()).previousSetPicked)

            lines.clear()
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.last().contains("No regressions"))

            // The same sets 40 minutes apart: over the limit, so the rule no longer picks the set the lifter named.
            writeManifest(nov(28, 20, 46))
            lines.clear()
            assertEquals(SavedSetEval.EXIT_REGRESSION, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertEquals(1, lines.count { it.contains("set 7: the previous-set rule now picks no set (lifter: set 6)") })

            // No manifest on disk: the run says the check was not made instead of passing silently.
            manifestFile.delete()
            lines.clear()
            assertEquals(SavedSetEval.EXIT_OK, SavedSetEval.run(dataset, truthFile, baselineFile, false) { lines += it })
            assertTrue(lines.any { it.contains("Previous-set checks not run for sets 6, 7") })
            assertFalse(lines.any { it.contains("Previous set:") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `PLT-21 REP-AI-4 evaluateShownCount scores the combined rep count with switches on vs off and catches regressions`() {
        val squat4 = stream(LiftType.BACK_SQUAT, 4)
        val localized4 = com.example.formcoach.core.state.SetLocalizer.localizeAndSegment(
            rawFrames = squat4.rawFrames(),
            liftType = LiftType.BACK_SQUAT,
            profileHeightCm = squat4.profileHeightCm
        )
        val reps4 = localized4.stateMachineSnapshot.completedReps
        assertEquals(4, reps4.size)
        val repTimesJson = reps4.joinToString(",") { r ->
            """{"start_s":${r.phaseTimestamps.repStartMs / 1000.0},"end_s":${r.phaseTimestamps.repEndMs / 1000.0}}"""
        }

        // 1. PLT-21: plate counted 3, body and AI both counted 4 -> shown is 4 (BODY_KEPT) with switch on, 3 (PLATE) with switch off.
        val reportShell = """"summary":"Solid set.","overall_quality":"clean","issues":[],"positives":[],"next_set_focus":"Keep steady.","safety_flag":false"""
        val truth = SavedSetGroundTruth(139L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, performedReps = 4, confirmedByLifter = true)
        val aiAgreed4 = SavedSetEval.parseStoredAiReports(
            """{"set_id":139,"reports":[{"report_id":1,"model":"m","mode":"deep","raw":{$reportShell,"observed_rep_count":4,"rep_times":[$repTimesJson]}}]}"""
        )
        val manifestPlate3 = SavedSetEval.parseManifest(
            """{"set_id":139,"app_analysis_source_at_capture":"PLATE_TRACKED","app_counted_reps_at_capture":3}"""
        ).single()
        val kept = SavedSetEval.evaluateShownCount(truth, squat4, aiAgreed4, manifestPlate3)!!
        assertEquals(4, kept.shownReps)
        assertEquals("BODY_KEPT", kept.shownSource)
        assertTrue(kept.plateStoodAlone)
        assertTrue(kept.correct)

        val pltOff = ThresholdConfig.DEFAULTS.withOverride("pltCountNeedsSecondCounter", 0.0)
        val plateTaken = SavedSetEval.evaluateShownCount(truth, squat4, aiAgreed4, manifestPlate3, pltOff)!!
        assertEquals(3, plateTaken.shownReps)
        assertEquals("PLATE", plateTaken.shownSource)
        assertFalse(plateTaken.plateStoodAlone)
        assertFalse(plateTaken.correct)

        // 2. REP-AI-4: AI said 3 and called rep 2 false, yet timed rep 2 -> rep 2 kept (4) with switch on, dropped (3) with switch off.
        val rep2Times = listOf(reps4[0], reps4[1], reps4[3]).joinToString(",") { r ->
            """{"start_s":${r.phaseTimestamps.repStartMs / 1000.0},"end_s":${r.phaseTimestamps.repEndMs / 1000.0}}"""
        }
        val aiSelfContradicts = SavedSetEval.parseStoredAiReports(
            """{"set_id":138,"reports":[{"report_id":1,"model":"m","mode":"deep","raw":{$reportShell,"observed_rep_count":3,"false_rep_indices":[2],"rep_times":[$rep2Times]}}]}"""
        )
        val truth138 = SavedSetGroundTruth(138L, LiftType.BACK_SQUAT, LiftVariant.HIGH_BAR, performedReps = 4, confirmedByLifter = true)
        val repKept = SavedSetEval.evaluateShownCount(truth138, squat4, aiSelfContradicts, null)!!
        assertEquals(4, repKept.shownReps)
        assertEquals("BODY", repKept.shownSource)
        assertEquals(listOf(2), repKept.keptAlthoughNamedFalse)
        assertTrue(repKept.correct)

        val repGuardOff = ThresholdConfig.DEFAULTS.withOverride("gemAiKeepRepsItTimed", 0.0)
        val repDropped = SavedSetEval.evaluateShownCount(truth138, squat4, aiSelfContradicts, null, repGuardOff)!!
        assertEquals(3, repDropped.shownReps)
        assertFalse(repDropped.correct)

        // 3. Unscored set returns null; baseline & regression check catches a shown-count regression.
        assertNull(SavedSetEval.evaluateShownCount(truth.copy(performedReps = null), squat4, aiAgreed4, manifestPlate3))
        val baseline = SavedSetEval.baselineOf("v6", emptyList(), shownCountRows = listOf(kept, repKept))
        assertEquals(mapOf("139" to true, "138" to true), baseline.shownCountCorrect)
        val table = SavedSetEval.formatShownCountTable(listOf(kept, repKept))
        assertTrue(table, table.contains("Shown rep count: 2/2 sets right"))
        assertTrue(table, table.contains("plate_stood_alone"))
        assertTrue(table, table.contains("kept=2"))
        val regs = SavedSetEval.regressions(baseline, emptyList(), shownCountRows = listOf(plateTaken, repDropped))
        assertEquals(2, regs.size)
        assertTrue(regs.any { it.startsWith("set 139: shown rep count was right, now 3") })
        assertTrue(regs.any { it.startsWith("set 138: shown rep count was right, now 3") })
    }
}
