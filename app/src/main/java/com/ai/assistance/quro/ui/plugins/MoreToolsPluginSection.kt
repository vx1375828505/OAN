package com.ai.assistance.quro.ui.plugins

import android.annotation.SuppressLint
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoGraph
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ai.assistance.quro.R
import com.ai.assistance.quro.plugin.InstalledPluginItem
import com.ai.assistance.quro.plugin.PluginEntryKind
import com.ai.assistance.quro.plugin.PluginManager
import com.ai.assistance.quro.plugin.PluginPackageReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

/**
 * [T-oao-plugin-system] Dedicated section for Sidebar -> More displaying ONLY
 * installed plugins with a display UI, strictly ordered by installation sequence
 * (oldest first). No pending packages, no generic "Plugins" manager icon, and no
 * drag/pin/manual sorting.
 */
@Composable
fun MoreToolsInstalledPluginsSection(
    pluginManager: PluginManager,
    onOpenPlugin: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapshot by pluginManager.state.collectAsState()
    val tiles = remember(snapshot.installed) {
        PluginUiMapper.toMoreToolsTiles(snapshot.installed)
    }
    if (tiles.isEmpty()) return

    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.plugins_more_section_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        val rows = tiles.chunked(4)
        rows.forEach { rowTiles ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowTiles.forEach { tile ->
                    InstalledPluginTile(
                        tile = tile,
                        onClick = { onOpenPlugin(tile.pluginId) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(4 - rowTiles.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun InstalledPluginTile(
    tile: MorePluginTileUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Surface(
        shape = shape,
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, scheme.outlineVariant),
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = pluginIconForKey(tile.iconKey),
                    contentDescription = tile.title,
                    tint = scheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = tile.title,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun pluginIconForKey(key: String): ImageVector = when (key.lowercase()) {
    "graph", "chart", "analytics" -> Icons.Outlined.AutoGraph
    "graphics", "palette", "canvas" -> Icons.Outlined.Palette
    "tool", "build", "util" -> Icons.Outlined.Build
    "widget", "panel" -> Icons.Outlined.Widgets
    else -> Icons.Outlined.Extension
}

/**
 * [T-oao-plugin-system] Feature viewer page for an installed UI plugin.
 *
 * HTML/graphics plugins are served strictly from the plugin's own install directory
 * via a synthetic origin (`https://oao-plugin.local/`) with network loads blocked and
 * file/content access disabled. Uninstalling stops and destroys the view immediately.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginFeatureScreen(
    pluginId: String,
    pluginManager: PluginManager,
    onBack: () -> Unit,
) {
    val snapshot by pluginManager.state.collectAsState()
    val plugin: InstalledPluginItem? = remember(snapshot.installed, pluginId) {
        snapshot.installed.firstOrNull { it.pluginId == pluginId }
    }
    var stoppedByUninstall by remember(pluginId) { mutableStateOf(false) }

    DisposableEffect(pluginId) {
        PluginManager.registerRuntimeStopListener(pluginId) {
            stoppedByUninstall = true
        }
        onDispose {
            PluginManager.unregisterRuntimeStopListener(pluginId)
        }
    }

    val scheme = MaterialTheme.colorScheme
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = plugin?.entry?.title?.takeIf { it.isNotBlank() }
                            ?: plugin?.name
                            ?: stringResource(R.string.plugins_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = scheme.background,
                ),
            )
        },
        containerColor = scheme.background,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                plugin == null || stoppedByUninstall -> {
                    CenteredPluginStatus(stringResource(R.string.plugins_feature_uninstalled))
                }
                plugin.entry == null || !plugin.hasDisplayUi -> {
                    CenteredPluginStatus(stringResource(R.string.plugins_feature_missing_entry))
                }
                plugin.entry.kind == PluginEntryKind.MARKDOWN -> {
                    val file = remember(plugin) { plugin.resolveEntryFile() }
                    val content = remember(file) {
                        file?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
                    }
                    if (content == null) {
                        CenteredPluginStatus(stringResource(R.string.plugins_feature_load_error))
                    } else {
                        Text(
                            text = content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurface,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                        )
                    }
                }
                plugin.entry.kind == PluginEntryKind.HTML -> {
                    val entryFile = remember(plugin) { plugin.resolveEntryFile() }
                    val normalizedEntry = remember(plugin) {
                        PluginPackageReader.normalizeEntryPath(plugin.entry.path)
                    }
                    if (entryFile == null || normalizedEntry == null) {
                        CenteredPluginStatus(stringResource(R.string.plugins_feature_load_error))
                    } else {
                        SandboxedPluginWebView(
                            pluginDir = plugin.installDir,
                            entryRelPath = normalizedEntry,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CenteredPluginStatus(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

private const val SANDBOX_ORIGIN_HOST = "oao-plugin.local"
private const val SANDBOX_ORIGIN_PREFIX = "https://$SANDBOX_ORIGIN_HOST/"

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedPluginWebView(
    pluginDir: File,
    entryRelPath: String,
    modifier: Modifier = Modifier,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val rootDir = remember(pluginDir) { pluginDir.canonicalFile }
    val rootPrefix = remember(rootDir) { rootDir.path + File.separator }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    blockNetworkLoads = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    domStorageEnabled = false
                    databaseEnabled = false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val url = request?.url ?: return true
                        return url.host != SANDBOX_ORIGIN_HOST || url.scheme != "https"
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val url = request?.url ?: return emptyNotFound()
                        if (url.scheme != "https" || url.host != SANDBOX_ORIGIN_HOST) {
                            return emptyNotFound()
                        }
                        val relPath = url.path?.trimStart('/').orEmpty()
                        val normalized = PluginPackageReader.normalizeEntryPath(relPath)
                            ?: return emptyNotFound()
                        val target = File(rootDir, normalized).canonicalFile
                        if (!target.path.startsWith(rootPrefix) || !target.isFile) {
                            return emptyNotFound()
                        }
                        val ext = target.extension.lowercase()
                        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                            ?: when (ext) {
                                "html", "htm" -> "text/html"
                                "js", "mjs" -> "application/javascript"
                                "css" -> "text/css"
                                "svg" -> "image/svg+xml"
                                "json" -> "application/json"
                                else -> "application/octet-stream"
                            }
                        return WebResourceResponse(mime, "UTF-8", FileInputStream(target))
                    }
                }
                webViewRef = this
                loadUrl("$SANDBOX_ORIGIN_PREFIX$entryRelPath")
            }
        },
    )
}

private fun emptyNotFound(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    404,
    "Not Found",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
