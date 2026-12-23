package com.ai.assistance.quro.config.collections

import com.ai.assistance.quro.config.ConfigAccess
import com.ai.assistance.quro.config.ConfigCollection
import com.ai.assistance.quro.config.ConfigError
import com.ai.assistance.quro.config.ConfigField
import com.ai.assistance.quro.config.ConfigRisk
import com.ai.assistance.quro.config.ConfigSchema
import com.ai.assistance.quro.config.ConfigValue
import com.ai.assistance.quro.config.fields.ClosureField
import com.ai.assistance.quro.config.fields.ReadOnlyField
import com.ai.assistance.quro.config.readable.ConfigReadable
import com.ai.assistance.quro.config.readable.ConfigValueFormatter
import com.ai.assistance.quro.config.readable.ReadableLine
import com.ai.assistance.quro.config.readable.RedactedConfigValue
import com.ai.assistance.quro.data.repository.SkillRepository

/**
 * [T-config-skills] Global skill enablement under `skills.<id>.enabled`.
 * Import and delete stay in Settings; the agent may only turn an installed
 * skill on or off, and only after the confirmation dialog.
 */
class SkillsCollection(
    private val repo: SkillRepository,
) : ConfigCollection {
    override val basePath: String get() = "skills"
    override val displayName: String get() = "Skills"
    override val description: String get() =
        "Installed skills (Settings › Skills). minis-config can enable or disable a skill; import stays in Settings."
    override val addable: Boolean get() = false
    override val removable: Boolean get() = false
    override val risk: ConfigRisk get() = ConfigRisk.SENSITIVE
    override val addPayloadSchema: ConfigSchema get() = ConfigSchema.Json

    override fun childIds(): List<String> = repo.skills.value.map { it.id }

    override fun fields(forId: String): List<ConfigField> {
        val skill = skill(forId) ?: return emptyList()
        return listOf(
            ReadOnlyField(
                path = "skills.$forId.name",
                displayName = "Name",
                description = "Skill name.",
                valueSchema = ConfigSchema.Str(),
                readable = ConfigReadable.notWritable,
                reader = { ConfigValue.Str(skill(forId)?.name ?: skill.name) },
            ),
            ReadOnlyField(
                path = "skills.$forId.description",
                displayName = "Description",
                description = "Skill description.",
                valueSchema = ConfigSchema.Str(),
                readable = ConfigReadable.notWritable,
                reader = { ConfigValue.Str(skill(forId)?.description ?: skill.description) },
            ),
            ClosureField(
                path = "skills.$forId.enabled",
                displayName = "Enabled",
                description = "Whether this skill is on for new sessions. Session sheets can still override it.",
                valueSchema = ConfigSchema.Bool,
                risk = ConfigRisk.SENSITIVE,
                readable = ConfigReadable(ConfigValueFormatter.Bool),
                reader = { ConfigValue.Bool(skill(forId)?.isEnabled ?: false) },
                writer = { v ->
                    val on = (v as? ConfigValue.Bool)?.value
                        ?: throw ConfigError.TypeMismatch("boolean")
                    if (skill(forId) == null) throw ConfigError.UnknownPath("skills.$forId")
                    repo.setEnabled(forId, on)
                },
            ),
        )
    }

    override fun add(payload: ConfigValue): String {
        throw ConfigError.PermissionDenied("Import skills in Settings › Skills; minis-config cannot add a skill pack.")
    }

    override fun remove(id: String) {
        throw ConfigError.PermissionDenied("Delete skills in Settings › Skills.")
    }

    override val readableSubjectFormat: String get() = "Skill “%1\$@” – %2\$@"

    override fun entityLabel(id: String): String? = skill(id)?.name

    override fun readableForAdd(payload: RedactedConfigValue): List<ReadableLine> = emptyList()

    override fun readableForRemove(id: String): List<ReadableLine> = emptyList()

    private fun skill(id: String) = repo.skills.value.firstOrNull { it.id == id }

    companion object {
        fun summaryField(repo: SkillRepository): ConfigField = ReadOnlyField(
            path = "skills",
            displayName = "Skills",
            description = "Read-only list of installed skills (id, name, enabled).",
            valueSchema = ConfigSchema.Json,
            access = ConfigAccess.READONLY,
            readable = ConfigReadable.notWritable,
            reader = {
                ConfigValue.Arr(
                    repo.skills.value.map { s ->
                        ConfigValue.Obj(
                            linkedMapOf(
                                "id" to ConfigValue.Str(s.id),
                                "name" to ConfigValue.Str(s.name),
                                "enabled" to ConfigValue.Bool(s.isEnabled),
                            ),
                        )
                    },
                )
            },
        )
    }
}
