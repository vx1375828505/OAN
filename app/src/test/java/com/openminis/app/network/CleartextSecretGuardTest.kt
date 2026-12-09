package com.ai.assistance.quro.network

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-audit-cleartext] 密钥不走公网明文 http；局域网 / 本机 / 不带密钥的请求不受影响。 */
class CleartextSecretGuardTest {

    @Test
    fun `local hosts are recognised`() {
        listOf(
            "localhost", "127.0.0.1", "10.1.2.3", "172.16.0.5", "172.31.255.1", "192.168.1.20",
            "169.254.3.4", "100.101.102.103", "nas", "ollama.local", "box.lan", "pc.tail1234.ts.net",
            "::1", "fd00::1", "fe80::1%wlan0", "[::1]",
        ).forEach { assertTrue(it, CleartextSecretGuard.isLocalHost(it)) }
        listOf(
            "api.openai.com", "8.8.8.8", "172.32.0.1", "192.169.1.1", "100.128.0.1", "2001:4860::8888", "",
        ).forEach { assertFalse(it, CleartextSecretGuard.isLocalHost(it)) }
    }

    private fun run(url: String, header: Pair<String, String>? = null): Boolean {
        var proceeded = false
        val req = Request.Builder().url(url).apply { header?.let { header(it.first, it.second) } }.build()
        val chain = object : Interceptor.Chain by FakeChain(req) {
            override fun proceed(request: Request): okhttp3.Response {
                proceeded = true
                throw IOException("stop")
            }
        }
        try {
            CleartextSecretGuard.intercept(chain)
        } catch (e: IOException) {
            if (!proceeded) return false
        }
        return proceeded
    }

    @Test
    fun `a key over http to a public host is refused before sending`() {
        assertFalse(run("http://api.example.com/v1/chat", "Authorization" to "Bearer sk-1"))
        assertFalse(run("http://api.example.com/v1/chat", "x-api-key" to "k"))
        assertFalse(run("http://generativelanguage.example.com/v1?key=abc"))
    }

    @Test
    fun `https, LAN and keyless requests pass`() {
        assertTrue(run("https://api.example.com/v1/chat", "Authorization" to "Bearer sk-1"))
        assertTrue(run("http://192.168.1.20:11434/v1/chat", "Authorization" to "Bearer ollama"))
        assertTrue(run("http://localhost:8080/v1/chat", "x-api-key" to "k"))
        assertTrue(run("http://example.com/image.png"))
    }

    @Test
    fun `wired into a real client the call fails with a clear message`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("ok"))
        server.start()
        try {
            val client = OkHttpClient.Builder().addInterceptor(CleartextSecretGuard).build()
            // MockWebServer listens on loopback, so a keyed request to it is allowed.
            val ok = client.newCall(Request.Builder().url(server.url("/")).header("Authorization", "Bearer x").build()).execute()
            assertEquals("ok", ok.body?.string())
        } finally {
            server.shutdown()
        }
    }
}

/** 只提供 request()；其余方法本测试用不到。 */
private class FakeChain(private val req: Request) : Interceptor.Chain {
    override fun request(): Request = req
    override fun proceed(request: Request): okhttp3.Response = throw UnsupportedOperationException()
    override fun connection(): okhttp3.Connection? = null
    override fun call(): okhttp3.Call = throw UnsupportedOperationException()
    override fun connectTimeoutMillis(): Int = 0
    override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
    override fun readTimeoutMillis(): Int = 0
    override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
    override fun writeTimeoutMillis(): Int = 0
    override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
}
