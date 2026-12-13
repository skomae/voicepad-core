package com.voicepad.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class LevelsTest {
    @Test fun `full scale reads as one, silence as nothing`() {
        assertEquals(1f, Levels.toLevel(1f), 1e-6f)
        assertEquals(0f, Levels.toLevel(0f), 0f)
        assertEquals(0f, Levels.toLevel(1e-9f), 0f)
    }

    @Test fun `the floor is fifty decibels down`() {
        // -50 dB is 1/316 of full scale.
        assertEquals(0f, Levels.toLevel(0.00316f), 0.001f)
        // -40 dB is a fifth of the way up, -25 dB halfway, -6 dB near the top.
        assertEquals(0.2f, Levels.toLevel(0.01f), 0.001f)
        assertEquals(0.5f, Levels.toLevel(0.0562f), 0.001f)
        assertEquals(1f, Levels.toLevel(2f), 0f) // louder than full scale still fits
    }

    @Test fun `the meter only goes up with volume`() {
        val levels = listOf(0.001f, 0.004f, 0.02f, 0.1f, 0.5f, 1f).map(Levels::toLevel)
        assertEquals(levels.sorted(), levels)
        assertTrue(levels.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test fun `rms of a block is its square mean`() {
        assertEquals(0.5f, Levels.rms(floatArrayOf(0.5f, -0.5f, 0.5f, -0.5f)), 1e-6f)
        assertEquals(sqrt(0.5f), Levels.rms(floatArrayOf(1f, 0f)), 1e-6f)
        assertEquals(0f, Levels.rms(FloatArray(0)), 0f)
        assertEquals(0f, Levels.rms(floatArrayOf(1f, 1f), from = 0, count = 0), 0f)
    }

    @Test fun `a block's level is the level of its rms`() {
        val block = FloatArray(1_600) { if (it % 2 == 0) 0.25f else -0.25f }
        assertEquals(Levels.toLevel(0.25f), Levels.levelOf(block), 1e-6f)
        assertEquals(Levels.toLevel(Levels.rms(block)), Levels.levelOf(block), 1e-6f)
    }
}
