package io.github.audiz.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import io.github.audiz.*
import io.github.audiz.models.*
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import io.github.audiz.util.AppLogger
import kotlin.concurrent.Volatile

sealed interface YamSyncConnectionState {
    data object Disconnected : YamSyncConnectionState
    data class Hosting(val pairInfo: YamSyncPairInfo, val qrMatrix: Array<BooleanArray>) : YamSyncConnectionState
    data class Connecting(val message: String) : YamSyncConnectionState
    data class Connected(val peer: YamSyncDevice, val pairInfo: YamSyncPairInfo) : YamSyncConnectionState
    data class Syncing(val message: String, val progress: Float) : YamSyncConnectionState
}

/** Трек на экране плейлиста: [isLocal] — файл уже есть здесь, [isDownloadable] — файл есть на другом устройстве. */
data class YamSyncPlaylistTrackEntry(
    val track: YamSyncTrack,
    val isLocal: Boolean,
    val isDownloadable: Boolean
)

/** Состояние синхронизации одного плейлиста: в очереди или скачано [done] из [total]. */
data class YamSyncPlaylistProgress(
    val isQueued: Boolean = false,
    val done: Int = 0,
    val total: Int = 0
)

class YamSyncManager(
    private val scope: CoroutineScope,
    private val getMusicStoragePath: () -> String,
    private val onPlaylistsUpdated: () -> Unit
) {
    internal var trackLoudnessStore: io.github.audiz.player.TrackLoudnessStore? = null
    internal var artistSimilarityStore: io.github.audiz.wave.ArtistSimilarityStore? = null
    internal var trackPlayStatsStore: io.github.audiz.player.TrackPlayStatsStore? = null
    private var currentConnection by mutableStateOf<YamSyncConnectionState>(YamSyncConnectionState.Disconnected)
    var connectionState: YamSyncConnectionState
        get() = currentConnection
        private set(value) {
            profileExchangeFor = null
            waveProfileSyncMessage = null
            currentConnection = value
        }

    var statusMessage by mutableStateOf<String?>(null)
    var errorMessage by mutableStateOf<String?>(null)
    var isDownloadingFiles by mutableStateOf(false)
        private set
    var isSyncingWaveProfile by mutableStateOf(false)
        private set
    var waveProfileSyncMessage by mutableStateOf<String?>(null)
        private set

    // Permission belongs to this connection only. Pairing for file transfer is independent.
    private var profileExchangeFor by mutableStateOf<YamSyncConnectionState.Connected?>(null)
    val waveProfileExchangeAllowed get() = profileExchangeFor === connectionState

    fun allowWaveProfileExchange(allow: Boolean) {
        profileExchangeFor = if (allow) connectionState as? YamSyncConnectionState.Connected else null
        waveProfileSyncMessage = null
    }

    val playlistDiffs = mutableStateListOf<YamSyncPlaylistDiff>()
    val missingFiles = mutableStateListOf<YamSyncTrack>()
    val selectedFiles = mutableStateSetOf<String>()
    val fileTransfers = mutableStateMapOf<String, YamSyncTransferProgress>()
    val knownDevices = mutableStateListOf<YamSyncKnownDevice>()

    /** Прогресс синхронизации отдельных плейлистов (ключ — playlistId). Отсутствие ключа — плейлист не в работе. */
    val playlistSyncProgress = mutableStateMapOf<String, YamSyncPlaylistProgress>()
    /** Сколько треков придётся скачать при синхронизации плейлиста (ключ — playlistId). */
    val playlistMissingCounts = mutableStateMapOf<String, Int>()

    /** Треки, ожидающие скачивания с экрана плейлиста (ключ — matchKey). */
    val queuedTrackKeys = mutableStateSetOf<String>()
    /** Увеличивается при каждом пересчёте различий — сигнал экрану плейлиста обновить список. */
    var diffVersion by mutableStateOf(0)
        private set

    /** Запрос в очередь: весь плейлист ([tracks] == null) или только выбранные треки. */
    private class PlaylistSyncRequest(val playlistId: String, val tracks: List<YamSyncTrack>?)

    private val playlistSyncQueue = Channel<PlaylistSyncRequest>(Channel.UNLIMITED)
    private var playlistSyncWorker: Job? = null
    private var activePlaylistSyncId: String? = null
    private var activePlaylistSyncJob: Job? = null

    // 🔒 Сохраненные решения пользователя по слиянию плейлистов (защита от сброса при фоновом автообновлении)
    private val userResolutions = mutableMapOf<String, YamSyncResolution>()
    private val userExplicitlyUnselectedFiles = mutableSetOf<String>()

    private var activeServer: YamSyncServer? = null
    private val client = YamSyncClient()
    private var activePairInfo: YamSyncPairInfo? = null
    @Volatile private var localManifestCache: YamSyncManifest? = null
    // The last diff shown by the UI and the last filesystem scan can differ.
    private class LocalScan(
        val path: String,
        val manifest: YamSyncManifest,
        val files: Map<String, String>,
    )
    @Volatile private var scan: LocalScan? = null
    private val scanLock = Any()
    @Volatile private var remoteManifestCache: YamSyncManifest? = null
    private var pollingJob: Job? = null
    private var isHostingMode = false
    private var hostPairInfo: YamSyncPairInfo? = null
    private var hostQrMatrix: Array<BooleanArray>? = null
    private var consecutivePollFailures = 0

    private val syncJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    init {
        loadKnownDevices()
    }

    private fun loadKnownDevices() {
        try {
            val jsonStr = loadAppConfig(AppConfigKeys.YAMSYNC_KNOWN_DEVICES)
            if (!jsonStr.isNullOrBlank()) {
                val list = syncJson.decodeFromString(
                    ListSerializer(YamSyncKnownDevice.serializer()),
                    jsonStr
                )
                knownDevices.clear()
                knownDevices.addAll(list.sortedByDescending { it.lastSeenMs })
            }
        } catch (e: Exception) {
            AppLogger.e("YamSyncManager", "YamSync: Ошибка загрузки известных устройств: ${e.message}", e)
        }
    }

    private fun persistKnownDevices() {
        try {
            val jsonStr = syncJson.encodeToString(
                ListSerializer(YamSyncKnownDevice.serializer()),
                knownDevices.toList()
            )
            saveAppConfig(AppConfigKeys.YAMSYNC_KNOWN_DEVICES, jsonStr)
        } catch (e: Exception) {
            AppLogger.e("YamSyncManager", "YamSync: Ошибка сохранения известных устройств: ${e.message}", e)
        }
    }

    fun saveKnownDevice(pairInfo: YamSyncPairInfo) {
        val existingIdx = knownDevices.indexOfFirst {
            it.name.equals(pairInfo.name, ignoreCase = true) || (it.ip == pairInfo.ip && it.port == pairInfo.port)
        }
        val item = YamSyncKnownDevice(
            name = pairInfo.name,
            ip = pairInfo.ip,
            port = pairInfo.port,
            token = pairInfo.token,
            platform = pairInfo.platform,
            lastSeenMs = currentTimeMillis()
        )
        if (existingIdx >= 0) {
            knownDevices[existingIdx] = item
        } else {
            knownDevices.add(0, item)
        }
        persistKnownDevices()
    }

    fun removeKnownDevice(device: YamSyncKnownDevice) {
        knownDevices.removeAll { it.name == device.name && it.ip == device.ip }
        persistKnownDevices()
    }

    fun connectToKnownDevice(device: YamSyncKnownDevice) {
        connectToPairInfo(device.toPairInfo())
    }

    fun getOrCreateDeviceSyncToken(): String {
        val saved = loadAppConfig(AppConfigKeys.YAMSYNC_DEVICE_TOKEN)
        if (!saved.isNullOrBlank()) return saved
        val newToken = generateRandomSessionToken()
        saveAppConfig(AppConfigKeys.YAMSYNC_DEVICE_TOKEN, newToken)
        return newToken
    }

    private fun handleRemotePeerDisconnected(reason: String) {
        stopBackgroundSyncPolling()
        activePairInfo = null
        remoteManifestCache = null
        userResolutions.clear()
        userExplicitlyUnselectedFiles.clear()
        playlistDiffs.clear()
        missingFiles.clear()
        selectedFiles.clear()
        fileTransfers.clear()

        val hostInfo = hostPairInfo
        val hostQr = hostQrMatrix
        if (isHostingMode && activeServer != null && hostInfo != null && hostQr != null) {
            connectionState = YamSyncConnectionState.Hosting(hostInfo, hostQr)
            statusMessage = "$reason. Ожидание подключения партнёра..."
            AppLogger.d("YamSyncManager", "YamSync: Сервер вернулся в режим ожидания (Hosting): $reason")
        } else {
            stopHosting()
            connectionState = YamSyncConnectionState.Disconnected
            statusMessage = reason
            AppLogger.d("YamSyncManager", "YamSync: Соединение разорвано: $reason")
        }
    }

    private fun startBackgroundSyncPolling() {
        pollingJob?.cancel()
        consecutivePollFailures = 0
        pollingJob = scope.launch(Dispatchers.Main) {
            while (isActive && isConnected) {
                delay(12000)
                if (!isConnected) break
                if (!isDownloadingFiles) {
                    refreshManifestAndDiffSilently()
                }
            }
        }
    }

    private fun stopBackgroundSyncPolling() {
        pollingJob?.cancel()
        pollingJob = null
        consecutivePollFailures = 0
    }

    private fun hasManifestChanged(old: YamSyncManifest?, fresh: YamSyncManifest): Boolean {
        if (old == null) return true
        // Игнорируем generatedAt и device.id, иначе каждый ответ сервера считается новым манифестом
        return old.playlists.size != fresh.playlists.size ||
            old.availableFiles.size != fresh.availableFiles.size ||
            old.playlists != fresh.playlists ||
            old.availableFiles != fresh.availableFiles
    }

    internal fun getOrBuildLocalManifest(): YamSyncManifest = io.github.audiz.synchronized(scanLock) {
        val path = getMusicStoragePath()
        val cached = scan?.takeIf { it.path == path }?.manifest
        if (cached != null && currentTimeMillis() - cached.generatedAt in 0 until LOCAL_MANIFEST_TTL_MS) {
            cached
        } else {
            scanLibrary(path)
        }
    }

    private fun needsDiff(local: YamSyncManifest, remote: YamSyncManifest): Boolean =
        hasManifestChanged(localManifestCache, local) || hasManifestChanged(remoteManifestCache, remote)

    private fun refreshManifestAndDiffSilently() {
        val pair = activePairInfo ?: return
        scope.launch(DispatcherIO) {
            val localMan = getOrBuildLocalManifest()
            if (pair.port <= 0) {
                val cached = remoteManifestCache
                if (cached != null) {
                    applyDiffsAsync(localMan, cached)
                }
                return@launch
            }
            val remoteRes = client.exchangeManifests(pair.ip, pair.port, pair.token, localMan)
            remoteRes.fold(
                onSuccess = { remoteMan ->
                    consecutivePollFailures = 0
                    if (needsDiff(localMan, remoteMan)) {
                        remoteManifestCache = remoteMan
                        applyDiffsAsync(localMan, remoteMan)
                    }
                },
                onFailure = {
                    val getRes = client.fetchManifest(pair.ip, pair.port, pair.token)
                    getRes.fold(
                        onSuccess = { remoteMan ->
                            consecutivePollFailures = 0
                            if (needsDiff(localMan, remoteMan)) {
                                remoteManifestCache = remoteMan
                                applyDiffsAsync(localMan, remoteMan)
                            }
                        },
                        onFailure = { err ->
                            consecutivePollFailures++
                            AppLogger.w("YamSyncManager", "YamSync: Сбой фонового опроса ($consecutivePollFailures/2): ${err.message}")
                            if (consecutivePollFailures >= 2) {
                                withContext(Dispatchers.Main) {
                                    handleRemotePeerDisconnected("Связь с устройством потеряна")
                                }
                            }
                        }
                    )
                }
            )
        }
    }

    fun invalidateLocalManifestAndRefresh() {
        localManifestCache = null
        scan = null
        if (isConnected) {
            refreshManifestAndDiff()
        }
    }

    val isConnected: Boolean
        get() = connectionState is YamSyncConnectionState.Connected || connectionState is YamSyncConnectionState.Syncing

    val connectedDevice: YamSyncDevice?
        get() = (connectionState as? YamSyncConnectionState.Connected)?.peer

    private fun parseArtistAndTitleFromFileName(fileName: String): Pair<String, String> {
        val rawName = fileName.substringBeforeLast('.')
        val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_")
        for (delim in delimiters) {
            if (rawName.contains(delim)) {
                val parts = rawName.split(delim, limit = 2)
                val artist = parts[0].trim()
                val title = parts[1].trim()
                if (artist.isNotBlank() && title.isNotBlank()) {
                    return artist to title
                }
            }
        }

        val slugDelimiters = listOf("---", "--")
        for (delim in slugDelimiters) {
            if (rawName.contains(delim)) {
                val parts = rawName.split(delim, limit = 2)
                val artist = parts[0].replace('-', ' ').replace('_', ' ').trim()
                val title = parts[1].replace('-', ' ').replace('_', ' ').trim()
                if (artist.isNotBlank() && title.isNotBlank()) {
                    return artist to title
                }
            }
        }

        if (rawName.count { it == '-' } == 1) {
            val parts = rawName.split('-', limit = 2)
            val artist = parts[0].trim()
            val title = parts[1].trim()
            if (artist.length >= 2 && title.length >= 2) {
                return artist to title
            }
        }

        val cleanTitle = if (rawName.contains('-') && !rawName.contains(' ')) {
            rawName.replace('-', ' ').trim()
        } else {
            rawName.trim()
        }

        return "Unknown Artist" to cleanTitle.ifBlank { "Track" }
    }

    fun buildLocalManifest(): YamSyncManifest = io.github.audiz.synchronized(scanLock) {
        scanLibrary(getMusicStoragePath())
    }

    private fun scanLibrary(basePath: String): YamSyncManifest {
        val localPls = loadLocalPlaylists(basePath)
        val downloadedTracks = scanDownloadedTracks(basePath)

        val localDevice = YamSyncDevice(
            id = "device_${currentTimeMillis()}",
            name = getDeviceName(),
            platform = getPlatform().name,
            ip = getLocalIpAddress(),
            port = activeServer?.port ?: 43594,
        )

        val availableFiles = mutableListOf<YamSyncTrack>()
        val seenAvailablePaths = mutableSetOf<String>()
        val seenAvailableFileNames = mutableSetOf<String>()
        val availableByFileNameLower = HashMap<String, YamSyncTrack>()
        val newPathsByMatchKey = HashMap<String, String>()

        fun registerPath(key: String?, targetPath: String) {
            if (key.isNullOrBlank()) return
            newPathsByMatchKey[key.trim().lowercase()] = targetPath
        }

        fun registerTrackPath(track: YamSyncTrack, targetPath: String) {
            val fn = track.fileName
            registerPath(fn, targetPath)
            registerPath(sanitizeKeepSpaces(fn), targetPath)
            registerPath(track.checksum, targetPath)
            registerPath(track.matchKey, targetPath)
        }

        fun addTrackIfNew(cleanPath: String, track: FullTrackInfo) {
            val fn = cleanPath.substringAfterLast('/').substringAfterLast('\\')
            if (fn.isBlank()) return
            val fnLower = fn.lowercase()
            val pathLower = cleanPath.lowercase()
            if (pathLower in seenAvailablePaths || fnLower in seenAvailableFileNames) return

            val artistName = track.artists.firstOrNull()?.name?.trim()?.ifBlank { "Unknown Artist" } ?: "Unknown Artist"
            val titleName = track.title.trim().ifBlank { fn.substringBeforeLast('.') }
            val syncTrack = YamSyncTrack(
                fileName = fn,
                artist = artistName,
                title = titleName,
                album = track.albums.firstOrNull()?.title ?: "",
                durationMs = track.durationMs,
                fileSize = getFileSize(cleanPath),
                checksum = "${artistName.lowercase()}_${titleName.lowercase()}",
                sourceFolder = detectSourceFolder(cleanPath),
                loudnessDb = trackLoudnessStore?.findLoudnessDb(cleanPath),
            )
            availableFiles.add(syncTrack)
            seenAvailablePaths.add(pathLower)
            seenAvailableFileNames.add(fnLower)
            availableByFileNameLower[fnLower] = syncTrack
            availableByFileNameLower[sanitizeKeepSpaces(fn).lowercase()] = syncTrack
            registerTrackPath(syncTrack, cleanPath)
        }

        for (track in downloadedTracks) {
            val cleanPath = track.realId?.ifBlank { track.id.removePrefix("local:") } ?: track.id.removePrefix("local:")
            addTrackIfNew(cleanPath, track)
        }

        val allPlaylistPaths = localPls.flatMap { it.trackPaths }.distinct()
        val playlistTracksInfo = getTracksFromLocalPaths(allPlaylistPaths)
        for (track in playlistTracksInfo) {
            val cleanPath = track.realId?.ifBlank { track.id.removePrefix("local:") } ?: track.id.removePrefix("local:")
            addTrackIfNew(cleanPath, track)
        }

        // Для путей из плейлистов, которые не вернулись в getTracksFromLocalPaths, но реально есть на диске
        for (pl in localPls) {
            for (path in pl.trackPaths) {
                val clean = path.removePrefix("local:").removePrefix("file://").removePrefix("file:")
                val fn = clean.substringAfterLast('/').substringAfterLast('\\')
                if (fn.isBlank()) continue
                val fnLower = fn.lowercase()
                val cleanFnLower = sanitizeKeepSpaces(fn).lowercase()
                if (fnLower in seenAvailableFileNames || cleanFnLower in availableByFileNameLower) continue

                val existing = when {
                    localFileExists(clean) -> clean
                    localFileExists(path) -> path
                    else -> resolveLocalPath(clean).takeIf { localFileExists(it) }
                }
                if (existing != null) {
                    val (artist, title) = parseArtistAndTitleFromFileName(fn)
                    val syncTrack = YamSyncTrack(
                        fileName = fn,
                        artist = artist,
                        title = title,
                        durationMs = 0L,
                        fileSize = getFileSize(existing),
                        checksum = "${artist.lowercase()}_${title.lowercase()}",
                        sourceFolder = detectSourceFolder(existing),
                        loudnessDb = trackLoudnessStore?.findLoudnessDb(existing),
                    )
                    availableFiles.add(syncTrack)
                    seenAvailablePaths.add(existing.lowercase())
                    seenAvailableFileNames.add(fnLower)
                    availableByFileNameLower[fnLower] = syncTrack
                    availableByFileNameLower[cleanFnLower] = syncTrack
                    registerTrackPath(syncTrack, existing)
                }
            }
        }

        val availableIndex by lazy(LazyThreadSafetyMode.NONE) {
            YamSyncDiffEngine.TrackLookupIndex(availableFiles)
        }

        val syncPlaylists = localPls.map { pl ->
            val plTracks = pl.trackPaths.mapNotNull { path ->
                val fileName = path.substringAfterLast('/').substringAfterLast('\\')
                val cleanFileName = sanitizeKeepSpaces(fileName)
                availableByFileNameLower[fileName.lowercase()]
                    ?: availableByFileNameLower[cleanFileName.lowercase()]
                    ?: availableIndex.findFirstMatch(YamSyncTrack(fileName = fileName, artist = "", title = ""))
                    ?: run {
                        val (artist, title) = parseArtistAndTitleFromFileName(fileName)
                        YamSyncTrack(
                            fileName = fileName,
                            artist = artist,
                            title = title,
                            durationMs = 0L,
                            fileSize = 0L,
                            checksum = "${artist.lowercase()}_${title.lowercase()}"
                        )
                    }
            }.distinctBy { it.matchKey }

            YamSyncPlaylist(
                id = pl.id,
                title = pl.title,
                description = pl.description,
                createdAt = pl.createdAt,
                updatedAt = pl.updatedAt,
                tracks = plTracks
            )
        }

        val now = currentTimeMillis()
        val manifest = YamSyncManifest(
            device = localDevice,
            playlists = syncPlaylists,
            availableFiles = availableFiles,
            generatedAt = now
        )
        scan = LocalScan(basePath, manifest, newPathsByMatchKey)
        return manifest
    }

    private class DiffSnapshot(
        val localMan: YamSyncManifest,
        val remoteMan: YamSyncManifest,
        val resolvedDiffs: List<YamSyncPlaylistDiff>,
        val missingFiles: List<YamSyncTrack>,
        val playlistMissingCounts: Map<String, Int>
    )

    private fun handleRemoteManifest(remoteMan: YamSyncManifest) {
        scope.launch(DispatcherIO) {
            val localMan = getOrBuildLocalManifest()
            if (!needsDiff(localMan, remoteMan)) return@launch
            remoteManifestCache = remoteMan
            applyDiffsAsync(localMan, remoteMan)
        }
    }

    private suspend fun applyDiffsAsync(localMan: YamSyncManifest, remoteMan: YamSyncManifest) {
        val (savedResolutions, existingById, existingByTitle) = withContext(Dispatchers.Main) {
            val byId = HashMap<String, YamSyncResolution>(playlistDiffs.size)
            val byTitle = HashMap<String, YamSyncResolution>(playlistDiffs.size)
            for (d in playlistDiffs) {
                byId[d.playlistId] = d.resolution
                byTitle[YamSyncDiffEngine.normalizeTitle(d.title)] = d.resolution
            }
            Triple(HashMap(userResolutions), byId, byTitle)
        }

        val snapshot = withContext(Dispatchers.Default) {
            computeDiffSnapshot(localMan, remoteMan, savedResolutions, existingById, existingByTitle)
        }

        withContext(Dispatchers.Main) {
            commitDiffSnapshot(snapshot)
        }
    }

    internal fun applyDiffs(localMan: YamSyncManifest, remoteMan: YamSyncManifest) {
        val byId = HashMap<String, YamSyncResolution>(playlistDiffs.size)
        val byTitle = HashMap<String, YamSyncResolution>(playlistDiffs.size)
        for (d in playlistDiffs) {
            byId[d.playlistId] = d.resolution
            byTitle[YamSyncDiffEngine.normalizeTitle(d.title)] = d.resolution
        }
        val snapshot = computeDiffSnapshot(localMan, remoteMan, userResolutions, byId, byTitle)
        commitDiffSnapshot(snapshot)
    }

    private fun computeDiffSnapshot(
        localMan: YamSyncManifest,
        remoteMan: YamSyncManifest,
        savedResolutions: Map<String, YamSyncResolution>,
        existingById: Map<String, YamSyncResolution>,
        existingByTitle: Map<String, YamSyncResolution>
    ): DiffSnapshot {
        val rawDiffs = YamSyncDiffEngine.calculateDiff(localMan, remoteMan)

        val resolvedDiffs = rawDiffs.map { diff ->
            val normTitle = YamSyncDiffEngine.normalizeTitle(diff.title)
            val savedRes = savedResolutions[diff.playlistId]
                ?: savedResolutions[normTitle]
                ?: existingById[diff.playlistId]
                ?: existingByTitle[normTitle]

            if (savedRes != null) diff.copy(resolution = savedRes) else diff
        }

        val localIndex = YamSyncDiffEngine.TrackLookupIndex(localMan.availableFiles)
        val remoteIndex = YamSyncDiffEngine.TrackLookupIndex(remoteMan.availableFiles)
        val merged = YamSyncDiffEngine.mergePlaylists(resolvedDiffs)
        val missing = YamSyncDiffEngine.findMissingFilesIndexed(merged, localIndex, remoteIndex)

        val counts = resolvedDiffs.associate { diff ->
            val single = YamSyncDiffEngine.mergePlaylists(listOf(diff.copy(resolution = effectiveResolution(diff))))
            diff.playlistId to YamSyncDiffEngine.findMissingFilesIndexed(single, localIndex, remoteIndex).size
        }

        return DiffSnapshot(
            localMan = localMan,
            remoteMan = remoteMan,
            resolvedDiffs = resolvedDiffs,
            missingFiles = missing,
            playlistMissingCounts = counts
        )
    }

    private fun commitDiffSnapshot(snapshot: DiffSnapshot) {
        localManifestCache = snapshot.localMan
        remoteManifestCache = snapshot.remoteMan

        // Обновляем список плейлистов без резкого сброса (без .clear()) во избежание мерцания UI
        val newMap = snapshot.resolvedDiffs.associateBy { it.playlistId }
        playlistDiffs.removeAll { it.playlistId !in newMap }
        snapshot.resolvedDiffs.forEachIndexed { index, diff ->
            val existingIndex = playlistDiffs.indexOfFirst { it.playlistId == diff.playlistId }
            if (existingIndex >= 0) {
                if (playlistDiffs[existingIndex] != diff) {
                    playlistDiffs[existingIndex] = diff
                }
            } else {
                if (index <= playlistDiffs.size) {
                    playlistDiffs.add(index, diff)
                } else {
                    playlistDiffs.add(diff)
                }
            }
        }

        applyMissingFilesToState(snapshot.missingFiles, snapshot.playlistMissingCounts)
        diffVersion++
    }

    private fun applyMissingFilesToState(
        missing: List<YamSyncTrack>,
        counts: Map<String, Int>
    ) {
        val newMissingKeys = missing.mapTo(HashSet(missing.size)) { it.matchKey }
        missingFiles.clear()
        missingFiles.addAll(missing)

        selectedFiles.retainAll(newMissingKeys)
        missing.forEach { track ->
            if (track.matchKey !in userExplicitlyUnselectedFiles) {
                selectedFiles.add(track.matchKey)
            }
        }

        playlistMissingCounts.keys.retainAll(counts.keys)
        playlistMissingCounts.putAll(counts)
    }

    private fun recomputeMissingFilesInternal() {
        val localMan = localManifestCache ?: return
        val remoteMan = remoteManifestCache ?: return

        val localIndex = YamSyncDiffEngine.TrackLookupIndex(localMan.availableFiles)
        val remoteIndex = YamSyncDiffEngine.TrackLookupIndex(remoteMan.availableFiles)
        val merged = YamSyncDiffEngine.mergePlaylists(playlistDiffs)
        val missing = YamSyncDiffEngine.findMissingFilesIndexed(merged, localIndex, remoteIndex)

        val counts = playlistDiffs.associate { diff ->
            val single = YamSyncDiffEngine.mergePlaylists(listOf(diff.copy(resolution = effectiveResolution(diff))))
            diff.playlistId to YamSyncDiffEngine.findMissingFilesIndexed(single, localIndex, remoteIndex).size
        }
        applyMissingFilesToState(missing, counts)
    }

    /** Плейлист, который есть только на другом устройстве, всегда забираем целиком. */
    fun effectiveResolution(diff: YamSyncPlaylistDiff): YamSyncResolution =
        if (diff.state == YamSyncDiffState.NEW_REMOTE) YamSyncResolution.TAKE_REMOTE else diff.resolution

    private fun resolveFilePathInternal(fileName: String, checksum: String): String? {
        val rawName = fileName.trim()
        if (rawName.isBlank() || rawName.contains("..") || rawName.startsWith("/") || rawName.startsWith("\\") || (rawName.length >= 2 && rawName[1] == ':')) {
            return null
        }
        val safeName = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (safeName.isBlank()) return null

        val cleanFn = sanitizeKeepSpaces(safeName).trim()
        val base = getMusicStoragePath().trim()

        fun verify(candidate: String?): String? {
            if (candidate.isNullOrBlank()) return null
            val clean = candidate.trim().removePrefix("local:").removePrefix("file://").removePrefix("file:")
            val res = resolveLocalPath(clean)
            if (res.isNotBlank() && localFileExists(res)) return res
            if (localFileExists(clean)) return clean
            return null
        }

        val currentScan = scan?.takeIf { it.path.trim() == base }
        val localFilePathsByMatchKey = currentScan?.files.orEmpty()
        val direct = localFilePathsByMatchKey[cleanFn.lowercase()]
            ?: localFilePathsByMatchKey[safeName.lowercase()]
            ?: if (checksum.isNotBlank()) localFilePathsByMatchKey[checksum.trim().lowercase()] else null
        verify(direct)?.let { return it }

        if (base.isNotBlank()) {
            verify("$base/$cleanFn")?.let { return it }
            verify("$base/$safeName")?.let { return it }
        }

        val cachedTrack = currentScan?.manifest?.availableFiles?.firstOrNull {
            it.fileName.equals(safeName, ignoreCase = true) ||
            it.fileName.equals(cleanFn, ignoreCase = true) ||
            (checksum.isNotBlank() && it.checksum.equals(checksum, ignoreCase = true)) ||
            (checksum.isNotBlank() && it.matchKey.equals(checksum, ignoreCase = true)) ||
            YamSyncDiffEngine.areTracksMatching(
                it,
                YamSyncTrack(fileName = safeName, artist = "", title = "", checksum = checksum)
            )
        }
        if (cachedTrack != null) {
            val directCached = localFilePathsByMatchKey[cachedTrack.matchKey] ?: localFilePathsByMatchKey[cachedTrack.fileName.lowercase()]
            verify(directCached)?.let { return it }

            if (base.isNotBlank()) {
                val cleanArt = sanitizeDirName(cachedTrack.artist.ifBlank { "Unknown Artist" })
                val fn = sanitizeKeepSpaces(cachedTrack.fileName)
                val roots = listOf(base) + io.github.audiz.player.DownloadPlatform.libraryFolders.map { "$base/$it" }
                val candidates = roots.map { "$it/$cleanArt/$fn" } + roots.map { "$it/$fn" }
                for (cand in candidates) {
                    verify(cand)?.let { return it }
                }
            }
        }

        if (base.isNotBlank()) {
            val downloaded = scanDownloadedTracks(base)
            val byName = downloaded.firstOrNull {
                val p = it.realId ?: it.id.removePrefix("local:")
                val fn = p.substringAfterLast('/').substringAfterLast('\\')
                fn.equals(safeName, ignoreCase = true) || fn.equals(cleanFn, ignoreCase = true) ||
                YamSyncDiffEngine.areTracksMatching(
                    YamSyncTrack(fileName = fn, artist = it.artists.firstOrNull()?.name ?: "", title = it.title),
                    YamSyncTrack(fileName = safeName, artist = "", title = "", checksum = checksum)
                )
            }
            if (byName != null) {
                val p = byName.realId ?: byName.id.removePrefix("local:")
                verify(p)?.let { return it }
            }

            if (checksum.isNotBlank()) {
                val cleanCheck = checksum.trim().lowercase()
                val byChecksum = downloaded.firstOrNull {
                    val artist = it.artists.firstOrNull()?.name?.trim()?.lowercase() ?: ""
                    val title = it.title.trim().lowercase()
                    "${artist}_${title}" == cleanCheck
                }
                if (byChecksum != null) {
                    val p = byChecksum.realId ?: byChecksum.id.removePrefix("local:")
                    verify(p)?.let { return it }
                }
            }
        }

        return null
    }

    fun startHosting() {
        stopHosting()
        errorMessage = null
        statusMessage = "Запуск сервера YamSync..."

        val token = getOrCreateDeviceSyncToken()
        val ip = getLocalIpAddress()
        val localDevice = YamSyncDevice(
            id = "host_${currentTimeMillis()}",
            name = getDeviceName(),
            platform = getPlatform().name,
            ip = ip,
            port = 43594,
        )

        val server = YamSyncServer(
            initialPort = 43594,
            token = token,
            localDevice = localDevice,
            getManifest = { getOrBuildLocalManifest() },
            resolveFilePath = { fileName, checksum -> resolveFilePathInternal(fileName, checksum) },
            onMergeReceived = { payload ->
                applyRemoteMergedPlaylists(payload.playlists)
            },
            onClientConnected = { clientDevice ->
                scope.launch(Dispatchers.Main) {
                    val pairInfo = YamSyncPairInfo(
                        ip = clientDevice.ip,
                        port = clientDevice.port,
                        token = token,
                        name = clientDevice.name,
                        platform = clientDevice.platform
                    )
                    activePairInfo = pairInfo
                    consecutivePollFailures = 0
                    saveKnownDevice(pairInfo)
                    startBackgroundSyncPolling()
                    connectionState = YamSyncConnectionState.Connected(clientDevice, pairInfo)
                    statusMessage = "Устройство подключено: ${clientDevice.name}"
                    val cachedRemote = remoteManifestCache
                    if (cachedRemote == null && clientDevice.port > 0) {
                        refreshManifestAndDiff()
                    } else if (cachedRemote != null) {
                        scope.launch(DispatcherIO) {
                            val localMan = getOrBuildLocalManifest()
                            applyDiffsAsync(localMan, cachedRemote)
                        }
                    }
                }
            },
            onManifestReceived = { remoteMan -> handleRemoteManifest(remoteMan) },
            onClientDisconnected = {
                scope.launch(Dispatchers.Main) {
                    handleRemotePeerDisconnected("Клиент отключился")
                }
            },
            onWaveProfileExchange = ::handleIncomingWaveProfile,
        )

        val assignedPort = server.start()
        activeServer = server
        isHostingMode = true

        val pairInfo = YamSyncPairInfo(
            ip = ip,
            port = assignedPort,
            token = token,
            name = getDeviceName(),
            platform = getPlatform().name
        )
        hostPairInfo = pairInfo

        val qrMatrix = QrCodeGenerator.encode(pairInfo.toHttpUrl(), QrCodeGenerator.EccLevel.L)
        hostQrMatrix = qrMatrix
        connectionState = YamSyncConnectionState.Hosting(pairInfo, qrMatrix)
        statusMessage = "Ожидание подключения партнёра..."
    }

    fun stopHosting() {
        isHostingMode = false
        hostPairInfo = null
        hostQrMatrix = null
        stopBackgroundSyncPolling()
        activeServer?.stop()
        activeServer = null
        if (connectionState is YamSyncConnectionState.Hosting) {
            connectionState = YamSyncConnectionState.Disconnected
        }
    }

    fun connectToPeer(uriString: String) {
        val pairInfo = YamSyncPairInfo.parse(uriString)
        if (pairInfo == null) {
            errorMessage = "Неверный формат ссылки YamSync"
            return
        }
        connectToPairInfo(pairInfo)
    }

    fun connectToPairInfo(pairInfo: YamSyncPairInfo) {
        stopHosting()
        isHostingMode = false
        errorMessage = null
        activePairInfo = pairInfo
        connectionState = YamSyncConnectionState.Connecting("Подключение к ${pairInfo.name} (${pairInfo.ip})...")

        scope.launch(Dispatchers.Main) {
            val token = pairInfo.token
            val clientDev = YamSyncDevice(
                id = "client_${currentTimeMillis()}",
                name = getDeviceName(),
                platform = getPlatform().name,
                ip = getLocalIpAddress(),
                port = 0,
            )

            // Запускаем сервер на клиенте с динамическим портом (0), чтобы хост мог при необходимости запрашивать файлы
            val clientServer = YamSyncServer(
                initialPort = 0,
                token = token,
                localDevice = clientDev,
                getManifest = { getOrBuildLocalManifest() },
                resolveFilePath = { fileName, checksum -> resolveFilePathInternal(fileName, checksum) },
                onMergeReceived = { payload -> applyRemoteMergedPlaylists(payload.playlists) },
                onClientConnected = { },
                onManifestReceived = { remoteMan -> handleRemoteManifest(remoteMan) },
                onClientDisconnected = {
                    scope.launch(Dispatchers.Main) {
                        handleRemotePeerDisconnected("Сервер разорвал соединение")
                    }
                },
                onWaveProfileExchange = ::handleIncomingWaveProfile,
            )
            val assignedPort = clientServer.start()
            activeServer = clientServer

            val devWithPort = clientDev.copy(port = assignedPort)

            val pairRes = withContext(DispatcherIO) {
                client.pair(pairInfo.ip, pairInfo.port, pairInfo.token, devWithPort)
            }

            pairRes.fold(
                onSuccess = { remoteDev ->
                    consecutivePollFailures = 0
                    saveKnownDevice(pairInfo.copy(name = remoteDev.name, platform = remoteDev.platform))
                    startBackgroundSyncPolling()
                    connectionState = YamSyncConnectionState.Connected(remoteDev, pairInfo)
                    statusMessage = "Связано с ${remoteDev.name}"
                    refreshManifestAndDiff()
                },
                onFailure = { err ->
                    stopHosting()
                    stopBackgroundSyncPolling()
                    connectionState = YamSyncConnectionState.Disconnected
                    errorMessage = "Не удалось подключиться: ${err.message}"
                }
            )
        }
    }

    fun disconnect() {
        val pair = activePairInfo
        val token = pair?.token ?: hostPairInfo?.token
        if (pair != null && token != null) {
            scope.launch(DispatcherIO) {
                try {
                    client.notifyDisconnect(pair.ip, pair.port, token)
                } catch (e: Exception) { if (e is CancellationException) throw e }
            }
        }
        handleRemotePeerDisconnected("Связь разорвана")
    }

    fun refreshManifestAndDiff() {
        val pair = activePairInfo ?: return
        scope.launch(DispatcherIO) {
            val localMan = buildLocalManifest()

            // Если удаленный порт <= 0, хост полагается на полученный кэш манифеста без сетевых вызовов в несуществующий порт
            if (pair.port <= 0) {
                val cached = remoteManifestCache
                if (cached != null) {
                    applyDiffsAsync(localMan, cached)
                }
                return@launch
            }

            val remoteRes = client.exchangeManifests(pair.ip, pair.port, pair.token, localMan)

            remoteRes.fold(
                onSuccess = { remoteMan ->
                    remoteManifestCache = remoteMan
                    applyDiffsAsync(localMan, remoteMan)
                },
                onFailure = {
                    val getRes = client.fetchManifest(pair.ip, pair.port, pair.token)
                    getRes.fold(
                        onSuccess = { remoteMan ->
                            remoteManifestCache = remoteMan
                            applyDiffsAsync(localMan, remoteMan)
                        },
                        onFailure = { getErr ->
                            val cached = remoteManifestCache
                            if (cached != null) {
                                applyDiffsAsync(localMan, cached)
                            } else {
                                withContext(Dispatchers.Main) {
                                    errorMessage = "Ошибка получения манифеста: ${getErr.message}"
                                }
                            }
                        }
                    )
                }
            )
        }
    }

    fun setResolution(playlistId: String, resolution: YamSyncResolution) {
        userResolutions[playlistId] = resolution
        val idx = playlistDiffs.indexOfFirst { it.playlistId == playlistId }
        if (idx >= 0) {
            val cur = playlistDiffs[idx]
            userResolutions[YamSyncDiffEngine.normalizeTitle(cur.title)] = resolution
            playlistDiffs[idx] = cur.copy(resolution = resolution)
            recomputeMissingFilesInternal()
        }
    }

    fun toggleFileSelection(trackKey: String) {
        if (selectedFiles.contains(trackKey)) {
            selectedFiles.remove(trackKey)
            userExplicitlyUnselectedFiles.add(trackKey)
        } else {
            selectedFiles.add(trackKey)
            userExplicitlyUnselectedFiles.remove(trackKey)
        }
    }

    fun toggleSelectAllFiles() {
        if (selectedFiles.size == missingFiles.size) {
            selectedFiles.clear()
            userExplicitlyUnselectedFiles.addAll(missingFiles.map { it.matchKey })
        } else {
            userExplicitlyUnselectedFiles.clear()
            selectedFiles.clear()
            selectedFiles.addAll(missingFiles.map { it.matchKey })
        }
    }

    /**
     * Поставить плейлист в очередь синхронизации. [resolution] — явно выбранное действие из меню,
     * иначе используется текущее (по умолчанию «Объединить»).
     */
    fun syncPlaylist(playlistId: String, resolution: YamSyncResolution? = null) {
        if (resolution != null) setResolution(playlistId, resolution)
        if (playlistSyncProgress.containsKey(playlistId)) return
        playlistSyncProgress[playlistId] = YamSyncPlaylistProgress(isQueued = true)
        ensurePlaylistSyncWorker()
        playlistSyncQueue.trySend(PlaylistSyncRequest(playlistId, null))
    }

    fun downloadPlaylistTracks(playlistId: String, tracks: List<YamSyncTrack>) {
        val fresh = tracks.filter { queuedTrackKeys.add(it.matchKey) }
        if (fresh.isEmpty()) return
        ensurePlaylistSyncWorker()
        playlistSyncQueue.trySend(PlaylistSyncRequest(playlistId, fresh))
    }

    /** Убрать трек из очереди скачивания (если он ещё не начал скачиваться). */
    fun cancelTrackDownload(matchKey: String) {
        queuedTrackKeys.remove(matchKey)
    }

    /**
     * Треки плейлиста с отметкой, есть ли файл на этом устройстве и можно ли его скачать.
     * Для отличающихся плейлистов показываются треки обеих версий.
     */
    suspend fun loadPlaylistTracks(playlistId: String): List<YamSyncPlaylistTrackEntry> {
        val diff = playlistDiffs.firstOrNull { it.playlistId == playlistId } ?: return emptyList()
        val localMan = localManifestCache ?: return emptyList()
        val remoteMan = remoteManifestCache ?: return emptyList()
        val listing = if (diff.state == YamSyncDiffState.MODIFIED) YamSyncResolution.MERGE_ALL else effectiveResolution(diff)
        return withContext(DispatcherIO) {
            val merged = YamSyncDiffEngine.mergePlaylists(listOf(diff.copy(resolution = listing))).firstOrNull()
                ?: return@withContext emptyList()
            val localIndex = YamSyncDiffEngine.TrackLookupIndex(localMan.availableFiles)
            val remoteIndex = YamSyncDiffEngine.TrackLookupIndex(remoteMan.availableFiles)
            val entries = merged.tracks.map { track ->
                val isLocal = localIndex.hasMatch(track)
                val remoteFile = if (isLocal) null else remoteIndex.findFirstMatch(track)
                YamSyncPlaylistTrackEntry(track = remoteFile ?: track, isLocal = isLocal, isDownloadable = remoteFile != null)
            }
            YamSyncDiagnostics.record(
                "playlist_tracks_inspected", "title" to diff.title, "tracks" to entries.size,
                "local" to entries.count { it.isLocal }, "downloadable" to entries.count { it.isDownloadable },
                "missingFiles" to entries.filter { !it.isLocal }.joinToString(" | ") { it.track.fileName }
            )
            entries
        }
    }

    fun syncAllPlaylists() {
        playlistDiffs.filter { it.state != YamSyncDiffState.IDENTICAL }.forEach { syncPlaylist(it.playlistId) }
    }

    fun cancelPlaylistSync(playlistId: String) {
        if (activePlaylistSyncId == playlistId) {
            activePlaylistSyncJob?.cancel()
        } else {
            playlistSyncProgress.remove(playlistId)
        }
    }

    private fun ensurePlaylistSyncWorker() {
        if (playlistSyncWorker?.isActive == true) return
        playlistSyncWorker = scope.launch(Dispatchers.Main) {
            for (request in playlistSyncQueue) {
                val playlistId = request.playlistId
                // Пропускаем то, что отменили, пока ждали в очереди
                val tracks = request.tracks?.filter { it.matchKey in queuedTrackKeys }
                if (tracks == null && playlistSyncProgress[playlistId]?.isQueued != true) continue
                if (tracks != null && tracks.isEmpty()) continue
                // Не пересекаемся с ручной загрузкой на вкладке «Треки»
                snapshotFlow { isDownloadingFiles }.first { !it }

                val job = launch {
                    if (tracks == null) runPlaylistSync(playlistId) else runTracksDownload(playlistId, tracks)
                }
                activePlaylistSyncId = playlistId.takeIf { tracks == null }
                activePlaylistSyncJob = job
                job.join()
                activePlaylistSyncId = null
                activePlaylistSyncJob = null
                if (tracks == null) playlistSyncProgress.remove(playlistId)
                tracks?.forEach { queuedTrackKeys.remove(it.matchKey) }
            }
        }
    }

    /**
     * Скачать отдельные треки плейлиста. Плейлист у себя дополняется только этими треками
     * (или создаётся с ними), чтобы файлы не оказались вне плейлиста.
     */
    private suspend fun runTracksDownload(playlistId: String, tracks: List<YamSyncTrack>) {
        YamSyncDiagnostics.record("selected_tracks_start", "playlistId" to playlistId, "selected" to tracks.size)
        val diff = playlistDiffs.firstOrNull { it.playlistId == playlistId }
        val pair = activePairInfo
        if (diff == null || pair == null) {
            YamSyncDiagnostics.record("selected_tracks_skipped", "playlistId" to playlistId, "hasDiff" to (diff != null), "hasPeer" to (pair != null))
            return
        }
        val base = diff.localPlaylist ?: diff.remotePlaylist?.copy(tracks = emptyList()) ?: return

        isDownloadingFiles = true
        errorMessage = null
        try {
            val toAdd = tracks.filter { t -> base.tracks.none { YamSyncDiffEngine.areTracksMatching(it, t) } }
            if (toAdd.isNotEmpty()) {
                val updated = base.copy(tracks = base.tracks + toAdd, updatedAt = currentTimeMillis())
                withContext(DispatcherIO) { applyRemoteMergedPlaylists(listOf(updated)) }
            }
            val result = downloadTracksInternal(
                pair, tracks,
                shouldSkip = { it.matchKey !in queuedTrackKeys }
            ) { _, _, track -> queuedTrackKeys.remove(track.matchKey) }
            reportDownloadResult(result)
        } finally {
            isDownloadingFiles = false
            onPlaylistsUpdated()
            refreshManifestAndDiff()
        }
    }

    private suspend fun runPlaylistSync(playlistId: String) {
        YamSyncDiagnostics.record("playlist_sync_requested", "playlistId" to playlistId)
        val diff = playlistDiffs.firstOrNull { it.playlistId == playlistId }
        val pair = activePairInfo
        val localMan = localManifestCache
        val remoteMan = remoteManifestCache
        if (diff == null || pair == null || localMan == null || remoteMan == null) {
            YamSyncDiagnostics.record(
                "playlist_sync_skipped", "playlistId" to playlistId, "hasDiff" to (diff != null),
                "hasPeer" to (pair != null), "hasLocalManifest" to (localMan != null),
                "hasRemoteManifest" to (remoteMan != null)
            )
            return
        }
        val resolution = effectiveResolution(diff)
        val merged = YamSyncDiffEngine.mergePlaylists(listOf(diff.copy(resolution = resolution))).firstOrNull()
        if (merged == null) {
            YamSyncDiagnostics.record("playlist_sync_skipped", "playlistId" to playlistId, "reason" to "no_merged_playlist")
            return
        }
        YamSyncDiagnostics.record(
            "playlist_sync_start", "playlistId" to playlistId, "title" to diff.title,
            "state" to diff.state, "resolution" to resolution, "tracks" to merged.tracks.size,
            "localFiles" to localMan.availableFiles.size, "remoteFiles" to remoteMan.availableFiles.size
        )

        isDownloadingFiles = true
        errorMessage = null
        playlistSyncProgress[playlistId] = YamSyncPlaylistProgress()
        try {
            // 1. Сохраняем итоговый плейлист у себя под своим id, чтобы не создать дубликат
            if (resolution != YamSyncResolution.KEEP_LOCAL) {
                val localCopy = merged.copy(id = diff.localPlaylist?.id ?: merged.id)
                withContext(DispatcherIO) { applyRemoteMergedPlaylists(listOf(localCopy)) }
            }

            // 2. Отправляем его на другое устройство под его id
            if (resolution != YamSyncResolution.TAKE_REMOTE && pair.port > 0) {
                val remoteCopy = merged.copy(id = diff.remotePlaylist?.id ?: merged.id)
                withContext(DispatcherIO) {
                    client.sendMerge(pair.ip, pair.port, pair.token, YamSyncMergePayload(listOf(remoteCopy)))
                }.onFailure { err -> errorMessage = "Не удалось отправить «${diff.title}»: ${err.message}" }
            }

            val missingOnDisk = withContext(DispatcherIO) {
                YamSyncDiffEngine.findMissingFiles(listOf(merged), localMan.availableFiles, remoteMan.availableFiles)
            }
            val missing = if (resolution == YamSyncResolution.KEEP_LOCAL) emptyList() else missingOnDisk
            YamSyncDiagnostics.record(
                "playlist_download_plan", "title" to diff.title,
                "missingFiles" to missingOnDisk.size, "requestedFiles" to missing.size,
                "skippedByResolution" to (resolution == YamSyncResolution.KEEP_LOCAL)
            )
            if (missing.isEmpty() && missingOnDisk.isNotEmpty()) {
                YamSyncDiagnostics.record(
                    "playlist_missing_files_not_requested", "title" to diff.title,
                    "files" to missingOnDisk.joinToString(" | ") { it.fileName }
                )
            }
            if (missing.isNotEmpty()) {
                playlistSyncProgress[playlistId] = YamSyncPlaylistProgress(done = 0, total = missing.size)
                val result = downloadTracksInternal(pair, missing) { index, total, _ ->
                    playlistSyncProgress[playlistId] = YamSyncPlaylistProgress(done = index - 1, total = total)
                }
                reportDownloadResult(result)
            } else {
                statusMessage = "«${diff.title}» синхронизирован"
            }
        } catch (e: CancellationException) {
            statusMessage = "Синхронизация «${diff.title}» остановлена"
            throw e
        } finally {
            YamSyncDiagnostics.record("playlist_sync_finished", "playlistId" to playlistId, "hasError" to (errorMessage != null))
            isDownloadingFiles = false
            userResolutions.remove(playlistId)
            userResolutions.remove(YamSyncDiffEngine.normalizeTitle(diff.title))
            onPlaylistsUpdated()
            refreshManifestAndDiff()
        }
    }

    fun downloadSelectedFiles() {
        if (isDownloadingFiles) return
        val pair = activePairInfo ?: return
        val toDownload = missingFiles.filter { it.matchKey in selectedFiles }
        if (toDownload.isEmpty()) return

        isDownloadingFiles = true
        errorMessage = null
        scope.launch(Dispatchers.Main) {
            try {
                val result = downloadTracksInternal(pair, toDownload) { index, total, track ->
                    statusMessage = "Загрузка: $index/$total (${track.title})"
                }
                reportDownloadResult(result)
                refreshManifestAndDiff()
                onPlaylistsUpdated()
            } finally {
                isDownloadingFiles = false
            }
        }
    }

    private class DownloadResult(val total: Int, val success: Int, val failed: Int, val errors: List<String>)

    private fun reportDownloadResult(result: DownloadResult) {
        when {
            result.failed == 0 -> statusMessage = "Скачано треков: ${result.success}"
            result.success > 0 -> {
                statusMessage = "Скачано ${result.success} из ${result.total}"
                errorMessage = "Не удалось скачать некоторые файлы:\n" + result.errors.take(3).joinToString("\n")
            }
            else -> {
                statusMessage = null
                errorMessage = "Ошибки загрузки файлов:\n" + result.errors.take(3).joinToString("\n")
            }
        }
    }

    /**
     * Последовательно скачивает треки с другого устройства в папку YamSync и обновляет пути
     * в локальных плейлистах. [onTrackStart] вызывается перед каждым треком (номер с единицы).
     */
    private suspend fun downloadTracksInternal(
        pair: YamSyncPairInfo,
        toDownload: List<YamSyncTrack>,
        shouldSkip: (YamSyncTrack) -> Boolean = { false },
        onTrackStart: (index: Int, total: Int, track: YamSyncTrack) -> Unit
    ): DownloadResult {
        val totalCount = toDownload.size
        var successCount = 0
        var failCount = 0
        val errorDetails = mutableListOf<String>()
        val basePath = getMusicStoragePath()
        val downloadedFilePathsByFileName = mutableMapOf<String, String>()
        val batchId = currentTimeMillis()
        YamSyncDiagnostics.record("download_batch_start", "batchId" to batchId, "files" to totalCount, "storagePath" to basePath)

        toDownload.forEachIndexed { i, track ->
            if (shouldSkip(track)) {
                YamSyncDiagnostics.record("file_download_skipped", "batchId" to batchId, "file" to track.fileName, "reason" to "removed_from_queue")
                return@forEachIndexed
            }
            onTrackStart(i + 1, totalCount, track)
            val cleanArtist = sanitizeDirName(track.artist.ifBlank { "Unknown Artist" })
            val cleanFileName = sanitizeKeepSpaces(track.fileName)
            val targetFolder = resolveTargetSyncFolder(track.sourceFolder)
            val sep = if (basePath.contains('\\')) "\\" else "/"
            val syncBasePath = "${basePath.trimEnd('/', '\\')}$sep$targetFolder"
            val savedFilePath = "$syncBasePath$sep$cleanArtist$sep$cleanFileName"

            YamSyncDiagnostics.record(
                "file_save_start", "batchId" to batchId, "index" to (i + 1), "total" to totalCount,
                "file" to track.fileName, "expectedBytes" to track.fileSize, "targetPath" to savedFilePath
            )
            val res = withContext(DispatcherIO) {
                runCatching { openTrackFileWriter(syncBasePath, cleanArtist, cleanFileName) }.mapCatching { writer ->
                    client.downloadTrackToFile(pair.ip, pair.port, pair.token, track, writer) { progress ->
                        scope.launch(Dispatchers.Main) {
                            fileTransfers[track.matchKey] = progress
                        }
                    }.getOrThrow()
                }
            }

            withContext(DispatcherIO) {
                YamSyncDiagnostics.record(
                    "file_save_result", "batchId" to batchId, "file" to track.fileName,
                    "targetPath" to savedFilePath, "success" to res.isSuccess,
                    "receivedBytes" to res.getOrNull(), "exists" to localFileExists(savedFilePath),
                    "storedBytes" to getFileSize(savedFilePath),
                    "errorType" to res.exceptionOrNull()?.let { it::class.simpleName }
                )
            }
            res.fold(
                onSuccess = { size ->
                    downloadedFilePathsByFileName[cleanFileName.lowercase()] = savedFilePath
                    downloadedFilePathsByFileName[track.fileName.lowercase()] = savedFilePath
                    track.loudnessDb?.let { db ->
                        trackLoudnessStore?.recordSavedTrack(savedFilePath, track.artist, track.title, db)
                    }
                    successCount++
                    fileTransfers[track.matchKey] = YamSyncTransferProgress(
                        fileName = track.fileName,
                        trackTitle = "${track.artist} — ${track.title}",
                        bytesTransferred = size,
                        totalBytes = size,
                        isCompleted = true
                    )
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    failCount++
                    val msg = err.message ?: err.toString()
                    errorDetails.add("${track.title}: $msg")
                    AppLogger.e("YamSyncManager", "YamSync: ❌ Ошибка скачивания файла ${track.fileName}: $msg", err)
                    fileTransfers[track.matchKey] = YamSyncTransferProgress(
                        fileName = track.fileName,
                        trackTitle = "${track.artist} — ${track.title}",
                        error = msg,
                        isCompleted = true
                    )
                }
            )
        }

        if (successCount > 0) {
            withContext(DispatcherIO) {
                val freshDownloaded = scanDownloadedTracks(basePath)
                val freshPathByFileName = HashMap<String, String>(freshDownloaded.size * 2)
                for (item in freshDownloaded) {
                    val p = item.realId?.ifBlank { item.id.removePrefix("local:") } ?: item.id.removePrefix("local:")
                    val fn = p.substringAfterLast('/').substringAfterLast('\\')
                    freshPathByFileName[fn.lowercase()] = p
                    freshPathByFileName[sanitizeKeepSpaces(fn).lowercase()] = p
                }
                val allLocal = loadLocalPlaylists(basePath)
                val updatedLocal = allLocal.map { pl ->
                    val updatedPaths = pl.trackPaths.map { originalPath ->
                        val fileName = originalPath.substringAfterLast('/').substringAfterLast('\\')
                        val cleanFileName = sanitizeKeepSpaces(fileName)
                        val directSaved = downloadedFilePathsByFileName[cleanFileName.lowercase()]
                            ?: downloadedFilePathsByFileName[fileName.lowercase()]
                        val matchedPath = freshPathByFileName[fileName.lowercase()]
                            ?: freshPathByFileName[cleanFileName.lowercase()]

                        directSaved
                            ?: matchedPath
                            ?: resolveLocalPath(originalPath).takeIf { localFileExists(it) }
                            ?: originalPath
                    }.distinctBy { it.substringAfterLast('/').substringAfterLast('\\').lowercase() }
                    pl.copy(trackPaths = updatedPaths)
                }
                saveLocalPlaylists(basePath, updatedLocal)
                val indexedPaths = freshDownloaded.mapTo(HashSet()) { it.realId ?: it.id.removePrefix("local:") }
                for (playlist in updatedLocal) {
                    val notIndexed = playlist.trackPaths.filter { it !in indexedPaths }
                    YamSyncDiagnostics.record(
                        "playlist_paths_written", "batchId" to batchId, "title" to playlist.title,
                        "tracks" to playlist.trackPaths.size, "pathsNotInStorageIndex" to notIndexed.size
                    )
                    if (notIndexed.isNotEmpty()) {
                        YamSyncDiagnostics.record(
                            "playlist_paths_not_indexed", "batchId" to batchId, "title" to playlist.title,
                            "paths" to notIndexed.joinToString(" | ")
                        )
                    }
                }
            }
        }
        YamSyncDiagnostics.record(
            "download_batch_finished", "batchId" to batchId,
            "total" to totalCount, "success" to successCount, "failed" to failCount
        )

        return DownloadResult(totalCount, successCount, failCount, errorDetails)
    }

    private fun applyRemoteMergedPlaylists(remotePlaylists: List<YamSyncPlaylist>) {
        val basePath = getMusicStoragePath()
        val currentLocal = loadLocalPlaylists(basePath)
        val downloadedTracks = scanDownloadedTracks(basePath)
        val downloadedPathByFileName = HashMap<String, String>(downloadedTracks.size * 2)
        val downloadedPathByTitle = HashMap<String, String>(downloadedTracks.size)
        for (item in downloadedTracks) {
            val p = item.realId?.ifBlank { item.id.removePrefix("local:") } ?: item.id.removePrefix("local:")
            val fn = p.substringAfterLast('/').substringAfterLast('\\')
            val fnLower = fn.lowercase()
            if (fnLower !in downloadedPathByFileName) downloadedPathByFileName[fnLower] = p
            val cleanFnLower = sanitizeKeepSpaces(fn).lowercase()
            if (cleanFnLower !in downloadedPathByFileName) downloadedPathByFileName[cleanFnLower] = p
            val t = item.title.trim().lowercase()
            if (t.isNotEmpty() && t !in downloadedPathByTitle) downloadedPathByTitle[t] = p
        }

        val updatedList = remotePlaylists.map { syncPl ->
            val trackPaths = syncPl.tracks.mapNotNull { syncTrack ->
                val cleanArtist = sanitizeDirName(syncTrack.artist.ifBlank { "Unknown Artist" })
                val cleanFileName = sanitizeKeepSpaces(syncTrack.fileName)
                val targetFolder = resolveTargetSyncFolder(syncTrack.sourceFolder)
                val sep = if (basePath.contains('\\')) "\\" else "/"
                val fallbackCandidate = "${basePath.trimEnd('/', '\\')}$sep$targetFolder$sep$cleanArtist$sep$cleanFileName"
                val legacyCandidate = "${basePath.trimEnd('/', '\\')}${sep}YamSync$sep$cleanArtist$sep$cleanFileName"

                val existingOnDisk = resolveLocalPath(syncTrack.fileName).takeIf { localFileExists(it) }
                    ?: resolveLocalPath(fallbackCandidate).takeIf { localFileExists(it) }
                    ?: resolveLocalPath(legacyCandidate).takeIf { localFileExists(it) }
                if (existingOnDisk != null) {
                    syncTrack.loudnessDb?.let { db ->
                        trackLoudnessStore?.recordSavedTrack(existingOnDisk, syncTrack.artist, syncTrack.title, db)
                    }
                    return@mapNotNull existingOnDisk
                }

                downloadedPathByFileName[syncTrack.fileName.lowercase()]
                    ?: downloadedPathByFileName[cleanFileName.lowercase()]
                    ?: downloadedPathByTitle[syncTrack.title.trim().lowercase()]
                    ?: fallbackCandidate
            }.distinctBy { it.substringAfterLast('/').substringAfterLast('\\').lowercase() }

            LocalPlaylist(
                id = syncPl.id,
                title = syncPl.title,
                description = syncPl.description,
                createdAt = syncPl.createdAt,
                updatedAt = syncPl.updatedAt,
                trackPaths = trackPaths
            )
        }

        val updatedIds = updatedList.map { it.id }.toSet()
        val untouchedLocal = currentLocal.filter { it.id !in updatedIds }
        val combinedPlaylists = updatedList + untouchedLocal

        saveLocalPlaylists(basePath, combinedPlaylists)
    }

    fun syncWaveProfile(mode: String = WAVE_SYNC_MERGE) {
        val connected = connectionState as? YamSyncConnectionState.Connected ?: return
        if (isSyncingWaveProfile || !waveProfileExchangeAllowed || mode !in PROFILE_MODES) return
        val targetIp = connected.pairInfo.ip
        val targetPort = connected.pairInfo.port
        val token = connected.pairInfo.token
        if (targetIp.isBlank() || targetPort <= 0) return

        isSyncingWaveProfile = true
        waveProfileSyncMessage = null
        scope.launch {
            try {
                artistSimilarityStore?.awaitLoaded()
                trackPlayStatsStore?.awaitLoaded()
                if (profileExchangeFor !== connected) return@launch
                val outgoing = if (mode == WAVE_SYNC_PULL_ONLY) {
                    YamSyncWaveProfilePayload(mode = WAVE_SYNC_PULL_ONLY)
                } else {
                    exportLocalWaveProfile(mode)
                }
                val result = withContext(DispatcherIO) {
                    if (profileExchangeFor !== connected) return@withContext null
                    client.exchangeWaveProfile(targetIp, targetPort, token, outgoing)
                }
                if (result == null || profileExchangeFor !== connected) return@launch
                result.fold(
                    onSuccess = { remote ->
                        if (remote.version != 1 || remote.mode != mode) {
                            waveProfileSyncMessage = "Устройства используют разные форматы профиля"
                            return@fold
                        }
                        var mergedEdges = 0
                        var mergedStats = 0
                        if (mode == WAVE_SYNC_MERGE || mode == WAVE_SYNC_PULL_ONLY) {
                            mergedEdges = artistSimilarityStore?.mergeEdges(remote.similarityEdges) ?: 0
                            mergedStats = mergeRemoteStats(remote)
                        }
                        val totalArtists = artistSimilarityStore?.artistCount() ?: 0
                        waveProfileSyncMessage = when (mode) {
                            WAVE_SYNC_PUSH_ONLY -> "Профиль отправлен на ${connected.peer.name} (артистов в графе: $totalArtists)"
                            WAVE_SYNC_PULL_ONLY -> "Получено с ${connected.peer.name}: +$mergedEdges связей, +$mergedStats треков"
                            else -> "Синхронизировано: граф $totalArtists артистов (+$mergedEdges связей, +$mergedStats треков)"
                        }
                        statusMessage = waveProfileSyncMessage
                    },
                    onFailure = { err ->
                        val msg = err.message.orEmpty()
                        waveProfileSyncMessage = if ("WAVE_PROFILE_DISABLED" in msg) {
                            "Разрешите обмен профилем на втором устройстве"
                        } else if ("UNSUPPORTED_WAVE_PROFILE_SYNC" in msg) {
                            "Обновите приложение на ${connected.peer.name} для синхронизации Нашей Волны"
                        } else {
                            "Не удалось синхронизировать профиль: $msg"
                        }
                        errorMessage = waveProfileSyncMessage
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                isSyncingWaveProfile = false
            }
        }
    }

    internal fun handleIncomingWaveProfile(incoming: YamSyncWaveProfilePayload): YamSyncWaveProfilePayload? {
        val connected = profileExchangeFor ?: return null
        if (!waveProfileExchangeAllowed || incoming.version != 1 || incoming.mode !in PROFILE_MODES) return null
        if (incoming.mode != WAVE_SYNC_PULL_ONLY) {
            val mergedEdges = artistSimilarityStore?.mergeEdges(incoming.similarityEdges) ?: 0
            val mergedStats = mergeRemoteStats(incoming)
            val totalArtists = artistSimilarityStore?.artistCount() ?: 0
            scope.launch(Dispatchers.Main) {
                if (profileExchangeFor !== connected) return@launch
                waveProfileSyncMessage = "Получен профиль волны: граф $totalArtists артистов (+$mergedEdges связей, +$mergedStats треков)"
                statusMessage = waveProfileSyncMessage
            }
        }
        return if (incoming.mode == WAVE_SYNC_PUSH_ONLY) {
            YamSyncWaveProfilePayload(mode = WAVE_SYNC_PUSH_ONLY)
        } else {
            exportLocalWaveProfile(incoming.mode)
        }
    }

    private fun mergeRemoteStats(payload: YamSyncWaveProfilePayload): Int {
        val tracks = payload.trackStats.filter { shareableWaveTrack(it.trackId, it.key) }.map { it.toStoreEntry() }
        return trackPlayStatsStore?.mergeEntries(tracks) ?: 0
    }

    private fun exportLocalWaveProfile(mode: String): YamSyncWaveProfilePayload = YamSyncWaveProfilePayload(
        version = 1,
        mode = mode,
        similarityEdges = artistSimilarityStore?.exportEdges().orEmpty(),
        trackStats = trackPlayStatsStore?.exportEntries().orEmpty()
            .filter { shareableWaveTrack(it.trackId, it.key) }.map { it.toSyncStat() },
    )

    private fun io.github.audiz.player.TrackPlayStatEntry.toSyncStat(): YamSyncTrackPlayStat = YamSyncTrackPlayStat(
        key = key,
        trackId = trackId,
        artist = artist,
        title = title,
        version = version,
        album = album,
        year = year,
        genre = genre,
        durationMs = durationMs,
        playCount = playCount,
        completedCount = completedCount,
        skipCount = skipCount,
        recentSkips = recentSkips,
        decayedRecentPlays = decayedRecentPlays,
        lastPlayedAt = lastPlayedAt,
        lastCompletedAt = lastCompletedAt,
        lastSkippedAt = lastSkippedAt,
    )

    private fun YamSyncTrackPlayStat.toStoreEntry(): io.github.audiz.player.TrackPlayStatEntry =
        io.github.audiz.player.TrackPlayStatEntry(
            key = key,
            trackId = trackId,
            artist = artist,
            title = title,
            version = version,
            album = album,
            year = year,
            genre = genre,
            durationMs = durationMs,
            playCount = playCount,
            completedCount = completedCount,
            skipCount = skipCount,
            recentSkips = recentSkips,
            decayedRecentPlays = decayedRecentPlays,
            lastPlayedAt = lastPlayedAt,
            lastCompletedAt = lastCompletedAt,
            lastSkippedAt = lastSkippedAt,
        )

    internal companion object {
        const val WAVE_SYNC_MERGE = "merge"
        const val WAVE_SYNC_PUSH_ONLY = "replace_remote"
        const val WAVE_SYNC_PULL_ONLY = "pull_only"
        private val PROFILE_MODES = setOf(WAVE_SYNC_MERGE, WAVE_SYNC_PUSH_ONLY, WAVE_SYNC_PULL_ONLY)
        private val CATALOG_TRACK = Regex("""(?:[0-9]+(?::[0-9]+)?|(?:sc|dz):[0-9]+|(?:ytm?|spotify):[A-Za-z0-9_-]+)""")
        internal fun shareableWaveTrack(id: String, key: String) =
            CATALOG_TRACK.matches(id) && key.isNotBlank() && '/' !in key && '\\' !in key

        private const val LOCAL_MANIFEST_TTL_MS = 30_000L
        private val ALLOWED_SOURCE_FOLDERS = io.github.audiz.player.DownloadPlatform.libraryFolders - "YamSync"

        internal fun detectSourceFolder(path: String): String? {
            val normalized = path.replace('\\', '/')
            for (folder in ALLOWED_SOURCE_FOLDERS) {
                if (normalized.contains("/$folder/", ignoreCase = true) ||
                    normalized.startsWith("$folder/", ignoreCase = true)
                ) {
                    return folder
                }
            }
            return null
        }

        internal fun resolveTargetSyncFolder(sourceFolder: String?): String {
            val trimmed = sourceFolder?.trim().orEmpty()
            return ALLOWED_SOURCE_FOLDERS.firstOrNull { it.equals(trimmed, ignoreCase = true) } ?: "YamSync"
        }
    }
}
