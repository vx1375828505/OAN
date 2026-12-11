package com.ai.assistance.quro.core.novel.workflow

import java.io.File
import org.json.JSONObject

/**
 * S4: the workflow state is no longer memory-only.
 *
 * Files live at `{root}/novel/workflows/{workflowId}.json`; writes are
 * temp-file + rename so a process kill cannot leave a half-written state.
 * [ChapterWorkflowState.fromJson] already self-heals missing phase records
 * (fill PENDING) and refuses future versions; a file it cannot parse is an
 * error — never a silently "restored" empty workflow.
 */
class WorkflowStore(private val root: File) {

    val dir: File get() = File(root, "novel/workflows")

    fun fileFor(workflowId: String): File = File(dir, "${safeId(workflowId)}.json")

    fun save(state: ChapterWorkflowState): File {
        val target = fileFor(state.workflowId)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw WorkflowException(WorkflowError.DELIVERY_FAILED, "无法创建工作流目录 ${dir.absolutePath}")
        }
        // [T-audit] 不再「先删旧状态再换名」：换名失败时旧状态也没了，断点续跑就断了。
        try {
            com.ai.assistance.quro.core.novel.NovelFileSafety.replaceText(target, state.toJson().toString())
        } catch (e: java.io.IOException) {
            throw WorkflowException(WorkflowError.DELIVERY_FAILED, "写工作流状态失败: ${e.message}", e)
        }
        return target
    }

    /** Null = no such workflow; malformed/unsupported = [WorkflowException]. */
    fun load(workflowId: String): ChapterWorkflowState? {
        val file = fileFor(workflowId)
        if (!file.isFile) return null
        return parse(file)
    }

    fun list(): List<ChapterWorkflowState> {
        val files = dir.listFiles { f -> f.isFile && f.extension == "json" } ?: return emptyList()
        return files.sortedBy { it.name }.map { parse(it) }
    }

    private fun parse(file: File): ChapterWorkflowState {
        val o = runCatching { JSONObject(file.readText()) }.getOrElse {
            throw WorkflowException(WorkflowError.VALIDATION_FAILED, "状态文件不是合法 JSON: ${file.name}", it)
        }
        return ChapterWorkflowState.fromJson(o)
            ?: throw WorkflowException(
                WorkflowError.VALIDATION_FAILED,
                "状态文件不合法或版本过高（期望 v${WorkflowStateFormat.VERSION}）: ${file.name}",
            )
    }

    private fun safeId(id: String): String =
        id.takeIf { it.isNotBlank() && it.none { c -> c == '/' || c == '\\' || c == '.' } }
            ?: throw WorkflowException(WorkflowError.VALIDATION_FAILED, "非法 workflowId: $id")
}
