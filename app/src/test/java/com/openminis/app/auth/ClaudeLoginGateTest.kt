package com.ai.assistance.quro.auth

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-oan-claude-login] OAN's public builds carry no Claude Code identifier
 * prompt, so Claude account sign-in would succeed and then fail on every
 * message. The add-provider screen must offer it only when the build can use
 * it, and the error a stale sign-in hits must tell the user what to do.
 */
class ClaudeLoginGateTest {

    @Test
    fun anthropicOAuthIsGatedOnTheBuildValue() {
        val src = ProductionSources.read("ui/settings/AddProviderScreen.kt")
        val branch = src.substringAfter("ProviderType.anthropic ->").substringBefore("ProviderType.openAI ->")
        assertTrue(branch.contains("ClaudeOAuthManager.isOAuthAvailable"))
        assertTrue(branch.contains("listOf(ProviderCredential.apiKey)"))
    }

    @Test
    fun availabilityFollowsTheIdentifierPrompt() {
        val src = ProductionSources.read("auth/ClaudeOAuthManager.kt")
        assertTrue(src.contains("get() = ANTHROPIC_OAUTH_IDENTIFIER_PROMPT.isNotEmpty()"))
        assertTrue(src.contains("add Anthropic again with an API key"))
        assertFalse(src.contains("before using Claude Code OAuth"))
    }
}
