package com.ai.assistance.quro.config.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-config-child-no-write] Only the main conversation may queue a settings change.
 */
class ConfigWriteAuthorityTest {

    private val noMounts: (String) -> String = { it }

    @Test
    fun `the main conversation may write`() {
        assertNull(ConfigWriteAuthority.denialFor("main-1", noMounts, isChildSession = null))
    }

    @Test
    fun `a missing session id is refused unless the host marked the caller as the terminal`() {
        assertEquals(ConfigWriteAuthority.UNBOUND_REASON, ConfigWriteAuthority.denialFor(null, noMounts, isChildSession = null))
        assertEquals(ConfigWriteAuthority.UNBOUND_REASON, ConfigWriteAuthority.denialFor("", noMounts, isChildSession = null))
        assertNull(ConfigWriteAuthority.denialFor(null, noMounts, isChildSession = null, terminal = true))
    }

    @Test
    fun `a helper running under its parent's mount is refused`() {
        val mounted: (String) -> String = { if (it == "child-1") "main-1" else it }
        assertEquals(
            ConfigWriteAuthority.DENIAL_REASON,
            ConfigWriteAuthority.denialFor("child-1", mounted, isChildSession = null),
        )
        assertNull(ConfigWriteAuthority.denialFor("main-1", mounted, isChildSession = null))
    }

    @Test
    fun `a sub-session the probe knows about is refused even without a mount`() {
        val probe: (String) -> Boolean = { it == "sub-7" }
        assertEquals(ConfigWriteAuthority.DENIAL_REASON, ConfigWriteAuthority.denialFor("sub-7", noMounts, probe))
        assertNull(ConfigWriteAuthority.denialFor("main-1", noMounts, probe))
    }

    @Test
    fun `the refusal tells the model where the change has to go`() {
        val reason = ConfigWriteAuthority.DENIAL_REASON
        listOf("main conversation", "providers", "environment variables", "skills", "appearance", "memory", "MCP", "agent presets")
            .forEach { assertTrue("missing '$it' in: $reason", reason.contains(it)) }
    }

    @Test
    fun `an unbound caller is told the process identity did not match`() {
        val reason = ConfigWriteAuthority.UNBOUND_REASON
        assertTrue(reason.contains("not bound"))
        assertTrue(reason.contains("main conversation"))
        assertTrue(reason != ConfigWriteAuthority.DENIAL_REASON)
    }
}
