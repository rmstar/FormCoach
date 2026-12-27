package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.live.LiveCheckNotes
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD SQ-2, SQ-3, SQ-7, CUE-7, FRM-9, POSE-6, Section 0 #3 (M_SQ2):
 * Verifies continuous `Geometry.trunkInclination` across `dx = 0` under oblique 3D depth `dz`,
 * 3-frame median back-angle-drop `SQ-2` evaluation, far-foot teleport rejection in `Geometry.midfoot`,
 * oblique heel-separation and unstable near-foot guards on `SQ-3`/`SQ-7`, and `LiveCheckNotes.squatFrontRear`
 * honoring `phoneMeasuresSquatHipShift` (ADR 19).
 */
class SquatSagittalRobustnessTest {

    private fun generateSquat(
        faults: List<FaultInjection> = emptyList(),
        repCount: Int = 1
    ) = run {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            repCount = repCount,
            injectedFaults = faults
        )
        val raw = SyntheticLiftGenerator.generateRawFrames(spec)
        SetLocalizer.localizeAndSegment(
            rawFrames = raw,
            liftType = LiftType.BACK_SQUAT,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
    }

    private fun baseFrame(): PoseFrame =
        SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BACK_SQUAT, repCount = 1, leadInSec = 0.0)
        ).first { it.numPosesDetected > 0 && it.imageLandmark(LandmarkIndex.LEFT_HIP).visibility >= 0.9 }

    @Test
    fun `Section 0 #3 M_SQ2 thresholds default, round-trip, and appear under Back Squat in cm`() {
        val d = ThresholdConfig.DEFAULTS
        assertEquals(12.0, d.sq3MaxFarFootDisagreementCm, 1e-9)
        assertEquals(8.5, d.sqSagittalMaxHeelXDiffCm, 1e-9)
        assertEquals(18.0, d.sq3MaxNearFootDriftCm, 1e-9)

        for ((key, custom) in listOf(
            "sq3MaxFarFootDisagreementCm" to 15.5,
            "sqSagittalMaxHeelXDiffCm" to 9.25,
            "sq3MaxNearFootDriftCm" to 22.0
        )) {
            val desc = ThresholdConfig.DESCRIPTORS.single { it.key == key }
            assertEquals("$key section", "Back Squat", desc.section)
            assertEquals("$key unit", "cm", desc.unit)
            val roundTripped = ThresholdConfig.fromMap(d.toMap() + (key to custom))
            assertEquals(custom, roundTripped.toMap()[key] ?: -1.0, 1e-9)
            val disabled = ThresholdConfig.fromMap(d.toMap() + (key to 0.0))
            assertEquals(0.0, disabled.toMap()[key] ?: -1.0, 1e-9)
        }
    }

    @Test
    fun `SQ-2 trunkInclination is continuous across dx=0 with large oblique 3D dz and in 2D fallback`() {
        val base = baseFrame()
        val toeSign = Geometry.toeDirectionSign(base, BodySide.LEFT)

        fun frameWithTrunk(dx3Forward: Double, dz3: Double, dx2Px: Double, worldVis: Double): PoseFrame {
            val img = base.imageLandmarks.toMutableList()
            val wrd = base.worldLandmarks.toMutableList()
            val lh2 = img[LandmarkIndex.LEFT_HIP.index].copy(visibility = 1.0)
            val ls2 = lh2.copy(
                x = (lh2.x + (dx2Px * toeSign) / base.frameWidthPx),
                y = (lh2.y - 120.0 / base.frameHeightPx),
                visibility = 1.0
            )
            img[LandmarkIndex.LEFT_HIP.index] = lh2
            img[LandmarkIndex.LEFT_SHOULDER.index] = ls2
            // Hide far side so near-side coordinates are tested directly
            img[LandmarkIndex.RIGHT_HIP.index] = img[LandmarkIndex.RIGHT_HIP.index].copy(visibility = 0.0)
            img[LandmarkIndex.RIGHT_SHOULDER.index] = img[LandmarkIndex.RIGHT_SHOULDER.index].copy(visibility = 0.0)

            val lh3 = wrd[LandmarkIndex.LEFT_HIP.index].copy(x = 0.0, y = 0.0, z = 0.0, visibility = worldVis)
            val ls3 = lh3.copy(
                x = (dx3Forward * toeSign),
                y = -0.45,
                z = dz3,
                visibility = worldVis
            )
            wrd[LandmarkIndex.LEFT_HIP.index] = lh3
            wrd[LandmarkIndex.LEFT_SHOULDER.index] = ls3
            wrd[LandmarkIndex.RIGHT_HIP.index] = wrd[LandmarkIndex.RIGHT_HIP.index].copy(visibility = 0.0)
            wrd[LandmarkIndex.RIGHT_SHOULDER.index] = wrd[LandmarkIndex.RIGHT_SHOULDER.index].copy(visibility = 0.0)
            return base.copy(imageLandmarks = img, worldLandmarks = wrd)
        }

        // Large oblique dz = 0.42 m previously gave +43 deg at dx2=+1 px and -43 deg at dx2=-1 px (86 deg jump)
        val justForward = Geometry.trunkInclination(frameWithTrunk(0.005, 0.42, 1.0, 1.0), BodySide.LEFT)!!
        val justBack = Geometry.trunkInclination(frameWithTrunk(-0.005, 0.42, -1.0, 1.0), BodySide.LEFT)!!
        assertFalse(justForward.usedImageFallback)
        assertTrue("Expected positive forward lean, got ${justForward.degrees}", justForward.degrees > 0.0)
        assertTrue("Expected negative backward lean, got ${justBack.degrees}", justBack.degrees < 0.0)
        assertTrue(
            "Expected smooth transition across 0, got ${justForward.degrees} vs ${justBack.degrees}",
            abs(justForward.degrees - justBack.degrees) < 2.0
        )

        // Genuine forward lean and layback signs/magnitudes preserved (used by DL-10 & OP-1)
        val forward30 = Geometry.trunkInclination(frameWithTrunk(0.26, 0.0, 60.0, 1.0), BodySide.LEFT)!!
        val layback20 = Geometry.trunkInclination(frameWithTrunk(-0.164, 0.0, -40.0, 1.0), BodySide.LEFT)!!
        assertEquals(30.0, forward30.degrees, 0.5)
        assertEquals(-20.0, layback20.degrees, 0.5)

        // 2D image fallback when 3D world visibility is low
        val fb = Geometry.trunkInclination(frameWithTrunk(0.0, 0.42, -30.0, 0.1), BodySide.LEFT)!!
        assertTrue(fb.usedImageFallback)
        assertTrue("Expected ~-14 deg 2D layback, got ${fb.degrees}", fb.degrees in -15.0..-13.0)
    }

    @Test
    fun `SQ-2 ignores 1px sign-flip when torso gets more upright, fires on genuine good-morning, and skips layback`() {
        val loc = generateSquat(repCount = 1)
        val rep = loc.stateMachineSnapshot.completedReps.single()
        val near = loc.nearSide
        val ts = rep.phaseTimestamps
        val toeSign = Geometry.toeDirectionSign(rep.frames.first(), near)

        fun setBackAngle(f: PoseFrame, backDeg: Double, forwardSign: Double, obliqueDz: Double = 0.0): PoseFrame {
            val rad = Math.toRadians(90.0 - backDeg)
            val horiz = 0.50 * sin(rad)
            val vert = 0.50 * cos(rad)
            val dx3 = if (obliqueDz != 0.0) forwardSign * 0.004 else forwardSign * horiz
            val dz3 = if (obliqueDz != 0.0) obliqueDz else 0.0
            val img = f.imageLandmarks.toMutableList()
            val wrd = f.worldLandmarks.toMutableList()
            val lh2 = img[LandmarkIndex.LEFT_HIP.index].copy(visibility = 1.0)
            val ls2 = lh2.copy(
                x = (lh2.x + forwardSign * toeSign * (if (obliqueDz != 0.0) 1.0 else 120.0 * sin(rad)) / f.frameWidthPx),
                y = (lh2.y - 120.0 / f.frameHeightPx),
                visibility = 1.0
            )
            img[LandmarkIndex.LEFT_HIP.index] = lh2
            img[LandmarkIndex.LEFT_SHOULDER.index] = ls2
            img[LandmarkIndex.RIGHT_HIP.index] = img[LandmarkIndex.RIGHT_HIP.index].copy(visibility = 0.0)
            img[LandmarkIndex.RIGHT_SHOULDER.index] = img[LandmarkIndex.RIGHT_SHOULDER.index].copy(visibility = 0.0)

            val lh3 = wrd[LandmarkIndex.LEFT_HIP.index].copy(x = 0.0, y = 0.0, z = 0.0, visibility = 1.0)
            val ls3 = lh3.copy(x = (dx3 * toeSign), y = -vert, z = dz3, visibility = 1.0)
            wrd[LandmarkIndex.LEFT_HIP.index] = lh3
            wrd[LandmarkIndex.LEFT_SHOULDER.index] = ls3
            wrd[LandmarkIndex.RIGHT_HIP.index] = wrd[LandmarkIndex.RIGHT_HIP.index].copy(visibility = 0.0)
            wrd[LandmarkIndex.RIGHT_SHOULDER.index] = wrd[LandmarkIndex.RIGHT_SHOULDER.index].copy(visibility = 0.0)
            return f.copy(imageLandmarks = img, worldLandmarks = wrd)
        }

        // Disable ratio path to isolate the trunk-inclination branch of SQ-2
        val degOnly = ThresholdConfig.DEFAULTS.withOverride("sq2MaxHipShoulderRiseRatio", 99.0)
        val concIndices = rep.frames.indices.filter { rep.frames[it].timestampMs in ts.concentricStartMs..ts.lockoutMs }
        val firstHalf = concIndices.take(maxOf(2, concIndices.size / 2))
        assertTrue("Expected at least 6 first-half concentric frames", firstHalf.size >= 6)

        // Case A: set 161 / set 85 regression — bottom has back=46 deg (44 deg from vertical via dz) with 1 px negative
        // crossing, mid becomes more upright at back=67 deg (+23 deg from vertical). Must NOT flag SQ-2.
        val uprightFrames = rep.frames.toMutableList()
        for ((k, idx) in firstHalf.withIndex()) {
            uprightFrames[idx] = if (k < 3) {
                setBackAngle(uprightFrames[idx], backDeg = 46.0, forwardSign = -1.0, obliqueDz = 0.35)
            } else {
                setBackAngle(uprightFrames[idx], backDeg = 67.0, forwardSign = 1.0)
            }
        }
        val uprightEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = uprightFrames)), LiftType.BACK_SQUAT, near, loc.scalePxPerCm,
            thresholds = degOnly, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertFalse("SQ-2 must stay silent when torso gets more upright", uprightEval.faults.any { it.faultId == "SQ-2" })

        // Case B: single corrupted endpoint frame at startF must be absorbed by 3-frame median
        val glitchFrames = rep.frames.toMutableList()
        for ((k, idx) in firstHalf.withIndex()) {
            glitchFrames[idx] = if (k == 0) {
                setBackAngle(glitchFrames[idx], backDeg = 88.0, forwardSign = 1.0) // single-frame spike
            } else {
                setBackAngle(glitchFrames[idx], backDeg = 55.0, forwardSign = 1.0)
            }
        }
        val glitchEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = glitchFrames)), LiftType.BACK_SQUAT, near, loc.scalePxPerCm,
            thresholds = degOnly, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertFalse("Single corrupted start frame must not fire SQ-2", glitchEval.faults.any { it.faultId == "SQ-2" })

        // Case C: genuine good-morning squat (back drops from 60 deg to 38 deg = +22 deg > 15 deg, leaning forward)
        val gmFrames = rep.frames.toMutableList()
        for ((k, idx) in firstHalf.withIndex()) {
            gmFrames[idx] = if (k < firstHalf.size / 2) {
                setBackAngle(gmFrames[idx], backDeg = 60.0, forwardSign = 1.0)
            } else {
                setBackAngle(gmFrames[idx], backDeg = 38.0, forwardSign = 1.0)
            }
        }
        val gmEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = gmFrames)), LiftType.BACK_SQUAT, near, loc.scalePxPerCm,
            thresholds = degOnly, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        val gmFault = gmEval.faults.singleOrNull { it.faultId == "SQ-2" }
        assertNotNull("Genuine good-morning squat must still fire SQ-2", gmFault)
        assertEquals("deg", gmFault!!.metricUnit)
        assertEquals(22.0, gmFault.measuredValue, 1.0)

        // Case D: leaning backward at mid (forwardSign = -1.0) must not fire SQ-2 or report occlusion
        val laybackFrames = rep.frames.toMutableList()
        for ((k, idx) in firstHalf.withIndex()) {
            laybackFrames[idx] = if (k < firstHalf.size / 2) {
                setBackAngle(laybackFrames[idx], backDeg = 85.0, forwardSign = -1.0)
            } else {
                setBackAngle(laybackFrames[idx], backDeg = 60.0, forwardSign = -1.0)
            }
        }
        val lbEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = laybackFrames)), LiftType.BACK_SQUAT, near, loc.scalePxPerCm,
            thresholds = degOnly, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertFalse(lbEval.faults.any { it.faultId == "SQ-2" })
        assertFalse(lbEval.notEvaluated.any { it.faultId == "SQ-2" && it.reason == "occlusion" })
    }

    @Test
    fun `SQ-3 midfoot ignores far-foot teleport beyond threshold and blends when consistent or disabled`() {
        val base = baseFrame()
        val scale = 3.0 // px/cm
        val w = base.frameWidthPx.toDouble()
        val nearX = 0.50

        fun frameWithFarShiftCm(shiftCm: Double): PoseFrame {
            val lms = base.imageLandmarks.toMutableList()
            lms[LandmarkIndex.LEFT_HEEL.index] = lms[LandmarkIndex.LEFT_HEEL.index].copy(x = (nearX + 0.02), visibility = 0.98)
            lms[LandmarkIndex.LEFT_FOOT_INDEX.index] = lms[LandmarkIndex.LEFT_FOOT_INDEX.index].copy(x = (nearX - 0.02), visibility = 0.98)
            val farShiftNorm = (shiftCm * scale) / w
            lms[LandmarkIndex.RIGHT_HEEL.index] = lms[LandmarkIndex.RIGHT_HEEL.index].copy(x = (nearX + 0.02 + farShiftNorm), visibility = 0.95)
            lms[LandmarkIndex.RIGHT_FOOT_INDEX.index] = lms[LandmarkIndex.RIGHT_FOOT_INDEX.index].copy(x = (nearX - 0.02 + farShiftNorm), visibility = 0.95)
            return base.copy(imageLandmarks = lms)
        }

        // Within 12 cm (4 cm): blends halfway -> +2 cm
        val close = Geometry.midfoot(frameWithFarShiftCm(4.0), BodySide.LEFT, scale)!!
        assertEquals(nearX + (2.0 * scale) / w, close.normalizedPoint.x, 1e-4)

        // Beyond 12 cm (35 cm teleport): ignores far foot -> stays on nearX
        val teleport = Geometry.midfoot(frameWithFarShiftCm(35.0), BodySide.LEFT, scale)!!
        assertEquals(nearX, teleport.normalizedPoint.x, 1e-4)

        // Disabled (0.0): blends halfway again -> +17.5 cm
        val disabled = ThresholdConfig.DEFAULTS.withOverride("sq3MaxFarFootDisagreementCm", 0.0)
        val blended = Geometry.midfoot(frameWithFarShiftCm(35.0), BodySide.LEFT, scale, thresholds = disabled)!!
        assertEquals(nearX + (17.5 * scale) / w, blended.normalizedPoint.x, 1e-4)
    }

    @Test
    fun `SQ-3 and SQ-7 gate oblique heel separation and unstable near midfoot while preserving true side-view TP`() {
        val loc = generateSquat(faults = listOf(FaultInjection("SQ-3", 9.0, setOf(1))), repCount = 1)
        val rep = loc.stateMachineSnapshot.completedReps.single()
        val near = loc.nearSide
        val scale = loc.scalePxPerCm

        fun shiftFarHeel(frames: List<PoseFrame>, shiftCm: Double, count: Int): List<PoseFrame> =
            frames.mapIndexed { idx, f ->
                val lms = f.imageLandmarks.toMutableList()
                val nh = lms[LandmarkIndex.LEFT_HEEL.index]
                if (idx < count) {
                    val dx = (shiftCm * scale / f.frameWidthPx)
                    lms[LandmarkIndex.RIGHT_HEEL.index] = lms[LandmarkIndex.RIGHT_HEEL.index].copy(
                        x = nh.x + dx,
                        visibility = 0.90
                    )
                } else {
                    lms[LandmarkIndex.RIGHT_HEEL.index] = lms[LandmarkIndex.RIGHT_HEEL.index].copy(visibility = 0.10)
                }
                f.copy(imageLandmarks = lms)
            }

        // Baseline true side view: SQ-3 fires (preserves set 2 TP)
        val baseEval = RulesEngine.evaluateSet(
            listOf(rep), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertTrue("True side-view SQ-3 must fire", baseEval.faults.any { it.faultId == "SQ-3" })

        // Oblique heel separation (11.2 cm > 8.5 cm) on >= 5 visible frames -> both SQ-3 & SQ-7 not_evaluated: oblique_view
        val obliqueFrames = shiftFarHeel(rep.frames, shiftCm = 11.2, count = 12)
        val obliqueSetEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = obliqueFrames)), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        )
        val obliqueRepEval = obliqueSetEval.repEvaluations.single()
        assertFalse(obliqueRepEval.faults.any { it.faultId == "SQ-3" || it.faultId == "SQ-7" })
        assertTrue(obliqueRepEval.notEvaluated.any { it.faultId == "SQ-3" && it.reason == "oblique_view" })
        assertTrue(obliqueRepEval.notEvaluated.any { it.faultId == "SQ-7" && it.reason == "oblique_view" })

        // Omitted from calibrated hybrid candidate_flags
        val payload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.BACK_SQUAT,
            variant = LiftVariant.HIGH_BAR,
            load = 100.0,
            units = LoadUnits.KG,
            nearSide = near,
            scalePxPerCm = scale,
            poseFpsStats = PoseFpsStats(30.0, 29.0),
            segmentedReps = listOf(rep.copy(frames = obliqueFrames)),
            ruleEvaluation = obliqueSetEval,
            timeMapping = RecordingTimeMapping(0L, 10_000L)
        )
        val hybridJson = KinematicJsonBuilder.buildDebriefJsonString(payload, calibratedHybrid = true)
        val cands = Json.parseToJsonElement(hybridJson).jsonObject["reps"]!!.jsonArray[0].jsonObject["candidate_flags"]
            ?.jsonArray?.map { it.jsonObject["fault_id"]!!.jsonPrimitive.content }.orEmpty()
        assertFalse("SQ-3 must not leak into candidate_flags when oblique", "SQ-3" in cands)

        // Only 4 visible frames above 8.5 cm -> below 5-frame minimum, SQ-3 still evaluated
        val sparseFrames = shiftFarHeel(rep.frames, shiftCm = 11.2, count = 4)
        val sparseEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = sparseFrames)), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertTrue("Sparse 4-frame far-heel flicker must not gate SQ-3", sparseEval.faults.any { it.faultId == "SQ-3" })

        // Single-frame near-foot outlier (40 cm) on >= 25-frame rep is trimmed by p05..p95 -> SQ-3 still fires
        val oneOutlier = rep.frames.mapIndexed { idx, f ->
            if (idx != 5) f else {
                val lms = f.imageLandmarks.toMutableList()
                val dx = (40.0 * scale / f.frameWidthPx)
                lms[LandmarkIndex.LEFT_HEEL.index] = lms[LandmarkIndex.LEFT_HEEL.index].copy(x = lms[LandmarkIndex.LEFT_HEEL.index].x + dx)
                lms[LandmarkIndex.LEFT_FOOT_INDEX.index] = lms[LandmarkIndex.LEFT_FOOT_INDEX.index].copy(x = lms[LandmarkIndex.LEFT_FOOT_INDEX.index].x + dx)
                f.copy(imageLandmarks = lms)
            }
        }
        val outlierEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = oneOutlier)), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertTrue("Single-frame foot outlier must be trimmed, not suppress SQ-3", outlierEval.faults.any { it.faultId == "SQ-3" })

        // Sustained near-foot drift (28 cm across half the rep, p05..p95 > 18 cm) -> foot_tracking_unstable
        // (Hide far heel so the oblique-heel gate does not trigger first.)
        val unstableFrames = rep.frames.mapIndexed { idx, f ->
            val lms = f.imageLandmarks.toMutableList()
            lms[LandmarkIndex.RIGHT_HEEL.index] = lms[LandmarkIndex.RIGHT_HEEL.index].copy(visibility = 0.10)
            if (idx >= rep.frames.size / 2) {
                val dx = (28.0 * scale / f.frameWidthPx)
                lms[LandmarkIndex.LEFT_HEEL.index] = lms[LandmarkIndex.LEFT_HEEL.index].copy(x = lms[LandmarkIndex.LEFT_HEEL.index].x + dx)
                lms[LandmarkIndex.LEFT_FOOT_INDEX.index] = lms[LandmarkIndex.LEFT_FOOT_INDEX.index].copy(x = lms[LandmarkIndex.LEFT_FOOT_INDEX.index].x + dx)
            }
            f.copy(imageLandmarks = lms)
        }
        val unstableEval = RulesEngine.evaluateSet(
            listOf(rep.copy(frames = unstableFrames)), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        ).repEvaluations.single()
        assertFalse(unstableEval.faults.any { it.faultId == "SQ-3" })
        assertTrue(unstableEval.notEvaluated.any { it.faultId == "SQ-3" && it.reason == "foot_tracking_unstable" })

        // Set-level consistency: an oblique tripod set stays oblique across all reps even if rep 2 briefly dips
        // below 8.5 cm (e.g. set 161 rep 2 = 7.38 cm vs set median 11.30 cm), and a true side set never flickers.
        val rep1Oblique = rep.copy(repNumber = 1, frames = shiftFarHeel(rep.frames, shiftCm = 12.0, count = 14))
        val rep2Dip = rep.copy(repNumber = 2, frames = shiftFarHeel(rep.frames, shiftCm = 7.0, count = 8))
        val setObliqueEval = RulesEngine.evaluateSet(
            listOf(rep1Oblique, rep2Dip), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        )
        assertTrue(setObliqueEval.repEvaluations.all { re ->
            re.notEvaluated.any { it.faultId == "SQ-3" && it.reason == "oblique_view" } &&
                re.notEvaluated.any { it.faultId == "SQ-7" && it.reason == "oblique_view" }
        })

        val rep1Side = rep.copy(repNumber = 1, frames = shiftFarHeel(rep.frames, shiftCm = 2.0, count = 14))
        val rep2Glitch = rep.copy(repNumber = 2, frames = shiftFarHeel(rep.frames, shiftCm = 12.0, count = 6))
        val setSideEval = RulesEngine.evaluateSet(
            listOf(rep1Side, rep2Glitch), LiftType.BACK_SQUAT, near, scale, cameraViewAngle = CameraViewAngle.SIDE
        )
        assertTrue(setSideEval.repEvaluations.all { re ->
            re.faults.any { it.faultId == "SQ-3" } &&
                re.notEvaluated.none { it.faultId == "SQ-3" && it.reason == "oblique_view" }
        })
    }

    @Test
    fun `ADR 19 LiveCheckNotes squatFrontRear covers all four depth and hip-shift combinations`() {
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR, LiveCheckNotes.squatFrontRear(true, true))
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED, LiveCheckNotes.squatFrontRear(true, false))
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR_DEPTH_NOT_MEASURED, LiveCheckNotes.squatFrontRear(false, true))
        assertEquals(LiveCheckNotes.SQUAT_FRONT_REAR_KNEE_CAVE_ONLY, LiveCheckNotes.squatFrontRear(false, false))
        for (note in LiveCheckNotes.ALL) {
            assertTrue(note.length <= LiveCheckNotes.STORED_MAX_CHARS)
            assertEquals(note, LiveCheckNotes.matching(note))
        }
    }
}
