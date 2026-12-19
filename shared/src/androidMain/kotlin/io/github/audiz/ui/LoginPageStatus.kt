package io.github.audiz.ui

import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One browser instance. Redirects start a new document within the same instance. */
internal class LoginPageStatus(private val target: WebLoginTarget) {
    var document by mutableStateOf(0)
        private set
    var loading by mutableStateOf(true)
        private set
    var warning by mutableStateOf<String?>(null)
        private set
    var unavailable by mutableStateOf(false)
        private set
    private var mainError: String? = null
    private var assetError: String? = null
    private var syntaxError = false

    fun started() {
        if (unavailable) return
        document++
        loading = true
        mainError = null
        assetError = null
        syntaxError = false
        warning = null
    }

    fun finished() {
        // Chromium also calls onPageFinished for error pages and empty JS shells.
        loading = false
    }

    fun failed(message: String, keepPage: Boolean = false) {
        if (unavailable) return
        loading = false
        unavailable = !keepPage
        mainError = message
        warning = message
    }

    fun rendererExited() {
        failed("Встроенный браузер закрылся.")
    }

    // Keep only a known service domain. URLs, console text and form contents may contain secrets.
    private fun assetDomain(host: String?): String? {
        val domain = when (target) {
            WebLoginTarget.DEEZER -> "dzcdn.net"
            WebLoginTarget.SOUNDCLOUD -> "sndcdn.com"
            else -> return null
        }
        return domain.takeIf { host == it || host?.endsWith(".$it") == true }
    }

    fun assetFailed(host: String?, path: String?, reason: String) {
        val domain = assetDomain(host) ?: return
        if (path?.endsWith(".js") == true || path?.endsWith(".css") == true) {
            assetError = "Не загрузились файлы $domain ($reason). Проверьте сеть и фильтры DNS."
        }
    }

    fun scriptError(host: String?) {
        if (assetDomain(host) != null) syntaxError = true
    }

    fun checked(id: Int, visible: Boolean?, interactive: Boolean, timedOut: Boolean) {
        if (id != document || mainError != null) return
        warning = when {
            interactive -> null
            syntaxError -> "Ошибка скрипта. Проверьте обновления Android System WebView."
            assetError != null -> assetError
            !timedOut -> null
            visible == false -> "Страница пустая. Обновите её или проверьте сеть."
            visible == null || loading -> "Страница долго загружается. Можно подождать или обновить её."
            else -> null
        }
    }
}

internal fun loginNetworkError(code: Int): String = when (code) {
    WebViewClient.ERROR_HOST_LOOKUP -> "Нет сети или ошибка DNS"
    WebViewClient.ERROR_TIMEOUT -> "Сайт не ответил вовремя"
    WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_IO -> "Ошибка соединения"
    WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "Ошибка защищённого соединения"
    WebViewClient.ERROR_REDIRECT_LOOP -> "Слишком много перенаправлений"
    else -> "Ошибка сети ($code)"
}
