package io.github.audiz.ui

import io.github.audiz.models.ChartCollection
import io.github.audiz.models.PersonalPlaylistItemData
import io.github.audiz.models.PlaylistInfo

/** Блоки главного экрана, которые можно скрывать и переупорядочивать в настройках. */
enum class HomeSection(val key: String, val title: String, val description: String) {
    WAVE("wave", "Рекомендации", "Моя волна и подборки подключённых сервисов"),
    QUICK_ACCESS("quick", "Быстрый доступ", "Скачанное, Любимые, Подборки и чарты"),
    FRESH_TRACKS("fresh", "Свежие треки", "Новинки или треки выбранного плейлиста"),
    LIBRARY("library", "Медиатека, История, Устройства", "Дополнительные разделы"),
    CONTINUE("continue", "Продолжить", "Возврат к последнему плейлисту"),
    LOCAL_LIBRARY("local", "Папки и плейлисты", "Локальные папки и плейлисты"),
    NEW_RELEASES("releases", "Новые релизы", "Альбомы и синглы Яндекса и YouTube Music"),
    SOUNDCLOUD("drops", "Подборки SoundCloud", "Weekly Wave и Daily Drops");

    companion object {
        fun fromKey(key: String): HomeSection? = entries.firstOrNull { it.key == key }
    }
}

data class HomeSectionEntry(val section: HomeSection, val visible: Boolean = true)

/** Порядок и видимость блоков главной. Хранится строкой вида `wave:1,releases:0,...`. */
data class HomeLayout(val entries: List<HomeSectionEntry> = defaultEntries()) {

    val visibleSections: List<HomeSection>
        get() = entries.filter { it.visible }.map { it.section }

    fun isVisible(section: HomeSection): Boolean = entries.firstOrNull { it.section == section }?.visible ?: false

    fun withVisible(section: HomeSection, visible: Boolean): HomeLayout =
        copy(entries = entries.map { if (it.section == section) it.copy(visible = visible) else it })

    fun moved(section: HomeSection, delta: Int): HomeLayout {
        val from = entries.indexOfFirst { it.section == section }
        val to = from + delta
        if (from < 0 || to !in entries.indices) return this
        val mutable = entries.toMutableList()
        mutable.add(to, mutable.removeAt(from))
        return copy(entries = mutable)
    }

    /** Переставляет блоки в порядке [order]; блоки, отсутствующие в [order], сохраняются в конце. */
    fun reordered(order: List<HomeSection>): HomeLayout {
        val bySection = entries.associateBy { it.section }
        val head = order.mapNotNull { bySection[it] }
        val seen = head.mapTo(HashSet()) { it.section }
        return copy(entries = head + entries.filter { it.section !in seen })
    }

    fun serialize(): String = entries.joinToString(",") { "${it.section.key}:${if (it.visible) 1 else 0}" }

    companion object {
        private fun defaultEntries() = HomeSection.entries.map { HomeSectionEntry(it) }

        fun parse(raw: String?): HomeLayout {
            if (raw.isNullOrBlank()) return HomeLayout()
            val parsed = raw.split(',').mapNotNull { token ->
                val parts = token.split(':')
                val section = HomeSection.fromKey(parts.getOrNull(0)?.trim().orEmpty()) ?: return@mapNotNull null
                HomeSectionEntry(section, parts.getOrNull(1)?.trim() != "0")
            }.distinctBy { it.section }
            val known = parsed.map { it.section }.toSet()
            if (parsed.map { it.section.key } == listOf("wave", "releases", "quick", "fresh", "library", "continue", "local")) {
                val old = parsed.associateBy { it.section }
                return HomeLayout(defaultEntries().map { old[it.section] ?: it })
            }
            // Новые блоки, появившиеся после сохранения настроек, добавляем в конец.
            return HomeLayout(parsed + HomeSection.entries.filter { it !in known }.map { HomeSectionEntry(it) })
        }
    }
}

/** Источник для блока «Свежие треки» (подборки, чарты, плейлисты пользователя). */
data class HomeFreshSource(
    val key: String,
    val title: String,
    val group: String,
    val uuid: String? = null,
    val uid: Long = 0L,
    val kind: Long = 0L,
    val chartId: String? = null,
) {
    fun toPlaylistInfo(): io.github.audiz.models.PlaylistInfo = io.github.audiz.models.PlaylistInfo(
        uid = uid,
        title = title,
        trackCount = 0,
        kind = kind.takeIf { it > 0L },
        playlistUuid = uuid,
    )
}

private const val GROUP_PERSONAL = "Подборки для вас"
private const val GROUP_CHARTS = "Чарты"
private const val GROUP_EDITORIAL = "Плейлисты редакции"
private const val GROUP_USER = "Мои плейлисты"

fun buildHomeFreshSources(
    editorialPlaylists: List<PlaylistInfo>,
    editorialCharts: List<ChartCollection>,
    personalPlaylists: List<PersonalPlaylistItemData>,
    userPlaylists: List<PlaylistInfo>,
): List<HomeFreshSource> {
    val result = ArrayList<HomeFreshSource>()
    editorialPlaylists.forEach { p ->
        result += HomeFreshSource(
            key = "editorial:${p.playlistUuid ?: "${p.uid}:${p.kind}"}",
            title = p.title, group = GROUP_EDITORIAL, uuid = p.playlistUuid, uid = p.uid, kind = p.kind ?: 0L,
        )
    }
    editorialCharts.forEach { chart ->
        result += HomeFreshSource(
            key = "chart:${chart.chartId}", title = chart.title, group = GROUP_CHARTS,
            uuid = chart.playlistUuid.ifBlank { null }, uid = chart.uid, kind = chart.kind, chartId = chart.chartId,
        )
    }
    personalPlaylists.forEach { item ->
        val info = item.playlist?.takeIf { it.canOpen } ?: return@forEach
        result += HomeFreshSource(
            key = "personal:${info.stableKey}", title = item.displayTitle, group = GROUP_PERSONAL,
            uuid = info.playlistUuid.ifBlank { null }, uid = info.uid, kind = info.kind,
        )
    }
    userPlaylists.forEach { p ->
        result += HomeFreshSource(
            key = "user:${p.playlistUuid ?: "${p.uid}:${p.kind}"}",
            title = p.title, group = GROUP_USER, uuid = p.playlistUuid, uid = p.uid, kind = p.kind ?: 0L,
        )
    }
    return result
}
