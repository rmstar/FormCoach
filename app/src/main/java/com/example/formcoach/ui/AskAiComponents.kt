package com.example.formcoach.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.formcoach.audio.DictationMessages
import com.example.formcoach.audio.DictationState
import com.example.formcoach.audio.QuestionDictation
import com.example.formcoach.core.gemini.FollowUpCard
import com.example.formcoach.data.db.IssueQuestionEntity
import com.example.formcoach.ui.theme.LocalFormCoachColors

/** ASK-1: everything the review screen needs to offer Ask AI under its feedback cards. */
data class AskAiScreenState(
    /** All stored questions for the set on screen, oldest first. */
    val questions: List<IssueQuestionEntity> = emptyList(),
    val cardStates: Map<String, AskAiCardState> = emptyMap(),
    /** Why questions cannot be asked right now (no key, offline, AI turned off), or null when they can. */
    val disabledReason: String? = null,
    /** Why "Look at the video again" cannot be used for a card (by card key), when it cannot. */
    val lookAgainDisabledReason: (issueKey: String) -> String? = { null },
    val dictation: QuestionDictation? = null,
    val onAsk: (issueKey: String, card: FollowUpCard, question: String, askedByVoice: Boolean, lookAtVideo: Boolean) -> Unit =
        { _, _, _, _, _ -> },
    val onDismissError: (issueKey: String) -> Unit = {}
)

/** ASK wording shown to the lifter. No model names (ASK-7). */
object AskAiLabels {
    const val BUTTON = "Ask AI"
    const val ASK_ANOTHER = "Ask another question"
    const val INPUT_HINT = "Ask about this feedback"
    const val SEND = "Send"
    const val CANCEL = "Cancel"
    const val SPEAK = "🎤 Speak"
    const val STOP_LISTENING = "Stop listening"
    const val LISTENING = "Listening… say your question"
    const val THINKING = "The AI is thinking…"
    const val THINKING_VIDEO = "The AI is watching the video again…"
    const val YOU_ASKED = "You asked"
    const val AI_ANSWER = "AI answer"
    const val AI_ANSWER_VIDEO = "AI answer (looked at the video again)"
    const val LOOK_AGAIN = "Look at the video again"
    const val LOOK_AGAIN_NOTE = "Sends this set's video to the AI again. Slower, and uses more of your AI credit."
    const val HEARD_NOTE = "Check the question, then send."
    const val ANSWER_NOTE = "AI answers can be wrong. They only use what this card and your set's numbers say."
}

/**
 * ASK-1/2/4/5/6: the Ask AI section under one feedback card: the stored thread, the button, the question box
 * with voice input, and the "look at the video again" follow-up for the latest answer.
 */
@Composable
fun AskAiSection(
    cardNumber: Int,
    issueKey: String,
    card: FollowUpCard,
    state: AskAiScreenState,
    modifier: Modifier = Modifier
) = AskAiSection(cardTag = cardNumber.toString(), issueKey = issueKey, card = card, state = state, modifier = modifier)

/** Keys and tags of the review cards that are not about one fault (ASK-1: every feedback card). */
object AskAiCards {
    const val SUMMARY_KEY = "SUMMARY"
    const val POSITIVES_KEY = "POSITIVES"
    const val NEXT_FOCUS_KEY = "NEXT_FOCUS"
    const val SUMMARY_TAG = "summary"
    const val POSITIVES_TAG = "positives"
    const val NEXT_FOCUS_TAG = "focus"
}

/** [cardTag] names the card in test tags, e.g. `btn_ask_ai_summary` or `btn_ask_ai_2` for the second issue card. */
@Composable
fun AskAiSection(
    cardTag: String,
    issueKey: String,
    card: FollowUpCard,
    state: AskAiScreenState,
    modifier: Modifier = Modifier
) {
    val key = FormCoachController.askAiCardKey(issueKey)
    val colors = LocalFormCoachColors.current
    val thread = state.questions.filter { it.issueKey == key }
    val cardState = state.cardStates[key] ?: AskAiCardState()
    val context = LocalContext.current

    var inputOpen by rememberSaveable(key) { mutableStateOf(false) }
    var questionText by rememberSaveable(key) { mutableStateOf("") }
    var cameFromVoice by rememberSaveable(key) { mutableStateOf(false) }
    var listening by rememberSaveable(key) { mutableStateOf(false) }
    var voiceMessage by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var lastSentWithVideo by rememberSaveable(key) { mutableStateOf(false) }

    val dictation = state.dictation
    val dictationState by (dictation?.stateFlow?.collectAsState() ?: androidx.compose.runtime.remember { mutableStateOf(DictationState.Idle) })

    // ASK-2: the recognised question lands in the text box so it can be checked before it is sent
    LaunchedEffect(dictationState, listening) {
        if (!listening) return@LaunchedEffect
        when (val current = dictationState) {
            is DictationState.Heard -> {
                questionText = current.text
                cameFromVoice = true
                voiceMessage = AskAiLabels.HEARD_NOTE
                listening = false
                dictation?.cancel()
            }
            is DictationState.Failed -> {
                voiceMessage = current.message
                listening = false
                dictation?.cancel()
            }
            else -> Unit
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            voiceMessage = null
            listening = true
            dictation?.start()
        } else {
            voiceMessage = DictationMessages.NEEDS_MICROPHONE
        }
    }

    fun startListening() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            voiceMessage = null
            listening = true
            dictation?.start()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Column(modifier = modifier.fillMaxWidth().testTag("ask_ai_section_$cardTag"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The thread so far (ASK-6)
        thread.forEachIndexed { index, turn ->
            Surface(
                color = colors.cardSubtle,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().testTag("ask_ai_turn_${cardTag}_${index + 1}")
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(AskAiLabels.YOU_ASKED, color = colors.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = turn.question,
                        color = colors.ink,
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("ask_ai_question_${cardTag}_${index + 1}")
                    )
                    Text(
                        text = if (turn.usedVideo) AskAiLabels.AI_ANSWER_VIDEO else AskAiLabels.AI_ANSWER,
                        color = colors.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("ask_ai_answer_label_${cardTag}_${index + 1}")
                    )
                    Text(
                        text = turn.answer,
                        color = colors.ink,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.testTag("ask_ai_answer_${cardTag}_${index + 1}")
                    )
                }
            }
        }
        if (thread.isNotEmpty()) {
            Text(AskAiLabels.ANSWER_NOTE, color = colors.mutedInk, fontSize = 11.sp, lineHeight = 15.sp)
        }

        if (cardState.pending) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("ask_ai_pending_$cardTag")
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accent)
                Text(
                    text = if (lastSentWithVideo) AskAiLabels.THINKING_VIDEO else AskAiLabels.THINKING,
                    color = colors.mutedInk,
                    fontSize = 13.sp
                )
            }
        }
        cardState.error?.let { error ->
            Text(
                text = error,
                color = colors.warning,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.testTag("ask_ai_error_$cardTag")
            )
        }

        // "Look at the video again" re-asks the latest question with the set's video attached (decision 1A)
        val latest = thread.lastOrNull()
        if (latest != null && !latest.usedVideo && !cardState.pending) {
            val lookAgainBlocked = state.disabledReason ?: state.lookAgainDisabledReason(key)
            OutlinedButton(
                onClick = {
                    lastSentWithVideo = true
                    state.onAsk(key, card, latest.question, false, true)
                },
                enabled = lookAgainBlocked == null,
                modifier = Modifier.fillMaxWidth().testTag("btn_ask_ai_look_again_$cardTag")
            ) {
                Text(AskAiLabels.LOOK_AGAIN, fontSize = 13.sp, maxLines = 1)
            }
            Text(
                text = lookAgainBlocked ?: AskAiLabels.LOOK_AGAIN_NOTE,
                color = colors.mutedInk,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.testTag("ask_ai_look_again_note_$cardTag")
            )
        }

        if (!inputOpen) {
            OutlinedButton(
                onClick = {
                    state.onDismissError(key)
                    inputOpen = true
                },
                enabled = state.disabledReason == null && !cardState.pending,
                modifier = Modifier.fillMaxWidth().testTag("btn_ask_ai_$cardTag")
            ) {
                Text(
                    text = if (thread.isEmpty()) AskAiLabels.BUTTON else AskAiLabels.ASK_ANOTHER,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1
                )
            }
            state.disabledReason?.let { reason ->
                Text(
                    text = reason,
                    color = colors.mutedInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("ask_ai_disabled_reason_$cardTag")
                )
            }
        } else {
            OutlinedTextField(
                value = questionText,
                onValueChange = { edited ->
                    questionText = edited
                    if (edited.isBlank()) cameFromVoice = false
                },
                label = { Text(AskAiLabels.INPUT_HINT) },
                minLines = 1,
                maxLines = 4,
                enabled = !cardState.pending,
                modifier = Modifier.fillMaxWidth().testTag("ask_ai_input_$cardTag")
            )
            val partial = (dictationState as? DictationState.Listening)?.partialText.orEmpty()
            val voiceLine = when {
                listening && partial.isNotBlank() -> partial
                listening -> AskAiLabels.LISTENING
                else -> voiceMessage
            }
            voiceLine?.let { line ->
                Text(
                    text = line,
                    color = colors.mutedInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("ask_ai_voice_status_$cardTag")
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (dictation != null && dictation.isAvailable) {
                    OutlinedButton(
                        onClick = {
                            if (listening) {
                                listening = false
                                dictation.cancel()
                            } else {
                                startListening()
                            }
                        },
                        enabled = !cardState.pending,
                        modifier = Modifier.testTag("btn_ask_ai_mic_$cardTag")
                    ) {
                        Text(if (listening) AskAiLabels.STOP_LISTENING else AskAiLabels.SPEAK, fontSize = 13.sp, maxLines = 1)
                    }
                }
                TextButton(
                    onClick = {
                        if (listening) {
                            listening = false
                            dictation?.cancel()
                        }
                        inputOpen = false
                        questionText = ""
                        cameFromVoice = false
                        voiceMessage = null
                    },
                    modifier = Modifier.testTag("btn_ask_ai_cancel_$cardTag")
                ) {
                    Text(AskAiLabels.CANCEL, fontSize = 13.sp)
                }
                Button(
                    onClick = {
                        lastSentWithVideo = false
                        state.onAsk(key, card, questionText, cameFromVoice, false)
                        inputOpen = false
                        questionText = ""
                        cameFromVoice = false
                        voiceMessage = null
                    },
                    enabled = questionText.isNotBlank() && !cardState.pending && state.disabledReason == null,
                    modifier = Modifier.weight(1f).testTag("btn_ask_ai_send_$cardTag")
                ) {
                    Text(AskAiLabels.SEND, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }
}
