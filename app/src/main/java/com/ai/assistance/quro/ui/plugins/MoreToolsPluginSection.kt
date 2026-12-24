package com.ai.assistance.quro.ui.plugins

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Message
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.CookieManager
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
import androidx.compose.runtime.LaunchedEffect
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
import com.ai.assistance.quro.ui.webview.WebViewRenderProcess
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * via a synthetic origin (`https://oao-plugin.local/`) where every request is intercepted
 * (never falling through to external network), protected by strict CSP and WebChromeClient
 * permission/dialog blocks, and file/content access disabled. Uninstalling stops and destroys
 * the view immediately.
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
                    var content by remember(file) { mutableStateOf<String?>(null) }
                    var loadFailed by remember(file) { mutableStateOf(false) }
                    LaunchedEffect(file) {
                        val loaded = withContext(Dispatchers.IO) {
                            file?.takeIf { it.length() <= MAX_MARKDOWN_BYTES }
                                ?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
                        }
                        if (loaded == null) loadFailed = true else content = loaded
                    }
                    if (content == null) {
                        CenteredPluginStatus(
                            stringResource(
                                if (loadFailed) {
                                    R.string.plugins_feature_load_error
                                } else {
                                    R.string.plugins_feature_loading
                                },
                            ),
                        )
                    } else {
                        Text(
                            text = content.orEmpty(),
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
                    var rendererGone by remember(plugin.pluginId, plugin.installedAtMs) {
                        mutableStateOf(false)
                    }
                    if (entryFile == null || normalizedEntry == null || rendererGone) {
                        CenteredPluginStatus(stringResource(R.string.plugins_feature_load_error))
                    } else {
                        SandboxedPluginWebView(
                            pluginId = plugin.pluginId,
                            pluginDir = plugin.installDir,
                            entryRelPath = normalizedEntry,
                            onRendererGone = { rendererGone = true },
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

/**
 * [T-oao-plugin-system] Pure resource-resolution and security-header helper for
 * the sandboxed plugin WebView, kept unit-testable on JVM.
 */
internal object PluginSandboxResourceResolver {
    const val SANDBOX_ORIGIN_HOST = "oao-plugin.local"
    const val SANDBOX_ORIGIN_PREFIX = "https://$SANDBOX_ORIGIN_HOST/"

    /**
     * Per-plugin origin host: each plugin gets its own subdomain so cookies,
     * storage and cache state are never shared between plugins. A hash suffix
     * keeps ids that differ only by punctuation/case on distinct origins.
     */
    fun sandboxHostFor(pluginId: String): String {
        val label = pluginId.lowercase()
            .replace(Regex("[^a-z0-9-]"), "-")
            .trim('-')
            .ifEmpty { "plugin" }
            .take(40)
            .trimEnd('-')
            .ifEmpty { "plugin" }
        val hash = pluginId.hashCode().toUInt().toString(16)
        return "$label-$hash.$SANDBOX_ORIGIN_HOST"
    }

    fun sandboxOriginPrefixFor(pluginId: String): String =
        "https://${sandboxHostFor(pluginId)}/"

    /** Percent-encode each path segment so #, ?, %, spaces etc. load correctly. */
    fun encodeEntryPath(relPath: String): String =
        relPath.split('/').joinToString("/") { segment ->
            buildString {
                for (byte in segment.toByteArray(Charsets.UTF_8)) {
                    val ch = byte.toInt().toChar()
                    if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                        ch == '-' || ch == '.' || ch == '_' || ch == '~'
                    ) {
                        append(ch)
                    } else {
                        append('%')
                        append("%02X".format(byte.toInt() and 0xFF))
                    }
                }
            }
        }

    // connect-src 'none' blocks fetch/XHR/WebSocket (including wss to the
    // synthetic .local host or LAN); worker-src/frame-src 'none' block
    // service workers and nested frames. WebRTC has no WebView setting or
    // CSP directive that fully disables it; permission requests are denied
    // in the chrome client, and packet-level verification needs a real device.
    const val SANDBOX_CSP =
        "default-src 'self' data: blob:; " +
            "script-src 'self' 'unsafe-inline'; " +
            "style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data: blob:; " +
            "font-src 'self' data:; " +
            "media-src 'self' data: blob:; " +
            "connect-src 'none'; " +
            "worker-src 'none'; " +
            "frame-src 'none'; " +
            "manifest-src 'none'; " +
            "object-src 'none'; " +
            "frame-ancestors 'none'; " +
            "base-uri 'self'; " +
            "form-action 'none'"

    val SANDBOX_RESPONSE_HEADERS: Map<String, String> = mapOf(
        "Content-Security-Policy" to SANDBOX_CSP,
        "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "no-referrer",
        "Cache-Control" to "no-store",
    )

    private val TEXT_MIME_TYPES = setOf(
        "application/javascript",
        "text/javascript",
        "application/json",
        "application/xml",
        "application/xhtml+xml",
        "image/svg+xml",
    )

    fun isAllowedSandboxOrigin(
        scheme: String?,
        host: String?,
        port: Int = -1,
        userInfo: String? = null,
        expectedHost: String = SANDBOX_ORIGIN_HOST,
    ): Boolean =
        scheme.equals("https", ignoreCase = true) &&
            host.equals(expectedHost, ignoreCase = true) &&
            port == -1 &&
            userInfo.isNullOrEmpty()

    fun isAllowedMethod(method: String?): Boolean =
        method.isNullOrBlank() || method.equals("GET", ignoreCase = true)

    fun resolveSafeLocalFile(rootDir: File, rawUrlPath: String?): File? {
        val relPath = rawUrlPath?.trimStart('/').orEmpty()
        val normalized = PluginPackageReader.normalizeEntryPath(relPath) ?: return null
        return runCatching {
            val canonicalRoot = rootDir.canonicalFile
            val rootPrefix = canonicalRoot.path + File.separator
            val target = File(canonicalRoot, normalized).canonicalFile
            if (!target.path.startsWith(rootPrefix) || !target.isFile) {
                null
            } else {
                target
            }
        }.getOrNull()
    }

    /**
     * Returns (mimeType, charsetOrNull). Binary assets MUST pass null encoding so
     * WebView does not corrupt PNG/JPEG/WOFF2/WASM streams as UTF-8 text.
     */
    fun resolveMimeAndEncoding(
        extension: String,
        systemMime: String? = null,
    ): Pair<String, String?> {
        val ext = extension.lowercase()
        val mime = when (ext) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "application/javascript"
            "css" -> "text/css"
            "svg" -> "image/svg+xml"
            "json" -> "application/json"
            "txt", "md" -> "text/plain"
            "xml" -> "application/xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "ico" -> "image/x-icon"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "wasm" -> "application/wasm"
            else -> systemMime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        }
        val encoding = if (mime.startsWith("text/") || mime in TEXT_MIME_TYPES) "UTF-8" else null
        return mime to encoding
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedPluginWebView(
    pluginId: String,
    pluginDir: File,
    entryRelPath: String,
    onRendererGone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val rootDir = remember(pluginDir) { pluginDir.canonicalFile }
    val sandboxHost = remember(pluginId) {
        PluginSandboxResourceResolver.sandboxHostFor(pluginId)
    }

    DisposableEffect(rootDir, entryRelPath) {
        onDispose {
            expirePluginOriginCookies(sandboxHost)
            webViewRef?.apply {
                stopLoading()
                clearHistory()
                clearFormData()
                clearCache(true)
                destroy()
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                // Per-plugin WebView profile (when supported) isolates cookies
                // and web storage from other plugins and the built-in browser.
                runCatching {
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        WebViewCompat.setProfile(this, "oao-plugin-" + sandboxHost.replace('.', '-'))
                    }
                }
                runCatching {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                }
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    // Keep blockNetworkLoads = false so Chromium routes synthetic
                    // https://oao-plugin.local/ loads into shouldInterceptRequest instead of
                    // failing with a blank screen. External network access is unconditionally
                    // blocked because shouldInterceptRequest NEVER returns null and every
                    // response carries a strict self-only Content-Security-Policy.
                    blockNetworkLoads = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    domStorageEnabled = false
                    databaseEnabled = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    javaScriptCanOpenWindowsAutomatically = false
                    setSupportMultipleWindows(false)
                    @Suppress("DEPRECATION")
                    setGeolocationEnabled(false)
                    mediaPlaybackRequiresUserGesture = true
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest?) {
                        request?.deny()
                    }

                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String?,
                        callback: GeolocationPermissions.Callback?,
                    ) {
                        callback?.invoke(origin, false, false)
                    }

                    override fun onJsAlert(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        result?.cancel()
                        return true
                    }

                    override fun onJsConfirm(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        result?.cancel()
                        return true
                    }

                    override fun onJsPrompt(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        defaultValue: String?,
                        result: JsPromptResult?,
                    ): Boolean {
                        result?.cancel()
                        return true
                    }

                    override fun onJsBeforeUnload(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        result?.cancel()
                        return true
                    }

                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: Message?,
                    ): Boolean = false

                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?,
                    ): Boolean {
                        filePathCallback?.onReceiveValue(null)
                        return true
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val url = request?.url ?: return true
                        if (!PluginSandboxResourceResolver.isAllowedSandboxOrigin(
                                scheme = url.scheme,
                                host = url.host,
                                port = url.port,
                                userInfo = url.userInfo,
                                expectedHost = sandboxHost,
                            )
                        ) {
                            return true
                        }
                        return PluginSandboxResourceResolver.resolveSafeLocalFile(rootDir, url.path) == null
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse {
                        val url = request?.url ?: return emptyForbidden()
                        if (!PluginSandboxResourceResolver.isAllowedMethod(request.method)) {
                            return emptyForbidden()
                        }
                        if (!PluginSandboxResourceResolver.isAllowedSandboxOrigin(
                                scheme = url.scheme,
                                host = url.host,
                                port = url.port,
                                userInfo = url.userInfo,
                                expectedHost = sandboxHost,
                            )
                        ) {
                            return emptyForbidden()
                        }
                        val target = PluginSandboxResourceResolver.resolveSafeLocalFile(rootDir, url.path)
                            ?: return emptyNotFound()
                        val stream = runCatching { FileInputStream(target) }.getOrNull()
                            ?: return emptyNotFound()
                        val ext = target.extension.lowercase()
                        val systemMime = runCatching {
                            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        }.getOrNull()
                        val (mime, encoding) = PluginSandboxResourceResolver.resolveMimeAndEncoding(
                            extension = ext,
                            systemMime = systemMime,
                        )
                        return WebResourceResponse(
                            mime,
                            encoding,
                            200,
                            "OK",
                            PluginSandboxResourceResolver.SANDBOX_RESPONSE_HEADERS,
                            stream,
                        )
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        val handled = WebViewRenderProcess.handle("MoreToolsPluginSection.sandbox", detail)
                        if (view != null && view === webViewRef) {
                            webViewRef = null
                        }
                        onRendererGone()
                        return handled
                    }
                }
                webViewRef = this
                val targetUrl = PluginSandboxResourceResolver.sandboxOriginPrefixFor(pluginId) +
                    PluginSandboxResourceResolver.encodeEntryPath(entryRelPath)
                post { loadUrl(targetUrl) }
            }
        },
    )
}

private fun emptyNotFound(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    404,
    "Not Found",
    PluginSandboxResourceResolver.SANDBOX_RESPONSE_HEADERS,
    ByteArrayInputStream(ByteArray(0)),
)

private fun emptyForbidden(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Forbidden",
    PluginSandboxResourceResolver.SANDBOX_RESPONSE_HEADERS,
    ByteArrayInputStream(ByteArray(0)),
)

private const val MAX_MARKDOWN_BYTES = 2L * 1024L * 1024L

/** Expire any cookies set for this plugin origin (and its parent domain). */
private fun expirePluginOriginCookies(sandboxHost: String) {
    runCatching {
        val cookieManager = CookieManager.getInstance()
        val origin = "https://$sandboxHost/"
        val names = cookieManager.getCookie(origin)
            ?.split(';')
            ?.map { it.substringBefore('=').trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        for (name in names) {
            cookieManager.setCookie(
                origin,
                "$name=; Max-Age=0; Path=/; Domain=$sandboxHost",
            )
            cookieManager.setCookie(
                origin,
                "$name=; Max-Age=0; Path=/; Domain=.${PluginSandboxResourceResolver.SANDBOX_ORIGIN_HOST}",
            )
        }
        if (names.isNotEmpty()) cookieManager.flush()
    }
}
