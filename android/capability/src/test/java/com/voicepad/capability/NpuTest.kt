package com.voicepad.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The HTP gate decides, per device, whether the bundled Hexagon kernel may be
 * initialized at all. Every wrong "yes" is a process abort — the backend has no CPU
 * fallback — so these assertions are deliberately paranoid: the verified OPPO is the
 * only configuration that passes.
 *
 * Ported from splort's `HtpGateTest`, keeping every case, with `skelPresent` renamed
 * `kernelUnpacked` and the `SHIPPED_ARCHS`/`VERIFIED_SOCS` pair folded into
 * [Npu.NPUS] (which chip ships which generation is one hardware fact, not two sets
 * that can drift apart). `optedIn` lost its default: it is the app's switch, and it
 * ships opposite ways in different apps.
 */
class NpuTest {

    private val oppo = "SM8850"
    private val retroid = "SM8250"

    @Test
    fun `the OPPO's SM8850 on HTP v81 with the kernel unpacked is allowed`() {
        assertTrue(Npu.allowsRun(oppo, 81, kernelUnpacked = true, optedIn = true))
        assertEquals(Npu.Reason.Ok, Npu.explain(oppo, 81, kernelUnpacked = true, optedIn = true))
        assertTrue(Npu.allowsArch(oppo, 81))
    }

    @Test
    fun `the chip table is one chip, one generation, pinned`() {
        assertEquals(mapOf("SM8850" to 81), Npu.NPUS)
        assertEquals(73, Npu.MIN_ARCH)
        assertEquals(85, Npu.MAX_ARCH)
    }

    @Test
    fun `every spelling of the chip that the phone reports is accepted`() {
        // Build.SOC_MODEL, ro.soc.model and /proc/cpuinfo all name the same SoC
        // differently; the gate normalises before it looks the chip up.
        for (soc in listOf("SM8850", "SM8850-AC", "Qualcomm Technologies, Inc SM8850", " sm8850 ")) {
            assertTrue(soc, Npu.allowsRun(soc, 81, kernelUnpacked = true, optedIn = true))
        }
    }

    @Test
    fun `the NPU stays off on a verified device unless the user opted in`() {
        // The switch is the only thing that turns this on for a device the gate
        // already accepts. No default here: splort ships it off, VoicePad on.
        assertFalse(Npu.allowsRun(oppo, 81, kernelUnpacked = true, optedIn = false))
        assertEquals(
            Npu.Reason.NotOptedIn,
            Npu.explain(oppo, 81, kernelUnpacked = true, optedIn = false),
        )
        assertTrue(Npu.allowsRun(oppo, 81, kernelUnpacked = true, optedIn = true))
    }

    @Test
    fun `a kernel that is not unpacked yet is never allowed`() {
        // Installing the model without the extracted kernel fails at session open,
        // and that throw is an abort.
        assertFalse(Npu.allowsRun(oppo, 81, kernelUnpacked = false, optedIn = true))
        assertEquals(
            Npu.Reason.NoKernel,
            Npu.explain(oppo, 81, kernelUnpacked = false, optedIn = true),
        )
    }

    @Test
    fun `the Retroid's SM8250 is gated off - v68 is below the v73 floor`() {
        assertFalse(Npu.allowsRun(retroid, 68, kernelUnpacked = true, optedIn = true))
        assertFalse(Npu.allowsArch(retroid, 68))
        assertEquals(Npu.Reason.UnknownChip, Npu.explain(retroid, 68, true, true))
        // Even a v81 arch cannot rescue an unlisted SoC, nor vice versa.
        assertFalse(Npu.allowsRun(retroid, 81, kernelUnpacked = true, optedIn = true))
        assertEquals(Npu.Reason.UnknownChip, Npu.explain(retroid, 81, true, true))
    }

    @Test
    fun `an arch we ship no kernel for stays off even on the verified chip`() {
        // Only the v81 kernel ships on SM8850. v73 is inside the backend's v73-v85
        // window but there is no v73 kernel for this chip, so it is refused — the
        // case the engine's global `arch == 81` constant would get wrong for the
        // next chip added.
        for (arch in listOf(73, 75, 79, 83, 85)) {
            assertTrue("v$arch is inside the backend window", arch in Npu.MIN_ARCH..Npu.MAX_ARCH)
            assertFalse("v$arch", Npu.allowsArch(oppo, arch))
            assertFalse("v$arch", Npu.allowsRun(oppo, arch, kernelUnpacked = true, optedIn = true))
            assertEquals(
                "v$arch",
                Npu.Reason.WrongGeneration,
                Npu.explain(oppo, arch, kernelUnpacked = true, optedIn = true),
            )
        }
        assertFalse(Npu.allowsRun(oppo, 68, kernelUnpacked = true, optedIn = true))
    }

    @Test
    fun `a failed probe or unknown chip fails closed`() {
        assertEquals(Npu.Reason.UnknownChip, Npu.explain(null, 81, true, true))
        assertEquals(Npu.Reason.UnknownChip, Npu.explain("", 81, true, true))
        assertEquals(Npu.Reason.UnknownChip, Npu.explain("Exynos 2400", 81, true, true))
        assertEquals(Npu.Reason.UnknownChip, Npu.explain("Tensor G3", 81, true, true))
        assertFalse(Npu.allowsRun(null, 81, kernelUnpacked = true, optedIn = true))
        // A probe that could not answer reports -1 or 0.
        for (arch in listOf(-1, 0, 1024)) {
            assertEquals(
                "arch $arch",
                Npu.Reason.WrongGeneration,
                Npu.explain(oppo, arch, kernelUnpacked = true, optedIn = true),
            )
        }
    }

    @Test
    fun `the chip is blamed before the switch`() {
        // The reason names the first fact that failed, so a phone that could never
        // work is not reported as the user's setting.
        assertEquals(Npu.Reason.UnknownChip, Npu.explain("SM8250", 81, false, false))
        assertEquals(Npu.Reason.WrongGeneration, Npu.explain(oppo, 73, false, false))
        assertEquals(Npu.Reason.NoKernel, Npu.explain(oppo, 81, false, false))
    }

    @Test
    fun `allowsRun is exactly explain equals Ok`() {
        val socs = listOf(
            "SM8850", "SM8850-AC", "Qualcomm Technologies, Inc SM8850", "SM8250",
            "sm8850", null, "", "   ", "kona",
        )
        val archs = listOf(-1, 0, 68, 73, 79, 81, 83, 85, 1024)
        for (soc in socs) for (arch in archs) for (kernel in listOf(true, false)) {
            for (opted in listOf(true, false)) {
                val label = "$soc/$arch/$kernel/$opted"
                val reason = Npu.explain(soc, arch, kernel, opted)
                assertEquals(label, reason == Npu.Reason.Ok, Npu.allowsRun(soc, arch, kernel, opted))
                // No decision here refuses with AppShipsNoNpu: an app with no NPU
                // kernel never asks this question, and words its own refusal.
                assertFalse(label, reason == Npu.Reason.AppShipsNoNpu)
            }
        }
    }
}
