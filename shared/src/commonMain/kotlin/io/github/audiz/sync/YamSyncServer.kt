package io.github.audiz.sync

import io.github.audiz.models.YamSyncDevice
import io.github.audiz.models.YamSyncManifest
import io.github.audiz.models.YamSyncMergePayload
import io.github.audiz.models.YamSyncWaveProfilePayload

expect class YamSyncServer(
    initialPort: Int = 43594,
    token: String,
    localDevice: YamSyncDevice,
    getManifest: () -> YamSyncManifest,
    resolveFilePath: (fileName: String, checksum: String) -> String?,
    onMergeReceived: (YamSyncMergePayload) -> Unit,
    onClientConnected: (YamSyncDevice) -> Unit,
    onManifestReceived: ((YamSyncManifest) -> Unit)? = null,
    onClientDisconnected: (() -> Unit)? = null,
    onWaveProfileExchange: ((YamSyncWaveProfilePayload) -> YamSyncWaveProfilePayload?)? = null,
) {
    val port: Int
    val isRunning: Boolean

    /** Запустить сервер. Возвращает реально назначенный порт */
    fun start(): Int

    fun stop()
}
