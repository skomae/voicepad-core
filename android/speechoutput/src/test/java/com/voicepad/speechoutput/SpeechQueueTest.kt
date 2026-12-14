package com.voicepad.speechoutput

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechQueueTest {
    private class FakePlayer : Player {
        val played = mutableListOf<String>()
        val gates = ArrayDeque<CompletableDeferred<Unit>>()
        val failures = mutableMapOf<String, Throwable>()
        var stops = 0

        override suspend fun play(request: Request, onGenerating: (Boolean) -> Unit, onPlaying: (Boolean) -> Unit) {
            played += request.id
            failures[request.id]?.let { throw it }
            onPlaying(true)
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            onPlaying(false)
        }

        override fun stop() {
            stops += 1
            // The queue also cancels the playing request, so its gate will never be released.
            while (gates.isNotEmpty()) gates.removeFirst().cancel()
        }

        fun releaseNext() {
            assertTrue("a request should be waiting", gates.isNotEmpty())
            gates.removeFirst().complete(Unit)
        }
    }

    private class Recorder {
        var active: String? = null
        var generating = false
        var playing = false
        val errors = mutableListOf<Throwable>()
        val logs = mutableListOf<String>()
    }

    private fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun queue(player: FakePlayer, recorder: Recorder, scope: CoroutineScope): SpeechQueue =
        SpeechQueue(
            scope = scope,
            player = player,
            onActive = { recorder.active = it },
            onGenerating = { recorder.generating = it },
            onPlaying = { recorder.playing = it },
            onError = { recorder.errors += it },
            log = { message, _ -> recorder.logs += message },
        )

    private fun assertCancelled(deferred: CompletableDeferred<Unit>) {
        assertTrue("expected cancelled deferred", deferred.isCancelled)
        val thrown = runBlocking {
            try {
                deferred.await()
                null
            } catch (e: CancellationException) {
                e
            }
        }
        assertNotNull("await should throw CancellationException", thrown)
    }

    @Test
    fun `enqueue plays requests one at a time in order`() {
        val player = FakePlayer()
        val recorder = Recorder()
        val q = queue(player, recorder, scope())

        val a = q.enqueue("a", "A", "en")
        val b = q.enqueue("b", "B", "en")
        val c = q.enqueue("c", "C", "en")

        assertEquals(listOf("a"), player.played)
        assertEquals("a", recorder.active)
        assertTrue(recorder.playing)
        assertFalse(a.isCompleted)
        assertFalse(b.isCompleted)
        assertFalse(c.isCompleted)

        player.releaseNext()
        assertEquals(listOf("a", "b"), player.played)
        assertEquals("b", recorder.active)
        assertTrue(a.isCompleted)
        assertFalse(b.isCompleted)
        assertFalse(c.isCompleted)

        player.releaseNext()
        assertEquals(listOf("a", "b", "c"), player.played)
        assertEquals("c", recorder.active)
        assertTrue(b.isCompleted)
        assertFalse(c.isCompleted)

        player.releaseNext()
        assertEquals(listOf("a", "b", "c"), player.played)
        assertTrue(c.isCompleted)
        assertNull(recorder.active)
        assertFalse(recorder.playing)
        assertEquals(0, player.stops)
    }

    @Test
    fun `say replaces what is playing and queued, cancelling dropped deferreds`() {
        val player = FakePlayer()
        val recorder = Recorder()
        val q = queue(player, recorder, scope())

        val a = q.enqueue("a", "A", "en")
        val b = q.enqueue("b", "B", "en")
        assertEquals(listOf("a"), player.played)

        q.say("d", "D", "en")

        assertCancelled(a)
        assertCancelled(b)
        assertEquals(listOf("a", "d"), player.played)
        assertEquals("d", recorder.active)
        assertEquals(1, player.stops)

        player.releaseNext()
        assertNull(recorder.active)
        assertFalse(recorder.playing)
    }

    @Test
    fun `say with the same id toggles it off`() {
        val player = FakePlayer()
        val recorder = Recorder()
        val q = queue(player, recorder, scope())

        q.say("x", "X", "en")
        assertEquals(listOf("x"), player.played)
        assertEquals("x", recorder.active)

        q.say("x", "X", "en")
        assertEquals(listOf("x"), player.played)
        assertNull(recorder.active)
        assertFalse(recorder.generating)
        assertFalse(recorder.playing)
        assertEquals(2, player.stops)

        q.say("x", "X", "en")
        assertEquals(listOf("x", "x"), player.played)
        assertEquals("x", recorder.active)
    }

    @Test
    fun `stop cancels the current and queued deferreds synchronously`() {
        val player = FakePlayer()
        val recorder = Recorder()
        val q = queue(player, recorder, scope())

        val a = q.enqueue("a", "A", "en")
        val b = q.enqueue("b", "B", "en")
        val c = q.enqueue("c", "C", "en")
        assertTrue(recorder.playing)
        assertTrue(recorder.generating == false)

        q.stop()

        assertCancelled(a)
        assertCancelled(b)
        assertCancelled(c)
        assertNull(recorder.active)
        assertFalse(recorder.generating)
        assertFalse(recorder.playing)
        assertEquals(1, player.stops)
        assertEquals(listOf("a"), player.played)

        // A fresh request still works after a stop.
        val d = q.enqueue("d", "D", "en")
        assertEquals(listOf("a", "d"), player.played)
        player.releaseNext()
        assertTrue(d.isCompleted)
        assertNull(recorder.active)
    }

    @Test
    fun `a failed clip fails its deferred and the queue keeps going`() {
        val player = FakePlayer()
        val recorder = Recorder()
        player.failures["b"] = IllegalStateException("boom")
        val q = queue(player, recorder, scope())

        val a = q.enqueue("a", "A", "en")
        val b = q.enqueue("b", "B", "en")
        val c = q.enqueue("c", "C", "en")

        player.releaseNext() // a plays, then b fails, then c starts
        assertTrue(a.isCompleted)
        assertTrue("failed deferred should be completed", b.isCompleted)
        assertFalse(c.isCompleted)
        assertEquals(1, recorder.errors.size)
        assertEquals("boom", recorder.errors.single().message)
        assertEquals(listOf("a", "b", "c"), player.played)
        assertEquals("c", recorder.active)
        assertEquals(listOf("couldn't say 'B' as 'en'"), recorder.logs)

        val failure = runBlocking {
            try {
                b.await()
                null
            } catch (e: IllegalStateException) {
                e
            }
        }
        assertNotNull(failure)
        assertEquals("boom", failure?.message)

        player.releaseNext()
        assertTrue(c.isCompleted)
        assertNull(recorder.active)
    }
}
