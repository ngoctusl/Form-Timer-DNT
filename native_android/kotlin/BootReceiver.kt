package com.dnt.autoform

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val validActions = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            "android.intent.action.QUICKBOOT_POWERON"
        )
        if (validActions.contains(action)) {
            SystemLogger.log(context, "INFO", "BootReceiver", "Tự động khôi phục lịch chạy ngầm", "Sự kiện hệ thống: $action")
            AlarmScheduler.rescheduleAll(context)
            AppUpdater.schedulePeriodicBackgroundCheck(context)
        }
    }
}
