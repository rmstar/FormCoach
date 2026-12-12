package com.example.formcoach.core

import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.PlateDetectionMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.LifterJointPoints
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.core.pose.PlateCandidateFrameQueue
import com.example.formcoach.core.pose.Point2D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.RawPlateDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PLT-14 / PLT-15 / PLT-17: Pure-Kotlin tests for D-FINE padded-672 coordinate decoding,
 * physical geometry & motion-energy filtering (rejecting stationary rack plates and lifter-sized false boxes),
 * offline all-plate-size calibration via steady standing height, and manual 1-tap plate anchor creation.
 */
class OfflinePlateSelectorTest {

    @Test
    fun `PLT-14 decodeDfineOutputs unmaps aspect-preserving 672 canvas to source normalized coords`() {
        // Portrait 9:16 source -> resized to 378 x 672 inside top-left padded 672 x 672 canvas
        val logits = floatArrayOf(0.0f, -3.0f, 0.5f) // sigmoid: 0.50, 0.047, 0.622
        val predBoxes = floatArrayOf(
            // det 0: cx=0.25*672/672=0.25 -> in 378 content = 168/378 = 0.4444
            0.25f, 0.50f, 0.10f, 0.14f,
            // det 1: low score -> filtered out
            0.50f, 0.50f, 0.10f, 0.10f,
            // det 2: highest score
            0.20f, 0.40f, 0.08f, 0.12f
        )
        val dets = OfflinePlateSelector.decodeDfineOutputs(
            logits = logits,
            predBoxes = predBoxes,
            contentWidthPx = 378,
            contentHeightPx = 672,
            minScore = 0.25
        )
        assertEquals(2, dets.size)
        // Sorted by score descending -> det 2 first
        assertTrue(dets[0].score > dets[1].score)
        assertEquals((0.20 - 0.04) * 672.0 / 378.0, dets[0].left, 1e-4)
        assertEquals((0.20 + 0.04) * 672.0 / 378.0, dets[0].right, 1e-4)
        assertEquals(0.40 - 0.06, dets[0].top, 1e-4)
        assertEquals(0.40 + 0.06, dets[0].bottom, 1e-4)
        assertTrue(OfflinePlateSelector.decodeDfineOutputs(FloatArray(0), FloatArray(0), 378, 672, 0.25).isEmpty())
    }

    @Test
    fun `PLT-14 selectBestMovingPlate rejects stationary rack plates and oversized lifter boxes`() {
        val w = 1080
        val h = 1920
        val rackStoragePlate = RawPlateDetection(0.04, 0.55, 0.18, 0.68, score = 0.72, motionEnergy = 1.8)
        val giantLifterBox = RawPlateDetection(0.45, 0.50, 0.98, 0.86, score = 0.40, motionEnergy = 18.0) // h=0.36 > 0.26
        val farMovingPlate = RawPlateDetection(0.75, 0.46, 0.87, 0.56, score = 0.36, motionEnergy = 26.0)
        val nearMovingPlate = RawPlateDetection(0.32, 0.47, 0.50, 0.61, score = 0.44, motionEnergy = 32.0)

        val picked = OfflinePlateSelector.selectBestMovingPlate(
            candidates = listOf(rackStoragePlate, giantLifterBox, farMovingPlate, nearMovingPlate),
            imageWidthPx = w,
            imageHeightPx = h
        )
        assertNotNull(picked)
        assertEquals(nearMovingPlate, picked!!.detection)
        assertTrue(OfflinePlateSelector.shouldEarlyExit(picked))

        // Stationary-only scene returns null
        assertNull(OfflinePlateSelector.selectBestMovingPlate(listOf(rackStoragePlate, giantLifterBox), w, h))
        assertFalse(OfflinePlateSelector.isValidPlateGeometry(giantLifterBox, w, h))
        assertFalse(OfflinePlateSelector.isValidPlateGeometry(RawPlateDetection(0.1, 0.1, 0.12, 0.25, 0.5, 20.0), w, h)) // thin sliver
    }

    @Test
    fun `PLT-15 buildOfflineAnchorBox calibrates 45cm and small plates from standing height or default`() {
        val det45 = RawPlateDetection(0.30, 0.40, 0.45, 0.55, score = 0.50, motionEnergy = 35.0) // heightFrac = 0.15
        // Steady pose scale: 0.15 / 0.00333 = 45.0 cm -> locks onto exact standard 45 cm plate
        val a45 = OfflinePlateSelector.buildOfflineAnchorBox(
            timestampMs = 5_000L,
            candidate = det45,
            poseScaleNormPerCm = 0.15 / 45.0,
            poseSizeReliable = true
        )
        assertTrue(a45.isStandard45cm)
        assertEquals(45.0, a45.estimatedDiameterCm!!, 1e-6)
        assertEquals("HIGH", a45.diameterConfidence)

        // Small 10 lb metal plate: heightFrac = 0.075 at same camera distance -> implied 22.5 cm -> MEDIUM small plate
        val det10lb = RawPlateDetection(0.30, 0.40, 0.37, 0.475, score = 0.45, motionEnergy = 28.0)
        val a10 = OfflinePlateSelector.buildOfflineAnchorBox(
            timestampMs = 5_000L,
            candidate = det10lb,
            poseScaleNormPerCm = 0.15 / 45.0,
            poseSizeReliable = true
        )
        assertFalse(a10.isStandard45cm)
        assertEquals(22.5, a10.estimatedDiameterCm!!, 0.2)
        assertEquals("MEDIUM", a10.diameterConfidence)

        // Out-of-range implied diameter falls back to LOW (Tier 3 standing height)
        val aLow = OfflinePlateSelector.buildOfflineAnchorBox(
            timestampMs = 5_000L,
            candidate = det45,
            poseScaleNormPerCm = 0.15 / 70.0,
            poseSizeReliable = true
        )
        assertFalse(aLow.isStandard45cm)
        assertEquals("LOW", aLow.diameterConfidence)

        // Occluded lifter (poseSizeReliable = false): uses pltOfflineDefaultPlateDiameterCm (default 45 cm)
        val aOccludedDefault = OfflinePlateSelector.buildOfflineAnchorBox(
            timestampMs = 5_000L,
            candidate = det45,
            poseScaleNormPerCm = null,
            poseSizeReliable = false
        )
        assertTrue(aOccludedDefault.isStandard45cm)
        assertEquals(45.0, aOccludedDefault.estimatedDiameterCm!!, 1e-6)

        // Custom default (23 cm 10 lb metal plates configured in Settings)
        val t10lb = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineDefaultPlateDiameterCm" to 23.0))
        val aOccluded10 = OfflinePlateSelector.buildOfflineAnchorBox(5_000L, det10lb, null, false, t10lb)
        assertFalse(aOccluded10.isStandard45cm)
        assertEquals(23.0, aOccluded10.estimatedDiameterCm!!, 1e-6)
        assertEquals("HIGH", aOccluded10.diameterConfidence)

        // Strict CUE-7 mode (pltOfflineDefaultPlateDiameterCm = 0.0) -> uncalibrated LOW when pose unavailable
        val tStrict = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineDefaultPlateDiameterCm" to 0.0))
        val aStrict = OfflinePlateSelector.buildOfflineAnchorBox(5_000L, det45, null, false, tStrict)
        assertFalse(aStrict.isStandard45cm)
        assertEquals("LOW", aStrict.diameterConfidence)
        assertNull(aStrict.estimatedDiameterCm)
    }

    @Test
    fun `PLT-16 PLT-17 manual 1-tap anchor box and offline thresholds round-trip`() {
        val manual5lb = OfflinePlateSelector.buildManualAnchorBox(
            timestampMs = 6_500L,
            centerXNorm = 0.48,
            centerYNorm = 0.51,
            radiusYNorm = 0.035,
            aspectRatioWOverH = 9.0 / 16.0,
            diameterCm = 20.5
        )
        assertEquals(6_500L, manual5lb.timestampMs)
        assertFalse(manual5lb.isStandard45cm)
        assertEquals(20.5, manual5lb.estimatedDiameterCm!!, 1e-6)
        assertEquals("HIGH", manual5lb.diameterConfidence)
        assertEquals(0.07, manual5lb.heightFrac, 1e-4)

        val manual45 = OfflinePlateSelector.buildManualAnchorBox(
            timestampMs = 6_500L,
            centerXNorm = 0.50,
            centerYNorm = 0.50,
            radiusYNorm = 0.08,
            aspectRatioWOverH = 9.0 / 16.0,
            diameterCm = 45.0
        )
        assertTrue(manual45.isStandard45cm)
        assertEquals(45.0, manual45.estimatedDiameterCm!!, 1e-6)

        assertEquals(PlateDetectionMode.OFFLINE_FIRST, ModelAndAppSettings().plateDetectionMode)
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(0.25, map["pltOfflineMinScore"]!!, 1e-9)
        assertEquals(8.0, map["pltOfflineMinMotionEnergy"]!!, 1e-9)
        assertEquals(0.35, map["pltOfflineEarlyExitScore"]!!, 1e-9)
        assertEquals(20.0, map["pltOfflineEarlyExitMotion"]!!, 1e-9)
        assertEquals(45.0, map["pltOfflineDefaultPlateDiameterCm"]!!, 1e-9)
        val updated = ThresholdConfig.fromMap(
            map + mapOf(
                "pltOfflineMinScore" to 0.30,
                "pltOfflineMinMotionEnergy" to 10.0,
                "pltOfflineEarlyExitScore" to 0.40,
                "pltOfflineEarlyExitMotion" to 22.0,
                "pltOfflineDefaultPlateDiameterCm" to 30.0
            )
        )
        assertEquals(0.30, updated.pltOfflineMinScore, 1e-9)
        assertEquals(10.0, updated.pltOfflineMinMotionEnergy, 1e-9)
        assertEquals(0.40, updated.pltOfflineEarlyExitScore, 1e-9)
        assertEquals(22.0, updated.pltOfflineEarlyExitMotion, 1e-9)
        assertEquals(30.0, updated.pltOfflineDefaultPlateDiameterCm, 1e-9)
    }

    // ---- PLT-14 / PLT-15 / PLT-16: "this box is the lifter", the size limit, and the extra-frame queue ----

    /** The Nov 30 9:07 PM squat frame: the whole squatting lifter (what was tracked) and the real plate beside it. */
    private val lifterBox = RawPlateDetection(left = 0.329, top = 0.565, right = 0.611, bottom = 0.768, score = 0.35, motionEnergy = 30.0)
    private val realPlate = RawPlateDetection(left = 0.621, top = 0.531, right = 0.707, bottom = 0.616, score = 0.30, motionEnergy = 25.0)

    /** Shoulders, hips, knees and ankles of a lifter standing inside [lifterBox]. */
    private val lifterInBox = LifterJointPoints(
        shoulders = listOf(Point2D(0.42, 0.60), Point2D(0.52, 0.60)),
        hips = listOf(Point2D(0.44, 0.66), Point2D(0.50, 0.66)),
        knees = listOf(Point2D(0.42, 0.71), Point2D(0.52, 0.71)),
        ankles = listOf(Point2D(0.43, 0.755), Point2D(0.51, 0.755))
    )

    /** Frame-height fraction per cm on that set: the lifter box works out to about 102 cm, the plate to about 43 cm. */
    private val nov30PoseScale = 0.0019983

    @Test
    fun `PLT-14 a box that holds the lifter's shoulders hips knees and ankles is never chosen`() {
        val frame = listOf(lifterBox, realPlate)

        // Before the fix (and still, when nothing is known about the lifter): the bigger box out-ranks the plate.
        val blind = OfflinePlateSelector.selectMovingPlateInFrame(frame, 378, 672)
        assertEquals(lifterBox, blind.best!!.detection)
        assertEquals(0, blind.droppedAsNotPlate)
        assertEquals(lifterBox, OfflinePlateSelector.selectBestMovingPlate(frame, 378, 672)!!.detection)

        // With the tracked lifter known, the whole-body box is dropped and the plate in the same frame wins.
        val withLifter = OfflinePlateSelector.selectMovingPlateInFrame(frame, 378, 672, lifterJoints = lifterInBox)
        assertEquals(realPlate, withLifter.best!!.detection)
        assertEquals(1, withLifter.droppedAsNotPlate)
        assertFalse(withLifter.emptiedByChecks)
        assertEquals(
            OfflinePlateSelector.REJECTION_LIFTER_BOX,
            OfflinePlateSelector.plateBoxRejection(0.329, 0.565, 0.611, 0.768, lifterInBox, null, false)
        )

        // No tracked lifter at this frame, but the standing size is known: 102 cm is taller than any plate.
        val bySize = OfflinePlateSelector.selectMovingPlateInFrame(
            frame, 378, 672, poseScaleNormPerCm = nov30PoseScale, poseSizeReliable = true
        )
        assertEquals(realPlate, bySize.best!!.detection)
        assertEquals(1, bySize.droppedAsNotPlate)
        assertEquals(
            OfflinePlateSelector.REJECTION_OVERSIZE_BOX,
            OfflinePlateSelector.plateBoxRejection(0.329, 0.565, 0.611, 0.768, null, nov30PoseScale, true)
        )
        // The size limit is a threshold, and it needs a size that can be trusted.
        val lenient = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineMaxPlateHeightCm" to 110.0))
        assertNull(OfflinePlateSelector.plateBoxRejection(0.329, 0.565, 0.611, 0.768, null, nov30PoseScale, true, lenient))
        assertNull(OfflinePlateSelector.plateBoxRejection(0.329, 0.565, 0.611, 0.768, null, nov30PoseScale, false))
        assertNull(OfflinePlateSelector.plateBoxRejection(0.329, 0.565, 0.611, 0.768, null, 0.0001, true))

        // A frame whose only moving box is the lifter is reported as emptied by the checks.
        val onlyLifter = OfflinePlateSelector.selectMovingPlateInFrame(listOf(lifterBox), 378, 672, lifterJoints = lifterInBox)
        assertNull(onlyLifter.best)
        assertTrue(onlyLifter.emptiedByChecks)
        // A frame with nothing moving is empty, but not because of the checks.
        val still = OfflinePlateSelector.selectMovingPlateInFrame(
            listOf(lifterBox.copy(motionEnergy = 1.0)), 378, 672, lifterJoints = lifterInBox
        )
        assertNull(still.best)
        assertFalse(still.emptiedByChecks)
    }

    @Test
    fun `PLT-14 real plates that cover part of the body are kept`() {
        // Close-up squat from the side (Nov 13): the near plate covers shoulders, hips and knees and works out to 84 cm.
        val squatPlate = RawPlateDetection(left = 0.25, top = 0.39, right = 0.56, bottom = 0.60, score = 0.32, motionEnergy = 28.0)
        val squatLifter = LifterJointPoints(
            shoulders = listOf(Point2D(0.45, 0.47)),
            hips = listOf(Point2D(0.50, 0.57)),
            knees = listOf(Point2D(0.40, 0.59)),
            ankles = listOf(Point2D(0.47, 0.72))
        )
        val squatScale = 0.21 / 84.0
        val squat = OfflinePlateSelector.selectMovingPlateInFrame(
            listOf(squatPlate), 378, 672, lifterJoints = squatLifter, poseScaleNormPerCm = squatScale, poseSizeReliable = true
        )
        assertEquals(squatPlate, squat.best!!.detection)
        assertEquals(0, squat.droppedAsNotPlate)

        // Deadlift at the floor: the plate covers hips, knees and ankles; the shoulders are above it.
        val deadliftPlate = RawPlateDetection(left = 0.37, top = 0.37, right = 0.59, bottom = 0.49, score = 0.37, motionEnergy = 33.0)
        val deadliftLifter = LifterJointPoints(
            shoulders = listOf(Point2D(0.45, 0.30)),
            hips = listOf(Point2D(0.40, 0.38)),
            knees = listOf(Point2D(0.47, 0.43)),
            ankles = listOf(Point2D(0.45, 0.485))
        )
        assertFalse(OfflinePlateSelector.isLifterBox(0.37, 0.37, 0.59, 0.49, deadliftLifter))
        assertEquals(
            deadliftPlate,
            OfflinePlateSelector.selectMovingPlateInFrame(listOf(deadliftPlate), 378, 672, lifterJoints = deadliftLifter).best!!.detection
        )

        // A joint group that was not seen cannot be "inside": the check stays silent rather than guess (CUE-7).
        val anklesHidden = lifterInBox.copy(ankles = emptyList())
        assertFalse(anklesHidden.allGroupsSeen)
        assertFalse(OfflinePlateSelector.isLifterBox(0.329, 0.565, 0.611, 0.768, anklesHidden))
        assertFalse(OfflinePlateSelector.isLifterBox(0.329, 0.565, 0.611, 0.768, null))
        // One joint of a pair inside is enough for its group; all four groups inside is the lifter.
        assertTrue(OfflinePlateSelector.isLifterBox(0.329, 0.565, 0.611, 0.768, lifterInBox.copy(knees = listOf(Point2D(0.9, 0.9), Point2D(0.5, 0.71)))))
    }

    private fun poseFrame(
        timestampMs: Long,
        widthPx: Int = 960,
        heightPx: Int = 1280,
        poses: Int = 1,
        joints: Map<LandmarkIndex, Landmark2D> = emptyMap()
    ): PoseFrame = PoseFrame(
        frameIndex = 0,
        timestampMs = timestampMs,
        imageLandmarks = List(33) { i -> joints.entries.firstOrNull { it.key.index == i }?.value ?: Landmark2D(0.5, 0.5, 0.0) },
        worldLandmarks = emptyList(),
        frameWidthPx = widthPx,
        frameHeightPx = heightPx,
        numPosesDetected = poses
    )

    @Test
    fun `PLT-14 lifterJointsAt maps the pose frame into the stored video and honors visibility and time gap`() {
        val joints = mapOf(
            LandmarkIndex.LEFT_SHOULDER to Landmark2D(0.25, 0.40, 0.9),
            LandmarkIndex.RIGHT_SHOULDER to Landmark2D(0.50, 0.40, 0.3), // below the visibility threshold
            LandmarkIndex.LEFT_HIP to Landmark2D(0.50, 0.55, 0.9),
            LandmarkIndex.LEFT_KNEE to Landmark2D(0.75, 0.70, 0.5),
            LandmarkIndex.RIGHT_ANKLE to Landmark2D(0.50, 0.85, 1.0)
        )
        val frames = listOf(
            poseFrame(1_000L, joints = joints),
            poseFrame(1_300L, poses = 0, joints = joints), // nobody tracked: skipped even though it is nearer
            poseFrame(3_000L, widthPx = 720, heightPx = 1280, joints = joints)
        )
        val video = 720.0 / 1280.0

        // 4:3 pose frame beside a 9:16 video: same height, the video is the middle 75% of the width.
        val mapped = OfflinePlateSelector.lifterJointsAt(frames, 1_250L, video)!!
        assertEquals(1, mapped.shoulders.size)
        assertEquals(0.5 + (0.25 - 0.5) * (0.75 / 0.5625), mapped.shoulders[0].x, 1e-9)
        assertEquals(0.40, mapped.shoulders[0].y, 1e-9)
        assertEquals(0.5, mapped.hips.single().x, 1e-9)
        assertEquals(0.5 + 0.25 * (0.75 / 0.5625), mapped.knees.single().x, 1e-9)
        assertEquals(0.85, mapped.ankles.single().y, 1e-9)
        assertTrue(mapped.allGroupsSeen)

        // Pose frame with the video's own shape (a set analysed from its video file): unchanged.
        val same = OfflinePlateSelector.lifterJointsAt(frames, 3_000L, video)!!
        assertEquals(0.25, same.shoulders.single().x, 1e-9)
        assertEquals(0.70, same.knees.single().y, 1e-9)
        // Pose frame narrower than the video: cropped top and bottom instead.
        val wideVideo = OfflinePlateSelector.lifterJointsAt(frames, 3_000L, 1.0)!!
        assertEquals(0.25, wideVideo.shoulders.single().x, 1e-9)
        assertEquals(0.5 + (0.70 - 0.5) * (1.0 / 0.5625), wideVideo.knees.single().y, 1e-9)

        // No tracked lifter within the allowed gap (400 ms by default; a threshold).
        assertNull(OfflinePlateSelector.lifterJointsAt(frames, 1_401L, video))
        val patient = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineLifterPoseMaxGapMs" to 600.0))
        assertNotNull(OfflinePlateSelector.lifterJointsAt(frames, 1_401L, video, patient))
        assertNull(OfflinePlateSelector.lifterJointsAt(emptyList(), 1_000L, video))
        assertNull(OfflinePlateSelector.lifterJointsAt(frames, 1_000L, 0.0))
        // A stricter visibility threshold hides the knee that sits exactly at 0.5.
        val strict = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineLifterJointMinVisibility" to 0.6))
        assertTrue(OfflinePlateSelector.lifterJointsAt(frames, 1_000L, video, strict)!!.knees.isEmpty())
    }

    @Test
    fun `PLT-14 extra frames are tried only when the checks emptied a starting frame`() {
        // Four candidates: only the first three are starting frames. The clip's last usable frame is at 46 167 ms.
        val queue = PlateCandidateFrameQueue(listOf(12_500L, 37_000L, 20_000L, 30_000L), lastUsableTimestampMs = 46_167L)
        assertEquals(12_500L, queue.next())
        queue.retryLater(12_500L) // the checks emptied it: look 0.5 s and 1.0 s later, next
        assertEquals(13_000L, queue.next())
        queue.retryLater(13_000L) // a retry frame never triggers further retries
        assertEquals(13_500L, queue.next())
        assertEquals(37_000L, queue.next())
        queue.retryLater(37_000L)
        assertEquals(37_500L, queue.next())
        assertEquals(38_000L, queue.next())
        assertEquals(20_000L, queue.next())
        queue.retryLater(20_000L) // the budget of 4 extra frames is used up
        assertNull(queue.next())
        assertEquals(7, queue.framesLookedAt)

        // Never past the end of the clip, and never a frame that is already queued.
        val nearEnd = PlateCandidateFrameQueue(listOf(45_900L, 10_000L, 10_500L), lastUsableTimestampMs = 46_167L)
        assertEquals(45_900L, nearEnd.next())
        nearEnd.retryLater(45_900L)
        assertEquals(10_000L, nearEnd.next())
        nearEnd.retryLater(10_000L) // 10 500 is already a candidate; only 11 000 is added
        assertEquals(11_000L, nearEnd.next())
        assertEquals(10_500L, nearEnd.next())
        assertNull(nearEnd.next())

        // Without a retry request nothing is added; with the budget at 0 nothing is ever added.
        val plain = PlateCandidateFrameQueue(listOf(1_000L, 2_000L), lastUsableTimestampMs = 60_000L)
        assertEquals(1_000L, plain.next())
        assertEquals(2_000L, plain.next())
        assertNull(plain.next())
        val noRetries = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineMaxExtraFrames" to 0.0))
        val off = PlateCandidateFrameQueue(listOf(1_000L), lastUsableTimestampMs = 60_000L, thresholds = noRetries)
        assertEquals(1_000L, off.next())
        off.retryLater(1_000L)
        assertNull(off.next())
        // The step is a threshold too.
        val wideStep = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltOfflineRetryStepMs" to 800.0))
        val wide = PlateCandidateFrameQueue(listOf(1_000L), lastUsableTimestampMs = 60_000L, thresholds = wideStep)
        assertEquals(1_000L, wide.next())
        wide.retryLater(1_000L)
        assertEquals(1_800L, wide.next())
        assertEquals(2_600L, wide.next())
        assertNull(PlateCandidateFrameQueue(emptyList(), lastUsableTimestampMs = 60_000L).next())
    }

    @Test
    fun `PLT-15 PLT-16 a saved automatic pick that is the lifter is rejected and a hand-made pick is kept`() {
        fun anchor(label: String) = PlateAnchorBox(
            timestampMs = 37_000L, left = 0.329, top = 0.565, right = 0.611, bottom = 0.768,
            isStandard45cm = false, label = label, estimatedDiameterCm = null, diameterConfidence = "LOW"
        )
        val saved = anchor("on-device plate (standing height)")
        assertFalse(OfflinePlateSelector.isManualAnchor(saved))
        assertEquals(
            OfflinePlateSelector.REJECTION_LIFTER_BOX,
            OfflinePlateSelector.automaticAnchorRejection(saved, lifterInBox, nov30PoseScale, true)
        )
        assertEquals(
            OfflinePlateSelector.REJECTION_OVERSIZE_BOX,
            OfflinePlateSelector.automaticAnchorRejection(saved, null, nov30PoseScale, true)
        )
        // Nothing known about the lifter: the saved pick stands, as before.
        assertNull(OfflinePlateSelector.automaticAnchorRejection(saved, null, null, false))

        // The lifter's own pick is never second-guessed, whatever it contains.
        val manual = OfflinePlateSelector.buildManualAnchorBox(
            timestampMs = 37_000L, centerXNorm = 0.47, centerYNorm = 0.66, radiusYNorm = 0.10,
            aspectRatioWOverH = 0.5625, diameterCm = 45.0
        )
        assertTrue(OfflinePlateSelector.isManualAnchor(manual))
        assertTrue(OfflinePlateSelector.isManualAnchor(anchor("manual 45cm plate")))
        assertNull(OfflinePlateSelector.automaticAnchorRejection(anchor("manual 45cm plate"), lifterInBox, nov30PoseScale, true))
    }

    @Test
    fun `PLT-14 the new plate-search thresholds are named, default as documented and round-trip`() {
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(95.0, map["pltOfflineMaxPlateHeightCm"]!!, 1e-9)
        assertEquals(0.5, map["pltOfflineLifterJointMinVisibility"]!!, 1e-9)
        assertEquals(400.0, map["pltOfflineLifterPoseMaxGapMs"]!!, 1e-9)
        assertEquals(500.0, map["pltOfflineRetryStepMs"]!!, 1e-9)
        assertEquals(4.0, map["pltOfflineMaxExtraFrames"]!!, 1e-9)
        val updated = ThresholdConfig.fromMap(
            map + mapOf(
                "pltOfflineMaxPlateHeightCm" to 100.0,
                "pltOfflineLifterJointMinVisibility" to 0.6,
                "pltOfflineLifterPoseMaxGapMs" to 300.0,
                "pltOfflineRetryStepMs" to 400.0,
                "pltOfflineMaxExtraFrames" to 2.0
            )
        )
        assertEquals(100.0, updated.pltOfflineMaxPlateHeightCm, 1e-9)
        assertEquals(0.6, updated.pltOfflineLifterJointMinVisibility, 1e-9)
        assertEquals(300.0, updated.pltOfflineLifterPoseMaxGapMs, 1e-9)
        assertEquals(400.0, updated.pltOfflineRetryStepMs, 1e-9)
        assertEquals(2.0, updated.pltOfflineMaxExtraFrames, 1e-9)
        // Every one of them is listed in Settings -> Advanced -> Thresholds under Plate Tracking.
        val listed = ThresholdConfig.DESCRIPTORS.filter { it.section == "Plate Tracking" }.map { it.key }
        assertTrue(
            listed.containsAll(
                listOf(
                    "pltOfflineMaxPlateHeightCm", "pltOfflineLifterJointMinVisibility", "pltOfflineLifterPoseMaxGapMs",
                    "pltOfflineRetryStepMs", "pltOfflineMaxExtraFrames", "pltWaveMinRepDurationMs", "pltWaveMaxRepDurationMs"
                )
            )
        )
    }
}
