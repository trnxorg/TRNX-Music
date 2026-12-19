package io.github.audiz.fckcensor

import io.github.audiz.network.ProxySettings
import io.github.audiz.network.ProxyTestResult
import io.github.audiz.network.createPlatformHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import kotlin.time.TimeSource

/** Anonymous track radio. Account cookies and playlist requests stay in YtmCatalog. */
internal object YtmRadio {
    internal enum class Profile(val number: Int, val version: String) {
        WEB(1, "2.20260708.00.00"),
        WEB_REMIX(67, "1.20260708.01.00"),
        IOS(5, "21.26.4"),
    }

    private class Route(val client: HttpClient, val preferred: Profile)
    @kotlin.concurrent.Volatile private var last: Route? = null

    fun reset() { last = null }

    suspend fun load(client: HttpClient, id: String, remember: Boolean = true): List<YtmCatalog.YtmTrack>? {
        val start = last
        val first = start?.takeIf { remember && it.client === client }?.preferred ?: Profile.WEB
        for (profile in listOf(first) + Profile.entries.filterNot { it == first }) {
            val result = try {
                withTimeoutOrNull(2_800) { fetch(client, id, profile) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!result.isNullOrEmpty()) {
                if (remember && last === start) last = Route(client, profile)
                return result
            }
        }
        return null
    }

    private suspend fun fetch(client: HttpClient, id: String, p: Profile): List<YtmCatalog.YtmTrack>? {
        val origin = if (p == Profile.WEB_REMIX) "https://music.youtube.com" else "https://www.youtube.com"
        val body = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", p.name)
                    put("clientVersion", p.version)
                    put("hl", "en")
                    put("gl", "US")
                    if (p == Profile.IOS) {
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                    }
                }
            }
            put("videoId", id)
            put("playlistId", "RDAMVM$id")
            if (p == Profile.WEB_REMIX) put("isAudioOnly", true)
        }
        val response = client.post("$origin/youtubei/v1/next?prettyPrint=false") {
            contentType(ContentType.Application.Json)
            header("X-YouTube-Client-Name", p.number.toString())
            header("X-YouTube-Client-Version", p.version)
            header("Origin", origin)
            if (p == Profile.IOS) {
                header("User-Agent", "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
            } else {
                header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Safari/537.36")
                header("Referer", "$origin/")
            }
            setBody(body.toString())
        }
        if (!response.status.isSuccess()) return null
        return YtmDiscovery.radioTracks(Json.parseToJsonElement(response.bodyAsText()), id)
    }
}

suspend fun testYouTubeRadioConnection(settings: ProxySettings): ProxyTestResult {
    val normalized = settings.normalized()
    if (normalized.enabled && !normalized.isConfigured) return ProxyTestResult.Failure("Проверьте настройки прокси")
    val proxy = normalized.takeIf { it.appliesToExternal() }
    val client = try {
        createPlatformHttpClient(proxy) { expectSuccess = false }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return ProxyTestResult.Failure("Не удалось создать подключение. Проверьте настройки прокси.")
    }
    return try {
        val start = TimeSource.Monotonic.markNow()
        val rows = YtmRadio.load(client, "dQw4w9WgXcQ", remember = false)
        if (rows.isNullOrEmpty()) ProxyTestResult.Failure("Радио YouTube не вернуло треки")
        else ProxyTestResult.Success(start.elapsedNow().inWholeMilliseconds, proxy != null)
    } finally {
        client.close()
    }
}
