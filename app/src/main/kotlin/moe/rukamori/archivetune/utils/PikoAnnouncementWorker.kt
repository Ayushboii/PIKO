/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.utils

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import org.json.JSONObject

class PikoAnnouncementWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val connection = (URL(AnnouncementUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Cache-Control", "no-cache")
            }
            val responseCode = connection.responseCode
            if (responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
                saveAnnouncementId(EmptyAnnouncementId)
                connection.disconnect()
                return Result.success()
            }
            if (responseCode !in 200..299) {
                connection.disconnect()
                return Result.retry()
            }

            val payload = connection.inputStream.bufferedReader().use { it.readText() }
            connection.disconnect()

            val announcement = JSONObject(payload)
            val id = announcement.optString("id").trim().ifBlank { EmptyAnnouncementId }
            val previousId = applicationContext.dataStore.data
                .map { preferences -> preferences[LastAnnouncementIdKey].orEmpty() }
                .first()

            if (previousId.isBlank()) {
                saveAnnouncementId(id)
                return Result.success()
            }

            if (id != previousId) {
                val title = announcement.optString("title").trim()
                val body = announcement.optString("body").trim()
                if (id != EmptyAnnouncementId && title.isNotBlank() && body.isNotBlank()) {
                    showAnnouncement(title, body)
                }
                saveAnnouncementId(id)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private suspend fun saveAnnouncementId(id: String) {
        applicationContext.dataStore.edit { preferences ->
            preferences[LastAnnouncementIdKey] = id
        }
    }

    private fun showAnnouncement(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(ChannelId) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    ChannelId,
                    applicationContext.getString(R.string.piko_announcement_channel),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = applicationContext.getString(R.string.piko_announcement_channel_desc)
                },
            )
        }

        val openAppIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            applicationContext,
            NotificationId,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, ChannelId)
            .setSmallIcon(R.drawable.small_icon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppPendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(applicationContext).notify(NotificationId, notification)
        } catch (_: SecurityException) {
            // Notification permission may be revoked between the permission check and post.
        }
    }

    companion object {
        private const val AnnouncementUrl =
            "https://raw.githubusercontent.com/AyushBoii/PIKO/main/admin-data/announcement.json"
        private const val WorkName = "piko_announcement_poll"
        private const val InitialWorkName = "piko_announcement_initial_poll"
        private const val ChannelId = "piko_announcements"
        private const val NotificationId = 731204
        private const val EmptyAnnouncementId = "__none__"
        private val LastAnnouncementIdKey = stringPreferencesKey("piko_last_announcement_id")

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                InitialWorkName,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PikoAnnouncementWorker>()
                    .setConstraints(constraints)
                    .build(),
            )
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WorkName,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PikoAnnouncementWorker>(6, TimeUnit.HOURS, 30, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build(),
            )
        }
    }
}
