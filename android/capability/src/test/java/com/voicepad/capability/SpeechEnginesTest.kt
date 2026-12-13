package com.voicepad.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechEnginesTest {

    private fun ranked(vararg languages: String) = SpeechEngines.ranked(languages.toSet())

    /** Which languages each engine understands, and which it must not claim. */
    private fun pin(e: Engine, yes: List<String>, no: List<String>) {
        for (language in yes) assertTrue("$e should understand $language", SpeechEngines.understands(e, language))
        for (language in no) assertTrue("$e should not understand $language", !SpeechEngines.understands(e, language))
    }

    // region Tables

    @Test
    fun `the european table is the 25 parakeet v3 languages`() {
        assertEquals(25, SpeechEngines.EUROPEAN_25.size)
        assertEquals(
            setOf("bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt",
                "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk"),
            SpeechEngines.EUROPEAN_25,
        )
        assertEquals(setOf("en", "zh", "yue", "ja", "ko"), SpeechEngines.EAST_ASIAN_AND_ENGLISH)
    }

    @Test
    fun `each engine understands what it was trained on and no more`() {
        pin(Engine.PARAKEET_V3, yes = listOf("en", "fr", "de", "uk", "mt"), no = listOf("zh", "ja", "yue", "vi"))
        pin(Engine.AUTO_ASIAN, yes = listOf("en", "fr", "de", "zh", "yue", "ja", "ko"), no = listOf("vi", "th"))
        pin(Engine.PARAKEET_V2, yes = listOf("en"), no = listOf("fr", "zh", "de"))
        pin(Engine.SENSE_VOICE, yes = listOf("en", "zh", "yue", "ja", "ko"), no = listOf("fr", "de", "vi"))
        for (whisper in listOf(Engine.WHISPER_TINY_EN, Engine.WHISPER_BASE_EN, Engine.WHISPER_SMALL_EN)) {
            pin(whisper, yes = listOf("en"), no = listOf("fr", "zh", "vi"))
        }
        // The multilingual Whispers claim everything, which is the whole point of a last resort.
        for (whisper in listOf(Engine.WHISPER_SMALL, Engine.WHISPER_TURBO)) {
            pin(whisper, yes = listOf("en", "fr", "zh", "yue", "ja", "ko", "vi", "th", "xh"), no = emptyList())
        }
    }

    @Test
    fun `covers needs every language and no languages is no constraint`() {
        assertTrue(SpeechEngines.covers(Engine.PARAKEET_V3, setOf("en", "fr")))
        assertTrue(!SpeechEngines.covers(Engine.PARAKEET_V3, setOf("en", "zh")))
        assertTrue(SpeechEngines.covers(Engine.PARAKEET_V3, emptySet()))
    }

    @Test
    fun `sizes are the published download sizes`() {
        assertEquals(490, SpeechEngines.sizeMb(Engine.PARAKEET_V3))
        assertEquals(655, SpeechEngines.sizeMb(Engine.AUTO_ASIAN))
        assertEquals(480, SpeechEngines.sizeMb(Engine.PARAKEET_V2))
        assertEquals(165, SpeechEngines.sizeMb(Engine.SENSE_VOICE))
        assertEquals(120, SpeechEngines.sizeMb(Engine.WHISPER_TINY_EN))
        assertEquals(210, SpeechEngines.sizeMb(Engine.WHISPER_BASE_EN))
        assertEquals(640, SpeechEngines.sizeMb(Engine.WHISPER_SMALL_EN))
        assertEquals(640, SpeechEngines.sizeMb(Engine.WHISPER_SMALL))
        assertEquals(560, SpeechEngines.sizeMb(Engine.WHISPER_TURBO))

        // Auto Asian is its two models together; the English Whispers climb; turbo is
        // smaller than Whisper small, which is why it is the better download of the two.
        assertEquals(
            SpeechEngines.sizeMb(Engine.PARAKEET_V3) + SpeechEngines.sizeMb(Engine.SENSE_VOICE),
            SpeechEngines.sizeMb(Engine.AUTO_ASIAN),
        )
        assertTrue(SpeechEngines.sizeMb(Engine.WHISPER_TINY_EN) < SpeechEngines.sizeMb(Engine.WHISPER_BASE_EN))
        assertTrue(SpeechEngines.sizeMb(Engine.WHISPER_BASE_EN) < SpeechEngines.sizeMb(Engine.WHISPER_SMALL_EN))
        assertTrue(SpeechEngines.sizeMb(Engine.WHISPER_TURBO) < SpeechEngines.sizeMb(Engine.WHISPER_SMALL))
    }

    // endregion

    // region Ranking

    @Test
    fun `whisper turbo is last in every ranking`() {
        val sets = listOf(
            emptySet(),
            setOf("en"),
            setOf("en", "fr"),
            setOf("en", "zh"),
            setOf("zh"),
            setOf("fr", "zh"),
            setOf("vi"),
            setOf("xh"),
            SpeechEngines.EUROPEAN_25,
            SpeechEngines.EAST_ASIAN_AND_ENGLISH,
        )
        for (languages in sets) {
            val rank = SpeechEngines.ranked(languages)
            assertTrue("$languages ranked nothing", rank.isNotEmpty())
            assertEquals("$languages -> $rank", Engine.WHISPER_TURBO, rank.last())
            assertEquals(1, rank.count { it == Engine.WHISPER_TURBO })
        }
    }

    @Test
    fun `english has the whole ladder, in order`() {
        assertEquals(
            listOf(
                Engine.PARAKEET_V3,
                Engine.AUTO_ASIAN,
                Engine.PARAKEET_V2,
                Engine.SENSE_VOICE,
                Engine.WHISPER_SMALL,
                Engine.WHISPER_SMALL_EN,
                Engine.WHISPER_BASE_EN,
                Engine.WHISPER_TINY_EN,
                Engine.WHISPER_TURBO,
            ),
            ranked("en"),
        )
    }

    @Test
    fun `european languages rank parakeet v3 first, then auto asian, then a whisper`() {
        // Auto Asian covers French through its Parakeet half, so it is a real (if
        // needlessly large) second; v3 always wins the set, which is why it costs nothing.
        assertEquals(
            listOf(Engine.PARAKEET_V3, Engine.AUTO_ASIAN, Engine.WHISPER_SMALL, Engine.WHISPER_TURBO),
            ranked("en", "fr"),
        )
        assertEquals(listOf(Engine.PARAKEET_V3, Engine.AUTO_ASIAN, Engine.WHISPER_SMALL, Engine.WHISPER_TURBO), ranked("fr"))
    }

    @Test
    fun `asian with english ranks auto asian above sense voice`() {
        assertEquals(
            listOf(Engine.AUTO_ASIAN, Engine.SENSE_VOICE, Engine.WHISPER_SMALL, Engine.WHISPER_TURBO),
            ranked("en", "zh"),
        )
        assertEquals(
            listOf(Engine.AUTO_ASIAN, Engine.SENSE_VOICE, Engine.WHISPER_SMALL, Engine.WHISPER_TURBO),
            ranked("en", "yue", "ja"),
        )
    }

    @Test
    fun `asian without english ranks the smaller sense voice first`() {
        assertEquals(
            listOf(Engine.SENSE_VOICE, Engine.AUTO_ASIAN, Engine.WHISPER_SMALL, Engine.WHISPER_TURBO),
            ranked("zh"),
        )
        // SenseVoice cannot read French, so Auto Asian is the only one that covers both.
        assertEquals(listOf(Engine.AUTO_ASIAN, Engine.WHISPER_SMALL, Engine.WHISPER_TURBO), ranked("fr", "zh"))
    }

    @Test
    fun `no languages is no constraint, so the whole ladder comes back`() {
        val rank = SpeechEngines.ranked(emptySet())
        assertEquals(Engine.entries.size, rank.size)
        assertEquals(setOf(*Engine.entries.toTypedArray()), rank.toSet())
    }

    // endregion

    // region recommended

    @Test
    fun `recommended picks the best fitting model to download`() {
        assertEquals(Engine.PARAKEET_V3, SpeechEngines.recommended(setOf("en")))
        assertEquals(Engine.PARAKEET_V3, SpeechEngines.recommended(setOf("en", "fr")))
        // Universal's rule, unchanged: English + Chinese goes to Auto Asian, not turbo.
        assertEquals(Engine.AUTO_ASIAN, SpeechEngines.recommended(setOf("en", "zh")))
        assertEquals(Engine.AUTO_ASIAN, SpeechEngines.recommended(setOf("en", "ja")))
        assertEquals(Engine.SENSE_VOICE, SpeechEngines.recommended(setOf("zh")))
        assertEquals(Engine.AUTO_ASIAN, SpeechEngines.recommended(setOf("fr", "zh")))
    }

    @Test
    fun `turbo answers only when the language is outside everything else`() {
        // The 59-language exception: nothing but the multilingual Whispers reads it.
        assertEquals(Engine.WHISPER_TURBO, SpeechEngines.recommended(setOf("vi")))
        assertEquals(Engine.WHISPER_TURBO, SpeechEngines.recommended(setOf("th")))
        // Even installed, turbo does not displace a model that fits: it is the last resort.
        assertEquals(Engine.PARAKEET_V3, SpeechEngines.recommended(setOf("en"), installed = setOf(Engine.WHISPER_TURBO)))
        assertEquals(Engine.PARAKEET_V3, SpeechEngines.recommended(setOf("en", "fr"), installed = setOf(Engine.WHISPER_TURBO)))
        assertEquals(Engine.AUTO_ASIAN, SpeechEngines.recommended(setOf("en", "zh"), installed = setOf(Engine.WHISPER_TURBO)))
        // ...and it does answer for a language nothing else reads, installed or not.
        assertEquals(Engine.WHISPER_TURBO, SpeechEngines.recommended(setOf("vi"), installed = setOf(Engine.WHISPER_TURBO)))
    }

    @Test
    fun `an installed model beats a download`() {
        assertEquals(Engine.PARAKEET_V2, SpeechEngines.recommended(setOf("en"), installed = setOf(Engine.PARAKEET_V2)))
        assertEquals(Engine.WHISPER_SMALL_EN, SpeechEngines.recommended(setOf("en"), installed = setOf(Engine.WHISPER_SMALL_EN)))
        assertEquals(Engine.SENSE_VOICE, SpeechEngines.recommended(setOf("en", "zh"), installed = setOf(Engine.SENSE_VOICE)))
        assertEquals(Engine.WHISPER_SMALL, SpeechEngines.recommended(setOf("vi"), installed = setOf(Engine.WHISPER_SMALL)))
        // The ladder still decides: of two installed models the better one wins.
        assertEquals(
            Engine.PARAKEET_V3,
            SpeechEngines.recommended(setOf("en"), installed = setOf(Engine.WHISPER_BASE_EN, Engine.PARAKEET_V3)),
        )
    }

    @Test
    fun `an installed model that cannot read the language is ignored`() {
        assertEquals(
            Engine.PARAKEET_V3,
            SpeechEngines.recommended(setOf("en", "fr"), installed = setOf(Engine.PARAKEET_V2, Engine.SENSE_VOICE)),
        )
    }

    // endregion

    // region lighter

    @Test
    fun `parakeet v3 steps down to v2 only for an english speaker`() {
        assertEquals(Engine.PARAKEET_V2, SpeechEngines.lighter(Engine.PARAKEET_V3, setOf("en")))
        // The rule the apps get wrong today: v2 is English only, so stepping down for a
        // French speaker would drop 24 languages without saying so.
        assertNull(SpeechEngines.lighter(Engine.PARAKEET_V3, setOf("en", "fr")))
        assertNull(SpeechEngines.lighter(Engine.PARAKEET_V3, setOf("fr")))
        assertNull(SpeechEngines.lighter(Engine.PARAKEET_V3, setOf("en", "de", "es")))
        // Nothing spoken is nothing to lose.
        assertEquals(Engine.PARAKEET_V2, SpeechEngines.lighter(Engine.PARAKEET_V3, emptySet()))
    }

    @Test
    fun `the heavy rungs step down to sense voice when it covers the languages`() {
        assertEquals(Engine.SENSE_VOICE, SpeechEngines.lighter(Engine.AUTO_ASIAN, setOf("en", "zh")))
        assertEquals(Engine.SENSE_VOICE, SpeechEngines.lighter(Engine.WHISPER_TURBO, setOf("en")))
        assertEquals(Engine.SENSE_VOICE, SpeechEngines.lighter(Engine.WHISPER_SMALL, setOf("en", "ja")))
        assertEquals(Engine.WHISPER_BASE_EN, SpeechEngines.lighter(Engine.WHISPER_SMALL_EN, setOf("en")))
    }

    @Test
    fun `a step down that would stop understanding the user is refused`() {
        assertNull(SpeechEngines.lighter(Engine.AUTO_ASIAN, setOf("en", "fr")))
        assertNull(SpeechEngines.lighter(Engine.AUTO_ASIAN, setOf("fr", "zh")))
        assertNull(SpeechEngines.lighter(Engine.WHISPER_TURBO, setOf("fr")))
        assertNull(SpeechEngines.lighter(Engine.WHISPER_SMALL, setOf("vi")))
        assertNull(SpeechEngines.lighter(Engine.WHISPER_SMALL_EN, setOf("fr")))
    }

    @Test
    fun `the lightest rungs have nowhere to go`() {
        for (light in listOf(Engine.PARAKEET_V2, Engine.SENSE_VOICE, Engine.WHISPER_BASE_EN, Engine.WHISPER_TINY_EN)) {
            assertNull("$light should have no step down", SpeechEngines.lighter(light, setOf("en")))
            assertNull("$light should have no step down", SpeechEngines.lighter(light, emptySet()))
        }
    }

    @Test
    fun `a step down is always smaller and never loses a language`() {
        val sets = listOf(
            emptySet(),
            setOf("en"),
            setOf("en", "fr"),
            setOf("en", "zh"),
            setOf("zh"),
            setOf("vi"),
            SpeechEngines.EUROPEAN_25,
            SpeechEngines.EAST_ASIAN_AND_ENGLISH,
        )
        for (from in Engine.entries) {
            for (languages in sets) {
                val down = SpeechEngines.lighter(from, languages) ?: continue
                assertTrue(
                    "$from -> $down does not drop ${languages - setOf("en")}",
                    SpeechEngines.covers(down, languages),
                )
                assertTrue(
                    "$from (${SpeechEngines.sizeMb(from)} MB) -> $down (${SpeechEngines.sizeMb(down)} MB) is not smaller",
                    SpeechEngines.sizeMb(down) < SpeechEngines.sizeMb(from),
                )
            }
        }
    }

    // endregion
}
