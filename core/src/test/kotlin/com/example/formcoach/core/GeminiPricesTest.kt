package com.example.formcoach.core

import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.UsageMetadata
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * PRD GEM-8 & Appendix E (M_PRICE1): dated Gemini Developer API price table tests.
 */
class GeminiPricesTest {

    private val pacific: ZoneId = ZoneId.of("America/Los_Angeles")

    private fun pacificMs(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, second, 0, pacific).toInstant().toEpochMilli()

    @Test
    fun `effective timestamps match Pacific midnight boundaries`() {
        assertEquals(pacificMs(2026, 12, 1), GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS)
        assertEquals(pacificMs(2027, 1, 1), GeminiPrices.FLASH_JAN_2027_EFFECTIVE_MS)
    }

    @Test
    fun `every model resolves to published rates on both sides of each effective date`() {
        val beforeDec1 = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS - 1L
        val atDec1 = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS
        val beforeJan1 = GeminiPrices.FLASH_JAN_2027_EFFECTIVE_MS - 1L
        val atJan1 = GeminiPrices.FLASH_JAN_2027_EFFECTIVE_MS

        // Carbon & legacy Argon double on Dec 1, 2026
        for (model in listOf("gemini-4-carbon", "GEMINI-4-CARBON", "gemini-4-argon")) {
            assertEquals(GeminiPrices.CARBON_THROUGH_NOV_2026, GeminiPrices.ratesFor(model, beforeDec1))
            assertEquals(GeminiPrices.CARBON_FROM_DEC_2026, GeminiPrices.ratesFor(model, atDec1))
            assertEquals(GeminiPrices.CARBON_FROM_DEC_2026, GeminiPrices.ratesFor(model, atJan1))
        }

        // Flash 3.8 doubles on Jan 1, 2027 (not on Dec 1)
        assertEquals(GeminiPrices.FLASH_THROUGH_DEC_2026, GeminiPrices.ratesFor("gemini-3.8-flash", beforeDec1))
        assertEquals(GeminiPrices.FLASH_THROUGH_DEC_2026, GeminiPrices.ratesFor("gemini-3.8-flash", atDec1))
        assertEquals(GeminiPrices.FLASH_THROUGH_DEC_2026, GeminiPrices.ratesFor("gemini-3.8-flash", beforeJan1))
        assertEquals(GeminiPrices.FLASH_FROM_JAN_2027, GeminiPrices.ratesFor("gemini-3.8-flash", atJan1))

        // Hydrogen and Neon have flat standard rates
        for (ts in listOf(beforeDec1, atDec1, beforeJan1, atJan1)) {
            assertEquals(GeminiPrices.HYDROGEN_STANDARD, GeminiPrices.ratesFor("gemini-4-hydrogen", ts))
            assertEquals(GeminiPrices.NEON_STANDARD, GeminiPrices.ratesFor("  Gemini-4-Neon ", ts))
        }

        // Unknown model falls back conservatively to Carbon
        assertEquals(GeminiPrices.CARBON_THROUGH_NOV_2026, GeminiPrices.ratesFor("gemini-5-unknown", beforeDec1))
        assertEquals(GeminiPrices.CARBON_FROM_DEC_2026, GeminiPrices.ratesFor("gemini-5-unknown", atDec1))
    }

    @Test
    fun `published per-million dollar rates match the 2026-12-12 price page`() {
        assertEquals(2.00, GeminiPrices.CARBON_THROUGH_NOV_2026.inputUsdPerMillion, 1e-12)
        assertEquals(10.00, GeminiPrices.CARBON_THROUGH_NOV_2026.outputUsdPerMillion, 1e-12)
        assertEquals(0.10, GeminiPrices.CARBON_THROUGH_NOV_2026.cachedInputUsdPerMillion, 1e-12)

        assertEquals(4.00, GeminiPrices.CARBON_FROM_DEC_2026.inputUsdPerMillion, 1e-12)
        assertEquals(20.00, GeminiPrices.CARBON_FROM_DEC_2026.outputUsdPerMillion, 1e-12)
        assertEquals(0.20, GeminiPrices.CARBON_FROM_DEC_2026.cachedInputUsdPerMillion, 1e-12)

        assertEquals(3.00, GeminiPrices.NEON_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(15.00, GeminiPrices.NEON_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.15, GeminiPrices.NEON_STANDARD.cachedInputUsdPerMillion, 1e-12)

        assertEquals(1.50, GeminiPrices.HYDROGEN_STANDARD.inputUsdPerMillion, 1e-12)
        assertEquals(7.50, GeminiPrices.HYDROGEN_STANDARD.outputUsdPerMillion, 1e-12)
        assertEquals(0.075, GeminiPrices.HYDROGEN_STANDARD.cachedInputUsdPerMillion, 1e-12)

        assertEquals(0.75, GeminiPrices.FLASH_THROUGH_DEC_2026.inputUsdPerMillion, 1e-12)
        assertEquals(3.75, GeminiPrices.FLASH_THROUGH_DEC_2026.outputUsdPerMillion, 1e-12)
        assertEquals(0.075, GeminiPrices.FLASH_THROUGH_DEC_2026.cachedInputUsdPerMillion, 1e-12)

        assertEquals(1.50, GeminiPrices.FLASH_FROM_JAN_2027.inputUsdPerMillion, 1e-12)
        assertEquals(7.50, GeminiPrices.FLASH_FROM_JAN_2027.outputUsdPerMillion, 1e-12)
        assertEquals(0.15, GeminiPrices.FLASH_FROM_JAN_2027.cachedInputUsdPerMillion, 1e-12)
    }

    @Test
    fun `cached tokens, thinking tokens, and real phone reviews price accurately`() {
        // Owner's Dec 7 6:01 PM review (set 105): 72,872 in, 1,119 out -> $0.313868 (~$0.314)
        val dec7Cost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            usage = UsageMetadata(promptTokenCount = 72_872, candidatesTokenCount = 1_119),
            atEpochMs = pacificMs(2026, 12, 7, 18, 1, 11)
        )
        assertEquals(0.313868, dec7Cost, 1e-9)

        // Owner's Nov 30 9:41 PM review (set 100): 45,783 in, 618 out -> $0.097746 (~$0.098)
        val nov30Cost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            usage = UsageMetadata(promptTokenCount = 45_783, candidatesTokenCount = 618),
            atEpochMs = pacificMs(2026, 11, 30, 21, 41, 12)
        )
        assertEquals(0.097746, nov30Cost, 1e-9)

        // Owner's Dec 5 8:38 PM cached review (set 102): 66,142 in (64,093 cached), 1,055 out -> $0.0421146
        val dec5CachedCost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            usage = UsageMetadata(
                promptTokenCount = 66_142,
                candidatesTokenCount = 1_055,
                cachedContentTokenCount = 64_093
            ),
            atEpochMs = pacificMs(2026, 12, 5, 20, 38, 33)
        )
        assertEquals(0.0421146, dec5CachedCost, 1e-9)

        // Owner's Dec 5 8:38 PM plate locator (set 102, Hydrogen): 1,934 in, 94 cand + 399 thoughts -> $0.0065985
        val dec5LocatorCost = GeminiPrices.calculateCostUsd(
            modelId = ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID,
            usage = UsageMetadata(
                promptTokenCount = 1_934,
                candidatesTokenCount = 94,
                thoughtsTokenCount = 399
            ),
            atEpochMs = pacificMs(2026, 12, 5, 20, 38, 33)
        )
        assertEquals(0.0065985, dec5LocatorCost, 1e-9)

        // Neon with cached + thoughts
        val neonCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-neon",
            usage = UsageMetadata(
                promptTokenCount = 1_000_000,
                candidatesTokenCount = 60_000,
                thoughtsTokenCount = 40_000,
                cachedContentTokenCount = 200_000
            ),
            atEpochMs = pacificMs(2026, 12, 12, 12, 0)
        )
        // (800k * 3.00 + 200k * 0.15 + 100k * 15.00) / 1M = 2.40 + 0.03 + 1.50 = 3.93
        assertEquals(3.93, neonCost, 1e-9)

        // Defensive clamping: cached > prompt and negative inputs never produce negative cost
        val clampedCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-carbon",
            usage = UsageMetadata(
                promptTokenCount = 100_000,
                candidatesTokenCount = 0,
                cachedContentTokenCount = 250_000
            ),
            atEpochMs = pacificMs(2026, 12, 12, 12, 0)
        )
        assertEquals(0.02, clampedCost, 1e-9)

        val negativeCost = GeminiPrices.calculateCostUsd(
            modelId = "gemini-4-carbon",
            usage = UsageMetadata(promptTokenCount = -100, candidatesTokenCount = -50),
            atEpochMs = pacificMs(2026, 12, 12, 12, 0)
        )
        assertEquals(0.0, negativeCost, 1e-12)
    }

    @Test
    fun `CostEstimator pre-send estimate uses the rate of the request date`() {
        val estimator = CostEstimator()
        val nov30 = pacificMs(2026, 11, 30, 23, 59, 59)
        val dec1 = pacificMs(2026, 12, 1, 0, 0, 0)
        val dec31 = pacificMs(2026, 12, 31, 23, 59, 59)
        val jan1 = pacificMs(2027, 1, 1, 0, 0, 0)

        val carbonNov = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 16,
            keyframeResolution = MediaResolution.MEDIUM,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            atEpochMs = nov30
        )
        val carbonDec = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 16,
            keyframeResolution = MediaResolution.MEDIUM,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            atEpochMs = dec1
        )
        assertEquals(carbonNov.totalInputTokens, carbonDec.totalInputTokens)
        assertEquals(carbonNov.estimatedCostUsd * 2.0, carbonDec.estimatedCostUsd, 1e-12)

        val flashDec = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            keyframeCount = 16,
            modelId = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID,
            atEpochMs = dec31
        )
        val flashJan = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            keyframeCount = 16,
            modelId = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID,
            atEpochMs = jan1
        )
        assertEquals(flashDec.estimatedCostUsd * 2.0, flashJan.estimatedCostUsd, 1e-12)

        // Cached estimate lowers pre-send cost
        val carbonDecCached = estimator.estimateDebriefCost(
            clipDurationSec = 40.0,
            sampledFps = 8,
            keyframeCount = 16,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            cachedTokensEstimate = 10_000,
            atEpochMs = dec1
        )
        // 10k tokens drop from $4/1M ($0.04) to $0.20/1M ($0.002) -> delta = $0.038
        assertEquals(carbonDec.estimatedCostUsd - 0.038, carbonDecCached.estimatedCostUsd, 1e-12)
    }
}
