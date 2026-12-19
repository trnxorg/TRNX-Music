package io.github.audiz.fckcensor

import io.github.audiz.core.PortableConcurrentSet
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.models.YandexTracksDetailsResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

// jsDelivr отклоняет main этого репозитория из-за общего лимита размера пакета.
// Снимок содержит все 21 аудиофайлы, перечисленные в extra.json на момент проверки.
private const val YMUC_TRACKS_REPO = "Mag1c3R/Yandex-Music-UnCensored-Tracks"
private const val YMUC_TRACKS_VERIFIED_COMMIT = "360827961c521cb45792cbbfc04553eb062483cd"

/**
 * Применение списка подмен к данным Яндекс Музыки.
 *
 * Две точки вызова (обе — в MusicRepository, см. интеграционный патч):
 *  - [applyTracks]   — после getTracksDetails(): метаданные треков;
 *  - [replacementStreamMeta] — в начале getTrackStreamMeta(): аудио без цензуры.
 */
object FckCensorSpoofer {

    /**
     * Подменяет метаданные треков в ответе API.
     * Копирует только затронутые поля, остальное — как есть. Не мутирует исходники.
     */
    fun applyTracks(resp: YandexTracksDetailsResponse): YandexTracksDetailsResponse {
        if (!FckCensorSettings.control.fck) return resp
        val snap = FckCensorStore.snapshot
        if (snap.isEmpty || resp.result.isEmpty()) return resp

        val patched = resp.result.map { track -> applyToTrack(track, snap) }
        return if (patched.any { it !== null }) {
            resp.copy(result = resp.result.mapIndexed { i, orig -> patched[i] ?: orig })
        } else resp
    }

    private fun applyToTrack(track: FullTrackInfo, snap: FckCensorSnapshot): FullTrackInfo? {
        val realId = realIdOf(track.id) ?: return null
        val patch = snap.tracks[realId] ?: return null

        var result = track
        var changed = false

        if (patch.title != null && patch.title != track.title) {
            result = result.copy(title = patch.title); changed = true
        }
        if (patch.version != null && patch.version != track.version) {
            result = result.copy(version = patch.version); changed = true
        }
        if (patch.coverUri != null && patch.coverUri != track.coverUri) {
            result = result.copy(coverUri = patch.coverUri); changed = true
        }
        if (patch.durationMs != null && patch.durationMs != track.durationMs) {
            result = result.copy(durationMs = patch.durationMs); changed = true
        }
        // available=false у зацензуренного/удалённого — подмена вернёт трек в доступные
        if (patch.available != null && patch.available != track.available) {
            result = result.copy(available = patch.available); changed = true
        }
        if (patch.artists.isNotEmpty()) {
            result = result.copy(
                artists = patch.artists.map { ref ->
                    FullArtistInfo(id = ref.id ?: 0L, name = ref.name)
                }
            )
            changed = true
        }

        return if (changed) result else null
    }

    /**
     * Если для трека есть незапикнутая версия — собирает [TrackStreamMeta] напрямую из
     * файла замены (без AES-CTR, без get-file-info). Иначе null — штатный путь.
     *
     * @param fetchSize HEAD/Range-запрос размера файла: url -> totalSizeBytes
     */
    /** ID треков, для которых следующий запрос — штатный поток Яндекса (один раз). */
    private val bypassOnceIds = PortableConcurrentSet<Long>()

    /**
     * После сбоя замены даёт шанс оригиналу: следующий [replacementStreamMeta]
     * для этого трека вернёт null (один раз).
     */
    fun bypassOnce(trackId: String?) {
        val id = realIdOf(trackId) ?: return
        bypassOnceIds.add(id)
    }

    /** Есть ли для трека подмена аудио (для логики «при сбое — сначала оригинал»). */
    fun hasReplacement(trackId: String?): Boolean {
        if (!FckCensorSettings.control.fck) return false
        val id = realIdOf(trackId) ?: return false
        return FckCensorStore.snapshot.audioReplacements.containsKey(id)
    }

    suspend fun replacementStreamMeta(
        trackId: String,
        fetchSize: suspend (String) -> Long?,
    ): TrackStreamMeta? {
        if (!FckCensorSettings.control.fck) return null
        val realId = realIdOf(trackId) ?: return null
        if (bypassOnceIds.remove(realId)) {
            // один шанс оригиналу Яндекса после сбоя замены
            return null
        }
        val repl = FckCensorStore.snapshot.audioReplacements[realId] ?: return null

        // Размер файла нужен плееру (totalSizeBytes); заодно проверяем доступность.
        // raw.githubusercontent блочится РКН периодически — пробуем зеркало jsdelivr.
        var chosenUrl: String? = null
        var size: Long? = null
        for (url in mirrorCandidates(repl.url)) {
            val s = try {
                fetchSize(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Повторяем только сетевое исключение; HTTP 403/404 (null) не задерживают
                // переход к независимому зеркалу того же файла.
                delay(200L)
                try {
                    fetchSize(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
            if (s != null && s > 0L) {
                chosenUrl = url
                size = s
                break
            }
        }
        // Не умеем определить размер — не подменяем, пусть играет штатный поток.
        if (size == null || chosenUrl == null) return null

        return TrackStreamMeta(
            directUrl = chosenUrl,
            aesKey = ByteArray(0),
            codec = "mp3",
            bitrate = null,
            totalSizeBytes = size,
            encrypted = false,
            sourceId = "fck:$realId",
        )
    }

    /** "63104735" или "63104735:1234567" -> 63104735 */
    fun realIdOf(trackId: String?): Long? =
        trackId?.substringBefore(':')?.toLongOrNull()

    /**
     * Варианты URL файла замены: оригинал, затем jsdelivr-зеркало
     * (raw.githubusercontent.com/<user>/<repo>/refs/heads/<branch>/<path> ->
     * cdn.jsdelivr.net/gh/<user>/<repo>@<branch>/<path>).
     */
    internal fun mirrorCandidates(url: String): List<String> {
        val raw = "raw.githubusercontent.com/"
        val idx = url.indexOf(raw)
        if (idx < 0) return listOf(url)
        val rest = url.substring(idx + raw.length) // <user>/<repo>/refs/heads/<branch>/<path>
        val parts = rest.split('/', limit = 5)
        if (parts.size < 5 || parts[2] != "refs" || parts[3] != "heads") return listOf(url)
        val repo = "${parts[0]}/${parts[1]}"
        val ref = parts[4].substringBefore('/')
        val path = parts[4].substringAfter('/', "")
        val mirror = "https://cdn.jsdelivr.net/gh/$repo@$ref/$path"
        val mirrors = mutableListOf(mirror)
        if (repo == YMUC_TRACKS_REPO && ref == "main") {
            mirrors += "https://cdn.jsdelivr.net/gh/$repo@$YMUC_TRACKS_VERIFIED_COMMIT/$path"
        }
        // Сначала доступные без VPN CDN, raw GitHub — только резерв.
        return mirrors + url
    }
}
