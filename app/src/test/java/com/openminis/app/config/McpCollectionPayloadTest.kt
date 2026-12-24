package com.ai.assistance.quro.config

import com.ai.assistance.quro.config.collections.McpCollection
import com.ai.assistance.quro.mcp.oauth.MCPOAuthConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [T-config-mcp] The add payload `minis-mcp-cli add` sends through
 * `minis-config add mcp`. Everything the payload carries must reach the saved
 * entry or fail the add; nothing may be left out quietly.
 */
class McpCollectionPayloadTest {

    private fun obj(vararg pairs: Pair<String, ConfigValue>): ConfigValue.Obj = ConfigValue.Obj(linkedMapOf(*pairs))
    private fun s(v: String) = ConfigValue.Str(v)

    private fun refused(payload: ConfigValue, needle: String) {
        try {
            McpCollection.serverFromPayload(payload)
            fail("expected the payload to be refused: $needle")
        } catch (e: ConfigError) {
            assertTrue("message '${e.message}' should mention '$needle'", e.message.orEmpty().contains(needle))
        }
    }

    @Test
    fun `a url server keeps its headers and sign-in settings`() {
        val server = McpCollection.serverFromPayload(
            obj(
                "id" to s("calendar"),
                "enabled" to ConfigValue.Bool(true),
                "note" to s("team calendar"),
                "url" to s("https://example.invalid/mcp"),
                "headers" to obj("X-Team" to s("writers")),
                "oauth" to obj(
                    "mode" to s("static"),
                    "clientId" to s("client-1"),
                    "authorizationEndpoint" to s("https://example.invalid/auth"),
                    "tokenEndpoint" to s("https://example.invalid/token"),
                    "scopes" to s("openid email"),
                    "redirectURI" to s("http://127.0.0.1:8765/callback"),
                ),
            ),
        )
        assertEquals("calendar", server.id)
        assertEquals("team calendar", server.note)
        assertEquals("https://example.invalid/mcp", server.url)
        assertNull(server.command)
        assertEquals(mapOf("X-Team" to "writers"), server.headers)
        val oauth = server.oauth
        assertNotNull(oauth)
        assertEquals(MCPOAuthConfig.MODE_STATIC, oauth!!.mode)
        assertEquals("client-1", oauth.clientId)
        assertEquals("https://example.invalid/auth", oauth.authorizationEndpoint)
        assertEquals("https://example.invalid/token", oauth.tokenEndpoint)
        assertEquals("openid email", oauth.scopes)
        assertEquals("http://127.0.0.1:8765/callback", oauth.redirectUri)
        assertTrue(oauth.isConfigured)
    }

    @Test
    fun `a command server keeps its args, env and startup timeout`() {
        val server = McpCollection.serverFromPayload(
            obj(
                "name" to s("local-tools"),
                "command" to s("npx"),
                "args" to ConfigValue.Arr(listOf(s("-y"), s("some-server"))),
                "env" to obj("TOKEN" to s("\$\$MY_TOKEN")),
                "startupTimeoutSeconds" to ConfigValue.Int(120),
            ),
        )
        assertEquals("local-tools", server.id)
        assertEquals("npx", server.command)
        assertNull(server.url)
        assertEquals(listOf("-y", "some-server"), server.args)
        assertEquals(mapOf("TOKEN" to "\$\$MY_TOKEN"), server.env)
        assertEquals(120, server.startupTimeoutSeconds)
        assertNull(server.oauth)
        assertTrue(server.enabled)
    }

    @Test
    fun `an unknown key fails the add instead of being dropped`() {
        refused(obj("id" to s("a"), "url" to s("https://example.invalid"), "transport" to s("sse")), "transport")
        refused(
            obj(
                "id" to s("a"),
                "url" to s("https://example.invalid"),
                "oauth" to obj(
                    "clientId" to s("c"),
                    "authorizationEndpoint" to s("https://example.invalid/a"),
                    "tokenEndpoint" to s("https://example.invalid/t"),
                    "clientSecret" to s("never-here"),
                ),
            ),
            "clientSecret",
        )
    }

    @Test
    fun `a value of the wrong type fails the add`() {
        refused(obj("id" to s("a"), "command" to s("npx"), "args" to ConfigValue.Arr(listOf(s("-y"), ConfigValue.Int(1)))), "args")
        refused(obj("id" to s("a"), "url" to s("https://example.invalid"), "headers" to obj("X" to ConfigValue.Int(1))), "headers.X")
        refused(obj("id" to s("a"), "command" to s("npx"), "env" to s("A=1")), "env")
        refused(obj("id" to s("a"), "command" to s("npx"), "startupTimeoutSeconds" to s("120")), "startupTimeoutSeconds")
        refused(obj("id" to s("a"), "url" to s("https://example.invalid"), "enabled" to s("yes")), "enabled")
    }

    @Test
    fun `the startup timeout must be within the range the daemon accepts`() {
        refused(obj("id" to s("a"), "command" to s("npx"), "startupTimeoutSeconds" to ConfigValue.Int(0)), "between 1 and 900")
        refused(obj("id" to s("a"), "command" to s("npx"), "startupTimeoutSeconds" to ConfigValue.Int(901)), "between 1 and 900")
    }

    @Test
    fun `settings for the other transport fail the add`() {
        refused(obj("id" to s("a"), "url" to s("https://example.invalid"), "startupTimeoutSeconds" to ConfigValue.Int(60)), "command server only")
        refused(obj("id" to s("a"), "url" to s("https://example.invalid"), "env" to obj("A" to s("1"))), "command server only")
        refused(obj("id" to s("a"), "command" to s("npx"), "headers" to obj("A" to s("1"))), "url server only")
        refused(
            obj("id" to s("a"), "url" to s("https://example.invalid"), "command" to s("npx")),
            "not both",
        )
    }

    @Test
    fun `sign-in settings need all three endpoints and the manual mode`() {
        refused(
            obj(
                "id" to s("a"),
                "url" to s("https://example.invalid"),
                "oauth" to obj("clientId" to s("c"), "authorizationEndpoint" to s("https://example.invalid/a")),
            ),
            "oauth.tokenEndpoint",
        )
        refused(
            obj(
                "id" to s("a"),
                "url" to s("https://example.invalid"),
                "oauth" to obj(
                    "mode" to s("dynamic"),
                    "clientId" to s("c"),
                    "authorizationEndpoint" to s("https://example.invalid/a"),
                    "tokenEndpoint" to s("https://example.invalid/t"),
                ),
            ),
            "oauth.mode",
        )
    }

    @Test
    fun `an id and a transport are required`() {
        refused(obj("url" to s("https://example.invalid")), "id is required")
        refused(obj("id" to s("a")), "url or command is required")
        refused(s("docs"), "object")
    }

    @Test
    fun `header and env values are masked in what the dialog and the audit log show`() {
        val masked = obj(
            "id" to s("a"),
            "url" to s("https://example.invalid"),
            "headers" to obj("Authorization" to s("Bearer real-token"), "X-Ref" to s("\$\$API_TOKEN")),
            "env" to obj("SECRET" to s("real-secret"), "EMPTY" to s("")),
        ).redactingSecrets() as ConfigValue.Obj
        val headers = (masked.value["headers"] as ConfigValue.Obj).value
        val env = (masked.value["env"] as ConfigValue.Obj).value
        assertEquals(s("••• (hidden)"), headers["Authorization"])
        assertEquals(s("\$\$API_TOKEN"), headers["X-Ref"])
        assertEquals(s("••• (hidden)"), env["SECRET"])
        assertEquals(s(""), env["EMPTY"])
        assertEquals(s("https://example.invalid"), masked.value["url"])
    }
}
