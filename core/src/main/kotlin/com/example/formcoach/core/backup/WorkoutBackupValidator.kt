package com.example.formcoach.core.backup

import java.security.MessageDigest

/**
 * PRD Section 12 (`DATA-2`, `DATA-3`, `SEC-1`, ADR 20):
 * Strict validation, path-safety checks, SHA-256 helpers, and API-key redaction for FormCoach backup archives.
 */
object WorkoutBackupValidator {
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val SAFE_MEDIA_FILE_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
    private val GOOGLE_API_KEY_REGEX = Regex("AIza[0-9A-Za-z_\\-]{20,}")
    private val SAFE_EXT_REGEX = Regex("^[a-z0-9]{1,8}$")

    fun newSha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX_CHARS[v ushr 4])
            append(HEX_CHARS[v and 0x0F])
        }
    }

    fun sha256Hex(bytes: ByteArray): String = toHex(newSha256().digest(bytes))

    private const val HEX_CHARS = "0123456789abcdef"

    /** Defense-in-depth scrubbing so stored raw error blobs can never leak a Gemini API key (`SEC-1`). */
    fun redactSecrets(input: String, activeApiKey: String = ""): String {
        var scrubbed = input.replace(GOOGLE_API_KEY_REGEX, "[REDACTED_API_KEY]")
        if (activeApiKey.isNotBlank()) {
            scrubbed = scrubbed.replace(activeApiKey, "[REDACTED_API_KEY]")
        }
        return scrubbed
    }

    /** Produces a safe flat archive path under `media/` from a sequential index, kind, and file extension. */
    fun buildMediaEntryPath(index: Int, kind: String, rawExtension: String): String {
        require(index > 0) { "index must be positive" }
        require(kind in WorkoutBackupFormat.ALLOWED_MEDIA_KINDS) { "Unsupported media kind: $kind" }
        val cleanExt = rawExtension.lowercase().trim()
        val ext = if (SAFE_EXT_REGEX.matches(cleanExt)) cleanExt else "bin"
        val padded = index.toString().padStart(5, '0')
        return "${WorkoutBackupFormat.MEDIA_PREFIX}m_${padded}_${kind}.$ext"
    }

    /** Rejects absolute paths, backslashes, traversal segments (`..`, `.`), drive letters, NUL bytes, and directories. */
    fun isSafeArchiveEntryPath(path: String): Boolean {
        if (path.isEmpty() || path.length > 256) return false
        if (path.startsWith('/') || path.endsWith('/') || '\\' in path || ':' in path || '\u0000' in path) return false
        val segments = path.split('/')
        return segments.all { seg -> seg.isNotEmpty() && seg != "." && seg != ".." }
    }

    /** Media entries must be flat, safe filenames directly inside `media/`. */
    fun isSafeMediaEntryPath(path: String): Boolean {
        if (!isSafeArchiveEntryPath(path) || !path.startsWith(WorkoutBackupFormat.MEDIA_PREFIX)) return false
        val fileName = path.removePrefix(WorkoutBackupFormat.MEDIA_PREFIX)
        if ('/' in fileName || ".." in fileName) return false
        return SAFE_MEDIA_FILE_REGEX.matches(fileName)
    }

    /** Returns `true` only for entry names permitted in a FormCoach backup ZIP. */
    fun isAllowedArchiveEntry(path: String): Boolean =
        path == WorkoutBackupFormat.MANIFEST_ENTRY ||
            path == WorkoutBackupFormat.DATA_ENTRY ||
            isSafeMediaEntryPath(path)

    fun validateManifest(manifest: WorkoutBackupManifest): List<String> {
        val errors = mutableListOf<String>()
        if (manifest.format != WorkoutBackupFormat.FORMAT_ID) {
            errors += "Unsupported backup format: '${manifest.format}'."
        }
        if (manifest.version != WorkoutBackupFormat.VERSION) {
            errors += "Incompatible backup version ${manifest.version} (expected ${WorkoutBackupFormat.VERSION})."
        }
        if (manifest.schemaVersion !in 1..WorkoutBackupFormat.MAX_SUPPORTED_SCHEMA_VERSION) {
            errors += "Incompatible database schema version ${manifest.schemaVersion} (max supported ${WorkoutBackupFormat.MAX_SUPPORTED_SCHEMA_VERSION})."
        }
        if (manifest.dataBytes !in 1L..WorkoutBackupFormat.MAX_DATA_JSON_BYTES) {
            errors += "Invalid data payload size (${manifest.dataBytes} bytes)."
        }
        if (!SHA256_REGEX.matches(manifest.dataSha256)) {
            errors += "Invalid data checksum format in manifest."
        }
        if (manifest.media.size > WorkoutBackupFormat.MAX_MEDIA_ENTRIES) {
            errors += "Too many media entries (${manifest.media.size})."
        }
        if (!manifest.includesMedia && manifest.media.isNotEmpty()) {
            errors += "Manifest declares no media, yet lists ${manifest.media.size} media entries."
        }
        val seenPaths = mutableSetOf<String>()
        for (entry in manifest.media) {
            if (!isSafeMediaEntryPath(entry.entryPath)) {
                errors += "Unsafe media entry path: '${entry.entryPath}'."
            } else if (!seenPaths.add(entry.entryPath)) {
                errors += "Duplicate media entry path: '${entry.entryPath}'."
            }
            if (entry.kind !in WorkoutBackupFormat.ALLOWED_MEDIA_KINDS) {
                errors += "Unsupported media kind '${entry.kind}' for '${entry.entryPath}'."
            }
            if (entry.sizeBytes < 0L) {
                errors += "Negative size for media entry '${entry.entryPath}'."
            }
            if (!SHA256_REGEX.matches(entry.sha256)) {
                errors += "Invalid checksum format for media entry '${entry.entryPath}'."
            }
        }
        return errors
    }

    /**
     * Validates record counts, unique positive IDs, every Room foreign-key link, media entry references,
     * and finite numeric fields before any database write or media move occurs.
     */
    fun validatePayload(manifest: WorkoutBackupManifest, payload: WorkoutBackupPayload): List<String> {
        val errors = mutableListOf<String>()
        if (payload.counts() != manifest.counts) {
            errors += "Record counts do not match the backup manifest."
        }

        val profileIds = collectUniquePositiveIds("lifterProfiles", payload.lifterProfiles.map { it.id }, errors)
        collectUniquePositiveIds("baselines", payload.baselines.map { it.id }, errors)
        val sessionIds = collectUniquePositiveIds("sessions", payload.sessions.map { it.id }, errors)
        val setIds = collectUniquePositiveIds("sets", payload.sets.map { it.id }, errors)
        val repIds = collectUniquePositiveIds("reps", payload.reps.map { it.id }, errors)
        collectUniquePositiveIds("faults", payload.faults.map { it.id }, errors)
        collectUniquePositiveIds("cueLogs", payload.cueLogs.map { it.id }, errors)
        val reportIds = collectUniquePositiveIds("coachReports", payload.coachReports.map { it.id }, errors)
        collectUniquePositiveIds("snippets", payload.snippets.map { it.id }, errors)
        collectUniquePositiveIds("feedback", payload.feedback.map { it.id }, errors)
        collectUniquePositiveIds("groundTruthRepLabels", payload.groundTruthRepLabels.map { it.id }, errors)
        collectUniquePositiveIds("setEvalRatings", payload.setEvalRatings.map { it.id }, errors)
        collectUniquePositiveIds("issueQuestions", payload.issueQuestions.map { it.id }, errors)

        val mediaByPath = manifest.media.associateBy { it.entryPath }

        for (p in payload.lifterProfiles) {
            if (!p.heightCm.isFinite() || p.heightCm <= 0.0) {
                errors += "Profile ${p.id} has an invalid height."
            }
        }
        for (b in payload.baselines) {
            if (b.lift.isBlank() || b.variant.isBlank() || !b.romCm.isFinite()) {
                errors += "Baseline ${b.id} has invalid fields."
            }
        }
        // Note: SessionEntity.lifterId is not a Room FK and historical/test rows may use lifterId=1 without a profile row.
        for (s in payload.sessions) {
            if (s.lifterId <= 0L) {
                errors += "Session ${s.id} has a non-positive lifterId."
            } else if (profileIds.isNotEmpty() && s.lifterId !in profileIds) {
                errors += "Session ${s.id} references missing profile ${s.lifterId}."
            }
        }
        for (s in payload.sets) {
            if (s.sessionId !in sessionIds) {
                errors += "Set ${s.id} references missing workout session ${s.sessionId}."
            }
            if (s.lift.isBlank() || s.variant.isBlank()) {
                errors += "Set ${s.id} is missing lift or variant."
            }
            if (!s.scalePxPerCm.isFinite() || (s.load != null && !s.load.isFinite()) || (s.userRpe != null && !s.userRpe.isFinite())) {
                errors += "Set ${s.id} contains a non-finite number."
            }
            if (s.countOnlyReps < 0) {
                errors += "Set ${s.id} has negative countOnlyReps."
            }
            if (s.videoMediaPath != null) {
                val entry = mediaByPath[s.videoMediaPath]
                if (entry == null || entry.kind != WorkoutBackupFormat.MEDIA_KIND_VIDEO) {
                    errors += "Set ${s.id} references missing or mismatched video '${s.videoMediaPath}'."
                }
            }
            if (s.landmarkMediaPath != null) {
                val entry = mediaByPath[s.landmarkMediaPath]
                if (entry == null || entry.kind != WorkoutBackupFormat.MEDIA_KIND_LANDMARK) {
                    errors += "Set ${s.id} references missing or mismatched landmark file '${s.landmarkMediaPath}'."
                }
            }
        }
        for (r in payload.reps) {
            if (r.setId !in setIds) {
                errors += "Rep ${r.id} references missing set ${r.setId}."
            }
            if (!r.romCm.isFinite() || !r.maxBarDeviationCm.isFinite() || !r.peakVelocityMpS.isFinite() ||
                !r.meanVelocityMpS.isFinite() || (r.hipShoulderRiseRatio != null && !r.hipShoulderRiseRatio.isFinite())
            ) {
                errors += "Rep ${r.id} contains a non-finite number."
            }
        }
        for (f in payload.faults) {
            if (f.repId !in repIds) {
                errors += "Fault ${f.id} references missing rep ${f.repId}."
            }
            if (!f.confidence.isFinite() || !f.measuredValue.isFinite() || !f.thresholdUsed.isFinite()) {
                errors += "Fault ${f.id} contains a non-finite number."
            }
        }
        for (c in payload.cueLogs) {
            if (c.setId !in setIds) {
                errors += "Cue log ${c.id} references missing set ${c.setId}."
            }
        }
        for (cr in payload.coachReports) {
            if (cr.setId !in setIds) {
                errors += "Coach report ${cr.id} references missing set ${cr.setId}."
            }
            if (!cr.actualCostUsd.isFinite()) {
                errors += "Coach report ${cr.id} contains a non-finite cost."
            }
        }
        for (sn in payload.snippets) {
            if (sn.reportId !in reportIds) {
                errors += "Snippet ${sn.id} references missing coach report ${sn.reportId}."
            }
            if (sn.mediaPath != null) {
                val entry = mediaByPath[sn.mediaPath]
                if (entry == null || entry.kind != WorkoutBackupFormat.MEDIA_KIND_SNIPPET) {
                    errors += "Snippet ${sn.id} references missing or mismatched snippet file '${sn.mediaPath}'."
                }
            }
        }
        val seenGtKeys = mutableSetOf<Pair<Long, Int>>()
        for (gt in payload.groundTruthRepLabels) {
            if (gt.setId !in setIds) {
                errors += "Ground-truth label ${gt.id} references missing set ${gt.setId}."
            }
            if (!seenGtKeys.add(gt.setId to gt.repNumber)) {
                errors += "Duplicate ground-truth label for set ${gt.setId}, rep ${gt.repNumber}."
            }
            if (gt.primaryFaultClipSec != null && !gt.primaryFaultClipSec.isFinite()) {
                errors += "Ground-truth label ${gt.id} contains a non-finite timestamp."
            }
        }
        for (er in payload.setEvalRatings) {
            if (er.setId !in setIds) {
                errors += "Eval rating ${er.id} references missing set ${er.setId}."
            }
        }
        for (iq in payload.issueQuestions) {
            if (iq.setId !in setIds) {
                errors += "Follow-up question ${iq.id} references missing set ${iq.setId}."
            }
            if (!iq.costUsd.isFinite()) {
                errors += "Follow-up question ${iq.id} contains a non-finite cost."
            }
        }
        return errors
    }

    private fun collectUniquePositiveIds(table: String, ids: List<Long>, errors: MutableList<String>): Set<Long> {
        val seen = HashSet<Long>(ids.size)
        for (id in ids) {
            if (id <= 0L) {
                errors += "Table '$table' contains a non-positive ID ($id)."
            } else if (!seen.add(id)) {
                errors += "Table '$table' contains a duplicate ID ($id)."
            }
        }
        return seen
    }
}
