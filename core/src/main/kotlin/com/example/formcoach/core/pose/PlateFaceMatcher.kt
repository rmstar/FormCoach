package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** PLT-23: Measured outer-diameter entry from the owner-verified plate catalog (no image data stored). */
data class PlateCatalogEntry(
    val brand: String,
    val weightLb: Double,
    val diameterCm: Double,
    val visualLabel: String? = null,
    val abstainReason: String? = null
) {
    val isVisuallyIdentified: Boolean get() = visualLabel != null
}

/** PLT-23: Result of a verified moving-face match, with an optional tight plate box when D-FINE included the sleeve. */
data class PlateFaceMatch(
    val label: String,
    val diameterCm: Double,
    val refinedBox: RawPlateDetection? = null
)

/** PLT-15 / PLT-23: positive-only signatures of known plates. A miss says nothing about diameter. */
object PlateFaceMatcher {
    const val LABEL = "on-device Kensui 5 lb (visual)"
    const val LABEL_KENSUI_2_5 = "on-device Kensui 2.5 lb (visual)"

    /**
     * PLT-23: Full 20-plate reference catalog with owner-confirmed outer diameters (Dec 22, 2026; TKO 803OR spec sheet
     * converted at 2.54 cm/in, rounded to 0.1 cm). Only uniquely coloured, single-size painted change plates with zero
     * false positives across all 61 reference photos and saved workout videos carry an active visual matcher; white
     * Kensui 10 vs 1.25 lb and the six TKO 803OR sizes share nearly identical visual appearance once mounted on a sleeve
     * and intentionally abstain rather than guess (CUE-7).
     */
    val KNOWN_CATALOG: List<PlateCatalogEntry> = listOf(
        // Standard 45 cm bumpers
        PlateCatalogEntry("Fringe Sport", 10.0, 45.0),
        PlateCatalogEntry("Fringe Sport", 15.0, 45.0),
        PlateCatalogEntry("Fringe Sport", 25.0, 45.0),
        PlateCatalogEntry("Fringe Sport", 35.0, 45.0),
        PlateCatalogEntry("Fringe Sport", 45.0, 45.0),
        PlateCatalogEntry("Fringe Sport", 55.0, 45.0),
        PlateCatalogEntry("Gopher Power Surge", 45.0, 45.0),
        PlateCatalogEntry("Rogue Hi-Temp", 25.0, 45.0),
        PlateCatalogEntry("PB Extreme", 10.0, 45.0),
        PlateCatalogEntry("PB Extreme", 35.0, 45.0),
        // Kensui fractional / change plates (owner-measured)
        PlateCatalogEntry(
            "Kensui", 10.0, 22.5,
            abstainReason = "Shares solid white face and black lettering with Kensui 1.25 lb; mounted sleeve obscures hub ratio."
        ),
        PlateCatalogEntry("Kensui", 5.0, 20.5, visualLabel = LABEL),
        PlateCatalogEntry("Kensui", 2.5, 17.0, visualLabel = LABEL_KENSUI_2_5),
        PlateCatalogEntry(
            "Kensui", 1.25, 13.0,
            abstainReason = "Shares solid white face and black lettering with Kensui 10 lb; mounted sleeve obscures hub ratio."
        ),
        // TKO 803OR rubber grip plates (spec sheet: 6.30", 7.88", 9.44", 12.5", 14", 15.68")
        PlateCatalogEntry("TKO 803OR", 2.5, 16.0, abstainReason = "Black/red grip design cannot be separated across sizes without OCR."),
        PlateCatalogEntry("TKO 803OR", 5.0, 20.0, abstainReason = "Black/red grip design cannot be separated across sizes without OCR."),
        PlateCatalogEntry("TKO 803OR", 10.0, 24.0, abstainReason = "Black/red grip design cannot be separated across sizes without OCR."),
        PlateCatalogEntry("TKO 803OR", 25.0, 31.8, abstainReason = "Black/red grip design cannot be separated across sizes without OCR."),
        PlateCatalogEntry("TKO 803OR", 35.0, 35.6, abstainReason = "Black/red grip design cannot be separated across sizes without OCR."),
        PlateCatalogEntry("TKO 803OR", 45.0, 39.8, abstainReason = "Black/red grip design cannot be separated across sizes without OCR.")
    )

    // Fixed descriptor coordinates, in plate diameters. The middle four rings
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
    private const val MIN_BLOB_AREA_PX = 120
    private const val MIN_BLOB_HEIGHT_PX = 30
    private const val MIN_BLOB_WIDTH_PX = 14
    private const val MIN_BLOB_TO_BOX_HEIGHT = 0.62
    private const val MAX_BLOB_TO_BOX_HEIGHT = 1.05
    private const val MIN_BLOB_ASPECT = 0.35
    private const val MAX_BLOB_ASPECT = 1.25
    private const val REFINE_BOX_BELOW_RATIO = 0.85

    private fun isValidDiameter(diameterCm: Double, th: ThresholdConfig): Boolean =
        diameterCm.isFinite() && diameterCm > 0.0 &&
            diameterCm >= th.pltOfflineMinPlateCm &&
            diameterCm < th.pltStandardPlateDiameterCm - 0.1

    fun enabled(th: ThresholdConfig): Boolean = isValidDiameter(th.pltFaceDiameterCm, th)

    fun isAnyEnabled(th: ThresholdConfig): Boolean =
        enabled(th) || isValidDiameter(th.pltOfflineKensui25DiameterCm, th)

    /** Returns the active configured diameter (cm) for a persisted visual label, or null if unknown/disabled. */
    fun configuredDiameterForLabel(label: String, th: ThresholdConfig): Double? = when (label) {
        LABEL -> th.pltFaceDiameterCm.takeIf { isValidDiameter(it, th) }
        LABEL_KENSUI_2_5 -> th.pltOfflineKensui25DiameterCm.takeIf { isValidDiameter(it, th) }
        else -> null
    }

    fun applyCalibration(anchor: PlateAnchorBox, th: ThresholdConfig): PlateAnchorBox {
        if (!enabled(th) || !OfflinePlateSelector.isOnDeviceAnchor(anchor)) return anchor
        return anchor.copy(
            isStandard45cm = false,
            label = LABEL,
            estimatedDiameterCm = th.pltFaceDiameterCm,
            diameterConfidence = "HIGH"
        )
    }

    fun applyMatch(anchor: PlateAnchorBox, match: PlateFaceMatch, th: ThresholdConfig): PlateAnchorBox {
        if (!isValidDiameter(match.diameterCm, th) || !OfflinePlateSelector.isOnDeviceAnchor(anchor)) return anchor
        val box = match.refinedBox
        return anchor.copy(
            left = box?.left ?: anchor.left,
            top = box?.top ?: anchor.top,
            right = box?.right ?: anchor.right,
            bottom = box?.bottom ?: anchor.bottom,
            isStandard45cm = false,
            label = match.label,
            estimatedDiameterCm = match.diameterCm,
            diameterConfidence = "HIGH"
        )
    }

    /** PLT-15 backwards-compatible predicate for the blue Kensui 5 lb face. */
    fun matchesMovingFace(
        box: RawPlateDetection,
        width: Int,
        height: Int,
        current: IntArray,
        neighbors: List<IntArray>,
        th: ThresholdConfig
    ): Boolean = identifyMovingFace(box, width, height, current, neighbors, th)?.label == LABEL

    /**
     * PLT-15 / PLT-23: Uses upright ARGB frames already decoded for D-FINE's motion gate.
     * First runs the strict circular box-height check; if that misses and `pltOfflineFaceEllipseEnabled` is on,
     * fits an ellipse to the largest painted connected component inside [box] (handling oblique camera angles
     * and sleeve-padded detector boxes while rejecting tiny change plates sitting inside a 45 cm bumper).
     * Requires displaced confirmation in at least one neighbor frame so stationary rack plates never match.
     */
    fun identifyMovingFace(
        box: RawPlateDetection,
        width: Int,
        height: Int,
        current: IntArray,
        neighbors: List<IntArray>,
        th: ThresholdConfig
    ): PlateFaceMatch? {
        if (!isAnyEnabled(th) || !OfflinePlateSelector.isValidPlateGeometry(box, width, height, th) ||
            current.size != width * height || neighbors.isEmpty()
        ) return null
        if (box.left <= 0.0 || box.top <= 0.0 || box.right >= 1.0 || box.bottom >= 1.0) return null
        val profiles = buildProfiles(th)
        for (profile in profiles) {
            if (matchesCircular(box, width, height, current, neighbors, profile, th)) {
                return PlateFaceMatch(profile.label, profile.diameterCm, refinedBox = null)
            }
            if (th.pltOfflineFaceEllipseEnabled >= 0.5) {
                val refined = matchesEllipseBlob(box, width, height, current, neighbors, profile, th)
                if (refined != null) {
                    return PlateFaceMatch(profile.label, profile.diameterCm, refinedBox = refined.ifDifferent())
                }
            }
        }
        return null
    }

    private data class BlobMatch(val refined: RawPlateDetection?) {
        fun ifDifferent(): RawPlateDetection? = refined
    }

    private class PaintProfile(
        val label: String,
        val diameterCm: Double,
        val isGreen: Boolean,
        val chroma: Double,
        val greenRatio: Double
    ) {
        fun paint(p: Int): Boolean {
            val r = (p ushr 16) and 255
            val g = (p ushr 8) and 255
            val b = p and 255
            return if (!isGreen) {
                val spread = b - r
                spread > chroma && b - g > chroma / 2.0 && g - r > greenRatio * spread
            } else {
                // Bright solid Kensui 2.5 lb green (rejects dark/teal black-marbled Fringe 25 lb bumpers).
                val greenChroma = max(45.0, chroma - 5.0)
                g > 100 && (g - r) > greenChroma && (g - b) > chroma
            }
        }
    }

    private fun buildProfiles(th: ThresholdConfig): List<PaintProfile> {
        val out = ArrayList<PaintProfile>(2)
        if (isValidDiameter(th.pltFaceDiameterCm, th)) {
            out += PaintProfile(LABEL, th.pltFaceDiameterCm, isGreen = false, chroma = th.pltFaceMinChroma, greenRatio = th.pltFaceMinGreenRatio)
        }
        if (isValidDiameter(th.pltOfflineKensui25DiameterCm, th)) {
            out += PaintProfile(LABEL_KENSUI_2_5, th.pltOfflineKensui25DiameterCm, isGreen = true, chroma = th.pltFaceMinChroma, greenRatio = th.pltFaceMinGreenRatio)
        }
        return out
    }

    private fun matchesCircular(
        box: RawPlateDetection,
        width: Int,
        height: Int,
        current: IntArray,
        neighbors: List<IntArray>,
        profile: PaintProfile,
        th: ThresholdConfig
    ): Boolean {
        val diameter = box.heightFrac * height
        if (diameter < th.pltFaceMinPixels || !diameter.isFinite()) return false
        val cx = (box.left + box.right) * width / 2.0
        val cy = (box.top + box.bottom) * height / 2.0
        val step = diameter / GRID
        val r = diameter / 2.0
        val model = Signature(width, height, profile, th, hubMinFrac = th.pltFaceMinCoverage, covMinFrac = th.pltFaceMinCoverage)
        for (i in -CENTER_STEPS..CENTER_STEPS) for (j in -CENTER_STEPS..CENTER_STEPS) {
            val x = cx + i * step
            val y = cy + j * step
            if (!model.matches(current, x, y, r, r)) continue
            return neighbors.any { pixels ->
                if (pixels.size != current.size || model.matches(pixels, x, y, r, r)) return@any false
                for (u in -SEARCH_X_STEPS..SEARCH_X_STEPS) for (v in -SEARCH_Y_STEPS..SEARCH_Y_STEPS) {
                    if (hypot(u.toDouble(), v.toDouble()) < th.pltFaceMinMotionRatio * GRID) continue
                    if (model.matches(pixels, x + u * step, y + v * step, r, r)) return@any true
                }
                false
            }
        }
        return false
    }

    private data class BlobBounds(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val area: Int) {
        val width: Int get() = x1 - x0 + 1
        val height: Int get() = y1 - y0 + 1
        val cx: Double get() = (x0 + x1 + 1) / 2.0
        val cy: Double get() = (y0 + y1 + 1) / 2.0
    }

    private fun largestPaintBlob(
        pixels: IntArray,
        width: Int,
        height: Int,
        rx0: Int,
        ry0: Int,
        rx1: Int,
        ry1: Int,
        profile: PaintProfile
    ): BlobBounds? {
        val x0 = rx0.coerceIn(0, width - 1)
        val y0 = ry0.coerceIn(0, height - 1)
        val x1 = rx1.coerceIn(x0, width - 1)
        val y1 = ry1.coerceIn(y0, height - 1)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        val size = rw * rh
        if (size <= 0 || size > 120_000) return null
        val visited = BooleanArray(size)
        val queue = IntArray(size)
        var best: BlobBounds? = null
        for (ly in 0 until rh) {
            val rowOff = ly * rw
            val imgRow = (y0 + ly) * width
            for (lx in 0 until rw) {
                val idx = rowOff + lx
                if (visited[idx] || !profile.paint(pixels[imgRow + x0 + lx])) continue
                var head = 0
                var tail = 0
                queue[tail++] = idx
                visited[idx] = true
                var minX = lx; var maxX = lx; var minY = ly; var maxY = ly
                while (head < tail) {
                    val cur = queue[head++]
                    val cy = cur / rw
                    val cx = cur - cy * rw
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    if (cx > 0) {
                        val n = cur - 1
                        if (!visited[n] && profile.paint(pixels[(y0 + cy) * width + x0 + cx - 1])) {
                            visited[n] = true; queue[tail++] = n
                        }
                    }
                    if (cx + 1 < rw) {
                        val n = cur + 1
                        if (!visited[n] && profile.paint(pixels[(y0 + cy) * width + x0 + cx + 1])) {
                            visited[n] = true; queue[tail++] = n
                        }
                    }
                    if (cy > 0) {
                        val n = cur - rw
                        if (!visited[n] && profile.paint(pixels[(y0 + cy - 1) * width + x0 + cx])) {
                            visited[n] = true; queue[tail++] = n
                        }
                    }
                    if (cy + 1 < rh) {
                        val n = cur + rw
                        if (!visited[n] && profile.paint(pixels[(y0 + cy + 1) * width + x0 + cx])) {
                            visited[n] = true; queue[tail++] = n
                        }
                    }
                }
                if (tail >= MIN_BLOB_AREA_PX && (best == null || tail > best.area)) {
                    best = BlobBounds(x0 + minX, y0 + minY, x0 + maxX, y0 + maxY, tail)
                }
            }
        }
        return best
    }

    private fun matchesEllipseBlob(
        box: RawPlateDetection,
        width: Int,
        height: Int,
        current: IntArray,
        neighbors: List<IntArray>,
        profile: PaintProfile,
        th: ThresholdConfig
    ): BlobMatch? {
        val bx0 = (box.left * width).toInt()
        val by0 = (box.top * height).toInt()
        val bx1 = (box.right * width).toInt()
        val by1 = (box.bottom * height).toInt()
        val boxH = (box.heightFrac * height).coerceAtLeast(1.0)
        val blob = largestPaintBlob(current, width, height, bx0, by0, bx1, by1, profile) ?: return null
        if (blob.x0 <= 0 || blob.y0 <= 0 || blob.x1 >= width - 1 || blob.y1 >= height - 1) return null
        if (blob.height < MIN_BLOB_HEIGHT_PX || blob.width < MIN_BLOB_WIDTH_PX) return null
        val heightRatio = blob.height / boxH
        if (heightRatio !in MIN_BLOB_TO_BOX_HEIGHT..MAX_BLOB_TO_BOX_HEIGHT) return null
        val aspect = blob.width.toDouble() / blob.height.toDouble()
        if (aspect !in MIN_BLOB_ASPECT..MAX_BLOB_ASPECT) return null
        val rx = blob.width / 2.0
        val ry = blob.height / 2.0
        // Slightly lower hub/coverage requirement (0.58 hub for angled steel sleeve glare, 0.66 cov for oblique 33 px discs);
        // print fraction, print contrast, rim clearance, and displaced-neighbor checks stay strict.
        val hubMin = min(th.pltFaceMinCoverage, 0.58)
        val covMin = min(th.pltFaceMinCoverage, 0.66)
        val model = Signature(width, height, profile, th, hubMinFrac = hubMin, covMinFrac = covMin)
        val matchedCenter = findMatchingCenter(model, current, blob.cx, blob.cy, rx, ry) ?: return null
        val minDispPx = th.pltFaceMinMotionRatio * blob.height
        val padX = (width * 0.14).toInt()
        val padY = (height * 0.25).toInt()
        val confirmed = neighbors.any { pixels ->
            if (pixels.size != current.size || model.matches(pixels, matchedCenter.first, matchedCenter.second, rx, ry)) {
                return@any false
            }
            val nb = largestPaintBlob(pixels, width, height, bx0 - padX, by0 - padY, bx1 + padX, by1 + padY, profile)
                ?: return@any false
            if (abs(nb.height - blob.height) > blob.height * 0.30) return@any false
            val nbAspect = nb.width.toDouble() / nb.height.toDouble()
            if (nbAspect !in MIN_BLOB_ASPECT..MAX_BLOB_ASPECT) return@any false
            val nbCenter = findMatchingCenter(model, pixels, nb.cx, nb.cy, nb.width / 2.0, nb.height / 2.0)
                ?: return@any false
            hypot(nbCenter.first - matchedCenter.first, nbCenter.second - matchedCenter.second) >= minDispPx
        }
        if (!confirmed) return null
        val refined = if (heightRatio < REFINE_BOX_BELOW_RATIO) {
            box.copy(
                left = ((blob.x0 - 1).coerceAtLeast(0)) / width.toDouble(),
                top = ((blob.y0 - 1).coerceAtLeast(0)) / height.toDouble(),
                right = ((blob.x1 + 2).coerceAtMost(width)) / width.toDouble(),
                bottom = ((blob.y1 + 2).coerceAtMost(height)) / height.toDouble()
            )
        } else null
        return BlobMatch(refined)
    }

    private fun findMatchingCenter(
        model: Signature,
        pixels: IntArray,
        cx: Double,
        cy: Double,
        rx: Double,
        ry: Double
    ): Pair<Double, Double>? {
        val sx = (rx / 8.0).coerceAtLeast(0.5)
        val sy = (ry / 8.0).coerceAtLeast(0.5)
        for (i in -CENTER_STEPS..CENTER_STEPS) for (j in -CENTER_STEPS..CENTER_STEPS) {
            val x = cx + i * sx
            val y = cy + j * sy
            if (model.matches(pixels, x, y, rx, ry)) return x to y
        }
        return null
    }

    private class Signature(
        val width: Int,
        val height: Int,
        val profile: PaintProfile,
        val th: ThresholdConfig,
        val hubMinFrac: Double,
        val covMinFrac: Double
    ) {
        private val minCh = IntArray(face.size * RAYS)
        private fun red(p: Int) = (p ushr 16) and 255
        private fun green(p: Int) = (p ushr 8) and 255
        private fun blue(p: Int) = p and 255

        fun matches(pixels: IntArray, x: Double, y: Double, rx: Double, ry: Double): Boolean {
            val dxScale = 2.0 * rx
            val dyScale = 2.0 * ry
            val marginX = OUTSIDE * dxScale
            val marginY = OUTSIDE * dyScale
            if (x < marginX || y < marginY || x + marginX >= width || y + marginY >= height) return false
            fun pixel(ray: Int, radius: Double): Int = pixels[
                (y + dy[ray] * radius * dyScale).toInt() * width + (x + dx[ray] * radius * dxScale).toInt()
            ]
            var hubClear = 0
            var rimClear = 0
            var n = 0
            for (ray in 0 until RAYS) {
                if (!profile.paint(pixel(ray, HUB))) hubClear++
                if (!profile.paint(pixel(ray, OUTSIDE))) rimClear++
                for (radius in face) {
                    val p = pixel(ray, radius)
                    if (profile.paint(p)) minCh[n++] = minOf(red(p), green(p), blue(p))
                }
            }
            if (n == 0 || hubClear < RAYS * hubMinFrac || rimClear < RAYS * covMinFrac ||
                n < minCh.size * covMinFrac
            ) return false
            // Local contrast rather than an absolute white cutoff: gym lighting varies.
            minCh.sort(0, n)
            val white = minCh[n / 2] + th.pltFaceMinChroma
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
