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
    val error: String? = null,
)

internal fun cloudMixPicker(
    mixes: List<CloudMix>, preview: Boolean, selected: String?,
) = MixPicker(
    HomeMix.CLOUD, mixes.map { it.option() }, preview, selected,
    showDefault = mixes.any { it.kind == CloudMixKind.RELATED },
    error = if (mixes.isEmpty()) "В SoundCloud пока нет персональных подборок" else null,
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
                Result.success(recommendations(seed.urn))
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
        rememberChoice(mix, null)
    }

    private suspend fun choices(mix: HomeMix, preview: Boolean) {
        val selected = selections[mix]?.id
        val menu = when (mix) {
            HomeMix.SUPER -> withContext(DispatcherIO) {
                val options = YtmDiscovery.personalMixes().filterNot { it.supermix }.map { MixOption(it.id, it.title) }
                MixPicker(mix, options, preview, selected)
            }
            HomeMix.CLOUD -> cloudMixPicker(SoundCloud.backend.mixes(), preview, selected)
            else -> return
        }
        currentCoroutineContext().ensureActive()
        picker = menu
    }

    fun choose(item: MixOption?) {
        val menu = picker ?: return
        load(menu.mix, menu.preview, option = item)
    }

    fun load(
        mix: HomeMix, preview: Boolean, choose: Boolean = false,
        option: MixOption? = selections[mix],
    ) {
        if (mix.source !in MusicServices.enabled || mix == HomeMix.WAVE) return
        cancel()
        if (!mix.signedIn(false)) {
            onMessage("Войдите в ${mix.source.label}")
            return
        }
        fun cloudMenu(message: String? = null) = MixPicker(
            mix, emptyList(), preview, selections[mix]?.id, showDefault = false, error = message,
        )
        fun failed(message: String) {
            if (mix == HomeMix.CLOUD) picker = cloudMenu(message) else onMessage(message)
        }
        if (mix == HomeMix.CLOUD && choose) picker = cloudMenu()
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
                        HomeMix.CLOUD -> {
                            val client = SoundCloud.backend
                            val songs = if (selection == null) {
                                val all = client.mixes()
                                val related = all.filter { it.kind == CloudMixKind.RELATED }
                                if (related.isEmpty()) {
                                    ensureActive()
                                    picker = cloudMixPicker(all, preview, null)
                                    return@withTimeout
                                }
                                client.personalPicks(related)
                            } else client.recommendations(selection.id)
                            SoundCloud.remember(songs)
                            songs.map { it.track }
                        }
                        HomeMix.WAVE -> return@withTimeout
                    }
                    ensureActive()
                    if (mix.source !in MusicServices.enabled) return@withTimeout
                    if (tracks.isEmpty()) {
                        failed("В подборке «${selection?.title ?: mix.title}» пока нет доступных треков")
                    } else {
                        rememberChoice(mix, selection)
                        onTracks(mix, tracks, if (preview) null else tracks.first())
                    }
                }
            } catch (_: TimeoutCancellationException) {
                if (isActive) failed("${mix.source.label} не ответил вовремя")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) failed(when {
                    mix == HomeMix.CLOUD && !mix.signedIn(false) ->
                        "SoundCloud не подтвердил вход. Обновите его в настройках аккаунта."
                    mix == HomeMix.CLOUD -> "Не удалось загрузить подборки SoundCloud. Попробуйте ещё раз или проверьте вход."
                    else -> "Не удалось загрузить «${option?.title ?: mix.title}». Проверьте подключение и вход в ${mix.source.label}."
                })
            } finally {
                if (isActive) loading = null
            }
        }
    }
}
