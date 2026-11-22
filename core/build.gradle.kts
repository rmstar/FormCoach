import java.util.Locale
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    jacoco
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

jacoco {
    toolVersion = "0.8.16"
}

tasks.test {
    configure<JacocoTaskExtension> {
        excludes = listOf("jdk.internal.*", "sun.*", "java.*")
    }
    finalizedBy(tasks.jacocoTestReport, tasks.jacocoTestCoverageVerification)
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    doLast {
        val xmlFile = reports.xml.outputLocation.get().asFile
        if (xmlFile.exists()) {
            val text = xmlFile.readText()
            val counterRegex = Regex("""<counter type="([A-Z]+)" missed="(\d+)" covered="(\d+)"/>""")
            val topLevel = text.substringAfterLast("</package>", "")
            val matches = counterRegex.findAll(topLevel).toList()
            matches.forEach { m ->
                val type = m.groupValues[1]
                val missed = m.groupValues[2].toInt()
                val covered = m.groupValues[3].toInt()
                val total = missed + covered
                val pct = if (total > 0) (covered * 100.0) / total else 100.0
                println(String.format(Locale.US, "JaCoCo :core %s coverage: %d/%d (%.2f%%)", type, covered, total, pct))
            }
        }
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.90".toBigDecimal()
            }
        }
    }
}

// DEV-12: saved-set regression eval. Replays the real-recording landmark streams (kept outside the repository,
// OSS-2) and fails when a set gets worse than eval/baseline.json. Not part of the normal gates: the repository
// builds and tests without the dataset. Dataset location: local.properties `formcoach.evalDatasetDir`
// (default eval/dataset, filled by scripts/sync-eval-dataset.sh). `-PwriteBaseline` rewrites the baseline.
tasks.register<JavaExec>("evalSavedSets") {
    group = "verification"
    description = "Replays saved real sets through the on-device pipeline and checks them against lifter ground truth."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.example.formcoach.core.eval.SavedSetEvalCliKt")
    maxHeapSize = "4g"
    val localProps = Properties()
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.exists()) localPropsFile.inputStream().use { localProps.load(it) }
    val datasetDir = localProps.getProperty("formcoach.evalDatasetDir")?.takeIf { it.isNotBlank() }
        ?: rootProject.file("eval/dataset").absolutePath
    val evalArgs = mutableListOf(
        datasetDir,
        rootProject.file("eval/ground_truth.json").absolutePath,
        rootProject.file("eval/baseline.json").absolutePath
    )
    if (project.hasProperty("writeBaseline")) evalArgs += "--write-baseline"
    args(evalArgs)
}
