package com.example.formcoach.core.pose

import kotlin.math.roundToInt

/** PLT-20: the range a video declares for its luma and chroma samples. */
enum class YuvRange {
    /** Video range: luma 16..235, chroma 16..240. */
    LIMITED,

    /** Full range: luma and chroma 0..255. */
    FULL
}

/** PLT-20: the matrix a video declares for turning luma and chroma into red, green and blue. */
enum class YuvMatrix(val kr: Double, val kb: Double) {
    BT601(0.299, 0.114),
    BT709(0.2126, 0.0722),
    BT2020(0.2627, 0.0593)
}

/**
 * PLT-20: how the luma and chroma samples of a decoded video frame are to be read.
 *
 * Until M_CNT1 the plate tracker read every recording as video-range BT.601. The Pixel 9's recordings declare
 * full range and BT.709. Read the old way, their dark tones were crushed to black; on a black bumper plate the
 * tracker lost the plate for part of a set and counted 4 reps where 6 were done (Dec 17 9:32 PM deadlift).
 */
data class YuvColorFormat(val range: YuvRange, val matrix: YuvMatrix) {
    companion object {
        /**
         * What the plate tracker assumed for every recording until PLT-20. It is kept for whatever a video does
         * not declare, so that such a video is read as before.
         */
        val UNDECLARED = YuvColorFormat(YuvRange.LIMITED, YuvMatrix.BT601)

        // The values of android.media.MediaFormat.COLOR_RANGE_* and COLOR_STANDARD_*, repeated here so that the
        // mapping is tested off the phone. A test in :app holds them to the platform's constants.
        const val ANDROID_COLOR_RANGE_FULL = 1
        const val ANDROID_COLOR_RANGE_LIMITED = 2
        const val ANDROID_COLOR_STANDARD_BT709 = 1
        const val ANDROID_COLOR_STANDARD_BT601_PAL = 2
        const val ANDROID_COLOR_STANDARD_BT601_NTSC = 4
        const val ANDROID_COLOR_STANDARD_BT2020 = 6

        /**
         * The format a video declares through `MediaFormat.KEY_COLOR_RANGE` and `KEY_COLOR_STANDARD`. A key that is
         * missing (null) or holds a value this build does not know is read as [UNDECLARED] says, each key by itself.
         */
        fun fromAndroidKeys(colorRange: Int?, colorStandard: Int?): YuvColorFormat = YuvColorFormat(
            range = when (colorRange) {
                ANDROID_COLOR_RANGE_FULL -> YuvRange.FULL
                ANDROID_COLOR_RANGE_LIMITED -> YuvRange.LIMITED
                else -> UNDECLARED.range
            },
            matrix = when (colorStandard) {
                ANDROID_COLOR_STANDARD_BT709 -> YuvMatrix.BT709
                ANDROID_COLOR_STANDARD_BT601_PAL, ANDROID_COLOR_STANDARD_BT601_NTSC -> YuvMatrix.BT601
                ANDROID_COLOR_STANDARD_BT2020 -> YuvMatrix.BT2020
                else -> UNDECLARED.matrix
            }
        )
    }
}

/**
 * PLT-20: turns one luma sample and one chroma pair of a decoded frame into red, green and blue, by the range and
 * matrix the video declares. Integer arithmetic with coefficients scaled by 256, worked out from the matrix's
 * Kr and Kb. For [YuvColorFormat.UNDECLARED] the coefficients are the ones the tracker used until M_CNT1
 * (298, 409, -100, -208, 516), so a video that declares nothing gives the same pixels as before.
 */
class YuvToRgb(val format: YuvColorFormat) {
    /** Subtracted from the luma sample before scaling: 16 in video range, 0 in full range. */
    val lumaOffset: Int
    val lumaScale256: Int
    val redFromV256: Int
    val greenFromU256: Int
    val greenFromV256: Int
    val blueFromU256: Int

    // PLT-2 / PLT-20: 256-entry lookup tables holding the exact fixed-point products used by [toRgb]
    // (with the +128 rounding bias folded into [lumaLut]) so bulk upright conversion stays bit-exact.
    private val lumaLut: IntArray
    private val rvLut: IntArray
    private val guLut: IntArray
    private val gvLut: IntArray
    private val buLut: IntArray

    init {
        val full = format.range == YuvRange.FULL
        val kr = format.matrix.kr
        val kb = format.matrix.kb
        val kg = 1.0 - kr - kb
        val lumaGain = if (full) 1.0 else 255.0 / 219.0
        val chromaGain = if (full) 1.0 else 255.0 / 224.0
        lumaOffset = if (full) 0 else 16
        lumaScale256 = (256.0 * lumaGain).roundToInt()
        redFromV256 = (256.0 * 2.0 * (1.0 - kr) * chromaGain).roundToInt()
        greenFromU256 = -(256.0 * 2.0 * kb * (1.0 - kb) / kg * chromaGain).roundToInt()
        greenFromV256 = -(256.0 * 2.0 * kr * (1.0 - kr) / kg * chromaGain).roundToInt()
        blueFromU256 = (256.0 * 2.0 * (1.0 - kb) * chromaGain).roundToInt()
        lumaLut = IntArray(256) { y -> lumaScale256 * (if (y > lumaOffset) y - lumaOffset else 0) + 128 }
        rvLut = IntArray(256) { v -> redFromV256 * (v - 128) }
        guLut = IntArray(256) { u -> greenFromU256 * (u - 128) }
        gvLut = IntArray(256) { v -> greenFromV256 * (v - 128) }
        buLut = IntArray(256) { u -> blueFromU256 * (u - 128) }
    }

    /**
     * @param y luma sample, 0..255.
     * @param u first chroma sample (Cb), 0..255.
     * @param v second chroma sample (Cr), 0..255.
     * @return red, green and blue, 0..255 each, packed as `0xRRGGBB`.
     */
    fun toRgb(y: Int, u: Int, v: Int): Int {
        val luma = lumaScale256 * (if (y > lumaOffset) y - lumaOffset else 0)
        val cb = u - 128
        val cr = v - 128
        val r = clamp8((luma + redFromV256 * cr + 128) shr 8)
        val g = clamp8((luma + greenFromU256 * cb + greenFromV256 * cr + 128) shr 8)
        val b = clamp8((luma + blueFromU256 * cb + 128) shr 8)
        return (r shl 16) or (g shl 8) or b
    }

    /**
     * PLT-2 / PLT-20: converts copied `YUV_420_888` plane arrays into packed 24-bit upright RGB using a
     * precomputed separable [YuvUprightPlan]. Produces the exact same bytes as sampling each pixel with
     * [toRgb] after applying crop, display rotation (`0/90/180/270`), and nearest-center downsampling.
     */
    fun convertUprightRgb(
        yBytes: ByteArray,
        uBytes: ByteArray,
        vBytes: ByteArray,
        plan: YuvUprightPlan,
        outRgb: ByteArray
    ) {
        val outW = plan.outW
        val outH = plan.outH
        require(outRgb.size >= outW * outH * 3) {
            "outRgb size ${outRgb.size} < required ${outW * outH * 3}"
        }
        val yRow = plan.yRowOff
        val yCol = plan.yColOff
        val uvRow = plan.uvRowOff
        val uvCol = plan.uvColOff
        val lumaTable = lumaLut
        val rvTable = rvLut
        val guTable = guLut
        val gvTable = gvLut
        val buTable = buLut
        var k = 0
        for (oy in 0 until outH) {
            val yr = yRow[oy]
            val uvr = uvRow[oy]
            for (ox in 0 until outW) {
                val yVal = yBytes[yr + yCol[ox]].toInt() and 0xFF
                val uvIdx = uvr + uvCol[ox]
                val uVal = uBytes[uvIdx].toInt() and 0xFF
                val vVal = vBytes[uvIdx].toInt() and 0xFF
                val luma = lumaTable[yVal]
                val r = (luma + rvTable[vVal]) shr 8
                val g = (luma + guTable[uVal] + gvTable[vVal]) shr 8
                val b = (luma + buTable[uVal]) shr 8
                outRgb[k] = (if (r < 0) 0 else if (r > 255) 255 else r).toByte()
                outRgb[k + 1] = (if (g < 0) 0 else if (g > 255) 255 else g).toByte()
                outRgb[k + 2] = (if (b < 0) 0 else if (b > 255) 255 else b).toByte()
                k += 3
            }
        }
    }

    private fun clamp8(value: Int): Int = if (value < 0) 0 else if (value > 255) 255 else value
}

/**
 * PLT-2: precomputed separable 1D byte-offset tables mapping each upright output coordinate `(ox, oy)` to its
 * luma (`yRowOff[oy] + yColOff[ox]`) and chroma (`uvRowOff[oy] + uvColOff[ox]`) index inside `YUV_420_888`
 * planes for display rotations `0`, `90`, `180`, and `270` degrees clockwise.
 */
class YuvUprightPlan private constructor(
    val srcW: Int,
    val srcH: Int,
    val cropL: Int,
    val cropT: Int,
    val yRowStride: Int,
    val yPixStride: Int,
    val uvRowStride: Int,
    val uvPixStride: Int,
    val rotationDeg: Int,
    val outW: Int,
    val outH: Int,
    internal val yRowOff: IntArray,
    internal val yColOff: IntArray,
    internal val uvRowOff: IntArray,
    internal val uvColOff: IntArray
) {
    fun matches(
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
        outH: Int
    ): Boolean = this.srcW == srcW &&
        this.srcH == srcH &&
        this.cropL == cropL &&
        this.cropT == cropT &&
        this.yRowStride == yRowStride &&
        this.yPixStride == yPixStride &&
        this.uvRowStride == uvRowStride &&
        this.uvPixStride == uvPixStride &&
        this.rotationDeg == rotationDeg &&
        this.outW == outW &&
        this.outH == outH

    companion object {
        fun build(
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
            outH: Int
        ): YuvUprightPlan {
            require(srcW > 0 && srcH > 0 && outW > 0 && outH > 0) {
                "Invalid dimensions src=${srcW}x$srcH out=${outW}x$outH"
            }
            val dispW = if (rotationDeg == 90 || rotationDeg == 270) srcH else srcW
            val dispH = if (rotationDeg == 90 || rotationDeg == 270) srcW else srcH
            val yRowOff = IntArray(outH)
            val uvRowOff = IntArray(outH)
            val yColOff = IntArray(outW)
            val uvColOff = IntArray(outW)
            when (rotationDeg) {
                90 -> {
                    for (oy in 0 until outH) {
                        val dy = ((oy + 0.5) * dispH / outH).toInt().coerceIn(0, dispH - 1)
                        val cx = cropL + dy
                        yRowOff[oy] = cx * yPixStride
                        uvRowOff[oy] = (cx shr 1) * uvPixStride
                    }
                    for (ox in 0 until outW) {
                        val dx = ((ox + 0.5) * dispW / outW).toInt().coerceIn(0, dispW - 1)
                        val cy = cropT + (srcH - 1 - dx)
                        yColOff[ox] = cy * yRowStride
                        uvColOff[ox] = (cy shr 1) * uvRowStride
                    }
                }
                180 -> {
                    for (oy in 0 until outH) {
                        val dy = ((oy + 0.5) * dispH / outH).toInt().coerceIn(0, dispH - 1)
                        val cy = cropT + (srcH - 1 - dy)
                        yRowOff[oy] = cy * yRowStride
                        uvRowOff[oy] = (cy shr 1) * uvRowStride
                    }
                    for (ox in 0 until outW) {
                        val dx = ((ox + 0.5) * dispW / outW).toInt().coerceIn(0, dispW - 1)
                        val cx = cropL + (srcW - 1 - dx)
                        yColOff[ox] = cx * yPixStride
                        uvColOff[ox] = (cx shr 1) * uvPixStride
                    }
                }
                270 -> {
                    for (oy in 0 until outH) {
                        val dy = ((oy + 0.5) * dispH / outH).toInt().coerceIn(0, dispH - 1)
                        val cx = cropL + (srcW - 1 - dy)
                        yRowOff[oy] = cx * yPixStride
                        uvRowOff[oy] = (cx shr 1) * uvPixStride
                    }
                    for (ox in 0 until outW) {
                        val dx = ((ox + 0.5) * dispW / outW).toInt().coerceIn(0, dispW - 1)
                        val cy = cropT + dx
                        yColOff[ox] = cy * yRowStride
                        uvColOff[ox] = (cy shr 1) * uvRowStride
                    }
                }
                else -> {
                    for (oy in 0 until outH) {
                        val dy = ((oy + 0.5) * dispH / outH).toInt().coerceIn(0, dispH - 1)
                        val cy = cropT + dy
                        yRowOff[oy] = cy * yRowStride
                        uvRowOff[oy] = (cy shr 1) * uvRowStride
                    }
                    for (ox in 0 until outW) {
                        val dx = ((ox + 0.5) * dispW / outW).toInt().coerceIn(0, dispW - 1)
                        val cx = cropL + dx
                        yColOff[ox] = cx * yPixStride
                        uvColOff[ox] = (cx shr 1) * uvPixStride
                    }
                }
            }
            return YuvUprightPlan(
                srcW = srcW,
                srcH = srcH,
                cropL = cropL,
                cropT = cropT,
                yRowStride = yRowStride,
                yPixStride = yPixStride,
                uvRowStride = uvRowStride,
                uvPixStride = uvPixStride,
                rotationDeg = rotationDeg,
                outW = outW,
                outH = outH,
                yRowOff = yRowOff,
                yColOff = yColOff,
                uvRowOff = uvRowOff,
                uvColOff = uvColOff
            )
        }
    }
}
