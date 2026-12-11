package com.ai.assistance.quro.offload

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ai.assistance.quro.logging.AppLogger

/**
 * [T-alarm-receiver-export] 开机 / 软件升级后把定时任务重新登记到 AlarmManager。
 *
 * 以前这件事和「闹钟响了发通知」挤在同一个 [AlarmReceiver] 里，为了收系统的开机广播
 * 整个接收器只能对外开放，别的 App 就能直接发一条显式广播，让本软件弹出任意文字的
 * 「闹钟」通知（未修复事项 #1）。现在拆开：对外开放的只有这一个，只认两个系统保护的
 * 动作（普通 App 发不出来），其余一律丢掉；[AlarmReceiver] 改为不对外开放，只收本软件
 * 自己定的闹钟。
 */
class BootRescheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!isRescheduleAction(intent.action)) {
            AppLogger.warning(TAG, "ignored unexpected action: ${intent.action}")
            return
        }
        rescheduleAll(context, intent.action)
    }

    companion object {
        private const val TAG = "BootRescheduleReceiver"

        /** 只认开机和本软件被升级这两个系统广播。 */
        fun isRescheduleAction(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED

        /**
         * [T-android-scheduled-tasks-design] 系统开机会清掉所有待响的闹钟，升级会清掉本软件的；
         * 把开着的定时任务重新登记一遍（可重复调用）。旧的 AlarmOffloadManager 重复闹钟
         * 由系统保留，不用在这里补。
         */
        fun rescheduleAll(context: Context, action: String?) {
            AppLogger.info(TAG, "$action — re-registering scheduled task alarms")
            try {
                com.ai.assistance.quro.scheduled.ScheduledTaskManager(context).rescheduleAll()
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "scheduled-task rescheduleAll failed: ${t.message}")
            }
        }
    }
}
