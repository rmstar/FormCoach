package com.example.formcoach.core

import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.gemini.CostEstimator
import com.example.formcoach.core.gemini.FollowUpCard
import com.example.formcoach.core.gemini.FollowUpContext
import com.example.formcoach.core.gemini.FollowUpContract
import com.example.formcoach.core.gemini.FollowUpRepNumbers
import com.example.formcoach.core.gemini.FollowUpTurn
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.UsageMetadata
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ASK-3, ASK-4, ASK-7, ASK-8: the follow-up question contract ("Ask AI" on a feedback card). */
class AskAiFollowUpContractTest {

    private val card = FollowUpCard(
        title = "Hips rising faster than your chest",
        whatWasSeen = "On reps 4 and 5 your hips came up first out of the bottom.",
        whyItMatters = "It turns the squat into a good-morning and loads the lower back.",
        cue = "Chest up as you drive",
        drill = "Tempo squats with a 3 second pause",
        reps = listOf(4, 5),
        measuredOnDevice = false
    )

    private fun context(
        question: String = "Why does this happen on my last reps?",
        priorTurns: List<FollowUpTurn> = emptyList(),
        countOnly: Boolean = false,
        videoAttached: Boolean = false,
        card: FollowUpCard = this.card
    ) = FollowUpContext(
        liftDisplayName = "Back Squat",
        variantDisplayName = "High Bar",
        cameraView = "side",
        loadText = "225 lb",
        repCount = 7,
        countOnly = countOnly,
        repNumbers = listOf(
            FollowUpRepNumbers(repNumber = 1, meanSpeedMpS = 0.52, peakSpeedMpS = 0.81, barTravelCm = 61.4),
            FollowUpRepNumbers(repNumber = 7, meanSpeedMpS = 0.31, peakSpeedMpS = null, barTravelCm = null),
            FollowUpRepNumbers(repNumber = 8)
        ),
        card = card,
        priorTurns = priorTurns,
        question = question,
        videoAttached = videoAttached
    )

    // ---- Question ----

    @Test
    fun question_isCleanedAndCapped() {
        assertNull(FollowUpContract.sanitizeQuestion("   \n\t "))
        assertEquals("why do my hips shoot up?", FollowUpContract.sanitizeQuestion("  why do   my hips\nshoot up? "))
        val long = "a".repeat(2_000)
        assertEquals(FollowUpContract.MAX_QUESTION_CHARS, FollowUpContract.sanitizeQuestion(long)!!.length)
    }

    // ---- Request text (ASK-3) ----

    @Test
    fun prompt_carriesTheCardTheSetNumbersAndTheQuestion() {
        val prompt = FollowUpContract.buildPrompt(context(), maxPriorTurns = 6)
        for (expected in listOf(
            "Lift: Back Squat (High Bar)",
            "Load: 225 lb",
            "Camera view: side",
            "Reps: 7",
            "Rep 1: average speed 0.52 m/s, fastest 0.81 m/s, bar travel 61 cm",
            "Rep 7: average speed 0.31 m/s",
            "Title: Hips rising faster than your chest",
            "Source: spotted by the AI video review",
            "Reps: 4, 5",
            "What was seen: On reps 4 and 5 your hips came up first out of the bottom.",
            "Why it matters: It turns the squat into a good-morning and loads the lower back.",
            "Cue given: Chest up as you drive",
            "Drill given: Tempo squats with a 3 second pause",
            "VIDEO: not attached.",
            "QUESTION: Why does this happen on my last reps?"
        )) {
            assertTrue("prompt contains \"$expected\"", prompt.contains(expected))
        }
        // A rep with nothing measured adds no line, and speeds are flagged as approximate.
        assertFalse(prompt.contains("Rep 8"))
        assertTrue(prompt.contains("approximate"))
        assertFalse("no earlier questions, no section for them", prompt.contains("EARLIER QUESTIONS"))
        assertTrue(prompt.trimEnd().endsWith("QUESTION: Why does this happen on my last reps?"))
    }

    @Test
    fun prompt_onDeviceCardSaysNoAiWatchedAndGivesTheMeasurement() {
        val measured = card.copy(measuredOnDevice = true, measurementText = "back angle changed 14 degrees", reps = emptyList(), drill = "", cue = "", whyItMatters = "")
        val prompt = FollowUpContract.buildPrompt(context(card = measured), maxPriorTurns = 6)
        assertTrue(prompt.contains("Source: measured on the phone from body tracking (no AI watched the video for this card)"))
        assertTrue(prompt.contains("Measurement: back angle changed 14 degrees"))
        assertTrue(prompt.contains("Reps: not tied to specific reps"))
        assertFalse(prompt.contains("Cue given"))
        assertFalse(prompt.contains("Drill given"))
        assertFalse(prompt.contains("Why it matters"))
    }

    @Test
    fun prompt_countOnlySetSendsNoSpeeds() {
        val prompt = FollowUpContract.buildPrompt(context(countOnly = true), maxPriorTurns = 6)
        assertTrue(prompt.contains("Reps: 7 counted."))
        assertTrue(prompt.contains("there are no measurements for this set"))
        assertTrue(prompt.contains("MEASURED NUMBERS\nNone."))
        assertFalse("speeds of a count-only set are never sent", prompt.contains("m/s"))
    }

    @Test
    fun prompt_keepsTheThreadInOrderAndOnlyTheLatestTurns() {
        val turns = (1..5).map { FollowUpTurn("question $it", "answer $it") }
        val prompt = FollowUpContract.buildPrompt(context(priorTurns = turns), maxPriorTurns = 3)
        assertTrue(prompt.contains("EARLIER QUESTIONS ON THIS CARD"))
        assertFalse(prompt.contains("question 1"))
        assertFalse(prompt.contains("question 2"))
        val positions = (3..5).map { prompt.indexOf("Lifter: question $it") to prompt.indexOf("Coach: answer $it") }
        assertTrue(positions.all { (q, a) -> q >= 0 && a > q })
        assertEquals(positions.map { it.first }.sorted(), positions.map { it.first })
        assertTrue("the new question comes last", prompt.indexOf("QUESTION:") > positions.last().second)

        val noHistory = FollowUpContract.buildPrompt(context(priorTurns = turns), maxPriorTurns = 0)
        assertFalse(noHistory.contains("EARLIER QUESTIONS"))
    }

    @Test
    fun prompt_saysWhenTheVideoIsAttached_andUnknownsArePlain() {
        val withVideo = FollowUpContract.buildPrompt(context(videoAttached = true), maxPriorTurns = 6)
        assertTrue(withVideo.contains("VIDEO: attached. It shows the set."))
        val snippet = FollowUpContract.buildPrompt(
            context(videoAttached = true).copy(videoShows = "only the reps this card is about"),
            maxPriorTurns = 6
        )
        assertTrue(snippet.contains("VIDEO: attached. It shows only the reps this card is about."))
        val bare = FollowUpContract.buildPrompt(context().copy(cameraView = null, loadText = null), maxPriorTurns = 6)
        assertTrue(bare.contains("Load: not entered"))
        assertTrue(bare.contains("Camera view: unknown"))
    }

    @Test
    fun systemInstruction_setsTheLengthAndTheNoInventedNumbersRule() {
        val text = FollowUpContract.buildSystemInstruction(maxSentences = 4)
        assertTrue(text.contains("at most 4 short sentences"))
        assertTrue(text.contains("Never estimate, round differently or invent a speed, angle or distance"))
        assertTrue(text.contains("camera angle could not show"))
        assertTrue(text.contains("Look at the video again"))
        assertTrue(text.contains("not a doctor"))
        assertTrue(FollowUpContract.buildSystemInstruction(maxSentences = 0).contains("at most 1 short sentences"))
    }

    // ---- Answer checks (ASK-4) ----

    private val prompt = FollowUpContract.buildPrompt(context(), maxPriorTurns = 6)

    @Test
    fun answer_emptyIsRejected() {
        val result = FollowUpContract.validateAnswer("  \n ", prompt, maxSentences = 4)
        assertFalse(result.isValid)
        assertNull(result.answer)
        assertEquals(listOf("answer was empty"), result.errors)
    }

    @Test
    fun answer_markdownIsStrippedAndExtraSentencesDropped() {
        val raw = "**Your hips rise first** because your legs tire. Keep your chest up. Brace before each rep. " +
            "Try the pause squats. This fifth sentence is too much. And a sixth."
        val result = FollowUpContract.validateAnswer(raw, prompt, maxSentences = 4)
        assertTrue(result.isValid)
        assertTrue(result.wasShortened)
        assertEquals(
            "Your hips rise first because your legs tire. Keep your chest up. Brace before each rep. Try the pause squats.",
            result.answer
        )
        val short = FollowUpContract.validateAnswer("Keep your chest up.", prompt, maxSentences = 4)
        assertTrue(short.isValid)
        assertFalse(short.wasShortened)
        assertEquals("Keep your chest up.", short.answer)
    }

    @Test
    fun answer_mayQuoteMeasuredNumbers() {
        val result = FollowUpContract.validateAnswer(
            "Your first rep averaged 0.52 m/s and your last 0.31 m/s, so you slowed a lot. Bar travel was 61 cm.",
            prompt,
            maxSentences = 4
        )
        assertTrue(result.errors.toString(), result.isValid)
        // Decimal points inside numbers do not end a sentence.
        assertEquals(2, FollowUpContract.splitSentences(result.answer!!).size)
    }

    @Test
    fun answer_withAnInventedMeasurementIsNotShown() {
        for (invented in listOf(
            "Your bar speed dropped to 0.45 m/s on rep 5.",
            "Your back tipped forward about 40 degrees.",
            "Your torso leaned 35° at the bottom.",
            "The bar drifted 8 cm forward.",
            "You moved at 0.6 meters per second."
        )) {
            val result = FollowUpContract.validateAnswer(invented, prompt, maxSentences = 4)
            assertFalse(invented, result.isValid)
            assertNull(invented, result.answer)
            assertTrue(result.errors.single().startsWith("answer quotes a measurement that was not measured"))
        }
    }

    @Test
    fun answer_trainingPrescriptionsAreNotMeasurements() {
        val result = FollowUpContract.validateAnswer(
            "Do 3 sets of 5 with a 2 second pause at the bottom. Use about 70% of today's weight.",
            prompt,
            maxSentences = 4
        )
        assertTrue(result.errors.toString(), result.isValid)
    }

    @Test
    fun repairNote_namesTheProblem() {
        val note = FollowUpContract.buildRepairNote(listOf("answer quotes a measurement that was not measured: 0.45 m/s"))
        assertTrue(note.contains("0.45 m/s"))
        assertTrue(note.contains("Quote only numbers listed under MEASURED NUMBERS"))
    }

    // ---- Settings and cost (ASK-7, ASK-8) ----

    @Test
    fun settings_askAiDefaultsAreNamedAndSurviveOlderSavedSettings() {
        val defaults = ModelAndAppSettings()
        assertEquals(ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID, defaults.askAiModelId)
        assertEquals("gemini-4-hydrogen", ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID)
        assertEquals(ModelAndAppSettings.DEFAULT_ASK_AI_MAX_SENTENCES, defaults.askAiMaxSentences)
        assertEquals(ModelAndAppSettings.DEFAULT_ASK_AI_MAX_PRIOR_TURNS, defaults.askAiMaxPriorTurns)
        assertTrue(defaults.askAiSpeakVoiceAnswers)

        // Settings saved before this feature have none of the new fields: they load with the defaults.
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val older = json.decodeFromString(ModelAndAppSettings.serializer(), """{"debriefModelId":"gemini-4-carbon","flashModelId":"gemini-3.8-flash"}""")
        assertEquals("gemini-4-hydrogen", older.askAiModelId)
        assertEquals(4, older.askAiMaxSentences)

        val changed = defaults.copy(askAiModelId = "another-model", askAiMaxSentences = 2, askAiSpeakVoiceAnswers = false)
        val roundTrip = json.decodeFromString(
            ModelAndAppSettings.serializer(),
            json.encodeToString(ModelAndAppSettings.serializer(), changed)
        )
        assertEquals(changed, roundTrip)
    }

    @Test
    fun cost_followUpModelUsesItsOwnRates() {
        val estimator = CostEstimator()
        val nov30 = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS - 1_000L
        val dec12 = GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS + 11 * 86_400_000L
        val jan2 = GeminiPrices.FLASH_JAN_2027_EFFECTIVE_MS + 86_400_000L
        val usage = UsageMetadata(
            promptTokenCount = 1_000_000,
            candidatesTokenCount = 60_000,
            thoughtsTokenCount = 40_000,
            cachedContentTokenCount = 200_000
        )
        val expected = (800_000 * GeminiPrices.HYDROGEN_STANDARD.inputUsdPerMillion +
            200_000 * GeminiPrices.HYDROGEN_STANDARD.cachedInputUsdPerMillion +
            100_000 * GeminiPrices.HYDROGEN_STANDARD.outputUsdPerMillion) / 1_000_000.0
        val model = ModelAndAppSettings.DEFAULT_ASK_AI_MODEL_ID
        assertEquals(expected, estimator.calculateActualCostUsd(model, usage, atEpochMs = nov30), 1e-9)
        assertEquals(expected, estimator.calculateActualCostUsd(model, usage, atEpochMs = dec12), 1e-9)
        val estNov = estimator.estimateDebriefCost(clipDurationSec = 10.0, sampledFps = 8, keyframeCount = 0, modelId = model, atEpochMs = nov30)
        val estDec = estimator.estimateDebriefCost(clipDurationSec = 10.0, sampledFps = 8, keyframeCount = 0, modelId = model, atEpochMs = dec12)
        assertEquals(estNov.estimatedCostUsd, estDec.estimatedCostUsd, 1e-12)
        // Other models use their dated rates.
        val oneMillionIn = UsageMetadata(promptTokenCount = 1_000_000, candidatesTokenCount = 0)
        assertEquals(GeminiPrices.CARBON_THROUGH_NOV_2026.inputUsdPerMillion, estimator.calculateActualCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, oneMillionIn, nov30), 1e-9)
        assertEquals(GeminiPrices.CARBON_FROM_DEC_2026.inputUsdPerMillion, estimator.calculateActualCostUsd(ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID, oneMillionIn, dec12), 1e-9)
        assertEquals(GeminiPrices.FLASH_THROUGH_DEC_2026.inputUsdPerMillion, estimator.calculateActualCostUsd(ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID, oneMillionIn, dec12), 1e-9)
        assertEquals(GeminiPrices.FLASH_FROM_JAN_2027.inputUsdPerMillion, estimator.calculateActualCostUsd(ModelAndAppSettings.DEFAULT_FLASH_MODEL_ID, oneMillionIn, jan2), 1e-9)
    }
}
