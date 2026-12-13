package com.voicepad.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenStreamTest {

    /** Everything [SpokenStream] says for [text] when it arrives in [deltas]. */
    private fun spoken(deltas: List<String>, maxChars: Int = 240): List<String> {
        val stream = SpokenStream(maxChars)
        val out = mutableListOf<String>()
        for (delta in deltas) out += stream.accept(delta)
        out += stream.finish()
        return out
    }

    /** [text] arriving as single characters — the worst case a token stream can produce. */
    private fun charByChar(text: String, maxChars: Int = 240) =
        spoken(text.map { it.toString() }, maxChars)

    @Test fun speaksEachSentenceAsItCloses() {
        val stream = SpokenStream()

        // Nothing yet: a full stop with no whitespace after it may still be a decimal.
        assertEquals(emptyList<String>(), stream.accept("Hello there."))
        assertEquals(listOf("Hello there."), stream.accept(" How are"))
        // Closed, but still held: the voice gets it when the reply ends.
        assertEquals(emptyList<String>(), stream.accept(" you?"))
        assertEquals(listOf("How are you?"), stream.finish())
    }

    @Test fun whereTheDeltasFallMakesNoDifference() {
        val reply = "She looks up. \"Did you hear that?\" Her hand finds the lantern. " +
            "The wind answers first!\nNothing moves after that."
        val expected = charByChar(reply)

        assertTrue("a multi-sentence reply should produce several chunks", expected.size > 1)
        // One blob, two halves, every half, and character by character all agree.
        assertEquals(expected, spoken(listOf(reply)))
        for (cut in 1 until reply.length) {
            assertEquals(
                "cut at $cut",
                expected,
                spoken(listOf(reply.substring(0, cut), reply.substring(cut))),
            )
        }
    }

    @Test fun theTailIsSpokenWithOrWithoutPunctuation() {
        assertEquals(listOf("One.", "Two."), spoken(listOf("One. ", "Two.")))
        // A reply cut short mid-sentence still gets said.
        assertEquals(listOf("One.", "and then"), spoken(listOf("One. ", "and then")))
    }

    @Test fun finishingTwiceSaysNothingTwice() {
        val stream = SpokenStream()
        stream.accept("All of it.")
        assertEquals(listOf("All of it."), stream.finish())
        assertEquals(emptyList<String>(), stream.finish())
    }

    @Test fun resetDropsWhatWasBuffered() {
        val stream = SpokenStream()
        stream.accept("Half a sent")
        stream.reset()
        assertEquals(emptyList<String>(), stream.finish())
    }

    @Test fun stageDirectionsAreNeverSpokenAndNeverSplitOn() {
        // The full stop inside the asterisks is not a sentence boundary: splitting
        // there would leave "*She smiles." unbalanced, and an unbalanced direction
        // is no longer recognised as one — it would be read out loud.
        assertEquals(
            listOf("Hello."),
            spoken(listOf("*She smiles. Then waits.* Hello. ")),
        )
        // A direction with nothing else in it cleans away to silence and is dropped.
        assertEquals(emptyList<String>(), spoken(listOf("*She smiles.*")))
        assertEquals(emptyList<String>(), spoken(listOf("*He turns away.* ", "*And waits.*")))
    }

    @Test fun aDirectionSpanningALineBreakStaysWhole() {
        // \n is a boundary, but not while a direction is open.
        assertEquals(
            listOf("Hello."),
            spoken(listOf("*She pauses.\nThen smiles.*\nHello.")),
        )
    }

    @Test fun decimalsAndPricesAreNotSentenceEnds() {
        assertEquals(listOf("It costs 3.50 exactly."), spoken(listOf("It costs 3.50 exactly.")))
        assertEquals(listOf("It costs 3.50 exactly."), charByChar("It costs 3.50 exactly."))
    }

    @Test fun aSentenceWithNoPunctuationIsStillSplitWhenItRunsLong() {
        val runOn = "word ".repeat(40).trim()
        val chunks = spoken(listOf(runOn), maxChars = 60)

        assertTrue("expected a hard split, got ${chunks.size}", chunks.size > 1)
        assertTrue(chunks.all { it.length <= 60 })
    }

    @Test fun sentencesAreReleasedOneAtATimeRatherThanPacked() {
        // SpeechText.chunks packs short sentences together when it has the whole
        // reply. A stream cannot: how much is packed would depend on how much had
        // arrived, and the same reply would be said differently each run.
        assertEquals(listOf("One.", "Two.", "Three."), spoken(listOf("One. Two. Three.")))
    }

    @Test fun emptyAndBlankDeltasChangeNothing() {
        assertEquals(listOf("Done."), spoken(listOf("", "Done.", "")))
        assertEquals(emptyList<String>(), spoken(listOf("", "   ", "\n")))
    }

    @Test fun curlyPunctuationIsFoldedBeforeItReachesTheVoice() {
        // The em dash and curly quotes have no phoneme; forSpeech maps them, and
        // the stream must not hand over the raw text.
        val said = spoken(listOf("“Wait” — she said."))
        assertEquals(1, said.size)
        assertTrue(said.single(), said.single().none { it in "“”—" })
    }

    @Test fun aCustomCleanerIsUsedInsteadOfTheEnglishOne() {
        // A Mandarin voice takes its text unprepared; the caller passes its own
        // cleaner so CJK is not run through the English rules.
        val stream = SpokenStream(clean = { it.trim() })
        assertEquals(listOf("你好。世界"), stream.accept("你好。世界\n"))
    }
}
