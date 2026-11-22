package com.example.formcoach.core.cues

/**
 * GEM-7: text handed to text-to-speech. The speech engine reads the written abbreviation "rep" as
 * "representative" ("a 7-rep set" was spoken as "a 7 representative set"), so it is spelled out for speech.
 * The text on screen is not changed.
 */
object SpokenText {
    private val repWord = Regex("""\b([Rr])ep(s?)\b""")

    fun forSpeech(text: String): String =
        repWord.replace(text) { m -> "${m.groupValues[1]}epetition${m.groupValues[2]}" }
}
