package com.dnt.autoform

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

object AppUpdater {
    private const val OWNER = "ngoctusl"
    private const val REPO = "Form-Timer-DNT"
    private const val RELEASES_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    private const val RELEASES_WEB_LATEST = "https://github.com/$OWNER/$REPO/releases/latest"
    private const val CHANNEL_UPDATE = "autoform_app_update"
    private const val CHANNEL_UPDATE_PROGRESS = "autoform_app_update_progress"
    private const val NOTIF_ID_UPDATE = 9091
    private const val NOTIF_ID_PROGRESS = 9092
    private const val REQ_BG_UPDATE_CHECK = 9093
    private const val UA = "FormTimerDNT-Android/1.0"
    private const val MIN_APK_BYTES = 5L * 1024L * 1024L // 5 MB minimum valid Flutter APK
    private const val PREFS_UPDATER = "autoform_updater_prefs"
    private const val KEY_ETAG = "github_release_etag"
    private const val KEY_CACHED_JSON = "github_release_json"
    private const val KEY_LAST_NOTIFIED_VER = "last_notified_version"
    private const val FLUTTER_PREFS = "FlutterSharedPreferences"
    private const val KEY_AUTO_DL_NEW = "flutter.auto_download_update"
    private const val KEY_AUTO_DL_LEGACY = "flutter.ui_auto_download_update"

    const val EXTRA_INSTALL_UPDATE_APK = "extra_install_update_apk"

    private val isDownloading = AtomicBoolean(false)
    private val partLock = Any()

    @Volatile
    var progressListener: ((phase: String, downloadedBytes: Long, totalBytes: Long, percent: Int, message: String) -> Unit)? = null

    fun isDownloadingNow(): Boolean = isDownloading.get()

    fun isAutoDownloadEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(FLUTTER_PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_AUTO_DL_NEW)) {
            return prefs.getBoolean(KEY_AUTO_DL_NEW, true)
        }
        if (prefs.contains(KEY_AUTO_DL_LEGACY)) {
            return prefs.getBoolean(KEY_AUTO_DL_LEGACY, true)
        }
        return true
    }

    fun setAutoDownloadEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(FLUTTER_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_AUTO_DL_NEW, enabled)
            .putBoolean(KEY_AUTO_DL_LEGACY, enabled)
            .apply()
    }

    fun schedulePeriodicBackgroundCheck(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, UpdateCheckReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                context,
                REQ_BG_UPDATE_CHECK,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val intervalMs = 6L * 60L * 60L * 1000L // 6 hours
            val triggerAt = SystemClock.elapsedRealtime() + 15L * 60L * 1000L // first check after 15m
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, intervalMs, pi)
        } catch (_: Exception) {
        }
    }

    private fun updatesDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        // Clean legacy cacheDir/updates to reclaim space
        try {
            val legacy = File(context.applicationContext.cacheDir, "updates")
            if (legacy.exists() && legacy.isDirectory) {
                legacy.listFiles()?.forEach { it.delete() }
            }
        } catch (_: Exception) {
        }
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

    private fun extractSha256(digest: String): String {
        val m = Regex("sha256:([0-9a-fA-F]{64})", RegexOption.IGNORE_CASE).find(digest)
        return m?.groupValues?.get(1)?.lowercase() ?: ""
    }

    private fun isBadTextPrefix(bytes: ByteArray, len: Int): Boolean {
        if (len <= 0) return false
        val sample = String(bytes, 0, minOf(len, 16), Charsets.ISO_8859_1).trimStart().lowercase()
        return sample.startsWith("<!doc") ||
            sample.startsWith("<html") ||
            sample.startsWith("<?xml") ||
            sample.startsWith("{" + '"')
    }

    private fun isZipApkMagic(bytes: ByteArray, len: Int): Boolean {
        return len >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), 65536).use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    fun verifyApkIntegrity(
        context: Context,
        apkPath: String,
        expectedSize: Long = 0L,
        expectedSha256: String = ""
    ): JSONObject {
        val out = JSONObject()
        out.put("valid", false)
        out.put("reason", "")
        try {
            val file = File(apkPath)
            if (!file.exists() || !file.isFile) {
                out.put("reason", "FILE_NOT_FOUND")
                return out
            }
            val actualSize = file.length()
            if (actualSize < MIN_APK_BYTES) {
                out.put("reason", "SIZE_TOO_SMALL:$actualSize")
                return out
            }
            if (expectedSize > 0L && actualSize != expectedSize) {
                out.put("reason", "SIZE_MISMATCH:$actualSize!=$expectedSize")
                return out
            }
            // Check ZIP magic bytes
            val head = ByteArray(16)
            val readHead = FileInputStream(file).use { it.read(head) }
            if (!isZipApkMagic(head, readHead) || isBadTextPrefix(head, readHead)) {
                out.put("reason", "INVALID_MAGIC_BYTES")
                return out
            }
            // Check SHA-256 digest if provided
            val cleanSha = expectedSha256.trim().lowercase()
            if (cleanSha.length == 64) {
                val actualSha = computeFileSha256(file)
                if (actualSha != cleanSha) {
                    out.put("reason", "SHA256_MISMATCH")
                    return out
                }
            }
            // Check ZipFile structure + AndroidManifest.xml
            ZipFile(file).use { zip ->
                val manifestEntry = zip.getEntry("AndroidManifest.xml")
                if (manifestEntry == null) {
                    out.put("reason", "MISSING_ANDROID_MANIFEST")
                    return out
                }
            }
            // Check PackageManager archive parse
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            }
            if (pkgInfo == null) {
                out.put("reason", "PACKAGE_ARCHIVE_INVALID")
                return out
            }
            out.put("valid", true)
            out.put("reason", "OK")
            out.put("size", actualSize)
            return out
        } catch (e: Exception) {
            val errMsg = e.message ?: "unknown"
            out.put("reason", "EXCEPTION:$errMsg")
            return out
        }
    }

    private fun fallbackCheckViaRedirect(context: Context, currentVersion: String): JSONObject? {
        return try {
            val conn = (URL(RELEASES_WEB_LATEST).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 15000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
            }
            val code = conn.responseCode
            val location = conn.getHeaderField("Location") ?: ""
            conn.disconnect()
            if (code !in 300..399 || location.isBlank()) return null

            val m = Regex("/releases/tag/v?([^/?#\\s]+)", RegexOption.IGNORE_CASE).find(location)
                ?: return null
            val latestVer = m.groupValues[1].trim()
            if (latestVer.isEmpty()) return null

            val apkUrl = "https://github.com/$OWNER/$REPO/releases/download/v$latestVer/Form-Timer-DNT-v$latestVer-release.apk"
            var expectedSize = 0L
            try {
                val headConn = openFollowingRedirects(apkUrl, "HEAD", null)
                if (headConn != null) {
                    val hc = headConn.responseCode
                    if (hc in 200..299) {
                        val cl = headConn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                        if (cl > 0L) expectedSize = cl
                    }
                    headConn.disconnect()
                }
            } catch (_: Exception) {
            }

            val newer = isNewerVersion(latestVer, currentVersion)
            val targetFile = apkFileFor(context, latestVer)
            var alreadyDownloaded = false
            if (newer && targetFile.exists()) {
                val check = verifyApkIntegrity(context, targetFile.absolutePath, expectedSize, "")
                if (check.optBoolean("valid", false)) {
                    alreadyDownloaded = true
                } else {
                    targetFile.delete()
                }
            }

            JSONObject().apply {
                put("hasUpdate", newer)
                put("currentVersion", currentVersion)
                put("latestVersion", latestVer)
                put("downloadUrl", apkUrl)
                put("expectedSize", expectedSize)
                put("expectedSha256", "")
                put("releaseNotes", "")
                put("downloaded", alreadyDownloaded)
                put("apkPath", if (alreadyDownloaded) targetFile.absolutePath else "")
                put("usedFallback", true)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun checkForUpdate(context: Context, currentVersion: String): JSONObject {
        val out = JSONObject()
        out.put("hasUpdate", false)
        out.put("currentVersion", currentVersion)
        out.put("latestVersion", currentVersion)
        out.put("downloaded", false)
        out.put("apkPath", "")
        out.put("downloadUrl", "")
        out.put("expectedSize", 0L)
        out.put("expectedSha256", "")
        out.put("releaseNotes", "")
        out.put("usedFallback", false)

        val prefs = context.applicationContext.getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)
        val savedEtag = prefs.getString(KEY_ETAG, "") ?: ""
        val cachedJson = prefs.getString(KEY_CACHED_JSON, "") ?: ""

        try {
            val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 15000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/vnd.github+json")
                if (savedEtag.isNotBlank() && cachedJson.isNotBlank()) {
                    setRequestProperty("If-None-Match", savedEtag)
                }
            }
            val code = conn.responseCode
            val respEtag = conn.getHeaderField("ETag") ?: ""
            val body = if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                cachedJson
            } else {
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
            }
            conn.disconnect()

            if (code == 403 || code == 429) {
                val fb = fallbackCheckViaRedirect(context, currentVersion)
                if (fb != null) return fb
                out.put("error", "HTTP $code (Rate limit)")
                return out
            }

            if (code == HttpURLConnection.HTTP_OK && body.isNotBlank()) {
                prefs.edit()
                    .putString(KEY_ETAG, respEtag)
                    .putString(KEY_CACHED_JSON, body)
                    .apply()
            } else if (code != HttpURLConnection.HTTP_NOT_MODIFIED || body.isBlank()) {
                val fb = fallbackCheckViaRedirect(context, currentVersion)
                if (fb != null) return fb
                out.put("error", "HTTP $code")
                return out
            }

            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "").trim()
            val latestVer = tagName.removePrefix("v").removePrefix("V")
            val notes = json.optString("body", "").trim()

            var bestAsset: JSONObject? = null
            var bestScore = -1
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "").lowercase()
                    if (!name.endsWith(".apk")) continue
                    val score = when {
                        name.contains("arm64") -> 3
                        name.contains("universal") -> 2
                        name.contains("release") -> 1
                        else -> 0
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestAsset = a
                    }
                }
            }

            val apkUrl = bestAsset?.optString("browser_download_url", "") ?: ""
            val expectedSize = bestAsset?.optLong("size", 0L) ?: 0L
            val expectedSha256 = extractSha256(bestAsset?.optString("digest", "") ?: "")

            val newer = latestVer.isNotEmpty() && apkUrl.isNotEmpty() && isNewerVersion(latestVer, currentVersion)
            val targetFile = if (latestVer.isNotEmpty()) apkFileFor(context, latestVer) else null
            var alreadyDownloaded = false
            if (newer && targetFile != null && targetFile.exists()) {
                val check = verifyApkIntegrity(context, targetFile.absolutePath, expectedSize, expectedSha256)
                if (check.optBoolean("valid", false)) {
                    alreadyDownloaded = true
                } else {
                    targetFile.delete()
                }
            }

            out.put("hasUpdate", newer)
            out.put("latestVersion", if (latestVer.isNotEmpty()) latestVer else currentVersion)
            out.put("downloadUrl", apkUrl)
            out.put("expectedSize", expectedSize)
            out.put("expectedSha256", expectedSha256)
            out.put("releaseNotes", notes)
            out.put("downloaded", alreadyDownloaded)
            out.put("apkPath", if (alreadyDownloaded) targetFile!!.absolutePath else "")
            return out
        } catch (e: Exception) {
            val fb = fallbackCheckViaRedirect(context, currentVersion)
            if (fb != null) return fb
            out.put("error", e.message ?: "Network error")
            return out
        }
    }

    private fun openFollowingRedirects(
        startUrl: String,
        method: String,
        rangeHeader: String?
    ): HttpURLConnection? {
        var currentUrl = startUrl
        for (hop in 0 until 8) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 20000
                readTimeout = 45000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
                if (!rangeHeader.isNullOrBlank()) {
                    setRequestProperty("Range", rangeHeader)
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return null
                currentUrl = URL(URL(currentUrl), loc).toString()
                continue
            }
            return conn
        }
        return null
    }

    private fun emitProgress(
        context: Context,
        latestVersion: String,
        phase: String,
        downloadedBytes: Long,
        totalBytes: Long,
        message: String
    ) {
        val percent = if (totalBytes > 0L) {
            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        try {
            progressListener?.invoke(phase, downloadedBytes, totalBytes, percent, message)
        } catch (_: Exception) {
        }
        if (phase == "downloading" || phase == "verifying") {
            postProgressNotification(context, latestVersion, percent, message)
        } else {
            cancelProgressNotification(context)
        }
    }

    fun downloadUpdate(
        context: Context,
        downloadUrl: String,
        latestVersion: String,
        expectedSize: Long = 0L,
        expectedSha256: String = ""
    ): JSONObject {
        val out = JSONObject()
        out.put("ok", false)
        out.put("apkPath", "")
        out.put("busy", false)

        if (!isDownloading.compareAndSet(false, true)) {
            out.put("busy", true)
            out.put("error", "Đang tải bản cập nhật...")
            return out
        }

        val dir = updatesDir(context)
        val finalFile = apkFileFor(context, latestVersion)
        val partFile = File(dir, "${finalFile.name}.part")
        var lastError = "Tải bản cập nhật thất bại"

        try {
            synchronized(partLock) {
                // Re-verify existing final APK first
                if (finalFile.exists()) {
                    val check = verifyApkIntegrity(context, finalFile.absolutePath, expectedSize, expectedSha256)
                    if (check.optBoolean("valid", false)) {
                        emitProgress(context, latestVersion, "ready", finalFile.length(), finalFile.length(), "Đã sẵn sàng cài đặt")
                        postUpdateReadyNotification(context, latestVersion, finalFile.absolutePath)
                        out.put("ok", true)
                        out.put("apkPath", finalFile.absolutePath)
                        return out
                    } else {
                        finalFile.delete()
                    }
                }

                val backoffs = longArrayOf(1500L, 2500L, 3000L)
                for (attempt in 1..3) {
                    var conn: HttpURLConnection? = null
                    try {
                        // Validate existing .part before resuming; purge if suspicious
                        var existing = 0L
                        if (partFile.exists()) {
                            val len = partFile.length()
                            if (len <= 0L || (expectedSize > 0L && len >= expectedSize)) {
                                partFile.delete()
                            } else {
                                val head = ByteArray(16)
                                val r = FileInputStream(partFile).use { it.read(head) }
                                if (!isZipApkMagic(head, r) || isBadTextPrefix(head, r)) {
                                    partFile.delete()
                                } else {
                                    existing = len
                                }
                            }
                        }

                        emitProgress(
                            context,
                            latestVersion,
                            "downloading",
                            existing,
                            expectedSize,
                            if (attempt == 1) "Đang kết nối tải v$latestVersion..." else "Đang thử lại lần $attempt/3..."
                        )

                        var rangeHdr = if (existing > 0L) "bytes=$existing-" else null
                        conn = openFollowingRedirects(downloadUrl, "GET", rangeHdr)
                            ?: throw Exception("Không thể kết nối máy chủ tải xuống")

                        var code = conn.responseCode
                        // Handle HTTP 416 Range Not Satisfiable -> wipe .part and restart from 0
                        if (code == 416) {
                            conn.disconnect()
                            partFile.delete()
                            existing = 0L
                            rangeHdr = null
                            conn = openFollowingRedirects(downloadUrl, "GET", null)
                                ?: throw Exception("Không thể tải lại sau lỗi 416")
                            code = conn.responseCode
                        }

                        if (code == HttpURLConnection.HTTP_OK && existing > 0L) {
                            // Server ignored Range header; restart cleanly from 0
                            partFile.delete()
                            existing = 0L
                        }

                        if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                            throw Exception("HTTP $code")
                        }

                        // Fail-Fast 1 (Header 0%): reject text/* or application/json
                        val contentType = (conn.contentType ?: "").lowercase()
                        if (contentType.startsWith("text/") || contentType.contains("application/json")) {
                            throw Exception("Phản hồi không phải tệp APK ($contentType)")
                        }

                        // Fail-Fast 2 (Header 0%): verify existing + Content-Length == expectedSize
                        val contentLength = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                        if (expectedSize > 0L && contentLength > 0L && (existing + contentLength != expectedSize)) {
                            throw Exception("Dung lượng không khớp (${existing + contentLength} != $expectedSize)")
                        }
                        val totalBytes = when {
                            expectedSize > 0L -> expectedSize
                            contentLength > 0L -> existing + contentLength
                            else -> 0L
                        }

                        // Initialize streaming SHA-256 (pre-hash existing .part if resuming)
                        val md = MessageDigest.getInstance("SHA-256")
                        if (existing > 0L && partFile.exists()) {
                            BufferedInputStream(FileInputStream(partFile), 65536).use { prev ->
                                val pbuf = ByteArray(65536)
                                while (true) {
                                    val pn = prev.read(pbuf)
                                    if (pn <= 0) break
                                    md.update(pbuf, 0, pn)
                                }
                            }
                        }

                        var totalReceived = existing
                        var checkedFirstChunk = existing > 0L
                        val headerProbe = ByteArray(16)
                        var headerProbeLen = 0
                        var lastUiUpdate = 0L

                        conn.inputStream.use { input ->
                            FileOutputStream(partFile, existing > 0L).use { output ->
                                val buf = ByteArray(32768)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break

                                    // Fail-Fast 3 (First chunk < 1s): check ZIP/APK magic PK
                                    if (!checkedFirstChunk) {
                                        val take = minOf(n, headerProbe.size - headerProbeLen)
                                        System.arraycopy(buf, 0, headerProbe, headerProbeLen, take)
                                        headerProbeLen += take
                                        if (headerProbeLen >= 4) {
                                            if (isBadTextPrefix(headerProbe, headerProbeLen) ||
                                                !isZipApkMagic(headerProbe, headerProbeLen)
                                            ) {
                                                throw Exception("Dữ liệu đầu tệp không phải gói APK hợp lệ")
                                            }
                                            checkedFirstChunk = true
                                        }
                                    }

                                    totalReceived += n
                                    // Fail-Fast 4 (In-stream size guard)
                                    if (expectedSize > 0L && totalReceived > expectedSize) {
                                        throw Exception("Dữ liệu tải vượt quá dung lượng chuẩn")
                                    }

                                    md.update(buf, 0, n)
                                    output.write(buf, 0, n)

                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastUiUpdate >= 220L) {
                                        lastUiUpdate = now
                                        emitProgress(
                                            context,
                                            latestVersion,
                                            "downloading",
                                            totalReceived,
                                            totalBytes,
                                            "Đang tải bản cập nhật v$latestVersion..."
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }
                        conn.disconnect()
                        conn = null

                        // Streaming SHA-256 verification
                        emitProgress(
                            context,
                            latestVersion,
                            "verifying",
                            totalReceived,
                            totalBytes,
                            "Đang kiểm tra toàn vẹn APK..."
                        )
                        val cleanSha = expectedSha256.trim().lowercase()
                        if (cleanSha.length == 64) {
                            val streamSha = md.digest().joinToString("") { "%02x".format(it) }
                            if (streamSha != cleanSha) {
                                throw Exception("Mã kiểm tra SHA-256 không khớp")
                            }
                        }

                        // Native final integrity check before atomic rename
                        val integrity = verifyApkIntegrity(context, partFile.absolutePath, expectedSize, cleanSha)
                        if (!integrity.optBoolean("valid", false)) {
                            val reason = integrity.optString("reason")
                            throw Exception("Kiểm tra APK thất bại ($reason)")
                        }

                        // Atomic rename .part -> .apk
                        if (finalFile.exists()) finalFile.delete()
                        val renamed = partFile.renameTo(finalFile)
                        if (!renamed) {
                            partFile.copyTo(finalFile, overwrite = true)
                            partFile.delete()
                        }

                        // Clean up older APKs and stray .part files
                        dir.listFiles()?.forEach { f ->
                            if (f.name != finalFile.name && (f.name.endsWith(".apk") || f.name.endsWith(".part"))) {
                                f.delete()
                            }
                        }

                        SystemLogger.log(
                            context,
                            "SUCCESS",
                            "AppUpdater",
                            "Đã tải & xác thực bản cập nhật v$latestVersion",
                            "Đạt chuẩn SHA-256/ZIP/PackageManager (${finalFile.length() / 1024} KB)."
                        )
                        emitProgress(context, latestVersion, "ready", finalFile.length(), finalFile.length(), "Đã tải xong v$latestVersion")
                        postUpdateReadyNotification(context, latestVersion, finalFile.absolutePath)
                        out.put("ok", true)
                        out.put("apkPath", finalFile.absolutePath)
                        return out
                    } catch (e: Exception) {
                        try { conn?.disconnect() } catch (_: Exception) {}
                        // MANDATORY RULE: Always purge corrupt .part before retry
                        if (partFile.exists()) partFile.delete()
                        lastError = e.message ?: "Download failed"
                        SystemLogger.log(
                            context,
                            "WARNING",
                            "AppUpdater",
                            "Tải bản cập nhật lỗi (lần $attempt/3)",
                            lastError
                        )
                        if (attempt < 3) {
                            try { Thread.sleep(backoffs[attempt - 1]) } catch (_: InterruptedException) {}
                        }
                    }
                }
            }
            emitProgress(context, latestVersion, "error", 0L, expectedSize, lastError)
            out.put("error", lastError)
            return out
        } finally {
            isDownloading.set(false)
            cancelProgressNotification(context)
        }
    }

    private fun postProgressNotification(
        context: Context,
        latestVersion: String,
        percent: Int,
        statusText: String
    ) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_UPDATE_PROGRESS,
                    "Tiến trình tải bản cập nhật",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                NOTIF_ID_PROGRESS,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_UPDATE_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Form Timer - DNT v$latestVersion")
                .setContentText(if (percent in 0..100) "$statusText ($percent%)" else statusText)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
            if (percent in 0..100) {
                builder.setProgress(100, percent, false)
            } else {
                builder.setProgress(0, 0, true)
            }
            nm.notify(NOTIF_ID_PROGRESS, builder.build())
        } catch (_: Exception) {
        }
    }

    private fun cancelProgressNotification(context: Context) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID_PROGRESS)
        } catch (_: Exception) {
        }
    }

    fun postUpdateReadyNotification(context: Context, latestVersion: String, apkPath: String) {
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
            val installOpenIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_INSTALL_UPDATE_APK, apkPath)
            }
            val pi = PendingIntent.getActivity(
                context,
                NOTIF_ID_UPDATE,
                installOpenIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = "Đã tải xong bản cập nhật v$latestVersion"
            val msg = "Đã tải xong bản cập nhật v$latestVersion — Chạm để cài đặt ngay"
            val notif = NotificationCompat.Builder(context, CHANNEL_UPDATE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(msg)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(NOTIF_ID_UPDATE, notif)
            context.applicationContext
                .getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_NOTIFIED_VER, latestVersion)
                .apply()
        } catch (_: Exception) {
        }
    }

    fun getLastNotifiedVersion(context: Context): String {
        return context.applicationContext
            .getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)
            .getString(KEY_LAST_NOTIFIED_VER, "") ?: ""
    }

    fun installDownloadedApk(activity: Activity, apkPath: String): String {
        return try {
            val integrity = verifyApkIntegrity(activity.applicationContext, apkPath)
            if (!integrity.optBoolean("valid", false)) {
                val f = File(apkPath)
                if (f.exists()) f.delete()
                val reason = integrity.optString("reason")
                return "APK_INVALID:$reason"
            }
            val file = File(apkPath)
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
