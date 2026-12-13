package com.voicepad.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun leShort(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)

    private fun leInt(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xff) or
            ((b[at + 1].toInt() and 0xff) shl 8) or
            ((b[at + 2].toInt() and 0xff) shl 16) or
            ((b[at + 3].toInt() and 0xff) shl 24)

    private fun text(b: ByteArray, at: Int) = String(b, at, 4, Charsets.US_ASCII)

    @Test fun `a header describes 16 kHz mono 16-bit audio`() {
        val h = WavFile.header(0)
        assertEquals(44, h.size)
        assertEquals("RIFF", text(h, 0))
        assertEquals(36, leInt(h, 4))
        assertEquals("WAVE", text(h, 8))
        assertEquals("fmt ", text(h, 12))
        assertEquals(16, leInt(h, 16))
        assertEquals(1, leShort(h, 20)) // PCM
        assertEquals(1, leShort(h, 22)) // mono
        assertEquals(16_000, leInt(h, 24))
        assertEquals(32_000, leInt(h, 28)) // bytes per second
        assertEquals(2, leShort(h, 32)) // bytes per frame
        assertEquals(16, leShort(h, 34))
        assertEquals("data", text(h, 36))
        assertEquals(0, leInt(h, 40))
    }

    @Test fun `the sizes follow the audio and never overflow`() {
        val h = WavFile.header(32_000)
        assertEquals(36 + 32_000, leInt(h, 4))
        assertEquals(32_000, leInt(h, 40))
        assertEquals(0, leInt(WavFile.header(-5), 40))
        assertEquals(Int.MAX_VALUE - 36, leInt(WavFile.header(Long.MAX_VALUE), 40))
        assertEquals(Int.MAX_VALUE, leInt(WavFile.header(Long.MAX_VALUE), 4))
    }

    @Test fun `writing a header leaves the file pointer at the end`() {
        val f = File(tmp.root, "a.wav")
        RandomAccessFile(f, "rw").use { raf ->
            raf.write(WavFile.header(0))
            raf.write(byteArrayOf(1, 2, 3, 4))
            WavFile.writeHeader(raf, 4)
            raf.write(byteArrayOf(5))
        }
        val bytes = f.readBytes()
        assertEquals(44 + 5, bytes.size) // the header rewrite didn't eat the audio
        assertEquals(4, leInt(bytes, 40))
        assertEquals(5, bytes[48].toInt())
    }

    @Test fun `repair sizes the header from what reached the disk`() {
        val f = File(tmp.root, "crashed.wav")
        // A torn header, one second of audio, and a half-written sample.
        f.writeBytes(WavFile.header(0) + ByteArray(32_000) + byteArrayOf(9))
        val seconds = WavFile.repair(f)
        assertEquals(1.0, seconds, 1e-9)
        assertEquals(44 + 32_000L, f.length()) // the half sample is dropped
        val bytes = f.readBytes()
        assertEquals(32_000, leInt(bytes, 40))
        assertEquals(36 + 32_000, leInt(bytes, 4))
        assertEquals("data", text(bytes, 36))
    }

    @Test fun `a file too short to be a wav is left alone`() {
        val f = File(tmp.root, "empty.wav")
        f.writeBytes(ByteArray(20))
        assertEquals(0.0, WavFile.repair(f), 0.0)
        assertEquals(20L, f.length())
        assertEquals(0.0, WavFile.repair(File(tmp.root, "missing.wav")), 0.0)
    }

    @Test fun `sizes come from the file, not a torn header`() {
        val f = File(tmp.root, "torn.wav")
        f.writeBytes(WavFile.header(0) + ByteArray(1_600 * 2))
        assertEquals(1_600, WavFile.sampleCount(f))
        assertEquals(0.1, WavFile.durationSeconds(f), 1e-9)
        assertEquals(0, WavFile.sampleCount(File(tmp.root, "none.wav")))
    }

    @Test fun `readRange reads only what was asked`() {
        val f = File(tmp.root, "range.wav")
        val samples = FloatArray(1_600) { it / 10_000f }
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            samples.forEach { putShort((it * Short.MAX_VALUE).toInt().toShort()) }
        }.array()
        f.writeBytes(WavFile.header(pcm.size.toLong()) + pcm)

        val part = WavFile.readRange(f, 10, 20)
        assertEquals(10, part.size)
        for (i in part.indices) assertEquals(samples[10 + i], part[i], 1e-4f)

        // Beyond the end is clamped, not an exception.
        assertEquals(1_590, WavFile.readRange(f, 10, 99_999).size)
        assertEquals(0, WavFile.readRange(f, 99_999, 100_000).size)
        assertEquals(1_600, WavFile.read(f).size)
        val decoded = FloatArray(samples.size) { (samples[it] * Short.MAX_VALUE).toInt() / 32768f }
        assertTrue(WavFile.read(f).contentEquals(decoded))
    }
}
