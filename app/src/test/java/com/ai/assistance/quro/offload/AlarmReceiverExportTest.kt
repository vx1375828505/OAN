package com.ai.assistance.quro.offload

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-alarm-receiver-export] 闹钟通知的接收器不能对外开放（未修复事项 #1）。
 *
 * 以前 AlarmReceiver 为了收开机广播整个对外开放，别的 App 发一条显式广播就能让本软件
 * 弹出任意文字的「闹钟」通知。现在开机 / 升级交给 BootRescheduleReceiver，它只认两个
 * 系统保护的动作。这里钉住清单：AlarmReceiver 不开放、没有 intent-filter；
 * BootRescheduleReceiver 开放且只挂这两个动作。
 */
class AlarmReceiverExportTest {

    private val manifest: String =
        File(ProductionSources.moduleDir, "src/main/AndroidManifest.xml").readText()

    private fun receiverBlock(name: String): String {
        val at = manifest.indexOf("android:name=\"$name\"")
        assertTrue("$name 没在清单里登记", at >= 0)
        val open = manifest.lastIndexOf("<receiver", at)
        // 起始标签在第一个 ">" 处结束；前一个字符是 "/" 就是自闭合的 <receiver ... />
        val tagEnd = manifest.indexOf(">", at)
        val end = if (manifest[tagEnd - 1] == '/') tagEnd else manifest.indexOf("</receiver>", at)
        return manifest.substring(open, end)
    }

    @Test
    fun `alarm receiver is not exported and has no intent filter`() {
        val block = receiverBlock(".offload.AlarmReceiver")
        assertTrue("AlarmReceiver 必须 exported=false", block.contains("android:exported=\"false\""))
        assertTrue("AlarmReceiver 不能再挂 intent-filter", !block.contains("<intent-filter"))
    }

    @Test
    fun `boot receiver only listens to the two system broadcasts`() {
        val block = receiverBlock(".offload.BootRescheduleReceiver")
        assertTrue(block.contains("android:exported=\"true\""))
        val actions = Regex("<action android:name=\"([^\"]+)\"").findAll(block).map { it.groupValues[1] }.toSet()
        assertTrue(
            "只认开机和本软件升级，实际：$actions",
            actions == setOf("android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED"),
        )
    }

    @Test
    fun `boot receiver drops any other action`() {
        val src = ProductionSources.read("offload/BootRescheduleReceiver.kt")
        assertTrue(src.contains("if (!isRescheduleAction(intent.action))"))
    }
}
