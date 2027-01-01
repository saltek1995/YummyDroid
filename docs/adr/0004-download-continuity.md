---
title: Download continuity and publication
status: active
---

# ADR-0004. Выбор источника, докачка и публикация

## Обоснование (Rationale)

Ссылка на серию может устареть, пока задание стоит в очереди. Новая ссылка сама по себе не доказывает, что уже сохранённые байты относятся к той же записи. После перезапуска также нужно отличать готовую серию от незавершённого файла.

## Решение (Decision)

### Что сохраняет очередь

[Параметры загрузки](../../shared/ui/me/yummydroid/app/ui/ClientDownloadSelection.kt) и [сетка серий](../../shared/ui/me/yummydroid/app/ui/ClientDownloadSelectionGrid.kt) задают выбранные эпизоды, озвучку, источник и качество. Повтор продолжает это задание. Недоступность варианта не разрешает молча менять источник или качество.

[Обработчик событий страницы](../../shared/data/src/main/kotlin/me/yummydroid/app/data/WebViewStreamResolver.kt) связывает ответ источника с запросом приложения. Для Alloha [подготовка сеанса](../../shared/data/src/main/kotlin/me/yummydroid/app/data/AllohaBootstrapResolver.kt), [данные сеанса](../../shared/data/src/main/kotlin/me/yummydroid/app/data/AllohaSessionCapture.kt), [управление его состоянием](../../shared/data/src/main/kotlin/me/yummydroid/app/data/AllohaPlaybackSession.kt) и [события запросов](../../shared/data/src/main/kotlin/me/yummydroid/app/data/AllohaHttpTelemetry.kt) остаются в общем модуле данных. [Разбор манифеста DASH](../../shared/data/src/main/kotlin/me/yummydroid/app/data/DashManifest.kt) также используется независимо от платформы.

### Как восстанавливается результат

- На Android [управление загрузками](../../platforms/android/app/src/main/java/me/yummydroid/app/DownloadCenter.kt), [очередь](../../platforms/android/app/src/main/java/me/yummydroid/app/DownloadQueue.kt) и [фоновая служба](../../platforms/android/app/src/main/java/me/yummydroid/app/DownloadServiceRuntime.kt) отвечают за исполнение и остановку работ. [Прямые файлы](../../platforms/android/data/src/main/java/me/yummydroid/app/data/DirectDownloads.kt) и [сегменты HLS](../../platforms/android/data/src/main/java/me/yummydroid/app/data/HlsDownloads.kt) проверяются с учётом формата. [Команды экрана](../../platforms/android/app/src/main/java/me/yummydroid/app/OfflineContentRuntime.kt) используют [индекс локальных серий](../../platforms/android/data/src/main/java/me/yummydroid/app/data/OfflineData.kt) и [хранилище приложения](../../platforms/android/data/src/main/java/me/yummydroid/app/data/LocalStorage.kt). Очистка кэша не должна удалять загруженные серии.
- На Windows [очередь зрителя](../../platforms/windows/src/main/kotlin/me/yummydroid/app/ui/DesktopDownloadQueue.kt) восстанавливает состояние из записей на диске. [Загрузчик MP4](../../platforms/windows/src/main/kotlin/me/yummydroid/app/ui/DesktopMp4Transfer.kt) проверяет сохранённую часть перед продолжением. Запись о незавершённой загрузке не считается готовым видео.

Смена зрителя останавливает его фоновые задания. Проверка файлов выполняется вне потока интерфейса. Перед публикацией результата клиент повторно проверяет принадлежность задания.

[Границы ответственности](0001-application-ownership-boundaries.md) · [Карта приложения](../APP_MAP.md)
