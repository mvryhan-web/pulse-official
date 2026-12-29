package app.deepsyq.pulse.offline

import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.deepsyq.pulse.MainActivity
import app.deepsyq.pulse.R
import app.deepsyq.pulse.player.PulsePlaybackService
import app.deepsyq.pulse.settings.NativeSettingsActivity
import com.google.common.util.concurrent.ListenableFuture

/**
 * Full native Android Offline Library screen.
 * Launches automatically in Airplane Mode or on demand, playing protected
 * locally cached tracks via Media3 PulsePlaybackService (background + lock screen).
 */
class OfflineLibraryActivity : AppCompatActivity() {

    private lateinit var store: PulseOfflineStore
    private lateinit var tvStorageTitle: TextView
    private lateinit var tvStorageSub: TextView
    private lateinit var storageProgress: ProgressBar
    private lateinit var tvEmpty: TextView
    private lateinit var rvTracks: RecyclerView
    private lateinit var tvNowTitle: TextView
    private lateinit var tvNowArtist: TextView
    private lateinit var btnPlayPause: ImageButton

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var tracks: List<CachedTrack> = emptyList()
    private var activeIndex: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0A0A0D")
        window.navigationBarColor = Color.parseColor("#0A0A0D")
        setContentView(R.layout.activity_offline_library)

        store = PulseOfflineStore(this)
        tvStorageTitle = findViewById(R.id.tvStorageTitle)
        tvStorageSub = findViewById(R.id.tvStorageSub)
        storageProgress = findViewById(R.id.storageProgress)
        tvEmpty = findViewById(R.id.tvEmptyOffline)
        rvTracks = findViewById(R.id.rvOfflineTracks)
        tvNowTitle = findViewById(R.id.tvNowTitle)
        tvNowArtist = findViewById(R.id.tvNowArtist)
        btnPlayPause = findViewById(R.id.btnOfflinePlayPause)

        rvTracks.layoutManager = LinearLayoutManager(this)

        findViewById<Button>(R.id.btnOpenOnline).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
            finish()
        }
        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            startActivity(Intent(this, NativeSettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btnClearCache).setOnClickListener {
            mediaController?.stop()
            mediaController?.clearMediaItems()
            store.clearAll()
            activeIndex = -1
            refreshUi()
        }
        btnPlayPause.setOnClickListener {
            val c = mediaController ?: return@setOnClickListener
            if (c.mediaItemCount == 0 && tracks.isNotEmpty()) {
                playTrackAt(0)
            } else if (c.isPlaying) {
                c.pause()
            } else {
                c.play()
            }
            syncPlayIcon()
        }
        findViewById<ImageButton>(R.id.btnOfflinePrev).setOnClickListener {
            if (tracks.isNotEmpty()) playTrackAt((activeIndex - 1 + tracks.size) % tracks.size)
        }
        findViewById<ImageButton>(R.id.btnOfflineNext).setOnClickListener {
            if (tracks.isNotEmpty()) playTrackAt((activeIndex + 1) % tracks.size)
        }

        connectController()
        refreshUi()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PulsePlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener(
            {
                try {
                    val ctrl = controllerFuture?.get()
                    mediaController = ctrl
                    ctrl?.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            syncPlayIcon()
                        }

                        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                            val id = mediaItem?.mediaId ?: return
                            val idx = tracks.indexOfFirst { it.id == id }
                            if (idx >= 0) {
                                activeIndex = idx
                                tvNowTitle.text = tracks[idx].title
                                tvNowArtist.text = tracks[idx].artist
                            }
                        }
                    })
                    syncPlayIcon()
                } catch (_: Exception) {}
            },
            ContextCompat.getMainExecutor(this)
        )
    }

    private fun playTrackAt(index: Int) {
        val ctrl = mediaController ?: return
        if (tracks.isEmpty()) return
        val safeIdx = index.coerceIn(0, tracks.lastIndex)
        activeIndex = safeIdx
        val mediaItems = tracks.map { tr ->
            val covFile = store.getCoverFile(tr)
            val meta = MediaMetadata.Builder()
                .setTitle(tr.title)
                .setArtist(tr.artist)
                .apply { if (covFile != null) setArtworkUri(Uri.fromFile(covFile)) }
                .build()
            MediaItem.Builder()
                .setMediaId(tr.id)
                .setUri(Uri.fromFile(store.getAudioFile(tr)))
                .setMediaMetadata(meta)
                .build()
        }
        ctrl.setMediaItems(mediaItems, safeIdx, 0L)
        ctrl.prepare()
        ctrl.play()
        store.markPlayed(tracks[safeIdx].id)
        tvNowTitle.text = tracks[safeIdx].title
        tvNowArtist.text = tracks[safeIdx].artist
        syncPlayIcon()
    }

    private fun syncPlayIcon() {
        val playing = mediaController?.isPlaying == true
        btnPlayPause.setImageResource(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
    }

    private fun refreshUi() {
        tracks = store.listTracks()
        val stats = store.getStats()
        tvStorageTitle.text = "${stats.count} tracks saved offline"
        tvStorageSub.text = "${stats.usedMB} MB used of ${stats.maxMB} MB private app cache"
        storageProgress.progress = ((stats.usedBytes.toDouble() / stats.maxBytes.coerceAtLeast(1L)) * 100.0).toInt().coerceIn(0, 100)
        tvEmpty.visibility = if (tracks.isEmpty()) View.VISIBLE else View.GONE
        rvTracks.visibility = if (tracks.isEmpty()) View.GONE else View.VISIBLE
        rvTracks.adapter = OfflineTrackAdapter(tracks, store, onClick = { idx -> playTrackAt(idx) }, onDelete = { tr ->
            store.removeTrack(tr.id)
            refreshUi()
        })
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    private class OfflineTrackAdapter(
        private val items: List<CachedTrack>,
        private val store: PulseOfflineStore,
        private val onClick: (Int) -> Unit,
        private val onDelete: (CachedTrack) -> Unit
    ) : RecyclerView.Adapter<OfflineTrackAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.ivTrackCover)
            val title: TextView = v.findViewById(R.id.tvTrackTitle)
            val artist: TextView = v.findViewById(R.id.tvTrackArtist)
            val size: TextView = v.findViewById(R.id.tvTrackSize)
            val del: ImageButton = v.findViewById(R.id.btnDeleteTrack)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_offline_track, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tr = items[position]
            holder.title.text = tr.title
            holder.artist.text = if (tr.handle.isNotBlank()) "${tr.artist} · @${tr.handle}" else tr.artist
            holder.size.text = String.format("%.1f MB", tr.sizeBytes / 1048576.0)
            val cov = store.getCoverFile(tr)
            if (cov != null) {
                val bmp = BitmapFactory.decodeFile(cov.absolutePath)
                if (bmp != null) holder.cover.setImageBitmap(bmp) else holder.cover.setImageResource(R.mipmap.ic_launcher)
            } else {
                holder.cover.setImageResource(R.mipmap.ic_launcher)
            }
            holder.itemView.setOnClickListener { onClick(position) }
            holder.del.setOnClickListener { onDelete(tr) }
        }
    }
}
