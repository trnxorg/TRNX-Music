package io.github.audiz.search

import androidx.compose.runtime.*
import io.github.audiz.DispatcherIO
import io.github.audiz.AppConfigKeys
import io.github.audiz.loadAppConfig
import io.github.audiz.saveAppConfig
import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmDiscovery
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.soundcloud.CloudMix
import io.github.audiz.soundcloud.CloudMixKind
import io.github.audiz.soundcloud.CloudTrack
import io.github.audiz.soundcloud.SoundCloudClient
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class MixOption(val id: String, val title: String, val group: String? = null)
private fun CloudMix.option() = MixOption(urn, title, kind.heading)
internal data class MixPicker(
    val mix: HomeMix, val items: List<MixOption>, val preview: Boolean,
    val selected: String? = null,
    val showDefault: Boolean = true,
)

/** Discover offers several related-track lists, not one radio stream. Keep each list's ranking. */
internal fun <T> interleaveRecommendations(groups: List<List<T>>, id: (T) -> String): List<T> {
    val seen = mutableSetOf<String>()
    return buildList {
        repeat(groups.maxOfOrNull { it.size } ?: 0) { i ->
            for (group in groups) if (i < group.size && seen.add(id(group[i]))) add(group[i])
        }
    }
}

private suspend fun SoundCloudClient.personalPicks(related: List<CloudMix>): List<CloudTrack> = coroutineScope {
    // Bound the cost even on accounts with many seeds. One unavailable set needn't silence the rest.
    val results = related.shuffled().take(3).map { seed ->
        async {
            try {
                Result.success(recommendations(daily = false, urn = seed.urn))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }.awaitAll()
    val groups = results.mapNotNull { it.getOrNull() }
    if (groups.isEmpty()) throw checkNotNull(results.first().exceptionOrNull())
    interleaveRecommendations(groups) { it.track.id }
}

/** A request may show a picker, a track list or start a queue. Only the latest user action wins. */
internal class HomeRecommendations(
    private val scope: CoroutineScope,
    private val fromYoutube: (YtmCatalog.YtmTrack) -> FullTrackInfo,
    private val fromDeezer: (DeezerClient.DeezerTrack) -> FullTrackInfo,
    private val onMessage: (String) -> Unit,
    private val onTracks: (HomeMix, List<FullTrackInfo>, FullTrackInfo?) -> Unit,
) {
    var loading by mutableStateOf<HomeMix?>(null)
        private set
    var picker by mutableStateOf<MixPicker?>(null)
        private set
    private val selections = mutableStateMapOf<HomeMix, MixOption>().apply {
        val raw = loadAppConfig(AppConfigKeys.HOME_MIXES)?.takeIf { it.isNotBlank() }
        if (raw != null) {
            val saved = runCatching { Json.decodeFromString<Map<String, MixOption>>(raw) }.getOrNull()
            for (mix in listOf(HomeMix.SUPER, HomeMix.CLOUD)) {
                saved?.get(mix.key)?.let { put(mix, it) }
            }
        }
    }
    var shelfMix by mutableStateOf<HomeMix?>(null)
        private set
    var shelfTracks by mutableStateOf(emptyList<FullTrackInfo>())
        private set
    private var request: Job? = null

    fun title(mix: HomeMix): String = selections[mix]?.title ?: mix.title

    private fun rememberChoice(mix: HomeMix, option: MixOption?) {
        if (selections[mix] == option) return
        if (option == null) selections.remove(mix) else selections[mix] = option
        saveAppConfig(AppConfigKeys.HOME_MIXES, Json.encodeToString(selections.mapKeys { it.key.key }))
    }

    fun cancel() {
        request?.cancel()
        loading = null
        picker = null
    }

    fun clearSelection(mix: HomeMix) {
        if (mix.source == loading?.source || mix.source == picker?.mix?.source) cancel()
        if (mix.source == SearchSource.SOUNDCLOUD) {
            shelfMix = null
            shelfTracks = emptyList()
        }
        rememberChoice(mix, null)
    }

    private suspend fun choices(mix: HomeMix, preview: Boolean) {
        val options = when (mix) {
            HomeMix.SUPER -> withContext(DispatcherIO) {
                YtmDiscovery.personalMixes().filterNot { it.supermix }.map { MixOption(it.id, it.title) }
            }
            HomeMix.CLOUD -> SoundCloud.backend.mixes().map { it.option() }
            else -> emptyList()
        }
        if (options.isEmpty() && mix != HomeMix.SUPER) onMessage("${mix.source.label} пока не вернул подборки")
        else picker = MixPicker(mix, options, preview, selections[mix]?.id)
    }

    fun choose(item: MixOption?) {
        val menu = picker ?: return
        load(menu.mix, menu.preview, option = item)
    }

    fun load(
        mix: HomeMix, preview: Boolean, choose: Boolean = false,
        option: MixOption? = selections[mix], shelf: Boolean = false,
    ) {
        if (mix.source !in MusicServices.enabled || mix == HomeMix.WAVE) return
        cancel()
        if (!mix.signedIn(false)) {
            onMessage("Войдите в ${mix.source.label}")
            return
        }
        loading = mix
        request = scope.launch {
            try {
                withTimeout(25_000) {
                    if (choose) return@withTimeout choices(mix, preview)
                    var selection = option
                    val tracks = when (mix) {
                        HomeMix.SUPER -> {
                            val direct = if (selection == null) withContext(DispatcherIO) {
                                YtmDiscovery.supermixTracks()
                            } else emptyList()
                            if (selection == null && direct.isEmpty()) {
                                val all = withContext(DispatcherIO) { YtmDiscovery.personalMixes() }
                                val found = all.firstOrNull { it.supermix }
                                if (found == null) {
                                    if (all.isEmpty()) onMessage("YouTube Music не вернул персональные миксы")
                                    else picker = MixPicker(mix, all.map { MixOption(it.id, it.title) }, preview, showDefault = false)
                                    return@withTimeout
                                }
                                selection = MixOption(found.id, found.title)
                            }
                            val selected = selection
                            withContext(DispatcherIO) {
                                (if (selected == null) direct else YtmDiscovery.mixTracks(selected.id)).map(fromYoutube)
                            }
                        }
                        HomeMix.FLOW -> withContext(DispatcherIO) { DeezerGateway.flow().map(fromDeezer) }
                        HomeMix.CLOUD, HomeMix.WEEKLY, HomeMix.DAILY -> {
                            val client = SoundCloud.backend
                            val songs = if (mix == HomeMix.CLOUD && selection == null) {
                                val all = client.mixes()
                                val related = all.filter { it.kind == CloudMixKind.RELATED }
                                if (related.isEmpty()) {
                                    if (all.isEmpty()) onMessage("В SoundCloud пока нет персональных подборок")
                                    else picker = MixPicker(mix, all.map { it.option() }, preview, showDefault = false)
                                    return@withTimeout
                                }
                                client.personalPicks(related)
                            } else client.recommendations(mix == HomeMix.DAILY, selection?.id)
                            SoundCloud.remember(songs)
                            songs.map { it.track }
                        }
                        HomeMix.WAVE -> return@withTimeout
                    }
                    ensureActive()
                    if (mix.source !in MusicServices.enabled) return@withTimeout
                    when {
                        tracks.isEmpty() -> onMessage("В подборке «${selection?.title ?: mix.title}» пока нет доступных треков")
                        shelf -> {
                            shelfMix = mix
                            shelfTracks = tracks
                        }
                        else -> {
                            rememberChoice(mix, selection)
                            onTracks(mix, tracks, if (preview) null else tracks.first())
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                onMessage("${mix.source.label} не ответил вовремя")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onMessage("Не удалось загрузить «${option?.title ?: mix.title}». Проверьте подключение и вход в ${mix.source.label}.")
            } finally {
                if (isActive) loading = null
            }
        }
    }
}
