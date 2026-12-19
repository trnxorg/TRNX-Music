package io.github.audiz.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.roundToInt

enum class AppAccentColor(
    val key: String,
    val title: String,
    val dativeTitle: String,
    val previewColor: Color,
    val primaryDark: Color,
    val onPrimaryDark: Color,
    val primaryContainerDark: Color,
    val onPrimaryContainerDark: Color,
    val primaryLight: Color,
    val onPrimaryLight: Color,
    val primaryContainerLight: Color,
    val onPrimaryContainerLight: Color
) {
    PURPLE(
        key = "purple",
        title = "Фиолетовый",
        dativeTitle = "фиолетовому",
        previewColor = Color(0xFFD0BCFF),
        primaryDark = Color(0xFFD0BCFF),
        onPrimaryDark = Color(0xFF381E72),
        primaryContainerDark = Color(0xFF4F378B),
        onPrimaryContainerDark = Color(0xFFEADDFF),
        primaryLight = Color(0xFF6750A4),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFEADDFF),
        onPrimaryContainerLight = Color(0xFF21005D)
    ),
    INDIGO(
        key = "indigo",
        title = "Индиго",
        dativeTitle = "индиго",
        previewColor = Color(0xFF818CF8),
        primaryDark = Color(0xFF818CF8),
        onPrimaryDark = Color(0xFF1E1B4B),
        primaryContainerDark = Color(0xFF3730A3),
        onPrimaryContainerDark = Color(0xFFE0E7FF),
        primaryLight = Color(0xFF4F46E5),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFE0E7FF),
        onPrimaryContainerLight = Color(0xFF1E1B4B)
    ),
    CYAN(
        key = "cyan",
        title = "Лазурный",
        dativeTitle = "лазурному",
        previewColor = Color(0xFF38BDF8),
        primaryDark = Color(0xFF38BDF8),
        onPrimaryDark = Color(0xFF00354A),
        primaryContainerDark = Color(0xFF004D6A),
        onPrimaryContainerDark = Color(0xFFBAE6FD),
        primaryLight = Color(0xFF0284C7),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFE0F2FE),
        onPrimaryContainerLight = Color(0xFF001E2B)
    ),
    TEAL(
        key = "teal",
        title = "Бирюзовый",
        dativeTitle = "бирюзовому",
        previewColor = Color(0xFF2DD4BF),
        primaryDark = Color(0xFF2DD4BF),
        onPrimaryDark = Color(0xFF042F2E),
        primaryContainerDark = Color(0xFF115E59),
        onPrimaryContainerDark = Color(0xFFCCFBF1),
        primaryLight = Color(0xFF0D9488),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFCCFBF1),
        onPrimaryContainerLight = Color(0xFF042F2E)
    ),
    EMERALD(
        key = "emerald",
        title = "Изумруд",
        dativeTitle = "изумруду",
        previewColor = Color(0xFF2DD881),
        primaryDark = Color(0xFF2DD881),
        onPrimaryDark = Color(0xFF00381E),
        primaryContainerDark = Color(0xFF00522E),
        onPrimaryContainerDark = Color(0xFF67F8A7),
        primaryLight = Color(0xFF059669),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFA7F3D0),
        onPrimaryContainerLight = Color(0xFF002111)
    ),
    LIME(
        key = "lime",
        title = "Лайм",
        dativeTitle = "лайму",
        previewColor = Color(0xFFA3E635),
        primaryDark = Color(0xFFA3E635),
        onPrimaryDark = Color(0xFF1A2E05),
        primaryContainerDark = Color(0xFF3F6212),
        onPrimaryContainerDark = Color(0xFFECFCCB),
        primaryLight = Color(0xFF65A30D),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFECFCCB),
        onPrimaryContainerLight = Color(0xFF1A2E05)
    ),
    YANDEX(
        key = "yandex",
        title = "Жёлтый",
        dativeTitle = "жёлтому",
        previewColor = Color(0xFFFFCC00),
        primaryDark = Color(0xFFFFCC00),
        onPrimaryDark = Color(0xFF241A00),
        primaryContainerDark = Color(0xFF574300),
        onPrimaryContainerDark = Color(0xFFFFE088),
        primaryLight = Color(0xFFE6A100),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFFFE799),
        onPrimaryContainerLight = Color(0xFF2E2000)
    ),
    ORANGE(
        key = "orange",
        title = "Оранжевый",
        dativeTitle = "оранжевому",
        previewColor = Color(0xFFFB923C),
        primaryDark = Color(0xFFFB923C),
        onPrimaryDark = Color(0xFF4E1D00),
        primaryContainerDark = Color(0xFF712D00),
        onPrimaryContainerDark = Color(0xFFFFDCC5),
        primaryLight = Color(0xFFEA580C),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFFFEDD5),
        onPrimaryContainerLight = Color(0xFF381000)
    ),
    CORAL(
        key = "coral",
        title = "Коралл",
        dativeTitle = "кораллу",
        previewColor = Color(0xFFFB7185),
        primaryDark = Color(0xFFFB7185),
        onPrimaryDark = Color(0xFF4C0018),
        primaryContainerDark = Color(0xFF700027),
        onPrimaryContainerDark = Color(0xFFFFD9DF),
        primaryLight = Color(0xFFE11D48),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFFFE4E6),
        onPrimaryContainerLight = Color(0xFF3B0011)
    ),
    PINK(
        key = "pink",
        title = "Розовый",
        dativeTitle = "розовому",
        previewColor = Color(0xFFF472B6),
        primaryDark = Color(0xFFF472B6),
        onPrimaryDark = Color(0xFF500724),
        primaryContainerDark = Color(0xFF9D174D),
        onPrimaryContainerDark = Color(0xFFFCE7F3),
        primaryLight = Color(0xFFDB2777),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFFCE7F3),
        onPrimaryContainerLight = Color(0xFF500724)
    ),
    FUCHSIA(
        key = "fuchsia",
        title = "Пурпурный",
        dativeTitle = "пурпурному",
        previewColor = Color(0xFFE879F9),
        primaryDark = Color(0xFFE879F9),
        onPrimaryDark = Color(0xFF4A044E),
        primaryContainerDark = Color(0xFF86198F),
        onPrimaryContainerDark = Color(0xFFFAE8FF),
        primaryLight = Color(0xFFC026D3),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFFAE8FF),
        onPrimaryContainerLight = Color(0xFF4A044E)
    ),
    SILVER(
        key = "silver",
        title = "Серебро",
        dativeTitle = "серебру",
        previewColor = Color(0xFF94A3B8),
        primaryDark = Color(0xFF94A3B8),
        onPrimaryDark = Color(0xFF0F172A),
        primaryContainerDark = Color(0xFF334155),
        onPrimaryContainerDark = Color(0xFFF1F5F9),
        primaryLight = Color(0xFF475569),
        onPrimaryLight = Color(0xFFFFFFFF),
        primaryContainerLight = Color(0xFFE2E8F0),
        onPrimaryContainerLight = Color(0xFF0F172A)
    );

    companion object {
        fun fromKey(key: String): AppAccentColor {
            // «Рубин» был объединён с «Кораллом» (слишком близкие оттенки)
            val normalized = if (key.equals("ruby", ignoreCase = true)) "coral" else key
            return entries.firstOrNull { it.key.equals(normalized, ignoreCase = true) } ?: PURPLE
        }
    }
}

enum class AppBackgroundColor(
    val key: String, val title: String, val dark: Color, val light: Color,
) {
    THEME("theme", "По теме", darkColorScheme().background, lightColorScheme().background),
    MONO("mono", "Чёрный", Color.Black, Color.White),
    GRAPHITE("graphite", "Графит", Color(0xFF202327), Color(0xFFE6E9ED)),
    OCEAN("ocean", "Океан", Color(0xFF0B2038), Color(0xFFDCEEFF)),
    PINE("pine", "Хвоя", Color(0xFF092C24), Color(0xFFDAF3E8)),
    PLUM("plum", "Слива", Color(0xFF2A173A), Color(0xFFF0E3FC)),
    CHERRY("cherry", "Вишня", Color(0xFF381423), Color(0xFFFFE1EB)),
    COFFEE("coffee", "Кофе", Color(0xFF2F211A), Color(0xFFF7E9DB));

    fun color(isDark: Boolean) = if (isDark) dark else light
    fun label(isDark: Boolean) = if (this == MONO && !isDark) "Белый" else title

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.key == key } ?: MONO
    }
}

/** Максимальная доля смешивания с чёрным/белым на краях полосы яркости. */
private const val MAX_SHADE_MIX = 0.6f

/** Максимальная доля сдвига хроматического акцента к соседнему оттенку в палитре. */
private const val MAX_TONE_MIX = 0.85f

/** Максимальная доля подкрашивания «Серебра» к холодному или тёплому тону. */
private const val MAX_SILVER_TONE_MIX = 0.30f

private val chromaticAccents: List<AppAccentColor> by lazy {
    AppAccentColor.entries.filter { it != AppAccentColor.SILVER }
}

private fun AppAccentColor.toneTarget(tone: Float): AppAccentColor {
    if (this == AppAccentColor.SILVER) {
        return if (tone < 0f) AppAccentColor.CYAN else AppAccentColor.ORANGE
    }
    val list = chromaticAccents
    val index = list.indexOf(this).coerceAtLeast(0)
    val step = if (tone < 0f) -1 else 1
    return list[(index + step + list.size) % list.size]
}

private fun AppAccentColor.toneMixFraction(tone: Float): Float {
    val maxMix = if (this == AppAccentColor.SILVER) MAX_SILVER_TONE_MIX else MAX_TONE_MIX
    return abs(tone).coerceIn(0f, 1f) * maxMix
}

/** Текстовое описание текущего сдвига оттенка для заголовка полосы подстройки. */
fun AppAccentColor.toneLabel(tone: Float): String {
    val percent = if (tone.isFinite()) (tone * 100f).roundToInt() else 0
    if (percent == 0) return "Оттенок · исходный"
    if (this == AppAccentColor.SILVER) {
        val dir = if (percent < 0) "Холоднее" else "Теплее"
        return "$dir · ${abs(percent)}%"
    }
    return "Ближе к ${toneTarget(percent.toFloat()).dativeTitle} · ${abs(percent)}%"
}

private fun Color.toHsv(): Triple<Float, Float, Float> {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val delta = max - min
    val hue = when {
        delta <= 1e-6f -> 0f
        max == red -> 60f * (((green - blue) / delta) % 6f)
        max == green -> 60f * (((blue - red) / delta) + 2f)
        else -> 60f * (((red - green) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val saturation = if (max <= 1e-6f) 0f else delta / max
    return Triple(hue, saturation, max)
}

private fun lerpHsv(from: Color, to: Color, t: Float): Color {
    if (t <= 0f) return from
    if (t >= 1f) return to
    val (h1, s1, v1) = from.toHsv()
    val (h2, s2, v2) = to.toHsv()
    val dh = ((h2 - h1 + 540f) % 360f) - 180f
    val h = ((h1 + t * dh) % 360f).let { raw ->
        val wrapped = if (raw < 0f) raw + 360f else raw
        if (wrapped >= 360f) 0f else wrapped
    }
    return Color.hsv(
        hue = h,
        saturation = (s1 + (s2 - s1) * t).coerceIn(0f, 1f),
        value = (v1 + (v2 - v1) * t).coerceIn(0f, 1f),
    )
}

internal fun Color.shiftAccentHue(degrees: Float = -90f): Color {
    val (h, s, v) = toHsv()
    if (s < 0.08f) {
        return Color.hsv(
            hue = 38f,
            saturation = 0.45f,
            value = v.coerceIn(0.45f, 0.88f),
            alpha = alpha,
        )
    }
    val shiftedHue = ((h + degrees) % 360f).let { raw ->
        val wrapped = if (raw < 0f) raw + 360f else raw
        if (wrapped >= 360f) 0f else wrapped
    }
    return Color.hsv(
        hue = shiftedHue,
        saturation = (s * 0.85f).coerceIn(0.32f, 0.82f),
        value = v.coerceIn(0.42f, 0.94f),
        alpha = alpha,
    )
}

private fun AppAccentColor.mixToneColor(base: Color, target: Color, tone: Float): Color {
    if (!tone.isFinite() || abs(tone) < 1e-4f) return base
    val fraction = toneMixFraction(tone)
    return if (this == AppAccentColor.SILVER) {
        lerp(base, target, fraction)
    } else {
        lerpHsv(base, target, fraction)
    }
}

/** Цвет превью акцента с учётом сдвига оттенка [tone] и яркости [shade]. */
fun AppAccentColor.previewColorWith(tone: Float, shade: Float): Color {
    val toned = if (!tone.isFinite() || abs(tone) < 1e-4f) {
        previewColor
    } else {
        mixToneColor(previewColor, toneTarget(tone).previewColor, tone)
    }
    return toned.withAccentShade(shade)
}

/** Основной цвет акцента для темы с учётом сдвига оттенка [tone] и яркости [shade]. */
fun AppAccentColor.primaryColorWith(isDark: Boolean, tone: Float = 0f, shade: Float = 0f): Color {
    val base = if (isDark) primaryDark else primaryLight
    val toned = if (!tone.isFinite() || abs(tone) < 1e-4f) {
        base
    } else {
        val target = toneTarget(tone)
        mixToneColor(base, if (isDark) target.primaryDark else target.primaryLight, tone)
    }
    return toned.withAccentShade(shade)
}

/**
 * Делает цвет темнее (shade < 0) или светлее (shade > 0). shade = 0 возвращает исходный цвет без изменений.
 */
fun Color.withAccentShade(shade: Float): Color {
    if (!shade.isFinite() || abs(shade) < 1e-4f) return this
    val amount = shade.coerceIn(-1f, 1f)
    val target = if (amount < 0f) Color.Black else Color.White
    return lerp(this, target, abs(amount) * MAX_SHADE_MIX)
}

private fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/**
 * Подбирает цвет текста поверх сдвинутого фона: оставляет исходный, пока его контраст не хуже исходного
 * (или достаточный), иначе берёт наиболее контрастный из кандидатов.
 */
private fun pickOnColor(base: Color, shaded: Color, original: Color, candidateA: Color, candidateB: Color): Color {
    val required = minOf(3f, contrastRatio(base, original))
    if (contrastRatio(shaded, original) >= required) return original
    return listOf(original, candidateA, candidateB).maxBy { contrastRatio(shaded, it) }
}

fun buildAppColorScheme(
    isDark: Boolean,
    accent: AppAccentColor,
    background: AppBackgroundColor = AppBackgroundColor.THEME,
    shade: Float = 0f,
    tone: Float = 0f,
): ColorScheme {
    val canvas = background.color(isDark)
    val baseScheme = buildBaseAppColorScheme(isDark, accent).copy(background = canvas, surface = canvas)
    val hasTone = tone.isFinite() && abs(tone) >= 1e-4f
    val hasShade = shade.isFinite() && abs(shade) >= 1e-4f
    if (!hasTone && !hasShade) return baseScheme

    val tonedScheme = if (!hasTone) {
        baseScheme
    } else {
        val target = accent.toneTarget(tone)
        val targetScheme = buildBaseAppColorScheme(isDark, target)
        val primary = accent.mixToneColor(baseScheme.primary, targetScheme.primary, tone)
        val container = accent.mixToneColor(baseScheme.primaryContainer, targetScheme.primaryContainer, tone)
        val mix = accent.toneMixFraction(tone)
        baseScheme.copy(
            primary = primary,
            onPrimary = pickOnColor(
                baseScheme.primary,
                primary,
                lerp(baseScheme.onPrimary, targetScheme.onPrimary, mix),
                Color.White,
                target.onPrimaryContainerLight,
            ),
            primaryContainer = container,
            onPrimaryContainer = pickOnColor(
                baseScheme.primaryContainer,
                container,
                lerp(baseScheme.onPrimaryContainer, targetScheme.onPrimaryContainer, mix),
                target.onPrimaryContainerDark,
                target.onPrimaryContainerLight,
            ),
            inversePrimary = accent.mixToneColor(baseScheme.inversePrimary, targetScheme.inversePrimary, tone),
        )
    }

    if (!hasShade) return tonedScheme
    val primary = tonedScheme.primary.withAccentShade(shade)
    // Контейнеры сдвигаются мягче, чтобы не терять разницу с основным цветом.
    val container = tonedScheme.primaryContainer.withAccentShade(shade * 0.5f)
    return tonedScheme.copy(
        primary = primary,
        onPrimary = pickOnColor(tonedScheme.primary, primary, tonedScheme.onPrimary, Color.White, accent.onPrimaryContainerLight),
        primaryContainer = container,
        onPrimaryContainer = pickOnColor(
            tonedScheme.primaryContainer,
            container,
            tonedScheme.onPrimaryContainer,
            accent.onPrimaryContainerDark,
            accent.onPrimaryContainerLight,
        ),
        inversePrimary = tonedScheme.inversePrimary.withAccentShade(shade),
    )
}

private fun buildBaseAppColorScheme(isDark: Boolean, accent: AppAccentColor): ColorScheme {
    val baseScheme = if (isDark) darkColorScheme() else lightColorScheme()
    return if (isDark) {
        baseScheme.copy(
            primary = accent.primaryDark,
            onPrimary = accent.onPrimaryDark,
            primaryContainer = accent.primaryContainerDark,
            onPrimaryContainer = accent.onPrimaryContainerDark,
            inversePrimary = accent.primaryLight,
        )
    } else {
        baseScheme.copy(
            primary = accent.primaryLight,
            onPrimary = accent.onPrimaryLight,
            primaryContainer = accent.primaryContainerLight,
            onPrimaryContainer = accent.onPrimaryContainerLight,
            inversePrimary = accent.primaryDark,
        )
    }
}
