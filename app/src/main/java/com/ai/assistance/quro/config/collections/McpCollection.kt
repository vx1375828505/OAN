package com.ai.assistance.quro.config.collections

import com.ai.assistance.quro.config.ConfigCollection
import com.ai.assistance.quro.config.ConfigError
import com.ai.assistance.quro.config.ConfigField
import com.ai.assistance.quro.config.ConfigRisk
import com.ai.assistance.quro.config.ConfigSchema
import com.ai.assistance.quro.config.ConfigValidationContext
import com.ai.assistance.quro.config.ConfigValue
import com.ai.assistance.quro.config.fields.ClosureField
import com.ai.assistance.quro.config.fields.ReadOnlyField
import com.ai.assistance.quro.config.readable.ConfigReadable
import com.ai.assistance.quro.config.readable.ConfigValueFormatter
import com.ai.assistance.quro.config.readable.ReadableArg
import com.ai.assistance.quro.config.readable.ReadableCore
import com.ai.assistance.quro.config.readable.ReadableLine
import com.ai.assistance.quro.config.readable.RedactedConfigValue
import com.ai.assistance.quro.data.repository.MCPRepository
import com.ai.assistance.quro.mcp.oauth.MCPOAuthConfig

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
        "MCP servers (Settings › MCP). Add with url or command after confirmation; header and env values are hidden. Browser sign-in stays in Settings › MCP; the steward cannot complete it and should send the user there."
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
                reader = { ConfigValue.Str(forId) },
            ),
            stringField(forId, "note", "Note", "Optional note.") { it.note.orEmpty() },
            ClosureField(
                path = "mcp.$forId.enabled",
                displayName = "Enabled",
                description = "Whether this MCP server is on.",
                valueSchema = ConfigSchema.Bool,
                risk = ConfigRisk.SENSITIVE,
                readable = ConfigReadable(ConfigValueFormatter.Bool()),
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

    /**
     * Validate an add payload WITHOUT writing: unknown keys, wrong types,
     * missing id, url/command exclusivity and a duplicate id all fail
     * here, so the bridge can refuse the whole batch before the
     * confirmation dialog instead of after an irreversible step in the
     * same batch has already landed. Returns the id the add would use.
     */
    override fun validateAdd(
        payload: ConfigValue,
        context: ConfigValidationContext,
    ): String {
        val created = serverFromPayload(payload)
        // A duplicate an earlier row of this batch removes may be
        // re-added; one added earlier in the batch is judged by the
        // bridge's planned ids, which this check cannot see.
        if (server(created.id) != null &&
            (context.plannedChildIds == null || created.id in context.plannedChildIds)
        ) {
            throw ConfigError.InvalidValue("MCP server '${created.id}' already exists")
        }
        return created.id
    }

    override fun validateRemove(id: String, context: ConfigValidationContext) {
        if (server(id) == null && context.plannedChildIds?.contains(id) != true) {
            throw ConfigError.UnknownPath("mcp.$id")
        }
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
        return listOf(
            ReadableLine(
                "Add MCP server “%@”",
                listOf(ReadableArg.Text(ConfigValue.redactSensitiveText(name))),
            ),
        )
    }

    override fun readableForRemove(id: String): List<ReadableLine> =
        listOf(
            ReadableLine(
                "Remove MCP server “%@”",
                listOf(ReadableArg.Text(ConfigValue.redactSensitiveText(id))),
            ),
        )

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
        readable = ConfigReadable(
            when (leaf) {
                // Query, fragment and user-info can carry tokens.
                "url" -> ConfigValueFormatter.Url(empty = "(empty)")
                // A command line or note can quote a credential; render
                // only the masked form in dialog and audit sentences.
                else -> ConfigValueFormatter.Custom { v ->
                    val raw = (v as? ConfigValue.Str)?.value.orEmpty()
                    if (raw.isEmpty()) {
                        ReadableArg.Key("(empty)")
                    } else {
                        ReadableArg.Text(
                            ReadableCore.quoted(ConfigValue.redactSensitiveText(raw), 40),
                        )
                    }
                }
            },
        ),
        reader = { server(id)?.let { ConfigValue.Str(get(it)) } ?: ConfigValue.Null },
        writer = { v ->
            val text = (v as? ConfigValue.Str)?.value ?: throw ConfigError.TypeMismatch("string")
            val current = server(id) ?: throw ConfigError.UnknownPath("mcp.$id")
            // A server is url XOR command (see serverFromPayload); a field
            // write must not leave both set. Clear the other transport in
            // the same batch first, or this write fails.
            if (leaf == "url" && text.isNotEmpty() && !current.command.isNullOrEmpty()) {
                throw ConfigError.InvalidValue(
                    "MCP server '$id' uses a command; clear mcp.$id.command before setting a url",
                )
            }
            if (leaf == "command" && text.isNotEmpty() && !current.url.isNullOrEmpty()) {
                throw ConfigError.InvalidValue(
                    "MCP server '$id' uses a url; clear mcp.$id.url before setting a command",
                )
            }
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
        private val PAYLOAD_KEYS = setOf(
            "id", "name", "note", "enabled", "url", "command", "args", "headers", "env",
            "startupTimeoutSeconds", "oauth",
        )
        private val OAUTH_KEYS = setOf(
            "mode", "clientId", "authorizationEndpoint", "tokenEndpoint", "scopes", "redirectURI",
        )
        private const val STARTUP_TIMEOUT_MIN = 1
        private const val STARTUP_TIMEOUT_MAX = 900

        /**
         * Build a server entry from an add payload. Every key the payload
         * carries is either applied or refused: a key this parser does not
         * know, or a value of the wrong type, fails the add instead of being
         * left out of the saved entry.
         */
        fun serverFromPayload(payload: ConfigValue): MCPRepository.MCPServerConfig {
            val d = (payload as? ConfigValue.Obj)?.value
                ?: throw ConfigError.TypeMismatch("object, e.g. {\"id\":\"docs\",\"url\":\"https://example.invalid/mcp\"}")
            val unknown = d.keys.filter { it !in PAYLOAD_KEYS }
            if (unknown.isNotEmpty()) {
                throw ConfigError.InvalidValue("unsupported key(s): ${unknown.sorted().joinToString(", ")}")
            }
            val id = str(d, "id") ?: str(d, "name") ?: throw ConfigError.InvalidValue("id is required")
            val url = str(d, "url")
            val command = str(d, "command")
            if (url == null && command == null) throw ConfigError.InvalidValue("url or command is required")
            if (url != null && command != null) throw ConfigError.InvalidValue("give url or command, not both")
            val enabled = when (val v = d["enabled"]) {
                null, ConfigValue.Null -> true
                is ConfigValue.Bool -> v.value
                else -> throw ConfigError.InvalidValue("enabled must be a boolean")
            }
            val args = stringList(d["args"])
            val headers = stringMap("headers", d["headers"])
            val env = stringMap("env", d["env"])
            val startupTimeout = parseStartupTimeout(d["startupTimeoutSeconds"])
            val oauth = parseOAuth(d["oauth"])
            if (command == null) {
                if (args.isNotEmpty()) throw ConfigError.InvalidValue("args apply to a command server only")
                if (env.isNotEmpty()) throw ConfigError.InvalidValue("env applies to a command server only")
                if (startupTimeout != null) {
                    throw ConfigError.InvalidValue("startupTimeoutSeconds applies to a command server only")
                }
            } else {
                if (headers.isNotEmpty()) throw ConfigError.InvalidValue("headers apply to a url server only")
                if (oauth != null) throw ConfigError.InvalidValue("oauth applies to a url server only")
            }
            return MCPRepository.MCPServerConfig(
                id = id,
                note = str(d, "note"),
                enabled = enabled,
                url = url,
                command = command,
                args = args,
                headers = headers,
                env = env,
                startupTimeoutSeconds = startupTimeout,
                oauth = oauth,
            )
        }

        private fun str(d: Map<String, ConfigValue>, key: String): String? = when (val v = d[key]) {
            null, ConfigValue.Null -> null
            is ConfigValue.Str -> v.value.trim().ifEmpty { null }
            else -> throw ConfigError.InvalidValue("$key must be a string")
        }

        private fun stringList(v: ConfigValue?): List<String> = when (v) {
            null, ConfigValue.Null -> emptyList()
            is ConfigValue.Arr -> v.value.map {
                (it as? ConfigValue.Str)?.value ?: throw ConfigError.InvalidValue("args must be an array of strings")
            }
            is ConfigValue.Str -> v.value.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
            else -> throw ConfigError.InvalidValue("args must be an array of strings")
        }

        private fun stringMap(key: String, v: ConfigValue?): Map<String, String> = when (v) {
            null, ConfigValue.Null -> emptyMap()
            is ConfigValue.Obj -> v.value.map { (k, item) ->
                val s = (item as? ConfigValue.Str)?.value
                    ?: throw ConfigError.InvalidValue("$key.$k must be a string")
                k to s
            }.toMap()
            else -> throw ConfigError.InvalidValue("$key must be an object of strings")
        }

        private fun parseStartupTimeout(v: ConfigValue?): Int? {
            val seconds = when (v) {
                null, ConfigValue.Null -> return null
                is ConfigValue.Int -> v.value
                else -> throw ConfigError.InvalidValue("startupTimeoutSeconds must be a whole number of seconds")
            }
            if (seconds !in STARTUP_TIMEOUT_MIN..STARTUP_TIMEOUT_MAX) {
                throw ConfigError.InvalidValue(
                    "startupTimeoutSeconds must be between $STARTUP_TIMEOUT_MIN and $STARTUP_TIMEOUT_MAX",
                )
            }
            return seconds
        }

        /**
         * The non-secret sign-in settings `minis-mcp-cli add --oauth-*` sends.
         * Only the manual (static) form is accepted here; the client secret
         * never travels in this payload.
         */
        private fun parseOAuth(v: ConfigValue?): MCPOAuthConfig? {
            val d = when (v) {
                null, ConfigValue.Null -> return null
                is ConfigValue.Obj -> v.value
                else -> throw ConfigError.InvalidValue("oauth must be an object")
            }
            val unknown = d.keys.filter { it !in OAUTH_KEYS }
            if (unknown.isNotEmpty()) {
                throw ConfigError.InvalidValue("unsupported oauth key(s): ${unknown.sorted().joinToString(", ")}")
            }
            val mode = str(d, "mode") ?: MCPOAuthConfig.MODE_STATIC
            if (mode != MCPOAuthConfig.MODE_STATIC) {
                throw ConfigError.InvalidValue("oauth.mode must be \"${MCPOAuthConfig.MODE_STATIC}\"")
            }
            fun required(key: String): String =
                str(d, key) ?: throw ConfigError.InvalidValue("oauth.$key is required")
            return MCPOAuthConfig(
                mode = mode,
                clientId = required("clientId"),
                authorizationEndpoint = required("authorizationEndpoint"),
                tokenEndpoint = required("tokenEndpoint"),
                scopes = str(d, "scopes"),
                redirectUri = str(d, "redirectURI"),
            )
        }

        fun summaryField(repo: MCPRepository): ConfigField = ReadOnlyField(
            path = "mcp",
            displayName = "MCP servers",
            description = "Read-only list of MCP servers (id, enabled, url or command). Secrets are omitted.",
            valueSchema = ConfigSchema.Json,
            reader = {
                ConfigValue.Arr(
                    repo.servers.value.map { s ->
                        // Embedded credentials in a stored url/command
                        // (userinfo, query token, flag value) never leave
                        // through this summary read.
                        ConfigValue.Obj(
                            linkedMapOf(
                                "id" to ConfigValue.Str(s.id),
                                "enabled" to ConfigValue.Bool(s.enabled),
                                "url" to ConfigValue.Str(s.url.orEmpty()),
                                "command" to ConfigValue.Str(s.command.orEmpty()),
                            ),
                        ).redactingSecrets()
                    },
                )
            },
        )
    }
}
