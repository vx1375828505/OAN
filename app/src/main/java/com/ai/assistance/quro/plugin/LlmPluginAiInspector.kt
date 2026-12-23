package com.ai.assistance.quro.plugin

import android.content.Context
import com.ai.assistance.quro.data.model.LLMMessage
import com.ai.assistance.quro.data.model.ModelEntry
import com.ai.assistance.quro.data.model.ThinkingLevel
import com.ai.assistance.quro.data.repository.ProviderRepository
import com.ai.assistance.quro.provider.ProviderFactory
import org.json.JSONObject

/**
 * [T-oao-plugin-system] Main-AI compatibility reviewer using the user's configured
 * primary provider group (read-only metadata prompt, fail-closed JSON parser).
 */
class LlmPluginAiInspector(
    private val context: Context,
    private val providerRepository: ProviderRepository,
) : PluginAiInspector {

    override suspend fun inspect(
        manifest: PluginManifest,
        host: OaoHostEnvironment,
    ): AiInspectionOutcome {
        val candidate = selectPrimaryTextCandidate(providerRepository)
            ?: return AiInspectionOutcome.Uncertain("No available main AI model configured to verify compatibility.")
        val instance = providerRepository.instance(candidate.providerInstanceId)
            ?: return AiInspectionOutcome.Uncertain("Configured AI provider instance is unavailable.")
        val apiKey = providerRepository.requestCredential(instance)
            ?: return AiInspectionOutcome.Uncertain("Missing credential for the main AI model.")

        val provider = try {
            ProviderFactory.create(
                instance = instance,
                apiKey = apiKey,
                model = candidate.model,
                context = context,
                sessionId = ProviderFactory.oneOffSessionId(),
                overrides = candidate.overrides,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return AiInspectionOutcome.Uncertain("Could not initialize main AI client: ${e.message ?: e.javaClass.simpleName}")
        }

        val maxTokens = if (candidate.model.supportsReasoning == true) 2048 else 512
        val response = try {
            provider.sendMessage(
                messages = listOf(
                    LLMMessage(
                        role = LLMMessage.Role.USER,
                        content = buildUserPrompt(manifest, host),
                    ),
                ),
                systemPrompt = SYSTEM_PROMPT,
                maxTokens = maxTokens,
                temperature = null,
                thinkingLevel = ThinkingLevel.OFF,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return AiInspectionOutcome.Uncertain("Main AI inspection request failed: ${e.message ?: e.javaClass.simpleName}")
        }

        return parseAiResponse(response.text, manifest.summary)
    }

    companion object {
        internal const val SYSTEM_PROMPT =
            "You are OAO's plugin compatibility inspector. Inspect ONLY the provided read-only manifest metadata " +
                "against the host environment JSON. Determine strictly whether the plugin can run on this OAO Android host. " +
                "Do NOT reject a plugin because it is unrelated to novel writing (e.g. graphics, charts, utilities are allowed if compatible). " +
                "If compatibility is uncertain or cannot be verified from the metadata, set compatible=false and explain why. " +
                "Respond with valid JSON ONLY: {\"compatible\": true|false, \"summary\": \"short plain description\", \"reason\": \"reason if incompatible or empty\"}."

        internal fun buildUserPrompt(manifest: PluginManifest, host: OaoHostEnvironment): String {
            val payload = JSONObject().apply {
                put("host", host.toJson())
                put("pluginManifest", manifest.toJson())
            }
            return "Check compatibility for this .oaoplugin package metadata:\n$payload"
        }

        internal fun parseAiResponse(rawText: String, fallbackSummary: String): AiInspectionOutcome {
            val cleaned = stripMarkdownJsonFence(rawText)
            if (cleaned.isBlank()) {
                return AiInspectionOutcome.Uncertain("Main AI returned an empty compatibility response.")
            }
            val obj = runCatching { JSONObject(cleaned) }.getOrElse {
                return AiInspectionOutcome.Uncertain("Main AI returned unreadable compatibility output.")
            }
            if (!obj.has("compatible") || obj.opt("compatible") !is Boolean) {
                return AiInspectionOutcome.Uncertain("Main AI response did not confirm compatibility.")
            }
            val compatible = obj.getBoolean("compatible")
            val summary = obj.optString("summary", "").trim().ifEmpty { fallbackSummary }
            val reason = obj.optString("reason", "").trim()
            return if (compatible) {
                AiInspectionOutcome.Compatible(summary = summary)
            } else {
                AiInspectionOutcome.Incompatible(
                    reason = reason.ifEmpty { "Compatibility check did not pass." },
                    summary = summary,
                )
            }
        }

        internal fun stripMarkdownJsonFence(text: String): String {
            val trimmed = text.trim()
            if (!trimmed.startsWith("```")) return trimmed
            val withoutOpen = trimmed.removePrefix("```").substringAfter('\n', missingDelimiterValue = trimmed)
            return withoutOpen.substringBeforeLast("```", missingDelimiterValue = withoutOpen).trim()
        }

        internal fun selectPrimaryTextCandidate(repo: ProviderRepository): ModelEntry? {
            val config = repo.config.value
            val entriesById = config.modelEntries.associateBy { it.id }

            fun isUsable(entry: ModelEntry): Boolean {
                if (entry.isHidden) return false
                val inst = config.instances.find { it.id == entry.providerInstanceId } ?: return false
                if (!inst.isEnabled || !repo.hasAnyCredential(inst)) return false
                val outs = entry.model.outputModalities
                val outputsText = outs == null || outs.isEmpty() || outs.contains("text")
                val idLower = entry.model.id.lowercase()
                val nonChat = listOf("tts", "voiceclone", "voicedesign", "embedding", "embed-", "whisper", "image", "video")
                    .any { idLower.contains(it) }
                return outputsText && !nonChat
            }

            val primaryGroup = repo.defaultPrimaryGroupId?.let { repo.group(it) }
            if (primaryGroup != null) {
                primaryGroup.memberEntryIds
                    .mapNotNull { entriesById[it] }
                    .firstOrNull(::isUsable)
                    ?.let { return it }
            }
            return repo.allVisibleEntries().firstOrNull(::isUsable)
        }
    }
}
