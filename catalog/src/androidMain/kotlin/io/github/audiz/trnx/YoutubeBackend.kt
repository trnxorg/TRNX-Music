/* SPDX-License-Identifier: GPL-3.0-only
 * Adapted from Nari MusicService. Only direct audio, no video or transcoding.
 */
package io.github.audiz.trnx

import android.content.Context
import io.github.audiz.fckcensor.YoutubeEngine
import io.github.audiz.fckcensor.YoutubeVideoSearch
import io.github.audiz.fckcensor.YoutubeFailure
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmMatcher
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

class YoutubeBackend(private val context: Context) : YoutubeEngine {
    // Limit native processes, especially when downloading an album.
    private val slots = Semaphore(2)

    private val BUNDLED_VERSION = "2026.12.06"
    private val BUNDLED_SHA = "72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d"
    private val lock = ReentrantReadWriteLock()
    @Volatile private var initialized = false
    private fun prefs(context: Context) = context.getSharedPreferences("trnx_youtube_v1", Context.MODE_PRIVATE)
    private fun executable(context: Context) = File(context.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}")

    @Synchronized private fun init(context: Context) {
        if (initialized) return
        try {
            YoutubeDL.init(context)
        } catch (e: LinkageError) {
            throw YoutubeFailure("runtime", "Не удалось запустить yt-dlp. Проверьте обновления приложения.")
        } catch (e: Exception) {
            throw YoutubeFailure("runtime", "Не удалось распаковать yt-dlp. Проверьте свободное место и повторите поиск.")
        }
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
        var proxyFile: File? = null
        try {
            request.addOption("--ignore-config").addOption("--no-plugin-dirs").addOption("--no-colors")
                .addOption("--socket-timeout", 7).addOption("--retries", 0).addOption("--extractor-retries", 0).addOption("--fragment-retries", 1)
                .addOption("--no-playlist")
            io.github.audiz.network.CatalogNetwork.proxy?.let { proxy ->
                // Keep HTTP credentials out of process arguments and diagnostic output.
                val url = YoutubeProtocol.proxyUrl(proxy)
                if (proxy.username.isEmpty()) request.addOption("--proxy", url)
                else {
                    val file = File.createTempFile("yt-network-", ".conf", context.cacheDir)
                    proxyFile = file
                    file.writeText("--proxy $url\\n")
                    request.addOption("--config-locations", file.absolutePath)
                }
            }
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
            proxyFile?.delete()
            watchdog.shutdownNow()
            lock.readLock().unlock()
        }
    }

    override suspend fun search(query: String) = withContext(Dispatchers.IO) {
        val text = query.trim()
        val (spec, range) = YoutubeProtocol.searchSpec(text, 0)
        if (spec.startsWith("ytsearch")) {
            YoutubeVideoSearch.search(text) { searchWithDlp(spec, range) }
        } else {
            // An exact link must not become a free-text query.
            searchWithDlp(spec, range)
        }
    }

    private suspend fun searchWithDlp(spec: String, range: IntRange) = slots.withPermit {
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

    override suspend fun audioStreams(videoId: String) = slots.withPermit {
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val request = YoutubeDLRequest(YoutubeProtocol.url(videoId))
                .addOption("-f", "bestaudio[protocol=https]")
                .addOption("--match-filters", "!is_live")
                .addOption("--skip-download").addOption("--dump-single-json")
            val result = JSONObject(execute(context, request, "audio-${System.nanoTime()}", 20, { job.ensureActive() }))
            YoutubeProtocol.audioStreams(result, videoId)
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
