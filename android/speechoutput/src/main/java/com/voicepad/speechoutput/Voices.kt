package com.voicepad.speechoutput

/** The app's voices: which exist, whether installed, how they install, how they synthesise. */
interface Voices<V : LocalVoiceSpec> {
    val all: List<V>
    /**
     * The voice for [language], or null. Decides the missing-voice rule:
     * return an uninstalled voice here and the player downloads it in the background
     * (VoicePad/Universal's rule); return null when it isn't installed and the app
     * keeps the offer/refuse decision itself (splort's rule).
     */
    fun forLanguage(language: String): V?
    fun isInstalled(voice: V): Boolean
    /** The loaded engine for [voice]; the player caches it and serialises every call. */
    suspend fun engine(voice: V): LocalVoiceEngine
    /** Download/unpack [voice]; [report] gives 0..1 and an optional opaque source token. */
    suspend fun install(voice: V, report: (progress: Double, source: String?) -> Unit)
    /** Leftovers of a failed install; the default leaves them (a resumable downloader wants that). */
    fun discard(voice: V) {}
}
