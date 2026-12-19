package io.github.audiz.fckcensor

import kotlin.math.abs

/** Чистый матчинг треков против кандидатов внешних источников. */
object YtmMatcher {

    data class Candidate(
        val videoId: String,
        val title: String,
        val uploader: String,
        val durationSec: Long,
    )

    fun catalogCandidates(tracks: List<YtmCatalog.YtmTrack>): List<Candidate> =
        tracks.mapNotNull { track ->
            if (track.videoId.isBlank() || track.title.isBlank()) return@mapNotNull null
            Candidate(
                videoId = track.videoId,
                title = track.title,
                uploader = track.artistName,
                durationSec = track.durationSec,
            )
        }

    data class AudioStream(
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val contentLength: Long?,
        val userAgent: String? = null,
        val loudnessDb: Double? = null,
        val durationMs: Long? = null,
    )

    // Check edition labels before normalize() removes parentheses and brackets.
    private val editionMarkers = listOf(
        "live", "acoustic", "unplugged", "karaoke", "cover", "remix", "remake", "nightcore",
        "slow", "slowed", "sloweddown", "speed up", "sped up", "spedup", "speedup", "speeded up",
        "reverb", "reverbed", "8d", "tik tok", "tiktok", "на русском", "перевод",
        "концерт", "замедл", "ускор", "кавер", "ремикс", "реверб",
    )
    private val separator = Regex("""[^\p{L}\p{N}]+""")

    private fun editions(raw: String): Set<String> {
        val text = " " + raw.lowercase().replace('ё', 'е').replace(separator, " ") + " "
        return editionMarkers.filterTo(mutableSetOf()) { marker ->
            when (marker) {
                "замедл", "ускор", "реверб" -> " $marker" in text
                else -> " $marker " in text
            }
        }
    }
    private val UNCENSORED_MARKERS = listOf(
        "explicit", "нецензурн", "uncensored",
        "без цензуры", "18+",
    )

    // Маркеры ЦЕНЗУРНОЙ версии — действуют только в скобках: «(Clean)»,
    // «[Цензурная версия]» отбрасываем всегда, а легитимные названия вроде
    // «Censored Love» или «Clean Bandit» не страдают. Сыграть цензурную
    // копию с YouTube — то же, что оригинал Яндекса: бессмысленно.
    private val CENSORED_VERSION_MARKERS = listOf("цензурн", "censored", "clean", "запикан")

    /** Помечена ли версия кандидата как цензурная (маркер в скобках). */
    fun isCensoredVersion(title: String): Boolean {
        val lower = title.lowercase()
        return Regex("\\([^)]*\\)|\\[[^]]*]").findAll(lower).any { m ->
            !hasUncensoredMarker(m.value) && CENSORED_VERSION_MARKERS.any { marker -> marker in m.value }
        }
    }

    /** Помечена ли версия как нецензурная (explicit / без цензуры и т.п.). */
    fun hasUncensoredMarker(title: String): Boolean {
        val n = title.lowercase()
        return UNCENSORED_MARKERS.any { it in n }
    }

    fun normalize(s: String): String = s
        .lowercase()
        .replace('ё', 'е')
        .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    private fun stripUncensoredMarkers(s: String): String {
        var out = s
        for (m in UNCENSORED_MARKERS) out = out.replace(m, " ")
        return normalize(out)
    }

    fun parseDurationSec(text: String): Long {
        val parts = text.trim().split(':')
        if (parts.size !in 2..3) return 0L
        val nums = parts.map { it.toLongOrNull() ?: return 0L }
        return when (nums.size) {
            2 -> nums[0] * 60 + nums[1]
            3 -> nums[0] * 3600 + nums[1] * 60 + nums[2]
            else -> 0L
        }
    }

    /**
     * Все подходящие кандидаты, отсортированные по близости длительности.
     * [strictOnly] — только точное совпадение длительности (±4 с); иначе до ±9 с.
     * [markedOnly] — брать только версии с маркером explicit/без цензуры
     * (финальный fallback, когда обычные окна не сработали).
     * [markedLimitOverrideMs] — переопределить окно для помеченных версий.
     */
    fun pickRanked(
        title: String,
        artists: List<String>,
        durationMs: Long,
        candidates: List<Candidate>,
        strictOnly: Boolean = false,
        markedOnly: Boolean = false,
        markedLimitOverrideMs: Long? = null,
        allowEdits: Boolean = false,
    ): List<Candidate> {
        val qTitle = normalize(title)
        if (qTitle.length < 3) return emptyList()
        val requestedEditions = editions(title)
        val baseLimit = if (strictOnly) 4_000L else 9_000L
        // Версии с маркером explicit/без цензуры допускаем с большим
        // расхождением длительности: такие загрузки часто с интро/аутро
        // и отличаются от релизной длительности на 10+ секунд.
        val markedLimit = markedLimitOverrideMs ?: if (strictOnly) 12_000L else 20_000L
        val normArtists = artists.map { normalize(it) }.filter { it.isNotBlank() }

        val matched = ArrayList<Pair<Candidate, Long>>()
        for (c in candidates) {
            val marked = hasUncensoredMarker(c.title)
            if (markedOnly && !marked) continue
            if (!allowEdits && !requestedEditions.containsAll(editions(c.title))) continue
            // Цензурные версии («(Clean)», «(Цензурная версия)») отбрасываем
            // всегда: сыграть цензуру с YouTube — то же, что оригинал Яндекса.
            if (isCensoredVersion(c.title)) continue
            val cTitle = stripUncensoredMarkers(c.title)
            if (cTitle.length < 3) continue

            // Варианты названия: как есть + без префикса/суффикса артиста —
            // на YouTube официальные загрузки почти всегда «Артист - Название».
            // Наличие такого варианта дополнительно подтверждает артиста.
            // В названии совместного трека артисты часто идут группой:
            // «MACAN, Элджей — По домам». Убираем их по очереди, а не только
            // одного: иначе точное название отбрасывалось до проверки длительности.
            val variants = linkedSetOf(cTitle)
            val pending = ArrayDeque<String>()
            pending.add(cTitle)
            while (pending.isNotEmpty() && variants.size < 32) {
                val current = pending.removeFirst()
                for (na in normArtists) {
                    val withoutPrefix = if (current.startsWith(na) && current.length - na.length >= 3) {
                        current.removePrefix(na).trim()
                    } else null
                    val withoutSuffix = if (current.endsWith(na) && current.length - na.length >= 3) {
                        current.removeSuffix(na).trim()
                    } else null
                    for (variant in listOfNotNull(withoutPrefix, withoutSuffix)) {
                        if (variants.add(variant)) pending.add(variant)
                    }
                }
            }
            val artistFromTitle = variants.size > 1

            val hasExact = variants.any { it == qTitle }
            val titleOk = hasExact || variants.any { v ->
                (v.startsWith(qTitle) && v.length - qTitle.length <= 22) ||
                    (qTitle.startsWith(v) && qTitle.length - v.length <= 22) ||
                    // вхождение по границам слов — только для достаточно длинных
                    // названий (защита от коротких общих слов)
                    (qTitle.length >= 6 && wordContain(v, qTitle))
            }
            if (!titleOk) continue

            // Артист: по каналу-загрузчику или по префиксу/суффиксу в названии
            if (!artistFromTitle && !artistMatches(artists, c.uploader)) continue

            // Кандидат без длительности (Internet Archive): берём только при
            // точном совпадении названия — иначе риск подсунуть чужой файл
            if (c.durationSec <= 0 && !hasExact) continue

            val diff = if (durationMs > 0 && c.durationSec > 0)
                abs(c.durationSec * 1000 - durationMs) else 0L
            val limit = if (marked) markedLimit else baseLimit
            if (diff <= limit) matched.add(c to diff)
        }
        // Версии с маркером explicit/без цензуры получают бонус при сортировке:
        // официальные загрузки YTM почти всегда «чистые» и совпадают по
        // длительности точнее, из-за чего раньше маркер никогда не побеждал
        // (он был лишь тай-брейком). Теперь помеченная версия в пределах
        // доверительного окна выигрывает у непомеченной с чуть более точным
        // таймингом — это и есть смысл расцензурирования.
        val MARKED_BONUS_MS = 10_000L
        return matched.sortedWith(
            compareBy(
                { (it.second - if (hasUncensoredMarker(it.first.title)) MARKED_BONUS_MS else 0L).coerceAtLeast(0L) },
                { if (hasUncensoredMarker(it.first.title)) 0 else 1 },
                { it.second },
            )
        ).map { it.first }
    }

    private fun wordContain(variant: String, q: String): Boolean =
        variant.startsWith(q) || variant.endsWith(q) || " $q " in " $variant "

    /**
     * Выбор лучшего кандидата.
     * [strictOnly] — только точное совпадение длительности (±4 с); режим для
     * агрессивного фолбэка, где ложное срабатывание хуже промаха.
     */
    fun pickBest(
        title: String,
        artists: List<String>,
        durationMs: Long,
        candidates: List<Candidate>,
        strictOnly: Boolean = false,
    ): Candidate? = pickRanked(title, artists, durationMs, candidates, strictOnly).firstOrNull()

    fun artistMatches(artists: List<String>, uploader: String): Boolean {
        val nu = normalize(uploader)
        if (nu.isBlank()) return artists.isEmpty()
        for (a in artists) {
            val na = normalize(a)
            if (na.isBlank()) continue
            if (nu.contains(na) || na.contains(nu)) return true
            // Совпадение по большинству слов имени (защита от ложных
            // срабатываний на общих словах вроде «Artist» в «Another Artist»)
            val tokens = na.split(' ').filter { it.length >= 3 }
            if (tokens.isNotEmpty() && tokens.count { it in nu } * 2 > tokens.size) return true
        }
        return false
    }
}
