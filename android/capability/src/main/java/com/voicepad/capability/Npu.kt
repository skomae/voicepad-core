package com.voicepad.capability

/**
 * Whether this phone's Hexagon NPU may be used at all.
 *
 * Narrow on purpose. The Hexagon backend has **no CPU fallback**: at session open
 * it either brings the NPU up or throws, and an uncaught throw through JNI kills
 * the process. So a chip is listed here only after a model was run on it and its
 * output was read, and its generation is one whose `libggml-htp-vNN.so` the app
 * actually ships — asking the DSP loader for a kernel that is not in the APK is
 * itself an abort.
 *
 * Three facts have to agree, and every one of them is something the app already
 * knows:
 *
 *  1. **The chip** — [Soc.chipId] from `Build.SOC_MODEL` or `/proc/cpuinfo`.
 *  2. **The generation** — the FastRPC capability query's answer, which opens no
 *     session and loads no kernel, so asking is safe. It has to be the generation
 *     [NPUS] records for *this* chip, not one constant for every phone.
 *  3. **The state** — the kernel is unpacked on disk, and the user turned the NPU
 *     on. Both are app decisions and are passed in: the opt-in default is
 *     deliberately not here, because splort ships it **off** (slow for the models
 *     it chats with) and VoicePad and Universal ship it **on** (Qwen3-ASR is
 *     5–10× faster there). Both are right for their app.
 *
 * Verified so far: OPPO Find N6 / SM8850 / Hexagon v81. The Snapdragon 8 Gen 2
 * (SM8550, v73) is deliberately absent even though the backend supports v73: no
 * v73 kernel is shipped, and the AYN Thor's device tree turns the CDSP off
 * entirely, so the query fails and the model never loads. Listing it would only
 * make every app on that phone try and fail.
 *
 * Nothing here reads the device: the chip string, the generation number, whether
 * the kernel is on disk and the opt-in bit all come in as arguments. The FastRPC
 * query and the asset unpacking stay in the engine's JNI and each app.
 */
object Npu {
    /**
     * Chip -> the Hexagon generation whose kernel ships and was verified on that
     * chip.
     *
     * Per chip, not one constant: a second chip at v73 must not need this check
     * edited to admit it, and a chip at a newer generation than v81 must not pass
     * on the strength of the number alone.
     */
    val NPUS: Map<String, Int> = mapOf(
        "SM8850" to 81, // Snapdragon 8 Elite Gen 5, tested on the OPPO Find N6.
    )

    /** Lowest Hexagon generation `ggml-hexagon` supports at all. */
    const val MIN_ARCH = 73

    /** Highest Hexagon generation `ggml-hexagon` supports at all. */
    const val MAX_ARCH = 85

    /** Why an NPU run was refused, so every app's log line can say the same thing. */
    enum class Reason {
        /** Chip listed, generation matches, kernel on disk, user opted in. */
        Ok,

        /** No Snapdragon id in what the phone reported, or a chip not in [NPUS]. */
        UnknownChip,

        /** The chip's generation in [NPUS] is not the one the phone reported. */
        WrongGeneration,

        /** Right chip, right generation, but the kernel is not unpacked on disk. */
        NoKernel,

        /** Every fact says yes and the user's switch says no. */
        NotOptedIn,

        /**
         * This build carries no NPU kernel at all.
         *
         * No decision below returns this — the argument that would produce it is
         * missing on purpose, because an app that ships no NPU does not ask the
         * question. It is here so such an app words its refusal the same way the
         * rest do, instead of logging [UnknownChip] about a phone it never
         * looked at.
         */
        AppShipsNoNpu,
    }

    /** The generation recorded for [soc], or null when the chip is not listed. */
    private fun generationFor(soc: String?): Int? = Soc.chipId(soc)?.let { NPUS[it] }

    /**
     * The chip is listed and [arch] is the generation [NPUS] records for it, inside
     * the backend's own [MIN_ARCH]–[MAX_ARCH] window.
     *
     * Says nothing about the kernel being unpacked or the user opting in — see
     * [allowsRun].
     */
    fun allowsArch(soc: String?, arch: Int): Boolean =
        generationFor(soc) == arch && arch in MIN_ARCH..MAX_ARCH

    /**
     * The whole decision: the chip is verified, its shipped generation is the one
     * the phone reports, the kernel is unpacked, and the user opted in.
     *
     * [kernelUnpacked] is a fact, not an intention: a missing kernel file turns
     * session open into an abort, so "not unpacked yet" counts as "not allowed".
     */
    fun allowsRun(soc: String?, arch: Int, kernelUnpacked: Boolean, optedIn: Boolean): Boolean =
        explain(soc, arch, kernelUnpacked, optedIn) == Reason.Ok

    /**
     * The same decision, with the reason, for the log line every app writes anyway.
     *
     * The first fact that fails is the one reported, in this order: the chip, its
     * generation, the kernel on disk, then the user's switch — so a phone that was
     * never going to work is never blamed on the user's setting.
     */
    fun explain(soc: String?, arch: Int, kernelUnpacked: Boolean, optedIn: Boolean): Reason = when {
        generationFor(soc) == null -> Reason.UnknownChip
        !allowsArch(soc, arch) -> Reason.WrongGeneration
        !kernelUnpacked -> Reason.NoKernel
        !optedIn -> Reason.NotOptedIn
        else -> Reason.Ok
    }
}
