package com.voicepad.capability

/**
 * The speech-engine ladder: which model covers which languages, how big each is,
 * and which one to use.
 *
 * The tables are the ones VoicePad, Universal and splort each keep their own copy
 * of; the ranking is the part they disagree on. Two decisions are fixed here
 * because they are the user's, not an app's:
 *
 *  - **Whisper turbo is the last resort.** Parakeet v3 (European), Auto Asian
 *    (v3 + SenseVoice), Parakeet v2 (English only) and SenseVoice all answer
 *    before it, and so does Whisper small. Turbo answers only when the language
 *    is outside all of them — the ~59 languages nothing else reads.
 *  - **A step down never drops a language.** [lighter] returns the next rung only
 *    if that rung still understands everything the user speaks, and null
 *    otherwise, so an app can say "this phone can't keep up" instead of quietly
 *    transcribing in the wrong language.
 *
 * Everything here is strings and numbers in, a decision out. Download URLs,
 * archive names, what is installed on disk, and the loading itself stay in each
 * app.
 */
object SpeechEngines {
    /** The 25 European languages Parakeet TDT v3 was trained on. */
    val EUROPEAN_25: Set<String> = setOf(
        "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt",
        "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk",
    )

    /** What SenseVoice reads, English included. */
    val EAST_ASIAN_AND_ENGLISH: Set<String> = setOf("en", "zh", "yue", "ja", "ko")

    /** Whether [e] understands speech in [language] (a code like "zh"). */
    fun understands(e: Engine, language: String): Boolean = when (e) {
        Engine.PARAKEET_V3 -> language in EUROPEAN_25
        Engine.AUTO_ASIAN -> language in EAST_ASIAN_AND_ENGLISH || language in EUROPEAN_25
        Engine.SENSE_VOICE -> language in EAST_ASIAN_AND_ENGLISH
        Engine.PARAKEET_V2,
        Engine.WHISPER_TINY_EN,
        Engine.WHISPER_BASE_EN,
        Engine.WHISPER_SMALL_EN,
        -> language == "en"
        // Whisper's ~100 languages cover everything the translator offers well enough.
        Engine.WHISPER_SMALL, Engine.WHISPER_TURBO -> true
    }

    /** Whether [e] understands every language in [languages]. No languages is no constraint. */
    fun covers(e: Engine, languages: Set<String>): Boolean = languages.all { understands(e, it) }

    /** Approximate download size in megabytes. Auto Asian is its two models together. */
    fun sizeMb(e: Engine): Int = when (e) {
        Engine.PARAKEET_V3 -> 490
        Engine.AUTO_ASIAN -> 655
        Engine.PARAKEET_V2 -> 480
        Engine.SENSE_VOICE -> 165
        Engine.WHISPER_TINY_EN -> 120
        Engine.WHISPER_BASE_EN -> 210
        Engine.WHISPER_SMALL_EN -> 640
        Engine.WHISPER_SMALL -> 640
        Engine.WHISPER_TURBO -> 560
    }

    /**
     * Engines that cover every language in [languages], best first.
     *
     * Empty [languages] is no constraint, so the whole ladder comes back in order.
     * Whisper turbo is always last, and only when nothing above it fits is it the
     * answer to [recommended].
     */
    fun ranked(languages: Set<String>): List<Engine> =
        ladder(languages).filter { covers(it, languages) }

    /**
     * Best already-installed engine covering [languages], else the best one to
     * download, else null.
     *
     * An installed model is worth more than a download, but an installed Whisper
     * turbo is not: turbo is the last resort, so it is never returned while
     * anything above it fits — even when turbo is the only thing on disk. Whisper
     * small is likewise only worth its download over turbo, which is more accurate
     * for the same size.
     */
    fun recommended(languages: Set<String>, installed: Set<Engine> = emptySet()): Engine? {
        val fits = ranked(languages)
        if (fits.isEmpty()) return null
        fits.firstOrNull { it in installed && it != Engine.WHISPER_TURBO }?.let { return it }
        return fits.firstOrNull { it != Engine.WHISPER_SMALL } ?: fits.first()
    }

    /**
     * The next rung down from [from] that still covers [languages], or null when
     * there is none.
     *
     * Null means one of two things, and both are the honest answer: [from] is
     * already the lightest rung, or every rung below it would stop understanding
     * something the user speaks. Parakeet v3 → Parakeet v2 is the second case for
     * a French speaker (v2 is English only), so it returns null rather than
     * silently turning their French into English.
     */
    fun lighter(from: Engine, languages: Set<String>): Engine? {
        val down = when (from) {
            // v3 covers 25 European languages; nothing light does, so the only rung
            // below it is English-only v2 — and only for someone who speaks English.
            Engine.PARAKEET_V3 -> Engine.PARAKEET_V2
            Engine.AUTO_ASIAN, Engine.WHISPER_TURBO, Engine.WHISPER_SMALL -> Engine.SENSE_VOICE
            Engine.WHISPER_SMALL_EN -> Engine.WHISPER_BASE_EN
            Engine.PARAKEET_V2, Engine.SENSE_VOICE, Engine.WHISPER_BASE_EN, Engine.WHISPER_TINY_EN -> null
        } ?: return null
        return down.takeIf { covers(it, languages) }
    }

    /**
     * The ladder, best first, for a set of languages.
     *
     * With English spoken, Auto Asian sits above SenseVoice: the Parakeet half is
     * what reads the English better, and that is what the extra 490 MB buys. With
     * no English in the set, SenseVoice alone does the same job for a quarter of
     * the download, so it takes that place instead.
     */
    private fun ladder(languages: Set<String>): List<Engine> =
        if ("en" in languages) LADDER else LADDER_WITHOUT_ENGLISH

    private val LADDER = listOf(
        Engine.PARAKEET_V3,
        Engine.AUTO_ASIAN,
        Engine.PARAKEET_V2,
        Engine.SENSE_VOICE,
        Engine.WHISPER_SMALL,
        Engine.WHISPER_SMALL_EN,
        Engine.WHISPER_BASE_EN,
        Engine.WHISPER_TINY_EN,
        Engine.WHISPER_TURBO,
    )

    /** The same ladder with SenseVoice where Auto Asian is: nothing here needs the English side. */
    private val LADDER_WITHOUT_ENGLISH = listOf(
        Engine.PARAKEET_V3,
        Engine.SENSE_VOICE,
        Engine.AUTO_ASIAN,
        Engine.PARAKEET_V2,
        Engine.WHISPER_SMALL,
        Engine.WHISPER_SMALL_EN,
        Engine.WHISPER_BASE_EN,
        Engine.WHISPER_TINY_EN,
        Engine.WHISPER_TURBO,
    )
}
