package com.ai.assistance.quro.config.plan

/**
 * [T-config-child-no-write] Who may propose global settings changes.
 *
 * Only the main conversation (or the user at an interactive terminal) may
 * queue a minis-config write. A child session — a sub agent's helper or a
 * user-visible sub-session — works inside one task and must not reach
 * app-wide configuration, not even through the confirmation dialog.
 *
 * The decision keys on the DISPATCH session id the sandbox attaches to the
 * offload request, never on the `--session` flag the model types: a helper's
 * shell runs with its parent's workspace mounted, so a dispatch id that maps
 * to a different mounted session is a child (see OffloadCallerSession).
 */
object ConfigWriteAuthority {

    const val DENIAL_REASON =
        "Settings can only be changed from the main conversation. This is a sub-session, so it " +
            "cannot add or change providers, environment variables, skills, appearance, memory, " +
            "MCP servers or agent presets. Report the proposed change back to the main conversation instead."

    /**
     * The caller is not a process the host bound to a chat or to the
     * interactive terminal. Distinct from [DENIAL_REASON]: this is not a
     * known sub-session, it is an identity the host cannot vouch for.
     */
    const val UNBOUND_REASON =
        "This process is not bound to a main conversation or the interactive terminal, so settings " +
            "were not changed. Run minis-config from the main conversation."

    /**
     * Extra check for child sessions that do not show up as a mounted parent
     * (e.g. a user-visible sub-session idle between runs). Installed at app
     * start; null = rely on the mount mapping alone.
     */
    @Volatile
    var childSessionProbe: ((String) -> Boolean)? = null

    /** null = allowed; otherwise the reason to refuse. */
    fun denialFor(
        dispatchSessionId: String?,
        mountedFor: (String) -> String,
        isChildSession: ((String) -> Boolean)? = childSessionProbe,
        terminal: Boolean = false,
    ): String? {
        if (terminal) return null
        // A missing id used to mean "interactive terminal". The guest can
        // unset MINIS_CHAT_SESSION_ID, so an unbound caller is refused.
        if (dispatchSessionId.isNullOrEmpty()) return UNBOUND_REASON
        if (mountedFor(dispatchSessionId) != dispatchSessionId) return DENIAL_REASON
        if (isChildSession?.invoke(dispatchSessionId) == true) return DENIAL_REASON
        return null
    }
}
