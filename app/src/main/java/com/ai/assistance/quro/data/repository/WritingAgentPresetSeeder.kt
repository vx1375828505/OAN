package com.ai.assistance.quro.data.repository

import android.content.Context
import com.ai.assistance.quro.data.model.WritingAgentPresets
import com.ai.assistance.quro.logging.AppLogger

/**
 * [T-agent-presets] Seeds the six writing roles into the roster once per
 * install, through the repository's public roster API.
 *
 * The flag is set even when some presets did not fit, so a preset the user
 * deleted or had no room for is not forced back in on every launch. It is NOT
 * set when the provider config could not be loaded: seeding against an
 * unloaded (empty) roster could shadow the user's own agents by name.
 */
object WritingAgentPresetSeeder {

    private const val TAG = "SubAgents"
    private const val PREFS = "writing_agent_presets"

    /** Returns the preset keys that were added; empty when already seeded or nothing fit. */
    @Synchronized
    fun ensureSeeded(context: Context, repo: ProviderRepository): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(WritingAgentPresets.SEEDED_PREF_KEY, false)) return emptyList()
        repo.ensureConfigLoaded()

        val result = WritingAgentPresets.seed(repo.subAgents)
        for (key in result.added) {
            result.roster.firstOrNull { it.presetKey == key }?.let { repo.upsertSubAgent(it) }
        }
        if (result.added.isNotEmpty()) {
            repo.reorderSubAgents(result.roster.map { it.id })
            AppLogger.info(TAG, "[SubAgents] seeded writing presets: ${result.added.joinToString(", ")}")
        }
        if (result.skipped.isNotEmpty()) {
            AppLogger.info(TAG, "[SubAgents] writing presets not seeded (no room or name taken): ${result.skipped.joinToString(", ")}")
        }
        prefs.edit().putBoolean(WritingAgentPresets.SEEDED_PREF_KEY, true).apply()
        return result.added
    }
}
