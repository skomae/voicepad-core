package com.voicepad.speech

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The interruption and ordering rules around one streamed reply.
 *
 * A reply arrives in pieces — deltas off an IO thread — while the player lives on
 * another, and three things have to hold anyway:
 *
 *  - **A new reply cancels the one speaking.** [start] stops the voice and drops
 *    whatever the previous reply had buffered, so nothing left over can be said over
 *    the new one.
 *  - **A stopped reply says nothing more, ever.** [stop] takes effect before it
 *    returns: the buffer is gone, the voice is stopped, and deltas that arrive
 *    afterwards are ignored until the next [start]. The microphone opens right after
 *    a stop, and half-duplex only holds if nothing can still start speaking.
 *  - **Sentences reach [voice] in the order the calls were made**, each with an id
 *    that says which reply it belongs to (`"reply-3"`), so a player that numbers or
 *    retries lines never mixes two replies up. One lock, not a dispatcher: the
 *    library owns no queue an app would have to shut down, and there is no thread of
 *    its own to leak.
 *
 * The language of each sentence is the app's decision, so it is a function:
 * [languageOf] receives the sentence and returns its code. So is what a sentence
 * sounds like, which lives in [SpokenStream]'s cleaner.
 */
class SpokenReply(
    private val stream: SpokenStream,
    private val voice: Voice,
    private val languageOf: (String) -> String,
) {

    /** Serialises every use of [stream] and [voice], so call order is speaking order. */
    private val lock = ReentrantLock()

    /**
     * Which reply this is. Bumped by every [start] and every [stop], so work queued
     * for a reply that has ended cannot speak over the next one — including work
     * re-entered from inside [voice].
     */
    @Volatile
    private var generation = 0

    /** Set by [stop] and cleared by [start]: after a stop, this reply is over. */
    @Volatile
    private var stopped = false

    private var prefix = "reply"
    private var index = 0

    /**
     * Begins a reply, replacing whatever was playing.
     *
     * [id] names it: sentences are handed over as `"$id-0"`, `"$id-1"`, in the order
     * they are spoken. Anything the previous reply had buffered is dropped without
     * being said — it was cancelled, not finished.
     */
    fun start(id: String = "reply") = lock.withLock {
        generation++
        stopped = false
        prefix = id
        index = 0
        stream.reset()
        voice.stop()
    }

    /** Adds more of the reply, saying any sentence it completes. */
    fun push(delta: String) {
        lock.withLock {
            if (stopped) return
            val token = generation
            for (sentence in stream.accept(delta)) {
                if (token != generation || stopped) return
                say(sentence)
            }
        }
    }

    /** Ends the reply, saying whatever is left of it — a tail with no full stop included. */
    fun finish() {
        lock.withLock {
            if (stopped) return
            val token = generation
            for (sentence in stream.finish()) {
                if (token != generation || stopped) return
                say(sentence)
            }
        }
    }

    /**
     * Stops this reply: the buffer is dropped, the voice stops, and nothing more from
     * it is said. The half-sentence that was under way is **not** spoken — a stop is
     * an interruption, and the next reply starts the voice again from [start].
     */
    fun stop() {
        // Marked before the lock is taken, so a sentence already on its way to the
        // voice is the last one and not the first of the next reply.
        stopped = true
        generation++
        lock.withLock {
            stream.reset()
            voice.stop()
        }
    }

    private fun say(sentence: String) {
        voice.say("$prefix-${index++}", sentence, languageOf(sentence))
    }
}
