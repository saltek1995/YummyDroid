<p align="center">
  <img src="LogoTV.png" alt="YummyDroid" width="480">
</p>

**YummyDroid** — неофициальное приложение YummyAnime для Android, Android TV и Windows x64. Смотрите аниме с любимой озвучкой, следите за выходом серий и скачивайте их в дорогу. На телефоне можно смотреть видео в режиме «картинка в картинке», на телевизоре — управлять приложением с пульта.

<p align="center">
  <a href="https://github.com/saltek1995/YummyDroid/releases/latest"><strong>Скачать YummyDroid для Android, Android TV и Windows</strong></a>
  ·
  <a href="#скриншоты">Скриншоты</a>
</p>

## Установка

На странице загрузки раскройте **Assets**. Для всех устройств Android подходит один APK. Для Windows выберите архив с окончанием `-Windows-x64.zip`.

- **На телефоне или планшете** откройте APK и нажмите «Установить».
- **На телевизоре или приставке** откройте APK через файловый менеджер. Файл можно перенести с компьютера на флешке.
- **На компьютере с Windows x64** распакуйте архив целиком в свою папку и запустите `YummyDroid\YummyDroid.exe`. В архив уже входят Java и LibVLC. [Управление и вход с телефона](platforms/windows/README.md).

## Что умеет YummyDroid

- **Каталог.** Ищите аниме по названию, жанру, году или студии. В карточке есть кадры, порядок просмотра и рекомендации.
- **Расписание.** Выберите день, чтобы узнать время выхода серий. Подпишитесь на любимую озвучку, чтобы получать уведомления о новых сериях.
- **Плеер.** Меняйте озвучку, качество и скорость воспроизведения. Если у серии есть таймкоды, можно пропускать заставку и титры. Плеер запомнит, где вы остановились.
- **YummyPlayer.** Если для выбранной озвучки доступен источник «Yummy», его можно выбрать в меню источников. Видео воспроизводится через Android System WebView с привычными кнопками приложения. Для скачивания или трансляции через Google Cast выберите другой источник.
- **YouTube.** При выборе источника YouTube серия открывается в приложении YouTube или в браузере. При автоматической смене источника YummyDroid пропускает такие ссылки.
- **Просмотр офлайн.** Скачайте отдельные серии или весь сезон в нужной озвучке. Загрузки можно приостанавливать и возобновлять.
- **Аккаунт YummyAnime.** Войдите, чтобы ставить оценки, оставлять комментарии и синхронизировать прогресс просмотра между устройствами.

## Скриншоты

<details>
<summary>Телефон</summary>

<p align="center">
  <img src="screenshots/mobile-catalog.webp" alt="Каталог на телефоне" width="32%">
  <img src="screenshots/mobile-schedule.webp" alt="Расписание выхода серий на телефоне" width="32%">
  <img src="screenshots/mobile-filters.webp" alt="Фильтры каталога на телефоне" width="32%">
</p>
<p align="center">
  <img src="screenshots/mobile-details.webp" alt="Карточка аниме «Провожающая в последний путь Фрирен 2»" width="36%">
  <img src="screenshots/mobile-player.webp" alt="Плеер на телефоне с открытым меню и качеством 1080p" width="36%">
</p>

</details>

<details>
<summary>Android TV</summary>

<p align="center">
  <img src="screenshots/tv-catalog.webp" alt="Каталог на Android TV" width="49%">
  <img src="screenshots/tv-schedule.webp" alt="Расписание выхода серий на Android TV" width="49%">
  <img src="screenshots/tv-filters.webp" alt="Фильтры каталога на Android TV" width="49%">
  <img src="screenshots/tv-details.webp" alt="Карточка «Магическая битва: Смертельная миграция» на Android TV" width="49%">
</p>
<p align="center">
  <img src="screenshots/tv-player.webp" alt="Плеер на Android TV с панелью управления и качеством 1080p" width="98%">
</p>

</details>

## Для разработчиков

Начните с [карты приложения](docs/APP_MAP.md). В ней собраны пользовательские сценарии и ссылки на архитектуру, диагностику и устройство плеера.

<details>
<summary>Стек, API, сборка и тесты</summary>

Общие модули написаны на Kotlin, интерфейс построен на Compose. Плеер использует общий интерфейс Compose. На Android и Android TV за воспроизведение отвечает Media3/ExoPlayer, на Windows — LibVLC. [Документация API YummyAnime](https://api.yani.tv/swagger).

### Сборка релизного APK

```powershell
.\gradlew.bat :app:assembleRelease
```

### Модульные тесты

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

### Длительные тесты воспроизведения

Обычный `check` не запускает многоминутные сценарии воспроизведения. Следующая команда запускает их отдельно с локальными видеофайлами и тестовым HTTP-сервером.

```powershell
.\gradlew.bat :app:testDebugUnitTest -PrunRealtimePlaybackTests=true --tests '*RealTimeBufferingIntegrationTest'
```

Проверки реальных провайдеров находятся в instrumentation-тестах. Их запускают отдельно с явным указанием параметров источника. В проверку релиза они не входят.

</details>
