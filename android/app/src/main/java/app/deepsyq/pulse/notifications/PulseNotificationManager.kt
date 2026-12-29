package app.deepsyq.pulse.notifications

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
import app.deepsyq.pulse.MainActivity
import app.deepsyq.pulse.R

object PulseNotificationManager {
    const val CHANNEL_PLAYBACK = "pulse_playback"
    const val CHANNEL_DM = "pulse_dm"
    const val CHANNEL_CHARTS = "pulse_charts"
    const val CHANNEL_REWARDS = "pulse_rewards"

    private const val PREFS_NAME = "pulse_native_prefs"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channels = listOf(
            NotificationChannel(CHANNEL_PLAYBACK, "Now Playing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Background audio playback controls for PULSE Official"
                setShowBadge(false)
            },
            NotificationChannel(CHANNEL_DM, "Direct Messages & Replies", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New direct messages and community replies on PULSE"
            },
            NotificationChannel(CHANNEL_CHARTS, "Charts & 1v1 Battles", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Weekly Top 100 climbs and 1v1 battle alerts"
            },
            NotificationChannel(CHANNEL_REWARDS, "Weekly Winners & Rewards", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Weekly ceremony awards, trophies, and PULSE rewards"
            }
        )
        nm.createNotificationChannels(channels)
    }

    fun isChannelEnabled(context: Context, key: String): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!sp.getBoolean("notif_enabled", true)) return false
        return sp.getBoolean("notif_$key", true)
    }

    fun setPref(context: Context, key: String, value: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(key, value)
            .apply()
    }

    fun getPref(context: Context, key: String, def: Boolean = true): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(key, def)
    }

    fun saveAuthToken(context: Context, token: String, handle: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("auth_token", token)
            .putString("auth_handle", handle)
            .apply()
    }

    fun getAuthToken(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString("auth_token", "") ?: ""
    }

    fun showNotification(
        context: Context,
        channelKey: String,
        title: String,
        body: String,
        targetPath: String,
        notifId: Int = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
    ): Boolean {
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        val channelId = when (channelKey) {
            "dm" -> CHANNEL_DM
            "charts" -> CHANNEL_CHARTS
            else -> CHANNEL_REWARDS
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_TARGET_PATH, targetPath)
        }
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_pulse_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(if (channelKey == "dm") NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .build()

        NotificationManagerCompat.from(context).notify(notifId, notification)
        return true
    }

    fun sendTestNotification(context: Context): Boolean {
        return showNotification(
            context = context,
            channelKey = "rewards",
            title = "PULSE Official (Android Native)",
            body = "Background Media3 playback, protected offline library, and system notifications are ready.",
            targetPath = "/"
        )
    }
}
