package com.ai.assistance.quro.ui.navigation

import android.Manifest
import android.os.Build
import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import com.ai.assistance.quro.core.novel.WorkspaceSectionTree
import com.ai.assistance.quro.data.db.ChatSessionEntity
import com.ai.assistance.quro.ui.chat.SessionTabModel
import com.ai.assistance.quro.ui.more.MoreToolEntry
import com.ai.assistance.quro.ui.more.MoreToolsCatalog
import com.ai.assistance.quro.ui.novel.ProjectNodeRole
import com.ai.assistance.quro.ui.novel.ProjectWorkspaceTreeModel
import com.ai.assistance.quro.ui.permissions.StartupPermissionPolicy
import com.ai.assistance.quro.ui.sessions.DrawerNavItem
import com.ai.assistance.quro.ui.sessions.DrawerSidebarSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-codex-host-mobile-ui] Unit tests covering Mainline 01, 02, and 05:
 * - Sidebar ordering (Projects near top, More directly below Scheduled Tasks)
 * - Independent More storage page & removal of duplicate entries from Settings
 * - Projects real workspace directory tree, draft vs. formal classification, and book isolation
 * - Horizontal main/sub-session tabs (and strict exclusion of writing group chats)
 * - Centralized non-blocking startup permission check policy
 */
class CodexHostMobileUiTest {

    @Test
    fun `sidebar puts Projects near top and More directly below Scheduled Tasks`() {
        val order = DrawerSidebarSpec.topOrder
        assertEquals(DrawerNavItem.NEW_CHAT, order[0])
        assertEquals(DrawerNavItem.PROJECTS, order[1])

        val scheduledIdx = order.indexOf(DrawerNavItem.SCHEDULED_TASKS)
        val moreIdx = order.indexOf(DrawerNavItem.MORE)
        assertTrue("SCHEDULED_TASKS must exist", scheduledIdx >= 0)
        assertEquals("MORE must sit directly below SCHEDULED_TASKS", scheduledIdx + 1, moreIdx)

        assertTrue(order.contains(DrawerNavItem.BOOKSHELF))
        assertTrue(order.contains(DrawerNavItem.GROUP_CHAT))
        assertTrue(order.contains(DrawerNavItem.COLLAB))
    }

    @Test
    fun `More page houses Novel Writing and Relationship Graph and Settings drops duplicates`() {
        assertEquals(
            listOf(MoreToolEntry.NOVEL_WRITING, MoreToolEntry.RELATION_GRAPH),
            MoreToolsCatalog.entries,
        )

        val settingsSrc = ProductionSources.read("ui/settings/SettingsScreen.kt")
        assertFalse(
            "SettingsScreen must not duplicate Novel Writing entry",
            settingsSrc.contains("R.string.novel_workspace_settings_row"),
        )
        assertFalse(
            "SettingsScreen must not duplicate Relationship Graph entry",
            settingsSrc.contains("R.string.novel_graph_settings_row"),
        )
    }

    @Test
    fun `project workspace tree distinguishes formal manuscript vs draft and draft branch`() {
        val tempRoot = Files.createTempDirectory("oao_proj_tree_test").toFile()
        try {
            val bookDir = File(tempRoot, "BookAlpha").apply { mkdirs() }
            File(bookDir, "总纲").mkdirs()
            File(bookDir, "总纲/主线大纲.md").writeText("outline")
            File(bookDir, "正文").mkdirs()
            File(bookDir, "正文/第001章.md").writeText("chapter 1")
            File(bookDir, "草稿").mkdirs()
            File(bookDir, "草稿/草稿笔记.md").writeText("draft note")
            File(bookDir, NovelDraftBranchStore.DRAFT_BRANCH_DIR).mkdirs()

            val nodes = WorkspaceSectionTree.build(bookDir)
            val byName = nodes.associateBy { it.name }

            assertEquals(ProjectNodeRole.FORMAL_MANUSCRIPT, ProjectWorkspaceTreeModel.classifyRole(byName.getValue("正文")))
            assertEquals(ProjectNodeRole.DRAFT, ProjectWorkspaceTreeModel.classifyRole(byName.getValue("草稿")))
            assertEquals(
                ProjectNodeRole.DRAFT_BRANCH,
                ProjectWorkspaceTreeModel.classifyRole(byName.getValue(NovelDraftBranchStore.DRAFT_BRANCH_DIR)),
            )

            // Collapsed initially -> only top-level rows
            val collapsed = ProjectWorkspaceTreeModel.flatten(nodes, emptySet())
            assertEquals(nodes.size, collapsed.size)

            // Expand 总纲 -> child file appears right below it at depth 1
            val expandedSet = ProjectWorkspaceTreeModel.togglePath(emptySet(), "总纲")
            val expanded = ProjectWorkspaceTreeModel.flatten(nodes, expandedSet)
            val outlineChild = expanded.firstOrNull { it.node.relativePath == "总纲/主线大纲.md" }
            assertTrue("expanding 总纲 must reveal child file", outlineChild != null)
            assertEquals(1, outlineChild!!.depth)

            // Toggle again -> collapses cleanly
            val reCollapsed = ProjectWorkspaceTreeModel.flatten(
                nodes,
                ProjectWorkspaceTreeModel.togglePath(expandedSet, "总纲"),
            )
            assertEquals(nodes.size, reCollapsed.size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `switching books keeps real workspace trees strictly isolated`() {
        val tempRoot = Files.createTempDirectory("oao_book_iso_test").toFile()
        try {
            val bookA = File(tempRoot, "BookA").apply { mkdirs() }
            File(bookA, "总纲").mkdirs()
            File(bookA, "总纲/A_only.md").writeText("A")

            val bookB = File(tempRoot, "BookB").apply { mkdirs() }
            File(bookB, "总纲").mkdirs()
            File(bookB, "总纲/B_only.md").writeText("B")

            val treeA = ProjectWorkspaceTreeModel.flatten(WorkspaceSectionTree.build(bookA), setOf("总纲"))
            val treeB = ProjectWorkspaceTreeModel.flatten(WorkspaceSectionTree.build(bookB), setOf("总纲"))

            assertTrue(treeA.any { it.node.name == "A_only.md" })
            assertFalse(treeA.any { it.node.name == "B_only.md" })
            assertTrue(treeB.any { it.node.name == "B_only.md" })
            assertFalse(treeB.any { it.node.name == "A_only.md" })
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `session tab strip shows main plus sub-sessions and stays hidden for standalone or group rooms`() {
        val root = ChatSessionEntity(
            id = "s_root",
            title = "主线讨论",
            modelId = "m1",
            createdAt = 100L,
            updatedAt = 200L,
            parentSessionId = null,
        )
        val child1 = ChatSessionEntity(
            id = "s_sub1",
            title = "资料查证",
            modelId = "m1",
            createdAt = 150L,
            updatedAt = 210L,
            parentSessionId = "s_root",
        )
        val child2 = ChatSessionEntity(
            id = "s_sub2",
            title = null,
            modelId = "m1",
            createdAt = 180L,
            updatedAt = 220L,
            parentSessionId = "s_root",
        )

        assertEquals("s_root", SessionTabModel.resolveRootSessionId(root))
        assertEquals("s_root", SessionTabModel.resolveRootSessionId(child1))

        // Standalone chat -> empty
        assertTrue(
            SessionTabModel.buildTabs("s_root", listOf(root), isGroupRoom = false, "Main", "Sub").isEmpty(),
        )
        // Writing group room -> empty (never split into sub-session tabs)
        assertTrue(
            SessionTabModel.buildTabs("s_root", listOf(root, child1), isGroupRoom = true, "Main", "Sub").isEmpty(),
        )

        // Main + 2 sub-sessions -> 3 ordered tabs
        val tabs = SessionTabModel.buildTabs(
            currentSessionId = "s_sub1",
            familySessions = listOf(child2, root, child1),
            isGroupRoom = false,
            mainFallbackLabel = "Main",
            subFallbackLabel = "Sub",
        )
        assertEquals(3, tabs.size)
        assertEquals("s_root", tabs[0].sessionId)
        assertTrue(tabs[0].isMain)
        assertFalse(tabs[0].isSelected)
        assertEquals("s_sub1", tabs[1].sessionId)
        assertFalse(tabs[1].isMain)
        assertTrue(tabs[1].isSelected)
        assertEquals("s_sub2", tabs[2].sessionId)
        assertEquals("Sub 2", tabs[2].title)
    }

    @Test
    fun `startup permission policy prompts missing required permissions once and never blocks`() {
        // Below Android 13 -> no required runtime permissions
        assertTrue(
            StartupPermissionPolicy.computeMissingPermissions(
                sdkInt = Build.VERSION_CODES.S_V2,
                grantedPermissions = emptySet(),
                alreadyPrompted = emptySet(),
            ).isEmpty(),
        )
        // Android 13+ ungranted & unprompted -> POST_NOTIFICATIONS
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            StartupPermissionPolicy.computeMissingPermissions(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                grantedPermissions = emptySet(),
                alreadyPrompted = emptySet(),
            ),
        )
        // Already granted -> empty
        assertTrue(
            StartupPermissionPolicy.computeMissingPermissions(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                grantedPermissions = setOf(Manifest.permission.POST_NOTIFICATIONS),
                alreadyPrompted = emptySet(),
            ).isEmpty(),
        )
        // Denied once (already prompted) -> not re-prompted on next launch
        assertTrue(
            StartupPermissionPolicy.computeMissingPermissions(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                grantedPermissions = emptySet(),
                alreadyPrompted = setOf(Manifest.permission.POST_NOTIFICATIONS),
            ).isEmpty(),
        )
    }

    @Test
    fun `phone home strings exist in default, zh, and zh-rTW resources`() {
        val keys = listOf(
            "drawer_projects",
            "drawer_more",
            "more_tools_title",
            "more_tools_novel_writing_title",
            "more_tools_relation_graph_title",
            "projects_title",
            "projects_tree_title",
            "projects_tree_draft_branch_badge",
            "projects_tree_formal_badge",
            "session_tabs_main_label",
            "session_tabs_sub_fallback",
        )
        for (dir in listOf("values", "values-zh", "values-zh-rTW")) {
            val xml = File(ProductionSources.resDir, "$dir/strings_phone_home.xml").readText()
            for (k in keys) {
                assertTrue("$dir/strings_phone_home.xml missing $k", xml.contains("name=\"$k\""))
            }
        }
    }
}
