package io.github.youtubeextractor.innertube

import io.github.youtubeextractor.api.AudioCodec
import io.github.youtubeextractor.api.AudioStream
import io.github.youtubeextractor.api.StreamProtocol
import io.github.youtubeextractor.api.YouTubeLogger
import io.github.youtubeextractor.jsc.ChallengeSolveResult
import io.github.youtubeextractor.jsc.JsChallengeSolver
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class ParsedVideoDetails(
    val title: String?,
    val durationMs: Long,
    val loudnessDb: Double? = null,
)

internal class FormatExtractor(
    private val solver: JsChallengeSolver,
    private val logger: YouTubeLogger? = null,
) {
    private data class RawCandidate(
        val baseUrl: String,
        val sChallenge: String?,
        val sigParamName: String,
        val nChallenge: String?,
        val codec: AudioCodec,
        val bitrateKbps: Int?,
        val contentLengthBytes: Long,
        val itag: Int?,
        val protocol: StreamProtocol,
        val loudnessDb: Double? = null,
        val durationMs: Long = 0L,
    )

    fun extractVideoDetails(playerResponse: JsonObject): ParsedVideoDetails {
        val details = playerResponse["videoDetails"]?.jsonObject
        val title = details?.get("title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val durationSec = details?.get("lengthSeconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val loudnessDb = extractRelativeLoudnessDb(playerResponse)
        return ParsedVideoDetails(title = title, durationMs = durationSec * 1000L, loudnessDb = loudnessDb)
    }

    /**
     * Возвращает относительную громкость в дБ относительно целевого уровня YouTube (-14 LUFS):
     * положительное значение = трек громче нормы (нужно приглушить), отрицательное = тише нормы.
     * Клиент iOS/visionOS отдаёт абсолютные значения (trackAbsoluteLoudnessLkfs / perceptualLoudnessDb + loudnessTargetLkfs),
     * поэтому их необходимо переводить в относительные.
     */
    private fun extractRelativeLoudnessDb(playerResponse: JsonObject): Double? {
        val audioConfig = playerResponse["playerConfig"]?.jsonObject
            ?.get("audioConfig")?.jsonObject
            ?: return null

        val directRelative = audioConfig["loudnessDb"]?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it.isFinite() }
        if (directRelative != null) return directRelative

        val targetLkfs = audioConfig["loudnessTargetLkfs"]?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it.isFinite() }
            ?: -14.0

        val absoluteLkfs = audioConfig["trackAbsoluteLoudnessLkfs"]?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it.isFinite() }
            ?: audioConfig["perceptualLoudnessDb"]?.jsonPrimitive?.doubleOrNull
                ?.takeIf { it.isFinite() }
            ?: return null

        return absoluteLkfs - targetLkfs
    }

    suspend fun extractAudioStreams(
        playerResponse: JsonObject,
        profile: YouTubeClientProfile,
        playerUrl: String?,
        loadPlayerCode: suspend () -> String,
        poToken: String?,
    ): List<AudioStream> {
        val streamingData = playerResponse["streamingData"]?.jsonObject ?: return emptyList()
        val candidates = mutableListOf<RawCandidate>()

        val adaptiveFormats = streamingData["adaptiveFormats"] as? JsonArray
        val muxedFormats = streamingData["formats"] as? JsonArray
        collectHttpCandidates(adaptiveFormats, candidates)
        if (candidates.isEmpty()) {
            collectHttpCandidates(muxedFormats, candidates)
        }

        val hlsManifestUrl = streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        if (hlsManifestUrl != null) {
            candidates.add(
                RawCandidate(
                    baseUrl = hlsManifestUrl,
                    sChallenge = null,
                    sigParamName = "signature",
                    nChallenge = UrlQueryUtils.extractManifestNChallenge(hlsManifestUrl),
                    codec = AudioCodec.AAC,
                    bitrateKbps = 128,
                    contentLengthBytes = 0L,
                    itag = null,
                    protocol = StreamProtocol.HLS,
                )
            )
        }

        if (candidates.isEmpty()) return emptyList()

        val nChallenges = candidates.mapNotNullTo(LinkedHashSet()) { it.nChallenge }
        val sigChallenges = candidates.mapNotNullTo(LinkedHashSet()) { it.sChallenge }

        val solveResult = if (nChallenges.isNotEmpty() || sigChallenges.isNotEmpty()) {
            if (playerUrl == null) {
                logger?.log(
                    YouTubeLogger.Level.WARN,
                    TAG,
                    "Профиль ${profile.id} требует решения параметров потока, но playerUrl отсутствует",
                )
                ChallengeSolveResult(emptyMap(), emptyMap())
            } else {
                solver.solve(
                    playerUrl = playerUrl,
                    loadPlayerCode = loadPlayerCode,
                    nChallenges = nChallenges,
                    sigChallenges = sigChallenges,
                )
            }
        } else {
            ChallengeSolveResult(emptyMap(), emptyMap())
        }

        val fallbackLoudnessDb = extractRelativeLoudnessDb(playerResponse)
        val fallbackDurationMs = extractVideoDetails(playerResponse).durationMs
            .takeIf { it > 0L }
            ?: candidates.firstNotNullOfOrNull { it.durationMs.takeIf { d -> d > 0L } }
            ?: 0L

        return candidates.mapNotNull { candidate ->
            var finalUrl = candidate.baseUrl
            if (candidate.sChallenge != null) {
                val solvedSig = solveResult.sigSolutions[candidate.sChallenge] ?: return@mapNotNull null
                finalUrl = UrlQueryUtils.upsertQueryParam(finalUrl, candidate.sigParamName, solvedSig)
            }
            if (candidate.nChallenge != null) {
                val solvedN = solveResult.nSolutions[candidate.nChallenge]
                if (solvedN != null) {
                    finalUrl = if (candidate.protocol == StreamProtocol.HLS) {
                        UrlQueryUtils.replaceManifestNChallenge(finalUrl, solvedN)
                    } else {
                        UrlQueryUtils.upsertQueryParam(finalUrl, "n", solvedN)
                    }
                } else if (playerUrl != null) {
                    logger?.log(
                        YouTubeLogger.Level.WARN,
                        TAG,
                        "Не удалось преобразовать параметр n для ${profile.id}",
                    )
                }
            }
            if (!poToken.isNullOrBlank() && UrlQueryUtils.extractQueryParam(finalUrl, "pot") == null) {
                finalUrl = UrlQueryUtils.upsertQueryParam(finalUrl, "pot", poToken)
            }

            AudioStream(
                url = finalUrl,
                userAgent = profile.userAgent,
                codec = candidate.codec,
                bitrateKbps = candidate.bitrateKbps,
                contentLengthBytes = candidate.contentLengthBytes,
                itag = candidate.itag,
                protocol = candidate.protocol,
                clientName = profile.id,
                poTokenApplied = !poToken.isNullOrBlank(),
                loudnessDb = candidate.loudnessDb ?: fallbackLoudnessDb,
                durationMs = candidate.durationMs.takeIf { it > 0L } ?: fallbackDurationMs,
            )
        }
    }

    private fun collectHttpCandidates(
        formats: JsonArray?,
        out: MutableList<RawCandidate>,
    ) {
        if (formats == null) return
        for (elem in formats) {
            val obj = elem as? JsonObject ?: continue
            if (obj["drmFamilies"] != null) continue
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "FORMAT_STREAM_TYPE_OTF") continue
            if (obj["targetDurationSec"] != null) continue

            val mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!mimeType.startsWith("audio/", ignoreCase = true)) continue

            val directUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            var resolvedBaseUrl = directUrl
            var sChallenge: String? = null
            var sp = "signature"

            if (resolvedBaseUrl == null) {
                val rawCipher = obj["signatureCipher"]?.jsonPrimitive?.contentOrNull
                    ?: obj["cipher"]?.jsonPrimitive?.contentOrNull
                    ?: continue
                val parsedCipher = UrlQueryUtils.parseFormUrlEncoded(rawCipher)
                resolvedBaseUrl = parsedCipher["url"]?.firstOrNull()?.takeIf { it.isNotBlank() } ?: continue
                sChallenge = parsedCipher["s"]?.firstOrNull()?.takeIf { it.isNotBlank() }
                sp = parsedCipher["sp"]?.lastOrNull()?.takeIf { it.isNotBlank() } ?: "signature"
                if (sChallenge == null) continue
            }

            val codec = detectAudioCodec(mimeType)
            val bitrateBps = obj["averageBitrate"]?.jsonPrimitive?.longOrNull
                ?: obj["bitrate"]?.jsonPrimitive?.longOrNull
                ?: 0L
            val bitrateKbps = (bitrateBps / 1000L).toInt().takeIf { it > 0 }
            val contentLength = obj["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            val itag = obj["itag"]?.jsonPrimitive?.intOrNull
            val formatLoudnessDb = obj["loudnessDb"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() }
            val approxDurationMs = obj["approxDurationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L

            out.add(
                RawCandidate(
                    baseUrl = resolvedBaseUrl,
                    sChallenge = sChallenge,
                    sigParamName = sp,
                    nChallenge = UrlQueryUtils.extractQueryParam(resolvedBaseUrl, "n"),
                    codec = codec,
                    bitrateKbps = bitrateKbps,
                    contentLengthBytes = contentLength,
                    itag = itag,
                    protocol = StreamProtocol.HTTPS,
                    loudnessDb = formatLoudnessDb,
                    durationMs = approxDurationMs,
                )
            )
        }
    }

    internal companion object {
        private const val TAG = "FormatExtractor"

        fun detectAudioCodec(mimeType: String): AudioCodec {
            val lower = mimeType.lowercase()
            return when {
                lower.startsWith("audio/mp4") || "mp4a" in lower -> AudioCodec.AAC
                lower.startsWith("audio/webm") || "opus" in lower -> AudioCodec.OPUS
                lower.startsWith("audio/mpeg") || "mp3" in lower -> AudioCodec.MP3
                else -> AudioCodec.UNKNOWN
            }
        }
    }
}
