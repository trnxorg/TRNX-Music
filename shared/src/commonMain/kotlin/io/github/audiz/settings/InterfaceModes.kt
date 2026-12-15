package io.github.audiz.settings

import io.github.audiz.AppConfigKeys

internal const val HANDHELD_MODE = "handheld"

internal val interfaceModes = mapOf(
    "mobile" to "Мобильный",
    "desktop" to "ПК",
    "car" to "Автомобильный",
    HANDHELD_MODE to "Handheld",
)

internal fun initialInterfaceMode(saved: String?, android: Boolean): String =
    saved?.takeIf { it in interfaceModes } ?: if (android) HANDHELD_MODE else "mobile"

internal fun hasPlayerPanel(mode: String): Boolean = mode == "car" || mode == HANDHELD_MODE

internal fun homeBackdropKey(mode: String): String =
    if (mode == HANDHELD_MODE) AppConfigKeys.HANDHELD_HERO_BACKDROP_ENABLED else AppConfigKeys.HOME_HERO_BACKDROP_ENABLED

internal fun homeBackdropEnabled(mode: String, saved: String?): Boolean =
    saved?.toBooleanStrictOrNull() ?: (mode != HANDHELD_MODE)
