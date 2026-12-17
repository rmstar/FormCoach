package com.example.formcoach

import com.example.formcoach.core.config.ThresholdConfig

/** DPT-1: the name of the switch that turns the phone's own squat depth reading back on. */
const val PHONE_DEPTH_SWITCH = "sq1PhoneDepthEnabled"

/**
 * DPT-1: thresholds with the phone's own squat depth reading switched on, as it was until M_DEPTH2. Tests of that
 * reading (the SQ-1 flag, its drawing, the depth chart, the hold on its spoken cue) run with it; everything else
 * runs with the defaults, where the phone does not measure depth.
 */
val PHONE_DEPTH_ON: ThresholdConfig =
    ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + (PHONE_DEPTH_SWITCH to 1.0))
