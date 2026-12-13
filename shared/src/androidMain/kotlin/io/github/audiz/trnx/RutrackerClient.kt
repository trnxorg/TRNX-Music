/* SPDX-License-Identifier: GPL-3.0-only
 * Music forum filters, CP1251 handling and result parser adapted from Nari MusicService.
 * Session belongs to Android WebView. No password collection or cookie exports.
 */
package io.github.audiz.trnx

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import io.github.audiz.fckcensor.TorrentSearch
import io.github.audiz.torrent.TrackerLoginRequired
import io.github.audiz.torrent.DirectTracker
import io.github.audiz.torrent.TorrentEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

internal class RutrackerClient(private val context: Context) : DirectTracker {
    private val site = "https://rutracker.org"
    private val forums by lazy {
        JSONObject(context.assets.open("torrents/rutracker_forums.json").bufferedReader().use { it.readText() })
    }

    private fun session() = CookieManager.getInstance()
    override fun hasSession() = session().getCookie("$site/forum/").orEmpty().split(';')
        .any { it.trim().startsWith("bb_session=") && it.substringAfter('=').isNotBlank() }

    override suspend fun verify() = withContext(Dispatchers.IO) {
        if (!hasSession()) throw TrackerLoginRequired()
        val doc = authenticated(http("$site/forum/index.php"))
        doc.getElementById("logged-in-username")!!.text().take(128)
    }

    override suspend fun logout() = withContext(Dispatchers.IO) {
        val cookies = session()
        for (path in listOf("/", "/forum/", "/forum")) {
            for (domain in listOf("", "; Domain=rutracker.org")) {
                cookies.setCookie("$site/forum/", "bb_session=; Path=$path$domain; Max-Age=0; Secure")
            }
        }
        cookies.flush()
    }

    private fun http(address: String, referer: String = "$site/forum/"): ByteArray {
        var uri = URI(address)
        repeat(4) {
            require(uri.scheme == "https" && uri.host == "rutracker.org" && uri.port in listOf(-1, 443) &&
                uri.userInfo == null && uri.normalize().path.startsWith("/forum/"))
            val connection = uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8_000
                connection.readTimeout = 12_000
                connection.setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(context))
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Referer", referer)
                session().getCookie(uri.toString())?.let { connection.setRequestProperty("Cookie", it) }
                val status = connection.responseCode
                connection.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten().forEach {
                    session().setCookie(uri.toString(), it)
                }
                if (status in listOf(301, 302, 303, 307, 308)) {
                    uri = uri.resolve(connection.getHeaderField("Location") ?: error("Нет адреса перенаправления"))
                    return@repeat
                }
                if (status == 403 || status == 503) throw TrackerLoginRequired()
                check(status == 200) { "RuTracker ответил HTTP $status" }
                return connection.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val block = ByteArray(65536)
                    while (true) {
                        val count = input.read(block)
                        if (count < 0) break
                        check(out.size() + count <= 16 * 1024 * 1024) { "Ответ RuTracker слишком большой" }
                        out.write(block, 0, count)
                    }
                    out.toByteArray()
                }
            } finally { connection.disconnect() }
        }
        error("Много перенаправлений RuTracker. Проверьте вход на сайт.")
    }

    private fun document(bytes: ByteArray): Document {
        val header=String(bytes.take(8192).toByteArray(),Charsets.ISO_8859_1)
        val charset=if(Regex("charset\\s*=\\s*[\"']?utf-8",RegexOption.IGNORE_CASE).containsMatchIn(header)) Charsets.UTF_8 else charset("windows-1251")
        return Jsoup.parse(String(bytes,charset))
    }
    private fun authenticated(bytes: ByteArray): Document {
        val doc = document(bytes)
        if (doc.getElementById("logged-in-username") == null) throw TrackerLoginRequired()
        return doc
    }

    override suspend fun search(query: String, quality: String) = withContext(Dispatchers.IO) {
        if (!hasSession()) throw TrackerLoginRequired()
        require(query.isNotBlank() && query.length <= 300 && quality in listOf("all", "lossless", "lossy"))
        val ids = (if (quality == "all") listOf("lossless", "lossy") else listOf(quality)).flatMap { type ->
            val values = forums.getJSONArray(type)
            (0 until values.length()).map { values.getInt(it) }
        }.distinct()
        val rows = mutableListOf<TorrentSearch.Result>()
        for (chunk in ids.chunked(180)) {
            currentCoroutineContext().ensureActive()
            val params = mapOf("nm" to query, "f" to chunk.joinToString(","), "o" to "10", "s" to "2", "start" to "0")
            val body = params.entries.joinToString("&") { (k, value) -> "$k=" + URLEncoder.encode(value, "windows-1251") }
            val doc = authenticated(http("$site/forum/tracker.php?$body", "$site/forum/tracker.php"))
            rows += parseMusicRows(doc, ids.toSet())
        }
        rows.distinctBy { it.topicId }.sortedByDescending { it.seeds }
    }

    override suspend fun prepare(topic: String) = withContext(Dispatchers.IO) {
        require(topic.matches(Regex("[0-9]{1,12}")))
        if (!hasSession()) throw TrackerLoginRequired()
        val bytes = http("$site/forum/dl.php?t=$topic", "$site/forum/viewtopic.php?t=$topic")
        if (bytes.firstOrNull() != 'd'.code.toByte()) {
            authenticated(bytes)
            error("RuTracker не выдал файл. Проверьте доступность темы.")
        }
        currentCoroutineContext().ensureActive()
        TorrentEngine.keepDescriptor(bytes)
    }

}

internal fun parseMusicRows(doc: Document, allowed: Set<Int>): List<TorrentSearch.Result> {
    val table=doc.getElementById("tor-tbl")
    if(table==null) {
        check(listOf("не найден","не найдены","нет подходящих","ничего не").any { it in doc.text().lowercase() }) { "Не удалось разобрать выдачу RuTracker" }
        return emptyList()
    }
    return table.select("tr").take(100).mapNotNull { row ->
        val link=row.selectFirst("a.tLink[href]") ?: return@mapNotNull null
        val topic=Regex("(?:[?&])t=(\\d{1,12})(?:&|$)").find(link.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
        val forum=row.selectFirst("td.f-name-col a[href]")?.attr("href").orEmpty()
        val forumId=Regex("(?:[?&])f=(\\d+)(?:&|$)").find(forum)?.groupValues?.get(1)?.toIntOrNull()
        val size=row.selectFirst("td.tor-size") ?: return@mapNotNull null
        if(forumId !in allowed || size.selectFirst("a.tr-dl")==null) return@mapNotNull null
        val seed=row.selectFirst("td:nth-child(7)")?.text().orEmpty()
        val seeders=if("дн" in seed) 0 else seed.filter(Char::isDigit).toIntOrNull() ?: -1
        TorrentSearch.Result(link.text(), "", size.attr("data-ts_text").toLongOrNull() ?: 0L,
            seeders, "RuTracker", topicId = topic)
    }
}
