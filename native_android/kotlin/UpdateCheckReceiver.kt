package com.dnt.autoform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors

class UpdateCheckReceiver : BroadcastReceiver() {
    companion object {
        private val bgExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        if (!AppUpdater.isAutoDownloadEnabled(appCtx)) return
        if (AppUpdater.isDownloadingNow()) return

        val pending = goAsync()
        bgExecutor.execute {
            try {
                val curVer = try {
                    @Suppress("DEPRECATION")
                    appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName ?: "1.0.22"
                } catch (_: Exception) {
                    "1.0.22"
                }
                val info = AppUpdater.checkForUpdate(appCtx, curVer)
                val hasUpdate = info.optBoolean("hasUpdate", false)
                val latestVer = info.optString("latestVersion", "")
                val downloaded = info.optBoolean("downloaded", false)
                val apkPath = info.optString("apkPath", "")
                val dlUrl = info.optString("downloadUrl", "")
                val expSize = info.optLong("expectedSize", 0L)
                val expSha = info.optString("expectedSha256", "")

                if (!hasUpdate || latestVer.isBlank()) return@execute

                if (downloaded && apkPath.isNotBlank()) {
                    if (AppUpdater.getLastNotifiedVersion(appCtx) != latestVer) {
                        AppUpdater.postUpdateReadyNotification(appCtx, latestVer, apkPath)
                    }
                } else if (dlUrl.isNotBlank() && !AppUpdater.isDownloadingNow()) {
                    AppUpdater.downloadUpdate(
                        context = appCtx,
                        downloadUrl = dlUrl,
                        latestVersion = latestVer,
                        expectedSize = expSize,
                        expectedSha256 = expSha
                    )
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}
