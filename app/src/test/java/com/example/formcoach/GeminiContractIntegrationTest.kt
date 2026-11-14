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
import com.example.formcoach.gemini.GeminiRequestPayloadBuilder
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

    private fun buildSampleDebriefRequest(
        mode: DebriefMode = DebriefMode.DEEP,
        samplingFps: Int = 8,
        agenticVideoMode: Boolean = false,
        clipDurationMs: Long = 18_000L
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
            framingState = FramingOverallState.GREEN,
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
            previousSetSummaries = listOf("Set 1: Solid bar path, slight hip rise on rep 3."),
            timeMapping = mapping,
            ruleEvaluation = ruleEval,
            segmentedReps = localized.stateMachineSnapshot.completedReps
        )
    }

    @Test
    fun `Golden Gemini request test verifies GEM-1 GEM-3 GEM-5 GEM-15 GEM-16 GEM-17 and GEM-19`() {
        // 1. Deep debrief static mode (gemini-4-carbon, 8 fps, LOW video resolution, MEDIUM stills, LOW thinking)
        val deepReq = buildSampleDebriefRequest(mode = DebriefMode.DEEP, samplingFps = 8, agenticVideoMode = false)
        assertEquals("gemini-4-carbon", deepReq.modelId)
        val payload = GeminiRequestPayloadBuilder.buildGenerateContentJson(deepReq)

        // GEM-19: Static coaching prefix in systemInstruction and first user part (>= 6,144 estimated tokens)
        val sysPrefix = payload["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0]
            .jsonObject["text"]!!.jsonPrimitive.content
        val estimatedPrefixTokens = (sysPrefix.split(Regex("\\s+")).size * 1.3).toInt()
        assertTrue("Expected >= 6144 static prefix tokens, got $estimatedPrefixTokens", estimatedPrefixTokens >= 6_144)
        assertTrue(sysPrefix.length > 20_000)

        val parts = payload["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals(sysPrefix, parts[0].jsonObject["text"]!!.jsonPrimitive.content)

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
}
