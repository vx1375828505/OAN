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
import com.ai.assistance.quro.config.readable.ReadableArg
import com.ai.assistance.quro.config.readable.ReadableLine
import com.ai.assistance.quro.config.readable.RedactedConfigValue
import com.ai.assistance.quro.data.repository.MCPRepository

/**
 * [T-config-mcp] MCP servers under `mcp.<id>.*`. Adds, removals and
 * enable switches go through the confirmation dialog. Header and env
 * values are write-only and masked.
 */
class McpCollection(
    private val repo: MCPRepository,
) : ConfigCollection {
    override val basePath: String get() = "mcp"
    override val displayName: String get() = "MCP servers"
    override val description: String get() =
        "MCP servers (Settings › MCP). Add with url or command; header and env values are hidden."
    override val addable: Boolean get() = true
    override val removable: Boolean get() = true
    override val risk: ConfigRisk get() = ConfigRisk.SENSITIVE
    override val addPayloadSchema: ConfigSchema get() = ConfigSchema.Json

    override fun childIds(): List<String> = repo.servers.value.map { it.id }

    override fun fields(forId: String): List<ConfigField> {
        if (server(forId) == null) return emptyList()
        return listOf(
            ReadOnlyField(
                path = "mcp.$forId.id",
                displayName = "Name",
                description = "Server id.",
                valueSchema = ConfigSchema.Str(),
                readable = ConfigReadable.notWritable,
                reader = { ConfigValue.Str(forId) },
            ),
            stringField(forId, "note", "Note", "Optional note.") { it.note.orEmpty() },
            ClosureField(
                path = "mcp.$forId.enabled",
                displayName = "Enabled",
                description = "Whether this MCP server is on.",
                valueSchema = ConfigSchema.Bool,
                risk = ConfigRisk.SENSITIVE,
                readable = ConfigReadable(ConfigValueFormatter.Bool),
                reader = { ConfigValue.Bool(server(forId)?.enabled ?: false) },
                writer = { v ->
                    val on = (v as? ConfigValue.Bool)?.value ?: throw ConfigError.TypeMismatch("boolean")
                    if (server(forId) == null) throw ConfigError.UnknownPath("mcp.$forId")
                    repo.setEnabled(forId, on)
                },
            ),
            stringField(forId, "url", "URL", "HTTP or SSE endpoint. Empty for a stdio server.") { it.url.orEmpty() },
            stringField(forId, "command", "Command", "Stdio command. Empty for an HTTP server.") { it.command.orEmpty() },
        )
    }

    override fun add(payload: ConfigValue): String {
        val created = serverFromPayload(payload)
        if (server(created.id) != null) throw ConfigError.InvalidValue("MCP server '${created.id}' already exists")
        if (!repo.add(created)) throw ConfigError.InvalidValue("MCP server id is required")
        return created.id
    }

    override fun remove(id: String) {
        if (server(id) == null) throw ConfigError.UnknownPath("mcp.$id")
        repo.delete(id)
    }

    override val readableSubjectFormat: String get() = "MCP server “%1\$@” – %2\$@"

    override fun entityLabel(id: String): String? = server(id)?.id

    override fun readableForAdd(payload: RedactedConfigValue): List<ReadableLine> {
        val d = (payload.value as? ConfigValue.Obj)?.value ?: return emptyList()
        val name = (d["id"] as? ConfigValue.Str)?.value ?: (d["name"] as? ConfigValue.Str)?.value ?: "?"
        return listOf(ReadableLine("Add MCP server “%@”", listOf(ReadableArg.Text(name))))
    }

    override fun readableForRemove(id: String): List<ReadableLine> =
        listOf(ReadableLine("Remove MCP server “%@”", listOf(ReadableArg.Text(id))))

    private fun server(id: String) = repo.servers.value.firstOrNull { it.id == id }

    private fun stringField(
        id: String,
        leaf: String,
        displayName: String,
        description: String,
        get: (MCPRepository.MCPServerConfig) -> String,
    ): ConfigField = ClosureField(
        path = "mcp.$id.$leaf",
        displayName = displayName,
        description = description,
        valueSchema = ConfigSchema.Str(maxLength = 2000),
        risk = ConfigRisk.SENSITIVE,
        readable = ConfigReadable(ConfigValueFormatter.Text(empty = "(empty)")),
        reader = { server(id)?.let { ConfigValue.Str(get(it)) } ?: ConfigValue.Null },
        writer = { v ->
            val text = (v as? ConfigValue.Str)?.value ?: throw ConfigError.TypeMismatch("string")
            val current = server(id) ?: throw ConfigError.UnknownPath("mcp.$id")
            val next = when (leaf) {
                "note" -> current.copy(note = text.ifEmpty { null })
                "url" -> current.copy(url = text.ifEmpty { null })
                "command" -> current.copy(command = text.ifEmpty { null })
                else -> current
            }
            repo.update(next)
        },
    )

    companion object {
        fun serverFromPayload(payload: ConfigValue): MCPRepository.MCPServerConfig {
            val d = (payload as? ConfigValue.Obj)?.value
                ?: throw ConfigError.TypeMismatch("object, e.g. {\"id\":\"docs\",\"url\":\"https://example.invalid/mcp\"}")
            fun str(key: String): String? = when (val v = d[key]) {
                null, ConfigValue.Null -> null
                is ConfigValue.Str -> v.value.trim().ifEmpty { null }
                else -> throw ConfigError.InvalidValue("$key must be a string")
            }
            val id = str("id") ?: str("name") ?: throw ConfigError.InvalidValue("id is required")
            val url = str("url")
            val command = str("command")
            if (url == null && command == null) throw ConfigError.InvalidValue("url or command is required")
            val enabled = when (val v = d["enabled"]) {
                null, ConfigValue.Null -> true
                is ConfigValue.Bool -> v.value
                else -> throw ConfigError.InvalidValue("enabled must be a boolean")
            }
            return MCPRepository.MCPServerConfig(
                id = id,
                note = str("note"),
                enabled = enabled,
                url = url,
                command = command,
                args = stringList(d["args"]),
                headers = stringMap(d["headers"]),
                env = stringMap(d["env"]),
            )
        }

        private fun stringList(v: ConfigValue?): List<String> = when (v) {
            null, ConfigValue.Null -> emptyList()
            is ConfigValue.Arr -> v.value.mapNotNull { (it as? ConfigValue.Str)?.value }
            is ConfigValue.Str -> v.value.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
            else -> throw ConfigError.InvalidValue("args must be an array of strings")
        }

        private fun stringMap(v: ConfigValue?): Map<String, String> = when (v) {
            null, ConfigValue.Null -> emptyMap()
            is ConfigValue.Obj -> v.value.mapNotNull { (k, item) ->
                val s = (item as? ConfigValue.Str)?.value ?: return@mapNotNull null
                k to s
            }.toMap()
            else -> throw ConfigError.InvalidValue("headers and env must be objects")
        }

        fun summaryField(repo: MCPRepository): ConfigField = ReadOnlyField(
            path = "mcp",
            displayName = "MCP servers",
            description = "Read-only list of MCP servers (id, enabled, url or command). Secrets are omitted.",
            valueSchema = ConfigSchema.Json,
            access = ConfigAccess.READONLY,
            readable = ConfigReadable.notWritable,
            reader = {
                ConfigValue.Arr(
                    repo.servers.value.map { s ->
                        ConfigValue.Obj(
                            linkedMapOf(
                                "id" to ConfigValue.Str(s.id),
                                "enabled" to ConfigValue.Bool(s.enabled),
                                "url" to ConfigValue.Str(s.url.orEmpty()),
                                "command" to ConfigValue.Str(s.command.orEmpty()),
                            ),
                        )
                    },
                )
            },
        )
    }
}
