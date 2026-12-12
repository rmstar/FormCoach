package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.ThresholdConfig
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * S2S-1: one recorded set, as far as the "previous set" rule needs to know it.
 *
 * [lift] and [variant] are the names the set is stored under right now, so a set whose lift the app corrected
 * (FB-4) counts as the corrected lift. [recordedAtMs] is when the recording started (epoch ms). [recordingKey]
 * identifies the recording itself (its video file); two sets with the same key are one recording stored twice.
 */
data class RecordedSetRef(
    val setId: Long,
    val lift: String,
    val variant: String,
    val load: Double?,
    val units: String,
    val recordedAtMs: Long,
    val recordingKey: String? = null
)

/**
 * S2S-1 (owner's rule, 2026-12-11): which earlier set a set is compared with.
 *
 * The previous set is the set recorded right before it with the same lift and the same variation, provided that
 * it was recorded on the same calendar day, at most `gemPreviousSetMaxGapMin` minutes earlier, and with the same
 * load. A load that was not entered on either set is taken to be the same.
 *
 * When the set right before it fails one of these, there is no previous set; an older set that would pass is
 * not looked for. A set recorded later is never the previous set, and neither is a second copy of the same
 * recording.
 */
object PreviousSetRule {

    /** Two entered loads this close are one load; only there to absorb floating-point noise. */
    private const val SAME_LOAD_TOLERANCE = 1e-6

    fun pick(
        current: RecordedSetRef,
        others: List<RecordedSetRef>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        zone: ZoneId = ZoneId.systemDefault()
    ): RecordedSetRef? {
        val rightBefore = others
            .filter { it.setId != current.setId }
            .filter { it.lift == current.lift && it.variant == current.variant }
            .filter { !isSameRecording(it, current) }
            .filter { it.recordedAtMs < current.recordedAtMs }
            .maxWithOrNull(compareBy<RecordedSetRef> { it.recordedAtMs }.thenBy { it.setId })
            ?: return null
        if (!isSameDay(rightBefore.recordedAtMs, current.recordedAtMs, zone)) return null
        if (gapMinutes(rightBefore, current) > thresholds.gemPreviousSetMaxGapMin) return null
        if (!isSameLoad(rightBefore, current)) return null
        return rightBefore
    }

    /** Minutes from the start of [earlier] to the start of [later]. */
    fun gapMinutes(earlier: RecordedSetRef, later: RecordedSetRef): Double =
        (later.recordedAtMs - earlier.recordedAtMs) / 60_000.0

    /** One recording stored twice: the same video file, or the very same start time. */
    fun isSameRecording(a: RecordedSetRef, b: RecordedSetRef): Boolean =
        (!a.recordingKey.isNullOrBlank() && a.recordingKey == b.recordingKey) || a.recordedAtMs == b.recordedAtMs

    fun isSameDay(aMs: Long, bMs: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(aMs).atZone(zone).toLocalDate() == Instant.ofEpochMilli(bMs).atZone(zone).toLocalDate()

    /**
     * The same load: both entered with the same number and unit, or not entered on at least one of the two
     * (then it is taken to be the same). Loads entered in different units are not converted and count as different.
     */
    fun isSameLoad(a: RecordedSetRef, b: RecordedSetRef): Boolean {
        val loadA = a.load ?: return true
        val loadB = b.load ?: return true
        return a.units.equals(b.units, ignoreCase = true) && abs(loadA - loadB) <= SAME_LOAD_TOLERANCE
    }
}

/** S2S-2: one issue the previous set's AI review reported, with the reps it named. */
@Serializable
data class PreviousSetIssue(
    val id: String,
    val title: String,
    val reps: List<Int>
)

/**
 * S2S-2: what the AI review is told about the previous set ([PreviousSetRule]): when it was, its load and rep
 * count, and what its own AI review said. Built only when that set has an AI review.
 */
@Serializable
data class PreviousSetContext(
    val setId: Long,
    /** Minutes between the start of that set and the start of this one. */
    val minutesBefore: Double,
    /** The load entered for that set; null when none was entered (then taken to be the same as this set's). */
    val load: Double?,
    val loadUnitsSymbol: String,
    /** Reps of that set as the app shows them; null when it shows none. */
    val repCount: Int?,
    val summary: String,
    val issues: List<PreviousSetIssue>,
    val nextSetFocus: String?
)

/** S2S-2 / S2S-3: the sentence in which an AI review compares the set with the previous one (`progress_vs_previous`). */
object PreviousSetComparison {
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * A comparison is kept only when the request described a previous set. Without one the model had nothing to
     * compare with (it is told to leave the field empty), so a sentence it wrote anyway is dropped. Every review
     * stored from 2026-12-11 on therefore has a comparison only together with the set it was compared with.
     */
    fun keepOnlyWhenGrounded(report: CoachReportDto, previousSet: PreviousSetContext?): CoachReportDto =
        if (previousSet == null && !report.progressVsPrevious.isNullOrBlank()) report.copy(progressVsPrevious = null) else report

    /** The comparison sentence of a stored review (its raw JSON); null when it has none. */
    fun sentenceOf(reviewRawJson: String?): String? {
        if (reviewRawJson.isNullOrBlank()) return null
        val root = runCatching { lenientJson.parseToJsonElement(reviewRawJson) }.getOrNull() as? JsonObject ?: return null
        val value = root["progress_vs_previous"] as? JsonPrimitive ?: return null
        if (!value.isString) return null
        return value.content.trim().takeIf { it.isNotEmpty() }
    }
}
