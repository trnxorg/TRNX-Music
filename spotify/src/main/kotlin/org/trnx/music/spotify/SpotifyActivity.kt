package org.trnx.music.spotify

import android.content.*
import android.media.AudioManager
import android.os.Bundle
import android.os.IBinder
import android.view.ViewGroup.LayoutParams
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.trnx.music.handheld.*

/** One local binding for the visible activity. Finishing the activity never destroys a playing service. */
abstract class PlayerActivity : ComponentActivity(), ServiceConnection {
    protected var service by mutableStateOf<SpotifyService?>(null)
    protected abstract val serviceClass: Class<out SpotifyService>
    private var bound = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        bound = bindService(Intent(this, serviceClass), this, BIND_AUTO_CREATE)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        service = (binder as SpotifyService.LocalBinder).service
    }
    override fun onServiceDisconnected(name: ComponentName) { service = null }
    override fun onDestroy() {
        if (bound) unbindService(this)
        super.onDestroy()
    }
}

/** Only authentication gets a visible WebView. Catalog and transport stay in TRNX. */
class SpotifyActivity : ComponentActivity() {
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.webkit.WebView.setWebContentsDebuggingEnabled(false)
        val web = android.webkit.WebView(this)
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE))
            androidx.webkit.WebViewCompat.setProfile(web, "trnx-spotify")
        // With wrap-content WebView can report zero height to pages using percentage heights.
        web.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        var loading by mutableStateOf(true)
        var failed by mutableStateOf(false)
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(v: android.webkit.WebView, r: android.webkit.WebResourceRequest): Boolean {
                if (!r.isForMainFrame) return false
                val host = r.url.host.orEmpty()
                return r.url.scheme != "https" || !(host == "spotify.com" || host.endsWith(".spotify.com") ||
                    host == "accounts.google.com" || host == "appleid.apple.com" || host == "www.facebook.com")
            }
            override fun onPageStarted(v: android.webkit.WebView, url: String, icon: android.graphics.Bitmap?) {
                loading = true
                failed = false
                if (url.startsWith("https://open.spotify.com/") && !isFinishing) {
                    v.stopLoading()
                    val cookies = if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE))
                        androidx.webkit.WebViewCompat.getProfile(v).cookieManager else android.webkit.CookieManager.getInstance()
                    cookies.flush()
                    setResult(RESULT_OK)
                    finish()
                }
            }
            override fun onPageFinished(v: android.webkit.WebView, url: String) {
                loading = false
            }
            override fun onReceivedError(v: android.webkit.WebView, request: android.webkit.WebResourceRequest,
                                         error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) failed = true
            }
            override fun onReceivedHttpError(v: android.webkit.WebView, request: android.webkit.WebResourceRequest,
                                             response: android.webkit.WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 400) failed = true
            }
        }
        val controls = HandheldControls(intent.getStringExtra(CONTROLS)) {}
        val close = { finish() }
        val back = { if (web.canGoBack()) web.goBack() else finish() }
        setContent {
            CompositionLocalProvider(LocalHandheldControls provides controls) {
                MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xff65e79b))) {
                    BackHandler { back() }
                    HandheldBrowserInput(back, close, {}, {}, {})
                    var slow by remember { mutableStateOf(false) }
                    LaunchedEffect(loading, failed) {
                        slow = false
                        if (loading && !failed) {
                            kotlinx.coroutines.delay(10_000)
                            slow = true
                        }
                    }
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.systemBarsPadding()) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (failed) "Не удалось открыть Spotify" else "Вход в Spotify", Modifier.weight(1f))
                                if (failed || slow) TextButton(onClick = { web.loadUrl(LOGIN_URL) }) { Text("Повторить") }
                                TextButton(onClick = close) { Text("Отмена") }
                            }
                            if (loading && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
                            AndroidView(factory = { web }, modifier = Modifier.fillMaxSize(), onRelease = { it.destroy() })
                        }
                    }
                }
            }
        }
        web.loadUrl(LOGIN_URL)
    }

    companion object {
        const val CONTROLS = "bindings"
        private const val LOGIN_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
    }
}

/** Normal Handheld player bindings, without local likes, downloads or quality estimates. */
@Composable
fun SpotifyPlayer(host: SpotifyService, library: () -> Unit, art: @Composable (Modifier) -> Unit = {}) {
    val state = host.now
    val allowed = state.capabilities
    val toggle = { host.command(state.toggle) }
    val prev = { host.command(Transport.PREVIOUS) }
    val next = { host.command(Transport.NEXT) }
    val seek = { ms: Long -> host.command(Transport.SEEK, ms) }
    HandheldLayout(
        isPanelOpen = false, onPanelOpenChange = { if (it) library() }, blocked = false,
        modifier = Modifier.systemBarsPadding(),
        playback = HandheldPlayback(
            track = state.uri.ifBlank { state.title }, position = state.position,
            duration = if (Transport.SEEK in allowed) state.duration else 0,
            playing = state.playing, liked = false, play = toggle, previous = prev, next = next, seek = seek,
            like = null, versions = null, settings = null, queue = null,
        ),
        player = { bounds, _, preview ->
            Column(bounds.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text("Spotify", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (state.cover.isNotBlank()) art(Modifier.weight(1f).padding(10.dp).aspectRatio(1f))
                Spacer(Modifier.height(6.dp))
                Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                Text(state.artist, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (Transport.SEEK in allowed && state.duration > 0) {
                    var drag by remember(state.uri) { mutableStateOf<Float?>(null) }
                    Slider(value = drag ?: (preview ?: state.position).toFloat() / state.duration,
                        onValueChange = { drag = it }, onValueChangeFinished = {
                            drag?.let { seek((it * state.duration).toLong()) }
                            drag = null
                        })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (Transport.PREVIOUS in allowed) TextButton(onClick = prev) { Text("Назад") }
                    if (state.toggle in allowed) Button(onClick = toggle) { Text(if (state.playing) "Пауза" else "Играть") }
                    if (Transport.NEXT in allowed) TextButton(onClick = next) { Text("Дальше") }
                }
                host.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, content = {}
    )
}
