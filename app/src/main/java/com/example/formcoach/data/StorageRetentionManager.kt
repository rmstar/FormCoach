package com.example.formcoach.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.SystemClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.db.SetEntity
import com.example.formcoach.pipeline.LiveRecordingClaims
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * PRD Section 11 (line 341), Section 12 (line 360) & NFR-5 (line 387):
 * - Auto-deletes raw/trimmed full-set videos older than `rawVideoRetentionDays` (default 14 days)
 *   unless the set is pinned via a Personal Baseline (`BASE-1`).
 * - Snippets, per-rep kinematic metrics, faults, and CoachReports are ALWAYS retained.
 * - REC-6: deletes the untrimmed recording kept beside a stored clip once it is older than
 *   `retainUntrimmedRecordingHours` (default 24 h).
 * - REC-6 (M_DEL1): deleting a set deletes every file stored for it, the untrimmed recording included,
 *   so the import of unsaved recordings cannot bring a deleted set back.
 * - REC-6 / Section 12 (M_DEL1B): deleting only a set's video ("Delete Video from Phone", and the retention
 *   sweep above) deletes the untrimmed recording with the clip, for the same reason.
 * - Evaluates available storage against `nfr5MinFreeStorageGb` (default 2.0 GB) to surface a
 *   low-storage warning banner before recording.
 */
data class StorageStatusSummary(
    val freeStorageGb: Double = 10.0,
    val isLowStorageWarning: Boolean = false,
    val deletedExpiredSetVideosCount: Int = 0,
    val deletedUntrimmedRecordingsCount: Int = 0
)

class StorageRetentionManager(
    private val context: Context,
    private val database: FormCoachDatabase,
    private val clock: Clock = SystemClock,
    private val freeBytesProvider: (() -> Long)? = null
) {
    companion object {
        private const val MILLIS_PER_DAY = 86_400_000L
        private const val MILLIS_PER_HOUR = 3_600_000L
        private const val TRIMMED_SUFFIX = "_trimmed"
        private const val LANDMARKS_SUFFIX = "_landmarks"

        /** REC-6: the untrimmed recording kept beside a stored `<name>_trimmed.<ext>` clip, or null. */
        fun untrimmedRecordingFor(storedVideoPath: String?): File? {
            if (storedVideoPath.isNullOrBlank()) return null
            val stored = File(storedVideoPath)
            if (!stored.nameWithoutExtension.endsWith(TRIMMED_SUFFIX)) return null
            val rawName = stored.nameWithoutExtension.removeSuffix(TRIMMED_SUFFIX) + "." + stored.extension
            return File(stored.parentFile, rawName)
        }

        /**
         * The trimmed clip beside a stored video that is itself the recording (sets saved by older installs, and
         * sets whose trim produced no clip), or null when the stored video is already the trimmed clip.
         */
        fun trimmedClipBesideRecording(storedVideoPath: String?): File? {
            if (storedVideoPath.isNullOrBlank()) return null
            val stored = File(storedVideoPath)
            if (stored.nameWithoutExtension.endsWith(TRIMMED_SUFFIX)) return null
            return File(stored.parentFile, stored.nameWithoutExtension + TRIMMED_SUFFIX + "." + stored.extension)
        }

        /**
         * REC-6 / Section 12 (M_DEL1B): the video of one set, in every copy the app keeps: the stored clip, the
         * copy made for upload, and the untrimmed recording kept beside the clip. The tracking file and the
         * snippet clips are not among them; they stay when only the video is deleted.
         */
        fun videoFilesOf(set: SetEntity): List<File> = listOfNotNull(
            set.videoUri?.takeIf { it.isNotBlank() }?.let(::File),
            set.proxyVideoUri?.takeIf { it.isNotBlank() }?.let(::File),
            untrimmedRecordingFor(set.videoUri),
            trimmedClipBesideRecording(set.videoUri)
        )

        /**
         * REC-6 (M_DEL1): the files stored for one set besides its snippet clips: its video in every copy
         * ([videoFilesOf]) and the tracking file.
         */
        fun storedFilesOf(set: SetEntity): List<File> =
            videoFilesOf(set) + listOfNotNull(set.landmarkFileUri?.takeIf { it.isNotBlank() }?.let(::File))

        /** REC-2: the name of the recording a stored video was cut from (`<name>_trimmed.mp4` gives `<name>`). */
        fun recordingNameOf(storedVideoPath: String?): String? =
            storedVideoPath?.takeIf { it.isNotBlank() }?.let { File(it).nameWithoutExtension.removeSuffix(TRIMMED_SUFFIX) }

        /** REC-2 (M_DEL2): the name of the recording a stored landmark file came from (`<name>_landmarks.json` gives `<name>`). */
        fun recordingNameOfLandmark(storedLandmarkPath: String?): String? =
            storedLandmarkPath?.takeIf { it.isNotBlank() }?.let { File(it).nameWithoutExtension.removeSuffix(LANDMARKS_SUFFIX) }

        /**
         * REC-2 (M_DEL1B): whether [file] is a live recording that no set was saved from, given the recordings
         * the saved sets were cut from ([recordingNameOf]). The files the app makes from a recording are never
         * one: the trimmed clip, the snippet clips, and the copy made for upload. Taking such a file for a
         * recording would save a set a second time and send it to the AI review again.
         */
        fun isRecordingWithNoSet(file: File, savedRecordingNames: Set<String>): Boolean {
            val name = file.nameWithoutExtension
            return file.isFile &&
                file.name.startsWith(LIVE_RECORDING_PREFIX) &&
                file.extension.equals("mp4", ignoreCase = true) &&
                !name.endsWith(TRIMMED_SUFFIX) &&
                !name.contains(SNIPPET_MARKER) &&
                !name.contains(VideoProcessor.UPLOAD_PROXY_SUFFIX) &&
                file.length() > MIN_RECORDING_BYTES &&
                name !in savedRecordingNames
        }

        private const val LIVE_RECORDING_PREFIX = "live_set_"
        private const val SNIPPET_MARKER = "_snippet_"

        /** A file this small is a placeholder, not a recording. */
        private const val MIN_RECORDING_BYTES = 32_768L

        private fun pathKey(file: File): String = file.absoluteFile.normalize().path
        private const val BYTES_PER_GB = 1024.0 * 1024.0 * 1024.0
    }

    /**
     * REC-6 / REC-2 / GEM-8 (M_DEL1): deletes one set, its files first and its rows last.
     *
     * The untrimmed recording kept beside the clip goes with the set. Left on disk it is a recording with no set,
     * which the import of unsaved recordings (REC-2) takes for a set that was never saved: it brings the deleted
     * set back and has it reviewed, and paid for, again (owner report 2026-12-14). The files go before the row
     * because that import reads the sets first and the folder second: while the row exists the recording still
     * belongs to it, and by the time the row is gone the recording is gone too.
     *
     * The snippet clips of every review of the set are deleted, not only those of the latest review. A file that
     * another set also points at (two sets saved from one recording) is kept, so deleting one of them does not
     * take the other's video.
     *
     * [deleteFile] is how a file is removed; tests replace it to see what is deleted and when.
     */
    suspend fun deleteSetWithStoredFiles(
        setId: Long,
        deleteFile: (File) -> Boolean = { it.delete() }
    ) = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val initialSet = dao.getSetById(setId)
        val claimName = recordingNameOf(initialSet?.videoUri) ?: recordingNameOfLandmark(initialSet?.landmarkFileUri)
        LiveRecordingClaims.withClaim(claimName) {
            val set = dao.getSetById(setId)
            if (set != null) {
                val ownFiles = storedFilesOf(set) + dao.getSnippetFileUrisForSet(setId).map(::File)
                deleteUnlessUsedByAnotherSet(ownFiles, setId, deleteFile)
            }
            dao.deleteSetById(setId)
        }
    }

    /**
     * Section 12 / REC-6 / REC-2 / GEM-8 (M_DEL1B): deletes the video of one set and keeps its numbers, tracking
     * file, snippet clips and reviews. Used by "Delete Video from Phone" and by the retention sweep.
     *
     * The video goes in every copy ([videoFilesOf]), the untrimmed recording included. Before, both deleted the
     * clip and left the recording: the video the lifter had asked to delete was still on the phone, and once the
     * set no longer pointed at its clip the recording was one with no set, which the import of unsaved recordings
     * (REC-2) saved as a second set and sent to the AI review again. As in [deleteSetWithStoredFiles], the files
     * go before the row is changed, and a file another set also uses is kept.
     */
    suspend fun deleteSetVideoKeepMetrics(
        setId: Long,
        deleteFile: (File) -> Boolean = { it.delete() }
    ) = withContext(Dispatchers.IO) {
        val dao = database.dao()
        val initialSet = dao.getSetById(setId) ?: return@withContext
        val claimName = recordingNameOf(initialSet.videoUri) ?: recordingNameOfLandmark(initialSet.landmarkFileUri)
        LiveRecordingClaims.withClaim(claimName) {
            val set = dao.getSetById(setId) ?: return@withClaim
            deleteUnlessUsedByAnotherSet(videoFilesOf(set), setId, deleteFile)
            dao.clearSetVideoKeepMetrics(setId)
        }
    }

    /** Deletes each of [files] once, except those a set other than [setId] also points at. */
    private suspend fun deleteUnlessUsedByAnotherSet(files: List<File>, setId: Long, deleteFile: (File) -> Boolean) {
        val dao = database.dao()
        val usedByOtherSets = buildSet {
            dao.getAllSets().filter { it.id != setId }.forEach { other -> storedFilesOf(other).forEach { add(pathKey(it)) } }
            dao.getSnippetFileUrisOfOtherSets(setId).forEach { add(pathKey(File(it))) }
        }
        for (file in files.distinctBy(::pathKey)) {
            if (pathKey(file) !in usedByOtherSets) runCatching { deleteFile(file) }
        }
    }

    suspend fun enforceRetentionAndEvaluateStorage(
        appSettings: ModelAndAppSettings,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): StorageStatusSummary = withContext(Dispatchers.IO) {
        val dao = database.dao()
        var deletedCount = 0

        val retentionDays = appSettings.rawVideoRetentionDays
        if (retentionDays > 0) {
            val cutoffMs = clock.nowMs() - retentionDays.toLong() * MILLIS_PER_DAY
            val baselines = dao.getAllBaselines()
            val allSets = dao.getAllSets()

            // Protect any set whose rep is referenced by an active Personal Baseline ("unless pinned", Section 12)
            val baselineRepIds = baselines.mapNotNull { it.referenceRepId }.toSet()
            val pinnedSetIds = mutableSetOf<Long>()
            if (baselineRepIds.isNotEmpty()) {
                for (s in allSets) {
                    val reps = dao.getRepsForSet(s.id)
                    if (reps.any { it.id in baselineRepIds }) {
                        pinnedSetIds += s.id
                    }
                }
            }

            for (set in allSets) {
                val hasVideo = !set.videoUri.isNullOrBlank() || !set.proxyVideoUri.isNullOrBlank()
                if (hasVideo && set.createdAt < cutoffMs && set.id !in pinnedSetIds && set.status != "queued") {
                    // M_DEL1B: the untrimmed recording goes with the clip (see deleteSetVideoKeepMetrics)
                    deleteSetVideoKeepMetrics(set.id)
                    deletedCount += 1
                }
            }
        }

        // REC-6: untrimmed recordings are kept beside the stored clip for retainUntrimmedRecordingHours so a
        // wrongly cut clip stays recoverable, then deleted. Only a recording whose trimmed clip still exists is
        // removed, so a set is never left without its video.
        var deletedUntrimmedCount = 0
        val untrimmedCutoffMs = clock.nowMs() - appSettings.retainUntrimmedRecordingHours.coerceAtLeast(0) * MILLIS_PER_HOUR
        for (set in dao.getAllSets()) {
            val untrimmed = untrimmedRecordingFor(set.videoUri) ?: continue
            val trimmedExists = set.videoUri?.let { File(it).exists() } == true
            if (trimmedExists && untrimmed.exists() && set.createdAt <= untrimmedCutoffMs && set.status != "queued") {
                if (runCatching { untrimmed.delete() }.getOrDefault(false)) deletedUntrimmedCount += 1
            }
        }

        val freeBytes = freeBytesProvider?.invoke() ?: readAvailableBytes()
        val freeGb = freeBytes / BYTES_PER_GB
        val isLow = freeGb < thresholds.nfr5MinFreeStorageGb
        StorageStatusSummary(
            freeStorageGb = freeGb,
            isLowStorageWarning = isLow,
            deletedExpiredSetVideosCount = deletedCount,
            deletedUntrimmedRecordingsCount = deletedUntrimmedCount
        )
    }

    private fun readAvailableBytes(): Long {
        return try {
            val statFs = StatFs(Environment.getDataDirectory().path)
            val avail = statFs.availableBytes
            if (avail > 0L) avail else context.filesDir.usableSpace
        } catch (_: Throwable) {
            context.filesDir.usableSpace
        }
    }
}
