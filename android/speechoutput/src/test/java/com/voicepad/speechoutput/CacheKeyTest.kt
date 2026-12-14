package com.voicepad.speechoutput

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacheKeyTest {
    @Test
    fun `cache key reproduces the existing apps' keys`() {
        // Golden values computed from the formula every app shipped:
        // SHA-256("2|engine|language|text") first 32 hex characters.
        assertEquals("01cd4b9a6dd939b9848c421810fe1e09", cacheKey("KITTEN_EN", "en", "Hello world"))
        assertEquals("c3f8d74395c49bfd3de68b82b5c0c2d9", cacheKey("MELO_ZH", "zh", "你好"))
        assertEquals("51f70d232f452156c99ccd9e5b570908", cacheKey("system", "yue", "早晨"))
        assertEquals("2bed2416067a76a492cfeda328920599", cacheKey("system", "en", "Good morning."))
    }

    @Test
    fun `cache key is 32 lowercase hex characters and keys on every component`() {
        val key = cacheKey("KITTEN_EN", "en", "Hello world")
        assertEquals(32, key.length)
        assertTrue(key.all { it in "0123456789abcdef" })
        assertNotEquals(key, cacheKey("KITTEN_EN", "en", "Hello world!"))
        assertNotEquals(key, cacheKey("KITTEN_EN", "zh", "Hello world"))
        assertNotEquals(key, cacheKey("MELO_ZH", "en", "Hello world"))
    }

    @Test
    fun `cache file is the key plus wav in the cache directory`() {
        val dir = File("/cache/tts")
        val file = cacheFile(dir, "KITTEN_EN", "en", "Hello world")
        assertEquals("01cd4b9a6dd939b9848c421810fe1e09.wav", file.name)
        assertEquals(dir, file.parentFile)
    }

    @Test
    fun `trim removes the oldest wav clips until the cache fits`() {
        val dir = Files.createTempDirectory("clip-cache-test").toFile()
        try {
            fun clip(name: String, bytes: Int, modified: Long): File =
                File(dir, name).apply {
                    writeBytes(ByteArray(bytes))
                    setLastModified(modified)
                }
            val oldest = clip("a.wav", 100, 1_000)
            val middle = clip("b.wav", 100, 2_000)
            val newest = clip("c.wav", 100, 3_000)
            val other = clip("notes.txt", 100, 500)

            trimCache(dir, maxBytes = 250)

            assertTrue(!oldest.exists())
            assertTrue(middle.exists())
            assertTrue(newest.exists())
            assertTrue(other.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
