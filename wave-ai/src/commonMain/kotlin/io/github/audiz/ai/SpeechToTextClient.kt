package io.github.audiz.ai

import io.github.audiz.core.CoreLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.TimeSource

object WavEncoder {

    fun encodePcm16Mono(pcmBytes: ByteArray, sampleRate: Int = 16_000): ByteArray {
        val rawPcm = stripRiffWaveHeaderIfPresent(pcmBytes)
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = rawPcm.size
        val riffChunkSize = 36 + dataSize

        val out = ByteArray(44 + dataSize)
        writeAscii(out, 0, "RIFF")
        writeIntLe(out, 4, riffChunkSize)
        writeAscii(out, 8, "WAVE")
        writeAscii(out, 12, "fmt ")
        writeIntLe(out, 16, 16)
        writeShortLe(out, 20, 1)
        writeShortLe(out, 22, channels)
        writeIntLe(out, 24, sampleRate)
        writeIntLe(out, 28, byteRate)
        writeShortLe(out, 32, blockAlign)
        writeShortLe(out, 34, bitsPerSample)
        writeAscii(out, 36, "data")
        writeIntLe(out, 40, dataSize)
        rawPcm.copyInto(out, destinationOffset = 44)
        return out
    }

    private fun stripRiffWaveHeaderIfPresent(bytes: ByteArray): ByteArray {
        if (bytes.size <= 44) return bytes
        val isRiff = bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
        if (!isRiff) return bytes
        // Non-seekable stdout capture (e.g. pw-record) may emit a RIFF header with unknown chunk sizes;
        // locating the "data" subchunk lets us re-wrap cleanly with exact lengths.
        var idx = 12
        while (idx + 8 <= bytes.size) {
            val isData = bytes[idx] == 'd'.code.toByte() &&
                bytes[idx + 1] == 'a'.code.toByte() &&
                bytes[idx + 2] == 't'.code.toByte() &&
                bytes[idx + 3] == 'a'.code.toByte()
            if (isData) {
                return bytes.copyOfRange(idx + 8, bytes.size)
            }
            val subSize = (bytes[idx + 4].toInt() and 0xFF) or
                ((bytes[idx + 5].toInt() and 0xFF) shl 8) or
                ((bytes[idx + 6].toInt() and 0xFF) shl 16) or
                ((bytes[idx + 7].toInt() and 0xFF) shl 24)
            if (subSize < 0) break
            idx += 8 + subSize
        }
        return bytes.copyOfRange(44, bytes.size)
    }

    private fun writeAscii(dst: ByteArray, offset: Int, value: String) {
        for (i in value.indices) {
            dst[offset + i] = value[i].code.toByte()
        }
    }

    private fun writeShortLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeIntLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}

interface SpeechToTextClient {
    fun hasSupportedProvider(settings: AiWaveSettings): Boolean

    suspend fun transcribeWav(
        wavBytes: ByteArray,
        settings: AiWaveSettings,
        language: String = "ru",
    ): Result<String>
}

class AiSpeechToTextClient(
    private val getHttpClient: () -> HttpClient,
) : SpeechToTextClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override fun hasSupportedProvider(settings: AiWaveSettings): Boolean {
        if (!settings.enabled) return false
        return settings.activeProviders.any {
            it.preset == AiProviderPreset.GROQ || it.preset == AiProviderPreset.GOOGLE_AI_STUDIO
        }
    }

    override suspend fun transcribeWav(
        wavBytes: ByteArray,
        settings: AiWaveSettings,
        language: String,
    ): Result<String> {
        if (wavBytes.size <= 44) {
            return Result.failure(IllegalArgumentException("Пустая аудиозапись"))
        }
        val active = settings.activeProviders
        val groqProviders = active.filter { it.preset == AiProviderPreset.GROQ }
        val googleProviders = active.filter { it.preset == AiProviderPreset.GOOGLE_AI_STUDIO }
        if (groqProviders.isEmpty() && googleProviders.isEmpty()) {
            return Result.failure(IllegalStateException("Для голосового ввода нужен провайдер Groq или Google AI Studio"))
        }

        var lastError: String? = null

        for (provider in groqProviders) {
            val res = transcribeWithGroqWhisper(provider, wavBytes, language)
            if (res.isSuccess) return res
            lastError = res.exceptionOrNull()?.message
        }
        for (provider in googleProviders) {
            val res = transcribeWithGoogleGemini(provider, wavBytes, language)
            if (res.isSuccess) return res
            lastError = res.exceptionOrNull()?.message
        }
        return Result.failure(IllegalStateException(lastError ?: "Не удалось распознать речь"))
    }

    private suspend fun transcribeWithGroqWhisper(
        provider: AiProviderConfig,
        wavBytes: ByteArray,
        language: String,
    ): Result<String> {
        val started = TimeSource.Monotonic.markNow()
        return try {
            val response = getHttpClient().submitFormWithBinaryData(
                url = GROQ_TRANSCRIPTIONS_URL,
                formData = formData {
                    append("model", GROQ_WHISPER_MODEL)
                    if (language.isNotBlank()) {
                        append("language", language)
                    }
                    append("response_format", "json")
                    append("temperature", "0")
                    append(
                        "file",
                        wavBytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, "audio/wav")
                            append(HttpHeaders.ContentDisposition, """filename="voice.wav"""")
                        },
                    )
                },
            ) {
                header(HttpHeaders.Authorization, "Bearer ${provider.apiKey.trim()}")
                timeout {
                    requestTimeoutMillis = STT_TIMEOUT_MS
                    connectTimeoutMillis = 10_000L
                    socketTimeoutMillis = STT_TIMEOUT_MS
                }
            }
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            val statusCode = response.status.value
            val body = response.bodyAsText()
            if (statusCode !in 200..299) {
                val err = extractError(body) ?: "HTTP $statusCode"
                CoreLogger.w(TAG, "Groq Whisper failed ($statusCode, ${latencyMs}ms): $err")
                return Result.failure(IllegalStateException("Groq Whisper: $err"))
            }
            val text = json.parseToJsonElement(body).jsonObject["text"]
                ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isEmpty()) {
                return Result.failure(IllegalStateException("Речь не распознана"))
            }
            CoreLogger.i(TAG, "Groq Whisper OK in ${latencyMs}ms (${text.length} chars)")
            Result.success(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            CoreLogger.w(TAG, "Groq Whisper error: ${e.message}")
            Result.failure(e)
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun transcribeWithGoogleGemini(
        provider: AiProviderConfig,
        wavBytes: ByteArray,
        language: String,
    ): Result<String> {
        val started = TimeSource.Monotonic.markNow()
        val model = provider.model.trim().ifEmpty { "gemini-3.5-flash-lite" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${provider.apiKey.trim()}"
        val b64 = Base64.encode(wavBytes)
        val instruction = if (language.startsWith("ru", ignoreCase = true)) {
            "Transcribe this spoken music wave request accurately (Russian and English artist/genre names). Output ONLY the plain text without quotes or commentary."
        } else {
            "Transcribe this spoken audio accurately. Output ONLY the plain text without quotes or commentary."
        }
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", instruction) })
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inlineData",
                                                buildJsonObject {
                                                    put("mimeType", "audio/wav")
                                                    put("data", b64)
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 200)
                },
            )
        }

        return try {
            val response = getHttpClient().post(url) {
                contentType(ContentType.Application.Json)
                timeout {
                    requestTimeoutMillis = STT_TIMEOUT_MS
                    connectTimeoutMillis = 10_000L
                    socketTimeoutMillis = STT_TIMEOUT_MS
                }
                setBody(payload.toString())
            }
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            val statusCode = response.status.value
            val body = response.bodyAsText()
            if (statusCode !in 200..299) {
                val err = extractError(body) ?: "HTTP $statusCode"
                CoreLogger.w(TAG, "Gemini audio STT failed ($statusCode, ${latencyMs}ms): $err")
                return Result.failure(IllegalStateException("Google STT: $err"))
            }
            val root = json.parseToJsonElement(body).jsonObject
            val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject?.get("parts")?.jsonArray.orEmpty()
            val text = parts.mapNotNull { el ->
                val obj = el.jsonObject
                if (obj["thought"]?.jsonPrimitive?.contentOrNull == "true") null
                else obj["text"]?.jsonPrimitive?.contentOrNull
            }.joinToString("").trim()
            if (text.isEmpty()) {
                return Result.failure(IllegalStateException("Речь не распознана"))
            }
            CoreLogger.i(TAG, "Gemini audio STT OK in ${latencyMs}ms (${text.length} chars)")
            Result.success(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            CoreLogger.w(TAG, "Gemini audio STT error: ${e.message}")
            Result.failure(e)
        }
    }

    private fun extractError(rawBody: String): String? = try {
        val el = json.parseToJsonElement(rawBody)
        val obj = (el as? JsonObject) ?: el.jsonArray.firstOrNull()?.jsonObject
        val errObj = obj?.get("error")?.jsonObject ?: obj
        errObj?.get("message")?.jsonPrimitive?.contentOrNull?.trim()?.take(140)
    } catch (_: Throwable) {
        null
    }

    private companion object {
        const val TAG = "AiSpeechToText"
        const val GROQ_TRANSCRIPTIONS_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val GROQ_WHISPER_MODEL = "whisper-large-v3-turbo"
        const val STT_TIMEOUT_MS = 18_000L
    }
}
