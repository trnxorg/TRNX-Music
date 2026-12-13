package io.github.audiz.torrent

import io.github.audiz.fckcensor.TorrentSearch

class TrackerLoginRequired : Exception("Для поиска на RuTracker нужно войти в аккаунт")

interface DirectTracker {
    fun hasSession(): Boolean
    suspend fun verify(): String
    suspend fun logout()
    suspend fun search(query: String, quality: String): List<TorrentSearch.Result>
    suspend fun prepare(topic: String): String
}

object Trackers {
    var direct: DirectTracker? = null
}
