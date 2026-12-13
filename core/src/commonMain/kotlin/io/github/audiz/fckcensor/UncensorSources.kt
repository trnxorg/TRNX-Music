package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import io.github.audiz.fckcensor.YtmMatcher.Candidate
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLQueryComponent
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import io.github.audiz.core.PortableConcurrentMap
import io.github.audiz.core.currentTimeMillis

/**
 * Внешние источники незацензуренного аудио.
 *
 * Проблема чистого InnerTube (v1.1.0): YouTube с 2025 требует PO-токены для
 * потоков, а в РФ googlevideo дополнительно режется по скорости. Поэтому здесь
 * цепочка из четырёх стратегий, гонка «кто первый дал рабочий результат»:
 *
 *  1. **Cobalt** — серверный скачивщик: инстанс сам качает с YouTube и отдаёт
 *     аудио через себя (обход замедления googlevideo). Только поток, поиск не нужен.
 *  2. **Piped** — серверный фронтенд YouTube: search + streams с прямыми URL.
 *  3. **Invidious** — то же + `local=true` проксирует поток через инстанс.
 *  4. **InnerTube напрямую** — search + player (клиентская цепочка Android).
 *
 * Мёртвые инстансы выбывают из ротации на 6 ч после трёх неудач; список
 * Invidious обновляется в рантайме из api.invidious.io.
 */
object UncensorSources {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client: HttpClient by lazy {
        HttpClient {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 5_000
                connectTimeoutMillis = 3_500
                socketTimeoutMillis = 5_000
            }
        }
    }

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

    /** Не даём одному медленному адресу исчерпать общий сетевой бюджет. */
    private const val PARALLEL_INSTANCE_ATTEMPTS = 3

    // ---------------------------------------------------------------- pools

    class InstancePool(private val baked: List<String>) {
        @kotlin.concurrent.Volatile
        private var extra = listOf<String>()
        private val deadUntil = PortableConcurrentMap<String, Long>()
        private val failCount = PortableConcurrentMap<String, Int>()

        /**
         * Время последнего успешного запроса к ЛЮБОМУ инстансу пула.
         * Разделяет две ситуации: «умер один инстанс» (остальные отвечают —
         * bench по делу) и «пропала сеть/VPN у пользователя» (все отвалились
         * разом — bench только отключает источники до конца дня). Именно
         * вторая ситуация давала эффект «сразу после установки всё норм,
         * а через время источники пустые и всё тупит».
         */
        @kotlin.concurrent.Volatile
        private var lastAnySuccessAt = 0L

        @kotlin.concurrent.Volatile
        private var rotationStart = 0

        fun addAll(hosts: List<String>) {
            extra = (extra + hosts.filter { it.startsWith("http") }).distinct()
        }

        fun hosts(): List<String> {
            val now = currentTimeMillis()
            // Свежие проверенные адреса из каталога важнее давно вшитых резервов.
            val alive = (extra + baked).filter { (deadUntil[it] ?: 0L) < now }
            if (alive.isNotEmpty()) return alive
            // Самолечение: если выбыли ВСЕ инстансы (например, длинный
            // обрыв сети забанил каждый), bench теряет смысл — возвращаем
            // полный список и даём источникам новый шанс.
            if (deadUntil.size > 0) {
                deadUntil.clear()
                failCount.clear()
                CoreLogger.d("UncensorSources", "Все инстансы были в bench — сброс, даём второй шанс")
            }
            return extra + baked
        }

        /**
         * Следующая попытка начинается со следующей группы адресов. Раньше все
         * запросы упирались в первые три инстанса, даже если ниже были живые.
         * Гонка остаётся ограниченной, но повторный поиск охватывает весь пул.
         */
        fun nextHosts(limit: Int): List<String> {
            val available = hosts()
            if (available.size <= limit) return available
            val start = rotationStart.mod(available.size)
            rotationStart = (start + limit).mod(available.size)
            return List(limit) { index -> available[(start + index) % available.size] }
        }

        fun reportFailure(host: String) {
            val n = (failCount[host] ?: 0) + 1
            failCount[host] = n
            if (n < 3) return
            failCount.remove(host)
            val now = currentTimeMillis()
            // До первого успешного ответа живость сети не доказана: нельзя
            // выбрасывать весь пул в bench только потому, что первые инстансы
            // в списке устарели или сеть сейчас недоступна.
            val networkAlive = lastAnySuccessAt > now - NETWORK_ALIVE_WINDOW_MS
            if (!networkAlive) {
                // Давно ни один инстанс не отвечал — это не «плохой инстанс»,
                // а мёртвая сеть. Счётчик обнулили, но bench НЕ ставим.
                CoreLogger.d("UncensorSources", "Инстанс $host не отвечает, но сеть молчит давно — bench отложен")
                return
            }
            deadUntil[host] = now + BENCH_MS
            CoreLogger.d("UncensorSources", "Инстанс выбывает на 30 мин: $host")
        }

        fun reportSuccess(host: String) {
            failCount.remove(host)
            lastAnySuccessAt = currentTimeMillis()
        }

        fun resetFailures() {
            failCount.clear()
            deadUntil.clear()
        }

        companion object {
            /** Длительность bench одного инстанса (было 6 ч — слишком долго). */
            const val BENCH_MS = 30L * 60 * 1000

            /** Окно «сеть жива»: последний успех любого инстанса был не позже. */
            const val NETWORK_ALIVE_WINDOW_MS = 10L * 60 * 1000

            fun origin(raw: String): String = raw.trim().removeSuffix("/")
        }
    }

    private val pipedPool = InstancePool(
        listOf(
            "https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de",
            "https://pipedapi.reallyaweso.me", "https://api.piped.private.coffee",
            "https://pipedapi.r4fo.com", "https://pipedapi.leptons.xyz",
            "https://pa.il.ax", "https://piped-api.garudalinux.org",
        )
    )

    private val invidiousPool = InstancePool(
        listOf(
            "https://yt.chocolatemoo53.com", "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de", "https://invidious.tiekoetter.com",
            "https://inv.tux.pizza", "https://iv.melmac.space",
            "https://invidious.f5.si", "https://invidious.jing.rocks",
            "https://yewtu.be",
        )
    )

    private val cobaltPool = InstancePool(
        listOf(
            "https://api.cobalt.tools", "https://cobalt-backend.canine.tools",
            "https://co.otomir23.me", "https://cobalt-api.biteater.cc",
            "https://api.dl.ixhby.dev", "https://c.kattai.dev",
            "https://cblt.axi.pm", "https://downloadapi.stuff.solutions",
        )
    )

    @kotlin.concurrent.Volatile
    private var listRefreshStarted = false

    /** Рефреш списка Invidious при старте плеера и далее раз в сутки. */
    fun startListRefresh(scope: CoroutineScope) {
        if (YoutubeEngines.installed != null || listRefreshStarted) return
        listRefreshStarted = true
        scope.launch {
            while (true) {
                try {
                    refreshInvidiousList()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
                delay(24L * 3600 * 1000)
            }
        }
    }

    internal fun invidiousApiHosts(text: String): List<String> {
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val pair = el as? JsonArray ?: return@mapNotNull null
            val node = pair.getOrNull(1) as? JsonObject ?: return@mapNotNull null
            val uri = node["uri"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val type = node["type"]?.jsonPrimitive?.content
            val api = node["api"]?.jsonPrimitive?.content == "true"
            val down = node["monitor"]?.jsonObject?.get("down")?.jsonPrimitive?.content == "true"
            if (type == "https" && api && !down && uri.startsWith("https://")) uri else null
        }.distinct()
    }

    private suspend fun refreshInvidiousList() {
        val resp = httpGet("https://api.invidious.io/instances.json?sort_by=health") ?: return
        val hosts = invidiousApiHosts(resp)
        if (hosts.isNotEmpty()) {
            invidiousPool.addAll(hosts.take(16))
            CoreLogger.d("UncensorSources", "Invidious API-список обновлён: ${hosts.size} инстансов")
        }
    }

    // ---------------------------------------------------------------- http

    private suspend fun httpGet(url: String, ua: String = BROWSER_UA): String? = try {
        val resp: HttpResponse = client.get(url) { header("User-Agent", ua) }
        if (resp.status.value in 200..299) resp.bodyAsText() else null
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    private suspend fun httpPostJson(url: String, body: String, ua: String = BROWSER_UA): String? = try {
        val resp: HttpResponse = client.post(url) {
            header("User-Agent", ua)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        if (resp.status.value in 200..299) resp.bodyAsText() else null
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    /** Гонка блоков: побеждает первый НЕ-null результат, остальные отменяются.
     *  Если все вернули null — общий таймаут превращает это в null. */
    internal suspend fun <T> raceFirst(timeoutMs: Long, blocks: List<suspend () -> T?>): T? {
        if (blocks.isEmpty()) return null
        return kotlinx.coroutines.coroutineScope {
            val ds = blocks.map { b ->
                async {
                    val r = try {
                        withTimeoutOrNull(timeoutMs) { b() }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        CoreLogger.e("UncensorSources", "race-блок упал: ${e::class.simpleName}: ${e.message}")
                        null
                    }
                    // null «зависает» навсегда — select ждёт реальный результат
                    if (r == null) suspendCancellableCoroutine<T?> { } else r
                }
            }
            try {
                withTimeoutOrNull(timeoutMs) {
                    select<T?> {
                        ds.forEach { d -> d.onAwait { it } }
                    }
                }
            } finally {
                ds.forEach { it.cancel() }
            }
        }
    }

    // ---------------------------------------------------------------- поиск

    /**
     * Поиск с объединением результатов ВСЕХ источников (а не первого ответившего):
     * у разных сервисов разная выдача, а матчинг у нас строгий — чем больше
     * кандидатов, тем выше шанс найти точное совпадение.
     */
    suspend fun searchAny(query: String): List<Candidate> = kotlinx.coroutines.coroutineScope {
        if (YoutubeEngines.installed != null) {
            // Bulk matching must not launch one Python process per candidate.
            return@coroutineScope withTimeoutOrNull(6_000) { searchYtmCatalog(query) }.orEmpty()
        }
        val parts = listOf(
            async { withTimeoutOrNull(12_000) { searchYtmCatalog(query) } },
            async { withTimeoutOrNull(12_000) { searchGeneralYouTube(query) } },
            async { withTimeoutOrNull(6_500) { searchPiped(query) } },
            async { withTimeoutOrNull(6_500) { searchInvidious(query) } },
            async { withTimeoutOrNull(6_500) { searchInnerTube(query) } },
            async { withTimeoutOrNull(9_000) { searchArchive(query) } },
        ).map { runCatching { it.await() }.getOrNull() ?: emptyList() }
        val merged = LinkedHashMap<String, Candidate>()
        for (list in parts) for (c in list) merged.putIfAbsent(c.videoId, c)
        CoreLogger.d("UncensorSources", "Поиск «$query»: ${merged.size} уникальных кандидатов")
        merged.values.toList()
    }

    internal fun catalogCandidates(tracks: List<YtmCatalog.YtmTrack>): List<Candidate> =
        tracks.mapNotNull { track ->
            if (track.videoId.isBlank() || track.title.isBlank()) return@mapNotNull null
            Candidate(
                videoId = track.videoId,
                title = track.title,
                uploader = track.artistName,
                durationSec = track.durationSec,
            )
        }

    private suspend fun searchYtmCatalog(query: String): List<Candidate> =
        catalogCandidates(YtmCatalog.searchTracks(query, limit = 24, officialOnly = false))

    /**
     * Обычный YouTube, а не только каталог YouTube Music. Именно сюда чаще
     * всего загружают версии «ОРИГИНАЛ БЕЗ ЦЕНЗУРЫ»: у них videoRenderer,
     * которого нет в musicResponsiveListItemRenderer из YTM.
     */
    private suspend fun searchGeneralYouTube(query: String): List<Candidate>? {
        val quoted = JsonPrimitive(query).toString()
        val generalClients = listOf(
            CLIENTS[1],
            ClientCtx("WEB", "2.20250312.04.00", BROWSER_UA, sdk = null),
        )
        for (ctx in generalClients) {
            val body = """{"context":{"client":${clientBody(ctx)}},"query":$quoted}"""
            val response = httpPostJson(
                "https://www.youtube.com/youtubei/v1/search?key=$INNERTUBE_KEY&prettyPrint=false",
                body,
                ctx.ua,
            ) ?: continue
            val root = runCatching { json.parseToJsonElement(response).jsonObject }.getOrNull() ?: continue
            val out = collectGeneralYouTubeCandidates(root)
            if (out.isNotEmpty()) {
                CoreLogger.d("UncensorSources", "YouTube (${ctx.name}): ${out.size} кандидатов")
                return out
            }
        }
        return null
    }

    internal fun collectGeneralYouTubeCandidates(root: JsonObject): List<Candidate> {
        val out = ArrayList<Candidate>()
        fun textOf(element: JsonElement?): String {
            val obj = element as? JsonObject ?: return ""
            return (obj["runs"] as? JsonArray)
                ?.joinToString("") { run ->
                    (run as? JsonObject)?.get("text")?.jsonPrimitive?.content.orEmpty()
                }
                ?.takeIf { it.isNotBlank() }
                ?: obj["simpleText"]?.jsonPrimitive?.content.orEmpty()
        }

        fun lockupCandidate(node: JsonObject): Candidate? {
            val contentType = node["contentType"]?.jsonPrimitive?.content.orEmpty()
            if (contentType.isNotBlank() && "VIDEO" !in contentType) return null
            val videoId = node["contentId"]?.jsonPrimitive?.content.orEmpty()
            val metadata = (node["metadata"] as? JsonObject)
                ?.get("lockupMetadataViewModel") as? JsonObject
            val title = ((metadata?.get("title") as? JsonObject)
                ?.get("content") as? JsonPrimitive)?.content.orEmpty().trim()
            if (videoId.isBlank() || title.isBlank()) return null

            val rows = (((metadata?.get("metadata") as? JsonObject)
                ?.get("contentMetadataViewModel") as? JsonObject)
                ?.get("metadataRows") as? JsonArray).orEmpty()
            val uploader = rows.firstNotNullOfOrNull { row ->
                (((row as? JsonObject)?.get("metadataParts") as? JsonArray).orEmpty())
                    .firstNotNullOfOrNull { part ->
                        val text = ((((part as? JsonObject)?.get("text") as? JsonObject)
                            ?.get("content") as? JsonPrimitive)?.content.orEmpty()).trim()
                        text.takeIf {
                            it.isNotBlank() && !it.contains("view", true) &&
                                !it.contains("просмотр", true) && !it.contains("ago", true)
                        }
                    }
            }.orEmpty()

            val thumbnail = (node["contentImage"] as? JsonObject)
                ?.get("thumbnailViewModel") as? JsonObject
            val overlays = (thumbnail?.get("overlays") as? JsonArray).orEmpty()
            var duration = 0L
            for (overlay in overlays) {
                val obj = overlay as? JsonObject ?: continue
                val badges = (((obj["thumbnailOverlayBadgeViewModel"] as? JsonObject)
                    ?.get("thumbnailBadges") as? JsonArray).orEmpty()) +
                    (((obj["thumbnailBottomOverlayViewModel"] as? JsonObject)
                        ?.get("badges") as? JsonArray).orEmpty())
                for (badge in badges) {
                    val text = (((badge as? JsonObject)?.get("thumbnailBadgeViewModel") as? JsonObject)
                        ?.get("text") as? JsonPrimitive)?.content.orEmpty()
                    duration = YtmMatcher.parseDurationSec(text)
                    if (duration > 0L) break
                }
                if (duration > 0L) break
            }
            return Candidate(videoId, title, uploader, duration)
        }

        fun walk(element: JsonElement?) {
            when (element) {
                null -> Unit
                is JsonObject -> {
                    (element["lockupViewModel"] as? JsonObject)?.let(::lockupCandidate)?.let(out::add)
                    val node = (element["videoRenderer"] as? JsonObject)
                        ?: (element["gridVideoRenderer"] as? JsonObject)
                    if (node != null) {
                        val videoId = node["videoId"]?.jsonPrimitive?.content.orEmpty()
                        val title = textOf(node["title"]).trim()
                        if (videoId.isNotBlank() && title.isNotBlank()) {
                            val uploader = textOf(node["ownerText"]).ifBlank {
                                textOf(node["longBylineText"])
                            }.trim()
                            val duration = YtmMatcher.parseDurationSec(textOf(node["lengthText"]))
                            out += Candidate(videoId, title, uploader, duration)
                        }
                    }
                    element.values.forEach(::walk)
                }
                is JsonArray -> element.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return out.distinctBy { it.videoId }.take(24)
    }

    /** Быстрая диагностика доступности источников (для экрана настроек). */
    suspend fun probeSources(): String = kotlinx.coroutines.coroutineScope {
        if (YoutubeEngines.installed != null) {
            val hits = try {
                withTimeoutOrNull(8_000) { YtmCatalog.searchTracks("NASA Apollo 11", limit = 3) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            val name = "YouTube Music"
            return@coroutineScope when {
                hits == null -> "Не удалось проверить поиск через $name"
                hits.isEmpty() -> "Поиск через $name не вернул результатов"
                else -> "Поиск через $name работает"
            }
        }
        fun probePool(pool: InstancePool, check: suspend (String) -> Boolean) = async {
            val hosts = pool.hosts().take(12)
            if (hosts.isEmpty()) return@async 0 to 0
            var ok = 0
            val votes = hosts.map { h ->
                async { if (withTimeoutOrNull(6_000) { runCatching { check(h) }.getOrNull() } == true) 1 else 0 }
            }
            for (v in votes) ok += v.await()
            ok to hosts.size
        }
        val piped = probePool(pipedPool) { httpGet("$it/search?q=metox&filter=music_songs") != null }
        val inv = probePool(invidiousPool) { httpGet("$it/api/v1/search?q=metox&type=video") != null }
        val cobalt = probePool(cobaltPool) {
            httpPostJson("$it/", """{"url":"https://www.youtube.com/watch?v=dQw4w9WgXcQ","downloadMode":"audio","audioFormat":"mp3"}""") != null
        }
        val yt = async { withTimeoutOrNull(6_000) { searchInnerTube("metox") } != null }
        val p = piped.await(); val i = inv.await(); val c = cobalt.await(); val y = yt.await()
        "Piped: ${p.first}/${p.second} · Invidious: ${i.first}/${i.second} · " +
            "Cobalt: ${c.first}/${c.second} · YouTube API: " + if (y) "доступен" else "недоступен"
    }

    // ---- Piped ----

    private suspend fun searchPiped(query: String): List<Candidate>? {
        val q = query.encodeURLQueryComponent()
        // Один зависший первый инстанс раньше съедал весь внешний таймаут,
        // поэтому до живых адресов ниже по списку запрос просто не доходил.
        return raceFirst(6_000, pipedPool.nextHosts(PARALLEL_INSTANCE_ATTEMPTS).map { host ->
            {
                val body = httpGet("$host/search?q=$q&filter=music_songs")
                if (body == null) {
                    pipedPool.reportFailure(host)
                    null
                } else {
                    val arr = when (val el = runCatching { json.parseToJsonElement(body) }.getOrNull()) {
                        is JsonArray -> el
                        is JsonObject -> el["items"]?.jsonArray
                        else -> null
                    }
                    if (arr == null) {
                        pipedPool.reportFailure(host)
                        null
                    } else {
                        // Валидный пустой ответ — живой инстанс, а не сбой сети.
                        pipedPool.reportSuccess(host)
                        val out = arr.mapNotNull { item ->
                            val o = item as? JsonObject ?: return@mapNotNull null
                            val path = o["url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                            val vid = path.substringAfter("v=").substringBefore("&").ifBlank { return@mapNotNull null }
                            Candidate(
                                videoId = vid,
                                title = o["title"]?.jsonPrimitive?.content ?: "",
                                uploader = o["uploaderName"]?.jsonPrimitive?.content ?: "",
                                durationSec = o["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                            )
                        }.filter { it.title.isNotBlank() }
                        if (out.isNotEmpty()) {
                            CoreLogger.d("UncensorSources", "Piped ($host): ${out.size} кандидатов")
                            out
                        } else null
                    }
                }
            }
        })
    }

    // ---- Invidious ----

    private suspend fun searchInvidious(query: String): List<Candidate>? {
        val q = query.encodeURLQueryComponent()
        return raceFirst(6_000, invidiousPool.nextHosts(PARALLEL_INSTANCE_ATTEMPTS).map { host ->
            {
                val body = httpGet("$host/api/v1/search?q=$q&type=video&page=1")
                if (body == null) {
                    invidiousPool.reportFailure(host)
                    null
                } else {
                    val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull()
                    if (arr == null) {
                        invidiousPool.reportFailure(host)
                        null
                    } else {
                        invidiousPool.reportSuccess(host)
                        val out = arr.mapNotNull { item ->
                            val o = item as? JsonObject ?: return@mapNotNull null
                            if (o["type"]?.jsonPrimitive?.content != "video") return@mapNotNull null
                            Candidate(
                                videoId = o["videoId"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                                title = o["title"]?.jsonPrimitive?.content ?: "",
                                uploader = o["author"]?.jsonPrimitive?.content ?: "",
                                durationSec = o["lengthSeconds"]?.jsonPrimitive?.longOrNull ?: 0L,
                            )
                        }.filter { it.title.isNotBlank() }
                        if (out.isNotEmpty()) {
                            CoreLogger.d("UncensorSources", "Invidious ($host): ${out.size} кандидатов")
                            out
                        } else null
                    }
                }
            }
        })
    }

    // ---- InnerTube ----

    private const val INNERTUBE_KEY = "AIzaSyC9XL3ZjW8XGrtqJWKzGNLSQ9lQKGkSPf4"
    private const val INNERTUBE_HOST = "https://music.youtube.com/youtubei/v1"

    private data class ClientCtx(
        val name: String, val version: String, val ua: String,
        val sdk: Int?, val device: String? = null,
    )

    private val CLIENTS = listOf(
        ClientCtx("ANDROID_MUSIC", "7.27.52",
            "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 13) gzip", sdk = 34),
        ClientCtx("ANDROID", "21.26.364",
            "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip", sdk = 30),
        ClientCtx("ANDROID_VR", "1.60.19",
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L) gzip", sdk = 32,
            device = "Quest 3"),
        ClientCtx("WEB_REMIX", "1.20260707.12.00", BROWSER_UA, sdk = null),
    )

    private fun clientBody(ctx: ClientCtx): JsonObject = json.parseToJsonElement(
        """{
          "clientName": "${ctx.name}",
          "clientVersion": "${ctx.version}",
          "hl": "en", "gl": "US"
          ${ctx.sdk?.let { ",\"androidSdkVersion\": $it" } ?: ""}
          ${ctx.device?.let { ",\"deviceModel\": \"$it\"" } ?: ""}
        }"""
    ).jsonObject

    private suspend fun searchInnerTube(query: String): List<Candidate>? {
        val quoted = kotlinx.serialization.json.JsonPrimitive(query).toString()
        val withParams =
            """{"context":{"client":${clientBody(CLIENTS[0])}},"query":$quoted,"params":"EgWKAQIIAWoKEAkQChAEEAMQBA=="}"""
        val body = httpPostJson("$INNERTUBE_HOST/search?key=$INNERTUBE_KEY&prettyPrint=false", withParams,
            CLIENTS[0].ua)
            ?: httpPostJson("$INNERTUBE_HOST/search?key=$INNERTUBE_KEY&prettyPrint=false",
                """{"context":{"client":${clientBody(CLIENTS[0])}},"query":$quoted}""", CLIENTS[0].ua)
            ?: return null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val out = collectInnerTubeCandidates(root)
        if (out.isNotEmpty()) {
            CoreLogger.d("UncensorSources", "InnerTube: ${out.size} кандидатов")
            return out
        }
        return null
    }

    private fun collectInnerTubeCandidates(root: JsonObject): List<Candidate> {
        val out = ArrayList<Candidate>()
        fun walk(el: JsonElement?) {
            when (el) {
                null -> Unit
                is JsonObject -> {
                    (el["musicResponsiveListItemRenderer"] as? JsonObject)?.let { node ->
                        extractInnerTubeCandidate(node)?.let { out.add(it) }
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return out.distinctBy { it.videoId }.take(10)
    }

    private fun extractInnerTubeCandidate(node: JsonObject): Candidate? {
        val videoId = node["playlistItemData"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content
            ?: return null
        val flex = node["flexColumns"]?.jsonArray ?: return null
        fun colText(i: Int): String =
            flex.getOrNull(i)?.jsonObject
                ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                ?.get("text")?.jsonObject
                ?.get("runs")?.jsonArray
                ?.joinToString(" ") { it.jsonObject["text"]?.jsonPrimitive?.content ?: "" }
                ?: ""
        val title = colText(0)
        val uploader = colText(1)
        val duration = node["fixedColumns"]?.jsonArray
            ?.getOrNull(0)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject
            ?.get("runs")?.jsonArray
            ?.getOrNull(0)?.jsonObject
            ?.get("text")?.jsonPrimitive?.content
            ?.let(YtmMatcher::parseDurationSec) ?: 0L
        if (title.isBlank()) return null
        return Candidate(videoId = videoId, title = title, uploader = uploader, durationSec = duration)
    }

    // ---- Internet Archive (открытый каталог: без ключей, аккаунтов и PO-токенов) ----

    private suspend fun searchArchive(query: String): List<Candidate>? {
        val q = query.encodeURLQueryComponent()
        val body = httpGet(
            "https://archive.org/advancedsearch.php?q=$q&fl[]=identifier&fl[]=title&fl[]=creator&rows=8&output=json"
        ) ?: return null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val out = archiveCandidates(root)
        if (out.isNotEmpty()) {
            CoreLogger.d("UncensorSources", "Internet Archive: ${out.size} кандидатов")
            return out
        }
        return null
    }

    internal fun archiveCandidates(root: JsonObject): List<Candidate> {
        // Стандартный advancedsearch.php возвращает именно response.docs.
        val docs = root["response"]?.jsonObject?.get("docs")?.jsonArray
            ?: root["docs"]?.jsonArray
            ?: root["result"]?.jsonObject?.get("docs")?.jsonArray
            ?: return emptyList()
        return docs.mapNotNull { d ->
            val o = d as? JsonObject ?: return@mapNotNull null
            val id = o["identifier"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val creator = when (val el = o["creator"]) {
                is JsonArray -> el.joinToString(" ") { (it as? JsonPrimitive)?.content ?: "" }
                is JsonPrimitive -> el.content
                else -> ""
            }
            Candidate(videoId = "ia:$id", title = title, uploader = creator, durationSec = 0L)
        }.filter { it.title.isNotBlank() }
    }

    private suspend fun streamArchive(videoId: String): AudioStream? {
        if (!videoId.startsWith("ia:")) return null
        val id = videoId.removePrefix("ia:")
        val meta = httpGet("https://archive.org/metadata/$id") ?: return null
        val obj = runCatching { json.parseToJsonElement(meta).jsonObject }.getOrNull() ?: return null
        val files = obj["files"]?.jsonArray ?: return null
        val best = files.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val audio = name.endsWith(".mp3", true) || name.endsWith(".ogg", true) ||
                name.endsWith(".opus", true) || name.endsWith(".m4a", true) || name.endsWith(".flac", true)
            if (!audio) return@mapNotNull null
            name to (o["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L)
        }.maxByOrNull { it.second } ?: return null
        val enc = best.first.split("/").joinToString("/") {
            it.encodeURLQueryComponent().replace("+", "%20")
        }
        CoreLogger.d("UncensorSources", "Internet Archive: файл ${best.first}")
        return AudioStream(
            url = "https://archive.org/download/$id/$enc",
            mimeType = if (best.first.endsWith(".mp3", true)) "audio/mpeg" else "audio/ogg",
            bitrate = 192_000,
            contentLength = best.second.takeIf { it > 0 },
        )
    }

    // ---------------------------------------------------------------- потоки

    internal suspend fun builtInAudio(videoId: String): AudioStream? =
        YtmCatalog.getStream(videoId)?.let {
            AudioStream(it.url, it.mimeType, it.bitrate, it.contentLength, it.userAgent)
        }

    suspend fun streamAny(videoId: String, interactive: Boolean = false): AudioStream? {
        if (YoutubeEngines.installed != null) {
            if (videoId.startsWith("ia:")) return withTimeoutOrNull(8_000) { streamArchive(videoId) }
            // Exactly one engine per request. The alternative is a manual setting.
            return try {
                val engine = YoutubeEngines.audioEngine
                when {
                    engine == null -> withTimeoutOrNull(12_000) { builtInAudio(videoId) }
                    interactive -> YoutubeRecovery.attempt("Воспроизведение", { engine.stream(videoId) }) {
                        builtInAudio(videoId) ?: throw YoutubeFailure("fallback", "Аудио недоступно через InnerTube")
                    }
                    else -> engine.stream(videoId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                YtmCatalog.lastError = e.message ?: "Не удалось получить аудио YouTube"
                null
            }
        }
        // Прямой клиент и внешние резервы стартуют одновременно. Любой внешний
        // победитель предварительно открывает Range и читает аудиобайты, поэтому
        // быстрый JSON с мёртвой ссылкой не отменяет рабочий direct-поток.
        return raceFirst(16_000, listOf(
            {
                withTimeoutOrNull(14_000) {
                    YtmCatalog.getStream(videoId)?.let {
                        AudioStream(
                            url = it.url,
                            mimeType = it.mimeType,
                            bitrate = it.bitrate,
                            contentLength = it.contentLength,
                            userAgent = it.userAgent,
                        )
                    }
                }
            },
            {
                raceFirst(14_000, listOf(
                    { streamCobalt(videoId)?.let { probeExternalStream(it) } },
                    { streamPiped(videoId)?.let { probeExternalStream(it) } },
                    { streamInvidious(videoId)?.let { probeExternalStream(it) } },
                    { streamArchive(videoId)?.let { probeExternalStream(it) } },
                ))
            },
        ))
    }

    /** Небольшой реальный Range-запрос вместо доверия URL из JSON каталога. */
    private suspend fun probeExternalStream(stream: AudioStream): AudioStream? = try {
        client.prepareGet(stream.url) {
            header("User-Agent", stream.userAgent ?: BROWSER_UA)
            header("Accept", "*/*")
            header("Accept-Encoding", "identity")
            header("Range", "bytes=0-1023")
            timeout {
                requestTimeoutMillis = 6_000
                connectTimeoutMillis = 4_000
                socketTimeoutMillis = 6_000
            }
        }.execute { resp ->
            if (resp.status.value !in 200..299) return@execute null
            val buffer = ByteArray(64)
            val read = resp.bodyAsChannel().readAvailable(buffer, 0, buffer.size)
            val rangeTotal = resp.headers["Content-Range"]
                ?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
            val fullLength = if (resp.status.value == 200) {
                resp.headers["Content-Length"]?.toLongOrNull()
            } else null
            val totalLength = rangeTotal ?: fullLength ?: stream.contentLength
            audioProbeError(buffer, read, totalLength)?.let { error ->
                CoreLogger.d("UncensorSources", "Внешний поток отклонён: $error")
                return@execute null
            }
            stream.copy(contentLength = totalLength)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CoreLogger.d("UncensorSources", "Внешний поток не прошёл Range-проверку: ${e.message}")
        null
    }

    // ---- Cobalt (аудио через инстанс — обход замедления googlevideo) ----

    private suspend fun streamCobalt(videoId: String): AudioStream? {
        val watch = "https://www.youtube.com/watch?v=$videoId"
        return raceFirst(12_000, cobaltPool.nextHosts(PARALLEL_INSTANCE_ATTEMPTS).map { host ->
            {
                val v10 = """{"url":${JsonPrimitive(watch)},"downloadMode":"audio","audioFormat":"mp3","filenameStyle":"basic"}"""
                var body = httpPostJson("$host/", v10)
                if (body == null) {
                    // старая форма API (до v10)
                    val legacy = """{"url":${JsonPrimitive(watch)},"isAudioOnly":true,"aFormat":"mp3"}"""
                    body = httpPostJson("$host/api/json", legacy)
                }
                val obj = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                val status = obj?.get("status")?.jsonPrimitive?.content
                val url = obj?.get("url")?.jsonPrimitive?.content
                if ((status == "tunnel" || status == "redirect" || status == "stream" || status == null) &&
                    !url.isNullOrBlank()
                ) {
                    cobaltPool.reportSuccess(host)
                    CoreLogger.d("UncensorSources", "Cobalt ($host): поток получен")
                    AudioStream(url = url, mimeType = "audio/mpeg", bitrate = 128_000, contentLength = null)
                } else {
                    cobaltPool.reportFailure(host)
                    null
                }
            }
        })
    }

    /**
     * Железный MediaPlayer многих устройств НЕ играет Opus в WebM
     * (Prepare failed / «Ошибка воспроизведения файла: null»), хотя
     * у webm-потоков битрейт чуть выше. AAC в MP4 (m4a) играют все —
     * выбираем его, даже если битрейт ниже; webm — только безальтернативно.
     */
    private fun List<AudioStream>.preferPlayable(): AudioStream? =
        filter { s -> "mp4" in s.mimeType || "aac" in s.mimeType || "mpeg" in s.mimeType }
            .maxByOrNull { it.bitrate }
            ?: maxByOrNull { it.bitrate }

    // ---- Piped streams ----

    private suspend fun streamPiped(videoId: String): AudioStream? =
        raceFirst(12_000, pipedPool.nextHosts(PARALLEL_INSTANCE_ATTEMPTS).map { host ->
            {
                val body = httpGet("$host/streams/$videoId")
                val obj = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                val streams = obj?.get("audioStreams")?.jsonArray
                val best = streams?.mapNotNull { f ->
                    val o = f as? JsonObject ?: return@mapNotNull null
                    val mime = o["mimeType"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    if (!mime.startsWith("audio/")) return@mapNotNull null
                    AudioStream(
                        url = o["url"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                        mimeType = mime,
                        bitrate = o["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                        contentLength = null,
                    )
                }?.preferPlayable()
                if (best != null) {
                    pipedPool.reportSuccess(host)
                    best
                } else {
                    pipedPool.reportFailure(host)
                    null
                }
            }
        })

    // ---- Invidious latest_version (local=true — через инстанс) ----

    private suspend fun streamInvidious(videoId: String): AudioStream? =
        raceFirst(12_000, invidiousPool.nextHosts(PARALLEL_INSTANCE_ATTEMPTS).map { host ->
            {
                var result: AudioStream? = null
                for ((itag, mime, br) in listOf(
                    // Сначала MP4/AAC (itag 140): MediaPlayer играет везде;
                    // webm/opus (251) — только если mp4 не отдался.
                    Triple("140", "audio/mp4", 128_000),
                    Triple("251", "audio/webm", 130_000),
                )) {
                    val resp = try {
                        client.get("$host/latest_version?id=$videoId&itag=$itag&local=true") {
                            header("User-Agent", BROWSER_UA)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        null
                    }
                    if (resp != null && resp.status.value in 200..299) {
                        val finalUrl = resp.call.request.url.toString()
                        if ("googlevideo" in finalUrl || finalUrl.startsWith(host)) {
                            result = AudioStream(url = finalUrl, mimeType = mime, bitrate = br, contentLength = null)
                            break
                        }
                    }
                }
                if (result != null) {
                    invidiousPool.reportSuccess(host)
                    result
                } else {
                    invidiousPool.reportFailure(host)
                    null
                }
            }
        })

    fun resetForTests() {
        listRefreshStarted = false
        pipedPool.resetFailures()
        invidiousPool.resetFailures()
        cobaltPool.resetFailures()
    }
}
