package com.voicepad.capability

/**
 * Which Snapdragon this phone is, from the spellings Android and the kernel report it in.
 *
 * Two sources, because neither is enough everywhere: `Build.SOC_MODEL` only exists
 * from Android 12, and the `Hardware :` line of `/proc/cpuinfo` exists on every
 * version but is whatever the vendor's kernel fills in — sometimes the chip id
 * ("Qualcomm Technologies, Inc SM8850"), sometimes a board name.
 *
 * Both are plain reads, so both can be done anywhere; this object only does the
 * parsing, and takes the text as a string. [Npu] compares the result against its
 * chip table.
 */
object Soc {
    // "SM8850", "sm8850", "Qualcomm Technologies, Inc SM8850", "SM8850-AC".
    // Trailing letters are a variant suffix, not part of the id.
    private val SOC_MODEL = Regex("(?i)\\bSM(\\d{4})[A-Z]{0,4}\\b")

    private val HARDWARE_LINE = Regex("(?im)^\\s*hardware\\s*:\\s*(.+?)\\s*$")

    /**
     * The chip id inside [raw] ("SM8850-AC", "Qualcomm Technologies, Inc SM8850" ->
     * "SM8850"), or null when there is none.
     *
     * Upper-cased, so `Build.SOC_MODEL`, `ro.soc.model` and a cpuinfo line all
     * compare alike. Null for anything that is not a Snapdragon id — an Exynos, a
     * Tensor, a board name like "kona" — because a chip nobody listed is a chip
     * whose NPU nobody ran.
     */
    fun chipId(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val match = SOC_MODEL.find(raw) ?: return null
        return "SM" + match.groupValues[1]
    }

    /**
     * The `Hardware :` value out of a `/proc/cpuinfo` dump, or null when the file
     * has no such line or [cpuInfo] is empty.
     *
     * The value is returned as the kernel wrote it; [chipId] is what turns it into
     * something comparable.
     */
    fun hardwareFromCpuInfo(cpuInfo: String?): String? {
        if (cpuInfo.isNullOrBlank()) return null
        return HARDWARE_LINE.find(cpuInfo)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
    }
}
