package com.ai.assistance.quro.auth

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.UUID

/**
 * Pure JVM protocol helpers for OpenAI's official open-source
 * "Sign in with ChatGPT" (plan usage) OAuth 2.0 + PKCE dynamic-registration flow.
 *
 * Reference:
 * - https://developers.openai.com/siwc/token-sharing-open-source/sign-in
 * - https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference
 *
 * Contains zero Android framework dependencies so every rule is unit-testable on JVM.
 * Existing custom-model and legacy Codex CLI flows remain completely untouched.
 */
object ChatGptSiwcProtocol {
    const val ISSUER = "https://auth.openai.com"
    const val JWKS_ENDPOINT = "https://auth.openai.com/.well-known/jwks.json"
    const val AUTHORIZE_ENDPOINT = "https://auth.openai.com/api/accounts/authorize"
    const val TOKEN_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/token"
    const val REVOKE_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/revoke"
    const val RESPONSES_ENDPOINT = "https://api.openai.com/v1/responses"
    const val RESOURCE = "https://api.openai.com/v1"

    const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val ID_TOKEN_CLOCK_SKEW_SECONDS = 60L

    /**
     * OpenAI SIWC requires loopback IP literal `127.0.0.1` (not `localhost`)
     * with path `/auth/callback`.
     */
    const val DEFAULT_REDIRECT_HOST = "127.0.0.1"
    const val DEFAULT_REDIRECT_PORT = 1455
    const val REDIRECT_PATH = "/auth/callback"
    const val AGENT_NAME_HINT = "Open Arc Office"

    private val random = SecureRandom()

    fun buildRedirectUri(port: Int = DEFAULT_REDIRECT_PORT): String =
        "http://$DEFAULT_REDIRECT_HOST:$port$REDIRECT_PATH"

    fun generateHostId(): String = "urn:uuid:${UUID.randomUUID()}"

    fun generateRandomToken(byteLength: Int = 32): String {
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun pkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun isValidHostId(hostId: String?): Boolean {
        if (hostId.isNullOrBlank()) return false
        return hostId.startsWith("urn:uuid:") ||
            hostId.startsWith("urn:ietf:params:oauth:jwk-thumbprint:") ||
            hostId.startsWith("did:key:")
    }

    /**
     * Builds the official SIWC authorization URL.
     *
     * - Initial dynamic registration: [issuedClientId] is null -> sends
     *   `client_id=dynamic_agent_client` and includes `agent_name_hint`.
     * - Returning sign-in: [issuedClientId] is non-blank -> reuses the issued
     *   client id, omits `agent_name_hint`, and optionally sends hints.
     */
    fun buildAuthorizationUrl(
        hostId: String,
        redirectUri: String,
        state: String,
        nonce: String,
        codeChallenge: String,
        issuedClientId: String? = null,
        agentNameHint: String = AGENT_NAME_HINT,
        idTokenHint: String? = null,
        loginHint: String? = null,
    ): String {
        require(isValidHostId(hostId)) { "Invalid ext_agent_host_id format" }
        require(redirectUri.startsWith("http://127.0.0.1:")) {
            "OpenAI SIWC requires http://127.0.0.1:<port>/auth/callback"
        }
        require(state.isNotBlank()) { "state must not be blank" }
        require(nonce.isNotBlank()) { "nonce must not be blank" }
        require(codeChallenge.isNotBlank()) { "code_challenge must not be blank" }

        val isInitial = issuedClientId.isNullOrBlank()
        val params = mutableListOf(
            "client_id" to if (isInitial) DYNAMIC_CLIENT_ID else issuedClientId!!,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to SCOPES,
            "resource" to RESOURCE,
            "state" to state,
            "nonce" to nonce,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "ext_agent_host_id" to hostId,
        )
        if (isInitial) {
            params.add("agent_name_hint" to agentNameHint)
        } else {
            if (!idTokenHint.isNullOrBlank()) params.add("id_token_hint" to idTokenHint)
            if (!loginHint.isNullOrBlank()) params.add("login_hint" to loginHint)
        }
        return AUTHORIZE_ENDPOINT + "?" + params.joinToString("&") { (k, v) ->
            "${encodeParam(k)}=${encodeParam(v)}"
        }
    }

    sealed class CallbackResult {
        data class Success(
            val code: String,
            val state: String?,
            val clientId: String?,
        ) : CallbackResult()

        data class Error(
            val error: String,
            val description: String?,
            val state: String?,
        ) : CallbackResult()

        data object Invalid : CallbackResult()
    }

    fun parseCallbackQuery(rawQuery: String?): CallbackResult {
        if (rawQuery.isNullOrBlank()) return CallbackResult.Invalid
        val map = linkedMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) decodeParam(pair.substring(0, idx)) else decodeParam(pair)
            val value = if (idx >= 0) decodeParam(pair.substring(idx + 1)) else ""
            map[key] = value
        }
        val error = map["error"]?.takeIf { it.isNotBlank() }
        if (error != null) {
            return CallbackResult.Error(
                error = error,
                description = map["error_description"]?.takeIf { it.isNotBlank() },
                state = map["state"]?.takeIf { it.isNotBlank() },
            )
        }
        val code = map["code"]?.takeIf { it.isNotBlank() } ?: return CallbackResult.Invalid
        return CallbackResult.Success(
            code = code,
            state = map["state"]?.takeIf { it.isNotBlank() },
            clientId = map["client_id"]?.takeIf { it.isNotBlank() },
        )
    }

    /** Constant-time state validation; never accepts null/blank or mismatched state. */
    fun validateCallbackState(expectedState: String?, actualState: String?): Boolean {
        if (expectedState.isNullOrBlank() || actualState.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            expectedState.toByteArray(Charsets.UTF_8),
            actualState.toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * Resolves the client_id to use for the token exchange step:
     * - Never allows exchanging with the literal `dynamic_agent_client`.
     * - On initial registration, requires the callback to return an issued client_id.
     * - On reauthorization, preserves [sentClientId] if callback omits it, and
     *   rejects unexpected replacement with a different client_id.
     */
    fun resolveClientIdForExchange(
        sentClientId: String,
        callbackClientId: String?,
        isInitialRegistration: Boolean,
    ): Result<String> {
        val cb = callbackClientId?.trim()?.takeIf { it.isNotEmpty() }
        return if (isInitialRegistration) {
            when {
                cb == null -> Result.failure(IllegalStateException("回调未返回动态签发的客户端编号"))
                cb == DYNAMIC_CLIENT_ID -> Result.failure(IllegalStateException("不能使用注册占位编号进行换票"))
                else -> Result.success(cb)
            }
        } else {
            when {
                sentClientId.isBlank() || sentClientId == DYNAMIC_CLIENT_ID ->
                    Result.failure(IllegalStateException("已保存的客户端编号无效"))
                cb != null && cb != sentClientId ->
                    Result.failure(IllegalStateException("回调返回的客户端编号与当前账号不一致"))
                else -> Result.success(sentClientId)
            }
        }
    }

    fun hasPlanUsageScope(scopeString: String?): Boolean {
        if (scopeString.isNullOrBlank()) return false
        return scopeString.split(Regex("\\s+")).any { it == PLAN_SCOPE }
    }

    fun buildTokenExchangeForm(
        clientId: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): List<Pair<String, String>> {
        require(clientId.isNotBlank() && clientId != DYNAMIC_CLIENT_ID) {
            "Token exchange requires an issued client_id"
        }
        return listOf(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "code" to code,
            "code_verifier" to codeVerifier,
            "redirect_uri" to redirectUri,
            "resource" to RESOURCE,
        )
    }

    fun buildRefreshTokenForm(
        clientId: String,
        refreshToken: String,
    ): List<Pair<String, String>> {
        require(clientId.isNotBlank() && clientId != DYNAMIC_CLIENT_ID) {
            "Token refresh requires an issued client_id"
        }
        require(refreshToken.isNotBlank()) {
            "Refresh token must not be blank"
        }
        return listOf(
            "grant_type" to "refresh_token",
            "client_id" to clientId,
            "refresh_token" to refreshToken,
            "resource" to RESOURCE,
        )
    }

    data class VerifiedIdentity(
        val subject: String,
        val email: String?,
        val issuer: String,
        val audience: List<String>,
        val expiresAtSeconds: Long,
    )

    /**
     * Verifies an OpenID Connect ID token against OpenAI's published JWKS JSON.
     * Enforces:
     * 1. Valid 3-part JWS format and supported algorithm (`RS256` or `ES256`, never `none`).
     * 2. Cryptographic signature verification against a matching JWK.
     * 3. `iss` matches [expectedIssuer] (`https://auth.openai.com`).
     * 4. `aud` contains [expectedClientId].
     * 5. `exp` is present and not expired (with [clockSkewSeconds] tolerance).
     * 6. If [requireNonce] is true (default for sign-in), `nonce` matches [expectedNonce] in constant time.
     * 7. `sub` is present and non-blank.
     */
    fun verifyIdToken(
        idToken: String?,
        jwksJson: String?,
        expectedClientId: String,
        expectedNonce: String?,
        requireNonce: Boolean = true,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
        expectedIssuer: String = ISSUER,
        clockSkewSeconds: Long = ID_TOKEN_CLOCK_SKEW_SECONDS,
    ): Result<VerifiedIdentity> {
        if (idToken.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("缺少身份令牌（id_token）"))
        }
        if (jwksJson.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("缺少公钥集合（JWKS）"))
        }
        if (expectedClientId.isBlank() || expectedClientId == DYNAMIC_CLIENT_ID) {
            return Result.failure(IllegalArgumentException("目标客户端编号无效"))
        }
        if (requireNonce && expectedNonce.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("缺少本地防重放校验值（nonce）"))
        }

        val parts = idToken.split(".")
        if (parts.size != 3 || parts.any { it.isBlank() }) {
            return Result.failure(IllegalArgumentException("身份令牌格式无效"))
        }

        val header = runCatching { JSONObject(decodeBase64UrlToString(parts[0])) }
            .getOrElse { return Result.failure(IllegalArgumentException("身份令牌头部解析失败")) }
        val alg = header.optString("alg")
        val kid = header.optString("kid").takeIf { it.isNotBlank() }

        val requiredKty = when (alg) {
            "RS256" -> "RSA"
            "ES256" -> "EC"
            else -> return Result.failure(IllegalArgumentException("不支持的身份令牌签名算法：$alg"))
        }

        val signingInput = "${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII)
        val rawSignature = runCatching { decodeBase64Url(parts[2]) }
            .getOrElse { return Result.failure(IllegalArgumentException("身份令牌签名编码无效")) }

        val jwkArray = runCatching { JSONObject(jwksJson).optJSONArray("keys") }
            .getOrNull()
            ?: return Result.failure(IllegalArgumentException("JWKS 缺少 keys 数组"))

        val candidates = mutableListOf<JSONObject>()
        for (i in 0 until jwkArray.length()) {
            val jwk = jwkArray.optJSONObject(i) ?: continue
            if (jwk.optString("kty") != requiredKty) continue
            val jwkUse = jwk.optString("use")
            if (jwkUse.isNotBlank() && jwkUse != "sig") continue
            val jwkKid = jwk.optString("kid").takeIf { it.isNotBlank() }
            if (kid != null && jwkKid != kid) continue
            candidates.add(jwk)
        }
        if (candidates.isEmpty()) {
            return Result.failure(IllegalStateException("未在 JWKS 中找到匹配的签名公钥"))
        }

        val verifiedSig = candidates.any { jwk ->
            runCatching { verifyJwsSignature(alg, jwk, signingInput, rawSignature) }
                .getOrDefault(false)
        }
        if (!verifiedSig) {
            return Result.failure(IllegalStateException("身份令牌签名校验未通过"))
        }

        val payload = runCatching { JSONObject(decodeBase64UrlToString(parts[1])) }
            .getOrElse { return Result.failure(IllegalArgumentException("身份令牌载荷解析失败")) }

        val iss = payload.optString("iss")
        if (iss != expectedIssuer) {
            return Result.failure(IllegalStateException("身份令牌签发方（issuer）不匹配"))
        }

        val audiences = parseAudience(payload)
        if (!audiences.contains(expectedClientId)) {
            return Result.failure(IllegalStateException("身份令牌受众（audience）与客户端编号不匹配"))
        }

        if (!payload.has("exp")) {
            return Result.failure(IllegalStateException("身份令牌缺少过期时间（exp）"))
        }
        val exp = payload.optLong("exp", -1L)
        if (exp <= 0L || exp + clockSkewSeconds <= nowEpochSeconds) {
            return Result.failure(IllegalStateException("身份令牌已过期"))
        }

        if (requireNonce) {
            val tokenNonce = payload.optString("nonce").takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalStateException("身份令牌缺少防重放值（nonce）"))
            val nonceMatch = MessageDigest.isEqual(
                expectedNonce!!.toByteArray(Charsets.UTF_8),
                tokenNonce.toByteArray(Charsets.UTF_8),
            )
            if (!nonceMatch) {
                return Result.failure(IllegalStateException("身份令牌防重放值（nonce）不匹配"))
            }
        }

        val sub = payload.optString("sub").takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("身份令牌缺少用户标识（sub）"))
        val email = payload.optString("email").takeIf { it.isNotBlank() }

        return Result.success(
            VerifiedIdentity(
                subject = sub,
                email = email,
                issuer = iss,
                audience = audiences,
                expiresAtSeconds = exp,
            ),
        )
    }

    enum class TokenState {
        MISSING,
        VALID,
        EXPIRED,
    }

    data class EvaluatedAuthStatus(
        val identityVerified: Boolean,
        val hasPlanScope: Boolean,
        val tokenState: TokenState,
        val canUsePlan: Boolean,
    )

    fun isAccessTokenExpired(
        expireAtMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = expireAtMs > 0L && nowMs >= expireAtMs

    /** Separates verified identity, granted plan scope, and access token expiry state. */
    fun evaluateAuthStatus(
        accessToken: String?,
        scope: String?,
        expireAtMs: Long,
        identityVerified: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): EvaluatedAuthStatus {
        val hasPlan = hasPlanUsageScope(scope)
        val tokenState = when {
            accessToken.isNullOrBlank() -> TokenState.MISSING
            isAccessTokenExpired(expireAtMs, nowMs) -> TokenState.EXPIRED
            else -> TokenState.VALID
        }
        return EvaluatedAuthStatus(
            identityVerified = identityVerified,
            hasPlanScope = hasPlan,
            tokenState = tokenState,
            canUsePlan = identityVerified && hasPlan && tokenState == TokenState.VALID,
        )
    }

    /**
     * Builds a single Responses API streaming request strictly obeying OpenAI's
     * preview limitations: `store: false`, `stream: true`, array `input`, and
     * NO unsupported parameters (`max_output_tokens`, `temperature`, `top_p`,
     * `previous_response_id`, explicit `system` role message).
     */
    fun buildResponsesTestRequestBody(model: String, prompt: String): String {
        val cleanModel = model.trim()
        val cleanPrompt = prompt.trim()
        require(cleanModel.isNotEmpty()) { "测试模型名不能为空" }
        require(cleanPrompt.isNotEmpty()) { "测试文本不能为空" }

        val contentItem = JSONObject()
            .put("type", "input_text")
            .put("text", cleanPrompt)
        val messageItem = JSONObject()
            .put("type", "message")
            .put("role", "user")
            .put("content", JSONArray().put(contentItem))
        return JSONObject()
            .put("model", cleanModel)
            .put("input", JSONArray().put(messageItem))
            .put("store", false)
            .put("stream", true)
            .toString()
    }

    sealed class SseStep {
        data class Delta(val text: String) : SseStep()
        data object Completed : SseStep()
        data class Failed(val message: String) : SseStep()
        data object Ignore : SseStep()
    }

    /**
     * Parses a single SSE line from OpenAI Responses API.
     * Only an explicit `response.completed` event yields [SseStep.Completed].
     * `[DONE]` alone is ignored so premature disconnects never count as success.
     */
    fun parseResponsesSseLine(line: String, accumulator: StringBuilder): SseStep {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return SseStep.Ignore
        val data = trimmed.removePrefix("data:").trim()
        if (data.isEmpty() || data == "[DONE]") return SseStep.Ignore

        val json = runCatching { JSONObject(data) }.getOrNull() ?: return SseStep.Ignore
        return when (json.optString("type")) {
            "response.output_text.delta" -> {
                val delta = json.optString("delta", "")
                if (delta.isNotEmpty()) {
                    accumulator.append(delta)
                    SseStep.Delta(delta)
                } else {
                    SseStep.Ignore
                }
            }
            "response.completed" -> SseStep.Completed
            "response.incomplete" -> {
                val reason = json.optJSONObject("response")
                    ?.optJSONObject("incomplete_details")
                    ?.optString("reason")
                    ?.takeIf { it.isNotBlank() }
                val msg = if (reason != null) {
                    "流式响应未完成（response.incomplete：$reason）"
                } else {
                    "流式响应未完成（response.incomplete）"
                }
                SseStep.Failed(msg)
            }
            "response.failed", "error" -> {
                val errObj = json.optJSONObject("error")
                    ?: json.optJSONObject("response")?.optJSONObject("error")
                val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: json.optString("message").takeIf { it.isNotBlank() }
                    ?: "流式响应失败"
                SseStep.Failed(msg)
            }
            else -> SseStep.Ignore
        }
    }

    /**
     * Finalizes a streaming Responses API call. Succeeds ONLY when an explicit
     * `response.completed` event was received with no failure event.
     */
    fun evaluateStreamOutcome(
        accumulator: CharSequence,
        sawCompleted: Boolean,
        failureMessage: String?,
    ): Result<String> {
        if (!failureMessage.isNullOrBlank()) {
            return Result.failure(IllegalStateException(failureMessage))
        }
        if (!sawCompleted) {
            return Result.failure(
                IllegalStateException("流式响应中途断开，未收到完成事件（response.completed）"),
            )
        }
        val finalText = accumulator.toString().trim()
        if (finalText.isEmpty()) {
            return Result.failure(IllegalStateException("请求已完成但未收到文本输出"))
        }
        return Result.success(finalText)
    }

    /** Safe display rendering: never exposes full tokens or secrets. */
    fun maskCredential(value: String?): String {
        if (value.isNullOrBlank()) return "无"
        if (value.length <= 10) return "已保存（已隐藏）"
        return "${value.take(6)}…${value.takeLast(4)}"
    }

    private fun verifyJwsSignature(
        alg: String,
        jwk: JSONObject,
        signingInput: ByteArray,
        rawSignature: ByteArray,
    ): Boolean {
        return when (alg) {
            "RS256" -> {
                val publicKey = buildRsaPublicKey(jwk)
                Signature.getInstance("SHA256withRSA").run {
                    initVerify(publicKey)
                    update(signingInput)
                    verify(rawSignature)
                }
            }
            "ES256" -> {
                if (jwk.optString("crv") != "P-256") return false
                val publicKey = buildEcP256PublicKey(jwk)
                val derSignature = joseEcdsaToDer(rawSignature)
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(publicKey)
                    update(signingInput)
                    verify(derSignature)
                }
            }
            else -> false
        }
    }

    private fun buildRsaPublicKey(jwk: JSONObject): PublicKey {
        val n = BigInteger(1, decodeBase64Url(jwk.getString("n")))
        val e = BigInteger(1, decodeBase64Url(jwk.getString("e")))
        return KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
    }

    private fun buildEcP256PublicKey(jwk: JSONObject): PublicKey {
        val x = BigInteger(1, decodeBase64Url(jwk.getString("x")))
        val y = BigInteger(1, decodeBase64Url(jwk.getString("y")))
        val params = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }
        val ecSpec = params.getParameterSpec(ECParameterSpec::class.java)
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), ecSpec))
    }

    /** Converts JOSE fixed-length raw R||S (64 bytes for ES256) to ASN.1 DER sequence. */
    private fun joseEcdsaToDer(raw: ByteArray): ByteArray {
        require(raw.size == 64) { "Invalid ES256 raw signature length: ${raw.size}" }
        val r = derEncodeInteger(raw.copyOfRange(0, 32))
        val s = derEncodeInteger(raw.copyOfRange(32, 64))
        val bodyLen = r.size + s.size
        val out = ByteArray(2 + bodyLen)
        out[0] = 0x30
        out[1] = bodyLen.toByte()
        System.arraycopy(r, 0, out, 2, r.size)
        System.arraycopy(s, 0, out, 2 + r.size, s.size)
        return out
    }

    private fun derEncodeInteger(unsignedBytes: ByteArray): ByteArray {
        var offset = 0
        while (offset < unsignedBytes.size - 1 && unsignedBytes[offset].toInt() == 0) {
            offset++
        }
        val needLeadingZero = (unsignedBytes[offset].toInt() and 0x80) != 0
        val valueLen = (unsignedBytes.size - offset) + if (needLeadingZero) 1 else 0
        val out = ByteArray(2 + valueLen)
        out[0] = 0x02
        out[1] = valueLen.toByte()
        val destOffset = if (needLeadingZero) 3 else 2
        System.arraycopy(unsignedBytes, offset, out, destOffset, unsignedBytes.size - offset)
        return out
    }

    private fun parseAudience(payload: JSONObject): List<String> {
        val raw = payload.opt("aud") ?: return emptyList()
        return when (raw) {
            is String -> listOf(raw).filter { it.isNotBlank() }
            is JSONArray -> buildList {
                for (i in 0 until raw.length()) {
                    val v = raw.optString(i)
                    if (v.isNotBlank()) add(v)
                }
            }
            else -> emptyList()
        }
    }

    private fun decodeBase64Url(input: String): ByteArray =
        Base64.getUrlDecoder().decode(input)

    private fun decodeBase64UrlToString(input: String): String =
        String(decodeBase64Url(input), Charsets.UTF_8)

    private fun encodeParam(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun decodeParam(value: String): String =
        URLDecoder.decode(value, "UTF-8")

    /** Extracts raw query string safely from a callback URI string. */
    fun rawQueryFromUrl(url: String): String? =
        runCatching { URI(url).rawQuery }.getOrNull()
}
