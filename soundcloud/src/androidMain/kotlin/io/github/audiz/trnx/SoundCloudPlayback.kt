package io.github.audiz.trnx

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Only Android's MediaDrm handles protected audio. No account cookies, offline licenses
 * or keys are passed through the shared player, file cache or download path. */
object SoundCloudPlayback {
    private val server = "https://license.media-streaming.soundcloud.cloud/playback/widevine".toHttpUrl()
    private val pending = linkedMapOf<String, String>()

    // The short-lived grant belongs to one exact signed playlist. Consume it once when
    // ExoPlayer creates its MediaItem. Bound abandoned entries when the user skips rapidly.
    @Synchronized
    internal fun authorize(url: HttpUrl, grant: String): Boolean {
        if (url.host != "playback.media-streaming.soundcloud.cloud" || !url.isHttps ||
            !url.encodedPath.startsWith("/cenc/") || grant.isBlank()) return false
        pending[url.toString()] = grant
        if (pending.size > 4) pending.remove(pending.keys.first())
        return true
    }

    @Synchronized
    internal fun clear() = pending.clear()

    @Synchronized
    fun item(url: String): MediaItem {
        val grant = pending.remove(url) ?: return MediaItem.fromUri(url)
        val license = server.newBuilder().addQueryParameter("license_token", grant).build()
        val drm = MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
            .setLicenseUri(license.toString())
            .setForceDefaultLicenseUri(true)
            .build()
        return MediaItem.Builder().setUri(url).setDrmConfiguration(drm).build()
    }
}
