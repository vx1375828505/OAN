package com.ai.assistance.quro.sandbox

import com.ai.assistance.quro.agent.userask.WriteConfirmationGate
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/**
 * [T-audit-formal-guard] 正式稿的**执行层**隔离：快照 + 批准外变更回滚。
 *
 * 为什么文本解析不够：[WriteConfirmationGate] 只能看见命令文本里**字面出现**
 * 的绝对路径。未知命令（如 `python3 -c`）完全可以把正式稿路径拼出来
 * （字符串拼接、chr()、读配置文件、遍历目录），文本里只留一个已批准的
 * 可见路径就过门。执行层也没有现成的只读隔离可用：
 * - PRoot 的 `-b` bind 没有只读修饰（见 PRootKernel 对只读挂载的注释），
 *   挂载进 guest 的目录就是宿主目录本身；
 * - guest 进程与 app 同 UID，正式稿文件对它天然可写；
 * - chmod 只读挡不住同 UID 进程自己 chmod 回来。
 *
 * 事前预防在 WriteConfirmationGate：正式稿保护生效时任意 shell 写操作
 * 必须可证明被约束在已批准草稿内，证明不了直接拒绝、不执行。本类是
 * **第二道恢复防线**，兜住符号链接逃逸等静态证明看不见的落点。
 *
 * 恢复机制：**执行前把挂载树
 * （正式稿所在的用户挂载目录）快照到 app 私有目录，执行后逐文件比对，
 * 批准范围之外的任何新建 / 修改 / 删除一律回滚**，并把回滚清单报回
 * 工具结果、退出码改非零。批准子树不快照（那里的写入本来就被批准），
 * 可证明只读的命令不快照（白名单命令写不了盘，见
 * [WriteConfirmationGate.isProvablyReadOnlyShell]）。
 *
 * 这**不是** OS 级沙箱，残余风险必须说清：
 * - 命令在运行期间确实能读到正式稿、也能短暂改它；回滚发生在命令结束
 *   之后。命令若把改动外发（网络）或读走内容，回滚追不回来。
 * - 后台脱离进程（nohup / setsid）在回滚之后再写，追不回来。
 * - PRoot 不是安全边界：蓄意逃逸 guest 路径翻译的进程理论上能碰到
 *   app 私有目录里的备份本身。
 * - 命令运行期间用户（或另一会话已批准的写入）在挂载里做的合法修改，
 *   与命令的未批准修改无法区分，会被一并回滚。所以受保护的命令在
 *   [ExecutionCoordinator] 里全局串行，且长命令期间别在挂载里手动改稿。
 * - 只比对内容哈希：仅改 mtime / 权限不回滚（内容未动）。
 * - 进程在命令中途被杀：备份保留在私有目录，下一次受保护命令会报
 *   警告但不自动回滚（怕把用户事后合法编辑一并退掉），需人工核对。
 *
 * 快照失败（挂载过大、文件不可读）时抛 [GuardException]，调用方必须
 * fail-closed：不执行命令，而不是无保护执行。
 */
object FormalMountGuard {

    /** 快照总字节上限。正式稿是文本，远到不了；超限说明挂的是大媒体目录。 */
    const val MAX_SNAPSHOT_BYTES: Long = 512L * 1024 * 1024

    /** 快照文件数上限。 */
    const val MAX_SNAPSHOT_FILES: Int = 50_000

    /** 回滚失败时在备份目录里留的标记：这类备份不再当作「中途被杀」提示。 */
    const val FAILED_MARKER = "RESTORE-FAILED"

    private const val MANIFEST = "manifest.json"

    /** 与 WriteConfirmationGate 相同的绝对路径 token 口径，用于从批准整句里抽路径。 */
    private val PATH_TOKEN = Regex("""(?<![A-Za-z0-9_.:\-/])/[^\s"'`;|&<>()]+""")

    /** 一个用户挂载：guest 前缀（如 `/var/minis/mounts/小说`）到宿主目录。 */
    data class MountRoot(val guestPrefix: String, val hostDir: File)

    class GuardException(message: String) : Exception(message)

    /** 回滚结果：[changedGuestPaths] 是被回滚的批准外变更，[failures] 非空时备份保留。 */
    data class RestoreReport(
        val changedGuestPaths: List<String>,
        val failures: List<String>,
        val backupDir: File,
    )

    internal enum class EntryType { FILE, DIR, SYMLINK, OTHER }

    private data class Current(val type: EntryType, val file: File, val guest: String)

    internal data class Entry(
        val mountIndex: Int,
        val rel: String,
        val type: EntryType,
        val sha256: String?,
        val mtime: Long,
        val linkTarget: String?,
    )

    /** 这条命令是否需要执行层保护：可证明只读的不需要，其余一律需要。 */
    fun requiresGuard(command: String): Boolean =
        !WriteConfirmationGate.isProvablyReadOnlyShell(command)

    /**
     * 执行前快照。批准子树内的文件不复制（写入已被批准），其余文件逐个
     * 复制到 [backupParent] 下的新目录并记 SHA-256；目录与符号链接记结构。
     * 任一步失败都抛 [GuardException] 且清掉半成品备份，调用方不得执行命令。
     */
    fun capture(
        backupParent: File,
        mounts: List<MountRoot>,
        approvedPaths: Set<String>,
        maxBytes: Long = MAX_SNAPSHOT_BYTES,
        maxFiles: Int = MAX_SNAPSHOT_FILES,
    ): Snapshot {
        val approved: Set<String> = expandApprovals(approvedPaths, mounts)
        val backupDir = File(backupParent, UUID.randomUUID().toString())
        try {
            if (!backupDir.mkdirs() && !backupDir.isDirectory) {
                throw GuardException("无法创建正式稿快照目录：${backupDir.absolutePath}")
            }
            val entries: MutableList<Entry> = mutableListOf()
            var totalBytes = 0L
            var fileCount = 0
            mounts.forEachIndexed { index, mount ->
                if (!mount.hostDir.isDirectory) {
                    throw GuardException("挂载目录不可用，无法快照正式稿：${mount.guestPrefix}")
                }
                walk(mount) { rel, file, guest ->
                    when {
                        Files.isSymbolicLink(file.toPath()) -> {
                            if (!isAuthorized(guest, approved)) {
                                entries += Entry(
                                    index, rel, EntryType.SYMLINK, null, file.lastModified(),
                                    runCatching { Files.readSymbolicLink(file.toPath()).toString() }
                                        .getOrElse { throw GuardException("无法读取符号链接：$guest") },
                                )
                            }
                            false
                        }
                        file.isDirectory -> {
                            if (isAuthorized(guest, approved)) {
                                false // 批准子树整棵跳过：那里的写入已被批准
                            } else {
                                entries += Entry(index, rel, EntryType.DIR, null, file.lastModified(), null)
                                true
                            }
                        }
                        file.isFile -> {
                            if (!isAuthorized(guest, approved)) {
                                fileCount++
                                if (fileCount > maxFiles) {
                                    throw GuardException(
                                        "挂载内文件超过 $maxFiles 个，正式稿快照无法完成，命令未执行。" +
                                            "请缩小挂载范围，或改用 file_write 等按路径批准的工具。",
                                    )
                                }
                                totalBytes += file.length()
                                if (totalBytes > maxBytes) {
                                    throw GuardException(
                                        "挂载内容超过 ${maxBytes / (1024 * 1024)}MB，正式稿快照无法完成，命令未执行。" +
                                            "请缩小挂载范围，或改用 file_write 等按路径批准的工具。",
                                    )
                                }
                                val dest = backupFile(backupDir, index, rel)
                                dest.parentFile?.mkdirs()
                                val sha = copyAndHash(file, dest)
                                    ?: throw GuardException("无法读取挂载内文件，正式稿快照未完成：$guest")
                                entries += Entry(index, rel, EntryType.FILE, sha, file.lastModified(), null)
                            }
                            false
                        }
                        else -> {
                            if (!isAuthorized(guest, approved)) {
                                entries += Entry(index, rel, EntryType.OTHER, null, file.lastModified(), null)
                            }
                            false
                        }
                    }
                }
            }
            writeManifest(backupDir, mounts, approved, entries)
            return Snapshot(backupDir, mounts, approved, entries)
        } catch (e: GuardException) {
            backupDir.deleteRecursively()
            throw e
        } catch (e: Exception) {
            backupDir.deleteRecursively()
            throw GuardException("正式稿快照失败，命令未执行：${e.message}")
        }
    }

    /** 上次进程中途被杀留下的快照目录（有清单、无失败标记）。只提示，不自动回滚。 */
    fun staleBackups(backupParent: File): List<File> =
        backupParent.listFiles()
            ?.filter { it.isDirectory && File(it, MANIFEST).isFile && !File(it, FAILED_MARKER).exists() }
            ?.sortedBy { it.lastModified() }
            .orEmpty()

    class Snapshot internal constructor(
        val backupDir: File,
        private val mounts: List<MountRoot>,
        private val approved: Set<String>,
        private val entries: List<Entry>,
    ) {
        /**
         * 执行后比对并回滚批准外变更：新建的删掉、改过的恢复、删掉的补回。
         * 批准子树内的变更原样保留。返回被回滚的 guest 路径清单与失败清单。
         */
        fun restoreUnauthorized(): RestoreReport {
            val changed: MutableSet<String> = sortedSetOf()
            val failures: MutableList<String> = mutableListOf()
            val snapshotKeys: Set<Pair<Int, String>> = entries.map { e: Entry -> e.mountIndex to e.rel }.toSet()

            // 现状扫描（与快照同一口径：批准子树整棵跳过）。
            val current: MutableMap<Pair<Int, String>, Current> = mutableMapOf()
            mounts.forEachIndexed { index, mount ->
                if (!mount.hostDir.isDirectory) {
                    failures += "挂载目录已不可用，无法核对：${mount.guestPrefix}"
                    return@forEachIndexed
                }
                walk(mount) { rel, file, guest ->
                    val type = when {
                        Files.isSymbolicLink(file.toPath()) -> EntryType.SYMLINK
                        file.isDirectory -> EntryType.DIR
                        file.isFile -> EntryType.FILE
                        else -> EntryType.OTHER
                    }
                    current[index to rel] = Current(type, file, guest)
                    type == EntryType.DIR && !isAuthorized(guest, approved)
                }
            }

            // 第一步：删掉快照里没有、又不在批准内的新建条目（深的先删）。
            val created = current.entries
                .filter { (key, cur) ->
                    key !in snapshotKeys &&
                        !isAuthorized(cur.guest, approved) &&
                        !isAncestorOfApproved(cur.guest, approved)
                }
                .sortedByDescending { e: Map.Entry<Pair<Int, String>, Current> -> e.key.second.count { c: Char -> c == '/' } }
            for ((_, cur) in created) {
                val removed = runCatching { Files.deleteIfExists(cur.file.toPath()) }.getOrDefault(false)
                if (removed || !cur.file.exists()) {
                    changed += cur.guest
                } else {
                    failures += "无法删除批准外新建条目：${cur.guest}"
                }
            }

            // 第二步：按快照恢复被改 / 被删的条目（浅的先恢复，目录先于文件）。
            for (entry: Entry in entries.sortedBy { e: Entry -> e.rel.count { c: Char -> c == '/' } }) {
                val mount = mounts[entry.mountIndex]
                val guest = guestOf(mount, entry.rel)
                val target = File(mount.hostDir, entry.rel)
                val cur = current[entry.mountIndex to entry.rel]
                when (entry.type) {
                    EntryType.DIR -> {
                        if (cur == null || cur.type != EntryType.DIR) {
                            if (cur != null) runCatching { Files.deleteIfExists(target.toPath()) }
                            if (target.mkdirs() || target.isDirectory) {
                                changed += guest
                            } else {
                                failures += "无法恢复被删目录：$guest"
                            }
                        }
                    }
                    EntryType.FILE -> {
                        val intact = cur != null && cur.type == EntryType.FILE &&
                            hashFile(target) == entry.sha256
                        if (!intact) {
                            val ok = runCatching {
                                if (cur != null && cur.type != EntryType.FILE) {
                                    Files.deleteIfExists(target.toPath())
                                }
                                target.parentFile?.mkdirs()
                                val sha = copyAndHash(backupFile(backupDir, entry.mountIndex, entry.rel), target)
                                sha != null && sha == entry.sha256
                            }.getOrDefault(false)
                            if (ok) {
                                target.setLastModified(entry.mtime)
                                changed += guest
                            } else {
                                failures += "无法恢复被改正式文件：$guest"
                            }
                        }
                    }
                    EntryType.SYMLINK -> {
                        val curTarget = if (cur?.type == EntryType.SYMLINK) {
                            runCatching { Files.readSymbolicLink(target.toPath()).toString() }.getOrNull()
                        } else {
                            null
                        }
                        if (curTarget != entry.linkTarget) {
                            val ok = runCatching {
                                Files.deleteIfExists(target.toPath())
                                target.parentFile?.mkdirs()
                                Files.createSymbolicLink(
                                    target.toPath(),
                                    java.nio.file.Paths.get(entry.linkTarget),
                                )
                                true
                            }.getOrDefault(false)
                            if (ok) changed += guest else failures += "无法恢复符号链接：$guest"
                        }
                    }
                    EntryType.OTHER -> {
                        if (cur == null || cur.type != EntryType.OTHER) {
                            failures += "特殊文件被改动且无法自动恢复：$guest"
                        }
                    }
                }
            }
            return RestoreReport(changed.toList(), failures, backupDir)
        }

        /** 回滚干净后删掉备份；有失败时保留并打标记，供人工恢复。 */
        fun discard(report: RestoreReport) {
            if (report.failures.isEmpty()) {
                backupDir.deleteRecursively()
            } else {
                runCatching { File(backupDir, FAILED_MARKER).writeText(report.failures.joinToString("\n")) }
            }
        }
    }

    /**
     * 深度优先遍历挂载。回调返回是否继续下钻该目录；符号链接永不下钻
     * （链接可能指向挂载外，跟着走会把快照范围放大到整个文件系统）。
     */
    private fun walk(mount: MountRoot, visit: (rel: String, file: File, guest: String) -> Boolean) {
        fun recurse(dir: File, relPrefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name }
                ?: throw GuardException("无法列出挂载目录：${guestOf(mount, relPrefix)}")
            for (child in children) {
                val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                if (visit(rel, child, guestOf(mount, rel))) recurse(child, rel)
            }
        }
        recurse(mount.hostDir, "")
    }

    private fun guestOf(mount: MountRoot, rel: String): String =
        if (rel.isEmpty()) mount.guestPrefix else "${mount.guestPrefix}/$rel"

    private fun backupFile(backupDir: File, mountIndex: Int, rel: String): File =
        File(File(backupDir, "data/$mountIndex"), rel)

    /** [guest] 本身或其下被批准。按分段比，`/挂载/书` 不覆盖 `/挂载/书2`。 */
    private fun isAuthorized(guest: String, approved: Set<String>): Boolean =
        approved.any { guest == it || guest.startsWith("$it/") }

    /** [guest] 是某个批准路径的祖先目录（批准文件所在的目录本身不算越权新建）。 */
    private fun isAncestorOfApproved(guest: String, approved: Set<String>): Boolean =
        approved.any { it.startsWith("$guest/") }

    /**
     * 把批准集合展开成规范 guest 路径：整句批准里抽绝对路径 token；
     * 宿主路径形式的批准（`/storage/...`）换算成对应 guest 路径。
     */
    private fun expandApprovals(approvals: Set<String>, mounts: List<MountRoot>): Set<String> {
        val out = mutableSetOf<String>()
        for (approval in approvals) {
            val candidates = listOf(approval.trim()) +
                PATH_TOKEN.findAll(approval).map {
                    it.value.trimEnd('，', '。', '；', '、', '）', ')', ']', '}', ',', '.', ';', ':')
                }
            for (candidate in candidates) {
                val normalized = normalize(candidate) ?: continue
                if (!normalized.startsWith("/") || normalized == "/") continue
                out += normalized
                for (mount in mounts) {
                    val host = normalize(mount.hostDir.absolutePath) ?: continue
                    if (normalized == host) {
                        out += mount.guestPrefix
                    } else if (normalized.startsWith("$host/")) {
                        out += mount.guestPrefix + normalized.removePrefix(host)
                    }
                }
            }
        }
        return out
    }

    private fun normalize(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val normalized = runCatching {
            java.nio.file.Paths.get(t).normalize().toString()
        }.getOrNull() ?: return null
        return normalized.replace('\\', '/').trimEnd('/').ifEmpty { "/" }
    }

    /** 复制并返回内容 SHA-256；读不到返回 null（调用方 fail-closed）。 */
    private fun copyAndHash(src: File, dest: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        src.inputStream().use { input ->
            dest.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    output.write(buf, 0, n)
                }
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun hashFile(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** 清单落盘：进程中途被杀时，靠它知道这份备份护的是哪些挂载、批了哪些路径。 */
    private fun writeManifest(
        backupDir: File,
        mounts: List<MountRoot>,
        approved: Set<String>,
        entries: List<Entry>,
    ) {
        val root = JSONObject()
        root.put("createdAtMs", System.currentTimeMillis())
        root.put("mounts", JSONArray().apply {
            mounts.forEach { m ->
                put(JSONObject().put("guest", m.guestPrefix).put("host", m.hostDir.absolutePath))
            }
        })
        root.put("approved", JSONArray(approved.toList()))
        root.put("entries", JSONArray().apply {
            entries.forEach { e ->
                put(
                    JSONObject()
                        .put("mount", e.mountIndex)
                        .put("rel", e.rel)
                        .put("type", e.type.name)
                        .put("sha256", e.sha256 ?: JSONObject.NULL)
                        .put("mtime", e.mtime)
                        .put("linkTarget", e.linkTarget ?: JSONObject.NULL),
                )
            }
        })
        File(backupDir, MANIFEST).writeText(root.toString(), Charsets.UTF_8)
    }
}
