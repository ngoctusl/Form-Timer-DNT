package com.dnt.autoform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class FormAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val scheduleId = intent.getIntExtra("schedule_id", 100)
        val label = intent.getStringExtra("schedule_label") ?: "Lịch tự động hàng ngày"

        // Mark ran today immediately to prevent any duplicate firing on the same day
        AlarmScheduler.markRanToday(context, scheduleId)
        SystemLogger.log(context, "INFO", "AlarmReceiver", "Đã đến giờ chạy lịch tự động", "Kích hoạt dịch vụ cho: $label (id=$scheduleId)")

        try {
            val serviceIntent = Intent(context, FormSubmitService::class.java).apply {
                putExtra("schedule_label", label)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (e: Exception) {
            SystemLogger.log(context, "ERROR", "AlarmReceiver", "Không khởi chạy được FormSubmitService", e.stackTraceToString().take(500))
        }
        AlarmScheduler.rescheduleAll(context)
    }
}
