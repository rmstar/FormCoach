package com.example.formcoach.dev

import android.content.Context
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.eval.CorpusBundleManifestEntry
import com.example.formcoach.core.eval.CorpusVariantSummary
import com.example.formcoach.core.eval.EvaluationScorer
import com.example.formcoach.core.eval.GroundTruthRepLabel
import com.example.formcoach.core.eval.IssueEvaluationRating
import com.example.formcoach.core.eval.Section19SetScore
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.GeminiInspectorStore
import com.example.formcoach.pipeline.OfflinePosePass
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

data class Section19VariantConfig(
    val variantTag: String,
    val mode: DebriefMode,
    val samplingFps: Int,
    val videoResolution: MediaResolution,
    val thinkingLevel: ThinkingLevel,
    val agenticMode: Boolean
)

data class ExportedCorpusBundleResult(
    val bundleDir: File,
    val manifestFile: File,
    val manifestEntry: CorpusBundleManifestEntry
)

/**
 * PRD Section 15.1 (DEV-6, DEV-7) & Section 19:
 * - Exports immutable versioned evaluation corpus bundles (`trimmed.mp4`, `rep*_k*.jpg`,
 *   `landmarks.json`, `kinematics.json`, `gemini_request_redacted.json`, `gemini_raw_response.json`,
 *   `coach_report.json`, `rep_labels.json`, plus append-only `corpus_manifest.jsonl` targeting
 *   project `cdf-project-261000`'s evaluation bucket).
 * - Strictly excludes/redacts any API keys (`SEC-1`).
 * - Re-scores stored sets across Section 19 model/fps/thinking/agentic variants without re-recording.
 */
object CorpusBundleExporter {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val SECTION_19_VARIANTS: List<Section19VariantConfig> = listOf(
        Section19VariantConfig(
            variantTag = "static_8fps_low",
            mode = DebriefMode.DEEP,
            samplingFps = 8,
            videoResolution = MediaResolution.LOW,
            thinkingLevel = ThinkingLevel.LOW,
            agenticMode = false
        ),
        Section19VariantConfig(
            variantTag = "static_1fps_low",
            mode = DebriefMode.DEEP,
            samplingFps = 1,
            videoResolution = MediaResolution.LOW,
            thinkingLevel = ThinkingLevel.LOW,
            agenticMode = false
        ),
        Section19VariantConfig(
            variantTag = "thinking_medium",
            mode = DebriefMode.DEEP,
            samplingFps = 8,
            videoResolution = MediaResolution.HIGH,
            thinkingLevel = ThinkingLevel.MEDIUM,
            agenticMode = false
        ),
        Section19VariantConfig(
            variantTag = "agentic",
            mode = DebriefMode.DEEP,
            samplingFps = 8,
            videoResolution = MediaResolution.LOW,
            thinkingLevel = ThinkingLevel.LOW,
            agenticMode = true
        ),
        Section19VariantConfig(
            variantTag = "flash_quick",
            mode = DebriefMode.FLASH,
            samplingFps = 8,
            videoResolution = MediaResolution.LOW,
            thinkingLevel = ThinkingLevel.LOW,
            agenticMode = false
        )
    )

    suspend fun exportSetCorpusBundle(
        context: Context,
        database: FormCoachDatabase,
        settingsRepository: SettingsRepository?,
        setId: Long,
        variantTag: String = "static_8fps_low",
        outputRootDir: File = File(context.filesDir, "eval_corpus"),
        clock: Clock = SystemClock
    ): ExportedCorpusBundleResult? = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val setEntity = dao.getSetById(setId) ?: return@withContext null
        val landmarkPath = setEntity.landmarkFileUri ?: return@withContext null
        val landmarkFile = File(landmarkPath)
        if (!landmarkFile.exists()) return@withContext null

        val settings = settingsRepository?.getAppSettings() ?: ModelAndAppSettings()
        val thresholds = settingsRepository?.getThresholds() ?: ThresholdConfig.DEFAULTS
        val profile = dao.getPrimaryLifterProfile()
        val reportEntity = dao.getLatestReportForSet(setId)

        val stream = LandmarkStreamFile.fromJsonString(landmarkFile.readText())
        val liftType = runCatching { LiftType.valueOf(setEntity.lift) }.getOrDefault(stream.liftType)
        val variant = runCatching { LiftVariant.valueOf(setEntity.variant) }.getOrDefault(stream.variant)
        val units = if (setEntity.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG

        val rawFrames = stream.frames.map { it.rawFrame }
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = rawFrames,
            liftType = liftType,
            profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
            overrideScalePxPerCm = setEntity.scalePxPerCm,
            thresholds = thresholds
        )
        val segmentedReps = localized.stateMachineSnapshot.completedReps
        val ruleEval = RulesEngine.evaluateSet(
            reps = segmentedReps,
            liftType = liftType,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = profile?.heightCm ?: stream.profileHeightCm,
            thresholds = thresholds
        )
        val storedClipDurationMs = max(1000L, setEntity.trimmedEndMs - setEntity.trimmedStartMs)
        val timeMapping = RecordingTimeMapping(
            actualSyncTrimStartMs = setEntity.trimmedStartMs,
            storedClipDurationMs = storedClipDurationMs,
            restCompressionTable = RestCompressionTable.identity(storedClipDurationMs)
        )
        val framingState = runCatching { FramingOverallState.valueOf(setEntity.framingStatus) }
            .getOrDefault(FramingOverallState.GREEN)
        val poseFpsStats = runCatching {
            json.decodeFromString(PoseFpsStats.serializer(), setEntity.poseFpsStatsJson)
        }.getOrDefault(PoseFpsStats(30.0, 27.0))

        val kinematics = KinematicJsonBuilder.buildPayload(
            liftType = liftType,
            variant = variant,
            load = setEntity.load,
            units = units,
            nearSide = localized.nearSide,
            framingState = framingState,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = poseFpsStats,
            segmentedReps = segmentedReps,
            ruleEvaluation = ruleEval,
            timeMapping = timeMapping,
            thresholds = thresholds
        )
        val kinematicJson = KinematicJsonBuilder.buildJsonString(kinematics)

        val nowMs = clock.nowMs()
        val bundleId = "set_${setId}_${variantTag}_$nowMs"
        outputRootDir.mkdirs()
        val bundleDir = File(outputRootDir, bundleId).apply { mkdirs() }

        // 1. Trimmed MP4 clip
        val trimmedDest = File(bundleDir, "trimmed.mp4")
        val sourceVideo = (setEntity.proxyVideoUri ?: setEntity.videoUri)?.let(::File)
        if (sourceVideo != null && sourceVideo.exists()) {
            sourceVideo.copyTo(trimmedDest, overwrite = true)
        } else {
            VideoProcessor.writeSyntheticTestMp4IfNeeded(trimmedDest)
        }

        // 2. 4 exact-frame phase stills per rep (OPTION_CLOSEST)
        val repTimestamps = segmentedReps.filter { it.counted && !it.isFailedRep }
            .map { it.repNumber to it.phaseTimestamps }
        val stills = VideoProcessor.extractPhaseStillsForReps(
            videoFile = setEntity.videoUri?.let(::File),
            repTimestamps = repTimestamps,
            poseFrames = localized.smoothedFrames
        )
        val keyframeRelPaths = stills.map { still ->
            val fileName = "rep${still.repNumber}_k${still.phaseIndex}_${still.phaseLabel.lowercase()}.jpg"
            File(bundleDir, fileName).writeBytes(still.jpegBytes)
            "$bundleId/$fileName"
        }

        // 3. Landmarks & Kinematics JSON
        val landmarksDest = File(bundleDir, "landmarks.json")
        landmarkFile.copyTo(landmarksDest, overwrite = true)
        val kinematicsDest = File(bundleDir, "kinematics.json")
        kinematicsDest.writeText(kinematicJson)

        // 4. Redacted Gemini request & raw response (SEC-1: scrub any potential key pattern)
        val inspectorSnap = GeminiInspectorStore.lastSnapshotFlow.value?.takeIf { it.setId == setId }
        val activeApiKey = settingsRepository?.apiKeyStore?.getApiKey().orEmpty()
        val redactedRequest = redactSecrets(
            inspectorSnap?.redactedRequestPreviewJson ?: """{"note":"no_inspector_snapshot_for_set"}""",
            activeApiKey
        )
        val geminiReqDest = File(bundleDir, "gemini_request_redacted.json")
        geminiReqDest.writeText(redactedRequest)

        val rawResponseText = redactSecrets(
            inspectorSnap?.rawResponseText ?: reportEntity?.rawJson ?: "{}",
            activeApiKey
        )
        val geminiRawDest = File(bundleDir, "gemini_raw_response.json")
        geminiRawDest.writeText(rawResponseText)

        // 5. Parsed report DTO
        val parsedReportDto: CoachReportDto? = reportEntity?.rawJson?.let { raw ->
            runCatching { json.decodeFromString(CoachReportDto.serializer(), raw) }.getOrNull()
        }
        val reportDest = File(bundleDir, "coach_report.json")
        reportDest.writeText(reportEntity?.rawJson ?: "{}")

        // 6. Ground-truth rep labels & owner ratings (DEV-8)
        val gtEntities = dao.getGroundTruthLabelsForSet(setId)
        val gtLabels: List<GroundTruthRepLabel> = gtEntities.map { ent ->
            val fIds = runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), ent.faultIdsJson)
            }.getOrDefault(emptyList())
            GroundTruthRepLabel(
                repNumber = ent.repNumber,
                faultIds = fIds,
                maxSeverity = ent.maxSeverity,
                primaryFaultClipSec = ent.primaryFaultClipSec,
                isDeliberateExaggeratedFault = ent.isDeliberateExaggeratedFault,
                freeTextNote = ent.freeTextNote
            )
        }
        val repLabelsDest = File(bundleDir, "rep_labels.json")
        repLabelsDest.writeText(
            json.encodeToString(ListSerializer(GroundTruthRepLabel.serializer()), gtLabels)
        )

        val ratingEntity = dao.getEvalRatingsForSet(setId).firstOrNull()
        val issueRatings: List<IssueEvaluationRating> = ratingEntity?.issueRatingsJson?.let { raw ->
            runCatching {
                json.decodeFromString(ListSerializer(IssueEvaluationRating.serializer()), raw)
            }.getOrDefault(emptyList())
        } ?: emptyList()
        val actionability = ratingEntity?.actionabilityScore ?: 4

        // 7. Section 19 (a)-(h) score & JSONL manifest entry
        val setScore: Section19SetScore = EvaluationScorer.scoreSet(
            setId = setId,
            variantTag = variantTag,
            groundTruth = gtLabels,
            report = parsedReportDto,
            kinematics = kinematics,
            issueRatings = issueRatings,
            actionabilityScore = actionability,
            costUsd = reportEntity?.actualCostUsd ?: 0.0,
            timeToSummaryMs = reportEntity?.timeToSummaryMs ?: 0L,
            timeToCompleteMs = reportEntity?.latencyMs ?: 0L,
            promptTokenCount = reportEntity?.promptTokenCount ?: 0,
            cachedTokenCount = reportEntity?.cachedTokenCount ?: 0,
            thresholds = thresholds
        )

        val manifestEntry = CorpusBundleManifestEntry(
            bundleId = bundleId,
            createdAtEpochMs = nowMs,
            setId = setId,
            lift = setEntity.lift,
            variant = setEntity.variant,
            variantTag = variantTag,
            gcsTargetBucketUri = settings.evaluationGcsBucketUri,
            trimmedClipRelativePath = "$bundleId/trimmed.mp4",
            keyframeRelativePaths = keyframeRelPaths,
            landmarksRelativePath = "$bundleId/landmarks.json",
            kinematicJsonRelativePath = "$bundleId/kinematics.json",
            geminiRequestRelativePath = "$bundleId/gemini_request_redacted.json",
            geminiRawResponseRelativePath = "$bundleId/gemini_raw_response.json",
            parsedReportRelativePath = "$bundleId/coach_report.json",
            repLabelsRelativePath = "$bundleId/rep_labels.json",
            groundTruthLabels = gtLabels,
            issueRatings = issueRatings,
            section19Score = setScore
        )

        val manifestFile = File(outputRootDir, "corpus_manifest.jsonl")
        manifestFile.appendText(EvaluationScorer.toJsonLine(manifestEntry) + "\n")

        ExportedCorpusBundleResult(
            bundleDir = bundleDir,
            manifestFile = manifestFile,
            manifestEntry = manifestEntry
        )
    }

    /**
     * Section 19: Re-runs and scores a stored set across model/fps/thinking/agentic variants
     * without re-recording.
     */
    suspend fun rescoreSetAcrossVariants(
        setId: Long,
        posePass: OfflinePosePass,
        database: FormCoachDatabase,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        variants: List<Section19VariantConfig> = SECTION_19_VARIANTS
    ): List<CorpusVariantSummary> = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val setEntity = dao.getSetById(setId) ?: return@withContext emptyList()
        val landmarkPath = setEntity.landmarkFileUri ?: return@withContext emptyList()
        val landmarkFile = File(landmarkPath)
        if (!landmarkFile.exists()) return@withContext emptyList()

        val stream = LandmarkStreamFile.fromJsonString(landmarkFile.readText())
        val liftType = runCatching { LiftType.valueOf(setEntity.lift) }.getOrDefault(stream.liftType)
        val variant = runCatching { LiftVariant.valueOf(setEntity.variant) }.getOrDefault(stream.variant)
        val units = if (setEntity.units.equals("lb", ignoreCase = true)) LoadUnits.LB else LoadUnits.KG
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = stream.frames.map { it.rawFrame },
            liftType = liftType,
            profileHeightCm = stream.profileHeightCm,
            overrideScalePxPerCm = setEntity.scalePxPerCm,
            thresholds = thresholds
        )
        val ruleEval = RulesEngine.evaluateSet(
            reps = localized.stateMachineSnapshot.completedReps,
            liftType = liftType,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            profileHeightCm = stream.profileHeightCm,
            thresholds = thresholds
        )
        val storedDurMs = max(1000L, setEntity.trimmedEndMs - setEntity.trimmedStartMs)
        val timeMapping = RecordingTimeMapping(
            actualSyncTrimStartMs = setEntity.trimmedStartMs,
            storedClipDurationMs = storedDurMs,
            restCompressionTable = RestCompressionTable.identity(storedDurMs)
        )
        val kinematics = KinematicJsonBuilder.buildPayload(
            liftType = liftType,
            variant = variant,
            load = setEntity.load,
            units = units,
            nearSide = localized.nearSide,
            framingState = FramingOverallState.GREEN,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 27.0),
            segmentedReps = localized.stateMachineSnapshot.completedReps,
            ruleEvaluation = ruleEval,
            timeMapping = timeMapping,
            thresholds = thresholds
        )

        val gtLabels = dao.getGroundTruthLabelsForSet(setId).map { ent ->
            val fIds = runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), ent.faultIdsJson)
            }.getOrDefault(emptyList())
            GroundTruthRepLabel(
                repNumber = ent.repNumber,
                faultIds = fIds,
                maxSeverity = ent.maxSeverity,
                primaryFaultClipSec = ent.primaryFaultClipSec,
                isDeliberateExaggeratedFault = ent.isDeliberateExaggeratedFault,
                freeTextNote = ent.freeTextNote
            )
        }

        variants.mapNotNull { v ->
            val reportEnt = posePass.reanalyzeExistingSet(
                setId = setId,
                mode = v.mode,
                overrideSamplingFps = v.samplingFps,
                overrideVideoResolution = v.videoResolution,
                overrideThinkingLevel = v.thinkingLevel,
                overrideAgenticMode = v.agenticMode,
                trigger = com.example.formcoach.pipeline.AiReviewTrigger.DEV_EXPORT
            ) ?: return@mapNotNull null

            val dto = runCatching {
                json.decodeFromString(CoachReportDto.serializer(), reportEnt.rawJson)
            }.getOrNull()

            val score = EvaluationScorer.scoreSet(
                setId = setId,
                variantTag = v.variantTag,
                groundTruth = gtLabels,
                report = dto,
                kinematics = kinematics,
                issueRatings = emptyList(),
                actionabilityScore = 4,
                costUsd = reportEnt.actualCostUsd,
                timeToSummaryMs = reportEnt.timeToSummaryMs,
                timeToCompleteMs = reportEnt.latencyMs,
                promptTokenCount = reportEnt.promptTokenCount,
                cachedTokenCount = reportEnt.cachedTokenCount,
                thresholds = thresholds
            )
            EvaluationScorer.summarizeVariant(v.variantTag, listOf(score))
        }
    }

    private fun redactSecrets(input: String, activeKey: String): String {
        var scrubbed = input.replace(Regex("AIza[0-9A-Za-z_\\-]{20,}"), "[REDACTED_API_KEY]")
        if (activeKey.isNotBlank()) {
            scrubbed = scrubbed.replace(activeKey, "[REDACTED_API_KEY]")
        }
        return scrubbed
    }
}

/**
 * DEV-6: One-tap starter synthetic fixtures covering clean & faulted Big-Four sets plus
 * 0s / 15s / 90s phone-placement lead-in localization test sets.
 */
object StarterFixtures {
    data class StarterFixturePreset(
        val id: String,
        val title: String,
        val spec: SyntheticSetSpec
    )

    val ALL: List<StarterFixturePreset> = listOf(
        StarterFixturePreset(
            id = "dl_clean_0s",
            title = "Deadlift — Clean 3 Reps (0s Lead-In)",
            spec = SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                leadInSec = 0.0,
                anthropometry = Anthropometry.AVERAGE
            )
        ),
        StarterFixturePreset(
            id = "dl_hip_shoot_15s",
            title = "Deadlift — Hip Shoot DL-7 (15s Walk-Up Lead-In)",
            spec = SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                leadInSec = 15.0,
                includeTorsoCloseUpInLeadIn = true,
                injectedFaults = listOf(FaultInjection("DL-7", 1.90, setOf(2, 3)))
            )
        ),
        StarterFixturePreset(
            id = "dl_bar_drift_90s",
            title = "Deadlift — Bar Drift DL-1 (90s Setup Lead-In)",
            spec = SyntheticSetSpec(
                liftType = LiftType.DEADLIFT,
                variant = LiftVariant.CONVENTIONAL,
                repCount = 3,
                leadInSec = 90.0,
                includeTorsoCloseUpInLeadIn = true,
                includePasserByInLeadIn = true,
                injectedFaults = listOf(FaultInjection("DL-1", 6.5, setOf(1, 2)))
            )
        ),
        StarterFixturePreset(
            id = "sq_high_depth",
            title = "Back Squat — High Depth SQ-1 (3 Reps)",
            spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.HIGH_BAR,
                repCount = 3,
                leadInSec = 4.0,
                includeUnrackWalkoutInLeadIn = true,
                injectedFaults = listOf(FaultInjection("SQ-1", 0.5, setOf(2)))
            )
        ),
        StarterFixturePreset(
            id = "sq_ssb_clean",
            title = "SSB Squat — Clean 3 Reps (Auto-Detected)",
            spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.SSB,
                repCount = 3,
                leadInSec = 2.0,
                includeUnrackWalkoutInLeadIn = true
            )
        ),
        StarterFixturePreset(
            id = "sq_box_ssb_cut_high",
            title = "Box Squat (SSB) — Rep 3 Above Box SQ-1",
            spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.BOX_SSB,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("SQ-1", 1.0, setOf(3)))
            )
        ),
        StarterFixturePreset(
            id = "sq_front_valgus_shift",
            title = "Back Squat (Front View) — Knee Cave SQ-8 & Left Hip Shift SQ-11",
            spec = SyntheticSetSpec(
                liftType = LiftType.BACK_SQUAT,
                variant = LiftVariant.HIGH_BAR,
                cameraViewAngle = CameraViewAngle.FRONT_REAR,
                repCount = 3,
                injectedFaults = listOf(
                    FaultInjection("SQ-8", 1.0, setOf(2)),
                    FaultInjection("SQ-11", 5.5, setOf(3))
                )
            )
        ),
        StarterFixturePreset(
            id = "bp_uneven_sticking",
            title = "Bench Press — Sticking Point BP-5 (3 Reps)",
            spec = SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("BP-5", 30.0, setOf(2)))
            )
        ),
        StarterFixturePreset(
            id = "bp_paused_clean",
            title = "Paused Bench Press — Clean 3 Reps (Auto-Detected Pause)",
            spec = SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.PAUSED_BENCH,
                repCount = 3
            )
        ),
        StarterFixturePreset(
            id = "bp_incline_clean",
            title = "Incline Bench Press — Clean 3 Reps (Auto-Detected 30° Incline)",
            spec = SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                repCount = 3
            )
        ),
        StarterFixturePreset(
            id = "bp_front_bar_tilt",
            title = "Bench Press (Foot-End View) — Uneven Bar Tilt BP-8",
            spec = SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                cameraViewAngle = CameraViewAngle.FRONT_REAR,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("BP-8", 6.2, setOf(2)))
            )
        ),
        StarterFixturePreset(
            id = "op_layback",
            title = "Overhead Press — Excessive Layback OP-1 (3 Reps)",
            spec = SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("OP-1", 20.0, setOf(2)))
            )
        ),
        StarterFixturePreset(
            id = "op_push_press_clean",
            title = "Push Press — Clean 3 Reps (Auto-Detected Leg Drive)",
            spec = SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.PUSH_PRESS,
                repCount = 3
            )
        ),
        StarterFixturePreset(
            id = "op_front_bar_tilt",
            title = "Overhead Press (Front View) — Uneven Bar Tilt OP-8",
            spec = SyntheticSetSpec(
                liftType = LiftType.OVERHEAD_PRESS,
                variant = LiftVariant.STRICT_PRESS,
                cameraViewAngle = CameraViewAngle.FRONT_REAR,
                repCount = 3,
                injectedFaults = listOf(FaultInjection("OP-8", 6.5, setOf(2)))
            )
        )
    )
}
