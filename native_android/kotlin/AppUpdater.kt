package com.dnt.autoform

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {
    private const val RELEASES_API = "https://api.github.com/repos/ngoctusl/Form-Timer-DNT/releases/latest"
    private const val CHANNEL_UPDATE = "autoform_app_update"
    private const val NOTIF_ID_UPDATE = 9091
    private const val UA = "FormTimerDNT-Android/1.0"

    private fun updatesDir(context: Context): File {
        val dir = File(context.applicationContext.cacheDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun apkFileFor(context: Context, version: String): File {
        val safeVer = version.replace(Regex("[^0-9A-Za-z._-]"), "")
        return File(updatesDir(context), "Form-Timer-DNT-v$safeVer-release.apk")
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        val lParts = latest.removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(lParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val lv = if (i < lParts.size) lParts[i] else 0
            val cv = if (i < cParts.size) cParts[i] else 0
            if (lv > cv) return true
            if (lv < cv) return false
        }
        return false
    }

    fun checkForUpdate(context: Context, currentVersion: String): JSONObject {
        val out = JSONObject()
        out.put("hasUpdate", false)
        out.put("currentVersion", currentVersion)
        out.put("latestVersion", currentVersion)
        out.put("downloaded", false)
        out.put("apkPath", "")
        out.put("downloadUrl", "")
        out.put("releaseNotes", "")
        try {
            val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 15000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
            conn.disconnect()
            if (code != 200 || body.isBlank()) {
                out.put("error", "HTTP $code")
                return out
            }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "").trim()
            val latestVer = tagName.removePrefix("v").removePrefix("V")
            val notes = json.optString("body", "").trim()
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        break
                    }
                }
            }
            val newer = latestVer.isNotEmpty() && apkUrl.isNotEmpty() && isNewerVersion(latestVer, currentVersion)
            val targetFile = if (latestVer.isNotEmpty()) apkFileFor(context, latestVer) else null
            val alreadyDownloaded = newer && targetFile != null && targetFile.exists() && targetFile.length() > 100_000L

            out.put("hasUpdate", newer)
            out.put("latestVersion", if (latestVer.isNotEmpty()) latestVer else currentVersion)
            out.put("downloadUrl", apkUrl)
            out.put("releaseNotes", notes)
            out.put("downloaded", alreadyDownloaded)
            out.put("apkPath", if (alreadyDownloaded) targetFile!!.absolutePath else "")
            return out
        } catch (e: Exception) {
            out.put("error", e.message ?: "Network error")
            return out
        }
    }

    fun downloadUpdateSilent(context: Context, downloadUrl: String, latestVersion: String): JSONObject {
        val out = JSONObject()
        out.put("ok", false)
        out.put("apkPath", "")
        try {
            val dir = updatesDir(context)
            val finalFile = apkFileFor(context, latestVersion)
            if (finalFile.exists() && finalFile.length() > 100_000L) {
                out.put("ok", true)
                out.put("apkPath", finalFile.absolutePath)
                postUpdateReadyNotification(context, latestVersion)
                return out
            }
            val partFile = File(dir, "${finalFile.name}.part")
            if (partFile.exists()) partFile.delete()

            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20000
                readTimeout = 60000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                out.put("error", "HTTP $code")
                return out
            }
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            conn.disconnect()

            if (!partFile.exists() || partFile.length() < 100_000L) {
                partFile.delete()
                out.put("error", "File APK tải xuống không hợp lệ")
                return out
            }
            if (finalFile.exists()) finalFile.delete()
            val renamed = partFile.renameTo(finalFile)
            if (!renamed) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            // Clean up older APKs
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".apk") && f.name != finalFile.name) {
                    f.delete()
                }
            }

            SystemLogger.log(
                context,
                "SUCCESS",
                "AppUpdater",
                "Đã tự động tải bản cập nhật v$latestVersion",
                "Sẵn sàng cài đặt (${finalFile.length() / 1024} KB)."
            )
            postUpdateReadyNotification(context, latestVersion)
            out.put("ok", true)
            out.put("apkPath", finalFile.absolutePath)
            return out
        } catch (e: Exception) {
            SystemLogger.log(context, "WARNING", "AppUpdater", "Tải bản cập nhật thất bại", e.message ?: "")
            out.put("error", e.message ?: "Download failed")
            return out
        }
    }

    private fun postUpdateReadyNotification(context: Context, latestVersion: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_UPDATE,
                    "Cập nhật ứng dụng Form Timer - DNT",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                NOTIF_ID_UPDATE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val msg = "Đã tải xong bản v$latestVersion — Mở ứng dụng và ấn nút Cập nhật để cài đặt ngay."
            val notif = NotificationCompat.Builder(context, CHANNEL_UPDATE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Đã tải xong phiên bản mới v$latestVersion")
                .setContentText(msg)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(NOTIF_ID_UPDATE, notif)
        } catch (_: Exception) {
        }
    }

    fun installDownloadedApk(activity: Activity, apkPath: String): String {
        return try {
            val file = File(apkPath)
            if (!file.exists() || file.length() < 100_000L) {
                return "FILE_NOT_FOUND"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${activity.packageName}")
                }
                activity.startActivity(permIntent)
                return "NEED_INSTALL_PERMISSION"
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(installIntent)
            "LAUNCHED"
        } catch (e: Exception) {
            "ERROR:${e.message}"
        }
    }
}
