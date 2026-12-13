package com.voicepad.recorder

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Level meters: RMS → 0..1 over a −50 dB … 0 dB scale. Pure, so the mapping is unit-tested. */
object Levels {
    /** The quietest sound a meter shows; below this it reads empty. */
    const val FLOOR_DB = -50f

    /** RMS of [count] samples from [from] on (0 when there are none). */
    fun rms(samples: FloatArray, from: Int = 0, count: Int = samples.size - from): Float {
        if (count <= 0) return 0f
        var sum = 0f
        for (i in from until from + count) sum += samples[i] * samples[i]
        return sqrt(sum / count)
    }

    /** RMS → 0..1 for level meters (−50 dB … 0 dB). */
    fun toLevel(rms: Float): Float {
        val db = 20 * log10(max(rms, 1e-6f))
        return ((db - FLOOR_DB) / -FLOOR_DB).coerceIn(0f, 1f)
    }

    /** The same for a block of samples. */
    fun levelOf(samples: FloatArray, from: Int = 0, count: Int = samples.size - from): Float =
        toLevel(rms(samples, from, count))
}
