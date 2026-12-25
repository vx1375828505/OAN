package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NovelWorkspaceZipImportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun makeZip(name: String, entries: Map<String, String>): File {
        val zip = File(tmp.root, name)
        ZipOutputStream(FileOutputStream(zip), Charsets.UTF_8).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                if (!path.endsWith("/")) {
                    zos.write(content.toByteArray(Charsets.UTF_8))
                }
                zos.closeEntry()
            }
        }
        return zip
    }

    private fun project(name: String = "作品"): File =
        File(tmp.root, name).apply {
            File(this, "正文").mkdirs()
            File(this, "正文/第1章.txt").writeText("正式第一章", Charsets.UTF_8)
        }

    @Test
    fun `import adds new files and empty directories`() {
        val project = project()
        val zip = makeZip(
            "import.zip",
            mapOf(
                "正文/第2章.txt" to "导入的第二章",
                "资料/空目录/" to "",
                "资料/设定.md" to "设定内容",
            ),
        )
        val plan = NovelWorkspaceZipImport.inspect(zip, project)
        assertTrue(plan.conflicts.isEmpty())
        val result = NovelWorkspaceZipImport.importProjectZip(zip, project, overwriteConfirmed = false)
        assertEquals(2, result.importedFiles)
        assertEquals("导入的第二章", File(project, "正文/第2章.txt").readText(Charsets.UTF_8))
        assertTrue(File(project, "资料/空目录").isDirectory)
        assertEquals("正式第一章", File(project, "正文/第1章.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun `conflict requires explicit overwrite confirmation`() {
        val project = project()
        val zip = makeZip("conflict.zip", mapOf("正文/第1章.txt" to "覆盖版第一章"))
        val plan = NovelWorkspaceZipImport.inspect(zip, project)
        assertEquals(listOf("正文/第1章.txt"), plan.conflicts.map { it.relativePath })

        try {
            NovelWorkspaceZipImport.importProjectZip(zip, project, overwriteConfirmed = false)
            fail("未确认覆盖时应拒绝导入")
        } catch (e: NovelWorkspaceZipImport.ImportConflictException) {
            assertEquals(listOf("正文/第1章.txt"), e.conflicts)
        }
        assertEquals("正式第一章", File(project, "正文/第1章.txt").readText(Charsets.UTF_8))

        val result = NovelWorkspaceZipImport.importProjectZip(zip, project, overwriteConfirmed = true)
        assertEquals(1, result.overwrittenFiles)
        assertEquals("覆盖版第一章", File(project, "正文/第1章.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun `zip slip and absolute paths reject whole package`() {
        val project = project()
        val slip = makeZip("slip.zip", mapOf("../outside.txt" to "逃逸", "正文/第2章.txt" to "正常"))
        try {
            NovelWorkspaceZipImport.inspect(slip, project)
            fail("Zip-Slip 应拒绝整包")
        } catch (e: SecurityException) {
            assertTrue(e.message!!.contains("拒绝导入"))
        }
        val abs = makeZip("abs.zip", mapOf("/tmp/outside.txt" to "逃逸"))
        try {
            NovelWorkspaceZipImport.inspect(abs, project)
            fail("绝对路径应拒绝整包")
        } catch (e: SecurityException) {
            assertTrue(e.message!!.contains("拒绝导入"))
        }
        assertFalse(File(tmp.root, "outside.txt").exists())
    }

    @Test
    fun `hidden and draft branch entries are skipped and listed`() {
        val project = project()
        val zip = makeZip(
            "skip.zip",
            mapOf(
                ".git/config" to "git 配置",
                "${NovelDraftBranchStore.DRAFT_BRANCH_DIR}/branches/x/manifest.json" to "{}",
                "正文/第2章.txt" to "第二章",
            ),
        )
        val plan = NovelWorkspaceZipImport.inspect(zip, project)
        assertEquals(2, plan.skipped.size)
        val result = NovelWorkspaceZipImport.importProjectZip(zip, project, overwriteConfirmed = false)
        assertEquals(1, result.importedFiles)
        assertFalse(File(project, ".git").exists())
        assertFalse(File(project, NovelDraftBranchStore.DRAFT_BRANCH_DIR).exists())
    }

    @Test
    fun `single wrapper directory is stripped`() {
        val project = project()
        val zip = makeZip(
            "wrapped.zip",
            mapOf(
                "我的书/正文/第2章.txt" to "包装内第二章",
                "我的书/资料/设定.md" to "设定",
            ),
        )
        val result = NovelWorkspaceZipImport.importProjectZip(zip, project, overwriteConfirmed = false)
        assertEquals(2, result.importedFiles)
        assertEquals("包装内第二章", File(project, "正文/第2章.txt").readText(Charsets.UTF_8))
        assertFalse(File(project, "我的书").exists())
    }

    @Test
    fun `export then import round trip preserves empty dirs and excludes hidden`() {
        val source = project("源作品")
        File(source, "资料/空目录").mkdirs()
        File(source, ".git").mkdirs()
        File(source, ".git/config").writeText("git", Charsets.UTF_8)
        File(source, "资料/设定.md").writeText("设定", Charsets.UTF_8)
        val outDir = tmp.newFolder("out_roundtrip")
        val exported = NovelWorkspaceZipExport.exportProjectZip(source, outDir, "源作品")

        val target = project("目标作品")
        val result = NovelWorkspaceZipImport.importProjectZip(
            exported.file,
            target,
            overwriteConfirmed = true,
        )
        assertTrue(result.importedFiles >= 2)
        assertTrue(File(target, "资料/空目录").isDirectory)
        assertFalse(File(target, ".git").exists())
        assertEquals("设定", File(target, "资料/设定.md").readText(Charsets.UTF_8))
    }
}
