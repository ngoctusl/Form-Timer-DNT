package com.dnt.autoform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

object AlarmScheduler {
    private const val ACTION_RUN_FORM = "com.dnt.autoform.ACTION_RUN_FORM"
    private const val PREFS = "autoform_dnt_native"
    private const val KEY_NEXT_RUN_SUMMARY = "next_run_summary"

    fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun markRanToday(context: Context, scheduleId: Int) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("last_run_date_$scheduleId", todayKey()).apply()
    }

    fun hasRunToday(context: Context, scheduleId: Int): Boolean {
        val last = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("last_run_date_$scheduleId", "")
        return last == todayKey()
    }

    fun getNextRunSummary(context: Context): String {
        return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NEXT_RUN_SUMMARY, "") ?: ""
    }

    fun rescheduleAll(context: Context) {
        try {
            val schedules = JSONArray(FormEngine.loadSchedules(context))
            var activeCount = 0
            var earliestTs: Long? = null
            var earliestLabel = ""

            for (i in 0 until schedules.length()) {
                val s = schedules.getJSONObject(i)
                val id = s.optInt("id", i + 100)
                if (s.optBoolean("enabled", false)) {
                    val nextTs = scheduleSingle(context, s)
                    if (nextTs != null) {
                        activeCount++
                        if (earliestTs == null || nextTs < earliestTs) {
                            earliestTs = nextTs
                            earliestLabel = s.optString("label", "Lịch tự động")
                        }
                    }
                } else {
                    cancelAlarm(context, id)
                }
            }

            val summary = if (earliestTs != null) {
                val fmt = SimpleDateFormat("HH:mm 'ngày' dd/MM/yyyy", Locale.getDefault()).format(Date(earliestTs))
                "$fmt ($earliestLabel)"
            } else {
                ""
            }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_NEXT_RUN_SUMMARY, summary).apply()

            SystemLogger.log(
                context,
                "INFO",
                "AlarmScheduler",
                "Đã đồng bộ lịch chạy ngầm ($activeCount lịch đang bật)",
                if (summary.isNotEmpty()) "Lần chạy kế tiếp: $summary" else "Hiện chưa có lịch nào được bật."
            )
        } catch (e: Exception) {
            SystemLogger.log(context, "ERROR", "AlarmScheduler", "Lỗi đặt lịch AlarmManager", e.stackTraceToString().take(500))
        }
    }

    fun cancelAlarm(context: Context, id: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, FormAlarmReceiver::class.java).apply {
            action = ACTION_RUN_FORM
        }
        val pi = PendingIntent.getBroadcast(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
    }

    fun scheduleSingle(context: Context, schedule: JSONObject): Long? {
        val id = schedule.optInt("id", 100)
        val hour = schedule.optInt("hour", 13)
        val minute = schedule.optInt("minute", 27)
        val startTotalMin = hour * 60 + minute
        val jitterFallback = schedule.optInt("jitterMinutes", 0).coerceIn(0, 1439)
        val endHour = if (schedule.has("endHour")) schedule.optInt("endHour", hour) else ((startTotalMin + jitterFallback) / 60) % 24
        val endMinute = if (schedule.has("endMinute")) schedule.optInt("endMinute", minute) else (startTotalMin + jitterFallback) % 60
        val endTotalMin = endHour * 60 + endMinute
        val windowMin = if (endTotalMin > startTotalMin) (endTotalMin - startTotalMin).coerceIn(0, 1439) else 0
        val label = schedule.optString("label", "Lịch tự động")
        val daysArr = schedule.optJSONArray("daysOfWeek") ?: JSONArray("[1,2,3,4,5]")
        val allowedDays = mutableSetOf<Int>()
        for (i in 0 until daysArr.length()) {
            val d = daysArr.getInt(i)
            val calDay = if (d == 7) Calendar.SUNDAY else d + 1
            allowedDays.add(calDay)
        }
        if (allowedDays.isEmpty()) return null

        val ranToday = hasRunToday(context, id)
        val startOffset = if (ranToday) 1 else 0
        val now = Calendar.getInstance()
        var target: Calendar? = null

        for (offset in startOffset..8) {
            val candidate = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, Random.nextInt(3, 25))
                set(Calendar.MILLISECOND, 0)
            }
            if (windowMin > 0) {
                val randSec = Random.nextInt(0, windowMin * 60 + 1)
                candidate.set(Calendar.SECOND, 0)
                candidate.add(Calendar.SECOND, randSec)
            }
            if (allowedDays.contains(candidate.get(Calendar.DAY_OF_WEEK)) && candidate.timeInMillis > now.timeInMillis + 15000L) {
                target = candidate
                break
            }
        }
        if (target == null) return null

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, FormAlarmReceiver::class.java).apply {
            action = ACTION_RUN_FORM
            putExtra("schedule_id", id)
            putExtra("schedule_label", label)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val showIntent = PendingIntent.getActivity(
            context,
            id + 50000,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val triggerAt = target.timeInMillis
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }

        if (canExact) {
            // Highest-priority Android alarm API: immune to Doze Mode & aggressive OEM power savers
            val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerAt, showIntent)
            am.setAlarmClock(alarmClockInfo, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            SystemLogger.log(
                context,
                "WARNING",
                "AlarmScheduler",
                "Chưa cấp quyền Báo thức chính xác!",
                "Lịch \"$label\" có thể bị trễ do Doze Mode. Hãy cấp quyền Báo thức chính xác trong Cài đặt."
            )
        }
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date(triggerAt))
        SystemLogger.log(context, "SUCCESS", "AlarmScheduler", "Hẹn giờ kế tiếp: $fmt", "Lịch: $label (setAlarmClock=$canExact)")
        return triggerAt
    }
}
