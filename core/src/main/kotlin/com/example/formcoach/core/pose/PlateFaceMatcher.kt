package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** PLT-15: a positive-only signature of a known plate. A miss says nothing about diameter. */
object PlateFaceMatcher {
    const val LABEL = "on-device Kensui 5 lb (visual)"

    // Fixed descriptor coordinates, in detector-box diameters. The middle four rings
    // sample the lettering; the other three face rings measure local background.
    private val face = doubleArrayOf(0.19, 0.23, 0.28, 0.31, 0.34, 0.37, 0.42)
    private val printRings = 2..5
    private const val HUB = 0.06
    private const val OUTSIDE = 0.55
    private const val RAYS = 32
    private val dx = DoubleArray(RAYS) { cos(2 * PI * it / RAYS) }
    private val dy = DoubleArray(RAYS) { sin(2 * PI * it / RAYS) }
    private const val GRID = 16
    private const val CENTER_STEPS = 2
    private const val SEARCH_X_STEPS = 8
    private const val SEARCH_Y_STEPS = 24

    fun enabled(th: ThresholdConfig): Boolean = th.pltFaceDiameterCm >= th.pltOfflineMinPlateCm &&
        th.pltFaceDiameterCm < th.pltOfflineSmallPlateBelowCm && th.pltFaceDiameterCm > 0.0

    fun applyCalibration(anchor: PlateAnchorBox, th: ThresholdConfig): PlateAnchorBox {
        if (!enabled(th) || !OfflinePlateSelector.isOnDeviceAnchor(anchor)) return anchor
        return anchor.copy(isStandard45cm = false, label = LABEL,
            estimatedDiameterCm = th.pltFaceDiameterCm, diameterConfidence = "HIGH")
    }

    /** Uses upright ARGB frames already decoded for D-FINE's motion gate. Do not classify
     * stationary rack plates, cropped discs, or a change plate inside a larger detected plate. */
    fun matchesMovingFace(
        box: RawPlateDetection, width: Int, height: Int, current: IntArray,
        neighbors: List<IntArray>, th: ThresholdConfig
    ): Boolean {
        if (!enabled(th) || !OfflinePlateSelector.isValidPlateGeometry(box, width, height) ||
            current.size != width * height || neighbors.isEmpty()) return false
        if (box.left <= 0.0 || box.top <= 0.0 || box.right >= 1.0 || box.bottom >= 1.0) return false
        val diameter = box.heightFrac * height
        if (diameter < th.pltFaceMinPixels || !diameter.isFinite()) return false
        val cx = (box.left + box.right) * width / 2
        val cy = (box.top + box.bottom) * height / 2
        val step = diameter / GRID
        val model = Signature(width, height, diameter, th)
        // Detector centers can shift toward the far plate. Do not change the tracking box.
        for (i in -CENTER_STEPS..CENTER_STEPS) for (j in -CENTER_STEPS..CENTER_STEPS) {
            val x = cx + i * step
            val y = cy + j * step
            if (!model.matches(current, x, y)) continue
            return neighbors.any { pixels ->
                if (pixels.size != current.size || model.matches(pixels, x, y)) return@any false
                for (u in -SEARCH_X_STEPS..SEARCH_X_STEPS) for (v in -SEARCH_Y_STEPS..SEARCH_Y_STEPS) {
                    if (hypot(u.toDouble(), v.toDouble()) < th.pltFaceMinMotionRatio * GRID) continue
                    if (model.matches(pixels, x + u * step, y + v * step)) return@any true
                }
                false
            }
        }
        return false
    }

    private class Signature(val width: Int, val height: Int, val d: Double, val th: ThresholdConfig) {
        private val reds = IntArray(face.size * RAYS)
        private fun red(p: Int) = (p ushr 16) and 255
        private fun green(p: Int) = (p ushr 8) and 255
        private fun blue(p: Int) = p and 255

        private fun paint(p: Int): Boolean {
            val spread = blue(p) - red(p)
            return spread > th.pltFaceMinChroma && blue(p) - green(p) > th.pltFaceMinChroma / 2 &&
                green(p) - red(p) > th.pltFaceMinGreenRatio * spread
        }

        fun matches(pixels: IntArray, x: Double, y: Double): Boolean {
            val margin = OUTSIDE * d
            if (x < margin || y < margin || x + margin >= width || y + margin >= height) return false
            fun pixel(ray: Int, radius: Double): Int = pixels[
                (y + dy[ray] * radius * d).toInt() * width + (x + dx[ray] * radius * d).toInt()
            ]
            var hubClear = 0
            var rimClear = 0
            var n = 0
            for (ray in 0 until RAYS) {
                if (!paint(pixel(ray, HUB))) hubClear++
                if (!paint(pixel(ray, OUTSIDE))) rimClear++
                for (radius in face) {
                    val p = pixel(ray, radius)
                    if (paint(p)) reds[n++] = red(p)
                }
            }
            if (n == 0 || minOf(hubClear, rimClear) < RAYS * th.pltFaceMinCoverage ||
                n < reds.size * th.pltFaceMinCoverage) return false
            // Local contrast rather than an absolute white cutoff: gym lighting varies.
            reds.sort(0, n)
            val white = reds[n / 2] + th.pltFaceMinChroma
            var printedRays = 0
            var printHits = 0
            var otherHits = 0
            for (ray in 0 until RAYS) {
                var marked = false
                for (k in face.indices) {
                    val p = pixel(ray, face[k])
                    if (minOf(red(p), green(p), blue(p)) <= white) continue
                    if (k in printRings) {
                        printHits++
                        marked = true
                    } else otherHits++
                }
                if (marked) printedRays++
            }
            val printDensity = printHits.toDouble() / (printRings.count() * RAYS)
            val otherDensity = otherHits.toDouble() / ((face.size - printRings.count()) * RAYS)
            return printedRays >= th.pltFaceMinPrintFraction * RAYS &&
                printDensity - otherDensity >= th.pltFaceMinPrintContrast
        }
    }
}
