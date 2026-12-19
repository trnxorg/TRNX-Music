package io.github.audiz.fckcensor

enum class FckCensorControl(
    val title: String, val summary: String, val fck: Boolean, val liberty: Boolean,
) {
    BOTH("Обе базы сообщества", "Сначала FckCensorData, затем YM Liberty.", true, true),
    DATABASE("Только FckCensorData", "Аудио и исправления названий из FckCensorData.", true, false),
    LIBERTY("Только YM Liberty", "Аудио из каталога YM Liberty.", false, true),
    OFF("Без автозамены", "По умолчанию играет оригинал Яндекс Музыки.", false, false);

    companion object {
        fun fromSaved(value: String?) = entries.firstOrNull { it.name == value } ?: BOTH
    }
}

object FckCensorSettings {
    @kotlin.concurrent.Volatile
    var control = FckCensorControl.BOTH
        private set

    fun applyControl(value: FckCensorControl) { control = value }
}
