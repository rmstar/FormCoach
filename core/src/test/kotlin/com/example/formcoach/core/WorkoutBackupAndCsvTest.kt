package com.example.formcoach.core

import com.example.formcoach.core.backup.BackupBaseline
import com.example.formcoach.core.backup.BackupCoachReport
import com.example.formcoach.core.backup.BackupCueLog
import com.example.formcoach.core.backup.BackupExportEstimate
import com.example.formcoach.core.backup.BackupFault
import com.example.formcoach.core.backup.BackupFeedback
import com.example.formcoach.core.backup.BackupGroundTruthRepLabel
import com.example.formcoach.core.backup.BackupIssueQuestion
import com.example.formcoach.core.backup.BackupLifterProfile
import com.example.formcoach.core.backup.BackupMediaEntry
import com.example.formcoach.core.backup.BackupRep
import com.example.formcoach.core.backup.BackupSession
import com.example.formcoach.core.backup.BackupSet
import com.example.formcoach.core.backup.BackupSetEvalRating
import com.example.formcoach.core.backup.BackupSnippet
import com.example.formcoach.core.backup.RestoreSkipKind
import com.example.formcoach.core.backup.SetMergeAction
import com.example.formcoach.core.backup.WorkoutBackupFormat
import com.example.formcoach.core.backup.WorkoutBackupManifest
import com.example.formcoach.core.backup.WorkoutBackupPayload
import com.example.formcoach.core.backup.WorkoutBackupValidator
import com.example.formcoach.core.backup.WorkoutCsvCodec
import com.example.formcoach.core.backup.WorkoutRestorePlanner
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_BACKUP1 (`DATA-1`–`DATA-3`, ADR 20):
 * Pure-Kotlin unit tests for CSV encoding/formula safety/round-trip, backup manifest & payload validation,
 * archive path safety, API-key redaction, and non-destructive merge restore planning.
 */
class WorkoutBackupAndCsvTest {

    private val utc = ZoneId.of("UTC")
    private val la = ZoneId.of("America/Los_Angeles")
    private val validSha = "a".repeat(64)

    private fun sampleSet(
        id: Long = 1L,
        sessionId: Long = 1L,
        lift: String = "DEADLIFT",
        variant: String = "CONVENTIONAL",
        load: Double? = 315.0,
        units: String = "lb",
        createdAt: Long = 1_798_400_000_000L,
        userRpe: Double? = 8.0,
        variantUserSelected: Boolean = true,
        aiSuggestedVariant: String? = null,
        analysisSource: String = "PLATE_TRACKED",
        analysisReason: String = "NONE",
        countOnlyReps: Int = 0,
        status: String = "analyzed",
        notes: String = "",
        videoMediaPath: String? = null,
        landmarkMediaPath: String? = null
    ) = BackupSet(
        id = id,
        sessionId = sessionId,
        lift = lift,
        variant = variant,
        load = load,
        units = units,
        targetReps = 5,
        cueMode = "MODE_A",
        cameraFacing = "BACK",
        nearSide = "LEFT",
        framingStatus = "READY",
        scalePxPerCm = 4.2,
        videoMediaPath = videoMediaPath,
        landmarkMediaPath = landmarkMediaPath,
        videoDurationMs = 18_000L,
        trimmedStartMs = 1_000L,
        trimmedEndMs = 16_000L,
        recordingFps = 30,
        poseFpsStatsJson = "{}",
        status = status,
        notes = notes,
        createdAt = createdAt,
        userRpe = userRpe,
        variantUserSelected = variantUserSelected,
        countOnlyReps = countOnlyReps,
        analysisSource = analysisSource,
        analysisReason = analysisReason,
        aiSuggestedVariant = aiSuggestedVariant
    )

    private fun sampleRep(
        id: Long,
        setId: Long,
        index: Int,
        meanV: Double = 0.55,
        devCm: Double = -2.4,
        counted: Boolean = true,
        isReference: Boolean = false
    ) = BackupRep(
        id = id,
        setId = setId,
        repIndex = index,
        counted = counted,
        phaseTimestampsJson = "{}",
        durationsJson = "{}",
        romCm = 52.0,
        barPathJson = "[]",
        maxBarDeviationCm = devCm,
        peakVelocityMpS = meanV + 0.15,
        meanVelocityMpS = meanV,
        anglesAtKeyInstantsJson = "{}",
        faultsSummaryJson = "[]",
        notEvaluatedJson = "[]",
        isReference = isReference
    )

    private fun sampleFullPayload(includeMedia: Boolean = true): Pair<WorkoutBackupManifest, WorkoutBackupPayload> {
        val videoPath = if (includeMedia) "media/m_00001_video.mp4" else null
        val landmarkPath = if (includeMedia) "media/m_00002_landmark.json" else null
        val snippetPath = if (includeMedia) "media/m_00003_snippet.mp4" else null
        val payload = WorkoutBackupPayload(
            lifterProfiles = listOf(BackupLifterProfile(1L, 180.0, "lb", "INTERMEDIATE", "left knee", 100L)),
            baselines = listOf(BackupBaseline(1L, 1L, "DEADLIFT", "CONVENTIONAL", "{\"back\":40}", 52.0, 2L, "[]", 500L)),
            sessions = listOf(BackupSession(1L, 1L, 1_000L, 2_000L, "evening")),
            sets = listOf(
                sampleSet(id = 1L, sessionId = 1L, createdAt = 1_798_300_000_000L, videoMediaPath = videoPath, landmarkMediaPath = landmarkPath),
                sampleSet(id = 2L, sessionId = 1L, createdAt = 1_798_300_600_000L, load = 325.0, status = "queued")
            ),
            reps = listOf(
                sampleRep(1L, 1L, 1, 0.60, 2.0),
                sampleRep(2L, 1L, 2, 0.51, -3.0, isReference = true),
                sampleRep(3L, 2L, 1, 0.48, 1.5)
            ),
            faults = listOf(BackupFault(1L, 1L, "DL-7", 2, 0.9, "CONCENTRIC", "[10,20]", 1.6, 1.3, true, "Push floor", 1200L, "ratio")),
            cueLogs = listOf(BackupCueLog(1L, 1L, 1200L, "DL-7", "Push floor", "{}", true, null, true)),
            coachReports = listOf(
                BackupCoachReport(
                    id = 1L, setId = 1L, model = "gemini-helium", mode = "deep",
                    requestTokenEstimate = 5000, latencyMs = 8000L, rawJson = "{}",
                    summary = "Solid pull", issuesJson = "[]", positivesJson = "[\"Lockout\"]",
                    nextSetFocus = "Stay tight", safetyFlag = false, createdAt = 1_798_300_010_000L
                ),
                BackupCoachReport(
                    id = 2L, setId = 2L, model = "rules_only", mode = "rules_only",
                    requestTokenEstimate = 0, latencyMs = 10L, rawJson = "{}",
                    summary = "Rules only", issuesJson = "[]", positivesJson = "[]",
                    nextSetFocus = "", safetyFlag = false, createdAt = 1_798_300_610_000L,
                    comparedWithSetId = 1L
                )
            ),
            snippets = listOf(BackupSnippet(1L, 1L, "DL-7", "[1]", 1000L, 4000L, snippetPath, "{}")),
            feedback = listOf(BackupFeedback(1L, 1L, 1L, 0, "DL-7", "up", "helpful")),
            groundTruthRepLabels = listOf(BackupGroundTruthRepLabel(1L, 1L, 1, "[\"DL-7\"]", 2, 1.2, false, "ok", true, 900L)),
            setEvalRatings = listOf(BackupSetEvalRating(1L, 1L, 1L, "v1", "{}", 5, 950L)),
            issueQuestions = listOf(BackupIssueQuestion(1L, 1L, "DL-7", "Why?", "Hips rose", false, false, "gemini-3.8-flash", 10, 5, 0, 0, 0.001, 500L, 960L))
        )
        val media = if (includeMedia) {
            listOf(
                BackupMediaEntry(videoPath!!, WorkoutBackupFormat.MEDIA_KIND_VIDEO, validSha, 1024L),
                BackupMediaEntry(landmarkPath!!, WorkoutBackupFormat.MEDIA_KIND_LANDMARK, validSha, 256L),
                BackupMediaEntry(snippetPath!!, WorkoutBackupFormat.MEDIA_KIND_SNIPPET, validSha, 512L)
            )
        } else {
            emptyList()
        }
        val manifest = WorkoutBackupManifest(
            exportedAtEpochMs = 1_798_400_000_000L,
            timeZoneId = "UTC",
            appVersionName = "1.0",
            includesMedia = includeMedia,
            dataSha256 = validSha,
            dataBytes = 1234L,
            counts = payload.counts(),
            media = media
        )
        return manifest to payload
    }

    @Test
    fun csvRoundTripPreservesFieldsUnitsConfirmationAndBlankMissingValues() {
        val s1 = sampleSet(
            id = 10L, createdAt = 1_798_400_000_000L, load = 315.0, units = "lb",
            userRpe = 8.0, notes = "Crisp, \"fast\"\n45° — × 3"
        )
        val s2 = sampleSet(
            id = 11L, createdAt = 1_798_300_000_000L, lift = "BACK_SQUAT", variant = "HIGH_BAR",
            load = 142.5, units = "kg", userRpe = 7.5, variantUserSelected = false,
            aiSuggestedVariant = "BOX_BARBELL", analysisSource = "MEASURED"
        )
        val s3 = sampleSet(
            id = 12L, createdAt = 1_798_350_000_000L, lift = "BACK_SQUAT", variant = "ZERCHER",
            load = null, units = "lb", userRpe = 5.0, variantUserSelected = false,
            analysisSource = "AI_ESTIMATE", countOnlyReps = 4, status = "rules_only"
        )
        val s4 = sampleSet(
            id = 13L, createdAt = 1_798_360_000_000L, lift = "BENCH_PRESS", variant = "FLAT_BENCH",
            load = 225.0, units = "lb", userRpe = null, analysisSource = "NOT_ANALYZED",
            analysisReason = "LIFTER_LOST", countOnlyReps = 0, variantUserSelected = false
        )
        val s5 = sampleSet(
            id = 14L, createdAt = 1_798_370_000_000L, lift = "CUSTOM_LIFT", variant = "FLAT_BENCH",
            load = 100.0, units = "kg", userRpe = 9.0, analysisSource = "CUSTOM_SOURCE"
        )
        val reps = mapOf(
            10L to listOf(
                sampleRep(1L, 10L, 1, 0.58, 2.0),
                sampleRep(2L, 10L, 2, 0.60, -3.0),
                sampleRep(3L, 10L, 3, 0.51, 4.0),
                sampleRep(4L, 10L, 4, 0.99, 9.0, counted = false)
            ),
            // Single rep -> velocity loss MUST stay blank (no phantom 0%).
            11L to listOf(sampleRep(5L, 11L, 1, 0.45, 1.5)),
            // AI_ESTIMATE -> speed & loss MUST stay blank even if a rep row were present.
            12L to listOf(sampleRep(6L, 12L, 1, 0.70, 1.0))
        )

        val csv = WorkoutCsvCodec.encode(listOf(s1, s2, s3, s4, s5), reps, la)
        assertTrue(csv.startsWith(WorkoutCsvCodec.UTF8_BOM))
        assertTrue(csv.contains("\r\n"))

        val rows = WorkoutCsvCodec.parseRows(csv)
        assertEquals(6, rows.size)
        assertEquals(WorkoutCsvCodec.HEADERS, rows[0])
        val col = WorkoutCsvCodec.HEADERS.withIndex().associate { it.value to it.index }

        // Chronological order: s2 (earliest) -> s3 -> s4 -> s5 -> s1 (latest)
        val r2 = rows[1]
        assertEquals("America/Los_Angeles", r2[col["time_zone"]!!])
        assertTrue(r2[col["recorded_at"]!!].endsWith("-08:00"))
        assertEquals("disputed", r2[col["variant_confirmation"]!!])
        assertEquals("Box Squat", r2[col["suggested_variant"]!!])
        assertEquals("142.5", r2[col["weight"]!!])
        assertEquals("kg", r2[col["unit"]!!])
        assertEquals("1", r2[col["reps"]!!])
        assertEquals("7.5", r2[col["rpe"]!!])
        assertEquals("2.5", r2[col["rir"]!!])
        assertEquals("0.45", r2[col["best_rep_velocity_mps"]!!])
        assertEquals("", r2[col["velocity_loss_pct"]!!])

        val r3 = rows[2]
        assertEquals("ZERCHER", r3[col["variant"]!!])
        assertEquals("unknown", r3[col["variant_confirmation"]!!])
        assertEquals("", r3[col["weight"]!!])
        assertEquals("", r3[col["unit"]!!])
        assertEquals("4", r3[col["reps"]!!])
        assertEquals("5", r3[col["rpe"]!!])
        assertEquals("", r3[col["rir"]!!]) // warm-up leaves RIR blank
        assertEquals("", r3[col["best_rep_velocity_mps"]!!])
        assertEquals("", r3[col["mean_velocity_mps"]!!])
        assertEquals("", r3[col["velocity_loss_pct"]!!])
        assertEquals("", r3[col["mean_bar_deviation_cm"]!!])
        assertEquals("ai_estimate", r3[col["measurement_status"]!!])

        val r4 = rows[3]
        assertEquals("automatic", r4[col["variant_confirmation"]!!])
        assertEquals("", r4[col["reps"]!!])
        assertEquals("", r4[col["rpe"]!!])
        assertEquals("not_measured", r4[col["measurement_status"]!!])
        assertEquals("LIFTER_LOST", r4[col["analysis_reason"]!!])

        val r5 = rows[4]
        assertEquals("CUSTOM_LIFT", r5[col["lift"]!!])
        assertEquals("CUSTOM_SOURCE", r5[col["measurement_status"]!!])

        val r1 = rows[5]
        assertEquals("Deadlift", r1[col["lift"]!!])
        assertEquals("Conventional Deadlift", r1[col["variant"]!!])
        assertEquals("confirmed", r1[col["variant_confirmation"]!!])
        assertEquals("315", r1[col["weight"]!!])
        assertEquals("lb", r1[col["unit"]!!])
        assertEquals("3", r1[col["reps"]!!])
        assertEquals("8", r1[col["rpe"]!!])
        assertEquals("2", r1[col["rir"]!!])
        assertEquals("0.60", r1[col["best_rep_velocity_mps"]!!])
        assertEquals("0.56", r1[col["mean_velocity_mps"]!!])
        assertEquals("0.51", r1[col["last_rep_velocity_mps"]!!])
        assertEquals("15.0", r1[col["velocity_loss_pct"]!!])
        assertEquals("3.0", r1[col["mean_bar_deviation_cm"]!!])
        assertEquals("measured", r1[col["measurement_status"]!!])
        assertEquals("", r1[col["analysis_reason"]!!])
        assertEquals("Crisp, \"fast\"\n45° — × 3", r1[col["notes"]!!])

        assertEquals(emptyList<List<String>>(), WorkoutCsvCodec.parseRows(""))
        assertEquals(listOf(listOf("a", "b")), WorkoutCsvCodec.parseRows("a,b"))
        assertTrue(runCatching { WorkoutCsvCodec.parseRows("\"unterminated") }.isFailure)
        assertTrue(runCatching { WorkoutCsvCodec.parseRows("ab\"cd") }.isFailure)

        val est = BackupExportEstimate(WorkoutBackupPayload().counts(), 2, 1, 3, 1000L, 200L, 1)
        assertEquals(6, est.totalMediaFiles)
        assertEquals(200L, est.totalEstimatedBytes(false))
        assertEquals(1200L, est.totalEstimatedBytes(true))
    }

    @Test
    fun csvNeutralizesFormulaInjectionOnTextCellsOnly() {
        val triggers = listOf("=SUM(A1:A2)", "+1+2", "-cmd|'/c calc'", "@SUM(1,2)", "\t=1", "\r=1", "  =1+1")
        for (t in triggers) {
            assertEquals("'$t", WorkoutCsvCodec.sanitizeFormula(t))
        }
        assertEquals("", WorkoutCsvCodec.sanitizeFormula(""))
        assertEquals("Normal note - felt good", WorkoutCsvCodec.sanitizeFormula("Normal note - felt good"))

        val s = sampleSet(notes = "=HYPERLINK(\"http://example.com\",\"click\")", variant = "+CUSTOM")
        val rows = WorkoutCsvCodec.parseRows(WorkoutCsvCodec.encode(listOf(s), emptyMap(), utc))
        val col = WorkoutCsvCodec.HEADERS.withIndex().associate { it.value to it.index }
        assertTrue(rows[1][col["notes"]!!].startsWith("'="))
        assertTrue(rows[1][col["variant"]!!].startsWith("'+"))
        assertFalse(rows[1][col["weight"]!!].startsWith("'"))
        assertFalse(rows[1][col["epoch_ms"]!!].startsWith("'"))
    }

    @Test
    fun validatorChecksPathsManifestIntegrityRelationshipsAndRedaction() {
        assertTrue(WorkoutBackupValidator.isAllowedArchiveEntry("manifest.json"))
        assertTrue(WorkoutBackupValidator.isAllowedArchiveEntry("data.json"))
        assertTrue(WorkoutBackupValidator.isAllowedArchiveEntry("media/m_00001_video.mp4"))

        val badPaths = listOf(
            "", " ", "../manifest.json", "media/../evil.mp4", "/etc/passwd", "media/",
            "media\\a.mp4", "C:file.mp4", "media/\u0000a.mp4", "media/.hidden",
            "media/sub/a.mp4", "media/a..b.mp4", "extra.txt", "media/" + "a".repeat(260)
        )
        for (p in badPaths) {
            assertFalse("Expected unsafe path to be rejected: $p", WorkoutBackupValidator.isAllowedArchiveEntry(p))
        }
        assertEquals("media/m_00007_video.mp4", WorkoutBackupValidator.buildMediaEntryPath(7, "video", "MP4"))
        assertEquals("media/m_00007_video.bin", WorkoutBackupValidator.buildMediaEntryPath(7, "video", "../bad"))
        assertTrue(runCatching { WorkoutBackupValidator.buildMediaEntryPath(0, "video", "mp4") }.isFailure)
        assertTrue(runCatching { WorkoutBackupValidator.buildMediaEntryPath(1, "other", "mp4") }.isFailure)

        val key = "AIzaSyFakeSecretCanaryKey1234567890"
        assertEquals("err=[REDACTED_API_KEY]", WorkoutBackupValidator.redactSecrets("err=$key"))
        assertEquals("err=[REDACTED_API_KEY]", WorkoutBackupValidator.redactSecrets("err=custom-tok", "custom-tok"))

        val (manifest, payload) = sampleFullPayload(includeMedia = true)
        assertEquals(emptyList<String>(), WorkoutBackupValidator.validateManifest(manifest))
        assertEquals(emptyList<String>(), WorkoutBackupValidator.validatePayload(manifest, payload))

        // Session with lifterId=1 and empty lifterProfiles is permitted (legacy/test DBs).
        val noProfilePayload = payload.copy(lifterProfiles = emptyList())
        val noProfileManifest = manifest.copy(counts = noProfilePayload.counts())
        assertEquals(emptyList<String>(), WorkoutBackupValidator.validatePayload(noProfileManifest, noProfilePayload))

        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(format = "other")).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(version = 99)).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(schemaVersion = 99)).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(dataBytes = 0L)).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(dataSha256 = "bad")).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(includesMedia = false)).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(media = listOf(BackupMediaEntry("../x", "video", validSha, 1)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(media = listOf(
            BackupMediaEntry("media/a.mp4", "video", validSha, 1),
            BackupMediaEntry("media/a.mp4", "video", validSha, 1)
        ))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validateManifest(manifest.copy(media = listOf(BackupMediaEntry("media/a.mp4", "bad", "short", -1)))).size >= 3)

        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(sets = emptyList())).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(lifterProfiles = listOf(payload.lifterProfiles[0].copy(id = 0)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(lifterProfiles = listOf(payload.lifterProfiles[0].copy(heightCm = -5.0)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(baselines = listOf(payload.baselines[0].copy(lift = "")))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(sessions = listOf(payload.sessions[0].copy(lifterId = 0L)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(sessions = listOf(payload.sessions[0].copy(lifterId = 999L)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(sets = payload.sets.mapIndexed { i, s -> if (i == 0) s.copy(sessionId = 999L, lift = "", load = Double.NaN, countOnlyReps = -1, videoMediaPath = "media/m_00003_snippet.mp4", landmarkMediaPath = "media/missing.json") else s })).size >= 5)
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(reps = payload.reps.mapIndexed { i, r -> if (i == 0) r.copy(setId = 999L, romCm = Double.POSITIVE_INFINITY) else r })).size >= 2)
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(faults = listOf(payload.faults[0].copy(repId = 999L, confidence = Double.NaN)))).size >= 2)
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(cueLogs = listOf(payload.cueLogs[0].copy(setId = 999L)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(coachReports = payload.coachReports.mapIndexed { i, c -> if (i == 0) c.copy(setId = 999L, actualCostUsd = Double.NaN) else c })).size >= 2)
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(snippets = listOf(payload.snippets[0].copy(reportId = 999L, mediaPath = "media/m_00001_video.mp4")))).size >= 2)
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(groundTruthRepLabels = listOf(payload.groundTruthRepLabels[0].copy(setId = 999L, primaryFaultClipSec = Double.NaN)))).size >= 2)
        val dupGt = payload.copy(groundTruthRepLabels = listOf(payload.groundTruthRepLabels[0], payload.groundTruthRepLabels[0].copy(id = 2L)))
        assertTrue(WorkoutBackupValidator.validatePayload(manifest.copy(counts = dupGt.counts()), dupGt).isNotEmpty())
        val dupId = payload.copy(cueLogs = listOf(payload.cueLogs[0], payload.cueLogs[0]))
        assertTrue(WorkoutBackupValidator.validatePayload(manifest.copy(counts = dupId.counts()), dupId).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(setEvalRatings = listOf(payload.setEvalRatings[0].copy(setId = 999L)))).isNotEmpty())
        assertTrue(WorkoutBackupValidator.validatePayload(manifest, payload.copy(issueQuestions = listOf(payload.issueQuestions[0].copy(setId = 999L, costUsd = Double.NaN)))).size >= 2)
    }

    @Test
    fun restorePlannerHandlesEmptyDuplicatesConflictsAndQueuedNormalization() {
        val (manifest, incoming) = sampleFullPayload(includeMedia = true)

        // 1. Empty target DB
        val emptyPlan = WorkoutRestorePlanner.plan(WorkoutBackupPayload(), incoming, manifest, utc)
        assertTrue(emptyPlan.preview.hasChangesToApply)
        assertTrue(emptyPlan.preview.willImportProfile)
        assertEquals(2, emptyPlan.preview.newSetCount)
        assertEquals(0, emptyPlan.preview.duplicateSetCount)
        assertEquals(0, emptyPlan.preview.conflictSetCount)
        assertEquals(1, emptyPlan.preview.newBaselineCount)
        assertEquals(3, emptyPlan.preview.mediaFilesToRestore)
        assertEquals(1792L, emptyPlan.preview.mediaBytesToRestore)
        assertTrue(emptyPlan.preview.warnings.any { it.contains("queued", ignoreCase = true) })

        // No-media backup warns about unavailable videos
        val (noMediaManifest, noMediaIncoming) = sampleFullPayload(includeMedia = false)
        val noMediaPlan = WorkoutRestorePlanner.plan(WorkoutBackupPayload(), noMediaIncoming, noMediaManifest, utc)
        assertTrue(noMediaPlan.preview.warnings.any { it.contains("does not include videos", ignoreCase = true) })

        // 2. Duplicate target DB with shifted primary keys and normalized `queued` -> `rules_only`
        val shiftedExisting = WorkoutBackupPayload(
            lifterProfiles = incoming.lifterProfiles.map { it.copy(id = it.id + 500L) },
            baselines = incoming.baselines.map { it.copy(id = it.id + 500L, lifterId = it.lifterId + 500L, referenceRepId = it.referenceRepId?.plus(500L)) },
            sessions = incoming.sessions.map { it.copy(id = it.id + 500L, lifterId = it.lifterId + 500L) },
            sets = incoming.sets.map {
                it.copy(
                    id = it.id + 500L,
                    sessionId = it.sessionId + 500L,
                    status = if (it.status == "queued") "rules_only" else it.status,
                    videoMediaPath = null,
                    landmarkMediaPath = null
                )
            },
            reps = incoming.reps.map { it.copy(id = it.id + 500L, setId = it.setId + 500L) },
            faults = incoming.faults.map { it.copy(id = it.id + 500L, repId = it.repId + 500L) },
            cueLogs = incoming.cueLogs.map { it.copy(id = it.id + 500L, setId = it.setId + 500L) },
            coachReports = incoming.coachReports.map { it.copy(id = it.id + 500L, setId = it.setId + 500L, comparedWithSetId = it.comparedWithSetId?.plus(500L)) },
            snippets = incoming.snippets.map { it.copy(id = it.id + 500L, reportId = it.reportId + 500L, mediaPath = null) },
            feedback = incoming.feedback.map { it.copy(id = it.id + 500L, reportId = 0L, reportIssueId = it.reportId + 500L) },
            groundTruthRepLabels = incoming.groundTruthRepLabels.map { it.copy(id = it.id + 500L, setId = it.setId + 500L) },
            setEvalRatings = incoming.setEvalRatings.map { it.copy(id = it.id + 500L, setId = it.setId + 500L, reportId = it.reportId + 500L) },
            issueQuestions = incoming.issueQuestions.map { it.copy(id = it.id + 500L, setId = it.setId + 500L) }
        )
        val dupPlan = WorkoutRestorePlanner.plan(shiftedExisting, incoming, manifest, utc)
        assertFalse(dupPlan.preview.hasChangesToApply)
        assertNull(dupPlan.profileToInsert)
        assertFalse(dupPlan.preview.profileConflict)
        assertEquals(0, dupPlan.preview.newSetCount)
        assertEquals(2, dupPlan.preview.duplicateSetCount)
        assertEquals(0, dupPlan.preview.conflictSetCount)
        assertEquals(1, dupPlan.preview.duplicateBaselineCount)
        assertEquals(0, dupPlan.preview.mediaFilesToRestore)
        assertTrue(dupPlan.sessionsToInsert.isEmpty())

        // 3. Conflicts: profile differs, set 1 edited (load/notes), set 2 child rep differs, baseline differs; unrelated set collides on id=1
        val conflictExisting = shiftedExisting.copy(
            lifterProfiles = shiftedExisting.lifterProfiles.map { it.copy(heightCm = 175.0) },
            baselines = shiftedExisting.baselines.map { it.copy(romCm = 48.0) },
            sets = shiftedExisting.sets.mapIndexed { i, s ->
                if (i == 0) s.copy(load = 335.0, notes = "edited", variant = "SUMO", userRpe = 9.0, status = "failed", analysisSource = "MEASURED") else s
            },
            reps = shiftedExisting.reps.map { r -> if (r.setId == 502L) r.copy(meanVelocityMpS = 0.77) else r }
        )
        val conflictPlan = WorkoutRestorePlanner.plan(conflictExisting, incoming, manifest, utc)
        assertFalse(conflictPlan.preview.hasChangesToApply)
        assertTrue(conflictPlan.preview.profileConflict)
        assertEquals(2, conflictPlan.preview.conflictSetCount)
        assertEquals(1, conflictPlan.preview.conflictBaselineCount)
        assertTrue(conflictPlan.setDecisions.all { it.action == SetMergeAction.SKIP_CONFLICT })
        assertTrue(conflictPlan.preview.skippedItems.count { it.kind == RestoreSkipKind.CONFLICT } == 4)

        // 4. Unrelated set sharing exact integer ID 1 -> INSERT (not conflict)
        val idCollisionExisting = WorkoutBackupPayload(
            sessions = listOf(BackupSession(1L, 1L, 9_999L, 10_000L, "other")),
            sets = listOf(sampleSet(id = 1L, sessionId = 1L, createdAt = 1_700_000_000_000L))
        )
        val collisionPlan = WorkoutRestorePlanner.plan(idCollisionExisting, incoming, manifest, utc)
        assertEquals(2, collisionPlan.preview.newSetCount)
        assertEquals(0, collisionPlan.preview.conflictSetCount)
    }
}
