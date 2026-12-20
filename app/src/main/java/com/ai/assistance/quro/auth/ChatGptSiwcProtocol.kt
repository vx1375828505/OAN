package com.ai.assistance.quro.auth

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Pure JVM protocol helpers for OpenAI's official open-source
 * "Sign in with ChatGPT" (plan usage) OAuth 2.0 + PKCE dynamic-registration flow.
 *
 * Reference:
 * - https://developers.openai.com/siwc/token-sharing-open-source
 * - https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations
 *
 * Contains zero Android framework dependencies so every rule is unit-testable on JVM.
 * Existing custom-model and legacy Codex CLI flows remain completely untouched.
 */
object ChatGptSiwcProtocol {
    const val AUTHORIZE_ENDPOINT = "https://auth.openai.com/api/accounts/authorize"
    const val TOKEN_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/token"
    const val REVOKE_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/revoke"
    const val RESPONSES_ENDPOINT = "https://api.openai.com/v1/responses"
    const val RESOURCE = "https://api.openai.com/v1"

    const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"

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

    /**
     * Extracts optional `email` claim from an unverified JWT payload strictly for
     * local display (signature verification requires JWKS and is flagged as a
     * prototype gap until added).
     */
    fun extractEmailFromIdToken(idToken: String?): String? {
        if (idToken.isNullOrBlank()) return null
        val parts = idToken.split(".")
        if (parts.size < 2) return null
        return runCatching {
            val payloadJson = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
            JSONObject(payloadJson).optString("email").takeIf { it.isNotBlank() }
        }.getOrNull()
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

    fun parseResponsesSseLine(line: String, accumulator: StringBuilder): SseStep {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return SseStep.Ignore
        val data = trimmed.removePrefix("data:").trim()
        if (data.isEmpty()) return SseStep.Ignore
        if (data == "[DONE]") return SseStep.Completed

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

    /** Safe display rendering: never exposes full tokens or secrets. */
    fun maskCredential(value: String?): String {
        if (value.isNullOrBlank()) return "无"
        if (value.length <= 10) return "已保存（已隐藏）"
        return "${value.take(6)}…${value.takeLast(4)}"
    }

    private fun encodeParam(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun decodeParam(value: String): String =
        URLDecoder.decode(value, "UTF-8")

    /** Extracts raw query string safely from a callback URI string. */
    fun rawQueryFromUrl(url: String): String? =
        runCatching { URI(url).rawQuery }.getOrNull()
}
