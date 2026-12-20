package com.ai.assistance.quro.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class ChatGptSiwcProtocolTest {

    @Test
    fun `initial authorization url uses dynamic client and agent_name_hint`() {
        val hostId = "urn:uuid:11111111-2222-4333-8444-555555555555"
        val redirectUri = ChatGptSiwcProtocol.buildRedirectUri(1455)
        val url = ChatGptSiwcProtocol.buildAuthorizationUrl(
            hostId = hostId,
            redirectUri = redirectUri,
            state = "state-123",
            nonce = "nonce-456",
            codeChallenge = "challenge-789",
            issuedClientId = null,
        )

        val uri = URI(url)
        assertEquals("https", uri.scheme)
        assertEquals("auth.openai.com", uri.host)
        assertEquals("/api/accounts/authorize", uri.path)

        val params = parseRawQuery(uri.rawQuery)
        assertEquals("dynamic_agent_client", params["client_id"])
        assertEquals(hostId, params["ext_agent_host_id"])
        assertEquals(ChatGptSiwcProtocol.AGENT_NAME_HINT, params["agent_name_hint"])
        assertEquals("http://127.0.0.1:1455/auth/callback", params["redirect_uri"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals("https://api.openai.com/v1", params["resource"])
        assertTrue(ChatGptSiwcProtocol.hasPlanUsageScope(params["scope"]))
        assertNull(params["id_token_hint"])
    }

    @Test
    fun `reauthorization url reuses issued client and omits agent_name_hint`() {
        val url = ChatGptSiwcProtocol.buildAuthorizationUrl(
            hostId = "urn:uuid:11111111-2222-4333-8444-555555555555",
            redirectUri = "http://127.0.0.1:1455/auth/callback",
            state = "state-123",
            nonce = "nonce-456",
            codeChallenge = "challenge-789",
            issuedClientId = "oaiapp_abc123",
            idTokenHint = "eyJhbGciOiJub25lIn0.e30.",
            loginHint = "author@example.com",
        )

        val params = parseRawQuery(URI(url).rawQuery)
        assertEquals("oaiapp_abc123", params["client_id"])
        assertNull(params["agent_name_hint"])
        assertEquals("eyJhbGciOiJub25lIn0.e30.", params["id_token_hint"])
        assertEquals("author@example.com", params["login_hint"])
    }

    @Test
    fun `pkce challenge matches RFC 7636 S256 vector`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expected = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expected, ChatGptSiwcProtocol.pkceChallenge(verifier))
    }

    @Test
    fun `callback query parses success and error paths`() {
        val ok = ChatGptSiwcProtocol.parseCallbackQuery(
            "code=abc123&state=xyz&client_id=oaiapp_999",
        )
        assertTrue(ok is ChatGptSiwcProtocol.CallbackResult.Success)
        ok as ChatGptSiwcProtocol.CallbackResult.Success
        assertEquals("abc123", ok.code)
        assertEquals("xyz", ok.state)
        assertEquals("oaiapp_999", ok.clientId)

        val err = ChatGptSiwcProtocol.parseCallbackQuery(
            "error=access_denied&error_description=user%20declined&state=xyz",
        )
        assertTrue(err is ChatGptSiwcProtocol.CallbackResult.Error)
        err as ChatGptSiwcProtocol.CallbackResult.Error
        assertEquals("access_denied", err.error)
        assertEquals("user declined", err.description)
        assertEquals("xyz", err.state)

        assertTrue(
            ChatGptSiwcProtocol.parseCallbackQuery("state=only")
                is ChatGptSiwcProtocol.CallbackResult.Invalid,
        )
    }

    @Test
    fun `state validation rejects mismatch and empty`() {
        assertTrue(ChatGptSiwcProtocol.validateCallbackState("abc", "abc"))
        assertFalse(ChatGptSiwcProtocol.validateCallbackState("abc", "abd"))
        assertFalse(ChatGptSiwcProtocol.validateCallbackState("abc", null))
        assertFalse(ChatGptSiwcProtocol.validateCallbackState("", ""))
    }

    @Test
    fun `resolveClientIdForExchange enforces dynamic registration rules`() {
        assertTrue(
            ChatGptSiwcProtocol.resolveClientIdForExchange(
                sentClientId = "dynamic_agent_client",
                callbackClientId = null,
                isInitialRegistration = true,
            ).isFailure,
        )
        assertTrue(
            ChatGptSiwcProtocol.resolveClientIdForExchange(
                sentClientId = "dynamic_agent_client",
                callbackClientId = "dynamic_agent_client",
                isInitialRegistration = true,
            ).isFailure,
        )
        assertEquals(
            "oaiapp_issued_1",
            ChatGptSiwcProtocol.resolveClientIdForExchange(
                sentClientId = "dynamic_agent_client",
                callbackClientId = "oaiapp_issued_1",
                isInitialRegistration = true,
            ).getOrThrow(),
        )
        assertEquals(
            "oaiapp_saved",
            ChatGptSiwcProtocol.resolveClientIdForExchange(
                sentClientId = "oaiapp_saved",
                callbackClientId = null,
                isInitialRegistration = false,
            ).getOrThrow(),
        )
        assertTrue(
            ChatGptSiwcProtocol.resolveClientIdForExchange(
                sentClientId = "oaiapp_saved",
                callbackClientId = "oaiapp_other",
                isInitialRegistration = false,
            ).isFailure,
        )
    }

    @Test
    fun `plan usage scope check distinguishes identity only from plan usage`() {
        assertTrue(
            ChatGptSiwcProtocol.hasPlanUsageScope(
                "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
            ),
        )
        assertFalse(ChatGptSiwcProtocol.hasPlanUsageScope("openid profile email"))
        assertFalse(ChatGptSiwcProtocol.hasPlanUsageScope(null))
    }

    @Test
    fun `responses test request obeys preview limitations`() {
        val body = ChatGptSiwcProtocol.buildResponsesTestRequestBody(
            model = "gpt-5",
            prompt = "测试消息",
        )
        val json = JSONObject(body)
        assertEquals("gpt-5", json.getString("model"))
        assertFalse(json.getBoolean("store"))
        assertTrue(json.getBoolean("stream"))
        assertEquals(1, json.getJSONArray("input").length())

        val forbidden = listOf(
            "background",
            "conversation",
            "max_output_tokens",
            "max_tool_calls",
            "metadata",
            "moderation",
            "multi_agent",
            "prompt",
            "prompt_cache_retention",
            "safety_identifier",
            "temperature",
            "top_logprobs",
            "top_p",
            "truncation",
            "user",
            "previous_response_id",
        )
        forbidden.forEach { key ->
            assertFalse("Forbidden field present: $key", json.has(key))
        }
    }

    @Test
    fun `sse parser accumulates deltas completes and reports errors`() {
        val acc = StringBuilder()
        val s1 = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.output_text.delta","delta":"套餐"}""",
            acc,
        )
        val s2 = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.output_text.delta","delta":"测试成功"}""",
            acc,
        )
        val s3 = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.completed"}""",
            acc,
        )
        assertTrue(s1 is ChatGptSiwcProtocol.SseStep.Delta)
        assertTrue(s2 is ChatGptSiwcProtocol.SseStep.Delta)
        assertTrue(s3 is ChatGptSiwcProtocol.SseStep.Completed)
        assertEquals("套餐测试成功", acc.toString())

        val err = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.failed","response":{"error":{"message":"无套餐资格"}}}""",
            StringBuilder(),
        )
        assertTrue(err is ChatGptSiwcProtocol.SseStep.Failed)
        assertEquals("无套餐资格", (err as ChatGptSiwcProtocol.SseStep.Failed).message)
    }

    @Test
    fun `maskCredential never leaks full secret`() {
        val raw = "sk-secret-value-1234567890"
        val masked = ChatGptSiwcProtocol.maskCredential(raw)
        assertFalse(masked.contains("secret-value"))
        assertTrue(masked.startsWith("sk-sec"))
        assertTrue(masked.endsWith("7890"))
    }

    private fun parseRawQuery(rawQuery: String): Map<String, String> =
        rawQuery.split("&").associate { pair ->
            val (k, v) = pair.split("=", limit = 2)
            java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
        }
}
