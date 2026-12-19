package io.github.audiz.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** One processor per player so the outgoing recording keeps its own gain during a fade. */
@OptIn(UnstableApi::class)
internal class TrackGainAudioProcessor : BaseAudioProcessor() {
    @Volatile var gain = 1f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val out = replaceOutputBuffer(inputBuffer.remaining())
        val factor = gain
        if (factor != 1f) {
            while (inputBuffer.remaining() >= 2) {
                val scaled = inputBuffer.short * factor
                val sample = if (factor > 1f) PcmGainProcessor.softLimitSample(scaled) else scaled.roundToInt()
                out.putShort(sample.toShort())
            }
        }
        // Neutral buffers, including full scale samples, must be bit-exact.
        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        out.flip()
    }
}
