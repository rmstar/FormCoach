package com.example.formcoach

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticLiftGenerator
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CoachReportDto
import com.example.formcoach.core.gemini.KinematicJsonBuilder
import com.example.formcoach.core.gemini.OverallQuality
import com.example.formcoach.core.gemini.PoseFpsStats
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.rules.RulesEngine
import com.example.formcoach.core.state.SetLocalizer
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.core.time.RecordingTimeMapping
import com.example.formcoach.gemini.DebriefMode
import com.example.formcoach.gemini.DebriefRequest
import com.example.formcoach.gemini.FakeGeminiBehavior
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FollowUpRequest
import com.example.formcoach.gemini.FollowUpRequestPayloadBuilder
import com.example.formcoach.gemini.GeminiRequestPayloadBuilder
import com.example.formcoach.gemini.PostRepEnrichmentRequest
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.gemini.RecordingGeminiClient
import com.example.formcoach.gemini.RulesOnlyReportBuilder
import com.example.formcoach.pipeline.ExtractedPhaseStill
import com.example.formcoach.pipeline.VideoProcessor
import java.io.File
import java.net.SocketTimeoutException
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * PRD Section 15.2 (#3 Gemini Contract Tests & Golden Request Test):
 * Verifies GEM-1..5, GEM-8, GEM-15..19, explicit videoMetadata.fps, mediaResolution, thinkingLevel,
 * responseSchema propertyOrdering, prefix cache ordering, schema repair retries, HTTP 429/500/timeout
 * fallbacks, and RecordingGeminiClient / FakeGeminiClient contracts.
 */
class GeminiContractIntegrationTest {

    private lateinit var tempDir: File
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Before
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "gemini_contract_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    /** S2S-2: the set before the sample set, as its AI review described it. */
    private val samplePreviousSet = com.example.formcoach.core.gemini.PreviousSetContext(
        setId = 41L,
        minutesBefore = 8.0,
        load = 120.0,
        loadUnitsSymbol = "kg",
        repCount = 5,
        summary = "Solid bar path, slight hip rise on rep 3.",
        issues = listOf(com.example.formcoach.core.gemini.PreviousSetIssue("DL-7", "Hips rising before the chest", listOf(3))),
        nextSetFocus = "Push the floor away."
    )

    private fun buildSampleDebriefRequest(
        mode: DebriefMode = DebriefMode.DEEP,
        samplingFps: Int = 8,
        agenticVideoMode: Boolean = false,
        clipDurationMs: Long = 18_000L,
        previousSet: com.example.formcoach.core.gemini.PreviousSetContext? = samplePreviousSet
    ): DebriefRequest {
        val spec = SyntheticSetSpec(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            repCount = 2,
            injectedFaults = listOf(FaultInjection("DL-7", 1.85, setOf(2)))
        )
        val localized = SetLocalizer.localizeAndSegment(
            rawFrames = SyntheticLiftGenerator.generateRawFrames(spec),
            liftType = LiftType.DEADLIFT,
            overrideScalePxPerCm = spec.scalePxPerCm
        )
        val ruleEval = RulesEngine.evaluateSet(
            reps = localized.stateMachineSnapshot.completedReps,
            liftType = LiftType.DEADLIFT,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm
        )
        val mapping = RecordingTimeMapping(
            actualSyncTrimStartMs = 1500L,
            storedClipDurationMs = clipDurationMs
        )
        val kinematicPayload = KinematicJsonBuilder.buildPayload(
            liftType = LiftType.DEADLIFT,
            variant = LiftVariant.CONVENTIONAL,
            load = 120.0,
            units = LoadUnits.KG,
            nearSide = localized.nearSide,
            scalePxPerCm = localized.scalePxPerCm,
            poseFpsStats = PoseFpsStats(30.0, 28.0),
            segmentedReps = localized.stateMachineSnapshot.completedReps,
            ruleEvaluation = ruleEval,
            timeMapping = mapping
        )
        val videoFile = File(tempDir, "trimmed_clip.mp4")
        VideoProcessor.writeSyntheticTestMp4IfNeeded(videoFile)

        val stills = listOf(
            ExtractedPhaseStill(
                repNumber = 1,
                phaseIndex = 0,
                phaseLabel = "setup_start",
                rawTimestampMs = 2000L,
                jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
                widthPx = 640,
                heightPx = 360
            )
        )

        return DebriefRequest(
            setId = 42L,
            liftType = LiftType.DEADLIFT,
            mode = mode,
            modelId = if (mode == DebriefMode.DEEP) {
                ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID
            } else {
                ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID
            },
            samplingFps = samplingFps,
            videoMediaResolution = MediaResolution.LOW,
            keyframeMediaResolution = MediaResolution.MEDIUM,
            thinkingLevel = ThinkingLevel.LOW,
            agenticVideoMode = agenticVideoMode,
            trimmedVideoFile = videoFile,
            phaseStills = stills,
            kinematicPayload = kinematicPayload,
            kinematicJson = KinematicJsonBuilder.buildJsonString(kinematicPayload),
            timeMapping = mapping,
            ruleEvaluation = ruleEval,
            segmentedReps = localized.stateMachineSnapshot.completedReps,
            previousSet = previousSet
        )
    }

    @Test
    fun `S2S-2 the request body describes the previous set exactly once, or says there is none`() {
        fun textParts(request: DebriefRequest): List<String> =
            GeminiRequestPayloadBuilder.buildGenerateContentJson(request)["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
                .mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
        val header = com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER
        val none = com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder.NO_PREVIOUS_SET_LINE
        fun count(texts: List<String>, needle: String): Int = texts.sumOf { Regex(Regex.escape(needle)).findAll(it).count() }

        // With a previous set: its section is in the request once (until 2026-12-11 earlier sets were sent twice,
        // once as a part of their own and once in the set context).
        val withPrevious = textParts(buildSampleDebriefRequest())
        assertEquals(1, count(withPrevious, header))
        assertEquals(1, count(withPrevious, "Recorded 8 min before this set | Load: 120.0 kg | Reps: 5"))
        assertEquals(1, count(withPrevious, "DL-7 \"Hips rising before the chest\" on rep 3"))
        assertEquals(1, count(withPrevious, "Solid bar path, slight hip rise on rep 3."))
        assertEquals(0, count(withPrevious, none))
        assertEquals(0, count(withPrevious, "PREVIOUS SET SUMMARIES FOR CONTINUITY"))
        assertEquals(0, count(withPrevious, "CONTINUITY: PREVIOUS"))
        // It is in the set context (the last part), while the fixed instructions sit once in systemInstruction.
        assertTrue(withPrevious.last().contains(header))
        assertFalse(withPrevious.any { it == com.example.formcoach.core.gemini.GeminiContract.buildStaticCoachingPrefix() })

        // Without one: the request says so, once, and carries nothing about any other set.
        val withoutPrevious = textParts(buildSampleDebriefRequest(previousSet = null))
        assertEquals(1, count(withoutPrevious, header))
        assertEquals(1, count(withoutPrevious, none))
        assertTrue(withoutPrevious.last().contains(none))
        assertFalse(withoutPrevious.last().contains("Recorded "))
        assertFalse(withoutPrevious.last().contains("Its summary"))
        assertFalse(withoutPrevious.any { it == com.example.formcoach.core.gemini.GeminiContract.buildStaticCoachingPrefix() })
    }

    @Test
    fun `Golden Gemini request test verifies GEM-1 GEM-3 GEM-5 GEM-15 GEM-16 GEM-17 and GEM-19`() {
        // 1. Deep debrief static mode (gemini-helium default, 8 fps, LOW video resolution, MEDIUM stills, LOW thinking)
        val deepReq = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8, agenticVideoMode = false)
        assertEquals(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, deepReq.modelId)
        assertEquals("gemini-helium", deepReq.modelId)
        val payload = GeminiRequestPayloadBuilder.buildGenerateContentJson(deepReq)

        // GEM-19 (M_COST1): Fixed coaching text sent once in systemInstruction (not duplicated in contents),
        // with one worked reference case and cacheControl.mode = OFF.
        val sysPrefix = payload["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0]
            .jsonObject["text"]!!.jsonPrimitive.content
        assertEquals(com.example.formcoach.core.gemini.GeminiContract.buildStaticCoachingPrefix(), sysPrefix)
        assertTrue(sysPrefix.contains("WORKED REFERENCE CASE #1:"))
        assertFalse(sysPrefix.contains("WORKED REFERENCE CASE #2:"))
        assertTrue(sysPrefix.length in 28_000..36_000)
        assertEquals("OFF", payload["cacheControl"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        val parts = payload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertFalse(
            "Static coaching text must not be repeated inside user parts",
            parts.any { it.jsonObject["text"]?.jsonPrimitive?.content == sysPrefix }
        )

        // GEM-3 / AGENTS.md Rule 5: Explicit videoMetadata.fps = 8 and Part.mediaResolution.level = MEDIA_RESOLUTION_LOW
        val videoPart = parts.first { it.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "video/mp4" }.jsonObject
        assertEquals(8, videoPart["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())
        assertEquals("MEDIA_RESOLUTION_LOW", videoPart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)
        assertNull(videoPart["mediaProcessing"])

        // GEM-3: Keyframe still uses Part.mediaResolution.level = MEDIA_RESOLUTION_MEDIUM
        val stillPart = parts.first { it.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "image/jpeg" }.jsonObject
        assertEquals("MEDIA_RESOLUTION_MEDIUM", stillPart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)

        // GEM-16 & GEM-17: generationConfig has thinkingLevel = LOW and responseSchema with "summary" first in propertyOrdering
        val genCfg = payload["generationConfig"]!!.jsonObject
        assertEquals("application/json", genCfg["responseMimeType"]!!.jsonPrimitive.content)
        assertEquals("MEDIA_RESOLUTION_LOW", genCfg["mediaResolution"]!!.jsonPrimitive.content)
        assertEquals("LOW", genCfg["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
        val propOrdering = genCfg["responseSchema"]!!.jsonObject["propertyOrdering"]!!.jsonArray
        assertEquals("summary", propOrdering.first().jsonPrimitive.content)

        // 2. Quick debrief Flash mode (GEM-5: gemini-3.8-flash with the SAME video + schema contract, 5 fps for 75s clip)
        val flashReq = buildSampleDebriefRequest(
            mode = DebriefMode.FLASH,
            samplingFps = ModelAndAppSettings().effectiveSamplingFps(75.0),
            agenticVideoMode = false,
            clipDurationMs = 75_000L
        )
        assertEquals("gemini-3.8-flash", flashReq.modelId)
        assertEquals(5, flashReq.samplingFps)
        val flashPayload = GeminiRequestPayloadBuilder.buildGenerateContentJson(flashReq)
        val flashParts = flashPayload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        val flashVideoPart = flashParts.first { it.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "video/mp4" }.jsonObject
        assertEquals(5, flashVideoPart["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())

        // 3. Experimental Agentic Video Mode (GEM-15: mediaProcessing = AGENTIC, no explicit fps, no mediaResolution)
        val agenticReq = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8, agenticVideoMode = true)
        val agenticPayload = GeminiRequestPayloadBuilder.buildGenerateContentJson(agenticReq)
        val agenticParts = agenticPayload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        val agenticVideoPart = agenticParts.first { it.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "video/mp4" }.jsonObject
        assertEquals("AGENTIC", agenticVideoPart["mediaProcessing"]!!.jsonPrimitive.content)
        assertNull(agenticVideoPart["videoMetadata"]!!.jsonObject["fps"])
        assertNull(agenticVideoPart["mediaResolution"])
        assertNull(agenticPayload["generationConfig"]!!.jsonObject["mediaResolution"])
    }

    private fun wrapCandidateEnvelope(reportJson: String, promptTokens: Int = 9200, cachedTokens: Int = 6200): String {
        val escaped = JsonPrimitive(reportJson).toString()
        return """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": $escaped }
                    ]
                  }
                }
              ],
              "usageMetadata": {
                "promptTokenCount": $promptTokens,
                "candidatesTokenCount": 310,
                "thoughtsTokenCount": 900,
                "cachedContentTokenCount": $cachedTokens
              }
            }
        """.trimIndent()
    }

    @Test
    fun `RealGeminiClient and RecordingGeminiClient handle valid JSON schema repair extra fields HTTP 429 500 timeout and disagreement`() = runBlocking {
        val req = buildSampleDebriefRequest()
        val validDto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            req.liftType,
            req.ruleEvaluation,
            req.segmentedReps,
            req.timeMapping
        ).copy(
            disagreementWithMeasurements = "Slight upper-back rounding visible on rep 2 despite acceptable trunk angle."
        )
        val validReportJson = json.encodeToString(CoachReportDto.serializer(), validDto)

        // Case A: Missing required field on attempt 1 -> repair instruction -> valid JSON with extra field on attempt 2
        var callIndex = 0
        val capturedBodies = mutableListOf<String>()
        val repairHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                callIndex += 1
                val bodyBuffer = okio.Buffer()
                chain.request().body?.writeTo(bodyBuffer)
                capturedBodies += bodyBuffer.readUtf8()

                val responsePayload = if (callIndex == 1) {
                    // Missing required fields (invalid schema)
                    wrapCandidateEnvelope("""{"summary":"Incomplete JSON only"}""")
                } else {
                    // Valid JSON + extra unknown field (ignored cleanly)
                    val withExtraField = validReportJson.dropLast(1) + ""","unexpected_future_field":"ok"}"""
                    wrapCandidateEnvelope(withExtraField)
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responsePayload.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val realClient = RealGeminiClient(
            apiKeyProvider = { "test_api_key_value" },
            clock = FakeClock(1_000L),
            httpClient = repairHttpClient,
            baseUrl = "https://example.invalid/v1beta"
        )
        val recordingDir = File(tempDir, "recorded_fixtures")
        val recordingClient = RecordingGeminiClient(realClient, recordingDir)

        var streamedSummary: String? = null
        val resp = recordingClient.generateDebrief(req) { s -> streamedSummary = s }
        assertTrue(resp.usedGemini)
        assertEquals(1, resp.retryCount)
        assertEquals(2, capturedBodies.size)
        assertTrue("Second attempt must carry SCHEMA REPAIR INSTRUCTION", capturedBodies[1].contains("SCHEMA REPAIR INSTRUCTION"))
        assertEquals(validDto.summary, streamedSummary)
        // GEM-4: Disagreement preserved without overwriting kinematic payload measurements
        assertNotNull(resp.report.disagreementWithMeasurements)
        assertEquals(2, req.kinematicPayload.repCount)
        assertTrue(File(recordingDir, "gemini_fixture_set_42.json").exists())

        // Case B: HTTP 429 on attempt 1 -> retry -> HTTP 200 on attempt 2
        var rateLimitAttempt = 0
        val http429Client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                rateLimitAttempt += 1
                if (rateLimitAttempt == 1) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("""{"error":"rate_limited"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(wrapCandidateEnvelope(validReportJson).toResponseBody("application/json".toMediaType()))
                        .build()
                }
            })
            .build()
        val client429 = RealGeminiClient({ "key_123" }, FakeClock(), http429Client, "https://example.invalid/v1beta")
        val resp429 = client429.generateDebrief(req)
        assertTrue(resp429.usedGemini)
        assertEquals(1, resp429.retryCount)

        // Case C: HTTP 500 on all attempts -> rules-only fallback (GEM-8)
        val http500Client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(500)
                    .message("Internal Server Error")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val client500 = RealGeminiClient({ "key_123" }, FakeClock(), http500Client, "https://example.invalid/v1beta")
        val resp500 = client500.generateDebrief(req)
        assertFalse(resp500.usedGemini)
        assertEquals("rules-only", resp500.modelUsed)

        // Case D: Network timeout -> rules-only fallback without crashing
        val timeoutClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { throw SocketTimeoutException("Simulated 25s read timeout") })
            .build()
        val clientTimeout = RealGeminiClient({ "key_123" }, FakeClock(), timeoutClient, "https://example.invalid/v1beta")
        val respTimeout = clientTimeout.generateDebrief(req)
        assertFalse(respTimeout.usedGemini)
        assertEquals("rules-only", respTimeout.modelUsed)

        // Case E: Blank API key -> zero HTTP calls, immediate rules-only fallback
        val clientNoKey = RealGeminiClient({ "   " }, FakeClock(), timeoutClient, "https://example.invalid/v1beta")
        val respNoKey = clientNoKey.generateDebrief(req)
        assertFalse(respNoKey.usedGemini)
        assertFalse(clientNoKey.checkApiKeyValidity(""))
    }

    @Test
    fun `GEM-4 a review whose text ran a little long is kept on the first attempt with no second request`() = runBlocking {
        val req = buildSampleDebriefRequest()
        // 242 characters: the length that got the real review of a 7-rep deadlift set rejected twice.
        val longProgress = "Arm tension improved and lockouts looked tall. ".repeat(8).take(241) + "."
        val dto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            req.liftType,
            req.ruleEvaluation,
            req.segmentedReps,
            req.timeMapping
        ).copy(progressVsPrevious = longProgress)
        var calls = 0
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                calls += 1
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        wrapCandidateEnvelope(json.encodeToString(CoachReportDto.serializer(), dto))
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()
        val client = RealGeminiClient({ "key_123" }, FakeClock(), http, "https://example.invalid/v1beta")
        val resp = client.generateDebrief(req)
        assertTrue(resp.usedGemini)
        assertEquals(1, calls)
        assertEquals(0, resp.retryCount)
        assertEquals(longProgress, resp.report.progressVsPrevious)
        assertEquals(null, resp.schemaFailedRawOutput)
    }

    @Test
    fun `GEM-8 a request that gets no answer followed by one that does is recorded as two attempts`() = runBlocking {
        val req = buildSampleDebriefRequest()
        val dto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            req.liftType,
            req.ruleEvaluation,
            req.segmentedReps,
            req.timeMapping
        )
        val clock = FakeClock(1_000L)
        var calls = 0
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                calls += 1
                if (calls == 1) {
                    // The read limit passes with no bytes from the server.
                    clock.advanceByMs(120_000L)
                    throw SocketTimeoutException("timeout")
                }
                clock.advanceByMs(17_000L)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        wrapCandidateEnvelope(json.encodeToString(CoachReportDto.serializer(), dto))
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()
        val resp = RealGeminiClient({ "key_123" }, clock, http, "https://example.invalid/v1beta").generateDebrief(req)
        assertTrue(resp.usedGemini)
        assertEquals(1, resp.retryCount)
        assertEquals(2, resp.attemptDurationsMs.size)
        assertTrue("first attempt took the whole read limit: ${resp.attemptDurationsMs}", resp.attemptDurationsMs[0] >= 120_000L)
        assertEquals(17_000L, resp.attemptDurationsMs[1])
        assertEquals(120L, com.example.formcoach.core.config.ThresholdConfig.GEMINI_READ_TIMEOUT_SEC)
    }

    @Test
    fun `FakeGeminiClient exercises all schema and streaming failure modes deterministically`() = runBlocking {
        val req = buildSampleDebriefRequest()
        val fake = FakeGeminiClient(clock = FakeClock(5000L))

        for (mode in FakeGeminiBehavior.entries) {
            fake.behavior = mode
            var summaryCallbackText: String? = null
            val resp = fake.generateDebrief(req) { summaryCallbackText = it }
            assertNotNull("Expected summary callback for $mode", summaryCallbackText)
            assertTrue(resp.report.summary.isNotBlank())

            when (mode) {
                FakeGeminiBehavior.OUT_OF_RANGE_TIMESTAMPS -> {
                    val range = resp.validatedIssues.first().convertedRawTimestampRanges.first()
                    assertTrue(range.rawStartMs >= req.timeMapping.actualSyncTrimStartMs)
                    assertTrue(range.rawEndMs <= req.timeMapping.actualSyncTrimStartMs + req.timeMapping.storedClipDurationMs)
                }
                FakeGeminiBehavior.SAFETY_FLAG_TRIGGERED -> {
                    assertTrue(resp.report.safetyFlag)
                    assertEquals(OverallQuality.UNSAFE, resp.report.overallQuality)
                    assertFalse(resp.report.safetyReason.isNullOrBlank())
                }
                FakeGeminiBehavior.ALWAYS_INVALID_SCHEMA_FALLBACK_RULES,
                FakeGeminiBehavior.HTTP_500_FALLBACK_RULES,
                FakeGeminiBehavior.TIMEOUT_FALLBACK_RULES -> {
                    assertFalse(resp.usedGemini)
                    assertEquals("rules-only", resp.modelUsed)
                }
                else -> {
                    assertTrue(resp.usedGemini)
                }
            }
        }
    }

    @Test
    fun `M1 GEM-17 SSE streamGenerateContent emits early summary filters thought parts sets header key and captures double-failure raw output`() = runBlocking {
        val req = buildSampleDebriefRequest()
        val validDto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            req.liftType,
            req.ruleEvaluation,
            req.segmentedReps,
            req.timeMapping
        )
        val fullReportJson = json.encodeToString(CoachReportDto.serializer(), validDto)
        val halfIdx = fullReportJson.indexOf("\"issues\"").coerceAtLeast(fullReportJson.length / 2)
        val part1Text = JsonPrimitive(fullReportJson.substring(0, halfIdx)).toString()
        val part2Text = JsonPrimitive(fullReportJson.substring(halfIdx)).toString()

        val sseClock = FakeClock(10_000L)
        var capturedUrl = ""
        var capturedHeaderKey = ""

        val ssePayload = buildString {
            appendLine("""data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"Internal biomechanical reasoning that must be ignored"}]}}]}""")
            appendLine()
            appendLine("""data: {"candidates":[{"content":{"parts":[{"text":$part1Text}]}}]}""")
            appendLine()
            appendLine("""data: {"candidates":[{"content":{"parts":[{"text":$part2Text}]}}],"usageMetadata":{"promptTokenCount":9850,"candidatesTokenCount":340,"thoughtsTokenCount":610,"cachedContentTokenCount":6400}}""")
            appendLine()
            appendLine("data: [DONE]")
        }

        val sseHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                capturedUrl = chain.request().url.toString()
                capturedHeaderKey = chain.request().header("x-goog-api-key").orEmpty()
                sseClock.advanceByMs(850L)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ssePayload.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            })
            .build()

        val sseClient = RealGeminiClient(
            apiKeyProvider = { "secret_header_only_key" },
            clock = sseClock,
            httpClient = sseHttpClient,
            baseUrl = "https://example.invalid/v1beta"
        )

        var streamedEarlySummary: String? = null
        val sseResp = sseClient.generateDebrief(req) { s ->
            streamedEarlySummary = s
            sseClock.advanceByMs(1_400L) // Simulate remaining SSE chunks arriving after summary emitted
        }

        // SEC-1 & GEM-17 assertions
        assertTrue("Must call :streamGenerateContent?alt=sse, got $capturedUrl", capturedUrl.contains(":streamGenerateContent?alt=sse"))
        assertFalse("SEC-1: API key must never appear in URL query string", capturedUrl.contains("secret_header_only_key"))
        assertEquals("secret_header_only_key", capturedHeaderKey)
        assertTrue(sseResp.usedGemini)
        assertEquals(validDto.summary, streamedEarlySummary)
        assertTrue("TTFS (${sseResp.timeToSummaryMs}ms) must precede totalLatencyMs (${sseResp.totalLatencyMs}ms)", sseResp.timeToSummaryMs < sseResp.totalLatencyMs)
        assertEquals(9850, sseResp.usageMetadata.promptTokenCount)
        assertEquals(610, sseResp.usageMetadata.thoughtsTokenCount)
        assertEquals(6400, sseResp.usageMetadata.cachedContentTokenCount)

        // GEM-4: Double schema failure -> temperature=0.0 on retry + schemaFailedRawOutput preserved
        var badAttempt = 0
        val retryBodies = mutableListOf<String>()
        val doubleBadClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                badAttempt += 1
                val buf = okio.Buffer()
                chain.request().body?.writeTo(buf)
                retryBodies += buf.readUtf8()
                val malformed = """data: {"candidates":[{"content":{"parts":[{"text":"{\"summary\":\"Only summary no required fields\"}"}]}}]}""" + "\n\n"
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(malformed.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            })
            .build()

        val fallbackClient = RealGeminiClient(
            apiKeyProvider = { "secret_header_only_key" },
            clock = sseClock,
            httpClient = doubleBadClient,
            baseUrl = "https://example.invalid/v1beta"
        )
        val fallbackResp = fallbackClient.generateDebrief(req)
        assertFalse(fallbackResp.usedGemini)
        assertEquals(2, badAttempt)
        assertTrue("Retry payload must set temperature 0.0", retryBodies[1].contains("\"temperature\":0.0") || retryBodies[1].contains("\"temperature\": 0.0"))
        assertNotNull("GEM-4: Raw failed output must be captured for collapsed UI view", fallbackResp.schemaFailedRawOutput)
        assertTrue(fallbackResp.schemaFailedRawOutput!!.contains("Only summary no required fields"))
    }

    @Test
    fun `Opt-in Live Gemini smoke test probes model availability SSE streaming explicit fps and implicit cache`() = runBlocking {
        val ephemeralKeyFile = File(
            System.getProperty("user.home"),
            ".gemini/jetski/brain/aa215352-4daf-41a9-81b9-eb1e257d4602/scratch/ephemeral_live_key.txt"
        )
        val liveKey = System.getenv("FORMCOACH_GEMINI_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }
            ?: ephemeralKeyFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@runBlocking // Hermetic no-op when no runtime key is provided

        val httpErrors = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(55, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .addInterceptor(Interceptor { chain ->
                val resp = try {
                    chain.proceed(chain.request())
                } catch (t: Throwable) {
                    httpErrors += "${chain.request().url.encodedPath} -> EXCEPTION ${t.javaClass.simpleName}: ${t.message}"
                    throw t
                }
                if (!resp.isSuccessful) {
                    val peek = runCatching { resp.peekBody(1024).string() }.getOrDefault("")
                    httpErrors += "${chain.request().url.encodedPath} -> HTTP ${resp.code}: ${peek.take(350)}"
                }
                resp
            })
            .build()

        // 1. Discover available models on v1beta in user's GCP project
        val modelsReq = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
            .header("x-goog-api-key", liveKey)
            .get()
            .build()
        val availableModels = mutableListOf<String>()
        http.newCall(modelsReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (resp.isSuccessful) {
                val root = json.parseToJsonElement(bodyStr).jsonObject
                root["models"]?.jsonArray?.forEach { m ->
                    m.jsonObject["name"]?.jsonPrimitive?.content?.removePrefix("models/")?.let { availableModels += it }
                }
            }
        }

        val hasDefaultDebriefModel = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID in availableModels
        val hasDefaultFlashModel = ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID in availableModels

        // Choose a real decodable MP4 if ffmpeg is available on host Mac, plus real JPEG stills
        val (baseReq, createdRealMp4) = buildLiveCapableDebriefRequestWithFlag()

        val realClient = RealGeminiClient(apiKeyProvider = { liveKey }, httpClient = http)

        val nonSpecialModels = availableModels.filter {
            it.startsWith("gemini-") && !it.contains("tts") && !it.contains("image") && !it.contains("embedding") && !it.contains("robotics") && !it.contains("computer-use")
        }
        val liveTargetModel = when {
            hasDefaultDebriefModel -> ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID
            nonSpecialModels.any { it.startsWith("gemini-3") && it.contains("flash") } ->
                nonSpecialModels.first { it.startsWith("gemini-3") && it.contains("flash") }
            nonSpecialModels.any { it.startsWith("gemini-3") && it.contains("pro") } ->
                nonSpecialModels.first { it.startsWith("gemini-3") && it.contains("pro") }
            nonSpecialModels.any { it.startsWith("gemini-2.5-flash") } ->
                nonSpecialModels.first { it.startsWith("gemini-2.5-flash") }
            else -> nonSpecialModels.firstOrNull() ?: "gemini-2.5-flash"
        }

        // Call 1 on Quick debrief Flash model (gemini-3.8-flash, GEM-5) first for fast smoke feedback
        val flashModelToTest = if (hasDefaultFlashModel) ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID else liveTargetModel
        var flashSummaryEmitted: String? = null
        val flashCall = realClient.generateDebrief(
            baseReq.copy(setId = 44L, mode = DebriefMode.FLASH, modelId = flashModelToTest)
        ) { s ->
            flashSummaryEmitted = s
        }

        // Call 2 & Call 3 on Deep debrief model (gemini-4-argon) to measure TTFS, latency, tokens, and GEM-19 prefix cache hit
        var call1SummaryEmitted: String? = null
        val liveCall1 = realClient.generateDebrief(baseReq.copy(modelId = liveTargetModel)) { s ->
            call1SummaryEmitted = s
        }
        var call2SummaryEmitted: String? = null
        val secondPassModel = if (liveCall1.usedGemini) liveTargetModel else flashModelToTest
        val liveCall2 = realClient.generateDebrief(baseReq.copy(setId = 43L, modelId = secondPassModel)) { s ->
            call2SummaryEmitted = s
        }

        val reportOut = buildJsonObject {
            put("availableModelCount", availableModels.size)
            put("geminiModelsSample", buildJsonArray {
                nonSpecialModels.take(30).forEach { add(JsonPrimitive(it)) }
            })
            put("hasGemini4Argon", hasDefaultDebriefModel)
            put("hasGemini38Flash", hasDefaultFlashModel)
            put("createdRealMp4ViaFfmpeg", createdRealMp4)
            put("liveTargetModelTested", liveTargetModel)
            put("call1UsedGemini", liveCall1.usedGemini)
            put("call1TimeToSummaryMs", liveCall1.timeToSummaryMs)
            put("call1TotalLatencyMs", liveCall1.totalLatencyMs)
            put("call1PromptTokens", liveCall1.usageMetadata.promptTokenCount)
            put("call1CandidatesTokens", liveCall1.usageMetadata.candidatesTokenCount)
            put("call1ThoughtsTokens", liveCall1.usageMetadata.thoughtsTokenCount)
            put("call1CachedTokens", liveCall1.usageMetadata.cachedContentTokenCount)
            put("call1IssuesCount", liveCall1.report.issues.size)
            put("call1SummaryPreview", call1SummaryEmitted ?: liveCall1.report.summary)
            put("call1SchemaFailedRaw", JsonPrimitive(liveCall1.schemaFailedRawOutput ?: ""))
            put("secondPassModelTested", secondPassModel)
            put("call2UsedGemini", liveCall2.usedGemini)
            put("call2TimeToSummaryMs", liveCall2.timeToSummaryMs)
            put("call2TotalLatencyMs", liveCall2.totalLatencyMs)
            put("call2PromptTokens", liveCall2.usageMetadata.promptTokenCount)
            put("call2CandidatesTokens", liveCall2.usageMetadata.candidatesTokenCount)
            put("call2ThoughtsTokens", liveCall2.usageMetadata.thoughtsTokenCount)
            put("call2CachedTokens", liveCall2.usageMetadata.cachedContentTokenCount)
            put("call2SummaryPreview", call2SummaryEmitted ?: liveCall2.report.summary)
            put("flashModelTested", flashModelToTest)
            put("flashUsedGemini", flashCall.usedGemini)
            put("flashTimeToSummaryMs", flashCall.timeToSummaryMs)
            put("flashTotalLatencyMs", flashCall.totalLatencyMs)
            put("flashPromptTokens", flashCall.usageMetadata.promptTokenCount)
            put("flashCandidatesTokens", flashCall.usageMetadata.candidatesTokenCount)
            put("flashThoughtsTokens", flashCall.usageMetadata.thoughtsTokenCount)
            put("flashCachedTokens", flashCall.usageMetadata.cachedContentTokenCount)
            put("flashSummaryPreview", flashSummaryEmitted ?: flashCall.report.summary)
            put("httpDiagnostics", buildJsonArray {
                httpErrors.forEach { add(JsonPrimitive(it)) }
            })
        }
        val reportFile = File("build/reports/live_gemini_smoke_report.json")
        reportFile.parentFile?.mkdirs()
        reportFile.writeText(reportOut.toString())

        assertTrue("Expected non-empty model list from live API, httpErrors=$httpErrors", availableModels.isNotEmpty())
        if (createdRealMp4) {
            assertTrue(
                "Expected live Gemini call on $liveTargetModel or $flashModelToTest to succeed, httpErrors=$httpErrors",
                liveCall1.usedGemini || flashCall.usedGemini
            )
        }
    }

    private fun buildLiveCapableDebriefRequestWithFlag(): Pair<DebriefRequest, Boolean> {
        val base = buildSampleDebriefRequest()
        // Valid standard 1x1 pixel RGB JFIF JPEG (decodable by libjpeg / Skia / Gemini vision)
        val validMinimalJpeg = Base64.getDecoder().decode(
            "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////wgALCAABAAEBAREA/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxA="
        )
        val ffmpegBin = listOf("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg")
            .firstOrNull { File(it).canExecute() }

        val mp4File = File(tempDir, "live_smoke_clip.mp4")
        var createdValidMp4 = false
        if (ffmpegBin != null) {
            createdValidMp4 = runCatching {
                val proc = ProcessBuilder(
                    ffmpegBin, "-y",
                    "-f", "lavfi", "-i", "testsrc=size=640x360:rate=15:duration=3",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+faststart",
                    mp4File.absolutePath
                ).redirectErrorStream(true).start()
                proc.waitFor() == 0 && mp4File.exists() && mp4File.length() > 512L
            }.getOrDefault(false)
        }
        if (!createdValidMp4) {
            VideoProcessor.writeSyntheticTestMp4IfNeeded(mp4File)
        }

        val realStills = (0 until 4).map { idx ->
            val stillFile = File(tempDir, "still_$idx.jpg")
            val bytes = if (ffmpegBin != null && createdValidMp4) {
                val ok = runCatching {
                    val p = ProcessBuilder(
                        ffmpegBin, "-y",
                        "-ss", "0.${idx * 2}",
                        "-i", mp4File.absolutePath,
                        "-frames:v", "1",
                        stillFile.absolutePath
                    ).redirectErrorStream(true).start()
                    p.waitFor() == 0 && stillFile.exists() && stillFile.length() > 100L
                }.getOrDefault(false)
                if (ok) stillFile.readBytes() else validMinimalJpeg
            } else {
                validMinimalJpeg
            }
            ExtractedPhaseStill(
                repNumber = 1,
                phaseIndex = idx,
                phaseLabel = listOf("setup", "liftoff", "knee_pass", "lockout")[idx],
                rawTimestampMs = 1800L + idx * 450L,
                jpegBytes = bytes,
                widthPx = 640,
                heightPx = 360
            )
        }

        return base.copy(
            trimmedVideoFile = mp4File,
            phaseStills = realStills,
            thinkingLevel = ThinkingLevel.LOW
        ) to createdValidMp4
    }

    @Test
    fun `M6 GEM-12_14 RealGeminiClient and FakeGeminiClient enrichCompletedRep attach keyframes schema and enforce 4s pause gating`() = runBlocking {
        var capturedPayload = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val buf = okio.Buffer()
                chain.request().body?.writeTo(buf)
                capturedPayload = buf.readUtf8()
                val bodyJson = wrapCandidateEnvelope(
                    """{"id":"DL-7","confidence":0.91,"correction_cue":"Push the floor away so hips and chest rise together.","tip":"Keep your chest angle locked from floor to knee."}"""
                )
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val realClient = RealGeminiClient(
            apiKeyProvider = { "test_gem12_key" },
            clock = FakeClock(5_000L),
            httpClient = mockHttp,
            baseUrl = "https://example.invalid/v1beta"
        )
        val stills = (0 until 4).map { idx ->
            ExtractedPhaseStill(
                repNumber = 1,
                phaseIndex = idx,
                phaseLabel = "p$idx",
                rawTimestampMs = 1_000L + idx * 300L,
                jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
                widthPx = 640,
                heightPx = 360
            )
        }
        val enrichReq = com.example.formcoach.gemini.PostRepEnrichmentRequest(
            setId = 99L,
            repNumber = 1,
            liftType = LiftType.DEADLIFT,
            variantDisplayName = "Conventional",
            repMetricsJson = """{"mean_velocity_m_s":0.46}""",
            faultFlagsSummary = "DL-7",
            keyframes = stills
        )
        val realResp = realClient.enrichCompletedRep(enrichReq)
        assertTrue(realResp.isValid)
        assertEquals("DL-7", realResp.enrichment?.id)
        assertTrue("Payload must carry responseSchema & MEDIUM keyframe resolution", capturedPayload.contains("responseSchema") && capturedPayload.contains("MEDIA_RESOLUTION_MEDIUM"))

        // FakeGeminiClient + PostRepEnrichmentCoordinator fast (<4s) vs slow (>4s)
        val fakeClock = FakeClock(10_000L)
        val fakeClient = FakeGeminiClient(clock = fakeClock)
        fakeClient.simulatedEnrichmentLatencyMs = 900L
        val fastResp = fakeClient.enrichCompletedRep(enrichReq)
        val coord = com.example.formcoach.core.live.PostRepEnrichmentCoordinator(
            settings = ModelAndAppSettings(postRepEnrichmentEnabled = true)
        )
        val fastDecision = coord.evaluateResponseJson(fastResp.rawResponseJson, fastResp.latencyMs, lifterStillInPause = true, libraryCueAlreadySpokenForRep = false)
        assertTrue(fastDecision.speakAloud)

        fakeClient.simulatedEnrichmentLatencyMs = 4_600L
        val slowResp = fakeClient.enrichCompletedRep(enrichReq)
        val slowDecision = coord.evaluateResponseJson(slowResp.rawResponseJson, slowResp.latencyMs, lifterStillInPause = true, libraryCueAlreadySpokenForRep = false)
        assertFalse(slowDecision.speakAloud)
        assertTrue(slowDecision.attachToRepCard)
    }

    @Test
    fun `GEM-18 Files API streams video resumably polls until ACTIVE sends fileData with explicit GEM-3 fps and deletes file`() = runBlocking {
        val baseReq = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8)
        // Write a 2 KB test clip and set threshold to 0.001 MB (~1 KB) so the Files API path triggers deterministically
        baseReq.trimmedVideoFile.writeBytes(ByteArray(2_048) { idx -> (idx % 251).toByte() })
        val req = baseReq.copy(filesApiMinFileMb = 0.001)
        val validDto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            liftType = req.liftType,
            ruleEvaluation = req.ruleEvaluation,
            segmentedReps = req.segmentedReps,
            timeMapping = req.timeMapping
        )
        val validJsonStr = json.encodeToString(CoachReportDto.serializer(), validDto)
        val ssePayload = buildString {
            append("data: ")
            append(
                buildJsonObject {
                    put("candidates", buildJsonArray {
                        add(buildJsonObject {
                            put("content", buildJsonObject {
                                put("parts", buildJsonArray {
                                    add(buildJsonObject { put("text", JsonPrimitive(validJsonStr)) })
                                })
                            })
                        })
                    })
                    put("usageMetadata", buildJsonObject {
                        put("promptTokenCount", JsonPrimitive(8200))
                        put("candidatesTokenCount", JsonPrimitive(240))
                    })
                }.toString()
            )
            append("\n\n")
        }

        val callLog = mutableListOf<String>()
        var pollAttempts = 0
        var capturedGenerateBody = ""
        var deletedUploadedFile = false

        val filesApiHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val r = chain.request()
                val url = r.url.toString()
                assertFalse("SEC-1: API key must never appear in URL: $url", url.contains("files_api_secret_key"))
                assertEquals("files_api_secret_key", r.header("x-goog-api-key"))
                callLog += "${r.method} ${r.url.encodedPath}"

                when {
                    r.method == "POST" && url.contains("upload_id=session42") -> {
                        assertEquals("upload, finalize", r.header("X-Goog-Upload-Command"))
                        assertEquals("0", r.header("X-Goog-Upload-Offset"))
                        val buf = okio.Buffer()
                        r.body?.writeTo(buf)
                        assertEquals(req.trimmedVideoFile.length(), buf.size)
                        val uploadResp = """{"file":{"name":"files/clip42","uri":"https://example.invalid/v1beta/files/clip42","state":"PROCESSING"}}"""
                        Response.Builder()
                            .request(r)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(uploadResp.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    r.method == "POST" && r.url.encodedPath == "/upload/v1beta/files" -> {
                        assertEquals("resumable", r.header("X-Goog-Upload-Protocol"))
                        assertEquals("start", r.header("X-Goog-Upload-Command"))
                        assertEquals("video/mp4", r.header("X-Goog-Upload-Header-Content-Type"))
                        assertEquals(req.trimmedVideoFile.length().toString(), r.header("X-Goog-Upload-Header-Content-Length"))
                        Response.Builder()
                            .request(r)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("x-goog-upload-url", "https://example.invalid/upload/v1beta/files?upload_id=session42")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    r.method == "GET" && r.url.encodedPath == "/v1beta/files/clip42" -> {
                        pollAttempts += 1
                        val state = if (pollAttempts == 1) "PROCESSING" else "ACTIVE"
                        val statusResp = """{"name":"files/clip42","uri":"https://example.invalid/v1beta/files/clip42","state":"$state"}"""
                        Response.Builder()
                            .request(r)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(statusResp.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    r.method == "POST" && r.url.encodedPath.contains(":streamGenerateContent") -> {
                        val buf = okio.Buffer()
                        r.body?.writeTo(buf)
                        capturedGenerateBody = buf.readUtf8()
                        Response.Builder()
                            .request(r)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ssePayload.toResponseBody("text/event-stream".toMediaType()))
                            .build()
                    }
                    r.method == "DELETE" && r.url.encodedPath == "/v1beta/files/clip42" -> {
                        deletedUploadedFile = true
                        Response.Builder()
                            .request(r)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> error("Unexpected request: ${r.method} $url")
                }
            })
            .build()

        val client = RealGeminiClient(
            apiKeyProvider = { "files_api_secret_key" },
            clock = FakeClock(50_000L),
            httpClient = filesApiHttp,
            baseUrl = "https://example.invalid/v1beta",
            filesApiPollDelayMs = 0L
        )
        val resp = client.generateDebrief(req)
        assertTrue("Expected Gemini success via Files API, got usedGemini=false", resp.usedGemini)
        assertEquals(2, pollAttempts)
        assertTrue("Expected best-effort DELETE of uploaded file in finally", deletedUploadedFile)

        // Verify generateContent payload uses fileData.fileUri + GEM-3 explicit videoMetadata.fps and NOT inlineData video/mp4
        val genJson = json.parseToJsonElement(capturedGenerateBody).jsonObject
        val parts = genJson["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        val videoFilePart = parts.firstOrNull {
            it.jsonObject["fileData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "video/mp4"
        }?.jsonObject
        assertNotNull("Expected fileData video/mp4 part in generateContent payload", videoFilePart)
        assertEquals(
            "https://example.invalid/v1beta/files/clip42",
            videoFilePart!!["fileData"]!!.jsonObject["fileUri"]!!.jsonPrimitive.content
        )
        assertEquals(8, videoFilePart["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())
        assertEquals("MEDIA_RESOLUTION_LOW", videoFilePart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)
        val inlineVideoPart = parts.firstOrNull {
            it.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "video/mp4"
        }
        assertNull("Video must not also be base64-inlined when Files API succeeded", inlineVideoPart)
    }

    @Test
    fun `GEM-18 falls back to inlineData when Files API upload fails and GEM-4 preserves timeout reason`() = runBlocking {
        val baseReq = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8)
        baseReq.trimmedVideoFile.writeBytes(ByteArray(2_048) { idx -> (idx % 251).toByte() })
        val req = baseReq.copy(filesApiMinFileMb = 0.001)
        val validDto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            liftType = req.liftType,
            ruleEvaluation = req.ruleEvaluation,
            segmentedReps = req.segmentedReps,
            timeMapping = req.timeMapping
        )
        val validJsonStr = json.encodeToString(CoachReportDto.serializer(), validDto)
        val ssePayload = "data: " + buildJsonObject {
            put("candidates", buildJsonArray {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", JsonPrimitive(validJsonStr)) })
                        })
                    })
                })
            })
        }.toString() + "\n\n"

        // 1. Files API HTTP 500 -> transparently falls back to inlineData with explicit GEM-3 fps
        var uploadAttempted = false
        var fallbackBody = ""
        val fallbackHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val r = chain.request()
                if (r.url.encodedPath == "/upload/v1beta/files") {
                    uploadAttempted = true
                    Response.Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(500)
                        .message("Internal Server Error")
                        .body("upload unavailable".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    val buf = okio.Buffer()
                    r.body?.writeTo(buf)
                    fallbackBody = buf.readUtf8()
                    Response.Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ssePayload.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
            })
            .build()
        val fallbackClient = RealGeminiClient(
            apiKeyProvider = { "fallback_key" },
            clock = FakeClock(60_000L),
            httpClient = fallbackHttp,
            baseUrl = "https://example.invalid/v1beta",
            filesApiPollDelayMs = 0L
        )
        val fallbackResp = fallbackClient.generateDebrief(req)
        assertTrue("Expected Files API upload attempt before inline fallback", uploadAttempted)
        assertTrue(fallbackResp.usedGemini)
        val fallbackParts = json.parseToJsonElement(fallbackBody).jsonObject["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        val inlineVideo = fallbackParts.first {
            it.jsonObject["inlineData"]?.jsonObject?.get("mimeType")?.jsonPrimitive?.content == "video/mp4"
        }.jsonObject
        assertEquals(8, inlineVideo["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())

        // 2. SocketTimeoutException -> rules-only fallback preserves timeout reason in schemaFailedRawOutput
        val timeoutHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { throw SocketTimeoutException("timeout") })
            .build()
        val timeoutClient = RealGeminiClient(
            apiKeyProvider = { "timeout_key" },
            clock = FakeClock(70_000L),
            httpClient = timeoutHttp,
            baseUrl = "https://example.invalid/v1beta",
            filesApiPollDelayMs = 0L
        )
        val timeoutResp = timeoutClient.generateDebrief(req)
        assertFalse(timeoutResp.usedGemini)
        assertEquals("rules-only", timeoutResp.modelUsed)
        assertNotNull(timeoutResp.schemaFailedRawOutput)
        assertTrue(
            "Expected timeout reason captured, got ${timeoutResp.schemaFailedRawOutput}",
            timeoutResp.schemaFailedRawOutput!!.contains("SocketTimeoutException", ignoreCase = true)
        )
    }

    @Test
    fun `GEM-4 and GEM-18 HTTP 503 high demand retries up to 3 attempts reusing Files API upload and preserves 503 reason on exhaustion`() = runBlocking {
        val baseReq = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8)
        baseReq.trimmedVideoFile.writeBytes(ByteArray(2_048) { idx -> (idx % 251).toByte() })
        val req = baseReq.copy(filesApiMinFileMb = 0.001)
        val validDto = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            liftType = req.liftType,
            ruleEvaluation = req.ruleEvaluation,
            segmentedReps = req.segmentedReps,
            timeMapping = req.timeMapping
        )
        val validJsonStr = json.encodeToString(CoachReportDto.serializer(), validDto)
        val ssePayload = "data: " + buildJsonObject {
            put("candidates", buildJsonArray {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", JsonPrimitive(validJsonStr)) })
                        })
                    })
                })
            })
        }.toString() + "\n\n"

        // Case 1: HTTP 503 on attempts 1 & 2, HTTP 200 on attempt 3 -> succeeds while uploading video only ONCE
        var uploadStarts = 0
        var generateCalls = 0
        var deletes = 0
        val retry503Http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val r = chain.request()
                val url = r.url.toString()
                when {
                    r.method == "POST" && url.contains("upload_id=u503") -> Response.Builder()
                        .request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"file":{"name":"files/f503","uri":"https://example.invalid/v1beta/files/f503","state":"ACTIVE"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    r.method == "POST" && r.url.encodedPath == "/upload/v1beta/files" -> {
                        uploadStarts += 1
                        Response.Builder()
                            .request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .header("x-goog-upload-url", "https://example.invalid/upload/v1beta/files?upload_id=u503")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    r.method == "POST" && r.url.encodedPath.contains(":streamGenerateContent") -> {
                        generateCalls += 1
                        if (generateCalls <= 2) {
                            Response.Builder()
                                .request(r).protocol(Protocol.HTTP_1_1).code(503).message("Service Unavailable")
                                .body("""{"error":{"code":503,"message":"This model is currently experiencing high demand.","status":"UNAVAILABLE"}}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                                .body(ssePayload.toResponseBody("text/event-stream".toMediaType()))
                                .build()
                        }
                    }
                    r.method == "DELETE" && r.url.encodedPath == "/v1beta/files/f503" -> {
                        deletes += 1
                        Response.Builder()
                            .request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> error("Unexpected request: ${r.method} $url")
                }
            })
            .build()

        val recoveringClient = RealGeminiClient(
            apiKeyProvider = { "retry_503_key" },
            clock = FakeClock(80_000L),
            httpClient = retry503Http,
            baseUrl = "https://example.invalid/v1beta",
            filesApiPollDelayMs = 0L,
            transientRetryDelaysMs = listOf(0L, 0L)
        )
        val recoveredResp = recoveringClient.generateDebrief(req)
        assertTrue("Expected 3rd attempt to recover from transient 503", recoveredResp.usedGemini)
        assertEquals(1, uploadStarts)
        assertEquals(3, generateCalls)
        assertEquals(2, recoveredResp.retryCount)
        assertEquals(1, deletes)

        // Case 2: HTTP 503 on all 3 attempts -> stops cleanly after 3 attempts and preserves HTTP 503 details
        var exhaustedCalls = 0
        val always503Http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val r = chain.request()
                if (r.url.encodedPath == "/upload/v1beta/files") {
                    Response.Builder()
                        .request(r).protocol(Protocol.HTTP_1_1).code(500).message("Skip upload")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    exhaustedCalls += 1
                    Response.Builder()
                        .request(r).protocol(Protocol.HTTP_1_1).code(503).message("Service Unavailable")
                        .body("""{"error":{"code":503,"message":"This model is currently experiencing high demand.","status":"UNAVAILABLE"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            })
            .build()
        val exhaustedClient = RealGeminiClient(
            apiKeyProvider = { "exhausted_503_key" },
            clock = FakeClock(90_000L),
            httpClient = always503Http,
            baseUrl = "https://example.invalid/v1beta",
            filesApiPollDelayMs = 0L,
            transientRetryDelaysMs = listOf(0L, 0L)
        )
        val exhaustedResp = exhaustedClient.generateDebrief(req)
        assertFalse(exhaustedResp.usedGemini)
        assertEquals(3, exhaustedCalls)
        assertNotNull(exhaustedResp.schemaFailedRawOutput)
        assertTrue(exhaustedResp.schemaFailedRawOutput!!.contains("HTTP 503"))
    }

    @Test
    fun `GEM-19 M_COST1 sends fixed coaching text once, keeps set parts in order, and sets cacheControl OFF on every request`() = runBlocking {
        // 1. Debrief payload: fixed text once in systemInstruction, set parts in exact order, cacheControl.mode = OFF
        val req = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8, agenticVideoMode = false)
        val payload = GeminiRequestPayloadBuilder.buildGenerateContentJson(
            request = req,
            repairInstruction = "Include missing summary."
        )
        assertEquals("OFF", payload["cacheControl"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        val sysParts = payload["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray
        assertEquals(1, sysParts.size)
        val sysText = sysParts[0].jsonObject["text"]!!.jsonPrimitive.content
        assertEquals(com.example.formcoach.core.gemini.GeminiContract.buildStaticCoachingPrefix(), sysText)
        assertEquals(1, Regex("WORKED REFERENCE CASE #\\d+:").findAll(sysText).count())

        val userParts = payload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertFalse(userParts.any { it.jsonObject["text"]?.jsonPrimitive?.content == sysText })

        // Exact order of set content: video -> (label, still) pairs -> kinematic JSON + previous set -> repair instruction
        assertEquals("video/mp4", userParts[0].jsonObject["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
        assertEquals(8, userParts[0].jsonObject["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())
        val stillCount = req.phaseStills.size
        for (i in 0 until stillCount) {
            val labelIdx = 1 + i * 2
            val imageIdx = labelIdx + 1
            assertTrue(userParts[labelIdx].jsonObject["text"]!!.jsonPrimitive.content.startsWith("Keyframe Rep "))
            assertEquals("image/jpeg", userParts[imageIdx].jsonObject["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
        }
        val contextIdx = 1 + stillCount * 2
        val contextText = userParts[contextIdx].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(contextText.startsWith("AUTHORITATIVE ON-DEVICE KINEMATIC JSON:\n"))
        assertTrue(contextText.contains(com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder.PREVIOUS_SET_HEADER))
        assertEquals(
            "SCHEMA REPAIR INSTRUCTION: Include missing summary.",
            userParts[contextIdx + 1].jsonObject["text"]!!.jsonPrimitive.content
        )
        assertEquals(contextIdx + 2, userParts.size)

        // Inspector preview surfaces cacheControlMode = OFF
        val (_, previewJson) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(req)
        assertTrue(previewJson.contains("\"cacheControlMode\":\"OFF\""))

        // 2. Ask AI payload (text-only and with attached clip): cacheControl.mode = OFF
        val followUpReq = FollowUpRequest(
            setId = 1L,
            issueKey = "summary",
            modelId = ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID,
            context = com.example.formcoach.core.gemini.FollowUpContext(
                liftDisplayName = "Deadlift",
                variantDisplayName = "Conventional",
                cameraView = "side",
                loadText = "225 lb",
                repCount = 5,
                countOnly = false,
                repNumbers = emptyList(),
                card = com.example.formcoach.core.gemini.FollowUpCard(
                    title = "Summary",
                    whatWasSeen = "Solid set.",
                    whyItMatters = "Overall review.",
                    cue = "Push the floor away.",
                    drill = "",
                    reps = listOf(1, 2, 3, 4, 5),
                    measuredOnDevice = true
                ),
                priorTurns = emptyList(),
                question = "How was my bar path?",
                videoAttached = false,
                videoShows = null
            ),
            maxSentences = 4,
            maxPriorTurns = 6,
            thinkingLevel = ThinkingLevel.LOW,
            samplingFps = 8,
            videoMediaResolution = MediaResolution.LOW
        )
        val followUpPayload = FollowUpRequestPayloadBuilder.build(followUpReq)
        assertEquals("OFF", followUpPayload["cacheControl"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        // 3. Cloud plate search & post-rep enrichment wire requests through RealGeminiClient carry cacheControl.mode = OFF
        val capturedBodies = mutableListOf<JsonObject>()
        val wireHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val r = chain.request()
                val buf = okio.Buffer()
                r.body?.writeTo(buf)
                capturedBodies += Json.parseToJsonElement(buf.readUtf8()).jsonObject
                val replyBody = if (r.url.encodedPath.contains("hydrogen")) {
                    """{"candidates":[{"content":{"parts":[{"text":"{\"box_2d\":[300,300,500,500],\"is_standard_45cm\":true,\"estimated_diameter_cm\":45.0,\"diameter_confidence\":\"HIGH\",\"label\":\"plate\"}"}]}}],"usageMetadata":{"promptTokenCount":500,"candidatesTokenCount":30}}"""
                } else {
                    """{"candidates":[{"content":{"parts":[{"text":"{\"id\":\"DL-7\",\"confidence\":0.9,\"correction_cue\":\"Push the floor away.\",\"tip\":\"Brace hard before pulling.\"}"}]}}],"usageMetadata":{"promptTokenCount":400,"candidatesTokenCount":25}}"""
                }
                Response.Builder()
                    .request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(replyBody.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val client = RealGeminiClient(
            apiKeyProvider = { "test_key_m_cost1" },
            clock = FakeClock(100_000L),
            httpClient = wireHttp,
            baseUrl = "https://example.invalid/v1beta"
        )
        val plateResp = client.locateBarbellPlate(
            com.example.formcoach.core.gemini.PlateLocatorRequest(
                setId = 1L,
                liftType = LiftType.DEADLIFT,
                modelId = ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID,
                anchorTimestampRawMs = 1_500L,
                jpegBytes = byteArrayOf(1, 2, 3)
            )
        )
        assertNotNull(plateResp.anchor)

        val enrichResp = client.enrichCompletedRep(
            PostRepEnrichmentRequest(
                setId = 1L,
                liftType = LiftType.DEADLIFT,
                variantDisplayName = "Conventional",
                repNumber = 1,
                modelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID,
                repMetricsJson = """{"rep":1}""",
                faultFlagsSummary = "DL-7",
                keyframes = listOf(ExtractedPhaseStill(1, 0, "setup", 1000L, byteArrayOf(1, 2, 3), 320, 180))
            )
        )
        assertTrue(enrichResp.isValid)
        assertEquals(2, capturedBodies.size)
        for (body in capturedBodies) {
            assertEquals("OFF", body["cacheControl"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `M_HYBRID1 request builder and inspector honor calibratedHybridPrompt toggle`() {
        val builder = com.example.formcoach.core.gemini.GeminiDynamicPromptBuilder
        val hybridReq = buildSampleDebriefRequest().copy(calibratedHybridPrompt = true)

        val hybridPayload = GeminiRequestPayloadBuilder.buildGenerateContentJson(hybridReq)
        val hybridSys = hybridPayload["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val hybridUser = hybridPayload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray.last().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(hybridSys.contains("VISUAL VERIFICATION RULE:"))
        assertTrue(hybridSys.contains("Do NOT flag `SQ-12`"))
        assertTrue(hybridUser.contains(builder.CALIBRATED_KINEMATICS_HEADER))
        val (hybridInspText, hybridInspJson) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(hybridReq)
        assertTrue(hybridInspText.contains(builder.CALIBRATED_KINEMATICS_HEADER))
        assertTrue(hybridInspJson.contains("\"calibratedHybridPrompt\":true"))

        val legacyReq = hybridReq.copy(calibratedHybridPrompt = false)
        val legacyPayload = GeminiRequestPayloadBuilder.buildGenerateContentJson(legacyReq)
        val legacySys = legacyPayload["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val legacyUser = legacyPayload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray.last().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(legacySys.contains("GROUND TRUTH RULE:"))
        assertFalse(legacySys.contains("VISUAL VERIFICATION RULE:"))
        assertTrue(legacyUser.contains(builder.LEGACY_KINEMATICS_HEADER))
        val (legacyInspText, legacyInspJson) = GeminiRequestPayloadBuilder.buildRedactedInspectorPreview(legacyReq)
        assertTrue(legacyInspText.contains(builder.LEGACY_KINEMATICS_HEADER))
        assertTrue(legacyInspJson.contains("\"calibratedHybridPrompt\":false"))
    }

    @Test
    fun `M_PSZ3 RealGeminiClient and RecordingGeminiClient sizeBarbellPlate wire contract, retries, no_api_key, and LOW rejection`() = runBlocking {
        val anchor = com.example.formcoach.core.gemini.PlateAnchorBox(
            timestampMs = 3_200L,
            left = 0.20,
            top = 0.25,
            right = 0.40,
            bottom = 0.50,
            isStandard45cm = true,
            label = "on-device 45cm plate",
            estimatedDiameterCm = 45.0,
            diameterConfidence = "HIGH"
        )
        val sizeReq = com.example.formcoach.core.gemini.PlateSizeRequest(
            setId = 99L,
            liftType = LiftType.BENCH_PRESS,
            modelId = ModelAndAppSettings.DEFAULT_PLATE_LOCATOR_MODEL_ID,
            anchorBox = anchor,
            annotatedJpegBytes = byteArrayOf(1, 2, 3, 4)
        )

        // 1. HTTP 503 on attempt 1 -> retry -> HTTP 200 valid plate size + UsageMetadata; verify headers & payload
        var attempts = 0
        var capturedKeyHeader: String? = null
        var capturedUrl: String? = null
        var capturedBody: JsonObject? = null
        val retryHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                attempts += 1
                val r = chain.request()
                capturedKeyHeader = r.header("x-goog-api-key")
                capturedUrl = r.url.toString()
                val buf = okio.Buffer()
                r.body?.writeTo(buf)
                capturedBody = Json.parseToJsonElement(buf.readUtf8()).jsonObject
                if (attempts == 1) {
                    Response.Builder()
                        .request(r).protocol(Protocol.HTTP_1_1).code(503).message("Unavailable")
                        .body("""{"error":"busy"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    val reply = """{"candidates":[{"content":{"parts":[{"text":"{\"is_standard_45cm\":false,\"estimated_diameter_cm\":22.5,\"diameter_confidence\":\"HIGH\",\"label\":\"10 lb white change plate\"}"}]}}],"usageMetadata":{"promptTokenCount":1610,"candidatesTokenCount":42,"thoughtsTokenCount":140}}"""
                    Response.Builder()
                        .request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(reply.toResponseBody("application/json".toMediaType()))
                        .build()
                }
            })
            .build()
        val real = RealGeminiClient(
            apiKeyProvider = { "secret_psz3_key" },
            clock = FakeClock(50_000L),
            httpClient = retryHttp,
            baseUrl = "https://example.invalid/v1beta"
        )
        val recording = RecordingGeminiClient(real, File(tempDir, "psz3_rec"))
        val okResp = recording.sizeBarbellPlate(sizeReq)
        assertEquals(2, attempts)
        assertTrue(okResp.usedGemini)
        assertNull(okResp.failureReason)
        assertEquals("gemini-4-hydrogen", okResp.modelUsed)
        assertEquals(22.5, okResp.result!!.estimatedDiameterCm, 1e-6)
        assertEquals("HIGH", okResp.result!!.diameterConfidence)
        assertEquals(1610, okResp.usageMetadata.promptTokenCount)
        assertEquals("secret_psz3_key", capturedKeyHeader)
        assertFalse(capturedUrl!!.contains("secret_psz3_key"))
        assertEquals("OFF", capturedBody!!["cacheControl"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        val imgPart = capturedBody!!["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertEquals("MEDIA_RESOLUTION_HIGH", imgPart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)

        // 2. LOW confidence -> no_valid_plate_size (usedGemini = true so usage is still tracked)
        val lowHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val reply = """{"candidates":[{"content":{"parts":[{"text":"{\"is_standard_45cm\":false,\"estimated_diameter_cm\":22.5,\"diameter_confidence\":\"LOW\",\"label\":\"blurry\"}"}]}}],"usageMetadata":{"promptTokenCount":1500,"candidatesTokenCount":30}}"""
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(reply.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val lowResp = RealGeminiClient({ "k" }, FakeClock(), lowHttp, "https://example.invalid/v1beta")
            .sizeBarbellPlate(sizeReq)
        assertTrue(lowResp.usedGemini)
        assertNull(lowResp.result)
        assertEquals("no_valid_plate_size", lowResp.failureReason)
        assertEquals(1500, lowResp.usageMetadata.promptTokenCount)

        // 3. Blank API key -> no_api_key with zero HTTP calls
        var noKeyCalls = 0
        val noKeyHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor {
                noKeyCalls += 1
                error("HTTP must not be called when API key is blank")
            })
            .build()
        val noKeyResp = RealGeminiClient({ "   " }, FakeClock(), noKeyHttp, "https://example.invalid/v1beta")
            .sizeBarbellPlate(sizeReq)
        assertEquals(0, noKeyCalls)
        assertFalse(noKeyResp.usedGemini)
        assertNull(noKeyResp.result)
        assertEquals("no_api_key", noKeyResp.failureReason)
    }

    @Test
    fun `M_CUE4 RulesOnlyReportBuilder uses consensus sign, real whyItMatters, and skips unmeasured positives`() {
        val req = buildSampleDebriefRequest()
        fun dl1(measured: Double) = com.example.formcoach.core.rules.DetectedFault(
            faultId = "DL-1",
            severity = 2,
            confidence = 0.9,
            phase = com.example.formcoach.core.state.RepPhase.SETUP,
            startFrameIndex = 0,
            endFrameIndex = 5,
            startTimestampMs = 100L,
            endTimestampMs = 300L,
            measuredValue = measured,
            thresholdUsed = 5.0
        )
        val unmeasuredDl7 = listOf(com.example.formcoach.core.rules.NotEvaluatedReason("DL-7", "oblique_view"))

        val backEval = req.ruleEvaluation.copy(
            repEvaluations = listOf(
                com.example.formcoach.core.rules.RepRuleEvaluation(1, true, false, listOf(dl1(-5.03)), unmeasuredDl7)
            ),
            setLevelFaults = emptyList()
        )
        val backReport = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            LiftType.DEADLIFT, backEval, req.segmentedReps.take(1), req.timeMapping
        )
        val backIssue = backReport.issues.single()
        assertEquals("Bar started too far back (behind mid-foot)", backIssue.title)
        assertEquals(
            com.example.formcoach.core.cues.CueLibrary.DL1_TOO_FAR_BACK_BETWEEN_REP_CUE,
            backIssue.correctionCue
        )
        assertTrue(backIssue.whyItMatters.contains("behind mid-foot"))
        assertFalse(backIssue.whyItMatters.contains("Roll the bar", ignoreCase = true))
        assertTrue(backReport.positives.none { it.contains("chest and hips rising together", ignoreCase = true) })

        // Mixed DL-1 (+6.0 on rep 1, -6.0 on rep 2) stays neutral instead of taking rep 1's sign
        val mixedEval = req.ruleEvaluation.copy(
            repEvaluations = listOf(
                com.example.formcoach.core.rules.RepRuleEvaluation(1, true, false, listOf(dl1(+6.0)), emptyList()),
                com.example.formcoach.core.rules.RepRuleEvaluation(2, true, false, listOf(dl1(-6.0)), emptyList())
            ),
            setLevelFaults = emptyList()
        )
        val mixedReport = RulesOnlyReportBuilder.buildRulesOnlyFallbackReport(
            LiftType.DEADLIFT, mixedEval, req.segmentedReps.take(2), req.timeMapping
        )
        val mixedIssue = mixedReport.issues.single()
        assertEquals("Bar wasn't centered over your mid-foot", mixedIssue.title)
        assertEquals("Center the bar over the middle of your foot.", mixedIssue.correctionCue)
        assertTrue(mixedReport.positives.any { it.contains("chest and hips rising together", ignoreCase = true) })
    }
}
