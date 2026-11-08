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
    val introductoryCostUsd: Double,
    val standardCostUsd: Double
)

/**
 * PRD Section 9.1 (GEM-8) & Appendix E:
 * Calculates input/output token counts and USD costs before sending a Gemini request,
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
        textWordCount: Int = 7_700,
        thinkingLevel: ThinkingLevel = ThinkingLevel.LOW,
        modelId: String = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
        cachedTokensEstimate: Int = 0
    ): CostEstimate {
        val frames = ceil(clipDurationSec.coerceAtLeast(0.0) * sampledFps.coerceAtLeast(1)).toInt()
        val videoTokens = frames * videoResolution.videoTokensPerFrame
        val imageTokens = keyframeCount.coerceAtLeast(0) * keyframeResolution.imageTokens
        val textTokens = ceil(textWordCount.coerceAtLeast(0) * TOKENS_PER_WORD).toInt()

        val rawInputTokens = videoTokens + imageTokens + textTokens
        val calibratedInputTokens = (rawInputTokens * calibrationMultiplier).roundToInt()

        val outputJsonTokens = DEFAULT_JSON_OUTPUT_TOKENS
        val thinkingTokens = thinkingLevel.estimatedThinkingTokens
        val totalOutputTokens = outputJsonTokens + thinkingTokens

        val isFlash = modelId.contains("flash", ignoreCase = true)
        val cached = cachedTokensEstimate.coerceIn(0, calibratedInputTokens)
        val uncachedInput = (calibratedInputTokens - cached).coerceAtLeast(0)

        val introInRate = if (isFlash) FLASH_INTRO_INPUT_PER_M else ARGON_INTRO_INPUT_PER_M
        val introOutRate = if (isFlash) FLASH_INTRO_OUTPUT_PER_M else ARGON_INTRO_OUTPUT_PER_M
        val introCacheRate = if (isFlash) FLASH_INTRO_CACHE_PER_M else ARGON_INTRO_CACHE_PER_M

        val stdInRate = if (isFlash) FLASH_STD_INPUT_PER_M else ARGON_STD_INPUT_PER_M
        val stdOutRate = if (isFlash) FLASH_STD_OUTPUT_PER_M else ARGON_STD_OUTPUT_PER_M
        val stdCacheRate = if (isFlash) FLASH_STD_CACHE_PER_M else ARGON_STD_CACHE_PER_M

        val introCost = (uncachedInput * introInRate + cached * introCacheRate + totalOutputTokens * introOutRate) / 1_000_000.0
        val stdCost = (uncachedInput * stdInRate + cached * stdCacheRate + totalOutputTokens * stdOutRate) / 1_000_000.0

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
            introductoryCostUsd = introCost,
            standardCostUsd = stdCost
        )
    }

    fun calculateActualCostUsd(
        modelId: String,
        usage: UsageMetadata,
        useStandardPricing: Boolean = false
    ): Double {
        val isFlash = modelId.contains("flash", ignoreCase = true)
        val cached = usage.cachedContentTokenCount.coerceIn(0, usage.promptTokenCount)
        val uncached = (usage.promptTokenCount - cached).coerceAtLeast(0)
        val outTokens = usage.totalOutputTokens

        return if (!useStandardPricing) {
            val inRate = if (isFlash) FLASH_INTRO_INPUT_PER_M else ARGON_INTRO_INPUT_PER_M
            val cacheRate = if (isFlash) FLASH_INTRO_CACHE_PER_M else ARGON_INTRO_CACHE_PER_M
            val outRate = if (isFlash) FLASH_INTRO_OUTPUT_PER_M else ARGON_INTRO_OUTPUT_PER_M
            (uncached * inRate + cached * cacheRate + outTokens * outRate) / 1_000_000.0
        } else {
            val inRate = if (isFlash) FLASH_STD_INPUT_PER_M else ARGON_STD_INPUT_PER_M
            val cacheRate = if (isFlash) FLASH_STD_CACHE_PER_M else ARGON_STD_CACHE_PER_M
            val outRate = if (isFlash) FLASH_STD_OUTPUT_PER_M else ARGON_STD_OUTPUT_PER_M
            (uncached * inRate + cached * cacheRate + outTokens * outRate) / 1_000_000.0
        }
    }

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

        const val ARGON_INTRO_INPUT_PER_M: Double = 2.00
        const val ARGON_INTRO_OUTPUT_PER_M: Double = 10.00
        const val ARGON_INTRO_CACHE_PER_M: Double = 0.10

        const val ARGON_STD_INPUT_PER_M: Double = 4.00
        const val ARGON_STD_OUTPUT_PER_M: Double = 20.00
        const val ARGON_STD_CACHE_PER_M: Double = 0.20

        const val FLASH_INTRO_INPUT_PER_M: Double = 0.75
        const val FLASH_INTRO_OUTPUT_PER_M: Double = 3.75
        const val FLASH_INTRO_CACHE_PER_M: Double = 0.04

        const val FLASH_STD_INPUT_PER_M: Double = 1.50
        const val FLASH_STD_OUTPUT_PER_M: Double = 7.50
        const val FLASH_STD_CACHE_PER_M: Double = 0.08
    }
}
