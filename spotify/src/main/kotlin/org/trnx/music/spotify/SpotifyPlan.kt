package org.trnx.music.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.*
import org.json.JSONTokener

/** The currently displayed subscription is separate from Web Playback SDK eligibility. */
enum class SpotifyPlan {
    FREE, PREMIUM, UNKNOWN;

    companion object {
        internal fun parse(heading: String): SpotifyPlan {
            val name = heading.trim().lowercase().replace(Regex("\\s+"), " ")
            return when {
                name in setOf("spotify free", "free spotify account", "gratis spotify-account",
                    "spotify gratis", "бесплатная версия spotify", "spotify бесплатно") -> FREE
                name.matches(Regex("(spotify )?premium( (individual|student|duo|family|mini|standard|platinum))?")) -> PREMIUM
                else -> UNKNOWN
            }
        }

        // Read only the first plan heading. Premium offers in links and footer menus are unrelated.
        private const val HEADING = """
            (() => {
                if (location.origin !== 'https://www.spotify.com' ||
                    !/^\/(?:[a-zA-Z-]+\/)?account\/(?:subscription\/manage|manage-your-plan)\/?$/.test(location.pathname))
                    return null;
                const title = document.querySelector('main [data-encore-id=text]');
                if (!title || title.closest('a,button,nav,footer') || title.childElementCount) return null;
                const value = title.textContent.trim();
                return /^(?:spotify |free spotify |gratis spotify|premium\b|бесплатная версия spotify)/i.test(value)
                    && value.length < 60 ? value : null;
            })()
        """

        @SuppressLint("SetJavaScriptEnabled")
        suspend fun check(context: Context): SpotifyPlan = withContext(Dispatchers.Main.immediate) {
            // An independent page shares only the login profile. Never navigate the playing WebView.
            val page = WebView(context.applicationContext)
            var stopped = false
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
                    WebViewCompat.setProfile(page, "trnx-spotify")
                page.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                page.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        if (!r.isForMainFrame) return false
                        stopped = r.url.scheme != "https" || r.url.host != "www.spotify.com" ||
                            r.url.path?.contains("/account/") != true
                        return stopped
                    }
                    override fun onReceivedError(v: WebView, r: WebResourceRequest, error: WebResourceError) {
                        if (r.isForMainFrame) stopped = true
                    }
                    override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, error: WebResourceResponse) {
                        if (r.isForMainFrame) stopped = true
                    }
                    override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                        stopped = true
                        return true
                    }
                }
                page.loadUrl("https://www.spotify.com/us/account/subscription/manage/")
                withTimeoutOrNull(10_000L) {
                    while (!stopped) {
                        delay(300)
                        if (stopped) break
                        val raw = suspendCancellableCoroutine<String> { continuation ->
                            page.evaluateJavascript(HEADING) {
                                if (continuation.isActive) continuation.resumeWith(Result.success(it ?: "null"))
                            }
                        }
                        val label = JSONTokener(raw).nextValue() as? String ?: continue
                        return@withTimeoutOrNull parse(label)
                    }
                    UNKNOWN
                } ?: UNKNOWN
            } finally {
                page.destroy()
            }
        }
    }
}
