package com.dnt.autoform

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {
    private val channelName = "com.dnt.autoform/native"
    private val ioExecutor = Executors.newCachedThreadPool()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        ensureResultChannel()

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "saveConfig" -> {
                        val json = call.argument<String>("json") ?: "{}"
                        FormEngine.saveConfig(applicationContext, json)
                        result.success(true)
                    }
                    "saveSchedules" -> {
                        val json = call.argument<String>("json") ?: "[]"
                        FormEngine.saveSchedules(applicationContext, json)
                        AlarmScheduler.rescheduleAll(applicationContext)
                        result.success(true)
                    }
                    "getNextRunSummary" -> {
                        result.success(AlarmScheduler.getNextRunSummary(applicationContext))
                    }
                    "saveVoiceSettings" -> {
                        val json = call.argument<String>("json") ?: "{}"
                        VoiceAnnouncer.saveVoiceSettings(applicationContext, json)
                        result.success(true)
                    }
                    "listVietnameseVoices" -> {
                        VoiceAnnouncer.listVietnameseVoices(applicationContext) { voicesJson ->
                            runOnUiThread { result.success(voicesJson) }
                        }
                    }
                    "testVoice" -> {
                        val text = call.argument<String>("text") ?: "Đã điểm danh thành công"
                        val voiceName = call.argument<String>("voiceName") ?: ""
                        val volumePercent = call.argument<Int>("volumePercent") ?: 85
                        val restoreVolume = call.argument<Boolean>("restoreVolume") ?: true
                        val speechRate = (call.argument<Double>("speechRate") ?: 1.0).toFloat()
                        VoiceAnnouncer.speak(
                            context = applicationContext,
                            text = text,
                            voiceName = voiceName,
                            volumePercent = volumePercent,
                            restoreVolume = restoreVolume,
                            speechRate = speechRate
                        )
                        result.success(true)
                    }
                    "parseForm" -> {
                        val url = call.argument<String>("url") ?: ""
                        ioExecutor.execute {
                            try {
                                val parsed = FormEngine.parseFormHtml(applicationContext, url)
                                runOnUiThread { result.success(parsed.toString()) }
                            } catch (e: Exception) {
                                runOnUiThread { result.error("PARSE_ERROR", e.message, null) }
                            }
                        }
                    }
                    "submitNow" -> {
                        val json = call.argument<String>("json") ?: "{}"
                        val label = call.argument<String>("label") ?: "Gửi thủ công"
                        val announce = call.argument<Boolean>("announce") ?: true
                        FormEngine.saveConfig(applicationContext, json)
                        ioExecutor.execute {
                            val res = FormEngine.submitNow(applicationContext, json, label)
                            if (announce) {
                                VoiceAnnouncer.announceResult(applicationContext, res.status == "CONFIRMED")
                            }
                            runOnUiThread { result.success(res.toJson().toString()) }
                        }
                    }
                    "checkForm" -> {
                        val url = call.argument<String>("url") ?: ""
                        ioExecutor.execute {
                            val res = FormEngine.checkFormStatus(applicationContext, url)
                            runOnUiThread { result.success(res.toString()) }
                        }
                    }
                    "getLogs" -> {
                        result.success(FormEngine.loadLogs(applicationContext))
                    }
                    "clearLogs" -> {
                        FormEngine.clearLogs(applicationContext)
                        SystemLogger.log(applicationContext, "INFO", "UI", "Đã xóa nhật ký xác thực", "")
                        result.success(true)
                    }
                    "logSystemEvent" -> {
                        val level = call.argument<String>("level") ?: "INFO"
                        val source = call.argument<String>("source") ?: "UI"
                        val title = call.argument<String>("title") ?: ""
                        val detail = call.argument<String>("detail") ?: ""
                        SystemLogger.log(applicationContext, level, source, title, detail)
                        result.success(true)
                    }
                    "getSystemEvents" -> {
                        result.success(SystemLogger.loadAll(applicationContext))
                    }
                    "clearSystemEvents" -> {
                        SystemLogger.clear(applicationContext)
                        result.success(true)
                    }
                    "openGoogleLogin" -> {
                        val url = call.argument<String>("url")
                            ?: "https://accounts.google.com/ServiceLogin?continue=https://docs.google.com/forms/"
                        val intent = Intent(this, GoogleLoginActivity::class.java).apply {
                            putExtra("start_url", url)
                        }
                        startActivity(intent)
                        result.success(true)
                    }
                    "getGoogleLoginStatus" -> {
                        result.success(FormEngine.isGoogleLoggedIn())
                    }
                    "logoutGoogle" -> {
                        FormEngine.clearGoogleSession()
                        SystemLogger.log(applicationContext, "INFO", "GoogleLogin", "Đã đăng xuất phiên Google", "")
                        result.success(true)
                    }
                    "getPermissionStatus" -> {
                        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                        val exactAlarm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            am.canScheduleExactAlarms()
                        } else true
                        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                        val ignoreBattery = pm.isIgnoringBatteryOptimizations(packageName)
                        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                        } else true
                        result.success(
                            mapOf(
                                "exactAlarm" to exactAlarm,
                                "ignoreBattery" to ignoreBattery,
                                "notifications" to notifGranted
                            )
                        )
                    }
                    "requestNotificationPermission" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            ActivityCompat.requestPermissions(
                                this,
                                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                                101
                            )
                        }
                        result.success(true)
                    }
                    "openLockScreenNotifSettings" -> {
                        ensureResultChannel()
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                                    putExtra(Settings.EXTRA_CHANNEL_ID, FormSubmitService.CHANNEL_RESULT)
                                }
                                startActivity(intent)
                            } else {
                                openAppDetails()
                            }
                        } catch (_: Exception) {
                            openAppDetails()
                        }
                        result.success(true)
                    }
                    "openExactAlarmSettings" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                data = Uri.parse("package:$packageName")
                            })
                        }
                        result.success(true)
                    }
                    "requestIgnoreBattery" -> {
                        try {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                            startActivity(intent)
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                        result.success(true)
                    }
                    "openMiuiBatteryNoRestrict" -> {
                        try {
                            val intent = Intent().apply {
                                component = ComponentName(
                                    "com.miui.powerkeeper",
                                    "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
                                )
                                putExtra("package_name", packageName)
                                putExtra("package_label", "Form Timer - DNT")
                            }
                            startActivity(intent)
                        } catch (_: Exception) {
                            openAppDetails()
                        }
                        result.success(true)
                    }
                    "openAutoStartSettings" -> {
                        val miuiIntents = listOf(
                            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT)
                        )
                        var opened = false
                        for (it in miuiIntents) {
                            try {
                                startActivity(it)
                                opened = true
                                break
                            } catch (_: Exception) {
                            }
                        }
                        if (!opened) openAppDetails()
                        result.success(true)
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun ensureResultChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                FormSubmitService.CHANNEL_RESULT,
                "Kết quả xác thực Google Form (Màn hình khóa)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                enableVibration(true)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun openAppDetails() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        })
    }
}
