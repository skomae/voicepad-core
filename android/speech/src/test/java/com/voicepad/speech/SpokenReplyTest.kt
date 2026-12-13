package com.voicepad.speech

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenReplyTest {

    /** Everything the reply handed to the voice, in call order. */
    private class Recording : Voice {
        data class Said(val id: String, val text: String, val language: String)

        // Copy on write: a pusher thread mutates this while the test reads it.
        val said = CopyOnWriteArrayList<Said>()
        var stops = 0

        override fun say(id: String, text: String, language: String) {
            said += Said(id, text, language)
        }

        override fun stop() {
            stops++
        }

        fun texts() = said.map { it.text }
        fun ids() = said.map { it.id }
    }

    private val voice = Recording()
    private val reply = SpokenReply(SpokenStream(), voice) { "en" }

    @Test fun eachClosedSentenceIsSaidOnceInTheOrderItClosed() {
        reply.start()
        reply.push("One. Two. ")
        reply.push("Three.")
        reply.finish()

        assertEquals(listOf("One.", "Two.", "Three."), voice.texts())
        assertEquals(listOf("reply-0", "reply-1", "reply-2"), voice.ids())
    }

    @Test fun theTailIsSaidEvenWithoutAFullStop() {
        reply.start()
        reply.push("No punctuation at all")
        reply.finish()

        assertEquals(listOf("No punctuation at all"), voice.texts())
    }

    @Test fun nothingOpenIsSaid() {
        reply.start()
        reply.push("Half a sent")
        assertEquals(emptyList<String>(), voice.texts())

        reply.finish()
        assertEquals(listOf("Half a sent"), voice.texts())
    }

    @Test fun finishingTwiceSaysNothingTwice() {
        reply.start()
        reply.push("All of it.")
        reply.finish()
        reply.finish()

        assertEquals(listOf("All of it."), voice.texts())
    }

    @Test fun aStageDirectionIsNotSaid() {
        reply.start()
        reply.push("*She smiles.* ")
        reply.finish()

        assertEquals(emptyList<String>(), voice.texts())
    }

    @Test fun aNewReplyStopsTheOldOneAndDropsItsHalfSentence() {
        reply.start("first")
        reply.push("One. Two. ")
        reply.push("and a half sent")

        // A new reply silences the old one on the way in, once.
        val stopsBefore = voice.stops
        reply.start("second")
        assertEquals(1, voice.stops - stopsBefore)

        reply.push("Three. ")
        reply.finish()

        // The second reply restarts the numbering, and the first one's unfinished
        // sentence is gone rather than spoken over it.
        assertEquals(listOf("One.", "Two.", "Three."), voice.texts())
        assertEquals(listOf("first-0", "first-1", "second-0"), voice.ids())
    }

    @Test fun aStoppedReplySaysNothingMoreEvenWhenDeltasKeepArriving() {
        reply.start()
        reply.push("One. ")
        val stopsBefore = voice.stops
        reply.stop()

        assertEquals(1, voice.stops - stopsBefore)
        reply.push("Two. ")
        reply.finish()
        assertEquals(listOf("One."), voice.texts())

        // The next reply starts fresh: a stop ends one reply, not the object.
        reply.start()
        reply.push("Three. ")
        reply.finish()
        assertEquals(listOf("One.", "Three."), voice.texts())
    }

    @Test fun theLanguageIsChosenPerSentence() {
        val conversational = SpokenReply(SpokenStream(), voice) { sentence ->
            if (sentence.startsWith("Bonjour")) "fr" else "en"
        }
        conversational.start()
        conversational.push("Bonjour. Hello. ")
        conversational.finish()

        assertEquals(listOf("fr", "en"), voice.said.map { it.language })
    }

    @Test fun deltasFromSeveralThreadsNeverReuseOrLoseAnId() {
        val threads = 4
        val perThread = 25
        reply.start()
        val gate = CountDownLatch(1)
        val workers = (0 until threads).map { thread ->
            Thread {
                gate.await()
                for (i in 0 until perThread) reply.push("Thread $thread sentence $i. ")
            }.apply { start() }
        }
        gate.countDown()
        workers.forEach { it.join() }
        reply.finish()

        val expected = (0 until threads * perThread).map { "reply-$it" }
        assertEquals(expected, voice.ids())
        assertEquals(threads * perThread, voice.texts().toSet().size)
    }

    @Test fun aStopTakesEffectBeforeItReturns() {
        reply.start()
        val running = AtomicBoolean(true)
        val pusher = Thread {
            var i = 0
            while (running.get()) reply.push("Sentence ${i++}. ")
        }.apply { start() }

        Thread.sleep(5)
        reply.stop()
        val atStop = voice.said.size

        // Deltas keep arriving after the stop, and not one more sentence is said.
        Thread.sleep(20)
        val afterStop = voice.said.size
        running.set(false)
        pusher.join()

        assertEquals("a stopped reply said something afterwards", atStop, afterStop)
        assertTrue("the pusher said nothing at all, so the test proves nothing", atStop > 0)
    }
}
