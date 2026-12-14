package com.voicepad.speechoutput

data class SpeechState<V : LocalVoiceSpec>(
    /** Id of the request being prepared or played. */
    val activeId: String? = null,
    /** True while the clip is being made — nothing audible yet. */
    val generating: Boolean = false,
    /** True while sound is coming out; the app mutes its microphone from this. */
    val playing: Boolean = false,
    val useLocalVoices: Boolean = true,
    /** Keyed by the app's voice (typically `LocalVoice`). */
    val voices: Map<V, VoiceStatus> = emptyMap(),
    val error: String? = null,
)
