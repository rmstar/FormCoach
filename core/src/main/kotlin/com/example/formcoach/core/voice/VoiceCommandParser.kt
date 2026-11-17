package com.example.formcoach.core.voice

import kotlinx.serialization.Serializable

/**
 * Hands-Free Rack Voice Commands ("Coach, start" & "Coach, end set"):
 * Active strictly on the Camera screen during FRAMING (before recording) and PAUSE (active recording / countdown)
 * when the lifter is at the rack away from the phone. Disabled on Review and all other screens.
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

    /** TRK-1: "Coach, check camera" before the set: say whether the camera can see what the lift needs. */
    CHECK_CAMERA
}

object VoiceCommandParser {

    private val WAKE_WORDS = listOf(
        "coaches",
        "coatch",
        "coach",
        "couch",
        "coats",
        "coat",
        "koch"
    )

    private val END_PHRASES = listOf(
        "end set",
        "and set",
        "in set",
        "inset",
        "an set",
        "end sit",
        "and sit",
        "end the set",
        "and the set",
        "end my set",
        "end it",
        "end that",
        "finish set",
        "finish the set",
        "stop set",
        "stop the set",
        "stop recording",
        "end recording",
        "done set"
    )

    private val END_SINGLE_WORDS = setOf(
        "end",
        "stop",
        "finish",
        "done"
    )

    private val START_PHRASES = listOf(
        "start set",
        "start the set",
        "start recording",
        "begin set",
        "begin recording"
    )

    private val CHECK_PHRASES = listOf(
        "check camera",
        "check the camera",
        "check my camera",
        "check cam",
        "camera check",
        "check tracking",
        "check the tracking",
        "check my tracking",
        "tracking check",
        "check framing",
        "check the framing",
        // far-field speech recognition often hears "check" as these
        "czech camera",
        "chuck camera",
        "check camra"
    )

    private val START_PREFIX_WORDS = setOf(
        "start",
        "begin",
        "record",
        "go"
    )

    fun isListeningAllowed(
        voiceCommandsEnabled: Boolean,
        contextState: VoiceCommandContextState
    ): Boolean {
        if (!voiceCommandsEnabled) return false
        return when (contextState) {
            VoiceCommandContextState.FRAMING,
            VoiceCommandContextState.PAUSE -> true
            VoiceCommandContextState.REVIEW,
            VoiceCommandContextState.ACTIVE_REP,
            VoiceCommandContextState.INACTIVE_SCREEN -> false
        }
    }

    /**
     * Parses raw ASR transcript into a [VoiceCommand] if and only if:
     * 1. Listening is allowed in [contextState],
     * 2. A wake word ("coach" or common far-field ASR homophone) precedes the command phrase, and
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
        if (normalized.isEmpty()) return null

        val tokens = normalized.split(' ')
        val wakeIdx = tokens.indexOfFirst { it in WAKE_WORDS }
        if (wakeIdx < 0 || wakeIdx >= tokens.lastIndex) return null

        val afterTokens = tokens.subList(wakeIdx + 1, tokens.size)
        val afterWake = afterTokens.joinToString(" ")
        val firstWordAfterWake = afterTokens.first()

        val candidate = when {
            CHECK_PHRASES.any { afterWake.contains(it) } ||
                (afterTokens.size == 1 && firstWordAfterWake == "check") -> VoiceCommand.CHECK_CAMERA
            END_PHRASES.any { afterWake.contains(it) } ||
                (afterTokens.size <= 2 && firstWordAfterWake in END_SINGLE_WORDS) -> VoiceCommand.END_SET
            START_PHRASES.any { afterWake.contains(it) } ||
                firstWordAfterWake in START_PREFIX_WORDS -> VoiceCommand.START_SET
            else -> null
        } ?: return null

        return when (candidate) {
            VoiceCommand.START_SET -> candidate.takeIf {
                contextState == VoiceCommandContextState.FRAMING
            }
            VoiceCommand.END_SET -> candidate.takeIf {
                contextState == VoiceCommandContextState.PAUSE || contextState == VoiceCommandContextState.FRAMING
            }
            // Only before the set: during a set the first-rep check speaks on its own (TRK-4)
            VoiceCommand.CHECK_CAMERA -> candidate.takeIf {
                contextState == VoiceCommandContextState.FRAMING
            }
        }
    }
}
