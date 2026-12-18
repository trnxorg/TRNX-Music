package io.github.audiz.search

import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.soundcloud.SoundCloud

internal enum class HomeMix(val source: SearchSource, val title: String) {
    WAVE(SearchSource.YANDEX, "Моя волна"),
    SUPER(SearchSource.YOUTUBE_MUSIC, "Мой супермикс"),
    CLOUD(SearchSource.SOUNDCLOUD, "В вашем вкусе"),
    FLOW(SearchSource.DEEZER, "Flow"),
    WEEKLY(SearchSource.SOUNDCLOUD, "Weekly Wave"),
    DAILY(SearchSource.SOUNDCLOUD, "Daily Drops");

    val key get() = "mix:$name"

    // Only check credentials on demand. In particular, never open a web player from home.
    fun signedIn(yandex: Boolean) = when (this) {
        WAVE -> yandex
        SUPER -> YtmCatalog.isAuthorized
        CLOUD, WEEKLY, DAILY -> SoundCloud.client?.hasSession() == true
        FLOW -> DeezerGateway.isLoggedIn
    }

    companion object {
        fun cards(enabled: List<SearchSource>) = listOf(WAVE, SUPER, CLOUD, FLOW)
            .filter { it.source in enabled }

        fun fromKey(key: String?) = entries.firstOrNull { it.key == key }
    }
}
