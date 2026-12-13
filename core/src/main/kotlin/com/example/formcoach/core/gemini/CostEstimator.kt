package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.roundToInt

@Serializable
data class UsageMetadata(
    val promptTokenCount: Int,
    val candidatesTokenCount: Int,
    val thoughtsTokenCount: Int = 0,
    val cachedContentTokenCount: Int = 0
) {
    val totalOutputTokens: Int
        get() = candidatesTokenCount + thoughtsTokenCount
}

@Serializable
data class CostEstimate(
    val modelId: String,
    val videoFramesCount: Int,
    val videoInputTokens: Int,
    val keyframeCount: Int,
    val keyframeInputTokens: Int,
    val textInputTokens: Int,
    val totalInputTokens: Int,
    val estimatedOutputJsonTokens: Int,
    val estimatedThinkingTokens: Int,
    val totalOutputTokens: Int,
    val estimatedCostUsd: Double
)

/**
 * PRD Section 9.1 (GEM-8) & Appendix E:
 * Calculates input/output token counts and USD costs using [GeminiPrices] for the request date,
 * and calibrates the token estimator against actual `usage_metadata` returned by the API.
 */
class CostEstimator(
    private var calibrationMultiplier: Double = 1.0
) {
    fun currentCalibrationMultiplier(): Double = calibrationMultiplier

    fun estimateDebriefCost(
        clipDurationSec: Double,
        sampledFps: Int,
        videoResolution: MediaResolution = MediaResolution.LOW,
        keyframeCount: Int,
        keyframeResolution: MediaResolution = MediaResolution.MEDIUM,
        textWordCount: Int? = null,
        thinkingLevel: ThinkingLevel = ThinkingLevel.LOW,
        modelId: String = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
        cachedTokensEstimate: Int = 0,
        atEpochMs: Long = System.currentTimeMillis()
    ): CostEstimate {
        val frames = ceil(clipDurationSec.coerceAtLeast(0.0) * sampledFps.coerceAtLeast(1)).toInt()
        val videoTokens = frames * videoResolution.videoTokensPerFrame
        val imageTokens = keyframeCount.coerceAtLeast(0) * keyframeResolution.imageTokens
        val textTokens = if (textWordCount != null) {
            ceil(textWordCount.coerceAtLeast(0) * TOKENS_PER_WORD).toInt()
        } else {
            DEFAULT_STATIC_PREFIX_TOKENS + DEFAULT_DYNAMIC_TEXT_TOKENS
        }

        val rawInputTokens = videoTokens + imageTokens + textTokens
        val calibratedInputTokens = (rawInputTokens * calibrationMultiplier).roundToInt()

        val outputJsonTokens = DEFAULT_JSON_OUTPUT_TOKENS
        val thinkingTokens = thinkingLevel.estimatedThinkingTokens
        val totalOutputTokens = outputJsonTokens + thinkingTokens

        val cached = cachedTokensEstimate.coerceIn(0, calibratedInputTokens)
        val estimatedCostUsd = GeminiPrices.calculateCostUsd(
            modelId = modelId,
            usage = UsageMetadata(
                promptTokenCount = calibratedInputTokens,
                candidatesTokenCount = outputJsonTokens,
                thoughtsTokenCount = thinkingTokens,
                cachedContentTokenCount = cached
            ),
            atEpochMs = atEpochMs
        )

        return CostEstimate(
            modelId = modelId,
            videoFramesCount = frames,
            videoInputTokens = videoTokens,
            keyframeCount = keyframeCount,
            keyframeInputTokens = imageTokens,
            textInputTokens = textTokens,
            totalInputTokens = calibratedInputTokens,
            estimatedOutputJsonTokens = outputJsonTokens,
            estimatedThinkingTokens = thinkingTokens,
            totalOutputTokens = totalOutputTokens,
            estimatedCostUsd = estimatedCostUsd
        )
    }

    fun calculateActualCostUsd(
        modelId: String,
        usage: UsageMetadata,
        atEpochMs: Long = System.currentTimeMillis()
    ): Double = GeminiPrices.calculateCostUsd(modelId, usage, atEpochMs)

    /**
     * Calibrates the estimator against actual `usage_metadata` returned by Gemini (Appendix E.2).
     */
    fun calibrateWithActualUsage(estimatedInputTokens: Int, actualUsage: UsageMetadata) {
        if (estimatedInputTokens > 0 && actualUsage.promptTokenCount > 0) {
            val observedRatio = actualUsage.promptTokenCount.toDouble() / estimatedInputTokens.toDouble()
            calibrationMultiplier = (0.7 * calibrationMultiplier + 0.3 * observedRatio).coerceIn(0.5, 2.0)
        }
    }

    companion object {
        // Appendix E.1 & E.2 constants
        const val TOKENS_PER_WORD: Double = 1.3
        const val DEFAULT_JSON_OUTPUT_TOKENS: Int = 1_500

        /**
         * GEM-19 (M_COST1): measured token count of the single-copy trimmed coaching instructions + response
         * schema prefix on gemini-4-carbon (verified 2026-12-12: 8,864 via :countTokens, 8,985 cached prefix).
         */
        const val DEFAULT_STATIC_PREFIX_TOKENS: Int = 8_985

        /** Typical per-set lifter context, kinematic JSON, and optional previous-set section tokens. */
        const val DEFAULT_DYNAMIC_TEXT_TOKENS: Int = 2_400
    }
}
