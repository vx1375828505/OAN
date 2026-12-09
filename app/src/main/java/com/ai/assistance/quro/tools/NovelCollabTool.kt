package com.ai.assistance.quro.tools

import android.content.Context
import com.ai.assistance.quro.agent.runtime.AgentTaskPersistence
import com.ai.assistance.quro.agent.runtime.CollabInbox
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.data.db.AppDatabase
import com.ai.assistance.quro.data.model.AgentToolDefinition
import com.ai.assistance.quro.data.model.AgentToolParam
import org.json.JSONObject

/**
 * [T-collab-feed] `collab_note`：总管给一件派出去的活补「一句话状态」，显示在协作动态卡片上。
 *
 * 主人 12-10 定：协作动态的记录由系统自动记（派活、子代理的原话、结果都来自数据库），
 * AI 只补这一句话。`waiting_on_user=true` 把卡片标成「等你」——只是标记，
 * 真要用户拍板的问题照常在对话里用 user_ask 问，不放进协作动态。
 *
 * 只给主对话（总管）用，子代理看不到这个工具。
 */
object NovelCollabTool {

    const val NAME = "collab_note"

    /** 一句话的上限：卡片上只放一行。 */
    const val MAX_SUMMARY = 80

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Record a ONE-LINE status for a sub agent task you delegated, shown to the user on its card in the " +
            "Team activity board (协作动态). Everything else on the card (the brief, the sub agent's words, its result) " +
            "is recorded automatically — this line is the only thing you write. Call it when a task's situation changes " +
            "in a way the user should see at a glance: accepted, needs rework, stuck and why, or waiting for the user's " +
            "decision. Write it in the user's language, plain words, at most $MAX_SUMMARY characters. " +
            "Set waiting_on_user=true only when the next step needs the user's decision — and still ask that question " +
            "in this conversation (user_ask); the board only shows the mark. Recording a line also marks any user notes " +
            "on that task as handled.",
        parameters = mapOf(
            "tool_title" to AgentToolParam(
                "string",
                "A concise 5-10 word summary of what this tool call does, shown to the user. Use the same language as the user.",
            ),
            "job_id" to AgentToolParam("string", "The job_id subagent_task returned for that task (a prefix of 8+ characters is accepted)."),
            "summary" to AgentToolParam("string", "The one-line status, at most $MAX_SUMMARY characters, e.g. '第 12 章初稿已验收，等你看' or '设定对不上，已让它返工'."),
            "waiting_on_user" to AgentToolParam("boolean", "true when the task now waits for the user's decision; false (default) otherwise."),
        ),
        required = listOf("tool_title", "job_id", "summary"),
    )

    suspend fun execute(argsJson: String, sessionId: String, context: Context): ToolExecutionResult {
        val o = runCatching { JSONObject(argsJson) }.getOrElse {
            return ToolExecutionResult("Error: arguments are not valid JSON.", false, toolTitle = "collab_note")
        }
        val title = o.optString("tool_title", "").ifBlank { "collab_note" }
        val jobId = o.optString("job_id", "").trim()
        val summary = o.optString("summary", "").trim().replace(Regex("\\s+"), " ")
        val waiting = o.optBoolean("waiting_on_user", false)
        if (jobId.length < 8) return ToolExecutionResult("Error: job_id is required (at least its first 8 characters).", false, toolTitle = title)
        if (summary.isEmpty()) return ToolExecutionResult("Error: summary is required.", false, toolTitle = title)
        if (summary.length > MAX_SUMMARY) {
            return ToolExecutionResult("Error: summary is ${summary.length} characters; keep it to one line of at most $MAX_SUMMARY.", false, toolTitle = title)
        }
        val dao = AppDatabase.getInstance(context.applicationContext).agentRuntimeDao()
        val task = dao.task(jobId) ?: run {
            val hits = dao.tasksByIdPrefix(jobId)
            when (hits.size) {
                0 -> return ToolExecutionResult("Error: no task with job_id $jobId.", false, toolTitle = title)
                1 -> hits.single()
                else -> return ToolExecutionResult("Error: job_id prefix $jobId matches more than one task; give more characters.", false, toolTitle = title)
            }
        }
        // 只能给自己这段对话派出去的活写摘要：别的对话的卡片轮不到这里改。
        if (task.parentSessionId != null && task.parentSessionId != sessionId) {
            return ToolExecutionResult("Error: task ${task.id.take(8)} was delegated from another conversation.", false, toolTitle = title)
        }
        AgentTaskPersistence.recordCollab(
            taskId = task.id,
            correlationId = task.correlationId,
            type = TaskBoard.EVENT_COLLAB_NOTE,
            payload = JSONObject().put("summary", summary).put("waiting_on_user", waiting),
            then = { CollabInbox.refresh(context, sessionId) },
        )
        val state = if (waiting) "waiting for the user" else "noted"
        return ToolExecutionResult("Recorded on the Team activity card for 「${task.title}」 ($state).", true, toolTitle = title)
    }
}
