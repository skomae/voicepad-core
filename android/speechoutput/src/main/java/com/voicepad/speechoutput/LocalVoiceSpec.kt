package com.voicepad.speechoutput

/** The facts the player needs about a local voice. The app's own enum implements this. */
interface LocalVoiceSpec {
    /** Stable id: cache key and state key. Keep the enum name so existing cached clips still hit. */
    val id: String
    val displayName: String
    /** The languages this voice speaks on the phone. */
    val languages: Set<String>
}
