package com.voicepad.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test fun numbersInWords() {
        assertEquals("zero", SpeechText.numberToWords(0))
        assertEquals("forty two", SpeechText.numberToWords(42))
        assertEquals("one thousand nine hundred eighty four", SpeechText.numberToWords(1984))
        assertEquals("two million five", SpeechText.numberToWords(2_000_005))
    }

    @Test fun spellsTimesPricesPercentagesAndOrdinals() {
        assertEquals("It leaves at three forty five pm.", SpeechText.spellNumbers("It leaves at 3:45pm."))
        assertEquals("at nine o'clock and ten oh five", SpeechText.spellNumbers("at 9:00 and 10:05"))
        assertEquals("twelve dollars and fifty cents", SpeechText.spellNumbers("$12.50"))
        assertEquals("fifteen percent off", SpeechText.spellNumbers("15% off"))
        assertEquals("Nov twenty fourth, gate one thousand two hundred", SpeechText.spellNumbers("Nov 24th, gate 1,200"))
        assertEquals("two point five km", SpeechText.spellNumbers("2.5km"))
        assertEquals("the first and twenty second", SpeechText.spellNumbers("the 1st and 22nd"))
    }

    @Test fun longDigitRunsAreReadDigitByDigit() {
        assertEquals("one two three four five six seven eight nine zero one two three", SpeechText.spellNumbers("1234567890123"))
    }

    @Test fun findsWordsMissingFromTheDictionary() {
        val known = SpeechText.dictionaryWords(
            sequenceOf("# header", "hi || h a ɪ", "is || ɪ z", "this || ð ɪ s", "it's had || ɪ t s h æ d", "don't || d o ʊ n t")
        )
        assertTrue("it's" in known && "had" in known)
        assertEquals(emptySet<String>(), SpeechText.unknownWords("Hi! Is this... don't", known))
        assertEquals(setOf("huawei"), SpeechText.unknownWords("Is this Huawei?", known))
        // A set, not a list: the same word twice is one missing word, in the order it
        // first appears. (The per-app copies returned a list, duplicates and all.)
        assertEquals(setOf("huawei", "xiaomi"), SpeechText.unknownWords("Huawei? Huawei, Xiaomi.", known))
    }

    @Test fun removesStageDirectionsAndUnsayableSymbolsBeforeTheVoiceSeesThem() {
        // An empty phoneme run is not a Java error in a neural voice: it is a
        // SIGABRT. Roleplay syntax is the shape that produces one.
        assertEquals(
            "\"You came back.\" , , \"I knew you would.\"",
            SpeechText.forSpeech("*She smiles, tilting her head.* \"You came back.\" — *a pause* — 🎉\r\n\r\n\"I knew you would.\""),
        )
        assertEquals("", SpeechText.forSpeech("*nods*"))
        assertEquals("Hello there", SpeechText.forSpeech("Hello\u00A0there"))
        assertEquals("café déjà vu", SpeechText.forSpeech("café déjà vu"))
    }

    @Test fun chunksSpeakSentenceBySentenceWithinTheCap() {
        val run = "One. Two! Three? " + "x".repeat(100)
        val chunks = SpeechText.chunks(run, maxChars = 40)

        assertEquals("One. Two! Three?", chunks.first())
        assertTrue(chunks.all { it.length <= 40 })
        assertEquals(100, chunks.drop(1).sumOf { it.count { ch -> ch == 'x' } })
    }

    @Test fun aCapBelowOneStillTerminates() {
        // The cap is the app's number; a computed zero must not make this loop for ever.
        val chunks = SpeechText.chunks("abc", maxChars = 0)
        assertEquals(listOf("a", "b", "c"), chunks)
    }
}
