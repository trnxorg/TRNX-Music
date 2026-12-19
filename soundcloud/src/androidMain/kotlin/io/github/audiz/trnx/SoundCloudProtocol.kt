package io.github.audiz.trnx

import io.github.audiz.models.*
import io.github.audiz.soundcloud.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.stringOrNull(key: String) =
    optString(key).trim().takeUnless { isNull(key) || it.isEmpty() || it == "null" }

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal class CloudChoice(
    val endpoint: HttpUrl, val hls: Boolean, val format: CloudFormat, val widevine: Boolean,
)

internal object SoundCloudProtocol {
    private val mixUrn = Regex("soundcloud:system-playlists:(weekly|new-for-you|personalized-tracks|your-moods|artist-stations):[A-Za-z0-9_:-]+")
    fun mixType(urn: String): String? = mixUrn.matchEntire(urn)?.groupValues?.get(1)

    fun mixes(home: JSONObject): List<CloudMix> =
        home.optJSONArray("collection").objects()
            .filterNot { it.optString("title").lowercase() in setOf("recently played", "недавно прослушано") }
            .flatMap { it.optJSONObject("items")?.optJSONArray("collection").objects() }
            .mapNotNull { item ->
                if (item.optString("kind") != "system-playlist") return@mapNotNull null
                val urn = item.optString("urn")
                val type = mixType(urn)
                val kind = when (type) {
                    "weekly", "new-for-you" -> {
                        if (item.optInt("track_count", -1) == 0) return@mapNotNull null
                        CloudMixKind.PERSONAL
                    }
                    "personalized-tracks" -> CloudMixKind.RELATED
                    "your-moods" -> CloudMixKind.MIX
                    "artist-stations" -> CloudMixKind.STATION
                    else -> return@mapNotNull null
                }
                val title = when (type) {
                    "weekly" -> "Weekly Wave"
                    "new-for-you" -> "Daily Drops"
                    else -> item.stringOrNull("title")?.removePrefix("Related tracks: ") ?: return@mapNotNull null
                }
                CloudMix(urn, title, kind)
            }.distinctBy { it.urn }.sortedBy { it.kind }

    const val API = "api-v2.soundcloud.com"
    private val rate = Regex("""(?:^|_)(\d{2,4})k$""")
    private val slug = Regex("[A-Za-z0-9_:-]+")
    private fun HttpUrl.trusted() = isHttps && port == 443 && username.isEmpty() && password.isEmpty()

    fun apiUrl(raw: String) = raw.toHttpUrlOrNull()?.takeIf { it.trusted() && it.host == API }

    fun mediaUrl(raw: String?) = raw?.toHttpUrlOrNull()?.takeIf { url ->
        url.trusted() && listOf("sndcdn.com", "soundcloud.cloud", "soundcloud.com").any {
            url.host == it || url.host.endsWith(".$it")
        }
    }

    /** Strip tracking parameters. Never pass user URLs to the signed-in API as request destinations. */
    fun link(raw: String): HttpUrl {
        val url = raw.toHttpUrlOrNull()
        require(url != null && url.trusted() && url.host in setOf("soundcloud.com", "m.soundcloud.com",
            "www.soundcloud.com", "on.soundcloud.com") && url.pathSegments.filter(String::isNotBlank).let {
            it.size in 1..3 && it.all(slug::matches) && (it.size != 3 || it[1] == "sets")
        }) { "Нужна публичная ссылка на трек, исполнителя или подборку SoundCloud" }
        return url.newBuilder().query(null).fragment(null).apply {
            if (url.host != "on.soundcloud.com") host("soundcloud.com")
        }.build()
    }

    private val supportsWidevine by lazy {
        runCatching { android.media.MediaDrm.isCryptoSchemeSupported(androidx.media3.common.C.WIDEVINE_UUID) }
            .getOrDefault(false)
    }

    fun choices(raw: JSONObject, widevine: Boolean = supportsWidevine): List<CloudChoice> {
        val duration = raw.optLong("duration")
        val full = raw.optLong("full_duration", duration)
        if (duration <= 0 || full - duration > 1500L || !raw.optBoolean("streamable", true) ||
            raw.optString("policy") in setOf("BLOCK", "SNIP") || raw.optBoolean("private")) return emptyList()
        return raw.optJSONObject("media")?.optJSONArray("transcodings").objects().mapNotNull { item ->
            val protocol = item.optJSONObject("format")?.optString("protocol")
            val cenc = protocol == "ctr-encrypted-hls" && widevine
            if ((!cenc && protocol != "hls" && protocol != "progressive") || item.optBoolean("snipped") ||
                item.optLong("duration", duration) < full - 1500L) return@mapNotNull null
            val endpoint = apiUrl(item.optString("url")) ?: return@mapNotNull null
            if (endpoint.pathSegments.any { it == "preview" || (!cenc && "encrypted" in it) }) return@mapNotNull null
            val preset = item.optString("preset")
            val codec = when (preset.substringBefore('_')) {
                "aac" -> "AAC"
                "mp3" -> "MP3"
                "opus" -> "Opus"
                else -> return@mapNotNull null // e.g. adaptive master with an unspecified bitrate
            }
            val high = item.optString("quality") == "hq"
            val kbps = rate.find(preset)?.groupValues?.get(1)?.toIntOrNull()
            CloudChoice(endpoint, protocol == "hls" || cenc, CloudFormat(codec, kbps, high), cenc)
        }.sortedWith(compareByDescending<CloudChoice> { it.format.high }
            .thenByDescending { it.format.kbps ?: 0 }.thenBy { it.widevine }.thenBy { it.hls })
    }

    private fun artwork(raw: JSONObject): String? =
        mediaUrl(raw.stringOrNull("artwork_url") ?: raw.stringOrNull("avatar_url")
            ?: raw.optJSONObject("user")?.stringOrNull("avatar_url"))
            ?.toString()?.replace("-large.", "-t300x300.")

    fun originalOffered(raw: JSONObject) =
        raw.optBoolean("downloadable") && raw.optBoolean("has_downloads_left", true)

    fun exportChoices(raw: JSONObject): List<CloudChoice> =
        choices(raw, widevine = false).filter { it.format.codec == "MP3" || (it.format.codec == "AAC" && it.hls) }

    fun related(seed: Long, raw: String): List<CloudTrack> {
        val rows = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("collection")
        return rows.objects().mapNotNull(::track)
            .filter { it.track.id != "sc:$seed" && it.track.durationMs in 90_000L..600_000L }
            .distinctBy { it.track.id }
    }

    fun track(raw: JSONObject): CloudTrack? {
        val id = raw.optLong("id").takeIf { it > 0 } ?: return null
        val choice = choices(raw).firstOrNull() ?: return null
        val publisher = raw.optJSONObject("publisher_metadata")
        val artist = publisher?.stringOrNull("artist") ?: raw.optJSONObject("user")?.stringOrNull("username")
            ?: "SoundCloud"
        val album = publisher?.stringOrNull("album_title")
        val url = raw.stringOrNull("permalink_url")?.let { runCatching { link(it) }.getOrNull()?.toString() }
        val info = FullTrackInfo(id = "sc:$id", title = raw.stringOrNull("title") ?: return null,
            durationMs = raw.optLong("duration"), available = true, coverUri = artwork(raw),
            artists = listOf(FullArtistInfo(id = 0, name = artist)),
            albums = album?.let { listOf(FullAlbumInfo(id = 0, title = it)) }.orEmpty())
        return CloudTrack(info, choice.format, originalOffered(raw), url, exportChoices(raw).firstOrNull()?.format)
    }

    // A publisher may list the same recording twice on one release, with different
    // availability. Only the complete publication is queued, with its own ID and rights.
    private data class Recording(
        val user: Long, val artist: String, val title: String, val album: String, val duration: Long,
        val isrc: String, val barcode: String, val explicit: Boolean,
    )

    private fun recording(row: JSONObject): Recording? {
        val meta = row.optJSONObject("publisher_metadata") ?: return null
        val isrc = meta.stringOrNull("isrc")?.uppercase() ?: return null
        val barcode = meta.stringOrNull("upc_or_ean") ?: return null
        if (!isrc.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) ||
            !barcode.matches(Regex("[0-9]{12,14}")) || meta.isNull("explicit")) return null
        return Recording(
            row.optLong("user_id").takeIf { it > 0 } ?: return null,
            meta.stringOrNull("artist") ?: return null, row.stringOrNull("title") ?: return null,
            meta.stringOrNull("album_title") ?: return null,
            row.optLong("full_duration").takeIf { it > 0 } ?: return null,
            isrc, barcode, meta.optBoolean("explicit"),
        )
    }

    fun duplicateQuery(row: JSONObject): String? {
        if (row.optString("policy") != "SNIP") return null
        val original = recording(row) ?: return null
        return "${original.artist} ${original.title}"
    }

    fun fullPublication(row: JSONObject, candidates: List<JSONObject>): CloudTrack? {
        if (row.optString("policy") != "SNIP") return null
        val original = recording(row) ?: return null
        return candidates.firstNotNullOfOrNull { candidate ->
            if (candidate.optLong("id") != row.optLong("id") && recording(candidate) == original)
                track(candidate) else null
        }
    }

    fun artist(raw: JSONObject): ArtistInfo? {
        val id = raw.optLong("id").takeIf { it > 0 } ?: return null
        return ArtistInfo(id = "sc:$id", name = raw.stringOrNull("username") ?: return null,
            counts = ArtistCounts(tracks = raw.optInt("track_count")), coverUri = artwork(raw))
    }

    // A search result usually includes five detailed tracks followed by ID-only rows.
    // Probe uncertain albums in one shared batch, so a long compilation cannot crowd out others.
    suspend fun searchableAlbums(
        sets: List<JSONObject>, fetch: suspend (List<Long>) -> List<JSONObject>,
    ): List<AlbumInfo> {
        val entries = sets.map { it.optJSONArray("tracks").objects() }
        val candidates = entries.map { rows ->
            if (rows.any { track(it) != null }) emptyList() else rows.asSequence()
                .filter { !it.has("media") && it.optString("policy") !in setOf("SNIP", "BLOCK") }
                .sortedByDescending { it.optString("policy") == "ALLOW" }
                .map { it.optLong("id") }.filter { it > 0 }.take(40).toList()
        }
        val ids = (0 until 40).asSequence().flatMap { i -> candidates.mapNotNull { it.getOrNull(i) } }
            .distinct().take(40).toList()
        val details = if (ids.isEmpty()) emptyMap() else fetch(ids).associateBy { it.optLong("id") }
        return sets.mapIndexedNotNull { index, set ->
            val rows = entries[index].map { if (it.has("media")) it else details[it.optLong("id")] ?: it }
            val playable = rows.count { track(it) != null }
            if (playable == 0) return@mapIndexedNotNull null
            val known = rows.size == set.optInt("track_count") && rows.all { it.has("media") }
            album(set, if (known) playable else 0)
        }
    }

    fun album(raw: JSONObject, count: Int): AlbumInfo? {
        val id = raw.optLong("id").takeIf { it > 0 } ?: return null
        return AlbumInfo(id = CloudIds.albumMarker(id), title = raw.stringOrNull("title") ?: return null,
            trackCount = count, coverUri = artwork(raw),
            artistName = raw.optJSONObject("user")?.stringOrNull("username"),
            year = raw.stringOrNull("release_date")?.take(4)?.toIntOrNull())
    }

    fun extension(disposition: String?, mime: String?, path: String): String? {
        val name = disposition?.substringAfterLast("filename=", "")?.substringBefore(';')?.trim(' ', '"')
            ?.takeIf(String::isNotEmpty) ?: path
        return when (val ext = name.substringAfterLast('.', "").lowercase()) {
            "mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "mp4" -> ext
            else -> when (mime?.substringBefore(';')?.trim()?.lowercase()) {
                "audio/mpeg" -> "mp3"
                "audio/flac", "audio/x-flac" -> "flac"
                "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
                "audio/mp4", "audio/x-m4a" -> "m4a"
                "audio/ogg" -> "ogg"
                "audio/aac" -> "aac"
                else -> null
            }
        }
    }
}
