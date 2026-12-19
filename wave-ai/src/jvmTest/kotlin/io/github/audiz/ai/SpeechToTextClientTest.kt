package io.github.audiz.ai

import io.ktor.client.HttpClient
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeechToTextClientTest {

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readShortLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    @Test
    fun wavEncoderProducesValidRiffHeaderForRawPcm() {
        val pcm = ByteArray(320) { (it and 0xFF).toByte() }
        val wav = WavEncoder.encodePcm16Mono(pcm, sampleRate = 16_000)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", wav.copyOfRange(0, 4).decodeToString())
        assertEquals(36 + pcm.size, readIntLe(wav, 4))
        assertEquals("WAVE", wav.copyOfRange(8, 12).decodeToString())
        assertEquals("fmt ", wav.copyOfRange(12, 16).decodeToString())
        assertEquals(16, readIntLe(wav, 16))
        assertEquals(1, readShortLe(wav, 20))
        assertEquals(1, readShortLe(wav, 22))
        assertEquals(16_000, readIntLe(wav, 24))
        assertEquals(32_000, readIntLe(wav, 28))
        assertEquals(2, readShortLe(wav, 32))
        assertEquals(16, readShortLe(wav, 34))
        assertEquals("data", wav.copyOfRange(36, 40).decodeToString())
        assertEquals(pcm.size, readIntLe(wav, 40))
        assertContentEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun wavEncoderNormalizesStreamingRiffInput() {
        val rawPcm = ByteArray(160) { (it * 3).toByte() }
        val streamingWav = WavEncoder.encodePcm16Mono(rawPcm).apply {
            // Simulate unknown chunk lengths emitted by a non-seekable stdout recorder.
            for (i in 4..7) this[i] = 0xFF.toByte()
            for (i in 40..43) this[i] = 0xFF.toByte()
        }

        val normalized = WavEncoder.encodePcm16Mono(streamingWav)
        assertEquals(44 + rawPcm.size, normalized.size)
        assertEquals(36 + rawPcm.size, readIntLe(normalized, 4))
        assertEquals(rawPcm.size, readIntLe(normalized, 40))
        assertContentEquals(rawPcm, normalized.copyOfRange(44, normalized.size))
    }

    @Test
    fun hasSupportedProviderRequiresEnabledGroqOrGoogle() {
        val client = AiSpeechToTextClient { HttpClient() }
        val groq = AiProviderConfig.fromPreset("g1", AiProviderPreset.GROQ, apiKey = "gsk_test")
        val google = AiProviderConfig.fromPreset("a1", AiProviderPreset.GOOGLE_AI_STUDIO, apiKey = "AIza_test")
        val openRouter = AiProviderConfig.fromPreset("o1", AiProviderPreset.OPENROUTER, apiKey = "sk-or-test")
        val custom = AiProviderConfig.fromPreset("c1", AiProviderPreset.CUSTOM_OPENAI)

        assertTrue(client.hasSupportedProvider(AiWaveSettings(enabled = true, providers = listOf(groq))))
        assertTrue(client.hasSupportedProvider(AiWaveSettings(enabled = true, providers = listOf(google))))
        assertFalse(client.hasSupportedProvider(AiWaveSettings(enabled = false, providers = listOf(groq, google))))
        assertFalse(client.hasSupportedProvider(AiWaveSettings(enabled = true, providers = listOf(openRouter, custom))))
        assertFalse(
            client.hasSupportedProvider(
                AiWaveSettings(enabled = true, providers = listOf(groq.copy(enabled = false))),
            ),
        )
    }
}
