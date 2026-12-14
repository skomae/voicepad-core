package com.voicepad.speechoutput

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The shared phone-engine locale mapping: Cantonese (`yue`) is spoken by the phone's
 * `zh-HK` voice. Overridable through [SpeechOutput]'s `systemLocale` parameter.
 */
fun defaultSystemLocale(language: String): String = if (language == "yue") "zh-HK" else language

/**
 * Per-language phone-voice check, asked once per language and cached.
 *
 * [probe] gets the engine locale tag (already mapped through [localeFor]) and returns the
 * engine's `setLanguage` result, or null when the phone has no usable engine. The two
 * negative results are `TextToSpeech`'s "no voice" codes: -1 missing data and -2 not
 * supported. Everything else means the voice is there.
 *
 * Extracted from the Android `TextToSpeech` call so the per-language rule and its cache
 * can be pinned by JVM tests; the mutex also keeps the cache safe if a caller probes off
 * the main thread.
 */
internal class SystemVoiceSupport(
    private val localeFor: (String) -> String = ::defaultSystemLocale,
    private val probe: suspend (localeTag: String) -> Int?,
) {
    private val cache = mutableMapOf<String, Boolean>()
    private val lock = Mutex()

    suspend fun canSpeak(language: String): Boolean = lock.withLock {
        cache[language]?.let { return@withLock it }
        val result = probe(localeFor(language))
        val ok = result != null && result != LANG_MISSING_DATA && result != LANG_NOT_SUPPORTED
        cache[language] = ok
        ok
    }

    companion object {
        /** `TextToSpeech.LANG_MISSING_DATA`; explicit value keeps the rule JVM-testable. */
        const val LANG_MISSING_DATA = -1

        /** `TextToSpeech.LANG_NOT_SUPPORTED`. */
        const val LANG_NOT_SUPPORTED = -2
    }
}
