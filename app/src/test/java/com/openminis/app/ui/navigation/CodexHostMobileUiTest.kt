package com.ai.assistance.quro.ui.navigation

import android.Manifest
import android.os.Build
import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import com.ai.assistance.quro.core.novel.WorkspaceSectionTree
import com.ai.assistance.quro.data.db.ChatSessionEntity
import com.ai.assistance.quro.ui.chat.SessionTabModel
import com.ai.assistance.quro.ui.chat.SessionTabStripState
import com.ai.assistance.quro.ui.more.MoreToolEntry
import com.ai.assistance.quro.ui.more.MoreToolsCatalog
import com.ai.assistance.quro.ui.novel.ProjectNodeAction
import com.ai.assistance.quro.ui.novel.ProjectNodeRole
import com.ai.assistance.quro.ui.novel.ProjectWorkspaceTreeModel
import com.ai.assistance.quro.ui.permissions.StartupPermissionPolicy
import com.ai.assistance.quro.ui.permissions.StartupSystemSettingKind
import com.ai.assistance.quro.ui.sessions.DrawerNavItem
import com.ai.assistance.quro.ui.sessions.DrawerSidebarSpec
import com.ai.assistance.quro.ui.theme.CodexHostChrome
import com.ai.assistance.quro.ui.theme.CodexHostRadii
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-codex-host-mobile-ui] Unit tests covering Mainline 01, 02, and 05:
 * - Unified Codex Host mobile chrome tokens, thin 48dp top bars, dialogs, and RoomScreen overhaul
 * - Complete SDK-aware startup permission & conditional active-feature OS setting policy
 * - Sidebar ordering (Projects near top, More directly below Scheduled Tasks)
 * - Independent More storage page & removal of duplicate entries from Settings
 * - Projects real workspace directory tree, draft vs. formal classification, and book isolation
 * - Horizontal main/sub-session tabs (and strict exclusion of writing group chats)
 */
class CodexHostMobileUiTest {

    @Test
    fun `codex host mobile chrome tokens and key routes stay unified`() {
        assertEquals(48f, CodexHostChrome.TopBarHeight.value)
        assertEquals(0.5f, CodexHostChrome.HairlineThickness.value)
        assertEquals(22f, CodexHostRadii.Panel.value)
        assertEquals(14f, CodexHostRadii.Lg.value)

        val settingsComponents = ProductionSources.read("ui/settings/SettingsComponents.kt")
        assertTrue(settingsComponents.contains("CodexHostTopBar("))
        assertTrue(settingsComponents.contains("CodexHostChrome.hairlineColor()"))

        val dialogSrc = ProductionSources.read("ui/components/MinisAlertDialog.kt")
        assertTrue(dialogSrc.contains("CodexHostRadii.Panel"))
        assertTrue(dialogSrc.contains("tonalElevation = 0.dp"))

        val roomSrc = ProductionSources.read("ui/novel/room/RoomScreen.kt")
        assertTrue(roomSrc.contains("CodexHostRunProcessBar("))
        assertTrue(roomSrc.contains("CodexHostRoleBadge("))
        assertTrue(roomSrc.contains("Icons.Outlined.AlternateEmail"))

        val userBubbleSrc = ProductionSources.read("ui/chat/ChatUserMessageUI.kt")
        assertTrue(userBubbleSrc.contains("this.maxWidth * 0.82f"))
        assertTrue(userBubbleSrc.contains("CodexHostRadii.Panel"))

        val assistantSrc = ProductionSources.read("ui/chat/ChatAssistantMessageUI.kt")
        assertTrue(assistantSrc.contains("CodexHostRadii.Lg"))
        assertTrue(assistantSrc.contains("CodexHostChrome.HairlineThickness"))

        val composerSrc = ProductionSources.read("ui/chat/ChatComposerWidgets.kt")
        assertTrue(composerSrc.contains("CodexHostRadii.Md"))
        assertTrue(composerSrc.contains("CodexHostChrome.HairlineThickness"))
    }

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

            val collapsed = ProjectWorkspaceTreeModel.flatten(nodes, emptySet())
            assertEquals(nodes.size, collapsed.size)

            val expandedSet = ProjectWorkspaceTreeModel.togglePath(emptySet(), "总纲")
            val expanded = ProjectWorkspaceTreeModel.flatten(nodes, expandedSet)
            val outlineChild = expanded.firstOrNull { it.node.relativePath == "总纲/主线大纲.md" }
            assertTrue("expanding 总纲 must reveal child file", outlineChild != null)
            assertEquals(1, outlineChild!!.depth)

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
    fun `project workspace tree routes formal chapters, draft branch review, nested dirs, and binary files safely`() {
        val tempRoot = Files.createTempDirectory("oao_proj_actions_test").toFile()
        try {
            val bookDir = File(tempRoot, "BookGamma").apply { mkdirs() }
            File(bookDir, "正文").mkdirs()
            File(bookDir, "正文/第001章.md").writeText("formal chapter")
            File(bookDir, "总纲/分卷").mkdirs()
            File(bookDir, "总纲/分卷/第一卷.md").writeText("vol 1")
            File(bookDir, "总纲/封面.png").writeBytes(byteArrayOf(1, 2, 3))
            File(bookDir, "写作提示").mkdirs()
            File(bookDir, "写作提示/文风.md").writeText("style")
            File(bookDir, "草稿").mkdirs()
            File(bookDir, "草稿/灵感.md").writeText("draft")
            File(bookDir, NovelDraftBranchStore.DRAFT_BRANCH_DIR).mkdirs()
            File(bookDir, "${NovelDraftBranchStore.DRAFT_BRANCH_DIR}/b1/正文.md").apply {
                parentFile?.mkdirs()
                writeText("branch draft")
            }

            val nodes = WorkspaceSectionTree.build(bookDir)
            val defaults = ProjectWorkspaceTreeModel.defaultExpandedPaths(nodes)
            assertFalse("defaultExpandedPaths must skip formal manuscript pointer dir", "正文" in defaults)
            assertFalse("defaultExpandedPaths must skip draft branch dir", NovelDraftBranchStore.DRAFT_BRANCH_DIR in defaults)
            assertTrue("defaultExpandedPaths should expand real folders", "总纲" in defaults)

            val level1 = ProjectWorkspaceTreeModel.flatten(nodes, setOf("总纲", "正文", NovelDraftBranchStore.DRAFT_BRANCH_DIR))
            val formalRow = level1.first { it.node.name == "正文" }
            val branchRow = level1.first { it.node.name == NovelDraftBranchStore.DRAFT_BRANCH_DIR }
            val outlineRow = level1.first { it.node.name == "总纲" }
            val nestedDirRow = level1.first { it.node.relativePath == "总纲/分卷" }
            val binaryFileRow = level1.first { it.node.relativePath == "总纲/封面.png" }

            assertFalse("正文 pointer dir must not mark expanded", formalRow.isExpanded)
            assertFalse("草稿分支 dir must not mark expanded", branchRow.isExpanded)
            assertEquals(ProjectNodeAction.OPEN_CHAPTERS, ProjectWorkspaceTreeModel.resolveRowAction(formalRow))
            assertEquals(ProjectNodeAction.OPEN_DRAFT_REVIEW, ProjectWorkspaceTreeModel.resolveRowAction(branchRow))
            assertEquals(ProjectNodeAction.TOGGLE_DIR, ProjectWorkspaceTreeModel.resolveRowAction(outlineRow))
            assertEquals(ProjectNodeAction.TOGGLE_DIR, ProjectWorkspaceTreeModel.resolveRowAction(nestedDirRow))
            assertEquals(ProjectNodeAction.NONE, ProjectWorkspaceTreeModel.resolveRowAction(binaryFileRow))

            // Multi-level expansion reveals depth-2 viewable file, collapsing parent hides it
            val level2 = ProjectWorkspaceTreeModel.flatten(nodes, setOf("总纲", "总纲/分卷"))
            val nestedFileRow = level2.firstOrNull { it.node.relativePath == "总纲/分卷/第一卷.md" }
            assertTrue("nested depth-2 file must appear when both ancestors expanded", nestedFileRow != null)
            assertEquals(2, nestedFileRow!!.depth)
            assertEquals(ProjectNodeAction.OPEN_FILE, ProjectWorkspaceTreeModel.resolveRowAction(nestedFileRow))

            val collapsedParent = ProjectWorkspaceTreeModel.flatten(nodes, setOf("总纲/分卷"))
            assertFalse(
                "collapsing parent must hide nested child even if child path remained in set",
                collapsedParent.any { it.node.relativePath == "总纲/分卷/第一卷.md" },
            )

            // Source guards: no chat composer, strict workId isolation, real draft review & file viewer
            val projSrc = ProductionSources.read("ui/novel/NovelProjectsScreen.kt")
            assertFalse("Projects screen must not embed a chat composer", projSrc.contains("ChatComposer"))
            assertTrue(projSrc.contains("ProjectWorkspaceTreeModel.resolveRowAction(row)"))
            assertTrue(projSrc.contains("remember(workId)"))
            assertTrue(projSrc.contains("NovelDraftReviewScreen("))

            val reviewSrc = ProductionSources.read("ui/novel/NovelDraftReviewScreen.kt")
            assertTrue(reviewSrc.contains("val selected = remember(workId)"))
            assertTrue(reviewSrc.contains("val diffs = remember(workId)"))
            assertTrue(reviewSrc.contains("NovelDraftBranchStore.mergeApproved("))

            val sectionsSrc = ProductionSources.read("ui/novel/NovelWorkspaceSectionsScreen.kt")
            assertTrue(sectionsSrc.contains("var text by remember(workId, relativePath)"))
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

        val byId = listOf(root, child1, child2).associateBy { it.id }
        assertEquals("s_root", runBlocking { SessionTabModel.resolveRootSessionId(root) { byId[it] } })
        assertEquals("s_root", runBlocking { SessionTabModel.resolveRootSessionId(child1) { byId[it] } })

        assertTrue(
            SessionTabModel.buildTabs("s_root", listOf(root), isGroupRoom = false, "Main", "Sub").isEmpty(),
        )
        assertTrue(
            SessionTabModel.buildTabs("s_root", listOf(root, child1), isGroupRoom = true, "Main", "Sub").isEmpty(),
        )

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
    fun `group room member sessions suppress session tab strip while preserving entry and normal switching`() {
        val anchor = ChatSessionEntity(
            id = "room_anchor_1",
            title = "写作群聊",
            modelId = "m1",
            createdAt = 100L,
            updatedAt = 200L,
            parentSessionId = null,
        )
        val member1 = ChatSessionEntity(
            id = "room_member_1",
            title = "总编",
            modelId = "m1",
            createdAt = 110L,
            updatedAt = 210L,
            parentSessionId = anchor.id,
        )
        val member2 = ChatSessionEntity(
            id = "room_member_2",
            title = "设定师",
            modelId = "m1",
            createdAt = 120L,
            updatedAt = 220L,
            parentSessionId = anchor.id,
        )
        val isGroupAnchor: (String) -> Boolean = { it == anchor.id }

        // Group member opened via avatar or run bar resolves root to room anchor and suppresses tabs
        val groupById = listOf(anchor, member1, member2).associateBy { it.id }
        val memberRoot = runBlocking { SessionTabModel.resolveRootSessionId(member1) { groupById[it] } }
        assertEquals(anchor.id, memberRoot)
        assertEquals(anchor.id, member1.parentSessionId)
        assertTrue(SessionTabModel.isGroupRoomRoot(memberRoot, isGroupAnchor))
        assertTrue(
            SessionTabModel.buildTabs(
                currentSessionId = member1.id,
                familySessions = listOf(anchor, member1, member2),
                isGroupRoom = SessionTabModel.isGroupRoomRoot(memberRoot, isGroupAnchor),
                mainFallbackLabel = "Main",
                subFallbackLabel = "Sub",
            ).isEmpty(),
        )

        // Normal main/sub-session family is unaffected and switches cleanly
        val normalRoot = ChatSessionEntity(
            id = "normal_root",
            title = "普通对话",
            modelId = "m1",
            createdAt = 300L,
            updatedAt = 400L,
            parentSessionId = null,
        )
        val normalSub = ChatSessionEntity(
            id = "normal_sub",
            title = "子代理",
            modelId = "m1",
            createdAt = 310L,
            updatedAt = 410L,
            parentSessionId = normalRoot.id,
        )
        val normalById = listOf(normalRoot, normalSub).associateBy { it.id }
        val normalRootId = runBlocking { SessionTabModel.resolveRootSessionId(normalSub) { normalById[it] } }
        assertEquals(normalRoot.id, normalRootId)
        assertFalse(SessionTabModel.isGroupRoomRoot(normalRootId, isGroupAnchor))
        val normalTabs = SessionTabModel.buildTabs(
            currentSessionId = normalSub.id,
            familySessions = listOf(normalRoot, normalSub),
            isGroupRoom = SessionTabModel.isGroupRoomRoot(normalRootId, isGroupAnchor),
            mainFallbackLabel = "Main",
            subFallbackLabel = "Sub",
        )
        assertEquals(listOf(normalRoot.id, normalSub.id), normalTabs.map { it.sessionId })
        assertTrue(normalTabs[1].isSelected)
        assertFalse(SessionTabModel.isGroupRoomRoot(null, isGroupAnchor))
        assertFalse(SessionTabModel.isGroupRoomRoot("   ", isGroupAnchor))

        // Source guards: no hardcoded isGroupRoom = false, real RoomRuntime wiring, member entry & back preserved
        val tabStripSrc = ProductionSources.read("ui/chat/SessionTabStrip.kt")
        assertFalse(
            "ActiveSessionTabStrip must not hardcode isGroupRoom = false",
            tabStripSrc.contains("isGroupRoom = false"),
        )
        assertTrue(tabStripSrc.contains("SessionTabModel.isGroupRoomRoot(rootId, bridge.isGroupRoomAnchor)"))
        assertTrue(tabStripSrc.contains("if (rootId.isNullOrBlank() || isGroupRoom)"))

        val scaffoldSrc = ProductionSources.read("ui/navigation/ChatSplitScaffold.kt")
        assertTrue(scaffoldSrc.contains("isGroupRoomAnchor = { rootId ->"))
        assertTrue(scaffoldSrc.contains("RoomRuntime.roomIdForSession(roomContext, rootId) != null"))
        assertTrue(scaffoldSrc.contains("onOpenSession = { memberSessionId -> onMoveToInPane(memberSessionId) }"))
        assertTrue(scaffoldSrc.contains("onBack = onBackInPane"))

        val roomSrc = ProductionSources.read("ui/novel/room/RoomScreen.kt")
        assertTrue(roomSrc.contains("onOpenDetail = { onOpenSession(member.sessionId) }"))
        assertTrue(roomSrc.contains("Modifier.clickable { onOpenSession(member!!.sessionId) }"))
    }

    @Test
    fun `session tab root resolution walks ancestors for group grandchild and normal grandchild`() {
        fun session(id: String, parent: String?, createdAt: Long) = ChatSessionEntity(
            id = id, title = id, modelId = "m1",
            createdAt = createdAt, updatedAt = createdAt, parentSessionId = parent,
        )
        // Writing group: anchor <- member <- member's spawned child (grandchild).
        val anchor = session("room_anchor_2", null, 100L)
        val member = session("room_member_9", anchor.id, 110L)
        val grandchild = session("room_member_child", member.id, 120L)
        val groupById = listOf(anchor, member, grandchild).associateBy { it.id }
        val groupRoot = runBlocking {
            SessionTabModel.resolveRootSessionId(grandchild) { groupById[it] }
        }
        assertEquals(anchor.id, groupRoot)
        assertTrue(SessionTabModel.isGroupRoomRoot(groupRoot, { it == anchor.id }))
        assertTrue(
            SessionTabModel.buildTabs(
                currentSessionId = grandchild.id,
                familySessions = listOf(anchor, member),
                isGroupRoom = SessionTabModel.isGroupRoomRoot(groupRoot, { it == anchor.id }),
                mainFallbackLabel = "Main",
                subFallbackLabel = "Sub",
            ).isEmpty(),
        )

        // Normal family: root <- child <- grandchild sees the true root tab.
        val root = session("normal_root_2", null, 200L)
        val child = session("normal_child_2", root.id, 210L)
        val normalGrandchild = session("normal_grandchild_2", child.id, 220L)
        val normalById = listOf(root, child, normalGrandchild).associateBy { it.id }
        val normalRoot = runBlocking {
            SessionTabModel.resolveRootSessionId(normalGrandchild) { normalById[it] }
        }
        assertEquals(root.id, normalRoot)
        val tabs = SessionTabModel.buildTabs(
            currentSessionId = normalGrandchild.id,
            familySessions = listOf(root, child),
            isGroupRoom = false,
            mainFallbackLabel = "Main",
            subFallbackLabel = "Sub",
        )
        assertEquals(listOf(root.id, child.id), tabs.map { it.sessionId })
        assertTrue(tabs[0].isMain)

        // Corrupt links terminate: cycle, self-parent, dangling parent, null session.
        val cycleA = session("cycle_a", "cycle_b", 300L)
        val cycleB = session("cycle_b", "cycle_a", 310L)
        val cycleById = listOf(cycleA, cycleB).associateBy { it.id }
        assertEquals(
            "cycle_b",
            runBlocking { SessionTabModel.resolveRootSessionId(cycleA) { cycleById[it] } },
        )
        val selfParent = session("self_parent", "self_parent", 320L)
        assertEquals(
            "self_parent",
            runBlocking { SessionTabModel.resolveRootSessionId(selfParent) { selfParent } },
        )
        val orphan = session("orphan", "gone_parent", 330L)
        assertEquals(
            "gone_parent",
            runBlocking { SessionTabModel.resolveRootSessionId(orphan) { null } },
        )
        assertEquals(
            null,
            runBlocking { SessionTabModel.resolveRootSessionId(null) { null } },
        )

        // Depth cap: a chain longer than MAX_ANCESTOR_DEPTH stops instead of looping on.
        val chain = (0..SessionTabModel.MAX_ANCESTOR_DEPTH + 5).map { i ->
            session("chain_$i", if (i == 0) null else "chain_${i - 1}", 400L + i)
        }
        val chainById = chain.associateBy { it.id }
        val capped = runBlocking {
            SessionTabModel.resolveRootSessionId(chain.last()) { chainById[it] }
        }
        assertEquals("chain_5", capped)
    }

    @Test
    fun `session tab strip never renders previous session family after switch`() {
        fun session(id: String, parent: String?, createdAt: Long) = ChatSessionEntity(
            id = id, title = id, modelId = "m1",
            createdAt = createdAt, updatedAt = createdAt, parentSessionId = parent,
        )
        val rootA = session("root_a", null, 100L)
        val childA = session("child_a", rootA.id, 110L)
        val staleState = SessionTabStripState(
            forSessionId = childA.id,
            isGroupRoom = false,
            familySessions = listOf(rootA, childA),
        )
        // Switched to another session (e.g. a group member) before its family
        // loads: the previous family's tabs must not render or be clickable.
        assertTrue(
            SessionTabModel.visibleTabs("room_member_x", staleState, "Main", "Sub").isEmpty(),
        )
        assertTrue(
            SessionTabModel.visibleTabs("root_b", staleState, "Main", "Sub").isEmpty(),
        )
        // Matching state renders normally; group state for the current session stays hidden.
        assertEquals(
            listOf(rootA.id, childA.id),
            SessionTabModel.visibleTabs(childA.id, staleState, "Main", "Sub").map { it.sessionId },
        )
        assertTrue(
            SessionTabModel.visibleTabs(
                "room_member_x",
                SessionTabStripState(forSessionId = "room_member_x", isGroupRoom = true),
                "Main",
                "Sub",
            ).isEmpty(),
        )

        // Source guard: single session-keyed state, no separate root/family states to go stale.
        val tabStripSrc = ProductionSources.read("ui/chat/SessionTabStrip.kt")
        assertTrue(tabStripSrc.contains("key1 = currentSessionId"))
        assertTrue(tabStripSrc.contains("SessionTabStripState(forSessionId = currentSessionId)"))
        assertTrue(tabStripSrc.contains("SessionTabModel.visibleTabs("))
        assertFalse(tabStripSrc.contains("produceState<String?>"))
        assertFalse(tabStripSrc.contains("produceState<List<ChatSessionEntity>>"))
    }

    @Test
    fun `startup permission prompted is recorded only from dialog result not before launch`() {
        val requested = listOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
        // Dialog shown and decided (grant or deny): both count as prompted.
        assertEquals(
            requested.toSet(),
            StartupPermissionPolicy.promptedPermissionsAfterResult(
                requested,
                mapOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE to true,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE to false,
                ),
            ),
        )
        // Interrupted request / no dialog: nothing is recorded, next launch may retry.
        assertTrue(
            StartupPermissionPolicy.promptedPermissionsAfterResult(requested, emptyMap()).isEmpty(),
        )
        // Partial result records only what the system actually decided;
        // unrelated result keys are ignored.
        assertEquals(
            setOf(Manifest.permission.READ_EXTERNAL_STORAGE),
            StartupPermissionPolicy.promptedPermissionsAfterResult(
                requested,
                mapOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE to false,
                    Manifest.permission.CAMERA to true,
                ),
            ),
        )

        // Source guards: no markPrompted before launch; recording happens in the
        // result callback, and a launcher failure chains settings without recording.
        val gateSrc = ProductionSources.read("ui/permissions/StartupPermissionGate.kt")
        assertFalse(gateSrc.contains("markPrompted(context, missingRuntime)"))
        assertTrue(gateSrc.contains("promptedPermissionsAfterResult("))
        assertTrue(
            gateSrc.indexOf("promptedPermissionsAfterResult(") <
                gateSrc.indexOf("launcher.launch("),
        )
        assertTrue(gateSrc.contains("pendingRuntimePermissions = missingRuntime"))
    }

    @Test
    fun `startup permission policy audits SDK runtime permissions, skips granted or prompted, and excludes on-demand`() {
        // Android 10 (API 29): READ + WRITE external storage
        assertEquals(
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
            StartupPermissionPolicy.requiredRuntimePermissions(Build.VERSION_CODES.Q),
        )
        // Android 11-12L (API 30-32): READ_EXTERNAL_STORAGE only
        assertEquals(
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE),
            StartupPermissionPolicy.requiredRuntimePermissions(Build.VERSION_CODES.S_V2),
        )
        // Android 13+ (API 33+): POST_NOTIFICATIONS only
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
        // Irrelevant/on-demand permissions must NEVER be requested at startup on any SDK
        for (sdk in listOf(Build.VERSION_CODES.Q, Build.VERSION_CODES.R, Build.VERSION_CODES.S_V2, Build.VERSION_CODES.TIRAMISU, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) {
            val req = StartupPermissionPolicy.requiredRuntimePermissions(sdk).toSet()
            assertTrue(
                "Startup must never request on-demand permissions on SDK $sdk",
                req.intersect(StartupPermissionPolicy.ON_DEMAND_ONLY_PERMISSIONS).isEmpty(),
            )
        }
    }

    @Test
    fun `startup system settings only prompt when active features need them and never re-prompt after dismiss`() {
        // Fresh user with no mounted folders and no scheduled tasks -> zero system setting prompts
        assertTrue(
            StartupPermissionPolicy.computeMissingSystemSettings(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hasMountedFolders = false,
                hasAllFilesAccess = false,
                hasEnabledScheduledTasks = false,
                canScheduleExactAlarms = false,
                isIgnoringBatteryOptimizations = false,
                alreadyDismissed = emptySet(),
            ).isEmpty(),
        )

        // User with mounted folders AND enabled scheduled tasks missing all 3 -> returns all 3
        val allMissing = StartupPermissionPolicy.computeMissingSystemSettings(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            hasMountedFolders = true,
            hasAllFilesAccess = false,
            hasEnabledScheduledTasks = true,
            canScheduleExactAlarms = false,
            isIgnoringBatteryOptimizations = false,
            alreadyDismissed = emptySet(),
        )
        assertEquals(
            listOf(
                StartupSystemSettingKind.ALL_FILES_ACCESS,
                StartupSystemSettingKind.EXACT_ALARM,
                StartupSystemSettingKind.BATTERY_OPTIMIZATION,
            ),
            allMissing,
        )

        // Dismissed once -> never prompted again
        val afterDismiss = StartupPermissionPolicy.computeMissingSystemSettings(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            hasMountedFolders = true,
            hasAllFilesAccess = false,
            hasEnabledScheduledTasks = true,
            canScheduleExactAlarms = false,
            isIgnoringBatteryOptimizations = false,
            alreadyDismissed = setOf(
                StartupSystemSettingKind.ALL_FILES_ACCESS,
                StartupSystemSettingKind.EXACT_ALARM,
                StartupSystemSettingKind.BATTERY_OPTIMIZATION,
            ),
        )
        assertTrue(afterDismiss.isEmpty())

        // MountedFoldersStore real POSIX path check: empty or null/blank paths never trigger All Files Access
        assertFalse(StartupPermissionPolicy.needsAllFilesAccessForMounts(emptyList()))
        assertFalse(StartupPermissionPolicy.needsAllFilesAccessForMounts(listOf(null, "", "   ")))
        assertTrue(
            StartupPermissionPolicy.needsAllFilesAccessForMounts(
                listOf(null, "/storage/emulated/0/Documents/Novel"),
            ),
        )

        // Multi-setting sequential queue: steps through all missing settings and skips already-resolved on resume
        var queue = allMissing
        assertEquals(StartupSystemSettingKind.ALL_FILES_ACCESS, StartupPermissionPolicy.nextSystemSetting(queue))
        queue = StartupPermissionPolicy.advanceAfterSettingAction(queue, StartupSystemSettingKind.ALL_FILES_ACCESS)
        assertEquals(StartupSystemSettingKind.EXACT_ALARM, StartupPermissionPolicy.nextSystemSetting(queue))
        // Simulate returning from OS Settings where EXACT_ALARM was granted or dismissed while BATTERY_OPTIMIZATION remains
        queue = StartupPermissionPolicy.reconcileQueueOnResume(
            remaining = queue,
            stillMissing = setOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION),
        )
        assertEquals(listOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION), queue)
        queue = StartupPermissionPolicy.advanceAfterSettingAction(queue, StartupSystemSettingKind.BATTERY_OPTIMIZATION)
        assertTrue(queue.isEmpty())

        // Source guard: StartupPermissionHost chains OS settings in runtime permission callback,
        // queries MountedFoldersStore, and resumes queued settings on ON_RESUME.
        val gateSrc = ProductionSources.read("ui/permissions/StartupPermissionGate.kt")
        assertTrue(gateSrc.contains("MountedFoldersStore(context)"))
        assertTrue(gateSrc.contains("enqueueMissingSettingsOnce()"))
        assertTrue(gateSrc.contains("Lifecycle.Event.ON_RESUME"))
        assertFalse(gateSrc.contains("persistedUriPermissions"))
    }

    @Test
    fun `startup system setting open failure does not permanently dismiss or stall on resume`() {
        val multiQueue = listOf(
            StartupSystemSettingKind.ALL_FILES_ACCESS,
            StartupSystemSettingKind.BATTERY_OPTIMIZATION,
        )

        // Open failure: do NOT persist dismissed, pop from current launch queue (no immediate re-prompt / no blocking),
        // do NOT wait for non-existent ON_RESUME, and show non-blocking user hint.
        val failedMulti = StartupPermissionPolicy.resolveSettingOpenOutcome(
            queue = multiQueue,
            handled = StartupSystemSettingKind.ALL_FILES_ACCESS,
            launched = false,
        )
        assertFalse(failedMulti.shouldPersistDismissed)
        assertEquals(listOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION), failedMulti.remainingQueue)
        assertFalse(failedMulti.shouldAwaitResume)
        assertTrue(failedMulti.showOpenFailedHint)

        val failedSingle = StartupPermissionPolicy.resolveSettingOpenOutcome(
            queue = listOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION),
            handled = StartupSystemSettingKind.BATTERY_OPTIMIZATION,
            launched = false,
        )
        assertFalse(failedSingle.shouldPersistDismissed)
        assertTrue(failedSingle.remainingQueue.isEmpty())
        assertFalse(failedSingle.shouldAwaitResume)
        assertTrue(failedSingle.showOpenFailedHint)

        // Because open failure does NOT persist dismissal, the missing setting stays eligible on a future launch.
        val nextLaunchEligible = StartupPermissionPolicy.computeMissingSystemSettings(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            hasMountedFolders = false,
            hasAllFilesAccess = true,
            hasEnabledScheduledTasks = true,
            canScheduleExactAlarms = true,
            isIgnoringBatteryOptimizations = false,
            alreadyDismissed = emptySet(),
        )
        assertEquals(listOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION), nextLaunchEligible)

        // Open success with remaining items: persists dismissal, awaits ON_RESUME, no error hint.
        val launchedMulti = StartupPermissionPolicy.resolveSettingOpenOutcome(
            queue = multiQueue,
            handled = StartupSystemSettingKind.ALL_FILES_ACCESS,
            launched = true,
        )
        assertTrue(launchedMulti.shouldPersistDismissed)
        assertEquals(listOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION), launchedMulti.remainingQueue)
        assertTrue(launchedMulti.shouldAwaitResume)
        assertFalse(launchedMulti.showOpenFailedHint)

        // Open success on last item: persists dismissal, no need to await ON_RESUME, no error hint.
        val launchedLast = StartupPermissionPolicy.resolveSettingOpenOutcome(
            queue = listOf(StartupSystemSettingKind.BATTERY_OPTIMIZATION),
            handled = StartupSystemSettingKind.BATTERY_OPTIMIZATION,
            launched = true,
        )
        assertTrue(launchedLast.shouldPersistDismissed)
        assertTrue(launchedLast.remainingQueue.isEmpty())
        assertFalse(launchedLast.shouldAwaitResume)
        assertFalse(launchedLast.showOpenFailedHint)

        // Source guards: honor resolveSettingOpenOutcome, localized hint, and exact Boolean return from PowerOptimizationManager.
        val gateSrc = ProductionSources.read("ui/permissions/StartupPermissionGate.kt")
        assertTrue(gateSrc.contains("resolveSettingOpenOutcome("))
        assertTrue(gateSrc.contains("startup_perm_open_settings_failed"))
        assertFalse(
            "Battery optimization branch must not swallow Boolean return value as true",
            gateSrc.contains("requestBatteryOptimizationExemption(activity)\n                    true"),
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
            "room_run_process_count",
            "room_run_process_running",
            "room_run_process_open_session",
            "room_insert_mention",
            "startup_perm_open_settings",
            "startup_perm_not_now",
            "startup_perm_open_settings_failed",
            "startup_perm_all_files_title",
            "startup_perm_exact_alarm_title",
            "startup_perm_battery_title",
        )
        for (dir in listOf("values", "values-zh", "values-zh-rTW")) {
            val xml = File(ProductionSources.resDir, "$dir/strings_phone_home.xml").readText()
            for (k in keys) {
                assertTrue("$dir/strings_phone_home.xml missing $k", xml.contains("name=\"$k\""))
            }
        }
    }
}
