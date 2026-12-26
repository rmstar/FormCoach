package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.gemini.PlateSizeResult
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.core.pose.PlateFaceMatcher
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRD PLT-13, PLT-15, PLT-16, PLT-23, GEM-19, CUE-7, Section 0 #3 (M_PSZ3, ADR 18):
 * Verifies the `pltCloudVisualSizingEnabled` Settings toggle, model fallback chain (excluding Flash),
 * brand-free box-guided sizing request payload (`MEDIA_RESOLUTION_HIGH`, `ThinkingLevel.LOW`,
 * `cacheControl.mode = OFF`), reply parsing/validation, `isUnverifiedOnDeviceAnchor` eligibility gate,
 * `applyCloudVisualSize` box-preserving merge, `withCurrentRuler` preservation, and the 2% fast path.
 */
class CloudVisualPlateSizingTest {

    private fun sampleAnchor(
        label: String = OfflinePlateSelector.STANDARD_PLATE_LABEL,
        isStandard45cm: Boolean = true,
        estimatedDiameterCm: Double? = if (isStandard45cm) 45.0 else null,
        confidence: String = if (isStandard45cm) "HIGH" else "LOW"
    ) = PlateAnchorBox(
        timestampMs = 4_320L,
        left = 0.25,
        top = 0.30,
        right = 0.45,
        bottom = 0.55,
        isStandard45cm = isStandard45cm,
        label = label,
        estimatedDiameterCm = estimatedDiameterCm,
        diameterConfidence = confidence
    )

    private fun wrapEnvelope(
        candidateJson: String,
        thoughtText: String? = null,
        promptTokens: Int = 1_480,
        candidatesTokens: Int = 44,
        thoughtsTokens: Int = 190
    ): String {
        val escaped = JsonPrimitive(candidateJson).toString()
        val thoughtPart = thoughtText?.let { """{"thought":true,"text":${JsonPrimitive(it)}},""" }.orEmpty()
        return """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      $thoughtPart
                      {"text": $escaped}
                    ]
                  }
                }
              ],
              "usageMetadata": {
                "promptTokenCount": $promptTokens,
                "candidatesTokenCount": $candidatesTokens,
                "thoughtsTokenCount": $thoughtsTokens
              }
            }
        """.trimIndent()
    }

    @Test
    fun `Section 0 #3 pltCloudVisualSizingEnabled defaults to 1, round-trips, and lives under Plate Tracking`() {
        assertEquals(1.0, ThresholdConfig.DEFAULTS.pltCloudVisualSizingEnabled, 1e-9)
        assertTrue(ThresholdConfig.DEFAULTS.cloudVisualPlateSizingEnabled)

        val disabled = ThresholdConfig.fromMap(
            ThresholdConfig.DEFAULTS.toMap() + ("pltCloudVisualSizingEnabled" to 0.0)
        )
        assertEquals(0.0, disabled.pltCloudVisualSizingEnabled, 1e-9)
        assertFalse(disabled.cloudVisualPlateSizingEnabled)
        assertEquals(0.0, disabled.toMap()["pltCloudVisualSizingEnabled"] ?: -1.0, 1e-9)

        val desc = ThresholdConfig.DESCRIPTORS.first { it.key == "pltCloudVisualSizingEnabled" }
        assertEquals("Plate Tracking", desc.section)
        assertEquals(1.0, desc.defaultValue, 1e-9)
    }

    @Test
    fun `sizingCandidateModels returns plateLocator then debrief, trimmed and deduplicated, without Flash`() {
        val defaults = PlateAnchorContract.sizingCandidateModels(
            ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID,
            ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID
        )
        assertEquals(listOf("gemini-4-hydrogen", "gemini-helium"), defaults)
        assertFalse("Flash must never be included in sizing fallback", defaults.any { it.contains("flash") })

        assertEquals(
            listOf("gemini-4-hydrogen"),
            PlateAnchorContract.sizingCandidateModels(" gemini-4-hydrogen ", "gemini-4-hydrogen")
        )
        assertEquals(
            listOf("gemini-helium"),
            PlateAnchorContract.sizingCandidateModels("   ", " gemini-helium ")
        )
        assertEquals(emptyList<String>(), PlateAnchorContract.sizingCandidateModels("", "  "))
    }

    @Test
    fun `buildSizingRequestPayload sets HIGH media resolution, LOW thinking, cacheControl OFF, box coords, and zero brand names`() {
        val anchor = sampleAnchor()
        val payload = PlateAnchorContract.buildSizingRequestPayload(LiftType.BENCH_PRESS, anchor, "QUJD")

        assertEquals("OFF", payload["cacheControl"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        val genCfg = payload["generationConfig"]!!.jsonObject
        assertEquals("LOW", genCfg["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals("application/json", genCfg["responseMimeType"]!!.jsonPrimitive.content)
        val schema = genCfg["responseSchema"]!!.jsonObject
        val required = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf("is_standard_45cm", "estimated_diameter_cm", "diameter_confidence", "label"),
            required
        )
        assertFalse("Sizing schema must not request box_2d", schema["properties"]!!.jsonObject.containsKey("box_2d"))

        val parts = payload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals(2, parts.size)
        val imgPart = parts[0].jsonObject
        assertEquals("image/jpeg", imgPart["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
        assertEquals("QUJD", imgPart["inlineData"]!!.jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals("MEDIA_RESOLUTION_HIGH", imgPart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)

        val prompt = parts[1].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("Prompt should reference bench press", prompt.contains("bench press"))
        assertTrue("Prompt should reference cyan rectangle", prompt.contains("cyan rectangle"))
        assertTrue("Prompt should carry 0..1000 coords", prompt.contains("[ymin=300, xmin=250, ymax=550, xmax=450]"))
        assertTrue("Prompt should reference 5.0 cm sleeve", prompt.contains("5.0 cm"))

        val lower = payload.toString().lowercase()
        for (brand in listOf("kensui", "tko", "rogue", "fringe", "york", "gopher", "troy")) {
            assertFalse("Sizing payload must stay brand-free (found '$brand')", lower.contains(brand))
        }
        assertFalse(
            "Sizing payload must stay brand-free (found standalone 'cap')",
            Regex("\\bcap\\b").containsMatchIn(lower)
        )
    }

    @Test
    fun `parseSizingEnvelopeReply accepts HIGH and MEDIUM, ignores thought parts, snaps 45 cm, and rejects invalid replies`() {
        val (small, usage) = PlateAnchorContract.parseSizingEnvelopeReply(
            wrapEnvelope(
                candidateJson = """{"is_standard_45cm":false,"estimated_diameter_cm":22.5,"diameter_confidence":"high","label":"  10 lb   white change plate "}""",
                thoughtText = """{"is_standard_45cm":true,"estimated_diameter_cm":45.0,"diameter_confidence":"HIGH","label":"wrong"}"""
            )
        )
        assertNotNull(small)
        assertFalse(small!!.isStandard45cm)
        assertEquals(22.5, small.estimatedDiameterCm, 1e-6)
        assertEquals("HIGH", small.diameterConfidence)
        assertEquals("10 lb white change plate", small.label)
        assertEquals(1_480, usage.promptTokenCount)
        assertEquals(44, usage.candidatesTokenCount)
        assertEquals(190, usage.thoughtsTokenCount)

        // is_standard_45cm = true snaps diameter (e.g. 44.5) to exact standard 45.0 cm
        val snapped = PlateAnchorContract.parseSizingCandidateJson(
            """{"is_standard_45cm":true,"estimated_diameter_cm":44.5,"diameter_confidence":"MEDIUM","label":"bumper"}"""
        )
        assertNotNull(snapped)
        assertTrue(snapped!!.isStandard45cm)
        assertEquals(45.0, snapped.estimatedDiameterCm, 1e-6)
        assertEquals("MEDIUM", snapped.diameterConfidence)

        // Bounds exact edges (10.0 and 48.0) accepted
        assertNotNull(
            PlateAnchorContract.parseSizingCandidateJson(
                """{"is_standard_45cm":false,"estimated_diameter_cm":10.0,"diameter_confidence":"MEDIUM","label":"micro"}"""
            )
        )
        assertNotNull(
            PlateAnchorContract.parseSizingCandidateJson(
                """{"is_standard_45cm":false,"estimated_diameter_cm":48.0,"diameter_confidence":"HIGH","label":"oversize"}"""
            )
        )

        // Rejected cases (CUE-7)
        val rejected = listOf(
            """{"is_standard_45cm":false,"estimated_diameter_cm":22.5,"diameter_confidence":"LOW","label":"blurry"}""",
            """{"is_standard_45cm":false,"estimated_diameter_cm":9.9,"diameter_confidence":"HIGH","label":"too small"}""",
            """{"is_standard_45cm":false,"estimated_diameter_cm":48.1,"diameter_confidence":"HIGH","label":"too big"}""",
            """{"is_standard_45cm":false,"estimated_diameter_cm":"NaN","diameter_confidence":"HIGH","label":"nan"}""",
            """{"estimated_diameter_cm":22.5,"diameter_confidence":"HIGH","label":"missing bool"}""",
            """{"is_standard_45cm":"maybe","estimated_diameter_cm":22.5,"diameter_confidence":"HIGH","label":"bad bool"}""",
            """not json at all"""
        )
        for (bad in rejected) {
            assertNull("Expected rejection for: $bad", PlateAnchorContract.parseSizingCandidateJson(bad))
        }
        val (nullRes, usageOnLow) = PlateAnchorContract.parseSizingEnvelopeReply(
            wrapEnvelope("""{"is_standard_45cm":false,"estimated_diameter_cm":22.5,"diameter_confidence":"LOW","label":"occluded"}""")
        )
        assertNull(nullRes)
        assertEquals(1_480, usageOnLow.promptTokenCount)
    }

    @Test
    fun `isUnverifiedOnDeviceAnchor gates only unverified D-FINE picks and skips PlateFaceMatcher, manual, cloud, and cloud-sized`() {
        assertTrue(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor("on-device 45cm plate")))
        assertTrue(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor("on-device small plate (~24 cm)", false, 24.0, "MEDIUM")))
        assertTrue(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor(OfflinePlateSelector.STANDING_HEIGHT_LABEL, false, null, "LOW")))
        assertTrue(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor("on-device plate (uncalibrated)", false, null, "LOW")))

        assertFalse(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor(PlateFaceMatcher.LABEL, false, 20.5, "HIGH")))
        assertFalse(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor(PlateFaceMatcher.LABEL_KENSUI_2_5, false, 17.0, "HIGH")))
        assertFalse(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor("manual 20.5cm plate", false, 20.5, "HIGH")))
        assertFalse(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor("cloud 45cm bumper", true, 45.0, "HIGH")))
        assertFalse(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(sampleAnchor("cloud-sized 23cm plate (10 lb change)", false, 22.5, "HIGH")))
        assertTrue(OfflinePlateSelector.isCloudSizedAnchor(sampleAnchor("cloud-sized 23cm plate (10 lb change)", false, 22.5, "HIGH")))
        assertFalse(OfflinePlateSelector.isCloudSizedAnchor(sampleAnchor("on-device 45cm plate")))
    }

    @Test
    fun `applyCloudVisualSize preserves exact D-FINE box, rounds non-45cm, snaps near-45cm, and survives withCurrentRuler`() {
        val raw = sampleAnchor()
        val small = OfflinePlateSelector.applyCloudVisualSize(
            raw,
            PlateSizeResult(false, 22.54, "HIGH", "10 lb white change plate")
        )
        assertNotNull(small)
        assertEquals(raw.timestampMs, small!!.timestampMs)
        assertEquals(raw.left, small.left, 0.0)
        assertEquals(raw.top, small.top, 0.0)
        assertEquals(raw.right, small.right, 0.0)
        assertEquals(raw.bottom, small.bottom, 0.0)
        assertFalse(small.isStandard45cm)
        assertEquals(22.5, small.estimatedDiameterCm!!, 1e-6)
        assertEquals("HIGH", small.diameterConfidence)
        assertEquals("cloud-sized 23cm plate (10 lb white change plate)", small.label)
        assertTrue(OfflinePlateSelector.isCloudSizedAnchor(small))
        assertFalse(OfflinePlateSelector.isUnverifiedOnDeviceAnchor(small))
        assertEquals(
            "withCurrentRuler must leave cloud-sized anchors untouched",
            small,
            OfflinePlateSelector.withCurrentRuler(small, poseScaleNormPerCm = 0.005, poseSizeReliable = true)
        )

        // Blank description omits parentheses
        val noDesc = OfflinePlateSelector.applyCloudVisualSize(
            raw,
            PlateSizeResult(false, 39.8, "MEDIUM", "   ")
        )!!
        assertEquals(39.8, noDesc.estimatedDiameterCm!!, 1e-6)
        assertEquals("cloud-sized 40cm plate", noDesc.label)

        // Near-45 cm (44.5, 46.0) and > 44.9 snap cleanly to 45.0 cm so BarbellPlateTracker accepts them
        for (d in listOf(44.5, 44.95, 46.0)) {
            val snapped = OfflinePlateSelector.applyCloudVisualSize(
                raw,
                PlateSizeResult(false, d, "HIGH", "bumper")
            )!!
            assertTrue("Expected $d to snap to standard 45 cm", snapped.isStandard45cm)
            assertEquals(45.0, snapped.estimatedDiameterCm!!, 1e-6)
            assertEquals("cloud-sized 45cm plate (bumper)", snapped.label)
        }
        val flagSnapped = OfflinePlateSelector.applyCloudVisualSize(
            raw,
            PlateSizeResult(true, 43.2, "HIGH", "45 cm plate")
        )!!
        assertTrue(flagSnapped.isStandard45cm)
        assertEquals(45.0, flagSnapped.estimatedDiameterCm!!, 1e-6)

        // Rejects non-eligible anchors, LOW confidence, and out-of-range diameters
        assertNull(
            OfflinePlateSelector.applyCloudVisualSize(
                sampleAnchor(PlateFaceMatcher.LABEL, false, 20.5, "HIGH"),
                PlateSizeResult(false, 22.5, "HIGH", "10 lb")
            )
        )
        assertNull(
            OfflinePlateSelector.applyCloudVisualSize(
                sampleAnchor("manual 20cm plate", false, 20.0, "HIGH"),
                PlateSizeResult(false, 22.5, "HIGH", "10 lb")
            )
        )
        assertNull(
            OfflinePlateSelector.applyCloudVisualSize(
                raw,
                PlateSizeResult(false, 22.5, "LOW", "uncertain")
            )
        )
        assertNull(
            OfflinePlateSelector.applyCloudVisualSize(
                raw,
                PlateSizeResult(false, 52.0, "HIGH", "too large")
            )
        )
    }

    @Test
    fun `matchesDiameterWithinTolerance distinguishes 2 percent fast path from re-track and uncalibrated anchors`() {
        val old45 = sampleAnchor("on-device 45cm plate", true, 45.0, "HIGH")
        val new45 = sampleAnchor("cloud-sized 45cm plate", true, 45.0, "HIGH")
        val new442 = sampleAnchor("cloud-sized 44cm plate", false, 44.2, "HIGH")
        val new225 = sampleAnchor("cloud-sized 23cm plate", false, 22.5, "HIGH")
        val uncal = sampleAnchor(OfflinePlateSelector.STANDING_HEIGHT_LABEL, false, null, "LOW")

        assertTrue(OfflinePlateSelector.matchesDiameterWithinTolerance(old45, new45))
        assertTrue(OfflinePlateSelector.matchesDiameterWithinTolerance(old45, new442)) // 0.8/45 = 1.78% <= 2%
        assertFalse(OfflinePlateSelector.matchesDiameterWithinTolerance(old45, new225))
        assertFalse(OfflinePlateSelector.matchesDiameterWithinTolerance(uncal, new45))
        assertFalse(OfflinePlateSelector.matchesDiameterWithinTolerance(old45, uncal))
    }
}
