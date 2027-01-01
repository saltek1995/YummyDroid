---
title: Viewer and content ownership
status: active
---

# ADR-0002. Данные зрителя и состояние экранов

## Обоснование (Rationale)

Один тайтл может одновременно присутствовать в каталоге, истории и списке загрузок. После смены зрителя ответ на старый запрос может прийти уже на новый экран. Если считать идентификатор тайтла достаточным, можно показать чужие отметки или восстановить чужой выбор серии.

## Решение (Decision)

### От запроса до карточки

[Контракты сайта](../../shared/data/src/main/kotlin/me/yummydroid/app/data/YummyAnimeContracts.kt) определяют данные, доступные обоим клиентам. [Клиент сайта](../../shared/data/src/main/kotlin/me/yummydroid/app/data/YummyAnimeClient.kt) связывает операции приложения с [запросами API](../../shared/data/src/main/kotlin/me/yummydroid/app/data/YummyAnimeApi.kt). Общие [модели тайтла](../../shared/data/src/main/kotlin/me/yummydroid/app/data/AnimeData.kt) и [фильтры](../../shared/data/src/main/kotlin/me/yummydroid/app/data/FilterModel.kt) задают единый смысл полей. Принадлежность ответа текущему зрителю и запросу проверяется до его применения на экране.

На Android [главный экран](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/BrowseHome.kt) и [вложенные выдачи](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/CatalogPages.kt) передают выбранный тайтл из [карточки сетки](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/AnimeCard.kt) в [экран подробностей](../../platforms/android/app/src/main/java/me/yummydroid/app/ui/DetailsRuntime.kt). На Windows тот же переход связывает [ленту](../../platforms/windows/src/main/kotlin/me/yummydroid/app/ui/DesktopContent.kt) с [подробностями](../../platforms/windows/src/main/kotlin/me/yummydroid/app/ui/DesktopDetailsScreen.kt). При возврате фокус остаётся в исходном списке. [Выбор серии](../../shared/ui/me/yummydroid/app/ui/ClientEpisodePicker.kt) учитывает зрителя и тайтл. Фильтр просмотренных серий меняет состав сетки, сохраняя порядок воспроизведения.

### Личные и публичные данные

[Редактор профиля](../../shared/ui/me/yummydroid/app/ui/ClientProfileEditor.kt) относится к действующему аккаунту. [Каталог людей](../../shared/ui/me/yummydroid/app/ui/PeopleDirectory.kt) и [карточка пользователя](../../shared/ui/me/yummydroid/app/ui/PeopleDialog.kt) работают с выбранным профилем. Просмотр чужой страницы не меняет владельца сеанса.

[Предпросмотр комментария](../../shared/ui/me/yummydroid/app/ui/CommentPreview.kt) открывает обсуждение. [Сохранённые копии](../../shared/ui/me/yummydroid/app/ui/SavedThreads.kt) читаются отдельно. Доступ к локальной копии не даёт прав на отправку ответа или голоса.

[Границы ответственности](0001-application-ownership-boundaries.md) · [Карта приложения](../APP_MAP.md)
