import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val localPropsGeminiKey: Provider<String> = providers
    .fileContents(rootProject.layout.projectDirectory.file("local.properties"))
    .asText
    .orElse("")
    .map { content ->
        val props = Properties()
        props.load(content.reader())
        props.getProperty("GEMINI_API_KEY", "").trim()
    }

android {
    namespace = "com.example.formcoach"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.formcoach"
        minSdk = 31
        targetSdk = 37
        // Kept at least as high as the Room schema version (FormCoachDatabase.SCHEMA_VERSION), so that Android
        // refuses to install an older build over a newer one: builds made before 2026-12-11 erase the whole
        // database when they meet a newer format.
        versionCode = 13
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 64-bit ABIs only (minSdk 31): covers Pixel / arm64 devices + arm64/x86_64 emulators, dropping >105 MB of 32-bit .so libs
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        val escapedGeminiKey = localPropsGeminiKey.get()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", "\"$escapedGeminiKey\"")
    }

    buildTypes {
        release {
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        allWarningsAsErrors.set(true)
    }
}

abstract class VerifyNoAgplDependenciesTask : DefaultTask() {
    @get:Input
    abstract val resolvedComponentIds: ListProperty<String>

    @TaskAction
    fun verify() {
        val forbiddenCoordinates = listOf("ultralytics", "yolo", "agpl")
        resolvedComponentIds.get().forEach { id ->
            val lower = id.lowercase()
            forbiddenCoordinates.forEach { forbidden ->
                check(!lower.contains(forbidden)) {
                    "Forbidden AGPL dependency detected: $id"
                }
            }
        }
    }
}

// Section 15.2 Static analysis: configuration-cache-safe dependency-license check that fails on AGPL
tasks.register<VerifyNoAgplDependenciesTask>("checkNoAgplDependencies") {
    description = "Verifies that no resolved dependency uses an AGPL license or known AGPL coordinate (e.g., YOLO11 / ultralytics)."
    val debugIds = configurations.named("debugRuntimeClasspath").flatMap { cfg ->
        cfg.incoming.resolutionResult.rootComponent.map {
            cfg.incoming.resolutionResult.allComponents.map { comp -> comp.id.displayName }
        }
    }
    resolvedComponentIds.set(debugIds)
}

abstract class VerifyNoRealMediaTask : DefaultTask() {
    @get:Input
    abstract val rootDirPath: Property<String>

    @TaskAction
    fun verify() {
        val root = File(rootDirPath.get())
        val mediaExts = setOf("mp4", "mov", "mkv", "webm", "avi", "m4v")
        val ignoredSegments = setOf(".git", ".gradle", "build", ".idea", "synthetic_fixtures")
        val offending = root.walkTopDown()
            .onEnter { dir -> dir.name !in ignoredSegments }
            .filter { file -> file.isFile && file.extension.lowercase() in mediaExts }
            .map { it.relativeTo(root).path }
            .toList()
        check(offending.isEmpty()) {
            "OSS-2 violation: media files found outside synthetic_fixtures: $offending"
        }
    }
}

// OSS-2: Ensure no real recordings live in the source tree outside synthetic_fixtures
tasks.register<VerifyNoRealMediaTask>("checkNoRealMediaInRepo") {
    description = "Verifies OSS-2 repository hygiene: no video files exist outside synthetic_fixtures."
    rootDirPath.set(rootProject.projectDir.absolutePath)
}

abstract class DownloadMediaPipeModelsTask : DefaultTask() {
    @get:OutputDirectory
    abstract val assetsDir: DirectoryProperty

    @TaskAction
    fun downloadIfMissing() {
        val outDir = assetsDir.get().asFile
        outDir.mkdirs()
        val models = mapOf(
            "pose_landmarker_full.task" to "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task",
            "pose_landmarker_lite.task" to "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/latest/pose_landmarker_lite.task"
        )
        for ((fileName, urlStr) in models) {
            val target = File(outDir, fileName)
            if (target.exists() && target.length() > 100_000L) {
                logger.lifecycle("MediaPipe model already staged: ${target.name} (${target.length()} bytes)")
                continue
            }
            logger.lifecycle("Downloading $fileName from $urlStr ...")
            val tmp = File(outDir, "$fileName.part")
            URI(urlStr).toURL().openStream().use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (tmp.length() > 100_000L) {
                tmp.renameTo(target)
                logger.lifecycle("Staged ${target.name} (${target.length()} bytes)")
            } else {
                tmp.delete()
                throw GradleException("Downloaded $fileName was unexpectedly small")
            }
        }
    }
}

tasks.register<DownloadMediaPipeModelsTask>("downloadMediaPipeModels") {
    description = "Stages untracked MediaPipe Pose Landmarker full & lite .task bundles into app/src/main/assets/ for on-device inference."
    assetsDir.set(layout.projectDirectory.dir("src/main/assets"))
}

abstract class DownloadPlateDetectorModelTask : DefaultTask() {
    @get:OutputDirectory
    abstract val assetsDir: DirectoryProperty

    @TaskAction
    fun downloadIfMissing() {
        val outDir = assetsDir.get().asFile
        outDir.mkdirs()
        val fileName = "plate_detector_dfine.onnx"
        val urlStr = "https://huggingface.co/aguxez/snap-plate-dfine-small-v87-gt25/resolve/main/onnx/model.onnx"
        val expectedSha256 = "b01028663e128c04449daee161c8e60d982b923d413093c293bdc2a9e7dbe084"
        val target = File(outDir, fileName)
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(65_536)
                var n = input.read(buf)
                while (n > 0) {
                    md.update(buf, 0, n)
                    n = input.read(buf)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (target.exists() && target.length() > 10_000_000L && sha256(target) == expectedSha256) {
            logger.lifecycle("Plate detector ONNX already staged: ${target.name} (${target.length()} bytes)")
            return
        }
        logger.lifecycle("Downloading Apache-2.0 $fileName from $urlStr ...")
        val tmp = File(outDir, "$fileName.part")
        URI(urlStr).toURL().openStream().use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        val actual = sha256(tmp)
        if (actual != expectedSha256) {
            tmp.delete()
            throw GradleException("SHA-256 mismatch for $fileName: expected $expectedSha256, got $actual")
        }
        tmp.renameTo(target)
        logger.lifecycle("Staged ${target.name} (${target.length()} bytes, sha256 verified)")
    }
}

tasks.register<DownloadPlateDetectorModelTask>("downloadPlateDetectorModel") {
    description = "Stages untracked Apache-2.0 D-FINE weight-plate detector ONNX into app/src/main/assets/ for offline plate detection (PLT-14)."
    assetsDir.set(layout.projectDirectory.dir("src/main/assets"))
}

tasks.matching { it.name.contains("Assets") }.configureEach {
    mustRunAfter("downloadMediaPipeModels", "downloadPlateDetectorModel")
}

abstract class Verify16KbAlignmentTask : DefaultTask() {
    @get:InputFile
    abstract val apkFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val apk = apkFile.get().asFile
        check(apk.exists()) { "APK not found: ${apk.absolutePath}" }
        val failures = mutableListOf<String>()
        ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.startsWith("lib/arm64-v8a/") && it.name.endsWith(".so") }
                .toList()
            check(entries.isNotEmpty()) { "No arm64-v8a .so libraries found in ${apk.name}" }
            for (entry in entries) {
                val compressed = entry.method != ZipEntry.STORED
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val ePhOff = buf.getLong(32).toInt()
                val ePhEntSize = buf.getShort(54).toInt() and 0xFFFF
                val ePhNum = buf.getShort(56).toInt() and 0xFFFF
                val loadAligns = mutableListOf<Long>()
                for (i in 0 until ePhNum) {
                    val base = ePhOff + i * ePhEntSize
                    val pType = buf.getInt(base)
                    if (pType == 1) { // PT_LOAD
                        val pAlign = buf.getLong(base + 48)
                        loadAligns += pAlign
                    }
                }
                val minAlign = loadAligns.minOrNull() ?: 0L
                logger.lifecycle(
                    "16KB-check ${entry.name}: stored=${!compressed}, PT_LOAD p_align=${loadAligns.map { "0x${it.toString(16)}" }}"
                )
                if (compressed) {
                    failures += "${entry.name}: ZIP entry is compressed (must be STORED for 16KB page size)"
                }
                if (minAlign < 16_384L) {
                    failures += "${entry.name}: PT_LOAD p_align=0x${minAlign.toString(16)} (< 0x4000 / 16KB)"
                }
            }
        }
        check(failures.isEmpty()) {
            "16 KB page-size alignment check failed:\n" + failures.joinToString("\n")
        }
    }
}

tasks.register<Verify16KbAlignmentTask>("verify16KbAlignment") {
    description = "Verifies all arm64-v8a native .so libraries in app-debug.apk are uncompressed and 16 KB PT_LOAD aligned."
    dependsOn("packageDebug")
    apkFile.set(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.common)

    implementation(libs.mediapipe.tasks.vision)
    implementation(libs.onnxruntime.android)
    implementation(libs.androidx.graphics.path)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.robolectric)
    testImplementation("org.ow2.asm:asm:9.8")
    testImplementation("org.ow2.asm:asm-commons:9.8")
    testImplementation("org.ow2.asm:asm-tree:9.8")
    testImplementation("org.ow2.asm:asm-util:9.8")
    testImplementation("org.ow2.asm:asm-analysis:9.8")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
