package com.voicepad.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTest {
    private val rate = 16_000
    private fun s(n: Int) = n * rate

    // region realTimeFactor

    @Test
    fun `real time factor is elapsed over audio`() {
        assertEquals(1.5, Speed.realTimeFactor(audioMs = 1_000, elapsedMs = 1_500), 0.0001)
        assertEquals(0.5, Speed.realTimeFactor(audioMs = 4_000, elapsedMs = 2_000), 0.0001)
    }

    @Test
    fun `no audio is no factor rather than a division`() {
        assertEquals(0.0, Speed.realTimeFactor(audioMs = 0, elapsedMs = 5_000), 0.0)
        assertEquals(0.0, Speed.realTimeFactor(audioMs = -1, elapsedMs = 5_000), 0.0)
    }

    // endregion

    // region tooSlow

    @Test
    fun `the window needs filling before it says anything`() {
        assertFalse(Speed.tooSlow(emptyList()))
        assertFalse(Speed.tooSlow(listOf(2.0)))
        assertFalse(Speed.tooSlow(listOf(2.0, 2.0)))
    }

    @Test
    fun `at the threshold is not above it`() {
        assertFalse(Speed.tooSlow(listOf(1.5, 1.5, 1.5)))
        assertFalse(Speed.tooSlow(listOf(1.0, 1.2, 1.4)))
        assertTrue(Speed.tooSlow(listOf(1.6, 1.6, 1.6)))
    }

    @Test
    fun `it is the last three turns that count`() {
        // One fast turn in the window pulls the mean to exactly 1.5: keeping up, barely.
        assertFalse(Speed.tooSlow(listOf(2.0, 2.0, 2.0, 0.5)))
        assertTrue(Speed.tooSlow(listOf(2.0, 2.0, 2.0, 1.9)))
        // Earlier slowness that has already scrolled out of the window does not count.
        assertFalse(Speed.tooSlow(listOf(9.0, 9.0, 9.0, 1.0, 1.0, 1.0)))
    }

    @Test
    fun `the window and the threshold are the app's numbers`() {
        val window = Speed.Window(turns = 5, threshold = 1.2)
        assertFalse(Speed.tooSlow(listOf(1.5, 1.5, 1.5, 1.5), window))
        assertTrue(Speed.tooSlow(listOf(1.5, 1.5, 1.5, 1.5, 1.5), window))
        assertFalse(Speed.tooSlow(listOf(2.0, 2.0, 2.0), Speed.Window(turns = 3, threshold = 3.0)))
        // A window of nothing is never slow, rather than an average of nothing.
        assertFalse(Speed.tooSlow(listOf(9.0, 9.0, 9.0), Speed.Window(turns = 0, threshold = 1.5)))
        assertEquals(3, Speed.Window().turns)
        assertEquals(1.5, Speed.Window().threshold, 0.0)
    }

    // endregion

    // region behindSeconds

    @Test
    fun `nothing waiting is not behind`() {
        assertEquals(0, Speed.behindSeconds(audioEnd = s(60), oldestPendingEnd = null, sampleRate = rate))
    }

    @Test
    fun `a whisper batch is not behind`() {
        // Whisper deliberately waits fifteen seconds before it decodes.
        assertEquals(0, Speed.behindSeconds(audioEnd = s(30), oldestPendingEnd = s(15), sampleRate = rate))
    }

    @Test
    fun `a stalled recogniser reports how far behind it is`() {
        assertEquals(34, Speed.behindSeconds(audioEnd = s(34), oldestPendingEnd = 0, sampleRate = rate))
    }

    @Test
    fun `the notice starts at its own threshold`() {
        assertEquals(20, Speed.behindSeconds(audioEnd = s(25), oldestPendingEnd = s(5), sampleRate = rate))
        assertEquals(0, Speed.behindSeconds(audioEnd = s(24), oldestPendingEnd = s(5), sampleRate = rate))
        // The notice is the app's: VoicePad shows it at 20 s, an app with a shorter
        // attention span can show it sooner.
        assertEquals(10, Speed.behindSeconds(audioEnd = s(15), oldestPendingEnd = s(5), sampleRate = rate, noticeSeconds = 10))
        assertEquals(5, Speed.behindSeconds(audioEnd = s(5), oldestPendingEnd = 0, sampleRate = rate, noticeSeconds = 5))
    }

    @Test
    fun `an end before the utterance finished is not behind`() {
        assertEquals(0, Speed.behindSeconds(audioEnd = s(10), oldestPendingEnd = s(20), sampleRate = rate))
        assertEquals(0, Speed.behindSeconds(audioEnd = s(10), oldestPendingEnd = s(10), sampleRate = rate))
    }

    @Test
    fun `no sample rate means nothing to report`() {
        assertEquals(0, Speed.behindSeconds(audioEnd = s(60), oldestPendingEnd = 0, sampleRate = 0))
    }

    @Test
    fun `a long sentence transcribed as it ends is not behind`() {
        assertEquals(0, Speed.behindSeconds(audioEnd = s(24), oldestPendingEnd = s(21), sampleRate = rate))
    }

    @Test
    fun `the count keeps rising while the call is stuck`() {
        assertEquals(25, Speed.behindSeconds(audioEnd = s(30), oldestPendingEnd = s(5), sampleRate = rate))
        assertEquals(45, Speed.behindSeconds(audioEnd = s(50), oldestPendingEnd = s(5), sampleRate = rate))
    }

    // endregion
}
