package com.example.formcoach.core

import com.example.formcoach.core.cues.SpokenText
import org.junit.Assert.assertEquals
import org.junit.Test

/** GEM-7 (owner report 2026-11-22): the spoken coach summary said "representative" for "rep". */
class SpokenTextTest {
    @Test
    fun `rep is spelled out for speech and other words are left alone`() {
        assertEquals("Solid 7-repetition set of high-bar squats.", SpokenText.forSpeech("Solid 7-rep set of high-bar squats."))
        assertEquals("On a couple of repetitions your hips rose early.", SpokenText.forSpeech("On a couple of reps your hips rose early."))
        assertEquals("Repetition 3 was the slowest repetition.", SpokenText.forSpeech("Rep 3 was the slowest rep."))
        assertEquals("Repetitions 1-3 looked crisp.", SpokenText.forSpeech("Reps 1-3 looked crisp."))
        // Words that only contain the letters are untouched.
        val other = "Keep your representative warm-up, repeat the setup and prepare to brace."
        assertEquals(other, SpokenText.forSpeech(other))
    }
}
