package com.ai.assistance.quro.core.novel.workflow

import com.ai.assistance.quro.agent.runtime.CheckpointManager
import com.ai.assistance.quro.agent.runtime.CheckpointStore
import java.io.File

/**
 * S4 wiring point: one workflow store + checkpoint manager rooted at the
 * app's private `filesDir`. Installed during app start; the runner is created
 * by whoever has an [com.ai.assistance.quro.agent.runtime.AgentTurnDriver]
 * (the UI layer), keeping this package free of Android imports.
 */
object ChapterWorkflowRuntime {

    @Volatile private var store: WorkflowStore? = null
    @Volatile private var checkpoints: CheckpointManager? = null
    @Volatile private var root: File? = null
    @Volatile private var workspaceProjectResolver: ((workId: String) -> File?)? = null
    @Volatile private var branchIdResolver: ((workId: String) -> String)? = null

    fun install(filesDir: File, checkpointStore: CheckpointStore) {
        root = filesDir
        store = WorkflowStore(filesDir)
        checkpoints = CheckpointManager(checkpointStore)
    }

    /**
     * 登记「作品 ID -> 绑定工作区目录」解析器：
     * 绑定工作区的作品在默认 [runner] 中自动走 [DraftBranchChapterSink] 暂存进 `草稿分支区/`，
     * 绝不直接覆盖正式稿；未绑定的作品仍保持原 [FileChapterSink] 行为不变。
     */
    fun installWorkspaceResolver(
        projectDirForWork: (workId: String) -> File?,
        branchIdForWork: (workId: String) -> String = { "workflow-$it" },
    ) {
        workspaceProjectResolver = projectDirForWork
        branchIdResolver = branchIdForWork
    }

    fun storeOrNull(): WorkflowStore? = store

    fun checkpointsOrNull(): CheckpointManager? = checkpoints

    /**
     * 按作品是否绑定工作区选择交付接收器：
     * - 绑定工作区：写入 [DraftBranchChapterSink]（不直写正式文件）
     * - 非工作区：保留原 [FileChapterSink] 行为
     */
    fun sinkForWork(
        workspaceProjectDir: File?,
        branchId: String,
        fallbackRoot: File = requireNotNull(root) { "ChapterWorkflowRuntime not installed" },
        relativePathProvider: (workId: String, chapterId: String, title: String) -> String =
            { _, chapterId, _ -> "正文/$chapterId.txt" },
    ): ChapterSink = if (workspaceProjectDir != null) {
        DraftBranchChapterSink(workspaceProjectDir, branchId, relativePathProvider)
    } else {
        FileChapterSink(fallbackRoot)
    }

    /**
     * 默认路由接收器：供未显式传入 `sink` 的调用方使用。
     * 每次 `write` 动态解析 `workId` 是否绑定工作区：是则进草稿分支区，否则走 [FileChapterSink]。
     */
    internal fun defaultRoutingSink(
        fallbackRoot: File,
        projectResolver: ((workId: String) -> File?)? = workspaceProjectResolver,
        branchResolver: ((workId: String) -> String)? = branchIdResolver,
    ): ChapterSink {
        val fallback = FileChapterSink(fallbackRoot)
        return ChapterSink { workId, chapterId, title, content ->
            val projectDir = projectResolver?.invoke(workId)
            if (projectDir != null) {
                val branchId = branchResolver?.invoke(workId) ?: "workflow-$workId"
                DraftBranchChapterSink(projectDir, branchId).write(workId, chapterId, title, content)
            } else {
                fallback.write(workId, chapterId, title, content)
            }
        }
    }

    fun runner(
        turns: WorkflowTurnRunner,
        sink: ChapterSink = defaultRoutingSink(requireNotNull(root) { "ChapterWorkflowRuntime not installed" }),
        materials: MaterialSource = EmptyMaterialSource,
        config: WorkflowRunConfig = WorkflowRunConfig(),
    ): ChapterWorkflowRunner {
        val s = requireNotNull(store) { "ChapterWorkflowRuntime not installed" }
        val c = requireNotNull(checkpoints) { "ChapterWorkflowRuntime not installed" }
        return ChapterWorkflowRunner(s, c, turns, sink, materials, config)
    }

    fun runnerForWork(
        turns: WorkflowTurnRunner,
        workspaceProjectDir: File?,
        branchId: String,
        materials: MaterialSource = EmptyMaterialSource,
        config: WorkflowRunConfig = WorkflowRunConfig(),
    ): ChapterWorkflowRunner = runner(
        turns = turns,
        sink = sinkForWork(workspaceProjectDir = workspaceProjectDir, branchId = branchId),
        materials = materials,
        config = config,
    )
}
