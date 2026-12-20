package com.ai.assistance.quro.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.auth.ChatGptPlanOAuthPrototype
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Self-contained modal bottom sheet for the minimal "Sign in with ChatGPT"
 * (plan usage) prototype. Kept completely separate from existing API Key
 * and custom model provider flows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatGptPlanPrototypeSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf(ChatGptPlanOAuthPrototype.loadStatus(context)) }
    var busy by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var phaseText by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    var testModel by remember { mutableStateOf("gpt-5") }
    var testPrompt by remember { mutableStateOf("你好，请用一句话回复：套餐测试成功。") }
    var streamOutput by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            // Do not keep a dangling callback server open if user leaves sheet during auth.
            if (busy) {
                ChatGptPlanOAuthPrototype.cancelActiveOperations()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (busy || testing) {
                ChatGptPlanOAuthPrototype.cancelActiveOperations()
            }
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "用 ChatGPT 登录（包月授权原型）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "仅用于验证官方开源客户端授权链路：系统浏览器授权 → 回到本应用 → 不填密钥发送一条流式测试请求。不会修改现有自定义模型，也不会自动回退按量计费。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Status card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val statusLabel = when (status.state) {
                    ChatGptPlanOAuthPrototype.AuthState.SIGNED_OUT -> "当前状态：未登录"
                    ChatGptPlanOAuthPrototype.AuthState.AUTHORIZED_PLAN_READY -> "当前状态：已授权（可用套餐额度）"
                    ChatGptPlanOAuthPrototype.AuthState.IDENTITY_ONLY_NO_PLAN_SCOPE -> "当前状态：仅完成身份登录（未授予套餐用量权限）"
                    ChatGptPlanOAuthPrototype.AuthState.TOKEN_EXPIRED -> "当前状态：授权令牌已过期（请重新授权）"
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = when (status.state) {
                        ChatGptPlanOAuthPrototype.AuthState.AUTHORIZED_PLAN_READY -> MaterialTheme.colorScheme.primary
                        ChatGptPlanOAuthPrototype.AuthState.IDENTITY_ONLY_NO_PLAN_SCOPE,
                        ChatGptPlanOAuthPrototype.AuthState.TOKEN_EXPIRED -> MaterialTheme.colorScheme.error
                        ChatGptPlanOAuthPrototype.AuthState.SIGNED_OUT -> MaterialTheme.colorScheme.onSurface
                    },
                )
                status.email?.let {
                    Text(
                        text = "账号：$it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                status.maskedClientId?.let {
                    Text(
                        text = "客户端编号：$it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "身份校验：${if (status.identityVerified) "已通过" else "未通过"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "套餐权限：${if (status.hasPlanScope) "已授予" else "未授予"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "令牌状态：${
                        when {
                            status.state == ChatGptPlanOAuthPrototype.AuthState.SIGNED_OUT -> "无"
                            status.isTokenExpired -> "已过期"
                            else -> "有效"
                        }
                    }",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (busy || testing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = phaseText ?: "处理中…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            message?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            // Auth actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (busy) {
                    OutlinedButton(
                        onClick = {
                            ChatGptPlanOAuthPrototype.cancelActiveOperations()
                            activeJob?.cancel()
                            busy = false
                            phaseText = null
                            isError = false
                            message = "已取消登录"
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("取消登录")
                    }
                } else {
                    Button(
                        onClick = {
                            busy = true
                            message = null
                            isError = false
                            streamOutput = ""
                            activeJob = scope.launch {
                                val result = ChatGptPlanOAuthPrototype.startSignIn(
                                    context = context,
                                    forceNewRegistration = false,
                                    onPhaseChange = { phaseText = it },
                                )
                                busy = false
                                phaseText = null
                                status = ChatGptPlanOAuthPrototype.loadStatus(context)
                                when (result) {
                                    is ChatGptPlanOAuthPrototype.SignInResult.Success -> {
                                        isError = result.snapshot.state != ChatGptPlanOAuthPrototype.AuthState.AUTHORIZED_PLAN_READY
                                        message = if (result.snapshot.state == ChatGptPlanOAuthPrototype.AuthState.AUTHORIZED_PLAN_READY) {
                                            "授权成功，已保存至本地加密存储，可发送测试请求。"
                                        } else {
                                            "仅完成身份登录，未授予套餐用量权限，无法发送套餐测试请求。"
                                        }
                                    }
                                    is ChatGptPlanOAuthPrototype.SignInResult.Cancelled -> {
                                        isError = false
                                        message = result.reason
                                    }
                                    is ChatGptPlanOAuthPrototype.SignInResult.Failure -> {
                                        isError = true
                                        message = result.message
                                    }
                                }
                            }
                        },
                        enabled = !testing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (status.state == ChatGptPlanOAuthPrototype.AuthState.SIGNED_OUT) "用 ChatGPT 登录"
                            else "重新授权",
                        )
                    }
                    if (status.state != ChatGptPlanOAuthPrototype.AuthState.SIGNED_OUT) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    phaseText = "正在退出登录…"
                                    val note = ChatGptPlanOAuthPrototype.signOut(context)
                                    status = ChatGptPlanOAuthPrototype.loadStatus(context)
                                    busy = false
                                    phaseText = null
                                    streamOutput = ""
                                    isError = false
                                    message = note
                                }
                            },
                            enabled = !testing,
                        ) {
                            Text("退出登录")
                        }
                    }
                }
            }

            // Test request section
            OutlinedTextField(
                value = testModel,
                onValueChange = { testModel = it },
                label = { Text("测试模型名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !testing,
            )
            OutlinedTextField(
                value = testPrompt,
                onValueChange = { testPrompt = it },
                label = { Text("测试文本（不填密钥）") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3,
                enabled = !busy && !testing,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        testing = true
                        message = null
                        isError = false
                        streamOutput = ""
                        phaseText = "正在用套餐额度发送流式测试请求…"
                        activeJob = scope.launch {
                            val result = ChatGptPlanOAuthPrototype.sendTestRequest(
                                context = context,
                                model = testModel,
                                prompt = testPrompt,
                                onDelta = { delta ->
                                    scope.launch {
                                        withContext(Dispatchers.Main) {
                                            streamOutput += delta
                                        }
                                    }
                                },
                            )
                            testing = false
                            phaseText = null
                            when (result) {
                                is ChatGptPlanOAuthPrototype.TestRequestResult.Success -> {
                                    streamOutput = result.text
                                    isError = false
                                    message = "流式测试请求成功返回。"
                                }
                                is ChatGptPlanOAuthPrototype.TestRequestResult.Failure -> {
                                    isError = true
                                    message = result.message
                                }
                            }
                        }
                    },
                    enabled = !busy && !testing && status.state == ChatGptPlanOAuthPrototype.AuthState.AUTHORIZED_PLAN_READY,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("发送套餐测试请求")
                }
                TextButton(
                    onClick = {
                        if (busy || testing) ChatGptPlanOAuthPrototype.cancelActiveOperations()
                        onDismiss()
                    },
                ) {
                    Text("关闭")
                }
            }

            if (streamOutput.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "测试响应",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = streamOutput,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}
