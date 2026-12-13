package com.voicepad.models

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BlindLoadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val blind = BlindLoad(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    private lateinit var model: ModelFile
    private val mark get() = File(model.file.path + ".unchecked")
    private val unexpected: suspend (DamagedModelException) -> Unit = { fail("not damaged") }

    @Before fun write() {
        val file = File(tmp.root, "model.gguf").apply { writeText("good") }
        model = ModelFile(file, FileCheck.hash("good".byteInputStream()))
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(5_000) { block() } }

    @Test fun `loads first, checks after, and only once`() = test {
        assertEquals("model", blind.load(listOf(model), unexpected) {
            assertTrue(mark.exists())
            assertFalse(FileCheck.isChecked(model.file, model.sha256))
            "model"
        })
        while (mark.exists()) delay(5)
        assertTrue(FileCheck.isChecked(model.file, model.sha256))
        blind.load(listOf(model), unexpected) { assertFalse(mark.exists()) }
    }

    @Test fun `tells the app about a damaged file it's already using`() = test {
        model.file.writeText("baad")
        val told = CompletableDeferred<DamagedModelException>()
        assertEquals("model", blind.load(listOf(model), { told.complete(it) }) { "model" })
        assertEquals(listOf(model.file), told.await().files)
        assertFalse(model.file.exists() || mark.exists())
    }

    @Test fun `a load that fails on a damaged file says so`() = test {
        model.file.writeText("baad")
        val e = runCatching { blind.load(listOf(model), unexpected) { error("can't read") } }.exceptionOrNull()
        assertTrue(e is DamagedModelException)
        assertEquals("can't read", e!!.suppressed.single().message)
    }

    @Test fun `a load that fails on a whole file keeps its own error`() = test {
        val e = runCatching { blind.load(listOf(model), unexpected) { error("no memory") } }.exceptionOrNull()
        assertEquals("no memory", e?.message)
        assertTrue(model.file.exists() && FileCheck.isChecked(model.file, model.sha256))
        assertFalse(mark.exists())
    }

    @Test fun `after the app closed during a blind load, checks first`() = test {
        model.file.writeText("baad")
        mark.writeText("")
        assertTrue(blind.closedUnchecked(listOf(model)))
        val e = runCatching { blind.load(listOf(model), unexpected) { fail("loaded") } }.exceptionOrNull()
        assertTrue(e is DamagedModelException)
        assertFalse(blind.closedUnchecked(listOf(model)))
    }

    @Test fun `a replaced file is checked again`() = test {
        assertTrue(FileCheck.check(model.file, model.sha256))
        model.file.writeText("other")
        assertFalse(FileCheck.isChecked(model.file, model.sha256))
        assertFalse(FileCheck.check(model.file, model.sha256))
    }

    @Test fun `without a published hash a file is only noted`() = test {
        val unknown = ModelFile(model.file)
        blind.load(listOf(unknown), unexpected) {}
        while (mark.exists()) delay(5)
        assertTrue(FileCheck.isChecked(model.file, null))
        assertFalse(FileCheck.isChecked(model.file, "00"))
    }
}
