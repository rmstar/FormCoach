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
 * PRD GEM-8 & Appendix E (M_PRICE2): latest active Gemini Developer API standard-tier rates.
 *
 * Source: https://ai.google.dev/gemini-api/docs/pricing (Standard tier, verified 2026-12-24).
 * Historical pre-December-2026 rate brackets and the completed one-time December backfill were removed
 * in M_PRICE2; already-recorded `actual_cost_usd` rows in Room/DataStore remain untouched.
 */
object GeminiPrices {
    const val PRICES_VERIFIED_DATE: String = "2026-12-24"

    val CARBON_STANDARD = TokenRatesUsdPerMillion(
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

    val HELIUM_STANDARD = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 1.50,
        outputUsdPerMillion = 7.50,
        cachedInputUsdPerMillion = 0.075
    )

    val FLASH_STANDARD = TokenRatesUsdPerMillion(
        inputUsdPerMillion = 1.50,
        outputUsdPerMillion = 7.50,
        cachedInputUsdPerMillion = 0.15
    )

    /**
     * Returns the latest active USD-per-1M-token rates for [modelId].
     * Unknown model IDs fall back conservatively to Carbon (the dearest model in use).
     */
    fun ratesFor(modelId: String): TokenRatesUsdPerMillion {
        val normalized = modelId.trim().lowercase()
        return when {
            normalized.contains("helium") -> HELIUM_STANDARD
            normalized.contains("hydrogen") -> HYDROGEN_STANDARD
            normalized.contains("neon") -> NEON_STANDARD
            normalized.contains("flash") -> FLASH_STANDARD
            // Gemini 4 Carbon, legacy Gemini 4 Argon (routes to Carbon), and unknown models.
            else -> CARBON_STANDARD
        }
    }

    /**
     * Calculates USD cost for [usage] on [modelId] at the latest active rates.
     * `usage.promptTokenCount` includes cached tokens; uncached input is billed at input rate,
     * cached input at cached rate, and candidates + thoughts at output rate.
     */
    fun calculateCostUsd(
        modelId: String,
        usage: UsageMetadata
    ): Double {
        val promptTokens = usage.promptTokenCount.coerceAtLeast(0)
        val cached = usage.cachedContentTokenCount.coerceIn(0, promptTokens)
        val uncached = (promptTokens - cached).coerceAtLeast(0)
        val outTokens = usage.totalOutputTokens.coerceAtLeast(0)
        val rates = ratesFor(modelId)
        return (uncached * rates.inputUsdPerMillion +
            cached * rates.cachedInputUsdPerMillion +
            outTokens * rates.outputUsdPerMillion) / 1_000_000.0
    }
}
