package com.dnt.autoform

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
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
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {
    private val channelName = "com.dnt.autoform/native"
    private val ioExecutor = Executors.newCachedThreadPool()
    private val reqPickGoogleAccount = 202
    private var nativeChannel: MethodChannel? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationInstallIntent(intent)
    }

    private fun handleNotificationInstallIntent(intent: Intent?) {
        val apkPath = intent?.getStringExtra(AppUpdater.EXTRA_INSTALL_UPDATE_APK) ?: ""
        if (apkPath.isNotBlank()) {
            intent?.removeExtra(AppUpdater.EXTRA_INSTALL_UPDATE_APK)
            AppUpdater.installDownloadedApk(this, apkPath)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqPickGoogleAccount && resultCode == Activity.RESULT_OK && data != null) {
            val email = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val loginUrl = if (!email.isNullOrBlank()) {
                val enc = URLEncoder.encode(email, "UTF-8")
                "https://accounts.google.com/ServiceLogin?Email=$enc&continue=https://docs.google.com/forms/"
            } else {
                "https://accounts.google.com/ServiceLogin?continue=https://docs.google.com/forms/"
            }
            startActivity(Intent(this, GoogleLoginActivity::class.java).apply {
                putExtra("start_url", loginUrl)
                if (!email.isNullOrBlank()) putExtra("hint_email", email)
            })
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        ensureResultChannel()
        AppUpdater.schedulePeriodicBackgroundCheck(applicationContext)
        handleNotificationInstallIntent(intent)

        val channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
        nativeChannel = channel
        AppUpdater.progressListener = { phase, downloadedBytes, totalBytes, percent, message ->
            runOnUiThread {
                try {
                    nativeChannel?.invokeMethod(
                        "onUpdateProgress",
                        mapOf(
                            "phase" to phase,
                            "downloadedBytes" to downloadedBytes,
                            "totalBytes" to totalBytes,
                            "percent" to percent,
                            "message" to message
                        )
                    )
                } catch (_: Exception) {
                }
            }
        }

        channel.setMethodCallHandler { call, result ->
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
                    "pickGoogleAccountAndLogin" -> {
                        try {
                            val picker = AccountManager.newChooseAccountIntent(
                                null,
                                null,
                                arrayOf("com.google"),
                                null,
                                null,
                                null,
                                null
                            )
                            startActivityForResult(picker, reqPickGoogleAccount)
                        } catch (_: Exception) {
                            startActivity(Intent(this, GoogleLoginActivity::class.java).apply {
                                putExtra("start_url", "https://accounts.google.com/ServiceLogin?continue=https://docs.google.com/forms/")
                            })
                        }
                        result.success(true)
                    }
                    "getDeviceInfo" -> {
                        result.success(detectOemInfo())
                    }
                    "checkAppUpdate" -> {
                        val curVer = call.argument<String>("currentVersion") ?: "1.0.22"
                        ioExecutor.execute {
                            val res = AppUpdater.checkForUpdate(applicationContext, curVer)
                            runOnUiThread { result.success(res.toString()) }
                        }
                    }
                    "downloadAppUpdate" -> {
                        val downloadUrl = call.argument<String>("downloadUrl") ?: ""
                        val latestVer = call.argument<String>("latestVersion") ?: ""
                        val expectedSize = (call.argument<Number>("expectedSize") ?: 0L).toLong()
                        val expectedSha256 = call.argument<String>("expectedSha256") ?: ""
                        ioExecutor.execute {
                            val res = AppUpdater.downloadUpdate(
                                context = applicationContext,
                                downloadUrl = downloadUrl,
                                latestVersion = latestVer,
                                expectedSize = expectedSize,
                                expectedSha256 = expectedSha256
                            )
                            runOnUiThread { result.success(res.toString()) }
                        }
                    }
                    "verifyApkIntegrity" -> {
                        val apkPath = call.argument<String>("apkPath") ?: ""
                        val expectedSize = (call.argument<Number>("expectedSize") ?: 0L).toLong()
                        val expectedSha256 = call.argument<String>("expectedSha256") ?: ""
                        ioExecutor.execute {
                            val res = AppUpdater.verifyApkIntegrity(
                                context = applicationContext,
                                apkPath = apkPath,
                                expectedSize = expectedSize,
                                expectedSha256 = expectedSha256
                            )
                            runOnUiThread { result.success(res.toString()) }
                        }
                    }
                    "setAutoDownloadUpdate" -> {
                        val enabled = call.argument<Boolean>("enabled") ?: true
                        AppUpdater.setAutoDownloadEnabled(applicationContext, enabled)
                        result.success(true)
                    }
                    "installAppUpdate" -> {
                        val apkPath = call.argument<String>("apkPath") ?: ""
                        val status = AppUpdater.installDownloadedApk(this, apkPath)
                        result.success(status)
                    }
                    "getGoogleLoginStatus" -> {
                        result.success(FormEngine.isGoogleLoggedIn())
                    }
                    "getGoogleAccountInfo" -> {
                        val logged = FormEngine.isGoogleLoggedIn()
                        val email = if (logged) FormEngine.getGoogleEmail(applicationContext) else ""
                        result.success(mapOf("loggedIn" to logged, "email" to email))
                    }
                    "logoutGoogle" -> {
                        FormEngine.clearGoogleSession(applicationContext)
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
                        val group = detectOemGroup()
                        val candidates = when (group) {
                            "xiaomi" -> listOf(
                                Intent().apply {
                                    component = ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                                    putExtra("package_name", packageName)
                                    putExtra("package_label", "Form Timer - DNT")
                                }
                            )
                            "samsung" -> listOf(
                                Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
                                Intent().setComponent(ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.battery.ui.BatteryActivity"))
                            )
                            "oppo" -> listOf(
                                Intent().setComponent(ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")),
                                Intent().setComponent(ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"))
                            )
                            "vivo" -> listOf(
                                Intent().setComponent(ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity")),
                                Intent().setComponent(ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"))
                            )
                            "huawei" -> listOf(
                                Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"))
                            )
                            else -> emptyList()
                        }
                        if (!tryStartAny(candidates)) openAppDetails()
                        result.success(true)
                    }
                    "openAutoStartSettings" -> {
                        val group = detectOemGroup()
                        val candidates = when (group) {
                            "xiaomi" -> listOf(
                                Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                                Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT)
                            )
                            "oppo" -> listOf(
                                Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
                                Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")),
                                Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"))
                            )
                            "vivo" -> listOf(
                                Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
                                Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"))
                            )
                            "huawei" -> listOf(
                                Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
                                Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"))
                            )
                            else -> emptyList()
                        }
                        if (!tryStartAny(candidates)) openAppDetails()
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

    private fun tryStartAny(intents: List<Intent>): Boolean {
        for (it in intents) {
            try {
                startActivity(it)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    private fun detectOemGroup(): String {
        val m = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> "xiaomi"
            m.contains("samsung") -> "samsung"
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> "oppo"
            m.contains("vivo") || m.contains("iqoo") -> "vivo"
            m.contains("huawei") || m.contains("honor") -> "huawei"
            else -> "generic"
        }
    }

    private fun detectOemInfo(): Map<String, Any> {
        val group = detectOemGroup()
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return when (group) {
            "xiaomi" -> mapOf(
                "deviceName" to deviceName,
                "oemGroup" to "xiaomi",
                "oemLabel" to "Xiaomi / HyperOS - MIUI",
                "hasOemBattery" to true,
                "batteryTitle" to "Tiết kiệm pin HyperOS / MIUI",
                "batterySubtitle" to "Chọn 'Không hạn chế' trong quản lý pin Xiaomi",
                "hasOemAutoStart" to true,
                "autoStartTitle" to "Tự khởi chạy (Autostart Xiaomi/Redmi)",
                "autoStartSubtitle" to "Khôi phục lịch ngay khi khởi động lại máy"
            )
            "samsung" -> mapOf(
                "deviceName" to deviceName,
                "oemGroup" to "samsung",
                "oemLabel" to "Samsung One UI",
                "hasOemBattery" to true,
                "batteryTitle" to "Chống ngủ sâu Samsung (Device Care)",
                "batterySubtitle" to "Chọn Pin -> 'Không bị hạn chế' và bỏ khỏi ứng dụng ngủ",
                "hasOemAutoStart" to false,
                "autoStartTitle" to "",
                "autoStartSubtitle" to ""
            )
            "oppo" -> mapOf(
                "deviceName" to deviceName,
                "oemGroup" to "oppo",
                "oemLabel" to "OPPO / Realme / OnePlus (ColorOS)",
                "hasOemBattery" to true,
                "batteryTitle" to "Cho phép hoạt động nền (ColorOS)",
                "batterySubtitle" to "Bật 'Cho phép hoạt động nền' trong mục Pin",
                "hasOemAutoStart" to true,
                "autoStartTitle" to "Tự khởi chạy (ColorOS / Realme UI)",
                "autoStartSubtitle" to "Cho phép app tự khởi chạy lại sau khi bật máy"
            )
            "vivo" -> mapOf(
                "deviceName" to deviceName,
                "oemGroup" to "vivo",
                "oemLabel" to "Vivo / iQOO (OriginOS / FuntouchOS)",
                "hasOemBattery" to true,
                "batteryTitle" to "Tiêu thụ pin nền cao (Vivo)",
                "batterySubtitle" to "Bật cho phép chạy nền không giới hạn",
                "hasOemAutoStart" to true,
                "autoStartTitle" to "Tự khởi động nền (Vivo)",
                "autoStartSubtitle" to "Bật quyền tự khởi chạy cho Form Timer - DNT"
            )
            "huawei" -> mapOf(
                "deviceName" to deviceName,
                "oemGroup" to "huawei",
                "oemLabel" to "Huawei / Honor (EMUI / MagicOS)",
                "hasOemBattery" to true,
                "batteryTitle" to "Khởi chạy ứng dụng (Quản lý thủ công)",
                "batterySubtitle" to "Bật đủ Tự khởi chạy, Khởi chạy phụ và Chạy ngầm",
                "hasOemAutoStart" to false,
                "autoStartTitle" to "",
                "autoStartSubtitle" to ""
            )
            else -> mapOf(
                "deviceName" to deviceName,
                "oemGroup" to "generic",
                "oemLabel" to "Android tiêu chuẩn",
                "hasOemBattery" to false,
                "batteryTitle" to "",
                "batterySubtitle" to "",
                "hasOemAutoStart" to false,
                "autoStartTitle" to "",
                "autoStartSubtitle" to ""
            )
        }
    }

    private fun openAppDetails() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        })
    }
}
