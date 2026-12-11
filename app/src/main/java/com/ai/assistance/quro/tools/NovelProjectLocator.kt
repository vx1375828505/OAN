package com.ai.assistance.quro.tools

import android.content.Context
import com.ai.assistance.quro.core.novel.WorkspaceMounts
import com.ai.assistance.quro.core.novel.WorkspaceNovelLibrary
import java.io.File

/**
 * [T-novel-workspace-truth] 给 AI 工具找"用户绑定的那个小说项目"。
 *
 * ## 解决的问题
 * `novel_write` / `novel_review` / `novel_polish` 的 `project_path` 缺省值原来是写死的
 * `/var/minis/mounts/小说/小说项目`——那是我这台机器上的路径。换成别的用户，那个目录根本不存在，
 * 于是 AI 每一次读写都报 "Project directory not found"，而用户明明在设置里绑了工作区。
 *
 * 现在缺省值这样取：**按挂载顺序找第一个真的是小说项目的绑定工作区**
 * （工作区本身含 `正文/`，或它下面正好有一个含 `正文/` 的子目录），换成
 * `/var/minis/mounts/<名字>` 这种沙箱路径给工具用。
 *
 * ## 三条保守规则
 * 1. **没绑定就回落到旧常量**：老的调用方与单测行为不变，不会因为这次改动突然报错。
 * 2. **只挑"正好一个"子目录的情形**：挂载点下有好几本书时，`project_path` 该由调用方明确指定——
 *    猜一个等于让 AI 悄悄改了另一本书。
 * 3. **只认工作区**：绝不把 `filesDir/novel` 那套私有索引当项目目录返回，
 *    那是软件自己的存储，不是用户能打开的文件树。
 */
object NovelProjectLocator {

    /** 兼容旧行为的兜底值。 */
    const val FALLBACK_PROJECT = "/var/minis/mounts/小说/小说项目"

    /** 沙箱里挂载点的前缀（MountedFolderCoordinator 里同一个常量）。 */
    private const val MOUNTS_PREFIX = "/var/minis/mounts/"

    /**
     * 缺省项目路径。**总是返回一个字符串**（找不到就 [FALLBACK_PROJECT]），
     * 让调用方的 "project_path 为空/沿用默认" 逻辑保持简单。
     */
    fun defaultProject(context: Context, sessionId: String? = null): String {
        val refs = runCatching { WorkspaceMounts.refs(context) }.getOrDefault(emptyList())
        // [T-novel-work-inherit] 第一优先：这段对话绑定的那本书。子代理的工具拿到的是父会话 id，
        // 所以助理派出去的子代理自动跟着用同一本书，不用每次再写 project_path。
        if (!sessionId.isNullOrBlank()) {
            val bound = runCatching {
                com.ai.assistance.quro.core.novel.NovelRepository.fromContext(context)
                    .workspaceProjectDirForSession(sessionId)
            }.getOrNull()
            if (bound != null) sandboxPathFor(bound, refs)?.let { return it }
        }
        for (ref in refs) {
            // 情况一：绑定的就是这个项目本身（工作区里直接有 正文/）
            if (WorkspaceNovelLibrary.isProjectDir(ref.hostDir)) {
                return MOUNTS_PREFIX + ref.name
            }
            // 情况二：工作区是仓库，下面正好一本书
            val projects = WorkspaceNovelLibrary.findProjectDirs(ref.hostDir)
            if (projects.size == 1) {
                return MOUNTS_PREFIX + ref.name + "/" + projects.first().name
            }
            // 情况三：好几本书 → 不猜，留给调用方显式指定（也允许继续往后找下一个挂载点）
        }
        return FALLBACK_PROJECT
    }

    /**
     * [T-novel-work-inherit] 宿主机上的项目目录 → 沙箱路径 `/var/minis/mounts/<挂载名>/<相对路径>`。
     * 不在任何挂载点下面就返回 null（调用方回落到原规则）。
     */
    fun sandboxPathFor(projectDir: File, refs: List<WorkspaceMounts.MountRef>): String? {
        val dir = runCatching { projectDir.canonicalFile }.getOrDefault(projectDir)
        for (ref in refs) {
            val root = runCatching { ref.hostDir.canonicalFile }.getOrDefault(ref.hostDir)
            if (dir.path == root.path) return MOUNTS_PREFIX + ref.name
            if (dir.path.startsWith(root.path + File.separator)) {
                return MOUNTS_PREFIX + ref.name + "/" + dir.relativeTo(root).invariantSeparatorsPath
            }
        }
        return null
    }

    /**
     * 给人看的一句话：缺省值是从哪来的。工具返回里带上它，
     * 用户一眼能看出 AI 到底读的是哪个目录，不用去猜。
     */
    fun describeDefault(context: Context): String {
        val path = defaultProject(context)
        return if (path == FALLBACK_PROJECT) {
            "未检测到小说工作区，暂用 $FALLBACK_PROJECT"
        } else {
            "默认使用已绑定的工作区 $path"
        }
    }

    /** 判断某条 `/var/minis/mounts/<name>` 路径对应的宿主目录（给需要直读文件的调用方用）。 */
    fun hostDirFor(context: Context, sandboxPath: String): File? {
        if (!sandboxPath.startsWith(MOUNTS_PREFIX)) return null
        val rest = sandboxPath.removePrefix(MOUNTS_PREFIX).trim('/')
        if (rest.isEmpty()) return null
        val name = rest.substringBefore('/')
        val sub = rest.substringAfter('/', "")
        val ref = runCatching { WorkspaceMounts.refs(context) }.getOrDefault(emptyList())
            .firstOrNull { it.name == name } ?: return null
        return if (sub.isEmpty()) ref.hostDir else File(ref.hostDir, sub)
    }
}