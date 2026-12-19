/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.audiz.trnx

import org.json.JSONArray
import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Values crossing the UI / yt-dlp boundary. No shell command strings or media URLs. */
internal object YoutubeProtocol {
    fun proxyUrl(proxy: io.github.audiz.network.ProxySettings): String {
        require(proxy.isConfigured)
        val scheme = if (proxy.type == io.github.audiz.network.ProxyType.HTTP) "http" else "socks5"
        val host = if (':' in proxy.host) "[${proxy.host}]" else proxy.host
        fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        val auth = if (proxy.username.isEmpty()) "" else "${encode(proxy.username)}:${encode(proxy.password)}@"
        return "$scheme://$auth$host:${proxy.port}"
    }

    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    fun id(value: String): String = value.also { require(videoId.matches(it)) { "Неверная ссылка YouTube" } }
    fun url(value: String) = "https://www.youtube.com/watch?v=${id(value)}"
    fun parseUrl(value: String): String {
        if (videoId.matches(value)) return value
        val uri = URI(value.trim())
        require(uri.scheme in setOf("https", "http") && uri.userInfo == null && uri.port in setOf(-1, 443, 80)) { "Нужна ссылка YouTube" }
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        val parts = uri.path.orEmpty().trim('/').split('/')
        return when (host) {
            "youtu.be", "www.youtu.be" -> id(parts.first())
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> {
                if (parts.first() in setOf("shorts", "live", "embed") && parts.size == 2) id(parts[1])
                else {
                    require(uri.path == "/watch") { "Поддерживается ссылка на отдельное видео" }
                    val ids = uri.rawQuery.orEmpty().split('&').map { it.split('=', limit = 2) }
                        .filter { it[0] == "v" }.map { URLDecoder.decode(it.getOrElse(1) { "" }, "UTF-8") }
                    id(ids.singleOrNull() ?: throw IllegalArgumentException("Нужна ссылка на одно видео"))
                }
            }
            else -> throw IllegalArgumentException("Поддерживаются только ссылки YouTube")
        }
    }
    /** Direct audio only. Keep the selected language when a video offers alternate dubs. */
    fun audioStreams(result: JSONObject, videoId: String): List<AudioStream> {
        require(result.getString("id") == id(videoId) && !result.optBoolean("is_live"))
        val selected = result.optString("language").takeUnless { result.isNull("language") || it.isBlank() }
        val seconds = result.optDouble("duration", 0.0)
        val formats = result.optJSONArray("formats")
        return buildList {
            fun addFormat(format: JSONObject) {
                val url = format.optString("url")
                if (!url.startsWith("https://") || format.optString("protocol") != "https" ||
                    format.optString("vcodec") != "none" || format.optBoolean("has_drm")) return
                if (selected != null && !format.isNull("language") && selected != format.optString("language")) return
                val codec = format.optString("acodec")
                val mime = when {
                    format.optString("ext") == "webm" && codec.startsWith("opus") -> "audio/webm; codecs=opus"
                    format.optString("ext") == "m4a" && (codec.startsWith("mp4a") || codec == "aac") -> "audio/mp4"
                    else -> return
                }
                val bytes = format.optLong("filesize").takeIf { it > 0 }
                val bps = when {
                    bytes != null && seconds > 0 -> bytes * 8.0 / seconds
                    else -> format.optDouble("abr", format.optDouble("tbr", 0.0)) * 1000
                }
                val ua = (format.optJSONObject("http_headers") ?: result.optJSONObject("http_headers"))
                    ?.optString("User-Agent")?.takeIf { it.isNotBlank() }
                add(AudioStream(url, mime, bps.toInt().coerceAtLeast(0), bytes, ua))
            }
            addFormat(result)
            if (formats != null) {
                for (i in 0 until formats.length()) formats.optJSONObject(i)?.let { addFormat(it) }
            }
        }.distinctBy { it.url }
    }

    fun searchSpec(query: String, page: Int): Pair<String, IntRange> {
        require(query.isNotBlank() && query.length <= 512 && page in 0..4)
        if (query.startsWith("http://") || query.startsWith("https://")) {
            return url(parseUrl(query)) to (1..1)
        }
        return "ytsearch${(page + 1) * 20}:$query" to (page * 20 + 1..(page + 1) * 20)
    }
    fun track(raw: JSONObject): JSONObject {
        val identifier = id(raw.getString("id"))
        val seconds = raw.optDouble("duration", 0.0).takeIf { it.isFinite() && it > 0 } ?: 0.0
        val channel = raw.optString("channel").ifBlank { raw.optString("uploader", "YouTube") }
        val artist = raw.optString("artist").takeUnless { it.isBlank() || raw.isNull("artist") } ?: channel
        return JSONObject().put("id", "yt:$identifier").put("source", "youtube").put("youtube_id", identifier)
            .put("title", raw.optString("title", "Видео $identifier")).put("artist", artist).put("uploader", channel)
            .put("duration_ms", (seconds * 1000).toLong()).put("album", raw.optString("album", ""))
            .put("age_limit", raw.optInt("age_limit")).put("live", raw.optBoolean("is_live") || raw.optString("live_status") in setOf("is_live", "is_upcoming"))
            .put("available", raw.optString("availability") !in setOf("private", "premium_only", "subscriber_only"))
    }
    fun error(message: String): Pair<String, String> {
        val text = message.lowercase(Locale.ROOT)
        return when {
            "age-restrict" in text || "confirm your age" in text || "age-verif" in text || "age verification" in text -> "age_restricted" to "Видео 18+: нужен аккаунт с подтверждённым возрастом"
            "private video" in text || "video is private" in text || "private playlist" in text || "members-only" in text || "premium-only" in text -> "account_required" to "Видео требует аккаунт с доступом к нему"
            "not a bot" in text || "sign in" in text || "cookies" in text -> "login_required" to "YouTube требует вход или проверку сессии. Попробуйте встроенный клиент в настройках"
            "po token" in text || "po_token" in text -> "po_token" to "YouTube требует PO-токен; обновите yt-dlp или проверьте настройки доступа"
            "challenge" in text || "javascript" in text -> "js_challenge" to "Не удалось пройти JS-проверку YouTube; обновите yt-dlp"
            "429" in text || "too many requests" in text -> "rate_limit" to "YouTube ограничил запросы; повторите позже"
            "drm" in text -> "drm" to "Защищённое DRM аудио не поддерживается"
            "403" in text -> "forbidden" to "YouTube отказал в доступе к файлу (403). Ссылка, сессия или проверка доступа могли устареть"
            "not available in your country" in text || "not available in your region" in text || "geo-restrict" in text -> "geo_restricted" to "Видео недоступно в текущем регионе"
            "video unavailable" in text || "video has been removed" in text || "video isn't available anymore" in text -> "unavailable" to "Видео удалено или недоступно у YouTube; выберите другой результат"
            "format" in text && ("not available" in text || "unavailable" in text) -> "format_unavailable" to "Выбранная аудиодорожка недоступна; обновите варианты или выберите другой формат"
            "timed out" in text || "unable to download" in text || "resolve" in text -> "network" to "Нет связи с YouTube; проверьте подключение и повторите"
            else -> "youtube_error" to "Не удалось получить аудио YouTube. Обновите yt-dlp и повторите запрос"
        }
    }
}
