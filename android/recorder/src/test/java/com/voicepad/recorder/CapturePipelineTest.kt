package com.voicepad.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CapturePipelineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = File(tmp.root, "take.wav")

    private fun leInt(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xff) or
            ((b[at + 1].toInt() and 0xff) shl 8) or
            ((b[at + 2].toInt() and 0xff) shl 16) or
            ((b[at + 3].toInt() and 0xff) shl 24)

    @Test fun `the header stays empty until the recording ends`() {
        val pipeline = CapturePipeline(file, 1)
        pipeline.append(FloatArray(1_600) { 0.5f }, 1_600)
        assertEquals("no header patch while capturing", 0, leInt(file.readBytes(), 40))
        assertEquals(44 + 1_600 * 2, file.length())

        pipeline.finish()
        val bytes = file.readBytes()
        assertEquals(44 + 1_600 * 2, bytes.size)
        assertEquals(1_600 * 2, leInt(bytes, 40))
        assertEquals(36 + 1_600 * 2, leInt(bytes, 4))
    }

    @Test fun `the header counts every block that reached the disk`() {
        val pipeline = CapturePipeline(file, 1)
        repeat(3) { pipeline.append(FloatArray(1_600) { -0.25f }, 1_600) }
        assertEquals(3 * 1_600, pipeline.total)
        pipeline.finish()
        assertEquals(3 * 1_600 * 2, leInt(file.readBytes(), 40))
        assertEquals(0f, pipeline.level, 0f) // meters empty once the microphone is gone
        assertEquals(1, pipeline.channelLevels.size)
        assertEquals(0f, pipeline.channelLevels.single(), 0f)
    }

    @Test fun `audio written is the audio kept in memory`() {
        val pipeline = CapturePipeline(file, 1)
        val block = FloatArray(1_600) { if (it % 2 == 0) 0.25f else -0.25f }
        pipeline.append(block, 1_600)
        pipeline.finish()
        val fromDisk = WavFile.read(file)
        assertEquals(1_600, fromDisk.size)
        assertEquals(0.25f, fromDisk[0], 1e-4f)
        assertEquals(-0.25f, fromDisk[1], 1e-4f)
        assertEquals(block[7], pipeline.samples(7, 8).single(), 1e-6f)
    }

    @Test fun `levels follow the block`() {
        val pipeline = CapturePipeline(file, 1)
        pipeline.append(FloatArray(1_600) { 0.5f }, 1_600)
        assertEquals(Levels.toLevel(0.5f), pipeline.level, 1e-6f)
        assertEquals(Levels.toLevel(0.5f), pipeline.channelLevels.single(), 1e-6f)
        pipeline.append(FloatArray(1_600), 1_600)
        assertEquals(0f, pipeline.level, 0f)
    }

    @Test fun `a pause appends audible silence to the same recording`() {
        val pipeline = CapturePipeline(file, 1)
        pipeline.append(FloatArray(1_600) { 0.5f }, 1_600)
        pipeline.appendSilence(16_000)
        pipeline.silenceMeters()
        assertEquals(1_600 + 16_000, pipeline.total)
        assertEquals(0f, pipeline.level, 0f)

        pipeline.finish()
        assertEquals((1_600 + 16_000) * 2, leInt(file.readBytes(), 40))
        assertTrue(pipeline.samples(1_600, 1_600 + 16_000).all { it == 0f })
        assertEquals(0.5f, pipeline.samples(0, 1).single(), 0f) // nothing before the pause was lost
    }

    @Test fun `a multichannel block is kept apart and averaged into the file`() {
        val pipeline = CapturePipeline(file, 2)
        // Right channel is the left one inverted: the average is silence.
        val block = FloatArray(1_600 * 2) { if (it % 2 == 0) 0.5f else -0.5f }
        pipeline.append(block, 1_600)
        assertEquals(2, pipeline.channelLevels.size)
        assertEquals(Levels.toLevel(0.5f), pipeline.channelLevels[0], 1e-6f)
        assertEquals(Levels.toLevel(0.5f), pipeline.channelLevels[1], 1e-6f)
        assertEquals(0f, pipeline.level, 1e-6f) // what the WAV gets
        assertEquals(0.5f, pipeline.channelSamples(0, 0, 1).single(), 1e-6f)
        assertEquals(-0.5f, pipeline.channelSamples(1, 0, 1).single(), 1e-6f)
        assertEquals(1_600, pipeline.total)

        pipeline.finish()
        assertEquals(0, WavFile.read(file).count { it != 0f })
    }

    @Test fun `switching files splits the recording where it stands`() {
        val second = File(tmp.root, "second.wav")
        val pipeline = CapturePipeline(file, 1)
        pipeline.append(FloatArray(1_600) { 0.5f }, 1_600)
        assertEquals(1_600, pipeline.switchFile(second))
        pipeline.append(FloatArray(1_600) { -0.5f }, 1_600)
        assertEquals(3_200, pipeline.switchFile(File(tmp.root, "third.wav")))
        pipeline.finish()

        assertEquals(1_600 * 2, leInt(file.readBytes(), 40))
        assertEquals(1_600 * 2, leInt(second.readBytes(), 40))
        assertEquals(0.5f, WavFile.read(file).first(), 1e-4f)
        assertEquals(-0.5f, WavFile.read(second).first(), 1e-4f)
        // The recording itself never noticed: both halves are still in memory.
        assertEquals(3_200, pipeline.total)
        assertEquals(0.5f, pipeline.samples(0, 1).single(), 0f)
        assertEquals(-0.5f, pipeline.samples(1_600, 1_601).single(), 0f)
    }

    @Test fun `a file that cannot be opened leaves capture running in memory`() {
        val pipeline = CapturePipeline(file, 1)
        pipeline.append(FloatArray(1_600) { 0.5f }, 1_600)
        assertNull(pipeline.writeError)

        val at = pipeline.switchFile(File(tmp.root, "no/such/dir/take.wav"))
        assertEquals(1_600, at)
        assertNotNull(pipeline.writeError)

        pipeline.append(FloatArray(1_600) { 0.5f }, 1_600) // still recorded, just not saved
        assertEquals(3_200, pipeline.total)
        assertEquals(0.5f, pipeline.samples(1_600, 1_601).single(), 0f)
        pipeline.finish()
        assertNotNull(pipeline.writeError) // and the error is not forgotten
    }
}
