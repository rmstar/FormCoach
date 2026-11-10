import java.util.Locale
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
