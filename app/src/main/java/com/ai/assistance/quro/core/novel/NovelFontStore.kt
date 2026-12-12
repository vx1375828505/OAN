package com.ai.assistance.quro.core.novel

import android.content.Context
import android.graphics.Typeface
import android.util.Log
import androidx.compose.ui.text.font.FontFamily
import com.ai.assistance.quro.network.NetworkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * [T-novel-literary-font] 文艺字体的按需下载与缓存。
 *
 * ## 2026-12-09 改为全量版（[T-novel-font-full]）
 * 12-09 设计定稿「字体全量版按需下载」：轻量版只收常用字，书名人名里的生僻字会掉回系统字体，
 * 正是当初否掉子集化的那个毛病。改下**全量版** `LXGWWenKai-Regular.ttf`（约 24.7MB）。
 * 已经下过轻量版的用户不用重下也能继续用：全量版不在时先找轻量版那份缓存（[cachedFile]）。
 * 下面「用的字体」一节是 12-08 的原始记录，保留不删。
 *
 * ## 为什么是「下载」而不是「打包」
 * 主人 2026-12-08 拍板走按需下载。**子集化这条路被我否掉了**：这是写作 App，
 * 标题、书名、金句全是用户自己打的字，子集只收常用字，一旦标题里出现生僻字
 * （人名、门派名、古字都常见），那一行就会**宋体黑体混排**，比整行黑体更难看。
 * 子集化只适合固定文案的营销页。所以这里下的是**官方原版、不改名、不裁剪**。
 *
 * ## 用的字体
 * 霞鹜文楷轻量版 LXGW WenKai Lite Regular `v1.530`，**SIL Open Font License 1.1**。
 * 体积实测 `content-length = 13,949,472` 字节 ≈ 13.3MB（全量版 24.7MB，不选）。
 * 许可证正文随 APK 附在 `assets/fonts/OFL_LXGW_WENKAI.txt`——OFL 要求分发时附带许可证。
 * ⚠️ OFL 里写明了 **Reserved Font Names**：「霞鹜 / 霞鶩 / 落霞孤鹜 / 落霞孤鶩 / LXGW」。
 * 不许把字体改名后分发，也不许用这些保留名去命名修改版；我们下载的是原版，不触碰这条。
 *
 * ## 为什么缓存到 getExternalFilesDir 而不是 filesDir
 * 主人的拍板是「手机优先公共目录，而不是软件本体根目录」。`getExternalFilesDir` 属于
 * **应用外部目录**：不在 APK 私有根目录里、文件管理器可见、卸载即清、**不需要 SAF 权限**。
 * 注意这跟 `UpdateChecker` 故意把 APK 放 `filesDir`（怕用户在系统设置里授权期间被清理）不同：
 * 字体没有那种中途交接系统组件的场景，放外部目录更符合拍板，也不会被系统 LRU 清掉。
 *
 * ## 失败怎么办
 * 全程**不抛异常**，返回 `Result`。没下载、下载失败、文件损坏，UI 一律回退
 * `FontFamily.Serif`（中文仍是黑体）——**不报错、不阻塞阅读**，这是刻意的降级设计。
 */
object NovelFontStore {

    private const val TAG = "NovelFontStore"

    /** 外部缓存子目录名。 */
    private const val FONT_DIR = "fonts"

    /** 官方 release 资源名；缓存文件名与它一致，便于用户自己核对。[T-novel-font-full] 全量版。 */
    const val FONT_FILE_NAME = "LXGWWenKai-Regular.ttf"

    /** 12-08 版下的轻量版缓存名：全量版不在时拿它顶上，不逼老用户重下。 */
    const val LEGACY_LITE_FILE_NAME = "LXGWWenKaiLite-Regular.ttf"

    /**
     * 下载地址（GitHub release 直链，会 302 到 CDN，OkHttp 默认跟随）。
     * [T-novel-font-verify] 2026-12-12 实测：200，跟随到 release-assets 的 CDN，
     * 文件 25,928,940 字节，开头是 TrueType 魔数 `00 01 00 00`，SHA-256 见 [FONT_SHA256]。
     * 万一以后 404，下载会失败并原样报错，标题照旧回退系统字体，不影响阅读。
     */
    const val FONT_URL =
        "https://github.com/lxgw/LxgwWenKai/releases/download/v1.530/$FONT_FILE_NAME"

    /**
     * [T-novel-font-verify] v1.530 全量版的实测字节数（12-12）。没有 content-length 时用它估进度；
     * 下载完的文件也必须正好这么大。
     */
    const val EXPECTED_BYTES = 25_928_940L

    /**
     * [T-novel-font-verify] v1.530 全量版的 SHA-256（12-12 实测）。下载完不对就当失败、删掉半成品：
     * 防的是网关/代理塞进来的错误页、截断文件，或被人换掉的字体文件（字体解析器也是攻击面）。
     * 换字体版本时这里和 [FONT_URL]、[EXPECTED_BYTES] 一起改。
     */
    const val FONT_SHA256 = "2d73eea94ad808999d90c0000c239a84a33b09d4bc6ab6c5b8bbf1eda8a7fc8b"

    /** 给人看的体积文案。 */
    const val SIZE_LABEL = "24.7 MB"

    /** 许可证正文在 APK 里的位置。 */
    const val LICENSE_ASSET = "fonts/OFL_LXGW_WENKAI.txt"

    /** 低于这个长度一定是截断或错误页，直接当失败。 */
    private const val MIN_VALID_BYTES = 1_000_000L

    /**
     * 读超时放宽：13MB 在弱网下会很久，30 秒会误判失败。
     *
     * **必须走路由**：`NetworkCoverageTest.everyHttpClientInTheAppIsAccountedFor` 会扫全树，
     * 凡是自建 `OkHttpClient.Builder()` 的文件都必须在「已路由」名单里登记，否则新客户端
     * 悄悄直连——用户在「设置 > 网络」里配的代理/Tailscale 会对他看不见的流量失效。
     * 这里照 [com.ai.assistance.quro.data.UpdateChecker] 的做法：建一个 baseClient，
     * 每次经 `NetworkHttp.client(DEFAULT_TAG, base)` 取路由后的实例。
     */
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20L, TimeUnit.SECONDS)
        .readTimeout(180L, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val client: OkHttpClient
        get() = NetworkHttp.client(NetworkHttp.DEFAULT_TAG, baseClient)

    /** 缓存目录；外部存储不可用（极少数机器）时返回 null，调用方按未就绪处理。 */
    fun cacheDir(context: Context): File? =
        runCatching { context.getExternalFilesDir(FONT_DIR) }.getOrNull()

    /**
     * 已就绪的字体文件；不存在或明显不完整时返回 null。
     * [T-novel-font-full] 先找全量版，没有再找 12-08 下过的轻量版。
     */
    fun cachedFile(context: Context): File? {
        val dir = cacheDir(context) ?: return null
        return validFont(File(dir, FONT_FILE_NAME)) ?: validFont(File(dir, LEGACY_LITE_FILE_NAME))
    }

    /** 全量版是否已就绪（下载入口据此判断要不要再下，轻量版不算）。 */
    private fun fullFile(context: Context): File? =
        cacheDir(context)?.let { validFont(File(it, FONT_FILE_NAME)) }

    private fun validFont(f: File): File? {
        if (!f.isFile || f.length() < MIN_VALID_BYTES) return null
        // TrueType 轮廓的魔数是 0x00010000；被网关替换成 HTML 错误页时首字节不对。
        return runCatching {
            f.inputStream().use { input ->
                val head = ByteArray(4)
                if (input.read(head) != 4) return null
                val ok = (head[0] == 0.toByte() && head[1] == 1.toByte() &&
                    head[2] == 0.toByte() && head[3] == 0.toByte()) ||
                    (head[0] == 'O'.code.toByte() && head[1] == 'T'.code.toByte() &&
                        head[2] == 'T'.code.toByte() && head[3] == 'O'.code.toByte())
                if (ok) f else null
            }
        }.getOrElse {
            Log.w(TAG, "cachedFile: 读取头部失败", it)
            null
        }
    }

    fun isReady(context: Context): Boolean = cachedFile(context) != null

    /**
     * [T-novel-font-verify] 下载完的文件和官方那份一不一样。一样返回 null，不一样返回给人看的原因。
     * 只在下载那一刻校验一次；已经缓存的文件不再每次打开都算一遍 25MB 的哈希。
     */
    internal fun verifyDownloaded(
        file: File,
        expectedBytes: Long = EXPECTED_BYTES,
        expectedSha256: String = FONT_SHA256,
    ): String? {
        val size = file.length()
        if (size != expectedBytes) return "下载的文件大小不对：$size 字节，应为 $expectedBytes 字节"
        val actual = runCatching { sha256Hex(file) }.getOrElse { return "读不了下载的文件：${it.message}" }
        if (!actual.equals(expectedSha256, ignoreCase = true)) return "下载的文件和官方字体对不上（校验值不同）"
        return null
    }

    internal fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 下载字体到外部缓存目录。幂等：已就绪直接返回现有文件，不重复占流量。
     *
     * 落盘走「先写 .tmp 再 rename」，中途被杀不会留下半个 ttf 骗过 [cachedFile]。
     */
    suspend fun download(context: Context, onProgress: (Float) -> Unit = {}): Result<File> =
        withContext(Dispatchers.IO) {
            fullFile(context)?.let { return@withContext Result.success(it) }
            val dir = cacheDir(context)
                ?: return@withContext Result.failure(IllegalStateException("外部存储不可用"))
            if (!dir.exists() && !dir.mkdirs()) {
                return@withContext Result.failure(IllegalStateException("无法创建字体缓存目录"))
            }
            val outFile = File(dir, FONT_FILE_NAME)
            val tmpFile = File(dir, "$FONT_FILE_NAME.tmp")
            // 上一次中断留下的半成品先清掉（同 UpdateChecker 的处理）。
            if (tmpFile.exists()) tmpFile.delete()
            return@withContext runCatching {
                val req = Request.Builder().url(FONT_URL).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: error("空响应体")
                    val total = body.contentLength().takeIf { it > 0 } ?: EXPECTED_BYTES
                    body.byteStream().use { input ->
                        tmpFile.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var read = input.read(buf)
                            var done = 0L
                            var lastPct = -1
                            while (read > 0) {
                                output.write(buf, 0, read)
                                done += read
                                val pct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct / 100f)
                                }
                                read = input.read(buf)
                            }
                            output.flush()
                        }
                    }
                    if (tmpFile.length() < MIN_VALID_BYTES) {
                        error("下载不完整：${tmpFile.length()} 字节")
                    }
                    // [T-novel-font-verify] 大小和指纹都要对上，才把它当成字体放进缓存。
                    verifyDownloaded(tmpFile)?.let { problem -> error(problem) }
                    if (!tmpFile.renameTo(outFile)) {
                        // rename 失败退回直接覆盖，保证写入不丢（同 NovelRepository.atomicWrite）。
                        tmpFile.copyTo(outFile, overwrite = true)
                        tmpFile.delete()
                    }
                    fullFile(context) ?: error("字体文件校验未通过")
                }
            }.onFailure {
                Log.w(TAG, "download: 字体下载失败", it)
                tmpFile.delete()
            }.recoverCatching { e ->
                // [T-novel-font-full] 全量版没下成，但手里有 12-08 的轻量版：先用它，开关照样能开。
                cachedFile(context) ?: throw e
            }
        }

    /** 删除缓存（关闭作品级开关时可选调用，把空间还给用户）。全量版与轻量版一起删。 */
    fun clear(context: Context): Boolean {
        val dir = cacheDir(context) ?: return false
        return listOf(FONT_FILE_NAME, LEGACY_LITE_FILE_NAME).all { name ->
            val f = File(dir, name)
            !f.isFile || f.delete()
        }
    }

    /**
     * 把缓存文件包成 [FontFamily]。未就绪返回 null，由调用方回退 `FontFamily.Serif`。
     *
     * ⚠️ `Typeface.createFromFile` 有实打实的解析开销，**必须在外层 remember 住**，
     * 不要在每帧/每次重组里调它。
     */
    fun fontFamily(context: Context): FontFamily? {
        val f = cachedFile(context) ?: return null
        return runCatching { FontFamily(Typeface.createFromFile(f)) }
            .onFailure { Log.w(TAG, "fontFamily: 字体解析失败", it) }
            .getOrNull()
    }
}
