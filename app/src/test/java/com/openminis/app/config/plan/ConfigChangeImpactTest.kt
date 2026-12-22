package com.ai.assistance.quro.config.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-config-impact] Network, credential, tool and permission effects are
 * named for every kind of change the main session can propose.
 */
class ConfigChangeImpactTest {

    private fun of(path: String) = ConfigChangeImpact.of(path)

    @Test
    fun `providers touch the network and adding one may carry a key`() {
        assertEquals(setOf(ConfigImpact.NETWORK, ConfigImpact.CREDENTIALS), of("providers.append"))
        assertEquals(setOf(ConfigImpact.NETWORK, ConfigImpact.CREDENTIALS), of("providers.remove"))
        assertEquals(setOf(ConfigImpact.NETWORK, ConfigImpact.CREDENTIALS), of("providers.p1.apiKey"))
        assertEquals(setOf(ConfigImpact.NETWORK), of("providers.p1.baseUrl"))
    }

    @Test
    fun `proxies and routing are network changes`() {
        assertEquals(setOf(ConfigImpact.NETWORK), of("proxies.append"))
        assertEquals(setOf(ConfigImpact.NETWORK), of("network.routes"))
    }

    @Test
    fun `environment variables are listed on their own`() {
        assertEquals(setOf(ConfigImpact.ENVIRONMENT), of("envvars.append"))
        assertEquals(setOf(ConfigImpact.ENVIRONMENT), of("envvars.e1.value"))
    }

    @Test
    fun `agent presets change what tools run, and their model is a model change`() {
        assertEquals(setOf(ConfigImpact.TOOLS), of("subagents.preset.writing.review.instructions"))
        assertEquals(setOf(ConfigImpact.TOOLS, ConfigImpact.MODELS), of("subagents.a1.model_group"))
        assertEquals(setOf(ConfigImpact.TOOLS), of("subagents.append"))
    }

    @Test
    fun `skills and MCP are tool changes, MCP also reaches the network`() {
        assertEquals(setOf(ConfigImpact.TOOLS), of("skills.s1.enabled"))
        assertEquals(setOf(ConfigImpact.TOOLS, ConfigImpact.NETWORK), of("mcp.append"))
    }

    @Test
    fun `permissions, memory and appearance are classified`() {
        assertEquals(setOf(ConfigImpact.PERMISSIONS), of("permissions.minisConfig.enabled"))
        assertEquals(setOf(ConfigImpact.MEMORY), of("memory.enabled"))
        assertEquals(setOf(ConfigImpact.MEMORY), of("soul.body"))
        assertEquals(setOf(ConfigImpact.APPEARANCE), of("appearance.theme"))
    }

    @Test
    fun `an unknown path is not guessed`() {
        assertTrue(of("somethingNew.flag").isEmpty())
    }

    @Test
    fun `only network, credential, tool and permission effects are elevated`() {
        assertTrue(ConfigChangeImpact.elevated(listOf("appearance.theme", "memory.enabled", "envvars.append")).isEmpty())
        assertEquals(
            setOf(ConfigImpact.NETWORK, ConfigImpact.CREDENTIALS, ConfigImpact.TOOLS),
            ConfigChangeImpact.elevated(listOf("appearance.theme", "providers.append", "subagents.a1.instructions")),
        )
    }

    @Test
    fun `the union keeps enum order`() {
        assertEquals(
            listOf(ConfigImpact.NETWORK, ConfigImpact.CREDENTIALS, ConfigImpact.APPEARANCE),
            ConfigChangeImpact.ofAll(listOf("appearance.theme", "providers.append")).toList(),
        )
    }
}
