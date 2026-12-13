package com.voicepad.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Chip-id parsing, ported from splort's `HtpGateTest`/`DeviceSoc` fixtures: the
 * strings below are the real `Build.SOC_MODEL`, `ro.soc.model` and `/proc/cpuinfo`
 * spellings the two test phones report.
 *
 * The point of the regex rather than a prefix/suffix split is disagreement 2 in the
 * wave doc: the engine reads `Build.SOC_MODEL` only, which is empty before Android
 * 12, so on an Android 8–11 phone the cpuinfo line is the only source — and it says
 * "Qualcomm Technologies, Inc SM8850", not "SM8850".
 */
class SocTest {

    @Test
    fun `parses the Snapdragon chip id out of every spelling a device reports`() {
        assertEquals("SM8850", Soc.chipId("SM8850"))
        assertEquals("SM8850", Soc.chipId("sm8850"))
        assertEquals("SM8850", Soc.chipId(" SM8850 "))
        assertEquals("SM8850", Soc.chipId("Qualcomm Technologies, Inc SM8850"))
        assertEquals("SM8850", Soc.chipId("SM8850-AC"))
        assertEquals("SM8850", Soc.chipId("SM8850AB"))
        assertEquals("SM8250", Soc.chipId("SM8250"))
        assertEquals("SM8650", Soc.chipId("SM8650"))
    }

    @Test
    fun `a chip that is not a Snapdragon id is null`() {
        assertNull(Soc.chipId("Qualcomm Technologies, Inc"))
        assertNull(Soc.chipId("kona"))
        assertNull(Soc.chipId("Exynos 2400"))
        assertNull(Soc.chipId("Tensor G3"))
        assertNull(Soc.chipId(null))
        assertNull(Soc.chipId(""))
        assertNull(Soc.chipId("   "))
    }

    @Test
    fun `reads the Hardware line out of proc cpuinfo`() {
        val cpuInfo = """
            processor	: 0
            BogoMIPS	: 38.40
            Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32
            Hardware	: Qualcomm Technologies, Inc SM8850
            processor	: 1
        """.trimIndent()
        assertEquals("Qualcomm Technologies, Inc SM8850", Soc.hardwareFromCpuInfo(cpuInfo))
        assertEquals("SM8850", Soc.chipId(Soc.hardwareFromCpuInfo(cpuInfo)))
    }

    @Test
    fun `a cpuinfo without the Hardware line is null`() {
        assertNull(Soc.hardwareFromCpuInfo("processor\t: 0\nBogoMIPS\t: 38.40"))
        assertNull(Soc.hardwareFromCpuInfo(""))
        assertNull(Soc.hardwareFromCpuInfo(null))
    }
}
