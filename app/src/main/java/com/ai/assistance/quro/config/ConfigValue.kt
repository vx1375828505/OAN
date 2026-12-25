package com.ai.assistance.quro.config

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * JSON-serializable union covering every value type a [ConfigField] can
 * hold. Mirrors iOS `ConfigValue` (Shared/Config/ConfigField.swift).
 *
 * The CLI bridge encodes/decodes these as JSON; the confirm dialog
 * renders them via [displayString]; the audit log persists them as JSON
 * text in the `old_value` / `new_value` columns.
 */
sealed class ConfigValue {
    data class Bool(val value: Boolean) : ConfigValue()
    data class Int(val value: kotlin.Int) : ConfigValue()
    data class Double(val value: kotlin.Double) : ConfigValue()
    data class Str(val value: String) : ConfigValue()
    data class Arr(val value: List<ConfigValue>) : ConfigValue()
    data class Obj(val value: Map<String, ConfigValue>) : ConfigValue()
    object Null : ConfigValue()

    /**
     * Compact human-readable rendering used by the confirm dialog and
     * `--help` examples. Long strings are truncated; arrays/objects show
     * their JSON form. Mirrors iOS `displayString`.
     */
    val displayString: String
        get() = when (this) {
            is Bool -> if (value) "true" else "false"
            is Int -> value.toString()
            is Double -> value.toString()
            is Str -> {
                if (value.length > 80) {
                    "\"${value.take(60)}…${value.takeLast(15)}\""
                } else {
                    "\"$value\""
                }
            }
            is Arr, is Obj -> jsonString()
            Null -> "null"
        }

    /**
     * Returns a copy with every credential masked, whatever shape it
     * arrived in. A value under a sensitive key ([isSensitiveKey]) is
     * masked whole — string, number, boolean, array or object alike —
     * because a malformed payload must not smuggle a secret past the
     * confirmation sheet or the audit log just by using the wrong type.
     * `headers` / `env` values are masked at any shape too (object,
     * array, nested object, bare string). Only a full valid env
     * reference (`$$NAME`, [isEnvReference]) and empty / null values
     * pass through: `$$not-a-valid-ref!` is a literal secret, not a
     * pointer. Every other string still goes through
     * [redactSensitiveText] so credentials embedded in a URL, command,
     * args or note are masked without hiding the non-secret remainder.
     *
     * Apply this to add-payload / audit-row JSON when the path resolves to a
     * collection that may contain credentials. The real (un-redacted) value
     * still reaches the collection's `add()` so it can persist the secret to
     * the encrypted store; only the displayed / audit-logged copy is masked.
     */
    fun redactingSecrets(): ConfigValue = when (this) {
        is Obj -> {
            val out = LinkedHashMap<String, ConfigValue>(value.size)
            for ((k, v) in value) {
                out[k] = when {
                    isSensitiveKey(k) -> maskSecretValue(v)
                    k.equals("headers", ignoreCase = true) ||
                        k.equals("env", ignoreCase = true) -> maskSecretContainer(v)
                    else -> v.redactingSecrets()
                }
            }
            Obj(out)
        }
        is Arr -> Arr(redactArray(value))
        is Str -> Str(redactSensitiveText(value))
        else -> this
    }

    /** Args-style arrays: the element after a credential flag is the secret. */
    private fun redactArray(items: List<ConfigValue>): List<ConfigValue> {
        val out = ArrayList<ConfigValue>(items.size)
        var maskNext = false
        for (item in items) {
            when {
                maskNext -> {
                    out.add(maskSecretValue(item))
                    maskNext = false
                }
                item is Str && isSensitiveFlag(item.value) -> {
                    out.add(item)
                    maskNext = true
                }
                else -> out.add(item.redactingSecrets())
            }
        }
        return out
    }

    /** JSON-text representation suitable for storing in audit rows. */
    fun jsonString(): String = toJsonAny().let { any ->
        when (any) {
            JSONObject.NULL -> "null"
            is JSONObject -> any.toString()
            is JSONArray -> any.toString()
            is String -> JSONObject.quote(any)
            else -> any.toString()
        }
    }

    /** Recursively convert to a JSON-compatible Any (JSONObject/JSONArray/primitive/null). */
    private fun toJsonAny(): Any = when (this) {
        is Bool -> value
        is Int -> value
        is Double -> value
        is Str -> value
        is Arr -> JSONArray().also { arr ->
            for (v in value) {
                val a = v.toJsonAny()
                if (a === JSONObject.NULL) arr.put(JSONObject.NULL) else arr.put(a)
            }
        }
        is Obj -> JSONObject().also { obj ->
            for ((k, v) in value) {
                val a = v.toJsonAny()
                obj.put(k, if (a === JSONObject.NULL) JSONObject.NULL else a)
            }
        }
        Null -> JSONObject.NULL
    }

    companion object {
        /**
         * Object keys whose values are credential-sensitive and must be
         * masked in any audit / display / confirm-sheet surface. Mirrors
         * iOS `ConfigValue.secretObjectKeys`. Used by [redactingSecrets].
         */
        val SECRET_KEYS: Set<String> = setOf(
            "apiKey", "oauthToken", "manualOAuthToken",
            // [FEAT-261021-03] Proxy passwords and the Tailscale auth key.
            "password", "authKey",
        )

        /** The fixed mask shown wherever a credential would otherwise appear. */
        const val REDACTED: String = "••• (hidden)"

        // The real env-reference grammar, matching ProvidersCollection's
        // resolver: the WHOLE value is `$$NAME`. Anything else starting
        // with `$$` is a literal and must be masked like any secret.
        private val ENV_REF_REGEX = Regex("^\\$\\$[A-Za-z_][A-Za-z0-9_]*$")

        /** True only for a full valid `$$NAME` env reference. */
        fun isEnvReference(s: String): Boolean = ENV_REF_REGEX.matches(s)

        /**
         * True when an object key names a credential, in any spelling
         * (`apiKey`, `api_key`, `API-KEY`, `accessToken`, `clientSecret`,
         * …). Endpoint keys such as `tokenEndpoint` and type keys such as
         * `credentialType` are not credentials and stay visible.
         */
        fun isSensitiveKey(key: String): Boolean {
            val n = key.lowercase().filter { it.isLetterOrDigit() }
            if (n in SENSITIVE_KEYS_NORMALIZED) return true
            return n.endsWith("token") || n.endsWith("secret") ||
                n.endsWith("password") || n.endsWith("apikey")
        }

        private val SENSITIVE_KEYS_NORMALIZED: Set<String> = setOf(
            "apikey", "oauthtoken", "manualoauthtoken", "password", "passwd",
            "authkey", "token", "accesstoken", "refreshtoken", "idtoken",
            "secret", "clientsecret", "authorization", "privatekey",
            "credential", "credentials", "cookie", "setcookie",
            "sessiontoken", "bearertoken", "signingkey", "encryptionkey",
            "xapikey", "accesskey",
        )

        /**
         * Mask a credential value of ANY shape. Empty strings and null
         * carry no secret and stay as they are (clearing a credential
         * still reads as clearing it); a valid `$$NAME` reference is a
         * pointer, not the secret. Everything else — including numbers,
         * booleans, arrays and objects — collapses to [REDACTED].
         */
        fun maskSecretValue(v: ConfigValue): ConfigValue = when (v) {
            is Str -> if (v.value.isEmpty() || isEnvReference(v.value)) v else Str(REDACTED)
            Null -> Null
            else -> Str(REDACTED)
        }

        /**
         * Mask a `headers` / `env` container of ANY shape: every entry of
         * an object, every element of an array (including nested objects),
         * or a bare scalar. Valid env references and empty values survive.
         */
        fun maskSecretContainer(v: ConfigValue): ConfigValue = when (v) {
            is Obj -> Obj(LinkedHashMap<String, ConfigValue>(v.value.size).also { out ->
                for ((k, item) in v.value) out[k] = maskSecretValue(item)
            })
            is Arr -> Arr(v.value.map { maskSecretValue(it) })
            else -> maskSecretValue(v)
        }

        private val SENSITIVE_FLAGS: Set<String> = setOf(
            "--api-key", "--apikey", "--token", "--access-token",
            "--refresh-token", "--password", "--passwd", "--secret",
            "--client-secret", "--auth", "--authorization", "--auth-key",
            "--private-key", "bearer", "basic",
        )

        private fun isSensitiveFlag(s: String): Boolean =
            s.trim().lowercase() in SENSITIVE_FLAGS

        private val URL_REGEX = Regex("https?://[^\\s\"'<>\\]]+")
        private val BEARER_REGEX =
            Regex("(?i)\\b(Bearer|Basic)\\s+([A-Za-z0-9._~+/=-]{4,})")
        private val FLAG_VALUE_REGEX = Regex(
            "(?i)(--(?:api[_-]?key|access[_-]?token|refresh[_-]?token|token|password|passwd|secret|client[_-]?secret|auth|authorization|auth[_-]?key|private[_-]?key))(\\s+|=)(\"[^\"]*\"|'[^']*'|\\S+)",
        )
        private val ASSIGNMENT_REGEX = Regex(
            "(?i)(?<![A-Za-z0-9_-])((?:[A-Za-z0-9]+[_-])*(?:api[_-]?key|access[_-]?key|access[_-]?token|refresh[_-]?token|id[_-]?token|auth[_-]?key|client[_-]?secret|private[_-]?key|password|passwd|secret|token|authorization|cookie))(\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,;]+)",
        )
        private val IS_ASSIGNMENT_REGEX = Regex(
            "(?i)\\b(api[_-]?key|api\\s+key|access[_-]?token|password|passwd|secret|token|authorization)\\s+is\\s+(\"[^\"]*\"|'[^']*'|\\S+)",
        )
        private val KNOWN_TOKEN_REGEX = Regex(
            "\\b(?:sk-ant-[A-Za-z0-9_-]{8,}|sk-[A-Za-z0-9_-]{16,}|ghp_[A-Za-z0-9]{20,}|gho_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{16,}|xox[baprs]-[A-Za-z0-9-]{10,}|AKIA[0-9A-Z]{16}|AIza[A-Za-z0-9_-]{20,}|eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,})\\b",
        )

        /**
         * Mask credentials embedded in free text — an MCP `url` with
         * userinfo or a secret query parameter, a `command` / `args`
         * token, a `note` quoting a key — while keeping the non-secret
         * remainder readable (scheme, host, path, ordinary parameters,
         * the rest of the sentence). A valid `$$NAME` reference is a
         * pointer and is left alone.
         */
        fun redactSensitiveText(text: String): String {
            if (text.isEmpty() || isEnvReference(text)) return text
            var out = URL_REGEX.replace(text) { redactUrl(it.value) }
            out = BEARER_REGEX.replace(out) { m -> "${m.groupValues[1]} •••" }
            out = FLAG_VALUE_REGEX.replace(out) { m ->
                val raw = m.groupValues[3].trim('"', '\'')
                // Already masked by redactUrl above: the value group
                // runs to the next whitespace, so it also spans the
                // `&transport=sse` after `?token=•••`. Re-masking would
                // swallow those readable parameters; leave it alone.
                if (isEnvReference(raw) || raw.startsWith("•••")) m.value
                else "${m.groupValues[1]}${m.groupValues[2]}•••"
            }
            out = ASSIGNMENT_REGEX.replace(out) { m ->
                val raw = m.groupValues[3].trim('"', '\'')
                if (isEnvReference(raw) || raw.startsWith("•••")) m.value
                else "${m.groupValues[1]}${m.groupValues[2]}•••"
            }
            out = IS_ASSIGNMENT_REGEX.replace(out) { m ->
                val raw = m.groupValues[2].trim('"', '\'')
                if (isEnvReference(raw) || raw.startsWith("•••")) m.value
                else "${m.groupValues[1]} is •••"
            }
            out = KNOWN_TOKEN_REGEX.replace(out, "•••")
            return out
        }

        /** Mask userinfo passwords and secret query/fragment parameters in one URL. */
        private fun redactUrl(url: String): String {
            val schemeEnd = url.indexOf("://")
            if (schemeEnd < 0) return url
            var rest = url.substring(schemeEnd + 3)
            var fragment = ""
            val hash = rest.indexOf('#')
            if (hash >= 0) {
                fragment = rest.substring(hash + 1)
                rest = rest.substring(0, hash)
            }
            var query = ""
            val q = rest.indexOf('?')
            if (q >= 0) {
                query = rest.substring(q + 1)
                rest = rest.substring(0, q)
            }
            val slash = rest.indexOf('/')
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            val path = if (slash >= 0) rest.substring(slash) else ""
            val maskedAuthority = run {
                val at = authority.lastIndexOf('@')
                if (at < 0) return@run authority
                val userinfo = authority.substring(0, at)
                val host = authority.substring(at + 1)
                val colon = userinfo.indexOf(':')
                when {
                    colon >= 0 -> {
                        val user = userinfo.substring(0, colon)
                        val pass = userinfo.substring(colon + 1)
                        if (pass.isEmpty() || isEnvReference(pass)) authority
                        else "$user:•••@$host"
                    }
                    // Token-only userinfo (https://TOKEN@host): a long
                    // opaque component is a credential, not a user name.
                    userinfo.length >= 16 && !isEnvReference(userinfo) -> "•••@$host"
                    else -> authority
                }
            }
            val sb = StringBuilder()
            sb.append(url.substring(0, schemeEnd + 3)).append(maskedAuthority).append(path)
            if (query.isNotEmpty()) sb.append('?').append(redactParams(query))
            if (fragment.isNotEmpty()) {
                sb.append('#')
                sb.append(if ('=' in fragment) redactParams(fragment) else fragment)
            }
            return sb.toString()
        }

        private fun redactParams(params: String): String =
            params.split('&').joinToString("&") { pair ->
                val eq = pair.indexOf('=')
                if (eq < 0) return@joinToString pair
                val name = pair.substring(0, eq)
                val value = pair.substring(eq + 1)
                val sensitive = isSensitiveKey(name) ||
                    name.lowercase() in setOf("key", "sig", "signature", "code", "auth", "session") ||
                    KNOWN_TOKEN_REGEX.containsMatchIn(value)
                if (sensitive && value.isNotEmpty() && !isEnvReference(value)) "$name=•••" else pair
            }

        private val CAPTION_ASSIGNMENT_REGEX = Regex(
            "(?i)\\b(api[_-]?key|access[_-]?token|password|passwd|secret|token|authorization)\\s+(?:is\\s+)?(\\S+)",
        )

        /**
         * A caption safe for the lock-screen notification and the audit
         * log: embedded credentials masked, long opaque tokens masked,
         * whitespace flattened, truncated to [maxLength]. Ordinary
         * captions ("Update multi-model writing workflow: …") pass
         * through unchanged apart from the length cap.
         */
        fun sanitizeCaption(text: String, maxLength: kotlin.Int = 120): String {
            var flat = redactSensitiveText(text).replace(Regex("\\s+"), " ").trim()
            flat = CAPTION_ASSIGNMENT_REGEX.replace(flat) { m ->
                if (isEnvReference(m.groupValues[2]) ||
                    m.groupValues[2].startsWith("•••")
                ) {
                    m.value
                } else {
                    "${m.groupValues[1]} •••"
                }
            }
            flat = flat.split(' ').joinToString(" ") { token ->
                if (looksLikeSecretToken(token)) "•••" else token
            }
            if (flat.length <= maxLength) return flat
            return flat.take((maxLength - 1).coerceAtLeast(0)).trimEnd() + "…"
        }

        private fun looksLikeSecretToken(token: String): Boolean {
            val core = token.trim('"', '\'', '(', ')', '[', ']', ',', ';', ':')
            if (core.length < 32) return false
            if (core.startsWith("/") || core.contains("://")) return false
            if (isEnvReference(core)) return false
            if (core.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return true
            val base64ish = core.all { it.isLetterOrDigit() || it in "+/=_-" }
            return base64ish && core.any { it.isDigit() } &&
                core.any { it.isUpperCase() } && core.any { it.isLowerCase() }
        }

        /**
         * Parse a JSON string into a ConfigValue. Returns null on malformed JSON.
         *
         * [T-container-network-dns] Null also when text is left over after the
         * first value. org.json reads an UNQUOTED value only up to the first
         * `, : ; = # [ ] { } /`, so `set network.dnsCustomServers
         * 223.5.5.5,8.8.8.8` used to store "223.5.5.5" and drop the rest, an
         * unquoted IPv6 address kept only what came before its first `:`, and
         * an unquoted URL kept "https". A silent partial write is worse than
         * an error, so the whole input must be one value; a quoted string or
         * an unquoted single word still works as before.
         */
        fun decode(json: String): ConfigValue? = try {
            val tokener = JSONTokener(json)
            val value = tokener.nextValue()
            if (tokener.nextClean() != 0.toChar()) null else fromJsonAny(value)
        } catch (_: Throwable) {
            null
        }

        private fun fromJsonAny(any: Any?): ConfigValue = when (any) {
            null, JSONObject.NULL -> Null
            is Boolean -> Bool(any)
            is kotlin.Int -> Int(any)
            is Long -> {
                if (any in kotlin.Int.MIN_VALUE.toLong()..kotlin.Int.MAX_VALUE.toLong()) Int(any.toInt())
                else Double(any.toDouble())
            }
            is kotlin.Double, is Float -> Double((any as Number).toDouble())
            is String -> Str(any)
            is JSONArray -> {
                val out = ArrayList<ConfigValue>(any.length())
                for (i in 0 until any.length()) out.add(fromJsonAny(any.opt(i)))
                Arr(out)
            }
            is JSONObject -> {
                val out = LinkedHashMap<String, ConfigValue>(any.length())
                val keys = any.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = fromJsonAny(any.opt(k))
                }
                Obj(out)
            }
            else -> Null
        }
    }
}
