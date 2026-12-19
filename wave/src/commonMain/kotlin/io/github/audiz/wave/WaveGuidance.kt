package io.github.audiz.wave

import io.github.audiz.models.FullTrackInfo

/** Optional input from a prompt. The ranking engine has no network or model dependency. */
data class WaveGuidance(
    val prompt: String? = null,
    val resolvedSeeds: List<FullTrackInfo> = emptyList(),
    val recoverySeeds: List<FullTrackInfo> = emptyList(),
    val preferGenres: List<String> = emptyList(),
    val avoidGenres: List<String> = emptyList(),
    val yearRange: List<Int> = emptyList(),
    val singleArtist: Boolean = false,
    val searchArtist: suspend (String) -> List<FullTrackInfo> = { emptyList() },
    val select: suspend (List<FullTrackInfo>, OurWaveSessionSnapshot, Set<String>, Boolean, Boolean) -> WaveSelection?,
)

data class WaveSelection(val tracks: List<FullTrackInfo>, val pickedTrackIds: Set<String>)
