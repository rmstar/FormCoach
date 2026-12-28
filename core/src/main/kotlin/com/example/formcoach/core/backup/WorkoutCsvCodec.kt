package com.example.formcoach.core.backup

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.trends.RpeScale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * PRD Section 12 (`DATA-1`, ADR 20):
 * Spreadsheet-safe UTF-8 RFC 4180 CSV encoder (and companion parser for verification) emitting one row per
 * recorded set across all workout history. Missing values are left blank; text fields neutralize leading
 * spreadsheet formula triggers (`=`, `+`, `-`, `@`, `\t`, `\r`).
 */
object WorkoutCsvCodec {
    const val UTF8_BOM: Char = '\uFEFF'
    private const val CRLF: String = "\r\n"

    val HEADERS: List<String> = listOf(
        "recorded_at",
        "time_zone",
        "epoch_ms",
        "lift",
        "variant",
        "variant_confirmation",
        "suggested_variant",
        "weight",
        "unit",
        "reps",
        "rpe",
        "rir",
        "best_rep_velocity_mps",
        "mean_velocity_mps",
        "last_rep_velocity_mps",
        "velocity_loss_pct",
        "mean_bar_deviation_cm",
        "measurement_status",
        "analysis_reason",
        "review_status",
        "notes"
    )

    fun encode(
        sets: List<BackupSet>,
        repsBySetId: Map<Long, List<BackupRep>>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM)
        appendRow(sb, HEADERS)

        val ordered = sets.sortedWith(compareBy<BackupSet> { it.createdAt }.thenBy { it.id })
        for (set in ordered) {
            val countedReps = repsBySetId[set.id].orEmpty()
                .filter { it.counted }
                .sortedBy { it.repIndex }
            appendRow(sb, rowFor(set, countedReps, zoneId))
        }
        return sb.toString()
    }

    private fun rowFor(set: BackupSet, countedReps: List<BackupRep>, zoneId: ZoneId): List<String> {
        val recordedAt = Instant.ofEpochMilli(set.createdAt)
            .atZone(zoneId)
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

        val parsedLift = runCatching { LiftType.valueOf(set.lift) }.getOrNull()
        val parsedVariant = runCatching { LiftVariant.valueOf(set.variant) }.getOrNull()
        val suggestedVariant = set.aiSuggestedVariant?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { LiftVariant.valueOf(raw).fullName }.getOrDefault(raw)
        }.orEmpty()

        val confirmation = when {
            parsedVariant == null -> "unknown"
            !set.aiSuggestedVariant.isNullOrBlank() -> "disputed"
            set.variantUserSelected -> "confirmed"
            else -> "automatic"
        }

        val source = runCatching { SetAnalysisSource.valueOf(set.analysisSource) }.getOrNull()
        val isMeasuredSource = source == SetAnalysisSource.MEASURED || source == SetAnalysisSource.PLATE_TRACKED
        val repsCount: Int? = when {
            isMeasuredSource && countedReps.isNotEmpty() -> countedReps.size
            set.countOnlyReps > 0 -> set.countOnlyReps
            countedReps.isNotEmpty() -> countedReps.size
            else -> null
        }

        val rpe = set.userRpe?.takeIf { it.isFinite() }
        val rir = rpe?.takeIf { it > RpeScale.WARM_UP_RPE }?.let { RpeScale.repsInReserve(it) }

        val validSpeeds = if (isMeasuredSource) {
            countedReps.map { it.meanVelocityMpS }.filter { it.isFinite() && it > 0.0 }
        } else {
            emptyList()
        }
        val bestSpeed = validSpeeds.maxOrNull()
        val meanSpeed = if (validSpeeds.isNotEmpty()) validSpeeds.average() else null
        val lastSpeed = validSpeeds.lastOrNull()
        // Never emit a phantom 0% velocity loss on single-rep or unmeasured sets.
        val velocityLossPct = if (validSpeeds.size >= 2 && bestSpeed != null && lastSpeed != null && bestSpeed > 0.0) {
            max(0.0, ((bestSpeed - lastSpeed) / bestSpeed) * 100.0)
        } else {
            null
        }
        val validDeviations = if (isMeasuredSource) {
            countedReps.map { it.maxBarDeviationCm }.filter { it.isFinite() }.map(::abs)
        } else {
            emptyList()
        }
        val meanDeviation = if (validDeviations.isNotEmpty()) validDeviations.average() else null

        val measurementStatus = when {
            isMeasuredSource && countedReps.isNotEmpty() -> "measured"
            source == SetAnalysisSource.AI_ESTIMATE -> "ai_estimate"
            source == SetAnalysisSource.NOT_ANALYZED -> "not_measured"
            isMeasuredSource -> "not_measured"
            else -> set.analysisSource
        }
        val analysisReason = set.analysisReason.takeUnless { it.isBlank() || it == "NONE" }.orEmpty()

        val load = set.load?.takeIf { it.isFinite() }
        val unit = if (load != null) set.units.trim() else ""

        return listOf(
            recordedAt,
            sanitizeFormula(zoneId.id),
            set.createdAt.toString(),
            sanitizeFormula(parsedLift?.displayName ?: set.lift),
            sanitizeFormula(parsedVariant?.fullName ?: set.variant),
            confirmation,
            sanitizeFormula(suggestedVariant),
            load?.let(::formatCompactNumber).orEmpty(),
            sanitizeFormula(unit),
            repsCount?.toString().orEmpty(),
            rpe?.let(::formatCompactNumber).orEmpty(),
            rir?.let(::formatCompactNumber).orEmpty(),
            bestSpeed?.let(::formatSpeed).orEmpty(),
            meanSpeed?.let(::formatSpeed).orEmpty(),
            lastSpeed?.let(::formatSpeed).orEmpty(),
            velocityLossPct?.let { String.format(Locale.US, "%.1f", it) }.orEmpty(),
            meanDeviation?.let { String.format(Locale.US, "%.1f", it) }.orEmpty(),
            sanitizeFormula(measurementStatus),
            sanitizeFormula(analysisReason),
            sanitizeFormula(set.status),
            sanitizeFormula(set.notes)
        )
    }

    /** Neutralizes leading spreadsheet formula characters (OWASP CSV injection guidance) on text cells. */
    fun sanitizeFormula(value: String): String {
        if (value.isEmpty()) return value
        val first = value[0]
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'$value"
        }
        val trimmed = value.trimStart(' ')
        if (trimmed.isNotEmpty() && (trimmed[0] == '=' || trimmed[0] == '+' || trimmed[0] == '-' || trimmed[0] == '@' || trimmed[0] == '\t' || trimmed[0] == '\r')) {
            return "'$value"
        }
        return value
    }

    private fun formatCompactNumber(value: Double): String {
        val rounded = round(value)
        return if (abs(value - rounded) < 1e-6) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        }
    }

    private fun formatSpeed(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun appendRow(sb: StringBuilder, fields: List<String>) {
        for (i in fields.indices) {
            if (i > 0) sb.append(',')
            val field = fields[i]
            val needsQuotes = field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
            if (needsQuotes) {
                sb.append('"')
                for (ch in field) {
                    if (ch == '"') sb.append("\"\"") else sb.append(ch)
                }
                sb.append('"')
            } else {
                sb.append(field)
            }
        }
        sb.append(CRLF)
    }

    /** RFC 4180 CSV parser (strips an optional leading UTF-8 BOM). Used for round-trip verification. */
    fun parseRows(csv: String): List<List<String>> {
        val input = if (csv.startsWith(UTF8_BOM)) csv.substring(1) else csv
        if (input.isEmpty()) return emptyList()
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var i = 0
        var inQuotes = false
        while (i < input.length) {
            val ch = input[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < input.length && input[i + 1] == '"') {
                        field.append('"')
                        i += 2
                    } else {
                        inQuotes = false
                        i += 1
                    }
                } else {
                    field.append(ch)
                    i += 1
                }
            } else {
                when (ch) {
                    '"' -> {
                        require(field.isEmpty()) { "Unexpected quote inside unquoted CSV field at index $i" }
                        inQuotes = true
                        i += 1
                    }
                    ',' -> {
                        currentRow += field.toString()
                        field.clear()
                        i += 1
                    }
                    '\r', '\n' -> {
                        currentRow += field.toString()
                        field.clear()
                        rows += currentRow.toList()
                        currentRow.clear()
                        if (ch == '\r' && i + 1 < input.length && input[i + 1] == '\n') i += 2 else i += 1
                    }
                    else -> {
                        field.append(ch)
                        i += 1
                    }
                }
            }
        }
        require(!inQuotes) { "Unterminated quoted CSV field" }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += field.toString()
            rows += currentRow.toList()
        }
        return rows
    }
}
