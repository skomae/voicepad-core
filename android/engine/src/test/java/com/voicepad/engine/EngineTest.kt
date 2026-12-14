package com.voicepad.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    @Test
    fun splitsLanguageAndText() {
        assertEquals(Qwen3Asr.Reply("Can you move the meeting?", "en"), Qwen3Asr.parse("language English<asr_text>Can you move the meeting?"))
        assertEquals(Qwen3Asr.Reply("我明天下午三点要去医院。", "zh"), Qwen3Asr.parse("language Chinese<asr_text>我明天下午三点要去医院。"))
        assertEquals("yue", Qwen3Asr.parse("language Cantonese<asr_text>你好").language)
    }

    @Test
    fun silenceAndMixturesHaveNoLanguage() {
        assertEquals(Qwen3Asr.Reply("", null), Qwen3Asr.parse("language None<asr_text>"))
        assertEquals("", Qwen3Asr.parse("language None").text)
        assertNull(Qwen3Asr.parse("language Chinese,English<asr_text>我们用 Google Docs 吧").language)
    }

    @Test
    fun onlyTheTestedChipAndNpu() {
        assertTrue(Npu.allows("SM8850", 81))
        assertTrue(Npu.allows("SM8850-AC", 81))
        assertFalse(Npu.allows("SM8850", -1))
        assertFalse(Npu.allows("SM8850", 79))
        assertFalse(Npu.allows("SM8750", 81))
        assertFalse(Npu.allows("SM8250", 68))
        assertFalse(Npu.allows(null, 81))
    }

    /**
     * Without <uses-native-library android:name="libcdsprpc.so"> merged from this AAR's
     * manifest, Android's linker namespace hides the NPU driver and the probe returns -1.
     * Guard against the declaration being dropped again.
     */
    @Test
    fun manifestDeclaresTheNpuDriver() {
        val manifest = java.io.File("src/main/AndroidManifest.xml")
        assertTrue("missing ${manifest.path}", manifest.exists())
        val text = manifest.readText()
        assertTrue("manifest doesn't declare libcdsprpc.so", text.contains("libcdsprpc.so"))
        assertTrue("declaration must be optional for other phones", text.contains("android:required=\"false\""))
    }
}
