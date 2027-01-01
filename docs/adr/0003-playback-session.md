---
title: Playback session ownership
status: active
---

# ADR-0003. Сеанс воспроизведения и управление

## Обоснование (Rationale)

При смене серии, паузе или переносе видео на телевизор старый движок ещё может присылать события. Запись позиции от такого события испортит историю новой серии. Разные устройства при этом поддерживают разные команды и дорожки.

## Решение (Decision)

### Команды и события

[Общая поверхность плеера](../../shared/ui/me/yummydroid/app/ui/ClientPlaybackSurface.kt) связывает текущую серию с движком. [Жесты](../../shared/ui/me/yummydroid/app/ui/PlaybackGestures.kt) и [панель управления](../../shared/ui/me/yummydroid/app/ui/PlayerOverlay.kt) передают команды одному сеансу. При смене источника учитываются выбранная позиция и пауза. Только события актуальной серии могут изменить её историю. Отказ движка не даёт ему права выбирать другого поставщика видео.

### Адаптеры устройств

- На Android [запуск просмотра](../../platforms/android/app/src/main/java/me/yummydroid/app/Playback.kt) и [продолжение из ленты](../../platforms/android/app/src/main/java/me/yummydroid/app/ShelfResume.kt) передают выбранную серию в плеер. [Адаптер Media3](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/NativePlayer.kt) связывает [состояние плеера](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/PlayerCore.kt), [дорожки](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/PlayerTracks.kt) и [режим экрана](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/DisplayModePlayer.kt) с устройством. Жизненный цикл системных объектов остаётся на Android.
- На Windows [слой плеера](../../platforms/windows/src/main/kotlin/me/yummydroid/app/ui/DesktopPlayerLayer.kt) связывает окно и текущую серию с [LibVLC](../../platforms/windows/src/windowsMain/kotlin/me/yummydroid/app/ui/WindowsVlcEngine.kt). [Источник данных](../../platforms/windows/src/windowsMain/kotlin/me/yummydroid/app/ui/WindowsVlcDataSource.kt) читает выбранный поток. Позиция файла и объём полученных данных сами по себе не подтверждают показ первого кадра.
- Для Google Cast [отправитель](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/PlayerCast.kt) и [пульт](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/PlayerCastController.kt) применяют команды к активному сеансу. [Данные серии](../../platforms/android/app/src/main/java/me/yummydroid/app/YummyCastPlayback.kt) получает [веб-приёмник на телевизоре](../../cast-receiver/receiver.js). Он управляет воспроизведением на устройстве с Cast. Установка клиента на телевизор не требуется.

[Границы ответственности](0001-application-ownership-boundaries.md) · [Карта приложения](../APP_MAP.md)
