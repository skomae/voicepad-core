package com.voicepad.capability

/**
 * How much speech-model horsepower this device has.
 *
 * The rule is the same everywhere — weak RAM, few cores or a 32-bit-only ABI is
 * LITE — but the numbers are each app's: VoicePad draws the line at 3.8 GB and 6
 * cores because it runs a large model beside an LLM, Universal at 2.5 GB and 4
 * cores because its turns are short. So they are [Limits], and the defaults here
 * are VoicePad's.
 *
 * Detection is the caller's: this takes the numbers, it does not read the device.
 */
object Tier {
    enum class Level { FULL, LITE }

    /**
     * The line between FULL and LITE. [ramBytes] ~3.8 GB, the default because it is
     * the stricter of the two apps' floors.
     */
    data class Limits(val ramBytes: Long = 3_800_000_000, val minCores: Int = 6)

    /**
     * The static gate: LITE when RAM is known and below [Limits.ramBytes], when
     * there are fewer than [Limits.minCores] cores, or when no 64-bit ABI is in
     * [abis].
     *
     * RAM of 0 or less is unknown and does not force LITE on its own.
     */
    fun detect(
        totalRamBytes: Long,
        cores: Int,
        abis: List<String>,
        limits: Limits = Limits(),
    ): Level = when {
        totalRamBytes in 1 until limits.ramBytes -> Level.LITE
        cores < limits.minCores -> Level.LITE
        abis.none { it == "arm64-v8a" || it == "x86_64" } -> Level.LITE
        else -> Level.FULL
    }
}
