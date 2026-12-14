package com.voicepad.speechoutput

import java.io.File
import java.security.MessageDigest

/** 2: clips are peak-normalised before they're written (see [Wav]). */
internal const val CACHE_VERSION = 2

/** The cache is trimmed to this size, oldest clips first, unless the app overrides it. */
internal const val DEFAULT_CACHE_BYTES = 150L * 1024 * 1024

/**
 * Key of a cached clip: SHA-256 of `"$CACHE_VERSION|engine|language|text"`, first 32 hex
 * characters. [engine] is the voice's [LocalVoiceSpec.id] or `"system"` for the phone's voice.
 */
internal fun cacheKey(engine: String, language: String, text: String): String {
    // Bump CACHE_VERSION whenever how a clip is rendered changes: a cached wav keyed on
    // the old pipeline would otherwise be replayed forever.
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$CACHE_VERSION|$engine|$language|$text".toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(32)
}

internal fun cacheFile(cacheDir: File, engine: String, language: String, text: String): File =
    File(cacheDir, cacheKey(engine, language, text) + ".wav")

/** Deletes the oldest `.wav` clips until the cache fits under [maxBytes]. */
internal fun trimCache(cacheDir: File, maxBytes: Long) {
    val clips = cacheDir.listFiles { f -> f.extension == "wav" }?.sortedByDescending { it.lastModified() } ?: return
    var total = 0L
    for (f in clips) {
        total += f.length()
        if (total > maxBytes) f.delete()
    }
}
