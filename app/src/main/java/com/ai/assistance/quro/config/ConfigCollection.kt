package com.ai.assistance.quro.config

import com.ai.assistance.quro.config.readable.ReadableLine
import com.ai.assistance.quro.config.readable.RedactedConfigValue

/**
 * A dynamically-keyed group of fields, e.g. one ProviderInstance per id,
 * one ModelEntry per uuid, one ModelGroup per id. Mirrors iOS
 * `ConfigCollection` (Shared/Config/Fields/ConfigCollection.swift).
 *
 * Static fields go through the registry's flat field map. A collection
 * adds two more capabilities:
 *   1. Enumerate runtime children ([childIds]) — used for dynamic path
 *      resolution like `models.<uuid>.maxOutputTokens`.
 *   2. Define `add` / `remove` semantics — these create or dispose the
 *      whole child rather than mutate a single field.
 */
interface ConfigCollection {
    /** First segment of every member's path, e.g. `models` or `groups`. */
    val basePath: String
    val displayName: String
    val description: String

    val addable: Boolean get() = true
    val removable: Boolean get() = true

    /**
     * Risk applied to add/remove operations (children declare per-field
     * risk). Defaults to [ConfigRisk.SENSITIVE] because creating /
     * destroying structured records is more impactful than tweaking a
     * scalar.
     */
    val risk: ConfigRisk get() = ConfigRisk.SENSITIVE

    /** Currently-existing child ids. Order is meaningful where user-visible. */
    fun childIds(): List<String>

    /** Field set exposed for one child id. Empty if id missing. */
    fun fields(forId: String): List<ConfigField>

    /** JSON schema accepted by [add]. `Json` allows free-form parsing. */
    val addPayloadSchema: ConfigSchema get() = ConfigSchema.Json

    /** Create a new child. Returns the new id. */
    fun add(payload: ConfigValue): String

    /** Remove a child. Throws on missing id or non-removable. */
    fun remove(id: String)

    /**
     * Semantic validation of an `add` payload WITHOUT writing, run by the
     * bridge BEFORE the confirmation dialog so an invalid payload is
     * refused up front instead of failing at apply time (after the user
     * approved, possibly after an irreversible step in the same batch
     * landed). Throw [ConfigError] to refuse; return the explicit child
     * id when the payload names one, else null. The default accepts:
     * collections whose add() can fail on state only they can see
     * (a `$$ENV` reference resolving, a duplicate natural key, a count
     * limit, an enum token) override this. [add] still validates again
     * at apply — state may have moved while confirmation was pending.
     * Must not write, and must not produce user-visible side effects
     * (warnings, logs of secrets) for a change that may never happen.
     */
    fun validateAdd(
        payload: ConfigValue,
        context: ConfigValidationContext = ConfigValidationContext(),
    ): String? = null

    /**
     * Semantic validation of a `remove` WITHOUT writing, run before the
     * confirmation dialog under the same contract as [validateAdd]:
     * throw [ConfigError] to refuse removing [id]. The default accepts.
     */
    fun validateRemove(
        id: String,
        context: ConfigValidationContext = ConfigValidationContext(),
    ) {
    }

    // [T-config-readable] Human-readable descriptions — no defaults, so a new
    // collection does not compile until it says how it reads. Mirrors iOS.

    /**
     * Localization key naming a child's field in a sentence, with the
     * child's name as %1$@ and the field label as %2$@, e.g.
     * "Group “%1$@” – %2$@".
     */
    val readableSubjectFormat: String

    /**
     * The child's user-facing name (group name, provider label, …), or null
     * when [id] is not a child. Called before the write, so a removed child
     * is still named.
     */
    fun entityLabel(id: String): String?

    /** Sentences describing an `add`. The payload is already secret-masked. */
    fun readableForAdd(payload: RedactedConfigValue): List<ReadableLine>

    /** Sentences describing a `remove`, rendered BEFORE the removal. */
    fun readableForRemove(id: String): List<ReadableLine>
}

/**
 * What earlier rows of the same batch will have done by the time this
 * row applies, so pre-confirmation validation judges the planned state
 * rather than only the current one: a remove-then-re-add of the same
 * entry, or removing one sub agent to make room for another, must not
 * be refused for colliding with the entry the batch itself removes.
 *
 * Null fields mean "no batch context" (a standalone validation): judge
 * the current state alone.
 */
data class ConfigValidationContext(
    /** This collection's child ids after earlier batch rows, if known. */
    val plannedChildIds: Set<String>? = null,
    /** This collection's child count after earlier batch rows, if known. */
    val plannedChildCount: Int? = null,
    /** Env var names earlier batch rows remove (env vars cannot be added). */
    val plannedEnvVarRemoves: Set<String> = emptySet(),
)
