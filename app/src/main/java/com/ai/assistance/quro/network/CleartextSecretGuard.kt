package com.ai.assistance.quro.network

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/**
 * [T-audit-cleartext] Refuses to send an API key over plain `http://` to a public host.
 *
 * Why here and not in `network_security_config.xml`: the platform config can only list
 * exact domains, not address ranges, so it cannot say "LAN yes, internet no". Turning
 * cleartext off globally would break LAN model servers (Ollama and friends) and plain-http
 * pages in the built-in browser. The real risk is narrower: a key (or OAuth token) leaving
 * the phone unencrypted over the internet, e.g. after an `http://` typo in a base URL.
 *
 * So this interceptor, added to the model-provider clients, fails such a request before it
 * is sent. Requests without credentials, `https://` requests, and any request to loopback /
 * private / link-local / Tailscale addresses or local-looking host names pass unchanged.
 * Pure string checks: no DNS lookup is made.
 */
object CleartextSecretGuard : Interceptor {

    private val SECRET_HEADERS = listOf("authorization", "x-api-key", "x-goog-api-key", "api-key")
    private val SECRET_QUERY = listOf("key", "api_key", "apikey", "access_token")
    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal", ".localhost", ".ts.net")

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps) {
            val carriesSecret = SECRET_HEADERS.any { !request.header(it).isNullOrBlank() } ||
                SECRET_QUERY.any { !url.queryParameter(it).isNullOrBlank() }
            if (carriesSecret && !isLocalHost(url.host)) {
                throw IOException(
                    "Refused to send an API key over unencrypted http:// to ${url.host}. " +
                        "Change the address to https://. LAN and localhost addresses are still allowed. " +
                        "为保护密钥，不允许用不加密的 http:// 把密钥发到公网地址 ${url.host}，请改成 https://；" +
                        "本机和局域网地址（如 192.168.x.x、localhost）不受影响。",
                )
            }
        }
        return chain.proceed(request)
    }

    /** Loopback, private, link-local, CGNAT/Tailscale ranges, and host names that cannot be public. */
    fun isLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().trimStart('[').trimEnd(']').lowercase().trimEnd('.')
        if (host.isEmpty()) return false
        if (host == "localhost") return true
        if (LOCAL_SUFFIXES.any { host.endsWith(it) }) return true
        if (host.contains(':')) return isLocalIpv6(host)
        val parts = host.split('.')
        val octets = parts.map { it.toIntOrNull() }
        if (parts.size == 4 && octets.all { it != null && it in 0..255 }) {
            val a = octets[0]!!
            val b = octets[1]!!
            return a == 127 || a == 10 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                (a == 100 && b in 64..127)
        }
        // A single-label name ("nas", "ollama") only resolves on the local network.
        return !host.contains('.')
    }

    private fun isLocalIpv6(host: String): Boolean {
        val h = host.substringBefore('%')
        if (h == "::1") return true
        val first = h.substringBefore(':').ifEmpty { "0" }
        val v = first.toIntOrNull(16) ?: return false
        return (v and 0xfe00) == 0xfc00 || (v and 0xffc0) == 0xfe80
    }
}
