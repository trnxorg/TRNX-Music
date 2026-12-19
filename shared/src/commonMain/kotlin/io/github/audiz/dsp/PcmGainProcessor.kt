package io.github.audiz.dsp

import io.github.audiz.volumeToGain
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * 🎚️ Программное масштабирование амплитуды PCM 16-bit (little-endian).
 * Обеспечивает точную реакцию на громкость, мягкий лимитер при усилении (> 1.0) и плавное сведение (кроссфейд).
 * Полностью кросс-платформенная реализация (KMP).
 */
object PcmGainProcessor {

    private const val SOFT_CLIP_KNEE = 0.90f
    private const val SOFT_CLIP_HEADROOM = 1.0f - SOFT_CLIP_KNEE
    private const val INV_INT16_MAX = 1.0f / 32767.0f

    internal fun softLimitSample(scaled: Float): Int {
        val norm = scaled * INV_INT16_MAX
        val absNorm = abs(norm)
        if (absNorm <= SOFT_CLIP_KNEE) {
            return scaled.roundToInt().coerceIn(-32768, 32767)
        }
        val excess = (absNorm - SOFT_CLIP_KNEE) / SOFT_CLIP_HEADROOM
        val limited = SOFT_CLIP_KNEE + SOFT_CLIP_HEADROOM * tanh(excess.toDouble()).toFloat()
        val signed = if (norm < 0f) -limited else limited
        return (signed * 32767.0f).roundToInt().coerceIn(-32768, 32767)
    }

    fun applyGain(buffer: ByteArray, bytesRead: Int, volume: Float) {
        val gain = volumeToGain(volume)
        applyGainDirect(buffer, bytesRead, gain)
    }

    /**
     * Прямое масштабирование 16-bit PCM сэмплов линейным коэффициентом.
     * Для gain > 1.0 применяется мягкий лимитер (soft-knee tanh), исключающий жёсткий клиппинг.
     */
    fun applyGainDirect(buffer: ByteArray, bytesRead: Int, gain: Float) {
        if (gain in 0.999f..1.001f) return
        if (gain <= 0.0001f) {
            buffer.fill(0, 0, bytesRead)
            return
        }
        var i = 0
        if (gain > 1.001f) {
            while (i < bytesRead - 1) {
                val sample = (buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)
                val scaled = softLimitSample(sample * gain)
                buffer[i] = (scaled and 0xFF).toByte()
                buffer[i + 1] = ((scaled shr 8) and 0xFF).toByte()
                i += 2
            }
        } else {
            while (i < bytesRead - 1) {
                val sample = (buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)
                val scaled = (sample * gain).roundToInt().coerceIn(-32768, 32767)
                buffer[i] = (scaled and 0xFF).toByte()
                buffer[i + 1] = ((scaled shr 8) and 0xFF).toByte()
                i += 2
            }
        }
    }

    /**
     * 🎛️ Сведение двух PCM 16-bit stereo потоков с индивидуальными коэффициентами усиления (gain).
     * Результат записывается в dst. Если dst длиннее src, остаток dst умножается на dstGain.
     */
    fun mixPcm(
        dst: ByteArray,
        dstLen: Int,
        src: ByteArray,
        srcLen: Int,
        dstGain: Float,
        srcGain: Float
    ) {
        val commonLen = minOf(dstLen, srcLen)
        val needsSoftLimit = dstGain > 1.001f || srcGain > 1.001f
        var i = 0
        while (i < commonLen - 1) {
            val sDst = (dst[i + 1].toInt() shl 8) or (dst[i].toInt() and 0xFF)
            val sSrc = (src[i + 1].toInt() shl 8) or (src[i].toInt() and 0xFF)
            val raw = sDst * dstGain + sSrc * srcGain
            val mixed = if (needsSoftLimit) softLimitSample(raw) else raw.roundToInt().coerceIn(-32768, 32767)
            dst[i] = (mixed and 0xFF).toByte()
            dst[i + 1] = ((mixed shr 8) and 0xFF).toByte()
            i += 2
        }
        if (commonLen < dstLen) {
            while (i < dstLen - 1) {
                val sDst = (dst[i + 1].toInt() shl 8) or (dst[i].toInt() and 0xFF)
                val raw = sDst * dstGain
                val scaled = if (needsSoftLimit) softLimitSample(raw) else raw.roundToInt().coerceIn(-32768, 32767)
                dst[i] = (scaled and 0xFF).toByte()
                dst[i + 1] = ((scaled shr 8) and 0xFF).toByte()
                i += 2
            }
        }
    }
}
