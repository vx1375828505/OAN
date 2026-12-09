package com.ai.assistance.quro.core.novel

import android.content.Context
import java.io.File

/**
 * [T-novel-supervisor] 总管模式：助理只拆活、派活、验收、汇报，不亲自写正文。
 *
 * ## 怎么开
 * 它是一个内置技能（`assets/skills-novel/novel-supervisor/SKILL.md`，默认关）。
 * 用户在会话技能面板里打开它，这段对话就进入总管模式；全局打开则所有对话都是。
 * 用技能而不是新加一个开关，是因为会话级开关、全局开关、同步与备份，技能系统都已经有了。
 *
 * ## 两层约束
 * 1. **软约束**：普通技能只在系统提示里列一行描述，模型要不要读全文看它自己。
 *    总管模式是"工作方式"，不能靠模型想起来才读，所以打开时把全文直接注入
 *    主对话的系统提示（[promptBlock]，子代理会话不注入）。
 * 2. **硬约束**：`novel_write` 的 `write` 在总管模式下只接受 `草稿/` 里的文件
 *    （[isDraftFile]）。助理自己现写的内容进不了正文，只能先由写手子代理写进草稿、
 *    用户点头后再搬。
 */
object NovelSupervisorMode {

    /** 内置技能 id（ASCII，与 SeedNovelSkills 里的条目一致）。 */
    const val SKILL_ID = "novel-supervisor"

    /** 写手子代理落稿的目录名（旧模板 `草稿/`，新模板 `05_草稿/`；实际用哪个看 [ChapterVersions.draftDir]）。 */
    const val DRAFT_DIR = "草稿"

    /** 这段对话是否开着总管模式。拿不到技能库（极早期、测试）时一律当关。 */
    fun isOn(context: Context, sessionId: String): Boolean = runCatching {
        val app = context.applicationContext as? com.ai.assistance.quro.MinisApp ?: return false
        app.skillRepository.isEnabledForSession(SKILL_ID, sessionId)
    }.getOrDefault(false)

    /** 注入主对话系统提示的整段：技能正文原样包一层标签，模型一眼知道这是常驻规则。 */
    fun promptBlock(skillBody: String): String =
        "<supervisor_mode>\n" +
            "总管模式已开启（用户在会话技能里打开）。以下规则在本对话中始终有效，优先于你平时亲自动手的习惯：\n\n" +
            skillBody.trim() +
            "\n</supervisor_mode>"

    /**
     * 文件是否在这本书的草稿目录（`草稿/` 或 `05_草稿/`，含子目录）里。
     * 符号链接、`..` 一律按真实路径判断。
     */
    fun isDraftFile(projectDir: File, file: File): Boolean = runCatching {
        val draft = ChapterVersions.draftDir(projectDir).canonicalFile
        val target = file.canonicalFile
        target.path.startsWith(draft.path + File.separator)
    }.getOrDefault(false)
}
