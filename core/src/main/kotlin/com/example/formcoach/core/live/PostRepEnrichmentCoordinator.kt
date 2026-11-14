package com.example.formcoach.core.live

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PostRepEnrichmentContract
import com.example.formcoach.core.gemini.PostRepEnrichmentDto
import kotlinx.serialization.Serializable

/**
 * PRD Section 9.2 (GEM-12, GEM-13, GEM-14 — P1, off by default):
 * Pure-Kotlin coordinator governing when a post-rep enrichment call is dispatched,
 * when it auto-disables on touch-and-go sets (< 3 s inter-rep pause), and whether
 * a returned cue is spoken aloud vs. attached silently to the rep card.
 */
@Serializable
data class PostRepEnrichmentDecision(
    val speakAloud: Boolean,
    val attachToRepCard: Boolean,
    val reason: String,
    val spokenText: String? = null,
    val cardCue: String? = null,
    val cardTip: String? = null,
    val faultId: String? = null,
    val confidence: Double = 0.0
)

class PostRepEnrichmentCoordinator(
    private val settings: ModelAndAppSettings = ModelAndAppSettings(),
    private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
) {
    var disabledForTouchAndGoSet: Boolean = false
        private set

    fun resetForNewSet() {
        disabledForTouchAndGoSet = false
    }

    /**
     * GEM-14: Automatically disables post-rep enrichment for the remainder of the set
     * when an observed inter-rep pause is shorter than [ThresholdConfig.gem14MinPauseDurationSec] (3.0 s).
     */
    fun recordObservedInterRepPauseSec(pauseDurationSec: Double) {
        if (pauseDurationSec < thresholds.gem14MinPauseDurationSec) {
            disabledForTouchAndGoSet = true
        }
    }

    fun shouldRequestEnrichment(
        repCounted: Boolean,
        keyframeCount: Int
    ): Boolean {
        if (!settings.postRepEnrichmentEnabled) return false
        if (disabledForTouchAndGoSet) return false
        if (!repCounted) return false
        return keyframeCount in 1..5
    }

    /**
     * GEM-13: Spoken ONLY if:
     * 1. Validated against the Appendix C post-rep schema (<= 12w cue, <= 25w tip, CUE-11 safe)
     * 2. Arrives within [ThresholdConfig.gem13MaxDeliveryLatencySec] (default 4.0 s)
     * 3. Lifter is still in between-rep PAUSE
     * 4. No L1 library cue was already spoken for that rep
     * 5. Cue timing mode is not Silent (MODE_C)
     * Otherwise updates the rep card silently.
     */
    fun evaluateResponseJson(
        rawResponseJson: String,
        elapsedLatencyMs: Long,
        lifterStillInPause: Boolean,
        libraryCueAlreadySpokenForRep: Boolean,
        cueTimingMode: CueTimingMode = settings.cueTimingMode
    ): PostRepEnrichmentDecision {
        val parsed = PostRepEnrichmentContract.validateAndParse(rawResponseJson)
        val dto: PostRepEnrichmentDto = parsed.enrichment ?: return PostRepEnrichmentDecision(
            speakAloud = false,
            attachToRepCard = false,
            reason = "invalid_schema: ${parsed.errors.joinToString("; ")}"
        )

        if (disabledForTouchAndGoSet) {
            return cardOnly(dto, "gem14_touch_and_go_pause_under_limit")
        }
        val maxLatencyMs = (thresholds.gem13MaxDeliveryLatencySec * 1000.0).toLong()
        if (elapsedLatencyMs > maxLatencyMs) {
            return cardOnly(dto, "gem13_arrived_after_latency_cap_${elapsedLatencyMs}ms")
        }
        if (!lifterStillInPause) {
            return cardOnly(dto, "gem13_lifter_left_pause")
        }
        if (libraryCueAlreadySpokenForRep) {
            return cardOnly(dto, "gem13_library_cue_already_spoken")
        }
        if (cueTimingMode == CueTimingMode.MODE_C) {
            return cardOnly(dto, "cue_mode_silent")
        }

        return PostRepEnrichmentDecision(
            speakAloud = true,
            attachToRepCard = true,
            reason = "spoken_in_pause",
            spokenText = dto.correctionCue,
            cardCue = dto.correctionCue,
            cardTip = dto.tip,
            faultId = dto.id,
            confidence = dto.confidence
        )
    }

    private fun cardOnly(dto: PostRepEnrichmentDto, reason: String) = PostRepEnrichmentDecision(
        speakAloud = false,
        attachToRepCard = true,
        reason = reason,
        spokenText = null,
        cardCue = dto.correctionCue,
        cardTip = dto.tip,
        faultId = dto.id,
        confidence = dto.confidence
    )
}
