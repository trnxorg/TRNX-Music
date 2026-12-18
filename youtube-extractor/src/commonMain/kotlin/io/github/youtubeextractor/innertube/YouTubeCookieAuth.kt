package io.github.youtubeextractor.innertube

import io.ktor.util.hex
import io.ktor.util.sha1

internal data class YouTubeCookieSession(
    val cookieHeader: String,
    val sapisid: String?,
    val count: Int = 0,
)

internal object YouTubeCookieAuth {
    private const val HTTP_ONLY_PREFIX = "#HttpOnly_"

    fun parse(rawInput: String?): YouTubeCookieSession? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val cookies = LinkedHashMap<String, String>()
        val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val looksLikeNetscape = lines.any { line ->
            val candidate = line.removePrefix(HTTP_ONLY_PREFIX)
            !candidate.startsWith('#') && candidate.count { it == '\t' } >= 6
        }

        if (looksLikeNetscape) {
            for (line in lines) {
                val candidate = line.removePrefix(HTTP_ONLY_PREFIX)
                if (candidate.startsWith('#')) continue
                val parts = candidate.split('\t')
                if (parts.size < 7) continue
                val domain = parts[0].trim().lowercase()
                if (!isYouTubeDomain(domain)) continue
                val name = parts[5].trim()
                val value = parts[6].trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    cookies[name] = value
                }
            }
        } else {
            val headerValue = trimmed
                .replace(Regex("[\\r\\n]+"), "; ")
                .removePrefixIgnoreCase("cookie:")
                .trim()
            for (segment in headerValue.split(';')) {
                val eqIndex = segment.indexOf('=')
                if (eqIndex <= 0) continue
                val name = segment.substring(0, eqIndex).trim()
                val value = segment.substring(eqIndex + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    cookies[name] = value
                }
            }
        }

        if (cookies.isEmpty()) return null
        val sapisid = cookies["__Secure-3PAPISID"]
            ?: cookies["SAPISID"]
            ?: cookies["__Secure-1PAPISID"]
        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return YouTubeCookieSession(cookieHeader = cookieHeader, sapisid = sapisid, count = cookies.size)
    }

    fun buildAuthorizationHeader(
        session: YouTubeCookieSession,
        origin: String,
        epochSeconds: Long,
    ): String? {
        val sapisid = session.sapisid?.takeIf { it.isNotBlank() } ?: return null
        val normalizedOrigin = origin.trimEnd('/')
        val digest = sha1("$epochSeconds $sapisid $normalizedOrigin".encodeToByteArray())
        return "SAPISIDHASH ${epochSeconds}_${hex(digest)}"
    }

    private fun isYouTubeDomain(domain: String): Boolean {
        val clean = domain.trimStart('.')
        return clean == "youtube.com" || clean.endsWith(".youtube.com")
    }

    private fun String.removePrefixIgnoreCase(prefix: String): String =
        if (startsWith(prefix, ignoreCase = true)) substring(prefix.length) else this
}
