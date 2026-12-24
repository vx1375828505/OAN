package com.ai.assistance.quro.data

import com.ai.assistance.quro.data.db.toProviderConfig
import com.ai.assistance.quro.data.db.toSnapshot
import com.ai.assistance.quro.data.model.ProviderConfig
import com.ai.assistance.quro.data.model.SubAgentDefinition
import com.ai.assistance.quro.data.model.SubAgentLimits
import com.ai.assistance.quro.data.model.SubAgentRoster
import com.ai.assistance.quro.data.model.WritingAgentPresets
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-agent-presets] The six writing roles: what they contain, how they seed
 * into an existing roster, and that a user's edits and own agents survive.
 */
class WritingAgentPresetsTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun custom(id: String, name: String, sortOrder: Int) =
        SubAgentDefinition(id = id, name = name, description = "d", sortOrder = sortOrder)

    private val defaultRoster: List<SubAgentDefinition>
        get() = SubAgentRoster.normalize(emptyList())

    // ── Content ────────────────────────────────────────────────────────────────────

    @Test
    fun `there are exactly the six writing roles in display order`() {
        assertEquals(
            listOf("outline", "characters", "foreshadowing", "polish", "review", "consistency"),
            WritingAgentPresets.KEYS,
        )
        assertEquals(WritingAgentPresets.KEYS, WritingAgentPresets.PRESETS.map { it.key })
    }

    @Test
    fun `every preset fits the roster limits and is addressable`() {
        val names = mutableSetOf<String>()
        for (p in WritingAgentPresets.PRESETS) {
            assertTrue(p.key, p.name.isNotBlank() && p.name.length <= SubAgentLimits.NAME_MAX_LENGTH)
            assertTrue(p.key, p.description.isNotBlank() && p.description.length <= SubAgentLimits.DESCRIPTION_MAX_LENGTH)
            assertTrue(p.key, p.instructions.isNotBlank() && p.instructions.length <= SubAgentLimits.INSTRUCTIONS_MAX_LENGTH)
            assertTrue("wire name must be ASCII: ${p.name}", p.name.all { it.code < 128 })
            assertTrue("duplicate name ${p.name}", names.add(SubAgentRoster.nameKey(p.name)))
            assertEquals(WritingAgentPresets.ID_PREFIX + p.key, p.id)
        }
    }

    @Test
    fun `every preset keeps drafts on the draft branch and per-task asks out of the preset`() {
        for (p in WritingAgentPresets.PRESETS) {
            assertTrue(p.key, p.instructions.contains("草稿分支"))
            assertTrue(p.key, p.instructions.contains("不要写回"))
        }
    }

    // ── Seeding ─────────────────────────────────────────────────────────────────

    @Test
    fun `seeding a fresh roster puts the six roles right after the built-in`() {
        val result = WritingAgentPresets.seed(defaultRoster)
        assertEquals(WritingAgentPresets.KEYS, result.added)
        assertTrue(result.skipped.isEmpty())

        val roster = SubAgentRoster.normalize(result.roster)
        assertEquals(7, roster.size)
        assertEquals(SubAgentDefinition.BUILT_IN_ID, roster[0].id)
        assertEquals(WritingAgentPresets.KEYS, roster.drop(1).map { it.presetKey })
        roster.drop(1).forEach { assertFalse(it.name, it.isBuiltIn) }
        assertEquals((0 until 7).toList(), roster.map { it.sortOrder })
    }

    @Test
    fun `seeding twice adds nothing the second time`() {
        val once = WritingAgentPresets.seed(defaultRoster).roster
        val twice = WritingAgentPresets.seed(once)
        assertTrue(twice.added.isEmpty())
        assertEquals(once, twice.roster)
    }

    @Test
    fun `the user's own agents are kept and follow the presets`() {
        val roster = defaultRoster + custom("u1", "Translator", 1) + custom("u2", "Researcher", 2)
        val seeded = SubAgentRoster.normalize(WritingAgentPresets.seed(roster).roster)
        assertEquals(9, seeded.size)
        assertEquals(listOf("u1", "u2"), seeded.takeLast(2).map { it.id })
    }

    @Test
    fun `presets that do not fit are skipped and nothing of the user's is dropped`() {
        val customs = (1..8).map { custom("u$it", "Agent $it", it) }
        val result = WritingAgentPresets.seed(defaultRoster + customs)
        assertEquals(listOf("outline"), result.added)
        assertEquals(WritingAgentPresets.KEYS.drop(1), result.skipped)
        val roster = SubAgentRoster.normalize(result.roster)
        assertEquals(SubAgentLimits.MAX_COUNT, roster.size)
        assertTrue(customs.all { c -> roster.any { it.id == c.id } })
    }

    @Test
    fun `a preset whose name the user already uses is not added`() {
        val roster = defaultRoster + custom("mine", "outline", 1)
        val result = WritingAgentPresets.seed(roster)
        assertFalse(result.added.contains("outline"))
        assertTrue(result.skipped.contains("outline"))
        assertEquals(1, SubAgentRoster.normalize(result.roster).count { SubAgentRoster.nameKey(it.name) == "outline" })
    }

    @Test
    fun `a renamed preset still counts as present`() {
        val seeded = WritingAgentPresets.seed(defaultRoster).roster
            .map { if (it.presetKey == "polish") it.copy(name = "Line Editor") else it }
        val again = WritingAgentPresets.seed(seeded)
        assertTrue(again.added.isEmpty())
        assertEquals(1, again.roster.count { it.presetKey == "polish" })
    }

    // ── Editing ─────────────────────────────────────────────────────────────────

    @Test
    fun `restoring a default resets the text but keeps id, model and tools`() {
        val base = WritingAgentPresets.seed(defaultRoster).roster.first { it.presetKey == "review" }
        val edited = base.copy(
            name = "Harsh Editor",
            description = "changed",
            instructions = "changed",
            modelGroupId = "grp-1",
            allowedTools = listOf("novel_read"),
        )
        assertTrue(WritingAgentPresets.isModified(edited))

        val restored = WritingAgentPresets.restoreDefault(edited)
        assertNotNull(restored)
        val preset = WritingAgentPresets.preset("review")!!
        assertEquals(preset.name, restored!!.name)
        assertEquals(preset.description, restored.description)
        assertEquals(preset.instructions, restored.instructions)
        assertEquals(base.id, restored.id)
        assertEquals("grp-1", restored.modelGroupId)
        assertEquals(listOf("novel_read"), restored.allowedTools)
        assertFalse(WritingAgentPresets.isModified(restored))
    }

    @Test
    fun `restoring a default is refused when another agent holds the default name`() {
        val seeded = WritingAgentPresets.seed(defaultRoster).roster
        val review = seeded.first { it.presetKey == "review" }
        val defaultName = WritingAgentPresets.preset("review")!!.name
        val renamed = review.copy(name = "Harsh Editor")
        val squatter = custom("u1", defaultName.uppercase(), 99)
        val roster = seeded.map { if (it.id == review.id) renamed else it } + squatter

        assertEquals(
            WritingAgentPresets.Restore.NameTaken(defaultName),
            WritingAgentPresets.restoreDefault(renamed, roster),
        )

        val free = WritingAgentPresets.restoreDefault(renamed, roster - squatter)
        assertTrue(free is WritingAgentPresets.Restore.Done)
        assertEquals(defaultName, (free as WritingAgentPresets.Restore.Done).definition.name)

        // Its own unchanged name is not a clash with itself.
        assertTrue(WritingAgentPresets.restoreDefault(review, seeded) is WritingAgentPresets.Restore.Done)
        assertEquals(
            WritingAgentPresets.Restore.NotAPreset,
            WritingAgentPresets.restoreDefault(squatter, roster),
        )
    }

    @Test
    fun `seeding saves the roster in one locked step and refuses an unloaded config`() {
        val seeder = com.ai.assistance.quro.ProductionSources.read("data/repository/WritingAgentPresetSeeder.kt")
        assertTrue(seeder.contains("repo.changeSubAgentRoster {"))
        assertFalse(seeder.contains("upsertSubAgent"))
        assertFalse(seeder.contains("reorderSubAgents"))

        val repo = com.ai.assistance.quro.ProductionSources.read("data/repository/ProviderRepository.kt")
        val body = repo.substringAfter("fun <T> changeSubAgentRoster(").substringBefore("fun deleteSubAgent(")
        assertTrue(body.contains("synchronized(configLock)"))
        assertTrue(body.contains("check(_configLoaded.value)"))
        assertEquals(1, Regex("saveConfig\\(config\\)").findAll(body).count())
    }

    @Test
    fun `restore and modified ignore agents that are not presets`() {
        val mine = custom("u1", "Translator", 1)
        assertNull(WritingAgentPresets.restoreDefault(mine))
        assertFalse(WritingAgentPresets.isModified(mine))
    }

    @Test
    fun `presets are editable like any custom agent`() {
        val seeded = SubAgentRoster.normalize(WritingAgentPresets.seed(defaultRoster).roster)
        val edited = seeded.map {
            if (it.presetKey == "characters") it.copy(name = "Cast", description = "People", instructions = "x") else it
        }
        val roster = SubAgentRoster.normalize(edited)
        val cast = roster.first { it.presetKey == "characters" }
        assertEquals("Cast", cast.name)
        assertEquals("People", cast.description)
        assertEquals("x", cast.instructions)
        assertEquals(cast, SubAgentRoster.resolve("cast", roster))
    }

    // ── Persistence ─────────────────────────────────────────────────────────────

    @Test
    fun `the preset key survives the database round trip`() {
        val cfg = ProviderConfig()
        cfg.subAgents.addAll(WritingAgentPresets.seed(defaultRoster).roster)
        val restored = cfg.toSnapshot(json).toProviderConfig(json)
        assertEquals(
            WritingAgentPresets.KEYS,
            SubAgentRoster.normalize(restored.subAgents).mapNotNull { it.presetKey },
        )
    }

    @Test
    fun `a definition stored before presets existed decodes with no preset key`() {
        val legacy = """{"id":"a","name":"Researcher","description":"d"}"""
        val def = json.decodeFromString(SubAgentDefinition.serializer(), legacy)
        assertNull(def.presetKey)
    }
}
