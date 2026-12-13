package io.github.audiz.core

/** iOS использует переносимый алгоритм, проверенный против прежней нативной библиотеки. */
actual class NativeTrackSigner actual constructor() {
    actual fun signTrackUrl(trackId: String, quality: String, timestamp: String?): String? {
        val ts = timestamp ?: (currentTimeMillis() / 1000L).toString()
        return PortableYandexTrackSigner.signTrackUrl(trackId, quality, ts)
    }

    actual fun signBatchUrl(trackIds: String, quality: String, timestamp: String?): String? {
        val ts = timestamp ?: (currentTimeMillis() / 1000L).toString()
        return PortableYandexTrackSigner.signBatchUrl(trackIds, quality, ts)
    }
}
