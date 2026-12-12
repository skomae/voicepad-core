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
}
