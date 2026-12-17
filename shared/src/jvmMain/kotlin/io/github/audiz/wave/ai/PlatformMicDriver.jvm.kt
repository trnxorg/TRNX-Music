package io.github.audiz.wave.ai

import androidx.compose.runtime.Composable
import java.io.ByteArrayOutputStream
import java.io.File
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
    if (isLinuxHost() && locateBinary("pw-record") != null) return true
    val javaxOk = runCatching {
        AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, mono16Format))
    }.getOrDefault(false)
    if (javaxOk) return true
    return isLinuxHost() && locateBinary("arecord") != null
}

internal actual fun startDesktopMicSession(maxSeconds: Int): DesktopMicSession? {
    val maxBytes = PCM_RATE_HZ * 2 * maxSeconds.coerceIn(1, 30)
    if (isLinuxHost() && locateBinary("pw-record") != null) {
        return runCatching {
            ProcessMicSession(
                listOf("pw-record", "--format", "s16", "--rate", "$PCM_RATE_HZ", "--channels", "1", "-"),
                maxBytes,
            )
        }.getOrNull()
    }
    val javaxSession = runCatching { JavaxMicSession(maxBytes) }.getOrNull()
    if (javaxSession != null) return javaxSession
    if (isLinuxHost() && locateBinary("arecord") != null) {
        return runCatching {
            ProcessMicSession(
                listOf("arecord", "-q", "-f", "S16_LE", "-r", "$PCM_RATE_HZ", "-c", "1", "-t", "raw"),
                maxBytes,
            )
        }.getOrNull()
    }
    return null
}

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
    private val proc: Process = ProcessBuilder(command).redirectErrorStream(false).start()
    private val readerThread: Thread = Thread {
        val chunk = ByteArray(4096)
        try {
            proc.inputStream.use { input ->
                while (!stopped.get() && buffer.size() < maxBytes) {
                    val count = input.read(chunk)
                    if (count <= 0) break
                    val allowed = minOf(count, maxBytes - buffer.size())
                    if (allowed > 0) buffer.write(chunk, 0, allowed)
                }
            }
        } catch (_: Throwable) {
        }
    }.apply {
        isDaemon = true
        name = "AudizMicReader"
        start()
    }

    override fun stopAndCollectPcm(): ByteArray {
        terminate()
        return buffer.toByteArray()
    }

    override fun abort() {
        terminate()
        buffer.reset()
    }

    private fun terminate() {
        if (!stopped.compareAndSet(false, true)) return
        if (proc.isAlive) {
            proc.destroy()
            runCatching { proc.waitFor() }
            if (proc.isAlive) proc.destroyForcibly()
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
            while (!stopped.get() && buffer.size() < maxBytes) {
                val allowed = minOf(chunk.size, maxBytes - buffer.size())
                val count = line.read(chunk, 0, allowed)
                if (count > 0) buffer.write(chunk, 0, count)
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
        return buffer.toByteArray()
    }

    override fun abort() {
        terminate()
        buffer.reset()
    }

    private fun terminate() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { line.stop() }
        runCatching { line.close() }
        runCatching { readerThread.join(600L) }
    }
}
