package io.github.audiz.models

data class DownloadedTrackAudio(
    val result: ByteArray,
    val type: String,
    val bitrate: Int? = null,
    val loudnessDb: Double? = null
) {
    val audioBytes: ByteArray get() = result
    val codec: String get() = type

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DownloadedTrackAudio) return false
        if (!result.contentEquals(other.result)) return false
        if (type != other.type) return false
        if (bitrate != other.bitrate) return false
        if (loudnessDb != other.loudnessDb) return false
        return true
    }

    override fun hashCode(): Int {
        var res = result.contentHashCode()
        res = 31 * res + type.hashCode()
        res = 31 * res + (bitrate ?: 0)
        res = 31 * res + (loudnessDb?.hashCode() ?: 0)
        return res
    }
}

@kotlinx.serialization.Serializable
data class BatchTrackDownloadInfo(
    val trackId: String,
    val codec: String,
    val bitrate: Int? = null,
    val key: String,
    val url: String,
    val realId: String? = null
)

@kotlinx.serialization.Serializable
data class BatchDownloadResponse(
    val downloadInfos: List<BatchTrackDownloadInfo> = emptyList()
)
