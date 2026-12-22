package com.ai.assistance.quro.ui.novel.room

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.room.AuthorKind
import com.ai.assistance.quro.core.novel.room.MemberStatus
import com.ai.assistance.quro.core.novel.room.Room
import com.ai.assistance.quro.core.novel.room.RoomMentionDraft
import com.ai.assistance.quro.core.novel.room.RoomMessage
import com.ai.assistance.quro.core.novel.room.RoomRuntime
import com.ai.assistance.quro.ui.components.GlassGlyphs
import com.ai.assistance.quro.ui.components.GlassIconButton
import com.ai.assistance.quro.ui.components.glassDroplet
import com.ai.assistance.quro.ui.navigation.LocalPhoneDrawer
import com.ai.assistance.quro.ui.theme.ChatColors
import com.ai.assistance.quro.ui.theme.CodexHostChrome
import com.ai.assistance.quro.ui.theme.CodexHostRadii
import com.ai.assistance.quro.ui.theme.CodexHostRoleBadge
import com.ai.assistance.quro.ui.theme.CodexHostRunProcessBar
import com.ai.assistance.quro.ui.theme.GlassHazeStyles
import com.ai.assistance.quro.ui.theme.RunProcessEntry
import com.ai.assistance.quro.ui.theme.rememberGlassBlurEnabled
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [T-novel-room-ui] / [T-codex-host-mobile-ui] 写作群聊页：
 * - 顶栏：Codex Host 风格 48dp 薄纱顶栏 + 成员数/运行态副标题 + 成员管理按钮
 * - 消息流：用户气泡 22dp 圆角，成员气泡带头像 + 名字 + 发言角色标签（member.note）+ 群主标识，点头像/名字直达成员独立会话
 * - 可展开运行过程：基于 Codex Host TurnProcessNodeView 的可折叠执行过程条，展示正在运行的成员与分工并可一键跳进该成员会话
 * - 底部输入区：快捷 @ 提及按钮 + 带分工提示的 @ 候选条 + Codex Host 风格圆角输入框
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomScreen(
    roomId: String,
    onBack: () -> Unit,
    isTwoPane: Boolean,
    /** 打开某个成员自己的会话（会话树里挂在群聊下面）。 */
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    val scheduler = remember { RoomRuntime.scheduler(context) }
    val revision by scheduler.revision.collectAsState()
    val busyMap by scheduler.busy.collectAsState()

    val state by produceState<Pair<Room?, List<RoomMessage>>>(null to emptyList(), roomId, revision) {
        value = withContext(Dispatchers.IO) {
            scheduler.withEngineQuiet { room(roomId) to recentMessages(roomId, MESSAGE_WINDOW) }
        }
    }
    val (room, messages) = state
    val busyIds = busyMap[roomId].orEmpty()

    var showMembers by rememberSaveable { mutableStateOf(false) }
    var runProcessExpanded by rememberSaveable(roomId) { mutableStateOf(false) }
    var draft by rememberSaveable(roomId) { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(messages.lastOrNull()?.seq) { if (messages.isNotEmpty()) listState.animateScrollToItem(0) }

    val loaded = room?.id == roomId
    var revealBaseline by remember(roomId) { mutableStateOf<Long?>(null) }
    LaunchedEffect(roomId, loaded) {
        if (revealBaseline == null) revealBaseline = RoomReveal.baseline(loaded, messages.lastOrNull()?.seq)
    }
    val revealed = remember(roomId) { HashSet<String>() }

    val blurOn = rememberGlassBlurEnabled()
    val haze = rememberHazeState(blurEnabled = blurOn)
    val dark = ChatColors.isDark
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    val bg = ChatColors.background
    Box(Modifier.fillMaxSize().background(bg)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (blurOn) Modifier.hazeSource(haze) else Modifier),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 14.dp,
                    end = 14.dp,
                    top = topInset + CodexHostChrome.TopBarHeight + 10.dp,
                    bottom = 10.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (messages.isEmpty() && room != null) {
                    item(key = "empty") {
                        Text(
                            stringResource(R.string.room_empty),
                            color = ChatColors.tertiaryText,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
                        )
                    }
                }
                items(messages.asReversed(), key = { it.id }) { m ->
                    if (room != null) {
                        val animate = RoomReveal.shouldAnimate(m.seq, revealBaseline, m.id in revealed)
                        RevealOnArrive(
                            animate = animate,
                            onDone = { revealed += m.id },
                            modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                        ) { MessageRow(room, m, onOpenSession) }
                    }
                }
            }

            // Expandable run process bar (Codex Host TurnProcessNodeView pattern)
            AnimatedVisibility(visible = busyIds.isNotEmpty() && room != null, enter = fadeIn(), exit = fadeOut()) {
                val activeMembers = room?.members?.filter { it.id in busyIds }.orEmpty()
                val names = activeMembers.joinToString("、") { it.displayName }
                val statusLabel = stringResource(R.string.room_run_process_running)
                val entries = activeMembers.map { member ->
                    val role = member.note.trim().ifBlank {
                        if (room?.leaderMemberId == member.id) stringResource(R.string.room_leader) else null
                    }
                    RunProcessEntry(
                        id = member.id,
                        title = member.displayName,
                        roleLabel = role,
                        statusText = statusLabel,
                        onOpenDetail = { onOpenSession(member.sessionId) },
                    )
                }
                CodexHostRunProcessBar(
                    summaryText = stringResource(R.string.room_thinking, names),
                    countBadge = stringResource(R.string.room_run_process_count, activeMembers.size),
                    expanded = runProcessExpanded,
                    onToggle = { runProcessExpanded = !runProcessExpanded },
                    entries = entries,
                    openActionLabel = stringResource(R.string.room_run_process_open_session),
                )
            }

            if (room != null) {
                MentionChips(room, draft) { draft = it }
                InputBar(
                    text = draft,
                    onText = { draft = it },
                    onInsertMention = {
                        draft = when {
                            draft.isEmpty() -> "@"
                            draft.endsWith("@") || draft.endsWith("＠") -> draft
                            draft.endsWith(" ") -> "$draft@"
                            else -> "$draft @"
                        }
                    },
                    onSend = {
                        val t = draft.trim()
                        if (t.isNotEmpty()) {
                            draft = ""
                            scheduler.send(roomId, t)
                        }
                    },
                )
            }
        }

        // Thin 48dp Codex Host translucent top bar
        Row(
            Modifier
                .fillMaxWidth()
                .then(
                    if (blurOn) {
                        Modifier.hazeEffect(haze, GlassHazeStyles.fade(dark)) {
                            progressive = HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f)
                        }
                    } else Modifier,
                )
                .drawBehind {
                    val extra = 28.dp.toPx()
                    drawRect(
                        Brush.verticalGradient(
                            0f to bg.copy(alpha = 0.78f),
                            0.44f to bg.copy(alpha = 0.58f),
                            0.74f to bg.copy(alpha = 0.24f),
                            1f to bg.copy(alpha = 0f),
                            endY = size.height + extra,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(size.width, size.height + extra),
                    )
                }
                .windowInsetsPadding(WindowInsets.statusBars)
                .height(CodexHostChrome.TopBarHeight)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val drawer = LocalPhoneDrawer.current
            when {
                drawer != null -> GlassIconButton(
                    icon = GlassGlyphs.Sidebar,
                    contentDescription = stringResource(R.string.chat_hide_sidebar),
                    onClick = { drawer.toggle() },
                    modifier = Modifier.padding(start = 4.dp),
                )
                !isTwoPane -> IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = ChatColors.primaryText)
                }
                else -> Spacer(Modifier.size(12.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    room?.title.orEmpty(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ChatColors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (room != null) {
                    val memberText = stringResource(
                        R.string.room_members_count,
                        room.members.count { it.status != MemberStatus.REMOVED },
                    )
                    val subtitle = if (busyIds.isNotEmpty()) {
                        "$memberText · ${stringResource(R.string.room_run_process_count, busyIds.size)}"
                    } else {
                        memberText
                    }
                    Text(
                        subtitle,
                        fontSize = 11.sp,
                        color = ChatColors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            GlassIconButton(
                icon = Icons.Outlined.Groups,
                contentDescription = stringResource(R.string.room_members),
                onClick = { showMembers = true },
                modifier = Modifier.padding(end = 4.dp),
            )
        }
    }

    if (showMembers && room != null) {
        RoomMembersSheet(
            room = room,
            busyIds = busyIds,
            scheduler = scheduler,
            onDismiss = { showMembers = false },
            onOpenSession = { showMembers = false; onOpenSession(it) },
        )
    }
}

private const val MESSAGE_WINDOW = 400

/** 新消息浮入：透明 0→1、往上浮 3dp，约 0.2 秒（Codex Host runningReveal）。 */
@Composable
private fun RevealOnArrive(
    animate: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val progress = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (progress.value < 1f) {
            progress.animateTo(1f, tween(RoomReveal.DURATION_MS, easing = FastOutSlowInEasing))
        }
        onDone()
    }
    val rise = with(LocalDensity.current) { RoomReveal.RISE_DP.dp.toPx() }
    Box(
        modifier.graphicsLayer {
            alpha = progress.value
            translationY = (1f - progress.value) * rise
        },
    ) { content() }
}

@Composable
private fun MessageRow(
    room: Room,
    m: RoomMessage,
    onOpenSession: (String) -> Unit,
) {
    when (m.kind) {
        AuthorKind.SYSTEM -> Text(
            m.text,
            fontSize = 12.sp,
            color = ChatColors.tertiaryText,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
        AuthorKind.HUMAN -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SelectionContainer {
                Text(
                    highlightMentions(m.text, room),
                    fontSize = 15.sp,
                    color = ChatColors.primaryText,
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(CodexHostRadii.Panel))
                        .background(ChatColors.userBubble)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
        AuthorKind.AGENT -> {
            val member = room.member(m.memberId)
            val name = member?.displayName ?: "?"
            val roleNote = member?.note?.trim().orEmpty()
            val canOpenSession = member != null
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Box(
                    modifier = if (canOpenSession) {
                        Modifier.clickable { onOpenSession(member!!.sessionId) }
                    } else Modifier,
                ) {
                    Avatar(name)
                }
                Spacer(Modifier.size(8.dp))
                Column(Modifier.weight(1f, fill = false)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = if (canOpenSession) {
                            Modifier.clickable { onOpenSession(member!!.sessionId) }
                        } else Modifier,
                    ) {
                        Text(
                            name,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = ChatColors.secondaryText,
                        )
                        if (member != null && room.leaderMemberId == member.id) {
                            CodexHostRoleBadge(
                                text = stringResource(R.string.room_leader),
                                accent = true,
                            )
                        }
                        if (roleNote.isNotEmpty()) {
                            CodexHostRoleBadge(text = roleNote)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text(
                            highlightMentions(m.text, room),
                            fontSize = 15.sp,
                            color = ChatColors.primaryText,
                            modifier = Modifier
                                .widthIn(max = 310.dp)
                                .clip(RoundedCornerShape(CodexHostRadii.Xl))
                                .background(ChatColors.secondaryBg)
                                .border(
                                    CodexHostChrome.HairlineThickness,
                                    ChatColors.separator,
                                    RoundedCornerShape(CodexHostRadii.Xl),
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Avatar(name: String, diameter: Int = 30) {
    Box(
        Modifier
            .size(diameter.dp)
            .clip(CircleShape)
            .background(ChatColors.toolCapsuleBg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(1),
            fontSize = (diameter * 0.45f).sp,
            fontWeight = FontWeight.SemiBold,
            color = ChatColors.secondaryText,
        )
    }
}

@Composable
private fun highlightMentions(text: String, room: Room) = buildAnnotatedString {
    val names = room.members.map { it.displayName }.filter { it.isNotBlank() }.sortedByDescending { it.length }
    val link = ChatColors.link
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '@' || c == '＠') {
            val hit = names.firstOrNull { text.regionMatches(i + 1, it, 0, it.length, ignoreCase = true) }
                ?: listOf("所有人", "all", "everyone").firstOrNull { text.regionMatches(i + 1, it, 0, it.length, ignoreCase = true) }
            if (hit != null) {
                withStyle(SpanStyle(color = link, fontWeight = FontWeight.Medium)) { append(text, i, i + 1 + hit.length) }
                i += 1 + hit.length
                continue
            }
        }
        append(c)
        i++
    }
}

/** 输入框末尾正在打 @ 名字时，给出带角色分工的成员候选；点一下补全。 */
@Composable
private fun MentionChips(room: Room, draft: String, onPick: (String) -> Unit) {
    val q = RoomMentionDraft.pendingQuery(draft) ?: return
    val candidates = RoomMentionDraft.candidates(room, q)
    if (candidates.isEmpty()) return
    val dark = ChatColors.isDark
    val memberByName = remember(room.members) { room.members.associateBy { it.displayName } }
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (name in candidates) {
            val role = memberByName[name]?.note?.trim().orEmpty()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .glassDroplet(dark, RoundedCornerShape(50))
                    .clickable { onPick(RoomMentionDraft.complete(draft, name)) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    "@$name",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = ChatColors.primaryText,
                )
                if (role.isNotEmpty()) {
                    Text(
                        role,
                        fontSize = 11.sp,
                        color = ChatColors.tertiaryText,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun InputBar(
    text: String,
    onText: (String) -> Unit,
    onInsertMention: () -> Unit,
    onSend: () -> Unit,
) {
    val dark = ChatColors.isDark
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
            .glassDroplet(dark, RoundedCornerShape(24.dp))
            .padding(start = 4.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onInsertMention,
            modifier = Modifier.size(38.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AlternateEmail,
                contentDescription = stringResource(R.string.room_insert_mention),
                tint = ChatColors.secondaryText,
                modifier = Modifier.size(19.dp),
            )
        }
        TextField(
            value = text,
            onValueChange = onText,
            placeholder = { Text(stringResource(R.string.room_input_hint), color = ChatColors.tertiaryText, fontSize = 15.sp) },
            modifier = Modifier.weight(1f),
            maxLines = 6,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                focusedTextColor = ChatColors.primaryText,
                unfocusedTextColor = ChatColors.primaryText,
                cursorColor = ChatColors.primaryText,
            ),
        )
        val enabled = text.isNotBlank()
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (enabled) ChatColors.sendButton else ChatColors.sendButtonDisabled)
                .clickable(enabled = enabled, onClick = onSend),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = stringResource(R.string.room_send),
                tint = ChatColors.background,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
