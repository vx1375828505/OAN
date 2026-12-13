package com.ai.assistance.quro.provider

import com.ai.assistance.quro.data.model.FallbackStrategy
import com.ai.assistance.quro.data.model.LLMError
import com.ai.assistance.quro.data.model.LLMMessage
import com.ai.assistance.quro.data.model.LLMModel
import com.ai.assistance.quro.provider.ModelErrorPolicy.Switch
import com.ai.assistance.quro.provider.gemini.GeminiProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-model-error-policy] Rate-limit waits, when a failed turn may switch, and Retry-After. */
class ModelErrorPolicyTest {

    // ── 429: same model first ────────────────────────────────────────────

    @Test
    fun `429 without Retry-After waits 2, 6, 15 seconds then stops waiting`() {
        assertEquals(2, ModelErrorPolicy.rateLimitDelaySec(0, null))
        assertEquals(6, ModelErrorPolicy.rateLimitDelaySec(1, null))
        assertEquals(15, ModelErrorPolicy.rateLimitDelaySec(2, null))
        assertNull(ModelErrorPolicy.rateLimitDelaySec(3, null))
    }

    @Test
    fun `Retry-After wins when it is reasonable`() {
        assertEquals(9, ModelErrorPolicy.rateLimitDelaySec(0, 9))
        assertEquals(60, ModelErrorPolicy.rateLimitDelaySec(1, 60))
        assertEquals("a zero still waits a moment", 1, ModelErrorPolicy.rateLimitDelaySec(0, 0))
    }

    @Test
    fun `a long Retry-After is not waited out on the same model`() {
        assertNull(ModelErrorPolicy.rateLimitDelaySec(0, 61))
        assertNull(ModelErrorPolicy.rateLimitDelaySec(0, 3600))
    }

    @Test
    fun `after the ladder a 429 still moves to another model`() {
        assertEquals(Switch.ANY_MODEL, ModelErrorPolicy.switchFor(LLMError.RateLimited(), FallbackStrategy.default))
    }

    // ── 401 / 403: never a different model under default ────────────────

    @Test
    fun `a rejected key only moves to the same model on another endpoint`() {
        for (status in listOf(401, 403, null)) {
            val e = LLMError.InvalidApiKey(httpStatus = status)
            assertEquals(Switch.SAME_MODEL_ONLY, ModelErrorPolicy.switchFor(e, FallbackStrategy.default))
        }
        assertTrue(ModelErrorPolicy.allows(Switch.SAME_MODEL_ONLY, "deepseek-v4", "deepseek-v4"))
        assertFalse(ModelErrorPolicy.allows(Switch.SAME_MODEL_ONLY, "deepseek-v4", "gpt-5"))
    }

    @Test
    fun `always still switches on a rejected key`() {
        assertEquals(Switch.ANY_MODEL, ModelErrorPolicy.switchFor(LLMError.InvalidApiKey(), FallbackStrategy.always))
    }

    @Test
    fun `the localized key message replaces the English text`() {
        val e = LLMError.InvalidApiKey(httpStatus = 403, userMessage = "密钥没有权限")
        assertEquals("密钥没有权限", e.message)
        assertEquals("Invalid API key", LLMError.InvalidApiKey().message)
    }

    // ── 400-type rejections stop; other 4xx keep falling back ────────────

    @Test
    fun `a rejected request does not switch models under default`() {
        for (code in listOf(400, 413, 415, 422)) {
            val structured = LLMError.ProviderError("[$code] bad field", httpStatus = code)
            assertEquals("HTTP $code", Switch.NONE, ModelErrorPolicy.switchFor(structured, FallbackStrategy.default))
            val prefixOnly = LLMError.ProviderError("[$code] bad field")
            assertEquals("HTTP $code from prefix", Switch.NONE, ModelErrorPolicy.switchFor(prefixOnly, FallbackStrategy.default))
        }
        assertEquals(
            Switch.ANY_MODEL,
            ModelErrorPolicy.switchFor(LLMError.ProviderError("[400] bad", httpStatus = 400), FallbackStrategy.always),
        )
    }

    @Test
    fun `quota, missing model and unknown provider errors keep falling back`() {
        for (code in listOf(402, 404, 410)) {
            val e = LLMError.ProviderError("[$code] x", httpStatus = code)
            assertEquals("HTTP $code", Switch.ANY_MODEL, ModelErrorPolicy.switchFor(e, FallbackStrategy.default))
        }
        assertEquals(
            Switch.ANY_MODEL,
            ModelErrorPolicy.switchFor(LLMError.ProviderError("insufficient balance"), FallbackStrategy.default),
        )
        assertEquals(
            "a 5xx is unchanged",
            Switch.ANY_MODEL,
            ModelErrorPolicy.switchFor(LLMError.TransientError("[503] down", httpStatus = 503), FallbackStrategy.default),
        )
    }

    @Test
    fun `local failures never switch under default`() {
        val errors = listOf(
            LLMError.NetworkError(java.io.IOException("unreachable")),
            LLMError.TransientError("no response (30s TTFB)"),
            LLMError.DecodingError(IllegalStateException("bad json")),
        )
        for (e in errors) assertEquals(e.javaClass.simpleName, Switch.NONE, ModelErrorPolicy.switchFor(e, FallbackStrategy.default))
        assertEquals(Switch.NONE, ModelErrorPolicy.switchFor(IllegalStateException("x"), FallbackStrategy.default))
    }

    // ── Retry-After parsing ───────────────────────────────────────────────

    @Test
    fun `Retry-After seconds and dates`() {
        assertEquals(7, RetryAfter.parseSeconds("7"))
        assertEquals(2, RetryAfter.parseSeconds(" 1.5 "))
        assertNull(RetryAfter.parseSeconds(null))
        assertNull(RetryAfter.parseSeconds(""))
        assertNull(RetryAfter.parseSeconds("-3"))
        assertNull(RetryAfter.parseSeconds("soon"))
        val now = java.time.ZonedDateTime.parse("Sun, 13 Dec 2026 07:00:00 GMT", java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli()
        assertEquals(30, RetryAfter.parseSeconds("Sun, 13 Dec 2026 07:00:30 GMT", now))
        assertEquals("a past date means now", 0, RetryAfter.parseSeconds("Sun, 13 Dec 2026 06:59:00 GMT", now))
    }

    // ── Providers keep the status and the header ──────────────────────────

    private fun geminiError(response: MockResponse): Throwable? {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(response)
            val provider = GeminiProvider(
                apiKey = "test-key",
                model = LLMModel.gemini25Flash,
                basePath = server.url("/").toString().trimEnd('/'),
            )
            return runBlocking {
                runCatching {
                    provider.sendMessage(listOf(LLMMessage(LLMMessage.Role.USER, "Hi")), null, 1024)
                }.exceptionOrNull()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `a 429 carries the service's Retry-After`() {
        val err = geminiError(
            MockResponse().setResponseCode(429).setHeader("Retry-After", "12")
                .setBody("""{"error":{"code":429,"message":"quota"}}"""),
        )
        assertTrue("expected RateLimited, got $err", err is LLMError.RateLimited)
        assertEquals(12, (err as LLMError.RateLimited).retryAfterSec)
    }

    @Test
    fun `a 403 carries its status`() {
        val err = geminiError(
            MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"message":"denied"}}"""),
        )
        assertTrue("expected InvalidApiKey, got $err", err is LLMError.InvalidApiKey)
        assertEquals(403, (err as LLMError.InvalidApiKey).httpStatus)
    }

    // ── The chat loop uses the policy ─────────────────────────────────────

    @Test
    fun `the chat loop and compaction both ask the policy`() {
        val vm = com.ai.assistance.quro.ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue(vm.contains("ModelErrorPolicy.rateLimitDelaySec(retryAttempt, it.retryAfterSec)"))
        assertTrue(vm.contains(".switchFor(actual, loopFallbackStrategy)"))
        assertTrue(vm.contains("ModelErrorPolicy.switchFor(actual, strategy)"))
        assertTrue(vm.contains("R.string.chat_error_auth_forbidden"))
    }
}
