package io.github.audiz.ui

import androidx.compose.runtime.Composable

/**
 * Цель браузерного входа (способ «как в ReFreezer»: логин через WebView,
 * токен подхватывается из cookies автоматически).
 */
enum class WebLoginTarget {
    /** deezer.com — захват cookie «arl» (полные треки Deezer). */
    DEEZER,

    /** music.youtube.com — захват cookies с SAPISID (каталог YouTube Music). */
    YOUTUBE_MUSIC,

    SOUNDCLOUD,

    /** rutracker.org — явный вход пользователя и cookies его собственной сессии. */
    RUTRACKER,
}

/**
 * Диалог со встроенным браузером для входа в сервис.
 * [onResult] вызывается один раз при успешном захвате токена
 * (для Deezer — значение arl, для YouTube Music — полная строка cookies),
 * [onDismiss] — при закрытии без результата.
 */
@Composable
expect fun WebLoginDialog(
    target: WebLoginTarget,
    onResult: (String) -> Unit,
    onDismiss: () -> Unit,
)
