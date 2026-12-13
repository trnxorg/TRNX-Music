package io.github.audiz

import androidx.compose.runtime.mutableStateListOf
import io.github.audiz.core.PortableConcurrentMap
import io.github.audiz.fckcensor.YtmCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Любимые треки/исполнители/альбомы из каталога YouTube Music.
 *
 * Те же правила, что у DeezerLikesStore: лайк НЕ связан с аккаунтом
 * Яндекс Музыки, хранится локально и показывается в общих вкладках
 * «Мне нравится» (треки/исполнители/альбомы) рядом с Deezer-лайками.
 * ID — строки (videoId/browseId YouTube), маркер для числовых списков —
 * отрицательный Long из [markerId].
 */
object YtmLikesStore {

    data class YtTrack(
        val videoId: String,
        val title: String,
        val artist: String,
        val artistBrowseId: String? = null,
        val durationMs: Long,
        val coverUrl: String?,
        val albumTitle: String? = null,
    )

    data class YtArtist(
        val browseId: String,
        val name: String,
        val pictureUrl: String?,
    )

    data class YtAlbum(
        val browseId: String,
        val title: String,
        val artistName: String?,
        val coverUrl: String?,
    )

    val tracks = mutableStateListOf<YtTrack>()
    val artists = mutableStateListOf<YtArtist>()
    val albums = mutableStateListOf<YtAlbum>()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @kotlin.concurrent.Volatile
    private var initialized = false

    /**
     * Маркер YTM-сущности для списков с числовыми id (общие вкладки
     * «Мне нравится», открытые альбомы): отрицательный Long, далёкий от
     * диапазона Deezer (-dzId) и Яндекса (>0). Соответствие маркер→browseId
     * сохраняется в реестре — иначе после перезапуска открытый (не лайкнутый)
     * альбом/исполнитель нельзя было бы восстановить.
     */
    fun markerId(browseId: String): Long =
        -(4_000_000_000_000_000L + (browseId.hashCode().toLong() and 0x7FFFFFFFL))

    /** Выдать маркер и запомнить соответствие (для восстановления сессий). */
    fun registerMarker(browseId: String): Long {
        val id = markerId(browseId)
        if (idRegistry.putIfAbsent(id, browseId) == null) persist()
        return id
    }

    /** browseId по маркеру: реестр → лайкнутые артисты/альбомы. */
    fun browseIdOfMarker(id: Long): String? =
        idRegistry[id]
            ?: artists.firstOrNull { markerId(it.browseId) == id }?.browseId
            ?: albums.firstOrNull { markerId(it.browseId) == id }?.browseId

    fun artistByMarker(id: Long): YtArtist? = artists.firstOrNull { markerId(it.browseId) == id }
    fun albumByMarker(id: Long): YtAlbum? = albums.firstOrNull { markerId(it.browseId) == id }
    fun isYtmMarker(id: Long): Boolean = id <= -4_000_000_000_000_000L

    private val idRegistry = PortableConcurrentMap<Long, String>()

    /** Поднять сохранённые лайки при старте приложения (один раз). */
    fun init() {
        if (initialized) return
        initialized = true
        try {
            val raw = loadAppConfig(AppConfigKeys.YTM_LIKES) ?: return
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
            tracks.addAll(root["tracks"].readList { o ->
                val id = o["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: return@readList null
                YtTrack(
                    videoId = id,
                    title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                    artist = o["artist"]?.jsonPrimitive?.content.orEmpty(),
                    artistBrowseId = o["artistId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    durationMs = o["durationMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                    coverUrl = o["cover"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    albumTitle = o["album"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                )
            })
            artists.addAll(root["artists"].readList { o ->
                val id = o["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: return@readList null
                YtArtist(
                    browseId = id,
                    name = o["name"]?.jsonPrimitive?.content.orEmpty(),
                    pictureUrl = o["pic"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                )
            })
            albums.addAll(root["albums"].readList { o ->
                val id = o["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: return@readList null
                YtAlbum(
                    browseId = id,
                    title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                    artistName = o["artist"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    coverUrl = o["cover"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                )
            })
            (root["ids"] as? JsonObject)?.forEach { (k, v) ->
                k.toLongOrNull()?.let { idRegistry[it] = v.jsonPrimitive.content }
            }
        } catch (_: Exception) {
            // повреждённое хранилище — начинаем с чистого листа
        }
    }

    // ---- треки ----

    fun isTrackLiked(trackId: String?): Boolean {
        val videoId = YtmCatalog.videoIdOf(trackId) ?: return false
        return tracks.any { it.videoId == videoId }
    }

    fun toggleTrack(track: YtTrack): Boolean {
        val idx = tracks.indexOfFirst { it.videoId == track.videoId }
        val liked: Boolean
        if (idx >= 0) {
            tracks.removeAt(idx)
            liked = false
        } else {
            tracks.add(0, track)
            liked = true
        }
        persist()
        return liked
    }

    fun removeTrack(videoId: String) {
        if (tracks.removeAll { it.videoId == videoId }) persist()
    }

    // ---- исполнители ----

    fun isArtistLiked(browseId: String): Boolean = artists.any { it.browseId == browseId }

    fun toggleArtist(artist: YtArtist): Boolean {
        val idx = artists.indexOfFirst { it.browseId == artist.browseId }
        val liked: Boolean
        if (idx >= 0) {
            artists.removeAt(idx)
            liked = false
        } else {
            artists.add(0, artist)
            liked = true
        }
        persist()
        return liked
    }

    /** Обновить обложку сохранённого исполнителя (пустую или устаревшую). */
    fun updateArtistPicture(browseId: String, pictureUrl: String?) {
        if (pictureUrl.isNullOrBlank()) return
        val idx = artists.indexOfFirst { it.browseId == browseId }
        if (idx < 0 || artists[idx].pictureUrl == pictureUrl) return
        artists[idx] = artists[idx].copy(pictureUrl = pictureUrl)
        persist()
    }

    // ---- альбомы ----

    fun isAlbumLiked(browseId: String): Boolean = albums.any { it.browseId == browseId }

    fun toggleAlbum(album: YtAlbum): Boolean {
        val idx = albums.indexOfFirst { it.browseId == album.browseId }
        val liked: Boolean
        if (idx >= 0) {
            albums.removeAt(idx)
            liked = false
        } else {
            albums.add(0, album)
            liked = true
        }
        persist()
        return liked
    }

    // ---- персистентность ----

    private inline fun <T> JsonElement?.readList(
        crossinline read: (JsonObject) -> T?,
    ): List<T> {
        val arr = (this as? JsonArray) ?: return emptyList()
        return arr.mapNotNull { el -> runCatching { read(el.jsonObject) }.getOrNull() }
    }

    private fun persist() {
        try {
            val root = JsonObject(
                mapOf(
                    "tracks" to JsonArray(tracks.map { t ->
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(t.videoId),
                                "title" to JsonPrimitive(t.title),
                                "artist" to JsonPrimitive(t.artist),
                                "artistId" to JsonPrimitive(t.artistBrowseId ?: ""),
                                "durationMs" to JsonPrimitive(t.durationMs.toString()),
                                "cover" to JsonPrimitive(t.coverUrl ?: ""),
                                "album" to JsonPrimitive(t.albumTitle ?: ""),
                            )
                        )
                    }),
                    "artists" to JsonArray(artists.map { a ->
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(a.browseId),
                                "name" to JsonPrimitive(a.name),
                                "pic" to JsonPrimitive(a.pictureUrl ?: ""),
                            )
                        )
                    }),
                    "albums" to JsonArray(albums.map { a ->
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(a.browseId),
                                "title" to JsonPrimitive(a.title),
                                "artist" to JsonPrimitive(a.artistName ?: ""),
                                "cover" to JsonPrimitive(a.coverUrl ?: ""),
                            )
                        )
                    }),
                    "ids" to JsonObject(
                        idRegistry.snapshot().entries.associate { (k, v) -> k.toString() to JsonPrimitive(v) }
                    ),
                )
            )
            saveAppConfig(AppConfigKeys.YTM_LIKES, root.toString())
        } catch (_: Exception) {
            // лучшее из возможного: сбой записи пропускаем молча
        }
    }
}
