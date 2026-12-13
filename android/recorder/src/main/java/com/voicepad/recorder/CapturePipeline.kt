package com.voicepad.recorder

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The half of capture that doesn't need Android: the samples kept in memory, the
 * 16-bit WAV written alongside, and the level meters. What the phone delivers
 * arrives through [append] and [appendSilence], so the arithmetic — and the
 * WAV's header rules — are unit-tested on the JVM.
 *
 * The file is opened with a zero-length header and that header is rewritten only
 * in [switchFile] and [finish]. Patching it from the capture thread meant an
 * fsync every few seconds of recording, and that fsync dropped audio. A crash
 * before either of those leaves a WAV whose sizes are wrong; [WavFile.repair]
 * fixes it from the bytes on disk.
 */
internal class CapturePipeline(file: File, val channelCount: Int) {
    /** Guards the buffer and the file together, so [switchFile] lands exactly between two blocks. */
    private val lock = Any()
    private val buffer = CaptureBuffer(channelCount)
    private var wav: RandomAccessFile? = null
    private var wavDataBytes = 0L

    // Reused between blocks: a multichannel stream is 30 KB of scratch or more per block.
    private var mix = FloatArray(0)
    private var split: Array<FloatArray>? = null
    private var pcm = ByteArray(0)
    private var channelSquares = FloatArray(0)

    @Volatile var level: Float = 0f
        private set

    /** Live level 0..1 of each channel (one entry when recording mono). */
    @Volatile var channelLevels: FloatArray = FloatArray(channelCount)
        private set

    /** Set if the audio file could not be written (e.g. storage full); capture carries on in memory. */
    @Volatile var writeError: String? = null
        private set

    init {
        wav = RandomAccessFile(file, "rw").apply {
            setLength(0)
            write(WavFile.header(0))
        }
    }

    /** Samples recorded so far, including silence and audio already dropped from memory. */
    val total: Int get() = buffer.total

    /** Audio still held in memory. */
    val buffered: Int get() = buffer.buffered

    /**
     * Takes one block of what the microphone delivered: [frames] frames, each
     * with its channels one after another. Keeps the channels apart, averages
     * them for [samples] and the WAV, moves the meters, and writes the PCM.
     */
    fun append(interleaved: FloatArray, frames: Int) {
        if (frames <= 0) return
        synchronized(lock) {
            val n = channelCount
            val mono = n == 1
            if (mix.size < frames) {
                mix = FloatArray(frames)
                pcm = ByteArray(frames * 2)
                split = if (mono) null else Array(n) { FloatArray(frames) }
                channelSquares = FloatArray(n)
            }
            val source = if (mono) interleaved else mix
            if (!mono) {
                // Interleaved L R L R… → one array per channel, plus their average.
                channelSquares.fill(0f)
                for (i in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until n) {
                        val v = interleaved[i * n + c]
                        split!![c][i] = v
                        channelSquares[c] += v * v
                        sum += v
                    }
                    mix[i] = sum / n
                }
                channelLevels = FloatArray(n) { Levels.toLevel(sqrt(channelSquares[it] / frames)) }
            }
            var sumSquares = 0f
            for (i in 0 until frames) {
                val s = source[i]
                sumSquares += s * s
                val v = (min(1f, max(-1f, s)) * Short.MAX_VALUE).toInt()
                pcm[2 * i] = (v and 0xff).toByte()
                pcm[2 * i + 1] = ((v shr 8) and 0xff).toByte()
            }
            level = Levels.toLevel(sqrt(sumSquares / frames))
            if (mono) channelLevels = floatArrayOf(level)
            buffer.append(source, if (mono) null else split, frames)
            writePcm(frames)
        }
    }

    /** Adds [frames] of silence: what a pause leaves behind so a phrase sounds finished. */
    fun appendSilence(frames: Int) {
        if (frames <= 0) return
        synchronized(lock) {
            buffer.appendSilence(frames)
            val file = wav ?: return
            if (writeError != null) return
            runCatching {
                file.write(ByteArray(frames * 2))
                wavDataBytes += frames * 2
            }.onFailure { writeError = it.message ?: "Could not save audio." }
        }
    }

    /**
     * Finishes the current WAV and continues into [file], without touching the
     * samples in memory. Returns the recording position of the split: audio
     * before it is in the old file, audio after it in the new one.
     */
    fun switchFile(file: File): Int = synchronized(lock) {
        val old = wav
        wav = null
        old?.let { endFile(it) }
        writeError = null
        try {
            wav = RandomAccessFile(file, "rw").apply {
                setLength(0)
                write(WavFile.header(0))
            }
            wavDataBytes = 0
        } catch (e: Throwable) {
            // No file for now, but the recording carries on in memory.
            writeError = e.message ?: "Could not save audio."
        }
        buffer.total
    }

    /** Writes the header from what reached the disk, closes the file, and empties the meters. */
    fun finish() = synchronized(lock) {
        val old = wav
        wav = null
        old?.let { endFile(it) }
        silenceMeters()
    }

    /** Meters to zero without touching the file (the microphone was closed on purpose). */
    fun silenceMeters() {
        level = 0f
        channelLevels = FloatArray(channelCount)
    }

    fun discardBefore(position: Int) = buffer.discardBefore(position)
    fun samples(from: Int, to: Int): FloatArray = buffer.samples(from, to)
    fun channelSamples(channel: Int, from: Int, to: Int): FloatArray = buffer.channelSamples(channel, from, to)

    private fun writePcm(frames: Int) {
        val file = wav ?: return
        if (writeError != null) return
        try {
            file.write(pcm, 0, frames * 2)
            wavDataBytes += frames * 2
        } catch (e: IOException) {
            // Keep capturing into memory so live text still works.
            writeError = e.message ?: "Could not save audio."
        }
    }

    private fun endFile(file: RandomAccessFile) {
        runCatching {
            WavFile.writeHeader(file, wavDataBytes)
            file.fd.sync()
        }.onFailure { e -> writeError = e.message ?: "Could not save audio." }
        runCatching { file.close() }
    }
}
