package com.ai.assistance.quro.ui.novel

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import kotlinx.coroutines.launch

internal object InteractionTiming {
    const val Press = 90
    const val Exit = 130
    const val Enter = 190
    const val Page = 240
}

internal val LocalNotice = staticCompositionLocalOf<(String) -> Unit> { {} }

@Composable
internal fun NoticeHost(content: @Composable () -> Unit) {
    val host = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val post: (String) -> Unit = remember(host, scope) {
        { message ->
            scope.launch {
                host.currentSnackbarData?.dismiss()
                host.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Short)
            }
            Unit
        }
    }
    CompositionLocalProvider(LocalNotice provides post) {
        Box(Modifier.fillMaxSize()) {
            content()
            SnackbarHost(host, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 12.dp))
        }
    }
}

@Composable
internal fun CountRoll(value: String, content: @Composable (String) -> Unit) {
    AnimatedContent(
        targetState = value,
        modifier = Modifier.clearAndSetSemantics { contentDescription = value },
        transitionSpec = {
            (slideInVertically(tween(InteractionTiming.Enter)) { it / 3 } + fadeIn(tween(130)))
                .togetherWith(slideOutVertically(tween(120)) { -it / 3 } + fadeOut(tween(90)))
        },
        label = "reading-count",
        content = { content(it) },
    )
}

internal fun matchesTitle(title: String, query: String): Boolean =
    title.contains(query.trim(), ignoreCase = true)

@Composable
internal fun CatalogFilter(query: String, update: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val close = { manager.clearFocus(); update("") }
    BackHandler(onBack = close)
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = query, onValueChange = update,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).focusRequester(focus),
        singleLine = true,
        label = { Text(stringResource(R.string.sessionlist_search_action)) },
        trailingIcon = {
            IconButton(onClick = close) {
                Icon(Icons.Default.Close, stringResource(android.R.string.cancel))
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { manager.clearFocus() }),
    )
}

@Composable
internal fun SearchAction(open: () -> Unit) {
    IconButton(onClick = open) {
        Icon(Icons.Default.Search, stringResource(R.string.sessionlist_search_action))
    }
}
