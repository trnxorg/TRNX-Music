/* SPDX-License-Identifier: GPL-3.0-only
 * Adapted from Nari MusicService. Only direct audio, no video or transcoding.
 */
package io.github.audiz.trnx

import android.content.Context
import io.github.audiz.fckcensor.YoutubeEngine
import io.github.audiz.fckcensor.YoutubeFailure
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmMatcher
import io.github.audiz.models.DownloadedTrackAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock

internal class YoutubeBackend(private val context: Context) : YoutubeEngine {
    // Limit native processes, especially when downloading an album.
    private val slots = Semaphore(2)
    private val audioFormat = "bestaudio[ext=m4a][protocol=https][vcodec=none]"

    private val BUNDLED_VERSION = "2026.12.06"
    private val BUNDLED_SHA = "72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d"
    private val lock = ReentrantReadWriteLock()
    @Volatile private var initialized = false
    private fun prefs(context: Context) = context.getSharedPreferences("trnx_youtube_v1", Context.MODE_PRIVATE)
    private fun executable(context: Context) = File(context.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}")

    @Synchronized private fun init(context: Context) {
        if (initialized) return
        YoutubeDL.init(context)
        val previous = File(executable(context).path + ".previous")
        if (previous.exists()) Files.move(previous.toPath(), executable(context).toPath(), StandardCopyOption.REPLACE_EXISTING)
        val p = prefs(context)
        if (p.getString("bundle", "") != BUNDLED_VERSION) {
            val manual = p.getString("version", "").orEmpty()
            if (manual <= BUNDLED_VERSION) {
                val target = executable(context)
                val stage = File(target.path + ".new")
                context.assets.open("youtube/yt-dlp").use { input -> stage.outputStream().use { input.copyTo(it) } }
                val sha = MessageDigest.getInstance("SHA-256").digest(stage.readBytes()).joinToString("") { "%02x".format(it) }
                check(sha == BUNDLED_SHA) { "Повреждён встроенный yt-dlp" }
                Files.move(stage.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                p.edit().putString("version", BUNDLED_VERSION).apply()
            }
            p.edit().putString("bundle", BUNDLED_VERSION).apply()
        }
        initialized = true
    }

    override val version: String
        get() = prefs(context).getString("version", BUNDLED_VERSION) ?: BUNDLED_VERSION

    private fun execute(context: Context, request: YoutubeDLRequest, processId: String, timeout: Long = 180,
                        active: () -> Unit = {}, progress: ((Float, Long, String) -> Unit)? = null): String {
        init(context)
        lock.readLock().lock()
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            request.addOption("--ignore-config").addOption("--no-plugin-dirs").addOption("--no-colors")
                .addOption("--socket-timeout", 7).addOption("--retries", 0).addOption("--extractor-retries", 0).addOption("--fragment-retries", 1)
                .addOption("--no-playlist")
            val start = System.nanoTime()
            watchdog.scheduleAtFixedRate({
                try {
                    active()
                    if (TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) > timeout) {
                        timedOut.set(true)
                        YoutubeDL.destroyProcessById(processId)
                    }
                } catch (_: Exception) { YoutubeDL.destroyProcessById(processId) }
            }, 1, 1, TimeUnit.SECONDS)
            active()
            return YoutubeDL.execute(request, processId, progress).out.also { active() }
        } catch (error: Exception) {
            active() // Preserve explicit cancellation instead of reporting it as a YouTube restriction.
            val (code, message) = if (timedOut.get()) "timeout" to "YouTube не ответил вовремя." else YoutubeProtocol.error(error.message.orEmpty())
            throw YoutubeFailure(code, message)
        } finally {
            watchdog.shutdownNow()
            lock.readLock().unlock()
        }
    }

    override suspend fun search(query: String) = slots.withPermit {
        withContext(Dispatchers.IO) {
            val (spec, range) = YoutubeProtocol.searchSpec(query.trim(), 0)
            val request = YoutubeDLRequest(spec).addOption("--flat-playlist")
                .addOption("--skip-download").addOption("--dump-single-json")
            if (spec.startsWith("ytsearch")) request.addOption("--playlist-items", "${range.first}:${range.last}")
            val job = currentCoroutineContext()
            val raw = JSONObject(execute(context, request, "search-${System.nanoTime()}", 32, { job.ensureActive() }))
            val entries = raw.optJSONArray("entries") ?: JSONArray().put(raw)
            (0 until entries.length()).mapNotNull { i ->
                val item = entries.optJSONObject(i) ?: return@mapNotNull null
                val track = runCatching { YoutubeProtocol.track(item) }.getOrNull() ?: return@mapNotNull null
                if (track.optBoolean("live") || !track.optBoolean("available")) return@mapNotNull null
                val id = track.getString("youtube_id")
                YtmCatalog.YtmTrack(id, track.getString("title"), track.getString("artist"), null,
                    track.optLong("duration_ms") / 1000, "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                    track.optString("album").takeIf { it.isNotBlank() })
            }
        }
    }

    private fun audio(video: String) = YoutubeDLRequest(YoutubeProtocol.url(video))
        .addOption("-f", audioFormat).addOption("--match-filters", "!is_live")

    override suspend fun stream(videoId: String) = slots.withPermit {
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val request = audio(videoId).addOption("--skip-download").addOption("--dump-single-json")
            val result = JSONObject(execute(context, request, "stream-${System.nanoTime()}", 40, { job.ensureActive() }))
            val url = result.getString("url")
            require(url.startsWith("https://") && !result.optBoolean("has_drm"))
            YtmMatcher.AudioStream(url, "audio/mp4", (result.optDouble("abr", 0.0) * 1000).toInt(),
                result.optLong("filesize").takeIf { it > 0 },
                result.optJSONObject("http_headers")?.optString("User-Agent")?.takeIf { it.isNotBlank() })
        }
    }

    override suspend fun download(videoId: String) = slots.withPermit {
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val stage = Files.createTempDirectory(context.cacheDir.toPath(), "trnx-yt-").toFile()
            val file = File(stage, "track.m4a")
            try {
                check(stage.usableSpace > 64_000_000L) { "Не хватает места для временного файла" }
                // YamSync receives byte arrays. Reject long mixes before allocating that buffer.
                val request = audio(videoId).addOption("--max-filesize", "48M")
                    .addOption("--no-continue").addOption("--no-mtime").addOption("--no-progress")
                    .addOption("-o", file.absolutePath)
                execute(context, request, "download-${stage.name}", 300, {
                    job.ensureActive()
                    check(stage.listFiles().orEmpty().none { it.length() > 48L * 1024 * 1024 })
                })
                check(file.isFile && file.length() in 12L..(48L * 1024 * 1024)) {
                    "Трек не получен или больше 48 МБ"
                }
                val bytes = file.readBytes()
                check(String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp") { "Неверный контейнер M4A" }
                DownloadedTrackAudio(result = bytes, type = "m4a")
            } finally {
                stage.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
                stage.delete()
            }
        }
    }

    override suspend fun update(): String = withContext(Dispatchers.IO) {
        init(context)
        check(lock.writeLock().tryLock()) { "Дождитесь завершения запросов и загрузок YouTube" }
        val target = executable(context)
        val previous = File(target.path + ".previous")
        try {
            val backup = File(target.path + ".backup-tmp")
            Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(backup.toPath(), previous.toPath(), StandardCopyOption.REPLACE_EXISTING)
            val outcome = YoutubeDL.updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            check(outcome != null) { "Не удалось получить версию с GitHub" }
            val version = YoutubeDL.execute(YoutubeDLRequest(emptyList()).addOption("--ignore-config").addOption("--version")).out.trim()
            check(version.matches(Regex("""\d{4}\.\d{2}\.\d{2}(?:\.\d+)?"""))) { "Неверная версия yt-dlp" }
            prefs(context).edit().putString("version", version).apply()
            previous.delete()
            version
        } catch (_: Exception) {
            if (previous.exists()) Files.move(previous.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            throw YoutubeFailure("update_failed", "Не удалось обновить yt-dlp с GitHub; предыдущая версия сохранена")
        } finally { lock.writeLock().unlock() }
    }
}
