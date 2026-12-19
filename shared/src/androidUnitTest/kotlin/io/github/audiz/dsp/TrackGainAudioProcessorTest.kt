package io.github.audiz.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import io.github.audiz.player.VolumeNormalization
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class TrackGainAudioProcessorTest {
    private fun processor() = TrackGainAudioProcessor().apply {
        val pcm = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(pcm, configure(pcm))
        flush()
    }

    private fun TrackGainAudioProcessor.process(vararg samples: Int): List<Int> {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { input.putShort(it.toShort()) }
        input.flip()
        queueInput(input)
        assertEquals(0, input.remaining())
        val result = output
        return List(samples.size) { result.short.toInt() }
    }

    @Test
    fun boostSoftLimitsPeaksAndDisablingRestoresUnmodifiedPcm() {
        val processor = processor()
        processor.gain = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = true, yandexEnabled = false,
            loudnessDb = -6.0206, r128 = null, isYouTubeTrack = true,
        )
        val adjusted = processor.process(2000, -2000, 24500, -24500)
        assertEquals(listOf(4000, -4000), adjusted.take(2))
        assertTrue(adjusted[2] in 30000..32767)
        assertEquals(-adjusted[2], adjusted[3])
        processor.gain = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = false, yandexEnabled = true,
            loudnessDb = -6.0206, r128 = null, isYouTubeTrack = true,
        )
        val original = intArrayOf(-32768, 32767, 123, 0)
        assertEquals(original.toList(), processor.process(*original))
    }

    @Test
    fun outgoingAndIncomingGainsAreIndependent() {
        val outgoing = processor().apply { gain = 0.5f }
        val next = processor().apply { gain = 2f }
        assertEquals(listOf(500, -500), outgoing.process(1000, -1000))
        assertEquals(listOf(2000, -2000), next.process(1000, -1000))
        assertEquals(listOf(500, -500), outgoing.process(1000, -1000))
    }
}
