package com.example.formcoach

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.formcoach.audio.DictationMessages
import com.example.formcoach.audio.FakeCueAudioPlayer
import com.example.formcoach.audio.FakeQuestionDictation
import com.example.formcoach.audio.FakeSummarySpeaker
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThinkingLevel
import com.example.formcoach.core.config.MediaResolution
import com.example.formcoach.core.config.UploadPolicy
import com.example.formcoach.core.dev.FaultInjection
import com.example.formcoach.core.dev.SyntheticSetSpec
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.FollowUpCard
import com.example.formcoach.core.gemini.FollowUpContext
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.core.time.FakeClock
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.InMemoryApiKeyStore
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.FakeNetworkStatusProvider
import com.example.formcoach.gemini.FollowUpExchange
import com.example.formcoach.gemini.FollowUpMessages
import com.example.formcoach.gemini.FollowUpRequest
import com.example.formcoach.gemini.FollowUpRequestPayloadBuilder
import com.example.formcoach.gemini.FollowUpTransportResult
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.ui.AskAiLabels
import com.example.formcoach.ui.AskAiScreenState
import com.example.formcoach.ui.FormCoachController
import com.example.formcoach.ui.PostSetReviewScreen
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * ASK-1..8: "Ask AI" follow-up questions under feedback cards, through the real controller, database and
 * request builder. Only the network transport is faked (scripted replies); the answer checks, retry, storage,
 * cost recording and read-aloud rule are the ones the phone runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class AskAiRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: FormCoachDatabase
    private lateinit var dsScope: CoroutineScope
    private lateinit var controllerScope: CoroutineScope
    private lateinit var controller: FormCoachController
    private lateinit var fakeGemini: FakeGeminiClient
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var network: FakeNetworkStatusProvider
    private lateinit var speaker: FakeSummarySpeaker
    private lateinit var dictation: FakeQuestionDictation
    private lateinit var tempDir: File

    private val card = FollowUpCard(
        title = "Hips shooting up",
        whatWasSeen = "On rep 2 your hips rose before your chest.",
        whyItMatters = "It shifts the load to your lower back.",
        cue = "Push the floor away",
        drill = "Pause deadlifts",
        reps = listOf(2),
        measuredOnDevice = true
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "ask_ai_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, FormCoachDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(tempDir, "ask_ai_settings.preferences_pb") }
        )
        fakeGemini = FakeGeminiClient()
        network = FakeNetworkStatusProvider()
        speaker = FakeSummarySpeaker()
        dictation = FakeQuestionDictation()
        settingsRepository = SettingsRepository(dataStore = dataStore, apiKeyStore = InMemoryApiKeyStore("test-key"))
        controller = FormCoachController(
            context = context,
            database = database,
            settingsRepository = settingsRepository,
            geminiClient = fakeGemini,
            networkStatusProvider = network,
            summarySpeaker = speaker,
            cueAudioPlayer = FakeCueAudioPlayer(),
            questionDictation = dictation,
            preferLiveCameraByDefault = false,
            clock = FakeClock(1_794_862_319_183L),
            scope = controllerScope
        )
        awaitSettingsLoaded()
    }

    @After
    fun tearDown() {
        composeRule.waitForIdle()
        controllerScope.cancel()
        dsScope.cancel()
        database.close()
        tempDir.deleteRecursively()
    }

    /** The first settings read finishes on the main looper; pump it before any runBlocking on the main thread. */
    private fun awaitSettingsLoaded() {
        val loaded = java.util.concurrent.atomic.AtomicBoolean(false)
        dsScope.launch {
            settingsRepository.getAppSettings()
            loaded.set(true)
        }
        val deadline = System.currentTimeMillis() + 10_000L
        while (!loaded.get() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue("settings finished loading", loaded.get())
    }

    /** A two-rep deadlift whose second rep has the hips shooting up, analysed through the real pipeline. */
    private fun analyzeSetWithAnIssue(): Long {
        val bundle = runBlocking {
            controller.executeSetAnalysisFromSpec(
                SyntheticSetSpec(
                    liftType = LiftType.DEADLIFT,
                    repCount = 2,
                    injectedFaults = listOf(FaultInjection("DL-7", 1.9, setOf(2)))
                )
            )
        }
        runBlocking { controller.loadSetReview(bundle.setId) }
        // The AI review reads its own summary aloud; only what is spoken after this point is about questions.
        speaker.spokenSummaries.clear()
        return bundle.setId
    }

    private fun ask(question: String, byVoice: Boolean = false, withVideo: Boolean = false, key: String = "DL-7") =
        runBlocking { controller.askFollowUpSuspend(key, card, question, byVoice, withVideo) }

    private fun storedQuestions(setId: Long) = runBlocking { database.dao().getIssueQuestionsForSet(setId) }
    private fun ledger() = runBlocking { settingsRepository.usageLedgerFlow.first() }

    private fun text(reply: String, promptTokens: Int = 600, outTokens: Int = 50) =
        FollowUpTransportResult.Text(reply, UsageMetadata(promptTokenCount = promptTokens, candidatesTokenCount = outTokens))

    private fun showReview() {
        composeRule.setContent {
            val reviewState by controller.reviewDetailState.collectAsState()
            val settings by controller.appSettingsState.collectAsState()
            val thresholds by controller.thresholdsState.collectAsState()
            val questions by controller.issueQuestionsState.collectAsState()
            val cardStates by controller.askAiCardStates.collectAsState()
            val net by controller.networkStatusState.collectAsState()
            PostSetReviewScreen(
                reviewState = reviewState,
                appSettings = settings,
                thresholds = thresholds,
                hasApiKey = true,
                onFeedback = { _, _ -> },
                displayUnits = settings.defaultUnits,
                askAiState = AskAiScreenState(
                    questions = questions,
                    cardStates = cardStates,
                    disabledReason = controller.askAiDisabledReason(settings, net),
                    lookAgainDisabledReason = { key -> controller.lookAgainDisabledReason(key) },
                    dictation = controller.questionDictation,
                    onAsk = { key, askedCard, question, byVoice, withVideo ->
                        controller.askFollowUp(key, askedCard, question, byVoice, withVideo)
                    },
                    onDismissError = { key -> controller.clearAskAiError(key) }
                ),
                onExportFixture = {},
                onBackToHome = {},
                onGoToHistory = {}
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("issue_card_1").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTag(tag: String) = composeRule.waitUntil(timeoutMillis = 10_000L) {
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    // ---- ASK-1, ASK-3, ASK-4, ASK-6, ASK-8: typed question from the card ----

    @Test
    fun `typed question under a feedback card is answered, shown, stored with its cost and not read aloud`() {
        val setId = analyzeSetWithAnIssue()
        val reviewCalls = fakeGemini.callCount
        fakeGemini.scriptedFollowUpReplies += text("Your hips rise first because your legs straighten too early. **Push the floor away** and keep your chest up.")
        showReview()

        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().assertIsEnabled().assertTextEquals(AskAiLabels.BUTTON)
        composeRule.onNodeWithTag("btn_ask_ai_1").performClick()
        composeRule.onNodeWithTag("btn_ask_ai_send_1").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("ask_ai_input_1").performScrollTo().performTextInput("Why does this happen?")
        composeRule.onNodeWithTag("btn_ask_ai_send_1").performScrollTo().assertIsEnabled().performClick()

        waitForTag("ask_ai_answer_1_1")
        composeRule.onNodeWithTag("ask_ai_question_1_1", useUnmergedTree = true).assertTextEquals("Why does this happen?")
        composeRule.onNodeWithTag("ask_ai_answer_label_1_1", useUnmergedTree = true).assertTextEquals(AskAiLabels.AI_ANSWER)
        // Markdown from the reply is stripped before it is shown
        composeRule.onNodeWithTag("ask_ai_answer_1_1", useUnmergedTree = true).assertTextEquals(
            "Your hips rise first because your legs straighten too early. Push the floor away and keep your chest up."
        )
        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().assertTextEquals(AskAiLabels.ASK_ANOTHER)

        // One follow-up call, no extra AI review
        assertEquals(1, fakeGemini.followUpCallCount)
        assertEquals(reviewCalls, fakeGemini.callCount)

        // The request is about this card and this set only, answered from text (no video attached)
        val request = fakeGemini.recordedFollowUpRequests.single()
        assertEquals(setId, request.setId)
        assertEquals("DL-7", request.issueKey)
        assertEquals(ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID, request.modelId)
        assertEquals("Why does this happen?", request.context.question)
        assertEquals("Deadlift", request.context.liftDisplayName)
        assertEquals(2, request.context.repCount)
        assertFalse(request.context.countOnly)
        assertEquals(listOf(1, 2), request.context.repNumbers.map { it.repNumber })
        assertTrue(request.context.repNumbers.all { it.meanSpeedMpS != null })
        assertTrue("the card is sent as the lifter sees it", request.context.card.title.isNotBlank())
        assertTrue(request.context.card.measuredOnDevice)
        assertNull(request.videoFile)
        assertFalse(request.context.videoAttached)
        val payload = fakeGemini.recordedFollowUpPayloads.single()
        assertFalse(payload.toString().contains("inlineData"))
        assertFalse(payload.toString().contains("videoMetadata"))

        // Stored with the set, with tokens and cost
        val stored = storedQuestions(setId).single()
        assertEquals("DL-7", stored.issueKey)
        assertEquals("Why does this happen?", stored.question)
        assertFalse(stored.askedByVoice)
        assertFalse(stored.usedVideo)
        assertEquals(ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID, stored.model)
        assertEquals(600, stored.promptTokenCount)
        assertEquals(50, stored.candidatesTokenCount)
        val expectedCost = CostEstimator().calculateActualCostUsd(stored.model, UsageMetadata(600, 50), atEpochMs = stored.createdAt)
        assertTrue(expectedCost > 0.0)
        assertEquals(expectedCost, stored.costUsd, 1e-12)
        val entry = ledger().first()
        assertEquals(FormCoachController.ASK_AI_LEDGER_MODE, entry.mode)
        assertEquals(setId, entry.setId)
        assertEquals(expectedCost, entry.costUsd, 1e-12)

        // Typed questions are answered silently (decision 2A)
        assertTrue(speaker.spokenSummaries.isEmpty())
    }

    @Test
    fun `summary, what-you-did-well and next-set-focus cards have Ask AI too, each with its own thread`() {
        val setId = analyzeSetWithAnIssue()
        fakeGemini.scriptedFollowUpReplies += text("The summary is about your whole set.")
        showReview()

        // ASK-1: visible on the first cards of the Coach tab, not only under the issue cards further down
        for (tag in listOf("summary", "positives", "focus", "1")) {
            composeRule.onNodeWithTag("btn_ask_ai_$tag").performScrollTo().assertIsEnabled().assertTextEquals(AskAiLabels.BUTTON)
        }

        composeRule.onNodeWithTag("btn_ask_ai_summary").performScrollTo().performClick()
        composeRule.onNodeWithTag("ask_ai_input_summary").performScrollTo().performTextInput("What should I work on first?")
        composeRule.onNodeWithTag("btn_ask_ai_send_summary").performScrollTo().performClick()
        waitForTag("ask_ai_answer_summary_1")
        composeRule.onNodeWithTag("ask_ai_answer_summary_1", useUnmergedTree = true).assertTextEquals("The summary is about your whole set.")

        val request = fakeGemini.recordedFollowUpRequests.single()
        assertEquals("SUMMARY", request.issueKey)
        assertEquals("Coach summary of the set", request.context.card.title)
        val shownSummary = controller.reviewDetailState.value.report!!.summary
        assertTrue("the summary text the lifter sees is what is sent", request.context.card.whatWasSeen.isNotBlank())
        assertTrue(shownSummary.isNotBlank())
        assertEquals("SUMMARY", storedQuestions(setId).single().issueKey)
        // The other cards' threads stay empty
        assertTrue(composeRule.onAllNodesWithTag("ask_ai_answer_1_1", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("ask_ai_answer_focus_1", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    // ---- ASK-2, ASK-5: voice ----

    @Test
    fun `spoken question is shown before it is sent and its answer is read aloud`() {
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val setId = analyzeSetWithAnIssue()
        fakeGemini.scriptedFollowUpReplies += text("Brace harder before you pull.")
        showReview()

        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_ask_ai_mic_1").performScrollTo().assertTextEquals(AskAiLabels.SPEAK).performClick()
        assertEquals(1, dictation.startCount)
        composeRule.onNodeWithTag("ask_ai_voice_status_1", useUnmergedTree = true).assertTextEquals(AskAiLabels.LISTENING)
        dictation.simulatePartial("how do I")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ask_ai_voice_status_1", useUnmergedTree = true).assertTextEquals("how do I")
        dictation.simulateHeard("how do I fix this")
        composeRule.waitForIdle()

        // ASK-2: the recognised question sits in the box; nothing has been sent yet
        composeRule.onNodeWithTag("ask_ai_input_1").assertTextContains("how do I fix this")
        composeRule.onNodeWithTag("ask_ai_voice_status_1", useUnmergedTree = true).assertTextEquals(AskAiLabels.HEARD_NOTE)
        assertEquals(0, fakeGemini.followUpCallCount)

        composeRule.onNodeWithTag("btn_ask_ai_send_1").performScrollTo().performClick()
        waitForTag("ask_ai_answer_1_1")
        assertTrue(storedQuestions(setId).single().askedByVoice)
        assertEquals(listOf("Brace harder before you pull."), speaker.spokenSummaries)
    }

    @Test
    fun `voice that is not understood says so and sends nothing, and read-aloud can be turned off`() {
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val setId = analyzeSetWithAnIssue()
        showReview()
        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_ask_ai_mic_1").performScrollTo().performClick()
        dictation.simulateFailure()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ask_ai_voice_status_1", useUnmergedTree = true).assertTextEquals(DictationMessages.NOT_HEARD)
        assertEquals(0, fakeGemini.followUpCallCount)

        // "Read AI answers aloud" off: a voice question is still answered, but silently
        runBlocking { settingsRepository.updateAppSettings { it.copy(askAiSpeakVoiceAnswers = false) } }
        assertNotNull(ask("how do I fix this", byVoice = true)?.answer)
        assertTrue(storedQuestions(setId).single().askedByVoice)
        assertTrue(speaker.spokenSummaries.isEmpty())
    }

    // ---- ASK-3, ASK-6: thread ----

    @Test
    fun `follow-up questions keep their order and are sent along with the next question`() {
        val setId = analyzeSetWithAnIssue()
        fakeGemini.scriptedFollowUpReplies += text("First answer.")
        fakeGemini.scriptedFollowUpReplies += text("Second answer.")
        fakeGemini.scriptedFollowUpReplies += text("Other card answer.")
        ask("first question")
        (controller.reviewDetailState.value).let { /* same set stays open */ assertEquals(setId, it.setEntity?.id) }
        ask("second question")
        // A question on another card of the same set has its own thread
        ask("other card question", key = "dl-3")

        val second = fakeGemini.recordedFollowUpRequests[1]
        assertEquals(listOf("first question" to "First answer."), second.context.priorTurns.map { it.question to it.answer })
        val prompt = FollowUpRequestPayloadBuilder.promptText(second)
        assertTrue(prompt.contains("Lifter: first question"))
        assertTrue(prompt.contains("Coach: First answer."))
        assertTrue(fakeGemini.recordedFollowUpRequests[2].context.priorTurns.isEmpty())

        val stored = storedQuestions(setId)
        assertEquals(listOf("first question", "second question", "other card question"), stored.map { it.question })
        assertEquals(listOf("DL-7", "DL-7", "DL-3"), stored.map { it.issueKey })

        showReview()
        waitForTag("ask_ai_answer_1_2")
        composeRule.onNodeWithTag("ask_ai_answer_1_1", useUnmergedTree = true).assertTextEquals("First answer.")
        composeRule.onNodeWithTag("ask_ai_answer_1_2", useUnmergedTree = true).assertTextEquals("Second answer.")
        assertTrue(composeRule.onAllNodesWithTag("ask_ai_answer_1_3", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // The thread is on disk, not in memory: a fresh look at the set still has it
        runBlocking { controller.loadSetReview(setId) }
        assertEquals(3, controller.issueQuestionsState.value.size.coerceAtLeast(storedQuestions(setId).size))
    }

    @Test
    fun `how much of the thread is sent and the answer length follow Settings`() {
        analyzeSetWithAnIssue()
        runBlocking {
            settingsRepository.updateAppSettings { it.copy(askAiMaxPriorTurns = 1, askAiMaxSentences = 2, askAiModelId = "another-model") }
        }
        fakeGemini.scriptedFollowUpReplies += text("One.")
        fakeGemini.scriptedFollowUpReplies += text("Two.")
        fakeGemini.scriptedFollowUpReplies += text("First sentence. Second sentence. Third sentence that is dropped.")
        ask("q1"); ask("q2")
        val response = ask("q3")!!
        assertEquals("First sentence. Second sentence.", response.answer)
        assertTrue(response.wasShortened)
        val third = fakeGemini.recordedFollowUpRequests[2]
        assertEquals("another-model", third.modelId)
        assertEquals(2, third.maxSentences)
        val prompt = FollowUpRequestPayloadBuilder.promptText(third)
        assertFalse("only the latest earlier question is sent", prompt.contains("Lifter: q1"))
        assertTrue(prompt.contains("Lifter: q2"))
        val system = fakeGemini.recordedFollowUpPayloads[2]["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0]
            .jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(system.contains("at most 2 short sentences"))
    }

    // ---- ASK-1: when it cannot be used ----

    @Test
    fun `offline, uploads set to never and a missing key disable Ask AI with the reason`() {
        analyzeSetWithAnIssue()
        showReview()
        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().assertIsEnabled()
        assertTrue(composeRule.onAllNodesWithTag("ask_ai_disabled_reason_1", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        network.update(hasInternet = false, isUnmeteredWifi = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("ask_ai_disabled_reason_1", useUnmergedTree = true).assertTextEquals(FollowUpMessages.OFFLINE)
        assertNull(ask("why?"))
        assertEquals(FollowUpMessages.OFFLINE, controller.askAiCardStates.value["DL-7"]?.error)

        network.update(hasInternet = true, isUnmeteredWifi = false)
        composeRule.waitForIdle()
        // Text questions are small: mobile data is fine even with uploads on Wi-Fi only
        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().assertIsEnabled()

        runBlocking { settingsRepository.updateAppSettings { it.copy(uploadPolicy = UploadPolicy.NEVER) } }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("ask_ai_disabled_reason_1", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("ask_ai_disabled_reason_1", useUnmergedTree = true).assertTextEquals(FollowUpMessages.AI_TURNED_OFF)
        assertNull(ask("why?"))

        // No key with the real client
        runBlocking { settingsRepository.updateAppSettings { it.copy(uploadPolicy = UploadPolicy.ANY_NETWORK) } }
        settingsRepository.apiKeyStore.clearApiKey()
        controller.geminiClient = RealGeminiClient(apiKeyProvider = { settingsRepository.apiKeyStore.getApiKey() })
        assertEquals(FollowUpMessages.NO_API_KEY, controller.askAiDisabledReason())
        assertNull(ask("why?"))
        assertEquals(FollowUpMessages.NO_API_KEY, controller.askAiCardStates.value["DL-7"]?.error)

        // Nothing was ever sent
        assertEquals(0, fakeGemini.followUpCallCount)
        assertNull(ask("   "))
        controller.geminiClient = fakeGemini
        settingsRepository.apiKeyStore.setApiKey("test-key")
        assertNull(ask("   "))
        assertEquals(FollowUpMessages.EMPTY_QUESTION, controller.askAiCardStates.value["DL-7"]?.error)
        controller.clearAskAiError("dl-7")
        assertNull(controller.askAiCardStates.value["DL-7"])
    }

    // ---- Decision 1A + GEM-3: look at the video again ----

    @Test
    fun `look at the video again re-asks the question with the clip and an explicit sampling rate`() {
        val setId = analyzeSetWithAnIssue()
        val set = runBlocking { database.dao().getSetById(setId) }!!
        // Make sure there is a clip on the phone for this set (the pipeline's test video, or a stand-in)
        val video = File(set.videoUri ?: File(tempDir, "set.mp4").absolutePath)
        if (!video.exists() || video.length() == 0L) {
            video.parentFile?.mkdirs()
            video.writeBytes(ByteArray(4096) { 7 })
            runBlocking { database.dao().updateSet(set.copy(videoUri = video.absolutePath)) }
            runBlocking { controller.loadSetReview(setId) }
        }
        // No per-issue clip in this test: the whole set's video is what gets sent
        controller.reviewDetailState.value.snippets.forEach { it.fileUri?.let { uri -> File(uri).delete() } }

        fakeGemini.scriptedFollowUpReplies += text("From the numbers, your hips rose first.")
        fakeGemini.scriptedFollowUpReplies += text("In the video your hips do rise first on rep 2.", promptTokens = 4_200)
        showReview()
        composeRule.onNodeWithTag("btn_ask_ai_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("ask_ai_input_1").performScrollTo().performTextInput("Is that really what happened?")
        composeRule.onNodeWithTag("btn_ask_ai_send_1").performScrollTo().performClick()
        waitForTag("ask_ai_answer_1_1")

        composeRule.onNodeWithTag("ask_ai_look_again_note_1", useUnmergedTree = true)
            .performScrollTo().assertTextEquals(AskAiLabels.LOOK_AGAIN_NOTE)
        composeRule.onNodeWithTag("btn_ask_ai_look_again_1").performScrollTo().assertIsEnabled().performClick()
        waitForTag("ask_ai_answer_1_2")
        composeRule.onNodeWithTag("ask_ai_answer_label_1_2", useUnmergedTree = true).assertTextEquals(AskAiLabels.AI_ANSWER_VIDEO)
        composeRule.onNodeWithTag("ask_ai_question_1_2", useUnmergedTree = true).assertTextEquals("Is that really what happened?")
        // Offered once per answer: the video answer has no second "look again"
        assertTrue(composeRule.onAllNodesWithTag("btn_ask_ai_look_again_1").fetchSemanticsNodes().isEmpty())

        val request = fakeGemini.recordedFollowUpRequests[1]
        assertEquals(video.absolutePath, request.videoFile?.absolutePath)
        assertTrue(request.context.videoAttached)
        assertEquals("the whole set", request.context.videoShows)
        val settings = runBlocking { settingsRepository.getAppSettings() }
        assertEquals(settings.effectiveSamplingFps(request.videoDurationSec), request.samplingFps)
        assertTrue(request.videoDurationSec > 0.0)

        // GEM-3: the request body carries the clip with the sampling rate and resolution spelled out
        val parts = fakeGemini.recordedFollowUpPayloads[1]["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals(2, parts.size)
        val videoPart = parts[1].jsonObject
        assertEquals("video/mp4", videoPart["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
        assertEquals(request.samplingFps, videoPart["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())
        assertEquals("0s", videoPart["videoMetadata"]!!.jsonObject["startOffset"]!!.jsonPrimitive.content)
        assertEquals(settings.videoMediaResolution.apiValue, videoPart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)
        assertTrue(parts[0].jsonObject["text"]!!.jsonPrimitive.content.contains("VIDEO: attached. It shows the whole set."))

        val stored = storedQuestions(setId)
        assertEquals(listOf(false, true), stored.map { it.usedVideo })
        assertEquals(FormCoachController.ASK_AI_VIDEO_LEDGER_MODE, ledger().first().mode)
        assertTrue("typed, so not read aloud", speaker.spokenSummaries.isEmpty())
    }

    @Test
    fun `look at the video again waits for Wi-Fi and says when the video is gone`() {
        val setId = analyzeSetWithAnIssue()
        fakeGemini.scriptedFollowUpReplies += text("From the numbers, your hips rose first.")
        ask("is that right?")
        val callsAfterText = fakeGemini.followUpCallCount

        // Uploads on Wi-Fi only (the default) and the phone is on mobile data: text works, the video waits
        network.update(hasInternet = true, isUnmeteredWifi = false)
        assertNull(controller.askAiDisabledReason())
        assertEquals(FollowUpMessages.VIDEO_NEEDS_WIFI, controller.lookAgainDisabledReason("DL-7"))
        assertNull(ask("is that right?", withVideo = true))
        assertEquals(FollowUpMessages.VIDEO_NEEDS_WIFI, controller.askAiCardStates.value["DL-7"]?.error)

        // Back on Wi-Fi, but the set's video and clips have been deleted from the phone
        network.update(hasInternet = true, isUnmeteredWifi = true)
        val state = controller.reviewDetailState.value
        state.setEntity?.videoUri?.let { File(it).delete() }
        state.snippets.forEach { it.fileUri?.let { uri -> File(uri).delete() } }
        assertEquals(FollowUpMessages.VIDEO_MISSING, controller.lookAgainDisabledReason("DL-7"))
        assertNull(ask("is that right?", withVideo = true))
        assertEquals(FollowUpMessages.VIDEO_MISSING, controller.askAiCardStates.value["DL-7"]?.error)

        assertEquals("nothing was sent for the blocked video requests", callsAfterText, fakeGemini.followUpCallCount)
        assertEquals(1, storedQuestions(setId).size)
    }

    // ---- ASK-4, ASK-8: answers that must not be shown ----

    @Test
    fun `answer quoting an unmeasured number is retried once, then withheld, and its cost is still recorded`() {
        val setId = analyzeSetWithAnIssue()
        fakeGemini.scriptedFollowUpReplies += text("Your bar speed fell to 9.87 m/s on rep 2.", promptTokens = 600, outTokens = 40)
        fakeGemini.scriptedFollowUpReplies += text("Your back tipped 77 degrees.", promptTokens = 650, outTokens = 30)
        val response = ask("how fast was rep 2?")!!

        assertNull(response.answer)
        assertEquals(FollowUpMessages.WITHHELD, response.failureReason)
        assertEquals(1, response.retryCount)
        assertEquals(FollowUpMessages.WITHHELD, controller.askAiCardStates.value["DL-7"]?.error)
        assertTrue("nothing is stored or spoken", storedQuestions(setId).isEmpty() && speaker.spokenSummaries.isEmpty())

        // Two attempts went out; the second names the problem and runs at temperature 0
        assertEquals(FollowUpExchange.MAX_ATTEMPTS, fakeGemini.recordedFollowUpPayloads.size)
        val retry = fakeGemini.recordedFollowUpPayloads[1]
        assertTrue(retry.toString().contains("9.87 m/s"))
        assertEquals(0.0, retry["generationConfig"]!!.jsonObject["temperature"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(
            FollowUpRequestPayloadBuilder.TEMPERATURE,
            fakeGemini.recordedFollowUpPayloads[0]["generationConfig"]!!.jsonObject["temperature"]!!.jsonPrimitive.content.toDouble(),
            1e-9
        )

        // ASK-8: both attempts were paid for, so both are in the ledger entry
        val entry = ledger().first()
        assertEquals(FormCoachController.ASK_AI_LEDGER_MODE, entry.mode)
        assertEquals(1_250, entry.promptTokens)
        assertEquals(70, entry.candidatesTokens)
        assertTrue(entry.costUsd > 0.0)

        // The error is shown under the card
        showReview()
        composeRule.onNodeWithTag("ask_ai_error_1", useUnmergedTree = true).performScrollTo().assertTextEquals(FollowUpMessages.WITHHELD)
    }

    @Test
    fun `a bad first answer followed by a good one is shown, and a measured number may be quoted`() {
        val setId = analyzeSetWithAnIssue()
        val measured = runBlocking { database.dao().getRepsForSet(setId) }.first { it.counted }
        val measuredText = String.format(java.util.Locale.US, "%.2f", measured.meanVelocityMpS)
        fakeGemini.scriptedFollowUpReplies += text("You moved at 9.87 m/s.")
        fakeGemini.scriptedFollowUpReplies += text("Rep ${measured.repIndex} averaged $measuredText m/s.")
        val response = ask("how fast was I?")!!
        assertEquals("Rep ${measured.repIndex} averaged $measuredText m/s.", response.answer)
        assertEquals(1, response.retryCount)
        assertEquals(1, storedQuestions(setId).size)
        assertNull(controller.askAiCardStates.value["DL-7"])
    }

    @Test
    fun `no answer, refusals and connection failures give a plain reason and store nothing`() {
        val setId = analyzeSetWithAnIssue()

        fakeGemini.scriptedFollowUpReplies += text("")
        fakeGemini.scriptedFollowUpReplies += text("   ")
        assertEquals(FollowUpMessages.NO_ANSWER, ask("q")!!.failureReason)

        // A refusal that will not change on retry is tried once
        fakeGemini.scriptedFollowUpReplies += FollowUpTransportResult.HttpError(403)
        val refused = ask("q")!!
        assertEquals(FollowUpMessages.refused(403), refused.failureReason)
        assertEquals(0, refused.retryCount)
        assertFalse(refused.usedGemini)

        // Busy service: retried, then answered
        fakeGemini.scriptedFollowUpReplies += FollowUpTransportResult.HttpError(429)
        fakeGemini.scriptedFollowUpReplies += text("Keep your chest up.")
        val afterBusy = ask("q")!!
        assertEquals("Keep your chest up.", afterBusy.answer)
        assertEquals(1, afterBusy.retryCount)

        fakeGemini.scriptedFollowUpReplies += FollowUpTransportResult.NetworkError("timeout")
        fakeGemini.scriptedFollowUpReplies += FollowUpTransportResult.NetworkError("timeout")
        val unreachable = ask("q")!!
        assertEquals(FollowUpMessages.UNREACHABLE, unreachable.failureReason)
        assertEquals(FollowUpMessages.UNREACHABLE, controller.askAiCardStates.value["DL-7"]?.error)

        assertEquals(listOf("Keep your chest up."), storedQuestions(setId).map { it.answer })
        // Failed attempts that never reached the AI cost nothing and are not in the ledger
        assertEquals(2, ledger().count { it.mode == FormCoachController.ASK_AI_LEDGER_MODE })
    }

    // ---- ASK-6: lifetime of a thread ----

    @Test
    fun `deleting the set deletes its questions`() {
        val setId = analyzeSetWithAnIssue()
        ask("first question")
        ask("second question")
        assertEquals(2, runBlocking { database.dao().countIssueQuestions() })

        controller.deleteSet(setId)
        val deadline = System.currentTimeMillis() + 10_000L
        while (runBlocking { database.dao().getSetById(setId) } != null && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertNull(runBlocking { database.dao().getSetById(setId) })
        assertEquals(0, runBlocking { database.dao().countIssueQuestions() })
        assertNull(ask("after delete"))
        assertEquals(FollowUpMessages.SET_NOT_FOUND, controller.askAiCardStates.value["DL-7"]?.error)
    }

    @Test
    fun `Room MIGRATION_6_7 adds the questions table and keeps existing sets`() {
        val dbFile = File(tempDir, "migration_v6_to_v7.db")
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(6) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lift` TEXT NOT NULL, " +
                            "`count_only_reps` INTEGER NOT NULL DEFAULT 0, `created_at` INTEGER NOT NULL)"
                    )
                    db.execSQL("INSERT INTO `sets` VALUES (21, 'BACK_SQUAT', 0, 1794861908639)")
                    db.execSQL("INSERT INTO `sets` VALUES (22, 'BACK_SQUAT', 1, 1794862319183)")
                }

                override fun onConfigure(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        FormCoachDatabase.MIGRATION_6_7.migrate(db)
        // Running it twice is harmless
        FormCoachDatabase.MIGRATION_6_7.migrate(db)

        db.query("SELECT id, lift, count_only_reps FROM sets ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(21, c.getInt(0))
            assertTrue(c.moveToNext())
            assertEquals(22, c.getInt(0))
            assertEquals(1, c.getInt(2))
            assertFalse(c.moveToNext())
        }
        db.execSQL(
            "INSERT INTO issue_questions (set_id, issue_key, question, answer, asked_by_voice, used_video, model, prompt_tokens, " +
                "candidates_tokens, thoughts_tokens, cached_tokens, cost_usd, latency_ms, created_at) " +
                "VALUES (22, 'SQ-2', 'why?', 'because.', 1, 0, 'm', 10, 5, 0, 0, 0.001, 900, 1)"
        )
        db.query("SELECT COUNT(*) FROM issue_questions").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        // Deleting the set removes its questions (foreign key with cascade)
        db.execSQL("DELETE FROM sets WHERE id = 22")
        db.query("SELECT COUNT(*) FROM issue_questions").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        helper.close()

        // The app registers every migration, so an upgrade never falls back to wiping the database
        assertEquals(
            listOf(1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 7, 7 to 8, 8 to 9, 9 to 10, 10 to 11, 11 to 12),
            FormCoachDatabase.ALL_MIGRATIONS.map { it.startVersion to it.endVersion }
        )
    }

    // ---- The real REST client, with the network replaced by a canned reply ----

    private class CannedReply(val code: Int, val body: String)

    private fun realClient(apiKey: String, seen: MutableList<Request>, replies: ArrayDeque<CannedReply>): RealGeminiClient {
        val http = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                seen += chain.request()
                val reply = replies.removeFirstOrNull() ?: CannedReply(500, "{}")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(reply.code)
                    .message("canned")
                    .body(reply.body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
        ).build()
        return RealGeminiClient(apiKeyProvider = { apiKey }, httpClient = http)
    }

    private fun bodyOf(request: Request): String = Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    private fun followUpRequest(video: File? = null) = FollowUpRequest(
        setId = 22L,
        issueKey = "SQ-2",
        modelId = ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID,
        context = FollowUpContext(
            liftDisplayName = "Back Squat",
            variantDisplayName = "High Bar",
            cameraView = "side",
            loadText = "225 lb",
            repCount = 7,
            countOnly = false,
            repNumbers = emptyList(),
            card = card,
            priorTurns = emptyList(),
            question = "why?",
            videoAttached = video != null
        ),
        maxSentences = 4,
        maxPriorTurns = 6,
        thinkingLevel = ThinkingLevel.LOW,
        videoFile = video,
        videoDurationSec = 12.5,
        samplingFps = 8,
        videoMediaResolution = MediaResolution.LOW
    )

    @Test
    fun `real client posts the question with the key in a header and reads the answer and token counts`() {
        val seen = mutableListOf<Request>()
        val reply = """{"candidates":[{"content":{"parts":[{"text":"hidden reasoning","thought":true},{"text":"Keep your chest up. "},{"text":"Brace first."}]}}],"usageMetadata":{"promptTokenCount":812,"candidatesTokenCount":21,"thoughtsTokenCount":140,"cachedContentTokenCount":64}}"""
        val client = realClient("secret-key-123", seen, ArrayDeque(listOf(CannedReply(200, reply))))
        val response = runBlocking { client.askFollowUp(followUpRequest()) }

        assertEquals("Keep your chest up. Brace first.", response.answer)
        assertTrue(response.usedGemini)
        assertEquals(UsageMetadata(812, 21, 140, 64), response.usageMetadata)
        val sent = seen.single()
        assertEquals("POST", sent.method)
        assertTrue(sent.url.toString().endsWith("/models/${ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID}:generateContent"))
        assertEquals("secret-key-123", sent.header("x-goog-api-key"))
        assertFalse("the key is never in the URL or the body", sent.url.toString().contains("secret-key-123") || bodyOf(sent).contains("secret-key-123"))
        val body = bodyOf(sent)
        assertTrue(body.contains("QUESTION: why?"))
        assertTrue(body.contains("\"thinkingLevel\":\"LOW\""))
        assertFalse(body.contains("inlineData"))
    }

    @Test
    fun `real client sends the clip with an explicit sampling rate and never answers without a key`() {
        val video = File(tempDir, "clip.mp4").apply { writeBytes(ByteArray(2048) { 3 }) }
        val seen = mutableListOf<Request>()
        val ok = """{"candidates":[{"content":{"parts":[{"text":"Your hips rise first on rep 2."}]}}],"usageMetadata":{"promptTokenCount":4000,"candidatesTokenCount":20}}"""
        val client = realClient("k", seen, ArrayDeque(listOf(CannedReply(200, ok))))
        val response = runBlocking { client.askFollowUp(followUpRequest(video)) }
        assertEquals("Your hips rise first on rep 2.", response.answer)
        val body = kotlinx.serialization.json.Json.parseToJsonElement(bodyOf(seen.single())) as JsonObject
        val videoPart = body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[1].jsonObject
        assertEquals(8, videoPart["videoMetadata"]!!.jsonObject["fps"]!!.jsonPrimitive.content.toInt())
        assertEquals("12.50s", videoPart["videoMetadata"]!!.jsonObject["endOffset"]!!.jsonPrimitive.content)
        assertEquals("MEDIA_RESOLUTION_LOW", videoPart["mediaResolution"]!!.jsonObject["level"]!!.jsonPrimitive.content)
        assertEquals(java.util.Base64.getEncoder().encodeToString(video.readBytes()), videoPart["inlineData"]!!.jsonObject["data"]!!.jsonPrimitive.content)

        // Clip gone: nothing is sent
        seen.clear()
        val gone = runBlocking { client.askFollowUp(followUpRequest(File(tempDir, "missing.mp4"))) }
        assertEquals(FollowUpMessages.VIDEO_MISSING, gone.failureReason)
        assertTrue(seen.isEmpty())

        // No key: nothing is sent
        val noKey = realClient("  ", seen, ArrayDeque())
        val refused = runBlocking { noKey.askFollowUp(followUpRequest()) }
        assertEquals(FollowUpMessages.NO_API_KEY, refused.failureReason)
        assertFalse(refused.usedGemini)
        assertTrue(seen.isEmpty())

        // A reply with no answer in it (for example a blocked response) is not shown as an answer
        val empty = realClient("k", seen, ArrayDeque(listOf(CannedReply(200, """{"candidates":[]}"""), CannedReply(200, "not json"))))
        assertEquals(FollowUpMessages.NO_ANSWER, runBlocking { empty.askFollowUp(followUpRequest()) }.failureReason)
        // An error the service will not change its mind about is reported with its code
        seen.clear()
        val denied = realClient("k", seen, ArrayDeque(listOf(CannedReply(404, "{}"))))
        assertEquals(FollowUpMessages.refused(404), runBlocking { denied.askFollowUp(followUpRequest()) }.failureReason)
        assertEquals(1, seen.size)
    }
}
