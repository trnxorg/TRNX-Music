package io.github.audiz.api

import io.github.audiz.models.*
import io.github.audiz.network.ProxySettings

open class MusicRepository(
    val context: ApiSessionContext = ApiSessionContext(),
    val searchClient: SearchClient = SearchClient(context),
    val playlistsClient: PlaylistsClient = PlaylistsClient(context, searchClient),
    val mediaStreamClient: MediaStreamClient = MediaStreamClient(context),
    val ynisonService: YnisonService = YnisonService { context.client },
    val waveClient: WaveClient = WaveClient(context, ynisonService),
    val lyricsClient: LyricsClient = LyricsClient(context),
    val trackInfoClient: TrackInfoClient = TrackInfoClient(context) { text ->
        lyricsClient.translateText(text, targetLang = "ru")
    },
) {
    fun updateProxy(settings: ProxySettings) {
        context.updateProxy(settings)
        io.github.audiz.network.CatalogNetwork.updateProxy(settings)
    }
    fun getAccessToken(): String = context.accessToken

    fun getSessionToken(): String = context.accessToken

    fun updateAccessToken(newToken: String) {
        context.updateAccessToken(newToken)
    }

    fun updateSessionCookie(newCookie: String) {
        updateAccessToken(newCookie)
    }

    suspend fun getUserId(): String? = context.getUserId()

    suspend fun getAccountUid(): String? = context.getAccountUid()

    suspend fun getAccountPlusInfo(): PlusStatus = context.getAccountPlusInfo()

    suspend fun getLikedArtists(): List<FullArtistInfo> = playlistsClient.getLikedArtists()

    suspend fun getLikedArtistIds(): Set<Long> = playlistsClient.getLikedArtistIds()

    suspend fun likeTrack(trackIdWithAlbum: String): Boolean =
        playlistsClient.likeTrack(trackIdWithAlbum)

    suspend fun unlikeTrack(trackIdWithAlbum: String): Boolean =
        playlistsClient.unlikeTrack(trackIdWithAlbum)

    suspend fun dislikeTrack(trackIdWithAlbum: String): Boolean =
        playlistsClient.dislikeTrack(trackIdWithAlbum)

    suspend fun undislikeTrack(trackIdWithAlbum: String): Boolean =
        playlistsClient.undislikeTrack(trackIdWithAlbum)

    suspend fun searchInstant(query: String): SearchResults =
        searchClient.searchInstant(query)

    suspend fun searchSuggestions(query: String): SearchResults =
        searchClient.searchInstant(query, pageSize = 6, types = "artist,track")

    suspend fun searchFull(query: String, type: String, page: Int = 0, pageSize: Int = 50): List<TypedResult> =
        searchClient.searchFull(query, type, page, pageSize)

    suspend fun getTrackIds(artistId: String): YandexArtistTrackIdsResponse =
        searchClient.getTrackIds(artistId)

    open suspend fun getTracksDetails(trackIds: List<String>): YandexTracksDetailsResponse =
        searchClient.getTracksDetails(trackIds)

    suspend fun getLikesPlaylistUuid(): String =
        playlistsClient.getLikesPlaylistUuid()

    suspend fun getPlaylistWithTracksByUuid(uuid: String): Pair<List<String>, List<FullTrackInfo>> =
        playlistsClient.getPlaylistWithTracksByUuid(uuid)

    suspend fun getPlaylistTrackIdsByUuid(uuid: String): List<String> =
        playlistsClient.getPlaylistTrackIdsByUuid(uuid)

    suspend fun getPlaylistWithTracksByUidKind(uid: Long, kind: Long): Pair<List<String>, List<FullTrackInfo>> =
        playlistsClient.getPlaylistWithTracksByUidKind(uid, kind)

    suspend fun getAlbumWithTracks(albumId: Long): Pair<List<String>, List<FullTrackInfo>> =
        playlistsClient.getAlbumWithTracks(albumId)

    suspend fun getPlaylistTrackIds(uid: Long, kind: Long): List<String> =
        playlistsClient.getPlaylistTrackIds(uid, kind)

    suspend fun getPersonalPlaylists(): List<PersonalPlaylistItemData> =
        playlistsClient.getPersonalPlaylists()

    suspend fun getEditorialShowcase(): EditorialShowcaseData =
        playlistsClient.getEditorialShowcase()

    suspend fun getChart(chartId: String = "russia"): ChartCollection? =
        playlistsClient.getChart(chartId)

    suspend fun getUserPlaylists(): List<PlaylistInfo> =
        playlistsClient.getUserPlaylists()

    suspend fun getPlaylistDetails(uid: Long, kind: Long): YandexPlaylistDetails? =
        playlistsClient.getPlaylistDetails(uid, kind)

    suspend fun addTrackToPlaylist(kind: Long, trackId: String, albumId: Long? = null): Boolean =
        playlistsClient.addTrackToPlaylist(kind, trackId, albumId)

    suspend fun removeTrackFromPlaylist(kind: Long, trackId: String): Boolean =
        playlistsClient.removeTrackFromPlaylist(kind, trackId)

    suspend fun createPlaylist(title: String, visibility: String = "public"): PlaylistInfo? =
        playlistsClient.createPlaylist(title, visibility)

    suspend fun renamePlaylist(kind: Long, newTitle: String, uid: Long? = null): PlaylistInfo? =
        playlistsClient.renamePlaylist(kind, newTitle, uid)

    suspend fun getHistoryTrackIds(): List<String> =
        playlistsClient.getHistoryTrackIds()

    suspend fun getLatestHistoryCoverUri(): String? {
        val (inlineCover, firstTrackId) = playlistsClient.getLatestHistoryPreview()
        if (!inlineCover.isNullOrBlank()) return inlineCover
        if (firstTrackId.isNullOrBlank()) return null
        val details = getTracksDetails(listOf(firstTrackId))
        val track = details.result?.firstOrNull() ?: return null
        return track.coverUri?.takeIf { it.isNotBlank() }
    }

    open suspend fun downloadTrackAudio(
        trackId: String,
        quality: String = "1",
        customTimestamp: String? = null
    ): DownloadedTrackAudio =
        mediaStreamClient.downloadTrackAudio(trackId, quality, customTimestamp)

    suspend fun getBatchTrackDownloadInfo(
        trackIds: List<String>,
        quality: String = "1",
        customTimestamp: String? = null
    ): Map<String, BatchTrackDownloadInfo> =
        mediaStreamClient.getBatchTrackDownloadInfo(trackIds, quality, customTimestamp)

    suspend fun downloadTrackAudioFromInfo(info: BatchTrackDownloadInfo): DownloadedTrackAudio =
        mediaStreamClient.downloadTrackAudioFromInfo(info)

    /** Android reports the active Media3 session, excluding preloads and background downloads. */
    @kotlin.concurrent.Volatile
    var onPlaybackStreamMeta: ((trackId: String, meta: TrackStreamMeta) -> Unit)? = null

    open suspend fun getTrackStreamMeta(
        trackId: String,
        quality: String = "1",
        customTimestamp: String? = null
    ): TrackStreamMeta =
        mediaStreamClient.getTrackStreamMeta(trackId, quality, customTimestamp)

    suspend fun fetchEncryptedRange(
        directUrl: String,
        startByte: Long,
        endByte: Long,
        userAgent: String? = null,
    ): ByteArray = mediaStreamClient.fetchEncryptedRange(directUrl, startByte, endByte, userAgent)

    suspend fun fetchBytes(url: String): ByteArray =
        mediaStreamClient.fetchBytes(url)

    suspend fun fetchImageBytes(url: String): ByteArray? =
        mediaStreamClient.fetchImageBytes(url)

    suspend fun fetchYnisonWaveSessionId(): String? =
        waveClient.fetchYnisonWaveSessionId()

    suspend fun getWavePersonalCatalog(): WavePersonalCatalog =
        waveClient.getWavePersonalCatalog()

    val lastYnisonHost: String? get() = waveClient.lastYnisonHost

    val lastYnisonError: String? get() = waveClient.lastYnisonError

    suspend fun cloneRotorSessionRaw(waveSessionId: String): String =
        waveClient.cloneRotorSessionRaw(waveSessionId)

    fun parseRotorResponse(jsonStr: String): RotorSessionResponse =
        waveClient.parseRotorResponse(jsonStr)

    suspend fun cloneRotorSession(waveSessionId: String): RotorSessionResponse =
        waveClient.cloneRotorSession(waveSessionId)

    suspend fun createRotorSessionRaw(seeds: List<String>): String =
        waveClient.createRotorSessionRaw(seeds)

    suspend fun createRotorSession(seeds: List<String>): RotorSessionResponse =
        waveClient.createRotorSession(seeds)

    suspend fun getRotorNextTracks(
        radioSessionId: String,
        feedbacks: List<RotorFeedbackItem>,
        remainingQueue: List<String> = emptyList()
    ): RotorSessionResponse =
        waveClient.getRotorNextTracks(radioSessionId, feedbacks, remainingQueue)

    suspend fun getRotorNextTracks(
        radioSessionId: String,
        batchId: String,
        currentTrackIdWithAlbum: String,
        playedSeconds: Double,
        remainingQueue: List<String> = emptyList(),
        eventType: String = "skip"
    ): RotorSessionResponse =
        waveClient.getRotorNextTracks(
            radioSessionId = radioSessionId,
            batchId = batchId,
            currentTrackIdWithAlbum = currentTrackIdWithAlbum,
            playedSeconds = playedSeconds,
            remainingQueue = remainingQueue,
            eventType = eventType
        )

    suspend fun getRotorNextTracksRaw(
        radioSessionId: String,
        feedbacks: List<RotorFeedbackItem>,
        remainingQueue: List<String> = emptyList()
    ): String =
        waveClient.getRotorNextTracksRaw(radioSessionId, feedbacks, remainingQueue)

    suspend fun sendRotorFeedbackTrackStarted(
        radioSessionId: String,
        batchId: String,
        trackIdWithAlbum: String,
        timestamp: String = currentIsoUtcTimestamp()
    ): Boolean =
        waveClient.sendRotorFeedbackTrackStarted(radioSessionId, batchId, trackIdWithAlbum, timestamp)

    suspend fun sendPlayReport(
        trackId: String,
        albumId: String,
        radioSessionId: String,
        batchId: String,
        totalPlayedSeconds: Double,
        endPositionSeconds: Double,
        trackLengthSeconds: Double,
        startTimestamp: String,
        endTimestamp: String = currentIsoUtcTimestamp(),
        changeReason: String = "finish",
        playId: String = generatePlayUuid()
    ): Boolean =
        waveClient.sendPlayReport(
            trackId = trackId,
            albumId = albumId,
            radioSessionId = radioSessionId,
            batchId = batchId,
            totalPlayedSeconds = totalPlayedSeconds,
            endPositionSeconds = endPositionSeconds,
            trackLengthSeconds = trackLengthSeconds,
            startTimestamp = startTimestamp,
            endTimestamp = endTimestamp,
            changeReason = changeReason,
            playId = playId
        )

    suspend fun fetchTrackLyrics(
        yandexTrackId: String?,
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long = 0L,
    ): TrackLyrics? = lyricsClient.fetchOnlineLyrics(
        yandexTrackId = yandexTrackId,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
    )

    suspend fun fetchTrackLyricsVariants(
        yandexTrackId: String?,
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long = 0L,
    ): List<TrackLyrics> = lyricsClient.fetchOnlineLyricsVariants(
        yandexTrackId = yandexTrackId,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
    )

    suspend fun translateLyrics(
        lyrics: TrackLyrics,
        artist: String = "",
        title: String = "",
        targetLang: String = "ru",
    ): TrackLyrics? = lyricsClient.translateLyrics(lyrics, artist = artist, title = title, targetLang = targetLang)

    suspend fun fetchTrackExtendedInfo(
        yandexTrackId: String?,
        title: String,
        artistName: String,
        artists: List<FullArtistInfo>,
        coverUri: String?,
        durationMs: Long,
        bitrate: Int?,
        localFilePath: String?,
        playlists: List<String>,
        allowTranslation: Boolean = true,
    ): TrackExtendedInfo = trackInfoClient.fetchTrackExtendedInfo(
        yandexTrackId = yandexTrackId,
        title = title,
        artistName = artistName,
        artists = artists,
        coverUri = coverUri,
        durationMs = durationMs,
        bitrate = bitrate,
        localFilePath = localFilePath,
        playlists = playlists,
        allowTranslation = allowTranslation,
    )
}
