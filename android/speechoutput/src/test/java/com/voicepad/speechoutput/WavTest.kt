package com.voicepad.speechoutput

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class WavTest {
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun tempFile(name: String): File {
        val dir = Files.createTempDirectory("wav-test").toFile()
        dir.deleteOnExit()
        return File(dir, name)
    }

    @Test
    fun `writer reproduces the existing apps' bytes`() {
        val cases = listOf(
            // 0.1 / -0.05 at 24 kHz: gain 9.5, regular boost.
            Pair(
                Audio(floatArrayOf(0.1f, -0.05f), 24000),
                "524946462800000057415645666d74201000000001000100c05d000080bb0000020010006461746104000000987934c3",
            ),
            // 0.01 at 16 kHz: gain would be 95 but is capped at 64.
            Pair(
                Audio(floatArrayOf(0.01f), 16000),
                "524946462600000057415645666d74201000000001000100803e0000007d0000020010006461746102000000ea51",
            ),
            // Near-silent at 22.05 kHz: below the 1e-4 floor, so gain stays 1.
            Pair(
                Audio(floatArrayOf(0.00005f, -0.00005f), 22050),
                "524946462800000057415645666d742010000000010001002256000044ac00000200100064617461040000000100ffff",
            ),
            // Full-scale samples clamp into the 16-bit range.
            Pair(
                Audio(floatArrayOf(1.0f, -1.0f, 0.5f), 8000),
                "524946462a00000057415645666d74201000000001000100401f0000803e000002001000646174610600000098796886cc3c",
            ),
        )
        for ((index, case) in cases.withIndex()) {
            val (audio, expected) = case
            val file = tempFile("case-$index.wav")
            assertTrue("case $index should write", audio.saveNormalized(file))
            assertEquals("case $index bytes", expected, hex(file.readBytes()))
        }
    }

    @Test
    fun `written wav header and samples round-trip`() {
        val file = tempFile("roundtrip.wav")
        val audio = Audio(floatArrayOf(0.1f, -0.05f), 24000)
        assertTrue(Wav.saveNormalized(audio.samples, audio.sampleRate, file))

        val bytes = file.readBytes()
        assertEquals(44 + 2 * 2, bytes.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val header = ByteArray(4).also { buffer.get(it) }
        assertArrayEquals("RIFF".toByteArray(), header)
        assertEquals(36 + 4, buffer.int)
        val wave = ByteArray(4).also { buffer.get(it) }
        assertArrayEquals("WAVE".toByteArray(), wave)
        val fmt = ByteArray(4).also { buffer.get(it) }
        assertArrayEquals("fmt ".toByteArray(), fmt)
        assertEquals(16, buffer.int)          // fmt chunk size
        assertEquals(1, buffer.short.toInt()) // PCM
        assertEquals(1, buffer.short.toInt()) // mono
        assertEquals(24000, buffer.int)       // sample rate
        assertEquals(48000, buffer.int)       // byte rate
        assertEquals(2, buffer.short.toInt()) // block align
        assertEquals(16, buffer.short.toInt()) // bits per sample
        val data = ByteArray(4).also { buffer.get(it) }
        assertArrayEquals("data".toByteArray(), data)
        assertEquals(4, buffer.int)
        // gain = 0.95 / 0.1 = 9.5 -> 0.1 * 9.5 * 32767 = 31128.65 -> 31128
        //                         -0.05 * 9.5 * 32767 = -15564.325 -> -15564
        assertEquals(31128.toShort(), buffer.short)
        assertEquals((-15564).toShort(), buffer.short)
        assertFalse(buffer.hasRemaining())
    }

    @Test
    fun `empty or invalid audio is rejected without writing`() {
        val empty = tempFile("empty.wav")
        assertFalse(Audio(floatArrayOf(), 16000).saveNormalized(empty))
        assertFalse(empty.exists())

        val badRate = tempFile("bad-rate.wav")
        assertFalse(Audio(floatArrayOf(0.1f), 0).saveNormalized(badRate))
        assertFalse(badRate.exists())
    }
}
