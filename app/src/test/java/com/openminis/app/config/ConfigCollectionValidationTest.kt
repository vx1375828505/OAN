package com.ai.assistance.quro.config

import com.ai.assistance.quro.config.collections.GroupsCollection
import com.ai.assistance.quro.config.collections.ModelsCollection
import com.ai.assistance.quro.config.collections.ProvidersCollection
import com.ai.assistance.quro.config.collections.SubAgentsCollection
import com.ai.assistance.quro.data.model.SubAgentLimits
import com.ai.assistance.quro.data.repository.EnvVarRepository
import com.ai.assistance.quro.data.repository.ProviderRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files

/**
 * Pre-confirmation semantic validation: each collection's
 * [ConfigCollection.validateAdd] / [ConfigCollection.validateRemove]
 * must refuse what its add/remove would refuse at apply time, without
 * writing — judged against the planned batch state where the bridge
 * supplies it. Credentials here are fictional.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigCollectionValidationTest {

    private lateinit var repo: ProviderRepository
    private lateinit var envVars: EnvVarRepository
    private val secrets = HashMap<String, String>()

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        repo = ProviderRepository(app)
        val dir = Files.createTempDirectory("config-validation-env").toFile()
        envVars = EnvVarRepository(
            dir,
            object : EnvVarRepository.ValueStore {
                override fun get(key: String) = secrets[key]
                override fun put(key: String, value: String) {
                    secrets[key] = value
                }
                override fun remove(key: String) {
                    secrets.remove(key)
                }
            },
        )
    }

    private fun obj(vararg pairs: Pair<String, ConfigValue>): ConfigValue.Obj =
        ConfigValue.Obj(linkedMapOf(*pairs))

    private fun s(v: String) = ConfigValue.Str(v)

    private fun expectRefused(what: String, block: () -> Unit): String {
        try {
            block()
        } catch (e: ConfigError) {
            return e.message ?: ""
        }
        fail("$what was not refused")
        return ""
    }

    @Test
    fun `provider validateAdd resolves the env reference before confirmation`() {
        val providers = ProvidersCollection(repo, envVars)
        val payload = obj(
            "providerType" to s("openAI"),
            "label" to s("Validation Provider"),
            "apiKey" to s("\$\$MISSING_VALIDATION_KEY"),
        )
        val reason = expectRefused("missing env var") { providers.validateAdd(payload) }
        assertTrue(reason, reason.contains("MISSING_VALIDATION_KEY"))
        assertTrue("nothing was written", repo.instances.none { it.label == "Validation Provider" })

        // Present and non-empty: accepted. Removed earlier in the same
        // batch: refused again, it will not exist at apply time.
        envVars.add("MISSING_VALIDATION_KEY", "fictional-value")
        providers.validateAdd(payload)
        expectRefused("env var removed earlier in batch") {
            providers.validateAdd(
                payload,
                ConfigValidationContext(plannedEnvVarRemoves = setOf("MISSING_VALIDATION_KEY")),
            )
        }

        // Empty value refuses; a disabled variable is allowed (apply
        // resolves it to "" with a warning validation must not emit).
        envVars.add("EMPTY_VALIDATION_KEY", "")
        val emptyPayload = obj(
            "providerType" to s("openAI"),
            "label" to s("Empty Key Provider"),
            "apiKey" to s("\$\$EMPTY_VALIDATION_KEY"),
        )
        expectRefused("empty env var") { providers.validateAdd(emptyPayload) }
        val emptyId = envVars.entries.value.first { it.key == "EMPTY_VALIDATION_KEY" }.id
        envVars.setEnabled(emptyId, false)
        providers.validateAdd(emptyPayload)

        // Enum tokens and the unique label are semantic checks too.
        expectRefused("unknown providerType") {
            providers.validateAdd(obj("providerType" to s("nope"), "label" to s("X")))
        }
        expectRefused("unknown credentialType") {
            providers.validateAdd(
                obj(
                    "providerType" to s("openAI"),
                    "label" to s("X"),
                    "credentialType" to s("magic"),
                ),
            )
        }
        providers.add(
            obj("providerType" to s("openAI"), "label" to s("Taken Label")),
        )
        expectRefused("duplicate label") {
            providers.validateAdd(
                obj("providerType" to s("anthropic"), "label" to s("taken label")),
            )
        }
        expectRefused("provider remove") { providers.validateRemove("whatever") }
    }

    @Test
    fun `model validateAdd refuses a duplicate pair but not a batch re-add`() {
        val providers = ProvidersCollection(repo, envVars)
        val instanceId = providers.add(
            obj("providerType" to s("openAI"), "label" to s("Model Host")),
        )
        val models = ModelsCollection(repo)
        val payload = obj(
            "instance_id" to s(instanceId),
            "model_id" to s("validation-model-1"),
        )
        models.validateAdd(payload)
        val entryId = models.add(payload)

        val reason = expectRefused("duplicate pair") { models.validateAdd(payload) }
        assertTrue(reason, reason.contains("already_exists"))

        // Removed earlier in the same batch: the pair is free again.
        models.validateAdd(
            payload,
            ConfigValidationContext(plannedChildIds = models.childIds().toSet() - entryId),
        )

        expectRefused("unknown provider instance") {
            models.validateAdd(
                obj("instance_id" to s("no-such-instance"), "model_id" to s("m")),
            )
        }
        // The seeded entry is custom, so removing it validates; an
        // unknown id does not, unless this batch added it.
        models.validateRemove(entryId)
        expectRefused("unknown model remove") { models.validateRemove("no/such") }
        models.validateRemove(
            "batch/added",
            ConfigValidationContext(plannedChildIds = setOf("batch/added")),
        )
    }

    @Test
    fun `sub agent validateAdd enforces limits against the planned count`() {
        val subAgents = SubAgentsCollection(repo)
        val payload = obj(
            "name" to s("Validator"),
            "description" to s("Use when validating."),
        )
        subAgents.validateAdd(payload)
        val id = subAgents.add(payload)

        expectRefused("duplicate name") { subAgents.validateAdd(payload) }
        // The name is free again when this batch removes its holder.
        subAgents.validateAdd(
            payload,
            ConfigValidationContext(
                plannedChildIds = subAgents.childIds().toSet() - id,
            ),
        )

        val another = obj(
            "name" to s("Second Validator"),
            "description" to s("Use when validating twice."),
        )
        expectRefused("roster at the limit") {
            subAgents.validateAdd(
                another,
                ConfigValidationContext(plannedChildCount = SubAgentLimits.MAX_COUNT),
            )
        }
        // One planned removal makes room.
        subAgents.validateAdd(
            another,
            ConfigValidationContext(plannedChildCount = SubAgentLimits.MAX_COUNT - 1),
        )

        expectRefused("name too long") {
            subAgents.validateAdd(
                obj(
                    "name" to s("x".repeat(SubAgentLimits.NAME_MAX_LENGTH + 1)),
                    "description" to s("d"),
                ),
            )
        }
        expectRefused("unknown thinking token") {
            subAgents.validateAdd(
                obj(
                    "name" to s("Thinker"),
                    "description" to s("d"),
                    "thinking" to s("sideways"),
                ),
            )
        }
        expectRefused("built-in remove") { subAgents.validateRemove("general") }
        subAgents.validateRemove(id)
    }

    @Test
    fun `group validateAdd refuses unknown strategy tokens`() {
        val groups = GroupsCollection(repo)
        groups.validateAdd(obj("name" to s("Plain")))
        groups.validateAdd(
            obj(
                "name" to s("Balanced"),
                "strategy" to s("loadBalance"),
                "fallback_strategy" to s("always"),
                "default_thinking_level" to s("high"),
            ),
        )
        // Empty means default, and the iOS fallback spelling is kept.
        groups.validateAdd(
            obj(
                "name" to s("Defaults"),
                "strategy" to s(""),
                "fallback_strategy" to s("limited"),
            ),
        )
        val reason = expectRefused("unknown strategy") {
            groups.validateAdd(obj("name" to s("Typo"), "strategy" to s("roundRobin")))
        }
        assertTrue(reason, reason.contains("roundRobin"))
        expectRefused("unknown fallback strategy") {
            groups.validateAdd(
                obj("name" to s("Typo"), "fallback_strategy" to s("sometimes")),
            )
        }
        expectRefused("unknown thinking level") {
            groups.validateAdd(
                obj("name" to s("Typo"), "default_thinking_level" to s("deep")),
            )
        }
        assertEquals(
            "refused payloads wrote nothing",
            0,
            repo.config.value.modelGroups.size,
        )
        expectRefused("unknown group remove") { groups.validateRemove("no-such-group") }
    }
}
