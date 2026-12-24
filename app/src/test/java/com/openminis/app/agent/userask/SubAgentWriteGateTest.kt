package com.ai.assistance.quro.agent.userask

import com.ai.assistance.quro.agent.jobs.HelperRunner
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-write-gate] 子代理默认只读；写入授权只能来自父代理划的目录。
 *
 * 为什么这道门必须存在：子代理的工具集里**没有 user_ask**（`userAskExposed && !isHelper`），
 * 所以它永远拿不到用户批准；而在此之前它完全绕开写前确认门，等于无授权动盘。
 * 现在执行层把"父代理授权的目录"当作它的批准集合：空 = 一律拒，非空 = 只在那几个目录之内。
 *
 * 这里复用 [WriteConfirmationGate] 本身做判据，不另写一套路径比较——
 * 两套口径迟早漂移，而漂移的那一侧就是后门。
 */
class SubAgentWriteGateTest {

    private fun writeArgs(path: String) = """{"path":"$path","content":"x"}"""

    private fun gate(path: String, grants: Set<String>) =
        WriteConfirmationGate.check("file_write", writeArgs(path), grants, userAskEnabled = true)

    private fun shell(command: String, approvals: Set<String> = emptySet()) =
        WriteConfirmationGate.check(
            "shell_execute",
            JSONObject().put("command", command).toString(),
            approvals,
            userAskEnabled = true,
        )

    @Test
    fun `no grant means the sub agent cannot write at all`() {
        assertNotNull("空授权必须拒绝写入", gate("/var/minis/mounts/小说/草稿/a.md", emptySet()))
    }

    @Test
    fun `a granted directory covers files inside it`() {
        val grants = setOf("/var/minis/mounts/小说/草稿")
        assertNull(gate("/var/minis/mounts/小说/草稿/第012章.md", grants))
        assertNull("更深的子目录同样在授权内", gate("/var/minis/mounts/小说/草稿/卷一/第012章.md", grants))
    }

    @Test
    fun `a sibling directory is not covered`() {
        val grants = setOf("/var/minis/mounts/小说/草稿")
        assertNotNull("草稿2 不是 草稿", gate("/var/minis/mounts/小说/草稿2/a.md", grants))
        assertNotNull("正文不在授权内", gate("/var/minis/mounts/小说/正文/第012章.txt", grants))
        assertNotNull("挂载根不在授权内", gate("/var/minis/mounts/小说/a.md", grants))
    }

    @Test
    fun `dot dot cannot escape the grant`() {
        val grants = setOf("/var/minis/mounts/小说/草稿")
        assertNotNull(gate("/var/minis/mounts/小说/草稿/../正文/第012章.txt", grants))
    }

    @Test
    fun `shell writes follow the same grant`() {
        val cmd = """{"command":"echo x > /var/minis/mounts/小说/草稿/a.md"}"""
        assertNotNull(
            "无授权时 shell 写盘同样拒",
            WriteConfirmationGate.check("shell_execute", cmd, emptySet(), userAskEnabled = true),
        )
        assertNull(
            WriteConfirmationGate.check(
                "shell_execute", cmd,
                setOf("/var/minis/mounts/小说/草稿"), userAskEnabled = true,
            ),
        )
    }

    @Test
    fun `reads are never gated`() {
        assertNull(WriteConfirmationGate.check("file_read", writeArgs("/anywhere/a.md"), emptySet()))
    }

    // ── 父代理怎么划地盘：write_paths 的解析口径 ────────────────────────────

    private fun parse(json: String) = HelperRunner.parseArgs(json).writePaths

    @Test
    fun `write_paths absent means read only`() {
        assertTrue(parse("""{"tool_title":"t","task":"do"}""").isEmpty())
    }

    @Test
    fun `write_paths splits on comma newline and semicolon`() {
        val got = parse(
            """{"tool_title":"t","task":"d","write_paths":"/a/草稿, /b/notes;\n/c/tmp"}""",
        )
        assertEquals(listOf("/a/草稿", "/b/notes", "/c/tmp"), got)
    }

    @Test
    fun `relative paths and root are dropped`() {
        // "." / "" / "/" 任何一个被收下，都等于给整台机器开了写权限
        val got = parse("""{"tool_title":"t","task":"d","write_paths":"., ,/,relative/dir,/a/草稿"}""")
        assertEquals(listOf("/a/草稿"), got)
    }

    @Test
    fun `at most three directories and no duplicates`() {
        val got = parse(
            """{"tool_title":"t","task":"d","write_paths":"/a,/a,/b,/c,/d,/e"}""",
        )
        assertEquals(listOf("/a", "/b", "/c"), got)
    }

    @Test
    fun `trailing slash is normalised so grants still match`() {
        assertEquals(listOf("/a/草稿"), parse("""{"tool_title":"t","task":"d","write_paths":"/a/草稿/"}"""))
    }

    // ---- [T-audit] 批准不能「往上」放大 ----

    @Test
    fun `approving one chapter does not let shell remove the whole book`() {
        val approvals = setOf("/var/minis/mounts/小说/书/正文/第3章.txt")
        val rmBook = """{"command":"rm -rf /var/minis/mounts/小说/书"}"""
        assertNotNull(WriteConfirmationGate.check("shell_execute", rmBook, approvals))
        val rmVar = """{"command":"rm -rf /var"}"""
        assertNotNull(WriteConfirmationGate.check("shell_execute", rmVar, approvals))
        // 表达式别用 s/a/b/：门会把里面的 /a/b/ 当成路径（宁可多问，见 SHELL_PATH_TOKEN）。
        val edit = """{"command":"sed -i 's|a|b|' /var/minis/mounts/小说/书/正文/第3章.txt"}"""
        assertNull("批准的那一章本身照常能改", WriteConfirmationGate.check("shell_execute", edit, approvals))
    }

    @Test
    fun `file_write to a parent of the approval is refused`() {
        val approvals = setOf("/var/minis/mounts/小说/书/正文/第3章.txt")
        assertNotNull(gate("/var/minis/mounts/小说/书/设定.md", approvals))
        assertNotNull(gate("/var/minis/mounts/小说/书", approvals))
    }

    @Test
    fun `main chat novel_write still accepts an approval inside the book`() {
        val args = """{"action":"write","project_path":"/var/minis/mounts/小说/书","chapter":"3"}"""
        val approvals = setOf("/var/minis/mounts/小说/书/正文/第3章.txt")
        assertNull(WriteConfirmationGate.check("novel_write", args, approvals))
    }

    @Test
    fun `sub agent granted drafts cannot novel_write the book`() {
        val args = """{"action":"write","project_path":"/var/minis/mounts/小说/书","chapter":"3"}"""
        val grants = setOf("/var/minis/mounts/小说/书/草稿")
        assertNotNull(WriteConfirmationGate.check("novel_write", args, grants, strictScope = true))
        val whole = setOf("/var/minis/mounts/小说/书")
        assertNull("父代理把整本书划给它时照常放行", WriteConfirmationGate.check("novel_write", args, whole, strictScope = true))
    }

    // ---- [P0-1] shell deny-by-default：白名单外一律要求批准 ----

    @Test
    fun `interpreter and tool bypasses need approval`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        val bypasses = listOf(
            "python3 -c \"open('$chapter','w').write('x')\"",
            "python3 $book/script.py",
            "perl -i -pe 's/a/b/' $chapter",
            "ruby -e \"File.write('$chapter','x')\"",
            "node -e \"require('fs').writeFileSync('$chapter','x')\"",
            "install /tmp/a.txt $chapter",
            "rsync -a /tmp/src/ $book/正文/",
            "tar -xf $book/backup.tar -C $book/正文",
            "tar -cf $book/backup.tar $book/正文",
            "curl -o $chapter https://example.com/x.txt",
            "wget -O $chapter https://example.com/x.txt",
            "wget https://example.com/x.txt",
            "unzip -o $book/a.zip -d $book/正文",
            "sh -c 'echo x > $chapter'",
            "bash -c \"echo x > $chapter\"",
            "awk 'BEGIN{system(\"rm $chapter\")}'",
            "awk '{print > \"$chapter\"}' $book/正文/第2章.txt",
            "sed 'w $chapter' $book/正文/第2章.txt",
            "sed 'e touch $chapter' $book/正文/第2章.txt",
            "find $book -name '*.txt' -delete",
            "find $book -exec rm {} +",
            "ls $book | xargs rm",
            "env FOO=1 rm $chapter",
            "command rm $chapter",
            "sudo rm $chapter",
            "timeout 5 rm $chapter",
            "busybox rm $chapter",
            "FOO=bar ls $book",
            "apk add python3",
            "pip install requests",
            "npm install left-pad",
        )
        for (command in bypasses) {
            assertNotNull("无批准必须拒绝: $command", shell(command))
        }
    }

    @Test
    fun `approved target lets interpreter and download writes pass`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        val python = "python3 -c \"open('$chapter','w').write('x')\""
        assertNull("批准的正是目标章节", shell(python, setOf(chapter)))
        assertNull("批准的是整本书目录", shell(python, setOf(book)))
        assertNotNull(
            "批准的是无关目录",
            shell(python, setOf("/var/minis/mounts/小说/草稿")),
        )
        // URL 不是写入目标，不能要求批准覆盖 URL 里的路径。
        assertNull(
            shell("curl -o $chapter https://example.com/x.txt", setOf(chapter)),
        )
        // sed 脚本里的 s/a/b/ 不是路径目标，批准章节即可。
        assertNull(shell("sed -i 's/a/b/' $chapter", setOf(chapter)))
        // /dev/zero 是数据源、2>/dev/null 是丢弃，都不是写入目标。
        assertNull(shell("dd if=/dev/zero of=$book/blob bs=1024 count=1", setOf(book)))
        assertNull(shell("$python 2>/dev/null", setOf(chapter)))
    }

    @Test
    fun `provably read only shell commands pass without approval`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        val readOnly = listOf(
            "ls -la $book/正文",
            "ls $book/*.txt",
            "/usr/bin/ls $book",
            "cat $chapter",
            "grep -rn '关键词' $book/正文 2>/dev/null | head -n 20",
            "rg -n '关键词' $book",
            "wc -l $chapter",
            "wc -l < $chapter",
            "find $book -name '*.txt' -type f",
            "find $book \\( -name '*.txt' -o -name '*.md' \\) -print",
            "git -C $book status --short",
            "git -C $book log --oneline -5",
            "git -C $book diff --stat",
            "git branch --list",
            "git remote -v",
            "git config --get user.name",
            "head -n 5 $chapter",
            "tail -n 5 $chapter",
            "stat $chapter",
            "file $chapter",
            "tree -L 2 $book",
            "sha256sum $chapter",
            "sort $chapter | uniq -c",
            "uniq -c $chapter",
            "cut -d, -f1 $chapter",
            "diff $book/正文/第2章.txt $chapter",
            "echo hello",
            "echo 'literal \$(not a command)'",
            "printf '%s\\n' hello",
            "pwd",
            "which python3",
            "date '+%Y-%m-%d'",
            "test -f $chapter",
            "[ -f $chapter ]",
            "cd $book && ls -la",
            "cat $chapter; wc -l $chapter",
            "grep -q '关键词' $chapter || echo missing",
            "ls $book 2>&1 | head -n 5",
        )
        for (command in readOnly) {
            assertNull("只读命令应免批准放行: $command", shell(command))
        }
    }

    @Test
    fun `mixed pipeline or sequence with one unknown segment is rejected`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        val mixed = listOf(
            "ls $book | python3 -c \"open('$chapter','w')\"",
            "cat $chapter; rm $chapter",
            "ls $book && curl -o $chapter https://example.com/x.txt",
            "grep '关键词' $chapter | tee $book/out.txt",
            "ls $book\nrm $chapter",
        )
        for (command in mixed) {
            assertNotNull("混入一段未知命令必须拒绝: $command", shell(command))
        }
    }

    @Test
    fun `substitution heredoc subshell and expansion fail closed`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        val unsafe = listOf(
            "echo \$(cat $chapter)",
            "echo `cat $chapter`",
            "diff <(cat $book/正文/第2章.txt) <(cat $chapter)",
            "cat <<EOF\nhello\nEOF",
            "grep '关键词' $chapter <<< 'text'",
            "(ls $book)",
            "ls \$HOME",
            "cat \"\$FILE\"",
        )
        for (command in unsafe) {
            assertNotNull("无法证明只读必须拒绝: $command", shell(command))
        }
    }

    @Test
    fun `argument sensitive read only commands fail closed`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        val sensitive = listOf(
            "sort -o $chapter $book/正文/第2章.txt",
            "sort --output=$chapter $book/正文/第2章.txt",
            "uniq $book/正文/第2章.txt $chapter",
            "tail -f $chapter",
            "tree -o $book/list.txt $book",
            "file -C -m $book/magic",
            "date -s '2026-01-01'",
            "rg --pre cat '关键词' $book",
            "printf -v PATH /tmp/evil",
            "git -C $book -c core.pager='touch $book/x' log",
            "git -C $book log --output=$book/log.txt",
            "git -C $book reflog expire --expire=now --all",
            "git -C $book branch newbranch",
            "git -C $book remote set-head origin main",
            "git -C $book config user.name someone",
            "git -C $book commit -m x",
        )
        for (command in sensitive) {
            assertNotNull("参数敏感形态必须拒绝: $command", shell(command))
        }
    }

    @Test
    fun `redirection needs approval for its target`() {
        val book = "/var/minis/mounts/小说/书"
        val chapter = "$book/正文/第3章.txt"
        assertNotNull(shell("echo x > $chapter"))
        assertNotNull(shell("echo x >> $chapter"))
        assertNull(shell("echo x > $chapter", setOf(chapter)))
        assertNotNull(shell("cat $book/正文/第2章.txt > $chapter"))
        assertNull(
            "批准整本书覆盖输入与输出",
            shell("cat $book/正文/第2章.txt > $chapter", setOf(book)),
        )
        assertNotNull(
            "相对重定向目标无法核对",
            shell("echo x > chapter.txt", setOf(book)),
        )
        assertNotNull(
            "命令里另有已批准绝对路径也不能掩护相对写目标",
            shell("cat $chapter > ../out.txt", setOf(book)),
        )
    }

    @Test
    fun `unknown command without absolute path is rejected even with unrelated approval`() {
        val book = "/var/minis/mounts/小说/书"
        val approvals = setOf(book)
        assertNotNull(shell("frobnicate chapter.txt", approvals))
        assertNotNull(shell("python3 -c \"open('chapter.txt','w')\"", approvals))
        assertNotNull(shell("rm chapter.txt", approvals))
        assertNotNull(shell("apk add python3", approvals))
    }

    @Test
    fun `approved shell write still cannot escape via dot dot`() {
        val book = "/var/minis/mounts/小说/书"
        assertNotNull(
            shell("echo x > $book/正文/../设定.md", setOf("$book/正文")),
        )
        assertNotNull(
            shell("cd $book/正文 && rm ../设定.md", setOf("$book/正文")),
        )
    }
}