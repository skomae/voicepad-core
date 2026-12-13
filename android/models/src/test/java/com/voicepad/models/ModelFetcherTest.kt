package com.voicepad.models

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class ModelFetcherTest {
    @get:Rule val limit = org.junit.rules.Timeout.seconds(30)
    @get:Rule val tmp = TemporaryFolder()
    private val model = Random(1).nextBytes(3_000_000)
    private val other = Random(2).nextBytes(3_000_000)
    private val server = FileServer(model)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fetcher = ModelFetcher(scope, firstDelayMs = 5, readTimeoutMs = 2_000)
    private val dest by lazy { File(tmp.root, "models/model.bin") }
    private val part get() = File(dest.path + ".part")
    private fun source(of: ByteArray = model) = ModelSource(server.url, of.size.toLong(), FileCheck.hash(of.inputStream()))
    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    @After fun close() { scope.cancel(); server.close() }

    @Test fun `downloads, checks and tidies up`() = test {
        val seen = mutableListOf<Double>()
        val got = fetcher.fetch(source(), dest, "Model") { seen += it }
        assertTrue(got.whole.await())
        assertArrayEquals(model, dest.readBytes())
        assertEquals(listOf("model.bin", "model.bin.checked"), dest.parentFile!!.list()!!.sorted())
        assertEquals(1.0, seen.last(), 0.0)
        assertEquals(seen.sorted(), seen)
        assertTrue(FileCheck.isChecked(dest, source().sha256))
    }

    @Test fun `dropped connections continue where they stopped`() = test {
        server.cutAfter += listOf(1_000_000, 500_000)
        assertTrue(fetcher.fetch(source(), dest, "Model").whole.await())
        assertEquals(listOf("", "bytes=1000000-", "bytes=1500000-"), server.ranges.toList())
        assertArrayEquals(model, dest.readBytes())
    }

    @Test fun `cancelling pauses, and another run goes on from there`() = test {
        server.stallAfter = 1_000_000
        val job = launch(Dispatchers.Default) { fetcher.fetch(source(), dest, "Model") }
        while (part.length() < 1_000_000) delay(5)
        val started = System.nanoTime()
        job.cancelAndJoin()
        // On Android closing the connection wakes the read at once; here it lasts until its timeout.
        assertTrue(System.nanoTime() - started < 4_000_000_000)
        assertFalse(dest.exists())
        server.release()
        val later = ModelFetcher(scope)
        assertTrue(later.fetch(source(), dest, "Model").whole.await())
        assertEquals("bytes=1000000-", server.ranges.last())
        assertArrayEquals(model, dest.readBytes())
    }

    @Test fun `a stalled connection is given up and continued`() = test {
        server.stallAfter = 1_000_000
        val quick = ModelFetcher(scope, firstDelayMs = 5, readTimeoutMs = 200)
        val got = async(Dispatchers.Default) { quick.fetch(source(), dest, "Model") }
        while (server.ranges.size < 2) delay(5)
        server.release()
        assertTrue(got.await().whole.await())
        assertArrayEquals(model, dest.readBytes())
    }

    @Test fun `a server that can't continue starts over`() = test {
        server.honoursRange = false
        server.cutAfter += 1_000_000
        assertTrue(fetcher.fetch(source(), dest, "Model").whole.await())
        assertArrayEquals(model, dest.readBytes())
    }

    @Test fun `a file that changed on the server isn't glued to the old start`() = test {
        dest.parentFile!!.mkdirs()
        val plain = ModelSource(server.url)
        server.stallAfter = 1_000_000
        val job = launch(Dispatchers.Default) { fetcher.fetch(plain, dest, "Model") }
        while (part.length() < 1_000_000) delay(5)
        job.cancelAndJoin()
        server.release()
        server.content = other
        server.etag = "\"two\""
        assertTrue(fetcher.fetch(plain, dest, "Model").whole.await())
        assertArrayEquals(other, dest.readBytes())
    }

    @Test fun `what's left of another model isn't continued`() = test {
        dest.parentFile!!.mkdirs()
        part.writeBytes(other.copyOf(1_000_000))
        File(part.path + ".from").writeText("${source(other).sha256}\n")
        assertTrue(fetcher.fetch(source(), dest, "Model").whole.await())
        assertEquals(listOf(""), server.ranges.toList())
        assertArrayEquals(model, dest.readBytes())
    }

    @Test fun `continuing from the wrong place starts over`() = test {
        server.cutAfter += 1_000_000
        server.shift = 10
        assertTrue(fetcher.fetch(source(), dest, "Model").whole.await())
        assertArrayEquals(model, dest.readBytes())
    }

    @Test fun `closed just before the rename, nothing is downloaded again`() = test {
        dest.parentFile!!.mkdirs()
        for (known in listOf(true, false)) {
            val from = if (known) source() else ModelSource(server.url)
            part.writeBytes(model)
            File(part.path + ".from").writeText("${from.sha256 ?: from.url}\n\"one\"")
            assertTrue(fetcher.fetch(from, dest, "Model").whole.await())
            assertArrayEquals(model, dest.readBytes())
            FileCheck.discard(dest)
        }
        assertEquals(listOf("bytes=3000000-"), server.ranges.toList())
    }

    @Test fun `a damaged download is handed over, then found and deleted`() = test {
        server.content = model.copyOf().also { it[2_000_000] = (it[2_000_000] + 1).toByte() }
        val got = fetcher.fetch(source(), dest, "Model")
        assertFalse(got.whole.await())
        assertFalse(dest.exists())
        server.content = model
        assertTrue(fetcher.fetch(source(), dest, "Model").whole.await())
    }

    @Test fun `damage in the part an earlier run left is found`() = test {
        dest.parentFile!!.mkdirs()
        part.writeBytes(model.copyOf(1_000_000).also { it[5] = (it[5] + 1).toByte() })
        File(part.path + ".from").writeText("${source().sha256}\n\"one\"")
        assertFalse(fetcher.fetch(source(), dest, "Model").whole.await())
        assertFalse(dest.exists())
    }

    @Test fun `a missing file isn't tried again, a busy server is`() = test {
        server.statuses += listOf(503, 429)
        assertTrue(fetcher.fetch(source(), dest, "Model").whole.await())
        FileCheck.discard(dest)
        server.ranges.clear()
        server.statuses += 404
        val e = runCatching { fetcher.fetch(source(), dest, "Model") }.exceptionOrNull()
        assertEquals(404, (e as DownloadRefusedException).status)
        assertEquals(1, server.ranges.size)
    }

    @Test fun `gives up after enough failures without progress`() = test {
        server.statuses += List(9) { 500 }
        assertTrue(runCatching { fetcher.fetch(source(), dest, "Model") }.exceptionOrNull() is IOException)
        assertEquals(5, server.ranges.size)
    }

    @Test fun `a different size than published is refused`() = test {
        server.content = model.copyOf(2_000_000)
        assertTrue(runCatching { fetcher.fetch(source(), dest, "Model") }.exceptionOrNull() is DownloadRefusedException)
    }

    @Test fun `unpacks while downloading, through a drop and a fresh start`() = test {
        for (range in listOf(true, false)) {
            server.honoursRange = range
            server.cutAfter += 1_000_000
            var out = ByteArray(0)
            fetcher.fetchAndUnpack(source(), dest, "Model") { out = it.readBytes() }
            assertArrayEquals(model, out)
            assertEquals(emptyList<String>(), dest.parentFile!!.list()!!.toList())
        }
    }

    @Test fun `unpacking starts before the download ends`() = test {
        server.stallAfter = 1_000_000
        val got = AtomicInteger()
        val job = launch(Dispatchers.Default) {
            fetcher.fetchAndUnpack(source(), dest, "Model") { input ->
                val b = ByteArray(50_000)
                while (true) { val n = input.read(b); if (n < 0) break; got.addAndGet(n) }
            }
        }
        while (got.get() < 1_000_000) delay(5)
        server.release()
        job.join()
        assertEquals(model.size, got.get())
    }

    @Test fun `an unpacker that fails or stops early ends the download properly`() = test {
        val e = runCatching { fetcher.fetchAndUnpack(source(), dest, "Model") { error("bad archive") } }.exceptionOrNull()
        assertEquals("bad archive", e?.message)
        fetcher.fetchAndUnpack(source(), dest, "Model") { it.read() }
        assertFalse(dest.exists())
    }

    @Test fun `cancelling while unpacking waits for bytes doesn't hang`() = test {
        server.stallAfter = 1_000_000
        val job = launch(Dispatchers.Default) { fetcher.fetchAndUnpack(source(), dest, "Model") { it.readBytes() } }
        while (part.length() < 1_000_000) delay(5)
        job.cancelAndJoin()
        assertTrue(part.exists())
    }

    @Test fun `a damaged archive is reported and not kept`() = test {
        server.content = other
        val e = runCatching { fetcher.fetchAndUnpack(source(), dest, "Model") { it.readBytes() } }.exceptionOrNull()
        assertTrue(e is DamagedModelException)
        assertEquals(emptyList<String>(), dest.parentFile!!.list()!!.toList())
    }

    @Test fun `a token goes to its own site and not where that redirects`() = test {
        FileServer(byteArrayOf()).use { front ->
            front.redirectTo = server.url
            server.cutAfter += 1_000_000
            val got = fetcher.fetch(source().copy(url = front.url, token = "secret"), dest, "Model")
            assertTrue(got.whole.await())
            assertEquals(listOf("Bearer secret", "Bearer secret"), front.tokens.toList())
            assertEquals(listOf("", ""), server.tokens.toList())
            assertEquals(listOf("", "bytes=1000000-"), server.ranges.toList())
        }
        assertFalse("secret" in source().copy(token = "secret").toString())
    }

    @Test fun `redirects on the same site, but not forever`() = test {
        server.redirectTo = "/model.bin"
        assertTrue(runCatching { ModelFetcher(scope, attempts = 1).fetch(source().copy(token = "t"), dest, "Model") }.exceptionOrNull() is IOException)
        assertEquals(List(11) { "Bearer t" }, server.tokens.toList())
    }

    @Test fun `knows one site from another`() {
        fun same(a: String, b: String) = ModelFetcher.sameSite(java.net.URL(a), java.net.URL(b))
        assertTrue(same("https://huggingface.co/a", "https://HuggingFace.co:443/b"))
        assertFalse(same("https://huggingface.co/a", "http://huggingface.co/a"))
        assertFalse(same("https://huggingface.co/a", "https://cdn.huggingface.co/a"))
    }

    @Test fun `tiny files win no race against their own rename`() = test {
        server.content = byteArrayOf(1, 2, 3)
        repeat(200) {
            assertTrue(fetcher.fetch(source(server.content), dest, "Model").whole.await())
            FileCheck.discard(dest)
        }
    }

    @Test fun `reads the Content-Range header`() {
        assertEquals(100L to 200L, ModelFetcher.contentRange("bytes 100-199/200"))
        assertEquals(null, ModelFetcher.contentRange("bytes 100-199/*"))
        assertEquals(null, ModelFetcher.contentRange(null))
    }
}
