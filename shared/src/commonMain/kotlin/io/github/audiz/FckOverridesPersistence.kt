package io.github.audiz

import io.github.audiz.fckcensor.YtmFallback
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Персистентность ручного выбора источника аудио ([YtmFallback] оверрайды):
 * выбранный в меню трека источник переживает полное закрытие приложения.
 * Формат: JSON-объект { trackId: videoId | "orig" } в штатном конфиге.
 */
object FckOverridesPersistence {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @kotlin.concurrent.Volatile
    private var initialized = false

    internal var onSelection: ((String, String?) -> Unit)? = null

    /** Вызывать при старте плеера: поднять сохранённые оверрайды и подписаться. */
    fun init() {
        if (initialized) return
        initialized = true
        try {
            loadAppConfig(AppConfigKeys.FCK_SOURCE_OVERRIDES)?.let { raw ->
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@let
                val saved = HashMap<String, String>()
                for (entry in obj.entries) {
                    val prim = entry.value as? JsonPrimitive ?: continue
                    saved[entry.key] = prim.content
                }
                if (saved.isNotEmpty()) {
                    YtmFallback.loadOverrides(saved)
                }
            }
        } catch (e: Exception) {
            // повреждённое хранилище — начинаем с чистого листа
        }
        YtmFallback.onOverrideChanged = { key, value ->
            persist()
            onSelection?.invoke(key, value)
        }
    }

    private fun persist() {
        try {
            val snapshot = YtmFallback.overrideSnapshot()
            val text = if (snapshot.isEmpty()) "" else
                JsonObject(snapshot.mapValues { (_, v) -> JsonPrimitive(v) }).toString()
            saveAppConfig(AppConfigKeys.FCK_SOURCE_OVERRIDES, text)
        } catch (e: Exception) {
            // запоминание лучшего из возможного: молча пропускаем сбой записи
        }
    }
}
