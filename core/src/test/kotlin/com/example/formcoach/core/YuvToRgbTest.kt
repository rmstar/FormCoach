package com.example.formcoach.core

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.YuvColorFormat
import com.example.formcoach.core.pose.YuvMatrix
import com.example.formcoach.core.pose.YuvRange
import com.example.formcoach.core.pose.YuvToRgb
import com.example.formcoach.core.pose.YuvUprightPlan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PLT-20: the plate tracker reads a video's frames by the colour range and matrix the video declares.
 */
class YuvToRgbTest {

    private val full709 = YuvColorFormat(YuvRange.FULL, YuvMatrix.BT709)

    private fun rgb(packed: Int) = Triple((packed shr 16) and 0xFF, (packed shr 8) and 0xFF, packed and 0xFF)

    /** The plate tracker's conversion until M_CNT1, as it stood in `yuvImageToUprightRgb`. */
    private fun beforeMCnt1(y: Int, u: Int, v: Int): Triple<Int, Int, Int> {
        val yVal = y - 16
        val uVal = u - 128
        val vVal = v - 128
        val y298 = 298 * (if (yVal < 0) 0 else yVal)
        return Triple(
            ((y298 + 409 * vVal + 128) shr 8).coerceIn(0, 255),
            ((y298 - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255),
            ((y298 + 516 * uVal + 128) shr 8).coerceIn(0, 255)
        )
    }

    private fun coefficients(c: YuvToRgb) =
        listOf(c.lumaOffset, c.lumaScale256, c.redFromV256, c.greenFromU256, c.greenFromV256, c.blueFromU256)

    @Test
    fun `PLT-20 a video that declares nothing is read exactly as before`() {
        val undeclared = YuvToRgb(YuvColorFormat.UNDECLARED)
        assertEquals(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT601), YuvColorFormat.UNDECLARED)
        assertEquals(listOf(16, 298, 409, -100, -208, 516), coefficients(undeclared))
        var compared = 0
        for (y in 0..255 step 5) for (u in 0..255 step 15) for (v in 0..255 step 15) {
            assertEquals("y=$y u=$u v=$v", beforeMCnt1(y, u, v), rgb(undeclared.toRgb(y, u, v)))
            compared++
        }
        // the ends of every axis are among them
        assertEquals(beforeMCnt1(255, 255, 255), rgb(undeclared.toRgb(255, 255, 255)))
        assertEquals(beforeMCnt1(0, 0, 0), rgb(undeclared.toRgb(0, 0, 0)))
        assertTrue(compared > 15_000)
    }

    @Test
    fun `PLT-20 the coefficients follow the declared range and matrix`() {
        assertEquals(listOf(0, 256, 403, -48, -120, 475), coefficients(YuvToRgb(full709)))
        assertEquals(listOf(0, 256, 359, -88, -183, 454), coefficients(YuvToRgb(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT601))))
        assertEquals(listOf(0, 256, 377, -42, -146, 482), coefficients(YuvToRgb(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT2020))))
        assertEquals(listOf(16, 298, 459, -55, -136, 541), coefficients(YuvToRgb(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT709))))
        assertEquals(listOf(16, 298, 430, -48, -167, 548), coefficients(YuvToRgb(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT2020))))
    }

    @Test
    fun `PLT-20 a full range recording keeps its dark tones`() {
        val declared = YuvToRgb(full709)
        val before = YuvToRgb(YuvColorFormat.UNDECLARED)
        // Grey samples (no colour): full range gives the sample back, 0 to 255.
        for (y in 0..255) {
            assertEquals(Triple(y, y, y), rgb(declared.toRgb(y, 128, 128)))
        }
        // Read as video range, every sample up to 16 was black and the darkest tones lost their detail:
        // the samples 0, 8 and 16 of a black plate all came out as 0.
        assertEquals(listOf(0, 0, 0), listOf(0, 8, 16).map { rgb(before.toRgb(it, 128, 128)).first })
        assertEquals(listOf(0, 8, 16), listOf(0, 8, 16).map { rgb(declared.toRgb(it, 128, 128)).first })
        // and the bright end was clipped: 235 and 255 both came out as 255.
        assertEquals(listOf(255, 255), listOf(235, 255).map { rgb(before.toRgb(it, 128, 128)).first })
        assertEquals(listOf(235, 255), listOf(235, 255).map { rgb(declared.toRgb(it, 128, 128)).first })
    }

    @Test
    fun `PLT-20 video range black and white land on 0 and 255`() {
        for (matrix in YuvMatrix.entries) {
            val limited = YuvToRgb(YuvColorFormat(YuvRange.LIMITED, matrix))
            assertEquals("$matrix black", Triple(0, 0, 0), rgb(limited.toRgb(16, 128, 128)))
            assertEquals("$matrix white", Triple(255, 255, 255), rgb(limited.toRgb(235, 128, 128)))
            assertEquals("$matrix below black", Triple(0, 0, 0), rgb(limited.toRgb(3, 128, 128)))
        }
    }

    @Test
    fun `PLT-20 known colours come out right in full range BT709`() {
        val c = YuvToRgb(full709)
        // The samples of pure red, green and blue under BT.709 (Kr 0.2126, Kb 0.0722), rounded to whole samples.
        val red = rgb(c.toRgb(54, 99, 255))
        val green = rgb(c.toRgb(182, 30, 12))
        val blue = rgb(c.toRgb(18, 255, 116))
        fun near(expected: Triple<Int, Int, Int>, actual: Triple<Int, Int, Int>) = assertTrue(
            "expected about $expected, got $actual",
            kotlin.math.abs(expected.first - actual.first) <= 3 &&
                kotlin.math.abs(expected.second - actual.second) <= 3 &&
                kotlin.math.abs(expected.third - actual.third) <= 3
        )
        near(Triple(255, 0, 0), red)
        near(Triple(0, 255, 0), green)
        near(Triple(0, 0, 255), blue)
        // The BT.601 matrix reads the same red samples as a weaker red: the matrix matters too.
        val redAs601 = rgb(YuvToRgb(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT601)).toRgb(54, 99, 255))
        assertEquals(Triple(232, 0, 3), redAs601)
        assertEquals(Triple(254, 0, 0), red)
    }

    @Test
    fun `PLT-20 the arithmetic is the one the Mac replay used`() {
        // Ten samples and what scratch/m_cnt1/exact_bin2.py (the before-and-after replay's converter) gives for them.
        val samples = listOf(
            Triple(197, 7, 137), Triple(142, 17, 147), Triple(228, 239, 77), Triple(130, 198, 248), Triple(211, 102, 8),
            Triple(65, 146, 152), Triple(89, 153, 207), Triple(134, 237, 162), Triple(106, 71, 74), Triple(20, 204, 207)
        )
        val full709Expected = listOf(
            Triple(211, 215, 0), Triple(172, 154, 0), Triple(148, 231, 255), Triple(255, 61, 255), Triple(22, 255, 163),
            Triple(103, 50, 98), Triple(213, 47, 135), Triple(188, 98, 255), Triple(21, 142, 0), Triple(144, 0, 161)
        )
        val limited709Expected = listOf(
            Triple(227, 232, 0), Triple(181, 160, 0), Triple(155, 250, 255), Triple(255, 54, 255), Triple(12, 255, 172),
            Triple(100, 40, 95), Triple(227, 38, 138), Triple(198, 96, 255), Triple(8, 146, 0), Triple(146, 0, 165)
        )
        val full2020Expected = listOf(
            Triple(210, 212, 0), Triple(170, 149, 0), Triple(153, 239, 255), Triple(255, 50, 255), Triple(34, 255, 162),
            Triple(100, 48, 99), Triple(205, 40, 136), Triple(184, 97, 255), Triple(26, 146, 0), Triple(136, 0, 163)
        )
        fun check(format: YuvColorFormat, expected: List<Triple<Int, Int, Int>>) {
            val c = YuvToRgb(format)
            assertEquals(format.toString(), expected, samples.map { (y, u, v) -> rgb(c.toRgb(y, u, v)) })
        }
        check(full709, full709Expected)
        check(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT709), limited709Expected)
        check(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT2020), full2020Expected)
    }

    @Test
    fun `PLT-20 every result stays within one byte per colour`() {
        for (format in YuvRange.entries.flatMap { r -> YuvMatrix.entries.map { m -> YuvColorFormat(r, m) } }) {
            val c = YuvToRgb(format)
            for (y in listOf(0, 1, 16, 128, 235, 254, 255)) for (u in listOf(0, 16, 128, 240, 255)) for (v in listOf(0, 16, 128, 240, 255)) {
                val packed = c.toRgb(y, u, v)
                assertEquals("$format y=$y u=$u v=$v", 0, packed ushr 24)
            }
        }
    }

    @Test
    fun `PLT-20 the declared format is read from the platform's colour keys, each by itself`() {
        // android.media.MediaFormat: COLOR_RANGE_FULL = 1, COLOR_RANGE_LIMITED = 2;
        // COLOR_STANDARD_BT709 = 1, BT601_PAL = 2, BT601_NTSC = 4, BT2020 = 6.
        assertEquals(full709, YuvColorFormat.fromAndroidKeys(colorRange = 1, colorStandard = 1))
        assertEquals(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT709), YuvColorFormat.fromAndroidKeys(2, 1))
        assertEquals(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT601), YuvColorFormat.fromAndroidKeys(1, 2))
        assertEquals(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT601), YuvColorFormat.fromAndroidKeys(1, 4))
        assertEquals(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT2020), YuvColorFormat.fromAndroidKeys(2, 6))
        // Nothing declared: as before M_CNT1.
        assertEquals(YuvColorFormat.UNDECLARED, YuvColorFormat.fromAndroidKeys(null, null))
        // One key declared: that one is used, the other is read as before.
        assertEquals(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT601), YuvColorFormat.fromAndroidKeys(1, null))
        assertEquals(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT709), YuvColorFormat.fromAndroidKeys(null, 1))
        // A value this build does not know is not guessed at.
        assertEquals(YuvColorFormat.UNDECLARED, YuvColorFormat.fromAndroidKeys(0, 0))
        assertEquals(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT601), YuvColorFormat.fromAndroidKeys(1, 99))
        assertEquals(YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT709), YuvColorFormat.fromAndroidKeys(7, 1))
    }

    @Test
    fun `PLT-20 declared-colours switch is a named Settings threshold defaulting to on`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(1.0, defaults.pltReadDeclaredVideoColours, 1e-9)
        assertTrue(defaults.plateFramesReadAsDeclared)
        assertEquals(1.0, defaults.toMap().getValue("pltReadDeclaredVideoColours"), 1e-9)
        val descriptor = ThresholdConfig.DESCRIPTORS.single { it.key == "pltReadDeclaredVideoColours" }
        assertEquals("Plate Tracking", descriptor.section)
        assertEquals(1.0, descriptor.defaultValue, 1e-9)
        assertTrue(defaults.withOverride("pltReadDeclaredVideoColours", 0.5).plateFramesReadAsDeclared)
        val off = defaults.withOverride("pltReadDeclaredVideoColours", 0.0)
        assertFalse(off.plateFramesReadAsDeclared)
        assertFalse(defaults.withOverride("pltReadDeclaredVideoColours", 0.49).plateFramesReadAsDeclared)
        assertFalse(ThresholdConfig.fromMap(off.toMap()).plateFramesReadAsDeclared)
        assertTrue(ThresholdConfig.fromMap(defaults.toMap()).plateFramesReadAsDeclared)
        assertEquals(
            defaults.toMap() - "pltReadDeclaredVideoColours",
            off.toMap() - "pltReadDeclaredVideoColours"
        )
    }

    /** Exact pre-M_PLT10 per-pixel reference mapping from `VideoPlateTrackRunner.yuvImageToUprightRgb`. */
    private fun referenceUprightRgb(
        yBytes: ByteArray,
        uBytes: ByteArray,
        vBytes: ByteArray,
        srcW: Int,
        srcH: Int,
        cropL: Int,
        cropT: Int,
        yRowStride: Int,
        yPixStride: Int,
        uvRowStride: Int,
        uvPixStride: Int,
        rotationDeg: Int,
        outW: Int,
        outH: Int,
        converter: YuvToRgb
    ): ByteArray {
        val dispW = if (rotationDeg == 90 || rotationDeg == 270) srcH else srcW
        val dispH = if (rotationDeg == 90 || rotationDeg == 270) srcW else srcH
        val out = ByteArray(outW * outH * 3)
        var k = 0
        for (oy in 0 until outH) {
            val dy = ((oy + 0.5) * dispH / outH).toInt().coerceIn(0, dispH - 1)
            for (ox in 0 until outW) {
                val dx = ((ox + 0.5) * dispW / outW).toInt().coerceIn(0, dispW - 1)
                val sx: Int
                val sy: Int
                when (rotationDeg) {
                    90 -> {
                        sx = dy
                        sy = srcH - 1 - dx
                    }
                    180 -> {
                        sx = srcW - 1 - dx
                        sy = srcH - 1 - dy
                    }
                    270 -> {
                        sx = srcW - 1 - dy
                        sy = dx
                    }
                    else -> {
                        sx = dx
                        sy = dy
                    }
                }
                val cx = cropL + sx
                val cy = cropT + sy
                val yVal = yBytes[cy * yRowStride + cx * yPixStride].toInt() and 0xFF
                val uvOff = (cy shr 1) * uvRowStride + (cx shr 1) * uvPixStride
                val uVal = uBytes[uvOff].toInt() and 0xFF
                val vVal = vBytes[uvOff].toInt() and 0xFF
                val packed = converter.toRgb(yVal, uVal, vVal)
                out[k++] = (packed shr 16).toByte()
                out[k++] = (packed shr 8).toByte()
                out[k++] = packed.toByte()
            }
        }
        return out
    }

    @Test
    fun `PLT-2 convertUprightRgb LUTs match toRgb across all formats and rotations`() {
        val allFormats = YuvRange.entries.flatMap { r -> YuvMatrix.entries.map { m -> YuvColorFormat(r, m) } }
        data class Case(
            val bufW: Int,
            val bufH: Int,
            val cropL: Int,
            val cropT: Int,
            val srcW: Int,
            val srcH: Int,
            val yPixStride: Int,
            val yPad: Int,
            val uvPixStride: Int,
            val uvPad: Int,
            val trimTrailingUvByte: Boolean,
            val outW: Int,
            val outH: Int
        )
        val cases = listOf(
            // Planar I420 with odd crop and padded row strides
            Case(40, 28, cropL = 3, cropT = 5, srcW = 31, srcH = 19, yPixStride = 1, yPad = 7, uvPixStride = 1, uvPad = 5, trimTrailingUvByte = false, outW = 13, outH = 17),
            // Semi-planar NV12/NV21 with exact Android Image trailing-byte boundary (rows * stride - 1)
            Case(36, 24, cropL = 0, cropT = 0, srcW = 36, srcH = 24, yPixStride = 1, yPad = 0, uvPixStride = 2, uvPad = 0, trimTrailingUvByte = true, outW = 11, outH = 15),
            // Strided luma pixelStride = 2 and padded semi-planar chroma
            Case(24, 18, cropL = 2, cropT = 1, srcW = 20, srcH = 15, yPixStride = 2, yPad = 4, uvPixStride = 2, uvPad = 6, trimTrailingUvByte = false, outW = 9, outH = 7)
        )
        val rng = java.util.Random(42L)
        for (c in cases) {
            val yRowStride = c.bufW * c.yPixStride + c.yPad
            val uvW = (c.bufW + 1) / 2
            val uvH = (c.bufH + 1) / 2
            val uvRowStride = uvW * c.uvPixStride + c.uvPad
            val yBytes = ByteArray(c.bufH * yRowStride).also(rng::nextBytes)
            val uvLen = uvH * uvRowStride - if (c.trimTrailingUvByte) 1 else 0
            val uBytes = ByteArray(uvLen).also(rng::nextBytes)
            val vBytes = ByteArray(uvLen).also(rng::nextBytes)
            for (rot in listOf(0, 90, 180, 270, 45)) {
                val plan = YuvUprightPlan.build(
                    srcW = c.srcW, srcH = c.srcH, cropL = c.cropL, cropT = c.cropT,
                    yRowStride = yRowStride, yPixStride = c.yPixStride,
                    uvRowStride = uvRowStride, uvPixStride = c.uvPixStride,
                    rotationDeg = rot, outW = c.outW, outH = c.outH
                )
                for (format in allFormats) {
                    val converter = YuvToRgb(format)
                    val expected = referenceUprightRgb(
                        yBytes, uBytes, vBytes, c.srcW, c.srcH, c.cropL, c.cropT,
                        yRowStride, c.yPixStride, uvRowStride, c.uvPixStride, rot, c.outW, c.outH, converter
                    )
                    val actual = ByteArray(c.outW * c.outH * 3)
                    converter.convertUprightRgb(yBytes, uBytes, vBytes, plan, actual)
                    assertArrayEquals("case=$c rot=$rot format=$format", expected, actual)
                }
            }
        }
    }

    @Test
    fun `PLT-2 convertUprightRgb matches legacy reference at 1280x720 to 270x480 and hits clamping extremes`() {
        val srcW = 1280
        val srcH = 720
        val outW = 270
        val outH = 480
        val rng = java.util.Random(1234L)
        val yBytes = ByteArray(srcW * srcH).also(rng::nextBytes)
        val uBytes = ByteArray((srcH / 2) * srcW - 1).also(rng::nextBytes)
        val vBytes = ByteArray((srcH / 2) * srcW - 1).also(rng::nextBytes)
        val plan = YuvUprightPlan.build(
            srcW = srcW, srcH = srcH, cropL = 0, cropT = 0,
            yRowStride = srcW, yPixStride = 1, uvRowStride = srcW, uvPixStride = 2,
            rotationDeg = 90, outW = outW, outH = outH
        )
        val converter = YuvToRgb(full709)
        val expected = referenceUprightRgb(
            yBytes, uBytes, vBytes, srcW, srcH, 0, 0, srcW, 1, srcW, 2, 90, outW, outH, converter
        )
        val actual = ByteArray(outW * outH * 3)
        converter.convertUprightRgb(yBytes, uBytes, vBytes, plan, actual)
        assertArrayEquals(expected, actual)

        // Exhaustive 0..255 axis extremes across every format (256 * 18 * 18 = 82,944 triples/format).
        val chromaVals = (0..255 step 15).toList()
        for (format in YuvRange.entries.flatMap { r -> YuvMatrix.entries.map { m -> YuvColorFormat(r, m) } }) {
            val c = YuvToRgb(format)
            val yRow = ByteArray(256) { it.toByte() }
            val p = YuvUprightPlan.build(256, 1, 0, 0, 256, 1, 128, 1, 0, 256, 1)
            val out = ByteArray(256 * 3)
            for (u in chromaVals) {
                val uRow = ByteArray(128) { u.toByte() }
                for (v in chromaVals) {
                    val vRow = ByteArray(128) { v.toByte() }
                    c.convertUprightRgb(yRow, uRow, vRow, p, out)
                    for (y in 0..255) {
                        val packed = c.toRgb(y, u, v)
                        assertEquals("$format y=$y u=$u v=$v R", (packed shr 16) and 0xFF, out[y * 3].toInt() and 0xFF)
                        assertEquals("$format y=$y u=$u v=$v G", (packed shr 8) and 0xFF, out[y * 3 + 1].toInt() and 0xFF)
                        assertEquals("$format y=$y u=$u v=$v B", packed and 0xFF, out[y * 3 + 2].toInt() and 0xFF)
                    }
                }
            }
        }
    }

    @Test
    fun `PLT-2 YuvUprightPlan matches checks every field and rejects invalid dimensions`() {
        val base = YuvUprightPlan.build(128, 64, 2, 4, 144, 1, 72, 2, 90, 32, 64)
        assertTrue(base.matches(128, 64, 2, 4, 144, 1, 72, 2, 90, 32, 64))
        assertFalse(base.matches(126, 64, 2, 4, 144, 1, 72, 2, 90, 32, 64))
        assertFalse(base.matches(128, 62, 2, 4, 144, 1, 72, 2, 90, 32, 64))
        assertFalse(base.matches(128, 64, 0, 4, 144, 1, 72, 2, 90, 32, 64))
        assertFalse(base.matches(128, 64, 2, 2, 144, 1, 72, 2, 90, 32, 64))
        assertFalse(base.matches(128, 64, 2, 4, 160, 1, 72, 2, 90, 32, 64))
        assertFalse(base.matches(128, 64, 2, 4, 144, 2, 72, 2, 90, 32, 64))
        assertFalse(base.matches(128, 64, 2, 4, 144, 1, 80, 2, 90, 32, 64))
        assertFalse(base.matches(128, 64, 2, 4, 144, 1, 72, 1, 90, 32, 64))
        assertFalse(base.matches(128, 64, 2, 4, 144, 1, 72, 2, 270, 32, 64))
        assertFalse(base.matches(128, 64, 2, 4, 144, 1, 72, 2, 90, 30, 64))
        assertFalse(base.matches(128, 64, 2, 4, 144, 1, 72, 2, 90, 32, 60))

        assertThrows(IllegalArgumentException::class.java) {
            YuvUprightPlan.build(0, 64, 0, 0, 64, 1, 32, 1, 0, 16, 16)
        }
        assertThrows(IllegalArgumentException::class.java) {
            YuvUprightPlan.build(64, 0, 0, 0, 64, 1, 32, 1, 0, 16, 16)
        }
        assertThrows(IllegalArgumentException::class.java) {
            YuvUprightPlan.build(64, 64, 0, 0, 64, 1, 32, 1, 0, 0, 16)
        }
        assertThrows(IllegalArgumentException::class.java) {
            YuvUprightPlan.build(64, 64, 0, 0, 64, 1, 32, 1, 0, 16, 0)
        }
        val smallPlan = YuvUprightPlan.build(8, 8, 0, 0, 8, 1, 4, 1, 0, 4, 4)
        assertThrows(IllegalArgumentException::class.java) {
            YuvToRgb(full709).convertUprightRgb(ByteArray(64), ByteArray(16), ByteArray(16), smallPlan, ByteArray(4 * 4 * 3 - 1))
        }
    }
}
