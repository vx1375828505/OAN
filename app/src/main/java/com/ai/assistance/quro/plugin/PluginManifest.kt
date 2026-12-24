package com.ai.assistance.quro.plugin

import android.os.Build
import com.ai.assistance.quro.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * [T-oao-plugin-system] Metadata contract for `.oaoplugin` packages.
 *
 * A `.oaoplugin` archive is a ZIP containing `manifest.json` plus optional static
 * UI assets (`html` / `markdown` / graphics resources). Inspection only parses
 * `manifest.json` and ZIP entry names without extracting or executing plugin code.
 */
object PluginFormat {
    const val EXTENSION = "oaoplugin"
    const val EXTENSION_DOT = ".$EXTENSION"
    const val MANIFEST_FILE = "manifest.json"
    const val SUPPORTED_FORMAT_VERSION = 1
    const val MAX_ZIP_ENTRIES = 512
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_PACKAGE_BYTES = 32L * 1024L * 1024L

    // Only capabilities that actually exist. storage.plugin_sandbox is NOT
    // listed: the WebView sandbox disables DOM storage and no storage bridge
    // is implemented, so claiming it would install plugins that cannot work.
    val DEFAULT_HOST_CAPABILITIES: Set<String> = setOf(
        "ui.html",
        "ui.markdown",
        "ui.canvas2d",
        "ui.svg",
    )

    fun isSupportedFileName(fileName: String): Boolean {
        val clean = fileName.trim()
        return clean.isNotEmpty() && clean.lowercase().endsWith(EXTENSION_DOT)
    }

    fun isValidPluginId(id: String): Boolean =
        id.matches(Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")) && !id.contains("..")
}

enum class PluginEntryKind(val wireName: String, val hasDisplayUi: Boolean) {
    HTML("html", true),
    MARKDOWN("markdown", true),
    HEADLESS("headless", false);

    companion object {
        fun fromWire(raw: String?): PluginEntryKind? {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wireName == normalized }
        }
    }
}

data class PluginEntrySpec(
    val kind: PluginEntryKind,
    val path: String,
    val title: String,
    val icon: String = "extension",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind.wireName)
        put("path", path)
        put("title", title)
        put("icon", icon)
    }

    companion object {
        fun fromJson(obj: JSONObject?): PluginEntrySpec? {
            if (obj == null) return null
            val kind = PluginEntryKind.fromWire(obj.optString("kind", "")) ?: return null
            val path = obj.optString("path", "").trim()
            val title = obj.optString("title", "").trim()
            val icon = obj.optString("icon", "extension").trim().ifEmpty { "extension" }
            return PluginEntrySpec(kind = kind, path = path, title = title, icon = icon)
        }
    }
}

data class PluginCompatibilitySpec(
    val platforms: Set<String> = setOf("android"),
    val minOaoVersionCode: Int? = null,
    val maxOaoVersionCode: Int? = null,
    val minAndroidSdk: Int? = null,
    val maxAndroidSdk: Int? = null,
    val abis: Set<String> = emptySet(),
    val requiredCapabilities: Set<String> = emptySet(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("platforms", JSONArray(platforms.toList().sorted()))
        if (minOaoVersionCode != null) put("minOaoVersionCode", minOaoVersionCode)
        if (maxOaoVersionCode != null) put("maxOaoVersionCode", maxOaoVersionCode)
        if (minAndroidSdk != null) put("minAndroidSdk", minAndroidSdk)
        if (maxAndroidSdk != null) put("maxAndroidSdk", maxAndroidSdk)
        put("abis", JSONArray(abis.toList().sorted()))
        put("requiredCapabilities", JSONArray(requiredCapabilities.toList().sorted()))
    }

    companion object {
        fun fromJson(obj: JSONObject?): PluginCompatibilitySpec {
            if (obj == null) return PluginCompatibilitySpec(platforms = emptySet())
            return PluginCompatibilitySpec(
                platforms = readStringSet(obj.optJSONArray("platforms")).map { it.lowercase() }.toSet(),
                minOaoVersionCode = obj.optPositiveInt("minOaoVersionCode"),
                maxOaoVersionCode = obj.optPositiveInt("maxOaoVersionCode"),
                minAndroidSdk = obj.optPositiveInt("minAndroidSdk"),
                maxAndroidSdk = obj.optPositiveInt("maxAndroidSdk"),
                abis = readStringSet(obj.optJSONArray("abis")),
                requiredCapabilities = readStringSet(obj.optJSONArray("requiredCapabilities")),
            )
        }

        private fun readStringSet(array: JSONArray?): Set<String> {
            if (array == null) return emptySet()
            val out = LinkedHashSet<String>()
            for (i in 0 until array.length()) {
                val value = array.optString(i, "").trim()
                if (value.isNotEmpty()) out += value
            }
            return out
        }

        private fun JSONObject.optPositiveInt(key: String): Int? {
            if (!has(key) || isNull(key)) return null
            val raw = opt(key)
            val parsed = when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull()
                else -> null
            }
            return parsed?.takeIf { it > 0 }
        }
    }
}

data class PluginManifest(
    val formatVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val summary: String,
    val compatibility: PluginCompatibilitySpec,
    val entry: PluginEntrySpec? = null,
    val rawEntryKind: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("formatVersion", formatVersion)
        put("id", id)
        put("name", name)
        put("version", version)
        put("summary", summary)
        put("compatibility", compatibility.toJson())
        if (entry != null) put("entry", entry.toJson())
    }

    companion object {
        fun fromJson(rawJson: String): PluginManifest {
            val obj = JSONObject(rawJson)
            val entryObj = obj.optJSONObject("entry")
            val rawEntryKind = entryObj?.optString("kind", "")?.trim()?.takeIf { it.isNotEmpty() }
            val parsedEntry = PluginEntrySpec.fromJson(entryObj)
            return PluginManifest(
                formatVersion = obj.optInt("formatVersion", -1),
                id = obj.optString("id", "").trim(),
                name = obj.optString("name", "").trim(),
                version = obj.optString("version", "").trim(),
                summary = obj.optString("summary", "").trim(),
                compatibility = PluginCompatibilitySpec.fromJson(obj.optJSONObject("compatibility")),
                entry = parsedEntry,
                rawEntryKind = rawEntryKind,
            )
        }
    }
}

data class OaoHostEnvironment(
    val oaoVersionName: String,
    val oaoVersionCode: Int,
    val androidSdkInt: Int,
    val supportedAbis: Set<String>,
    val supportedCapabilities: Set<String> = PluginFormat.DEFAULT_HOST_CAPABILITIES,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("platform", "android")
        put("oaoVersionName", oaoVersionName)
        put("oaoVersionCode", oaoVersionCode)
        put("androidSdkInt", androidSdkInt)
        put("supportedAbis", JSONArray(supportedAbis.toList().sorted()))
        put("supportedCapabilities", JSONArray(supportedCapabilities.toList().sorted()))
    }

    companion object {
        fun fromRuntime(): OaoHostEnvironment = OaoHostEnvironment(
            oaoVersionName = BuildConfig.VERSION_NAME,
            oaoVersionCode = BuildConfig.VERSION_CODE,
            androidSdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.orEmpty().toSet(),
            supportedCapabilities = PluginFormat.DEFAULT_HOST_CAPABILITIES,
        )
    }
}
