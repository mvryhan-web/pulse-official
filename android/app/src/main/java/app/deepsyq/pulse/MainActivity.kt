package app.deepsyq.pulse

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import app.deepsyq.pulse.bridge.PulseJsBridge
import app.deepsyq.pulse.bridge.WebPlaybackSnapshot
import app.deepsyq.pulse.notifications.PulseNotificationManager
import app.deepsyq.pulse.offline.OfflineLibraryActivity
import app.deepsyq.pulse.offline.PulseOfflineStore
import app.deepsyq.pulse.player.PulsePlaybackService
import app.deepsyq.pulse.settings.NativeSettingsActivity
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var offlineStore: PulseOfflineStore
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var lastPlayback: WebPlaybackSnapshot = WebPlaybackSnapshot()
    private var handedOffToNativeService = false

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val cb = fileChooserCallback
        fileChooserCallback = null
        if (cb == null) return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data)
        cb.onReceiveValue(uris)
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0A0A0D")
        window.navigationBarColor = Color.parseColor("#0A0A0D")

        setContentView(R.layout.activity_main)
        offlineStore = PulseOfflineStore(this)
        webView = findViewById(R.id.pulseWebView)

        requestNotificationPermissionIfNeeded()
        connectMediaController()
        configureWebView()
        setupBackNavigation()

        val initialAction = intent?.getStringExtra(EXTRA_ACTION)
        if (initialAction == ACTION_OPEN_OFFLINE || !isNetworkAvailable()) {
            openOfflineLibrary()
            return
        }
        if (initialAction == ACTION_OPEN_SETTINGS) {
            startActivity(Intent(this, NativeSettingsActivity::class.java))
        }

        val targetUrl = resolveTargetUrl(intent)
        webView.loadUrl(targetUrl)

        uiScope.launch(Dispatchers.IO) {
            offlineStore.syncRightsWithServer(BuildConfig.PULSE_ORIGIN)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val act = intent.getStringExtra(EXTRA_ACTION)
        if (act == ACTION_OPEN_OFFLINE) {
            openOfflineLibrary()
            return
        }
        if (act == ACTION_OPEN_SETTINGS) {
            startActivity(Intent(this, NativeSettingsActivity::class.java))
            return
        }
        val path = intent.getStringExtra(EXTRA_TARGET_PATH)
        if (!path.isNullOrBlank()) {
            val safe = path.replace("'", "")
            webView.evaluateJavascript("if(window.__PULSE_NATIVE_CMD)window.__PULSE_NATIVE_CMD('navigate','$safe');", null)
        } else if (intent.data != null) {
            webView.loadUrl(intent.data.toString())
        }
    }

    /**
     * Seamless Native Background Player Handoff:
     * When the app moves to background or screen locks while audio is playing,
     * hand playback off to PulsePlaybackService (Media3 ExoPlayer Foreground Service)
     * so audio never stops and lock-screen/headset controls stay active.
     */
    override fun onStop() {
        super.onStop()
        val bgEnabled = PulseNotificationManager.getPref(this, "bg_playback", true)
        val ctrl = mediaController
        val snap = lastPlayback
        if (bgEnabled && ctrl != null && snap.isPlaying && snap.audioUrl.isNotBlank()) {
            val localUri = offlineStore.getAudioUri(snap.id)
            val playUri = localUri ?: Uri.parse(snap.audioUrl)
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(snap.title)
                .setArtist(snap.artist)
            if (snap.coverUrl.startsWith("http")) {
                metadataBuilder.setArtworkUri(Uri.parse(snap.coverUrl))
            }
            val item = MediaItem.Builder()
                .setMediaId(snap.id.ifBlank { snap.audioUrl })
                .setUri(playUri)
                .setMediaMetadata(metadataBuilder.build())
                .build()
            // Pause WebView audio so there is never double playback, then start Media3 service
            webView.evaluateJavascript("if(window.__PULSE_NATIVE_CMD)window.__PULSE_NATIVE_CMD('pause');", null)
            ctrl.setMediaItem(item, (snap.currentTimeSec * 1000.0).toLong().coerceAtLeast(0L))
            ctrl.prepare()
            ctrl.play()
            handedOffToNativeService = true
        }
    }

    override fun onStart() {
        super.onStart()
        if (handedOffToNativeService) {
            val ctrl = mediaController
            if (ctrl != null) {
                val posSec = ctrl.currentPosition / 1000.0
                val wasPlaying = ctrl.isPlaying
                ctrl.pause()
                ctrl.clearMediaItems()
                webView.evaluateJavascript(
                    "if(window.__PULSE_NATIVE_CMD){window.__PULSE_NATIVE_CMD('seek',$posSec);${if (wasPlaying) "window.__PULSE_NATIVE_CMD('play');" else ""}}",
                    null
                )
            }
            handedOffToNativeService = false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.setBackgroundColor(Color.parseColor("#0A0A0D"))
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.allowFileAccess = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.userAgentString = "${s.userAgentString} PULSEAndroidNative/2.0.0"

        // Permanent OS-level fix preventing Android Force-Dark from inverting orange/gold CTA buttons to red
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false)
        }

        val bridge = PulseJsBridge(
            context = applicationContext,
            scope = uiScope,
            offlineStore = offlineStore,
            onPlaybackSync = { snap -> lastPlayback = snap },
            onOpenOfflineLibrary = { runOnUiThread { openOfflineLibrary() } },
            onOpenSettings = { runOnUiThread { startActivity(Intent(this, NativeSettingsActivity::class.java)) } },
            onCacheChanged = {
                runOnUiThread {
                    webView.evaluateJavascript("if(window.__PULSE_NATIVE_ON_CACHE_CHANGE)window.__PULSE_NATIVE_ON_CACHE_CHANGE();", null)
                }
            }
        )
        webView.addJavascriptInterface(bridge, "_PulseAndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                injectPulseNativeShim(view)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectPulseNativeShim(view)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                val host = u.host.orEmpty().lowercase()
                if (host == "pulse.deepsyq.app" || host.endsWith(".google.com") || host.endsWith("stripe.com")) {
                    return false
                }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (_: Exception) {}
                return true
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    openOfflineLibrary()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val i = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "*/*"
                    }
                    filePickerLauncher.launch(i)
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    false
                }
            }
        }
    }

    private fun injectPulseNativeShim(view: WebView?) {
        val js = """
            (function(){
              if (window.PulseNative) return;
              const B = window._PulseAndroidBridge;
              if (!B) return;
              window.PulseNative = {
                platform: 'android',
                version: '2.0.0',
                capabilities: {
                  backgroundPlayer: true,
                  offlineCache: true,
                  nativeNotifications: true,
                  systemTray: false,
                  mediaSession: true
                },
                syncPlayback: (s) => B.syncPlayback(String(s || '{}')),
                syncAuth: (s) => B.syncAuth(String(s || '{}')),
                cacheTrack: (s) => Promise.resolve(B.cacheTrack(String(s || '{}'))),
                removeCachedTrack: (id) => Promise.resolve(B.removeCachedTrack(String(id || ''))),
                listCachedTracks: () => Promise.resolve(JSON.parse(B.listCachedTracks() || '[]')),
                getCacheStats: () => Promise.resolve(JSON.parse(B.getCacheStats() || '{}')),
                openOfflineLibrary: () => B.openOfflineLibrary(),
                openSettings: () => B.openSettings(),
                testNotification: () => Promise.resolve(B.testNotification())
              };
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    private fun connectMediaController() {
        val token = SessionToken(this, ComponentName(this, PulsePlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener(
            {
                try {
                    mediaController = controllerFuture?.get()
                } catch (_: Exception) {}
            },
            ContextCompat.getMainExecutor(this)
        )
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack()
                else finish()
            }
        })
    }

    private fun openOfflineLibrary() {
        startActivity(Intent(this, OfflineLibraryActivity::class.java))
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun resolveTargetUrl(intent: Intent?): String {
        val deepUri = intent?.data?.toString()
        if (!deepUri.isNullOrBlank() && deepUri.startsWith(BuildConfig.PULSE_ORIGIN)) return deepUri
        val path = intent?.getStringExtra(EXTRA_TARGET_PATH)
        if (!path.isNullOrBlank()) {
            return BuildConfig.PULSE_ORIGIN + (if (path.startsWith("/")) path else "/$path")
        }
        return BuildConfig.PULSE_ORIGIN + "/"
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onDestroy() {
        uiScope.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TARGET_PATH = "pulse_target_path"
        const val EXTRA_ACTION = "pulse_action"
        const val ACTION_OPEN_OFFLINE = "open_offline"
        const val ACTION_OPEN_SETTINGS = "open_settings"
    }
}
