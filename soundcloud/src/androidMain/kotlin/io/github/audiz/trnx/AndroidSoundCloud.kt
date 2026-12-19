package io.github.audiz.trnx

import android.content.Context
import android.webkit.CookieManager
import java.io.FileOutputStream
import io.github.audiz.soundcloud.*
import io.github.audiz.trnx.SoundCloudProtocol.API
import io.github.audiz.trnx.SoundCloudProtocol.apiUrl
import io.github.audiz.trnx.SoundCloudProtocol.mediaUrl
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Storage is owned by the host. A failed transfer must never publish an incomplete file. */
fun interface CloudPublisher {
    suspend fun publish(
        path: String, length: Long, durationMs: Long, beforePublish: () -> Unit,
        write: suspend (FileOutputStream) -> Unit,
    ): String
}

/** Android web catalogue. Account cookies stay in the app's WebView, never on disk in app config. */
class AndroidSoundCloud(
    context: Context,
    private val clearRows: () -> Unit,
    private val publisher: CloudPublisher,
) : SoundCloudClient {
    private val prefs = context.getSharedPreferences("trnx_sc", Context.MODE_PRIVATE)
    private val routed = io.github.audiz.network.RoutedOkHttp {
        followRedirects(false).followSslRedirects(false)
        .connectTimeout(7, TimeUnit.SECONDS).readTimeout(14, TimeUnit.SECONDS)
    }
    private val http get() = routed.client()
    private val discovering = Mutex()
    private val site = "https://soundcloud.com/"
    private val mobileSite = "https://m.soundcloud.com/"
    private val asset = Regex("""<script[^>]+src="(https://[^"]+\.sndcdn\.com/[^"]+\.js)"""")
    private val clientPattern = Regex("""client_id\s*:\s*"([0-9a-zA-Z]{32})"""")

    private fun session(): String? = cookieAt(site) ?: cookieAt(mobileSite)
    private fun cookieAt(origin: String): String? = CookieManager.getInstance().getCookie(origin)?.split(';')
        ?.firstOrNull { it.trim().startsWith("oauth_token=") }?.substringAfter('=')?.trim()
        ?.takeIf { it.isNotBlank() && it.all { c -> c.code in 33..126 } }

    private val login = CloudSession(::session)
    override fun hasBrowserSession() = session() != null
    override fun hasSession() = login.active() != null
    override fun logout() {
        val cookies = CookieManager.getInstance()
        val expired = "oauth_token=; Path=/; Max-Age=0; Secure; HttpOnly"
        cookies.setCookie(site, expired)
        cookies.setCookie(site, "$expired; Domain=.soundcloud.com")
        cookies.setCookie(mobileSite, expired)
        cookies.flush()
        login.clear()
        SoundCloudPlayback.clear()
        clearRows()
    }

    private fun request(url: HttpUrl, token: String? = null): Response {
        val req = Request.Builder().url(url).header("User-Agent",
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
        if (token != null) {
            require(apiUrl(url.toString()) != null)
            req.header("Authorization", "OAuth $token")
        }
        return try {
            http.newCall(req.build()).execute()
        } catch (_: IOException) { error("Нет связи с SoundCloud. Проверьте подключение.") }
    }

    // Only the public web application identifier is cached. Refresh once when the web build changes.
    private suspend fun clientId(stale: String? = null): String = discovering.withLock {
        prefs.getString("web_client", null)?.takeIf { it != stale }?.let { return it }
        val html = request(site.toHttpUrl()).use { it.body?.string().orEmpty() }
        val scripts = asset.findAll(html).map { it.groupValues[1] }.toList().asReversed()
        for (src in scripts.take(8)) {
            currentCoroutineContext().ensureActive()
            val js = request(mediaUrl(src) ?: continue).use { it.body?.string().orEmpty() }
            val key = clientPattern.find(js)?.groupValues?.get(1) ?: continue
            prefs.edit().putString("web_client", key).apply()
            return key
        }
        error("Не удалось открыть каталог SoundCloud. Проверьте доступ к сайту.")
    }

    private suspend fun api(
        path: String, vararg params: Pair<String, String?>, optional: Boolean = false,
    ): String {
        val base = requireNotNull(apiUrl(if (path.startsWith("https://")) path else "https://$API/$path"))
        val personal = path == "mixed-selections" || path.startsWith("system-playlists/") ||
            (path == "resolve" && params.any { it.second?.startsWith("https://soundcloud.com/discover/sets/") == true })
        val privateRequest = path == "me" || path.endsWith("/download") || personal
        // Only /me can decide whether the WebView session is still valid.
        // Rechecking it must work even after the same cookie was rejected.
        var token = if (path == "me") session() else login.active()
        if (privateRequest && token == null) error("Войдите в SoundCloud в настройках аккаунтов")
        var key = clientId()
        var refreshed = false
        repeat(3) {
            currentCoroutineContext().ensureActive()
            val url = base.newBuilder().setQueryParameter("client_id", key).apply {
                params.forEach { (k, v) -> if (v != null) setQueryParameter(k, v) }
            }.build()
            val status = request(url, token).use { res ->
                if (res.isSuccessful) {
                    if (path == "me") login.verified(checkNotNull(token))
                    return res.body?.string().orEmpty()
                }
                res.code
            }
            when {
                // An expired account cookie must not block a public catalogue. Keep
                // account checks and author downloads strictly authenticated.
                status == 401 && token != null && !privateRequest -> token = null
                status == 401 && !refreshed -> {
                    key = clientId(key)
                    refreshed = true
                }
                optional && (status == 404 || (!personal && status in listOf(401, 403))) -> return "{}"
                status == 401 && privateRequest -> {
                    if (personal) error("Проверьте вход в SoundCloud")
                    if (path == "me") login.rejected(checkNotNull(token))
                    error(if (path == "me") "Сайт открыт, но SoundCloud не подтвердил вход. Проверьте аккаунт в браузере."
                        else "SoundCloud не разрешил скачать оригинал. Проверьте вход.")
                }
                status == 401 -> error("SoundCloud отклонил запрос каталога. Повторите позже.")
                status == 403 -> error("SoundCloud ограничил доступ к этой записи")
                status == 404 -> error("Запись не найдена в SoundCloud")
                status == 429 -> error("SoundCloud ограничил запросы. Повторите позже.")
                else -> error("SoundCloud временно недоступен ($status)")
            }
        }
        error("Не удалось подключиться к SoundCloud")
    }

    private suspend fun <T> io(action: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: IllegalArgumentException) {
            error("Проверьте ссылку SoundCloud. Поддерживаются открытые треки, профили и подборки.")
        } catch (_: IOException) {
            error("Не удалось прочитать или сохранить запись SoundCloud")
        } catch (_: org.json.JSONException) {
            error("Не удалось прочитать ответ SoundCloud")
        }
    }

    override suspend fun account() = io {
        JSONObject(api("me")).getString("username")
    }

    private suspend fun items(path: String, q: String, limit: Int) =
        JSONObject(api(path, "q" to q, "limit" to "$limit", "linked_partitioning" to "1")).optJSONArray("collection").objects()

    private suspend fun <T> group(fetch: suspend () -> List<T>) = try {
        withTimeoutOrNull(7000) { fetch() }.orEmpty()
    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }

    override suspend fun search(query: String, songsOnly: Boolean): CloudResults = io {
        val q = query.trim()
        require(q.isNotEmpty() && q.length <= 512)
        if (!songsOnly && "://" in q) {
            var url = SoundCloudProtocol.link(q)
            if (url.host == "on.soundcloud.com") {
                val redirect = request(url).use { it.header("Location") }
                url = SoundCloudProtocol.link(redirect.orEmpty())
            }
            val row = JSONObject(api("resolve", "url" to url.toString()))
            return@io when (row.optString("kind")) {
                "playlist", "user" -> collection(row.getLong("id"), row.optString("kind") == "playlist")
                else -> CloudResults(listOf(checkNotNull(SoundCloudProtocol.track(row)) {
                    "Полная запись недоступна. Проверьте вход в SoundCloud."
                }))
            }
        }
        clientId()
        val users = async { if (songsOnly) emptyList() else group {
            items("search/users", q, 12).mapNotNull(SoundCloudProtocol::artist)
        } }
        val albums = async { if (songsOnly) emptyList() else group {
            SoundCloudProtocol.searchableAlbums(items("search/albums", q, 16)) { ids ->
                group { trackDetails(ids) }
            }
        } }
        val tracks = items("search/tracks", q, if (songsOnly) 24 else 60)
            .mapNotNull(SoundCloudProtocol::track).distinctBy { it.track.id }
        CloudResults(tracks, users.await(), albums.await())
    }

    private suspend fun trackDetails(ids: List<Long>) =
        JSONArray(api("tracks", "ids" to ids.joinToString(","))).objects()

    override suspend fun mixes() = io {
        val home = JSONObject(api("mixed-selections", "limit" to "30", "linked_partitioning" to "1"))
        SoundCloudProtocol.mixes(home)
    }

    override suspend fun recommendations(daily: Boolean, urn: String?): List<CloudTrack> = io {
        val feed = if (daily) "new-for-you" else "weekly"
        val set = if (urn == null) {
            val user = JSONObject(api("me"))
            val permalink = user.getString("permalink")
            require(permalink.matches(Regex("[a-zA-Z0-9_-]+")))
            val link = "https://soundcloud.com/discover/sets/$feed::$permalink"
            val resolved = JSONObject(api("resolve", "url" to link, optional = true))
            if (SoundCloudProtocol.mixType(resolved.optString("urn")) == feed && resolved.has("tracks")) resolved
            else {
                val id = user.getLong("id")
                JSONObject(api("system-playlists/soundcloud:system-playlists:$feed:$id", optional = true))
            }
        } else {
            require(SoundCloudProtocol.mixType(urn) != null)
            JSONObject(api("system-playlists/$urn"))
        }
        if (urn == null && SoundCloudProtocol.mixType(set.optString("urn")) != feed) return@io emptyList()
        playlistRows(set).mapNotNull(SoundCloudProtocol::track).distinctBy { it.track.id }
    }

    private suspend fun playlistRows(set: JSONObject): List<JSONObject> {
        val entries = set.optJSONArray("tracks").objects()
        val missing = entries.filterNot { it.has("media") }.map { it.optLong("id") }.filter { it > 0 }
        val details = missing.distinct().chunked(40).flatMap { trackDetails(it) }.associateBy { it.optLong("id") }
        return entries.map { details[it.optLong("id")] ?: it }
    }

    override suspend fun collection(id: Long, album: Boolean): CloudResults = io {
        require(id > 0)
        if (!album) {
            val user = async { JSONObject(api("users/$id")).stringOrNull("username") }
            val songs = JSONObject(api("users/$id/tracks", "limit" to "100", "linked_partitioning" to "1"))
                .optJSONArray("collection").objects().mapNotNull(SoundCloudProtocol::track)
            return@io CloudResults(songs, title = user.await())
        }
        val set = JSONObject(api("playlists/$id"))
        val rows = playlistRows(set)
        // Only on opening a release. Never fan out a request per song in search or playlists.
        val duplicates = if (set.optBoolean("is_album") || set.optString("set_type") == "album") {
            rows.mapNotNull(SoundCloudProtocol::duplicateQuery).distinct().take(2).associateWith { q ->
                async { group { items("search/tracks", q, 16) } }
            }
        } else emptyMap()
        val published = rows.mapTo(mutableSetOf()) { "sc:" + it.optLong("id") }
        val songs = rows.mapNotNull { row ->
            SoundCloudProtocol.track(row) ?: run {
                val query = SoundCloudProtocol.duplicateQuery(row) ?: return@mapNotNull null
                val other = duplicates[query]?.await() ?: return@mapNotNull null
                SoundCloudProtocol.fullPublication(row, other)
                    ?.takeIf { published.add(it.track.id) }
            }
        }
        CloudResults(songs, albums = listOfNotNull(SoundCloudProtocol.album(set, songs.size)), title = set.stringOrNull("title"))
    }

    private suspend fun details(id: Long): JSONObject {
        require(id > 0)
        return JSONObject(api("tracks/$id")).also { check(it.optLong("id") == id) { "SoundCloud вернул другой трек" } }
    }

    override suspend fun stream(id: Long, standard: Boolean): CloudStream = io {
        val track = details(id)
        val choices = SoundCloudProtocol.choices(track)
        for (choice in choices) {
            if (standard && choice.format.high) continue
            val data = JSONObject(api(choice.endpoint.toString(),
                "track_authorization" to track.stringOrNull("track_authorization"), optional = true))
            val url = mediaUrl(data.stringOrNull("url")) ?: continue
            if ("/preview/" in url.encodedPath || "/playlist/0/30/" in url.encodedPath) continue
            if (choice.widevine) {
                val grant = data.stringOrNull("licenseAuthToken") ?: continue
                if (!SoundCloudPlayback.authorize(url, grant)) continue
            }
            return@io CloudStream(url.toString(), choice.hls, choice.format, track.getLong("duration"))
        }
        error("Полная запись SoundCloud недоступна. Проверьте вход или выберите другую версию.")
    }

    override suspend fun save(
        id: Long, mode: CloudSave, tags: io.github.audiz.util.AudioTags,
        path: (String) -> String, beforePublish: () -> Unit,
    ): String = io {
        val track = details(id)
        val original = SoundCloudProtocol.originalOffered(track)
        if (mode == CloudSave.STREAM || (mode == CloudSave.AUTO && (!original || !hasSession()))) {
            val duration = track.optLong("full_duration", track.optLong("duration"))
            for (choice in SoundCloudProtocol.exportChoices(track)) {
                val data = JSONObject(api(choice.endpoint.toString(),
                    "track_authorization" to track.stringOrNull("track_authorization"), optional = true))
                val url = mediaUrl(data.stringOrNull("url")) ?: continue
                if (!SoundCloudExport.fullMedia(url) || data.has("licenseAuthToken")) continue
                val export = SoundCloudExport()
                val plan = export.plan(url, choice, duration)
                val estimate = duration * (choice.format.kbps ?: 0) / 8
                return@io publisher.publish(path(plan.extension), estimate, duration, beforePublish) { output ->
                    export.write(plan, tags, output)
                }
            }
            error(if (original && !hasSession()) "Для оригинала войдите в SoundCloud"
                  else "Нет полной незащищённой дорожки AAC или MP3 для сохранения")
        }
        check(hasSession()) { "Для оригинала войдите в SoundCloud в настройках аккаунтов" }
        check(SoundCloudProtocol.originalOffered(track)) { "Автор не открыл загрузку оригинала или лимит исчерпан" }
        val data = JSONObject(api("tracks/$id/download"))
        var url = checkNotNull(mediaUrl(data.stringOrNull("redirectUri"))) { "SoundCloud не выдал оригинал" }
        repeat(4) {
            currentCoroutineContext().ensureActive()
            CloudReader(url, 0, -1, java.util.concurrent.atomic.AtomicBoolean()).use { input ->
                val response = input.open(allowRedirect = true)
                if (response.isRedirect) {
                    url = checkNotNull(mediaUrl(response.header("Location"))) { "Недоступный адрес оригинала" }
                    return@repeat
                }
                check(response.code == 200) { "SoundCloud не предоставил файл оригинала" }
                val body = checkNotNull(response.body)
                val length = body.contentLength()
                val ext = checkNotNull(SoundCloudProtocol.extension(response.header("Content-Disposition"),
                    response.header("Content-Type"), url.encodedPath)) { "Формат оригинала пока не поддерживается" }
                return@io publisher.publish(path(ext), length, track.optLong("full_duration", track.optLong("duration")),
                    beforePublish) { output ->
                    val buffer = ByteArray(128 * 1024)
                    var written = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = input.read(buffer, 0, buffer.size)
                        if (size < 0) break
                        output.write(buffer, 0, size)
                        written += size
                    }
                    check(written > 0 && (length < 0 || written == length)) { "Оригинал загружен не полностью" }
                }
            }
        }
        error("Слишком много перенаправлений SoundCloud")
    }
}
