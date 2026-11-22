package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.SavedSetBaseline
import com.example.formcoach.core.eval.SavedSetEval
import com.example.formcoach.core.eval.SavedSetEvalRow
import com.example.formcoach.core.eval.SavedSetGroundTruth
import com.example.formcoach.core.eval.SavedSetVerdict
import java.io.File
import java.nio.file.Files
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
}
