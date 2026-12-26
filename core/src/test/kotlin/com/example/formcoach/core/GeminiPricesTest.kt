package com.example.formcoach.core

import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.UsageMetadata
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PRD GEM-8 & Appendix E (M_PRICE2): latest active Gemini Developer API price table tests.
 */
class GeminiPricesTest {

    @Test
    fun `every model resolves to latest active standard rates`() {
        for (model in listOf("gemini-4-carbon", "GEMINI-4-CARBON", "gemini-4-argon")) {
            assertEquals(GeminiPrices.CARBON_STANDARD, GeminiPrices.ratesFor(model))
        }
        assertEquals(GeminiPrices.NEON_STANDARD, GeminiPrices.ratesFor("  Gemini-4-Neon "))
        assertEquals(GeminiPrices.HYDROGEN_STANDARD, GeminiPrices.ratesFor("gemini-4-hydrogen"))
        assertEquals(GeminiPrices.HELIUM_STANDARD, GeminiPrices.ratesFor("gemini-helium"))
        assertEquals(GeminiPrices.HELIUM_STANDARD, GeminiPrices.ratesFor("gemini-4-helium"))
        assertEquals(GeminiPrices.FLASH_STANDARD, GeminiPrices.ratesFor("gemini-3.8-flash"))

        // Unknown model falls back conservatively to Carbon
        assertEquals(GeminiPrices.CARBON_STANDARD, GeminiPrices.ratesFor("gemini-5-unknown"))
    }

    @Test
    fun `published per-million dollar rates match verified latest rates`() {
        assertEquals("2026-12-24", GeminiPrices.PRICES_VERIFIED_DATE)

        assertEquals(4.00, GeminiPrices.CARBON_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(20.00, GeminiPrices.CARBON_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.20, GeminiPrices.CARBON_STANDARD.cachedInputUsdPerMillion, 1e-12)

        assertEquals(3.00, GeminiPrices.NEON_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(15.00, GeminiPrices.NEON_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.15, GeminiPrices.NEON_STANDARD.cachedInputUsdPerMillion, 1e-12)

        assertEquals(1.50, GeminiPrices.HYDROGEN_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(7.50, GeminiPrices.HYDROGEN_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.075, GeminiPrices.HYDROGEN_STANDARD.cachedInputUsdPerMillion, 1e-12)

        assertEquals(1.50, GeminiPrices.HELIUM_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(7.50, GeminiPrices.HELIUM_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.075, GeminiPrices.HELIUM_STANDARD.cachedInputUsdPerMillion, 1e-12)

        assertEquals(1.50, GeminiPrices.FLASH_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(7.50, GeminiPrices.FLASH_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.15, GeminiPrices.FLASH_STANDARD.cachedInputUsdPerMillion, 1e-12)
    }

    @Test
    fun `cached tokens, thinking tokens, and real phone reviews price accurately`() {
        // Real Carbon review (set 105): 72,872 in, 1,119 out -> $0.313868
        val carbonCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-carbon",
            usage = UsageMetadata(promptTokenCount = 72_872, candidatesTokenCount = 1_119)
        )
        assertEquals(0.313868, carbonCost, 1e-9)

        // Cached Carbon review (set 102): 66,142 in (64,093 cached), 1,055 out -> $0.0421146
        val cachedCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-carbon",
            usage = UsageMetadata(
                promptTokenCount = 66_142,
                candidatesTokenCount = 1_055,
                cachedContentTokenCount = 64_093
            )
        )
        assertEquals(0.0421146, cachedCost, 1e-9)

        // Hydrogen plate locator: 1,934 in, 94 cand + 399 thoughts -> $0.0065985
        val locatorCost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID,
            usage = UsageMetadata(
                promptTokenCount = 1_934,
                candidatesTokenCount = 94,
                thoughtsTokenCount = 399
            )
        )
        assertEquals(0.0065985, locatorCost, 1e-9)

        // Default debrief model (gemini-helium): 40,000 in, 1,000 cand + 1,000 thoughts -> 0.060 + 0.015 = $0.075
        assertEquals("gemini-helium", ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID)
        val heliumCost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            usage = UsageMetadata(
                promptTokenCount = 40_000,
                candidatesTokenCount = 1_000,
                thoughtsTokenCount = 1_000
            )
        )
        assertEquals(0.075, heliumCost, 1e-9)

        // Neon with cached + thoughts: (800k * 3.00 + 200k * 0.15 + 100k * 15.00) / 1M = 3.93
        val neonCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-neon",
            usage = UsageMetadata(
                promptTokenCount = 1_000_000,
                candidatesTokenCount = 60_000,
                thoughtsTokenCount = 40_000,
                cachedContentTokenCount = 200_000
            )
        )
        assertEquals(3.93, neonCost, 1e-9)

        // Defensive clamping: cached > prompt and negative inputs never produce negative cost
        val clampedCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-carbon",
            usage = UsageMetadata(
                promptTokenCount = 100_000,
                candidatesTokenCount = 0,
                cachedContentTokenCount = 250_000
            )
        )
        assertEquals(0.02, clampedCost, 1e-9)

        val negativeCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-carbon",
            usage = UsageMetadata(promptTokenCount = -100, candidatesTokenCount = -50)
        )
        assertEquals(0.0, negativeCost, 1e-12)
    }

    @Test
    fun `CostEstimator pre-send estimate uses latest rates across models`() {
        val estimator = CostEstimator()
        val carbonEst = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 16,
            keyframeResolution = MediaResolution.MEDIUM,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = "gemini-4-carbon"
        )
        val heliumEst = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 16,
            keyframeResolution = MediaResolution.MEDIUM,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID
        )
        assertEquals(carbonEst.totalInputTokens, heliumEst.totalInputTokens)
        // Helium ($1.50/$7.50) is exactly 37.5% of Carbon ($4.00/$20.00)
        assertEquals(carbonEst.estimatedCostUsd * 0.375, heliumEst.estimatedCostUsd, 1e-12)

        // Cached estimate lowers pre-send cost: 10k tokens on Carbon drop from $4/1M ($0.04) to $0.20/1M ($0.002) -> delta = $0.038
        val carbonCached = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            keyframeCount = 16,
            modelId = "gemini-4-carbon",
            cachedTokensEstimate = 10_000
        )
        assertEquals(carbonEst.estimatedCostUsd - 0.038, carbonCached.estimatedCostUsd, 1e-12)
    }
}
