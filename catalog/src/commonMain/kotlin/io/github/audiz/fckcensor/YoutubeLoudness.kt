package io.github.audiz.fckcensor

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Positive dB means louder than the target. Some clients only return absolute LKFS. */
internal fun youtubeLoudnessDb(response: JsonObject, format: JsonObject? = null): Double? {
    fun JsonObject.number(field: String) =
        (get(field) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    format?.number("loudnessDb")?.let { return it }
    val config = (response["playerConfig"] as? JsonObject)?.get("audioConfig") as? JsonObject ?: return null
    config.number("loudnessDb")?.let { return it }
    val absolute = config.number("trackAbsoluteLoudnessLkfs") ?: config.number("perceptualLoudnessDb") ?: return null
    return (absolute - (config.number("loudnessTargetLkfs") ?: -14.0)).takeIf { it.isFinite() }
}
