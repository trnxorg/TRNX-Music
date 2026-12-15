# Handheld

Модуль `:handheld` отвечает за расположение плеера, кнопок и медиатеки. Он зависит только от Compose. В нём нет сетевых запросов, настроек аккаунта и собственной очереди.

- [HandheldLayout](src/commonMain/kotlin/org/trnx/music/handheld/HandheldLayout.kt) открывает и сворачивает медиатеку.
- [HandheldPlayer](src/commonMain/kotlin/org/trnx/music/handheld/HandheldPlayer.kt) располагает обложку, сведения о треке и кнопки.
- [HandheldPlayerLayout](../shared/src/commonMain/kotlin/io/github/audiz/trnx/HandheldPlayerLayout.kt) передаёт компоненты плеера и действия YamSync в модуль.
- [InterfaceModes](../shared/src/commonMain/kotlin/io/github/audiz/settings/InterfaceModes.kt) задаёт список режимов и читает выбор из настроек. В `ui_mode` автомобильный режим хранится как `car`, а Handheld как `handheld`.

При обновлении YamSync автомобильный режим можно брать из исходного [CarPlayerLayout.kt](../shared/src/commonMain/kotlin/io/github/audiz/ui/CarPlayerLayout.kt). Если изменился API плеера, проверьте привязки в `HandheldPlayerLayout`.
