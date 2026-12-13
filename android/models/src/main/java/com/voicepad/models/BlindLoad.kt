package com.voicepad.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** These files turned out damaged and were deleted; downloading them again fixes it. */
class DamagedModelException(val files: List<File>) :
    IOException("Damaged: ${files.joinToString { it.name }}")

/** A model file on disk, and its published hash if there is one. */
data class ModelFile(val file: File, val sha256: String? = null)

/**
 * Loads a model at once and checks its files behind it, instead of making the user wait for the
 * check first. Each file is only ever checked once (see [FileCheck]).
 *
 * The risk is that a damaged file can crash native code, which closes the app. So before such a
 * load a mark is put on disk, and taken away when the check is done. Found at the next start, it
 * means the app closed in between, and that once the check comes first. Ask [closedUnchecked]
 * before blaming a crash on anything else, such as the NPU.
 *
 * Only for data. Never load code this way.
 */
class BlindLoad(private val scope: CoroutineScope) {

    /**
     * Runs [load] on [files]. [onDamaged] runs later, on [scope], if a file turns out damaged:
     * stop using the model, then download it again. The damaged files are already deleted.
     *
     * Throws [DamagedModelException] when that is known before or because [load] fails, and
     * otherwise whatever [load] throws.
     */
    suspend fun <T> load(files: List<ModelFile>, onDamaged: suspend (DamagedModelException) -> Unit, load: suspend () -> T): T {
        val unchecked = withContext(Dispatchers.IO) { files.filterNot { FileCheck.isChecked(it.file, it.sha256) } }
        if (unchecked.isEmpty()) return load()
        if (unchecked.any { mark(it.file).exists() }) {
            check(unchecked)?.let { throw it }
            return load()
        }
        withContext(Dispatchers.IO) { unchecked.forEach { runCatching { mark(it.file).writeText("") } } }
        val model = try {
            load()
        } catch (e: CancellationException) {
            unchecked.forEach { mark(it.file).delete() }
            throw e
        } catch (e: Throwable) {
            throw check(unchecked)?.apply { addSuppressed(e) } ?: e
        }
        scope.launch { check(unchecked)?.let { onDamaged(it) } }
        return model
    }

    /** Whether the app closed while using [files] before they had been checked. */
    fun closedUnchecked(files: List<ModelFile>) =
        files.any { mark(it.file).exists() && !FileCheck.isChecked(it.file, it.sha256) }

    /** Checks and deletes what's damaged; null when all is well. */
    private suspend fun check(files: List<ModelFile>): DamagedModelException? = withContext(Dispatchers.IO) {
        val damaged = files.filterNot { model ->
            // Gone means the model was deleted meanwhile: nothing to report.
            !model.file.exists() || FileCheck.check(model.file, model.sha256) { !isActive }
        }
        damaged.forEach { FileCheck.discard(it.file) }
        files.forEach { mark(it.file).delete() }
        damaged.takeIf { it.isNotEmpty() }?.let { DamagedModelException(it.map(ModelFile::file)) }
    }

    private fun mark(file: File) = File(file.path + ".unchecked")
}
