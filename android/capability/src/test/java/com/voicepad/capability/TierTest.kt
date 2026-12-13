package com.voicepad.capability

import org.junit.Assert.assertEquals
import org.junit.Test

class TierTest {
    private val ram = 8_000_000_000L

    private fun detect(
        ramBytes: Long = ram,
        cores: Int = 8,
        abis: List<String> = listOf("arm64-v8a"),
        limits: Tier.Limits = Tier.Limits(),
    ) = Tier.detect(ramBytes, cores, abis, limits)

    @Test
    fun `plenty of everything is full`() {
        assertEquals(Tier.Level.FULL, detect())
    }

    @Test
    fun `low ram forces lite`() {
        assertEquals(Tier.Level.LITE, detect(ramBytes = 2_000_000_000L))
    }

    @Test
    fun `the ram floor is exclusive and is the voicepad default`() {
        assertEquals(3_800_000_000L, Tier.Limits().ramBytes)
        assertEquals(6, Tier.Limits().minCores)
        assertEquals(Tier.Level.LITE, detect(ramBytes = 3_800_000_000L - 1))
        assertEquals(Tier.Level.FULL, detect(ramBytes = 3_800_000_000L))
        assertEquals(Tier.Level.FULL, detect(ramBytes = 4_000_000_000L))
    }

    @Test
    fun `few cores force lite`() {
        assertEquals(Tier.Level.LITE, detect(cores = 3))
        assertEquals(Tier.Level.LITE, detect(cores = 5))
        assertEquals(Tier.Level.FULL, detect(cores = 6))
    }

    @Test
    fun `no 64 bit abi forces lite`() {
        assertEquals(Tier.Level.LITE, detect(abis = listOf("armeabi-v7a")))
        assertEquals(Tier.Level.LITE, detect(abis = emptyList()))
        assertEquals(Tier.Level.FULL, detect(abis = listOf("armeabi-v7a", "arm64-v8a")))
        assertEquals(Tier.Level.FULL, detect(abis = listOf("x86_64")))
    }

    @Test
    fun `unknown ram does not force lite on its own`() {
        // ActivityManager reports 0 when it has nothing; that is not a weak phone.
        assertEquals(Tier.Level.FULL, detect(ramBytes = 0L))
        assertEquals(Tier.Level.FULL, detect(ramBytes = -1L))
        // ...but a weak phone is still weak by its other numbers.
        assertEquals(Tier.Level.LITE, detect(ramBytes = 0L, cores = 4))
    }

    @Test
    fun `each app keeps its own numbers`() {
        // Universal's floors: a 3 GB / 4-core phone is FULL for short conversation
        // turns and LITE for VoicePad's long notes. Same rule, passed thresholds.
        val universal = Tier.Limits(ramBytes = 2_500_000_000L, minCores = 4)
        assertEquals(Tier.Level.LITE, detect(ramBytes = 3_000_000_000L, cores = 4))
        assertEquals(Tier.Level.FULL, detect(ramBytes = 3_000_000_000L, cores = 4, limits = universal))
        assertEquals(Tier.Level.FULL, detect(cores = 4, limits = universal))
        assertEquals(Tier.Level.LITE, detect(cores = 3, limits = universal))
        assertEquals(Tier.Level.FULL, detect(ramBytes = 2_500_000_000L, cores = 4, limits = universal))
    }
}
