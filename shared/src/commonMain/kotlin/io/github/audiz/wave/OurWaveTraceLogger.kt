package io.github.audiz.wave

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.DispatcherIO
import io.github.audiz.currentTimeMillis
import io.github.audiz.readTextFile
import io.github.audiz.synchronized
import io.github.audiz.util.AppLogger
import io.github.audiz.writeTextFileAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Diagnostic traces contain track titles. Opt in separately for each run. */
internal object WaveDiagnostics {
    var enabled by mutableStateOf(false)
}

internal class OurWaveTraceLogger(
    private val scope: CoroutineScope,
    private val getMusicStoragePath: () -> String,
    private val readStorage: (String) -> String? = ::readTextFile,
    private val writeStorage: (String, String) -> Boolean = ::writeTextFileAtomic,
    private val nowMs: () -> Long = ::currentTimeMillis,
    private val enabled: () -> Boolean = { true },
) : AiWaveTraceSink {
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private val pendingWrites = Channel<Unit>(Channel.CONFLATED)

    private var loadedFromPath: String? = null
    private var pendingPath: String? = null
    private var writerStarted = false

    private fun startWriterIfNeeded() {
        synchronized(lock) {
            if (writerStarted) return
            writerStarted = true
        }
        scope.launch(DispatcherIO) {
            loadExistingIfNeeded()
            for (signal in pendingWrites) {
                loadExistingIfNeeded()
                flushNow()
            }
        }
    }

    fun close() {
        pendingWrites.close()
    }

    fun recordSessionStart(mode: OurWaveMode, seeds: List<String>, anchor: String?) {
        if (!enabled()) return
        val payload = WaveSessionStartTrace(
            ts = nowMs(),
            mode = mode.name,
            seeds = seeds,
            anchor = anchor,
        )
        enqueueLine(compactJson.encodeToString(WaveSessionStartTrace.serializer(), payload))
    }

    fun recordBatch(trace: WaveBatchTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(WaveBatchTrace.serializer(), trace))
    }

    fun recordOutcome(trace: WaveOutcomeTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(WaveOutcomeTrace.serializer(), trace))
    }

    override fun recordAiPlan(trace: AiPlanTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(AiPlanTrace.serializer(), trace))
    }

    override fun recordAiSanitize(trace: AiSanitizeTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(AiSanitizeTrace.serializer(), trace))
    }

    override fun recordAiRecovery(trace: AiRecoveryTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(AiRecoveryTrace.serializer(), trace))
    }

    override fun recordAiDailyWaves(trace: AiDailyWavesTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(AiDailyWavesTrace.serializer(), trace))
    }

    override fun recordAiError(trace: AiErrorTrace) {
        if (!enabled()) return
        enqueueLine(compactJson.encodeToString(AiErrorTrace.serializer(), trace))
    }

    private fun enqueueLine(jsonLine: String) {
        val base = getMusicStoragePath().trim().ifBlank { return }
        val target = storagePath(base)
        synchronized(lock) {
            if (target != pendingPath) {
                lines.clear()
                loadedFromPath = null
                pendingPath = target
            }
            if (lines.size >= MAX_LINES) {
                lines.removeFirst()
            }
            lines.addLast(jsonLine)
        }
        startWriterIfNeeded()
        pendingWrites.trySend(Unit)
    }

    private suspend fun loadExistingIfNeeded() {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return
        val filePath = storagePath(basePath)
        synchronized(lock) {
            if (loadedFromPath == filePath) return
        }
        val existingLines = withContext(DispatcherIO) {
            try {
                readStorage(filePath)
                    ?.lineSequence()
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.toList()
                    .orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Не удалось прочитать $filePath: ${e.message}")
                emptyList()
            }
        }
        synchronized(lock) {
            if (filePath != pendingPath) return
            loadedFromPath = filePath
            if (existingLines.isNotEmpty()) {
                val buffered = lines.toList()
                lines.clear()
                val combined = (existingLines + buffered).takeLast(MAX_LINES)
                for (line in combined) {
                    lines.addLast(line)
                }
            }
        }
    }

    private fun flushNow() {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return
        val filePath = storagePath(basePath)
        val content = synchronized(lock) {
            if (filePath != loadedFromPath || lines.isEmpty()) return
            lines.joinToString("\n", postfix = "\n")
        }
        try {
            writeStorage(filePath, content)
        } catch (e: Throwable) {
            AppLogger.w(TAG, "Не удалось сохранить $filePath: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "OurWaveTraceLogger"
        private const val FILE_NAME = "ourwave_trace.jsonl"
        internal const val MAX_LINES = 2_000

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        fun storagePath(basePath: String): String {
            val trimmed = basePath.trimEnd('/', '\\')
            return "$trimmed/playlists/$FILE_NAME"
        }
    }
}
