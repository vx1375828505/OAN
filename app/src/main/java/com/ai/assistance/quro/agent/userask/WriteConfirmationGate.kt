package com.ai.assistance.quro.agent.userask

import org.json.JSONObject

/**
 * 写前确认硬门（纯 Kotlin + org.json，不碰 Android SDK，便于 JVM 单测）。
 *
 * 为什么要有「硬」门：提示词只能**建议**模型先征得同意，一条复读的历史调用、
 * 一次被改写的工具参数就能绕过去。所以真正的拦截放在调度器里——`executeTool`
 * 在 `when (name)` 之前先过这道门：本轮没有一条 `user_ask(confirm)` 批准过这次写入的
 * 目标路径，就直接返回拒绝结果，不落盘。
 *
 * 判定口径：
 * 1. 不在 [WRITE_TOOLS] 里的工具一律放行（读工具、浏览器都不受影响）；`shell_execute` 例外，
 *    见第 6 条——它不在 [WRITE_TOOLS] 里，但可能是最顺手的一把写文件的刀。
 * 2. 从参数里取目标路径：先 `path`（file_write / file_edit），再 `project_path`
 *    （novel_write / novel_polish / novel_memory_save），
 *    取到后先做 `..` 归一化，归一化失败直接拒绝（否则 `/a/书/../书2/x` 能绕过前缀判定）。
 * 3. 本轮批准过的条目只要有一条**就是**目标路径、**覆盖**目标路径（批准的是目录），
 *    或**落在**目标路径之下，就放行。比较按路径分段（[isSameOrUnder]），不再裸比字符串：
 *    `/…/我的书` 不能匹配 `/…/我的书2/x.md`。
 * 4. 否则返回拒绝原因——固定话术，模型据此补一次 user_ask 再重试。
 * 5. `user_ask` 被用户关掉时（[userAskEnabled] = false）写操作一律拒绝并指路设置项：
 *    拿不到批准就等于永远被拒，静默拒绝会让用户只看到「要批准」却找不到地方批。
 * 6. `shell_execute` 是 **deny-by-default**（旧口径只认一张写模式清单，`python3 -c`
 *    写文件、`perl -i`、`install`、`rsync`、`tar`、`curl -o` 全都能绕过去）：
 *    - 先按管道 / 序列（`|`、`||`、`&&`、`;`、`&`、换行）拆段，**每一段**都必须是
 *      可证明只读的白名单命令（含参数级检查：`sort -o`、`uniq` 第二个位置参数、
 *      `find -delete`/`-exec`、`tree -o`、`date -s`、`file -C`、`tail -f`、`rg --pre`、
 *      `printf -v` 都不算只读），整条命令才免批准放行；git 只放行只读子命令
 *      （含 branch / remote / config / reflog 的只读形态，`-c`、`--exec-path`、
 *      `--output`、`--ext-diff` 等能执行外部程序或写文件的参数一律不算只读）。
 *    - 命令替换、反引号、进程替换、heredoc / herestring、子 shell、未加引号的
 *      `$` 展开（变量值未知，可能展开成 `-delete` 这类参数）一律 fail-closed。
 *    - 重定向只放行三类无害形态：输入重定向（只读打开）、fd 复制（如 `2>&1`）、
 *      输出到 `/dev/null`（直接丢弃，不落盘；`/dev/stdout` 可能别名到真实文件，不放行）。
 *      其余输出重定向按写处理，相对路径目标无法核对、直接拒绝并要求改绝对路径。
 *    - 不满足只读证明的命令（未知命令、解释器、env / command 等包装器、包管理器、
 *      网络抓取、归档工具、xargs、sed / awk 等）按「可能写盘」处理：命令里出现的
 *      **每个**绝对路径都要被批准覆盖（`/dev/null` 与系统 bin 目录下的可执行文件
 *      本身除外，它们不是写入目标）；抽不到绝对路径、或含相对 `..` 遍历时直接拒绝，
 *      要求先 user_ask 说明要写哪个目录、并把目标改成完整绝对路径。
 *
 * 取不到路径时也拒绝：这几个工具的 `project_path` 都有默认值，参数缺省不等于没有目标，
 * 放行等于给默认目录开了一个后门。
 *
 * 7. 文本解析有天花板：第 6 条只能看见命令里字面出现的路径，未知命令
 *    （`python3 -c` 拼路径、遍历目录）能把正式稿路径藏起来，只留一个
 *    已批准的可见路径过门。所以 shell 还有**执行层**第二道防线
 *    （FormalMountGuard，ExecutionCoordinator 调用）：非只读命令执行前
 *    快照用户挂载树、执行后回滚批准范围之外的变更。有限批准只批准
 *    可见路径，绝不放大成整个挂载的写权限。
 * 8. 快照回滚是事后恢复、不是事前预防（Dot 复审）：正式稿保护生效时
 *    （[check] 的 formalDraftProtection，用户挂载存在），shell 写操作
 *    必须**可证明被约束**才放行——每段要么可证明只读，要么是操作数
 *    全部为已批准绝对路径的简单文件命令（cp/mv/rm/mkdir/rmdir/touch/
 *    tee/dd），且挂载内的写入只能落草稿目录。解释器、包装器、下载、
 *    归档、包管理器、未知命令等任意执行一律拒绝，批准也不能授权；
 *    写稿改走受控的草稿/作者确认文件接口（novel_write、file_write、
 *    file_edit）。FormalMountGuard 快照保留为第二道恢复防线。
 */
object WriteConfirmationGate {

    /** shell 的注册名（AgentTools.shellExecuteDefinition）。 */
    private const val SHELL_TOOL = "shell_execute"

    /** 会落盘的工具。新增写工具时记得加进来。 */
    private val WRITE_TOOLS = setOf(
        "file_write",
        "file_edit",
        "novel_write",
        "novel_polish",
        "novel_memory_save",
    )

    /** 这些工具的部分 action 是只读的，不该被写前确认拦住。 */
    private val READ_ONLY_ACTIONS = mapOf(
        "novel_write" to setOf("list", "read", "search", "stats", "rule", "versions"),
        "novel_polish" to setOf("prepare"),
    )

    /**
     * shell 只读白名单：只有这些命令（且参数过关，见 [isReadOnlySegment]）免批准。
     * 不在表里的——解释器（python3 / perl / node / sh -c…）、包装器（env / command /
     * sudo / timeout / xargs / busybox…）、包管理器、curl / wget、tar / unzip、
     * sed / awk、未知命令——一律按可能写盘处理，要求批准。
     * `cd` 只改 shell 自己的工作目录、不落盘，且后续每段仍逐段判定、相对写目标
     * 仍会被拒，所以放行 `cd 目录 && ls` 这类组合。
     */
    private val READ_ONLY_COMMANDS = setOf(
        "ls", "cat", "head", "tail", "wc", "grep", "egrep", "fgrep", "rgrep", "rg",
        "find", "stat", "file", "tree", "pwd", "echo", "printf", "which", "whoami",
        "id", "date", "uname", "df", "du", "ps", "basename", "dirname", "realpath",
        "readlink", "sha256sum", "md5sum", "sha1sum", "sha224sum", "sha384sum",
        "sha512sum", "cksum", "b2sum", "cut", "tr", "sort", "uniq", "diff", "cmp",
        "true", "false", "test", "[", "git", "cd", ":",
    )

    /**
     * 允许用完整路径调用只读命令的系统目录。其它路径下的同名文件（如草稿目录里
     * 放一个叫 `ls` 的脚本）不是系统命令，按未知程序处理。
     */
    private val TRUSTED_BIN_DIRS = listOf("/bin/", "/usr/bin/", "/system/bin/")

    /** git 的**只读**子命令：放行（`git status` / `git log` / `git diff` 这类不该要批准）。 */
    private val GIT_READ_ONLY_SUBCOMMANDS = setOf(
        "status", "log", "diff", "show", "blame", "describe", "rev-parse", "rev-list",
        "ls-files", "shortlog", "cat-file", "reflog",
    )

    /** find 的写 / 执行动作：出现任一就不算只读（`-ls`、`-print`、`-printf` 是纯打印）。 */
    private val FIND_WRITE_ACTIONS = setOf(
        "-exec", "-execdir", "-ok", "-okdir", "-delete",
        "-fls", "-fprint", "-fprint0", "-fprintf",
    )

    /**
     * 命令里的绝对路径 token：`/` 开头且前一字符不是字母数字、`.`、`-`、`/`、`:`
     * 到空白或 shell 分隔符为止。前缀条件让 `s/a/b/`、`../x`、URL、scp 风格的
     * `git@host:foo/bar` 不被误抽成绝对路径，而引号内、`--output=` 后、括号后的
     * 真路径照常抽到。
     */
    private val SHELL_PATH_TOKEN = Regex("""(?<![A-Za-z0-9_.:\-/])/[^\s"'`;|&<>()]+""")

    /** fd 复制的目标：纯数字、可带结尾 `-`（移动 fd），或单独的 `-`（关闭）。 */
    private val FD_TARGET = Regex("""[0-9]+-?|-""")

    /** 不是写入目标的设备路径：丢弃 / 零 / 随机源，写不进去也读不出稿件。 */
    private val NON_TARGET_PATHS = setOf(
        "/dev/null", "/dev/zero", "/dev/full", "/dev/urandom", "/dev/random",
    )

    /**
     * 返回 null 表示放行；返回字符串表示拒绝，字符串本身就是要回给模型的 reason。
     *
     * @param toolName 即将执行的工具名
     * @param argsJson 模型给出的原始参数 JSON
     * @param approvals 本轮已获 user_ask(confirm) 批准的条目文本（整句或抽取出的路径）
     * @param userAskEnabled user_ask 工具开关；false 时写操作 fail-closed 并指路设置
     * @param strictScope [T-audit] 子代理传 true：批准必须是目标本身或其上级目录，
     *   不再接受「批准落在目标之下」——否则只被划了 `书/草稿` 的写手能借 novel_write
     *   （目标是整本书）改正文。
     */
    fun check(
        toolName: String,
        argsJson: String,
        approvals: Set<String>,
        userAskEnabled: Boolean = true,
        strictScope: Boolean = false,
        formalDraftProtection: Boolean = false,
    ): String? {
        if (toolName != SHELL_TOOL && toolName !in WRITE_TOOLS) return null
        // 只读动作放行：novel_write 的 read/list/search/stats/rule、novel_polish 的 prepare。
        // action 缺失或解析失败时不放行（fail-closed：宁可多问一次）。
        READ_ONLY_ACTIONS[toolName]?.let { allowed ->
            val action = actionOf(argsJson)
            if (action != null && allowed.contains(action)) return null
        }
        // user_ask 被关掉时无法获得批准，写操作一律拒绝并明确指路——
        // 否则用户会看到反复被拒却不知道原因（设置项把铁律架空了）。
        if (!userAskEnabled) {
            return "写前确认工具（user_ask）已关闭，写操作被拒绝。请到 设置 → 工具 开启 user_ask 后重试。"
        }
        if (toolName == SHELL_TOOL) return checkShellWrite(argsJson, approvals, formalDraftProtection)
        // [T-audit] 反向匹配（批准落在目标之下也放行）只留给「目标是整本书」的小说工具，
        // 而且只在主对话：file_write / file_edit 的目标就是要写的那个文件，
        // 只批准了 `书/正文/第3章.txt` 不能借此把 `path` 指向整本书。
        val allowChildApproval = !strictScope && toolName in NOVEL_PROJECT_TOOLS &&
            runCatching { JSONObject(argsJson).optString("path", "").isBlank() }.getOrDefault(false)

        val raw = targetPathOf(argsJson)
        // [严重] `..` 必须先归一化：`/a/书/../书2/x` 归一化前不会命中任何前缀判定。
        val path = raw?.let { normalizePath(it) }
        if (raw != null && path == null) {
            return "路径无法归一化（疑似非法字符），已拒绝：$raw。请改用规范绝对路径。"
        }
        val target = path ?: "无法从参数中解析路径"
        if (approvals.any { approvalCovers(it, target, allowChildApproval) }) return null
        return "需先通过 user_ask(confirm) 获得批准，未批准不落盘（目标：$target）"
    }

    /** 目标是 `project_path`（整本书）的写工具：批准书里任一文件/目录，就等于允许它动这本书。 */
    private val NOVEL_PROJECT_TOOLS = setOf(
        "novel_write", "novel_polish", "novel_memory_save",
    )

    /**
     * 命令是否**可证明只读**（口径与 [checkShellWrite] 的免批准分支完全一致，
     * 共用同一扫描器与白名单，避免两套口径漂移）。执行层 FormalMountGuard
     * 用它决定要不要快照挂载树：只读命令写不了盘，不快照；其余一律快照。
     */
    fun isProvablyReadOnlyShell(command: String): Boolean {
        if (command.isBlank()) return true
        val parsed = ShellScanner(command).parse()
        return !parsed.hasUnsafeConstruct && !parsed.hasUnsafeRedirection &&
            parsed.segments.all { isReadOnlySegment(it) }
    }

    /**
     * `shell_execute` 的判定（deny-by-default，口径见类 KDoc 第 6 条）：
     * 每段都可证明只读才免批准；否则命令里的每个绝对路径都要被批准覆盖，
     * 抽不到绝对路径（或目标是相对路径 / 相对 `..` 遍历）直接拒绝并指路。
     */
    private fun checkShellWrite(
        argsJson: String,
        approvals: Set<String>,
        formalDraftProtection: Boolean = false,
    ): String? {
        val command = runCatching { JSONObject(argsJson).optString("command", "") }.getOrNull().orEmpty()
        if (command.isBlank()) return null
        val parsed = ShellScanner(command).parse()
        if (!parsed.hasUnsafeConstruct && !parsed.hasUnsafeRedirection &&
            parsed.segments.all { isReadOnlySegment(it) }
        ) {
            return null
        }
        // [T-audit-formal-prevention] 正式稿保护生效时，任意 shell 写操作
        // 必须可证明被约束在已批准的草稿/非挂载路径内；证明不了直接拒绝，
        // user_ask 批准也不能把任意执行授权成正式稿写权限。快照回滚只是
        // 第二道恢复防线，不能替代事前拒绝。
        if (formalDraftProtection) {
            // 可证明被约束即直接放行，不再走下面「命令里每个绝对路径都要被批准」
            // 的通用判定：那条口径分不清读源与写目标，会把
            // `cat 正文/第3章.txt > 草稿/摘录.md`、`cp 正文/第3章.txt 草稿/副本.txt`
            // 这类只读正式稿、只写草稿的受约束流程误杀。受约束证明本身更强：
            // 写操作数与输出重定向已逐一核对批准覆盖且挂载内只落草稿目录，
            // 其余段可证明只读，任意执行仍在此拒绝。
            if (isProvablyConfinedWrite(parsed, approvals)) return null
            return "正式稿保护生效：shell 只能执行可证明只读的命令，或把简单文件操作" +
                "（cp/mv/rm/mkdir/touch/tee 等）约束在已批准的草稿目录内。" +
                "任意程序、解释器、下载与归档命令一律拒绝，批准也不能授权。" +
                "写稿请改用 novel_write / file_write / file_edit 等受控草稿接口。"
        }
        // 相对写目标无法核对是否落在批准目录内（cwd 未知）：哪怕命令里另有已批准的
        // 绝对路径，也不能放行 `cat 已批准文件 > ../正文.txt` 这类写法。
        if (parsed.redirects.any { it.isFileOutput && !it.target.startsWith("/") } ||
            hasRelativeParentTraversal(parsed)
        ) {
            return "命令的写入目标是相对路径，无法核对是否在批准目录内。请先用 user_ask(confirm) " +
                "说明要写哪个目录，并把命令里的目标改成完整绝对路径后重试。"
        }
        val targets = shellTargets(parsed.codeOnly)
        if (targets.isEmpty()) {
            return "命令可能写文件或执行未知程序，但没有可核对的绝对路径目标。请先用 user_ask(confirm) " +
                "说明要写哪个目录，并把命令里的目标改成完整绝对路径后重试。"
        }
        // [T-audit] shell 只认「批准是目标本身或其上级」：批准了 `书/正文/第3章.txt`
        // 不能放行 `rm -rf 书` 或 `rm -rf /var`（旧口径两头都算，等于一句批准放开整棵树）。
        val approved = targets.all { t -> approvals.any { approvalCovers(it, t, allowChild = false) } }
        if (approved) return null
        val joined = targets.joinToString("、")
        return "需先通过 user_ask(confirm) 获得批准，未批准不落盘（目标：$joined）"
    }


    /** 简单文件写命令：操作数全部可见时，写入范围可被静态证明。 */
    private val SIMPLE_WRITE_COMMANDS = setOf(
        "cp", "mv", "rm", "mkdir", "rmdir", "touch", "tee", "dd",
    )

    /** 挂载内允许 shell 写入的草稿目录名（新库 / 旧库 / 草稿分支区）。 */
    private val DRAFT_DIR_NAMES = setOf("草稿", "05_草稿", "草稿分支区")

    /** 正式稿目录名：草稿目录之下再出现它，说明路径绕回了正式稿。 */
    private val FORMAL_DIR_NAMES = setOf("正文", "03_正文")

    /**
     * 命令是否**可证明被约束**：无不安全构造；文件输出重定向目标全部是
     * 已批准的绝对路径且不在挂载正式区；每段要么可证明只读，要么是
     * [SIMPLE_WRITE_COMMANDS] 且其写操作数全部为已批准绝对路径（挂载内
     * 只许草稿目录）。通配/花括号展开、相对操作数、长选项、未知命令
     * 一律证明不了，返回 false。
     */
    private fun isProvablyConfinedWrite(parsed: ParsedShell, approvals: Set<String>): Boolean {
        if (parsed.hasUnsafeConstruct) return false
        if (parsed.redirects.any { it.isFileOutput && !isApprovedShellWriteTarget(it.target, approvals) }) {
            return false
        }
        if (parsed.segments.isEmpty()) return false
        return parsed.segments.all { segment ->
            isReadOnlySegment(segment) || isConfinedWriteSegment(segment, approvals)
        }
    }

    /** shell 写目标是否合规：绝对路径、被批准覆盖、挂载内只落草稿目录。 */
    private fun isApprovedShellWriteTarget(raw: String, approvals: Set<String>): Boolean {
        if (!raw.startsWith("/")) return false
        val target = normalizePath(raw) ?: return false
        if (target in NON_TARGET_PATHS) return true
        if (!approvals.any { approvalCovers(it, target, allowChild = false) }) return false
        if (!target.startsWith("/var/minis/mounts/")) return true
        val parts = target.split('/').filter { it.isNotEmpty() }
        val draftIndex = parts.indexOfFirst { it in DRAFT_DIR_NAMES }
        if (draftIndex < 0) return false
        return parts.drop(draftIndex + 1).none { it in FORMAL_DIR_NAMES }
    }

    /** 一段简单文件写命令是否被约束（口径见 [isProvablyConfinedWrite]）。 */
    private fun isConfinedWriteSegment(tokens: List<ShellToken>, approvals: Set<String>): Boolean {
        var rest = tokens
        while (rest.size > 1 && rest[0].text == "!") rest = rest.drop(1)
        if (rest.isEmpty()) return false
        val rawName = rest[0].text
        val name = when {
            rawName in SIMPLE_WRITE_COMMANDS -> rawName
            TRUSTED_BIN_DIRS.any { dir ->
                rawName.startsWith(dir) &&
                    rawName.removePrefix(dir) in SIMPLE_WRITE_COMMANDS &&
                    !rawName.removePrefix(dir).contains('/')
            } -> rawName.substringAfterLast('/')
            else -> return false
        }
        val args = rest.drop(1)
        if (args.any { it.hasUnquotedGlob || it.hasUnquotedBrace }) return false
        if (name == "dd") return isConfinedDd(args, approvals)
        val operands = mutableListOf<String>()
        var afterDoubleDash = false
        for (arg in args) {
            val t = arg.text
            when {
                afterDoubleDash -> operands += t
                t == "--" -> afterDoubleDash = true
                // 长选项的值可能藏路径（--target-directory=…），一律证明不了。
                t.startsWith("--") -> return false
                t.startsWith("-") && t.length > 1 -> {
                    // 只放行纯字母短选项簇；带数字/等号的形态可能带值。
                    if (!t.drop(1).all { it.isLetter() }) return false
                }
                else -> operands += t
            }
        }
        if (operands.isEmpty()) return false
        // 操作数必须是绝对路径：相对路径的落点取决于 cwd，证明不了。
        if (operands.any { !it.startsWith("/") }) return false
        val writeOperands = when (name) {
            // cp 的源是只读打开，只有最后一个操作数（目标）是写。
            "cp" -> if (operands.size < 2) return false else listOf(operands.last())
            // mv 的源会被删、目标会被写，全部算写操作数。
            else -> operands
        }
        return writeOperands.all { isApprovedShellWriteTarget(it, approvals) }
    }

    /** dd 只放行 if=/of=/bs=/count=/status= 形态，且 of= 必须是合规写目标。 */
    private fun isConfinedDd(args: List<ShellToken>, approvals: Set<String>): Boolean {
        var output: String? = null
        for (arg in args) {
            val t = arg.text
            val key = t.substringBefore('=', "")
            if (key !in setOf("if", "of", "bs", "count", "status")) return false
            if (key == "of") output = t.substringAfter('=')
            if (key == "if" && !t.substringAfter('=').startsWith("/")) return false
        }
        val target = output ?: return false
        return isApprovedShellWriteTarget(target, approvals)
    }

    /** 任一 token 含相对 `..` 路径分量（绝对路径里的 `..` 由归一化 + 批准覆盖判定）。 */
    private fun hasRelativeParentTraversal(parsed: ParsedShell): Boolean =
        parsed.segments.flatten().any { token ->
            val t = token.text
            !t.startsWith("/") && !t.contains("://") &&
                (t == ".." || t.contains("../") || t.endsWith("/.."))
        }

    /**
     * 一段命令是否可证明只读：命令名必须在白名单（裸名或系统 bin 目录下的同名文件），
     * 且参数级检查过关。赋值前缀（`FOO=bar ls`，可能是 LD_PRELOAD）、包装器、
     * 关键字（if / for / while / [[ …）都不在白名单里，天然落到要求批准一侧。
     */
    private fun isReadOnlySegment(tokens: List<ShellToken>): Boolean {
        var rest = tokens
        // `! grep -q …` 只是取反退出码，剥掉后按被取反的命令判定。
        while (rest.size > 1 && rest[0].text == "!") rest = rest.drop(1)
        if (rest.isEmpty()) return false
        val name = commandName(rest[0].text) ?: return false
        val args = rest.drop(1)
        return when (name) {
            "git" -> isReadOnlyGit(args)
            "find" -> isReadOnlyFind(args)
            "sort" -> isReadOnlySort(args)
            "uniq" -> isReadOnlyUniq(args)
            "tail" -> isReadOnlyTail(args)
            "tree" -> isReadOnlyTree(args)
            "file" -> isReadOnlyFile(args)
            "date" -> isReadOnlyDate(args)
            "printf" -> isReadOnlyPrintf(args)
            "rg" -> isReadOnlyRg(args)
            else -> true
        }
    }

    /** 裸名命中白名单，或系统 bin 目录下的白名单命令；其余返回 null（未知程序）。 */
    private fun commandName(raw: String): String? {
        if (raw in READ_ONLY_COMMANDS) return raw
        for (dir in TRUSTED_BIN_DIRS) {
            if (raw.startsWith(dir)) {
                val base = raw.removePrefix(dir)
                if (base in READ_ONLY_COMMANDS && !base.contains('/')) return base
            }
        }
        return null
    }

    /**
     * 短选项簇里是否出现危险字母。带值选项（[valueChars]）之后的部分是它的值、
     * 不再是选项，如 `sort -to` 是分隔符 `o` 而不是输出选项，扫描到带值字母即停。
     */
    private fun shortClusterHas(
        args: List<ShellToken>,
        dangerous: Set<Char>,
        valueChars: Set<Char>,
    ): Boolean {
        for (arg in args) {
            val t = arg.text
            if (t == "--") break
            if (!t.startsWith("-") || t.startsWith("--") || t.length < 2) continue
            for (ch in t.drop(1)) {
                if (ch in dangerous) return true
                if (ch in valueChars) break
            }
        }
        return false
    }

    /**
     * `--` 之前是否有以通配符 / 花括号开头的未加引号 token。这类 token 展开后可能
     * 变成选项（如目录里有个名为 `-o` 的文件时 `sort` 的通配参数），参数敏感的
     * 命令不接受；带目录前缀的通配（展开结果仍是路径）不受影响。
     */
    private fun hasGlobOrBraceHeadBeforeDoubleDash(args: List<ShellToken>): Boolean {
        for (arg in args) {
            if (arg.text == "--") break
            val head = arg.text.firstOrNull() ?: continue
            if ((arg.hasUnquotedGlob || arg.hasUnquotedBrace) && head in "*?[{") return true
        }
        return false
    }

    /** find：无写 / 执行动作即只读；模式参数的值跳过判定（`-name -delete` 是找名为 -delete 的文件）。 */
    private fun isReadOnlyFind(args: List<ShellToken>): Boolean {
        val valueOptions = setOf(
            "-name", "-iname", "-lname", "-ilname", "-path", "-ipath", "-wholename",
            "-iwholename", "-regex", "-iregex", "-printf", "-type", "-xtype", "-perm",
            "-user", "-group", "-uid", "-gid", "-size", "-mtime", "-atime", "-ctime",
            "-mmin", "-amin", "-cmin", "-newer", "-anewer", "-cnewer", "-newermt",
            "-samefile", "-context", "-files0-from", "-maxdepth", "-mindepth", "-D", "-O",
        )
        var i = 0
        while (i < args.size) {
            val t = args[i].text
            if (t in FIND_WRITE_ACTIONS) return false
            if (t in valueOptions) {
                // 模式值未加引号且以通配符开头时，展开结果会插入额外 token，
                // 可能把 -delete 之类动作拼进表达式；要求给模式加引号。
                val value = args.getOrNull(i + 1)
                val valueHead = value?.text?.firstOrNull()
                if (value != null && (value.hasUnquotedGlob || value.hasUnquotedBrace) &&
                    valueHead != null && valueHead in "*?[{"
                ) {
                    return false
                }
                i += 2
                continue
            }
            val head = t.firstOrNull()
            if ((args[i].hasUnquotedGlob || args[i].hasUnquotedBrace) &&
                head != null && head in "*?[{"
            ) {
                return false
            }
            i++
        }
        return true
    }

    /** sort：`-o` / `--output` 写文件，`--compress-program` 执行外部程序，`-T` 往指定目录写临时文件。 */
    private fun isReadOnlySort(args: List<ShellToken>): Boolean {
        if (shortClusterHas(args, dangerous = setOf('o', 'T'), valueChars = setOf('k', 't', 'S'))) return false
        if (args.any {
                it.text.startsWith("--out") || it.text.startsWith("--compress") ||
                    it.text.startsWith("--temp")
            }
        ) {
            return false
        }
        return !hasGlobOrBraceHeadBeforeDoubleDash(args)
    }

    /** uniq：第二个位置参数是输出文件（会被截断）；通配位置参数展开个数未知，同样拒绝。 */
    private fun isReadOnlyUniq(args: List<ShellToken>): Boolean {
        var positionals = 0
        var afterDoubleDash = false
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            val t = arg.text
            when {
                afterDoubleDash -> {
                    positionals++
                    if (arg.hasUnquotedGlob || arg.hasUnquotedBrace) return false
                    i++
                }
                t == "--" -> {
                    afterDoubleDash = true
                    i++
                }
                t.startsWith("--") -> {
                    when (t.substringBefore('=')) {
                        "--skip-fields", "--skip-chars", "--check-chars" ->
                            i += if ('=' in t) 1 else 2
                        "--count", "--repeated", "--unique", "--ignore-case",
                        "--zero-terminated", "--all-repeated", "--group",
                        "--help", "--version" -> i++
                        else -> return false
                    }
                }
                t.startsWith("-") && t.length > 1 -> {
                    var consumedNext = false
                    val chars = t.drop(1)
                    for ((idx, ch) in chars.withIndex()) {
                        when (ch) {
                            'c', 'd', 'u', 'i', 'z', 'D' -> Unit
                            'f', 's', 'w' -> {
                                if (idx == chars.lastIndex) consumedNext = true
                                break
                            }
                            else -> return false
                        }
                    }
                    i += if (consumedNext) 2 else 1
                }
                else -> {
                    positionals++
                    if (arg.hasUnquotedGlob || arg.hasUnquotedBrace) return false
                    i++
                }
            }
        }
        return positionals <= 1
    }

    /** tail：`-f` / `-F` 是只读但会一直阻塞到超时，不免批准（批准后仍可执行）。 */
    private fun isReadOnlyTail(args: List<ShellToken>): Boolean {
        if (shortClusterHas(args, dangerous = setOf('f', 'F'), valueChars = setOf('n', 'c', 's'))) return false
        return args.none {
            it.text.startsWith("--fol") || it.text.startsWith("--ret") || it.text.startsWith("--pi")
        }
    }

    /** tree：`-o` 把目录树写进文件。 */
    private fun isReadOnlyTree(args: List<ShellToken>): Boolean {
        if (shortClusterHas(args, dangerous = setOf('o'), valueChars = setOf('L', 'I', 'P', 'H', 'T'))) return false
        return args.none { it.text.startsWith("--out") }
    }

    /** file：`-C` / `--compile` 编译 magic 文件并落盘。 */
    private fun isReadOnlyFile(args: List<ShellToken>): Boolean {
        if (shortClusterHas(args, dangerous = setOf('C'), valueChars = setOf('m', 'F', 'e', 'P'))) return false
        return args.none { it.text.startsWith("--comp") }
    }

    /** date：`-s` / `--set` 改系统时间；无 `+` 前缀的位置参数在 busybox 上也是设时间。 */
    private fun isReadOnlyDate(args: List<ShellToken>): Boolean {
        if (shortClusterHas(args, dangerous = setOf('s'), valueChars = setOf('d', 'f', 'r', 'I'))) return false
        var i = 0
        while (i < args.size) {
            val t = args[i].text
            when {
                t.startsWith("--s") -> return false
                t == "-d" || t == "-f" || t == "-r" ||
                    t == "--date" || t == "--file" || t == "--reference" || t == "--rfc-3339" -> i += 2
                t.startsWith("-") || t.startsWith("+") -> i++
                else -> return false
            }
        }
        return true
    }

    /** printf：bash 内建的 `-v` 给变量赋值（可改 PATH 影响后续段），不免批准。 */
    private fun isReadOnlyPrintf(args: List<ShellToken>): Boolean {
        if (args.isEmpty()) return true
        val first = if (args[0].text == "--") args.getOrNull(1) else args[0]
        if (first == null) return true
        if (first.text == "-v" || first.text.startsWith("-v")) return false
        val head = first.text.firstOrNull()
        if ((first.hasUnquotedGlob || first.hasUnquotedBrace) &&
            head != null && head in "*?[{"
        ) {
            return false
        }
        return true
    }

    /** rg：`--pre` / `--hostname-bin` 会执行外部程序。 */
    private fun isReadOnlyRg(args: List<ShellToken>): Boolean =
        args.none {
            it.text == "--pre" || it.text.startsWith("--pre=") ||
                it.text == "--pre-glob" || it.text.startsWith("--pre-glob=") ||
                it.text == "--hostname-bin" || it.text.startsWith("--hostname-bin=")
        }

    /**
     * git 是否只读。全局参数里 `-c` / `--config-env` 能注入 `core.pager` 等
     * 执行外部程序的配置、`--exec-path` 能换掉子命令的查找目录、`-p` 强制走 pager，
     * 都不算只读；未知全局参数同样 fail-closed。子命令只放行
     * [GIT_READ_ONLY_SUBCOMMANDS] 与 branch / remote / config 的只读形态，
     * 其余（变更类、tag、stash、未知子命令含配置别名）一律要求批准。
     */
    private fun isReadOnlyGit(args: List<ShellToken>): Boolean {
        var i = 0
        var sub: String? = null
        while (i < args.size) {
            val t = args[i].text
            when {
                t == "--no-pager" || t == "-P" || t == "--literal-pathspecs" ||
                    t == "--glob-pathspecs" || t == "--noglob-pathspecs" ||
                    t == "--icase-pathspecs" || t == "--no-optional-locks" ||
                    t == "--version" -> i++
                t == "-C" || t == "--git-dir" || t == "--work-tree" ||
                    t == "--namespace" || t == "--super-prefix" -> i += 2
                t.startsWith("--git-dir=") || t.startsWith("--work-tree=") ||
                    t.startsWith("--namespace=") || t.startsWith("--super-prefix=") -> i++
                t.startsWith("-C") && t.length > 2 -> i++
                t.startsWith("-") -> return false
                else -> {
                    sub = t
                    i++
                    break
                }
            }
        }
        val name = sub ?: return args.any { it.text == "--version" }
        val subArgs = args.drop(i)
        // --help / -h 会打开 man 页（执行外部程序），不免批准。
        if (subArgs.takeWhile { it.text != "--" }.any { it.text == "--help" || it.text == "-h" }) return false
        if (hasGlobOrBraceHeadBeforeDoubleDash(subArgs)) return false
        return when (name) {
            in GIT_READ_ONLY_SUBCOMMANDS -> isReadOnlyGitSubcommand(name, subArgs)
            "branch" -> isReadOnlyGitBranch(subArgs)
            "remote" -> isReadOnlyGitRemote(subArgs)
            "config" -> isReadOnlyGitConfig(subArgs)
            else -> false
        }
    }

    /** 只读子命令的参数级检查：`--output` 写文件，`--ext-diff` / `--textconv` 执行配置里的驱动。 */
    private fun isReadOnlyGitSubcommand(name: String, args: List<ShellToken>): Boolean {
        if (args.any {
                it.text == "--output" || it.text.startsWith("--output=") ||
                    (it.text.startsWith("--out") && !it.text.startsWith("--output-")) ||
                    it.text == "--ext-diff" || it.text == "--textconv" ||
                    it.text.startsWith("--open-files")
            }
        ) {
            return false
        }
        return when (name) {
            // reflog expire / delete 会删引用日志，只有查看形态只读。
            "reflog" -> {
                val first = args.firstOrNull { !it.text.startsWith("-") }?.text
                first == null || first == "show" || first == "exists"
            }
            // cat-file --filters 会跑 filter 驱动，--batch-command 是交互命令通道。
            "cat-file" -> args.none {
                it.text == "--filters" || it.text.startsWith("--batch-command")
            }
            else -> true
        }
    }

    /** git branch 只放行列举形态：带位置参数（建分支）或改参数一律要求批准。 */
    private fun isReadOnlyGitBranch(args: List<ShellToken>): Boolean {
        var seenList = false
        var afterDoubleDash = false
        var i = 0
        while (i < args.size) {
            val t = args[i].text
            when {
                afterDoubleDash -> {
                    if (!seenList) return false
                    i++
                }
                t == "--" -> {
                    afterDoubleDash = true
                    i++
                }
                t == "--list" || t == "-l" -> {
                    seenList = true
                    i++
                }
                t == "--format" || t == "--sort" -> i += 2
                t.startsWith("--format=") || t.startsWith("--sort=") ||
                    t.startsWith("--contains=") || t.startsWith("--no-contains=") ||
                    t.startsWith("--merged=") || t.startsWith("--no-merged=") ||
                    t.startsWith("--points-at=") || t.startsWith("--color") ||
                    t.startsWith("--column") || t.startsWith("--abbrev") -> i++
                t in setOf(
                    "--all", "--remotes", "--verbose", "--show-current", "--ignore-case",
                    "--no-color", "--no-column", "--no-abbrev", "--contains",
                    "--no-contains", "--merged", "--no-merged", "--points-at",
                ) -> i++
                t.startsWith("--") -> return false
                t.startsWith("-") && t.length > 1 -> {
                    val chars = t.drop(1)
                    if (chars.any { it !in setOf('a', 'r', 'v', 'l', 'q', 'i') }) return false
                    if ('l' in chars) seenList = true
                    i++
                }
                else -> {
                    // 位置参数只有在 --list 之后才是模式，否则是新建分支名。
                    if (!seenList) return false
                    i++
                }
            }
        }
        return true
    }

    /** git remote 只放行列举 / 查看形态。 */
    private fun isReadOnlyGitRemote(args: List<ShellToken>): Boolean {
        if (args.isEmpty()) return true
        if (args.all { it.text == "-v" || it.text == "--verbose" }) return true
        return when (args[0].text) {
            "show" -> args.size == 2 && !args[1].text.startsWith("-")
            "get-url" -> {
                val rest = args.drop(1)
                val names = rest.filter { !it.text.startsWith("-") }
                val flags = rest.filter { it.text.startsWith("-") }
                names.size == 1 && flags.all { it.text == "--push" || it.text == "--all" }
            }
            else -> false
        }
    }

    /** git config 只放行查询形态（--get / --list 等，或新版 get / list 子命令）。 */
    private fun isReadOnlyGitConfig(args: List<ShellToken>): Boolean {
        val writeFlags = setOf(
            "--add", "--unset", "--unset-all", "--replace-all",
            "--rename-section", "--remove-section", "--edit",
        )
        if (args.any { arg ->
                arg.text == "-e" || writeFlags.any { arg.text == it || arg.text.startsWith("$it=") }
            }
        ) {
            return false
        }
        var firstPositional: String? = null
        var i = 0
        while (i < args.size) {
            val t = args[i].text
            when {
                t == "--file" || t == "--blob" -> i += 2
                t.startsWith("-") -> i++
                else -> {
                    if (firstPositional == null) firstPositional = t
                    i++
                }
            }
        }
        if (firstPositional != null &&
            firstPositional in setOf("set", "unset", "edit", "rename-section", "remove-section")
        ) {
            return false
        }
        val readFlags = setOf(
            "--get", "--get-all", "--get-regexp", "--get-urlmatch",
            "--list", "--get-color", "--get-colorbool", "-l",
        )
        if (args.any { arg -> readFlags.any { arg.text == it || arg.text.startsWith("$it=") } }) return true
        return firstPositional == "get" || firstPositional == "list"
    }

    /**
     * 命令里出现的绝对路径（归一化后去重）。[NON_TARGET_PATHS] 里的设备路径与
     * 系统 bin 目录下的可执行文件不是写入目标，排除；系统 bin 目录本身
     * （如 `/usr/bin`）不排除。
     * 注释已在扫描时从 [ParsedShell.codeOnly] 里抹掉，注释里的路径不算目标、
     * 也不能拿来凑批准。
     */
    private fun shellTargets(codeOnly: String): List<String> =
        SHELL_PATH_TOKEN.findAll(codeOnly)
            .map { it.value.trimEnd('，', '。', '；', '、', '）', ')', ']', '}', ',', '.', ';', ':') }
            .filter { it.length > 1 && it != "/" }
            .mapNotNull { normalizePath(it) }
            .filter { it !in NON_TARGET_PATHS && TRUSTED_BIN_DIRS.none { dir -> it.startsWith(dir) } }
            .distinct()
            .toList()

    /**
     * 一条批准是否覆盖 [path]：批准本身可能是目标路径、其上级目录，或一句含路径的话
     * （旧记录/用户原话）。后一种先按路径 token 抽出来再比。
     */
    private fun approvalCovers(approval: String, path: String, allowChild: Boolean): Boolean {
        if (approval.isBlank()) return false
        if (covers(approval, path, allowChild)) return true
        return SHELL_PATH_TOKEN.findAll(approval).any { covers(it.value, path, allowChild) }
    }

    /**
     * 批准 [approval] 是否覆盖目标 [target]：目标等于批准或在批准之下总是算；
     * [allowChild] 为 true 时，批准落在目标之下（批了书里的一章、目标是整本书）也算。
     */
    private fun covers(approval: String, target: String, allowChild: Boolean): Boolean {
        val na = normalizePath(approval) ?: approval.trim()
        val nt = normalizePath(target) ?: target.trim()
        return isSameOrUnder(nt, na) || (allowChild && isSameOrUnder(na, nt))
    }

    /** [path] 是 [base] 本身或 [base] 之下（按 `/` 分段，`/a/书` 不覆盖 `/a/书2/x`）。 */
    private fun isSameOrUnder(path: String, base: String): Boolean {
        val p = path.trim().trimEnd('/')
        val b = base.trim().trimEnd('/')
        if (p.isEmpty() || b.isEmpty()) return false
        return p == b || p.startsWith("$b/")
    }

    /** `..` 归一化；非法路径返回 null（调用方按拒绝处理）。 */
    private fun normalizePath(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val normalized = runCatching { java.nio.file.Paths.get(t).normalize().toString() }.getOrNull() ?: return null
        // 归一化在 JVM 上按宿主平台分隔符输出；门里统一用 `/` 比较。
        return normalized.replace('\\', '/')
    }

    /** 取 action；解析失败或为空返回 null（fail-closed：宁可多问一次）。 */
    private fun actionOf(argsJson: String): String? = runCatching {
        JSONObject(argsJson).optString("action", "").trim().lowercase()
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** `path` 优先，其次 `project_path`；参数不是合法 JSON 或两者都为空时返回 null。 */
    private fun targetPathOf(argsJson: String): String? = runCatching {
        val o = JSONObject(argsJson)
        val path = o.optString("path", "").trim()
        if (path.isNotEmpty()) path else o.optString("project_path", "").trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** 一段命令里的一个词；记录它是否含未加引号的通配符 / 花括号（展开结果未知）。 */
    private data class ShellToken(
        val text: String,
        val hasUnquotedGlob: Boolean,
        val hasUnquotedBrace: Boolean,
    )

    private enum class RedirectKind { OUTPUT, APPEND, BOTH, READWRITE, DUP_OUT, DUP_IN, INPUT, HEREDOC }

    /** 一次重定向及其目标；[isFileOutput] 为真表示会打开文件写入（/dev/null 与 fd 复制除外）。 */
    private data class Redirect(
        val kind: RedirectKind,
        val target: String,
        val isFileOutput: Boolean,
    )

    private data class ParsedShell(
        val segments: List<List<ShellToken>>,
        val hasUnsafeConstruct: Boolean,
        val hasUnsafeRedirection: Boolean,
        val redirects: List<Redirect>,
        /** 原命令抹掉注释后的文本，供抽取绝对路径目标。 */
        val codeOnly: String,
    )

    /**
     * 引号 / 转义感知的 shell 扫描器：拆段、分词、识别重定向，并标记无法证明
     * 只读的构造（命令替换、反引号、进程替换、heredoc、子 shell、`$` 展开、
     * 未闭合引号）。单引号内的一切都是字面量，不触发标记；双引号内的替换与
     * `$` 展开照常触发。一旦标记为不安全，分词细节不再重要——整条命令转入
     * 要求批准一侧，目标路径从 [ParsedShell.codeOnly] 里抽。
     */
    private class ShellScanner(private val command: String) {
        private var index = 0
        private val segments = mutableListOf<List<ShellToken>>()
        private var current = mutableListOf<ShellToken>()
        private val token = StringBuilder()
        private var tokenStarted = false
        private var tokenGlob = false
        private var tokenBrace = false
        private var tokenQuoted = false
        private var inSingle = false
        private var inDouble = false
        private var unsafeConstruct = false
        private var unsafeRedirection = false
        private var pendingRedirect: RedirectKind? = null
        private val redirects = mutableListOf<Redirect>()
        private val commentRanges = mutableListOf<IntRange>()

        fun parse(): ParsedShell {
            while (index < command.length) {
                val c = command[index]
                when {
                    inSingle -> scanSingleQuoted(c)
                    inDouble -> scanDoubleQuoted(c)
                    else -> scanUnquoted(c)
                }
            }
            finishToken()
            if (inSingle || inDouble) unsafeConstruct = true
            if (pendingRedirect != null) unsafeRedirection = true
            endSegment()
            val chars = command.toCharArray()
            for (range in commentRanges) {
                for (i in range) chars[i] = ' '
            }
            return ParsedShell(
                segments = segments.filter { it.isNotEmpty() },
                hasUnsafeConstruct = unsafeConstruct,
                hasUnsafeRedirection = unsafeRedirection,
                redirects = redirects,
                codeOnly = String(chars),
            )
        }

        private fun peek(offset: Int): Char? = command.getOrNull(index + offset)

        private fun startToken(quoted: Boolean = false) {
            tokenStarted = true
            if (quoted) tokenQuoted = true
        }

        private fun appendTokenChar(c: Char, glob: Boolean = false, brace: Boolean = false, quoted: Boolean = false) {
            startToken(quoted)
            token.append(c)
            if (glob) tokenGlob = true
            if (brace) tokenBrace = true
        }

        private fun resetToken() {
            token.setLength(0)
            tokenStarted = false
            tokenGlob = false
            tokenBrace = false
            tokenQuoted = false
        }

        private fun finishToken() {
            if (!tokenStarted) return
            val finished = ShellToken(token.toString(), tokenGlob, tokenBrace)
            resetToken()
            val pending = pendingRedirect
            if (pending != null) {
                pendingRedirect = null
                recordRedirect(pending, finished.text)
            } else {
                current.add(finished)
            }
        }

        private fun endSegment() {
            segments.add(current)
            current = mutableListOf()
        }

        /** 重定向运算符前的纯数字 token 是 fd 号（如 `2>`），不是参数，丢弃；其余先收尾为参数。 */
        private fun discardFdOrFinishToken() {
            if (tokenStarted && !tokenQuoted && token.isNotEmpty() && token.all { it.isDigit() }) {
                resetToken()
            } else {
                finishToken()
            }
        }

        private fun beginRedirect(kind: RedirectKind) {
            if (pendingRedirect != null) unsafeRedirection = true
            pendingRedirect = kind
        }

        private fun recordRedirect(kind: RedirectKind, target: String) {
            val isFileOutput = when (kind) {
                RedirectKind.OUTPUT, RedirectKind.APPEND, RedirectKind.BOTH ->
                    WriteConfirmationGate.normalizePath(target) != "/dev/null"
                RedirectKind.READWRITE -> true
                RedirectKind.DUP_OUT, RedirectKind.DUP_IN ->
                    !WriteConfirmationGate.FD_TARGET.matches(target)
                RedirectKind.INPUT, RedirectKind.HEREDOC -> false
            }
            if (isFileOutput) unsafeRedirection = true
            // bash 的 /dev/tcp、/dev/udp 重定向是网络连接，不是读文件。
            if (kind == RedirectKind.INPUT &&
                (target.startsWith("/dev/tcp/") || target.startsWith("/dev/udp/"))
            ) {
                unsafeConstruct = true
            }
            redirects.add(Redirect(kind, target, isFileOutput))
        }

        private fun scanSingleQuoted(c: Char) {
            if (c == '\'') {
                inSingle = false
            } else {
                appendTokenChar(c, quoted = true)
            }
            index++
        }

        private fun scanDoubleQuoted(c: Char) {
            when (c) {
                '"' -> {
                    inDouble = false
                    index++
                }
                '\\' -> {
                    val next = peek(1)
                    if (next != null && next in setOf('$', '`', '"', '\\')) {
                        appendTokenChar(next, quoted = true)
                        index += 2
                    } else if (next == '\n') {
                        index += 2
                    } else {
                        appendTokenChar(c, quoted = true)
                        index++
                    }
                }
                '$' -> {
                    if (isExpansionStart(peek(1))) unsafeConstruct = true
                    appendTokenChar(c, quoted = true)
                    index++
                }
                '`' -> {
                    unsafeConstruct = true
                    appendTokenChar(c, quoted = true)
                    index++
                }
                else -> {
                    appendTokenChar(c, quoted = true)
                    index++
                }
            }
        }

        /** `$` 后跟这些字符才是展开（变量 / 命令替换 / 算术），否则是字面量美元符。 */
        private fun isExpansionStart(next: Char?): Boolean =
            next != null && (next.isLetterOrDigit() ||
                next in setOf('_', '{', '[', '(', '@', '*', '#', '?', '$', '!', '-'))

        private fun scanUnquoted(c: Char) {
            when (c) {
                '\'' -> {
                    startToken(quoted = true)
                    inSingle = true
                    index++
                }
                '"' -> {
                    startToken(quoted = true)
                    inDouble = true
                    index++
                }
                '\\' -> {
                    val next = peek(1)
                    when {
                        next == null -> {
                            appendTokenChar(c)
                            index++
                        }
                        next == '\n' -> index += 2 // 行尾续行，不产生词
                        else -> {
                            appendTokenChar(next, quoted = true)
                            index += 2
                        }
                    }
                }
                '#' -> {
                    if (tokenStarted) {
                        appendTokenChar(c)
                        index++
                    } else {
                        // 词首的 # 是注释，吃到行尾；注释里的路径不算目标。
                        val start = index
                        while (index < command.length && command[index] != '\n') index++
                        commentRanges.add(start until index)
                    }
                }
                ' ', '\t', '\r' -> {
                    finishToken()
                    index++
                }
                '\n' -> {
                    finishToken()
                    if (pendingRedirect != null) unsafeRedirection = true
                    endSegment()
                    index++
                }
                ';' -> {
                    finishToken()
                    endSegment()
                    index++
                }
                '&' -> when (peek(1)) {
                    '>' -> {
                        finishToken()
                        beginRedirect(RedirectKind.BOTH)
                        index += if (peek(2) == '>') 3 else 2
                    }
                    '&' -> {
                        finishToken()
                        endSegment()
                        index += 2
                    }
                    else -> {
                        finishToken()
                        endSegment()
                        index++
                    }
                }
                '|' -> {
                    finishToken()
                    endSegment()
                    index += if (peek(1) == '|' || peek(1) == '&') 2 else 1
                }
                '<' -> scanLessThan()
                '>' -> scanGreaterThan()
                '(', ')' -> {
                    finishToken()
                    unsafeConstruct = true
                    index++
                }
                '$' -> {
                    val next = peek(1)
                    if (isExpansionStart(next) || next == '\'' || next == '"') unsafeConstruct = true
                    appendTokenChar(c)
                    index++
                }
                '`' -> {
                    unsafeConstruct = true
                    appendTokenChar(c)
                    index++
                }
                '*', '?', '[' -> {
                    appendTokenChar(c, glob = true)
                    index++
                }
                '{', '}' -> {
                    appendTokenChar(c, brace = true)
                    index++
                }
                else -> {
                    appendTokenChar(c)
                    index++
                }
            }
        }

        private fun scanLessThan() {
            discardFdOrFinishToken()
            when {
                peek(1) == '(' -> {
                    unsafeConstruct = true
                    index += 2
                }
                peek(1) == '<' && peek(2) == '<' -> {
                    unsafeConstruct = true
                    beginRedirect(RedirectKind.HEREDOC)
                    index += 3
                }
                peek(1) == '<' -> {
                    unsafeConstruct = true
                    beginRedirect(RedirectKind.HEREDOC)
                    index += 2
                }
                peek(1) == '>' -> {
                    beginRedirect(RedirectKind.READWRITE)
                    index += 2
                }
                peek(1) == '&' -> {
                    beginRedirect(RedirectKind.DUP_IN)
                    index += 2
                }
                else -> {
                    beginRedirect(RedirectKind.INPUT)
                    index += 1
                }
            }
        }

        private fun scanGreaterThan() {
            discardFdOrFinishToken()
            when {
                peek(1) == '(' -> {
                    unsafeConstruct = true
                    index += 2
                }
                peek(1) == '>' -> {
                    beginRedirect(RedirectKind.APPEND)
                    index += 2
                }
                peek(1) == '|' -> {
                    beginRedirect(RedirectKind.OUTPUT)
                    index += 2
                }
                peek(1) == '&' -> {
                    beginRedirect(RedirectKind.DUP_OUT)
                    index += 2
                }
                else -> {
                    beginRedirect(RedirectKind.OUTPUT)
                    index += 1
                }
            }
        }
    }
}
