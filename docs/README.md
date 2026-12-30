# Разработка YummyDroid

[Карта приложения](APP_MAP.md) · [Архитектура](adr/0001-application-ownership-boundaries.md) · [Плеер и загрузки](PLAYBACK.md) · [Диагностика](DIAGNOSTICS.md)

Клиенты используют общие модули на Kotlin и интерфейс Compose. На Android и Android TV видео воспроизводит Media3/ExoPlayer, на Windows — LibVLC. Для источников со встроенным веб-плеером используются Android System WebView или WebView2. [Документация API YummyAnime](https://api.yani.tv/swagger).

## Android и Android TV

```powershell
.\gradlew.bat :app:assembleRelease
```

## Windows x64

[Требования к сборке и параметры упаковки](../platforms/windows/README.md#сборка)

```powershell
.\platforms\windows\package-windows.ps1
```

## Проверка обоих клиентов

```powershell
.\gradlew.bat checkClient
```

## Длительные тесты воспроизведения

Сценарии с локальными видеофайлами и тестовым HTTP-сервером запускаются отдельно.

```powershell
.\gradlew.bat :app:testDebugUnitTest -PrunRealtimePlaybackTests=true --tests '*RealTimeBufferingIntegrationTest'
```
