package com.voicepad.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Vulkan offload gate decides, per GPU driver, whether the bundled
 * `libggml-vulkan.so` may take layers.
 *
 * Ported from splort's `VulkanGateTest` — the renderer strings are the real
 * `GL_RENDERER` values from the phones that produced the policy — with one case
 * reversed on purpose. splort's committed gate allowed the OPPO Find N6's Adreno
 * 840 on the strength of "~19.7 tok/s verified"; that was a speed number, and the
 * output on that phone was nonsense (LFM3-1.7B and Qwen3-ASR, 2026-12-12, measured
 * twice). The 840 case below is the blocklist, not the floor.
 *
 * The rest of the policy is unchanged: the Retroid Pocket Flip 2's Adreno 650
 * driver SIGSEGVs on Vulkan 1.2-era calls and cannot link the backend's shaders, so
 * everything that is not a known-good newer Adreno stays CPU-only.
 */
class GpuTest {

    @Test
    fun `the Find N6's Adreno 840 is blocked - it runs fast and computes nonsense`() {
        assertEquals(840, Gpu.parseAdrenoModel("Adreno (TM) 840"))
        assertTrue(Gpu.BROKEN_MODELS.contains(840))
        assertFalse(Gpu.allowsOffload("Adreno (TM) 840"))
    }

    @Test
    fun `the floor and the blocklist are pinned`() {
        assertEquals(830, Gpu.MIN_ADRENO_MODEL)
        assertEquals(setOf(840), Gpu.BROKEN_MODELS)
    }

    @Test
    fun `untested Adreno models at or above the floor are allowed`() {
        // The floor is a driver generation, not a list of phones: these have not been
        // run here, and refusing them would make the gate a per-device allow list.
        assertTrue(Gpu.allowsOffload("Adreno (TM) 830"))
        assertTrue(Gpu.allowsOffload("Adreno (TM) 835"))
        assertTrue(Gpu.allowsOffload("Adreno (TM) 850"))
    }

    @Test
    fun `the Retroid's broken Adreno 650 stays CPU-only`() {
        assertFalse(Gpu.allowsOffload("Adreno (TM) 650"))
    }

    @Test
    fun `Adreno 830 is the floor`() {
        assertTrue(Gpu.allowsOffload("Adreno (TM) 830"))
        assertFalse(Gpu.allowsOffload("Adreno (TM) 829"))
        assertFalse(Gpu.allowsOffload("Adreno (TM) 730"))
        assertFalse(Gpu.allowsOffload("Adreno (TM) 660"))
    }

    @Test
    fun `non-Adreno GPUs stay CPU-only`() {
        assertFalse(Gpu.allowsOffload("Mali-G710"))
        assertFalse(Gpu.allowsOffload("PowerVR BXM-8-256"))
        assertFalse(Gpu.allowsOffload("Apple A15 GPU"))
        // Even wrapped in ANGLE, the number is a 650 — under the floor.
        assertFalse(Gpu.allowsOffload("ANGLE (Adreno (TM) 650, OpenGL ES 3.2)"))
        assertFalse(Gpu.allowsOffload("ANGLE (Mali-G710, OpenGL ES 3.2)"))
    }

    @Test
    fun `a failed probe or missing renderer stays CPU-only`() {
        assertFalse(Gpu.allowsOffload(null))
        assertFalse(Gpu.allowsOffload(""))
        assertFalse(Gpu.allowsOffload("   "))
        assertFalse(Gpu.allowsOffload("Adreno"))
        assertFalse(Gpu.allowsOffload("no egl config"))
    }

    @Test
    fun `an app with no Vulkan backend never offloads`() {
        // The engine's APK ships no libggml-vulkan.so; splort's does. Nothing in here
        // can see that, so the app that built the native code says so.
        assertFalse(Gpu.allowsOffload("Adreno (TM) 830", backendBuilt = false))
        assertFalse(Gpu.allowsOffload("Adreno (TM) 850", backendBuilt = false))
        assertTrue(Gpu.allowsOffload("Adreno (TM) 830", backendBuilt = true))
        // The default is the app's answer for "it does ship one".
        assertTrue(Gpu.allowsOffload("Adreno (TM) 830"))
    }

    @Test
    fun `parses the Adreno model number out of renderer strings`() {
        assertEquals(840, Gpu.parseAdrenoModel("Adreno (TM) 840"))
        assertEquals(650, Gpu.parseAdrenoModel("Adreno (TM) 650"))
        assertEquals(830, Gpu.parseAdrenoModel("Adreno 830"))
        assertEquals(619, Gpu.parseAdrenoModel("Adreno (TM) 619L"))
        assertEquals(830, Gpu.parseAdrenoModel("adreno 830"))
        assertNull(Gpu.parseAdrenoModel("Mali-G710"))
        assertNull(Gpu.parseAdrenoModel(null))
        assertNull(Gpu.parseAdrenoModel(""))
    }
}
