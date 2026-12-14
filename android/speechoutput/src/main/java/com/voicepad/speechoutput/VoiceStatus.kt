package com.voicepad.speechoutput

sealed interface VoiceStatus {
    data object NotDownloaded : VoiceStatus
    /** [source] is the app's token from [Voices.install] ("NETWORK", "LOCAL", …); null = network. */
    data class Downloading(val progress: Double, val source: String? = null) : VoiceStatus
    data object Ready : VoiceStatus
    data class Failed(val message: String) : VoiceStatus
}
