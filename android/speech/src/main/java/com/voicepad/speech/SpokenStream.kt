package com.voicepad.speech

/**
 * Turns a reply that arrives in pieces into whole sentences, each one handed over
 * the moment it is complete.
 *
 * Speaking a streamed reply only after the last token landed puts the whole
 * generation time in front of the first sound. Feeding the player's queue sentence by
 * sentence instead means the voice starts talking while the rest is still being
 * written.
 *
 * Two rules make that safe:
 *
 *  - **A sentence is only released once it is closed.** Terminal punctuation on its
 *    own is not enough — `"3."` becomes `"3.5"` one delta later — so a boundary needs
 *    whitespace after it, exactly as [SpeechText.chunks] requires. Anything still
 *    open stays buffered until [finish].
 *  - **A boundary inside a stage direction is not a boundary.** `*She smiles.*`
 *    carries a full stop that belongs to the direction, and splitting there would
 *    leave `*She smiles.` with an unbalanced asterisk, which [SpeechText.forSpeech] no
 *    longer recognises as a direction and would say out loud. Candidates are skipped
 *    while an odd number of asterisks is open.
 *
 * Output depends only on the text, never on where the deltas happened to be cut — the
 * same reply arriving as one blob or as fifty tokens produces the same sentences. That
 * is what makes this testable without a device, and it is the reason sentences are
 * released one at a time rather than packed up to [maxChars] the way
 * [SpeechText.chunks] does for a reply that is already complete: packing would depend
 * on how much happened to have arrived. A sentence longer than the cap is still
 * hard-split, since the voice has to be given something it can say.
 *
 * Not thread-safe; [SpokenReply] is the thread-safe way to drive it.
 *
 * @param clean prepares a sentence for the voice and returns empty for one that has
 *   nothing left to say. Defaults to [SpeechText.forSpeech], which is what an English
 *   voice needs; a caller handling other languages passes its own.
 */
class SpokenStream(
    private val maxChars: Int = 240,
    private val clean: (String) -> String = SpeechText::forSpeech,
) {

    private val buffer = StringBuilder()

    /** Adds [delta] and returns whatever sentences that completed. Usually none. */
    fun accept(delta: String): List<String> {
        buffer.append(delta)
        val ready = mutableListOf<String>()
        while (true) {
            val boundary = firstBoundary() ?: break
            ready += speakable(buffer.substring(0, boundary.first))
            buffer.delete(0, boundary.second)
        }
        return ready
    }

    /**
     * Ends the reply and returns what is left, closed or not.
     *
     * The last sentence of a reply usually has no whitespace after its full stop, and a
     * reply cut short may have no full stop at all, so the tail is released on the
     * caller's word rather than on punctuation.
     */
    fun finish(): List<String> {
        val tail = buffer.toString()
        buffer.setLength(0)
        return speakable(tail)
    }

    /** Drops anything buffered. Used when speech is stopped part-way. */
    fun reset() {
        buffer.setLength(0)
    }

    /**
     * The first boundary that is not inside a stage direction, as the range of the
     * sentence before it and the offset to resume from.
     */
    private fun firstBoundary(): Pair<Int, Int>? {
        for (match in BOUNDARY.findAll(buffer)) {
            if (asterisksAreClosed(match.range.first)) {
                return match.range.first to match.range.last + 1
            }
        }
        return null
    }

    private fun asterisksAreClosed(end: Int): Boolean {
        var count = 0
        for (i in 0 until end) if (buffer[i] == '*') count++
        return count % 2 == 0
    }

    /** [sentence] as the voice should receive it, or nothing if it cleans away to silence. */
    private fun speakable(sentence: String): List<String> {
        val cleaned = clean(sentence)
        if (cleaned.isBlank()) return emptyList()
        return SpeechText.chunks(cleaned, maxChars)
    }

    private companion object {
        /** The same boundary [SpeechText.chunks] splits on, so both agree on what a sentence is. */
        private val BOUNDARY = Regex("""(?<=[.!?])\s+|\n+""")
    }
}
