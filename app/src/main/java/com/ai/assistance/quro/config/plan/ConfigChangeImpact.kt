package com.ai.assistance.quro.config.plan

import com.ai.assistance.quro.config.ConfigValue

/**
 * [T-config-impact] What a pending change can affect beyond its own value,
 * listed explicitly in the confirmation dialog so one approval cannot quietly
 * widen network access, tools, permissions or credentials.
 */
enum class ConfigImpact {
    /** Where requests go: providers, base URLs, proxies, routing, DNS. */
    NETWORK,

    /** API keys and OAuth tokens. Values are always masked. */
    CREDENTIALS,

    /** What tools or sub agents may do. */
    TOOLS,

    /** App permissions, including whether the assistant may change settings at all. */
    PERMISSIONS,

    /** Which model runs and how much it reasons, i.e. cost and behaviour. */
    MODELS,

    /** Environment variables handed to tools and the sandbox. */
    ENVIRONMENT,

    /** Long-term memory and the assistant's standing persona. */
    MEMORY,

    /** Look and language of the app only. */
    APPEARANCE,
}

object ConfigChangeImpact {

    /** Impacts that must be called out on their own line in the dialog. */
    val ELEVATED: Set<ConfigImpact> = setOf(
        ConfigImpact.NETWORK,
        ConfigImpact.CREDENTIALS,
        ConfigImpact.TOOLS,
        ConfigImpact.PERMISSIONS,
    )

    private val NETWORK_LEAVES = setOf("baseUrl", "base_url", "endpoint", "proxy", "proxyId", "route")
    private val TOOL_LEAVES = setOf("allowed_tools", "allowedTools", "claimed_skills", "claimedSkillIds")

    /**
     * Classify one change by its path (as written, with any `.append` /
     * `.remove` suffix). Unknown paths classify as empty rather than guessed.
     */
    fun of(path: String): Set<ConfigImpact> {
        val p = path.removeSuffix(".append").removeSuffix(".remove")
        val top = p.substringBefore('.')
        val leaf = p.substringAfterLast('.')
        val out = linkedSetOf<ConfigImpact>()
        when (top) {
            "providers" -> {
                out += ConfigImpact.NETWORK
                // Adding a provider may carry a key; a removal drops one.
                if (p == "providers" || leaf in ConfigValue.SECRET_KEYS) out += ConfigImpact.CREDENTIALS
            }
            "proxies", "network" -> out += ConfigImpact.NETWORK
            "envvars" -> out += ConfigImpact.ENVIRONMENT
            "models", "groups", "thinkingrules", "session", "defaults" -> out += ConfigImpact.MODELS
            "subagents" -> {
                out += ConfigImpact.TOOLS
                if (leaf == "model_group" || leaf == "thinking") out += ConfigImpact.MODELS
            }
            "agentTools", "mcp", "skills" -> out += ConfigImpact.TOOLS
            "permissions" -> out += ConfigImpact.PERMISSIONS
            "memory", "soul" -> out += ConfigImpact.MEMORY
            "appearance" -> out += ConfigImpact.APPEARANCE
        }
        if (top == "mcp") out += ConfigImpact.NETWORK
        if (leaf in ConfigValue.SECRET_KEYS) out += ConfigImpact.CREDENTIALS
        if (leaf in NETWORK_LEAVES) out += ConfigImpact.NETWORK
        if (leaf in TOOL_LEAVES) out += ConfigImpact.TOOLS
        return out
    }

    /** Union over a change set, in enum order. */
    fun ofAll(paths: Collection<String>): Set<ConfigImpact> {
        val all = HashSet<ConfigImpact>()
        paths.forEach { all.addAll(of(it)) }
        return ConfigImpact.values().filterTo(LinkedHashSet<ConfigImpact>()) { it in all }
    }

    fun elevated(paths: Collection<String>): Set<ConfigImpact> =
        ofAll(paths).filterTo(LinkedHashSet<ConfigImpact>()) { it in ELEVATED }
}
