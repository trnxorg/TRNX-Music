package io.github.audiz.backend

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import io.github.audiz.dsp.AudioVisualizer
import io.github.audiz.dsp.EqualizerEngine
import io.github.audiz.dsp.PcmGainProcessor
import io.github.audiz.volumeToGain
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.sound.sampled.*
import io.github.audiz.util.AppLogger

class FfmpegAudioPumpBackend(
    private val callback: AudioBackendCallback
) : AudioBackend {

    companion object {
        private val processCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
    }

    override val name: String = "FFmpeg + JavaSound AudioPump"

    override fun isAvailable(): Boolean = FfmpegUtils.hasFfmpeg()

    class AudioSession(
        val id: Long,
        @Volatile var seekPosMs: Long = 0L,
        @Volatile var lineStartMicrosecondPosition: Long = 0L,
        @Volatile var hasWrittenAudio: Boolean = false,
        @Volatile var proc: Process? = null,
        @Volatile var thread: Thread? = null,
        @Volatile var isEofReached: Boolean = false,
        @Volatile var isClosed: Boolean = false,
        @Volatile var isFadingOut: Boolean = false,
        @Volatile var crossfadeDurationMs: Long = 0L,
        @Volatile var fadeStartTimeNano: Long = 0L,
        @Volatile var fadeDurationNano: Long = 0L,
        @Volatile var nearEndTriggered: Boolean = false,
        @Volatile var trackGain: Float = 1f,
    ) {
        val pcmQueue = LinkedBlockingQueue<ByteArray>(96)

        fun close() {
            if (isClosed) return
            isClosed = true
            pcmQueue.clear()
            try { thread?.interrupt() } catch (_: Exception) {}
            proc?.let { process ->
                processCleanupScope.launch {
                    try { process.destroyForcibly() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {}
                    try { process.inputStream.close() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {}
                }
            }
        }
    }

    @Volatile private var activeSession: AudioSession? = null
    @Volatile private var fadingSession: AudioSession? = null
    @Volatile private var currentSessionId: Long = 0L

    @Volatile private var javaSoundLine: SourceDataLine? = null
    @Volatile private var isPumpRunning: Boolean = false
    @Volatile private var pendingLineFlush: Boolean = false
    @Volatile private var pendingLineClose: Boolean = false
    private val pumpLock = Any()

    @Volatile private var isPlayingState: Boolean = false
    @Volatile private var isPausedState: Boolean = false
    @Volatile private var currentVolume: Float = 1f
    @Volatile private var currentTrackGain: Float = 1f
    @Volatile private var durationMs: Long = 0L
    @Volatile private var currentPositionMs: Long = 0L

    @Volatile private var nearEndThresholdMs: Long = 0L
    @Volatile private var nearEndExpectedDurationMs: Long = 0L

    override fun play(
        source: PlaybackSource,
        sessionId: Long,
        seekPosMs: Long,
        crossfadeMs: Long
    ) {
        currentSessionId = sessionId
        val ffmpeg = FfmpegUtils.getFfmpegPath()
        if (ffmpeg == null) {
            callback.onError(sessionId, "ffmpeg not found", canFallback = true)
            return
        }

        val sourceStr = when (source) {
            is PlaybackSource.Url -> source.url
            is PlaybackSource.LocalFile -> source.file.absolutePath
        }

        val session = AudioSession(
            id = sessionId,
            seekPosMs = seekPosMs,
            crossfadeDurationMs = crossfadeMs,
            trackGain = currentTrackGain,
        )

        val outgoingSession = activeSession
        val outgoingFading = fadingSession

        if (crossfadeMs > 0L && outgoingSession != null && !outgoingSession.isClosed) {
            outgoingFading?.close()
            fadingSession = outgoingSession
            outgoingSession.isFadingOut = true
            outgoingSession.crossfadeDurationMs = crossfadeMs
            activeSession = session
            AppLogger.d("FfmpegAudioPumpBackend", "📻 Кроссфейд (${crossfadeMs}мс) между сессиями ${outgoingSession.id} -> ${session.id}")
        } else {
            activeSession = session
            fadingSession = null
            outgoingSession?.close()
            outgoingFading?.close()
            EqualizerEngine.resetState()
            pendingLineFlush = true
        }

        isPlayingState = true
        isPausedState = false
        currentPositionMs = seekPosMs

        ensureAudioPumpRunning()

        Thread {
            if (sessionId != currentSessionId || session.isClosed) return@Thread
            var proc: Process? = null
            try {
                val args = mutableListOf(ffmpeg, "-v", "error", "-nostdin", "-vn", "-sn")
                if (seekPosMs > 0L) {
                    args.addAll(listOf("-ss", String.format(java.util.Locale.US, "%.3f", seekPosMs / 1000.0)))
                }
                if (sourceStr.startsWith("http://", ignoreCase = true) || sourceStr.startsWith("https://", ignoreCase = true)) {
                    args.addAll(listOf("-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5"))
                }
                args.addAll(listOf("-i", sourceStr, "-f", "s16le", "-ar", "44100", "-ac", "2", "-"))

                val pb = ProcessBuilder(args)
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)
                proc = pb.start()
                session.proc = proc

                val inStream = proc.inputStream
                val buffer = ByteArray(4096)
                var offset = 0
                while (!Thread.currentThread().isInterrupted && !session.isClosed && (session == activeSession || session == fadingSession)) {
                    val bytesRead = inStream.read(buffer, offset, buffer.size - offset)
                    if (bytesRead == -1) {
                        if (offset > 0) {
                            val alignedLen = offset - (offset % 4)
                            if (alignedLen > 0) {
                                val chunk = buffer.copyOf(alignedLen)
                                while (!session.isClosed && !Thread.currentThread().isInterrupted) {
                                    if (session.pcmQueue.offer(chunk, 100, TimeUnit.MILLISECONDS)) break
                                }
                            }
                        }
                        break
                    }
                    offset += bytesRead
                    if (offset == buffer.size) {
                        val chunk = buffer.clone()
                        offset = 0
                        while (!session.isClosed && !Thread.currentThread().isInterrupted) {
                            if (session.pcmQueue.offer(chunk, 100, TimeUnit.MILLISECONDS)) break
                        }
                    }
                }
                session.isEofReached = true
            } catch (e: Exception) {
                if (sessionId == currentSessionId && session == activeSession) {
                    AppLogger.e("FfmpegAudioPumpBackend", "Ошибка потока ffmpeg: ${e.message}", e)
                }
            } finally {
                session.isEofReached = true
                try { proc?.destroyForcibly() } catch (_: Exception) {}
            }
        }.apply {
            isDaemon = true
            name = "AudioPlayer-FfmpegDecoder-$sessionId"
            session.thread = this
            start()
        }

        callback.onPlaybackStarted(sessionId)
    }

    @Synchronized
    private fun ensureSharedLine(): SourceDataLine? {
        val existing = javaSoundLine
        if (existing != null && existing.isOpen) {
            try {
                if (!existing.isActive) existing.start()
            } catch (_: Exception) {}
            return existing
        }
        val audioFormat = AudioFormat(44100f, 16, 2, true, false)
        val bufferSize = 44100 * 4 / 5 // ~35280 bytes = 200ms
        val info = DataLine.Info(SourceDataLine::class.java, audioFormat)

        var line: SourceDataLine? = null
        try {
            line = AudioSystem.getLine(info) as SourceDataLine
            line.open(audioFormat, bufferSize)
            line.start()
            javaSoundLine = line
            return line
        } catch (_: Exception) {
            try { line?.close() } catch (_: Exception) {}
        }

        try {
            for (mixerInfo in AudioSystem.getMixerInfo()) {
                try {
                    val mixer = AudioSystem.getMixer(mixerInfo)
                    if (mixer.isLineSupported(info)) {
                        val mLine = mixer.getLine(info) as SourceDataLine
                        mLine.open(audioFormat, bufferSize)
                        mLine.start()
                        javaSoundLine = mLine
                        return mLine
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}

        return null
    }

    private fun ensureAudioPumpRunning() {
        if (isPumpRunning) return
        synchronized(pumpLock) {
            if (isPumpRunning) return
            isPumpRunning = true
            Thread({
                audioPumpLoop()
            }, "AudioPlayer-JvmPump").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun closeSharedLineOnPumpThread() {
        val line = javaSoundLine ?: return
        javaSoundLine = null
        try { line.stop() } catch (_: Exception) {}
        try { line.flush() } catch (_: Exception) {}
        try { line.close() } catch (_: Exception) {}
    }

    private fun suspendSharedLineOnPumpThread() {
        val line = javaSoundLine ?: return
        if (line.isOpen && line.isActive) {
            try { line.stop() } catch (_: Exception) {}
            try { line.flush() } catch (_: Exception) {}
        }
    }

    private fun writeAlignedChunk(
        line: SourceDataLine,
        chunk: ByteArray,
        runEqualizerAndViz: Boolean,
        trackGain: Float = 1f,
    ): Boolean {
        val alignedSize = chunk.size - (chunk.size % 4)
        if (alignedSize <= 0) return false
        if (runEqualizerAndViz) {
            if (EqualizerEngine.isEnabled) {
                EqualizerEngine.processPcm(chunk, alignedSize)
            }
            line.analyzePcmChunk(chunk, alignedSize)
        }
        val totalGain = (volumeToGain(currentVolume) * trackGain).coerceIn(0f, 3.0f)
        PcmGainProcessor.applyGainDirect(chunk, alignedSize, totalGain)
        return line.write(chunk, 0, alignedSize) > 0
    }

    private fun audioPumpLoop() {
        var idleSinceNano = 0L
        while (isPumpRunning) {
            if (pendingLineClose) {
                pendingLineClose = false
                pendingLineFlush = false
                closeSharedLineOnPumpThread()
            }

            if (isPausedState) {
                suspendSharedLineOnPumpThread()
                try { Thread.sleep(20) } catch (_: Exception) {}
                continue
            }

            val active = activeSession
            val fading = fadingSession

            if (active == null && fading == null) {
                suspendSharedLineOnPumpThread()
                val now = System.nanoTime()
                if (idleSinceNano == 0L) {
                    idleSinceNano = now
                } else if (now - idleSinceNano > 1_500_000_000L) {
                    closeSharedLineOnPumpThread()
                }
                try { Thread.sleep(20) } catch (_: Exception) {}
                continue
            }
            idleSinceNano = 0L

            val line = ensureSharedLine()
            if (line == null || !line.isOpen) {
                try { Thread.sleep(50) } catch (_: Exception) {}
                continue
            }

            if (pendingLineFlush) {
                pendingLineFlush = false
                try { line.flush() } catch (_: Exception) {}
            }

            if (active != null && fading != null && !fading.isClosed &&
                !active.hasWrittenAudio && active.pcmQueue.size < 6 && !active.isEofReached) {
                val fadingChunk = fading.pcmQueue.poll(20, TimeUnit.MILLISECONDS)
                if (fadingChunk != null) {
                    writeAlignedChunk(line, fadingChunk, runEqualizerAndViz = true, trackGain = fading.trackGain)
                } else if (fading.isEofReached && fading.pcmQueue.isEmpty()) {
                    fading.close()
                    fadingSession = null
                }
                continue
            }

            val activeChunk = active?.pcmQueue?.poll()

            if (active != null && activeChunk != null) {
                if (!active.hasWrittenAudio) {
                    active.lineStartMicrosecondPosition = line.microsecondPosition
                    if (active.crossfadeDurationMs > 0L) {
                        val nowNano = System.nanoTime()
                        active.fadeStartTimeNano = nowNano
                        active.fadeDurationNano = active.crossfadeDurationMs * 1_000_000L
                        if (fading != null && !fading.isClosed) {
                            fading.fadeStartTimeNano = nowNano
                            fading.fadeDurationNano = active.fadeDurationNano
                        }
                    }
                }

                val startNano = active.fadeStartTimeNano
                val durNano = active.fadeDurationNano
                val elapsedNano = if (startNano > 0L) System.nanoTime() - startNano else 0L

                var activeChunkTrackGain = active.trackGain
                if (durNano > 0L && elapsedNano < durNano) {
                    val p = (elapsedNano.toDouble() / durNano.toDouble()).coerceIn(0.0, 1.0)
                    val gainActive = (kotlin.math.sin(p * (kotlin.math.PI / 2)).toFloat() * active.trackGain).coerceIn(0f, 3.0f)
                    val gainFading = (kotlin.math.cos(p * (kotlin.math.PI / 2)).toFloat() * (fading?.trackGain ?: 1f)).coerceIn(0f, 3.0f)

                    val fadingChunk = if (fading != null && !fading.isClosed) {
                        fading.pcmQueue.poll(10, TimeUnit.MILLISECONDS)
                    } else null

                    if (fadingChunk != null) {
                        PcmGainProcessor.mixPcm(
                            activeChunk, activeChunk.size,
                            fadingChunk, fadingChunk.size,
                            gainActive, gainFading
                        )
                    } else {
                        PcmGainProcessor.applyGainDirect(activeChunk, activeChunk.size, gainActive)
                    }
                    activeChunkTrackGain = 1f

                    if (fading != null && fading.isEofReached && fading.pcmQueue.isEmpty()) {
                        fading.close()
                        fadingSession = null
                    }
                } else if (fading != null) {
                    fading.close()
                    fadingSession = null
                }

                val written = writeAlignedChunk(
                    line = line,
                    chunk = activeChunk,
                    runEqualizerAndViz = active.id == currentSessionId,
                    trackGain = activeChunkTrackGain,
                )
                if (written) active.hasWrittenAudio = true

                if (active.id == currentSessionId) {
                    val elapsedMs = (line.microsecondPosition - active.lineStartMicrosecondPosition) / 1000L
                    val currentPos = (active.seekPosMs + elapsedMs).coerceAtLeast(0L)
                    currentPositionMs = currentPos

                    val expectedDur = nearEndExpectedDurationMs.takeIf { it > 0 } ?: durationMs
                    val threshold = nearEndThresholdMs
                    if (!active.nearEndTriggered && expectedDur > 6000L && threshold > 0L && currentPos >= (expectedDur - threshold)) {
                        active.nearEndTriggered = true
                        try {
                            callback.onNearEnd(active.id)
                        } catch (_: Exception) {}
                    }
                }

            } else if (active != null && active.isEofReached && active.pcmQueue.isEmpty()) {
                val finishedSessionId = active.id
                val hadPlayedAudio = active.hasWrittenAudio
                active.close()
                activeSession = null
                isPlayingState = false
                if (hadPlayedAudio) {
                    currentPositionMs = durationMs
                }
                if (fadingSession == null) {
                    try { line.drain() } catch (_: Exception) {}
                }
                if (finishedSessionId == currentSessionId) {
                    try {
                        if (hadPlayedAudio) {
                            callback.onCompletion(finishedSessionId)
                        } else {
                            callback.onError(finishedSessionId, "Не удалось загрузить аудиопоток", canFallback = false)
                        }
                    } catch (_: Exception) {}
                }
            } else if (fading != null && !fading.isClosed) {
                val fadingChunk = fading.pcmQueue.poll(20, TimeUnit.MILLISECONDS)
                if (fadingChunk != null) {
                    val durNano = fading.fadeDurationNano
                    if (durNano > 0L) {
                        val elapsedNano = System.nanoTime() - fading.fadeStartTimeNano
                        if (elapsedNano >= durNano) {
                            fading.close()
                            fadingSession = null
                            continue
                        }
                        val p = (elapsedNano.toDouble() / durNano.toDouble()).coerceIn(0.0, 1.0)
                        val gainFading = kotlin.math.cos(p * (kotlin.math.PI / 2)).toFloat().coerceIn(0f, 1f)
                        PcmGainProcessor.applyGainDirect(fadingChunk, fadingChunk.size, gainFading)
                    }
                    writeAlignedChunk(line, fadingChunk, runEqualizerAndViz = true, trackGain = fading.trackGain)
                } else if (fading.isEofReached && fading.pcmQueue.isEmpty()) {
                    fading.close()
                    fadingSession = null
                }
            } else {
                try { Thread.sleep(10) } catch (_: Exception) {}
            }
        }
        closeSharedLineOnPumpThread()
    }

    override fun pause() {
        isPausedState = true
        isPlayingState = false
        AudioVisualizer.reset()
    }

    override fun resume(resumePosMs: Long) {
        val session = activeSession
        val line = javaSoundLine
        if (session != null && line != null && line.isOpen) {
            session.seekPosMs = resumePosMs
            session.lineStartMicrosecondPosition = line.microsecondPosition
        }
        currentPositionMs = resumePosMs
        isPlayingState = true
        isPausedState = false
    }

    override fun stop() {
        fadingSession?.close()
        fadingSession = null
        activeSession?.close()
        activeSession = null
        AudioVisualizer.reset()
        EqualizerEngine.resetState()
        pendingLineClose = true

        isPlayingState = false
        isPausedState = false
        currentPositionMs = 0L
    }

    override fun seekTo(positionMs: Long) {
        currentPositionMs = positionMs
        AudioVisualizer.clearDelayQueue()
    }

    override fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
    }

    override fun setTrackGain(gain: Float) {
        val clamped = gain.coerceIn(0.1f, 3.0f)
        currentTrackGain = clamped
        activeSession?.trackGain = clamped
    }

    override fun getDurationMs(): Long = durationMs

    fun setDurationMs(dur: Long) {
        durationMs = dur
    }

    override fun getCurrentPositionMs(): Long {
        if (isPausedState) return currentPositionMs

        val session = activeSession
        val line = javaSoundLine
        if (session != null && line != null && line.isOpen) {
            val startPos = session.lineStartMicrosecondPosition
            if (session.hasWrittenAudio) {
                val elapsedMs = (line.microsecondPosition - startPos) / 1000L
                val pos = (session.seekPosMs + elapsedMs).coerceAtLeast(0L)
                currentPositionMs = pos
                return pos
            }
            return session.seekPosMs
        }
        return currentPositionMs
    }

    override fun isPlaying(): Boolean = isPlayingState && !isPausedState

    override fun updateNearEndThreshold(thresholdMs: Long, expectedDurationMs: Long) {
        nearEndThresholdMs = thresholdMs
        nearEndExpectedDurationMs = expectedDurationMs
    }

    override fun release() {
        stop()
        isPumpRunning = false
        try {
            javaSoundLine?.close()
        } catch (_: Exception) {}
        javaSoundLine = null
    }
}
