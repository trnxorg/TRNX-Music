package io.github.audiz.util

import io.github.audiz.appendLogToFile
import io.github.audiz.core.CoreLogger
import io.github.audiz.currentTimeMillis
import io.github.audiz.localTimezoneOffsetMs
import io.github.audiz.synchronized
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object AppLogger {
    private val logsList = mutableListOf<String>()
    private val _logsFlow = MutableStateFlow<List<String>>(emptyList())
    val logsFlow = _logsFlow.asStateFlow()
    private val lock = Any()

    init {
        CoreLogger.listener = { level, tag, message, throwable ->
            log(level, tag, message, throwable)
        }
    }

    fun d(tag: String, message: String) = log("DEBUG", tag, message)
    fun i(tag: String, message: String) = log("INFO", tag, message)
    fun w(tag: String, message: String) = log("WARN", tag, message)
    fun e(tag: String, message: String, throwable: Throwable? = null) = log("ERROR", tag, message, throwable)

    fun log(level: String, tag: String, message: String, throwable: Throwable? = null) {
        val fullMsg = if (throwable != null) "$message\n${throwable.stackTraceToString()}" else message
        val timestamp = formatTimestamp(currentTimeMillis(), localTimezoneOffsetMs())
        val entry = "$timestamp [$level][$tag] $fullMsg"
        println(entry)

        synchronized(lock) {
            if (logsList.size > 500) {
                logsList.removeAt(0)
            }
            logsList.add(entry)
            _logsFlow.value = logsList.toList()
        }

        try {
            appendLogToFile(entry)
        } catch (_: Throwable) {}
    }

    fun getLogsText(): String {
        return synchronized(lock) {
            logsList.joinToString("\n", transform = ::redactLogEntry)
        }
    }

    fun clear() {
        synchronized(lock) {
            logsList.clear()
            _logsFlow.value = emptyList()
        }
    }

    private fun formatTimestamp(nowMs: Long, tzOffsetMs: Long): String {
        val localMs = nowMs + tzOffsetMs
        val local = GMTDate(localMs)
        val millis = ((localMs % 1000L) + 1000L) % 1000L
        val year = local.year.toString().padStart(4, '0')
        val month = (local.month.ordinal + 1).toString().padStart(2, '0')
        val day = local.dayOfMonth.toString().padStart(2, '0')
        val hours = local.hours.toString().padStart(2, '0')
        val minutes = local.minutes.toString().padStart(2, '0')
        val seconds = local.seconds.toString().padStart(2, '0')
        val ms = millis.toString().padStart(3, '0')
        return "$year-$month-$day $hours:$minutes:$seconds.$ms"
    }
}

private val privateHeader = Regex("""(?i)\b(?:authorization|cookie|set-cookie|x-api-key|x-auth-token)\s*[:=]\s*.*""")
private val privateField = Regex("""(?i)\b(?:access_token|refresh_token|token|password|sessionid|client_secret|api_key)["']?\s*[:=]\s*["']?[^,;\s"']+""")
private val privateUrl = Regex("""(?i)\b(?:https?|yamsync|magnet)[:][^\s<>]+""")

/** Don't export signed URLs, pairing links or authentication headers to the share sheet. */
internal fun redactLogEntry(entry: String): String = entry
    .replace(privateHeader, "[header]")
    .replace(privateUrl, "[link]")
    .replace(privateField, "[private]")
