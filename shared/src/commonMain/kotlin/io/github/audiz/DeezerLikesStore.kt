package io.github.audiz

import androidx.compose.runtime.mutableStateListOf
import io.github.audiz.fckcensor.DeezerClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Любимые треки/исполнители/альбомы из каталога Deezer.
 *
 * Лайк НЕ связан с аккаунтом Яндекс Музыки: хранится локально в конфиге
 * приложения и показывается отдельной вкладкой «Deezer» на экране
 * «Мне нравится». Снятие лайка — мгновенное, сети не требует.
 */
object DeezerLikesStore {

    data class DzTrack(
        val id: Long,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val coverUrl: String?,
        val albumTitle: String? = null,
    )

    data class DzArtist(
        val id: Long,
        val name: String,
        val pictureUrl: String?,
    )

    data class DzAlbum(
        val id: Long,
        val title: String,
        val artistName: String?,
        val coverUrl: String?,
    )

    val tracks = mutableStateListOf<DzTrack>()
    val artists = mutableStateListOf<DzArtist>()
    val albums = mutableStateListOf<DzAlbum>()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @kotlin.concurrent.Volatile
    private var initialized = false

    /** Поднять сохранённые лайки при старте приложения (один раз). */
    fun init() {
        if (initialized) return
        initialized = true
        try {
            val raw = loadAppConfig(AppConfigKeys.DZ_LIKES) ?: return
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
            tracks.addAll(root["tracks"].readList { o ->
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@readList null
                DzTrack(
                    id = id,
                    title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                    artist = o["artist"]?.jsonPrimitive?.content.orEmpty(),
                    durationMs = o["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                    coverUrl = o["cover"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    albumTitle = o["album"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                )
            })
            artists.addAll(root["artists"].readList { o ->
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@readList null
                DzArtist(
                    id = id,
                    name = o["name"]?.jsonPrimitive?.content.orEmpty(),
                    pictureUrl = o["pic"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                )
            })
            albums.addAll(root["albums"].readList { o ->
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@readList null
                DzAlbum(
                    id = id,
                    title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                    artistName = o["artist"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    coverUrl = o["cover"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                )
            })
        } catch (_: Exception) {
            // повреждённое хранилище — начинаем с чистого листа
        }
    }

    // ---- треки ----

    fun isTrackLiked(trackId: String?): Boolean {
        val dzId = DeezerClient.deezerIdOf(trackId) ?: return false
        return tracks.any { it.id == dzId }
    }

    fun toggleTrack(track: DzTrack): Boolean {
        val idx = tracks.indexOfFirst { it.id == track.id }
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

    fun removeTrack(id: Long) {
        if (tracks.removeAll { it.id == id }) persist()
    }

    /**
     * Починка записей, сохранённых с пустыми метаданными (баг лайка из
     * плеера в v1.6.4–1.6.5: брались поля только Волны → «Без названия»).
     * Подтягивает карточки из Deezer API и обновляет хранилище.
     */
    suspend fun repairBlankMetadata() {
        val brokenIdx = tracks.indexOfFirst { it.title.isBlank() }
        if (brokenIdx < 0) return
        var changed = false
        for (i in tracks.indices) {
            val t = tracks[i]
            if (t.title.isNotBlank()) continue
            val fresh = runCatching { DeezerClient.getTrack(t.id) }.getOrNull() ?: continue
            tracks[i] = t.copy(
                title = fresh.title,
                artist = fresh.artistName,
                durationMs = fresh.durationSec * 1000,
                coverUrl = fresh.coverUrl ?: t.coverUrl,
                albumTitle = fresh.albumTitle ?: t.albumTitle,
            )
            changed = true
        }
        if (changed) persist()
    }

    // ---- исполнители ----

    fun isArtistLiked(id: Long): Boolean = artists.any { it.id == id }

    /** Обновить обложку сохранённого исполнителя (пустую или устаревшую). */
    fun updateArtistPicture(id: Long, pictureUrl: String?) {
        if (pictureUrl.isNullOrBlank()) return
        val idx = artists.indexOfFirst { it.id == id }
        if (idx < 0 || artists[idx].pictureUrl == pictureUrl) return
        artists[idx] = artists[idx].copy(pictureUrl = pictureUrl)
        persist()
    }

    /**
     * Починка исполнителей, сохранённых без обложки (v1.6.6 и раньше
     * pictureUrl при открытии карточки не подтягивался и в лайк уходил null).
     * Подтягивает /artist/{id} из Deezer API и обновляет хранилище.
     */
    suspend fun repairBlankArtistPictures() {
        if (artists.none { it.pictureUrl.isNullOrBlank() }) return
        var changed = false
        for (i in artists.indices) {
            val a = artists[i]
            if (!a.pictureUrl.isNullOrBlank()) continue
            val pic = runCatching { DeezerClient.getArtist(a.id) }.getOrNull()?.pictureUrl ?: continue
            artists[i] = a.copy(pictureUrl = pic)
            changed = true
        }
        if (changed) persist()
    }

    fun toggleArtist(artist: DzArtist): Boolean {
        val idx = artists.indexOfFirst { it.id == artist.id }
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

    // ---- альбомы ----

    fun isAlbumLiked(id: Long): Boolean = albums.any { it.id == id }

    fun toggleAlbum(album: DzAlbum): Boolean {
        val idx = albums.indexOfFirst { it.id == album.id }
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
                                "id" to JsonPrimitive(t.id),
                                "title" to JsonPrimitive(t.title),
                                "artist" to JsonPrimitive(t.artist),
                                "durationMs" to JsonPrimitive(t.durationMs),
                                "cover" to JsonPrimitive(t.coverUrl ?: ""),
                                "album" to JsonPrimitive(t.albumTitle ?: ""),
                            )
                        )
                    }),
                    "artists" to JsonArray(artists.map { a ->
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(a.id),
                                "name" to JsonPrimitive(a.name),
                                "pic" to JsonPrimitive(a.pictureUrl ?: ""),
                            )
                        )
                    }),
                    "albums" to JsonArray(albums.map { a ->
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(a.id),
                                "title" to JsonPrimitive(a.title),
                                "artist" to JsonPrimitive(a.artistName ?: ""),
                                "cover" to JsonPrimitive(a.coverUrl ?: ""),
                            )
                        )
                    }),
                )
            )
            saveAppConfig(AppConfigKeys.DZ_LIKES, root.toString())
        } catch (_: Exception) {
            // лучшее из возможного: сбой записи пропускаем молча
        }
    }
}
