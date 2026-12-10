package com.openminis.app.provider

import com.ai.assistance.quro.data.model.LLMModel
import com.ai.assistance.quro.provider.PromptCacheLayout
import com.ai.assistance.quro.provider.anthropic.AnthropicProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-prompt-cache-split] 系统提示拆成「固定段（打缓存标记）+ 变动段（不打）」，
 * 变动段变了，固定段（人设、本书规矩）照样命中缓存。
 */
class PromptCacheSplitTest {

    private val stable = "You are 小助手.\n\n<book_rules>不许写现代词</book_rules>"
    private val prompt = stable + PromptCacheLayout.VOLATILE_HEADER + "- Current date: 2026-12-10\n\n<user_notes_on_tasks>x</user_notes_on_tasks>"

    @Test
    fun `split keeps rules in the stable part and notes in the volatile part`() {
        val (s, v) = PromptCacheLayout.split(prompt)
        assertEquals(stable, s)
        assertTrue(v!!.startsWith("Runtime context:"))
        assertTrue(v.contains("user_notes_on_tasks"))
        assertFalse(s.contains("Current date"))
    }

    @Test
    fun `no header means one block as before`() {
        val (s, v) = PromptCacheLayout.split("just one prompt")
        assertEquals("just one prompt", s)
        assertNull(v)
        assertNull(PromptCacheLayout.split(PromptCacheLayout.VOLATILE_HEADER + "x").second)
    }

    @Test
    fun `anthropic marks only the stable block for caching`() {
        val provider = AnthropicProvider(apiKey = "k", model = LLMModel.claudeHaiku45, basePath = "http://localhost:1")
        val arr = provider.resolveSystemPrompt(prompt)!!
        assertEquals(2, arr.length())
        assertEquals(stable, arr.getJSONObject(0).getString("text"))
        assertTrue(arr.getJSONObject(0).has("cache_control"))
        assertFalse(arr.getJSONObject(1).has("cache_control"))
        // 变动段变了，固定段一字不差
        val other = provider.resolveSystemPrompt(stable + PromptCacheLayout.VOLATILE_HEADER + "- Current date: 2026-12-11")!!
        assertEquals(arr.getJSONObject(0).toString(), other.getJSONObject(0).toString())
    }
}
