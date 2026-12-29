package app.deepsyq.pulse.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.deepsyq.pulse.BuildConfig
import app.deepsyq.pulse.offline.PulseOfflineStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Periodic Android WorkManager worker that delivers native system notifications
 * (DMs, Chart Climbs, Weekly Winners) even when PULSE is closed, and verifies
 * cached offline tracks against artist deletion rights.
 */
class PulseSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // 1. Sync creator rights for protected offline cache
        try {
            PulseOfflineStore(applicationContext).syncRightsWithServer(BuildConfig.PULSE_ORIGIN)
        } catch (_: Exception) {}

        // 2. Poll native notifications if signed in & enabled
        val token = PulseNotificationManager.getAuthToken(applicationContext)
        if (token.isBlank() || !PulseNotificationManager.getPref(applicationContext, "notif_enabled", true)) {
            return Result.success()
        }

        val sp = applicationContext.getSharedPreferences("pulse_notif_sync_state", Context.MODE_PRIVATE)
        val lastServerTime = sp.getString("last_server_time", "") ?: ""
        val seenSet = (sp.getStringSet("seen_ids", emptySet()) ?: emptySet()).toMutableSet()

        return try {
            val qs = if (lastServerTime.isNotBlank()) "?since=${URLEncoder.encode(lastServerTime, "UTF-8")}" else ""
            val conn = (URL("${BuildConfig.PULSE_ORIGIN}/api/native/notifications/poll$qs").openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("User-Agent", "PULSE-Android-Native/2.0.0")
            }
            try {
                if (conn.responseCode !in 200..299) return Result.success()
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val items = json.optJSONArray("items") ?: return Result.success()
                val isBootstrap = lastServerTime.isBlank()
                var delivered = 0

                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (id.isBlank() || seenSet.contains(id)) continue
                    seenSet.add(id)
                    val channel = obj.optString("channel", "rewards")
                    if (!isBootstrap && PulseNotificationManager.isChannelEnabled(applicationContext, channel)) {
                        PulseNotificationManager.showNotification(
                            context = applicationContext,
                            channelKey = channel,
                            title = obj.optString("title", "PULSE Official"),
                            body = obj.optString("body", "New update on PULSE"),
                            targetPath = obj.optString("url", "/"),
                            notifId = id.hashCode()
                        )
                        delivered++
                        if (delivered >= 3) break
                    }
                }

                val trimmedSeen = seenSet.toList().takeLast(200).toSet()
                sp.edit()
                    .putString("last_server_time", json.optString("server_time", lastServerTime))
                    .putStringSet("seen_ids", trimmedSeen)
                    .apply()
                Result.success()
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "pulse_native_notification_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<PulseSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
