package org.trnx.music.spotify

import android.annotation.SuppressLint
import android.content.MutableContextWrapper
import android.net.Uri
import android.view.View
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.*
import org.json.JSONObject

/** The site owns sign-in, DRM, queue, ads and restrictions. There is no Java bridge on its pages. */
@SuppressLint("SetJavaScriptEnabled")
class WebPlayer internal constructor(private val service: SpotifyService) : SpotifyPlayback {
    private val catalog = service.assets.open("spotify-catalog.js").bufferedReader().use { it.readText() }
    private val controls = service.assets.open("spotify-controls.js").bufferedReader().use { it.readText() }
    private var released = false
    private var lastUrl: String? = null
    private var polling: Job? = null
    private var idle: Job? = null
    private var generation = 0

    val view = WebView(MutableContextWrapper(service.applicationContext)).apply {
        WebView.setWebContentsDebuggingEnabled(false)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            WebViewCompat.setProfile(this, "trnx-spotify")
        }
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Transport requests originate in native controls, outside Chromium's gesture scope.
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        setBackgroundColor(0xff121212.toInt())
        webChromeClient = ProtectedMediaChrome()
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (!r.isForMainFrame) return false
                val url = r.url
                val host = url.host.orEmpty()
                val permitted = url.scheme == "https" && (host == "spotify.com" || host.endsWith(".spotify.com") ||
                    host == "accounts.google.com" || host == "appleid.apple.com" || host == "www.facebook.com")
                if (!permitted) service.problem = "Ссылка ведёт за пределы веб-плеера. Откройте вход через Spotify."
                return !permitted
            }

            override fun onPageStarted(v: WebView, url: String, icon: android.graphics.Bitmap?) {
                if (released) return
                generation++
                polling?.cancel()
                service.problem = null
                if (service.now.playing) service.report(NowPlaying())
            }

            override fun onPageFinished(v: WebView, url: String) {
                if (released || !playerOrigin(v.url)) return
                val cookies = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
                    WebViewCompat.getProfile(v).cookieManager else CookieManager.getInstance()
                service.scope.launch(Dispatchers.IO) { cookies.flush() }
                v.evaluateJavascript(DRM_PROBE, null)
                poll()
            }

            override fun onReceivedError(v: WebView, r: WebResourceRequest, error: WebResourceError) {
                if (!released && r.isForMainFrame) service.problem = "Веб-плеер недоступен. Проверьте сеть и обновите страницу."
            }

            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, error: WebResourceResponse) {
                if (!released && r.isForMainFrame) service.problem = "Ошибка Spotify " + error.statusCode
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (released) return true
                service.problem = "Веб-плеер закрылся. Откройте его заново."
                service.endSession()
                return true
            }
        }
    }

    private fun playerOrigin(url: String?) = url?.let { Uri.parse(it) }?.let {
        it.scheme == "https" && it.host == "open.spotify.com" && it.port in listOf(-1, 443)
    } == true

    fun search(query: String) {
        val url = SpotifyLinks.forSearch(query)
        // Navigation inside Spotify can change the route without a new WebView load.
        val leftTrack = query.startsWith("spotify:track:") && view.progress == 100 && view.url != url
        if (lastUrl == null || query.isNotBlank() && (lastUrl != url || leftTrack)) {
            lastUrl = url
            view.loadUrl(url)
        }
    }

    // Called under the catalog mutex. The mobile site needs a laid-out viewport to scroll,
    // but Chromium need not invalidate the activity's surface while only audio is playing.
    suspend fun <T> interact(block: suspend () -> T): T {
        idle?.cancel()
        check(!released) { "Откройте Spotify повторно." }
        view.visibility = View.VISIBLE
        try {
            return block()
        } finally {
            if (!released) idle = service.scope.launch {
                delay(1_500)
                view.visibility = View.INVISIBLE
                delay(43_500)
                service.discardUnusedCatalog(this@WebPlayer)
            }
        }
    }

    private suspend fun evaluate(script: String): JSONObject? = suspendCancellableCoroutine { continuation ->
        if (released || !playerOrigin(view.url)) {
            continuation.resumeWith(Result.success(null))
            return@suspendCancellableCoroutine
        }
        val revision = generation
        view.evaluateJavascript(script) { result ->
            if (continuation.isActive) continuation.resumeWith(Result.success(
                if (released || generation != revision) null else runCatching { JSONObject(result) }.getOrNull()
            ))
        }
    }

    suspend fun request(params: JSONObject): JSONObject = withTimeoutOrNull(17_000L) {
        val script = catalog + "(" + params.toString() + ")"
        var emptySince = 0L
        var previous: String? = null
        while (!released) {
            if (view.url?.startsWith("https://accounts.spotify.com/") == true)
                error("Войдите в Spotify в настройках аккаунтов.")
            service.problem?.let { error(it) }
            val result = evaluate(script)
            if (result != null) {
                if (result.optBoolean("offline")) error("Spotify недоступен. Проверьте подключение к интернету.")
                if (result.optBoolean("login")) error("Нужен вход в Spotify в настройках аккаунтов.")
                if (result.optBoolean("selected")) {
                    poll()
                    return@withTimeoutOrNull result
                }
                val count = result.optJSONArray("rows")?.length() ?: 0
                if (count > 0) {
                    val snapshot = result.toString()
                    if (snapshot == previous) return@withTimeoutOrNull result
                    previous = snapshot
                } else {
                    if (result.optBoolean("loggedIn") && params.optString("op") == "account") return@withTimeoutOrNull result
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (emptySince == 0L) emptySince = now
                    if (now - emptySince > 2400) return@withTimeoutOrNull result
                }
            } else {
                emptySince = 0L
                previous = null
            }
            delay(240)
        }
        null
    } ?: error("Spotify не ответил. Проверьте сеть и вход в настройках.")

    fun expandPlayer() {
        if (!released && playerOrigin(view.url)) view.evaluateJavascript("$controls('EXPAND')") {
            if (!released && it == "true") poll()
        }
    }

    private fun poll() {
        polling?.cancel()
        polling = service.scope.launch {
            val script = "Object.assign({}, $controls(null), {drm:window.__trnxDrm})"
            while (isActive && !released && playerOrigin(view.url)) {
                // A navigation or a stalled renderer can swallow the JS callback. Never
                // leave a permanently pending request or accept a stale callback.
                val obj = withTimeoutOrNull(4_000) { evaluate(script) }
                if (obj != null && obj.has("playing")) {
                    service.drm = obj.optString("drm").takeIf { it.isNotBlank() }
                    service.report(obj.toNowPlaying())
                }
                delay(when {
                    view.windowVisibility != View.VISIBLE -> 2_500L
                    service.now.playing -> 1_000L
                    view.isShown -> 700L
                    else -> 3_000L
                })
            }
        }
    }

    override fun command(action: Transport, position: Long) {
        if (released || !playerOrigin(view.url)) return
        val version = generation
        view.evaluateJavascript("$controls('${action.name}', $position)") { ok ->
            if (!released && generation == version) {
                if (ok != "true") service.problem = "Действие недоступно в веб-плеере."
                else {
                    service.problem = null
                    poll()
                }
            }
        }
    }

    override fun release() {
        if (released) return
        released = true
        idle?.cancel()
        polling?.cancel()
        view.detachFromScreen()
        view.destroy()
    }

    companion object {
        /** Logout must also work after the catalog WebView has been reclaimed. */
        suspend fun logout(context: android.content.Context) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                val cookies = androidx.webkit.ProfileStore.getInstance()
                    .getOrCreateProfile("trnx-spotify").cookieManager
                suspendCancellableCoroutine<Unit> { continuation ->
                    cookies.removeAllCookies { continuation.resumeWith(Result.success(Unit)) }
                }
                withContext(Dispatchers.IO) { cookies.flush() }
                return
            }
            // Never clear the global cookie jar on older WebViews.
            val page = WebView(context.applicationContext)
            val result = CompletableDeferred<Boolean>()
            try {
                page.webViewClient = object : WebViewClient() {
                    override fun onReceivedError(v: WebView, r: WebResourceRequest, error: WebResourceError) {
                        if (r.isForMainFrame) result.complete(false)
                    }
                    override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, error: WebResourceResponse) {
                        if (r.isForMainFrame) result.complete(false)
                    }
                    override fun onPageFinished(v: WebView, url: String) {
                        result.complete(url.startsWith("https://accounts.spotify.com/") ||
                            url.startsWith("https://www.spotify.com/") || url.startsWith("https://open.spotify.com/"))
                    }
                    override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                        result.complete(false)
                        return true
                    }
                }
                page.loadUrl("https://accounts.spotify.com/logout")
                check(withTimeoutOrNull(10_000) { result.await() } == true)
            } finally { page.destroy() }
        }

        private const val DRM_PROBE = """
            (() => {
              if (location.origin !== 'https://open.spotify.com') return;
              window.__trnxDrm='Проверка DRM';
              if (!navigator.requestMediaKeySystemAccess) { window.__trnxDrm='Нет EME'; return; }
              navigator.requestMediaKeySystemAccess('com.widevine.alpha', [{
                initDataTypes:['cenc'], audioCapabilities:[{contentType:'audio/mp4; codecs="mp4a.40.2"'}]
              }]).then(() => window.__trnxDrm='Widevine доступен',
                      () => window.__trnxDrm='Widevine недоступен');
            })()
        """
    }
}

class ProtectedMediaChrome(private val origin: String = "https://open.spotify.com") : WebChromeClient() {
    override fun onPermissionRequest(request: PermissionRequest) {
        if (request.origin.toString().trimEnd('/') == origin &&
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in request.resources) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
        } else request.deny()
    }
}
