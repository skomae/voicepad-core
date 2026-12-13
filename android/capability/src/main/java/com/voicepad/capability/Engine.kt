package com.voicepad.capability

/**
 * The on-device speech models the ladder knows about.
 *
 * Declaration order is not rank order: [SpeechEngines.ranked] decides which
 * model is best for a set of languages, and Whisper turbo is last there however
 * this reads.
 */
enum class Engine {
    /** Parakeet TDT 0.6b v3 — the 25 European languages, switched per sentence. */
    PARAKEET_V3,

    /** Parakeet v3 for the European half, SenseVoice for the East Asian half. */
    AUTO_ASIAN,

    /** Parakeet TDT 0.6b v2 — English only, a little smaller and older than v3. */
    PARAKEET_V2,

    /** SenseVoice — Mandarin, Cantonese, Japanese, Korean and English in one small model. */
    SENSE_VOICE,

    WHISPER_TINY_EN,
    WHISPER_BASE_EN,
    WHISPER_SMALL_EN,

    /** Whisper small, multilingual. */
    WHISPER_SMALL,

    /**
     * Whisper large v3 turbo. The most accurate of the Whispers, and the last
     * resort: it answers only when the language is outside everything above it.
     */
    WHISPER_TURBO,
}
