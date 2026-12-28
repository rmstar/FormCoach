package com.example.formcoach.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.room.withTransaction
import com.example.formcoach.BuildConfig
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
import com.example.formcoach.core.backup.WorkoutRestorePlan
import com.example.formcoach.core.backup.WorkoutRestorePlanner
import com.example.formcoach.core.backup.WorkoutRestoreResult
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.data.db.BaselineEntity
import com.example.formcoach.data.db.CoachReportEntity
import com.example.formcoach.data.db.CueLogEntity
import com.example.formcoach.data.db.FaultEntity
import com.example.formcoach.data.db.FeedbackEntity
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.GroundTruthRepLabelEntity
import com.example.formcoach.data.db.IssueQuestionEntity
import com.example.formcoach.data.db.LifterProfileEntity
import com.example.formcoach.data.db.RepEntity
import com.example.formcoach.data.db.SessionEntity
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.data.db.SetEvalRatingEntity
import com.example.formcoach.data.db.SnippetEntity
import com.example.formcoach.ui.FormCoachController
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Raised when a backup archive fails validation, integrity, path-safety, or storage checks (`DATA-3`). */
class WorkoutBackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Validated backup archive staged in private cache until the user confirms or cancels restore (`DATA-3`). */
class StagedWorkoutBackup internal constructor(
    val manifest: WorkoutBackupManifest,
    val payload: WorkoutBackupPayload,
    val plan: WorkoutRestorePlan,
    internal val stagingDir: File,
    internal val stagedMediaFiles: Map<String, File>
) {
    fun discard() {
        runCatching { stagingDir.deleteRecursively() }
    }
}

/**
 * PRD Section 12 (`DATA-1`–`DATA-3`, ADR 20):
 * Offline, user-initiated CSV export and portable FormCoach backup archive creation/restore.
 *
 * Never touches network clients, Gemini API calls, or current user settings. Never includes API keys,
 * diagnostics, upload proxies, or device-specific paths. Stages media outside `files/sets/`, restores
 * all records transactionally with explicit ID mapping, and cleans up staged/copied files on any error
 * or cancellation.
 */
class WorkoutBackupRepository(
    private val context: Context,
    private val database: FormCoachDatabase,
    private val clock: Clock = SystemClock,
    private val operationMutex: Mutex = Mutex(),
    private val activeApiKeyProvider: () -> String = { "" },
    private val freeBytesProvider: (() -> Long)? = null,
    private val minFreeSpaceHeadroomBytes: Long = WorkoutBackupFormat.MIN_FREE_SPACE_HEADROOM_BYTES,
    private val appVersionName: String = BuildConfig.VERSION_NAME,
    private val onBeforeCommit: (() -> Unit)? = null
) {
    private companion object {
        const val IO_BUFFER_BYTES = 64 * 1024
        const val STAGING_DIR_PREFIX = "backup_staging_"
        val STORED_EXTENSIONS = setOf("mp4", "m4v", "mov", "mkv", "webm")
    }

    private data class SnapshotWithFiles(
        val payload: WorkoutBackupPayload,
        val mediaFilesByPath: Map<String, File>,
        val mediaKindsByPath: Map<String, String>,
        val missingMediaCount: Int
    )

    private data class HashedFile(
        val sha256: String,
        val crc32: Long,
        val sizeBytes: Long
    )

    private data class StagedEntryDigest(
        val sha256: String,
        val sizeBytes: Long,
        val file: File
    )

    /** Computes counts, available media totals, and approximate archive size before saving (`DATA-2`). */
    suspend fun estimateExport(): BackupExportEstimate = withContext(Dispatchers.IO) {
        val snapshot = readSnapshot(includeMedia = true, redactKey = activeApiKeyProvider())
        val jsonBytes = WorkoutBackupFormat.json.encodeToString(snapshot.payload).toByteArray(Charsets.UTF_8).size.toLong()
        var videoCount = 0
        var snippetCount = 0
        var landmarkCount = 0
        var mediaBytes = 0L
        for ((entryPath, file) in snapshot.mediaFilesByPath) {
            mediaBytes += file.length().coerceAtLeast(0L)
            when (snapshot.mediaKindsByPath[entryPath]) {
                WorkoutBackupFormat.MEDIA_KIND_VIDEO -> videoCount += 1
                WorkoutBackupFormat.MEDIA_KIND_SNIPPET -> snippetCount += 1
                WorkoutBackupFormat.MEDIA_KIND_LANDMARK -> landmarkCount += 1
            }
        }
        BackupExportEstimate(
            counts = snapshot.payload.counts(),
            videoCount = videoCount,
            snippetCount = snippetCount,
            landmarkCount = landmarkCount,
            mediaBytes = mediaBytes,
            estimatedJsonBytes = jsonBytes + 1024L,
            missingMediaCount = snapshot.missingMediaCount
        )
    }

    /** Writes all workout history (one row per set) as spreadsheet-safe UTF-8 CSV (`DATA-1`). Returns set count. */
    suspend fun exportCsv(
        outputStream: OutputStream,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int = withContext(Dispatchers.IO) {
        val snapshot = readSnapshot(includeMedia = false, redactKey = activeApiKeyProvider())
        currentCoroutineContext().ensureActive()
        val repsBySet = snapshot.payload.reps.groupBy { it.setId }
        val csv = WorkoutCsvCodec.encode(snapshot.payload.sets, repsBySet, zoneId)
        val bytes = csv.toByteArray(Charsets.UTF_8)
        BufferedOutputStream(outputStream, IO_BUFFER_BYTES).use { out ->
            var offset = 0
            while (offset < bytes.size) {
                currentCoroutineContext().ensureActive()
                val chunk = minOf(IO_BUFFER_BYTES, bytes.size - offset)
                out.write(bytes, offset, chunk)
                offset += chunk
            }
            out.flush()
        }
        snapshot.payload.sets.size
    }

    /** Streams a versioned, checksummed FormCoach backup ZIP archive to [outputStream] (`DATA-2`). */
    suspend fun exportBackupArchive(
        outputStream: OutputStream,
        includeMedia: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        onProgress: (String) -> Unit = {}
    ): WorkoutBackupManifest = withContext(Dispatchers.IO) {
        onProgress("Preparing workout records…")
        val snapshot = readSnapshot(includeMedia = includeMedia, redactKey = activeApiKeyProvider())
        currentCoroutineContext().ensureActive()

        val dataBytes = WorkoutBackupFormat.json.encodeToString(snapshot.payload).toByteArray(Charsets.UTF_8)
        val dataSha256 = WorkoutBackupValidator.sha256Hex(dataBytes)

        val hashedMedia = linkedMapOf<String, Pair<File, HashedFile>>()
        val mediaEntries = mutableListOf<BackupMediaEntry>()
        if (includeMedia) {
            val total = snapshot.mediaFilesByPath.size
            var idx = 0
            for ((entryPath, file) in snapshot.mediaFilesByPath) {
                currentCoroutineContext().ensureActive()
                idx += 1
                onProgress("Checking media $idx of $total…")
                val hashed = hashFile(file)
                hashedMedia[entryPath] = file to hashed
                mediaEntries += BackupMediaEntry(
                    entryPath = entryPath,
                    kind = snapshot.mediaKindsByPath.getValue(entryPath),
                    sha256 = hashed.sha256,
                    sizeBytes = hashed.sizeBytes
                )
            }
        }

        val manifest = WorkoutBackupManifest(
            format = WorkoutBackupFormat.FORMAT_ID,
            version = WorkoutBackupFormat.VERSION,
            schemaVersion = FormCoachDatabase.SCHEMA_VERSION,
            exportedAtEpochMs = clock.nowMs(),
            timeZoneId = zoneId.id,
            appVersionName = appVersionName,
            includesMedia = includeMedia && mediaEntries.isNotEmpty(),
            dataSha256 = dataSha256,
            dataBytes = dataBytes.size.toLong(),
            counts = snapshot.payload.counts(),
            media = mediaEntries
        )
        val manifestBytes = WorkoutBackupFormat.json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

        ZipOutputStream(BufferedOutputStream(outputStream, IO_BUFFER_BYTES)).use { zip ->
            onProgress("Writing backup manifest…")
            writeDeflatedBytes(zip, WorkoutBackupFormat.MANIFEST_ENTRY, manifestBytes)
            onProgress("Writing workout history…")
            writeDeflatedBytes(zip, WorkoutBackupFormat.DATA_ENTRY, dataBytes)

            val total = hashedMedia.size
            var idx = 0
            for ((entryPath, pair) in hashedMedia) {
                currentCoroutineContext().ensureActive()
                idx += 1
                onProgress("Copying media $idx of $total…")
                val (file, hashed) = pair
                val ext = file.extension.lowercase()
                val entry = ZipEntry(entryPath)
                if (ext in STORED_EXTENSIONS) {
                    entry.method = ZipEntry.STORED
                    entry.size = hashed.sizeBytes
                    entry.compressedSize = hashed.sizeBytes
                    entry.crc = hashed.crc32
                } else {
                    entry.method = ZipEntry.DEFLATED
                }
                zip.putNextEntry(entry)
                copyFileToStream(file, zip)
                zip.closeEntry()
            }
            zip.finish()
        }
        manifest
    }

    /**
     * Validates a FormCoach backup ZIP, stages any included media inside private cache (outside `files/sets/`),
     * verifies checksums, paths, schema/version, record relationships, and free space, and returns a preview/plan
     * without modifying the database (`DATA-3`).
     */
    suspend fun inspectAndStageBackup(
        inputStream: InputStream,
        zoneId: ZoneId = ZoneId.systemDefault(),
        onProgress: (String) -> Unit = {}
    ): StagedWorkoutBackup = withContext(Dispatchers.IO) {
        val stagingDir = File(context.cacheDir, "$STAGING_DIR_PREFIX${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val initialFreeBytes = availableBytes()
            if (initialFreeBytes < minFreeSpaceHeadroomBytes) {
                throw WorkoutBackupException("Not enough free storage space to inspect and restore this backup.")
            }

            var manifestBytes: ByteArray? = null
            var dataBytes: ByteArray? = null
            var dataSha256: String? = null
            val stagedMedia = linkedMapOf<String, StagedEntryDigest>()
            val seenEntries = mutableSetOf<String>()
            var totalStagedBytes = 0L
            var mediaSeq = 0

            onProgress("Reading backup archive…")
            ZipInputStream(BufferedInputStream(inputStream, IO_BUFFER_BYTES)).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (seenEntries.size >= WorkoutBackupFormat.MAX_MEDIA_ENTRIES + 2) {
                        throw WorkoutBackupException("Backup archive contains too many entries.")
                    }
                    if (entry.isDirectory || !WorkoutBackupValidator.isAllowedArchiveEntry(name)) {
                        throw WorkoutBackupException("Backup archive contains an unsafe or unexpected path: '$name'.")
                    }
                    if (!seenEntries.add(name)) {
                        throw WorkoutBackupException("Backup archive contains a duplicate entry: '$name'.")
                    }
                    when (name) {
                        WorkoutBackupFormat.MANIFEST_ENTRY -> {
                            manifestBytes = readBoundedBytes(zip, WorkoutBackupFormat.MAX_MANIFEST_BYTES, "manifest")
                        }
                        WorkoutBackupFormat.DATA_ENTRY -> {
                            val bytes = readBoundedBytes(zip, WorkoutBackupFormat.MAX_DATA_JSON_BYTES, "workout data")
                            totalStagedBytes += bytes.size.toLong()
                            if (initialFreeBytes - totalStagedBytes < minFreeSpaceHeadroomBytes) {
                                throw WorkoutBackupException("Not enough free storage space to restore this backup.")
                            }
                            dataBytes = bytes
                            dataSha256 = WorkoutBackupValidator.sha256Hex(bytes)
                        }
                        else -> {
                            mediaSeq += 1
                            onProgress("Verifying media file $mediaSeq…")
                            val tempFile = File(stagingDir, "m_${mediaSeq.toString().padStart(5, '0')}.bin")
                            val maxAllowedForEntry = (initialFreeBytes - totalStagedBytes - minFreeSpaceHeadroomBytes).coerceAtLeast(0L)
                            val digest = streamToFileWithSha256(zip, tempFile, maxAllowedForEntry)
                            totalStagedBytes += digest.sizeBytes
                            stagedMedia[name] = digest
                        }
                    }
                    zip.closeEntry()
                }
            }

            if (manifestBytes == null || dataBytes == null || dataSha256 == null) {
                throw WorkoutBackupException("This file is not a valid FormCoach backup (missing manifest or workout data).")
            }

            onProgress("Validating backup integrity…")
            val manifest = try {
                WorkoutBackupFormat.json.decodeFromString<WorkoutBackupManifest>(manifestBytes.toString(Charsets.UTF_8))
            } catch (err: Exception) {
                throw WorkoutBackupException("Backup manifest could not be read: ${err.message}", err)
            }
            val manifestErrors = WorkoutBackupValidator.validateManifest(manifest)
            if (manifestErrors.isNotEmpty()) {
                throw WorkoutBackupException(manifestErrors.first())
            }
            if (dataBytes.size.toLong() != manifest.dataBytes || dataSha256 != manifest.dataSha256) {
                throw WorkoutBackupException("Backup data failed checksum verification and may be corrupted.")
            }

            val expectedMediaPaths = manifest.media.map { it.entryPath }.toSet()
            if (stagedMedia.keys != expectedMediaPaths) {
                val missing = expectedMediaPaths - stagedMedia.keys
                val extra = stagedMedia.keys - expectedMediaPaths
                val detail = when {
                    missing.isNotEmpty() -> "missing ${missing.first()}"
                    else -> "unexpected ${extra.first()}"
                }
                throw WorkoutBackupException("Backup media files do not match the manifest ($detail).")
            }
            for (meta in manifest.media) {
                val actual = stagedMedia.getValue(meta.entryPath)
                if (actual.sizeBytes != meta.sizeBytes || actual.sha256 != meta.sha256) {
                    throw WorkoutBackupException("Media file '${meta.entryPath}' failed checksum verification.")
                }
            }

            val payload = try {
                WorkoutBackupFormat.json.decodeFromString<WorkoutBackupPayload>(dataBytes.toString(Charsets.UTF_8))
            } catch (err: Exception) {
                throw WorkoutBackupException("Workout data could not be read: ${err.message}", err)
            }
            val payloadErrors = WorkoutBackupValidator.validatePayload(manifest, payload)
            if (payloadErrors.isNotEmpty()) {
                throw WorkoutBackupException(payloadErrors.first())
            }

            onProgress("Checking against existing history…")
            val existing = readSnapshot(includeMedia = false, redactKey = "").payload
            val plan = WorkoutRestorePlanner.plan(existing, payload, manifest, zoneId)
            StagedWorkoutBackup(
                manifest = manifest,
                payload = payload,
                plan = plan,
                stagingDir = stagingDir,
                stagedMediaFiles = stagedMedia.mapValues { it.value.file }
            )
        } catch (err: Throwable) {
            withContext(NonCancellable) {
                runCatching { stagingDir.deleteRecursively() }
            }
            if (err is CancellationException || err is WorkoutBackupException) throw err
            throw WorkoutBackupException("Backup archive could not be read: ${err.message}", err)
        }
    }

    /**
     * Commits a previously staged, validated backup non-destructively inside a single Room transaction.
     * Re-plans against the latest database state under [operationMutex], copies/moves only newly needed
     * media into `files/sets/`, and cleans up all staged and copied files on any failure or cancellation (`DATA-3`).
     */
    suspend fun commitRestore(
        staged: StagedWorkoutBackup,
        zoneId: ZoneId = ZoneId.systemDefault(),
        onProgress: (String) -> Unit = {}
    ): WorkoutRestoreResult = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val createdFinalFiles = mutableListOf<File>()
            try {
                currentCoroutineContext().ensureActive()
                onProgress("Checking current workout history…")
                val existing = readSnapshot(includeMedia = false, redactKey = "").payload
                val plan = WorkoutRestorePlanner.plan(existing, staged.payload, staged.manifest, zoneId)

                if (!plan.preview.hasChangesToApply) {
                    return@withLock WorkoutRestoreResult(
                        profileImported = false,
                        setsAdded = 0,
                        repsAdded = 0,
                        reportsAdded = 0,
                        baselinesAdded = 0,
                        mediaFilesRestored = 0,
                        duplicatesSkipped = plan.preview.skippedItems.count { it.kind == RestoreSkipKind.DUPLICATE },
                        conflictsSkipped = plan.preview.skippedItems.count { it.kind == RestoreSkipKind.CONFLICT },
                        skippedItems = plan.preview.skippedItems
                    )
                }

                // Stage/move needed media files into files/sets/ with a `restored_` prefix (never `live_set_` or `set_`)
                // so orphan live-recording recovery and synthetic-placeholder cleanup can never touch them.
                val restoredPathByMedia = mutableMapOf<String, String>()
                if (plan.mediaPathsToRestore.isNotEmpty()) {
                    val setsDir = File(context.filesDir, "sets").apply { mkdirs() }
                    val batchId = UUID.randomUUID().toString().replace("-", "").take(12)
                    var seq = 0
                    val total = plan.mediaPathsToRestore.size
                    for (entryPath in plan.mediaPathsToRestore) {
                        currentCoroutineContext().ensureActive()
                        seq += 1
                        onProgress("Restoring media $seq of $total…")
                        val src = staged.stagedMediaFiles[entryPath]
                            ?: throw WorkoutBackupException("Staged media file missing for '$entryPath'.")
                        if (!src.isFile) {
                            throw WorkoutBackupException("Staged media file is no longer available for '$entryPath'.")
                        }
                        val safeName = entryPath.removePrefix(WorkoutBackupFormat.MEDIA_PREFIX)
                        val dest = File(setsDir, "restored_${batchId}_${seq.toString().padStart(5, '0')}_$safeName")
                        if (!src.renameTo(dest)) {
                            val avail = availableBytes()
                            if (avail - src.length() < minFreeSpaceHeadroomBytes) {
                                throw WorkoutBackupException("Not enough free storage space to copy restored media.")
                            }
                            src.copyTo(dest, overwrite = false)
                        }
                        createdFinalFiles += dest
                        restoredPathByMedia[entryPath] = dest.absolutePath
                    }
                }

                onProgress("Saving restored workouts…")
                val payload = staged.payload
                val repsByBackupSet = payload.reps.groupBy { it.setId }
                val existingRepsBySet = existing.reps.groupBy { it.setId }
                val faultsByBackupRep = payload.faults.groupBy { it.repId }
                val cuesByBackupSet = payload.cueLogs.groupBy { it.setId }
                val reportsByBackupSet = payload.coachReports.groupBy { it.setId }
                val snippetsByBackupReport = payload.snippets.groupBy { it.reportId }
                val gtByBackupSet = payload.groundTruthRepLabels.groupBy { it.setId }
                val ratingsByBackupSet = payload.setEvalRatings.groupBy { it.setId }
                val questionsByBackupSet = payload.issueQuestions.groupBy { it.setId }

                var setsAdded = 0
                var repsAdded = 0
                var reportsAdded = 0
                var baselinesAdded = 0
                val newlyInsertedSetIds = mutableListOf<Long>()

                val dao = database.dao()
                database.withTransaction {
                    val insertedProfileId = plan.profileToInsert?.let { p ->
                        dao.upsertLifterProfile(
                            LifterProfileEntity(
                                id = 0L,
                                heightCm = p.heightCm,
                                units = p.units,
                                experienceLevel = p.experienceLevel,
                                coachNotes = p.coachNotes,
                                createdAt = p.createdAt
                            )
                        )
                    }
                    val resolvedPrimaryProfileId = insertedProfileId ?: plan.existingPrimaryProfileId ?: 1L

                    val sessionIdMap = mutableMapOf<Long, Long>()
                    sessionIdMap.putAll(plan.matchedSessionIds)
                    for (sess in plan.sessionsToInsert) {
                        val newSessionId = dao.insertSession(
                            SessionEntity(
                                id = 0L,
                                lifterId = resolvedPrimaryProfileId,
                                startedAt = sess.startedAt,
                                endedAt = sess.endedAt,
                                notes = sess.notes
                            )
                        )
                        sessionIdMap[sess.id] = newSessionId
                    }

                    // Insert ALL new sets first so `coach_reports.compared_with_set_id` can remap cleanly in any order.
                    val setIdMap = mutableMapOf<Long, Long>()
                    val insertedSetDecisions = mutableListOf<Pair<BackupSet, Long>>()
                    for (decision in plan.setDecisions) {
                        val bs = decision.backupSet
                        when (decision.action) {
                            SetMergeAction.INSERT -> {
                                val mappedSessionId = sessionIdMap[bs.sessionId]
                                    ?: throw WorkoutBackupException("Missing mapped session for set ${bs.id}.")
                                // Never auto-trigger paid Gemini upload on restore or next reconnect.
                                val restoredStatus = if (bs.status == "queued") "rules_only" else bs.status
                                val newSetId = dao.insertSet(
                                    SetEntity(
                                        id = 0L,
                                        sessionId = mappedSessionId,
                                        lift = bs.lift,
                                        variant = bs.variant,
                                        load = bs.load,
                                        units = bs.units,
                                        targetReps = bs.targetReps,
                                        cueMode = bs.cueMode,
                                        cameraFacing = bs.cameraFacing,
                                        nearSide = bs.nearSide,
                                        framingStatus = bs.framingStatus,
                                        scalePxPerCm = bs.scalePxPerCm,
                                        videoUri = bs.videoMediaPath?.let { restoredPathByMedia[it] },
                                        proxyVideoUri = null,
                                        landmarkFileUri = bs.landmarkMediaPath?.let { restoredPathByMedia[it] },
                                        videoDurationMs = bs.videoDurationMs,
                                        trimmedStartMs = bs.trimmedStartMs,
                                        trimmedEndMs = bs.trimmedEndMs,
                                        recordingFps = bs.recordingFps,
                                        poseFpsStatsJson = bs.poseFpsStatsJson,
                                        status = restoredStatus,
                                        notes = bs.notes,
                                        createdAt = bs.createdAt,
                                        userRpe = bs.userRpe,
                                        variantUserSelected = bs.variantUserSelected,
                                        countOnlyReps = bs.countOnlyReps,
                                        analysisSource = bs.analysisSource,
                                        analysisReason = bs.analysisReason,
                                        filmedAsLift = bs.filmedAsLift,
                                        liftRelabelUndone = bs.liftRelabelUndone,
                                        aiDetectedLift = bs.aiDetectedLift,
                                        aiRepTimesJson = bs.aiRepTimesJson,
                                        aiLifterBoxJson = bs.aiLifterBoxJson,
                                        followScoreJson = bs.followScoreJson,
                                        aiPlateBoxJson = bs.aiPlateBoxJson,
                                        aiSuggestedVariant = bs.aiSuggestedVariant
                                    )
                                )
                                setIdMap[bs.id] = newSetId
                                insertedSetDecisions += bs to newSetId
                                newlyInsertedSetIds += newSetId
                                setsAdded += 1
                            }
                            SetMergeAction.SKIP_DUPLICATE, SetMergeAction.SKIP_CONFLICT -> {
                                decision.matchedExistingSetId?.let { setIdMap[bs.id] = it }
                            }
                        }
                    }

                    // Populate repIdMap for duplicate sets too so restored baselines referencing them keep their link.
                    val repIdMap = mutableMapOf<Long, Long>()
                    for (decision in plan.setDecisions) {
                        if (decision.action != SetMergeAction.SKIP_DUPLICATE) continue
                        val existingSetId = decision.matchedExistingSetId ?: continue
                        val existingReps = existingRepsBySet[existingSetId].orEmpty()
                        for (br in repsByBackupSet[decision.backupSet.id].orEmpty()) {
                            existingReps.firstOrNull { it.repIndex == br.repIndex && it.counted == br.counted }
                                ?.let { repIdMap[br.id] = it.id }
                        }
                    }

                    val reportIdMap = mutableMapOf<Long, Long>()
                    for ((bs, newSetId) in insertedSetDecisions) {
                        for (br in repsByBackupSet[bs.id].orEmpty().sortedBy { it.repIndex }) {
                            val newRepId = dao.insertRep(
                                RepEntity(
                                    id = 0L,
                                    setId = newSetId,
                                    repIndex = br.repIndex,
                                    counted = br.counted,
                                    phaseTimestampsJson = br.phaseTimestampsJson,
                                    durationsJson = br.durationsJson,
                                    romCm = br.romCm,
                                    barPathJson = br.barPathJson,
                                    maxBarDeviationCm = br.maxBarDeviationCm,
                                    peakVelocityMpS = br.peakVelocityMpS,
                                    meanVelocityMpS = br.meanVelocityMpS,
                                    anglesAtKeyInstantsJson = br.anglesAtKeyInstantsJson,
                                    hipShoulderRiseRatio = br.hipShoulderRiseRatio,
                                    faultsSummaryJson = br.faultsSummaryJson,
                                    notEvaluatedJson = br.notEvaluatedJson,
                                    isReference = br.isReference
                                )
                            )
                            repIdMap[br.id] = newRepId
                            repsAdded += 1

                            val faults = faultsByBackupRep[br.id].orEmpty().map { bf ->
                                FaultEntity(
                                    id = 0L,
                                    repId = newRepId,
                                    faultId = bf.faultId,
                                    severity = bf.severity,
                                    confidence = bf.confidence,
                                    phase = bf.phase,
                                    frameRangeJson = bf.frameRangeJson,
                                    measuredValue = bf.measuredValue,
                                    thresholdUsed = bf.thresholdUsed,
                                    cueSpoken = bf.cueSpoken,
                                    cueText = bf.cueText,
                                    momentMs = bf.momentMs,
                                    metricUnit = bf.metricUnit
                                )
                            }
                            if (faults.isNotEmpty()) dao.insertFaults(faults)
                        }

                        val cues = cuesByBackupSet[bs.id].orEmpty().map { bc ->
                            CueLogEntity(
                                id = 0L,
                                setId = newSetId,
                                timestampMs = bc.timestampMs,
                                faultIdOrEvent = bc.faultIdOrEvent,
                                text = bc.text,
                                triggerValues = bc.triggerValues,
                                delivered = bc.delivered,
                                suppressedReason = bc.suppressedReason,
                                spoken = bc.spoken
                            )
                        }
                        if (cues.isNotEmpty()) dao.insertCueLogs(cues)

                        for (bcr in reportsByBackupSet[bs.id].orEmpty().sortedWith(compareBy<BackupCoachReport> { it.createdAt }.thenBy { it.id })) {
                            val newReportId = dao.insertCoachReport(
                                CoachReportEntity(
                                    id = 0L,
                                    setId = newSetId,
                                    model = bcr.model,
                                    mode = bcr.mode,
                                    requestTokenEstimate = bcr.requestTokenEstimate,
                                    promptTokenCount = bcr.promptTokenCount,
                                    candidatesTokenCount = bcr.candidatesTokenCount,
                                    thoughtsTokenCount = bcr.thoughtsTokenCount,
                                    cachedTokenCount = bcr.cachedTokenCount,
                                    actualCostUsd = bcr.actualCostUsd,
                                    latencyMs = bcr.latencyMs,
                                    timeToSummaryMs = bcr.timeToSummaryMs,
                                    rawJson = bcr.rawJson,
                                    schemaFailedRawOutput = bcr.schemaFailedRawOutput,
                                    summary = bcr.summary,
                                    issuesJson = bcr.issuesJson,
                                    positivesJson = bcr.positivesJson,
                                    nextSetFocus = bcr.nextSetFocus,
                                    safetyFlag = bcr.safetyFlag,
                                    disagreementNotes = bcr.disagreementNotes,
                                    cameraFeedback = bcr.cameraFeedback,
                                    createdAt = bcr.createdAt,
                                    comparedWithSetId = bcr.comparedWithSetId?.let { setIdMap[it] }
                                )
                            )
                            reportIdMap[bcr.id] = newReportId
                            reportsAdded += 1

                            val snippets = snippetsByBackupReport[bcr.id].orEmpty().map { bsn ->
                                SnippetEntity(
                                    id = 0L,
                                    reportId = newReportId,
                                    issueFaultId = bsn.issueFaultId,
                                    repIndicesJson = bsn.repIndicesJson,
                                    startTsRawMs = bsn.startTsRawMs,
                                    endTsRawMs = bsn.endTsRawMs,
                                    fileUri = bsn.mediaPath?.let { restoredPathByMedia[it] },
                                    overlayConfigJson = bsn.overlayConfigJson
                                )
                            }
                            if (snippets.isNotEmpty()) dao.insertSnippets(snippets)
                        }

                        for (bgt in gtByBackupSet[bs.id].orEmpty()) {
                            dao.upsertGroundTruthRepLabel(
                                GroundTruthRepLabelEntity(
                                    id = 0L,
                                    setId = newSetId,
                                    repNumber = bgt.repNumber,
                                    faultIdsJson = bgt.faultIdsJson,
                                    maxSeverity = bgt.maxSeverity,
                                    primaryFaultClipSec = bgt.primaryFaultClipSec,
                                    isDeliberateExaggeratedFault = bgt.isDeliberateExaggeratedFault,
                                    freeTextNote = bgt.freeTextNote,
                                    labeledBeforeReportViewed = bgt.labeledBeforeReportViewed,
                                    updatedAt = bgt.updatedAt
                                )
                            )
                        }

                        for (ber in ratingsByBackupSet[bs.id].orEmpty()) {
                            dao.insertSetEvalRating(
                                SetEvalRatingEntity(
                                    id = 0L,
                                    setId = newSetId,
                                    reportId = reportIdMap[ber.reportId] ?: 0L,
                                    variantTag = ber.variantTag,
                                    issueRatingsJson = ber.issueRatingsJson,
                                    actionabilityScore = ber.actionabilityScore,
                                    createdAt = ber.createdAt
                                )
                            )
                        }

                        for (biq in questionsByBackupSet[bs.id].orEmpty()) {
                            dao.insertIssueQuestion(
                                IssueQuestionEntity(
                                    id = 0L,
                                    setId = newSetId,
                                    issueKey = biq.issueKey,
                                    question = biq.question,
                                    answer = biq.answer,
                                    askedByVoice = biq.askedByVoice,
                                    usedVideo = biq.usedVideo,
                                    model = biq.model,
                                    promptTokenCount = biq.promptTokenCount,
                                    candidatesTokenCount = biq.candidatesTokenCount,
                                    thoughtsTokenCount = biq.thoughtsTokenCount,
                                    cachedTokenCount = biq.cachedTokenCount,
                                    costUsd = biq.costUsd,
                                    latencyMs = biq.latencyMs,
                                    createdAt = biq.createdAt
                                )
                            )
                        }
                    }

                    // Insert feedback belonging to newly inserted reports (supporting both v2+ reportId and legacy reportIssueId).
                    for (bfb in payload.feedback) {
                        val mappedReportId = reportIdMap[bfb.reportId]
                            ?: reportIdMap[bfb.reportIssueId]
                            ?: continue
                        val mappedIssueId = if (bfb.reportIssueId == bfb.reportId || bfb.reportId == 0L) {
                            mappedReportId
                        } else {
                            reportIdMap[bfb.reportIssueId] ?: mappedReportId
                        }
                        dao.insertFeedback(
                            FeedbackEntity(
                                id = 0L,
                                reportIssueId = mappedIssueId,
                                reportId = mappedReportId,
                                issueIndex = bfb.issueIndex,
                                issueFaultId = bfb.issueFaultId,
                                thumbs = bfb.thumbs,
                                note = bfb.note
                            )
                        )
                    }

                    for (bb in plan.baselinesToInsert) {
                        dao.insertBaseline(
                            BaselineEntity(
                                id = 0L,
                                lifterId = resolvedPrimaryProfileId,
                                lift = bb.lift,
                                variant = bb.variant,
                                startAnglesJson = bb.startAnglesJson,
                                romCm = bb.romCm,
                                referenceRepId = bb.referenceRepId?.let { repIdMap[it] },
                                normalizedLandmarkSequenceJson = bb.normalizedLandmarkSequenceJson,
                                createdAt = bb.createdAt
                            )
                        )
                        baselinesAdded += 1
                    }

                    onBeforeCommit?.invoke()
                }

                // Mark restored sets at the current history-repair version so startup does not rewrite restored metrics.
                if (newlyInsertedSetIds.isNotEmpty()) {
                    val repairPrefs = context.getSharedPreferences(FormCoachController.HISTORY_REPAIR_PREFS, Context.MODE_PRIVATE)
                    repairPrefs.edit().apply {
                        for (newSetId in newlyInsertedSetIds) {
                            putInt("repair_logic_version_set_$newSetId", FormCoachController.HISTORY_REPAIR_LOGIC_VERSION)
                            putBoolean("count_only_checked_set_$newSetId", true)
                        }
                    }.apply()
                }

                WorkoutRestoreResult(
                    profileImported = plan.profileToInsert != null,
                    setsAdded = setsAdded,
                    repsAdded = repsAdded,
                    reportsAdded = reportsAdded,
                    baselinesAdded = baselinesAdded,
                    mediaFilesRestored = restoredPathByMedia.size,
                    duplicatesSkipped = plan.preview.skippedItems.count { it.kind == RestoreSkipKind.DUPLICATE },
                    conflictsSkipped = plan.preview.skippedItems.count { it.kind == RestoreSkipKind.CONFLICT },
                    skippedItems = plan.preview.skippedItems
                )
            } catch (err: Throwable) {
                withContext(NonCancellable) {
                    for (file in createdFinalFiles) {
                        runCatching { file.delete() }
                    }
                }
                if (err is CancellationException || err is WorkoutBackupException) throw err
                throw WorkoutBackupException("Restore failed and no changes were saved: ${err.message}", err)
            } finally {
                withContext(NonCancellable) {
                    staged.discard()
                }
            }
        }
    }

    /** Removes any orphaned staging directories left behind by an interrupted process. */
    fun cleanupStaleStagingDirs() {
        runCatching {
            context.cacheDir.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith(STAGING_DIR_PREFIX)) {
                    child.deleteRecursively()
                }
            }
        }
    }

    private suspend fun readSnapshot(includeMedia: Boolean, redactKey: String): SnapshotWithFiles {
        val dao = database.dao()
        val profiles = dao.getAllLifterProfiles()
        val baselines = dao.getAllBaselines()
        val sessions = dao.getAllSessions()
        val sets = dao.getAllSets()
        val reps = dao.getAllReps()
        val faults = dao.getAllFaults()
        val cueLogs = dao.getAllCueLogs()
        val reports = dao.getAllCoachReports()
        val snippets = dao.getAllSnippets()
        val feedback = dao.getAllFeedback()
        val gtLabels = dao.getAllGroundTruthRepLabels()
        val evalRatings = dao.getAllSetEvalRatings()
        val issueQuestions = dao.getAllIssueQuestions()

        val entryPathByCanonical = mutableMapOf<Pair<String, String>, String>()
        val mediaFilesByPath = linkedMapOf<String, File>()
        val mediaKindsByPath = linkedMapOf<String, String>()
        var missingMediaCount = 0
        var mediaIndex = 0

        fun registerMedia(rawPath: String?, kind: String): String? {
            if (rawPath.isNullOrBlank()) return null
            val file = File(rawPath)
            if (!file.isFile) {
                missingMediaCount += 1
                return null
            }
            if (!includeMedia) return null
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            val key = canonical to kind
            return entryPathByCanonical.getOrPut(key) {
                mediaIndex += 1
                val entryPath = WorkoutBackupValidator.buildMediaEntryPath(mediaIndex, kind, file.extension)
                mediaFilesByPath[entryPath] = file
                mediaKindsByPath[entryPath] = kind
                entryPath
            }
        }

        val payload = WorkoutBackupPayload(
            lifterProfiles = profiles.sortedBy { it.id }.map {
                BackupLifterProfile(it.id, it.heightCm, it.units, it.experienceLevel, it.coachNotes, it.createdAt)
            },
            baselines = baselines.sortedBy { it.id }.map {
                BackupBaseline(it.id, it.lifterId, it.lift, it.variant, it.startAnglesJson, it.romCm, it.referenceRepId, it.normalizedLandmarkSequenceJson, it.createdAt)
            },
            sessions = sessions.sortedBy { it.id }.map {
                BackupSession(it.id, it.lifterId, it.startedAt, it.endedAt, it.notes)
            },
            sets = sets.sortedWith(compareBy<SetEntity> { it.createdAt }.thenBy { it.id }).map {
                BackupSet(
                    id = it.id,
                    sessionId = it.sessionId,
                    lift = it.lift,
                    variant = it.variant,
                    load = it.load,
                    units = it.units,
                    targetReps = it.targetReps,
                    cueMode = it.cueMode,
                    cameraFacing = it.cameraFacing,
                    nearSide = it.nearSide,
                    framingStatus = it.framingStatus,
                    scalePxPerCm = it.scalePxPerCm,
                    videoMediaPath = registerMedia(it.videoUri, WorkoutBackupFormat.MEDIA_KIND_VIDEO),
                    landmarkMediaPath = registerMedia(it.landmarkFileUri, WorkoutBackupFormat.MEDIA_KIND_LANDMARK),
                    videoDurationMs = it.videoDurationMs,
                    trimmedStartMs = it.trimmedStartMs,
                    trimmedEndMs = it.trimmedEndMs,
                    recordingFps = it.recordingFps,
                    poseFpsStatsJson = it.poseFpsStatsJson,
                    status = it.status,
                    notes = it.notes,
                    createdAt = it.createdAt,
                    userRpe = it.userRpe,
                    variantUserSelected = it.variantUserSelected,
                    countOnlyReps = it.countOnlyReps,
                    analysisSource = it.analysisSource,
                    analysisReason = it.analysisReason,
                    filmedAsLift = it.filmedAsLift,
                    liftRelabelUndone = it.liftRelabelUndone,
                    aiDetectedLift = it.aiDetectedLift,
                    aiRepTimesJson = it.aiRepTimesJson,
                    aiLifterBoxJson = it.aiLifterBoxJson,
                    followScoreJson = it.followScoreJson,
                    aiPlateBoxJson = it.aiPlateBoxJson,
                    aiSuggestedVariant = it.aiSuggestedVariant
                )
            },
            reps = reps.sortedBy { it.id }.map {
                BackupRep(
                    id = it.id,
                    setId = it.setId,
                    repIndex = it.repIndex,
                    counted = it.counted,
                    phaseTimestampsJson = it.phaseTimestampsJson,
                    durationsJson = it.durationsJson,
                    romCm = it.romCm,
                    barPathJson = it.barPathJson,
                    maxBarDeviationCm = it.maxBarDeviationCm,
                    peakVelocityMpS = it.peakVelocityMpS,
                    meanVelocityMpS = it.meanVelocityMpS,
                    anglesAtKeyInstantsJson = it.anglesAtKeyInstantsJson,
                    hipShoulderRiseRatio = it.hipShoulderRiseRatio,
                    faultsSummaryJson = it.faultsSummaryJson,
                    notEvaluatedJson = it.notEvaluatedJson,
                    isReference = it.isReference
                )
            },
            faults = faults.sortedBy { it.id }.map {
                BackupFault(
                    id = it.id,
                    repId = it.repId,
                    faultId = it.faultId,
                    severity = it.severity,
                    confidence = it.confidence,
                    phase = it.phase,
                    frameRangeJson = it.frameRangeJson,
                    measuredValue = it.measuredValue,
                    thresholdUsed = it.thresholdUsed,
                    cueSpoken = it.cueSpoken,
                    cueText = it.cueText,
                    momentMs = it.momentMs,
                    metricUnit = it.metricUnit
                )
            },
            cueLogs = cueLogs.sortedBy { it.id }.map {
                BackupCueLog(it.id, it.setId, it.timestampMs, it.faultIdOrEvent, it.text, it.triggerValues, it.delivered, it.suppressedReason, it.spoken)
            },
            coachReports = reports.sortedBy { it.id }.map {
                BackupCoachReport(
                    id = it.id,
                    setId = it.setId,
                    model = it.model,
                    mode = it.mode,
                    requestTokenEstimate = it.requestTokenEstimate,
                    promptTokenCount = it.promptTokenCount,
                    candidatesTokenCount = it.candidatesTokenCount,
                    thoughtsTokenCount = it.thoughtsTokenCount,
                    cachedTokenCount = it.cachedTokenCount,
                    actualCostUsd = it.actualCostUsd,
                    latencyMs = it.latencyMs,
                    timeToSummaryMs = it.timeToSummaryMs,
                    rawJson = WorkoutBackupValidator.redactSecrets(it.rawJson, redactKey),
                    schemaFailedRawOutput = it.schemaFailedRawOutput?.let { raw -> WorkoutBackupValidator.redactSecrets(raw, redactKey) },
                    summary = it.summary,
                    issuesJson = it.issuesJson,
                    positivesJson = it.positivesJson,
                    nextSetFocus = it.nextSetFocus,
                    safetyFlag = it.safetyFlag,
                    disagreementNotes = it.disagreementNotes,
                    cameraFeedback = it.cameraFeedback,
                    createdAt = it.createdAt,
                    comparedWithSetId = it.comparedWithSetId
                )
            },
            snippets = snippets.sortedBy { it.id }.map {
                BackupSnippet(
                    id = it.id,
                    reportId = it.reportId,
                    issueFaultId = it.issueFaultId,
                    repIndicesJson = it.repIndicesJson,
                    startTsRawMs = it.startTsRawMs,
                    endTsRawMs = it.endTsRawMs,
                    mediaPath = registerMedia(it.fileUri, WorkoutBackupFormat.MEDIA_KIND_SNIPPET),
                    overlayConfigJson = it.overlayConfigJson
                )
            },
            feedback = feedback.sortedBy { it.id }.map {
                BackupFeedback(it.id, it.reportIssueId, it.reportId, it.issueIndex, it.issueFaultId, it.thumbs, it.note)
            },
            groundTruthRepLabels = gtLabels.sortedBy { it.id }.map {
                BackupGroundTruthRepLabel(
                    it.id, it.setId, it.repNumber, it.faultIdsJson, it.maxSeverity,
                    it.primaryFaultClipSec, it.isDeliberateExaggeratedFault, it.freeTextNote,
                    it.labeledBeforeReportViewed, it.updatedAt
                )
            },
            setEvalRatings = evalRatings.sortedBy { it.id }.map {
                BackupSetEvalRating(it.id, it.setId, it.reportId, it.variantTag, it.issueRatingsJson, it.actionabilityScore, it.createdAt)
            },
            issueQuestions = issueQuestions.sortedBy { it.id }.map {
                BackupIssueQuestion(
                    it.id, it.setId, it.issueKey, it.question, it.answer, it.askedByVoice, it.usedVideo,
                    it.model, it.promptTokenCount, it.candidatesTokenCount, it.thoughtsTokenCount,
                    it.cachedTokenCount, it.costUsd, it.latencyMs, it.createdAt
                )
            }
        )
        return SnapshotWithFiles(payload, mediaFilesByPath, mediaKindsByPath, missingMediaCount)
    }

    private suspend fun hashFile(file: File): HashedFile {
        val md = WorkoutBackupValidator.newSha256()
        val crc = CRC32()
        val buf = ByteArray(IO_BUFFER_BYTES)
        var total = 0L
        BufferedInputStream(FileInputStream(file), IO_BUFFER_BYTES).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
                crc.update(buf, 0, n)
                total += n
            }
        }
        return HashedFile(WorkoutBackupValidator.toHex(md.digest()), crc.value, total)
    }

    private suspend fun writeDeflatedBytes(zip: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val entry = ZipEntry(entryName).apply { method = ZipEntry.DEFLATED }
        zip.putNextEntry(entry)
        var offset = 0
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            val chunk = minOf(IO_BUFFER_BYTES, bytes.size - offset)
            zip.write(bytes, offset, chunk)
            offset += chunk
        }
        zip.closeEntry()
    }

    private suspend fun copyFileToStream(file: File, out: OutputStream) {
        val buf = ByteArray(IO_BUFFER_BYTES)
        BufferedInputStream(FileInputStream(file), IO_BUFFER_BYTES).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
    }

    private suspend fun readBoundedBytes(input: InputStream, maxBytes: Long, label: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(IO_BUFFER_BYTES)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw WorkoutBackupException("Backup $label exceeds the maximum supported size.")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private suspend fun streamToFileWithSha256(input: InputStream, dest: File, maxBytes: Long): StagedEntryDigest {
        val md = WorkoutBackupValidator.newSha256()
        val buf = ByteArray(IO_BUFFER_BYTES)
        var total = 0L
        BufferedOutputStream(FileOutputStream(dest), IO_BUFFER_BYTES).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    throw WorkoutBackupException("Not enough free storage space to restore this backup's media.")
                }
                md.update(buf, 0, n)
                out.write(buf, 0, n)
            }
            out.flush()
        }
        return StagedEntryDigest(WorkoutBackupValidator.toHex(md.digest()), total, dest)
    }

    private fun availableBytes(): Long {
        freeBytesProvider?.let { return it() }
        return try {
            val statFs = StatFs(Environment.getDataDirectory().path)
            val avail = statFs.availableBytes
            if (avail > 0L) avail else context.filesDir.usableSpace
        } catch (_: Throwable) {
            context.filesDir.usableSpace
        }
    }
}
