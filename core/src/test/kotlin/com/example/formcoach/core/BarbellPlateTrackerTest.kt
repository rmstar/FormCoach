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
import com.example.formcoach.core.pose.PlateTrackSample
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
        assertEquals(360.0, map["pltSmallPlateTargetWidthPx"]!!, 1e-9)
        assertEquals(12.0, map["pltWaveHysteresisCm"]!!, 1e-9)
        assertEquals(20.0, map["pltWaveMinRepRomCm"]!!, 1e-9)
        assertEquals(0.55, map["pltWaveMinRomFractionOfP75"]!!, 1e-9)
        assertEquals(1.0, map["pltEnabled"]!!, 1e-9)
        val updated = ThresholdConfig.fromMap(
            map + mapOf(
                "pltStandardPlateDiameterCm" to 40.0,
                "pltSmallPlateTargetWidthPx" to 400.0,
                "pltWaveHysteresisCm" to 10.0,
                "pltWaveMinRepRomCm" to 18.0,
                "pltWaveMinRomFractionOfP75" to 0.50
            )
        )
        assertEquals(40.0, updated.pltStandardPlateDiameterCm, 1e-9)
        assertEquals(400.0, updated.pltSmallPlateTargetWidthPx, 1e-9)
        assertEquals(10.0, updated.pltWaveHysteresisCm, 1e-9)
        assertEquals(18.0, updated.pltWaveMinRepRomCm, 1e-9)
        assertEquals(0.50, updated.pltWaveMinRomFractionOfP75, 1e-9)
    }

    @Test
    fun `PLT-9 pure plate-wave segmentation counts 6 bench reps and rejects unrack and rerack`() {
        // Synthetic 30 fps bench trajectory: unrack drop (10 cm) -> 6 full 36 cm reps -> rerack bump (8 cm)
        val scalePxPerCm = 2.0
        val topY = 180.0 // higher in frame = smaller pixel y
        val samples = mutableListOf<PlateTrackSample>()
        var tMs = 1_000L
        fun appendSegment(startCm: Double, endCm: Double, durationMs: Long) {
            val steps = (durationMs / 33L).toInt().coerceAtLeast(1)
            for (s in 0 until steps) {
                val frac = s.toDouble() / steps
                val depthCm = startCm + (endCm - startCm) * (0.5 - 0.5 * kotlin.math.cos(Math.PI * frac))
                samples += PlateTrackSample(
                    timestampMs = tMs,
                    centerX = 120.0,
                    centerY = topY + depthCm * scalePxPerCm,
                    confidence = 0.85,
                    locked = true
                )
                tMs += 33L
            }
        }
        // Rest in rack + small unrack jitter (10 cm < 20 cm min ROM)
        appendSegment(0.0, 0.0, 600L)
        appendSegment(0.0, 10.0, 400L)
        appendSegment(10.0, 0.0, 400L)
        appendSegment(0.0, 0.0, 500L)
        // 6 full reps with progressive fatigue on ascent
        val ascDurations = listOf(750L, 820L, 900L, 1020L, 1180L, 1400L)
        for (ascMs in ascDurations) {
            appendSegment(0.0, 36.0, 1100L)
            appendSegment(36.0, 36.0, 120L)
            appendSegment(36.0, 0.0, ascMs)
            appendSegment(0.0, 0.0, 350L)
        }
        // Small rerack bump
        appendSegment(0.0, 9.0, 350L)
        appendSegment(9.0, 0.0, 400L)

        val anchor = PlateAnchorBox(
            timestampMs = 4_000L, left = 0.3, top = 0.3, right = 0.5, bottom = 0.5,
            isStandard45cm = true, estimatedDiameterCm = 45.0, diameterConfidence = "HIGH"
        )
        val result = BarbellPlateTracker.extractReps(
            samples = samples,
            repWindowsRawMs = emptyList(), // PLT-9: zero Gemini rep_times!
            liftType = LiftType.BENCH_PRESS,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, tMs, RestCompressionTable.identity(tMs)),
            thresholds = ThresholdConfig.DEFAULTS,
            anchorBox = anchor,
            preferWaveSegmentation = true
        )
        assertTrue("Expected usable wave result, got ${result.rejectionReason}", result.usable)
        assertEquals(6, result.reps.size)
        assertEquals("standard_45cm", result.scaleSource)
        assertTrue(result.reps.all { it.romCm in 32.0..40.0 })
        // Progressive fatigue preserved: rep 1 faster than rep 6
        assertTrue(
            "Expected fatigue: rep1=${result.reps.first().meanConcentricVelocityMpS} > rep6=${result.reps.last().meanConcentricVelocityMpS}",
            result.reps.first().meanConcentricVelocityMpS > result.reps.last().meanConcentricVelocityMpS * 1.4
        )
    }

    @Test
    fun `PLT-9 wave segmentation distinguishes floor deadlift from top-down RDL and handles OHP`() {
        val scalePxPerCm = 2.0
        fun buildWave(startBottom: Boolean, repCount: Int, romCm: Double): List<PlateTrackSample> {
            val baseY = if (startBottom) 320.0 else 200.0
            val samples = mutableListOf<PlateTrackSample>()
            var tMs = 1_000L
            fun seg(startOffsetCm: Double, endOffsetCm: Double, ms: Long) {
                val n = (ms / 33L).toInt().coerceAtLeast(1)
                for (i in 0 until n) {
                    val f = i.toDouble() / n
                    val d = startOffsetCm + (endOffsetCm - startOffsetCm) * (0.5 - 0.5 * kotlin.math.cos(Math.PI * f))
                    samples += PlateTrackSample(tMs, 100.0, baseY + d * scalePxPerCm, 0.85, true)
                    tMs += 33L
                }
            }
            seg(0.0, 0.0, 1200L)
            repeat(repCount) {
                if (startBottom) {
                    // Bottom -> up (-romCm) -> back to floor (0)
                    seg(0.0, -romCm, 1000L)
                    seg(-romCm, -romCm, 200L)
                    seg(-romCm, 0.0, 900L)
                    seg(0.0, 0.0, 600L)
                } else {
                    // Top -> down (+romCm) -> back to top (0)
                    seg(0.0, romCm, 1300L)
                    seg(romCm, romCm, 150L)
                    seg(romCm, 0.0, 1000L)
                    seg(0.0, 0.0, 500L)
                }
            }
            return samples
        }

        // Floor Deadlift (starts at bottom)
        val dlSamples = buildWave(startBottom = true, repCount = 3, romCm = 48.0)
        val dlWaves = BarbellPlateTracker.segmentRepsFromTrajectory(dlSamples, LiftType.DEADLIFT, scalePxPerCm)
        assertEquals(3, dlWaves.size)

        // RDL (starts at top, classified as LiftType.DEADLIFT — wave segmenter auto-detects top-start!)
        val rdlSamples = buildWave(startBottom = false, repCount = 5, romCm = 44.0)
        val rdlWaves = BarbellPlateTracker.segmentRepsFromTrajectory(rdlSamples, LiftType.DEADLIFT, scalePxPerCm)
        assertEquals(5, rdlWaves.size)

        // Overhead Press (starts at shoulders/bottom, presses up)
        val ohpSamples = buildWave(startBottom = true, repCount = 4, romCm = 52.0)
        val ohpWaves = BarbellPlateTracker.segmentRepsFromTrajectory(ohpSamples, LiftType.OVERHEAD_PRESS, scalePxPerCm)
        assertEquals(4, ohpWaves.size)
    }

    @Test
    fun `PLT-13 3-tier ruler supports small metal plates and rejects uncalibrated low confidence`() {
        val t = ThresholdConfig.DEFAULTS

        // Tier 1: Standard 45 cm plate -> plateHeightPx / 45.0
        val box45 = PlateAnchorBox(1000L, 0.3, 0.3, 0.5, 0.5, isStandard45cm = true, estimatedDiameterCm = 45.0, diameterConfidence = "HIGH")
        val r1 = BarbellPlateTracker.resolveScalePxPerCm(90, box45, poseScaleInTrackFramePxPerCm = 1.9, poseSizeReliable = true, thresholds = t)
        assertNotNull(r1)
        assertEquals(2.0, r1!!.scalePxPerCm, 1e-6)
        assertEquals("standard_45cm", r1.source)

        // Tier 2: 10 lb metal plate (~23 cm) with HIGH confidence -> 46px / 23cm = 2.0 px/cm
        val box10lb = PlateAnchorBox(1000L, 0.3, 0.3, 0.38, 0.40, isStandard45cm = false, estimatedDiameterCm = 23.0, diameterConfidence = "HIGH")
        val r2 = BarbellPlateTracker.resolveScalePxPerCm(46, box10lb, poseScaleInTrackFramePxPerCm = null, poseSizeReliable = false, thresholds = t)
        assertNotNull(r2)
        assertEquals(2.0, r2!!.scalePxPerCm, 1e-6)
        assertEquals("small_plate_estimated", r2.source)

        // Tier 2 verified: MEDIUM confidence 10 lb plate agrees with steady pose scale -> keeps plate scale
        val box10lbMed = box10lb.copy(diameterConfidence = "MEDIUM")
        val r2Verified = BarbellPlateTracker.resolveScalePxPerCm(46, box10lbMed, poseScaleInTrackFramePxPerCm = 1.9, poseSizeReliable = true, thresholds = t)
        assertNotNull(r2Verified)
        assertEquals(2.0, r2Verified!!.scalePxPerCm, 1e-6)
        assertEquals("small_plate_verified", r2Verified.source)

        // Tier 2 override: MEDIUM confidence 5 lb plate disagrees >35% with steady pose scale -> trusts steady pose scale!
        val box5lbMed = PlateAnchorBox(1000L, 0.3, 0.3, 0.36, 0.38, isStandard45cm = false, estimatedDiameterCm = 18.0, diameterConfidence = "MEDIUM")
        val r2Pose = BarbellPlateTracker.resolveScalePxPerCm(42, box5lbMed, poseScaleInTrackFramePxPerCm = 1.2, poseSizeReliable = true, thresholds = t)
        assertNotNull(r2Pose)
        assertEquals(1.2, r2Pose!!.scalePxPerCm, 1e-6)
        assertEquals("standing_height_override", r2Pose.source)

        // Tier 3: LOW confidence + steady pose scale -> uses pose scale
        val boxLow = PlateAnchorBox(1000L, 0.3, 0.3, 0.35, 0.37, isStandard45cm = false, estimatedDiameterCm = 20.0, diameterConfidence = "LOW")
        val r3 = BarbellPlateTracker.resolveScalePxPerCm(40, boxLow, poseScaleInTrackFramePxPerCm = 2.1, poseSizeReliable = true, thresholds = t)
        assertNotNull(r3)
        assertEquals(2.1, r3!!.scalePxPerCm, 1e-6)
        assertEquals("standing_height_fallback", r3.source)

        // CUE-7: LOW confidence AND unsteady/missing pose scale -> returns null (never fabricate!)
        val rFail = BarbellPlateTracker.resolveScalePxPerCm(40, boxLow, poseScaleInTrackFramePxPerCm = 2.1, poseSizeReliable = false, thresholds = t)
        assertNull(rFail)

        // PlateAnchorContract parses small 5 lb plate box (height 3.2% of frame) + new fields
        val smallJson = """{"box_2d":[410,480,442,508],"is_standard_45cm":false,"estimated_diameter_cm":20.5,"diameter_confidence":"HIGH","label":"small blue 5lb metal change plate"}"""
        val parsedSmall = PlateAnchorContract.parseCandidateJson(smallJson, 5_000L)
        assertNotNull(parsedSmall)
        assertFalse(parsedSmall!!.isStandard45cm)
        assertEquals(20.5, parsedSmall.estimatedDiameterCm!!, 1e-6)
        assertEquals("HIGH", parsedSmall.diameterConfidence)
        assertEquals(parsedSmall, PlateAnchorContract.decode(PlateAnchorContract.encode(parsedSmall)))
    }

    // ---- PLT-9: the 16 s limit applies to the movement, not to the standing time around it ----

    /** Builds a 30 fps plate path from (start depth cm, end depth cm, duration ms) pieces; depth 0 is the top. */
    private fun platePath(scalePxPerCm: Double, pieces: List<Triple<Double, Double, Long>>): List<PlateTrackSample> {
        val topY = 180.0
        val samples = mutableListOf<PlateTrackSample>()
        var tMs = 1_000L
        for ((startCm, endCm, durationMs) in pieces) {
            val steps = (durationMs / 33L).toInt().coerceAtLeast(1)
            for (step in 0 until steps) {
                val frac = step.toDouble() / steps
                val depthCm = startCm + (endCm - startCm) * (0.5 - 0.5 * kotlin.math.cos(Math.PI * frac))
                samples += PlateTrackSample(
                    timestampMs = tMs,
                    centerX = 120.0,
                    centerY = topY + depthCm * scalePxPerCm,
                    confidence = 0.85,
                    locked = true
                )
                tMs += 33L
            }
        }
        return samples
    }

    @Test
    fun `PLT-9 a long stand before the first rep and long pauses do not cost a rep`() {
        // The Nov 30 9:07 PM squat pattern: the lifter stands 14 s under the bar, then does 4 reps with 4.5 s pauses.
        // Turning point to turning point the first cycle spans 18 s; the movement itself lasts about 4 s.
        val scalePxPerCm = 2.0
        val pieces = mutableListOf(Triple(0.0, 0.0, 14_000L))
        repeat(4) {
            pieces += Triple(0.0, 62.0, 2_000L)
            pieces += Triple(62.0, 62.0, 100L)
            pieces += Triple(62.0, 0.0, 2_200L)
            pieces += Triple(0.0, 0.0, 4_500L)
        }
        val samples = platePath(scalePxPerCm, pieces)

        val reps = BarbellPlateTracker.segmentRepsFromTrajectory(samples, LiftType.BACK_SQUAT, scalePxPerCm)
        assertEquals(4, reps.size)
        // The first rep is cut to the movement: it starts after the 14 s stand and lasts about 4.3 s.
        assertTrue("rep 1 starts at ${reps[0].startMs}", reps[0].startMs in 14_500L..15_400L)
        assertTrue("rep 1 lasts ${reps[0].endMs - reps[0].startMs}", (reps[0].endMs - reps[0].startMs) in 3_800L..4_900L)

        // End to end through the tracker's rep extraction: 4 usable reps.
        val endMs = samples.last().timestampMs + 33L
        val result = BarbellPlateTracker.extractReps(
            samples = samples,
            repWindowsRawMs = emptyList(),
            liftType = LiftType.BACK_SQUAT,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, endMs, RestCompressionTable.identity(endMs)),
            thresholds = ThresholdConfig.DEFAULTS,
            anchorBox = PlateAnchorBox(
                timestampMs = 16_000L, left = 0.3, top = 0.3, right = 0.5, bottom = 0.5,
                isStandard45cm = true, estimatedDiameterCm = 45.0, diameterConfidence = "HIGH"
            ),
            preferWaveSegmentation = true
        )
        assertTrue("Expected usable wave result, got ${result.rejectionReason}", result.usable)
        assertEquals(4, result.reps.size)
    }

    @Test
    fun `PLT-9 a movement longer than the limit is still rejected and both duration limits are thresholds`() {
        val scalePxPerCm = 2.0
        // Three normal 40 cm reps, then one "rep" whose descent and ascent take 20.5 s (about 17 s once the slow
        // first and last 2.5 cm are trimmed off), then one more normal rep.
        val slowPieces = mutableListOf(Triple(0.0, 0.0, 1_000L))
        repeat(3) {
            slowPieces += Triple(0.0, 40.0, 1_500L)
            slowPieces += Triple(40.0, 0.0, 1_500L)
            slowPieces += Triple(0.0, 0.0, 1_000L)
        }
        slowPieces += Triple(0.0, 40.0, 10_500L)
        slowPieces += Triple(40.0, 0.0, 10_000L)
        slowPieces += Triple(0.0, 0.0, 1_000L)
        slowPieces += Triple(0.0, 40.0, 1_500L)
        slowPieces += Triple(40.0, 0.0, 1_500L)
        slowPieces += Triple(0.0, 0.0, 1_000L)
        val slow = platePath(scalePxPerCm, slowPieces)
        assertEquals(4, BarbellPlateTracker.segmentRepsFromTrajectory(slow, LiftType.BACK_SQUAT, scalePxPerCm).size)
        val patient = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltWaveMaxRepDurationMs" to 20_000.0))
        assertEquals(5, BarbellPlateTracker.segmentRepsFromTrajectory(slow, LiftType.BACK_SQUAT, scalePxPerCm, patient).size)

        // Three normal reps with a 50 cm dip squeezed into under half a second straight after the second one.
        val fastPieces = mutableListOf(Triple(0.0, 0.0, 1_000L))
        fastPieces += Triple(0.0, 40.0, 1_500L)
        fastPieces += Triple(40.0, 0.0, 1_500L)
        fastPieces += Triple(0.0, 0.0, 1_000L)
        fastPieces += Triple(0.0, 40.0, 1_500L)
        fastPieces += Triple(40.0, 0.0, 1_500L)
        fastPieces += Triple(0.0, 50.0, 231L)
        fastPieces += Triple(50.0, 0.0, 231L)
        fastPieces += Triple(0.0, 40.0, 1_500L)
        fastPieces += Triple(40.0, 0.0, 1_500L)
        fastPieces += Triple(0.0, 0.0, 1_000L)
        val fast = platePath(scalePxPerCm, fastPieces)
        assertEquals(3, BarbellPlateTracker.segmentRepsFromTrajectory(fast, LiftType.BACK_SQUAT, scalePxPerCm).size)
        val jumpy = ThresholdConfig.fromMap(ThresholdConfig.DEFAULTS.toMap() + ("pltWaveMinRepDurationMs" to 200.0))
        assertEquals(4, BarbellPlateTracker.segmentRepsFromTrajectory(fast, LiftType.BACK_SQUAT, scalePxPerCm, jumpy).size)

        val map = ThresholdConfig.DEFAULTS.toMap()
        assertEquals(650.0, map["pltWaveMinRepDurationMs"]!!, 1e-9)
        assertEquals(16_000.0, map["pltWaveMaxRepDurationMs"]!!, 1e-9)
        assertEquals(20_000.0, patient.pltWaveMaxRepDurationMs, 1e-9)
        assertEquals(200.0, jumpy.pltWaveMinRepDurationMs, 1e-9)
    }

    @Test
    fun `PLT-2 Session does not retain RgbFrame buffers across init, trackForward, or trackBackwardChunk`() {
        val w = 200
        val h = 320
        val radius = 27.0
        val frames = (0 until 15).map { i ->
            val t = i * 100L
            val cy = 120.0 + i * 6.0
            val cx = 110.0 + (i % 3) * 1.5
            renderGymFrame(timestampMs = t, w = w, h = h, plateCx = cx, plateCy = cy, radiusPx = radius, angleRad = i * 0.2)
        }
        val anchorIdx = 8
        val anchorCy = 120.0 + anchorIdx * 6.0
        val anchorCx = 110.0 + (anchorIdx % 3) * 1.5
        val anchorBox = PlateAnchorBox(
            timestampMs = frames[anchorIdx].timestampMs,
            left = (anchorCx - radius) / w,
            top = (anchorCy - radius) / h,
            right = (anchorCx + radius) / w,
            bottom = (anchorCy + radius) / h,
            isStandard45cm = true
        )

        // Fresh unshared buffers
        val freshSession = BarbellPlateTracker.Session(frames[anchorIdx], anchorBox, ThresholdConfig.DEFAULTS)
        for (i in (anchorIdx + 1) until frames.size) {
            freshSession.trackForward(frames[i])
        }
        freshSession.trackBackwardChunk(frames.subList(4, anchorIdx))
        freshSession.trackBackwardChunk(frames.subList(0, 4))

        // Reused buffers immediately scrambled after every call
        val reusableFwd = ByteArray(w * h * 3)
        frames[anchorIdx].rgb.copyInto(reusableFwd)
        val pooledSession = BarbellPlateTracker.Session(
            RgbFrame(frames[anchorIdx].timestampMs, w, h, reusableFwd),
            anchorBox,
            ThresholdConfig.DEFAULTS
        )
        reusableFwd.fill(0x7F.toByte())
        for (i in (anchorIdx + 1) until frames.size) {
            frames[i].rgb.copyInto(reusableFwd)
            pooledSession.trackForward(RgbFrame(frames[i].timestampMs, w, h, reusableFwd))
            reusableFwd.fill(if (i % 2 == 0) 0 else -1)
        }
        val chunkPool = Array(4) { ByteArray(w * h * 3) }
        for (slice in listOf(frames.subList(4, anchorIdx), frames.subList(0, 4))) {
            val chunk = slice.mapIndexed { idx, src ->
                src.rgb.copyInto(chunkPool[idx])
                RgbFrame(src.timestampMs, w, h, chunkPool[idx])
            }
            pooledSession.trackBackwardChunk(chunk)
            chunkPool.forEach { it.fill(-1) }
        }

        val expected = freshSession.allSamples()
        val actual = pooledSession.allSamples()
        assertEquals(frames.size, actual.size)
        assertEquals(expected, actual)
    }

    @Test
    fun `PLT-2 stepFrame reuses pmapScratch across full and shrunk ROIs and updates ellOffRoiW`() {
        val w = 200
        val h = 320
        val radius = 27.0
        // Start near the right edge (clipped ROI), move inward to center (full ROI), then return to right edge.
        val cxPath = listOf(165.0, 160.0, 150.0, 138.0, 124.0, 110.0, 100.0, 100.0, 100.0, 102.0, 98.0, 110.0, 125.0, 142.0, 158.0, 166.0)
        val frames = cxPath.mapIndexed { i, cx ->
            renderGymFrame(timestampMs = i * 66L, w = w, h = h, plateCx = cx, plateCy = 160.0, radiusPx = radius)
        }
        val anchorBox = PlateAnchorBox(
            timestampMs = 0L,
            left = (cxPath[0] - radius) / w,
            top = (160.0 - radius) / h,
            right = (cxPath[0] + radius) / w,
            bottom = (160.0 + radius) / h,
            isStandard45cm = true
        )
        val session = BarbellPlateTracker.Session(frames[0], anchorBox, ThresholdConfig.DEFAULTS)
        assertEquals(0, session.pmapAllocCount)

        session.trackForward(frames[1])
        val edgeRoiW = session.ellOffRoiW
        val allocAfterEdge = session.pmapAllocCount
        assertEquals(1, allocAfterEdge)

        // Move into center (index 2..6) so ROI grows to full unclipped width.
        for (i in 2..6) session.trackForward(frames[i])
        val centerRoiW = session.ellOffRoiW
        val allocAtCenter = session.pmapAllocCount
        assertTrue("expected center ROI ($centerRoiW) > edge ROI ($edgeRoiW)", centerRoiW > edgeRoiW)
        assertTrue("expected pmapScratch to grow only when ROI expands ($allocAtCenter)", allocAtCenter in 2..5)

        // Additional centered frames and shrinking back toward the right edge must allocate 0 new pmapScratch arrays.
        for (i in 7 until frames.size) session.trackForward(frames[i])
        assertEquals(allocAtCenter, session.pmapAllocCount)
        assertTrue("expected shrunk ROI (${session.ellOffRoiW}) < center ROI ($centerRoiW)", session.ellOffRoiW < centerRoiW)
    }

    @Test
    fun `PLT-2 template stats skip update when occluded and trackBackward resets cleanly for both nccSteps`() {
        for (radius in listOf(12.0, 27.0)) { // radius 12 -> nccStep=1 (<=900 px), radius 27 -> nccStep=2 (>900 px)
            val w = 200
            val h = 320
            val anchorBox = PlateAnchorBox(
                timestampMs = 500L,
                left = (115.0 - radius) / w,
                top = (150.0 - radius) / h,
                right = (115.0 + radius) / w,
                bottom = (150.0 + radius) / h,
                isStandard45cm = true
            )
            val anchor = renderGymFrame(500L, w, h, plateCx = 115.0, plateCy = 150.0, radiusPx = radius, angleRad = 0.0)
            val session = BarbellPlateTracker.Session(anchor, anchorBox, ThresholdConfig.DEFAULTS)
            assertEquals(1, session.fwdTmplUpdateCount)
            assertEquals(1, session.bwdTmplUpdateCount)

            // Strongly locked forward frame with slight spin updates template stats once.
            val locked = session.trackForward(renderGymFrame(566L, w, h, plateCx = 116.0, plateCy = 153.0, radiusPx = radius, angleRad = 0.15))
            assertTrue("radius=$radius expected score >= 0.62, got ${locked.confidence}", locked.confidence >= 0.62)
            assertEquals(2, session.fwdTmplUpdateCount)

            // Occluded frame must not trigger template-stats recomputation.
            session.trackForward(renderGymFrame(632L, w, h, plateCx = 116.0, plateCy = 156.0, radiusPx = radius, occludePlate = true))
            assertEquals(2, session.fwdTmplUpdateCount)

            // Calling trackBackward twice after bwdTmpl mutates must reset stats and return identical samples.
            val preFrames = (0 until 5).map { i ->
                renderGymFrame(
                    timestampMs = i * 100L,
                    w = w,
                    h = h,
                    plateCx = 115.0 - (5 - i) * 0.5,
                    plateCy = 150.0 - (5 - i) * 3.0,
                    radiusPx = radius,
                    angleRad = -(5 - i) * 0.15
                )
            }
            session.trackBackward(preFrames)
            val firstRun = session.allSamples()
            val bwdUpdatesAfterFirst = session.bwdTmplUpdateCount
            assertTrue("radius=$radius expected bwd template updates > 2, got $bwdUpdatesAfterFirst", bwdUpdatesAfterFirst > 2)

            session.trackBackward(preFrames)
            val secondRun = session.allSamples()
            assertEquals("radius=$radius repeated trackBackward must match identically", firstRun, secondRun)
        }
    }

    @Test
    fun `PLT-3 plateau thresholds are surfaced under Plate Tracking, round-trip, and disable at zero`() {
        val defaults = ThresholdConfig.DEFAULTS
        assertEquals(0.88, defaults.pltWavePlateauMinRomFraction, 1e-9)
        assertEquals(6.0, defaults.pltWavePlateauMaxVelCmPerS, 1e-9)
        assertEquals(0.20, defaults.pltWavePlateauHoldSec, 1e-9)
        val expectedUnits = mapOf(
            "pltWavePlateauMinRomFraction" to "ratio",
            "pltWavePlateauMaxVelCmPerS" to "cm/s",
            "pltWavePlateauHoldSec" to "s"
        )
        for ((key, unit) in expectedUnits) {
            val desc = ThresholdConfig.DESCRIPTORS.single { it.key == key }
            assertEquals("Plate Tracking", desc.section)
            assertEquals(unit, desc.unit)
        }
        val custom = ThresholdConfig.fromMap(
            defaults.toMap() + mapOf(
                "pltWavePlateauMinRomFraction" to 0.90,
                "pltWavePlateauMaxVelCmPerS" to 4.5,
                "pltWavePlateauHoldSec" to 0.25
            )
        )
        assertEquals(0.90, custom.pltWavePlateauMinRomFraction, 1e-9)
        assertEquals(4.5, custom.pltWavePlateauMaxVelCmPerS, 1e-9)
        assertEquals(0.25, custom.pltWavePlateauHoldSec, 1e-9)

        // Setting any of the three to 0.0 restores legacy global-extremum behavior (includes brace spike).
        val pieces = listOf(
            Triple(0.0, 0.0, 500L),
            Triple(0.0, 65.0, 1_800L),
            Triple(65.0, 0.0, 1_600L),
            Triple(0.0, 2.5, 3_500L),   // standing rest dipping 2.5 cm below lockout
            Triple(2.5, -4.0, 600L),    // pre-rep breath/brace spike +4 cm above lockout
            Triple(-4.0, 65.0, 1_800L),
            Triple(65.0, 0.0, 1_600L),
            Triple(0.0, 0.0, 500L)
        )
        val samples = platePath(2.0, pieces)
        val endMs = samples.last().timestampMs + 33L
        for (disableKey in expectedUnits.keys) {
            val disabled = defaults.withOverride(disableKey, 0.0)
            val res = BarbellPlateTracker.extractReps(
                samples = samples,
                liftType = LiftType.BACK_SQUAT,
                plateHeightPx = 90,
                isStandard45cm = true,
                timeMapping = RecordingTimeMapping(0L, endMs, RestCompressionTable.identity(endMs)),
                thresholds = disabled,
                preferWaveSegmentation = true
            )
            assertEquals(2, res.reps.size)
            assertTrue("expected legacy Up Time > 4.5s when $disableKey=0, got ${res.reps[0].durations.concentricSec}", res.reps[0].durations.concentricSec > 4.5)
        }
    }

    @Test
    fun `PLT-3 squat standing rest with pre-rep brace spike moves into pauseAfterSec and preserves monotonic Up Time`() {
        // Mirrors Dec 25 set 163: 3 reps slowing from 1.5s -> 1.9s -> 2.4s ascent, with 4 s standing rests
        // dipping 2.5 cm and bracing +4 cm right before reps 1, 2, and 3.
        val pieces = listOf(
            Triple(-4.0, -4.0, 300L),   // early stand tall peak before rep 1
            Triple(-4.0, 0.0, 500L),
            Triple(0.0, 2.0, 4_500L),   // 4.5 s opening stand
            Triple(2.0, 0.0, 400L),
            // Rep 1 (fast ascent: 1.5 s)
            Triple(0.0, 65.0, 1_700L),
            Triple(65.0, 65.0, 150L),
            Triple(65.0, 0.0, 1_500L),
            // Rest + brace spike before Rep 2
            Triple(0.0, 2.5, 3_600L),
            Triple(2.5, -4.0, 600L),
            Triple(-4.0, 0.0, 200L),
            // Rep 2 (medium ascent: 1.9 s)
            Triple(0.0, 65.0, 1_700L),
            Triple(65.0, 65.0, 150L),
            Triple(65.0, 0.0, 1_900L),
            // Rest + brace spike before Rep 3
            Triple(0.0, 2.5, 3_600L),
            Triple(2.5, -4.0, 600L),
            Triple(-4.0, 0.0, 200L),
            // Rep 3 (slow ascent: 2.4 s, immediate finish)
            Triple(0.0, 65.0, 1_700L),
            Triple(65.0, 65.0, 150L),
            Triple(65.0, 0.0, 2_400L),
            Triple(0.0, 0.0, 600L)
        )
        val samples = platePath(2.0, pieces)
        val endMs = samples.last().timestampMs + 33L
        val res = BarbellPlateTracker.extractReps(
            samples = samples,
            liftType = LiftType.BACK_SQUAT,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, endMs, RestCompressionTable.identity(endMs)),
            preferWaveSegmentation = true
        )
        assertTrue("expected usable result, got ${res.rejectionReason}", res.usable)
        assertEquals(3, res.reps.size)
        val r1 = res.reps[0]
        val r2 = res.reps[1]
        val r3 = res.reps[2]
        assertTrue("R1 Up Time should exclude rest, got ${r1.durations.concentricSec}", r1.durations.concentricSec in 0.9..2.0)
        assertTrue("R2 Up Time should exclude rest, got ${r2.durations.concentricSec}", r2.durations.concentricSec in 1.2..2.4)
        assertTrue("R3 Up Time should exclude rest, got ${r3.durations.concentricSec}", r3.durations.concentricSec in 1.6..2.9)
        assertTrue("Up Time should increase as speed slows: ${r1.durations.concentricSec}, ${r2.durations.concentricSec}, ${r3.durations.concentricSec}",
            r1.durations.concentricSec < r2.durations.concentricSec && r2.durations.concentricSec < r3.durations.concentricSec)
        assertTrue("R1 Down Time should exclude 4.5 s opening stand, got ${r1.durations.eccentricSec}", r1.durations.eccentricSec in 1.0..2.4)
        assertTrue("R1 pauseAfterSec should capture ~4 s rest, got ${r1.durations.pauseAfterSec}", r1.durations.pauseAfterSec >= 3.0)
        assertTrue("R2 pauseAfterSec should capture ~4 s rest, got ${r2.durations.pauseAfterSec}", r2.durations.pauseAfterSec >= 3.0)
        for (rep in res.reps) {
            assertTrue("ROM should ignore +4 cm brace spike, got ${rep.romCm}", rep.romCm in 62.0..67.5)
            val pt = rep.phaseTimestamps
            assertTrue(pt.repStartMs <= pt.bottomMs!!)
            assertTrue(pt.bottomMs!! <= pt.concentricStartMs)
            assertTrue(pt.concentricStartMs <= pt.lockoutMs)
            assertTrue(pt.lockoutMs <= pt.repEndMs)
        }
    }

    @Test
    fun `PLT-3 RDL last-rep re-rack shrug does not depress mean velocity or inflate ROM`() {
        val pieces = listOf(
            Triple(0.0, 0.0, 400L),
            // Rep 1 (40 cm RDL, 0.9 s ascent)
            Triple(0.0, 40.0, 1_300L),
            Triple(40.0, 0.0, 900L),
            Triple(0.0, 0.0, 500L),
            // Rep 2 (identical 40 cm RDL, 0.9 s ascent, then 1.3 s lockout plateau + 5 cm re-rack shrug)
            Triple(0.0, 40.0, 1_300L),
            Triple(40.0, 0.0, 900L),
            Triple(0.0, 0.2, 1_300L),
            Triple(0.2, -5.0, 700L),
            Triple(-5.0, -5.0, 300L)
        )
        val samples = platePath(2.0, pieces)
        val endMs = samples.last().timestampMs + 33L
        val res = BarbellPlateTracker.extractReps(
            samples = samples,
            liftType = LiftType.DEADLIFT,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, endMs, RestCompressionTable.identity(endMs)),
            preferWaveSegmentation = true
        )
        assertTrue(res.usable)
        assertEquals(2, res.reps.size)
        val r1 = res.reps[0]
        val r2 = res.reps[1]
        assertEquals(r1.romCm, r2.romCm, 2.0)
        assertEquals(r1.meanConcentricVelocityMpS, r2.meanConcentricVelocityMpS, 0.08)
        assertTrue("R2 Up Time should stay near 0.9 s, got ${r2.durations.concentricSec}", r2.durations.concentricSec < 1.3)
    }

    @Test
    fun `PLT-3 plateau trimmer ignores mid-rep sticking point and steady grinder finish above 88 pct`() {
        // Sticking point: 0.4 s stall at 55% ROM (depth 27 cm of 60 cm), then finish smoothly to depth 0.
        val stickySamples = platePath(
            2.0,
            listOf(
                Triple(0.0, 0.0, 300L),
                Triple(0.0, 60.0, 1_500L),
                Triple(60.0, 27.0, 700L),
                Triple(27.0, 27.0, 400L),
                Triple(27.0, 0.0, 800L),
                Triple(0.0, 0.0, 500L)
            )
        )
        val stickyEnd = stickySamples.last().timestampMs + 33L
        val sticky = BarbellPlateTracker.extractReps(
            samples = stickySamples,
            liftType = LiftType.BACK_SQUAT,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, stickyEnd, RestCompressionTable.identity(stickyEnd)),
            preferWaveSegmentation = true
        )
        assertEquals(1, sticky.reps.size)
        assertTrue("sticking point must not cut ROM early, got ${sticky.reps[0].romCm}", sticky.reps[0].romCm >= 57.5)

        // Linear steady grinder above 88% at 10 cm/s (> 6 cm/s threshold): last 10 cm takes 1.0 s.
        val ts = LongArray(60) { it * 50L }
        val y = DoubleArray(60) { i ->
            when {
                i < 20 -> i * 3.0                  // 0 -> 60 cm (60 cm/s)
                i < 40 -> 60.0 + (i - 20) * 0.5    // 60 -> 70 cm (10 cm/s linear grinder)
                else -> 70.0                       // locked out plateau
            }
        }
        val idx = BarbellPlateTracker.findPlateauIndex(ts, y, midIdx = 0, boundIdx = 59, goingUp = true, thresholds = ThresholdConfig.DEFAULTS)
        assertTrue("10 cm/s grinder must finish to 70 cm, stopped at idx=$idx y=${y[idx]}", y[idx] >= 69.5)
    }

    @Test
    fun `PLT-3 bottom-first OHP trims front-rack pause before J-hook drop and keeps deadlift intact`() {
        // OHP: depth 50 = front rack, depth 0 = overhead lockout, depth 55 = J-hooks after 2.5 s rack pause.
        val ohpSamples = platePath(
            2.0,
            listOf(
                Triple(55.0, 50.0, 400L),
                Triple(50.0, 50.0, 2_000L),
                Triple(50.0, 0.0, 900L),
                Triple(0.0, 50.0, 1_100L),
                Triple(50.0, 50.0, 2_500L),
                Triple(50.0, 55.0, 600L),
                Triple(55.0, 55.0, 300L)
            )
        )
        val ohpEnd = ohpSamples.last().timestampMs + 33L
        val ohp = BarbellPlateTracker.extractReps(
            samples = ohpSamples,
            liftType = LiftType.OVERHEAD_PRESS,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, ohpEnd, RestCompressionTable.identity(ohpEnd)),
            preferWaveSegmentation = true
        )
        assertEquals(1, ohp.reps.size)
        val rep = ohp.reps[0]
        assertTrue("OHP Down Time should exclude 2.5 s rack pause, got ${rep.durations.eccentricSec}", rep.durations.eccentricSec < 1.6)
        assertTrue("OHP Up Time should exclude 2.0 s pre-press rack pause, got ${rep.durations.concentricSec}", rep.durations.concentricSec < 1.4)
        assertTrue("OHP ROM should stay near 50 cm, got ${rep.romCm}", rep.romCm in 48.0..52.0)

        // Clean 2-rep floor deadlift stays intact with pauseAfterSec capturing the 3 s floor reset.
        val dlSamples = platePath(
            2.0,
            listOf(
                Triple(54.0, 54.0, 500L),
                Triple(54.0, 0.0, 2_000L),
                Triple(0.0, 54.0, 1_600L),
                Triple(54.0, 54.0, 3_000L),
                Triple(54.0, 0.0, 2_100L),
                Triple(0.0, 54.0, 1_600L),
                Triple(54.0, 54.0, 500L)
            )
        )
        val dlEnd = dlSamples.last().timestampMs + 33L
        val dl = BarbellPlateTracker.extractReps(
            samples = dlSamples,
            liftType = LiftType.DEADLIFT,
            plateHeightPx = 90,
            isStandard45cm = true,
            timeMapping = RecordingTimeMapping(0L, dlEnd, RestCompressionTable.identity(dlEnd)),
            preferWaveSegmentation = true
        )
        assertEquals(2, dl.reps.size)
        assertTrue("DL R1 Up Time ${dl.reps[0].durations.concentricSec}", dl.reps[0].durations.concentricSec in 1.2..2.0)
        assertTrue("DL R1 pause ${dl.reps[0].durations.pauseAfterSec}", dl.reps[0].durations.pauseAfterSec >= 2.4)
    }
}
