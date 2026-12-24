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

    @Test
    fun `review and consistency are read-only by tool allowlist, not just by prompt`() {
        for (key in listOf("review", "consistency")) {
            val preset = WritingAgentPresets.preset(key)!!
            assertEquals(key, WritingAgentPresets.READ_ONLY_TOOLS, preset.allowedTools)
            assertTrue(preset.allowedTools.size <= SubAgentLimits.MAX_ALLOWED_TOOLS)
        }
        // The writing presets keep their unrestricted tool set.
        for (key in listOf("outline", "characters", "foreshadowing", "polish")) {
            assertTrue(key, WritingAgentPresets.preset(key)!!.allowedTools.isEmpty())
        }
        // Every allowlisted name is a real tool, and none of them can write
        // files or config or execute shell. novel_write and novel_lexicon
        // are excluded even though they have read actions: the former also
        // writes chapters, the latter appends to a ledger file.
        val realTools = com.ai.assistance.quro.tools.AgentTools.allToolNames()
        assertTrue(realTools.containsAll(WritingAgentPresets.READ_ONLY_TOOLS))
        val writers = listOf(
            "shell_execute", "browser_use", "subagent_task",
            "file_write", "file_edit", "novel_write", "novel_polish",
            "novel_lexicon", "novel_memory_save", "novel_memory_link",
            "novel_relation_graph", "memory_write",
        )
        assertTrue(WritingAgentPresets.READ_ONLY_TOOLS.none { it in writers })
        assertTrue(WritingAgentPresets.READ_ONLY_TOOLS.containsAll(listOf("file_read", "novel_review")))
    }

    @Test
    fun `a read-only preset's schema holds no writer even with a write grant`() {
        val names = com.ai.assistance.quro.tools.AgentTools.makeAgentTools(
            isHelper = true,
            allowedTools = WritingAgentPresets.READ_ONLY_TOOLS,
            helperWritePaths = listOf("/var/minis/mounts/book"),
        ).map { it.name }
        // request_tools is appended to every helper after the allowlist
        // filter; it only asks the lead for access.
        assertEquals(
            (WritingAgentPresets.READ_ONLY_TOOLS + "request_tools").toSet(),
            names.toSet(),
        )
    }

    @Test
    fun `existing unrestricted read-only entries gain the allowlist once`() {
        val seeded = WritingAgentPresets.seed(defaultRoster).roster
        // Simulate a roster seeded before the allowlist existed, with the
        // user having renamed review and chosen tools for consistency.
        val legacy = seeded.map {
            when (it.presetKey) {
                "review" -> it.copy(name = "Harsh Editor", allowedTools = emptyList())
                "consistency" -> it.copy(allowedTools = listOf("file_read"))
                else -> it
            }
        } + custom("u1", "Translator", 99)
        val migrated = WritingAgentPresets.applyReadOnlyPresetTools(legacy)
        assertEquals(
            WritingAgentPresets.READ_ONLY_TOOLS,
            migrated.first { it.presetKey == "review" }.allowedTools,
        )
        assertEquals("Harsh Editor", migrated.first { it.presetKey == "review" }.name)
        // A tool list the user chose, the writing presets and the user's
        // own agents are left exactly as they were.
        assertEquals(listOf("file_read"), migrated.first { it.presetKey == "consistency" }.allowedTools)
        assertTrue(migrated.first { it.presetKey == "polish" }.allowedTools.isEmpty())
        assertTrue(migrated.first { it.id == "u1" }.allowedTools.isEmpty())
        // Idempotent: a second pass changes nothing.
        assertEquals(migrated, WritingAgentPresets.applyReadOnlyPresetTools(migrated))
    }

    @Test
    fun `seeded review and consistency entries carry the read-only allowlist`() {
        val roster = WritingAgentPresets.seed(defaultRoster).roster
        for (key in listOf("review", "consistency")) {
            assertEquals(
                WritingAgentPresets.READ_ONLY_TOOLS,
                roster.first { it.presetKey == key }.allowedTools,
            )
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

    @Test
    fun `presets skipped for a full roster backfill when slots free up`() {
        val customs = (1..8).map { custom("u$it", "Agent $it", it) }
        val first = WritingAgentPresets.seed(defaultRoster + customs)
        assertEquals(listOf("outline"), first.added)
        val pending = first.skipped.toSet()
        assertEquals(WritingAgentPresets.KEYS.drop(1).toSet(), pending)

        // Still full: a backfill attempt adds nothing and keeps them pending.
        val stillFull = WritingAgentPresets.seed(first.roster, pending)
        assertTrue(stillFull.added.isEmpty())
        assertEquals(first.skipped, stillFull.skipped)

        // The user deletes three of their own agents; the next launch
        // backfills three pending presets and keeps the rest pending.
        val freed = first.roster.filter { it.id !in listOf("u6", "u7", "u8") }
        val backfilled = WritingAgentPresets.seed(freed, pending)
        assertEquals(listOf("characters", "foreshadowing", "polish"), backfilled.added)
        assertEquals(listOf("review", "consistency"), backfilled.skipped)
        val roster = SubAgentRoster.normalize(backfilled.roster)
        assertEquals(SubAgentLimits.MAX_COUNT, roster.size)
        assertEquals(1, roster.count { it.presetKey == "outline" })
        assertTrue((1..5).all { n -> roster.any { it.id == "u$n" } })
        // Backfilled presets sit after the preset already present, ahead of
        // the user's agents, with dense order.
        assertEquals(
            listOf("outline", "characters", "foreshadowing", "polish"),
            roster.mapNotNull { it.presetKey },
        )
        assertEquals((0 until roster.size).toList(), roster.map { it.sortOrder })
    }

    @Test
    fun `a preset skipped for a name clash backfills once the name is released`() {
        val roster = defaultRoster + custom("mine", "Reviewer", 1)
        val first = WritingAgentPresets.seed(roster)
        assertEquals(listOf("review"), first.skipped)

        val renamed = first.roster.map { if (it.id == "mine") it.copy(name = "My Editor") else it }
        val backfilled = WritingAgentPresets.seed(renamed, first.skipped.toSet())
        assertEquals(listOf("review"), backfilled.added)
        assertTrue(backfilled.skipped.isEmpty())
        val review = backfilled.roster.first { it.presetKey == "review" }
        assertEquals(WritingAgentPresets.READ_ONLY_TOOLS, review.allowedTools)
        assertTrue(backfilled.roster.any { it.id == "mine" && it.name == "My Editor" })
    }

    @Test
    fun `backfill does not resurrect a preset the user deleted`() {
        val customs = (1..8).map { custom("u$it", "Agent $it", it) }
        val first = WritingAgentPresets.seed(defaultRoster + customs)
        // Outline was seeded, then deleted by the user. It is not in the
        // pending set, so backfilling the pending presets must not bring
        // it back even though its slot is now free.
        val deleted = first.roster.filter { it.presetKey != "outline" }
        val backfilled = WritingAgentPresets.seed(deleted, first.skipped.toSet())
        assertEquals(listOf("characters"), backfilled.added)
        assertTrue(backfilled.roster.none { it.presetKey == "outline" })
    }

    @Test
    fun `legacy installs only owe the presets still blocked`() {
        // All six present: nothing owed.
        val seeded = WritingAgentPresets.seed(defaultRoster).roster
        assertTrue(WritingAgentPresets.blockedMissingKeys(seeded).isEmpty())

        // One missing with room to spare reads as deliberately deleted.
        val deleted = seeded.filter { it.presetKey != "review" }
        assertTrue(WritingAgentPresets.blockedMissingKeys(deleted).isEmpty())

        // Missing because the roster is full: still owed.
        val customs = (1..9).map { custom("u$it", "Agent $it", it) }
        assertEquals(
            WritingAgentPresets.KEYS,
            WritingAgentPresets.blockedMissingKeys(defaultRoster + customs),
        )

        // Missing because the user's agent holds the wire name: still owed,
        // while the other five (which would fit) are not.
        val clash = defaultRoster + custom("mine", "Consistency", 1)
        assertEquals(listOf("consistency"), WritingAgentPresets.blockedMissingKeys(clash))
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

        // Backfill state: pending keys are recorded and retried, an empty
        // pending set is the fast path, and legacy installs (seeded flag
        // with no pending record) only owe still-blocked presets.
        assertTrue(seeder.contains("prefs.contains(WritingAgentPresets.PENDING_PREF_KEY)"))
        assertTrue(seeder.contains("if (pending.isEmpty()) return emptyList()"))
        assertTrue(seeder.contains("WritingAgentPresets.seed(roster, onlyKeys)"))
        assertTrue(seeder.contains("WritingAgentPresets.blockedMissingKeys(roster)"))
        assertTrue(seeder.contains("WritingAgentPresets.applyReadOnlyPresetTools(roster)"))
        assertTrue(seeder.contains("record(prefs, result.skipped)"))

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
