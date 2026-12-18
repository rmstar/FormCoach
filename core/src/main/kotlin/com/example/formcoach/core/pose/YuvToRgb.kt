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

    private fun clamp8(value: Int): Int = if (value < 0) 0 else if (value > 255) 255 else value
}
