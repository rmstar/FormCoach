package com.example.formcoach.core.voice

import kotlinx.serialization.Serializable

/**
 * PRD Section 11 (line 344 — P1 Hands-Free Voice Commands):
 * "Coach, start / end set / replay last rep / what happened"
 * SpeechRecognizer is active ONLY in FRAMING, PAUSE-after-set (or between-rep pause), and REVIEW states
 * to limit battery drain and false triggers during active concentric/eccentric lifting.
 */
@Serializable
enum class VoiceCommandContextState {
    FRAMING,
    PAUSE,
    REVIEW,
    ACTIVE_REP,
    INACTIVE_SCREEN
}

@Serializable
enum class VoiceCommand {
    START_SET,
    END_SET,
    REPLAY_LAST_REP,
    WHAT_HAPPENED
}

object VoiceCommandParser {

    fun isListeningAllowed(
        voiceCommandsEnabled: Boolean,
        contextState: VoiceCommandContextState
    ): Boolean {
        if (!voiceCommandsEnabled) return false
        return when (contextState) {
            VoiceCommandContextState.FRAMING,
            VoiceCommandContextState.PAUSE,
            VoiceCommandContextState.REVIEW -> true
            VoiceCommandContextState.ACTIVE_REP,
            VoiceCommandContextState.INACTIVE_SCREEN -> false
        }
    }

    /**
     * Parses raw ASR transcript into a [VoiceCommand] if and only if:
     * 1. Listening is allowed in [contextState],
     * 2. The wake word `"coach"` precedes the command phrase, and
     * 3. The command is valid for [contextState].
     */
    fun parseTranscript(
        rawTranscript: String,
        contextState: VoiceCommandContextState,
        voiceCommandsEnabled: Boolean = true
    ): VoiceCommand? {
        if (!isListeningAllowed(voiceCommandsEnabled, contextState)) return null
        val normalized = rawTranscript
            .lowercase()
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val coachIdx = normalized.indexOf("coach")
        if (coachIdx < 0) return null
        val afterWake = normalized.substring(coachIdx + "coach".length).trim()
        if (afterWake.isEmpty()) return null

        val candidate = when {
            afterWake.contains("replay last rep") ||
                afterWake.contains("replay rep") ||
                afterWake == "replay" -> VoiceCommand.REPLAY_LAST_REP
            afterWake.contains("what happened") ||
                afterWake.contains("read summary") ||
                afterWake.contains("debrief") -> VoiceCommand.WHAT_HAPPENED
            afterWake.contains("end set") ||
                afterWake.contains("finish set") ||
                afterWake.contains("stop set") ||
                afterWake == "done" -> VoiceCommand.END_SET
            afterWake.startsWith("start") ||
                afterWake.contains("begin set") -> VoiceCommand.START_SET
            else -> null
        } ?: return null

        return when (candidate) {
            VoiceCommand.START_SET -> candidate.takeIf {
                contextState == VoiceCommandContextState.FRAMING || contextState == VoiceCommandContextState.REVIEW
            }
            VoiceCommand.END_SET -> candidate.takeIf {
                contextState == VoiceCommandContextState.PAUSE || contextState == VoiceCommandContextState.FRAMING
            }
            VoiceCommand.REPLAY_LAST_REP,
            VoiceCommand.WHAT_HAPPENED -> candidate.takeIf {
                contextState == VoiceCommandContextState.REVIEW || contextState == VoiceCommandContextState.PAUSE
            }
        }
    }
}
