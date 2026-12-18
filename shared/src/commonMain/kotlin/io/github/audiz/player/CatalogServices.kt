package io.github.audiz.player

import io.github.audiz.AppConfigKeys
import io.github.audiz.DeezerLikesStore
import io.github.audiz.YtmLikesStore
import io.github.audiz.api.MusicRepository
import io.github.audiz.currentTimeMillis
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.FckCensorStore
import io.github.audiz.fckcensor.UncensorSources
import io.github.audiz.fckcensor.YmLibertyStore
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmDeviceAuth
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.loadAppConfig
import io.github.audiz.saveAppConfig
import androidx.compose.runtime.snapshotFlow
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SearchSource
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun startCatalogServices(scope: CoroutineScope, repository: MusicRepository) {
    installYouTubeAccount()
    DeezerLikesStore.init()
    YtmLikesStore.init()
    YtmFallback.cacheStore = object : YtmFallback.CacheStore {
        override fun loadRaw(): String? = loadAppConfig(AppConfigKeys.YTM_RESOLVE_CACHE)
        override fun saveRaw(raw: String) = saveAppConfig(AppConfigKeys.YTM_RESOLVE_CACHE, raw)
    }
    DeezerGateway.sessionStore = object : DeezerGateway.SessionStore {
        override fun load(): String? = loadAppConfig(AppConfigKeys.DZ_ARL)
        override fun save(arl: String?) {
            saveAppConfig(AppConfigKeys.DZ_ARL, arl.orEmpty())
        }
    }
    scope.launch {
        snapshotFlow { SearchSource.DEEZER in MusicServices.current }.collectLatest { enabled ->
            if (enabled) coroutineScope {
                launch { runCatching { DeezerGateway.restoreSession() } }
                launch { runCatching { DeezerLikesStore.repairBlankMetadata() } }
                launch { runCatching { DeezerLikesStore.repairBlankArtistPictures() } }
            }
        }
    }
    if (SearchSource.YOUTUBE_MUSIC in MusicServices.current || SearchSource.YOUTUBE_VIDEO in MusicServices.current)
        UncensorSources.startListRefresh(scope)
    startCommunityDatabases(scope, repository)
}

private fun installYouTubeAccount() {
    YtmCatalog.cookieProvider = {
        loadAppConfig(AppConfigKeys.YTM_COOKIE)?.takeIf { it.isNotBlank() }
    }
    YtmCatalog.tokenAvailable = {
        !loadAppConfig(AppConfigKeys.YTM_REFRESH_TOKEN).isNullOrBlank()
    }
    YtmCatalog.tokenProvider = tokenProvider@{
        val refresh = loadAppConfig(AppConfigKeys.YTM_REFRESH_TOKEN)
            ?.takeIf { it.isNotBlank() } ?: return@tokenProvider null
        val access = loadAppConfig(AppConfigKeys.YTM_ACCESS_TOKEN)
            ?.takeIf { it.isNotBlank() }
        val expiresAt = loadAppConfig(AppConfigKeys.YTM_TOKEN_EXPIRES_AT)?.toLongOrNull() ?: 0L
        if (access != null && currentTimeMillis() < expiresAt - 60_000L) {
            return@tokenProvider access
        }
        val t = try {
            YtmDeviceAuth.refresh(refresh)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@tokenProvider null
        saveAppConfig(AppConfigKeys.YTM_ACCESS_TOKEN, t.accessToken)
        saveAppConfig(
            AppConfigKeys.YTM_TOKEN_EXPIRES_AT,
            ((currentTimeMillis() / 1000L + t.expiresInSec) * 1000L).toString(),
        )
        t.accessToken
    }
}

private fun startCommunityDatabases(scope: CoroutineScope, repository: MusicRepository) {
    FckCensorStore.init(
        getBytes = { url -> repository.fetchBytes(url) },
        cache = object : FckCensorStore.FckCensorCache {
            override suspend fun read(): ByteArray? =
                loadAppConfig(AppConfigKeys.FCK_LIST_CACHE)?.takeIf { it.isNotBlank() }?.encodeToByteArray()

            override suspend fun write(bytes: ByteArray) {
                saveAppConfig(AppConfigKeys.FCK_LIST_CACHE, bytes.decodeToString())
            }
        },
    )
    FckCensorStore.startAutoRefresh(scope)
    YmLibertyStore.cacheStore = object : YmLibertyStore.CacheStore {
        override fun loadRaw(): String? = loadAppConfig(AppConfigKeys.YM_LIBERTY_LIST_CACHE)
        override fun saveRaw(raw: String) = saveAppConfig(AppConfigKeys.YM_LIBERTY_LIST_CACHE, raw)
    }
    YmLibertyStore.startAutoRefresh(scope)
}
