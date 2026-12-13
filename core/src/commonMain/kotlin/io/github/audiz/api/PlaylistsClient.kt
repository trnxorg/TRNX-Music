package io.github.audiz.api

import io.github.audiz.models.*
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.coroutines.coroutineContext
import io.github.audiz.core.CoreLogger

class PlaylistsClient(
    private val context: ApiSessionContext,
    private val searchClient: SearchClient? = null
) {
    private val client get() = context.client
    private val playlistJson get() = context.json

    private fun HttpRequestBuilder.applyAuthHeaders(
        acceptLanguage: String = ApiSessionContext.ACCEPT_LANGUAGE_TRACK_METADATA
    ) {
        with(context) { applyAuthHeaders(acceptLanguage) }
    }

    suspend fun getLikedArtists(): List<FullArtistInfo> {
        val userId = context.getUserId()?.toLongOrNull()
            ?: error("Не удалось определить пользователя для загрузки любимых артистов")
        coroutineContext.ensureActive()
        val response = client.get("https://api.music.yandex.ru/users/$userId/likes/artists") {
            applyAuthHeaders()
            parameter("with-timestamps", false)
        }
        check(response.status.isSuccess()) { "Не удалось загрузить любимых артистов (HTTP ${response.status.value})" }
        val result = playlistJson.parseToJsonElement(response.bodyAsText()).jsonObject["result"] as? JsonArray
            ?: error("Некорректный ответ со списком любимых артистов")
        return buildList {
            for (entry in result) {
                val item = entry as? JsonObject ?: continue
                val artist = (item["artist"] as? JsonObject) ?: item.takeUnless { "artist" in it } ?: continue
                val id = (artist["id"] as? JsonPrimitive)?.longOrNull ?: continue
                if (id <= 0) continue
                val name = (artist["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val available = (artist["available"] as? JsonPrimitive)?.booleanOrNull ?: true
                add(FullArtistInfo(id = id, name = name, available = available))
            }
        }
    }

    suspend fun getLikedArtistIds(): Set<Long> =
        getLikedArtists().mapTo(linkedSetOf()) { it.id }

    /** Любимые альбомы пользователя (раздел «Любимые» → вкладка «Альбомы»). */
    suspend fun getLikedAlbums(): List<ArtistAlbumBrief> {
        val userId = context.getUserId()?.toLongOrNull()
            ?: error("Не удалось определить пользователя для загрузки любимых альбомов")
        coroutineContext.ensureActive()
        val response = client.get("https://api.music.yandex.ru/users/$userId/likes/albums") {
            applyAuthHeaders()
            parameter("with-timestamps", false)
        }
        check(response.status.isSuccess()) { "Не удалось загрузить любимые альбомы (HTTP ${response.status.value})" }
        val body = response.bodyAsText()
        val resultRoot = playlistJson.parseToJsonElement(body).jsonObject["result"]
        // Толерантный разбор: result — массив, либо объект с полем albums
        val result = when (resultRoot) {
            is JsonArray -> resultRoot
            is JsonObject -> resultRoot["albums"] as? JsonArray
                ?: resultRoot["results"] as? JsonArray
            else -> null
        } ?: error("Некорректный ответ со списком любимых альбомов: ${body.take(200)}")
        val albums = buildList {
            for (entry in result) {
                val obj = entry as? JsonObject ?: continue
                val album = (obj["album"] as? JsonObject) ?: obj.takeUnless { "album" in it } ?: continue
                parseAlbumBrief(album)?.let { add(it) }
            }
        }
        if (albums.isNotEmpty() && albums.all { it.title.isBlank() }) {
            // Диагностика: Яндекс вернул альбомы без названий — смотрим сырой ответ
            CoreLogger.w("PlaylistsClient", "Любимые альбомы: пустые названия, сырой ответ ${body.take(300)}")
        }
        // Лайки иногда приходят обрубками без названий/артистов — дозапрашиваем
        // детали каждого такого альбома по id (альбомы/{id}).
        val blanks = albums.filter { it.title.isBlank() }
        val sc = searchClient
        if (blanks.isNotEmpty() && sc != null) {
            CoreLogger.d("PlaylistsClient", "Любимые альбомы: ${blanks.size} без названий, дозапрашиваем детали")
            return albums.map { a ->
                if (a.title.isNotBlank()) return@map a
                val details = runCatching { sc.getAlbumDetails(a.id) }.getOrNull()
                if (details != null) {
                    a.copy(
                        title = details.title,
                        year = details.year ?: a.year,
                        trackCount = if (details.trackCount > 0) details.trackCount else a.trackCount,
                        coverUri = a.coverUri ?: details.coverUri,
                        artistName = a.artistName ?: details.artistName,
                    )
                } else a
            }
        }
        return albums
    }

    /** Лайк/анлайк исполнителя или альбома (kind: "artists" | "albums"). */
    private suspend fun setEntityLike(kind: String, param: String, id: Long, like: Boolean): Boolean {
        val userId = context.getUserId()
        if (userId.isNullOrBlank()) {
            CoreLogger.e("PlaylistsClient", "Не удалось изменить лайк $kind/$id: userId неизвестен")
            return false
        }
        val action = if (like) "add" else "remove"
        val url = "https://api.music.yandex.ru/users/$userId/likes/$kind/$action"
        return try {
            val response: HttpResponse = client.post(url) {
                applyAuthHeaders()
                parameter(param, id)
            }
            CoreLogger.d("PlaylistsClient", "Лайк $kind/$id=$like -> статус ${response.status}")
            response.status.value in 200..299
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка лайка $kind/$id: ${e.message}")
            false
        }
    }

    suspend fun likeArtist(artistId: Long): Boolean = setEntityLike("artists", "artist-id", artistId, like = true)

    suspend fun unlikeArtist(artistId: Long): Boolean = setEntityLike("artists", "artist-id", artistId, like = false)

    suspend fun likeAlbum(albumId: Long): Boolean = setEntityLike("albums", "album-id", albumId, like = true)

    suspend fun unlikeAlbum(albumId: Long): Boolean = setEntityLike("albums", "album-id", albumId, like = false)

    suspend fun likeTrack(trackIdWithAlbum: String): Boolean {
        val userId = context.getUserId()
        if (userId.isNullOrBlank()) {
            CoreLogger.e("PlaylistsClient", "Не удалось поставить лайк: userId неизвестен")
            return false
        }
        val cleanTrackId = trackIdWithAlbum.removePrefix("local:").substringBefore(":")
        val albumPart = trackIdWithAlbum.removePrefix("local:").substringAfter(":", "").toLongOrNull()
        val trackKey = if (albumPart != null && albumPart > 0) "$cleanTrackId:$albumPart" else cleanTrackId

        val url = "https://api.music.yandex.ru/users/$userId/likes/tracks/add"
        return try {
            val response: HttpResponse = client.post(url) {
                applyAuthHeaders()
                parameter("track-id", trackKey)
            }
            if (response.status.value in 200..299) {
                CoreLogger.d("PlaylistsClient", "Лайк отправлен (POST $url?track-id=$trackKey) -> статус ${response.status}")
                true
            } else {
                val fallbackUrl = "https://api.music.yandex.ru/users/$userId/likes/tracks/add-multiple"
                val fallbackResponse: HttpResponse = client.post(fallbackUrl) {
                    applyAuthHeaders()
                    parameter("track-ids", cleanTrackId)
                }
                CoreLogger.d("PlaylistsClient", "Фолбэк лайка (POST $fallbackUrl?track-ids=$cleanTrackId) -> статус ${fallbackResponse.status}")
                fallbackResponse.status.value in 200..299
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка при отправке лайка: ${e.message}", e)
            false
        }
    }

    suspend fun unlikeTrack(trackIdWithAlbum: String): Boolean {
        val userId = context.getUserId()
        if (userId.isNullOrBlank()) {
            CoreLogger.e("PlaylistsClient", "Не удалось снять лайк: userId неизвестен")
            return false
        }
        val cleanTrackId = trackIdWithAlbum.removePrefix("local:").substringBefore(":")
        val removeUrl = "https://api.music.yandex.ru/users/$userId/likes/tracks/remove"
        return try {
            val response: HttpResponse = client.post(removeUrl) {
                applyAuthHeaders()
                parameter("track-ids", cleanTrackId)
                parameter("track-id", cleanTrackId)
            }
            if (response.status.value in 200..299) {
                CoreLogger.d("PlaylistsClient", "Лайк снят (POST $removeUrl?track-ids=$cleanTrackId) -> статус ${response.status}")
                true
            } else {
                val pathUrl = "https://api.music.yandex.ru/users/$userId/likes/tracks/$cleanTrackId/remove"
                val pathResponse: HttpResponse = client.post(pathUrl) {
                    applyAuthHeaders()
                }
                CoreLogger.d("PlaylistsClient", "Фолбэк снятия лайка (POST $pathUrl) -> статус ${pathResponse.status}")
                pathResponse.status.value in 200..299
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка при снятии лайка: ${e.message}", e)
            try {
                val pathUrl = "https://api.music.yandex.ru/users/$userId/likes/tracks/$cleanTrackId/remove"
                val pathResponse: HttpResponse = client.post(pathUrl) {
                    applyAuthHeaders()
                }
                pathResponse.status.value in 200..299
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false
            }
        }
    }

    suspend fun dislikeTrack(trackIdWithAlbum: String): Boolean {
        val userId = context.getUserId()
        if (userId.isNullOrBlank()) {
            CoreLogger.e("PlaylistsClient", "Не удалось поставить дизлайк: userId неизвестен")
            return false
        }
        val cleanTrackId = trackIdWithAlbum.removePrefix("local:").substringBefore(":")
        val albumPart = trackIdWithAlbum.removePrefix("local:").substringAfter(":", "").toLongOrNull()
        val trackKey = if (albumPart != null && albumPart > 0) "$cleanTrackId:$albumPart" else cleanTrackId

        val url = "https://api.music.yandex.ru/users/$userId/dislikes/tracks/add"
        return try {
            val response: HttpResponse = client.post(url) {
                applyAuthHeaders()
                parameter("track-id", trackKey)
            }
            if (response.status.value in 200..299) {
                CoreLogger.d("PlaylistsClient", "Дизлайк отправлен (POST $url?track-id=$trackKey) -> статус ${response.status}")
                true
            } else {
                val fallbackResponse: HttpResponse = client.post(url) {
                    applyAuthHeaders()
                    parameter("track-id", cleanTrackId)
                }
                CoreLogger.d("PlaylistsClient", "Фолбэк дизлайка (POST $url?track-id=$cleanTrackId) -> статус ${fallbackResponse.status}")
                fallbackResponse.status.value in 200..299
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка при отправке дизлайка: ${e.message}", e)
            false
        }
    }

    suspend fun undislikeTrack(trackIdWithAlbum: String): Boolean {
        val userId = context.getUserId()
        if (userId.isNullOrBlank()) {
            CoreLogger.e("PlaylistsClient", "Не удалось снять дизлайк: userId неизвестен")
            return false
        }
        val cleanTrackId = trackIdWithAlbum.removePrefix("local:").substringBefore(":")
        val removeUrl = "https://api.music.yandex.ru/users/$userId/dislikes/tracks/remove"
        return try {
            val response: HttpResponse = client.post(removeUrl) {
                applyAuthHeaders()
                parameter("track-ids", cleanTrackId)
                parameter("track-id", cleanTrackId)
            }
            if (response.status.value in 200..299) {
                CoreLogger.d("PlaylistsClient", "Дизлайк снят (POST $removeUrl?track-ids=$cleanTrackId) -> статус ${response.status}")
                true
            } else {
                val pathUrl = "https://api.music.yandex.ru/users/$userId/dislikes/tracks/$cleanTrackId/remove"
                val pathResponse: HttpResponse = client.post(pathUrl) {
                    applyAuthHeaders()
                }
                CoreLogger.d("PlaylistsClient", "Фолбэк снятия дизлайка (POST $pathUrl) -> статус ${pathResponse.status}")
                pathResponse.status.value in 200..299
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка при снятии дизлайка: ${e.message}", e)
            try {
                val pathUrl = "https://api.music.yandex.ru/users/$userId/dislikes/tracks/$cleanTrackId/remove"
                val pathResponse: HttpResponse = client.post(pathUrl) {
                    applyAuthHeaders()
                }
                pathResponse.status.value in 200..299
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false
            }
        }
    }

    suspend fun getLikesPlaylistUuid(): String {
        val rawText: String = client.get(ApiUrls.LANDING_LIKES_URL) {
            applyAuthHeaders()
        }.bodyAsText()

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(rawText).jsonObject
        val result = root["result"]?.jsonObject
            ?: throw Exception("Нет поля 'result' в ответе landing-blocks")
        val playlist = result["playlist"]?.jsonObject
            ?: throw Exception("Нет поля 'playlist' в result. Ключи: ${result.keys}")
        val uuid = playlist["playlistUuid"]?.jsonPrimitive?.content
            ?: throw Exception("Нет поля 'playlistUuid' в playlist. Ключи: ${playlist.keys}")
        return uuid
    }

    suspend fun getPlaylistWithTracksByUuid(uuid: String): Pair<List<String>, List<FullTrackInfo>> {
        val rawText: String = client.get("${ApiUrls.PLAYLIST_BY_UUID_URL}/$uuid") {
            applyAuthHeaders()
            parameter("resumeStream", false)
            parameter("richTracks", true)
        }.bodyAsText()

        val root = playlistJson.parseToJsonElement(rawText).jsonObject
        val playlistObj = root["result"]?.jsonObject ?: root
        val tracksArray = playlistObj["tracks"]?.jsonArray
            ?: throw Exception("Нет поля 'tracks' в ответе playlist/$uuid. Ключи: ${playlistObj.keys}")

        val allIds = mutableListOf<String>()
        val richTracks = mutableListOf<FullTrackInfo>()

        for (elem in tracksArray) {
            val obj = elem.jsonObject
            val trackElem = obj["track"]
            val id = obj["id"]?.jsonPrimitive?.content
                ?: (trackElem as? JsonObject)?.get("id")?.jsonPrimitive?.content
            if (!id.isNullOrBlank()) {
                allIds.add(id)
            }
            if (trackElem is JsonObject) {
                try {
                    val fullTrack = playlistJson.decodeFromJsonElement(FullTrackInfo.serializer(), trackElem)
                    val effectiveId = if (fullTrack.id.isNotBlank()) fullTrack.id else (id ?: "")
                    if (effectiveId.isNotBlank()) {
                        richTracks.add(if (fullTrack.id.isBlank()) fullTrack.copy(id = effectiveId) else fullTrack)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    CoreLogger.e("PlaylistsClient", "Не удалось распарсить rich-трек: ${e.message}", e)
                }
            }
        }
        val rawTrackIds = playlistObj["trackIds"]?.jsonArray
        val allIdsFromTrackIds = rawTrackIds?.mapNotNull { elem ->
            when (elem) {
                is JsonPrimitive -> elem.content.takeIf { it.isNotBlank() }
                is JsonObject -> elem["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                else -> null
            }
        }
        val finalAllIds = if (!allIdsFromTrackIds.isNullOrEmpty()) allIdsFromTrackIds else allIds
        return Pair(finalAllIds, richTracks)
    }

    suspend fun getPlaylistTrackIdsByUuid(uuid: String): List<String> {
        val rawText: String = client.get("${ApiUrls.PLAYLIST_BY_UUID_URL}/$uuid") {
            applyAuthHeaders()
            parameter("resumeStream", false)
            parameter("richTracks", false)
        }.bodyAsText()

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(rawText).jsonObject
        val playlistObj = root["result"]?.jsonObject ?: root
        val tracks = playlistObj["tracks"]?.jsonArray
            ?: throw Exception("Нет поля 'tracks' в ответе playlist/$uuid. Ключи: ${playlistObj.keys}")
        return tracks.mapNotNull {
            it.jsonObject["id"]?.jsonPrimitive?.content
                ?: it.jsonObject["track"]?.jsonObject?.get("id")?.jsonPrimitive?.content
        }
    }

    suspend fun getPlaylistWithTracksByUidKind(uid: Long, kind: Long): Pair<List<String>, List<FullTrackInfo>> {
        val url = "https://api.music.yandex.ru/users/$uid/playlists/$kind"
        val rawText: String = client.get(url) {
            applyAuthHeaders()
            parameter("resumeStream", false)
            parameter("richTracks", true)
        }.bodyAsText()

        val root = playlistJson.parseToJsonElement(rawText).jsonObject
        val playlistObj = root["result"]?.jsonObject ?: root
        val tracksArray = playlistObj["tracks"]?.jsonArray
            ?: throw Exception("Нет поля 'tracks' в ответе $url. Ключи: ${playlistObj.keys}")

        val allIds = mutableListOf<String>()
        val richTracks = mutableListOf<FullTrackInfo>()

        for (elem in tracksArray) {
            val obj = elem.jsonObject
            val trackElem = obj["track"]
            val id = obj["id"]?.jsonPrimitive?.content
                ?: (trackElem as? JsonObject)?.get("id")?.jsonPrimitive?.content
            if (!id.isNullOrBlank()) {
                allIds.add(id)
            }
            if (trackElem is JsonObject) {
                try {
                    val fullTrack = playlistJson.decodeFromJsonElement(FullTrackInfo.serializer(), trackElem)
                    val effectiveId = if (fullTrack.id.isNotBlank()) fullTrack.id else (id ?: "")
                    if (effectiveId.isNotBlank()) {
                        richTracks.add(if (fullTrack.id.isBlank()) fullTrack.copy(id = effectiveId) else fullTrack)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    CoreLogger.e("PlaylistsClient", "Не удалось распарсить rich-трек: ${e.message}", e)
                }
            }
        }
        val rawTrackIds = playlistObj["trackIds"]?.jsonArray
        val allIdsFromTrackIds = rawTrackIds?.mapNotNull { elem ->
            when (elem) {
                is JsonPrimitive -> elem.content.takeIf { it.isNotBlank() }
                is JsonObject -> elem["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                else -> null
            }
        }
        val finalAllIds = if (!allIdsFromTrackIds.isNullOrEmpty()) allIdsFromTrackIds else allIds
        return Pair(finalAllIds, richTracks)
    }

    suspend fun getAlbumWithTracks(albumId: Long): Pair<List<String>, List<FullTrackInfo>> {
        val url = "https://api.music.yandex.ru/albums/$albumId/with-tracks"
        val rawText: String = client.get(url) {
            applyAuthHeaders()
        }.bodyAsText()

        val root = playlistJson.parseToJsonElement(rawText).jsonObject
        val albumObj = root["result"]?.jsonObject ?: root
        val volumesArray = albumObj["volumes"]?.jsonArray
        val directTracksArray = albumObj["tracks"]?.jsonArray
        val allTrackElements = mutableListOf<JsonObject>()

        if (volumesArray != null) {
            for (v in volumesArray) {
                (v as? JsonArray)?.forEach { elem ->
                    (elem as? JsonObject)?.let { allTrackElements.add(it) }
                }
            }
        } else if (directTracksArray != null) {
            for (elem in directTracksArray) {
                (elem as? JsonObject)?.let { allTrackElements.add(it) }
            }
        }

        val allIds = mutableListOf<String>()
        val richTracks = mutableListOf<FullTrackInfo>()

        for (obj in allTrackElements) {
            val trackObj = obj["track"] as? JsonObject ?: obj
            val id = trackObj["id"]?.jsonPrimitive?.content ?: obj["id"]?.jsonPrimitive?.content
            if (!id.isNullOrBlank()) {
                allIds.add(id)
            }
            try {
                val fullTrack = playlistJson.decodeFromJsonElement(FullTrackInfo.serializer(), trackObj)
                val effectiveId = if (fullTrack.id.isNotBlank()) fullTrack.id else (id ?: "")
                if (effectiveId.isNotBlank()) {
                    richTracks.add(if (fullTrack.id.isBlank()) fullTrack.copy(id = effectiveId) else fullTrack)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                CoreLogger.e("PlaylistsClient", "Не удалось распарсить трек альбома: ${e.message}", e)
            }
        }
        return Pair(allIds, richTracks)
    }

    suspend fun getPlaylistTrackIds(uid: Long, kind: Long): List<String> {
        val url = "https://api.music.yandex.ru/users/$uid/playlists/$kind"
        val rawText: String = client.get(url) {
            applyAuthHeaders()
            parameter("resumeStream", false)
            parameter("richTracks", false)
        }.bodyAsText()

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(rawText).jsonObject
        val playlistObj = root["result"]?.jsonObject ?: root
        val tracks = playlistObj["tracks"]?.jsonArray
            ?: throw Exception("Нет поля 'tracks' в ответе $url. Ключи: ${playlistObj.keys}")
        return tracks.mapNotNull {
            it.jsonObject["id"]?.jsonPrimitive?.content
                ?: it.jsonObject["track"]?.jsonObject?.get("id")?.jsonPrimitive?.content
        }
    }

    private suspend fun fetchJsonTextWithFallback(
        url: String,
        timeoutMs: Long = 8_000L,
        acceptLanguage: String = ApiSessionContext.ACCEPT_LANGUAGE_TRACK_METADATA
    ): String? {
        val candidates = if (url.contains("api.music.yandex.ru")) {
            listOf(url, url.replace("api.music.yandex.ru", "api.music.yandex.net"))
        } else {
            listOf(url)
        }
        for (candidate in candidates) {
            try {
                val response = client.get(candidate) {
                    applyAuthHeaders(acceptLanguage)
                    timeout { requestTimeoutMillis = timeoutMs }
                }
                if (response.status.isSuccess()) return response.bodyAsText()
                if (response.status.value !in 500..599) return null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
        return null
    }

    /**
     * 🎵 Получаем персональные плейлисты пользователя (Плейлист дня, Премьера, Дежавю и др.)
     * Запрашивается с русской локалью, чтобы заголовки и описания подборок приходили на русском.
     */
    suspend fun getPersonalPlaylists(): List<PersonalPlaylistItemData> = PersonalPlaylistLoader { url ->
        fetchJsonTextWithFallback(url, acceptLanguage = ApiSessionContext.ACCEPT_LANGUAGE_RU)
    }.load()

    /**
     * 🔥 Получаем витрину Яндекс Музыки: чарты, новые плейлисты и новые релизы.
     * Плейлисты и подборки запрашиваются на русском, а чарты и новые релизы — в международной локали для метаданных треков.
     */
    suspend fun getEditorialShowcase(): EditorialShowcaseData = EditorialShowcaseLoader { url ->
        fetchJsonTextWithFallback(url, acceptLanguage = EditorialShowcaseCatalog.acceptLanguageForUrl(url))
    }.load()

    suspend fun getChart(chartId: String = "russia"): ChartCollection? = EditorialShowcaseLoader { url ->
        fetchJsonTextWithFallback(url, acceptLanguage = EditorialShowcaseCatalog.acceptLanguageForUrl(url))
    }.loadChart(chartId)

    suspend fun getUserPlaylists(): List<PlaylistInfo> {
        val uid = context.getAccountUid() ?: context.cachedUserId ?: return emptyList()
        val url = "${ApiUrls.USER_PLAYLISTS_BASE_URL}/$uid/playlists/list"
        return try {
            val response: HttpResponse = client.get(url) {
                applyAuthHeaders(ApiSessionContext.ACCEPT_LANGUAGE_RU)
            }
            if (response.status.value !in 200..299) {
                CoreLogger.e("PlaylistsClient", "Ошибка получения пользовательских плейлистов: статус ${response.status}")
                return emptyList()
            }
            val rawText = response.bodyAsText()
            val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
            val root = json.parseToJsonElement(rawText).jsonObject
            val array = root["result"]?.jsonArray ?: return emptyList()
            array.mapNotNull { elem ->
                try {
                    val obj = elem.jsonObject
                    val ownerObj = obj["owner"]?.jsonObject
                    val pUid = obj["uid"]?.jsonPrimitive?.content?.toLongOrNull()
                        ?: ownerObj?.get("uid")?.jsonPrimitive?.content?.toLongOrNull()
                        ?: uid.toLongOrNull()
                        ?: 0L
                    val kind = obj["kind"]?.jsonPrimitive?.content?.toLongOrNull()
                    val title = obj["title"]?.jsonPrimitive?.content ?: "Без названия"
                    val description = obj["description"]?.jsonPrimitive?.content
                    val trackCount = obj["trackCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                    val uuid = obj["playlistUuid"]?.jsonPrimitive?.content
                    val coverObj = obj["cover"]?.jsonObject
                    val coverUri = coverObj?.get("uri")?.jsonPrimitive?.content
                    val revision = obj["revision"]?.jsonPrimitive?.content?.toIntOrNull()
                    PlaylistInfo(
                        uid = pUid,
                        title = title,
                        description = description,
                        trackCount = trackCount,
                        kind = kind,
                        playlistUuid = uuid,
                        coverUri = coverUri,
                        revision = revision
                    )
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    CoreLogger.e("PlaylistsClient", "Ошибка разбора плейлиста: ${e.message}", e)
                    null
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Исключение при получении плейлистов пользователя: ${e.message}", e)
            emptyList()
        }
    }

    suspend fun getPlaylistDetails(uid: Long, kind: Long): YandexPlaylistDetails? {
        val effectiveUid = if (uid > 0L) uid.toString() else (context.getAccountUid() ?: context.cachedUserId ?: uid.toString())
        val url = "${ApiUrls.USER_PLAYLISTS_BASE_URL}/$effectiveUid/playlists/$kind"
        return try {
            val response: HttpResponse = client.get(url) {
                applyAuthHeaders()
                parameter("resumeStream", false)
                parameter("richTracks", true)
            }
            if (response.status.value !in 200..299) {
                CoreLogger.e("PlaylistsClient", "Ошибка getPlaylistDetails $url: статус ${response.status}")
                return null
            }
            val rawText = response.bodyAsText()
            val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
            val root = json.parseToJsonElement(rawText).jsonObject
            val pObj = root["result"]?.jsonObject ?: root
            val revision = pObj["revision"]?.jsonPrimitive?.content?.toIntOrNull() ?: 1
            val trackCount = pObj["trackCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            val title = pObj["title"]?.jsonPrimitive?.content ?: "Плейлист"
            val tracksArray = pObj["tracks"]?.jsonArray ?: JsonArray(emptyList())
            val items = tracksArray.mapNotNull { elem ->
                try {
                    val obj = elem.jsonObject
                    val trackObj = obj["track"]?.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.content
                        ?: trackObj?.get("id")?.jsonPrimitive?.content
                        ?: return@mapNotNull null
                    val albumId = obj["albumId"]?.jsonPrimitive?.content?.toLongOrNull()
                        ?: trackObj?.get("albums")?.jsonArray?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content?.toLongOrNull()
                    val trackTitle = trackObj?.get("title")?.jsonPrimitive?.content ?: ""
                    val artistName = trackObj?.get("artists")?.jsonArray?.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.content ?: ""
                    YandexPlaylistTrackItem(
                        id = id,
                        albumId = albumId,
                        title = trackTitle,
                        artist = artistName
                    )
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    null
                }
            }
            YandexPlaylistDetails(
                uid = uid,
                kind = kind,
                title = title,
                revision = revision,
                trackCount = trackCount,
                tracks = items
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка getPlaylistDetails: ${e.message}", e)
            null
        }
    }

    suspend fun addTrackToPlaylist(kind: Long, trackId: String, albumId: Long? = null): Boolean {
        val uid = context.getAccountUid() ?: context.cachedUserId ?: return false
        val numericUid = uid.toLongOrNull() ?: 0L
        var cleanTrackId = trackId.removePrefix("local:")
        var resolvedAlbumId = albumId

        if (cleanTrackId.contains(":")) {
            val parts = cleanTrackId.split(":")
            cleanTrackId = parts[0]
            if (resolvedAlbumId == null || resolvedAlbumId <= 0L) {
                resolvedAlbumId = parts.getOrNull(1)?.toLongOrNull()
            }
        }

        if (cleanTrackId.toLongOrNull() != null && (resolvedAlbumId == null || resolvedAlbumId <= 0L)) {
            try {
                val sc = searchClient ?: SearchClient(context)
                val details = sc.getTracksDetails(listOf(cleanTrackId))
                val firstTrack = details.result.firstOrNull()
                resolvedAlbumId = firstTrack?.albums?.firstOrNull()?.id
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                CoreLogger.e("PlaylistsClient", "Не удалось получить albumId для трека $cleanTrackId: ${e.message}", e)
            }
        }

        val details = getPlaylistDetails(numericUid, kind)
        val revision = details?.revision ?: 1

        if (details != null && details.tracks.any { it.id == cleanTrackId }) {
            CoreLogger.d("PlaylistsClient", "Трек $cleanTrackId уже есть в плейлисте $kind")
            return true
        }

        val url = "${ApiUrls.USER_PLAYLISTS_BASE_URL}/$uid/playlists/$kind/change"
        val albumPart = if (resolvedAlbumId != null && resolvedAlbumId > 0L) """, "albumId": $resolvedAlbumId""" else ""
        val idValue = if (cleanTrackId.toLongOrNull() != null) cleanTrackId else "\"$cleanTrackId\""
        val diff = """[{"op": "insert", "at": 0, "tracks": [{"id": $idValue$albumPart}]}]"""
        CoreLogger.d("PlaylistsClient", "Добавление трека в плейлист $kind (rev: $revision, diff: $diff)")

        return try {
            val response: HttpResponse = client.submitForm(
                url = url,
                formParameters = Parameters.build {
                    append("kind", kind.toString())
                    append("revision", revision.toString())
                    append("diff", diff)
                }
            ) {
                applyAuthHeaders()
            }
            val body = response.bodyAsText()
            val status = response.status.value in 200..299
            CoreLogger.d("PlaylistsClient", "Ответ добавления в плейлист: ${response.status} ($body)")

            if (!status && body.contains("revision", ignoreCase = true)) {
                val freshDetails = getPlaylistDetails(numericUid, kind)
                val freshRevision = freshDetails?.revision
                if (freshRevision != null && freshRevision != revision) {
                    CoreLogger.d("PlaylistsClient", "Повторяем добавление с актуальной ревизией: $freshRevision")
                    val retryResp: HttpResponse = client.submitForm(
                        url = url,
                        formParameters = Parameters.build {
                            append("kind", kind.toString())
                            append("revision", freshRevision.toString())
                            append("diff", diff)
                        }
                    ) {
                        applyAuthHeaders()
                    }
                    val retryStatus = retryResp.status.value in 200..299
                    val retryBody = retryResp.bodyAsText()
                    CoreLogger.d("PlaylistsClient", "Ответ повторного добавления: ${retryResp.status} ($retryBody)")
                    return retryStatus
                }
            }
            status
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка добавления трека в плейлист: ${e.message}", e)
            false
        }
    }

    suspend fun removeTrackFromPlaylist(kind: Long, trackId: String): Boolean {
        val uid = context.getAccountUid() ?: context.cachedUserId ?: return false
        val numericUid = uid.toLongOrNull() ?: 0L
        val cleanTrackId = trackId.removePrefix("local:").substringBefore(":")

        val details = getPlaylistDetails(numericUid, kind) ?: return false
        val index = details.tracks.indexOfFirst { it.id == cleanTrackId }
        if (index < 0) {
            CoreLogger.w("PlaylistsClient", "Трек $cleanTrackId не найден в плейлисте $kind")
            return false
        }

        val url = "${ApiUrls.USER_PLAYLISTS_BASE_URL}/$uid/playlists/$kind/change"
        val diff = """[{"op": "delete", "from": $index, "to": ${index + 1}}]"""
        CoreLogger.d("PlaylistsClient", "Удаление трека $cleanTrackId (индекс $index) из плейлиста $kind (rev: ${details.revision}, diff: $diff)")

        return try {
            val response: HttpResponse = client.submitForm(
                url = url,
                formParameters = Parameters.build {
                    append("kind", kind.toString())
                    append("revision", details.revision.toString())
                    append("diff", diff)
                }
            ) {
                applyAuthHeaders()
            }
            val body = response.bodyAsText()
            val status = response.status.value in 200..299
            CoreLogger.d("PlaylistsClient", "Ответ удаления из плейлиста: ${response.status} ($body)")

            if (!status && body.contains("revision", ignoreCase = true)) {
                val freshDetails = getPlaylistDetails(numericUid, kind)
                val freshIndex = freshDetails?.tracks?.indexOfFirst { it.id == cleanTrackId } ?: -1
                val freshRev = freshDetails?.revision
                if (freshRev != null && freshIndex >= 0) {
                    CoreLogger.d("PlaylistsClient", "Повторяем удаление с ревизией $freshRev (индекс $freshIndex)")
                    val retryDiff = """[{"op": "delete", "from": $freshIndex, "to": ${freshIndex + 1}}]"""
                    val retryResp: HttpResponse = client.submitForm(
                        url = url,
                        formParameters = Parameters.build {
                            append("kind", kind.toString())
                            append("revision", freshRev.toString())
                            append("diff", retryDiff)
                        }
                    ) {
                        applyAuthHeaders()
                    }
                    val retryStatus = retryResp.status.value in 200..299
                    val retryBody = retryResp.bodyAsText()
                    CoreLogger.d("PlaylistsClient", "Ответ повторного удаления: ${retryResp.status} ($retryBody)")
                    return retryStatus
                }
            }
            status
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка удаления трека из плейлиста: ${e.message}", e)
            false
        }
    }

    suspend fun createPlaylist(title: String, visibility: String = "public"): PlaylistInfo? {
        val uid = context.getAccountUid() ?: context.cachedUserId ?: return null
        val cleanTitle = title.trim().ifBlank { "Новый плейлист" }
        val url = "${ApiUrls.USER_PLAYLISTS_BASE_URL}/$uid/playlists/create"
        CoreLogger.d("PlaylistsClient", "Создание плейлиста в аккаунте '$cleanTitle'")
        return try {
            val response: HttpResponse = client.submitForm(
                url = url,
                formParameters = Parameters.build {
                    append("title", cleanTitle)
                    append("visibility", visibility)
                }
            ) {
                applyAuthHeaders()
            }
            if (response.status.value !in 200..299) {
                CoreLogger.e("PlaylistsClient", "Ошибка создания плейлиста: статус ${response.status}")
                return null
            }
            val rawText = response.bodyAsText()
            val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
            val root = json.parseToJsonElement(rawText).jsonObject
            val obj = root["result"]?.jsonObject ?: return null
            val kind = obj["kind"]?.jsonPrimitive?.content?.toLongOrNull()
            val pTitle = obj["title"]?.jsonPrimitive?.content ?: cleanTitle
            val desc = obj["description"]?.jsonPrimitive?.content
            val uuid = obj["playlistUuid"]?.jsonPrimitive?.content
            val coverUri = obj["cover"]?.jsonObject?.get("uri")?.jsonPrimitive?.content
            val revision = obj["revision"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            PlaylistInfo(
                uid = uid.toLongOrNull() ?: 0L,
                title = pTitle,
                description = desc,
                trackCount = 0,
                kind = kind,
                playlistUuid = uuid,
                coverUri = coverUri,
                revision = revision
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка создания плейлиста: ${e.message}", e)
            null
        }
    }

    suspend fun renamePlaylist(kind: Long, newTitle: String, uid: Long? = null): PlaylistInfo? {
        val targetUid = (if (uid != null && uid > 0L) uid.toString() else null)
            ?: context.getAccountUid() ?: context.cachedUserId ?: return null
        val cleanTitle = newTitle.trim().ifBlank { "Плейлист" }
        val url = "${ApiUrls.USER_PLAYLISTS_BASE_URL}/$targetUid/playlists/$kind/name"
        CoreLogger.d("PlaylistsClient", "Переименование плейлиста $kind в '$cleanTitle' (uid: $targetUid)")
        return try {
            val response: HttpResponse = client.post(url) {
                parameter("value", cleanTitle)
                applyAuthHeaders()
            }
            if (response.status.value !in 200..299) {
                CoreLogger.e("PlaylistsClient", "Ошибка переименования плейлиста: статус ${response.status} (${response.bodyAsText()})")
                return null
            }
            val rawText = response.bodyAsText()
            CoreLogger.d("PlaylistsClient", "Ответ переименования плейлиста: $rawText")
            val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
            val root = json.parseToJsonElement(rawText).jsonObject
            val obj = root["result"]?.jsonObject ?: root
            val pKind = obj["kind"]?.jsonPrimitive?.content?.toLongOrNull() ?: kind
            val pTitle = obj["title"]?.jsonPrimitive?.content ?: cleanTitle
            val desc = obj["description"]?.jsonPrimitive?.content
            val uuid = obj["playlistUuid"]?.jsonPrimitive?.content
            val coverObj = obj["cover"]?.jsonObject
            val coverUri = coverObj?.get("uri")?.jsonPrimitive?.content
                ?: coverObj?.get("itemsUri")?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
                ?: obj["ogImage"]?.jsonPrimitive?.content
            val revision = obj["revision"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            val trackCount = obj["trackCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            val pUid = obj["uid"]?.jsonPrimitive?.content?.toLongOrNull()
                ?: targetUid.toLongOrNull()
                ?: 0L
            PlaylistInfo(
                uid = pUid,
                title = pTitle,
                description = desc,
                trackCount = trackCount,
                kind = pKind,
                playlistUuid = uuid,
                coverUri = coverUri,
                revision = revision
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            CoreLogger.e("PlaylistsClient", "Ошибка переименования плейлиста: ${e.message}", e)
            null
        }
    }

    suspend fun getHistoryTrackIds(): List<String> {
        val rawText: String = client.get(ApiUrls.HISTORY_URL) {
            applyAuthHeaders()
            parameter("fullModelsCount", 25)
        }.bodyAsText()

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(rawText).jsonObject
        val result = root["result"]?.jsonObject
            ?: throw Exception("Нет поля 'result' в ответе music-history")
        val historyTabs = result["historyTabs"]?.jsonArray
            ?: throw Exception("Нет поля 'historyTabs' в result")

        val trackIds = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (tab in historyTabs) {
            val items = tab.jsonObject["items"]?.jsonArray ?: continue
            for (item in items) {
                val tracks = item.jsonObject["tracks"]?.jsonArray ?: continue
                for (track in tracks) {
                    val trackId = track.jsonObject["data"]
                        ?.jsonObject?.get("itemId")
                        ?.jsonObject?.get("trackId")
                        ?.jsonPrimitive?.content ?: continue
                    if (seen.add(trackId)) {
                        trackIds.add(trackId)
                    }
                }
            }
        }
        return trackIds
    }

    /**
     * Возвращает пару (coverUri из inline fullModel если есть, firstTrackId для fallback-дозагрузки).
     */
    suspend fun getLatestHistoryPreview(): Pair<String?, String?> {
        val rawText: String = client.get(ApiUrls.HISTORY_URL) {
            applyAuthHeaders()
            parameter("fullModelsCount", 3)
        }.bodyAsText()

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(rawText).jsonObject
        val result = root["result"]?.jsonObject ?: return null to null
        val historyTabs = result["historyTabs"]?.jsonArray ?: return null to null

        var firstTrackId: String? = null
        for (tab in historyTabs) {
            val items = tab.jsonObject["items"]?.jsonArray ?: continue
            for (item in items) {
                val tracks = item.jsonObject["tracks"]?.jsonArray ?: continue
                for (track in tracks) {
                    val data = track.jsonObject["data"]?.jsonObject ?: continue
                    val fullModel = data["fullModel"]?.jsonObject
                    val cover = fullModel?.get("coverUri")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: fullModel?.get("ogImage")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: data["coverUri"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (cover != null) return cover to firstTrackId
                    if (firstTrackId == null) {
                        firstTrackId = data["itemId"]?.jsonObject?.get("trackId")?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                    }
                }
            }
        }
        return null to firstTrackId
    }
}
