package io.github.audiz.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup.LayoutParams
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.audiz.soundcloud.SoundCloud
import kotlinx.coroutines.delay

@Composable
actual fun WebLoginDialog(
    target: WebLoginTarget,
    onResult: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var attempt by remember(target) { mutableStateOf(0) }
    var desktop by remember(target) { mutableStateOf(false) }
    val alreadySignedIn = remember(target) {
        target == WebLoginTarget.SOUNDCLOUD && SoundCloud.client?.hasSession() == true
    }
    val title = when (target) {
        WebLoginTarget.DEEZER -> "Deezer"
        WebLoginTarget.YOUTUBE_MUSIC -> "YouTube Music"
        WebLoginTarget.SOUNDCLOUD -> "SoundCloud"
        WebLoginTarget.RUTRACKER -> "RuTracker"
    }
    val hint = when (target) {
        WebLoginTarget.DEEZER -> "Для входа используйте почту и пароль Deezer."
        WebLoginTarget.YOUTUBE_MUSIC -> "Если Google блокирует вход, выберите вход по коду в настройках."
        WebLoginTarget.SOUNDCLOUD -> null
        WebLoginTarget.RUTRACKER -> "Пройдите проверку сайта и войдите в аккаунт. Затем нажмите «Готово»."
    }
    val manual = target == WebLoginTarget.SOUNDCLOUD || target == WebLoginTarget.RUTRACKER
    val currentResult by rememberUpdatedState(onResult)
    var completed by remember(target) { mutableStateOf(false) }
    fun complete(result: String) {
        if (completed) return
        completed = true
        CookieManager.getInstance().flush()
        currentResult(result)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // A retry replaces even a dead renderer, without clearing the shared cookie store.
        key(target, attempt) {
            val status = remember { LoginPageStatus(target) }
            val issue = status.warning
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Закрыть") }
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (target == WebLoginTarget.SOUNDCLOUD) {
                            TextButton(onClick = { desktop = !desktop; attempt++ }) {
                                Text(if (desktop) "Моб. сайт" else "Для ПК")
                            }
                        }
                        IconButton(onClick = { attempt++ }) { Icon(Icons.Filled.Refresh, "Обновить") }
                        if (manual) TextButton(onClick = { complete("") }) { Text("Готово") }
                    }
                    if (status.unavailable) {
                        Column(
                            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(issue.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { attempt++ }) { Text("Повторить") }
                        }
                    } else if (issue != null) {
                        val version = remember { WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.') }
                        Text(
                            (version?.let { "WebView $it · " } ?: "") + issue,
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                    } else if (hint != null) {
                        Text(hint, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (status.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!status.unavailable) {
                        LoginBrowser(target, desktop, attempt > 0, status, Modifier.fillMaxWidth().weight(1f).clipToBounds())
                    }
                }
            }

            // Site redirects and SPA logins do not always trigger onPageFinished.
            LaunchedEffect(status.unavailable) {
                if (target == WebLoginTarget.RUTRACKER || status.unavailable) return@LaunchedEffect
                while (!completed) {
                    delay(1_000)
                    loginResult(target, alreadySignedIn)?.let { complete(it) }
                }
            }
        }
    }
    BackHandler { onDismiss() }
}

private fun loginResult(target: WebLoginTarget, alreadySignedIn: Boolean): String? {
    val cm = CookieManager.getInstance()
    return when (target) {
        WebLoginTarget.DEEZER -> cm.getCookie("https://www.deezer.com")?.split(';')
            ?.firstOrNull { it.trim().startsWith("arl=") }?.substringAfter('=')?.trim()
            ?.takeIf { it.length >= 32 }
        WebLoginTarget.YOUTUBE_MUSIC -> cm.getCookie("https://music.youtube.com")?.takeIf { cookies ->
            cookies.split(';').any {
                val name = it.trim().substringBefore('=')
                name == "SAPISID" || name == "__Secure-3PAPISID"
            }
        }
        WebLoginTarget.SOUNDCLOUD -> if (!alreadySignedIn && SoundCloud.client?.hasSession() == true) "" else null
        WebLoginTarget.RUTRACKER -> null
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginBrowser(
    target: WebLoginTarget, desktop: Boolean, retry: Boolean, status: LoginPageStatus, modifier: Modifier,
) {
    val startUrl = when (target) {
        WebLoginTarget.DEEZER -> "https://account.deezer.com/login"
        WebLoginTarget.YOUTUBE_MUSIC -> "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F&hl=ru"
        WebLoginTarget.SOUNDCLOUD -> if (desktop) "https://soundcloud.com/signin" else "https://m.soundcloud.com/signin"
        WebLoginTarget.RUTRACKER -> "https://rutracker.org/forum/login.php"
    }
    val monitor = target == WebLoginTarget.DEEZER || target == WebLoginTarget.SOUNDCLOUD
    var browser by remember { mutableStateOf<WebView?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                if (retry) settings.cacheMode = WebSettings.LOAD_NO_CACHE
                if (desktop) {
                    settings.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    setInitialScale((resources.displayMetrics.widthPixels * 100 / 1280).coerceIn(25, 100))
                }
                val cookies = CookieManager.getInstance()
                cookies.setAcceptCookie(true)
                cookies.setAcceptThirdPartyCookies(this, target != WebLoginTarget.RUTRACKER)
                webViewClient = LoginClient(target, status)
                if (monitor) webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        if (message.message().contains("SyntaxError")) {
                            status.scriptError(Uri.parse(message.sourceId().orEmpty()).host)
                        }
                        return true // Never log a login page's console or URLs.
                    }
                }
                browser = this
                loadUrl(startUrl)
            }
        },
        onRelease = { view ->
            browser = null
            view.destroy()
        },
    )
    if (monitor) {
        val id = status.document
        LaunchedEffect(browser, id) {
            val view = browser ?: return@LaunchedEffect
            // Only inspect layout flags. Never read field contents or page text.
            var ready = false
            for (wait in listOf(4_000L, 8_000L, 12_000L)) {
                delay(wait)
                if (ready || browser !== view || status.document != id || status.unavailable) break
                val timeout = wait >= 8_000L
                var answered = false
                view.evaluateJavascript(LOGIN_LAYOUT) { value ->
                    if (browser === view && !status.unavailable) {
                        answered = true
                        ready = value == "2"
                        status.checked(id, value?.toIntOrNull()?.let { it > 0 }, ready, timeout)
                    }
                }
                if (timeout) {
                    delay(1_500)
                    if (!answered) status.checked(id, null, interactive = false, timedOut = true)
                }
            }
        }
    }
}

private const val LOGIN_LAYOUT = """
    (function () {
      var body = document.body;
      if (!body) return 0;
      var fields = body.querySelectorAll('input:not([type=hidden]),[role=textbox],iframe');
      for (var i = 0; i < fields.length; i++) {
        if (fields[i].offsetWidth > 60 && fields[i].offsetHeight > 12) return 2;
      }
      var content = body.querySelectorAll('button,a[href],h1,h2,img,svg,[role=button],p,canvas');
      for (var j = 0; j < content.length; j++) {
        if (content[j].offsetWidth > 6 && content[j].offsetHeight > 6) return 1;
      }
      return 0;
    })()
"""

private class LoginClient(private val target: WebLoginTarget, private val status: LoginPageStatus) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url
        if (target == WebLoginTarget.SOUNDCLOUD) return url.scheme != "https"
        if (!request.isForMainFrame) return false
        return when (target) {
            WebLoginTarget.RUTRACKER -> url.scheme != "https" || url.host != "rutracker.org" ||
                url.port !in listOf(-1, 443)
            WebLoginTarget.DEEZER -> url.scheme != "https"
            else -> false
        }
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = status.started()
    override fun onPageFinished(view: WebView, url: String) = status.finished()

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        report(request, loginNetworkError(error.errorCode))
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        report(request, "HTTP ${response.statusCode}", keepPage = true)
    }

    private fun report(request: WebResourceRequest, reason: String, keepPage: Boolean = false) {
        // HTTP errors can have an interactive challenge. Transport errors have no usable page.
        if (request.isForMainFrame) status.failed("$reason. Проверьте подключение и повторите вход.", keepPage)
        else status.assetFailed(request.url.host, request.url.path, reason)
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        status.rendererExited()
        return true
    }
}
