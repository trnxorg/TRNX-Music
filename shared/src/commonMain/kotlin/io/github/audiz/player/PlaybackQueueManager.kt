package io.github.audiz.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import io.github.audiz.canonicalCatalogId
import io.github.audiz.AppConfigKeys
import io.github.audiz.loadAppConfig
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.saveAppConfig
import io.github.audiz.synchronized

class PlaybackQueueManager {
    companion object {
        const val MAX_HISTORY_SIZE = 100
        const val RECENT_HISTORY_SIZE = 5

        fun isSameTrack(track: FullTrackInfo, targetId: String?): Boolean {
            if (targetId == null) return false
            return isSameTrackId(track.id, targetId) || isSameTrackId(track.realId, targetId)
        }

        fun isSameTrackId(id1: String?, id2: String?): Boolean {
            if (id1 == null || id2 == null) return false
            return id1 == id2 || id1.removePrefix("local:").canonicalCatalogId() == id2.removePrefix("local:").canonicalCatalogId()
        }
    }

    private var _isShuffleEnabled = mutableStateOf(loadAppConfig(AppConfigKeys.PLAYER_SHUFFLE) == "true")
    var isShuffleEnabled: Boolean
        get() = _isShuffleEnabled.value
        set(value) {
            _isShuffleEnabled.value = value
            saveAppConfig(AppConfigKeys.PLAYER_SHUFFLE, value.toString())
        }

    var plannedNextTrack by mutableStateOf<FullTrackInfo?>(null)

    val playbackHistory = mutableStateListOf<String>()
    val forwardHistory = mutableStateListOf<String>()

    // 🔀 ID треков, уже сыгравших в текущем цикле перемешивания (True Shuffle)
    val playedInCycleTrackIds = mutableSetOf<String>()

    // ID последнего завершенного трека предыдущего цикла для защиты от повтора на стыке кругов
    var lastCompletedCycleTrackId: String? = null

    fun toggleShuffle(): Boolean {
        isShuffleEnabled = !isShuffleEnabled
        resetShuffleCycle()
        return isShuffleEnabled
    }

    fun setShuffle(enabled: Boolean) {
        if (isShuffleEnabled != enabled) {
            isShuffleEnabled = enabled
            resetShuffleCycle()
        }
    }

    fun recordPlayed(trackId: String) {
        if (trackId.isBlank()) return
        synchronized(playbackHistory) {
            playbackHistory.add(trackId)
            if (playbackHistory.size > MAX_HISTORY_SIZE) {
                playbackHistory.removeAt(0)
            }
        }
        recordPlayedInCycle(trackId)
    }

    fun recordPlayedInCycle(trackId: String) {
        if (trackId.isBlank()) return
        val clean = trackId.removePrefix("local:")
        playedInCycleTrackIds.add(trackId)
        playedInCycleTrackIds.add(clean)
    }

    fun isTrackPlayedInCycle(track: FullTrackInfo): Boolean {
        val clean = track.id.removePrefix("local:")
        val realClean = track.realId?.removePrefix("local:")
        return playedInCycleTrackIds.contains(track.id) ||
               playedInCycleTrackIds.contains(clean) ||
               (track.realId != null && playedInCycleTrackIds.contains(track.realId)) ||
               (realClean != null && playedInCycleTrackIds.contains(realClean))
    }

    fun resetShuffleCycle() {
        playedInCycleTrackIds.clear()
        lastCompletedCycleTrackId = null
    }

    fun recordForward(trackId: String) {
        if (trackId.isBlank()) return
        synchronized(forwardHistory) {
            forwardHistory.add(trackId)
            if (forwardHistory.size > MAX_HISTORY_SIZE) {
                forwardHistory.removeAt(0)
            }
        }
    }

    fun clearForwardHistory() {
        synchronized(forwardHistory) {
            forwardHistory.clear()
        }
    }

    fun clearAll() {
        synchronized(playbackHistory) { playbackHistory.clear() }
        synchronized(forwardHistory) { forwardHistory.clear() }
        plannedNextTrack = null
        resetShuffleCycle()
    }

    /**
     * Извлечь следующий трек из истории перемотки вперед (если пользователь нажимал ⏮, а затем ⏭).
     */
    fun popNextFromForwardHistory(
        activeId: String?,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>
    ): FullTrackInfo? {
        val track = popHistoryTrack(forwardHistory, activeId, loadedTracks, searchTracks)
        if (track != null && activeId != null) recordPlayed(activeId)
        return track
    }

    fun popPrevFromPlaybackHistory(
        activeId: String?,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>
    ): FullTrackInfo? {
        val track = popHistoryTrack(playbackHistory, activeId, loadedTracks, searchTracks)
        if (track != null && activeId != null) recordForward(activeId)
        return track
    }

    private fun popHistoryTrack(
        history: MutableList<String>,
        activeId: String?,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>,
    ): FullTrackInfo? = synchronized(history) {
        val tracks = historyTrackIndex(history, loadedTracks, searchTracks)
        while (history.isNotEmpty()) {
            val id = history.removeAt(history.lastIndex)
            if (!isSameTrackId(id, activeId)) {
                tracks[id.removePrefix("local:")]?.let { return@synchronized it }
            }
        }
        null
    }

    /**
     * Получить список идентификаторов последних воспроизведенных треков (до [limit] штук).
     * Включает текущий активный трек [activeId] (если задан) и предшествующие треки из [playbackHistory].
     * Возвращает уникальные идентификаторы треков в порядке от самых недавних к более ранним.
     */
    fun getRecentTrackIds(activeId: String?, limit: Int = RECENT_HISTORY_SIZE): List<String> {
        val recent = mutableListOf<String>()

        fun addIfNew(id: String?) {
            if (id.isNullOrBlank()) return
            if (recent.none { isSameTrackId(it, id) }) {
                recent.add(id)
            }
        }

        addIfNew(activeId)

        synchronized(playbackHistory) {
            for (i in playbackHistory.indices.reversed()) {
                if (recent.size >= limit) break
                addIfNew(playbackHistory[i])
            }
        }

        return recent
    }

    /**
     * 🔀 Вычисление списка кандидатов для режима перемешивания (Shuffle) без повторов треков (True Shuffle).
     *
     * 1. Все треки, уже сыгравшие в текущем круге (включая активный [activeId]), исключаются,
     *    чтобы каждый трек плейлиста сыграл ровно один раз.
     * 2. Если все треки плейлиста сыграли (круг завершен):
     *    - Автоматически запускается НОВЫЙ КРУГ со свежей перетасовкой (Вариант 1).
     *    - Защита на стыке: последний трек завершенного круга исключается из первого выбора нового круга,
     *      чтобы одна и та же композиция не играла дважды подряд.
     */
    fun getShuffleCandidates(
        activeId: String?,
        tracks: List<FullTrackInfo>
    ): List<FullTrackInfo> {
        if (tracks.isEmpty()) return emptyList()
        if (tracks.size <= 1) return tracks

        // Если в сыгранных треках круга нет ни одного трека из переданного списка (пользователь переключил плейлист), сбрасываем круг
        val hasAnyTrackFromCurrentList = tracks.any { isTrackPlayedInCycle(it) }
        if (!hasAnyTrackFromCurrentList && playedInCycleTrackIds.isNotEmpty()) {
            resetShuffleCycle()
        }

        if (activeId != null) {
            recordPlayedInCycle(activeId)
        }

        val unplayed = unplayedShuffleTracks(activeId, tracks)

        if (unplayed.isNotEmpty()) {
            return unplayed
        }

        // 3. Все треки плейлиста сыграли! Круг завершен.
        // Запоминаем последний отыгравший трек для защиты стыка между кругами
        lastCompletedCycleTrackId = activeId

        playedInCycleTrackIds.clear()

        return newShuffleCycleTracks(activeId, tracks)
    }

    internal fun previewShuffleCandidates(activeId: String?, tracks: List<FullTrackInfo>): List<FullTrackInfo> {
        if (tracks.size <= 1) return tracks
        return unplayedShuffleTracks(activeId, tracks).ifEmpty { newShuffleCycleTracks(activeId, tracks) }
    }

    private fun unplayedShuffleTracks(activeId: String?, tracks: List<FullTrackInfo>): List<FullTrackInfo> =
        tracks.filter { !isTrackPlayedInCycle(it) && !isSameTrack(it, activeId) }

    private fun newShuffleCycleTracks(activeId: String?, tracks: List<FullTrackInfo>): List<FullTrackInfo> =
        tracks.filterNot { isSameTrack(it, activeId) }.ifEmpty { tracks }

    internal fun peekHistoryTrack(
        history: List<String>,
        activeId: String?,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>,
    ): FullTrackInfo? = synchronized(history) {
        val tracks = historyTrackIndex(history, loadedTracks, searchTracks)
        history.asReversed().firstNotNullOfOrNull { id ->
            if (isSameTrackId(id, activeId)) null else tracks[id.removePrefix("local:")]
        }
    }

    internal fun tracksFromHistory(
        history: List<String>,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>,
    ): List<FullTrackInfo> = synchronized(history) {
        val tracks = historyTrackIndex(history, loadedTracks, searchTracks)
        history.mapNotNull { tracks[it.removePrefix("local:")] }
    }

    private fun historyTrackIndex(
        history: List<String>,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>,
    ): Map<String, FullTrackInfo> {
        if (history.isEmpty()) return emptyMap()
        val ids = history.mapTo(mutableSetOf()) { it.removePrefix("local:") }
        return buildMap {
            for (track in loadedTracks.asSequence() + searchTracks.asSequence()) {
                val id = track.id.removePrefix("local:")
                if (id in ids) getOrPut(id) { track }
                val realId = track.realId?.removePrefix("local:")
                if (realId != null && realId in ids) getOrPut(realId) { track }
                if (size == ids.size) break
            }
        }
    }

    fun calculateNextCandidate(
        activeId: String?,
        isWaveMode: Boolean,
        nextWaveTrack: FullTrackInfo?,
        loadedTracks: List<FullTrackInfo>,
        searchTracks: List<FullTrackInfo>
    ): FullTrackInfo? {
        if (isWaveMode) {
            return nextWaveTrack
        }

        peekHistoryTrack(forwardHistory, activeId, loadedTracks, searchTracks)?.let { return it }

        if (loadedTracks.isNotEmpty()) {
            if (isShuffleEnabled) {
                val candidates = getShuffleCandidates(activeId, loadedTracks)
                val existing = plannedNextTrack
                if (existing != null && candidates.any { isSameTrack(it, existing.id) }) {
                    return existing
                }
                return candidates.randomOrNull() ?: loadedTracks.firstOrNull { !isSameTrack(it, activeId) }
            } else {
                val currentIndex = if (activeId != null) loadedTracks.indexOfFirst { isSameTrack(it, activeId) } else -1
                if (currentIndex != -1) {
                    for (i in (currentIndex + 1) until loadedTracks.size) {
                        if (!isSameTrack(loadedTracks[i], activeId)) return loadedTracks[i]
                    }
                }
                val candidate = loadedTracks.firstOrNull { !isSameTrack(it, activeId) }
                if (candidate != null) return candidate
            }
        }

        if (searchTracks.isNotEmpty()) {
            if (isShuffleEnabled) {
                val candidates = getShuffleCandidates(activeId, searchTracks)
                val existing = plannedNextTrack
                if (existing != null && candidates.any { isSameTrack(it, existing.id) }) {
                    return existing
                }
                return candidates.randomOrNull() ?: searchTracks.firstOrNull { !isSameTrack(it, activeId) }
            } else {
                val currentIndex = if (activeId != null) searchTracks.indexOfFirst { isSameTrack(it, activeId) } else -1
                if (currentIndex != -1) {
                    for (i in (currentIndex + 1) until searchTracks.size) {
                        if (!isSameTrack(searchTracks[i], activeId)) return searchTracks[i]
                    }
                }
                val candidate = searchTracks.firstOrNull { !isSameTrack(it, activeId) }
                if (candidate != null) return candidate
            }
        }

        return null
    }

    fun getNextFromList(
        activeId: String?,
        tracks: List<FullTrackInfo>
    ): FullTrackInfo? {
        if (tracks.isEmpty()) return null
        if (isShuffleEnabled) {
            val candidates = getShuffleCandidates(activeId, tracks)
            return (plannedNextTrack?.takeIf { pt -> candidates.any { isSameTrack(it, pt.id) } })
                ?: candidates.randomOrNull()
                ?: tracks.first()
        } else {
            val currentIndex = if (activeId != null) tracks.indexOfFirst { isSameTrack(it, activeId) } else -1
            return if (currentIndex != -1 && currentIndex < tracks.size - 1) {
                tracks[currentIndex + 1]
            } else {
                tracks.first()
            }
        }
    }

    /**
     * Выбрать предыдущий трек из списка треков (последовательный порядок или возврат к последнему).
     */
    fun getPrevFromList(
        activeId: String?,
        tracks: List<FullTrackInfo>
    ): FullTrackInfo? {
        if (tracks.isEmpty()) return null
        val currentIndex = if (activeId != null) tracks.indexOfFirst { isSameTrack(it, activeId) } else -1
        return if (currentIndex > 0) {
            tracks[currentIndex - 1]
        } else {
            tracks.last()
        }
    }
}
