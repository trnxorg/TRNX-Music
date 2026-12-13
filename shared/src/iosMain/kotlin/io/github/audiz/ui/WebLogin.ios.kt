@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.audiz.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.audiz.AppConfigKeys
import io.github.audiz.saveAppConfig
import kotlinx.coroutines.delay
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURL
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import kotlinx.cinterop.ObjCSignatureOverride
import platform.darwin.dispatch_get_main_queue

private const val LOGIN_BROWSER_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private class IosLoginNavigationDelegate(
    private val onStarted: () -> Unit,
    private val onFinished: () -> Unit,
) : NSObject(), WKNavigationDelegateProtocol {
    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) {
        onStarted()
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        onFinished()
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: platform.Foundation.NSError) {
        onFinished()
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFailProvisionalNavigation: WKNavigation?,
        withError: platform.Foundation.NSError,
    ) {
        onFinished()
    }
}

private fun cookieMatchesDomain(cookie: NSHTTPCookie, domain: String): Boolean {
    val host = cookie.domain.lowercase().removePrefix(".")
    return host == domain || host.endsWith(".$domain")
}

/** Извлекает только Cookie нужного сервиса; никакие значения не журналируются. */
private fun captureLoginCookies(target: WebLoginTarget, rawCookies: List<*>): String? {
    val cookies = rawCookies.mapNotNull { it as? NSHTTPCookie }
    return when (target) {
        WebLoginTarget.DEEZER -> cookies
            .firstOrNull { cookieMatchesDomain(it, "deezer.com") && it.name == "arl" }
            ?.value
            ?.takeIf { it.length >= 32 }

        WebLoginTarget.YOUTUBE_MUSIC -> {
            val relevant = cookies.filter {
                cookieMatchesDomain(it, "youtube.com") || cookieMatchesDomain(it, "google.com")
            }
            val authorized = relevant.any {
                it.name == "SAPISID" || it.name == "__Secure-3PAPISID"
            }
            if (authorized) relevant.joinToString("; ") { "${it.name}=${it.value}" } else null
        }

        WebLoginTarget.SOUNDCLOUD -> null // Android service only
        WebLoginTarget.RUTRACKER -> {
            val relevant = cookies.filter { cookieMatchesDomain(it, "rutracker.org") }
            if (relevant.any { it.name == "bb_session" && it.value.isNotBlank() }) {
                relevant.joinToString("; ") { "${it.name}=${it.value}" }
            } else null
        }
    }
}

private fun clearLoginCookies(store: WKWebsiteDataStore, completion: () -> Unit) {
    store.httpCookieStore.getAllCookies { rawCookies ->
        val cookies = rawCookies.orEmpty().mapNotNull { it as? NSHTTPCookie }
        if (cookies.isEmpty()) {
            completion()
            return@getAllCookies
        }
        var remaining = cookies.size
        cookies.forEach { cookie ->
            store.httpCookieStore.deleteCookie(cookie) {
                remaining -= 1
                if (remaining == 0) completion()
            }
        }
    }
}

/** Встроенный WKWebView: вход выполняет сам пользователь, приложение забирает только нужные Cookie. */
@Composable
actual fun WebLoginDialog(
    target: WebLoginTarget,
    onResult: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WKWebView?>(null) }
    var navigationDelegate by remember { mutableStateOf<IosLoginNavigationDelegate?>(null) }
    var completed by remember { mutableStateOf(false) }

    val startUrl = when (target) {
        WebLoginTarget.DEEZER -> "https://www.deezer.com/login"
        WebLoginTarget.YOUTUBE_MUSIC ->
            "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true" +
                "&continue=https%3A%2F%2Fmusic.youtube.com%2F&hl=ru"
        WebLoginTarget.SOUNDCLOUD -> "https://soundcloud.com/signin"
        WebLoginTarget.RUTRACKER -> "https://rutracker.org/forum/login.php"
    }
    val title = when (target) {
        WebLoginTarget.DEEZER -> "Вход в Deezer"
        WebLoginTarget.YOUTUBE_MUSIC -> "Вход в YouTube Music"
        WebLoginTarget.SOUNDCLOUD -> "Вход в SoundCloud"
        WebLoginTarget.RUTRACKER -> "Вход в RuTracker"
    }
    val hint = when (target) {
        WebLoginTarget.DEEZER ->
            "Войди по почте и паролю Deezer. Если вход через Google недоступен во встроенном " +
                "браузере, используй почту или ARL-токен вручную. Окно закроется после входа."
        WebLoginTarget.YOUTUBE_MUSIC ->
            "Войди в Google-аккаунт. Если Google блокирует встроенный браузер, используй вход " +
                "по коду в настройках. Окно закроется после появления сессии."
        WebLoginTarget.SOUNDCLOUD -> "Войдите на сайте SoundCloud. После входа окно закроется."
        WebLoginTarget.RUTRACKER ->
            "Войди в свой аккаунт и при необходимости пройди проверку сайта. Cookie останутся " +
                "только в настройках приложения."
    }

    fun close() {
        if (!completed) {
            completed = true
            onDismiss()
        }
    }

    fun tryCapture() {
        val view = webView ?: return
        if (completed) return
        view.configuration.websiteDataStore.httpCookieStore.getAllCookies { rawCookies ->
            dispatch_async(dispatch_get_main_queue()) {
                if (completed) return@dispatch_async
                val result = captureLoginCookies(target, rawCookies.orEmpty())
                if (result != null) {
                    completed = true
                    if (target == WebLoginTarget.RUTRACKER) {
                        // cf_clearance может быть связана с UA: последующие запросы используют тот же.
                        saveAppConfig(AppConfigKeys.RUTRACKER_USER_AGENT, LOGIN_BROWSER_UA)
                    }
                    onResult(result)
                }
            }
        }
    }

    Dialog(
        onDismissRequest = ::close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = ::close) {
                        Icon(Icons.Filled.Close, contentDescription = "Закрыть")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                UIKitView(
                    modifier = Modifier.fillMaxSize(),
                    factory = {
                        val configuration = WKWebViewConfiguration()
                        configuration.websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                        val view = WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = configuration)
                        val delegate = IosLoginNavigationDelegate(
                            onStarted = { loading = true },
                            onFinished = {
                                loading = false
                                tryCapture()
                            },
                        )
                        view.navigationDelegate = delegate
                        navigationDelegate = delegate
                        view.customUserAgent = LOGIN_BROWSER_UA
                        webView = view
                        val load: () -> Unit = {
                            NSURL.URLWithString(startUrl)?.let { url ->
                                view.loadRequest(NSURLRequest(uRL = url))
                            }
                            Unit
                        }
                        if (target == WebLoginTarget.RUTRACKER) load()
                        else clearLoginCookies(configuration.websiteDataStore, load)
                        view
                    },
                )
            }
        }
    }

    // OAuth-редиректы не всегда заканчиваются didFinishNavigation — опрашиваем Cookie раз в секунду.
    LaunchedEffect(target) {
        while (!completed) {
            delay(1_000)
            tryCapture()
        }
    }

    BackHandler(onBack = ::close)

    DisposableEffect(Unit) {
        onDispose {
            webView?.stopLoading()
            webView?.navigationDelegate = null
            webView = null
        }
    }
}
