package io.github.audiz.player

import io.github.audiz.TrackPlaySource
import io.github.audiz.models.FullTrackInfo

interface WavePlaybackBridge {
    val isWaveMode: Boolean

    val waveTracks: List<FullTrackInfo>

    val waveCurrentIndex: Int

    fun playWaveTrack(index: Int = 0, source: TrackPlaySource = TrackPlaySource.PLAY, crossfadeMs: Long = 0L)

    fun playNextWaveTrack(crossfadeMs: Long = 0L, source: TrackPlaySource = TrackPlaySource.NEXT)

    fun playPrevWaveTrack()

    fun onWaveTrackFinished(crossfadeMs: Long = 0L)

    fun onWaveTrackFailed(crossfadeMs: Long) = playNextWaveTrack(crossfadeMs, TrackPlaySource.PLAY)

    /** Учёт завершения текущего трека Волны без перехода (следующим играет трек из очереди «Далее») */
    fun reportWaveTrackFinished(trackId: String?) {}

    /** Вызывается при достижении порога уверенного прослушивания (65%), чтобы заранее зафиксировать вайб и пересобрать хвост. */
    fun onWaveTrackListenMilestone(trackId: String, listenedMs: Long, durationMs: Long) {}

    fun loadInitialWave(autoPlay: Boolean = false, source: TrackPlaySource = TrackPlaySource.PLAY)

    /** Возобновление или запуск текущей/тематической Волны без сброса стиля */
    fun resumeOrLoadWave(autoPlay: Boolean = true, source: TrackPlaySource = TrackPlaySource.PLAY)

    fun getNextWaveTrackCandidate(): FullTrackInfo?

    fun getForwardWaveTrackCandidate(): FullTrackInfo? = null

    fun getPreviousWaveTrackCandidate(): FullTrackInfo? = null

    fun getWavePlaybackHistory(): List<FullTrackInfo> = emptyList()

    fun isRecentWaveRepeat(track: FullTrackInfo): Boolean = false

    fun onTrackIdResolved(originalTrackId: String, resolvedTrackId: String) {}
}
