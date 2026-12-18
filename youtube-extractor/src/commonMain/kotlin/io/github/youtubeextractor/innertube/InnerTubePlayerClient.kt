package io.github.youtubeextractor.innertube

import io.github.youtubeextractor.api.PoToken
import io.github.youtubeextractor.api.YouTubeExtractionException
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.util.date.getTimeMillis
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal data class PlayerApiResponse(
    val root: JsonObject,
    val visitorData: String?,
)

internal class InnerTubePlayerClient(
    private val getHttpClient: () -> HttpClient,
    private val language: String,
    private val country: String,
    private val nowMs: () -> Long = ::getTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun fetchPlayerResponse(
        videoId: String,
        profile: YouTubeClientProfile,
        resolvedConfig: ResolvedClientConfig,
        poToken: PoToken?,
        cookieSession: YouTubeCookieSession? = null,
    ): PlayerApiResponse {
        val effectiveVisitorData = poToken?.contentBinding?.takeIf { it.isNotBlank() }
            ?: resolvedConfig.visitorData

        val clientJson = buildClientContext(
            profile = profile,
            fetchedClient = resolvedConfig.innertubeContextClient,
            visitorData = effectiveVisitorData,
        )

        val payload = buildJsonObject {
            putJsonObject("context") {
                put("client", clientJson)
                profile.embedUrl?.let { embed ->
                    putJsonObject("thirdParty") {
                        put("embedUrl", embed)
                    }
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    resolvedConfig.signatureTimestamp?.let { put("signatureTimestamp", it) }
                }
            }
            poToken?.value?.takeIf { it.isNotBlank() }?.let { token ->
                putJsonObject("serviceIntegrityDimensions") {
                    put("poToken", token)
                }
            }
        }

        val apiUrl = buildString {
            append("https://")
            append(profile.innertubeHost)
            append("/youtubei/v1/player?prettyPrint=false")
            resolvedConfig.apiKey?.takeIf { it.isNotBlank() }?.let { key ->
                append("&key=")
                append(key)
            }
        }

        val origin = "https://${profile.innertubeHost}"
        val response = getHttpClient().post(apiUrl) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, profile.userAgent)
            header(HttpHeaders.Origin, origin)
            header("X-YouTube-Client-Name", profile.clientNumber)
            header("X-YouTube-Client-Version", profile.clientVersion)
            effectiveVisitorData?.takeIf { it.isNotBlank() }?.let {
                header("X-Goog-Visitor-Id", it)
            }
            if (profile.supportsCookies && cookieSession != null) {
                header(HttpHeaders.Cookie, cookieSession.cookieHeader)
                header("X-Origin", origin)
                header("X-Goog-AuthUser", "0")
                YouTubeCookieAuth.buildAuthorizationHeader(
                    session = cookieSession,
                    origin = origin,
                    epochSeconds = nowMs() / 1000L,
                )?.let { auth ->
                    header(HttpHeaders.Authorization, auth)
                }
            }
            setBody(payload.toString())
        }

        if (!response.status.isSuccess()) {
            throw YouTubeExtractionException("${profile.id}: HTTP ${response.status.value}")
        }

        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val status = root["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull
        if (status != null && status != "OK") {
            val reason = root["playabilityStatus"]?.jsonObject?.get("reason")?.jsonPrimitive?.contentOrNull
            throw YouTubeExtractionException(
                "${profile.id}: $status${reason?.let { " ($it)" }.orEmpty()}"
            )
        }

        val responseVisitorData = root["responseContext"]?.jsonObject
            ?.get("visitorData")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }

        return PlayerApiResponse(
            root = root,
            visitorData = responseVisitorData,
        )
    }

    private fun buildClientContext(
        profile: YouTubeClientProfile,
        fetchedClient: JsonObject?,
        visitorData: String?,
    ): JsonObject {
        val merged = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        if (fetchedClient != null) {
            for ((k, v) in fetchedClient) {
                if (k == "configInfo" && v is JsonObject && profile.id == "tv") {
                    val filteredConfigInfo = JsonObject(v.filterKeys { it != "appInstallData" })
                    merged[k] = filteredConfigInfo
                } else {
                    merged[k] = v
                }
            }
        }
        merged["clientName"] = JsonPrimitive(profile.clientName)
        merged["clientVersion"] = JsonPrimitive(profile.clientVersion)
        merged["hl"] = JsonPrimitive(language)
        merged["gl"] = JsonPrimitive(country)
        merged["timeZone"] = JsonPrimitive("UTC")
        merged["utcOffsetMinutes"] = JsonPrimitive(0)
        visitorData?.takeIf { it.isNotBlank() }?.let {
            merged["visitorData"] = JsonPrimitive(it)
        }
        profile.deviceMake?.let { merged["deviceMake"] = JsonPrimitive(it) }
        profile.deviceModel?.let { merged["deviceModel"] = JsonPrimitive(it) }
        profile.osName?.let { merged["osName"] = JsonPrimitive(it) }
        profile.osVersion?.let { merged["osVersion"] = JsonPrimitive(it) }
        profile.androidSdkVersion?.let { merged["androidSdkVersion"] = JsonPrimitive(it) }
        return JsonObject(merged)
    }
}
