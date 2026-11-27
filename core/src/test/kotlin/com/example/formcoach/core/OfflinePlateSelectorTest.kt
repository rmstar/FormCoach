package com.example.formcoach.core

import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.PlateDetectionMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.OfflinePlateSelector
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
}
