package com.example.formcoach.core.pose

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.BarPathSampleCm
import com.example.formcoach.core.gemini.KinematicRepDurationsSec
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.time.RecordingTimeMapping
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Compact 24-bit RGB frame (3 bytes/pixel, row-major) for pure-Kotlin plate tracking (no Android/OpenCV dep). */
class RgbFrame(
    val timestampMs: Long,
    val width: Int,
    val height: Int,
    val rgb: ByteArray
)

data class PlateTrackSample(
    val timestampMs: Long,
    val centerX: Double,
    val centerY: Double,
    val confidence: Double,
    val locked: Boolean
)

/** PLT-3: one rep's kinematics computed directly from the 30 fps tracked 45 cm barbell plate. */
data class PlateTrackedRep(
    val repIndex: Int,
    /** Raw recording timestamps t_rec (REC-4). */
    val phaseTimestamps: PhaseTimestamps,
    val durations: KinematicRepDurationsSec,
    val romCm: Double,
    val meanConcentricVelocityMpS: Double,
    val peakConcentricVelocityMpS: Double,
    val maxHorizontalBarDeviationCm: Double,
    /** ~20 Hz bar path in cm relative to rep start, with timestamps in clip/sent time (matching KinematicJsonBuilder). */
    val barPathCm: List<BarPathSampleCm>,
    val lockedFraction: Double
)

/** PLT-4/PLT-5/PLT-22: result of tracking the barbell plate across a set. */
data class PlateTrackedSetResult(
    val reps: List<PlateTrackedRep>,
    val scalePxPerCm: Double,
    val lockedRepFraction: Double,
    val totalFramesTracked: Int,
    val usable: Boolean,
    val rejectionReason: String? = null,
    val scaleSource: String = "standard_45cm",
    /** PLT-22: true when the tracked plate box reached a frame edge during counted reps; keep rep count only. */
    val edgeClipped: Boolean = false,
    /** PLT-22: number of locked samples inside counted rep windows whose tracked box met the edge-clip margin. */
    val edgeClippedRepFrames: Int = 0
)

/** PLT-13: resolved pixel-to-cm scale and where the physical ruler came from. */
data class PlateScaleResolution(
    val scalePxPerCm: Double,
    val source: String
)

/**
 * PLT-2/PLT-3: Color-agnostic, rotation-invariant barbell plate tracker initialized solely from a single-frame
 * Gemini [PlateAnchorBox].
 *
 * Combines:
 * 1. A 3D CIE-Lab foreground-vs-surrounding-ring likelihood model (`8 x 16 x 16` bins) correlated against an
 *    elliptical plate mask — completely invariant to 360-degree plate rotation on a spinning sleeve and works
 *    equally for yellow, red, green, blue, black, or iron plates.
 * 2. An adaptively updated inscribed rectangular RGB NCC template (`70% x 70%` interior, zero background pixels)
 *    for sharp sub-pixel localization.
 * 3. Two-stage coarse (stride-2) + fine (stride-1) local search + 2D parabolic sub-pixel peak refinement.
 */
object BarbellPlateTracker {

    private const val L_BINS = 8
    private const val A_BINS = 16
    private const val B_BINS = 16
    private const val TOTAL_BINS = L_BINS * A_BINS * B_BINS
    private const val FINE_GRID_MAX_SIZE = 9 * 9

    // Precomputed sRGB -> linear LUT (256 entries) for fast CIE Lab conversion
    private val SRGB_TO_LIN = DoubleArray(256) { i ->
        val v = i / 255.0
        if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    /** Fast RGB (0..255) -> quantized CIE Lab bin index in 0 until [TOTAL_BINS]. */
    internal fun rgbToLabBin(r: Int, g: Int, b: Int): Int {
        val rl = SRGB_TO_LIN[r and 0xFF]
        val gl = SRGB_TO_LIN[g and 0xFF]
        val bl = SRGB_TO_LIN[b and 0xFF]
        // sRGB D65 -> XYZ normalized by D65 white point (0.95047, 1.00000, 1.08883)
        val x = (0.4124564 * rl + 0.3575761 * gl + 0.1804375 * bl) / 0.95047
        val y = (0.2126729 * rl + 0.7151522 * gl + 0.0721750 * bl)
        val z = (0.0193339 * rl + 0.1191920 * gl + 0.9503041 * bl) / 1.08883
        val fx = labF(x)
        val fy = labF(y)
        val fz = labF(z)
        // OpenCV-equivalent 8-bit Lab ranges: L in [0,255], a in [0,255] (+128), b in [0,255] (+128)
        val l8 = ((116.0 * fy - 16.0) * 2.55).toInt().coerceIn(0, 255)
        val a8 = (500.0 * (fx - fy) + 128.0).toInt().coerceIn(0, 255)
        val b8 = (200.0 * (fy - fz) + 128.0).toInt().coerceIn(0, 255)
        val lb = l8 ushr 5 // 0..7
        val ab = a8 ushr 4 // 0..15
        val bb = b8 ushr 4 // 0..15
        return (lb shl 8) or (ab shl 4) or bb
    }

    private fun labF(t: Double): Double =
        if (t > 0.008856) cbrt(t) else 7.787 * t + 16.0 / 116.0

    /**
     * Streaming tracker instance initialized from a single [anchorFrame] and [anchorBox].
     * Call [trackBackward] on the short pre-anchor buffer (e.g. ~2 s), then [trackForward] on each decoded
     * frame after the anchor so memory stays constant (<20 MB) for arbitrarily long sets.
     */
    class Session(
        anchorFrame: RgbFrame,
        val anchorBox: PlateAnchorBox,
        private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ) {
        val frameWidth: Int = anchorFrame.width
        val frameHeight: Int = anchorFrame.height
        val boxWidthPx: Int
        val boxHeightPx: Int
        val anchorCenterX: Double
        val anchorCenterY: Double
        val anchorTimestampMs: Long = anchorFrame.timestampMs

        private val probLut = FloatArray(TOTAL_BINS)
        private val ellDx: IntArray
        private val ellDy: IntArray
        private val ringDx: IntArray
        private val ringDy: IntArray
        private val insetX: Int
        private val insetY: Int
        private val tmplW: Int
        private val tmplH: Int
        private val initTmpl: FloatArray
        private var fwdTmpl: FloatArray
        private var bwdTmpl: FloatArray
        private val fwdTmplStats: TemplateStats
        private val bwdTmplStats: TemplateStats
        private var fwdLastX: Double
        private var fwdLastY: Double
        private var bwdLastX: Double
        private var bwdLastY: Double

        // PLT-2: reusable per-session scratch arrays so stepFrame allocates zero temporary FloatArrays/IntArrays
        // once the search ROI reaches its full size.
        private var pmapScratch = FloatArray(0)
        internal var pmapAllocCount: Int = 0
            private set
        private val fineGridScratch = FloatArray(FINE_GRID_MAX_SIZE)
        private val ellOffScratch: IntArray
        internal var ellOffRoiW: Int = -1
            private set
        internal val fwdTmplUpdateCount: Int get() = fwdTmplStats.updateCount
        internal val bwdTmplUpdateCount: Int get() = bwdTmplStats.updateCount

        private val backwardSamplesRev = mutableListOf<PlateTrackSample>()
        private val forwardSamples = mutableListOf<PlateTrackSample>()

        init {
            val x1 = (anchorBox.left * frameWidth).roundToInt().coerceIn(0, frameWidth - 1)
            val y1 = (anchorBox.top * frameHeight).roundToInt().coerceIn(0, frameHeight - 1)
            val x2 = (anchorBox.right * frameWidth).roundToInt().coerceIn(x1 + 1, frameWidth)
            val y2 = (anchorBox.bottom * frameHeight).roundToInt().coerceIn(y1 + 1, frameHeight)
            boxWidthPx = max(10, x2 - x1).coerceAtMost(frameWidth)
            boxHeightPx = max(10, y2 - y1).coerceAtMost(frameHeight)
            val bx1 = x1.coerceAtMost(frameWidth - boxWidthPx)
            val by1 = y1.coerceAtMost(frameHeight - boxHeightPx)
            anchorCenterX = bx1 + boxWidthPx / 2.0
            anchorCenterY = by1 + boxHeightPx / 2.0

            // 1. Learn 3D Lab foreground (plate ellipse) vs surrounding background ring histogram
            val hFg = FloatArray(TOTAL_BINS) { 1.0f }
            val hBg = FloatArray(TOTAL_BINS) { 1.0f }
            val rxFg = max(4.0, boxWidthPx * 0.42)
            val ryFg = max(4.0, boxHeightPx * 0.42)
            val rxIn = boxWidthPx * 0.55
            val ryIn = boxHeightPx * 0.55
            val rxOut = boxWidthPx * 0.85
            val ryOut = boxHeightPx * 0.85

            val minX = max(0, (anchorCenterX - rxOut).toInt())
            val maxX = min(frameWidth - 1, (anchorCenterX + rxOut).toInt())
            val minY = max(0, (anchorCenterY - ryOut).toInt())
            val maxY = min(frameHeight - 1, (anchorCenterY + ryOut).toInt())
            var fgSum = TOTAL_BINS.toFloat()
            var bgSum = TOTAL_BINS.toFloat()
            val rgb = anchorFrame.rgb
            for (y in minY..maxY) {
                val dy = y - anchorCenterY
                val rowOff = y * frameWidth
                for (x in minX..maxX) {
                    val dx = x - anchorCenterX
                    val dFg = (dx * dx) / (rxFg * rxFg) + (dy * dy) / (ryFg * ryFg)
                    if (dFg <= 1.0) {
                        val p = (rowOff + x) * 3
                        val bin = rgbToLabBin(rgb[p].toInt(), rgb[p + 1].toInt(), rgb[p + 2].toInt())
                        hFg[bin] += 1.0f
                        fgSum += 1.0f
                    } else {
                        val dOut = (dx * dx) / (rxOut * rxOut) + (dy * dy) / (ryOut * ryOut)
                        if (dOut <= 1.0) {
                            val dIn = (dx * dx) / (rxIn * rxIn) + (dy * dy) / (ryIn * ryIn)
                            if (dIn >= 1.0) {
                                val p = (rowOff + x) * 3
                                val bin = rgbToLabBin(rgb[p].toInt(), rgb[p + 1].toInt(), rgb[p + 2].toInt())
                                hBg[bin] += 1.0f
                                bgSum += 1.0f
                            }
                        }
                    }
                }
            }
            for (i in 0 until TOTAL_BINS) {
                val pf = hFg[i] / fgSum
                val pb = hBg[i] / bgSum
                probLut[i] = pf / (pf + pb)
            }

            // 2. Elliptical interior + surrounding outer rim ring coordinates (rotation-invariant, pins exact center
            // even on a featureless spinning disk so adaptive NCC never drifts)
            val rxK = max(4.0, boxWidthPx * 0.45)
            val ryK = max(4.0, boxHeightPx * 0.45)
            val cxK = boxWidthPx / 2.0
            val cyK = boxHeightPx / 2.0
            val dxList = ArrayList<Int>(boxWidthPx * boxHeightPx / 4)
            val dyList = ArrayList<Int>(boxWidthPx * boxHeightPx / 4)
            val ellStep = if (boxWidthPx * boxHeightPx > 1600) 2 else 1
            var ey = 0
            while (ey < boxHeightPx) {
                val dy = ey - cyK
                var ex = 0
                while (ex < boxWidthPx) {
                    val dx = ex - cxK
                    if ((dx * dx) / (rxK * rxK) + (dy * dy) / (ryK * ryK) <= 1.0) {
                        dxList.add(ex)
                        dyList.add(ey)
                    }
                    ex += ellStep
                }
                ey += ellStep
            }
            ellDx = dxList.toIntArray()
            ellDy = dyList.toIntArray()
            ellOffScratch = IntArray(ellDx.size)

            // Outer rim ring at radius 0.54..0.66 of box size (in box-origin coordinates; can be slightly negative or > box)
            val rxRingIn = boxWidthPx * 0.54
            val ryRingIn = boxHeightPx * 0.54
            val rxRingOut = boxWidthPx * 0.66
            val ryRingOut = boxHeightPx * 0.66
            val rDxList = ArrayList<Int>(boxWidthPx * boxHeightPx / 6)
            val rDyList = ArrayList<Int>(boxWidthPx * boxHeightPx / 6)
            val padX = (boxWidthPx * 0.18).roundToInt().coerceAtLeast(3)
            val padY = (boxHeightPx * 0.18).roundToInt().coerceAtLeast(3)
            val ringStep = max(2, ellStep)
            var ry = -padY
            while (ry < boxHeightPx + padY) {
                val dy = ry - cyK
                var rx = -padX
                while (rx < boxWidthPx + padX) {
                    val dx = rx - cxK
                    val dOut = (dx * dx) / (rxRingOut * rxRingOut) + (dy * dy) / (ryRingOut * ryRingOut)
                    if (dOut <= 1.0) {
                        val dIn = (dx * dx) / (rxRingIn * rxRingIn) + (dy * dy) / (ryRingIn * ryRingIn)
                        if (dIn >= 1.0) {
                            rDxList.add(rx)
                            rDyList.add(ry)
                        }
                    }
                    rx += ringStep
                }
                ry += ringStep
            }
            ringDx = rDxList.toIntArray()
            ringDy = rDyList.toIntArray()

            // 3. Inscribed 70% x 70% RGB template (100% inside circular plate rim, subsampled by 2 when large)
            insetX = (boxWidthPx * 0.15).roundToInt()
            insetY = (boxHeightPx * 0.15).roundToInt()
            tmplW = max(8, boxWidthPx - 2 * insetX)
            tmplH = max(8, boxHeightPx - 2 * insetY)
            initTmpl = extractRgbPatch(anchorFrame, bx1 + insetX, by1 + insetY, tmplW, tmplH)
            fwdTmpl = initTmpl.copyOf()
            bwdTmpl = initTmpl.copyOf()
            fwdTmplStats = TemplateStats(tmplW, tmplH).also { it.update(fwdTmpl, tmplW, tmplH) }
            bwdTmplStats = TemplateStats(tmplW, tmplH).also { it.copyFrom(fwdTmplStats) }
            fwdLastX = anchorCenterX
            fwdLastY = anchorCenterY
            bwdLastX = anchorCenterX
            bwdLastY = anchorCenterY

            forwardSamples.add(
                PlateTrackSample(
                    timestampMs = anchorFrame.timestampMs,
                    centerX = anchorCenterX,
                    centerY = anchorCenterY,
                    confidence = 1.0,
                    locked = true
                )
            )
        }

        /** Tracks backward across ALL frames BEFORE [anchorTimestampMs] (passed in chronological order, oldest first). */
        fun trackBackward(preAnchorFramesChronological: List<RgbFrame>) {
            bwdLastX = anchorCenterX
            bwdLastY = anchorCenterY
            initTmpl.copyInto(bwdTmpl)
            bwdTmplStats.update(bwdTmpl, tmplW, tmplH)
            backwardSamplesRev.clear()
            trackBackwardChunk(preAnchorFramesChronological)
        }

        /**
         * PLT-9: Streaming chunked backward pass. Call repeatedly with chronologically ordered chunks moving
         * progressively earlier before [anchorTimestampMs] (e.g. `[t-2s..t)`, then `[t-4s..t-2s)`, ...) so
         * long clips with a mid-video anchor keep RAM bounded (<25 MB) with zero frame loss.
         */
        fun trackBackwardChunk(chunkChronological: List<RgbFrame>) {
            for (i in chunkChronological.lastIndex downTo 0) {
                val fr = chunkChronological[i]
                if (fr.timestampMs >= anchorTimestampMs) continue
                val s = stepFrame(fr, bwdLastX, bwdLastY, bwdTmpl, bwdTmplStats)
                backwardSamplesRev.add(s)
                if (s.locked) {
                    bwdLastX = s.centerX
                    bwdLastY = s.centerY
                }
            }
        }

        /** Tracks one streaming frame AFTER [anchorTimestampMs]. */
        fun trackForward(frame: RgbFrame): PlateTrackSample {
            val s = stepFrame(frame, fwdLastX, fwdLastY, fwdTmpl, fwdTmplStats)
            forwardSamples.add(s)
            if (s.locked) {
                fwdLastX = s.centerX
                fwdLastY = s.centerY
            }
            return s
        }

        fun allSamples(): List<PlateTrackSample> = backwardSamplesRev.asReversed() + forwardSamples

        private fun stepFrame(
            frame: RgbFrame,
            lastX: Double,
            lastY: Double,
            tmpl: FloatArray,
            tmplStats: TemplateStats
        ): PlateTrackSample {
            val w = frame.width
            val h = frame.height
            val rad = max(20, (boxHeightPx * 0.50).roundToInt())
            val sx1 = max(0, (lastX - boxWidthPx / 2.0 - rad).roundToInt())
            val sy1 = max(0, (lastY - boxHeightPx / 2.0 - rad).roundToInt())
            val sx2 = min(w, (lastX + boxWidthPx / 2.0 + rad).roundToInt())
            val sy2 = min(h, (lastY + boxHeightPx / 2.0 + rad).roundToInt())
            val roiW = sx2 - sx1
            val roiH = sy2 - sy1
            if (roiW < boxWidthPx + 2 || roiH < boxHeightPx + 2) {
                return PlateTrackSample(frame.timestampMs, Double.NaN, Double.NaN, 0.0, false)
            }

            // Build Lab probability map for ROI once (reusing grow-only pmapScratch; every cell in 0 until pmapSize is overwritten).
            val pmapSize = roiW * roiH
            val pmap = if (pmapScratch.size >= pmapSize) {
                pmapScratch
            } else {
                pmapAllocCount += 1
                FloatArray(pmapSize).also { pmapScratch = it }
            }
            val rgb = frame.rgb
            for (ry in 0 until roiH) {
                val fy = sy1 + ry
                val fRow = fy * w
                val rRow = ry * roiW
                for (rx in 0 until roiW) {
                    val p = (fRow + sx1 + rx) * 3
                    pmap[rRow + rx] = probLut[rgbToLabBin(rgb[p].toInt(), rgb[p + 1].toInt(), rgb[p + 2].toInt())]
                }
            }

            // Cache flattened ellipse offsets for the active ROI stride.
            val ellOff = ellOffScratch
            if (ellOffRoiW != roiW) {
                for (k in ellDx.indices) {
                    ellOff[k] = ellDy[k] * roiW + ellDx[k]
                }
                ellOffRoiW = roiW
            }

            val nccStep = tmplStats.nccStep
            val tCount = tmplStats.tCount
            val tStd = tmplStats.tStd
            val tCentered = tmplStats.tCentered

            val maxOx = roiW - boxWidthPx
            val maxOy = roiH - boxHeightPx
            val invEllCount = 1.0f / max(1, ellDx.size)

            fun scoreAt(ox: Int, oy: Int): Float {
                // 1. Center-surround elliptical foreground-vs-rim Lab likelihood (rotation-invariant, zero center plateau)
                val baseOff = oy * roiW + ox
                var hSum = 0.0f
                for (k in ellOff.indices) {
                    hSum += pmap[baseOff + ellOff[k]]
                }
                val inMean = hSum * invEllCount
                val sHist = if (inMean < 0.25f) {
                    inMean
                } else {
                    var rSum = 0.0f
                    var rCnt = 0
                    for (k in ringDx.indices) {
                        val rx = ox + ringDx[k]
                        val ry = oy + ringDy[k]
                        if (rx in 0 until roiW && ry in 0 until roiH) {
                            rSum += pmap[ry * roiW + rx]
                            rCnt++
                        }
                    }
                    val outMean = if (rCnt > 0) rSum / rCnt else 0.0f
                    0.70f * inMean + 0.30f * (1.0f - outMean)
                }

                // 2. Inscribed RGB NCC (exact Long sum, cached double-precision centered template)
                val baseX = sx1 + ox + insetX
                val baseY = sy1 + oy + insetY
                var iSum = 0L
                var yy = 0
                while (yy < tmplH) {
                    val fRow = (baseY + yy) * w + baseX
                    var xx = 0
                    while (xx < tmplW) {
                        val p = (fRow + xx) * 3
                        iSum += (rgb[p].toInt() and 0xFF) + (rgb[p + 1].toInt() and 0xFF) + (rgb[p + 2].toInt() and 0xFF)
                        xx += nccStep
                    }
                    yy += nccStep
                }
                val iMean = iSum.toDouble() / max(1, tCount)
                var dot = 0.0
                var iVar = 0.0
                var ci = 0
                yy = 0
                while (yy < tmplH) {
                    val fRow = (baseY + yy) * w + baseX
                    var xx = 0
                    while (xx < tmplW) {
                        val p = (fRow + xx) * 3
                        val a0 = (rgb[p].toInt() and 0xFF) - iMean
                        val a1 = (rgb[p + 1].toInt() and 0xFF) - iMean
                        val a2 = (rgb[p + 2].toInt() and 0xFF) - iMean
                        val b0 = tCentered[ci]
                        val b1 = tCentered[ci + 1]
                        val b2 = tCentered[ci + 2]
                        ci += 3
                        dot += a0 * b0 + a1 * b1 + a2 * b2
                        iVar += a0 * a0 + a1 * a1 + a2 * a2
                        xx += nccStep
                    }
                    yy += nccStep
                }
                val ncc = (dot / (tStd * sqrt(iVar).coerceAtLeast(1e-5))).coerceIn(0.0, 1.0).toFloat()
                return 0.65f * sHist + 0.35f * ncc
            }

            // Coarse search (stride 3) across ROI, then fine 1-px search in +-4 px neighborhood around best
            var bestOx = 0
            var bestOy = 0
            var bestScore = -1.0f
            val coarseStep = 3
            var oy = 0
            while (oy <= maxOy) {
                var ox = 0
                while (ox <= maxOx) {
                    val sc = scoreAt(ox, oy)
                    if (sc > bestScore) {
                        bestScore = sc
                        bestOx = ox
                        bestOy = oy
                    }
                    ox += coarseStep
                }
                oy += coarseStep
            }

            val fMinX = max(0, bestOx - 4)
            val fMaxX = min(maxOx, bestOx + 4)
            val fMinY = max(0, bestOy - 4)
            val fMaxY = min(maxOy, bestOy + 4)
            val fineW = fMaxX - fMinX + 1
            val fineH = fMaxY - fMinY + 1
            require(fineW * fineH <= fineGridScratch.size) {
                "fineGrid size ${fineW * fineH} exceeds ${fineGridScratch.size}"
            }
            val fineGrid = fineGridScratch
            bestScore = -1.0f
            for (fy in fMinY..fMaxY) {
                for (fx in fMinX..fMaxX) {
                    val sc = scoreAt(fx, fy)
                    fineGrid[(fy - fMinY) * fineW + (fx - fMinX)] = sc
                    if (sc > bestScore) {
                        bestScore = sc
                        bestOx = fx
                        bestOy = fy
                    }
                }
            }

            // 2D parabolic sub-pixel refinement
            val gx = bestOx - fMinX
            val gy = bestOy - fMinY
            var subX = 0.0
            var subY = 0.0
            if (gx in 1 until fineW - 1) {
                val a = fineGrid[gy * fineW + (gx - 1)].toDouble()
                val b = fineGrid[gy * fineW + gx].toDouble()
                val c = fineGrid[gy * fineW + (gx + 1)].toDouble()
                val denom = a - 2.0 * b + c
                if (abs(denom) > 1e-6) subX = (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5)
            }
            if (gy in 1 until fineH - 1) {
                val a = fineGrid[(gy - 1) * fineW + gx].toDouble()
                val b = fineGrid[gy * fineW + gx].toDouble()
                val c = fineGrid[(gy + 1) * fineW + gx].toDouble()
                val denom = a - 2.0 * b + c
                if (abs(denom) > 1e-6) subY = (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5)
            }

            val minConf = thresholds.pltMinTrackConfidence
            if (bestScore < minConf) {
                return PlateTrackSample(frame.timestampMs, Double.NaN, Double.NaN, bestScore.toDouble(), false)
            }
            val nx = sx1 + bestOx + subX + boxWidthPx / 2.0
            val ny = sy1 + bestOy + subY + boxHeightPx / 2.0

            // Smoothly blend template when strongly locked so spinning plates on the sleeve stay locked
            if (bestScore >= 0.62f) {
                val px1 = (nx - tmplW / 2.0).roundToInt()
                val py1 = (ny - tmplH / 2.0).roundToInt()
                if (px1 >= 0 && px1 + tmplW <= w && py1 >= 0 && py1 + tmplH <= h) {
                    var k = 0
                    for (py in py1 until py1 + tmplH) {
                        val row = py * w
                        for (px in px1 until px1 + tmplW) {
                            val p = (row + px) * 3
                            tmpl[k] = 0.85f * tmpl[k] + 0.15f * (rgb[p].toInt() and 0xFF)
                            tmpl[k + 1] = 0.85f * tmpl[k + 1] + 0.15f * (rgb[p + 1].toInt() and 0xFF)
                            tmpl[k + 2] = 0.85f * tmpl[k + 2] + 0.15f * (rgb[p + 2].toInt() and 0xFF)
                            k += 3
                        }
                    }
                    tmplStats.update(tmpl, tmplW, tmplH)
                }
            }

            return PlateTrackSample(frame.timestampMs, nx, ny, bestScore.toDouble(), true)
        }

        private fun extractRgbPatch(frame: RgbFrame, x1: Int, y1: Int, pw: Int, ph: Int): FloatArray {
            val out = FloatArray(pw * ph * 3)
            val rgb = frame.rgb
            val w = frame.width
            var k = 0
            for (y in y1 until y1 + ph) {
                val row = y * w
                for (x in x1 until x1 + pw) {
                    val p = (row + x) * 3
                    out[k++] = (rgb[p].toInt() and 0xFF).toFloat()
                    out[k++] = (rgb[p + 1].toInt() and 0xFF).toFloat()
                    out[k++] = (rgb[p + 2].toInt() and 0xFF).toFloat()
                }
            }
            return out
        }

        private class TemplateStats(tmplW: Int, tmplH: Int) {
            val nccStep: Int = if (tmplW * tmplH > 900) 2 else 1
            val tCount: Int
            val tCentered: DoubleArray
            var tStd: Double = 1e-5
                private set
            var updateCount: Int = 0
                private set

            init {
                val cols = (tmplW + nccStep - 1) / nccStep
                val rows = (tmplH + nccStep - 1) / nccStep
                tCount = cols * rows * 3
                tCentered = DoubleArray(tCount)
            }

            fun update(tmpl: FloatArray, tmplW: Int, tmplH: Int) {
                var tSum = 0.0
                var ty = 0
                while (ty < tmplH) {
                    val tRow = ty * tmplW
                    var tx = 0
                    while (tx < tmplW) {
                        val idx = (tRow + tx) * 3
                        tSum += tmpl[idx] + tmpl[idx + 1] + tmpl[idx + 2]
                        tx += nccStep
                    }
                    ty += nccStep
                }
                val mean = tSum / max(1, tCount)
                var tVar = 0.0
                var ci = 0
                ty = 0
                while (ty < tmplH) {
                    val tRow = ty * tmplW
                    var tx = 0
                    while (tx < tmplW) {
                        val idx = (tRow + tx) * 3
                        val d0 = tmpl[idx] - mean
                        val d1 = tmpl[idx + 1] - mean
                        val d2 = tmpl[idx + 2] - mean
                        tCentered[ci] = d0
                        tCentered[ci + 1] = d1
                        tCentered[ci + 2] = d2
                        ci += 3
                        tVar += d0 * d0 + d1 * d1 + d2 * d2
                        tx += nccStep
                    }
                    ty += nccStep
                }
                tStd = sqrt(tVar).coerceAtLeast(1e-5)
                updateCount += 1
            }

            fun copyFrom(other: TemplateStats) {
                other.tCentered.copyInto(tCentered)
                tStd = other.tStd
                updateCount += 1
            }
        }
    }

    /** Convenience batch entry point for tests and offline verification. */
    fun trackBatch(
        frames: List<RgbFrame>,
        anchorBox: PlateAnchorBox,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Pair<List<PlateTrackSample>, Int> {
        if (frames.isEmpty()) return emptyList<PlateTrackSample>() to 0
        val anchorIdx = frames.indices.minByOrNull { abs(frames[it].timestampMs - anchorBox.timestampMs) } ?: 0
        val session = Session(frames[anchorIdx], anchorBox, thresholds)
        if (anchorIdx > 0) session.trackBackward(frames.subList(0, anchorIdx))
        for (i in anchorIdx + 1 until frames.size) session.trackForward(frames[i])
        return session.allSamples() to session.boxHeightPx
    }

    /**
     * PLT-13: 3-tier physical ruler supporting ALL plate sizes (45 cm Olympic bumpers/45 lb iron,
     * 35/25/10/5/2.5 lb smaller metal & change plates) while upholding CUE-7 (never inventing `m/s`
     * when neither plate diameter nor steady standing size is known).
     */
    fun resolveScalePxPerCm(
        plateHeightPx: Int,
        anchorBox: PlateAnchorBox,
        poseScaleInTrackFramePxPerCm: Double? = null,
        poseSizeReliable: Boolean = false,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateScaleResolution? {
        if (plateHeightPx < 8) return null
        val steadyPoseScale = poseScaleInTrackFramePxPerCm
            ?.takeIf { poseSizeReliable && it.isFinite() && it > 0.3 }
        if (anchorBox.isStandard45cm) {
            return PlateScaleResolution(
                scalePxPerCm = plateHeightPx / thresholds.pltStandardPlateDiameterCm,
                source = "standard_45cm"
            )
        }
        val estDiam = anchorBox.estimatedDiameterCm?.takeIf { it.isFinite() && it in 10.0..44.9 }
        val conf = anchorBox.diameterConfidence.uppercase()
        if (estDiam != null && (conf == "HIGH" || conf == "MEDIUM")) {
            val plateScale = plateHeightPx / estDiam
            if (steadyPoseScale != null) {
                val relDiff = abs(plateScale - steadyPoseScale) / max(plateScale, steadyPoseScale)
                return if (relDiff <= 0.35 || conf == "HIGH") {
                    PlateScaleResolution(plateScale, "small_plate_verified")
                } else {
                    PlateScaleResolution(steadyPoseScale, "standing_height_override")
                }
            }
            return PlateScaleResolution(plateScale, "small_plate_estimated")
        }
        if (steadyPoseScale != null) {
            return PlateScaleResolution(steadyPoseScale, "standing_height_fallback")
        }
        return null
    }

    /**
     * PLT-9: Pure 1D plate-height rep segmenter (ZERO MediaPipe, ZERO Gemini `rep_times`).
     * Detects alternating peaks & valleys on the calibrated vertical plate trajectory `y_cm(t)`
     * using hysteresis + P75 ROM gating, auto-detecting top-first (Squat, Bench, RDL) vs bottom-first
     * (OHP, floor Deadlift) and rejecting short unrack/re-rack moves.
     */
    fun segmentRepsFromTrajectory(
        samples: List<PlateTrackSample>,
        liftType: LiftType,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): List<AiRepTime> {
        if (samples.size < 20 || !scalePxPerCm.isFinite() || scalePxPerCm <= 0.1) return emptyList()
        val lockedIndices = samples.indices.filter {
            samples[it].locked && samples[it].centerX.isFinite() && samples[it].centerY.isFinite()
        }
        if (lockedIndices.size < 10) return emptyList()
        val n = samples.size
        val tsMs = LongArray(n) { samples[it].timestampMs }
        val rawY = interpolateLockedY(samples, lockedIndices, tsMs)
        val maxY = rawY.max()
        val yCm = DoubleArray(n) { (maxY - rawY[it]) / scalePxPerCm }
        return segmentRepsFromYCm(tsMs, yCm, liftType, thresholds)
    }

    private data class WaveExtremum(val idx: Int, val isHigh: Boolean, val valueCm: Double)
    private data class WaveCycle(val i0: Int, val i1: Int, val i2: Int, val romUp: Double, val romDown: Double)

    private fun segmentRepsFromYCm(
        tsMs: LongArray,
        yCm: DoubleArray,
        liftType: LiftType,
        thresholds: ThresholdConfig
    ): List<AiRepTime> {
        val n = yCm.size
        if (n < 20) return emptyList()
        // Smooth ~0.15 s centered window to remove sub-pixel jitter before extrema detection
        val dts = mutableListOf<Long>()
        for (i in 1 until n) {
            val d = tsMs[i] - tsMs[i - 1]
            if (d in 5L..500L) dts += d
        }
        dts.sort()
        val medianDtMs = if (dts.isNotEmpty()) dts[dts.size / 2].toDouble() else 33.3
        val halfWin = max(1, (75.0 / medianDtMs).roundToInt()).coerceAtMost(8)
        val ySm = DoubleArray(n)
        for (i in 0 until n) {
            var s = 0.0
            var c = 0
            for (d in -halfWin..halfWin) {
                s += yCm[(i + d).coerceIn(0, n - 1)]
                c++
            }
            ySm[i] = s / c
        }

        // Hysteresis peak/valley zigzag (default H = 12 cm)
        val hCm = thresholds.pltWaveHysteresisCm.coerceAtLeast(5.0)
        val extrema = mutableListOf<WaveExtremum>()
        var minI = 0
        var maxI = 0
        var minV = ySm[0]
        var maxV = ySm[0]
        var mode = 0 // 0 = unknown, 1 = looking for peak, -1 = looking for valley
        for (i in 1 until n) {
            val v = ySm[i]
            when (mode) {
                0 -> {
                    if (v < minV) { minV = v; minI = i }
                    if (v > maxV) { maxV = v; maxI = i }
                    if (v - minV >= hCm) {
                        extrema += WaveExtremum(minI, isHigh = false, valueCm = minV)
                        maxV = v; maxI = i; mode = 1
                    } else if (maxV - v >= hCm) {
                        extrema += WaveExtremum(maxI, isHigh = true, valueCm = maxV)
                        minV = v; minI = i; mode = -1
                    }
                }
                1 -> {
                    if (v > maxV) {
                        maxV = v; maxI = i
                    } else if (maxV - v >= hCm) {
                        extrema += WaveExtremum(maxI, isHigh = true, valueCm = maxV)
                        minV = v; minI = i; mode = -1
                    }
                }
                else -> {
                    if (v < minV) {
                        minV = v; minI = i
                    } else if (v - minV >= hCm) {
                        extrema += WaveExtremum(minI, isHigh = false, valueCm = minV)
                        maxV = v; maxI = i; mode = 1
                    }
                }
            }
        }
        if (mode == 1) extrema += WaveExtremum(maxI, isHigh = true, valueCm = maxV)
        else if (mode == -1) extrema += WaveExtremum(minI, isHigh = false, valueCm = minV)

        if (extrema.size < 3) return emptyList()

        val topFirstCycles = mutableListOf<WaveCycle>()
        val botFirstCycles = mutableListOf<WaveCycle>()
        for (j in 0 until extrema.size - 2) {
            val e0 = extrema[j]
            val e1 = extrema[j + 1]
            val e2 = extrema[j + 2]
            if (e0.isHigh && !e1.isHigh && e2.isHigh) {
                val romDown = e0.valueCm - e1.valueCm
                val romUp = e2.valueCm - e1.valueCm
                if (min(romDown, romUp) >= 16.0) {
                    topFirstCycles += WaveCycle(e0.idx, e1.idx, e2.idx, romUp, romDown)
                }
            } else if (!e0.isHigh && e1.isHigh && !e2.isHigh) {
                val romUp = e1.valueCm - e0.valueCm
                val romDown = e1.valueCm - e2.valueCm
                if (min(romUp, romDown) >= 16.0) {
                    botFirstCycles += WaveCycle(e0.idx, e1.idx, e2.idx, romUp, romDown)
                }
            }
        }

        val (rawCycles, startsLow) = when (liftType) {
            LiftType.OVERHEAD_PRESS -> botFirstCycles to true
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> topFirstCycles to false
            LiftType.DEADLIFT -> {
                // Auto-detect top-first RDL vs bottom-first floor deadlift from the first major excursion
                var firstBigIsHigh: Boolean? = null
                val bigThresh = max(22.0, thresholds.pltWaveMinRepRomCm)
                for (j in 0 until extrema.size - 1) {
                    if (abs(extrema[j + 1].valueCm - extrema[j].valueCm) >= bigThresh) {
                        firstBigIsHigh = extrema[j].isHigh
                        break
                    }
                }
                if (firstBigIsHigh == true) topFirstCycles to false else botFirstCycles to true
            }
        }
        if (rawCycles.isEmpty()) return emptyList()

        val roms = rawCycles.map { min(it.romUp, it.romDown) }.sorted()
        val p75Rom = roms[((roms.size - 1) * 3) / 4]
        val minRom = max(thresholds.pltWaveMinRepRomCm, thresholds.pltWaveMinRomFractionOfP75 * p75Rom)

        val out = mutableListOf<AiRepTime>()
        for (c in rawCycles) {
            if (min(c.romUp, c.romDown) < minRom) continue
            // PLT-9: the minimum applies turning point to turning point (jitter). The maximum applies to the
            // movement itself, once the standing time before the rep and the pause after it are trimmed off below;
            // a lifter who stands 10 s before the first rep has not done an 18 s rep.
            val spanMs = tsMs[c.i2] - tsMs[c.i0]
            if (spanMs < thresholds.pltWaveMinRepDurationMs) continue
            var s = c.i0
            var e = c.i2
            if (isPlateauTrimEnabled(thresholds)) {
                // PLT-3/PLT-9: walk outward from the inner turning point so standing rests and pre/post-rep
                // breath-brace or re-rack spikes stay out of the rep window and land in pause_after_s.
                val goingUp = !startsLow
                s = findPlateauIndex(tsMs, ySm, midIdx = c.i1, boundIdx = c.i0, goingUp = goingUp, thresholds = thresholds)
                e = findPlateauIndex(tsMs, ySm, midIdx = c.i1, boundIdx = c.i2, goingUp = goingUp, thresholds = thresholds)
            } else if (!startsLow) {
                while (s < c.i1 && (ySm[c.i0] - ySm[s]) < 2.5) s++
                s = max(c.i0, s - 3)
                while (e > c.i1 && (ySm[c.i2] - ySm[e]) < 2.5) e--
                e = min(c.i2, e + 3)
            } else {
                while (s < c.i1 && (ySm[s] - ySm[c.i0]) < 2.5) s++
                s = max(c.i0, s - 3)
                while (e > c.i1 && (ySm[e] - ySm[c.i2]) < 2.5) e--
                e = min(c.i2, e + 3)
            }
            if (tsMs[e] - tsMs[s] > thresholds.pltWaveMaxRepDurationMs) continue
            if (tsMs[e] > tsMs[s]) {
                out += AiRepTime(startMs = tsMs[s], endMs = tsMs[e])
            }
        }
        return out
    }

    private fun interpolateLockedY(samples: List<PlateTrackSample>, lockedIndices: List<Int>, tsMs: LongArray): DoubleArray {
        val n = samples.size
        val rawY = DoubleArray(n)
        var prevLockPtr = 0
        for (i in 0 until n) {
            while (prevLockPtr + 1 < lockedIndices.size && lockedIndices[prevLockPtr + 1] <= i) prevLockPtr++
            val li = lockedIndices[prevLockPtr]
            rawY[i] = when {
                samples[i].locked && samples[i].centerY.isFinite() -> samples[i].centerY
                i <= lockedIndices.first() -> samples[lockedIndices.first()].centerY
                i >= lockedIndices.last() -> samples[lockedIndices.last()].centerY
                else -> {
                    val ri = lockedIndices[prevLockPtr + 1]
                    val span = (tsMs[ri] - tsMs[li]).coerceAtLeast(1L).toDouble()
                    val frac = ((tsMs[i] - tsMs[li]) / span).coerceIn(0.0, 1.0)
                    samples[li].centerY + frac * (samples[ri].centerY - samples[li].centerY)
                }
            }
        }
        return rawY
    }

    /**
     * PLT-3/PLT-4/PLT-5/PLT-9/PLT-13: turns the 30 fps tracked plate trajectory into per-rep ROM,
     * mean & peak bar speed, tempo durations, and ~20 Hz bar paths. Works across all plate sizes
     * via [resolveScalePxPerCm] and segments reps directly from the plate wave when [preferWaveSegmentation]
     * is true or [repWindowsRawMs] is empty.
     */
    fun extractReps(
        samples: List<PlateTrackSample>,
        repWindowsRawMs: List<AiRepTime> = emptyList(),
        liftType: LiftType,
        plateHeightPx: Int,
        isStandard45cm: Boolean,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        anchorBox: PlateAnchorBox? = null,
        poseScaleInTrackFramePxPerCm: Double? = null,
        poseSizeReliable: Boolean = false,
        preferWaveSegmentation: Boolean = false,
        frameWidthPx: Int = 0,
        frameHeightPx: Int = 0,
        plateWidthPx: Int = 0
    ): PlateTrackedSetResult {
        val scaleRes = if (anchorBox != null) {
            resolveScalePxPerCm(
                plateHeightPx = plateHeightPx,
                anchorBox = anchorBox,
                poseScaleInTrackFramePxPerCm = poseScaleInTrackFramePxPerCm,
                poseSizeReliable = poseSizeReliable,
                thresholds = thresholds
            ) ?: return PlateTrackedSetResult(emptyList(), 0.0, 0.0, samples.size, usable = false, rejectionReason = "non_standard_plate")
        } else {
            if (!isStandard45cm) {
                return PlateTrackedSetResult(emptyList(), 0.0, 0.0, samples.size, usable = false, rejectionReason = "non_standard_plate")
            }
            if (plateHeightPx < 8) {
                return PlateTrackedSetResult(emptyList(), 0.0, 0.0, samples.size, usable = false, rejectionReason = "insufficient_samples")
            }
            PlateScaleResolution(plateHeightPx / thresholds.pltStandardPlateDiameterCm, "standard_45cm")
        }
        if (samples.size < 10 || plateHeightPx < 8) {
            return PlateTrackedSetResult(emptyList(), 0.0, 0.0, samples.size, usable = false, rejectionReason = "insufficient_samples")
        }
        val lockedIndices = samples.indices.filter { samples[it].locked && samples[it].centerX.isFinite() && samples[it].centerY.isFinite() }
        if (lockedIndices.size < 10) {
            return PlateTrackedSetResult(emptyList(), 0.0, 0.0, samples.size, usable = false, rejectionReason = "tracking_lost")
        }

        val scalePxPerCm = scaleRes.scalePxPerCm
        val n = samples.size
        val tsMs = LongArray(n) { samples[it].timestampMs }
        val rawX = DoubleArray(n)
        val rawY = DoubleArray(n)

        // Linear interpolation across brief unlocked gaps
        var prevLockPtr = 0
        for (i in 0 until n) {
            while (prevLockPtr + 1 < lockedIndices.size && lockedIndices[prevLockPtr + 1] <= i) {
                prevLockPtr++
            }
            val li = lockedIndices[prevLockPtr]
            if (samples[i].locked && samples[i].centerX.isFinite()) {
                rawX[i] = samples[i].centerX
                rawY[i] = samples[i].centerY
            } else if (i <= lockedIndices.first()) {
                rawX[i] = samples[lockedIndices.first()].centerX
                rawY[i] = samples[lockedIndices.first()].centerY
            } else if (i >= lockedIndices.last()) {
                rawX[i] = samples[lockedIndices.last()].centerX
                rawY[i] = samples[lockedIndices.last()].centerY
            } else {
                val ri = lockedIndices[prevLockPtr + 1]
                val span = (tsMs[ri] - tsMs[li]).coerceAtLeast(1L).toDouble()
                val frac = ((tsMs[i] - tsMs[li]) / span).coerceIn(0.0, 1.0)
                rawX[i] = samples[li].centerX + frac * (samples[ri].centerX - samples[li].centerX)
                rawY[i] = samples[li].centerY + frac * (samples[ri].centerY - samples[li].centerY)
            }
        }

        // Gentle 5-frame centered moving average (removes sub-pixel quantization jitter without lagging turnarounds)
        val smX = DoubleArray(n)
        val smY = DoubleArray(n)
        for (i in 0 until n) {
            var sx = 0.0
            var sy = 0.0
            for (d in -2..2) {
                val j = (i + d).coerceIn(0, n - 1)
                sx += rawX[j]
                sy += rawY[j]
            }
            smX[i] = sx / 5.0
            smY[i] = sy / 5.0
        }
        val maxY = smY.max()
        val xCm = DoubleArray(n) { (smX[it] - smX[0]) / scalePxPerCm }
        val yCm = DoubleArray(n) { (maxY - smY[it]) / scalePxPerCm } // upward is positive

        val effectiveWindows = if (preferWaveSegmentation || repWindowsRawMs.isEmpty()) {
            segmentRepsFromYCm(tsMs, yCm, liftType, thresholds).ifEmpty { repWindowsRawMs }
        } else {
            repWindowsRawMs
        }
        if (effectiveWindows.isEmpty()) {
            return PlateTrackedSetResult(
                emptyList(), round2(scalePxPerCm), 0.0, samples.size,
                usable = false, rejectionReason = "no_reps_found", scaleSource = scaleRes.source
            )
        }
        val sortedWindows = effectiveWindows.sortedBy { it.startMs }
        val outReps = mutableListOf<PlateTrackedRep>()
        var totalRepFrames = 0
        var lockedRepFrames = 0
        var edgeClippedRepFrames = 0
        val clipMarginPx = thresholds.pltEdgeClipMarginPx
        val checkEdgeClip = frameWidthPx > 0 && frameHeightPx > 0 && plateWidthPx > 0 &&
            clipMarginPx.isFinite() && clipMarginPx > 0.0
        val halfBoxW = plateWidthPx / 2.0
        val halfBoxH = plateHeightPx / 2.0

        for ((idx, rep) in sortedWindows.withIndex()) {
            val sMs = rep.startMs
            val eMs = rep.endMs
            val prevMid = if (idx > 0) (sortedWindows[idx - 1].endMs + sMs) / 2L else max(tsMs.first(), sMs - 500L)
            val nextMid = if (idx + 1 < sortedWindows.size) (eMs + sortedWindows[idx + 1].startMs) / 2L else min(tsMs.last(), eMs + 500L)
            val w0 = max(prevMid, sMs - 350L)
            val w1 = min(nextMid, eMs + 350L)
            val idxs = (0 until n).filter { tsMs[it] in w0..w1 }
            if (idxs.size < 6) continue

            // Bottom-first lifts (OHP, floor deadlift when starting at bottom) vs top-first lifts (squat, bench, RDL)
            val firstIdx = idxs.first()
            val lastIdx = idxs.last()
            val minIdx = idxs.minBy { yCm[it] }
            val maxIdx = idxs.maxBy { yCm[it] }
            val startsLow = liftType == LiftType.OVERHEAD_PRESS ||
                (liftType == LiftType.DEADLIFT && (yCm[firstIdx] - yCm[minIdx]) < 0.30 * (yCm[maxIdx] - yCm[minIdx]))
            val plateauEnabled = isPlateauTrimEnabled(thresholds)

            val startIdx: Int
            val botIdx: Int
            val topIdx: Int
            val endIdx: Int
            if (startsLow) {
                topIdx = maxIdx
                botIdx = if (plateauEnabled) {
                    findPlateauIndex(tsMs, yCm, midIdx = topIdx, boundIdx = firstIdx, goingUp = false, thresholds = thresholds)
                } else {
                    idxs.filter { it <= topIdx }.minByOrNull { yCm[it] } ?: firstIdx
                }
                startIdx = if (plateauEnabled) botIdx else firstIdx
                endIdx = if (plateauEnabled) {
                    findPlateauIndex(tsMs, yCm, midIdx = topIdx, boundIdx = lastIdx, goingUp = false, thresholds = thresholds)
                } else {
                    lastIdx
                }
            } else {
                botIdx = minIdx
                topIdx = if (plateauEnabled) {
                    findPlateauIndex(tsMs, yCm, midIdx = botIdx, boundIdx = lastIdx, goingUp = true, thresholds = thresholds)
                } else {
                    idxs.filter { it >= botIdx }.maxByOrNull { yCm[it] } ?: lastIdx
                }
                startIdx = if (plateauEnabled) {
                    findPlateauIndex(tsMs, yCm, midIdx = botIdx, boundIdx = firstIdx, goingUp = true, thresholds = thresholds)
                } else {
                    firstIdx
                }
                endIdx = if (plateauEnabled) topIdx else lastIdx
            }

            val romCm = (yCm[topIdx] - yCm[botIdx]).coerceAtLeast(0.0)
            if (romCm < 8.0 || topIdx <= botIdx) continue

            val activeIdxs = if (plateauEnabled) (startIdx..endIdx) else (firstIdx..lastIdx)
            val repLocked = activeIdxs.count { samples[it].locked }
            val activeCount = (activeIdxs.last - activeIdxs.first + 1).coerceAtLeast(1)
            totalRepFrames += activeCount
            lockedRepFrames += repLocked
            val repLockedFrac = repLocked.toDouble() / activeCount

            if (checkEdgeClip) {
                for (k in activeIdxs) {
                    val s = samples[k]
                    if (!s.locked || !s.centerX.isFinite() || !s.centerY.isFinite()) continue
                    val minEdge = min(
                        min(s.centerX - halfBoxW, s.centerY - halfBoxH),
                        min(frameWidthPx - (s.centerX + halfBoxW), frameHeightPx - (s.centerY + halfBoxH))
                    )
                    if (minEdge <= clipMarginPx) edgeClippedRepFrames++
                }
            }

            // Mean velocity over 10%..90% of upward travel (immune to bottom dwell & lockout pause)
            val seg = (botIdx..topIdx).toList()
            val top90Line = yCm[botIdx] + thresholds.opSpeedHighTravelFraction * romCm
            val bot10Line = yCm[botIdx] + thresholds.opSpeedLowTravelFraction * romCm
            val t90Rel = seg.indexOfFirst { yCm[it] >= top90Line }.let { if (it < 0) seg.lastIndex else it }
            val t90Idx = seg[t90Rel]
            val b10Idx = (t90Rel downTo 0).firstOrNull { yCm[seg[it]] <= bot10Line }?.let { seg[it] } ?: botIdx
            val dtUpSec = ((tsMs[t90Idx] - tsMs[b10Idx]) / 1000.0).coerceAtLeast(0.05)
            val meanVel = ((yCm[t90Idx] - yCm[b10Idx]) / 100.0 / dtUpSec).coerceAtLeast(0.0)

            // Peak velocity: fastest stretch of >= opSpeedPeakWindowSec (0.20 s) on the way up
            val peakWinMs = (thresholds.opSpeedPeakWindowSec * 1000.0).roundToInt().toLong().coerceAtLeast(100L)
            var peakVel = meanVel
            for (ia in seg) {
                val jb = seg.firstOrNull { tsMs[it] - tsMs[ia] >= peakWinMs } ?: break
                val v = (yCm[jb] - yCm[ia]) / 100.0 / ((tsMs[jb] - tsMs[ia]) / 1000.0)
                if (v > peakVel) peakVel = v
            }

            // Phase timestamps in raw recording time t_rec (REC-4)
            val repStartRaw = tsMs[startIdx]
            val repEndRaw = tsMs[endIdx]
            val botRaw = tsMs[botIdx]
            val topRaw = tsMs[topIdx]
            val concStartRaw = tsMs[b10Idx]
            val midRaw = if (startsLow) (concStartRaw + topRaw) / 2L else botRaw
            val eccStartRaw = if (startsLow) topRaw else repStartRaw
            val phaseTs = PhaseTimestamps(
                repStartMs = repStartRaw,
                concentricStartMs = concStartRaw,
                midPointMs = midRaw,
                lockoutMs = topRaw,
                eccentricStartMs = eccStartRaw,
                bottomMs = if (startsLow) null else botRaw,
                repEndMs = repEndRaw
            )

            // Bottom dwell: continuous time within 5% of bottom height around botIdx
            val dwellThresh = yCm[botIdx] + 0.05 * romCm
            var dLeft = botIdx
            while (dLeft > activeIdxs.first && yCm[dLeft - 1] <= dwellThresh) dLeft--
            var dRight = botIdx
            while (dRight < activeIdxs.last && yCm[dRight + 1] <= dwellThresh) dRight++
            val bottomDwellSec = ((tsMs[dRight] - tsMs[dLeft]) / 1000.0).coerceAtLeast(0.0)

            val eccSec = if (startsLow) {
                ((repEndRaw - topRaw) / 1000.0).coerceAtLeast(0.0)
            } else {
                ((botRaw - repStartRaw) / 1000.0).coerceAtLeast(0.0)
            }
            val concSec = ((topRaw - concStartRaw) / 1000.0).coerceAtLeast(0.0)
            val pauseAfterSec = if (!plateauEnabled && idx + 1 < sortedWindows.size) {
                ((sortedWindows[idx + 1].startMs - repEndRaw) / 1000.0).coerceAtLeast(0.0)
            } else 0.0

            // ~20 Hz bar path in cm relative to rep start (matches KinematicJsonBuilder)
            val startXCm = xCm[activeIdxs.first]
            val startYCm = yCm[activeIdxs.first]
            val barPath = mutableListOf<BarPathSampleCm>()
            var maxDevCm = 0.0
            var lastSentMs = Long.MIN_VALUE
            for (k in activeIdxs) {
                val dx = xCm[k] - startXCm
                val dy = yCm[k] - startYCm
                maxDevCm = max(maxDevCm, abs(dx))
                val sentMs = timeMapping.rawToSentMs(tsMs[k])
                if (lastSentMs == Long.MIN_VALUE || sentMs - lastSentMs >= 45L) {
                    lastSentMs = sentMs
                    barPath += BarPathSampleCm(
                        timeClipSec = round2(sentMs / 1000.0),
                        xCm = round2(dx),
                        yCm = round2(dy)
                    )
                }
            }

            outReps += PlateTrackedRep(
                repIndex = idx + 1,
                phaseTimestamps = phaseTs,
                durations = KinematicRepDurationsSec(
                    eccentricSec = round2(eccSec),
                    concentricSec = round2(concSec),
                    bottomDwellSec = round2(bottomDwellSec),
                    pauseAfterSec = round2(pauseAfterSec)
                ),
                romCm = round2(romCm),
                meanConcentricVelocityMpS = round2(meanVel),
                peakConcentricVelocityMpS = round2(peakVel),
                maxHorizontalBarDeviationCm = round2(maxDevCm),
                barPathCm = barPath,
                lockedFraction = repLockedFrac
            )
        }

        // PLT-3: compute inter-rep pause from trimmed repEndMs -> next repStartMs so standing/rack rests
        // removed by plateau anchoring land accurately in pauseAfterSec for both wave and caller windows.
        if (isPlateauTrimEnabled(thresholds) && outReps.size >= 2) {
            for (i in 0 until outReps.lastIndex) {
                val pauseSec = ((outReps[i + 1].phaseTimestamps.repStartMs - outReps[i].phaseTimestamps.repEndMs) / 1000.0)
                    .coerceAtLeast(0.0)
                outReps[i] = outReps[i].copy(durations = outReps[i].durations.copy(pauseAfterSec = round2(pauseSec)))
            }
        }

        val overallLockedFrac = if (totalRepFrames > 0) lockedRepFrames.toDouble() / totalRepFrames else 0.0
        val baseUsable = outReps.size == sortedWindows.size && overallLockedFrac >= thresholds.pltMinLockedRepFraction
        val minClipFrames = thresholds.pltEdgeClipMinFrames.roundToInt()
        val edgeClipped = baseUsable && checkEdgeClip && minClipFrames >= 1 && edgeClippedRepFrames >= minClipFrames
        val usable = baseUsable && !edgeClipped
        val reason = when {
            outReps.size != sortedWindows.size -> "rep_count_mismatch(${outReps.size}/${sortedWindows.size})"
            overallLockedFrac < thresholds.pltMinLockedRepFraction -> "low_lock_fraction(${round2(overallLockedFrac)})"
            edgeClipped -> "plate_edge_clipped($edgeClippedRepFrames)"
            else -> null
        }
        return PlateTrackedSetResult(
            reps = outReps,
            scalePxPerCm = round2(scalePxPerCm),
            lockedRepFraction = round2(overallLockedFrac),
            totalFramesTracked = samples.size,
            usable = usable,
            rejectionReason = reason,
            scaleSource = scaleRes.source,
            edgeClipped = edgeClipped,
            edgeClippedRepFrames = edgeClippedRepFrames
        )
    }

    private fun isPlateauTrimEnabled(thresholds: ThresholdConfig): Boolean =
        thresholds.pltWavePlateauMinRomFraction.isFinite() && thresholds.pltWavePlateauMinRomFraction > 0.0 &&
            thresholds.pltWavePlateauMaxVelCmPerS.isFinite() && thresholds.pltWavePlateauMaxVelCmPerS > 0.0 &&
            thresholds.pltWavePlateauHoldSec.isFinite() && thresholds.pltWavePlateauHoldSec > 0.0

    /**
     * PLT-3/PLT-9: walks outward from an inner turning point [midIdx] toward [boundIdx] (forward if
     * `boundIdx > midIdx`, backward otherwise) along [yCm] and returns the first arrival at the resting
     * plateau once at least `pltWavePlateauMinRomFraction` of the extremum span is covered and signed
     * progress toward the extremum stays `<= pltWavePlateauMaxVelCmPerS` over `pltWavePlateauHoldSec`.
     */
    internal fun findPlateauIndex(
        tsMs: LongArray,
        yCm: DoubleArray,
        midIdx: Int,
        boundIdx: Int,
        goingUp: Boolean,
        thresholds: ThresholdConfig
    ): Int {
        if (midIdx == boundIdx) return boundIdx
        val sign = if (goingUp) 1.0 else -1.0
        val step = if (boundIdx > midIdx) 1 else -1
        val y0 = yCm[midIdx]
        var extIdx = midIdx
        var extSpan = 0.0
        var k = midIdx
        while (true) {
            val sp = sign * (yCm[k] - y0)
            if (sp > extSpan) {
                extSpan = sp
                extIdx = k
            }
            if (k == boundIdx) break
            k += step
        }
        if (!isPlateauTrimEnabled(thresholds) || extSpan < 8.0) return extIdx
        val minSpan = thresholds.pltWavePlateauMinRomFraction.coerceIn(0.0, 1.0) * extSpan
        val maxVel = thresholds.pltWavePlateauMaxVelCmPerS
        val holdMs = (thresholds.pltWavePlateauHoldSec * 1000.0).roundToInt().toLong().coerceAtLeast(1L)
        var i = midIdx + step
        while (true) {
            if (sign * (yCm[i] - y0) >= minSpan) {
                var j = i
                while (j != boundIdx && abs(tsMs[j] - tsMs[i]) < holdMs) {
                    j += step
                }
                val dtSec = abs(tsMs[j] - tsMs[i]) / 1000.0
                val shortTail = dtSec < 0.08
                if (shortTail || sign * (yCm[j] - yCm[i]) / dtSec <= maxVel) {
                    val lo = if (shortTail) i else (i - step)
                    var bestIdx = lo
                    var bestSpan = sign * (yCm[lo] - y0)
                    var m = lo
                    while (true) {
                        val sp = sign * (yCm[m] - y0)
                        if (sp > bestSpan) {
                            bestSpan = sp
                            bestIdx = m
                        }
                        if (m == j) break
                        m += step
                    }
                    return bestIdx
                }
            }
            if (i == boundIdx) break
            i += step
        }
        return extIdx
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}
