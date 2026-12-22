package com.ai.assistance.quro.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.SubdirectoryArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.data.db.ChatSessionEntity
import com.ai.assistance.quro.data.repository.ChatRepository

/**
 * [T-codex-host-mobile-ui] Horizontal main/sub-session tab model below the chat title bar.
 *
 * Design reference: Codex Host `SlidingTabs.module.css` + `SubagentHeaderLineage.module.css`.
 * Keeps the three collaboration mechanisms strictly separated:
 * - Writing group chats (`isGroupRoom == true`) stay as standalone sidebar rows and are NEVER
 *   split into sub-session tabs.
 * - Standalone chats without child sub-sessions render nothing (zero clutter).
 * - A main session with 1+ child sub-sessions renders a horizontal scrollable pill strip for
 *   instant switching between the main session and its sub-sessions.
 */
data class SessionTabBridge(
    val chatRepository: ChatRepository,
    val onSelectSession: (String) -> Unit,
    val isGroupRoomAnchor: (String) -> Boolean = { false },
)

internal val LocalSessionTabBridge = staticCompositionLocalOf<SessionTabBridge?> { null }

data class SessionTabItem(
    val sessionId: String,
    val title: String,
    val isMain: Boolean,
    val isSelected: Boolean,
)

object SessionTabModel {

    fun resolveRootSessionId(currentSession: ChatSessionEntity?): String? {
        if (currentSession == null) return null
        val parent = currentSession.parentSessionId?.trim().orEmpty()
        return if (parent.isNotEmpty()) parent else currentSession.id
    }

    fun isGroupRoomRoot(
        rootSessionId: String?,
        isGroupRoomAnchor: (String) -> Boolean,
    ): Boolean = !rootSessionId.isNullOrBlank() && isGroupRoomAnchor(rootSessionId)

    fun buildTabs(
        currentSessionId: String,
        familySessions: List<ChatSessionEntity>,
        isGroupRoom: Boolean,
        mainFallbackLabel: String,
        subFallbackLabel: String,
    ): List<SessionTabItem> {
        if (isGroupRoom || familySessions.size <= 1) return emptyList()

        val root = familySessions.firstOrNull { it.parentSessionId.isNullOrBlank() }
            ?: familySessions.first()
        val children = familySessions
            .filter { it.id != root.id }
            .sortedBy { it.createdAt }

        if (children.isEmpty()) return emptyList()

        val tabs = mutableListOf<SessionTabItem>()
        tabs += SessionTabItem(
            sessionId = root.id,
            title = root.title?.trim().takeUnless { it.isNullOrEmpty() } ?: mainFallbackLabel,
            isMain = true,
            isSelected = root.id == currentSessionId,
        )
        children.forEachIndexed { index, child ->
            val label = child.title?.trim().takeUnless { it.isNullOrEmpty() }
                ?: "$subFallbackLabel ${index + 1}"
            tabs += SessionTabItem(
                sessionId = child.id,
                title = label,
                isMain = false,
                isSelected = child.id == currentSessionId,
            )
        }
        return tabs
    }
}

@Composable
internal fun ActiveSessionTabStrip(
    currentSessionId: String,
    modifier: Modifier = Modifier,
) {
    val bridge = LocalSessionTabBridge.current ?: return
    if (currentSessionId.isBlank() || currentSessionId.startsWith("__new__")) return

    val rootId by produceState<String?>(initialValue = null, key1 = currentSessionId) {
        val current = bridge.chatRepository.getSession(currentSessionId)
        value = SessionTabModel.resolveRootSessionId(current)
    }
    val isGroupRoom = remember(rootId, bridge) {
        SessionTabModel.isGroupRoomRoot(rootId, bridge.isGroupRoomAnchor)
    }
    val familySessions by produceState<List<ChatSessionEntity>>(
        initialValue = emptyList(),
        key1 = rootId,
        key2 = isGroupRoom,
    ) {
        val root = rootId
        if (root.isNullOrBlank() || isGroupRoom) {
            value = emptyList()
        } else {
            bridge.chatRepository.observeSessionFamily(root).collect { value = it }
        }
    }

    SessionTabStripHost(
        currentSessionId = currentSessionId,
        familySessions = familySessions,
        isGroupRoom = isGroupRoom,
        onSelectSession = bridge.onSelectSession,
        modifier = modifier,
    )
}

@Composable
internal fun SessionTabStrip(
    tabs: List<SessionTabItem>,
    onSelectSession: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return

    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val selected = tab.isSelected
            val shape = RoundedCornerShape(10.dp)
            Surface(
                shape = shape,
                color = if (selected) scheme.surface else scheme.surfaceContainerLow.copy(alpha = 0.72f),
                border = BorderStroke(
                    width = 0.5.dp,
                    color = if (selected) {
                        scheme.outline.copy(alpha = 0.45f)
                    } else {
                        scheme.outlineVariant.copy(alpha = 0.45f)
                    },
                ),
                shadowElevation = if (selected) 1.dp else 0.dp,
                modifier = Modifier
                    .height(32.dp)
                    .clip(shape)
                    .clickable(enabled = !selected) { onSelectSession(tab.sessionId) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = if (tab.isMain) {
                            Icons.Outlined.ChatBubbleOutline
                        } else {
                            Icons.Outlined.SubdirectoryArrowRight
                        },
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (selected) scheme.primary else scheme.onSurfaceVariant,
                    )
                    Text(
                        text = tab.title,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SessionTabStripHost(
    currentSessionId: String,
    familySessions: List<ChatSessionEntity>,
    isGroupRoom: Boolean,
    onSelectSession: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val mainFallback = stringResource(R.string.session_tabs_main_label)
    val subFallback = stringResource(R.string.session_tabs_sub_fallback)
    val tabs = SessionTabModel.buildTabs(
        currentSessionId = currentSessionId,
        familySessions = familySessions,
        isGroupRoom = isGroupRoom,
        mainFallbackLabel = mainFallback,
        subFallbackLabel = subFallback,
    )
    SessionTabStrip(
        tabs = tabs,
        onSelectSession = onSelectSession,
        modifier = modifier,
    )
}
