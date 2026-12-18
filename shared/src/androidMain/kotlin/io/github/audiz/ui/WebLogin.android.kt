package io.github.audiz.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup.LayoutParams
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * Вход через встроенный браузер (метод ReFreezer):
 * пользователь логинится на сайте сервиса (почта или «Войти через Google»),
 * а приложение само подхватывает нужную cookie из WebView.
 *
 * Deezer → cookie «arl» (даёт полные треки, бесплатного аккаунта достаточно).
 * YouTube Music → вся cookie-строка с SAPISID (нужна для подписи запросов).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun WebLoginDialog(
    target: WebLoginTarget,
    onResult: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    val startUrl = when (target) {
        WebLoginTarget.DEEZER -> "https://www.deezer.com/login"
        WebLoginTarget.YOUTUBE_MUSIC -> "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F&hl=ru"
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
            "Войди по почте и паролю Deezer. Кнопка «Войти через Google» может быть " +
                "заблокирована Google во встроенном браузере — тогда используй почту " +
                "или ARL-токен вручную. Окно закроется само после входа."
        WebLoginTarget.YOUTUBE_MUSIC ->
            "Войди в Google-аккаунт. Если Google пишет «браузер небезопасен» — " +
                "закрой окно и используй вход по коду (как на ТВ) в настройках. " +
                "После входа окно закроется само."
        WebLoginTarget.SOUNDCLOUD -> "Если уже вошли, нажмите «Готово»."
        WebLoginTarget.RUTRACKER ->
            "Пройдите проверку сайта и войдите в аккаунт. Затем нажмите «Готово»."
    }

    val alreadySignedIn = remember(target) {
        target == WebLoginTarget.SOUNDCLOUD && io.github.audiz.soundcloud.SoundCloud.client?.hasSession() == true
    }
    fun tryCapture(): Boolean {
        val cm = CookieManager.getInstance()
        return when (target) {
            WebLoginTarget.DEEZER -> {
                val cookies = cm.getCookie("https://www.deezer.com") ?: return false
                val arl = cookies.split(';')
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("arl=") }
                    ?.substringAfter('=')
                    ?.takeIf { it.length >= 32 }
                if (arl != null) {
                    onResult(arl)
                    true
                } else false
            }
            WebLoginTarget.YOUTUBE_MUSIC -> {
                val cookies = cm.getCookie("https://music.youtube.com") ?: return false
                val hasSap = cookies.split(';').any {
                    val t = it.trim()
                    t.startsWith("SAPISID=") || t.startsWith("__Secure-3PAPISID=")
                }
                if (hasSap) {
                    onResult(cookies)
                    true
                } else false
            }
            // User confirms login after completing the site challenge. Cookies stay in WebView.
            WebLoginTarget.SOUNDCLOUD -> {
                if (alreadySignedIn || io.github.audiz.soundcloud.SoundCloud.client?.hasSession() != true) return false
                cm.flush()
                onResult("")
                true
            }
            WebLoginTarget.RUTRACKER -> false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Закрыть")
                    }
                    if (target == WebLoginTarget.RUTRACKER || target == WebLoginTarget.SOUNDCLOUD) {
                        androidx.compose.material3.TextButton(onClick = {
                            CookieManager.getInstance().flush()
                            onResult("")
                        }) { Text("Готово") }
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
                if (loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        // A login must not clear unrelated accounts in the shared cookie store.
                        WebView(ctx).apply {
                            // Keep the browser viewport independent of the page's intrinsic height.
                            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            if (target == WebLoginTarget.SOUNDCLOUD) {
                                settings.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                                    "(KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                            }
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            cm.setAcceptThirdPartyCookies(this, target != WebLoginTarget.RUTRACKER)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView, request: android.webkit.WebResourceRequest,
                                ): Boolean {
                                    if (target == WebLoginTarget.SOUNDCLOUD) return request.url.scheme != "https"
                                    if (target != WebLoginTarget.RUTRACKER || !request.isForMainFrame) return false
                                    return request.url.scheme != "https" || request.url.host != "rutracker.org" ||
                                        request.url.port !in listOf(-1, 443)
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    loading = true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    loading = false
                                    tryCapture()
                                }
                            }
                            loadUrl(startUrl)
                            webView = this
                        }
                    },
                )
            }
        }
    }

    // OAuth-редиректы не всегда вызывают onPageFinished — опрашиваем cookies.
    LaunchedEffect(target) {
        if (target == WebLoginTarget.RUTRACKER) return@LaunchedEffect
        while (true) {
            delay(1_000)
            if (tryCapture()) break
        }
    }

    BackHandler { onDismiss() }

    DisposableEffect(Unit) {
        onDispose {
            webView?.destroy()
            webView = null
        }
    }
}
