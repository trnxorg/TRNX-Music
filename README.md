<p align="center">
  <img src="androidApp/src/main/res/mipmap-nodpi/trnx_music.png" width="104" alt="TRNX Music">
</p>

<h1 align="center">TRNX Music</h1>

Музыкальный клиент для Android на базе [YamSync](https://github.com/yamsync/YamSync). Основной сервис — Яндекс Музыка с «Моей волной», лайками и плейлистами. Поиск по дополнительным каталогам, замена треков и интеграции с Deezer и YouTube Music перенесены из [YamSync-Uncensored](https://github.com/KennyMcc-c/YamSync-Uncensored/tree/7cc264db0ebede367dc1eac5c26c3c3ee299f867).

По умолчанию включён **Handheld**. Это отдельный режим на основе автомобильного интерфейса YamSync, адаптированный для управления с геймпада на портативных консолях с квадратными и горизонтальными экранами.

В разделе «Оформление» можно выбрать и другие режимы YamSync — «Мобильный», «ПК» и «Автомобильный».

Поиск торрентов, выбор треков из раздач, поддержка RuTracker и загрузка аудио с YouTube через yt-dlp изначально разрабатывались для модифицированного плеера Nari. Затем были доработаны и перенесены в этот клиент.

## Скриншоты

<table>
  <tr>
    <td width="50%" align="center"><strong>Плеер</strong></td>
    <td width="50%" align="center"><strong>Другие версии трека</strong></td>
  </tr>
  <tr>
    <td><a href="docs/screenshots/hammer/player.png"><img src="docs/screenshots/hammer/player.png" alt="Воспроизведение One More Time в полноэкранном плеере Handheld"></a></td>
    <td><a href="docs/screenshots/hammer/versions.png"><img src="docs/screenshots/hammer/versions.png" alt="Поиск других версий One More Time из плеера"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Выбор источника</strong></td>
    <td align="center"><strong>Deezer</strong></td>
  </tr>
  <tr>
    <td><a href="docs/screenshots/hammer/sources.png"><img src="docs/screenshots/hammer/sources.png" alt="Меню источников справа от строки поиска"></a></td>
    <td><a href="docs/screenshots/hammer/deezer.png"><img src="docs/screenshots/hammer/deezer.png" alt="Deezer — фрагмент Get Lucky группы Daft Punk с отметкой «Любимые»"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>YouTube Music</strong></td>
    <td align="center"><strong>SoundCloud</strong></td>
  </tr>
  <tr>
    <td><a href="docs/screenshots/hammer/youtube-music.png"><img src="docs/screenshots/hammer/youtube-music.png" alt="YouTube Music — Veridis Quo группы Daft Punk с отметкой «Любимые»"></a></td>
    <td><a href="docs/screenshots/hammer/soundcloud.png"><img src="docs/screenshots/hammer/soundcloud.png" alt="SoundCloud — Around the World группы Daft Punk с отметкой «Любимые»"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Плейлисты YouTube Music</strong></td>
    <td align="center"><strong>Настройки геймпада</strong></td>
  </tr>
  <tr>
    <td><a href="docs/screenshots/hammer/playlists.png"><img src="docs/screenshots/hammer/playlists.png" alt="Поиск плейлистов Daft Punk в YouTube Music"></a></td>
    <td><a href="docs/screenshots/hammer/controls.png"><img src="docs/screenshots/hammer/controls.png" alt="Подсказки, проверка кнопок и выбор раскладки Xbox или Nintendo"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Поиск на RuTracker</strong></td>
    <td align="center"><strong>Выбор трека из дискографии</strong></td>
  </tr>
  <tr>
    <td><a href="docs/screenshots/hammer/rutracker.png"><img src="docs/screenshots/hammer/rutracker.png" alt="Поиск раздач Daft Punk на RuTracker"></a></td>
    <td><a href="docs/screenshots/hammer/torrent-files.png"><img src="docs/screenshots/hammer/torrent-files.png" alt="Папки Homework и Discovery свёрнуты, в альбоме Human After All выбран трек Emotion"></a></td>
  </tr>
</table>

## Управление в Handheld

По умолчанию используется раскладка Xbox. В разделе «Настройки → Управление» можно выбрать Nintendo, переназначить кнопки и отключить подсказки внизу экрана.

| Кнопка | В плеере | В медиатеке |
| --- | --- | --- |
| A | Воспроизведение или пауза | Выбрать |
| B | Поставить или снять лайк | Назад |
| X | Открыть медиатеку | Воспроизведение или пауза |
| Y | Другие версии трека | Свернуть медиатеку |
| ← → | Переключить трек, удерживать для перемотки | Переместить выделение |
| ↑ ↓ | Громкость мультимедиа Android | Переместить выделение |
| L1 / R1 | Предыдущий или следующий трек | Предыдущий или следующий трек |
| L2 / R2 | Назад или вперёд на 15 секунд | На страницу вверх или вниз |

Чтобы открыть меню «⋮» трека, удерживайте кнопку подтверждения (по умолчанию **A**). Короткое нажатие запускает трек. Чтобы вызвать клавиатуру, выделите строку поиска и нажмите кнопку подтверждения или коснитесь поля.

**Select** открывает очередь, **Start** — настройки.

## Поиск и воспроизведение

- Справа от строки поиска можно выбрать Яндекс, Deezer, YouTube Music, YouTube, SoundCloud или торренты. По умолчанию открыт Яндекс.
- Без входа в Deezer доступны фрагменты длиной около 30 секунд. После входа — в зависимости от аккаунта.
- В YouTube Music можно искать плейлисты и открывать релизы исполнителей. Очистите строку поиска, чтобы увидеть новинки и запустить радио по текущему или последнему понравившемуся треку YouTube. Для другой песни выберите «Радио по треку» в её меню.
- В плеере можно найти другую запись песни по кнопке «Другие версии». Приложение запоминает выбор для каждого трека. Автозамена работает по ID из включённых баз FckCensorData и YM Liberty.
- Сердечко добавляет трек в «Любимые». Лайки Яндекс Музыки синхронизируются с аккаунтом. Лайки треков из Deezer, YouTube, YouTube Music и SoundCloud хранятся только на устройстве. Треки этих сервисов можно добавить в локальный плейлист. В плейлисты Яндекса попадают только записи из его каталога.

## Загрузки

- **YouTube Music и YouTube.** Для поиска по видео используется yt-dlp. При скачивании приложение сравнивает дорожки InnerTube и yt-dlp и выбирает наибольший доступный битрейт. Opus и AAC сохраняются без перекодирования, с тегами и обложкой, если они доступны.
- **SoundCloud.** В поиске показываются полные треки. Формат и битрейт указаны, если они известны. Можно сохранить полную незащищённую дорожку AAC или MP3. Если автор разрешил загрузку оригинала, после входа можно выбрать его. Короткие фрагменты не сохраняются.
- **Торренты.** Откройте раздачу по названию, раскройте папку альбома и отметьте нужные треки. Для поиска на RuTracker войдите в аккаунт в разделе «Аккаунты и источники».

По умолчанию треки сохраняются в папках по сервисам и исполнителям, например `Music/TRNX Music/SoundCloud/Daft Punk`. Для YouTube и YouTube Music предусмотрены отдельные папки. Если запись с тем же ID уже скачана, приложение использует её. Раздачи остаются в `Torrent`.

В разделе «Загрузки» можно выбрать папку на microSD.

## Установка

Готовые APK для Android 8.0 и выше доступны в разделе [Releases](https://github.com/trnxorg/TRNX-Music/releases). Достаточно установить один файл.

- `arm64-v8a` — для 64-битного Android на ARM. Подойдёт большинству устройств на современных процессорах.
- `armeabi-v7a` — для 32-битного Android на ARM.
- `universal` — обе версии ARM в одном APK. Файл больше, но подойдёт, если вы не знаете разрядность системы.

## Сборка из исходников

Для сборки нужны JDK 21 и Android SDK 35. Эта команда собирает отладочную версию для ARM64.

```sh
./gradlew -PhammerArm64=true :androidApp:assembleDebug
```

В Windows используйте `gradlew.bat`. APK появится в `androidApp/build/outputs/apk/debug/`.

## Об исходниках

[GNU GPL v3](LICENSE) · [Лицензии компонентов](androidApp/src/main/assets/licenses)
