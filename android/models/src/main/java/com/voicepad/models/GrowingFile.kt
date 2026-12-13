package com.voicepad.models

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** The download had to begin again, so whatever was read from it must be read again too. */
internal class StartedOverException : IOException("The download started over.")

private class StoppedException(val why: Throwable) : IOException("The download stopped.", why)

/**
 * A file that is still being downloaded, for readers that don't want to wait for the end:
 * one hashes it and one may unpack it while the rest arrives.
 */
internal class GrowingFile(private val file: File) {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private var length = 0L
    private var finished = false
    private var failure: Throwable? = null
    /** Goes up when the file is emptied; readers from before that must stop. */
    private var edition = 0

    fun grewTo(bytes: Long) = synchronized(lock) { length = bytes; lock.notifyAll() }

    fun startOver() = synchronized(lock) { length = 0; edition++; lock.notifyAll() }

    fun finish() = synchronized(lock) { finished = true; lock.notifyAll() }

    fun fail(cause: Throwable) = synchronized(lock) {
        if (!finished && failure == null) failure = cause
        lock.notifyAll()
    }

    fun reader() = Reader()

    /**
     * Open it before the download starts: the file is renamed at the end, perhaps before a slow
     * reader gets going.
     */
    inner class Reader : Closeable {
        private val input = RandomAccessFile(file, "r")

        /**
         * Runs [read] on the whole file, waiting for bytes that haven't arrived, so not on the
         * main thread. Runs it again if the download starts over, and fails the way the download does.
         */
        suspend fun <T> all(read: suspend (InputStream) -> T): T {
            while (true) try {
                return read(stream())
            } catch (e: Throwable) {
                val causes = generateSequence(e) { it.cause }
                causes.firstNotNullOfOrNull { it as? StoppedException }?.let { throw it.why }
                if (causes.none { it is StartedOverException }) throw e
            }
        }

        override fun close() = input.close()

        fun stream(): InputStream = object : InputStream() {
            private val mine = synchronized(lock) { edition }
            private var at = 0L

            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val ready = synchronized(lock) {
                    while (true) {
                        if (edition != mine) throw StartedOverException()
                        failure?.let { throw StoppedException(it) }
                        if (length > at) break
                        if (finished) return -1
                        lock.wait()
                    }
                    length - at
                }
                input.seek(at)
                val n = input.read(b, off, minOf(len.toLong(), ready).toInt())
                synchronized(lock) { if (edition != mine) throw StartedOverException() }
                if (n < 0) throw IOException("${file.name} is shorter than what was written to it.")
                at += n
                return n
            }
        }
    }
}
