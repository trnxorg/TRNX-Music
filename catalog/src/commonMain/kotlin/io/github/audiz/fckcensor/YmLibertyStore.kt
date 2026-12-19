package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.github.audiz.core.currentTimeMillis
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * База ym-liberty-db (github.com/gagayhhad-tech/ym-liberty-db):
 *
 *   {"tracks": {"<yandexTrackId>": "<прямой URL mp3-файла>"}}
 *
 * Особенности по сравнению с поисковыми источниками:
 *  - ключи — реальные ID треков Яндекса: матчинг не нужен вообще,
 *    URL отдаёт именно тот трек (уже расцензуренный);
 *  - файл — готовый MP3 (HuggingFace datasets или зеркало FckCensorData),
 *    играется напрямую без AES-CTR;
 *  - ~1500 треков; подходит под любые режимы (в т.ч. агрессивный), т.к. замена
 *    строго по ID, а не по похожести названия.
 *
 * Приоритет в авто-режиме: выше поиска по YouTube — сначала точная база,
 * потом эвристики. Обновление списка — раз в сутки + ленивая загрузка.
 */
object YmLibertyStore {

    const val TRACKS_COUNT = 1530

    private const val DATA_REPO = "gagayhhad-tech/ym-liberty-db"

    /** Точные базы trackId→mp3. Порядок: сначала jsDelivr CDN (быстрый, без
     *  блокировок), потом HuggingFace (в РФ доступен, но медленнее), умирающий
     *  в РФ raw.githubusercontent — последним. */
    private val LIST_MIRRORS = listOf(
        "https://cdn.jsdelivr.net/gh/$DATA_REPO@main/list.json",
        "https://huggingface.co/datasets/gagayhhad-tech/ym-liberty-db/resolve/main/list.json",
        "https://raw.githubusercontent.com/$DATA_REPO/main/list.json",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** yandexTrackId -> прямой URL mp3. null до первой успешной загрузки. */
    @kotlin.concurrent.Volatile
    private var tracks: Map<Long, String>? = null

    @kotlin.concurrent.Volatile
    private var lastLoadMs: Long = 0L

    private val loadMutex = Mutex()

    /** TTL списка: сутки. */
    private const val LIST_TTL_MS = 24L * 60 * 60 * 1000

    private val client: HttpClient by lazy {
        HttpClient {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 8_000
                connectTimeoutMillis = 5_000
                socketTimeoutMillis = 8_000
            }
        }
    }

    /** Локальный снимок объединённой базы для запуска без сети/VPN. */
    interface CacheStore {
        fun loadRaw(): String?
        fun saveRaw(raw: String)
    }

    @kotlin.concurrent.Volatile
    var cacheStore: CacheStore? = null

    /** Размер базы (0 — ещё не загружена). */
    val size: Int get() = tracks?.size ?: 0

    /** On the playback path, only use the snapshot loaded in the background. */
    fun loadedUrl(realId: Long): String? = tracks?.get(realId)

    suspend fun ensureLoaded(force: Boolean = false) {
        if (tracks == null) {
            // Дисковый снимок доступен синхронному детектору сразу; сетевое
            // обновление ниже заменит его атомарно, когда завершится.
            val cached = runCatching { cacheStore?.loadRaw() }.getOrNull()
            if (!cached.isNullOrBlank()) {
                val parsed = runCatching { parse(cached) }.getOrNull().orEmpty()
                if (parsed.isNotEmpty()) tracks = parsed
            }
        }
        val now = currentTimeMillis()
        if (!force && tracks != null && lastLoadMs > 0L && now - lastLoadMs < LIST_TTL_MS) return
        if (!loadMutex.tryLock()) return
        try {
            if (!force && tracks != null && lastLoadMs > 0L && now - lastLoadMs < LIST_TTL_MS) return
            suspend fun loadFirst(mirrors: List<String>): Map<Long, String> {
                for (mirror in mirrors) {
                    try {
                        val parsed = parse(client.get(mirror).bodyAsText())
                        if (parsed.isNotEmpty()) return parsed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Следующее зеркало той же базы.
                    }
                }
                return emptyMap()
            }
            val merged = loadFirst(LIST_MIRRORS)
            if (merged.isNotEmpty()) {
                tracks = merged
                lastLoadMs = currentTimeMillis()
                val raw = buildJsonObject {
                    putJsonObject("tracks") {
                        for ((id, url) in merged) put(id.toString(), url)
                    }
                }.toString()
                runCatching { cacheStore?.saveRaw(raw) }
                CoreLogger.i("YmLiberty", "Загружено записей YM Liberty — ${merged.size}")
            } else {
                CoreLogger.d("YmLiberty", "Не удалось загрузить list.json ни с одного зеркала")
            }
            // Отчёты о цензуре — независимо от основной базы, лучшее усилие
        } finally {
            loadMutex.unlock()
        }
    }

    /**
     * Фоновая загрузка и автообновление базы: тянем сразу при старте
     * (без ожидания первого резолва — регистрация треков проверяет
     * containsLoaded синхронно) и дальше каждые 12 часов, потому что
     * каталоги на GitHub регулярно расширяются новыми треками.
     */
    fun startAutoRefresh(scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                if (FckCensorSettings.control.liberty) ensureLoaded(force = false)
                delay(12L * 60 * 60 * 1000)
            }
        }
    }

    fun containsLoaded(realId: Long): Boolean = tracks?.containsKey(realId) == true

    private fun parse(text: String): Map<Long, String> {
        val root = json.parseToJsonElement(text).jsonObject
        val obj = (root["tracks"] ?: root["result"])?.jsonObject ?: return emptyMap()
        val out = HashMap<Long, String>(obj.size)
        for ((key, value) in obj) {
            val id = key.toLongOrNull() ?: continue
            val url = value.jsonPrimitive.content
            if (url.isBlank()) continue
            out[id] = normalizeUrl(url)
        }
        return out
    }

    /**
     * raw.githubusercontent.com/<user>/<repo>/refs/heads/<branch>/<path>
     * → cdn.jsdelivr.net/gh/<user>/<repo>@<branch>/<path>
     * (raw-зеркало периодически блочится РКН; HuggingFace-ссылки оставляем как есть).
     */
    private fun normalizeUrl(url: String): String {
        val raw = "raw.githubusercontent.com/"
        val idx = url.indexOf(raw)
        if (idx < 0) return url
        val rest = url.substring(idx + raw.length)
        val parts = rest.split('/', limit = 5)
        if (parts.size < 5 || parts[2] != "refs" || parts[3] != "heads") return url
        return "https://cdn.jsdelivr.net/gh/${parts[0]}/${parts[1]}@${parts[4].substringBefore('/')}" +
            "/" + parts[4].substringAfter('/', "")
    }
}
