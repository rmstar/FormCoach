package com.example.formcoach.core

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.pose.BarbellPlateTracker
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.core.pose.PlateFaceMatcher
import com.example.formcoach.core.pose.RawPlateDetection
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateFaceMatcherTest {
    private val th = ThresholdConfig.DEFAULTS
    private val box = RawPlateDetection(0.4, 0.4, 0.6, 0.6, 0.8, 23.0)
    private val side = 320
    private fun disc(shift: Int, marked: Boolean = true, hub: Boolean = true,
                     color: Int = 0x1663cc, diameter: Double = 64.0) = IntArray(side * side) { i ->
        val x = (i % side + 0.5 - side / 2) / diameter
        val y = (i / side + 0.5 - side / 2 - shift) / diameter
        val r = hypot(x, y)
        when {
            r > 0.48 || (hub && r < 0.13) -> 0x393939
            marked && r in 0.30..0.38 && cos(11 * atan2(y, x)) > 0 -> 0xeaeaea
            else -> color
        }
    }

    private fun matches(current: IntArray, next: IntArray, settings: ThresholdConfig = th) =
        PlateFaceMatcher.matchesMovingFace(box, side, side, current, listOf(next), settings)

    @Test fun `PLT-15 require hub markings and a displaced match not color alone`() {
        val first = disc(0)
        assertTrue(matches(first, disc(24)))
        assertTrue(matches(first, disc(-32)))
        assertFalse(matches(first, first))
        assertFalse(matches(first, IntArray(side * side)))
        assertFalse(matches(first, disc(24, marked = false)))
        assertFalse(matches(disc(0, marked = false), disc(24)))
        assertFalse(matches(disc(0, hub = false), disc(24, hub = false)))
        assertFalse(matches(disc(0, color = 0x282957), disc(24, color = 0x282957)))
        assertFalse(matches(disc(0, diameter = 30.0), disc(24, diameter = 30.0)))
        assertFalse(PlateFaceMatcher.matchesMovingFace(box.copy(top = 0.0, bottom = 0.2), side, side,
            first, listOf(disc(24)), th))
        assertFalse(matches(first, disc(24), th.withOverride("pltFaceDiameterCm", 0.0)))
        assertFalse(matches(first, disc(24), th.withOverride("pltFaceMinMotionRatio", 2.0)))
    }

    @Test fun `PLT-13 PLT-15 image calibration outranks body size and survives storage without touching other picks`() {
        val base = OfflinePlateSelector.buildOfflineAnchorBox(12345L, box, 0.005, true, th)
        assertTrue(base.isStandard45cm)
        val pick = PlateFaceMatcher.applyCalibration(base, th)
        val saved = PlateAnchorContract.decode(PlateAnchorContract.encode(pick))!!
        assertEquals(pick, OfflinePlateSelector.withCurrentRuler(saved, 0.005, true, th))
        assertEquals(12345L, saved.timestampMs)
        assertFalse(saved.isStandard45cm)
        assertEquals(20.5, saved.estimatedDiameterCm!!, 0.0)
        val scale = BarbellPlateTracker.resolveScalePxPerCm(41, saved, 1.0, true, th)!!
        assertEquals(2.0, scale.scalePxPerCm, 1e-9)
        assertEquals(base, OfflinePlateSelector.withCurrentRuler(saved, 0.005, true,
            th.withOverride("pltFaceDiameterCm", 0.0)))
        for (label in listOf("manual 45cm plate", "cloud locator")) {
            val other = base.copy(label = label)
            assertEquals(other, PlateFaceMatcher.applyCalibration(other, th))
        }
        val descriptors = ThresholdConfig.DESCRIPTORS.filter { it.key.startsWith("pltFace") }
        assertEquals(8, descriptors.size)
        for (d in descriptors) {
            assertEquals("Plate Tracking", d.section)
            assertEquals(0.2, th.withOverride(d.key, 0.2).toMap().getValue(d.key), 0.0)
        }
    }

    private fun ellipseDisc(
        shiftY: Int,
        rx: Double,
        ry: Double,
        cxOffset: Double = 0.0,
        cyOffset: Double = 0.0,
        color: Int = 0x1663cc,
        marked: Boolean = true,
        hub: Boolean = true
    ) = IntArray(side * side) { i ->
        val x = (i % side + 0.5 - (side / 2.0 + cxOffset)) / (2.0 * rx)
        val y = (i / side + 0.5 - (side / 2.0 + cyOffset + shiftY)) / (2.0 * ry)
        val r = hypot(x, y)
        when {
            r > 0.48 || (hub && r < 0.13) -> 0x393939
            marked && r in 0.30..0.38 && cos(11 * atan2(y, x)) > 0 -> 0xeaeaea
            else -> color
        }
    }

    @Test fun `PLT-23 oblique ellipse matching, sleeve box refinement, and green Kensui 2_5 lb`() {
        // 1. Oblique 36 px tall blue Kensui 5 lb (aspect 0.55) inside a 42 px tall box
        val obliqueBox = RawPlateDetection(0.45, 0.44, 0.55, 0.56, 0.30, 30.0)
        val f0 = ellipseDisc(0, rx = 10.5, ry = 19.0)
        val f1 = ellipseDisc(28, rx = 10.5, ry = 19.0)
        val match = PlateFaceMatcher.identifyMovingFace(obliqueBox, side, side, f0, listOf(f1), th)
        assertEquals(PlateFaceMatcher.LABEL, match?.label)
        assertEquals(20.5, match?.diameterCm ?: 0.0, 0.0)
        assertEquals(null, match?.refinedBox)
        // Stationary ellipse rejected, including when a second larger matching disc appears nearby in the neighbor frame
        assertEquals(null, PlateFaceMatcher.identifyMovingFace(obliqueBox, side, side, f0, listOf(f0), th))
        val fWithSecond = ellipseDisc(48, rx = 12.0, ry = 21.0).also { arr ->
            for (k in arr.indices) if (f0[k] != 0x393939) arr[k] = f0[k]
        }
        assertEquals(null, PlateFaceMatcher.identifyMovingFace(obliqueBox, side, side, f0, listOf(fWithSecond), th))
        // Switch off disables oblique matching
        assertEquals(
            null,
            PlateFaceMatcher.identifyMovingFace(
                obliqueBox, side, side, f0, listOf(f1), th.withOverride("pltOfflineFaceEllipseEnabled", 0.0)
            )
        )

        // 2. Oversized sleeve-padded box (76 px box holding 54 px disc, ratio 0.71 < 0.85) returns refinedBox
        val paddedBox = RawPlateDetection(0.36, 0.38, 0.62, 0.62, 0.26, 29.0)
        val p0 = ellipseDisc(0, rx = 27.0, ry = 27.0, cxOffset = 6.0, cyOffset = 4.0)
        val p1 = ellipseDisc(36, rx = 27.0, ry = 27.0, cxOffset = 6.0, cyOffset = 4.0)
        val paddedMatch = PlateFaceMatcher.identifyMovingFace(paddedBox, side, side, p0, listOf(p1), th)!!
        assertNotNullRefined(paddedMatch.refinedBox)
        val base = OfflinePlateSelector.buildOfflineAnchorBox(1000L, paddedBox, 0.002, true, th)
        val applied = PlateFaceMatcher.applyMatch(base, paddedMatch, th)
        assertEquals(20.5, applied.estimatedDiameterCm!!, 0.0)
        assertTrue(applied.heightFrac < paddedBox.heightFrac)
        // Manual anchor untouched by applyMatch
        val manual = base.copy(label = "manual 45cm plate")
        assertEquals(manual, PlateFaceMatcher.applyMatch(manual, paddedMatch, th))

        // 3. Bright green Kensui 2.5 lb (17.0 cm) matches; dark teal Fringe 25 lb green is rejected
        val g0 = disc(0, color = 0x1ea844)
        val g1 = disc(26, color = 0x1ea844)
        val gMatch = PlateFaceMatcher.identifyMovingFace(box, side, side, g0, listOf(g1), th)
        assertEquals(PlateFaceMatcher.LABEL_KENSUI_2_5, gMatch?.label)
        assertEquals(17.0, gMatch?.diameterCm ?: 0.0, 0.0)
        val gSaved = PlateFaceMatcher.applyMatch(base, gMatch!!, th)
        assertEquals(17.0, OfflinePlateSelector.withCurrentRuler(gSaved, 0.005, true, th).estimatedDiameterCm!!, 0.0)
        assertEquals(
            null,
            PlateFaceMatcher.configuredDiameterForLabel(
                PlateFaceMatcher.LABEL_KENSUI_2_5,
                th.withOverride("pltOfflineKensui25DiameterCm", 0.0)
            )
        )
        assertEquals(
            null,
            PlateFaceMatcher.identifyMovingFace(
                box, side, side, g0, listOf(g1), th.withOverride("pltOfflineKensui25DiameterCm", 0.0)
            )
        )
        // Dark teal Fringe 25 lb green (g-b small) rejected
        assertEquals(
            null,
            PlateFaceMatcher.identifyMovingFace(box, side, side, disc(0, color = 0x49a278), listOf(disc(26, color = 0x49a278)), th)
        )
    }

    private fun assertNotNullRefined(b: RawPlateDetection?) {
        assertTrue("Expected refined tight bounding box for oversized sleeve-padded detection", b != null)
    }

    @Test fun `PLT-14 PLT-23 width cap, visual-only rescue candidates, catalog, and Settings round-trip`() {
        val w36 = RawPlateDetection(0.32, 0.20, 0.68, 0.40, 0.42, 35.0)
        val w39 = RawPlateDetection(0.30, 0.20, 0.69, 0.40, 0.26, 25.0)
        assertTrue(OfflinePlateSelector.isValidPlateGeometry(w36, 378, 672, th))
        assertFalse(OfflinePlateSelector.isValidPlateGeometry(w39, 378, 672, th))
        assertFalse(OfflinePlateSelector.isValidPlateGeometry(w36, 378, 672, th.withOverride("pltOfflineMaxBoxWidthFrac", 0.0)))
        assertFalse(OfflinePlateSelector.isValidPlateGeometry(w36, 378, 672, th.withOverride("pltOfflineMaxBoxWidthFrac", 0.34)))

        val rescueOk = RawPlateDetection(0.40, 0.30, 0.56, 0.39, 0.21, 7.0)
        val tooLowScore = rescueOk.copy(score = 0.14)
        val tooStill = rescueOk.copy(motionEnergy = 4.0)
        val innerChange = RawPlateDetection(0.46, 0.33, 0.52, 0.374, 0.22, 30.0)
        val outerBumper = RawPlateDetection(0.40, 0.30, 0.60, 0.416, 0.30, 30.0)
        val sleeveBox = RawPlateDetection(0.32, 0.23, 0.55, 0.353, 0.26, 29.0)
        assertEquals(
            listOf(rescueOk),
            OfflinePlateSelector.selectFaceRescueCandidates(listOf(rescueOk, tooLowScore, tooStill), 378, 672, th)
        )
        assertTrue(
            OfflinePlateSelector.selectFaceRescueCandidates(listOf(innerChange), 378, 672, th, primaryBox = outerBumper).isEmpty()
        )
        assertEquals(
            listOf(rescueOk),
            OfflinePlateSelector.selectFaceRescueCandidates(listOf(rescueOk), 378, 672, th, primaryBox = sleeveBox)
        )
        assertTrue(
            OfflinePlateSelector.selectFaceRescueCandidates(
                listOf(rescueOk), 378, 672, th.withOverride("pltOfflineFaceRescueMinScore", 0.0)
            ).isEmpty()
        )

        // 30..44.9 cm range enabled (e.g. TKO 25 lb = 31.8 cm), 0 and 45 rejected
        assertTrue(PlateFaceMatcher.enabled(th.withOverride("pltFaceDiameterCm", 31.8)))
        assertFalse(PlateFaceMatcher.enabled(th.withOverride("pltFaceDiameterCm", 45.0)))

        // Full 20-plate owner catalog
        assertEquals(20, PlateFaceMatcher.KNOWN_CATALOG.size)
        assertEquals(10, PlateFaceMatcher.KNOWN_CATALOG.count { it.diameterCm == 45.0 })
        assertEquals(2, PlateFaceMatcher.KNOWN_CATALOG.count { it.isVisuallyIdentified })
        assertEquals(8, PlateFaceMatcher.KNOWN_CATALOG.count { !it.isVisuallyIdentified && it.diameterCm < 45.0 })
        assertTrue(PlateFaceMatcher.KNOWN_CATALOG.filter { !it.isVisuallyIdentified && it.diameterCm < 45.0 }.all { !it.abstainReason.isNullOrBlank() })

        val newKeys = listOf(
            "pltOfflineMaxBoxWidthFrac",
            "pltOfflineFaceRescueMinScore",
            "pltOfflineFaceRescueMinMotion",
            "pltOfflineFaceEllipseEnabled",
            "pltOfflineKensui25DiameterCm"
        )
        for (k in newKeys) {
            val d = ThresholdConfig.DESCRIPTORS.first { it.key == k }
            assertEquals("Plate Tracking", d.section)
            assertEquals(12.5, th.withOverride(k, 12.5).toMap().getValue(k), 0.0)
        }
    }
}
