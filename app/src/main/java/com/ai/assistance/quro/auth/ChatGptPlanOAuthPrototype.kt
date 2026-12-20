package com.ai.assistance.quro.auth

import android.content.Context
import android.net.Uri
import com.ai.assistance.quro.logging.AppLogger
import com.ai.assistance.quro.util.EncryptedPrefsFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ProxySelector
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Minimal, isolated prototype for OpenAI's official open-source
 * "Sign in with ChatGPT" (plan usage) flow on Android.
 *
 * Isolation guarantees:
 * - Stored in the existing Android encrypted `oauth_prefs` store (already
 *   excluded from cloud backup and device transfer) under a dedicated
 *   `siwc_plan_` key prefix.
 * - Does NOT touch existing API keys, custom model configs, or legacy
 *   `OpenAIOAuthManager` entries.
 * - Reuses `OAuthCallbackServer`, `OAuthTabLauncher` (system Custom Tab, no
 *   embedded WebView, no X browser), `OAuthForegroundGate`, and
 *   `OAuthLogRedaction`.
 * - Never silently falls back to pay-per-use API keys.
 */
object ChatGptPlanOAuthPrototype {
    private const val TAG = "ChatGptSiwcProto"
    private const val PREFS_NAME = "oauth_prefs"

    private const val KEY_HOST_ID = "siwc_plan_host_id"
    private const val KEY_ISSUED_CLIENT_ID = "siwc_plan_issued_client_id"
    private const val KEY_ACCESS_TOKEN = "siwc_plan_access_token"
    private const val KEY_REFRESH_TOKEN = "siwc_plan_refresh_token"
    private const val KEY_ID_TOKEN = "siwc_plan_id_token"
    private const val KEY_SCOPE = "siwc_plan_scope"
    private const val KEY_EXPIRE_AT = "siwc_plan_expire_at"
    private const val KEY_EMAIL = "siwc_plan_email"
    private const val KEY_PENDING_VERIFIER = "siwc_plan_pending_verifier"
    private const val KEY_PENDING_STATE = "siwc_plan_pending_state"
    private const val KEY_PENDING_REDIRECT = "siwc_plan_pending_redirect"
    private const val KEY_PENDING_SENT_CLIENT_ID = "siwc_plan_pending_sent_client_id"
    private const val KEY_PENDING_IS_INITIAL = "siwc_plan_pending_is_initial"

    @Volatile private var activeServer: OAuthCallbackServer? = null
    @Volatile private var activeCall: Call? = null

    private val baseHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .proxySelector(ProxySelector.getDefault())
            .build()
    }

    private val httpClient: OkHttpClient
        get() = com.ai.assistance.quro.network.NetworkHttp.client(
            com.ai.assistance.quro.network.NetworkHttp.DEFAULT_TAG,
            baseHttpClient,
        )

    enum class AuthState {
        SIGNED_OUT,
        AUTHORIZED_PLAN_READY,
        IDENTITY_ONLY_NO_PLAN_SCOPE,
    }

    data class StatusSnapshot(
        val state: AuthState,
        val email: String?,
        val maskedClientId: String?,
        val hasPlanScope: Boolean,
        val expireAtMs: Long,
        val hasHostId: Boolean,
    )

    sealed class SignInResult {
        data class Success(val snapshot: StatusSnapshot) : SignInResult()
        data class Cancelled(val reason: String = "已取消登录") : SignInResult()
        data class Failure(val message: String) : SignInResult()
    }

    sealed class TestRequestResult {
        data class Success(val text: String) : TestRequestResult()
        data class Failure(val message: String) : TestRequestResult()
    }

    private fun prefs(context: Context) =
        EncryptedPrefsFactory.safeCreate(context.applicationContext, PREFS_NAME)

    fun loadStatus(context: Context): StatusSnapshot {
        val p = prefs(context)
        val accessToken = p.getString(KEY_ACCESS_TOKEN, null)
        val scope = p.getString(KEY_SCOPE, null)
        val clientId = p.getString(KEY_ISSUED_CLIENT_ID, null)
        val email = p.getString(KEY_EMAIL, null)
        val expireAt = p.getLong(KEY_EXPIRE_AT, 0L)
        val hasHostId = !p.getString(KEY_HOST_ID, null).isNullOrBlank()
        val hasPlan = ChatGptSiwcProtocol.hasPlanUsageScope(scope)

        val state = when {
            accessToken.isNullOrBlank() -> AuthState.SIGNED_OUT
            hasPlan -> AuthState.AUTHORIZED_PLAN_READY
            else -> AuthState.IDENTITY_ONLY_NO_PLAN_SCOPE
        }
        return StatusSnapshot(
            state = state,
            email = email,
            maskedClientId = clientId?.let { ChatGptSiwcProtocol.maskCredential(it) },
            hasPlanScope = hasPlan,
            expireAtMs = expireAt,
            hasHostId = hasHostId,
        )
    }

    fun cancelActiveOperations() {
        activeServer?.stop()
        activeServer = null
        activeCall?.cancel()
        activeCall = null
        OAuthForegroundGate.end()
    }

    private fun getOrCreateHostId(context: Context): String {
        val p = prefs(context)
        val existing = p.getString(KEY_HOST_ID, null)
        if (ChatGptSiwcProtocol.isValidHostId(existing)) return existing!!
        val created = ChatGptSiwcProtocol.generateHostId()
        p.edit().putString(KEY_HOST_ID, created).apply()
        return created
    }

    suspend fun startSignIn(
        context: Context,
        forceNewRegistration: Boolean = false,
        onPhaseChange: (String) -> Unit = {},
    ): SignInResult {
        cancelActiveOperations()

        val p = prefs(context)
        val hostId = getOrCreateHostId(context)
        val savedClientId = if (forceNewRegistration) {
            null
        } else {
            p.getString(KEY_ISSUED_CLIENT_ID, null)?.takeIf { it.isNotBlank() }
        }
        val isInitial = savedClientId == null
        val sentClientId = savedClientId ?: ChatGptSiwcProtocol.DYNAMIC_CLIENT_ID
        val idTokenHint = if (isInitial) null else p.getString(KEY_ID_TOKEN, null)
        val loginHint = if (isInitial) null else p.getString(KEY_EMAIL, null)

        val port = ChatGptSiwcProtocol.DEFAULT_REDIRECT_PORT
        val redirectUri = ChatGptSiwcProtocol.buildRedirectUri(port)
        val verifier = ChatGptSiwcProtocol.generateRandomToken(32)
        val challenge = ChatGptSiwcProtocol.pkceChallenge(verifier)
        val state = ChatGptSiwcProtocol.generateRandomToken(24)
        val nonce = ChatGptSiwcProtocol.generateRandomToken(24)

        val authUrl = ChatGptSiwcProtocol.buildAuthorizationUrl(
            hostId = hostId,
            redirectUri = redirectUri,
            state = state,
            nonce = nonce,
            codeChallenge = challenge,
            issuedClientId = savedClientId,
            idTokenHint = idTokenHint,
            loginHint = loginHint,
        )

        p.edit()
            .putString(KEY_PENDING_VERIFIER, verifier)
            .putString(KEY_PENDING_STATE, state)
            .putString(KEY_PENDING_REDIRECT, redirectUri)
            .putString(KEY_PENDING_SENT_CLIENT_ID, sentClientId)
            .putBoolean(KEY_PENDING_IS_INITIAL, isInitial)
            .apply()

        AppLogger.info(
            TAG,
            "SIWC sign-in started (initial=$isInitial) url=${OAuthLogRedaction.url(authUrl)}",
        )
        OAuthForegroundGate.begin()
        onPhaseChange("正在打开系统浏览器进行官方授权…")

        return try {
            val callback = withContext(Dispatchers.IO) {
                awaitBrowserCallback(context, port, authUrl)
            }

            activeServer?.stop()
            activeServer = null

            val expectedState = p.getString(KEY_PENDING_STATE, null)
            val stateOk = ChatGptSiwcProtocol.validateCallbackState(expectedState, callback.state)
            AppLogger.info(
                TAG,
                "SIWC callback received: codeLen=${callback.code.length} stateMatch=$stateOk hasClientId=${!callback.clientId.isNullOrBlank()}",
            )
            if (!stateOk) {
                clearPending(context)
                return SignInResult.Failure("安全校验失败（回调状态不匹配），请重新登录")
            }

            val resolvedClientId = ChatGptSiwcProtocol.resolveClientIdForExchange(
                sentClientId = p.getString(KEY_PENDING_SENT_CLIENT_ID, sentClientId) ?: sentClientId,
                callbackClientId = callback.clientId,
                isInitialRegistration = p.getBoolean(KEY_PENDING_IS_INITIAL, isInitial),
            ).getOrElse { err ->
                clearPending(context)
                return SignInResult.Failure(err.message ?: "无法确定授权客户端编号")
            }

            onPhaseChange("正在返回应用并完成授权换票…")
            OAuthForegroundGate.awaitForeground(TAG)

            val pendingVerifier = p.getString(KEY_PENDING_VERIFIER, null).orEmpty()
            val pendingRedirect = p.getString(KEY_PENDING_REDIRECT, redirectUri) ?: redirectUri
            if (pendingVerifier.isBlank()) {
                clearPending(context)
                return SignInResult.Failure("缺少授权校验码，请重新登录")
            }

            val exchangeResult = withContext(Dispatchers.IO) {
                exchangeCodeForTokens(
                    clientId = resolvedClientId,
                    code = callback.code,
                    verifier = pendingVerifier,
                    redirectUri = pendingRedirect,
                )
            }
            clearPending(context)

            exchangeResult.fold(
                onSuccess = { tokenJson ->
                    saveTokens(context, resolvedClientId, tokenJson)
                    val snapshot = loadStatus(context)
                    if (snapshot.state == AuthState.AUTHORIZED_PLAN_READY) {
                        SignInResult.Success(snapshot)
                    } else {
                        SignInResult.Success(snapshot)
                    }
                },
                onFailure = { err ->
                    SignInResult.Failure(err.message ?: "授权换票失败")
                },
            )
        } catch (_: CancellationException) {
            clearPending(context)
            SignInResult.Cancelled()
        } catch (e: OAuthCallbackException) {
            clearPending(context)
            val errCode = e.callbackError.error
            if (errCode == "access_denied") {
                SignInResult.Cancelled("你已拒绝或取消本次授权")
            } else {
                SignInResult.Failure(e.message ?: "授权回调返回错误：$errCode")
            }
        } catch (t: Throwable) {
            clearPending(context)
            AppLogger.warning(TAG, "SIWC sign-in failed: ${t.javaClass.simpleName}: ${t.message}")
            SignInResult.Failure(t.message ?: "登录失败，请稍后重试")
        } finally {
            activeServer?.stop()
            activeServer = null
            OAuthForegroundGate.end()
        }
    }

    private data class BrowserCallbackData(
        val code: String,
        val state: String?,
        val clientId: String?,
    )

    private suspend fun awaitBrowserCallback(
        context: Context,
        port: Int,
        authUrl: String,
    ): BrowserCallbackData = suspendCancellableCoroutine { cont ->
        val server = OAuthCallbackServer(
            port = port,
            onError = { err ->
                if (cont.isActive) cont.resumeWithException(err.toException(context))
            },
            onCodeWithParams = { code, state, rawParams ->
                if (cont.isActive) {
                    cont.resume(
                        BrowserCallbackData(
                            code = code,
                            state = state,
                            clientId = rawParams["client_id"]?.takeIf { it.isNotBlank() },
                        ),
                    )
                }
            },
        ) { code, state ->
            if (cont.isActive) {
                cont.resume(BrowserCallbackData(code = code, state = state, clientId = null))
            }
        }
        server.onExternalCancel = {
            if (cont.isActive) cont.cancel(CancellationException("用户取消登录"))
        }
        activeServer = server
        server.start()

        cont.invokeOnCancellation {
            server.onExternalCancel = null
            server.stop()
            if (activeServer === server) activeServer = null
        }

        try {
            OAuthTabLauncher.launch(context, Uri.parse(authUrl))
        } catch (t: Throwable) {
            server.onExternalCancel = null
            server.stop()
            if (cont.isActive) cont.resumeWithException(t)
        }
    }

    private fun exchangeCodeForTokens(
        clientId: String,
        code: String,
        verifier: String,
        redirectUri: String,
    ): Result<JSONObject> {
        val formPairs = ChatGptSiwcProtocol.buildTokenExchangeForm(
            clientId = clientId,
            code = code,
            codeVerifier = verifier,
            redirectUri = redirectUri,
        )
        val formBuilder = FormBody.Builder()
        formPairs.forEach { (k, v) -> formBuilder.add(k, v) }

        val request = Request.Builder()
            .url(ChatGptSiwcProtocol.TOKEN_ENDPOINT)
            .header("Accept", "application/json")
            .post(formBuilder.build())
            .build()

        val call = httpClient.newCall(request)
        activeCall = call
        return try {
            call.execute().use { response ->
                val raw = response.body?.string().orEmpty()
                AppLogger.info(
                    TAG,
                    "SIWC token exchange status=${response.code} body=${OAuthLogRedaction.jsonBody(raw).take(300)}",
                )
                if (!response.isSuccessful) {
                    val errMsg = runCatching {
                        val obj = JSONObject(raw)
                        obj.optString("error_description")
                            .ifBlank { obj.optString("error") }
                    }.getOrNull().takeIf { !it.isNullOrBlank() } ?: "HTTP ${response.code}"
                    return Result.failure(IllegalStateException("换票失败：$errMsg"))
                }
                val json = JSONObject(raw)
                val accessToken = json.optString("access_token")
                if (accessToken.isBlank()) {
                    return Result.failure(IllegalStateException("换票响应缺少访问令牌"))
                }
                Result.success(json)
            }
        } catch (t: Throwable) {
            Result.failure(IllegalStateException("换票网络请求失败：${t.javaClass.simpleName}"))
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private fun saveTokens(context: Context, issuedClientId: String, json: JSONObject) {
        val accessToken = json.optString("access_token")
        val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
        val idToken = json.optString("id_token").takeIf { it.isNotBlank() }
        val scope = json.optString("scope").takeIf { it.isNotBlank() }
        val expiresIn = json.optLong("expires_in", 0L)
        val expireAt = if (expiresIn > 0L) System.currentTimeMillis() + expiresIn * 1000L else 0L
        val email = ChatGptSiwcProtocol.extractEmailFromIdToken(idToken)

        prefs(context).edit()
            .putString(KEY_ISSUED_CLIENT_ID, issuedClientId)
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .apply {
                if (refreshToken != null) putString(KEY_REFRESH_TOKEN, refreshToken)
                if (idToken != null) putString(KEY_ID_TOKEN, idToken)
                if (scope != null) putString(KEY_SCOPE, scope) else remove(KEY_SCOPE)
                putLong(KEY_EXPIRE_AT, expireAt)
                if (email != null) putString(KEY_EMAIL, email)
            }
            .apply()
    }

    private fun clearPending(context: Context) {
        prefs(context).edit()
            .remove(KEY_PENDING_VERIFIER)
            .remove(KEY_PENDING_STATE)
            .remove(KEY_PENDING_REDIRECT)
            .remove(KEY_PENDING_SENT_CLIENT_ID)
            .remove(KEY_PENDING_IS_INITIAL)
            .apply()
    }

    /**
     * Sends a single streaming Responses API test request using ONLY the
     * ChatGPT plan OAuth access token. Never reads or falls back to any API Key.
     */
    suspend fun sendTestRequest(
        context: Context,
        model: String,
        prompt: String,
        onDelta: (String) -> Unit,
    ): TestRequestResult = withContext(Dispatchers.IO) {
        val status = loadStatus(context)
        if (status.state != AuthState.AUTHORIZED_PLAN_READY) {
            return@withContext TestRequestResult.Failure(
                when (status.state) {
                    AuthState.IDENTITY_ONLY_NO_PLAN_SCOPE ->
                        "当前账号仅完成身份登录，未授予套餐用量权限，已拦截测试请求（不会改用按量密钥）。"
                    AuthState.SIGNED_OUT ->
                        "请先完成「用 ChatGPT 登录」并授予套餐用量权限。"
                    AuthState.AUTHORIZED_PLAN_READY -> ""
                },
            )
        }
        val accessToken = prefs(context).getString(KEY_ACCESS_TOKEN, null)
        if (accessToken.isNullOrBlank()) {
            return@withContext TestRequestResult.Failure("缺少授权访问令牌，请重新登录。")
        }

        val bodyStr = runCatching {
            ChatGptSiwcProtocol.buildResponsesTestRequestBody(model = model, prompt = prompt)
        }.getOrElse { err ->
            return@withContext TestRequestResult.Failure(err.message ?: "请求参数无效")
        }

        val request = Request.Builder()
            .url(ChatGptSiwcProtocol.RESPONSES_ENDPOINT)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "text/event-stream")
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val call = httpClient.newCall(request)
        activeCall = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errRaw = response.body?.string().orEmpty()
                    AppLogger.warning(
                        TAG,
                        "SIWC test request failed status=${response.code} body=${OAuthLogRedaction.jsonBody(errRaw).take(300)}",
                    )
                    val detail = runCatching {
                        val obj = JSONObject(errRaw)
                        obj.optJSONObject("error")?.optString("message")
                            ?.takeIf { it.isNotBlank() }
                            ?: obj.optString("message").takeIf { it.isNotBlank() }
                    }.getOrNull() ?: "HTTP ${response.code}"
                    return@withContext TestRequestResult.Failure(
                        "套餐测试请求被拒绝（$detail）。不会自动切换为按量计费密钥。",
                    )
                }

                val stream = response.body?.byteStream()
                    ?: return@withContext TestRequestResult.Failure("响应体为空")
                val acc = StringBuilder()
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        when (val step = ChatGptSiwcProtocol.parseResponsesSseLine(line!!, acc)) {
                            is ChatGptSiwcProtocol.SseStep.Delta -> onDelta(step.text)
                            is ChatGptSiwcProtocol.SseStep.Completed -> break
                            is ChatGptSiwcProtocol.SseStep.Failed -> {
                                return@withContext TestRequestResult.Failure(step.message)
                            }
                            ChatGptSiwcProtocol.SseStep.Ignore -> Unit
                        }
                    }
                }
                val finalText = acc.toString().trim()
                if (finalText.isEmpty()) {
                    TestRequestResult.Failure("请求已结束但未收到文本输出")
                } else {
                    TestRequestResult.Success(finalText)
                }
            }
        } catch (_: CancellationException) {
            TestRequestResult.Failure("测试请求已取消")
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "SIWC test request error: ${t.javaClass.simpleName}: ${t.message}")
            TestRequestResult.Failure("测试请求失败：${t.message ?: t.javaClass.simpleName}")
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    /**
     * Signs out cleanly: stops any active operation, attempts best-effort
     * server-side token revocation, and clears local tokens while keeping the
     * stable host id and issued client id per OpenAI guidance.
     */
    suspend fun signOut(context: Context): String {
        cancelActiveOperations()
        val p = prefs(context)
        val refreshToken = p.getString(KEY_REFRESH_TOKEN, null)
        val clientId = p.getString(KEY_ISSUED_CLIENT_ID, null)
        var revokeNote = "已清除本地授权凭据。"

        if (!refreshToken.isNullOrBlank() && !clientId.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val form = FormBody.Builder()
                        .add("client_id", clientId)
                        .add("token", refreshToken)
                        .build()
                    val req = Request.Builder()
                        .url(ChatGptSiwcProtocol.REVOKE_ENDPOINT)
                        .post(form)
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            revokeNote = "已通知服务端撤销会话并清除本地凭据。"
                        }
                    }
                }
            }
        }

        p.edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_ID_TOKEN)
            .remove(KEY_SCOPE)
            .remove(KEY_EXPIRE_AT)
            .apply()
        clearPending(context)
        return revokeNote
    }
}
