package com.ai.assistance.quro.resources

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * [T-release] META-INF/services 的每一条实现类都必须真实存在。
 *
 * 包名改名（`com.openminis.app` → `com.ai.assistance.quro`）时，ACRA 的
 * `org.acra.sender.ReportSenderFactory` 服务文件被漏下，仍指向已不存在的类：
 * debug 构建与单测都不看这个文件，只有 release 的 `minifyGithubReleaseWithR8`
 * 会报 Missing class —— 也就是说 CI 绿着，发布链红着；即便放过，运行期这个
 * 崩溃文件发送器也永远加载不出来。
 *
 * 判定放宽为「源码里有」或「测试类路径里能加载」：Kotlin 允许一个文件放多个类，
 * 只按 FQCN 拼路径会把 `CrashFileSenderFactory`（写在 CrashFileReporter.kt 里）
 * 误判成缺失。
 */
class MetaInfServicesGuardTest {

    @Test
    fun `每一条服务实现都能解析到真实类`() {
        val dir = File(ProductionSources.moduleDir, "src/main/resources/META-INF/services")
        assertTrue("services dir missing: $dir", dir.isDirectory)
        val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
        assertTrue("no service declaration files found", files.isNotEmpty())

        val javaRoot = File(ProductionSources.moduleDir, "src/main/java")
        val broken = ArrayList<String>()
        files.forEach { f ->
            f.readLines()
                .map { it.substringBefore('#').trim() }
                .filter { it.isNotEmpty() }
                .forEach { fqcn ->
                    val sourceExists = File(javaRoot, fqcn.replace('.', '/') + ".kt").isFile ||
                        File(javaRoot, fqcn.replace('.', '/') + ".java").isFile
                    val loadable = try {
                        Class.forName(fqcn, false, this::class.java.classLoader)
                        true
                    } catch (_: Throwable) {
                        false
                    }
                    if (!sourceExists && !loadable) broken += "${f.name} -> $fqcn"
                }
        }

        if (broken.isNotEmpty()) {
            fail("META-INF/services entries point at missing classes:\n" + broken.joinToString("\n"))
        }
    }
}
