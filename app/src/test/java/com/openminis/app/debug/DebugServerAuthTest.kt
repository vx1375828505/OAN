package com.ai.assistance.quro.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-android-debugserver-auth] The auth gate contract: loopback (adb
 * forward) is exempt; any non-loopback client must present the exact
 * per-install token.
 */
class DebugServerAuthTest {

    private val token = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1d2e3f4"

    @Test
    fun `loopback is exempt regardless of token`() {
        assertTrue(DebugServer.isAuthorized(isLoopback = true, providedToken = null, expectedToken = token))
        assertTrue(DebugServer.isAuthorized(isLoopback = true, providedToken = "wrong", expectedToken = token))
    }

    @Test
    fun `remote without token is rejected`() {
        assertFalse(DebugServer.isAuthorized(isLoopback = false, providedToken = null, expectedToken = token))
        assertFalse(DebugServer.isAuthorized(isLoopback = false, providedToken = "", expectedToken = token))
    }

    @Test
    fun `remote with wrong token is rejected`() {
        assertFalse(DebugServer.isAuthorized(isLoopback = false, providedToken = "deadbeef", expectedToken = token))
        // Same length, one char off — the constant-time compare must still reject.
        assertFalse(
            DebugServer.isAuthorized(
                isLoopback = false,
                providedToken = token.dropLast(1) + "X",
                expectedToken = token,
            ),
        )
    }

    @Test
    fun `remote with correct token is accepted`() {
        assertTrue(DebugServer.isAuthorized(isLoopback = false, providedToken = token, expectedToken = token))
    }

    @Test
    fun `empty expected token never authorizes remote`() {
        // Defensive: a failed token write must not silently open the gate.
        assertFalse(DebugServer.isAuthorized(isLoopback = false, providedToken = "", expectedToken = ""))
        assertFalse(DebugServer.isAuthorized(isLoopback = false, providedToken = "x", expectedToken = ""))
    }

    @Test
    fun `hasValidToken requires the exact token regardless of loopback`() {
        assertTrue(DebugServer.hasValidToken(providedToken = token, expectedToken = token))
        assertFalse(DebugServer.hasValidToken(providedToken = null, expectedToken = token))
        assertFalse(DebugServer.hasValidToken(providedToken = "", expectedToken = token))
        assertFalse(DebugServer.hasValidToken(providedToken = "deadbeef", expectedToken = token))
        assertFalse(DebugServer.hasValidToken(providedToken = token, expectedToken = ""))
    }

    @Test
    fun `skipping config confirmation requires a token-authenticated caller`() {
        // Loopback without the token (sandbox shell, other local apps)
        // must not write config unattended.
        assertFalse(
            DebugRPCHandler.configWriteSkipAllowed(skipRequested = true, tokenAuthenticated = false),
        )
        assertTrue(
            DebugRPCHandler.configWriteSkipAllowed(skipRequested = true, tokenAuthenticated = true),
        )
        // Driving the real confirmation sheet needs no token: the user
        // still confirms on the device.
        assertTrue(
            DebugRPCHandler.configWriteSkipAllowed(skipRequested = false, tokenAuthenticated = false),
        )
        assertTrue(
            DebugRPCHandler.configWriteSkipAllowed(skipRequested = false, tokenAuthenticated = true),
        )
    }

    @Test
    fun `config write gate is wired from the server token check into the handler`() {
        val server = com.ai.assistance.quro.ProductionSources.read("debug/DebugServer.kt")
        assertTrue(server.contains("tokenAuthenticated = hasValidToken(providedToken, authToken)"))
        val handler = com.ai.assistance.quro.ProductionSources.read("debug/DebugRPCHandler.kt")
        assertTrue(handler.contains("if (!configWriteSkipAllowed(skip, tokenAuthenticated))"))
        assertTrue(handler.contains("handleMinisConfigExec(params, tokenAuthenticated)"))
        // The production CLI path never exposes the skip: only this
        // DEV_TOOLS handler passes a caller-chosen value through.
        assertTrue(handler.contains("if (!BuildConfig.DEV_TOOLS)"))
    }

    @Test
    fun `DEV_TOOLS is on only for debug and perf, never release`() {
        val gradle = java.io.File(
            com.ai.assistance.quro.ProductionSources.moduleDir,
            "build.gradle.kts",
        ).readText()
        // defaultConfig ships false; exactly the debug and perf build
        // types turn it on, so release inherits false.
        assertEquals(
            1,
            Regex("""buildConfigField\("boolean", "DEV_TOOLS", "false"\)""")
                .findAll(gradle).count(),
        )
        assertEquals(
            2,
            Regex("""buildConfigField\("boolean", "DEV_TOOLS", "true"\)""")
                .findAll(gradle).count(),
        )
        val minisApp = com.ai.assistance.quro.ProductionSources.read("MinisApp.kt")
        assertTrue(
            minisApp.contains(
                "if (BuildConfig.DEV_TOOLS) {\n            try {\n" +
                    "                com.ai.assistance.quro.debug.DebugServer(this).start()",
            ),
        )
    }
}
