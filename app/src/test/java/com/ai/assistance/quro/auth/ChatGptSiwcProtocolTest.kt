package com.ai.assistance.quro.auth

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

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
    fun `verifyIdToken accepts valid RS256 and ES256 tokens and extracts verified identity`() {
        val now = 1_800_000_000L
        val rsaKeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val rsaJwks = buildRsaJwks("kid-rsa-1", rsaKeyPair.public as RSAPublicKey)
        val rsaToken = signRsaJwt(
            kid = "kid-rsa-1",
            privateKey = rsaKeyPair.private,
            payload = validClaims(now, "oaiapp_123", "nonce-abc", "user_rsa_1", "a@example.com"),
        )
        val rsaResult = ChatGptSiwcProtocol.verifyIdToken(
            idToken = rsaToken,
            jwksJson = rsaJwks,
            expectedClientId = "oaiapp_123",
            expectedNonce = "nonce-abc",
            nowEpochSeconds = now,
        )
        assertTrue(rsaResult.isSuccess)
        val rsaIdentity = rsaResult.getOrThrow()
        assertEquals("user_rsa_1", rsaIdentity.subject)
        assertEquals("a@example.com", rsaIdentity.email)

        val ecKeyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val ecJwks = buildEcJwks("kid-ec-1", ecKeyPair.public as ECPublicKey)
        val ecToken = signEcJwt(
            kid = "kid-ec-1",
            privateKey = ecKeyPair.private,
            payload = validClaims(now, "oaiapp_123", "nonce-ec", "user_ec_1", "b@example.com"),
        )
        val ecResult = ChatGptSiwcProtocol.verifyIdToken(
            idToken = ecToken,
            jwksJson = ecJwks,
            expectedClientId = "oaiapp_123",
            expectedNonce = "nonce-ec",
            nowEpochSeconds = now,
        )
        assertTrue(ecResult.isSuccess)
        assertEquals("user_ec_1", ecResult.getOrThrow().subject)
    }

    @Test
    fun `verifyIdToken rejects invalid signature issuer audience expiry nonce and alg none`() {
        val now = 1_800_000_000L
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val otherPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val jwks = buildRsaJwks("kid-1", keyPair.public as RSAPublicKey)

        // Wrong signature key
        val badSig = signRsaJwt(
            "kid-1",
            otherPair.private,
            validClaims(now, "oaiapp_123", "nonce-1", "sub-1", "a@example.com"),
        )
        assertTrue(
            ChatGptSiwcProtocol.verifyIdToken(badSig, jwks, "oaiapp_123", "nonce-1", nowEpochSeconds = now).isFailure,
        )

        // Wrong issuer
        val badIss = signRsaJwt(
            "kid-1",
            keyPair.private,
            validClaims(now, "oaiapp_123", "nonce-1", "sub-1", "a@example.com").put("iss", "https://evil.example"),
        )
        assertTrue(
            ChatGptSiwcProtocol.verifyIdToken(badIss, jwks, "oaiapp_123", "nonce-1", nowEpochSeconds = now).isFailure,
        )

        // Wrong audience
        val badAud = signRsaJwt(
            "kid-1",
            keyPair.private,
            validClaims(now, "oaiapp_other", "nonce-1", "sub-1", "a@example.com"),
        )
        assertTrue(
            ChatGptSiwcProtocol.verifyIdToken(badAud, jwks, "oaiapp_123", "nonce-1", nowEpochSeconds = now).isFailure,
        )

        // Expired
        val expired = signRsaJwt(
            "kid-1",
            keyPair.private,
            validClaims(now, "oaiapp_123", "nonce-1", "sub-1", "a@example.com").put("exp", now - 120),
        )
        assertTrue(
            ChatGptSiwcProtocol.verifyIdToken(expired, jwks, "oaiapp_123", "nonce-1", nowEpochSeconds = now).isFailure,
        )

        // Mismatched nonce
        val validForNonce = signRsaJwt(
            "kid-1",
            keyPair.private,
            validClaims(now, "oaiapp_123", "nonce-1", "sub-1", "a@example.com"),
        )
        assertTrue(
            ChatGptSiwcProtocol.verifyIdToken(validForNonce, jwks, "oaiapp_123", "nonce-2", nowEpochSeconds = now).isFailure,
        )

        // alg: none
        val enc = Base64.getUrlEncoder().withoutPadding()
        val noneToken = enc.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            enc.encodeToString(validClaims(now, "oaiapp_123", "nonce-1", "sub-1", "a@example.com").toString().toByteArray()) + "."
        assertTrue(
            ChatGptSiwcProtocol.verifyIdToken(noneToken, jwks, "oaiapp_123", "nonce-1", nowEpochSeconds = now).isFailure,
        )
    }

    @Test
    fun `evaluateAuthStatus separates identity scope and expired token`() {
        val now = 1_000_000L
        // Valid & plan ready
        val ready = ChatGptSiwcProtocol.evaluateAuthStatus(
            accessToken = "tok",
            scope = "openid chatgpt.tokens.use.direct",
            expireAtMs = now + 60_000L,
            identityVerified = true,
            nowMs = now,
        )
        assertTrue(ready.canUsePlan)
        assertEquals(ChatGptSiwcProtocol.TokenState.VALID, ready.tokenState)

        // Expired token must never allow plan usage
        val expired = ChatGptSiwcProtocol.evaluateAuthStatus(
            accessToken = "tok",
            scope = "openid chatgpt.tokens.use.direct",
            expireAtMs = now - 1L,
            identityVerified = true,
            nowMs = now,
        )
        assertFalse(expired.canUsePlan)
        assertTrue(expired.hasPlanScope)
        assertEquals(ChatGptSiwcProtocol.TokenState.EXPIRED, expired.tokenState)

        // Missing plan scope must never allow plan usage
        val noScope = ChatGptSiwcProtocol.evaluateAuthStatus(
            accessToken = "tok",
            scope = "openid profile email",
            expireAtMs = now + 60_000L,
            identityVerified = true,
            nowMs = now,
        )
        assertFalse(noScope.canUsePlan)
        assertFalse(noScope.hasPlanScope)
        assertTrue(noScope.identityVerified)

        // Unverified identity must never allow plan usage
        val unverified = ChatGptSiwcProtocol.evaluateAuthStatus(
            accessToken = "tok",
            scope = "openid chatgpt.tokens.use.direct",
            expireAtMs = now + 60_000L,
            identityVerified = false,
            nowMs = now,
        )
        assertFalse(unverified.canUsePlan)
    }

    @Test
    fun `buildRefreshTokenForm uses refresh_token grant without api key`() {
        val form = ChatGptSiwcProtocol.buildRefreshTokenForm("oaiapp_123", "rt_secret").toMap()
        assertEquals("refresh_token", form["grant_type"])
        assertEquals("oaiapp_123", form["client_id"])
        assertEquals("rt_secret", form["refresh_token"])
        assertFalse(form.containsKey("api_key"))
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
    fun `sse parser requires explicit response_completed and rejects incomplete or disconnect`() {
        val acc = StringBuilder()
        val s1 = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.output_text.delta","delta":"套餐"}""",
            acc,
        )
        val s2 = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.output_text.delta","delta":"测试成功"}""",
            acc,
        )
        val doneMarker = ChatGptSiwcProtocol.parseResponsesSseLine("data: [DONE]", acc)
        assertTrue(s1 is ChatGptSiwcProtocol.SseStep.Delta)
        assertTrue(s2 is ChatGptSiwcProtocol.SseStep.Delta)
        assertTrue(doneMarker is ChatGptSiwcProtocol.SseStep.Ignore)

        // Disconnect or [DONE] without response.completed must fail
        assertTrue(ChatGptSiwcProtocol.evaluateStreamOutcome(acc, sawCompleted = false, failureMessage = null).isFailure)

        // Explicit response.completed succeeds
        val s3 = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.completed"}""",
            acc,
        )
        assertTrue(s3 is ChatGptSiwcProtocol.SseStep.Completed)
        val ok = ChatGptSiwcProtocol.evaluateStreamOutcome(acc, sawCompleted = true, failureMessage = null)
        assertEquals("套餐测试成功", ok.getOrThrow())

        // response.incomplete is a failure
        val inc = ChatGptSiwcProtocol.parseResponsesSseLine(
            """data: {"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}""",
            StringBuilder(),
        )
        assertTrue(inc is ChatGptSiwcProtocol.SseStep.Failed)

        // response.failed is a failure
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

    private fun validClaims(
        now: Long,
        aud: String,
        nonce: String,
        sub: String,
        email: String,
    ): JSONObject = JSONObject()
        .put("iss", ChatGptSiwcProtocol.ISSUER)
        .put("aud", aud)
        .put("exp", now + 600)
        .put("iat", now)
        .put("nonce", nonce)
        .put("sub", sub)
        .put("email", email)

    private fun buildRsaJwks(kid: String, pub: RSAPublicKey): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val jwk = JSONObject()
            .put("kty", "RSA")
            .put("use", "sig")
            .put("kid", kid)
            .put("n", enc.encodeToString(unsignedBytes(pub.modulus)))
            .put("e", enc.encodeToString(unsignedBytes(pub.publicExponent)))
        return JSONObject().put("keys", JSONArray().put(jwk)).toString()
    }

    private fun buildEcJwks(kid: String, pub: ECPublicKey): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val jwk = JSONObject()
            .put("kty", "EC")
            .put("crv", "P-256")
            .put("use", "sig")
            .put("kid", kid)
            .put("x", enc.encodeToString(fixedLengthBytes(pub.w.affineX, 32)))
            .put("y", enc.encodeToString(fixedLengthBytes(pub.w.affineY, 32)))
        return JSONObject().put("keys", JSONArray().put(jwk)).toString()
    }

    private fun signRsaJwt(kid: String, privateKey: java.security.PrivateKey, payload: JSONObject): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = JSONObject().put("alg", "RS256").put("typ", "JWT").put("kid", kid)
        val input = "${enc.encodeToString(header.toString().toByteArray())}.${enc.encodeToString(payload.toString().toByteArray())}"
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(input.toByteArray(Charsets.US_ASCII))
            sign()
        }
        return "$input.${enc.encodeToString(sig)}"
    }

    private fun signEcJwt(kid: String, privateKey: java.security.PrivateKey, payload: JSONObject): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = JSONObject().put("alg", "ES256").put("typ", "JWT").put("kid", kid)
        val input = "${enc.encodeToString(header.toString().toByteArray())}.${enc.encodeToString(payload.toString().toByteArray())}"
        val derSig = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(input.toByteArray(Charsets.US_ASCII))
            sign()
        }
        val rawSig = derEcdsaToJose(derSig)
        return "$input.${enc.encodeToString(rawSig)}"
    }

    private fun derEcdsaToJose(der: ByteArray): ByteArray {
        var idx = 2
        require(der[idx].toInt() == 0x02)
        val rLen = der[idx + 1].toInt() and 0xFF
        val rBytes = der.copyOfRange(idx + 2, idx + 2 + rLen)
        idx += 2 + rLen
        require(der[idx].toInt() == 0x02)
        val sLen = der[idx + 1].toInt() and 0xFF
        val sBytes = der.copyOfRange(idx + 2, idx + 2 + sLen)
        val out = ByteArray(64)
        System.arraycopy(fixedLengthBytes(BigInteger(1, rBytes), 32), 0, out, 0, 32)
        System.arraycopy(fixedLengthBytes(BigInteger(1, sBytes), 32), 0, out, 32, 32)
        return out
    }

    private fun unsignedBytes(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        return if (bytes.size > 1 && bytes[0].toInt() == 0) bytes.copyOfRange(1, bytes.size) else bytes
    }

    private fun fixedLengthBytes(value: BigInteger, length: Int): ByteArray {
        val raw = unsignedBytes(value)
        if (raw.size == length) return raw
        val out = ByteArray(length)
        if (raw.size < length) {
            System.arraycopy(raw, 0, out, length - raw.size, raw.size)
        } else {
            System.arraycopy(raw, raw.size - length, out, 0, length)
        }
        return out
    }

    private fun parseRawQuery(rawQuery: String): Map<String, String> =
        rawQuery.split("&").associate { pair ->
            val (k, v) = pair.split("=", limit = 2)
            java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
        }
}
