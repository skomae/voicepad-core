package com.voicepad.recorder

import kotlin.math.max

/**
 * The recording's audio while it is still in memory, positions and all.
 *
 * Positions are recording-wide: audio already transcribed is dropped from the
 * front with [discardBefore] (it is on disk by then), and [total] keeps counting
 * from the first sample ever captured. No Android dependencies, so the
 * arithmetic is unit-tested rather than discovered on a phone.
 */
internal class CaptureBuffer(val channelCount: Int, capacity: Int = WavFile.SAMPLE_RATE * 60) {
    private val lock = Any()
    private var samples = FloatArray(capacity)
    /** Each channel's own samples (same positions as [samples]); null when recording one channel. */
    private var perChannel: Array<FloatArray>? = if (channelCount > 1) Array(channelCount) { FloatArray(capacity) } else null
    private var count = 0
    /** Position (in the whole recording) of samples[0]. */
    private var offset = 0

    /** Samples recorded so far (including ones discarded from memory). */
    val total: Int get() = synchronized(lock) { offset + count }

    /** Audio still held in memory (the rest is on disk); what a cut gives back. */
    val buffered: Int get() = synchronized(lock) { count }

    /** Frames the arrays can hold before they grow; after a big recording shrinks, this comes back down. */
    val capacityFrames: Int get() = synchronized(lock) { samples.size }

    /** Adds [frames] of the mono mix, and the same positions of each channel when there is more than one. */
    fun append(mix: FloatArray, channels: Array<FloatArray>?, frames: Int) = synchronized(lock) {
        grow(count + frames)
        System.arraycopy(mix, 0, samples, count, frames)
        if (channels != null) perChannel?.forEachIndexed { c, target -> System.arraycopy(channels[c], 0, target, count, frames) }
        count += frames
    }

    /** Adds [frames] of silence, so a pause ends a phrase instead of cutting it. */
    fun appendSilence(frames: Int) = synchronized(lock) {
        if (frames <= 0) return@synchronized
        grow(count + frames)
        // copyOf pads with zeros, but a reused buffer may not be zero: clear it.
        samples.fill(0f, count, count + frames)
        perChannel?.forEach { it.fill(0f, count, count + frames) }
        count += frames
    }

    /**
     * Frees memory for audio before [position] (it's already transcribed and
     * saved in the WAV), so hour-long recordings don't fill RAM.
     */
    fun discardBefore(position: Int) = synchronized(lock) {
        val drop = (position - offset).coerceIn(0, count)
        if (drop < WavFile.SAMPLE_RATE * 30) return@synchronized // not worth copying yet
        System.arraycopy(samples, drop, samples, 0, count - drop)
        perChannel?.forEach { System.arraycopy(it, drop, it, 0, count - drop) }
        count -= drop
        offset += drop
        if (samples.size > WavFile.SAMPLE_RATE * 120 && count < samples.size / 4) {
            samples = samples.copyOf(samples.size / 2)
            perChannel = perChannel?.map { it.copyOf(samples.size) }?.toTypedArray()
        }
    }

    /** Copy of captured samples in [from, to) (recording positions), clamped to what is still in memory. */
    fun samples(from: Int, to: Int): FloatArray = synchronized(lock) {
        val lower = (from - offset).coerceIn(0, count)
        val upper = (to - offset).coerceIn(lower, count)
        samples.copyOfRange(lower, upper)
    }

    /** Like [samples], for one channel; the mono mix when recording a single channel. */
    fun channelSamples(channel: Int, from: Int, to: Int): FloatArray = synchronized(lock) {
        val source = perChannel?.getOrNull(channel) ?: samples
        val lower = (from - offset).coerceIn(0, count)
        val upper = (to - offset).coerceIn(lower, count)
        source.copyOfRange(lower, upper)
    }

    private fun grow(needed: Int) {
        if (needed <= samples.size) return
        val size = max(samples.size * 2, needed)
        samples = samples.copyOf(size)
        perChannel = perChannel?.map { it.copyOf(size) }?.toTypedArray()
    }
}
