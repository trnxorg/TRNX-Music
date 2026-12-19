package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.github.audiz.core.PortableConcurrentSet
import io.github.audiz.core.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Загрузчик и хранилище списка автоматических подмен FckCensorData.
 *
 * - Зеркала: raw.githubusercontent → cdn.jsdelivr (обход блокировок РКН) → локальный кэш.
 * - Автообновление раз в 12 часов (как в оригинальном аддоне FckCensor).
 * - Снапшоты неизменяемы, замена атомарная; чтение — O(1) map lookup, thread-safe.
 *
 * Сетевой доступ инжектируется ([getBytes]), чтобы модуль не зависел от конкретного HTTP-клиента
 * YamSync (см. адаптер на Ktor в интеграционном патче).
 */
object FckCensorStore {

    // Версия совместимости с форматом данных FckCensor (list_v2). Модуль реализует
    // формат v2 полностью (метаданные + аудио), поэтому заявляем уровень аддона 2.1.x.
    const val MODULE_VERSION = "2.1.2"
    const val DATA_REPO = "Hazzz895/FckCensorData"

    /** Второй архив подмен: S4YN3X/FkCensorData (из F_ckCensor). */
    const val DATA_REPO_2 = "S4YN3X/FkCensorData"

    /** Актуальный распределённый каталог F_ckCensor: list_v2 + 22 хранилища аудио. */
    const val DATA_REPO_3 = "fcensor-data/FkCensorData"

    /** Независимые дополнительные MP3, отсутствующие в основном каталоге. */
    const val DATA_REPO_4 = "seuyh/FckCensorDataAdditional"
    const val DATA_REPO_5 = "Mag1c3R/Yandex-Music-UnCensored-Data"

    // Группы независимы и загружаются параллельно. Внутри группы сначала CDN,
    // затем raw GitHub. При одинаковом ID побеждает более поздняя группа:
    // актуальный fcensor-data имеет приоритет над старыми снимками и дополнениями.
    private val LIST_MIRROR_GROUPS = listOf(
        listOf(
            "https://cdn.jsdelivr.net/gh/$DATA_REPO@main/list_v2.json",
            "https://huggingface.co/datasets/Hazzz895/fckcensordata/resolve/main/list_v2.json",
            "https://raw.githubusercontent.com/$DATA_REPO/main/list_v2.json",
        ),
        listOf(
            "https://cdn.jsdelivr.net/gh/$DATA_REPO_2@main/list_v2.json",
            "https://huggingface.co/datasets/S4YN3X/fkcensordata/resolve/main/list_v2.json",
            "https://raw.githubusercontent.com/$DATA_REPO_2/main/list_v2.json",
        ),
        listOf(
            // extra.json — только 21 запись с реальным MP3. Общий index.json
            // содержит pending_review без доказанного аудио и здесь не используется.
            "https://cdn.jsdelivr.net/gh/$DATA_REPO_5@main/extra.json",
            "https://raw.githubusercontent.com/$DATA_REPO_5/main/extra.json",
        ),
        listOf(
            "https://cdn.jsdelivr.net/gh/$DATA_REPO_4@main/list_v2.json",
            "https://raw.githubusercontent.com/$DATA_REPO_4/main/list_v2.json",
        ),
        listOf(
            "https://cdn.jsdelivr.net/gh/$DATA_REPO_3@main/list_v2.json",
            "https://raw.githubusercontent.com/$DATA_REPO_3/main/list_v2.json",
        ),
    )

    /** Зеркала для файлов замены аудио (tracks/<id>). Первое рабочее запоминается на сессию. */
    private val AUDIO_MIRRORS = listOf(
        "https://cdn.jsdelivr.net/gh/$DATA_REPO@main/tracks/",
        "https://raw.githubusercontent.com/$DATA_REPO/main/tracks/",
    )

    private val json = Json { ignoreUnknownKeys = true }

    // @kotlin.concurrent.Volatile: чтение/запись ссылки атомарны, свежий снапшот виден всем потокам
    @kotlin.concurrent.Volatile
    private var snapshotValue: FckCensorSnapshot = FckCensorSnapshot.EMPTY

    /** Актуальный снапшот. Никогда не null. */
    val snapshot: FckCensorSnapshot get() = snapshotValue

    private val loadMutex = Mutex()
    private var getBytes: (suspend (String) -> ByteArray)? = null
    private var cache: FckCensorCache? = null
    private var cacheLoaded = false
    private var cachedGroups = MutableList<FckCensorRemoteList?>(LIST_MIRROR_GROUPS.size) { null }
    private var legacyCache: FckCensorRemoteList? = null

    /** Краткий статус каждой независимой базы после последнего обновления. */
    @kotlin.concurrent.Volatile
    var lastCatalogReport: String = ""
        private set

    @Serializable
    private data class CachedCatalogs(
        val groups: List<FckCensorRemoteList?> = emptyList(),
        // Старый объединённый кэш сохраняется, пока каждая группа хотя бы раз
        // не загружена отдельно. Это исключает уменьшение базы при миграции.
        val legacy: FckCensorRemoteList? = null,
    )

    private data class LoadedCatalog(
        val list: FckCensorRemoteList?,
        val report: String,
    )

    /** Интервал автообновления, мс. */
    private const val REFRESH_PERIOD_MS = 12L * 60 * 60 * 1000

    /**
     * @param getBytes загрузка URL в байты (Ktor-адаптер предоставляется при интеграции)
     * @param cache необязательный дисковый кэш последней успешной версии списка
     */
    fun init(getBytes: suspend (String) -> ByteArray, cache: FckCensorCache? = null) {
        this.getBytes = getBytes
        this.cache = cache
        cacheLoaded = false
        cachedGroups = MutableList(LIST_MIRROR_GROUPS.size) { null }
        legacyCache = null
        lastCatalogReport = ""
    }

    /** Запуск периодического обновления. Вызывать один раз на старте приложения. */
    fun startAutoRefresh(scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                if (FckCensorSettings.control.fck) tryRefresh()
                delay(REFRESH_PERIOD_MS)
            }
        }
    }

    /** Принудительное обновление списка (кнопка «Обновить» в настройках). true = успех. */
    suspend fun refreshNow(): Boolean = tryRefresh(forceNetwork = true)

    private suspend fun tryRefresh(forceNetwork: Boolean = false): Boolean {
        val fetch = getBytes ?: return false
        if (!loadMutex.tryLock()) return false // идёт другая загрузка
        try {
            // 1. Сначала мгновенно поднимаем кэш. Новый формат хранит каждую
            // группу отдельно; старый merged JSON остаётся last-good снимком.
            if (!cacheLoaded) {
                val cached = cache?.read()?.let { bytes ->
                    runCatching {
                        json.decodeFromString(CachedCatalogs.serializer(), bytes.decodeToString())
                    }.getOrNull()?.takeIf { it.groups.isNotEmpty() || it.legacy != null }
                        ?: CachedCatalogs(legacy = runCatching { parse(bytes) }.getOrNull())
                }
                cachedGroups = MutableList(LIST_MIRROR_GROUPS.size) { index ->
                    cached?.groups?.getOrNull(index)
                }
                legacyCache = cached?.legacy
                cacheLoaded = true
                val complete = cachedGroups.all { it != null }
                val cachedList = if (legacyCache != null && !complete) {
                    legacyCache
                } else {
                    FckCensorRemoteList(cachedGroups.filterNotNull().flatMap { it.sources })
                }
                if (!cachedList?.sources.isNullOrEmpty()) install(cachedList!!)
            }

            suspend fun loadFirst(repo: String, mirrors: List<String>): LoadedCatalog {
                var problem = "нет ответа"
                for (mirror in mirrors) {
                    val host = mirror.substringAfter("://").substringBefore('/')
                    repeat(2) { attempt ->
                        try {
                            val parsed = parse(fetch(mirror))
                            if (parsed.sources.isEmpty()) throw IllegalStateException("пустой sources")
                            val audioCount = parsed.sources.sumOf { source ->
                                source.tracksStorages.sumOf { it.trackIds.size + it.tracks.size }
                            }
                            return LoadedCatalog(
                                parsed,
                                "$repo: ${parsed.sources.size} ист., $audioCount аудио-ID ($host)",
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            problem = (e.message ?: e::class.simpleName ?: "ошибка сети")
                                .replace(Regex("\\s+"), " ").take(100)
                            if (attempt == 0) delay(200L)
                        }
                    }
                }
                return LoadedCatalog(null, "$repo: $problem")
            }

            // Все группы независимы. Два коротких захода на каждое зеркало
            // сглаживают частичные сбои VPN/CDN, не блокируя остальные базы.
            val loaded = coroutineScope {
                val repos = listOf(DATA_REPO, DATA_REPO_2, DATA_REPO_5, DATA_REPO_4, DATA_REPO_3)
                LIST_MIRROR_GROUPS.mapIndexed { index, mirrors ->
                    async { loadFirst(repos[index], mirrors) }
                }.map { it.await() }
            }
            var anyNetworkSuccess = false
            loaded.forEachIndexed { index, result ->
                result.list?.let {
                    cachedGroups[index] = it
                    anyNetworkSuccess = true
                }
            }
            lastCatalogReport = loaded.joinToString("\n") { it.report }
            CoreLogger.d("FckCensorStore", lastCatalogReport)

            val complete = cachedGroups.all { it != null }
            // При обновлении со старого merged-кэша не заменяем полный каталог
            // неполным набором групп. Успешные группы уже сохранены отдельно;
            // после первого полного набора дальше работают независимо.
            if (legacyCache != null && !complete) {
                legacyCache?.let { install(it) }
                persistCatalogs()
                return anyNetworkSuccess
            }

            val merged = FckCensorRemoteList(cachedGroups.filterNotNull().flatMap { it.sources })
            if (merged.sources.isNotEmpty()) {
                install(merged)
                legacyCache = null
                persistCatalogs()
            }
            return anyNetworkSuccess
        } finally {
            loadMutex.unlock()
        }
    }

    private suspend fun persistCatalogs() {
        val currentCache = cache ?: return
        val payload = CachedCatalogs(groups = cachedGroups, legacy = legacyCache)
        try {
            currentCache.write(json.encodeToString(CachedCatalogs.serializer(), payload).encodeToByteArray())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoreLogger.d("FckCensorStore", "Не удалось сохранить кэш каталогов: ${e.message}")
        }
    }

    /** Все ID треков, которые FckCensorData знает как цензурируемые (для детектора в YtmFallback). */
    private val knownCensoredIds = PortableConcurrentSet<Long>()

    fun isKnownCensored(realId: String): Boolean {
        val id = realId.toLongOrNull() ?: return false
        return knownCensoredIds.contains(id)
    }

    private fun install(list: FckCensorRemoteList) {
        val mergedTracks = HashMap<Long, FckCensorTrackPatch>()
        val mergedAlbums = HashMap<Long, FckCensorAlbumPatch>()
        val mergedArtists = HashMap<Long, FckCensorArtistPatch>()
        val mergedAudio = HashMap<Long, FckAudioReplacement>()
        val censored = HashSet<Long>()

        for (source in list.sources) {
            if (!versionSatisfies(source.supportedVersions)) continue

            for ((key, patch) in source.tracks) key.toLongOrNull()?.let {
                mergedTracks[it] = patch
                censored.add(it)
            }
            for ((key, patch) in source.albums) key.toLongOrNull()?.let { mergedAlbums[it] = patch }
            for ((key, patch) in source.artists) key.toLongOrNull()?.let { mergedArtists[it] = patch }

            for (storage in source.tracksStorages) {
                val template = storage.urlTemplate ?: continue
                for (item in storage.trackIds) {
                    mergedAudio[item.id] = FckAudioReplacement(
                        url = resolveTemplate(template, item.id),
                        durationMs = item.durationMs,
                    )
                    censored.add(item.id)
                }
                for ((trackKey, repl) in storage.tracks) {
                    val id = trackKey.substringBefore(':').toLongOrNull() ?: continue
                    val rawUrl = repl.url ?: continue
                    mergedAudio[id] = FckAudioReplacement(
                        url = resolveStorageUrl(template, rawUrl),
                        durationMs = repl.durationMs,
                    )
                    censored.add(id)
                }
            }
        }

        knownCensoredIds.clear()
        knownCensoredIds.addAll(censored)

        snapshotValue = FckCensorSnapshot(
            version = currentTimeMillis(),
            tracks = mergedTracks,
            albums = mergedAlbums,
            artists = mergedArtists,
            audioReplacements = mergedAudio,
        )
    }

    private fun parse(bytes: ByteArray): FckCensorRemoteList =
        json.decodeFromString(FckCensorRemoteList.serializer(), bytes.decodeToString())

    /** "avatars.yandex.net/.../%%" + 200 -> подставленный размер; URL без схемы → https. */
    private fun resolveTemplate(template: String, id: Long): String {
        val withId = template.replace("%%", id.toString())
        return if (withId.startsWith("http://") || withId.startsWith("https://")) withId
        else "https://$withId"
    }

    /**
     * Логика оригинального аддона (remote-api.ts resolveUrl):
     * число или строка без "://" — это ID/хвост для urlTemplate, иначе — готовый URL.
     */
    private fun resolveStorageUrl(template: String, rawUrl: String): String {
        val resolved = if (rawUrl.toLongOrNull() != null || !rawUrl.contains("://"))
            template.replace("%%", rawUrl) else rawUrl
        return if (resolved.startsWith("http://") || resolved.startsWith("https://")) resolved
        else "https://$resolved"
    }

    /** Минимальная проверка диапазона вида ">=2.0.0" / "<3.0.0" / ">=1.0.0 <3.0.0". null = подходит. */
    private fun versionSatisfies(range: String?): Boolean {
        if (range.isNullOrBlank()) return true
        val versionParts = MODULE_VERSION.split('.').map { it.toIntOrNull() ?: 0 }
        fun compareTo(other: String): Int {
            val otherParts = other.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(versionParts.size, otherParts.size)) {
                val a = versionParts.getOrElse(i) { 0 }
                val b = otherParts.getOrElse(i) { 0 }
                if (a != b) return a.compareTo(b)
            }
            return 0
        }
        return range.trim().split(Regex("\\s+")).all { clause ->
            val op = clause.takeWhile { it in "<>!=" }
            val ver = clause.removePrefix(op).trim()
            if (ver.isEmpty()) return@all true
            val cmp = compareTo(ver)
            when (op) {
                ">=", "" -> cmp >= 0
                ">" -> cmp > 0
                "<=" -> cmp <= 0
                "<" -> cmp < 0
                "==", "=" -> cmp == 0
                "!=" -> cmp != 0
                else -> true
            }
        }
    }

    internal fun resetForTests() {
        snapshotValue = FckCensorSnapshot.EMPTY
        knownCensoredIds.clear()
        cacheLoaded = false
        cachedGroups = MutableList(LIST_MIRROR_GROUPS.size) { null }
        legacyCache = null
        lastCatalogReport = ""
    }

    /** Дисковый кэш списка (реализация — через механизм хранения YamSync, см. патч). */
    interface FckCensorCache {
        suspend fun read(): ByteArray?
        suspend fun write(bytes: ByteArray)
    }
}

/** Неизменяемый снапшот списка подмен. */
class FckCensorSnapshot(
    val version: Long,
    val tracks: Map<Long, FckCensorTrackPatch>,
    val albums: Map<Long, FckCensorAlbumPatch>,
    val artists: Map<Long, FckCensorArtistPatch>,
    val audioReplacements: Map<Long, FckAudioReplacement>,
) {
    companion object {
        val EMPTY = FckCensorSnapshot(0, emptyMap(), emptyMap(), emptyMap(), emptyMap())
    }

    val isEmpty: Boolean get() = tracks.isEmpty() && albums.isEmpty() &&
        artists.isEmpty() && audioReplacements.isEmpty()
}
