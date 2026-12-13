package com.voicepad.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where a model file comes from. Give [sha256] whenever the publisher states it, with a [url]
 * that always serves that exact file (a release asset, or a Hugging Face link with the commit in
 * it rather than `main`): a newer file there would otherwise look damaged.
 *
 * [token] is for files behind a sign-in, sent as a bearer token. Only [url]'s own site gets it,
 * never one it redirects to.
 */
data class ModelSource(val url: String, val bytes: Long? = null, val sha256: String? = null, val token: String? = null) {
    /** Leaves out the token, so it can't end up in a log. */
    override fun toString() = "ModelSource($url, $bytes bytes, $sha256)"
}

/** The server's answer means trying again won't help. */
class DownloadRefusedException(val status: Int, url: String) : IOException("HTTP $status downloading $url")

class NotEnoughSpaceException(val neededBytes: Long, val freeBytes: Long) :
    IOException("Needs ${neededBytes / 1_000_000} MB, but only ${freeBytes / 1_000_000} MB is free.")

/**
 * A finished download. [file] can be loaded at once; [whole] says moments later whether it
 * arrived undamaged. A damaged file has been deleted by the time [whole] is false, which
 * doesn't disturb a model already using it. [BlindLoad] does both.
 */
class Fetched(val file: File, val whole: Deferred<Boolean>)

/**
 * Downloads model files so that a dropped connection costs seconds, not the whole file.
 *
 * - What has arrived stays in `<file>.part`. The next try, or the next start of the app, goes on
 *   from there. Cancelling is a pause.
 * - Tries again by itself, up to [attempts] times in a row without any progress.
 * - Hashes the file while it arrives, including what an earlier run left, so checking costs no
 *   waiting at the end.
 * - [keepAlive] keeps it going with the screen locked.
 *
 * Checks outlive the call that downloaded, so [scope] should live as long as the app.
 * Download one file to one place at a time; the caller makes sure of that.
 */
class ModelFetcher(
    private val scope: CoroutineScope,
    private val keepAlive: KeepAlive = KeepAlive.NONE,
    private val attempts: Int = 5,
    private val firstDelayMs: Long = 1_000,
    private val readTimeoutMs: Int = 30_000,
) {
    /** Downloads [source] to [dest]. [progress] gets 0..1. [title] is for the notification. */
    suspend fun fetch(source: ModelSource, dest: File, title: String, progress: (Double) -> Unit = {}): Fetched =
        fetch(source, dest, title, progress, null)

    /**
     * The same for an archive: [unpack] reads it while it downloads. If the server makes the
     * download start over, [unpack] runs again from the beginning, so it must clear what it wrote.
     * [dest] is deleted once [unpack] has finished and the archive turned out whole; a damaged one
     * throws [DamagedModelException].
     */
    suspend fun fetchAndUnpack(
        source: ModelSource, dest: File, title: String, progress: (Double) -> Unit = {}, unpack: suspend (InputStream) -> Unit,
    ) {
        val fetched = fetch(source, dest, title, progress, unpack)
        if (!fetched.whole.await()) throw DamagedModelException(listOf(dest))
        FileCheck.discard(dest)
    }

    private suspend fun fetch(
        source: ModelSource, dest: File, title: String, progress: (Double) -> Unit, unpack: (suspend (InputStream) -> Unit)?,
    ): Fetched = keepAlive.during(title) { percent ->
        val report = { done: Double -> progress(done); percent((done * 100).toInt()) }
        withContext(Dispatchers.IO) {
            dest.parentFile?.mkdirs()
            // Finished earlier, perhaps by a run that was closed before unpacking it.
            if (dest.isFile && (source.bytes == null || dest.length() == source.bytes)) {
                unpack?.let { dest.inputStream().use { input -> it(input) } }
                report(1.0)
                return@withContext Fetched(dest, scope.async(Dispatchers.IO) { checkOrDelete(dest, source.sha256) })
            }
            download(source, dest, report, unpack)
        }
    }

    private suspend fun download(
        source: ModelSource, dest: File, report: (Double) -> Unit, unpack: (suspend (InputStream) -> Unit)?,
    ): Fetched {
        FileCheck.discard(dest)
        val part = Part(File(dest.path + ".part"), source)
        val growing = GrowingFile(part.file)
        val hash = CompletableDeferred<String>()
        val forHash = growing.reader()
        val forUnpack = unpack?.let { growing.reader() }
        // In a job of its own, so that a failed download doesn't cancel the app's whole scope.
        val hasher = scope.launch(Dispatchers.IO) {
            try { hash.complete(forHash.all { FileCheck.hash(it) }) } catch (e: Throwable) { hash.completeExceptionally(e) }
        }
        hasher.invokeOnCompletion { hash.cancel(); forHash.close() }
        try {
            coroutineScope {
                val reader = unpack?.let { read -> async { forUnpack!!.all { read(it) } } }
                try {
                    transfer(source, part, growing, report)
                } catch (e: Throwable) {
                    // The reader waits inside a blocking call; only this wakes it.
                    growing.fail(e)
                    throw e
                }
                growing.finish()
                reader?.await()
            }
            if (!part.file.renameTo(dest)) throw IOException("Couldn't save ${dest.name}.")
            part.forget()
        } catch (e: Throwable) {
            growing.fail(e)
            hasher.cancel()
            if (part.file.length() == 0L) { part.file.delete(); part.forget() }
            throw e
        } finally {
            forUnpack?.close()
        }
        report(1.0)
        return Fetched(dest, scope.async(Dispatchers.IO) {
            val actual = hash.await()
            val whole = source.sha256 == null || actual.equals(source.sha256, ignoreCase = true)
            if (whole) FileCheck.remember(dest, actual) else FileCheck.discard(dest)
            whole
        })
    }

    private fun checkOrDelete(file: File, sha256: String?): Boolean =
        FileCheck.check(file, sha256).also { if (!it) FileCheck.discard(file) }

    private suspend fun transfer(source: ModelSource, part: Part, growing: GrowingFile, report: (Double) -> Unit) {
        growing.grewTo(part.file.length())
        var failures = 0
        while (true) {
            val before = part.file.length()
            try {
                return attempt(source, part, growing, report)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is DownloadRefusedException || e is NotEnoughSpaceException) throw e
                failures = if (part.file.length() > before) 1 else failures + 1
                if (failures >= attempts) throw e
                delay((firstDelayMs shl (failures - 1)).coerceAtMost(30_000))
            }
        }
    }

    /** One connection. Returns when the file is complete. */
    private suspend fun attempt(source: ModelSource, part: Part, growing: GrowingFile, report: (Double) -> Unit): Unit = coroutineScope {
        val have = part.file.length()
        if (source.bytes != null && have == source.bytes) return@coroutineScope
        var connection: HttpURLConnection? = null
        // A blocked read doesn't notice that it was cancelled; closing the connection wakes it.
        val watch = launch { try { awaitCancellation() } finally { connection?.disconnect() } }
        try {
            var url = URL(source.url)
            var status: Int
            var redirects = 0
            // Followed here, not by HttpURLConnection: it won't go from http to https, and the
            // token must stay with the first site.
            while (true) {
                ensureActive()
                connection = connect(source, url, have, part.tag)
                status = connection.responseCode
                val next = connection.getHeaderField("Location")
                if (status !in REDIRECTS || next == null) break
                if (++redirects > 10) throw IOException("Too many redirects downloading ${source.url}")
                connection.disconnect()
                url = URL(url, next)
                if (url.protocol != "https" && url.protocol != "http") throw DownloadRefusedException(status, source.url)
            }
            if (status == 416) {
                val total = connection.getHeaderField("Content-Range")?.substringAfter("*/", "")?.toLongOrNull()
                // Everything was already here: the app was closed just before the rename.
                if (total == have && have > 0 && (source.bytes == null || source.bytes == have)) return@coroutineScope
                part.empty(growing)
                throw IOException("The server couldn't continue ${source.url}.")
            }
            if (status in 400..499 && status != 408 && status != 429) throw DownloadRefusedException(status, source.url)
            if (status != 200 && status != 206) throw IOException("HTTP $status downloading ${source.url}")

            val total: Long
            if (status == 206) {
                val range = contentRange(connection.getHeaderField("Content-Range"))
                if (range == null || range.first != have) {
                    part.empty(growing)
                    throw IOException("The server continued from the wrong place.")
                }
                total = range.second
            } else {
                // The whole file, whether or not a part of it was asked for.
                if (have > 0) part.empty(growing)
                total = connection.contentLengthLong
            }
            if (source.bytes != null && total > 0 && total != source.bytes) {
                part.empty(growing)
                throw DownloadRefusedException(status, "${source.url}: it has $total bytes, not ${source.bytes}")
            }
            part.remember(connection.getHeaderField("ETag"))
            val expected = if (total > 0) total else source.bytes ?: -1L
            var length = part.file.length()
            val free = part.file.absoluteFile.parentFile!!.usableSpace
            if (expected - length > free) throw NotEnoughSpaceException(expected - length, free)

            FileOutputStream(part.file, true).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    var reported = -1
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (expected > 0) {
                            val thousandths = (length * 1000 / expected).toInt()
                            if (thousandths != reported) { reported = thousandths; report((thousandths / 1000.0).coerceAtMost(0.999)) }
                        }
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        length += n
                        growing.grewTo(length)
                    }
                }
                out.fd.sync()
            }
            if (expected > 0 && length > expected) part.empty(growing)
            if (expected > 0 && length != expected) throw IOException("The connection closed after $length of $expected bytes.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // Android's HTTP code can throw these when the connection is closed under it.
            throw IOException("The connection failed.", e)
        } finally {
            watch.cancel()
            connection?.disconnect()
        }
    }

    private fun connect(source: ModelSource, url: URL, have: Long, tag: String?) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 30_000
        readTimeout = readTimeoutMs
        instanceFollowRedirects = false
        // Compressed, the byte positions would be those of the compressed stream.
        setRequestProperty("Accept-Encoding", "identity")
        if (!source.token.isNullOrBlank() && sameSite(url, URL(source.url))) setRequestProperty("Authorization", "Bearer ${source.token.trim()}")
        if (have > 0) {
            setRequestProperty("Range", "bytes=$have-")
            tag?.let { setRequestProperty("If-Range", it) }
        }
    }

    /** What has arrived so far, and a note of which file it belongs to. */
    private class Part(val file: File, source: ModelSource) {
        private val note = File(file.path + ".from")
        private val from = source.sha256?.lowercase() ?: source.url
        var tag: String? = null
            private set

        init {
            val lines = runCatching { note.readLines() }.getOrDefault(emptyList())
            // The start of another file (a newer model) must not be continued as this one.
            if (lines.firstOrNull() == from) tag = lines.getOrNull(1)?.ifEmpty { null } else file.delete()
            if (source.bytes != null && file.length() > source.bytes) file.delete()
            file.createNewFile()
        }

        fun remember(etag: String?) {
            // If-Range only works with a strong tag.
            tag = etag?.takeIf { it.startsWith('"') }
            note.writeText("$from\n${tag.orEmpty()}")
        }

        fun empty(growing: GrowingFile) {
            growing.startOver()
            tag = null
            // Emptied, not deleted: the readers keep it open.
            FileOutputStream(file).close()
        }

        fun forget() { note.delete() }
    }

    internal companion object {
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** Protocol and port count too: a token sent over https must not repeat over http. */
        fun sameSite(a: URL, b: URL) = a.protocol == b.protocol && a.host.equals(b.host, ignoreCase = true) &&
            (if (a.port < 0) a.defaultPort else a.port) == (if (b.port < 0) b.defaultPort else b.port)

        /** First byte and total length in `bytes 100-199/200`; null when either is missing. */
        fun contentRange(header: String?): Pair<Long, Long>? {
            val match = header?.let { Regex("""bytes\s+(\d+)-\d+/(\d+)""", RegexOption.IGNORE_CASE).matchEntire(it.trim()) } ?: return null
            return (match.groupValues[1].toLongOrNull() ?: return null) to (match.groupValues[2].toLongOrNull() ?: return null)
        }
    }
}
