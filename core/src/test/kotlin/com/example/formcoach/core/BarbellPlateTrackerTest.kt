package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.gemini.SetAnalysisReason
import com.example.formcoach.core.gemini.SetAnalysisSource
import com.example.formcoach.core.gemini.SetTrustCheck
import com.example.formcoach.core.pose.BarbellPlateTracker
import com.example.formcoach.core.pose.RgbFrame
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.core.time.RestCompressionTable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PLT-1..PLT-8: single-frame Gemini plate grounding contract, color-agnostic rotation-invariant barbell plate
 * tracking (tested on bright yellow, red, and dark/black plates, with spinning markings, stationary background
 * decoy plates, and brief occlusion), per-rep speed/ROM/bar-path extraction, and CUE-7 rejection when tracking
 * cannot be trusted.
 */
class BarbellPlateTrackerTest {

    private data class ColorRgb(val r: Int, val g: Int, val b: Int)

    /**
     * Renders a synthetic gym frame containing:
     * - a textured dark-grey background wall/rack with vertical steel uprights,
     * - a stationary decoy plate of the SAME color hanging on the rack to the left (must never hijack tracking!),
     * - a circular barbell plate centered at ([plateCx], [plateCy]) with radius [radiusPx], rotating by
     *   [angleRad] around its hub (as on a spinning barbell sleeve), with radial lettering/stripes.
     */
    private fun renderGymFrame(
        timestampMs: Long,
        w: Int = 200,
        h: Int = 320,
        plateCx: Double,
        plateCy: Double,
        radiusPx: Double = 27.0, // diameter 54 px => 1.2 px/cm for 45 cm plate
        angleRad: Double = 0.0,
        plateColor: ColorRgb = ColorRgb(235, 200, 30),
        bgColor: ColorRgb = ColorRgb(110, 112, 118),
        occludePlate: Boolean = false
    ): RgbFrame {
        val rgb = ByteArray(w * h * 3)
        // Background + vertical rack post
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val p = (row + x) * 3
                val isPost = x in 20..28 || x in 170..178
                val checker = ((x / 8 + y / 8) and 1) * 8
                val r = if (isPost) 60 else (bgColor.r + checker).coerceIn(0, 255)
                val g = if (isPost) 62 else (bgColor.g + checker).coerceIn(0, 255)
                val b = if (isPost) 66 else (bgColor.b + checker).coerceIn(0, 255)
                rgb[p] = r.toByte()
                rgb[p + 1] = g.toByte()
                rgb[p + 2] = b.toByte()
            }
        }
        // Stationary decoy plate of identical color hanging on storage peg at (36, 250)
        drawPlate(rgb, w, h, cx = 36.0, cy = 250.0, radius = radiusPx, angleRad = 0.0, color = plateColor)
        if (!occludePlate) {
            drawPlate(rgb, w, h, cx = plateCx, cy = plateCy, radius = radiusPx, angleRad = angleRad, color = plateColor)
        }
        return RgbFrame(timestampMs, w, h, rgb)
    }

    private fun drawPlate(
        rgb: ByteArray,
        w: Int,
        h: Int,
        cx: Double,
        cy: Double,
        radius: Double,
        angleRad: Double,
        color: ColorRgb
    ) {
        val minX = (cx - radius - 1).toInt().coerceAtLeast(0)
        val maxX = (cx + radius + 1).toInt().coerceAtMost(w - 1)
        val minY = (cy - radius - 1).toInt().coerceAtLeast(0)
        val maxY = (cy + radius + 1).toInt().coerceAtMost(h - 1)
        val ca = cos(angleRad)
        val sa = sin(angleRad)
        for (y in minY..maxY) {
            val dy = y - cy
            val row = y * w
            for (x in minX..maxX) {
                val dx = x - cx
                val dist = hypot(dx, dy)
                if (dist > radius) continue
                val p = (row + x) * 3
                // Center steel hub + rotating lettering stripes
                val rx = dx * ca + dy * sa
                val ry = -dx * sa + dy * ca
                val isHub = dist < radius * 0.22
                // Symmetric embossed plate markings on opposite sides of the hub (like real barbell bumper plates)
                val isStripe = !isHub && dist > radius * 0.55 && dist < radius * 0.85 && abs(ry) < 2.2
                val r = when {
                    isHub -> 150
                    isStripe -> (color.r * 0.35).toInt()
                    else -> color.r
                }
                val g = when {
                    isHub -> 155
                    isStripe -> (color.g * 0.35).toInt()
                    else -> color.g
                }
                val b = when {
                    isHub -> 160
                    isStripe -> (color.b * 0.35).toInt()
                    else -> color.b
                }
                rgb[p] = r.toByte()
                rgb[p + 1] = g.toByte()
                rgb[p + 2] = b.toByte()
            }
        }
    }

    /** Generates 3 clean squat reps (top -> bottom -> top) with known ROM (60 cm) and known upward speed (0.50 m/s). */
    private fun syntheticSquatVideo(
        plateColor: ColorRgb = ColorRgb(235, 200, 30),
        bgColor: ColorRgb = ColorRgb(110, 112, 118),
        spinRadPerRep: Double = 1.6,
        occludeMidRep2: Boolean = false
    ): Triple<List<RgbFrame>, List<AiRepTime>, PlateAnchorBox> {
        val w = 200
        val h = 320
        val radius = 27.0 // diameter = 54 px => scale = 54 / 45 = 1.20 px/cm
        val scale = (2.0 * radius) / 45.0
        val topY = 95.0
        val romCm = 60.0
        val botY = topY + romCm * scale // 167.0 px
        val frames = mutableListOf<RgbFrame>()
        val repWindows = mutableListOf<AiRepTime>()
        var tMs = 0L
        var angle = 0.0
        val dtMs = 33L // ~30 fps
        // 0.5 s stand at top
        repeat(15) {
            frames += renderGymFrame(tMs, w, h, 115.0, topY, radius, angle, plateColor, bgColor)
            tMs += dtMs
        }
        for (repIdx in 0 until 3) {
            val repStart = tMs
            // Eccentric: 1.5 s (45 frames) with 4 cm forward horizontal drift at bottom
            for (k in 0..45) {
                val frac = k / 45.0
                val y = topY + (botY - topY) * frac
                val x = 115.0 + (4.0 * scale) * sin(PI * frac)
                angle += spinRadPerRep / 90.0
                frames += renderGymFrame(tMs, w, h, x, y, radius, angle, plateColor, bgColor)
                tMs += dtMs
            }
            // Concentric: 1.2 s (36 frames) => exact constant upward speed = 0.60 m / 1.20 s = 0.50 m/s!
            for (k in 1..36) {
                val frac = k / 36.0
                val y = botY - (botY - topY) * frac
                val x = 115.0 + (4.0 * scale) * sin(PI * (1.0 - frac))
                angle += spinRadPerRep / 90.0
                val occ = occludeMidRep2 && repIdx == 1 && k in 14..18
                frames += renderGymFrame(tMs, w, h, x, y, radius, angle, plateColor, bgColor, occludePlate = occ)
                tMs += dtMs
            }
            val repEnd = tMs - dtMs
            repWindows += AiRepTime(repStart, repEnd)
            // 0.4 s pause at top
            repeat(12) {
                frames += renderGymFrame(tMs, w, h, 115.0, topY, radius, angle, plateColor, bgColor)
                tMs += dtMs
            }
        }
        // Anchor box at rep 1 bottom (k = 45 => sin(PI) == 0, so plate center is at (115.0, botY))
        val anchorMs = repWindows[0].startMs + 45 * dtMs
        val anchorFrame = frames.minBy { kotlin.math.abs(it.timestampMs - anchorMs) }
        val anchorBox = PlateAnchorBox(
            timestampMs = anchorFrame.timestampMs,
            left = (115.0 - radius) / w,
            top = (botY - radius) / h,
            right = (115.0 + radius) / w,
            bottom = (botY + radius) / h,
            isStandard45cm = true,
            label = "45 cm plate"
        )
        return Triple(frames, repWindows, anchorBox)
    }

    @Test
    fun `PLT-2 PLT-3 color-agnostic rotation-invariant tracker recovers exact ROM, speed and bar path across yellow, red and black plates`() {
        val colors = listOf(
            "yellow" to ColorRgb(235, 200, 30),
            "red" to ColorRgb(210, 42, 42),
            "black_iron" to ColorRgb(24, 24, 28)
        )
        for ((name, color) in colors) {
            val (frames, windows, anchor) = syntheticSquatVideo(plateColor = color, spinRadPerRep = 2.0)
            val (samples, plateH) = BarbellPlateTracker.trackBatch(frames, anchor)
            val mapping = RecordingTimeMapping(
                actualSyncTrimStartMs = 0L,
                storedClipDurationMs = frames.last().timestampMs,
                restCompressionTable = RestCompressionTable.identity(frames.last().timestampMs)
            )
            val result = BarbellPlateTracker.extractReps(
                samples = samples,
                repWindowsRawMs = windows,
                liftType = LiftType.BACK_SQUAT,
                plateHeightPx = plateH,
                isStandard45cm = true,
                timeMapping = mapping
            )
            assertTrue("$name should be usable (reason=${result.rejectionReason})", result.usable)
            assertEquals("$name rep count", 3, result.reps.size)
            assertTrue("$name locked fraction ${result.lockedRepFraction}", result.lockedRepFraction >= 0.95)
            for (rep in result.reps) {
                assertEquals("$name rep ${rep.repIndex} ROM", 60.0, rep.romCm, 3.0)
                assertEquals("$name rep ${rep.repIndex} mean speed", 0.50, rep.meanConcentricVelocityMpS, 0.04)
                assertTrue("$name rep ${rep.repIndex} bar path populated", rep.barPathCm.size >= 20)
                assertEquals("$name rep ${rep.repIndex} horizontal drift", 4.0, rep.maxHorizontalBarDeviationCm, 1.5)
                assertTrue("$name rep ${rep.repIndex} timestamps raw t_rec", rep.phaseTimestamps.lockoutMs > rep.phaseTimestamps.bottomMs!!)
            }
        }
    }

    @Test
    fun `PLT-2 streaming session (backward pre-anchor + forward stream) matches batch tracking`() {
        val (frames, windows, anchor) = syntheticSquatVideo(occludeMidRep2 = true)
        val anchorIdx = frames.indices.minBy { kotlin.math.abs(frames[it].timestampMs - anchor.timestampMs) }
        val session = BarbellPlateTracker.Session(frames[anchorIdx], anchor)
        session.trackBackward(frames.subList(0, anchorIdx))
        for (i in anchorIdx + 1 until frames.size) session.trackForward(frames[i])
        val mapping = RecordingTimeMapping(
            actualSyncTrimStartMs = 0L,
            storedClipDurationMs = frames.last().timestampMs,
            restCompressionTable = RestCompressionTable.identity(frames.last().timestampMs)
        )
        val result = BarbellPlateTracker.extractReps(
            samples = session.allSamples(),
            repWindowsRawMs = windows,
            liftType = LiftType.BACK_SQUAT,
            plateHeightPx = session.boxHeightPx,
            isStandard45cm = true,
            timeMapping = mapping
        )
        assertTrue("brief 5-frame occlusion should interpolate cleanly", result.usable)
        assertEquals(3, result.reps.size)
        for (rep in result.reps) {
            assertEquals(0.50, rep.meanConcentricVelocityMpS, 0.05)
        }
    }

    @Test
    fun `PLT-5 CUE-7 rejects non-standard plate or lost tracking rather than emitting bad numbers`() {
        val (frames, windows, anchor) = syntheticSquatVideo()
        val (samples, plateH) = BarbellPlateTracker.trackBatch(frames, anchor)
        val mapping = RecordingTimeMapping(0L, frames.last().timestampMs, RestCompressionTable.identity(frames.last().timestampMs))

        val nonStandard = BarbellPlateTracker.extractReps(
            samples = samples,
            repWindowsRawMs = windows,
            liftType = LiftType.BACK_SQUAT,
            plateHeightPx = plateH,
            isStandard45cm = false,
            timeMapping = mapping
        )
        assertFalse(nonStandard.usable)
        assertEquals("non_standard_plate", nonStandard.rejectionReason)

        val mostlyUnlocked = samples.mapIndexed { i, s -> if (i % 2 == 0) s.copy(locked = false, confidence = 0.1) else s }
        val lowLock = BarbellPlateTracker.extractReps(
            samples = mostlyUnlocked,
            repWindowsRawMs = windows,
            liftType = LiftType.BACK_SQUAT,
            plateHeightPx = plateH,
            isStandard45cm = true,
            timeMapping = mapping
        )
        assertFalse("50% locked < 70% threshold must be rejected", lowLock.usable)
        assertTrue(lowLock.rejectionReason?.startsWith("low_lock_fraction") == true)
    }

    @Test
    fun `PLT-1 PlateAnchorContract builds schema, parses native box_2d 0 to 1000, and rejects bad boxes`() {
        val payload = PlateAnchorContract.buildRequestPayload(LiftType.DEADLIFT, "AAAA")
        val text = payload.toString()
        assertTrue(text.contains("box_2d"))
        assertTrue(text.contains("is_standard_45cm"))
        assertTrue(text.contains("deadlift"))

        val envelope = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"thought": true, "text": "thinking..."},
                    {"text": "{\"box_2d\":[367,351,519,608],\"is_standard_45cm\":true,\"label\":\"yellow 45cm plate\"}"}
                  ]
                }
              }],
              "usageMetadata": {"promptTokenCount": 1478, "candidatesTokenCount": 72, "thoughtsTokenCount": 213}
            }
        """.trimIndent()
        val (anchor, usage) = PlateAnchorContract.parseEnvelopeReply(envelope, anchorTimestampRawMs = 16_400L)
        assertNotNull(anchor)
        assertEquals(16_400L, anchor!!.timestampMs)
        assertEquals(0.351, anchor.left, 1e-6)
        assertEquals(0.367, anchor.top, 1e-6)
        assertEquals(0.608, anchor.right, 1e-6)
        assertEquals(0.519, anchor.bottom, 1e-6)
        assertTrue(anchor.isStandard45cm)
        assertEquals(1478, usage.promptTokenCount)
        assertEquals(213, usage.thoughtsTokenCount)
        assertEquals(anchor, PlateAnchorContract.decode(PlateAnchorContract.encode(anchor)))

        // Bad boxes rejected
        assertNull(PlateAnchorContract.parseCandidateJson("""{"box_2d":[500,500,400,600],"is_standard_45cm":true}""", 0L))
        assertNull(PlateAnchorContract.parseCandidateJson("""{"box_2d":[100,100,110,110],"is_standard_45cm":true}""", 0L)) // 1% too tiny
        assertNull(PlateAnchorContract.parseCandidateJson("""{"box_2d":[0,0,900,900],"is_standard_45cm":true}""", 0L)) // 90% too huge
        assertNull(PlateAnchorContract.parseCandidateJson("""{"box_2d":[10,20,30]}""", 0L))
        assertNull(PlateAnchorContract.decode("not json"))

        // Anchor timestamp selection
        val rep1 = AiRepTime(startMs = 10_000L, endMs = 14_000L)
        assertEquals(11_800L, PlateAnchorContract.chooseAnchorTimestampRawMs(LiftType.BACK_SQUAT, rep1))
        assertEquals(11_600L, PlateAnchorContract.chooseAnchorTimestampRawMs(LiftType.OVERHEAD_PRESS, rep1))
    }

    @Test
    fun `PLT-4 PLT-8 SetTrustCheck treats PLATE_TRACKED as measured and plt thresholds round-trip`() {
        val verdict = SetTrustCheck.evaluate(
            selectedLift = LiftType.BACK_SQUAT,
            measuredRepCount = 0,
            keptMeasuredRepCount = 6,
            lifterLost = true,
            lifterSeen = true,
            aiReviewed = true,
            aiObservedRepCount = 6,
            aiDetectedLift = LiftType.BACK_SQUAT,
            plateTracked = true
        )
        assertEquals(SetAnalysisSource.PLATE_TRACKED, verdict.source)
        assertEquals(SetAnalysisReason.NONE, verdict.reason)
        assertTrue(verdict.measuredOnDevice)

        assertEquals("gemini-4-hydrogen", ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID)
        assertEquals("gemini-4-hydrogen", ModelAndAppSettings().plateLocatorModelId)
        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(45.0, map["pltStandardPlateDiameterCm"]!!, 1e-9)
        assertEquals(0.45, map["pltMinTrackConfidence"]!!, 1e-9)
        assertEquals(0.70, map["pltMinLockedRepFraction"]!!, 1e-9)
        assertEquals(270.0, map["pltTrackTargetWidthPx"]!!, 1e-9)
        assertEquals(1.0, map["pltEnabled"]!!, 1e-9)
        val updated = ThresholdConfig.fromMap(map + ("pltStandardPlateDiameterCm" to 40.0))
        assertEquals(40.0, updated.pltStandardPlateDiameterCm, 1e-9)
    }
}
