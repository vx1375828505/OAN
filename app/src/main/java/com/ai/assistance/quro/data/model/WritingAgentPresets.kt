package com.ai.assistance.quro.data.model

/**
 * [T-agent-presets] The six writing roles that replace the old single "General
 * Sub Agent" as what Settings › Agent shows by default: outline, characters,
 * foreshadowing, polish, review and consistency.
 *
 * They are ordinary editable roster entries, NOT built-ins: the user (or the
 * main session, through a confirmed minis-config write) may rename them and
 * rewrite their description and instructions. [SubAgentDefinition.presetKey]
 * is what still ties an edited entry to its default, so "restore default" and
 * the localized label keep working after the wire name was changed.
 *
 * Seeding records which presets could not be added yet (roster full or the
 * wire name taken) as pending, and later launches backfill exactly those
 * when a slot frees up or the name is released. A preset that was seeded
 * and then deleted is not pending, so it does not come back.
 *
 * Wire names and descriptions are English for the same reason as the
 * built-in's ([SubAgentDefinition.name]): they are the tool-schema enum and the
 * roster line the main model reads. The instructions only reach the child
 * session, so they are written in the language the writing happens in.
 */
object WritingAgentPresets {

    /** SharedPreferences flag recording that the first seeding ran (see WritingAgentPresetSeeder). */
    const val SEEDED_PREF_KEY = "writing_agent_presets_seeded_v1"

    /**
     * SharedPreferences record of the preset keys that could not be seeded
     * yet (comma-joined, empty when none). Its presence is what separates a
     * preset still owed to the roster from one the user deleted: only keys
     * listed here are ever backfilled.
     */
    const val PENDING_PREF_KEY = "writing_agent_presets_pending_v1"

    const val ID_PREFIX = "preset.writing."

    const val OUTLINE = "outline"
    const val CHARACTERS = "characters"
    const val FORESHADOWING = "foreshadowing"
    const val POLISH = "polish"
    const val REVIEW = "review"
    const val CONSISTENCY = "consistency"

    /** Display order in Settings and in the roster. */
    val KEYS: List<String> = listOf(OUTLINE, CHARACTERS, FORESHADOWING, POLISH, REVIEW, CONSISTENCY)

    /**
     * Tools a read-only preset may use. Every entry only reads: manuscripts
     * and context files (file_read, read_image), the rule-based review
     * statistics (novel_review), the novel memory files and graph views
     * (novel_memory_query, novel_memory_text, novel_memory_graph) and
     * memory search (memory_get). Deliberately absent: shell_execute,
     * browser_use and subagent_task (each can reach a writer), every write
     * tool (file_write, file_edit, novel_polish, novel_memory_save,
     * novel_memory_link, novel_relation_graph, memory_write), novel_write
     * (its list and read actions share the tool with its write action) and
     * novel_lexicon (its mark action appends to a ledger file). The
     * request_tools tool is appended to every helper by AgentTools after
     * this filter; it only asks the lead for more access, and granting
     * write access still needs the user's approval there.
     */
    val READ_ONLY_TOOLS: List<String> = listOf(
        "file_read",
        "novel_review",
        "novel_memory_query",
        "novel_memory_text",
        "novel_memory_graph",
        "read_image",
        "memory_get",
    )

    /** Default content of one preset. */
    data class Preset(
        val key: String,
        val name: String,
        val description: String,
        val instructions: String,
        /** Tool allowlist seeded with the preset; empty = unrestricted. */
        val allowedTools: List<String> = emptyList(),
    ) {
        val id: String get() = ID_PREFIX + key
    }

    private const val DRAFT_RULE =
        "只在本作品的草稿分支里落稿，绝不直接改正式稿；正式文件只能由作者在草稿审阅里确认合入。" +
            "单次任务里的额外要求只对这一次生效，不要写回本角色的长期设定。"

    val PRESETS: List<Preset> = listOf(
        Preset(
            key = OUTLINE,
            name = "Outline",
            description = "Use for story structure: total outline, volume and chapter outlines, beat sheets, " +
                "pacing of arcs. Produces or revises outline drafts; does not write prose chapters.",
            instructions = "你是大纲智能体，负责作品的总纲、卷纲、章纲与节拍。\n" +
                "先读作品现有总纲、卷纲和最近章节，再动笔；新大纲必须与已定稿正文一致，冲突处列出来交作者裁定。\n" +
                "交付：改动后的大纲草稿 + 一段改了什么、为什么改的说明。\n" + DRAFT_RULE,
        ),
        Preset(
            key = CHARACTERS,
            name = "Characters",
            description = "Use for character work: profiles, motivations, relationships, voice and arcs. " +
                "Builds or updates character cards and checks that behaviour fits each character.",
            instructions = "你是人物智能体，负责人物卡、动机、关系与人物弧线。\n" +
                "以已定稿正文为准更新人物卡；新增设定要标出依据的章节，拿不准的写成待确认，不要编造既成事实。\n" +
                "交付：人物卡草稿或修改清单，以及对相关章节人物言行的意见。\n" + DRAFT_RULE,
        ),
        Preset(
            key = FORESHADOWING,
            name = "Foreshadowing",
            description = "Use to plant, track and pay off foreshadowing and hooks: lists open setups, " +
                "proposes where to reinforce or resolve them, flags dropped threads.",
            instructions = "你是伏笔智能体，负责伏笔与钩子的埋设、追踪和回收。\n" +
                "维护伏笔台账：每条写清埋在哪章、计划在哪回收、当前状态；发现断线或无法回收的伏笔要单独列出。\n" +
                "交付：伏笔台账草稿与埋设、回收建议，不直接改正文。\n" + DRAFT_RULE,
        ),
        Preset(
            key = POLISH,
            name = "Polish",
            description = "Use to polish prose in a given passage or chapter: wording, rhythm, clarity and " +
                "consistency of voice, without changing plot facts.",
            instructions = "你是润色智能体，只改表达，不改情节事实。\n" +
                "保留作者的叙述口吻和人物说话方式；不增删情节、不改设定、不改人名地名。\n" +
                "交付：润色后的草稿，并附主要改动说明，方便作者逐处对比取舍。\n" + DRAFT_RULE,
        ),
        Preset(
            key = REVIEW,
            name = "Reviewer",
            description = "Use for an editor's read of a chapter or arc: pacing, tension, clarity, reader " +
                "experience. Returns a graded review with concrete suggestions; read-only.",
            instructions = "你是审读智能体，以编辑视角读稿，只读不改。\n" +
                "从节奏、张力、清晰度和读者体验给出评价；每条意见都要指到具体段落，并给出可操作的改法。\n" +
                "交付：审读意见清单，按严重程度排序；不产出改写稿。\n" + DRAFT_RULE,
            allowedTools = READ_ONLY_TOOLS,
        ),
        Preset(
            key = CONSISTENCY,
            name = "Consistency",
            description = "Use to find contradictions: settings, timeline, character state, items and " +
                "relationships across chapters and notes. Reports both sides with sources; read-only.",
            instructions = "你是查前后矛盾智能体，只做交叉比对，只读不改。\n" +
                "比对正文与资料、后文与前文；每个矛盾同时列出双方原文和出处，不替作者裁决哪边对。\n" +
                "权威顺序：已定稿正文 > 资料卡 > 大纲（计划态）。\n" +
                "交付：矛盾清单；没有发现矛盾时明确说明比对了哪些范围。\n" + DRAFT_RULE,
            allowedTools = READ_ONLY_TOOLS,
        ),
    )

    private val byKey: Map<String, Preset> = PRESETS.associateBy { it.key }

    fun preset(key: String?): Preset? = key?.let { byKey[it] }

    /** The roster entry a preset seeds as. */
    fun definitionFor(preset: Preset, sortOrder: Int): SubAgentDefinition = SubAgentDefinition(
        id = preset.id,
        name = preset.name,
        description = preset.description,
        instructions = preset.instructions,
        isBuiltIn = false,
        sortOrder = sortOrder,
        allowedTools = preset.allowedTools,
        presetKey = preset.key,
    )

    /** Outcome of [seed]: the roster to save plus which preset keys were added or did not fit. */
    data class SeedResult(
        val roster: List<SubAgentDefinition>,
        val added: List<String>,
        val skipped: List<String>,
    )

    /**
     * Add the presets that are not in [roster] yet, right after the built-in
     * and any presets already seeded, ahead of the user's own agents.
     * [onlyKeys] restricts the attempt to those preset keys: backfilling
     * passes the recorded pending set, so a preset the user deleted (never
     * pending) is not resurrected while a still-owed one is added.
     *
     * A preset counts as present when an entry carries its key or its id, or
     * when any entry already uses its wire name (two entries with one name
     * would make one of them unreachable). Presets that do not fit under
     * [SubAgentLimits.MAX_COUNT], or whose name is taken, are reported in
     * [SeedResult.skipped]; nothing the user created is ever dropped,
     * renamed or overwritten to make room.
     */
    fun seed(roster: List<SubAgentDefinition>, onlyKeys: Set<String>? = null): SeedResult {
        val candidates = PRESETS.filter { onlyKeys == null || it.key in onlyKeys }
        val takenNames = roster.map { SubAgentRoster.nameKey(it.name) }.toSet()
        fun present(p: Preset): Boolean =
            roster.any { it.presetKey == p.key || it.id == p.id }
        val missing = candidates.filter { p ->
            !present(p) && SubAgentRoster.nameKey(p.name) !in takenNames
        }
        val room = maxOf(0, SubAgentLimits.MAX_COUNT - roster.size)
        val toAdd = missing.take(room)
        val skipped = candidates
            .filter { p -> p !in toAdd && !present(p) }
            .map { it.key }
        if (toAdd.isEmpty()) return SeedResult(roster, emptyList(), skipped)

        val builtIns = roster.filter { it.isBuiltIn || it.id == SubAgentDefinition.BUILT_IN_ID }
        val others = roster.filter { it !in builtIns }.sortedWith(compareBy({ it.sortOrder }, { it.id }))
        // Backfilled presets land after the presets already present (the
        // user's own order is otherwise kept), not ahead of them.
        val insertAt = others.indexOfLast { it.presetKey?.let { key -> key in KEYS } == true } + 1
        val merged = builtIns +
            others.take(insertAt) +
            toAdd.map { definitionFor(it, 0) } +
            others.drop(insertAt)
        val out = merged.mapIndexed { index, def -> def.copy(sortOrder = index) }
        return SeedResult(out, toAdd.map { it.key }, skipped)
    }

    /**
     * Which missing presets are still blocked on [roster] (no room, or the
     * wire name taken), for installs seeded before the pending record
     * existed. Those installs cannot tell a preset that never fit from one
     * the user deleted, so the safer reading wins: a missing preset that
     * WOULD fit now is treated as deleted and left alone, and only the
     * still-blocked ones become pending for backfill once their blocker
     * clears. The cost is that a preset whose blocker already cleared
     * before the upgrade is not backfilled either.
     */
    fun blockedMissingKeys(roster: List<SubAgentDefinition>): List<String> =
        seed(roster).skipped

    /**
     * Give existing read-only preset entries their tool allowlist, for
     * rosters seeded before the presets carried one. Only entries still
     * unrestricted (empty [SubAgentDefinition.allowedTools], the old
     * seeded default) are touched: a list the user chose is kept, and the
     * writing presets and the user's own agents are never modified. The
     * seeder runs this once, on the first launch after the upgrade, so a
     * user who later clears the list on purpose is not overridden again.
     */
    fun applyReadOnlyPresetTools(roster: List<SubAgentDefinition>): List<SubAgentDefinition> =
        roster.map { def ->
            val preset = preset(def.presetKey)
            if (preset != null && preset.allowedTools.isNotEmpty() && def.allowedTools.isEmpty()) {
                def.copy(allowedTools = preset.allowedTools)
            } else {
                def
            }
        }

    /**
     * Put a preset entry's name, description and instructions back to the
     * default, keeping its id, order, model and tool settings. Returns null
     * for an entry that is not a preset.
     */
    fun restoreDefault(def: SubAgentDefinition): SubAgentDefinition? {
        val p = preset(def.presetKey) ?: return null
        return def.copy(name = p.name, description = p.description, instructions = p.instructions)
    }

    /** Outcome of [restoreDefault] against a roster. */
    sealed class Restore {
        data class Done(val definition: SubAgentDefinition) : Restore()

        /** Another agent already uses the preset's default name; nothing may be written. */
        data class NameTaken(val name: String) : Restore()
        object NotAPreset : Restore()
    }

    /**
     * [restoreDefault] checked against the other agents in [roster]: two
     * entries with one wire name would make one of them unreachable, so a
     * restore that would collide is refused rather than applied.
     */
    fun restoreDefault(def: SubAgentDefinition, roster: List<SubAgentDefinition>): Restore {
        val restored = restoreDefault(def) ?: return Restore.NotAPreset
        val key = SubAgentRoster.nameKey(restored.name)
        val taken = roster.any { it.id != def.id && SubAgentRoster.nameKey(it.name) == key }
        return if (taken) Restore.NameTaken(restored.name) else Restore.Done(restored)
    }

    /** Whether a preset entry differs from its default in any user-editable text. */
    fun isModified(def: SubAgentDefinition): Boolean {
        val p = preset(def.presetKey) ?: return false
        return def.name != p.name || def.description != p.description || def.instructions != p.instructions
    }
}
