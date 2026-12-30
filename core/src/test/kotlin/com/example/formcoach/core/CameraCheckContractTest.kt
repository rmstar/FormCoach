package com.example.formcoach.core

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.gemini.CameraAngleAssessment
import com.example.formcoach.core.gemini.CameraCheckContract
import com.example.formcoach.core.gemini.CameraCheckRequest
import com.example.formcoach.core.gemini.CameraCheckResult
import com.example.formcoach.core.gemini.CameraFramingIssue
import com.example.formcoach.core.pose.TrackingCheck
import com.example.formcoach.core.pose.TrackingCheckVerdict
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCheckContractTest {

    @Test
    fun `golden request payload sets MEDIUM resolution, LOW thinking, schema, and cacheControl OFF`() {
        val payload = CameraCheckContract.buildRequestPayload(LiftType.BENCH_PRESS, "AQIDBA==")

        // GEM-19 / ADR 12: opt out of paid cache writes on single-frame requests.
        val cacheControl = payload["cacheControl"]?.jsonObject
        assertEquals("OFF", cacheControl?.get("mode")?.jsonPrimitive?.content)

        // Single user turn with inline JPEG + explicit mediaResolution + text prompt.
        val contents = payload["contents"]!!.jsonArray
        assertEquals(1, contents.size)
        val turn = contents[0].jsonObject
        assertEquals("user", turn["role"]?.jsonPrimitive?.content)
        val parts = turn["parts"]!!.jsonArray
        assertEquals(2, parts.size)

        val imagePart = parts[0].jsonObject
        assertEquals("image/jpeg", imagePart["inlineData"]!!.jsonObject["mimeType"]?.jsonPrimitive?.content)
        assertEquals("AQIDBA==", imagePart["inlineData"]!!.jsonObject["data"]?.jsonPrimitive?.content)
        assertEquals(
            MediaResolution.MEDIUM.apiValue,
            imagePart["mediaResolution"]!!.jsonObject["level"]?.jsonPrimitive?.content
        )

        val prompt = parts[1].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(prompt.contains("bench press"))
        assertTrue(prompt.contains("35–55 degrees"))
        assertTrue(prompt.contains("lifter_visible=true"))

        // generationConfig: LOW thinking, JSON MIME type, all 7 required fields.
        val gen = payload["generationConfig"]!!.jsonObject
        assertEquals(ThinkingLevel.LOW.apiValue, gen["thinkingConfig"]!!.jsonObject["thinkingLevel"]?.jsonPrimitive?.content)
        assertEquals("application/json", gen["responseMimeType"]?.jsonPrimitive?.content)
        val schema = gen["responseSchema"]!!.jsonObject
        assertEquals("OBJECT", schema["type"]?.jsonPrimitive?.content)
        val required = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf(
                "lifter_visible",
                "angle_assessment",
                "framing_issue",
                "post_set_review_usable",
                "plate_visible",
                "blocking_detail",
                "spoken_adjustment"
            ),
            required
        )
    }

    @Test
    fun `prompt adapts guidance for each lift type`() {
        assertTrue(CameraCheckContract.buildPrompt(LiftType.BACK_SQUAT).contains("back squat"))
        assertTrue(CameraCheckContract.buildPrompt(LiftType.DEADLIFT).contains("75–90 degree side view"))
        assertTrue(CameraCheckContract.buildPrompt(LiftType.OVERHEAD_PRESS).contains("headroom"))
    }

    @Test
    fun `parseEnvelopeReply parses valid JSON, skips thought parts, sanitizes text, and extracts usage`() {
        val raw = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"thought": true, "text": "thinking about bench framing"},
                    {"text": "{\"lifter_visible\":true,\"angle_assessment\":\"too_straight_on\",\"framing_issue\":\"head_hidden\",\"post_set_review_usable\":true,\"plate_visible\":false,\"blocking_detail\":\"**near plates**   block   shoulder\",\"spoken_adjustment\":\"Move `phone`   closer   and higher\"}"}
                  ]
                }
              }],
              "usageMetadata": {
                "promptTokenCount": 740,
                "candidatesTokenCount": 58,
                "thoughtsTokenCount": 112,
                "cachedContentTokenCount": 0
              }
            }
        """.trimIndent()
        val (result, usage) = CameraCheckContract.parseEnvelopeReply(raw)
        assertNotNull(result)
        result!!
        assertTrue(result.lifterVisible)
        assertEquals(CameraAngleAssessment.TOO_STRAIGHT_ON, result.angleAssessment)
        assertEquals(CameraFramingIssue.HEAD_HIDDEN, result.framingIssue)
        assertTrue(result.postSetReviewUsable)
        assertFalse(result.plateVisible)
        assertEquals("near plates block shoulder", result.blockingDetail)
        assertEquals("Move phone closer and higher", result.spokenAdjustment)
        assertEquals(740, usage.promptTokenCount)
        assertEquals(58, usage.candidatesTokenCount)
        assertEquals(112, usage.thoughtsTokenCount)
    }

    @Test
    fun `parseEnvelopeReply returns null result on malformed, empty, missing fields, wrong types, or invalid enums`() {
        assertNull(CameraCheckContract.parseEnvelopeReply("not json").first)
        assertNull(CameraCheckContract.parseEnvelopeReply("{}").first)
        assertNull(CameraCheckContract.parseEnvelopeReply("""{"candidates":[{"content":{"parts":[{"text":""}]}}]}""").first)
        // Missing required boolean
        assertNull(
            CameraCheckContract.parseCandidateJson(
                """{"angle_assessment":"GOOD","framing_issue":"NONE","post_set_review_usable":true,"plate_visible":true,"blocking_detail":"","spoken_adjustment":""}"""
            )
        )
        // String instead of boolean
        assertNull(
            CameraCheckContract.parseCandidateJson(
                """{"lifter_visible":"true","angle_assessment":"GOOD","framing_issue":"NONE","post_set_review_usable":true,"plate_visible":true,"blocking_detail":"","spoken_adjustment":""}"""
            )
        )
        // Unknown angle enum
        assertNull(
            CameraCheckContract.parseCandidateJson(
                """{"lifter_visible":true,"angle_assessment":"OVERHEAD","framing_issue":"NONE","post_set_review_usable":true,"plate_visible":true,"blocking_detail":"","spoken_adjustment":""}"""
            )
        )
        // Unknown framing_issue enum
        assertNull(
            CameraCheckContract.parseCandidateJson(
                """{"lifter_visible":true,"angle_assessment":"GOOD","framing_issue":"BLURRY","post_set_review_usable":true,"plate_visible":true,"blocking_detail":"","spoken_adjustment":""}"""
            )
        )
        // Truncated JSON
        assertNull(CameraCheckContract.parseCandidateJson("""{"lifter_visible":true,"""))
    }

    @Test
    fun `formatSpokenResult enforces CUE-7 guardrails across empty, usable, unusable, and straight-on bench`() {
        // Confirmed empty frame uses standard NO_LIFTER_MESSAGE
        val empty = CameraCheckResult(
            lifterVisible = false,
            angleAssessment = CameraAngleAssessment.UNKNOWN,
            framingIssue = CameraFramingIssue.NONE,
            postSetReviewUsable = false,
            plateVisible = false
        )
        assertEquals(TrackingCheck.NO_LIFTER_MESSAGE, CameraCheckContract.formatSpokenResult(empty, LiftType.BENCH_PRESS))

        // Usable with disallowed live-tracking claim stripped -> never equals GOOD_MESSAGE
        val falselyClaimedGood = CameraCheckResult(
            lifterVisible = true,
            angleAssessment = CameraAngleAssessment.GOOD,
            framingIssue = CameraFramingIssue.TOO_FAR,
            postSetReviewUsable = true,
            plateVisible = true,
            spokenAdjustment = "Tracking looks good, live tracking is working great!"
        )
        val formattedClaim = CameraCheckContract.formatSpokenResult(falselyClaimedGood, LiftType.BENCH_PRESS)
        assertNotEquals(TrackingCheck.GOOD_MESSAGE, formattedClaim)
        assertFalse(formattedClaim.contains("Tracking looks good", ignoreCase = true))
        assertEquals("${CameraCheckContract.USABLE_PREFIX} Move the camera closer.", formattedClaim)

        // Straight-on bench with edge-on plates appends 45-degree plate note without duplicating
        val straightBench = CameraCheckResult(
            lifterVisible = true,
            angleAssessment = CameraAngleAssessment.TOO_STRAIGHT_ON,
            framingIssue = CameraFramingIssue.HEAD_HIDDEN,
            postSetReviewUsable = true,
            plateVisible = false,
            spokenAdjustment = ""
        )
        val formattedBench = CameraCheckContract.formatSpokenResult(straightBench, LiftType.BENCH_PRESS)
        assertEquals(
            "${CameraCheckContract.USABLE_PREFIX} ${CameraCheckContract.BENCH_STRAIGHT_ON_PLATE_NOTE}",
            formattedBench
        )

        // If model adjustment already mentions 45 and plates, do not duplicate BENCH_STRAIGHT_ON_PLATE_NOTE
        val straightBenchWithModelNote = straightBench.copy(
            spokenAdjustment = "Move 45 degrees to the side so the plates show clearly."
        )
        assertEquals(
            "${CameraCheckContract.USABLE_PREFIX} Move 45 degrees to the side so the plates show clearly.",
            CameraCheckContract.formatSpokenResult(straightBenchWithModelNote, LiftType.BENCH_PRESS)
        )

        // Unusable framing with occluded detail
        val occluded = CameraCheckResult(
            lifterVisible = true,
            angleAssessment = CameraAngleAssessment.GOOD,
            framingIssue = CameraFramingIssue.OCCLUDED,
            postSetReviewUsable = false,
            plateVisible = true,
            blockingDetail = "the rack upright covers your torso"
        )
        assertEquals(
            "${CameraCheckContract.UNUSABLE_PREFIX} Shift the camera slightly: the rack upright covers your torso.",
            CameraCheckContract.formatSpokenResult(occluded, LiftType.BACK_SQUAT)
        )

        // Deterministic fallbacks for remaining angles/issues
        assertTrue(
            CameraCheckContract.formatSpokenResult(
                CameraCheckResult(true, CameraAngleAssessment.TOO_SIDE_ON, CameraFramingIssue.NONE, true, true),
                LiftType.BENCH_PRESS
            ).contains("45 degrees toward your feet")
        )
        assertTrue(
            CameraCheckContract.formatSpokenResult(
                CameraCheckResult(true, CameraAngleAssessment.GOOD, CameraFramingIssue.HEAD_HIDDEN, true, true),
                LiftType.BENCH_PRESS
            ).contains("slightly higher")
        )
        assertTrue(
            CameraCheckContract.formatSpokenResult(
                CameraCheckResult(true, CameraAngleAssessment.GOOD, CameraFramingIssue.CUT_OFF, false, true),
                LiftType.OVERHEAD_PRESS
            ).contains("full body")
        )
    }

    @Test
    fun `shouldRunCloudFallback gates strictly on NO_LIFTER, toggle, key, uploadPolicy != NEVER, and internet`() {
        val t = ThresholdConfig.DEFAULTS
        val wifiOnly = ModelAndAppSettings(uploadPolicy = UploadPolicy.WIFI_ONLY)
        val never = ModelAndAppSettings(uploadPolicy = UploadPolicy.NEVER)

        // Eligible on NO_LIFTER with WIFI_ONLY and internet (matches Ask AI text policy)
        assertTrue(CameraCheckContract.shouldRunCloudFallback(TrackingCheckVerdict.NO_LIFTER, t, wifiOnly, true, true))

        // Blocked on every other verdict
        for (v in TrackingCheckVerdict.entries) {
            if (v == TrackingCheckVerdict.NO_LIFTER) continue
            assertFalse(
                "Expected false for verdict $v",
                CameraCheckContract.shouldRunCloudFallback(v, t, wifiOnly, true, true)
            )
        }

        // Blocked when disabled, missing key, NEVER policy, or offline
        assertFalse(
            CameraCheckContract.shouldRunCloudFallback(
                TrackingCheckVerdict.NO_LIFTER,
                t.withOverride("frmCloudCameraCheckEnabled", 0.0),
                wifiOnly,
                true,
                true
            )
        )
        assertFalse(CameraCheckContract.shouldRunCloudFallback(TrackingCheckVerdict.NO_LIFTER, t, wifiOnly, false, true))
        assertFalse(CameraCheckContract.shouldRunCloudFallback(TrackingCheckVerdict.NO_LIFTER, t, never, true, true))
        assertFalse(CameraCheckContract.shouldRunCloudFallback(TrackingCheckVerdict.NO_LIFTER, t, wifiOnly, true, false))
    }

    @Test
    fun `candidateModels defaults to Helium then Hydrogen and deduplicates cleanly`() {
        assertEquals(
            listOf("gemini-helium", "gemini-4-hydrogen"),
            CameraCheckContract.candidateModels()
        )
        assertEquals(
            listOf("custom-a", "gemini-4-hydrogen", "gemini-helium"),
            CameraCheckContract.candidateModels("custom-a", "gemini-4-hydrogen", "gemini-helium")
        )
        assertEquals(
            listOf("gemini-helium"),
            CameraCheckContract.candidateModels("  gemini-helium ", "", "gemini-helium")
        )
        assertEquals(
            listOf(ModelAndAppSettings.DEFAULT_CAMERA_CHECK_MODEL_ID),
            CameraCheckContract.candidateModels(" ", "", "  ")
        )
    }

    @Test
    fun `effectiveMaxEdgePx, effectiveTimeoutMs, and request equality clamp and compare bytes`() {
        assertEquals(768, CameraCheckContract.effectiveMaxEdgePx(ThresholdConfig.DEFAULTS))
        assertEquals(
            CameraCheckContract.MIN_MAX_EDGE_PX,
            CameraCheckContract.effectiveMaxEdgePx(ThresholdConfig.DEFAULTS.withOverride("frmCameraCheckMaxEdgePx", 64.0))
        )
        assertEquals(
            CameraCheckContract.MAX_MAX_EDGE_PX,
            CameraCheckContract.effectiveMaxEdgePx(ThresholdConfig.DEFAULTS.withOverride("frmCameraCheckMaxEdgePx", 4000.0))
        )
        assertEquals(10_000L, CameraCheckContract.effectiveTimeoutMs(ThresholdConfig.DEFAULTS))
        assertEquals(
            CameraCheckContract.MIN_TIMEOUT_MS,
            CameraCheckContract.effectiveTimeoutMs(ThresholdConfig.DEFAULTS.withOverride("frmCameraCheckTimeoutSec", 0.2))
        )

        val a = CameraCheckRequest(LiftType.BENCH_PRESS, "gemini-helium", byteArrayOf(1, 2, 3), 5_000L)
        val b = CameraCheckRequest(LiftType.BENCH_PRESS, "gemini-helium", byteArrayOf(1, 2, 3), 5_000L)
        val c = CameraCheckRequest(LiftType.BENCH_PRESS, "gemini-helium", byteArrayOf(1, 2, 4), 5_000L)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }
}
