package com.ai.assistance.quro.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deep redaction: a credential must be masked whatever JSON shape it
 * arrived in, only a full valid `$$NAME` reference passes through, and
 * credentials embedded in a url/command/args/note are masked without
 * hiding the non-secret remainder. All secrets here are fictional.
 */
class ConfigValueRedactionTest {

    private fun obj(vararg pairs: Pair<String, ConfigValue>): ConfigValue.Obj =
        ConfigValue.Obj(linkedMapOf(*pairs))

    private fun s(v: String) = ConfigValue.Str(v)

    private fun maskedJson(v: ConfigValue): String = v.redactingSecrets().jsonString()

    @Test
    fun `credential values are masked at any shape and depth`() {
        val payload = obj(
            "apiKey" to ConfigValue.Arr(listOf(s("fictional-array-secret"))),
            "nested" to obj(
                "oauthToken" to obj("value" to s("fictional-object-secret")),
                "deep" to ConfigValue.Arr(
                    listOf(obj("password" to ConfigValue.Int(123456))),
                ),
            ),
            "authKey" to ConfigValue.Bool(true),
            "manualOAuthToken" to ConfigValue.Double(42.5),
            "label" to s("visible"),
        )
        val masked = maskedJson(payload)
        assertFalse(masked, masked.contains("fictional-array-secret"))
        assertFalse(masked, masked.contains("fictional-object-secret"))
        assertFalse(masked, masked.contains("123456"))
        assertFalse(masked, masked.contains("42.5"))
        assertTrue(masked, masked.contains("visible"))
        assertTrue(masked, masked.contains("hidden"))
    }

    @Test
    fun `headers and env are masked at any shape`() {
        val payload = obj(
            "headers" to ConfigValue.Arr(
                listOf(
                    s("Authorization: Bearer fictional-header-secret"),
                    obj("name" to s("X-Key"), "value" to s("fictional-nested-secret")),
                    s("\$\$API_TOKEN"),
                ),
            ),
            "env" to obj(
                "TOKEN" to obj("nested" to s("fictional-env-secret")),
                "COUNT" to ConfigValue.Int(777),
                "REF" to s("\$\$MY_TOKEN"),
                "EMPTY" to s(""),
            ),
            "headersScalar" to s("not-a-container"),
        )
        val masked = maskedJson(payload)
        assertFalse(masked, masked.contains("fictional-header-secret"))
        assertFalse(masked, masked.contains("fictional-nested-secret"))
        assertFalse(masked, masked.contains("fictional-env-secret"))
        assertFalse(masked, masked.contains("777"))
        assertTrue(masked, masked.contains("\$\$API_TOKEN"))
        assertTrue(masked, masked.contains("\$\$MY_TOKEN"))

        val bare = obj("headers" to s("Bearer fictional-bare-secret"))
        assertFalse(maskedJson(bare), maskedJson(bare).contains("fictional-bare-secret"))
        val numeric = obj("env" to ConfigValue.Int(31337))
        assertFalse(maskedJson(numeric), maskedJson(numeric).contains("31337"))
    }

    @Test
    fun `only a full valid env reference passes unmasked`() {
        assertTrue(ConfigValue.isEnvReference("\$\$OPENAI_KEY"))
        assertTrue(ConfigValue.isEnvReference("\$\$_private1"))
        assertFalse(ConfigValue.isEnvReference("\$\$not-a-valid-ref!"))
        assertFalse(ConfigValue.isEnvReference("\$\$"))
        assertFalse(ConfigValue.isEnvReference("\$\$1ABC"))
        assertFalse(ConfigValue.isEnvReference("prefix-\$\$ABC"))
        assertFalse(ConfigValue.isEnvReference("\$\$ABC-suffix"))

        val payload = obj(
            "apiKey" to s("\$\$not-a-valid-ref!"),
            "oauthToken" to s("\$\$REAL_REF"),
            "password" to s(""),
        )
        val masked = payload.redactingSecrets() as ConfigValue.Obj
        assertEquals(s(ConfigValue.REDACTED), masked.value["apiKey"])
        assertEquals(s("\$\$REAL_REF"), masked.value["oauthToken"])
        assertEquals(s(""), masked.value["password"])
    }

    @Test
    fun `embedded url credentials are masked, the rest stays readable`() {
        val payload = obj(
            "url" to s(
                "https://user:fictional-pass@example.invalid/mcp" +
                    "?token=fictional-query-secret&transport=sse",
            ),
            "note" to s("docs at https://example.invalid/help?api_key=fictional-note-secret&page=2"),
        )
        val masked = payload.redactingSecrets() as ConfigValue.Obj
        val url = (masked.value["url"] as ConfigValue.Str).value
        assertFalse(url, url.contains("fictional-pass"))
        assertFalse(url, url.contains("fictional-query-secret"))
        assertTrue(url, url.contains("example.invalid/mcp"))
        assertTrue(url, url.contains("transport=sse"))
        val note = (masked.value["note"] as ConfigValue.Str).value
        assertFalse(note, note.contains("fictional-note-secret"))
        assertTrue(note, note.contains("page=2"))
    }

    @Test
    fun `embedded command and args credentials are masked`() {
        val payload = obj(
            "command" to s("npx fictional-server --api-key fictional-flag-secret --verbose"),
            "args" to ConfigValue.Arr(
                listOf(
                    s("--token"),
                    s("fictional-args-secret"),
                    s("API_KEY=fictional-env-secret"),
                    s("--port"),
                    s("8080"),
                ),
            ),
            "note" to s("uses Bearer fictional-bearer-secret for auth"),
        )
        val masked = maskedJson(payload)
        assertFalse(masked, masked.contains("fictional-flag-secret"))
        assertFalse(masked, masked.contains("fictional-args-secret"))
        assertFalse(masked, masked.contains("fictional-env-secret"))
        assertFalse(masked, masked.contains("fictional-bearer-secret"))
        assertTrue(masked, masked.contains("fictional-server"))
        assertTrue(masked, masked.contains("--verbose"))
        assertTrue(masked, masked.contains("8080"))
    }

    @Test
    fun `endpoint and type keys are not mistaken for credentials`() {
        val payload = obj(
            "oauth" to obj(
                "tokenEndpoint" to s("https://example.invalid/token"),
                "authorizationEndpoint" to s("https://example.invalid/auth"),
                "clientId" to s("client-1"),
            ),
            "credentialType" to s("apiKey"),
        )
        val masked = maskedJson(payload)
        assertTrue(masked, masked.contains("example.invalid"))
        assertTrue(masked, masked.contains("client-1"))
    }

    @Test
    fun `caption sanitization masks secrets and truncates, keeps ordinary text`() {
        assertEquals(
            "Update multi-model writing workflow: polish pass",
            ConfigValue.sanitizeCaption("Update multi-model writing workflow: polish pass"),
        )
        val withSecret = ConfigValue.sanitizeCaption(
            "set apiKey fictional-caption-secret for the new provider",
        )
        assertFalse(withSecret, withSecret.contains("fictional-caption-secret"))
        assertTrue(withSecret, withSecret.contains("new provider"))

        val withUrl = ConfigValue.sanitizeCaption(
            "add https://example.invalid/mcp?token=fictional-caption-token",
        )
        assertFalse(withUrl, withUrl.contains("fictional-caption-token"))
        assertTrue(withUrl, withUrl.contains("example.invalid"))

        val long = ConfigValue.sanitizeCaption("word ".repeat(60))
        assertTrue(long, long.length <= 120)
        assertTrue(long, long.endsWith("…"))

        val hex = ConfigValue.sanitizeCaption(
            "key 0123456789abcdef0123456789abcdef01234567 rotated",
        )
        assertFalse(hex, hex.contains("0123456789abcdef"))
    }
}
