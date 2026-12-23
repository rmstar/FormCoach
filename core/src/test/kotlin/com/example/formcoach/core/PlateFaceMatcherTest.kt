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
}
