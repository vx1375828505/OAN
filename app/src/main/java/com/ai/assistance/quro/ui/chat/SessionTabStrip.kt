package com.ai.assistance.quro.ui.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.SubdirectoryArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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

/**
 * Family state resolved for exactly one [forSessionId]. Keying the whole state
 * by the session it was resolved for lets the strip refuse to render it for any
 * other session, so switching sessions can never flash the previous tabs while
 * the new family loads asynchronously.
 */
data class SessionTabStripState(
    val forSessionId: String,
    val isGroupRoom: Boolean = false,
    val familySessions: List<ChatSessionEntity> = emptyList(),
)

object SessionTabModel {

    /** Upper bound on ancestor hops when resolving a session's root. */
    const val MAX_ANCESTOR_DEPTH = 32

    /**
     * Walks the full ancestor chain via [lookup] so a grandchild (e.g. a child
     * spawned by a writing-group member) resolves to the true root / group
     * anchor, not just its direct parent. Cycle-safe (a corrupt parent link
     * stops at the highest session reached), depth-capped, and a dangling
     * parent id (row already gone) is treated as the root, matching the
     * previous direct-parent behavior for orphaned children.
     */
    suspend fun resolveRootSessionId(
        currentSession: ChatSessionEntity?,
        lookup: suspend (String) -> ChatSessionEntity?,
    ): String? {
        var current = currentSession ?: return null
        val seen = mutableSetOf(current.id)
        var depth = 0
        while (depth < MAX_ANCESTOR_DEPTH) {
            val parentId = current.parentSessionId?.trim().orEmpty()
            if (parentId.isEmpty()) return current.id
            if (!seen.add(parentId)) return current.id
            current = lookup(parentId) ?: return parentId
            depth++
        }
        return current.id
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

    /**
     * Tabs to render for [currentSessionId] from asynchronously loaded [state].
     * State resolved for a different (previous) session renders nothing, so a
     * session switch never shows stale, clickable tabs from the prior family.
     */
    fun visibleTabs(
        currentSessionId: String,
        state: SessionTabStripState,
        mainFallbackLabel: String,
        subFallbackLabel: String,
    ): List<SessionTabItem> {
        if (state.forSessionId != currentSessionId) return emptyList()
        return buildTabs(
            currentSessionId = currentSessionId,
            familySessions = state.familySessions,
            isGroupRoom = state.isGroupRoom,
            mainFallbackLabel = mainFallbackLabel,
            subFallbackLabel = subFallbackLabel,
        )
    }
}

@Composable
internal fun ActiveSessionTabStrip(
    currentSessionId: String,
    modifier: Modifier = Modifier,
) {
    val bridge = LocalSessionTabBridge.current ?: return
    if (currentSessionId.isBlank() || currentSessionId.startsWith("__new__")) return

    // One state value keyed by session: produceState keeps the previous value
    // across key changes until the producer writes, so root/group/family are
    // carried together with the session they belong to and visibleTabs
    // refuses to render state from the previous session. Keyed by session
    // only: the bridge instance is recreated on scaffold recomposition.
    val state by produceState(
        initialValue = SessionTabStripState(forSessionId = ""),
        key1 = currentSessionId,
    ) {
        value = SessionTabStripState(forSessionId = currentSessionId)
        val current = bridge.chatRepository.getSession(currentSessionId)
        val rootId = SessionTabModel.resolveRootSessionId(current) { ancestorId ->
            bridge.chatRepository.getSession(ancestorId)
        }
        val isGroupRoom = SessionTabModel.isGroupRoomRoot(rootId, bridge.isGroupRoomAnchor)
        if (rootId.isNullOrBlank() || isGroupRoom) {
            value = SessionTabStripState(
                forSessionId = currentSessionId,
                isGroupRoom = isGroupRoom,
            )
        } else {
            bridge.chatRepository.observeSessionFamily(rootId).collect { family ->
                value = SessionTabStripState(
                    forSessionId = currentSessionId,
                    isGroupRoom = isGroupRoom,
                    familySessions = family,
                )
            }
        }
    }

    SessionTabStripHost(
        currentSessionId = currentSessionId,
        state = state,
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
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val selected = tab.isSelected
            val shape = RoundedCornerShape(6.dp)
            // [T-ui-rework] Underline tabs, not bordered pills.
            // Motion reference: Xiaxia note 06 horizontal tab expand, rewritten in Compose.
            val underlineWidth by animateDpAsState(
                targetValue = if (selected) 28.dp else 0.dp,
                animationSpec = tween(if (reduceMotion) 0 else 180),
                label = "sessionTabUnderline",
            )
            Column(
                modifier = Modifier
                    .clip(shape)
                    .clickable(enabled = !selected) { onSelectSession(tab.sessionId) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Row(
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
                Box(
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .height(2.dp)
                        .width(underlineWidth)
                        .background(if (selected) scheme.primary else Color.Transparent),
                )
            }
        }
    }
}

@Composable
internal fun SessionTabStripHost(
    currentSessionId: String,
    state: SessionTabStripState,
    onSelectSession: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val mainFallback = stringResource(R.string.session_tabs_main_label)
    val subFallback = stringResource(R.string.session_tabs_sub_fallback)
    val tabs = SessionTabModel.visibleTabs(
        currentSessionId = currentSessionId,
        state = state,
        mainFallbackLabel = mainFallback,
        subFallbackLabel = subFallback,
    )
    SessionTabStrip(
        tabs = tabs,
        onSelectSession = onSelectSession,
        modifier = modifier,
    )
}
