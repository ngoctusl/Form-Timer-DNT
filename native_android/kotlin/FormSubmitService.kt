package com.dnt.autoform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FormSubmitService : Service() {
    private val executor = Executors.newSingleThreadExecutor()

    companion object {
        const val CHANNEL_PROGRESS = "autoform_progress"
        const val CHANNEL_RESULT = "autoform_result"
        private const val NOTIF_PROGRESS_ID = 9001
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        val label = intent?.getStringExtra("schedule_label") ?: "Lịch tự động"

        val progressNotif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Form Timer - DNT đang gửi biểu mẫu...")
            .setContentText("Đang kết nối Google Forms ($label)")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_PROGRESS_ID,
                progressNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIF_PROGRESS_ID, progressNotif)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoFormDNT::SubmitLock")
        wakeLock.acquire(3 * 60 * 1000L)

        executor.execute {
            try {
                val cfg = FormEngine.loadConfig(applicationContext)
                if (cfg.isNullOrBlank()) {
                    SystemLogger.log(applicationContext, "WARNING", "BackgroundService", "Chưa có cấu hình biểu mẫu", "Không thể chạy lịch $label")
                    postResultNotification(
                        false,
                        "Chưa cấu hình biểu mẫu",
                        "Mở Form Timer - DNT để lưu cấu hình biểu mẫu trước."
                    )
                } else {
                    var result = FormEngine.submitNow(applicationContext, cfg, label)
                    val retryDelays = listOf(20_000L, 40_000L)
                    var attempt = 1
                    for (delayMs in retryDelays) {
                        if (result.status != "NETWORK_ERROR") break
                        attempt++
                        SystemLogger.log(
                            applicationContext,
                            "WARNING",
                            "BackgroundService",
                            "Lỗi mạng, thử lại lần #$attempt sau ${delayMs / 1000}s",
                            label
                        )
                        Thread.sleep(delayMs)
                        result = FormEngine.submitNow(applicationContext, cfg, "$label (Thử lại #$attempt)")
                    }
                    val ok = result.status == "CONFIRMED"
                    val title = if (ok) {
                        "Đã gửi Google Form thành công ✓"
                    } else {
                        "Gửi Google Form thất bại (${result.status})"
                    }
                    postResultNotification(ok, title, "${result.timestamp} — ${result.serverMessage}")

                    val latch = CountDownLatch(1)
                    VoiceAnnouncer.announceResult(applicationContext, ok) {
                        latch.countDown()
                    }
                    latch.await(20, TimeUnit.SECONDS)
                }
            } catch (e: Exception) {
                SystemLogger.log(applicationContext, "ERROR", "BackgroundService", "Lỗi nghiêm trọng trong dịch vụ chạy ngầm", e.stackTraceToString().take(600))
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val chProg = NotificationChannel(
                CHANNEL_PROGRESS,
                "Tiến trình gửi Form",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val chRes = NotificationChannel(
                CHANNEL_RESULT,
                "Kết quả xác thực Google Form (Màn hình khóa)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                enableVibration(true)
            }
            nm.createNotificationChannel(chProg)
            nm.createNotificationChannel(chRes)
        }
    }

    private fun postResultNotification(success: Boolean, title: String, message: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(if (success) android.R.drawable.checkbox_on_background else android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        nm.notify((System.currentTimeMillis() % 100000).toInt(), notif)
    }
}
