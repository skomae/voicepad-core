package com.voicepad.speech

/**
 * The playback boundary. Implemented per app — the library never calls Android.
 *
 * An implementation owns the TTS engine, the WAV cache and the audio session, and
 * says one sentence at a time. [say] is called in order from a single writer
 * ([SpokenReply] guarantees that), and may block.
 */
interface Voice {
    /**
     * Says [text] identified by [id] (unique within a reply, and the same id for the
     * same sentence however the reply was cut up) in [language], a code like "en" or
     * "fr".
     */
    fun say(id: String, text: String, language: String)

    /** Stops whatever is playing or queued, now. */
    fun stop()
}
