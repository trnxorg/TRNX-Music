package io.github.audiz.search

import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.soundcloud.SoundCloud

internal enum class HomeMix(val source: SearchSource, val title: String) {
    WAVE(SearchSource.YANDEX, "Моя волна"),
    SUPER(SearchSource.YOUTUBE_MUSIC, "Мой супермикс"),
    CLOUD(SearchSource.SOUNDCLOUD, "В вашем вкусе"),
    FLOW(SearchSource.DEEZER, "Flow");

    val key get() = "mix:$name"

    // Only check credentials on demand. In particular, never open a web player from home.
    fun signedIn(yandex: Boolean) = when (this) {
        WAVE -> yandex
        SUPER -> YtmCatalog.isAuthorized
        CLOUD -> SoundCloud.client?.hasSession() == true
        FLOW -> DeezerGateway.isLoggedIn
    }

    companion object {
        fun cards(enabled: List<SearchSource>) = entries.filter { it.source in enabled }

        fun isMixKey(key: String?) = key?.startsWith("mix:") == true

        fun canResume(key: String?, enabled: List<SearchSource>) =
            !isMixKey(key) || fromKey(key)?.source in enabled

        fun fromKey(key: String?) = entries.firstOrNull { it.key == key }
    }
}
