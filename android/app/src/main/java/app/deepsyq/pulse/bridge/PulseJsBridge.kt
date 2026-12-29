package app.deepsyq.pulse.bridge

import android.content.Context
import android.webkit.JavascriptInterface
import app.deepsyq.pulse.notifications.PulseNotificationManager
import app.deepsyq.pulse.offline.PulseOfflineStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class WebPlaybackSnapshot(
    val id: String = "",
    val title: String = "PULSE Music",
    val artist: String = "PULSE Independent",
    val handle: String = "",
    val coverUrl: String = "",
    val audioUrl: String = "",
    val isPlaying: Boolean = false,
    val currentTimeSec: Double = 0.0,
    val durationSec: Double = 0.0
)

/**
 * Android JavascriptInterface exposed as window._PulseAndroidBridge
 * and wrapped as window.PulseNative matching PULSE v115 contract.
 */
class PulseJsBridge(
    private val context: Context,
    private val scope: CoroutineScope,
    private val offlineStore: PulseOfflineStore,
    private val onPlaybackSync: (WebPlaybackSnapshot) -> Unit,
    private val onOpenOfflineLibrary: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onCacheChanged: () -> Unit
) {
    @JavascriptInterface
    fun syncPlayback(jsonStr: String) {
        try {
            val j = JSONObject(jsonStr)
            val snap = WebPlaybackSnapshot(
                id = j.optString("id", ""),
                title = j.optString("title", "PULSE Music"),
                artist = j.optString("artist", "PULSE Independent"),
                handle = j.optString("handle", ""),
                coverUrl = j.optString("coverUrl", ""),
                audioUrl = j.optString("audioUrl", ""),
                isPlaying = j.optBoolean("isPlaying", false),
                currentTimeSec = j.optDouble("currentTime", 0.0),
                durationSec = j.optDouble("duration", 0.0)
            )
            onPlaybackSync(snap)
        } catch (_: Exception) {}
    }

    @JavascriptInterface
    fun syncAuth(jsonStr: String) {
        try {
            val j = JSONObject(jsonStr)
            PulseNotificationManager.saveAuthToken(
                context,
                j.optString("token", ""),
                j.optString("handle", "")
            )
        } catch (_: Exception) {}
    }

    @JavascriptInterface
    fun cacheTrack(jsonStr: String): Boolean {
        return try {
            val j = JSONObject(jsonStr)
            val id = j.optString("id", "")
            val audioUrl = j.optString("audioUrl", "")
            if (id.isBlank() || !audioUrl.startsWith("http")) return false
            scope.launch(Dispatchers.IO) {
                try {
                    offlineStore.cacheTrack(
                        id = id,
                        title = j.optString("title", "PULSE Track"),
                        artist = j.optString("artist", "PULSE Independent"),
                        handle = j.optString("handle", ""),
                        durationSec = j.optLong("duration", 0L),
                        audioUrl = audioUrl,
                        coverUrl = j.optString("coverUrl", "")
                    )
                    onCacheChanged()
                } catch (_: Exception) {}
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun removeCachedTrack(id: String): Boolean {
        val removed = offlineStore.removeTrack(id)
        onCacheChanged()
        return removed
    }

    @JavascriptInterface
    fun listCachedTracks(): String {
        val arr = JSONArray()
        for (tr in offlineStore.listTracks()) arr.put(tr.toJson())
        return arr.toString()
    }

    @JavascriptInterface
    fun getCacheStats(): String = offlineStore.getStats().toJson().toString()

    @JavascriptInterface
    fun openOfflineLibrary() = onOpenOfflineLibrary()

    @JavascriptInterface
    fun openSettings() = onOpenSettings()

    @JavascriptInterface
    fun testNotification(): Boolean = PulseNotificationManager.sendTestNotification(context)
}
