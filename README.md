<p align="center">
  <img src="androidApp/src/main/res/mipmap-nodpi/trnx_music.png" width="104" alt="TRNX Music">
</p>

<h1 align="center">TRNX Music</h1>

<p align="center">
  <img src="docs/icons/services.svg" width="408" alt="Яндекс Музыка, Deezer, YouTube Music, YouTube, SoundCloud, Spotify и RuTracker">
</p>

Музыкальный клиент для Android на базе [YamSync](https://github.com/yamsync/YamSync). Основной сервис — Яндекс Музыка с «Моей волной», лайками и плейлистами. Поиск по дополнительным каталогам, замена треков и интеграции с Deezer и YouTube Music перенесены из [YamSync-Uncensored](https://github.com/KennyMcc-c/YamSync-Uncensored/tree/7cc264db0ebede367dc1eac5c26c3c3ee299f867).

По умолчанию включён **Handheld**. Это отдельный режим на основе автомобильного интерфейса YamSync, адаптированный для управления с геймпада на портативных консолях с квадратными и горизонтальными экранами.

В разделе «Оформление» можно выбрать и другие режимы YamSync — «Мобильный», «ПК» и «Автомобильный».

Поиск торрентов, выбор треков из раздач, поддержка RuTracker и загрузка аудио с YouTube через yt-dlp изначально разрабатывались для модифицированного плеера Nari. Затем были доработаны и перенесены в этот клиент.

## Скриншоты

<table>
  <tr>
    <td width="50%" align="center"><strong>Плеер</strong></td>
    <td width="50%" align="center"><strong>Медиатека</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/user-attachments/assets/78d6b2aa-68fe-4ac0-a8bb-947428525bea"><img src="https://github.com/user-attachments/assets/78d6b2aa-68fe-4ac0-a8bb-947428525bea" alt="One More Time в полноэкранном плеере Handheld"></a></td>
    <td><a href="https://github.com/user-attachments/assets/983b3edc-20eb-4f31-9ebc-c6a6f3f2e7c1"><img src="https://github.com/user-attachments/assets/983b3edc-20eb-4f31-9ebc-c6a6f3f2e7c1" alt="Наша волна и четыре подборки на главной странице медиатеки"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Выбор источника</strong></td>
    <td align="center"><strong>Выбор трека из раздачи</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/user-attachments/assets/9b100bfe-a7bf-4f79-b843-6a0928384b9a"><img src="https://github.com/user-attachments/assets/9b100bfe-a7bf-4f79-b843-6a0928384b9a" alt="Список сервисов справа от строки поиска"></a></td>
    <td><a href="docs/screenshots/hammer/torrent-files.png"><img src="docs/screenshots/hammer/torrent-files.png" alt="В дискографии Daft Punk раскрыт альбом Human After All, для скачивания выбран трек Emotion.flac"></a></td>
  </tr>
</table>

<details>
<summary>Ещё 12 скриншотов — подборки, поиск, настройки и торренты</summary>

<table>
  <tr>
    <td width="50%" align="center"><strong>Подборки YouTube Music</strong></td>
    <td width="50%" align="center"><strong>Подборки SoundCloud</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-yt-mixes.png"><img src="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-yt-mixes.png" alt="Мой супермикс и персональные миксы YouTube Music"></a></td>
    <td><a href="https://github.com/user-attachments/assets/5cdcb6a8-b3bd-4f1b-b5ef-2d135c39c986"><img src="https://github.com/user-attachments/assets/5cdcb6a8-b3bd-4f1b-b5ef-2d135c39c986" alt="В вашем вкусе, рекомендации по треку и персональные миксы SoundCloud"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Наша волна</strong></td>
    <td align="center"><strong>Другие версии трека из Spotify</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/user-attachments/assets/b7bed221-aa59-45f5-89a7-d3d13c2b6010"><img src="https://github.com/user-attachments/assets/b7bed221-aa59-45f5-89a7-d3d13c2b6010" alt="Для меня, Открытия и Офлайн"></a></td>
    <td><a href="https://github.com/user-attachments/assets/19696138-fe54-4aa1-b704-be773c15c339"><img src="https://github.com/user-attachments/assets/19696138-fe54-4aa1-b704-be773c15c339" alt="Записи One More Time в Яндекс Музыке и Deezer"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Deezer</strong></td>
    <td align="center"><strong>Spotify</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-deezer.png"><img src="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-deezer.png" alt="Get Lucky в поиске Deezer"></a></td>
    <td><a href="https://github.com/user-attachments/assets/168b0a68-4699-4d42-9944-220614f81ea0"><img src="https://github.com/user-attachments/assets/168b0a68-4699-4d42-9944-220614f81ea0" alt="Поиск Daft Punk в Spotify и кнопки выбора других версий"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>YouTube Music</strong></td>
    <td align="center"><strong>Другие версии трека</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-youtube-music.png"><img src="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-youtube-music.png" alt="Instant Crush в поиске YouTube Music"></a></td>
    <td><a href="docs/screenshots/hammer/versions.png"><img src="docs/screenshots/hammer/versions.png" alt="Другие версии One More Time из плеера"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>Настройки сервисов</strong></td>
    <td align="center"><strong>Настройки геймпада</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/user-attachments/assets/5c5b4596-f43d-49dc-864b-ab9a8be2619e"><img src="https://github.com/user-attachments/assets/5c5b4596-f43d-49dc-864b-ab9a8be2619e" alt="Выбор источников для поиска и подбора других версий"></a></td>
    <td><a href="docs/screenshots/hammer/controls.png"><img src="docs/screenshots/hammer/controls.png" alt="Подсказки, проверка кнопок и выбор раскладки Xbox или Nintendo"></a></td>
  </tr>
  <tr>
    <td align="center"><strong>SoundCloud</strong></td>
    <td align="center"><strong>Поиск на RuTracker</strong></td>
  </tr>
  <tr>
    <td><a href="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-soundcloud.png"><img src="https://github.com/trnxorg/TRNX-Music/releases/download/v1.12.0/ui-soundcloud.png" alt="Around the World в поиске SoundCloud"></a></td>
    <td><a href="docs/screenshots/hammer/rutracker.png"><img src="docs/screenshots/hammer/rutracker.png" alt="Поиск раздач Daft Punk на RuTracker"></a></td>
  </tr>
</table>

</details>

## Сервисы

Источник поиска можно выбрать справа от строки ввода. По умолчанию открыт Яндекс. Список источников настраивается в разделе «Настройки → Аккаунты и источники → Сервисы».

<table>
  <thead>
    <tr><th width="144" align="left">Сервис</th><th align="left">Возможности</th></tr>
  </thead>
  <tbody>
    <tr><td><strong>Яндекс&nbsp;Музыка</strong></td><td>«Моя волна», лайки, плейлисты и радио по треку.</td></tr>
    <tr><td><strong>Deezer</strong></td><td>Поиск и Flow. Без входа доступны фрагменты длиной около 30 секунд. После входа — в зависимости от аккаунта.</td></tr>
    <tr><td><strong>YouTube&nbsp;Music</strong></td><td>«Мой супермикс», радио по треку, плейлисты и релизы исполнителей.</td></tr>
    <tr><td><strong>YouTube</strong></td><td>Поиск видео по названию или ссылке и сохранение аудио.</td></tr>
    <tr><td><strong>SoundCloud</strong></td><td>«В вашем вкусе», персональные миксы и поиск полных треков.</td></tr>
    <tr><td><strong>Spotify</strong></td><td>Поиск, воспроизведение, другие версии треков и локальные лайки. По умолчанию выключен.</td></tr>
    <tr><td><strong>Торренты</strong></td><td>Поиск на открытых трекерах и RuTracker, выбор отдельных файлов из раздачи.</td></tr>
    <tr><td><strong>На&nbsp;устройстве</strong></td><td>Поиск по названию трека, исполнителю, альбому и имени файла.</td></tr>
  </tbody>
</table>

«На устройстве» ищет в папке загрузок TRNX Music и в добавленных папках, включая вложенные. Чтобы подключить свою библиотеку на microSD, откройте «Папки и плейлисты → Добавить папку». Менять папку загрузок для этого не нужно.

### Рекомендации

«Наша волна» подбирает музыку по лайкам и истории прослушиваний. В режиме «Для меня» знакомые треки чередуются с новыми. «Открытия» подбирают похожую музыку без избранного. «Офлайн» использует только музыку с устройства.

Для подбора по текстовому запросу есть «ИИ-волна». По умолчанию она выключена. В разделе «Настройки → Настройки волны» можно добавить ключ своего провайдера или подключить Ollama. Выбранная модель получает запрос и сведения о музыкальных предпочтениях.

Ниже — персональные подборки сервисов. Для каждой нужен вход в соответствующий аккаунт. Нажмите на карточку, чтобы запустить подборку.

Удерживайте кнопку подтверждения или саму карточку. В Яндекс Музыке можно сменить тему волны, в YouTube Music и SoundCloud — выбрать другой микс. Приложение запомнит выбор. Доступные подборки зависят от аккаунта.

### Spotify — экспериментальная функция

TRNX Music автоматически читает страницу веб-плеера. [Правила Spotify](https://www.spotify.com/us/legal/user-guidelines/) запрещают такой доступ, есть риски блокировки аккаунта.

Подписка Premium не требуется. TRNX Music использует встроенный веб-плеер Spotify. Устанавливать Spotify отдельно не нужно.

В «Других версиях» можно найти ту же песню в других сервисах. Выбранная запись запустится отдельно. Скачивания из Spotify нет.

[Как подключить Spotify и какие есть ограничения](docs/spotify.md)

## Управление в Handheld

По умолчанию используется раскладка Xbox. В разделе «Настройки → Управление» можно выбрать Nintendo, переназначить кнопки и отключить подсказки внизу экрана.

<table>
  <thead>
    <tr><th width="82" align="left">Кнопка</th><th align="left">В плеере</th><th align="left">В медиатеке</th></tr>
  </thead>
  <tbody>
    <tr><td>A</td><td>Пуск / пауза</td><td>Выбрать</td></tr>
    <tr><td>B</td><td>Поставить или снять лайк</td><td>Назад</td></tr>
    <tr><td>X</td><td>Открыть медиатеку</td><td>Пуск / пауза</td></tr>
    <tr><td>Y</td><td>Другие версии трека</td><td>Свернуть медиатеку</td></tr>
    <tr><td>←&nbsp;→</td><td>Сменить трек, удерживать для перемотки</td><td>Переместить выделение</td></tr>
    <tr><td>↑&nbsp;↓</td><td>Громкость мультимедиа Android</td><td>Переместить выделение</td></tr>
    <tr><td>L1&nbsp;/&nbsp;R1</td><td>Предыдущий или следующий трек</td><td>Предыдущий или следующий трек</td></tr>
    <tr><td>L2&nbsp;/&nbsp;R2</td><td>Назад или вперёд на 15 секунд</td><td>На страницу вверх или вниз</td></tr>
  </tbody>
</table>

Чтобы открыть меню «⋮» трека, удерживайте кнопку подтверждения (по умолчанию **A**). Короткое нажатие запускает трек. Чтобы вызвать клавиатуру, выделите строку поиска и нажмите кнопку подтверждения или коснитесь поля.

**Select** открывает очередь, **Start** — настройки.

## Другие версии и лайки

- В плеере можно найти другую запись песни по кнопке «Другие версии». Для Яндекс Музыки, Deezer, YouTube, YouTube Music и SoundCloud приложение запоминает выбор для каждого трека. Автозамена работает по ID из включённых баз FckCensorData и YM Liberty.
- Сердечко добавляет трек в «Любимые». Лайки Яндекс Музыки синхронизируются с аккаунтом. Лайки из Deezer, YouTube, YouTube Music, SoundCloud и Spotify хранятся только на устройстве.
- При отключении Spotify его треки скрываются из «Любимых». Включите сервис снова, чтобы их увидеть.
- Треки Deezer, YouTube, YouTube Music и SoundCloud можно добавить в локальный плейлист. В плейлисты Яндекса попадают только записи из его каталога.

## Загрузки

- **YouTube Music и YouTube.** В режиме «Авто» плеер сначала запрашивает звук у YouTube. Если поток недоступен, подключается yt-dlp. В настройках можно выбрать «Быстрый старт» без yt-dlp при воспроизведении или «Максимальное качество» со сравнением дорожек. При скачивании приложение всегда сравнивает варианты и выбирает наибольший доступный битрейт. Opus и AAC сохраняются без перекодирования, с тегами и обложкой, если они доступны.
- **SoundCloud.** В поиске показываются полные треки. Формат и битрейт указаны, если они известны. Можно сохранить полную незащищённую дорожку AAC или MP3. Если автор разрешил загрузку оригинала, после входа можно выбрать его. Короткие фрагменты не сохраняются.
- **Торренты.** Откройте раздачу по названию, раскройте папку альбома и отметьте нужные треки. Для поиска на RuTracker войдите в аккаунт в разделе «Аккаунты и источники».

По умолчанию треки сохраняются в папках по сервисам и исполнителям, например `Music/TRNX Music/SoundCloud/Daft Punk`. Для YouTube и YouTube Music предусмотрены отдельные папки. Если запись с тем же ID уже скачана, приложение использует её. Раздачи остаются в `Torrent`.

В разделе «Загрузки» можно выбрать папку на microSD. Если включено автосохранение, его можно настроить так, чтобы трек сохранялся только после прослушивания 80% записи. Перемотка вперёд не учитывается.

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
