package io.github.audiz.sync

import io.github.audiz.currentTimeMillis
import io.github.audiz.models.*

/**
 * 🔀 Движок вычисления расхождений и слияния медиатек в стиле «Merge Request».
 * Включает умное сопоставление треков с устойчивостью к различиям в именах файлов, слагах и тегах.
 */
object YamSyncDiffEngine {

    private val EXT_REGEX = Regex("""\.(mp3|m4a|flac|wav|aac|ogg)$""")
    private val PUNCT_REGEX = Regex("""[\-_—–/\\,.:;()\[\]{}'"`]""")
    private val WS_REGEX = Regex("""\s+""")
    private val STOP_WORDS = setOf(
        "unknown", "artist", "track", "audio", "official", "video", "remastered", "remaster",
        "original", "mix", "edit", "version", "feat", "ft", "featuring", "flac", "mp3", "m4a",
        "320kbps", "kbps", "hq", "lq", "the", "a", "an", "of", "in", "on", "at", "by", "for", "with"
    )

    internal class TrackLookupIndex(initialTracks: List<YamSyncTrack> = emptyList()) {
        private val tracks = ArrayList<YamSyncTrack>(initialTracks.size)
        private val byChecksum = HashMap<String, MutableList<Int>>()
        private val byMatchKey = HashMap<String, MutableList<Int>>()
        private val byFileStem = HashMap<String, MutableList<Int>>()

        private var tokenIndexBuilt = false
        private val tokensByIdx = ArrayList<Set<String>>()
        private val fileStemsByIdx = ArrayList<String>()
        private val titleTokensByIdx = ArrayList<Set<String>?>()
        private val byToken = HashMap<String, MutableList<Int>>()

        init {
            for (t in initialTracks) {
                add(t)
            }
        }

        fun add(track: YamSyncTrack): Int {
            val idx = tracks.size
            tracks.add(track)
            val stem = fileStemOf(track)
            fileStemsByIdx.add(stem)
            indexExact(idx, track, stem)
            if (tokenIndexBuilt) {
                val tokens = computeFullTokens(track, stem)
                tokensByIdx.add(tokens)
                titleTokensByIdx.add(null)
                for (tok in tokens) {
                    byToken.getOrPut(tok) { mutableListOf() }.add(idx)
                }
            }
            return idx
        }

        fun replace(idx: Int, track: YamSyncTrack) {
            val previous = tracks[idx]
            if (previous == track) return
            fun MutableMap<String, MutableList<Int>>.forget(key: String) {
                val list = this[key] ?: return
                list.remove(idx)
                if (list.isEmpty()) remove(key)
            }
            byChecksum.forget(previous.checksum.lowercase())
            byMatchKey.forget(previous.matchKey.lowercase())
            byFileStem.forget(fileStemsByIdx[idx])
            if (tokenIndexBuilt) tokensByIdx[idx].forEach { byToken.forget(it) }
            tracks[idx] = track
            val stem = fileStemOf(track)
            fileStemsByIdx[idx] = stem
            indexExact(idx, track, stem)
            if (tokenIndexBuilt) {
                val tokens = computeFullTokens(track, stem)
                tokensByIdx[idx] = tokens
                titleTokensByIdx[idx] = null
                for (tok in tokens) {
                    byToken.getOrPut(tok) { mutableListOf() }.add(idx)
                }
            }
        }

        operator fun get(idx: Int): YamSyncTrack = tracks[idx]

        fun hasMatch(target: YamSyncTrack): Boolean = findFirstMatchIndex(target) >= 0

        fun findFirstMatch(target: YamSyncTrack): YamSyncTrack? {
            val idx = findFirstMatchIndex(target)
            return if (idx >= 0) tracks[idx] else null
        }

        fun findFirstMatchIndex(target: YamSyncTrack, excluded: BooleanArray? = null): Int {
            if (tracks.isEmpty()) return -1

            // 1. Точные совпадения за O(1) — без токенизации и Regex
            val cs = if (target.checksum.isNotBlank()) target.checksum.lowercase() else ""
            if (cs.isNotEmpty()) {
                byChecksum[cs]?.firstOrNull { excluded == null || !excluded[it] }?.let { return it }
            }
            val mk = if (target.matchKey.isNotBlank()) target.matchKey.lowercase() else ""
            if (mk.isNotEmpty()) {
                byMatchKey[mk]?.firstOrNull { excluded == null || !excluded[it] }?.let { return it }
            }
            val fnB = fileStemOf(target)
            if (fnB.isNotEmpty()) {
                byFileStem[fnB]?.firstOrNull {
                    (excluded == null || !excluded[it]) && canMatchByStem(tracks[it], target)
                }?.let { return it }
            }

            // 2. Нечёткий поиск через инвертированный индекс по токенам
            val tokensB = computeFullTokens(target, fnB)
            if (tokensB.isEmpty()) return -1

            ensureTokenIndex()

            val candidates = LinkedHashSet<Int>()
            for (tok in tokensB) {
                val list = byToken[tok] ?: continue
                for (idx in list) {
                    if (excluded == null || !excluded[idx]) {
                        candidates.add(idx)
                    }
                }
            }
            if (candidates.isEmpty()) return -1

            var bestIdx = Int.MAX_VALUE
            var titleTokensB: Set<String>? = null
            for (idx in candidates) {
                if (idx >= bestIdx) continue
                // Совпадения по имени уже проверены выше.
                if (fnB.isNotEmpty() && fileStemsByIdx[idx] == fnB) continue
                val a = tracks[idx]
                val tokensA = tokensByIdx[idx]
                if (matchesByTokens(
                        a = a,
                        b = target,
                        fnA = fileStemsByIdx[idx],
                        fnB = fnB,
                        tokensA = tokensA,
                        tokensB = tokensB,
                        getTitleTokensA = {
                            titleTokensByIdx[idx] ?: normalizeTokens(a.title).also { titleTokensByIdx[idx] = it }
                        },
                        getTitleTokensB = {
                            titleTokensB ?: normalizeTokens(target.title).also { titleTokensB = it }
                        }
                    )
                ) {
                    bestIdx = idx
                }
            }
            return if (bestIdx == Int.MAX_VALUE) -1 else bestIdx
        }

        private fun indexExact(idx: Int, track: YamSyncTrack, stem: String) {
            if (track.checksum.isNotBlank()) {
                byChecksum.getOrPut(track.checksum.lowercase()) { mutableListOf() }.add(idx)
            }
            if (track.matchKey.isNotBlank()) {
                byMatchKey.getOrPut(track.matchKey.lowercase()) { mutableListOf() }.add(idx)
            }
            if (stem.isNotEmpty()) {
                byFileStem.getOrPut(stem) { mutableListOf() }.add(idx)
            }
        }

        private fun ensureTokenIndex() {
            if (tokenIndexBuilt) return
            tokenIndexBuilt = true
            tokensByIdx.ensureCapacity(tracks.size)
            titleTokensByIdx.ensureCapacity(tracks.size)
            for (i in tracks.indices) {
                val tokens = computeFullTokens(tracks[i], fileStemsByIdx[i])
                tokensByIdx.add(tokens)
                titleTokensByIdx.add(null)
                for (tok in tokens) {
                    byToken.getOrPut(tok) { mutableListOf() }.add(i)
                }
            }
        }
    }

    fun calculateDiff(
        localManifest: YamSyncManifest,
        remoteManifest: YamSyncManifest
    ): List<YamSyncPlaylistDiff> {
        val result = mutableListOf<YamSyncPlaylistDiff>()

        val localMap = localManifest.playlists.associateBy { normalizeTitle(it.title) }
        val remoteMap = remoteManifest.playlists.associateBy { normalizeTitle(it.title) }
        val remoteAvailableIndex by lazy(LazyThreadSafetyMode.NONE) {
            TrackLookupIndex(remoteManifest.availableFiles)
        }

        val allTitles = (localMap.keys + remoteMap.keys).toList()

        for (titleKey in allTitles) {
            val localPl = localMap[titleKey]
            val remotePl = remoteMap[titleKey]

            when {
                localPl != null && remotePl == null -> {
                    result.add(
                        YamSyncPlaylistDiff(
                            playlistId = localPl.id,
                            title = localPl.title,
                            state = YamSyncDiffState.NEW_LOCAL,
                            localPlaylist = localPl,
                            remotePlaylist = null,
                            localOnlyTracks = localPl.tracks,
                            remoteOnlyTracks = emptyList(),
                            commonTracks = emptyList(),
                            resolution = YamSyncResolution.KEEP_LOCAL
                        )
                    )
                }
                localPl == null && remotePl != null -> {
                    // Если на удаленном устройстве в плейлисте 0 реальных файлов на диске, не навязываем его
                    val hasFilesOnRemote = remotePl.tracks.isEmpty() || remotePl.tracks.any { remTrack ->
                        remoteAvailableIndex.hasMatch(remTrack)
                    }
                    val defaultResolution = if (hasFilesOnRemote) YamSyncResolution.TAKE_REMOTE else YamSyncResolution.KEEP_LOCAL
                    result.add(
                        YamSyncPlaylistDiff(
                            playlistId = remotePl.id,
                            title = remotePl.title,
                            state = YamSyncDiffState.NEW_REMOTE,
                            localPlaylist = null,
                            remotePlaylist = remotePl,
                            localOnlyTracks = emptyList(),
                            remoteOnlyTracks = remotePl.tracks,
                            commonTracks = emptyList(),
                            resolution = defaultResolution
                        )
                    )
                }
                localPl != null && remotePl != null -> {
                    val remoteTracks = remotePl.tracks
                    val remoteIndex = TrackLookupIndex(remoteTracks)
                    val remoteUsed = BooleanArray(remoteTracks.size)
                    val localMatched = BooleanArray(localPl.tracks.size)
                    val commonTracks = mutableListOf<YamSyncTrack>()

                    for (i in localPl.tracks.indices) {
                        val localTrack = localPl.tracks[i]
                        val matchIndex = remoteIndex.findFirstMatchIndex(localTrack, excluded = remoteUsed)
                        if (matchIndex >= 0) {
                            remoteUsed[matchIndex] = true
                            localMatched[i] = true
                            val best = pickBestTrackRepresentation(localTrack, remoteTracks[matchIndex])
                            commonTracks.add(best)
                        }
                    }

                    val localOnlyTracks = localPl.tracks.filterIndexed { i, _ -> !localMatched[i] }
                    val remoteOnlyTracks = remoteTracks.filterIndexed { i, _ -> !remoteUsed[i] }

                    val isIdentical = localOnlyTracks.isEmpty() && remoteOnlyTracks.isEmpty()
                    val state = if (isIdentical) YamSyncDiffState.IDENTICAL else YamSyncDiffState.MODIFIED

                    result.add(
                        YamSyncPlaylistDiff(
                            playlistId = localPl.id,
                            title = localPl.title,
                            state = state,
                            localPlaylist = localPl,
                            remotePlaylist = remotePl,
                            localOnlyTracks = localOnlyTracks,
                            remoteOnlyTracks = remoteOnlyTracks,
                            commonTracks = commonTracks,
                            resolution = if (isIdentical) YamSyncResolution.KEEP_LOCAL else YamSyncResolution.MERGE_ALL
                        )
                    )
                }
            }
        }

        return result.sortedWith(
            compareBy<YamSyncPlaylistDiff> {
                when (it.state) {
                    YamSyncDiffState.MODIFIED -> 0
                    YamSyncDiffState.NEW_REMOTE -> 1
                    YamSyncDiffState.NEW_LOCAL -> 2
                    YamSyncDiffState.IDENTICAL -> 3
                }
            }.thenBy { it.title.lowercase() }
        )
    }

    fun mergePlaylists(diffs: List<YamSyncPlaylistDiff>): List<YamSyncPlaylist> {
        val mergedList = mutableListOf<YamSyncPlaylist>()

        for (diff in diffs) {
            when (diff.resolution) {
                YamSyncResolution.KEEP_LOCAL -> {
                    diff.localPlaylist?.let { mergedList.add(it) }
                }
                YamSyncResolution.TAKE_REMOTE -> {
                    diff.remotePlaylist?.let { mergedList.add(it) }
                }
                YamSyncResolution.MERGE_ALL -> {
                    val local = diff.localPlaylist
                    val remote = diff.remotePlaylist

                    when {
                        local != null && remote != null -> {
                            val combinedTracks = mutableListOf<YamSyncTrack>()
                            val combinedIndex = TrackLookupIndex()

                            for (track in local.tracks) {
                                if (!combinedIndex.hasMatch(track)) {
                                    combinedTracks.add(track)
                                    combinedIndex.add(track)
                                }
                            }

                            for (remoteTrack in remote.tracks) {
                                val existingIndex = combinedIndex.findFirstMatchIndex(remoteTrack)
                                if (existingIndex >= 0) {
                                    val best = pickBestTrackRepresentation(combinedTracks[existingIndex], remoteTrack)
                                    combinedTracks[existingIndex] = best
                                    combinedIndex.replace(existingIndex, best)
                                } else {
                                    combinedTracks.add(remoteTrack)
                                    combinedIndex.add(remoteTrack)
                                }
                            }

                            mergedList.add(
                                local.copy(
                                    tracks = combinedTracks,
                                    updatedAt = currentTimeMillis()
                                )
                            )
                        }
                        local != null -> {
                            val distinct = deduplicateTracks(local.tracks)
                            mergedList.add(local.copy(tracks = distinct))
                        }
                        remote != null -> {
                            val distinct = deduplicateTracks(remote.tracks)
                            mergedList.add(remote.copy(tracks = distinct))
                        }
                    }
                }
            }
        }

        return mergedList
    }

    private fun deduplicateTracks(tracks: List<YamSyncTrack>): List<YamSyncTrack> {
        val distinct = mutableListOf<YamSyncTrack>()
        val index = TrackLookupIndex()
        for (t in tracks) {
            if (!index.hasMatch(t)) {
                distinct.add(t)
                index.add(t)
            }
        }
        return distinct
    }

    fun findMissingFiles(
        mergedPlaylists: List<YamSyncPlaylist>,
        localAvailableFiles: List<YamSyncTrack>,
        remoteAvailableFiles: List<YamSyncTrack>
    ): List<YamSyncTrack> = findMissingFilesIndexed(
        mergedPlaylists = mergedPlaylists,
        localIndex = TrackLookupIndex(localAvailableFiles),
        remoteIndex = TrackLookupIndex(remoteAvailableFiles)
    )

    internal fun findMissingFilesIndexed(
        mergedPlaylists: List<YamSyncPlaylist>,
        localIndex: TrackLookupIndex,
        remoteIndex: TrackLookupIndex
    ): List<YamSyncTrack> {
        val missingTracks = mutableListOf<YamSyncTrack>()
        val seenKeys = mutableSetOf<String>()

        for (pl in mergedPlaylists) {
            for (track in pl.tracks) {
                if (!localIndex.hasMatch(track) && seenKeys.add(track.matchKey)) {
                    // Файл отсутствует у нас. Скачать можно только то, что физически есть на удаленном устройстве!
                    val remoteTrack = remoteIndex.findFirstMatch(track)
                    if (remoteTrack != null) {
                        missingTracks.add(remoteTrack)
                    }
                }
            }
        }

        return missingTracks.sortedBy { it.title.lowercase() }
    }

    /**
     * Проверяет, относятся ли два объекта [YamSyncTrack] к одному и тому же аудиотреку.
     * Учитывает вариации названий файлов, слагов с дефисами (Keep-Shelly-In-Athens---Nobody),
     * различные дефисы и совпадения ключевых токенов.
     */
    fun areTracksMatching(a: YamSyncTrack, b: YamSyncTrack): Boolean {
        if (a.checksum.isNotBlank() && b.checksum.isNotBlank() && a.checksum.equals(b.checksum, ignoreCase = true)) {
            return true
        }
        if (a.matchKey.isNotBlank() && a.matchKey.equals(b.matchKey, ignoreCase = true)) {
            return true
        }

        val fnA = fileStemOf(a)
        val fnB = fileStemOf(b)
        if (fnA.isNotBlank() && fnA == fnB) {
            return canMatchByStem(a, b)
        }

        val tokensA = computeFullTokens(a, fnA)
        val tokensB = computeFullTokens(b, fnB)
        return matchesByTokens(
            a = a,
            b = b,
            fnA = fnA,
            fnB = fnB,
            tokensA = tokensA,
            tokensB = tokensB,
            getTitleTokensA = { normalizeTokens(a.title) },
            getTitleTokensB = { normalizeTokens(b.title) }
        )
    }

    private fun canMatchByStem(a: YamSyncTrack, b: YamSyncTrack): Boolean {
        if (a.fileName.equals(b.fileName, ignoreCase = true)) return true
        fun YamSyncTrack.hasTags() = title.isNotBlank() && artist.isNotBlank() &&
            !artist.equals("Unknown", true) && !artist.equals("Unknown Artist", true)
        return !a.hasTags() || !b.hasTags() ||
            (normalizeTitle(a.artist) == normalizeTitle(b.artist) && normalizeTitle(a.title) == normalizeTitle(b.title))
    }

    private fun fileStemOf(track: YamSyncTrack): String =
        track.fileName.substringBeforeLast('.').trim().lowercase()

    private fun computeFullTokens(track: YamSyncTrack, stem: String): Set<String> =
        normalizeTokens("${track.artist} ${track.title} $stem")

    private inline fun matchesByTokens(
        a: YamSyncTrack,
        b: YamSyncTrack,
        fnA: String,
        fnB: String,
        tokensA: Set<String>,
        tokensB: Set<String>,
        getTitleTokensA: () -> Set<String>,
        getTitleTokensB: () -> Set<String>
    ): Boolean {
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        if (tokensA == tokensB) return true

        var intersectionSize = 0
        val smaller = if (tokensA.size <= tokensB.size) tokensA else tokensB
        val larger = if (smaller === tokensA) tokensB else tokensA
        for (t in smaller) {
            if (t in larger) intersectionSize++
        }
        if (intersectionSize == 0) return false

        val unionSize = tokensA.size + tokensB.size - intersectionSize
        val jaccard = intersectionSize.toDouble() / unionSize.toDouble()

        if (jaccard >= 0.60) {
            if (a.durationMs > 0 && b.durationMs > 0) {
                return kotlin.math.abs(a.durationMs - b.durationMs) <= 5000
            }
            return true
        }

        // Одно является подмножеством другого (например, заголовок без указания исполнителя в тегах)
        val minTokens = smaller.size
        if (minTokens >= 2 && intersectionSize >= minTokens) {
            if (a.durationMs > 0 && b.durationMs > 0) {
                return kotlin.math.abs(a.durationMs - b.durationMs) <= 5000
            }
            val titleTokensA = getTitleTokensA()
            val titleTokensB = getTitleTokensB()
            if (titleTokensA.isNotEmpty() && titleTokensB.isNotEmpty()) {
                var titleInter = 0
                val tSmall = if (titleTokensA.size <= titleTokensB.size) titleTokensA else titleTokensB
                val tLarge = if (tSmall === titleTokensA) titleTokensB else titleTokensA
                for (t in tSmall) {
                    if (t in tLarge) titleInter++
                }
                if (titleInter >= tSmall.size) {
                    return true
                }
            }
            if (fnA.contains(fnB) || fnB.contains(fnA)) {
                return true
            }
        }

        return false
    }

    /**
     * Извлечь набор значимых слов для сопоставления.
     * Удаляет расширения файлов, шумные слова и знаки препинания.
     */
    fun normalizeTokens(text: String): Set<String> {
        val clean = text.lowercase()
            .replace(EXT_REGEX, "")
            .replace(PUNCT_REGEX, " ")

        val result = HashSet<String>()
        for (raw in clean.split(WS_REGEX)) {
            val token = raw.trim()
            if (token.length >= 2 && token !in STOP_WORDS) {
                result.add(token)
            }
        }
        return result
    }

    fun pickBestTrackRepresentation(local: YamSyncTrack, remote: YamSyncTrack): YamSyncTrack {
        val localScore = scoreTrackMetadata(local)
        val remoteScore = scoreTrackMetadata(remote)
        val winner = if (localScore >= remoteScore) local else remote
        val other = if (winner === local) remote else local
        val mergedFolder = winner.sourceFolder ?: other.sourceFolder
        val mergedLoudness = winner.loudnessDb ?: other.loudnessDb
        return if (mergedFolder != winner.sourceFolder || mergedLoudness != winner.loudnessDb) {
            winner.copy(sourceFolder = mergedFolder, loudnessDb = mergedLoudness)
        } else {
            winner
        }
    }

    private fun scoreTrackMetadata(track: YamSyncTrack): Int {
        var score = 0
        val artLower = track.artist.trim().lowercase()
        if (artLower.isNotBlank() && artLower != "unknown" && artLower != "unknown artist") score += 10
        val titleLower = track.title.trim().lowercase()
        if (titleLower.isNotBlank() && !titleLower.contains("---") && !titleLower.endsWith(".mp3") && !titleLower.endsWith(".m4a")) score += 10
        if (track.durationMs > 0) score += 5
        if (track.fileSize > 0) score += 2
        if (track.checksum.isNotBlank()) score += 3
        return score
    }

    internal fun normalizeTitle(title: String): String =
        title.trim().lowercase().replace(WS_REGEX, " ")
}
