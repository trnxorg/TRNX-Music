package io.github.audiz.wave.ai

import androidx.compose.runtime.Composable
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

private const val PCM_RATE_HZ = 16_000
private val mono16Format = AudioFormat(PCM_RATE_HZ.toFloat(), 16, 1, true, false)

private fun locateBinary(name: String): String? =
    System.getenv("PATH")
        .orEmpty()
        .split(File.pathSeparatorChar)
        .asSequence()
        .filter { it.isNotBlank() }
        .map { File(it, name) }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.absolutePath

private fun isLinuxHost(): Boolean =
    System.getProperty("os.name").orEmpty().lowercase().contains("linux")

internal actual fun isDesktopMicAvailable(): Boolean {
    if (isLinuxHost()) {
        if (locateBinary("parec") != null || locateBinary("arecord") != null) return true
    }
    return runCatching {
        AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, mono16Format))
    }.getOrDefault(false)
}

internal actual fun startDesktopMicSession(maxSeconds: Int): DesktopMicSession? {
    val maxBytes = PCM_RATE_HZ * 2 * maxSeconds.coerceIn(1, 30)
    if (isLinuxHost()) {
        // parec streams raw PCM on both PulseAudio and PipeWire (pipewire-pulse) without pipe-format errors.
        if (locateBinary("parec") != null) {
            tryStartProcessSession(
                listOf("parec", "--format=s16le", "--rate=$PCM_RATE_HZ", "--channels=1", "--latency-msec=50"),
                maxBytes,
            )?.let { return it }
        }
        if (locateBinary("arecord") != null) {
            tryStartProcessSession(
                listOf("arecord", "-q", "-f", "S16_LE", "-r", "$PCM_RATE_HZ", "-c", "1", "-t", "raw"),
                maxBytes,
            )?.let { return it }
        }
    }
    return runCatching { JavaxMicSession(maxBytes) }.getOrNull()
}

private fun tryStartProcessSession(command: List<String>, maxBytes: Int): DesktopMicSession? =
    runCatching {
        val session = ProcessMicSession(command, maxBytes)
        if (!session.awaitHealthyStart()) {
            session.abort()
            null
        } else {
            session
        }
    }.getOrNull()

@Composable
internal actual fun rememberNativeSpeechLauncher(
    onText: (String) -> Unit,
    onError: (String) -> Unit,
    onActiveChanged: (Boolean) -> Unit,
): (() -> Unit)? = null

private class ProcessMicSession(
    command: List<String>,
    private val maxBytes: Int,
) : DesktopMicSession {
    private val stopped = AtomicBoolean(false)
    private val buffer = ByteArrayOutputStream(PCM_RATE_HZ * 2 * 4)
    private val proc: Process = ProcessBuilder(command)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    private val readerThread: Thread = Thread {
        val chunk = ByteArray(4096)
        try {
            proc.inputStream.use { input ->
                while (!stopped.get()) {
                    val remaining = synchronized(buffer) { maxBytes - buffer.size() }
                    if (remaining <= 0) break
                    val count = input.read(chunk)
                    if (count <= 0) break
                    val allowed = minOf(count, remaining)
                    if (allowed > 0) {
                        synchronized(buffer) { buffer.write(chunk, 0, allowed) }
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }.apply {
        isDaemon = true
        name = "AudizMicReader"
        start()
    }

    // Detects binaries that fail immediately (e.g. parec when PulseAudio/pipewire-pulse is unavailable).
    fun awaitHealthyStart(): Boolean {
        val exitedEarly = runCatching { proc.waitFor(80L, TimeUnit.MILLISECONDS) }.getOrDefault(true)
        return !exitedEarly || synchronized(buffer) { buffer.size() > 0 }
    }

    override fun stopAndCollectPcm(): ByteArray {
        terminate()
        return synchronized(buffer) { buffer.toByteArray() }
    }

    override fun abort() {
        terminate()
        synchronized(buffer) { buffer.reset() }
    }

    private fun terminate() {
        if (!stopped.compareAndSet(false, true)) return
        if (proc.isAlive) {
            proc.destroy()
            val exited = runCatching { proc.waitFor(500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited && proc.isAlive) proc.destroyForcibly()
        }
        runCatching { readerThread.join(600L) }
    }
}

private class JavaxMicSession(
    private val maxBytes: Int,
) : DesktopMicSession {
    private val stopped = AtomicBoolean(false)
    private val buffer = ByteArrayOutputStream(PCM_RATE_HZ * 2 * 4)
    private val line: TargetDataLine = (AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, mono16Format)) as TargetDataLine).apply {
        open(mono16Format, 8192)
        start()
    }
    private val readerThread: Thread = Thread {
        val chunk = ByteArray(2048)
        try {
            while (!stopped.get()) {
                val remaining = synchronized(buffer) { maxBytes - buffer.size() }
                if (remaining <= 0) break
                val allowed = minOf(chunk.size, remaining)
                val count = line.read(chunk, 0, allowed)
                if (count > 0) {
                    synchronized(buffer) { buffer.write(chunk, 0, count) }
                }
            }
        } catch (_: Throwable) {
        }
    }.apply {
        isDaemon = true
        name = "AudizJavaxMic"
        start()
    }

    override fun stopAndCollectPcm(): ByteArray {
        terminate()
        return synchronized(buffer) { buffer.toByteArray() }
    }

    override fun abort() {
        terminate()
        synchronized(buffer) { buffer.reset() }
    }

    private fun terminate() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { line.stop() }
        runCatching { line.close() }
        runCatching { readerThread.join(600L) }
    }
}
