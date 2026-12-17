package io.github.audiz.releases

import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.currentTimeMillis
import io.github.audiz.likes.LikedTracksStore
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.player.RecentPlaybackHistory
import io.github.audiz.readTextFile
import io.github.audiz.util.AppLogger
import io.github.audiz.wave.ArtistSimilarityStore
import io.github.audiz.wave.OurWaveRanker
import io.github.audiz.writeTextFileAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class YouTubeAvailabilityStatus {
    UNKNOWN,
    AVAILABLE,
    UNAVAILABLE,
}

internal class YouTubeAvailabilityMonitor(
    private val probe: suspend () -> Boolean,
    private val isEnabled: () -> Boolean = { true },
    private val nowMs: () -> Long = ::currentTimeMillis,
    private val availableTtlMs: Long = AVAILABLE_TTL_MS,
    private val unavailableCooldownMs: Long = UNAVAILABLE_COOLDOWN_MS,
) {
    private val mutex = Mutex()

    @kotlin.concurrent.Volatile
    var status: YouTubeAvailabilityStatus = YouTubeAvailabilityStatus.UNKNOWN
        private set

    @kotlin.concurrent.Volatile
    private var lastCheckedAtMs: Long = 0L

    suspend fun checkAvailability(force: Boolean = false): Boolean {
        if (!isEnabled()) return false
        return mutex.withLock {
            if (!isEnabled()) return@withLock false
            val now = nowMs()
            if (!force && lastCheckedAtMs > 0L) {
                val elapsed = (now - lastCheckedAtMs).coerceAtLeast(0L)
                if (status == YouTubeAvailabilityStatus.AVAILABLE && elapsed < availableTtlMs) {
                    return@withLock true
                }
                if (status == YouTubeAvailabilityStatus.UNAVAILABLE && elapsed < unavailableCooldownMs) {
                    return@withLock false
                }
            }
            val wasAvailable = status == YouTubeAvailabilityStatus.AVAILABLE
            var reachable = runProbe()
            // Защита от разового сетевого/прокси-лага при перепроверке уже работавшего YouTube.
            if (!reachable && wasAvailable) {
                AppLogger.w("YouTubeAvailability", "Повторная проверка доступности YouTube после разового сбоя")
                reachable = runProbe()
            }
            status = if (reachable) YouTubeAvailabilityStatus.AVAILABLE else YouTubeAvailabilityStatus.UNAVAILABLE
            lastCheckedAtMs = nowMs()
            if (!reachable) {
                AppLogger.w(
                    "YouTubeAvailability",
                    "YouTube помечен как недоступный на ${unavailableCooldownMs / 1000}с"
                )
            }
            reachable
        }
    }

    private suspend fun runProbe(): Boolean = try {
        probe()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        AppLogger.w("YouTubeAvailability", "Ошибка проверки доступности YouTube: ${t.message}")
        false
    }

    fun invalidate() {
        status = YouTubeAvailabilityStatus.UNKNOWN
        lastCheckedAtMs = 0L
    }

    fun markAvailable() {
        status = YouTubeAvailabilityStatus.AVAILABLE
        lastCheckedAtMs = nowMs()
    }

    fun canReprobeNow(): Boolean {
        if (!isEnabled()) return false
        if (status != YouTubeAvailabilityStatus.UNAVAILABLE || lastCheckedAtMs <= 0L) return true
        return (nowMs() - lastCheckedAtMs).coerceAtLeast(0L) >= unavailableCooldownMs
    }

    companion object {
        const val AVAILABLE_TTL_MS = 5 * 60_000L
        const val UNAVAILABLE_COOLDOWN_MS = 60_000L
    }
}

internal fun mergeNewReleases(
    yandexReleases: List<NewReleaseAlbum>,
    youtubeReleases: List<NewReleaseAlbum>,
): List<NewReleaseAlbum> {
    if (youtubeReleases.isEmpty()) return yandexReleases
    if (yandexReleases.isEmpty()) return youtubeReleases

    val seenKeys = HashSet<String>(yandexReleases.size + youtubeReleases.size)
    fun releaseKey(album: NewReleaseAlbum): String {
        val artist = normalizeTrackTastePart(album.artists.firstOrNull().orEmpty())
        val title = normalizeTrackTastePart(album.title)
        return "$artist|$title"
    }

    val dedupYt = youtubeReleases.filter { seenKeys.add(releaseKey(it)) }
    val dedupYa = yandexReleases.filter { seenKeys.add(releaseKey(it)) }

    val merged = ArrayList<NewReleaseAlbum>(dedupYt.size + dedupYa.size)
    var ytIdx = 0
    var yaIdx = 0
    while (ytIdx < dedupYt.size || yaIdx < dedupYa.size) {
        if (ytIdx < dedupYt.size) merged.add(dedupYt[ytIdx++])
        if (yaIdx < dedupYa.size) merged.add(dedupYa[yaIdx++])
    }
    return merged
}

@Serializable
private data class YouTubeReleasesCacheSnapshot(
    val version: Int = 1,
    val fetchedAtMs: Long = 0L,
    val artistBrowseIds: Map<String, String> = emptyMap(),
    val releases: List<NewReleaseAlbum> = emptyList(),
)

internal class YouTubeNewReleasesCoordinator(
    private val repository: MusicRepository,
    private val availability: YouTubeAvailabilityMonitor,
    private val likedTracksStore: LikedTracksStore,
    private val recentPlaybackHistory: RecentPlaybackHistory,
    private val artistSimilarityStore: ArtistSimilarityStore,
    private val isArtistHidden: (String) -> Boolean,
    private val getMusicStoragePath: () -> String,
    private val readStorage: (String) -> String? = ::readTextFile,
    private val writeStorage: (String, String) -> Boolean = ::writeTextFileAtomic,
    private val nowMs: () -> Long = ::currentTimeMillis,
) {
    private val loadMutex = Mutex()

    suspend fun loadPersonalizedReleases(force: Boolean = false): List<NewReleaseAlbum> = loadMutex.withLock {
        val reachable = availability.checkAvailability(force = force)
        if (!reachable) {
            AppLogger.d(TAG, "YouTube недоступен — скрываем YouTube-релизы на главной")
            return@withLock emptyList()
        }

        val now = nowMs()
        val cached = readCache()
        if (!force &&
            cached != null &&
            cached.version >= CACHE_VERSION &&
            cached.releases.isNotEmpty() &&
            (now - cached.fetchedAtMs) in 0L..CACHE_TTL_MS
        ) {
            return@withLock cached.releases.filterNot { release ->
                release.artists.any(isArtistHidden)
            }
        }

        likedTracksStore.awaitLoaded()
        recentPlaybackHistory.awaitLoaded()
        artistSimilarityStore.awaitLoaded()

        val likes = likedTracksStore.allEntriesSortedNewestFirst()
        val implicit = recentPlaybackHistory.artistImplicitScores(currentNowMs = now)
        val profile = OurWaveRanker.buildTasteProfile(likes, implicit, now)

        val displayNameByNorm = HashMap<String, String>()
        for (entry in likes) {
            val raw = entry.artist.substringBefore(",").trim()
            val norm = normalizeTrackTastePart(raw)
            if (norm.isNotEmpty() && norm !in displayNameByNorm) displayNameByNorm[norm] = raw
        }
        for (hist in recentPlaybackHistory.toUniqueTracksNewestFirst()) {
            val raw = hist.artists.firstOrNull()?.name?.trim().orEmpty()
            val norm = normalizeTrackTastePart(raw)
            if (norm.isNotEmpty() && norm !in displayNameByNorm) displayNameByNorm[norm] = raw
        }

        val rankedCoreArtists = profile.artistWeights.entries
            .filter { (norm, weight) -> weight > 0f && norm in displayNameByNorm }
            .sortedByDescending { it.value }
            .mapNotNull { (norm, weight) ->
                val name = displayNameByNorm[norm] ?: return@mapNotNull null
                if (isArtistHidden(name)) null else Triple(norm, name, weight)
            }
            .take(MAX_CORE_ARTISTS)

        if (rankedCoreArtists.isEmpty()) {
            return@withLock cached?.releases.orEmpty()
        }

        val browseIdsByNorm = HashMap<String, String>(cached?.artistBrowseIds.orEmpty())
        val requestGate = Semaphore(MAX_CONCURRENT_REQUESTS)
        val currentYear = approximateCurrentYear(now)
        val minYear = (currentYear - 1).coerceAtLeast(2024)

        val resolvedIds = withContext(DispatcherIO) {
            coroutineScope {
                var unresolvedBudget = MAX_NEW_RESOLVES_PER_REFRESH
                rankedCoreArtists.map { (norm, name, weight) ->
                    val existingId = browseIdsByNorm[norm]
                    val shouldResolve = existingId == null && unresolvedBudget > 0
                    if (shouldResolve) unresolvedBudget--
                    async {
                        val id = existingId ?: if (shouldResolve) {
                            requestGate.withPermit {
                                try {
                                    repository.resolveYouTubeArtistBrowseId(name)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Throwable) {
                                    null
                                }
                            }
                        } else null
                        if (id != null) Triple(norm, name, id to weight) else null
                    }
                }.awaitAll().filterNotNull()
            }
        }

        for ((norm, _, idAndWeight) in resolvedIds) {
            browseIdsByNorm[norm] = idAndWeight.first
        }

        val scoredReleases = ArrayList<Pair<Float, NewReleaseAlbum>>()
        val similarToProbe = LinkedHashMap<String, Pair<String, Float>>()

        val coreResults = withContext(DispatcherIO) {
            coroutineScope {
                resolvedIds.map { (_, name, idAndWeight) ->
                    val (browseId, weight) = idAndWeight
                    async {
                        requestGate.withPermit {
                            try {
                                weight to repository.getYouTubeArtistReleases(browseId, name, minYear)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }

        val coreNormSet = rankedCoreArtists.mapTo(HashSet()) { it.first }
        for ((weight, result) in coreResults) {
            if (result.similarArtists.isNotEmpty()) {
                artistSimilarityStore.recordRadioBatch(
                    seedArtist = result.artistName,
                    candidateArtists = result.similarArtists.map { it.first },
                )
            }
            for (rel in result.releases) {
                val recencyBoost = if ((rel.year ?: 0) >= currentYear) 4.0f else 1.0f
                val typeBoost = if (rel.type == "album") 0.6f else 0.2f
                scoredReleases.add((weight + recencyBoost + typeBoost) to rel)
            }
            for ((simName, simId) in result.similarArtists.take(2)) {
                val simNorm = normalizeTrackTastePart(simName)
                if (simNorm.isEmpty() || simNorm in coreNormSet || isArtistHidden(simName)) continue
                browseIdsByNorm[simNorm] = simId
                if (simNorm !in similarToProbe && similarToProbe.size < MAX_SIMILAR_ARTISTS) {
                    similarToProbe[simNorm] = simName to (weight * 0.45f)
                }
            }
        }

        if (similarToProbe.isNotEmpty()) {
            val simResults = withContext(DispatcherIO) {
                coroutineScope {
                    similarToProbe.entries.map { (simNorm, nameAndWeight) ->
                        val simId = browseIdsByNorm[simNorm] ?: return@map null
                        val (simName, simWeight) = nameAndWeight
                        async {
                            requestGate.withPermit {
                                try {
                                    simWeight to repository.getYouTubeArtistReleases(simId, simName, minYear)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Throwable) {
                                    null
                                }
                            }
                        }
                    }.filterNotNull().awaitAll().filterNotNull()
                }
            }
            for ((simWeight, result) in simResults) {
                for (rel in result.releases.take(2)) {
                    val recencyBoost = if ((rel.year ?: 0) >= currentYear) 3.0f else 0.5f
                    scoredReleases.add((simWeight + recencyBoost) to rel)
                }
            }
        }

        val seenBrowseIds = HashSet<String>()
        val seenArtistTitles = HashSet<String>()
        val countPerArtist = HashMap<String, Int>()
        val finalReleases = ArrayList<NewReleaseAlbum>(MAX_STORED_RELEASES)
        val sorted = scoredReleases
            .sortedWith(compareByDescending<Pair<Float, NewReleaseAlbum>> { it.second.year ?: 0 }.thenByDescending { it.first })
            .map { it.second }
        for (rel in sorted) {
            if (finalReleases.size >= MAX_STORED_RELEASES) break
            if (rel.artists.any(isArtistHidden)) continue
            val browseKey = rel.externalBrowseId ?: rel.id.toString()
            if (!seenBrowseIds.add(browseKey)) continue
            val primaryArtist = normalizeTrackTastePart(rel.artists.firstOrNull().orEmpty())
            val titleKey = normalizeTrackTastePart(rel.title)
            if (titleKey.isNotEmpty() && !seenArtistTitles.add("$primaryArtist::$titleKey")) continue
            if (primaryArtist.isNotEmpty()) {
                val prevCount = countPerArtist[primaryArtist] ?: 0
                if (prevCount >= MAX_RELEASES_PER_ARTIST) continue
                countPerArtist[primaryArtist] = prevCount + 1
            }
            finalReleases.add(rel)
        }

        if (finalReleases.isNotEmpty() || browseIdsByNorm.isNotEmpty()) {
            writeCache(
                YouTubeReleasesCacheSnapshot(
                    version = CACHE_VERSION,
                    fetchedAtMs = now,
                    artistBrowseIds = browseIdsByNorm,
                    releases = finalReleases,
                )
            )
        }
        AppLogger.d(TAG, "Загружено персональных релизов YouTube: ${finalReleases.size} (артистов: ${coreResults.size}+${similarToProbe.size})")
        finalReleases
    }

    private suspend fun readCache(): YouTubeReleasesCacheSnapshot? {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return null
        val path = cachePath(basePath)
        return withContext(DispatcherIO) {
            try {
                readStorage(path)?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                    compactJson.decodeFromString(YouTubeReleasesCacheSnapshot.serializer(), raw)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
    }

    private suspend fun writeCache(snapshot: YouTubeReleasesCacheSnapshot) {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return
        val path = cachePath(basePath)
        withContext(DispatcherIO) {
            try {
                val encoded = compactJson.encodeToString(YouTubeReleasesCacheSnapshot.serializer(), snapshot)
                writeStorage(path, encoded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Не удалось сохранить кэш релизов YouTube: ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "YouTubeNewReleases"
        private const val CACHE_FILE = "yt_new_releases.json"
        private const val CACHE_VERSION = 3
        private const val CACHE_TTL_MS = 12 * 60 * 60_000L
        private const val MAX_CORE_ARTISTS = 12
        private const val MAX_SIMILAR_ARTISTS = 5
        private const val MAX_NEW_RESOLVES_PER_REFRESH = 6
        private const val MAX_CONCURRENT_REQUESTS = 3
        private const val MAX_STORED_RELEASES = 24
        private const val MAX_RELEASES_PER_ARTIST = 2

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        fun cachePath(basePath: String): String {
            val trimmed = basePath.trimEnd('/', '\\')
            return "$trimmed/playlists_cache/$CACHE_FILE"
        }

        internal fun approximateCurrentYear(nowMs: Long): Int {
            val daysSince1970 = (nowMs / 86_400_000L).toInt()
            return 1970 + (daysSince1970 * 400 / 146_097)
        }
    }
}
