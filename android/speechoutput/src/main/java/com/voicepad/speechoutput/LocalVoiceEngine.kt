package com.voicepad.speechoutput

/** Mono float samples and their rate, as an on-device engine returns them. */
class Audio(val samples: FloatArray, val sampleRate: Int)

/** One loaded on-device engine (sherpa-onnx Kitten/MeloTTS, or whatever an app brings). */
interface LocalVoiceEngine {
    /** Text as this voice needs it (e.g. Kitten's numbers spelled out). */
    fun prepare(text: String): String
    /** Words in [text] this voice cannot pronounce; empty when it has no dictionary check. */
    fun unknownWords(text: String): List<String> = emptyList()
    /**
     * Synthesises [text] (already prepared). Null when nothing came out. Called on a background
     * dispatcher, one call at a time; the app's CrashGuard mark goes inside this call.
     */
    suspend fun synthesize(text: String): Audio?
    fun release() = Unit
}
