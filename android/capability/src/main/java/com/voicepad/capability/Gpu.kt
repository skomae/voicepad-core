package com.voicepad.capability

/**
 * Whether the bundled Vulkan GPU backend may take layers on this phone's driver.
 *
 * The APK ships `libggml-vulkan.so` on every device, so nothing in the build says
 * which driver can run it — and the wrong answer is not a slow answer. On the
 * Adreno 650 in the Retroid Pocket Flip 2 (SD865, a 2023 driver build) the loader
 * hands out non-null stubs for Vulkan 1.2 entry points it never implemented, so
 * calling one is a SIGSEGV, and its shader compiler cannot link the backend's
 * SPIR-V at all.
 *
 * So the rule is an allow list with a floor and a blocklist:
 *
 * - [MIN_ADRENO_MODEL] (830) is the oldest Adreno driver generation known to run
 *   the backend. Everything below it, every non-Adreno GPU, and every probe that
 *   failed stays CPU-only — where KLEIDIAI is the verified fast path.
 * - **Untested 830 and later models are allowed.** The floor is a driver
 *   generation, not a list of phones: an Adreno 835 or 850 nobody has run yet is
 *   the same driver family as the ones that work, and refusing it would make the
 *   gate a per-device list that only grows by shipping an app update.
 * - [BROKEN_MODELS] are refused even though they are above the floor. Membership
 *   means one thing only: **the driver runs the backend at speed and computes
 *   wrong results.**
 *
 * ### Why 840 is blocked (decided 2026-12-13)
 *
 * The Adreno 840 — the OPPO Find N6 — runs the Vulkan backend *fast* and produces
 * nonsense. Measured 2026-12-12 by the user and independently by another session:
 * LFM3-1.7B and Qwen3-ASR both generated garbage output with layers on the GPU,
 * the same models fine on the CPU. splort's committed gate had it the other way
 * round, on a note that read "~19.7 tok/s verified" — that was a **speed**
 * measurement and never a correctness one.
 *
 * The rule that came out of that session, and the reason a number like
 * [MIN_ADRENO_MODEL] is not enough on its own:
 *
 * > Before allowing a model, read the text it writes. Speed alone proves nothing.
 *
 * A gate that only knows "is it fast enough" cannot see this class of bug: the
 * tokens per second were excellent. Correctness has to be read off the output, and
 * until it has been, the model number goes in [BROKEN_MODELS].
 *
 * This object is pure: the renderer string is a probe result the app passes in,
 * never something read here. In splort and the engine that probe is a headless
 * EGL/GLES query in JNI (`LlamaJni.gpuRenderer`), which makes no Vulkan calls, so
 * asking the question cannot trip the driver it is asking about.
 */
object Gpu {
    /** Smallest Adreno model whose driver generation runs the bundled backend. */
    const val MIN_ADRENO_MODEL = 830

    /**
     * Models that run the backend and compute wrong results — the one thing the
     * floor cannot express.
     *
     * 840: the OPPO Find N6. LFM3-1.7B and Qwen3-ASR produced nonsense there on
     * 2026-12-12 (measured twice, independently). Read the text a model writes
     * before removing a model from this set.
     */
    val BROKEN_MODELS: Set<Int> = setOf(840)

    // "Adreno (TM) 840" -> 840. Some drivers omit "(TM)" or space it differently,
    // so the model is whatever digit run follows the vendor name.
    private val ADRENO_RENDERER = Regex("(?i)\\badreno\\b[^0-9]*(\\d+)")

    /**
     * The Adreno model number in [renderer] ("Adreno (TM) 840" -> 840), or null
     * when the string is not an Adreno renderer or carries no number.
     *
     * Null is the honest answer for Mali, PowerVR, ANGLE wrappers that do not name
     * an Adreno, and a failed probe's empty string: none of them is evidence that
     * the bundled backend works.
     */
    fun parseAdrenoModel(renderer: String?): Int? {
        if (renderer.isNullOrBlank()) return null
        val match = ADRENO_RENDERER.find(renderer) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    /**
     * May the bundled Vulkan backend take layers here?
     *
     * True only for an Adreno at or above [MIN_ADRENO_MODEL] that is not in
     * [BROKEN_MODELS]. Every other answer is CPU-only: an unknown renderer, a
     * failed probe, a GPU below the floor, and the drivers whose results are wrong.
     *
     * [backendBuilt] is false when this app's APK carries no Vulkan backend — the
     * engine's does not, splort's does — and then the answer is no without looking
     * at the driver at all. It cannot be detected from in here; the app that built
     * the native code is the one that knows.
     */
    fun allowsOffload(renderer: String?, backendBuilt: Boolean = true): Boolean {
        if (!backendBuilt) return false
        val model = parseAdrenoModel(renderer) ?: return false
        return model >= MIN_ADRENO_MODEL && model !in BROKEN_MODELS
    }
}
