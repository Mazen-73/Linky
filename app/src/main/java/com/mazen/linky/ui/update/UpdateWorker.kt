package com.mazen.linky

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class UpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    companion object {
        private const val CHANNEL_ID = "update_notifications"
        private const val NOTIFICATION_ID = 2002
        private const val VERSION_URL =
            "https://raw.githubusercontent.com/Mazen-73/Linky/refs/heads/main/version.txt"
    }

    override fun doWork(): Result {
        val currentVersion = readInstalledVersionName()

        return try {
            val client = OkHttpClient()
            val request = Request.Builder().url(VERSION_URL).build()
            val latestVersion = client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string()?.trim().orEmpty() else ""
            }

            if (latestVersion.isNotEmpty() && compareVersions(latestVersion, currentVersion) > 0) {
                val prefs = applicationContext.getSharedPreferences("Prefs", Context.MODE_PRIVATE)
                prefs.edit().putString("latest_available_ver", latestVersion).apply()
                if (prefs.getString("notified_ver", "") != latestVersion) {
                    showUpdateNotification(latestVersion)
                    prefs.edit().putString("notified_ver", latestVersion).apply()
                }
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun readInstalledVersionName(): String {
        return try {
            val pkg = applicationContext.packageName
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applicationContext.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                applicationContext.packageManager.getPackageInfo(pkg, 0)
            }
            info.versionName ?: applicationContext.getString(R.string.version)
        } catch (_: Exception) {
            applicationContext.getString(R.string.version)
        }
    }

    private fun text(name: String, fallback: String, vararg args: Any): String {
        val id = applicationContext.resources.getIdentifier(name, "string", applicationContext.packageName)
        return if (id != 0) applicationContext.getString(id, *args) else fallback
    }

    private fun smallIcon(): Int {
        val id = applicationContext.resources
            .getIdentifier("ic_notification", "drawable", applicationContext.packageName)
        return if (id != 0) id else android.R.drawable.stat_sys_download_done
    }

    private fun showUpdateNotification(version: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                text("update_channel_name", "App updates"),
                NotificationManager.IMPORTANCE_HIGH
            )
            manager.createNotificationChannel(channel)
        }

        val intent = Intent(applicationContext, CheckUpdateActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }

        val pendingIntent = PendingIntent.getActivity(
            applicationContext, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(smallIcon())
            .setColor(ContextCompat.getColor(applicationContext, R.color.primary))
            .setContentTitle(text("notification_title", "Update available"))
            .setContentText(text("notification_message", "Version $version is ready to download", version))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    fun compareVersions(v1: String, v2: String): Int {
        val parts1 = v1.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val parts2 = v2.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(parts1.size, parts2.size)
        for (i in 0 until maxLen) {
            val p1 = parts1.getOrElse(i) { 0 }
            val p2 = parts2.getOrElse(i) { 0 }
            if (p1 != p2) return p1.compareTo(p2)
        }
        return 0
    }
}

/** Call once from LinkyApplication.onCreate():  UpdateScheduler.schedule(this) */
object UpdateScheduler {
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "linky_update_check",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
