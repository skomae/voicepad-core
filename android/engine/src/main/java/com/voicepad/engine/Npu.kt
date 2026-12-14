package com.voicepad.engine

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log
import java.io.File

/**
 * Whether this phone's Hexagon NPU can be used.
 *
 * Deliberately narrow: the Hexagon backend closes the app instead of falling back
 * when anything is wrong, so both the chip and its NPU generation must be ones this
 * was run on. Widen [CHIPS] only after testing on that chip, and [ARCH] only
 * together with shipping that generation's `libggml-htp-vNN.so`.
 */
object Npu {
    /** The NPU generation whose kernel is in assets/hexagon. */
    const val ARCH = 81

    /** Snapdragon 8 Elite Gen 5, tested on the OPPO Find N6. */
    val CHIPS = setOf("SM8850")

    /** This phone's chip, or null before Android 12. */
    val chip: String? get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null

    /** The chip itself, from names like "SM8850" and "SM8850-AC". */
    fun allowsChip(socModel: String?): Boolean =
        socModel.orEmpty().trim().uppercase().substringBefore('-') in CHIPS

    fun allows(socModel: String?, arch: Int): Boolean = allowsChip(socModel) && arch == ARCH

    /**
     * This phone's NPU generation (81 for v81), or -1. Ask [allowsChip] first, so no other
     * phone even loads the NPU library. Opens nothing on the NPU, so it shouldn't be able to
     * crash, but an app that asks at every start should mark the attempt all the same.
     */
    fun arch(context: Context): Int {
        val dir = context.applicationInfo.nativeLibraryDir
        LlamaModel.loadNative(dir)
        // The driver expects the NPU's code unpacked before anything asks it about the
        // hardware, and a fresh install hasn't unpacked it yet. Idempotent: rewrites the
        // same bytes, and only runs on a chip the gate already allowed.
        runCatching { unpackKernel(context) }.onFailure {
            Log.w(TAG, "probe: couldn't unpack the NPU kernel", it)
        }
        val arch = NpuAsrJni.dspArch(dir)
        Log.i(TAG, "probe: dspArch=$arch")
        return arch
    }

    private const val TAG = "VoicePadEngine"

    private const val KERNEL = "libggml-htp-v$ARCH.so"

    /**
     * The code the NPU itself runs. Not an Android library, so it's an asset; the
     * NPU's driver needs it as a readable, executable file. Written every time, so
     * an app update can't leave an old one behind.
     *
     * Both [Qwen3Asr.load] and a text model's [LlamaModel.load] take this directory:
     * one copy serves everything on the NPU. Its path must stay absolute (the backend
     * builds a `file://` address from it).
     */
    fun unpackKernel(context: Context): File {
        val dir = File(context.filesDir, "hexagon").apply { mkdirs() }
        val part = File(dir, "$KERNEL.part")
        context.assets.open("hexagon/$KERNEL").use { input -> part.outputStream().use { input.copyTo(it) } }
        Os.chmod(part.absolutePath, 0b111_101_101) // 0755
        check(part.renameTo(File(dir, KERNEL))) { "Couldn't unpack the NPU's code." }
        return dir
    }
}
