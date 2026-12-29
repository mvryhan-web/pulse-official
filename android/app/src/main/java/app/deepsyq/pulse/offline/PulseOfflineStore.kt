package app.deepsyq.pulse.offline

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class CachedTrack(
    val id: String,
    val title: String,
    val artist: String,
    val handle: String,
    val durationSec: Long,
    val audioFileName: String,
    val coverFileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val savedAt: Long,
    val lastPlayedAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("handle", handle)
        put("duration", durationSec)
        put("sizeBytes", sizeBytes)
        put("sha256", sha256)
        put("savedAt", savedAt)
        put("lastPlayedAt", lastPlayedAt)
    }
}

data class CacheStats(
    val count: Int,
    val usedBytes: Long,
    val maxBytes: Long
) {
    val usedMB: Double get() = Math.round((usedBytes.toDouble() / (1024.0 * 1024.0)) * 100.0) / 100.0
    val maxMB: Int get() = (maxBytes / (1024L * 1024L)).toInt()
    fun toJson(): JSONObject = JSONObject().apply {
        put("count", count)
        put("usedBytes", usedBytes)
        put("maxBytes", maxBytes)
        put("usedMB", usedMB)
        put("maxMB", maxMB)
    }
}

/**
 * Private protected offline track storage inside app sandbox (context.filesDir).
 * Never exposes raw MP3 files to Downloads/Music/MediaStore and sync-prunes
 * deleted artist tracks against /api/offline/verify to honor v114 Creator Rights.
 */
class PulseOfflineStore(
    context: Context,
    private val maxBytes: Long = 500L * 1024L * 1024L
) {
    private val baseDir = File(context.filesDir, "pulse_offline_cache").apply { mkdirs() }
    private val audioDir = File(baseDir, "audio").apply { mkdirs() }
    private val coverDir = File(baseDir, "covers").apply { mkdirs() }
    private val dbHelper = OfflineDbHelper(context.applicationContext)

    init {
        // Prevent Android MediaStore from scanning private offline cache
        val noMedia = File(baseDir, ".nomedia")
        if (!noMedia.exists()) {
            try { noMedia.createNewFile() } catch (_: Exception) {}
        }
    }

    private fun safeKey(trackId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun getAudioFile(track: CachedTrack): File = File(audioDir, track.audioFileName)
    fun getCoverFile(track: CachedTrack): File? =
        if (track.coverFileName.isNotBlank()) File(coverDir, track.coverFileName).takeIf { it.exists() } else null

    fun getAudioUri(trackId: String): Uri? {
        val tr = getTrack(trackId) ?: return null
        val f = getAudioFile(tr)
        return if (f.exists()) Uri.fromFile(f) else null
    }

    fun listTracks(): List<CachedTrack> {
        val result = mutableListOf<CachedTrack>()
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT id, title, artist, handle, duration_sec, audio_file, cover_file, size_bytes, sha256, saved_at, last_played_at FROM offline_tracks ORDER BY saved_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val tr = CachedTrack(
                    id = c.getString(0),
                    title = c.getString(1),
                    artist = c.getString(2),
                    handle = c.getString(3),
                    durationSec = c.getLong(4),
                    audioFileName = c.getString(5),
                    coverFileName = c.getString(6),
                    sizeBytes = c.getLong(7),
                    sha256 = c.getString(8),
                    savedAt = c.getLong(9),
                    lastPlayedAt = c.getLong(10)
                )
                if (getAudioFile(tr).exists()) result.add(tr)
            }
        }
        return result
    }

    fun getTrack(trackId: String): CachedTrack? {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT id, title, artist, handle, duration_sec, audio_file, cover_file, size_bytes, sha256, saved_at, last_played_at FROM offline_tracks WHERE id = ? LIMIT 1",
            arrayOf(trackId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val tr = CachedTrack(
                id = c.getString(0),
                title = c.getString(1),
                artist = c.getString(2),
                handle = c.getString(3),
                durationSec = c.getLong(4),
                audioFileName = c.getString(5),
                coverFileName = c.getString(6),
                sizeBytes = c.getLong(7),
                sha256 = c.getString(8),
                savedAt = c.getLong(9),
                lastPlayedAt = c.getLong(10)
            )
            return if (getAudioFile(tr).exists()) tr else null
        }
    }

    fun getStats(): CacheStats {
        val list = listTracks()
        val used = list.sumOf { it.sizeBytes }
        return CacheStats(count = list.size, usedBytes = used, maxBytes = maxBytes)
    }

    fun cacheTrack(
        id: String,
        title: String,
        artist: String,
        handle: String,
        durationSec: Long,
        audioUrl: String,
        coverUrl: String?
    ): CachedTrack {
        require(id.isNotBlank() && audioUrl.startsWith("http")) { "Invalid track metadata" }
        val key = safeKey(id)
        val audioFileName = "$key.pcache"
        val targetAudio = File(audioDir, audioFileName)
        val tmpAudio = File(audioDir, "$audioFileName.part")

        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        val conn = (URL(audioUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "PULSE-Android-Native/2.0.0")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Audio download HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { input ->
                FileOutputStream(tmpAudio).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        totalBytes += n
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        if (totalBytes < 1024L) {
            tmpAudio.delete()
            throw IllegalStateException("Downloaded audio too small")
        }
        if (targetAudio.exists()) targetAudio.delete()
        tmpAudio.renameTo(targetAudio)

        var coverFileName = ""
        if (!coverUrl.isNullOrBlank() && coverUrl.startsWith("http")) {
            try {
                val cConn = (URL(coverUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 15000
                    setRequestProperty("User-Agent", "PULSE-Android-Native/2.0.0")
                }
                try {
                    if (cConn.responseCode in 200..299) {
                        val covFile = File(coverDir, "$key.pimg")
                        cConn.inputStream.use { inp ->
                            FileOutputStream(covFile).use { out -> inp.copyTo(out) }
                        }
                        if (covFile.length() > 100L) {
                            coverFileName = covFile.name
                            totalBytes += covFile.length()
                        } else {
                            covFile.delete()
                        }
                    }
                } finally {
                    cConn.disconnect()
                }
            } catch (_: Exception) {}
        }

        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("id", id)
            put("title", title.ifBlank { "PULSE Track" }.take(140))
            put("artist", artist.ifBlank { "PULSE Independent" }.take(120))
            put("handle", handle.take(80))
            put("duration_sec", durationSec)
            put("audio_file", audioFileName)
            put("cover_file", coverFileName)
            put("size_bytes", totalBytes)
            put("sha256", sha)
            put("saved_at", now)
            put("last_played_at", now)
        }
        dbHelper.writableDatabase.insertWithOnConflict("offline_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        enforceQuota()
        return getTrack(id)!!
    }

    fun markPlayed(trackId: String) {
        val cv = ContentValues().apply { put("last_played_at", System.currentTimeMillis()) }
        dbHelper.writableDatabase.update("offline_tracks", cv, "id = ?", arrayOf(trackId))
    }

    fun removeTrack(trackId: String): Boolean {
        val tr = getTrack(trackId)
        if (tr != null) {
            getAudioFile(tr).delete()
            getCoverFile(tr)?.delete()
        }
        val rows = dbHelper.writableDatabase.delete("offline_tracks", "id = ?", arrayOf(trackId))
        return rows > 0
    }

    fun clearAll() {
        for (tr in listTracks()) {
            getAudioFile(tr).delete()
            getCoverFile(tr)?.delete()
        }
        dbHelper.writableDatabase.delete("offline_tracks", null, null)
    }

    private fun enforceQuota() {
        var stats = getStats()
        if (stats.usedBytes <= maxBytes) return
        val oldest = listTracks().sortedBy { it.lastPlayedAt }
        for (tr in oldest) {
            if (stats.usedBytes <= maxBytes) break
            removeTrack(tr.id)
            stats = getStats()
        }
    }

    fun syncRightsWithServer(origin: String = "https://pulse.deepsyq.app"): Pair<Int, Int> {
        val list = listTracks()
        if (list.isEmpty()) return 0 to 0
        return try {
            val payload = JSONObject().apply {
                put("ids", JSONArray(list.map { it.id }))
            }.toString()
            val conn = (URL("$origin/api/offline/verify").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "PULSE-Android-Native/2.0.0")
            }
            try {
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) return 0 to 0
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val revoked = json.optJSONArray("revoked_ids") ?: return list.size to 0
                var pruned = 0
                for (i in 0 until revoked.length()) {
                    if (removeTrack(revoked.optString(i))) pruned++
                }
                list.size to pruned
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            0 to 0
        }
    }

    private class OfflineDbHelper(context: Context) : SQLiteOpenHelper(context, "pulse_offline_v1.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS offline_tracks (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    handle TEXT NOT NULL,
                    duration_sec INTEGER NOT NULL DEFAULT 0,
                    audio_file TEXT NOT NULL,
                    cover_file TEXT NOT NULL DEFAULT '',
                    size_bytes INTEGER NOT NULL DEFAULT 0,
                    sha256 TEXT NOT NULL DEFAULT '',
                    saved_at INTEGER NOT NULL DEFAULT 0,
                    last_played_at INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
