package io.github.audiz.fckcensor

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Модели открытого списка подмен FckCensorData (list_v2.json).
 * Формат: Hazzz895/FckCensorData. Ключи карт — реальные ID сущностей Яндекса.
 * Все поля опциональны: отсутствие поля = «не подменяем».
 */
@Serializable
data class FckCensorRemoteList(
    val sources: List<FckCensorSource> = emptyList(),
)

@Serializable
data class FckCensorSource(
    /** Диапазон версий модуля, для которого источник актуален, например ">=2.0.0". null = всегда. */
    val supportedVersions: String? = null,
    val tracks: Map<String, FckCensorTrackPatch> = emptyMap(),
    val albums: Map<String, FckCensorAlbumPatch> = emptyMap(),
    val artists: Map<String, FckCensorArtistPatch> = emptyMap(),
    val artistsInsertions: Map<String, JsonObject> = emptyMap(), // формат вне MVP
    val tracksStorages: List<FckCensorTracksStorage> = emptyList(),
)

@Serializable
data class FckCensorTrackPatch(
    val title: String? = null,
    val version: String? = null,
    val coverUri: String? = null,
    val durationMs: Long? = null,
    val available: Boolean? = null,
    val artists: List<FckArtistRef> = emptyList(), // пустой список = не трогаем
)

@Serializable
data class FckCensorAlbumPatch(
    val title: String? = null,
    val coverUri: String? = null,
    // volumes: трек-лист по дискам (восстановление удалённых треков) — вне MVP, парсим «на будущее»
    val volumes: List<List<FckAlbumTrackRef>>? = null,
)

@Serializable
data class FckCensorArtistPatch(
    val name: String? = null,
    val coverUri: String? = null,
)

@Serializable
data class FckArtistRef(
    val id: Long? = null,
    val name: String,
)

@Serializable
data class FckAlbumTrackRef(
    val id: Long,
    val title: String? = null,
)

@Serializable
data class FckCensorTracksStorage(
    /** Шаблон URL файла замены; %% заменяется на ID трека. */
    val urlTemplate: String? = null,
    /** Треки с заменённым аудио: число либо объект {id, durationMs}. */
    val trackIds: List<FckStorageTrack> = emptyList(),
    /** Расширенный формат: id трека -> {url?, durationMs?}. */
    val tracks: Map<String, FckStorageReplacement> = emptyMap(),
)

/** Элемент trackIds: принимает и `138629224`, и `{"id": 138629224, "durationMs": 134034}`. */
@Serializable(with = FckStorageTrackSerializer::class)
data class FckStorageTrack(
    val id: Long,
    val durationMs: Long? = null,
)

object FckStorageTrackSerializer : KSerializer<FckStorageTrack> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("FckStorageTrack")

    override fun serialize(encoder: Encoder, value: FckStorageTrack) {
        val output = encoder as? JsonEncoder ?: error("FckStorageTrack поддерживает только JSON")
        output.encodeJsonElement(buildJsonObject {
            put("id", value.id)
            value.durationMs?.let { put("durationMs", it) }
        })
    }

    override fun deserialize(decoder: Decoder): FckStorageTrack {
        val input = decoder as? JsonDecoder ?: error("FckStorageTrack поддерживает только JSON")
        return when (val el = input.decodeJsonElement()) {
            is JsonPrimitive -> FckStorageTrack(
                id = el.jsonPrimitive.content.substringBefore(':').toLongOrNull()
                    ?: error("FckStorageTrack: нечисловой id '${el.jsonPrimitive.content}'"),
                durationMs = null,
            )
            is JsonObject -> FckStorageTrack(
                id = el["id"]?.jsonPrimitive?.content?.substringBefore(':')?.toLongOrNull()
                    ?: error("FckStorageTrack: нет поля id"),
                durationMs = el["durationMs"]?.jsonPrimitive?.longOrNull,
            )
            else -> error("FckStorageTrack: неожиданный формат элемента trackIds")
        }
    }
}

/**
 * Значение storage.tracks: объект {url?, durationMs?} ИЛИ голое число/строка —
 * ID (или хвост шаблона) подменного аудио, подставляемый в urlTemplate.
 * Число сохраняется в [url] строкой; разрешение по шаблону — в FckCensorStore.
 */
@Serializable(with = FckStorageReplacementSerializer::class)
data class FckStorageReplacement(
    val url: String? = null,
    val durationMs: Long? = null,
)

object FckStorageReplacementSerializer : KSerializer<FckStorageReplacement> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("FckStorageReplacement")

    override fun serialize(encoder: Encoder, value: FckStorageReplacement) {
        val output = encoder as? JsonEncoder ?: error("FckStorageReplacement поддерживает только JSON")
        output.encodeJsonElement(buildJsonObject {
            value.url?.let { put("url", it) }
            value.durationMs?.let { put("durationMs", it) }
        })
    }

    override fun deserialize(decoder: Decoder): FckStorageReplacement {
        val input = decoder as? JsonDecoder ?: error("FckStorageReplacement поддерживает только JSON")
        return when (val el = input.decodeJsonElement()) {
            is JsonPrimitive -> FckStorageReplacement(url = el.jsonPrimitive.content)
            is JsonObject -> FckStorageReplacement(
                url = el["url"]?.jsonPrimitive?.content,
                durationMs = el["durationMs"]?.jsonPrimitive?.longOrNull,
            )
            else -> error("FckStorageReplacement: неожиданный формат значения")
        }
    }
}

/** Итоговая подмена аудио одного трека. */
data class FckAudioReplacement(
    val url: String,
    val durationMs: Long?,
)
