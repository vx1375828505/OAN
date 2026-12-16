package com.ai.assistance.quro.ui.novel.room

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.room.MemberStatus
import com.ai.assistance.quro.core.novel.room.Room
import com.ai.assistance.quro.core.novel.room.RoomMember
import com.ai.assistance.quro.core.novel.room.RoomModelChoice
import com.ai.assistance.quro.core.novel.room.RoomNames
import com.ai.assistance.quro.core.novel.room.RoomRuntime
import com.ai.assistance.quro.core.novel.room.RoomScheduler
import com.ai.assistance.quro.ui.theme.ChatColors
import kotlinx.coroutines.launch

/** [T-novel-room-ui] 成员面板：谁在群里、谁是组长、静音 / 移出、接力上限、加人。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoomMembersSheet(
    room: Room,
    busyIds: Set<String>,
    scheduler: RoomScheduler,
    onDismiss: () -> Unit,
    onOpenSession: (String) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // [T-novel-room-model] 能选的模型，开面板时读一次。
    val models = remember { RoomRuntime.modelOptions(context) }
    var pickingFor by remember { mutableStateOf<RoomMember?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = ChatColors.background) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.room_members),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = ChatColors.primaryText,
            )
            Spacer(Modifier.height(10.dp))
            for (m in room.members.filter { it.status != MemberStatus.REMOVED }) {
                MemberRow(
                    room, m,
                    thinking = m.id in busyIds,
                    scheduler = scheduler,
                    models = models,
                    onPickModel = { pickingFor = m },
                    onOpenSession = onOpenSession,
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable { adding = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Add, null, tint = ChatColors.link, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(10.dp))
                Text(stringResource(R.string.room_add_member), color = ChatColors.link, fontSize = 15.sp)
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.room_relay_limit, room.relayLimit),
                    color = ChatColors.primaryText,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { scheduler.withEngine { setRelayLimit(room.id, room.relayLimit - 1) } },
                    enabled = room.relayLimit > 1,
                ) { Icon(Icons.Outlined.Remove, null, tint = ChatColors.primaryText) }
                IconButton(
                    onClick = { scheduler.withEngine { setRelayLimit(room.id, room.relayLimit + 1) } },
                    enabled = room.relayLimit < Room.MAX_RELAY_LIMIT,
                ) { Icon(Icons.Outlined.Add, null, tint = ChatColors.primaryText) }
            }
            Text(stringResource(R.string.room_relay_help), color = ChatColors.tertiaryText, fontSize = 12.sp)
        }
    }
    pickingFor?.let { m ->
        ModelPickerDialog(
            current = m.modelEntryId,
            models = models,
            onDismiss = { pickingFor = null },
            onPick = { entryId ->
                pickingFor = null
                RoomRuntime.setMemberModel(context, room.id, m.id, entryId)
            },
        )
    }
    if (adding) {
        val scope = rememberCoroutineScope()
        MemberDialog(
            title = stringResource(R.string.room_member_add_title),
            confirm = stringResource(R.string.room_add),
            onDismiss = { adding = false },
        ) { name, note ->
            adding = false
            scope.launch {
                runCatching { RoomRuntime.addMember(context, room.id, name, note) }.onFailure {
                    Toast.makeText(
                        context,
                        context.getString(R.string.room_add_failed, it.message ?: it.javaClass.simpleName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }
}

@Composable
private fun MemberRow(
    room: Room,
    m: RoomMember,
    thinking: Boolean,
    scheduler: RoomScheduler,
    models: List<RoomRuntime.ModelOption>,
    onPickModel: () -> Unit,
    onOpenSession: (String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val isLeader = room.leaderMemberId == m.id
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable { onOpenSession(m.sessionId) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(m.displayName, diameter = 34)
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            val leaderTag = stringResource(R.string.room_leader)
            val mutedTag = stringResource(R.string.room_muted)
            val thinkingTag = stringResource(R.string.room_thinking, "").trim()
            val tags = listOfNotNull(
                leaderTag.takeIf { isLeader },
                mutedTag.takeIf { m.status == MemberStatus.MUTED },
                thinkingTag.takeIf { thinking },
            )
            Text(
                m.displayName + if (tags.isEmpty()) "" else "  · " + tags.joinToString(" · "),
                fontSize = 15.sp,
                color = if (m.status == MemberStatus.MUTED) ChatColors.tertiaryText else ChatColors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (m.note.isNotBlank()) {
                Text(m.note, fontSize = 12.sp, color = ChatColors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val chosen = models.firstOrNull { it.entryId == m.modelEntryId }
            val modelLabel = when {
                chosen != null -> stringResource(R.string.room_model_line, chosen.name)
                RoomModelChoice.isMissing(m.modelEntryId, models.map { it.entryId }) -> stringResource(R.string.room_model_missing)
                else -> stringResource(R.string.room_model_follow_default)
            }
            Text(
                modelLabel,
                fontSize = 12.sp,
                color = ChatColors.tertiaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClick = onPickModel),
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Outlined.MoreHoriz, null, tint = ChatColors.secondaryText)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.room_open_member)) },
                    onClick = { menu = false; onOpenSession(m.sessionId) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.room_pick_model)) },
                    onClick = { menu = false; onPickModel() },
                )
                if (isLeader || m.status == MemberStatus.ACTIVE) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (isLeader) R.string.room_clear_leader else R.string.room_make_leader)) },
                        onClick = {
                            menu = false
                            runCatching { scheduler.withEngine { setLeader(room.id, if (isLeader) null else m.id) } }
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(if (m.status == MemberStatus.MUTED) R.string.room_unmute else R.string.room_mute)) },
                    onClick = {
                        menu = false
                        val next = if (m.status == MemberStatus.MUTED) MemberStatus.ACTIVE else MemberStatus.MUTED
                        scheduler.withEngine { setStatus(room.id, m.id, next) }
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.room_remove), color = ChatColors.warningText) },
                    onClick = {
                        menu = false
                        scheduler.withEngine { setStatus(room.id, m.id, MemberStatus.REMOVED) }
                    },
                )
            }
        }
    }
}

/** 加一个成员：名字 + 负责什么。 */
@Composable
private fun MemberDialog(
    title: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, note: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val problem = if (name.isEmpty()) null else RoomNames.problem(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.room_member_name)) },
                    isError = problem != null,
                    supportingText = if (problem != null) {
                        { Text(problem) }
                    } else {
                        null
                    },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.room_member_note)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim(), note.trim()) }, enabled = name.isNotBlank() && problem == null) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/**
 * 建群：群名 + 成员（默认「写手」「编辑」两位，可改可删可加）。
 * 建好回调锚点会话 id，调用方把它当普通会话打开。
 */
@Composable
fun CreateRoomDialog(onDismiss: () -> Unit, onCreated: (anchorSessionId: String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val defaultTitle = stringResource(R.string.room_default_title)
    val d1 = stringResource(R.string.room_default_member_1) to stringResource(R.string.room_default_note_1)
    val d2 = stringResource(R.string.room_default_member_2) to stringResource(R.string.room_default_note_2)
    var title by remember { mutableStateOf(defaultTitle) }
    val names = remember { mutableStateListOf(d1.first, d2.first) }
    val notes = remember { mutableStateListOf(d1.second, d2.second) }
    var busy by remember { mutableStateOf(false) }
    val problems = names.map { if (it.isEmpty()) null else RoomNames.problem(it) }
    val filled = names.indices.filter { names[it].isNotBlank() }
    val duplicate = filled.map { names[it].trim().lowercase() }.let { it.size != it.toSet().size }
    val ok = !busy && title.isNotBlank() && filled.isNotEmpty() && problems.all { it == null } && !duplicate
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.room_create_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.room_title_hint)) },
                    singleLine = true,
                )
                for (i in names.indices) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val p = problems.getOrNull(i)
                        Column(Modifier.weight(1f)) {
                            OutlinedTextField(
                                value = names[i],
                                onValueChange = { names[i] = it },
                                label = { Text(stringResource(R.string.room_member_name)) },
                                isError = p != null,
                                supportingText = if (p != null) {
                                    { Text(p) }
                                } else {
                                    null
                                },
                                singleLine = true,
                            )
                            OutlinedTextField(
                                value = notes[i],
                                onValueChange = { notes[i] = it },
                                label = { Text(stringResource(R.string.room_member_note)) },
                                singleLine = true,
                            )
                        }
                        if (names.size > 1) {
                            IconButton(onClick = { names.removeAt(i); notes.removeAt(i) }) {
                                Icon(Icons.Outlined.Close, null)
                            }
                        }
                    }
                }
                TextButton(onClick = { names.add(""); notes.add("") }) {
                    Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.room_add_member))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ok,
                onClick = {
                    busy = true
                    val members = filled.map { names[it].trim() to notes[it].trim() }
                    scope.launch {
                        runCatching { RoomRuntime.createRoom(context, title, members) }
                            .onSuccess { onCreated(it.anchorSessionId) }
                            .onFailure {
                                busy = false
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.room_create_failed, it.message ?: it.javaClass.simpleName),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                    }
                },
            ) { Text(stringResource(R.string.room_create)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

/** [T-novel-room-model] 给成员选模型：第一行「跟随默认」，下面是设置里能用的模型。 */
@Composable
private fun ModelPickerDialog(
    current: String?,
    models: List<RoomRuntime.ModelOption>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ChatColors.background,
        title = { Text(stringResource(R.string.room_pick_model)) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                val ids = models.map { it.entryId }
                val followSelected = current == null || RoomModelChoice.isMissing(current, ids)
                ModelChoiceRow(
                    title = stringResource(R.string.room_model_default),
                    subtitle = stringResource(R.string.room_model_default_hint),
                    selected = followSelected,
                    onClick = { onPick(null) },
                )
                for (opt in models) {
                    ModelChoiceRow(
                        title = opt.name,
                        subtitle = opt.provider,
                        selected = opt.entryId == current,
                        onClick = { onPick(opt.entryId) },
                    )
                }
                if (models.isEmpty()) {
                    Text(stringResource(R.string.room_model_none), fontSize = 13.sp, color = ChatColors.secondaryText)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun ModelChoiceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 15.sp,
                color = if (selected) ChatColors.link else ChatColors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(subtitle, fontSize = 12.sp, color = ChatColors.tertiaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) Icon(Icons.Outlined.Check, null, tint = ChatColors.link)
    }
}
