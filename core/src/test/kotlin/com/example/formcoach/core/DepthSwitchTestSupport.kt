package com.example.formcoach.core

import com.example.formcoach.core.config.ThresholdConfig

/**
 * DPT-1: thresholds with the phone's own squat depth reading switched on, as it was until M_DEPTH2. The tests of
 * that reading (the SQ-1 rule, its drawing, the hold on its spoken cue) run with it; everything else runs with
 * the defaults, where the phone does not measure depth.
 */
val PHONE_DEPTH_ON: ThresholdConfig =
    ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("sq1PhoneDepthEnabled" to 1.0))

/**
 * M_CUE2: thresholds with all three held phone squat checks (depth SQ-1, heels SQ-4, top lockout SQ-6) switched on.
 * Used by tests that verify the underlying rule math and drawings while defaults keep all three off.
 */
val PHONE_ALL_SQUAT_CHECKS_ON: ThresholdConfig = ThresholdConfig.fromMap(
    ThresholdConfig.DEFAULTS.toMap() + mapOf(
        "sq1PhoneDepthEnabled" to 1.0,
        "sq4PhoneHeelsEnabled" to 1.0,
        "sq6PhoneLockoutEnabled" to 1.0
    )
)

/**
 * M_VAR1: thresholds with the legacy on-device squat bar/box auto-classifier switched on (`sqPhoneVariantAutoDetectEnabled = 1.0`).
 * Used by tests that verify the opt-in kinematic SSB/box detector while defaults keep phone auto-guessing off.
 */
val PHONE_SQUAT_VARIANT_AUTO_ON: ThresholdConfig =
    ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("sqPhoneVariantAutoDetectEnabled" to 1.0))
