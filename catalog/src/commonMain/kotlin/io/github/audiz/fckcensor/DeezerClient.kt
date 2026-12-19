package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Клиент публичного API Deezer (api.deezer.com) — каталог-«рефризер»:
 * там лежат треки без цензуры, в том числе те, которых нет на Яндекс Музыке.
 *
 * Авторизация не нужна: поиск и метаданные открыты. Аудио напрямую не берём
 * (30-секундные превью не подходят) — Deezer используется как ИСТОЧНИК
 * МЕТАДАННЫХ, а сам трек потом резолвится через [YtmFallback] на YouTube
 * с приоритетом версий «без цензуры».
 *
 * ID треков из Deezer помечаются префиксом `dz:`, чтобы плеер не пытался
 * отдать их Яндексу, а сразу шёл в цепочку расцензуривания.
 */
object DeezerClient {

    const val ID_PREFIX = "dz:"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client: HttpClient get() = io.github.audiz.network.CatalogNetwork.deezer

    data class DeezerTrack(
        val id: Long,
        val title: String,
        val durationSec: Long,
        val artistName: String,
        val albumTitle: String?,
        val coverUrl: String?,
        /** 30-секундное превью (всё, что Deezer отдаёт без аккаунта). */
        val previewUrl: String? = null,
        /** Метка Deezer explicit_lyrics: трек СОДЕРЖИТ ненормативную лирику
         *  (т.е. оригинал нецензурный). Используется оракулом цензуры:
         *  если Deezer помечает трек explicit, а копия в Яндексе такой
         *  пометки не имеет — Яндекс, скорее всего, крутит зацензуренную
         *  версию молча. */
        val explicitLyrics: Boolean = false,
    )

    data class DeezerArtist(
        val id: Long,
        val name: String,
        val pictureUrl: String?,
        val nbFans: Long = 0,
    )

    data class DeezerAlbum(
        val id: Long,
        val title: String,
        val coverUrl: String?,
        val artistName: String?,
        val nbTracks: Int = 0,
        val releaseDate: String? = null,
        /** record_type Deezer: album | single | ep | compile (null — неизвестно). */
        val recordType: String? = null,
    )

    fun isDeezerTrackId(id: String?): Boolean =
        id?.removePrefix("local:")?.startsWith(ID_PREFIX) == true

    /** Числовой id трека Deezer из строкового «dz:<id>» (null — не deezer-id). */
    fun deezerIdOf(trackId: String?): Long? {
        val clean = trackId?.removePrefix("local:") ?: return null
        if (!clean.startsWith(ID_PREFIX)) return null
        return clean.removePrefix(ID_PREFIX).substringBefore(':').toLongOrNull()
    }

    /**
     * Поиск треков в Deezer. Возвращает до [limit] карточек; при любой
     * сетевой ошибке — пустой список (вкладка просто покажет «пусто»).
     */
    suspend fun searchTracks(query: String, limit: Int = 50): List<DeezerTrack> {
        return try {
            searchTracksChecked(query, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoreLogger.d("DeezerClient", "Поиск Deezer не удался: ${e.message}")
            emptyList()
        }
    }

    suspend fun searchTracksChecked(query: String, limit: Int): List<DeezerTrack> {
        if (query.isBlank()) return emptyList()
        val response = client.get("https://api.deezer.com/search") {
            parameter("q", query)
            parameter("limit", limit)
            header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
        }
        check(response.status.value in 200..299) { "Deezer HTTP ${response.status.value}" }
        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val data = root["data"]?.jsonArray ?: error("Deezer не вернул каталог")
        return data.mapNotNull { el ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val artist = obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content?.trim().orEmpty()
            val albumObj = obj["album"]?.jsonObject
            DeezerTrack(
                id = id,
                title = title,
                durationSec = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                artistName = artist,
                albumTitle = albumObj?.get("title")?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() },
                coverUrl = albumObj?.get("cover_medium")?.jsonPrimitive?.content
                    ?: albumObj?.get("cover")?.jsonPrimitive?.content,
                explicitLyrics = obj["explicit_lyrics"]?.jsonPrimitive?.let {
                    it.content.equals("true", ignoreCase = true)
                } ?: false,
            )
        }.distinctBy { it.id }
    }

    suspend fun searchArtists(query: String, limit: Int = 25): List<DeezerArtist> =
        searchEntries("artist", query, limit, ::parseArtist).distinctBy { it.id }

    suspend fun searchAlbums(query: String, limit: Int = 25): List<DeezerAlbum> =
        searchEntries("album", query, limit) { parseAlbum(it, fallbackArtist = null) }
            .filter { it.id > 0L }.distinctBy { it.id }

    private suspend fun <T : Any> searchEntries(
        type: String,
        query: String,
        limit: Int,
        parse: (JsonObject) -> T?,
    ): List<T> {
        if (query.isBlank()) return emptyList()
        val root = getJson("https://api.deezer.com/search/$type", limit, query = query)
        val rows = root?.get("data") as? JsonArray ?: return emptyList()
        return rows.mapNotNull { row -> runCatching { parse(row.jsonObject) }.getOrNull() }
    }

    suspend fun artistRadio(artistId: Long, limit: Int = 20): List<DeezerTrack> {
        if (artistId <= 0L) return emptyList()
        val root = getJson("https://api.deezer.com/artist/$artistId/radio", limit.coerceIn(1, 40))
        return parseRadio(root)
    }

    internal fun parseRadio(root: JsonObject?): List<DeezerTrack> =
        (root?.get("data") as? JsonArray).orEmpty().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            runCatching {
                if (obj["readable"]?.jsonPrimitive?.content == "false") null
                else parseTrack(obj)?.takeIf { it.id > 0L && it.artistName.isNotBlank() }
            }.getOrNull()
        }.distinctBy { it.id }

    /** Топ-треки исполнителя (/artist/{id}/top). */
    suspend fun getArtistTopTracks(artistId: Long, limit: Int = 50): List<DeezerTrack> {
        val root = getJson("https://api.deezer.com/artist/$artistId/top", limit) ?: return emptyList()
        val data = root["data"]?.jsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            runCatching { el.jsonObject }.getOrNull()?.let { parseTrack(it) }
        }.distinctBy { it.id }
    }

    /** Карточка одного трека (/track/{id}) — для починки записей без метаданных
     *  и для «Оригинала Deezer» (30-секундного превью). */
    suspend fun getTrack(trackId: Long): DeezerTrack? {
        if (trackId <= 0L) return null
        val root = getJson("https://api.deezer.com/track/$trackId", null) ?: return null
        return runCatching { parseTrack(root) }.getOrNull()
    }

    /** Карточка исполнителя (/artist/{id}) — нужна для обложки (picture_medium),
     * которой нет ни в топ-треках, ни в списке альбомов. */
    suspend fun getArtist(artistId: Long): DeezerArtist? {
        val root = getJson("https://api.deezer.com/artist/$artistId", null) ?: return null
        return runCatching { parseArtist(root) }.getOrNull()
    }

    /** Альбомы исполнителя (/artist/{id}/albums). */
    suspend fun getArtistAlbums(artistId: Long, limit: Int = 100): List<DeezerAlbum> {
        val root = getJson("https://api.deezer.com/artist/$artistId/albums", limit) ?: return emptyList()
        val data = root["data"]?.jsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            runCatching { el.jsonObject }.getOrNull()?.let { parseAlbum(it, fallbackArtist = null) }
        }.distinctBy { it.id }
    }

    /**
     * ВСЕ альбомы исполнителя с пагинацией (?index=): Deezer отдаёт максимум
     * ~100 за страницу и сигнализирует продолжение полем «next».
     */
    suspend fun getArtistAlbumsAll(artistId: Long, maxPages: Int = 5): List<DeezerAlbum> {
        val out = LinkedHashMap<Long, DeezerAlbum>()
        var index = 0
        repeat(maxPages) {
            val root = getJson("https://api.deezer.com/artist/$artistId/albums", 100, index)
                ?: return out.values.toList()
            val data = root["data"]?.jsonArray ?: return out.values.toList()
            data.forEach { el ->
                runCatching { el.jsonObject }.getOrNull()
                    ?.let { parseAlbum(it, fallbackArtist = null) }
                    ?.let { a -> out.putIfAbsent(a.id, a) }
            }
            if (root["next"] == null || data.size < 100) return out.values.toList()
            index += 100
        }
        return out.values.toList()
    }

    /**
     * ВСЕ треки исполнителя: полная дискография (альбомы → трек-листы).
     * Deezer не имеет метода «все треки артиста», топ — это только верхние N.
     * Альбомы сортируются по дате релиза (новые сверху), треки внутри альбома —
     * в порядке трек-листа. Дубликаты (синглы, делюксы) отсеиваются по id.
     * Трек-листы тянем параллельно (до 4 одновременно), но отдаём партиями
     * строго в порядке альбомов: [onBatch] вызывается по мере готовности.
     */
    suspend fun getArtistAllTracks(
        artistId: Long,
        onBatch: suspend (List<DeezerTrack>) -> Unit = {},
    ): List<DeezerTrack> {
        // Порядок как в Deezer: сначала альбомы (новые сверху), затем
        // синглы/EP/сборники (тоже новые сверху). recordType == null
        // (старые кэши/неизвестно) считаем альбомом.
        val all = getArtistAlbumsAll(artistId)
        val albums = orderAlbumsLikeDeezer(all)
        if (albums.isEmpty()) return emptyList()
        val seen = HashSet<Long>()
        val out = ArrayList<DeezerTrack>()
        val slots = Semaphore(4)
        coroutineScope {
            val deferreds = albums.map { album ->
                async {
                    slots.withPermit {
                        runCatching { getAlbum(album.id) }.getOrNull()
                    }
                }
            }
            for (d in deferreds) {
                val res = d.await() ?: continue
                val (album, tracks) = res
                val fresh = tracks.filter { seen.add(it.id) }.map { t ->
                    // У треков из трек-листа артист может отсутствовать — подставляем альбомного
                    if (t.artistName.isBlank() && !album.artistName.isNullOrBlank())
                        t.copy(artistName = album.artistName) else t
                }
                if (fresh.isNotEmpty()) {
                    out.addAll(fresh)
                    runCatching { onBatch(fresh) }
                }
            }
        }
        return out
    }

    /**
     * Порядок релизов как в приложении Deezer: секция «Альбомы» (по дате
     * убыв.), затем «Синглы и EP» (по дате убыв.). Неизвестный recordType
     * относим к альбомам.
     */
    fun orderAlbumsLikeDeezer(albums: List<DeezerAlbum>): List<DeezerAlbum> {
        val byDateDesc = compareByDescending<DeezerAlbum> { it.releaseDate ?: "" }
        val (full, rest) = albums.partition { it.recordType == null || it.recordType == "album" }
        return full.sortedWith(byDateDesc) + rest.sortedWith(byDateDesc)
    }

    /** Альбом с трек-листом (/album/{id}). */
    suspend fun getAlbum(albumId: Long): Pair<DeezerAlbum, List<DeezerTrack>>? {
        val root = getJson("https://api.deezer.com/album/$albumId", null) ?: return null
        val artistName = root["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content?.trim()
        val album = DeezerAlbum(
            id = albumId,
            title = root["title"]?.jsonPrimitive?.content?.trim().orEmpty(),
            coverUrl = root["cover_medium"]?.jsonPrimitive?.content
                ?: root["cover"]?.jsonPrimitive?.content,
            artistName = artistName,
            nbTracks = root["nb_tracks"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0,
            releaseDate = root["release_date"]?.jsonPrimitive?.content,
            recordType = root["record_type"]?.jsonPrimitive?.content,
        )
        val firstPage = root["tracks"]?.jsonObject ?: return album to emptyList()
        val tracks = LinkedHashMap<Long, DeezerTrack>()
        val visitedPages = HashSet<String>()
        var page = firstPage
        var nextPage: String? = null
        var pageCount = 0
        while (true) {
            val (parsed, next) = parseAlbumTrackPage(
                page,
                fallbackArtist = artistName,
                fallbackCover = album.coverUrl,
                fallbackAlbumTitle = album.title,
            )
            parsed.forEach { tracks.putIfAbsent(it.id, it) }
            nextPage = next
            if (nextPage.isNullOrBlank()) break
            if (!visitedPages.add(nextPage!!) || ++pageCount >= 40) {
                CoreLogger.d("DeezerClient", "Пагинация альбома $albumId зациклилась или превысила 40 страниц")
                return null
            }
            // Частичный список нельзя возвращать как полный: именно он потом
            // попадает в кнопку «Скачать весь альбом».
            page = getJson(nextPage!!, null) ?: return null
        }
        if (album.nbTracks > tracks.size) {
            CoreLogger.d("DeezerClient", "Альбом $albumId: API заявляет ${album.nbTracks}, доступно ${tracks.size}")
        }
        return album to tracks.values.toList()
    }

    internal fun parseAlbumTrackPage(
        page: kotlinx.serialization.json.JsonObject,
        fallbackArtist: String?,
        fallbackCover: String?,
        fallbackAlbumTitle: String?,
    ): Pair<List<DeezerTrack>, String?> {
        val tracks = page["data"]?.jsonArray?.mapNotNull { el ->
            runCatching { el.jsonObject }.getOrNull()?.let { obj ->
                parseTrack(obj, fallbackArtist, fallbackCover, fallbackAlbumTitle)
            }
        } ?: emptyList()
        val next = runCatching { page["next"]?.jsonPrimitive?.content }.getOrNull()
            ?.takeIf { it.startsWith("https://api.deezer.com/") }
        return tracks to next
    }

    private suspend fun getJson(
        url: String,
        limit: Int?,
        index: Int? = null,
        query: String? = null,
    ): JsonObject? {
        return try {
            val response = client.get(url) {
                if (query != null) parameter("q", query)
                if (limit != null) parameter("limit", limit)
                if (index != null && index > 0) parameter("index", index)
                header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            }
            if (response.status.value !in 200..299) {
                CoreLogger.d("DeezerClient", "Deezer HTTP ${response.status.value} для $url")
                return null
            }
            json.parseToJsonElement(response.bodyAsText()).jsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoreLogger.d("DeezerClient", "Deezer запрос не удался ($url): ${e.message}")
            null
        }
    }

    private fun parseArtist(obj: kotlinx.serialization.json.JsonObject): DeezerArtist? {
        val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return null
        val name = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (name.isBlank()) return null
        return DeezerArtist(
            id = id,
            name = name,
            pictureUrl = obj["picture_medium"]?.jsonPrimitive?.content
                ?: obj["picture"]?.jsonPrimitive?.content,
            nbFans = obj["nb_fan"]?.jsonPrimitive?.longOrNull ?: 0,
        )
    }

    private fun parseAlbum(obj: kotlinx.serialization.json.JsonObject, fallbackArtist: String?): DeezerAlbum? {
        val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return null
        val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (title.isBlank()) return null
        return DeezerAlbum(
            id = id,
            title = title,
            coverUrl = obj["cover_medium"]?.jsonPrimitive?.content
                ?: obj["cover"]?.jsonPrimitive?.content,
            artistName = obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content?.trim()
                ?: fallbackArtist,
            nbTracks = obj["nb_tracks"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0,
            releaseDate = obj["release_date"]?.jsonPrimitive?.content,
            recordType = obj["record_type"]?.jsonPrimitive?.content,
        )
    }

    private fun parseTrack(
        obj: kotlinx.serialization.json.JsonObject,
        fallbackArtist: String? = null,
        fallbackCover: String? = null,
        fallbackAlbumTitle: String? = null,
    ): DeezerTrack? {
        val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return null
        val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (title.isBlank()) return null
        val albumObj = obj["album"]?.jsonObject
        return DeezerTrack(
            id = id,
            title = title,
            durationSec = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
            artistName = obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content?.trim()
                ?: fallbackArtist.orEmpty(),
            albumTitle = albumObj?.get("title")?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
                ?: fallbackAlbumTitle,
            coverUrl = albumObj?.get("cover_medium")?.jsonPrimitive?.content
                ?: albumObj?.get("cover")?.jsonPrimitive?.content
                ?: fallbackCover,
            previewUrl = obj["preview"]?.jsonPrimitive?.content?.takeIf { it.startsWith("http") },
            explicitLyrics = obj["explicit_lyrics"]?.jsonPrimitive?.let {
                it.content.equals("true", ignoreCase = true)
            } ?: false,
        )
    }
}
