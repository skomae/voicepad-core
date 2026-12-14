package com.voicepad.speechoutput

/** Wording that belongs to the app: its name, its language coverage, its voice names. */
interface Messages {
    /** The phone has no TTS engine and no local voice covered [language]. */
    fun noSystemVoice(language: String, declinedVoice: String?): String
    /** A local voice spoke the line minus [words] it has no pronunciation for. */
    fun omittedWords(words: List<String>): String
}
