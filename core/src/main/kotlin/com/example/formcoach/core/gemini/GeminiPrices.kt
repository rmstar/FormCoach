package com.example.formcoach.core.gemini

/**
 * Standard-tier Gemini Developer API token rates in USD per 1,000,000 tokens (PRD GEM-8, Appendix E).
 */
data class TokenRatesUsdPerMillion(
    val inputUsdPerMillion: Double,
    val outputUsdPerMillion: Double,
    val cachedInputUsdPerMillion: Double
)

/**
 * PRD GEM-8 & Appendix E (M_PRICE1): dated Gemini Developer API price table.
 *
 * Source: https://ai.google.dev/gemini-api/docs/pricing (Standard tier, checked 2026-12-12).
 * Effective timestamps use Pacific Standard Time (UTC-08:00, America/Los_Angeles) because the
 * pricing page states calendar dates without a time zone.
 */
object GeminiPrices {
    const val PRICES_VERIFIED_DATE: String = "2026-12-12"

    /** 2026-12-01 00:00:00 PST (2026-12-01T08:00:00Z): Gemini 4 Carbon / Argon move from $2/$10 to $4/$20. */
    const val CARBON_DEC_2026_EFFECTIVE_MS: Long = 1_796_112_000_000L

    /** 2027-01-01 00:00:00 PST (2027-01-01T08:00:00Z): Gemini 3.8 Flash moves from $0.75/$3.75 to $1.50/$7.50. */
    const val FLASH_JAN_2027_EFFECTIVE_MS: Long = 1_798_790_400_000L

    val CARBON_THROUGH_NOV_2026 = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 2.00,
        outputUsdPerMillion = 10.00,
        cachedInputUsdPerMillion = 0.10
    )

    val CARBON_FROM_DEC_2026 = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 4.00,
        outputUsdPerMillion = 20.00,
        cachedInputUsdPerMillion = 0.20
    )

    val NEON_STANDARD = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 3.00,
        outputUsdPerMillion = 15.00,
        cachedInputUsdPerMillion = 0.15
    )

    val HYDROGEN_STANDARD = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 1.50,
        outputUsdPerMillion = 7.50,
        cachedInputUsdPerMillion = 0.075
    )

    val FLASH_THROUGH_DEC_2026 = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 0.75,
        outputUsdPerMillion = 3.75,
        cachedInputUsdPerMillion = 0.075
    )

    val FLASH_FROM_JAN_2027 = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 1.50,
        outputUsdPerMillion = 7.50,
        cachedInputUsdPerMillion = 0.15
    )

    /**
     * Returns the USD-per-1M-token rates for [modelId] on the date of [atEpochMs].
     * Unknown model IDs fall back to Carbon (the dearest model in use).
     */
    fun ratesFor(modelId: String, atEpochMs: Long): TokenRatesUsdPerMillion {
        val normalized = modelId.trim().lowercase()
        return when {
            normalized.contains("hydrogen") -> HYDROGEN_STANDARD
            normalized.contains("neon") -> NEON_STANDARD
            normalized.contains("flash") ->
                if (atEpochMs >= FLASH_JAN_2027_EFFECTIVE_MS) FLASH_FROM_JAN_2027 else FLASH_THROUGH_DEC_2026
            // Gemini 4 Carbon, legacy Gemini 4 Argon (routes to Carbon), and unknown models.
            else ->
                if (atEpochMs >= CARBON_DEC_2026_EFFECTIVE_MS) CARBON_FROM_DEC_2026 else CARBON_THROUGH_NOV_2026
        }
    }

    /**
     * Calculates USD cost for [usage] on [modelId] at [atEpochMs].
     * `usage.promptTokenCount` includes cached tokens; uncached input is billed at input rate,
     * cached input at cached rate, and candidates + thoughts at output rate.
     */
    fun calculateCostUsd(
        modelId: String,
        usage: UsageMetadata,
        atEpochMs: Long
    ): Double {
        val promptTokens = usage.promptTokenCount.coerceAtLeast(0)
        val cached = usage.cachedContentTokenCount.coerceIn(0, promptTokens)
        val uncached = (promptTokens - cached).coerceAtLeast(0)
        val outTokens = usage.totalOutputTokens.coerceAtLeast(0)
        val rates = ratesFor(modelId, atEpochMs)
        return (uncached * rates.inputUsdPerMillion +
            cached * rates.cachedInputUsdPerMillion +
            outTokens * rates.outputUsdPerMillion) / 1_000_000.0
    }
}
