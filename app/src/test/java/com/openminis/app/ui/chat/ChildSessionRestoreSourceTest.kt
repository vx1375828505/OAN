package com.ai.assistance.quro.ui.chat

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parent card opens the child session tab, and a child loaded after a
 * restart rebuilds its helper config before the title is shown.
 */
class ChildSessionRestoreSourceTest {

    @Test
    fun `tapping a helper card with a child id opens that child session`() {
        val screen = ProductionSources.read("ui/chat/ChatScreen.kt")
        val card = screen.substringAfter("HelperToolBlock(").substringBefore("onStop =")
        assertTrue(card.contains("childSessionIdFrom(item.block.content)"))
        assertTrue(card.contains("onOpenAgentTranscript(childId)"))
        assertTrue("historical helper cards stay in the parent transcript", screen.contains("HelperToolBlock("))
        val scaffold = ProductionSources.read("ui/navigation/ChatSplitScaffold.kt")
        assertTrue(scaffold.contains("onOpenAgentTranscript = { childId ->"))
        assertTrue(scaffold.contains("onMoveToInPane(childId)"))
        assertFalse(
            "the card must not open only the tool sheet when the child id is known",
            card.contains("onOpenDetail = { viewModel.openToolDetail(it) }"),
        )
    }

    @Test
    fun `loading a child session restores helper config`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val load = vm.substringAfter("val session = chatRepository.getSession(sessionId) ?: return@launch")
            .substringBefore("_sessionTitle.value")
        assertTrue(load.contains("restoreChildHelperConfig(session)"))
        val restore = vm.substringAfter("private suspend fun restoreChildHelperConfig")
            .substringBefore("private suspend fun grantedToolsForResume")
        assertTrue(restore.contains("HelperConfigRestore.build"))
        assertTrue(restore.contains("tasksOfParent"))
        assertTrue(restore.contains("helperConfig = restored"))
    }

    @Test
    fun `skills and mcp stay on the confirmed config path`() {
        val app = ProductionSources.read("MinisApp.kt")
        assertTrue(app.contains("SkillsCollection(skillRepository)"))
        assertTrue(app.contains("McpCollection(mcpRepository)"))
        val cli = ProductionSources.assetsDir.resolve("default_mount/usr/local/lib/minis-mcp-cli/main.py").readText()
        val add = cli.substringAfter("def cmd_add").substringBefore("def _minis_config")
        val configCall = add.indexOf("_minis_config([\"add\", \"mcp\"")
        val secretWrite = add.indexOf(".secret")
        assertTrue(configCall >= 0)
        assertTrue("client secret must be written only after the confirmed add", secretWrite > configCall)
        assertTrue(cli.contains("_minis_config([\"set\", \"mcp.remove\""))
        assertTrue(cli.contains("mcp.%s.enabled"))
        val skills = ProductionSources.read("config/collections/SkillsCollection.kt")
        assertTrue(skills.contains("minis://settings/skills"))
        assertTrue(skills.contains("Importing a skill pack stays in Settings"))
        val mcp = ProductionSources.read("config/collections/McpCollection.kt")
        assertTrue(mcp.contains("Browser sign-in stays in Settings"))
    }
}
