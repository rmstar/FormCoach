package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.BarPathSampleCm
import com.example.formcoach.core.gemini.GeminiContract
import com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
import com.example.formcoach.core.gemini.GeminiDynamicPromptParams
import com.example.formcoach.core.gemini.KeyAnglesAtInstants
import com.example.formcoach.core.gemini.KinematicFaultFlag
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.KinematicNotEvaluated
import com.example.formcoach.core.gemini.KinematicPhaseTimestampsSec
import com.example.formcoach.core.gemini.KinematicRepDurationsSec
import com.example.formcoach.core.gemini.KinematicRepPayload
import com.example.formcoach.core.gemini.KinematicSetPayload
import com.example.formcoach.core.gemini.PoseFpsStats
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD GEM-2, GEM-19, CUE-7, Section 0 #3 (M_HYBRID1, ADR 17):
 * Verifies the `gemCalibratedHybridPromptEnabled` Settings toggle, compact debrief JSON serialization
 * (omitting `bar_path_cm` and raw `key_angles`, filtering `candidate_flags` to the verified allowlist),
 * Visual Verification Rule, clean-set 0..3 issues scope, SSB box-squat `SQ-12` guard, and legacy fallback.
 */
class CalibratedHybridPromptTest {

    private fun sampleSetPayload(
        lift: LiftType = LiftType.BENCH_PRESS,
        variant: LiftVariant = LiftVariant.FLAT_BENCH,
        rep1Faults: List<KinematicFaultFlag>,
        rep2Faults: List<KinematicFaultFlag> = emptyList(),
        squatDepthCm: Double? = null
    ): KinematicSetPayload {
        val barPath = (0..40).map { i -> BarPathSampleCm(timeClipSec = i * 0.05, xCm = i * 0.1, yCm = i * 1.0) }
        val angles = KeyAnglesAtInstants(
            backAngleStartDeg = 32.0,
            backAngleBarAtKneeDeg = 35.0,
            backAngleLockoutDeg = 88.0,
            hipAngleStartDeg = 75.0,
            hipAngleBottomDeg = 70.0,
            hipAngleLockoutDeg = 175.0,
            kneeAngleStartDeg = 110.0,
            kneeAngleBottomDeg = 90.0,
            kneeAngleLockoutDeg = 176.0,
            elbowAngleStartDeg = 170.0,
            elbowAngleBottomDeg = 85.0,
            elbowAngleLockoutDeg = 174.0,
            trunkInclinationMaxDeg = 14.5,
            squatDepthRelativeToKneeCm = squatDepthCm
        )
        val ts = KinematicPhaseTimestampsSec(
            repStartSec = 1.0,
            concentricStartSec = 2.0,
            midPointSec = 2.5,
            lockoutSec = 3.2,
            eccentricStartSec = 1.1,
            bottomSec = 2.0,
            repEndSec = 3.4
        )
        val dur = KinematicRepDurationsSec(
            eccentricSec = 0.9,
            concentricSec = 1.2,
            bottomDwellSec = 0.1,
            pauseAfterSec = 0.4
        )
        val rep1 = KinematicRepPayload(
            repIndex = 1,
            phaseTimestamps = ts,
            durations = dur,
            romCm = 42.5,
            barPathCm = barPath,
            maxHorizontalBarDeviationCm = 3.1,
            peakConcentricVelocityMpS = 0.62,
            meanConcentricVelocityMpS = 0.41,
            keyAngles = angles,
            hipVsShoulderRiseRatio = 1.25,
            faultFlags = rep1Faults,
            notEvaluated = listOf(KinematicNotEvaluated("BP-4", "check_switched_off"))
        )
        val rep2 = rep1.copy(
            repIndex = 2,
            faultFlags = rep2Faults,
            hipVsShoulderRiseRatio = null
        )
        return KinematicSetPayload(
            lift = lift.name,
            variant = variant.name,
            load = 185.0,
            units = LoadUnits.LB.symbol,
            cameraSide = "R",
            scalePxPerCm = 3.45,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            repCount = 2,
            failedReps = 0,
            setDurationSec = 12.0,
            reps = listOf(rep1, rep2)
        )
    }

    private fun flag(id: String, sev: Int = 2) = KinematicFaultFlag(
        faultId = id,
        severity = sev,
        confidence = 0.85,
        phase = "CONCENTRIC",
        measuredValue = 45.0,
        thresholdUsed = 30.0
    )

    @Test
    fun `Section 0 #3 gemCalibratedHybridPromptEnabled defaults to 1, round-trips, and lives under Gemini & Storage`() {
        assertEquals(1.0, ThresholdConfig.DEFAULTS.gemCalibratedHybridPromptEnabled, 1e-9)
        assertTrue(ThresholdConfig.DEFAULTS.calibratedHybridPromptEnabled)

        val disabled = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + ("gemCalibratedHybridPromptEnabled" to 0.0)
        )
        assertEquals(0.0, disabled.gemCalibratedHybridPromptEnabled, 1e-9)
        assertFalse(disabled.calibratedHybridPromptEnabled)
        assertEquals(0.0, disabled.toMap()["gemCalibratedHybridPromptEnabled"] ?: -1.0, 1e-9)

        val desc = ThresholdConfig.DESCRIPTORS.first { it.key == "gemCalibratedHybridPromptEnabled" }
        assertEquals("Gemini & Storage", desc.section)
        assertEquals(1.0, desc.defaultValue, 1e-9)
    }

    @Test
    fun `calibrated debrief JSON omits bar_path_cm and key_angles, filters candidate_flags to allowlist, and shrinks payload`() {
        val fullPayload = sampleSetPayload(
            rep1Faults = listOf(
                flag("BP-1"), flag("BP-2"), flag("BP-5"), flag("BP-6"), flag("BP-7"),
                flag("DL-6"), flag("DL-10"), flag("OP-1"), flag("OP-2"), flag("SQ-2"), flag("SQ-7"),
                flag("SQ-3"), flag("DL-7")
            ),
            rep2Faults = listOf(flag("BP-5"), flag("DL-6"), flag("DL-10"))
        )

        val legacyJson = KinematicJsonBuilder.buildDebriefJsonString(
            fullPayload,
            ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("gemCalibratedHybridPromptEnabled" to 0.0))
        )
        val hybridJson = KinematicJsonBuilder.buildDebriefJsonString(fullPayload, ThresholdConfig.DEFAULTS)

        // Room payload itself is untouched (keeps bar_path_cm, key_angles, all faultFlags)
        assertEquals(41, fullPayload.reps[0].barPathCm.size)
        assertEquals(13, fullPayload.reps[0].faultFlags.size)

        // Legacy mode preserves full JSON byte-for-byte
        assertEquals(KinematicJsonBuilder.buildJsonString(fullPayload), legacyJson)
        assertTrue(legacyJson.contains("\"bar_path_cm\""))
        assertTrue(legacyJson.contains("\"key_angles\""))
        assertTrue(legacyJson.contains("\"fault_flags\""))

        // Calibrated hybrid omits bar_path_cm, key_angles, and fault_flags, and shrinks payload dramatically
        assertFalse("bar_path_cm must be omitted", hybridJson.contains("\"bar_path_cm\""))
        assertFalse("key_angles must be omitted", hybridJson.contains("\"key_angles\""))
        assertFalse("fault_flags must be replaced by candidate_flags", hybridJson.contains("\"fault_flags\""))
        assertTrue(
            "Expected compact JSON (${hybridJson.length} chars) to be much smaller than legacy (${legacyJson.length} chars)",
            hybridJson.length < legacyJson.length / 2
        )

        val root = Json.parseToJsonElement(hybridJson).jsonObject
        val reps = root["reps"]!!.jsonArray
        assertEquals(2, reps.size)

        // Rep 1 keeps ONLY allowlisted {BP-6, SQ-3, DL-7} in candidate_flags + timing/ROM/velocity/not_evaluated
        val rep1 = reps[0].jsonObject
        assertEquals(42.5, rep1["rom_cm"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals(0.41, rep1["mean_concentric_velocity_m_s"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals(1.25, rep1["hip_vs_shoulder_rise_ratio"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        val rep1Cands = rep1["candidate_flags"]!!.jsonArray.map { it.jsonObject["fault_id"]!!.jsonPrimitive.content }.toSet()
        assertEquals(setOf("BP-6", "SQ-3", "DL-7"), rep1Cands)
        assertEquals(KinematicJsonBuilder.CALIBRATED_HYBRID_CANDIDATE_FLAG_ALLOWLIST, rep1Cands)
        assertEquals("BP-4", rep1["not_evaluated"]!!.jsonArray[0].jsonObject["fault_id"]!!.jsonPrimitive.content)

        // Rep 2 had only noisy flags (BP-5, DL-6, DL-10) -> candidate_flags omitted completely
        val rep2 = reps[1].jsonObject
        assertNull("clean/noisy-only rep should omit candidate_flags", rep2["candidate_flags"])
        assertNull("null rise ratio omitted", rep2["hip_vs_shoulder_rise_ratio"])
    }

    @Test
    fun `explicit sq1PhoneDepthEnabled forwards SQ-1 candidate and depth number while default omits both`() {
        val squatPayload = sampleSetPayload(
            lift = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            rep1Faults = listOf(flag("SQ-1", sev = 2), flag("SQ-2", sev = 2)),
            squatDepthCm = 6.5
        )

        val defaultJson = KinematicJsonBuilder.buildDebriefJsonString(squatPayload, ThresholdConfig.DEFAULTS)
        val defaultRep1 = Json.parseToJsonElement(defaultJson).jsonObject["reps"]!!.jsonArray[0].jsonObject
        assertNull("default omits squat_depth_relative_to_knee_cm", defaultRep1["squat_depth_relative_to_knee_cm"])
        assertNull("default omits SQ-1 and SQ-2 from candidate_flags", defaultRep1["candidate_flags"])

        val phoneDepthOn = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + ("sq1PhoneDepthEnabled" to 1.0)
        )
        val depthOnJson = KinematicJsonBuilder.buildDebriefJsonString(squatPayload, phoneDepthOn)
        val depthOnRep1 = Json.parseToJsonElement(depthOnJson).jsonObject["reps"]!!.jsonArray[0].jsonObject
        assertNotNull(depthOnRep1["squat_depth_relative_to_knee_cm"])
        assertEquals(6.5, depthOnRep1["squat_depth_relative_to_knee_cm"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        val candIds = depthOnRep1["candidate_flags"]!!.jsonArray.map { it.jsonObject["fault_id"]!!.jsonPrimitive.content }
        assertEquals(listOf("SQ-1"), candIds)
    }

    @Test
    fun `static coaching prefix and dynamic context honor calibratedHybrid switch and include SSB SQ-12 guard`() {
        val hybridPrefix = GeminiContract.buildStaticCoachingPrefix()
        assertTrue(hybridPrefix.contains("VISUAL VERIFICATION RULE:"))
        assertFalse(hybridPrefix.contains("GROUND TRUTH RULE:"))
        assertTrue(hybridPrefix.contains("Report 0 to 3 issues (0 when the set is clean"))
        assertTrue(hybridPrefix.contains("Step 1 (Inspect Video, Stills & Candidate Flags):"))
        assertTrue(hybridPrefix.contains("Do NOT flag `SQ-12` for a stable forward torso angle or normal box-squat posture"))
        assertFalse(hybridPrefix.contains("Especially common on SSB squats"))

        val legacyPrefix = GeminiContract.buildStaticCoachingPrefix(calibratedHybrid = false)
        assertTrue(legacyPrefix.contains("GROUND TRUTH RULE:"))
        assertFalse(legacyPrefix.contains("VISUAL VERIFICATION RULE:"))
        assertTrue(legacyPrefix.contains("Step 1 (Verify Ground Truth):"))
        assertTrue(legacyPrefix.contains("Especially common on SSB squats"))

        val baseParams = GeminiDynamicPromptParams(
            liftDisplayName = "Back Squat",
            variantDisplayName = "BOX_SSB",
            loadValue = 180.0,
            loadUnitsSymbol = "lb",
            targetReps = 6,
            lifterHeightCm = 175.0,
            experienceLevel = "INTERMEDIATE",
            coachNotes = "",
            sentClipDurationSec = 48.0,
            wasClipCappedTo90Sec = false,
            sampledFps = 8,
            kinematicJson = """{"lift":"BACK_SQUAT","rep_count":6}"""
        )
        val hybridDynamic = GeminiDynamicPromptBuilder.buildUserContextText(baseParams)
        assertTrue(hybridDynamic.contains(GeminiDynamicPromptBuilder.CALIBRATED_KINEMATICS_HEADER))
        assertTrue(hybridDynamic.contains("Any `candidate_flags` are high-precision hints"))
        assertTrue(hybridDynamic.contains("Report 0 issues (`issues: []`) if the set looks clean."))
        assertTrue(hybridDynamic.contains(GeminiDynamicPromptBuilder.VELOCITY_WINDOW_NOTE))
        assertFalse(hybridDynamic.contains(GeminiDynamicPromptBuilder.LEGACY_KINEMATICS_HEADER))

        val legacyDynamic = GeminiDynamicPromptBuilder.buildUserContextText(
            baseParams.copy(calibratedHybridPrompt = false)
        )
        assertTrue(legacyDynamic.contains(GeminiDynamicPromptBuilder.LEGACY_KINEMATICS_HEADER))
        assertFalse(legacyDynamic.contains(GeminiDynamicPromptBuilder.CALIBRATED_KINEMATICS_HEADER))
        assertFalse(legacyDynamic.contains(GeminiDynamicPromptBuilder.VELOCITY_WINDOW_NOTE))
    }
}
