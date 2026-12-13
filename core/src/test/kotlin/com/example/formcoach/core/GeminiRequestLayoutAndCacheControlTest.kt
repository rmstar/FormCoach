package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.PlateAnchorContract
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD GEM-19 & Appendix E (M_COST1): single-copy coaching prompt with one worked example,
 * cache-write opt-out (`cacheControl.mode = OFF`), and updated pre-send token estimate.
 */
class GeminiRequestLayoutAndCacheControlTest {

    @Test
    fun `fixed coaching text keeps every coaching rule and lift guide with exactly one worked example`() {
        val text = GeminiContract.buildStaticCoachingPrefix()

        // Exactly one worked reference case (no 17 verbatim repeats)
        val caseMatches = Regex("WORKED REFERENCE CASE #\\d+:").findAll(text).map { it.value }.toList()
        assertEquals(listOf("WORKED REFERENCE CASE #1:"), caseMatches)
        assertFalse(text.contains("WORKED REFERENCE CASE #2:"))

        // Nothing the AI is told was removed: all rules & all 4 lift guides remain intact
        val requiredSections = listOf(
            "GROUND TRUTH RULE:",
            "REP COUNT VERIFICATION RULE:",
            "LIFT, REP TIMES AND LIFTER RULE:",
            "SCOPE RULE:",
            "POSITIVES & CONTINUITY:",
            "GYM-LIFTER PLAIN LANGUAGE RULE:",
            "SAFETY & LANGUAGE RULES:",
            "LENGTH RULE:",
            "OUTPUT FORMAT:",
            "DEADLIFT (CONVENTIONAL) BIOMECHANICS AND PHASE ANALYSIS:",
            "BACK SQUAT (REGULAR BARBELL HIGH/LOW BAR, SAFETY SQUAT BAR [SSB], AND BOX SQUAT BARBELL/SSB) BIOMECHANICS",
            "BENCH PRESS (FLAT, PAUSED / COMPETITION, CLOSE-GRIP, AND INCLINE BENCH) BIOMECHANICS",
            "OVERHEAD PRESS (STRICT PRESS AND PUSH PRESS) BIOMECHANICS"
        )
        for (marker in requiredSections) {
            assertTrue("Missing required coaching section: $marker", text.contains(marker))
        }
        // Trimmed length (~32.4k chars, vs old ~52.9k chars with 18 repeated cases)
        assertTrue("Expected trimmed fixed text under 36,000 chars, got ${text.length}", text.length in 28_000..36_000)
    }

    @Test
    fun `cacheControl opt-out JSON and PlateAnchorContract request carry mode OFF`() {
        val cc = GeminiContract.buildCacheControlOffJson()
        assertEquals(GeminiContract.CACHE_CONTROL_MODE_OFF, cc["mode"]?.jsonPrimitive?.content)
        assertEquals("OFF", cc["mode"]?.jsonPrimitive?.content)

        val platePayload = PlateAnchorContract.buildRequestPayload(LiftType.BACK_SQUAT, "dGVzdA==")
        val plateCc = platePayload["cacheControl"]?.jsonObject
        assertEquals("OFF", plateCc?.get("mode")?.jsonPrimitive?.content)
    }

    @Test
    fun `CostEstimator default pre-send estimate matches the single-copy trimmed text`() {
        val estimator = CostEstimator()
        assertTrue(
            "Single-copy fixed prefix token constant should reflect ~8.9k tokens, got ${CostEstimator.DEFAULT_STATIC_PREFIX_TOKENS}",
            CostEstimator.DEFAULT_STATIC_PREFIX_TOKENS in 8_500..9_500
        )

        val dec12 = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS + 11 * 86_400_000L
        val textOnly = estimator.estimateDebriefCost(
            clipDurationSec = 0.0,
            sampledFps = 8,
            videoResolution = MediaResolution.LOW,
            keyframeCount = 0,
            thinkingLevel = ThinkingLevel.LOW,
            modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
            atEpochMs = dec12
        )
        assertEquals(
            CostEstimator.DEFAULT_STATIC_PREFIX_TOKENS + CostEstimator.DEFAULT_DYNAMIC_TEXT_TOKENS,
            textOnly.textInputTokens
        )
        assertEquals(textOnly.textInputTokens, textOnly.totalInputTokens)

        // Explicit textWordCount still overrides the default (e.g. Appendix E.3 worked example)
        val explicit = estimator.estimateDebriefCost(
            clipDurationSec = 0.0,
            sampledFps = 8,
            keyframeCount = 0,
            textWordCount = 1_000,
            atEpochMs = dec12
        )
        assertEquals(1_300, explicit.textInputTokens)
    }
}
