package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.Anthropometry
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.ExponentialAngleSmoother
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.NearSideSelector
import com.example.formcoach.core.pose.OneEuroFilter1D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.SideLandmarkIndices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryAndSmoothingTest {

    @Test
    fun `Appendix A angles and world vs image fallback work accurately`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            anthropometry = Anthropometry.AVERAGE,
            repCount = 1
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val setupFrame = frames.first()
        val lockoutFrame = frames.first { it.timestampMs >= 2300L }

        val hipWorld = Geometry.hipAngle(lockoutFrame, BodySide.LEFT)
        assertNotNull(hipWorld)
        assertFalse(hipWorld!!.usedImageFallback)
        assertTrue("Expected lockout hip angle > 165, got ${hipWorld.degrees}", hipWorld.degrees >= 165.0)

        val kneeWorld = Geometry.kneeAngle(lockoutFrame, BodySide.LEFT)
        assertNotNull(kneeWorld)
        assertTrue(kneeWorld!!.degrees >= 165.0)

        val elbowWorld = Geometry.elbowAngle(setupFrame, BodySide.LEFT)
        assertNotNull(elbowWorld)
        assertTrue(elbowWorld!!.degrees >= 165.0)

        val backSetup = Geometry.backAngle(setupFrame, BodySide.LEFT)
        assertNotNull(backSetup)
        assertEquals(32.0, backSetup!!.degrees, 5.0)

        val trunkInc = Geometry.trunkInclination(setupFrame, BodySide.LEFT)
        assertNotNull(trunkInc)
        assertTrue(trunkInc!!.degrees > 30.0)

        val shin = Geometry.shinAngle(setupFrame, BodySide.LEFT)
        assertNotNull(shin)
        assertTrue(shin!!.degrees in 0.0..35.0)

        val forearm = Geometry.forearmVerticality(setupFrame, BodySide.LEFT)
        assertNotNull(forearm)
        assertTrue(forearm!!.degrees in 0.0..45.0)

        val wristExt = Geometry.wristExtension(setupFrame, BodySide.LEFT)
        assertNotNull(wristExt)
        assertTrue(wristExt!!.degrees in 0.0..45.0)

        // Force 3D world landmarks to low visibility so 2D image fallback is exercised
        val imageOnlyFrame = lockoutFrame.copy(
            worldLandmarks = lockoutFrame.worldLandmarks.map { it.copy(visibility = 0.1) }
        )
        val hipFallback = Geometry.hipAngle(imageOnlyFrame, BodySide.LEFT)
        assertNotNull(hipFallback)
        assertTrue(hipFallback!!.usedImageFallback)
        assertEquals(hipWorld.degrees, hipFallback.degrees, 3.0)

        val backFallback = Geometry.backAngle(imageOnlyFrame, BodySide.LEFT)
        assertNotNull(backFallback)
        assertTrue(backFallback!!.usedImageFallback)

        val shinFallback = Geometry.shinAngle(imageOnlyFrame, BodySide.LEFT)
        assertNotNull(shinFallback)
        assertTrue(shinFallback!!.usedImageFallback)

        val forearmFallback = Geometry.forearmVerticality(imageOnlyFrame, BodySide.LEFT)
        assertNotNull(forearmFallback)
        assertTrue(forearmFallback!!.usedImageFallback)

        // Force both 2D and 3D low visibility -> returns null (POSE-5 visibility gating)
        val occludedFrame = lockoutFrame.copy(
            imageLandmarks = lockoutFrame.imageLandmarks.map { it.copy(visibility = 0.2) },
            worldLandmarks = lockoutFrame.worldLandmarks.map { it.copy(visibility = 0.2) }
        )
        assertNull(Geometry.hipAngle(occludedFrame, BodySide.LEFT))
        assertNull(Geometry.backAngle(occludedFrame, BodySide.LEFT))
        assertNull(Geometry.shinAngle(occludedFrame, BodySide.LEFT))
        assertNull(Geometry.forearmVerticality(occludedFrame, BodySide.LEFT))
        assertNull(Geometry.barProxy(occludedFrame, BodySide.LEFT))
    }

    @Test
    fun `barProxy, midfoot fallback, offsets, rise ratio, velocity, ROM, depth, and scale`() {
        val spec = SyntheticSetSpec(
            liftType = LiftType.BACK_SQUAT,
            anthropometry = Anthropometry.AVERAGE,
            repCount = 1
        )
        val frames = SyntheticLiftGenerator.generateRawFrames(spec)
        val f0 = frames.first()

        // Near wrist only vs far wrist fallback
        val nearOnlyLms = f0.imageLandmarks.toMutableList()
        nearOnlyLms[LandmarkIndex.RIGHT_WRIST.index] = Landmark2D(0.5, 0.5, 0.1)
        val nearOnlyBar = Geometry.barProxy(f0.copy(imageLandmarks = nearOnlyLms), BodySide.LEFT)
        assertNotNull(nearOnlyBar)
        assertFalse(nearOnlyBar!!.usedFallback)

        val farOnlyLms = f0.imageLandmarks.toMutableList()
        farOnlyLms[LandmarkIndex.LEFT_WRIST.index] = Landmark2D(0.5, 0.5, 0.1)
        val farOnlyBar = Geometry.barProxy(f0.copy(imageLandmarks = farOnlyLms), BodySide.LEFT)
        assertNotNull(farOnlyBar)
        assertTrue(farOnlyBar!!.usedFallback)

        // Midfoot normal vs ankle fallback (POSE-7)
        val mfNormal = Geometry.midfoot(f0, BodySide.LEFT, 3.5, 175.0)
        assertNotNull(mfNormal)
        assertFalse(mfNormal!!.usedFallback)

        val noFootLms = f0.imageLandmarks.toMutableList()
        noFootLms[LandmarkIndex.LEFT_HEEL.index] = Landmark2D(0.0, 0.0, 0.1)
        noFootLms[LandmarkIndex.LEFT_FOOT_INDEX.index] = Landmark2D(0.0, 0.0, 0.1)
        val mfFallback = Geometry.midfoot(f0.copy(imageLandmarks = noFootLms), BodySide.LEFT, 3.5, 175.0)
        assertNotNull(mfFallback)
        assertTrue(mfFallback!!.usedFallback)

        noFootLms[LandmarkIndex.LEFT_ANKLE.index] = Landmark2D(0.0, 0.0, 0.1)
        assertNull(Geometry.midfoot(f0.copy(imageLandmarks = noFootLms), BodySide.LEFT, 3.5, 175.0))

        // Offsets and ROM
        val barOffset = Geometry.barToMidfootOffsetCm(f0, BodySide.LEFT, 3.5, 175.0)
        assertNotNull(barOffset)
        assertEquals(0.0, barOffset!!, 3.0)

        val shOffset = Geometry.shoulderToBarOffsetCm(f0, BodySide.LEFT, 3.5)
        assertNotNull(shOffset)
        assertEquals(0.0, shOffset!!, 2.0)

        // Squat depth and ROM
        val bottomFrame = frames.minByOrNull {
            val h = it.imageLandmark(LandmarkIndex.LEFT_HIP)
            -h.y // maximum y = lowest hip
        }!!
        val depthCm = Geometry.squatHipBelowKneeCm(bottomFrame, BodySide.LEFT, 3.5)
        assertNotNull(depthCm)
        assertTrue("Expected hip below knee (> 2 cm), got $depthCm", depthCm!! >= 2.0)

        val rom = Geometry.romCm(bottomFrame, f0, BodySide.LEFT, 3.5)
        assertNotNull(rom)
        assertTrue(rom!! > 25.0)

        val scale = Geometry.standingScalePxPerCm(frames.take(15), 175.0)
        assertNotNull(scale)
        assertTrue(scale!! in 2.5..4.5)

        val vels = Geometry.centralDifferenceVelocitiesMpS(frames, BodySide.LEFT, 3.5)
        assertEquals(frames.size, vels.size)
        assertTrue(vels.max() > 0.15)
    }

    @Test
    fun `OneEuroFilter, ExponentialAngleSmoother, PoseFrameSmoother 5-frame hold and NearSideSelector`() {
        val filter = OneEuroFilter1D(minCutoff = 1.0, beta = 0.007)
        val v0 = filter.filter(10.0, 0.0)
        val v1 = filter.filter(12.0, 0.033)
        assertEquals(10.0, v0, 1e-6)
        assertTrue(v1 in 10.0..12.0)
        filter.reset()
        assertEquals(5.0, filter.filter(5.0, 1.0), 1e-6)

        val angleSmoother = ExponentialAngleSmoother(alpha = 0.5)
        assertNull(angleSmoother.update(null))
        assertEquals(100.0, angleSmoother.update(100.0)!!, 1e-6)
        assertEquals(110.0, angleSmoother.update(120.0)!!, 1e-6)
        angleSmoother.reset()
        assertNull(angleSmoother.update(null))

        val spec = SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 1, nearSide = BodySide.RIGHT)
        val raw = SyntheticLiftGenerator.generateRawFrames(spec).take(12).toMutableList()
        assertEquals(BodySide.RIGHT, NearSideSelector.selectNearSide(raw))

        // Inject 7 frames of low visibility starting at index 2
        for (i in 2..8) {
            raw[i] = raw[i].copy(
                imageLandmarks = raw[i].imageLandmarks.map { it.copy(visibility = 0.1) },
                worldLandmarks = raw[i].worldLandmarks.map { it.copy(visibility = 0.1) }
            )
        }
        val smoother = PoseFrameSmoother(ThresholdConfig.DEFAULTS)
        val smoothed = raw.map { smoother.smooth(it) }

        // Frames 2..6 (5 consecutive frames) hold last valid value (POSE-3)
        for (i in 2..6) {
            assertTrue(smoothed[i].imageLandmark(LandmarkIndex.RIGHT_HIP).visibility >= 0.6)
        }
        // Frame 7 (6th consecutive dropout frame) is marked unavailable (visibility = 0.0)
        assertEquals(0.0, smoothed[7].imageLandmark(LandmarkIndex.RIGHT_HIP).visibility, 1e-6)
        smoother.reset()
    }

    @Test
    fun `FramingEvaluator validates FRM-1 through FRM-6 across lifts and flags bad framing`() {
        for (lift in LiftType.entries) {
            val viewAngle = if (lift == LiftType.BENCH_PRESS) CameraViewAngle.OBLIQUE else CameraViewAngle.SIDE
            val spec = if (lift == LiftType.OVERHEAD_PRESS) {
                // FRM-6 (M_FRM2): realistic portrait phone frame leaving overhead headroom for 45 cm plates at lockout.
                SyntheticSetSpec(liftType = lift, cameraViewAngle = viewAngle, repCount = 1, frameWidthPx = 720, frameHeightPx = 1280, scalePxPerCm = 4.3)
            } else {
                SyntheticSetSpec(liftType = lift, cameraViewAngle = viewAngle, repCount = 1)
            }
            val frame = SyntheticLiftGenerator.generateRawFrames(spec).first()
            val status = FramingEvaluator.evaluate(frame, lift, BodySide.LEFT)
            assertTrue("Expected green framing for $lift ($viewAngle), got $status", status.allPassed)
            assertEquals(FramingOverallState.GREEN, status.overallState)
            assertTrue(FramingEvaluator.liftCameraGuidance(lift).isNotBlank())
        }

        val baseFrame = SyntheticLiftGenerator.generateRawFrames(
            SyntheticSetSpec(liftType = LiftType.DEADLIFT, repCount = 1)
        ).first()

        // 45-degree angle -> shoulders wide apart horizontally -> sideViewDetected = false -> AMBER
        val obliqueLms = baseFrame.imageLandmarks.toMutableList()
        obliqueLms[LandmarkIndex.LEFT_SHOULDER.index] = Landmark2D(0.35, 0.35, 0.95)
        obliqueLms[LandmarkIndex.RIGHT_SHOULDER.index] = Landmark2D(0.65, 0.35, 0.95)
        val obliqueStatus = FramingEvaluator.evaluate(baseFrame.copy(imageLandmarks = obliqueLms), LiftType.DEADLIFT)
        assertFalse(obliqueStatus.sideViewDetected)
        assertEquals(FramingOverallState.AMBER, obliqueStatus.overallState)

        // Backlight -> lightingOk = false -> AMBER
        val darkStatus = FramingEvaluator.evaluate(
            baseFrame.copy(personBoxLuminance = 25.0, backgroundLuminance = 200.0),
            LiftType.DEADLIFT
        )
        assertFalse(darkStatus.lightingOk)
        assertEquals(FramingOverallState.AMBER, darkStatus.overallState)

        // Person out of frame -> fullBodyVisible = false -> RED
        val outOfFrameStatus = FramingEvaluator.evaluate(
            baseFrame.copy(numPosesDetected = 0),
            LiftType.DEADLIFT
        )
        assertFalse(outOfFrameStatus.fullBodyVisible)
        assertEquals(FramingOverallState.RED, outOfFrameStatus.overallState)

        // Verify SideLandmarkIndices helpers and LandmarkIndex connections
        assertTrue(LandmarkIndex.SKELETON_CONNECTIONS.isNotEmpty())
        for (side in BodySide.entries) {
            assertNotNull(SideLandmarkIndices.shoulder(side))
            assertNotNull(SideLandmarkIndices.elbow(side))
            assertNotNull(SideLandmarkIndices.wrist(side))
            assertNotNull(SideLandmarkIndices.indexFinger(side))
            assertNotNull(SideLandmarkIndices.hip(side))
            assertNotNull(SideLandmarkIndices.knee(side))
            assertNotNull(SideLandmarkIndices.ankle(side))
            assertNotNull(SideLandmarkIndices.heel(side))
            assertNotNull(SideLandmarkIndices.footIndex(side))
        }
        assertNotNull(baseFrame.pixelPoint(LandmarkIndex.NOSE))
        for (lift in LiftType.entries) {
            val guide = FramingEvaluator.cameraSetupGuideFor(lift)
            assertTrue(guide.optimalAngleBadge.isNotBlank())
            assertTrue(guide.quickBannerTip.isNotBlank())
            assertTrue(guide.poseAccuracyReason.isNotBlank())
            assertTrue(guide.avoidTip.isNotBlank())
            assertTrue(guide.recommendedAngleDegRange.second > guide.recommendedAngleDegRange.first)
        }
    }
}
