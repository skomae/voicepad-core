package com.voicepad.models

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Remembers that a model file was read once and found whole, so it's never read again for that.
 *
 * The note sits beside the file (`model.gguf.checked`) and holds its SHA-256, size and date.
 * A file that was replaced, copied back from somewhere else, or is now expected to be a
 * different one no longer matches its note, and counts as unchecked.
 */
object FileCheck {
    /** Ends the note's name; leave these files out when copying or listing a model. */
    const val SUFFIX = ".checked"

    internal fun note(file: File) = File(file.path + SUFFIX)

    /** Whether [file] was found whole before. [sha256] is the expected hash, if known. */
    fun isChecked(file: File, sha256: String?): Boolean {
        val parts = runCatching { note(file).readText().trim().split(' ') }.getOrNull() ?: return false
        return parts.size == 3 && file.isFile && (sha256 == null || parts[0].equals(sha256, ignoreCase = true)) &&
            parts[1] == file.length().toString() && parts[2] == file.lastModified().toString()
    }

    /**
     * Reads [file] and compares it with [sha256]; true (and noted) when it's whole. Without an
     * expected hash there is nothing to compare, so it's noted as it is.
     */
    fun check(file: File, sha256: String?, stop: () -> Boolean = { false }): Boolean {
        if (isChecked(file, sha256)) return true
        val actual = file.inputStream().use { hash(it, stop) }
        if (sha256 != null && !actual.equals(sha256, ignoreCase = true)) return false
        remember(file, actual)
        return true
    }

    /** Deletes [file] with its note. Safe while a model is still using it: the space is freed when it's closed. */
    fun discard(file: File) {
        note(file).delete()
        file.delete()
    }

    internal fun remember(file: File, sha256: String) {
        runCatching { note(file).writeText("$sha256 ${file.length()} ${file.lastModified()}") }
    }

    internal fun hash(input: InputStream, stop: () -> Boolean = { false }): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 18)
        while (true) {
            if (stop()) throw java.util.concurrent.CancellationException("Stopped checking the file.")
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
