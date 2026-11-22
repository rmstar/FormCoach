package com.example.formcoach.core.eval

import java.io.File
import kotlin.system.exitProcess

/**
 * Command-line entry for the saved-set regression eval (Gradle task `:core:evalSavedSets`).
 * Arguments: datasetDir groundTruthFile baselineFile [--write-baseline]
 */
fun main(args: Array<String>) {
    if (args.size < 3) {
        System.err.println("usage: datasetDir groundTruthFile baselineFile [--write-baseline]")
        exitProcess(64)
    }
    val code = SavedSetEval.run(
        datasetDir = File(args[0]),
        groundTruthFile = File(args[1]),
        baselineFile = File(args[2]),
        writeBaseline = args.drop(3).contains("--write-baseline"),
        out = { println(it) }
    )
    if (code != SavedSetEval.EXIT_OK) exitProcess(code)
}
