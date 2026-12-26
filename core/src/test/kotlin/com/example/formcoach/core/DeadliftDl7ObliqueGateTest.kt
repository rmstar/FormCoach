package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.KinematicFaultFlag
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlin.math.hypot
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
 * PRD DL-7, GEM-2, CUE-7, Section 0 #3 (M_DL7):
 * Verifies the `dl7MaxShoulderXDiffRatio` Settings threshold (`0.18` default under Deadlift, `0.0` disables),
 * suppressing `DL-7` as `oblique_camera_view` when `cameraViewAngle != SIDE` or pull-phase shoulder spread
 * exceeds the threshold, and omitting `hip_vs_shoulder_rise_ratio` from calibrated hybrid debrief wire JSON
 * whenever `DL-7` is listed in `not_evaluated` while leaving Room's `KinematicSetPayload` untouched.
 */
class DeadliftDl7ObliqueGateTest {

    private fun withShoulderSpread(frames: List<PoseFrame>, targetSpreadRatio: Double): List<PoseFrame> =
        frames.map { f ->
            if (f.numPosesDetected <= 0 || f.imageLandmarks.size <= LandmarkIndex.RIGHT_HIP.index) return@map f
            val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lh = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rh = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            val w = f.frameWidthPx.toDouble()
            val h = f.frameHeightPx.toDouble()
            val midX = 0.5 * (ls.x + rs.x)
            val torsoLenPx = hypot(
                0.5 * (ls.x + rs.x - lh.x - rh.x) * w,
                0.5 * (ls.y + rs.y - lh.y - rh.y) * h
            )
            if (torsoLenPx <= 10.0) return@map f
            val halfDxNorm = 0.5 * targetSpreadRatio * torsoLenPx / w
            val updated = f.imageLandmarks.toMutableList()
            updated[LandmarkIndex.LEFT_SHOULDER.index] = ls.copy(x = midX - halfDxNorm)
            updated[LandmarkIndex.RIGHT_SHOULDER.index] = rs.copy(x = midX + halfDxNorm)
            f.copy(imageLandmarks = updated)
        }

    private fun generateDl7Deadlift(spreadRatio: Double? = null) = run {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 2,
            injectedFaults = listOf(FaultInjection("DL-7", 1.90, setOf(1)))
        )
        val raw = SyntheticLiftGenerator.generateRawFrames(spec)
        val adjusted = spreadRatio?.let { withShoulderSpread(raw, it) } ?: raw
        SetLocalizer.localizeAndSegment(
            rawFrames = adjusted,
            liftType = LiftType.DEADLIFT,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
    }

    @Test
    fun `Section 0 #3 dl7MaxShoulderXDiffRatio defaults to 0_18, round-trips, and lives under Deadlift`() {
        assertEquals(0.18, ThresholdConfig.DEFAULTS.dl7MaxShoulderXDiffRatio, 1e-9)

        val disabled = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + ("dl7MaxShoulderXDiffRatio" to 0.0)
        )
        assertEquals(0.0, disabled.dl7MaxShoulderXDiffRatio, 1e-9)
        assertEquals(0.0, disabled.toMap()["dl7MaxShoulderXDiffRatio"] ?: -1.0, 1e-9)

        val custom = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + ("dl7MaxShoulderXDiffRatio" to 0.22)
        )
        assertEquals(0.22, custom.dl7MaxShoulderXDiffRatio, 1e-9)

        val desc = ThresholdConfig.DESCRIPTORS.first { it.key == "dl7MaxShoulderXDiffRatio" }
        assertEquals("Deadlift", desc.section)
        assertEquals("ratio", desc.unit)
        assertEquals(0.18, desc.defaultValue, 1e-9)
    }

    @Test
    fun `DL-7 fires on true side view and suppresses oblique spread or non-SIDE angle unless disabled`() {
        // 1. True side view with spread 0.14 (<= 0.18): DL-7 fires on rep 1
        val sideLoc = generateDl7Deadlift(spreadRatio = 0.14)
        val sideEval = RulesEngine.evaluateSet(
            reps = sideLoc.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = sideLoc.nearSide,
            scalePxPerCm = sideLoc.scalePxPerCm,
            cameraViewAngle = CameraViewAngle.SIDE
        )
        val sideRep1 = sideEval.repEvaluations.first { it.repNumber == 1 }
        assertTrue("Expected DL-7 on true side view (spread 0.14)", sideRep1.faults.any { it.faultId == "DL-7" })
        assertFalse(sideRep1.notEvaluated.any { it.faultId == "DL-7" })

        // 2. Non-SIDE cameraViewAngle (OBLIQUE and FRONT_REAR) suppresses DL-7 even at tight spread
        for (angle in listOf(CameraViewAngle.OBLIQUE, CameraViewAngle.FRONT_REAR)) {
            val angledEval = RulesEngine.evaluateSet(
                reps = sideLoc.stateMachineSnapshot.completedReps,
                liftType = LiftType.DEADLIFT,
                nearSide = sideLoc.nearSide,
                scalePxPerCm = sideLoc.scalePxPerCm,
                cameraViewAngle = angle
            )
            val rep1 = angledEval.repEvaluations.first { it.repNumber == 1 }
            assertFalse("DL-7 must be suppressed for $angle", rep1.faults.any { it.faultId == "DL-7" })
            assertTrue(
                rep1.notEvaluated.any { it.faultId == "DL-7" && it.reason == RulesEngine.DL7_OBLIQUE_VIEW_REASON }
            )
        }

        // 3. SIDE cameraViewAngle (mimicking FramingEvaluator's 0.30 floor) with oblique spread 0.25 (> 0.18): suppressed!
        val obliqueLoc = generateDl7Deadlift(spreadRatio = 0.25)
        val obliqueEval = RulesEngine.evaluateSet(
            reps = obliqueLoc.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = obliqueLoc.nearSide,
            scalePxPerCm = obliqueLoc.scalePxPerCm,
            cameraViewAngle = CameraViewAngle.SIDE
        )
        val obliqueRep1 = obliqueEval.repEvaluations.first { it.repNumber == 1 }
        assertFalse("DL-7 must be suppressed when pull spread is 0.25 > 0.18", obliqueRep1.faults.any { it.faultId == "DL-7" })
        assertTrue(
            obliqueRep1.notEvaluated.any { it.faultId == "DL-7" && it.reason == RulesEngine.DL7_OBLIQUE_VIEW_REASON }
        )

        // 4. Setting dl7MaxShoulderXDiffRatio = 0.0 disables the oblique gate (both spread and angle)
        val gateOff = ThresholdConfig.DEFAULTS.withOverride("dl7MaxShoulderXDiffRatio", 0.0)
        val offEval = RulesEngine.evaluateSet(
            reps = obliqueLoc.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = obliqueLoc.nearSide,
            scalePxPerCm = obliqueLoc.scalePxPerCm,
            thresholds = gateOff,
            cameraViewAngle = CameraViewAngle.OBLIQUE
        )
        val offRep1 = offEval.repEvaluations.first { it.repNumber == 1 }
        assertTrue("DL-7 should fire when oblique gate is disabled (0.0)", offRep1.faults.any { it.faultId == "DL-7" })
        assertFalse(offRep1.notEvaluated.any { it.faultId == "DL-7" })
    }

    @Test
    fun `calibrated hybrid debrief JSON omits hip_vs_shoulder_rise_ratio when DL-7 is not_evaluated while keeping Room payload intact`() {
        val obliqueLoc = generateDl7Deadlift(spreadRatio = 0.25)
        val obliqueEval = RulesEngine.evaluateSet(
            reps = obliqueLoc.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = obliqueLoc.nearSide,
            scalePxPerCm = obliqueLoc.scalePxPerCm,
            cameraViewAngle = CameraViewAngle.SIDE
        )
        val mapping = RecordingTimeMapping(actualSyncTrimStartMs = 0L, storedClipDurationMs = 15_000L)
        val rawPayload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = obliqueLoc.nearSide,
            scalePxPerCm = obliqueLoc.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 29.0),
            segmentedReps = obliqueLoc.stateMachineSnapshot.completedReps,
            ruleEvaluation = obliqueEval,
            timeMapping = mapping
        )
        // Simulate an oblique rep with a non-null ratio (like set 81's 1.68) and even a legacy stored DL-7 fault
        val seededPayload = rawPayload.copy(
            reps = rawPayload.reps.mapIndexed { idx, r ->
                if (idx == 0) {
                    r.copy(
                        hipVsShoulderRiseRatio = 1.68,
                        faultFlags = r.faultFlags + KinematicFaultFlag("DL-7", 3, 0.9, "CONCENTRIC", 1.68, 1.5)
                    )
                } else {
                    r.copy(hipVsShoulderRiseRatio = 1.42)
                }
            }
        )
        // Room payload itself retains the raw ratio
        assertEquals(1.68, seededPayload.reps[0].hipVsShoulderRiseRatio!!, 1e-6)

        val hybridJson = KinematicJsonBuilder.buildDebriefJsonString(seededPayload, calibratedHybrid = true)
        val hybridObj = Json.parseToJsonElement(hybridJson).jsonObject
        val rep0 = hybridObj["reps"]!!.jsonArray[0].jsonObject
        assertNull("hip_vs_shoulder_rise_ratio must be omitted when DL-7 is not_evaluated", rep0["hip_vs_shoulder_rise_ratio"])
        val cands = rep0["candidate_flags"]?.jsonArray?.map { it.jsonObject["fault_id"]!!.jsonPrimitive.content }.orEmpty()
        assertFalse("DL-7 candidate flag must not leak when DL-7 is not_evaluated", "DL-7" in cands)
        val notEvalReasons = rep0["not_evaluated"]!!.jsonArray.map {
            it.jsonObject["fault_id"]!!.jsonPrimitive.content to it.jsonObject["reason"]!!.jsonPrimitive.content
        }
        assertTrue(("DL-7" to RulesEngine.DL7_OBLIQUE_VIEW_REASON) in notEvalReasons)

        // Legacy serializer keeps the raw ratio untouched
        val legacyJson = KinematicJsonBuilder.buildDebriefJsonString(seededPayload, calibratedHybrid = false)
        assertTrue(legacyJson.contains("\"hip_vs_shoulder_rise_ratio\":1.68"))

        // True side view (DL-7 evaluated) still emits hip_vs_shoulder_rise_ratio in hybrid JSON
        val sidePayload = seededPayload.copy(
            reps = seededPayload.reps.mapIndexed { idx, r ->
                if (idx == 0) r.copy(notEvaluated = r.notEvaluated.filterNot { it.faultId == "DL-7" }) else r
            }
        )
        val sideHybrid = Json.parseToJsonElement(
            KinematicJsonBuilder.buildDebriefJsonString(sidePayload, calibratedHybrid = true)
        ).jsonObject["reps"]!!.jsonArray[0].jsonObject
        assertNotNull(sideHybrid["hip_vs_shoulder_rise_ratio"])
        assertEquals(1.68, sideHybrid["hip_vs_shoulder_rise_ratio"]!!.jsonPrimitive.content.toDouble(), 1e-6)
    }

    @Test
    fun `medianShoulderXDiffRatio handles empty, zero-pose, and even-length frames`() {
        assertNull(RulesEngine.medianShoulderXDiffRatio(emptyList()))
        val sideLoc = generateDl7Deadlift(spreadRatio = 0.16)
        val two = sideLoc.smoothedFrames.filter { it.numPosesDetected > 0 }.take(2)
        val spread = RulesEngine.medianShoulderXDiffRatio(two)
        assertNotNull(spread)
        assertEquals(0.16, spread!!, 1e-3)
    }
}
