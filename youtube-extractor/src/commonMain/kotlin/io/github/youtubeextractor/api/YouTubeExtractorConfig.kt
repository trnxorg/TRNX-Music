package io.github.youtubeextractor.api

import io.ktor.client.HttpClient

enum class YouTubeProxyType {
    HTTP,
    SOCKS5,
}

data class YouTubeProxyConfig(
    val type: YouTubeProxyType,
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
)

data class PoTokenRequest(
    val clientName: String,
    val videoId: String,
    val visitorData: String?,
)

data class PoToken(
    val value: String,
    val contentBinding: String? = null,
)

fun interface PoTokenProvider {
    suspend fun getPoToken(request: PoTokenRequest): PoToken?
}

fun interface YouTubeLogger {
    enum class Level {
        DEBUG,
        INFO,
        WARN,
        ERROR,
    }

    fun log(level: Level, tag: String, message: String)
}

data class EjsScriptBundle(
    val libScript: String,
    val coreScript: String,
)

data class YouTubeExtractorConfig(
    val language: String = "en",
    val country: String = "US",
    val proxy: YouTubeProxyConfig? = null,
    val httpClientProvider: (() -> HttpClient)? = null,
    val poTokenProvider: PoTokenProvider? = null,
    val visitorDataProvider: (() -> String?)? = null,
    val cookieProvider: (() -> String?)? = null,
    val ejsScriptProvider: (suspend () -> EjsScriptBundle?)? = null,
    val clientOrder: List<String> = DEFAULT_CLIENT_ORDER,
    val preferredCodecs: List<AudioCodec> = listOf(AudioCodec.AAC, AudioCodec.OPUS, AudioCodec.MP3),
    val logger: YouTubeLogger? = null,
    val requestTimeoutMs: Long = 15_000L,
) {
    companion object {
        val DEFAULT_CLIENT_ORDER: List<String> = listOf(
            "visionos",
            "tv_simply",
            "web_music",
            "tv_downgraded",
            "android_vr",
            "tv_samsung",
        )
    }
}
