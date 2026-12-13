package com.voicepad.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureBufferTest {
    private val rate = WavFile.SAMPLE_RATE

    /** A block whose samples say where they belong: sample at [from] reads from % 97 / 97. */
    private fun block(from: Int, frames: Int) = FloatArray(frames) { ((from + it) % 97) / 97f }

    private fun CaptureBuffer.fill(seconds: Int) {
        repeat(seconds) { append(block(it * rate, rate), null, rate) }
    }

    @Test fun `positions and totals follow what was appended`() {
        val buffer = CaptureBuffer(1)
        buffer.append(block(0, 1_600), null, 1_600)
        buffer.append(block(1_600, 1_600), null, 1_600)
        assertEquals(3_200, buffer.total)
        assertEquals(3_200, buffer.buffered)
        assertEquals(3_200, buffer.samples(0, 3_200).size)
        assertEquals(block(1_600, 10).toList(), buffer.samples(1_600, 1_610).toList())
    }

    @Test fun `a cut shorter than thirty seconds is not worth copying`() {
        val buffer = CaptureBuffer(1)
        buffer.append(block(0, 100), null, 100)
        buffer.discardBefore(50)
        assertEquals(100, buffer.total)
        assertEquals(100, buffer.buffered)
        assertEquals(block(0, 100).toList(), buffer.samples(0, 100).toList())
    }

    @Test fun `discarding keeps recording positions`() {
        val buffer = CaptureBuffer(1)
        buffer.fill(60)
        buffer.discardBefore(45 * rate)
        assertEquals(60 * rate, buffer.total) // the recording didn't get shorter
        assertEquals(15 * rate, buffer.buffered)
        // What is left still answers for its own positions.
        assertEquals(block(45 * rate, 5).toList(), buffer.samples(45 * rate, 45 * rate + 5).toList())
        // Audio already gone reads as nothing, rather than jumping to the start.
        assertEquals(0, buffer.samples(0, 10).size)
        // A range that straddles the cut gives back only the part still held.
        assertEquals(rate, buffer.samples(44 * rate, 46 * rate).size)
        assertEquals(block(45 * rate, 5).toList(), buffer.samples(44 * rate, 46 * rate).take(5).toList())
    }

    @Test fun `discarding twice does not double-count`() {
        val buffer = CaptureBuffer(1)
        buffer.fill(60)
        buffer.discardBefore(30 * rate)
        buffer.discardBefore(30 * rate) // already gone
        assertEquals(60 * rate, buffer.total)
        assertEquals(30 * rate, buffer.buffered)
        buffer.append(block(60 * rate, 1_600), null, 1_600)
        assertEquals(60 * rate + 1_600, buffer.total)
        assertEquals(block(60 * rate, 10).toList(), buffer.samples(60 * rate, 60 * rate + 10).toList())
    }

    @Test fun `a grown buffer shrinks back once most of it is discarded`() {
        val buffer = CaptureBuffer(1)
        buffer.fill(130)
        assertTrue("grew past the start", buffer.capacityFrames > 130 * rate)
        buffer.discardBefore(129 * rate)
        assertEquals(rate, buffer.buffered)
        assertEquals("halved", 120 * rate, buffer.capacityFrames)
    }

    @Test fun `a small buffer grows to fit instead of dropping audio`() {
        val buffer = CaptureBuffer(1, capacity = 100)
        buffer.append(block(0, 250), null, 250)
        assertEquals(250, buffer.total)
        assertEquals(250, buffer.samples(0, 250).size)
        assertEquals(block(200, 10).toList(), buffer.samples(200, 210).toList())
    }

    @Test fun `channels stay apart and silence is silence`() {
        val buffer = CaptureBuffer(2)
        val left = FloatArray(4) { 0.5f }
        val right = FloatArray(4) { -0.25f }
        buffer.append(floatArrayOf(0.125f, 0.125f, 0.125f, 0.125f), arrayOf(left, right), 4)
        assertEquals(left.toList(), buffer.channelSamples(0, 0, 4).toList())
        assertEquals(right.toList(), buffer.channelSamples(1, 0, 4).toList())
        assertEquals(4, buffer.channelSamples(2, 0, 4).size) // no such channel: the mix, same length

        buffer.appendSilence(6)
        assertEquals(10, buffer.total)
        assertTrue(buffer.samples(4, 10).all { it == 0f })
        assertTrue(buffer.channelSamples(1, 4, 10).all { it == 0f })
        assertEquals(0.125f, buffer.samples(0, 1).single(), 0f)
    }

    @Test fun `ranges are clamped to what is still in memory`() {
        val buffer = CaptureBuffer(1)
        buffer.fill(40)
        assertEquals(2 * rate, buffer.samples(0, 2 * rate).size)
        assertEquals(0, buffer.samples(40 * rate, 41 * rate).size)
        assertEquals(0, buffer.samples(-5, -1).size)
        assertEquals(10, buffer.samples(39 * rate + rate - 10, 99 * rate).size)
    }
}
