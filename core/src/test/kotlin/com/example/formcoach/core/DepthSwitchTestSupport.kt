package com.example.formcoach.core

import com.example.formcoach.core.config.ThresholdConfig

/**
 * DPT-1: thresholds with the phone's own squat depth reading switched on, as it was until M_DEPTH2. The tests of
 * that reading (the SQ-1 rule, its drawing, the hold on its spoken cue) run with it; everything else runs with
 * the defaults, where the phone does not measure depth.
 */
val PHONE_DEPTH_ON: ThresholdConfig =
    ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("sq1PhoneDepthEnabled" to 1.0))
