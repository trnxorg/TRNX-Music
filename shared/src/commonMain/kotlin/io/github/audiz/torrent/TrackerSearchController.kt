package io.github.audiz.torrent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.DispatcherIO
import io.github.audiz.fckcensor.TorrentSearch
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tracker queries and file selection have an independent lifetime from the catalog search. */
internal class TrackerSearchController(
    private val scope: CoroutineScope,
    private val storage: () -> String,
    private val onSaved: () -> Unit,
    private val onMessage: (String) -> Unit,
) {
    var isOpen by mutableStateOf(false)
        private set
    private var torrentJob: Job? = null
    var query by mutableStateOf("")
        private set
    val results = mutableStateListOf<TorrentSearch.Result>()
    var searching by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Отчёт по движкам последнего поиска («Nyaa: 3 · Solid: недоступен …»). */
    var engineReport by mutableStateOf("")
        private set

    /** Упрощённый запрос, которым нашлись результаты (null — сработал исходный). */
    var fallbackQuery by mutableStateOf<String?>(null)
        private set

    var directRuTracker by mutableStateOf(false)
        private set
    var qualityFilter by mutableStateOf("all")
        private set

    var loginRequired by mutableStateOf(false)
        private set

    fun retryAfterLogin() {
        loginRequired = false
        if (directRuTracker && isOpen) search()
    }

    fun selectTracker(direct: Boolean, quality: String) {
        loginRequired = direct && Trackers.direct?.hasSession() == false
        directRuTracker = direct
        qualityFilter = quality
        if (query.isBlank()) edit("") else search()
    }

    fun open(prefill: String = "") {
        isOpen = true
        if (directRuTracker) loginRequired = Trackers.direct?.hasSession() == false
        // Let the user choose the tracker before sending a prefilled query.
        if (prefill.isNotBlank() && prefill != query) edit(prefill)
    }

    fun close() {
        torrentJob?.cancel()
        searching = false
        isOpen = false
    }

    fun edit(value: String) {
        torrentJob?.cancel()
        searching = false
        query = value
        results.clear()
        error = null
        engineReport = ""
        fallbackQuery = null
    }

    fun search() {
        val q = query.trim()
        edit(q)
        if (q.isBlank() || q.startsWith("magnet:", ignoreCase = true)) return
        if (directRuTracker && Trackers.direct?.hasSession() == false) {
            loginRequired = true
            return
        }
        loginRequired = false
        searching = true
        torrentJob = scope.launch {
            try {
                val direct = Trackers.direct?.takeIf { directRuTracker }
                val found = if (direct != null) direct.search(q, qualityFilter) else withContext(DispatcherIO) {
                    TorrentSearch.search(q, limit = 25,
                        includeRuTracker = Trackers.direct == null)
                }
                if (!isActive) return@launch
                results.addAll(found)
                if (direct == null) {
                    engineReport = TorrentSearch.lastEngineReport
                    fallbackQuery = TorrentSearch.lastFallbackQuery
                }
                if (found.isEmpty()) error = "Ничего не найдено. Сократите запрос или вставьте magnet-ссылку."
            } catch (e: CancellationException) {
                throw e
            } catch (_: TrackerLoginRequired) {
                if (isActive) loginRequired = true
            } catch (e: Exception) {
                if (isActive) error = e.message ?: "Не удалось выполнить поиск"
            } finally {
                if (isActive) searching = false
            }
        }
    }

    internal val picker by lazy {
        TorrentPicker(scope, storage,
            onLoginRequired = { loginRequired = true }) { _, _, _, _ ->
            onSaved()
        }
    }

    fun searchForTrack(track: FullTrackInfo) {
        open((track.artists.joinToString(", ") { it.name } + " " + track.title).trim())
    }

    fun chooseFiles(result: TorrentSearch.Result, song: String = "") {
        val topic = result.topicId
        if (topic != null) {
            val tracker = Trackers.direct ?: return
            picker.open("", result.title, song) { tracker.prepare(topic) }
        } else chooseTorrentFiles(result.magnet, result.title, song)
    }

    private fun chooseTorrentFiles(magnet: String, title: String, song: String = "") {
        error = null
        if (torrentHash(magnet) == null) {
            error = "Нужна magnet-ссылка с BTIH из 40 символов"
            return
        }
        picker.open(magnet, title, song)
    }

    fun deleteCache(result: TorrentSearch.Result) {
        scope.launch {
            try {
                val deleted = withContext(DispatcherIO) { torrentDeleteDownload(result.magnet) }
                onMessage(if (deleted) "Кэш раздачи удалён" else "Кэша этой раздачи нет. Сохранённые треки остаются в библиотеке.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onMessage("Не удалось удалить кэш раздачи")
            }
        }
    }

    fun downloadMagnet(magnet: String) = chooseTorrentFiles(magnet, "Файлы раздачи")
}
