<p align="center">
  <img src="docs/icon.png" width="128" height="128" alt="YamSync — неофициальный клиент Яндекс Музыки" style="border-radius: 28px;">
</p>

<h1 align="center">YamSync — альтернативный клиент Яндекс Музыки</h1>

<p align="center">
  <b>Кроссплатформенный плеер и клиент для Яндекс Музыки с офлайн-библиотекой, «Моей Волной», P2P-синхронизацией по Wi-Fi и 10-полосным эквалайзером</b><br>
  Linux, Windows, macOS, Android и iOS • <b>Kotlin Multiplatform</b> + <b>Compose Multiplatform</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Kotlin-2.4.10-7F52FF.svg?logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/Compose-Multiplatform-4285F4.svg?logo=jetpackcompose&logoColor=white" alt="Compose Multiplatform">
  <img src="https://img.shields.io/badge/Platforms-Desktop_%7C_iOS_%7C_Android-2ea44f" alt="Platforms">
  <img src="https://img.shields.io/badge/Storage-Offline--First-blue" alt="Offline-First">
  <img src="https://img.shields.io/badge/Sync-P2P_Wi--Fi-success" alt="P2P Sync">
  <a href="https://t.me/+5PT1eAkb7CxjYzNi">
    <img src="https://img.shields.io/badge/Telegram-Чат-2CA5E0?logo=telegram&logoColor=white" alt="Telegram Chat">
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="License: GPL v3">
  </a>
</p>

---

**YamSync** — быстрый открытый клиент Яндекс Музыки и офлайн-аудиоплеер с поиском по Яндекс Музыке, YouTube Music, SoundCloud и локальным файлам. Слушайте «Мою Волну», «Нашу Волну» и офлайн-волну, сохраняйте треки на диск с тегами и обложками и синхронизируйте фонотеку между ПК и смартфоном по локальной сети Wi-Fi.

> [!NOTE]
> YamSync — независимый проект, не связанный с ООО «Яндекс». Для входа используется ваш собственный аккаунт.

---

## 📸 Скриншоты

<p align="center">
  <table align="center" style="border: none; border-collapse: collapse; margin: 0 auto;">
    <tr align="center" valign="top">
      <td align="center" style="border: none; padding: 6px;">
        <img src="docs/screenshots/tracks_list.png" width="195" alt="Главный экран YamSync с поиском, новыми релизами, быстрым доступом и свежими треками" style="border-radius: 12px; box-shadow: 0 4px 12px rgba(0,0,0,0.3);"><br>
        <sub><b>🏠 Главная</b></sub>
      </td>
      <td align="center" style="border: none; padding: 6px;">
        <img src="docs/screenshots/main_screen.png" width="195" alt="Плеер «Моя волна» с визуализацией звука" style="border-radius: 12px; box-shadow: 0 4px 12px rgba(0,0,0,0.3);"><br>
        <sub><b>🌊 Моя волна</b></sub>
      </td>
      <td align="center" style="border: none; padding: 6px;">
        <img src="docs/screenshots/charts.png" width="195" alt="Музыкальные чарты в YamSync: рейтинг из 100 треков" style="border-radius: 12px; box-shadow: 0 4px 12px rgba(0,0,0,0.3);"><br>
        <sub><b>📈 Чарты</b></sub>
      </td>
      <td align="center" style="border: none; padding: 6px;">
        <img src="docs/screenshots/settings.png" width="195" alt="Оформление YamSync с цветовыми акцентами, оттенком, яркостью и вариантами фона" style="border-radius: 12px; box-shadow: 0 4px 12px rgba(0,0,0,0.3);"><br>
        <sub><b>🎨 Темы и фон</b></sub>
      </td>
    </tr>
  </table>
</p>
<details>
  <summary>Горизонтальный режим и очередь</summary>

  <img src="docs/screenshots/landscape_queue.png" width="100%" alt="Плеер «Моя волна» и очередь треков рядом в горизонтальном режиме">
</details>

---

## 📥 Скачать

Готовые сборки доступны на странице **[GitHub Releases](https://github.com/yamsync/YamSync/releases/latest)**:

| Платформа | Формат | Требования | Загрузка |
| :--- | :--- | :--- | :--- |
| 🤖 **Android** | `.apk` | Android 8.0+ | [Скачать APK](https://github.com/yamsync/YamSync/releases/latest) |
| 🪟 **Windows** | `.msi` / `.exe` | Windows 10 / 11 (x64) | [Скачать для Windows](https://github.com/yamsync/YamSync/releases/latest) |
| 🐧 **Linux** | `.deb` | Ubuntu, Debian, Linux Mint и др. | [Скачать для Linux](https://github.com/yamsync/YamSync/releases/latest) |
| 🍏 **macOS** | `.dmg` | macOS 12+ (Apple Silicon / Intel) | [Скачать DMG](https://github.com/yamsync/YamSync/releases/latest) |
| 📱 **iOS** | `.ipa` | iOS 15+ | [Скачать IPA](https://github.com/yamsync/YamSync/releases/latest) |

> [!NOTE]
> **iOS (Sideloading):** `.ipa` устанавливается без джейлбрейка через AltStore, SideStore, Sideloadly, TrollStore или Scarlet.

---

## ✨ Возможности

### 💾 Офлайн-библиотека (Offline-First)
- **Работа без интернета:** сохранённые треки, локальные плейлисты, метаданные и обложки всегда доступны автономно.
- **Обычные файлы с тегами:** при сохранении на диск записываются теги (ID3v2 / MP4) и обложки высокого разрешения.
- **Свои файлы и экспорт:** поддержка локальных папок (`.mp3`, `.flac`, `.m4a`), внешних плейлистов и экспорт в `.m3u8`.
- **Выбор папки хранения:** нативные диалоги на Desktop/iOS и Storage Access Framework на Android (включая SD-карты).

### 🔄 Синхронизация с Яндекс Музыкой и P2P по Wi-Fi
- **Облако ↔ диск:** скачивание облачных плейлистов в один клик, автосохранение треков при добавлении в локальный плейлист, подбор соответствий при переносе локальных треков в облако и синхронизация лайков.
- **Чарты и новинки:** чарты, подборки и свежие релизы прямо на главном экране.
- **YamSync P2P:** передача треков и плейлистов напрямую между ПК и смартфонами по локальной сети Wi-Fi без проводов и облаков — подключение по QR-коду, сравнение фонотек (Diff), выборочная синхронизация и проверка SHA-256.

### 🎧 Поиск, волны и звук
- **Поиск по нескольким источникам:** ищите, слушайте и сохраняйте треки не только из **Яндекс Музыки**, но и из **YouTube Music**, **SoundCloud** и своей локальной медиатеки.
- **«Моя Волна»:** работает даже без входа и без подписки (базовый режим). Есть фильтры по жанрам/артистам, защита от повторов и опциональная пометка/пропуск ИИ-треков.
- **«Наша Волна»:** собственный рекомендательный режим YamSync поверх YouTube Music и вашей библиотеки. Строит поток по лайкам и истории, на лету подстраивается под настроение сессии, работает без подписки и открывает треки, которых нет в Яндекс Музыке (есть режимы «Наша Волна», «Открытия» и волна от любого трека).
- **«Офлайн-волна»:** умный бесконечный поток исключительно из сохранённых треков без интернета — подбирает близкие по звучанию и исполнителям композиции с учётом вкусов, а не просто случайно перемешивает файлы.
- **Плеер и 10-полосный эквалайзер:** быстрый потоковый старт, синхронизированные тексты песен (LRC), честное перемешивание (True Shuffle), очередь «Далее», кроссфейд, эквалайзер (31 Гц – 16 кГц, ±12 дБ) и фильтры среза Low-Cut / High-Cut.

### 🖥️ Интеграция с ОС и интерфейс
- **Мультимедиа-клавиши и виджеты:** MPRIS2 на Linux, SMTC на Windows, Now Playing / Dynamic Island на iOS, MediaSession на Android.
- **Адаптивный интерфейс:** десктопный, мобильный и автомобильный режимы, светлая/тёмная темы, фоновые узоры и свои обои, ссылки `yamsync://track/<id>`.

---

## 🔑 Авторизация

Для высокого качества, доступа к вашей медиатеке и облачным плейлистам нужен аккаунт Яндекс Плюс:

1. Откройте **Настройки → Авторизация в Яндекс Музыке (OAuth)** и нажмите **«🌐 1. Получить токен в браузере»** (или откройте [прямую ссылку](https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabb9da7144e6792942475a3b68078)).
2. Войдите в аккаунт Яндекса и подтвердите доступ.
3. Скопируйте ссылку из адресной строки браузера (или сам `access_token`), вставьте в приложение и нажмите **«💾 2. Сохранить токен»**.

---

## 🌐 YouTube Music, SoundCloud и прокси

В поиске доступны четыре вкладки: **Яндекс**, **SoundCloud**, **YouTube Music** и **На диске**. Треки из YouTube Music и SoundCloud можно слушать, сохранять на диск (в отдельные подпапки `YouTube/` и `SoundCloud/` с тегами и обложками) и добавлять в локальные плейлисты.

- **Работает из коробки:** на всех платформах (Desktop, Android, iOS) используются встроенные модули приложения — устанавливать `yt-dlp`, Python или другие утилиты не нужно.
- **Прокси:** настраивается в **Настройки → Сеть и прокси** (HTTP/HTTPS и SOCKS5, можно вставить строкой вида `socks5://user:pass@host:1080`). По умолчанию через прокси идут только внешние источники, а Яндекс Музыка продолжает работать напрямую. Если прокси выключен, используется системная сеть / VPN.

<details>
  <summary>Дополнительно: PO Token сервер для YouTube (если VPN/VPS блокирует запросы)</summary>

  В обычных сетях и через прокси с чистыми IP дополнительная настройка не требуется. Если на публичном VPN/VPS YouTube требует дополнительную проверку, можно поднять [`bgutil-ytdlp-pot-provider`](https://github.com/Brainicism/bgutil-ytdlp-pot-provider) и указать его адрес в **Настройки → Сеть и прокси**:

  ```bash
  docker run -d --name bgutil-pot --restart unless-stopped \
    -p 4416:4416 brainicism/bgutil-ytdlp-pot-provider
  ```
</details>

---

## ❓ FAQ

<details>
<summary><b>Чем YamSync отличается от официального приложения на Electron?</b></summary>
<p>YamSync написан на Compose Multiplatform, потребляет заметно меньше памяти и CPU, работает в режиме Offline-First с локальной медиатекой, умеет синхронизировать музыку по Wi-Fi между ПК и телефоном и имеет 10-полосный эквалайзер.</p>
</details>

<details>
<summary><b>Можно ли пользоваться приложением полностью офлайн?</b></summary>
<p>Да. Все сохранённые треки, локальные плейлисты и добавленные папки лежат обычными файлами на диске и воспроизводятся без доступа к сети и серверам Яндекса.</p>
</details>

<details>
<summary><b>Как передать музыку между ПК и смартфоном по Wi-Fi?</b></summary>
<p>Подключите оба устройства к одной сети Wi-Fi, откройте «Устройства» на главном экране, покажите QR-код на одном устройстве и отсканируйте на другом. После этого можно синхронизировать отдельные плейлисты, треки или всю медиатеку сразу.</p>
</details>

<details>
<summary><b>Работает ли «Моя Волна» без подписки?</b></summary>
<p>Да, базовая персональная волна работает бесплатно и даже без входа в аккаунт. Подписка Яндекс Плюс открывает повышенный битрейт, доступ к вашей библиотеке и расширенные настройки рекомендаций.</p>
</details>

<details>
<summary><b>Где хранится OAuth-токен?</b></summary>
<p>Только локально на вашем устройстве. Он отправляется напрямую на серверы Яндекс Музыки по HTTPS; сторонних серверов и телеметрии в приложении нет.</p>
</details>

---

## 🛠 Стек и структура проекта

- **Стек:** Kotlin 2.x, Compose Multiplatform (Material 3), Ktor / OkHttp, QuickJS (`quickjs-kt`), ZXing, JavaFX + IIR DSP (Desktop), AVFoundation (iOS), MediaPlayer / ExoPlayer (Android).
- **`:youtube-extractor`** — автономный KMP-модуль для получения аудиопотоков YouTube (с встроенным QuickJS-движком на базе `yt-dlp/ejs`).
- **`:core`** — сетевой клиент Яндекс Музыки, SoundCloud, адаптер YouTube и модели данных.
- **`:shared`** — общая бизнес-логика, Compose UI, менеджеры плейлистов, P2P-синхронизации, очереди и платформенные реализации (`jvmMain`, `androidMain`, `iosMain`).
- **`:desktopApp`**, **`:androidApp`**, **`:iosApp`** — точки входа и сборка под конкретные платформы.

---

## 📦 Сборка из исходников

Требуется **JDK 17+** (плюс Android SDK для Android или Xcode для iOS).

> [!TIP]
> На Desktop для бесшовного кроссфейда и воспроизведения FLAC / AAC / M4A рекомендуется установить **FFmpeg** (`apt`/`pacman`/`dnf install ffmpeg`, `brew install ffmpeg` или `winget install Gyan.FFmpeg`).

```bash
# Desktop: запуск и сборка установщика (desktopApp/build/compose/binaries/main/)
./gradlew :desktopApp:run
./gradlew :desktopApp:packageDistributionForCurrentOS

# Android: сборка APK и установка на устройство
./gradlew :androidApp:assembleRelease
./gradlew :androidApp:installDebug

# iOS: открыть iosApp/iosApp.xcodeproj в Xcode и нажать Cmd + R (или собрать через Gradle)
./gradlew :shared:compileKotlinIosArm64
```

---

## 🗺️ Планы развития

- [ ] ⏱️ Таймер сна (Sleep Timer)
- [ ] 🚗 Поддержка Android Auto
- [ ] 🌊 Развитие «Нашей Волны» и офлайн-рекомендаций
- [ ] 💾 Резервное копирование настроек и перенос профиля между устройствами

---

## 💬 Сообщество

Обсуждение обновлений, идеи и помощь по настройке — в Telegram-чате:

<p align="center">
  <a href="https://t.me/+5PT1eAkb7CxjYzNi">
    <img src="https://img.shields.io/badge/Telegram-Вступить_в_чат-2AABEE?style=for-the-badge&logo=telegram&logoColor=white" alt="Telegram Chat" height="38">
  </a>
</p>

---

## 🌍 English

**YamSync** is an unofficial, open-source **Yandex Music client** and music player for **Linux, Windows, macOS, Android and iOS**, built with Kotlin Multiplatform and Compose Multiplatform. It supports My Wave radio, offline tracks and playlists, local library, Wi-Fi P2P sync, external sources (YouTube Music, SoundCloud), a 10-band equalizer and crossfade. Not affiliated with Yandex.

---

## 🙏 Благодарности

- Команде **[yt-dlp](https://github.com/yt-dlp/yt-dlp)** и проекту **[yt-dlp/ejs](https://github.com/yt-dlp/ejs)** — за открытые наработки по извлечению и подготовке аудиопотоков YouTube, благодаря которым YouTube Music работает в YamSync из коробки на всех платформах.
- **alexeyfv** и проекту **[Slopless](https://github.com/alexeyfv/slopless)** — за открытый датасет ИИ-исполнителей и API детектора.

---

## 📄 Лицензия и дисклеймер

Распространяется под лицензией **GPL-3.0** ([LICENSE](LICENSE)).

Проект создан в ознакомительных и образовательных целях, является неофициальным и не связан с ООО «Яндекс». Все права на товарные знаки и медиаконтент принадлежат их правообладателям. Используйте приложение в соответствии с условиями сервисов и законодательством вашей страны.

---

<details>
  <summary><b>🍪 Как получить файл <code>cookies.txt</code> для YouTube (если прокси/VPN требует вход)</b></summary>

В обычных сетях и через прокси с чистыми IP это **не требуется** — YouTube Music работает анонимно. Инструкция нужна только в том случае, если YouTube возвращает ошибку `LOGIN_REQUIRED` (*«Войдите в аккаунт, чтобы подтвердить, что вы не бот»*).

> [!WARNING]
> **Используйте отдельный тестовый аккаунт Google, а не основной.** Файл `cookies.txt` содержит данные вашей активной сессии: никому не передавайте его и удалите сразу после импорта в приложение.

### 1. Подготовка (для всех ОС)

1. Откройте браузер через **тот же самый VPN или прокси**, который используется в YamSync.
2. Перейдите на `https://www.youtube.com` и вручную войдите в тестовый аккаунт Google. Если появится проверка «подтвердите, что вы не бот», пройдите её.
3. Откройте любое видео и убедитесь, что оно воспроизводится.

### 2. Способ 1 — через расширение браузера (рекомендуется, без терминала)

Подходит для **Windows, Linux и macOS**, не требует установки дополнительных программ и помогает избежать ошибок доступа к закрытому хранилищу cookies в браузерах на Windows (Chrome, Edge, Brave).

1. Установите расширение **Get cookies.txt LOCALLY** (из Chrome Web Store для Chrome/Edge/Brave или Firefox Add-ons для Firefox).
2. На открытой вкладке `https://www.youtube.com` нажмите на иконку расширения → **Export** и сохраните файл как `cookies.txt`.

### 3. Способ 2 — через утилиту `yt-dlp`

Для этого способа нужно заранее установить консольную утилиту **[yt-dlp](https://github.com/yt-dlp/yt-dlp/releases)** (а если при экспорте потребуется JS-рантайм — также **[Node.js](https://nodejs.org/)** или **[Deno](https://deno.com/)**):

- **Windows (PowerShell):** `winget install yt-dlp.yt-dlp` (или скачайте `yt-dlp.exe` со страницы релизов GitHub).
- **Linux / macOS:** установите через менеджер пакетов (например, `brew install yt-dlp` на macOS или `pipx install yt-dlp` на Linux).

После установки выполните команду, подставив свой браузер (`firefox`, `chrome`, `chromium`, `brave`, `edge`), адрес прокси (если нужен) и ID любого видео (`<VIDEO_ID>`):

**Linux / macOS:**
```bash
yt-dlp --cookies-from-browser <браузер> --cookies cookies.txt --skip-download --no-warnings "https://www.youtube.com/watch?v=<VIDEO_ID>"
```

**Windows (PowerShell):**
```powershell
yt-dlp.exe --cookies-from-browser <браузер> --cookies cookies.txt --skip-download --no-warnings "https://www.youtube.com/watch?v=<VIDEO_ID>"
```

- Если YouTube доступен только через прокси, добавьте флаг `--proxy "<тип>://<адрес>:<порт>"` (например, `http://127.0.0.1:<порт>` или `socks5://127.0.0.1:<порт>`).
- Если `yt-dlp` сообщит, что не найдены доступные форматы, добавьте флаг `--js-runtimes node` (при установленном Node.js).
- На **Windows** для Chrome, Edge и Brave браузер перед запуском команды часто нужно полностью закрыть; если `yt-dlp` всё равно не сможет прочитать базу cookies, используйте Firefox или **Способ 1**.

### 4. Загрузка в YamSync и очистка

1. В YamSync откройте **Настройки → Сеть и прокси → YouTube Cookies (необязательно)** и нажмите **«Загрузить файл cookies.txt»**.
2. Выберите сохранённый файл `cookies.txt`. Приложение **автоматически извлечёт и сохранит только cookies для `youtube.com`** — cookies остальных сайтов из файла будут отброшены. После загрузки отобразится количество сохранённых cookies (или предупреждение, если не найден `SAPISID`).
3. Сразу **удалите** файл `cookies.txt` с диска.

> [!NOTE]
> **Android и iOS:** получите `cookies.txt` на ПК любым из способов выше, перенесите файл на смартфон, выберите его через **«Загрузить файл cookies.txt»** и сразу удалите файл с устройства.

</details>
