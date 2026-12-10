package com.ai.assistance.quro.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-novel-skill-upgrade] 已装手机上的内置技能自动升级：版本号新了才换、用户改过的不动、
 * 老手机没指纹时先留底再换、每个 App 版本只跑一次。
 */
class NovelSkillUpgradeTest {

    private class Sink : NovelSkillSink {
        val skills = linkedMapOf<String, SkillRepository.Skill>()
        val backups = mutableListOf<Pair<String, String>>()
        override fun contains(id: String) = skills.containsKey(id)
        override fun insert(skill: SkillRepository.Skill) { skills[skill.id] = skill }
        override fun setEnabled(id: String, enabled: Boolean) {
            skills[id] = skills.getValue(id).copy(isEnabled = enabled)
        }
        override fun installed(id: String) = skills[id]
        override fun upgrade(skill: SkillRepository.Skill) { skills[skill.id] = skill }
        override fun backupAndReplaceSiblings(id: String, oldVersion: String, assetPaths: List<String>) {
            backups += id to oldVersion
        }
    }

    private class Guard : NovelSkillGuardStore {
        val bools = mutableMapOf<String, Boolean>()
        val strings = mutableMapOf<String, String>()
        override fun getBoolean(key: String, defaultValue: Boolean) = bools[key] ?: defaultValue
        override fun putBoolean(key: String, value: Boolean) { bools[key] = value }
        override fun getString(key: String) = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
    }

    private val id = NovelSkillPack.SUPERVISOR_ENTRY.id

    private fun installed(version: String, body: String, enabled: Boolean = true) = SkillRepository.Skill(
        id = id, name = "总管模式", description = "旧说明", version = version,
        importSource = SkillRepository.ImportSource.BUNDLED, isEnabled = enabled, body = body,
    )

    private fun parse(version: String, body: String): (String) -> NovelParsedSkill? = { NovelParsedSkill("新说明", version, body) }

    private fun run(sink: Sink, guard: Guard, version: String = "1.2.0", body: String = "新正文", app: Int = 40) =
        upgradeBuiltinNovelSkills(sink, guard, app, assetReader = { "" }, parseSkillMd = parse(version, body))

    @Test
    fun `newer asset replaces an untouched skill and keeps the switch`() {
        val sink = Sink().apply { skills[id] = installed("1.0.0", "旧正文", enabled = false) }
        val guard = Guard().apply { strings[NovelSkillGuard.bodyHashKey(id)] = novelSkillBodyHash("旧正文\n") }
        assertEquals(listOf(id), run(sink, guard))
        val s = sink.skills.getValue(id)
        assertEquals("1.2.0", s.version)
        assertEquals("新正文", s.body)
        assertEquals("新说明", s.description)
        assertFalse(s.isEnabled)
        assertEquals(listOf(id to "1.0.0"), sink.backups)
        assertEquals(novelSkillBodyHash("新正文"), guard.strings[NovelSkillGuard.bodyHashKey(id)])
        assertTrue(guard.bools[NovelSkillGuard.upgradeKey(40)] == true)
    }

    @Test
    fun `user edited skill is left alone`() {
        val sink = Sink().apply { skills[id] = installed("1.0.0", "我自己改过的") }
        val guard = Guard().apply { strings[NovelSkillGuard.bodyHashKey(id)] = novelSkillBodyHash("旧正文") }
        assertTrue(run(sink, guard).isEmpty())
        assertEquals("我自己改过的", sink.skills.getValue(id).body)
        assertTrue(sink.backups.isEmpty())
    }

    @Test
    fun `old install without fingerprint is backed up then upgraded`() {
        val sink = Sink().apply { skills[id] = installed("1.1.0", "不知道改没改过") }
        assertEquals(listOf(id), run(sink, Guard()))
        assertEquals(listOf(id to "1.1.0"), sink.backups)
    }

    @Test
    fun `same version does nothing but records a fingerprint when unchanged`() {
        val sink = Sink().apply { skills[id] = installed("1.2.0", "新正文") }
        val guard = Guard()
        assertTrue(run(sink, guard).isEmpty())
        assertEquals(novelSkillBodyHash("新正文"), guard.strings[NovelSkillGuard.bodyHashKey(id)])
    }

    @Test
    fun `runs once per app version`() {
        val sink = Sink().apply { skills[id] = installed("1.0.0", "旧正文") }
        val guard = Guard().apply { bools[NovelSkillGuard.upgradeKey(40)] = true }
        assertTrue(run(sink, guard).isEmpty())
        assertEquals("1.0.0", sink.skills.getValue(id).version)
    }

    @Test
    fun `version compare is numeric`() {
        assertTrue(compareSkillVersions("1.10.0", "1.9.0") > 0)
        assertEquals(0, compareSkillVersions("1.2", "1.2.0"))
        assertTrue(compareSkillVersions("1.0.0", "1.2.0") < 0)
    }
}
