package com.ai.assistance.quro.plugin

/**
 * [T-oao-plugin-system] Two-stage fail-closed compatibility checker.
 *
 * Stage 1 (deterministic static check): validates format version, manifest fields,
 * platform, OAO versionCode, Android SDK, CPU ABIs, required capabilities, and
 * declared entry file existence inside the archive.
 *
 * Stage 2 (main AI review): inspects ONLY read-only metadata against the current
 * OAO & device environment. The AI judges whether the plugin can run in OAO — NEVER
 * whether the plugin is related to novel writing. Any incompatible verdict or
 * uncertain / unreachable response fails closed (`available = false`).
 */
data class PluginCheckVerdict(
    val available: Boolean,
    val pluginId: String?,
    val pluginName: String,
    val pluginVersion: String?,
    val summary: String,
    val incompatibilityReasons: List<String> = emptyList(),
)

sealed class AiInspectionOutcome {
    data class Compatible(val summary: String = "") : AiInspectionOutcome()
    data class Incompatible(val reason: String, val summary: String = "") : AiInspectionOutcome()
    data class Uncertain(val reason: String) : AiInspectionOutcome()
}

fun interface PluginAiInspector {
    suspend fun inspect(manifest: PluginManifest, host: OaoHostEnvironment): AiInspectionOutcome
}

object PluginCompatibilityChecker {

    /**
     * Run deterministic metadata validation without executing plugin code.
     * Returns an empty list when all hard compatibility checks pass.
     */
    fun staticIssues(
        manifest: PluginManifest,
        entryPaths: Set<String>,
        host: OaoHostEnvironment,
    ): List<String> {
        val reasons = mutableListOf<String>()

        if (manifest.formatVersion != PluginFormat.SUPPORTED_FORMAT_VERSION) {
            reasons += "Unsupported format version: ${manifest.formatVersion} (supported: ${PluginFormat.SUPPORTED_FORMAT_VERSION})"
        }
        if (!PluginFormat.isValidPluginId(manifest.id)) {
            reasons += "Invalid or missing plugin id: '${manifest.id}'"
        }
        if (manifest.name.isBlank()) {
            reasons += "Missing plugin name in manifest.json"
        }
        if (manifest.version.isBlank()) {
            reasons += "Missing plugin version in manifest.json"
        }
        if (manifest.summary.isBlank()) {
            reasons += "Missing plugin description (summary) in manifest.json"
        }

        val compat = manifest.compatibility
        if (compat.platforms.isEmpty()) {
            reasons += "Missing supported platforms declaration"
        } else if ("android" !in compat.platforms) {
            reasons += "Unsupported platform: ${compat.platforms.joinToString(", ")} (requires android)"
        }

        compat.minOaoVersionCode?.let { minCode ->
            if (host.oaoVersionCode < minCode) {
                reasons += "Requires OAO build >= $minCode (current build: ${host.oaoVersionCode})"
            }
        }
        compat.maxOaoVersionCode?.let { maxCode ->
            if (host.oaoVersionCode > maxCode) {
                reasons += "Supports OAO build <= $maxCode (current build: ${host.oaoVersionCode})"
            }
        }
        compat.minAndroidSdk?.let { minSdk ->
            if (host.androidSdkInt < minSdk) {
                reasons += "Requires Android API >= $minSdk (current API: ${host.androidSdkInt})"
            }
        }
        compat.maxAndroidSdk?.let { maxSdk ->
            if (host.androidSdkInt > maxSdk) {
                reasons += "Supports Android API <= $maxSdk (current API: ${host.androidSdkInt})"
            }
        }

        if (compat.abis.isNotEmpty() && host.supportedAbis.none { it in compat.abis }) {
            reasons += "Incompatible CPU ABI: requires one of ${compat.abis.joinToString(", ")}"
        }

        val missingCaps = compat.requiredCapabilities.filterNot { it in host.supportedCapabilities }
        if (missingCaps.isNotEmpty()) {
            reasons += "Unsupported capabilities required: ${missingCaps.joinToString(", ")}"
        }

        if (manifest.rawEntryKind != null && manifest.entry == null) {
            reasons += "Unsupported entry kind: '${manifest.rawEntryKind}'"
        }

        val entry = manifest.entry
        if (entry == null) {
            if (manifest.rawEntryKind == null) {
                reasons += "Missing entry declaration in manifest.json"
            }
        } else {
            // Every entry kind (html, markdown, headless) must point at a real
            // file inside the package; otherwise the plugin installs but can
            // never run or display anything.
            val normalizedPath = PluginPackageReader.normalizeEntryPath(entry.path)
            if (normalizedPath == null) {
                reasons += "Invalid or unsafe entry path: '${entry.path}'"
            } else if (normalizedPath !in entryPaths) {
                reasons += "Declared entry file is missing from package: '$normalizedPath'"
            }
        }
        if ("storage.plugin_sandbox" in compat.requiredCapabilities) {
            reasons += "Unsupported capability required: storage.plugin_sandbox " +
                "(plugin storage is not implemented; DOM storage is disabled in the sandbox)"
        }

        return reasons
    }

    suspend fun evaluate(
        inspection: PluginPackageReader.PackageInspection,
        host: OaoHostEnvironment,
        aiInspector: PluginAiInspector,
    ): PluginCheckVerdict {
        return when (inspection) {
            is PluginPackageReader.PackageInspection.Invalid -> PluginCheckVerdict(
                available = false,
                pluginId = null,
                pluginName = inspection.fallbackName,
                pluginVersion = null,
                summary = inspection.summaryFallback,
                incompatibilityReasons = listOf(inspection.reasonDetail),
            )

            is PluginPackageReader.PackageInspection.Valid -> {
                val manifest = inspection.manifest
                val displayName = manifest.name.ifBlank { manifest.id.ifBlank { "plugin" } }
                val hardIssues = staticIssues(manifest, inspection.entryPaths, host)
                if (hardIssues.isNotEmpty()) {
                    return PluginCheckVerdict(
                        available = false,
                        pluginId = manifest.id.takeIf { it.isNotBlank() },
                        pluginName = displayName,
                        pluginVersion = manifest.version.takeIf { it.isNotBlank() },
                        summary = manifest.summary,
                        incompatibilityReasons = hardIssues,
                    )
                }

                val outcome = try {
                    aiInspector.inspect(manifest, host)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AiInspectionOutcome.Uncertain(
                        "Unable to confirm compatibility via main AI: ${e.message ?: e.javaClass.simpleName}",
                    )
                }

                when (outcome) {
                    is AiInspectionOutcome.Compatible -> PluginCheckVerdict(
                        available = true,
                        pluginId = manifest.id,
                        pluginName = displayName,
                        pluginVersion = manifest.version,
                        summary = outcome.summary.trim().ifEmpty { manifest.summary },
                        incompatibilityReasons = emptyList(),
                    )

                    is AiInspectionOutcome.Incompatible -> PluginCheckVerdict(
                        available = false,
                        pluginId = manifest.id,
                        pluginName = displayName,
                        pluginVersion = manifest.version,
                        summary = outcome.summary.trim().ifEmpty { manifest.summary },
                        incompatibilityReasons = listOf(
                            outcome.reason.trim().ifEmpty { "Reported incompatible by main AI." },
                        ),
                    )

                    is AiInspectionOutcome.Uncertain -> PluginCheckVerdict(
                        available = false,
                        pluginId = manifest.id,
                        pluginName = displayName,
                        pluginVersion = manifest.version,
                        summary = manifest.summary,
                        incompatibilityReasons = listOf(
                            outcome.reason.trim().ifEmpty { "Compatibility could not be confirmed." },
                        ),
                    )
                }
            }
        }
    }
}
