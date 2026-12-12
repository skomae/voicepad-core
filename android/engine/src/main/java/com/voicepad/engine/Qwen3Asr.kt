package com.voicepad.engine

import android.content.Context
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Qwen3-ASR 0.6B on the phone's NPU, through llama.cpp. It holds about 2.1 GB while
 * loaded. Calls block, and only one may run at a time.
 *
 * Any call can close the app if the NPU misbehaves, so mark each one on disk and offer
 * the CPU instead at the next start.
 */
class Qwen3Asr private constructor(private val handle: Long) {
    /** [language] is an ISO code ("en"), or null for silence and for mixtures. */
    data class Reply(val text: String, val language: String?)

    /**
     * Transcribes 16 kHz mono [samples]. Null if [stop] turned true first; throws if the
     * model failed. Can leave out one language when the recording changes language.
     */
    fun transcribe(samples: FloatArray, stop: AtomicBoolean? = null): Reply? {
        val reply = NpuAsrJni.transcribe(handle, samples, stop)
        if (reply == null && stop?.get() == true) return null
        return parse((reply ?: error("The NPU couldn't transcribe this recording.")).toString(Charsets.UTF_8))
    }

    /** Frees the model. Nothing may be called on it afterwards. */
    fun release() = NpuAsrJni.release(handle)

    /** A file the model needs, to download into one folder. */
    data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)

    companion object {
        /** 50 s of steady speech took 6.7 s on the Find N6, and 60 s took 8.6 s. */
        const val MAX_SECONDS = 50.0

        private const val TEXT_MODEL = "Qwen3-ASR-0.6B-Q8_0.gguf"
        private const val AUDIO_MODEL = "mmproj-Qwen3-ASR-0.6B-Q8_0.gguf"
        private const val SOURCE = "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/resolve/main"
        private const val THREADS = 4

        /** About 1 GB in all. */
        val FILES = listOf(
            ModelFile(
                TEXT_MODEL, "$SOURCE/$TEXT_MODEL", 804_749_536,
                "05c9e10cecb37f6fc0cac0e786195dba82f12c15021f0b8a09473dbf3b6f090d",
            ),
            ModelFile(
                AUDIO_MODEL, "$SOURCE/$AUDIO_MODEL", 214_392_544,
                "3b5e371a03e7d14bc1b5a66f38ff3c5eec3a99b3f96deb72b3814da9adafb16d",
            ),
        )

        /** Loads [FILES] from [modelDir]. Throws if this phone isn't allowed or the model won't load. */
        fun load(context: Context, modelDir: File): Qwen3Asr {
            check(Npu.allowsChip(Npu.chip) && Npu.allows(Npu.chip, Npu.arch(context))) { "This phone's NPU isn't supported." }
            val handle = NpuAsrJni.create(
                context.applicationInfo.nativeLibraryDir, Npu.unpackKernel(context).absolutePath,
                File(modelDir, TEXT_MODEL).absolutePath, File(modelDir, AUDIO_MODEL).absolutePath, THREADS,
            )
            check(handle != 0L) { "The NPU couldn't load the model." }
            return Qwen3Asr(handle)
        }

        /** Splits the model's reply, "language English<asr_text>Hello.", into its language and text. */
        internal fun parse(reply: String): Reply {
            val text = reply.substringAfter("<asr_text>", reply.removePrefix("language None")).trim()
            return Reply(text, languageCode(reply.substringBefore("<asr_text>", "").removePrefix("language").trim()))
        }

        /** "English" to "en"; null for "None" and for mixtures ("Chinese,English"). */
        private fun languageCode(name: String): String? = when (name) {
            "Cantonese" -> "yue"
            else -> Locale.getISOLanguages().firstOrNull { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) == name }
        }
    }
}

internal object NpuAsrJni {
    @JvmStatic external fun dspArch(nativeLibDir: String): Int
    @JvmStatic external fun create(nativeLibDir: String, kernelDir: String, textModel: String, audioModel: String, threads: Int): Long
    @JvmStatic external fun transcribe(handle: Long, samples: FloatArray, stop: AtomicBoolean?): ByteArray?
    @JvmStatic external fun release(handle: Long)
}
