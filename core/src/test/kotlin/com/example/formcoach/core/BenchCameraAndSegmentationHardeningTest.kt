package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import com.example.formcoach.core.state.BenchVariantClassifier
import com.example.formcoach.core.state.SetLocalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FRM-2, TRK-1..5, SEG-2, POSE-13, CUE-7:
 * Verifies 35°-55° foot-side oblique bench camera guidance, straight-on foot-end bench detection
 * (even with staggered ankles), pre-set voice tracking check angle warnings, oblique incline bench
 * classification, single-frame far-wrist visibility flicker + brief NO_POSE touch resilience,
 * implausible bench ROM / high lost-tracking count-only guard, and Settings-surfaced thresholds.
 */
class BenchCameraAndSegmentationHardeningTest {

    private fun benchBaselineFrames(
        variant: LiftVariant = LiftVariant.INCLINE_BENCH,
        repCount: Int = 5
    ): List<PoseFrame> = SyntheticLiftGenerator.generateRawFrames(
        SyntheticSetSpec(
            liftType = LiftType.BENCH_PRESS,
            variant = variant,
            repCount = repCount,
            interRepPauseSec = 0.08
        )
    )

    /**
     * Widens shoulder/hip horizontal separation to simulate an oblique (45°) or straight-on foot-end view.
     * In the synthetic side-view bench frame, torso length is ~0.22 normalized units.
     */
    private fun PoseFrame.withHorizontalSpread(
        shoulderDx: Double,
        hipDx: Double,
        ankleYOffset: Double = 0.0
    ): PoseFrame {
        val updated = imageLandmarks.toMutableList()
        fun shift(idx: LandmarkIndex, dx: Double, dy: Double = 0.0) {
            val lm = updated[idx.index]
            updated[idx.index] = lm.copy(
                x = (lm.x + dx).coerceIn(0.08, 0.92),
                y = (lm.y + dy).coerceIn(0.08, 0.92)
            )
        }
        shift(LandmarkIndex.LEFT_SHOULDER, -shoulderDx / 2.0)
        shift(LandmarkIndex.RIGHT_SHOULDER, shoulderDx / 2.0)
        shift(LandmarkIndex.LEFT_HIP, -hipDx / 2.0)
        shift(LandmarkIndex.RIGHT_HIP, hipDx / 2.0)
        if (ankleYOffset != 0.0) {
            shift(LandmarkIndex.RIGHT_ANKLE, 0.0, ankleYOffset)
        }
        return copy(imageLandmarks = updated)
    }

    @Test
    fun `FRM-2 bench camera setup guide recommends 35-55 degree foot-side oblique`() {
        val guide = FramingEvaluator.cameraSetupGuideFor(LiftType.BENCH_PRESS)
        assertTrue(guide.optimalAngleBadge, guide.optimalAngleBadge.contains("35°–55°"))
        assertEquals(35f to 55f, guide.recommendedAngleDegRange)
        assertTrue(guide.quickBannerTip, guide.quickBannerTip.contains("35°–55°"))
        assertTrue(guide.avoidTip, guide.avoidTip.contains("straight-on", ignoreCase = true))
        assertTrue(guide.avoidTip, guide.avoidTip.contains("90°"))
    }

    @Test
    fun `FRM-2 bench press accepts 35-55 oblique as GREEN and flags straight-on foot view with staggered ankles as FRONT_REAR AMBER`() {
        val base = benchBaselineFrames(repCount = 1).first()

        // 1. 45-degree oblique view (shX/T ~ 0.45, hipX/T ~ 0.25) -> OBLIQUE, GREEN for bench press
        val obliqueFrame = base.withHorizontalSpread(shoulderDx = 0.10, hipDx = 0.055)
        val obliqueStatus = FramingEvaluator.evaluate(obliqueFrame, LiftType.BENCH_PRESS)
        assertEquals(CameraViewAngle.OBLIQUE, obliqueStatus.viewAngle)
        assertTrue("Oblique bench should satisfy sideViewDetected", obliqueStatus.sideViewDetected)
        assertEquals(FramingOverallState.GREEN, obliqueStatus.overallState)

        // 2. Straight-on foot-end bench view (shX/T >= 0.85, hipX/T >= 0.50) even with staggered ankles (ankY/T > 0.15)
        val straightOnFrame = base.withHorizontalSpread(
            shoulderDx = 0.28,
            hipDx = 0.20,
            ankleYOffset = 0.07 // vertical stagger > 0.15 * torso that used to misclassify as OBLIQUE
        )
        val straightOnStatus = FramingEvaluator.evaluate(straightOnFrame, LiftType.BENCH_PRESS)
        assertEquals(CameraViewAngle.FRONT_REAR, straightOnStatus.viewAngle)
        assertFalse("Straight-on foot view must not satisfy sideViewDetected", straightOnStatus.sideViewDetected)
        assertEquals(FramingOverallState.AMBER, straightOnStatus.overallState)
        assertTrue(
            "Straight-on guidance should recommend 35°-55° angle: ${straightOnStatus.guidanceMessage}",
            straightOnStatus.guidanceMessage.contains("35°–55°")
        )
    }

    @Test
    fun `TRK-2 pre-set Coach check camera warns BAD_ANGLE on straight-on bench and stays GOOD on 45-degree oblique`() {
        val base = benchBaselineFrames(repCount = 1).first()
        val straightOnWindow = List(45) { i ->
            base.withHorizontalSpread(shoulderDx = 0.28, hipDx = 0.20, ankleYOffset = 0.07)
                .copy(frameIndex = i, timestampMs = i * 33L)
        }
        val badAngleResult = TrackingCheck.evaluateBeforeSet(straightOnWindow, LiftType.BENCH_PRESS)
        assertEquals(TrackingCheckVerdict.BAD_ANGLE, badAngleResult.verdict)
        assertEquals(TrackingCheck.BENCH_STRAIGHT_ON_MESSAGE, badAngleResult.message)
        assertTrue(badAngleResult.message.contains("45 degree", ignoreCase = true))

        val obliqueWindow = List(45) { i ->
            base.withHorizontalSpread(shoulderDx = 0.10, hipDx = 0.055)
                .copy(frameIndex = i, timestampMs = i * 33L)
        }
        val obliqueResult = TrackingCheck.evaluateBeforeSet(obliqueWindow, LiftType.BENCH_PRESS)
        assertEquals(TrackingCheckVerdict.GOOD, obliqueResult.verdict)
        assertEquals("Tracking looks good.", obliqueResult.message)
    }

    @Test
    fun `BenchVariantClassifier recognizes INCLINE_BENCH from oblique camera angle`() {
        val rawIncline = benchBaselineFrames(variant = LiftVariant.INCLINE_BENCH, repCount = 3)
            .map { it.withHorizontalSpread(shoulderDx = 0.10, hipDx = 0.055) }
        val smoother = PoseFrameSmoother(ThresholdConfig.DEFAULTS)
        val smoothed = rawIncline.map { smoother.smooth(it) }
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = rawIncline,
            liftType = LiftType.BENCH_PRESS,
            overrideScalePxPerCm = 3.5
        )
        val cls = BenchVariantClassifier.classify(
            frames = smoothed,
            completedReps = localized.stateMachineSnapshot.completedReps,
            nearSide = localized.nearSide
        )
        assertEquals(CameraViewAngle.OBLIQUE, cls.cameraViewAngle)
        assertEquals(LiftVariant.INCLINE_BENCH, cls.detectedVariant)
    }

    @Test
    fun `SEG-2 bench segmentation survives mid-concentric single-frame far-wrist flicker and brief NO_POSE at touch`() {
        val raw = benchBaselineFrames(variant = LiftVariant.INCLINE_BENCH, repCount = 5)
        val baselineLocalized = SetLocalizer.localizeAndSegment(
            rawFrames = raw,
            liftType = LiftType.BENCH_PRESS,
            overrideScalePxPerCm = 3.5
        )
        val baselineReps = baselineLocalized.stateMachineSnapshot.completedReps
        assertEquals(5, baselineReps.size)

        // Inject real Set 26 failure modes on Rep 3:
        // (a) 2-frame NO_POSE gap right at chest touch
        // (b) 1-frame far-wrist visibility flicker lower by ~4 cm mid-concentric (simulating oblique perspective)
        val rep3 = baselineReps[2]
        val touchMs = rep3.phaseTimestamps.bottomMs ?: rep3.phaseTimestamps.concentricStartMs
        val midAscentMs = (touchMs + rep3.phaseTimestamps.lockoutMs) / 2L

        val perturbed = raw.map { f ->
            when {
                f.timestampMs in (touchMs - 33L)..(touchMs + 33L) ->
                    f.copy(
                        imageLandmarks = f.imageLandmarks.map { it.copy(visibility = 0.0) },
                        numPosesDetected = 0
                    )
                kotlin.math.abs(f.timestampMs - midAscentMs) <= 20L -> {
                    val lms = f.imageLandmarks.toMutableList()
                    val rw = lms[LandmarkIndex.RIGHT_WRIST.index]
                    // Far wrist briefly reappears lower in image (larger y) -> pulls bar proxy down on 1 frame
                    lms[LandmarkIndex.RIGHT_WRIST.index] = rw.copy(y = (rw.y + 0.045).coerceAtMost(0.95), visibility = 0.65)
                    f.copy(imageLandmarks = lms)
                }
                else -> f
            }
        }

        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = perturbed,
            liftType = LiftType.BENCH_PRESS,
            overrideScalePxPerCm = 3.5
        )
        assertNull("Clean oblique set with 1-frame wrist flicker must stay measured", localized.countOnlyReps)
        val reps = localized.stateMachineSnapshot.completedReps
        val counted = reps.filter { it.counted && !it.isFailedRep }
        val failed = reps.filter { it.isFailedRep }
        assertEquals("Must keep all 5 counted reps despite 1-frame wrist flicker & touch NO_POSE", 5, counted.size)
        assertEquals("Must not emit false failed rep on 1-frame flicker", 0, failed.size)
        for (rep in counted) {
            assertTrue(
                "Rep ${rep.repNumber} lockout (${rep.phaseTimestamps.lockoutMs}) must be <= repEnd (${rep.phaseTimestamps.repEndMs})",
                rep.phaseTimestamps.lockoutMs <= rep.phaseTimestamps.repEndMs
            )
        }
    }

    @Test
    fun `POSE-13 and CUE-7 implausible bench ROM or high lost-tracking fraction converts set to count-only`() {
        val raw = benchBaselineFrames(variant = LiftVariant.INCLINE_BENCH, repCount = 5)
        // Corrupt 35% of frames to NO_POSE (exceeding segPoorTrackingLostFraction = 0.25) while keeping reps detectable
        val highDrop = raw.mapIndexed { idx, f ->
            if (idx % 10 in 0..3 && idx > 15 && idx < raw.size - 15) {
                f.copy(
                    imageLandmarks = f.imageLandmarks.map { it.copy(visibility = 0.0) },
                    numPosesDetected = 0
                )
            } else {
                f
            }
        }
        val highDropLocalized = SetLocalizer.localizeAndSegment(
            rawFrames = highDrop,
            liftType = LiftType.BENCH_PRESS,
            overrideScalePxPerCm = 3.5
        )
        assertNotNull("High lost-tracking bench set must convert to countOnlyReps", highDropLocalized.countOnlyReps)
        assertTrue(highDropLocalized.countOnlyReps!!.repCount > 0)
        assertTrue(highDropLocalized.stateMachineSnapshot.completedReps.isEmpty())

        // Implausible ROM: force tiny scale (0.5 px/cm) so normal 40cm bar travel looks like ~280 cm > 95 cm
        val hugeRomLocalized = SetLocalizer.localizeAndSegment(
            rawFrames = raw,
            liftType = LiftType.BENCH_PRESS,
            overrideScalePxPerCm = 0.5
        )
        assertNotNull("Implausible >95cm bench ROM must convert to countOnlyReps", hugeRomLocalized.countOnlyReps)
        assertEquals(5, hugeRomLocalized.countOnlyReps!!.repCount)
        assertTrue(
            "Implausible-ROM bench set must emit zero measured reps so bogus speeds/faults are suppressed",
            hugeRomLocalized.stateMachineSnapshot.completedReps.isEmpty()
        )
    }

    @Test
    fun `New framing, Files API, and bench ROM thresholds are named constants surfaced in Settings`() {
        val descriptors = ThresholdConfig.DESCRIPTORS.associateBy { it.key }

        val straightOn = descriptors["frmBenchStraightOnMinShoulderTorsoRatio"]
        assertNotNull(straightOn)
        assertEquals("Framing", straightOn!!.section)
        assertEquals(0.85, straightOn.defaultValue, 1e-9)

        val filesApi = descriptors["gemFilesApiMinFileMb"]
        assertNotNull(filesApi)
        assertEquals("Gemini & Storage", filesApi!!.section)
        assertEquals(4.0, filesApi.defaultValue, 1e-9)

        val maxRom = descriptors["segBenchMaxPlausibleRomCm"]
        assertNotNull(maxRom)
        assertEquals("Segmentation", maxRom!!.section)
        assertEquals(95.0, maxRom.defaultValue, 1e-9)

        val custom = ThresholdConfig.DEFAULTS
            .withOverride("frmBenchStraightOnMinShoulderTorsoRatio", 0.95)
            .withOverride("gemFilesApiMinFileMb", 8.0)
            .withOverride("segBenchMaxPlausibleRomCm", 110.0)
        assertEquals(0.95, custom.frmBenchStraightOnMinShoulderTorsoRatio, 1e-9)
        assertEquals(8.0, custom.gemFilesApiMinFileMb, 1e-9)
        assertEquals(110.0, custom.segBenchMaxPlausibleRomCm, 1e-9)
    }
}
