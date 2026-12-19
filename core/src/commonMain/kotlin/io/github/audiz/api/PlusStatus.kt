package io.github.audiz.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.time.Clock
import kotlin.time.Instant

/** Display only. The streaming API decides whether a particular track is playable. */
enum class PlusStatus { ACTIVE, INACTIVE, FULL_TRACKS, UNKNOWN, SIGN_IN_REQUIRED, UNAVAILABLE }

private fun JsonElement?.flag() = (this as? JsonPrimitive)?.booleanOrNull

private fun JsonElement?.instant(): Instant? {
    val value = (this as? JsonPrimitive)?.contentOrNull ?: return null
    return try {
        Instant.parse(value)
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal fun parsePlusStatus(body: JsonElement): PlusStatus {
    val result = (body as? JsonObject)?.get("result") as? JsonObject ?: return PlusStatus.UNKNOWN
    val account = result["account"] as? JsonObject ?: return PlusStatus.UNKNOWN
    val uid = (account["uid"] as? JsonPrimitive)?.longOrNull
    if (uid == null || uid <= 0) return PlusStatus.UNKNOWN

    val hasPlus = (result["plus"] as? JsonObject)?.get("hasPlus").flag()
    if (hasPlus == true) return PlusStatus.ACTIVE

    // Both the payer and a family member can have a dated product. Neither the
    // family role nor a past subscription by itself establishes current access.
    val now = account["now"].instant() ?: Clock.System.now()
    val subscription = result["subscription"] as? JsonObject
    for (field in listOf("autoRenewable", "familyAutoRenewable")) {
        val entries = subscription?.get(field) as? JsonArray ?: continue
        for (entry in entries.filterIsInstance<JsonObject>()) {
            val product = entry["product"] as? JsonObject ?: continue
            if (product["plus"].flag() != true || entry["finished"].flag() == true) continue
            val expires = entry["expires"].instant() ?: continue
            if (expires > now) return PlusStatus.ACTIVE
        }
    }

    // Music permissions can be issued independently of Plus. Ignore default
    // and radio-only permissions, including play-radio-full-tracks.
    val permissions = result["permissions"] as? JsonObject
    val values = permissions?.get("values") as? JsonArray
    val until = permissions?.get("until")
    if (values?.contains(JsonPrimitive("play-full-tracks")) == true &&
        (until == null || until.instant()?.let { it > now } == true)
    ) return PlusStatus.FULL_TRACKS

    return if (hasPlus == false) PlusStatus.INACTIVE else PlusStatus.UNKNOWN
}
