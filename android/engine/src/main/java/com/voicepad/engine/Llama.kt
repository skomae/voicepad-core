package com.voicepad.engine

import java.io.File

/**
 * A GGUF text model, through llama.cpp: on the CPU, or with [load]'s `npuKernelDir` on the
 * phone's Hexagon NPU. Every request starts from an empty context, so nothing leaks from
 * one into the next. Calls block: use a background thread.
 *
 * The app needs `packaging { jniLibs.useLegacyPackaging = true }`: llama.cpp picks its
 * CPU code at runtime from the extracted library folder.
 */
class LlamaModel private constructor(
    private val handle: Long,
    /** Whether every layer runs on the NPU rather than the CPU. */
    val onNpu: Boolean,
) {
    /**
     * Writes the reply to [stream] as it is produced. False if it failed or was stopped;
     * what was written by then is not an answer. Leave the examples empty for none.
     */
    fun stream(
        system: String,
        exampleIn: String,
        exampleOut: String,
        user: String,
        maxTokens: Int,
        stream: TokenStream,
        /** For models that think out loud: closes the thought before it starts. */
        noThinking: Boolean = false,
    ): Boolean = LlamaJni.completeStreaming(handle, system, exampleIn, exampleOut, user, maxTokens, stream, noThinking)

    /**
     * The whole reply as UTF-8, every token held to [grammar] (GBNF, starting at "root").
     * Null on failure. A reply cut off by [maxTokens] can end in half a character.
     */
    fun complete(
        system: String,
        exampleIn: String,
        exampleOut: String,
        example2In: String,
        example2Out: String,
        user: String,
        maxTokens: Int,
        grammar: String = "",
        noThinking: Boolean = false,
    ): ByteArray? = LlamaJni.completeWithGrammar(
        handle, system, exampleIn, exampleOut, example2In, example2Out, user, maxTokens, grammar, noThinking,
    )

    /** Frees the model. Nothing may be called on it afterwards. */
    fun release() = LlamaJni.release(handle)

    companion object {
        /**
         * Null when llama.cpp rejects [file]; [lastError] says why.
         *
         * [npuKernelDir], from [Npu.unpackKernel], runs every layer on the phone's NPU: measured
         * at 1.7x the tokens per second and 28x the prompt speed of the CPU on the Find N6, and
         * far steadier while the phone is busy. It is `arm64-v8a` only, so ask [Npu.allows] first,
         * mark the load and each call on disk (it can close the app), and run one NPU job at a
         * time. Null keeps everything on the CPU, which is the default.
         *
         * A model asked for the NPU never quietly ends up on the CPU: the load returns null
         * instead, so a fallback is the caller's decision.
         */
        fun load(file: File, nativeLibDir: String, threads: Int, npuKernelDir: String? = null): LlamaModel? {
            loadNative(nativeLibDir)
            val onNpu = npuKernelDir != null
            return LlamaJni
                .create(file.absolutePath, threads, nativeLibDir, npuKernelDir.orEmpty(), onNpu)
                .takeIf { it != 0L }?.let { LlamaModel(it, onNpu) }
        }

        private val nativeLoadError: Throwable? by lazy {
            runCatching { System.loadLibrary("voicepad_engine") }.exceptionOrNull()
        }

        /** Loads the native code and its CPU backends from [nativeLibDir], or throws why it can't. */
        fun loadNative(nativeLibDir: String) {
            nativeLoadError?.let { throw IllegalStateException("llama.cpp isn't available in this build.", it) }
            check(LlamaJni.init(nativeLibDir)) {
                "llama.cpp found no CPU backend in $nativeLibDir" + lastError().takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            }
        }

        /** llama.cpp's latest warning or error. */
        fun lastError(): String = LlamaJni.lastError()
    }
}

/** Receives a reply while the model writes it. Called from native code. */
interface TokenStream {
    /** One token's bytes, which can end in the middle of a character. */
    fun onBytes(piece: ByteArray)

    /** Asked every few tokens; true stops the model. */
    fun isCancelled(): Boolean
}

internal object LlamaJni {
    @JvmStatic external fun init(nativeLibDir: String): Boolean
    @JvmStatic external fun lastError(): String
    @JvmStatic external fun create(path: String, threads: Int, nativeLibDir: String, npuKernelDir: String, onNpu: Boolean): Long
    @JvmStatic external fun completeStreaming(
        handle: Long, system: String, exampleIn: String, exampleOut: String, user: String,
        maxTokens: Int, stream: TokenStream, noThinking: Boolean,
    ): Boolean
    @JvmStatic external fun completeWithGrammar(
        handle: Long, system: String, exampleIn: String, exampleOut: String, example2In: String, example2Out: String,
        user: String, maxTokens: Int, grammar: String, noThinking: Boolean,
    ): ByteArray?
    @JvmStatic external fun release(handle: Long)
}
