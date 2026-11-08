package com.example.formcoach.core.time

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * REC-4, REC-5, REC-7, GEM-6, GEM-18:
 * Canonical time base is raw recording time (`t_rec`, in milliseconds from the original recording start).
 * - Clip time: `t_clip = t_rec - actualSyncTrimStartMs`
 * - Upload time: `t_up` defined by a piecewise-linear remap table when rest compression is applied,
 *   or identical to `t_clip` when uncompressed.
 */
@Serializable
data class PiecewiseSegment(
    val clipStartMs: Long,
    val clipEndMs: Long,
    val upStartMs: Long,
    val upEndMs: Long
) {
    init {
        require(clipEndMs >= clipStartMs) { "clipEndMs ($clipEndMs) must be >= clipStartMs ($clipStartMs)" }
        require(upEndMs >= upStartMs) { "upEndMs ($upEndMs) must be >= upStartMs ($upStartMs)" }
    }

    val clipDurationMs: Long get() = clipEndMs - clipStartMs
    val upDurationMs: Long get() = upEndMs - upStartMs
}

@Serializable
data class RestCompressionTable(
    val segments: List<PiecewiseSegment>
) {
    val totalClipDurationMs: Long
        get() = segments.lastOrNull()?.clipEndMs ?: 0L

    val totalUpDurationMs: Long
        get() = segments.lastOrNull()?.upEndMs ?: 0L

    fun clipToUpMs(tClipMs: Long): Long {
        if (segments.isEmpty()) return tClipMs
        val clamped = tClipMs.coerceIn(0L, totalClipDurationMs)
        val seg = segments.firstOrNull { clamped in it.clipStartMs..it.clipEndMs }
            ?: segments.last()
        if (seg.clipDurationMs == 0L) return seg.upStartMs
        val fraction = (clamped - seg.clipStartMs).toDouble() / seg.clipDurationMs.toDouble()
        return seg.upStartMs + (fraction * seg.upDurationMs).roundToLong()
    }

    fun upToClipMs(tUpMs: Long): Long {
        if (segments.isEmpty()) return tUpMs
        val clamped = tUpMs.coerceIn(0L, totalUpDurationMs)
        val seg = segments.firstOrNull { clamped in it.upStartMs..it.upEndMs }
            ?: segments.last()
        if (seg.upDurationMs == 0L) return seg.clipStartMs
        val fraction = (clamped - seg.upStartMs).toDouble() / seg.upDurationMs.toDouble()
        return seg.clipStartMs + (fraction * seg.clipDurationMs).roundToLong()
    }

    companion object {
        fun identity(clipDurationMs: Long): RestCompressionTable {
            val safeDuration = max(0L, clipDurationMs)
            return RestCompressionTable(
                listOf(
                    PiecewiseSegment(
                        clipStartMs = 0L,
                        clipEndMs = safeDuration,
                        upStartMs = 0L,
                        upEndMs = safeDuration
                    )
                )
            )
        }

        /**
         * GEM-18: Compress inter-rep rests longer than [maxRestBeforeCompressMs] (default 3000 ms)
         * down to [compressedRestMs] (default 1000 ms).
         */
        fun fromPauseWindows(
            clipDurationMs: Long,
            pauseRangesClipMs: List<LongRange>,
            maxRestBeforeCompressMs: Long = 3_000L,
            compressedRestMs: Long = 1_000L
        ): RestCompressionTable {
            if (clipDurationMs <= 0L || pauseRangesClipMs.isEmpty()) {
                return identity(clipDurationMs)
            }
            val sortedPauses = pauseRangesClipMs
                .map { it.first.coerceAtLeast(0L)..it.last.coerceAtMost(clipDurationMs) }
                .filter { it.last - it.first > maxRestBeforeCompressMs }
                .sortedBy { it.first }

            if (sortedPauses.isEmpty()) {
                return identity(clipDurationMs)
            }

            val segments = mutableListOf<PiecewiseSegment>()
            var cursorClip = 0L
            var cursorUp = 0L

            for (pause in sortedPauses) {
                if (pause.first < cursorClip) continue
                if (pause.first > cursorClip) {
                    val activeLen = pause.first - cursorClip
                    segments += PiecewiseSegment(
                        clipStartMs = cursorClip,
                        clipEndMs = pause.first,
                        upStartMs = cursorUp,
                        upEndMs = cursorUp + activeLen
                    )
                    cursorUp += activeLen
                }
                val pauseLen = pause.last - pause.first
                val targetLen = min(pauseLen, compressedRestMs)
                segments += PiecewiseSegment(
                    clipStartMs = pause.first,
                    clipEndMs = pause.last,
                    upStartMs = cursorUp,
                    upEndMs = cursorUp + targetLen
                )
                cursorClip = pause.last
                cursorUp += targetLen
            }

            if (cursorClip < clipDurationMs) {
                val tailLen = clipDurationMs - cursorClip
                segments += PiecewiseSegment(
                    clipStartMs = cursorClip,
                    clipEndMs = clipDurationMs,
                    upStartMs = cursorUp,
                    upEndMs = cursorUp + tailLen
                )
            }

            return RestCompressionTable(segments)
        }
    }
}

@Serializable
data class ValidatedTimestampRange(
    val rawStartMs: Long,
    val rawEndMs: Long,
    val clipStartMs: Long,
    val clipEndMs: Long,
    val wasOutOfRange: Boolean
)

@Serializable
data class SnippetWindow(
    val rawStartMs: Long,
    val rawEndMs: Long,
    val clipStartMs: Long,
    val clipEndMs: Long
)

/**
 * Handles all conversions between `t_rec`, `t_clip`, and `t_up` (REC-4, REC-5, GEM-6).
 */
@Serializable
data class RecordingTimeMapping(
    val actualSyncTrimStartMs: Long,
    val storedClipDurationMs: Long,
    val restCompressionTable: RestCompressionTable? = null
) {
    val sentDurationMs: Long
        get() = restCompressionTable?.totalUpDurationMs ?: storedClipDurationMs

    fun rawToClipMs(tRecMs: Long): Long =
        (tRecMs - actualSyncTrimStartMs).coerceIn(0L, storedClipDurationMs)

    fun clipToRawMs(tClipMs: Long): Long =
        tClipMs.coerceIn(0L, storedClipDurationMs) + actualSyncTrimStartMs

    fun rawToSentMs(tRecMs: Long): Long {
        val clipMs = rawToClipMs(tRecMs)
        return restCompressionTable?.clipToUpMs(clipMs) ?: clipMs
    }

    fun sentToRawMs(tSentMs: Long): Long {
        val clipMs = restCompressionTable?.upToClipMs(tSentMs) ?: tSentMs.coerceIn(0L, storedClipDurationMs)
        return clipToRawMs(clipMs)
    }

    /**
     * REC-4: Every timestamp returned by Gemini is interpreted in the time base of what was
     * actually sent (t_up if compressed, else t_clip) and converted to t_rec before it is
     * stored, displayed or used to cut a snippet. Out-of-range values are flagged and clamped.
     */
    fun validateAndConvertGeminiRange(
        startSeconds: Double,
        endSeconds: Double
    ): ValidatedTimestampRange {
        val sentMaxSec = sentDurationMs / 1000.0
        val rawStartSec = min(startSeconds, endSeconds)
        val rawEndSec = max(startSeconds, endSeconds)
        val outOfRange = rawStartSec < 0.0 || rawEndSec > sentMaxSec + 1e-6 || startSeconds > endSeconds

        val clampedStartMs = (rawStartSec.coerceIn(0.0, sentMaxSec) * 1000.0).roundToLong()
        val clampedEndMs = (rawEndSec.coerceIn(0.0, sentMaxSec) * 1000.0).roundToLong()

        val clipStartMs = restCompressionTable?.upToClipMs(clampedStartMs) ?: clampedStartMs
        val clipEndMs = restCompressionTable?.upToClipMs(clampedEndMs) ?: clampedEndMs

        return ValidatedTimestampRange(
            rawStartMs = clipToRawMs(clipStartMs),
            rawEndMs = clipToRawMs(max(clipStartMs, clipEndMs)),
            clipStartMs = clipStartMs,
            clipEndMs = max(clipStartMs, clipEndMs),
            wasOutOfRange = outOfRange
        )
    }

    /**
     * GEM-6 & REC-5: Snippets are cut from the stored clip using t_rec converted to the clip's
     * own offset, padded by [paddingMs] (default 500 ms) on each side.
     */
    fun computeSnippetWindow(
        issueRawStartMs: Long,
        issueRawEndMs: Long,
        paddingMs: Long = 500L
    ): SnippetWindow {
        val minRaw = actualSyncTrimStartMs
        val maxRaw = actualSyncTrimStartMs + storedClipDurationMs
        val paddedRawStart = (min(issueRawStartMs, issueRawEndMs) - paddingMs).coerceIn(minRaw, maxRaw)
        val paddedRawEnd = (max(issueRawStartMs, issueRawEndMs) + paddingMs).coerceIn(paddedRawStart, maxRaw)
        return SnippetWindow(
            rawStartMs = paddedRawStart,
            rawEndMs = paddedRawEnd,
            clipStartMs = paddedRawStart - actualSyncTrimStartMs,
            clipEndMs = paddedRawEnd - actualSyncTrimStartMs
        )
    }
}
