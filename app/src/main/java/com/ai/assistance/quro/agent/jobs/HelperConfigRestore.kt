package com.ai.assistance.quro.agent.jobs

import com.ai.assistance.quro.data.db.ChatSessionEntity
import com.ai.assistance.quro.data.model.SubAgentDefinition

/**
 * [T-agent-session-tabs] Rebuild a child session's [HelperConfig] after the
 * process that held it is gone.
 *
 * Opening the child as a session tab creates a fresh view model. Without this
 * rebuild that view model looks like a main chat: it would see every tool and
 * write with the main session's file root.
 *
 * Write paths from the original delegation are not restored. A resume already
 * drops them, and a restart must not revive an old write grant.
 */
object HelperConfigRestore {

    /**
     * Tool name that matches nothing. Used when the child names an agent the
     * roster no longer has, so the restored session does not inherit the
     * unrestricted tool set that an empty allow-list means.
     */
    const val UNRESOLVED_TOOL = "__unresolved_agent__"

    fun build(
        session: ChatSessionEntity,
        agentName: String?,
        definition: SubAgentDefinition?,
        jobId: String?,
        title: String?,
        tierUsed: String?,
        grantedTools: List<String>?,
    ): HelperConfig? {
        val parent = session.parentSessionId?.trim().orEmpty()
        if (parent.isEmpty()) return null
        val named = agentName?.trim().orEmpty()
        val allowed = when {
            definition != null -> definition.allowedTools
            named.isNotEmpty() -> listOf(UNRESOLVED_TOOL)
            else -> listOf(UNRESOLVED_TOOL)
        }
        return HelperConfig(
            parentSessionId = parent,
            parentToolUseId = session.parentToolUseId.orEmpty(),
            jobId = jobId.orEmpty(),
            maxTurns = HelperRunner.MAX_TURNS,
            title = title?.takeIf { it.isNotBlank() } ?: session.title.orEmpty(),
            tierUsed = HelperModelTier.parse(tierUsed),
            agentName = definition?.name?.takeIf { !definition.isBuiltIn } ?: named.takeIf { it.isNotEmpty() },
            agentInstructions = definition?.instructions.orEmpty(),
            allowedTools = allowed,
            allowedWritePaths = emptyList(),
            grantedTools = grantedTools,
            depth = 1,
        )
    }
}
