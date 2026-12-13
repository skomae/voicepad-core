package com.voicepad.models

import java.io.Closeable
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Serves one file over HTTP, as badly as a test asks. */
class FileServer(@Volatile var content: ByteArray) : Closeable {
    @Volatile var etag: String? = "\"one\""
    @Volatile var honoursRange = true
    /** Closes each connection after this many bytes of the body; one entry per request. */
    val cutAfter = CopyOnWriteArrayList<Int>()
    /** Answers these instead, one per request. */
    val statuses = CopyOnWriteArrayList<Int>()
    /** Added to where a continued download really starts. */
    @Volatile var shift = 0
    /** Stops sending after this many bytes, without closing, until [release]. */
    @Volatile var stallAfter: Int? = null
    private val gate = Object()
    /** The Range header of every request, "" when it had none. */
    val ranges = CopyOnWriteArrayList<String>()
    /** The same for the Authorization header. */
    val tokens = CopyOnWriteArrayList<String>()
    @Volatile var redirectTo: String? = null

    private val socket = ServerSocket(0)
    val url get() = "http://127.0.0.1:${socket.localPort}/model.bin"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) runCatching { socket.accept() }.onSuccess { s -> thread(isDaemon = true) { runCatching { s.use(::serve) } } }
        }
    }

    fun release() = synchronized(gate) { stallAfter = null; gate.notifyAll() }

    private fun serve(s: Socket) {
        val headers = generateSequence(s.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }
            .mapNotNull { line -> line.split(": ", limit = 2).takeIf { it.size == 2 } }.associate { it[0].lowercase() to it[1] }
        val out = s.getOutputStream()
        ranges += headers["range"].orEmpty()
        tokens += headers["authorization"].orEmpty()
        redirectTo?.let {
            out.write("HTTP/1.1 302 Found\r\nLocation: $it\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        if (statuses.isNotEmpty()) {
            out.write("HTTP/1.1 ${statuses.removeAt(0)} No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val body = content
        val same = headers["if-range"].let { it == null || it == etag }
        val from = headers["range"]?.takeIf { honoursRange && same }?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
        if (from != null && from >= body.size) {
            out.write("HTTP/1.1 416 No\r\nContent-Range: bytes */${body.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val start = if (from == null) 0 else from + shift
        val head = buildString {
            if (from == null) append("HTTP/1.1 200 OK\r\n")
            else append("HTTP/1.1 206 Partial\r\nContent-Range: bytes $start-${body.size - 1}/${body.size}\r\n")
            append("Content-Length: ${body.size - start}\r\n")
            etag?.let { append("ETag: $it\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray())
        val send = minOf(body.size - start, if (cutAfter.isEmpty()) Int.MAX_VALUE else cutAfter.removeAt(0))
        val first = minOf(send, stallAfter ?: send)
        out.write(body, start, first)
        out.flush()
        synchronized(gate) { while (stallAfter != null) gate.wait() }
        out.write(body, start + first, send - first)
        out.flush()
    }

    override fun close() { release(); socket.close() }
}
