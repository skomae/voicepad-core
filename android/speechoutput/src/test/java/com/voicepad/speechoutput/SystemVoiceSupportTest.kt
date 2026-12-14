package com.voicepad.speechoutput

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemVoiceSupportTest {
    @Test
    fun `shared default maps yue to zh-HK and leaves other languages alone`() {
        assertEquals("zh-HK", defaultSystemLocale("yue"))
        assertEquals("en", defaultSystemLocale("en"))
        assertEquals("zh", defaultSystemLocale("zh"))
        assertEquals("fr", defaultSystemLocale("fr"))
    }

    @Test
    fun `per-language check decides availability and caches each language once`() = runBlocking {
        val probed = mutableListOf<String>()
        val support = SystemVoiceSupport { tag ->
            probed += tag
            when (tag) {
                "en" -> 0    // LANG_AVAILABLE
                "zh-HK" -> 2 // LANG_COUNTRY_VAR_AVAILABLE
                "fr" -> SystemVoiceSupport.LANG_NOT_SUPPORTED
                "de" -> SystemVoiceSupport.LANG_MISSING_DATA
                else -> null // no usable engine
            }
        }

        assertTrue(support.canSpeak("en"))
        assertTrue(support.canSpeak("yue"))
        assertFalse(support.canSpeak("fr"))
        assertFalse(support.canSpeak("de"))
        assertFalse(support.canSpeak("ja"))
        assertEquals(listOf("en", "zh-HK", "fr", "de", "ja"), probed)

        // Cached per language: asking again probes nothing.
        assertTrue(support.canSpeak("en"))
        assertTrue(support.canSpeak("yue"))
        assertFalse(support.canSpeak("fr"))
        assertFalse(support.canSpeak("ja"))
        assertEquals(5, probed.size)
    }

    @Test
    fun `system locale mapping is overridable per app`() = runBlocking {
        val probed = mutableListOf<String>()
        val support = SystemVoiceSupport(localeFor = { if (it == "cmn") "zh-CN" else it }) { tag ->
            probed += tag
            0
        }
        assertTrue(support.canSpeak("cmn"))
        assertEquals(listOf("zh-CN"), probed)
    }
}
