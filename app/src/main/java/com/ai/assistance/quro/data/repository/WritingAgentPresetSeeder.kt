package com.ai.assistance.quro.data.repository

import android.content.Context
import com.ai.assistance.quro.data.model.WritingAgentPresets
import com.ai.assistance.quro.logging.AppLogger

/**
 * [T-agent-presets] Seeds the six writing roles into the roster, and
 * backfills the ones that did not fit the first time.
 *
 * The roster is read, extended and saved in one locked step, so a kill or a
 * roster edit from Settings during startup cannot leave some presets added
 * and the order not yet applied.
 *
 * State kept in SharedPreferences:
 *  - [WritingAgentPresets.SEEDED_PREF_KEY]: the first seeding ran.
 *  - [WritingAgentPresets.PENDING_PREF_KEY]: the preset keys that could
 *    not be added yet (roster full, or the wire name taken by one of the
 *    user's agents), comma-joined. Later launches retry exactly those
 *    keys, so freeing a slot or renaming the clashing agent lets the
 *    missing presets in. A preset that was seeded and then deleted is
 *    never in this set, so it stays deleted. When the set is empty this
 *    is a one-shot fast path: the roster is not even read.
 *
 * Installs seeded before the pending record existed have the seeded flag
 * but no pending record, and cannot tell a never-fitted preset from a
 * deleted one. For them only the presets still blocked right now become
 * pending (see [WritingAgentPresets.blockedMissingKeys]); a missing
 * preset that would fit is treated as deleted and left alone.
 *
 * Nothing is recorded when the provider config could not be loaded:
 * [ensureSeeded] throws then, and the next launch tries again.
 */
object WritingAgentPresetSeeder {

    private const val TAG = "SubAgents"
    private const val PREFS = "writing_agent_presets"

    /** Returns the preset keys that were added; empty when nothing was owed or nothing fit. */
    @Synchronized
    fun ensureSeeded(context: Context, repo: ProviderRepository): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seeded = prefs.getBoolean(WritingAgentPresets.SEEDED_PREF_KEY, false)
        val pendingRecorded = prefs.contains(WritingAgentPresets.PENDING_PREF_KEY)

        if (seeded && pendingRecorded) {
            val pending = prefs.getString(WritingAgentPresets.PENDING_PREF_KEY, "")
                .orEmpty()
                .split(",")
                .filter { it in WritingAgentPresets.KEYS }
            if (pending.isEmpty()) return emptyList()
            return seedAndRecord(repo, prefs, pending.toSet())
        }

        if (seeded) {
            // Legacy install: record which missing presets are still
            // blocked, without adding any that would fit (those read as
            // deliberately deleted). Backfill starts on a later launch.
            // This is also the one chance to give already-seeded read-only
            // presets their tool allowlist.
            val (blocked, migrated) = repo.changeSubAgentRoster { roster ->
                val next = WritingAgentPresets.applyReadOnlyPresetTools(roster)
                val changed = next.zip(roster).count { (after, before) -> after != before }
                (if (changed == 0) null else next) to
                    (WritingAgentPresets.blockedMissingKeys(roster) to changed)
            }
            if (migrated > 0) {
                AppLogger.info(TAG, "[SubAgents] read-only tool allowlist applied to $migrated writing preset(s)")
            }
            record(prefs, blocked)
            if (blocked.isNotEmpty()) {
                AppLogger.info(
                    TAG,
                    "[SubAgents] writing presets still pending (no room or name taken): " +
                        blocked.joinToString(", "),
                )
            }
            return emptyList()
        }

        return seedAndRecord(repo, prefs, onlyKeys = null)
    }

    private fun seedAndRecord(
        repo: ProviderRepository,
        prefs: android.content.SharedPreferences,
        onlyKeys: Set<String>?,
    ): List<String> {
        val result = repo.changeSubAgentRoster { roster ->
            // First seeding only: a roster imported before the read-only
            // presets carried a tool allowlist gets one applied to its
            // existing entries. Backfill runs (onlyKeys set) never touch
            // existing entries.
            val base = if (onlyKeys == null) {
                WritingAgentPresets.applyReadOnlyPresetTools(roster)
            } else {
                roster
            }
            val seeded = WritingAgentPresets.seed(base, onlyKeys)
            val next = if (seeded.added.isEmpty() && base == roster) null else seeded.roster
            next to seeded
        }
        if (result.added.isNotEmpty()) {
            AppLogger.info(TAG, "[SubAgents] seeded writing presets: ${result.added.joinToString(", ")}")
        }
        if (result.skipped.isNotEmpty()) {
            AppLogger.info(TAG, "[SubAgents] writing presets not seeded (no room or name taken): ${result.skipped.joinToString(", ")}")
        }
        record(prefs, result.skipped)
        return result.added
    }

    private fun record(prefs: android.content.SharedPreferences, pending: List<String>) {
        prefs.edit()
            .putBoolean(WritingAgentPresets.SEEDED_PREF_KEY, true)
            .putString(WritingAgentPresets.PENDING_PREF_KEY, pending.joinToString(","))
            .apply()
    }
}
