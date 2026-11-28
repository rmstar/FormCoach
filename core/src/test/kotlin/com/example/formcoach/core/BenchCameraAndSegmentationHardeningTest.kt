package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import com.example.formcoach.core.state.BenchVariantClassifier
import com.example.formcoach.core.state.SetLocalizer
import kotlin.math.abs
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
    fun `FRM-2 bench press accepts 35-55 oblique as GREEN and flags straight-on foot view and pure side view as AMBER`() {
        val base = benchBaselineFrames(repCount = 1).first()

        // 1. 45-degree oblique view (shX/T ~ 0.45, hipX/T ~ 0.25) -> OBLIQUE, GREEN for bench press
        val obliqueFrame = base.withHorizontalSpread(shoulderDx = 0.10, hipDx = 0.055)
        val obliqueStatus = FramingEvaluator.evaluate(obliqueFrame, LiftType.BENCH_PRESS)
        assertEquals(CameraViewAngle.OBLIQUE, obliqueStatus.viewAngle)
        assertTrue("Oblique bench should satisfy sideViewDetected", obliqueStatus.sideViewDetected)
        assertEquals(FramingOverallState.GREEN, obliqueStatus.overallState)

        // 1b. Heavily foreshortened 45-degree oblique flat bench (high shX/T ~ 1.25 but horizontal torso offset > 0.35 * T)
        // must remain OBLIQUE (GREEN), NOT misclassify as straight-on FRONT_REAR!
        val foreshortenedOblique = base.withHorizontalSpread(shoulderDx = 0.28, hipDx = 0.18)
        val foreshortenedStatus = FramingEvaluator.evaluate(foreshortenedOblique, LiftType.BENCH_PRESS)
        assertEquals(CameraViewAngle.OBLIQUE, foreshortenedStatus.viewAngle)
        assertEquals(FramingOverallState.GREEN, foreshortenedStatus.overallState)

        // 2. True straight-on foot-end bench view (shoulders & hips stacked along X, torsoHorizAlignRatio <= 0.35)
        // even with staggered ankles (ankY/T > 0.15) -> FRONT_REAR, AMBER
        val frontBase = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                cameraViewAngle = CameraViewAngle.FRONT_REAR,
                repCount = 1
            )
        ).first()
        val straightOnFrame = frontBase.withHorizontalSpread(
            shoulderDx = 0.0,
            hipDx = 0.0,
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

        // 3. Pure 90-degree side view on bench press -> SIDE, AMBER (bumper plates hide arms)
        val pureSideStatus = FramingEvaluator.evaluate(base, LiftType.BENCH_PRESS)
        assertEquals(CameraViewAngle.SIDE, pureSideStatus.viewAngle)
        assertFalse("Pure 90° side bench must not satisfy sideViewDetected", pureSideStatus.sideViewDetected)
        assertEquals(FramingOverallState.AMBER, pureSideStatus.overallState)
        assertTrue(pureSideStatus.guidanceMessage.contains("35°–55°"))
    }

    @Test
    fun `TRK-2 pre-set Coach check camera warns BAD_ANGLE on straight-on and pure-side bench and stays GOOD on 45-degree oblique`() {
        val base = benchBaselineFrames(repCount = 1).first()
        val frontBase = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                cameraViewAngle = CameraViewAngle.FRONT_REAR,
                repCount = 1
            )
        ).first()
        val straightOnWindow = List(45) { i ->
            frontBase.withHorizontalSpread(shoulderDx = 0.0, hipDx = 0.0, ankleYOffset = 0.07)
                .copy(frameIndex = i, timestampMs = i * 33L)
        }
        val badAngleResult = TrackingCheck.evaluateBeforeSet(straightOnWindow, LiftType.BENCH_PRESS)
        assertEquals(TrackingCheckVerdict.BAD_ANGLE, badAngleResult.verdict)
        assertEquals(TrackingCheck.BENCH_STRAIGHT_ON_MESSAGE, badAngleResult.message)
        assertTrue(badAngleResult.message.contains("45 degree", ignoreCase = true))

        val pureSideWindow = List(45) { i -> base.copy(frameIndex = i, timestampMs = i * 33L) }
        val pureSideResult = TrackingCheck.evaluateBeforeSet(pureSideWindow, LiftType.BENCH_PRESS)
        assertEquals(TrackingCheckVerdict.BAD_ANGLE, pureSideResult.verdict)
        assertEquals(TrackingCheck.BENCH_SIDE_ON_MESSAGE, pureSideResult.message)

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
            .withOverride("frmBenchStraightOnMaxTorsoXRatio", 0.40)
            .withOverride("segGlitchMinReferenceHeightRatio", 0.25)
            .withOverride("segBarProxyMaxWristYDiffRatio", 0.05)
            .withOverride("segBenchMinDescentCm", 14.0)
            .withOverride("segBenchMaxRepDropoutSec", 0.90)
            .withOverride("bpCloseGripMaxWristToShoulderRatio", 1.80)
            .withOverride("bpInclineMinShoulderElevationCm", 20.0)
            .withOverride("gemFilesApiMinFileMb", 8.0)
            .withOverride("segBenchMaxPlausibleRomCm", 110.0)
        assertEquals(0.95, custom.frmBenchStraightOnMinShoulderTorsoRatio, 1e-9)
        assertEquals(0.40, custom.frmBenchStraightOnMaxTorsoXRatio, 1e-9)
        assertEquals(0.25, custom.segGlitchMinReferenceHeightRatio, 1e-9)
        assertEquals(0.05, custom.segBarProxyMaxWristYDiffRatio, 1e-9)
        assertEquals(14.0, custom.segBenchMinDescentCm, 1e-9)
        assertEquals(0.90, custom.segBenchMaxRepDropoutSec, 1e-9)
        assertEquals(1.80, custom.bpCloseGripMaxWristToShoulderRatio, 1e-9)
        assertEquals(20.0, custom.bpInclineMinShoulderElevationCm, 1e-9)
        assertEquals(8.0, custom.gemFilesApiMinFileMb, 1e-9)
        assertEquals(110.0, custom.segBenchMaxPlausibleRomCm, 1e-9)
    }

    @Test
    fun `POSE-5 and POSE-6 mixed-bilateral elbow occlusion and barProxy wrist outlier guard prevent angle and bar collapse`() {
        val obliqueFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.CLOSE_GRIP_BENCH,
                cameraViewAngle = CameraViewAngle.OBLIQUE,
                repCount = 1
            )
        ).first()

        // 1. Hide far (RIGHT) elbow while keeping far shoulder & far wrist high-visibility:
        // straight near arm at lockout must NOT collapse to a mixed-bilateral zig-zag angle!
        val imElb = obliqueFrame.imageLandmarks.toMutableList()
        val w3Elb = obliqueFrame.worldLandmarks.toMutableList()
        imElb[LandmarkIndex.RIGHT_ELBOW.index] = imElb[LandmarkIndex.RIGHT_ELBOW.index].copy(visibility = 0.20)
        w3Elb[LandmarkIndex.RIGHT_ELBOW.index] = w3Elb[LandmarkIndex.RIGHT_ELBOW.index].copy(visibility = 0.20)
        val occludedFarElbow = obliqueFrame.copy(imageLandmarks = imElb, worldLandmarks = w3Elb)
        val elbowDeg = Geometry.elbowAngle(occludedFarElbow, BodySide.LEFT)?.degrees
        assertNotNull(elbowDeg)
        assertTrue("Expected straight lockout elbow >= 160 deg despite occluded far elbow, got $elbowDeg", elbowDeg!! >= 160.0)

        // 2. barProxy rejects a vertically collapsed wrist (> segBarProxyMaxWristYDiffRatio = 0.04)
        val nearWr = obliqueFrame.imageLandmark(LandmarkIndex.LEFT_WRIST)
        val imCollapsedFar = obliqueFrame.imageLandmarks.toMutableList()
        imCollapsedFar[LandmarkIndex.RIGHT_WRIST.index] = nearWr.copy(y = (nearWr.y + 0.15).coerceAtMost(0.95), visibility = 0.95)
        val barBench = Geometry.barProxy(
            obliqueFrame.copy(imageLandmarks = imCollapsedFar),
            BodySide.LEFT,
            preferHigherWristOnDisagreement = true
        )!!
        assertEquals("Bench barProxy must stay at true higher near wrist", nearWr.y, barBench.normalizedPoint.y, 1e-4)

        // 3. When near wrist is high-confidence (0.99) and far wrist is lower-confidence held stale higher (0.68),
        // bench barProxy must NOT jump upward to the low-confidence stale far wrist!
        val imStaleFar = obliqueFrame.imageLandmarks.toMutableList()
        imStaleFar[LandmarkIndex.LEFT_WRIST.index] = nearWr.copy(y = 0.55, visibility = 0.99)
        imStaleFar[LandmarkIndex.RIGHT_WRIST.index] = nearWr.copy(y = 0.48, visibility = 0.68)
        val barStaleGuard = Geometry.barProxy(
            obliqueFrame.copy(imageLandmarks = imStaleFar),
            BodySide.LEFT,
            preferHigherWristOnDisagreement = true
        )!!
        assertEquals("Low-confidence stale far wrist must not pull barProxy upward", 0.55, barStaleGuard.normalizedPoint.y, 1e-4)
    }

    @Test
    fun `POSE-8 and POSE-13 oblique bench scale uses unforeshortened lockout arm and glitch filter floors foreshortened torso`() {
        val obliqueRaw = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.CLOSE_GRIP_BENCH,
                cameraViewAngle = CameraViewAngle.OBLIQUE,
                repCount = 3,
                leadInSec = 0.0
            )
        )
        // Foreshorten the lying horizontal torso to ~50% of true length while keeping vertical arm height intact
        val foreshortened = obliqueRaw.map { f ->
            val im = f.imageLandmarks.toMutableList()
            val shL = im[LandmarkIndex.LEFT_SHOULDER.index]
            val shR = im[LandmarkIndex.RIGHT_SHOULDER.index]
            val midShX = (shL.x + shR.x) * 0.5
            for (idx in listOf(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP)) {
                val lm = im[idx.index]
                im[idx.index] = lm.copy(x = midShX + (lm.x - midShX) * 0.45)
            }
            f.copy(imageLandmarks = im)
        }
        val scale = Geometry.benchScalePxPerCm(foreshortened, 175.0, BodySide.LEFT)
        assertNotNull(scale)
        assertTrue("Oblique foreshortened bench scale must stay near 3.5 px/cm via arm lockout, got $scale", abs(scale!! - 3.5) <= 0.45)

        // PoseGlitchFilter with floor keeps normal oblique jitter while still catching genuine teleport
        val normalGlitches = PoseGlitchFilter.glitchFrameIndices(foreshortened)
        assertTrue("Normal oblique bench frames must not be dropped as glitches, dropped=$normalGlitches", normalGlitches.isEmpty())

        val withTeleport = foreshortened.toMutableList()
        val mid = withTeleport.size / 2
        withTeleport[mid] = withTeleport[mid].copy(
            imageLandmarks = withTeleport[mid].imageLandmarks.map { lm ->
                lm.copy(x = (lm.x + 0.35).coerceAtMost(0.99), y = (lm.y + 0.35).coerceAtMost(0.99))
            }
        )
        assertTrue("Genuine large skeleton teleport must still be caught", mid in PoseGlitchFilter.glitchFrameIndices(withTeleport))
    }

    @Test
    fun `BenchVariantClassifier detects oblique CLOSE_GRIP_BENCH and prevents false INCLINE on arched flat bench`() {
        // 1. Oblique close-grip bench press -> CLOSE_GRIP_BENCH (and survives model saying FLAT_BENCH)
        val rawCg = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.CLOSE_GRIP_BENCH,
                cameraViewAngle = CameraViewAngle.OBLIQUE,
                repCount = 3
            )
        )
        val localizedCg = SetLocalizer.localizeAndSegment(rawCg, LiftType.BENCH_PRESS, 175.0)
        assertEquals(3, localizedCg.stateMachineSnapshot.repCount)
        val clsCg = BenchVariantClassifier.classify(
            frames = localizedCg.smoothedFrames,
            completedReps = localizedCg.stateMachineSnapshot.completedReps,
            nearSide = localizedCg.nearSide
        )
        assertEquals(CameraViewAngle.OBLIQUE, clsCg.cameraViewAngle)
        assertTrue("Oblique close grip must be detected", clsCg.isCloseGripDetected)
        assertEquals(LiftVariant.CLOSE_GRIP_BENCH, clsCg.detectedVariant)
        assertEquals(
            LiftVariant.CLOSE_GRIP_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(clsCg, "FLAT_BENCH", userPinnedVariant = false)
        )

        // 2. Oblique flat bench with regular grip and arched back (~22 deg) but low 3D world shoulder elevation (< 18.5 cm)
        // must classify as FLAT_BENCH, NOT INCLINE_BENCH or CLOSE_GRIP_BENCH
        val rawFlat = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                cameraViewAngle = CameraViewAngle.OBLIQUE,
                repCount = 2
            )
        ).map { f ->
            // Simulate thoracic arch (~20 deg torso angle) with only 12 cm 3D shoulder elevation
            val w3 = f.worldLandmarks.toMutableList()
            for (idx in listOf(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER)) {
                val h = w3[if (idx == LandmarkIndex.LEFT_SHOULDER) LandmarkIndex.LEFT_HIP.index else LandmarkIndex.RIGHT_HIP.index]
                w3[idx.index] = w3[idx.index].copy(y = h.y - 0.12) // 12 cm < bpInclineMinShoulderElevationCm (18.5 cm)
            }
            f.copy(worldLandmarks = w3)
        }
        val localizedFlat = SetLocalizer.localizeAndSegment(rawFlat, LiftType.BENCH_PRESS, 175.0)
        val clsFlat = BenchVariantClassifier.classify(
            frames = localizedFlat.smoothedFrames,
            completedReps = localizedFlat.stateMachineSnapshot.completedReps,
            nearSide = localizedFlat.nearSide
        )
        assertFalse("Arched flat bench with 12 cm world elevation must not false-classify as incline", clsFlat.isInclineDetected)
        assertFalse("Regular grip oblique bench must not false-classify as close-grip", clsFlat.isCloseGripDetected)
        assertEquals(LiftVariant.FLAT_BENCH, clsFlat.detectedVariant)
    }

    @Test
    fun `REC-2 and REC-5 unsegmented or count-only bench recording never truncates video trim to post-set setup`() {
        val raw = benchBaselineFrames(variant = LiftVariant.FLAT_BENCH, repCount = 3)
        // Corrupt all active reps to NO_POSE while keeping a static bench posture at the very end of the clip:
        // SetLocalizer must keep the full recording range instead of trimming to the final 4 seconds!
        val cutoffMs = raw.last().timestampMs - 2_000L
        val staticSetup = raw.first()
        val brokenWithTail = raw.map { f ->
            if (f.timestampMs < cutoffMs) {
                f.copy(imageLandmarks = f.imageLandmarks.map { it.copy(visibility = 0.0) }, numPosesDetected = 0)
            } else {
                staticSetup.copy(frameIndex = f.frameIndex, timestampMs = f.timestampMs)
            }
        }
        val localized = SetLocalizer.localizeAndSegment(brokenWithTail, LiftType.BENCH_PRESS, 175.0)
        assertEquals(0, localized.stateMachineSnapshot.repCount)
        assertNotNull("Tail static setup should have fired firstStaticSetupTimestampMs", localized.stateMachineSnapshot.firstStaticSetupTimestampMs)
        assertEquals(brokenWithTail.first().timestampMs, localized.requestedTrimStartRawMs)
        assertEquals(brokenWithTail.last().timestampMs, localized.requestedTrimEndRawMs)
    }

    @Test
    fun `SEG-2 and POSE-12 steep incline 2D elbow cross-check, leading bench unrack rejection, and pose detector thresholds`() {
        // 1. Steep incline 3D Z-foreshortening: when 3D world elbow bends to ~120 deg while 2D arm is 152 deg,
        // Geometry.elbowAngle trusts the unforeshortened >=145 deg 2D extension so touch-and-go lockouts don't merge!
        val lockoutFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.INCLINE_BENCH, repCount = 1)
        ).first()
        val w3 = lockoutFrame.worldLandmarks.toMutableList()
        val im = lockoutFrame.imageLandmarks.toMutableList()
        // Bend 3D elbow in Z so 3D angle drops < 130 deg, and slightly flex 2D elbow to ~152 deg (< 158 deg)
        w3[LandmarkIndex.LEFT_ELBOW.index] = w3[LandmarkIndex.LEFT_ELBOW.index].copy(z = w3[LandmarkIndex.LEFT_ELBOW.index].z + 0.18)
        w3[LandmarkIndex.RIGHT_ELBOW.index] = w3[LandmarkIndex.RIGHT_ELBOW.index].copy(z = w3[LandmarkIndex.RIGHT_ELBOW.index].z + 0.18)
        im[LandmarkIndex.LEFT_ELBOW.index] = im[LandmarkIndex.LEFT_ELBOW.index].copy(x = im[LandmarkIndex.LEFT_ELBOW.index].x + 0.025)
        im[LandmarkIndex.RIGHT_ELBOW.index] = im[LandmarkIndex.RIGHT_ELBOW.index].copy(x = im[LandmarkIndex.RIGHT_ELBOW.index].x + 0.025)
        val foreshortenedIncline = lockoutFrame.copy(imageLandmarks = im, worldLandmarks = w3)
        val deg = Geometry.elbowAngle(foreshortenedIncline, BodySide.LEFT)?.degrees
        assertNotNull(deg)
        assertTrue("Expected >= 145 deg 2D cross-checked elbow on steep incline, got $deg", deg!! >= 145.0)

        // 2. Leading J-cup unrack (short, shallow dip-and-press before 4 real full-ROM reps) is dropped & renumbered 1..4
        val unrackRaw = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                repCount = 1,
                setupHoldSec = 0.5,
                eccentricSec = 0.35,
                bottomDwellSec = 0.05,
                concentricSec = 0.35,
                lockoutHoldSec = 0.2,
                leadOutSec = 0.1
            )
        ).map { f ->
            // Shrink vertical wrist travel to ~45% so unrack ROM is ~20 cm (< 65% of 46 cm real reps)
            val lms = f.imageLandmarks.toMutableList()
            val shY = lms[LandmarkIndex.LEFT_SHOULDER.index].y
            val topY = shY - 0.25
            for (idx in listOf(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST)) {
                val cur = lms[idx.index]
                lms[idx.index] = cur.copy(y = topY + (cur.y - topY) * 0.45)
            }
            f.copy(imageLandmarks = lms)
        }
        val mainSetRaw = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                repCount = 4,
                setupHoldSec = 0.4,
                eccentricSec = 1.0,
                concentricSec = 1.1
            )
        )
        val tShift = unrackRaw.last().timestampMs + 33L
        val combined = unrackRaw + mainSetRaw.mapIndexed { idx, f ->
            f.copy(frameIndex = unrackRaw.size + idx, timestampMs = tShift + f.timestampMs)
        }
        val localized = SetLocalizer.localizeAndSegment(combined, LiftType.BENCH_PRESS, 175.0, overrideScalePxPerCm = 3.5)
        val counted = localized.stateMachineSnapshot.completedReps.filter { it.counted && !it.isFailedRep }
        assertEquals("Short shallow leading bench unrack must be dropped, leaving 4 real reps", 4, counted.size)
        assertEquals(listOf(1, 2, 3, 4), counted.map { it.repNumber })

        // 3. PoseLandmarker confidence gates are named constants surfaced in Settings under "Pose"
        val descriptors = ThresholdConfig.DESCRIPTORS.associateBy { it.key }
        assertEquals("Pose", descriptors["poseMinDetectionConfidence"]?.section)
        assertEquals(0.50, descriptors["poseMinDetectionConfidence"]!!.defaultValue, 1e-9)
        assertEquals(0.50, descriptors["poseMinPresenceConfidence"]!!.defaultValue, 1e-9)
        assertEquals(0.50, descriptors["poseMinTrackingConfidence"]!!.defaultValue, 1e-9)
        val overridden = ThresholdConfig.DEFAULTS
            .withOverride("poseMinDetectionConfidence", 0.35)
            .withOverride("poseMinPresenceConfidence", 0.35)
            .withOverride("poseMinTrackingConfidence", 0.40)
        assertEquals(0.35, overridden.poseMinDetectionConfidence, 1e-9)
        assertEquals(0.35, overridden.poseMinPresenceConfidence, 1e-9)
        assertEquals(0.40, overridden.poseMinTrackingConfidence, 1e-9)

        // 4. When near wrist is occluded behind a bumper plate, Geometry.elbowAngle falls back to complete far arm
        val nearWristOccludedLms = lockoutFrame.imageLandmarks.toMutableList()
        val nearWristOccludedW3 = lockoutFrame.worldLandmarks.toMutableList()
        nearWristOccludedLms[LandmarkIndex.RIGHT_WRIST.index] = nearWristOccludedLms[LandmarkIndex.RIGHT_WRIST.index].copy(visibility = 0.12)
        nearWristOccludedW3[LandmarkIndex.RIGHT_WRIST.index] = nearWristOccludedW3[LandmarkIndex.RIGHT_WRIST.index].copy(visibility = 0.12)
        val occludedNearFrame = lockoutFrame.copy(imageLandmarks = nearWristOccludedLms, worldLandmarks = nearWristOccludedW3)
        val farArmElbow = Geometry.elbowAngle(occludedNearFrame, BodySide.RIGHT)?.degrees
        assertNotNull("Expected complete far-arm elbow angle fallback when near wrist is occluded", farArmElbow)
        assertTrue(farArmElbow!! >= 145.0)

        // 5. Sitting-down / sitting-up frames with wrists below shoulders on a 0-rep flat bench must NOT trigger INCLINE_BENCH
        val sittingWalkFrames = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.INCLINE_BENCH, repCount = 1)
        ).take(20).map { f ->
            val lms = f.imageLandmarks.toMutableList()
            val shY = lms[LandmarkIndex.LEFT_SHOULDER.index].y
            // Hands resting on lap / bench pad below shoulders (sitting up, not pressing)
            lms[LandmarkIndex.LEFT_WRIST.index] = lms[LandmarkIndex.LEFT_WRIST.index].copy(y = shY + 0.15)
            lms[LandmarkIndex.RIGHT_WRIST.index] = lms[LandmarkIndex.RIGHT_WRIST.index].copy(y = shY + 0.15)
            f.copy(imageLandmarks = lms)
        }
        val sitCls = BenchVariantClassifier.classify(
            frames = sittingWalkFrames,
            completedReps = emptyList(),
            nearSide = BodySide.LEFT,
            fallbackVariant = LiftVariant.FLAT_BENCH
        )
        assertEquals("0-rep sitting frames with hands below shoulders must not trigger INCLINE_BENCH", LiftVariant.FLAT_BENCH, sitCls.detectedVariant)

    }

    @Test
    fun `SEG-2 and SEG-4 slow shallow bench unrack and re-rack at the edges of a set are not counted as reps`() {
        // Real case (7-rep flat bench set): two slow shallow movements before the reps (unracking) and one slow
        // partial lowering after them (re-racking) were counted, giving 10. They are not quick, so only their
        // short bar travel separates them from real reps.
        fun shallowSlowMovement(): List<PoseFrame> = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 1,
                setupHoldSec = 0.5,
                eccentricSec = 1.3,
                concentricSec = 1.6,
                lockoutHoldSec = 0.3,
                leadOutSec = 0.2
            )
        ).map { f ->
            val lms = f.imageLandmarks.toMutableList()
            val topY = lms[LandmarkIndex.LEFT_SHOULDER.index].y - 0.25
            for (idx in listOf(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST)) {
                val cur = lms[idx.index]
                lms[idx.index] = cur.copy(y = topY + (cur.y - topY) * 0.45)
            }
            f.copy(imageLandmarks = lms)
        }
        val realReps = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.FLAT_BENCH,
                repCount = 5,
                setupHoldSec = 0.4,
                eccentricSec = 1.0,
                concentricSec = 1.1
            )
        )
        val combined = mutableListOf<PoseFrame>()
        for (part in listOf(shallowSlowMovement(), shallowSlowMovement(), realReps, shallowSlowMovement())) {
            val shift = if (combined.isEmpty()) 0L else combined.last().timestampMs + 33L
            val base = combined.size
            combined += part.mapIndexed { idx, f -> f.copy(frameIndex = base + idx, timestampMs = shift + f.timestampMs) }
        }

        // With the rule switched off the edge movements are counted: this is what the rule has to remove.
        val ruleOff = ThresholdConfig.DEFAULTS.withOverride("segRackOutMaxRomFraction", 0.0)
        val withoutRule = SetLocalizer.localizeAndSegment(
            combined, LiftType.BENCH_PRESS, 175.0, overrideScalePxPerCm = 3.5, thresholds = ruleOff
        ).stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep }
        assertTrue("Fixture must reproduce the over-count without the rule, got $withoutRule", withoutRule > 5)

        val localized = SetLocalizer.localizeAndSegment(combined, LiftType.BENCH_PRESS, 175.0, overrideScalePxPerCm = 3.5)
        val counted = localized.stateMachineSnapshot.completedReps.filter { it.counted && !it.isFailedRep }
        assertEquals("Only the 5 full-travel reps are counted", 5, counted.size)
        assertEquals(listOf(1, 2, 3, 4, 5), counted.map { it.repNumber })
        assertTrue(
            "No leftover failed rep from the re-rack",
            localized.stateMachineSnapshot.completedReps.none { it.isFailedRep }
        )

        // Real case: the recording ended on frames with no pose (lifter out of the picture), which used to skip
        // every end-of-set check. The edge movements must be dropped then too.
        val lastTs = combined.last().timestampMs
        val noPoseTail = (1..45).map { i ->
            combined.last().copy(
                frameIndex = combined.size + i - 1,
                timestampMs = lastTs + 33L * i,
                numPosesDetected = 0
            )
        }
        val endsWithoutPose = SetLocalizer.localizeAndSegment(
            combined + noPoseTail, LiftType.BENCH_PRESS, 175.0, overrideScalePxPerCm = 3.5
        )
        assertEquals(
            "Edge movements are dropped when the recording ends without a pose",
            5,
            endsWithoutPose.stateMachineSnapshot.completedReps.count { it.counted && !it.isFailedRep }
        )
    }

    @Test
    fun `SEG-2 a weakly seen far wrist is not blended into the bar position`() {
        // Real case (9-rep incline set counted as 8): at lockout before the last rep the far wrist was a held,
        // weakly seen value (visibility 0.69) about 4% of the frame below the near wrist. As the two wrists
        // drifted across the agreement limit the bar position flipped between "near wrist" and "average of
        // both", a dip and jump back that was taken for the press, so the real rep that followed was lost.
        val frame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.BENCH_PRESS, variant = LiftVariant.INCLINE_BENCH, repCount = 1)
        ).first()
        val nearY = frame.imageLandmark(LandmarkIndex.LEFT_WRIST).y
        fun withFarWrist(yBelowNear: Double, visibility: Double): PoseFrame {
            val lms = frame.imageLandmarks.toMutableList()
            lms[LandmarkIndex.LEFT_WRIST.index] = lms[LandmarkIndex.LEFT_WRIST.index].copy(visibility = 0.99)
            lms[LandmarkIndex.RIGHT_WRIST.index] =
                lms[LandmarkIndex.RIGHT_WRIST.index].copy(y = nearY + yBelowNear, visibility = visibility)
            return frame.copy(imageLandmarks = lms)
        }
        val limit = ThresholdConfig.DEFAULTS.segBarProxyMaxWristYDiffRatio
        // Weak far wrist (0.69 < farSideBlendVisibility 0.70): the near wrist alone, on both sides of the limit.
        for (gap in listOf(limit * 0.9, limit * 1.1)) {
            val bar = Geometry.barProxy(withFarWrist(gap, 0.69), BodySide.LEFT, preferHigherWristOnDisagreement = true)
            assertNotNull(bar)
            assertEquals("gap=$gap", nearY, bar!!.normalizedPoint.y, 1e-9)
        }
        // A far wrist seen well enough is still averaged in when the wrists agree.
        val blended = Geometry.barProxy(withFarWrist(limit * 0.9, 0.85), BodySide.LEFT, preferHigherWristOnDisagreement = true)
        assertEquals(nearY + limit * 0.45, blended!!.normalizedPoint.y, 1e-9)
        // Both wrists weakly seen (but valid): unchanged behaviour, they are averaged.
        val bothWeakLms = withFarWrist(limit * 0.9, 0.65).imageLandmarks.toMutableList()
        bothWeakLms[LandmarkIndex.LEFT_WRIST.index] = bothWeakLms[LandmarkIndex.LEFT_WRIST.index].copy(visibility = 0.65)
        val bothWeak = Geometry.barProxy(frame.copy(imageLandmarks = bothWeakLms), BodySide.LEFT, preferHigherWristOnDisagreement = true)
        assertEquals(nearY + limit * 0.45, bothWeak!!.normalizedPoint.y, 1e-9)
    }

    @Test
    fun `VAR-1 CUE-7 low-visibility or oblique bench incline never overrides Gemini FLAT_BENCH`() {
        // 1. Oblique incline classification has hasHighConfidenceTorsoTracking = false so Gemini FLAT_BENCH wins
        val rawInclineOblique = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                cameraViewAngle = CameraViewAngle.OBLIQUE,
                repCount = 3
            )
        )
        val locOblique = SetLocalizer.localizeAndSegment(rawInclineOblique, LiftType.BENCH_PRESS, 175.0)
        val clsOblique = BenchVariantClassifier.classify(
            frames = locOblique.smoothedFrames,
            completedReps = locOblique.stateMachineSnapshot.completedReps,
            nearSide = locOblique.nearSide
        )
        assertTrue("Oblique incline is still detected offline (no Gemini)", clsOblique.isInclineDetected)
        assertFalse("Oblique angle must not claim high-confidence side torso tracking", clsOblique.hasHighConfidenceTorsoTracking)
        assertEquals(
            "Explicit Gemini FLAT_BENCH must not be overridden by oblique perspective",
            LiftVariant.FLAT_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(clsOblique, "FLAT_BENCH", userPinnedVariant = false)
        )
        assertEquals(
            "When Gemini confirms INCLINE_BENCH, INCLINE_BENCH is preserved",
            LiftVariant.INCLINE_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(clsOblique, "INCLINE_BENCH", userPinnedVariant = false)
        )

        // 2. Low-visibility / black-on-black bench frames (< 35% torso coverage, 0 counted reps) never trigger isInclineDetected
        val sparseNoisyFrames = rawInclineOblique.mapIndexed { idx, f ->
            if (idx < 12) {
                f
            } else {
                f.copy(
                    imageLandmarks = f.imageLandmarks.map { it.copy(visibility = 0.1) },
                    worldLandmarks = f.worldLandmarks.map { it.copy(visibility = 0.1) }
                )
            }
        }
        val clsSparse = BenchVariantClassifier.classify(
            frames = sparseNoisyFrames,
            completedReps = emptyList(),
            nearSide = BodySide.RIGHT
        )
        assertFalse("Low-visibility sparse frames must not false-trigger INCLINE_BENCH", clsSparse.isInclineDetected)
        assertEquals(LiftVariant.FLAT_BENCH, clsSparse.detectedVariant)

        // 3. Genuine side-view incline with counted reps keeps hasHighConfidenceTorsoTracking = true
        val rawInclineSide = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(
                liftType = LiftType.BENCH_PRESS,
                variant = LiftVariant.INCLINE_BENCH,
                cameraViewAngle = CameraViewAngle.SIDE,
                repCount = 3
            )
        )
        val locSide = SetLocalizer.localizeAndSegment(rawInclineSide, LiftType.BENCH_PRESS, 175.0)
        val clsSide = BenchVariantClassifier.classify(
            frames = locSide.smoothedFrames,
            completedReps = locSide.stateMachineSnapshot.completedReps,
            nearSide = locSide.nearSide
        )
        assertTrue(clsSide.isInclineDetected)
        assertTrue(clsSide.hasHighConfidenceTorsoTracking)
        assertEquals(
            LiftVariant.INCLINE_BENCH,
            BenchVariantClassifier.reconcileWithModelVariant(clsSide, "INCLINE_BENCH", userPinnedVariant = false)
        )
    }
}
