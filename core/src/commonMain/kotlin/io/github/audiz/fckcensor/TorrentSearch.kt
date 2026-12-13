package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import io.github.audiz.core.PortableConcurrentMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Поиск торрентов для «Воспроизвести/скачать с торрента».
 *
 * Протокол BitTorrent (DHT, пиры, магниты) в РФ не блокируется — работает
 * без VPN. А вот поисковые сайты блокируются, поэтому здесь пул движков
 * с зеркалами: берётся первый ответивший, результаты сливаются и
 * дедуплицируются по infohash. Каждый движок отдаёт infohash — magnet
 * собираем сами, никаких прямых ссылок на сайты в результате нет.
 *
 * Движки:
 *  - Nyaa RSS (nyaa.si + зеркала) — lossless-музыка, API в виде RSS;
 *  - SolidTorrents JSON API — агрегатор, отдаёт infohash напрямую;
 *  - Knaben JSON API — агрегатор TPB и др., отдаёт infohash напрямую;
 *  - RuTor scrape — русскоязычная музыка, infohash берётся из magnet;
 *  - NNM-Club scrape — гостевая выдача и прямые .torrent-файлы;
 *  - RuTracker scrape — используется только при фактически доступной гостевой выдаче;
 *  - 1337x scrape (зеркала) — классика, magnet добирается со страницы.
 *
 * Любой движок может отвалиться/уйти в блок — это нормально, остальные
 * продолжают. Статус каждого движка пишется в [lastEngineReport], чтобы
 * пользователь видел фактический ответ движка: пустую выдачу, Cloudflare,
 * HTTP-ошибку или нераспознанную разметку.
 *
 * Полный запрос («Исполнитель — Название (feat. ...) [2024]») и упрощённый
 * вариант всегда объединяются: точная выдача дополняется более широкой.
 */
object TorrentSearch {

    data class Result(
        val title: String,
        val infoHash: String,
        val sizeBytes: Long,
        val seeds: Int,
        val source: String,
        val topicId: String? = null,
    ) {
        val magnet: String get() = TorrentRegistry.magnetOf(infoHash, title)
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val client: HttpClient by lazy {
        HttpClient {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 10_000
                connectTimeoutMillis = 6_000
                socketTimeoutMillis = 10_000
            }
        }
    }

    /** У RuTracker и публичного шлюза холодный ответ может занимать больше 10 секунд.
     *  Это точечный бюджет только для RuTracker, остальные движки не замедляются. */
    private fun HttpRequestBuilder.ruTrackerTimeout() {
        timeout {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 8_000
            socketTimeoutMillis = 20_000
        }
    }

    /** Хосты-зеркала по движкам: первый живой побеждает. */
    private val NYAA_MIRRORS = listOf("https://nyaa.si", "https://nyaa.iss.ink")
    private val SOLID_MIRRORS = listOf("https://solidtorrents.to", "https://solidtorrents.net")
    private val KNABEN_API = "https://api.knaben.org/v1"
    private val X1337_MIRRORS = listOf(
        "https://1337x.to", "https://1337x.st", "https://x1337x.ws",
        "https://x1337x.eu", "https://x1337x.cc",
    )
    private val RUTOR_MIRRORS = listOf("https://rutor.is", "https://rutor.info")
    private val NNM_MIRRORS = listOf("https://nnmclub.to")
    // Пользовательская сессия и все части запроса сначала идут на .org:
    // POST, Referer, ссылки dl.php и страница входа используют один домен.
    internal val RUTRACKER_MIRRORS = listOf("https://rutracker.org", "https://rutracker.net")
    const val RUTRACKER_LOGIN_URL = "https://rutracker.org/forum/login.php"
    // Независимый публичный каталог TorAPI. Он нужен только как резервный
    // источник названий и infohash: пользовательские Cookie туда не передаются.
    private val TORAPI_MIRRORS = listOf("https://torapi.vercel.app", "https://toruapi.vercel.app")
    private const val RUTRACKER_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val AUDIO_EXT = listOf(".mp3", ".flac", ".m4a", ".aac", ".ogg", ".opus", ".wav")

    /**
     * Статус движков после последнего поиска, одной строкой для UI:
     * «Nyaa: 3 · Solid: недоступен · Knaben: 0 · 1337x: ошибка (HttpRequestTimeout)».
     * Пустая строка — поиск ещё не выполнялся.
     */
    @kotlin.concurrent.Volatile
    var lastEngineReport: String = ""
        private set

    /** Упрощённый запрос, которым последний поиск нашёл результаты (null — сработал исходный). */
    @kotlin.concurrent.Volatile
    var lastFallbackQuery: String? = null
        private set

    private var ruTrackerCookieProvider: () -> String = { "" }
    private var ruTrackerUserAgentProvider: () -> String = { "" }

    /** Cookies задаются только после явного входа пользователя; приложение не обходит права аккаунта. */
    fun configureRuTrackerSession(provider: () -> String) {
        ruTrackerCookieProvider = provider
    }

    /** UA должен принадлежать тому же браузеру, где пользователь получил свою сессию. */
    fun configureRuTrackerUserAgent(provider: () -> String) {
        ruTrackerUserAgentProvider = provider
    }

    fun normalizeRuTrackerUserAgent(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 512) return null
        // Только безопасная однострочная HTTP-значение: без CRLF, управляющих
        // символов и не-ASCII, который Android/OkHttp может отклонить.
        return value.takeIf { it.all { char -> char.code in 32..126 } }
    }

    internal fun ruTrackerRequestUserAgent(): String =
        normalizeRuTrackerUserAgent(ruTrackerUserAgentProvider()) ?: RUTRACKER_UA

    internal fun ruTrackerSessionProblem(): String? {
        val cookie = ruTrackerCookieProvider().trim()
        return if (cookie.contains("cf_clearance=", ignoreCase = true) &&
            normalizeRuTrackerUserAgent(ruTrackerUserAgentProvider()) == null
        ) {
            "для cf_clearance укажите User-Agent того же браузера"
        } else null
    }

    internal fun queryVariants(query: String): List<String> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        return listOfNotNull(q, simplifyQuery(q)?.takeUnless { it.equals(q, ignoreCase = true) })
    }

    /**
     * Поиск по всем движкам. Движки работают параллельно, результаты обоих
     * вариантов запроса дедуплицируются по infohash и сортируются по сидам.
     */
    suspend fun search(query: String, limit: Int = 20, includeRuTracker: Boolean = true): List<Result> {
        val q = query.trim()
        lastEngineReport = ""
        lastFallbackQuery = null
        engineFailStatus.clear()
        if (q.isBlank()) return emptyList()

        val variants = queryVariants(q)

        val merged = LinkedHashMap<String, Result>()
        val status = LinkedHashMap<String, String>()
        for ((idx, variant) in variants.withIndex()) {
            if (idx > 0) {
                CoreLogger.d("TorrentSearch", "Добавляю результаты упрощённого запроса: «$variant»")
            }
            // Движки независимы: ждём их параллельно, а не складываем четыре
            // сетевых таймаута. Слияние остаётся детерминированным.
            val outcomes = coroutineScope {
                val jobs = listOf(
                    async { runEngine("Nyaa", variant) { searchNyaa(it) } },
                    async { runEngine("Solid", variant) { searchSolid(it) } },
                    async { runEngine("Knaben", variant) { searchKnaben(it) } },
                    async { runEngine("RuTor", variant) { searchRuTor(it) } },
                    async { runEngine("NNM-Club", variant) { searchNnmClub(it) } },
                    if (includeRuTracker) async { runEngine("RuTracker", variant) { searchRuTracker(it) } } else null,
                    async { runEngine("1337x", variant) { search1337x(it) } },
                )
                jobs.filterNotNull().map { it.await() }
            }
            for (outcome in outcomes) {
                val previousStatus = status[outcome.name]
                status[outcome.name] = if (idx == 0 || previousStatus == null) outcome.status
                else "$previousStatus + $outcome.status"
                for (r in outcome.results) {
                    val key = r.infoHash.lowercase()
                    val previous = merged[key]
                    if (previous == null || r.seeds > previous.seeds) merged[key] = r
                }
            }
            if (idx > 0 && merged.isNotEmpty()) lastFallbackQuery = variant
        }
        lastEngineReport = status.entries.joinToString(" · ") { (k, v) -> "$k: $v" }
        CoreLogger.d("TorrentSearch", "Итог: ${merged.size} раздач ($lastEngineReport)")
        return merged.values
            .sortedWith(compareByDescending<Result> { it.seeds }.thenByDescending { it.sizeBytes })
            .take(limit)
    }

    private data class EngineOutcome(
        val name: String,
        val status: String,
        val results: List<Result>,
    )

    private suspend fun runEngine(
        name: String,
        query: String,
        block: suspend (String) -> List<Result>,
    ): EngineOutcome {
        val found = try {
            block(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val short = e::class.simpleName ?: "ошибка"
            CoreLogger.d("TorrentSearch", "Движок $name отвалился: $short: ${e.message}")
            return EngineOutcome(name, "ошибка ($short)", emptyList())
        }
        val message = engineFailStatus.remove(name) ?: "${found.size}"
        return EngineOutcome(name, message, found)
    }

    /**
     * Упрощение запроса для повторного поиска: убирает скобки, «feat. …»,
     * годы, хвосты «- Single/EP/Deluxe/…», обрезает до 6 слов.
     * null — упрощать нечего.
     */
    internal fun simplifyQuery(query: String): String? {
        var s = query
        s = s.replace(Regex("\\s*[\\(\\[][^\\)\\]]*[\\)\\]]"), " ")
        s = s.replace(Regex("(?i)\\b(feat\\.?|ft\\.|при\\s+уч\\.)\\s+.*$"), "")
        s = s.replace(Regex("(?i)\\s+[—\\-]\\s+(Single|EP|Live|Remaster(ed)?|Deluxe|Explicit|Version|Mix|Edit)\\b.*$"), "")
        s = s.replace(Regex("\\b(19|20)\\d{2}\\b"), " ")
        s = s.replace(Regex("[\\s\\u00A0]+"), " ").trim(' ', '—', '-', '–')
        if (s.length < 3) return null
        val words = s.split(" ").filter { it.isNotBlank() && it != "—" && it != "-" && it != "–" }
        s = words.take(6).joinToString(" ")
        return if (s.equals(query.trim(), ignoreCase = true)) null else s
    }

    private class EngineResponseException(message: String) : Exception(message)

    private suspend fun checkedBody(resp: HttpResponse): String {
        val body = resp.bodyAsText()
        if (resp.status.value !in 200..299) {
            throw EngineResponseException(httpErrorSummary(resp.status.value, body))
        }
        return body
    }

    internal fun httpErrorSummary(status: Int, body: String): String {
        if (isCloudflare(body)) return "HTTP $status (Cloudflare)"
        if (status == 402) return "HTTP 402: шлюз требует оплату"
        val detail = body
            .replace(Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1>"), " ")
            .replace(Regex("<[^>]*>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(140)
        return "HTTP $status" + if (detail.isNotEmpty()) ": $detail" else ""
    }

    private fun isCloudflare(body: String): Boolean {
        val lower = body.lowercase()
        return "cf-chl" in lower || "cloudflare" in lower || "just a moment" in lower
    }

    private fun malformedBody(body: String, expected: String): String = when {
        isCloudflare(body) -> "Cloudflare"
        expected == "JSON" && body.trimStart().startsWith("<") -> "не-JSON (HTML)"
        expected == "RSS" && "<rss" !in body.lowercase() && "<feed" !in body.lowercase() -> "не-RSS ответ"
        else -> "некорректный $expected"
    }

    /** Nyaa: RSS с infohash в каждой записи. category 2_0 — Audio. */
    internal suspend fun searchNyaa(query: String): List<Result> {
        val enc = formEncode(query.replace(" ", "+"))
        var responded = false
        var problem: String? = null
        for (base in NYAA_MIRRORS) {
            try {
                val xml = client.get("$base/?page=rss&c=2_0&f=0&q=$enc") {
                    header("User-Agent", BROWSER_UA)
                    header("Accept", "application/rss+xml, application/xml;q=0.9, */*;q=0.8")
                }.let { checkedBody(it) }
                if ("<rss" !in xml.lowercase() && "<feed" !in xml.lowercase()) {
                    problem = malformedBody(xml, "RSS")
                    continue
                }
                responded = true
                val parsed = parseNyaaRss(xml)
                if (parsed.isNotEmpty()) return parsed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName
            }
        }
        engineFail("Nyaa", responded, problem)
        return emptyList()
    }

    /** Разбор RSS Nyaa: <item>…<nyaa:infoHash>…</nyaa:infoHash>…. */
    internal fun parseNyaaRss(xml: String): List<Result> {
        val out = ArrayList<Result>()
        val items = xml.split("<item>").drop(1)
        for (item in items) {
            val title = tagText(item, "title") ?: continue
            val hash = runCatching {
                // пространство имён может быть nyaa:/nyaa2: — ищем по суффиксу
                val m = Regex("<[A-Za-z0-9_]*:?infoHash>([^<]+)</").find(item)
                m?.groupValues?.get(1)?.trim()
            }.getOrNull()?.takeIf { it.length == 40 } ?: continue
            val size = humanSizeToBytes(tagText(item, "size") ?: "")
            val seeds = tagText(item, "seeders")?.toIntOrNull() ?: 0
            out.add(Result(title = decodeEntities(title), infoHash = hash.lowercase(), sizeBytes = size, seeds = seeds, source = "Nyaa"))
        }
        return out
    }

    /** SolidTorrents: публичный JSON API. */
    internal suspend fun searchSolid(query: String): List<Result> {
        val enc = formEncode(query.replace(" ", "+"))
        var responded = false
        var problem: String? = null
        for (base in SOLID_MIRRORS) {
            try {
                val text = client.get("$base/api/v1/search?q=$enc&limit=20&sort=seeders") {
                    header("User-Agent", BROWSER_UA)
                    header("Accept", "application/json")
                }.let { checkedBody(it) }
                if (!text.trimStart().startsWith("{")) {
                    problem = malformedBody(text, "JSON")
                    continue
                }
                responded = true
                val parsed = parseSolidJson(text)
                if (parsed.isNotEmpty()) return parsed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName
            }
        }
        engineFail("Solid", responded, problem)
        return emptyList()
    }

    /** Разбор ответа SolidTorrents: {"results":[{"title","infoHash","size","seeders"}]}. */
    internal fun parseSolidJson(text: String): List<Result> {
        val root = json.parseToJsonElement(text).jsonObject
        val arr = root["results"]?.jsonArray ?: return emptyList()
        val out = ArrayList<Result>()
        for (el in arr) {
            val o = el.jsonObject
            val hash = o["infoHash"]?.jsonPrimitive?.content?.trim()?.takeIf { it.length == 40 } ?: continue
            val title = o["title"]?.jsonPrimitive?.content ?: continue
            val size = o["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            val seeds = o["seeders"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            out.add(Result(title = title, infoHash = hash.lowercase(), sizeBytes = size, seeds = seeds, source = "Solid"))
        }
        return out
    }

    /** Knaben: актуальная snake_case-схема API, категория 1000000 — Audio. */
    internal fun knabenRequestBody(query: String): String =
        "{\"query\":${jsonQuote(query)},\"search_type\":\"100%\"," +
            "\"search_field\":\"title\",\"categories\":[1000000]," +
            "\"from\":0,\"size\":50,\"order_by\":\"seeders\"," +
            "\"order_direction\":\"desc\",\"hide_xxx\":true,\"hide_unsafe\":true}"

    internal suspend fun searchKnaben(query: String): List<Result> {
        val body = knabenRequestBody(query)
        return try {
            val text = client.post(KNABEN_API) {
                header("Content-Type", "application/json")
                header("Accept", "application/json")
                header("User-Agent", BROWSER_UA)
                setBody(body)
            }.let { checkedBody(it) }
            if (!text.trimStart().startsWith("{")) {
                engineFail("Knaben", responded = false, problem = malformedBody(text, "JSON"))
                return emptyList()
            }
            val parsed = parseKnabenJson(text)
            if (parsed.isEmpty()) engineFail("Knaben", responded = true)
            parsed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            engineFail("Knaben", responded = false, problem = e.message ?: e::class.simpleName)
            emptyList()
        }
    }

    /** Разбор ответа Knaben: {"hits":[{"title","hash","seeders","bytes"}]}. */
    internal fun parseKnabenJson(text: String): List<Result> {
        val root = json.parseToJsonElement(text).jsonObject
        val arr = root["hits"]?.jsonArray ?: return emptyList()
        val out = ArrayList<Result>()
        for (el in arr) {
            val o = runCatching { el.jsonObject }.getOrNull() ?: continue
            val hash = o["hash"]?.jsonPrimitive?.content?.trim()
                ?.takeIf { it.length == 40 } ?: continue
            val title = o["title"]?.jsonPrimitive?.content ?: continue
            val seeds = o["seeders"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            val size = o["bytes"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            out.add(Result(title = title, infoHash = hash.lowercase(), sizeBytes = size, seeds = seeds, source = "Knaben"))
        }
        return out
    }

    /** RuTor: русскоязычный каталог, категория 2 — музыка. */
    internal suspend fun searchRuTor(query: String): List<Result> {
        val enc = formEncode(query.replace(" ", "+"))
        var responded = false
        var problem: String? = null
        for (base in RUTOR_MIRRORS) {
            try {
                val html = client.get("$base/search/0/2/100/2/$enc") {
                    header("User-Agent", BROWSER_UA)
                    header("Accept", "text/html,application/xhtml+xml")
                    header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
                }.let { checkedBody(it) }
                val parsed = parseRuTorList(html)
                if (parsed.isNotEmpty()) return parsed
                responded = true
                problem = if ("/search/" in html && "magnet:" !in html) null else "страница не распознана"
                if (problem == null) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName
            }
        }
        engineFail("RuTor", responded, problem)
        return emptyList()
    }

    /** Фактическая разметка RuTor: magnet и название в одной строке tr.gai/tum. */
    internal fun parseRuTorList(html: String): List<Result> {
        val options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        val out = ArrayList<Result>()
        for (match in Regex("<tr\\b[^>]*>(.*?)</tr>", options).findAll(html)) {
            val row = match.groupValues[1]
            val hash = Regex("magnet:\\?xt=urn:btih:([0-9a-fA-F]{40})", RegexOption.IGNORE_CASE)
                .find(row)?.groupValues?.get(1) ?: continue
            val title = Regex("<a\\b[^>]*href\\s*=\\s*[\"'][^\"']*/torrent/[^\"']+[\"'][^>]*>(.*?)</a>", options)
                .find(row)?.groupValues?.get(1)?.let { decodeEntities(stripHtml(it)).trim() }
                ?.takeIf { it.isNotBlank() } ?: continue
            val size = Regex("<td\\b[^>]*>([\\d.,]+(?:&nbsp;|\\s)+[KMGT]i?B)</td>", options)
                .find(row)?.groupValues?.get(1)?.let { humanSizeToBytes(decodeEntities(it)) } ?: 0L
            val seeds = Regex("<span\\b[^>]*class\\s*=\\s*[\"']green[\"'][^>]*>(.*?)</span>", options)
                .find(row)?.groupValues?.get(1)?.let { decodeEntities(stripHtml(it)) }
                ?.filter(Char::isDigit)?.toIntOrNull() ?: 0
            out.add(Result(title, hash.lowercase(), size, seeds, "RuTor"))
        }
        return out.distinctBy { it.infoHash }
    }

    internal data class TorApiRow(
        val draft: Result,
        val id: String,
        val hash: String?,
    )

    /** Строки поиска TorAPI: Name/Title, Id, Size, Seeds и иногда готовый Hash. */
    internal fun parseTorApiTitleResults(body: String, source: String): List<TorApiRow> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: throw EngineResponseException(malformedBody(body, "JSON"))
        val array = when (root) {
            is kotlinx.serialization.json.JsonArray -> root
            is kotlinx.serialization.json.JsonObject -> {
                val result = (root["Result"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content.orEmpty()
                // Это штатный ответ TorAPI, а не сломанный JSON и не HTTP-ошибка.
                if ("no matches" in result.lowercase()) {
                    kotlinx.serialization.json.JsonArray(emptyList())
                } else {
                    throw EngineResponseException(malformedBody(body, "JSON"))
                }
            }
            else -> throw EngineResponseException(malformedBody(body, "JSON"))
        }
        return array.mapNotNull { element ->
            val obj = element as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            fun value(vararg names: String): String = names.firstNotNullOfOrNull { name ->
                (obj[name] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            }.orEmpty()
            val title = value("Name", "Title").trim()
            val id = value("Id").trim()
            if (title.isBlank() || id.isBlank()) return@mapNotNull null
            val sizeText = value("Size")
            val size = sizeText.toLongOrNull() ?: humanSizeToBytes(sizeText)
            val hash = value("Hash").trim().lowercase().takeIf {
                it.length == 40 && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
            }
            TorApiRow(
                draft = Result(
                    title = title,
                    infoHash = hash.orEmpty(),
                    sizeBytes = size,
                    seeds = value("Seeds").filter(Char::isDigit).toIntOrNull() ?: 0,
                    source = source.removeSuffix(" API"),
                ),
                id = id,
                hash = hash,
            )
        }.distinctBy { it.id }
    }

    /** Детальная карточка TorAPI отдаёт публичный infohash/magnet без логина. */
    internal fun parseTorApiInfoHash(body: String): String? {
        val array = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
        val obj = array.firstOrNull() as? kotlinx.serialization.json.JsonObject ?: return null
        val direct = (obj["Hash"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        if (direct.length == 40 && direct.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            return direct.lowercase()
        }
        val magnet = (obj["Magnet"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        return Regex("btih:([0-9a-fA-F]{40})").find(magnet)?.groupValues?.get(1)?.lowercase()
    }

    /** Строка каталога, у которого infohash находится внутри .torrent-файла. */
    internal data class TorrentFileRow(val draft: Result, val downloadUrl: String)

    /** NNM-Club: гостевая выдача и download.php?id=… отдают настоящий
     *  application/x-bittorrent. Infohash вычисляем из исходного info-словаря. */
    internal suspend fun searchNnmClub(query: String): List<Result> =
        searchTorrentFileCatalog("NNM-Club", NNM_MIRRORS, query, ::parseNnmClubList)

    /** Сначала используется прямой поиск с сессией пользователя. Если сайт
     *  недоступен или .torrent не отдан, публичный TorAPI ищет те же раздачи
     *  и получает их infohash по id. Это отдельный открытый каталог, а не
     *  обход Cloudflare: Cookie и User-Agent пользовательской сессии ему не
     *  передаются. Ошибки сайта и API не превращаются в «0 результатов». */
    internal suspend fun searchRuTracker(query: String): List<Result> = coroutineScope {
        val sessionProblem = ruTrackerSessionProblem()
        // Сайт с пользовательской сессией и независимый публичный каталог
        // работают одновременно. До API не нужно ждать два таймаута зеркал;
        // Cookie/UA сессии в API по-прежнему не передаются.
        val directJob = async {
            if (sessionProblem == null) {
                // Cookie/cf_clearance с .org нельзя отправлять на .net: это другой
                // домен и другая антибот-сессия. Для авторизованного входа остаёмся
                // на том домене, где пользователь прошёл проверку.
                val mirrors = if (ruTrackerCookieProvider().isBlank()) {
                    RUTRACKER_MIRRORS
                } else {
                    listOf(RUTRACKER_MIRRORS.first())
                }
                searchTorrentFileCatalog("RuTracker", mirrors, query, ::parseRuTrackerList)
            } else {
                emptyList()
            }
        }
        val apiJob = async { searchRuTrackerTorApi(query) }
        var direct: List<Result>? = null
        var fromApi: List<Result>? = null
        while (direct == null || fromApi == null) {
            var successful: List<Result>? = null
            kotlinx.coroutines.selects.select<Unit> {
                if (direct == null) {
                    directJob.onAwait { result ->
                        direct = result
                        if (result.isNotEmpty()) successful = result
                    }
                }
                if (fromApi == null) {
                    apiJob.onAwait { result ->
                        fromApi = result
                        if (result.isNotEmpty()) successful = result
                    }
                }
            }
            successful?.let {
                directJob.cancel()
                apiJob.cancel()
                engineFailStatus.remove("RuTracker")
                engineFailStatus.remove("RuTracker API")
                return@coroutineScope it
            }
        }
        val directStatus = sessionProblem ?: engineFailStatus["RuTracker"]
        val apiStatus = engineFailStatus["RuTracker API"]
        engineFailStatus.remove("RuTracker API")
        when {
            directStatus == null -> Unit
            apiStatus == null -> engineFail("RuTracker", responded = false, problem = directStatus)
            directStatus == "0" && apiStatus == "0" -> engineFail("RuTracker", responded = true)
            else -> engineFail(
                "RuTracker",
                responded = false,
                problem = "сайт: $directStatus; публичный API: $apiStatus",
            )
        }
        emptyList()
    }

    internal fun torApiTitleUrl(base: String, query: String): String =
        "${base.trimEnd('/')}/api/search/title/rutracker?query=${formEncode(query.trim())}&page=0"

    internal fun torApiIdUrl(base: String, id: String): String =
        "${base.trimEnd('/')}/api/search/id/rutracker?query=${formEncode(id.trim())}"

    private suspend fun searchRuTrackerTorApi(query: String): List<Result> {
        var validEmpty = false
        var problem: String? = null
        for (base in TORAPI_MIRRORS) {
            try {
                val body = client.get(torApiTitleUrl(base, query)) {
                    ruTrackerTimeout()
                    header("User-Agent", BROWSER_UA)
                    header("Accept", "application/json")
                }.let { checkedBody(it) }
                val rows = parseTorApiTitleResults(body, "RuTracker API")
                if (rows.isEmpty()) {
                    validEmpty = true
                    problem = null
                    break
                }
                validEmpty = false
                val resolved = resolveTorApiRows(rows) { id ->
                    val detail = client.get(torApiIdUrl(base, id)) {
                        ruTrackerTimeout()
                        header("User-Agent", BROWSER_UA)
                        header("Accept", "application/json")
                    }.let { checkedBody(it) }
                    parseTorApiInfoHash(detail)
                }
                if (resolved.isNotEmpty()) return resolved
                problem = "раздачи найдены, но infohash/magnet недоступны"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName
            }
        }
        engineFail("RuTracker API", responded = validEmpty, problem = problem)
        return emptyList()
    }

    internal suspend fun resolveTorApiRows(
        rows: List<TorApiRow>,
        fetchHash: suspend (String) -> String?,
    ): List<Result> = coroutineScope {
        rows.sortedByDescending { it.draft.seeds }.take(8).map { row ->
            async {
                try {
                    val hash = row.hash ?: fetchHash(row.id)
                    val validHash = hash?.trim()?.lowercase()?.takeIf {
                        it.length == 40 && it.all { char -> char.isDigit() || char in 'a'..'f' }
                    } ?: return@async null
                    row.draft.copy(infoHash = validHash)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }.mapNotNull { it.await() }.distinctBy { it.infoHash }
    }

    private suspend fun searchTorrentFileCatalog(
        source: String,
        mirrors: List<String>,
        query: String,
        parser: (String, String) -> List<TorrentFileRow>,
    ): List<Result> {
        val enc = formEncode(query.replace(" ", "+"))
        var validEmpty = false
        var problem: String? = null
        torrentFileProblems.remove(source)
        for (base in mirrors) {
            try {
                val catalogBase = "$base/forum"
                val response = if (source == "RuTracker") {
                    val sessionCookie = ruTrackerCookieProvider().trim()
                    val sessionUserAgent = ruTrackerRequestUserAgent()
                    client.post("$catalogBase/tracker.php") {
                        ruTrackerTimeout()
                        header("User-Agent", sessionUserAgent)
                        header("Accept", "text/html,application/xhtml+xml")
                        header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
                        header("Content-Type", "application/x-www-form-urlencoded")
                        header("Referer", "$catalogBase/tracker.php")
                        sessionCookie.takeIf { it.isNotEmpty() }?.let { header("Cookie", it) }
                        setBody(ruTrackerSearchBody(query))
                    }
                } else {
                    client.get("$catalogBase/tracker.php?nm=$enc") {
                        header("User-Agent", BROWSER_UA)
                        header("Accept", "text/html,application/xhtml+xml")
                        header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
                    }
                }
                val html = checkedBody(response)
                val rows = parser(html, catalogBase)
                if (rows.isEmpty()) {
                    if ("tracker.php" in html && ("id=\"nm\"" in html || "id='nm'" in html || "name=\"nm\"" in html)) {
                        validEmpty = true
                        problem = null
                    } else {
                        problem = if (isCloudflare(html)) "Cloudflare" else "страница не распознана"
                    }
                    continue
                }
                val out = fetchTorrentFileRows(rows)
                if (out.isNotEmpty()) {
                    torrentFileProblems.remove(source)
                    return out
                }
                validEmpty = false
                val downloadProblem = torrentFileProblems[source]
                problem = when {
                    downloadProblem != null -> "раздачи найдены; .torrent: $downloadProblem"
                    source == "RuTracker" ->
                        "раздачи найдены, но .torrent требует входа или недоступен аккаунту"
                    else -> "torrent-файлы или infohash недоступны гостю"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName
            }
        }
        engineFail(source, validEmpty, problem)
        return emptyList()
    }

    private suspend fun fetchTorrentFileRows(rows: List<TorrentFileRow>): List<Result> = coroutineScope {
        rows.sortedByDescending { it.draft.seeds }.take(8).map { row ->
            async {
                try {
                    val response = client.get(row.downloadUrl) {
                        if (row.draft.source == "RuTracker") ruTrackerTimeout()
                        header("User-Agent", if (row.draft.source == "RuTracker") ruTrackerRequestUserAgent() else BROWSER_UA)
                        header("Accept", "application/x-bittorrent, application/octet-stream;q=0.9, */*;q=0.8")
                        header("Referer", row.downloadUrl.substringBefore("/download.php").substringBefore("/dl.php") + "/")
                        if (row.draft.source == "RuTracker") {
                            ruTrackerCookieProvider().trim().takeIf { it.isNotEmpty() }?.let { header("Cookie", it) }
                        }
                    }
                    val bytes = response.bodyAsBytes()
                    if (response.status.value !in 200..299) {
                        val body = runCatching { bytes.decodeToString() }.getOrDefault("")
                        torrentFileProblems[row.draft.source] = httpErrorSummary(response.status.value, body)
                        return@async null
                    }
                    val hash = torrentInfoHash(bytes)
                    if (hash == null) {
                        val body = runCatching { bytes.decodeToString() }.getOrDefault("")
                        if (isCloudflare(body)) torrentFileProblems[row.draft.source] = "Cloudflare"
                        return@async null
                    }
                    row.draft.copy(infoHash = hash)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    torrentFileProblems[row.draft.source] =
                        (e.message ?: e::class.simpleName ?: "ошибка загрузки").take(160)
                    null
                }
            }
        }.mapNotNull { it.await() }.distinctBy { it.infoHash }
    }

    internal fun parseNnmClubList(html: String, base: String = "https://nnmclub.to/forum"): List<TorrentFileRow> =
        parseTorrentFileList(html, base, "NNM-Club")

    internal fun parseRuTrackerList(html: String, base: String = "https://rutracker.org/forum"): List<TorrentFileRow> =
        parseTorrentFileList(html, base, "RuTracker")

    private fun parseTorrentFileList(html: String, base: String, source: String): List<TorrentFileRow> {
        val options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        val anchorRe = Regex("<a\\b([^>]*)>(.*?)</a>", options)
        val out = ArrayList<TorrentFileRow>()
        for (rowMatch in Regex("<tr\\b[^>]*>(.*?)</tr>", options).findAll(html)) {
            val row = rowMatch.groupValues[1]
            val anchors = anchorRe.findAll(row).toList()
            val titleAnchor = anchors.firstOrNull { anchor ->
                val attrs = anchor.groupValues[1]
                val href = htmlAttribute(attrs, "href").orEmpty()
                ("topictitle" in attrs || "t-title" in attrs) && "viewtopic.php" in href
            } ?: continue
            val title = decodeEntities(stripHtml(titleAnchor.groupValues[2])).trim()
            if (title.isBlank()) continue
            val topicHref = decodeEntities(htmlAttribute(titleAnchor.groupValues[1], "href").orEmpty())
            val downloadHref = anchors.firstNotNullOfOrNull { anchor ->
                htmlAttribute(anchor.groupValues[1], "href")
                    ?.takeIf { "download.php" in it || "dl.php" in it }
                    ?.let(::decodeEntities)
            } ?: topicHref.substringAfter("viewtopic.php?t=", "").substringBefore('&').toLongOrNull()
                ?.let { "dl.php?t=$it" }
                ?: continue
            val size = Regex("<u>\\s*(\\d+)\\s*</u>", RegexOption.IGNORE_CASE)
                .find(row)?.groupValues?.get(1)?.toLongOrNull()
                ?: humanSizeToBytes(decodeEntities(stripHtml(row)))
            val seeds = Regex(
                "<td\\b[^>]*class\\s*=\\s*[\"'][^\"']*seedmed[^\"']*[\"'][^>]*>(.*?)</td>",
                options,
            ).find(row)?.groupValues?.get(1)?.let { decodeEntities(stripHtml(it)) }
                ?.filter(Char::isDigit)?.toIntOrNull() ?: 0
            val downloadUrl = absoluteUrl(base, downloadHref)
            out += TorrentFileRow(
                Result(title = title, infoHash = "", sizeBytes = size, seeds = seeds, source = source),
                downloadUrl,
            )
        }
        return out.distinctBy { it.downloadUrl }
    }

    /** 1337x: HTML-выдача, magnet добираем со страниц торрентов (топ-8). */
    internal suspend fun search1337x(query: String): List<Result> {
        val slug = query.trim().replace(Regex("\\s+"), "-")
        var validEmptyResponse = false
        var problem: String? = null
        for (base in X1337_MIRRORS) {
            try {
                val html = client.get("$base/search/$slug/1/") {
                    header("User-Agent", BROWSER_UA)
                    header("Accept", "text/html,application/xhtml+xml")
                }.let { checkedBody(it) }
                if (isCloudflare(html) && "coll-1 name" !in html) {
                    problem = "Cloudflare"
                    continue
                }
                val rows = parse1337xList(html, base)
                if (rows.isEmpty()) {
                    if (isEmpty1337xPage(html)) {
                        validEmptyResponse = true
                        problem = null
                    } else {
                        problem = "страница не распознана"
                    }
                    continue
                }
                // Страницы раздач тоже загружаются параллельно: до восьми
                // отдельных таймаутов больше не складываются в один долгий.
                val out = coroutineScope {
                    rows.take(8).map { row ->
                        async {
                            try {
                                val page = client.get(row.second) {
                                    header("User-Agent", BROWSER_UA)
                                    header("Accept", "text/html,application/xhtml+xml")
                                }.let { checkedBody(it) }
                                val magnet = Regex("magnet:\\?xt=urn:btih:([0-9a-fA-F]{40})").find(page)
                                    ?: return@async null
                                row.first.copy(infoHash = magnet.groupValues[1].lowercase())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                    }.mapNotNull { it.await() }
                }
                if (out.isNotEmpty()) return out
                validEmptyResponse = false
                problem = "magnet-ссылки не найдены"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName
            }
        }
        engineFail("1337x", validEmptyResponse, problem)
        return emptyList()
    }

    internal fun isEmpty1337xPage(html: String): Boolean {
        val lower = html.lowercase()
        if (listOf("no results", "nothing found", "0 results", "ничего не найдено").any { it in lower }) {
            return true
        }
        return "table-list" in lower && "/torrent/" !in lower && "coll-1" !in lower
    }

    /** Строки выдачи 1337x: Pair(черновик Result без infoHash, URL страницы). */
    internal fun parse1337xList(html: String, base: String = X1337_MIRRORS.first()): List<Pair<Result, String>> {
        val options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        val trRe = Regex("<tr\\b[^>]*>(.*?)</tr>", options)
        val cellRe = Regex("<td\\b([^>]*)>(.*?)</td>", options)
        val classRe = Regex("class\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
        val linkRe = Regex(
            "<a\\b[^>]*href\\s*=\\s*[\"']([^\"']*/torrent/[^\"']+)[\"'][^>]*>(.*?)</a>",
            options,
        )
        val rowBlocks = trRe.findAll(html).map { it.groupValues[1] }.toList().ifEmpty { listOf(html) }
        val out = ArrayList<Pair<Result, String>>()
        for (block in rowBlocks) {
            val cells = cellRe.findAll(block).toList()
            val nameCell = cells.firstOrNull { cell ->
                val classes = classRe.find(cell.groupValues[1])?.groupValues?.get(1)?.lowercase().orEmpty()
                "coll-1" in classes || Regex("\\bname\\b").containsMatchIn(classes)
            } ?: continue
            val link = linkRe.find(nameCell.groupValues[2]) ?: continue
            val pagePath = decodeEntities(link.groupValues[1].trim())
            val title = decodeEntities(stripHtml(link.groupValues[2])).trim()
            if (title.isBlank()) continue

            fun cellText(predicate: (String) -> Boolean): String = cells.firstOrNull { cell ->
                val classes = classRe.find(cell.groupValues[1])?.groupValues?.get(1)?.lowercase().orEmpty()
                predicate(classes)
            }?.groupValues?.get(2)?.let { decodeEntities(stripHtml(it)).trim() }.orEmpty()

            val seedsText = cellText { "coll-2" in it || "seeds" in it }.ifBlank {
                // Старые/повреждённые шаблоны иногда вкладывают следующий <td>
                // внутрь name-ячейки. Сохраняем совместимость с такой разметкой.
                Regex(
                    "<td\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:coll-2|seeds)[^\"']*[\"'][^>]*>(.*?)</td>",
                    options,
                ).find(block)?.groupValues?.get(1)?.let { decodeEntities(stripHtml(it)).trim() }.orEmpty()
            }
            val seeds = seedsText.filter(Char::isDigit).toIntOrNull() ?: 0
            val sizeText = cellText { "coll-3" in it || "size" in it }.ifBlank {
                Regex(
                    "<td\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:coll-3|size)[^\"']*[\"'][^>]*>(.*?)</td>",
                    options,
                ).find(block)?.groupValues?.get(1)?.let { decodeEntities(stripHtml(it)).trim() }.orEmpty()
            }
            val size = humanSizeToBytes(sizeText)
            val host = base.trimEnd('/')
            val pageUrl = when {
                pagePath.startsWith("http", ignoreCase = true) -> pagePath
                pagePath.startsWith("//") -> "https:$pagePath"
                pagePath.startsWith("/") -> "$host$pagePath"
                else -> "$host/$pagePath"
            }
            out.add(Result(title = title, infoHash = "", sizeBytes = size, seeds = seeds, source = "1337x") to pageUrl)
        }
        return out.distinctBy { it.second }
    }

    /** Подходит ли файл под «аудио» по имени. */
    fun isAudioFileName(name: String): Boolean {
        val lower = name.lowercase()
        return AUDIO_EXT.any { lower.endsWith(it) }
    }

    /** Первый (самый раздаваемый) результат, похожий на аудио/дискографию. null — не найдено. */
    fun pickBest(results: List<Result>): Result? =
        results.firstOrNull { r ->
            val n = r.title.lowercase()
            isAudioFileName(n) ||
                listOf("flac", "mp3", "320", "lossless", "album", "discography", "альбом").any { n.contains(it) }
        } ?: results.firstOrNull()

    private val engineFailStatus = PortableConcurrentMap<String, String>()
    private val torrentFileProblems = PortableConcurrentMap<String, String>()

    /** Валидный пустой ответ — «0»; HTTP/Cloudflare/таймаут — не маскируем под 0. */
    private fun engineFail(name: String, responded: Boolean, problem: String? = null) {
        engineFailStatus[name] = when {
            responded -> "0"
            !problem.isNullOrBlank() -> problem.take(160)
            else -> "недоступен"
        }
    }

    /** POST tracker.php исторически принимает nm в Windows-1251, а не UTF-8 GET. */
    internal fun ruTrackerSearchBody(query: String): String = buildString {
        append("nm=")
        for (char in query.trim()) {
            when {
                char == ' ' -> append('+')
                char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
                    char == '-' || char == '_' || char == '.' || char == '~' -> append(char)
                else -> {
                    val byte = windows1251Byte(char)
                    append('%')
                    append(byte.toString(16).uppercase().padStart(2, '0'))
                }
            }
        }
    }

    private fun windows1251Byte(char: Char): Int {
        val c = char.code
        return when (c) {
            in 0..0x7F -> c
            0x0401 -> 0xA8
            0x0451 -> 0xB8
            in 0x0410..0x044F -> c - 0x0410 + 0xC0
            0x0402 -> 0x80; 0x0403 -> 0x81; 0x0453 -> 0x83
            0x0409 -> 0x8A; 0x040A -> 0x8C; 0x040C -> 0x8D; 0x040B -> 0x8E; 0x040F -> 0x8F
            0x0452 -> 0x90; 0x0459 -> 0x9A; 0x045A -> 0x9C; 0x045C -> 0x9D; 0x045B -> 0x9E; 0x045F -> 0x9F
            0x040E -> 0xA1; 0x045E -> 0xA2; 0x0408 -> 0xA3; 0x0490 -> 0xA5
            0x0404 -> 0xAA; 0x0407 -> 0xAF; 0x0406 -> 0xB2; 0x0456 -> 0xB3; 0x0491 -> 0xB4
            0x0454 -> 0xBA; 0x0458 -> 0xBC; 0x0405 -> 0xBD; 0x0455 -> 0xBE; 0x0457 -> 0xBF
            0x201A -> 0x82; 0x201E -> 0x84; 0x2026 -> 0x85; 0x2020 -> 0x86; 0x2021 -> 0x87
            0x20AC -> 0x88; 0x2030 -> 0x89; 0x2039 -> 0x8B; 0x2018 -> 0x91; 0x2019 -> 0x92
            0x201C -> 0x93; 0x201D -> 0x94; 0x2022 -> 0x95; 0x2013 -> 0x96; 0x2014 -> 0x97
            0x2122 -> 0x99; 0x203A -> 0x9B; 0x2116 -> 0xB9
            0x00A0 -> 0xA0; 0x00A4 -> 0xA4; 0x00A6 -> 0xA6; 0x00A7 -> 0xA7
            0x00A9 -> 0xA9; 0x00AB -> 0xAB; 0x00AC -> 0xAC; 0x00AD -> 0xAD; 0x00AE -> 0xAE
            0x00B0 -> 0xB0; 0x00B1 -> 0xB1; 0x00B5 -> 0xB5; 0x00B6 -> 0xB6; 0x00B7 -> 0xB7; 0x00BB -> 0xBB
            else -> '?'.code
        }
    }

    /** application/x-www-form-urlencoded (RFC 3986 unreserved + %XX). */
    internal fun formEncode(s: String): String = buildString {
        for (c in s) {
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '-' || c == '_' || c == '.' || c == '~' || c == '+'
            ) {
                append(c)
            } else {
                for (b in c.toString().encodeToByteArray()) {
                    append('%')
                    append((b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
                }
            }
        }
    }

    /** "1.4 GiB" / "700 MB" / "12,3 GB" → байты. */
    internal fun humanSizeToBytes(s: String): Long {
        val m = Regex("""([\d.,]+)\s*([KMGT]i?B|bytes?)""", RegexOption.IGNORE_CASE).find(s)
            ?: return 0L
        val num = m.groupValues[1].replace(",", ".").toDoubleOrNull() ?: return 0L
        val mult = when (m.groupValues[2].first().uppercaseChar()) {
            'K' -> 1024.0
            'M' -> 1024.0 * 1024
            'G' -> 1024.0 * 1024 * 1024
            'T' -> 1024.0 * 1024 * 1024 * 1024
            else -> 1.0
        }
        return (num * mult).toLong()
    }

    /** Текст тега; префикс пространства имён опционален (<size> или <nyaa:size>). */
    private fun tagText(item: String, tag: String): String? =
        Regex("<[A-Za-z0-9_]*:?${Regex.escape(tag)}>([^<]*)</[A-Za-z0-9_]*:?${Regex.escape(tag)}>")
            .find(item)?.groupValues?.get(1)

    private fun jsonQuote(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
        append('"')
    }

    private fun htmlAttribute(attributes: String, name: String): String? =
        Regex("${Regex.escape(name)}\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(attributes)?.groupValues?.get(1)

    private fun absoluteUrl(base: String, path: String): String {
        val host = base.trimEnd('/')
        return when {
            path.startsWith("http", ignoreCase = true) -> path
            path.startsWith("//") -> "https:$path"
            path.startsWith("/") -> {
                val schemeEnd = host.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: 0
                val firstSlash = host.indexOf('/', schemeEnd)
                val origin = if (firstSlash >= 0) host.substring(0, firstSlash) else host
                "$origin$path"
            }
            else -> "$host/$path"
        }
    }

    private fun stripHtml(s: String): String = s
        .replace(Regex("<[^>]*>"), " ")
        .replace(Regex("\\s+"), " ")

    private fun decodeEntities(s: String): String {
        val named = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
            .replace("&nbsp;", " ")
        return Regex("&#(x[0-9a-fA-F]+|[0-9]+);").replace(named) { match ->
            val token = match.groupValues[1]
            val code = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull()
            }
            code?.takeIf { it in 0..0x10FFFF }?.let { Char(it).toString() } ?: match.value
        }
    }
}

/** SHA-1 считается по точному исходному bencode-диапазону info. Повторное
 *  кодирование словаря здесь нельзя использовать: порядок и представление
 *  байтов обязаны остаться теми же, иначе infohash изменится. */
internal fun torrentInfoHash(bytes: ByteArray): String? {
    if (bytes.size < 4 || bytes[0] != 'd'.code.toByte()) return null
    var cursor = 1
    while (cursor < bytes.size && bytes[cursor] != 'e'.code.toByte()) {
        val keyStart = cursor
        val keyEnd = bencodeValueEnd(bytes, keyStart, 0)
        if (keyEnd <= keyStart) return null
        val valueStart = keyEnd
        val valueEnd = bencodeValueEnd(bytes, valueStart, 0)
        if (valueEnd <= valueStart) return null
        val key = bytes.copyOfRange(keyStart, keyEnd).decodeToString()
        // Ключ — длина + ':' + ASCII. Не декодируем значение info как текст.
        val keyName = key.substringAfter(':', "")
        if (keyName == "info") {
            return Sha1.hex(bytes.copyOfRange(valueStart, valueEnd))
        }
        cursor = valueEnd
    }
    return null
}

private fun bencodeValueEnd(bytes: ByteArray, start: Int, depth: Int): Int {
    if (depth > 128 || start !in bytes.indices) return -1
    return when (val marker = bytes[start].toInt().toChar()) {
        'i' -> {
            var end = start + 1
            while (end < bytes.size && bytes[end] != 'e'.code.toByte()) end++
            if (end < bytes.size && end > start + 1) end + 1 else -1
        }
        'l', 'd' -> {
            var cursor = start + 1
            while (cursor < bytes.size && bytes[cursor] != 'e'.code.toByte()) {
                cursor = bencodeValueEnd(bytes, cursor, depth + 1)
                if (cursor < 0) return -1
                if (marker == 'd') {
                    cursor = bencodeValueEnd(bytes, cursor, depth + 1)
                    if (cursor < 0) return -1
                }
            }
            if (cursor < bytes.size) cursor + 1 else -1
        }
        in '0'..'9' -> {
            var colon = start
            while (colon < bytes.size && bytes[colon].toInt().toChar() in '0'..'9') colon++
            if (colon >= bytes.size || bytes[colon] != ':'.code.toByte() || colon == start) return -1
            val length = bytes.copyOfRange(start, colon).decodeToString().toLongOrNull() ?: return -1
            if (length < 0L || length > bytes.size.toLong()) return -1
            val end = colon.toLong() + 1L + length
            if (end > bytes.size.toLong() || end > Int.MAX_VALUE.toLong()) -1 else end.toInt()
        }
        else -> -1
    }
}
